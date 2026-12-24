package com.metallum.client.gi.live;

import com.metallum.client.gi.receiver.GiReceiverBindingAbi;
import com.metallum.client.gi.receiver.GiReceiverLayout;
import com.metallum.client.gi.receiver.GiReceiverMath;
import com.metallum.client.hdr.MetallumMaterialShaderPatcher;
import com.metallum.client.lighting.TerrainEnvironmentSpecialization;
import com.metallum.client.lighting.shader.AdvancedDirectLightingShaderPatcher;
import com.metallum.client.renderer.GlobalIlluminationMode;
import com.metallum.client.renderer.LightingModel;
import com.metallum.client.renderer.RendererConfig;
import com.mojang.blaze3d.preprocessor.GlslPreprocessor;
import com.mojang.blaze3d.shaders.ShaderType;
import com.mojang.blaze3d.vulkan.glsl.GlslCompiler;
import com.mojang.blaze3d.vulkan.glsl.IntermediaryShaderModule;
import com.mojang.blaze3d.vulkan.glsl.ShaderCompileException;
import net.minecraft.client.renderer.ShaderDefines;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.spvc.Spvc;

import java.io.IOException;
import java.io.InputStream;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Source and real generated-MSL proof for the production three-cascade G6 receiver. */
public final class GiLiveReceiverSourceChainTests {
    private static final String SODIUM_NAMESPACE = "sodium";
    private static final String SODIUM_TERRAIN = "blocks/block_layer_opaque";
    private static final String INVERSE_PI = "0.31830988618";

    private GiLiveReceiverSourceChainTests() {
    }

    public static void main(final String[] arguments) throws Exception {
        if (arguments.length == 1 && arguments[0].equals("--isolated-component")) {
            testRealComponentGeneratedMsl();
            return;
        }
        testDefaultOffAndFailClosedPatchAdmission();
        testDiagnosticReceiverGain();
        com.metallum.client.renderer.GiDiagnosticModeTests.main(new String[0]);
        testSparseSurfaceNormalization();
        testThreeCascadeVertexOnlySourceContract();
        testCarrierFailureAndReflectionCoexistence();
        testReceiverAbiMatchesNativeParams();
        testGeometryEditRetainsReceiverHistory();
        testSourceTickAndSteadyAllocationGuards();
        testTerminalFailClosedPublicationGuards();
        testPhysicalScrollBasisAdmissionGuard();
        testRealGeneratedMslForEveryTerrainFlavor();
        testIsolatedComponentProcesses();
        System.out.println("G6 live receiver source-chain tests passed");
    }

    private static void testPhysicalScrollBasisAdmissionGuard() throws Exception {
        String coordinator = Files.readString(Path.of(
                "src/main/java/com/metallum/client/gi/live/GiLiveCoordinator.java"));
        String classification = slice(coordinator,
                "private GiLiveUpdateClass classifyObservation(",
                "private boolean hasCompatibleReceiverCascade(");
        require(classification.indexOf("if (!hasCompatibleReceiverCascade(field))") >= 0
                        && classification.indexOf("if (!hasCompatibleReceiverCascade(field))")
                        < classification.indexOf("boolean originsChanged"),
                "physical grid overlap must be checked before per-observation scroll admission");
        require(!classification.contains("BRICK_EDGE_CELLS")
                        && !classification.contains("boundedScroll")
                        && classification.contains("return GiLiveUpdateClass.SCROLL;"),
                "safe multi-brick displacement must use physical overlap, not one-brick observations");
        String transition = slice(coordinator, "private void beginObservedUpdate(",
                "private void beginRetainedProvisionalOverlap(");
        require(transition.contains("&& hasCompatibleReceiverCascade(field)")
                        && transition.indexOf("classifyObservation(")
                        < transition.indexOf("shouldRetainPendingBasis("),
                "source/environment overlap cannot retain an incompatible physical basis");
        String component = slice(coordinator, "static boolean physicalScrollComponentCompatible(",
                "/** Environment irradiance changes");
        require(component.contains("long delta = (long) nextOrigin - physicalOrigin;")
                        && component.contains("delta % cellSize == 0")
                        && component.contains("Math.abs(delta / cellSize) < 32L"),
                "physical scroll guard must match native alignment and strict 32-cell range");
        require(coordinator.contains("reportRejectedAdmission(status, epoch, 0, true, true, true);")
                        && coordinator.contains("reportRejectedAdmission(status, epoch, cascade, prepare,")
                        && coordinator.contains("static boolean nativeSubmissionAccepted(final int status)")
                        && count(coordinator, "if (!nativeSubmissionAccepted(status))") == 2,
                "both remap-only and transport rejection paths require failure receipts");
        String planning = slice(coordinator, "private void computeProvisionalMasks(",
                "private void computePhysicalScrollPlan(");
        int fullRebuild = planning.indexOf("this.requiredMasks[cascade] = GiLiveLayout.ALL_BRICKS_MASK;");
        int preservedRemap = planning.indexOf(
                "if (this.observed && this.preserveExact) computePhysicalScrollPlan(field);");
        require(fullRebuild >= 0 && preservedRemap > fullRebuild
                        && planning.indexOf("return;", fullRebuild) > preservedRemap,
                "preserved environment rebuild must carry physical scroll flags before returning");
        String nativeSource = Files.readString(Path.of("src/main/native/gi/GiLive.swift"));
        String retainedGuard = slice(nativeSource,
                "guard dxBlocks == 0, dyBlocks == 0, dzBlocks == 0,",
                "retainedExact = retainedExactBrickMasks[cascade]");
        require(retainedGuard.contains("return metallumGiTransportStatusRejected")
                        && retainedGuard.contains("G6 live reject retained origin mismatch")
                        && !retainedGuard.contains("retainedExactBrickMasks[cascade] == 0"),
                "native same-grid admission must reject displaced exact origins even with mask zero");
    }

    private static void testDiagnosticReceiverGain() throws Exception {
        var normal = GiLiveReceiverShaderPatcher.patch(GiLiveReceiverShaderPatcher.Stage.FRAGMENT,
                fragmentSource(), GlobalIlluminationMode.DYNAMIC);
        var amplified = GiLiveReceiverShaderPatcher.patch(GiLiveReceiverShaderPatcher.Stage.FRAGMENT,
                fragmentSource(), GlobalIlluminationMode.DYNAMIC_DIAGNOSTIC_5X);
        require(normal.success() && amplified.success(), "normal/diagnostic source admitted");
        String expected = normal.source().replace("+ metallumGiIncomingAmbient * 3.0 * metallumGiStyleStrength; // "
                        + GiLiveReceiverShaderPatcher.GAMEPLAY_GAIN_MARKER,
                "+ metallumGiIncomingAmbient * 5.0; // " + GiLiveReceiverShaderPatcher.DIAGNOSTIC_GAIN_MARKER);
        require(amplified.source().equals(expected), "diagnostic differs only at final indirect add");
        require(count(normal.source(), "metallumGiIncomingAmbient * 3.0") == 1
                        && count(normal.source(), GiLiveReceiverShaderPatcher.GAMEPLAY_GAIN_MARKER) == 1
                        && count(normal.source(), GiLiveReceiverShaderPatcher.STYLE_STRENGTH_MARKER) == 1
                        && normal.source().contains("clamp(metallumEnvironment.styleLightingAndSss.x, 0.0, 1.25)"),
                "gameplay scales only the final indirect add by the uniform style GI strength after the incoming clamp");
        var normalAgain = GiLiveReceiverShaderPatcher.patch(GiLiveReceiverShaderPatcher.Stage.FRAGMENT,
                normal.source(), GlobalIlluminationMode.DYNAMIC);
        require(normalAgain.success() && normalAgain.source().equals(normal.source()), "gameplay idempotence prevents9x");
        require(!GiLiveReceiverShaderPatcher.patch(GiLiveReceiverShaderPatcher.Stage.FRAGMENT,
                normal.source().replace("metallumGiIncomingAmbient * 3.0", "metallumGiIncomingAmbient * 9.0"),
                GlobalIlluminationMode.DYNAMIC).success(), "tampered gameplay gain fails closed");
        require(!GiLiveReceiverShaderPatcher.patch(GiLiveReceiverShaderPatcher.Stage.FRAGMENT,
                amplified.source().replace("metallumGiIncomingAmbient * 5.0", "metallumGiIncomingAmbient * 15.0"),
                GlobalIlluminationMode.DYNAMIC_DIAGNOSTIC_5X).success(), "diagnostic is absolute5x, never15x");
        require(normal.source().indexOf("max(" + GiReceiverBindingAbi.VARYING + ".rgb, vec3(0.0))")
                        < normal.source().indexOf("metallumGiIncomingAmbient * 3.0"), "clamp precedes gameplay gain");
        var physical = GiLiveReceiverShaderPatcher.patch(GiLiveReceiverShaderPatcher.Stage.FRAGMENT,
                fragmentSource(), GlobalIlluminationMode.OFF);
        require(physical.success() && normal.source().equals(physical.source().replace(
                        "+ metallumGiIncomingAmbient;", "+ metallumGiIncomingAmbient * 3.0 * metallumGiStyleStrength; // "
                                + GiLiveReceiverShaderPatcher.GAMEPLAY_GAIN_MARKER)),
                "gameplay changes only final indirect; physical oracle/fallback/direct/emission retained");
        require(!GiLiveReceiverShaderPatcher.patch(GiLiveReceiverShaderPatcher.Stage.FRAGMENT,
                physical.source(), GlobalIlluminationMode.DYNAMIC).success(), "legacy unscaled cached shader requires rebuild");
        var twice = GiLiveReceiverShaderPatcher.patch(GiLiveReceiverShaderPatcher.Stage.FRAGMENT,
                amplified.source(), GlobalIlluminationMode.DYNAMIC_DIAGNOSTIC_5X);
        require(twice.success() && twice.source().equals(amplified.source()), "gain idempotence prevents25x");
        require(!GiLiveReceiverShaderPatcher.patch(GiLiveReceiverShaderPatcher.Stage.FRAGMENT,
                amplified.source(), GlobalIlluminationMode.DYNAMIC).success(), "mode mismatch requires rebuild");
        require(GiLiveReceiverShaderPatcher.patch(GiLiveReceiverShaderPatcher.Stage.VERTEX,
                basicVertexSource(), GlobalIlluminationMode.DYNAMIC).source().equals(
                GiLiveReceiverShaderPatcher.patch(GiLiveReceiverShaderPatcher.Stage.VERTEX,
                        basicVertexSource(), GlobalIlluminationMode.DYNAMIC_DIAGNOSTIC_5X).source()),
                "vertex/sampler/cascade input unchanged");
        String raw = preprocess(SODIUM_NAMESPACE, SODIUM_TERRAIN, MetallumMaterialShaderPatcher.Stage.FRAGMENT);
        var material = MetallumMaterialShaderPatcher.patch(SODIUM_NAMESPACE, SODIUM_TERRAIN,
                MetallumMaterialShaderPatcher.Stage.FRAGMENT, raw);
        var advanced = AdvancedDirectLightingShaderPatcher.patch(SODIUM_NAMESPACE, SODIUM_TERRAIN,
                MetallumMaterialShaderPatcher.Stage.FRAGMENT, LightingModel.ADVANCED,
                material.source(), TerrainEnvironmentSpecialization.FULL, false);
        var actual = GiLiveReceiverShaderPatcher.patch(GiLiveReceiverShaderPatcher.Stage.FRAGMENT,
                advanced.source(), GlobalIlluminationMode.DYNAMIC_DIAGNOSTIC_5X);
        require(material.success() && advanced.success() && actual.success(), "actual diagnostic fragment admission");
        require(count(actual.source(), "metallumGiIncomingAmbient * 5.0") == 1
                && exactlyOneRhoOverPiAfterGiComposition(actual.source()), "one gain/one albedo composition");
        String msl = compileToMsl(actual.source(), ShaderType.FRAGMENT,
                ShaderDefines.builder().define("USE_VERTEX_COMPRESSION").define("USE_FOG").build());
        require(msl.contains("5.0"), "actual diagnostic GLSL-SPIRV-MSL multiplier survives");
        var actualGameplay = GiLiveReceiverShaderPatcher.patch(GiLiveReceiverShaderPatcher.Stage.FRAGMENT,
                advanced.source(), GlobalIlluminationMode.DYNAMIC);
        require(actualGameplay.success() && count(actualGameplay.source(), "metallumGiIncomingAmbient * 3.0") == 1
                        && count(actualGameplay.source(), GiLiveReceiverShaderPatcher.STYLE_STRENGTH_MARKER) == 1
                        && exactlyOneRhoOverPiAfterGiComposition(actualGameplay.source()), "actual gameplay gain/receiver Lambert once");
        String gameplayMsl = compileToMsl(actualGameplay.source(), ShaderType.FRAGMENT,
                ShaderDefines.builder().define("USE_VERTEX_COMPRESSION").define("USE_FOG").build());
        require(gameplayMsl.contains("3.0"), "actual gameplay GLSL-SPIRV-MSL multiplier survives");
    }

