#include <metal_stdlib>
using namespace metal;

/** G1 field-only coverage reduction retained as the neutral mechanical baseline. */
kernel void metallum_gi_field_downsample_v1(
    texture3d<half, access::read> sourceField [[texture(0)]],
    texture3d<half, access::read> sourceCoverage [[texture(1)]],
    texture3d<half, access::write> destinationField [[texture(2)]],
    texture3d<half, access::write> destinationCoverage [[texture(3)]],
    uint3 destinationPosition [[thread_position_in_grid]]
) {
    if (destinationPosition.x >= destinationField.get_width()
            || destinationPosition.y >= destinationField.get_height()
            || destinationPosition.z >= destinationField.get_depth()) {
        return;
    }
    uint3 sourceBase = destinationPosition * 2u;
    float4 weightedPayload = float4(0.0f);
    float support = 0.0f;
    for (uint z = 0u; z < 2u; ++z) {
        for (uint y = 0u; y < 2u; ++y) {
            for (uint x = 0u; x < 2u; ++x) {
                uint3 sourcePosition = sourceBase + uint3(x, y, z);
                float childCoverage = clamp(float(sourceCoverage.read(sourcePosition).r), 0.0f, 1.0f);
                weightedPayload += float4(sourceField.read(sourcePosition)) * childCoverage;
                support += childCoverage;
            }
        }
    }
    float inverseSupport = support > 1.0e-6f ? 1.0f / support : 0.0f;
    destinationField.write(half4(weightedPayload * inverseSupport), destinationPosition);
    destinationCoverage.write(half4(half(support * 0.125f), 0.0h, 0.0h, 0.0h),
            destinationPosition);
}

constant ushort metallumGiValidityUnknown = 0u;
constant ushort metallumGiValidityKnownEmpty = 1u;
constant ushort metallumGiValidityKnownContent = 2u;
constant ushort metallumGiValidityKnownFallback = 3u;
constant ushort metallumGiPaletteUnknown = 0u;
constant ushort metallumGiPaletteAir = 1u;
constant ushort metallumGiPaletteFallback = 2u;
constant ushort metallumGiPaletteFallbackProvenance = 1u << 4u;

/**
 * G2 semantic reduction. Unknown children have zero weight. Albedo, emission and six face weights
 * retain averages plus explicit support instead of summing radiance arbitrarily. Medium and
 * provenance are exact conservative ORs; palette ID is retained only when all contributing
 * material cells agree, otherwise the explicit fallback ID/provenance is used.
 */
