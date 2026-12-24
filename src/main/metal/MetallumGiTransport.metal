#include <metal_stdlib>
using namespace metal;

constant uint metallumGiTransportEdge = 32u;
constant uint metallumGiTransportFaceCount = 6u;
constant uint metallumGiTransportCellCount = 32u * 32u * 32u;
constant uint metallumGiTransportValidityUnknown = 0u;
constant uint metallumGiTransportValidityEmpty = 1u;
constant uint metallumGiTransportValidityContent = 2u;
constant uint metallumGiTransportValidityFallback = 3u;
constant float metallumGiTransportPi = 3.14159265358979323846f;
constant float metallumGiTransportConfidenceWeightNormalization = 29.17999846648958f;

// G4 uses a separate accepted-G2 ABI. G3's reserved cell bytes stay reserved.
struct MetallumGiTransportCellV1 {
    ushort4 material; // rho RGB UNorm16 + occupancy UNorm16
    uchar faceWeights[6]; // -X,+X,-Y,+Y,-Z,+Z
    uchar validity;
    uchar coverage;
};

static_assert(sizeof(MetallumGiTransportCellV1) == 16, "G4 cell ABI must remain 16 bytes");

struct MetallumGiTransportHeaderV1 {
    uint abiVersion;
    uint headerBytes;
    ulong worldGeneration;
    ulong clipmapGeneration;
    ulong paletteGeneration;
    ulong contentGeneration;
    ulong staticSourceEpoch;
    ulong environmentEpoch;
    int originX;
    int originY;
    int originZ;
    uint cellCount;
    uint iterationCount;
    uint maximumDistance;
    uint validSurfaceCount;
    uint unknownCellCount;
    float formWeightNormalization;
    float fp16AbsoluteTolerance;
    float fp16RelativeTolerance;
    uint flags;
    ulong sourceStamp;
    ulong reserved0;
    ulong reserved1;
};

static_assert(sizeof(MetallumGiTransportHeaderV1) == 128, "G4 header ABI must remain 128 bytes");

inline bool metallum_gi_transport_inside(int3 position) {
    return all(position >= int3(0)) && all(position < int3(int(metallumGiTransportEdge)));
}

inline uint metallum_gi_transport_index(uint3 position) {
    return (position.z * metallumGiTransportEdge + position.y) * metallumGiTransportEdge + position.x;
}

inline bool metallum_gi_transport_has_face_support(MetallumGiTransportCellV1 cell) {
    return cell.faceWeights[0] != 0 || cell.faceWeights[1] != 0
        || cell.faceWeights[2] != 0 || cell.faceWeights[3] != 0
        || cell.faceWeights[4] != 0 || cell.faceWeights[5] != 0;
}

inline bool metallum_gi_transport_surface_is_valid(MetallumGiTransportCellV1 cell) {
    return uint(cell.validity) == metallumGiTransportValidityContent
        && cell.material.w != 0 && cell.coverage != 0
        && metallum_gi_transport_has_face_support(cell);
}

// Quantize cosine-convolved L1 moments and retain their physical 2*DC radius.
// Negative reconstruction lobes are clamped only when evaluated at the real face.  The 1/512 margin is larger than the worst combined
// normal-half rounding error of three independently stored coefficients; for
// subnormals the declared absolute tolerance covers the remaining error.
inline half4 metallum_gi_transport_quantize_sh(
    float dc,
    float3 directional,
    float relativeTolerance
) {
    // 65504 is the largest finite IEEE binary16 value. Clamping can only remove
    // energy and prevents a rounded high-dynamic-range accumulation from
    // becoming Inf at the storage boundary.
    half storedDc = half(clamp(dc, 0.0f, 65504.0f));
    float radius = float(storedDc);
    float directionalLength = length(directional);
    float safeRadius = max(2.0f * radius * (1.0f - relativeTolerance), 0.0f);
    if (directionalLength > safeRadius && directionalLength > 0.0f) {
        directional *= safeRadius / directionalLength;
    }
    half3 storedDirectional = half3(clamp(directional, -65504.0f, 65504.0f));
    return half4(storedDc, storedDirectional.x, storedDirectional.y, storedDirectional.z);
}

enum MetallumGiTransportPathStatus : uint {
    MetallumGiTransportPathUnknown = 0u,
    MetallumGiTransportPathVisible = 1u,
    MetallumGiTransportPathOccluded = 2u,
};

