#include "MetallumTerrainLocalShadows.h"

using namespace metallum_terrain;

struct TerrainSparseReceiver {
    float4 positionAndBlockLight;
    float4 normalAndSss;
    float4 albedoAndPixel;
};

static_assert(sizeof(TerrainSparseReceiver) == 48, "Terrain sparse receiver stride");

kernel void terrain_sparse_evaluate(
        device const TerrainSparseReceiver* receivers [[buffer(0)]],
        device float4* results [[buffer(1)]],
        device const uint& count [[buffer(2)]],
        device const uint* permutation [[buffer(3)]],
        device const float4* worldLights [[buffer(terrainWorldLightsBuffer)]],
        device const uint4* refs [[buffer(terrainLocalShadowRefsBuffer)]],
        device const uint2* hits [[buffer(terrainLocalShadowHitsBuffer)]],
        device const TerrainVoxelProxies& proxies [[buffer(terrainLocalShadowProxiesBuffer)]],
        constant TerrainLocalShadow& shadow [[buffer(terrainLocalShadowParamsBuffer)]],
        constant TerrainEnvironment& environment [[buffer(terrainEnvironmentBuffer)]],
        constant MetallumLightingParamsV1& lighting [[buffer(terrainLightingBuffer)]],
        device const MetallumGpuLightV1* lights [[buffer(terrainLightsBuffer)]],
        device const MetallumClusterHeaderV1* headers [[buffer(terrainClusterHeadersBuffer)]],
        device const ushort* indices [[buffer(terrainClusterIndicesBuffer)]],
        uint invocation [[thread_position_in_grid]]) {
    if (invocation >= count) return;
    const uint slot = permutation[invocation];
    if (slot == 0xffffffffu) return;
    const TerrainSparseReceiver receiver = receivers[slot];
    const uint pixel = as_type<uint>(receiver.albedoAndPixel.w);
    const uint width = max(lighting.extentAndClusterCap.x, 1u);
    const float2 pixelInViewport = float2(uint2(pixel % width, pixel / width));
    const float3 diffuse = evaluateClusteredDirect(
            receiver.positionAndBlockLight.xyz, receiver.normalAndSss.xyz,
            receiver.albedoAndPixel.xyz, receiver.normalAndSss.w,
            pixelInViewport, receiver.positionAndBlockLight.w,
            environment, lighting, lights, headers, indices, worldLights, refs, shadow, proxies, hits);
    results[slot] = float4(diffuse, receiver.albedoAndPixel.w);
}