    private static void testIsolatedComponentProcesses() throws Exception {
        for (String component : new String[]{"carrier", "irradiance", "sample_uv", "normal", "world_position"}) {
            ProcessBuilder process = new ProcessBuilder(
                    Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "--enable-native-access=ALL-UNNAMED", "-cp", System.getProperty("java.class.path"),
                    GiLiveReceiverSourceChainTests.class.getName(), "--isolated-component");
            process.environment().put("METALLUM_BENCHMARK", "1");
            process.environment().put("METALLUM_GI_VISUAL_IMAGE_PROBE", "1");
            process.environment().put("METALLUM_GI_VISUAL_COMPONENT", component);
            require(process.inheritIO().start().waitFor() == 0,
                    "isolated component generated MSL failed: " + component);
        }
    }

    private static void testRealComponentGeneratedMsl() throws Exception {
        String component = GiLiveReceiverShaderPatcher.visualProbeComponent();
        require(component != null, "component test requires its explicit isolated environment");
        String vertexMsl = null;
        String fragmentMsl = null;
        for (MetallumMaterialShaderPatcher.Stage stage : MetallumMaterialShaderPatcher.Stage.values()) {
            String input = preprocess(SODIUM_NAMESPACE, SODIUM_TERRAIN, stage);
            MetallumMaterialShaderPatcher.Result material = MetallumMaterialShaderPatcher.patch(
                    SODIUM_NAMESPACE, SODIUM_TERRAIN, stage, input);
            AdvancedDirectLightingShaderPatcher.Result advanced = AdvancedDirectLightingShaderPatcher.patch(
                    SODIUM_NAMESPACE, SODIUM_TERRAIN, stage, LightingModel.ADVANCED,
                    material.source(), TerrainEnvironmentSpecialization.FULL, false);
            GiLiveReceiverShaderPatcher.Result live = GiLiveReceiverShaderPatcher.patch(
                    stage == MetallumMaterialShaderPatcher.Stage.VERTEX
                            ? GiLiveReceiverShaderPatcher.Stage.VERTEX : GiLiveReceiverShaderPatcher.Stage.FRAGMENT,
                    advanced.source());
            require(material.success() && advanced.success() && live.success(),
                    component + " real terrain source rejected: " + live.failureReason());
            if (stage == MetallumMaterialShaderPatcher.Stage.VERTEX) {
                int inward = count(live.source(), "- metallumGiFaceNormal * 0.0009765625");
                require(inward == (component.equals("sample_uv") ? 4 : 3),
                        component + " unexpectedly changed production sample coordinates");
                if (component.equals("normal")) require(live.source().contains(
                        "vec4(0.5 * (metallumGiFaceNormal + vec3(1.0)), 1.0)"), "normal output differs");
                if (component.equals("sample_uv")) require(live.source().contains(
                        "vec4(clamp((metallumGiCameraRelativePosition "
                                + "- metallumGiFaceNormal * 0.0009765625 + vec3(metallumGiCameraBlock - "
                                + "metallumGiReceiver.cascadeOrigins[0].xyz)) * "
                                + "metallumGiReceiver.cascadeScaleAndCellSize[0].xyz, "
                                + "vec3(0.5 / 32.0), vec3(31.5 / 32.0)), 1.0)"),
                        "sample UV diagnostic lost camera-relative integer-origin mapping");
                if (component.equals("world_position")) require(live.source().contains(
                        "vec4(vec3(metallumGiCameraBlock) + metallumGiCameraRelativePosition, 1.0)"),
                        "signed world position output differs");
            } else {
                require(live.source().lastIndexOf("fragColor = vec4(" + GiReceiverBindingAbi.VARYING + ".rgb, 1.0);")
                                > live.source().lastIndexOf("discard;"),
                        component + " does not overwrite primary fragment RGB after material cutout");
            }
            String msl = compileToMsl(live.source(), stage == MetallumMaterialShaderPatcher.Stage.VERTEX
                    ? ShaderType.VERTEX : ShaderType.FRAGMENT,
                    ShaderDefines.builder().define("USE_VERTEX_COMPRESSION").define("USE_FOG")
                            .define("ALPHA_CUTOUT", 0.5F).build());
            if (stage == MetallumMaterialShaderPatcher.Stage.VERTEX) vertexMsl = msl;
            else fragmentMsl = msl;
        }
        require(vertexMsl != null && fragmentMsl != null
                        && vertexMsl.contains(GiReceiverBindingAbi.VARYING)
                        && fragmentMsl.contains("in." + GiReceiverBindingAbi.VARYING),
                component + " generated MSL lost vertex→fragment component transport");
        System.out.println("GI_G6_COMPONENT_GENERATED_MSL component=" + component
                + " vertex_sha256=" + sha256(vertexMsl) + " fragment_sha256=" + sha256(fragmentMsl));
    }

    private static void testSparseSurfaceNormalization() {
        require(GiReceiverMath.MAX_SPARSE_SURFACE_RECIPROCAL == 8.0F
                        && GiReceiverMath.sparseSurfaceReciprocal(1.0F) == 1.0F
                        && GiReceiverMath.sparseSurfaceReciprocal(0.125F) == 8.0F,
                "G6 sparse filter no longer preserves all-valid and one-of-eight support");
        require(close(GiReceiverMath.normalizeSparseComponent(0.25F, 0.125F), 2.0F)
                        && close(GiReceiverMath.normalizeSparseComponent(-0.125F, 0.125F), -1.0F)
                        && close(GiReceiverMath.normalizeSparseConfidence(0.1F, 0.125F), 0.8F),
                "G6 sparse filter did not remove AIR-zero dilution exactly once");
        require(GiReceiverMath.sparseSurfaceReciprocal(Math.nextDown(0.125F)) == 8.0F
                        && GiReceiverMath.sparseSurfaceReciprocal(0.001F) == 8.0F
                        && GiReceiverMath.sparseSurfaceReciprocal(0.0F) == 0.0F
                        && GiReceiverMath.sparseSurfaceReciprocal(Float.NaN) == 0.0F
                        && GiReceiverMath.sparseSurfaceReciprocal(Float.POSITIVE_INFINITY) == 0.0F
                        && GiReceiverMath.sparseSurfaceReciprocal(1.0001F) == 0.0F
                        && GiReceiverMath.normalizeSparseComponent(Float.NaN, 1.0F) == 0.0F
                        && GiReceiverMath.normalizeSparseConfidence(0.5F, 0.0F) == 0.0F,
                "G6 sparse filter is discontinuous or amplified malformed surface coverage");
    }

    private static void testDefaultOffAndFailClosedPatchAdmission() {
        RendererConfig defaults = RendererConfig.defaults();
        require(!defaults.improvedLighting()
                        && defaults.globalIllumination() == GlobalIlluminationMode.OFF,
                "renderer defaults no longer keep production GI off");
        require(!basicVertexSource().contains(GiLiveReceiverShaderPatcher.MARKER)
                        && !fragmentSource().contains(GiLiveReceiverShaderPatcher.MARKER)
                        && !basicVertexSource().contains(GiReceiverBindingAbi.PARAMS_BLOCK)
                        && !fragmentSource().contains(GiReceiverBindingAbi.VARYING),
                "unpatched/default-off terrain source retained G6 work");

        GiLiveReceiverShaderPatcher.Result missingAdmission =
                GiLiveReceiverShaderPatcher.patch(
                        GiLiveReceiverShaderPatcher.Stage.VERTEX,
                        basicVertexSource().replace(
                                "// METALLUM_ADVANCED_DIRECT_LIGHTING_V1", ""
                        )
                );
        require(!missingAdmission.success()
                        && missingAdmission.failureReason().contains("requires an admitted"),
                "G6 patched a terrain shader without Advanced admission");

        String duplicateAnchor = basicVertexSource().replace(
                "out float metallumSkyVisibility;",
                "out float metallumSkyVisibility;\nout float metallumSkyVisibility;"
        );
        GiLiveReceiverShaderPatcher.Result ambiguous = GiLiveReceiverShaderPatcher.patch(
                GiLiveReceiverShaderPatcher.Stage.VERTEX, duplicateAnchor
        );
        require(!ambiguous.success()
                        && ambiguous.source().equals(duplicateAnchor)
                        && ambiguous.failureReason().contains("anchor changed"),
                "G6 did not fail closed on an ambiguous varying anchor");
        require(!GiLiveReceiverShaderPatcher.patch(null, basicVertexSource()).success()
                        && !GiLiveReceiverShaderPatcher.patch(
                        GiLiveReceiverShaderPatcher.Stage.FRAGMENT, null).success(),
                "G6 accepted a missing shader stage/source");
    }