// Conservative lattice supercover. For a diagonal step, every non-empty subset
// of the crossed axes is tested. CONTENT before the endpoint is an occluder;
// UNKNOWN/FALLBACK makes the path invalid rather than approximately visible.
inline MetallumGiTransportPathStatus metallum_gi_transport_path_status(
    texture3d<uint, access::read> geometry,
    int3 receiver,
    int3 direction,
    uint distance
) {
    const int activeX = direction.x == 0 ? 0 : 1;
    const int activeY = direction.y == 0 ? 0 : 1;
    const int activeZ = direction.z == 0 ? 0 : 1;
    for (uint step = 1u; step <= distance; ++step) {
        int3 base = receiver + direction * int(step - 1u);
        for (int includeZ = 0; includeZ <= activeZ; ++includeZ) {
            for (int includeY = 0; includeY <= activeY; ++includeY) {
                for (int includeX = 0; includeX <= activeX; ++includeX) {
                    if (includeX == 0 && includeY == 0 && includeZ == 0) continue;
                    bool endpoint = step == distance
                        && includeX == activeX && includeY == activeY && includeZ == activeZ;
                    if (endpoint) continue;
                    int3 position = base + int3(
                        includeX == 0 ? 0 : direction.x,
                        includeY == 0 ? 0 : direction.y,
                        includeZ == 0 ? 0 : direction.z
                    );
                    if (!metallum_gi_transport_inside(position)) {
                        return MetallumGiTransportPathUnknown;
                    }
                    uint state = geometry.read(uint3(position)).r;
                    if (state == metallumGiTransportValidityUnknown
                            || state == metallumGiTransportValidityFallback) {
                        return MetallumGiTransportPathUnknown;
                    }
                    if (state == metallumGiTransportValidityContent) {
                        return MetallumGiTransportPathOccluded;
                    }
                    if (state != metallumGiTransportValidityEmpty) {
                        return MetallumGiTransportPathUnknown;
                    }
                }
            }
        }
    }
    return MetallumGiTransportPathVisible;
}


constant int metallumGiTransportNearRadius = 4;
constant uint metallumGiTransportSourceCandidates = 400u;
static_assert(metallumGiTransportSourceCandidates == 256u + 144u, "bounded near/far gather");
constant uint metallumGiTransportSegmentCrossings = 32u;
constant float metallumGiTransportSurfaceEpsilon = 0.0009765625f;

inline int3 metallum_gi_transport_face_normal(uint face) {
    int3 normal = int3(0);
    normal[face / 2u] = (face & 1u) == 0u ? -1 : 1;
    return normal;
}

inline MetallumGiTransportPathStatus metallum_gi_transport_cell_status(
    texture3d<uint, access::read> geometry, int3 position
) {
    if (!metallum_gi_transport_inside(position)) return MetallumGiTransportPathUnknown;
    uint state = geometry.read(uint3(position)).r;
    if (state == metallumGiTransportValidityEmpty) return MetallumGiTransportPathVisible;
    if (state == metallumGiTransportValidityContent) return MetallumGiTransportPathOccluded;
    return MetallumGiTransportPathUnknown;
}

// Segment endpoints lie outside the admitted proxy faces in authoritative AIR.
// Tied crossings test every touched subset: a corner cannot tunnel through a wall.
inline MetallumGiTransportPathStatus metallum_gi_transport_surface_segment(
    texture3d<uint, access::read> geometry, float3 start, float3 end
) {
    float3 delta = end - start;
    if (!all(isfinite(delta)) || dot(delta, delta) <= 1.0e-12f)
        return MetallumGiTransportPathUnknown;
    int3 cell = int3(floor(start));
    int3 endpoint = int3(floor(end));
    int3 step = int3(sign(delta));
    float3 inverse = float3(delta.x == 0.0f ? 1.0e30f : abs(1.0f / delta.x),
        delta.y == 0.0f ? 1.0e30f : abs(1.0f / delta.y),
        delta.z == 0.0f ? 1.0e30f : abs(1.0f / delta.z));
    float3 nextPlane = float3(cell) + float3(step.x > 0 ? 1.0f : 0.0f,
        step.y > 0 ? 1.0f : 0.0f, step.z > 0 ? 1.0f : 0.0f);
    float3 crossing = abs(nextPlane - start) * inverse;
    for (uint event = 0u; event < metallumGiTransportSegmentCrossings; ++event) {
        MetallumGiTransportPathStatus state = metallum_gi_transport_cell_status(geometry, cell);
        if (state != MetallumGiTransportPathVisible) return state;
        if (all(cell == endpoint)) return MetallumGiTransportPathVisible;
        float next = min(crossing.x, min(crossing.y, crossing.z));
        if (!(next < 1.0f)) return MetallumGiTransportPathUnknown;
        bool3 tied = crossing <= float3(next + 1.0e-6f);
        for (int z = 0; z <= int(tied.z); ++z) {
            for (int y = 0; y <= int(tied.y); ++y) {
                for (int x = 0; x <= int(tied.x); ++x) {
                    if (x == 0 && y == 0 && z == 0) continue;
                    int3 touched = cell + step * int3(x, y, z);
                    state = metallum_gi_transport_cell_status(geometry, touched);
                    if (state != MetallumGiTransportPathVisible) return state;
                }
            }
        }
        cell += step * int3(tied);
        crossing += select(float3(0.0f), inverse, tied);
    }
    return MetallumGiTransportPathUnknown;
}

