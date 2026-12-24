package com.metallum.client.lighting.shader;

import static com.metallum.client.lighting.shader.ShaderSourceEdits.countOccurrences;
import static com.metallum.client.lighting.shader.ShaderSourceEdits.replaceExactlyOnce;

import com.metallum.client.benchmark.DiagnosticAblationMode;
import com.metallum.client.hdr.MetallumMaterialShaderPatcher;
import com.metallum.client.lighting.TerrainEnvironmentSpecialization;
import com.metallum.client.lighting.reflection.geometry.GeometryWaterRefractionShader;
import com.metallum.client.lighting.water.WaterSkyReflectionShader;
import com.metallum.client.lighting.water.WaterSsrMarchShader;
import com.metallum.client.lighting.water.WaterSurfaceTextureShader;
import com.metallum.client.lighting.reflection.VertexReflectionExperiment;
import com.metallum.client.lighting.reflection.WaterReflectionQualityConfig;
import com.metallum.client.lighting.shader.VoxelShadowBindingAbi;
import com.metallum.client.renderer.AdvancedLightingLayout;
import com.metallum.client.renderer.AdaptiveLocalLighting;
import com.metallum.client.renderer.LightingModel;
import com.metallum.client.renderer.SunShadowLayout;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Minecraft 26.2 / Sodium 0.9.1 source adapter for the first clustered direct-light model.
 *
 * <p>The adapter accepts an already-patched METALLUM material source. The lighting model is
 * an independent variant axis: {@link LightingModel#VANILLA} is byte-for-byte inert, while
 * {@link LightingModel#ADVANCED} adds only the L3 resources and direct-light evaluation.</p>
 */
public final class AdvancedDirectLightingShaderPatcher {
    private static final String L6_STOCHASTIC_TWO_TAP_PROPERTY =
            "metallum.experimental.l6StochasticTwoTap";
    private static final String L6_STOCHASTIC_TAP_COUNT_PROPERTY =
            "metallum.experimental.l6StochasticTapCount";
    private static final String ADAPTIVE_LOCAL_SHADOWS_DEFINE = "#define METALLUM_ADAPTIVE_LOCAL_SHADOWS\n";
    private static final String ADAPTIVE_LOCAL_SHADOW_RECEIVER = """
                float weakLightCutoff = 0.0;
                float receiverAlbedoMax = 0.0;
                if ((metallumLighting.reserved0.z & 4u) != 0u
                        && localShadowContractValid && !partialReceiverSurface
                        && thinSssWeight <= 0.0 && countLimit > 8u
                        && metallumVoxelShadow.worldAndFlags.w == 0u) {
                    float receiverDistanceSquared = dot(viewPosition, viewPosition);
                    float farWeight = smoothstep(64.0, 400.0, receiverDistanceSquared);
                    float densityWeight = smoothstep(8.0, 24.0, float(countLimit));
                    // Divide a linear-RGB error budget among all candidates. This upper bound
                    // holds even if every candidate has a visible contribution.
                    weakLightCutoff = 0.12 * farWeight * densityWeight / float(countLimit);
                    vec3 absoluteAlbedo = abs(albedo);
                    receiverAlbedoMax = max(absoluteAlbedo.r, max(absoluteAlbedo.g, absoluteAlbedo.b));
                }

            """;
    private static final String ADAPTIVE_LOCAL_SHADOW_CANDIDATE = """
                    if (weakLightCutoff > 0.0 && distanceSquared > 9.0
                            && (metallumLightBuffer.lights[lightIndex].metadata.w & 2u) != 0u) {
                        float peakRadiance = max(radiance.r, max(radiance.g, radiance.b));
                        float unshadowedBound =
                                receiverAlbedoMax * peakRadiance * (attenuation * nDotL * 0.31830988618);
                        if (unshadowedBound < weakLightCutoff) {
                            float lightFarWeight = smoothstep(9.0, 49.0, distanceSquared);
                            float cutoff = weakLightCutoff * lightFarWeight;
                            if (unshadowedBound <= 0.5 * cutoff) {
                                // A zero contribution needs neither the proxy test nor a cache read.
                                continue;
                            }
                            if (unshadowedBound < cutoff) {
                                // Preserve the real shadow through the entire fade. A fully
                                // blocked surface cannot acquire light by entering this path.
                                radiance *= smoothstep(0.5 * cutoff, cutoff, unshadowedBound);
                            }
                        }
                    }
            """;
    private static final String DENSE_STATIC_BLOCK_LIGHT = "metallumDenseStaticBlockLight";
    private static final String DENSE_STATIC_DENSITY_HELPERS = """
            float metallumDenseReceiverConfidenceV1(uint cluster, uint countCap, uint clusterCapacity) {
                return cluster < clusterCapacity
                        ? smoothstep(8.0, 24.0, float(min(metallumClusterHeaderBuffer.headers[cluster].count, countCap)))
                        : 0.0;
            }

            float metallumSampleDenseReceiverConfidenceV1(float viewDepth) {
                uvec3 grid = max(metallumLighting.gridAndLightCount.xyz, uvec3(1u));
                float tileSize = float(max(metallumLighting.capacitiesAndFlags.w, 1u));
                vec2 pixel = gl_FragCoord.xy;
            #if defined(METALLUM_VOXEL_TERRAIN_RECEIVER_V1) && defined(METALLUM_HALF_DIFFUSE_CAPTURE_V1)
                pixel = gl_FragCoord.xy * vec2(metallumLighting.extentAndClusterCap.xy)
                        / vec2((metallumLighting.extentAndClusterCap.xy + uvec2(1u)) / 2u);
            #endif
                float nearDepth = max(metallumLighting.depth.x, 0.0001);
                float slice = log2(max(viewDepth, nearDepth)) * metallumLighting.depth.z + metallumLighting.depth.w;
                // Match the exact tile and depth coordinates, but blend confidence between their centers.
                vec3 center = clamp(vec3(pixel / tileSize, slice) - vec3(0.5), vec3(0.0), vec3(grid - 1u));
                uvec3 lower = uvec3(center);
                uvec3 upper = min(lower + 1u, grid - 1u);
                vec3 blend = fract(center);
                uint countCap = min(metallumLighting.extentAndClusterCap.z, 256u);
                uint clusterCapacity = metallumLighting.capacitiesAndFlags.x;
                uvec2 y = uvec2(lower.y, upper.y) * grid.x;
                uvec2 z = uvec2(lower.z, upper.z) * (grid.x * grid.y);
                vec2 nearRows = vec2(
                        mix(metallumDenseReceiverConfidenceV1(lower.x + y.x + z.x, countCap, clusterCapacity),
                            metallumDenseReceiverConfidenceV1(upper.x + y.x + z.x, countCap, clusterCapacity), blend.x),
                        mix(metallumDenseReceiverConfidenceV1(lower.x + y.y + z.x, countCap, clusterCapacity),
                            metallumDenseReceiverConfidenceV1(upper.x + y.y + z.x, countCap, clusterCapacity), blend.x));
                vec2 farRows = vec2(
                        mix(metallumDenseReceiverConfidenceV1(lower.x + y.x + z.y, countCap, clusterCapacity),
                            metallumDenseReceiverConfidenceV1(upper.x + y.x + z.y, countCap, clusterCapacity), blend.x),
                        mix(metallumDenseReceiverConfidenceV1(lower.x + y.y + z.y, countCap, clusterCapacity),
                            metallumDenseReceiverConfidenceV1(upper.x + y.y + z.y, countCap, clusterCapacity), blend.x));
                return mix(mix(nearRows.x, nearRows.y, blend.y), mix(farRows.x, farRows.y, blend.y), blend.z);
            }

            """;
    private static final String DENSE_STATIC_RECEIVER_WEIGHT = """
                float denseStaticReceiverWeight = 0.0;
                float denseStaticVisibility = 0.0;
                if ((metallumLighting.reserved0.z & 4u) != 0u
                        && localShadowContractValid && !partialReceiverSurface
                        && thinSssWeight <= 0.0 && countLimit > 0u
                        && metallumVoxelShadow.worldAndFlags.w == 0u
                        && metallumEnvironment.contract.x == 1u
                        && metallumEnvironment.contract.z == metallumLighting.frameIdAndGeneration.z
                        && all(equal(metallumEnvironment.materialContract.xyz, uvec3(2u, 0u, 0u)))
                        && !isnan(metallumDenseStaticBlockLight)
                        && !isinf(metallumDenseStaticBlockLight)) {
                    float distanceWeight = smoothstep(16.0, 64.0, dot(viewPosition, viewPosition));
                    if (distanceWeight > 0.0) {
                        denseStaticReceiverWeight = distanceWeight
                                * metallumSampleDenseReceiverConfidenceV1(-viewPosition.z);
                        denseStaticVisibility = smoothstep(0.0, 0.75, metallumDenseStaticBlockLight);
                    }
                }
            """;
    private static final String DENSE_STATIC_SHADOW_QUERY = """
                                float denseStaticWeight = 0.0;
                                if (denseStaticReceiverWeight > 0.0 && shadowPageUsable
                                        && (metallumLightBuffer.lights[lightIndex].metadata.w & 2u) != 0u) {
                                    denseStaticWeight = denseStaticReceiverWeight
                                            * smoothstep(9.0, 49.0, distanceSquared);
                                }
                                if (denseStaticWeight >= 1.0) {
                                    visibility = vec3(denseStaticVisibility);
                                } else {
                                    visibility = metallumVoxelVisibilityV1(
                                            receiverCameraRelative,
                                            receiverWorldRelative,
                                            receiverWorldNormal,
                                            lightCameraRelative,
                                            radius,
                                            shadowRef);
                                    if (denseStaticWeight > 0.0) {
                                        visibility = mix(visibility, vec3(denseStaticVisibility), denseStaticWeight);
                                    }
                                }
            """;
    private static final class DenseStaticReceiverSwitch {
        // The two stages share one startup decision. The adaptive batch flag applies live settings.
        static final boolean REQUESTED = AdaptiveLocalLighting.distantStaticReceiverRequested();
    }

    private static boolean l6StochasticTwoTapLogged;
    public record Result(String source, boolean success, String failureReason) {
        private static Result success(final String source) {
            return new Result(source, true, "");
        }

        private static Result failure(final String source, final String reason) {
            return new Result(source, false, reason);
        }
    }

    public record ShaderKey(
            String namespace,
            String path,
            MetallumMaterialShaderPatcher.Stage stage
    ) {
        public ShaderKey {
            Objects.requireNonNull(namespace, "namespace");
            Objects.requireNonNull(path, "path");
            Objects.requireNonNull(stage, "stage");
        }
    }

    public record Preflight(boolean ready, String failureReason) {
        private static Preflight admitted() {
            return new Preflight(true, "");
        }

        private static Preflight rejected(final String reason) {
            return new Preflight(false, reason);
        }
    }

    public static final String SODIUM_TERRAIN_PATH = "blocks/block_layer_opaque";
    public static final String VANILLA_ENTITY_PATH = "core/entity";
    public static final String VANILLA_END_PORTAL_PATH = "core/rendertype_end_portal";
    public static final String SHADOW_SAMPLER_0 = "metallumSunShadow0";
    public static final String SHADOW_SAMPLER_1 = "metallumSunShadow1";
    public static final String SHADOW_SAMPLER_2 = "metallumSunShadow2";
    public static final String CLOUD_SAMPLER = "metallumCloudShadow";
    public static final String PLANAR_REFLECTION_SAMPLER = "metallumPlanarReflection";
    public static final String REFLECTION_DEPTH_SAMPLER = "metallumReflectionDepth";
    public static final int REFLECTION_DEPTH_SLOT = 9;
    private static final Set<String> EXTERNAL_SHADOW_SAMPLERS = Set.of(
            SHADOW_SAMPLER_0,
            SHADOW_SAMPLER_1,
            SHADOW_SAMPLER_2,
            CLOUD_SAMPLER,
            PLANAR_REFLECTION_SAMPLER,
            REFLECTION_DEPTH_SAMPLER
    );

    private static final String MARKER = "METALLUM_ADVANCED_DIRECT_LIGHTING_V1";
    private static final Pattern VERSION_PATTERN = Pattern.compile("(?m)^\\s*#version\\s+\\d+[^\\r\\n]*");
    private static final Pattern LAYOUT_PATTERN = Pattern.compile("layout\\s*\\(([^)]*)\\)");
    private static final Pattern BINDING_TOKEN_PATTERN = Pattern.compile("\\bbinding\\b");
    private static final Pattern BINDING_PATTERN = Pattern.compile(
            "\\bbinding\\s*=\\s*(0|[1-9]\\d*)\\s*(?=,|$)"
    );
    private static final int MALFORMED_SLOT = Integer.MIN_VALUE;
    private static final List<ShaderKey> REQUIRED_TARGETS = List.of(
            new ShaderKey("sodium", SODIUM_TERRAIN_PATH,
                    MetallumMaterialShaderPatcher.Stage.VERTEX),
            new ShaderKey("sodium", SODIUM_TERRAIN_PATH,
                    MetallumMaterialShaderPatcher.Stage.FRAGMENT),
            new ShaderKey("minecraft", VANILLA_ENTITY_PATH,
                    MetallumMaterialShaderPatcher.Stage.VERTEX),
            new ShaderKey("minecraft", VANILLA_ENTITY_PATH,
                    MetallumMaterialShaderPatcher.Stage.FRAGMENT),
            new ShaderKey("minecraft", VANILLA_END_PORTAL_PATH,
                    MetallumMaterialShaderPatcher.Stage.VERTEX),
            new ShaderKey("minecraft", VANILLA_END_PORTAL_PATH,
                    MetallumMaterialShaderPatcher.Stage.FRAGMENT)
    );

    private static final String FRAGMENT_ABI_AND_HELPERS = LightingFragmentSource.build();
    private static final String FRAGMENT_ABI_AND_HELPERS_AMBIENT_ONLY =
            AmbientLightingShader.specialize(FRAGMENT_ABI_AND_HELPERS);

    private static final String SODIUM_VERTEX_DECLARATION =
            "out vec2 v_TexCoord;\nout vec3 metallumLightingPosition;\nflat out uint metallumPlantCarrier;\n"
                    + "out float metallumSkyVisibility;\n// " + MARKER;
    private static final String SODIUM_VERTEX_DECLARATION_REFL =
            "out vec2 v_TexCoord;\nout vec3 metallumLightingPosition;\nflat out uint metallumPlantCarrier;\n"
                    + "out float metallumSkyVisibility;\n"
                    + "layout(binding = " + VertexReflectionExperiment.RADIANCE_BINDING_SLOT + ") uniform sampler3D "
                    + VertexReflectionExperiment.RADIANCE_SAMPLER_NAME + ";\n"
                    + "layout(std430, binding = " + VoxelShadowBindingAbi.PARAMS_BUFFER_SLOT + ") readonly buffer MetallumVoxelShadowParamsV1 {\n"
                    + "    mat4 worldFromView;\n"
                    + "    ivec4 cameraBlockAndFlags;\n"
                    + "    vec4 cameraFractionAndMinTrans;\n"
                    + "    uvec4 caps;\n"
                    + "    uvec4 proxyAndFrame;\n"
                    + "    ivec4 levelOriginAndSpan0;\n"
                    + "    uvec4 levelLayout0;\n"
                    + "    ivec4 levelOriginAndSpan1;\n"
                    + "    uvec4 levelLayout1;\n"
                    + "    ivec4 levelOriginAndSpan2;\n"
                    + "    uvec4 levelLayout2;\n"
                    + "    ivec4 levelOriginAndSpan3;\n"
                    + "    uvec4 levelLayout3;\n"
                    + "    uvec4 atlasContract;\n"
                    + "    ivec4 atlasOriginAndSpan;\n"
                    + "} metallumVoxelShadow;\n"
                    + "layout(std430, binding = " + EnvironmentShadowBindingAbi.PARAMS_SLOT + ") readonly buffer MetallumVertexReflectionEnvironmentV1 {\n"
                    + "    mat4 shadowFromView0;\n"
                    + "    mat4 shadowFromView1;\n"
                    + "    mat4 shadowFromView2;\n"
                    + "    vec4 directionAndFlags;\n"
                    + "    vec4 directionalRadiance;\n"
                    + "    vec4 skyIrradiance;\n"
                    + "    vec4 ambientRadiance;\n"
                    + "    vec4 cascadeSplits;\n"
                    + "    vec4 texelAndBias;\n"
                    + "    vec4 cascadeBlend;\n"
                    + "    uvec4 contract;\n"
                    + "    vec4 worldUpAndMedium;\n"
                    + "    vec4 cascadeNormalBias;\n"
                    + "    vec4 materialWeatherAndTime;\n"
                    + "    uvec4 materialContract;\n"
                    + "} metallumReflectionEnvironment;\n"
                    + "layout(std430, binding = " + VertexReflectionExperiment.PARAMS_BINDING_SLOT + ") readonly buffer MetallumVertexReflectionParamsV1 {\n"
                    + "    ivec4 fieldOriginAndSpan;\n"
                    + "    vec4 fieldScaleAndFlags;\n"
                    + "    vec4 reflectionStrengthAndSettings;\n"
                    + "    vec4 reserved;\n"
                    + "} metallumVertexReflection;\n"
                    + "out vec4 metallumCoarseReflection;\n"
                    + "out vec4 metallumCoarseReflectionDirection;\n// " + MARKER;
    private static final String SODIUM_VERTEX_ASSIGNMENT =
            "    vec3 position = _vert_position + translation;\n"
                    + "    metallumLightingPosition = (u_ModelViewMatrix * vec4(position, 1.0)).xyz;\n    metallumPlantCarrier = ((a_Position.x >> 30u) & 3u) | (((a_Position.y >> 30u) & 3u) << 2u);";
    private static String sodiumVertexAssignmentReflection() {
        return buildSodiumVertexAssignmentReflection(
                WaterReflectionQualityConfig.isFirstSurfaceBiasedIntegrationEnabled(),
                WaterReflectionQualityConfig.isRepresentationConfidenceEnabled()
        );
    }

    private static String buildSodiumVertexAssignmentReflection(
            final boolean firstSurfaceBiasedIntegration,
            final boolean representationConfidence
    ) {
        String firstSurfaceDeclaration = firstSurfaceBiasedIntegration
                ? "        float metallumSelectedOpacity = 0.0;\n" : "";
        String representationDeclaration = representationConfidence
                ? "        vec4 metallumRepresentationColorMoments = vec4(0.0);\n"
                    + "        vec4 metallumRepresentationDepthMoments = vec4(0.0);\n"
                : "";
        String localWeight = firstSurfaceBiasedIntegration
                ? "            float metallumFirstSurfaceWindow = 1.0 - smoothstep(0.28, 0.60, metallumAccumulatedOpacity);\n"
                    + "            metallumSelectedWeight *= metallumFirstSurfaceWindow;\n"
                    + "            metallumSelectedOpacity += metallumSelectedWeight;\n"
                : "";
        String representationAccumulation = representationConfidence
                ? "            float metallumSamplePeak = max(max(metallumSampleRadiance.r, metallumSampleRadiance.g), metallumSampleRadiance.b);\n"
                    + "            float metallumRepresentationWeight = metallumSelectedWeight\n"
                    + "                    * smoothstep(0.02, 0.08, metallumSamplePeak);\n"
                    + "            vec3 metallumSampleChroma = metallumSampleRadiance / max(metallumSamplePeak, 0.04);\n"
                    + "            metallumRepresentationColorMoments.xyz += metallumSampleChroma * metallumRepresentationWeight;\n"
                    + "            metallumRepresentationColorMoments.w += dot(metallumSampleChroma, metallumSampleChroma)\n"
                    + "                    * metallumRepresentationWeight;\n"
                    + "            metallumRepresentationDepthMoments.xyz += vec3(\n"
                    + "                    metallumSelectedWeight,\n"
                    + "                    metallumTraceDistance * metallumSelectedWeight,\n"
                    + "                    metallumTraceDistance * metallumTraceDistance * metallumSelectedWeight);\n"
                    + "            metallumRepresentationDepthMoments.w += metallumRepresentationWeight;\n"
                : "";
        String integrationOpacity = firstSurfaceBiasedIntegration
                ? "metallumSelectedOpacity" : "metallumAccumulatedOpacity";
        String refinedIntegration = firstSurfaceBiasedIntegration || representationConfidence
                ? "            float metallumSelectedWeight = metallumTraceWeight;\n"
                    + localWeight
                    + "            vec3 metallumSampleRadiance = max(metallumTraceSample.rgb, vec3(0.0));\n"
                    + "            metallumDirectionalRadiance += metallumSampleRadiance * metallumSelectedWeight;\n"
                    + representationAccumulation
                : "            metallumDirectionalRadiance += max(metallumTraceSample.rgb, vec3(0.0)) * metallumTraceWeight;\n";
        String representationEvaluation = representationConfidence
                ? "        float metallumRepresentationConfidence = 1.0;\n"
                    + "        float metallumChromaWeight = metallumRepresentationDepthMoments.w;\n"
                    + "        if (metallumChromaWeight > 0.06) {\n"
                    + "            vec3 metallumMeanChroma = metallumRepresentationColorMoments.xyz / metallumChromaWeight;\n"
                    + "            float metallumChromaVariance = max(\n"
                    + "                    metallumRepresentationColorMoments.w / metallumChromaWeight\n"
                    + "                    - dot(metallumMeanChroma, metallumMeanChroma), 0.0);\n"
                    + "            float metallumColorCoherence = 1.0 - smoothstep(0.03, 0.16, metallumChromaVariance);\n"
                    + "            float metallumDepthWeight = max(metallumRepresentationDepthMoments.x, 1.0e-6);\n"
                    + "            float metallumMeanDistance = metallumRepresentationDepthMoments.y / metallumDepthWeight;\n"
                    + "            float metallumRelativeDepthVariance = max(\n"
                    + "                    metallumRepresentationDepthMoments.z / metallumDepthWeight\n"
                    + "                    - metallumMeanDistance * metallumMeanDistance, 0.0)\n"
                    + "                    / max(metallumMeanDistance * metallumMeanDistance, 1.0);\n"
                    + "            float metallumDepthCoherence = 1.0 - smoothstep(0.06, 0.30, metallumRelativeDepthVariance);\n"
                    + "            metallumRepresentationConfidence = mix(\n"
                    + "                    0.18, 1.0, min(metallumColorCoherence, metallumDepthCoherence));\n"
                    + "        }\n"
                : "";
        String confidenceEvaluation = representationConfidence
                ? "        float metallumConfidence = clamp(" + integrationOpacity + ", 0.0, 1.0)\n"
                    + "                * metallumStrength * metallumRepresentationConfidence;\n"
                : "        float metallumConfidence = clamp(" + integrationOpacity + ", 0.0, 1.0) * metallumStrength;\n";

        return "    vec3 position = _vert_position + translation;\n"
                    + "    metallumLightingPosition = (u_ModelViewMatrix * vec4(position, 1.0)).xyz;\n    metallumPlantCarrier = ((a_Position.x >> 30u) & 3u) | (((a_Position.y >> 30u) & 3u) << 2u);\n"
                    + "    uint metallumVertexSurfaceEmission = (metallumMaterial & 0x87u) == 0x86u ? 0u : (metallumMaterial >> 3u) & 15u;\n"
                    + "    uint metallumVertexSurfaceBase = metallumMaterial & 7u;\n"
                    + "    bool metallumVertexTaggedSurface = metallumVertexSurfaceEmission == 0u\n"
                    + "            && ((metallumMaterial >> 7u) & 1u) != 0u;\n"
                    + "    bool metallumVertexIntrinsicReflection = metallumVertexSurfaceBase == 2u\n"
                    + "            || metallumVertexSurfaceBase == 3u\n"
                    + "            || metallumVertexSurfaceBase == 4u;\n"
                    + "    bool metallumVertexWetCandidate = metallumVertexSurfaceBase == 0u\n"
                    + "            || metallumVertexSurfaceBase == 1u\n"
                    + "            || metallumVertexSurfaceBase == 5u;\n"
                    + "    bool metallumVertexCarrierMaterial = metallumVertexTaggedSurface\n"
                    + "            && (metallumVertexIntrinsicReflection || metallumVertexWetCandidate);\n"
                    + "    uint metallumReflectionPositionCarrier =\n"
                    + "            ((a_Position.x >> 30u) & 3u)\n"
                    + "            | (((a_Position.y >> 30u) & 3u) << 2u);\n"
                    + "    uint metallumReflectionFaceCode =\n"
                    + "            metallumReflectionPositionCarrier & 7u;\n"
                    + "    bool metallumReflectionPositionCarrierValid =\n"
                    + "            metallumReflectionFaceCode >= 1u\n"
                    + "            && metallumReflectionFaceCode <= 6u;\n"
                    + "    metallumReflectionFaceCode = metallumReflectionPositionCarrierValid\n"
                    + "            ? metallumReflectionFaceCode : 0u;\n"
                    + "    bool metallumReflectionGiAxisEligible =\n"
                    + "            metallumReflectionPositionCarrierValid\n"
                    + "            && (metallumReflectionPositionCarrier & 8u) != 0u;\n"
                    + "    vec3 metallumReflectionFaceNormal = metallumReflectionFaceCode == 1u\n"
                    + "            ? vec3(-1.0, 0.0, 0.0)\n"
                    + "            : metallumReflectionFaceCode == 2u ? vec3(1.0, 0.0, 0.0)\n"
                    + "            : metallumReflectionFaceCode == 3u ? vec3(0.0, -1.0, 0.0)\n"
                    + "            : metallumReflectionFaceCode == 4u ? vec3(0.0, 1.0, 0.0)\n"
                    + "            : metallumReflectionFaceCode == 5u ? vec3(0.0, 0.0, -1.0)\n"
                    + "            : metallumReflectionFaceCode == 6u ? vec3(0.0, 0.0, 1.0)\n"
                    + "            : vec3(0.0);\n"
                    + "    vec3 metallumCameraBlockRel = metallumVoxelShadow.cameraFractionAndMinTrans.xyz + position;\n"
                    + "    vec3 metallumWorldPos = vec3(metallumVoxelShadow.cameraBlockAndFlags.xyz) + metallumCameraBlockRel;\n"
                    + "    vec4 metallumCoarseReflectionVal = vec4(0.0);\n"
                    + "    vec4 metallumCoarseReflectionDirectionVal = vec4(0.0);\n"
                    + "    bool metallumVertexWetReflection = metallumVertexWetCandidate\n"
                    + "            && metallumReflectionEnvironment.materialContract.x == 2u\n"
                    + "            && metallumReflectionEnvironment.materialWeatherAndTime.x > 0.0;\n"
                    + "    bool metallumVertexReflectionReceiver = metallumVertexTaggedSurface\n"
                    + "            && metallumReflectionFaceCode != 0u\n"
                    + "            && (metallumVertexIntrinsicReflection || metallumVertexWetReflection);\n"
                    + "    if (metallumVertexReflectionReceiver\n"
                    + "            && metallumVertexReflection.fieldScaleAndFlags.w > 0.5) {\n"
                    + "        vec3 metallumFieldOrigin = vec3(metallumVertexReflection.fieldOriginAndSpan.xyz);\n"
                    + "        vec3 metallumViewRay = position * inversesqrt(max(dot(position, position), 1.0e-6));\n"
                    + "        vec3 metallumReflDir = reflect(\n"
                    + "                metallumViewRay, metallumReflectionFaceNormal);\n"
                    + "        float metallumRoughness = clamp(metallumVertexReflection.reflectionStrengthAndSettings.y, 0.02, 1.0);\n"
                    + "        metallumCoarseReflectionDirectionVal = vec4(metallumReflDir, metallumRoughness);\n"
                    + "        vec3 metallumDirectionalRadiance = vec3(0.0);\n"
                    + "        float metallumAccumulatedOpacity = 0.0;\n"
                    + firstSurfaceDeclaration
                    + representationDeclaration
                    + "        float metallumTraceDistance = 0.75;\n"
                    + "        for (int metallumTraceStep = 0; metallumTraceStep < 40; ++metallumTraceStep) {\n"
                    + "            float metallumConeDiameter = max(2.0, metallumTraceDistance * metallumRoughness * 0.45);\n"
                    + "            float metallumTraceLod = clamp(log2(metallumConeDiameter * 0.5), 0.0, 5.0);\n"
                    + "            vec3 metallumSampleWorld = metallumWorldPos + metallumReflDir * metallumTraceDistance;\n"
                    + "            vec3 metallumSampleUvw = (metallumSampleWorld - metallumFieldOrigin)\n"
                    + "                    * metallumVertexReflection.fieldScaleAndFlags.xyz;\n"
                    + "            if (any(lessThan(metallumSampleUvw, vec3(0.0)))\n"
                    + "                    || any(greaterThanEqual(metallumSampleUvw, vec3(1.0)))) {\n"
                    + "                break;\n"
                    + "            }\n"
                    + "            vec4 metallumTraceSample = textureLod(" + VertexReflectionExperiment.RADIANCE_SAMPLER_NAME
                    + ", metallumSampleUvw, metallumTraceLod);\n"
                    + "            float metallumSampleOpacity = clamp(metallumTraceSample.a * 1.75, 0.0, 1.0);\n"
                    + "            float metallumTraceWeight = (1.0 - metallumAccumulatedOpacity) * metallumSampleOpacity;\n"
                    + refinedIntegration
                    + "            metallumAccumulatedOpacity += metallumTraceWeight;\n"
                    + "            if (metallumAccumulatedOpacity > 0.92) {\n"
                    + "                break;\n"
                    + "            }\n"
                    + "            metallumTraceDistance += 1.75;\n"
                    + "        }\n"
                    + "        float metallumStrength = clamp(metallumVertexReflection.reflectionStrengthAndSettings.x, 0.0, 1.0);\n"
                    + representationEvaluation
                    + confidenceEvaluation
                    + "        float metallumContributionOnly = metallumVertexReflection.reflectionStrengthAndSettings.z;\n"
                    + "        metallumCoarseReflectionVal = vec4(metallumDirectionalRadiance,\n"
                    + "                metallumContributionOnly > 0.5\n"
                    + "                ? -(1.0 + metallumConfidence) : metallumConfidence);\n"
                    + "    }\n"
                    + "    metallumCoarseReflection = metallumCoarseReflectionVal;\n"
                    + "    metallumCoarseReflectionDirection = metallumCoarseReflectionDirectionVal;";
    }
    private static final String SODIUM_MATERIAL_LIGHTMAP =
            "    vec4 metallumLightmap = metallumMaterialDecodeLegacyLightmap("
                    + "texture(u_LightTex, _vert_tex_light_coord));";
    private static final String SODIUM_ADVANCED_SKY_LIGHTMAP =
            "    metallumSkyVisibility = clamp("
                    + "(_vert_tex_light_coord.y * 256.0 - 8.0) / 240.0, 0.0, 1.0);\n"
                    + "    vec4 metallumLightmap = metallumMaterialDecodeLegacyLightmap("
                    + "texture(u_LightTex, vec2(8.0 / 256.0)));";
    private static final String SODIUM_FRAGMENT_INPUT =
            "in vec2 v_TexCoord;\nin vec3 metallumLightingPosition;\nflat in uint metallumPlantCarrier;\n"
                    + "in float metallumSkyVisibility;";
    private static final String SODIUM_FRAGMENT_INPUT_REFL =
            "in vec2 v_TexCoord;\nin vec3 metallumLightingPosition;\nflat in uint metallumPlantCarrier;\n"
                    + "in float metallumSkyVisibility;\nin vec4 metallumCoarseReflection;\n"
                    + "in vec4 metallumCoarseReflectionDirection;";
    private static final String SODIUM_FOG_ANCHOR =
            "    fragColor = _linearFog(color, v_FragDistance, "
                    + "metallumMaterialDecodeColor(u_FogColor), u_EnvironmentFog, "
                    + "u_RenderFog, fadeFactor);";
    private static final String SODIUM_CLUSTERED_DIRECT_ACCUMULATION =
            "    color.rgb += metallumEvaluateClusteredDirectV1(\n"
                    + "            metallumLightingPosition, metallumDirectNormal,\n"
                    + "            metallumPreparedAlbedo);\n";
    private static final String SODIUM_ENVIRONMENT_ACCUMULATION =
            "    color.rgb += metallumEvaluateEnvironmentV1(\n"
                    + "            metallumLightingPosition, metallumDirectNormal,\n"
                    + "            metallumPlantCarrier == 7u ? normalize(metallumEnvironment.worldUpAndMedium.xyz) : metallumDirectNormal,\n"
                    + "            metallumPreparedAlbedo, metallumSkyVisibility,\n"
                    + "            metallumMaterial, metallumTintColor.a);\n";
    private static final String SODIUM_ENVIRONMENT_ACCUMULATION_REFL =
            "    color.rgb += metallumEvaluateEnvironmentV1(\n"
                    + "            metallumLightingPosition, metallumDirectNormal,\n"
                    + "            metallumPlantCarrier == 7u ? normalize(metallumEnvironment.worldUpAndMedium.xyz) : metallumDirectNormal,\n"
                    + "            metallumPreparedAlbedo, metallumSkyVisibility,\n"
                    + "            metallumMaterial, metallumTintColor.a);\n"
                    + "    bool metallumVoxelReflectionIntrinsic =\n"
                    + "            metallumSurfaceBase == 2u\n"
                    + "            || (metallumSurfaceBase == 3u && (metallumWaterStyleEnabled || metallumReflectionSelectedV1()))\n"
                    + "            || metallumSurfaceBase == 4u;\n"
                    + "    bool metallumVoxelReflectionWet = (metallumSurfaceBase == 0u\n"
                    + "            || metallumSurfaceBase == 1u || metallumSurfaceBase == 5u)\n"
                    + "            && metallumEnvironment.materialContract.x == 2u\n"
                    + "            && metallumEnvironment.materialWeatherAndTime.x > 0.0;\n"
                    + "    bool metallumVoxelReflectionReceiver = metallumSurfaceEmission == 0u\n"
                    + "            && ((metallumMaterial >> 7u) & 1u) != 0u\n"
                    + "            && (metallumVoxelReflectionIntrinsic || metallumVoxelReflectionWet);\n"
                    + "    bool metallumReflectionContributionOnly = metallumCoarseReflection.a < -0.5;\n"
                    + "    float metallumReflectionConfidence = metallumReflectionContributionOnly\n"
                    + "            ? clamp(-metallumCoarseReflection.a - 1.0, 0.0, 1.0)\n"
                    + "            : clamp(metallumCoarseReflection.a, 0.0, 1.0);\n"
                    + "    vec3 metallumReflectionDiagnostic = vec3(0.0);\n"
                    + "    if (metallumVoxelReflectionReceiver && metallumReflectionContributionOnly) {\n"
                    + "        vec3 metallumReflectionView = metallumSafeNormalV1(\n"
                    + "                -metallumLightingPosition);\n"
                    + "        float metallumReflectionDirectionalDiagnostic =\n"
                    + "                metallumCoarseReflectionDirectionalResponseV1(\n"
                    + "                metallumReflectionView, metallumDirectNormal,\n"
                    + "                metallumCoarseReflectionDirection);\n"
                    + "        metallumReflectionDiagnostic = max(\n"
                    + "                metallumCoarseReflection.rgb, vec3(0.0))\n"
                    + "                * metallumReflectionConfidence\n"
                    + "                * metallumReflectionDirectionalDiagnostic;\n"
                    + "    }\n";
    private static final String HALF_DIFFUSE_WEAK_BOUND = """
                    #if defined(METALLUM_VOXEL_TERRAIN_RECEIVER_V1) && defined(METALLUM_HALF_DIFFUSE_CAPTURE_V1)
                        if (metallumHalfDiffuseWeakErrorV1 < .004) {
                            float k = weakLightCutoff * smoothstep(9.0,49.0,distanceSquared);
                            float unitBound = unshadowedBound / max(receiverAlbedoMax,.0001);
                            float bottom = unitBound * metallumHalfDiffuseWeakMinV1;
                            float top = unitBound * metallumHalfDiffuseWeakMaxV1;
                            if (bottom < k && top > .5*k) {
                                float error = top * (smoothstep(.5*k,k,top)-smoothstep(.5*k,k,bottom));
                                metallumHalfDiffuseWeakErrorV1 += max(error,0.0);
                            }
                        }
                    #endif
            """;
    private static final String HALF_DIFFUSE_PROXY_TAIL = """
            #ifdef METALLUM_HALF_DIFFUSE_PASS_V1
                uint lightMasks[4096];
                uint halfDiffuseFrame[64];
            #else
                uint lightMasks[];
            #endif
            """;
    private static final String HALF_DIFFUSE_HELPERS = """

            #if defined(METALLUM_VOXEL_TERRAIN_RECEIVER_V1) && defined(METALLUM_HALF_DIFFUSE_PASS_V1)
            bool metallumHalfDiffuseOrdinaryV1 = false;
            float metallumHalfDiffuseFootprintV1 = 9.0;
            uint metallumHalfDiffuseMetaV1 = 0u;
            const uint metallumHalfDynamicMagicV1 = HALF_DIFFUSE_PROXY_MAGIC;
            const uint metallumHalfDynamicLimitV1 = HALF_DIFFUSE_DYNAMIC_LIMIT;

            uint metallumHalfDiffuseDynamicCountV1(uint activeLights) {
                if (metallumVoxelProxyBuffer.halfDiffuseFrame[0] != metallumHalfDynamicMagicV1
                        || metallumVoxelProxyBuffer.halfDiffuseFrame[1] != activeLights
                        || metallumVoxelProxyBuffer.halfDiffuseFrame[3] != metallumLighting.frameIdAndGeneration.x
                        || metallumVoxelProxyBuffer.halfDiffuseFrame[4] != metallumLighting.frameIdAndGeneration.y) {
                    return metallumHalfDynamicLimitV1+1u;
                }
                return metallumVoxelProxyBuffer.halfDiffuseFrame[2];
            }

            bool metallumHalfClusterContainsV1(uint offset,uint count,uint lightIndex) {
                uint lo=0u, hi=count;
                while (lo<hi) {
                    uint cursor=lo+(hi-lo)/2u;
                    if (metallumClusterIndexBuffer.indices[offset+cursor] < lightIndex) lo=cursor+1u;
                    else hi=cursor;
                }
                return lo<count && metallumClusterIndexBuffer.indices[offset+lo]==lightIndex;
            }

            #ifdef METALLUM_HALF_DIFFUSE_CAPTURE_V1
            float metallumHalfDiffuseWeakMinV1 = .0001;
            float metallumHalfDiffuseWeakMaxV1 = 1.0;
            float metallumHalfDiffuseWeakErrorV1 = 0.0;
            #else
            layout(binding = 24) uniform texture2D metallumHalfDiffuseTextureV1;
            #endif

            uint metallumHalfDiffusePlaneV1(vec3 position, vec3 normal, float depth) {
                vec3 a = abs(normal);
                int axis = a.x >= max(a.y,a.z) ? 0 : (a.y >= a.z ? 1 : 2);
                if (abs(a[axis]-1.0) > .001 || a[(axis+1)%3] > .001 || a[(axis+2)%3] > .001
                        || depth < .1 || depth >= 127.99) return 0u;
                float plane = round(position[axis]);
                if (abs(plane-position[axis]) > .0019 || plane < -64.0 || plane >= 64.0) return 0u;
                uint direction = 2u*uint(axis)+(normal[axis] < 0.0 ? 1u : 0u);
                return 1u + uint(round(depth*128.0)) + (direction<<14u) + (uint(plane+64.0)<<17u);
            }

            #if !defined(METALLUM_HALF_DIFFUSE_CAPTURE_V1)
            bool metallumHalfDiffuseValidSampleV1(vec4 rawValue,uint phase,float albedoMax,
                    float weakBudget,out vec3 irradiance,out float depthDelta) {
                float tag=rawValue.a;
                if (tag < 16.0 || isnan(tag) || isinf(tag) || tag > 16777215.0) {
                    return false;
                }
                uint meta=uint(tag)-1u;
                uint want=phase-1u;
                if ((meta>>14u)!=(want>>14u)) {
                    return false;
                }
                depthDelta=float(abs(int(meta&16383u)-int(want&16383u)))*(1.0/128.0);
                if (depthDelta>.20) {
                    return false;
                }
                if (any(isnan(rawValue.rgb)) || any(isinf(rawValue.rgb))
                        || any(lessThan(rawValue.rg,vec2(0.0))) || any(greaterThan(rawValue.rg,vec2(16777215.0)))) return false;
                uint encoded=uint(rawValue.r);
                uint greenWithWeakError=uint(rawValue.g);
                float nearbyAlbedo=float(encoded>>16u)*(1.0/255.0);
                bool lowCertifiesPeak=(greenWithWeakError>>16u)<255u && abs(nearbyAlbedo-albedoMax)<=.123;
                if (!lowCertifiesPeak && abs(nearbyAlbedo-albedoMax)>.018) {
                    float lightPeak=max(albedoMax,nearbyAlbedo+.002);
                    float darkPeak=max(.0001,min(albedoMax,nearbyAlbedo-.002));
                    if (weakBudget*lightPeak>.008*darkPeak) {
                        return false;
                    }
                }
                vec2 rg=unpackHalf2x16((encoded&65535u)|(greenWithWeakError<<16u));
                irradiance=vec3(rg,rawValue.b);
                return !any(isnan(irradiance)) && !any(isinf(irradiance));
            }

            bool metallumHalfDiffuseSampleV1(uint phase,vec3 albedo,float depthSquared,uint lightCount,out vec3 irradiance) {
                if (phase==0u || metallumHalfDiffuseFootprintV1>.28 || depthSquared<4.0 || depthSquared>576.0) return false;
                ivec2 halfSize=textureSize(metallumHalfDiffuseTextureV1,0);
                uvec2 fullSize=metallumLighting.extentAndClusterCap.xy;
                if (any(notEqual(uvec2(halfSize),(fullSize+uvec2(1u))/2u)) || any(lessThan(halfSize,ivec2(2)))) return false;
                vec2 pos=gl_FragCoord.xy * vec2(halfSize)/vec2(fullSize)-.5;
                ivec2 start=ivec2(floor(pos));
                ivec2 stop=start+1;
                if (any(lessThan(start,ivec2(0))) || any(greaterThanEqual(stop,halfSize))) return false;
                vec2 t=pos-vec2(start);
                vec4 weights=vec4((1.0-t.x)*(1.0-t.y),t.x*(1.0-t.y),(1.0-t.x)*t.y,t.x*t.y);
                float maximum=max(albedo.r,max(albedo.g,albedo.b));
                float distance=sqrt(depthSquared)+.28;
                float weakBudget=.12*smoothstep(64.0,400.0,distance*distance)*smoothstep(8.0,24.0,float(lightCount));
                vec3 lo=vec3(1e10),hi=vec3(-1e10),sum=vec3(0.0);
                float support=0.0,depthRange=0.0;
                uint samples=0u;
                for (uint i=0u;i<4u;++i) {
                    ivec2 tc=start+ivec2(int(i&1u),int(i>>1u));
                    vec3 value;
                    float delta;
                    if (metallumHalfDiffuseValidSampleV1(texelFetch(metallumHalfDiffuseTextureV1,tc,0),
                            phase,maximum,weakBudget,value,delta)) {
                        lo=min(lo,value);
                        hi=max(hi,value);
                        sum+=value*weights[i];
                        support+=weights[i];
                        depthRange=max(depthRange,delta);
                        samples++;
                    }
                }
                if (support<.55 || (samples==1u && depthRange>.06)) return false;
                if (any(greaterThan((hi-lo)*albedo,vec3(.014)))) {
                    return false;
                }
                irradiance=sum/support;
                return true;
            }
            #endif
            #endif
            """;
    public static final String SPARSE_SOLID_LIVE = "METALLUM_SPARSE_SOLID_LIVE_V1";
    private static final String SPARSE_SOLID_GUARD = "#ifdef " + SPARSE_SOLID_LIVE + "\n";
    private static final String SPARSE_SOLID_OUTPUTS = """
            layout(location = 2) out vec4 metallumSparseMissPosition;
            layout(location = 3) out vec4 metallumSparseMissNormal;
            layout(location = 4) out vec4 metallumSparseMissAlbedo;
            layout(location = 5) out vec2 metallumSparseMissDepthTransmittance;
            """;
    private static final String SPARSE_SOLID_DEFER = """
                if (!halfUsesField) {
                    if (countLimit != 0u) {
                        metallumSparseMissPosition = vec4(viewPosition, float(cluster + 1u));
                        metallumSparseMissNormal = vec4(normal, metallumDenseStaticBlockLight);
                        metallumSparseMissAlbedo = vec4(albedo, thinSssWeight);
                    }
                    return direct;
                }
            """;

    private static String installSparseSolidMissCapture(final String source, final boolean denseStaticReceiver) {
        if (!denseStaticReceiver) {
            return source + "\n" + SPARSE_SOLID_GUARD
                    + "#error Sparse SOLID requires the raw block light carrier\n#endif\n";
        }
        String direct = "vec3 metallumEvaluateClusteredDirectV1(";
        String evaluatorLoop = "uint evaluated = 0u;";
        String patched = Objects.requireNonNull(replaceExactlyOnce(source, evaluatorLoop,
                "\n" + SPARSE_SOLID_GUARD + SPARSE_SOLID_DEFER + "#endif\n    " + evaluatorLoop));
        int function = patched.indexOf(direct);
        if (function < 0) throw new IllegalStateException("Sparse SOLID direct evaluator was absent");
        return patched.substring(0, function) + SPARSE_SOLID_GUARD + SPARSE_SOLID_OUTPUTS + "#endif\n"
                + patched.substring(function);
    }

    /** Patch the raster continuation after the material adapters have run. */
    public static String finishSparseSolidLive(final String source) {
        final String directCall = "    color.rgb += metallumEvaluateClusteredDirectV1(\n";
        if (source.contains("bool metallumLabPbrHasSpecular =")
                || source.contains("if (metallumGeometryDisplayV2.y > 0.5)")) {
            throw new IllegalStateException("Sparse SOLID requires a linear terrain continuation");
        }
        int callStart = source.indexOf(directCall);
        int callEnd = source.indexOf(");", callStart);
        int fogStart = source.indexOf(SODIUM_FOG_ANCHOR, callEnd);
        if (callStart < 0 || callEnd < 0 || fogStart < callEnd) {
            throw new IllegalStateException("Sparse SOLID color continuation changed");
        }
        // A display override replaces the raster local light as well as its deferred equivalent.
        String tail = source.substring(callEnd + 2, fogStart);
        String reflectionOverride = """
                if (metallumVoxelReflectionReceiver && metallumReflectionContributionOnly) {
                    color.rgb = metallumReflectionDiagnostic;
                    color.a = 1.0;
                }
                """.indent(4);
        if (!tail.isBlank() && !tail.strip().equals(reflectionOverride.strip())) {
            throw new IllegalStateException("Sparse SOLID color continuation changed: " + tail.strip());
        }
        String contributionMask = tail.isBlank() ? "" : """
                if (metallumVoxelReflectionReceiver && metallumReflectionContributionOnly) {
                    transmittance = 0.0;
                }
                """.indent(8);
        String entry = "void main() {";
        String capture = installSparseSolidMissCapture(source, source.contains("in float " + DENSE_STATIC_BLOCK_LIGHT));
        String patched = Objects.requireNonNull(replaceExactlyOnce(capture, entry, entry + """

                // A closer SOLID fragment without a miss erases a receiver behind it.
                metallumSparseMissPosition = vec4(0.0);
                metallumSparseMissNormal = vec4(0.0);
                metallumSparseMissAlbedo = vec4(0.0);
                metallumSparseMissDepthTransmittance = vec2(0.0);
                """), "Sparse SOLID entry changed");
        return Objects.requireNonNull(replaceExactlyOnce(patched, SODIUM_FOG_ANCHOR, """
                    if (metallumSparseMissPosition.w > 0.0) {
                        float transmittance = 1.0;
                    #ifdef USE_FOG
                        vec4 fogColor = metallumMaterialDecodeColor(u_FogColor);
                        transmittance -= max(1.0 - fadeFactor, total_fog_value(
                                v_FragDistance.y, v_FragDistance.x, u_EnvironmentFog.x,
                                u_EnvironmentFog.y, u_RenderFog.x, u_RenderFog.y)) * fogColor.a;
                    #endif
                """ + contributionMask + """
                        metallumSparseMissDepthTransmittance = vec2(gl_FragCoord.z, transmittance);
                    }
                """ + SODIUM_FOG_ANCHOR), "Sparse SOLID live fog anchor changed");
    }

    /** Generate the miss evaluator from the same clustered diffuse and L6 helpers as the raster PSO. */
    public static String sparseSolidComputeSource() {
        String declarations = sparseSolidSection(FRAGMENT_ABI_AND_HELPERS, "struct MetallumGpuLightV1",
                "layout(binding = 13) uniform sampler2DShadow")
                + sparseSolidSection(FRAGMENT_ABI_AND_HELPERS,
                        "layout(std430, binding = 27)", "vec3 metallumSafeNormalV1(");
        String helpers = fragmentHelpersForCurrentDiagnostic(FRAGMENT_ABI_AND_HELPERS, true, false);
        helpers = Objects.requireNonNull(installDenseStaticReceiver(helpers));
        helpers = sparseSolidSection(helpers, "bool metallumFiniteVec3V1(",
                "// Preserve the original one-sided behavior")
                .replace("gl_FragCoord.xy", "(vec2(replayPixel) + vec2(0.5))");
        return """
            #version 460
            #extension GL_EXT_shader_explicit_arithmetic_types_int16 : require
            #extension GL_EXT_shader_16bit_storage : require
            #define METALLUM_VOXEL_TERRAIN_RECEIVER_V1
            layout(local_size_x = 32) in;
            uvec2 replayPixel;
            float metallumDenseStaticBlockLight;
            """ + declarations + helpers + """
            struct Receiver {
                vec4 positionAndBlockLight;
                vec4 normalAndSss;
                vec4 albedoAndPixel;
            };
            layout(std430, binding = 0) readonly buffer Receivers { Receiver entries[]; } receivers;
            layout(std430, binding = 1) writeonly buffer Results { vec4 entries[]; } results;
            layout(std430, binding = 2) readonly buffer DispatchCount { uint count; } dispatchCount;
            layout(std430, binding = 3) readonly buffer Permutation { uint indices[]; } permutation;

            void main() {
                uint invocation = gl_GlobalInvocationID.x;
                if (invocation >= dispatchCount.count) return;
                uint slot = permutation.indices[invocation];
                if (slot == 0xffffffffu) return;
                Receiver receiver = receivers.entries[slot];
                uint pixel = floatBitsToUint(receiver.albedoAndPixel.w);
                uint width = max(metallumLighting.extentAndClusterCap.x, 1u);
                replayPixel = uvec2(pixel % width, pixel / width);
                metallumDenseStaticBlockLight = receiver.positionAndBlockLight.w;
                vec3 diffuse = metallumEvaluateClusteredDirectV1(
                        receiver.positionAndBlockLight.xyz, receiver.normalAndSss.xyz,
                        receiver.albedoAndPixel.xyz, receiver.normalAndSss.w);
                results.entries[slot] = vec4(diffuse, uintBitsToFloat(pixel));
            }
            """;
    }

    private static String sparseSolidSection(final String source, final String first, final String after) {
        int start = source.indexOf(first);
        int end = source.indexOf(after, start + first.length());
        if (start < 0 || end < 0) throw new IllegalStateException("Sparse SOLID evaluator source changed");
        return source.substring(start, end);
    }

    private static final String HALF_DIFFUSE_RECEIVER = """
            #if defined(METALLUM_VOXEL_TERRAIN_RECEIVER_V1) && defined(METALLUM_HALF_DIFFUSE_PASS_V1)
                bool admit = localShadowContractValid && metallumVoxelShadow.worldAndFlags.w == 0u
                        && !partialReceiverSurface && thinSssWeight <= 0.0
                        && countLimit >= 8u && metallumHalfDiffuseOrdinaryV1
                        && (metallumLighting.reserved0.z & 4u) != 0u;
                uint phase = admit ? metallumHalfDiffusePlaneV1(receiverWorldRelative, receiverWorldNormal, -viewPosition.z) : 0u;
            #ifdef METALLUM_HALF_DIFFUSE_CAPTURE_V1
                if (phase == 0u || dot(viewPosition,viewPosition)>600.0) return vec3(0.0);
                if (metallumHalfDiffuseDynamicCountV1(activeLightCount)>metallumHalfDynamicLimitV1) {
                    return vec3(0.0);
                }
                metallumHalfDiffuseMetaV1 = phase;
            #else
                uint halfDynamicCount = countLimit;
                bool halfUsesField = false;
                vec3 irradiance;
                if (admit && metallumHalfDiffuseSampleV1(phase, albedo, dot(viewPosition,viewPosition), countLimit, irradiance)) {
                    uint remaining=metallumHalfDiffuseDynamicCountV1(activeLightCount);
                    if (remaining<=metallumHalfDynamicLimitV1) {
                        direct = albedo * irradiance;
                        if (remaining==0u) return direct;
                        halfUsesField=true;
                        halfDynamicCount=remaining;
                    }
                }
            #endif
            #endif
            """;
    private static final String HALF_DIFFUSE_MAIN = """
            #ifdef METALLUM_HALF_DIFFUSE_PASS_V1
                metallumHalfDiffuseOrdinaryV1 = !metallumTaggedL8Surface && !metallumRainyL8Surface
                        && metallumSurfaceEmission == 0u
                        && max(metallumPreparedAlbedo.r,max(metallumPreparedAlbedo.g,metallumPreparedAlbedo.b)) <= 1.0;
            #ifdef METALLUM_HALF_DIFFUSE_CAPTURE_V1
                if (metallumLighting.extentAndClusterCap.x > 0u) {
                    fragColor = vec4(0.0);
                    if (metallumHalfDiffuseOrdinaryV1) {
                        float highAlbedo = max(.0001,max(metallumPreparedAlbedo.r,
                                max(metallumPreparedAlbedo.g,metallumPreparedAlbedo.b)));
                        metallumHalfDiffuseWeakMinV1 = max(.0001, highAlbedo-.125);
                        metallumHalfDiffuseWeakMaxV1 = min(1.0, highAlbedo+.125);
                        vec3 exact = metallumEvaluateClusteredDirectV1(
                                metallumLightingPosition,metallumDirectNormal,vec3(highAlbedo));
                        if (metallumHalfDiffuseMetaV1 != 0u) {
                            vec3 irradiance = exact / highAlbedo;
                            uint packedRg=packHalf2x16(irradiance.rg);
                            uint storedR=(packedRg&65535u) | uint(round(highAlbedo*255.0))<<16u;
                            uint errorBound = uint(clamp(ceil(metallumHalfDiffuseWeakErrorV1 * 63750.0), 0.0, 255.0));
                            uint storedG=(packedRg>>16u) | errorBound<<16u;
                            fragColor = vec4(float(storedR),float(storedG),irradiance.b,
                                    float(metallumHalfDiffuseMetaV1));
                        }
                    }
                    return;
                }
            #else
                metallumHalfDiffuseFootprintV1 = 3.1 * max(length(dFdx(metallumLightingPosition)),
                        length(dFdy(metallumLightingPosition)));
            #endif
            #endif
            """;
    private static String halfDiffuseMain(final String original, final boolean halfDiffuse) {
        if (!halfDiffuse) return original;
        String anchor = "            metallumRainCandidate && metallumRainFacing > 0.55;\n#endif\n";
        return Objects.requireNonNull(replaceExactlyOnce(original,anchor,anchor + HALF_DIFFUSE_MAIN));
    }

    private static final String SODIUM_WATER_SURFACE = """
            #ifdef METALLUM_NON_WATER_TERRAIN_V1
                bool metallumWaterSurface = false;
                vec3 metallumWaterWaveNormal = metallumDirectNormal;
                bool metallumWaterTop = false;
                vec2 metallumWaterMotionPixels = vec2(0.0);
            #else
                bool metallumWaterSurface = metallumTaggedL8Surface && metallumSurfaceBase == 3u;
                vec3 metallumWaterWaveNormal = metallumWaterSurface
                        ? metallumWaterNormalV1(metallumLightingPosition, metallumDirectNormal)
                        : metallumDirectNormal;
                mat3 metallumWaterWorldFromView = mat3(metallumVoxelShadow.worldFromView);
                vec3 metallumWaterWorldNormal = metallumWaterWorldFromView * metallumWaterWaveNormal;
                float metallumWaterNormalFootprint = length(dFdx(metallumWaterWorldNormal))
                        + length(dFdy(metallumWaterWorldNormal));
                float metallumWaterFlatY = (metallumWaterWorldFromView * metallumDirectNormal).y;
                bool metallumWaterTop = metallumWaterSurface && metallumWaterFlatY > 0.90;
                vec2 metallumWaterWorldXZ =
                        (metallumWaterWorldFromView * metallumLightingPosition).xz;
                // Evaluate derivatives before branching on the water tag.
                vec2 metallumWaterWorldDx = dFdx(metallumWaterWorldXZ);
                vec2 metallumWaterWorldDy = dFdy(metallumWaterWorldXZ);
                vec2 metallumWaterUvDx = dFdx(v_TexCoord);
                vec2 metallumWaterUvDy = dFdy(v_TexCoord);
                vec2 metallumWaterDepthGradient = metallumWaterDisplacementStrengthV1() > 0.0
                        ? vec2(dFdx(gl_FragCoord.z), dFdy(gl_FragCoord.z)) : vec2(0.0);
                vec2 metallumWaterMotionPixels = vec2(0.0);
                if (metallumWaterSurface && abs(metallumWaterFlatY) > 0.90) {
                    float stability = 1.0 - smoothstep(0.02, 0.12, metallumWaterNormalFootprint);
                    float side = metallumWaterFlatY < 0.0 ? -1.0 : 1.0;
                    vec2 slope = (metallumWaterWorldFromView
                            * (metallumWaterWaveNormal - metallumDirectNormal)).xz * side;
                    vec2 motionPixels = metallumWaterDisplacementPixelsV1(slope * stability,
                            metallumWaterWorldDx, metallumWaterWorldDy);
                    vec2 atlasOffset = metallumWaterUvDx * motionPixels.x + metallumWaterUvDy * motionPixels.y;
                    vec3 warpedUv = metallumWaterWarpSpriteUvV1(v_TexCoord, atlasOffset,
                            metallumWaterSpriteRectV1(v_TexCoord), u_TexelSize, metallumWaterUvDx, metallumWaterUvDy);
                    metallumWaterMotionPixels = motionPixels;
                    if (warpedUv.z > 0.5) {
                        vec3 warped = metallumWaterTextureSampleV1(warpedUv.xy, metallumWaterUvDx, metallumWaterUvDy).rgb;
                        color.rgb += (warped - metallumSample.rgb) * v_Color.rgb;
                        metallumPreparedAlbedo = max(warped * metallumTintColor.rgb, vec3(0.0));
                    }
                    metallumL8ReactiveWeight = 0.55 * metallumWaterStyleProfileV1().waveStrength;
                }
            #endif
            """;
    private static final String SODIUM_WATER_REFRACTION = """

            #ifndef METALLUM_NON_WATER_TERRAIN_V1
                if (metallumWaterSurface && metallumCameraUnderwaterV1()
                        && metallumWaterStyleProfileV1().enhanced > 0.5) {
                    vec3 metallumWaterFlat = metallumSafeNormalV1(metallumDerivativeNormal);
                    float metallumWaterFlatWorldY = (metallumWaterWorldFromView * metallumWaterFlat).y;
                    if (abs(metallumWaterFlatWorldY) > 0.90) {
                        fragColor = metallumUnderwaterInterfaceV1(fragColor, metallumLightingPosition,
                                metallumWaterFlat, metallumWaterWaveNormal, metallumSkyVisibility);
                        vec2 underwaterMotion = metallumWaterMotionPixels
                                * metallumUnderwaterMediumFadeV1(metallumLightingPosition);
                        fragColor = metallumWaterRefractSceneV1(fragColor, metallumLightingPosition,
                                metallumWaterFlat, underwaterMotion, metallumSkyVisibility, true);
                    }
                } else if (metallumWaterTop && !metallumCameraUnderwaterV1()) {
                    fragColor = metallumWaterRefractSceneV1(fragColor, metallumLightingPosition,
                            metallumSafeNormalV1(metallumDerivativeNormal), metallumWaterMotionPixels, metallumSkyVisibility, false);
                } else if (metallumWaterSurface && !metallumCameraUnderwaterV1() && abs(metallumWaterFlatY) < 0.10) {
                    fragColor = metallumRefractWaterfallV1(fragColor, metallumLightingPosition,
                            metallumDirectNormal, metallumWaterWorldFromView, metallumWaterDepthGradient);
                }
            #endif
            """;

    private static final String SODIUM_DIRECT_BLOCK =
            "    vec3 metallumDerivativeNormal = cross(\n"
                    + "            dFdx(metallumLightingPosition),\n"
                    + "            dFdy(metallumLightingPosition));\n"
                    + "    if (!gl_FrontFacing) {\n"
                    + "        metallumDerivativeNormal = -metallumDerivativeNormal;\n"
                    + "    }\n"
                    + "    vec3 metallumDirectNormal = metallumSafeNormalV1(\n"
                    + "            metallumDerivativeNormal);\n"
                    + "    vec3 metallumPreparedAlbedo = max(metallumUnlitBase, vec3(0.0));\n"
                    + "    float metallumL8ReactiveWeight = 0.0;\n"
                    + "    uint metallumSurfaceEmission = metallumEmissionCode;\n"
                    + "    uint metallumSurfaceBase = metallumMaterial & 7u;\n"
                    + "    bool metallumWaterStyleEnabled =\n"
                    + "            metallumWaterStyleProfileV1().enhanced > 0.5;\n"
                    + "    bool metallumTaggedL8Surface = metallumSurfaceEmission == 0u\n"
                    + "            && ((metallumMaterial >> 7u) & 1u) != 0u\n"
                    + "            && (metallumSurfaceBase == 2u || metallumSurfaceBase == 3u\n"
                    + "            || metallumSurfaceBase == 4u || metallumSurfaceBase == 6u);\n"
                    + "#ifdef METALLUM_AMBIENT_ONLY_TERRAIN_V1\n"
                    + "    bool metallumRainCandidate = false;\n"
                    + "    float metallumRainFacing = 0.0;\n"
                    + "    bool metallumRainyL8Surface = false;\n"
                    + "#else\n"
                    + "    bool metallumRainCandidate =\n"
                    + "            metallumSurfaceEmission == 0u\n"
                    + "            && metallumEnvironment.materialContract.x == 2u\n"
                    + "            && metallumEnvironment.materialWeatherAndTime.x\n"
                    + "            > 0.0\n"
                    + "            && metallumSkyVisibility > 0.0\n"
                    + "            && ((metallumMaterial >> 7u) & 1u) != 0u;\n"
                    + "    float metallumRainFacing = 0.0;\n"
                    + "    if (metallumRainCandidate) {\n"
                    + "        metallumRainFacing = max(dot(\n"
                    + "                metallumDirectNormal,\n"
                    + "                normalize(metallumEnvironment.worldUpAndMedium.xyz)), 0.0);\n"
                    + "    }\n"
                    + "    bool metallumRainyL8Surface =\n"
                    + "            metallumRainCandidate && metallumRainFacing > 0.55;\n"
                    + "#endif\n"
                    + SODIUM_WATER_SURFACE
                    + "    if (metallumTaggedL8Surface || metallumRainyL8Surface) {\n"
                    + "        MetallumSurfaceMaterialV1 metallumSurfaceMaterial =\n"
                    + "                metallumResolveSurfaceMaterialV1(\n"
                    + "                        metallumMaterial, metallumPreparedAlbedo,\n"
                    + "                        metallumDirectNormal, metallumRainFacing,\n"
                    + "                        metallumSkyVisibility, true,\n"
                    + "                        metallumLightingPosition);\n"
                    + "        bool metallumIntrinsicMaterialOptics =\n"
                    + "                (metallumSurfaceMaterial.kind == METALLUM_SURFACE_WATER_V1\n"
                    + "                && (metallumWaterStyleEnabled || metallumReflectionSelectedV1()))\n"
                    + "                || metallumSurfaceMaterial.kind == METALLUM_SURFACE_GLASS_V1\n"
                    + "                || metallumIceMaterialV1(metallumMaterial)\n"
                    + "                || metallumSurfaceMaterial.kind == METALLUM_SURFACE_METAL_V1\n"
                    + "                || metallumSurfaceMaterial.kind == METALLUM_SURFACE_SMOOTH_DIELECTRIC_V1;\n"
                    + "        bool metallumNeedsMaterialOptics =\n"
                    + "                metallumIntrinsicMaterialOptics\n"
                    + "                || metallumSurfaceMaterial.wetness\n"
                    + "                > 0.0;\n"
                    + "        if (metallumNeedsMaterialOptics) {\n"
                    + "            float metallumMaterialOpticsWeight =\n"
                    + "                    metallumIntrinsicMaterialOptics\n"
                    + "                    ? 1.0 : metallumSurfaceMaterial.wetness;\n"
                    + "            metallumL8ReactiveWeight = metallumSurfaceMaterial.reactiveWeight;\n"
                    + "            metallumDirectNormal = metallumWaterWaveNormal;\n"
                    + "            vec3 metallumViewDirection =\n"
                    + "                    metallumSafeNormalV1(-metallumLightingPosition);\n"
                    + "            vec3 metallumVanillaAlbedo = metallumPreparedAlbedo;\n"
                    + "            if (metallumCameraUnderwaterV1()) {\n"
                    + "                bool metallumBlendUnderwaterTransmission = false;\n"
                    + "                float metallumUnderwaterTransmissionFade = 0.0;\n"
                    + "#ifndef METALLUM_NON_WATER_TERRAIN_V1\n"
                    + "                vec3 metallumFlatTransmissionNormal = metallumSafeNormalV1(metallumDerivativeNormal);\n"
                    + "                metallumBlendUnderwaterTransmission = metallumWaterSurface && metallumWaterStyleEnabled\n"
                    + "                        && abs((metallumWaterWorldFromView * metallumFlatTransmissionNormal).y) > 0.90;\n"
                    + "                if (metallumBlendUnderwaterTransmission) {\n"
                    + "                    metallumUnderwaterTransmissionFade = metallumUnderwaterMediumFadeV1(metallumLightingPosition);\n"
                    + "                }\n"
                    + "#endif\n"
                    + "                float metallumLegacyTransmissionWeight = metallumBlendUnderwaterTransmission\n"
                    + "                        ? 1.0 - smoothstep(0.0, 0.55, metallumUnderwaterTransmissionFade) : 1.0;\n"
                    + "                if (metallumLegacyTransmissionWeight > 0.0) {\n"
                    + "                    vec3 metallumLegacyTransmission = metallumTransmissionV1(\n"
                    + "                    metallumPreparedAlbedo, metallumViewDirection,\n"
                    + "                    metallumDirectNormal, metallumLightingPosition,\n"
                    + "                    metallumSurfaceMaterial);\n"
                    + "                    metallumPreparedAlbedo = metallumBlendUnderwaterTransmission\n"
                    + "                        ? mix(metallumPreparedAlbedo, metallumLegacyTransmission, metallumLegacyTransmissionWeight)\n"
                    + "                        : metallumLegacyTransmission;\n"
                    + "                }\n"
                    + "            } else {\n"
                    + "            metallumPreparedAlbedo = metallumTransmissionV1(\n"
                    + "                    metallumPreparedAlbedo, metallumViewDirection,\n"
                    + "                    metallumDirectNormal, metallumLightingPosition,\n"
                    + "                    metallumSurfaceMaterial);\n"
                    + "            }\n"
                    + "            color.rgb *= metallumSurfaceMaterial.wetAlbedoScale;\n"
                    + "            if (metallumSurfaceMaterial.transmission > 0.0) {\n"
                    + "                if (metallumSurfaceMaterial.kind\n"
                    + "                        == METALLUM_SURFACE_WATER_V1) {\n"
                    + "                    float metallumVanillaWaterLuminance = max(dot(\n"
                    + "                            metallumVanillaAlbedo,\n"
                    + "                            vec3(0.2126, 0.7152, 0.0722)), 0.02);\n"
                    + "                    float metallumRefractedWaterLuminance = dot(\n"
                    + "                            max(metallumPreparedAlbedo, vec3(0.0)),\n"
                    + "                            vec3(0.2126, 0.7152, 0.0722));\n"
                    + "                    float metallumWaterRefractionGain = clamp(\n"
                    + "                            metallumRefractedWaterLuminance\n"
                    + "                            / metallumVanillaWaterLuminance, 0.90, 1.10);\n"
                    + "                    color.rgb *= mix(\n"
                    + "                            1.0, metallumWaterRefractionGain,\n"
                    + "                            metallumWaterStyleProfileV1().refractionStrength);\n"
                    + "                    metallumPreparedAlbedo = metallumVanillaAlbedo;\n"
                    + "                } else {\n"
                    + "                    color.rgb = mix(color.rgb, metallumPreparedAlbedo,\n"
                    + "                            metallumSurfaceMaterial.transmission * 0.62);\n"
                    + "                }\n"
                    + "            }\n"
                    + "            float metallumDiffuseWeight =\n"
                    + "                    (1.0 - metallumSurfaceMaterial.metalness * 0.52)\n"
                    + "                    * (1.0 - metallumSurfaceMaterial.transmission);\n"
                    + "            metallumPreparedAlbedo *= metallumDiffuseWeight;\n"
                    + "            vec3 metallumIceBase = color.rgb;\n"
                    + "            color.rgb += metallumMaterialOpticsWeight\n"
                    + "                    * metallumEvaluateMaterialEnvironmentV1(\n"
                    + "                    metallumLightingPosition, metallumDirectNormal,\n"
                    + "                    metallumVanillaAlbedo, metallumSkyVisibility,\n"
                    + "                    metallumSurfaceMaterial);\n"
                    + "            color.rgb += metallumMaterialOpticsWeight\n"
                    + "                    * metallumEvaluateClusteredMaterialSpecularV1(\n"
                    + "                    metallumLightingPosition, metallumDirectNormal,\n"
                    + "                    metallumVanillaAlbedo, metallumSurfaceMaterial);\n"
                    + "            if (metallumIceMaterialV1(metallumMaterial)) {\n"
                    + "                vec3 highlight = color.rgb - metallumIceBase;\n"
                    + "                float peak = max(highlight.r, max(highlight.g, highlight.b));\n"
                    + "                color.rgb = metallumIceBase + highlight / max(1.0, peak / 0.12);\n"
                    + "            }\n"
                    + "        }\n"
                    + "    }\n"
                    + SODIUM_ENVIRONMENT_ACCUMULATION
                    + "    color.rgb += metallumEvaluateClusteredDirectV1(\n"
                    + "            metallumLightingPosition, metallumDirectNormal,\n"
                    + "            metallumPreparedAlbedo);\n"
                    + SODIUM_FOG_ANCHOR;
    private static final String SODIUM_DIRECT_BLOCK_REFL =
            SODIUM_DIRECT_BLOCK.replace(
                    SODIUM_ENVIRONMENT_ACCUMULATION,
                    SODIUM_ENVIRONMENT_ACCUMULATION_REFL
            ).replace(
                    "            metallumL8ReactiveWeight = metallumSurfaceMaterial.reactiveWeight;\n",
                    "            metallumL8ReactiveWeight = metallumSurfaceMaterial.reactiveWeight;\n"
                            + "            float metallumReflectionBodyEnergy = 1.0;\n"
                            + "            vec3 metallumCoarseEnvironmentFresnel = vec3(0.0);\n"
                            + "            float metallumCoarseDirectionalResponse = 0.0;\n"
            ).replace(
                    "            vec3 metallumVanillaAlbedo = metallumPreparedAlbedo;\n",
                    "            {\n"
                            + "                vec3 metallumCoarseF0 = metallumMaterialF0V1(\n"
                            + "                        metallumSurfaceMaterial, metallumPreparedAlbedo);\n"
                            + "                float metallumCoarseNoV = clamp(dot(\n"
                            + "                        metallumDirectNormal, metallumViewDirection),\n"
                            + "                        0.0, 1.0);\n"
                            + "                float metallumCoarseEnvironmentRoughness = max(\n"
                            + "                        metallumSurfaceMaterial.roughness, clamp(\n"
                            + "                        metallumCoarseReflectionDirection.w, 0.0, 1.0));\n"
                            + "                metallumCoarseEnvironmentFresnel =\n"
                            + "                        metallumSchlickEnvironmentFresnelV1(\n"
                            + "                        metallumCoarseF0, metallumCoarseNoV,\n"
                            + "                        metallumCoarseEnvironmentRoughness);\n"
                            + "                metallumCoarseDirectionalResponse =\n"
                            + "                        metallumCoarseReflectionDirectionalResponseV1(\n"
                            + "                        metallumViewDirection, metallumDirectNormal,\n"
                            + "                        metallumCoarseReflectionDirection);\n"
                            + "                float metallumCoarseWeight =\n"
                            + "                        metallumCoarseReflectionWeightV1(\n"
                            + "                        metallumCoarseReflection,\n"
                            + "                        metallumCoarseDirectionalResponse,\n"
                            + "                        metallumSurfaceMaterial.kind);\n"
                            + "                metallumCoarseEnvironmentFresnel =\n"
                            + "                        metallumWaterWorldReflectionFresnelV1(\n"
                            + "                        metallumCoarseEnvironmentFresnel,\n"
                            + "                        metallumCoarseNoV, metallumCoarseWeight,\n"
                            + "                        metallumSurfaceMaterial.kind);\n"
                            + "                if (metallumSurfaceMaterial.kind\n"
                            + "                        == METALLUM_SURFACE_WATER_V1\n"
                            + "                        && metallumCoarseWeight > 0.0) {\n"
                            + "                    float metallumSurfaceFresnel = clamp(max(\n"
                            + "                            metallumCoarseEnvironmentFresnel.r, max(\n"
                            + "                            metallumCoarseEnvironmentFresnel.g,\n"
                            + "                            metallumCoarseEnvironmentFresnel.b)),\n"
                            + "                            0.0, 1.0);\n"
                            + "                    metallumReflectionBodyEnergy = 1.0\n"
                            + "                            - metallumSurfaceFresnel\n"
                            + "                            * metallumCoarseWeight\n"
                            + "                            * metallumWaterStyleProfileV1()\n"
                            + "                                    .reflectionBodyStrength;\n"
                            + "                    color.rgb *= metallumReflectionBodyEnergy;\n"
                            + "                    color.a = clamp(1.0 - (1.0 - color.a)\n"
                            + "                            * metallumReflectionBodyEnergy, 0.0, 1.0);\n"
                            + "                }\n"
                            + "            }\n"
                            + "            vec3 metallumVanillaAlbedo = metallumPreparedAlbedo;\n"
            ).replace(
                    "            float metallumDiffuseWeight =\n",
                    "            metallumPreparedAlbedo *= metallumReflectionBodyEnergy;\n"
                            + "            float metallumDiffuseWeight =\n"
            ).replace(
                    "                    * metallumEvaluateMaterialEnvironmentV1(\n"
                            + "                    metallumLightingPosition, metallumDirectNormal,\n"
                            + "                    metallumVanillaAlbedo, metallumSkyVisibility,\n"
                            + "                    metallumSurfaceMaterial);\n",
                    "                    * metallumEvaluateMaterialEnvironmentWithCoarseReflectionV1(\n"
                            + "                    metallumLightingPosition, metallumDirectNormal,\n"
                            + "                    metallumVanillaAlbedo, metallumSkyVisibility,\n"
                            + "                    metallumSurfaceMaterial, metallumCoarseReflection,\n"
                            + "                    metallumCoarseReflectionDirection,\n"
                            + "                    metallumCoarseEnvironmentFresnel,\n"
                            + "                    metallumCoarseDirectionalResponse);\n"
            ).replace(
                    SODIUM_FOG_ANCHOR,
                    "    if (metallumVoxelReflectionReceiver && metallumReflectionContributionOnly) {\n"
                            + "        color.rgb = metallumReflectionDiagnostic;\n"
                            + "        color.a = 1.0;\n"
                            + "    }\n"
                            + SODIUM_FOG_ANCHOR
            );

    private static final String ENTITY_VERTEX_DECLARATION =
            "out vec2 texCoord0;\nout vec3 metallumLightingPosition;\n"
                    + "out vec3 metallumLightingNormal;\n"
                    + "out vec4 metallumLightingTint;\n"
                    + "out float metallumSkyVisibility;\n// " + MARKER;
    // Direct shading consumes only tint.rgb. Carry the first block-light level
    // in the spare lane without changing the vanilla alpha or adding a varying.
    private static final String ENTITY_VERTEX_ASSIGNMENT =
            "    vec4 metallumViewPosition = ModelViewMat * vec4(Position, 1.0);\n"
                    + "    gl_Position = ProjMat * metallumViewPosition;\n"
                    + "    metallumLightingPosition = metallumViewPosition.xyz;\n"
                    + "    metallumLightingNormal = mat3(ModelViewMat) * Normal;\n"
                    + "    metallumLightingTint = metallumMaterialDecodeColor(Color);\n"
                    + "    metallumLightingTint.a = clamp(float(UV2.x) / 16.0, 0.0, 1.0);";
    private static final String ENTITY_MATERIAL_LIGHTMAP =
            "    lightMapColor = metallumMaterialDecodeLegacyLightmap("
                    + "sample_lightmap(Sampler2, UV2));";
    private static final String ENTITY_ADVANCED_SKY_LIGHTMAP =
            "    metallumSkyVisibility = clamp((float(UV2.y) - 8.0) / 240.0, 0.0, 1.0);\n"
                    + "    lightMapColor = metallumMaterialDecodeLegacyLightmap("
                    + "sample_lightmap(Sampler2, ivec2(0, 0)));";
    private static final String ENTITY_FRAGMENT_INPUT =
            "in vec2 texCoord0;\nin vec3 metallumLightingPosition;\n"
                    + "in vec3 metallumLightingNormal;\nin vec4 metallumLightingTint;\n"
                    + "in float metallumSkyVisibility;\n"
                    + "#define METALLUM_ENTITY_RECEIVER_V1\n";
    private static final String ENTITY_COLOR_ANCHOR =
            "    color *= faceVertexColor * metallumMaterialDecodeColor(ColorModulator);";
    private static final String ENTITY_DIRECT_ALBEDO =
            "    vec3 metallumDirectAlbedo = max(\n"
                    + "            color.rgb * metallumLightingTint.rgb\n"
                    + "                    * metallumMaterialDecodeColor(ColorModulator).rgb,\n"
                    + "            vec3(0.0));\n"
                    + ENTITY_COLOR_ANCHOR;
    private static final String ENTITY_OVERLAY_ANCHOR =
            "#ifndef NO_OVERLAY\n"
                    + "    color.rgb = mix(overlayColor.rgb, color.rgb, overlayColor.a);\n"
                    + "#endif";
    private static final String ENTITY_OVERLAY_WITH_DIRECT_ALBEDO =
            "#ifndef NO_OVERLAY\n"
                    + "    color.rgb = mix(overlayColor.rgb, color.rgb, overlayColor.a);\n"
                    + "    metallumDirectAlbedo = mix(\n"
                    + "            overlayColor.rgb, metallumDirectAlbedo, overlayColor.a);\n"
                    + "#endif";
    private static final String ENTITY_FOG_ANCHOR =
            "    fragColor = apply_fog(color, sphericalVertexDistance, "
                    + "cylindricalVertexDistance, FogEnvironmentalStart, FogEnvironmentalEnd, "
                    + "FogRenderDistanceStart, FogRenderDistanceEnd, "
                    + "metallumMaterialDecodeColor(FogColor));";
    private static final String ENTITY_CLUSTERED_DIRECT_ACCUMULATION =
            "    color.rgb += metallumEvaluateClusteredDirectV1(\n"
                    + "            metallumLightingPosition, metallumDirectNormal,\n"
                    + "            metallumPreparedAlbedo);\n";
    private static final String ENTITY_DIRECT_BLOCK =
            "    vec3 metallumEntityNormal = gl_FrontFacing\n"
                    + "            ? metallumLightingNormal\n"
                    + "            : -metallumLightingNormal;\n"
                    + "    vec3 metallumDirectNormal = metallumSafeNormalV1(\n"
                    + "            metallumEntityNormal);\n"
                    + "    vec3 metallumPreparedAlbedo = max(metallumDirectAlbedo, vec3(0.0));\n"
                    + "    color.rgb += metallumEvaluateEnvironmentV1(\n"
                    + "            metallumLightingPosition, metallumDirectNormal,\n"
                    + "            metallumDirectNormal,\n"
                    + "            metallumPreparedAlbedo, metallumSkyVisibility,\n"
                    + "            0u, 1.0);\n"
                    + "    color.rgb += metallumEvaluateClusteredDirectV1(\n"
                    + "            metallumLightingPosition, metallumDirectNormal,\n"
                    + "            metallumPreparedAlbedo);\n"
                    + ENTITY_FOG_ANCHOR;

    private static final String END_PORTAL_VERTEX_DECLARATION =
            "out vec4 texProj0;\nout vec3 metallumLightingPosition;\n// " + MARKER;
    private static final String END_PORTAL_VERTEX_ASSIGNMENT =
            "    vec4 metallumViewPosition = ModelViewMat * vec4(Position, 1.0);\n"
                    + "    gl_Position = ProjMat * metallumViewPosition;\n"
                    + "    metallumLightingPosition = metallumViewPosition.xyz;";
    private static final String END_PORTAL_FRAGMENT_INPUT =
            "in vec4 texProj0;\nin vec3 metallumLightingPosition;";
    private static final String END_PORTAL_FOG_ANCHOR =
            "    fragColor = apply_fog(vec4(color, 1.0), sphericalVertexDistance, "
                    + "cylindricalVertexDistance, FogEnvironmentalStart, FogEnvironmentalEnd, "
                    + "FogRenderDistanceStart, FogRenderDistanceEnd, "
                    + "metallumMaterialDecodeColor(FogColor));";
    private static final String END_PORTAL_CLUSTERED_DIRECT_ACCUMULATION =
            "    color += metallumEvaluateClusteredDirectV1(\n"
                    + "            metallumLightingPosition, metallumDirectNormal,\n"
                    + "            metallumPreparedAlbedo);\n";
    private static final String END_PORTAL_DIRECT_BLOCK =
            "    vec3 metallumPortalDerivativeNormal = cross(\n"
                    + "            dFdx(metallumLightingPosition),\n"
                    + "            dFdy(metallumLightingPosition));\n"
                    + "    if (!gl_FrontFacing) {\n"
                    + "        metallumPortalDerivativeNormal = -metallumPortalDerivativeNormal;\n"
                    + "    }\n"
                    + "    vec3 metallumDirectNormal = metallumSafeNormalV1(\n"
                    + "            metallumPortalDerivativeNormal);\n"
                    + "    // End-portal geometry carries neither vanilla UV2 lightmap data nor a\n"
                    + "    // conventional albedo. Preserve its procedural color as the base effect,\n"
                    + "    // but use this restrained receiver tint for incident world lighting.\n"
                    + "    const vec3 metallumEndPortalReceiverAlbedo = vec3(0.18, 0.28, 0.30);\n"
                    + "    vec3 metallumPreparedAlbedo = max(\n"
                    + "            color, metallumEndPortalReceiverAlbedo);\n"
                    + "    color += metallumEvaluateEnvironmentV1(\n"
                    + "            metallumLightingPosition, metallumDirectNormal, metallumDirectNormal,\n"
                    + "            metallumPreparedAlbedo, 1.0,\n"
                    + "            0u, 1.0);\n"
                    + "    color += metallumEvaluateClusteredDirectV1(\n"
                    + "            metallumLightingPosition, metallumDirectNormal,\n"
                    + "            metallumPreparedAlbedo);\n"
                    + END_PORTAL_FOG_ANCHOR;

    private AdvancedDirectLightingShaderPatcher() {
    }
    public static Result patch(
            final String namespace,
            final String path,
            final MetallumMaterialShaderPatcher.Stage stage,
            final LightingModel lightingModel,
            final String materialSource
    ) {
        return patch(
                namespace,
                path,
                stage,
                lightingModel,
                materialSource,
                TerrainEnvironmentSpecialization.FULL
        );
    }

    public static Result patch(
            final String namespace,
            final String path,
            final MetallumMaterialShaderPatcher.Stage stage,
            final LightingModel lightingModel,
            final String materialSource,
            final TerrainEnvironmentSpecialization specialization
    ) {
        return patch(namespace, path, stage, lightingModel, materialSource, specialization, false);
    }

    public static Result patch(
            final String namespace,
            final String path,
            final MetallumMaterialShaderPatcher.Stage stage,
            final LightingModel lightingModel,
            final String materialSource,
            final TerrainEnvironmentSpecialization specialization,
            final boolean vertexReflection
    ) {
        return patchForPipeline(namespace, path, stage, lightingModel, materialSource, specialization,
                vertexReflection, false);
    }

    public static Result patchForPipeline(
            final String namespace,
            final String path,
            final MetallumMaterialShaderPatcher.Stage stage,
            final LightingModel lightingModel,
            final String materialSource,
            final TerrainEnvironmentSpecialization specialization,
            final boolean vertexReflection,
            final boolean requestHalfDiffuse
    ) {
        return patch(namespace, path, stage, lightingModel, materialSource, specialization,
                vertexReflection, AdaptiveLocalLighting.shadowsRequested(),
                DenseStaticReceiverSwitch.REQUESTED, requestHalfDiffuse);
    }

    static Result patch(
            final String namespace,
            final String path,
            final MetallumMaterialShaderPatcher.Stage stage,
            final LightingModel lightingModel,
            final String materialSource,
            final TerrainEnvironmentSpecialization specialization,
            final boolean vertexReflection,
            final boolean requestAdaptiveLocalShadows
    ) {
        return patch(namespace, path, stage, lightingModel, materialSource, specialization,
                vertexReflection, requestAdaptiveLocalShadows, false);
    }

    static Result patch(
            final String namespace,
            final String path,
            final MetallumMaterialShaderPatcher.Stage stage,
            final LightingModel lightingModel,
            final String materialSource,
            final TerrainEnvironmentSpecialization specialization,
            final boolean vertexReflection,
            final boolean requestAdaptiveLocalShadows,
            final boolean requestDenseStaticReceiver
    ) {
        return patch(namespace, path, stage, lightingModel, materialSource, specialization, vertexReflection,
                requestAdaptiveLocalShadows, requestDenseStaticReceiver, false);
    }

    static Result patch(
            final String namespace,
            final String path,
            final MetallumMaterialShaderPatcher.Stage stage,
            final LightingModel lightingModel,
            final String materialSource,
            final TerrainEnvironmentSpecialization specialization,
            final boolean vertexReflection,
            final boolean requestAdaptiveLocalShadows,
            final boolean requestDenseStaticReceiver,
            final boolean requestHalfDiffuse
    ) {
        boolean adaptiveLocalShadows = requestAdaptiveLocalShadows
                && specialization == TerrainEnvironmentSpecialization.FULL;
        boolean denseStaticReceiver = adaptiveLocalShadows && requestDenseStaticReceiver
                && !vertexReflection && isSodiumTerrain(namespace, path);
        boolean halfDiffuse = requestHalfDiffuse
                && stage == MetallumMaterialShaderPatcher.Stage.FRAGMENT
                && isSodiumTerrain(namespace, path);
        if (materialSource == null) {
            return Result.failure(null, "shader source is missing");
        }
        if (lightingModel == null) {
            return Result.failure(materialSource, "lighting model is missing");
        }
        if (lightingModel == LightingModel.VANILLA) {
            if (materialSource.contains(MARKER)) {
                return Result.failure(
                        materialSource,
                        "Vanilla lighting cannot reuse an Advanced shader source"
                );
            }
            return Result.success(materialSource);
        }
        if (stage == null) {
            return Result.failure(materialSource, "shader stage is missing");
        }
        if (!isSupportedTarget(namespace, path)) {
            return Result.failure(
                    materialSource,
                    "no Advanced direct-light adapter for shader " + namespace + ':' + path + ' ' + stage
            );
        }
        if (!MetallumMaterialShaderPatcher.isPatched(materialSource)) {
            return Result.failure(
                    materialSource,
                    "Advanced lighting requires an already-patched METALLUM material source"
            );
        }
        if (materialSource.contains(MARKER)) {
            return validateAlreadyPatched(
                    namespace,
                    path,
                    stage,
                    materialSource,
                    vertexReflection,
                    adaptiveLocalShadows,
                    denseStaticReceiver,
                    halfDiffuse
            );
        }
        String collision = helperCollision(materialSource);
        if (collision != null) {
            return Result.failure(materialSource, "shader collides with Advanced helper " + collision);
        }
        if (stage == MetallumMaterialShaderPatcher.Stage.FRAGMENT) {
            int occupiedSlot = occupiedAdvancedSlot(
                    materialSource,
                    isSodiumTerrain(namespace, path)
            );
            if (occupiedSlot == MALFORMED_SLOT) {
                return Result.failure(materialSource, "fragment has a malformed explicit buffer binding");
            }
            if (occupiedSlot >= 0) {
                return Result.failure(
                        materialSource,
                        "fragment buffer slot " + occupiedSlot + " is already occupied"
                );
            }
        }

        if (isSodiumTerrain(namespace, path)) {
            return patchSodium(
                    stage,
                    materialSource,
                    specialization,
                    vertexReflection,
                    adaptiveLocalShadows,
                    denseStaticReceiver,
                    halfDiffuse
            );
        }
        if (isEntity(namespace, path)) {
            return patchEntity(stage, materialSource);
        }
        return patchEndPortal(stage, materialSource);
    }

    public static boolean isPatched(final String source) {
        return source != null && source.contains(MARKER);
    }

    public static List<ShaderKey> requiredTargets() {
        return REQUIRED_TARGETS;
    }

    public static boolean isExternalShadowSampler(final String name) {
        return EXTERNAL_SHADOW_SAMPLERS.contains(name);
    }

    /** Number of external L4/cloud samplers that Advanced receiver variants must strip. */
    public static int externalShadowSamplerCount() {
        return 5;
    }

    public static int totalExternalSamplerCount() {
        return EXTERNAL_SHADOW_SAMPLERS.size();
    }

    public static int externalShadowSamplerSlot(final String name) {
        if (SHADOW_SAMPLER_0.equals(name)) {
            return EnvironmentShadowBindingAbi.SHADOW_TEXTURE_0_SLOT;
        }
        if (SHADOW_SAMPLER_1.equals(name)) {
            return EnvironmentShadowBindingAbi.SHADOW_TEXTURE_1_SLOT;
        }
        if (SHADOW_SAMPLER_2.equals(name)) {
            return EnvironmentShadowBindingAbi.SHADOW_TEXTURE_2_SLOT;
        }
        if (CLOUD_SAMPLER.equals(name)) {
            return CloudShadowBindingAbi.TEXTURE_SLOT;
        }
        if (PLANAR_REFLECTION_SAMPLER.equals(name)) {
            return PlanarReflectionBindingAbi.TEXTURE_SLOT;
        }
        if (REFLECTION_DEPTH_SAMPLER.equals(name)) {
            return REFLECTION_DEPTH_SLOT;
        }
        throw new IllegalArgumentException("Not an L4 shadow, cloud, or reflection sampler: " + name);
    }

    /**
     * Source-only coverage gate for resource reload. Successful pipeline/PSO creation remains a
     * separate admission condition because this method deliberately performs no GPU work.
     */
    public static Preflight preflight(final Map<ShaderKey, String> originalSources) {
        return preflight(originalSources, false);
    }

    static Preflight preflight(final Map<ShaderKey, String> originalSources, final boolean nativeSodiumTerrain) {
        if (originalSources == null) {
            return Preflight.rejected("Advanced shader source map is missing");
        }
        for (ShaderKey key : REQUIRED_TARGETS) {
            if (nativeSodiumTerrain && isSodiumTerrain(key.namespace(), key.path())) {
                continue;
            }
            String original = originalSources.get(key);
            if (original == null) {
                return Preflight.rejected("missing Advanced shader source " + key);
            }
            MetallumMaterialShaderPatcher.Result material = MetallumMaterialShaderPatcher.patch(
                    key.namespace(), key.path(), key.stage(), original
            );
            if (!material.success()) {
                return Preflight.rejected(
                        "METALLUM material adapter rejected " + key + ": "
                                + material.failureReason()
                );
            }
            Result advanced = patch(
                    key.namespace(), key.path(), key.stage(), LightingModel.ADVANCED,
                    material.source(),
                    TerrainEnvironmentSpecialization.FULL
            );
            if (!advanced.success()) {
                return Preflight.rejected(
                        "Advanced direct-light adapter rejected " + key + ": "
                                + advanced.failureReason()
                );
            }
        }
        return Preflight.admitted();
    }

    public static boolean waterTextureWarpEnabled() {
        return Boolean.parseBoolean(System.getProperty("metallum.geometryReflection.waterTextureWarp", "true"));
    }

    private static String sodiumTerrainOptics(String directBlock) {
        if (!waterTextureWarpEnabled()) {
            directBlock = directBlock.replace(
                    "vec3 warped = metallumWaterTextureSampleV1(warpedUv.xy, metallumWaterUvDx, metallumWaterUvDy).rgb;",
                    "vec3 warped = metallumSample.rgb;");
        }
        directBlock = com.metallum.client.lighting.reflection.geometry.GeometryReflectionShader.redirectCalls(directBlock);
        directBlock = WaterSkyReflectionShader.redirectSsrCall(directBlock);
        directBlock = directBlock.replace(SODIUM_ENVIRONMENT_ACCUMULATION, """
                    vec3 metallumEnvironmentDiffuse = metallumEvaluateEnvironmentV1(
                            metallumLightingPosition, metallumDirectNormal,
                            metallumPlantCarrier == 7u ? normalize(metallumEnvironment.worldUpAndMedium.xyz) : metallumDirectNormal,
                            metallumPreparedAlbedo, metallumSkyVisibility,
                            metallumMaterial, metallumTintColor.a);
                    #ifdef METALLUM_SHARED_WATER_OPTICS
                    if (metallumWaterTop) {
                        metallumEnvironmentDiffuse = metallumWaterLowLightV2(
                                metallumEnvironmentDiffuse, metallumSkyVisibility);
                    }
                    #endif
                    color.rgb += metallumEnvironmentDiffuse;
                """);
        return directBlock.replace(SODIUM_FOG_ANCHOR, SODIUM_FOG_ANCHOR + SODIUM_WATER_REFRACTION);
    }

    private static Result patchSodium(
            final MetallumMaterialShaderPatcher.Stage stage,
            final String source,
            final TerrainEnvironmentSpecialization specialization,
            final boolean vertexReflection,
            final boolean adaptiveLocalShadows,
            final boolean denseStaticReceiver,
            final boolean halfDiffuse
    ) {
        if (stage == MetallumMaterialShaderPatcher.Stage.VERTEX) {
            String working = source;
            if (vertexReflection) {
                working = installStorageBufferVersion(working);
                if (working == null) {
                    return Result.failure(source, "Sodium vertex has no unique GLSL version directive");
                }
            }
            String patched = replaceExactlyOnce(
                    working,
                    "out vec2 v_TexCoord;",
                    vertexReflection ? SODIUM_VERTEX_DECLARATION_REFL : SODIUM_VERTEX_DECLARATION
            );
            patched = replaceExactlyOnce(
                    patched,
                    "    vec3 position = _vert_position + translation;",
                    vertexReflection ? sodiumVertexAssignmentReflection() : SODIUM_VERTEX_ASSIGNMENT
            );
            patched = replaceExactlyOnce(
                    patched,
                    SODIUM_MATERIAL_LIGHTMAP,
                    SODIUM_ADVANCED_SKY_LIGHTMAP
            );
            if (denseStaticReceiver) {
                String markerComment = "// " + MARKER;
                patched = replaceExactlyOnce(patched, markerComment,
                        markerComment + "\nout float " + DENSE_STATIC_BLOCK_LIGHT + ";");
                patched = replaceExactlyOnce(patched, SODIUM_ADVANCED_SKY_LIGHTMAP,
                        SODIUM_ADVANCED_SKY_LIGHTMAP + "\n    " + DENSE_STATIC_BLOCK_LIGHT
                                + " = clamp((_vert_tex_light_coord.x * 256.0 - 8.0) / 240.0, 0.0, 1.0);");
            }
            if (patched == null
                    || !patched.contains("out vec3 metallumLightingPosition;")
                    || !patched.contains("metallumLightingPosition = (u_ModelViewMatrix")
                    || !patched.contains(SODIUM_ADVANCED_SKY_LIGHTMAP)) {
                return Result.failure(source, "Sodium Advanced vertex anchors changed");
            }
            return Result.success(patched);
        }

        String withStorageBuffers = installStorageBufferVersion(source);
        if (withStorageBuffers == null) {
            return Result.failure(source, "Sodium fragment has no unique GLSL version directive");
        }
        String patched = replaceExactlyOnce(
                withStorageBuffers,
                "in vec2 v_TexCoord;",
                vertexReflection ? SODIUM_FRAGMENT_INPUT_REFL : SODIUM_FRAGMENT_INPUT
        );
        patched = installFragmentAbi(
                patched,
                true,
                specialization,
                vertexReflection,
                adaptiveLocalShadows,
                denseStaticReceiver,
                halfDiffuse
        );
        String directBlock = vertexReflection
                ? SODIUM_DIRECT_BLOCK_REFL
                : directBlockForCurrentDiagnostic(
                        SODIUM_DIRECT_BLOCK,
                        SODIUM_CLUSTERED_DIRECT_ACCUMULATION
                );
        directBlock = sodiumTerrainOptics(halfDiffuseMain(directBlock, halfDiffuse));
        patched = replaceExactlyOnce(patched, SODIUM_FOG_ANCHOR, directBlock);
        if (patched != null && patched.contains("color.rgb = max(color.rgb, metallumAuthoredRadiance);")) {
            patched = replaceExactlyOnce(
                    patched,
                    "color.rgb = max(color.rgb, metallumAuthoredRadiance);",
                    "color.rgb = max(color.rgb, metallumAuthoredRadiance * metallumStyleEmissiveScaleV1());"
            );
        }
        if (patched == null
                || !patched.contains("dFdx(metallumLightingPosition)")
                || !patched.contains("dFdy(metallumLightingPosition)")
                || !patched.contains(directBlock)) {
            return Result.failure(source, "Sodium Advanced fragment anchors changed");
        }
        int main = patched.indexOf("void main(");
        if (main < 0) return Result.failure(source, "Sodium water fragment main missing");
        patched = patched.substring(0, main) + WaterSurfaceTextureShader.HELPERS
                + GeometryWaterRefractionShader.helpers() + patched.substring(main);
        patched = com.metallum.client.lighting.reflection.geometry.GeometryReflectionShader.install(patched);
        return Result.success(patched);
    }

    private static Result patchEntity(
            final MetallumMaterialShaderPatcher.Stage stage,
            final String source
    ) {
        if (stage == MetallumMaterialShaderPatcher.Stage.VERTEX) {
            String patched = replaceExactlyOnce(
                    source,
                    "out vec2 texCoord0;",
                    ENTITY_VERTEX_DECLARATION
            );
            patched = replaceExactlyOnce(
                    patched,
                    "    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);",
                    ENTITY_VERTEX_ASSIGNMENT
            );
            patched = replaceExactlyOnce(
                    patched,
                    ENTITY_MATERIAL_LIGHTMAP,
                    ENTITY_ADVANCED_SKY_LIGHTMAP
            );
            if (patched == null
                    || !patched.contains("out vec3 metallumLightingNormal;")
                    || !patched.contains("metallumLightingNormal = mat3(ModelViewMat) * Normal;")
                    || !patched.contains(ENTITY_VERTEX_ASSIGNMENT)
                    || !patched.contains(ENTITY_ADVANCED_SKY_LIGHTMAP)) {
                return Result.failure(source, "entity Advanced vertex anchors changed");
            }
            return Result.success(patched);
        }

        String withStorageBuffers = installStorageBufferVersion(source);
        if (withStorageBuffers == null) {
            return Result.failure(source, "entity fragment has no unique GLSL version directive");
        }
        String patched = replaceExactlyOnce(
                withStorageBuffers,
                "in vec2 texCoord0;",
                ENTITY_FRAGMENT_INPUT
        );
        patched = installFragmentAbi(
                patched,
                false,
                TerrainEnvironmentSpecialization.FULL,
                false,
                false,
                false,
                false
        );
        patched = replaceExactlyOnce(patched, ENTITY_COLOR_ANCHOR, ENTITY_DIRECT_ALBEDO);
        patched = replaceExactlyOnce(
                patched,
                ENTITY_OVERLAY_ANCHOR,
                ENTITY_OVERLAY_WITH_DIRECT_ALBEDO
        );
        String directBlock = directBlockForCurrentDiagnostic(
                ENTITY_DIRECT_BLOCK,
                ENTITY_CLUSTERED_DIRECT_ACCUMULATION
        );
        patched = replaceExactlyOnce(patched, ENTITY_FOG_ANCHOR, directBlock);
        if (patched == null
                || !patched.contains("? metallumLightingNormal")
                || !patched.contains(ENTITY_DIRECT_ALBEDO)
                || !patched.contains(directBlock)) {
            return Result.failure(source, "entity Advanced fragment anchors changed");
        }
        return Result.success(patched);
    }

    private static Result patchEndPortal(
            final MetallumMaterialShaderPatcher.Stage stage,
            final String source
    ) {
        if (stage == MetallumMaterialShaderPatcher.Stage.VERTEX) {
            String patched = replaceExactlyOnce(
                    source,
                    "out vec4 texProj0;",
                    END_PORTAL_VERTEX_DECLARATION
            );
            patched = replaceExactlyOnce(
                    patched,
                    "    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);",
                    END_PORTAL_VERTEX_ASSIGNMENT
            );
            if (patched == null
                    || !patched.contains("out vec3 metallumLightingPosition;")
                    || !patched.contains("metallumLightingPosition = metallumViewPosition.xyz;")) {
                return Result.failure(source, "end portal Advanced vertex anchors changed");
            }
            return Result.success(patched);
        }

        String withStorageBuffers = installStorageBufferVersion(source);
        if (withStorageBuffers == null) {
            return Result.failure(source, "end portal fragment has no unique GLSL version directive");
        }
        String patched = replaceExactlyOnce(
                withStorageBuffers,
                "in vec4 texProj0;",
                END_PORTAL_FRAGMENT_INPUT
        );
        patched = installFragmentAbi(
                patched,
                false,
                TerrainEnvironmentSpecialization.FULL,
                false,
                false,
                false,
                false
        );
        String directBlock = directBlockForCurrentDiagnostic(
                END_PORTAL_DIRECT_BLOCK,
                END_PORTAL_CLUSTERED_DIRECT_ACCUMULATION
        );
        patched = replaceExactlyOnce(patched, END_PORTAL_FOG_ANCHOR, directBlock);
        if (patched == null
                || !patched.contains("metallumPortalDerivativeNormal")
                || !patched.contains(directBlock)) {
            return Result.failure(source, "end portal Advanced fragment anchors changed");
        }
        return Result.success(patched);
    }

    private static String installFragmentAbi(
            final String source,
            final boolean terrainReceiver,
            final TerrainEnvironmentSpecialization specialization,
            final boolean vertexReflection,
            final boolean adaptiveLocalShadows,
            final boolean denseStaticReceiver,
            final boolean halfDiffuse
    ) {
        if (source == null) {
            return null;
        }
        final String fragmentSource = terrainReceiver && (halfDiffuse || specialization != TerrainEnvironmentSpecialization.AMBIENT_ONLY)
                && !source.contains("GL_EXT_samplerless_texture_functions")
                ? source.replaceFirst("(?m)^#version 430 core$",
                        "#version 430 core\n#extension GL_EXT_samplerless_texture_functions : require")
                : source;
        String helpers = (terrainReceiver && specialization == TerrainEnvironmentSpecialization.AMBIENT_ONLY)
                ? FRAGMENT_ABI_AND_HELPERS_AMBIENT_ONLY
                : FRAGMENT_ABI_AND_HELPERS;
        helpers = fragmentHelpersForCurrentDiagnostic(helpers, adaptiveLocalShadows, halfDiffuse);
        if (denseStaticReceiver) {
            helpers = installDenseStaticReceiver(helpers);
            if (helpers == null) {
                return null;
            }
        }
        if (terrainReceiver && !vertexReflection) {
            if (specialization != TerrainEnvironmentSpecialization.AMBIENT_ONLY) {
                helpers = WaterSkyReflectionShader.installCloudCaptureHelper(
                        helpers, SodiumReflectionShader.helpers());
            }
            helpers = WaterSsrMarchShader.prefix() + WaterSkyReflectionShader.install(helpers);
        }
        if (vertexReflection) {
            if (specialization == TerrainEnvironmentSpecialization.AMBIENT_ONLY) {
                helpers += "\n#define METALLUM_REFLECTION_AMBIENT_ONLY\n";
            } else {
                helpers += "\nlayout(binding = "
                        + PlanarReflectionBindingAbi.CLOUD_CAPTURE_TEXTURE_SLOT
                        + ") uniform texture2D metallumCloudReflectionCaptureV1;\n";
            }
            helpers += SodiumReflectionShader.helpers();
        }
        return replaceExactlyOnce(
                fragmentSource,
                "out vec4 fragColor;",
                "out vec4 fragColor;"
                        + (terrainReceiver
                        ? "\n#define METALLUM_VOXEL_TERRAIN_RECEIVER_V1\n"
                                + (specialization == TerrainEnvironmentSpecialization.AMBIENT_ONLY
                                        ? "#define METALLUM_AMBIENT_ONLY_TERRAIN_V1\n" : "")
                                + (adaptiveLocalShadows ? ADAPTIVE_LOCAL_SHADOWS_DEFINE : "")
                        : "")
                        + helpers
        );
    }

    private static String installDenseStaticReceiver(final String helpers) {
        String evaluatorAnchor = """
                vec3 metallumEvaluateClusteredDirectV1(
                        vec3 viewPosition,
                        vec3 normal,
                        vec3 albedo,
                        float thinSssWeight) {""";
        String receiverAnchor = "                bool hitEntityProxy = false;\n";
        String queryAnchor = """
                                    visibility = metallumVoxelVisibilityV1(
                                            receiverCameraRelative,
                                            receiverWorldRelative,
                                            receiverWorldNormal,
                                            lightCameraRelative,
                                            radius,
                                            shadowRef);
                """.indent(12);
        String source = replaceExactlyOnce(helpers, evaluatorAnchor, DENSE_STATIC_DENSITY_HELPERS + evaluatorAnchor);
        source = replaceExactlyOnce(source, receiverAnchor,
                receiverAnchor + DENSE_STATIC_RECEIVER_WEIGHT.indent(12));
        source = replaceExactlyOnce(source, queryAnchor, DENSE_STATIC_SHADOW_QUERY.indent(12));
        return source == null ? null : "\nin float " + DENSE_STATIC_BLOCK_LIGHT + ";\n" + source;
    }

    private static String fragmentHelpersForCurrentDiagnostic(
            final String productionHelpers,
            final boolean adaptiveLocalShadows,
            final boolean halfDiffuse
    ) {
        String result = productionHelpers;
        if (halfDiffuse) {
            result = Objects.requireNonNull(replaceExactlyOnce(result, "    uint lightMasks[];\n",
                    HALF_DIFFUSE_PROXY_TAIL));
            String cluster = "uint metallumClusterIndexV1(vec3 viewPosition) {";
            result = Objects.requireNonNull(replaceExactlyOnce(result,cluster,
                    HALF_DIFFUSE_HELPERS
                            .replace("HALF_DIFFUSE_PROXY_MAGIC", Integer.toUnsignedString(
                                    com.metallum.client.renderer.LocalVoxelShadowLayout.HALF_DIFFUSE_PROXY_MAGIC) + "u")
                            .replace("HALF_DIFFUSE_DYNAMIC_LIMIT", Integer.toString(
                                    com.metallum.client.renderer.LocalVoxelShadowLayout.HALF_DIFFUSE_PROXY_MAX_LIGHTS) + "u")
                            + cluster));
            String fragCoord = "uvec2(max(gl_FragCoord.xy, vec2(0.0))) / tileSize,";
            result = Objects.requireNonNull(replaceExactlyOnce(result,fragCoord,"""
                    #if defined(METALLUM_VOXEL_TERRAIN_RECEIVER_V1) && defined(METALLUM_HALF_DIFFUSE_CAPTURE_V1)
                                uvec2(gl_FragCoord.xy * vec2(metallumLighting.extentAndClusterCap.xy)
                                        / vec2((metallumLighting.extentAndClusterCap.xy + uvec2(1u))/2u)) / tileSize,
                    #else
                                uvec2(max(gl_FragCoord.xy, vec2(0.0))) / tileSize,
                    #endif
                    """));
            String receiver = "uint evaluated = 0u;";
            result = Objects.requireNonNull(replaceExactlyOnce(result,receiver,HALF_DIFFUSE_RECEIVER + receiver));
            String lightAnchor = """
                                        if (lightIndex >= activeLightCount) {
                                            continue;
                                        }
                    """.stripTrailing();
            int receiverPos = result.indexOf(receiver);
            int first = result.indexOf(lightAnchor, receiverPos);
            int cursor = first + lightAnchor.length();
            if (receiverPos < 0 || first < receiverPos) throw new IllegalStateException("Half diffuse light anchor");
            result = result.substring(0,cursor) + "\n" + """
                    #if defined(METALLUM_VOXEL_TERRAIN_RECEIVER_V1) && defined(METALLUM_HALF_DIFFUSE_CAPTURE_V1)
                    if ((metallumLightBuffer.lights[lightIndex].metadata.w & 2u) == 0u) continue;
                    #endif
                    """ + result.substring(cursor);
            String sourceLoop = """
                    for (uint candidate = 0u; candidate < countLimit; ++candidate) {
                                        uint lightIndex = metallumClusterIndexBuffer.indices[
                                                header.offset + candidate];
                    """.stripTrailing();
            String lowLoop = """
                    #if defined(METALLUM_VOXEL_TERRAIN_RECEIVER_V1) && defined(METALLUM_HALF_DIFFUSE_PASS_V1) && !defined(METALLUM_HALF_DIFFUSE_CAPTURE_V1)
                    #if defined(METALLUM_SPARSE_SOLID_LIVE_V1)
                        for (uint candidate = 0u; candidate < min(halfDynamicCount, metallumHalfDynamicLimitV1); ++candidate) {
                            uint lightIndex = metallumVoxelProxyBuffer.halfDiffuseFrame[5u + candidate];
                            if (!metallumHalfClusterContainsV1(header.offset, countLimit, lightIndex)) continue;
                    #else
                        for (uint candidate = 0u; candidate < halfDynamicCount; ++candidate) {
                            uint lightIndex;
                            if (halfUsesField) {
                                lightIndex=metallumVoxelProxyBuffer.halfDiffuseFrame[5u+candidate];
                                if (!metallumHalfClusterContainsV1(header.offset,countLimit,lightIndex)) continue;
                            } else {
                                lightIndex=metallumClusterIndexBuffer.indices[header.offset+candidate];
                            }
                    #endif
                    #else
                    """
                    + sourceLoop + "\n#endif\n";
            String loopToken = "for (uint candidate = 0u; candidate < countLimit; ++candidate) {";
            int loopStart = result.indexOf(loopToken, result.indexOf(receiver));
            int lookupStart = result.indexOf("uint lightIndex = metallumClusterIndexBuffer.indices[", loopStart);
            int lookupEnd = result.indexOf(";", lookupStart) + 1;
            if (loopStart<0 || lookupStart<0 || lookupEnd<=lookupStart) throw new IllegalStateException("Half diffuse residual anchors changed");
            String originalLoop=result.substring(loopStart,lookupEnd);
            lowLoop=lowLoop.replace(sourceLoop,originalLoop);
            result=result.substring(0,loopStart)+"\n"+lowLoop+result.substring(lookupEnd);

            String backSssCheck = """
                    if (thinSssWeight > 0.0 && signedNdotL < 0.0
                            && localShadowContractValid && !partialReceiverSurface) {
                        backNdotL = -signedNdotL;
                        evaluateBackSss = true;
                    }
                    if (nDotL == 0.0 && !evaluateBackSss) {
                        continue;
                    }
                    """.stripTrailing().indent(20).stripTrailing();
            result = Objects.requireNonNull(replaceExactlyOnce(result, backSssCheck, """
                    #if defined(METALLUM_VOXEL_TERRAIN_RECEIVER_V1) && defined(METALLUM_HALF_DIFFUSE_CAPTURE_V1)
                                        if (nDotL == 0.0) {
                                            continue;
                                        }
                    #else
                    """ + backSssCheck + "\n#endif"));

            String shadowEvalBlock = """
                    if (evaluateBackSss) {
                        if (!any(greaterThan(radiance, vec3(0.0)))) {
                            continue;
                        }
                        // Reject approximate, stale and in-flight pages before paying for
                        // proxy or cached-visibility work on a back-facing candidate.
                        shadowRef = metallumVoxelShadowRefBuffer.refs[lightIndex];
                        if (shadowRef.x != 1u) {
                            continue;
                        }
                        shadowPageUsable = true;
                    }
                    bool evaluateShadow = localShadowContractValid && !partialReceiverSurface
                            && (nDotL > 0.0 || evaluateBackSss)
                            && any(greaterThan(radiance, vec3(0.0)));
                    """.stripTrailing().indent(20).stripTrailing();
            result = Objects.requireNonNull(replaceExactlyOnce(result, shadowEvalBlock, """
                    #if defined(METALLUM_VOXEL_TERRAIN_RECEIVER_V1) && defined(METALLUM_HALF_DIFFUSE_CAPTURE_V1)
                                        bool evaluateShadow = any(greaterThan(radiance, vec3(0.0)));
                    #else
                    """ + shadowEvalBlock + "\n#endif"));

            String sssCombine = """
                    float localSssWeight = shadowPageUsable
                            ? clamp(thinSssWeight, 0.0, 3.0) : 0.0;
                    // Keep front lighting intact and add only the bounded SSS back-light lobe.
                    float diffuseNdotL = max(nDotL, localSssWeight * backNdotL);
                    """.stripTrailing().indent(20).stripTrailing();
            result = Objects.requireNonNull(replaceExactlyOnce(result, sssCombine, """
                    #if defined(METALLUM_VOXEL_TERRAIN_RECEIVER_V1) && defined(METALLUM_HALF_DIFFUSE_CAPTURE_V1)
                                        float diffuseNdotL = nDotL;
                    #else
                    """ + sssCombine + "\n#endif"));
        }
        if (adaptiveLocalShadows) {
            String receiverAnchor = "                vec3 direct = vec3(0.0);";
            String candidateAnchor = "                    vec3 visibility = vec3(1.0);\n"
                    + "                    uvec4 shadowRef = uvec4(0u);";
            String candidate = ADAPTIVE_LOCAL_SHADOW_CANDIDATE;
            if (halfDiffuse) {
                String weakBound = "            if (unshadowedBound < weakLightCutoff) {\n";
                candidate = Objects.requireNonNull(replaceExactlyOnce(candidate, weakBound,
                        HALF_DIFFUSE_WEAK_BOUND + weakBound));
            }
            result = replaceExactlyOnce(result, receiverAnchor,
                    ADAPTIVE_LOCAL_SHADOW_RECEIVER.indent(12) + receiverAnchor);
            result = replaceExactlyOnce(result, candidateAnchor,
                    candidate.indent(12) + candidateAnchor);
            if (result == null) {
                throw new IllegalStateException("Adaptive local shadow source anchors changed");
            }
        }
        DiagnosticAblationMode diagnostic = DiagnosticAblationMode.getSystemCurrent();
        if (diagnostic.l6NearestOnly() == 1) {
            final String filterStart =
                    "vec3 softVisibility = metallumVoxelSoftCachedVisibilityV1(";
            final String filterEnd =
                    "receiverWorldNormal, nearestVisibility);";
            int callStart = result.indexOf(filterStart);
            int callEnd = callStart < 0 ? -1 : result.indexOf(filterEnd, callStart);
            if (callStart < 0 || callEnd < 0
                    || result.indexOf(filterStart, callStart + filterStart.length()) >= 0) {
                throw new IllegalStateException(
                        "L6_NEAREST_ONLY diagnostic no longer matches the resident filter call"
                );
            }
            callEnd += filterEnd.length();
            String nearestVisibility =
                    "                vec3 softVisibility = nearestVisibility;\n"
                            + "                // METALLUM_DIAGNOSTIC_L6_NEAREST_ONLY";
            result = result.substring(0, callStart)
                    + nearestVisibility
                    + result.substring(callEnd);
        }
        if (diagnostic.l6NoProxy() == 1) {
            final String proxyStart = "            bool metallumProxyVisibilityV1(";
            final String proxyBody = "                    out bool failOpen) {";
            int proxyStartIndex = result.indexOf(proxyStart);
            int proxyBodyIndex = proxyStartIndex < 0
                    ? -1 : result.indexOf(proxyBody, proxyStartIndex);
            if (proxyStartIndex < 0 || proxyBodyIndex < 0
                    || result.indexOf(proxyStart, proxyStartIndex + proxyStart.length()) >= 0) {
                throw new IllegalStateException(
                        "L6_NEAREST_NO_PROXY diagnostic no longer matches the proxy helper"
                );
            }
            int insertAt = proxyBodyIndex + proxyBody.length();
            String proxyDisabled =
                    "\n                failOpen = false;\n"
                            + "                // METALLUM_DIAGNOSTIC_L6_NO_PROXY\n"
                            + "                return true;";
            result = result.substring(0, insertAt)
                    + proxyDisabled
                    + result.substring(insertAt);
        }
        // The temporal experiment owns its stochastic estimator in a separate diffuse-only
        // helper.  Do not let the older diagnostic rewrite the shared visibility helper here:
        // that helper is also used by material specular and must remain exact.
        if (!L6TemporalShadowExperiment.enabled()) {
            int stochasticTapCount = l6StochasticTapCount();
            if (stochasticTapCount == 1) {
                result = installL6StochasticOneTapDiagnostic(result);
            } else if (stochasticTapCount == 2) {
                result = installL6StochasticTwoTapDiagnostic(result);
            }
        }
        if (diagnostic.ablateL6() == 0) {
            return result;
        }
        final String start = "                bool localShadowContractValid = !(";
        final String end = "                        > metallumVoxelShadow.proxyAndFrame.y);";
        final String replacement =
                "                bool localShadowContractValid = false;\n"
                        + "                // METALLUM_DIAGNOSTIC_NO_L6_RECEIVER";
        int replacements = 0;
        int searchFrom = 0;
        while (true) {
            int blockStart = result.indexOf(start, searchFrom);
            if (blockStart < 0) {
                break;
            }
            int blockEnd = result.indexOf(end, blockStart + start.length());
            if (blockEnd < 0) {
                throw new IllegalStateException(
                        "NO_L6_RECEIVER diagnostic found an unterminated local-shadow contract"
                );
            }
            blockEnd += end.length();
            result = result.substring(0, blockStart)
                    + replacement
                    + result.substring(blockEnd);
            searchFrom = blockStart + replacement.length();
            replacements++;
        }
        if (replacements != 2) {
            throw new IllegalStateException(
                    "NO_L6_RECEIVER diagnostic expected two local-shadow receiver contracts, found "
                            + replacements
            );
        }
        return result;
    }

    private static int l6StochasticTapCount() {
        String configured = System.getProperty(L6_STOCHASTIC_TAP_COUNT_PROPERTY);
        if (configured == null || configured.isBlank()) {
            configured = System.getenv("METALLUM_L6_STOCHASTIC_TAPS");
        }
        int tapCount = 0;
        if ("1".equals(configured)) {
            tapCount = 1;
        } else if ("2".equals(configured)) {
            tapCount = 2;
        } else {
            String legacyTwoTap = System.getProperty(L6_STOCHASTIC_TWO_TAP_PROPERTY);
            if (legacyTwoTap == null || legacyTwoTap.isBlank()) {
                legacyTwoTap = System.getenv("METALLUM_L6_STOCHASTIC_TWO_TAP");
            }
            if ("1".equals(legacyTwoTap) || Boolean.parseBoolean(legacyTwoTap)) {
                tapCount = 2;
            }
        }
        if (tapCount != 0 && !l6StochasticTwoTapLogged) {
            l6StochasticTwoTapLogged = true;
            com.metallum.Metallum.LOGGER.info(
                    "L6 diagnostic active: stochastic {}-tap estimator",
                    tapCount
            );
        }
        return tapCount;
    }

    private static String installL6StochasticOneTapDiagnostic(final String productionHelpers) {
        String result = productionHelpers;
        final String nearestStart =
                "vec3 nearestVisibility = metallumVoxelCachedVisibilityV1(";
        final String nearestEnd = "receiverWorldNormal);";
        int nearestCallStart = result.indexOf(nearestStart);
        int nearestCallEnd = nearestCallStart < 0
                ? -1 : result.indexOf(nearestEnd, nearestCallStart);
        if (nearestCallStart < 0 || nearestCallEnd < 0
                || result.indexOf(nearestStart, nearestCallStart + nearestStart.length()) >= 0) {
            throw new IllegalStateException(
                    "L6 stochastic one-tap diagnostic no longer matches the nearest call"
            );
        }
        nearestCallEnd += nearestEnd.length();
        result = result.substring(0, nearestCallStart)
                + "vec3 nearestVisibility = vec3(0.0);\n"
                + "                // METALLUM_DIAGNOSTIC_L6_STOCHASTIC_ONE_TAP"
                + result.substring(nearestCallEnd);

        final String tapDeclaration = "uvec3 extraTap0;";
        if (countOccurrences(result, tapDeclaration) != 1) {
            throw new IllegalStateException(
                    "L6 stochastic one-tap diagnostic no longer matches tap declarations"
            );
        }
        result = result.replace(tapDeclaration, "uvec3 nearestTap;\n                " + tapDeclaration);

        String[] weightAssignments = {
                "nearestWeight = softWeight.x;",
                "nearestWeight = softWeight.y;",
                "nearestWeight = softWeight.z;",
                "nearestWeight = softWeight.w;"
        };
        String[] nearestAssignments = {
                "nearestTap = tap00;",
                "nearestTap = tap10;",
                "nearestTap = tap01;",
                "nearestTap = tap11;"
        };
        for (int index = 0; index < weightAssignments.length; index++) {
            String assignment = weightAssignments[index];
            if (countOccurrences(result, assignment) != 2) {
                throw new IllegalStateException(
                        "L6 stochastic one-tap diagnostic no longer matches nearest-weight branches"
                );
            }
            result = result.replace(
                    assignment,
                    assignment + "\n                        " + nearestAssignments[index]
            );
        }

        final String visibleWitnessStart =
                "if (all(equal(nearestVisibility, vec3(1.0)))) {";
        final String fullFilterStart =
                "vec3 visibility0 = metallumVoxelResolvedTapVisibilityV1(";
        int witnessStart = result.indexOf(visibleWitnessStart);
        int filterStart = witnessStart < 0 ? -1 : result.indexOf(fullFilterStart, witnessStart);
        if (witnessStart < 0 || filterStart < 0
                || result.indexOf(
                visibleWitnessStart, witnessStart + visibleWitnessStart.length()) >= 0) {
            throw new IllegalStateException(
                    "L6 stochastic one-tap diagnostic no longer matches the all-visible witness"
            );
        }
        result = result.substring(0, witnessStart) + result.substring(filterStart);

        final String fullFilterEnd = "+ visibility2 * extraWeight.z;";
        filterStart = result.indexOf(fullFilterStart);
        int filterEnd = filterStart < 0 ? -1 : result.indexOf(fullFilterEnd, filterStart);
        if (filterStart < 0 || filterEnd < 0
                || result.indexOf(fullFilterStart, filterStart + fullFilterStart.length()) >= 0) {
            throw new IllegalStateException(
                    "L6 stochastic one-tap diagnostic no longer matches the resident filter tail"
            );
        }
        filterEnd += fullFilterEnd.length();
        final String stochasticFilterTail = """
                uint stochasticHash = uint(gl_FragCoord.x)
                        + uint(gl_FragCoord.y) * 0x9e3779b9u
                        + metallumLighting.frameIdAndGeneration.x * 0x85ebca6bu
                        + metallumLighting.frameIdAndGeneration.y * 0xc2b2ae35u
                        + baseHitIndex * 0x27d4eb2du;
                stochasticHash ^= stochasticHash >> 16u;
                stochasticHash *= 0x7feb352du;
                stochasticHash ^= stochasticHash >> 15u;
                stochasticHash *= 0x846ca68bu;
                stochasticHash ^= stochasticHash >> 16u;
                vec4 stochasticWeight = vec4(nearestWeight, extraWeight);
                float totalWeight = dot(stochasticWeight, vec4(1.0));
                vec3 visibility = vec3(0.0);
                if (totalWeight > 0.000001) {
                    float stochasticUnit = float(stochasticHash >> 8u)
                            * (1.0 / 16777216.0);
                    float stochasticTarget = stochasticUnit * totalWeight;
                    uvec3 stochasticTap = stochasticTarget < stochasticWeight.x
                            ? nearestTap
                            : (stochasticTarget < stochasticWeight.x + stochasticWeight.y
                            ? extraTap0
                            : (stochasticTarget < stochasticWeight.x + stochasticWeight.y
                            + stochasticWeight.z ? extraTap1 : extraTap2));
                    vec3 stochasticVisibility = metallumVoxelResolvedTapVisibilityV1(
                            baseHitIndex, cacheFaceEdge, stochasticTap,
                            lightToReceiver, receiverDistance, receiverWorldNormal);
                    visibility = stochasticVisibility * totalWeight;
                }
                """;
        result = result.substring(0, filterStart)
                + stochasticFilterTail
                + result.substring(filterEnd);
        if (countOccurrences(
                result, "METALLUM_DIAGNOSTIC_L6_STOCHASTIC_ONE_TAP") != 1
                || result.contains(fullFilterStart)
                || result.contains(visibleWitnessStart)
                || countOccurrences(result, "nearestTap = tap") != 8) {
            throw new IllegalStateException(
                    "L6 stochastic one-tap diagnostic did not replace the complete filter"
            );
        }
        return result;
    }

    /**
     * Rewrites an isolated copy of the L6 visibility helpers for the temporal diffuse path.
     * Keeping the copy private to that path prevents the one-tap estimator from changing the
     * material-specular visibility contract of the normal Advanced flavor.
     */
    static String installL6TemporalStochasticOneTap(final String visibilityHelpers) {
        String patched = installL6StochasticOneTapDiagnostic(visibilityHelpers).replace(
                "METALLUM_DIAGNOSTIC_L6_STOCHASTIC_ONE_TAP",
                "METALLUM_EXPERIMENTAL_L6_TEMPORAL_ONE_TAP"
        );
        if (countOccurrences(patched, "METALLUM_EXPERIMENTAL_L6_TEMPORAL_ONE_TAP") != 1
                || patched.contains("METALLUM_DIAGNOSTIC_L6_STOCHASTIC_ONE_TAP")) {
            throw new IllegalStateException("Temporal L6 one-tap helper rewrite was not canonical");
        }
        return patched;
    }

    private static String installL6StochasticTwoTapDiagnostic(final String productionHelpers) {
        final String fullFilterStart =
                "vec3 visibility0 = metallumVoxelResolvedTapVisibilityV1(";
        final String fullFilterEnd = "+ visibility2 * extraWeight.z;";
        final String stochasticFilterTail = """
                // METALLUM_DIAGNOSTIC_L6_STOCHASTIC_TWO_TAP
                uint stochasticHash = uint(gl_FragCoord.x)
                        + uint(gl_FragCoord.y) * 0x9e3779b9u
                        + metallumLighting.frameIdAndGeneration.x * 0x85ebca6bu
                        + metallumLighting.frameIdAndGeneration.y * 0xc2b2ae35u
                        + baseHitIndex * 0x27d4eb2du;
                stochasticHash ^= stochasticHash >> 16u;
                stochasticHash *= 0x7feb352du;
                stochasticHash ^= stochasticHash >> 15u;
                stochasticHash *= 0x846ca68bu;
                stochasticHash ^= stochasticHash >> 16u;
                float remainingWeight = extraWeight.x + extraWeight.y + extraWeight.z;
                vec3 visibility = nearestVisibility;
                if (remainingWeight > 0.000001) {
                    float stochasticUnit = float(stochasticHash >> 8u)
                            * (1.0 / 16777216.0);
                    float stochasticTarget = stochasticUnit * remainingWeight;
                    uvec3 stochasticTap = stochasticTarget < extraWeight.x
                            ? extraTap0
                            : (stochasticTarget < extraWeight.x + extraWeight.y
                            ? extraTap1 : extraTap2);
                    vec3 stochasticVisibility = metallumVoxelResolvedTapVisibilityV1(
                            baseHitIndex, cacheFaceEdge, stochasticTap,
                            lightToReceiver, receiverDistance, receiverWorldNormal);
                    visibility = nearestVisibility * nearestWeight
                            + stochasticVisibility * remainingWeight;
                }
                """;
        int filterStart = productionHelpers.indexOf(fullFilterStart);
        int filterEnd = filterStart < 0
                ? -1 : productionHelpers.indexOf(fullFilterEnd, filterStart);
        if (filterStart < 0 || filterEnd < 0
                || productionHelpers.indexOf(
                fullFilterStart, filterStart + fullFilterStart.length()) >= 0) {
            throw new IllegalStateException(
                    "L6 stochastic two-tap diagnostic no longer matches the resident filter tail"
            );
        }
        filterEnd += fullFilterEnd.length();
        String patched = productionHelpers.substring(0, filterStart)
                + stochasticFilterTail
                + productionHelpers.substring(filterEnd);
        if (countOccurrences(
                patched, "METALLUM_DIAGNOSTIC_L6_STOCHASTIC_TWO_TAP") != 1
                || patched.contains(fullFilterStart)) {
            throw new IllegalStateException(
                    "L6 stochastic two-tap diagnostic did not replace the resident filter tail"
            );
        }
        return patched;
    }

    private static String directBlockForCurrentDiagnostic(
            final String productionBlock,
            final String clusteredDirectAccumulation
    ) {
        if (DiagnosticAblationMode.getSystemCurrent().ablateL3() == 0) {
            return productionBlock;
        }
        // Retain the same fragment resource ABI in diagnostic pipelines. No valid
        // cluster grid has UINT_MAX depth slices, so the body is skipped uniformly.
        String ablated = replaceExactlyOnce(
                productionBlock,
                clusteredDirectAccumulation,
                "    // METALLUM_DIAGNOSTIC_NO_L3_RECEIVER\n"
                        + "    if (metallumLighting.gridAndLightCount.z == 0xffffffffu) {\n"
                        + clusteredDirectAccumulation + "    }\n"
        );
        if (ablated == null) {
            throw new IllegalStateException(
                    "NO_L3_RECEIVER diagnostic no longer matches the clustered-direct call"
            );
        }
        return ablated;
    }

    private static String installStorageBufferVersion(final String source) {
        Matcher version = VERSION_PATTERN.matcher(source);
        if (!version.find()) {
            return null;
        }
        int start = version.start();
        int end = version.end();
        if (version.find()) {
            return null;
        }
        return source.substring(0, start)
                + "#version 430 core\n"
                + "#extension GL_EXT_shader_explicit_arithmetic_types_int16 : require"
                + source.substring(end);
    }

    private static Result validateAlreadyPatched(
            final String namespace,
            final String path,
            final MetallumMaterialShaderPatcher.Stage stage,
            final String source,
            final boolean vertexReflection,
            final boolean adaptiveLocalShadows,
            final boolean denseStaticReceiver,
            final boolean halfDiffuse
    ) {
        if (countOccurrences(source, MARKER) != 1) {
            return Result.failure(source, "Advanced source has a partial or duplicate marker ABI");
        }
        boolean fragment = stage == MetallumMaterialShaderPatcher.Stage.FRAGMENT;
        if (source.contains(DENSE_STATIC_BLOCK_LIGHT) != denseStaticReceiver) {
            return Result.failure(source, "Advanced terrain has an incompatible static block-light carrier");
        }
        if (fragment) {
            if (!source.contains("#version 430 core")) {
                return Result.failure(source, "Advanced fragment marker retained a non-storage GLSL version");
            }
            boolean adaptiveTerrain = isSodiumTerrain(namespace, path) && adaptiveLocalShadows;
            String expectedFullHelpers = fragmentHelpersForCurrentDiagnostic(
                    FRAGMENT_ABI_AND_HELPERS, adaptiveTerrain, halfDiffuse
            );
            String expectedAmbientHelpers = fragmentHelpersForCurrentDiagnostic(
                    FRAGMENT_ABI_AND_HELPERS_AMBIENT_ONLY, adaptiveTerrain, halfDiffuse
            );
            if (denseStaticReceiver) {
                expectedFullHelpers = installDenseStaticReceiver(expectedFullHelpers);
                if (expectedFullHelpers == null) {
                    return Result.failure(source, "Advanced terrain static visibility formula is incomplete");
                }
            }
            if (isSodiumTerrain(namespace, path) && !vertexReflection) {
                String marchPrefix = WaterSsrMarchShader.prefix();
                expectedFullHelpers = WaterSkyReflectionShader.installCloudCaptureHelper(
                        expectedFullHelpers, SodiumReflectionShader.helpers());
                expectedFullHelpers = marchPrefix + WaterSkyReflectionShader.install(expectedFullHelpers);
                expectedAmbientHelpers = marchPrefix + WaterSkyReflectionShader.install(expectedAmbientHelpers);
            }
            boolean isAmbientOnly = source.contains(expectedAmbientHelpers);
            if (!source.contains(expectedFullHelpers) && !isAmbientOnly) {
                return Result.failure(source, "Advanced fragment helper ABI is not canonical");
            }
            for (int slot : AdvancedLightingBindingAbi.fragmentSlots()) {
                if (countOccurrences(source, "layout(std430, binding = " + slot) != 1) {
                    return Result.failure(source, "Advanced fragment marker has an incomplete binding ABI");
                }
            }
            if (countOccurrences(
                    source,
                    "layout(std430, binding = " + EnvironmentShadowBindingAbi.PARAMS_SLOT
            ) != 1) {
                return Result.failure(source, "Advanced fragment marker has no environment ABI");
            }
            if (countOccurrences(
                    source,
                    "layout(std430, binding = "
                            + VoxelShadowBindingAbi.VISIBILITY_CACHE_BUFFER_SLOT
            ) != 1) {
                return Result.failure(
                        source,
                        "Advanced fragment marker has no L6 visibility-cache ABI"
                );
            }
            if (countOccurrences(
                    source,
                    "layout(std430, binding = "
                            + VoxelShadowBindingAbi.SHADOW_REF_BUFFER_SLOT
            ) != 1) {
                return Result.failure(
                        source,
                        "Advanced fragment marker has no L6 shadow-reference ABI"
                );
            }
            for (int slot = VoxelShadowBindingAbi.PROXY_BUFFER_SLOT;
                 slot <= VoxelShadowBindingAbi.METADATA_BUFFER_2_SLOT;
                 slot++) {
                if (countOccurrences(source, "layout(std430, binding = " + slot) != 1) {
                    return Result.failure(
                            source,
                            "Advanced fragment marker has an incomplete L6 local-shadow ABI"
                    );
                }
            }
            if (!isAmbientOnly) {
                for (int slot : EnvironmentShadowBindingAbi.shadowTextureSlots()) {
                    if (countOccurrences(
                            source,
                            "layout(binding = " + slot + ") uniform sampler2DShadow"
                    ) != 1) {
                        return Result.failure(source, "Advanced fragment marker has an incomplete shadow ABI");
                    }
                }
            }
            // The diagnostic guards the receiver call while retaining the production bindings.
            if (countOccurrences(
                    source,
                    "metallumEvaluateClusteredDirectV1("
            ) != (halfDiffuse ? 5 : 4)) {
                return Result.failure(source, "Advanced fragment marker has no direct-light helper");
            }
            if (countOccurrences(source, "metallumEvaluateEnvironmentV1(") != 2) {
                return Result.failure(source, "Advanced fragment marker has no environment helper");
            }
            int expectedMaterialCalls = isSodiumTerrain(namespace, path) ? 2 : 1;
            int expectedEnvironmentCalls = isSodiumTerrain(namespace, path)
                    && com.metallum.client.lighting.reflection.geometry.GeometryReflectionRuntime.layoutEnabled() ? 1 : expectedMaterialCalls;
            if (countOccurrences(
                    source, "metallumResolveSurfaceMaterialV1(") != expectedMaterialCalls
                    || countOccurrences(
                    source, "metallumEvaluateMaterialEnvironmentV1(") != expectedEnvironmentCalls
                    || countOccurrences(
                    source, "metallumEvaluateClusteredMaterialSpecularV1(")
                    != expectedMaterialCalls) {
                return Result.failure(source, "Advanced fragment marker has a partial L8 material ABI");
            }
            if (isSodiumTerrain(namespace, path)) {
                String directBlock = directBlockForCurrentDiagnostic(
                        SODIUM_DIRECT_BLOCK,
                        SODIUM_CLUSTERED_DIRECT_ACCUMULATION
                );
                directBlock = sodiumTerrainOptics(halfDiffuseMain(directBlock, halfDiffuse));
                if (!source.contains(SODIUM_FRAGMENT_INPUT)
                        || !source.contains(directBlock)) {
                    return Result.failure(source, "Advanced terrain fragment body is not canonical");
                }
            } else if (isEntity(namespace, path)) {
                String directBlock = directBlockForCurrentDiagnostic(
                        ENTITY_DIRECT_BLOCK,
                        ENTITY_CLUSTERED_DIRECT_ACCUMULATION
                );
                if (!source.contains(ENTITY_FRAGMENT_INPUT)
                        || !source.contains(ENTITY_DIRECT_ALBEDO)
                        || !source.contains(ENTITY_OVERLAY_WITH_DIRECT_ALBEDO)
                        || !source.contains(directBlock)) {
                    return Result.failure(source, "Advanced entity fragment body is not canonical");
                }
            } else {
                String directBlock = directBlockForCurrentDiagnostic(
                        END_PORTAL_DIRECT_BLOCK,
                        END_PORTAL_CLUSTERED_DIRECT_ACCUMULATION
                );
                if (!source.contains(END_PORTAL_FRAGMENT_INPUT)
                        || !source.contains(directBlock)) {
                    return Result.failure(source, "Advanced end portal fragment body is not canonical");
                }
            }
        } else if (isSodiumTerrain(namespace, path)) {
            if (!source.contains(SODIUM_VERTEX_DECLARATION)
                    || !source.contains(SODIUM_VERTEX_ASSIGNMENT)
                    || !source.contains(SODIUM_ADVANCED_SKY_LIGHTMAP)) {
                return Result.failure(source, "Advanced terrain vertex body is not canonical");
            }
        } else if (isEntity(namespace, path)) {
            if (!source.contains(ENTITY_VERTEX_DECLARATION)
                    || !source.contains(ENTITY_VERTEX_ASSIGNMENT)
                    || !source.contains(ENTITY_ADVANCED_SKY_LIGHTMAP)) {
                return Result.failure(source, "Advanced entity vertex body is not canonical");
            }
        } else if (!source.contains(END_PORTAL_VERTEX_DECLARATION)
                || !source.contains(END_PORTAL_VERTEX_ASSIGNMENT)) {
            return Result.failure(source, "Advanced end portal vertex body is not canonical");
        }
        return Result.success(source);
    }

    private static boolean isSupportedTarget(final String namespace, final String path) {
        return isSodiumTerrain(namespace, path) || isEntity(namespace, path)
                || isEndPortal(namespace, path);
    }

    private static boolean isSodiumTerrain(final String namespace, final String path) {
        return "sodium".equals(namespace) && SODIUM_TERRAIN_PATH.equals(path);
    }

    private static boolean isEntity(final String namespace, final String path) {
        return "minecraft".equals(namespace) && VANILLA_ENTITY_PATH.equals(path);
    }

    private static boolean isEndPortal(final String namespace, final String path) {
        return "minecraft".equals(namespace) && VANILLA_END_PORTAL_PATH.equals(path);
    }

    private static int occupiedAdvancedSlot(final String source, final boolean sodiumTerrain) {
        Matcher layout = LAYOUT_PATTERN.matcher(source);
        while (layout.find()) {
            String qualifiers = layout.group(1);
            if (countOccurrences(qualifiers, "binding") > 1) {
                return MALFORMED_SLOT;
            }
            Matcher binding = BINDING_PATTERN.matcher(qualifiers);
            if (!binding.find()) {
                if (BINDING_TOKEN_PATTERN.matcher(qualifiers).find()) {
                    return MALFORMED_SLOT;
                }
                continue;
            }
            int slot;
            try {
                slot = Integer.parseInt(binding.group(1));
            } catch (NumberFormatException exception) {
                return MALFORMED_SLOT;
            }
            if (AdvancedLightingBindingAbi.ownsFragmentSlot(slot)
                    || (sodiumTerrain && slot == AdvancedLightingBindingAbi.WORLD_LIGHTS_SLOT)
                    || slot == EnvironmentShadowBindingAbi.PARAMS_SLOT
                    || VoxelShadowBindingAbi.ownsFragmentSlot(slot)
                    || EnvironmentShadowBindingAbi.ownsShadowTextureSlot(slot)
                    || slot == CloudShadowBindingAbi.TEXTURE_SLOT
                    || slot == PlanarReflectionBindingAbi.TEXTURE_SLOT) {
                return slot;
            }
        }
        return -1;
    }

    private static String helperCollision(final String source) {
        for (String helper : new String[]{
                "MetallumGpuLightV1",
                "MetallumLightWorldV1",
                "metallumLightWorldBuffer",
                "MetallumLightingParamsV1",
                "MetallumEnvironmentShadowV1",
                "metallumCloudShadow",
                PLANAR_REFLECTION_SAMPLER,
                "metallumCloudTransmittanceV1",
                "MetallumVoxelVisibilityCacheV1",
                "MetallumVoxelShadowRefsV1",
                "MetallumVoxelProxyV1",
                "MetallumVoxelShadowParamsV1",
                "metallumLightingPosition",
                "metallumLightingNormal",
                "metallumLightingTint",
                "metallumPortalDerivativeNormal",
                "metallumDirectAlbedo",
                "metallumDirectNormal",
                "metallumPreparedAlbedo",
                "metallumClusterIndexV1",
                "metallumDenseReceiverConfidenceV1",
                "metallumSampleDenseReceiverConfidenceV1",
                "metallumEvaluateClusteredDirectV1",
                "metallumEvaluateEnvironmentV1",
                "metallumVoxelDdaVisibilityV1",
                "metallumVoxelCubeFaceUvV1",
                "metallumVoxelCubeDirectionV1",
                "metallumVoxelCachedTexelVisibilityV1",
                "metallumVoxelResolveTapV1",
                "metallumVoxelTapIdV1",
                "metallumVoxelResolvedTapVisibilityV1",
                "metallumVoxelCachedVisibilityV1",
                "metallumVoxelSoftCachedVisibilityV1",
                "metallumVoxelDistanceFadeV1",
                "metallumVoxelVisibilityV1",
                "metallumProxyVisibilityV1",
                "metallumComputeWorldPosXZV1",
                "metallumMoistureNoiseV1",
                SHADOW_SAMPLER_0,
                SHADOW_SAMPLER_1,
                SHADOW_SAMPLER_2
        }) {
            if (source.contains(helper)) {
                return helper;
            }
        }
        return null;
    }

    static {
        AdvancedLightingBindingAbi.requireCompatibleLayout(
                AdvancedLightingLayout.ABI_VERSION,
                AdvancedLightingLayout.LIGHTING_PARAMS_BYTES,
                AdvancedLightingLayout.GPU_LIGHT_STRIDE,
                AdvancedLightingLayout.CLUSTER_HEADER_STRIDE,
                AdvancedLightingLayout.LIGHT_INDEX_STRIDE
        );
        if (AdvancedLightingLayout.TILE_SIZE != 64
                || AdvancedLightingLayout.DEPTH_SLICES != 6
                || AdvancedLightingLayout.MAX_LIGHTS_PER_CLUSTER != 256) {
            throw new ExceptionInInitializerError("Advanced shader constants do not match the generation layout");
        }
        if (EnvironmentShadowBindingAbi.PARAMS_BYTES != SunShadowLayout.PARAMS_BYTES
                || EnvironmentShadowBindingAbi.VERSION != SunShadowLayout.ABI_VERSION) {
            throw new ExceptionInInitializerError("Environment/shadow shader ABI does not match its layout");
        }
        if (VoxelShadowBindingAbi.VERSION != 5
                || VoxelShadowBindingAbi.PARAMS_BYTES != 256
                || VoxelShadowBindingAbi.PROXY_STRIDE_BYTES != 32
                || VoxelShadowBindingAbi.PROXY_MASK_STRIDE_BYTES != 4
                || VoxelShadowBindingAbi.PROXY_MASKS_OFFSET_BYTES != 1024
                || VoxelShadowBindingAbi.PROXY_PACKET_BYTES != 17408
                || com.metallum.client.renderer.LocalVoxelShadowLayout.HALF_DIFFUSE_PROXY_WORDS != 64
                || com.metallum.client.renderer.LocalVoxelShadowLayout.PROXY_SLOT_BYTES != 17664
                || com.metallum.client.renderer.LocalVoxelShadowLayout.MAX_SHADOW_DESCRIPTORS != 4096
                || VoxelShadowBindingAbi.VISIBILITY_CACHE_BUFFER_SLOT != 14
                || VoxelShadowBindingAbi.PROXY_BUFFER_SLOT != 15
                || VoxelShadowBindingAbi.PARAMS_BUFFER_SLOT != 16
                || VoxelShadowBindingAbi.METADATA_BUFFER_2_SLOT != 25
                || VoxelShadowBindingAbi.SHADOW_REF_BUFFER_SLOT != 13) {
            throw new ExceptionInInitializerError("L6 local-shadow shader ABI does not match its layout");
        }
    }
}
