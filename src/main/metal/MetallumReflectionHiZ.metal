#include <metal_stdlib>
using namespace metal;

struct ReflectionView {
    float4x4 projection;
    float4x4 inverseProjection;
    float4 viewUp; // w: max world-ray distance. Negative selects geometry without screen rays.
    float4 fogColor;
    float4 fogRange;
    float4x4 worldFromView;
    float4 cameraInField; // xyz: field-relative camera; w: directory/page header length in float4 words.
};
static_assert(sizeof(ReflectionView) == 256 && __builtin_offsetof(ReflectionView, viewUp) == 128,
              "ReflectionView world-ray range must occupy byte 140");

static float worldRayLimit(constant ReflectionView &view) {
    // Zero is also the original unconfigured view packet used by capture tools.
    return view.viewUp.w == 0.0f ? 96.0f : abs(view.viewUp.w);
}

static float worldRayCoverage(constant ReflectionView &view, float distance) {
    float limit = worldRayLimit(view);
    return 1.0f - smoothstep(limit * 0.75f, limit, distance);
}

// EnvironmentShadowBindingAbi, shared with the main terrain pass.
struct ReflectionEnvironment {
    float4x4 shadowFromView[3];
    float4 directionAndFlags;
    float4 directionalRadiance;
    float4 skyIrradiance;
    float4 ambientRadiance;
    float4 cascadeSplits;
    float4 texelAndBias;
    float4 cascadeBlend;
    uint4 contract;
    float4 worldUpAndMedium;
    float4 cascadeNormalBias;
    float4 materialWeatherAndTime;
    uint4 materialContract;
    float4 cloudOffsetAndGridSize;
    float4 cloudParams;
    float4 cloudColorAndReflectionStrength;
    uint4 cloudContract;
    float4 skyReflectionColorAndHorizonStrength;
    float4 horizonReflectionColorAndCloudFogEnd;
    float4 waterStillSpriteUv;
    float4 waterFlowSpriteUv;
    float4 styleWaterOptics0;
    float4 styleWaterOptics1;
    float4 styleWaterOptics2;
    float4 styleWaterAbsorption;
    float4 styleLightingAndSss;
    float4 styleBlocklightAndGi;
    float4 styleSurfaceAndWave;
    float4 styleWaterTimingExt;
};
static_assert(sizeof(ReflectionEnvironment) == 640, "Environment packet");
static_assert(__builtin_offsetof(ReflectionEnvironment, styleSurfaceAndWave) == 608, "Emissive style");

static float3 viewPosition(constant ReflectionView &view, float2 uv, float depth) {
    // Sodium's generated Metal vertex shader flips clip Y; the viewport flips it back.
    float4 clip = float4(uv * 2.0f - 1.0f, depth, 1.0f);
    float4 position = view.inverseProjection * clip;
    return position.xyz / position.w;
}

static float2 screenPosition(float4 clip) {
    return clip.xy / clip.w * 0.5f + 0.5f;
}

constant float reflectionLodLimit = 480.0f;

static float screenEdgeWeight(float2 uv) {
    float2 edges = min(uv, 1.0f - uv);
    return smoothstep(0.0f, 0.12f, min(edges.x, edges.y));
}

// DH 3.4.1 compositeFragUniformBlock, also consumed by Temporal.
struct ReflectionLodProjection {
    packed_float4 inverse[4];
    float fadeStart, fadeEnd;
    uint farFade, reverseZ, zeroToOne, coverage;
};
static_assert(sizeof(ReflectionLodProjection) == 88, "DH composite layout");

static float lodDeviceDepth(constant ReflectionView &view, float2 uv, float d,
                              constant ReflectionLodProjection &lod) {
    if (!(d >= 0.0f && d <= 1.0f) || d == (lod.reverseZ ? 0.0f : 1.0f)) return 0.0f;
    // DH's homogeneous inverse includes a world rotation and an arbitrary
    // scale. Recover distance along the view axis before using our raster ray.
    float2 xy = uv * 2.0f - 1.0f;
    float z = lod.zeroToOne ? d : 2.0f * d - 1.0f;
    float w = dot(float4(lod.inverse[0].w, lod.inverse[1].w, lod.inverse[2].w, lod.inverse[3].w),
                  float4(xy, z, 1.0f));
    float3 axis = cross(float3(lod.inverse[0].xyz), float3(lod.inverse[1].xyz));
    float scale = abs(dot(axis, float3(lod.inverse[3].xyz))) * rsqrt(max(dot(axis, axis), 1.0e-20f));
    if (!(w > 0.0f && w < scale && scale < reflectionLodLimit * w)) return 0.0f;
    float viewZ = -scale / w;
    float4 ray = view.inverseProjection * float4(xy, 0.0f, 1.0f);
    float4 dz = view.inverseProjection[2];
    float deviceDepth = (viewZ * ray.w - ray.z) / (dz.z - viewZ * dz.w);
    return saturate(deviceDepth);
}

// Use the same reverse-Z domain for hierarchy construction and exact ray
// intersections. DH only contributes where opaque terrain left clear depth.
static float reflectionDepth(depth2d<float, access::read> depth, depth2d<float, access::read> lodDepth,
                             constant ReflectionView &view, constant ReflectionLodProjection &lod,
                             bool hasLod, uint2 pixel) {
    float z = depth.read(pixel);
    if (z > 0.0f || !hasLod) return z;
    float2 uv = (float2(pixel) + 0.5f) / float2(depth.get_width(), depth.get_height());
    return lodDeviceDepth(view, uv, lodDepth.read(pixel), lod);
}

constant uint iceReceiverKind = 5u;
constant uint translucentIceReceiverKind = 6u;
constant uint glassReceiverKind = 7u;

static bool translucentSolidReceiver(uint kind) {
    return kind == translucentIceReceiverKind || kind == glassReceiverKind;
}

static bool iceReceiver(uint kind) { return kind == iceReceiverKind || kind == translucentIceReceiverKind; }
constant float iceReflectionBias = 0.002f;
constant float terrainReflectionMinDistance = 0.09f;

static uint receiverKind(float4 q) { return (uint(q.w) >> 5u) & 7u; }
static float receiverRoughness(float4 q) { return float(uint(q.w) & 31u) / 31.0f; }

static float3 receiverNormal(float4 q, bool optical = false) {
    uint shift = optical && receiverKind(q) == glassReceiverKind ? 10u : 0u;
    float2 oct = receiverKind(q) > 1u ? float2((uint2(q.xy) >> shift) & 1023u) * (2.0f / 1023.0f) - 1.0f : q.xy;
    float3 n(oct, 1.0f - abs(oct.x) - abs(oct.y));
    n.xy += select(float2(1.0f), float2(-1.0f), n.xy >= 0.0f) * max(-n.z, 0.0f);
    return normalize(n);
}

static bool receiverVisible(float4 query, float2 uv, float depth, constant ReflectionView &view) {
    if (query.w <= 0.0f) return false;
    float tolerance = max(0.045f, query.z * 0.0015f);
    if (depth <= 0.0f) return receiverKind(query) == 1u || translucentSolidReceiver(receiverKind(query));
    float opaque = -viewPosition(view, uv, depth).z;
    return receiverKind(query) == 1u ? query.z <= opaque + tolerance : abs(query.z - opaque) <= tolerance;
}

kernel void metallum_reflection_reset(device atomic_uint &tileCount [[buffer(0)]]) {
    atomic_store_explicit(&tileCount, 0u, memory_order_relaxed);
}

kernel void metallum_reflection_classify(
        texture2d<float, access::read> receiver [[texture(0)]],
        depth2d<float, access::read> opaqueDepth [[texture(1)]],
        texture2d<half, access::write> output [[texture(2)]],
        texture2d<half, access::write> screenDistance [[texture(3)]],
        constant ReflectionView &view [[buffer(0)]],
        device atomic_uint &tileCount [[buffer(1)]],
        device uint2 *tiles [[buffer(2)]],
        uint2 pixel [[thread_position_in_grid]], uint2 tile [[threadgroup_position_in_grid]],
        uint lane [[thread_index_in_threadgroup]]) {
    threadgroup atomic_uint active;
    if (lane == 0u) atomic_store_explicit(&active, 0u, memory_order_relaxed);
    threadgroup_barrier(mem_flags::mem_threadgroup);

    uint2 extent(receiver.get_width(), receiver.get_height());
    if (all(pixel < extent)) {
        float4 query = receiver.read(pixel);
        bool admitted = false;
        bool occludedTranslucent = false;
        const uint kind = receiverKind(query);
        if (query.w > 0.0f && receiverRoughness(query) <= 0.81f) {
            uint2 fullExtent(opaqueDepth.get_width(), opaqueDepth.get_height());
            float2 uv = (float2(pixel) + 0.5f) / float2(extent);
            const uint2 depthPixel = uint2(uv * float2(fullExtent));
            const float depth = opaqueDepth.read(depthPixel);
            if (kind >= 2u && depth > 0.0f) {
                // Compare both depths on the opaque texel's ray. A shallow surface
                // can change depth substantially across half a source pixel.
                const float3 normal = receiverNormal(query);
                const float2 sampleUv = (float2(depthPixel) + 0.5f) / float2(fullExtent);
                const float3 samplePosition = viewPosition(view, sampleUv, depth);
                const float4 eyeH = view.inverseProjection[2];
                const float3 eye = eyeH.xyz / eyeH.w;
                const float3 incident = viewPosition(view, uv, 0.5f) - eye;
                const float3 receiverPosition = eye + incident * ((-query.z - eye.z) / incident.z);
                const float3 depthRay = samplePosition - eye;
                const float denominator = dot(normal, depthRay);
                const float planeDepth = abs(denominator) > 1.0e-6f
                    ? -(eye.z + depthRay.z * (dot(normal, receiverPosition - eye) / denominator))
                    : query.z;
                const float delta = planeDepth + samplePosition.z;
                const float tolerance = max(0.045f, query.z * 0.0015f);
                admitted = translucentSolidReceiver(kind)
                    ? planeDepth > 0.0f && delta <= tolerance : abs(delta) <= tolerance;
            } else {
                admitted = receiverVisible(query, uv, depth, view);
                // A blade of grass can hide the center while the same reduced
                // receiver still supplies a visible full-resolution water pixel.
                if (!admitted && kind == 1u && any(fullExtent > extent)) {
                    uint2 first = uint2(max(uv * float2(fullExtent) - 0.5f, 0.0f));
                    uint2 last = min(first + 1u, fullExtent - 1u);
                    uint2 opposite = first + last - depthPixel;
                    float farthest = min(min(depth, opaqueDepth.read(opposite)),
                        min(opaqueDepth.read(uint2(depthPixel.x, opposite.y)),
                            opaqueDepth.read(uint2(opposite.x, depthPixel.y))));
                    admitted = receiverVisible(query, uv, farthest, view);
                }
            }
            occludedTranslucent = !admitted && (kind == 1u || translucentSolidReceiver(kind));
            if (admitted) atomic_store_explicit(&active, 1u, memory_order_relaxed);
        }
        // Occluded translucent surfaces have no reflection sample. Zero alpha still denotes a traced miss.
        output.write(half4(0.0h, 0.0h, 0.0h, occludedTranslucent ? -2.0h : 0.0h), pixel);
        // A negative distance marks an ineligible receiver for all subsequent passes.
        screenDistance.write(half4(admitted ? 0.0h : -1.0h), pixel);
    }
    threadgroup_barrier(mem_flags::mem_threadgroup);
    if (lane == 0u && atomic_load_explicit(&active, memory_order_relaxed) != 0u) {
        uint index = atomic_fetch_add_explicit(&tileCount, 1u, memory_order_relaxed);
        tiles[index] = tile;
    }
}