kernel void metallum_gi_semantic_downsample_v1(
    texture3d<half, access::read> sourceMaterial [[texture(0)]],
    texture3d<half, access::read> sourceEmission [[texture(1)]],
    texture3d<half, access::read> sourceFaces0 [[texture(2)]],
    texture3d<half, access::read> sourceFaces1 [[texture(3)]],
    texture3d<ushort, access::read> sourceState [[texture(4)]],
    texture3d<ushort, access::read> sourcePalette [[texture(5)]],
    texture3d<half, access::read> sourceCoverage [[texture(6)]],
    texture3d<half, access::write> destinationMaterial [[texture(7)]],
    texture3d<half, access::write> destinationEmission [[texture(8)]],
    texture3d<half, access::write> destinationFaces0 [[texture(9)]],
    texture3d<half, access::write> destinationFaces1 [[texture(10)]],
    texture3d<ushort, access::write> destinationState [[texture(11)]],
    texture3d<ushort, access::write> destinationPalette [[texture(12)]],
    texture3d<half, access::write> destinationCoverage [[texture(13)]],
    uint3 destinationPosition [[thread_position_in_grid]]
) {
    if (destinationPosition.x >= destinationMaterial.get_width()
            || destinationPosition.y >= destinationMaterial.get_height()
            || destinationPosition.z >= destinationMaterial.get_depth()) {
        return;
    }

    uint3 sourceBase = destinationPosition * 2u;
    float3 weightedAlbedo = float3(0.0f);
    float albedoSupport = 0.0f;
    float3 weightedEmission = float3(0.0f);
    float emissionSupport = 0.0f;
    float4 faceWeights0 = float4(0.0f);
    float2 faceWeights1 = float2(0.0f);
    float knownSupport = 0.0f;
    ushort mediumMask = 0u;
    ushort provenanceMask = 0u;
    ushort commonPalette = metallumGiPaletteUnknown;
    bool paletteInitialized = false;
    bool mixedPalette = false;
    bool anyContent = false;
    bool anyFallback = false;

    for (uint z = 0u; z < 2u; ++z) {
        for (uint y = 0u; y < 2u; ++y) {
            for (uint x = 0u; x < 2u; ++x) {
                uint3 sourcePosition = sourceBase + uint3(x, y, z);
                float coverage = clamp(float(sourceCoverage.read(sourcePosition).r), 0.0f, 1.0f);
                ushort4 state = sourceState.read(sourcePosition);
                ushort validity = state.g;
                if (coverage <= 0.0f || validity == metallumGiValidityUnknown) {
                    continue;
                }

                knownSupport += coverage;
                mediumMask |= state.r;
                provenanceMask |= state.b;
                anyFallback = anyFallback || validity == metallumGiValidityKnownFallback;

                half4 materialSample = sourceMaterial.read(sourcePosition);
                float occupancy = clamp(float(materialSample.a), 0.0f, 1.0f);
                float materialWeight = coverage * occupancy;
                if (materialWeight > 0.0f) {
                    anyContent = true;
                    weightedAlbedo += float3(materialSample.rgb) * materialWeight;
                    albedoSupport += materialWeight;
                    ushort palette = sourcePalette.read(sourcePosition).r;
                    if (!paletteInitialized) {
                        commonPalette = palette;
                        paletteInitialized = true;
                    } else {
                        mixedPalette = mixedPalette || palette != commonPalette;
                    }
                }

                if (validity == metallumGiValidityKnownContent) {
                    half4 emissionSample = sourceEmission.read(sourcePosition);
                    float childEmissionSupport = coverage * clamp(float(emissionSample.a), 0.0f, 1.0f);
                    weightedEmission += max(float3(emissionSample.rgb), float3(0.0f)) * childEmissionSupport;
                    emissionSupport += childEmissionSupport;
                }

                faceWeights0 += clamp(float4(sourceFaces0.read(sourcePosition)), 0.0f, 1.0f) * coverage;
                faceWeights1 += clamp(float2(sourceFaces1.read(sourcePosition).rg), 0.0f, 1.0f) * coverage;
            }
        }
    }

    float inverseAlbedo = albedoSupport > 1.0e-6f ? 1.0f / albedoSupport : 0.0f;
    float inverseEmission = emissionSupport > 1.0e-6f ? 1.0f / emissionSupport : 0.0f;
    float inverseKnown = knownSupport > 1.0e-6f ? 1.0f / knownSupport : 0.0f;
    half4 parentMaterial = anyFallback
        ? half4(0.0h, 0.0h, 0.0h, 1.0h)
        : half4(half3(weightedAlbedo * inverseAlbedo), half(albedoSupport * inverseKnown));
    destinationMaterial.write(parentMaterial, destinationPosition);
    half4 parentEmission = anyFallback
        ? half4(0.0h)
        : half4(half3(weightedEmission * inverseEmission), half(emissionSupport * inverseKnown));
    destinationEmission.write(parentEmission, destinationPosition);
    half4 parentFaces0 = anyFallback ? half4(0.0h) : half4(faceWeights0 * inverseKnown);
    half2 parentFaces1 = anyFallback ? half2(0.0h) : half2(faceWeights1 * inverseKnown);
    destinationFaces0.write(parentFaces0, destinationPosition);
    destinationFaces1.write(half4(parentFaces1, 0.0h, 0.0h), destinationPosition);
    destinationCoverage.write(half4(half(knownSupport * 0.125f), 0.0h, 0.0h, 0.0h),
            destinationPosition);

    ushort parentValidity = metallumGiValidityUnknown;
    ushort parentPalette = metallumGiPaletteUnknown;
    if (anyFallback) {
        parentValidity = metallumGiValidityKnownFallback;
        parentPalette = metallumGiPaletteFallback;
    } else if (anyContent) {
        parentValidity = metallumGiValidityKnownContent;
        if (mixedPalette) {
            parentPalette = metallumGiPaletteFallback;
            provenanceMask |= metallumGiPaletteFallbackProvenance;
        } else {
            parentPalette = commonPalette;
        }
    } else if (knownSupport >= 7.999f) {
        parentValidity = metallumGiValidityKnownEmpty;
        parentPalette = metallumGiPaletteAir;
    }
    destinationState.write(ushort4(mediumMask, parentValidity, provenanceMask, 0u), destinationPosition);
    destinationPalette.write(ushort4(parentPalette, 0u, 0u, 0u), destinationPosition);
}

