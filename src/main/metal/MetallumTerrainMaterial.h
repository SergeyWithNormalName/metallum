#ifndef METALLUM_TERRAIN_MATERIAL_H
#define METALLUM_TERRAIN_MATERIAL_H

#include "MetallumTerrainWater.h"

namespace metallum_terrain {
using namespace metal;

inline float3 decodeLinearRgb(float3 value) {
    float3 magnitude = abs(value);
    float3 linear = select(
            pow((magnitude + 0.055f) / 1.055f, float3(2.4f)),
            magnitude / 12.92f, magnitude <= 0.04045f);
    return select(linear, -linear, value < 0.0f);
}

inline float4 decodeColor(float4 value) {
    return float4(decodeLinearRgb(value.rgb), value.a);
}

// Sodium's nearest/RGSS policy filters the live atlas, decoding each tap before the final blend.
inline float4 sampleTerrainAtlas(
        texture2d<float> atlas, sampler atlasSampler, float2 uv, float2 pixelSize,
        float2 uvDx, float2 uvDy, bool rgss) {
    float2 screenSize = max(sqrt(uvDx * uvDx + uvDy * uvDy), 1e-8f);
    float2 texelCoordinates = uv / pixelSize;
    float2 texelCenter = round(texelCoordinates) - 0.5f;
    float2 texelOffset = (texelCoordinates - texelCenter - 0.5f) * pixelSize / screenSize + 0.5f;
    float2 nearestUv = (texelCenter + saturate(texelOffset)) * pixelSize;
    float4 nearest = decodeColor(atlas.sample(atlasSampler, nearestUv, gradient2d(uvDx, uvDy)));
    if (!rgss) return nearest;

    float minPixel = min(pixelSize.x, pixelSize.y);
    float maxTexel = max(screenSize.x, screenSize.y);
    float blend = smoothstep(minPixel, minPixel * 2.0f, maxTexel);
    float dx = length(uvDx);
    float dy = length(uvDy);
    float derivative = sqrt(min(dx, dy) * max(dx, dy)) / minPixel;
    float mip = log2(max(derivative, 1.0f));
    constexpr float2 offsets[] = {
        float2(0.125f, 0.375f), float2(-0.125f, -0.375f),
        float2(0.375f, -0.125f), float2(-0.375f, 0.125f)
    };
    float4 supersampled = float4(0.0f);
    for (uint tap = 0; tap < 4u; ++tap) {
        supersampled += decodeColor(atlas.sample(atlasSampler, uv + offsets[tap] * pixelSize, level(mip)));
    }
    return mix(nearest, supersampled * 0.25f, blend);
}

inline uint terrainEmissionCode(uint packedMaterial) {
    // Stained glass shares the high bit with exact emission, but is never emissive.
    return (packedMaterial & 0x87u) == 0x86u ? 0u : (packedMaterial >> 3u) & 15u;
}

// Exact cutout emission draws a second, coplanar mask after the base.
// Reverse Z needs a small positive separation. Scale it with clip depth
// so it remains a few float mantissa bits even out at the far plane.
inline float terrainMaskDepth(float z, uint material, bool cutout) {
    return cutout && (material & 128u) != 0u && terrainEmissionCode(material) != 0u
            ? z + z * 0x1p-17f : z;
}

// Every stock cave vine has the same leaf response, with or without
// berries. Only the fruit mask receives the full radiance of a berry.
constant uint caveVineMaterial = 0x2fu;
constant uint glowBerryMaterial = 0xefu;

inline float3 terrainEmissionFloor(uint packedMaterial, float3 unlitAlbedo, float2 fogDistance, float styleScale) {
    uint code = terrainEmissionCode(packedMaterial);
    if (code == 0u) return float3(0.0f);
    if (packedMaterial == glowBerryMaterial) return unlitAlbedo * ((4.0f * 13.0f / 15.0f) * styleScale);
    if (packedMaterial == caveVineMaterial) {
        // At small projected sizes a sparse mask can fall below the alpha
        // cutoff. Preserve warm fruit on the underlying opaque texels too.
        float fruit = smoothstep(0.17f, 0.42f, unlitAlbedo.r) *
                smoothstep(0.0f, 0.11f, unlitAlbedo.r - unlitAlbedo.g);
        return unlitAlbedo * mix(float3(0.64f, 0.43f, 0.18f), float3(2.6f), fruit) * styleScale;
    }
    float strength = float(code) / 15.0f;
    float emission = ((packedMaterial & 128u) != 0u ? 4.0f : 1.75f) * strength;
    float distance = max(fogDistance.x, fogDistance.y);
    float extinction = saturate(1.0f - max(distance - 16.0f, 0.0f) / 96.0f);
    float hdrExcess = max(emission - 1.0f, 0.0f);
    float base = min(emission, 1.0f);
    if (code < 10u) base *= mix(0.4f, 1.0f, extinction);
    return unlitAlbedo * (base + hdrExcess * extinction) * styleScale;
}

enum class SurfaceKind : uint {
    Dielectric, SmoothDielectric, Metal, Glass, Water, Stone, Wood, Porous
};

inline bool terrainIceMaterial(uint packedMaterial) {
    uint tag = packedMaterial & 255u;
    return tag == 0x8eu || tag == 0x96u;
}

inline SurfaceKind terrainSurfaceKind(uint packedMaterial) {
    if (terrainIceMaterial(packedMaterial)) return SurfaceKind::SmoothDielectric;
    if (terrainEmissionCode(packedMaterial) != 0u || (packedMaterial & 128u) == 0u) {
        return SurfaceKind::Dielectric;
    }
    switch (packedMaterial & 7u) {
        case 1u: return SurfaceKind::Stone;
        case 2u: return SurfaceKind::Metal;
        case 3u: return SurfaceKind::Water;
        case 4u: return SurfaceKind::SmoothDielectric;
        case 5u: return SurfaceKind::Wood;
        case 6u: return SurfaceKind::Glass;
        case 7u: return SurfaceKind::Porous;
        default: return SurfaceKind::Dielectric;
    }
}

struct TerrainSurfaceMaterial {
    float3 absorption;
    float3 labPbrMetalF0;
    float roughness;
    float metalness;
    float dielectricF0;
    float transmission;
    float wetness;
    float specularScale;
    float wetAlbedoScale;
    float reactiveWeight;
    float opticalDepth;
    SurfaceKind kind;
};

inline float terrainMoistureNoise(float2 worldXZ) {
    float n1 = metallumWaterValueNoiseV1(worldXZ * 0.085f, 255);
    float n2 = metallumWaterValueNoiseV1(worldXZ * 0.22f + float2(17.3f, 31.7f), 255);
    float n3 = metallumWaterValueNoiseV1(worldXZ * 0.58f + float2(43.1f, 19.4f), 255);
    return saturate(n1 * 0.50f + n2 * 0.30f + n3 * 0.20f);
}

struct TerrainWetSurface {
    float dryRoughness;
    float wetRoughness;
    float wetSpecular;
    float wetAlbedo;
    float roughnessAmplitude;
};

inline TerrainWetSurface terrainWetSurface(SurfaceKind kind, WaterStyleProfile water) {
    switch (kind) {
        case SurfaceKind::Stone: return {0.70f, 0.28f, 0.78f, 0.84f, 0.050f};
        case SurfaceKind::Wood: return {0.72f, 0.42f, 0.48f, 0.82f, 0.050f};
        case SurfaceKind::Porous: return {0.80f, 0.72f, 0.10f, 0.92f, 0.025f};
        case SurfaceKind::SmoothDielectric: return {0.24f, 0.16f, 0.85f, 0.90f, 0.020f};
        case SurfaceKind::Metal: return {0.22f, 0.14f, 0.95f, 0.92f, 0.015f};
        case SurfaceKind::Glass: return {0.10f, 0.50f, 0.28f, 0.80f, 0.060f};
        case SurfaceKind::Water: return {water.roughness, 0.50f, 0.28f, 0.80f, 0.060f};
        default: return {0.68f, 0.50f, 0.28f, 0.80f, 0.060f};
    }
}

inline TerrainSurfaceMaterial resolveTerrainSurface(
        uint packedMaterial, float3 albedo, float2 worldXZ, float rainFacing, float skyVisibility,
        float rain, bool reflectionSelected, WaterStyleProfile water) {
    SurfaceKind kind = terrainSurfaceKind(packedMaterial);
    TerrainWetSurface wet = terrainWetSurface(kind, water);
    TerrainSurfaceMaterial result{};
    result.kind = kind;
    result.labPbrMetalF0 = float3(-1.0f);
    result.metalness = kind == SurfaceKind::Metal ? 0.92f : 0.0f;
    result.dielectricF0 = kind == SurfaceKind::Water ? 0.0204f : 0.04f;
    result.reactiveWeight = kind == SurfaceKind::Metal ? 0.18f
            : kind == SurfaceKind::SmoothDielectric ? 0.12f : 0.0f;
    result.wetAlbedoScale = 1.0f;
    result.specularScale = 1.0f;

    if (kind == SurfaceKind::Water) {
        result.transmission = water.transmission;
        result.absorption = water.absorption;
        result.opticalDepth = water.opticalDepth;
        result.reactiveWeight = 0.55f * max(
                water.waveStrength, max(water.reflectionStrength, water.refractionStrength));
        result.specularScale = reflectionSelected ? water.reflectionStrength : 0.0f;
    } else if (terrainIceMaterial(packedMaterial)) {
        const bool packedIce = (packedMaterial & 255u) == 0x96u;
        wet.dryRoughness = packedIce ? 0.24f : 0.12f;
        result.specularScale = packedIce ? 0.82f : 1.0f;
        result.reactiveWeight = packedIce ? 0.08f : 0.16f;
    } else if (kind == SurfaceKind::Glass) {
        result.transmission = 0.92f;
        result.absorption = float3(0.08f, 0.035f, 0.018f);
        result.opticalDepth = 0.24f;
        result.reactiveWeight = 0.82f;
    } else {
        float exposure = smoothstep(0.55f, 0.85f, saturate(rainFacing));
        result.wetness = saturate(rain) * saturate(skyVisibility) * exposure * exposure;
        if (result.wetness > 0.0f) {
            result.wetness = saturate(result.wetness * (0.60f + 0.80f * terrainMoistureNoise(worldXZ)));
        }
        result.specularScale = mix(1.0f, wet.wetSpecular, result.wetness);
        result.wetAlbedoScale = mix(1.0f, wet.wetAlbedo, result.wetness);
        result.reactiveWeight = max(result.reactiveWeight, result.wetness * 0.62f);
    }
    float luminance = dot(saturate(albedo), float3(0.2126f, 0.7152f, 0.0722f));
    float wetRoughness = clamp(
            wet.wetRoughness - (luminance - 0.5f) * 2.0f * wet.roughnessAmplitude, 0.08f, 0.95f);
    result.roughness = clamp(mix(wet.dryRoughness, wetRoughness, result.wetness), 0.045f, 0.95f);
    return result;
}

inline uint labPbrAtlasLod(texture2d<float> map, float2 uvDx, float2 uvDy) {
    float2 size = float2(map.get_width(), map.get_height());
    float2 dx = uvDx * size;
    float2 dy = uvDy * size;
    float footprintSquared = max(dot(dx, dx), dot(dy, dy));
    float lod = floor(0.5f + 0.5f * log2(max(footprintSquared, 1.0f)));
    return uint(clamp(lod, 0.0f, float(map.get_num_mip_levels() - 1u)));
}

inline float4 sampleLabPbrMap(texture2d<float> map, sampler mapSampler, float2 uv, float2 uvDx, float2 uvDy) {
    return map.sample(mapSampler, uv, level(float(labPbrAtlasLod(map, uvDx, uvDy))));
}

inline float readLabPbrThinSssBlue(texture2d<float> map, float2 uv, float2 uvDx, float2 uvDy,
                                  bool authoredAtlas) {
    if (!all(isfinite(uv)) || any(uv < 0.0f) || any(uv > 1.0f)) return 0.0f;
    // The generated atlas has one constant value per padded sprite at every
    // mip (LabPbrMipmaps.neutralSpecularImages). Its smallest mip covers all
    // sprites. Authored maps can vary inside a sprite and need the real LOD.
    uint lod = authoredAtlas ? labPbrAtlasLod(map, uvDx, uvDy) : map.get_num_mip_levels() - 1u;
    int2 size = int2(map.get_width(lod), map.get_height(lod));
    uint2 texel = uint2(clamp(int2(floor(uv * float2(size))), int2(0), size - 1));
    return map.read(texel, lod).b;
}

struct LabPbrPresence {
    bool normal;
    bool specular;
};

inline LabPbrPresence decodeLabPbrPresence(float normalAlpha) {
    uint code = uint(round(saturate(normalAlpha) * 255.0f));
    return {code == 85u || code == 255u, code == 170u || code == 255u};
}

// Keep the eye-space derivative basis and atlas gradients in FP32.
inline float3 labPbrTangentNormal(
        float3 normal, float2 encodedXy, float3 positionDx, float3 positionDy, float2 uvDx, float2 uvDy) {
    float2 uv = max(abs(uvDx), abs(uvDy));
    float3 position = max(abs(positionDx), abs(positionDy));
    float uvScale = max(uv.x, uv.y);
    float positionScale = max(position.x, max(position.y, position.z));
    if (uvScale < 1e-20f || positionScale < 1e-20f || !isfinite(uvScale) || !isfinite(positionScale)) {
        return normal;
    }
    uvDx /= uvScale;
    uvDy /= uvScale;
    positionDx /= positionScale;
    positionDy /= positionScale;

    float determinant = uvDx.x * uvDy.y - uvDx.y * uvDy.x;
    if (abs(determinant) < 1e-6f || !isfinite(determinant)) return normal;
    float3 tangent = (positionDx * uvDy.y - positionDy * uvDx.y) / determinant;
    tangent -= normal * dot(normal, tangent);
    float tangentLength = dot(tangent, tangent);
    if (tangentLength < 1e-10f || !isfinite(tangentLength)) return normal;
    tangent *= rsqrt(tangentLength);

    float3 bitangent = (positionDy * uvDx.x - positionDx * uvDy.x) / determinant;
    bitangent -= normal * dot(normal, bitangent);
    bitangent -= tangent * dot(tangent, bitangent);
    float bitangentLength = dot(bitangent, bitangent);
    if (bitangentLength < 1e-10f || !isfinite(bitangentLength)) return normal;
    bitangent *= rsqrt(bitangentLength);

    float2 xy = encodedXy * 2.0f - 1.0f;
    float3 mappedNormal = normalize(float3(xy, sqrt(max(1.0f - dot(xy, xy), 0.0f))));
    float3 mapped = tangent * mappedNormal.x + bitangent * mappedNormal.y + normal * mappedNormal.z;
    float mappedLength = dot(mapped, mapped);
    return mappedLength > 1e-10f && isfinite(mappedLength) ? mapped * rsqrt(mappedLength) : normal;
}

inline float3 labPbrMetalF0(uint code) {
    switch (code) {
        case 230u: return float3(0.5312f, 0.5124f, 0.4958f); // Iron
        case 231u: return float3(0.9442f, 0.7761f, 0.3734f); // Gold
        case 232u: return float3(0.9123f, 0.9139f, 0.9197f); // Aluminum
        case 233u: return float3(0.5556f, 0.5545f, 0.5548f); // Chrome
        case 234u: return float3(0.9260f, 0.7209f, 0.5042f); // Copper
        case 235u: return float3(0.6325f, 0.6259f, 0.6415f); // Lead
        case 236u: return float3(0.6788f, 0.6424f, 0.5884f); // Platinum
        default: return float3(0.9620f, 0.9495f, 0.9221f); // Silver
    }
}

inline void applyLabPbrSpecular(thread TerrainSurfaceMaterial &material, float4 specular, float3 albedo) {
    SurfaceKind originalKind = material.kind;
    bool transparent = originalKind == SurfaceKind::Water || originalKind == SurfaceKind::Glass;
    float smoothness = saturate(specular.r);
    float roughness = clamp(1.0f - smoothness, 0.045f, 1.0f);
    uint f0 = uint(round(saturate(specular.g) * 255.0f));
    bool metal = f0 >= 230u;
    material.metalness = metal && !transparent ? 1.0f : 0.0f;
    material.labPbrMetalF0 = float3(-1.0f);
    if (!metal || !transparent) {
        material.dielectricF0 = metal ? 0.04f : min(float(f0) / 255.0f, 0.90f);
    }
    if (!transparent) {
        if (metal) {
            material.labPbrMetalF0 = f0 <= 237u ? labPbrMetalF0(f0) * albedo : albedo;
            material.kind = SurfaceKind::Metal;
        } else {
            material.kind = smoothness > 0.65f ? SurfaceKind::SmoothDielectric : SurfaceKind::Dielectric;
        }
    }
    uint porosityCode = uint(round(saturate(specular.b) * 255.0f));
    float porosity = porosityCode <= 64u ? float(porosityCode) / 64.0f : 0.0f;
    float wetPorosity = porosity * material.wetness;
    float wetFilm = material.wetness * (1.0f - porosity);
    material.roughness = mix(roughness, min(roughness, 0.14f), wetFilm);
    material.wetAlbedoScale *= mix(1.0f, 0.78f, wetPorosity);
    if (originalKind != SurfaceKind::Water) {
        material.specularScale = mix(1.0f, 0.95f, wetFilm) * mix(1.0f, 0.72f, wetPorosity);
    }
    material.reactiveWeight = max(material.reactiveWeight, smoothness * 0.12f);
}

inline float3 terrainMaterialF0(float3 albedo, float3 labPbrMetalF0, float dielectricF0,
                                float wetness, float metalness) {
    if (labPbrMetalF0.r >= 0.0f) return clamp(labPbrMetalF0, 0.0f, 0.98f);
    float3 dielectric = mix(float3(dielectricF0), float3(0.025f), wetness);
    return clamp(mix(dielectric, albedo, metalness), 0.0f, 0.98f);
}

inline float3 terrainMaterialF0(TerrainSurfaceMaterial material, float3 albedo) {
    return terrainMaterialF0(albedo, material.labPbrMetalF0, material.dielectricF0,
            material.wetness, material.metalness);
}

inline float labPbrThinSssWeight(float blue, float userStrength, float styleStrength) {
    if (!isfinite(blue) || blue < 0.0f || blue > 1.0f) return 0.0f;
    int code = int(round(blue * 255.0f));
    if (code < 65) return 0.0f;
    float weight = 0.60f * saturate(float(code - 65) / 190.0f);
    return min(3.0f, weight * clamp(userStrength, 0.0f, 4.0f) * clamp(styleStrength, 0.0f, 1.25f));
}

} // namespace metallum_terrain

#endif