kernel void metallum_reflection_args(
        device atomic_uint &tileCount [[buffer(0)]], device uint *arguments [[buffer(1)]],
        constant uint2 *dispatchSizes [[buffer(2)]], constant uint &levelCount [[buffer(3)]],
        device uint *draw [[buffer(4)]], constant uint &glassNeedsBaseLevel [[buffer(5)]],
        uint lane [[thread_position_in_grid]]) {
    uint count = atomic_load_explicit(&tileCount, memory_order_relaxed);
    bool buildLevel = count != 0u || (lane == 0u && glassNeedsBaseLevel != 0u);
    arguments[lane * 3] = lane == levelCount ? count : (buildLevel ? dispatchSizes[lane].x : 0u);
    arguments[lane * 3 + 1] = lane == levelCount ? 1u : dispatchSizes[lane].y;
    arguments[lane * 3 + 2] = 1u;
    if (lane == 0u) {
        draw[0] = 6u;
        draw[1] = count;
        draw[2] = 0u;
        draw[3] = 0u;
    }
}

// In reversed Z the maximum is the nearest depth. Keep both ends of
// each occupied depth interval so a ray already behind terrain can skip a cell.
static float2 expandDepthRange(float2 range, float2 sample) {
    return float2(max(range.x, sample.x), min(range.y, sample.y));
}

kernel void metallum_reflection_depth_range(
        depth2d<float, access::read> depth [[texture(0)]],
        texture2d<float, access::write> target [[texture(1)]],
        depth2d<float, access::read> lodDepth [[texture(2)]],
        constant ReflectionView &view [[buffer(0)]],
        constant ReflectionLodProjection &lod [[buffer(1)]], constant uint &hasLod [[buffer(2)]],
        uint2 pixel [[thread_position_in_grid]]) {
    uint2 sourceSize(depth.get_width(), depth.get_height());
    uint2 targetSize(target.get_width(), target.get_height());
    if (any(pixel >= targetSize)) return;
    uint2 first = pixel * sourceSize / targetSize;
    uint2 end = ((pixel + 1u) * sourceSize + targetSize - 1u) / targetSize;
    float2 range(0.0f, 1.0f);
    for (uint y = first.y; y < end.y; ++y) {
        for (uint x = first.x; x < end.x; ++x) {
            float z = reflectionDepth(depth, lodDepth, view, lod, hasLod != 0u, uint2(x, y));
            if (z > 0.0f) range = expandDepthRange(range, float2(z));
        }
    }
    target.write(float4(range, 0.0f, 0.0f), pixel);
}

kernel void metallum_reflection_depth_range_reduce(
        texture2d<float, access::read> source [[texture(0)]],
        texture2d<float, access::write> target [[texture(1)]],
        uint2 pixel [[thread_position_in_grid]]) {
    uint2 sourceSize(source.get_width(), source.get_height());
    uint2 targetSize(target.get_width(), target.get_height());
    if (any(pixel >= targetSize)) return;
    // Include overlaps for odd extents so no full-resolution sample can disappear at a mip edge.
    uint2 first = pixel * sourceSize / targetSize;
    uint2 end = ((pixel + 1u) * sourceSize + targetSize - 1u) / targetSize;
    float2 range(0.0f, 1.0f);
    for (uint y = first.y; y < end.y; ++y)
        for (uint x = first.x; x < end.x; ++x)
            range = expandDepthRange(range, source.read(uint2(x, y)).xy);
    target.write(float4(range, 0.0f, 0.0f), pixel);
}

struct WaterScreenDepthPlane {
    float2 gradient;
    float center;
    float tolerance;
};

static WaterScreenDepthPlane waterScreenDepthPlane(depth2d<float, access::read> depth,
                                                 uint2 pixel, uint2 extent, float center,
                                                 depth2d<float, access::read> lodDepth, constant ReflectionView &view,
                                                 constant ReflectionLodProjection &lod, bool distant) {
    if (any(pixel == 0u) || any(pixel + 1u >= extent)) return {};
    float2 before(reflectionDepth(depth, lodDepth, view, lod, distant, pixel - uint2(1u, 0u)),
                  reflectionDepth(depth, lodDepth, view, lod, distant, pixel - uint2(0u, 1u)));
    float2 after(reflectionDepth(depth, lodDepth, view, lod, distant, pixel + uint2(1u, 0u)),
                  reflectionDepth(depth, lodDepth, view, lod, distant, pixel + uint2(0u, 1u)));
    if (any(min(before, after) <= 0.0f)) return {};
    // Device depth is affine on projected faces. Require the slope to continue
    // on both sides so a block edge cannot stand in for a slanted face.
    float tolerance = center * 0.001f;
    if (any(abs((before + after) * 0.5f - center) > tolerance)) return {};
    float2 gradient = (after - before) * 0.5f;
    if (any(abs(gradient) > center * 0.04f)) return {};
    return {gradient, center, tolerance};
}

// Only interpolate within the surface hit by the ray. A depth discontinuity
// is an occlusion boundary, including between a leaf and the sky.
static float4 reflectionHitColor(depth2d<float, access::read> depth,
                                 texture2d<half, access::read> scene,
                                 constant ReflectionView &view, float2 uv,
                                 uint2 hitPixel, float hitDistance, WaterScreenDepthPlane plane,
                                 depth2d<float, access::read> lodDepth, constant ReflectionLodProjection &lod,
                                 bool hasLod, bool water) {
    float2 extent = float2(depth.get_width(), depth.get_height());
    float2 grid = uv * extent - 0.5f;
    int2 first = int2(floor(grid));
    // Reduce the accumulated softening from source, resolve and upscale.
    // Keep all four depth tests and the original sky/geometry coverage.
    float2 fraction = fract(grid);
    // Preserve the continuous intersection between rows on oblique planes.
    float slope = length(plane.gradient) / max(plane.center, 1.0e-7f);
    float gain = 0.72f * smoothstep(9.0f, 32.0f, hitDistance) * (1.0f - smoothstep(0.002f, 0.012f, slope));
    float2 detail = mix(fraction, smoothstep(0.0f, 1.0f, fraction), gain);
    // Keep the true vertical footprint of a subpixel shore through jitter.
    if (water) detail = fraction;
    float3 color = 0.0f;
    float total = 0.0f;
    float coverage = 0.0f;
    float tolerance = clamp(hitDistance * 0.014f, 0.045f, 0.34f);
    for (uint tap = 0; tap < 4; ++tap) {
        int2 offset(tap & 1u, tap >> 1u);
        uint2 pixel = uint2(clamp(first + offset, int2(0), int2(extent) - 1));
        float z = reflectionDepth(depth, lodDepth, view, lod, hasLod, pixel);
        if (z <= 0.0f) continue;
        // A blade in front of a bank has two depths but no sky between
        // them. Depth agreement selects the hit color, not its opacity.
        float2 weights = select(1.0f - fraction, fraction, offset != 0);
        float footprint = weights.x * weights.y;
        coverage += footprint;
        float agreement;
        if (plane.center > 0.0f) {
            float predicted = plane.center + dot(plane.gradient, float2(pixel) - float2(hitPixel));
            agreement = 1.0f - smoothstep(plane.tolerance, 2.0f * plane.tolerance, abs(z - predicted));
        } else {
            float2 tapUv = (float2(pixel) + 0.5f) / extent;
            float distance = -viewPosition(view, tapUv, z).z;
            agreement = 1.0f - smoothstep(tolerance * 0.5f, tolerance, abs(distance - hitDistance));
        }
        float2 colorWeights = select(1.0f - detail, detail, offset != 0);
        float weight = colorWeights.x * colorWeights.y * agreement;
        color += float3(scene.read(pixel).rgb) * weight;
        total += weight;
    }
    float3 radiance = total > 0.0001f ? color / total : float3(scene.read(hitPixel).rgb);
    return float4(radiance, coverage);
}

// Match terrainFogBlend: the medium is linear, the chunk fade is eased.
static float waterPathFog(constant ReflectionView &view, float radial, float horizontal) {
    float2 t = saturate((float2(radial, horizontal) - view.fogRange.xz)
        / max(view.fogRange.yw - view.fogRange.xz, 1.0e-5f));
    return saturate(max(t.x, smoothstep(0.0f, 1.0f, t.y)) * view.fogColor.a);
}

// Retain atmospheric attenuation over the extra reflected path.
static float extraReflectionFog(constant ReflectionView &view, float3 origin, float3 end) {
    float3 up = view.viewUp.xyz;
    float3 reflected = end - origin;
    float first = length(origin), total = first + length(reflected);
    float horizontalFirst = length(origin - dot(origin, up) * up);
    float horizontalTotal = horizontalFirst + length(reflected - dot(reflected, up) * up);
    float firstFog = waterPathFog(view, first, horizontalFirst);
    float totalFog = waterPathFog(view, total, horizontalTotal);
    return saturate((totalFog - firstFog) / max(1.0f - firstFog, 1.0e-5f));
}

// A raster hit already contains the camera-to-object atmosphere. Transfer
// only the difference in optical paths. Dividing out fog before reapplying
// it clipped dark colors, and adding the full path over DH fog washed them out.
static float3 waterRasterColor(constant ReflectionView &view, float3 source, float3 origin, float3 hit) {
    float3 horizontal = hit - dot(hit, view.viewUp.xyz) * view.viewUp.xyz;
    float direct = waterPathFog(view, length(hit), length(horizontal));
    float reflected = extraReflectionFog(view, origin, hit);
    float correction = (reflected - direct) / max(1.0f - direct, 0.15f);
    return max(source + (view.fogColor.rgb - source) * correction, 0.0f);
}

struct ReflectionRay {
    float3 origin;
    float3 direction;
};

static ReflectionRay makeRay(constant ReflectionView &view, float2 receiverUv, float4 query) {
    // The raster projection includes view bobbing. Its perspective center
    // unprojects from clip (0, 0, 1, 0), which can be offset in view space.
    float4 eyeH = view.inverseProjection[2];
    float3 eye = eyeH.xyz / eyeH.w;
    float3 incident = viewPosition(view, receiverUv, 0.5f) - eye;
    float3 origin = eye + incident * ((-query.z - eye.z) / incident.z);
    float3 viewDirection = normalize(incident);
    float3 normal = receiverNormal(query, true);
    float3 direction;
    float3 biasNormal = normal;
    if (receiverKind(query) == 1u) {
        float3 up = view.viewUp.xyz;
        // A grazing receiver covers a long strip of water. Its reflected
        // direction turns twice as fast as the wave normal. Filter unresolved
        // slopes before tracing so neighboring rays cannot fold the bank.
        float incidence = saturate(dot(up, -viewDirection));
        float footprint = query.z / max(0.025f, incidence);
        float detail = smoothstep(0.12f, 0.48f, incidence)
                     * (1.0f - smoothstep(16.0f, 100.0f, footprint));
        float waveWeight = mix(0.025f, 1.0f, detail);
        direction = reflect(viewDirection, normalize(mix(up, normal, waveWeight)));
        float departure = dot(direction, up);
        if (departure < 0.02f) direction = normalize(direction + (0.02f - departure) * up);
        biasNormal = up;
    } else {
        direction = reflect(viewDirection, normal);
    }
    if (iceReceiver(receiverKind(query)) || receiverKind(query) == glassReceiverKind) {
        // The near corner can lie between the receiver and the usual forward
        // offset. Offset out of the receiver plane only, so it can occlude the ray.
        origin += receiverNormal(query) * iceReflectionBias;
    } else {
        origin += biasNormal * clamp(query.z * 0.00045f, 0.015f, 0.075f);
        origin += direction * 0.035f;
    }
    return {origin, direction};
}

