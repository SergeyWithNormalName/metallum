#ifndef METALLUM_TERRAIN_COMMON_H
#define METALLUM_TERRAIN_COMMON_H

#include <metal_stdlib>

namespace metallum_terrain {

using namespace metal;

constant uint TerrainShaderFeatures [[function_constant(0)]];
constant uint TerrainShaderPass [[function_constant(1)]];
constant uint TerrainReflectionMode [[function_constant(2)]];

constant uint terrainFeatures = is_function_constant_defined(TerrainShaderFeatures)
        ? TerrainShaderFeatures : 0u;
constant uint terrainPass = is_function_constant_defined(TerrainShaderPass)
        ? TerrainShaderPass : 0u;
constant uint terrainReflectionMode = is_function_constant_defined(TerrainReflectionMode)
        ? TerrainReflectionMode : 0u;

enum : uint {
    TERRAIN_VERTEX_LIGHT_SIDECAR = 1u << 0,
    TERRAIN_VERTEX_RAW_BLOCK_LIGHT = 1u << 1,
    TERRAIN_GI_DYNAMIC = 1u << 2,
};
constant bool terrainUsesVertexLightSidecar = (terrainFeatures & TERRAIN_VERTEX_LIGHT_SIDECAR) != 0u;
constant bool terrainUsesRawBlockLight = (terrainFeatures & TERRAIN_VERTEX_RAW_BLOCK_LIGHT) != 0u;
constant bool terrainUsesDynamicGi = (terrainFeatures & TERRAIN_GI_DYNAMIC) != 0u;

// Vanilla terrain binds Minecraft's existing per-frame and per-section
// std140 packets. The layout feature selects the 26.2 or RenderPearl ABI.
constant bool terrainUsesVanillaVertex = (terrainFeatures & (1u << 19)) != 0u;
constant bool terrainUsesSodiumVertex = !terrainUsesVanillaVertex;
constant bool terrainUsesRenderPearl = (terrainFeatures & (1u << 20)) != 0u;
constant bool terrainUsesVanillaMultidraw = (terrainFeatures & (1u << 21)) != 0u;
constant bool terrainUsesVanillaSection = terrainUsesVanillaVertex && !terrainUsesVanillaMultidraw;
constant bool terrainUsesVanillaLegacySection = terrainUsesVanillaVertex && !terrainUsesRenderPearl;

enum : uint {
    terrainGlobalsBuffer = 0,
    terrainDrawBuffer = 4,
    terrainLightmapTexture = 2,
    terrainSectionTimeTexture = 3,
    terrainVanillaFrameBuffer = 5,
    terrainVanillaProjectionBuffer = 6,
    terrainVanillaSectionBuffer = 10,
    terrainVanillaUniformBuffer = 8,
    terrainVanillaFogBuffer = 9,
    terrainLightSidecarBuffer = 21,
    terrainLightSidecarControlBuffer = 22,
    terrainWindBuffer = 23,
};

constant bool terrainUsesWind = terrainPass == 1u;

// Crossed plants use the spare face codes 7 (flowers), 15 (grass)
// and 8 (upper half). The shared edge of a tall plant has height 1.
inline bool isWindPlant(uint carrier) {
    return carrier == 7u || carrier == 15u || carrier == 8u;
}

// Bit 4 exists only in the vertex-to-fragment varying. It tells Temporal
// to lower history weight on moving cutouts without changing packed GI data.
inline uint movingPlantFlag(uint carrier, float strength) {
    return isWindPlant(carrier) && strength > 0.0f ? 16u : 0u;
}

// Fade before thin blades become subpixel. Share this envelope with the
// shadow pass and restore Temporal history as the displacement vanishes.
inline float plantWindFade(float distanceBlocks) {
    return 1.0f - smoothstep(8.0f, 22.0f, distanceBlocks);
}

inline float plantWindReactive(uint carrier, float distanceBlocks) {
    return (carrier & 16u) != 0u ? 0.55f * plantWindFade(distanceBlocks) : 0.0f;
}

inline float3 swayPlant(float3 relative, uint carrier, bool tip, float4 wind) {
    if (!isWindPlant(carrier) || wind.w <= 0.0f) return relative;
    float height = float(tip) + float(carrier == 8u);
    float fade = plantWindFade(length(relative));
    if (height == 0.0f || fade <= 0.0f) return relative;
    float2 ground = (relative.xz + wind.xy) / 256.0f;
    // Long gusts travel across a field, with a shorter crosswind ripple.
    float2 phase = float2(dot(ground, float2(12, 7)), dot(ground, float2(-19, 27)))
            - wind.z * float2(19, 37);
    float2 wave = sin(phase * 6.28318531f);
    float2 bend = float2(0.070f, 0.040f) * wave.x + float2(-0.018f, 0.029f) * wave.y;
    relative.xz += bend * (height * wind.w * fade);
    return relative;
}

// Written by Sodium UniformBufferManager.GlobalUniforms in std140 order.
// Keep the 32-bit RGSS flag as written by Std140Builder.putInt.
struct SodiumTerrainGlobals {
    float4x4 projection;
    float4x4 modelView;
    float4 fogColor;
    float2 environmentFog;
    float2 renderFog;
    float2 texelSize;
    float2 texCoordShrink;
    float fadePeriodInv;
    uint useRgss;
};

// Both Sodium versions send exactly 20 bytes. A regular float3 would move
// currentTime off byte 12 and round the size of the packet up to 32 bytes.
struct SodiumTerrainDraw {
    packed_float3 regionOffset;
    int currentTime;
    uint regionId;
};

static_assert(sizeof(SodiumTerrainGlobals) == 192, "Sodium terrain globals size");
static_assert(__builtin_offsetof(SodiumTerrainGlobals, projection) == 0, "projection offset");
static_assert(__builtin_offsetof(SodiumTerrainGlobals, modelView) == 64, "model-view offset");
static_assert(__builtin_offsetof(SodiumTerrainGlobals, fogColor) == 128, "fog color offset");
static_assert(__builtin_offsetof(SodiumTerrainGlobals, environmentFog) == 144, "environment fog offset");
static_assert(__builtin_offsetof(SodiumTerrainGlobals, renderFog) == 152, "render fog offset");
static_assert(__builtin_offsetof(SodiumTerrainGlobals, texelSize) == 160, "atlas texel size offset");
static_assert(__builtin_offsetof(SodiumTerrainGlobals, texCoordShrink) == 168, "atlas UV shrink offset");
static_assert(__builtin_offsetof(SodiumTerrainGlobals, fadePeriodInv) == 176, "fade period offset");
static_assert(__builtin_offsetof(SodiumTerrainGlobals, useRgss) == 180, "RGSS flag offset");
static_assert(sizeof(SodiumTerrainDraw) == 20, "Sodium terrain draw packet size");
static_assert(__builtin_offsetof(SodiumTerrainDraw, currentTime) == 12, "current time offset");
static_assert(__builtin_offsetof(SodiumTerrainDraw, regionId) == 16, "region identifier offset");

// The descriptor reads the 20-byte CompactChunkVertex at offsets 0, 8, 12, 16.
// This stage-in struct describes the converted types, so its C++ layout is not
// the layout of the mesh buffer.
struct SodiumTerrainVertexIn {
    uint2 positionWords [[attribute(0)]];
    float4 color [[attribute(1)]];
    uint2 atlasUvWords [[attribute(2)]];
    uint4 lightAndData [[attribute(3)]];
};

// DefaultVertexFormat.BLOCK: 28 bytes at offsets 0, 12, 16 and 24.
// RenderPearl's optional instance binding adds ChunkPosition and ChunkVisibility.
struct VanillaTerrainVertexIn {
    float3 localPosition [[attribute(0)]];
    float4 color [[attribute(1)]];
    float2 atlasUv [[attribute(2)]];
    int2 packedLight [[attribute(3)]];
    int3 multiDrawChunkPosition [[attribute(4), function_constant(terrainUsesVanillaMultidraw)]];
    float multiDrawChunkVisibility [[attribute(5), function_constant(terrainUsesVanillaMultidraw)]];
};

struct VanillaTerrainFrame {
    packed_int3 cameraBlock;
    uint flagsOrGlint;
    packed_float3 cameraOffset;
    uint gameTime;
};

struct VanillaTerrainSection26_2 {
    float4x4 modelView;
    float visibility;
    uint padding;
    uint2 atlasSize;
    packed_int3 position;
};

struct VanillaTerrainSection26_3 {
    packed_int3 position;
    float visibility;
};

struct VanillaTerrainUniform26_3 {
    float4x4 modelView;
    uint2 atlasSize;
};

struct TerrainFragmentGlobals {
    float4 fogColor;
    float2 environmentFog;
    float2 renderFog;
    float2 texelSize;
    uint useRgss;
};

struct VanillaTerrainFog {
    float4 color;
    float2 environmental;
    float2 renderDistance;
};

static_assert(__builtin_offsetof(VanillaTerrainFrame, cameraOffset) == 16, "VanillaTerrainFrame.cameraOffset offset");
static_assert(sizeof(VanillaTerrainFrame) == 32, "Vanilla terrain camera prefix size");

// Both global blocks begin with the camera prefix. RGSS lives at byte 52 in
// Minecraft 26.2 and byte 44 in RenderPearl. RenderPearl binds only 48 bytes.
inline uint vanillaTerrainRgss(constant uint* frame) {
    return frame[terrainUsesRenderPearl ? 11 : 13];
}
static_assert(__builtin_offsetof(VanillaTerrainSection26_2, visibility) == 64, "VanillaTerrainSection26_2.visibility offset");
static_assert(__builtin_offsetof(VanillaTerrainSection26_2, atlasSize) == 72, "VanillaTerrainSection26_2.atlasSize offset");
static_assert(__builtin_offsetof(VanillaTerrainSection26_2, position) == 80, "VanillaTerrainSection26_2.position offset");
static_assert(__builtin_offsetof(VanillaTerrainSection26_3, visibility) == 12, "VanillaTerrainSection26_3.visibility offset");
static_assert(__builtin_offsetof(VanillaTerrainUniform26_3, atlasSize) == 64, "VanillaTerrainUniform26_3.atlasSize offset");

inline TerrainFragmentGlobals terrainFragmentGlobals(
        constant SodiumTerrainGlobals& sodium, constant uint* frame,
        constant VanillaTerrainSection26_2& section, constant VanillaTerrainUniform26_3& terrain,
        constant VanillaTerrainFog& fog) {
    if (terrainUsesVanillaVertex) {
        const uint2 size = terrainUsesRenderPearl ? terrain.atlasSize : section.atlasSize;
        const uint rgss = vanillaTerrainRgss(frame);
        return {fog.color, fog.environmental, fog.renderDistance, 1.0f / float2(size), rgss};
    }
    return {sodium.fogColor, sodium.environmentFog, sodium.renderFog, sodium.texelSize, sodium.useRgss};
}

struct TerrainVertexOut {
    float4 position [[position]];
    float4 litColor;
    float4 tintColor;
    float2 atlasUv;
    float2 fogDistance;
    float fadeFactor;
    float3 viewPosition;
    float skyVisibility;
    float blockLight;
    uint material [[flat]];
    uint positionCarrier [[flat]];
    float4 giLighting [[function_constant(terrainUsesDynamicGi)]];
};

inline float3 decodeSodiumPosition(uint2 words) {
    constexpr uint3 shifts(0u, 10u, 20u);
    uint3 hi = (uint3(words.x) >> shifts) & 0x3ffu;
    uint3 lo = (uint3(words.y) >> shifts) & 0x3ffu;
    return float3((hi << 10u) | lo) * (32.0f / 1048576.0f) - 8.0f;
}

inline float3 decodeSodiumSectionOffset(uint drawId) {
    const uint3 section((drawId >> 5u) & 7u, drawId & 3u, (drawId >> 2u) & 7u);
    return float3(section) * 16.0f;
}

inline uint decodeSodiumPositionCarrier(uint2 words) {
    return (words.x >> 30u) | ((words.y >> 30u) << 2u);
}

inline float2 decodeSodiumAtlasUv(uint2 words, float2 shrink) {
    const float2 uv = float2(words & 0x7fffu) * (1.0f / 32768.0f);
    const float2 bias = select(float2(-1.0f), float2(1.0f), (words & 0x8000u) != 0u);
    return fma(bias, shrink, uv);
}

}  // namespace metallum_terrain

#endif
