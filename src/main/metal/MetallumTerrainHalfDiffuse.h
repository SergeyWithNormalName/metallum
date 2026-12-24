#ifndef METALLUM_TERRAIN_HALF_DIFFUSE_H
#define METALLUM_TERRAIN_HALF_DIFFUSE_H

#include "MetallumTerrainLocalShadows.h"

namespace metallum_terrain {

constant constexpr uint terrainHalfDiffuseTexture = 24;
constant constexpr uint halfDiffuseFrameMagic = 0x48444632u;
constant constexpr uint halfDiffuseDynamicLimit = 16u;

// HalfDiffuseDynamicLights appends this frame after the proxy records and 4096 masks.
struct TerrainHalfDiffuseFrame {
    uint magic;
    uint activeLightCount;
    uint dynamicCount;
    uint frameLo;
    uint frameHi;
    uint lightIndices[halfDiffuseDynamicLimit];
    uint reserved[43];
};

struct TerrainHalfDiffuseProxyPacket {
    TerrainVoxelProxies proxies;
    uint lightMasks[4096];
    TerrainHalfDiffuseFrame frame;
};

static_assert(sizeof(TerrainHalfDiffuseFrame) == 256, "HalfDiffuse frame packet size");
static_assert(__builtin_offsetof(TerrainHalfDiffuseFrame, activeLightCount) == 4, "HalfDiffuse active-light count offset");
static_assert(__builtin_offsetof(TerrainHalfDiffuseFrame, dynamicCount) == 8, "HalfDiffuse dynamic count offset");
static_assert(__builtin_offsetof(TerrainHalfDiffuseFrame, frameLo) == 12, "HalfDiffuse frame low word offset");
static_assert(__builtin_offsetof(TerrainHalfDiffuseFrame, frameHi) == 16, "HalfDiffuse frame high word offset");
static_assert(__builtin_offsetof(TerrainHalfDiffuseFrame, lightIndices) == 20, "HalfDiffuse light list offset");
static_assert(__builtin_offsetof(TerrainHalfDiffuseProxyPacket, lightMasks) == 1024, "HalfDiffuse proxy mask offset");
static_assert(__builtin_offsetof(TerrainHalfDiffuseProxyPacket, frame) == 17408, "HalfDiffuse frame offset");
static_assert(sizeof(TerrainHalfDiffuseProxyPacket) == 17664, "HalfDiffuse proxy slot size");

inline device const TerrainHalfDiffuseFrame& halfDiffuseFrame(device const TerrainVoxelProxies& proxies) {
    return reinterpret_cast<device const TerrainHalfDiffuseProxyPacket*>(&proxies)->frame;
}

inline uint halfDiffuseDynamicLightCount(
        device const TerrainHalfDiffuseFrame& frame, uint activeLightCount, uint2 frameId) {
    if (frame.magic != halfDiffuseFrameMagic || frame.activeLightCount != activeLightCount
            || frame.frameLo != frameId.x || frame.frameHi != frameId.y) {
        return halfDiffuseDynamicLimit + 1u;
    }
    return frame.dynamicCount;
}

inline bool halfDiffuseDynamicLightIndex(
        device const TerrainHalfDiffuseFrame& frame, uint candidate,
        device const ushort* clusterIndices, uint clusterOffset, uint clusterCount,
        thread uint& lightIndex) {
    lightIndex = frame.lightIndices[candidate];
    return halfDiffuseClusterContains(clusterIndices, clusterOffset, clusterCount, lightIndex);
}

inline bool halfDiffuseOrdinaryReceiver(bool taggedSurface, bool rainySurface, uint emission, float3 albedo) {
    return !taggedSurface && !rainySurface && emission == 0u && max(albedo.r, max(albedo.g, albedo.b)) <= 1.0f;
}

inline bool halfDiffuseAdmitted(
        bool localShadowContractValid, uint worldFlags, bool partialSurface, float thinSssWeight,
        uint lightCount, bool ordinaryReceiver, uint lightingFlags) {
    return localShadowContractValid && worldFlags == 0u && !partialSurface && thinSssWeight <= 0.0f
            && lightCount >= 8u && ordinaryReceiver && (lightingFlags & 4u) != 0u;
}

inline uint halfDiffusePlane(float3 worldRelative, float3 worldNormal, float viewDepth) {
    const float3 magnitude = abs(worldNormal);
    const int axis = magnitude.x >= max(magnitude.y, magnitude.z) ? 0 : (magnitude.y >= magnitude.z ? 1 : 2);
    if (abs(magnitude[axis] - 1.0f) > 0.001f || magnitude[(axis + 1) % 3] > 0.001f
            || magnitude[(axis + 2) % 3] > 0.001f || viewDepth < 0.1f || viewDepth >= 127.99f) {
        return 0u;
    }

    const float plane = round(worldRelative[axis]);
    if (abs(plane - worldRelative[axis]) > 0.0019f || plane < -64.0f || plane >= 64.0f) {
        return 0u;
    }
    const uint direction = 2u * uint(axis) + (worldNormal[axis] < 0.0f ? 1u : 0u);
    return 1u + uint(round(viewDepth * 128.0f)) + (direction << 14u) + (uint(plane + 64.0f) << 17u);
}

inline uint halfDiffuseCapturePhase(
        uint phase, float depthSquared, uint activeLightCount, uint2 frameId, device const TerrainHalfDiffuseFrame& frame) {
    if (phase == 0u || depthSquared > 600.0f || halfDiffuseDynamicLightCount(frame, activeLightCount, frameId) > halfDiffuseDynamicLimit) {
        return 0u;
    }
    return phase;
}

inline float2 halfDiffuseCaptureClusterPixel(float2 capturePixel, uint2 fullExtent) {
    return capturePixel * float2(fullExtent) / float2((fullExtent + 1u) / 2u);
}

inline float halfDiffuseFootprint(float3 viewPositionDx, float3 viewPositionDy) {
    return 3.1f * max(length(viewPositionDx), length(viewPositionDy));
}

inline TerrainHalfDiffuseCapture makeHalfDiffuseCapture(float3 albedo) {
    const float peak = max(0.0001f, max(albedo.r, max(albedo.g, albedo.b)));
    return {peak, max(0.0001f, peak - 0.125f), min(1.0f, peak + 0.125f), 0.0f};
}

inline float4 packHalfDiffuseCapture(float3 exact, uint phase, TerrainHalfDiffuseCapture capture) {
    if (phase == 0u) return float4(0.0f);
    const float3 irradiance = exact / capture.highAlbedo;
    // The existing texture stores two binary16 channels packed into exact numeric FP32 integers.
    const uint packedRg = as_type<uint>(half2(irradiance.rg));
    const uint storedR = (packedRg & 65535u) | (uint(round(capture.highAlbedo * 255.0f)) << 16u);
    const uint errorBound = uint(clamp(ceil(capture.weakError * 63750.0f), 0.0f, 255.0f));
    const uint storedG = (packedRg >> 16u) | (errorBound << 16u);
    return float4(float(storedR), float(storedG), irradiance.b, float(phase));
}

inline bool halfDiffuseValidSample(
        float4 value, uint phase, float albedoMax, float weakBudget,
        thread float3& irradiance, thread float& depthDelta) {
    const float tag = value.a;
    if (tag < 16.0f || !isfinite(tag) || tag > 16777215.0f) return false;
    const uint metadata = uint(tag) - 1u;
    const uint wanted = phase - 1u;
    if ((metadata >> 14u) != (wanted >> 14u)) return false;
    depthDelta = float(abs(int(metadata & 16383u) - int(wanted & 16383u))) * (1.0f / 128.0f);
    if (depthDelta > 0.20f || !all(isfinite(value.rgb)) || any(value.rg < 0.0f) || any(value.rg > 16777215.0f)) {
        return false;
    }

    const uint red = uint(value.r);
    const uint greenWithError = uint(value.g);
    const float nearbyAlbedo = float(red >> 16u) * (1.0f / 255.0f);
    const float peakDifference = abs(nearbyAlbedo - albedoMax);
    const bool certifiesPeak = (greenWithError >> 16u) < 255u && peakDifference <= 0.123f;
    if (!certifiesPeak && peakDifference > 0.018f) {
        const float lightPeak = max(albedoMax, nearbyAlbedo + 0.002f);
        const float darkPeak = max(0.0001f, min(albedoMax, nearbyAlbedo - 0.002f));
        if (weakBudget * lightPeak > 0.008f * darkPeak) return false;
    }

    const float2 rg = float2(as_type<half2>((red & 65535u) | (greenWithError << 16u)));
    irradiance = float3(rg, value.b);
    return all(isfinite(irradiance));
}

using TerrainHalfDiffuseField = texture2d<float, access::read>;

inline bool sampleHalfDiffuse(
        TerrainHalfDiffuseField field, float2 pixel, uint2 fullExtent, float footprint,
        uint phase, float3 albedo, float depthSquared, uint lightCount, thread float3& irradiance) {
    if (phase == 0u || footprint > 0.28f || depthSquared < 4.0f || depthSquared > 576.0f) return false;
    const uint2 halfExtent(field.get_width(), field.get_height());
    if (any(halfExtent != (fullExtent + 1u) / 2u) || any(halfExtent < 2u)) return false;

    const float2 position = pixel * float2(halfExtent) / float2(fullExtent) - 0.5f;
    const int2 start = int2(floor(position));
    const int2 stop = start + 1;
    if (any(start < 0) || any(stop >= int2(halfExtent))) return false;
    const float2 t = position - float2(start);
    const float4 weights((1.0f - t.x) * (1.0f - t.y), t.x * (1.0f - t.y), (1.0f - t.x) * t.y, t.x * t.y);
    const float albedoMax = max(albedo.r, max(albedo.g, albedo.b));
    const float distance = sqrt(depthSquared) + 0.28f;
    const float weakBudget = 0.12f * smoothstep(64.0f, 400.0f, distance * distance)
            * smoothstep(8.0f, 24.0f, float(lightCount));
    float3 lo(1e10f);
    float3 hi(-1e10f);
    float3 sum(0.0f);
    float support = 0.0f;
    float depthRange = 0.0f;
    uint samples = 0u;
    for (uint i = 0u; i < 4u; ++i) {
        const uint2 tap = uint2(start) + uint2(i & 1u, i >> 1u);
        float3 value;
        float delta;
        if (halfDiffuseValidSample(field.read(tap), phase, albedoMax, weakBudget, value, delta)) {
            lo = min(lo, value);
            hi = max(hi, value);
            sum += value * weights[i];
            support += weights[i];
            depthRange = max(depthRange, delta);
            ++samples;
        }
    }
    if (support < 0.55f || (samples == 1u && depthRange > 0.06f) || any((hi - lo) * albedo > 0.014f)) {
        return false;
    }
    irradiance = sum / support;
    return true;
}

struct TerrainHalfDiffuseConsumer {
    float3 direct;
    uint candidateCount;
    bool usesField;
};

inline TerrainHalfDiffuseConsumer resolveHalfDiffuseConsumer(
        TerrainHalfDiffuseField field, float2 pixel, float footprint, uint phase, float3 albedo,
        float depthSquared, uint clusterLightCount, uint activeLightCount,
        constant MetallumLightingParamsV1& lighting, device const TerrainHalfDiffuseFrame& frame) {
    float3 irradiance;
    if (sampleHalfDiffuse(field, pixel, lighting.extentAndClusterCap.xy, footprint,
            phase, albedo, depthSquared, clusterLightCount, irradiance)) {
        const uint remaining = halfDiffuseDynamicLightCount(frame, activeLightCount, lighting.frameIdAndGeneration.xy);
        if (remaining <= halfDiffuseDynamicLimit) return {albedo * irradiance, remaining, true};
    }
    return {float3(0.0f), clusterLightCount, false};
}

}  // namespace metallum_terrain

#endif