// Face bytes are max-normalized relative areas, not absolute patch coverage.
// They choose a supported full-cell proxy face; they never scale physical energy.
inline int metallum_gi_transport_select_face(
    MetallumGiTransportCellV1 cell, texture3d<uint, access::read> geometry,
    int3 position, float3 towardSource
) {
    int selected = -1;
    float best = 0.0f;
    for (uint face = 0u; face < 6u; ++face) {
        if (cell.faceWeights[face] == 0u) continue;
        int3 normal = metallum_gi_transport_face_normal(face);
        float score = float(cell.faceWeights[face]) * dot(float3(normal), towardSource);
        if (score > best && metallum_gi_transport_cell_status(geometry, position + normal)
                == MetallumGiTransportPathVisible) {
            selected = int(face);
            best = score;
        }
    }
    return selected;
}

inline float metallum_gi_transport_rectangle_primitive(float a, float b, float height) {
    return atan2(a * b, height * sqrt(height * height + a * a + b * b));
}

// Exact solid angle of an axis-aligned rectangle at the physical start point.
// Projected source area and inverse-square distance are already in this integral.
inline float metallum_gi_transport_rectangle_solid_angle(
    float3 start, float3 faceCenter, uint axis, float2 minimum, float2 maximum
) {
    uint axisA = (axis + 1u) % 3u;
    uint axisB = (axis + 2u) % 3u;
    float3 relative = faceCenter - start;
    float height = abs(relative[axis]);
    if (!(height > 0.0f)) return 0.0f;
    float a0 = relative[axisA] + minimum.x;
    float a1 = relative[axisA] + maximum.x;
    float b0 = relative[axisB] + minimum.y;
    float b1 = relative[axisB] + maximum.y;
    return max(0.0f, metallum_gi_transport_rectangle_primitive(a1, b1, height)
        - metallum_gi_transport_rectangle_primitive(a0, b1, height)
        - metallum_gi_transport_rectangle_primitive(a1, b0, height)
        + metallum_gi_transport_rectangle_primitive(a0, b0, height));
}

struct MetallumGiTransportMoments {
    float3 dc;
    float3 x;
    float3 y;
    float3 z;
};

inline void metallum_gi_transport_gather_patch(
    device const MetallumGiTransportCellV1 *cells,
    texture3d<half, access::read> sourceFaceEnergy,
    texture3d<uint, access::read> geometry,
    MetallumGiTransportCellV1 receiverCell,
    int3 receiver, int3 source, thread MetallumGiTransportMoments &moments
) {
    if (!metallum_gi_transport_inside(source)
            || geometry.read(uint3(source)).r != metallumGiTransportValidityContent) return;
    MetallumGiTransportCellV1 sourceCell = cells[metallum_gi_transport_index(uint3(source))];
    if (!metallum_gi_transport_surface_is_valid(sourceCell)) return;
    int receiverFace = metallum_gi_transport_select_face(receiverCell, geometry,
        receiver, float3(source - receiver));
    if (receiverFace < 0) return;
    float3 receiverNormal = float3(metallum_gi_transport_face_normal(uint(receiverFace)));
    float3 start = float3(receiver) + 0.5f
        + receiverNormal * (0.5f + metallumGiTransportSurfaceEpsilon);
    float3 rho = clamp(float3(sourceCell.material.xyz) * (1.0f / 65535.0f), 0.0f, 1.0f);
    for (uint face = 0u; face < metallumGiTransportFaceCount; ++face) {
        if (sourceCell.faceWeights[face] == 0u) continue;
        int3 integerNormal = metallum_gi_transport_face_normal(face);
        float3 normal = float3(integerNormal);
        float3 center = float3(source) + 0.5f + normal * 0.5f;
        if (!(dot(normal, start - center) > 0.0f)
                || metallum_gi_transport_cell_status(geometry, source + integerNormal)
                != MetallumGiTransportPathVisible) continue;
        // The G3 atlas stores one incident RGB per oriented face. Read only the
        // current supported/open face; no aggregate alpha or union-mask energy.
        uint3 facePosition = uint3(source.x, source.y,
            source.z + int(face * metallumGiTransportEdge));
        float3 incident = float3(sourceFaceEnergy.read(facePosition).rgb);
        if (!all(isfinite(incident))) continue;
        float3 outgoing = rho * (1.0f / metallumGiTransportPi)
            * max(incident, float3(0.0f));
        if (!all(isfinite(outgoing)) || !any(outgoing > float3(0.0f))) continue;
        uint axis = face / 2u;
        uint axisA = (axis + 1u) % 3u;
        uint axisB = (axis + 2u) % 3u;
        for (uint b = 0u; b < 2u; ++b) {
            for (uint a = 0u; a < 2u; ++a) {
                float2 minimum = float2(float(a), float(b)) * 0.5f - 0.5f;
                float2 maximum = minimum + 0.5f;
                float3 target = center;
                target[axisA] += minimum.x + 0.25f;
                target[axisB] += minimum.y + 0.25f;
                float3 end = target + normal * metallumGiTransportSurfaceEpsilon;
                if (metallum_gi_transport_surface_segment(geometry, start, end)
                        != MetallumGiTransportPathVisible) continue;
                float angle = metallum_gi_transport_rectangle_solid_angle(
                    start, center, axis, minimum, maximum);
                float3 omega = normalize(target - start);
                float3 weighted = outgoing * angle;
                moments.dc += weighted * 0.25f;
                moments.x += weighted * (0.5f * omega.x);
                moments.y += weighted * (0.5f * omega.y);
                moments.z += weighted * (0.5f * omega.z);
            }
        }
    }
}

