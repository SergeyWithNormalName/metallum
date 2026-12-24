#ifndef METALLUM_TERRAIN_OPAQUE_OPTICS_H
#define METALLUM_TERRAIN_OPAQUE_OPTICS_H

#include "MetallumTerrainEnvironment.h"
#include "MetallumTerrainSpecular.h"
#include "MetallumTerrainSurface.h"

namespace metallum_terrain {

struct TerrainOpticsAdmission {
    bool tagged;
    bool rainy;
    float rainFacing;
};

inline TerrainOpticsAdmission classifyTerrainOptics(
        uint packedMaterial, uint emissionCode, float3 geometricNormal, float skyVisibility,
        bool authoredSpecular, bool ambientOnly, constant TerrainEnvironment& environment) {
    const uint materialTag = packedMaterial & 7u;
    const bool special = (packedMaterial & 128u) != 0u;
    const bool tagged = emissionCode == 0u && special
            && (materialTag == 2u || materialTag == 3u || materialTag == 4u || materialTag == 6u);
    const bool rainCandidate = !ambientOnly && emissionCode == 0u && environment.materialContract.x == 2u
            && environment.materialWeatherAndTime.x > 0.0f && skyVisibility > 0.0f
            && (special || authoredSpecular);
    const float rainFacing = rainCandidate ? max(
            dot(geometricNormal, normalize(environment.worldUpAndMedium.xyz)), 0.0f) : 0.0f;
    return {tagged, rainCandidate && rainFacing > 0.55f, rainFacing};
}

struct TerrainOpaqueOptics {
    TerrainSurfaceMaterial material;
    float3 reflectionAlbedo;
    float weight;
};

inline float3 terrainNonWaterTransmission(
        float3 albedo, float3 normal, float3 viewDirection, TerrainSurfaceMaterial material,
        bool ambientOnly, constant TerrainEnvironment& environment) {
    if (material.transmission == 0.0f) return albedo * material.wetAlbedoScale;

    float nDotV = max(abs(dot(normal, viewDirection)), 0.08f);
    float3 refracted = refract(-viewDirection, normal, 1.0f / 1.52f);
    if (dot(refracted, refracted) == 0.0f) refracted = -viewDirection;

    float3 transmittance = exp(-material.absorption * (material.opticalDepth / nDotV));
    float3 environmentRadiance = terrainEnvironmentLookup(
            waterSafeNormal(refracted), float3(0.0f), 0.05f, 1.0f, !ambientOnly, environment);
    return mix(albedo, environmentRadiance * transmittance, material.transmission * 0.78f);
}

inline float3 terrainGgx(
        float3 normal, float3 viewDirection, float3 lightDirection,
        float3 radiance, float3 f0, float roughness, constant TerrainEnvironment& env) {
    float nDotL = max(dot(normal, lightDirection), 0.0f);
    if (nDotL == 0.0f) return float3(0.0f);
    float3 halfVector = waterSafeNormal(viewDirection + lightDirection);
    if (dot(halfVector, halfVector) == 0.0f) return float3(0.0f);

    float nDotV = max(dot(normal, viewDirection), 0.0001f);
    float nDotH = max(dot(normal, halfVector), 0.0f);
    float vDotH = max(dot(viewDirection, halfVector), 0.0f);
    float alpha = max(roughness, 0.045f);
    alpha *= alpha;
    float alphaSquared = alpha * alpha;
    float denominator = nDotH * nDotH * (alphaSquared - 1.0f) + 1.0f;
    float distribution = alphaSquared / max(3.14159265359f * denominator * denominator, 0.000001f);
    // Convolve the specular peak with the finite disk. Retain a subdued
    // microfacet tail for rough materials outside the footprint.
    const bool moon = (env.contract.w & 2u) != 0u;
    float disk = terrainCelestialProfile(reflect(-viewDirection, normal), lightDirection,
            env.worldUpAndMedium.xyz, roughness, moon);
    float peak = 1.0f / (3.14159265f * (alphaSquared + (moon ? 0.004f : 0.008f)));
    distribution = mix(disk * peak + min(distribution, 0.24f) * 0.24f,
            distribution, smoothstep(0.25f, 0.62f, roughness));
    float r = roughness + 1.0f;
    float k = r * r * 0.125f;
    float viewGeometry = nDotV / max(nDotV * (1.0f - k) + k, 0.000001f);
    float lightGeometry = nDotL / max(nDotL * (1.0f - k) + k, 0.000001f);
    return radiance * terrainSchlickFresnel(f0, vDotH) * ((distribution * (viewGeometry * lightGeometry) * nDotL)
            / max(4.0f * nDotV * nDotL, 0.0001f));
}

inline float3 terrainOpaqueMaterialEnvironment(
        float3 viewPosition, float3 normal, float3 geometricNormal, float3 viewDirection,
        float3 f0, float3 fresnel, float skyVisibility, float ambientOcclusion,
        TerrainSurfaceMaterial material, bool ice, bool ambientOnly, bool celestialDirect, constant TerrainEnvironment& environment,
        TerrainWorldTransform transform, TerrainSunQuality quality,
        depth2d<float> shadow0, sampler sampler0, depth2d<float> shadow1, sampler sampler1,
        depth2d<float> shadow2, sampler sampler2, texture2d<float> cloudShadow, sampler cloudSampler) {
    if (dot(viewDirection, viewDirection) == 0.0f) return float3(0.0f);

    float sky = saturate(skyVisibility);
    float3 result(0.0f);
    if (terrainSurfaceReflectionsSelected(environment)) {
        float3 reflectedDirection = reflect(-viewDirection, normal);
        float3 reflectedEnvironment = terrainEnvironmentLookup(
                reflectedDirection, normal, material.roughness, 1.0f, !ambientOnly && !ice, environment);
        // Analytic sky stands in for outdoor radiance only. Direct lights are evaluated separately.
        const float visibility = material.kind == SurfaceKind::Glass ? mix(0.46f, 1.0f, sky)
                : terrainSkyAperture(material.kind, sky);
        result = reflectedEnvironment * fresnel * ambientOcclusion * visibility
                * (1.0f - material.roughness * 0.48f);
    }

    float3 toLight = environment.directionAndFlags.xyz;
    if (!ice && celestialDirect && sky * max(dot(normal, toLight), 0.0f) > 0.0f) {
        float visibility = terrainSunVisibility(viewPosition, geometricNormal, environment, quality,
                shadow0, sampler0, shadow1, sampler1, shadow2, sampler2);
        float cloud = visibility > 0.0f
                ? terrainCloudTransmittance(viewPosition, environment, transform, cloudShadow, cloudSampler) : 1.0f;
        float3 radiance = max(environment.directionalRadiance.rgb, 0.0f) * (sky * visibility * cloud);
        result += terrainGgx(normal, viewDirection, toLight, radiance, f0, material.roughness, environment);
    }

    return result * material.specularScale;
}

inline TerrainOpaqueOptics prepareTerrainOpaqueOptics(
        thread TerrainFragmentSurface& surface, TerrainVertexOut in, TerrainOpticsAdmission admission,
        bool ambientOnly, bool celestialDirect, bool conductorFresnelBody, constant TerrainEnvironment& environment,
        TerrainWorldTransform transform, TerrainSunQuality quality, WaterStyleProfile water,
        depth2d<float> shadow0, sampler sampler0, depth2d<float> shadow1, sampler sampler1,
        depth2d<float> shadow2, sampler sampler2, texture2d<float> cloudShadow, sampler cloudSampler) {
    TerrainOpaqueOptics optics{};
    const bool ice = terrainIceMaterial(in.material);
    if (ice && !terrainIceReflectionsSelected(environment)) return optics;
    if (!(admission.tagged || admission.rainy || surface.hasAuthoredSpecular)
            || terrainSurfaceKind(in.material) == SurfaceKind::Water) {
        return optics;
    }

    float rain = environment.materialContract.x == 2u
            ? saturate(environment.materialWeatherAndTime.x * clamp(environment.styleSurfaceAndWave.z, 0.0f, 2.0f))
            : 0.0f;
    float2 worldXZ(0.0f);
    if (rain > 0.0f && admission.rainFacing > 0.55f) {
        worldXZ = terrainWorldPosition(in.viewPosition, transform.worldFromView,
                transform.cameraBlock, transform.cameraFraction).xz;
    }
    optics.reflectionAlbedo = surface.diffuseAlbedo;
    optics.material = resolveTerrainSurface(in.material, optics.reflectionAlbedo, worldXZ,
            admission.rainFacing, in.skyVisibility, rain, false, water);
    thread TerrainSurfaceMaterial& material = optics.material;
    if (surface.hasAuthoredSpecular) {
        applyLabPbrSpecular(material, surface.authoredSpecular, optics.reflectionAlbedo);
        surface.color.rgb *= 1.0f - material.metalness;
    }

    // Vanilla material tags approximate surface finish across all sky exposures;
    // sky-dome reflection terms scale by saturate(in.skyVisibility) below.
    const bool intrinsic = material.kind == SurfaceKind::Glass || ice
            || material.kind == SurfaceKind::Metal || material.kind == SurfaceKind::SmoothDielectric;
    optics.weight = intrinsic || surface.hasAuthoredSpecular ? 1.0f : material.wetness;
    if (optics.weight <= 0.0f) return optics;

    float3 normal = surface.shadingNormal;
    float3 viewDirection = waterSafeNormal(-in.viewPosition);
    float3 f0 = terrainMaterialF0(material, optics.reflectionAlbedo);
    float3 fresnel = terrainSchlickFresnel(f0, max(dot(normal, viewDirection), 0.0f));
    surface.diffuseAlbedo = terrainNonWaterTransmission(
            optics.reflectionAlbedo, normal, viewDirection, material, ambientOnly, environment);
    surface.color.rgb *= material.wetAlbedoScale;
    if (material.transmission > 0.0f) {
        surface.color.rgb = mix(surface.color.rgb, surface.diffuseAlbedo, material.transmission * 0.62f);
    }

    const float transmissionRetention = 1.0f - material.transmission;
    float diffuseWeight = (1.0f - material.metalness * 0.52f) * transmissionRetention;
    // Hybrid Hi-Z replaces specular environment reflections only; preserve vanilla
    // metal diffuse so local torches remain visible outdoors and near sky openings.
    if (conductorFresnelBody && surface.hasAuthoredSpecular && material.kind == SurfaceKind::Metal) {
        float3 bodyFresnel = terrainSchlickFresnel(f0, max(dot(surface.geometricNormal, viewDirection), 0.0f));
        float3 body = (1.0f - bodyFresnel) * (1.0f - material.metalness);
        surface.color.rgb *= body;
        surface.diffuseAlbedo *= body;
        diffuseWeight = transmissionRetention;
    } else if (surface.hasAuthoredSpecular) {
        diffuseWeight = (1.0f - material.metalness) * transmissionRetention;
    }
    surface.diffuseAlbedo *= diffuseWeight;

    surface.color.rgb += optics.weight * terrainOpaqueMaterialEnvironment(
            in.viewPosition, normal, surface.geometricNormal, viewDirection, f0, fresnel,
            in.skyVisibility, surface.ambientOcclusion, material, ice, ambientOnly, celestialDirect, environment, transform, quality,
            shadow0, sampler0, shadow1, sampler1, shadow2, sampler2, cloudShadow, cloudSampler);
    return optics;
}

} // namespace metallum_terrain

#endif
