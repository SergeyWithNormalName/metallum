#ifndef METALLUM_TERRAIN_GI_H
#define METALLUM_TERRAIN_GI_H

#include <metal_stdlib>

namespace metallum_terrain {

using namespace metal;

enum : uint {
    terrainGiCameraBuffer = 16,
    terrainGiParamsBuffer = 25,
    terrainGiTopologyNearBuffer = 28,
    terrainGiTopologyFarBuffer = 29,
    terrainGiAtlasRedTexture = 6,
    terrainGiAtlasGreenTexture = 7,
    terrainGiAtlasBlueTexture = 8,
    terrainGiConfidenceTexture = 9,
};

// Prefix of VoxelShadowBindingAbi. Keep the absolute block origin as integer
// coordinates until after subtracting the GI cascade or topology origin.
struct TerrainGiCamera {
    float4x4 worldFromView;
    int4 cameraBlockAndFlags;
    float4 cameraFractionAndMinTrans;
};

// Matches GiLiveLayout's 208-byte vertex receiver packet and the Swift binder.
struct TerrainGiParams {
    int4 cascadeOrigins[3];
    float4 cascadeScaleAndCellSize[3];
    uint4 receiverState;
    uint4 atlasState;
    uint2 sampleableBrickMasks[3];
    uint2 reserved;
    int4 fineTopologyOrigins[3];
};

static_assert(sizeof(TerrainGiCamera) == 96, "GI camera prefix size");
static_assert(__builtin_offsetof(TerrainGiCamera, cameraBlockAndFlags) == 64, "GI camera origin offset");
static_assert(__builtin_offsetof(TerrainGiCamera, cameraFractionAndMinTrans) == 80, "GI camera fraction offset");
static_assert(sizeof(TerrainGiParams) == 208, "GI receiver packet size");
static_assert(__builtin_offsetof(TerrainGiParams, cascadeScaleAndCellSize) == 48, "GI cascade scales offset");
static_assert(__builtin_offsetof(TerrainGiParams, receiverState) == 96, "GI receiver state offset");
static_assert(__builtin_offsetof(TerrainGiParams, atlasState) == 112, "GI atlas state offset");
static_assert(__builtin_offsetof(TerrainGiParams, sampleableBrickMasks) == 128, "GI sampleable mask offset");
static_assert(__builtin_offsetof(TerrainGiParams, fineTopologyOrigins) == 160, "GI topology origins offset");

constant float giInwardSurfaceEpsilon = 1.0f / 1024.0f;
constant int giCascadeEdge = 32;
constant uint giLiveAbiVersion = 5;

inline float3 giFaceNormal(uint faceCode) {
    constexpr float3 normals[6] = {
        float3(-1.0f, 0.0f, 0.0f), float3(1.0f, 0.0f, 0.0f),
        float3(0.0f, -1.0f, 0.0f), float3(0.0f, 1.0f, 0.0f),
        float3(0.0f, 0.0f, -1.0f), float3(0.0f, 0.0f, 1.0f),
    };
    return normals[faceCode - 1];
}

inline bool giInsideCell(int3 cell, int edge) {
    return all(cell >= 0) && all(cell < edge);
}

inline uint giTopologyCellIndex(int3 cell, int edge) {
    return uint((cell.z * edge + cell.y) * edge + cell.x);
}

inline uint giTopologyWorldCellIndex(int3 cell, int3 cellOrigin) {
    // G3's fine topology uses a stable slot for each overlapping world cell on scroll.
    return giTopologyCellIndex((cell + cellOrigin) & (giCascadeEdge - 1), giCascadeEdge);
}

template <int edge>
inline bool giCoarseFaceAccessible(
        float3 surface, float3 normal, int3 topologyOrigin, int3 cameraBlock,
        device const uint* topology) {
    constexpr int wordsPerCell = edge * edge * edge / 32 + 1;
    const int axis = abs(normal.x) > 0.5f ? 0 : (abs(normal.y) > 0.5f ? 1 : 2);
    const int axisA = (axis + 1) % 3;
    const int axisB = (axis + 2) % 3;
    const int sign = normal[axis] > 0.0f ? 1 : -1;
    const float3 local = surface - normal * giInwardSurfaceEpsilon - float3(topologyOrigin - cameraBlock);
    if (any(local < 0.0f) || any(local >= float(giCascadeEdge * edge))) return false;

    const int3 owner = int3(floor(local));
    const int3 cellOrigin = topologyOrigin / edge;
    const bool boundaryA = abs(local[axisA] - round(local[axisA])) < 0.0001f;
    const bool boundaryB = abs(local[axisB] - round(local[axisB])) < 0.0001f;
    bool physicalOwner = false;
    for (int a = boundaryA ? -1 : 0; a <= 0; ++a) {
        for (int b = boundaryB ? -1 : 0; b <= 0; ++b) {
            int3 column = owner;
            column[axisA] += a;
            column[axisB] += b;
            if (!giInsideCell(column, giCascadeEdge * edge)) return false;
            int3 cell = column / edge;
            uint base = giTopologyWorldCellIndex(cell, cellOrigin) * wordsPerCell;
            const uint status = topology[base];
            if (status != 1u && status != 2u) return false;

            int3 child = column - cell * edge;
            uint bit = giTopologyCellIndex(child, edge);
            if (status == 2u && (topology[base + 1u + bit / 32u] & (1u << (bit & 31u))) != 0u) {
                physicalOwner = true;
            }
            child[axis] += sign;
            // Require the fine air column to connect to a fully known adjacent AIR cell.
            for (int distance = 0; distance < 8; ++distance) {
                if (child[axis] < 0 || child[axis] >= edge) break;
                bit = giTopologyCellIndex(child, edge);
                if (status == 2u && (topology[base + 1u + bit / 32u] & (1u << (bit & 31u))) != 0u) return false;
                child[axis] += sign;
            }
            cell[axis] += sign;
            if (!giInsideCell(cell, giCascadeEdge)) return false;
            base = giTopologyWorldCellIndex(cell, cellOrigin) * wordsPerCell;
            if (topology[base] != 1u) return false;
        }
    }
    return physicalOwner;
}

inline bool giFootprintSampleable(float3 sampleCell, uint2 sampleableMask) {
    const float3 footprint = sampleCell - 0.5f;
    const uint3 lo = uint3(clamp(floor(footprint), 0.0f, 31.0f)) >> 3u;
    const uint3 hi = uint3(clamp(ceil(footprint), 0.0f, 31.0f)) >> 3u;
    for (uint z = lo.z; z <= hi.z; ++z) {
        for (uint y = lo.y; y <= hi.y; ++y) {
            for (uint x = lo.x; x <= hi.x; ++x) {
                const uint brickId = (z * 4u + y) * 4u + x;
                const uint maskWord = brickId < 32u ? sampleableMask.x : sampleableMask.y;
                if ((maskWord & (1u << (brickId & 31u))) == 0u) return false;
            }
        }
    }
    return true;
}

using TerrainGiAtlas = texture3d<float, access::read>;

inline float3 giDecodePackedFace(float4 packedPair, uint faceIndex) {
    const uint4 words = uint4(round(packedPair * 65535.0f));
    const uint faceWord = (faceIndex & 1u) == 0u ? words.x | (words.y << 16u) : words.z | (words.w << 16u);
    const uint3 energy = (uint3(faceWord) >> uint3(0u, 9u, 18u)) & 511u;
    return float3(energy) * exp2(float(faceWord >> 27u) - 24.0f);
}

// The result's RGB is premultiplied by the cascade blend weight. Alpha is
// coverage, allowing a zero-confidence near cascade to leave a valid far sample intact.
template <uint cascade>
inline float4 blendGiCascade(
        float4 accumulated, float3 surface, float3 normal, int3 cameraBlock, uint faceIndex,
        constant TerrainGiParams& params, device const uint* topology,
        TerrainGiAtlas redAtlas, TerrainGiAtlas greenAtlas, TerrainGiAtlas blueAtlas, TerrainGiAtlas confidenceAtlas) {
    if ((params.receiverState.x & (1u << cascade)) == 0u) return accumulated;

    const float3 shiftedSurface = surface - normal * giInwardSurfaceEpsilon;
    const float3 local = (shiftedSurface + float3(cameraBlock - params.cascadeOrigins[cascade].xyz))
            * params.cascadeScaleAndCellSize[cascade].xyz;
    if (any(local < 0.0f) || any(local >= 1.0f)) return accumulated;
    if (cascade != 0 && (params.fineTopologyOrigins[cascade].w == 0
            || !giCoarseFaceAccessible<cascade == 1 ? 4 : 8>(
                    surface, normal, params.fineTopologyOrigins[cascade].xyz, cameraBlock, topology))) return accumulated;

    const float3 cell = local * float(giCascadeEdge);
    const float3 sampleCell = clamp(cascade == 0 ? cell : floor(cell) + 0.5f, 0.5f, 31.5f);
    if (!giFootprintSampleable(sampleCell, params.sampleableBrickMasks[cascade])) return accumulated;

    const float3 tapPosition = sampleCell - 0.5f;
    const int3 tapBase = int3(floor(tapPosition));
    const float3 tapFraction = fract(tapPosition);
    float3 irradiance(0.0f);
    float surfaceCoverage = 0.0f;
    float knownSum = 0.0f;
    for (int z = 0; z < 2; ++z) {
        for (int y = 0; y < 2; ++y) {
            for (int x = 0; x < 2; ++x) {
                const int3 tapOffset(x, y, z);
                const int3 tapCell = tapBase + tapOffset;
                if (!giInsideCell(tapCell, giCascadeEdge)) continue;
                const float3 tapWeights = mix(1.0f - tapFraction, tapFraction, float3(tapOffset));
                const float weight = tapWeights.x * tapWeights.y * tapWeights.z;
                if (!(weight > 0.0f)) continue;

                const uint3 atlasCell = uint3(tapCell + int3(0, 0, int(cascade) * giCascadeEdge));
                const float2 confidenceCoverage = confidenceAtlas.read(atlasCell).rg;
                const uint faceMask = uint(round(confidenceCoverage.g * 255.0f));
                if ((faceMask & (1u << faceIndex)) == 0u) continue;
                const float4 pair = faceIndex < 2u ? redAtlas.read(atlasCell)
                        : (faceIndex < 4u ? greenAtlas.read(atlasCell) : blueAtlas.read(atlasCell));
                irradiance += giDecodePackedFace(pair, faceIndex) * weight;
                surfaceCoverage += weight;
                knownSum += confidenceCoverage.r * weight;
            }
        }
    }
    if (!all(isfinite(irradiance)) || !(surfaceCoverage > 0.0f && surfaceCoverage <= 1.00001f)) return accumulated;
    const float sparseScale = min(1.0f / surfaceCoverage, 8.0f);
    const float support = saturate(knownSum * sparseScale);
    if (!(support > 0.0f)) return accumulated;

    const float3 edgeDistance = min(local, 1.0f - local);
    const float edge = min(edgeDistance.x, min(edgeDistance.y, edgeDistance.z));
    const float fade = smoothstep(0.0f, float(params.atlasState.y) / float(giCascadeEdge), edge);
    return mix(accumulated, float4(max(irradiance * sparseScale, 0.0f), 1.0f), fade * support);
}

inline float4 sampleTerrainDynamicGi(
        float3 cameraRelativePosition, uint positionCarrier,
        constant TerrainGiCamera& camera, constant TerrainGiParams& params,
        device const uint* topologyNear, device const uint* topologyFar,
        TerrainGiAtlas redAtlas, TerrainGiAtlas greenAtlas, TerrainGiAtlas blueAtlas, TerrainGiAtlas confidenceAtlas) {
    const uint faceCode = positionCarrier & 7u;
    const bool carrierSafe = params.receiverState.y == 1u;
    const bool strictAxis = (positionCarrier & 8u) != 0u && faceCode >= 1u && faceCode <= 6u;
    if (!carrierSafe || !strictAxis || params.receiverState.z != giLiveAbiVersion) return float4(0.0f);

    const float3 normal = giFaceNormal(faceCode);
    const int3 cameraBlock = camera.cameraBlockAndFlags.xyz;
    const float3 surface = camera.cameraFractionAndMinTrans.xyz + cameraRelativePosition;
    const uint faceIndex = faceCode - 1u;

    const float4 far = blendGiCascade<2>(float4(0.0f), surface, normal, cameraBlock, faceIndex, params, topologyFar,
                                       redAtlas, greenAtlas, blueAtlas, confidenceAtlas);
    const float4 middle = blendGiCascade<1>(far, surface, normal, cameraBlock, faceIndex, params, topologyNear,
                                          redAtlas, greenAtlas, blueAtlas, confidenceAtlas);
    return blendGiCascade<0>(middle, surface, normal, cameraBlock, faceIndex, params, topologyNear,
                             redAtlas, greenAtlas, blueAtlas, confidenceAtlas);
}

}  // namespace metallum_terrain

#endif