inline MetallumGiTransportMoments metallum_gi_transport_surface_moments(
    device const MetallumGiTransportCellV1 *cells,
    texture3d<half, access::read> sourceFaceEnergy,
    texture3d<uint, access::read> geometry,
    MetallumGiTransportCellV1 receiverCell, int3 receiver
) {
    MetallumGiTransportMoments moments = {float3(0.0f), float3(0.0f),
        float3(0.0f), float3(0.0f)};
    // Complete near ball, followed by non-overlapping retained far lattice.
    for (int z = -metallumGiTransportNearRadius; z <= metallumGiTransportNearRadius; ++z) {
        for (int y = -metallumGiTransportNearRadius; y <= metallumGiTransportNearRadius; ++y) {
            for (int x = -metallumGiTransportNearRadius; x <= metallumGiTransportNearRadius; ++x) {
                int squared = x * x + y * y + z * z;
                if (squared == 0 || squared > 16) continue;
                metallum_gi_transport_gather_patch(cells, sourceFaceEnergy, geometry,
                    receiverCell, receiver, receiver + int3(x, y, z), moments);
            }
        }
    }
    for (int z = -1; z <= 1; ++z) {
        for (int y = -1; y <= 1; ++y) {
            for (int x = -1; x <= 1; ++x) {
                int squared = x * x + y * y + z * z;
                if (squared == 0) continue;
                for (int k = 1; k <= 8; ++k) {
                    if (squared * k * k <= 16) continue;
                    metallum_gi_transport_gather_patch(cells, sourceFaceEnergy, geometry,
                        receiverCell, receiver, receiver + int3(x, y, z) * k, moments);
                }
            }
        }
    }
    return moments;
}

// G6 receiver ownership: six independent values; an SH fit cannot preserve
// visibility ownership on opposite opaque faces. Two RGB9E5 words fit the
// existing eight-byte texel, so the fixed memory budget is unchanged.
inline uint metallum_gi_live_pack_rgb(float3 rgb) {
    rgb = clamp(rgb, 0.0f, 65408.0f);
    float peak = max(rgb.x, max(rgb.y, rgb.z));
    if (!(peak > 0.0f) || !all(isfinite(rgb))) return 0u;
    uint exponent = uint(clamp(floor(log2(peak)) + 16.0f, 0.0f, 31.0f));
    float scale = exp2(float(exponent) - 24.0f);
    if (floor(peak / scale + 0.5f) >= 512.0f && exponent < 31u) {
        ++exponent;
        scale *= 2.0f;
    }
    uint3 mantissa = uint3(min(floor(rgb / scale + 0.5f), float3(511.0f)));
    return mantissa.x | (mantissa.y << 9u) | (mantissa.z << 18u) | (exponent << 27u);
}

inline float4 metallum_gi_live_pack_pair(float3 negative, float3 positive) {
    uint a = metallum_gi_live_pack_rgb(negative);
    uint b = metallum_gi_live_pack_rgb(positive);
    // UNorm16 storage preserves each integer half-word. Never reinterpret the
    // bits as half floats: NaN canonicalization would corrupt packed words.
    return float4(float(a & 65535u), float(a >> 16u),
        float(b & 65535u), float(b >> 16u)) * (1.0f / 65535.0f);
}

// Warm broadband lights use approximate RGB colors. Retain a luminance-preserving
// broadband component when reflecting them from a colored material so a torch does
// not turn a green or blue reflector brown. Strongly colored emitters such as redstone
// and lava retain their spectrum, and neutral reflectors retain the full light tint.
inline float3 metallum_gi_live_reflector_irradiance(float3 incident, float materialChroma) {
    float3 energy = max(incident, float3(0.0f));
    float redScale = 1.0f / max(energy.r, 1.0e-6f);
    float warmth = smoothstep(0.0f, 0.25f, (energy.r - max(energy.g, energy.b)) * redScale);
    float broadband = smoothstep(0.01f, 0.035f, energy.b * redScale);
    float share = 0.85f * warmth * broadband * smoothstep(0.15f, 0.55f, materialChroma);
    float luminance = dot(energy, float3(0.2126f, 0.7152f, 0.0722f));
    return mix(energy, float3(luminance), share);
}

