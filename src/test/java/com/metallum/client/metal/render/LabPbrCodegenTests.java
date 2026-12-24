package com.metallum.client.metal.render;

import com.metallum.client.gi.live.GiLiveReceiverShaderPatcher;
import com.metallum.client.hdr.HdrShaderFlavor;
import com.metallum.client.hdr.MetallumMaterialShaderPatcher;
import com.metallum.client.lighting.TerrainEnvironmentSpecialization;
import com.metallum.client.lighting.shader.AdvancedDirectLightingShaderPatcher;
import com.metallum.client.lighting.shader.ReflectionSourceSpecialization;
import com.metallum.client.material.labpbr.LabPbrShaderPatcher;
import com.metallum.client.material.labpbr.ThinSssMode;
import com.metallum.client.renderer.GlobalIlluminationMode;
import com.metallum.client.renderer.LightingModel;
import com.metallum.client.renderer.LightingPreset;
import com.metallum.client.renderer.SunShadowLayout;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.shaders.ShaderType;
import com.mojang.blaze3d.vulkan.VulkanBindGroupLayout;
import com.mojang.blaze3d.vulkan.glsl.GlslCompiler;
import com.mojang.blaze3d.vulkan.glsl.IntermediaryShaderModule;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.resources.Identifier;
import org.lwjgl.util.spvc.Spv;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Actual source pipeline, linked Sodium stages, canonical metadata rebind, and production MSL. */
public final class LabPbrCodegenTests {
    private static final String OPAQUE = "blocks/block_layer_opaque";
    private static final String NORMAL = LabPbrShaderPatcher.NORMAL_SAMPLER;
    private static final String SPECULAR = LabPbrShaderPatcher.SPECULAR_SAMPLER;
    private static final ShaderDefines DEFINES = ShaderDefines.builder()
            .define("USE_VERTEX_COMPRESSION").define("USE_FOG").build();
    private static final ShaderDefines CUTOUT_DEFINES = ShaderDefines.builder()
            .define("USE_VERTEX_COMPRESSION").define("USE_FOG").define("ALPHA_CUTOUT", 0.5F).build();