// G3 direct-source ABI. This remains a compute-only field path: it has no terrain
// binding, receiver, reflectance/albedo input, or bounce transport.
constant uint metallumGiDirectUnknown = 0u;
constant uint metallumGiDirectEmpty = 1u;
constant uint metallumGiDirectContent = 2u;
constant uint metallumGiDirectFallback = 3u;
constant uint metallumGiDirectBrickEdge = 8u;
constant uint metallumGiDirectCellsPerBrick = 512u;
constant uint metallumGiDirectMaxSourcesPerBrick = 16u;
constant uint metallumGiDirectDdaSteps = 32u;

struct MetallumGiDirectHeaderV1 {
    uint abiVersion;
    uint headerBytes;
    ulong worldGeneration;
    ulong clipmapGeneration;
    ulong paletteGeneration;
    ulong contentGeneration;
    ulong staticSourceEpoch;
    ulong environmentEpoch;
    int origins[9];
    float4 sunDirectionAndEnabled;
    float4 sunRgbAndEnabled;
    float4 skyRgbAndEnabled;
    uint dirtyBrickCount;
    uint sourceCount;
    uint flags;
    uint reserved0;
};

struct MetallumGiDirectBrickV1 {
    uint cascade;
    int brickX;
    int brickY;
    int brickZ;
    uint sourceOffset;
    uint sourceCount;
    ulong stamp;
};

struct MetallumGiDirectCellV1 {
    half4 emissionRgbIntensity;
    uchar geometryState;
    uchar faceWeights[6];
    uchar emissionEscapeMask;
    uint fineWords[16]; // accepted 4^3/8^3 occupancy; C0 does not consume it
};

static_assert(sizeof(MetallumGiDirectCellV1) == 80, "G3 fine-topology cell ABI");

struct MetallumGiDirectSourceV1 {
    // Static BLOCK source only; xyz is relative to the descriptor cascade origin.
    float4 positionRadius;
    float4 rgbIntensity;
    uint fineWords[16]; // exact source-cell snapshot, independent of G3 batch order
    uint fineStatus;
    uint reserved[3];
};
static_assert(sizeof(MetallumGiDirectSourceV1) == 112, "G3 fine source endpoint ABI");

inline bool metallum_gi_direct_inside(int3 position) {
    return all(position >= int3(0)) && all(position < int3(32));
}

constant uint metallumGiDirectEdge = 32u;
constant uint metallumGiDirectFaceCount = 6u;

// UNKNOWN and FALLBACK are deliberately conservative occluders. Only a known
// empty cell permits a direct source ray to pass.
inline bool metallum_gi_direct_occludes(
    texture3d<uint, access::read> geometry,
    int3 position
) {
    return geometry.read(uint3(position)).r != metallumGiDirectEmpty;
}

inline bool metallum_gi_direct_visible_to_boundary(
    texture3d<uint, access::read> geometry,
    int3 start,
    float3 direction
) {
    if (dot(direction, direction) <= 1.0e-8f) return false;
    float3 unitDirection = normalize(direction);
    int3 previous = start;
    bool observedKnownEmpty = false;
    for (uint step = 1u; step <= metallumGiDirectDdaSteps; ++step) {
        int3 position = start + int3(round(unitDirection * float(step)));
        if (all(position == previous)) continue;
        previous = position;
        // Leaving directly from a content cell at the clipmap boundary is not proof of sky.
        // At least one authoritative AIR cell must connect the surface to the boundary.
        if (!metallum_gi_direct_inside(position)) return observedKnownEmpty;
        if (metallum_gi_direct_occludes(geometry, position)) return false;
        observedKnownEmpty = true;
    }
    return false;
}

