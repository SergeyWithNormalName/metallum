#ifndef METALLUM_TERRAIN_TRANSLUCENT_H
#define METALLUM_TERRAIN_TRANSLUCENT_H

#include "MetallumTerrainOpaqueOptics.h"
#include "MetallumGlossySceneTrace.h"

namespace metallum_terrain {

#include "MetallumTerrainWaterfall.h"

enum : uint {
    terrainSceneColorTexture = 6,
    terrainSceneDepthTexture = 7,
    terrainWaterStarsTexture = 8,
    terrainWaterReceiverTexture = 9,
    terrainWaterHitsTexture = 11,
    terrainWaterCloudCaptureTexture = 23,
    terrainGlassDepthPyramidTexture = 25,
    terrainPreGlassRadianceTexture = 26,
};

struct TerrainWaterSurface {
    float3 waveNormal;
    float2 motionPixels;
    float flatWorldY;
    bool top;
};

struct TerrainTranslucentSample {
    float4 color;
    float3 transmission;
    float reactive;
};

inline float terrainWaterNightSky(
        float skyVisibility, WaterStyleProfile style, constant TerrainEnvironment& env) {
    return waterNightSkyWeight(env.cloudContract.x == 3u && (env.cloudContract.w & 8u) != 0u,
            terrainWaterCameraUnderwater(env), (env.contract.w & 2u) != 0u,
            env.worldUpAndMedium.xyz, env.directionAndFlags.xyz, env.skyReflectionColorAndHorizonStrength.w,
            skyVisibility, style.enhanced > 0.5f ? saturate(env.styleWaterTimingExt.w) : 0.0f);
}

template<typename GlobalsPtr>
inline TerrainWaterSurface prepareTerrainWaterSurface(
        bool isWater, TerrainVertexOut in, thread TerrainFragmentSurface& surface,
        GlobalsPtr globals, constant TerrainEnvironment& env,
        TerrainWorldTransform world, WaterStyleProfile style, uint2 extent, bool warpAtlas,
        texture2d<float> atlas, sampler atlasSampler) {
    const float3 flat = surface.geometricNormal;
    const float time = env.materialContract.x == 2u ? env.materialWeatherAndTime.z : 0.0f;
    const float3 wave = isWater ? waterWaveNormal(in.viewPosition, flat, world.worldFromView,
            world.cameraBlock, world.cameraFraction, world.voxelVersion, style, time) : flat;
    const float3 worldWave = world.worldFromView * wave;
    // Keep derivatives in the quad, outside the water/tag and top-face branches.
    const float footprint = length(dfdx(worldWave)) + length(dfdy(worldWave));
    const float2 worldXZ = (world.worldFromView * in.viewPosition).xz;
    const float2 worldDx = dfdx(worldXZ);
    const float2 worldDy = dfdy(worldXZ);
    const float flatY = (world.worldFromView * flat).y;
    TerrainWaterSurface water{wave, float2(0.0f), flatY, isWater && flatY > 0.90f};
    if (isWater && abs(flatY) > 0.90f) {
        const float stability = 1.0f - smoothstep(0.02f, 0.12f, footprint);
        const float side = flatY < 0.0f ? -1.0f : 1.0f;
        const float2 slope = (world.worldFromView * (wave - flat)).xz * side;
        const float2 motion = waterDisplacementPixels(slope * stability, worldDx, worldDy, extent);
        const float2 atlasOffset = surface.uvDx * motion.x + surface.uvDy * motion.y;
        const float4 sprite = waterSpriteRect(in.atlasUv, env.waterStillSpriteUv, env.waterFlowSpriteUv);
        const float3 warpedUv = warpWaterSpriteUv(
                in.atlasUv, atlasOffset, sprite, globals->texelSize, surface.uvDx, surface.uvDy);
        water.motionPixels = motion;
        if (warpedUv.z > 0.5f) {
            // Atlas warp and displaced scene transmission can be configured independently.
            if (warpAtlas) applyTerrainWaterAtlasSample(surface, in, warpedUv.xy, globals, atlas, atlasSampler);
        }
    }
    return water;
}

inline float3 unpackTerrainWaterReceiver(float2 packedNormal) {
    float3 normal(packedNormal, 1.0f - abs(packedNormal.x) - abs(packedNormal.y));
    normal.xy += select(float2(1.0f), float2(-1.0f), normal.xy >= 0.0f) * max(-normal.z, 0.0f);
    return normalize(normal);
}

constant uint terrainTranslucentIceReceiverKind = 6u;
constant uint terrainGlassReceiverKind = 7u;

inline uint2 packTerrainTranslucentReceiverNormal(float3 normal) {
    float2 oct = normal.xy / (abs(normal.x) + abs(normal.y) + abs(normal.z));
    if (normal.z < 0.0f) oct = (1.0f - abs(oct.yx)) * select(float2(-1.0f), float2(1.0f), oct >= 0.0f);
    return uint2(round((oct * 0.5f + 0.5f) * 1023.0f));
}

inline float4 resolveTerrainHybridSurface(
        float2 pixel, float depth, float3 flatNormal, float3 waveNormal,
        uint2 sceneExtent, texture2d<float> receivers, texture2d<float> hits, uint kind = 1u) {
    const uint2 extent(receivers.get_width(), receivers.get_height());
    if (any(extent < (sceneExtent + 1u) / 2u) || any(extent > sceneExtent)) return float4(0.0f);

    const float2 halfPixel = pixel * float2(extent) / float2(sceneExtent) - 0.5f;
    const int2 base = int2(floor(halfPixel));
    const float2 phase = fract(halfPixel);
    // Horizontal shoreline detail benefits from sharpening along X. In Y,
    // shifting a thin bank between rows must preserve its integrated light.
    const float2 fraction = float2(mix(phase.x, smoothstep(0.0f, 1.0f, phase.x),
            kind == 1u ? smoothstep(5.0f, 24.0f, depth) * 0.78f : 0.0f), phase.y);
    const float inverseDepth = 1.0f / depth;
    const float2 slope = float2(dfdx(inverseDepth), dfdy(inverseDepth)) * float2(sceneExtent) / float2(extent);
    // Center the gather on the four clamped taps, independent of the subpixel
    // phase. Misses have zero coverage and occluded taps are negative. Neither
    // contributes to sum.a, regardless of receiver depth or normal.
    if (kind == 1u && hits.get_width() == extent.x && hits.get_height() == extent.y) {
        constexpr sampler coverageSampler(coord::normalized, address::clamp_to_edge, filter::nearest);
        const float2 center = (float2(base) + 1.0f) / float2(extent);
        if (all(hits.gather(coverageSampler, center, int2(0), component::w) <= 0.0f)) return float4(0.0f);
    }
    const float tolerance = max(0.045f, depth * 0.0015f);
    float total = 0.0f;
    float coverageSum = 0.0f;
    float4 sum(0.0f);
    for (int tap = 0; tap < 4; ++tap) {
        const int2 delta(tap & 1, tap >> 1);
        const int2 texel = clamp(base + delta, int2(0), int2(extent) - 1);
        const float4 receiver = receivers.read(uint2(texel));
        if (((uint(receiver.w) >> 5u) & 7u) != kind) continue;
        const uint2 packed = kind == 1u ? uint2(0u) : uint2(receiver.xy);
        const float2 oct = kind == 1u ? receiver.xy : float2(packed & 1023u) * (2.0f / 1023.0f) - 1.0f;
        const float3 receiverNormal = unpackTerrainWaterReceiver(oct);
        const float3 rayNormal = kind == terrainGlassReceiverKind
            ? unpackTerrainWaterReceiver(float2(packed >> 10u) * (2.0f / 1023.0f) - 1.0f) : receiverNormal;
        const float normalWeight = smoothstep(0.35f, 0.72f, dot(receiverNormal, flatNormal))
                * mix(0.5f, 1.0f, smoothstep(0.45f, 0.94f, dot(rayNormal, waveNormal)));
        const float predictedInverseDepth = inverseDepth + dot(slope, float2(texel) - halfPixel);
        if (predictedInverseDepth <= 0.0f) continue;
        const float depthWeight = 1.0f - smoothstep(tolerance, tolerance * 2.0f,
                abs(receiver.z - 1.0f / predictedInverseDepth));
        const float2 weights = mix(1.0f - fraction, fraction, float2(delta));
        const float surfaceWeight = normalWeight * depthWeight;
        const float weight = weights.x * weights.y * surfaceWeight;
        const float4 hit = hits.read(uint2(texel));
        // Occlusion has no valid sample. A traced miss still participates.
        if (hit.a < 0.0f) continue;
        const float coverage = hit.a;
        const float4 premultiplied = float4(hit.rgb, 1.0f) * coverage;
        sum += premultiplied * weight;
        // Sharpen radiance only. Keep the true bilinear area for silhouettes.
        const float2 area = mix(1.0f - phase, phase, float2(delta));
        const float areaWeight = area.x * area.y * surfaceWeight;
        coverageSum += areaWeight * coverage;
        total += areaWeight;
    }
    if (coverageSum <= 0.0001f || total <= 0.0001f || sum.a <= 0.0f) return float4(0.0f);
    return float4(sum.rgb / sum.a, saturate(coverageSum / total));
}

// The RGB of Minecraft's sunrise fan is defined even at midnight.
// The shared water packet already carries the faded horizon weight.
inline float terrainWaterHorizonWeight(float twilight, float facing, float elevation) {
    const float band = 1.0f - smoothstep(0.025f, 0.55f, max(elevation, 0.0f));
    return band * saturate(twilight) * mix(0.08f, 1.0f, facing);
}

// A complete hit leaves zero weight for both sky and celestial lighting.
// Even one partially covered tap can leave a visible gap at the shoreline.
enum class TerrainWaterSky { Covered, Horizon, Analytic };

inline TerrainWaterSky terrainWaterSky(float hitCoverage, float skyCoverage, float normalY, uint4 clouds) {
    if (hitCoverage == 1.0f) return TerrainWaterSky::Covered;
    if (skyCoverage > 0.001f && clouds.x == 3u && (clouds.w & 8u) != 0u && normalY >= 0.60f)
        return TerrainWaterSky::Horizon;
    return TerrainWaterSky::Analytic;
}

inline float terrainWaterSquareCelestial(float3 reflected, float3 light, float3 worldUp) {
    const float3 celestial = waterSafeNormal(light);
    if (dot(celestial, celestial) == 0.0f) return 1.0f;
    float3 right = cross(worldUp, celestial);
    if (dot(right, right) < 0.0001f) right = cross(float3(0.0f, 0.0f, 1.0f), celestial);
    const float lengthSquared = dot(right, right);
    if (lengthSquared < 0.0001f) return 1.0f;
    right *= rsqrt(lengthSquared);
    const float3 up = cross(celestial, right);
    return 1.0f - smoothstep(0.030f, 0.046f, max(abs(dot(reflected, right)), abs(dot(reflected, up))));
}

inline float terrainWaterRayCloudTransmittance(
        float3 viewPosition, float3 worldRay, TerrainWorldTransform world,
        constant TerrainEnvironment& env, texture2d<float> cloudShadow, sampler cloudSampler) {
    const uint mode = env.cloudContract.y;
    if (env.cloudContract.x != 3u || (env.cloudContract.w & 4u) == 0u
            || mode == 0u || env.cloudParams.z <= 0.005f || worldRay.y <= 0.004f) return 1.0f;
    const float3 position = float3(world.cameraBlock) + world.cameraFraction + world.worldFromView * viewPosition;
    const float height = env.cloudParams.x;
    const float top = height + env.cloudParams.y;
    if (position.y >= top) return 1.0f;
    const float target = position.y >= height ? top : mode == 2u ? height + env.cloudParams.y * 0.5f : height;
    const float distance = (target - position.y) / worldRay.y;
    if (distance < 0.0f) return 1.0f;
    const float2 shifted = position.xz + worldRay.xz * distance + env.cloudOffsetAndGridSize.xy;
    const float2 uv = shifted / max(env.cloudOffsetAndGridSize.zw, 1.0f);
    return mix(1.0f, cloudShadow.sample(cloudSampler, uv).r, smoothstep(0.02f, 0.08f, worldRay.y));
}

constant float3 terrainWaterMoonPalette[8] = {
    {0.0037f, 0.0060f, 0.0137f}, {0.0242f, 0.0284f, 0.0395f},
    {0.0802f, 0.0931f, 0.1329f}, {0.1144f, 0.1356f, 0.1946f},
    {0.1746f, 0.2051f, 0.2918f}, {0.2789f, 0.3095f, 0.3763f},
    {0.4287f, 0.4793f, 0.6038f}, {0.6939f, 0.7758f, 1.0000f},
};
constant uint terrainWaterMoonPhaseRows[64] = {
    0x6bdfffu, 0x6fffafu, 0x73efafu, 0x4bebb7u, 0x6f6bfdu, 0x73edb7u, 0x6a36d4u, 0x6db4dbu,
    0x0017ffu, 0x00bfafu, 0x05afafu, 0x05abb7u, 0x052bfdu, 0x05adb7u, 0x00b6d4u, 0x0014dbu,
    0x0016ffu, 0x0016efu, 0x0016efu, 0x0014f7u, 0x0014fdu, 0x0016f7u, 0x0016d4u, 0x0014dbu,
    0x0002dbu, 0x000053u, 0x00000bu, 0x00000au, 0x00000bu, 0x00000bu, 0x000053u, 0x0002dbu,
    0x249249u, 0x200001u, 0x200001u, 0x200001u, 0x200001u, 0x200001u, 0x200001u, 0x249249u,
    0x699000u, 0x6c8000u, 0x640000u, 0x440000u, 0x640000u, 0x640000u, 0x688000u, 0x6d9000u,
    0xca2200u, 0xda4200u, 0xde3200u, 0xb63200u, 0xd9b200u, 0xda3200u, 0xd23200u, 0x6db200u,
    0xd7b200u, 0xdbc840u, 0xdfb8c8u, 0xb7e4c8u, 0xdb6508u, 0xdfb6c8u, 0x723640u, 0x6db200u,
};

inline float3 terrainWaterMoonTexel(int phase, int2 pixel) {
    pixel = clamp(pixel, 0, 7);
    const uint row = terrainWaterMoonPhaseRows[clamp(phase, 0, 7) * 8 + pixel.y];
    return terrainWaterMoonPalette[(row >> (uint(pixel.x) * 3u)) & 7u];
}

inline float3 sampleTerrainWaterMoon(float2 uv, int phase, float filterWidth) {
    const float2 texel = saturate(uv) * 8.0f - 0.5f;
    const int2 base = int2(floor(texel));
    float2 w = saturate((fract(texel) - 0.5f) / max(filterWidth, 0.08f) + 0.5f);
    w = w * w * (3.0f - 2.0f * w);
    return mix(mix(terrainWaterMoonTexel(phase, base), terrainWaterMoonTexel(phase, base + int2(1, 0)), w.x),
            mix(terrainWaterMoonTexel(phase, base + int2(0, 1)),
                    terrainWaterMoonTexel(phase, base + 1), w.x), w.y);
}

inline float3 terrainWaterCelestial(
        float3 position, float3 view, float3 wave, float3 flat, float openSky, float roughness,
        TerrainWorldTransform world, constant TerrainEnvironment& env,
        constant MetallumLightingParamsV1& lighting, texture2d<float> cloudShadow, sampler cloudSampler) {
    if (openSky <= 0.001f) return float3(0.0f);
    const float3 light = waterSafeNormal(world.worldFromView * env.directionAndFlags.xyz);
    if (light.y <= 0.001f) return float3(0.0f);
    const float3 stabilized = waterSafeNormal(mix(wave, flat, smoothstep(24.0f, 110.0f, -position.z) * 0.42f));
    float3 reflected = waterSafeNormal(world.worldFromView * reflect(-view, stabilized));
    if (reflected.y < 0.004f) {
        reflected.y = 0.004f;
        reflected = waterSafeNormal(reflected);
    }
    const float cosine = dot(reflected, light);
    if (cosine <= 0.25f) return float3(0.0f);

    const bool styled = env.materialContract.x == 2u;
    const float tilt = styled ? env.styleWaterTimingExt.z : 0.0f;
    const float3 orbit(0.0f, -sin(tilt), cos(tilt));
    const float3 right = waterSafeNormal(orbit - light * dot(orbit, light));
    if (dot(right, right) <= 0.0f) return float3(0.0f);
    const float2 plane = float2(dot(reflected, right), dot(reflected, cross(right, light))) / cosine;
    const float rain = styled ? saturate(env.materialWeatherAndTime.x) : 0.0f;
    const float thunder = styled ? saturate(env.materialWeatherAndTime.y) : 0.0f;
    const float weather = 1.0f - clamp(rain * 0.72f + thunder * 0.20f, 0.0f, 0.90f);
    const float visibility = openSky * smoothstep(0.0f, 0.09f, light.y) * weather
            * terrainWaterRayCloudTransmittance(position, reflected, world, env, cloudShadow, cloudSampler);
    if (visibility <= 0.001f) return float3(0.0f);
    const float pixelAngle = 2.0f / (max(lighting.projection[1][1], 0.5f) * max(float(lighting.extentAndClusterCap.y), 1.0f));
    const float3 radiance = max(env.directionalRadiance.rgb, 0.0f);
    if ((env.contract.w & 2u) != 0u) {
        const float2 uv = 0.5f - 0.5f * (plane / 0.050f);
        const float square = 2.0f * max(abs(uv.x - 0.5f), abs(uv.y - 0.5f));
        if (square > 3.2f) return float3(0.0f);
        const int phase = styled ? int(round(clamp(env.styleWaterTimingExt.y, 0.0f, 7.0f))) : 0;
        const float filter = clamp(pixelAngle * 80.0f * 1.15f + roughness * 2.2f, 0.14f, 0.85f);
        const float border = clamp(filter / 8.0f, 0.022f, 0.18f);
        const float core = 1.0f - smoothstep(1.0f - border, 1.0f + border, square);
        const float3 moon = core > 0.001f ? sampleTerrainWaterMoon(uv, phase, filter) : float3(0.0f);
        const float3 edge = sampleTerrainWaterMoon(clamp(uv, 0.06f, 0.94f), phase, max(filter, 0.45f));
        const float edgeLit = saturate(dot(edge, float3(0.2126f, 0.7152f, 0.0722f)) * 1.4f);
        const float distance = length(max(abs(uv - 0.5f) - 0.5f, 0.0f) * 2.0f);
        const float halo = exp(-distance * 2.2f) * (1.0f - smoothstep(1.2f, 2.2f, distance))
                * mix(0.04f, 0.24f, edgeLit);
        const float peak = max(radiance.r, max(radiance.g, radiance.b));
        const float3 tint = peak > 1e-5f ? radiance / peak : float3(0.90f, 0.94f, 1.0f);
        return (moon * (core * 1.35f) + float3(0.75f, 0.85f, 1.0f) * halo) * tint * visibility;
    }

    const float2 sunPlane = plane / 0.075f;
    const float radial = length(sunPlane);
    if (radial > 4.2f) return float3(0.0f);
    const float square = max(abs(sunPlane.x), abs(sunPlane.y));
    const float filter = clamp(pixelAngle * 14.0f + roughness, 0.03f, 0.35f);
    const float core = 1.0f - smoothstep(1.0f - filter, 1.0f + filter, square);
    float profile = mix(0.74f, 0.92f, 1.0f - smoothstep(0.66f, 0.82f, square));
    profile = mix(profile, 1.06f, 1.0f - smoothstep(0.42f, 0.58f, square));
    const float distance = mix(square, radial, smoothstep(1.0f, 2.2f, radial));
    const float corona = exp(-max(distance - 0.92f, 0.0f) * 1.75f)
            * (1.0f - smoothstep(2.0f, 4.2f, distance)) * 0.30f;
    return radiance * ((core * profile * 2.1f + corona) * visibility);
}

inline float terrainWaterStars(
        float3 flatRay, float3 incident, float3 worldNormal, float roughness,
        constant TerrainEnvironment& env, texture2d<float> stars, sampler starSampler) {
    const float light = env.styleLightingAndSss.w;
    const float clarity = 1.0f - smoothstep(0.09f, 0.42f, roughness);
    if (light <= 0.001f || clarity <= 0.001f || flatRay.y <= 0.025f) return 0.0f;
    const float3 worldRay = waterSafeNormal(mix(flatRay, reflect(incident, worldNormal), 0.38f * clarity));
    if (worldRay.y <= 0.025f) return 0.0f;

    // Undo the same +Z axis convention and orbit rotation as the captured star atlas.
    const float sine = env.ambientRadiance.w;
    const float cosine = env.skyIrradiance.w;
    const float3 ray(worldRay.z, cosine * worldRay.y - sine * worldRay.x,
            -sine * worldRay.y - cosine * worldRay.x);
    const float3 axes = abs(ray);
    float2 uv;
    float2 tile;
    if (axes.x >= max(axes.y, axes.z)) {
        const bool positive = ray.x >= 0.0f;
        uv = float2(positive ? -ray.z : ray.z, ray.y) / axes.x;
        tile = float2(positive ? 0.0f : 1.0f, 0.0f);
    } else if (axes.y >= axes.z) {
        const bool positive = ray.y >= 0.0f;
        uv = float2(ray.x, positive ? -ray.z : ray.z) / axes.y;
        tile = positive ? float2(2.0f, 0.0f) : float2(0.0f, 1.0f);
    } else {
        const bool positive = ray.z >= 0.0f;
        uv = float2(positive ? ray.x : -ray.x, ray.y) / axes.z;
        tile = float2(positive ? 1.0f : 2.0f, 1.0f);
    }
    const float2 atlasUv = (tile * 512.0f + 1.0f + (uv * 0.5f + 0.5f) * 510.0f) / float2(1536.0f, 1024.0f);
    return stars.sample(starSampler, atlasUv, level(0.0f)).r * light * clarity
            * smoothstep(0.025f, 0.12f, worldRay.y);
}

inline float4 terrainWaterCloudCapture(
        float3 viewPosition, float3 waterNormal, TerrainWorldTransform world, constant TerrainEnvironment& env,
        constant MetallumLightingParamsV1& lighting, texture2d<float> capture) {
    if (terrainWaterCameraUnderwater(env) || env.cloudContract.x != 3u || (env.cloudContract.w & 1u) == 0u
            || env.cloudContract.y == 0u || env.cloudParams.z <= 0.005f) return float4(0.0f);
    const float3 camera = float3(world.cameraBlock) + world.cameraFraction;
    const float3 receiver = camera + world.worldFromView * viewPosition;
    const float3 worldNormal = waterSafeNormal(world.worldFromView * waterNormal);
    const float3 incident = waterSafeNormal(receiver - camera);
    const float3 reflected = waterSafeNormal(reflect(incident, worldNormal));
    const float cloudHeight = env.cloudParams.x;
    if (reflected.y <= 0.02f || receiver.y >= cloudHeight) return float4(0.0f);
    const float distance = (cloudHeight - receiver.y) / reflected.y;
    if (distance <= 0.0f || !isfinite(distance)) return float4(0.0f);

    // Reproject through the mirror camera used to capture this layer.
    float3 mirrored = receiver + reflected * distance - camera;
    mirrored.y = -(mirrored.y - 2.0f * (receiver.y - camera.y));
    const float3x3 rotation(lighting.viewRotation[0].xyz, lighting.viewRotation[1].xyz, lighting.viewRotation[2].xyz);
    const float4 clip = lighting.projection * float4(rotation * mirrored, 1.0f);
    if (clip.w <= 1.0e-5f || !all(isfinite(clip))) return float4(0.0f);

    const float2 uv = clip.xy / clip.w * 0.5f + 0.5f;
    const float2 border = min(uv, 1.0f - uv);
    const float edge = min(border.x, border.y);
    const uint2 extent(capture.get_width(), capture.get_height());
    if (edge <= 0.0f || any(extent <= 1u)) return float4(0.0f);
    const float2 texel = clamp(uv, 0.001f, 0.999f) * float2(extent) - 0.5f;
    const uint2 lo = uint2(clamp(floor(texel), 0.0f, float2(extent - 1u)));
    const uint2 hi = min(lo + 1u, extent - 1u);
    const float2 fraction = fract(texel);
    const float4 top = mix(capture.read(lo), capture.read(uint2(hi.x, lo.y)), fraction.x);
    const float4 bottom = mix(capture.read(uint2(lo.x, hi.y)), capture.read(hi), fraction.x);
    const float4 cloud = mix(top, bottom, fraction.y);
    const float3 radiance = cloud.a > 1.0e-4f ? cloud.rgb / cloud.a : float3(0.0f);
    const float coverage = mix(cloud.a, smoothstep(0.035f, 0.70f, cloud.a), 0.55f);
    return float4(max(radiance, 0.0f), saturate(coverage * smoothstep(0.0f, 0.020f, edge)
            * saturate(env.cloudColorAndReflectionStrength.w)));
}

// The sky and horizon are already in the environment packet. This part
// of the water response needs no scene capture, cloud texture or ray query.
inline float3 terrainWaterSkyGradient(float3 direction, float skyCoverage,
        TerrainWorldTransform world, constant TerrainEnvironment& env) {
    const float3 light = world.worldFromView * env.directionAndFlags.xyz;
    const bool moonlit = (env.contract.w & 2u) != 0u;
    const float3 sun = moonlit ? -light : light;
    const float2 azimuth = direction.xz * rsqrt(max(dot(direction.xz, direction.xz), 0.01f));
    const float facing = smoothstep(-0.42f, 0.94f, azimuth.x * sign(sun.x));
    const float twilight = saturate(env.skyReflectionColorAndHorizonStrength.w);
    const float horizonWeight = terrainWaterHorizonWeight(twilight, facing, direction.y);
    const float elevation = abs(dot(env.worldUpAndMedium.xyz, env.directionAndFlags.xyz));
    const float night = moonlit ? smoothstep(0.03f, 0.32f, elevation) * (1.0f - twilight) : 0.0f;
    return mix(max(env.skyReflectionColorAndHorizonStrength.rgb, 0.0f),
              max(env.horizonReflectionColorAndCloudFogEnd.rgb, 0.0f), horizonWeight)
            * skyCoverage * mix(1.0f, 0.28f, night);
}

inline float4 composeTerrainWaterReflection(
        float3 viewPosition, float3 normal, float roughness, float openSky, float hitCoverage,
        float3 celestial, float3 reflected, float3 skyNormal, float ambientOcclusion, float3 reflectedScene,
        float skyCoverage, TerrainWaterSky skyMode, TerrainWorldTransform world,
        constant TerrainEnvironment& env, constant MetallumLightingParamsV1& lighting,
        bool useStars, texture2d<float> stars, sampler starSampler, texture2d<float> cloudCapture) {
    float3 sky(0.0f);
    if (skyMode == TerrainWaterSky::Horizon) {
        const float3 worldNormal = world.worldFromView * normal;
        const float3 incident = waterSafeNormal(world.worldFromView * viewPosition);
        const float3 direction = reflect(incident, worldNormal);
        sky = terrainWaterSkyGradient(reflect(incident, world.worldFromView * skyNormal), skyCoverage, world, env);
        if (useStars) sky += terrainWaterStars(direction, incident, worldNormal, roughness, env, stars, starSampler)
                * (0.58f * skyCoverage);
    } else if (skyCoverage > 0.0f) {
        const float shape = terrainWaterSquareCelestial(reflected, env.directionAndFlags.xyz, env.worldUpAndMedium.xyz);
        sky = terrainEnvironmentLookup(reflected, normal, roughness, shape, true, env)
                * ambientOcclusion * skyCoverage;
    }
    if (openSky > 0.001f) {
        const float4 cloud = terrainWaterCloudCapture(viewPosition, normal, world, env, lighting, cloudCapture);
        const float coverage = saturate(cloud.a * openSky);
        sky = mix(sky, max(cloud.rgb, 0.0f), coverage);
        celestial *= 1.0f - coverage;
    }
    return float4(mix(sky, reflectedScene, hitCoverage) + celestial, max(skyCoverage, hitCoverage));
}

struct TerrainWaterReflection {
    float3 radiance;
    float retention;
};

inline TerrainWaterReflection terrainWaterReflection(
        TerrainVertexOut in, float3 normal, float3 plane, float3 albedo, float roughness, float specularScale,
        float3 labPbrMetalF0, float dielectricF0, float wetness, float metalness,
        float ambientOcclusion, bool useHybrid, bool useStars, bool ambientOnly, bool celestialDirect,
        WaterStyleProfile style, TerrainWorldTransform world,
        constant TerrainEnvironment& env, constant MetallumLightingParamsV1& lighting,
        texture2d<float> receivers, texture2d<float> hits, texture2d<float> stars, sampler starSampler,
        texture2d<float> cloudCapture, texture2d<float> cloudMap, sampler cloudSampler) {
    if (terrainWaterCameraUnderwater(env)) return {float3(0.0f), 1.0f};
    const float3 view = waterSafeNormal(-in.viewPosition);
    if (dot(view, view) == 0.0f) return {float3(0.0f), 1.0f};
    const float skyVisibility = saturate(in.skyVisibility);
    const float openSky = smoothstep(0.20f, 0.85f, skyVisibility);
    const float3 toLight = env.directionAndFlags.xyz;
    const float3 f0 = terrainMaterialF0(albedo, labPbrMetalF0, dielectricF0, wetness, metalness);
    const float3 skyNormal = waterSkyNormal(plane, normal);
    const float3 skyFresnel = terrainSchlickFresnel(f0, max(dot(skyNormal, view), 0.0f));
    const float3 reflected = reflect(-view, normal);
    const float profile = 1.0f - roughness * 0.48f;
    const float styleWeight = mix(1.0f, 0.92f, style.preservesPreReflectionAppearance);
    const float skyStrength = style.enhanced > 0.5f ? saturate(env.styleWaterTimingExt.w) : 0.0f;
    const float skyCoverage = openSky * skyStrength;
    if (!terrainWaterReflectionSelected(env)) {
        const float coverage = skyCoverage * saturate(style.reflectionStrength);
        const float3 up = env.worldUpAndMedium.xyz;
        if (terrainWaterSky(0.0f, coverage, dot(normal, up), env.cloudContract) != TerrainWaterSky::Horizon)
            return {float3(0.0f), 1.0f};
        const float3 sky = terrainWaterSkyGradient(world.worldFromView * reflect(-view, skyNormal), coverage, world, env);
        return {sky * skyFresnel * profile * styleWeight,
                1.0f - saturate(skyFresnel.r * profile * coverage * style.reflectionBodyStrength)};
    }
    const float3 fresnel = terrainSchlickFresnel(f0, max(dot(normal, view), 0.0f));
    if (ambientOnly) {
        // Ambient terrain uses the analytic environment lobe without cloud, star or SSR capture.
        const float moonSky = (env.contract.w & 2u) != 0u ? 0.18f : 1.0f;
        const float3 ambientSky = terrainEnvironmentLookup(
                reflected, normal, roughness, 1.0f, false, env) * ambientOcclusion;
        return {ambientSky * fresnel * (openSky * moonSky * profile * styleWeight * specularScale), 1.0f};
    }

    const float3 flat = waterSafeNormal(transpose(world.worldFromView) * float3(0.0f, 1.0f, 0.0f));
    const float4 hit = useHybrid && receivers.get_width() > 1u ? resolveTerrainHybridSurface(
            in.position.xy, -in.viewPosition.z, flat, normal, lighting.extentAndClusterCap.xy, receivers, hits)
            : float4(0.0f);
    const float rain = env.materialContract.x == 2u ? saturate(env.materialWeatherAndTime.x) : 0.0f;
    const float3 reflectedScene = max(hit.rgb, 0.0f) * mix(0.98f, 0.86f, rain);
    const auto skyMode = terrainWaterSky(hit.a, skyCoverage, (world.worldFromView * normal).y, env.cloudContract);
    if (skyMode == TerrainWaterSky::Covered) {
        return {reflectedScene * fresnel * profile * styleWeight,
                1.0f - saturate(fresnel.r * profile * style.reflectionBodyStrength)};
    }
    const float celestialStyle = style.enhanced > 0.5f ? saturate(style.reflectionStrength) : 1.0f;
    const float3 celestial = celestialDirect
            ? terrainWaterCelestial(in.viewPosition, view, normal, flat, openSky, roughness,
                    world, env, lighting, cloudMap, cloudSampler) * (celestialStyle * (1.0f - hit.a))
            : float3(0.0f);
    const float4 optics = composeTerrainWaterReflection(in.viewPosition, normal, roughness, openSky, hit.a,
            celestial, reflected, skyNormal, ambientOcclusion, reflectedScene, skyCoverage, skyMode,
            world, env, lighting, useStars, stars, starSampler, cloudCapture);
    const float3 response = skyMode == TerrainWaterSky::Horizon ? mix(skyFresnel, fresnel, hit.a) : fresnel;
    float3 result = optics.rgb * response * profile * styleWeight;
    if (celestialDirect && skyVisibility * max(dot(normal, toLight), 0.0f) > 0.0f) {
        const float cloud = terrainCloudTransmittance(in.viewPosition, env, world, cloudMap, cloudSampler);
        const float gain = ((env.contract.w & 2u) != 0u ? 0.045f : 0.16f) * (1.0f - hit.a);
        const float3 radiance = max(env.directionalRadiance.rgb, 0.0f) * (skyVisibility * cloud * gain);
        result += terrainGgx(normal, view, toLight, radiance, f0, clamp(roughness, 0.115f, 0.28f), env);
    }
    return {result, 1.0f - saturate(response.r * profile * optics.a * style.reflectionBodyStrength)};
}

inline float3 terrainWaterArtisticTransmission(
        float3 albedo, TerrainVertexOut in, float3 normal, float transmissionWeight,
        float wetAlbedoScale, float3 absorption, float opticalDepth,
        bool ambientOnly, TerrainWorldTransform world, constant TerrainEnvironment& env) {
    if (transmissionWeight == 0.0f) return albedo * wetAlbedoScale;
    const float3 view = waterSafeNormal(-in.viewPosition);
    const float nDotV = max(abs(dot(normal, view)), 0.08f);
    float3 refracted = refract(-view, normal, 1.0f / 1.333f);
    if (dot(refracted, refracted) == 0.0f) refracted = -view;
    const float2 worldXZ = terrainWorldPosition(in.viewPosition, world.worldFromView,
            world.cameraBlock, world.cameraFraction).xz;
    const float time = env.materialContract.x == 2u ? env.materialWeatherAndTime.z : 0.0f;
    const float caustic = metallumWaterValueNoiseV1(worldXZ * 0.40f + float2(time * 0.35f, -time * 0.25f), 255);
    const float3 transmission = exp(-absorption * (opticalDepth / nDotV))
            * (1.0f + (caustic - 0.40f) * 0.10f);
    const float3 radiance = terrainEnvironmentLookup(
            waterSafeNormal(refracted), float3(0.0f), 0.05f, 1.0f, !ambientOnly, env);
    return mix(albedo, radiance * transmission, transmissionWeight * 0.78f);
}

inline void applyTerrainWaterMaterialBody(
        thread TerrainFragmentSurface& surface, TerrainVertexOut in, TerrainWaterSurface water,
        float transmissionWeight, float wetAlbedoScale, float3 absorption, float opticalDepth, float metalness,
        WaterStyleProfile style, bool ambientOnly, TerrainWorldTransform world,
        constant TerrainEnvironment& env) {
    const float3 canonical = surface.diffuseAlbedo;
    surface.shadingNormal = water.waveNormal;
    const bool underwater = terrainWaterCameraUnderwater(env);
    const bool analytical = underwater && style.enhanced > 0.5f && abs(water.flatWorldY) > 0.90f;
    const float above = (world.worldFromView * in.viewPosition).y;
    const float legacy = analytical ? 1.0f - smoothstep(0.0f, 0.55f,
            underwaterMediumFade(in.viewPosition, above, env.cascadeBlend.w)) : 1.0f;
    if (legacy > 0.0f) {
        const float3 transmitted = terrainWaterArtisticTransmission(
                canonical, in, water.waveNormal, transmissionWeight, wetAlbedoScale,
                absorption, opticalDepth, ambientOnly, world, env);
        surface.diffuseAlbedo = analytical ? mix(canonical, transmitted, legacy) : transmitted;
    }
    surface.color.rgb *= wetAlbedoScale;
    if (transmissionWeight > 0.0f) {
        constexpr float3 luma(0.2126f, 0.7152f, 0.0722f);
        const float gain = clamp(dot(max(surface.diffuseAlbedo, 0.0f), luma)
                / max(dot(canonical, luma), 0.02f), 0.90f, 1.10f);
        surface.color.rgb *= mix(1.0f, gain, style.refractionStrength);
        surface.diffuseAlbedo = canonical;
    }
    surface.diffuseAlbedo *= (1.0f - metalness * (surface.hasAuthoredSpecular ? 1.0f : 0.52f))
            * (1.0f - transmissionWeight);
}

inline void applyTerrainWaterReflection(
        thread TerrainFragmentSurface& surface, thread TerrainWaterReflection& reflection,
        bool top, float skyVisibility, WaterStyleProfile style, constant TerrainEnvironment& env) {
    if (terrainWaterCameraUnderwater(env)) return;
    if (top) surface.color.rgb = waterLowLight(surface.color.rgb, terrainWaterNightSky(skyVisibility, style, env),
            waterNightSkyLuma(env.skyReflectionColorAndHorizonStrength.rgb));
    if (reflection.retention >= 1.0f) return;
    const float body = surface.color.a * reflection.retention;
    surface.color.a = 1.0f - (1.0f - surface.color.a) * reflection.retention;
    const float inverseAlpha = 1.0f / max(surface.color.a, 1.0e-4f);
    surface.color.rgb *= body * inverseAlpha;
    surface.diffuseAlbedo *= body * inverseAlpha;
    reflection.radiance *= inverseAlpha;
}

inline float4 refractTerrainWaterfall(
        float4 color, TerrainVertexOut in, float3 flat, float2 depthGradient, bool frontFacing,
        WaterStyleProfile style, TerrainWorldTransform world, constant TerrainEnvironment& env,
        constant MetallumLightingParamsV1& lighting, thread WaterSceneMix& sceneMix,
        texture2d<float> sceneColor, sampler colorSampler, texture2d<float> sceneDepth, sampler depthSampler) {
    const float strength = env.styleWaterOptics0.w;
    if (!frontFacing || style.enhanced <= 0.5f || strength <= 0.0f
            || color.a <= 0.025f || color.a >= 0.995f) return color;
    const float4 flowRect = env.waterFlowSpriteUv;
    if (any(flowRect.zw <= flowRect.xy) || any(in.atlasUv < flowRect.xy) || any(in.atlasUv > flowRect.zw)) return color;
    const float visibility = metallumWaterfallVisibilityV1(in.viewPosition, flat);
    const uint2 size(sceneColor.get_width(), sceneColor.get_height());
    if (visibility <= 0.0f || any(size <= 1u) || any(size != uint2(sceneDepth.get_width(), sceneDepth.get_height()))) return color;

    const float2 extent = float2(size);
    const float2 uv = in.position.xy / extent;
    const float4x4 projection = lighting.projection;
    const float centerDistance = waterSceneDistance(sceneDepth.sample(depthSampler, uv, level(0.0f)).r, projection);
    const float separation = centerDistance + in.viewPosition.z;
    if (separation <= 0.06f) return color;
    const float clearance = smoothstep(0.06f, 0.65f, separation);
    const float3 up = transpose(world.worldFromView) * float3(0.0f, 1.0f, 0.0f);
    const float3 relativeWorld = world.worldFromView * in.viewPosition + world.cameraFraction;
    const float2 motion = metallumWaterfallMotionV1(relativeWorld, world.cameraBlock, up.xy * float2(1.0f, -1.0f),
            env.materialWeatherAndTime.z * style.waveSpeed, strength * clearance * visibility, extent);
    if (dot(motion, motion) < 0.04f) return color;
    const float2 targetPixel = in.position.xy + motion;
    const float border = metallumWaterfallBorderV1(targetPixel, extent);
    if (border <= 0.0f) return color;
    const float2 target = targetPixel / extent;
    const float4 taps = sceneDepth.gather(depthSampler, target);
    if (any(taps <= 0.00001f)) return color;
    const float nearest = waterSceneDistance(max(max(taps.x, taps.y), max(taps.z, taps.w)), projection);
    const float farthestPlane = waterSceneDistance(
            metallumWaterfallPlaneDepthV1(in.position.z, depthGradient, motion), projection);
    if (farthestPlane <= 0.0f || nearest - farthestPlane <= 0.06f) return color;
    const float weight = 0.8f * (1.0f - color.a) * border
            * smoothstep(0.06f, 0.35f, nearest - farthestPlane);
    const float3 refracted = sceneColor.sample(colorSampler, target, level(0.0f)).rgb;
    if ((env.contract.w & 8u) != 0u) {
        sceneMix.weight = weight;
        sceneMix.contribution = max(refracted, 0.0f) * weight;
    } else {
        const float3 original = sceneColor.sample(colorSampler, uv, level(0.0f)).rgb;
        color.rgb += mitigateUnormTransmission(color.rgb, (refracted - original) * (weight / color.a));
    }
    return color;
}

inline float4 finishTerrainWaterInterface(
        float4 color, float4 fog, TerrainVertexOut in, float3 flat, TerrainWaterSurface water,
        WaterStyleProfile style, TerrainWorldTransform world, constant TerrainEnvironment& env,
        constant MetallumLightingParamsV1& lighting, bool waterRefraction, bool frontFacing, float2 depthGradient,
        thread WaterSceneMix& sceneMix,
        texture2d<float> sceneColor, sampler colorSampler, texture2d<float> sceneDepth, sampler depthSampler) {
    const bool underwater = terrainWaterCameraUnderwater(env);
    float2 motion = water.motionPixels;
    if (underwater) {
        if (style.enhanced <= 0.5f || abs(water.flatWorldY) <= 0.90f) return color;
        const float aboveCamera = (world.worldFromView * in.viewPosition).y;
        color = underwaterInterface(color, in.viewPosition, flat, water.waveNormal,
                aboveCamera, in.skyVisibility, env.cascadeBlend.w,
                env.directionAndFlags.xyz, env.directionalRadiance.rgb, style);
        motion *= underwaterMediumFade(in.viewPosition, aboveCamera, env.cascadeBlend.w);
    } else if (!water.top) {
        if (waterRefraction && abs(water.flatWorldY) < 0.10f) {
            return refractTerrainWaterfall(color, in, flat, depthGradient, frontFacing, style, world, env,
                    lighting, sceneMix, sceneColor, colorSampler, sceneDepth, depthSampler);
        }
        return color;
    }
    if (!waterRefraction) return color;
    const bool styled = env.materialContract.x == 2u;
    const WaterTransmission transmission{
        styled && style.enhanced > 0.5f ? env.styleWaterOptics0.w : 0.0f,
        styled ? env.styleWaterAbsorption.w : 0.0f,
        env.skyIrradiance.g,
        terrainWaterNightSky(in.skyVisibility, style, env),
        waterNightSkyLuma(env.skyReflectionColorAndHorizonStrength.rgb),
        !underwater && (styled ? env.styleWaterOptics2.w > 0.5f
                : (style.enhanced > 0.5f && style.preservesPreReflectionAppearance < 0.5f)),
        (env.contract.w & 8u) != 0u,
        underwater, fog
    };
    return waterRefractScene(color, in.position.xy, in.viewPosition, flat, motion,
            lighting.projection, style, transmission, sceneMix, sceneColor, colorSampler, sceneDepth, depthSampler);
}

inline bool terrainGlassMaterial(uint material) {
    const uint tag = material & 0xffu;
    return tag == 0x86u || tag == 0xc6u || tag == 0xe6u;
}

inline bool terrainGlassSurface(uint material, float3 normal) {
    return terrainGlassMaterial(material) && dot(normal, normal) > 0.5f;
}

inline float terrainGlassFrame(uint tag, float alpha) {
    return tag == 0xc6u ? smoothstep(0.45f, 0.64f, alpha)
         : tag == 0xe6u ? smoothstep(0.53f, 0.80f, alpha) : smoothstep(0.22f, 0.96f, alpha);
}

inline float terrainGlassRoughness(float frame) { return mix(0.085f, 0.245f, frame); }

inline float3 terrainGlassNormal(float3 position, float3 flat, float frame, TerrainWorldTransform world) {
    const float3 worldNormal = world.worldFromView * flat;
    const float3 block = fract(world.worldFromView * position + world.cameraFraction);
    const float3 tangent = 1.0f - step(0.5f, abs(worldNormal));
    const float3 edge = min(block, 1.0f - block);
    const float3 bevel = (2.0f * step(0.5f, block) - 1.0f) * tangent
            * (1.0f - smoothstep(0.0f, 0.065f, edge));
    return normalize(flat + transpose(world.worldFromView) * bevel * (0.12f * frame));
}

inline float3 terrainGlassRefraction(
        float3 position, float2 pixel, float3 flat, float3 normal, float grazing, int2 extent,
        float4x4 projection, bool signedScene, texture2d<float> color, texture2d<float> depth) {
    if (any(extent <= 1) || -position.z <= 0.05f || !signedScene) return float3(0.0f);
    const float2 deflection = flat.xy * (1.05f * grazing) + (normal.xy - flat.xy) * 5.0f;
    const float amplitude = max(abs(deflection.x), abs(deflection.y));
    if (amplitude < 0.06f) return float3(0.0f);
    const int2 offset = int2(round(deflection / max(amplitude, 0.76f) * (amplitude > 1.35f ? 2.0f : 1.0f)));
    if (all(offset == 0)) return float3(0.0f);

    const int2 base = int2(pixel);
    const int2 target = base + offset;
    if (any(target < 0) || any(target >= extent)) return float3(0.0f);
    const float receiverDepth = -position.z;
    const float2 projectionScale(projection[0][0], projection[1][1]);
    const float3 ray(position.xy / receiverDepth + float2(offset) * 2.0f / (float2(extent) * projectionScale), -1.0f);
    const float denominator = dot(ray, flat);
    if (abs(denominator) < 0.00001f) return float3(0.0f);
    const float plane = dot(flat, position) / denominator;
    const float behind = waterSceneDistance(depth.read(uint2(target)).r, projection);
    const float originalDepth = waterSceneDistance(depth.read(uint2(base)).r, projection);
    if (plane <= 0.05f || behind <= plane + 0.035f || originalDepth <= receiverDepth + 0.035f) return float3(0.0f);

    const float3 delta = color.read(uint2(target)).rgb - color.read(uint2(base)).rgb;
    return clamp(delta, -0.12f, 0.12f)
            * (0.24f * min(amplitude, 1.0f) * smoothstep(0.035f, 0.25f, behind - plane));
}

inline float4 terrainGlassScreenReflection(
        float3 position, float2 pixel, float3 direction, int2 extent, float4x4 projection, bool hybrid,
        texture2d<float> color, sampler colorSampler, texture2d<float> depth, texture2d<float> pyramid) {
    const float4 hit = traceGlossyScene(position, pixel, direction, extent, projection, hybrid, depth, pyramid);
    if (hit.w <= 0.0f) return float4(0.0f);
    return float4(color.sample(colorSampler, hit.xy, level(0.0f)).rgb, hit.w);
}

struct TerrainGlassOptics {
    float3 normal;
    float roughness;
    float3 irradiance;
    float4 screen;
    float3 frameColor;
    float frameOpacity;
    float fresnel;
    float3 through;
    float visible;
    float3 refraction;
};

template<typename GlobalsPtr>
inline TerrainGlassOptics prepareTerrainGlassOptics(
        TerrainVertexOut in, const thread TerrainFragmentSurface& surface,
        float frame, float3 normal, bool hybrid, bool hasHybridReceivers, bool surfaceReflections, bool ambientOnly,
        GlobalsPtr globals, constant TerrainEnvironment& env,
        constant MetallumLightingParamsV1& lighting,
        texture2d<float> sceneColor, sampler colorSampler, texture2d<float> sceneDepth,
        texture2d<float> pyramid, float4 hybridHit) {
    const uint tag = in.material & 0xffu;
    const float3 view = waterSafeNormal(-in.viewPosition);
    const float nDotV = saturate(dot(normal, view));
    const float grazing = 1.0f - nDotV;
    const float grazingSquared = grazing * grazing;
    const float fresnel = 0.04f + 0.96f * grazingSquared * grazingSquared * grazing;
    const float path = 1.0f + 0.46f * grazingSquared;
    float3 base(0.994f);
    if (tag == 0xc6u) base = 0.14f + 0.81f * sqrt(saturate(surface.unlitAlbedo));
    if (tag == 0xe6u) base = 0.10f + 0.13f * sqrt(saturate(surface.unlitAlbedo));
    const float3 tint = pow(base, float3(path));
    const float frameOpacity = frame * (tag == 0x86u ? 0.58f : 0.19f);
    const float roughness = terrainGlassRoughness(frame);
    const float3 reflected = reflect(-view, normal);
    const float3 irradiance = surfaceReflections
            ? terrainEnvironmentLookup(reflected, normal, roughness, 1.0f, !ambientOnly, env)
                    * smoothstep(0.04f, 0.92f, in.skyVisibility)
            : float3(0.0f);
    const int2 extent(sceneColor.get_width(), sceneColor.get_height());
    float4 screen = hybridHit;
    if (surfaceReflections && !hasHybridReceivers && screen.a <= 0.0f && nDotV < 0.72f
            && (!hybrid || pyramid.get_width() > 1u)) {
        screen = terrainGlassScreenReflection(in.viewPosition, in.position.xy, reflected, extent,
                lighting.projection, hybrid, sceneColor, colorSampler, sceneDepth, pyramid);
        screen.a *= 1.0f - smoothstep(0.58f, 0.72f, nDotV);
    }
    screen.a *= 1.0f - 0.55f * frame;
    const float3 frameColor = max(surface.color.rgb,
            surface.unlitAlbedo * mix(0.07f, 0.46f, saturate(in.skyVisibility)));
    const float3 through = tint * ((1.0f - (surfaceReflections ? fresnel : 0.0f)) * (1.0f - frameOpacity));
    const float visible = saturate(1.0f - terrainFogBlend(in, globals));
    const float3 refraction = terrainGlassRefraction(in.viewPosition, in.position.xy, surface.geometricNormal,
            normal, grazing, extent, lighting.projection, (env.contract.w & 8u) != 0u, sceneColor, sceneDepth);
    return {normal, roughness, irradiance, screen, frameColor, frameOpacity, fresnel, through, visible, refraction};
}

inline TerrainTranslucentSample shadeTerrainGlass(const thread TerrainGlassOptics& optics, float3 lamps) {
    // A reflected background does not occlude the direct interface highlight.
    const float3 radiance = mix(optics.irradiance, optics.screen.rgb, optics.screen.a) * optics.fresnel
            + lamps * mix(1.0f, 0.76f, saturate(optics.screen.a)) + optics.frameColor * optics.frameOpacity;
    return {float4(radiance * optics.visible + optics.refraction * optics.through * optics.visible,
                   saturate(1.0f - dot(optics.through, float3(0.2126f, 0.7152f, 0.0722f)))),
            mix(float3(1.0f), optics.through, optics.visible), 0.86f};
}

} // namespace metallum_terrain

#endif
