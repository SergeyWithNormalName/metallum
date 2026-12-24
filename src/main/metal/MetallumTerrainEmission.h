#ifndef METALLUM_TERRAIN_EMISSION_H
#define METALLUM_TERRAIN_EMISSION_H
#include <metal_stdlib>

namespace metallum_terrain {
using namespace metal;

// Linear, before fog and the display shoulder. A flame is self luminous:
// do not add the entire surrounding lava field to it or bleach its red/cyan edges.
inline float3 terrainFlameRadiance(float3 albedo, bool soul, float distance, float styleScale) {
    float heat = smoothstep(0.12f, 0.86f, dot(albedo, float3(0.2126f, 0.7152f, 0.0722f)));
    float peak = soul ? 2.65f : 3.85f;
    float extinction = 1.0f - smoothstep(16.0f, 112.0f, distance);
    float gain = mix(1.0f, peak, (0.12f + 0.88f * heat) * extinction);
    // Suppressing authored emission still leaves the intrinsic sprite visible.
    return albedo * max(1.0f, gain * styleScale);
}

// A small emissive mask can also receive several nearby point lights. Roll
// off only that excess, preserving hue and the mask's own emission floor.
inline float3 terrainMaskRadiance(float3 lit, uint code, float styleScale) {
    float peak = max(lit.r, max(lit.g, lit.b));
    float floorPeak = max(1.0f, float(code) * (4.0f / 15.0f) * styleScale);
    float excess = max(0.0f, peak - floorPeak);
    float room = 0.32f;
    return lit * (1.0f - (excess / max(peak, 1.0e-6f)) * (excess / (room + excess)));
}
}
#endif