inline bool metallum_gi_direct_visible_to_source(
    texture3d<uint, access::read> geometry,
    int3 start,
    int3 source
) {
    float3 delta = float3(source - start);
    float distance = length(delta);
    if (distance <= 1.0e-5f) return true;
    uint steps = min(metallumGiDirectDdaSteps, uint(ceil(distance)));
    int3 previous = start;
    // Do not classify the source cell itself as an intervening occluder.
    for (uint step = 1u; step < steps; ++step) {
        int3 position = start + int3(round(normalize(delta) * float(step)));
        if (all(position == previous)) continue;
        previous = position;
        if (!metallum_gi_direct_inside(position)) return false;
        // ceil(distance) bounds the loop, but component-wise round() can reach a diagonal
        // endpoint one iteration early. The endpoint is the emissive CONTENT cell itself, not
        // an intervening occluder; treating it as geometry made common diagonal point lights
        // disappear from the direct field and therefore from the one-bounce transport.
        if (all(position == source)) return true;
        if (metallum_gi_direct_occludes(geometry, position)) return false;
    }
    return metallum_gi_direct_inside(source);
}

inline int3 metallum_gi_direct_face_normal(uint face) {
    switch (face) {
    case 0u: return int3(-1, 0, 0);
    case 1u: return int3( 1, 0, 0);
    case 2u: return int3( 0,-1, 0);
    case 3u: return int3( 0, 1, 0);
    case 4u: return int3( 0, 0,-1);
    default: return int3( 0, 0, 1);
    }
}

// Conservative segment traversal in cascade-cell coordinates. The caller
// supplies a point nudged outward from an accepted face and an emitter point.
// All cells touched at an exact edge/corner are checked (supercover); only the
// listed known-content source endpoint is exempt, as in the current G3 path.
inline bool metallum_gi_direct_visible_from_face(
    texture3d<uint, access::read> geometry,
    float3 faceStart,
    float3 sourcePoint,
    int3 sourceCell
) {
    float3 direction = sourcePoint - faceStart;
    float distanceSquared = dot(direction, direction);
    if (!all(isfinite(faceStart)) || !all(isfinite(sourcePoint))
            || !(distanceSquared > 1.0e-10f)) return false;
    if (!metallum_gi_direct_inside(sourceCell)) return false;
    uint sourceState = geometry.read(uint3(sourceCell)).r;
    if (sourceState != metallumGiDirectEmpty && sourceState != metallumGiDirectContent) return false;
    int3 cell = int3(floor(faceStart));
    int3 step = int3(sign(direction));
    if (!metallum_gi_direct_inside(cell)) return false;
    if (!all(cell == sourceCell) && metallum_gi_direct_occludes(geometry, cell)) return false;

    float3 tDelta = float3(INFINITY);
    float3 tMax = float3(INFINITY);
    for (uint axis = 0u; axis < 3u; ++axis) {
        if (step[axis] > 0) {
            tDelta[axis] = 1.0f / abs(direction[axis]);
            tMax[axis] = (float(cell[axis] + 1) - faceStart[axis]) / direction[axis];
        } else if (step[axis] < 0) {
            tDelta[axis] = 1.0f / abs(direction[axis]);
            tMax[axis] = (float(cell[axis]) - faceStart[axis]) / direction[axis];
        }
    }

    for (uint crossingIndex = 0u; crossingIndex < metallumGiDirectDdaSteps; ++crossingIndex) {
        float crossing = min(tMax.x, min(tMax.y, tMax.z));
        if (!isfinite(crossing)) return false;
        if (crossing > 1.0f) return true;
        bool3 tied = abs(tMax - float3(crossing)) <= 1.0e-6f;
        if (!any(tied)) return false;

        // Every nonempty subset of tied axes is a cell touched at this edge or
        // corner. Reject out-of-field and every state other than known EMPTY.
        for (uint subset = 1u; subset < 8u; ++subset) {
            bool3 useAxis = bool3((subset & 1u) != 0u,
                                  (subset & 2u) != 0u,
                                  (subset & 4u) != 0u);
            if (any(useAxis && !tied)) continue;
            int3 candidate = cell + select(int3(0), step, useAxis);
            if (!metallum_gi_direct_inside(candidate)) return false;
            if (!all(candidate == sourceCell)
                    && metallum_gi_direct_occludes(geometry, candidate)) return false;
        }
        // A terminal edge/corner still touches side cells: check them before success.
        if (crossing >= 1.0f) return true;
        cell += select(int3(0), step, tied);
        tMax += select(float3(0.0f), tDelta, tied);
    }
    return false; // traversal bound exhausted: fail closed
}


