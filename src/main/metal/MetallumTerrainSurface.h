#ifndef METALLUM_TERRAIN_SURFACE_H
#define METALLUM_TERRAIN_SURFACE_H

#include "MetallumTerrainCommon.h"
#include "MetallumTerrainLighting.h"
#include "MetallumTerrainMaterial.h"

namespace metallum_terrain {
using namespace metal;

enum : uint {
    terrainSurfaceSolid = 0u,
    terrainSurfaceCutout = 1u,
    terrainSurfaceTranslucent = 2u,
    terrainBlockAtlasTexture = 1u,
    terrainLabPbrNormalTexture = 3u,
    terrainLabPbrSpecularTexture = 4u,
};

struct TerrainFragmentSurface {
    float4 color;
    float3 atlasAlbedo;
    float3 unlitAlbedo;
    float3 diffuseAlbedo;
    float3 geometricNormal;
    float3 shadingNormal;
    float3 positionDx;
    float3 positionDy;
    float2 uvDx;
    float2 uvDy;
    float4 authoredSpecular;
    float ambientOcclusion;
    float thinSssWeight;
    uint emissionCode;
    bool hasAuthoredSpecular;
};

inline float terrainSurfaceEmissiveScale(constant TerrainEnvironment& environment) {
    return environment.materialContract.x == 2u
            ? clamp(environment.styleSurfaceAndWave.y, 0.0f, 4.0f) : 1.0f;
}

template<typename GlobalsPtr>
inline TerrainFragmentSurface prepareTerrainFragmentSurface(
        TerrainVertexOut in, bool frontFacing, uint pass,
        GlobalsPtr globals, constant TerrainEnvironment& environment,
        texture2d<float> atlas, sampler atlasSampler, bool keepClearTexels = false) {
    TerrainFragmentSurface surface{};
    surface.uvDx = dfdx(in.atlasUv);
    surface.uvDy = dfdy(in.atlasUv);
    // Evaluate the quad derivatives before the alpha test so valid edge lanes
    // still have their complete geometry and UV derivatives.
    surface.positionDx = dfdx(in.viewPosition);
    surface.positionDy = dfdy(in.viewPosition);
    const float4 atlasColor = sampleTerrainAtlas(atlas, atlasSampler, in.atlasUv, globals->texelSize,
            surface.uvDx, surface.uvDy, globals->useRgss != 0u);
    surface.color = atlasColor * in.litColor;
    if (pass == terrainSurfaceCutout && surface.color.a < 0.5f) discard_fragment();
    if (pass == terrainSurfaceTranslucent && surface.color.a < 0.01f && !keepClearTexels) discard_fragment();

    surface.atlasAlbedo = atlasColor.rgb;
    surface.unlitAlbedo = max(atlasColor.rgb * in.tintColor.rgb, 0.0f);
    surface.diffuseAlbedo = surface.unlitAlbedo;
    surface.emissionCode = terrainEmissionCode(in.material);
    if (surface.emissionCode != 0u) {
        const float3 emission = terrainEmissionFloor(in.material, surface.unlitAlbedo,
                in.fogDistance, terrainSurfaceEmissiveScale(environment));
        surface.color.rgb = max(surface.color.rgb, emission);
    }
    const float3 derivativeNormal = cross(surface.positionDx, surface.positionDy);
    surface.geometricNormal = waterSafeNormal(frontFacing ? derivativeNormal : -derivativeNormal);
    surface.shadingNormal = surface.geometricNormal;
    surface.ambientOcclusion = 1.0f;
    return surface;
}

// Call only in the authored LabPBR specialization. Geometric normal remains
// authoritative for receiver bias and rain exposure.
inline void readTerrainAuthoredLabPbr(
        thread TerrainFragmentSurface& surface, float2 uv,
        texture2d<float> normalMap, sampler normalSampler,
        texture2d<float> specularMap, sampler specularSampler) {
    const float4 encodedNormal = sampleLabPbrMap(normalMap, normalSampler, uv, surface.uvDx, surface.uvDy);
    surface.authoredSpecular = sampleLabPbrMap(specularMap, specularSampler, uv, surface.uvDx, surface.uvDy);
    const LabPbrPresence presence = decodeLabPbrPresence(encodedNormal.a);
    surface.hasAuthoredSpecular = presence.specular;
    if (presence.normal) {
        surface.ambientOcclusion = saturate(encodedNormal.b);
        surface.shadingNormal = labPbrTangentNormal(surface.geometricNormal, encodedNormal.rg,
                surface.positionDx, surface.positionDy, surface.uvDx, surface.uvDy);
    }
}

// Generated foliage entries in the specular atlas carry Thin SSS regardless
// of the authored LabPBR presence bits.
inline void readTerrainThinSss(
        thread TerrainFragmentSurface& surface, float2 uv,
        constant TerrainEnvironment& environment, texture2d<float> specularMap, bool authoredAtlas) {
    const bool styleActive = environment.materialContract.x == 2u;
    const float userStrength = styleActive ? environment.styleLightingAndSss.y : 1.0f;
    const float styleStrength = styleActive ? environment.styleLightingAndSss.z : 1.0f;
    if (userStrength <= 0.0f || styleStrength <= 0.0f) return;
    const float blue = readLabPbrThinSssBlue(specularMap, uv, surface.uvDx, surface.uvDy, authoredAtlas);
    surface.thinSssWeight = labPbrThinSssWeight(blue, userStrength, styleStrength);
}

// Both modes retain the material mask and solar PCF. Only the original
// bit-8 specialization transmits local light, including HalfDiffuse misses.
inline float terrainLocalSssWeight(float weight, uint features) {
    constexpr uint thin = 1u << 8, sunOnly = 1u << 9;
    return (features & (thin | sunOnly)) == thin ? weight : 0.0f;
}

// Advance only the diffuse receiver and RGB when water optics accept a warped
// atlas coordinate. Opacity and the original emissive carrier are unchanged.
template<typename GlobalsPtr>
inline void applyTerrainWaterAtlasSample(
        thread TerrainFragmentSurface& surface, TerrainVertexOut in, float2 warpedUv,
        GlobalsPtr globals, texture2d<float> atlas, sampler atlasSampler) {
    const float3 warped = sampleTerrainAtlas(atlas, atlasSampler, warpedUv, globals->texelSize,
            surface.uvDx, surface.uvDy, globals->useRgss != 0u).rgb;
    surface.color.rgb += (warped - surface.atlasAlbedo) * in.litColor.rgb;
    surface.diffuseAlbedo = max(warped * in.tintColor.rgb, 0.0f);
}

inline void applyTerrainAuthoredEmission(
        thread TerrainFragmentSurface& surface, constant TerrainEnvironment& environment) {
    if (!surface.hasAuthoredSpecular) return;
    const int code = int(round(surface.authoredSpecular.a * 255.0f));
    if (code < 255) {
        const float strength = (4.0f * float(code) / 254.0f) * terrainSurfaceEmissiveScale(environment);
        surface.color.rgb = max(surface.color.rgb, surface.unlitAlbedo * strength);
    }
}

inline float terrainLinearFogFactor(float distance, float2 range) {
    if (distance <= range.x) return 0.0f;
    if (distance >= range.y) return 1.0f;
    return (distance - range.x) / (range.y - range.x);
}

template<typename GlobalsPtr>
inline float terrainFogBlend(
        TerrainVertexOut in, GlobalsPtr globals) {
    const float environmentFog = terrainLinearFogFactor(in.fogDistance.y, globals->environmentFog);
    // Ease both ends of the chunk-distance fade. Keep medium/status fog independent.
    const float t = terrainLinearFogFactor(in.fogDistance.x, globals->renderFog);
    const float distanceFog = t * t * (3.0f - 2.0f * t);
    return max(1.0f - in.fadeFactor, max(environmentFog, distanceFog)) * globals->fogColor.a;
}

template<typename GlobalsPtr>
inline float4 applyTerrainFog(
        float4 color, TerrainVertexOut in, GlobalsPtr globals) {
    const float3 fogColor = decodeLinearRgb(globals->fogColor.rgb);
    return float4(mix(color.rgb, fogColor, terrainFogBlend(in, globals)), color.a);
}

} // namespace metallum_terrain

#endif
