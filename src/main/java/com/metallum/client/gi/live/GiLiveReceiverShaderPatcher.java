package com.metallum.client.gi.live;

import com.metallum.client.gi.receiver.GiReceiverBindingAbi;
import com.metallum.client.gi.receiver.GiReceiverLayout;
import com.metallum.client.lighting.shader.EnvironmentShadowBindingAbi;

import java.util.Locale;
import java.util.Objects;
import com.metallum.client.renderer.GlobalIlluminationMode;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Installs the production G6 three-cascade receiver into admitted Sodium terrain shaders. */
public final class GiLiveReceiverShaderPatcher {
    public enum Stage { VERTEX, FRAGMENT }

    public record Result(String source, boolean success, String failureReason) {
        public Result {
            Objects.requireNonNull(failureReason, "failureReason");
        }
    }

    public static final String MARKER = "METALLUM_GI_G6_LIVE_RECEIVER_V1";
    public static final String GAMEPLAY_GAIN_MARKER = "METALLUM_GI_GAMEPLAY_GAIN_3X_V1";
    public static final String DIAGNOSTIC_GAIN_MARKER = "METALLUM_GI_DIAGNOSTIC_GAIN_5X_V1";
    public static final String STYLE_STRENGTH_MARKER = "METALLUM_GI_STYLE_DIFFUSE_STRENGTH_V1";
    private static final String ADVANCED_MARKER = "METALLUM_ADVANCED_DIRECT_LIGHTING_V1";
    private static final Pattern VERSION_PATTERN =
            Pattern.compile("(?m)^\\s*#version\\s+\\d+[^\\r\\n]*");
    private static final String VERTEX_DECLARATION_ANCHOR = "out float metallumSkyVisibility;";
    private static final String VERTEX_BASIC_ASSIGNMENT_ANCHOR =
            "    metallumLightingPosition = (u_ModelViewMatrix * vec4(position, 1.0)).xyz;";
    private static final String VERTEX_REFLECTION_ASSIGNMENT_ANCHOR =
            "    metallumCoarseReflectionDirection = metallumCoarseReflectionDirectionVal;";
    private static final String FRAGMENT_INPUT_ANCHOR = "in float metallumSkyVisibility;";
    private static final String AMBIENT_ANCHOR =
            "    vec3 diffuse = max(metallumEnvironment.ambientRadiance.rgb, vec3(0.0));";
    private static final String MAX_SPARSE_RECIPROCAL = "8.0";
    private static final String INWARD_SURFACE_EPSILON = "0.0009765625";

    private GiLiveReceiverShaderPatcher() {
    }

    public static Result patch(final Stage stage, final String source) {
        return patch(stage, source, GiLiveRuntime.startupReceiverMode());
    }

    /** Explicit policy overload for source-bound contract fixtures; runtime uses its startup latch. */
    public static Result patch(final Stage stage, final String source, final GlobalIlluminationMode mode) {
        if (mode == null) return new Result(source, false, "G6 receiver mode is missing");
        if (stage == null) return new Result(source, false, "G6 shader stage is missing");
        if (source == null) return new Result(null, false, "G6 shader source is missing");
        if (!source.contains(ADVANCED_MARKER)) {
            return new Result(source, false, "G6 requires an admitted Sodium Advanced shader");
        }
        if (source.contains(MARKER)) {
            if (stage == Stage.FRAGMENT && (source.contains(DIAGNOSTIC_GAIN_MARKER)
                    != (mode == GlobalIlluminationMode.DYNAMIC_DIAGNOSTIC_5X)
                    || source.contains(GAMEPLAY_GAIN_MARKER)
                    != (mode == GlobalIlluminationMode.DYNAMIC))) {
                return new Result(source, false, "G6 receiver gain changed; full restart and shader rebuild required");
            }
            return validate(stage, source);
        }
        return stage == Stage.VERTEX ? patchVertex(source) : patchFragment(source, mode);
    }

    public static boolean isPatched(final String source) {
        return source != null && source.contains(MARKER);
    }

    /** CPU reference for coverage-premultiplied outer-to-inner handoff, beginning at zero GI over fallback. */
    static float combineCascadeSample(
            final float coarser,
            final boolean coarserValid,
            final float inner,
            final boolean innerValid,
            final float spatialFade,
            final float knownSupport
    ) {
        float baseline = coarserValid && Float.isFinite(coarser) ? coarser : 0.0F;
        if (!innerValid || !Float.isFinite(inner)) return baseline;
        if (!Float.isFinite(spatialFade) || !Float.isFinite(knownSupport)) return baseline;
        float fade = Math.clamp(spatialFade, 0.0F, 1.0F);
        float support = Math.clamp(knownSupport, 0.0F, 1.0F);
        float weight = fade * support;
        return Math.fma(inner - baseline, weight, baseline);
    }

    private static Result patchVertex(final String source) {
        boolean reflectionCoexists = source.contains("uint metallumReflectionFaceCode")
                && source.contains("vec3 metallumWorldPos")
                && source.contains(VERTEX_REFLECTION_ASSIGNMENT_ANCHOR);
        String working = installStorageBufferVersion(source);
        if (working == null) {
            return new Result(source, false, "G6 Sodium vertex has no unique GLSL version");
        }
        String patched = replaceExactlyOnce(
                working,
                VERTEX_DECLARATION_ANCHOR,
                VERTEX_DECLARATION_ANCHOR + "\n" + declarations(reflectionCoexists)
        );
        if (patched == null) {
            return new Result(source, false, "G6 Sodium vertex declaration anchor changed");
        }
        String anchor = reflectionCoexists
                ? VERTEX_REFLECTION_ASSIGNMENT_ANCHOR : VERTEX_BASIC_ASSIGNMENT_ANCHOR;
        patched = replaceExactlyOnce(patched, anchor, anchor + "\n" + evaluation(reflectionCoexists)
                + visualVertexOverride(visualProbeComponent()));
        if (patched == null) {
            return new Result(source, false, "G6 Sodium vertex assignment anchor changed");
        }
        return validate(Stage.VERTEX, patched);
    }

