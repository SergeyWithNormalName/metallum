#ifndef METALLUM_GLOSSY_SCENE_TRACE_H
#define METALLUM_GLOSSY_SCENE_TRACE_H

#include <metal_stdlib>

namespace metallum_terrain {
using namespace metal;

inline float glossySceneDistance(float depth, float4x4 projection) {
    float denominator = depth + projection[2][2];
    if (depth <= 0.00001f || abs(denominator) <= 0.0000001f) return -1.0f;
    return abs(projection[3][2] / denominator);
}

inline uint2 glossySourcePixel(float2 uv, int2 extent) {
    return uint2(clamp(int2(uv * float2(extent)), int2(0), extent - 1));
}

inline float glossyReadDepth(texture2d<float> depth, float2 uv, int2 extent) {
    return depth.read(glossySourcePixel(uv, extent)).r;
}

inline float glossyReadDepth(depth2d<float, access::read> depth, float2 uv, int2 extent) {
    return depth.read(glossySourcePixel(uv, extent));
}

// xy is the scene hit UV, z is the ray distance and w is the hit confidence.
template<typename DepthTexture, typename PyramidTexture>
inline float4 traceGlossyScene(
        float3 position, float2 pixel, float3 direction, int2 extent, float4x4 projection, bool useDepthPyramid,
        DepthTexture depth, PyramidTexture pyramid) {
    if (any(extent <= 1)) return float4(0.0f);
    const float4 projected = projection * float4(position, 1.0f);
    if (projected.w <= 0.05f) return float4(0.0f);
    const float2 correction = pixel / float2(extent) - (projected.xy / projected.w * 0.5f + 0.5f);
    if (any(abs(correction) > 0.10f)) return float4(0.0f);

    const int2 pyramidExtent = useDepthPyramid ? int2(pyramid.get_width(), pyramid.get_height()) : int2(0);
    const bool usePyramid = useDepthPyramid && all(pyramidExtent == (extent + 1) / 2);
    float previousGap = 0.0f;
    float previousDistance = 0.0f;
    bool haveFront = false;
    float distance = 0.16f;
    for (uint tap = 0u; tap < 7u; ++tap) {
        const float3 probe = position + direction * distance;
        const float4 clip = projection * float4(probe, 1.0f);
        if (clip.w <= 0.05f) break;
        const float2 uv = clip.xy / clip.w * 0.5f + 0.5f + correction;
        const float2 border = min(uv, 1.0f - uv);
        const float confidence = smoothstep(0.002f, 0.045f, min(border.x, border.y));
        if (confidence <= 0.0f) break;
        if (usePyramid) {
            const float nearest = pyramid.read(uint2(uv * float2(pyramidExtent))).r;
            if (nearest > 0.0f && clip.z / clip.w > nearest) {
                previousGap = glossySceneDistance(nearest, projection) + probe.z;
                previousDistance = distance;
                haveFront = previousGap > 0.0f;
                distance *= 1.85f;
                continue;
            }
        }

        const float scene = glossySceneDistance(glossyReadDepth(depth, uv, extent), projection);
        const float gap = scene + probe.z;
        if (scene > 0.0f && gap > 0.0f) {
            previousGap = gap;
            previousDistance = distance;
            haveFront = true;
        } else if (scene > 0.0f && haveFront) {
            const float t = mix(previousDistance, distance, previousGap / max(previousGap - gap, 0.0001f));
            const float3 hit = position + direction * t;
            const float4 hitClip = projection * float4(hit, 1.0f);
            const float2 hitUv = hitClip.xy / hitClip.w * 0.5f + 0.5f + correction;
            const float hitDepth = glossySceneDistance(glossyReadDepth(depth, hitUv, extent), projection);
            const float tolerance = 0.14f + t * 0.048f;
            const float match = 1.0f - smoothstep(tolerance, tolerance * 2.0f, abs(hitDepth + hit.z));
            if (hitDepth > 0.0f && match > 0.0f) {
                return float4(hitUv, t, confidence * match);
            }
            break;
        } else {
            haveFront = false;
        }
        distance *= 1.85f;
    }
    return float4(0.0f);
}

} // namespace metallum_terrain

#endif
