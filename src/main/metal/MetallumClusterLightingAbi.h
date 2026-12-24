#ifndef METALLUM_CLUSTER_LIGHTING_ABI_H
#define METALLUM_CLUSTER_LIGHTING_ABI_H

#include <metal_stdlib>

enum : uint {
    METALLUM_UPLOADED_BLOCK_SOURCE_V1 = 1u,
    METALLUM_PREPARED_BLOCK_SOURCE_V1 = 1u << 4u,
    METALLUM_EMITTER_SHAPE_V1 = 0xe8u, // LightTemplate.EmitterShape, bits 3 and 5–7
};

static_assert((METALLUM_EMITTER_SHAPE_V1 & METALLUM_PREPARED_BLOCK_SOURCE_V1) == 0u,
              "Block-source flag cannot change an emitter shape");

struct MetallumGpuLightV1 {
    metal::float4 positionRadius;
    metal::float4 linearColorIntensity;
    metal::uint4 metadata;
};

struct MetallumClusterHeaderV1 {
    uint offset;
    uint count;
};

struct MetallumLightingParamsV1 {
    metal::float4x4 viewRotation;
    metal::float4x4 projection;
    metal::uint4 gridAndLightCount;
    metal::uint4 extentAndClusterCap;
    metal::float4 depth;
    metal::uint4 frameIdAndGeneration;
    metal::uint4 capacitiesAndFlags;
    metal::uint4 reserved0;
    metal::uint4 reserved1;
    metal::uint4 reserved2; // xyz = raster eye in view space (float bits), w = 0
};

static_assert(sizeof(MetallumGpuLightV1) == 48, "GpuLight ABI must stay 48 bytes");
static_assert(sizeof(MetallumClusterHeaderV1) == 8, "Cluster header ABI must stay 8 bytes");
static_assert(sizeof(MetallumLightingParamsV1) == 256, "Lighting params ABI must stay 256 bytes");
static_assert(__builtin_offsetof(MetallumLightingParamsV1, viewRotation) == 0, "view offset ABI");
static_assert(__builtin_offsetof(MetallumLightingParamsV1, projection) == 64, "projection offset ABI");
static_assert(__builtin_offsetof(MetallumLightingParamsV1, gridAndLightCount) == 128, "grid offset ABI");
static_assert(__builtin_offsetof(MetallumLightingParamsV1, extentAndClusterCap) == 144, "extent offset ABI");
static_assert(__builtin_offsetof(MetallumLightingParamsV1, depth) == 160, "depth offset ABI");
static_assert(__builtin_offsetof(MetallumLightingParamsV1, frameIdAndGeneration) == 176, "frame offset ABI");
static_assert(__builtin_offsetof(MetallumLightingParamsV1, capacitiesAndFlags) == 192, "capacity offset ABI");
static_assert(__builtin_offsetof(MetallumLightingParamsV1, reserved0) == 208, "reserved0 offset ABI");
static_assert(__builtin_offsetof(MetallumLightingParamsV1, reserved1) == 224, "reserved1 offset ABI");
static_assert(__builtin_offsetof(MetallumLightingParamsV1, reserved2) == 240, "raster eye offset ABI");

#endif