    private static Result patchFragment(final String source, final GlobalIlluminationMode mode) {
        String patched = replaceExactlyOnce(
                source,
                FRAGMENT_INPUT_ANCHOR,
                FRAGMENT_INPUT_ANCHOR + "\nin vec4 " + GiReceiverBindingAbi.VARYING
                        + ";\n// " + MARKER
        );
        if (patched == null) {
            return new Result(source, false, "G6 Sodium fragment varying anchor changed");
        }
        String composition =
                "                vec3 metallumGiFallbackAmbient = max("
                        + "metallumEnvironment.ambientRadiance.rgb, vec3(0.0));\n"
                        + "                float metallumGiConfidence = clamp("
                        + GiReceiverBindingAbi.VARYING + ".a, 0.0, 1.0);\n"
                        + "                vec3 diffuse = metallumGiFallbackAmbient;\n"
                        + "                float metallumGiStyleStrength = " + styleStrengthExpression()
                        + "; // " + STYLE_STRENGTH_MARKER + "\n"
                        + "                if (metallumGiConfidence > 0.0) {\n"
                        + "                    vec3 metallumGiIncomingAmbient = max("
                        + GiReceiverBindingAbi.VARYING + ".rgb, vec3(0.0));\n"
                        + "                    float metallumGiBounceSat = " + bounceSaturationExpression() + ";\n"
                        + "                    float metallumGiBounceLuma = dot(metallumGiIncomingAmbient, vec3(0.2126, 0.7152, 0.0722));\n"
                        + "                    metallumGiIncomingAmbient = max(mix(vec3(metallumGiBounceLuma), metallumGiIncomingAmbient, metallumGiBounceSat), vec3(0.0));\n"
                        + "                    diffuse = metallumGiFallbackAmbient\n"
                        + (mode == GlobalIlluminationMode.DYNAMIC_DIAGNOSTIC_5X
                                ? "                            + metallumGiIncomingAmbient * 5.0; // " + DIAGNOSTIC_GAIN_MARKER + "\n"
                                : mode == GlobalIlluminationMode.DYNAMIC
                                        ? "                            + metallumGiIncomingAmbient * 3.0 * metallumGiStyleStrength; // " + GAMEPLAY_GAIN_MARKER + "\n"
                                        : "                            + metallumGiIncomingAmbient;\n")
                        + "                }";
        patched = replaceExactlyOnce(patched, AMBIENT_ANCHOR, composition);
        if (patched == null) {
            return new Result(source, false, "G6 Advanced ambient composition anchor changed");
        }
        String component = visualProbeComponent();
        if (component != null) {
            patched = visualFragmentOverride(patched);
            if (patched == null) return new Result(source, false, "G6 visual probe requires one terrain fragment main");
        }
        return validate(Stage.FRAGMENT, patched);
    }

    /** These exact GPU outputs exist only in an explicit disposable visual diagnostic launch. */
    public static String visualProbeComponent() {
        String component = System.getenv("METALLUM_GI_VISUAL_COMPONENT");
        if (component == null) return null;
        if (!"1".equals(System.getenv("METALLUM_BENCHMARK"))
                || !"1".equals(System.getenv("METALLUM_GI_VISUAL_IMAGE_PROBE"))
                || !(component.equals("carrier") || component.equals("irradiance")
                || component.equals("sample_uv") || component.equals("normal")
                || component.equals("world_position"))) {
            throw new IllegalStateException("GI component output requires an isolated carrier/irradiance/sample_uv/normal/world_position image probe");
        }
        return component;
    }

    private static String visualVertexOverride(final String component) {
        if (component == null || component.equals("irradiance")) return "";
        if (component.equals("carrier")) {
            return "\n    " + GiReceiverBindingAbi.VARYING + " = vec4(float(metallumGiFaceCode) / 6.0, "
                    + "metallumGiCarrierSafe ? 1.0 : 0.0, metallumGiContractReady ? 1.0 : 0.0, 1.0);\n";
        }
        if (component.equals("normal")) {
            return "\n    " + GiReceiverBindingAbi.VARYING
                    + " = vec4(0.5 * (metallumGiFaceNormal + vec3(1.0)), 1.0);\n";
        }
        if (component.equals("world_position")) {
            // Reconstruct the original world position from the same integer block plus
            // camera-relative decomposition emitted by the Advanced terrain shader.
            // The raw FP16 crop retains signed coordinates. Encoding-2's display derivative
            // clamps negatives; it is not used as the signed position measurement.
            return "\n    " + GiReceiverBindingAbi.VARYING
                    + " = vec4(vec3(metallumGiCameraBlock) + "
                    + "metallumGiCameraRelativePosition, 1.0);\n";
        }
        // Mirror the production receiver path: apply the face offset in relative space,
        // then add the exact integer camera/origin delta before float scaling.
        return "\n    " + GiReceiverBindingAbi.VARYING
                + " = vec4(clamp((metallumGiCameraRelativePosition "
                + "- metallumGiFaceNormal * " + INWARD_SURFACE_EPSILON
                + " + vec3(metallumGiCameraBlock - "
                + GiReceiverBindingAbi.PARAMS_BLOCK + ".cascadeOrigins[0].xyz)) * "
                + GiReceiverBindingAbi.PARAMS_BLOCK + ".cascadeScaleAndCellSize[0].xyz, "
                + "vec3(0.5 / 32.0), vec3(31.5 / 32.0)), 1.0);\n";
    }