static float3 waterRayOrigin(ReflectionRay ray, float depth, float3 up) {
    return ray.origin - up * clamp(depth * 0.00045f, 0.015f, 0.075f) - ray.direction * 0.035f;
}

// DH already applied its own atmosphere, including at the overlap
// where Minecraft still owns the depth. Never undo the distant fog.
static float sourceFog(constant ReflectionView &view, float3 hit, float2 uv, uint2 cell,
                       depth2d<float, access::read> lodDepth, constant ReflectionLodProjection &lod,
                       bool hasLod) {
    float3 up = view.viewUp.xyz;
    float cylindrical = length(hit - dot(hit, up) * up);
    float2 fog = saturate((float2(length(hit), cylindrical) - view.fogRange.xz)
        / max(view.fogRange.yw - view.fogRange.xz, 1.0e-5f));
    float amount = saturate(max(fog.x, fog.y) * view.fogColor.a);
    if (hasLod && amount > 0.0f && lodDeviceDepth(view, uv, lodDepth.read(cell), lod) > 0.0f)
        return 0.0f;
    return amount;
}

// The captured DH color already includes air scattering. Fade its
// silhouette into the environment on both exact and bracketed hits.
static float lodSourceVisibility(texture2d<float> fog, float2 uv, uint2 extent) {
    if (fog.get_width() != extent.x || fog.get_height() != extent.y) return 1.0f;
    constexpr sampler linearFog(coord::normalized, address::clamp_to_edge, filter::linear);
    return 1.0f - smoothstep(0.0f, 1.0f, fog.sample(linearFog, uv, level(0.0f)).a);
}

// Half a raster sample along world up, in blocks. Use the source grid,
// not the reflection target or the display, including under dynamic scaling.
static float waterFootprintRadius(constant ReflectionView &view, float viewZ, uint2 extent) {
    float3 up = view.viewUp.xyz;
    float2 heightPerNdc = float2(dot(view.inverseProjection[0].xyz, up),
                                 dot(view.inverseProjection[1].xyz, up));
    return max(1.0e-5f, -viewZ * dot(abs(heightPerNdc), 1.0f / float2(extent)));
}

// A DH depth sample includes the distant water itself. Its raster position can
// move by up to half a pixel independently of the full-detail receiver. Check
// the actual depth texel, not the point on the outgoing ray (which is always
// above the water). Only the vertical projection of that footprint matters.
static float lodWaterClearance(constant ReflectionView &view, float3 samplePosition,
                               float receiverHeight, uint2 extent) {
    float radius = waterFootprintRadius(view, samplePosition.z, extent);
    return smoothstep(radius, 2.0f * radius, dot(samplePosition, view.viewUp.xyz) - receiverHeight);
}

// DH resolves color separately from its jittered depth. At a silhouette
// the depth texel can still be occupied while the color already shows sky.
// Require one texel of support along each axis for water SSR only.
static bool waterLodInterior(depth2d<float, access::read> lodDepth,
                             constant ReflectionLodProjection &lod, uint2 pixel, uint2 extent) {
    if (any(pixel == 0u) || any(pixel + 1u >= extent)) return false;
    float clear = lod.reverseZ ? 0.0f : 1.0f;
    constexpr int2 offsets[4] = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    for (int2 offset : offsets) {
        if (lodDepth.read(uint2(int2(pixel) + offset)) == clear) return false;
    }
    return true;
}

static float4 traceReflection(depth2d<float, access::read> depth,
                              texture2d<float, access::read> pyramid,
                              texture2d<half, access::read> scene,
                              constant ReflectionView &view, float2 receiverUv, float4 query,
                              thread float &hitDistance, depth2d<float, access::read> lodDepth,
                              constant ReflectionLodProjection &lod, bool hasLod, texture2d<float> lodFog) {
    uint2 extent(depth.get_width(), depth.get_height());
    ReflectionRay ray = makeRay(view, receiverUv, query);
    float3 origin = ray.origin;
    float3 direction = ray.direction;
    float3 up = view.viewUp.xyz;
    uint kind = receiverKind(query);
    bool water = kind == 1u;
    float3 surfaceNormal = receiverNormal(query, true);
    float receiverHeight = water ? dot(waterRayOrigin(ray, query.z, up), up) : 0.0f;
    hitDistance = 0.0f;
    float limit = hasLod ? reflectionLodLimit : (water ? 224.0f : 128.0f);
    float distance = direction.z > 1.0e-6f ? min(limit, (-0.08f - origin.z) / direction.z) : limit;
    if (distance <= 0.20f) return 0.0f;

    float4 start = view.projection * float4(origin, 1.0f);
    float4 end = view.projection * float4(origin + direction * distance, 1.0f);
    if (min(start.w, end.w) <= 0.0f) return 0.0f;
    float2 uv = screenPosition(start);
    float2 delta = screenPosition(end) - uv;
    float span = max(abs(delta.x) * extent.x, abs(delta.y) * extent.y);
    if (span < 1.25f) return 0.0f;
    float startZ = start.z / start.w;
    float depthDelta = end.z / end.w - startZ;
    float2 inverseDelta = select(1.0f / delta, float2(1.0e20f), abs(delta) < 1.0e-8f);
    // The opaque capture excludes water, so the ray can reach a bank
    // within the first texel without hitting its own receiver.
    float t = water ? 0.0f : 0.35f / span;
    int maxMip = min(5, int(pyramid.get_num_mip_levels()) - 1);
    int mip = min(2, maxMip);
    constexpr float border = 0.001f;

    uint stepLimit = 64u;
    bool inFront = false;
    int prevExactStep = -2;
    float prevExactSceneZ = 0.0f;
    float prevExactRayZ = 0.0f;
    for (uint step = 0u; step < stepLimit && t < 1.0f; ++step) {
        float2 p = uv + delta * t;
        if (any(p < border) || any(p > 1.0f - border)) break;
        uint level = uint(max(mip, 0));
        uint2 size = mip < 0 ? extent : uint2(pyramid.get_width(level), pyramid.get_height(level));
        uint2 cell = min(uint2(p * float2(size)), size - 1u);
        float2 nextBoundary = (float2(cell) + select(float2(0.0f), float2(1.0f), delta > 0.0f)) / float2(size);
        float2 exit = (nextBoundary - uv) * inverseDelta;
        exit = select(exit, float2(1.0e20f), abs(delta) < 1.0e-8f);
        float nextT = max(t, min(1.0f, min(exit.x, exit.y)));
        float2 sceneRange = mip < 0 ? float2(reflectionDepth(depth, lodDepth, view, lod, hasLod, cell))
                                    : pyramid.read(cell, level).xy;
        float entryZ = startZ + depthDelta * t;
        float exitZ = startZ + depthDelta * nextT;
        float rayNear = max(entryZ, exitZ);
        float rayFar = min(entryZ, exitZ);
        // The exact cell still checks world-space thickness. Keep enough
        // slack here for depth quantization and the subpixel cell boundaries.
        float depthSlack = max(1.0e-6f, sceneRange.y * 0.025f);
        bool canCross = sceneRange.x > 0.0f && rayFar <= sceneRange.x + 1.0e-6f
            && rayNear >= sceneRange.y - depthSlack;

        // Across silhouettes the depth buffer can step from behind the
        // ray to in front of it without ever sampling the crossing itself.
        // Descend only at a transition, never through a foreground band.
        bool boundary = inFront && sceneRange.x > 0.0f && entryZ < sceneRange.x;
        if ((canCross || boundary) && mip >= 0) {
            --mip;
            continue;
        }
        // The reconstructed surface can cross a ray even when the center sample
        // lies just behind that ray's pixel interval. Widen only the fine test;
        // the hierarchy still skips empty regions at the existing cost.
        bool canFitPlane = mip < 0 && sceneRange.x > 0.0f
            && rayFar <= sceneRange.x + depthSlack
            && rayNear >= sceneRange.x - max(depthSlack, sceneRange.x * 0.06f);
        bool steppedAcross = mip < 0 && prevExactStep == int(step) - 1
            && sceneRange.x > 0.0f && prevExactSceneZ > 0.0f
            && prevExactRayZ >= prevExactSceneZ - 1.0e-6f
            && rayFar <= sceneRange.x + 1.0e-6f
            && abs(prevExactSceneZ - sceneRange.x) <= max(prevExactSceneZ, sceneRange.x) * 0.08f;
        if (mip < 0 && (canCross || canFitPlane || steppedAcross || boundary)) {
            float sceneZ = sceneRange.x;
            // Find the nearest approach inside this exact raster cell. Comparing only its
            // entry point throws away shallow crossings and accepts foreground overhangs.
            float hitT = abs(depthDelta) > 1.0e-8f
                ? clamp((sceneZ - startZ) / depthDelta, t, nextT) : t;
            float2 hitUv = uv + delta * hitT;
            float3 hit = viewPosition(view, hitUv, sceneZ);
            float3 rayPoint = viewPosition(view, hitUv, startZ + depthDelta * hitT);
            WaterScreenDepthPlane plane = {};
            bool intersects = canCross || steppedAcross;
            bool distant = hasLod && depth.read(cell) == 0.0f;
            if (canFitPlane && (!water || -hit.z >= 56.0f)) {
                plane = waterScreenDepthPlane(depth, cell, extent, sceneZ, lodDepth, view, lod, distant);
                if (plane.center > 0.0f) {
                    float2 center = float2(cell) + 0.5f;
                    float entryGap = entryZ - (sceneZ + dot(plane.gradient, p * float2(extent) - center));
                    float2 exitPixel = (uv + delta * nextT) * float2(extent);
                    float exitGap = exitZ - (sceneZ + dot(plane.gradient, exitPixel - center));
                    float gapChange = entryGap - exitGap;
                    float epsilon = sceneZ * 2.0e-6f;
                    intersects = entryGap >= -epsilon && exitGap <= epsilon && gapChange > epsilon;
                    if (intersects) {
                        hitT = mix(t, nextT, saturate(entryGap / gapChange));
                        hitUv = uv + delta * hitT;
                        rayPoint = viewPosition(view, hitUv, startZ + depthDelta * hitT);
                        hit = rayPoint;
                    }
                }
            }
            float gap = hit.z - rayPoint.z;
            float travel = length((hitUv - receiverUv) * float2(extent));
            float rayDistance = dot(rayPoint - origin, direction);
            float tolerance = water ? clamp(-hit.z * 0.0035f, 0.025f, 0.30f)
                                    : clamp(-hit.z * 0.010f, 0.045f, 0.30f);
            float contact = smoothstep(0.12f, 0.45f, rayDistance);
            // Near a silhouette the depth buffer can jump well past the
            // crossing. Fade marginal intersections instead of reflecting
            // whatever color happened to be in that foreground texel.
            float consistency = 1.0f - smoothstep(tolerance * 0.35f, tolerance, abs(gap));
            if (boundary && gap > 0.0f && plane.center <= 0.0f && direction.z < -0.001f
                    && hit.z < origin.z - 0.1f) {
                // At grazing incidence a single raster step spans many blocks
                // of view Z. Bound the uncertainty across the ray instead.
                // Require the source to be beyond the receiver and near the
                // crossing in both screen space and world space.
                float travelToSurface = (hit.z - origin.z) / direction.z;
                float3 offset = (hit - origin) - direction * travelToSurface;
                float footprint = max(0.025f, -hit.z * 2.0f / abs(view.projection[1].y * extent.y));
                float radius = min(0.75f, footprint * 3.0f);
                float coverage = 1.0f - smoothstep(0.25f, 1.0f, dot(offset, offset) / (radius * radius));
                consistency = max(consistency, coverage);
                intersects = true;
            }
            if (water && dot(hit, up) < receiverHeight - 0.018f) consistency = 0.0f;
            if (water && distant && consistency > 0.0f) {
                float2 sampleUv = (float2(cell) + 0.5f) / float2(extent);
                consistency *= lodWaterClearance(view, viewPosition(view, sampleUv, sceneZ), receiverHeight, extent);
            }
            if (!water && rayDistance < 1.5f && dot(hit - origin, surfaceNormal) <= -0.001f) consistency = 0.0f;
            // At grazing angles a near water/terrain contact can occupy a
            // fraction of a texel. Only accept an actual depth crossing in
            // front of the ray and above the water, never the bed or a
            // foreground occluder on the camera side of the receiver.
            bool bank = water && canCross && abs(gap) <= 0.001f
                && rayDistance > 0.0f && hit.z < origin.z && dot(hit, up) > receiverHeight;
            if (intersects && consistency > 0.0f && (bank || (contact > 0.0f && travel > 0.65f))) {
                float edge = min(min(hitUv.x, hitUv.y), 1.0f - max(hitUv.x, hitUv.y));
                float range = 1.0f - smoothstep(limit * 0.75f, limit, rayDistance);
                float confidence = (bank ? 1.0f : smoothstep(0.65f, 2.0f, travel) * contact) * consistency
                    * (water ? 1.0f : smoothstep(border, 0.055f, edge)) * range;
                float fog = distant ? 0.0f : sourceFog(view, hit, hitUv, cell, lodDepth, lod, hasLod);
                confidence *= 1.0f - smoothstep(0.65f, 0.92f, fog);
                if (distant) confidence *= lodSourceVisibility(lodFog, hitUv, extent);
                if (confidence > 0.01f) {
                    if (water && distant && !waterLodInterior(lodDepth, lod, cell, extent)) return 0.0f;
                    // Keep the footprint of a full-detail water hit on its own depth layer.
                    float4 sample = reflectionHitColor(depth, scene, view, hitUv, cell, -hit.z, plane,
                                                       lodDepth, lod, hasLod && (!water || distant), water);
                    // Fade toward the sky only where the footprint crosses clear depth.
                    if (water) confidence *= screenEdgeWeight(hitUv)
                        * mix(0.35f, 1.0f, smoothstep(0.06f, 0.78f, sample.a));
                    float3 color = max((sample.rgb - view.fogColor.rgb * fog) / max(1.0f - fog, 0.15f), 0.0f);
                    if (water && !distant) color = waterRasterColor(view, sample.rgb, origin, hit);
                    hitDistance = rayDistance;
                    return float4(color, confidence);
                }
            }
        }
        if (mip < 0) {
            prevExactStep = int(step);
            prevExactSceneZ = sceneRange.x;
            prevExactRayZ = exitZ;
        }
        inFront = sceneRange.x > 0.0f && exitZ >= sceneRange.x;
        // Advance by a small fraction of a source pixel to step across an exact cell boundary.
        t = nextT + 0.008f / span;
        // Walk adjacent shoreline candidates at full resolution. Ascend once
        // the exact cell no longer supports a crossing or a fitted plane.
        if (!(mip < 0 && (canCross || canFitPlane))) mip = min(mip + 1, maxMip);
    }
    // A sampled silhouette can hide the true intersection. If even the
    // far end is still behind visible geometry, bracket the discontinuity
    // along this same screen ray. Never reuse a foreground object, sky or
    // a sample on the wrong side of the receiver.
    float2 farUv = uv + delta;
    if (direction.z >= -0.001f || any(farUv <= border) || any(farUv >= 1.0f - border)) return 0.0f;
    float lo = 0.0f, hi = 1.0f;
    uint2 source = uint2(farUv * float2(extent));
    float sourceZ = reflectionDepth(depth, lodDepth, view, lod, hasLod, source);
    if (sourceZ <= startZ + depthDelta || sourceZ >= startZ) return 0.0f;
    for (uint step = 0; step < 5; ++step) {
        float mid = (lo + hi) * 0.5f;
        uint2 probe = uint2((uv + delta * mid) * float2(extent));
        float z = reflectionDepth(depth, lodDepth, view, lod, hasLod, probe);
        if (z > startZ + depthDelta * mid && z < startZ) {
            hi = mid;
            source = probe;
            sourceZ = z;
        } else {
            lo = mid;
        }
    }
    float2 sourceUv = (float2(source) + 0.5f) / float2(extent);
    float3 surface = viewPosition(view, sourceUv, sourceZ);
    float3 offset = surface - origin;
    float along = dot(offset, direction);
    float3 miss = offset - direction * along;
    float radius = clamp(along * 0.045f, 0.12f, 2.0f);
    if (along <= 0.25f || dot(offset, water ? up : surfaceNormal) <= 0.0f) return 0.0f;
    float confidence = (1.0f - smoothstep(0.16f, 1.0f, dot(miss, miss) / (radius * radius)))
        * smoothstep(0.65f, 2.0f, hi * span) * screenEdgeWeight(sourceUv);
    confidence *= 1.0f - smoothstep(limit * 0.75f, limit, along);
    if (hasLod && depth.read(source) == 0.0f) {
        if (water && !waterLodInterior(lodDepth, lod, source, extent)) return 0.0f;
        if (water) confidence *= lodWaterClearance(view, surface, receiverHeight, extent);
        confidence *= lodSourceVisibility(lodFog, sourceUv, extent);
    }
    if (confidence < 0.01f) return 0.0f;
    float fog = sourceFog(view, surface, sourceUv, source, lodDepth, lod, hasLod);
    confidence *= 1.0f - smoothstep(0.65f, 0.92f, fog);
    if (confidence < 0.01f) return 0.0f;
    hitDistance = along;
    float3 color = float3(scene.read(source).rgb);
    if (water && !(hasLod && depth.read(source) == 0.0f))
        color = waterRasterColor(view, color, origin, surface);
    return float4(color, confidence);
}