    private static void testThreeCascadeVertexOnlySourceContract() {
        GiLiveReceiverShaderPatcher.Result vertex = GiLiveReceiverShaderPatcher.patch(
                GiLiveReceiverShaderPatcher.Stage.VERTEX, basicVertexSource()
        );
        GiLiveReceiverShaderPatcher.Result fragment = GiLiveReceiverShaderPatcher.patch(
                GiLiveReceiverShaderPatcher.Stage.FRAGMENT, fragmentSource()
        );
        require(vertex.success(), "G6 vertex patch failed: " + vertex.failureReason());
        require(fragment.success(), "G6 fragment patch failed: " + fragment.failureReason());

        require(count(vertex.source(), "// " + GiLiveReceiverShaderPatcher.MARKER) == 1
                        && count(fragment.source(),
                        "// " + GiLiveReceiverShaderPatcher.MARKER) == 1,
                "G6 patch marker is missing or repeated");
        require(count(vertex.source(), "texelFetch(") == 12,
                "G6 did not retain four statically bounded fetch sites per cascade");
        require(count(vertex.source(), "uvec2 sampleableBrickMasks[3];") == 1
                        && !fragment.source().contains("sampleableBrickMasks"),
                "G6 exact-visible brick masks are missing or escaped into fragment source");
        for (String sampler : GiReceiverBindingAbi.samplerNames()) {
            require(count(vertex.source(), "uniform sampler3D " + sampler + ";") == 1
                            && count(vertex.source(), "texelFetch(" + sampler + ",") == 3,
                    "G6 vertex source lost three bounded fetch sites for " + sampler);
            require(!fragment.source().contains("sampler3D " + sampler)
                            && !fragment.source().contains("texelFetch(" + sampler + ","),
                    "G6 fragment source retained 3D receiver resource " + sampler);
        }
        for (int cascade = 0; cascade < 3; cascade++) {
            String cascadeBlock = slice(
                    vertex.source(),
                    "vec3 metallumGiSurfacePosition" + cascade + " =",
                    cascade < 2
                            ? "vec3 metallumGiSurfacePosition" + (cascade + 1) + " ="
                            : GiReceiverBindingAbi.VARYING + " = vec4(0.0);"
            );
            String compact = normalizeWhitespace(cascadeBlock);
            String sampleCell = "metallumGiSampleCell" + cascade;
            String minCell = "metallumGiFootprintMinCell" + cascade;
            String maxCell = "metallumGiFootprintMaxCell" + cascade;
            String minBrick = "metallumGiFootprintMinBrick" + cascade;
            String maxBrick = "metallumGiFootprintMaxBrick" + cascade;
            String brick = "metallumGiFootprintBrickId" + cascade;
            String mask = "metallumGiSampleableMask" + cascade;
            String word = "metallumGiFootprintSampleableWord" + cascade;
            String sampleable = "metallumGiFootprintSampleable" + cascade;
            String confidenceCoverage = "metallumGiConfidenceCoverage" + cascade;
            String surfaceCoverage = "metallumGiSurfaceCoverage" + cascade;
            String knownSum = "metallumGiKnownSum" + cascade;
            String irradiance = "metallumGiIrradiance" + cascade;
            String faceIndex = "metallumGiFaceIndex" + cascade;
            String packedPair = "metallumGiPackedPair" + cascade;
            String tapWeight = "metallumGiTapWeight" + cascade;
            String tapEnergy = "metallumGiTapEnergy" + cascade;
            String coverageValid = "metallumGiCoverageValid" + cascade;
            String sparseScale = "metallumGiSparseScale" + cascade;
            int footprintStart = cascadeBlock.indexOf("vec3 " + sampleCell + " =");
            int exactGate = cascadeBlock.indexOf("if (" + sampleable + ") {");
            int exactOpenBrace = exactGate < 0 ? -1 : cascadeBlock.indexOf('{', exactGate);
            int exactCloseBrace = matchingBrace(cascadeBlock, exactOpenBrace);
            require(compact.contains("vec3 " + sampleCell + " = clamp( "
                            + cascade + " == 0 ? metallumGiLocal" + cascade
                            + " * 32.0 : floor(metallumGiLocal" + cascade
                            + " * 32.0) + vec3(0.5), vec3(0.5), vec3(31.5));")
                            && compact.contains("uvec3 " + minCell
                            + " = uvec3(clamp(floor( " + sampleCell
                            + " - vec3(0.5)), vec3(0.0), vec3(31.0)));")
                            && compact.contains("uvec3 " + maxCell
                            + " = uvec3(clamp(ceil( " + sampleCell
                            + " - vec3(0.5)), vec3(0.0), vec3(31.0)));")
                            && compact.contains("uvec3 " + minBrick + " = "
                            + minCell + " >> uvec3(3u);")
                            && compact.contains("uvec3 " + maxBrick + " = "
                            + maxCell + " >> uvec3(3u);")
                            && compact.contains("for (uint metallumGiBrickZ" + cascade
                            + " = " + minBrick + ".z;")
                            && compact.contains("for (uint metallumGiBrickY" + cascade
                            + " = " + minBrick + ".y;")
                            && compact.contains("for (uint metallumGiBrickX" + cascade
                            + " = " + minBrick + ".x;")
                            && compact.contains("uvec2 " + mask + " = "
                            + GiReceiverBindingAbi.PARAMS_BLOCK
                            + ".sampleableBrickMasks[" + cascade + "];")
                            && compact.contains("uint " + brick + " =")
                            && compact.contains("uint " + word + " = " + brick
                            + " < 32u ? " + mask + ".x : " + mask + ".y;")
                            && compact.contains("bool " + sampleable + " = true;")
                            && compact.contains(sampleable + " = " + sampleable + " && (" + word
                            + " & (1u << (" + brick + " & 31u))) != 0u;")
                            && compact.contains("for (int metallumGiTapZ" + cascade
                            + " = 0; metallumGiTapZ" + cascade + " < 2;")
                            && compact.contains("for (int metallumGiTapY" + cascade
                            + " = 0; metallumGiTapY" + cascade + " < 2;")
                            && compact.contains("for (int metallumGiTapX" + cascade
                            + " = 0; metallumGiTapX" + cascade + " < 2;")
                            && footprintStart >= 0 && exactGate > footprintStart
                            && exactCloseBrace > exactOpenBrace
                            && count(cascadeBlock.substring(
                            exactOpenBrace, exactCloseBrace), "texelFetch(") == 4
                            && compact.contains("if (" + faceIndex + " < 2u)")
                            && compact.contains("else if (" + faceIndex + " < 4u)"),
                    "G6 cascade " + cascade
                            + " does not sampleable-gate its bounded 2x2x2 face-filter footprint");
            require(count(vertex.source(),
                            "receiverState.x & (1u << " + cascade + ")") == 1
                            && count(vertex.source(),
                            "metallumGiCascadeValue" + cascade) >= 3
                            && count(vertex.source(),
                            "metallumGiCascadeValid" + cascade) >= 3
                            && compact.contains("vec3 metallumGiSurfacePosition" + cascade
                            + " = metallumGiCameraRelativePosition - metallumGiFaceNormal"
                            + " * 0.0009765625;")
                            && compact.contains("vec2 " + confidenceCoverage
                            + " = texelFetch(" + GiReceiverBindingAbi.CONFIDENCE_SAMPLER
                            + ", metallumGiAtlasCell" + cascade + ", 0).rg;")
                            && compact.contains("uint metallumGiFaceMask" + cascade
                            + " = uint(round(" + confidenceCoverage + ".g * 255.0));")
                            && compact.contains("if ((metallumGiFaceMask" + cascade
                            + " & (1u << " + faceIndex + ")) == 0u) continue;")
                            && compact.contains("uvec4 metallumGiHalfWords" + cascade
                            + " = uvec4(round(" + packedPair + " * 65535.0));")
                            && compact.contains(irradiance + " += " + tapEnergy
                            + " * " + tapWeight + ";")
                            && compact.contains(surfaceCoverage + " += " + tapWeight + ";")
                            && compact.contains(knownSum + " += " + confidenceCoverage
                            + ".r * " + tapWeight + ";")
                            && compact.contains("bool " + coverageValid
                            + " = metallumGiFinite" + cascade + " && " + surfaceCoverage
                            + " > 0.0 && " + surfaceCoverage + " <= 1.00001;")
                            && compact.contains("float " + sparseScale + " = "
                            + coverageValid + " ? min(1.0 / " + surfaceCoverage
                            + ", 8.0) : 0.0;")
                            && compact.contains(irradiance + " *= " + sparseScale + ";")
                            && compact.contains("metallumGiKnownSupport" + cascade
                            + " = " + coverageValid + " ? clamp(" + knownSum
                            + " * " + sparseScale + ", 0.0, 1.0) : 0.0;")
                            && compact.contains("metallumGiCascadeValid" + cascade
                            + " = metallumGiKnownSupport" + cascade + " > 0.0;"),
                    "G6 cascade " + cascade + " is absent or structurally incomplete");
        }
        require(vertex.source().contains("cascadeOrigins[3]")
                        && vertex.source().contains("cascadeScaleAndCellSize[3]")
                        && vertex.source().contains("metallumGiBlendedValid")
                        && vertex.source().contains(
                        "mix(metallumGiBlended, metallumGiCascadeValue0")
                        && vertex.source().contains(
                        "metallumGiCascadeFade0 * metallumGiKnownSupport0")
                        && vertex.source().contains(
                        "metallumGiCascadeFade1 * metallumGiKnownSupport1")
                        && count(vertex.source(),
                        "out vec4 " + GiReceiverBindingAbi.VARYING + ";") == 1,
                "G6 three-cascade blend/varying contract is incomplete");

        require(GiLiveReceiverShaderPatcher.combineCascadeSample(
                        8.0F, true, 0.0F, false, 1.0F, 0.0F) == 8.0F
                        && GiLiveReceiverShaderPatcher.combineCascadeSample(
                        8.0F, true, 0.0F, true, 1.0F, 0.25F) == 6.0F
                        && GiLiveReceiverShaderPatcher.combineCascadeSample(
                        8.0F, true, 2.0F, true, 1.0F, 1.0F) == 2.0F
                        && GiLiveReceiverShaderPatcher.combineCascadeSample(
                        0.0F, false, 2.0F, true, 1.0F, 0.01F) == 0.02F
                        && GiLiveReceiverShaderPatcher.combineCascadeSample(
                        8.0F, true, 2.0F, true, Float.NaN, 1.0F) == 8.0F,
                "G6 reliability handoff can replace stable coarse light with an unknown near sample");

        require(vertex.source().contains("// METALLUM_GI_COVERAGE_PREMULTIPLIED_V1")
                        && vertex.source().contains("metallumGiCascadeFade2 * metallumGiKnownSupport2")
                        && vertex.source().contains("mix(metallumGiBlended, metallumGiCascadeValue2")
                        && !vertex.source().contains("metallumGiBlended = metallumGiCascadeValue2;")
                        && !vertex.source().contains(": metallumGiCascadeValue0;")
                        && !vertex.source().contains(": metallumGiCascadeValue1;"),
                "G6 missing coarser/outer support bypasses spatial coverage fade");
        require(GiLiveReceiverShaderPatcher.combineCascadeSample(0,false,8,true,0,1)==0
                        && GiLiveReceiverShaderPatcher.combineCascadeSample(0,false,8,true,.5F,1)==4
                        && GiLiveReceiverShaderPatcher.combineCascadeSample(0,false,8,true,1,1)==8
                        && GiLiveReceiverShaderPatcher.combineCascadeSample(0,false,8,true,1,.25F)==2
                        && GiLiveReceiverShaderPatcher.combineCascadeSample(0,false,8,true,1,0)==0
                        && GiLiveReceiverShaderPatcher.combineCascadeSample(8,true,0,true,0,1)==8
                        && GiLiveReceiverShaderPatcher.combineCascadeSample(8,true,0,false,1,1)==8,
                "G6 field boundary must converge to existing far ambient without amplifying partial support");
        float previous = -1;
        for (int step=0; step<=1000; step++) {
            float coverage=step/1000F;
            float value=GiLiveReceiverShaderPatcher.combineCascadeSample(0,false,8,true,coverage,1);
            require(value>=previous && value>=0 && value<=8,"G6 outer support ramp is non-monotone or amplifies energy");
            previous=value;
            float chain=GiLiveReceiverShaderPatcher.combineCascadeSample(value,true,2,true,coverage,.5F);
            require(chain>=Math.min(value,2)-.000001F && chain<=Math.max(value,2)+.000001F,
                    "G6 cascade transition exceeds the convex energy envelope");
        }
        String outerFadeCorrupted=vertex.source().replace(
                "metallumGiCascadeFade2 * metallumGiKnownSupport2", "1.0 /* outer fade removed */");
        require(!GiLiveReceiverShaderPatcher.patch(GiLiveReceiverShaderPatcher.Stage.VERTEX,outerFadeCorrupted).success(),
                "G6 idempotent validator admits an unfaded outer-field hard edge");

        require(!fragment.source().contains("sampler3D")
                        && !fragment.source().contains("textureLod(")
                        && count(fragment.source(),
                        "in vec4 " + GiReceiverBindingAbi.VARYING + ";") == 1
                        && count(fragment.source(), INVERSE_PI) == 1
                        && count(fragment.source(),
                        "return albedo * diffuse * " + INVERSE_PI + ";") == 1
                        && fragment.source().contains(
                        "vec3 diffuse = metallumGiFallbackAmbient;")
                        && fragment.source().contains(
                        "if (metallumGiConfidence > 0.0)")
                        && fragment.source().contains(
                        "diffuse = metallumGiFallbackAmbient")
                        && fragment.source().contains("+ metallumGiIncomingAmbient;")
                        && !fragment.source().contains(
                        "metallumGiIncomingAmbient * metallumGiConfidence")
                        && !fragment.source().contains(
                        "metallumGiIncomingAmbient * " + INVERSE_PI),
                "G6 fragment lost its exactly-once rho/pi or fallback composition");

        GiLiveReceiverShaderPatcher.Result vertexAgain = GiLiveReceiverShaderPatcher.patch(
                GiLiveReceiverShaderPatcher.Stage.VERTEX, vertex.source()
        );
        GiLiveReceiverShaderPatcher.Result fragmentAgain = GiLiveReceiverShaderPatcher.patch(
                GiLiveReceiverShaderPatcher.Stage.FRAGMENT, fragment.source()
        );
        require(vertexAgain.success() && fragmentAgain.success()
                        && vertexAgain.source().equals(vertex.source())
                        && fragmentAgain.source().equals(fragment.source()),
                "G6 patch is not byte-idempotent");

        String missingExactGate = vertex.source().replace(
                "if (metallumGiFootprintSampleable1)",
                "if (true /* sampleable gate removed */)"
        );
        GiLiveReceiverShaderPatcher.Result corrupted = GiLiveReceiverShaderPatcher.patch(
                GiLiveReceiverShaderPatcher.Stage.VERTEX, missingExactGate
        );
        require(!corrupted.success()
                        && corrupted.source().equals(missingExactGate)
                        && corrupted.failureReason().contains("sampleable-footprint gate"),
                "G6 idempotent validation did not fail closed after a sampleable gate was lost");

        String missingFootprintBit = vertex.source().replace(
                "&& (metallumGiFootprintSampleableWord1",
                "&& (metallumGiSampleableMask1.x /* sampleable footprint bit removed */"
        );
        GiLiveReceiverShaderPatcher.Result bitCorrupted = GiLiveReceiverShaderPatcher.patch(
                GiLiveReceiverShaderPatcher.Stage.VERTEX, missingFootprintBit
        );
        require(!bitCorrupted.success()
                        && bitCorrupted.source().equals(missingFootprintBit)
                        && bitCorrupted.failureReason().contains("sampleable-footprint gate"),
                "G6 idempotent validation admitted a footprint loop without sampleable-bit proof");

        String missingConfidenceValidity = vertex.source().replace(
                "metallumGiKnownSupport1 > 0.0",
                "true /* confidence validity removed */"
        );
        GiLiveReceiverShaderPatcher.Result confidenceCorrupted =
                GiLiveReceiverShaderPatcher.patch(
                        GiLiveReceiverShaderPatcher.Stage.VERTEX,
                        missingConfidenceValidity
                );
        require(!confidenceCorrupted.success()
                        && confidenceCorrupted.source().equals(missingConfidenceValidity)
                        && confidenceCorrupted.failureReason().contains(
                        "structure is incomplete"),
                "G6 idempotent validation admitted a zero-confidence near-cascade mask");

        String missingCoverageGate = vertex.source().replace(
                "min(1.0 / metallumGiSurfaceCoverage1, 8.0)",
                "1.0 / metallumGiSurfaceCoverage1 /* sparse reciprocal cap removed */"
        );
        GiLiveReceiverShaderPatcher.Result coverageCorrupted =
                GiLiveReceiverShaderPatcher.patch(
                        GiLiveReceiverShaderPatcher.Stage.VERTEX,
                        missingCoverageGate
                );
        require(!coverageCorrupted.success()
                        && coverageCorrupted.source().equals(missingCoverageGate)
                        && coverageCorrupted.failureReason().contains("structure is incomplete"),
                "G6 idempotent validation admitted unbounded sparse normalization");
    }

