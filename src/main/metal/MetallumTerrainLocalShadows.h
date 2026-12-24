#ifndef METALLUM_TERRAIN_LOCAL_SHADOWS_H
#define METALLUM_TERRAIN_LOCAL_SHADOWS_H

#include "MetallumTerrainLighting.h"

// Keep this inlining policy local to the opaque raster entry. The compute
// evaluator and other shader libraries retain their existing code generation.
#ifdef METALLUM_OPAQUE_RASTER_L6
#define METALLUM_OPAQUE_L6_INLINE __attribute__((always_inline)) inline
#else
#define METALLUM_OPAQUE_L6_INLINE inline
#endif

namespace metallum_terrain {

constant constexpr uint terrainLocalShadowRefsBuffer = 13;
constant constexpr uint terrainLocalShadowHitsBuffer = 14;
constant constexpr uint terrainLocalShadowProxiesBuffer = 15;
constant constexpr uint terrainLocalShadowParamsBuffer = 16;

struct TerrainLocalShadow {
    float4x4 worldFromView;
    int4 cameraBlockAndFlags;
    float4 cameraFractionAndMinTrans;
    uint4 caps;
    uint4 proxyAndFrame;
    int4 levelOriginAndSpan0;
    uint4 levelLayout0;
    int4 levelOriginAndSpan1;
    uint4 levelLayout1;
    int4 levelOriginAndSpan2;
    uint4 levelLayout2;
    uint4 contract;
    uint4 worldAndFlags;
};

struct TerrainVoxelProxy {
    float4 minWorldRelative;
    float4 maxWorldRelative;
};

struct TerrainVoxelProxies {
    TerrainVoxelProxy proxies[32];
};

static_assert(sizeof(TerrainLocalShadow) == 256, "L6 local shadow packet size");
static_assert(__builtin_offsetof(TerrainLocalShadow, caps) == 96, "L6 capacity offset");
static_assert(__builtin_offsetof(TerrainLocalShadow, contract) == 224, "L6 contract offset");
static_assert(sizeof(TerrainVoxelProxy) == 32, "Voxel proxy size");
static_assert(sizeof(TerrainVoxelProxies) == 1024, "Voxel proxy light mask offset");

inline float3x3 shadowWorldRotation(constant TerrainLocalShadow& shadow) {
    return float3x3(
            shadow.worldFromView[0].xyz, shadow.worldFromView[1].xyz, shadow.worldFromView[2].xyz);
}

inline bool segmentIntersectsProxy(
        float3 startWorldRelative,
        float3 endWorldRelative,
        float3 minimum,
        float3 maximum) {
    float3 delta = endWorldRelative - startWorldRelative;
    float entry = 0.0f;
    float exit = 1.0f;
    for (int axis = 0; axis < 3; ++axis) {
        if (abs(delta[axis]) <= 0.000001f) {
            if (startWorldRelative[axis] < minimum[axis]
                    || startWorldRelative[axis] > maximum[axis]) {
                return false;
            }
            continue;
        }
        float inverse = 1.0f / delta[axis];
        float first = (minimum[axis] - startWorldRelative[axis]) * inverse;
        float second = (maximum[axis] - startWorldRelative[axis]) * inverse;
        if (first > second) {
            float swap = first;
            first = second;
            second = swap;
        }
        entry = max(entry, first);
        exit = min(exit, second);
        if (entry > exit) {
            return false;
        }
    }
    if (all(startWorldRelative > minimum + float3(0.01f, 0.02f, 0.01f))
            && all(startWorldRelative < maximum - float3(0.01f, 0.01f, 0.01f))) {
        return false;
    }
    return exit >= 0.001f && entry < 0.999f;
}

METALLUM_OPAQUE_L6_INLINE bool proxyVisible(
        float3 startWorldRelative,
        float3 endWorldRelative,
        uint lightIndex,
        thread bool& failOpen,
        constant TerrainLocalShadow& shadow,
        device const TerrainVoxelProxies& proxies) {
    failOpen = false;
    uint proxyCount = shadow.proxyAndFrame.x;
    uint proxyCapacity = shadow.proxyAndFrame.y;
    if (proxyCapacity > 32u || proxyCount > proxyCapacity
            || lightIndex >= shadow.caps.w) {
        failOpen = true;
        return true;
    }
    if (proxyCount == 0u) {
        return true;
    }
    // Per-light masks follow the 32 fixed proxy records in the same buffer.
    const device uint* masks = reinterpret_cast<const device uint*>(proxies.proxies + 32);
    uint proxyMask = masks[lightIndex];
    if (proxyCount < 32u && (proxyMask >> proxyCount) != 0u) {
        failOpen = true;
        return true;
    }
    float3 segmentMinimum = min(startWorldRelative, endWorldRelative);
    float3 segmentMaximum = max(startWorldRelative, endWorldRelative);
    while (proxyMask != 0u) {
        uint proxyIndex = uint(ctz(proxyMask));
        proxyMask &= proxyMask - 1u;
        TerrainVoxelProxy proxy = proxies.proxies[proxyIndex];
        float3 minimum = proxy.minWorldRelative.xyz;
        float3 maximum = proxy.maxWorldRelative.xyz;
        uint2 proxyStableId = uint2(
                as_type<uint>(proxy.minWorldRelative.w),
                as_type<uint>(proxy.maxWorldRelative.w));
        if (!all(isfinite(minimum))
                || !all(isfinite(maximum))
                || any(minimum > maximum)
                || all(proxyStableId == uint2(0u))) {
            failOpen = true;
            return true;
        }
        // A segment cannot intersect an AABB outside its own conservative AABB.
        // Reject those proxies with six comparisons before the exact slab test;
        // equality remains included, so contact shadows and grazing rays survive.
        if (any(maximum < segmentMinimum)
                || any(minimum > segmentMaximum)) {
            continue;
        }
        if (segmentIntersectsProxy(
                startWorldRelative, endWorldRelative, minimum, maximum)) {
            return false;
        }
    }
    return true;
}

METALLUM_OPAQUE_L6_INLINE float3 cubeFaceUv(float3 direction) {
    float3 magnitude = abs(direction);
    float major = max(magnitude.x, max(magnitude.y, magnitude.z));
    if (!all(isfinite(direction))
            || !(major > 0.000001f) || isnan(major) || isinf(major)) {
        return float3(-1.0f);
    }
    if (magnitude.x >= magnitude.y && magnitude.x >= magnitude.z) {
        if (direction.x >= 0.0f) {
            return float3(0.0f, float2(-direction.z, -direction.y) / major);
        }
        return float3(1.0f, float2(direction.z, -direction.y) / major);
    }
    if (magnitude.y >= magnitude.z) {
        if (direction.y >= 0.0f) {
            return float3(2.0f, float2(direction.x, direction.z) / major);
        }
        return float3(3.0f, float2(direction.x, -direction.z) / major);
    }
    if (direction.z >= 0.0f) {
        return float3(4.0f, float2(direction.x, -direction.y) / major);
    }
    return float3(5.0f, float2(-direction.x, -direction.y) / major);
}

inline float3 cubeDirection(uint face, float2 uv) {
    if (face == 0u) {
        return float3(1.0f, -uv.y, -uv.x);
    }
    if (face == 1u) {
        return float3(-1.0f, -uv.y, uv.x);
    }
    if (face == 2u) {
        return float3(uv.x, 1.0f, uv.y);
    }
    if (face == 3u) {
        return float3(uv.x, -1.0f, -uv.y);
    }
    if (face == 4u) {
        return float3(uv.x, -uv.y, 1.0f);
    }
    if (face == 5u) {
        return float3(-uv.x, -uv.y, -1.0f);
    }
    return float3(0.0f);
}

METALLUM_OPAQUE_L6_INLINE bool isPartialReceiverSurface(
        float3 receiverWorldRelative,
        float3 receiverWorldNormal) {
    if (!all(isfinite(receiverWorldRelative))
            || !all(isfinite(receiverWorldNormal))) {
        return false;
    }
    float3 absoluteNormal = abs(receiverWorldNormal);
    float dominantNormal = max(
            absoluteNormal.x, max(absoluteNormal.y, absoluteNormal.z));
    if (!(dominantNormal > 0.000001f)) {
        return false;
    }
    float surfaceCoordinate = absoluteNormal.x >= absoluteNormal.y
            && absoluteNormal.x >= absoluteNormal.z
            ? receiverWorldRelative.x
            : absoluteNormal.y >= absoluteNormal.z ? receiverWorldRelative.y : receiverWorldRelative.z;
    float surfaceFraction = fract(surfaceCoordinate);
    const float fullBlockSurfaceEpsilon = 0.002f;
    return surfaceFraction > fullBlockSurfaceEpsilon
            && surfaceFraction < 1.0f - fullBlockSurfaceEpsilon;
}

METALLUM_OPAQUE_L6_INLINE float3 cachedTexelVisibility(
        uint baseHitIndex,
        uint cacheFaceEdge,
        uint face,
        int2 texel,
        float3 lightToReceiver,
        float receiverDistance,
        float3 receiverWorldNormal,
        device const uint2* hits) {
    if (face >= 6u || any(texel < int2(0))
            || any(texel >= int2(int(cacheFaceEdge)))) {
        return float3(0.0f);
    }
    float cacheFaceEdgeFloat = float(cacheFaceEdge);
    float2 texelUv = (float2(texel) + float2(0.5f))
            * (2.0f / cacheFaceEdgeFloat) - 1.0f;
    float3 cacheDirection = cubeDirection(face, texelUv);
    float cacheDirectionLengthSquared = dot(cacheDirection, cacheDirection);
    if (!(cacheDirectionLengthSquared > 0.000001f)
            || !all(isfinite(cacheDirection))) {
        return float3(0.0f);
    }
    cacheDirection *= rsqrt(cacheDirectionLengthSquared);
    float normalLengthSquared = dot(receiverWorldNormal, receiverWorldNormal);
    float planeDenominator = dot(receiverWorldNormal, cacheDirection);
    bool receiverPlaneValid = normalLengthSquared > 0.000001f
            && abs(planeDenominator) > 0.000001f;
    float receiverPlaneDistance = 0.0f;
    if (receiverPlaneValid) {
        receiverPlaneDistance = dot(receiverWorldNormal, lightToReceiver)
                / planeDenominator;
        receiverPlaneValid = !isnan(receiverPlaneDistance)
                && !isinf(receiverPlaneDistance)
                && receiverPlaneDistance > 0.0f;
    }
    uint texelIndex = (face * cacheFaceEdge + uint(texel.y))
            * cacheFaceEdge + uint(texel.x);
    uint firstHit = baseHitIndex + texelIndex * 4u;
    float3 visibility = float3(1.0f);
    for (uint layer = 0u; layer < 4u; ++layer) {
        uint2 packed = hits[firstHit + layer];
        float hitDistance = as_type<float>(packed.x);
        uint packedRgb = packed.y;
        if (isnan(hitDistance) || hitDistance < 0.0f
                || (packedRgb & 0xff000000u) != 0xff000000u) {
            return float3(0.0f);
        }
        float3 hitVisibility = float3(
                float(packedRgb & 255u),
                float((packedRgb >> 8u) & 255u),
                float((packedRgb >> 16u) & 255u)) * (1.0f / 255.0f);
        // This is a numerical coincidence tolerance, not a shadow bias. A broad
        // self-hit allowance makes a real caster just in front of the receiver look
        // like the receiver itself, visibly detaching its shadow (Peter-panning).
        // The tangent-plane test below already recognizes a cached ray landing on
        // the receiver surface; two millimetres only covers float/DDA ordering.
        const float receiverCoincidenceEpsilon = 0.002f;
        if (isinf(hitDistance)
                || receiverDistance <= hitDistance + receiverCoincidenceEpsilon) {
            return visibility;
        }
        // The cache stores one centre ray per cubemap texel.  A flat receiver can
        // therefore lie behind that ray's own first voxel hit even though no blocker
        // separates the actual receiver point from the light.  Recognize that shared
        // tangent plane before applying the cached attenuation; a real blocker is
        // materially in front of the receiver plane and remains shadowed.
        if (receiverPlaneValid
                && hitDistance + receiverCoincidenceEpsilon >= receiverPlaneDistance) {
            return visibility;
        }
        visibility = hitVisibility;
        if (!any(visibility > float3(0.0f))) {
            return float3(0.0f);
        }
    }
    return visibility;
}

METALLUM_OPAQUE_L6_INLINE uint3 resolveCubeTap(
        uint cacheFaceEdge,
        uint sourceFace,
        int2 logicalTexel) {
    bool tapInsideFace = all(logicalTexel >= int2(0))
            && all(logicalTexel < int2(int(cacheFaceEdge)));
    if (tapInsideFace) {
        return uint3(sourceFace, uint2(logicalTexel));
    }
    float cacheFaceEdgeFloat = float(cacheFaceEdge);
    float2 logicalUv = (float2(logicalTexel) + float2(0.5f))
            * (2.0f / cacheFaceEdgeFloat) - 1.0f;
    float3 tapDirection = cubeDirection(sourceFace, logicalUv);
    float3 tapFaceUv = cubeFaceUv(tapDirection);
    if (tapFaceUv.x < 0.0f || tapFaceUv.x >= 6.0f) {
        return uint3(6u, 0u, 0u);
    }
    uint tapFace = uint(tapFaceUv.x);
    int2 tapTexel = clamp(
            int2(floor((tapFaceUv.yz * 0.5f + 0.5f)
            * cacheFaceEdgeFloat)),
            int2(0),
            int2(int(cacheFaceEdge) - 1));
    return uint3(tapFace, uint2(tapTexel));
}

inline uint cubeTapId(uint3 tap, uint cacheFaceEdge) {
    if (tap.x >= 6u || tap.y >= cacheFaceEdge || tap.z >= cacheFaceEdge) {
        return 0xffffffffu;
    }
    return (tap.x * cacheFaceEdge + tap.z) * cacheFaceEdge + tap.y;
}

METALLUM_OPAQUE_L6_INLINE float3 resolvedTapVisibility(
        uint baseHitIndex,
        uint cacheFaceEdge,
        uint3 tap,
        float3 lightToReceiver,
        float receiverDistance,
        float3 receiverWorldNormal,
        device const uint2* hits) {
    if (tap.x >= 6u || tap.y >= cacheFaceEdge || tap.z >= cacheFaceEdge) {
        return float3(0.0f);
    }
    return cachedTexelVisibility(
            baseHitIndex,
            cacheFaceEdge,
            tap.x,
            int2(tap.yz),
            lightToReceiver,
            receiverDistance,
            receiverWorldNormal, hits);
}

METALLUM_OPAQUE_L6_INLINE bool tapProvesVisible(
        uint baseHitIndex,
        uint cacheFaceEdge,
        uint3 tap,
        float receiverDistance,
        device const uint2* hits) {
    if (tap.x >= 6u || tap.y >= cacheFaceEdge || tap.z >= cacheFaceEdge) {
        return false;
    }
    uint texelIndex = (tap.x * cacheFaceEdge + tap.z)
            * cacheFaceEdge + tap.y;
    uint firstHit = baseHitIndex + texelIndex * 4u;
    uint2 packed = hits[firstHit];
    float hitDistance = as_type<float>(packed.x);
    if (isnan(hitDistance) || hitDistance < 0.0f
            || (packed.y & 0xff000000u) != 0xff000000u) {
        return false;
    }
    const float receiverCoincidenceEpsilon = 0.002f;
    return isinf(hitDistance)
            || receiverDistance <= hitDistance + receiverCoincidenceEpsilon;
}

METALLUM_OPAQUE_L6_INLINE float3 nearestCachedVisibility(
        uint baseHitIndex,
        uint cacheFaceEdge,
        float3 lightToReceiver,
        float receiverDistance,
        float3 receiverWorldNormal,
        constant TerrainLocalShadow& shadow,
        device const uint2* hits) {
    if (!all(isfinite(lightToReceiver))
            || !(receiverDistance > 0.0001f)
            || isnan(receiverDistance) || isinf(receiverDistance)
            || (cacheFaceEdge != 8u && cacheFaceEdge != 16u
                    && cacheFaceEdge != 32u && cacheFaceEdge != 64u)) {
        return float3(0.0f);
    }
    uint faceTexels = cacheFaceEdge * cacheFaceEdge;
    uint pageHitCount = faceTexels * 6u * 4u;
    int atlasHitCountSigned = shadow.cameraBlockAndFlags.w;
    if (atlasHitCountSigned <= 0) {
        return float3(0.0f);
    }
    uint atlasHitCount = uint(atlasHitCountSigned);
    if (baseHitIndex > atlasHitCount
            || pageHitCount > atlasHitCount - baseHitIndex) {
        return float3(0.0f);
    }
    float3 faceUv = cubeFaceUv(lightToReceiver);
    if (faceUv.x < 0.0f || faceUv.x >= 6.0f) {
        return float3(0.0f);
    }
    uint face = uint(faceUv.x);
    float cacheFaceEdgeFloat = float(cacheFaceEdge);
    float2 texelPosition = (faceUv.yz * 0.5f + 0.5f)
            * cacheFaceEdgeFloat - float2(0.5f);
    int2 nearestTexel = clamp(
            int2(floor(texelPosition + float2(0.5f))),
            int2(0),
            int2(int(cacheFaceEdge) - 1));
    return cachedTexelVisibility(
            baseHitIndex, cacheFaceEdge, face, nearestTexel,
            lightToReceiver, receiverDistance, receiverWorldNormal, hits);
}

// Crossed vegetation has no receiver plane. Resolve a complete tap using
// radial depth and the cached cumulative RGB, preserving layer order and
// fail-closed handling. Decode the tint once, only if a partial hit survives.
METALLUM_OPAQUE_L6_INLINE float3 radialTapVisibility(
        uint baseHitIndex, uint tap, float distance, device const uint2* hits) {
    if (tap == 0xffffffffu) return float3(0.0f);
    const uint first = baseHitIndex + 4u * tap;
    uint color = 0xffffffffu;
    for (uint layer = 0u; layer < 4u; ++layer) {
        const uint2 packed = hits[first + layer];
        const float depth = as_type<float>(packed.x);
        if (isnan(depth) || depth < 0.0f || (packed.y & 0xff000000u) != 0xff000000u)
            return float3(0.0f);
        if (isinf(depth) || distance <= depth + 0.002f) break;
        color = packed.y;
        if (color == 0xff000000u) return float3(0.0f);
    }
    return float3(float(color & 255u), float((color >> 8u) & 255u),
                  float((color >> 16u) & 255u)) * (1.0f / 255.0f);
}

METALLUM_OPAQUE_L6_INLINE float3 filteredCachedVisibility(
        uint baseHitIndex,
        uint cacheFaceEdge,
        float3 lightToReceiver,
        float receiverDistance,
        float3 receiverWorldNormal,
        float3 nearestVisibility,
        constant TerrainLocalShadow& shadow,
        device const uint2* hits, bool radialOnly = false) {
    if (!all(isfinite(lightToReceiver))
            || !(receiverDistance > 0.0001f)
            || isnan(receiverDistance) || isinf(receiverDistance)
            || !all(isfinite(nearestVisibility))
            || any(nearestVisibility < float3(0.0f))
            || any(nearestVisibility > float3(1.0f))
            || (cacheFaceEdge != 8u && cacheFaceEdge != 16u
                    && cacheFaceEdge != 32u && cacheFaceEdge != 64u)) {
        return float3(0.0f);
    }
    uint faceTexels = cacheFaceEdge * cacheFaceEdge;
    uint pageHitCount = faceTexels * 6u * 4u;
    int atlasHitCountSigned = shadow.cameraBlockAndFlags.w;
    if (atlasHitCountSigned <= 0) {
        return float3(0.0f);
    }
    uint atlasHitCount = uint(atlasHitCountSigned);
    if (baseHitIndex > atlasHitCount
            || pageHitCount > atlasHitCount - baseHitIndex) {
        return float3(0.0f);
    }
    float3 faceUv = cubeFaceUv(lightToReceiver);
    if (faceUv.x < 0.0f || faceUv.x >= 6.0f) {
        return float3(0.0f);
    }
    uint face = uint(faceUv.x);
    float cacheFaceEdgeFloat = float(cacheFaceEdge);
    float2 texelPosition = (faceUv.yz * 0.5f + 0.5f)
            * cacheFaceEdgeFloat - float2(0.5f);
    int2 lowerTexel = int2(floor(texelPosition));
    float2 blend = texelPosition - float2(lowerTexel);
    float faceEdgeDistanceTexels = (1.0f - max(
            abs(faceUv.y), abs(faceUv.z))) * 0.5f * cacheFaceEdgeFloat;
    uint3 extraTap0;
    uint3 extraTap1;
    uint3 extraTap2;
    float3 extraWeight;
    float nearestWeight;
    if (faceEdgeDistanceTexels >= 1.5f) {
        // Here the full bilinear footprint is inside the source face and the
        // old smoothstep is exactly one. Keep the same four taps and ordered
        // accumulation while skipping seam remapping and dead triangle math.
        uint3 tap00 = uint3(face, uint2(lowerTexel));
        uint3 tap10 = uint3(face, uint2(lowerTexel + int2(1, 0)));
        uint3 tap01 = uint3(face, uint2(lowerTexel + int2(0, 1)));
        uint3 tap11 = uint3(face, uint2(lowerTexel + int2(1, 1)));
        float4 softWeight = float4(
                (1.0f - blend.x) * (1.0f - blend.y),
                blend.x * (1.0f - blend.y),
                (1.0f - blend.x) * blend.y,
                blend.x * blend.y);
        if (blend.x < 0.5f && blend.y < 0.5f) {
            nearestWeight = softWeight.x;
            extraTap0 = tap10;
            extraTap1 = tap01;
            extraTap2 = tap11;
            extraWeight = softWeight.yzw;
        } else if (blend.x >= 0.5f && blend.y < 0.5f) {
            nearestWeight = softWeight.y;
            extraTap0 = tap00;
            extraTap1 = tap01;
            extraTap2 = tap11;
            extraWeight = softWeight.xzw;
        } else if (blend.x < 0.5f) {
            nearestWeight = softWeight.z;
            extraTap0 = tap00;
            extraTap1 = tap10;
            extraTap2 = tap11;
            extraWeight = softWeight.xyw;
        } else {
            nearestWeight = softWeight.w;
            extraTap0 = tap00;
            extraTap1 = tap10;
            extraTap2 = tap01;
            extraWeight = softWeight.xyz;
        }
    } else {
        uint3 tap00 = resolveCubeTap(
                cacheFaceEdge, face, lowerTexel);
        uint3 tap10 = resolveCubeTap(
                cacheFaceEdge, face, lowerTexel + int2(1, 0));
        uint3 tap01 = resolveCubeTap(
                cacheFaceEdge, face, lowerTexel + int2(0, 1));
        uint3 tap11 = resolveCubeTap(
                cacheFaceEdge, face, lowerTexel + int2(1, 1));
        uint id00 = cubeTapId(tap00, cacheFaceEdge);
        uint id10 = cubeTapId(tap10, cacheFaceEdge);
        uint id01 = cubeTapId(tap01, cacheFaceEdge);
        uint id11 = cubeTapId(tap11, cacheFaceEdge);
        float4 bilinearWeight = float4(
                (1.0f - blend.x) * (1.0f - blend.y),
                blend.x * (1.0f - blend.y),
                (1.0f - blend.x) * blend.y,
                blend.x * blend.y);
        uint2 diagonal00And11 = uint2(min(id00, id11), max(id00, id11));
        uint2 diagonal10And01 = uint2(min(id10, id01), max(id10, id01));
        bool use00And11 = diagonal00And11.x < diagonal10And01.x
                || (diagonal00And11.x == diagonal10And01.x
                    && diagonal00And11.y <= diagonal10And01.y);
        float4 triangleWeight;
        if (use00And11 && blend.x >= blend.y) {
            triangleWeight = float4(
                    1.0f - blend.x, blend.x - blend.y, 0.0f, blend.y);
        } else if (use00And11) {
            triangleWeight = float4(
                    1.0f - blend.y, 0.0f, blend.y - blend.x, blend.x);
        } else if (blend.x + blend.y <= 1.0f) {
            triangleWeight = float4(
                    1.0f - blend.x - blend.y, blend.x, blend.y, 0.0f);
        } else {
            triangleWeight = float4(
                    0.0f, 1.0f - blend.y, 1.0f - blend.x,
                    blend.x + blend.y - 1.0f);
        }
        float interiorWeight = smoothstep(
                0.0f, 1.5f, faceEdgeDistanceTexels);
        float4 softWeight = mix(
                triangleWeight, bilinearWeight, interiorWeight);
        int2 nearestTexel = clamp(
                int2(floor(texelPosition + float2(0.5f))),
                int2(0),
                int2(int(cacheFaceEdge) - 1));
        uint nearestId = (face * cacheFaceEdge + uint(nearestTexel.y))
                * cacheFaceEdge + uint(nearestTexel.x);
        if (id00 == nearestId) {
            nearestWeight = softWeight.x;
            extraTap0 = tap10;
            extraTap1 = tap01;
            extraTap2 = tap11;
            extraWeight = softWeight.yzw;
        } else if (id10 == nearestId) {
            nearestWeight = softWeight.y;
            extraTap0 = tap00;
            extraTap1 = tap01;
            extraTap2 = tap11;
            extraWeight = softWeight.xzw;
        } else if (id01 == nearestId) {
            nearestWeight = softWeight.z;
            extraTap0 = tap00;
            extraTap1 = tap10;
            extraTap2 = tap11;
            extraWeight = softWeight.xyw;
        } else if (id11 == nearestId) {
            nearestWeight = softWeight.w;
            extraTap0 = tap00;
            extraTap1 = tap10;
            extraTap2 = tap01;
            extraWeight = softWeight.xyz;
        } else {
            return float3(0.0f);
        }
    }
    if (radialOnly) {
        // Use the same rotated seam footprint and nearest-first accumulation.
        const uint2 nearest = uint2(clamp(int2(floor(texelPosition + float2(0.5f))),
                int2(0), int2(int(cacheFaceEdge) - 1)));
        const uint nearestId = (face * cacheFaceEdge + nearest.y) * cacheFaceEdge + nearest.x;
        const float3 filtered = radialTapVisibility(
                    baseHitIndex, nearestId, receiverDistance, hits) * nearestWeight
                + radialTapVisibility(baseHitIndex, cubeTapId(extraTap0, cacheFaceEdge),
                    receiverDistance, hits) * extraWeight.x
                + radialTapVisibility(baseHitIndex, cubeTapId(extraTap1, cacheFaceEdge),
                    receiverDistance, hits) * extraWeight.y
                + radialTapVisibility(baseHitIndex, cubeTapId(extraTap2, cacheFaceEdge),
                    receiverDistance, hits) * extraWeight.z;
        return all(isfinite(filtered)) ? saturate(filtered) : float3(0.0f);
    }
    if (all(nearestVisibility == float3(1.0f))) {
        if (tapProvesVisible(
                baseHitIndex, cacheFaceEdge, extraTap0, receiverDistance, hits)) {
            if (tapProvesVisible(
                    baseHitIndex, cacheFaceEdge, extraTap1, receiverDistance, hits)) {
                if (tapProvesVisible(
                        baseHitIndex, cacheFaceEdge, extraTap2, receiverDistance, hits)) {
                    float3 allVisible = nearestVisibility * nearestWeight
                            + float3(1.0f) * extraWeight.x
                            + float3(1.0f) * extraWeight.y
                            + float3(1.0f) * extraWeight.z;
                    if (!all(isfinite(allVisible))) {
                        return float3(0.0f);
                    }
                    return clamp(allVisible, float3(0.0f), float3(1.0f));
                }
            }
        }
    }
    float3 visibility0 = resolvedTapVisibility(
            baseHitIndex, cacheFaceEdge, extraTap0,
            lightToReceiver, receiverDistance, receiverWorldNormal, hits);
    float3 visibility1 = resolvedTapVisibility(
            baseHitIndex, cacheFaceEdge, extraTap1,
            lightToReceiver, receiverDistance, receiverWorldNormal, hits);
    float3 visibility2 = resolvedTapVisibility(
            baseHitIndex, cacheFaceEdge, extraTap2,
            lightToReceiver, receiverDistance, receiverWorldNormal, hits);
    float3 visibility = nearestVisibility * nearestWeight
            + visibility0 * extraWeight.x
            + visibility1 * extraWeight.y
            + visibility2 * extraWeight.z;
    if (!all(isfinite(visibility))) {
        return float3(0.0f);
    }
    return clamp(visibility, float3(0.0f), float3(1.0f));
}

METALLUM_OPAQUE_L6_INLINE float shadowDistanceFade(float3 lightCameraRelative, float lightRadius,
        constant TerrainLocalShadow& shadow) {
    int4 outerOriginAndSpan = shadow.caps.y >= 3u
            ? shadow.levelOriginAndSpan2
            : shadow.levelOriginAndSpan1;
    float3 levelMinCameraRelative = float3(outerOriginAndSpan.xyz - shadow.cameraBlockAndFlags.xyz)
            - shadow.cameraFractionAndMinTrans.xyz;
    float3 levelMaxCameraRelative = levelMinCameraRelative + float3(float(outerOriginAndSpan.w));
    float3 distToMin = lightCameraRelative - levelMinCameraRelative;
    float3 distToMax = levelMaxCameraRelative - lightCameraRelative;
    float minDistToBoundary = min(min(distToMin.x, distToMax.x),
            min(min(distToMin.y, distToMax.y), min(distToMin.z, distToMax.z)));
    float fadeMargin = max(16.0f, float(outerOriginAndSpan.w) * 0.08f);
    float rawFade = 1.0f - clamp((minDistToBoundary - max(lightRadius, 0.0f)) / fadeMargin, 0.0f, 1.0f);
    return rawFade * rawFade * (3.0f - 2.0f * rawFade);
}

// The four taps of an interior bilinear footprint share one cube face.
// Mirror cachedTexelVisibility's tangent test on their first hits. Unresolved
// colored or partially transmissive taps still need the original layer walk.
METALLUM_OPAQUE_L6_INLINE bool interiorPlaneVisible(
        uint face, float2 uv, float3 normal, float numerator, float stop) {
    float3 direction = cubeDirection(face, uv);
    direction *= rsqrt(dot(direction, direction));
    const float denominator = dot(normal, direction);
    const bool valid = abs(denominator) > 0.000001f;
    const float plane = numerator / (valid ? denominator : 1.0f);
    return valid && isfinite(plane) && plane > 0.0f && stop >= plane;
}

METALLUM_OPAQUE_L6_INLINE bool binaryInteriorVisibility(
        uint baseHitIndex, uint edge, float3 lightToReceiver, float receiverDistance,
        float3 normal, constant TerrainLocalShadow& shadow, device const uint2* hits, thread float& result) {
    const uint pageHits = edge * edge * 24u;
    const int capacity = shadow.cameraBlockAndFlags.w;
    if (capacity <= 0 || baseHitIndex > uint(capacity) || pageHits > uint(capacity) - baseHitIndex
            || !isfinite(receiverDistance) || !(receiverDistance > 0.0001f)) return false;
    const float3 faceUv = cubeFaceUv(lightToReceiver);
    const float toEdge = (1.0f - max(abs(faceUv.y), abs(faceUv.z))) * 0.5f * float(edge);
    if (faceUv.x < 0.0f || faceUv.x >= 6.0f || toEdge < 1.5f) return false;
    const float2 position = (faceUv.yz * 0.5f + 0.5f) * float(edge) - 0.5f;
    const uint2 lower = uint2(position);
    const float2 f = position - float2(lower);
    const uint index = baseHitIndex + ((uint(faceUv.x) * edge + lower.y) * edge + lower.x) * 4u;
    const uint2 a = hits[index];
    const uint2 b = hits[index + 4u];
    const uint2 c = hits[index + 4u * edge];
    const uint2 d = hits[index + 4u * (edge + 1u)];
    const float4 depths = as_type<float4>(uint4(a.x, b.x, c.x, d.x));
    const uint4 colors(a.y, b.y, c.y, d.y);
    if (any(isnan(depths)) || any(depths < 0.0f)
            || any((colors & 0xff000000u) != 0xff000000u)) return false;
    const float4 stop = depths + 0.002f;
    bool4 visible = receiverDistance <= stop;
    // On crossed plants normal is zero. Their cache uses radial depth alone.
    if (!all(visible) && dot(normal, normal) > 0.000001f) {
        const uint face = uint(faceUv.x);
        const float4 uv = (float4(lower.xyxy) + float4(0.5f, 0.5f, 1.5f, 1.5f))
                * (2.0f / float(edge)) - 1.0f;
        const float numerator = dot(normal, lightToReceiver);
        visible = bool4(
                visible.x || interiorPlaneVisible(face, uv.xy, normal, numerator, stop.x),
                visible.y || interiorPlaneVisible(face, uv.zy, normal, numerator, stop.y),
                visible.z || interiorPlaneVisible(face, uv.xw, normal, numerator, stop.z),
                visible.w || interiorPlaneVisible(face, uv.zw, normal, numerator, stop.w));
    }
    if (any(select(colors, uint4(0xff000000u), visible) != 0xff000000u)) return false;
    const float4 weights((1.0f - f.x) * (1.0f - f.y), f.x * (1.0f - f.y),
                         (1.0f - f.x) * f.y, f.x * f.y);
    const float4 w = select(float4(0.0f), weights, visible);
    // Preserve the nearest-first summation used by filteredCachedVisibility.
    result = saturate(f.y < 0.5f ? w.x + w.y + w.z + w.w
            : (f.x < 0.5f ? w.z + w.x + w.y + w.w : w.w + w.x + w.y + w.z));
    return true;
}

METALLUM_OPAQUE_L6_INLINE float3 localShadowVisibility(
        float3 receiverCameraRelative,
        float3 receiverWorldRelative,
        float3 receiverWorldNormal,
        float3 lightCameraRelative,
        float lightRadius,
        uint4 shadowRef,
        constant TerrainLocalShadow& shadow,
        device const uint2* hits,
        float outsideCoverageVisibility = 1.0f, bool interiorFilter = false, bool radialOnly = false) {
    uint atlasByteOffset = shadowRef.y;
    uint atlasOffsetHigh = shadowRef.z;
    uint cacheFaceEdge = shadowRef.w;
    if (atlasOffsetHigh != 0u || (atlasByteOffset & 255u) != 0u
            || (cacheFaceEdge != 8u && cacheFaceEdge != 16u
                    && cacheFaceEdge != 32u && cacheFaceEdge != 64u)) {
        return float3(0.0f);
    }
    int3 cameraBlock = shadow.cameraBlockAndFlags.xyz;
    if (any(cameraBlock < int3(-500000000))
            || any(cameraBlock > int3(500000000))
            || !all(isfinite(receiverCameraRelative))
            || !all(isfinite(receiverWorldRelative))
            || !all(isfinite(receiverWorldNormal))
            || !all(isfinite(lightCameraRelative))
            || !all(isfinite(shadow.cameraFractionAndMinTrans.xyz))
            || any(shadow.cameraFractionAndMinTrans.xyz < float3(0.0f))
            || any(shadow.cameraFractionAndMinTrans.xyz >= float3(1.0f))) {
        return float3(0.0f);
    }
    float3 lightWorldRelative = shadow.cameraFractionAndMinTrans.xyz + lightCameraRelative;
    if (!all(isfinite(lightWorldRelative))) {
        return float3(0.0f);
    }
    float3 lightToReceiver = receiverWorldRelative - lightWorldRelative;
    float receiverDistance = length(lightToReceiver);
    float distanceFade = shadowDistanceFade(lightCameraRelative, lightRadius, shadow);
    float interior;
    if (interiorFilter && binaryInteriorVisibility(atlasByteOffset >> 3u, cacheFaceEdge,
            lightToReceiver, receiverDistance, receiverWorldNormal, shadow, hits, interior)) {
        return mix(float3(interior), float3(outsideCoverageVisibility), distanceFade);
    }
    float3 nearestVisibility = radialOnly ? float3(0.0f) : nearestCachedVisibility(
            atlasByteOffset >> 3u,
            cacheFaceEdge,
            lightToReceiver,
            receiverDistance,
            receiverWorldNormal, shadow, hits);
    // A resident L6 page is a discretized cubemap. Filtering must happen on
    // every valid page, not only on a later-selected brightest source: otherwise
    // overlapping local lights retain visibly pixelated shadow silhouettes.
    float3 softVisibility = filteredCachedVisibility(
            atlasByteOffset >> 3u,
            cacheFaceEdge,
            lightToReceiver,
            receiverDistance,
            receiverWorldNormal, nearestVisibility, shadow, hits, radialOnly);
    return mix(softVisibility, float3(outsideCoverageVisibility), distanceFade);
}

struct TerrainHalfDiffuseCapture {
    float highAlbedo;
    float weakAlbedoMin;
    float weakAlbedoMax;
    float weakError;
};

METALLUM_OPAQUE_L6_INLINE void accumulateHalfDiffuseWeakError(
        thread TerrainHalfDiffuseCapture& capture, float weakLightCutoff, float distanceSquared,
        float unshadowedBound, float receiverAlbedoMax) {
    if (!(capture.weakError < 0.004f)) return;
    const float cutoff = weakLightCutoff * smoothstep(9.0f, 49.0f, distanceSquared);
    const float unitBound = unshadowedBound / max(receiverAlbedoMax, 0.0001f);
    const float bottom = unitBound * capture.weakAlbedoMin;
    const float top = unitBound * capture.weakAlbedoMax;
    if (bottom < cutoff && top > 0.5f * cutoff) {
        const float error = top * (smoothstep(0.5f * cutoff, cutoff, top) - smoothstep(0.5f * cutoff, cutoff, bottom));
        capture.weakError += max(error, 0.0f);
    }
}

inline bool halfDiffuseClusterContains(device const ushort* indices, uint offset, uint count, uint lightIndex) {
    uint lo = 0u;
    uint hi = count;
    while (lo < hi) {
        uint middle = lo + (hi - lo) / 2u;
        if (indices[offset + middle] < lightIndex) {
            lo = middle + 1u;
        } else {
            hi = middle;
        }
    }
    return lo < count && indices[offset + lo] == lightIndex;
}

inline float denseReceiverConfidence(
        uint cluster, uint countCap, uint clusterCapacity,
        device const MetallumClusterHeaderV1* headers) {
    return cluster < clusterCapacity
            ? smoothstep(8.0f, 24.0f, float(min(headers[cluster].count, countCap)))
            : 0.0f;
}

inline float sampleDenseReceiverConfidence(
        float2 pixel, float viewDepth, constant MetallumLightingParamsV1& lighting,
        device const MetallumClusterHeaderV1* headers) {
    const uint3 grid = max(lighting.gridAndLightCount.xyz, uint3(1u));
    const float tileSize = float(max(lighting.capacitiesAndFlags.w, 1u));
    // Blend across cluster faces in the same coordinates used to select the
    // exact light list. A change in list length cannot cut a line in a shadow.
    const float3 center = clamp(float3(pixel / tileSize, clusterDepthCoordinate(viewDepth, lighting)) - 0.5f,
            float3(0.0f), float3(grid - 1u));
    const uint3 lower = uint3(center);
    const uint3 upper = min(lower + 1u, grid - 1u);
    const float3 blend = fract(center);
    const uint countCap = min(lighting.extentAndClusterCap.z, 256u);
    const uint clusterCapacity = lighting.capacitiesAndFlags.x;
    const uint2 y = uint2(lower.y, upper.y) * grid.x;
    const uint2 z = uint2(lower.z, upper.z) * (grid.x * grid.y);
    const float2 nearRows = float2(
            mix(denseReceiverConfidence(lower.x + y.x + z.x, countCap, clusterCapacity, headers),
                denseReceiverConfidence(upper.x + y.x + z.x, countCap, clusterCapacity, headers), blend.x),
            mix(denseReceiverConfidence(lower.x + y.y + z.x, countCap, clusterCapacity, headers),
                denseReceiverConfidence(upper.x + y.y + z.x, countCap, clusterCapacity, headers), blend.x));
    const float2 farRows = float2(
            mix(denseReceiverConfidence(lower.x + y.x + z.y, countCap, clusterCapacity, headers),
                denseReceiverConfidence(upper.x + y.x + z.y, countCap, clusterCapacity, headers), blend.x),
            mix(denseReceiverConfidence(lower.x + y.y + z.y, countCap, clusterCapacity, headers),
                denseReceiverConfidence(upper.x + y.y + z.y, countCap, clusterCapacity, headers), blend.x));
    return mix(mix(nearRows.x, nearRows.y, blend.y), mix(farRows.x, farRows.y, blend.y), blend.z);
}

template <bool Capture, bool FieldResidual, bool Adaptive = true, bool OpaqueRaster = false>
inline float3 evaluateClusteredDirectMode(
        float3 viewPosition,
        float3 normal,
        float3 shadowNormal,
        float3 albedo,
        float thinSssWeight,
        float2 pixel,
        float blockLight,
        constant TerrainEnvironment& environment,
        constant MetallumLightingParamsV1& lighting,
        device const MetallumGpuLightV1* lights,
        device const MetallumClusterHeaderV1* headers,
        device const ushort* indices,
        device const float4* worldLights,
        device const uint4* refs,
        constant TerrainLocalShadow& shadow,
        device const TerrainVoxelProxies& proxies,
        device const uint2* hits,
        uint residualCount,
        device const uint* residualIndices,
        float3 initialDirect,
        thread TerrainHalfDiffuseCapture& capture,
        bool cutout = false) {
    if (lighting.reserved0.w != 1u
            || lighting.capacitiesAndFlags.w != 64u
            || lighting.gridAndLightCount.z != 6u) {
        return float3(0.0f);
    }
    if (dot(normal, normal) == 0.0f) {
        return float3(0.0f);
    }

    uint activeLightCount = min(
            lighting.gridAndLightCount.w,
            lighting.capacitiesAndFlags.y);
    if (activeLightCount == 0u) {
        if (shadow.worldAndFlags.w == 1u) {
            return shadow.proxyAndFrame.x > 0u
                    ? float3(0.0f, 0.5f, 0.5f)
                    : float3(0.5f, 0.0f, 0.0f);
        }
        return float3(0.0f);
    }
    // L6 is an optional local-shadow refinement over an otherwise valid L3 batch.
    // Its packet can be absent during a voxel/world transition, so a bad L6
    // contract falls back to approximate direct light. Block sources on
    // terrain still need evidence of light reaching this receiver.
    bool localShadowContractValid = !(shadow.caps.x != 5u
            || shadow.worldAndFlags.z != 1u
            || shadow.caps.y == 0u
            || shadow.caps.y > 3u
            || shadow.caps.z == 0u
            || shadow.caps.z > 96u
            || shadow.caps.w != activeLightCount
            || shadow.caps.w > 4096u
            || any(shadow.contract.xy != lighting.frameIdAndGeneration.zw)
            || any(shadow.proxyAndFrame.zw != lighting.frameIdAndGeneration.xy)
            || shadow.proxyAndFrame.y > 32u
            || shadow.proxyAndFrame.x > shadow.proxyAndFrame.y);

    if (!all(isfinite(viewPosition))
            || !all(isfinite(normal))) {
        return float3(0.0f);
    }
    uint cluster = clusterIndex(pixel, -viewPosition.z, lighting);
    uint clusterCapacity = lighting.capacitiesAndFlags.x;
    if (cluster >= clusterCapacity) {
        if (shadow.worldAndFlags.w == 1u) {
            return shadow.proxyAndFrame.x > 0u
                    ? float3(0.0f, 0.5f, 0.5f)
                    : float3(0.5f, 0.0f, 0.0f);
        }
        return float3(0.0f);
    }

    MetallumClusterHeaderV1 header = headers[cluster];
    uint indexCapacity = lighting.capacitiesAndFlags.z;
    if (header.offset > indexCapacity
            || header.count > indexCapacity - header.offset) {
        if (shadow.worldAndFlags.w == 1u) {
            return shadow.proxyAndFrame.x > 0u
                    ? float3(0.0f, 0.5f, 0.5f)
                    : float3(0.5f, 0.0f, 0.0f);
        }
        return float3(0.0f);
    }

    uint countLimit = min(
            min(header.count, lighting.extentAndClusterCap.z),
            256u);

    if (localShadowContractValid
            && (!all(isfinite(shadow.cameraFractionAndMinTrans.xyz))
                    || any(shadow.cameraFractionAndMinTrans.xyz < float3(0.0f))
                    || any(shadow.cameraFractionAndMinTrans.xyz >= float3(1.0f)))) {
        localShadowContractValid = false;
    }
    // Receiver state is invariant across every candidate in this fragment. Keep
    // these matrix multiplies out of the potentially 256-light exact loop.
    float3 receiverCameraRelative = float3(0.0f);
    float3 receiverWorldRelative = float3(0.0f);
    float3 receiverWorldNormal = float3(0.0f);
    bool partialReceiverSurface = false;
    if (localShadowContractValid) {
        receiverCameraRelative = shadowWorldRotation(shadow) * viewPosition;
        receiverWorldRelative = shadow.cameraFractionAndMinTrans.xyz + receiverCameraRelative;
        receiverWorldNormal = shadowWorldRotation(shadow) * shadowNormal;
        if (!all(isfinite(receiverCameraRelative))
                || !all(isfinite(receiverWorldRelative))
                || !all(isfinite(receiverWorldNormal))) {
            localShadowContractValid = false;
        } else {
            partialReceiverSurface = isPartialReceiverSurface(receiverWorldRelative, receiverWorldNormal);
        }
    }
    const float3 absShadowNormal = abs(receiverWorldNormal);
    const bool axisAligned = max(absShadowNormal.x, max(absShadowNormal.y, absShadowNormal.z)) >= 0.999f;
    const bool diagonalCutout = cutout && localShadowContractValid && !axisAligned;
    // Crossed vegetation is absent from voxel occupancy. It can receive cached
    // shadows at sub-block positions without the partial-block self-hit exemption.
    const bool establishedReceiver = !partialReceiverSurface || diagonalCutout;
    // The cache already traces partial caster shapes. Its receiver-plane test
    // works on axis-aligned faces inside a block as well as on block boundaries.
    const bool canSampleShadow = localShadowContractValid
            && (establishedReceiver || (OpaqueRaster && axisAligned));
    const float3 occlusionNormal = diagonalCutout ? float3(0.0f) : receiverWorldNormal;
    // An uncached block emitter is not evidence of an unobstructed ray.
    // Terrain carries real block light, so a completely dark cell can reject
    // this fallback. Keep cached visibility and non-block sources independent.
    const bool limitStaticFallback = OpaqueRaster || (cutout
            && (!localShadowContractValid || partialReceiverSurface || diagonalCutout));
    const float staticFallback = smoothstep(0.0f, 1.0f / 15.0f, blockLight);

    float weakLightCutoff = 0.0f;
    float receiverAlbedoMax = 0.0f;
    if (Adaptive && (lighting.reserved0.z & 4u) != 0u
            && localShadowContractValid && !partialReceiverSurface && !diagonalCutout
            && thinSssWeight <= 0.0f && countLimit > 8u
            && shadow.worldAndFlags.w == 0u) {
        float receiverDistanceSquared = dot(viewPosition, viewPosition);
        float farWeight = smoothstep(64.0f, 400.0f, receiverDistanceSquared);
        float densityWeight = smoothstep(8.0f, 24.0f, float(countLimit));
        // Divide a linear-RGB error budget among all candidates. This upper bound
        // holds even if every candidate has a visible contribution.
        weakLightCutoff = 0.12f * farWeight * densityWeight / float(countLimit);
        float3 absoluteAlbedo = abs(albedo);
        receiverAlbedoMax = max(absoluteAlbedo.r, max(absoluteAlbedo.g, absoluteAlbedo.b));
    }

    float3 direct = initialDirect;
    float3 lightScale = blocklightScale(environment);
    bool hitEntityProxy = false;
    float denseStaticReceiverWeight = 0.0f;
    float denseStaticVisibility = 0.0f;
    if (Adaptive && (lighting.reserved0.z & 4u) != 0u
            && (lighting.reserved0.z & 8u) != 0u
            && localShadowContractValid && !partialReceiverSurface && !diagonalCutout
            && thinSssWeight <= 0.0f && countLimit > 0u
            && shadow.worldAndFlags.w == 0u
            && environment.contract.x == 1u
            && environment.contract.z == lighting.frameIdAndGeneration.z
            && all(environment.materialContract.xyz == uint3(2u, 0u, 0u))
            && !isnan(blockLight)
            && !isinf(blockLight)) {
        const float distanceWeight = smoothstep(16.0f, 64.0f, dot(viewPosition, viewPosition));
        if (distanceWeight > 0.0f) {
            denseStaticReceiverWeight = distanceWeight
                    * sampleDenseReceiverConfidence(pixel, -viewPosition.z, lighting, headers);
            denseStaticVisibility = smoothstep(0.0f, 0.75f, blockLight);
        }
    }
    const float backScale = !Capture && localShadowContractValid && establishedReceiver
            ? clamp(thinSssWeight, 0.0f, 3.0f) : 0.0f;
    const uint candidateLimit = FieldResidual ? residualCount : countLimit;
    for (uint candidate = 0u; candidate < candidateLimit; ++candidate) {
        uint lightIndex;
        if (FieldResidual) {
            lightIndex = residualIndices[candidate];
            if (!halfDiffuseClusterContains(indices, header.offset, countLimit, lightIndex)) continue;
        } else {
            lightIndex = indices[header.offset + candidate];
        }
        if (lightIndex >= activeLightCount || (Capture && (lights[lightIndex].metadata.w & 2u) == 0u)) {
            continue;
        }

        float4 lightPositionRadius = lights[lightIndex].positionRadius;
        float radius = max(lightPositionRadius.w, 0.0f);
        float3 toLight = lightPositionRadius.xyz - viewPosition;
        float distanceSquared = dot(toLight, toLight);
        if (radius <= 0.0f || distanceSquared >= radius * radius) {
            continue;
        }

        float inverseDistance = rsqrt(max(distanceSquared, 0.000001f));
        float signedNdotL = dot(normal, toLight * inverseDistance);
        const float nDotL = max(signedNdotL, -signedNdotL * backScale);
        if (nDotL <= 0.0f) continue;
        // A back-facing light needs a current READY page. Keep a single
        // reference fetch for both faces and reject before proxy traversal.
        const bool evaluateBackSss = signedNdotL < 0.0f;
        const uint4 shadowRef = (Capture || canSampleShadow) ? refs[lightIndex] : uint4(0u);
        if (evaluateBackSss && shadowRef.x != 1u) continue;
        // Reuse the reciprocal square root already issued for normalization on
        // the common path. Keep the original expression inside its epsilon guard.
        float distance = distanceSquared >= 0.000001f
                ? distanceSquared * inverseDistance
                : sqrt(max(distanceSquared, 0.0f));
        float range = max(1.0f - distance / radius, 0.0f);
        float attenuation = range * range;
        float3 radiance = lights[lightIndex].linearColorIntensity.rgb
                * lightScale;
        if (weakLightCutoff > 0.0f && distanceSquared > 9.0f
                && (lights[lightIndex].metadata.w & 2u) != 0u) {
            float peakRadiance = max(radiance.r, max(radiance.g, radiance.b));
            float unshadowedBound =
                    receiverAlbedoMax * peakRadiance * (attenuation * nDotL * 0.31830988618f);
            if (Capture) {
                accumulateHalfDiffuseWeakError(capture, weakLightCutoff, distanceSquared,
                        unshadowedBound, receiverAlbedoMax);
            }
            if (unshadowedBound < weakLightCutoff) {
                float lightFarWeight = smoothstep(9.0f, 49.0f, distanceSquared);
                float cutoff = weakLightCutoff * lightFarWeight;
                if (unshadowedBound <= 0.5f * cutoff) {
                    // A zero contribution needs neither the proxy test nor a cache read.
                    continue;
                }
                if (unshadowedBound < cutoff) {
                    // Preserve the real shadow through the entire fade. A fully
                    // blocked surface cannot acquire light by entering this path.
                    radiance *= smoothstep(0.5f * cutoff, cutoff, unshadowedBound);
                }
            }
        }
        const float fallback = limitStaticFallback
                && (lights[lightIndex].metadata.w & METALLUM_PREPARED_BLOCK_SOURCE_V1) != 0u
                ? staticFallback : 1.0f;
        float3 visibility = float3(fallback);
        bool evaluateShadow = any(radiance > 0.0f)
                && (Capture || canSampleShadow);
        if (evaluateShadow) {
            bool proxyFailOpen = false;
            float3 lightCameraRelative = worldLights[lightIndex].xyz;
            bool entityVisible = proxyVisible(
                    receiverCameraRelative,
                    lightCameraRelative,
                    lightIndex,
                    proxyFailOpen, shadow, proxies);

            if (!entityVisible) {
                hitEntityProxy = true;
                visibility = float3(0.0f);
            } else {
                uint shadowState = shadowRef.x;
                if (shadowState == 1u || shadowState == 2u) {
                    bool shadowPageUsable = shadowState == 1u;
                    float denseStaticWeight = 0.0f;
                    if (denseStaticReceiverWeight > 0.0f && shadowPageUsable
                            && (lights[lightIndex].metadata.w & 2u) != 0u) {
                        denseStaticWeight = denseStaticReceiverWeight
                                * smoothstep(9.0f, 49.0f, distanceSquared);
                    }
                    if (denseStaticWeight >= 1.0f) {
                        visibility = float3(denseStaticVisibility);
                    } else {
                        visibility = localShadowVisibility(
                                receiverCameraRelative,
                                receiverWorldRelative,
                                occlusionNormal,
                                lightCameraRelative,
                                radius,
                                shadowRef, shadow, hits, diagonalCutout && evaluateBackSss ? 0.0f : fallback,
                                Capture || OpaqueRaster, diagonalCutout);
                        if (denseStaticWeight > 0.0f) {
                            visibility = mix(visibility, float3(denseStaticVisibility), denseStaticWeight);
                        }
                    }
                } else if (shadowState != 0u) {
                    visibility = float3(0.0f);
                }
            }
        }
        float3 unshadowedContribution = albedo
                * radiance
                * (attenuation * nDotL * 0.31830988618f);
        direct += unshadowedContribution * visibility;
    }
    if (shadow.worldAndFlags.w == 1u) {
        if (hitEntityProxy) {
            direct += float3(1.0f, 0.0f, 1.0f);
        } else if (shadow.proxyAndFrame.x > 0u) {
            direct += float3(0.0f, 0.5f, 0.5f);
        } else {
            direct += float3(0.5f, 0.0f, 0.0f);
        }
    }
    return direct;
}

inline float3 evaluateClusteredDirect(
        float3 viewPosition, float3 normal, float3 albedo, float thinSssWeight,
        float2 pixel, float blockLight,
        constant TerrainEnvironment& environment, constant MetallumLightingParamsV1& lighting,
        device const MetallumGpuLightV1* lights, device const MetallumClusterHeaderV1* headers,
        device const ushort* indices, device const float4* worldLights, device const uint4* refs,
        constant TerrainLocalShadow& shadow, device const TerrainVoxelProxies& proxies,
        device const uint2* hits) {
    TerrainHalfDiffuseCapture unused{};
    return evaluateClusteredDirectMode<false, false>(
            viewPosition, normal, normal, albedo, thinSssWeight, pixel, blockLight,
            environment, lighting, lights, headers, indices, worldLights, refs, shadow, proxies, hits,
            0u, nullptr, float3(0.0f), unused);
}

}  // namespace metallum_terrain

#undef METALLUM_OPAQUE_L6_INLINE

#endif