// The world pass runs first on every eligible Hybrid water receiver.
// Screen radiance can fill only its uncovered fraction, including at the
// local field boundary. Both direct hits and reconstructed gaps use this.
static half4 blendWaterHit(float4 world, float4 screen) {
    float screenWeight = screen.a * (1.0f - world.a);
    float coverage = world.a + screenWeight;
    float3 radiance = (world.rgb * world.a + screen.rgb * screenWeight) / max(coverage, 1.0e-5f);
    return half4(half3(radiance), half(coverage));
}

// The directory advances by a section at a time. Its outer ring guarantees
// at least halfWidth blocks on each side of the camera. Measure the reflected
// object from the moving eye, not from the water or the snapped directory.
static float waterScreenHandoff(float2 cameraToHit, float halfWidth) {
    if (halfWidth <= 0.0f) return 0.0f;
    // Radial weight keeps objects at equal range consistent across the
    // corners of the field. Reach full screen weight before any edge scroll.
    float width = min(halfWidth * 0.5f, 16.0f);
    return smoothstep(halfWidth - width, halfWidth, length(cameraToHit));
}

kernel void metallum_reflection_trace(
        texture2d<float, access::read> receiver [[texture(0)]],
        depth2d<float, access::read> depth [[texture(1)]],
        texture2d<float, access::read> pyramid [[texture(2)]],
        texture2d<half, access::read> scene [[texture(3)]],
        texture2d<half, access::read_write> output [[texture(4)]],
        texture2d<half, access::read_write> screenDistance [[texture(5)]],
        texture2d<half, access::write> screenRadiance [[texture(6)]],
        constant ReflectionView &view [[buffer(0)]],
        device const uint2 *tiles [[buffer(1)]], constant uint &waterWorld [[buffer(2)]],
        depth2d<float, access::read> lodDepth [[texture(7)]],
        texture2d<float> lodFog [[texture(8)]],
        constant ReflectionLodProjection &lod [[buffer(3)]], constant uint &hasLod [[buffer(4)]],
        uint2 tile [[threadgroup_position_in_grid]], uint2 lane [[thread_position_in_threadgroup]]) {
    uint2 pixel = tiles[tile.x] * 8u + lane;
    uint2 extent(receiver.get_width(), receiver.get_height());
    if (any(pixel >= extent)) return;
    half handoff = screenDistance.read(pixel).x;
    if (handoff < 0.0h) return;
    float4 query = receiver.read(pixel);
    bool water = receiverKind(query) == 1u;
    if (water && waterWorld != 0u && handoff == 0.0h && output.read(pixel).a >= 1.0h) return;
    float2 uv = (float2(pixel) + 0.5f) / float2(extent);
    float distance = 0.0f;
    float4 screen = traceReflection(depth, pyramid, scene, view, uv, query, distance, lodDepth, lod, hasLod != 0u, lodFog);
    if (!water || waterWorld == 0u) output.write(half4(screen), pixel);
    // Restore the ordinary miss marker before compaction. A screen miss
    // leaves the entire geometric reflection intact, even in the outer ring.
    if (handoff > 0.0h && distance <= 0.0f) screenDistance.write(half4(0.0h), pixel);
    if (distance > 0.0f) {
        screenDistance.write(half4(half(distance)), pixel);
        if (water) {
            // Keep the raw screen hit available for adjacent misses. This
            // pixel itself needs no neighborhood work after a direct hit.
            half4 center = half4(screen);
            screenRadiance.write(center, pixel);
            if (waterWorld != 0u) {
                float4 world = float4(output.read(pixel));
                // Change only the color of the shared footprint. Weak edge
                // samples cannot punch holes in a confirmed world hit.
                world.rgb = mix(world.rgb, screen.rgb, float(handoff) * smoothstep(0.35f, 0.95f, screen.a));
                output.write(blendWaterHit(world, float4(center)), pixel);
            }
        }
    }
}

static float boundsEntry(float3 origin, float3 inverseDir, float3 low, float3 high, float limit);

static ReflectionRay rayInField(ReflectionRay ray, constant ReflectionView &view) {
    return {(view.worldFromView * float4(ray.origin, 0.0f)).xyz + view.cameraInField.xyz,
            (view.worldFromView * float4(ray.direction, 0.0f)).xyz};
}

static float3 inverseRayDirection(float3 direction) {
    float3 signedEpsilon = select(float3(-1.0e-7f), float3(1.0e-7f), direction >= 0.0f);
    return 1.0f / select(direction, signedEpsilon, abs(direction) < 1.0e-7f);
}

static bool mayHitModels(device const float4 *models, ReflectionRay ray, int header, float limit) {
    device const float4 *root = models + header;
    return boundsEntry(ray.origin, inverseRayDirection(ray.direction), root[0].xyz, root[1].xyz, limit) >= 0.0f;
}

kernel void metallum_reflection_miss_reset(device atomic_uint *counts [[buffer(0)]]) {
    atomic_store_explicit(counts, 0u, memory_order_relaxed);
}

