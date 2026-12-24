#include "MetallumTerrainCommon.h"
#include "MetallumTerrainGi.h"
#include "MetallumTerrainMaterial.h"

using namespace metallum_terrain;

vertex TerrainVertexOut terrain_vertex_sodium(
        SodiumTerrainVertexIn in [[stage_in]],
        constant float4& wind [[buffer(terrainWindBuffer), function_constant(terrainUsesWind)]],
        constant SodiumTerrainGlobals& globals [[buffer(terrainGlobalsBuffer)]],
        constant SodiumTerrainDraw& draw [[buffer(terrainDrawBuffer)]],
        texture2d<float> lightmap [[texture(terrainLightmapTexture)]],
        sampler lightmapSampler [[sampler(terrainLightmapTexture)]],
        texture_buffer<int, access::read> sectionTimes [[texture(terrainSectionTimeTexture)]],
        device const ushort* sidecar [[buffer(terrainLightSidecarBuffer), function_constant(terrainUsesVertexLightSidecar)]],
        constant uint& useSidecar [[buffer(terrainLightSidecarControlBuffer), function_constant(terrainUsesVertexLightSidecar)]],
        constant TerrainGiCamera& giCamera [[buffer(terrainGiCameraBuffer), function_constant(terrainUsesDynamicGi)]],
        constant TerrainGiParams& giParams [[buffer(terrainGiParamsBuffer), function_constant(terrainUsesDynamicGi)]],
        device const uint* giTopologyNear [[buffer(terrainGiTopologyNearBuffer), function_constant(terrainUsesDynamicGi)]],
        device const uint* giTopologyFar [[buffer(terrainGiTopologyFarBuffer), function_constant(terrainUsesDynamicGi)]],
        TerrainGiAtlas giRed [[texture(terrainGiAtlasRedTexture), function_constant(terrainUsesDynamicGi)]],
        TerrainGiAtlas giGreen [[texture(terrainGiAtlasGreenTexture), function_constant(terrainUsesDynamicGi)]],
        TerrainGiAtlas giBlue [[texture(terrainGiAtlasBlueTexture), function_constant(terrainUsesDynamicGi)]],
        TerrainGiAtlas giConfidence [[texture(terrainGiConfidenceTexture), function_constant(terrainUsesDynamicGi)]],
        uint vertexId [[vertex_id]]) {
    const uint drawId = in.lightAndData.w;
    const float3 regionTranslation = float3(draw.regionOffset) + decodeSodiumSectionOffset(drawId);
    float3 cameraRelative = decodeSodiumPosition(in.positionWords) + regionTranslation;
    // Sodium biases each V coordinate towards the sprite center. The
    // low-V (top) edge has positive bias and a clear sign bit.
    if (terrainUsesWind) cameraRelative = swayPlant(cameraRelative, decodeSodiumPositionCarrier(in.positionWords),
            (in.atlasUvWords.y & 0x8000u) == 0u, wind);
    const float4 cameraRelativePoint(cameraRelative, 1.0f);

    TerrainVertexOut out;
    out.viewPosition = (globals.modelView * cameraRelativePoint).xyz;
    out.position = (globals.projection * globals.modelView) * cameraRelativePoint;
    // The input projection already uses Metal's depth interval. Match the Y
    // inversion emitted by SPIRV-Cross for the existing terrain route.
    out.position.y = -out.position.y;
    out.atlasUv = decodeSodiumAtlasUv(in.atlasUvWords, globals.texCoordShrink);
    out.fogDistance = float2(max(length(cameraRelative.xz), abs(cameraRelative.y)), length(cameraRelative));
    const int sectionStart = sectionTimes.read(draw.regionId * 256u + drawId).r;
    out.fadeFactor = sectionStart < 0 ? 1.0f : saturate(float(draw.currentTime - sectionStart) * globals.fadePeriodInv);

    uint2 packedLight = in.lightAndData.xy;
    if (terrainUsesVertexLightSidecar && useSidecar != 0u) {
        const uint light = uint(sidecar[vertexId]);
        packedLight = uint2(light & 255u, light >> 8u);
    }
    out.tintColor = decodeColor(in.color);
    // Advanced Lighting deliberately samples the neutral texel. Packed sky and
    // block light drive the separate environment and dense-static receivers.
    const float4 neutralLight = lightmap.sample(lightmapSampler, float2(8.0f / 256.0f), level(0.0f));
    out.litColor = out.tintColor * decodeColor(neutralLight);
    out.skyVisibility = saturate((float(packedLight.y) - 8.0f) / 240.0f);
    out.blockLight = terrainUsesRawBlockLight ? saturate((float(packedLight.x) - 8.0f) / 240.0f) : 0.0f;
    out.material = in.lightAndData.z;
    out.position.z = terrainMaskDepth(out.position.z, out.material, terrainPass == 1u);
    out.positionCarrier = decodeSodiumPositionCarrier(in.positionWords);
    if (terrainUsesWind) out.positionCarrier |= movingPlantFlag(out.positionCarrier, wind.w);
    if (terrainUsesDynamicGi) {
        out.giLighting = sampleTerrainDynamicGi(cameraRelative, out.positionCarrier, giCamera, giParams,
                giTopologyNear, giTopologyFar, giRed, giGreen, giBlue, giConfidence);
    }
    return out;
}