    private static String visualFragmentOverride(final String source) {
        Matcher main = Pattern.compile("\\bvoid\\s+main\\s*\\(\\s*\\)\\s*\\{").matcher(source);
        if (!main.find() || !source.contains("fragColor")) return null;
        int open = main.end() - 1;
        if (main.find()) return null;
        int depth = 1;
        for (int index = open + 1; index < source.length(); index++) {
            char value = source.charAt(index);
            if (value == '{') depth++;
            if (value == '}' && --depth == 0) {
                // Raw linear component output; the diagnostic receipt declares encoding=LINEAR.
                return source.substring(0, index) + "\n    fragColor = vec4("
                        + GiReceiverBindingAbi.VARYING + ".rgb, 1.0);\n" + source.substring(index);
            }
        }
        return null;
    }

    private static String installStorageBufferVersion(final String source) {
        Matcher version = VERSION_PATTERN.matcher(source);
        if (!version.find()) return null;
        int start = version.start();
        int end = version.end();
        if (version.find()) return null;
        return source.substring(0, start) + "#version 430 core" + source.substring(end);
    }

    private static String declarations(final boolean reflectionCoexists) {
        String camera = reflectionCoexists ? "" : """
                layout(std430, binding = 16) readonly buffer MetallumGiLiveCameraV1 {
                    mat4 worldFromView;
                    ivec4 cameraBlockAndFlags;
                    vec4 cameraFractionAndMinTrans;
                } metallumGiLiveCamera;
                """;
        return String.format(Locale.ROOT, """
                out vec4 %s;
                layout(binding = %d) uniform sampler3D %s;
                layout(binding = %d) uniform sampler3D %s;
                layout(binding = %d) uniform sampler3D %s;
                layout(binding = %d) uniform sampler3D %s;
                layout(std430, binding = %d) readonly buffer MetallumGiLiveReceiverParamsV1 {
                    ivec4 cascadeOrigins[3];
                    vec4 cascadeScaleAndCellSize[3];
                    uvec4 receiverState;
                    uvec4 atlasState;
                    uvec2 sampleableBrickMasks[3];
                    uvec2 reserved;
                    ivec4 fineTopologyOrigins[3];
                } %s;
                layout(std430, binding = 28) readonly buffer MetallumGiFineTopologyC1V1 {
                    uint words[];
                } metallumGiFineTopologyC1;
                layout(std430, binding = 29) readonly buffer MetallumGiFineTopologyC2V1 {
                    uint words[];
                } metallumGiFineTopologyC2;
                %s// %s
                """,
                GiReceiverBindingAbi.VARYING,
                GiReceiverLayout.SH_RED_TEXTURE_SLOT, GiReceiverBindingAbi.SH_RED_SAMPLER,
                GiReceiverLayout.SH_GREEN_TEXTURE_SLOT, GiReceiverBindingAbi.SH_GREEN_SAMPLER,
                GiReceiverLayout.SH_BLUE_TEXTURE_SLOT, GiReceiverBindingAbi.SH_BLUE_SAMPLER,
                GiReceiverLayout.CONFIDENCE_TEXTURE_SLOT, GiReceiverBindingAbi.CONFIDENCE_SAMPLER,
                GiReceiverLayout.PARAMS_BUFFER_SLOT, GiReceiverBindingAbi.PARAMS_BLOCK,
                camera, MARKER
        ).stripTrailing() + "\n" + coarseTopologyReceiver();
    }