inline void metallum_gi_live_gather_faces(
    device const MetallumGiTransportCellV1 *cells,
    texture3d<half, access::read> sourceFaceEnergy,
    texture3d<uint, access::read> geometry,
    MetallumGiTransportCellV1 receiverCell, int3 receiver, int3 source,
    thread float3 *faceEnergy
) {
    if (!metallum_gi_transport_inside(source)
            || geometry.read(uint3(source)).r != metallumGiTransportValidityContent) return;
    MetallumGiTransportCellV1 sourceCell = cells[metallum_gi_transport_index(uint3(source))];
    if (!metallum_gi_transport_surface_is_valid(sourceCell)) return;
    float3 rho = clamp(float3(sourceCell.material.xyz) * (1.0f / 65535.0f), 0.0f, 1.0f);
    float peakReflectance = max(rho.r, max(rho.g, rho.b));
    float materialChroma = (peakReflectance - min(rho.r, min(rho.g, rho.b)))
        / max(peakReflectance, 1.0e-6f);
    for (uint receiverFace = 0u; receiverFace < 6u; ++receiverFace) {
        if (receiverCell.faceWeights[receiverFace] == 0u) continue;
        int3 receiverIntegerNormal = metallum_gi_transport_face_normal(receiverFace);
        float3 receiverNormal = float3(receiverIntegerNormal);
        if (!(dot(receiverNormal, float3(source - receiver)) > 0.0f)
                || metallum_gi_transport_cell_status(geometry, receiver + receiverIntegerNormal)
                    != MetallumGiTransportPathVisible) continue;
        float3 start = float3(receiver) + 0.5f
            + receiverNormal * (0.5f + metallumGiTransportSurfaceEpsilon);
        for (uint face = 0u; face < 6u; ++face) {
            if (sourceCell.faceWeights[face] == 0u) continue;
            int3 integerNormal = metallum_gi_transport_face_normal(face);
            float3 normal = float3(integerNormal);
            float3 center = float3(source) + 0.5f + normal * 0.5f;
            if (!(dot(normal, start - center) > 0.0f)
                    || metallum_gi_transport_cell_status(geometry, source + integerNormal)
                        != MetallumGiTransportPathVisible) continue;
            float3 incident = float3(sourceFaceEnergy.read(uint3(source.x, source.y,
                source.z + int(face * metallumGiTransportEdge))).rgb);
            if (!all(isfinite(incident))) continue;
            float3 outgoing = rho * (1.0f / metallumGiTransportPi)
                * metallum_gi_live_reflector_irradiance(incident, materialChroma);
            if (!any(outgoing > float3(0.0f))) continue;
            uint axis = face / 2u;
            uint axisA = (axis + 1u) % 3u;
            uint axisB = (axis + 2u) % 3u;
            for (uint b = 0u; b < 2u; ++b) for (uint a = 0u; a < 2u; ++a) {
                float2 minimum = float2(float(a), float(b)) * 0.5f - 0.5f;
                float2 maximum = minimum + 0.5f;
                float3 target = center;
                target[axisA] += minimum.x + 0.25f;
                target[axisB] += minimum.y + 0.25f;
                float3 end = target + normal * metallumGiTransportSurfaceEpsilon;
                if (metallum_gi_transport_surface_segment(geometry, start, end)
                        != MetallumGiTransportPathVisible) continue;
                float angle = metallum_gi_transport_rectangle_solid_angle(
                    start, center, axis, minimum, maximum);
                float3 omega = normalize(target - start);
                // Preserve the accepted cosine-convolved L1 value at this face,
                // without allowing its visibility proof to light another face.
                faceEnergy[receiverFace] += outgoing * angle
                    * max(0.0f, 0.25f + 0.5f * dot(omega, receiverNormal));
            }
        }
    }
}

inline void metallum_gi_live_surface_faces(
    device const MetallumGiTransportCellV1 *cells,
    texture3d<half, access::read> sourceFaceEnergy,
    texture3d<uint, access::read> geometry,
    MetallumGiTransportCellV1 receiverCell, int3 receiver, thread float3 *faceEnergy
) {
    for (uint face = 0u; face < 6u; ++face) faceEnergy[face] = float3(0.0f);
    for (int z = -4; z <= 4; ++z) for (int y = -4; y <= 4; ++y) for (int x = -4; x <= 4; ++x) {
        int squared = x*x + y*y + z*z;
        if (squared == 0 || squared > 16) continue;
        metallum_gi_live_gather_faces(cells, sourceFaceEnergy, geometry,
            receiverCell, receiver, receiver + int3(x,y,z), faceEnergy);
    }
    for (int z = -1; z <= 1; ++z) for (int y = -1; y <= 1; ++y) for (int x = -1; x <= 1; ++x) {
        int squared = x*x + y*y + z*z;
        if (squared == 0) continue;
        for (int k = 1; k <= 8; ++k) {
            if (squared*k*k <= 16) continue;
            metallum_gi_live_gather_faces(cells, sourceFaceEnergy, geometry,
                receiverCell, receiver, receiver + int3(x,y,z)*k, faceEnergy);
        }
    }
}

// Reliability remains the accepted known-path proof, separately from angular energy.
inline float metallum_gi_transport_known_weight(
    texture3d<uint, access::read> geometry, int3 receiver
) {
    float knownWeight = 0.0f;
    for (int directionZ = -1; directionZ <= 1; ++directionZ) {
        for (int directionY = -1; directionY <= 1; ++directionY) {
            for (int directionX = -1; directionX <= 1; ++directionX) {
                int3 direction = int3(directionX, directionY, directionZ);
                if (all(direction == int3(0))) continue;
                float confidenceDirectionWeight = rsqrt(float(directionX * directionX
                    + directionY * directionY + directionZ * directionZ));
                for (uint distance = 1u; distance <= 8u; ++distance) {
                    int3 source = receiver + direction * int(distance);
                    if (!metallum_gi_transport_inside(source)) continue;
                    uint state = geometry.read(uint3(source)).r;
                    if (state == metallumGiTransportValidityUnknown
                            || state == metallumGiTransportValidityFallback) continue;
                    if (metallum_gi_transport_path_status(geometry, receiver, direction, distance)
                            == MetallumGiTransportPathUnknown) continue;
                    float confidenceWeight = confidenceDirectionWeight / (float(distance * distance)
                        * metallumGiTransportConfidenceWeightNormalization);
                    knownWeight += confidenceWeight;
                }
            }
        }
    }
    return clamp(knownWeight, 0.0f, 1.0f);
}

