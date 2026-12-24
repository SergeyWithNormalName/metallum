#ifndef METALLUM_TERRAIN_LIGHTING_H
#define METALLUM_TERRAIN_LIGHTING_H

#include "MetallumClusterLightingAbi.h"
#include "MetallumTerrainCommon.h"

namespace metallum_terrain {

constant constexpr uint terrainWorldLightsBuffer = 7;
constant constexpr uint terrainEnvironmentBuffer = 26;
constant constexpr uint terrainLightingBuffer = 27;
constant constexpr uint terrainLightsBuffer = 28;
constant constexpr uint terrainClusterHeadersBuffer = 29;
constant constexpr uint terrainClusterIndicesBuffer = 30;

struct TerrainEnvironment {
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

static_assert(sizeof(TerrainEnvironment) == 640, "Terrain environment packet size");
static_assert(__builtin_offsetof(TerrainEnvironment, directionAndFlags) == 192, "Sun direction offset");
static_assert(__builtin_offsetof(TerrainEnvironment, materialContract) == 368, "Material contract offset");
static_assert(__builtin_offsetof(TerrainEnvironment, waterStillSpriteUv) == 480, "Still water atlas offset");
static_assert(__builtin_offsetof(TerrainEnvironment, styleWaterTimingExt) == 624, "Water timing offset");

// Reflection coverage is part of the frame environment, shared by shading and receiver replay.
inline bool terrainWaterReflectionSelected(constant TerrainEnvironment& env) {
    return (env.contract.w & 4u) != 0u;
}

inline bool terrainSurfaceReflectionsSelected(constant TerrainEnvironment& env) {
    return (env.contract.w & 4096u) != 0u;
}

inline bool terrainWaterCameraUnderwater(constant TerrainEnvironment& env) {
    return env.materialContract.x == 2u && env.materialContract.z == 1u;
}

inline bool terrainIceReflectionsSelected(constant TerrainEnvironment& env) {
    return terrainSurfaceReflectionsSelected(env) && !terrainWaterCameraUnderwater(env);
}

inline float clusterDepthCoordinate(float viewDepth, constant MetallumLightingParamsV1& lighting) {
    const float nearDepth = max(lighting.depth.x, 0.0001f);
    return log2(max(viewDepth, nearDepth)) * lighting.depth.z + lighting.depth.w;
}

inline uint clusterIndex(float2 pixel, float viewDepth, constant MetallumLightingParamsV1& lighting) {
    const uint3 grid = max(lighting.gridAndLightCount.xyz, uint3(1u));
    const uint tileSize = max(lighting.capacitiesAndFlags.w, 1u);
    const uint2 tile = min(uint2(max(pixel, float2(0.0f))) / tileSize, grid.xy - 1u);
    const float slice = floor(clusterDepthCoordinate(viewDepth, lighting));
    return tile.x + grid.x * (tile.y + grid.y * uint(clamp(slice, 0.0f, float(grid.z - 1u))));
}

inline float3 blocklightScale(constant TerrainEnvironment& environment) {
    if (environment.materialContract.x != 2u) {
        return float3(1.0f);
    }
    return max(environment.styleBlocklightAndGi.rgb, float3(0.0f))
            * clamp(environment.styleBlocklightAndGi.w, 0.0f, 3.0f);
}

}  // namespace metallum_terrain

#endif