    private static String coarseTopologyReceiver() {
        return """
                uint metallumGiFineWord(int cascade, uint index) {
                    return cascade == 1 ? metallumGiFineTopologyC1.words[index]
                            : metallumGiFineTopologyC2.words[index];
                }
                uint metallumGiFineWorldCellIndex(ivec3 cell, ivec3 cellOrigin) {
                    // G3's fine topology uses a stable slot for each overlapping world cell on scroll.
                    uvec3 wrapped = uvec3(cell + cellOrigin) & uvec3(31u);
                    return (wrapped.z * 32u + wrapped.y) * 32u + wrapped.x;
                }
                bool metallumGiCoarseFaceAccessible(int cascade, vec3 surface, vec3 normal,
                                                    ivec3 topologyOrigin, ivec3 cameraBlock) {
                    int edge = cascade == 1 ? 4 : 8;
                    int axis = abs(normal.x) > 0.5 ? 0 : abs(normal.y) > 0.5 ? 1 : 2;
                    int axisA = (axis + 1) % 3, axisB = (axis + 2) % 3;
                    int sign = normal[axis] > 0.0 ? 1 : -1;
                    vec3 local = surface - normal * 0.0009765625 - vec3(topologyOrigin - cameraBlock);
                    if (any(lessThan(local, vec3(0.0)))
                            || any(greaterThanEqual(local, vec3(32 * edge)))) return false;
                    ivec3 owner = ivec3(floor(local));
                    ivec3 cellOrigin = topologyOrigin / edge;
                    bool boundaryA = abs(local[axisA] - round(local[axisA])) < 0.0001;
                    bool boundaryB = abs(local[axisB] - round(local[axisB])) < 0.0001;
                    bool physicalOwner = false;
                    int wordsPerCell = edge * edge * edge / 32 + 1;
                    for (int a = boundaryA ? -1 : 0; a <= 0; ++a)
                    for (int b = boundaryB ? -1 : 0; b <= 0; ++b) {
                        ivec3 column = owner; column[axisA] += a; column[axisB] += b;
                        if (any(lessThan(column, ivec3(0)))
                                || any(greaterThanEqual(column, ivec3(32 * edge)))) return false;
                        ivec3 cell = column / edge;
                        uint base = metallumGiFineWorldCellIndex(cell, cellOrigin) * uint(wordsPerCell);
                        uint status = metallumGiFineWord(cascade, base);
                        if (status != 1u && status != 2u) return false;
                        ivec3 child = column - cell * edge;
                        int bit = (child.z * edge + child.y) * edge + child.x;
                        if (status == 2u && (metallumGiFineWord(cascade, base + 1u + uint(bit / 32))
                                & (1u << uint(bit & 31))) != 0u) physicalOwner = true;
                        child[axis] += sign;
                        // The local air column connects the real terrain face to the
                        // exact outward proxy face. Its entire adjacent coarse cell
                        // must be known AIR, which connects the column to that proxy.
                        for (int distance = 0; distance < 8; ++distance) {
                            if (child[axis] < 0 || child[axis] >= edge) break;
                            bit = (child.z * edge + child.y) * edge + child.x;
                            if (status == 2u && (metallumGiFineWord(cascade, base + 1u + uint(bit / 32))
                                    & (1u << uint(bit & 31))) != 0u) return false;
                            child[axis] += sign;
                        }
                        cell[axis] += sign;
                        if (any(lessThan(cell, ivec3(0))) || any(greaterThanEqual(cell, ivec3(32)))) return false;
                        base = metallumGiFineWorldCellIndex(cell, cellOrigin) * uint(wordsPerCell);
                        if (metallumGiFineWord(cascade, base) != 1u) return false;
                    }
                    return physicalOwner;
                }
                """;
    }

    private static String evaluation(final boolean reflectionCoexists) {
        String priorFace = reflectionCoexists
                ? "(metallumReflectionGiAxisEligible ? metallumReflectionFaceCode : 0u)" : "0u";
        String cameraBlock = reflectionCoexists
                ? "metallumVoxelShadow.cameraBlockAndFlags.xyz"
                : "metallumGiLiveCamera.cameraBlockAndFlags.xyz";
        String cameraRelative = reflectionCoexists ? "metallumCameraBlockRel"
                : "metallumGiLiveCamera.cameraFractionAndMinTrans.xyz + position";
        return String.format(Locale.ROOT, """
                    bool metallumGiCarrierSafe = %1$s.receiverState.y == 1u;
                    uint metallumGiPositionCarrier = ((a_Position.x >> 30u) & 3u)
                            | (((a_Position.y >> 30u) & 3u) << 2u);
                    uint metallumGiPositionFaceCode = metallumGiPositionCarrier & 7u;
                    bool metallumGiPositionAxisCarrier =
                            (metallumGiPositionCarrier & 8u) != 0u
                            && metallumGiPositionFaceCode >= 1u
                            && metallumGiPositionFaceCode <= 6u;
                    uint metallumGiFaceCode = %2$s != 0u ? %2$s
                            : metallumGiCarrierSafe && metallumGiPositionAxisCarrier
                            ? metallumGiPositionFaceCode : 0u;
                    vec3 metallumGiFaceNormal = metallumGiFaceCode == 1u
                            ? vec3(-1.0, 0.0, 0.0)
                            : metallumGiFaceCode == 2u ? vec3(1.0, 0.0, 0.0)
                            : metallumGiFaceCode == 3u ? vec3(0.0, -1.0, 0.0)
                            : metallumGiFaceCode == 4u ? vec3(0.0, 1.0, 0.0)
                            : metallumGiFaceCode == 5u ? vec3(0.0, 0.0, -1.0)
                            : metallumGiFaceCode == 6u ? vec3(0.0, 0.0, 1.0)
                            : vec3(0.0);
                    // Subtract integer origins before float conversion, preserving fine face
                    // ownership at large absolute world coordinates.
                    ivec3 metallumGiCameraBlock = %3$s;
                    vec3 metallumGiCameraRelativePosition = %7$s;
                    bool metallumGiContractReady = metallumGiCarrierSafe
                            && %1$s.receiverState.z == %6$du;
                    vec4 metallumGiCascadeValue0 = vec4(0.0);
                    vec4 metallumGiCascadeValue1 = vec4(0.0);
                    vec4 metallumGiCascadeValue2 = vec4(0.0);
                    bool metallumGiCascadeValid0 = false;
                    bool metallumGiCascadeValid1 = false;
                    bool metallumGiCascadeValid2 = false;
                    float metallumGiCascadeFade0 = 0.0;
                    float metallumGiCascadeFade1 = 0.0;
                    float metallumGiCascadeFade2 = 0.0;
                    float metallumGiKnownSupport0 = 0.0;
                    float metallumGiKnownSupport1 = 0.0;
                    float metallumGiKnownSupport2 = 0.0;
                %4$s
                    %5$s = vec4(0.0);
                    vec4 metallumGiBlended = vec4(0.0);
                    bool metallumGiBlendedValid = false;
                    // Composite a bounded GI correction over the unchanged far-lighting fallback.
                    // Missing coarser support is zero correction, not permission for a full-strength
                    // field-edge switch. RGB carries the blend weight exactly once; alpha is coverage.
                    // METALLUM_GI_COVERAGE_PREMULTIPLIED_V1
                    if (metallumGiCascadeValid2) {
                        metallumGiCascadeValue2.a = 1.0;
                        metallumGiBlended = mix(metallumGiBlended, metallumGiCascadeValue2,
                                metallumGiCascadeFade2 * metallumGiKnownSupport2);
                        metallumGiBlendedValid = true;
                    }
                    if (metallumGiCascadeValid1) {
                        metallumGiCascadeValue1.a = 1.0;
                        metallumGiBlended = mix(metallumGiBlended, metallumGiCascadeValue1,
                                metallumGiCascadeFade1 * metallumGiKnownSupport1);
                        metallumGiBlendedValid = true;
                    }
                    if (metallumGiCascadeValid0) {
                        metallumGiCascadeValue0.a = 1.0;
                        metallumGiBlended = mix(metallumGiBlended, metallumGiCascadeValue0,
                                metallumGiCascadeFade0 * metallumGiKnownSupport0);
                        metallumGiBlendedValid = true;
                    }
                    if (metallumGiBlendedValid) {
                        %5$s = metallumGiBlended;
                    }
                """,
                GiReceiverBindingAbi.PARAMS_BLOCK,
                priorFace,
                cameraBlock,
                cascadeSamples(),
                GiReceiverBindingAbi.VARYING,
                GiLiveLayout.ABI_VERSION,
                cameraRelative
        ).stripTrailing();
    }

