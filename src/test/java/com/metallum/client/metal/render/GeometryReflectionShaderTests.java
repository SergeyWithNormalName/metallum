package com.metallum.client.metal.render;

import com.metallum.client.hdr.MetallumMaterialShaderPatcher;
import com.metallum.client.lighting.TerrainEnvironmentSpecialization;
import com.metallum.client.lighting.shader.AdvancedDirectLightingShaderPatcher;
import com.metallum.client.lighting.shader.GlassOpticsShader;
import com.metallum.client.lighting.shader.L8ReactiveShaderPatcher;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionEntityTextureArray;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionRuntime;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionShader;
import com.metallum.client.renderer.LightingModel;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.shaders.ShaderType;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.resources.Identifier;
import java.lang.reflect.Method;
import java.nio.file.*;
import com.metallum.client.lighting.reflection.ReflectionDistance;
import com.metallum.client.lighting.reflection.ReflectionTechnology;
import com.metallum.client.lighting.reflection.SsrQuality;
import com.metallum.client.renderer.style.VisualStyle;
import com.metallum.client.renderer.style.VisualStyleProfiles;
import java.util.*;
import com.metallum.client.lighting.reflection.geometry.GeometryWaterRefractionShader;
import com.metallum.client.lighting.water.WaterStarReflection;

/** Actual cached Sodium GLSL -> SPIR-V -> MSL, reusing the existing compiler fixture. */
public final class GeometryReflectionShaderTests {
    public static void main(String[] args) throws Exception {
        verifyUnderwaterNearSurfaceAlpha();
        verifyWaterInterfaceOptics();
        verifyPaddedWaterSpriteBounds();
        verifyReducedWaterReconstructionContract();
        verifyTraceSourcePacking();
        verifyHybridReceiverExtent();
        verifyCaptureRetry();
        verifyCapturePipelineSpecializationScope();
        if(args.length==1 && args[0].equals("--shipping-debug-gate")) {
            Method gate=com.metallum.client.lighting.reflection.geometry.GeometryReflectionShader.class.getDeclaredMethod("debugMode");
            gate.setAccessible(true);
            check((int)gate.invoke(null)==0,"external status property must not activate shipping display override");
            System.out.println("GEOMETRY_SHIPPING_DISPLAY_GATE PASS");return;
        }
        if (Arrays.asList(args).contains("--paged-bindings")) {
            try (var startup = GeometryReflectionRuntime.beginMetalStartup()) {
                verifyShader(args);
            }
        } else {
            verifyShader(args);
        }
    }

    private static void verifyCaptureRetry() {
        var retry = new ReflectionCaptureRetry();
        Object device = new Object();
        retry.updateContext(device, 1600, 900, 1);
        check(retry.canAttempt(), "fresh capture should be attempted");
        retry.failed();
        for (int i = 0; i < 30; i++) {
            retry.updateContext(device, 1600, 900, 1);
            check(!retry.canAttempt(), "reversible failure should cool down for eligible frames");
        }
        check(retry.canAttempt(), "capture should recover after a single refusal");
        retry.failed();
        for (int i = 0; i < 120; i++) {
            check(!retry.canAttempt(), "a repeated failure should use the longer cooldown");
        }
        check(retry.canAttempt(), "capture should have one final attempt");
        retry.failed();
        check(!retry.canAttempt() && retry.exhausted(), "a persistent failure should stop retrying");
        retry.updateContext(device, 1601, 900, 1);
        check(retry.canAttempt(), "resize should restore retries");
        retry.failed();
        retry.updateContext(device, 1601, 900, 2);
        check(retry.canAttempt(), "scope change should restore retries");
        retry.failed();
        retry.updateContext(new Object(), 1601, 900, 2);
        check(retry.canAttempt(), "replacement device should restore retries");
        retry.failed();
        retry.succeeded();
        check(retry.canAttempt(), "successful resolve should reset the retry budget");
    }

    private static void verifyUnderwaterNearSurfaceAlpha() throws Exception {
        String source = Files.readString(Path.of("src/main/java/com/metallum/client/lighting/reflection/geometry/GeometryWaterRefractionShader.java"));
        int start = source.indexOf("vec4 metallumUnderwaterInterfaceV1(");
        int end = source.indexOf("vec4 metallumWaterRefractSceneV1(", start);
        check(start >= 0 && end > start, "underwater helper source missing");
        String helper = source.substring(start, end);
        check(helper.indexOf("surface.a *= smoothstep(0.0, 0.5, aboveCamera)") >= 0
                && helper.indexOf("surface.a *= smoothstep(0.0, 0.5, aboveCamera)")
                    < helper.indexOf("float mediumFade = metallumUnderwaterMediumFadeV1"),
                "original alpha must fade before the Fresnel blend and early return");
        check(helper.contains("if (!(aboveCamera >= 0.0)) return surface;")
                && helper.indexOf("if (!(aboveCamera >= 0.0)) return surface;")
                    < helper.indexOf("surface.a *= smoothstep(0.0, 0.5, aboveCamera)"),
                "surfaces below the camera and NaN heights must return unchanged");
        check(nearSurfaceCoverage(-0.25) == 1.0, "underwater bottom remains unchanged");
        check(nearSurfaceCoverage(-0.001) == 1.0, "surface below camera remains unchanged");
        check(nearSurfaceCoverage(Double.NaN) == 1.0, "NaN must fail open");
        check(nearSurfaceCoverage(0.0) == 0.0, "surface at camera fades out");
        check(Math.abs(nearSurfaceCoverage(0.25) - 0.5) < 1.0e-12, "surface above camera fades smoothly");
        check(nearSurfaceCoverage(0.5) == 1.0 && nearSurfaceCoverage(1.0) == 1.0,
                "distant surface retains original coverage");
        for (int i = 0; i <= 100; i++) {
            double x = i / 100.0; double h = x*x*(3.0-2.0*x);
            for (double a : new double[]{0.0, 0.5, 1.0}) {
                for (double fresnel : new double[]{0.0, 0.5, 1.0}) {
                    for (double weight : new double[]{0.0, h * 0.5, h}) {
                        double result = a*h*(1-weight) + fresnel*weight;
                        check(result >= 0.0 && result <= 1.0, "transition alpha escaped [0,1]");
                    }
                }
            }
        }
    }

    private static void verifyWaterInterfaceOptics() throws Exception {
        String glsl = GeometryWaterRefractionShader.helpers();
        String metal = Files.readString(Path.of("src/main/metal/MetallumTerrainWater.h"));
        String common = Files.readString(Path.of("src/main/metal/MetallumWaterWaveCommon.h"));
        String glslNormals = Files.readString(Path.of(
                "src/main/java/com/metallum/client/lighting/shader/SurfaceMaterialGlsl.java"));

        String glslUnderwater = sourceSection(glsl, "vec4 metallumUnderwaterInterfaceV1(",
                "vec4 metallumWaterRefractSceneV1(");
        String metalUnderwater = sourceSection(metal, "inline float4 underwaterInterface(",
                "inline float underwaterCausticGain(");
        for (String helper : List.of(glslUnderwater, metalUnderwater)) {
            check(helper.contains("metallumUnderwaterSurfaceCoverageV1(")
                            && helper.contains("surface.a = mix(surface.a, coverage, mediumFade)")
                            && helper.contains("waveNormal - flatNormal * dot(waveNormal, flatNormal)"),
                    "underwater coverage must keep the undulating surface visible at every angle");
            check(!helper.contains("crestBand") && !helper.contains("surface.rgb +=")
                            && !helper.contains("texture") && !helper.contains("texelFetch")
                            && !helper.contains(".sample(") && !helper.contains(".read("),
                    "underwater interface must avoid the artificial crest and scene reads");
        }

        String coverage = sourceSection(common, "float metallumUnderwaterSurfaceCoverageV1(",
                "vec3 metallumWaterRefractedSunV1(");
        check(coverage.contains("return mix(0.88, 0.76, clamp(transmission, 0.0, 1.0));")
                        && !coverage.contains("cosIncident")
                        && !coverage.contains("texture") && !coverage.contains("texelFetch")
                        && !coverage.contains(".sample(") && !coverage.contains(".read("),
                "the underside must have bounded style-dependent coverage at all viewing angles");
        check(metal.contains("transmission.underwater && tapDepth == 0.0f")
                        && glsl.contains("underwater && tapDepth == 0.0")
                        && metal.contains("distance - destinationWaterDistance")
                        && glsl.contains("depth - destinationWaterDistance"),
                "displaced scene taps must admit clear sky underwater and reject foreground geometry");
        check(metal.contains("worldNormal = metallumApplyWaterWaveSlopeV1(")
                        && glslNormals.contains("worldNormal = metallumApplyWaterWaveSlopeV1(")
                        && common.contains("surfaceNormal * side")
                        && common.contains("return side * normalize("),
                "both shader paths must use the same wave slopes on both face windings");

        for (String source : List.of(glsl, metal)) {
            check(!source.contains("shoreWave") && !source.contains("float foam"),
                    "shore transmission must preserve shallow blending without an artificial foam line");
        }
        check(glsl.contains("surface.a *= smoothstep(0.01, 0.22, separation)")
                        && metal.contains("coverage = transmission.shoreOptics ? smoothstep(0.01f, 0.22f, separation)")
                        && metal.contains("surface.a *= coverage"),
                "both shader paths must keep continuous shallow shoreline blending");

        String translucent = Files.readString(Path.of("src/main/metal/MetallumTerrainTranslucent.metal"));
        check(metal.contains("sceneMix.weight = weight * coverage")
                        && metal.contains("sceneMix.contribution = max(refracted, 0.0f) * sceneMix.weight")
                        && translucent.contains("1.0f - color.a - sceneMix.weight")
                        && translucent.contains("color.rgb * color.a + sceneMix.contribution"),
                "native HDR water must give refraction and the live background separate blend weights");

        String waterfall = sourceSection(Files.readString(Path.of("src/main/metal/MetallumTerrainTranslucent.h")),
                "inline float4 refractTerrainWaterfall(", "inline float4 finishTerrainWaterInterface(");
        String waterfallGlsl = sourceSection(glsl,
                "vec4 metallumRefractWaterfallV1(", "float metallumUnderwaterMediumFadeV1(");
        for (String source : List.of(waterfall, waterfallGlsl)) {
            check(source.contains("waterFlowSpriteUv") && source.contains("metallumWaterfallPlaneDepthV1(")
                            && source.contains("nearest - farthestPlane")
                            && (source.contains("sceneDepth.gather(") || source.contains("textureGather(")),
                    "waterfall filtering must reject an invalid or foreground tap across its whole footprint");
        }
    }