    private static void testCarrierFailureAndReflectionCoexistence() {
        GiLiveReceiverShaderPatcher.Result basic = GiLiveReceiverShaderPatcher.patch(
                GiLiveReceiverShaderPatcher.Stage.VERTEX, basicVertexSource()
        );
        require(basic.success(), "G6 basic source did not patch");
        String source = basic.source();
        int carrierSafe = source.indexOf(
                "bool metallumGiCarrierSafe = metallumGiReceiver.receiverState.y == 1u;"
        );
        int contractReady = source.indexOf(
                "bool metallumGiContractReady = metallumGiCarrierSafe"
        );
        int zeroOutput = source.indexOf(
                GiReceiverBindingAbi.VARYING + " = vec4(0.0);"
        );
        int firstFetch = source.indexOf("texelFetch(");
        require(carrierSafe >= 0 && contractReady > carrierSafe
                        && source.contains(
                        "metallumGiCarrierSafe && metallumGiPositionAxisCarrier")
                        && zeroOutput > contractReady
                        && firstFetch > contractReady
                        && source.contains("if (metallumGiContractReady")
                        && source.contains("if (metallumGiBlendedValid)"),
                "G6 unsafe carrier/contract path is not zero-output and fail-closed");

        GiLiveReceiverShaderPatcher.Result reflected = GiLiveReceiverShaderPatcher.patch(
                GiLiveReceiverShaderPatcher.Stage.VERTEX, reflectionVertexSource()
        );
        require(reflected.success(),
                "G6/reflection coexistence failed: " + reflected.failureReason());
        require(!reflected.source().contains("MetallumGiLiveCameraV1")
                        && reflected.source().contains(
                        "metallumReflectionGiAxisEligible ? metallumReflectionFaceCode : 0u")
                        && reflected.source().contains(
                        "vec3 metallumGiCameraRelativePosition = metallumCameraBlockRel;")
                        && reflected.source().contains(
                        "metallumGiCarrierSafe && metallumGiPositionAxisCarrier")
                        && count(reflected.source(), "texelFetch(") == 12,
                "G6 did not reuse reflection world/face truth without duplicating its camera ABI");
    }

    private static void testReceiverAbiMatchesNativeParams() throws IOException {
        String gate = GiReceiverBindingAbi.PARAMS_BLOCK + ".receiverState.z == "
                + GiLiveLayout.ABI_VERSION + "u;";
        for (String input : new String[]{basicVertexSource(), reflectionVertexSource()}) {
            GiLiveReceiverShaderPatcher.Result patched = GiLiveReceiverShaderPatcher.patch(
                    GiLiveReceiverShaderPatcher.Stage.VERTEX, input);
            require(patched.success() && count(patched.source(), gate) == 1,
                    "G6 terrain rejects the ABI written by the native receiver params");
            String stale = patched.source().replace(gate,
                    GiReceiverBindingAbi.PARAMS_BLOCK + ".receiverState.z == "
                            + (GiLiveLayout.ABI_VERSION - 1) + "u;");
            require(!GiLiveReceiverShaderPatcher.patch(
                            GiLiveReceiverShaderPatcher.Stage.VERTEX, stale).success(),
                    "G6 idempotent validation admitted a stale receiver ABI gate");
        }
        String nativeSource = Files.readString(Path.of("src/main/native/gi/GiLive.swift"));
        require(nativeSource.contains("private let metallumGiLiveAbiVersionV1: Int32 = "
                        + GiLiveLayout.ABI_VERSION)
                        && nativeSource.contains("raw.storeBytes(of: UInt32(metallumGiLiveAbiVersionV1),\n"
                        + "                       toByteOffset: 104, as: UInt32.self)"),
                "Swift must write the same ABI at the exact GLSL receiverState.z offset");
    }

    private static void testGeometryEditRetainsReceiverHistory() throws IOException {
        String identity = workspaceSource(
                "src/main/java/com/metallum/client/gi/semantic/GiSemanticFieldIdentityView.java");
        String transportView = workspaceSource(
                "src/main/java/com/metallum/client/gi/semantic/GiSemanticTransportFieldView.java");
        String coordinator = workspaceSource(
                "src/main/java/com/metallum/client/gi/live/GiLiveCoordinator.java");
        String geometryObservation = slice(coordinator,
                "private void observeGeometryChanges(", "static long changedGeometryCascadeMask(");
        String geometryAck = slice(coordinator,
                "private void acknowledgeFullyExactCascade(", "static boolean matchesAuthoritativeSourceIdentity(");
        String nativeSource = workspaceSource("src/main/native/gi/GiLive.swift");
        String nativeWriteParams = slice(nativeSource,
                "private func writeParams(", "func bindVertex(");
        String nativeEncode = slice(nativeSource,
                "func encodeCascade(", "private func writeParams(");
        require(identity.contains("long geometryMutationGeneration(int cascade);")
                        && transportView.contains("geometryMutationGeneration(cascade)"),
                "G6 cannot observe G2 geometry before the G3 source epoch catches up");
        require(coordinator.contains("observeGeometryChanges(field)")
                        && coordinator.indexOf("observeGeometryChanges(field)")
                        < coordinator.indexOf("retirePendingBatch(stats, submitIndex)")
                        && coordinator.contains("pendingGeometryDebtCascadeMask")
                        && coordinator.contains("geometryDebtBrickMask(")
                        && coordinator.contains("mergeGeometryDebtCascadeMask(")
                        && coordinator.contains("geometryPlanSerials[cascade] = this.geometryDebtSerials[cascade]"),
                "geometry debt must be detected before G6 BUSY returns and remain cascade-local");
        require(geometryObservation.contains("this.geometryDebtSerials[cascade]++")
                        && !geometryObservation.contains("this.resources.")
                        && geometryAck.contains("geometryDebtReceiptMayClear(")
                        && geometryAck.indexOf("geometryDebtReceiptMayClear(")
                        < geometryAck.indexOf("acknowledgeLiveAffectedBrickMask("),
                "geometry dirt must queue replay without hiding compatible history");
        require(nativeWriteParams.contains(
                        "carrierSafe ? receiverBrickMasks[cascade] & ~suppressed[cascade] : 0")
                        && nativeEncode.contains(
                        "exactBrickMasks[cascade] = retainedExact & ~header.reserved1")
                        && nativeEncode.contains(
                        "receiverBrickMasks[cascade] = preserving ? retainedReceiver : 0")
                        && nativeEncode.contains("if preparing && !preserving && !scrolling"),
                "dirty bricks must stay visible until overwritten on compatible grids and reset elsewhere");
        String reductionGate = slice(coordinator,
                "if (reductionPending) {", "if (!sourceEnvironmentIdentityReady(");
        String nativeReduction = slice(nativeSource,
                "func discardReceiverHistory(", "func invalidate(rawHeader:");
        require(reductionGate.contains("stats.buildInFlight()")
                        && reductionGate.contains("copyObservedLiveAffectedBrickMasks(")
                        && reductionGate.contains("prepareReceiverReductionMasks(")
                        && reductionGate.contains("? STATUS_RETAINED_HISTORY : STATUS_INPUT_NOT_READY")
                        && coordinator.contains("this.receiverReductionMasks[cascade] = expandTransportHalo(affected)")
                        && coordinator.contains("if (!scopeReductionToPhysicalGrid && shouldRetainPendingBasis(")
                        && coordinator.contains("? this.receiverReductionMasks[cascade] : this.reducedSourceMasks[cascade]")
                        && nativeWriteParams.contains("receiverBrickMasks[cascade] & ~suppressed[cascade]")
                        && nativeReduction.contains("guard inFlightMask == 0")
                        && nativeReduction.contains("receiverBrickMasks[cascade] &= ~mask")
                        && nativeReduction.contains("retainedReceiverBrickMasks[cascade] &= ~mask"),
                "a removed emitter must hide affected history across pending writes and handoff");
        GiLiveReceiverShaderPatcher.Result patched = GiLiveReceiverShaderPatcher.patch(
                GiLiveReceiverShaderPatcher.Stage.VERTEX, basicVertexSource());
        require(patched.success()
                        && patched.source().contains("sampleableBrickMasks[0]")
                        && patched.source().contains("sampleableBrickMasks[1]")
                        && patched.source().contains("sampleableBrickMasks[2]"),
                "generated Metal receiver must continue to gate fetches with per-cascade masks");
    }