// Return every supported incident face whose outward hemisphere contains the
// point source and whose supercover ray is visible. G3 energy is cell irradiance
// (not a face-area budget): preserve the legacy per-patch scale on each lit face.
// G4 applies the outgoing hemisphere and exact patch solid angle independently.
inline uint metallum_gi_direct_surface_visible_faces_to_source(
    texture3d<uint, access::read> geometry,
    MetallumGiDirectCellV1 cell,
    int3 position,
    float3 sourcePoint
) {
    int3 sourceCell = int3(floor(sourcePoint));
    if (!metallum_gi_direct_inside(sourceCell)) return 0u;
    // Preserve analytic self-source admission: support gating applies to external sources.
    if (all(position == sourceCell)) return (1u << metallumGiDirectFaceCount) - 1u;
    uint visibleFaces = 0u;
    float3 center = float3(position) + 0.5f;
    for (uint face = 0u; face < metallumGiDirectFaceCount; ++face) {
        if (cell.faceWeights[face] == 0u) continue;
        float3 normal = float3(metallum_gi_direct_face_normal(face));
        float3 faceCenter = center + 0.5f * normal;
        // The face normal points from the surface toward the incident source.
        // Keep all positive-cosine lobes; choosing only the largest one can
        // erase a valid outgoing direction on another illuminated face.
        if (!(dot(normal, sourcePoint - faceCenter) > 0.0f)) continue;
        float3 start = center + (0.5f + 1.0e-4f) * normal;
        if (metallum_gi_direct_visible_from_face(geometry, start, sourcePoint, sourceCell)) {
            visibleFaces |= 1u << face;
        }
    }
    return visibleFaces;
}

// Prove the source's internal path with the exact G2 source-cell packet.
// Other cells use the existing coarse known-AIR proof. Reading partially
// populated receiver fine buffers here would make injection depend on batch
// order and leave early bricks dark after a clipmap origin change.
inline uint metallum_gi_direct_fine_state(texture3d<uint, access::read> geometry,
    int cellSize, int3 finePosition, MetallumGiDirectSourceV1 source) {
    if (any(finePosition < int3(0)) || any(finePosition >= int3(32 * cellSize))) return 0u;
    int3 cell = finePosition / cellSize;
    bool sourceEndpoint = all(cell == int3(floor(source.positionRadius.xyz / float(cellSize))));
    if (!sourceEndpoint) return geometry.read(uint3(cell)).r == 1u ? 1u : 0u;
    uint status = source.fineStatus;
    if (status == 1u) return 1u;
    if (status != 2u) return 0u;
    int3 local = finePosition - cell * cellSize;
    uint bit = uint((local.z * cellSize + local.y) * cellSize + local.x);
    return (source.fineWords[bit / 32u] & (1u << (bit & 31u))) == 0u ? 1u : 2u;
}

inline bool metallum_gi_direct_fine_visible(texture3d<uint, access::read> geometry,
    int cellSize, float3 start, float3 end, MetallumGiDirectSourceV1 source) {
    int3 sourceCell = int3(floor(end));
    if (metallum_gi_direct_fine_state(geometry, cellSize, sourceCell, source) == 0u) return false;
    int3 cell = int3(floor(start));
    float3 direction = end - start;
    int3 step = int3(sign(direction));
    float3 delta = float3(INFINITY);
    float3 next = float3(INFINITY);
    for (uint axis = 0u; axis < 3u; ++axis) if (step[axis] != 0) {
        delta[axis] = abs(1.0f / direction[axis]);
        float boundary = float(cell[axis] + (step[axis] > 0 ? 1 : 0));
        next[axis] = (boundary - start[axis]) / direction[axis];
    }
    for (uint iteration = 0u; iteration < 128u; ++iteration) {
        if (!all(cell == sourceCell)
                && metallum_gi_direct_fine_state(geometry, cellSize, cell, source) != 1u) return false;
        float crossing = min(next.x, min(next.y, next.z));
        if (crossing > 1.0f) return true;
        bool3 tied = abs(next - float3(crossing)) <= 1.0e-6f;
        if (!any(tied)) return false;
        for (uint subset = 1u; subset < 8u; ++subset) {
            bool3 useAxis = bool3((subset & 1u) != 0u, (subset & 2u) != 0u, (subset & 4u) != 0u);
            if (any(useAxis && !tied)) continue;
            int3 candidate = cell + select(int3(0), step, useAxis);
            if (!all(candidate == sourceCell)
                    && metallum_gi_direct_fine_state(geometry, cellSize, candidate, source) != 1u) return false;
        }
        if (crossing >= 1.0f) return true;
        cell += select(int3(0), step, tied);
        next += select(float3(0.0f), delta, tied);
    }
    return false;
}

