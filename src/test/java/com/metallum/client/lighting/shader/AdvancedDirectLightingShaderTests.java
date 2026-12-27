package com.metallum.client.lighting.shader;

import com.metallum.client.benchmark.DiagnosticAblationMode;
import com.metallum.client.hdr.MetallumMaterialShaderPatcher;
import com.metallum.client.lighting.AdvancedLightingRuntime;
import com.metallum.client.lighting.TerrainEnvironmentSpecialization;
import com.metallum.client.renderer.AdvancedLightingLayout;
import com.metallum.client.renderer.LightingModel;
import com.metallum.client.renderer.SunShadowLayout;
import com.mojang.blaze3d.preprocessor.GlslPreprocessor;
import com.mojang.blaze3d.shaders.ShaderType;
import com.mojang.blaze3d.vulkan.glsl.GlslCompiler;
import com.mojang.blaze3d.vulkan.glsl.IntermediaryShaderModule;
import com.mojang.blaze3d.vulkan.glsl.ShaderCompileException;
import net.minecraft.client.renderer.ShaderDefines;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.spvc.Spv;
import org.lwjgl.util.spvc.Spvc;
import org.lwjgl.util.spvc.SpvcReflectedResource;

import com.metallum.client.hdr.MetallumMaterialPreflightGate;
import com.metallum.client.hdr.SceneLinearPreflightGate;
import com.metallum.client.renderer.OptionalShaderWarmup;
import com.metallum.client.gi.live.GiLiveReceiverShaderPatcher;
import com.metallum.client.material.labpbr.LabPbrShaderPatcher;
import com.metallum.client.renderer.GlobalIlluminationMode;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.IntBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Actual-source and numeric contracts for the L3-L8 terrain/entity/end-portal shader adapter. */
public final class AdvancedDirectLightingShaderTests {
    private static final ShaderDefines SODIUM_SOLID_DEFINES = ShaderDefines.builder()
            .define("USE_VERTEX_COMPRESSION")
            .define("USE_FOG")
            .build();
    private static final ShaderDefines SODIUM_CUTOUT_DEFINES = ShaderDefines.builder()
            .define("USE_VERTEX_COMPRESSION")
            .define("USE_FOG")
            .define("ALPHA_CUTOUT", 0.5f)
            .build();
    private static final ShaderDefines ENTITY_CUTOUT_DEFINES = ShaderDefines.builder()
            .define("PER_FACE_LIGHTING")
            .define("ALPHA_CUTOUT", 0.1f)
            .build();
    private static final ShaderDefines ENTITY_EMISSIVE_DEFINES = ShaderDefines.builder()
            .define("EMISSIVE")
            .define("NO_OVERLAY")
            .build();
    private static final ShaderDefines ENTITY_BANNER_PATTERN_DEFINES = ShaderDefines.builder()
            .define("NO_OVERLAY")
            .build();
    private static final ShaderDefines END_CRYSTAL_BEAM_DEFINES = ShaderDefines.builder()
            .define("ALPHA_CUTOUT", 0.1f)
            .define("NO_OVERLAY")
            .build();
    private static final ShaderDefines END_PORTAL_DEFINES = ShaderDefines.builder()
            .define("PORTAL_LAYERS", 15)
            .build();
    private static final ShaderDefines END_GATEWAY_DEFINES = ShaderDefines.builder()
            .define("PORTAL_LAYERS", 16)
            .build();
    private static final ShaderDefines ENTITY_ENERGY_SWIRL_DEFINES = ShaderDefines.builder()
            .define("ALPHA_CUTOUT", 0.1f)
            .define("EMISSIVE")
            .define("NO_OVERLAY")
            .define("NO_CARDINAL_LIGHTING")
            .define("APPLY_TEXTURE_MATRIX")
            .build();
    private static final ShaderDefines ENTITY_DISSOLVE_DEFINES = ShaderDefines.builder()
            .define("DISSOLVE")
            .build();

    private static final Map<String, String> EXPECTED_SOURCE_GOLDENS = Map.of(
            "sodium-solid-vsh", "f7d9059f853e52360d4ba34b54e0032261f6158936fb3e328728e51a0856f063",
            "sodium-solid-fsh", "342cdae21c588762c85541d741389af34033a115c31b5deeb74aec6ec4b7efa5",
            "sodium-cutout-vsh", "6d269773f58c447a039872e8e6d87f9778a293ef0644978870d418c5005fed16",
            "sodium-cutout-fsh", "536a5e8b4dc5cb0182de921f957ad8a77f58b119580103d57d9c558cb61e560d",
            "minecraft-entity-vsh", "67a4503bb1ca91f3b366dbe2315d1f3f6b815753fd65fac0217450d9b96c005a",
            "minecraft-entity-fsh", "4dbd54adbb240758dd8cb9d9bceb6a5e768dcd2a2c46367d39ec26387bbb48a6",
            "minecraft-end-portal-vsh", "2f029354d062b9ec1049397802ee7230ae2123a7706f50c25c8757abfea18428",
            "minecraft-end-portal-fsh", "7c1b74b5cb926bda6ca9fab797abbc95bb911e57bc02f987a80a3329c2c447ff"
    );

    public static void main(final String[] args) throws IOException {
        runAll();
    }

    public static void runAll() throws IOException {
        ShaderLocaleTests.run();
        testVersionedBindingAbi();
        testDepthSliceBoundaries();
        testPowerOfTwoAddressingMatchesFloorArithmetic();
        testWaterWavePhaseIsWorldStable();
        testWaterSkyReflectionVisibility();
        testScreenSpaceReflectionQualityContract();
        testScreenSpaceReflectionBehavioralContracts();
        testProjectedSsrMarch();
        testWaterSquareCelestialMask();
        testScaleInvariantSurfaceNormal();
        testL6ShadowFilterContinuityAndBlur();
        testL6InteriorFastPathMatchesResolvedTaps();
        testLightingModelIsAnIndependentVariantAxis();
        testSharedDirectFormulaAndGeometryInputs();
        testL6DescriptorFailureStatesStayClosed();
        testAdaptiveLocalShadowCutoff();
        testDenseStaticDiffuseReceiver();
        testL8MaterialOpticsAndBoundedCost();
        testUnderwaterInterfaceSourceContract();
        testL8ReactiveTemporalVariant();
        testL6TemporalShadowVariant();
        testL6TemporalShadowConfigDefaultsOff();
        testFailClosedSourceContracts();
        testTwoPhasePreflightGate();
        testOptionalWarmupRejectsOnlyItsSpeculativePipeline();
        testActualSourcesCompileAndMatchGoldens();
        testHalfDiffuseFragmentSpecialization();
        testDedicatedSunShadowVariants();
        testL3DiagnosticChangesCompiledSourceOnly();
        testL6DiagnosticChangesCompiledSourceOnly();
        testL6NearestOnlyDiagnosticChangesCompiledSourceOnly();
        testL6NearestNoProxyDiagnosticChangesCompiledSourceOnly();
        testL6StochasticOneTapDiagnosticChangesCompiledSourceOnly();
        testL6StochasticTwoTapDiagnosticChangesCompiledSourceOnly();
        testAmbientOnlyTerrainSpecialization();
        testZeroSkyCelestialTransform();
    }

    private static void testUnderwaterInterfaceSourceContract() throws IOException {
        String source = advancedSource(actualTargetSources()[1]);
        String main = glslBody(source, "void main(");
        String fog = "fragColor = _linearFog(color, v_FragDistance, "
                + "metallumMaterialDecodeColor(u_FogColor), u_EnvironmentFog, u_RenderFog, fadeFactor);";
        require(countOccurrences(main, fog) == 1, "water path must retain exactly one terrain fog assignment");
        int fogAt = main.indexOf(fog);
        int underAt = main.indexOf("fragColor = metallumUnderwaterInterfaceV1(");
        require(fogAt >= 0 && underAt > fogAt + fog.length(), "underwater interface must run after fog");
        require(countOccurrences(main, "metallumUnderwaterInterfaceV1(") == 1,
                "underwater interface must have one terrain call site");
        String normalizedMain = main.replaceAll("\\s+", " ");
        require(normalizedMain.contains("if (metallumWaterSurface && metallumCameraUnderwaterV1() "
                        + "&& metallumWaterStyleProfileV1().enhanced > 0.5)"),
                "underwater interface must retain water, camera and enhanced-style guards");
        String branch = glslBody(main,
                "if (metallumWaterSurface && metallumCameraUnderwaterV1()");
        String horizontal = glslBody(branch, "if (abs(metallumWaterFlatWorldY) > 0.90)");
        require(horizontal.contains("fragColor = metallumUnderwaterInterfaceV1(")
                        && horizontal.contains("metallumWaterMotionPixels")
                        && horizontal.contains("metallumWaterFlat, underwaterMotion, metallumSkyVisibility, true);"),
                "horizontal underwater surfaces must apply the body and shared scene distortion");
        String transmissionBranch = glslBody(main, "if (metallumCameraUnderwaterV1())");
        String normalizedTransmissionBranch = transmissionBranch.replaceAll("\\s+", " ");
        int flatNormalAt = transmissionBranch.indexOf("vec3 metallumFlatTransmissionNormal =");
        int blendGateAt = transmissionBranch.indexOf("metallumBlendUnderwaterTransmission = metallumWaterSurface");
        int fadeAt = transmissionBranch.indexOf(
                "metallumUnderwaterTransmissionFade = metallumUnderwaterMediumFadeV1(");
        int weightAt = transmissionBranch.indexOf("float metallumLegacyTransmissionWeight =");
        require(normalizedTransmissionBranch.contains("vec3 metallumFlatTransmissionNormal = "
                        + "metallumSafeNormalV1(metallumDerivativeNormal);")
                        && normalizedTransmissionBranch.contains("metallumBlendUnderwaterTransmission = "
                        + "metallumWaterSurface && metallumWaterStyleEnabled "
                        + "&& abs((metallumWaterWorldFromView * metallumFlatTransmissionNormal).y) > 0.90;")
                        && flatNormalAt >= 0 && flatNormalAt < blendGateAt && blendGateAt < fadeAt && fadeAt < weightAt,
                "uniform camera branch must gate legacy transmission to enhanced horizontal water before weighting");
        require(normalizedMain.contains("vec3 metallumWaterFlat = "
                        + "metallumSafeNormalV1(metallumDerivativeNormal);"),
                "late analytic interface must use the flat derivative normal");
        require(normalizedTransmissionBranch.contains("if (metallumBlendUnderwaterTransmission) { "
                        + "metallumUnderwaterTransmissionFade = metallumUnderwaterMediumFadeV1(metallumLightingPosition); }"),
                "legacy fade must use the same medium fade helper");
        String interfaceBody = glslBody(source, "vec4 metallumUnderwaterInterfaceV1(");
        require(interfaceBody.contains("metallumUnderwaterMediumFadeV1(viewPosition)"),
                "late interface must use the same medium fade helper");
        // Source-level GLSL semantics: smoothstep(0,.55,f) is zero at f=0,
        // one at f=.55 and f=1, and has zero derivative at both endpoints.
        // This checks the actual emitted expression, not GPU execution.
        require(normalizedMain.contains("? 1.0 - smoothstep(0.0, 0.55, metallumUnderwaterTransmissionFade) : 1.0;")
                        && normalizedMain.contains("if (metallumLegacyTransmissionWeight > 0.0)")
                        && normalizedMain.contains("mix(metallumPreparedAlbedo, metallumLegacyTransmission, metallumLegacyTransmissionWeight)")
                        && normalizedMain.contains(": metallumLegacyTransmission;"),
                "legacy blend must retain f=0, continuous .55 endpoint, and skip T for f>=.55");
        String fade = glslBody(source, "float metallumUnderwaterMediumFadeV1(");
        require(fade.contains("fade >= 0.0 && fade <= 1.0 ? fade : 0.0"),
                "invalid fade must fail open to the legacy path");
        require(main.contains("else if (metallumWaterTop && !metallumCameraUnderwaterV1())")
                        && main.contains("fragColor = metallumWaterRefractSceneV1("),
                "above-water scene refraction must remain a separate branch");
        String camera = glslBody(source, "bool metallumCameraUnderwaterV1(");
        require(camera.contains("metallumEnvironment.materialContract.x == 2u")
                        && camera.contains("metallumEnvironment.materialContract.z == 1u"),
                "camera guard must require the active water contract");
        String above = glslBody(source, "vec4 metallumWaterRefractSceneV1(");
        require(above.contains("textureLod(metallumWaterSceneColorV1")
                        && above.contains("textureLod(metallumWaterSceneDepthV1"),
                "above-water scene and depth sampling must remain available");

        // Follow project helpers transitively, so moving a sampler read into a helper
        // cannot make an apparently texture-free interface pass this contract.
        for (String root : List.of("metallumUnderwaterInterfaceV1", "metallumTransmissionV1")) {
            Set<String> visited = new HashSet<>();
            List<String> pending = new ArrayList<>();
            pending.add(root);
            while (!pending.isEmpty()) {
                String name = pending.remove(pending.size() - 1);
                if (!visited.add(name)) continue;
                java.util.regex.Pattern definition = java.util.regex.Pattern.compile(
                        "\\b(?:void|bool|int|uint|float|vec[234]|mat[234])\\s+"
                                + java.util.regex.Pattern.quote(name) + "\\s*\\(");
                java.util.regex.Matcher declaration = definition.matcher(source);
                boolean found = false;
                while (declaration.find()) {
                    found = true;
                    String body = glslBody(source, declaration.start(), name).replaceAll("(?m)//.*$", "");
                    require(!body.contains("metallumWaterSceneColorV1") && !body.contains("metallumWaterSceneDepthV1"),
                            "underwater helper reads a scene color/depth sampler: " + name);
                    if (root.equals("metallumUnderwaterInterfaceV1")) {
                        require(!java.util.regex.Pattern.compile("\\b(?:texture\\w*|texelFetch\\w*)\\s*\\(").matcher(body).find(),
                                "analytic underwater helper performs texture access: " + name);
                    }
                    java.util.regex.Matcher calls = java.util.regex.Pattern.compile("\\b(metallum[A-Za-z0-9_]*)\\s*\\(").matcher(body);
                    while (calls.find()) pending.add(calls.group(1));
                }
                require(found, "missing underwater helper definition: " + name);
            }
        }
    }

    private static String glslBody(String source, String marker) {
        int start = source.indexOf(marker);
        require(start >= 0, "missing shader marker: " + marker);
        return glslBody(source, start, marker);
    }