    private static String sourceSection(String source, String startMarker, String endMarker) {
        int start = source.indexOf(startMarker);
        int end = source.indexOf(endMarker, start + startMarker.length());
        check(start >= 0 && end > start, "missing shader section " + startMarker);
        return source.substring(start, end);
    }

    private static double nearSurfaceCoverage(double aboveCamera) {
        if (!(aboveCamera >= 0.0)) return 1.0;
        double x = Math.min(1.0, aboveCamera / 0.5);
        return x * x * (3.0 - 2.0 * x);
    }

    private static void verifyCapturePipelineSpecializationScope() {
        var builder = RenderPipeline.builder()
                .withLocation(Identifier.fromNamespaceAndPath("sodium", "pipeline/translucent_terrain"))
                .withVertexShader(Identifier.withDefaultNamespace("test"))
                .withFragmentShader(Identifier.withDefaultNamespace("test"))
                .withColorTargetState(ColorTargetState.DEFAULT)
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLES);
        var ordinary = builder.build();
        var hybrid = builder.withShaderDefine(WaterHiZReflectionShader.CAPTURE).build();
        var geometry = RenderPipeline.builder()
                .withLocation(ordinary.getLocation())
                .withVertexShader(ordinary.getVertexShader())
                .withFragmentShader(ordinary.getFragmentShader())
                .withColorTargetState(ColorTargetState.DEFAULT)
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                .withShaderDefine("METALLUM_WATER_REDUCED_CAPTURE")
                .build();
        check(WaterReducedReflectionRenderer.capturePipeline(hybrid)
                        && !WaterReducedReflectionRenderer.isGeometryCapturePipeline(hybrid)
                        && WaterReducedReflectionRenderer.isGeometryCapturePipeline(geometry)
                        && !WaterReducedReflectionRenderer.capturePipeline(ordinary),
                "Only Geometry capture may use the legacy lean-water shader specialization");
        String hizComposite = WaterHiZReflectionShader.apply(
                "uniform sampler2D metallumReflectionDepth;\n"
                        + "vec4 metallumTraceScreenSpaceReflectionV1() { return vec4(0.0); }\n"
                        + "void main() {\n"
                        + "    float metallumDiffuseWeight =\n"
                        + "            (1.0 - metallumSurfaceMaterial.metalness * 0.52)\n"
                        + "            * (1.0 - metallumSurfaceMaterial.transmission);\n"
                        + "}\n", false);
        check(!hizComposite.contains("metallumDiffuseWeight = 1.0 - metallumSurfaceMaterial.transmission;")
                        && hizComposite.contains("metallumSurfaceMaterial.metalness * 0.52"),
                "Hybrid Hi-Z must keep vanilla metal diffuse energy intact when skylight enters");
    }

    private static void verifyTraceSourcePacking() {
        for (ReflectionDistance distance : ReflectionDistance.values()) {
            int range = distance.blocks();
            check(WaterHiZReflectionRenderer.signedWorldRange(ReflectionTechnology.OFF, range) == 0
                    && WaterHiZReflectionRenderer.signedWorldRange(ReflectionTechnology.SSR, range) == 0
                    && WaterHiZReflectionRenderer.signedWorldRange(ReflectionTechnology.GEOMETRY, range) == -range
                    && WaterHiZReflectionRenderer.signedWorldRange(ReflectionTechnology.HYBRID, range) == range,
                    "ReflectionView source and range at " + range + " blocks");
        }
    }

    private static void verifyHybridReceiverExtent() {
        checkHybridReceiverExtent(SsrQuality.LOW, 1210, 759, 718, 450);
        checkHybridReceiverExtent(SsrQuality.MEDIUM, 1210, 759, 861, 540);
        checkHybridReceiverExtent(SsrQuality.HIGH, 1210, 759, 919, 576);
        checkHybridReceiverExtent(SsrQuality.ULTRA, 1210, 759, 1034, 648);
        checkHybridReceiverExtent(SsrQuality.MEDIUM, 1210, 786, 832, 540);
        checkHybridReceiverExtent(SsrQuality.LOW, 2560, 720, 1280, 360);
        for (int[] size : new int[][]{{859,539}, {1147,720}, {1512,949}, {1920,1080}, {2294,1440},
                {3023,1897}, {2560,720}}) {
            int previous = 0;
            for (SsrQuality quality : SsrQuality.values()) {
                int w = size[0], h = size[1];
                int rows = quality.receiverHeight(w, h);
                int columns = WaterHiZReflectionRenderer.waterReceiverWidth(w, h, rows);
                check(rows > previous && rows >= (h + 1) / 2 && rows <= h
                        && columns >= (w + 1) / 2 && columns <= w, "Increasing bounded SSR resolution");
                previous = rows;
            }
        }
    }

    private static void checkHybridReceiverExtent(SsrQuality preset, int width, int height,
                                                   int expectedWidth, int expectedHeight) {
        int receiverHeight = preset.receiverHeight(width, height);
        int receiverWidth = WaterHiZReflectionRenderer.waterReceiverWidth(width, height, receiverHeight);
        check(receiverWidth == expectedWidth && receiverHeight == expectedHeight,
                "Hybrid receiver extent for " + preset + " " + width + "x" + height + ": " + receiverWidth + "x" + receiverHeight);
    }

    private static void verifyReducedWaterReconstructionContract() {
        String source = com.metallum.client.lighting.reflection.geometry.GeometryWaterReducedShader.reconstruction();
        check(source.contains("textureSize(metallumPlanarReflection, 0)"),
                "reduced water reconstruction validates source texture dimensions");
        check(source.contains("0.45") && source.contains("0.55")
                        && source.contains("waterWarpStability"),
                "reduced water reconstruction keeps half-scale and warp-stability admission");
        check(source.contains("ray.waterReducedDepthSlope") && source.contains("2.0e-5")
                        && source.contains("0.35"),
                "reduced water reconstruction validates all four receiver depths");
        check(source.contains("face00 != face10") && source.contains("planeTolerance")
                        && source.contains("colorRange"),
                "incoherent hits fall back instead of crossing silhouettes");
        check(source.contains("rQ >= 4095u") && source.contains("distanceQ == 0u")
                        && source.contains("return false"),
                "packed data rejects reserved radiance and invalid distance values");
        check(!source.contains("FAST_SKY_RESOLVE") && !source.contains("fastSkyResolve"),
                "the unused fast-sky specialization is not included in the port");
    }

    private static void verifyPaddedWaterSpriteBounds() throws Exception {
        var spriteId = net.minecraft.resources.Identifier.withDefaultNamespace("block/water_still");
        var image = new com.mojang.blaze3d.platform.NativeImage(16, 16, true);
        try (var contents = new net.minecraft.client.renderer.texture.SpriteContents(spriteId,
                new net.minecraft.client.resources.metadata.animation.FrameSize(16, 16), image)) {
            var ctor = net.minecraft.client.renderer.texture.TextureAtlasSprite.class.getDeclaredConstructor(
                    net.minecraft.resources.Identifier.class,
                    net.minecraft.client.renderer.texture.SpriteContents.class,
                    int.class, int.class, int.class, int.class, int.class);
            ctor.setAccessible(true);
            var sprite = ctor.newInstance(net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_BLOCKS,
                    contents, 128, 128, 20, 40, 2);
            var method = com.metallum.client.lighting.reflection.geometry.GeometryWaterSpriteBounds.class
                    .getDeclaredMethod("bounds", net.minecraft.client.renderer.texture.TextureAtlasSprite.class,
                            int.class, int.class);
            method.setAccessible(true);
            var rect = (com.metallum.client.lighting.reflection.geometry.GeometryWaterSpriteBounds.Rect)
                    method.invoke(null, sprite, 128, 128);
            check(rect.u0() == 22.0f / 128.0f && rect.v0() == 42.0f / 128.0f
                            && rect.u1() == 38.0f / 128.0f && rect.v1() == 58.0f / 128.0f,
                    "sprite bounds must exclude atlas padding before water UV wrap");
        }
    }

    private static void verifyShader(String[] args) throws Exception {
        check(GeometryReflectionRuntime.layoutEnabled(), "run in a fresh JVM with -Dmetallum.water_reflection_mode=geometry");
        boolean receipts = Arrays.asList(args).contains("--receipt-bindings");
        boolean paged = Arrays.asList(args).contains("--paged-bindings");
        boolean cellLookup = Arrays.asList(args).contains("--cell-lookup");
        if (paged) check(GeometryReflectionRuntime.pagedTerrainEnabled(), "paged shader requires a fresh JVM and Metal admission");
        if (paged) check(GeometryReflectionRuntime.cellLookupEnabled() == cellLookup,
                "cell directory fixture must use its own startup specialization");
        if (Arrays.asList(args).contains("--require-integrated-default")) {
            check(GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.FULL,
                    "geometry mode defaults to FULL source triangles");
            check(com.metallum.client.lighting.reflection.geometry.GeometryReflectionRangeConfig.HALF_XZ_SECTIONS == 4,
                    "geometry default range is half-4 (128 blocks across XZ)");
            check(!com.metallum.client.lighting.reflection.geometry.GeometryReflectionFarVoxelProxy.ENABLED,
                    "far voxel proxy remains opt-in");
        }
        if (!receipts && !paged) {
            ProcessBuilder shipping = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-Dmetallum.water_reflection_mode=geometry", "-Dmetallum.geometry_reflection_debug=status",
                    "-cp", System.getProperty("java.class.path"), GeometryReflectionShaderTests.class.getName(), "--shipping-debug-gate");
            shipping.environment().remove("METALLUM_GEOMETRY_DIAGNOSTIC");
            Process child = shipping.inheritIO().start();
            if (!child.waitFor(20, java.util.concurrent.TimeUnit.SECONDS)) {
                child.destroyForcibly();
                throw new AssertionError("shipping display gate child timeout");
            }
            check(child.exitValue() == 0, "shipping display gate fresh JVM");
        }
        Method read=RealWorldVertexReflectionTests.class.getDeclaredMethod("preprocess",String.class,String.class,MetallumMaterialShaderPatcher.Stage.class);
        Method compile=RealWorldVertexReflectionTests.class.getDeclaredMethod("compileToMsl",String.class,ShaderType.class,ShaderDefines.class);
        read.setAccessible(true);compile.setAccessible(true);
        ShaderDefines defines=ShaderDefines.builder().define("USE_VERTEX_COMPRESSION").define("USE_FOG").build();
        String path="blocks/block_layer_opaque";
        System.setProperty("metallum.geometry_reflection_debug", receipts ? "receipts" : "off");
        String fragment=null, rawFragment=null;
        for(MetallumMaterialShaderPatcher.Stage stage:MetallumMaterialShaderPatcher.Stage.values()){
            String raw=(String)read.invoke(null,"sodium",path,stage);
            var material=MetallumMaterialShaderPatcher.patch("sodium",path,stage,raw);check(material.success(),material.failureReason());
            var first=AdvancedDirectLightingShaderPatcher.patch("sodium",path,stage,LightingModel.ADVANCED,material.source());check(first.success(),first.failureReason());
            var twice=AdvancedDirectLightingShaderPatcher.patch("sodium",path,stage,LightingModel.ADVANCED,first.source());check(twice.success()&&twice.source().equals(first.source()),"patcher idempotence: "+twice.failureReason());
            String msl=(String)compile.invoke(null,first.source(),stage==MetallumMaterialShaderPatcher.Stage.VERTEX?ShaderType.VERTEX:ShaderType.FRAGMENT,defines);
            if(stage==MetallumMaterialShaderPatcher.Stage.FRAGMENT){
                GeometryWaterRefractionShader.validateMsl(msl);
                if (!paged && !receipts) verifyGlassCodegen(first.source(), defines);
                if (paged) {
                    msl = GeometryReflectionEntityTextureArray.rebindExternalSampler(msl);
                    checkPagedShader(first.source(), msl, receipts, cellLookup);
                    if (!receipts) {
                        String optics = "metallumComposeWaterReflectionV2(";
                        check(occurrences(first.source(), "vec4 " + optics) == 1
                                        && occurrences(first.source(), "vec4 waterOptics = " + optics) == 2
                                        && first.source().contains("waterCoverage = waterOptics.a;"),
                                "Geometry and SSR use the same style-weighted radiance and body coverage");
                        if (GeometryReflectionShader.distantSsrEnabled()
                                && !GeometryReflectionShader.reducedWaterPassEnabled()) {
                            check(first.source().contains("abs(depth + hit.z)")
                                            && first.source().contains("mix(radiance, screenHit.rgb, screenHit.a)"),
                                    "Geometry reuses raster color only for a depth-verified hit");
                        }
                        check(!first.source().contains("metallumWaterCloudLayerV1(")
                                        && msl.contains("metallumCloudShadow [[texture(12)]]"),
                                "Remove projected clouds from water while preserving direct cloud shadows");
                        if (WaterStarReflection.enabled()) {
                            WaterStarReflection.validateMsl(msl);
                            check(occurrences(first.source(), "textureLod(metallumWaterStars,") == 1,
                                    "Night water samples the shared sky-space atlas once");
                        }
                    }
                    if (GeometryReflectionShader.reducedWaterPassEnabled()) {
                        ShaderDefines captureDefines = ShaderDefines.builder()
                                .define("USE_VERTEX_COMPRESSION").define("USE_FOG")
                                .define("METALLUM_WATER_REDUCED_CAPTURE").build();
                        String captureMsl = (String)compile.invoke(null, first.source(), ShaderType.FRAGMENT, captureDefines);
                        GeometryWaterRefractionShader.validateMsl(captureMsl);
                        String leanMsl = MetalCrossShaderCompiler.specializeReducedWaterCapture(captureMsl);
                        check(captureMsl.contains("metallumCaptureReducedWaterV1")
                                        && leanMsl.contains("if (true)")
                                        && !leanMsl.contains("metallumLighting.extentAndClusterCap)[0u] > 0u"),
                                "capture PSO compiles and lean specialization folds its scene guard");
                    }
                    var ambient = AdvancedDirectLightingShaderPatcher.patch("sodium", path, stage, LightingModel.ADVANCED,
                            material.source(), TerrainEnvironmentSpecialization.AMBIENT_ONLY);
                    check(ambient.success(), "Ambient terrain paged Geometry: " + ambient.failureReason());
                    String ambientMsl = (String)compile.invoke(null, ambient.source(), ShaderType.FRAGMENT, defines);
                    checkPagedShader(ambient.source(), GeometryReflectionEntityTextureArray.rebindExternalSampler(ambientMsl),
                            receipts, cellLookup);
                    if (!receipts && !cellLookup && GeometryReflectionShader.distantSsrEnabled()) {
                        check(msl.contains("metallumWaterDistantSsrV1(")
                                        && msl.contains("metallumSsrProjectedDepthSideV1(")
                                        && msl.contains(" < 72; "),
                                "default Geometry continuation keeps the projected-depth march and distance contract");
                        String property = com.metallum.client.lighting.water.WaterSsrMarchShader.PROPERTY;
                        String previous = System.getProperty(property);
                        try {
                            System.setProperty(property, "false");
                            var baseline = AdvancedDirectLightingShaderPatcher.patch("sodium", path, stage,
                                    LightingModel.ADVANCED, material.source());
                            check(baseline.success(), baseline.failureReason());
                            String baselineMsl = (String) compile.invoke(null, baseline.source(), ShaderType.FRAGMENT, defines);
                            GeometryWaterRefractionShader.validateMsl(baselineMsl);
                            check(baselineMsl.contains("metallumWaterDistantSsrV1(")
                                            && !baselineMsl.contains("metallumSsrProjectedDepthSideV1(")
                                            && baselineMsl.contains(" < 72; "),
                                    "the diagnostic baseline retains the same bound and certified continuation");
                        } finally {
                            if (previous == null) System.clearProperty(property);
                            else System.setProperty(property, previous);
                        }
                    }
                    Path output = Path.of("build/geometry-reflection-smoke");
                    Files.createDirectories(output);
                    String filename = "fragment-paged" + (cellLookup ? "-cells" : "") + (receipts ? "-receipts" : "");
                    Files.writeString(output.resolve(filename + ".metal"), msl);
                    System.out.println("GEOMETRY_REFLECTION_PAGED_SHADER PASS actual_source/MSL full+ambient receipts="
                            + receipts + " cell_lookup=" + cellLookup);
                    return;
                }
                if (receipts) {
                    check(msl.contains("MetallumReflectionImageLedgerV1") && msl.contains("[[buffer(12)]]"),
                            "receipt variant has a live image ledger");
                    check(!msl.contains("MetallumPlanarGeometryBaseV1") && !msl.contains("[[buffer(8)]]"),
                            "receipt variant must omit the unused planar base declaration and binding");
                    check(msl.contains("[[buffer(11)]]"), "receipt variant still traces world geometry");
                    return;
                }
                fragment=first.source();rawFragment=raw;
                check(msl.contains("[[buffer(11)]]"),"translated geometry buffer slot11");
                com.metallum.client.lighting.reflection.geometry.ChestReflectionBindingAbi.validateMsl(msl);
                check(msl.contains("MetallumGeometryReflectionV1"),"translated own SSBO type");
                check(msl.contains("MetallumGeometryDynamicModelsV1") && msl.contains("[[buffer(9)]]"),
                        "translated dynamic model BVH uses a distinct buffer slot");
                check(msl.contains("MetallumPlanarGeometryBaseV1")
                                && msl.contains("[[buffer(8)]]")
                                && msl.contains("metallumPlanarReflection [[texture(11)]]"),
                        "live water mirror metadata and texture keep their distinct Metal slots");
                check(msl.contains("metallumGeometryTraceV1"),"translated exact fragment query");
                check(!msl.contains("metallumGeometryFilteredTraceV5"),"rejected four-direction packet must not enter shipping MSL");
                check(!msl.contains("texture3d"),"no coarse volume source");
            }
            Path out=Path.of("build/geometry-reflection-smoke");Files.createDirectories(out);
            Files.writeString(out.resolve(stage.name().toLowerCase()+".metal"),msl);
        }
        check(fragment!=null,"actual fragment fixture");
        testChestPipelineInterface(fragment,defines);
        var stage = MetallumMaterialShaderPatcher.Stage.FRAGMENT;
        var materialSource = MetallumMaterialShaderPatcher.patch("sodium",path,stage,rawFragment);
        var ambient = AdvancedDirectLightingShaderPatcher.patch("sodium",path,stage,LightingModel.ADVANCED,
                materialSource.source(), TerrainEnvironmentSpecialization.AMBIENT_ONLY);
        check(ambient.success(), "Ambient terrain also supports Geometry water: " + ambient.failureReason());
        String ambientMsl = (String)compile.invoke(null, ambient.source(), ShaderType.FRAGMENT, defines);
        GeometryWaterRefractionShader.validateMsl(ambientMsl);
        check(ambientMsl.contains("metallumPlanarReflection [[texture(11)]]"),
                "Ambient Geometry uses the same water mirror sampler binding");
        testAmbientPlanarLayout(ambient.source(), defines);
        check(occurrences(fragment,"metallumGeometryTraceV1(")==2,"one trace definition plus one invocation");
        check(fragment.contains("metallumWaterRefractSceneV1(fragColor")
                        && fragment.contains("depth - destinationWaterDistance")
                        && fragment.contains("depthAcrossSurface = separation * abs(dot(viewPosition, flatUnit) / waterDistance)")
                        && fragment.contains("clamp(2.0 * strength * depthAcrossSurface, 0.0, 1.0)")
                        && fragment.contains("vec2 offset = motionPixels * depthWeight / extent;")
                        && fragment.contains("refracted /= max(validWeight, 0.00001)")
                        && fragment.contains("refracted - original")
                        && fragment.contains("(1.0 - surface.a) / surface.a")
                        && fragment.contains("surface.rgb += metallumWaterSceneDeltaV1(surface.rgb, delta)")
                        && fragment.contains("if ((metallumEnvironment.contract.w & 8u) != 0u) return delta;"),
                "Geometry water must apply depth-checked transmission as a source-over delta");
        verifySourceOverRefraction();
        check(fragment.contains("firstHit = metallumGeometryTraceV1(geometryRay, rawHit, sourceAlbedo);")
                        && fragment.contains("visits < nodeCount && node < nodeCount"),
                "one delivered point ray with a complete, finite traversal");
        check(!fragment.contains("METALLUM_GEOMETRY_ROUGH_FILTER_V5")
                        && !fragment.contains("metallumGeometryFilteredTraceV5(")
                        && !fragment.contains("vec3 directions[4]")
                        && !fragment.contains("hemisphereConfidence[4]"),
                "rejected four-lane traversal and live packet state must not be installed");
        check(fragment.contains("ray.puddleCoverage = metallumGeometryPuddleCoverageV5(material, receiverWorldXZ)")
                        && fragment.contains("material.roughness = geometryRay.filterRoughness;"),
                "world anchored pool signal controls canonical optics roughness without angular blur");
        check(fragment.contains("material.specularScale = 1.0;") && fragment.contains("&& metallumReflectionSelectedV1()"),"selected physical water avoids zero artistic scale");
        String main=fragment.substring(fragment.indexOf("void main("));
        check(main.indexOf("metallumGeometryPrepareRayV2(") < main.indexOf("if (metallumTaggedL8Surface"),"all-lane ray preparation before receiver admission");
        String trace=fragment.substring(fragment.indexOf("vec4 metallumGeometryTraceV1("),fragment.indexOf("vec3 metallumEvaluateGeometryMaterialEnvironmentV1("));
        check(!trace.contains("dFdx(")&&!trace.contains("dFdy("),"no implicit derivatives in divergent traversal");
        int unknownBranch=trace.indexOf("if ((sourceFlags & 32) != 0)");
        check(unknownBranch>=0&&unknownBranch<trace.indexOf("if (!metallumGeometryTriangleV1(")
                        &&unknownBranch<trace.indexOf("metallumGeometrySourceSampleV3("),
                "uncertainty record bypasses degenerate triangle and material sample paths");
        check(fragment.contains("precise float edge = a.x * b.y - a.y * b.x;")
                        && fragment.contains("metallumGeometryEdgeV1(ax,cx)")
                        && fragment.contains("metallumGeometryEdgeV1(bx,ax)"),
                "projected shared edges retain opposite signs through GPU translation");
        check(trace.contains("if (entry <= 0.0) return vec4(0.0)")
                        &&trace.contains("unknownNearest && distance >= nearest")
                        &&trace.contains("found = false; unknownNearest = true;")
                        &&trace.contains("found = true; unknownNearest = false;"),
                "origin inside UNKNOWN and conservative closest-known/uncertain ordering");
        check(fragment.contains("sampleNearest(u_BlockTex,uv,u_TexelSize,du,dv,footprint)"),"explicit-gradient pinned nearest sampler");
        check(fragment.contains("metallumMaterialDecodeColor(textureLod(u_BlockTex,uv+offsets[i]*u_TexelSize,mipLevel))"),"RGSS linearizes individual taps");
        check(fragment.contains("(sourceFlags & 1) != 0"),"bias bits cannot classify overlay");
        check(trace.contains("vec4 texel = footprintValid")
                        && trace.contains("? metallumGeometrySourceSampleV3(")
                        && trace.contains(": metallumGeometrySourceLod0V1(")
                        && trace.contains("if (texel.a < p0.w) continue;"),
                "missing screen derivatives preserve an opaque hit and still test cutout coverage");
        check(trace.contains("for (int packet = 0; packet < 2; packet++)")
                        && trace.contains("!overlay && (distance > nearest || (found && distance == nearest))")
                        && trace.contains("if (!modelPacket && (sourceFlags & 4096) != 0)")
                        && trace.contains("enabledArrayLayers & (1 << metallumGeometryEntityLayerV1(sourceFlags))"),
                "current models share terrain visibility and receive their own texture-layer validation");
        check(fragment.contains("vec3 albedo = texel.rgb * tint;"),"linear atlas and per-vertex tint are not decoded twice");
        check(main.indexOf("color.rgb *= metallumGeometryBodyV2") < main.indexOf("color.rgb += metallumMaterialOpticsWeight * metallumGeometryEnvironmentV2"),"body attenuation precedes specular addition");
        testConductorSource(fragment,main);
        testNonWaterSharpSource(fragment);
        testGrazingWaterRay(fragment);
        testLiveWaterMirror(fragment);
        com.metallum.client.lighting.reflection.geometry.GeometryReflectionMaterialPolicyTests.main(new String[0]);
        com.metallum.client.lighting.reflection.geometry.GeometryPuddleReflectionPolicyTests.main(new String[0]);
        testStyleContract();
        for(String mode:List.of("status","status-reasons","id","uv","albedo","radiance","coefficient","body")) {
            System.setProperty("metallum.geometry_reflection_debug",mode);
            var material=MetallumMaterialShaderPatcher.patch("sodium",path,MetallumMaterialShaderPatcher.Stage.FRAGMENT,rawFragment);
            var patch=AdvancedDirectLightingShaderPatcher.patch("sodium",path,MetallumMaterialShaderPatcher.Stage.FRAGMENT,LightingModel.ADVANCED,material.source());
            check(patch.success(),"diagnostic "+mode+": "+patch.failureReason());
            var twice=AdvancedDirectLightingShaderPatcher.patch("sodium",path,MetallumMaterialShaderPatcher.Stage.FRAGMENT,LightingModel.ADVANCED,patch.source());
            check(twice.success()&&twice.source().equals(patch.source()),"diagnostic idempotence "+mode+": "+twice.failureReason());
            check(patch.source().contains("color.rgb = metallumGeometryDisplayV2; color.a = 1.0;"),"source diagnostic bypasses receiver coefficient "+mode);
            String msl=(String)compile.invoke(null,patch.source(),ShaderType.FRAGMENT,defines);
            com.metallum.client.lighting.reflection.geometry.ChestReflectionBindingAbi.validateMsl(msl);
            check(msl.contains("[[buffer(11)]]"),"diagnostic binding11 "+mode);
            check(!msl.contains("metallumGeometryFilteredTraceV5")
                            && !patch.source().contains("METALLUM_GEOMETRY_ROUGH_FILTER_V5"),
                    "all diagnostic variants omit rejected packet "+mode);
            Files.writeString(Path.of("build/geometry-reflection-smoke/fragment-"+mode+".metal"),msl);
        }
        System.setProperty("metallum.geometry_reflection_debug","off");
        ProcessBuilder receiptTest = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Dmetallum.water_reflection_mode=geometry", "-cp", System.getProperty("java.class.path"),
                GeometryReflectionShaderTests.class.getName(), "--receipt-bindings");
        receiptTest.environment().put("METALLUM_BENCHMARK", "1");
        receiptTest.environment().put("METALLUM_REFLECTION_IMAGE_DIAGNOSTIC", "1");
        receiptTest.environment().put("METALLUM_GEOMETRY_DIAGNOSTIC", "1");
        Process receiptChild = receiptTest.inheritIO().start();
        if (!receiptChild.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)) {
            receiptChild.destroyForcibly();
            throw new AssertionError("receipt binding gate child timeout");
        }
        check(receiptChild.exitValue() == 0, "receipt binding gate fresh JVM");
        runPagedShaderChild(false, false);
        runPagedShaderChild(true, false);
        runPagedShaderChild(false, true);
        runPagedShaderChild(true, true);
        System.out.println("GEOMETRY_REFLECTION_SHADER PASS actual_source/idempotence/GLSL_SPIRV_MSL/slot11/one_trace/explicit_sampler/source_diagnostics/styles="+Arrays.toString(VisualStyle.values()));
    }

    private static void verifySourceOverRefraction() {
        // An opaque backdrop B, a different refracted sample R and a partially transparent
        // water source S must produce the same result as source-over with R as destination.
        double alpha = 0.4, source = 0.3, backdrop = 0.5, refracted = 0.6;
        double correctedSource = source + (refracted - backdrop) * (1.0 - alpha) / alpha;
        double actual = alpha * correctedSource + (1.0 - alpha) * backdrop;
        double expected = alpha * source + (1.0 - alpha) * refracted;
        check(Math.abs(actual - expected) < 1.0e-12, "transmission must replace the backdrop once");
        alpha = 0.2; source = 0.5; backdrop = 0.9; refracted = 0.1;
        correctedSource = source + (refracted - backdrop) * (1.0 - alpha) / alpha;
        check(correctedSource < 0.0, "a dark silhouette requires a signed intermediate");
        actual = alpha * correctedSource + (1.0 - alpha) * backdrop;
        expected = alpha * source + (1.0 - alpha) * refracted;
        check(Math.abs(actual - expected) < 1.0e-12, "FP16 must preserve high-contrast transmission");
    }
    private static void runPagedShaderChild(boolean receipts, boolean cellLookup) throws Exception {
        List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Dmetallum.water_reflection_mode=geometry", "-Dmetallum.geometryReflection.profile=full",
                "-cp", System.getProperty("java.class.path"),
                GeometryReflectionShaderTests.class.getName(), "--paged-bindings"));
        if (receipts) command.add("--receipt-bindings");
        if (cellLookup) command.add("--cell-lookup");
        else command.add(1, "-Dmetallum.geometryReflection.cellLookup=false");
        ProcessBuilder builder = new ProcessBuilder(command).inheritIO();
        builder.environment().remove("METALLUM_REFLECTION_IMAGE_DIAGNOSTIC");
        if (receipts) {
            builder.environment().put("METALLUM_BENCHMARK", "1");
            builder.environment().put("METALLUM_REFLECTION_IMAGE_DIAGNOSTIC", "1");
            builder.environment().put("METALLUM_GEOMETRY_DIAGNOSTIC", "1");
        }
        Process child = builder.start();
        if (!child.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)) {
            child.destroyForcibly();
            throw new AssertionError("paged shader binding gate child timeout");
        }
        check(child.exitValue() == 0, "paged shader binding gate fresh JVM");
    }

    private static void checkPagedShader(String fragment, String msl, boolean receipts, boolean cellLookup) {
        check(msl.contains("MetallumGeometryReflectionV1") && occurrences(msl, "[[buffer(11)]]") == 1,
                "paged Geometry directory remains fragment slot 11");
        check(msl.contains("MetallumGeometryTerrainPagesV1") && occurrences(msl, "[[buffer(10)]]") == 1
                        && !msl.contains("MetallumGeometryRegionalGuardsV1"),
                "paged Geometry arena owns slot 10 independently of the directory");
        check(msl.contains("MetallumGeometryDynamicModelsV1") && occurrences(msl, "[[buffer(9)]]") == 1,
                "paged Geometry models retain the current-pose buffer");
        check(!msl.contains("MetallumPlanarGeometryBaseV1"),
                "paged Geometry avoids the legacy mirrored-scene buffer");
        boolean reducedWater = GeometryReflectionShader.reducedWaterPassEnabled();
        boolean distantSsr = GeometryReflectionShader.distantSsrEnabled();
        String limitArgument = "";
        check(fragment.contains("metallumWaterDistantSsrV1") == distantSsr,
                "only eligible Geometry shaders compile the distant continuation");
        if (!receipts && System.getProperty("metallum.reflection.water.distantSsr") == null) {
            check(distantSsr, "paged FULL Geometry includes distant SSR by default");
        }
        if (distantSsr) {
            check(!fragment.contains("distantSsrReady ? 24.0 :")
                            && fragment.contains("float endDistance = max(startDistance + 160.0, min(farLimit, 384.0));")
                            && fragment.contains("const int MAX_STEP_COUNT = 72;")
                            && fragment.contains("nearResult.a > 0.0 || nearHit.w != 3.0 || nearHit.y < 0.5")
                            && fragment.contains("!found && !unknownNearest && rawHit.w == 3.0")
                            && fragment.contains("textureSize(metallumWaterSceneDepthV1, 0)"),
                    "distant SSR requires a same-frame opaque snapshot, perspective DDA, and a certified empty prefix");
            check(ScreenSpaceReflectionRenderer.isGeometryContinuationRequested()
                            && ScreenSpaceReflectionRenderer.shouldCapture()
                            && !ScreenSpaceReflectionRenderer.isTraceRequested(),
                    "Geometry captures the water scene without enabling standalone SSR");
        }

        check(msl.contains("metallumPlanarReflection [[texture(11)]]") == reducedWater,
                "paged Geometry binds the reduced query texture only for the opt-in water pass");
        if (reducedWater) {
            check(fragment.contains("metallumSampleReducedWaterV1")
                            && fragment.contains("waterReducedDepthSlope")
                            && fragment.contains("METALLUM_WATER_REDUCED_CAPTURE"),
                    "reduced Geometry water has depth-guided resolve and a separate receiver capture variant");
        }
        GeometryReflectionEntityTextureArray.validateMsl(msl);
        check(fragment.contains("return ((flags >> 10) & 3)") && fragment.contains("| ((flags >> 12) & 12)")
                        && occurrences(fragment, "metallumGeometryEntityLayerV1(") >= 4,
                "array visibility, logical extents and sampling share the same collision-free 16-slot decode");
        check(msl.contains("MetallumReflectionImageLedgerV1") == receipts,
                "paged Geometry carries its image ledger only on explicit receipt builds");
        check(fragment.contains("if (distance >= uncertaintyLimit || (unknownNearest && distance >= nearest))")
                        && fragment.contains("metallumGeometryTriangleV1(localOrigin,axes")
                        && fragment.contains("metallumGeometryPageBeforeV1")
                        && fragment.contains("vec4 metadata = metallumGeometryPageWordV1(pageBase, 1, modelPacket)")
                        && fragment.contains("metallumGeometryCoverageV1(origin, direction, " + limitArgument + "coverageStatus)"),
                "paged traversal follows explicit spatial bounds, exact local triangles and the certified ray prefix");
        check(msl.contains("metallumGeometryNextCellLeafV1") == cellLookup,
                "Metal cell cursor appears only in the opt-in shader");
        if (cellLookup) {
            check(fragment.contains("while (useCells || directoryNode < directoryCount)")
                            && fragment.contains("bool gridPublished = cellsStorage.x != 0")
                            && fragment.contains("metallumGeometryCellCoverageV1(origin, direction, cellsStorage.x, " + limitArgument + "coverageStatus)")
                            && fragment.contains("metallumGeometry.words[gridBase + cellIndex].z < 0.5")
                            && fragment.contains("if (edge > limit) return -1")
                            && fragment.contains("cursor.previousCell >= lo && cursor.previousCell <= hi")
                            && fragment.contains("nearest + 0.002, cellsStorage, directoryCount"),
                    "cell lookup retains the tree fallback, deduplicates full pages and follows the new nearest bound");
        } else {
            check(fragment.contains("while (directoryNode < directoryCount)"), "ordered top-level tree remains available");
        }
    }

    private static void verifyGlassCodegen(String source, ShaderDefines defines) throws Exception {
        var reactive = L8ReactiveShaderPatcher.patch("sodium", "blocks/block_layer_opaque",
                MetallumMaterialShaderPatcher.Stage.FRAGMENT, source);
        check(reactive.success(), reactive.failureReason());
        Method prepare = MetalDevice.class.getDeclaredMethod("prepareShaderSource", String.class, ShaderDefines.class);
        prepare.setAccessible(true);
        Method emit = MetalCrossShaderCompiler.class.getDeclaredMethod("spirvToMsl",
                java.nio.ByteBuffer.class, int.class, Map.class, Map.class, List.class);
        emit.setAccessible(true);
        String glass = GlassOpticsShader.apply(reactive.source(), true);
        try (var compiler = new com.mojang.blaze3d.vulkan.glsl.GlslCompiler();
             var module = compiler.createIntermediary("glass_reactive",
                     (String) prepare.invoke(null, glass, defines), ShaderType.FRAGMENT)) {
            var msl = (MetalCrossShaderCompiler.MslShader) emit.invoke(null, module.spirv(), 0, Map.of(),
                    Map.of("fragColor", 0, "metallumL8ReactiveMask", 1,
                            GlassOpticsShader.TRANSMISSION_OUTPUT, GlassOpticsShader.INTERMEDIATE_LOCATION), List.of());
            String emitted = GlassOpticsShader.bindTransmissionOutput(msl.source(), true);
            check(GlassOpticsShader.blendMode(emitted) == GlassOpticsShader.BlendMode.PROGRAMMABLE
                            && emitted.contains("metallumL8ReactiveMask [[color(1)]]")
                            && emitted.contains("metallumBoxEmitterCoverageV1(")
                            && emitted.contains("metallumGlassDepthPyramid [[texture(25)]]"),
                    "Glass uses secondary output at color 0 and preserves the Temporal reactive attachment");
        }
    }

    private static void testAmbientPlanarLayout(String source, ShaderDefines defines) throws Exception {
        Method strip = MetalCrossShaderCompiler.class.getDeclaredMethod("withoutExternalShadowSamplers",
                com.mojang.blaze3d.vulkan.glsl.IntermediaryShaderModule.class, com.metallum.client.hdr.HdrShaderFlavor.class);
        strip.setAccessible(true);
        try (var glsl = new com.mojang.blaze3d.vulkan.glsl.GlslCompiler();
             var module = glsl.createIntermediary("ambient_geometry_water_layout",
                     com.mojang.blaze3d.preprocessor.GlslPreprocessor.injectDefines(source, defines), ShaderType.FRAGMENT)) {
            for (var flavor : List.of(com.metallum.client.hdr.HdrShaderFlavor.METALLUM_ADVANCED_AMBIENT_ONLY,
                                      com.metallum.client.hdr.HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE_AMBIENT_ONLY)) {
                var layout = (com.mojang.blaze3d.vulkan.glsl.IntermediaryShaderModule)strip.invoke(null, module, flavor);
                check(layout.samplers().size() == module.samplers().size() - 1 && layout.spirv() == module.spirv(),
                        "ambient water mirror is excluded from game-owned descriptors while retained in SPIR-V");
            }
        }
    }

    /** Reproduce the actual Java pipeline-interface failure, not only standalone SPIRV-Cross. */
    private static void testChestPipelineInterface(String fragment,ShaderDefines defines) throws Exception {
        var compilerType=MetalCrossShaderCompiler.class;
        Method strip=compilerType.getDeclaredMethod("withoutExternalVertexReflectionSamplers",
                com.mojang.blaze3d.vulkan.glsl.IntermediaryShaderModule.class,com.metallum.client.hdr.HdrShaderFlavor.class);
        Method stripShadow=compilerType.getDeclaredMethod("withoutExternalShadowSamplers",
                com.mojang.blaze3d.vulkan.glsl.IntermediaryShaderModule.class,com.metallum.client.hdr.HdrShaderFlavor.class);
        Method add=compilerType.getDeclaredMethod("addToBindGroup",List.class,
                com.mojang.blaze3d.vulkan.glsl.IntermediaryShaderModule.class,com.mojang.blaze3d.pipeline.RenderPipeline.class);
        strip.setAccessible(true);stripShadow.setAccessible(true);add.setAccessible(true);
        var advanced=com.metallum.client.hdr.HdrShaderFlavor.METALLUM_ADVANCED;
        String chest=com.metallum.client.lighting.reflection.geometry.ChestReflectionBindingAbi.SAMPLER;
        try(var glsl=new com.mojang.blaze3d.vulkan.glsl.GlslCompiler();
                var raw=glsl.createIntermediary("chest_actual_pipeline_interface",
                        com.mojang.blaze3d.preprocessor.GlslPreprocessor.injectDefines(fragment,defines),ShaderType.FRAGMENT)) {
            var layout=com.mojang.blaze3d.pipeline.BindGroupLayout.builder();
            boolean foundChest=false;
            for(Object sampler:raw.samplers()) {
                String name=reflectedResourceName(sampler);
                if(name.equals(chest)){foundChest=true;continue;}
                layout.withSampler(name);
            }
            for(Object uniform:raw.uniformBuffers())layout.withUniform(reflectedResourceName(uniform),
                    com.mojang.blaze3d.shaders.UniformType.UNIFORM_BUFFER);
            check(foundChest,"actual patched fragment exposes chest sampler before interface filtering");
            var pipeline=com.mojang.blaze3d.pipeline.RenderPipeline.builder()
                    .withLocation(net.minecraft.resources.Identifier.fromNamespaceAndPath("sodium","pipeline/solid_terrain"))
                    .withVertexShader(net.minecraft.resources.Identifier.fromNamespaceAndPath("sodium","blocks/block_layer_opaque"))
                    .withFragmentShader(net.minecraft.resources.Identifier.fromNamespaceAndPath("sodium","blocks/block_layer_opaque"))
                    .withBindGroupLayout(layout.build())
                    .withVertexBinding(0,com.mojang.blaze3d.vertex.DefaultVertexFormat.POSITION)
                    .withPrimitiveTopology(com.mojang.blaze3d.PrimitiveTopology.TRIANGLES)
                    .withColorTargetState(com.mojang.blaze3d.pipeline.ColorTargetState.DEFAULT).build();
            // Pipeline declares every real fragment resource except the independently borrowed chest atlas.
            boolean rejected=false;
            try{add.invoke(null,new ArrayList<>(),raw,pipeline);}
            catch(java.lang.reflect.InvocationTargetException e){
                rejected=e.getCause() instanceof com.mojang.blaze3d.vulkan.glsl.ShaderCompileException
                        && e.getCause().getMessage().equals("Unable to find shader defined uniform ("+chest+")");
            }
            check(rejected,"regression must reproduce exact packaged undeclared chest uniform error");
            var shadowStripped=(com.mojang.blaze3d.vulkan.glsl.IntermediaryShaderModule)stripShadow.invoke(null,raw,advanced);
            var filtered=(com.mojang.blaze3d.vulkan.glsl.IntermediaryShaderModule)strip.invoke(null,shadowStripped,advanced);
            var entries=new ArrayList<com.mojang.blaze3d.vulkan.VulkanBindGroupLayout.Entry>();
            add.invoke(null,entries,filtered,pipeline);
            check(entries.stream().noneMatch(entry->entry.name().equals(chest)),"borrowed chest never becomes canonical descriptor");
            for(Object sampler:shadowStripped.samplers()) {
                String name=reflectedResourceName(sampler);
                boolean external = name.equals(chest) || name.equals(
                        com.metallum.client.lighting.reflection.geometry.GeometryReflectionEntityTextureArray.GLSL_SAMPLER)
                        || WaterStarReflection.SAMPLER.equals(name)
                        || GeometryWaterRefractionShader.isExternalSampler(name);
                if (external) {
                    check(filtered.samplers().stream().noneMatch(v -> {
                        try { return reflectedResourceName(v).equals(name); } catch(Exception e) { throw new AssertionError(e); }
                    }), "borrowed sampler must be removed from canonical descriptors: " + name);
                } else check(filtered.samplers().stream().anyMatch(v-> {
                    try{return reflectedResourceName(v).equals(name);}catch(Exception e){throw new AssertionError(e);}
                }),"original fragment sampler retained: "+name);
            }
            check(filtered.spirv()==raw.spirv(),"metadata filtering must retain actual SPIR-V named external slot5");
            check(strip.invoke(null,raw,com.metallum.client.hdr.HdrShaderFlavor.LEGACY)==raw,
                    "non-Advanced pipeline interface unchanged");
        }
        String production=Files.readString(Path.of("src/main/java/com/metallum/client/metal/render/MetalCrossShaderCompiler.java"));
        check(production.contains("fragmentLayoutSpirv = withoutExternalVertexReflectionSamplers(fragmentLayoutSpirv, flavor);"),
                "actual compileVariant must apply the tested filter to fragment metadata before addToBindGroup");
    }
    private static String reflectedResourceName(Object resource)throws Exception {
        Method name=resource.getClass().getDeclaredMethod("name");name.setAccessible(true);return (String)name.invoke(resource);
    }
    private static void testConductorSource(String fragment,String main) {
        String helper=fragment.substring(fragment.indexOf("vec3 metallumEvaluateGeometryMaterialEnvironmentV1("),fragment.indexOf("void main("));
        String conductor="if (material.kind == METALLUM_SURFACE_METAL_V1) {\n"
                + "    bodyRetention = vec3(1.0 - material.metalness)\n"
                + "            * (vec3(1.0) - environmentFresnel);\n"
                + "} else if (geometryBodyCoverage > 0.0) {";
        String normalized=helper.replaceAll("\\s+"," ");
        check(normalized.contains(conductor.replaceAll("\\s+"," ")),"conductor body is outside coverage branch and uses Schlick once");
        int at=helper.indexOf("bodyRetention = vec3(1.0 - material.metalness)");
        int end=helper.indexOf(';',at);
        String body=helper.substring(at,end);
        check(!body.contains("firstHit")&&!body.contains("roughness")&&!body.contains("specularScale")&&!body.contains("opticsWeight"),
                "conductor diffuse has no source coverage or rough specular energy dependency");
        check(occurrences(main,"metallumDiffuseWeight = 1.0 - metallumSurfaceMaterial.transmission;")==1,
                "exactly one compensation for existing metalness gate");
        int override=main.indexOf("metallumDiffuseWeight = 1.0 - metallumSurfaceMaterial.transmission;");
        int canonical=main.indexOf("float metallumDiffuseWeight =");
        check(canonical<override&&override<main.indexOf("metallumPreparedAlbedo *= metallumDiffuseWeight;"),
                "metal-only compensation precedes late diffuse multiplication");
        check(main.substring(canonical,override).contains("if (metallumSurfaceMaterial.kind == METALLUM_SURFACE_METAL_V1) {"),
                "canonical dielectric/water gate remains unmodified");
        check(occurrences(main,"color.rgb *= metallumGeometryBodyV2;")==1
                && occurrences(main,"metallumPreparedAlbedo *= metallumGeometryBodyV2;")==1,
                "conductor body reaches both diffuse paths once");
        check(helper.contains("bodyRetention = vec3(1.0) - geometryCoefficient;"),"dielectric hit complement preserved");
        check(helper.contains("bodyRetention = vec3(metallumWaterBodyRetentionV2(")
                        || helper.contains("bodyRetention = vec3(1.0 - max(geometryCoefficient.r,"),
                "water scalar body preserved");
    }
    private static void testNonWaterSharpSource(String fragment) {
        String helper=fragment.substring(fragment.indexOf("vec3 metallumEvaluateGeometryMaterialEnvironmentV1("),fragment.indexOf("void main("));
        check(helper.contains("float sharpSceneWeight = firstHit.a * geometrySceneShare;")
                        && helper.contains("? mix(metallumGeometrySharpSceneWeightV3(material),1.0,geometryRay.puddleCoverage)")
                        && helper.contains(": geometryRay.puddleCoverage;"),
                "ordinary metal/smooth keep their budget; non-intrinsic ground uses only pool scene share");
        check(helper.contains("|| geometryRay.puddleCoverage > 0.0;")
                        && !helper.contains("|| material.wetness > 0.0;"),
                "wet film alone cannot admit geometry traversal");
        check(helper.contains("geometryBodyCoverage *= geometryRay.puddleCoverage;")
                        && helper.contains("* material.specularScale * opticsWeight * geometryBodyCoverage"),
                "non-intrinsic pool body attenuation has the same continuous coverage as source share");
        testPoolCoverageContinuity();
        check(helper.contains("mix(reflectedEnvironment * environmentVisibility,")
                        && helper.contains("firstHit.rgb, sharpSceneWeight);"),
                "unresolved rough energy retains visible broad environment, not white diffuse");
        check((helper.contains("metallumComposeWaterReflectionV2(viewPosition, normal, material.roughness,")
                        && fragment.contains("mix(sky, reflectedScene, hitCoverage)"))
                        || helper.contains("vec3 waterSceneRadiance = firstHit.rgb * mix(0.76, 0.68, geometryRay.waterRain);"),
                "water scene energy follows the shared optics or the diagnostic fallback");
        check(fragment.contains("if (footprintValid && ray.waterReceiver > 0.5 && p0.w <= 0.0")
                        && fragment.contains("&& (sourceFlags & (1 | 8 | 512)) == 0)")
                        && fragment.contains("du *= footprintScale; dv *= footprintScale;"),
                "only water broadens the existing source texture footprint");
        check(occurrences(fragment,"float metallumGeometrySharpSceneWeightV3(")==1,
                "one geometry-only sharp policy helper");
    }
    private static void testGrazingWaterRay(String fragment) {
        int prepare = fragment.indexOf("MetallumGeometryRayV2 metallumGeometryPrepareRayV2(");
        int waterRay = fragment.indexOf("reflectionNormal = metallumWaterTraceNormalV1(", prepare);
        int direction = fragment.indexOf("reflect(-viewDirection, reflectionNormal)", waterRay);
        int derivatives = fragment.indexOf("ray.dxDirection = dFdx(ray.direction)", direction);
        check(prepare >= 0 && waterRay > prepare && direction > waterRay && derivatives > direction
                        && fragment.contains("departureNormal = worldFromView * geometricNormal;")
                        && fragment.contains("float maxSlope = 0.95 * viewUp / (1.0 + sqrt(max(0.0, 1.0 - viewUp * viewUp)));"),
                "top surfaces limit the traced ray before its derivatives and depart from geometric water");

        double grazingElevation = 0.02;
        double extremeTilt = -0.04;
        check(Math.sin(grazingElevation + 2.0 * extremeTilt) < 0.0,
                "unrestricted wave ray reproduces the submerged false hit");
        for (double elevation : new double[]{0.0, 0.002, grazingElevation, 0.15, 0.8, Math.PI * 0.5}) {
            double viewUp = Math.sin(elevation);
            double slopeLimit = 0.95 * viewUp / (1.0 + Math.sqrt(Math.max(0.0, 1.0 - viewUp * viewUp)));
            for (double tilt : new double[]{-0.2, -0.04, -0.001, 0.0, 0.001, 0.04, 0.2}) {
                for (double waveWeight : new double[]{0.0, 0.5, 1.0}) {
                    double slope = Math.tan(tilt) * waveWeight;
                    double boundedSlope = slope * Math.min(1.0, slopeLimit / Math.max(Math.abs(slope), 0.000001));
                    double outgoingElevation = elevation + 2.0 * Math.atan(boundedSlope);
                    check(outgoingElevation >= 0.0, "grazing wave must not send top-surface reflection underwater");
                    if (waveWeight == 1.0 && Math.abs(slope) <= slopeLimit) {
                        check(Math.abs(outgoingElevation - (elevation + 2.0 * tilt)) < 1.0e-12,
                                "resolved wave within the geometric limit keeps its original direction");
                    }
                }
            }
        }
    }

    private static void testLiveWaterMirror(String fragment) {
        int selection = fragment.indexOf("waterMirrorWeight = metallumWaterMirrorWeightV1(");
        int footprint = fragment.indexOf("waterMirrorWeight *= metallumWaterMirrorFootprintWeightV1(", selection);
        int sample = fragment.indexOf("waterMirror = metallumSampleWaterMirrorV1(", footprint);
        int query = fragment.indexOf("if (waterMirrorWeight < 1.0", sample);
        check(selection >= 0 && footprint > selection && sample > footprint && query > sample
                        && fragment.contains("waterMirror.a < 1.0 && metallumGeometryMayFillMirrorV1(geometryRay)"),
                "uncovered or transparent mirror samples keep the Geometry query available");
        check(fragment.contains("* metallumPlanarGeometryBase.planeAndUvScale.zw;")
                        && fragment.contains("min(uv, vec2(1.0) - uv) * extent - radiusInTexels")
                        && !fragment.contains("smoothstep(0.0, 0.025, edge)"),
                "Geometry must address the padded target and only fade at its filter margin");
        check(fragment.contains("&& !(firstHit.a > 0.0 && metallumGeometryHitModelV1(rawHit))"),
                "only a certified model winner replaces mirrored terrain");
        check(fragment.contains("vec3 sceneRadiance = rayShare * firstHit.rgb + waterMirrorWeight * waterMirror.rgb;")
                        && fragment.contains("float mirrorShare = waterMirrorWeight * waterMirror.a;")
                        && fragment.contains("float rayShare = (1.0 - mirrorShare) * firstHit.a;")
                        && fragment.contains("float sceneShare = rayShare + mirrorShare;"),
                "the geometry hit can supply the uncovered portion of a premultiplied mirror sample");
        check(fragment.contains("geometryBodyCoverage = mix(firstHit.a, 1.0, waterMirrorWeight);"),
                "water transmission stays steady when the mirrored scene has a sky gap");
        check(occurrences(fragment, "textureLod(metallumPlanarReflection, uv ") == 4
                        && fragment.contains("textureLod(metallumPlanarReflection, uv, 0.0) * 0.28"),
                "mirror filtering resolves the same center and four outer taps");
    }
    private static void testPoolCoverageContinuity() {
        double filmOnly = com.metallum.client.lighting.reflection.geometry.GeometryPuddleReflectionPolicy.coverage(true,1.0,.4);
        double dry = com.metallum.client.lighting.reflection.geometry.GeometryPuddleReflectionPolicy.coverage(true,0.0,1.0);
        double excluded = com.metallum.client.lighting.reflection.geometry.GeometryPuddleReflectionPolicy.coverage(false,1.0,1.0);
        check(filmOnly==0 && dry==0 && excluded==0,"film/dry/excluded ground cannot trace a pool");
        double infinitesimal=com.metallum.client.lighting.reflection.geometry.GeometryPuddleReflectionPolicy.coverage(true,1.0,.580001);
        double full=com.metallum.client.lighting.reflection.geometry.GeometryPuddleReflectionPolicy.coverage(true,1.0,.82);
        check(infinitesimal>0 && infinitesimal<1e-8 && full==1,"pool admission starts continuously and reaches full coverage");
        // Independent energy expectation: coefficient must tend to zero with pool area,
        // regardless of a valid ray suddenly appearing at the mask boundary.
        for(double coverage:new double[]{0,infinitesimal,.025,.5,1}) {
            for(double confidence:new double[]{0,.5,1}) {
                double physicalCoefficient=.025+(1-.025)*Math.pow(1-.25,5);
                double sceneShare=coverage*confidence;
                double bodyLoss=physicalCoefficient*.78*sceneShare;
                double retainedBody=1-bodyLoss;
                check(sceneShare>=0 && sceneShare<=1 && retainedBody>=0 && retainedBody<=1,
                        "pool hit/missing energy stays bounded");
                check(Math.abs(retainedBody+bodyLoss-1)<1e-12,"pool body is exactly complementary");
                if(coverage==0)check(sceneShare==0 && retainedBody==1,"zero pool preserves diffuse and fallback");
                if(coverage==infinitesimal)check(bodyLoss<1e-8,"mask edge cannot pop diffuse");
            }
        }
    }

    private static void testStyleContract() {
        Set<String> actual=new HashSet<>();for(VisualStyle style:VisualStyle.values())actual.add(style.persistentName());
        Set<String> expected=new HashSet<>(List.of(System.getProperty("metallum.geometry.expectedStyles","vanilla,natural,realism,painterly,twilight").split(",")));
        check(actual.equals(expected),"actual style enum must match requested coverage: actual="+actual+" expected="+expected);
        for(VisualStyle style:VisualStyle.values()) {
            var profile=VisualStyleProfiles.profile(style).water();
            double f0=.0204, noV=.4;
            double fresnel=f0+(1-f0)*Math.pow(1-noV,5);
            double coefficient=fresnel*(1-profile.roughness()*.48);
            double poolF0=.025, poolNoV=.4, poolSpecular=.78;
            double poolFresnel=poolF0+(1-poolF0)*Math.pow(1-poolNoV,5);
            double poolCoefficient=poolFresnel*(1-.06*.48)*poolSpecular;
            check(poolCoefficient>0 && poolCoefficient<=1,"physical pool coefficient admitted independently of artistic water strength under "+style); // Explicit geometry unit scale/body.
            check(coefficient>0 && coefficient<=1,"visible physical coefficient under "+style+" artistic strength="+profile.reflectionStrength());
            double retention=1-coefficient,a=.6;
            check(retention>=0&&retention<=1&&1-(1-a)*retention>=a,"water body and alpha complement "+style);
            // The profile itself remains artistic policy; the geometry helper overrides a local copy only.
            if(style==VisualStyle.VANILLA)check(profile.reflectionStrength()==0 && profile.waveStrength()==0.0f,"Vanilla preserves unmodified water normals");
            if(style==VisualStyle.NATURAL)check(profile.reflectionBodyStrength()==0 && profile.preservesPreReflectionAppearance(),"Natural identity profile remains intact");
        }
        for(double weight:new double[]{0,.025,.5,1}) {
            double coefficient=.8*weight,body=1-coefficient;
            check(Math.abs(body+coefficient-1)<1e-12,"wet optics applied once");
        }
    }
    private static int occurrences(String s,String needle){int count=0,at=0;while((at=s.indexOf(needle,at))>=0){count++;at+=needle.length();}return count;}
    private static void check(boolean condition,String message){if(!condition)throw new AssertionError(message);}
}