// Create-time only initialization.  This is intentionally not part of the
// dirty path: steady state touches only the supplied 8^3 bricks.
kernel void metallum_gi_direct_clear_v1(
    texture3d<uint, access::write> geometry [[texture(0)]],
    texture3d<half, access::write> directFaceIrradiance [[texture(1)]],
    uint3 position [[thread_position_in_grid]]
) {
    if (position.x >= metallumGiDirectEdge || position.y >= metallumGiDirectEdge
            || position.z >= metallumGiDirectEdge * metallumGiDirectFaceCount) return;
    if (position.z < metallumGiDirectEdge) {
        geometry.write(uint4(metallumGiDirectUnknown, 0u, 0u, 0u), position);
    }
    directFaceIrradiance.write(half4(0.0h), position);
}

// Diagnostic-only compact R8 readback.  Texture-to-buffer blits require a
// 256-byte row stride; this avoids reserving 8 KiB for a 1 KiB geometry slice.
kernel void metallum_gi_direct_capture_geometry_slice_v1(
    constant uint &slice [[buffer(0)]],
    texture3d<uint, access::read> geometry [[texture(0)]],
    device uchar *outGeometry [[buffer(1)]],
    uint2 position [[thread_position_in_grid]]
) {
    if (position.x >= 32u || position.y >= 32u || slice >= 32u) return;
    outGeometry[position.y * 32u + position.x] = uchar(geometry.read(uint3(position, slice)).r);
}

inline uint metallum_gi_direct_topology_index(int3 absoluteCell) {
    const uint3 cell = uint3(absoluteCell & 31);
    return (cell.z * 32u + cell.y) * 32u + cell.x;
}

struct MetallumGiDirectTopologyResetV1 {
    int4 originCellAndChildWords;
    int4 deltaCellsAndPreserve;
};
static_assert(sizeof(MetallumGiDirectTopologyResetV1) == 32, "G3 topology reset ABI");

kernel void metallum_gi_direct_topology_reset_v1(
    device uint *topology [[buffer(0)]],
    constant MetallumGiDirectTopologyResetV1 &params [[buffer(1)]],
    uint cell [[thread_position_in_grid]]
) {
    const int childWords = params.originCellAndChildWords.w;
    if (cell >= 32768u || (childWords != 2 && childWords != 16)) return;

    const int3 localCell = int3(cell & 31u, (cell >> 5u) & 31u, cell >> 10u);
    // An overlapping cell keeps the same toroidal address on both grids.
    if (params.deltaCellsAndPreserve.w == 1
            && metallum_gi_direct_inside(localCell + params.deltaCellsAndPreserve.xyz)) return;

    const uint wordsPerCell = uint(childWords + 1);
    const uint base = metallum_gi_direct_topology_index(params.originCellAndChildWords.xyz + localCell) * wordsPerCell;
    for (uint word = 0u; word < wordsPerCell; ++word) topology[base + word] = 0u;
}