kernel void metallum_gi_transport_clear_v1(
    texture3d<half, access::write> shRed [[texture(0)]],
    texture3d<half, access::write> shGreen [[texture(1)]],
    texture3d<half, access::write> shBlue [[texture(2)]],
    texture3d<half, access::write> confidence [[texture(3)]],
    uint3 position [[thread_position_in_grid]]
) {
    if (any(position >= uint3(metallumGiTransportEdge))) return;
    shRed.write(half4(0.0h), position);
    shGreen.write(half4(0.0h), position);
    shBlue.write(half4(0.0h), position);
    confidence.write(half4(0.0h), position);
}

// G6 keeps the accepted G4 numerical kernel, but publishes all three clipmap
// cascades through one texture per SH channel.  Z is the atlas axis: each
// cascade owns one exact 32-slice slab.  The clear is admission/reset work and
// never runs in the steady-state update loop.
kernel void metallum_gi_live_clear_v1(
    texture3d<float, access::write> shRed [[texture(0)]],
    texture3d<float, access::write> shGreen [[texture(1)]],
    texture3d<float, access::write> shBlue [[texture(2)]],
    texture3d<float, access::write> confidence [[texture(3)]],
    uint3 position [[thread_position_in_grid]]
) {
    if (position.x >= metallumGiTransportEdge
            || position.y >= metallumGiTransportEdge
            || position.z >= metallumGiTransportEdge * 3u) return;
    shRed.write(float4(0.0f), position);
    shGreen.write(float4(0.0f), position);
    shBlue.write(float4(0.0f), position);
    confidence.write(float4(0.0f), position);
}

kernel void metallum_gi_transport_jacobi_sh_v1(
    constant MetallumGiTransportHeaderV1 &header [[buffer(0)]],
    device const MetallumGiTransportCellV1 *cells [[buffer(1)]],
    texture3d<half, access::read> directFaceEnergy [[texture(0)]],
    texture3d<uint, access::read> geometry [[texture(1)]],
    texture3d<half, access::write> shRed [[texture(2)]],
    texture3d<half, access::write> shGreen [[texture(3)]],
    texture3d<half, access::write> shBlue [[texture(4)]],
    texture3d<half, access::write> confidence [[texture(5)]],
    uint3 position [[thread_position_in_grid]]
) {
    if (any(position >= uint3(metallumGiTransportEdge))
            || header.cellCount != metallumGiTransportCellCount
            || header.iterationCount != 1u || header.maximumDistance != 8u
            || !(header.formWeightNormalization > 0.0f)) {
        return;
    }

    uint receiverIndex = metallum_gi_transport_index(position);
    MetallumGiTransportCellV1 receiverCell = cells[receiverIndex];
    if (!metallum_gi_transport_surface_is_valid(receiverCell)
            || geometry.read(position).r != metallumGiTransportValidityContent) {
        shRed.write(half4(0.0h), position);
        shGreen.write(half4(0.0h), position);
        shBlue.write(half4(0.0h), position);
        confidence.write(half4(0.0h), position);
        return;
    }

    MetallumGiTransportMoments moments = metallum_gi_transport_surface_moments(
        cells, directFaceEnergy, geometry, receiverCell, int3(position));
    float3 coefficient0 = moments.dc;
    float3 coefficientX = moments.x;
    float3 coefficientY = moments.y;
    float3 coefficientZ = moments.z;
    float knownWeight = metallum_gi_transport_known_weight(geometry, int3(position));

    bool finite = all(isfinite(coefficient0)) && all(isfinite(coefficientX))
        && all(isfinite(coefficientY)) && all(isfinite(coefficientZ));
    if (!finite) {
        coefficient0 = coefficientX = coefficientY = coefficientZ = float3(0.0f);
        knownWeight = 0.0f;
    }
    coefficient0 = max(coefficient0, float3(0.0f));
    shRed.write(metallum_gi_transport_quantize_sh(
        coefficient0.r, float3(coefficientX.r, coefficientY.r, coefficientZ.r),
        header.fp16RelativeTolerance), position);
    shGreen.write(metallum_gi_transport_quantize_sh(
        coefficient0.g, float3(coefficientX.g, coefficientY.g, coefficientZ.g),
        header.fp16RelativeTolerance), position);
    shBlue.write(metallum_gi_transport_quantize_sh(
        coefficient0.b, float3(coefficientX.b, coefficientY.b, coefficientZ.b),
        header.fp16RelativeTolerance), position);
    confidence.write(half4(half(clamp(knownWeight, 0.0f, 1.0f)), 0.0h, 0.0h, 0.0h), position);
}