// Revisit only occupied tiles. Use one append per SIMD group, with one slot
// reserved for every possible half-resolution pixel.
kernel void metallum_reflection_compact(
        texture2d<float, access::read> receiver [[texture(0)]],
        texture2d<half, access::read> result [[texture(2)]],
        texture2d<half, access::read> screenDistance [[texture(3)]],
        constant ReflectionView &view [[buffer(0)]],
        device const uint2 *tiles [[buffer(1)]],
        device atomic_uint *counts [[buffer(2)]],
        device uint *misses [[buffer(3)]],
        device atomic_uint *metrics [[buffer(4)]], constant uint &sampleMetrics [[buffer(5)]],
        device const float4 *models [[buffer(6)]],
        uint2 tile [[threadgroup_position_in_grid]], uint2 lane [[thread_position_in_threadgroup]],
        uint simdLane [[thread_index_in_simdgroup]]) {
    uint2 pixel = tiles[tile.x] * 8u + lane;
    uint2 size(receiver.get_width(), receiver.get_height());
    bool valid = false;
    bool append = false;
    bool certifiedWater = false;
    if (all(pixel < size)) {
        float distance = float(screenDistance.read(pixel).x);
        if (distance >= 0.0f) {
            float4 q = receiver.read(pixel);
            const uint kind = receiverKind(q);
            const bool water = kind == 1u;
            bool needsWorld = result.read(pixel).a < 1.0h;
            // A confident SSR hit can sit behind an offscreen model. Only
            // enqueue extra opaque rays that reach the model bounds first.
            if (!needsWorld && !water && distance > 0.0f && models[0].w != 0.0f) {
                float2 uv = (float2(pixel) + 0.5f) / float2(size);
                needsWorld = mayHitModels(models, rayInField(makeRay(view, uv, q), view),
                        int(view.cameraInField.w), min(distance, worldRayLimit(view)));
            }
            valid = true;
            // Positive-distance water already has the complete world/screen blend.
            // Opaque hits can still require an offscreen model query.
            append = needsWorld && (!water || distance == 0.0f);
            certifiedWater = water && distance == 0.0f && !needsWorld;
        }
    }
    if (sampleMetrics != 0u) {
        uint total = simd_sum(uint(valid));
        if (simdLane == 0u && total > 0u) {
            atomic_fetch_add_explicit(metrics, total, memory_order_relaxed);
        }
        uint world = simd_sum(uint(certifiedWater));
        if (simdLane == 0u && world > 0u) {
            atomic_fetch_add_explicit(metrics + 3, world, memory_order_relaxed);
        }
    }
    uint count = simd_sum(uint(append));
    uint index = simd_prefix_exclusive_sum(uint(append));
    uint start = 0u;
    if (simdLane == 0u && count > 0u) {
        start = atomic_fetch_add_explicit(counts, count, memory_order_relaxed);
    }
    start = simd_broadcast_first(start);
    if (append) misses[start + index] = pixel.y * size.x + pixel.x;
}

kernel void metallum_reflection_miss_args(
        device atomic_uint *counts [[buffer(0)]],
        device uint *arguments [[buffer(1)]], device atomic_uint *metrics [[buffer(2)]],
        constant uint &sampleMetrics [[buffer(3)]]) {
    uint count = atomic_load_explicit(counts, memory_order_relaxed);
    if (sampleMetrics != 0u) atomic_store_explicit(metrics + 1, count, memory_order_relaxed);
    arguments[0] = (count + 31u) / 32u;
    arguments[1] = 1u;
    arguments[2] = 1u;
}

static float boundsEntry(float3 origin, float3 inverseDir, float3 low, float3 high, float limit) {
    float3 a = (low - origin) * inverseDir;
    float3 b = (high - origin) * inverseDir;
    float3 near = min(a, b);
    float3 far = max(a, b);
    float entry = max(0.0f, max(near.x, max(near.y, near.z)));
    float exit = min(limit, min(far.x, min(far.y, far.z)));
    return entry <= exit ? entry : -1.0f;
}

static float3 srgbToLinear(float3 color) {
    return select(color / 12.92f, pow((color + 0.055f) / 1.055f, float3(2.4f)), color > 0.04045f);
}

static bool intersectTriangle(float3 origin, float3 direction, float3 a, float3 e1, float3 e2,
                              bool frontOnly, thread float &distance, thread float2 &bary) {
    float3 p = cross(direction, e2);
    float det = dot(e1, p);
    if (abs(det) < 1.0e-7f || (frontOnly && det < 0.0f)) return false;
    float inverse = 1.0f / det;
    float3 start = origin - a;
    float u = dot(start, p) * inverse;
    if (u < 0.0f || u > 1.0f) return false;
    float3 q = cross(start, e1);
    float v = dot(direction, q) * inverse;
    if (v < 0.0f || u + v > 1.0f) return false;
    distance = dot(e2, q) * inverse;
    bary = float2(u, v);
    return true;
}

static float3 barycentricWeights(float2 bary) {
    return float3(1.0f - bary.x - bary.y, bary);
}

static float3 facingNormal(float3 e1, float3 e2, float3 direction) {
    float3 normal = normalize(cross(e1, e2));
    return dot(normal, direction) > 0.0f ? -normal : normal;
}

static float4 pageUvLight(device const float *m, float3 weights) {
    return float4(m[3], m[4], m[5], m[6]) * weights.x
        + float4(m[7], m[8], m[9], m[10]) * weights.y
        + float4(m[11], m[12], m[13], m[14]) * weights.z;
}

static float terrainReflectionLod(float distance, bool waterCutout) {
    return waterCutout ? clamp(log2(max(distance / 24.0f, 1.0f)), 0.0f, 2.0f) : 0.0f;
}

static float4 sampleTerrainMaterial(texture2d<half> blocks, texture2d<half> chests, bool chest,
                                    float2 uv, float lod = 0.0f) {
    constexpr sampler materialSampler(coord::normalized, address::clamp_to_edge, filter::linear, mip_filter::linear);
    return float4(chest ? chests.sample(materialSampler, uv, level(0.0f))
                        : blocks.sample(materialSampler, uv, level(lod)));
}

struct WorldHit {
    float distance;
    float2 bary;
    float3 normal;
    device const float *material;
    bool chest;
    device const float *overlay;
};

// A negative primitive count encodes the log2 chunk size of a scattered
// material stream. Only actual triangle hits need the signed float4 offsets.
static device const float *pageMaterial(device const float4 *page, device const packed_float3 *hot,
                                        int count, int triangle) {
    if (count >= 0) return reinterpret_cast<device const float *>(hot + count * 3) + 27 * triangle;
    int shift = -count;
    int chunk = triangle >> shift;
    int delta = int(reinterpret_cast<device const float *>(page + 2)[chunk]);
    return reinterpret_cast<device const float *>(page + delta) + 27 * (triangle & ((1 << shift) - 1));
}

static void queryPage(device const float4 *page, float3 origin, float3 direction, float3 inverseDir,
                      int header, bool chest, texture2d<half> blocks, texture2d<half> chests,
                      bool competingModel, bool water, float minimumDistance, thread WorldHit &hit) {
    int count = int(page[1].x);
    int primitiveCount = int(page[1].z);
    device const packed_float3 *hot = reinterpret_cast<device const packed_float3 *>(page + int(page[1].y));
    device const float4 *nodes = page + header;
    int baseIndex = -1, overlayIndex = -1;
    float overlayDistance = hit.distance;
    for (int node = 0; node < count;) {
        float4 low = nodes[node * 3];
        float4 high = nodes[node * 3 + 1];
        int escape = int(low.w);
        if (boundsEntry(origin, inverseDir, low.xyz, high.xyz, hit.distance) < 0.0f) {
            node = escape;
            continue;
        }
        int first = int(high.w);
        if (first < 0) {
            ++node;
            continue;
        }
        int end = first + int(nodes[node * 3 + 2].x);
        for (int triangle = first; triangle < end; ++triangle) {
            float3 a = float3(hot[triangle * 3]);
            float3 e1 = float3(hot[triangle * 3 + 1]) - a;
            float3 e2 = float3(hot[triangle * 3 + 2]) - a;
            float distance;
            float2 bary;
            if (!intersectTriangle(origin, direction, a, e1, e2, false, distance, bary)
                || distance < minimumDistance || distance > hit.distance) continue;
            device const float *material = pageMaterial(page, hot, primitiveCount, triangle);
            // A transparent texel is not a surface: continue through it to
            // the next leaf, terrain face, or model even without a model hit.
            // Emissive overlays share their base triangle. They must never win
            // a tie and turn the base (or terrain behind its cutout) into sky.
            uint flags = uint(material[26]);
            if ((flags & 1u) != 0u) {
                if (distance <= overlayDistance) {
                    overlayDistance = distance;
                    overlayIndex = triangle;
                }
                continue;
            }
            if (distance == hit.distance && (!competingModel || hit.material != nullptr)) continue;
            if (competingModel && (flags & 32u) != 0u) continue;
            if (material[0] > 0.0f && (flags & 32u) == 0u) {
                float2 uv = pageUvLight(material, barycentricWeights(bary)).xy;
                const float lod = terrainReflectionLod(distance, water && !chest);
                if (sampleTerrainMaterial(blocks, chests, chest, uv, lod).a < material[0]) continue;
            }
            baseIndex = triangle;
            hit = {distance, bary, facingNormal(e1, e2, direction), material, chest, nullptr};
        }
        node = escape;
    }
    // associateOverlays pairs the same three ordered vertices. Only the
    // winning physical face can use its mask, regardless of traversal order.
    if (baseIndex >= 0 && overlayIndex >= 0 && overlayDistance == hit.distance && !chest) {
        for (int i = 0; i < 3; ++i) {
            if (any(float3(hot[baseIndex * 3 + i]) != float3(hot[overlayIndex * 3 + i]))) return;
        }
        hit.overlay = pageMaterial(page, hot, primitiveCount, overlayIndex);
    }
}

static float3 reflectionOverlayEmission(WorldHit hit, float3 weights, texture2d<half> blocks) {
    device const float *m = hit.overlay;
    if (m == nullptr) return 0.0f;
    constexpr sampler maskSampler(coord::normalized, address::clamp_to_edge, filter::linear);
    float4 mask = float4(blocks.sample(maskSampler, pageUvLight(m, weights).xy, level(0.0f)));
    if (mask.a < m[0]) return 0.0f;
    // Same exact-emission floor and distance rolloff as terrainEmissionFloor.
    float strength = 4.0f * m[1];
    float fade = saturate(1.0f - max(hit.distance - 16.0f, 0.0f) / 96.0f);
    float base = min(strength, 1.0f);
    if (m[1] < 10.0f / 15.0f) base *= mix(0.4f, 1.0f, fade);
    return srgbToLinear(mask.rgb) * (base + max(strength - 1.0f, 0.0f) * fade);
}

struct ModelHit {
    float distance;
    float2 bary;
    float4 uvLight;
    half3 texel;
    device const float4 *triangle;
};

static ModelHit queryModels(device const float4 *models, ReflectionRay ray, float3 inverseDir,
                            int header, float limit, float minimumDistance,
                            texture2d<half> blocks, texture2d<half> chests,
                            texture2d_array<half> textures, sampler modelSampler) {
    ModelHit hit = {limit, float2(0.0f), float4(0.0f), half3(0.0h), nullptr};
    if (models[0].w == 0.0f) return hit;
    // Models keep Geometry's interleaved nine-float4 triangle records.
    device const float4 *nodes = models + header;
    device const float4 *triangles = models + int(models[1].y);
    int count = int(models[1].x);
    uint layerMask = uint(models[2].x);
    for (int node = 0; node < count;) {
        float4 low = nodes[node * 3];
        float4 high = nodes[node * 3 + 1];
        int escape = int(low.w);
        if (boundsEntry(ray.origin, inverseDir, low.xyz, high.xyz, hit.distance) < 0.0f) {
            node = escape;
            continue;
        }
        int first = int(high.w);
        if (first < 0) {
            ++node;
            continue;
        }
        int end = first + int(nodes[node * 3 + 2].x);
        for (int i = first; i < end; ++i) {
            device const float4 *t = triangles + i * 9;
            float4 a = t[0], b = t[1], c = t[2];
            float3 e1 = b.xyz - a.xyz, e2 = c.xyz - a.xyz;
            uint flags = uint(t[8].w);
            float distance;
            float2 bary;
            if (!intersectTriangle(ray.origin, ray.direction, a.xyz, e1, e2, (flags & 16u) != 0u, distance, bary)
                || distance < minimumDistance || distance >= hit.distance) continue;
            float3 weights = barycentricWeights(bary);
            float4 uvLight = t[3] * weights.x + t[4] * weights.y + t[5] * weights.z;
            half4 texel;
            if ((flags & 512u) != 0u) {
                uint layer = ((flags >> 10u) & 3u) | ((flags >> 12u) & 12u);
                if ((layerMask & (1u << layer)) == 0u) continue;
                uint2 extent = uint2(models[3u + layer].xy);
                if (extent.x > 0u) {
                    uint2 pixel = min(uint2(fract(uvLight.xy) * float2(extent)), extent - 1u);
                    texel = textures.read(pixel, layer, 0u);
                } else {
                    texel = textures.sample(modelSampler, uvLight.xy, layer, level(0.0f));
                }
            } else {
                texel = half4(sampleTerrainMaterial(blocks, chests, (flags & 8u) != 0u, uvLight.xy));
            }
            // Test coverage before shortening the ray so skin holes expose the body.
            if (texel.a < a.w) continue;
            hit = {distance, bary, uvLight, texel.rgb, t};
        }
        node = escape;
    }
    return hit;
}