kernel void metallum_gi_direct_geometry_apply_v1(
    constant MetallumGiDirectHeaderV1 &header [[buffer(0)]],
    device const MetallumGiDirectBrickV1 *bricks [[buffer(1)]],
    device const MetallumGiDirectCellV1 *cells [[buffer(2)]],
    device uint *topology [[buffer(3)]],
    texture3d<uint, access::write> geometry [[texture(0)]],
    uint3 threadPosition [[thread_position_in_grid]]
) {
    uint brickIndex = threadPosition.z / metallumGiDirectBrickEdge;
    uint localZ = threadPosition.z % metallumGiDirectBrickEdge;
    if (brickIndex >= header.dirtyBrickCount || threadPosition.x >= metallumGiDirectBrickEdge
            || threadPosition.y >= metallumGiDirectBrickEdge || localZ >= metallumGiDirectBrickEdge) {
        return;
    }
    MetallumGiDirectBrickV1 brick = bricks[brickIndex];
    if (brick.cascade >= 3u || brick.stamp == 0ul) return;
    int3 destination = int3(brick.brickX, brick.brickY, brick.brickZ) * int(metallumGiDirectBrickEdge)
        + int3(threadPosition.x, threadPosition.y, localZ);
    if (!metallum_gi_direct_inside(destination)) return;
    uint cellIndex = brickIndex * metallumGiDirectCellsPerBrick
        + (localZ * metallumGiDirectBrickEdge + threadPosition.y) * metallumGiDirectBrickEdge + threadPosition.x;
    if (brick.cascade != 0u) {
        const uint words = brick.cascade == 1u ? 2u : 16u;
        const int cellSize = brick.cascade == 1u ? 4 : 8;
        const uint originIndex = brick.cascade * 3u;
        const int3 originCell = int3(header.origins[originIndex], header.origins[originIndex + 1u],
                                     header.origins[originIndex + 2u]) / cellSize;
        const uint base = metallum_gi_direct_topology_index(originCell + destination) * (words + 1u);
        for (uint word = 0u; word < words; ++word) topology[base + 1u + word] = cells[cellIndex].fineWords[word];
        topology[base] = uint(cells[cellIndex].geometryState);
    }
    geometry.write(uint4(uint(cells[cellIndex].geometryState), 0u, 0u, 0u), uint3(destination));
}