    private static String cascadeSamples() {
        StringBuilder source = new StringBuilder();
        for (int cascade = 0; cascade < 3; cascade++) {
            source.append(String.format(Locale.ROOT, """
                    if (metallumGiContractReady
                            && (%1$s.receiverState.x & (1u << %2$d)) != 0u
                            && metallumGiFaceCode != 0u) {
                        // Move only across the known face plane. This resolves the exact
                        // normal-axis tie without inventing tangent ownership metadata.
                        vec3 metallumGiSurfacePosition%2$d = metallumGiCameraRelativePosition
                                - metallumGiFaceNormal * %7$s;
                        vec3 metallumGiLocal%2$d = (metallumGiSurfacePosition%2$d
                                + vec3(metallumGiCameraBlock - %1$s.cascadeOrigins[%2$d].xyz))
                                * %1$s.cascadeScaleAndCellSize[%2$d].xyz;
                        bool metallumGiInside%2$d = all(greaterThanEqual(
                                metallumGiLocal%2$d, vec3(0.0)))
                                && all(lessThan(metallumGiLocal%2$d, vec3(1.0)));
                        if (metallumGiInside%2$d && (%2$d == 0
                                || (%1$s.fineTopologyOrigins[%2$d].w != 0
                                    && metallumGiCoarseFaceAccessible(%2$d, metallumGiCameraRelativePosition,
                                        metallumGiFaceNormal, %1$s.fineTopologyOrigins[%2$d].xyz,
                                        metallumGiCameraBlock)))) {
                            vec3 metallumGiSampleCell%2$d = clamp(
                                    %2$d == 0 ? metallumGiLocal%2$d * 32.0
                                            : floor(metallumGiLocal%2$d * 32.0) + vec3(0.5),
                                    vec3(0.5), vec3(31.5));
                            uvec3 metallumGiFootprintMinCell%2$d = uvec3(clamp(floor(
                                    metallumGiSampleCell%2$d - vec3(0.5)),
                                    vec3(0.0), vec3(31.0)));
                            uvec3 metallumGiFootprintMaxCell%2$d = uvec3(clamp(ceil(
                                    metallumGiSampleCell%2$d - vec3(0.5)),
                                    vec3(0.0), vec3(31.0)));
                            uvec3 metallumGiFootprintMinBrick%2$d =
                                    metallumGiFootprintMinCell%2$d >> uvec3(3u);
                            uvec3 metallumGiFootprintMaxBrick%2$d =
                                    metallumGiFootprintMaxCell%2$d >> uvec3(3u);
                            uvec2 metallumGiSampleableMask%2$d =
                                    %1$s.sampleableBrickMasks[%2$d];
                            bool metallumGiFootprintSampleable%2$d = true;
                            for (uint metallumGiBrickZ%2$d =
                                    metallumGiFootprintMinBrick%2$d.z;
                                    metallumGiBrickZ%2$d <= metallumGiFootprintMaxBrick%2$d.z;
                                    ++metallumGiBrickZ%2$d) {
                                for (uint metallumGiBrickY%2$d =
                                        metallumGiFootprintMinBrick%2$d.y;
                                        metallumGiBrickY%2$d <= metallumGiFootprintMaxBrick%2$d.y;
                                        ++metallumGiBrickY%2$d) {
                                    for (uint metallumGiBrickX%2$d =
                                            metallumGiFootprintMinBrick%2$d.x;
                                            metallumGiBrickX%2$d <= metallumGiFootprintMaxBrick%2$d.x;
                                            ++metallumGiBrickX%2$d) {
                                        uint metallumGiFootprintBrickId%2$d =
                                                (metallumGiBrickZ%2$d * 4u
                                                + metallumGiBrickY%2$d) * 4u
                                                + metallumGiBrickX%2$d;
                                        uint metallumGiFootprintSampleableWord%2$d =
                                                metallumGiFootprintBrickId%2$d < 32u
                                                ? metallumGiSampleableMask%2$d.x
                                                : metallumGiSampleableMask%2$d.y;
                                        metallumGiFootprintSampleable%2$d =
                                                metallumGiFootprintSampleable%2$d
                                                && (metallumGiFootprintSampleableWord%2$d
                                                & (1u << (metallumGiFootprintBrickId%2$d
                                                & 31u))) != 0u;
                                    }
                                }
                            }
                            if (metallumGiFootprintSampleable%2$d) {
                            uint metallumGiFaceIndex%2$d = metallumGiFaceCode - 1u;
                            vec3 metallumGiTapPosition%2$d = metallumGiSampleCell%2$d - vec3(0.5);
                            ivec3 metallumGiTapBase%2$d = ivec3(floor(metallumGiTapPosition%2$d));
                            vec3 metallumGiTapFraction%2$d = fract(metallumGiTapPosition%2$d);
                            vec3 metallumGiIrradiance%2$d = vec3(0.0);
                            float metallumGiSurfaceCoverage%2$d = 0.0;
                            float metallumGiKnownSum%2$d = 0.0;
                            for (int metallumGiTapZ%2$d = 0; metallumGiTapZ%2$d < 2; ++metallumGiTapZ%2$d)
                            for (int metallumGiTapY%2$d = 0; metallumGiTapY%2$d < 2; ++metallumGiTapY%2$d)
                            for (int metallumGiTapX%2$d = 0; metallumGiTapX%2$d < 2; ++metallumGiTapX%2$d) {
                                ivec3 metallumGiTapOffset%2$d = ivec3(metallumGiTapX%2$d,
                                        metallumGiTapY%2$d, metallumGiTapZ%2$d);
                                ivec3 metallumGiTapCell%2$d = metallumGiTapBase%2$d + metallumGiTapOffset%2$d;
                                if (any(lessThan(metallumGiTapCell%2$d, ivec3(0)))
                                        || any(greaterThanEqual(metallumGiTapCell%2$d, ivec3(32)))) continue;
                                ivec3 metallumGiAtlasCell%2$d = metallumGiTapCell%2$d + ivec3(0, 0, %2$d * 32);
                                vec3 metallumGiTapWeights%2$d = mix(vec3(1.0) - metallumGiTapFraction%2$d,
                                        metallumGiTapFraction%2$d, vec3(metallumGiTapOffset%2$d));
                                float metallumGiTapWeight%2$d = metallumGiTapWeights%2$d.x
                                        * metallumGiTapWeights%2$d.y * metallumGiTapWeights%2$d.z;
                                if (!(metallumGiTapWeight%2$d > 0.0)) continue;
                                vec2 metallumGiConfidenceCoverage%2$d = texelFetch(%6$s, metallumGiAtlasCell%2$d, 0).rg;
                                uint metallumGiFaceMask%2$d = uint(round(metallumGiConfidenceCoverage%2$d.g * 255.0));
                                if ((metallumGiFaceMask%2$d & (1u << metallumGiFaceIndex%2$d)) == 0u) continue;
                                vec4 metallumGiPackedPair%2$d;
                                if (metallumGiFaceIndex%2$d < 2u)
                                    metallumGiPackedPair%2$d = texelFetch(%3$s, metallumGiAtlasCell%2$d, 0);
                                else if (metallumGiFaceIndex%2$d < 4u)
                                    metallumGiPackedPair%2$d = texelFetch(%4$s, metallumGiAtlasCell%2$d, 0);
                                else metallumGiPackedPair%2$d = texelFetch(%5$s, metallumGiAtlasCell%2$d, 0);
                                uvec4 metallumGiHalfWords%2$d = uvec4(round(metallumGiPackedPair%2$d * 65535.0));
                                uint metallumGiPackedFaceWord%2$d = (metallumGiFaceIndex%2$d & 1u) == 0u
                                        ? metallumGiHalfWords%2$d.x | (metallumGiHalfWords%2$d.y << 16u)
                                        : metallumGiHalfWords%2$d.z | (metallumGiHalfWords%2$d.w << 16u);
                                vec3 metallumGiTapEnergy%2$d = vec3(
                                        float(metallumGiPackedFaceWord%2$d & 511u),
                                        float((metallumGiPackedFaceWord%2$d >> 9u) & 511u),
                                        float((metallumGiPackedFaceWord%2$d >> 18u) & 511u))
                                        * exp2(float(metallumGiPackedFaceWord%2$d >> 27u) - 24.0);
                                metallumGiIrradiance%2$d += metallumGiTapEnergy%2$d * metallumGiTapWeight%2$d;
                                metallumGiSurfaceCoverage%2$d += metallumGiTapWeight%2$d;
                                metallumGiKnownSum%2$d += metallumGiConfidenceCoverage%2$d.r * metallumGiTapWeight%2$d;
                            }
                            bool metallumGiFinite%2$d = !any(isnan(metallumGiIrradiance%2$d))
                                    && !any(isinf(metallumGiIrradiance%2$d));
                            bool metallumGiCoverageValid%2$d = metallumGiFinite%2$d
                                    && metallumGiSurfaceCoverage%2$d > 0.0
                                    && metallumGiSurfaceCoverage%2$d <= 1.00001;
                            float metallumGiSparseScale%2$d = metallumGiCoverageValid%2$d
                                    ? min(1.0 / metallumGiSurfaceCoverage%2$d, %8$s) : 0.0;
                            metallumGiIrradiance%2$d *= metallumGiSparseScale%2$d;
                            metallumGiKnownSupport%2$d = metallumGiCoverageValid%2$d
                                    ? clamp(metallumGiKnownSum%2$d * metallumGiSparseScale%2$d, 0.0, 1.0) : 0.0;
                            metallumGiCascadeValue%2$d = metallumGiCoverageValid%2$d
                                    ? vec4(max(metallumGiIrradiance%2$d, vec3(0.0)), metallumGiKnownSupport%2$d)
                                    : vec4(0.0);
                            float metallumGiEdge%2$d = min(min(
                                    metallumGiLocal%2$d.x, 1.0 - metallumGiLocal%2$d.x),
                                    min(min(metallumGiLocal%2$d.y,
                                    1.0 - metallumGiLocal%2$d.y),
                                    min(metallumGiLocal%2$d.z,
                                    1.0 - metallumGiLocal%2$d.z)));
                            metallumGiCascadeFade%2$d = smoothstep(
                                    0.0, float(%1$s.atlasState.y) / 32.0,
                                    metallumGiEdge%2$d);
                            // A sampleable brick is only a read-safety proof. An invalid/unknown
                            // near cell legitimately stores zero confidence and must not mask a
                            // valid coarser cascade while the player moves or a scroll converges.
                            metallumGiCascadeValid%2$d =
                                    metallumGiKnownSupport%2$d > 0.0;
                            }
                        }
                    }
                    """,
                    GiReceiverBindingAbi.PARAMS_BLOCK,
                    cascade,
                    GiReceiverBindingAbi.SH_RED_SAMPLER,
                    GiReceiverBindingAbi.SH_GREEN_SAMPLER,
                    GiReceiverBindingAbi.SH_BLUE_SAMPLER,
                    GiReceiverBindingAbi.CONFIDENCE_SAMPLER,
                    INWARD_SURFACE_EPSILON,
                    MAX_SPARSE_RECIPROCAL
            ));
        }
        return source.toString().stripTrailing();
    }

