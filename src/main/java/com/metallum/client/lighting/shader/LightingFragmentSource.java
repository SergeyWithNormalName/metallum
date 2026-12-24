package com.metallum.client.lighting.shader;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/** Shared lighting ABI and assembly order for full and ambient fragment variants. */
final class LightingFragmentSource {
    private LightingFragmentSource() {}

    private static String loadWaterWaveShader() {
        String resource = "/natives/macos/shaders/MetallumWaterWaveCommon.h";
        try (var stream = AdvancedDirectLightingShaderPatcher.class.getResourceAsStream(resource)) {
            if (stream == null) {
                throw new IllegalStateException("Missing shader resource " + resource);
            }
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new UncheckedIOException("Failed to read " + resource, exception);
        }
    }

    // Specializations match exact spans across module boundaries. Keep the order and whitespace stable.
    static String build() {
        StringBuilder source = new StringBuilder(96_000);
        source.append("""

            // METALLUM_ADVANCED_DIRECT_LIGHTING_V1
            struct MetallumGpuLightV1 {
                vec4 positionRadius;
                vec4 linearColorIntensity;
                uvec4 metadata;
            };

            struct MetallumClusterHeaderV1 {
                uint offset;
                uint count;
            };

            layout(std430, binding = 26) readonly buffer MetallumEnvironmentShadowV1 {
                mat4 shadowFromView0;
                mat4 shadowFromView1;
                mat4 shadowFromView2;
                vec4 directionAndFlags;
                vec4 directionalRadiance;
                vec4 skyIrradiance;
                vec4 ambientRadiance;
                vec4 cascadeSplits;
                vec4 texelAndBias;
                vec4 cascadeBlend;
                uvec4 contract;
                vec4 worldUpAndMedium;
                vec4 cascadeNormalBias;
                vec4 materialWeatherAndTime;
                uvec4 materialContract;
                vec4 cloudOffsetAndGridSize;
                vec4 cloudParams;
                vec4 cloudColorAndReflectionStrength;
                uvec4 cloudContract;
                vec4 skyReflectionColorAndHorizonStrength;
                vec4 horizonReflectionColorAndCloudFogEnd;
                vec4 waterStillSpriteUv;
                vec4 waterFlowSpriteUv;
                vec4 styleWaterOptics0;
                vec4 styleWaterOptics1;
                vec4 styleWaterOptics2;
                vec4 styleWaterAbsorption;
                vec4 styleLightingAndSss;
                vec4 styleBlocklightAndGi;
                vec4 styleSurfaceAndWave;
                vec4 styleWaterTimingExt;
            } metallumEnvironment;

            vec3 metallumStyleBlocklightScaleV1() {
                if (metallumEnvironment.materialContract.x != 2u) {
                    return vec3(1.0);
                }
                return max(metallumEnvironment.styleBlocklightAndGi.rgb, vec3(0.0))
                        * clamp(metallumEnvironment.styleBlocklightAndGi.w, 0.0, 3.0);
            }

            float metallumStyleEmissiveScaleV1() {
                return metallumEnvironment.materialContract.x == 2u
                        ? clamp(metallumEnvironment.styleSurfaceAndWave.y, 0.0, 4.0)
                        : 1.0;
            }

            bool metallumReflectionSelectedV1() { return (metallumEnvironment.contract.w & 4u) != 0u; }
            bool metallumCameraUnderwaterV1() {
                return metallumEnvironment.materialContract.x == 2u
                        && metallumEnvironment.materialContract.z == 1u;
            }

            bool metallumSurfaceReflectionsSelectedV1() {
                return (metallumEnvironment.contract.w & 4096u) != 0u;
            }

            bool metallumIceReflectionsSelectedV1() {
                return metallumSurfaceReflectionsSelectedV1() && !metallumCameraUnderwaterV1();
            }

            layout(binding = 13) uniform sampler2DShadow metallumSunShadow0;
            layout(binding = 14) uniform sampler2DShadow metallumSunShadow1;
            layout(binding = 15) uniform sampler2DShadow metallumSunShadow2;
            layout(binding = 12) uniform sampler2D metallumCloudShadow;
            layout(binding = 11) uniform sampler2D metallumPlanarReflection;
            layout(binding = 9) uniform sampler2D metallumReflectionDepth;

            layout(std430, binding = 27) readonly buffer MetallumLightingParamsV1 {
                mat4 viewRotation;
                mat4 projection;
                uvec4 gridAndLightCount;
                uvec4 extentAndClusterCap;
                vec4 depth;
                uvec4 frameIdAndGeneration;
                uvec4 capacitiesAndFlags;
                uvec4 reserved0;
                uvec4 reserved1;
                uvec4 reserved2;
            } metallumLighting;

            layout(std430, binding = 28) readonly buffer MetallumGpuLightsV1 {
                MetallumGpuLightV1 lights[];
            } metallumLightBuffer;

            #ifdef METALLUM_VOXEL_TERRAIN_RECEIVER_V1
            layout(std430, binding = 7) readonly buffer MetallumLightWorldV1 {
                vec4 positions[];
            } metallumLightWorldBuffer;
            #endif

            layout(std430, binding = 29) readonly buffer MetallumClusterHeadersV1 {
                MetallumClusterHeaderV1 headers[];
            } metallumClusterHeaderBuffer;

            layout(std430, binding = 30) readonly buffer MetallumClusterIndicesV1 {
                uint16_t indices[];
            } metallumClusterIndexBuffer;

            struct MetallumVoxelProxyV1 {
                vec4 minWorldRelative;
                vec4 maxWorldRelative;
            };

            struct MetallumVoxelLevelV1 {
                ivec4 originAndSpan;
                uvec4 levelLayout;
            };

            layout(std430, binding = 14) readonly buffer MetallumVoxelVisibilityCacheV1 {
                uvec2 hits[];
            } metallumVoxelVisibilityCache;

            layout(std430, binding = 15) readonly buffer MetallumVoxelProxiesV1 {
                MetallumVoxelProxyV1 proxies[32];
                uint lightMasks[];
            } metallumVoxelProxyBuffer;

            layout(std430, binding = 16) readonly buffer MetallumVoxelShadowParamsV1 {
                mat4 worldFromView;
                ivec4 cameraBlockAndFlags;
                vec4 cameraFractionAndMinTrans;
                uvec4 caps;
                uvec4 proxyAndFrame;
                ivec4 levelOriginAndSpan0;
                uvec4 levelLayout0;
                ivec4 levelOriginAndSpan1;
                uvec4 levelLayout1;
                ivec4 levelOriginAndSpan2;
                uvec4 levelLayout2;
                uvec4 contract;
                uvec4 worldAndFlags;
            } metallumVoxelShadow;

            layout(std430, binding = 17) readonly buffer MetallumVoxelOccupancy0V1 {
                uint words[];
            } metallumVoxelOccupancy0;
            layout(std430, binding = 18) readonly buffer MetallumVoxelOccupancy1V1 {
                uint words[];
            } metallumVoxelOccupancy1;
            layout(std430, binding = 19) readonly buffer MetallumVoxelOccupancy2V1 {
                uint words[];
            } metallumVoxelOccupancy2;

            // L5 stores optical/material data as raw bytes. Reading uint words here and
            // extracting little-endian lanes keeps GLSL 430 accesses naturally aligned.
            layout(std430, binding = 20) readonly buffer MetallumVoxelOptical0V1 {
                uint words[];
            } metallumVoxelOptical0;
            layout(std430, binding = 21) readonly buffer MetallumVoxelOptical1V1 {
                uint words[];
            } metallumVoxelOptical1;
            layout(std430, binding = 22) readonly buffer MetallumVoxelOptical2V1 {
                uint words[];
            } metallumVoxelOptical2;

            layout(std430, binding = 23) readonly buffer MetallumVoxelMetadata0V1 {
                uvec4 tags[];
            } metallumVoxelMetadata0;
            layout(std430, binding = 24) readonly buffer MetallumVoxelMetadata1V1 {
                uvec4 tags[];
            } metallumVoxelMetadata1;
            layout(std430, binding = 25) readonly buffer MetallumVoxelMetadata2V1 {
                uvec4 tags[];
            } metallumVoxelMetadata2;

            layout(std430, binding = 13) readonly buffer MetallumVoxelShadowRefsV1 {
                uvec4 refs[];
            } metallumVoxelShadowRefBuffer;

            vec3 metallumSafeNormalV1(vec3 surfaceNormal) {
                float normalScale = max(
                        abs(surfaceNormal.x),
                        max(abs(surfaceNormal.y), abs(surfaceNormal.z)));
                if (!(normalScale > 0.0) || isinf(normalScale)) {
                    return vec3(0.0);
                }
                vec3 scaledNormal = surfaceNormal / normalScale;
                float lengthSquared = dot(scaledNormal, scaledNormal);
                if (!(lengthSquared > 0.0) || isnan(lengthSquared) || isinf(lengthSquared)) {
                    return vec3(0.0);
                }
                return scaledNormal * inversesqrt(lengthSquared);
            }

            """).append(loadWaterWaveShader());
        SurfaceMaterialGlsl.appendTo(source);
        CelestialReflectionGlsl.appendTo(source);
        EnvironmentLightingGlsl.appendTo(source);
        SurfaceReflectionGlsl.appendTo(source);
        VoxelTraversalGlsl.appendTo(source);
        VoxelShadowCacheGlsl.appendTo(source);
        ClusterLightingGlsl.appendTo(source);
        EmitterHighlightGlsl.appendTo(source);
        return source.toString();
    }
}