    private static void testSourceTickAndSteadyAllocationGuards() throws IOException {
        String mixin = workspaceSource(
                "src/main/java/com/metallum/mixin/lighting/"
                        + "LevelExtractorAdvancedLightMixin.java"
        );
        String beginTick = slice(
                mixin,
                "private void metallum$beginGiDynamicSourceTick",
                "private void metallum$offerCameraHeldLight"
        );
        Matcher observationTick = Pattern.compile(
                "long\\s+(\\w+)\\s*=\\s*collector\\.nextObservationTick\\(world\\);"
        ).matcher(beginTick);
        require(observationTick.find(),
                "G6 source tick is no longer collector-owned extraction cadence");
        String tickVariable = observationTick.group(1);
        int observationAdvance = beginTick.indexOf(observationTick.group());
        int observationOpen = beginTick.indexOf(
                "collector.beginTick(world, " + tickVariable + ");"
        );
        int publicationPair = beginTick.indexOf(
                "this.metallum$giDynamicOpenTick = " + tickVariable + ";"
        );
        require(!observationTick.find()
                        && count(beginTick, "Math.incrementExact(") == 0
                        && !mixin.contains("metallum$giDynamicSourceTick")
                        && !mixin.contains("metallum$giDynamicObservationTick")
                        && !mixin.contains("metallum$giDynamicLastWorldTick")
                        && !beginTick.contains("collector.isWorldOpen(world)")
                        && !beginTick.contains("collector.snapshot()")
                        && !beginTick.contains("this.level.getGameTime()")
                        && observationAdvance >= 0
                        && observationOpen > observationAdvance
                        && publicationPair > observationOpen
                        && count(mixin,
                        "this.metallum$beginGiDynamicSourceTick(token);") == 1,
                "G6 real extraction no longer pairs publication to its sole collector tick");

        String commit = slice(
                mixin,
                "private void metallum$commitDynamicLightFrame",
                "private static String metallum$dimensionId"
        );
        String publication = slice(
                commit,
                "GiDynamicSourceCollector giCollector =",
                "if (collector != null)"
        );
        Matcher publishCalls = Pattern.compile(
                "GiLiveRuntime\\.publishDynamicSources\\((.*?)\\);",
                Pattern.DOTALL
        ).matcher(publication);
        int publicationCount = 0;
        while (publishCalls.find()) {
            String arguments = publishCalls.group(1);
            require(arguments.contains("this.metallum$giDynamicOpenTick")
                            && !arguments.contains("getGameTime")
                            && !arguments.contains("worldTick"),
                    "G6 publication admitted a non-source clock");
            publicationCount++;
        }
        require(publicationCount == 1
                        && publication.contains("giCollector.finishTick(),")
                        && !publication.contains(
                        "this.metallum$giDynamicSources.snapshot(),"),
                "G6 publication must finish the open extraction tick without a stale fallback");

        String entityExtraction = slice(
                mixin,
                "private boolean metallum$extractDynamicLightBeforeVisibilityFilter",
                "private void metallum$commitDynamicLightFrame"
        );
        int entityFactory = entityExtraction.indexOf(
                "AdvancedLight light = MinecraftLightPolicy.entity("
        );
        int giOffer = entityExtraction.indexOf("giCollector.offer(light);");
        int advancedDedupe = entityExtraction.indexOf(
                "MinecraftLightPolicy.cameraHeldStableIdMatches("
        );
        int visibilityDecision = entityExtraction.indexOf(
                "return original.call(extractor, entity, frustum"
        );
        String cameraHeldExtraction = slice(
                mixin,
                "private void metallum$offerCameraHeldLight",
                "private static CameraHeldLightTracker.CameraPose metallum$firstPersonHeldPose"
        );
        require(entityFactory >= 0
                        && giOffer > entityFactory
                        && advancedDedupe > giOffer
                        && visibilityDecision > advancedDedupe
                        && count(entityExtraction, "giCollector.offer(light);") == 1
                        && entityExtraction.contains("if (GiDynamicSourceCollector.dynamicEmittersRequested()"
                                + "\n                        && giCollector != null && light != null) {")
                        && entityExtraction.substring(advancedDedupe).contains("collector.offer(light);")
                        && !cameraHeldExtraction.contains("GiDynamicSourceCollector")
                        && !cameraHeldExtraction.contains("giCollector")
                        && !mixin.contains(
                        "GiDynamicSourceCollector.heldAtEntityWorldPosition("),
                "G6 held/entity extraction allocates camera truth instead of reusing one "
                        + "body-space AdvancedLight before frustum admission");

        String coordinator = workspaceSource(
                "src/main/java/com/metallum/client/gi/source/"
                        + "GiDirectSourceCoordinator.java"
        );
        String liveEncode = slice(
                coordinator,
                "/** Live G6 overload;",
                "public GiDirectDirtyQueue.Telemetry queueTelemetry"
        );
        String conditionalEpoch = ") ? this.activeEpoch : new GiDirectSourceEpoch(";
        require(liveEncode.contains("GiDirectSourceEpoch nextEpoch = matchesEpoch(")
                        && liveEncode.contains(conditionalEpoch)
                        && count(liveEncode, "new GiDirectSourceEpoch(") == 1
                        && !liveEncode.contains("dirtyQueue.telemetry()"),
                "G3 live encode lost its allocation-free stable epoch/primitive telemetry path");

        String liveGpu = workspaceSource(
                "src/main/java/com/metallum/client/gi/live/GiLiveGpuResources.java"
        );
        String remapPreparation = slice(
                liveGpu,
                "public int encodeScrollRemap(",
                "public int bindVertex("
        );
        require(liveGpu.contains("invalidPreparationState(prepareCascade,")
                        && liveGpu.contains("return !prepareCascade && preparedCellGeneration != epochVersion;")
                        && liveGpu.contains("boolean refresh = prepareCascade || this.semanticPacketGeneration != epochVersion;")
                        && liveGpu.contains("packetState.refreshForTransport(")
                        && remapPreparation.contains("packetState.beginScrollRemap(epoch.version());")
                        && !remapPreparation.contains("field.copyCascade(")
                        && !remapPreparation.contains("countCells("),
                "G6 scroll remap copied semantic cells instead of deferring the packet to transport");
        String cascadePlan = slice(
                liveGpu,
                "public int planCascade(",
                "public void markCascadeUnprepared("
        );
        require(cascadePlan.contains("this.activeSourceTick")
                        && cascadePlan.contains("this.activeResetKind")
                        && !cascadePlan.contains("final long sourceTick")
                        && !cascadePlan.contains("final GiLiveLayout.ResetKind resetKind"),
                "G6 cascade refinement no longer latches its epoch source tick/reset kind");
        String liveCoordinator = workspaceSource(
                "src/main/java/com/metallum/client/gi/live/GiLiveCoordinator.java"
        );
        String authoritativePlan = slice(
                liveCoordinator,
                "private int prepareCascadePlan(",
                "private void acknowledgeFullyExactCascade("
        );
        int planAdmission = authoritativePlan.indexOf("this.resources.planCascade(");
        int planStatusCheck = authoritativePlan.indexOf(
                "if (status != GiLiveLayout.STATUS_OK) {", planAdmission
        );
        int preparedMirrorReset = authoritativePlan.indexOf(
                "this.cascadePreparation.markAcceptedPlan(cascade, retainPrepared);", planStatusCheck
        );
        require(planAdmission >= 0 && planStatusCheck > planAdmission
                        && preparedMirrorReset > planStatusCheck
                        && liveCoordinator.contains(
                        "boolean prepare = this.cascadePreparation.requiresPreparation(cascade);"),
                "G6 accepted cascade re-plan did not clear Java prepared state after native reset");
        String nativePreparationSource = workspaceSource(
                "src/main/native/gi/GiLive.swift"
        );
        String nativePlan = slice(
                nativePreparationSource,
                "private func applyCascadePlan(",
                "func invalidate(rawHeader:"
        );
        require(nativePlan.contains("preparedMask &= ~bit"),
                "native accepted cascade plan no longer resets its preparation bit");
        String statsQuery = slice(
                liveGpu,
                "private Stats queryStats()",
                "@Override"
        );
        String liveObserve = slice(
                liveCoordinator,
                "public int observeAndEncode(",
                "public int bindVertex("
        );
        require(statsQuery.contains(
                        "decodeStats(this.statsPacket, this.statsView)")
                        && !statsQuery.contains("new Stats(")
                        && !liveObserve.contains("new GiLiveGpuResources.Stats(")
                        && !liveObserve.contains("new Stats("),
                "G6 stable submit path resumed allocating immutable telemetry snapshots");
        require(liveObserve.contains(
                        "this.direct.observedLiveEnvironmentDigest()")
                        && liveObserve.contains(
                        "if (!sourceEnvironmentIdentityReady(environmentDigest))")
                        && liveObserve.indexOf(
                        "int retirementStatus = retirePendingBatch(stats, submitIndex);")
                        < liveObserve.indexOf(
                        "if (!sourceEnvironmentIdentityReady(environmentDigest))")
                        && liveObserve.contains(
                        "recordDeferredObservation(GiLiveUpdateClass.FULL_RESET, submitIndex);")
                        && !liveObserve.contains("quantizedDigest(environment)"),
                "G6 observation is no longer keyed to G3's admitted environment identity");
        String observationRotation = slice(
                liveObserve,
                "boolean changed = reductionPending || observationChanged(",
                "long dynamicEpoch = dynamic.epoch().sourceEpoch();"
        );
        int acceptedWriteGate = observationRotation.indexOf(
                "if (stats.buildInFlight()) {"
        );
        int observedUpdate = observationRotation.indexOf("beginObservedUpdate(");
        require(acceptedWriteGate >= 0 && observedUpdate > acceptedWriteGate
                        && observationRotation.indexOf(
                        "return canRetainDeferredHistory(", acceptedWriteGate) > acceptedWriteGate
                        && observationRotation.contains("STATUS_RETAINED_HISTORY")
                        && observationRotation.indexOf(
                        "recordDeferredSourceMasks(", acceptedWriteGate) > acceptedWriteGate
                        && liveCoordinator.contains("EpochTransition.RETAINED_PROVISIONAL")
                        && liveCoordinator.contains(
                        "this.workAdmissionOccurred = true;")
                        && liveCoordinator.contains(
                        "shouldRetainPendingBasis(")
                        && liveCoordinator.contains(
                        "shouldRetainOpenFullResetChild(")
                        && liveCoordinator.contains(
                        "sameObservedStructuralRoot(field), sameObservedOrigins(field)")
                        && liveCoordinator.contains(
                        "this.fullResetRootOpen = true;")
                        && liveCoordinator.contains(
                        "EpochTransition.FULL_RESET_ROOT_CHILD")
                        && liveCoordinator.contains(
                        "boolean startsLatency = !this.fullResetRootOpen")
                        && liveCoordinator.contains(
                        "stickyKnownAffectedMask(")
                        && liveCoordinator.contains(
                        "this.conservativeMasks[cascade] = stickyKnown;")
                        && liveObserve.contains(
                        "GiDirectSourceCoordinator.LiveSource available = staticHealthy")
                        && liveObserve.contains(
                        "available != null && sourceMatchesObservation(field, available, dynamic)")
                        && liveCoordinator.contains(
                        "beginLatencyPending(observedUpdateClass, affectedSubmitIndex, "
                                + "publicationSubmitIndex);")
                        && liveCoordinator.contains(
                        "this.firstAffectedSubmitIndex = "
                                + "this.latency.pendingFirstAffectedSubmitIndex();")
                        && liveCoordinator.contains(
                        "epoch, this.activeUpdateClass, publicationSubmitIndex"),
                "G6 can rotate a shared-atlas epoch in flight or repeat an admitted scroll remap");
        require(liveCoordinator.contains("shouldRebasePendingScheduler(")
                        && liveCoordinator.contains(
                        "this.scheduler.rebaseLiveInputEpoch(authoritative)")
                        && liveCoordinator.contains("this.completion.pending()")
                        && liveCoordinator.contains("this.scheduler.inFlightCount()")
                        && liveCoordinator.contains("authoritative.isSameGridInputSuccessorOf")
                        && liveCoordinator.contains(
                        "updateClass == GiLiveUpdateClass.BLOCK")
                        && liveCoordinator.contains(
                        "updateClass == GiLiveUpdateClass.STATIC_SOURCE"),
                "G6 same-grid live-input handoff still discards bounded pending work");
        String provisionalMasks = slice(
                liveCoordinator,
                "private void computeProvisionalMasks(",
                "private void computeCoalescedMasks("
        );
        require(provisionalMasks.contains(
                        "this.activeUpdateClass == GiLiveUpdateClass.STATIC_SOURCE")
                        && provisionalMasks.contains(
                        "this.observedContent != field.contentGeneration()")
                        && provisionalMasks.contains(
                        "mergeChangedBlockMasks(field, this.requiredMasks);")
                        && liveCoordinator.contains(
                        "this.firstAffectedSubmitIndex = "
                                + "this.latency.pendingFirstAffectedSubmitIndex();"),
                        "G6 full-reset child coalescing lost known block dirt or earliest SLA ownership");
        String observedUpdateBody = slice(
                liveCoordinator,
                "private void beginObservedUpdate(",
                "private void beginRetainedProvisionalOverlap("
        );
        require(observedUpdateBody.indexOf(
                        "observedUpdateClass = GiLiveUpdateClass.merge(")
                        < observedUpdateBody.indexOf(
                        "boolean retainedFullResetRoot = shouldRetainOpenFullResetChild(")
                        && observedUpdateBody.indexOf(
                        "boolean retainedFullResetRoot = shouldRetainOpenFullResetChild(")
                        < observedUpdateBody.indexOf("this.fullResetRootOpen = true;"),
                "deferred FULL_RESET can be dropped by child retention or fail to open its root");
        String planning = slice(liveObserve,
                "int firstUnplanned = GiLiveLayout.CASCADE_COUNT;",
                "// Authoritative plan refinement");
        require(planning.contains("cascade < GiLiveLayout.CASCADE_COUNT")
                        && planning.contains("if (this.authoritativeMask[cascade]) continue;")
                        && planning.contains("int planStatus = prepareCascadePlan(")
                        && planning.contains("if (!this.preserveExact) break;")
                        && planning.contains("enqueueCascade(cascade);"),
                "each compatible cascade must be planned when its own direct source is available");
        String planningReceipt = slice(liveObserve,
                "// Authoritative plan refinement", "int count = this.scheduler.drainTo(");
        int readyReceipt = planningReceipt.indexOf("observeCompletion(stats, submitIndex);");
        require(readyReceipt >= 0
                        && readyReceipt < planningReceipt.indexOf("return unavailableAuthoritativeSourceStatus(")
                        && planningReceipt.contains("hasAnyAuthoritativePlan(), stats.receiverVisibleMask()")
                        && liveObserve.contains("hasSampleableReceiverHistory(stats.receiverVisibleMask())"),
                "G6 must publish final readiness and keep proven history across a missing source");
        int immediateRemap = liveObserve.indexOf(
                "this.resources.encodeScrollRemap("
        );
        int firstSourceQuery = liveObserve.indexOf(
                "GiDirectSourceCoordinator.LiveSource available = staticHealthy"
        );
        String liveResources = workspaceSource(
                "src/main/java/com/metallum/client/gi/live/GiLiveGpuResources.java"
        );
        String remapAdmission = slice(
                liveResources,
                "public int encodeScrollRemap(",
                "/** Binds the atlas and exact per-slot receiver packet"
        );
        require(firstSourceQuery >= 0 && immediateRemap > firstSourceQuery
                        && liveObserve.contains("if (!compatibleSource && shouldEncodeProvisionalNearScrollRemap(")
                        && liveObserve.indexOf("installAuthoritativeEpoch(", firstSourceQuery)
                                > firstSourceQuery
                        && liveCoordinator.contains("canReuseCompletedScrollRemapBasis(")
                        && count(liveObserve, "provisionalReceiverHistoryCanBind(") == 2
                        && liveObserve.contains("this.completion.admit(\n                    0, 0, true, 0L")
                        && liveObserve.contains("advanceReceiverOrigin(epoch, 0);")
                        && liveCoordinator.contains("field.originComponent(offset)"
                        + " - this.receiverOrigins[offset]")
                        && liveCoordinator.contains("private final int[] receiverOrigins")
                        && liveCoordinator.contains("computePhysicalScrollPlan(field);")
                        && liveCoordinator.contains(
                        "field.originComponent(offset) - this.receiverOrigins[offset]")
                        && liveCoordinator.contains(
                        "if (prepare) advanceReceiverOrigin(epoch, cascade);")
                        && liveCoordinator.contains("EpochTransition.AUTHORITATIVE_REBASE")
                        && liveCoordinator.contains(
                        "this.handoffRetainedMasks[cascade] = this.exactMasks[cascade];")
                        && !remapAdmission.contains("field.copyCascade(")
                        && !remapAdmission.contains("countCells(")
                        && remapAdmission.contains("packetState.beginScrollRemap(epoch.version());")
                        && remapAdmission.contains("flags, 0, 0L, requiredMask")
                        && !remapAdmission.contains("LiveSource")
                        && !remapAdmission.contains("awaitReady(")
                        && !remapAdmission.contains("Arena.allocate"),
                "G6 must reuse a proven source immediately and remap near history when it is unavailable");
        String completionPublication = slice(
                liveCoordinator,
                "private void observeCompletion(",
                "private void publishFinalTelemetry("
        );
        String nativeSource = workspaceSource("src/main/native/gi/GiLive.swift");
        String nativeWriteParams = slice(
                nativeSource, "private func writeParams(", "func bindVertex("
        );
        String nativeLiveEncode = slice(
                nativeSource, "func encodeCascade(", "private func writeParams("
        );
        int semanticStageGuard = nativeLiveEncode.indexOf("if stageSemanticCells {");
        int semanticStageCopy = nativeLiveEncode.indexOf(
                "sharedStaging.cells.contents().copyMemory(", semanticStageGuard
        );
        int semanticStageBind = nativeLiveEncode.indexOf(
                "encoder.setBuffer(sharedStaging.cells", semanticStageCopy
        );
        require(completionPublication.contains(
                        "latencyRecoveryIsReceiverVisible(")
                        && completionPublication.contains(
                        "pending, this.exactMasks[0], (stats.readyMask() & 1) != 0")
                        && completionPublication.indexOf(
                        "logResetOrScrollLatencySample(pending, submitIndex, stats);")
                        < completionPublication.indexOf(
                        "this.latency.recordPendingReady(submitIndex);")
                        && liveCoordinator.contains(
                        "\"1\".equals(System.getenv(\"METALLUM_BENCHMARK\"))")
                        && liveCoordinator.contains(
                        "METALLUM_BENCHMARK EVENT=GI_G6_LATENCY_SAMPLE")
                        && nativeWriteParams.contains(
                        "carrierSafe ? receiverBrickMasks[cascade] & ~suppressed[cascade] : 0")
                        && nativeWriteParams.contains(
                        "if sampleable != 0 { visibleMask |= UInt32(1) << UInt32(cascade) }")
                        && nativeLiveEncode.contains(
                        "receiverBrickMasks[cascade] = preserving ? retainedReceiver : 0")
                        && nativeLiveEncode.contains(
                        "if preparing && !preserving && !scrolling")
                        && nativeSource.contains(
                        "retainedReceiverBrickMasks[cascade] = receiverBrickMasks[cascade]")
                        && nativeSource.contains(
                        "previousReceiverMask: retainedReceiverBrickMasks[cascade]")
                        && workspaceSource("src/main/metal/MetallumGiTransport.metal").contains(
                        "params.previousReceiverMask & (1ul << sourceBrick)")
                        && !workspaceSource("src/main/metal/MetallumGiTransport.metal").contains(
                        "params.requiredMask & (1ul << destinationBrick)")
                        && nativeLiveEncode.contains(
                        "let remapOnly = preparing && preserving && scrolling")
                        && nativeLiveEncode.contains(
                        "let stageSemanticCells = !remapOnly && (preparing")
                        && nativeLiveEncode.contains("if preparing && !remapOnly {")
                        && nativeLiveEncode.contains(
                        "let source = remapOnly ? nil : direct.liveTransportSnapshot(")
                        && nativeLiveEncode.contains("if let source {")
                        && nativeLiveEncode.contains(
                        "stagedSemanticCascade != cascade")
                        && nativeLiveEncode.contains(
                        "stagedSemanticFieldGeneration != header.fieldGeneration")
                        && semanticStageGuard >= 0
                        && semanticStageCopy > semanticStageGuard
                        && semanticStageBind > semanticStageCopy
                        && completionPublication.contains(
                        "shouldCloseOpenFullResetRoot(")
                        && completionPublication.contains(
                        "this.fullResetRootOpen, this.activeEpochAuthoritative, true")
                        && completionPublication.contains(
                        "this.fullResetRootOpen = false;"),
                "G6 SLA visibility, cap-bounded semantic staging, or full-reset publication "
                        + "ownership diverged from the live receiver contract");
        int finalIdentityReadiness = liveObserve.indexOf("observeCompletion(stats, submitIndex);");
        require(finalIdentityReadiness > observedUpdate,
                "G6 recorded old-epoch readiness before applying the submit's final identity");

        String metalDevice = workspaceSource(
                "src/main/java/com/metallum/client/metal/render/MetalDevice.java"
        );
        require(metalDevice.contains("GiLiveCoordinator.STATUS_RETAINED_HISTORY")
                        && metalDevice.contains(
                        "this.giLiveFrameCompatible = liveStatus\n"
                                + "                                        != GiLiveCoordinator.STATUS_INPUT_NOT_READY\n"
                                + "                                        && liveStatus\n"
                                + "                                        != GiLiveCoordinator.STATUS_RECOVERY_COOLDOWN;"),
                "G6 did not distinguish retained history from structurally unsafe input");
        String g6Admission = slice(
                metalDevice,
                "private void reportG6TerrainDraw(",
                "/**\n     * Consumes at most one already-complete Sodium snapshot."
        );
        String benchmarkController = workspaceSource(
                "src/main/java/com/metallum/client/benchmark/MetalFxBenchmarkController.java"
        );
        String liveRuntime = workspaceSource(
                "src/main/java/com/metallum/client/gi/live/GiLiveRuntime.java"
        );
        int latestReceipt = g6Admission.indexOf("GiLiveRuntime.publishTerrainBinding(");
        int warmupGate = g6Admission.indexOf("!GiLiveRuntime.isBenchmarkWarmup()");
        int admissionLog = g6Admission.indexOf(
                "METALLUM_BENCHMARK EVENT=GI_G6_ADMISSION "
        );
        int emittedReceipt = g6Admission.indexOf(
                "GiLiveRuntime.reportAdmissionReceiptEmitted("
        );
        require(g6Admission.contains("GiLiveRuntime.isBenchmarkWarmup()")
                        && !g6Admission.contains("GiTransportRuntime.isBenchmarkWarmup()")
                        && latestReceipt >= 0 && latestReceipt < warmupGate
                        && admissionLog >= 0 && admissionLog < emittedReceipt
                        && g6Admission.contains("latestBindStatus")
                        && g6Admission.contains("latestFrameCompatible")
                        && benchmarkController.contains(
                        "GiLiveRuntime.beginBenchmarkWarmup();")
                        && benchmarkController.contains(
                        "GiLiveRuntime.beginBenchmarkMeasurement();")
                        && benchmarkController.contains(
                        "GiLiveRuntime.finalReceiptIsCurrent(")
                        && liveRuntime.contains(
                        "deviceGenerationCounter = Math.incrementExact(deviceGenerationCounter);")
                        && liveRuntime.contains("dynamicSources = null;")
                        && liveRuntime.contains("dynamicSourceTick = -1L;"),
                "G6 latest-bind/admission/final receipt chain is no longer strict and reset-safe");
    }