kernel void metallum_gi_direct_inject_v1(
    constant MetallumGiDirectHeaderV1 &header [[buffer(0)]],
    device const MetallumGiDirectBrickV1 *bricks [[buffer(1)]],
    device const MetallumGiDirectCellV1 *cells [[buffer(2)]],
    device const MetallumGiDirectSourceV1 *sources [[buffer(3)]],
    texture3d<uint, access::read> geometry [[texture(0)]],
    texture3d<half, access::write> directFaceIrradiance [[texture(1)]],
    uint3 threadPosition [[thread_position_in_grid]]
) {
    uint brickIndex = threadPosition.z / metallumGiDirectBrickEdge;
    uint localZ = threadPosition.z % metallumGiDirectBrickEdge;
    if (brickIndex >= header.dirtyBrickCount || threadPosition.x >= metallumGiDirectBrickEdge
            || threadPosition.y >= metallumGiDirectBrickEdge || localZ >= metallumGiDirectBrickEdge) {
        return;
    }
    MetallumGiDirectBrickV1 brick = bricks[brickIndex];
    if (brick.cascade >= 3u || brick.stamp == 0ul || brick.sourceCount > metallumGiDirectMaxSourcesPerBrick) {
        return;
    }
    int3 position = int3(brick.brickX, brick.brickY, brick.brickZ) * int(metallumGiDirectBrickEdge)
        + int3(threadPosition.x, threadPosition.y, localZ);
    if (!metallum_gi_direct_inside(position)) return;
    uint cellIndex = brickIndex * metallumGiDirectCellsPerBrick
        + (localZ * metallumGiDirectBrickEdge + threadPosition.y) * metallumGiDirectBrickEdge + threadPosition.x;
    MetallumGiDirectCellV1 cell = cells[cellIndex];
    for (uint face = 0u; face < metallumGiDirectFaceCount; ++face) {
        directFaceIrradiance.write(half4(0.0h), uint3(position.x, position.y,
            position.z + face * metallumGiDirectEdge));
    }
    if (cell.geometryState == metallumGiDirectUnknown || cell.geometryState == metallumGiDirectEmpty
            || cell.geometryState == metallumGiDirectFallback || cell.geometryState != metallumGiDirectContent) {
        return;
    }

    float3 faceEnergy[6];
    for (uint face = 0u; face < metallumGiDirectFaceCount; ++face) faceEnergy[face] = float3(0.0f);

    float3 emission = max(float3(cell.emissionRgbIntensity.rgb), float3(0.0f))
        * max(float(cell.emissionRgbIntensity.a), 0.0f);
    // A voxel emitter radiates through each accepted boundary face. Keeping those
    // outgoing lobes separate preserves the legacy diffuse form-factor integration.
    for (uint face = 0u; face < metallumGiDirectFaceCount; ++face) {
        if (cell.faceWeights[face] > 0u && (brick.cascade == 0u
                || (cell.emissionEscapeMask & (1u << face)) != 0u)) faceEnergy[face] += emission;
    }

    // Environment vectors point from the cell toward the source/boundary. Keep
    // each supported face in the incident hemisphere; G4 filters by outgoing side.
    float3 sunDirection = header.sunDirectionAndEnabled.xyz;
    if (header.sunDirectionAndEnabled.w > 0.0f
            && dot(sunDirection, sunDirection) > 1.0e-8f
            && metallum_gi_direct_visible_to_boundary(geometry, position, sunDirection)) {
        float3 unitSun = normalize(sunDirection);
        for (uint face = 0u; face < metallumGiDirectFaceCount; ++face) {
            if (cell.faceWeights[face] == 0u) continue;
            if (dot(float3(metallum_gi_direct_face_normal(face)), unitSun) > 0.0f) {
                faceEnergy[face] += max(header.sunRgbAndEnabled.rgb, float3(0.0f))
                    * header.sunRgbAndEnabled.w;
            }
        }
    }
    // Fixed +Y sky probe is deterministic and conservative; a later stage may add a
    // declared sky quadrature, but cannot turn an unknown geometry cell into sky.
    if (header.skyRgbAndEnabled.w > 0.0f && cell.faceWeights[3] > 0u
            && metallum_gi_direct_visible_to_boundary(geometry, position, float3(0.0f, 1.0f, 0.0f))) {
        faceEnergy[3] += max(header.skyRgbAndEnabled.rgb, float3(0.0f)) * header.skyRgbAndEnabled.w;
    }

    const int cellSize = brick.cascade == 0u ? 1 : (brick.cascade == 1u ? 4 : 8);
    // Source coordinates are relative to this cascade origin.  The producer
    // duplicates the bounded source list per brick/cascade, avoiding loss of
    // block precision at large absolute Minecraft world coordinates.
    float3 worldPosition = float3(position * cellSize) + 0.5f * float(cellSize);
    for (uint sourceIndex = 0u; sourceIndex < brick.sourceCount; ++sourceIndex) {
        MetallumGiDirectSourceV1 source = sources[brick.sourceOffset + sourceIndex];
        float radius = source.positionRadius.w;
        if (!(radius > 0.0f)) continue;
        float distance = length(source.positionRadius.xyz - worldPosition);
        float attenuation = max(0.0f, 1.0f - distance / radius);
        attenuation *= attenuation;
        if (attenuation <= 0.0f) continue;
        float3 sourcePoint = source.positionRadius.xyz / float(cellSize);
        uint visibleFaces = metallum_gi_direct_surface_visible_faces_to_source(
            geometry, cell, position, sourcePoint);
        if (cellSize > 1) {
            for (uint face = 0u; face < metallumGiDirectFaceCount; ++face) {
                if ((visibleFaces & (1u << face)) == 0u) continue;
                float3 normal = float3(metallum_gi_direct_face_normal(face));
                float3 start = worldPosition + normal * (0.5f * float(cellSize) + 1.0e-4f);
                if (!metallum_gi_direct_fine_visible(geometry, cellSize, start, source.positionRadius.xyz, source))
                    visibleFaces &= ~(1u << face);
            }
        }
        for (uint face = 0u; face < metallumGiDirectFaceCount; ++face) {
            if (cell.faceWeights[face] > 0u && (visibleFaces & (1u << face)) != 0u) {
                faceEnergy[face] += max(source.rgbIntensity.rgb, float3(0.0f))
                    * max(source.rgbIntensity.w, 0.0f) * attenuation;
            }
        }
    }
    for (uint face = 0u; face < metallumGiDirectFaceCount; ++face) {
        float3 energy = max(faceEnergy[face], float3(0.0f));
        directFaceIrradiance.write(half4(half3(energy), 0.0h), uint3(position.x, position.y,
            position.z + face * metallumGiDirectEdge));
    }
}
