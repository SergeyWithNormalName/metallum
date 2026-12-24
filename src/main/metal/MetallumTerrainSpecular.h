#ifndef METALLUM_TERRAIN_SPECULAR_H
#define METALLUM_TERRAIN_SPECULAR_H

#include "MetallumTerrainLocalShadows.h"
#include "MetallumTerrainMaterial.h"

namespace metallum_terrain {

inline float3 terrainSchlickFresnel(float3 f0, float cosine) {
    float grazing = 1.0f - saturate(cosine);
    float grazing2 = grazing * grazing;
    float grazing5 = grazing2 * grazing2 * grazing;
    return f0 + (1.0f - f0) * grazing5;
}

inline float4 terrainEmitterBox(float3 center, uint shape) {
    // Only the highlight moves to the flame. Cached visibility and diffuse
    // lighting still use the original source position and radius.
    const bool cube = shape == 8u;
    const uint compact = shape >> 5u;
    const bool lantern = compact == 6u;
    if (compact == 1u) center.y -= 0.0625f;
    if (compact >= 2u && compact <= 5u) {
        center.y += 0.24f;
        const float shift = (compact & 1u) == 0u ? -0.285f : 0.285f;
        if (compact <= 3u) center.x += shift;
        else center.z += shift;
    }
    const float halfSize = cube ? 0.5f : lantern ? 0.1875f : 0.085f;
    return float4(center, halfSize);
}

// Project the finish into the plane perpendicular to the reflected ray.
// The grain follows the block in world space. Water films spread highlights
// along the plane of incidence. Looking along the axis removes the stretch.
inline float3 terrainHighlightAxis(float3 normal, bool metal) {
    if (!metal) return normal;
    return abs(normal.y) > 0.9f ? float3(1, 0, 0) : float3(normal.z, 0, -normal.x);
}

inline float terrainHighlight(float4 box, float3 ray, float3 axis, float roughness,
                              bool metal, bool reflected) {
    float distance = dot(box.xyz, ray);
    if (distance <= 0.0f) return 0.0f;
    float3 offset = box.xyz - ray * distance;
    float d2 = dot(offset, offset);
    float axial = dot(offset, axis);
    float x2 = min(axial * axial, d2);
    float y2 = max(d2 - x2, 0.0f);

    // Keep the soft rectangular core proportional to the source. The
    // narrower cross section and broader shoulders form a continuous streak.
    float spread = min(roughness * roughness * distance, 0.46f);
    float radius = box.w + 0.72f * spread;
    float invArea = 1.0f / (radius * radius);
    float2 q = float2(x2 * 0.72f, y2 * 1.62f) * invArea;
    float core = 1.0f / (1.0f + q.x + q.y + 0.55f * dot(q, q));
    float width = min(1.9f, (metal ? 3.25f : 1.9f) * radius);
    float wing = 1.0f / (1.0f + x2 / (width * width) + (metal ? 19.0f : 7.0f) * y2 * invArea);
    // Taper in the same frame as the lobe. Empty tails skip the shadow lookup.
    float fade = 1.0f - smoothstep(1.3f, 3.24f, x2 / (width * width) + y2 * invArea);
    float peak = mix(1.0f, 0.60f, saturate(spread / radius));
    float response = (reflected ? 0.56f : 0.95f) * core
            + (metal ? (reflected ? 1.18f : 1.55f) : 0.70f) * wing * wing;
    return fade * peak * response;
}

inline float terrainBoxEmitterCoverage(float3 center, float3 ray, float3 inverseRay, float roughness, uint shape) {
    float4 box = terrainEmitterBox(center, shape);
    center = box.xyz;
    float halfSize = box.w;
    const bool cube = shape == 8u;
    float3 lower = (center - halfSize) * inverseRay;
    float3 upper = (center + halfSize) * inverseRay;
    float3 nearBounds = min(lower, upper);
    float3 farBounds = max(lower, upper);
    float entry = max(0.0f, max(nearBounds.x, max(nearBounds.y, nearBounds.z)));
    float exit = min(farBounds.x, min(farBounds.y, farBounds.z));
    if (exit >= entry) return 1.0f;

    float along = max(dot(center, ray), 0.0f);
    float3 point = clamp(ray * along - center, -halfSize, halfSize) + center;
    along = max(dot(point, ray), 0.0f);
    float3 gap = max(abs(ray * along - center) - halfSize, 0.0f);
    float width = min(cube ? 0.30f : halfSize * 0.65f, 0.018f + roughness * roughness * along);
    return 1.0f - smoothstep(0.0f, width * width, dot(gap, gap));
}

inline float3 evaluateClusteredMaterialSpecular(
        float3 viewPosition, float3 normal, float3 shadowNormal, float3 albedo,
        float roughness, float specularScale, float3 labPbrMetalF0, float dielectricF0,
        float wetness, float metalness, float2 pixel, bool testReceiverPlane,
        constant TerrainEnvironment& environment, constant MetallumLightingParamsV1& lighting,
        device const MetallumGpuLightV1* lights, device const MetallumClusterHeaderV1* headers,
        device const ushort* indices, device const float4* worldLights, device const uint4* refs,
        constant TerrainLocalShadow& shadow, device const TerrainVoxelProxies& proxies,
        device const uint2* hits) {
    if (lighting.reserved0.w != 1u || lighting.capacitiesAndFlags.w != 64u
            || lighting.gridAndLightCount.z != 6u || dot(normal, normal) == 0.0f
            || !all(isfinite(viewPosition)) || !all(isfinite(normal))) {
        return float3(0.0f);
    }
    uint activeLightCount = min(lighting.gridAndLightCount.w, lighting.capacitiesAndFlags.y);
    uint cluster = clusterIndex(pixel, -viewPosition.z, lighting);
    if (activeLightCount == 0u || cluster >= lighting.capacitiesAndFlags.x) {
        return float3(0.0f);
    }
    MetallumClusterHeaderV1 header = headers[cluster];
    uint indexCapacity = lighting.capacitiesAndFlags.z;
    if (header.count == 0u || header.offset > indexCapacity || header.count > indexCapacity - header.offset) {
        return float3(0.0f);
    }
    // Only the incident direction starts at the raster eye. Moving the
    // receiver would also shift the light and its cached visibility.
    float3 viewDirection = waterSafeNormal(as_type<float3>(lighting.reserved2.xyz) - viewPosition);
    float nDotV = dot(normal, viewDirection);
    if (nDotV <= 0.0f || specularScale <= 0.0f) return float3(0.0f);

    float3x3 worldFromView = shadowWorldRotation(shadow);
    float3 mirror = reflect(-viewDirection, normal);
    float3 worldMirror = worldFromView * mirror;
    float3 inverseMirror = select(float3(-1.0f), float3(1.0f), worldMirror >= 0.0f)
            / max(abs(worldMirror), 0.00001f);
    float3 receiverCameraRelative = worldFromView * viewPosition;
    float3 lightScale = blocklightScale(environment);
    uint countLimit = min(min(header.count, lighting.extentAndClusterCap.z), 256u);
    const bool metal = metalness > 0.5f;
    const bool glass = !testReceiverPlane;
    const bool shaped = metal || glass || wetness > 0.0f;
    const bool reflected = terrainSurfaceReflectionsSelected(environment);
    float3 highlightAxis = terrainHighlightAxis(worldFromView * shadowNormal, metal || glass);
    // Foreshorten smoothly near end-on views. Capping the normalization
    // keeps a head-on wet highlight isotropic and avoids a singularity.
    float alignment = dot(highlightAxis, worldMirror);
    highlightAxis *= rsqrt(max(0.28f, 1.0f - alignment * alignment));
    const float emitterBound = shaped ? 3.8f : 1.166026f;

    float dominantScore = 0.0f;
    uint dominantLightIndex = 0xffffffffu;
    float dominantCoverage = 0.0f;
    float3 dominantRadiance = float3(0.0f);
    // The peak of the combined lobes can exceed one on wet surfaces.
    const float peakBound = shaped ? 2.50f : 1.0f;
    for (uint candidate = 0u; candidate < countLimit; ++candidate) {
        uint lightIndex = indices[header.offset + candidate];
        if (lightIndex >= activeLightCount) continue;
        uint shape = lights[lightIndex].metadata.w & METALLUM_EMITTER_SHAPE_V1;
        if (shape == 0u) continue;

        float4 positionRadius = lights[lightIndex].positionRadius;
        float radius = max(positionRadius.w, 0.0f);
        float3 toLight = positionRadius.xyz - viewPosition;
        float distanceSquared = dot(toLight, toLight);
        if (radius <= 0.0f || distanceSquared >= radius * radius) continue;
        float along = dot(toLight, mirror);
        // Include the tapered tips plus the largest wall-torch offset.
        if (along < -1.166026f || distanceSquared - along * along > emitterBound * emitterBound) continue;

        float inverseDistance = rsqrt(max(distanceSquared, 0.000001f));
        float nDotL = max(dot(normal, toLight * inverseDistance), 0.0f);
        if (nDotL == 0.0f) continue;
        float distance = distanceSquared >= 0.000001f
                ? distanceSquared * inverseDistance : sqrt(max(distanceSquared, 0.0f));
        float range = max(1.0f - distance / radius, 0.0f);
        float attenuation = range * range;
        float3 radiance = lights[lightIndex].linearColorIntensity.rgb * attenuation * lightScale;
        float score = dot(radiance * nDotL, float3(0.2126f, 0.7152f, 0.0722f));
        if (score * peakBound <= dominantScore) continue;

        float3 toLightWorld = worldLights[lightIndex].xyz - receiverCameraRelative;
        float4 box = terrainEmitterBox(toLightWorld, shape);
        // Held sources are already located at the hand anchor, not the block center.
        if ((lights[lightIndex].metadata.w & METALLUM_PREPARED_BLOCK_SOURCE_V1) == 0u) box.xyz = toLightWorld;
        float coverage = shaped
            ? terrainHighlight(box, worldMirror, highlightAxis, roughness, metal || glass, reflected)
            : terrainBoxEmitterCoverage(toLightWorld, worldMirror, inverseMirror, roughness, shape);
        // Retain the reflected texture inside the highlight on bright conductors.
        coverage *= mix(1.0f, 0.32f, metalness);
        score *= coverage;
        if (score > dominantScore) {
            dominantScore = score;
            dominantLightIndex = lightIndex;
            dominantCoverage = coverage;
            dominantRadiance = radiance;
        }
    }
    if (dominantScore == 0.0f || dominantLightIndex == 0xffffffffu) return float3(0.0f);

    // A local glint requires a completed or retained L6 answer for its dominant emitter.
    bool validShadow = shadow.caps.x == 5u && shadow.worldAndFlags.z == 1u
            && shadow.caps.y > 0u && shadow.caps.y <= 3u
            && shadow.caps.z > 0u && shadow.caps.z <= 96u
            && shadow.caps.w == activeLightCount && shadow.caps.w <= 4096u
            && all(shadow.contract.xy == lighting.frameIdAndGeneration.zw)
            && all(shadow.proxyAndFrame.zw == lighting.frameIdAndGeneration.xy)
            && shadow.proxyAndFrame.y <= 32u && shadow.proxyAndFrame.x <= shadow.proxyAndFrame.y;
    float3 cameraFraction = shadow.cameraFractionAndMinTrans.xyz;
    if (!validShadow || !all(isfinite(cameraFraction)) || any(cameraFraction < 0.0f)
            || any(cameraFraction >= 1.0f)) {
        return float3(0.0f);
    }
    float3 receiverWorldRelative = cameraFraction + receiverCameraRelative;
    float3 receiverWorldNormal = worldFromView * shadowNormal;
    if (!all(isfinite(receiverCameraRelative)) || !all(isfinite(receiverWorldRelative))
            || !all(isfinite(receiverWorldNormal))) {
        return float3(0.0f);
    }

    // Thin glass has its own interface and may use a completed L6 page at fractional coordinates.
    if (testReceiverPlane && isPartialReceiverSurface(receiverWorldRelative, receiverWorldNormal)) {
        return float3(0.0f);
    }
    float4 worldPositionRadius = worldLights[dominantLightIndex];
    float3 lightCameraRelative = worldPositionRadius.xyz;
    float dominantRadius = max(worldPositionRadius.w, 0.0f);
    bool proxyFailOpen = false;
    if (!proxyVisible(receiverCameraRelative, lightCameraRelative, dominantLightIndex, proxyFailOpen, shadow, proxies)) {
        return float3(0.0f);
    }
    uint4 shadowRef = refs[dominantLightIndex];
    if (shadowRef.x != 1u && shadowRef.x != 2u) return float3(0.0f);
    float3 visibility = localShadowVisibility(receiverCameraRelative, receiverWorldRelative,
            receiverWorldNormal, lightCameraRelative, dominantRadius, shadowRef, shadow, hits);
    if (!any(visibility > 0.0f)) return float3(0.0f);

    float3 f0 = terrainMaterialF0(albedo, labPbrMetalF0, dielectricF0, wetness, metalness);
    float3 fresnel = terrainSchlickFresnel(f0, nDotV);
    return dominantRadiance * visibility * fresnel * (specularScale * dominantCoverage);
}

} // namespace metallum_terrain

#endif