vertex TerrainVertexOut terrain_vertex_vanilla(
        VanillaTerrainVertexIn in [[stage_in]],
        constant float4& wind [[buffer(terrainWindBuffer), function_constant(terrainUsesWind)]],
        constant VanillaTerrainFrame& frame [[buffer(terrainVanillaFrameBuffer)]],
        constant float4x4& projection [[buffer(terrainVanillaProjectionBuffer)]],
        constant uint* section [[buffer(terrainVanillaSectionBuffer), function_constant(terrainUsesVanillaSection)]],
        constant VanillaTerrainUniform26_3& terrain [[buffer(terrainVanillaUniformBuffer), function_constant(terrainUsesRenderPearl)]],
        texture2d<float> lightmap [[texture(terrainLightmapTexture)]],
        sampler lightmapSampler [[sampler(terrainLightmapTexture)]],
        constant TerrainGiCamera& giCamera [[buffer(terrainGiCameraBuffer), function_constant(terrainUsesDynamicGi)]],
        constant TerrainGiParams& giParams [[buffer(terrainGiParamsBuffer), function_constant(terrainUsesDynamicGi)]],
        device const uint* giTopologyNear [[buffer(terrainGiTopologyNearBuffer), function_constant(terrainUsesDynamicGi)]],
        device const uint* giTopologyFar [[buffer(terrainGiTopologyFarBuffer), function_constant(terrainUsesDynamicGi)]],
        TerrainGiAtlas giRed [[texture(terrainGiAtlasRedTexture), function_constant(terrainUsesDynamicGi)]],
        TerrainGiAtlas giGreen [[texture(terrainGiAtlasGreenTexture), function_constant(terrainUsesDynamicGi)]],
        TerrainGiAtlas giBlue [[texture(terrainGiAtlasBlueTexture), function_constant(terrainUsesDynamicGi)]],
        TerrainGiAtlas giConfidence [[texture(terrainGiConfidenceTexture), function_constant(terrainUsesDynamicGi)]]) {
    int3 chunkPosition;
    float visibility;
    float4x4 modelView;
    if (terrainUsesRenderPearl) {
        modelView = terrain.modelView;
        if (terrainUsesVanillaMultidraw) {
            chunkPosition = in.multiDrawChunkPosition;
            visibility = in.multiDrawChunkVisibility;
        } else {
            constant auto& chunk = *reinterpret_cast<constant VanillaTerrainSection26_3*>(section);
            chunkPosition = int3(chunk.position);
            visibility = chunk.visibility;
        }
    } else {
        constant auto& chunk = *reinterpret_cast<constant VanillaTerrainSection26_2*>(section);
        modelView = chunk.modelView;
        chunkPosition = int3(chunk.position);
        visibility = chunk.visibility;
    }
    float3 cameraRelative = in.localPosition
            + float3(chunkPosition - int3(frame.cameraBlock)) + float3(frame.cameraOffset);
    if (terrainUsesWind) cameraRelative = swayPlant(cameraRelative, (uint(in.packedLight.y) >> 12u) & 15u,
            (uint(in.packedLight.y) & 256u) != 0u, wind);
    TerrainVertexOut out;
    const float4 view = modelView * float4(cameraRelative, 1.0f);
    out.viewPosition = view.xyz;
    out.position = projection * view;
    out.position.y = -out.position.y;
    out.atlasUv = in.atlasUv;
    out.fogDistance = float2(max(length(cameraRelative.xz), abs(cameraRelative.y)), length(cameraRelative));
    out.fadeFactor = terrainUsesRenderPearl
            ? mix(1.0f, visibility, saturate((out.fogDistance.y - 16.0f) / 16.0f)) : visibility;
    const uint2 lightAndTags = uint2(in.packedLight) & 0xffffu;
    out.tintColor = decodeColor(in.color);
    const float4 neutralLight = lightmap.sample(lightmapSampler, float2(8.0f / 256.0f), level(0.0f));
    out.litColor = out.tintColor * decodeColor(neutralLight);
    out.skyVisibility = saturate(float(lightAndTags.y & 255u) / 240.0f);
    out.blockLight = terrainUsesRawBlockLight ? saturate(float(lightAndTags.x & 255u) / 240.0f) : 0.0f;
    const uint material = lightAndTags.x >> 8u;
    const uint submergedDepth = ((material >> 4u) & 3u) * 16u + ((lightAndTags.y >> 8u) & 15u);
    const bool submerged = (material & 0xcfu) == 0x8fu;
    out.material = submerged ? 0x180u | (submergedDepth << 9u) : material;
    out.position.z = terrainMaskDepth(out.position.z, out.material, terrainPass == 1u);
    out.positionCarrier = lightAndTags.y >> 12u;
    if (terrainUsesWind) out.positionCarrier |= movingPlantFlag(out.positionCarrier, wind.w);
    if (terrainUsesDynamicGi) {
        out.giLighting = sampleTerrainDynamicGi(cameraRelative, out.positionCarrier, giCamera, giParams,
                giTopologyNear, giTopologyFar, giRed, giGreen, giBlue, giConfidence);
    }
    return out;
}