static float reflectionCascadeVisibility(constant ReflectionEnvironment &environment, uint cascade,
        float3 position, float3 normal, depth2d<float> shadow0, depth2d<float> shadow1,
        depth2d<float> shadow2, sampler shadowSampler) {
    float normalBias = max(environment.cascadeNormalBias[cascade], environment.texelAndBias.z);
    float4 clip = environment.shadowFromView[cascade] * float4(position + normal * normalBias, 1.0f);
    if (abs(clip.w) <= 1.0e-6f) return 1.0f;
    float3 ndc = clip.xyz / clip.w;
    if (any(abs(ndc.xy) > 1.0f) || ndc.z < 0.0f || ndc.z > 1.0f) return 1.0f;
    float2 uv = ndc.xy * 0.5f + 0.5f;
    float depth = ndc.z + max(environment.texelAndBias.y, 0.0f);
    // One hardware-filtered compare per cascade. Hybrid shades at receiver resolution.
    if (cascade == 0u) return shadow0.sample_compare(shadowSampler, uv, depth, level(0.0f));
    if (cascade == 1u) return shadow1.sample_compare(shadowSampler, uv, depth, level(0.0f));
    return shadow2.sample_compare(shadowSampler, uv, depth, level(0.0f));
}

static float reflectionSunVisibility(constant ReflectionEnvironment &environment, float3 position,
        float3 normal, depth2d<float> shadow0, depth2d<float> shadow1, depth2d<float> shadow2,
        sampler shadowSampler) {
    uint count = clamp(environment.contract.y, 2u, 3u);
    float viewDepth = max(-position.z, 0.0f);
    uint cascade = viewDepth <= environment.cascadeSplits.x ? 0u
        : viewDepth <= environment.cascadeSplits.y ? 1u : 2u;
    if ((environment.contract.w & 1u) == 0u || viewDepth > environment.cascadeSplits[count - 1u]) return 1.0f;
    float visibility = reflectionCascadeVisibility(environment, cascade, position, normal,
        shadow0, shadow1, shadow2, shadowSampler);
    float split = environment.cascadeSplits[cascade];
    float previous = cascade == 0u ? 0.0f : environment.cascadeSplits[cascade - 1u];
    float width = max((split - previous) * environment.cascadeBlend[cascade], 0.0001f);
    float blend = smoothstep(split - width, split, viewDepth);
    if (blend > 0.0f) {
        float next = cascade + 1u < count
            ? reflectionCascadeVisibility(environment, cascade + 1u, position, normal,
                shadow0, shadow1, shadow2, shadowSampler)
            : 1.0f;
        visibility = mix(visibility, next, blend);
    }
    return visibility;
}

struct ReflectionSurface {
    float3 normal;
    float4 light;
    float3 albedo;
    float3 emission;
    float distance;
    bool model;
};

static float4 shadeWorldReflection(constant ReflectionView &view, constant ReflectionEnvironment &environment,
        ReflectionRay ray, ReflectionSurface surface,
        depth2d<float> shadow0, depth2d<float> shadow1, depth2d<float> shadow2, sampler shadowSampler) {
    if (surface.distance <= 0.0f) return 0.0f;
    float3 normal = (float4(surface.normal, 0.0f) * view.worldFromView).xyz;
    float sky = saturate(surface.light.w * (256.0f / 240.0f));
    float block = saturate(surface.light.z * (256.0f / 240.0f));
    float sunWeight = sky * saturate(dot(normal, environment.directionAndFlags.xyz));
    float visibility = sunWeight > 0.0f
        ? reflectionSunVisibility(environment, ray.origin + ray.direction * surface.distance, normal,
            shadow0, shadow1, shadow2, shadowSampler)
        : 1.0f;
    // Match the terrain's diffuse response in linear radiance before blending with SSR.
    float hemisphere = 0.30f + 0.70f * saturate(surface.normal.y);
    float3 diffuse = max(environment.ambientRadiance.rgb, 0.0f)
        + max(environment.skyIrradiance.rgb, 0.0f) * (sky * hemisphere * mix(0.42f, 1.0f, visibility))
        + max(environment.directionalRadiance.rgb, 0.0f) * (sunWeight * visibility);
    float3 light = diffuse * 0.318309886f + block * 0.35f;
    float alpha = worldRayCoverage(view, surface.distance);
    float style = environment.materialContract.x == 2u
        ? clamp(environment.styleSurfaceAndWave.y, 0.0f, 4.0f) : 1.0f;
    return float4(max(surface.albedo * light, surface.emission * style), alpha);
}

// Keep the traversal's live state separate from scene sampling and shadow shading.
static __attribute__((noinline)) ReflectionSurface queryWorld(ReflectionRay ray, constant ReflectionView &view,
                         device const float4 *directory, device const float4 *arena,
                         texture2d<half> blocks, texture2d<half> chests,
                         device const float4 *models, texture2d_array<half> textures, sampler modelSampler,
                         bool water, float opaqueScreenDistance, bool modelOnly,
                         float minimumDistance = terrainReflectionMinDistance) {
    if (directory[0].w == 0.0f) return {};
    ReflectionRay fieldRay = rayInField(ray, view);
    float3 origin = fieldRay.origin, dir = fieldRay.direction;
    float3 inverseDir = inverseRayDirection(dir);
    int header = int(view.cameraInField.w);
    float limit = worldRayLimit(view);
    float modelLimit = modelOnly && opaqueScreenDistance > 0.0f ? min(limit, opaqueScreenDistance) : limit;
    ModelHit model = queryModels(models, fieldRay, inverseDir, header, modelLimit,
                                water ? 0.20f : minimumDistance, blocks, chests, textures, modelSampler);
    bool modelPresent = model.triangle != nullptr;
    if (modelOnly && !modelPresent) return {};
    device const float4 *nodes = directory + header;
    int count = int(directory[1].x);
    int exactEnd = int(directory[1].y);
    WorldHit hit = {model.distance, float2(0.0f), float3(0.0f), nullptr, false, nullptr};
    if (!modelPresent) hit.distance = limit;
    for (int node = 0; node < exactEnd;) {
        float4 low = nodes[node * 3];
        float4 high = nodes[node * 3 + 1];
        int escape = int(low.w);
        if (boundsEntry(origin, inverseDir, low.xyz, high.xyz, hit.distance) < 0.0f) {
            node = escape;
            continue;
        }
        // writeTree emits a binary tree in preorder. Only a leaf escapes
        // to the next node. Branches need no third directory vector.
        if (escape != node + 1) {
            ++node;
            continue;
        }
        float4 leaf = nodes[node * 3 + 2];
        queryPage(arena + int(high.w), origin - leaf.xyz, dir, inverseDir, header, leaf.w == 2.0f,
                  blocks, chests, modelPresent, water, minimumDistance, hit);
        node = escape;
    }
    if (hit.material == nullptr ? !modelPresent : modelOnly) return {};
    for (int node = exactEnd; node < count;) {
        float4 low = nodes[node * 3];
        float4 high = nodes[node * 3 + 1];
        if (boundsEntry(origin, inverseDir, low.xyz, high.xyz, hit.distance) < 0.0f) {
            node = int(low.w);
            continue;
        }
        if (int(low.w) == node + 1) return {}; // Every leaf here denotes unknown coverage.
        ++node;
    }

    if (hit.material == nullptr) {
        device const float4 *t = model.triangle;
        float3 normal = facingNormal(t[1].xyz - t[0].xyz, t[2].xyz - t[0].xyz, dir);
        float3 weights = barycentricWeights(model.bary);
        float3 tint = t[6].xyz * weights.x + t[7].xyz * weights.y + t[8].xyz * weights.z;
        float3 albedo = srgbToLinear(float3(model.texel)) * tint;
        return {normal, model.uvLight, albedo, albedo * t[1].w, model.distance, true};
    }

    // Each permanent page keeps positions and material records in separate streams.
    // Coverage and UV are fetched only for the nearest certified surface.
    device const float *m = hit.material;
    if ((uint(m[26]) & (1u | 32u)) != 0u) return {};
    float3 weights = barycentricWeights(hit.bary);
    float4 uvLight = pageUvLight(m, weights);
    const float lod = terrainReflectionLod(hit.distance, water && !hit.chest && m[0] > 0.0f);
    float4 texel = sampleTerrainMaterial(blocks, chests, hit.chest, uvLight.xy, lod);
    if (texel.a < m[0]) return {};
    float3 tint = float3(m[15], m[16], m[17]) * weights.x
        + float3(m[19], m[20], m[21]) * weights.y + float3(m[23], m[24], m[25]) * weights.z;
    float3 albedo = srgbToLinear(texel.rgb) * tint;
    float3 emission = max(albedo * m[1], reflectionOverlayEmission(hit, weights, blocks));
    return {hit.normal, uvLight, albedo, emission, hit.distance, false};
}

static float4 projectedWorldHit(constant ReflectionView &view, ReflectionRay ray, float distance,
        depth2d<float, access::read> depth, texture2d<half, access::read> scene,
        thread float &confidence) {
    confidence = 0.0f;
    float3 position = ray.origin + ray.direction * distance;
    float4 clip = view.projection * float4(position, 1.0f);
    if (clip.w <= 1.0e-5f) return 0.0f;
    float2 uv = screenPosition(clip);
    if (any(uv < 0.0f) || any(uv >= 1.0f)) return 0.0f;
    float2 extent = float2(depth.get_width(), depth.get_height());
    // Integrate the same subpixel footprint as a screen ray. A single
    // nearest depth toggles between lit sand and shade with camera jitter.
    // A missing or occluded tap belongs to world shading, never to sky.
    float2 grid = uv * extent - 0.5f;
    int2 first = int2(floor(grid));
    float2 phase = fract(grid);
    float tolerance = clamp(-position.z * 0.0035f, 0.045f, 0.20f);
    float3 sum = 0.0f;
    for (uint tap = 0; tap < 4; ++tap) {
        int2 offset(tap & 1u, tap >> 1u);
        uint2 pixel = uint2(clamp(first + offset, int2(0), int2(extent) - 1));
        float z = depth.read(pixel);
        if (z <= 0.0f) continue;
        float rasterZ = viewPosition(view, (float2(pixel) + 0.5f) / extent, z).z;
        float agreement = 1.0f - smoothstep(tolerance * 0.45f, tolerance, abs(rasterZ - position.z));
        float2 w = select(1.0f - phase, phase, offset != 0);
        float weight = w.x * w.y * agreement;
        sum += float3(scene.read(pixel).rgb) * weight;
        confidence += weight;
    }
    if (confidence <= 0.0f) return 0.0f;
    float3 color = waterRasterColor(view, sum / confidence, ray.origin, position);
    confidence = min(confidence, 1.0f);
    return float4(color, worldRayCoverage(view, distance));
}