    private static Result validate(final Stage stage, final String source) {
        if (countOccurrences(source, "// " + MARKER) != 1) {
            return new Result(source, false, "G6 shader marker is missing or repeated");
        }
        if (stage == Stage.VERTEX) {
            for (String sampler : GiReceiverBindingAbi.samplerNames()) {
                if (countOccurrences(source, "uniform sampler3D " + sampler + ";") != 1) {
                    return new Result(source, false, "G6 sampler is missing: " + sampler);
                }
            }
            for (int cascade = 0; cascade < 3; cascade++) {
                if (!hasSampleableFootprintGate(source, cascade)) {
                    return new Result(source, false,
                            "G6 vertex receiver sampleable-footprint gate is incomplete");
                }
            }
            if (countOccurrences(source, "out vec4 " + GiReceiverBindingAbi.VARYING + ";") != 1
                    || countOccurrences(source, GiReceiverBindingAbi.PARAMS_BLOCK
                    + ".receiverState.z == " + GiLiveLayout.ABI_VERSION + "u;") != 1
                    || !source.contains("cascadeOrigins[3]")
                    || !source.contains("cascadeScaleAndCellSize[3]")
                    || !source.contains("sampleableBrickMasks[3]")
                    || !source.contains("fineTopologyOrigins[3]")
                    || !source.contains("binding = 28") || !source.contains("binding = 29")
                    || countOccurrences(source, "metallumGiCoarseFaceAccessible(") != 4
                    || !source.contains("receiverState.x & (1u << 2)")
                    || !source.contains("mix(metallumGiBlended, metallumGiCascadeValue0")
                    || !source.contains("metallumGiCascadeFade0 * metallumGiKnownSupport0")
                    || !source.contains("metallumGiCascadeFade1 * metallumGiKnownSupport1")
                    || !source.contains("mix(metallumGiBlended, metallumGiCascadeValue2")
                    || !source.contains("metallumGiCascadeFade2 * metallumGiKnownSupport2")
                    || countOccurrences(source, "// METALLUM_GI_COVERAGE_PREMULTIPLIED_V1") != 1
                    || !source.contains("metallumGiCascadeValue0.a = 1.0;")
                    || !source.contains("metallumGiCascadeValue1.a = 1.0;")
                    || !source.contains("metallumGiCascadeValue2.a = 1.0;")
                    || source.contains(": metallumGiCascadeValue0;")
                    || source.contains(": metallumGiCascadeValue1;")
                    || source.contains("metallumGiBlended = metallumGiCascadeValue2;")
                    || !source.contains("metallumGiCascadeValid0 =")
                    || !source.contains("metallumGiKnownSupport0 > 0.0")
                    || !source.contains("metallumGiCascadeValid1 =")
                    || !source.contains("metallumGiKnownSupport1 > 0.0")
                    || !source.contains("metallumGiCascadeValid2 =")
                    || !source.contains("metallumGiKnownSupport2 > 0.0")
                    || countOccurrences(source, "metallumGiPackedFaceWord") < 12
                    || countOccurrences(source, "texelFetch(" + GiReceiverBindingAbi.SH_RED_SAMPLER) != 3
                    || countOccurrences(source, "texelFetch(" + GiReceiverBindingAbi.SH_GREEN_SAMPLER) != 3
                    || countOccurrences(source, "texelFetch(" + GiReceiverBindingAbi.SH_BLUE_SAMPLER) != 3
                    || countOccurrences(source, "texelFetch(" + GiReceiverBindingAbi.CONFIDENCE_SAMPLER) != 3
                    || countOccurrences(source, "1u << metallumGiFaceIndex") != 3
                    || countOccurrences(source, "min(1.0 / metallumGiSurfaceCoverage") != 3
                    || countOccurrences(source, "- metallumGiFaceNormal * "
                    + INWARD_SURFACE_EPSILON) != ("sample_uv".equals(visualProbeComponent()) ? 4 : 3)
                    || !source.contains("((a_Position.x >> 30u) & 3u)")) {
                return new Result(source, false, "G6 vertex receiver structure is incomplete");
            }
        } else if (countOccurrences(source,
                "in vec4 " + GiReceiverBindingAbi.VARYING + ";") != 1
                || source.contains("sampler3D " + GiReceiverBindingAbi.SH_RED_SAMPLER)
                || !source.contains("vec3 diffuse = metallumGiFallbackAmbient;")
                || !source.contains("diffuse = metallumGiFallbackAmbient")
                || countOccurrences(source, "float metallumGiStyleStrength = "
                        + styleStrengthExpression() + "; // " + STYLE_STRENGTH_MARKER) != 1
                || (source.contains(DIAGNOSTIC_GAIN_MARKER)
                        ? countOccurrences(source, "+ metallumGiIncomingAmbient * 5.0; // " + DIAGNOSTIC_GAIN_MARKER) != 1
                                || countOccurrences(source, DIAGNOSTIC_GAIN_MARKER) != 1
                                || source.contains(GAMEPLAY_GAIN_MARKER)
                        : source.contains(GAMEPLAY_GAIN_MARKER)
                                ? countOccurrences(source, "+ metallumGiIncomingAmbient * 3.0 * metallumGiStyleStrength; // " + GAMEPLAY_GAIN_MARKER) != 1
                                        || countOccurrences(source, GAMEPLAY_GAIN_MARKER) != 1
                                : countOccurrences(source, "+ metallumGiIncomingAmbient;") != 1)
                || countOccurrences(source, "+ metallumGiIncomingAmbient") != 1
                || source.contains("metallumGiIncomingAmbient * metallumGiConfidence")) {
            return new Result(source, false, "G6 fragment receiver structure is incomplete");
        }
        return new Result(source, true, "none");
    }