constant uint metallumGiLiveBrickEdge = 8u;

struct MetallumGiLiveRemapParamsV1 {
    uint cascadeIndex;
    int deltaX;
    int deltaY;
    int deltaZ;
    ulong previousReceiverMask;
    ulong requiredMask;
};

static_assert(sizeof(MetallumGiLiveRemapParamsV1) == 32,
    "G6 internal remap params must remain 32 bytes");

inline uint metallum_gi_live_nth_brick(ulong mask, uint ordinal) {
    for (uint brick = 0u; brick < 64u; ++brick) {
        if ((mask & (1ul << brick)) == 0ul) continue;
        if (ordinal == 0u) return brick;
        --ordinal;
    }
    return 64u;
}

inline uint3 metallum_gi_live_brick_position(
    ulong mask, uint3 dispatchedPosition
) {
    uint brick = metallum_gi_live_nth_brick(
        mask, dispatchedPosition.z / metallumGiLiveBrickEdge);
    uint brickX = brick & 3u;
    uint brickY = (brick >> 2u) & 3u;
    uint brickZ = brick >> 4u;
    return uint3(brickX * metallumGiLiveBrickEdge + dispatchedPosition.x,
        brickY * metallumGiLiveBrickEdge + dispatchedPosition.y,
        brickZ * metallumGiLiveBrickEdge
            + dispatchedPosition.z % metallumGiLiveBrickEdge);
}

// First-submit invalidation: every incompatible receiver cell becomes physical
// zero before the same command buffer can reach a render draw.
kernel void metallum_gi_live_clear_bricks_v1(
    constant MetallumGiTransportHeaderV1 &header [[buffer(0)]],
    constant uint &cascadeIndex [[buffer(1)]],
    texture3d<float, access::write> shRed [[texture(0)]],
    texture3d<float, access::write> shGreen [[texture(1)]],
    texture3d<float, access::write> shBlue [[texture(2)]],
    texture3d<float, access::write> confidence [[texture(3)]],
    uint3 dispatchedPosition [[thread_position_in_grid]]
) {
    if (cascadeIndex >= 3u || header.reserved1 == 0ul
            || dispatchedPosition.x >= metallumGiLiveBrickEdge
            || dispatchedPosition.y >= metallumGiLiveBrickEdge) return;
    uint3 position = metallum_gi_live_brick_position(
        header.reserved1, dispatchedPosition);
    if (any(position >= uint3(metallumGiTransportEdge))) return;
    uint3 atlasPosition = uint3(position.x, position.y,
        position.z + cascadeIndex * metallumGiTransportEdge);
    shRed.write(float4(0.0f), atlasPosition);
    shGreen.write(float4(0.0f), atlasPosition);
    shBlue.write(float4(0.0f), atlasPosition);
    confidence.write(float4(0.0f), atlasPosition);
}

// Scrolls always read the old atlas and write a distinct one-cascade scratch.
// This removes the intra-dispatch overlap race for one-cell clipmap motion.
kernel void metallum_gi_live_remap_v1(
    constant MetallumGiLiveRemapParamsV1 &params [[buffer(0)]],
    texture3d<float, access::read> oldRed [[texture(0)]],
    texture3d<float, access::read> oldGreen [[texture(1)]],
    texture3d<float, access::read> oldBlue [[texture(2)]],
    texture3d<float, access::read> oldConfidence [[texture(3)]],
    texture3d<float, access::write> scratchRed [[texture(4)]],
    texture3d<float, access::write> scratchGreen [[texture(5)]],
    texture3d<float, access::write> scratchBlue [[texture(6)]],
    texture3d<float, access::write> scratchConfidence [[texture(7)]],
    uint3 destination [[thread_position_in_grid]]
) {
    if (params.cascadeIndex >= 3u
            || any(destination >= uint3(metallumGiTransportEdge))) return;
    int3 source = int3(destination)
        + int3(params.deltaX, params.deltaY, params.deltaZ);
    bool sourceInside = metallum_gi_transport_inside(source);
    uint sourceBrick = sourceInside
        ? ((uint(source.z) >> 3u) << 4u) | ((uint(source.y) >> 3u) << 2u)
            | (uint(source.x) >> 3u)
        : 64u;
    // Visual history remains sampleable while exact/SLA publication is rebuilt separately.
    // Copy every last-proven receiver texel in the spatial overlap, including dirty successors.
    bool retain = sourceInside
        && (params.previousReceiverMask & (1ul << sourceBrick)) != 0ul;
    if (!retain) {
        scratchRed.write(float4(0.0f), destination);
        scratchGreen.write(float4(0.0f), destination);
        scratchBlue.write(float4(0.0f), destination);
        scratchConfidence.write(float4(0.0f), destination);
        return;
    }
    uint3 atlasSource = uint3(uint(source.x), uint(source.y),
        uint(source.z) + params.cascadeIndex * metallumGiTransportEdge);
    scratchRed.write(oldRed.read(atlasSource), destination);
    scratchGreen.write(oldGreen.read(atlasSource), destination);
    scratchBlue.write(oldBlue.read(atlasSource), destination);
    scratchConfidence.write(oldConfidence.read(atlasSource), destination);
}

