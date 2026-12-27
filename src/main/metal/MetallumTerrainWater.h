#ifndef METALLUM_TERRAIN_WATER_H
#define METALLUM_TERRAIN_WATER_H

#include <metal_stdlib>

namespace metallum_terrain {
using namespace metal;

namespace {
#include "MetallumWaterWaveCommon.h"
}

struct WaterStyleProfile {
    float enhanced;
    float preservesPreReflectionAppearance;
    float waveStrength;
    float reflectionStrength;
    float refractionStrength;
    float reflectionBodyStrength;
    float causticStrength;
    float roughness;
    float transmission;
    float opticalDepth;
    float3 absorption;
    float waveScale;
    float waveSpeed;
};

// EnvironmentShadowBindingAbi's water packets are already laid out as float4 rows.
inline WaterStyleProfile resolveWaterStyle(
        uint contract, float4 optics0, float4 optics1, float4 optics2,
        float4 absorption, float4 surfaceAndWave, float4 timing) {
    if (contract != 2u) {
        return {0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f,
                0.075f, 0.0f, 0.0f, float3(0.0f), 1.0f, 1.0f};
    }
    return {optics0.x, optics0.y, optics0.z, optics1.x, optics1.y, optics1.z,
            optics1.w, optics2.x, optics2.y, optics2.z, absorption.rgb,
            clamp(surfaceAndWave.w, 0.25f, 4.0f), clamp(timing.x, 0.0f, 3.0f)};
}

inline float3 waterSafeNormal(float3 normal) {
    float scale = max(abs(normal.x), max(abs(normal.y), abs(normal.z)));
    if (!(scale > 0.0f) || isinf(scale)) return float3(0.0f);
    float3 scaled = normal / scale;
    float lengthSquared = dot(scaled, scaled);
    if (!(lengthSquared > 0.0f) || !isfinite(lengthSquared)) return float3(0.0f);
    return scaled * rsqrt(lengthSquared);
}

inline MetallumWaterWaveStateV1 evaluateWaterWaves(WaterStyleProfile style, float2 worldXZ, float time) {
    return metallumEvaluateWaterWavesCoreV1(
            worldXZ, time, style.waveScale, style.waveSpeed,
            style.preservesPreReflectionAppearance > 0.5f || style.enhanced < 0.5f);
}

inline float3 terrainWorldPosition(
        float3 viewPosition, float3x3 worldFromView, int3 cameraBlock, float3 cameraFraction) {
    // Keep the camera block unwrapped. The noise lattice tiles independently of wave phase.
    return float3(cameraBlock) + (cameraFraction + worldFromView * viewPosition);
}

inline float3 waterWaveNormal(
        float3 viewPosition, float3 flatNormal, float3x3 worldFromView, int3 cameraBlock,
        float3 cameraFraction, uint voxelVersion, WaterStyleProfile style, float time) {
    if (voxelVersion != 5u || style.waveStrength <= 0.0f) return flatNormal;
    float3 worldNormal = waterSafeNormal(worldFromView * flatNormal);
    if (dot(worldNormal, worldNormal) == 0.0f || abs(worldNormal.y) < 0.55f) return flatNormal;

    float2 worldXZ = terrainWorldPosition(viewPosition, worldFromView, cameraBlock, cameraFraction).xz;
    MetallumWaterWaveStateV1 wave = evaluateWaterWaves(style, worldXZ, time);
    float distanceFade = 1.0f - smoothstep(28.0f, 112.0f, -viewPosition.z);
    bool preserveAppearance = style.preservesPreReflectionAppearance > 0.5f;
    float distortion = style.waveStrength * mix(0.45f, 1.0f, distanceFade)
            * (preserveAppearance ? 0.35f : 1.0f);
    worldNormal = metallumApplyWaterWaveSlopeV1(worldNormal, wave.totalSlope, distortion,
            wave.crest * (preserveAppearance ? 0.03f : 0.05f) * distortion);

    float3 perturbed = waterSafeNormal(transpose(worldFromView) * worldNormal);
    return dot(perturbed, perturbed) == 0.0f ? flatNormal : perturbed;
}

// The broad sky lobe averages across wave facets. Keep the resolved wave
// normal for scene hits, glints, atlas displacement and refraction.
inline float3 waterSkyNormal(float3 plane, float3 wave) {
    return normalize(mix(plane, wave, 0.12f));
}

inline float4 waterSpriteRect(float2 uv, float4 stillRect, float4 flowRect) {
    if (all(stillRect.zw > stillRect.xy) && all(uv >= stillRect.xy) && all(uv <= stillRect.zw)) {
        return stillRect;
    }
    if (all(flowRect.zw > flowRect.xy) && all(uv >= flowRect.xy) && all(uv <= flowRect.zw)) {
        return flowRect;
    }
    return float4(0.0f);
}

// XY contains the wrapped atlas coordinate. Z is one when the caller can resample safely.
inline float3 warpWaterSpriteUv(
        float2 uv, float2 offset, float4 rect, float2 pixelSize, float2 uvDx, float2 uvDy) {
    float2 span = rect.zw - rect.xy;
    if (any(span <= 0.0f) || any(uv < rect.xy) || any(uv > rect.zw)
            || any(pixelSize <= 0.0f) || !all(isfinite(offset))) {
        return float3(uv, 0.0f);
    }
    float2 offsetInTexels = offset / pixelSize;
    if (dot(offsetInTexels, offsetInTexels) < 0.000001f) return float3(uv, 0.0f);

    float footprint = max(length(uvDx / pixelSize), length(uvDy / pixelSize));
    float mip = max(0.0f, ceil(log2(max(footprint, 1.0f))));
    float2 inset = pixelSize * (1.0f + 0.75f * exp2(mip));
    if (any(inset * 2.0f >= span * 0.8f)) return float3(uv, 0.0f);

    float2 local = fract((uv - rect.xy + offset) / span);
    return float3(clamp(rect.xy + local * span, rect.xy + inset, rect.zw - inset), 1.0f);
}

// Use the same pixel-space displacement for the atlas and the depth-checked scene sample.
inline float2 waterDisplacementPixels(float2 slope, float2 worldDx, float2 worldDy, uint2 extent) {
    float determinant = worldDx.x * worldDy.y - worldDx.y * worldDy.x;
    if (abs(determinant) <= max(1e-12f, 1e-4f * length(worldDx) * length(worldDy))) {
        return float2(0.0f);
    }
    float2 worldOffset = -slope * 6.0f;
    worldOffset *= min(1.0f, 0.25f / max(length(worldOffset), 0.000001f));
    float2 pixels = float2(
            worldOffset.x * worldDy.y - worldOffset.y * worldDy.x,
            worldDx.x * worldOffset.y - worldDx.y * worldOffset.x) / determinant;
    float maxPixels = float(min(extent.x, extent.y)) * 0.025f;
    return pixels * min(1.0f, maxPixels / max(length(pixels), 0.0001f));
}

inline float underwaterMediumFade(float3 viewPosition, float aboveCamera, float blend) {
    if (!(dot(viewPosition, viewPosition) >= 0.000001f)) return 0.0f;
    float fade = smoothstep(0.0f, 0.5f, aboveCamera)
            * (1.0f - smoothstep(8.0f, 24.0f, aboveCamera)) * saturate(blend);
    return fade >= 0.0f && fade <= 1.0f ? fade : 0.0f;
}

// Use the same perturbed surface normal on both sides of the water.
inline float4 underwaterInterface(
        float4 surface, float3 viewPosition, float3 flatNormal, float3 waveNormal,
        float aboveCamera, float skyVisibility, float mediumBlend,
        float3 lightDirection, float3 directionalRadiance, WaterStyleProfile style) {
    if (!(aboveCamera >= 0.0f)) return surface;
    surface.a *= smoothstep(0.0f, 0.5f, aboveCamera);
    float mediumFade = underwaterMediumFade(viewPosition, aboveCamera, mediumBlend);
    if (mediumFade <= 0.0f) return surface;

    float coverage = metallumUnderwaterSurfaceCoverageV1(style.transmission);
    float3 slope = waveNormal - flatNormal * dot(waveNormal, flatNormal);
    // A small directional variation keeps the wave readable without a bright rim at the window edge.
    float directional = saturate(max(directionalRadiance.r, max(directionalRadiance.g, directionalRadiance.b)));
    float rangeFade = 1.0f - smoothstep(24.0f, 72.0f, -viewPosition.z);
    float lightWeight = saturate(skyVisibility) * directional * saturate(style.reflectionStrength)
            * mediumFade * rangeFade;
    surface.rgb *= 1.0f + 0.15f * lightWeight * clamp(dot(slope, lightDirection) * 4.0f, -1.0f, 1.0f);
    surface.a = mix(surface.a, coverage, mediumFade);
    return surface;
}

inline float underwaterCausticGain(
        float3 viewPosition, float3 normal, uint packedMaterial, float receiverAlpha,
        float3x3 worldFromView, int3 cameraBlock, float3 cameraFraction, uint voxelVersion,
        uint materialContract, bool cameraUnderwater, float3 lightDirection,
        float3 directionalRadiance, float waterSurfaceY, float time, WaterStyleProfile style) {
    if (materialContract != 2u || style.causticStrength <= 0.0f) return 1.0f;

    uint alphaByte = uint(round(saturate(receiverAlpha) * 255.0f));
    bool alphaDepth = alphaByte >= 192u && alphaByte <= 254u;
    bool receiverSubmerged = alphaDepth || (packedMaterial & 256u) != 0u;
    if ((!receiverSubmerged && !cameraUnderwater)
            || dot(directionalRadiance, float3(1.0f)) <= 0.0001f || voxelVersion != 5u) return 1.0f;

    float3 toLightWorld = waterSafeNormal(worldFromView * lightDirection);
    if (toLightWorld.y <= 0.001f) return 1.0f;

    float3 worldPosition = terrainWorldPosition(viewPosition, worldFromView, cameraBlock, cameraFraction);
    uint packedDepth = (packedMaterial >> 9u) & 63u;
    float depth = alphaDepth ? float(255u - alphaByte)
            : packedDepth > 0u ? float(packedDepth) : waterSurfaceY - worldPosition.y;
    if (depth <= 0.0f || !isfinite(depth)) return 1.0f;

    float3 refractedToLight = metallumWaterRefractedSunV1(toLightWorld);
    float3 worldNormal = waterSafeNormal(worldFromView * normal);
    float nDotRefracted = dot(worldNormal, refractedToLight);
    if (nDotRefracted <= 0.001f) return 1.0f;

    float orientation = saturate(nDotRefracted * 1.25f);
    float depthWeight = metallumWaterLightRangeV1(depth);
    float2 surfacePointXZ = worldPosition.xz + refractedToLight.xz * (depth / refractedToLight.y);
    MetallumWaterWaveStateV1 wave = evaluateWaterWaves(style, surfacePointXZ, time);
    float strength = depthWeight * orientation * 1.25f;
    float gain = clamp(1.0f + (wave.causticFocusing - 0.85f) * strength, 0.45f, 2.40f);
    return mix(1.0f, gain, style.causticStrength);
}

inline float waterNightSkyWeight(
        bool skyAvailable, bool cameraUnderwater, bool moonlit,
        float3 worldUp, float3 lightDirection, float twilight, float skyVisibility, float styleStrength) {
    if (!skyAvailable || cameraUnderwater || !moonlit) return 0.0f;
    float elevation = abs(dot(worldUp, lightDirection));
    float night = smoothstep(0.03f, 0.32f, elevation) * (1.0f - saturate(twilight));
    return styleStrength * smoothstep(0.20f, 0.85f, skyVisibility) * night;
}

inline float waterNightSkyLuma(float3 skyColor) {
    return dot(max(skyColor, 0.0f), float3(0.2126f, 0.7152f, 0.0722f)) * 0.28f;
}

inline float3 waterLowLight(float3 color, float nightWeight, float skyLuma) {
    if (nightWeight <= 0.001f) return color;
    float darkness = nightWeight * (1.0f - smoothstep(0.006f, 0.10f, skyLuma));
    float luminance = dot(color, float3(0.2126f, 0.7152f, 0.0722f));
    return mix(color, float3(luminance), 0.88f * darkness) * (1.0f - 0.90f * darkness);
}

struct WaterTransmission {
    float displacementStrength;
    float inscatterWeight;
    float skyIrradiance;
    float nightWeight;
    float skyLuma;
    bool shoreOptics;
    bool signedScene;
    bool underwater;
    float4 fog;
};

// Allow for quantization of HDR color and the low-resolution light shafts.
inline float waterfallBackgroundConfidence(float3 captured, float3 live) {
    float3 error = abs(captured - live) / max(max(captured, live), 0.01f);
    return 1.0f - smoothstep(0.02f, 0.12f, max(error.x, max(error.y, error.z)));
}

struct WaterSceneMix {
    float3 contribution;
    float weight;
};

inline float waterSceneDistance(float depth, float4x4 projection) {
    float denominator = depth + projection[2][2];
    if (depth <= 0.00001f || abs(denominator) <= 0.0000001f) return -1.0f;
    return abs(projection[3][2] / denominator);
}

inline float3 mitigateUnormTransmission(float3 surface, float3 delta) {
    float3 negativeRoom = max(surface, 0.0f);
    float3 positiveRoom = max(1.0f - surface, 0.0f);
    float3 limits = float3(1.0f);
    for (int channel = 0; channel < 3; ++channel) {
        if (delta[channel] < 0.0f) {
            limits[channel] = min(1.0f, negativeRoom[channel] / -delta[channel]);
        } else if (delta[channel] > 0.0f && surface[channel] <= 1.0f) {
            limits[channel] = min(1.0f, positiveRoom[channel] / delta[channel]);
        }
    }
    return delta * min(limits.r, min(limits.g, limits.b));
}

// Use the opaque snapshot, before other straight-alpha water is blended into the scene.
inline float4 waterRefractScene(
        float4 surface, float2 fragmentPosition, float3 viewPosition, float3 flatNormal,
        float2 motionPixels, float4x4 projection, WaterStyleProfile style, WaterTransmission transmission,
        thread WaterSceneMix& sceneMix,
        texture2d<float> sceneColor, sampler colorSampler, texture2d<float> sceneDepth, sampler depthSampler) {
    uint2 size = uint2(sceneColor.get_width(), sceneColor.get_height());
    float strength = transmission.displacementStrength;
    if (strength <= 0.0f || any(size <= 1u) || surface.a <= 0.025f || surface.a >= 0.995f
            || (transmission.underwater && dot(motionPixels, motionPixels) <= 0.000001f)) return surface;

    float2 extent = float2(size);
    float2 uv = fragmentPosition / extent;
    if (any(uv <= 0.0f) || any(uv >= 1.0f)) return surface;
    float waterDistance = -viewPosition.z;
    if (waterDistance <= 0.05f) return surface;
    float rawDepth = sceneDepth.sample(depthSampler, uv, level(0.0f)).r;
    float sceneDistance = waterSceneDistance(rawDepth, projection);
    // Above the surface a clear depth means the bed ran out before the
    // water did. At infinite path length only in-scattering survives.
    bool noBed = transmission.shoreOptics && rawDepth == 0.0f;
    bool skyBackground = transmission.underwater && rawDepth == 0.0f;
    if (!skyBackground && !noBed && sceneDistance <= 0.0f) return surface;
    float separation = noBed ? 28.0f : sceneDistance - waterDistance;
    if (!skyBackground && separation <= 0.01f) {
        if (transmission.shoreOptics) surface.a = 0.0f;
        return surface;
    }

    float depthAcrossSurface = separation * abs(dot(viewPosition, flatNormal) / waterDistance);
    float depthWeight = skyBackground ? saturate(2.0f * strength)
            : saturate(2.0f * strength * depthAcrossSurface) * smoothstep(0.02f, 0.50f, separation);
    float2 offset = motionPixels * depthWeight / extent;
    float2 refractedUv = uv + offset;
    float2 border = min(refractedUv, 1.0f - refractedUv) * extent;
    float confidence = smoothstep(1.0f, 4.0f, min(border.x, border.y));
    float3 original = sceneColor.sample(colorSampler, uv, level(0.0f)).rgb;
    float3 refracted = float3(0.0f);
    float validWeight = 0.0f;
    if (!noBed && confidence > 0.0f) {
        // Evaluate the water plane at the displaced ray, then reject foreground bilinear taps.
        float3 destinationRay = float3(viewPosition.xy / waterDistance
                + 2.0f * offset / float2(projection[0][0], projection[1][1]), -1.0f);
        float planeDenominator = dot(flatNormal, destinationRay);
        if (abs(planeDenominator) > 0.00001f) {
            float destinationWaterDistance = dot(flatNormal, viewPosition) / planeDenominator;
            if (destinationWaterDistance > 0.05f) {
                float2 texelPosition = refractedUv * extent - 0.5f;
                int2 baseTexel = int2(floor(texelPosition));
                float2 fraction = fract(texelPosition);
                for (int y = 0; y < 2; ++y) {
                    for (int x = 0; x < 2; ++x) {
                        uint2 texel = uint2(clamp(baseTexel + int2(x, y), int2(0), int2(size) - 1));
                        float tapDepth = sceneDepth.read(texel).r;
                        float distance = waterSceneDistance(tapDepth, projection);
                        float behindSurface = transmission.underwater && tapDepth == 0.0f ? 1.0f
                                : smoothstep(0.03f, 0.30f, distance - destinationWaterDistance);
                        float weight = (x == 0 ? 1.0f - fraction.x : fraction.x)
                                * (y == 0 ? 1.0f - fraction.y : fraction.y)
                                * behindSurface;
                        refracted += sceneColor.read(texel).rgb * weight;
                        validWeight += weight;
                    }
                }
            }
        }
    }

    confidence *= smoothstep(0.30f, 0.95f, validWeight);
    if (confidence > 0.0f && validWeight > 0.0f) {
        refracted /= max(validWeight, 0.00001f);
    } else {
        refracted = noBed ? float3(0.0f) : original;
        confidence = 1.0f;
    }
    if (transmission.shoreOptics) {
        float inscatterWeight = transmission.inscatterWeight;
        float wetSand = 1.0f - smoothstep(0.01f, 0.35f, separation);
        float3 sandColor = mix(float3(0.68f, 0.65f, 0.62f), float3(0.78f, 0.75f, 0.72f), inscatterWeight);
        refracted *= mix(float3(1.0f), sandColor, wetSand);

        float3 absorption = max(style.absorption, float3(0.04f, 0.015f, 0.006f)) * max(style.opticalDepth, 0.70f);
        // Turbidity attenuates even blue light over long paths. Keep
        // short paths transparent so the bed emerges gradually at the bank.
        float3 extinction = exp(-(absorption + 0.065f * inscatterWeight)
                * min(separation, 28.0f) * mix(1.40f, 0.90f, inscatterWeight));
        refracted *= extinction;

        if (inscatterWeight > 0.001f) {
            float inscatter = (1.0f - exp(-min(separation, 6.0f) * 0.35f)) * inscatterWeight;
            float scatterLight = max(transmission.skyIrradiance, 0.20f);
            scatterLight = mix(scatterLight, min(scatterLight, transmission.skyLuma), transmission.nightWeight);
            refracted += float3(0.028f, 0.18f, 0.19f) * inscatter * scatterLight;
        }
        if (transmission.nightWeight > 0.001f) {
            float luminance = dot(max(refracted, 0.0f), float3(0.2126f, 0.7152f, 0.0722f));
            float pathWeight = 1.0f - exp(-0.17f * min(separation, 24.0f));
            float dim = transmission.nightWeight * pathWeight * (1.0f - smoothstep(0.018f, 0.11f, luminance));
            refracted = mix(refracted, float3(luminance), 0.86f * dim) * (1.0f - 0.93f * dim);
        }
        // The surface already has air fog. Fade the optical change to the
        // already fogged bed too, otherwise absorption darkens the chunk edge.
        // Clear depth has no bed to restore, only the air in front of the water.
        refracted = mix(refracted, noBed ? transmission.fog.rgb : original, transmission.fog.a);
    }

    if (noBed) return float4(mix(refracted, surface.rgb, surface.a), 1.0f);
    const float coverage = transmission.shoreOptics ? smoothstep(0.01f, 0.22f, separation) : 1.0f;
    const float weight = confidence * (1.0f - surface.a);
    if (transmission.signedScene) {
        // Another water face may already have attenuated the destination.
        // Give the refracted sample its own share of the background instead
        // of subtracting that share of the opaque snapshot a second time.
        sceneMix.weight = weight * coverage;
        sceneMix.contribution = max(refracted, 0.0f) * sceneMix.weight;
    } else {
        const float3 delta = (refracted - original) * (weight / surface.a);
        surface.rgb += mitigateUnormTransmission(surface.rgb, delta);
    }
    surface.a *= coverage;
    return surface;
}

} // namespace metallum_terrain

#endif