    private static String styleStrengthExpression() {
        return "(metallumEnvironment.materialContract.x == "
                + EnvironmentShadowBindingAbi.MATERIAL_CONTRACT_VERSION + "u ? "
                + "clamp(metallumEnvironment.styleLightingAndSss.x, 0.0, 1.25) : 1.0)";
    }

    private static String bounceSaturationExpression() {
        return "(metallumEnvironment.materialContract.x == "
                + EnvironmentShadowBindingAbi.MATERIAL_CONTRACT_VERSION + "u ? "
                + "clamp(metallumEnvironment.styleSurfaceAndWave.x, 0.0, 2.0) : 1.0)";
    }

    private static boolean hasSampleableFootprintGate(final String source, final int cascade) {
        String suffix = Integer.toString(cascade);
        return source.contains("vec3 metallumGiSampleCell" + suffix + " = clamp(")
                && source.contains("uvec3 metallumGiFootprintMinCell" + suffix
                + " = uvec3(clamp(floor(")
                && source.contains("uvec3 metallumGiFootprintMaxCell" + suffix
                + " = uvec3(clamp(ceil(")
                && source.contains("for (uint metallumGiBrickZ" + suffix + " =")
                && source.contains("for (uint metallumGiBrickY" + suffix + " =")
                && source.contains("for (uint metallumGiBrickX" + suffix + " =")
                && source.contains("uint metallumGiFootprintBrickId" + suffix + " =")
                && source.contains("uint metallumGiFootprintSampleableWord" + suffix + " =")
                && source.contains("&& (metallumGiFootprintSampleableWord" + suffix)
                && source.contains("if (metallumGiFootprintSampleable" + suffix + ")");
    }

