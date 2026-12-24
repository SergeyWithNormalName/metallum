#include <metal_stdlib>
using namespace metal;

// raw[i] = original cluster; receiver index is implicitly i.
// UINT_MAX marks invalid entries. Cluster IDs must be < clusterCount.
// Host clears all atomic counters before every run. Output buffers must hold
// rawCount + 31 * clusterCount uints, with arithmetic checked on the host.
struct QueueParams { uint rawCount; uint clusterCount; uint capacity; uint reserved; };
constant uint EMPTY = 0xffffffffu;
inline bool valid_record(uint cluster, constant QueueParams &p) {
    return cluster < p.clusterCount;
}

struct MissReceiver { float4 positionAndBlockLight, normalAndSss, albedoAndPixel; };

// Reproduce the captured visibility predicate and pack the original float4
// operands without a CPU-generated compact index or input list.
kernel void miss_pack_and_count(texture2d<float, access::read> position [[texture(0)]],
                                texture2d<float, access::read> normal [[texture(1)]],
                                texture2d<float, access::read> albedo [[texture(2)]],
                                texture2d<float, access::read> reference [[texture(3)]],
                                depth2d<float, access::read> depth [[texture(4)]],
                                device MissReceiver *receivers [[buffer(0)]],
                                device uint *raw [[buffer(1)]],
                                device atomic_uint *counts [[buffer(2)]],
                                constant QueueParams &p [[buffer(3)]],
                                uint i [[thread_position_in_grid]]) {
    if (i >= p.rawCount) return;
    uint width = position.get_width();
    uint2 xy(i % width, i / width);
    float4 pos = position.read(xy);
    if (!(pos.w >= 1.0f && pos.w <= float(p.clusterCount))
        || as_type<uint>(reference.read(xy).x) != as_type<uint>(depth.read(xy))) {
        raw[i] = EMPTY;
        return;
    }
    uint cluster = uint(pos.w) - 1u;
    float4 n = normal.read(xy);
    float4 a = albedo.read(xy);
    receivers[i] = {float4(pos.xyz, n.w), float4(n.xyz, a.w), float4(a.xyz, as_type<float>(i))};
    raw[i] = cluster;
    atomic_fetch_add_explicit(&counts[cluster], 1u, memory_order_relaxed);
}

// One thread computes the padded cluster offsets. Counts are read after a
// command encoder boundary; producer/consumer visibility is host-managed.
// totals[0] is padded count, totals[1] is logical count. offsets has C+1 entries.
kernel void miss_prefix_clusters(device const atomic_uint *counts [[buffer(0)]],
                                 device uint *offsets [[buffer(1)]],
                                 device uint *totals [[buffer(2)]],
                                 constant QueueParams &p [[buffer(3)]],
                                 uint i [[thread_position_in_grid]]) {
    if (i != 0) return;
    uint padded = 0, logical = 0;
    for (uint c = 0; c < p.clusterCount; ++c) {
        offsets[c] = padded;
        uint n = atomic_load_explicit(&counts[c], memory_order_relaxed);
        logical += n;
        padded += (n + 31u) & ~31u;
    }
    offsets[p.clusterCount] = padded;
    totals[0] = padded;
    totals[1] = logical;
}

kernel void miss_indirect_args(device const uint *totals [[buffer(0)]],
                               device uint *groups [[buffer(1)]],
                               uint i [[thread_position_in_grid]]) {
    if (i != 0) return;
    groups[0] = max(1u, totals[0] / 32u);
    groups[1] = 1u;
    groups[2] = 1u;
}

// Initialize padding, including unused slots. Encode before scatter.
kernel void miss_clear_grouped(device uint *output [[buffer(0)]],
                               device const uint *totals [[buffer(1)]],
                               constant QueueParams &p [[buffer(2)]],
                               uint i [[thread_position_in_grid]]) {
    if (i < totals[0] && i < p.capacity) output[i] = EMPTY;
}

// cursors is a zeroed C-element atomic array separate from counts.
kernel void miss_scatter_clusters(device const uint *raw [[buffer(0)]],
                                  device const uint *offsets [[buffer(1)]],
                                  device atomic_uint *cursors [[buffer(2)]],
                                  device uint *output [[buffer(3)]],
                                  constant QueueParams &p [[buffer(4)]],
                                  uint i [[thread_position_in_grid]]) {
    if (i >= p.rawCount) return;
    uint r = raw[i];
    if (!valid_record(r, p)) return;
    uint local = atomic_fetch_add_explicit(&cursors[r], 1u, memory_order_relaxed);
    uint pos = offsets[r] + local;
    if (pos < p.capacity) output[pos] = i;
}
vertex float4 sparse_solid_live_compose_vs(uint id [[vertex_id]]) {
    return float4(id == 1u ? 3.0f : -1.0f, id == 2u ? 3.0f : -1.0f, 0.0f, 1.0f);
}

fragment float4 sparse_solid_live_compose_fs(
        float4 position [[position]],
        device const uint *raw [[buffer(0)]],
        device const float4 *diffuse [[buffer(1)]],
        texture2d<float, access::read> reference [[texture(0)]]) {
    const uint2 xy = uint2(position.xy);
    const uint index = xy.y * reference.get_width() + xy.x;
    if (raw[index] == 0xffffffffu) {
        discard_fragment();
    }
    // Raster already stored the fogged base. Add the fog-attenuated deferred light.
    // This is algebraically equivalent, but rounds once more in the scene format.
    return float4(diffuse[index].rgb * reference.read(xy).y, 0.0f);
}