    public static void main(String[] args) throws Exception {
        boolean geometry = args.length > 0 && args[0].equals("--geometry");
        if (geometry && !com.metallum.client.lighting.reflection.geometry.GeometryReflectionRuntime.layoutEnabled()) {
            throw new AssertionError("geometry child requires -Dmetallum.water_reflection_mode=geometry");
        }
        Path out = Files.createTempDirectory(geometry
                ? "metallum-labpbr-geometry-" : "metallum-labpbr-base-");
        verifyFailClosedAdapters();

        Pair base = preparedPair(OPAQUE, HdrShaderFlavor.METALLUM_ADVANCED);
        verifyShaderSemantics(base.fragment(), geometry);
        compileAndVerifyBindings(base, out.resolve("terrain"), HdrShaderFlavor.METALLUM_ADVANCED, true);

        Pair gi = explicitGiPair();
        check(gi.fragment().contains(GiLiveReceiverShaderPatcher.MARKER), "optional G6 receiver composes with LabPBR");
        compileAndVerifyBindings(gi, out.resolve("terrain-gi"), HdrShaderFlavor.METALLUM_ADVANCED, true);

        Pair temporal = preparedPair(OPAQUE, HdrShaderFlavor.METALLUM_ADVANCED_L6_TEMPORAL);
        check(temporal.fragment().contains("metallumL6TemporalHistorySampler"), "L6 temporal variant retained");
        check(temporal.fragment().contains("metallumLightingPosition, metallumLabPbrShadedNormal, metallumPreparedAlbedo,")
                        && temporal.fragment().contains("metallumL6TemporalResolveRatioV1(")
                        && temporal.fragment().contains("metallumL6TemporalCurrentRatio, metallumLightingPosition, metallumDirectNormal)"),
                "L6 current direct shading uses the LabPBR normal while history validation keeps geometric normal");
        compileAndVerifyBindings(temporal, out.resolve("terrain-temporal"),
                HdrShaderFlavor.METALLUM_ADVANCED_L6_TEMPORAL, true);

        Pair reactive = preparedPair(OPAQUE, HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE);
        check(reactive.fragment().contains("metallumL8ReactiveMask"), "L8 reactive variant retained");
        compileAndVerifyBindings(reactive, out.resolve("terrain-reactive"),
                HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE, true);

        Pair ambient = preparedPair(OPAQUE, HdrShaderFlavor.METALLUM_ADVANCED_AMBIENT_ONLY);
        compileAndVerifyBindings(ambient, out.resolve("terrain-ambient"),
                HdrShaderFlavor.METALLUM_ADVANCED_AMBIENT_ONLY, true);

        Pair cutout = preparedPair(OPAQUE, HdrShaderFlavor.METALLUM_ADVANCED, CUTOUT_DEFINES);
        check(cutout.fragment().contains(LabPbrShaderPatcher.MARKER)
                && cutout.fragment().contains(NORMAL) && cutout.fragment().contains(SPECULAR),
                "opaque and alpha-cutout Sodium variants share the supported LabPBR source path");
        check(cutout.fragment().contains("ALPHA_CUTOUT") && cutout.fragment().contains("discard"),
                "cutout threshold and discard path survive LabPBR transformation");
        compileAndVerifyBindings(cutout, out.resolve("terrain-cutout"),
                HdrShaderFlavor.METALLUM_ADVANCED, true, CUTOUT_DEFINES);

        var low = SunShadowLayout.forPreset(LightingPreset.PERFORMANCE);
        var noReflections = new ReflectionSourceSpecialization.Owners(false, geometry, false, geometry, geometry, false);
        String fallback = prepareFlavorSource(OPAQUE, ShaderType.FRAGMENT,
                HdrShaderFlavor.METALLUM_ADVANCED, DEFINES, low, noReflections, false);
        check(fallback.contains("const int cascadeCount = 2;")
                        && !fallback.contains("return lit * (1.0 / 9.0);"),
                "Low compiles only two cascades and a single shadow comparison");
        check(!fallback.contains("uniform sampler2D " + NORMAL),
                "fallback variant does not declare the authored normal atlas");
        compileAndVerifyBindings(new Pair(OPAQUE, base.vertex(), fallback), out.resolve("terrain-low-fallback"),
                HdrShaderFlavor.METALLUM_ADVANCED, false, false, DEFINES);
        verifyThinSssModes(base.vertex(), fallback, false, out);
        String beforeMaps = prepareFlavorSource(OPAQUE, ShaderType.FRAGMENT,
                HdrShaderFlavor.METALLUM_ADVANCED, DEFINES, null, null, false);
        verifyThinSssModes(base.vertex(), beforeMaps, true, out);
        String fallbackMsl = Files.readString(out.resolve("terrain-low-fallback.fragment.metal"));
        check(!fallbackMsl.contains("metallumSunShadow2 [[texture(15)]]"),
                "two-cascade binding is absent from the emitted MSL");
        if (!geometry) {
            check(!fallbackMsl.contains("metallumTraceScreenSpaceReflectionV1"),
                    "disabled legacy SSR is absent from the emitted MSL");
            String zeroSky = prepareFlavorSource(OPAQUE, ShaderType.FRAGMENT,
                    HdrShaderFlavor.METALLUM_ADVANCED_ZERO_SKY, DEFINES, low, noReflections, false);
            compileAndVerifyBindings(new Pair(OPAQUE, base.vertex(), zeroSky), out.resolve("terrain-low-zero-sky"),
                    HdrShaderFlavor.METALLUM_ADVANCED_ZERO_SKY, false, false, DEFINES);
            Path vertex = out.resolve("terrain-low-zero-sky.vertex.metal");
            Path fragment = out.resolve("terrain-low-zero-sky.fragment.metal");
            var vertexLocations = stageLocations(Files.readString(vertex));
            stageLocations(Files.readString(fragment)).forEach((location, input) ->
                    check(input.equals(vertexLocations.get(location)),
                            "zero-sky fragment location " + location + " changed the vertex interface"));
        }

        if (!geometry) {
            ProcessBuilder child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-Dmetallum.water_reflection_mode=geometry", "-cp", System.getProperty("java.class.path"),
                    LabPbrCodegenTests.class.getName(), "--geometry");
            child.inheritIO();
            Process process = child.start();
            if (!process.waitFor(180, java.util.concurrent.TimeUnit.SECONDS)) {
                process.destroyForcibly(); throw new AssertionError("geometry codegen child timed out");
            }
            check(process.exitValue() == 0, "geometry mode source and codegen child");
        }
        System.out.println("LABPBR_CODEGEN PASS mode=" + (geometry ? "geometry" : "base")
                + " variants=base,GI,temporal,reactive,ambient,cutout linked_stages=true");
    }

    private record Pair(String path, String vertex, String fragment) {}

    private static void verifyThinSssModes(String vertex, String source, boolean authoredMaps, Path out)
            throws Exception {
        Method patch = LabPbrShaderPatcher.class.getDeclaredMethod(
                "patchTerrainFragment", String.class, ThinSssMode.class, boolean.class);
        patch.setAccessible(true);
        var sun = (LabPbrShaderPatcher.Result) patch.invoke(null, source, ThinSssMode.SUN, authoredMaps);
        var all = (LabPbrShaderPatcher.Result) patch.invoke(null, source, ThinSssMode.ALL, authoredMaps);
        check(sun.success() && all.success(), "Thin SSS generation: " + sun.failureReason() + all.failureReason());
        String local = "metallumPreparedAlbedo, metallumLabPbrSssWeightV1);";
        check(all.source().contains(local) && sun.source().contains("metallumThinSssWeight * metallumBackCelestial")
                        && sun.source().equals(all.source().replace(local, "metallumPreparedAlbedo);")),
                "Sun-only must retain celestial transmission and one-sided local lighting");
        String prefix = authoredMaps ? "terrain-maps-thin-sss" : "terrain-low-thin-sss";
        compileAndVerifyBindings(new Pair(OPAQUE, vertex, all.source()), out.resolve(prefix),
                HdrShaderFlavor.METALLUM_ADVANCED, authoredMaps, true, DEFINES);
        compileAndVerifyBindings(new Pair(OPAQUE, vertex, sun.source()), out.resolve(prefix + "-sun"),
                HdrShaderFlavor.METALLUM_ADVANCED, authoredMaps, true, DEFINES);
    }

    private static Map<Integer, String> stageLocations(String source) {
        var locations = new java.util.HashMap<Integer, String>();
        var fields = java.util.regex.Pattern.compile(
                "(?m)^\\s*(\\w+ \\w+) \\[\\[user\\(locn(\\d+)\\)").matcher(source);
        while (fields.find()) {
            locations.put(Integer.parseInt(fields.group(2)), fields.group(1));
        }
        check(!locations.isEmpty(), "MSL stage location declarations are present");
        return locations;
    }

    private static Pair preparedPair(String path, HdrShaderFlavor flavor) throws Exception {
        return preparedPair(path, flavor, DEFINES);
    }

    private static Pair preparedPair(String path, HdrShaderFlavor flavor, ShaderDefines defines) throws Exception {
        return new Pair(path, prepareFlavorSource(path, ShaderType.VERTEX, flavor, defines),
                prepareFlavorSource(path, ShaderType.FRAGMENT, flavor, defines));
    }

    /** Exercise the source transform the renderer actually calls, including the LabPBR call site. */
    private static String prepareFlavorSource(String path, ShaderType stage, HdrShaderFlavor flavor) throws Exception {
        return prepareFlavorSource(path, stage, flavor, DEFINES);
    }

    private static String prepareFlavorSource(String path, ShaderType stage, HdrShaderFlavor flavor,
            ShaderDefines defines) throws Exception {
        return prepareFlavorSource(path, stage, flavor, defines, null, null, true);
    }

    private static String prepareFlavorSource(String path, ShaderType stage, HdrShaderFlavor flavor,
            ShaderDefines defines, SunShadowLayout.Budget budget, ReflectionSourceSpecialization.Owners reflections,
            boolean authoredMaps) throws Exception {
        String name = "sodium";
        MetallumMaterialShaderPatcher.Stage materialStage = stage == ShaderType.VERTEX
                ? MetallumMaterialShaderPatcher.Stage.VERTEX : MetallumMaterialShaderPatcher.Stage.FRAGMENT;
        Method preprocess = RealWorldVertexReflectionTests.class.getDeclaredMethod("preprocess", String.class,
                String.class, MetallumMaterialShaderPatcher.Stage.class);
        preprocess.setAccessible(true);
        String raw = (String) preprocess.invoke(null, name, path, materialStage);
        Class<?> keyType = Class.forName("com.metallum.client.metal.render.MetalDevice$ShaderCompilationKey");
        Constructor<?> constructor = keyType.getDeclaredConstructor(Identifier.class, ShaderType.class,
                ShaderDefines.class, HdrShaderFlavor.class, SunShadowLayout.Budget.class,
                ReflectionSourceSpecialization.Owners.class, boolean.class, boolean.class);
        constructor.setAccessible(true);
        Object key = constructor.newInstance(Identifier.fromNamespaceAndPath(name, path), stage, defines, flavor,
                budget, reflections, authoredMaps, false);
        Method prepare = MetalDevice.class.getDeclaredMethod("prepareFlavorSource", keyType, String.class);
        prepare.setAccessible(true);
        return (String) prepare.invoke(null, key, raw);
    }

    /** GI is startup-gated in the real app; keep one explicit policy fixture for that optional branch. */
    private static Pair explicitGiPair() throws Exception {
        String path = OPAQUE;
        Method preprocess = RealWorldVertexReflectionTests.class.getDeclaredMethod("preprocess", String.class,
                String.class, MetallumMaterialShaderPatcher.Stage.class);
        preprocess.setAccessible(true);
        String rawVertex = (String) preprocess.invoke(null, "sodium", path, MetallumMaterialShaderPatcher.Stage.VERTEX);
        String rawFragment = (String) preprocess.invoke(null, "sodium", path, MetallumMaterialShaderPatcher.Stage.FRAGMENT);
        var materialVertex = MetallumMaterialShaderPatcher.patch("sodium", path,
                MetallumMaterialShaderPatcher.Stage.VERTEX, rawVertex);
        check(materialVertex.success(), "explicit GI vertex material adapter: " + materialVertex.failureReason());
        var advancedVertex = AdvancedDirectLightingShaderPatcher.patch("sodium", path,
                MetallumMaterialShaderPatcher.Stage.VERTEX, LightingModel.ADVANCED,
                materialVertex.source(), TerrainEnvironmentSpecialization.FULL, false);
        check(advancedVertex.success(), "explicit GI vertex Advanced adapter: " + advancedVertex.failureReason());
        var giVertex = GiLiveReceiverShaderPatcher.patch(GiLiveReceiverShaderPatcher.Stage.VERTEX,
                advancedVertex.source(), GlobalIlluminationMode.DYNAMIC);
        check(giVertex.success(), "explicit G6 vertex adapter: " + giVertex.failureReason());
        var labVertex = LabPbrShaderPatcher.patch("sodium", path,
                MetallumMaterialShaderPatcher.Stage.VERTEX, giVertex.source());
        check(labVertex.success(), "LabPBR linked vertex pass-through: " + labVertex.failureReason());
        var material = MetallumMaterialShaderPatcher.patch("sodium", path,
                MetallumMaterialShaderPatcher.Stage.FRAGMENT, rawFragment);
        check(material.success(), "explicit GI material adapter: " + material.failureReason());
        var advanced = AdvancedDirectLightingShaderPatcher.patch("sodium", path,
                MetallumMaterialShaderPatcher.Stage.FRAGMENT, LightingModel.ADVANCED,
                material.source(), TerrainEnvironmentSpecialization.FULL, false);
        check(advanced.success(), "explicit GI Advanced adapter: " + advanced.failureReason());
        var gi = GiLiveReceiverShaderPatcher.patch(GiLiveReceiverShaderPatcher.Stage.FRAGMENT,
                advanced.source(), GlobalIlluminationMode.DYNAMIC);
        check(gi.success(), "explicit G6 adapter: " + gi.failureReason());
        var lab = LabPbrShaderPatcher.patch("sodium", path,
                MetallumMaterialShaderPatcher.Stage.FRAGMENT, gi.source());
        check(lab.success(), "LabPBR after explicit G6: " + lab.failureReason());
        check(rawVertex.contains("void main") && labVertex.source().contains("METALLUM_ADVANCED_DIRECT_LIGHTING_V1")
                        && labVertex.source().contains(GiLiveReceiverShaderPatcher.MARKER),
                "real Sodium vertex source has linked Advanced and G6 transformations");
        return new Pair(path, labVertex.source(), lab.source());
    }

    private static void verifyShaderSemantics(String source, boolean geometry) {
        check(source.contains("layout(binding = 3) uniform sampler2D " + NORMAL)
                && source.contains("layout(binding = 4) uniform sampler2D " + SPECULAR),
                "LabPBR sampler ABI in actual source output");
        check(source.contains("metallumLabPbrPresence == 85") && source.contains("metallumLabPbrPresence == 170")
                && source.contains("metallumLabPbrPresence == 255"), "sidecar presence states");
        check(source.contains("if (metallumLabPbrHasSpecular) {")
                && source.contains("metallumApplyLabPbrSpecularV1"), "specular override remains presence-gated");
        check(source.contains("metallumResolveSurfaceMaterialV1(")
                && source.contains("fallbackF0") && source.contains("labPbrMetalF0"),
                "existing heuristic material and F0 fallback remain available");
        check(source.contains("labPbrRoughness") && source.contains("wetFilm")
                && source.contains("material.wetness"),
                "LabPBR roughness keeps the existing wet response");
        check(source.contains("metallumLabPbrMetalF0V1(f0Code) * albedo")
                && source.contains("(f0Code < 230 || f0Code > 237)")
                && source.contains("material.labPbrMetalF0 = albedo"),
                "predefined conductors tint by albedo and reserved codes fall back to authored albedo F0");
        check(source.contains("transparentPolicy ? fallbackKind : metal")
                && !source.contains("if (material.kind == METALLUM_SURFACE_WATER_V1) return;"),
                "water and glass retain their block classification while accepting LabPBR roughness/F0");
        if (geometry) {
            check(!source.contains("color.rgb *= 1.0 - metallumSurfaceMaterial.metalness;")
                    && source.contains("color.rgb *= metallumGeometryBodyV2;"),
                    "Geometry keeps its own conductor body response without double attenuation");
        } else {
            check(source.contains("color.rgb *= 1.0 - metallumSurfaceMaterial.metalness;")
                    && source.contains("metallumDiffuseWeight = (1.0 - metallumSurfaceMaterial.metalness)"),
                    "LabPBR conductors suppress legacy base/diffuse energy before specular additions");
        }
        check(source.contains("metallumLabPbrAmbientOcclusionV1 = metallumLabPbrHasNormal")
                && source.contains("? clamp(metallumLabPbrNormalSample.b, 0.0, 1.0) : 1.0"),
                "absent normal map uses neutral AO");
        check(source.contains("metallumLabPbrTangentNormalV1") && source.contains("dFdx(viewPosition)")
                && source.contains("metallumLabPbrDuvDxV1 = dFdx(v_TexCoord)")
                && source.contains("metallumLabPbrDuvDyV1 = dFdy(v_TexCoord)"),
                "mapped normal derives a tangent frame from position and UV gradients");
        int mappedCall = source.indexOf("metallumLabPbrMappedNormal = metallumLabPbrTangentNormalV1(");
        int presenceBranch = source.indexOf("if (metallumLabPbrHasNormal)");
        check(mappedCall > 0 && (presenceBranch < 0 || mappedCall < presenceBranch),
                "normal-map derivative call is evaluated before any presence branch");
        int helperStart = source.indexOf("vec3 metallumLabPbrTangentNormalV1(");
        int firstDerivative = source.indexOf("dFdx(viewPosition)", helperStart);
        int singularGuard = source.indexOf("abs(determinant)", firstDerivative);
        check(helperStart >= 0 && firstDerivative > helperStart && singularGuard > firstDerivative,
                "tangent derivatives are captured before divergent singularity handling");
        check(source.contains("metallumLabPbrEmissionCode < 255")
                && source.contains("metallumLabPbrEmissionStrength")
                && source.contains("color.rgb = max(color.rgb, metallumUnlitBase"),
                "LabPBR emission remains gated and preserves brighter existing radiance");
        check(source.contains("if (metallumWaterSurface) metallumLabPbrShadedNormal = metallumWaterWaveNormal;"),
                "the animated water normal does not overwrite mapped normals on dry materials");
        if (geometry) {
            check(source.contains("metallumGeometryTraceV1(") && source.contains("metallumGeometrySourceSampleV3("),
                    "geometry reflection shader remains in the real prepared source");
            int rayPrepare = source.indexOf("metallumGeometryPrepareRayV2(", source.indexOf("void main("));
            int rayEnd = source.indexOf(");", rayPrepare);
            check(rayPrepare > mappedCall && rayEnd > rayPrepare
                            && source.substring(rayPrepare, rayEnd)
                            .contains("metallumWaterSurface ? metallumWaterWaveNormal : metallumLabPbrShadedNormal,\n"
                                    + "            metallumLabPbrGeometricNormalV1, metallumSurfaceMaterial"),
                    "Geometry rays use the water wave or mapped receiver normal and retain a geometric plane normal");
            check(source.contains("vec3 departureNormal = metallumLabPbrHasNormalV1\n"
                            + "        ? metallumSafeNormalV1(worldFromView * geometricNormal) : worldNormal;"),
                    "mapped Geometry receivers bias the ray origin along the geometric surface");
            check(source.contains("metallumLabPbrSampleV1(metallumLabPbrNormal, uvLight.xy, du, dv)")
                    && source.contains("metallumLabPbrSampleV1(metallumLabPbrSpecular")
                    && source.contains("labPbrSourceAo") && source.contains("labPbrSourceEmission"),
                    "Geometry source shading consumes sidecar AO and emission through shared explicit-LOD sampling");
        }
    }

    private static void verifyFailClosedAdapters() {
        String incompleteSource = "#version 430\nvoid main() { }\n";
        var incomplete = LabPbrShaderPatcher.patchTerrainFragment(incompleteSource);
        check(!incomplete.success() && incomplete.source().equals(incompleteSource),
                "unsupported source fails closed without partial edits");
        var noOp = LabPbrShaderPatcher.patch("minecraft", "rendertype_entity_cutout",
                MetallumMaterialShaderPatcher.Stage.FRAGMENT, incompleteSource);
        check(noOp.success() && noOp.source().equals(incompleteSource), "non-terrain path remains unchanged");
    }

    private static void compileAndVerifyBindings(Pair sources, Path outputBase, HdrShaderFlavor flavor,
            boolean expectLabPbr) throws Exception {
        compileAndVerifyBindings(sources, outputBase, flavor, expectLabPbr, DEFINES);
    }

    private static void compileAndVerifyBindings(Pair sources, Path outputBase, HdrShaderFlavor flavor,
            boolean expectLabPbr, ShaderDefines defines) throws Exception {
        compileAndVerifyBindings(sources, outputBase, flavor, expectLabPbr, expectLabPbr, defines);
    }

    private static void compileAndVerifyBindings(Pair sources, Path outputBase, HdrShaderFlavor flavor,
            boolean expectNormal, boolean expectSpecular, ShaderDefines defines) throws Exception {
        try (GlslCompiler compiler = new GlslCompiler();
             IntermediaryShaderModule vertexRaw = compiler.createIntermediary("labpbr_vertex",
                     com.mojang.blaze3d.preprocessor.GlslPreprocessor.injectDefines(sources.vertex(), defines), ShaderType.VERTEX);
             IntermediaryShaderModule fragmentRaw = compiler.createIntermediary("labpbr_fragment",
                     com.mojang.blaze3d.preprocessor.GlslPreprocessor.injectDefines(sources.fragment(), defines), ShaderType.FRAGMENT)) {
            check(vertexRaw != IntermediaryShaderModule.INVALID && fragmentRaw != IntermediaryShaderModule.INVALID,
                    "linked patched GLSL stages compile to SPIR-V");
            IntermediaryShaderModule vertexLayout = invokeFilter(vertexRaw,
                    "withoutExternalVertexReflectionSamplers", flavor);
            IntermediaryShaderModule fragmentShadowFiltered = invokeFilter(fragmentRaw,
                    "withoutExternalShadowSamplers", flavor);
            IntermediaryShaderModule fragmentTemporalFiltered = invokeFilter(fragmentShadowFiltered,
                    "withoutExternalL6TemporalResources", flavor);
            IntermediaryShaderModule fragmentLayout = invokeFilter(fragmentTemporalFiltered,
                    "withoutExternalVertexReflectionSamplers", flavor);
            check(hasSampler(fragmentRaw, NORMAL) == expectNormal && hasSampler(fragmentRaw, SPECULAR) == expectSpecular,
                    "LabPBR SPIR-V samplers match the target-path policy");
            check(!hasSampler(fragmentLayout, NORMAL) && !hasSampler(fragmentLayout, SPECULAR),
                    "external LabPBR samplers stay out of Mojang canonical metadata");

            RenderPipeline pipeline = pipelineFor(vertexRaw, fragmentRaw, sources.path());
            Method add = MetalCrossShaderCompiler.class.getDeclaredMethod("addToBindGroup", List.class,
                    IntermediaryShaderModule.class, RenderPipeline.class);
            add.setAccessible(true);
            List<VulkanBindGroupLayout.Entry> canonical = new ArrayList<>();
            add.invoke(null, canonical, vertexLayout, pipeline);
            add.invoke(null, canonical, fragmentLayout, pipeline);
            MetalCrossShaderCompiler.canonicalizeLayoutEntries(canonical);
            check(canonical.stream().noneMatch(e -> e.name().equals(NORMAL) || e.name().equals(SPECULAR)),
                    "LabPBR resources absent from canonical bind group");
            if (expectSpecular) {
                boolean rejected = false;
                try { add.invoke(null, new ArrayList<>(), fragmentRaw, pipeline); }
                catch (java.lang.reflect.InvocationTargetException error) {
                    Throwable cause = error.getCause();
                    rejected = cause instanceof com.mojang.blaze3d.vulkan.glsl.ShaderCompileException
                            && cause.getMessage().contains("Unable to find shader defined uniform (metallumLabPbr");
                }
                check(rejected, "unfiltered LabPBR samplers reproduce undeclared Mojang resource failure");
            }

            List<String> vertexOutputs = variableNames(vertexRaw.outputs());
            vertexLayout.rebind(tolerateInputs(MetalPipelineSupport.vertexAttributeNames(pipeline), vertexLayout.inputs()), canonical);
            fragmentLayout.rebind(tolerateInputs(vertexOutputs, fragmentLayout.inputs()), canonical);
            String vertexMsl = productionMsl(vertexRaw.spirv(), canonical.size(), vertexAttributeFormats(pipeline), Map.of());
            Map<String, Integer> remap = outputRemap(flavor);
            String fragmentMsl = productionMsl(fragmentRaw.spirv(), canonical.size(), Map.of(),
                    signedLocations(variableNames(fragmentRaw.outputs()), remap));
            if (flavor == HdrShaderFlavor.METALLUM_ADVANCED
                    || flavor == HdrShaderFlavor.METALLUM_ADVANCED_ZERO_SKY
                    || flavor == HdrShaderFlavor.METALLUM_ADVANCED_L6_TEMPORAL
                    || flavor == HdrShaderFlavor.METALLUM_ADVANCED_AMBIENT_ONLY
                    || flavor == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE
                    || flavor == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE_AMBIENT_ONLY) {
                fragmentMsl = (String) invokeStatic(MetalCrossShaderCompiler.class,
                        "preserveVoxelShadowTraversalLoop", new Class<?>[]{String.class}, fragmentMsl);
            }
            if (expectNormal) {
                com.metallum.client.material.labpbr.LabPbrBindingAbi.validateMsl(fragmentMsl);
                check(fragmentMsl.contains(NORMAL + " [[texture(3)]]")
                                && fragmentMsl.contains(NORMAL + "Smplr [[sampler(3)]]"),
                        "production MSL maps normal atlas to slot3");
                check(fragmentMsl.contains(SPECULAR + " [[texture(4)]]")
                                && fragmentMsl.contains(SPECULAR + "Smplr [[sampler(4)]]"),
                        "production MSL maps specular atlas to slot4");
            } else if (expectSpecular) {
                com.metallum.client.material.labpbr.LabPbrBindingAbi.validateSpecularOnlyMsl(fragmentMsl);
            }
            if (flavor == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE) {
                invokeStatic(MetalCrossShaderCompiler.class, "validateL8ReactiveMslOutputs",
                        new Class<?>[]{String.class}, fragmentMsl);
            } else if (flavor == HdrShaderFlavor.METALLUM_ADVANCED_L6_TEMPORAL) {
                invokeStatic(MetalCrossShaderCompiler.class, "validateL6TemporalMslOutputs",
                        new Class<?>[]{String.class}, fragmentMsl);
            }
            check(vertexMsl.contains("vertex ") && fragmentMsl.contains("fragment "),
                    "production MSL emits both linked stages");
            Files.createDirectories(outputBase.getParent());
            Files.writeString(outputBase.resolveSibling(outputBase.getFileName() + ".vertex.glsl"), sources.vertex());
            Files.writeString(outputBase.resolveSibling(outputBase.getFileName() + ".fragment.glsl"), sources.fragment());
            Files.writeString(outputBase.resolveSibling(outputBase.getFileName() + ".vertex.metal"), vertexMsl);
            Files.writeString(outputBase.resolveSibling(outputBase.getFileName() + ".fragment.metal"), fragmentMsl);
        }
    }

    private static RenderPipeline pipelineFor(IntermediaryShaderModule vertex,
            IntermediaryShaderModule fragment, String path) throws Exception {
        var layout = com.mojang.blaze3d.pipeline.BindGroupLayout.builder();
        Set<String> samplerNames = new LinkedHashSet<>();
        Set<String> uniformNames = new LinkedHashSet<>();
        Set<String> texelBufferNames = new LinkedHashSet<>();
        for (IntermediaryShaderModule module : List.of(vertex, fragment)) {
            for (Object sampler : module.samplers()) {
                String name = resourceName(sampler);
                if (name.equals(NORMAL) || name.equals(SPECULAR)) continue;
                int dimensions = (int) invokeNoArgs(sampler, "dimensions");
                if (dimensions == Spv.SpvDimBuffer) texelBufferNames.add(name);
                else samplerNames.add(name);
            }
            for (Object uniform : module.uniformBuffers()) uniformNames.add(resourceName(uniform));
        }
        for (String name : samplerNames) layout.withSampler(name);
        for (String name : uniformNames) layout.withUniform(name,
                com.mojang.blaze3d.shaders.UniformType.UNIFORM_BUFFER);
        for (String name : texelBufferNames) layout.withUniform(name,
                com.mojang.blaze3d.shaders.UniformType.TEXEL_BUFFER, com.mojang.blaze3d.GpuFormat.R32_SINT);
        VertexFormat compact = (VertexFormat) Class.forName(
                "net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.impl.CompactChunkVertex")
                .getField("VERTEX_FORMAT").get(null);
        return RenderPipeline.builder()
                .withLocation(Identifier.fromNamespaceAndPath("sodium", "pipeline/labpbr_codegen"))
                .withVertexShader(Identifier.fromNamespaceAndPath("sodium", path))
                .withFragmentShader(Identifier.fromNamespaceAndPath("sodium", path))
                .withBindGroupLayout(layout.build())
                .withVertexBinding(0, compact)
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                .withColorTargetState(ColorTargetState.DEFAULT).build();
    }

    private static String productionMsl(ByteBuffer spirv, int bindings, Map<String, ?> formats,
            Map<String, Integer> outputs) throws Exception {
        Method method = MetalCrossShaderCompiler.class.getDeclaredMethod("spirvToMsl", ByteBuffer.class,
                int.class, Map.class, Map.class, List.class);
        method.setAccessible(true);
        Object result = method.invoke(null, spirv, bindings, formats, outputs, List.of());
        return (String) invokeNoArgs(result, "source");
    }

    private static IntermediaryShaderModule invokeFilter(IntermediaryShaderModule module, String method,
            HdrShaderFlavor flavor) throws Exception {
        Method filter = MetalCrossShaderCompiler.class.getDeclaredMethod(method,
                IntermediaryShaderModule.class, HdrShaderFlavor.class);
        filter.setAccessible(true);
        return (IntermediaryShaderModule) filter.invoke(null, module, flavor);
    }

    private static List<String> tolerateInputs(List<String> provided, List<?> shaderInputs) throws Exception {
        Method method = MetalCrossShaderCompiler.class.getDeclaredMethod("tolerateUnprovidedInputs", List.class, List.class);
        method.setAccessible(true);
        return (List<String>) method.invoke(null, provided, shaderInputs);
    }

    private static List<String> variableNames(List<?> variables) throws Exception {
        List<String> result = new ArrayList<>(variables.size());
        for (Object variable : variables) result.add(resourceName(variable));
        return result;
    }

    private static Map<String, ?> vertexAttributeFormats(RenderPipeline pipeline) throws Exception {
        Method method = MetalCrossShaderCompiler.class.getDeclaredMethod("vertexAttributeFormats", RenderPipeline.class);
        method.setAccessible(true);
        return (Map<String, ?>) method.invoke(null, pipeline);
    }

    private static Map<String, Integer> outputRemap(HdrShaderFlavor flavor) throws Exception {
        String field = flavor == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE
                ? "L8_REACTIVE_OUTPUT_LOCATIONS"
                : flavor == HdrShaderFlavor.METALLUM_ADVANCED_L6_TEMPORAL ? "L6_TEMPORAL_OUTPUT_LOCATIONS" : null;
        if (field == null) return Map.of();
        var value = MetalCrossShaderCompiler.class.getDeclaredField(field);
        value.setAccessible(true);
        return (Map<String, Integer>) value.get(null);
    }

    private static Map<String, Integer> signedLocations(List<String> outputs, Map<String, Integer> ordinary)
            throws Exception {
        Method method = SignedMetalLabOutputs.class.getDeclaredMethod("locations", List.class, Map.class);
        method.setAccessible(true);
        return (Map<String, Integer>) method.invoke(null, outputs, ordinary);
    }

    private static boolean hasSampler(IntermediaryShaderModule module, String name) throws Exception {
        for (Object sampler : module.samplers()) if (resourceName(sampler).equals(name)) return true;
        return false;
    }

    private static String resourceName(Object resource) throws Exception {
        return (String) invokeNoArgs(resource, "name");
    }

    private static Object invokeNoArgs(Object target, String methodName) throws Exception {
        Method method = target.getClass().getDeclaredMethod(methodName);
        method.setAccessible(true);
        return method.invoke(target);
    }

    private static Object invokeStatic(Class<?> owner, String methodName, Class<?>[] parameterTypes,
            Object... arguments) throws Exception {
        Method method = owner.getDeclaredMethod(methodName, parameterTypes);
        method.setAccessible(true);
        return method.invoke(null, arguments);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