    private static void testTerminalFailClosedPublicationGuards() throws IOException {
        String layout = workspaceSource(
                "src/main/java/com/metallum/client/gi/live/GiLiveLayout.java"
        );
        String nativeSource = workspaceSource("src/main/native/gi/GiLive.swift");
        require(layout.contains("ABI_VERSION = " + GiLiveLayout.ABI_VERSION)
                        && layout.contains("STATS_BYTES = 232")
                        && nativeSource.contains("metallumGiLiveAbiVersionV1: Int32 = "
                        + GiLiveLayout.ABI_VERSION)
                        && nativeSource.contains("metallumGiLiveStatsBytesV1 = 232")
                        && nativeSource.contains("MTLCommandBufferError.Code.timeout.rawValue")
                        && nativeSource.contains("MTLCommandBufferError.Code.outOfMemory.rawValue")
                        && nativeSource.contains("error.domain, error.code, completed.status.rawValue")
                        && nativeSource.contains("lastFailureRecoveryKind"),
                "G6 native completion error ABI no longer preserves typed Metal failure evidence");
        String completionTracker = workspaceSource(
                "src/main/java/com/metallum/client/gi/live/GiLiveCompletionTracker.java"
        );
        require(completionTracker.contains("MAX_ASYNC_COMPLETION_FAILURES = 3")
                        && completionTracker.contains("exactlyOneGreater(")
                        && completionTracker.contains("State.INVALID_COMPLETION")
                        && completionTracker.contains("State.STALE_COMPLETION")
                        && completionTracker.contains(
                        "nativeFieldGeneration != this.epochVersion")
                        && !completionTracker.contains("awaitReady(")
                        && !completionTracker.contains("Arena.allocate"),
                "G6 completion tracker is not exact, bounded and allocation-free");

        String coordinator = workspaceSource(
                "src/main/java/com/metallum/client/gi/live/GiLiveCoordinator.java"
        );
        String observe = slice(
                coordinator, "public int observeAndEncode(", "public int bindVertex("
        );
        String retirement = slice(
                coordinator, "private int retirePendingBatch(",
                "private void failClosedPreparedBatch("
        );
        int retirementCall = observe.indexOf(
                "int retirementStatus = retirePendingBatch(stats, submitIndex);");
        int terminalReturn = observe.indexOf("return retirementStatus;", retirementCall);
        int observation = observe.indexOf("boolean changed = reductionPending || observationChanged(");
        int exactCompletion = retirement.indexOf(
                "this.exactMasks[cascade] |= this.completion.batchMask();");
        int cumulativeAck = retirement.indexOf(
                "acknowledgeFullyExactCascade(cascade);");
        int acceptedClear = retirement.indexOf(
                "this.completion.clearAccepted();", cumulativeAck);
        require(coordinator.contains("STATUS_ASYNC_COMPLETION_FAILED = -11")
                        && coordinator.contains("STATUS_RECOVERY_COOLDOWN = -12")
                        && coordinator.contains("this.recoveryPolicy.schedule(submitIndex)")
                        && coordinator.contains("ERROR_RECOVERY_NONE")
                        && retirementCall >= 0 && terminalReturn > retirementCall
                        && observe.substring(retirementCall, terminalReturn).contains(
                        "publishFinalTelemetry(this.resources.stats());")
                        && observation > terminalReturn
                        && retirement.contains("State.IDLE")
                        && retirement.contains("State.IN_FLIGHT")
                        && retirement.contains("State.COMPLETED_CURRENT")
                        && retirement.contains("State.FAILED_CURRENT")
                        && retirement.contains("State.STALE_COMPLETION")
                        && retirement.contains("this.scheduler.completeBatch(")
                        && retirement.contains("this.scheduler.retryBatch(")
                        && retirement.contains("retryWouldRepeatScrollRemap")
                        && retirement.contains("retryWouldRepeatNonIdempotentScroll(")
                        && retirement.contains("this.recoveryPolicy.observeFailedBatch()")
                        && retirement.contains("this.recoveryPolicy.observeSuccessfulBatch()")
                        && retirement.contains("this.completion.recordFailure()")
                        && retirement.contains("STATUS_ASYNC_COMPLETION_FAILED")
                        && exactCompletion >= 0 && cumulativeAck > exactCompletion
                        && acceptedClear > cumulativeAck
                        && !retirement.contains("awaitReady(")
                        && !retirement.contains("Arena.allocate"),
                "G6 completion lost typed transient recovery or terminal receipt checks");

        String cumulativeAckBody = slice(
                coordinator,
                "private void acknowledgeFullyExactCascade(",
                "static boolean matchesAuthoritativeSourceIdentity("
        );
        String directCoordinator = workspaceSource(
                "src/main/java/com/metallum/client/gi/source/GiDirectSourceCoordinator.java"
        );
        require(coordinator.contains(
                        "private final GiDirectSourceCoordinator.LiveSource[] "
                                + "authoritativeSources")
                        && coordinator.contains(
                        "this.authoritativeSources[cascade] = source;")
                        && cumulativeAckBody.contains("this.activeEpochAuthoritative")
                        && cumulativeAckBody.contains(
                        "this.exactMasks[cascade] != GiLiveLayout.ALL_BRICKS_MASK")
                        && cumulativeAckBody.contains(
                        "!matchesAuthoritativeSourceIdentity(epoch, source)")
                        && cumulativeAckBody.contains(
                        "this.direct.acknowledgeLiveAffectedBrickMask(cascade, source)")
                        && directCoordinator.contains(
                        "LiveSource current = liveTransportSource(")
                        && directCoordinator.contains(
                        "!sameLiveSourceIdentity(current, acknowledgedSource)")
                        && directCoordinator.contains(
                        "acknowledgedSource.cumulativeAffectedBrickMask()")
                        && directCoordinator.contains(
                        "!= this.unacknowledgedAffectedBrickMasks[cascade]"),
                "G3 -> G6 cumulative affected-mask acknowledgement is not exact/race closed");

        String runtime = workspaceSource(
                "src/main/java/com/metallum/client/gi/live/GiLiveRuntime.java"
        );
        String invalidation = slice(
                runtime,
                "public static synchronized void reportInvalid(",
                "public static void publishDynamicSources("
        );
        String publication = slice(
                runtime,
                "public static synchronized void publishDynamicSources(",
                "public static synchronized void closeDynamicWorld("
        );
        require(invalidation.contains("admissionState = AdmissionState.INVALID;")
                        && invalidation.contains("dynamicSources = null;")
                        && invalidation.contains("dynamicSourceTick = -1L;")
                        && publication.contains("if (!isOperational()) return;"),
                "terminal G6 admission no longer atomically retires/rejects dynamic publication");

        String extraction = workspaceSource(
                "src/main/java/com/metallum/mixin/lighting/"
                        + "LevelExtractorAdvancedLightMixin.java"
        );
        String beginTick = slice(
                extraction,
                "private void metallum$beginGiDynamicSourceTick",
                "private void metallum$offerCameraHeldLight"
        );
        require(beginTick.contains("if (!GiLiveRuntime.isOperational()"),
                "LevelExtractor still opens G6 source ticks after terminal invalidation");

        String metalDevice = workspaceSource(
                "src/main/java/com/metallum/client/metal/render/MetalDevice.java"
        );
        String liveStatusPath = slice(
                metalDevice, "int liveStatus = this.commandEncoder.encodeGiLive(",
                "} catch (RuntimeException exception) {"
        );
        require(liveStatusPath.contains(
                        "GiLiveRuntime.reportInvalid(\n"
                                + "                                        \"native G6 status \" + liveStatus")
                        && liveStatusPath.contains(
                        "liveStatus == GiLiveCoordinator.STATUS_RECOVERY_COOLDOWN")
                        && liveStatusPath.contains(
                        "!= GiLiveCoordinator.STATUS_RECOVERY_COOLDOWN"),
                "G6 typed transient failures must cool down and keep terminal errors fail-closed");
        String directSourcePath = slice(
                metalDevice,
                "// G4 latches one frozen G3 generation.",
                "// Re-prove the live tuple every submit."
        );
        require(directSourcePath.contains(
                        "GiTransportRuntime.isPopulationRequested() || GiLiveRuntime.isOperational()")
                        && directSourcePath.contains(
                        "if (GiLiveRuntime.isOperational()) {")
                        && directSourcePath.contains(
                        "this.commandEncoder.encodeGiDirectSource("),
                "terminal G6 invalidation can still enter the live G3 source encoder");
    }