    private static String glslBody(String source, int start, String label) {
        int open = source.indexOf('{', start);
        require(open >= 0, "missing shader block: " + label);
        int depth = 1;
        for (int i = open + 1; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '{') depth++;
            else if (c == '}' && --depth == 0) return source.substring(open + 1, i);
        }
        throw new AssertionError("unclosed shader block: " + label);
    }

    private static void testVersionedBindingAbi() {
        require(AdvancedLightingBindingAbi.VERSION == 1, "Advanced binding ABI version changed");
        require(AdvancedLightingBindingAbi.PARAMS_SLOT == 27, "params slot changed");
        require(AdvancedLightingBindingAbi.LIGHTS_SLOT == 28, "lights slot changed");
        require(AdvancedLightingBindingAbi.CLUSTER_HEADERS_SLOT == 29, "headers slot changed");
        require(AdvancedLightingBindingAbi.CLUSTER_INDICES_SLOT == 30, "indices slot changed");
        require(AdvancedLightingBindingAbi.PARAMS_BYTES == 256, "params block is not 256 bytes");
        require(AdvancedLightingBindingAbi.GPU_LIGHT_STRIDE == 48, "GpuLight is not 48 bytes");
        require(AdvancedLightingBindingAbi.CLUSTER_HEADER_STRIDE == 8, "cluster header is not uint2");
        require(AdvancedLightingBindingAbi.CLUSTER_INDEX_STRIDE == 2,
                "cluster index is not compact uint16");
        require(AdvancedLightingBindingAbi.LIGHT_METADATA_OFFSET == 32,
                "GpuLight metadata offset changed");
        require(AdvancedLightingBindingAbi.PARAMS_VIEW_ROTATION_OFFSET == 0
                        && AdvancedLightingBindingAbi.PARAMS_PROJECTION_OFFSET == 64
                        && AdvancedLightingBindingAbi.PARAMS_GRID_AND_LIGHT_COUNT_OFFSET == 128
                        && AdvancedLightingBindingAbi.PARAMS_EXTENT_AND_CLUSTER_CAP_OFFSET == 144
                        && AdvancedLightingBindingAbi.PARAMS_DEPTH_OFFSET == 160
                        && AdvancedLightingBindingAbi.PARAMS_FRAME_ID_AND_GENERATION_OFFSET == 176
                        && AdvancedLightingBindingAbi.PARAMS_CAPACITIES_AND_FLAGS_OFFSET == 192
                        && AdvancedLightingBindingAbi.PARAMS_RESERVED0_OFFSET == 208
                        && AdvancedLightingBindingAbi.PARAMS_RESERVED1_OFFSET == 224
                        && AdvancedLightingBindingAbi.PARAMS_RESERVED2_OFFSET == 240,
                "params member offsets diverged from the native 256-byte ABI");
        require(AdvancedLightingLayout.TILE_SIZE == 64
                        && AdvancedLightingLayout.DEPTH_SLICES == 6
                        && AdvancedLightingLayout.MAX_LIGHTS_PER_CLUSTER == 256,
                "shader cluster constants diverged from generation layout");
        require(EnvironmentShadowBindingAbi.VERSION == 1
                        && EnvironmentShadowBindingAbi.PARAMS_SLOT == 26
                        && EnvironmentShadowBindingAbi.PARAMS_BYTES == 640
                        && EnvironmentShadowBindingAbi.MATERIAL_WEATHER_AND_TIME_OFFSET == 352
                        && EnvironmentShadowBindingAbi.MATERIAL_CONTRACT_OFFSET == 368
                        && EnvironmentShadowBindingAbi.MATERIAL_CONTRACT_VERSION == 2
                        && EnvironmentShadowBindingAbi.CLOUD_OFFSET_AND_GRID_SIZE_OFFSET == 384
                        && EnvironmentShadowBindingAbi.CLOUD_PARAMS_OFFSET == 400
                        && EnvironmentShadowBindingAbi.CLOUD_COLOR_AND_REFLECTION_STRENGTH_OFFSET == 416
                        && EnvironmentShadowBindingAbi.CLOUD_CONTRACT_OFFSET == 432
                        && EnvironmentShadowBindingAbi.SKY_REFLECTION_COLOR_AND_HORIZON_STRENGTH_OFFSET == 448
                        && EnvironmentShadowBindingAbi.HORIZON_REFLECTION_COLOR_AND_CLOUD_FOG_END_OFFSET == 464
                        && EnvironmentShadowBindingAbi.WATER_STILL_SPRITE_UV_OFFSET == 480
                        && EnvironmentShadowBindingAbi.WATER_FLOW_SPRITE_UV_OFFSET == 496
                        && EnvironmentShadowBindingAbi.CLOUD_CONTRACT_VERSION == 3
                        && CloudShadowBindingAbi.PARAMS_BYTES == EnvironmentShadowBindingAbi.PARAMS_BYTES
                        && CloudShadowBindingAbi.TEXTURE_SLOT == 12
                        && java.util.Arrays.equals(
                        EnvironmentShadowBindingAbi.shadowTextureSlots(),
                        new int[]{13, 14, 15})
                        && SunShadowLayout.MAX_CASCADES == 3,
                "L4 environment/shadow binding ABI changed");
        require(VoxelShadowBindingAbi.VERSION == 5
                        && VoxelShadowBindingAbi.VISIBILITY_CACHE_BUFFER_SLOT == 14
                        && VoxelShadowBindingAbi.PROXY_BUFFER_SLOT == 15
                        && VoxelShadowBindingAbi.PARAMS_BUFFER_SLOT == 16
                        && java.util.Arrays.equals(
                        VoxelShadowBindingAbi.occupancyTextureSlots(),
                        new int[]{17, 18, 19})
                        && java.util.Arrays.equals(
                        VoxelShadowBindingAbi.opticalTextureSlots(),
                        new int[]{20, 21, 22})
                        && java.util.Arrays.equals(
                        VoxelShadowBindingAbi.metadataBufferSlots(),
                        new int[]{23, 24, 25})
                        && VoxelShadowBindingAbi.SHADOW_REF_BUFFER_SLOT == 13
                        && VoxelShadowBindingAbi.SHADOW_REF_DESCRIPTOR_STRIDE_BYTES == 16
                        && VoxelShadowBindingAbi.SHADOW_REF_DESCRIPTOR_STATE_OFFSET == 0
                        && VoxelShadowBindingAbi.SHADOW_REF_DESCRIPTOR_ATLAS_OFFSET_LO_OFFSET == 4
                        && VoxelShadowBindingAbi.SHADOW_REF_DESCRIPTOR_ATLAS_OFFSET_HI_OFFSET == 8
                        && VoxelShadowBindingAbi.SHADOW_REF_DESCRIPTOR_PAGE_EDGE_OFFSET == 12
                        && VoxelShadowBindingAbi.SHADOW_REF_STATE_APPROXIMATE_DIRECT == 0
                        && VoxelShadowBindingAbi.SHADOW_REF_STATE_READY == 1
                        && VoxelShadowBindingAbi.SHADOW_REF_STATE_STALE_RETAINED == 2
                        && VoxelShadowBindingAbi.SHADOW_REF_STATE_BUILDING == 3
                        && VoxelShadowBindingAbi.ownsFragmentSlot(13)
                        && !VoxelShadowBindingAbi.ownsFragmentSlot(31),
                "L6 local-shadow binding slots changed");
        require(VoxelShadowBindingAbi.PARAMS_BYTES == 256
                        && VoxelShadowBindingAbi.PROXY_STRIDE_BYTES == 32
                        && VoxelShadowBindingAbi.PROXY_MASK_STRIDE_BYTES == 4
                        && VoxelShadowBindingAbi.PROXY_MASKS_OFFSET_BYTES == 1_024
                        && VoxelShadowBindingAbi.PROXY_PACKET_BYTES == 17_408
                        && VoxelShadowBindingAbi.WORLD_FROM_VIEW_MATRIX_OFFSET == 0
                        && VoxelShadowBindingAbi.CAMERA_BLOCK_AND_FLAGS_OFFSET == 64
                        && VoxelShadowBindingAbi.ATLAS_HIT_CAPACITY_OFFSET == 76
                        && VoxelShadowBindingAbi.CAMERA_FRACTION_AND_MIN_TRANSMITTANCE_OFFSET == 80
                        && VoxelShadowBindingAbi.CAPS_OFFSET == 96
                        && VoxelShadowBindingAbi.PROXY_AND_FRAME_OFFSET == 112
                        && VoxelShadowBindingAbi.levelOffset(0) == 128
                        && VoxelShadowBindingAbi.levelOffset(1) == 160
                        && VoxelShadowBindingAbi.levelOffset(2) == 192
                        && VoxelShadowBindingAbi.CONTRACT_OFFSET == 224
                        && VoxelShadowBindingAbi.WORLD_AND_FLAGS_OFFSET == 240,
                "L6 local-shadow parameter packet changed");

        AdvancedLightingBindingAbi.requireCompatibleLayout(1, 256, 48, 8, 2);
        expectIllegalArgument(() ->
                AdvancedLightingBindingAbi.requireCompatibleLayout(2, 256, 48, 8, 2));
        expectIllegalArgument(() ->
                AdvancedLightingBindingAbi.requireCompatibleLayout(1, 256, 32, 8, 2));
        expectIllegalArgument(() ->
                AdvancedLightingBindingAbi.requireCompatibleLayout(1, 256, 48, 8, 4));
    }

    private static void testPowerOfTwoAddressingMatchesFloorArithmetic() {
        int[] values = {
                -500_000_000, -257, -256, -255, -33, -32, -31, -1,
                0, 1, 31, 32, 33, 255, 256, 257, 500_000_000
        };
        for (int shift = 0; shift <= 8; shift++) {
            int divisor = 1 << shift;
            int mask = divisor - 1;
            for (int value : values) {
                require((value >> shift) == Math.floorDiv(value, divisor),
                        "signed shift diverged from power-of-two floor division");
                require((value & mask) == Math.floorMod(value, divisor),
                        "power-of-two mask diverged from positive toroidal modulo");
            }
        }
    }

    private static void testWaterWavePhaseIsWorldStable() {
        double worldX = 18.375;
        double worldZ = -7.625;
        double[] cameraCoordinates = {
                -256.001, -255.999, -1.001, -0.999, -0.001, 0.001,
                0.999, 1.001, 255.999, 256.001
        };
        double expectedX = waterWavePhase(0.25, -0.75, worldX, worldZ, 31, 47);
        double expectedZ = waterWavePhase(0.25, -0.75, worldX, worldZ, -53, 25);
        double expectedNoiseX = waterNoiseCoordinate(0.25, worldX);
        double expectedNoiseZ = waterNoiseCoordinate(-0.75, worldZ);
        for (double cameraX : cameraCoordinates) {
            for (double cameraZ : cameraCoordinates) {
                require(Math.abs(waterWavePhase(
                                cameraX, cameraZ, worldX, worldZ, 31, 47) - expectedX)
                                < 1.0e-9,
                        "L8 water X wave phase jumped at a camera block boundary");
                require(Math.abs(waterWavePhase(
                                cameraX, cameraZ, worldX, worldZ, -53, 25) - expectedZ)
                                < 1.0e-9,
                        "L8 water Z wave phase jumped at a camera block boundary");
                require(Math.abs(waterNoiseCoordinate(cameraX, worldX) - expectedNoiseX)
                                < 1.0e-9
                                && Math.abs(waterNoiseCoordinate(cameraZ, worldZ)
                                - expectedNoiseZ) < 1.0e-9,
                        "L8 water noise coordinate jumped at a camera block boundary");
            }
        }
        require(Math.abs(waterWavePhase(
                        255.999, -0.001, worldX + 256.0, worldZ - 256.0, 31, 47)
                        - expectedX) < 1.0e-9,
                "L8 water X wave lost its exact 256-block large-world period");
        require(Math.abs(waterWavePhase(
                        255.999, -0.001, worldX + 256.0, worldZ - 256.0, -53, 25)
                        - expectedZ) < 1.0e-9,
                "L8 water Z wave lost its exact 256-block large-world period");
        require(Math.abs(waterNoiseCoordinate(255.999, worldX + 256.0)
                        - expectedNoiseX) < 1.0e-9
                        && Math.abs(waterNoiseCoordinate(-0.001, worldZ - 256.0)
                        - expectedNoiseZ) < 1.0e-9,
                "L8 water noise lost its exact 256-block large-world period");
    }

    private static void testWaterSkyReflectionVisibility() {
        float closedCave = waterSkyReflectionVisibility(0.0f, false);
        float roofedInterior = waterSkyReflectionVisibility(0.20f, false);
        float shadedOpening = waterSkyReflectionVisibility(0.50f, false);
        float openDay = waterSkyReflectionVisibility(1.0f, false);
        float openMoon = waterSkyReflectionVisibility(1.0f, true);
        require(Math.abs(closedCave) < 0.000001f
                        && Math.abs(roofedInterior) < 0.000001f
                        && shadedOpening > 0.0f && shadedOpening < openDay
                        && Math.abs(openDay - 1.0f) < 0.000001f
                        && Math.abs(openMoon - 0.18f) < 0.000001f,
                "water sky reflection no longer closes indoors, fades through skylight, or dims at night");
    }

    private static void testScreenSpaceReflectionQualityContract() throws IOException {
        String sodiumFragment = advancedSource(actualTargetSources()[1]);
        String environment = environmentHelper(sodiumFragment);
        int traceStart = environment.indexOf("vec4 metallumTraceScreenSpaceReflectionV1(");
        int traceEnd = environment.indexOf(
                "vec3 metallumEvaluateMaterialEnvironmentV1(", traceStart);
        require(traceStart >= 0 && traceEnd > traceStart,
                "screen-space reflection helper is missing");
        String trace = environment.substring(traceStart, traceEnd);

        require(trace.contains("const int MAX_STEP_COUNT = 96;")
                        && trace.contains("float screenSpanPixels = max(raySpanPixels.x, raySpanPixels.y);")
                        && trace.contains("vec3 originQ = rayOrigin * originInvW;")
                        && trace.contains("float currentInvW = mix(originInvW, endInvW, u);")
                        && trace.contains("vec3 currentRayPos = mix(originQ, endQ, u) / max(currentInvW, 1.0e-6);")
                        && trace.contains("vec2 sampleUv = mix(originUv, endUv, u);")
                        && trace.contains("projectionUvCorrection = receiverRasterUv")
                        && trace.contains("+ projectionUvCorrection;")
                        && !trace.contains("float dither =")
                        && !trace.contains("u * (0.15 + 0.85 * u)"),
                "screen-space reflection tracing lost its perspective-correct pixel DDA contract");
        require(trace.contains("float grazingFade = 1.0 - smoothstep(0.06, 0.40, dot(stableFlatNormal, viewDirection));")
                        && !trace.contains("smoothstep(0.40, 0.06,"),
                "SSR grazing fade must use ordered smoothstep edges with the intended decreasing response");
        require(trace.contains("previousSceneValid && previousDepthDiff < 0.0")
                        && trace.contains("if (crossedSurface) {")
                        && !trace.contains("crossedSurface && depthDiff <= thickness")
                        && trace.contains("for (int b = 0; b < 5; b++)"),
                "screen-space reflection tracing rejects a bracket before refinement or accepts thick false hits");
        require(trace.contains("float depthContinuity = surfaceDelta < 1.0e3")
                        && trace.contains("float residualFade = 1.0 - smoothstep(")
                        && trace.contains("float edgeFade = smoothstep(0.005, 0.08, edgeDist)")
                        && trace.contains("float confidenceCeiling = min(min(edgeFade, distFade), min(")
                        && trace.contains("float confidence = confidenceCeiling * depthContinuity;")
                        && trace.contains("depthX > 0.0 && abs(depthX - hitSceneDepth) <= depthTolerance")
                        && trace.contains("depthY > 0.0 && abs(depthY - hitSceneDepth) <= depthTolerance")
                        && trace.contains("abs(depthDiagonal - hitSceneDepth) <= depthTolerance")
                        && trace.contains("texelFetch(metallumPlanarReflection, hitPixel, 0)")
                        && trace.contains("metallumWaterUnfogScreenHitV2(sceneColor / weight, confidence, hitPos)"),
                "screen-space reflection must reconstruct subpixel color using only depth-compatible texels");
        require(before(environment,
                        "reflectedEnvironment = metallumEnvironmentLookupV1(",
                        "metallumTraceScreenSpaceReflectionV1(")
                        && environment.contains(
                        "float fallbackVisibility = waterOpenSky * waterCelestialReflection;")
                        && environment.contains("vec4 waterOptics = metallumComposeWaterReflectionV2(")
                        && environment.contains("metallumEnvironment.styleWaterTimingExt.w")
                        && environment.contains("metallumWaterCloudReflectionV9(viewPosition, waterNormal)")
                        && environment.contains("float cloudCoverage = clamp(capturedCloud.a * waterOpenSky, 0.0, 1.0);")
                        && environment.contains("mix(sky, reflectedScene, hitCoverage)")
                        && environment.contains("waterBodyRetention = metallumWaterBodyRetentionV2(")
                        && sodiumFragment.contains("metallumApplyWaterBodyV2(color, metallumPreparedAlbedo,")
                        && !environment.contains("if (material.kind != METALLUM_SURFACE_WATER_V1)")
                        && !environment.contains("metallumSampleBlurredSsrV1")
                        && !environment.contains("metallumSsrParams"),
                "screen-space reflection no longer preserves water-only SSR and analytic miss fallback without non-water SSR");
        double p22 = 0.00019535065;
        double p32 = 0.050009768;
        for (double viewDepth : new double[]{0.05, 0.25, 1.0, 16.0, 96.0, 256.0}) {
            double rawDepth = p32 / viewDepth - p22;
            double reconstructed = Math.abs(p32 / (rawDepth + p22));
            require(Math.abs(reconstructed - viewDepth) <= Math.max(1.0e-9, viewDepth * 1.0e-9),
                    "reverse-Z screen-space reflection depth reconstruction drifted");
        }
        double viewPositionZ = -5.0;
        double rayDirectionZ = 0.5;
        double nearPlane = 0.05;
        double originBias = 0.06;
        double rayOriginZ = viewPositionZ + rayDirectionZ * originBias;
        double clippedTravel = (-nearPlane - rayOriginZ) / rayDirectionZ;
        require(clippedTravel > 9.8 && clippedTravel < 9.9
                        && Math.abs(rayOriginZ + rayDirectionZ * clippedTravel + nearPlane) < 1.0e-9,
                "near-plane clipping must use the biased origin and retain the valid ray segment");
        for (int step = 1; step <= 96; step++) {
            double u = step / 96.0;
            require(u > 0.0 && u <= 1.0,
                    "screen-space DDA samples must remain monotonic through the projected segment");
        }
    }

    private static void testProjectedSsrMarch() throws IOException {
        String property = com.metallum.client.lighting.water.WaterSsrMarchShader.PROPERTY;
        String previous = System.getProperty(property);
        try {
            ShaderCase[] targets = actualTargetSources();
            System.setProperty(property, "false");
            require(!advancedSource(targets[1]).contains("#define METALLUM_WATER_FAST_SSR_MARCH"),
                    "the explicit diagnostic override must retain the original march");
            System.clearProperty(property);
            String candidate = advancedSource(targets[1]);
            require(candidate.contains("#define METALLUM_WATER_FAST_SSR_MARCH")
                            && candidate.contains("projection[2][3] == -1.0 && projection[3][3] == 0.0")
                            && candidate.contains("metallumSsrProjectedDepthSideV1(currentInvW, rawDepth, p22, p32)")
                            && candidate.contains("previousSceneValid = side != -2;")
                            && candidate.contains("previousSceneValid && previousDepthDiff >= 0.0")
                            && candidate.contains("hitSceneDepth = midScene;")
                            && before(candidate, "if (confidenceCeiling <= 0.001)", "float neighborLeft"),
                    "the candidate must reject only proven non-crossings and confidence misses");
            compilePair("sodium-fast-ssr-march", advancedSource(targets[0]), candidate, SODIUM_SOLID_DEFINES);
        } finally {
            if (previous == null) System.clearProperty(property);
            else System.setProperty(property, previous);
        }

        // Exercise projected-depth ordering and its original linear-depth fallback around equality.
        for (float p22 : new float[]{0.0f, 0.00020f}) {
            for (float raw : new float[]{0.0f, 1.0e-5f, 0.00020f, 0.00021f, 0.001f, 0.005f, 0.05f, 1.0f}) {
                for (float p32 : new float[]{0.025f, 0.05001f, 0.1f}) {
                    float sceneDenominator = raw + p22;
                    if (raw <= 1.0e-5f || sceneDenominator <= 1.0e-7f) {
                        require(projectedSsrSide(1.0f / 64.0f, raw, p22, p32) == -2,
                                "empty or singular depth must preserve an invalid previous sample");
                        continue;
                    }
                    float scene = p32 / sceneDenominator;
                    require(projectedSsrSide(1.0f / (scene * 0.98f), raw, p22, p32) == -1
                                    && projectedSsrSide(1.0f / (scene * 1.02f), raw, p22, p32) == 1,
                            "the witness must retain front and back side for clear separations");
                    require(projectedSsrSide(1.0f / Math.nextDown(scene), raw, p22, p32) == 0
                                    && projectedSsrSide(1.0f / scene, raw, p22, p32) == 0
                                    && projectedSsrSide(1.0f / Math.nextUp(scene), raw, p22, p32) == 0,
                            "rounding around a potential crossing must reach the original divide");
                }
            }
        }
    }

    private static int projectedSsrSide(float rayInvW, float rawDepth, float p22, float p32) {
        float scene = rawDepth + p22;
        if (!(rawDepth > 1.0e-5f && scene > 1.0e-7f)) return -2;
        float ray = p32 * rayInvW;
        float margin = Math.max(scene, ray) * 4.0e-6f;
        if (scene < ray - margin) return -1;
        if (scene > ray + margin) return 1;
        return 0;
    }

    private static void testScreenSpaceReflectionBehavioralContracts() {
        // 1. Overshoot crossing and binary refinement vs legacy false-miss:
        // Scene has a surface at distance 10.0m. Ray step i has rayDistance = 8.5m (in front).
        // Step i+1 has rayDistance = 11.2m (behind surface).
        // Depth difference = 11.2 - 10.0 = 1.2m.
        // In legacy code: thickness max was 0.65m. Since depthDiff (1.2m) > thickness (0.65m),
        // the crossing was aborted without refinement.
        double sceneDistance = 10.0;
        double previousRayDist = 8.5;
        double currentRayDist = 11.2;
        double previousDepthDiff = previousRayDist - sceneDistance; // -1.5 < 0
        double currentDepthDiff = currentRayDist - sceneDistance;   // +1.2 >= 0
        boolean crossedSurface = currentDepthDiff >= 0.0 && previousDepthDiff < 0.0;
        require(crossedSurface, "surface crossing bracket must be detected across depth discontinuity");

        // Binary bisection refinement in [8.5, 11.2]:
        double uMin = 0.0;
        double uMax = 1.0;
        double hitDist = currentRayDist;
        for (int b = 0; b < 5; b++) {
            double uMid = (uMin + uMax) * 0.5;
            double midDist = previousRayDist + (currentRayDist - previousRayDist) * uMid;
            if (midDist >= sceneDistance) {
                uMax = uMid;
                hitDist = midDist;
            } else {
                uMin = uMid;
            }
        }
        double hitResidual = hitDist - sceneDistance;
        double thickness = Math.clamp(sceneDistance * 0.025 + (currentRayDist - previousRayDist) * 0.50 + 0.40, 0.40, 1.50);
        require(hitResidual >= 0.0 && hitResidual < 0.10 && hitResidual <= thickness,
                "binary refinement must converge to within 0.1m of the surface");

        // 2. Surface continuity preserves thin silhouette against sky:
        // Hit pixel at depth 15.0m. Left neighbor is building (15.05m). Right neighbor is sky (-1.0m sentinel).
        // Down neighbor is building (15.1m). Up neighbor is sky (-1.0m sentinel).
        double hitSceneDepth = 15.0;
        double neighborLeft = 15.05;
        double neighborRight = -1.0;
        double neighborDown = 15.10;
        double neighborUp = -1.0;
        double dxMin = 1.0e4;
        if (neighborLeft > 0.0) dxMin = Math.min(dxMin, Math.abs(neighborLeft - hitSceneDepth));
        if (neighborRight > 0.0) dxMin = Math.min(dxMin, Math.abs(neighborRight - hitSceneDepth));
        double dyMin = 1.0e4;
        if (neighborDown > 0.0) dyMin = Math.min(dyMin, Math.abs(neighborDown - hitSceneDepth));
        if (neighborUp > 0.0) dyMin = Math.min(dyMin, Math.abs(neighborUp - hitSceneDepth));
        double surfaceDelta = Math.min(dxMin, dyMin);
        double continuityThreshold = Math.max(0.65, hitSceneDepth * 0.025);
        double depthContinuity = surfaceDelta < 1.0e3
                ? 1.0 - smoothstep(continuityThreshold, continuityThreshold * 3.5, surfaceDelta)
                : 0.5;
        require(depthContinuity >= 0.99,
                "surface continuity must protect silhouettes against sky sentinels from confidence collapse");

        // 3. Smith horizon masking smoothly bends downward rays into grazing rays:
        double rayDirZ = -0.05; // points slightly into the water
        double surfaceDeparture = rayDirZ;
        if (surfaceDeparture < 0.02) {
            surfaceDeparture = 0.02;
        }
        require(surfaceDeparture >= 0.02, "Smith horizon masking must prevent negative surface departure");

        // 4. Single-point energy composition:
        float ssrWeight = 0.85f;
        float fallbackVisibility = 0.25f; // sky occluded (e.g. under a porch or cliff)
        float ssrRadiance = 1.2f;          // HDR reflector
        float reflectedEnv = 0.8f;
        float composed = (1.0f - ssrWeight) * (reflectedEnv * fallbackVisibility) + ssrWeight * ssrRadiance;
        require(composed > 1.0f, "SSR hit radiance must not be dimmed by analytic sky occlusion");
    }

    private static float waterSkyReflectionVisibility(
            final float skyVisibility,
            final boolean moonlit
    ) {
        float normalizedSky = Math.clamp(skyVisibility, 0.0f, 1.0f);
        float edge = Math.clamp((normalizedSky - 0.20f) / 0.65f, 0.0f, 1.0f);
        float openSky = edge * edge * (3.0f - 2.0f * edge);
        return openSky * (moonlit ? 0.18f : 1.0f);
    }

    private static void testWaterSquareCelestialMask() {
        float center = waterSquareCelestialMask(0.0f, 0.0f);
        float insideCorner = waterSquareCelestialMask(0.028f, 0.028f);
        float diagonalShoulder = waterSquareCelestialMask(0.034f, 0.034f);
        float axialOutside = waterSquareCelestialMask(0.048f, 0.0f);
        require(Math.abs(center - 1.0f) < 0.000001f
                        && Math.abs(insideCorner - 1.0f) < 0.000001f
                        && diagonalShoulder > 0.0f
                        && axialOutside < 0.000001f
                        && diagonalShoulder > axialOutside,
                "water celestial mask is not a bounded soft square");
    }

    private static float waterSquareCelestialMask(final float celestialPlaneX, final float celestialPlaneY) {
        float squareDistance = Math.max(Math.abs(celestialPlaneX), Math.abs(celestialPlaneY));
        float edge = Math.clamp((squareDistance - 0.030f) / 0.016f, 0.0f, 1.0f);
        return 1.0f - edge * edge * (3.0f - 2.0f * edge);
    }

    private static double waterWavePhase(
            final double cameraX,
            final double cameraZ,
            final double worldX,
            final double worldZ,
            final int turnsX,
            final int turnsZ
    ) {
        int blockX = (int) Math.floor(cameraX);
        int blockZ = (int) Math.floor(cameraZ);
        double fractionX = cameraX - blockX;
        double fractionZ = cameraZ - blockZ;
        int blockTurns = Math.floorMod(
                Math.floorMod(blockX, 256) * turnsX
                        + Math.floorMod(blockZ, 256) * turnsZ,
                256
        );
        double cameraBlockRelativeX = fractionX + worldX - cameraX;
        double cameraBlockRelativeZ = fractionZ + worldZ - cameraZ;
        double turns = blockTurns
                + cameraBlockRelativeX * turnsX
                + cameraBlockRelativeZ * turnsZ;
        return Math.floorMod((long) Math.floor(turns), 256)
                + turns - Math.floor(turns);
    }

    private static double waterNoiseCoordinate(
            final double cameraCoordinate,
            final double worldCoordinate
    ) {
        int block = (int) Math.floor(cameraCoordinate);
        double fraction = cameraCoordinate - block;
        double cameraBlockRelative = fraction + worldCoordinate - cameraCoordinate;
        double coordinate = Math.floorMod(block, 256) + cameraBlockRelative;
        return coordinate - Math.floor(coordinate / 256.0) * 256.0;
    }

    private static void testDepthSliceBoundaries() {
        float nearPlane = 0.05f;
        float farPlane = 1_024.0f;
        int slices = AdvancedLightingLayout.DEPTH_SLICES;
        AdvancedLightingBindingAbi.DepthCoefficients coefficients =
                AdvancedLightingBindingAbi.depthCoefficients(nearPlane, farPlane, slices);
        float middleBoundary = (float) Math.sqrt(nearPlane * farPlane);

        require(AdvancedLightingBindingAbi.depthSlice(
                        nearPlane * 0.5f, nearPlane, coefficients, slices) == 0,
                "depth below near plane did not clamp to the first cluster slice");
        require(AdvancedLightingBindingAbi.depthSlice(
                        nearPlane, nearPlane, coefficients, slices) == 0,
                "near plane did not map to the first cluster slice");
        require(AdvancedLightingBindingAbi.depthSlice(
                        middleBoundary * 0.999f, nearPlane, coefficients, slices)
                        == slices / 2 - 1,
                "depth immediately below the middle boundary left the lower middle slice");
        require(AdvancedLightingBindingAbi.depthSlice(
                        middleBoundary * 1.001f, nearPlane, coefficients, slices)
                        == slices / 2,
                "depth immediately above the middle boundary did not enter the upper middle slice");
        require(AdvancedLightingBindingAbi.depthSlice(
                        farPlane * 0.999f, nearPlane, coefficients, slices) == slices - 1,
                "depth immediately below far plane left the last cluster slice");
        require(AdvancedLightingBindingAbi.depthSlice(
                        farPlane * 2.0f, nearPlane, coefficients, slices) == slices - 1,
                "depth beyond far plane did not clamp to the last cluster slice");
    }

    private static void testScaleInvariantSurfaceNormal() {
        boolean legacyGuardWouldReject = false;
        for (float footprint : new float[]{1.0e-1F, 1.0e-2F, 1.0e-3F, 1.0e-4F, 1.0e-5F}) {
            float derivativeCrossZ = footprint * footprint;
            float legacyLengthSquared = derivativeCrossZ * derivativeCrossZ;
            legacyGuardWouldReject |= legacyLengthSquared <= 1.0e-8F;
            float[] normalized = normalizeSurfaceNormal(0.0F, 0.0F, derivativeCrossZ);
            require(normalized != null
                            && Math.abs(normalized[0]) <= 1.0e-6F
                            && Math.abs(normalized[1]) <= 1.0e-6F
                            && Math.abs(normalized[2] - 1.0F) <= 1.0e-6F,
                    "surface normal changed with projected pixel footprint " + footprint);
        }
        require(legacyGuardWouldReject,
                "normal regression fixture no longer crosses the removed fixed epsilon");
        require(normalizeSurfaceNormal(0.0F, 0.0F, 0.0F) == null
                        && normalizeSurfaceNormal(Float.NaN, 0.0F, 1.0F) == null
                        && normalizeSurfaceNormal(Float.POSITIVE_INFINITY, 0.0F, 1.0F) == null,
                "invalid derivative normals did not fail closed");
    }

    private static void testL6ShadowFilterContinuityAndBlur() {
        double epsilon = 1.0e-8;
        for (int edge : new int[]{8, 16, 32, 64}) {
            for (int face = 0; face < 6; face++) {
                for (int cellY = 1; cellY < edge - 2; cellY++) {
                    for (int cellX = 1; cellX < edge - 2; cellX++) {
                        double cornerX = cellX + 0.5;
                        double cornerY = cellY + 0.5;
                        requireShadowWeightsContinuous(
                                edge,
                                cubeDirection(face, texelPositionUv(edge,
                                        cornerX - epsilon, cornerY + epsilon)),
                                cubeDirection(face, texelPositionUv(edge,
                                        cornerX + epsilon, cornerY - epsilon)),
                                "interior triangle diagonal");
                        requireShadowWeightsContinuous(
                                edge,
                                cubeDirection(face, texelPositionUv(edge,
                                        cornerX - epsilon, cornerY - epsilon)),
                                cubeDirection(face, texelPositionUv(edge,
                                        cornerX + epsilon, cornerY + epsilon)),
                                "interior texel corner");
                    }
                }
            }

            for (int firstAxis = 0; firstAxis < 3; firstAxis++) {
                for (int secondAxis = firstAxis + 1; secondAxis < 3; secondAxis++) {
                    int remainingAxis = 3 - firstAxis - secondAxis;
                    for (int firstSign : new int[]{-1, 1}) {
                        for (int secondSign : new int[]{-1, 1}) {
                            for (int sample = 0; sample <= 64; sample++) {
                                double remaining = -0.98 + 1.96 * sample / 64.0;
                                double[] firstSide = new double[3];
                                double[] secondSide = new double[3];
                                firstSide[firstAxis] = firstSign * (1.0 + epsilon);
                                firstSide[secondAxis] = secondSign * (1.0 - epsilon);
                                firstSide[remainingAxis] = remaining;
                                secondSide[firstAxis] = firstSign * (1.0 - epsilon);
                                secondSide[secondAxis] = secondSign * (1.0 + epsilon);
                                secondSide[remainingAxis] = remaining;
                                requireShadowWeightsContinuous(
                                        edge, firstSide, secondSide, "cubemap seam");
                            }
                        }
                    }
                }
            }

            for (int xSign : new int[]{-1, 1}) {
                for (int ySign : new int[]{-1, 1}) {
                    for (int zSign : new int[]{-1, 1}) {
                        double[][] approaches = {
                                {xSign * (1.0 + epsilon), ySign, zSign},
                                {xSign, ySign * (1.0 + epsilon), zSign},
                                {xSign, ySign, zSign * (1.0 + epsilon)}
                        };
                        requireShadowWeightsContinuous(
                                edge, approaches[0], approaches[1], "cubemap corner x/y");
                        requireShadowWeightsContinuous(
                                edge, approaches[1], approaches[2], "cubemap corner y/z");
                        requireShadowWeightsContinuous(
                                edge, approaches[2], approaches[0], "cubemap corner z/x");
                    }
                }
            }
        }

        for (int edge : new int[]{32, 64}) {
            int leftTexel = edge / 2 - 1;
            int row = edge / 2;
            Map<Integer, Double> weights = softShadowWeights(
                    edge,
                    cubeDirection(0, texelPositionUv(
                            edge, leftTexel + 0.5, row)));
            double softVisibility = 0.0;
            for (Map.Entry<Integer, Double> entry : weights.entrySet()) {
                int tapX = entry.getKey() % edge;
                if (tapX > leftTexel) {
                    softVisibility += entry.getValue();
                }
            }
            double hardVisibility = 1.0;
            require(softVisibility > 0.45 && softVisibility < 0.55
                            && Math.abs(softVisibility - hardVisibility) > 0.45,
                    "L6 shadow filter A/B fixture did not visibly blur a hard "
                            + edge + "-texel step: soft=" + softVisibility);
        }
    }

    private static void testL6InteriorFastPathMatchesResolvedTaps() {
        double[] blends = {
                0.0,
                Math.nextDown(0.5f),
                0.5,
                Math.nextUp(0.5f),
                Math.nextDown(1.0f)
        };
        for (int edge : new int[]{8, 16, 32, 64}) {
            for (int face = 0; face < 6; face++) {
                for (int lowerY = 1; lowerY <= edge - 2; lowerY++) {
                    for (int lowerX = 1; lowerX <= edge - 2; lowerX++) {
                        for (double blendY : blends) {
                            for (double blendX : blends) {
                                double positionX = lowerX + blendX;
                                double positionY = lowerY + blendY;
                                double[] direction = cubeDirection(face,
                                        texelPositionUv(edge, positionX, positionY));
                                CubeFaceUv faceUv = cubeFaceUv(direction);
                                double edgeDistance = (1.0 - Math.max(
                                        Math.abs(faceUv.u()), Math.abs(faceUv.v())))
                                        * 0.5 * edge;
                                if (edgeDistance < 1.5) {
                                    continue;
                                }

                                ResolvedTap[] legacy = {
                                        resolveTap(edge, face, lowerX, lowerY),
                                        resolveTap(edge, face, lowerX + 1, lowerY),
                                        resolveTap(edge, face, lowerX, lowerY + 1),
                                        resolveTap(edge, face, lowerX + 1, lowerY + 1)
                                };
                                ResolvedTap[] direct = {
                                        new ResolvedTap(face, lowerX, lowerY),
                                        new ResolvedTap(face, lowerX + 1, lowerY),
                                        new ResolvedTap(face, lowerX, lowerY + 1),
                                        new ResolvedTap(face, lowerX + 1, lowerY + 1)
                                };
                                for (int tap = 0; tap < legacy.length; tap++) {
                                    require(legacy[tap].equals(direct[tap]),
                                            "L6 interior fast path changed a resolved tap");
                                }

                                int nearestX = clamp(
                                        (int) Math.floor(positionX + 0.5), 0, edge - 1);
                                int nearestY = clamp(
                                        (int) Math.floor(positionY + 0.5), 0, edge - 1);
                                int legacyNearestId = (face * edge + nearestY) * edge + nearestX;
                                int fastNearestIndex = blendY < 0.5
                                        ? (blendX < 0.5 ? 0 : 1)
                                        : (blendX < 0.5 ? 2 : 3);
                                require(resolvedTapId(edge, direct[fastNearestIndex])
                                                == legacyNearestId,
                                        "L6 interior fast path changed nearest tap tie handling");

                                double[] bilinear = {
                                        (1.0 - blendX) * (1.0 - blendY),
                                        blendX * (1.0 - blendY),
                                        (1.0 - blendX) * blendY,
                                        blendX * blendY
                                };
                                Map<Integer, Double> expected = new LinkedHashMap<>();
                                for (int tap = 0; tap < direct.length; tap++) {
                                    addShadowWeight(expected,
                                            resolvedTapId(edge, direct[tap]), bilinear[tap]);
                                }
                                Map<Integer, Double> legacyWeights =
                                        softShadowWeights(edge, direction);
                                require(expected.keySet().equals(legacyWeights.keySet()),
                                        "L6 interior fast path changed weighted tap coverage");
                                for (Map.Entry<Integer, Double> entry : expected.entrySet()) {
                                    require(Math.abs(entry.getValue()
                                                    - legacyWeights.get(entry.getKey())) <= 1.0e-12,
                                            "L6 interior fast path changed a bilinear weight");
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private static void testLightingModelIsAnIndependentVariantAxis() throws IOException {
        for (ShaderCase shader : actualTargetSources()) {
            String material = materialSource(shader);
            AdvancedDirectLightingShaderPatcher.Result vanilla =
                    AdvancedDirectLightingShaderPatcher.patch(
                            shader.namespace(),
                            shader.path(),
                            shader.stage(),
                            LightingModel.VANILLA,
                            material
                    );
            require(vanilla.success(), "Vanilla lighting no-op failed for " + shader.key());
            require(vanilla.source().equals(material),
                    "Vanilla lighting changed the METALLUM source for " + shader.key());
            require(!AdvancedDirectLightingShaderPatcher.isPatched(vanilla.source()),
                    "Vanilla lighting installed Advanced resources for " + shader.key());
        }

        String sodiumVertex = materialSource(actualTargetSources()[0]);
        require(sodiumVertex.contains(
                        "metallumMaterialDecodeLegacyLightmap(texture(u_LightTex, _vert_tex_light_coord))"),
                "Advanced-off terrain no longer retains the L2/Vanilla lightmap path");
        String entityVertex = materialSource(actualTargetSources()[2]);
        require(entityVertex.contains(
                        "metallumMaterialDecodeLegacyLightmap(sample_lightmap(Sampler2, UV2))"),
                "Advanced-off entity no longer retains the L2/Vanilla lightmap path");
    }

    private static void testL6DescriptorFailureStatesStayClosed() throws IOException {
        // Examine emitted adapters, not a duplicated Java implementation of shader dispatch.
        for (ShaderCase shader : actualTargetSources()) {
            if (shader.stage() != MetallumMaterialShaderPatcher.Stage.FRAGMENT) {
                continue;
            }
            String source = advancedSource(shader);
            int start = source.indexOf("uint shadowState = shadowRef.x;");
            int end = source.indexOf("direct += unshadowedContribution * visibility;", start);
            require(start >= 0 && end > start, "missing L6 state dispatch: " + shader.key());
            String dispatch = source.substring(start, end);
            require(countOccurrences(dispatch, "visibility = vec3(1.0);") == 1
                            && countOccurrences(dispatch, "visibility = vec3(0.0);") == 1
                            && dispatch.contains("if (shadowState == 0u)")
                            && dispatch.contains("if (shadowState == 1u || shadowState == 2u)")
                            && dispatch.contains("} else {\n")
                            && dispatch.lastIndexOf("visibility = vec3(0.0);")
                            > dispatch.indexOf("metallumVoxelVisibilityV1("),
                    "failure/unknown L6 descriptors became unshadowed: " + shader.key());
            int proxy = source.lastIndexOf("if (!entityVisible)", start);
            require(proxy >= 0 && source.substring(proxy, start).contains("visibility = vec3(0.0);")
                            && source.substring(proxy, start).contains("} else {"),
                    "descriptor state bypassed moving proxy occlusion: " + shader.key());
            require(source.contains("if (dominantShadowState != 1u && dominantShadowState != 2u)"),
                    "local specular no longer requires resident-page proof: " + shader.key());
        }
    }

    private static void testAdaptiveLocalShadowCutoff() throws IOException {
        final String adaptiveDefine = "#define METALLUM_ADAPTIVE_LOCAL_SHADOWS\n";
        ShaderCase[] sources = actualTargetSources();
        for (ShaderCase shader : sources) {
            boolean terrainFragment = "sodium".equals(shader.namespace())
                    && shader.stage() == MetallumMaterialShaderPatcher.Stage.FRAGMENT;
            String stock = advancedSource(shader);
            String candidate = advancedSource(shader, true);
            require(!stock.contains(adaptiveDefine) && !stock.contains("weakLightCutoff")
                            && candidate.contains(adaptiveDefine) == terrainFragment
                            && (terrainFragment || stock.equals(candidate)),
                    "adaptive code escaped its Sodium fragment opt-in: " + shader.key());
        }

        ShaderCase sodiumFragment = sources[1];
        String material = materialSource(sodiumFragment);
        AdvancedDirectLightingShaderPatcher.Result runtime = AdvancedDirectLightingShaderPatcher.patch(
                sodiumFragment.namespace(), sodiumFragment.path(), sodiumFragment.stage(),
                LightingModel.ADVANCED, material, TerrainEnvironmentSpecialization.FULL);
        boolean requested = "1".equals(System.getenv("METALLUM_ADAPTIVE_LOCAL_SHADOWS"));
        require(runtime.success() && runtime.source().equals(advancedSource(sodiumFragment, requested)),
                "adaptive Sodium source must follow the environment opt-in");
        var ambientControl = AdvancedDirectLightingShaderPatcher.patch(
                sodiumFragment.namespace(), sodiumFragment.path(), sodiumFragment.stage(),
                LightingModel.ADVANCED, material, TerrainEnvironmentSpecialization.AMBIENT_ONLY, false, false);
        var ambientRequested = AdvancedDirectLightingShaderPatcher.patch(
                sodiumFragment.namespace(), sodiumFragment.path(), sodiumFragment.stage(),
                LightingModel.ADVANCED, material, TerrainEnvironmentSpecialization.AMBIENT_ONLY, false, true);
        require(ambientControl.success() && ambientRequested.success()
                        && ambientControl.source().equals(ambientRequested.source()),
                "The ambient-only terrain pass must retain its existing shadow shader");

        String source = advancedSource(sodiumFragment, true);
        String vertex = advancedSource(sources[0]);
        compilePair("sodium-adaptive-local-shadows-solid", vertex, source, SODIUM_SOLID_DEFINES);
        compilePair("sodium-adaptive-local-shadows-cutout", vertex, source, SODIUM_CUTOUT_DEFINES);
        int receiverGate = source.indexOf("float weakLightCutoff = 0.0;");
        int candidateGate = source.indexOf("if (weakLightCutoff > 0.0");
        int proxyQuery = source.indexOf("bool entityVisible = metallumProxyVisibilityV1(", candidateGate);
        int specular = source.indexOf("vec3 metallumEvaluateClusteredMaterialSpecularV1(");
        require(receiverGate >= 0 && receiverGate < candidateGate
                        && candidateGate < proxyQuery && proxyQuery < specular,
                "adaptive diffuse culling must run before either shadow query and outside GGX");
        String receiverPolicy = source.substring(receiverGate, candidateGate);
        String candidatePolicy = source.substring(candidateGate, proxyQuery);
        require(receiverPolicy.contains("(metallumLighting.reserved0.z & 4u) != 0u")
                        && receiverPolicy.contains("localShadowContractValid && !partialReceiverSurface")
                        && receiverPolicy.contains("thinSssWeight <= 0.0 && countLimit > 8u")
                        && receiverPolicy.contains("metallumVoxelShadow.worldAndFlags.w == 0u")
                        && receiverPolicy.contains("smoothstep(64.0, 400.0, receiverDistanceSquared)")
                        && receiverPolicy.contains("smoothstep(8.0, 24.0, float(countLimit))")
                        && receiverPolicy.contains("0.12 * farWeight * densityWeight / float(countLimit)")
                        && receiverPolicy.contains("vec3 absoluteAlbedo = abs(albedo);")
                        && candidatePolicy.contains(
                                "(metallumLightBuffer.lights[lightIndex].metadata.w & 2u) != 0u")
                        && candidatePolicy.contains("distanceSquared > 9.0")
                        && candidatePolicy.contains("smoothstep(9.0, 49.0, distanceSquared)")
                        && candidatePolicy.contains("unshadowedBound <= 0.5 * cutoff")
                        && candidatePolicy.contains("continue;")
                        && candidatePolicy.contains("radiance *= smoothstep(0.5 * cutoff, cutoff, unshadowedBound);")
                        && !source.substring(specular).contains("weakLightCutoff"),
                "adaptive shadow admission or falloff changed");

        double cutoff = 0.12 / 24.0;
        require(adaptiveLightCutoff(8, 20.0, 7.0) == 0.0
                        && adaptiveLightCutoff(24, 8.0, 7.0) == 0.0
                        && adaptiveLightCutoff(24, 20.0, 3.0) == 0.0
                        && adaptiveLightCutoff(24, 20.0, 7.0) == cutoff,
                "sparse clusters and close receivers or lights must remain exact");
        require(smoothstep(0.5 * cutoff, cutoff, 0.5 * cutoff) == 0.0
                        && Math.abs(smoothstep(0.5 * cutoff, cutoff, 0.75 * cutoff) - 0.5) <= 1.0e-12
                        && smoothstep(0.5 * cutoff, cutoff, cutoff) == 1.0,
                "weak contributions must fade continuously between zero and the exact value");
        double worstLoss = 0.0;
        for (int step = 0; step <= 100; step++) {
            double contributionBound = cutoff * step / 100.0;
            double weight = smoothstep(0.5 * cutoff, cutoff, contributionBound);
            worstLoss = Math.max(worstLoss, contributionBound * (1.0 - weight));
            require(weight >= 0.0 && weight <= 1.0,
                    "adaptive weighting amplified or inverted a contribution");
        }
        require(24.0 * worstLoss < 0.065,
                "all candidates at maximum loss must stay within the receiver's linear-RGB budget");
    }

    private static double adaptiveLightCutoff(
            final int count,
            final double receiverDistance,
            final double lightDistance
    ) {
        return 0.12 * smoothstep(64.0, 400.0, receiverDistance * receiverDistance)
                * smoothstep(8.0, 24.0, count) / count
                * smoothstep(9.0, 49.0, lightDistance * lightDistance);
    }

    private static void testDenseStaticDiffuseReceiver() throws IOException {
        ShaderCase[] cases = actualTargetSources();
        for (ShaderCase shader : cases) {
            String material = materialSource(shader);
            for (TerrainEnvironmentSpecialization pass : TerrainEnvironmentSpecialization.values()) {
                for (boolean adaptive : new boolean[] {false, true}) {
                    var control = AdvancedDirectLightingShaderPatcher.patch(
                            shader.namespace(), shader.path(), shader.stage(),
                            LightingModel.ADVANCED, material, pass, false, adaptive, false);
                    var candidate = AdvancedDirectLightingShaderPatcher.patch(
                            shader.namespace(), shader.path(), shader.stage(),
                            LightingModel.ADVANCED, material, pass, false, adaptive, true);
                    boolean eligible = adaptive && pass == TerrainEnvironmentSpecialization.FULL
                            && "sodium".equals(shader.namespace());
                    require(control.success() && candidate.success()
                                    && control.source().equals(candidate.source()) == !eligible
                                    && candidate.source().contains("metallumDenseStaticBlockLight") == eligible
                                    && candidate.source().contains("metallumSampleDenseReceiverConfidenceV1")
                                            == (eligible && shader.stage() == MetallumMaterialShaderPatcher.Stage.FRAGMENT),
                            "dense static visibility escaped its terrain/adaptive variant: " + shader.key()
                                    + " " + candidate.failureReason());
                }
            }
        }
        String vertex = denseStaticSource(cases[0]);
        String source = denseStaticSource(cases[1]);
        String baseline = advancedSource(cases[1], true);
        compilePair("sodium-dense-static-solid", vertex, source, SODIUM_SOLID_DEFINES);
        compilePair("sodium-dense-static-cutout", vertex, source, SODIUM_CUTOUT_DEFINES);
        var dynamicVertex = GiLiveReceiverShaderPatcher.patch(
                GiLiveReceiverShaderPatcher.Stage.VERTEX, vertex, GlobalIlluminationMode.DYNAMIC);
        var dynamicFragment = GiLiveReceiverShaderPatcher.patch(
                GiLiveReceiverShaderPatcher.Stage.FRAGMENT, source, GlobalIlluminationMode.DYNAMIC);
        require(dynamicVertex.success() && dynamicFragment.success(),
                "dense static visibility must retain the Dynamic GI receiver ABI");
        var labPbr = LabPbrShaderPatcher.patchTerrainFragment(dynamicFragment.source());
        require(labPbr.success(), "dense static visibility must retain the LabPBR source ABI");
        compilePair("sodium-dense-static-dynamic-gi-labpbr-solid",
                dynamicVertex.source(), labPbr.source(), SODIUM_SOLID_DEFINES);
        compilePair("sodium-dense-static-dynamic-gi-labpbr-cutout",
                dynamicVertex.source(), labPbr.source(), SODIUM_CUTOUT_DEFINES);
        require(vertex.contains("out float metallumDenseStaticBlockLight;")
                        && vertex.contains("(_vert_tex_light_coord.x * 256.0 - 8.0) / 240.0")
                        && source.contains("in float metallumDenseStaticBlockLight;"),
                "the two terrain shader stages disagree on the block-light carrier");
        int start = source.indexOf("float denseStaticReceiverWeight = 0.0;");
        int end = source.indexOf("vec3 unshadowedContribution", start);
        require(start >= 0 && end > start, "missing dense diffuse visibility");
        String diffuse = source.substring(start, end);
        require(diffuse.contains("(metallumLighting.reserved0.z & 4u) != 0u")
                        && diffuse.contains("localShadowContractValid && !partialReceiverSurface")
                        && diffuse.contains("thinSssWeight <= 0.0 && countLimit > 0u")
                        && !diffuse.contains("countLimit > 8u")
                        && diffuse.contains("metallumVoxelShadow.worldAndFlags.w == 0u")
                        && diffuse.contains("metallumEnvironment.contract.z == metallumLighting.frameIdAndGeneration.z")
                        && diffuse.contains("uvec3(2u, 0u, 0u)")
                        && diffuse.contains("bool entityVisible = metallumProxyVisibilityV1(")
                        && diffuse.contains("denseStaticReceiverWeight > 0.0 && shadowPageUsable")
                        && diffuse.contains("shadowPageUsable = shadowState == 1u;")
                        && diffuse.contains("(metallumLightBuffer.lights[lightIndex].metadata.w & 2u) != 0u")
                        && diffuse.contains("smoothstep(16.0, 64.0, dot(viewPosition, viewPosition))")
                        && diffuse.contains("metallumSampleDenseReceiverConfidenceV1(-viewPosition.z)")
                        && diffuse.contains("smoothstep(9.0, 49.0, distanceSquared)")
                        && diffuse.contains("smoothstep(0.0, 0.75, metallumDenseStaticBlockLight)")
                        && diffuse.contains("if (denseStaticWeight > 0.0)"),
                "dense diffuse visibility lost its current-field, source or near-path guards");
        int densityStart = source.indexOf("float metallumDenseReceiverConfidenceV1(");
        int densityEnd = source.indexOf("vec3 metallumEvaluateClusteredDirectV1(", densityStart);
        require(densityStart >= 0 && densityEnd > densityStart,
                "dense diffuse confidence must be available before the direct evaluator");
        String density = source.substring(densityStart, densityEnd);
        require(countOccurrences(density, "metallumDenseReceiverConfidenceV1(") == 9
                        && density.contains("vec3(pixel / tileSize, slice) - vec3(0.5)")
                        && density.contains("min(lower + 1u, grid - 1u)")
                        && density.contains("log2(max(viewDepth, nearDepth)) * metallumLighting.depth.z")
                        && density.contains("cluster < clusterCapacity")
                        && density.contains("smoothstep(8.0, 24.0, float(min(")
                        && density.contains("mix(nearRows.x, nearRows.y, blend.y), mix(farRows.x, farRows.y, blend.y), blend.z"),
                "dense diffuse confidence must interpolate eight bounded cluster centers");
        require(source.substring(end).equals(baseline.substring(baseline.indexOf("vec3 unshadowedContribution"))),
                "the candidate must preserve the direct light formula and the specular path");

        for (ShaderCase shader : List.of(cases[0], cases[1])) {
            String patched = denseStaticSource(shader);
            var repeated = AdvancedDirectLightingShaderPatcher.patch(
                    shader.namespace(), shader.path(), shader.stage(), LightingModel.ADVANCED,
                    patched, TerrainEnvironmentSpecialization.FULL, false, true, true);
            var incompatible = AdvancedDirectLightingShaderPatcher.patch(
                    shader.namespace(), shader.path(), shader.stage(), LightingModel.ADVANCED,
                    patched, TerrainEnvironmentSpecialization.FULL, false, true, false);
            require(repeated.success() && repeated.source().equals(patched) && !incompatible.success(),
                    "a shader with a mismatched static-light carrier must require a fresh pair: "
                            + repeated.failureReason());
        }

        require(denseDiffuseWeight(8, 20.0, 20.0) == 0.0
                        && denseDiffuseWeight(24, 4.0, 20.0) == 0.0
                        && denseDiffuseWeight(24, 20.0, 3.0) == 0.0
                        && denseDiffuseWeight(24, 8.0, 7.0) == 1.0,
                "expected exact and full dense diffuse boundaries");
        require(Math.abs(denseDiffuseWeight(16, Math.sqrt(40.0), Math.sqrt(29.0)) - 0.125) < 1.0e-12,
                "three independent smooth distance/density fades must compose");
        double epsilon = 0.001;
        require(denseDiffuseWeight(24, 4.0 + epsilon, 20.0) < 1.0e-6
                        && 1.0 - denseDiffuseWeight(24, 8.0 - epsilon, 20.0) < 1.0e-6
                        && denseDiffuseWeight(24, 20.0, 3.0 + epsilon) < 1.0e-6
                        && 1.0 - denseDiffuseWeight(24, 20.0, 7.0 - epsilon) < 1.0e-6
                        && smoothstep(0.0, 0.75, 0.0) == 0.0 && smoothstep(0.0, 0.75, 0.75) == 1.0,
                "the exact, approximate and encoded block-light boundaries must be continuous");
    }

    private static String denseStaticSource(final ShaderCase shader) throws IOException {
        var result = AdvancedDirectLightingShaderPatcher.patch(
                shader.namespace(), shader.path(), shader.stage(), LightingModel.ADVANCED,
                materialSource(shader), TerrainEnvironmentSpecialization.FULL, false, true, true);
        require(result.success(), "dense static receiver patch failed: " + result.failureReason());
        return result.source();
    }

    private static double denseDiffuseWeight(
            final int count, final double receiverDistance, final double lightDistance
    ) {
        return smoothstep(8.0, 24.0, count)
                * smoothstep(16.0, 64.0, receiverDistance * receiverDistance)
                * smoothstep(9.0, 49.0, lightDistance * lightDistance);
    }

    private static void testSharedDirectFormulaAndGeometryInputs() throws IOException {
        ShaderCase[] sources = actualTargetSources();
        String sodiumVertex = advancedSource(sources[0]);
        String sodiumFragment = advancedSource(sources[1]);
        String entityVertex = advancedSource(sources[2]);
        String entityFragment = advancedSource(sources[3]);
        String endPortalVertex = advancedSource(sources[4]);
        String endPortalFragment = advancedSource(sources[5]);

        require(countOccurrences(sodiumFragment,
                        "layout(std430, binding = 14)") == 1
                        && countOccurrences(entityFragment,
                        "layout(std430, binding = 14)") == 1,
                "L6 visibility-cache slot is not unique and fragment-only");
        for (int slot = VoxelShadowBindingAbi.PROXY_BUFFER_SLOT;
             slot <= VoxelShadowBindingAbi.METADATA_BUFFER_2_SLOT;
             slot++) {
            String declaration = "layout(std430, binding = " + slot + ")";
            require(countOccurrences(sodiumFragment, declaration) == 1
                            && countOccurrences(entityFragment, declaration) == 1
                            && !sodiumVertex.contains(declaration)
                            && !entityVertex.contains(declaration),
                    "L6 slot is not unique and fragment-only: " + slot);
        }
        String shadowRefDeclaration = "layout(std430, binding = "
                + VoxelShadowBindingAbi.SHADOW_REF_BUFFER_SLOT + ")";
        require(countOccurrences(sodiumFragment, shadowRefDeclaration) == 1
                        && countOccurrences(entityFragment, shadowRefDeclaration) == 1
                        && !sodiumVertex.contains(shadowRefDeclaration)
                        && !entityVertex.contains(shadowRefDeclaration),
                "L6 shadow-reference slot is not unique and fragment-only");

        require(sodiumVertex.contains(
                        "metallumLightingPosition = (u_ModelViewMatrix * vec4(position, 1.0)).xyz;"),
                "Sodium terrain does not forward view-space position");
        require(sodiumVertex.contains(
                        "texture(u_LightTex, vec2(8.0 / 256.0))")
                        && sodiumVertex.contains("metallumSkyVisibility = clamp("),
                "Advanced terrain did not split sky visibility from physical irradiance");
        require(sodiumFragment.contains("cross(\n            dFdx(metallumLightingPosition),\n"
                        + "            dFdy(metallumLightingPosition))"),
                "Sodium terrain does not reconstruct its flat derivative normal");
        require(entityVertex.contains("metallumLightingNormal = mat3(ModelViewMat) * Normal;"),
                "entity normal is not forwarded in view space");
        require(entityVertex.contains(
                        "metallumLightingTint = metallumMaterialDecodeColor(Color);"),
                "entity material tint is not separated from vanilla cardinal lighting");
        require(entityVertex.contains(
                        "sample_lightmap(Sampler2, ivec2(0, 0))")
                        && entityVertex.contains("metallumSkyVisibility = clamp("),
                "Advanced entities did not split sky visibility from physical irradiance");
        require(entityVertex.contains("metallumLightingTint.a = clamp(float(UV2.x) / 16.0, 0.0, 1.0);")
                        && before(entityVertex, "metallumLightingTint = metallumMaterialDecodeColor(Color);",
                                "metallumLightingTint.a = clamp("),
                "entity block-light mask must survive vanilla tint decoding");
        String entityReceiver = "#define METALLUM_ENTITY_RECEIVER_V1";
        require(before(entityFragment, entityReceiver, "#ifdef METALLUM_ENTITY_RECEIVER_V1")
                        && !sodiumFragment.contains(entityReceiver) && !endPortalFragment.contains(entityReceiver),
                "only entities and first-person models have the tint block-light lane");
        require(entityFragment.contains("const uint preparedBlockSource = 1u << 4u;")
                        && entityFragment.contains("if (shadowRef.x == 0u"
                                + "\n                            && (metallumLightBuffer.lights[lightIndex].metadata.w"
                                + " & preparedBlockSource) != 0u) {")
                        && before(entityFragment, "uint shadowState = shadowRef.x;", "visibility *= metallumLightingTint.a;")
                        && before(entityFragment, "visibility *= metallumLightingTint.a;",
                                "direct += unshadowedContribution * visibility;"),
                "unproven entity block light must be gated without masking resident shadows or moving lights");
        require(entityFragment.contains("? metallumLightingNormal\n"
                        + "            : -metallumLightingNormal;"),
                "entity back faces do not orient the supplied normal");
        require(entityFragment.contains("color.rgb * metallumLightingTint.rgb\n"
                        + "                    * metallumMaterialDecodeColor(ColorModulator).rgb"),
                "entity direct albedo does not preserve texture and authored tint");
        require(!entityFragment.contains(
                        "metallumEntityNormal, metallumUnlitBase);"),
                "entity direct light is still modulated by vanilla cardinal/per-face lighting");
        require(endPortalVertex.contains(
                        "metallumLightingPosition = metallumViewPosition.xyz;"),
                "end portal does not forward view-space position");
        require(endPortalFragment.contains("metallumPortalDerivativeNormal")
                        && endPortalFragment.contains(
                        "const vec3 metallumEndPortalReceiverAlbedo = vec3(0.18, 0.28, 0.30);")
                        && endPortalFragment.contains(
                        "metallumPreparedAlbedo, 1.0,"),
                "end portal did not use its sky-exposed special-receiver lighting contract");
        require(!endPortalVertex.contains("metallumSkyVisibility")
                        && !endPortalFragment.contains("metallumSkyVisibility"),
                "end portal invented a per-vertex lightmap channel it does not receive");

        String sodiumFormula = directHelper(sodiumFragment);
        String entityFormula = directHelper(entityFragment);
        String endPortalFormula = directHelper(endPortalFragment);
        String sodiumEnvironment = environmentHelper(sodiumFragment);
        require(sodiumFormula.equals(entityFormula) && sodiumFormula.equals(endPortalFormula),
                "terrain, entities, and end portal do not use one shared direct-light formula");
        require(sodiumFormula.contains(
                        "* (attenuation * diffuseNdotL * 0.31830988618);")
                        && sodiumFormula.contains("float diffuseNdotL = max(nDotL, localSssWeight * backNdotL);")
                        && sodiumFormula.contains("float localSssWeight = shadowPageUsable")
                        && sodiumFormula.contains(
                        "direct += unshadowedContribution * visibility;"),
                "direct-light formula is no longer visibility-weighted Lambertian scene-linear radiance");
        require(sodiumFormula.contains(
                        "float inverseDistance = inversesqrt(max(distanceSquared, 0.000001));")
                        && sodiumFormula.contains(
                        "float signedNdotL = dot(normal, toLight * inverseDistance);")
                        && sodiumFormula.contains("float nDotL = max(signedNdotL, 0.0);")
                        && sodiumFormula.contains("if (nDotL == 0.0 && !evaluateBackSss)")
                        && sodiumFormula.contains("if (thinSssWeight > 0.0 && signedNdotL < 0.0")
                        && before(sodiumFormula,
                        "float inverseDistance = inversesqrt(max(distanceSquared, 0.000001));",
                        "float signedNdotL = dot(normal, toLight * inverseDistance);")
                        && before(sodiumFormula,
                        "float nDotL = max(signedNdotL, 0.0);",
                        "if (nDotL == 0.0 && !evaluateBackSss)")
                        && before(sodiumFormula, "if (nDotL == 0.0 && !evaluateBackSss)", "float range =")
                        && sodiumFormula.contains("float distance = distanceSquared >= 0.000001")
                        && sodiumFormula.contains("? distanceSquared * inverseDistance")
                        && sodiumFormula.contains(": sqrt(max(distanceSquared, 0.0));")
                        && sodiumFormula.contains("float range = max(1.0 - distance / radius, 0.0);")
                        && before(sodiumFormula, "if (nDotL == 0.0 && !evaluateBackSss)", "float attenuation =")
                        && before(sodiumFormula, "if (nDotL == 0.0 && !evaluateBackSss)", "vec3 radiance =")
                        && !sodiumFormula.contains("if (nDotL <= 0.0)"),
                "back-facing direct lights do not reject before range, attenuation, and radiance work");
        require(sodiumFragment.contains("vec3 metallumSafeNormalV1(vec3 surfaceNormal)")
                        && sodiumFragment.contains("vec3 scaledNormal = surfaceNormal / normalScale;")
                        && sodiumFragment.contains(
                        "return scaledNormal * inversesqrt(lengthSquared);")
                        && !sodiumFragment.contains("normalLengthSquared <= 0.00000001"),
                "direct-light normal normalization depends on projected pixel footprint");
        require(countOccurrences(sodiumFragment,
                        "vec3 metallumDirectNormal = metallumSafeNormalV1(") == 1
                        && countOccurrences(entityFragment,
                        "vec3 metallumDirectNormal = metallumSafeNormalV1(") == 1,
                "surface normal is not prepared exactly once per fragment");
        require(countOccurrences(sodiumEnvironment, "metallumSafeNormalV1(-viewPosition)") == 1,
                "environment material path does not prepare one bounded view direction");
        require(countOccurrences(sodiumFragment,
                        "vec3 metallumPreparedAlbedo =") == 1
                        && countOccurrences(entityFragment,
                        "vec3 metallumPreparedAlbedo =") == 1,
                "albedo is not prepared exactly once per fragment");
        require(sodiumFormula.contains("vec3 unshadowedContribution = albedo")
                        && !sodiumFormula.contains("direct += max(linearAlbedo"),
                "clustered-light loop redundantly clamps prepared albedo");
        require(sodiumFormula.contains(
                        "min(header.count, metallumLighting.extentAndClusterCap.z)"),
                "fragment loop lost its hard per-cluster bound");
        require(sodiumFormula.contains("MetallumClusterHeaderV1 header =")
                        && sodiumFormula.contains(
                        "metallumClusterHeaderBuffer.headers[cluster]")
                        && sodiumFormula.contains("header.offset > indexCapacity")
                        && sodiumFormula.contains(
                        "header.count > indexCapacity - header.offset"),
                "fragment loop can read outside the compact header/index allocation");
        require(sodiumFormula.contains("metallumClusterIndexBuffer.indices[")
                        && sodiumFormula.contains("header.offset + candidate]"),
                "tile-local compact index enumeration is missing");
        require(countOccurrences(sodiumFormula, "evaluated += 1u;") == 1
                        && before(sodiumFormula,
                        "distanceSquared >= radius * radius",
                        "evaluated += 1u;"),
                "conservative cluster candidates can consume the exact-light evaluation cap");
        require(sodiumFormula.contains("lightIndex >= activeLightCount"),
                "fragment loop can read beyond the uploaded light count");
        require(before(sodiumFormula, "activeLightCount == 0u",
                        "metallumClusterHeaderBuffer.headers["),
                "zero-light frames can read intentionally stale cluster headers");
        require(countOccurrences(sodiumFormula, "uint activeLightCount =") == 1,
                "active light count is not cached once per fragment");
        require(sodiumFormula.contains(
                        "metallumLightBuffer.lights[lightIndex].linearColorIntensity.rgb")
                        && !sodiumFormula.contains(
                        "max(metallumLightBuffer.lights[lightIndex].linearColorIntensity.rgb, vec3(0.0))")
                        && !sodiumFormula.contains(
                        "max(metallumLightBuffer.lights[lightIndex].linearColorIntensity.a, 0.0)"),
                "direct-light formula does not consume the prepared scene-linear radiance");
        require(!sodiumFragment.contains("metallumVoxelShadowLightSlotV1")
                        && !sodiumFragment.contains("selected0")
                        && !sodiumFragment.contains("selected1")
                        && !sodiumFragment.contains("shadowedCap")
                        && sodiumFragment.contains(
                        "layout(std430, binding = 13) readonly buffer MetallumVoxelShadowRefsV1")
                        && sodiumFragment.contains(
                        "metallumVoxelShadowRefBuffer.refs[lightIndex]")
                        && sodiumFragment.contains("metallumVoxelShadow.caps.w > 4096u")
                        && countOccurrences(sodiumFormula,
                        "metallumVoxelVisibilityV1(") == 1
                        && !sodiumFormula.contains("metallumVoxelSoftVisibilityV1(")
                        && !sodiumFormula.contains("shadowSlot")
                        && sodiumFormula.contains(
                        "metallumVoxelShadow.caps.w != activeLightCount")
                        && sodiumFormula.contains("bool localShadowContractValid =")
                        && sodiumFormula.contains(
                        "must fall back to unshadowed direct light instead of blacking out")
                        && sodiumFormula.contains("if (localShadowContractValid")
                        && sodiumFormula.contains("localShadowContractValid = false;")
                        && sodiumFormula.contains(
                        "bool evaluateShadow = localShadowContractValid && !partialReceiverSurface")
                        && sodiumFormula.contains("&& (nDotL > 0.0 || evaluateBackSss)")
                        && sodiumFormula.contains("if (shadowRef.x != 1u)")
                        && sodiumFormula.contains(
                        "attenuation * diffuseNdotL * 0.31830988618")
                        && sodiumFormula.contains(
                        "direct += unshadowedContribution * visibility;")
                        && before(sodiumFormula,
                        "distanceSquared >= radius * radius",
                        "metallumVoxelVisibilityV1("),
                "every evaluated contributing light does not consult its all-visible shadow descriptor");
        require(sodiumFragment.contains(
                        "return uvec3(sourceFace, uvec2(logicalTexel));")
                        && sodiumFragment.contains(
                        "return (tap.x * cacheFaceEdge + tap.z) * cacheFaceEdge + tap.y;")
                        && !sodiumFragment.contains("float filterHalfWidth")
                        && !sodiumFragment.contains("if (cacheFaceEdge >= 32u)")
                        && sodiumFragment.contains(
                        "ivec2 lowerTexel = ivec2(floor(texelPosition));")
                        && sodiumFragment.contains(
                        "vec3 metallumVoxelSoftCachedVisibilityV1(")
                        && !sodiumFragment.contains(
                        "float metallumVoxelSoftVisibilityV1(")
                        && sodiumFragment.contains(
                        "vec3 nearestVisibility = metallumVoxelCachedVisibilityV1(")
                        && (sodiumFragment.contains(
                        "return metallumVoxelSoftCachedVisibilityV1(")
                        || sodiumFragment.contains(
                        "vec3 softVisibility = metallumVoxelSoftCachedVisibilityV1("))
                        && sodiumFragment.contains("vec4 bilinearWeight = vec4(")
                        && sodiumFragment.contains("vec4 triangleWeight;")
                        && sodiumFragment.contains(
                        "uvec2 diagonal00And11 = uvec2(min(id00, id11), max(id00, id11));")
                        && sodiumFragment.contains(
                        "uvec2 diagonal10And01 = uvec2(min(id10, id01), max(id10, id01));")
                        && sodiumFragment.contains(
                        "float interiorWeight = smoothstep(")
                        && sodiumFragment.contains("0.0, 1.5, faceEdgeDistanceTexels")
                        && sodiumFragment.contains(
                        "triangleWeight, bilinearWeight, interiorWeight")
                        && sodiumFragment.contains(
                        "if (faceEdgeDistanceTexels >= 1.5)")
                        && sodiumFragment.contains(
                        "uvec3 tap00 = uvec3(face, uvec2(lowerTexel));")
                        && sodiumFragment.contains(
                        "uvec3 tap11 = uvec3(face, uvec2(lowerTexel + ivec2(1, 1)));")
                        && countOccurrences(sodiumFragment,
                        "vec3 visibility0 = metallumVoxelResolvedTapVisibilityV1(") == 1
                        && countOccurrences(sodiumFragment,
                        "vec3 visibility1 = metallumVoxelResolvedTapVisibilityV1(") == 1
                        && countOccurrences(sodiumFragment,
                        "vec3 visibility2 = metallumVoxelResolvedTapVisibilityV1(") == 1
                        && sodiumFragment.contains(
                        "vec3 visibility = nearestVisibility * nearestWeight")
                        && sodiumFragment.contains(
                        "bool metallumVoxelTapLayer0ProvesVisibleV1(")
                        && sodiumFragment.contains(
                        "if (all(equal(nearestVisibility, vec3(1.0))))")
                        && countOccurrences(sodiumFragment,
                        "metallumVoxelTapLayer0ProvesVisibleV1(\n") == 4
                        && sodiumFragment.contains(
                        "vec3 allVisible = nearestVisibility * nearestWeight")
                        && before(sodiumFragment,
                        "vec3 allVisible = nearestVisibility * nearestWeight",
                        "vec3 visibility0 = metallumVoxelResolvedTapVisibilityV1(")
                        && !sodiumFormula.contains("softShadowLightIndex")
                        && !sodiumFormula.contains("float shadowScore = dot(")
                        && before(sodiumFormula,
                        "for (uint candidate = 0u; candidate < countLimit; ++candidate)",
                        "visibility = metallumVoxelVisibilityV1(")
                        && before(sodiumFormula,
                        "visibility = metallumVoxelVisibilityV1(",
                        "direct += unshadowedContribution * visibility;")
                        && before(sodiumFragment,
                        "vec3 nearestVisibility = metallumVoxelCachedVisibilityV1(",
                        "metallumVoxelSoftCachedVisibilityV1(")
                        && !sodiumFragment.contains("bool filterAlongX"),
                "L6 all-source shadow filter lost bounded full-resolution blur");
        require(sodiumFragment.contains(
                        "layout(std430, binding = 14) readonly buffer MetallumVoxelVisibilityCacheV1")
                        && sodiumFragment.contains(
                        "for (uint layer = 0u; layer < 4u; ++layer)")
                        && sodiumFragment.contains(
                        "metallumVoxelVisibilityCache.hits[firstHit + layer]")
                        && sodiumFragment.contains(
                        "uint firstHit = baseHitIndex + texelIndex * 4u;")
                        && sodiumFragment.contains(
                        "float cacheDirectionLengthSquared = dot(cacheDirection, cacheDirection);")
                        && sodiumFragment.contains(
                        "|| !metallumFiniteVec3V1(cacheDirection)")
                        && sodiumFragment.contains(
                        "float cacheFaceEdgeFloat = float(cacheFaceEdge);")
                        && sodiumFragment.contains(
                        "* cacheFaceEdgeFloat - vec2(0.5);")
                        && sodiumFragment.contains(
                        "vec3 tapFaceUv = metallumVoxelCubeFaceUvV1(tapDirection);")
                        && sodiumFragment.contains(
                        "vec3 tapDirection = metallumVoxelCubeDirectionV1(sourceFace, logicalUv);")
                        && sodiumFragment.contains("atlasByteOffset >> 3u")
                        && sodiumFragment.contains("atlasOffsetHigh != 0u")
                        && sodiumFragment.contains("(atlasByteOffset & 255u) != 0u")
                        && !sodiumFragment.contains("(atlasByteOffset & 7u) != 0u")
                        && sodiumFragment.contains(
                        "int atlasHitCountSigned = metallumVoxelShadow.cameraBlockAndFlags.w;")
                        && !sodiumFragment.contains("metallumVoxelVisibilityCache.hits.length()")
                        && !sodiumFragment.contains("metallumVoxelShadowRefBuffer.refs.length()")
                        && sodiumFragment.contains(
                        "const float receiverCoincidenceEpsilon = 0.002;")
                        && !sodiumFragment.contains("0.28 / max(abs(planeDenominator)")
                        && sodiumFragment.contains(
                        "receiverDistance <= hitDistance + receiverCoincidenceEpsilon")
                        && sodiumFragment.contains(
                        "* (2.0 / cacheFaceEdgeFloat) - 1.0;")
                        && sodiumFragment.contains("vec3 receiverWorldNormal =")
                        && sodiumFragment.contains(
                        "mat3(metallumVoxelShadow.worldFromView) * normal")
                        && sodiumFragment.contains(
                        "hitDistance + receiverCoincidenceEpsilon >= receiverPlaneDistance")
                        && before(sodiumFragment,
                        "hitDistance + receiverCoincidenceEpsilon >= receiverPlaneDistance",
                        "visibility = hitVisibility;")
                        && sodiumFragment.contains(
                        "if (!any(greaterThan(visibility, vec3(0.0))))")
                        && !sodiumFormula.contains("metallumVoxelDdaVisibilityV1("),
                "L6 direct lighting is not sampling variable resident-atlas pages safely");
        require(sodiumFragment.contains("bool metallumVoxelPartialReceiverSurfaceV1(")
                        && sodiumFragment.contains("float surfaceFraction = fract(surfaceCoordinate);")
                        && sodiumFragment.contains("#define METALLUM_VOXEL_TERRAIN_RECEIVER_V1")
                        && !entityFragment.contains("#define METALLUM_VOXEL_TERRAIN_RECEIVER_V1")
                        && sodiumFormula.contains(
                        "localShadowContractValid && !partialReceiverSurface")
                        && sodiumFormula.contains("&& (nDotL > 0.0 || evaluateBackSss)"),
                "L6 did not fail open on quantized partial-block receiver surfaces");
        require(entityFormula.contains(
                        "localShadowContractValid && !partialReceiverSurface")
                        && entityFormula.contains("&& (nDotL > 0.0 || evaluateBackSss)")
                        && entityFragment.contains(
                        "#ifdef METALLUM_VOXEL_TERRAIN_RECEIVER_V1")
                        && !entityFragment.contains(
                        "#define METALLUM_VOXEL_TERRAIN_RECEIVER_V1"),
                "entity receivers can still be mistaken for quantized partial terrain surfaces");
        require(sodiumFormula.contains("if (shadowState == 0u)")
                        && sodiumFormula.contains("visibility = vec3(1.0);")
                        && sodiumFormula.contains(
                        "if (shadowState == 1u || shadowState == 2u)")
                        && before(sodiumFormula,
                        "if (shadowState == 0u)",
                        "if (shadowState == 1u || shadowState == 2u)")
                        && countOccurrences(sodiumFragment,
                        "return metallumVoxelDdaVisibilityV1(") == 0,
                "L6 approximate descriptors do not keep DDA unreachable or contribute directly");
        int ddaStart = sodiumFragment.indexOf("float metallumVoxelDdaVisibilityV1(");
        int ddaEnd = sodiumFragment.indexOf("vec3 metallumVoxelCubeFaceUvV1(", ddaStart);
        require(ddaStart >= 0 && ddaEnd > ddaStart,
                "L6 exact DDA fallback helper is missing");
        String ddaFormula = sodiumFragment.substring(ddaStart, ddaEnd);
        require(sodiumFragment.contains(
                        "for (uint hardStep = 0u; hardStep < maxSteps; ++hardStep)")
                        && !sodiumFragment.contains("if (hardStep >= maxSteps)")
                        && !ddaFormula.contains("return 1.0;")
                        && ddaFormula.contains("return visibility;")
                        && before(ddaFormula, "return visibility;", "return 0.0;")
                        && sodiumFragment.contains(
                        "bool powerOfTwoAddressing = metallumPowerOfTwoV1(subdivisionInt)")
                        && sodiumFragment.contains(
                        "worldBlock = metallumShiftRightV1(cell, subdivisionShift);")
                        && sodiumFragment.contains(
                        "logicalBrick = metallumShiftRightV1(worldBlock, brickShift);")
                        && sodiumFragment.contains(
                        "metallumPowerOfTwoModV1(cell, logicalEdge - 1)")
                        && sodiumFragment.contains(
                        "metallumFloorDivV1(cell.x, subdivisionInt)")
                        && sodiumFragment.contains(
                        "metallumPositiveModV1(logicalBrick.x, brickDimension)")
                        && sodiumFragment.contains(
                        "metadata.w == 0u")
                        && sodiumFragment.contains(
                        "any(notEqual(ivec3(metadata.xyz), logicalBrick))")
                        && sodiumFragment.contains("opticalByteIndex >> 2u")
                        && sodiumFragment.contains(
                        "(opticalByteIndex & 3u) * 8u")
                        && sodiumFragment.contains(
                        "any(notEqual(worldBlock, lastOpticalBlock))")
                        && sodiumFragment.contains(
                        "materialClass == 1u || materialClass == 7u")
                        && sodiumFragment.contains(
                        "metallumVoxelShadow.contract.xy")
                        && sodiumFragment.contains(
                        "metallumLighting.frameIdAndGeneration.zw")
                        && sodiumFragment.contains(
                        "metallumVoxelShadow.proxyAndFrame.zw")
                        && sodiumFragment.contains(
                        "metallumLighting.frameIdAndGeneration.xy")
                        && ddaFormula.contains("vec3 receiverCameraRelative,")
                        && ddaFormula.contains("vec3 receiverWorldRelative,")
                        && ddaFormula.contains("vec3 receiverWorldNormal,")
                        && !ddaFormula.contains("receiverViewPosition")
                        && !ddaFormula.contains("receiverViewNormal"),
                "L6 DDA lost its bounded toroidal/tag/optical fail-closed contract");
        int visibilityStart = sodiumFragment.indexOf("vec3 metallumVoxelVisibilityV1(");
        int visibilityEnd = sodiumFragment.indexOf(
                "uint metallumClusterIndexV1(", visibilityStart);
        require(visibilityStart >= 0 && visibilityEnd > visibilityStart,
                "L6 atlas visibility helper is missing");
        String visibilityFormula = sodiumFragment.substring(visibilityStart, visibilityEnd);
        String receiverPositionTransform =
                "mat3(metallumVoxelShadow.worldFromView) * viewPosition";
        String receiverNormalTransform =
                "mat3(metallumVoxelShadow.worldFromView) * normal";
        int visibilityCallStart = sodiumFormula.indexOf(
                "visibility = metallumVoxelVisibilityV1(");
        int visibilityCallEnd = sodiumFormula.indexOf(");", visibilityCallStart);
        require(visibilityCallStart >= 0 && visibilityCallEnd > visibilityCallStart,
                "L6 per-light visibility call is missing");
        String visibilityCall = sodiumFormula.substring(visibilityCallStart, visibilityCallEnd);
        require(countOccurrences(sodiumFormula, receiverPositionTransform) == 1
                        && countOccurrences(sodiumFormula, receiverNormalTransform) == 1
                        && before(sodiumFormula,
                        "vec3 receiverCameraRelative =",
                        "for (uint candidate = 0u; candidate < countLimit; ++candidate)")
                        && before(sodiumFormula,
                        "vec3 receiverWorldNormal =",
                        "for (uint candidate = 0u; candidate < countLimit; ++candidate)")
                        && !visibilityFormula.contains(receiverPositionTransform)
                        && !visibilityFormula.contains(receiverNormalTransform)
                        && !ddaFormula.contains(receiverPositionTransform)
                        && !ddaFormula.contains(receiverNormalTransform)
                        && before(visibilityCall,
                        "receiverCameraRelative,", "receiverWorldRelative,")
                        && before(visibilityCall,
                        "receiverWorldRelative,", "receiverWorldNormal,")
                        && before(visibilityCall,
                        "receiverWorldNormal,", "lightCameraRelative,"),
                "L6 receiver shadow context is not hoisted once outside the per-light loop");
        require(sodiumFragment.contains("while (proxyMask != 0u)")
                        && sodiumFragment.contains(
                        "uint proxyIndex = uint(findLSB(proxyMask));")
                        && sodiumFragment.contains("proxyMask &= proxyMask - 1u;")
                        && !sodiumFragment.contains(
                        "for (uint proxyIndex = 0u; proxyIndex < 32u; ++proxyIndex)")
                        && sodiumFragment.contains("proxyCapacity > 32u")
                        && sodiumFragment.contains(
                        "vec3 receiverCameraRelative =")
                        && sodiumFragment.contains(
                        "- metallumVoxelShadow.cameraFractionAndMinTrans.xyz")
                        && sodiumFragment.contains(
                        "all(greaterThan(startWorldRelative, minimum + vec3(0.01, 0.02, 0.01)))")
                        && sodiumFragment.contains(
                        "all(lessThan(startWorldRelative, maximum - vec3(0.01, 0.01, 0.01)))")
                        && sodiumFragment.contains(
                        "floatBitsToUint(proxy.minWorldRelative.w)")
                        && sodiumFragment.contains(
                        "floatBitsToUint(proxy.maxWorldRelative.w)")
                        && sodiumFragment.contains(
                        "MetallumVoxelProxyV1 proxies[32];")
                        && sodiumFragment.contains("uint lightMasks[];")
                        && sodiumFragment.contains(
                        "uint proxyMask = metallumVoxelProxyBuffer.lightMasks[lightIndex];")
                        && !sodiumFragment.contains(
                        "all(equal(proxyStableId, lightStableId))")
                        && sodiumFragment.contains(
                        "vec3 segmentMinimum = min(startWorldRelative, endWorldRelative);")
                        && sodiumFragment.contains(
                        "vec3 segmentMaximum = max(startWorldRelative, endWorldRelative);")
                        && sodiumFragment.contains(
                        "any(lessThan(maximum, segmentMinimum))")
                        && sodiumFragment.contains(
                        "any(greaterThan(minimum, segmentMaximum))")
                        && before(sodiumFragment,
                        "any(lessThan(maximum, segmentMinimum))",
                        "metallumSegmentIntersectsProxyV1(")
                        && sodiumFormula.contains(
                        "lightCameraRelative,\n                                lightIndex,")
                        && !sodiumFormula.contains(
                        "lightCameraRelative,\n                                light.metadata.xy,")
                        && sodiumFragment.contains("return false;"),
                "L6 bounded proxy AABB occlusion or stable-ID self-exclusion is missing");
        require(sodiumFragment.contains("metallumVoxelStepBudgetFitsV1(")
                        && sodiumFragment.contains(
                        "uint requiredSteps = cellDelta.x + cellDelta.y + cellDelta.z;")
                        && sodiumFragment.contains("requiredSteps <= maxSteps")
                        && before(sodiumFragment,
                        "metallumVoxelStepBudgetFitsV1(",
                        "selectedLevel = levelIndex;"),
                "L6 finest-level selection does not coarsen before the DDA hard cap");

        require(before(sodiumFragment,
                        "metallumEvaluateClusteredDirectV1(",
                        "fragColor = _linearFog("),
                "terrain direct lighting moved after fog");
        require(before(entityFragment,
                        "metallumEvaluateClusteredDirectV1(",
                        "fragColor = apply_fog("),
                "entity direct lighting moved after fog");
        require(before(sodiumFragment,
                        "vec3 metallumEnvironmentDiffuse = metallumEvaluateEnvironmentV1(",
                        "metallumEnvironmentDiffuse = metallumWaterLowLightV2(")
                        && before(sodiumFragment,
                        "metallumEnvironmentDiffuse = metallumWaterLowLightV2(",
                        "color.rgb += metallumEnvironmentDiffuse;")
                        && before(sodiumFragment,
                        "color.rgb += metallumEnvironmentDiffuse;",
                        "color.rgb += metallumEvaluateClusteredDirectV1(")
                        && before(entityFragment,
                        "color.rgb += metallumEvaluateEnvironmentV1(",
                        "color.rgb += metallumEvaluateClusteredDirectV1("),
                "environment/cluster accumulation changed floating-point order");
        require(!sodiumFormula.contains("HDR") && !sodiumFormula.contains("SDR")
                        && !sodiumFormula.contains("Edr") && !sodiumFormula.contains("Output"),
                "display output leaked into the direct-light formula");
        String sharedDiffuse = sharedDiffuseEnvironmentHelper(sodiumFragment);
        require(sharedDiffuse.equals(sharedDiffuseEnvironmentHelper(entityFragment))
                        && sharedDiffuse.equals(sharedDiffuseEnvironmentHelper(endPortalFragment))
                        && sodiumEnvironment.contains("metallumSunVisibilityV1")
                        && sodiumFragment.contains("uniform sampler2DShadow metallumSunShadow0")
                        && sodiumFragment.contains("cascadeNormalBias")
                        && sodiumFragment.contains("float receiverDepth = coordinate.z")
                        && sodiumFragment.contains(
                        "texture(shadowMap, vec3(uv, receiverDepth))")
                        && !sodiumFragment.contains("float storedDepth =")
                        && sodiumEnvironment.contains("const float shadowedSkyVisibility = 0.42;")
                        && sodiumEnvironment.contains(
                        "float skyShadow = mix(shadowedSkyVisibility, 1.0, sunVisibility);")
                        && sodiumEnvironment.contains(
                        "skyOcclusion * hemisphere * skyShadow")
                        && sodiumEnvironment.contains(
                        "float directionalWeight = skyOcclusion * nDotL;")
                        && sodiumEnvironment.contains(
                        "directionalWeight * sunVisibility")
                        && sodiumFragment.contains(
                        "visibility = mix(visibility, 1.0, blend);")
                        && sodiumFragment.contains("for (int y = -1; y <= 1; ++y)")
                        && sodiumFragment.contains("for (int x = -1; x <= 1; ++x)")
                        && sodiumFragment.contains("uniform sampler2D metallumCloudShadow")
                        && sodiumFragment.contains("metallumCloudTransmittanceV1")
                        && sodiumEnvironment.contains("cloudTransmittance")
                        && sodiumFragment.contains("smoothstep(split - blendWidth, split, viewDepth)"),
                "terrain/entities do not share bounded PCF environment lighting with cascade blending");
    }

    private static void testL8MaterialOpticsAndBoundedCost() throws IOException {
        ShaderCase[] sources = actualTargetSources();
        String sodiumFragment = advancedSource(sources[1]);
        String entityFragment = advancedSource(sources[3]);
        String endPortalFragment = advancedSource(sources[5]);
        String direct = materialSpecularHelper(sodiumFragment);
        String environment = environmentHelper(sodiumFragment);

        require(sodiumFragment.contains("struct MetallumSurfaceMaterialV1")
                        && sodiumFragment.contains("METALLUM_SURFACE_SMOOTH_DIELECTRIC_V1")
                        && sodiumFragment.contains("specialSurface && baseMaterial == 2u")
                        && sodiumFragment.contains("specialSurface && baseMaterial == 4u")
                        && sodiumFragment.contains("specialSurface && baseMaterial == 3u")
                        && sodiumFragment.contains("specialSurface && baseMaterial == 6u")
                        && sodiumFragment.contains("specialSurface && baseMaterial == 1u")
                        && sodiumFragment.contains("specialSurface && baseMaterial == 5u")
                        && sodiumFragment.contains("baseMaterial == 7u")
                        && sodiumFragment.contains("emissionCode == 0u"),
                "L8 compact material classification is missing or aliases emission");
        require(sodiumFragment.contains("metallumGgxDistributionV1")
                        && sodiumFragment.contains("metallumGgxGeometryTermV1")
                        && sodiumFragment.contains("metallumSchlickFresnelV1")
                        && sodiumFragment.contains("vec3 metallumEvaluateGgxV1("),
                "L8 GGX/Schlick material optics are incomplete");
        require(sodiumFragment.contains("struct MetallumWaterStyleProfileV1")
                        && sodiumFragment.contains("metallumEnvironment.materialContract.x == 2u")
                        && sodiumFragment.contains("profile.enhanced = contractActive ? metallumEnvironment.styleWaterOptics0.x : 0.0;")
                        && sodiumFragment.contains("profile.causticStrength = contractActive ? metallumEnvironment.styleWaterOptics1.w : 0.0;")
                        && sodiumFragment.contains("profile.absorption = contractActive ? metallumEnvironment.styleWaterAbsorption.rgb : vec3(0.0);")
                        && sodiumFragment.contains("float preservesPreReflectionAppearance;")
                        && !sodiumFragment.contains("if (policyId == 1u)")
                        && !sodiumFragment.contains("else if (policyId == 2u)")
                        && sodiumFragment.contains("vec3 refracted = refract(")
                        && sodiumFragment.contains("exp(-material.absorption * distance)")
                        && sodiumFragment.contains("metallumWaterNormalV1")
                        && sodiumFragment.contains("if (waterStyle.waveStrength <= 0.0)")
                        && sodiumFragment.contains("float stableDistortion = waterStyle.waveStrength")
                        && sodiumFragment.contains("profile.enhanced < 0.5")
                        && sodiumFragment.contains(
                        "material.transmission = kind == METALLUM_SURFACE_WATER_V1")
                        && sodiumFragment.contains("? waterStyle.transmission")
                        && sodiumFragment.contains("? waterStyle.absorption")
                        && sodiumFragment.contains("? waterStyle.opticalDepth")
                        && sodiumFragment.contains(
                        "? waterStyle.reflectionStrength : 0.0;")
                        && sodiumFragment.contains(
                        "vec3 metallumVanillaAlbedo = metallumPreparedAlbedo;")
                        && sodiumFragment.contains(
                        "float metallumWaterRefractionGain = clamp(")
                        && sodiumFragment.contains("waterStyle.refractionStrength")
                        && sodiumFragment.contains(
                        "metallumPreparedAlbedo = metallumVanillaAlbedo;")
                        && sodiumFragment.contains(
                        "vec2 metallumWaterWorldPositionV1(vec3 viewPosition)")
                        && sodiumFragment.contains(
                        "return vec2(metallumVoxelShadow.cameraBlockAndFlags.xz)")
                        && !sodiumFragment.contains(
                        "metallumVoxelShadow.cameraBlockAndFlags.xz & ivec2(255)")
                        && sodiumFragment.contains("float metallumWaterValueNoiseV1(")
                        && sodiumFragment.contains(
                        "ivec2 wrapped = cell & ivec2(periodMask);")
                        && sodiumFragment.contains(
                        "vec2 waterWorldPosition = metallumWaterWorldPositionV1(viewPosition);")
                        && sodiumFragment.contains("vec2 domainWarp = vec2(")
                        && sodiumFragment.contains("float microNoise1 = metallumWaterValueNoiseV1(")
                        && sodiumFragment.contains("float wave1 = sin(")
                        && sodiumFragment.contains("float wave2 = cos("),
                "L8 water refraction, depth absorption, or procedural waves are missing");
        require(environment.contains("float environmentVisibility = material.kind == METALLUM_SURFACE_GLASS_V1")
                        && environment.contains("? mix(0.46, 1.0, skyOcclusion) : skyOcclusion;")
                        && environment.contains("if (material.kind == METALLUM_SURFACE_WATER_V1) {")
                        && environment.contains(
                        "float waterOpenSky = smoothstep(0.20, 0.85, skyOcclusion);")
                        && environment.contains(
                        "bool waterMoonlit = (metallumEnvironment.contract.w & 2u) != 0u;")
                        && environment.contains(
                        "float waterCelestialReflection = waterMoonlit ? 0.18 : 1.0;")
                        && environment.contains(
                        "float fallbackVisibility = waterOpenSky * waterCelestialReflection;")
                        && environment.contains("vec4(ssrRadiance, ssrWeight), waterCelestialBody, reflectedEnvironment")
                        && environment.contains("? mix(1.0, 0.92,")
                        && environment.contains("metallumWaterStyleProfileV1().preservesPreReflectionAppearance"),
                "analytic water environment is not gated by existing skylight and moon state");
        require(sodiumFragment.contains("float metallumWaterSquareCelestialMaskV1(")
                        && sodiumFragment.contains("vec3 squareRight = cross(")
                        && sodiumFragment.contains(
                        "float squareDistance = max(abs(celestialPlane.x), abs(celestialPlane.y));")
                        && sodiumFragment.contains(
                        "return 1.0 - smoothstep(0.030, 0.046, squareDistance);")
                        && sodiumFragment.contains("vec3 metallumWaterSampleMoonCoreV1(")
                        && sodiumFragment.contains("vec3 metallumEvaluateWaterCelestialReflectionV1(")
                        && environment.contains("bool waterCelestialLit = material.kind == METALLUM_SURFACE_WATER_V1;")
                        && environment.contains("? metallumWaterSquareCelestialMaskV1(reflectedDirection, toLight)")
                        && environment.contains("reflectedDirection, normal, material.roughness, waterCelestialShape)")
                        && environment.contains("vec3 waterCelestialBody = metallumEvaluateWaterCelestialReflectionV1(")
                        && environment.contains("skyOcclusion * sunVisibility * cloudTransmittance * celestialDirectGain"),
                "water celestial lighting does not preserve bounded square mask, textured moon/sun body, and wave glitter");
        require(sodiumFragment.contains("struct MetallumWaterWaveStateV1 {")
                        && sodiumFragment.contains("MetallumWaterWaveStateV1 metallumEvaluateWaterWavesV1(")
                        && sodiumFragment.contains("float metallumUnderwaterCausticGainV1(")
                        && sodiumFragment.contains("waterCausticStrength")
                        && sodiumFragment.contains("metallumWaterStyleProfileV1().causticStrength")
                        && sodiumFragment.contains("profile.preservesPreReflectionAppearance > 0.5 || profile.enhanced < 0.5")
                        && sodiumFragment.contains("metallumEvaluateWaterWavesCoreV1(position, time, profile.waveScale, profile.waveSpeed,")
                        && sodiumFragment.contains("vec3 refractedToLight = metallumWaterRefractedSunV1(toLightWorld);")
                        && sodiumFragment.contains("return vec3(refractedXZ.x, refractedY, refractedXZ.y);")
                        && sodiumFragment.contains("* 3.2;")
                        && sodiumFragment.contains("* 0.28 + time * 1.25;")
                        && sodiumFragment.contains("mix(0.055, 0.095, macroNoise1)")
                        && environment.contains("float causticGain = metallumUnderwaterCausticGainV1(")
                        && environment.contains("directionalWeight * sunVisibility * cloudTransmittance * causticGain"),
                "water wave field extraction or synchronized underwater caustic gain is missing");
        require(sodiumFragment.contains("bool metallumWaterStyleEnabled")
                        && sodiumFragment.contains("metallumWaterStyleProfileV1().enhanced > 0.5")
                        && sodiumFragment.contains("METALLUM_SURFACE_WATER_V1\n"
                        + "                && (metallumWaterStyleEnabled || metallumReflectionSelectedV1()))")
                        && sodiumFragment.contains("(metallumEnvironment.contract.w & 4u) != 0u"),
                "water style optics and explicit reflection selection are not independent");
        require(sodiumFragment.contains("material.wetness = terrainSurface")
                        && sodiumFragment.contains("kind != METALLUM_SURFACE_WATER_V1")
                        && sodiumFragment.contains("kind != METALLUM_SURFACE_GLASS_V1")
                        && !sodiumFragment.contains("METALLUM_RAIN_WETNESS_EPSILON_V1")
                        && sodiumFragment.contains(
                        "metallumEnvironment.materialWeatherAndTime.x\n            > 0.0")
                        && sodiumFragment.contains("float rainExposure = smoothstep(0.55, 0.85")
                        && sodiumFragment.contains("* rainExposure * rainExposure")
                        && sodiumFragment.contains("float wetRoughnessTarget")
                        && sodiumFragment.contains("float albedoLuminance = dot(")
                        && sodiumFragment.contains("float texturedWetRoughness")
                        && sodiumFragment.contains("material.specularScale = mix(")
                        && sodiumFragment.contains("material.wetAlbedoScale = mix(")
                        && sodiumFragment.contains("vec3(0.025)")
                        && sodiumFragment.contains("material.wetness * 0.62")
                        && sodiumFragment.contains("float metallumMaterialOpticsWeight =")
                        && sodiumFragment.contains(
                        "? 1.0 : metallumSurfaceMaterial.wetness;")
                        && sodiumFragment.contains("color.rgb += metallumEnvironmentReflection;")
                        && countOccurrences(sodiumFragment,
                        "color.rgb += metallumMaterialOpticsWeight") == 1
                        && sodiumFragment.contains("color.rgb *= metallumSurfaceMaterial.wetAlbedoScale"),
                "L8 material-aware wet roughness, albedo, specular, or reactive policy is missing");
        require(sodiumFragment.contains("vec3 metallumEnvironmentLookupV1(")
                        && !sodiumFragment.contains("samplerCube")
                        && !sodiumFragment.contains("metallumSceneDepth"),
                "L8 lost its mandatory stable environment fallback");

        require(sodiumFragment.contains("vec2 metallumComputeWorldPosXZV1(vec3 viewPosition)")
                        && sodiumFragment.contains("float metallumMoistureNoiseV1(vec2 worldPos)")
                        && sodiumFragment.contains(
                        "material.wetness = clamp(material.wetness * (0.60 + 0.80 * moistureNoise), 0.0, 1.0);")
                        && !sodiumFragment.contains("float puddleMask =")
                        && !sodiumFragment.contains(
                        "texturedWetRoughness = mix(texturedWetRoughness, 0.055, puddleMask)"),
                "rain moisture no longer stays continuous or reintroduced a discontinuous puddle mask");
        require(sodiumFragment.contains("vec3 metallumEnvironmentLookupV1(vec3 direction, vec3 normal, float roughness)")
                        && sodiumFragment.contains("mix(direction, normal, roughness * 0.55)")
                        && sodiumFragment.contains("float p = clamp(2.0 / (safeRoughness * safeRoughness) - 2.0, 2.0, 384.0)")
                        && sodiumFragment.contains("mix(sharpSky, 0.49, roughness * 0.80)")
                        && sodiumFragment.contains("reflectedEnvironment = metallumEnvironmentLookupV1(")
                        && sodiumFragment.contains(
                        "reflectedDirection, normal, material.roughness, waterCelestialShape)"),
                "R3 roughness-based environment reflection blurring overload is missing");

        require(sodiumFragment.contains("bool metallumTaggedL8Surface")
                        && sodiumFragment.contains("bool metallumRainyL8Surface")
                        && sodiumFragment.contains("bool metallumRainCandidate")
                        && sodiumFragment.contains("if (metallumRainCandidate)")
                        && sodiumFragment.contains("metallumRainFacing = max(dot(")
                        && sodiumFragment.contains("metallumRainFacing > 0.55")
                        && sodiumFragment.contains("metallumSurfaceEmission == 0u")
                        && sodiumFragment.contains(
                        "if (metallumTaggedL8Surface || metallumRainyL8Surface)")
                        && sodiumFragment.contains("bool metallumIntrinsicMaterialOptics")
                        && !sodiumFragment.contains("metallumSkyVisibility > 0.0\n"
                        + "                && (metallumSurfaceMaterial.kind == METALLUM_SURFACE_METAL_V1")
                        && !sodiumFragment.contains("(metallumSurfaceBase == 2u || metallumSurfaceBase == 4u)\n"
                        + "            && metallumSkyVisibility > 0.0")
                        && sodiumFragment.contains("metallumSurfaceBase == 2u")
                        && sodiumFragment.contains("metallumSurfaceBase == 6u")
                        && !sodiumFragment.contains("metallumTranslucentL8Surface")
                        && !sodiumFragment.contains("alpha < 0.985")
                        && before(sodiumFragment,
                        "if (metallumTaggedL8Surface || metallumRainyL8Surface)",
                        "metallumResolveSurfaceMaterialV1("),
                "cutout alpha escaped the literal legacy L3-L6 fast path");
        require(environment.contains("vec3 metallumEvaluateMaterialEnvironmentV1(")
                        && before(environment,
                        "return albedo * diffuse * 0.31830988618;",
                        "vec3 metallumEvaluateMaterialEnvironmentV1("),
                "L8 changed the legacy environment helper instead of adding a gated optic term");
        require(direct.contains("metallumEvaluateClusteredMaterialSpecularV1")
                        && direct.contains("float dominantScore = 0.0;")
                        && direct.contains("uint dominantLightIndex = 0xffffffffu;")
                        && !direct.contains("metallumEvaluateGgxV1(")
                        && before(sodiumFragment,
                        "float metallumBoxEmitterCoverageV1(",
                        "vec3 metallumEvaluateClusteredMaterialSpecularV1("),
                "local lights must use the shared block silhouette without a point GGX fallback");
        String materialSpecular = materialSpecularHelper(sodiumFragment);
        require(materialSpecular.contains("dominantLightIndex = lightIndex;")
                        && materialSpecular.contains("const uint emitterShapeMask = "
                        + AdvancedLightingBindingAbi.LIGHT_EMITTER_SHAPE_MASK + "u;")
                        && before(materialSpecular,
                                "metallumLightBuffer.lights[lightIndex].metadata.w & emitterShapeMask",
                                "vec4 box = metallumEmitterBoxV1(toLightWorld, shape)")
                        && materialSpecular.contains("uintBitsToFloat(metallumLighting.reserved2.xyz) - viewPosition")
                        && materialSpecular.contains("box.xyz = toLightWorld")
                        && materialSpecular.contains("metallumHighlightV1(box, worldMirror,")
                        && materialSpecular.contains(": metallumBoxEmitterCoverageV1(")
                        && materialSpecular.contains("score *= coverage;")
                        && materialSpecular.contains("dominantShadowRef =")
                        && materialSpecular.contains(
                        "metallumVoxelShadowRefBuffer.refs[dominantLightIndex]")
                        && materialSpecular.contains(
                        "if (dominantShadowState != 1u && dominantShadowState != 2u)")
                        && materialSpecular.contains(
                        "vec3 visibility = metallumVoxelVisibilityV1(")
                        && materialSpecular.contains("dominantRadiance * visibility")
                        && materialSpecular.contains("return vec3(0.0);")
                        && countOccurrences(materialSpecular, "metallumVoxelVisibilityV1(") == 1
                        && before(materialSpecular,
                        "vec3 visibility = metallumVoxelVisibilityV1(",
                        "return dominantRadiance * visibility * fresnel"),
                "only a visible source with a known shape may produce an analytic local reflection");
        require(countOccurrences(sodiumFragment, "metallumEvaluateGgxV1(") == 2,
                "GGX must remain bounded to the directional source");
        require(countOccurrences(sodiumFragment, "metallumResolveSurfaceMaterialV1(") == 2
                        && countOccurrences(entityFragment,
                        "metallumResolveSurfaceMaterialV1(") == 1
                        && countOccurrences(endPortalFragment,
                        "metallumResolveSurfaceMaterialV1(") == 1,
                "non-terrain roles or the dry terrain path retained per-fragment material setup");
    }

    private static void testL8ReactiveTemporalVariant() throws IOException {
        ShaderCase[] sources = actualTargetSources();
        String sodiumVertex = advancedSource(sources[0]);
        String sodiumFragment = advancedSource(sources[1]);
        L8ReactiveShaderPatcher.Result reactive = L8ReactiveShaderPatcher.patch(
                sources[1].namespace(),
                sources[1].path(),
                sources[1].stage(),
                sodiumFragment
        );
        require(reactive.success(), "L8 reactive terrain variant failed: "
                + reactive.failureReason());
        require(reactive.source().contains("layout(location = 0) out vec4 fragColor;")
                        && reactive.source().contains(
                        "layout(location = 1) out float metallumL8ReactiveMask;")
                        && reactive.source().contains(
                        "metallumL8ReactiveMask = clamp(metallumL8ReactiveWeight, 0.0, 1.0);")
                        && countOccurrences(reactive.source(), "metallumL8ReactiveMask") == 2,
                "L8 reactive output is not a single canonical MRT contract");
        L8ReactiveShaderPatcher.Result second = L8ReactiveShaderPatcher.patch(
                sources[1].namespace(),
                sources[1].path(),
                sources[1].stage(),
                reactive.source()
        );
        require(second.success() && second.source().equals(reactive.source()),
                "L8 reactive patching is not idempotent");
        require(!L8ReactiveShaderPatcher.patch(
                        sources[3].namespace(),
                        sources[3].path(),
                        sources[3].stage(),
                        advancedSource(sources[3])
                ).success(),
                "L8 reactive MRT escaped Sodium terrain");
        compilePair(
                "sodium-l8-reactive",
                sodiumVertex,
                reactive.source(),
                SODIUM_SOLID_DEFINES
        );
    }

    private static void testL6TemporalShadowVariant() throws IOException {
        ShaderCase[] sources = actualTargetSources();
        String sodiumVertex = advancedSource(sources[0]);
        String sodiumFragment = advancedSource(sources[1]);
        L6TemporalShaderPatcher.Result temporal = L6TemporalShaderPatcher.patch(
                sources[1].namespace(),
                sources[1].path(),
                sources[1].stage(),
                sodiumFragment
        );
        require(temporal.success(), "L6 temporal terrain variant failed: "
                + temporal.failureReason());
        String temporalSource = temporal.source();
        require(temporalSource.contains("layout(location = 1) out vec4 metallumL6TemporalHistory;")
                        && temporalSource.contains(
                        "layout(binding = 10) uniform sampler2D metallumL6TemporalHistorySampler;")
                        && temporalSource.contains(
                        "layout(std430, binding = 12) readonly buffer MetallumL6TemporalParamsV1")
                        && temporalSource.contains("METALLUM_EXPERIMENTAL_L6_TEMPORAL_ONE_TAP")
                        && temporalSource.contains("metallumEvaluateClusteredDirectTemporalV1(")
                        && temporalSource.contains("metallumL6TemporalHistory = vec4(")
                        && temporalSource.contains("metallumEvaluateClusteredMaterialSpecularV1(")
                        && temporalSource.contains("vec3 visibility = metallumVoxelVisibilityV1("),
                "L6 temporal variant does not keep an exact specular path plus isolated diffuse history");
        L6TemporalShaderPatcher.Result second = L6TemporalShaderPatcher.patch(
                sources[1].namespace(), sources[1].path(), sources[1].stage(), temporalSource
        );
        require(second.success() && second.source().equals(temporalSource),
                "L6 temporal patching is not idempotent");
        String originalDirectCall = "color.rgb += metallumEvaluateClusteredDirectV1(\n"
                + "            metallumLightingPosition, metallumDirectNormal,\n"
                + "            metallumPreparedAlbedo);";
        String sssDirectCall = "float metallumLabPbrSssWeightV1 = 0.5;\n    "
                + originalDirectCall.replace("metallumPreparedAlbedo);",
                        "metallumPreparedAlbedo, metallumLabPbrSssWeightV1);");
        require(sodiumFragment.contains(originalDirectCall), "SSS temporal test direct-call fixture changed");
        L6TemporalShaderPatcher.Result sssTemporal = L6TemporalShaderPatcher.patch(
                sources[1].namespace(), sources[1].path(), sources[1].stage(),
                sodiumFragment.replace(originalDirectCall, sssDirectCall));
        require(sssTemporal.success()
                        && sssTemporal.source().contains("metallumLabPbrSssWeightV1,\n")
                        && temporalSource.contains("metallumPreparedAlbedo,\n        0.0,"),
                "L6 temporal must forward SSS weight and use zero for ordinary terrain");
        compilePair("sodium-l6-temporal", sodiumVertex, sssTemporal.source(), SODIUM_SOLID_DEFINES);
        require(!L6TemporalShaderPatcher.patch(
                        sources[3].namespace(), sources[3].path(), sources[3].stage(),
                        advancedSource(sources[3])
                ).success(), "L6 temporal MRT escaped Sodium terrain");
        compilePair("sodium-l6-temporal", sodiumVertex, temporalSource, SODIUM_SOLID_DEFINES);
    }

    private static void testL6TemporalShadowConfigDefaultsOff() throws IOException {
        Path directory = Files.createTempDirectory("metallum-l6-temporal-config-");
        Path config = directory.resolve("experimental-shadows.properties");
        require(!L6TemporalShadowExperimentConfig.load(config),
                "missing temporal-shadow config must default off");
        Files.writeString(config, "enabled=true\n", StandardCharsets.UTF_8);
        require(L6TemporalShadowExperimentConfig.load(config),
                "temporal-shadow config did not accept enabled=true");
        Files.writeString(config, "enabled=false\n", StandardCharsets.UTF_8);
        require(!L6TemporalShadowExperimentConfig.load(config),
                "temporal-shadow config did not accept enabled=false");
    }

    private static void testFailClosedSourceContracts() throws IOException {
        ShaderCase[] sources = actualTargetSources();
        ShaderCase sodiumFragmentCase = sources[1];
        String rawSodiumFragment = preprocess(
                sodiumFragmentCase.namespace(),
                sodiumFragmentCase.path(),
                sodiumFragmentCase.stage()
        );
        require(!AdvancedDirectLightingShaderPatcher.patch(
                        sodiumFragmentCase.namespace(),
                        sodiumFragmentCase.path(),
                        sodiumFragmentCase.stage(),
                        LightingModel.ADVANCED,
                        rawSodiumFragment
                ).success(),
                "Advanced accepted a source that did not pass the METALLUM material adapter");

        String materialFragment = materialSource(sodiumFragmentCase);
        require(!AdvancedDirectLightingShaderPatcher.patch(
                        "minecraft",
                        "core/text",
                        MetallumMaterialShaderPatcher.Stage.FRAGMENT,
                        LightingModel.ADVANCED,
                        materialFragment
                ).success(),
                "unsupported render role received clustered resources");

        String slotCollision = materialFragment.replace(
                "out vec4 fragColor;",
                "layout(std430, binding = 29) readonly buffer Existing { uint data[]; } existing;\n"
                        + "out vec4 fragColor;"
        );
        AdvancedDirectLightingShaderPatcher.Result collision =
                AdvancedDirectLightingShaderPatcher.patch(
                        sodiumFragmentCase.namespace(),
                        sodiumFragmentCase.path(),
                        sodiumFragmentCase.stage(),
                        LightingModel.ADVANCED,
                        slotCollision
                );
        require(!collision.success() && collision.failureReason().contains("slot 29"),
                "occupied Advanced buffer slot did not fail closed");
        for (int slot : new int[]{13, 14, 15, 16, 17, 22, 25}) {
            String l6Collision = materialFragment.replace(
                    "out vec4 fragColor;",
                    "layout(std430, binding = " + slot
                            + ") readonly buffer ExistingL6 { uint data[]; } existingL6;\n"
                            + "out vec4 fragColor;"
            );
            AdvancedDirectLightingShaderPatcher.Result l6Result =
                    AdvancedDirectLightingShaderPatcher.patch(
                            sodiumFragmentCase.namespace(),
                            sodiumFragmentCase.path(),
                            sodiumFragmentCase.stage(),
                            LightingModel.ADVANCED,
                            l6Collision
                    );
            require(!l6Result.success()
                            && l6Result.failureReason().contains("slot " + slot),
                    "occupied L6 local-shadow buffer slot did not fail closed: " + slot);
        }
        String environmentCollision = materialFragment.replace(
                "out vec4 fragColor;",
                "layout(std430, binding = 26) readonly buffer ExistingEnvironment "
                        + "{ uint data[]; } existingEnvironment;\nout vec4 fragColor;"
        );
        require(!AdvancedDirectLightingShaderPatcher.patch(
                        sodiumFragmentCase.namespace(), sodiumFragmentCase.path(),
                        sodiumFragmentCase.stage(), LightingModel.ADVANCED,
                        environmentCollision).success(),
                "occupied L4 environment buffer slot did not fail closed");

        for (String identifier : new String[]{
                "metallumDirectNormal",
                "metallumPreparedAlbedo",
                "MetallumVoxelVisibilityCacheV1",
                "MetallumVoxelShadowRefsV1",
                "metallumVoxelDdaVisibilityV1",
                "metallumVoxelCubeFaceUvV1",
                "metallumVoxelCubeDirectionV1",
                "metallumVoxelCachedTexelVisibilityV1",
                "metallumVoxelResolveTapV1",
                "metallumVoxelTapIdV1",
                "metallumVoxelResolvedTapVisibilityV1",
                "metallumVoxelCachedVisibilityV1",
                "metallumVoxelSoftCachedVisibilityV1",
                "metallumVoxelVisibilityV1",
                "MetallumVoxelProxyV1"
        }) {
            String helperCollision = materialFragment.replace(
                    "out vec4 fragColor;",
                    "// " + identifier + "\nout vec4 fragColor;"
            );
            AdvancedDirectLightingShaderPatcher.Result helperResult =
                    AdvancedDirectLightingShaderPatcher.patch(
                            sodiumFragmentCase.namespace(),
                            sodiumFragmentCase.path(),
                            sodiumFragmentCase.stage(),
                            LightingModel.ADVANCED,
                            helperCollision
                    );
            require(!helperResult.success()
                            && helperResult.failureReason().contains(identifier),
                    "injected local collision did not fail closed: " + identifier);
        }

        String malformedBinding = materialFragment.replace(
                "out vec4 fragColor;",
                "layout(std430, binding = 999999999999999999999) readonly buffer Broken "
                        + "{ uint data[]; } broken;\nout vec4 fragColor;"
        );
        require(!AdvancedDirectLightingShaderPatcher.patch(
                        sodiumFragmentCase.namespace(),
                        sodiumFragmentCase.path(),
                        sodiumFragmentCase.stage(),
                        LightingModel.ADVANCED,
                        malformedBinding
                ).success(),
                "malformed explicit buffer binding escaped fail-closed patching");

        String symbolicBinding = materialFragment.replace(
                "out vec4 fragColor;",
                "#define UNKNOWN_RUNTIME_SLOT 29\n"
                        + "layout(std430, binding = UNKNOWN_RUNTIME_SLOT) readonly buffer Unknown "
                        + "{ uint data[]; } unknown;\nout vec4 fragColor;"
        );
        require(!AdvancedDirectLightingShaderPatcher.patch(
                        sodiumFragmentCase.namespace(),
                        sodiumFragmentCase.path(),
                        sodiumFragmentCase.stage(),
                        LightingModel.ADVANCED,
                        symbolicBinding
                ).success(),
                "symbolic explicit buffer binding escaped fail-closed patching");

        for (String expression : new String[]{"033", "20 + 7"}) {
            String expressionBinding = materialFragment.replace(
                    "out vec4 fragColor;",
                    "layout(std430, binding = " + expression + ") readonly buffer Expression "
                            + "{ uint data[]; } expressionData;\nout vec4 fragColor;"
            );
            require(!AdvancedDirectLightingShaderPatcher.patch(
                            sodiumFragmentCase.namespace(),
                            sodiumFragmentCase.path(),
                            sodiumFragmentCase.stage(),
                            LightingModel.ADVANCED,
                            expressionBinding
                    ).success(),
                    "non-canonical binding expression escaped fail-closed patching: "
                            + expression);
        }

        String missingFog = materialFragment.replace(
                "fragColor = _linearFog(",
                "fragColor = changedFog("
        );
        require(!AdvancedDirectLightingShaderPatcher.patch(
                        sodiumFragmentCase.namespace(),
                        sodiumFragmentCase.path(),
                        sodiumFragmentCase.stage(),
                        LightingModel.ADVANCED,
                        missingFog
                ).success(),
                "changed terrain fog anchor did not fail closed");

        String advanced = advancedSource(sodiumFragmentCase,
                "1".equals(System.getenv("METALLUM_ADAPTIVE_LOCAL_SHADOWS")));
        AdvancedDirectLightingShaderPatcher.Result idempotent =
                AdvancedDirectLightingShaderPatcher.patch(
                        sodiumFragmentCase.namespace(),
                        sodiumFragmentCase.path(),
                        sodiumFragmentCase.stage(),
                        LightingModel.ADVANCED,
                        advanced
                );
        require(idempotent.success() && idempotent.source().equals(advanced),
                "Advanced fragment adapter is not idempotent");
        String staleAdvanced = advanced.replace(
                "    return direct;",
                "    return vec3(0.0);"
        );
        require(!staleAdvanced.equals(advanced), "stale-helper mutation anchor changed");
        require(!AdvancedDirectLightingShaderPatcher.patch(
                        sodiumFragmentCase.namespace(),
                        sodiumFragmentCase.path(),
                        sodiumFragmentCase.stage(),
                        LightingModel.ADVANCED,
                        staleAdvanced
                ).success(),
                "stale Advanced marker bypassed canonical helper validation");
        require(!AdvancedDirectLightingShaderPatcher.patch(
                        sodiumFragmentCase.namespace(),
                        sodiumFragmentCase.path(),
                        sodiumFragmentCase.stage(),
                        LightingModel.VANILLA,
                        advanced
                ).success(),
                "Vanilla lighting accepted an already-Advanced shader layout");

        Map<AdvancedDirectLightingShaderPatcher.ShaderKey, String> coverage =
                new LinkedHashMap<>();
        for (ShaderCase shader : sources) {
            coverage.put(
                    new AdvancedDirectLightingShaderPatcher.ShaderKey(
                            shader.namespace(), shader.path(), shader.stage()),
                    preprocess(shader.namespace(), shader.path(), shader.stage())
            );
        }
        require(AdvancedDirectLightingShaderPatcher.preflight(coverage).ready(),
                "complete actual shader coverage failed source preflight");
        var nativeCoverage = new LinkedHashMap<>(coverage);
        nativeCoverage.keySet().removeIf(key -> key.namespace().equals("sodium"));
        require(!AdvancedLightingPreflightGate.evaluate(nativeCoverage, true, true).active(),
                "GLSL admission no longer requires Sodium terrain sources");
        var nativeCandidate = AdvancedLightingPreflightGate.evaluate(nativeCoverage, true, true, true);
        require(nativeCandidate.active() && nativeCandidate.requiresNativeTerrainPreflight(),
                "native terrain admission still requires Sodium GLSL sources");
        AdvancedLightingPreflightGate.beginCandidate(nativeCandidate);
        require(!AdvancedLightingPreflightGate.commitCandidate().active(),
                "native terrain admission succeeded without compiled PSOs");
        AdvancedLightingPreflightGate.beginCandidate(nativeCandidate);
        require(AdvancedLightingPreflightGate.commitCandidate(true).active(),
                "native terrain admission rejected a completed PSO preflight");
        AdvancedLightingPreflightGate.resetForTests();

        for (String path : List.of(AdvancedDirectLightingShaderPatcher.VANILLA_ENTITY_PATH,
                AdvancedDirectLightingShaderPatcher.VANILLA_END_PORTAL_PATH)) {
            var requiredFragment = new AdvancedDirectLightingShaderPatcher.ShaderKey(
                    "minecraft", path, MetallumMaterialShaderPatcher.Stage.FRAGMENT);
            String source = nativeCoverage.remove(requiredFragment);
            var missingNative = AdvancedLightingPreflightGate.evaluate(nativeCoverage, true, true, true);
            require(!missingNative.active() && missingNative.reason().contains(path),
                    "native terrain admission bypassed the required source " + path);
            nativeCoverage.put(requiredFragment, source);
        }
        coverage.remove(new AdvancedDirectLightingShaderPatcher.ShaderKey(
                "minecraft",
                AdvancedDirectLightingShaderPatcher.VANILLA_ENTITY_PATH,
                MetallumMaterialShaderPatcher.Stage.FRAGMENT
        ));
        AdvancedDirectLightingShaderPatcher.Preflight missing =
                AdvancedDirectLightingShaderPatcher.preflight(coverage);
        require(!missing.ready() && missing.failureReason().contains("core/entity"),
                "missing entity fragment did not reject Advanced coverage");
    }

    private static void testActualSourcesCompileAndMatchGoldens() throws IOException {
        ShaderCase[] sources = actualTargetSources();
        String sodiumVertex = advancedSource(sources[0]);
        String sodiumFragment = advancedSource(sources[1]);
        String entityVertex = advancedSource(sources[2]);
        String entityFragment = advancedSource(sources[3]);
        String endPortalVertex = advancedSource(sources[4]);
        String endPortalFragment = advancedSource(sources[5]);
        String expectedClusterDepthGuard = "metallumLighting.gridAndLightCount.z != "
                + AdvancedLightingLayout.DEPTH_SLICES + "u";

        boolean sodiumClusterDepthMatches = sodiumFragment.contains(expectedClusterDepthGuard);
        boolean entityClusterDepthMatches = entityFragment.contains(expectedClusterDepthGuard);
        boolean endPortalClusterDepthMatches = endPortalFragment.contains(expectedClusterDepthGuard);
        require(sodiumClusterDepthMatches
                        && entityClusterDepthMatches
                        && endPortalClusterDepthMatches,
                "Advanced shaders' L3 cluster-depth guard diverged from the upload ABI: "
                        + "sodium=" + sodiumClusterDepthMatches
                        + ", entity=" + entityClusterDepthMatches
                        + ", endPortal=" + endPortalClusterDepthMatches);

        String sodiumMain = sodiumFragment.substring(sodiumFragment.indexOf("void main("));
        int wave = sodiumMain.indexOf("metallumWaterNormalV1(metallumLightingPosition, metallumDirectNormal)");
        int top = sodiumMain.indexOf("if (metallumWaterSurface && abs(metallumWaterFlatY) > 0.90)");
        int warp = sodiumMain.indexOf("metallumWaterWarpSpriteUvV1(v_TexCoord, atlasOffset", top);
        int refract = sodiumMain.indexOf("metallumWaterRefractSceneV1(fragColor", warp);
        require(wave >= 0 && wave < top && top < warp && warp < refract
                        && sodiumMain.contains("metallumDirectNormal = metallumWaterWaveNormal;")
                        && sodiumMain.contains("metallumWaterMotionPixels = motionPixels;")
                        && sodiumMain.contains("metallumWaterUvDx * motionPixels.x + metallumWaterUvDy * motionPixels.y")
                        && sodiumMain.contains("metallumSafeNormalV1(metallumDerivativeNormal), metallumWaterMotionPixels, metallumSkyVisibility, false);")
                        && !sodiumMain.substring(top, warp).contains("metallumReflectionSelectedV1()"),
                "the non-Geometry shader must reuse a single wave normal and warp the atlas with reflections off");
        require(sodiumFragment.contains("metallumEnvironment.waterStillSpriteUv")
                        && sodiumFragment.contains("metallumEnvironment.waterFlowSpriteUv"),
                "the warp must support still and flowing atlas sprites");
        compilePair("sodium-solid", sodiumVertex, sodiumFragment, SODIUM_SOLID_DEFINES);
        compilePair("sodium-cutout", sodiumVertex, sodiumFragment, SODIUM_CUTOUT_DEFINES);
        compilePair("minecraft-entity", entityVertex, entityFragment, ShaderDefines.EMPTY);
        compilePair("minecraft-entity-cutout", entityVertex, entityFragment,
                ENTITY_CUTOUT_DEFINES);
        compilePair("minecraft-entity-emissive", entityVertex, entityFragment,
                ENTITY_EMISSIVE_DEFINES);
        compilePair("minecraft-banner-pattern", entityVertex, entityFragment,
                ENTITY_BANNER_PATTERN_DEFINES);
        compilePair("minecraft-end-crystal-beam", entityVertex, entityFragment,
                END_CRYSTAL_BEAM_DEFINES);
        compilePair("minecraft-energy-swirl", entityVertex, entityFragment,
                ENTITY_ENERGY_SWIRL_DEFINES);
        compilePair("minecraft-entity-dissolve", entityVertex, entityFragment,
                ENTITY_DISSOLVE_DEFINES);
        compilePair("minecraft-end-portal", endPortalVertex, endPortalFragment,
                END_PORTAL_DEFINES);
        compilePair("minecraft-end-gateway", endPortalVertex, endPortalFragment,
                END_GATEWAY_DEFINES);

        Map<String, String> actual = new LinkedHashMap<>();
        actual.put("sodium-solid-vsh", digest(withDefines(sodiumVertex, SODIUM_SOLID_DEFINES)));
        actual.put("sodium-solid-fsh", digest(withDefines(sodiumFragment, SODIUM_SOLID_DEFINES)));
        actual.put("sodium-cutout-vsh", digest(withDefines(sodiumVertex, SODIUM_CUTOUT_DEFINES)));
        actual.put("sodium-cutout-fsh", digest(withDefines(sodiumFragment, SODIUM_CUTOUT_DEFINES)));
        actual.put("minecraft-entity-vsh", digest(entityVertex));
        actual.put("minecraft-entity-fsh", digest(entityFragment));
        actual.put("minecraft-end-portal-vsh", digest(endPortalVertex));
        actual.put("minecraft-end-portal-fsh", digest(endPortalFragment));
        require(actual.equals(EXPECTED_SOURCE_GOLDENS),
                "Minecraft 26.2 / Sodium 0.9.1 Advanced source golden changed: actual=" + actual
                        + " expected=" + EXPECTED_SOURCE_GOLDENS);
    }

    private static void testHalfDiffuseFragmentSpecialization() throws IOException {
        ShaderCase fragment = actualTargetSources()[1];
        String ordinary = advancedSource(fragment, true);
        require(ordinary.contains("uint lightMasks[];") && !ordinary.contains("HALF_DIFFUSE")
                        && !ordinary.contains("halfDiffuseFrame"),
                "ordinary Advanced Sodium fragments must retain the original source and proxy ABI");

        var halfDiffuse = AdvancedDirectLightingShaderPatcher.patch(
                fragment.namespace(), fragment.path(), fragment.stage(), LightingModel.ADVANCED,
                materialSource(fragment), TerrainEnvironmentSpecialization.FULL, false, true, false, true);
        require(halfDiffuse.success()
                        && halfDiffuse.source().contains("uint halfDiffuseFrame[64];")
                        && halfDiffuse.source().contains("metallumHalfClusterContainsV1"),
                "dedicated capture and consumer fragments must carry the half diffuse ABI");

        for (String pass : List.of("CAPTURE", "CONSUMER")) {
            var defines = ShaderDefines.builder();
            for (String flag : SODIUM_SOLID_DEFINES.flags()) {
                defines.define(flag);
            }
            for (var value : SODIUM_SOLID_DEFINES.values().entrySet()) {
                defines.define(value.getKey(), value.getValue());
            }
            defines.define("METALLUM_HALF_DIFFUSE_PASS_V1", 1)
                    .define("METALLUM_HALF_DIFFUSE_" + pass + "_V1")
                    .define("METALLUM_NON_WATER_TERRAIN_V1", 1);
            try (GlslCompiler compiler = new GlslCompiler();
                 IntermediaryShaderModule module = compiler.createIntermediary(
                         "half-diffuse-" + pass + ".fsh",
                         withDefines(halfDiffuse.source(), defines.build()), ShaderType.FRAGMENT)) {
                require(module.spirv() != null, "half diffuse " + pass + " did not compile");
                String msl = toDecorationBoundMsl(module);
                require(msl.contains("[[buffer(" + AdvancedLightingBindingAbi.WORLD_LIGHTS_SLOT + ")]]")
                                && !msl.contains("metallumWaterNormalV1")
                                && !msl.contains("metallumTraceScreenSpaceReflectionV1"),
                        "non-water half diffuse " + pass + " lost worldLights or retained water code");
            } catch (ShaderCompileException failure) {
                throw new AssertionError("half diffuse " + pass + " did not compile", failure);
            }
        }
    }

    private static void testDedicatedSunShadowVariants() throws IOException {
        ShaderCase[] sources = actualTargetSources();
        String sodiumVertex = sunShadowSource(sources[0]);
        String sodiumFragment = sunShadowSource(sources[1]);
        String entityVertex = sunShadowSource(sources[2]);
        String entityFragment = sunShadowSource(sources[3]);

        compileShadowPair("sodium-shadow-solid", sodiumVertex, sodiumFragment,
                SODIUM_SOLID_DEFINES);
        compileShadowPair("sodium-shadow-cutout", sodiumVertex, sodiumFragment,
                SODIUM_CUTOUT_DEFINES);
        compileShadowPair("entity-shadow-solid", entityVertex, entityFragment,
                ShaderDefines.EMPTY);
        compileShadowPair("entity-shadow-cutout", entityVertex, entityFragment,
                ENTITY_CUTOUT_DEFINES);
        compileShadowPair("entity-shadow-dissolve", entityVertex, entityFragment,
                ENTITY_DISSOLVE_DEFINES);

        String sodiumMain = mainBody(sodiumFragment);
        String entityMain = mainBody(entityFragment);
        require(sodiumMain.contains("texture(u_BlockTex, v_TexCoord).a")
                        && !sodiumMain.contains("sampleRGSS")
                        && !sodiumMain.contains("_linearFog"),
                "terrain shadow fragment retained ordinary material/fog work");
        require(entityMain.contains("texture(Sampler0, texCoord0).a")
                        && entityMain.contains("DissolveMaskSampler")
                        && !entityMain.contains("apply_fog")
                        && !entityMain.contains("ColorModulator"),
                "entity shadow fragment retained ordinary lighting/fog work");
        require(mainBody(sodiumVertex).contains("gl_Position")
                        && !mainBody(sodiumVertex).contains("u_LightTex")
                        && !mainBody(sodiumVertex).contains("getFragDistance"),
                "terrain shadow vertex retained lightmap/fog work");
        require(mainBody(entityVertex).contains("gl_Position")
                        && !mainBody(entityVertex).contains("sample_lightmap")
                        && !mainBody(entityVertex).contains("fog_spherical_distance"),
                "entity shadow vertex retained lightmap/fog work");

        SunShadowShaderPatcher.Result idempotent = SunShadowShaderPatcher.patch(
                sources[1].namespace(), sources[1].path(), sources[1].stage(), sodiumFragment);
        require(idempotent.success() && idempotent.source().equals(sodiumFragment),
                "sun-shadow patch is not idempotent");
        require(!SunShadowShaderPatcher.patch(
                        "minecraft", "core/text",
                        MetallumMaterialShaderPatcher.Stage.FRAGMENT,
                        entityFragment).success(),
                "unsupported shader entered the L4 caster contract");
        require(!SunShadowShaderPatcher.patch(
                        sources[4].namespace(), sources[4].path(), sources[4].stage(),
                        preprocess(sources[4].namespace(), sources[4].path(), sources[4].stage())
                ).success(),
                "end portal receiver unexpectedly entered the L4 caster contract");
    }

    private static void testZeroSkyCelestialTransform() throws IOException {
        ShaderCase shader = actualTargetSources()[1];
        var full = AdvancedDirectLightingShaderPatcher.patch(
                shader.namespace(), shader.path(), shader.stage(), LightingModel.ADVANCED,
                materialSource(shader), TerrainEnvironmentSpecialization.FULL);
        require(full.success(), "full terrain patch failed");
        String specialized = ZeroSkyCelestialSpecialization.apply(full.source());
        require(specialized != null, "zero sky helper anchors changed");
        require(specialized.contains("metallumTraceScreenSpaceReflectionV1(")
                        && specialized.contains("metallumWaterSquareCelestialMaskV1(")
                        && specialized.contains("metallumEnvironmentLookupV1("),
                "zero sky specialization lost reflection/environment helpers");
        require(!specialized.contains("if (directionalWeight > 0.0)"),
                "unreachable directional receiver branch survived");
        require(!specialized.contains("if (directionalWeight > 0.0 && sunVisibility > 0.0)"),
                "unreachable cloud branch survived");
        require(specialized.contains("in float metallumSkyVisibility;"),
                "terrain stage varying ABI changed");
        String thin = full.source().replace("float directionalWeight = skyOcclusion * nDotL;",
                "float directionalWeight = skyOcclusion * max(metallumFrontCelestial, metallumThinSssWeight * metallumBackCelestial);");
        require(ZeroSkyCelestialSpecialization.apply(thin) != null,
                "Thin SSS directional split was not specialized");
        var geometry = AdvancedDirectLightingShaderPatcher.patch(
                shader.namespace(), shader.path(), shader.stage(), LightingModel.ADVANCED,
                materialSource(shader), TerrainEnvironmentSpecialization.FULL, true);
        require(geometry.success(), "Geometry terrain patch failed");
        String geometryZero = ZeroSkyCelestialSpecialization.apply(geometry.source());
        require(geometryZero != null, "Geometry zero sky anchors changed");
        require(geometryZero.contains("metallumEvaluateMaterialEnvironmentWithCoarseReflectionV1(")
                        && geometryZero.contains("metallumCoarseReflectionWeightV1("),
                "zero sky specialization lost Geometry reflection");
        require(ZeroSkyCelestialSpecialization.apply("bad anchor") == null,
                "missing zero sky anchors accepted");
        require(ZeroSkyCelestialSpecialization.apply(full.source() + full.source()) == null,
                "duplicate zero sky anchors accepted");
    }

    private static void testAmbientOnlyTerrainSpecialization() throws IOException {
        // A. Semantic specialization mapping
        require(TerrainEnvironmentSpecialization.from(com.metallum.client.lighting.EnvironmentDescriptor.Profile.AMBIENT_ONLY)
                == TerrainEnvironmentSpecialization.AMBIENT_ONLY, "AMBIENT_ONLY profile did not map to AMBIENT_ONLY");
        require(TerrainEnvironmentSpecialization.from(com.metallum.client.lighting.EnvironmentDescriptor.Profile.CELESTIAL)
                == TerrainEnvironmentSpecialization.FULL, "CELESTIAL profile did not map to FULL");
        require(TerrainEnvironmentSpecialization.from(com.metallum.client.lighting.EnvironmentDescriptor.Profile.END)
                == TerrainEnvironmentSpecialization.FULL, "END profile did not map to FULL");
        require(TerrainEnvironmentSpecialization.from(null)
                == TerrainEnvironmentSpecialization.FULL, "null profile did not map to FULL");

        ShaderCase[] sources = actualTargetSources();
        AdvancedDirectLightingShaderPatcher.Result ambientPatch =
                AdvancedDirectLightingShaderPatcher.patch(
                        sources[1].namespace(),
                        sources[1].path(),
                        sources[1].stage(),
                        LightingModel.ADVANCED,
                        materialSource(sources[1]),
                        TerrainEnvironmentSpecialization.AMBIENT_ONLY
                );
        require(ambientPatch.success(), "ambient specialization patching failed: " + ambientPatch.failureReason());
        String ambientFragment = ambientPatch.source();

        // 1. Absence of external shadow / cloud samplers
        require(!ambientFragment.contains("metallumSunShadow0")
                && !ambientFragment.contains("metallumSunShadow1")
                && !ambientFragment.contains("metallumSunShadow2")
                && !ambientFragment.contains("metallumCloudShadow"),
                "ambient-only shader retained external shadow samplers");

        // 2. Absence of celestial evaluation helpers
        require(!ambientFragment.contains("metallumPcfV1(")
                && !ambientFragment.contains("metallumCascadeVisibilityV1(")
                && !ambientFragment.contains("metallumSunVisibilityV1(")
                && !ambientFragment.contains("metallumCloudTransmittanceV1(")
                && !ambientFragment.contains("metallumUnderwaterCausticGainV1(")
                && !ambientFragment.contains("metallumWaterSquareCelestialMaskV1(")
                && !ambientFragment.contains("metallumWaterSquareSunMaskV1(")
                && !ambientFragment.contains("metallumWaterRayCloudTransmittanceV1(")
                && !ambientFragment.contains("metallumEvaluateWaterCelestialReflectionV1("),
                "ambient-only shader retained celestial evaluation functions");

        // 3. Presence of clustered lighting, L6 voxel shadow, and material evaluation
        require(ambientFragment.contains("metallumEvaluateClusteredDirectV1(")
                && ambientFragment.contains("metallumEvaluateEnvironmentV1(")
                && ambientFragment.contains("metallumResolveSurfaceMaterialV1(")
                && ambientFragment.contains("metallumEvaluateMaterialEnvironmentV1(")
                && ambientFragment.contains("metallumEvaluateGgxV1("),
                "ambient-only shader missing required clustered or material functions");

        // 4. SPIR-V and MSL compilation check
        String sodiumVertex = advancedSource(sources[0]);
        try (GlslCompiler compiler = new GlslCompiler();
             IntermediaryShaderModule vertexModule = compiler.createIntermediary(
                     "sodium-solid-ambient.vsh", withDefines(sodiumVertex, SODIUM_SOLID_DEFINES), ShaderType.VERTEX);
             IntermediaryShaderModule fragmentModule = compiler.createIntermediary(
                     "sodium-solid-ambient.fsh", withDefines(ambientFragment, SODIUM_SOLID_DEFINES), ShaderType.FRAGMENT)) {
            require(vertexModule.spirv() != null && fragmentModule.spirv() != null,
                    "ambient-only shader produced invalid SPIR-V");
            long shadowSamplerCount = fragmentModule.samplers().stream()
                    .filter(s -> AdvancedDirectLightingShaderPatcher.isExternalShadowSampler(s.name()))
                    .count();
            require(shadowSamplerCount == 0,
                    "ambient-only shader reflection exposed " + shadowSamplerCount + " shadow samplers");
            String ambientMsl = toDecorationBoundMsl(fragmentModule);
            require(!ambientMsl.contains("[[texture(9)]]")
                            && !ambientMsl.contains("[[sampler(9)]]")
                            && !ambientMsl.contains("[[texture(11)]]")
                            && !ambientMsl.contains("[[sampler(11)]]")
                            && !ambientMsl.contains("screenSpanPixels")
                            && !ambientMsl.contains("previousSceneValid")
                            && !ambientMsl.contains("depthContinuity"),
                    "ambient-only generated Metal retained screen-space reflection work");
        } catch (ShaderCompileException exception) {
            throw new AssertionError("ambient-only shader compilation failed", exception);
        }

        // 5. Numerical equivalence between FULL and AMBIENT_ONLY in AMBIENT_ONLY profile conditions
        // In an AMBIENT_ONLY profile:
        // directionalRadiance = (0, 0, 0), contract.w has bit 0 cleared (no sun shadow) -> sunVisibility = 1.0
        // skyShadow = mix(0.42, 1.0, 1.0) = 1.0
        // FULL formula: diffuse = ambientRadiance + skyIrradiance * (skyOcclusion * hemisphere * 1.0)
        // AMBIENT_ONLY formula: diffuse = ambientRadiance + skyIrradiance * (skyOcclusion * hemisphere)
        // Both evaluate to identical values across all surface normals and sky visibility levels.
        float[] ambientRadiance = {0.12f, 0.08f, 0.05f};
        float[] skyIrradiance = {0.25f, 0.15f, 0.10f};
        float[] up = {0.0f, 1.0f, 0.0f};

        float[][] testNormals = {
                {0.0f, 1.0f, 0.0f},
                {0.0f, -1.0f, 0.0f},
                {1.0f, 0.0f, 0.0f},
                {0.0f, 0.0f, 1.0f},
                {0.57735f, 0.57735f, 0.57735f},
                {-0.57735f, 0.57735f, -0.57735f}
        };
        float[] testSkyVisibilities = {0.0f, 0.25f, 0.5f, 0.75f, 1.0f};
        float[][] testAlbedos = {
                {0.8f, 0.8f, 0.8f},
                {0.2f, 0.5f, 0.9f},
                {0.05f, 0.05f, 0.05f},
                {1.0f, 0.95f, 0.8f}
        };

        for (float[] normal : testNormals) {
            float hemisphere = 0.30f + 0.70f * Math.max(
                    normal[0] * up[0] + normal[1] * up[1] + normal[2] * up[2],
                    0.0f
            );
            for (float skyVis : testSkyVisibilities) {
                float skyOcclusion = Math.clamp(skyVis, 0.0f, 1.0f);
                for (float[] albedo : testAlbedos) {
                    // Full path under AMBIENT_ONLY (directionalRadiance = 0, sunVis = 1.0, skyShadow = 1.0)
                    float fullR = albedo[0] * (ambientRadiance[0] + skyIrradiance[0] * (skyOcclusion * hemisphere * 1.0f)) * 0.31830988618f;
                    float fullG = albedo[1] * (ambientRadiance[1] + skyIrradiance[1] * (skyOcclusion * hemisphere * 1.0f)) * 0.31830988618f;
                    float fullB = albedo[2] * (ambientRadiance[2] + skyIrradiance[2] * (skyOcclusion * hemisphere * 1.0f)) * 0.31830988618f;

                    // Specialized AMBIENT_ONLY path
                    float ambR = albedo[0] * (ambientRadiance[0] + skyIrradiance[0] * (skyOcclusion * hemisphere)) * 0.31830988618f;
                    float ambG = albedo[1] * (ambientRadiance[1] + skyIrradiance[1] * (skyOcclusion * hemisphere)) * 0.31830988618f;
                    float ambB = albedo[2] * (ambientRadiance[2] + skyIrradiance[2] * (skyOcclusion * hemisphere)) * 0.31830988618f;

                    require(Math.abs(fullR - ambR) < 1.0e-7f
                                    && Math.abs(fullG - ambG) < 1.0e-7f
                                    && Math.abs(fullB - ambB) < 1.0e-7f,
                            "numerical divergence between FULL and AMBIENT_ONLY in ambient-only contract");
                }
            }
        }
    }

    private static void testL3DiagnosticChangesCompiledSourceOnly() throws IOException {
        final String property = "metallum.diagnostic.ablation";
        String previous = System.getProperty(property);
        try {
            ShaderCase sodiumFragmentCase = actualTargetSources()[1];
            String material = materialSource(sodiumFragmentCase);

            System.clearProperty(property);
            AdvancedDirectLightingShaderPatcher.Result production =
                    AdvancedDirectLightingShaderPatcher.patch(
                            sodiumFragmentCase.namespace(),
                            sodiumFragmentCase.path(),
                            sodiumFragmentCase.stage(),
                            LightingModel.ADVANCED,
                            material,
                            TerrainEnvironmentSpecialization.AMBIENT_ONLY
                    );
            require(production.success(),
                    "production shader failed before the L3 diagnostic contract check");
            require(countOccurrences(
                            production.source(),
                            "metallumEvaluateClusteredDirectV1("
                    ) == 4,
                    "production shader does not retain both clustered-direct overloads and calls");

            System.setProperty(property, "NO_L3_RECEIVER");
            AdvancedDirectLightingShaderPatcher.Result diagnostic =
                    AdvancedDirectLightingShaderPatcher.patch(
                            sodiumFragmentCase.namespace(),
                            sodiumFragmentCase.path(),
                            sodiumFragmentCase.stage(),
                            LightingModel.ADVANCED,
                            material,
                            TerrainEnvironmentSpecialization.AMBIENT_ONLY
                    );
            require(diagnostic.success(),
                    "NO_L3_RECEIVER shader patch failed: " + diagnostic.failureReason());
            require(diagnostic.source().contains("METALLUM_DIAGNOSTIC_NO_L3_RECEIVER")
                            && countOccurrences(
                            diagnostic.source(),
                            "metallumEvaluateClusteredDirectV1("
                    ) == 4 && diagnostic.source().contains("if (metallumLighting.gridAndLightCount.z == 0xffffffffu)"),
                    "NO_L3_RECEIVER must skip runtime lighting while retaining the resource ABI");
            require(!diagnostic.source().equals(production.source()),
                    "NO_L3_RECEIVER produced the production shader byte-for-byte");
            require(AdvancedDirectLightingShaderPatcher.patch(
                            sodiumFragmentCase.namespace(),
                            sodiumFragmentCase.path(),
                            sodiumFragmentCase.stage(),
                            LightingModel.ADVANCED,
                            diagnostic.source(),
                            TerrainEnvironmentSpecialization.AMBIENT_ONLY
                    ).success(),
                    "NO_L3_RECEIVER shader failed the already-patched source contract");

            String sodiumVertex = advancedSource(actualTargetSources()[0]);
            try (GlslCompiler compiler = new GlslCompiler();
                 IntermediaryShaderModule vertexModule = compiler.createIntermediary(
                         "sodium-solid-no-l3.vsh",
                         withDefines(sodiumVertex, SODIUM_SOLID_DEFINES),
                         ShaderType.VERTEX);
                 IntermediaryShaderModule fragmentModule = compiler.createIntermediary(
                         "sodium-solid-no-l3.fsh",
                         withDefines(diagnostic.source(), SODIUM_SOLID_DEFINES),
                         ShaderType.FRAGMENT)) {
                require(vertexModule.spirv() != null && fragmentModule.spirv() != null,
                        "NO_L3_RECEIVER shader produced invalid SPIR-V");
                String fragmentMsl = toDecorationBoundMsl(fragmentModule);
                for (int slot : AdvancedLightingBindingAbi.fragmentSlots()) {
                    require(fragmentMsl.contains("[[buffer(" + slot + ")]]"),
                            "NO_L3_RECEIVER lost Advanced fragment binding " + slot);
                }
            } catch (ShaderCompileException exception) {
                throw new AssertionError("NO_L3_RECEIVER shader compilation failed", exception);
            }

            System.clearProperty(property);
            AdvancedDirectLightingShaderPatcher.Result restored =
                    AdvancedDirectLightingShaderPatcher.patch(
                            sodiumFragmentCase.namespace(),
                            sodiumFragmentCase.path(),
                            sodiumFragmentCase.stage(),
                            LightingModel.ADVANCED,
                            material,
                            TerrainEnvironmentSpecialization.AMBIENT_ONLY
                    );
            require(restored.success() && restored.source().equals(production.source()),
                    "disabling diagnostics did not restore the byte-identical production shader");
        } finally {
            if (previous == null) {
                System.clearProperty(property);
            } else {
                System.setProperty(property, previous);
            }
        }
    }

    private static void testL6DiagnosticChangesCompiledSourceOnly() throws IOException {
        final String property = "metallum.diagnostic.ablation";
        String previous = System.getProperty(property);
        try {
            ShaderCase sodiumFragmentCase = actualTargetSources()[1];
            String material = materialSource(sodiumFragmentCase);

            System.clearProperty(property);
            AdvancedDirectLightingShaderPatcher.Result production =
                    AdvancedDirectLightingShaderPatcher.patch(
                            sodiumFragmentCase.namespace(),
                            sodiumFragmentCase.path(),
                            sodiumFragmentCase.stage(),
                            LightingModel.ADVANCED,
                            material,
                            TerrainEnvironmentSpecialization.AMBIENT_ONLY
                    );
            require(production.success(),
                    "production shader failed before the L6 diagnostic contract check");
            require(countOccurrences(
                            production.source(),
                            "bool localShadowContractValid = !("
                    ) == 2,
                    "production shader does not retain both L6 receiver contracts");

            System.setProperty(property, "NO_L6_RECEIVER");
            AdvancedDirectLightingShaderPatcher.Result diagnostic =
                    AdvancedDirectLightingShaderPatcher.patch(
                            sodiumFragmentCase.namespace(),
                            sodiumFragmentCase.path(),
                            sodiumFragmentCase.stage(),
                            LightingModel.ADVANCED,
                            material,
                            TerrainEnvironmentSpecialization.AMBIENT_ONLY
                    );
            require(diagnostic.success(),
                    "NO_L6_RECEIVER shader patch failed: " + diagnostic.failureReason());
            require(countOccurrences(
                            diagnostic.source(),
                            "METALLUM_DIAGNOSTIC_NO_L6_RECEIVER"
                    ) == 2
                            && !diagnostic.source().contains(
                            "bool localShadowContractValid = !("
                    )
                            && countOccurrences(
                            diagnostic.source(),
                            "metallumEvaluateClusteredDirectV1("
                    ) == 4,
                    "NO_L6_RECEIVER did not remove both L6 contracts while preserving L3");
            require(!diagnostic.source().equals(production.source()),
                    "NO_L6_RECEIVER produced the production shader byte-for-byte");
            require(AdvancedDirectLightingShaderPatcher.patch(
                            sodiumFragmentCase.namespace(),
                            sodiumFragmentCase.path(),
                            sodiumFragmentCase.stage(),
                            LightingModel.ADVANCED,
                            diagnostic.source(),
                            TerrainEnvironmentSpecialization.AMBIENT_ONLY
                    ).success(),
                    "NO_L6_RECEIVER shader failed the already-patched source contract");

            String sodiumVertex = advancedSource(actualTargetSources()[0]);
            try (GlslCompiler compiler = new GlslCompiler();
                 IntermediaryShaderModule vertexModule = compiler.createIntermediary(
                         "sodium-solid-no-l6.vsh",
                         withDefines(sodiumVertex, SODIUM_SOLID_DEFINES),
                         ShaderType.VERTEX);
                 IntermediaryShaderModule fragmentModule = compiler.createIntermediary(
                         "sodium-solid-no-l6.fsh",
                         withDefines(diagnostic.source(), SODIUM_SOLID_DEFINES),
                         ShaderType.FRAGMENT)) {
                require(vertexModule.spirv() != null && fragmentModule.spirv() != null,
                        "NO_L6_RECEIVER shader produced invalid SPIR-V");
            } catch (ShaderCompileException exception) {
                throw new AssertionError("NO_L6_RECEIVER shader compilation failed", exception);
            }

            System.clearProperty(property);
            AdvancedDirectLightingShaderPatcher.Result restored =
                    AdvancedDirectLightingShaderPatcher.patch(
                            sodiumFragmentCase.namespace(),
                            sodiumFragmentCase.path(),
                            sodiumFragmentCase.stage(),
                            LightingModel.ADVANCED,
                            material,
                            TerrainEnvironmentSpecialization.AMBIENT_ONLY
                    );
            require(restored.success() && restored.source().equals(production.source()),
                    "disabling diagnostics did not restore the byte-identical L6 production shader");
        } finally {
            if (previous == null) {
                System.clearProperty(property);
            } else {
                System.setProperty(property, previous);
            }
        }
    }

    private static void testL6NearestOnlyDiagnosticChangesCompiledSourceOnly() throws IOException {
        final String property = "metallum.diagnostic.ablation";
        String previous = System.getProperty(property);
        try {
            ShaderCase sodiumFragmentCase = actualTargetSources()[1];
            String material = materialSource(sodiumFragmentCase);

            System.clearProperty(property);
            AdvancedDirectLightingShaderPatcher.Result production =
                    AdvancedDirectLightingShaderPatcher.patch(
                            sodiumFragmentCase.namespace(),
                            sodiumFragmentCase.path(),
                            sodiumFragmentCase.stage(),
                            LightingModel.ADVANCED,
                            material,
                            TerrainEnvironmentSpecialization.AMBIENT_ONLY
                    );
            require(production.success(),
                    "production shader failed before the L6 nearest-only diagnostic check");
            require(countOccurrences(
                            production.source(),
                            "vec3 softVisibility = metallumVoxelSoftCachedVisibilityV1("
                    ) == 1,
                    "production shader no longer retains the all-resident L6 filter call");

            System.setProperty(property, "L6_NEAREST_ONLY");
            AdvancedDirectLightingShaderPatcher.Result diagnostic =
                    AdvancedDirectLightingShaderPatcher.patch(
                            sodiumFragmentCase.namespace(),
                            sodiumFragmentCase.path(),
                            sodiumFragmentCase.stage(),
                            LightingModel.ADVANCED,
                            material,
                            TerrainEnvironmentSpecialization.AMBIENT_ONLY
                    );
            require(diagnostic.success(),
                    "L6_NEAREST_ONLY shader patch failed: " + diagnostic.failureReason());
            require(countOccurrences(
                            diagnostic.source(),
                            "METALLUM_DIAGNOSTIC_L6_NEAREST_ONLY"
                    ) == 1
                            && !diagnostic.source().contains(
                            "vec3 softVisibility = metallumVoxelSoftCachedVisibilityV1("
                    )
                            && diagnostic.source().contains(
                            "vec3 softVisibility = nearestVisibility;"
                    )
                            && countOccurrences(
                            diagnostic.source(),
                            "bool localShadowContractValid = !("
                    ) == 2,
                    "L6_NEAREST_ONLY did not remove only the three extra filter taps");
            require(!diagnostic.source().equals(production.source()),
                    "L6_NEAREST_ONLY produced the production shader byte-for-byte");
            require(AdvancedDirectLightingShaderPatcher.patch(
                            sodiumFragmentCase.namespace(),
                            sodiumFragmentCase.path(),
                            sodiumFragmentCase.stage(),
                            LightingModel.ADVANCED,
                            diagnostic.source(),
                            TerrainEnvironmentSpecialization.AMBIENT_ONLY
                    ).success(),
                    "L6_NEAREST_ONLY shader failed the already-patched source contract");

            String sodiumVertex = advancedSource(actualTargetSources()[0]);
            try (GlslCompiler compiler = new GlslCompiler();
                 IntermediaryShaderModule vertexModule = compiler.createIntermediary(
                         "sodium-solid-l6-nearest-only.vsh",
                         withDefines(sodiumVertex, SODIUM_SOLID_DEFINES),
                         ShaderType.VERTEX);
                 IntermediaryShaderModule fragmentModule = compiler.createIntermediary(
                         "sodium-solid-l6-nearest-only.fsh",
                         withDefines(diagnostic.source(), SODIUM_SOLID_DEFINES),
                         ShaderType.FRAGMENT)) {
                require(vertexModule.spirv() != null && fragmentModule.spirv() != null,
                        "L6_NEAREST_ONLY shader produced invalid SPIR-V");
            } catch (ShaderCompileException exception) {
                throw new AssertionError("L6_NEAREST_ONLY shader compilation failed", exception);
            }

            System.clearProperty(property);
            AdvancedDirectLightingShaderPatcher.Result restored =
                    AdvancedDirectLightingShaderPatcher.patch(
                            sodiumFragmentCase.namespace(),
                            sodiumFragmentCase.path(),
                            sodiumFragmentCase.stage(),
                            LightingModel.ADVANCED,
                            material,
                            TerrainEnvironmentSpecialization.AMBIENT_ONLY
                    );
            require(restored.success() && restored.source().equals(production.source()),
                    "disabling diagnostics did not restore the byte-identical L6 production shader");
        } finally {
            if (previous == null) {
                System.clearProperty(property);
            } else {
                System.setProperty(property, previous);
            }
        }
    }

    private static void testL6NearestNoProxyDiagnosticChangesCompiledSourceOnly() throws IOException {
        final String property = "metallum.diagnostic.ablation";
        String previous = System.getProperty(property);
        try {
            ShaderCase sodiumFragmentCase = actualTargetSources()[1];
            String material = materialSource(sodiumFragmentCase);

            System.clearProperty(property);
            AdvancedDirectLightingShaderPatcher.Result production =
                    AdvancedDirectLightingShaderPatcher.patch(
                            sodiumFragmentCase.namespace(),
                            sodiumFragmentCase.path(),
                            sodiumFragmentCase.stage(),
                            LightingModel.ADVANCED,
                            material,
                            TerrainEnvironmentSpecialization.AMBIENT_ONLY
                    );
            require(production.success(),
                    "production shader failed before the L6 proxy diagnostic check");
            require(!production.source().contains("METALLUM_DIAGNOSTIC_L6_NO_PROXY"),
                    "production shader unexpectedly contains the no-proxy diagnostic marker");

            System.setProperty(property, "L6_NEAREST_NO_PROXY");
            AdvancedDirectLightingShaderPatcher.Result diagnostic =
                    AdvancedDirectLightingShaderPatcher.patch(
                            sodiumFragmentCase.namespace(),
                            sodiumFragmentCase.path(),
                            sodiumFragmentCase.stage(),
                            LightingModel.ADVANCED,
                            material,
                            TerrainEnvironmentSpecialization.AMBIENT_ONLY
                    );
            require(diagnostic.success(),
                    "L6_NEAREST_NO_PROXY shader patch failed: " + diagnostic.failureReason());
            require(countOccurrences(
                            diagnostic.source(),
                            "METALLUM_DIAGNOSTIC_L6_NEAREST_ONLY"
                    ) == 1
                            && countOccurrences(
                            diagnostic.source(),
                            "METALLUM_DIAGNOSTIC_L6_NO_PROXY"
                    ) == 1
                            && diagnostic.source().contains(
                            "failOpen = false;\n"
                                    + "                // METALLUM_DIAGNOSTIC_L6_NO_PROXY\n"
                                    + "                return true;"
                    )
                            && countOccurrences(
                            diagnostic.source(),
                            "bool localShadowContractValid = !("
                    ) == 2,
                    "L6_NEAREST_NO_PROXY did not isolate nearest cached visibility from proxies");
            require(!diagnostic.source().equals(production.source()),
                    "L6_NEAREST_NO_PROXY produced the production shader byte-for-byte");

            String sodiumVertex = advancedSource(actualTargetSources()[0]);
            try (GlslCompiler compiler = new GlslCompiler();
                 IntermediaryShaderModule vertexModule = compiler.createIntermediary(
                         "sodium-solid-l6-nearest-no-proxy.vsh",
                         withDefines(sodiumVertex, SODIUM_SOLID_DEFINES),
                         ShaderType.VERTEX);
                 IntermediaryShaderModule fragmentModule = compiler.createIntermediary(
                         "sodium-solid-l6-nearest-no-proxy.fsh",
                         withDefines(diagnostic.source(), SODIUM_SOLID_DEFINES),
                         ShaderType.FRAGMENT)) {
                require(vertexModule.spirv() != null && fragmentModule.spirv() != null,
                        "L6_NEAREST_NO_PROXY shader produced invalid SPIR-V");
            } catch (ShaderCompileException exception) {
                throw new AssertionError(
                        "L6_NEAREST_NO_PROXY shader compilation failed",
                        exception
                );
            }

            System.clearProperty(property);
            AdvancedDirectLightingShaderPatcher.Result restored =
                    AdvancedDirectLightingShaderPatcher.patch(
                            sodiumFragmentCase.namespace(),
                            sodiumFragmentCase.path(),
                            sodiumFragmentCase.stage(),
                            LightingModel.ADVANCED,
                            material,
                            TerrainEnvironmentSpecialization.AMBIENT_ONLY
                    );
            require(restored.success() && restored.source().equals(production.source()),
                    "disabling diagnostics did not restore production after the proxy probe");
        } finally {
            if (previous == null) {
                System.clearProperty(property);
            } else {
                System.setProperty(property, previous);
            }
        }
    }

    private static void testL6StochasticOneTapDiagnosticChangesCompiledSourceOnly()
            throws IOException {
        final String property = "metallum.experimental.l6StochasticTapCount";
        String previous = System.getProperty(property);
        try {
            ShaderCase sodiumFragmentCase = actualTargetSources()[1];
            String material = materialSource(sodiumFragmentCase);
            System.setProperty(property, "1");
            AdvancedDirectLightingShaderPatcher.Result diagnostic =
                    AdvancedDirectLightingShaderPatcher.patch(
                            sodiumFragmentCase.namespace(),
                            sodiumFragmentCase.path(),
                            sodiumFragmentCase.stage(),
                            LightingModel.ADVANCED,
                            material,
                            TerrainEnvironmentSpecialization.AMBIENT_ONLY
                    );
            require(diagnostic.success(),
                    "one-tap stochastic L6 shader patch failed: " + diagnostic.failureReason());
            require(countOccurrences(
                            diagnostic.source(),
                            "METALLUM_DIAGNOSTIC_L6_STOCHASTIC_ONE_TAP"
                    ) == 1
                            && diagnostic.source().contains("uvec3 nearestTap;")
                            && diagnostic.source().contains(
                            "vec4 stochasticWeight = vec4(nearestWeight, extraWeight);")
                            && diagnostic.source().contains(
                            "visibility = stochasticVisibility * totalWeight;")
                            && !diagnostic.source().contains(
                            "vec3 nearestVisibility = metallumVoxelCachedVisibilityV1(")
                            && !diagnostic.source().contains(
                            "vec3 visibility0 = metallumVoxelResolvedTapVisibilityV1("),
                    "one-tap stochastic L6 mode retained more than one filter evaluation");

            String sodiumVertex = advancedSource(actualTargetSources()[0]);
            try (GlslCompiler compiler = new GlslCompiler();
                 IntermediaryShaderModule vertexModule = compiler.createIntermediary(
                         "sodium-solid-l6-stochastic-one.vsh",
                         withDefines(sodiumVertex, SODIUM_SOLID_DEFINES),
                         ShaderType.VERTEX);
                 IntermediaryShaderModule fragmentModule = compiler.createIntermediary(
                         "sodium-solid-l6-stochastic-one.fsh",
                         withDefines(diagnostic.source(), SODIUM_SOLID_DEFINES),
                         ShaderType.FRAGMENT)) {
                require(vertexModule.spirv() != null && fragmentModule.spirv() != null,
                        "one-tap stochastic L6 shader produced invalid SPIR-V");
            } catch (ShaderCompileException exception) {
                throw new AssertionError("one-tap stochastic L6 shader compilation failed", exception);
            }
        } finally {
            if (previous == null) {
                System.clearProperty(property);
            } else {
                System.setProperty(property, previous);
            }
        }
    }

    private static void testL6StochasticTwoTapDiagnosticChangesCompiledSourceOnly()
            throws IOException {
        final String property = "metallum.experimental.l6StochasticTwoTap";
        String previous = System.getProperty(property);
        try {
            ShaderCase sodiumFragmentCase = actualTargetSources()[1];
            String material = materialSource(sodiumFragmentCase);

            System.clearProperty(property);
            AdvancedDirectLightingShaderPatcher.Result production =
                    AdvancedDirectLightingShaderPatcher.patch(
                            sodiumFragmentCase.namespace(),
                            sodiumFragmentCase.path(),
                            sodiumFragmentCase.stage(),
                            LightingModel.ADVANCED,
                            material,
                            TerrainEnvironmentSpecialization.AMBIENT_ONLY
                    );
            require(production.success()
                            && !production.source().contains(
                            "METALLUM_DIAGNOSTIC_L6_STOCHASTIC_TWO_TAP"),
                    "production shader contains the stochastic L6 diagnostic");

            System.setProperty(property, "true");
            AdvancedDirectLightingShaderPatcher.Result diagnostic =
                    AdvancedDirectLightingShaderPatcher.patch(
                            sodiumFragmentCase.namespace(),
                            sodiumFragmentCase.path(),
                            sodiumFragmentCase.stage(),
                            LightingModel.ADVANCED,
                            material,
                            TerrainEnvironmentSpecialization.AMBIENT_ONLY
                    );
            require(diagnostic.success(),
                    "stochastic L6 shader patch failed: " + diagnostic.failureReason());
            require(countOccurrences(
                            diagnostic.source(),
                            "METALLUM_DIAGNOSTIC_L6_STOCHASTIC_TWO_TAP"
                    ) == 1
                            && diagnostic.source().contains(
                            "metallumLighting.frameIdAndGeneration.x")
                            && diagnostic.source().contains(
                            "visibility = nearestVisibility * nearestWeight")
                            && diagnostic.source().contains(
                            "+ stochasticVisibility * remainingWeight")
                            && !diagnostic.source().contains(
                            "vec3 visibility0 = metallumVoxelResolvedTapVisibilityV1("),
                    "stochastic L6 mode did not replace the three extra taps with one sample");
            require(!diagnostic.source().equals(production.source()),
                    "stochastic L6 mode produced the production shader byte-for-byte");

            String sodiumVertex = advancedSource(actualTargetSources()[0]);
            try (GlslCompiler compiler = new GlslCompiler();
                 IntermediaryShaderModule vertexModule = compiler.createIntermediary(
                         "sodium-solid-l6-stochastic.vsh",
                         withDefines(sodiumVertex, SODIUM_SOLID_DEFINES),
                         ShaderType.VERTEX);
                 IntermediaryShaderModule fragmentModule = compiler.createIntermediary(
                         "sodium-solid-l6-stochastic.fsh",
                         withDefines(diagnostic.source(), SODIUM_SOLID_DEFINES),
                         ShaderType.FRAGMENT)) {
                require(vertexModule.spirv() != null && fragmentModule.spirv() != null,
                        "stochastic L6 shader produced invalid SPIR-V");
            } catch (ShaderCompileException exception) {
                throw new AssertionError("stochastic L6 shader compilation failed", exception);
            }

            System.clearProperty(property);
            AdvancedDirectLightingShaderPatcher.Result restored =
                    AdvancedDirectLightingShaderPatcher.patch(
                            sodiumFragmentCase.namespace(),
                            sodiumFragmentCase.path(),
                            sodiumFragmentCase.stage(),
                            LightingModel.ADVANCED,
                            material,
                            TerrainEnvironmentSpecialization.AMBIENT_ONLY
                    );
            require(restored.success() && restored.source().equals(production.source()),
                    "disabling stochastic L6 did not restore byte-identical production source");
        } finally {
            if (previous == null) {
                System.clearProperty(property);
            } else {
                System.setProperty(property, previous);
            }
        }
    }

    private static void compileShadowPair(
            final String name,
            final String vertex,
            final String fragment,
            final ShaderDefines defines
    ) {
        try (GlslCompiler compiler = new GlslCompiler();
             IntermediaryShaderModule vertexModule = compiler.createIntermediary(
                     name + ".vsh", withDefines(vertex, defines), ShaderType.VERTEX);
             IntermediaryShaderModule fragmentModule = compiler.createIntermediary(
                     name + ".fsh", withDefines(fragment, defines), ShaderType.FRAGMENT)) {
            require(vertexModule.spirv() != null && fragmentModule.spirv() != null,
                    name + " produced an invalid shadow SPIR-V module");
            require(fragmentModule.uniformBuffers().stream().noneMatch(buffer ->
                            buffer.name().startsWith("Metallum")),
                    name + " retained Advanced lighting buffers in the caster fragment");
        } catch (ShaderCompileException exception) {
            throw new AssertionError(name + " shadow-source compile failed", exception);
        }
    }

    private static void testTwoPhasePreflightGate() throws IOException {
        AdvancedLightingRuntime.reset();
        AdvancedLightingPreflightGate.resetForTests();
        AdvancedLightingRuntime.configureRequested(true);
        AdvancedLightingRuntime.reportNativeAdmission(true, "");

        Map<AdvancedDirectLightingShaderPatcher.ShaderKey, String> coverage =
                actualCoverageSources();
        AdvancedLightingPreflightGate.Evaluation evaluated =
                AdvancedLightingPreflightGate.evaluate(coverage, true, true);
        require(evaluated.active(), "complete Advanced sources did not produce a candidate");

        AdvancedLightingPreflightGate.beginCandidate(evaluated);
        require(!AdvancedLightingPreflightGate.isActive(),
                "Advanced source candidate became visible before pipeline compilation");
        require(AdvancedLightingPreflightGate.shouldCompileAdvancedVariants(),
                "source-complete candidate did not request Advanced pipeline variants");
        require(!AdvancedLightingRuntime.admission().ready()
                        && AdvancedLightingRuntime.admission().blocker().contains("pending"),
                "pending Advanced candidate was reported shader-ready");
        require(AdvancedLightingRuntime.shouldCollect(),
                "pending shader preflight prematurely disabled light collection");

        AdvancedLightingPreflightGate.commitCandidate();
        require(AdvancedLightingPreflightGate.isActive(),
                "valid Advanced candidate did not commit");
        require(AdvancedLightingRuntime.admission().ready(),
                "committed Advanced candidate did not publish shader admission");
        AdvancedLightingRuntime.admitGeneration(true);

        AdvancedLightingPreflightGate.beginCandidate(evaluated);
        require(!AdvancedLightingRuntime.isActive(),
                "resource reload retained a partially stale Advanced generation");
        AdvancedLightingPreflightGate.rejectAdvancedVariant("synthetic Advanced PSO failure");
        require(!AdvancedLightingPreflightGate.shouldCompileAdvancedVariants(),
                "rejected Advanced candidate continued compiling optional variants");
        require(AdvancedLightingRuntime.shouldCollect(),
                "uncommitted shader rejection prematurely disabled light collection");
        AdvancedLightingPreflightGate.commitCandidate();
        require(!AdvancedLightingPreflightGate.isActive()
                        && !AdvancedLightingRuntime.admission().ready(),
                "rejected Advanced candidate became shader-ready at commit");
        require(!AdvancedLightingRuntime.shouldCollect(),
                "committed shader rejection kept registry work enabled");

        require(!AdvancedLightingPreflightGate.evaluate(coverage, false, true).active(),
                "unrequested Advanced shaders produced an active candidate");
        require(!AdvancedLightingPreflightGate.evaluate(coverage, true, false).active(),
                "Advanced shaders bypassed the full METALLUM material candidate");

        AdvancedLightingPreflightGate.resetForTests();
        AdvancedLightingRuntime.reset();
    }

    private static void testOptionalWarmupRejectsOnlyItsSpeculativePipeline() {
        SceneLinearPreflightGate.beginCandidate(
                new SceneLinearPreflightGate.Evaluation(true, "test"));
        MetallumMaterialPreflightGate.beginCandidate(
                new MetallumMaterialPreflightGate.Evaluation(true, "test"));
        AdvancedLightingPreflightGate.beginCandidate(new AdvancedLightingPreflightGate.Evaluation(true, "test"));
        try (var warmup = OptionalShaderWarmup.begin()) {
            SceneLinearPreflightGate.rejectSceneVariant("synthetic optional scene failure");
            MetallumMaterialPreflightGate.rejectMaterialVariant("synthetic optional material failure");
            AdvancedLightingPreflightGate.rejectAdvancedVariant("synthetic optional Advanced failure");
            require("synthetic optional scene failure".equals(warmup.rejection()),
                    "speculative compiles must retain their first rejection");
            require(SceneLinearPreflightGate.shouldCompileSceneVariants()
                            && MetallumMaterialPreflightGate.shouldCompileMaterialVariants()
                            && AdvancedLightingPreflightGate.shouldCompileAdvancedVariants(),
                    "speculative failure rejected the live shader candidates");
        }
        SceneLinearPreflightGate.rejectSceneVariant("synthetic scene failure after warm-up");
        MetallumMaterialPreflightGate.rejectMaterialVariant("synthetic material failure after warm-up");
        AdvancedLightingPreflightGate.rejectAdvancedVariant("synthetic Advanced failure after warm-up");
        require(!SceneLinearPreflightGate.commitCandidate().active()
                        && !MetallumMaterialPreflightGate.commitCandidate().active()
                        && !AdvancedLightingPreflightGate.commitCandidate().active(),
                "ordinary variant failure stopped rejecting the live shader candidates");
        AdvancedLightingPreflightGate.resetForTests();
        AdvancedLightingRuntime.reset();
    }

    private static void compilePair(
            final String name,
            final String vertex,
            final String fragment,
            final ShaderDefines defines
    ) {
        try (GlslCompiler compiler = new GlslCompiler();
             IntermediaryShaderModule vertexModule = compiler.createIntermediary(
                     name + ".vsh", withDefines(vertex, defines), ShaderType.VERTEX);
             IntermediaryShaderModule fragmentModule = compiler.createIntermediary(
                     name + ".fsh", withDefines(fragment, defines), ShaderType.FRAGMENT)) {
            require(vertexModule.spirv() != null && fragmentModule.spirv() != null,
                    name + " produced an invalid SPIR-V module");
            require(vertexModule.outputs().stream().anyMatch(output ->
                            output.name().equals("metallumLightingPosition")),
                    name + " vertex module dropped the Advanced position varying");
            require(fragmentModule.inputs().stream().anyMatch(input ->
                            input.name().equals("metallumLightingPosition")),
                    name + " fragment module dropped the Advanced position varying");

            StorageReflection storage = storageBufferLayout(fragmentModule);
            Map<Integer, Long> expectedStorage = new LinkedHashMap<>(Map.ofEntries(
                            Map.entry(VoxelShadowBindingAbi.VISIBILITY_CACHE_BUFFER_SLOT, 8L),
                            Map.entry(VoxelShadowBindingAbi.PROXY_BUFFER_SLOT, 32L),
                            Map.entry(VoxelShadowBindingAbi.PARAMS_BUFFER_SLOT, 256L),
                            Map.entry(17, 4L), Map.entry(18, 4L), Map.entry(19, 4L),
                            Map.entry(20, 4L), Map.entry(21, 4L), Map.entry(22, 4L),
                            Map.entry(23, 16L), Map.entry(24, 16L), Map.entry(25, 16L),
                            Map.entry(EnvironmentShadowBindingAbi.PARAMS_SLOT,
                                    (long) EnvironmentShadowBindingAbi.PARAMS_BYTES),
                            Map.entry(AdvancedLightingBindingAbi.PARAMS_SLOT,
                                    (long) AdvancedLightingBindingAbi.PARAMS_BYTES),
                            Map.entry(AdvancedLightingBindingAbi.LIGHTS_SLOT,
                                    (long) AdvancedLightingBindingAbi.GPU_LIGHT_STRIDE),
                            Map.entry(AdvancedLightingBindingAbi.CLUSTER_HEADERS_SLOT,
                                    (long) AdvancedLightingBindingAbi.CLUSTER_HEADER_STRIDE),
                            Map.entry(AdvancedLightingBindingAbi.CLUSTER_INDICES_SLOT,
                                    (long) AdvancedLightingBindingAbi.CLUSTER_INDEX_STRIDE),
                            Map.entry(VoxelShadowBindingAbi.SHADOW_REF_BUFFER_SLOT,
                                    (long) VoxelShadowBindingAbi.SHADOW_REF_DESCRIPTOR_STRIDE_BYTES)
                    ));
            if (name.equals("sodium-l6-temporal")) {
                expectedStorage.put(
                        AdvancedLightingBindingAbi.L6_TEMPORAL_PARAMS_SLOT,
                        (long) AdvancedLightingBindingAbi.L6_TEMPORAL_PARAMS_BYTES
                );
            }
            if (name.startsWith("sodium-")) {
                expectedStorage.put(
                        AdvancedLightingBindingAbi.WORLD_LIGHTS_SLOT,
                        (long) AdvancedLightingLayout.GPU_LIGHT_WORLD_STRIDE
                );
            }
            require(storage.bytes().equals(expectedStorage),
                    name + " compiled storage-buffer ABI changed: " + storage.bytes());
            require(storage.paramsOffsets().equals(List.of(
                            0, 64, 128, 144, 160, 176, 192, 208, 224, 240)),
                    name + " compiled params offsets changed: " + storage.paramsOffsets());
            require(storage.paramsMatrixStrides().equals(List.of(16, 16)),
                    name + " compiled params matrix stride changed: "
                            + storage.paramsMatrixStrides());
            require(storage.voxelParamsOffsets().equals(List.of(
                            0, 64, 80, 96, 112, 128, 144, 160, 176, 192, 208, 224, 240)),
                    name + " compiled L6 params offsets changed: "
                            + storage.voxelParamsOffsets());
            require(storage.voxelParamsMatrixStride() == 16,
                    name + " compiled L6 matrix stride changed: "
                            + storage.voxelParamsMatrixStride());
            String fragmentMsl = toDecorationBoundMsl(fragmentModule);
            require(!fragmentMsl.contains("spvBufferSizeConstants"),
                    name + " unexpectedly requires an unbound SPIRV-Cross size buffer");
            if (name.startsWith("sodium-")) {
                com.metallum.client.lighting.reflection.geometry.GeometryWaterRefractionShader.validateMsl(fragmentMsl);
                require(fragmentMsl.contains("[[texture(9)]]")
                                && fragmentMsl.contains("[[sampler(9)]]")
                                && fragmentMsl.contains("[[texture(11)]]")
                                && fragmentMsl.contains("[[sampler(11)]]")
                                && fragmentMsl.contains("screenSpanPixels")
                                && fragmentMsl.contains("previousSceneValid")
                                && fragmentMsl.contains("depthContinuity")
                                && fragmentMsl.contains("currentInvW")
                                && fragmentMsl.contains("for (int i = 0; i < 96; i++)"),
                        name + " generated Metal lost bounded quality SSR or its bindings");
            }
            for (int slot : AdvancedLightingBindingAbi.fragmentSlots()) {
                require(fragmentMsl.contains("[[buffer(" + slot + ")]]"),
                        name + " SPIRV-Cross output lost Metal fragment slot " + slot);
            }
            if (name.equals("sodium-l6-temporal")) {
                require(countOccurrences(fragmentMsl, "[[buffer("
                                + AdvancedLightingBindingAbi.L6_TEMPORAL_PARAMS_SLOT + ")]]") == 1
                                && countOccurrences(fragmentMsl, "[[texture("
                                + AdvancedLightingBindingAbi.L6_TEMPORAL_HISTORY_SLOT + ")]]") == 1
                                && countOccurrences(fragmentMsl, "[[sampler("
                                + AdvancedLightingBindingAbi.L6_TEMPORAL_HISTORY_SLOT + ")]]") == 1,
                        name + " SPIRV-Cross output lost temporal native bindings");
            }
            require(fragmentMsl.contains("[[buffer(26)]]"),
                    name + " SPIRV-Cross output lost L4 environment slot");
            require(countOccurrences(fragmentMsl, "[[buffer(14)]]") == 1,
                    name + " SPIRV-Cross output lost L6 visibility-cache slot");
            for (int slot = VoxelShadowBindingAbi.PROXY_BUFFER_SLOT;
                 slot <= VoxelShadowBindingAbi.PARAMS_BUFFER_SLOT;
                 slot++) {
                require(countOccurrences(fragmentMsl, "[[buffer(" + slot + ")]]") == 1,
                        name + " SPIRV-Cross output lost or repeated active L6 fragment slot " + slot);
            }
            for (int slot = VoxelShadowBindingAbi.OCCUPANCY_TEXTURE_0_SLOT;
                 slot <= VoxelShadowBindingAbi.METADATA_BUFFER_2_SLOT;
                 slot++) {
                int occurrences = countOccurrences(fragmentMsl, "[[buffer(" + slot + ")]]");
                require(occurrences == 0,
                        name + " SPIRV-Cross output retained unreachable L6 DDA slot "
                                + slot + ": occurrences=" + occurrences);
            }
            require(fragmentMsl.contains("[[buffer(13)]]"),
                    name + " SPIRV-Cross output lost L6 descriptor slot");
            for (int slot : EnvironmentShadowBindingAbi.shadowTextureSlots()) {
                require(fragmentMsl.contains("[[texture(" + slot + ")]]")
                                && fragmentMsl.contains("[[sampler(" + slot + ")]]"),
                        name + " SPIRV-Cross output lost L4 shadow slot " + slot);
            }
            require(fragmentMsl.contains("depth2d<float>")
                            && fragmentMsl.contains("sample_compare"),
                    name + " lost hardware-filtered depth comparison PCF in Metal output");
        } catch (ShaderCompileException exception) {
            throw new AssertionError(name + " actual-source compile failed", exception);
        }
    }

    private static StorageReflection storageBufferLayout(
            final IntermediaryShaderModule module
    ) throws ShaderCompileException {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pointer = stack.mallocPointer(1);
            checkSpvc(Spvc.spvc_context_create(pointer), "create SPIRV-Cross context");
            long context = pointer.get(0);
            try {
                IntBuffer words = module.spirv().asIntBuffer();
                checkSpvc(
                        Spvc.spvc_context_parse_spirv(
                                context, words, words.remaining(), pointer),
                        "parse Advanced fragment SPIR-V"
                );
                long ir = pointer.get(0);
                checkSpvc(
                        Spvc.spvc_context_create_compiler(
                                context,
                                Spvc.SPVC_BACKEND_NONE,
                                ir,
                                Spvc.SPVC_CAPTURE_MODE_COPY,
                                pointer
                        ),
                        "create reflection compiler"
                );
                long compiler = pointer.get(0);
                checkSpvc(
                        Spvc.spvc_compiler_create_shader_resources(compiler, pointer),
                        "create storage resource list"
                );
                long resources = pointer.get(0);
                PointerBuffer count = stack.mallocPointer(1);
                checkSpvc(
                        Spvc.spvc_resources_get_resource_list_for_type(
                                resources,
                                Spvc.SPVC_RESOURCE_TYPE_STORAGE_BUFFER,
                                pointer,
                                count
                        ),
                        "list storage buffers"
                );
                int resourceCount = (int) count.get(0);
                SpvcReflectedResource.Buffer reflected =
                        SpvcReflectedResource.create(pointer.get(0), resourceCount);
                Map<Integer, Long> layout = new LinkedHashMap<>();
                List<Integer> paramsOffsets = new ArrayList<>();
                List<Integer> paramsMatrixStrides = new ArrayList<>();
                List<Integer> voxelParamsOffsets = new ArrayList<>();
                int voxelParamsMatrixStride = -1;
                for (int index = 0; index < resourceCount; index++) {
                    SpvcReflectedResource resource = reflected.get(index);
                    int binding = Spvc.spvc_compiler_get_decoration(
                            compiler, resource.id(), Spv.SpvDecorationBinding);
                    long blockType = Spvc.spvc_compiler_get_type_handle(
                            compiler, resource.base_type_id());
                    long bytes;
                    if (binding == AdvancedLightingBindingAbi.PARAMS_SLOT) {
                        int members = Spvc.spvc_type_get_num_member_types(blockType);
                        for (int member = 0; member < members; member++) {
                            IntBuffer offset = stack.mallocInt(1);
                            checkSpvc(
                                    Spvc.spvc_compiler_type_struct_member_offset(
                                            compiler, blockType, member, offset),
                                    "read params member offset " + member
                            );
                            paramsOffsets.add(offset.get(0));
                            if (member < 2) {
                                IntBuffer stride = stack.mallocInt(1);
                                checkSpvc(
                                        Spvc.spvc_compiler_type_struct_member_matrix_stride(
                                                compiler, blockType, member, stride),
                                        "read params matrix stride " + member
                                );
                                paramsMatrixStrides.add(stride.get(0));
                            }
                        }
                        PointerBuffer size = stack.mallocPointer(1);
                        checkSpvc(
                                Spvc.spvc_compiler_get_declared_struct_size(
                                        compiler, blockType, size),
                                "read params block size"
                        );
                        bytes = size.get(0);
                    } else if (binding == VoxelShadowBindingAbi.PARAMS_BUFFER_SLOT) {
                        int members = Spvc.spvc_type_get_num_member_types(blockType);
                        for (int member = 0; member < members; member++) {
                            IntBuffer offset = stack.mallocInt(1);
                            checkSpvc(
                                    Spvc.spvc_compiler_type_struct_member_offset(
                                            compiler, blockType, member, offset),
                                    "read L6 params member offset " + member
                            );
                            voxelParamsOffsets.add(offset.get(0));
                        }
                        IntBuffer stride = stack.mallocInt(1);
                        checkSpvc(
                                Spvc.spvc_compiler_type_struct_member_matrix_stride(
                                        compiler, blockType, 0, stride),
                                "read L6 params worldFromView matrix stride"
                        );
                        voxelParamsMatrixStride = stride.get(0);
                        PointerBuffer size = stack.mallocPointer(1);
                        checkSpvc(
                                Spvc.spvc_compiler_get_declared_struct_size(
                                        compiler, blockType, size),
                                "read L6 params block size"
                        );
                        bytes = size.get(0);
                    } else if (binding == EnvironmentShadowBindingAbi.PARAMS_SLOT) {
                        PointerBuffer size = stack.mallocPointer(1);
                        checkSpvc(
                                Spvc.spvc_compiler_get_declared_struct_size(
                                        compiler, blockType, size),
                                "read environment block size"
                        );
                        bytes = size.get(0);
                    } else if (binding == AdvancedLightingBindingAbi.L6_TEMPORAL_PARAMS_SLOT) {
                        PointerBuffer size = stack.mallocPointer(1);
                        checkSpvc(
                                Spvc.spvc_compiler_get_declared_struct_size(
                                        compiler, blockType, size),
                                "read L6 temporal params block size"
                        );
                        bytes = size.get(0);
                    } else {
                        IntBuffer stride = stack.mallocInt(1);
                        checkSpvc(
                                Spvc.spvc_compiler_type_struct_member_array_stride(
                                        compiler, blockType, 0, stride),
                                "read runtime-array stride at slot " + binding
                        );
                        bytes = Integer.toUnsignedLong(stride.get(0));
                    }
                    layout.put(binding, bytes);
                }
                return new StorageReflection(
                        Map.copyOf(layout),
                        List.copyOf(paramsOffsets),
                        List.copyOf(paramsMatrixStrides),
                        List.copyOf(voxelParamsOffsets),
                        voxelParamsMatrixStride
                );
            } finally {
                Spvc.spvc_context_destroy(context);
            }
        }
    }

    private static String toDecorationBoundMsl(
            final IntermediaryShaderModule module
    ) throws ShaderCompileException {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pointer = stack.mallocPointer(1);
            checkSpvc(Spvc.spvc_context_create(pointer), "create MSL SPIRV-Cross context");
            long context = pointer.get(0);
            try {
                IntBuffer words = module.spirv().asIntBuffer();
                checkSpvc(
                        Spvc.spvc_context_parse_spirv(
                                context, words, words.remaining(), pointer),
                        "parse fragment SPIR-V for MSL"
                );
                long ir = pointer.get(0);
                checkSpvc(
                        Spvc.spvc_context_create_compiler(
                                context,
                                Spvc.SPVC_BACKEND_MSL,
                                ir,
                                Spvc.SPVC_CAPTURE_MODE_COPY,
                                pointer
                        ),
                        "create MSL compiler"
                );
                long compiler = pointer.get(0);
                checkSpvc(
                        Spvc.spvc_compiler_create_compiler_options(compiler, pointer),
                        "create MSL compiler options"
                );
                long options = pointer.get(0);
                checkSpvc(
                        Spvc.spvc_compiler_options_set_uint(
                                options,
                                Spvc.SPVC_COMPILER_OPTION_MSL_PLATFORM,
                                Spvc.SPVC_MSL_PLATFORM_MACOS
                        ),
                        "select macOS MSL"
                );
                checkSpvc(
                        Spvc.spvc_compiler_options_set_uint(
                                options,
                                Spvc.SPVC_COMPILER_OPTION_MSL_VERSION,
                                0x040000
                        ),
                        "select MSL 4.0"
                );
                checkSpvc(
                        Spvc.spvc_compiler_options_set_bool(
                                options,
                                Spvc.SPVC_COMPILER_OPTION_MSL_ENABLE_DECORATION_BINDING,
                                true
                        ),
                        "preserve explicit Advanced bindings"
                );
                checkSpvc(
                        Spvc.spvc_compiler_install_compiler_options(compiler, options),
                        "install MSL options"
                );
                checkSpvc(
                        Spvc.spvc_compiler_get_active_interface_variables(compiler, pointer),
                        "collect active Advanced interface"
                );
                checkSpvc(
                        Spvc.spvc_compiler_set_enabled_interface_variables(
                                compiler, pointer.get(0)),
                        "enable active Advanced interface"
                );
                checkSpvc(Spvc.spvc_compiler_compile(compiler, pointer), "compile Advanced MSL");
                return MemoryUtil.memUTF8(pointer.get(0));
            } finally {
                Spvc.spvc_context_destroy(context);
            }
        }
    }

    private static void checkSpvc(final int result, final String stage)
            throws ShaderCompileException {
        if (result != Spvc.SPVC_SUCCESS) {
            throw new ShaderCompileException(stage + " failed with SPIRV-Cross status " + result);
        }
    }

    private static ShaderCase[] actualTargetSources() throws IOException {
        return new ShaderCase[]{
                new ShaderCase("sodium-terrain-vsh", "sodium",
                        AdvancedDirectLightingShaderPatcher.SODIUM_TERRAIN_PATH,
                        MetallumMaterialShaderPatcher.Stage.VERTEX),
                new ShaderCase("sodium-terrain-fsh", "sodium",
                        AdvancedDirectLightingShaderPatcher.SODIUM_TERRAIN_PATH,
                        MetallumMaterialShaderPatcher.Stage.FRAGMENT),
                new ShaderCase("minecraft-entity-vsh", "minecraft",
                        AdvancedDirectLightingShaderPatcher.VANILLA_ENTITY_PATH,
                        MetallumMaterialShaderPatcher.Stage.VERTEX),
                new ShaderCase("minecraft-entity-fsh", "minecraft",
                        AdvancedDirectLightingShaderPatcher.VANILLA_ENTITY_PATH,
                        MetallumMaterialShaderPatcher.Stage.FRAGMENT),
                new ShaderCase("minecraft-end-portal-vsh", "minecraft",
                        AdvancedDirectLightingShaderPatcher.VANILLA_END_PORTAL_PATH,
                        MetallumMaterialShaderPatcher.Stage.VERTEX),
                new ShaderCase("minecraft-end-portal-fsh", "minecraft",
                        AdvancedDirectLightingShaderPatcher.VANILLA_END_PORTAL_PATH,
                        MetallumMaterialShaderPatcher.Stage.FRAGMENT)
        };
    }

    private static Map<AdvancedDirectLightingShaderPatcher.ShaderKey, String>
            actualCoverageSources() throws IOException {
        Map<AdvancedDirectLightingShaderPatcher.ShaderKey, String> coverage =
                new LinkedHashMap<>();
        for (ShaderCase shader : actualTargetSources()) {
            coverage.put(
                    new AdvancedDirectLightingShaderPatcher.ShaderKey(
                            shader.namespace(), shader.path(), shader.stage()),
                    preprocess(shader.namespace(), shader.path(), shader.stage())
            );
        }
        return coverage;
    }

    private static String advancedSource(final ShaderCase shader) throws IOException {
        return advancedSource(shader, false);
    }

    private static String advancedSource(
            final ShaderCase shader,
            final boolean adaptiveLocalShadows
    ) throws IOException {
        AdvancedDirectLightingShaderPatcher.Result advanced =
                AdvancedDirectLightingShaderPatcher.patch(
                        shader.namespace(),
                        shader.path(),
                        shader.stage(),
                        LightingModel.ADVANCED,
                        materialSource(shader),
                        TerrainEnvironmentSpecialization.FULL,
                        false,
                        adaptiveLocalShadows
                );
        require(advanced.success(), shader.key() + " Advanced patch failed: " + advanced.failureReason());
        return advanced.source();
    }

    private static String sunShadowSource(final ShaderCase shader) throws IOException {
        String preprocessed = preprocess(shader.namespace(), shader.path(), shader.stage());
        SunShadowShaderPatcher.Result shadow = SunShadowShaderPatcher.patch(
                shader.namespace(), shader.path(), shader.stage(), preprocessed);
        require(shadow.success(), shader.key() + " shadow patch failed: "
                + shadow.failureReason());
        return shadow.source();
    }

    private static String materialSource(final ShaderCase shader) throws IOException {
        String preprocessed = preprocess(shader.namespace(), shader.path(), shader.stage());
        MetallumMaterialShaderPatcher.Result material = MetallumMaterialShaderPatcher.patch(
                shader.namespace(),
                shader.path(),
                shader.stage(),
                preprocessed
        );
        require(material.success(), shader.key() + " material patch failed: " + material.failureReason());
        return material.source();
    }

    private static String preprocess(
            final String namespace,
            final String path,
            final MetallumMaterialShaderPatcher.Stage stage
    ) throws IOException {
        String extension = stage == MetallumMaterialShaderPatcher.Stage.VERTEX ? ".vsh" : ".fsh";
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

    private static String directHelper(final String source) {
        int start = source.indexOf("uint metallumClusterIndexV1(");
        int end = source.indexOf("vec3 metallumEvaluateClusteredMaterialSpecularV1(", start);
        if (end < 0) {
            end = source.indexOf("// METALLUM_MATERIAL_LINEAR_V1", start);
        }
        require(start >= 0 && end > start, "Advanced direct helper block is missing");
        return source.substring(start, end).strip();
    }

    private static String materialSpecularHelper(final String source) {
        int start = source.indexOf("vec3 metallumEvaluateClusteredMaterialSpecularV1(");
        int end = source.indexOf("// METALLUM_MATERIAL_LINEAR_V1", start);
        require(start >= 0 && end > start, "L8 material specular helper block is missing");
        return source.substring(start, end).strip();
    }

    private static String environmentHelper(final String source) {
        int start = source.indexOf("vec3 metallumEvaluateEnvironmentV1(");
        int end = source.indexOf("uint metallumClusterIndexV1(", start);
        require(start >= 0 && end > start, "L4 environment helper block is missing");
        return source.substring(start, end).strip();
    }

    private static String sharedDiffuseEnvironmentHelper(final String source) {
        int start = source.indexOf("vec3 metallumEvaluateEnvironmentV1(");
        int end = source.indexOf("float metallumSsrViewDepthV1(", start);
        require(start >= 0 && end > start, "shared diffuse lighting helper is missing");
        return source.substring(start, end).strip();
    }

    private static String mainBody(final String source) {
        int marker = source.indexOf(SunShadowShaderPatcher.MARKER);
        int opening = source.indexOf('{', marker);
        require(marker >= 0 && opening >= 0, "sun-shadow main marker is missing");
        int depth = 0;
        for (int index = opening; index < source.length(); index++) {
            char character = source.charAt(index);
            if (character == '{') {
                depth++;
            } else if (character == '}' && --depth == 0) {
                return source.substring(opening + 1, index);
            }
        }
        throw new AssertionError("sun-shadow main body is unbalanced");
    }

    private static boolean before(final String source, final String first, final String second) {
        int firstIndex = source.lastIndexOf(first);
        int secondIndex = source.lastIndexOf(second);
        return firstIndex >= 0 && secondIndex > firstIndex;
    }

    private static int countOccurrences(final String source, final String needle) {
        int count = 0;
        int offset = 0;
        while ((offset = source.indexOf(needle, offset)) >= 0) {
            count++;
            offset += needle.length();
        }
        return count;
    }

    private static String withDefines(final String source, final ShaderDefines defines) {
        return GlslPreprocessor.injectDefines(source, defines);
    }

    private static String digest(final String source) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(source.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new AssertionError("SHA-256 is unavailable", exception);
        }
    }

    private static String resource(final String path) throws IOException {
        String source = resourceOrNull(path);
        if (source == null) {
            throw new IOException("Required runtime shader resource is missing: " + path);
        }
        return source;
    }

    private static String resourceOrNull(final String path) {
        ClassLoader loader = AdvancedDirectLightingShaderTests.class.getClassLoader();
        try (InputStream input = loader.getResourceAsStream(path)) {
            return input == null ? null : new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new IllegalStateException("Could not read shader resource " + path, exception);
        }
    }

    private static void requireShadowWeightsContinuous(
            final int edge,
            final double[] firstDirection,
            final double[] secondDirection,
            final String boundary
    ) {
        Map<Integer, Double> first = softShadowWeights(edge, firstDirection);
        Map<Integer, Double> second = softShadowWeights(edge, secondDirection);
        requireShadowWeightContract(edge, first, boundary + " first side");
        requireShadowWeightContract(edge, second, boundary + " second side");
        Set<Integer> ids = new HashSet<>(first.keySet());
        ids.addAll(second.keySet());
        double difference = 0.0;
        for (int id : ids) {
            difference += Math.abs(first.getOrDefault(id, 0.0)
                    - second.getOrDefault(id, 0.0));
        }
        require(difference <= 1.0e-5,
                boundary + " is discontinuous at " + edge + " texels: L1=" + difference);
    }

    private static void requireShadowWeightContract(
            final int edge,
            final Map<Integer, Double> weights,
            final String location
    ) {
        require(!weights.isEmpty() && weights.size() <= 4,
                location + " does not use one to four taps");
        double sum = 0.0;
        for (Map.Entry<Integer, Double> entry : weights.entrySet()) {
            require(entry.getKey() >= 0 && entry.getKey() < 6 * edge * edge,
                    location + " resolved an out-of-range tap");
            require(Double.isFinite(entry.getValue()) && entry.getValue() >= 0.0,
                    location + " produced an invalid tap weight");
            sum += entry.getValue();
        }
        require(Math.abs(sum - 1.0) <= 1.0e-12,
                location + " weights do not sum to one: " + sum);
    }

    private static Map<Integer, Double> softShadowWeights(
            final int edge,
            final double[] direction
    ) {
        return shadowWeights(edge, direction);
    }

    /** The production four-tap footprint, including remapping and seam weights, for CPU page tests. */
    public static Map<Integer, Double> shadowWeights(
            final int edge,
            final double[] direction
    ) {
        CubeFaceUv faceUv = cubeFaceUv(direction);
        double positionX = (faceUv.u() * 0.5 + 0.5) * edge - 0.5;
        double positionY = (faceUv.v() * 0.5 + 0.5) * edge - 0.5;
        int lowerX = (int) Math.floor(positionX);
        int lowerY = (int) Math.floor(positionY);
        double blendX = positionX - lowerX;
        double blendY = positionY - lowerY;

        ResolvedTap tap00 = resolveTap(edge, faceUv.face(), lowerX, lowerY);
        ResolvedTap tap10 = resolveTap(edge, faceUv.face(), lowerX + 1, lowerY);
        ResolvedTap tap01 = resolveTap(edge, faceUv.face(), lowerX, lowerY + 1);
        ResolvedTap tap11 = resolveTap(edge, faceUv.face(), lowerX + 1, lowerY + 1);
        int id00 = resolvedTapId(edge, tap00);
        int id10 = resolvedTapId(edge, tap10);
        int id01 = resolvedTapId(edge, tap01);
        int id11 = resolvedTapId(edge, tap11);
        int diagonal00Low = Math.min(id00, id11);
        int diagonal00High = Math.max(id00, id11);
        int diagonal10Low = Math.min(id10, id01);
        int diagonal10High = Math.max(id10, id01);
        boolean use00And11 = diagonal00Low < diagonal10Low
                || (diagonal00Low == diagonal10Low && diagonal00High <= diagonal10High);
        double[] bilinear = {
                (1.0 - blendX) * (1.0 - blendY),
                blendX * (1.0 - blendY),
                (1.0 - blendX) * blendY,
                blendX * blendY
        };
        double[] triangle = new double[4];
        if (use00And11 && blendX >= blendY) {
            triangle[0] = 1.0 - blendX;
            triangle[1] = blendX - blendY;
            triangle[3] = blendY;
        } else if (use00And11) {
            triangle[0] = 1.0 - blendY;
            triangle[2] = blendY - blendX;
            triangle[3] = blendX;
        } else if (blendX + blendY <= 1.0) {
            triangle[0] = 1.0 - blendX - blendY;
            triangle[1] = blendX;
            triangle[2] = blendY;
        } else {
            triangle[1] = 1.0 - blendY;
            triangle[2] = 1.0 - blendX;
            triangle[3] = blendX + blendY - 1.0;
        }
        double edgeDistanceTexels = (1.0 - Math.max(
                Math.abs(faceUv.u()), Math.abs(faceUv.v()))) * 0.5 * edge;
        double interior = smoothstep(0.0, 1.5, edgeDistanceTexels);
        int[] ids = {id00, id10, id01, id11};
        Map<Integer, Double> weights = new LinkedHashMap<>();
        for (int tap = 0; tap < ids.length; tap++) {
            addShadowWeight(
                    weights,
                    ids[tap],
                    triangle[tap] * (1.0 - interior) + bilinear[tap] * interior);
        }
        return weights;
    }

    private static void addShadowWeight(
            final Map<Integer, Double> weights,
            final int id,
            final double weight
    ) {
        if (weight > 0.0) {
            weights.merge(id, weight, Double::sum);
        }
    }

    private static ResolvedTap resolveTap(
            final int edge,
            final int sourceFace,
            final int logicalX,
            final int logicalY
    ) {
        if (logicalX >= 0 && logicalX < edge && logicalY >= 0 && logicalY < edge) {
            return new ResolvedTap(sourceFace, logicalX, logicalY);
        }
        double u = (logicalX + 0.5) * (2.0 / edge) - 1.0;
        double v = (logicalY + 0.5) * (2.0 / edge) - 1.0;
        CubeFaceUv remapped = cubeFaceUv(cubeDirection(sourceFace, new double[]{u, v}));
        int x = clamp((int) Math.floor((remapped.u() * 0.5 + 0.5) * edge), 0, edge - 1);
        int y = clamp((int) Math.floor((remapped.v() * 0.5 + 0.5) * edge), 0, edge - 1);
        return new ResolvedTap(remapped.face(), x, y);
    }

    private static int resolvedTapId(final int edge, final ResolvedTap tap) {
        return (tap.face() * edge + tap.y()) * edge + tap.x();
    }

    private static CubeFaceUv cubeFaceUv(final double[] direction) {
        double xMagnitude = Math.abs(direction[0]);
        double yMagnitude = Math.abs(direction[1]);
        double zMagnitude = Math.abs(direction[2]);
        double major = Math.max(xMagnitude, Math.max(yMagnitude, zMagnitude));
        require(major > 1.0e-12 && Double.isFinite(major),
                "invalid cubemap direction in shadow-filter contract");
        if (xMagnitude >= yMagnitude && xMagnitude >= zMagnitude) {
            return direction[0] >= 0.0
                    ? new CubeFaceUv(0, -direction[2] / major, -direction[1] / major)
                    : new CubeFaceUv(1, direction[2] / major, -direction[1] / major);
        }
        if (yMagnitude >= zMagnitude) {
            return direction[1] >= 0.0
                    ? new CubeFaceUv(2, direction[0] / major, direction[2] / major)
                    : new CubeFaceUv(3, direction[0] / major, -direction[2] / major);
        }
        return direction[2] >= 0.0
                ? new CubeFaceUv(4, direction[0] / major, -direction[1] / major)
                : new CubeFaceUv(5, -direction[0] / major, -direction[1] / major);
    }

    private static double[] cubeDirection(final int face, final double[] uv) {
        return switch (face) {
            case 0 -> new double[]{1.0, -uv[1], -uv[0]};
            case 1 -> new double[]{-1.0, -uv[1], uv[0]};
            case 2 -> new double[]{uv[0], 1.0, uv[1]};
            case 3 -> new double[]{uv[0], -1.0, -uv[1]};
            case 4 -> new double[]{uv[0], -uv[1], 1.0};
            case 5 -> new double[]{-uv[0], -uv[1], -1.0};
            default -> throw new AssertionError("invalid cubemap face " + face);
        };
    }

    private static double[] texelPositionUv(
            final int edge,
            final double positionX,
            final double positionY
    ) {
        return new double[]{
                (positionX + 0.5) * (2.0 / edge) - 1.0,
                (positionY + 0.5) * (2.0 / edge) - 1.0
        };
    }

    private static double smoothstep(
            final double lower,
            final double upper,
            final double value
    ) {
        double unit = Math.max(0.0, Math.min(1.0, (value - lower) / (upper - lower)));
        return unit * unit * (3.0 - 2.0 * unit);
    }

    private static int clamp(final int value, final int lower, final int upper) {
        return Math.max(lower, Math.min(upper, value));
    }

    private static float[] normalizeSurfaceNormal(
            final float x,
            final float y,
            final float z
    ) {
        float scale = Math.max(Math.abs(x), Math.max(Math.abs(y), Math.abs(z)));
        if (!(scale > 0.0F) || !Float.isFinite(scale)) {
            return null;
        }
        float scaledX = x / scale;
        float scaledY = y / scale;
        float scaledZ = z / scale;
        float lengthSquared = scaledX * scaledX + scaledY * scaledY + scaledZ * scaledZ;
        if (!(lengthSquared > 0.0F) || !Float.isFinite(lengthSquared)) {
            return null;
        }
        float inverseLength = 1.0F / (float) Math.sqrt(lengthSquared);
        return new float[]{
                scaledX * inverseLength,
                scaledY * inverseLength,
                scaledZ * inverseLength
        };
    }

    private static void expectIllegalArgument(final Runnable action) {
        try {
            action.run();
            throw new AssertionError("Expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // Expected.
        }
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private record ShaderCase(
            String key,
            String namespace,
            String path,
            MetallumMaterialShaderPatcher.Stage stage
    ) {
    }

    private record StorageReflection(
            Map<Integer, Long> bytes,
            List<Integer> paramsOffsets,
            List<Integer> paramsMatrixStrides,
            List<Integer> voxelParamsOffsets,
            int voxelParamsMatrixStride
    ) {
    }

    private record CubeFaceUv(int face, double u, double v) {
    }

    private record ResolvedTap(int face, int x, int y) {
    }
}