kernel void metallum_gi_live_publish_remap_v1(
    constant MetallumGiLiveRemapParamsV1 &params [[buffer(0)]],
    texture3d<float, access::read> scratchRed [[texture(0)]],
    texture3d<float, access::read> scratchGreen [[texture(1)]],
    texture3d<float, access::read> scratchBlue [[texture(2)]],
    texture3d<float, access::read> scratchConfidence [[texture(3)]],
    texture3d<float, access::write> shRed [[texture(4)]],
    texture3d<float, access::write> shGreen [[texture(5)]],
    texture3d<float, access::write> shBlue [[texture(6)]],
    texture3d<float, access::write> confidence [[texture(7)]],
    uint3 position [[thread_position_in_grid]]
) {
    if (params.cascadeIndex >= 3u
            || any(position >= uint3(metallumGiTransportEdge))) return;
    uint3 atlasPosition = uint3(position.x, position.y,
        position.z + params.cascadeIndex * metallumGiTransportEdge);
    shRed.write(scratchRed.read(position), atlasPosition);
    shGreen.write(scratchGreen.read(position), atlasPosition);
    shBlue.write(scratchBlue.read(position), atlasPosition);
    confidence.write(scratchConfidence.read(position), atlasPosition);
}

// Live G6 shares the surface-patch one-bounce/L1-SH operator and dispatches
// only scheduler-owned receiver bricks. Endpoint outgoing radiance is computed
// inline from E_direct, eliminating a whole-cascade shared bounce pass.
kernel void metallum_gi_live_jacobi_sh_v1(
    constant MetallumGiTransportHeaderV1 &header [[buffer(0)]],
    device const MetallumGiTransportCellV1 *cells [[buffer(1)]],
    constant uint &cascadeIndex [[buffer(2)]],
    texture3d<half, access::read> directFaceEnergy [[texture(0)]],
    texture3d<uint, access::read> geometry [[texture(1)]],
    texture3d<float, access::write> shRed [[texture(2)]],
    texture3d<float, access::write> shGreen [[texture(3)]],
    texture3d<float, access::write> shBlue [[texture(4)]],
    texture3d<float, access::write> confidence [[texture(5)]],
    uint3 dispatchedPosition [[thread_position_in_grid]]
) {
    if (cascadeIndex >= 3u || header.reserved0 == 0ul
            || dispatchedPosition.x >= metallumGiLiveBrickEdge
            || dispatchedPosition.y >= metallumGiLiveBrickEdge
            || header.cellCount != metallumGiTransportCellCount
            || header.iterationCount != 1u || header.maximumDistance != 8u
            || !(header.formWeightNormalization > 0.0f)) {
        return;
    }
    uint3 position = metallum_gi_live_brick_position(
        header.reserved0, dispatchedPosition);
    if (any(position >= uint3(metallumGiTransportEdge))) return;

    uint receiverIndex = metallum_gi_transport_index(position);
    MetallumGiTransportCellV1 receiverCell = cells[receiverIndex];
    uint3 atlasPosition = uint3(position.x, position.y,
        position.z + cascadeIndex * metallumGiTransportEdge);
    if (!metallum_gi_transport_surface_is_valid(receiverCell)
            || geometry.read(position).r != metallumGiTransportValidityContent) {
        shRed.write(float4(0.0f), atlasPosition);
        shGreen.write(float4(0.0f), atlasPosition);
        shBlue.write(float4(0.0f), atlasPosition);
        confidence.write(float4(0.0f), atlasPosition);
        return;
    }

    float3 faceEnergy[6];
    metallum_gi_live_surface_faces(cells, directFaceEnergy, geometry,
        receiverCell, int3(position), faceEnergy);
    uint supportMask = 0u;
    for (uint face = 0u; face < 6u; ++face) {
        if (!all(isfinite(faceEnergy[face]))) faceEnergy[face] = float3(0.0f);
        if (receiverCell.faceWeights[face] != 0u
                && metallum_gi_transport_cell_status(geometry,
                    int3(position) + metallum_gi_transport_face_normal(face))
                        == MetallumGiTransportPathVisible) supportMask |= 1u << face;
    }
    shRed.write(metallum_gi_live_pack_pair(faceEnergy[0], faceEnergy[1]), atlasPosition);
    shGreen.write(metallum_gi_live_pack_pair(faceEnergy[2], faceEnergy[3]), atlasPosition);
    shBlue.write(metallum_gi_live_pack_pair(faceEnergy[4], faceEnergy[5]), atlasPosition);
    float knownWeight = metallum_gi_transport_known_weight(geometry, int3(position));
    // G is the exact six-bit face support mask, decoded before interpolation.
    confidence.write(float4(clamp(knownWeight, 0.0f, 1.0f),
        float(supportMask) * (1.0f / 255.0f), 0.0f, 0.0f), atlasPosition);
}