    private static void testRealGeneratedMslForEveryTerrainFlavor() throws Exception {
        String sodiumVertex = preprocess(
                SODIUM_NAMESPACE, SODIUM_TERRAIN,
                MetallumMaterialShaderPatcher.Stage.VERTEX
        );
        String sodiumFragment = preprocess(
                SODIUM_NAMESPACE, SODIUM_TERRAIN,
                MetallumMaterialShaderPatcher.Stage.FRAGMENT
        );
        MetallumMaterialShaderPatcher.Result materialVertex =
                MetallumMaterialShaderPatcher.patch(
                        SODIUM_NAMESPACE, SODIUM_TERRAIN,
                        MetallumMaterialShaderPatcher.Stage.VERTEX, sodiumVertex
                );
        MetallumMaterialShaderPatcher.Result materialFragment =
                MetallumMaterialShaderPatcher.patch(
                        SODIUM_NAMESPACE, SODIUM_TERRAIN,
                        MetallumMaterialShaderPatcher.Stage.FRAGMENT, sodiumFragment
                );
        require(materialVertex.success() && materialFragment.success(),
                "real Sodium material source failed to patch");

        Map<String, ShaderDefines> variants = new LinkedHashMap<>();
        variants.put("solid", ShaderDefines.builder()
                .define("USE_VERTEX_COMPRESSION").define("USE_FOG").build());
        variants.put("cutout", ShaderDefines.builder()
                .define("USE_VERTEX_COMPRESSION").define("USE_FOG")
                .define("ALPHA_CUTOUT", 0.5F).build());
        variants.put("translucent", ShaderDefines.builder()
                .define("USE_VERTEX_COMPRESSION").define("USE_FOG")
                .define("ALPHA_CUTOUT", 0.01F).build());

        boolean negativeValidatorChecked = false;
        for (TerrainEnvironmentSpecialization specialization
                : TerrainEnvironmentSpecialization.values()) {
            AdvancedDirectLightingShaderPatcher.Result advancedVertex =
                    AdvancedDirectLightingShaderPatcher.patch(
                            SODIUM_NAMESPACE, SODIUM_TERRAIN,
                            MetallumMaterialShaderPatcher.Stage.VERTEX,
                            LightingModel.ADVANCED, materialVertex.source(),
                            specialization, false
                    );
            AdvancedDirectLightingShaderPatcher.Result advancedFragment =
                    AdvancedDirectLightingShaderPatcher.patch(
                            SODIUM_NAMESPACE, SODIUM_TERRAIN,
                            MetallumMaterialShaderPatcher.Stage.FRAGMENT,
                            LightingModel.ADVANCED, materialFragment.source(),
                            specialization, false
                    );
            require(advancedVertex.success() && advancedFragment.success(),
                    "real Sodium Advanced " + specialization + " source failed to patch");
            GiLiveReceiverShaderPatcher.Result liveVertex =
                    GiLiveReceiverShaderPatcher.patch(
                            GiLiveReceiverShaderPatcher.Stage.VERTEX,
                            advancedVertex.source()
                    );
            GiLiveReceiverShaderPatcher.Result liveFragment =
                    GiLiveReceiverShaderPatcher.patch(
                            GiLiveReceiverShaderPatcher.Stage.FRAGMENT,
                            advancedFragment.source()
                    );
            require(liveVertex.success() && liveFragment.success(),
                    "G6 rejected real Sodium " + specialization + " source: vertex="
                            + liveVertex.failureReason() + ", fragment="
                            + liveFragment.failureReason());
            require(exactlyOneRhoOverPiAfterGiComposition(liveFragment.source()),
                    "real Sodium " + specialization
                            + " source did not compose GI through one downstream rho/pi");

            for (Map.Entry<String, ShaderDefines> variant : variants.entrySet()) {
                String offVertexMsl = compileToMsl(
                        advancedVertex.source(), ShaderType.VERTEX, variant.getValue()
                );
                String offFragmentMsl = compileToMsl(
                        advancedFragment.source(), ShaderType.FRAGMENT, variant.getValue()
                );
                GiReceiverBindingAbi.validateMsl(
                        offVertexMsl, offFragmentMsl, false, 3
                );

                String vertexMsl = compileToMsl(
                        liveVertex.source(), ShaderType.VERTEX, variant.getValue()
                );
                String fragmentMsl = compileToMsl(
                        liveFragment.source(), ShaderType.FRAGMENT, variant.getValue()
                );
                validateGeneratedMsl(
                        specialization + "/" + variant.getKey(), vertexMsl, fragmentMsl
                );
                exportExistingMsl("terrain-gameplay-" + specialization + "-" + variant.getKey(),
                        "vertex", vertexMsl);
                exportExistingMsl("terrain-gameplay-" + specialization + "-" + variant.getKey(),
                        "fragment", fragmentMsl);
                if (!negativeValidatorChecked) {
                    String missingRead = replaceFirstExactly(
                            vertexMsl,
                            GiReceiverBindingAbi.SH_RED_SAMPLER + ".read(",
                            GiReceiverBindingAbi.SH_RED_SAMPLER + ".removedRead("
                    );
                    expectIllegalState(() -> GiReceiverBindingAbi.validateMsl(
                            missingRead, fragmentMsl, true, 3
                    ));
                    expectIllegalState(() -> GiReceiverBindingAbi.validateMsl(
                            vertexMsl,
                            fragmentMsl + "\ntexture3d<float> "
                                    + GiReceiverBindingAbi.SH_RED_SAMPLER + ";",
                            true, 3
                    ));
                    negativeValidatorChecked = true;
                }
                System.out.println("GI_G6_GENERATED_MSL specialization="
                        + specialization + " variant=" + variant.getKey()
                        + " vertex_sha256=" + sha256(vertexMsl)
                        + " fragment_sha256=" + sha256(fragmentMsl));
            }
        }

        AdvancedDirectLightingShaderPatcher.Result reflectionVertex =
                AdvancedDirectLightingShaderPatcher.patch(
                        SODIUM_NAMESPACE, SODIUM_TERRAIN,
                        MetallumMaterialShaderPatcher.Stage.VERTEX,
                        LightingModel.ADVANCED, materialVertex.source(),
                        TerrainEnvironmentSpecialization.FULL, true
                );
        AdvancedDirectLightingShaderPatcher.Result reflectionFragment =
                AdvancedDirectLightingShaderPatcher.patch(
                        SODIUM_NAMESPACE, SODIUM_TERRAIN,
                        MetallumMaterialShaderPatcher.Stage.FRAGMENT,
                        LightingModel.ADVANCED, materialFragment.source(),
                        TerrainEnvironmentSpecialization.FULL, true
                );
        GiLiveReceiverShaderPatcher.Result liveReflectionVertex =
                GiLiveReceiverShaderPatcher.patch(
                        GiLiveReceiverShaderPatcher.Stage.VERTEX,
                        reflectionVertex.source()
                );
        GiLiveReceiverShaderPatcher.Result liveReflectionFragment =
                GiLiveReceiverShaderPatcher.patch(
                        GiLiveReceiverShaderPatcher.Stage.FRAGMENT,
                        reflectionFragment.source()
                );
        require(liveReflectionVertex.success() && liveReflectionFragment.success(),
                "G6 rejected the real reflected Sodium flavor");
        ShaderDefines solid = variants.get("solid");
        String reflectionVertexMsl = compileToMsl(
                liveReflectionVertex.source(), ShaderType.VERTEX, solid
        );
        String reflectionFragmentMsl = compileToMsl(
                liveReflectionFragment.source(), ShaderType.FRAGMENT, solid
        );
        validateGeneratedMsl(
                "FULL/reflection-solid", reflectionVertexMsl, reflectionFragmentMsl
        );
        exportExistingMsl("terrain-gameplay-FULL-reflection-coexistence-solid", "vertex", reflectionVertexMsl);
        exportExistingMsl("terrain-gameplay-FULL-reflection-coexistence-solid", "fragment", reflectionFragmentMsl);
        require(reflectionVertexMsl.contains("metallumReflectionRadiance")
                        && !reflectionFragmentMsl.contains(
                        "texture3d<float> " + GiReceiverBindingAbi.SH_RED_SAMPLER),
                "generated G6/reflection MSL lost coexistence or moved GI reads to fragment");
        System.out.println("GI_G6_REFLECTION_GENERATED_MSL vertex_sha256="
                + sha256(reflectionVertexMsl) + " fragment_sha256="
                + sha256(reflectionFragmentMsl));
    }