    /** CPU mirror of the exact brick footprint consumed by one trilinear receiver lookup. */
    static long exactTrilinearFootprintMask(
            final double localX, final double localY, final double localZ
    ) {
        int[] min = new int[3];
        int[] max = new int[3];
        double[] local = {localX, localY, localZ};
        for (int axis = 0; axis < local.length; axis++) {
            if (!Double.isFinite(local[axis]) || local[axis] < 0.0 || local[axis] >= 1.0) {
                throw new IllegalArgumentException(
                        "G6 trilinear footprint coordinate is outside the cascade"
                );
            }
            double sampleCell = Math.clamp(local[axis] * 32.0, 0.5, 31.5);
            double texelCoordinate = sampleCell - 0.5;
            min[axis] = Math.clamp((int) Math.floor(texelCoordinate), 0, 31) >> 3;
            max[axis] = Math.clamp((int) Math.ceil(texelCoordinate), 0, 31) >> 3;
        }
        long footprint = 0L;
        for (int z = min[2]; z <= max[2]; z++) {
            for (int y = min[1]; y <= max[1]; y++) {
                for (int x = min[0]; x <= max[0]; x++) {
                    footprint |= 1L << ((z * 4 + y) * 4 + x);
                }
            }
        }
        return footprint;
    }

    private static String replaceExactlyOnce(
            final String source, final String target, final String replacement
    ) {
        int first = source.indexOf(target);
        if (first < 0 || source.indexOf(target, first + target.length()) >= 0) return null;
        return source.substring(0, first) + replacement + source.substring(first + target.length());
    }

    private static int countOccurrences(final String source, final String token) {
        int count = 0;
        int cursor = 0;
        while ((cursor = source.indexOf(token, cursor)) >= 0) {
            count++;
            cursor += token.length();
        }
        return count;
    }
}
