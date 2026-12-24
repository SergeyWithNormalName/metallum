#ifndef METALLUM_TERRAIN_ENVIRONMENT_H
#define METALLUM_TERRAIN_ENVIRONMENT_H

#include "MetallumTerrainLighting.h"
#include "MetallumTerrainMaterial.h"

namespace metallum_terrain {
using namespace metal;

enum : uint {
    terrainCloudShadowTexture = 12,
    terrainSunShadowTexture0 = 13,
    terrainSunShadowTexture1 = 14,
    terrainSunShadowTexture2 = 15,
};
constant float terrainInversePi = 0.31830988618f;

struct TerrainSunQuality {
    uint cascadeCount; // Zero uses the unspecialized environment packet policy.
    bool singleCompare;
};

inline float terrainTransmissionPcf(float2 uv, float depth, float texel, bool narrow,
        depth2d<float> map, sampler compareSampler) {
    // Integrate every parity of the shadow map at any subtexel phase.
    // The narrow filter is a sliding 2x2 box.
    if (narrow) {
        float2 d = float2(0.5f, -0.5f) * texel;
        return 0.25f * (map.sample_compare(compareSampler, uv + d.xx, depth)
                + map.sample_compare(compareSampler, uv - d.xx, depth)
                + map.sample_compare(compareSampler, uv + d, depth)
                + map.sample_compare(compareSampler, uv - d, depth));
    }
    // Shift a [1,2,1]/4 tent by the subtexel phase f. The four weights
    // [1-f, 2-f, 1+f, f]/4 give each parity exactly half the energy.
    // Fold neighboring pairs into two hardware comparisons per axis.
    float2 p = uv * float(map.get_width()) - 0.5f;
    float2 f = fract(p);
    float2 center = floor(p) + 0.5f;
    float2 right = 1.0f + 2.0f * f;
    float2 a = (center - (1.0f - f) / (4.0f - right)) * texel;
    float2 b = (center + 1.0f + f / right) * texel;
    float2 t = right * 0.25f;
    float top = mix(map.sample_compare(compareSampler, a, depth),
                    map.sample_compare(compareSampler, float2(b.x, a.y), depth), t.x);
    float bottom = mix(map.sample_compare(compareSampler, float2(a.x, b.y), depth),
                       map.sample_compare(compareSampler, b, depth), t.x);
    return mix(top, bottom, t.y);
}

inline float terrainShadowPcf(
        float3 coordinate, float4 texelAndBias, bool singleCompare, depth2d<float> map, sampler compareSampler) {
    if (any(coordinate < 0.0f) || any(coordinate > 1.0f)) return 1.0f;
    float depth = coordinate.z + max(texelAndBias.y, 0.0f);
    if ((terrainFeatures & (1u << 8)) != 0u) {
        return terrainTransmissionPcf(coordinate.xy, depth, texelAndBias.x, singleCompare, map, compareSampler);
    }
    if (singleCompare) return map.sample_compare(compareSampler, coordinate.xy, depth);

    float texel = max(texelAndBias.x, 0.000001f) * max(texelAndBias.w, 0.5f);
    float lit = 0.0f;
    for (int y = -1; y <= 1; ++y) {
        for (int x = -1; x <= 1; ++x) {
            float2 uv = saturate(coordinate.xy + float2(float(x), float(y)) * texel);
            lit += map.sample_compare(compareSampler, uv, depth);
        }
    }
    return lit * (1.0f / 9.0f);
}

inline float terrainCascadeVisibility(
        uint cascade, float3 viewPosition, float3 normal,
        constant TerrainEnvironment &environment, TerrainSunQuality quality,
        depth2d<float> shadow0, sampler sampler0, depth2d<float> shadow1, sampler sampler1,
        depth2d<float> shadow2, sampler sampler2) {
    float normalBias = max(environment.cascadeNormalBias[cascade], max(environment.texelAndBias.z, 0.0f));
    float4 offsetPosition = float4(viewPosition + normal * normalBias, 1.0f);
    float4 clip;
    if (cascade == 0u) {
        clip = environment.shadowFromView[0] * offsetPosition;
    } else if (quality.cascadeCount == 2u || cascade == 1u) {
        clip = environment.shadowFromView[1] * offsetPosition;
    } else {
        clip = environment.shadowFromView[2] * offsetPosition;
    }
    if (!(abs(clip.w) > 0.000001f) || !isfinite(clip.w)) return 1.0f;

    float3 coordinate = clip.xyz / clip.w;
    coordinate.xy = coordinate.xy * 0.5f + 0.5f;
    float4 texelAndBias = environment.texelAndBias;
    bool singleCompare = quality.singleCompare || (quality.cascadeCount == 0u && texelAndBias.w <= 0.0f);
    if (cascade == 0u) {
        return terrainShadowPcf(coordinate, texelAndBias, singleCompare, shadow0, sampler0);
    }
    if (quality.cascadeCount == 2u || cascade == 1u) {
        return terrainShadowPcf(coordinate, texelAndBias, singleCompare, shadow1, sampler1);
    }
    return terrainShadowPcf(coordinate, texelAndBias, singleCompare, shadow2, sampler2);
}

inline float terrainSunVisibility(
        float3 viewPosition, float3 normal, constant TerrainEnvironment &environment, TerrainSunQuality quality,
        depth2d<float> shadow0, sampler sampler0, depth2d<float> shadow1, sampler sampler1,
        depth2d<float> shadow2, sampler sampler2) {
    if (environment.contract.x != 1u || (environment.contract.w & 1u) == 0u) return 1.0f;
    uint cascadeCount = quality.cascadeCount == 2u ? 2u : clamp(environment.contract.y, 2u, 3u);
    float viewDepth = max(-viewPosition.z, 0.0f);
    uint cascade = viewDepth <= environment.cascadeSplits.x ? 0u
            : viewDepth <= environment.cascadeSplits.y ? 1u : 2u;
    if (cascade >= cascadeCount || viewDepth > environment.cascadeSplits[cascadeCount - 1u]) return 1.0f;

    float visibility = terrainCascadeVisibility(cascade, viewPosition, normal, environment, quality,
            shadow0, sampler0, shadow1, sampler1, shadow2, sampler2);
    float split = environment.cascadeSplits[cascade];
    float previousSplit = cascade == 0u ? 0.0f : environment.cascadeSplits[cascade - 1u];
    float blendWidth = max((split - previousSplit) * environment.cascadeBlend[cascade], 0.0001f);
    float blend = smoothstep(split - blendWidth, split, viewDepth);
    if (blend <= 0.0f) return visibility;

    float nextVisibility = cascade + 1u < cascadeCount
            ? terrainCascadeVisibility(cascade + 1u, viewPosition, normal, environment, quality,
                    shadow0, sampler0, shadow1, sampler1, shadow2, sampler2)
            : 1.0f;
    return mix(visibility, nextVisibility, blend);
}

inline bool terrainSubmergedReceiver(uint packedMaterial, float receiverAlpha) {
    uint alpha = uint(round(saturate(receiverAlpha) * 255.0f));
    return (alpha >= 192u && alpha <= 254u) || (packedMaterial & 256u) != 0u;
}

struct TerrainWorldTransform {
    float3x3 worldFromView;
    int3 cameraBlock;
    float3 cameraFraction;
    uint voxelVersion;
};

inline float terrainCloudTransmittance(
        float3 viewPosition, constant TerrainEnvironment &environment,
        TerrainWorldTransform transform, texture2d<float> cloudShadow, sampler cloudSampler) {
    if (environment.cloudContract.x != 3u || (environment.cloudContract.w & 4u) == 0u) return 1.0f;
    uint mode = environment.cloudContract.y;
    if (mode == 0u || environment.cloudParams.z <= 0.005f) return 1.0f;

    float3 light = waterSafeNormal(transform.worldFromView * environment.directionAndFlags.xyz);
    if (light.y <= 0.001f) return 1.0f;
    float3 worldPosition = terrainWorldPosition(
            viewPosition, transform.worldFromView, transform.cameraBlock, transform.cameraFraction);
    float cloudHeight = environment.cloudParams.x;
    float thickness = environment.cloudParams.y;
    float top = cloudHeight + thickness;
    if (worldPosition.y >= top) return 1.0f;

    float targetHeight = mode == 2u ? cloudHeight + thickness * 0.5f : cloudHeight;
    if (worldPosition.y >= cloudHeight) targetHeight = top;
    float distance = (targetHeight - worldPosition.y) / light.y;
    if (distance < 0.0f) return 1.0f;
    float2 cloudWorld = worldPosition.xz + light.xz * distance;
    float2 shifted = cloudWorld + environment.cloudOffsetAndGridSize.xy;
    float2 uv = shifted / max(environment.cloudOffsetAndGridSize.zw, 1.0f);
    float transmittance = cloudShadow.sample(cloudSampler, uv).r;
    return mix(1.0f, transmittance, smoothstep(0.04f, 0.10f, light.y));
}

enum class TerrainGiAmbientMode : uint {
    Off, Baked, Dynamic, DynamicReference, DynamicDiagnostic
};

inline float3 terrainAmbient(
        constant TerrainEnvironment &environment, float4 incomingGi, float ambientOcclusion,
        TerrainGiAmbientMode mode) {
    float3 irradiance = max(environment.ambientRadiance.rgb, 0.0f) * ambientOcclusion;
    if (mode == TerrainGiAmbientMode::Off || saturate(incomingGi.w) <= 0.0f) return irradiance;

    // The incoming vertex field has already applied spatial confidence to its radiance.
    float3 incoming = max(incomingGi.rgb, 0.0f) * ambientOcclusion;
    if (mode == TerrainGiAmbientMode::Baked) return irradiance + incoming;
    bool contractActive = environment.materialContract.x == 2u;
    float saturation = contractActive ? clamp(environment.styleSurfaceAndWave.x, 0.0f, 2.0f) : 1.0f;
    float luminance = dot(incoming, float3(0.2126f, 0.7152f, 0.0722f));
    incoming = max(mix(float3(luminance), incoming, saturation), 0.0f);
    if (mode == TerrainGiAmbientMode::Dynamic) {
        float style = contractActive ? clamp(environment.styleLightingAndSss.x, 0.0f, 1.25f) : 1.0f;
        incoming = incoming * 3.0f * style;
    } else if (mode == TerrainGiAmbientMode::DynamicDiagnostic) {
        incoming *= 5.0f;
    }
    return irradiance + incoming;
}

// Low skylight in a metal enclosure comes from a narrow aperture.
// Attenuate broad illumination, keeping the directional shadow test separate.
inline float terrainSkyAperture(SurfaceKind kind, float sky) {
    sky = saturate(sky);
    return kind == SurfaceKind::Metal
            ? sky * mix(0.16f, 1.0f, smoothstep(0.15f, 0.96f, sky)) : sky;
}

struct TerrainDiffuseReceiver {
    float3 viewPosition;
    float3 normal;
    float3 shadowNormal;
    float3 albedo;
    float skyVisibility;
    float ambientOcclusion;
    float thinSssWeight;
    float receiverAlpha;
    uint packedMaterial;
};

template <bool Opaque = false>
inline float3 terrainEnvironmentDiffuse(
        TerrainDiffuseReceiver receiver, constant TerrainEnvironment &environment,
        TerrainWorldTransform transform, TerrainSunQuality quality, bool celestialDiffuse, bool thinSss,
        float4 incomingGi, TerrainGiAmbientMode giMode, WaterStyleProfile water,
        depth2d<float> shadow0, sampler sampler0, depth2d<float> shadow1, sampler sampler1,
        depth2d<float> shadow2, sampler sampler2, texture2d<float> cloudShadow, sampler cloudSampler,
        bool solid = false) {
    if (environment.contract.x != 1u || dot(receiver.normal, receiver.normal) == 0.0f) return float3(0.0f);

    float directSky = saturate(receiver.skyVisibility);
    float skyOcclusion = terrainSkyAperture(terrainSurfaceKind(receiver.packedMaterial), directSky);
    float3 worldUp = normalize(environment.worldUpAndMedium.xyz);
    float up = clamp(dot(receiver.normal, worldUp), -1.0f, 1.0f);
    // A wall sees half the sky plus diffuse ground bounce. Preserve the
    // calibrated upward and downward lobes, including transmitted leaf light.
    float side = solid ? 1.0f - abs(up) : 0.0f;
    // Minecraft propagates skylight linearly by block distance from any opening,
    // so a small hole in a closed room leaks high skyVisibility across walls.
    // Keep open-space and forest daylight intact while damping narrow apertures.
    float solidSky = solid
            ? min(skyOcclusion, directSky * mix(0.20f, 1.0f, smoothstep(0.20f, 0.94f, directSky)))
            : skyOcclusion;
    float lateralOpen = solid ? smoothstep(0.62f, 0.92f, directSky) : 0.0f;
    float groundOpen = solid ? smoothstep(0.80f, 0.98f, directSky) : 0.0f;
    float hemisphere = 0.30f + 0.70f * max(up, 0.0f) + 0.34f * side * lateralOpen;
    const float iceScatter = terrainIceMaterial(receiver.packedMaterial) && terrainWaterCameraUnderwater(environment)
            ? saturate(environment.cascadeBlend.w) : 0.0f;
    hemisphere = mix(hemisphere, max(hemisphere, 0.62f), iceScatter);
    float3 toLight = environment.directionAndFlags.xyz;
    float front = celestialDiffuse ? saturate(dot(receiver.normal, toLight)) : 0.0f;
    // Crossed plants use an upward diffuse normal. The geometric plane still
    // determines which side can transmit light, including at grazing angles.
    float back = celestialDiffuse && thinSss && receiver.thinSssWeight > 0.0f
            ? saturate(-dot(receiver.shadowNormal, toLight)) : 0.0f;
    bool receivesLight = directSky > 0.0f && (front > 0.0f || back > 0.0f);

    // The air-space cascade does not describe occlusion through a transparent water column.
    float sunVisibility = 1.0f;
    if (receivesLight && !terrainSubmergedReceiver(receiver.packedMaterial, receiver.receiverAlpha)) {
        float3 shadowNormal = receiver.shadowNormal;
        if (thinSss && dot(shadowNormal, toLight) < 0.0f) shadowNormal = -shadowNormal;
        sunVisibility = terrainSunVisibility(receiver.viewPosition, shadowNormal, environment, quality,
                shadow0, sampler0, shadow1, sampler1, shadow2, sampler2);
    } else if (solid && celestialDiffuse && !receivesLight
            && !terrainSubmergedReceiver(receiver.packedMaterial, receiver.receiverAlpha)) {
        // Unlit back-facing walls and ceilings inside an enclosure must not be
        // promoted to unoccluded sky when skylight shows surrounding cover.
        sunVisibility = groundOpen;
    }

    // A blocked sun ray says little about lateral sky visibility under trees.
    float skyShadow = mix(0.42f + 0.46f * side * lateralOpen, 1.0f, sunVisibility);
    float3 diffuse = terrainAmbient(environment, incomingGi, receiver.ambientOcclusion, giMode);
    diffuse += max(environment.skyIrradiance.rgb, 0.0f)
            * (solidSky * hemisphere * skyShadow * receiver.ambientOcclusion);
    // Approximate ground bounce where there is no GI. Use incident horizontal
    // irradiance and open-sky ground exposure, never inside enclosed rooms.
    if (solid && celestialDiffuse && giMode == TerrainGiAmbientMode::Off
            && !terrainSubmergedReceiver(receiver.packedMaterial, receiver.receiverAlpha)) {
        float bounce = 0.24f * saturate(dot(worldUp, toLight)) * side * solidSky * groundOpen;
        diffuse += max(environment.directionalRadiance.rgb, 0.0f) * (bounce * receiver.ambientOcclusion);
    }
    if (receivesLight && sunVisibility > 0.0f) {
        float cloud = terrainCloudTransmittance(receiver.viewPosition, environment, transform, cloudShadow, cloudSampler);
        const bool cameraUnderwater = environment.materialContract.z == 1u;
        float causticGain = 1.0f;
        if (!Opaque || cameraUnderwater || terrainSubmergedReceiver(receiver.packedMaterial, receiver.receiverAlpha)) {
            if (Opaque) {
                water = resolveWaterStyle(environment.materialContract.x, environment.styleWaterOptics0,
                        environment.styleWaterOptics1, environment.styleWaterOptics2, environment.styleWaterAbsorption,
                        environment.styleSurfaceAndWave, environment.styleWaterTimingExt);
            }
            causticGain = underwaterCausticGain(receiver.viewPosition, receiver.normal,
                    receiver.packedMaterial, receiver.receiverAlpha, transform.worldFromView,
                    transform.cameraBlock, transform.cameraFraction, transform.voxelVersion,
                    environment.materialContract.x, cameraUnderwater,
                    toLight, environment.directionalRadiance.rgb, environment.materialWeatherAndTime.w,
                    environment.materialWeatherAndTime.z, water);
        }
        float directionalWeight = front;
        if (thinSss && receiver.thinSssWeight > 0.0f) {
            // Apply the same bounded pigment and partial-cover response to
            // both faces. Completely blocked leaves still receive no sun.
            float peak = max(receiver.albedo.r, max(receiver.albedo.g, receiver.albedo.b));
            float gain = clamp(0.80f * rsqrt(max(peak, 0.001f)), 1.0f, 4.0f);
            float pigment = 1.0f + (gain - 1.0f) * min(0.5f * receiver.thinSssWeight, 0.36f);
            if (back > 0.0f) {
                float forward = saturate(dot(receiver.viewPosition, toLight)
                        * rsqrt(max(dot(receiver.viewPosition, receiver.viewPosition), 1e-6f)));
                // The forward lobe can approach, but never exceed, 80% of
                // direct light at the same incidence, even outside the cascades.
                float scatter = receiver.thinSssWeight * (1.0f + 1.35f * forward * forward) * gain;
                float transmitted = 0.80f * back * scatter / (1.0f + scatter);
                directionalWeight = max(directionalWeight, transmitted);
            }
            float cover = 1.0f + saturate(receiver.thinSssWeight) * (1.0f - sunVisibility);
            directionalWeight *= pigment * cover;
        }
        diffuse += max(environment.directionalRadiance.rgb, 0.0f)
                * (directSky * directionalWeight * sunVisibility * cloud * causticGain);
    }
    return receiver.albedo * diffuse * terrainInversePi;
}

// Project onto a tangent square. Roughness softens the corners and widens
// the shoulders, without replacing the solar or lunar disk by a point.
inline float terrainCelestialProfile(float3 ray, float3 light, float3 up, float roughness, bool moon) {
    float facing = dot(ray, light);
    if (facing <= 0.0f) return 0.0f;
    float3 axis = cross(up, light);
    if (dot(axis, axis) < 0.0001f) axis = cross(float3(0, 0, 1), light);
    axis = waterSafeNormal(axis);
    float2 p = float2(dot(ray, axis), dot(ray, cross(light, axis))) / max(facing, 0.1f);
    float blur = clamp(roughness * roughness, 0.005f, 0.36f);
    float size = (moon ? 0.050f : 0.075f) + blur * 0.45f;
    float2 q = abs(p) / size;
    float edge = max(q.x, q.y) + 0.065f * min(q.x, q.y) * min(q.x, q.y);
    float penumbra = clamp(0.12f + 0.45f * blur / size, 0.13f, 0.92f);
    float core = 1.0f - smoothstep(1.0f - penumbra, 1.0f + penumbra, edge);
    float shoulder = 1.0f / (1.0f + dot(q, q));
    return core * 0.72f + 0.28f * shoulder * shoulder;
}

// Analytical environment shared by material reflections and transmission.
inline float3 terrainEnvironmentLookup(
        float3 direction, float3 normal, float roughness, float celestialShape, bool celestial,
        constant TerrainEnvironment &environment) {
    float3 scattered = waterSafeNormal(mix(direction, normal, roughness * 0.55f));
    if (dot(scattered, scattered) == 0.0f) scattered = direction;
    float3 up = normalize(environment.worldUpAndMedium.xyz);
    float hemisphere = saturate(dot(scattered, up) * 0.5f + 0.5f);
    float sharpSky = mix(0.12f, 0.86f, hemisphere);
    float skyFactor = mix(sharpSky, 0.49f, roughness * 0.80f);
    float3 radiance = max(environment.ambientRadiance.rgb, 0.0f) * terrainInversePi
            + max(environment.skyIrradiance.rgb, 0.0f) * skyFactor;

    float3 light = environment.directionAndFlags.xyz;
    if (celestial && dot(light, light) > 0.0f) {
        float safeRoughness = max(roughness, 0.045f);
        float exponent = clamp(2.0f / (safeRoughness * safeRoughness) - 2.0f, 2.0f, 384.0f);
        float profile = terrainCelestialProfile(direction, light, up, safeRoughness,
                (environment.contract.w & 2u) != 0u) * ((exponent + 2.0f) / 386.0f);
        radiance += max(environment.directionalRadiance.rgb, 0.0f) * (profile * celestialShape);
    }
    return radiance;
}

} // namespace metallum_terrain

#endif