    private static void validateGeneratedMsl(
            final String flavor,
            final String vertexMsl,
            final String fragmentMsl
    ) {
        GiReceiverBindingAbi.validateMsl(vertexMsl, fragmentMsl, true, 3);
        int[] slots = GiReceiverBindingAbi.textureSlots();
        for (int index = 0; index < slots.length; index++) {
            String sampler = GiReceiverBindingAbi.samplerNames().get(index);
            require(count(vertexMsl, sampler + ".read(") == 3
                            && count(vertexMsl,
                            "[[texture(" + slots[index] + ")]]") == 1
                            && count(vertexMsl,
                            "[[sampler(" + slots[index] + ")]]") == 1,
                    flavor + " generated MSL lost three vertex reads/bindings for " + sampler);
            require(!fragmentMsl.contains("texture3d<float> " + sampler)
                            && !fragmentMsl.contains("sampler " + sampler + "Smplr")
                            && !fragmentMsl.contains(sampler + ".sample(")
                            && !fragmentMsl.contains(sampler + ".read("),
                    flavor + " generated fragment MSL retained receiver " + sampler);
        }
        require(!fragmentMsl.contains("texture3d<")
                        && count(vertexMsl,
                        "[[buffer(" + GiReceiverLayout.PARAMS_BUFFER_SLOT + ")]]") == 1
                        && !fragmentMsl.contains(
                        "[[buffer(" + GiReceiverLayout.PARAMS_BUFFER_SLOT + ")]]")
                        && vertexMsl.contains(GiReceiverBindingAbi.VARYING)
                        && fragmentMsl.contains("in." + GiReceiverBindingAbi.VARYING)
                        && count(vertexMsl, "sampleableBrickMasks") >= 4
                        && !fragmentMsl.contains("sampleableBrickMasks"),
                flavor + " generated MSL is not vertex-only");
    }

    private static boolean exactlyOneRhoOverPiAfterGiComposition(final String source) {
        int composition = source.indexOf("vec3 metallumGiFallbackAmbient =");
        int firstReturn = source.indexOf(
                "return albedo * diffuse * " + INVERSE_PI + ";", composition
        );
        if (composition < 0 || firstReturn < composition) {
            return false;
        }
        String between = source.substring(composition, firstReturn);
        int returnEnd = firstReturn
                + ("return albedo * diffuse * " + INVERSE_PI + ";").length();
        return count(between, INVERSE_PI) == 0
                && count(source.substring(firstReturn, returnEnd), INVERSE_PI) == 1;
    }

    private static String basicVertexSource() {
        return """
                #version 450
                out float metallumSkyVisibility;
                // METALLUM_ADVANCED_DIRECT_LIGHTING_V1
                void main() {
                    vec3 position = _vert_position + translation;
                    metallumLightingPosition = (u_ModelViewMatrix * vec4(position, 1.0)).xyz;
                }
                """;
    }

    private static String reflectionVertexSource() {
        return """
                #version 450
                out float metallumSkyVisibility;
                // METALLUM_ADVANCED_DIRECT_LIGHTING_V1
                void main() {
                    vec3 position = _vert_position + translation;
                    metallumLightingPosition = (u_ModelViewMatrix * vec4(position, 1.0)).xyz;
                    uint metallumReflectionFaceCode = 2u;
                    bool metallumReflectionGiAxisEligible = true;
                    vec3 metallumWorldPos = vec3(1.0);
                    vec4 metallumCoarseReflectionDirectionVal = vec4(0.0);
                    metallumCoarseReflectionDirection = metallumCoarseReflectionDirectionVal;
                }
                """;
    }

    private static String fragmentSource() {
        return """
                #version 450
                in float metallumSkyVisibility;
                // METALLUM_ADVANCED_DIRECT_LIGHTING_V1
                vec3 environment(vec3 albedo) {
                    vec3 diffuse = max(metallumEnvironment.ambientRadiance.rgb, vec3(0.0));
                    diffuse += skyAndSun;
                    return albedo * diffuse * 0.31830988618;
                }
                """;
    }

    /** Opt-in test-only export of the exact already-compiled, validated MSL strings. */
    private static void exportExistingMsl(final String label, final String stage,
                                          final String msl) throws Exception {
        if (!"1".equals(System.getenv("METALLUM_GI_LIVE_MSL_EXPORT"))) return;
        require(label.matches("[A-Za-z0-9_-]+")
                        && (stage.equals("vertex") || stage.equals("fragment")),
                "invalid test MSL export label");
        Path directory = Path.of("build/gi-live-receiver-smoke");
        Files.createDirectories(directory);
        String stem = label + "." + stage;
        Files.writeString(directory.resolve(stem + ".metal"), msl, StandardCharsets.UTF_8);
        String receipt = "{\"status\":\"EXISTING_COMPILED_MSL_EXPORTED_NOT_METAL_VALIDATED\","
                + "\"label\":\"" + label + "\",\"stage\":\"" + stage
                + "\",\"gi_enabled\":true,\"sha256\":\"" + sha256(msl) + "\"}\n";
        Files.writeString(directory.resolve(stem + ".json"), receipt, StandardCharsets.UTF_8);
    }

    private static String compileToMsl(
            final String glslSource,
            final ShaderType stage,
            final ShaderDefines defines
    ) throws ShaderCompileException {
        String prepared = GlslPreprocessor.injectDefines(glslSource, defines);
        try (GlslCompiler glslCompiler = new GlslCompiler();
             IntermediaryShaderModule module = glslCompiler.createIntermediary(
                     "gi_g6_live_receiver", prepared, stage
             );
             MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer words = module.spirv().asIntBuffer();
            PointerBuffer pointer = stack.mallocPointer(1);
            checkSpvc(Spvc.spvc_context_create(pointer), "create SPIRV-Cross context");
            long context = pointer.get(0);
            try {
                checkSpvc(Spvc.spvc_context_parse_spirv(
                        context, words, words.remaining(), pointer
                ), "parse SPIR-V");
                long ir = pointer.get(0);
                checkSpvc(Spvc.spvc_context_create_compiler(
                        context, Spvc.SPVC_BACKEND_MSL, ir,
                        Spvc.SPVC_CAPTURE_MODE_COPY, pointer
                ), "create MSL compiler");
                long compiler = pointer.get(0);
                checkSpvc(Spvc.spvc_compiler_create_compiler_options(
                        compiler, pointer
                ), "create MSL options");
                long options = pointer.get(0);
                checkSpvc(Spvc.spvc_compiler_options_set_uint(
                        options, Spvc.SPVC_COMPILER_OPTION_MSL_PLATFORM,
                        Spvc.SPVC_MSL_PLATFORM_MACOS
                ), "select macOS");
                checkSpvc(Spvc.spvc_compiler_options_set_uint(
                        options, Spvc.SPVC_COMPILER_OPTION_MSL_VERSION, 0x040000
                ), "select MSL 4.0");
                checkSpvc(Spvc.spvc_compiler_options_set_bool(
                        options, Spvc.SPVC_COMPILER_OPTION_MSL_ENABLE_DECORATION_BINDING, true
                ), "preserve explicit bindings");
                checkSpvc(Spvc.spvc_compiler_install_compiler_options(
                        compiler, options
                ), "install options");
                checkSpvc(Spvc.spvc_compiler_get_active_interface_variables(
                        compiler, pointer
                ), "collect active interface");
                checkSpvc(Spvc.spvc_compiler_set_enabled_interface_variables(
                        compiler, pointer.get(0)
                ), "enable active interface");
                checkSpvc(Spvc.spvc_compiler_compile(
                        compiler, pointer
                ), "compile MSL");
                return MemoryUtil.memUTF8(pointer.get(0));
            } finally {
                Spvc.spvc_context_destroy(context);
            }
        }
    }

    private static String preprocess(
            final String namespace,
            final String path,
            final MetallumMaterialShaderPatcher.Stage stage
    ) throws IOException {
        String extension = stage == MetallumMaterialShaderPatcher.Stage.VERTEX
                ? ".vsh" : ".fsh";
        String source = resource("assets/" + namespace + "/shaders/" + path + extension);
        Set<String> imported = new HashSet<>();
        GlslPreprocessor preprocessor = new GlslPreprocessor() {
            @Override
            public String applyImport(final boolean relative, final String importPath) {
                String importNamespace = namespace;
                String relativePath = importPath;
                int separator = importPath.indexOf(':');
                if (!relative && separator > 0) {
                    importNamespace = importPath.substring(0, separator);
                    relativePath = importPath.substring(separator + 1);
                }
                String resourcePath = "assets/" + importNamespace
                        + "/shaders/include/" + relativePath;
                if (!imported.add(resourcePath)) {
                    return null;
                }
                return resourceOrNull(resourcePath);
            }
        };
        return String.join("", preprocessor.process(source));
    }

    private static String resource(final String path) throws IOException {
        String source = resourceOrNull(path);
        if (source == null) {
            throw new IOException("Required runtime shader resource is missing: " + path);
        }
        return source;
    }

    private static String resourceOrNull(final String path) {
        ClassLoader loader = GiLiveReceiverSourceChainTests.class.getClassLoader();
        try (InputStream stream = loader.getResourceAsStream(path)) {
            if (stream == null) {
                return null;
            }
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new IllegalStateException("Could not read shader resource " + path, exception);
        }
    }

    private static String workspaceSource(final String path) throws IOException {
        return Files.readString(Path.of(path), StandardCharsets.UTF_8);
    }

    private static String slice(
            final String source,
            final String startToken,
            final String endToken
    ) {
        int start = source.indexOf(startToken);
        int end = start < 0 ? -1 : source.indexOf(endToken, start + startToken.length());
        if (start < 0 || end < 0 || end <= start) {
            throw new AssertionError(
                    "Required source-chain slice is missing: " + startToken + " .. " + endToken
            );
        }
        return source.substring(start, end);
    }

    private static void checkSpvc(final int result, final String stage)
            throws ShaderCompileException {
        if (result != Spvc.SPVC_SUCCESS) {
            throw new ShaderCompileException(
                    stage + " failed with SPIRV-Cross status " + result
            );
        }
    }

    private static String sha256(final String source) throws Exception {
        return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256")
                        .digest(source.getBytes(StandardCharsets.UTF_8))
        );
    }

    private static String replaceFirstExactly(
            final String source,
            final String target,
            final String replacement
    ) {
        int position = source.indexOf(target);
        if (position < 0) {
            throw new AssertionError("Required generated-MSL mutation target is missing: " + target);
        }
        return source.substring(0, position) + replacement
                + source.substring(position + target.length());
    }

    private static void expectIllegalState(final Runnable action) {
        try {
            action.run();
            throw new AssertionError("Expected IllegalStateException");
        } catch (IllegalStateException expected) {
            // Expected.
        }
    }

    private static int count(final String source, final String token) {
        int count = 0;
        int cursor = 0;
        while ((cursor = source.indexOf(token, cursor)) >= 0) {
            count++;
            cursor += token.length();
        }
        return count;
    }

    private static String normalizeWhitespace(final String source) {
        return source.replaceAll("\\s+", " ").trim();
    }

    private static int matchingBrace(final String source, final int openingBrace) {
        if (openingBrace < 0 || openingBrace >= source.length()
                || source.charAt(openingBrace) != '{') {
            return -1;
        }
        int depth = 0;
        for (int index = openingBrace; index < source.length(); index++) {
            char character = source.charAt(index);
            if (character == '{') {
                depth++;
            } else if (character == '}' && --depth == 0) {
                return index;
            }
        }
        return -1;
    }

    private static boolean close(final float left, final float right) {
        return Math.abs(left - right) <= 1.0E-6F;
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