// When a bank is thinner than a pixel, the camera can see its sunlit top
// where the reflected ray intersects its shaded side. Prefer the actual
// face at contact. This changes radiance only, never hit coverage.
static float bankRasterWeight(constant ReflectionView &view, ReflectionRay ray, float distance, uint2 extent) {
    float rise = distance * dot(ray.direction, view.viewUp.xyz);
    float radius = waterFootprintRadius(view, ray.origin.z + distance * ray.direction.z, extent);
    return smoothstep(radius, 5.0f * radius, rise);
}

static float4 resolveWorldSurfaceRadiance(
        constant ReflectionView &view, constant ReflectionEnvironment &environment,
        ReflectionRay ray, ReflectionSurface surface, bool water,
        depth2d<float, access::read> depth, texture2d<half, access::read> scene,
        depth2d<float> shadow0, depth2d<float> shadow1, depth2d<float> shadow2, sampler shadowSampler) {
    if (surface.distance <= 0.0f) return 0.0f;
    float confidence = 0.0f;
    float4 radiance = 0.0f;
    if (view.viewUp.w >= 0.0f) {
        bool bank = water && !surface.model && abs(surface.normal.y) < 0.05f;
        float weight = bank ? bankRasterWeight(view, ray, surface.distance,
            uint2(depth.get_width(), depth.get_height())) : 1.0f;
        if (weight > 0.0f) {
            radiance = projectedWorldHit(view, ray, surface.distance, depth, scene, confidence);
            confidence *= weight;
        }
    }
    if (radiance.a <= 0.0f || confidence < 1.0f) {
        float4 shaded = shadeWorldReflection(view, environment, ray, surface,
            shadow0, shadow1, shadow2, shadowSampler);
        if (shaded.a > 0.0f) {
            float3 hitPosition = ray.origin + ray.direction * surface.distance;
            shaded.rgb = mix(shaded.rgb, view.fogColor.rgb,
                extraReflectionFog(view, ray.origin, hitPosition));
        }
        if (radiance.a > 0.0f) {
            radiance.rgb = mix(shaded.rgb, radiance.rgb, confidence);
        } else {
            radiance = shaded;
        }
    }
    return radiance;
}

// Hybrid traces water first. Geometry-only resolves all receivers in this
// pass and skips both screen tracing and compaction of screen misses.
kernel void metallum_reflection_water_world(
        texture2d<float, access::read> receiver [[texture(0)]],
        texture2d<half, access::read_write> screenDistance [[texture(1)]],
        texture2d<half, access::write> result [[texture(2)]],
        texture2d<half> blocks [[texture(3)]], texture2d<half> chests [[texture(4)]],
        texture2d_array<half> modelTextures [[texture(5)]], sampler modelSampler [[sampler(0)]],
        depth2d<float, access::read> depth [[texture(6)]],
        texture2d<half, access::read> scene [[texture(7)]],
        constant ReflectionView &view [[buffer(0)]], device const uint2 *tiles [[buffer(1)]],
        device const float4 *directory [[buffer(2)]], device const float4 *arena [[buffer(3)]],
        device const float4 *models [[buffer(4)]],
        constant ReflectionEnvironment &environment [[buffer(9)]],
        depth2d<float> shadow0 [[texture(9)]], depth2d<float> shadow1 [[texture(10)]],
        depth2d<float> shadow2 [[texture(11)]], sampler shadowSampler [[sampler(1)]],
        uint2 tile [[threadgroup_position_in_grid]], uint2 lane [[thread_position_in_threadgroup]]) {
    uint2 pixel = tiles[tile.x] * 8u + lane;
    uint2 extent(receiver.get_width(), receiver.get_height());
    if (any(pixel >= extent) || screenDistance.read(pixel).x < 0.0h) return;
    float4 q = receiver.read(pixel);
    const uint kind = receiverKind(q);
    const bool water = kind == 1u;
    if (!water && view.viewUp.w >= 0.0f) return;
    float2 uv = (float2(pixel) + 0.5f) / float2(extent);
    ReflectionRay ray = makeRay(view, uv, q);
    ReflectionSurface surface = queryWorld(ray, view, directory, arena, blocks, chests,
        models, modelTextures, modelSampler, water, 0.0f, false,
        iceReceiver(kind) || kind == glassReceiverKind ? iceReflectionBias : terrainReflectionMinDistance);
    if (surface.distance <= 0.0f) return;
    float4 radiance = resolveWorldSurfaceRadiance(view, environment, ray, surface, water,
        depth, scene, shadow0, shadow1, shadow2, shadowSampler);
    if (water && view.viewUp.w >= 0.0f && !surface.model) {
        float3 hit = ray.origin + ray.direction * surface.distance;
        float2 delta = (view.worldFromView * float4(hit, 0.0f)).xz;
        half handoff = half(waterScreenHandoff(delta, directory[1].z));
        if (handoff > 0.0h) {
            // An offscreen tree must not be replaced by a different on-screen
            // surface. The distance texture holds only eligibility until trace.
            float4 clip = view.projection * float4(hit, 1.0f);
            if (all(abs(clip.xy) < clip.w)) screenDistance.write(half4(handoff), pixel);
        }
    }
    result.write(half4(radiance), pixel);
}

static float screenDistanceAgreement(float distance, float other) {
    float tolerance = clamp((distance + other) * 0.0225f, 0.65f, 8.0f);
    return other > 0.0f
        ? 1.0f - smoothstep(tolerance * 0.6f, tolerance, abs(distance - other)) : 0.0f;
}

// A valid center already carries the source footprint's coverage. Its
// neighbors can be at different depths without exposing any sky.
static float4 filterWaterScreen(texture2d<float, access::read> receiver,
                                texture2d<half, access::read> screenDistance,
                                texture2d<half, access::read> screenRadiance,
                                uint2 pixel, float4 query,
                                thread float &screenHitDistance) {
    float distance = float(screenDistance.read(pixel).x);
    screenHitDistance = distance;
    int2 extent(receiver.get_width(), receiver.get_height());
    int2 centerPixel = int2(pixel);
    if (distance > 0.0f) return float4(screenRadiance.read(pixel));

    // A gap is reconstructed only when bracketed by matching hits along
    // one axis. A hit on just one side is the end of a silhouette.
    float receiverTolerance = max(0.18f, query.z * 0.045f);
    float4 reconstructed = 0.0f;
    constexpr int2 axes[] = {{1, 0}, {0, 1}};
    for (int2 axis : axes) {
        int2 low = centerPixel - axis;
        int2 high = centerPixel + axis;
        if (any(low < 0) || any(high >= extent)) continue;

        float firstDistance = float(screenDistance.read(uint2(low)).x);
        float lastDistance = float(screenDistance.read(uint2(high)).x);
        if (min(firstDistance, lastDistance) <= 0.0f) continue;
        float agreement = screenDistanceAgreement(firstDistance, lastDistance);
        if (agreement <= 0.0f) continue;

        float4 firstReceiver = receiver.read(uint2(low));
        float4 lastReceiver = receiver.read(uint2(high));
        // Only water writes screenRadiance. Ice and glass also write positive distances.
        if (receiverKind(firstReceiver) != 1u || receiverKind(lastReceiver) != 1u) continue;
        float receiverError = max(abs(firstReceiver.z - query.z), abs(lastReceiver.z - query.z));
        float receiverWeight = 1.0f - smoothstep(receiverTolerance, receiverTolerance * 2.0f, receiverError);
        float4 first = float4(screenRadiance.read(uint2(low)));
        float4 last = float4(screenRadiance.read(uint2(high)));
        float coverage = min(first.a, last.a) * agreement * receiverWeight;
        if (coverage <= reconstructed.a) continue;

        reconstructed = float4((first.rgb * first.a + last.rgb * last.a) / (first.a + last.a), coverage);
        screenHitDistance = min(firstDistance, lastDistance);
    }
    return reconstructed;
}

// Reconstruct water during startup or while the geometry field is unavailable.
kernel void metallum_reflection_water_screen_resolve(
        texture2d<float, access::read> receiver [[texture(0)]],
        texture2d<half, access::read> screenDistance [[texture(1)]],
        texture2d<half, access::read> screenRadiance [[texture(2)]],
        texture2d<half, access::write> output [[texture(3)]],
        device const uint2 *tiles [[buffer(0)]],
        uint2 tile [[threadgroup_position_in_grid]], uint2 lane [[thread_position_in_threadgroup]]) {
    uint2 pixel = tiles[tile.x] * 8u + lane;
    uint2 extent(receiver.get_width(), receiver.get_height());
    // Positive distances were resolved by trace. Negative values are occluded.
    if (any(pixel >= extent) || screenDistance.read(pixel).x != 0.0h) return;
    float4 query = receiver.read(pixel);
    if (receiverKind(query) != 1u) return;
    float hitDistance = 0.0f;
    float4 screen = filterWaterScreen(receiver, screenDistance, screenRadiance, pixel, query, hitDistance);
    // Negative alpha is reserved for occluded receivers in the current terrain pass.
    output.write(half4(screen), pixel);
}

kernel void metallum_reflection_world_fallback(
        texture2d<float, access::read> receiver [[texture(0)]],
        texture2d<half, access::read_write> result [[texture(1)]],
        texture2d<half> blocks [[texture(2)]], texture2d<half> chests [[texture(3)]],
        texture2d<half, access::read> screenDistance [[texture(4)]],
        texture2d<half, access::read> screenRadiance [[texture(5)]],
        texture2d<half, access::read> scene [[texture(6)]],
        depth2d<float, access::read> depth [[texture(7)]],
        texture2d_array<half> modelTextures [[texture(8)]], sampler modelSampler [[sampler(0)]],
        constant ReflectionView &view [[buffer(0)]],
        device atomic_uint &missCount [[buffer(1)]], device const uint *misses [[buffer(2)]],
        device const float4 *directory [[buffer(3)]], device const float4 *arena [[buffer(4)]],
        device atomic_uint *metrics [[buffer(5)]], constant uint &sampleMetrics [[buffer(6)]],
        device const float4 *models [[buffer(8)]],
        constant ReflectionEnvironment &environment [[buffer(9)]],
        depth2d<float> shadow0 [[texture(9)]], depth2d<float> shadow1 [[texture(10)]],
        depth2d<float> shadow2 [[texture(11)]], sampler shadowSampler [[sampler(1)]],
        uint index [[thread_position_in_grid]], uint lane [[thread_index_in_simdgroup]]) {
    bool hit = false;
    if (index < atomic_load_explicit(&missCount, memory_order_relaxed)) {
        uint2 size(receiver.get_width(), receiver.get_height());
        uint address = misses[index];
        uint2 pixel(address % size.x, address / size.x);
        float2 uv = (float2(pixel) + 0.5f) / float2(size);
        float4 query = float4(receiver.read(pixel));
        float4 resolved = float4(result.read(pixel));
        ReflectionRay ray = makeRay(view, uv, query);
        if (receiverKind(query) == 1u) {
            float screenHitDistance = 0.0f;
            float4 screen = filterWaterScreen(receiver, screenDistance, screenRadiance, pixel, query, screenHitDistance);
            result.write(blendWaterHit(resolved, screen), pixel);
        } else {
            float screenHitDistance = float(screenDistance.read(pixel).x);
            ReflectionSurface surface = queryWorld(ray, view, directory, arena, blocks, chests,
                    models, modelTextures, modelSampler, false, screenHitDistance, resolved.a >= 1.0f,
                    iceReceiver(receiverKind(query)) || receiverKind(query) == glassReceiverKind
                        ? iceReflectionBias : terrainReflectionMinDistance);
            float4 world = resolveWorldSurfaceRadiance(view, environment, ray, surface, false,
                    depth, scene, shadow0, shadow1, shadow2, shadowSampler);
            hit = world.a > 0.0f;
            if (hit) {
                float foreground = 1.0f;
                if (screenHitDistance > 0.0f) {
                    float tolerance = surface.model
                        ? max(0.025f, surface.distance * 0.003f)
                        : max(0.25f, surface.distance * 0.015f);
                    foreground = 1.0f - smoothstep(tolerance, tolerance * 2.5f, screenHitDistance - surface.distance);
                }
                float screenWeight = resolved.a * mix(1.0f - world.a, 1.0f, foreground);
                float worldWeight = world.a * (1.0f - resolved.a * foreground);
                float coverage = screenWeight + worldWeight;
                float3 radiance = (resolved.rgb * screenWeight + world.rgb * worldWeight) / max(coverage, 1.0e-5f);
                result.write(half4(half3(radiance), half(coverage)), pixel);
            }
        }
    }
    if (sampleMetrics != 0u) {
        uint total = simd_sum(uint(hit));
        if (lane == 0u && total > 0u) {
            atomic_fetch_add_explicit(metrics + 2, total, memory_order_relaxed);
        }
    }
}

