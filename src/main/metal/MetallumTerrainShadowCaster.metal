#include "MetallumTerrainCommon.h"
#include "MetallumTerrainSurface.h"

using namespace metallum_terrain;

constant bool terrainShadowSamplesAtlas = terrainPass == 1u;
constant bool terrainShadowTransmission = terrainShadowSamplesAtlas && (terrainFeatures & (1u << 8)) != 0u;

struct TerrainShadowVertexOut {
    float4 position [[position]];
    float2 atlasUv [[function_constant(terrainShadowSamplesAtlas)]];
};

vertex TerrainShadowVertexOut terrain_shadow_vertex_sodium(
        SodiumTerrainVertexIn in [[stage_in]],
        constant float4& wind [[buffer(terrainWindBuffer), function_constant(terrainUsesWind)]],
        constant SodiumTerrainGlobals& globals [[buffer(terrainGlobalsBuffer)]],
        constant SodiumTerrainDraw& draw [[buffer(terrainDrawBuffer)]]) {
    const float3 translation = float3(draw.regionOffset) + decodeSodiumSectionOffset(in.lightAndData.w);
    float3 relativePosition = decodeSodiumPosition(in.positionWords) + translation;
    // Sodium biases each V coordinate towards the sprite center. The
    // low-V (top) edge has positive bias and a clear sign bit.
    if (terrainUsesWind) relativePosition = swayPlant(relativePosition, decodeSodiumPositionCarrier(in.positionWords),
            (in.atlasUvWords.y & 0x8000u) == 0u, wind);
    TerrainShadowVertexOut out;
    out.position = (globals.projection * globals.modelView) * float4(relativePosition, 1.0f);
    out.position.y = -out.position.y;
    if (terrainShadowSamplesAtlas) {
        out.atlasUv = decodeSodiumAtlasUv(in.atlasUvWords, globals.texCoordShrink);
    }
    return out;
}

fragment float4 terrain_shadow_fragment(
        TerrainShadowVertexOut in [[stage_in]],
        texture2d<float> atlas [[texture(1), function_constant(terrainShadowSamplesAtlas)]],
        sampler atlasSampler [[sampler(1), function_constant(terrainShadowSamplesAtlas)]],
        texture2d<float> specular [[texture(terrainLabPbrSpecularTexture), function_constant(terrainShadowTransmission)]]) {
    if (terrainShadowSamplesAtlas) {
        float alpha = atlas.sample(atlasSampler, in.atlasUv).a;
        if (terrainShadowTransmission) {
            // One lane of each 2x2 shadow footprint retains opaque blockers
            // behind the foliage. All leaf layers use the same light-space phase.
            // Compute derivatives before divergent coverage and alpha tests.
            float2 dx = dfdx(in.atlasUv), dy = dfdy(in.atlasUv);
            uint2 pixel = uint2(in.position.xy);
            if (((pixel.x | pixel.y) & 1u) == 0u && alpha >= 0.5f) {
                float blue = readLabPbrThinSssBlue(specular, in.atlasUv, dx, dy,
                        (terrainFeatures & (1u << 7)) != 0u);
                // Generated plants use 255. Exclude porosity and weak authored SSS.
                if (blue > 0.5f) discard_fragment();
            }
        }
        if (alpha < 0.5f) discard_fragment();
    }
    return float4(1.0f);
}

vertex TerrainShadowVertexOut terrain_shadow_vertex_vanilla(
        VanillaTerrainVertexIn in [[stage_in]],
        constant float4& wind [[buffer(terrainWindBuffer), function_constant(terrainUsesWind)]],
        constant VanillaTerrainFrame& frame [[buffer(terrainVanillaFrameBuffer)]],
        constant float4x4& projection [[buffer(terrainVanillaProjectionBuffer)]],
        constant uint* section [[buffer(terrainVanillaSectionBuffer), function_constant(terrainUsesVanillaSection)]],
        constant VanillaTerrainUniform26_3& terrain [[buffer(terrainVanillaUniformBuffer), function_constant(terrainUsesRenderPearl)]]) {
    int3 chunkPosition;
    float4x4 modelView;
    if (terrainUsesRenderPearl) {
        modelView = terrain.modelView;
        chunkPosition = terrainUsesVanillaMultidraw ? in.multiDrawChunkPosition
                : int3(reinterpret_cast<constant VanillaTerrainSection26_3*>(section)->position);
    } else {
        constant auto& chunk = *reinterpret_cast<constant VanillaTerrainSection26_2*>(section);
        modelView = chunk.modelView;
        chunkPosition = int3(chunk.position);
    }
    float3 relativePosition = in.localPosition
            + float3(chunkPosition - int3(frame.cameraBlock)) + float3(frame.cameraOffset);
    if (terrainUsesWind) relativePosition = swayPlant(relativePosition, (uint(in.packedLight.y) >> 12u) & 15u,
            (uint(in.packedLight.y) & 256u) != 0u, wind);
    TerrainShadowVertexOut out;
    out.position = (projection * modelView) * float4(relativePosition, 1.0f);
    out.position.y = -out.position.y;
    if (terrainShadowSamplesAtlas) out.atlasUv = in.atlasUv;
    return out;
}