struct ReflectionTileVertex {
    float4 position [[position]];
};

vertex ReflectionTileVertex metallum_reflection_tile_vertex(
        device const uint2 *tiles [[buffer(0)]], constant uint2 &extent [[buffer(1)]],
        uint v [[vertex_id]], uint tile [[instance_id]]) {
    constexpr ushort2 corners[] = {{0,0}, {1,0}, {0,1}, {0,1}, {1,0}, {1,1}};
    float2 p = float2(min(tiles[tile] * 8u + uint2(corners[v]) * 8u, extent)) / float2(extent);
    return {float4(2.0f * p.x - 1.0f, 1.0f - 2.0f * p.y, 0.0f, 1.0f)};
}

static float3 resolveOpaqueDepthPosition(uint2 fullPixel, uint2 fullExtent,
        depth2d<float, access::read> opaqueDepth, constant ReflectionView &view) {
    uint2 clamped = min(fullPixel, fullExtent - 1u);
    float z = opaqueDepth.read(clamped);
    if (z <= 0.0f) return float3(0.0f);
    return viewPosition(view, (float2(clamped) + 0.5f) / float2(fullExtent), z);
}

static half4 resolveOpaqueReflection(float4 positionInTarget,
        texture2d<float, access::read> receiver, depth2d<float, access::read> opaqueDepth,
        texture2d<half, access::read> reflections, constant ReflectionView &view) {
    uint2 fullExtent(opaqueDepth.get_width(), opaqueDepth.get_height());
    float2 dimensions = float2(fullExtent);
    uint2 fullPixel = min(uint2(positionInTarget.xy), fullExtent - 1u);
    float z = opaqueDepth.read(fullPixel);
    if (z <= 0.0f) discard_fragment();
    int2 extent(receiver.get_width(), receiver.get_height());
    float2 p = positionInTarget.xy * float2(extent) / dimensions - 0.5f;
    int2 first = int2(floor(p));
    // The indirect draw includes active water and glass tiles. Reject
    // only empty opaque footprints, including taps across tile boundaries.
    float4 taps[4];
    uint opaqueMask = 0u;
    for (uint i = 0u; i < 4u; ++i) {
        int2 offset(i & 1u, i >> 1u);
        int2 coord = clamp(first + offset, int2(0), extent - 1);
        taps[i] = receiver.read(uint2(coord));
        uint kind = receiverKind(taps[i]);
        if (kind >= 2u && !translucentSolidReceiver(kind)) opaqueMask |= 1u << i;
    }
    if (opaqueMask == 0u) discard_fragment();

    float3 position = viewPosition(view, (float2(fullPixel) + 0.5f) / dimensions, z);
    float linearDepth = -position.z;

    int2 signedPixel = int2(fullPixel);
    float3 pL = signedPixel.x > 0 ? resolveOpaqueDepthPosition(uint2(signedPixel - int2(1, 0)), fullExtent, opaqueDepth, view) : float3(0.0f);
    float3 pR = signedPixel.x + 1 < int(fullExtent.x) ? resolveOpaqueDepthPosition(uint2(signedPixel + int2(1, 0)), fullExtent, opaqueDepth, view) : float3(0.0f);
    float3 pD = signedPixel.y > 0 ? resolveOpaqueDepthPosition(uint2(signedPixel - int2(0, 1)), fullExtent, opaqueDepth, view) : float3(0.0f);
    float3 pU = signedPixel.y + 1 < int(fullExtent.y) ? resolveOpaqueDepthPosition(uint2(signedPixel + int2(0, 1)), fullExtent, opaqueDepth, view) : float3(0.0f);
    float3 dx = (pR.z < 0.0f && (pL.z >= 0.0f || abs(pR.z - position.z) <= abs(pL.z - position.z)))
        ? (pR - position) : (pL.z < 0.0f ? (position - pL) : float3(0.0f));
    float3 dy = (pU.z < 0.0f && (pD.z >= 0.0f || abs(pU.z - position.z) <= abs(pD.z - position.z)))
        ? (pU - position) : (pD.z < 0.0f ? (position - pD) : float3(0.0f));
    float3 depthCross = cross(dx, dy);
    bool hasFullNormal = dot(depthCross, depthCross) > 1.0e-12f;
    float3 fullNormal = hasFullNormal ? normalize(depthCross) : float3(0.0f);
    if (hasFullNormal && dot(fullNormal, -position) < 0.0f) fullNormal = -fullNormal;

    float2 fraction = fract(p);
    const float4 eyeH = view.inverseProjection[2];
    const float3 eye = eyeH.xyz / eyeH.w;
    float planeTolerance = max(0.045f, linearDepth * 0.002f);
    float tolerance = clamp(linearDepth * 0.018f, 0.045f, 0.55f);

    uint kind = 0u;
    float4 center = 0.0f;
    float best = 1.0e6f;
    for (uint i = 0u; i < 4u; ++i) {
        int2 offset(i & 1u, i >> 1u);
        int2 coord = clamp(first + offset, int2(0), extent - 1);
        float4 candidate = taps[i];
        if ((opaqueMask & (1u << i)) == 0u || candidate.z <= 0.0f) continue;
        uint candidateKind = receiverKind(candidate);
        float3 candNormal = receiverNormal(candidate);
        if (hasFullNormal && dot(candNormal, fullNormal) < 0.70f) continue;
        float2 tapUv = (float2(coord) + 0.5f) / float2(extent);
        float3 inc = viewPosition(view, tapUv, 0.5f) - eye;
        float3 candPos = eye + inc * ((-candidate.z - eye.z) / inc.z);
        float planeError = abs(dot(candNormal, position - candPos));
        if (planeError > planeTolerance) continue;
        float diff = planeError + abs(linearDepth - candidate.z) * 0.25f
            + length(float2(first + offset) - p) * linearDepth * 0.001f;
        if (diff >= best) continue;
        best = diff;
        center = candidate;
        kind = candidateKind;
    }
    if (kind == 0u) discard_fragment();

    float3 normal = receiverNormal(center);
    float roughness = receiverRoughness(center);
    float3 response = 0.0f;
    float3 skyContribution = 0.0f;
    float materialWeight = 0.0f;
    for (uint i = 0u; i < 4u; ++i) {
        int2 offset(i & 1u, i >> 1u);
        float4 tap = taps[i];
        if (receiverKind(tap) != kind) continue;
        float3 tapNormal = receiverNormal(tap);
        if (dot(tapNormal, normal) < 0.89f || abs(tap.z - center.z) > tolerance) continue;
        float2 bw = select(1.0f - fraction, fraction, offset != 0);
        float w2 = bw.x * bw.y;
        uint3 mat(uint(tap.x) >> 10u, uint(tap.y) >> 10u, uint(tap.w) >> 8u);
        float3 tapResponse = float3(mat & 255u) / 255.0f;
        tapResponse *= tapResponse;
        float3 tapEnv = float3(mat >> 8u) / 63.0f;
        tapEnv *= tapEnv * 4.0f;
        float3 tapSkyResponse = tapResponse;
        if (kind == iceReceiverKind) {
            float tapRoughness = receiverRoughness(tap);
            const bool packed = tapRoughness > 0.18f;
            const float scale = packed ? (1.0f - 0.24f * 0.48f) * 0.82f : (1.0f - 0.12f * 0.48f);
            tapSkyResponse = max((tapResponse - 0.125f * scale) / 0.875f, 0.0f);
        }
        response += tapResponse * w2;
        skyContribution += tapEnv * tapSkyResponse * w2;
        materialWeight += w2;
    }
    if (materialWeight > 1.0e-4f) {
        response /= materialWeight;
        skyContribution /= materialWeight;
    } else {
        uint3 mat(uint(center.x) >> 10u, uint(center.y) >> 10u, uint(center.w) >> 8u);
        response = float3(mat & 255u) / 255.0f;
        response *= response;
        float3 env = float3(mat >> 8u) / 63.0f;
        env *= env * 4.0f;
        float3 skyResp = response;
        if (kind == iceReceiverKind) {
            const bool packed = roughness > 0.18f;
            const float scale = packed ? (1.0f - 0.24f * 0.48f) * 0.82f : (1.0f - 0.12f * 0.48f);
            skyResp = max((response - 0.125f * scale) / 0.875f, 0.0f);
        }
        skyContribution = env * skyResp;
    }

    // Keep the material's footprint in source pixels when the water grid grows.
    float radius = (0.85f + roughness * 1.75f) * (2.0f * float(extent.y) / dimensions.y);
    int step = roughness > 0.30f ? max(1, int(round(radius))) : 1;
    float3 radiance = 0.0f;
    float valid = 0.0f;
    float total = 0.0f;
    int2 midpoint = int2(round(p));
    for (int y = -1; y <= 1; ++y) {
        for (int x = -1; x <= 1; ++x) {
            int2 tap = clamp(midpoint + int2(x, y) * step, int2(0), extent - 1);
            float4 neighbor = float4(receiver.read(uint2(tap)));
            if (receiverKind(neighbor) != kind) continue;
            float w = (1.0f - smoothstep(tolerance * 0.5f, tolerance * 1.5f, abs(neighbor.z - center.z)))
                * smoothstep(0.89f, 0.99f, dot(receiverNormal(neighbor), normal))
                * exp2(-dot(float2(tap) - p, float2(tap) - p) / (radius * radius));
            float4 hit = float4(reflections.read(uint2(tap)));
            radiance += hit.rgb * hit.a * w;
            valid += hit.a * w;
            total += w;
        }
    }
    if (valid <= 0.001f) discard_fragment();
    float up = dot(position, view.viewUp.xyz);
    float horizontal = length(position - up * view.viewUp.xyz);
    float envFog = saturate((length(position) - view.fogRange.x) / max(view.fogRange.y - view.fogRange.x, 1.0e-5f));
    float renderFog = saturate((horizontal - view.fogRange.z) / max(view.fogRange.w - view.fogRange.z, 1.0e-5f));
    float fog = saturate(max(envFog, renderFog) * view.fogColor.a);
    // Replace only the material's reflected environment. The existing
    // terrain body, local highlights and the scene fog stay in the target.
    float confidence = valid / max(total, 0.08f);
    float3 delta = ((radiance / valid) * response - skyContribution) * (confidence * (1.0f - fog));
    return half4(half3(delta), 0.0h);
}

fragment half4 metallum_reflection_opaque_resolve(ReflectionTileVertex input [[stage_in]],
        texture2d<float, access::read> receiver [[texture(0)]],
        depth2d<float, access::read> opaqueDepth [[texture(1)]],
        texture2d<half, access::read> reflections [[texture(2)]],
        constant ReflectionView &view [[buffer(0)]]) {
    return resolveOpaqueReflection(input.position, receiver, opaqueDepth, reflections, view);
}
