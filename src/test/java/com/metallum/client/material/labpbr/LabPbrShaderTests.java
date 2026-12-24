package com.metallum.client.material.labpbr;

import com.metallum.client.hdr.MetallumMaterialShaderPatcher;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** CPU reference contracts for LabPBR channels, fallback behavior and derivative tangent frames. */
public final class LabPbrShaderTests {
    private LabPbrShaderTests() {}

    public static void main(String[] args) {
        testAbsentMapsRetainTheCallerSource();
        testSpecularChannelDecoding();
        testThinSubsurfaceBlueMappingAndCelestialSplit();
        testBaselinePerAtlasSamplerBindings();
        testThinSssDefaultTargetsWhenServerOmitsMetallumTag();
        testThinSssAtlasAllocationPlans();
        testThinSssModelGraphAndLifecyclePolicies();
        testWetFilmUsesPorosity();
        testTangentFramesForRotatedMirroredAndBackFacingSurfaces();
    }

    private static void testAbsentMapsRetainTheCallerSource() {
        require(!LabPbrFormat.hasNormal(0) && !LabPbrFormat.hasSpecular(0)
                        && LabPbrFormat.hasNormal(LabPbrFormat.BOTH_PRESENT)
                        && LabPbrFormat.hasSpecular(LabPbrFormat.BOTH_PRESENT),
                "the empty atlas marker must select the existing heuristic fallback");
        String source = "#version 330\nvoid main() {}\n";
        var nonTerrain = LabPbrShaderPatcher.patch("minecraft", "core/entity",
                MetallumMaterialShaderPatcher.Stage.FRAGMENT, source);
        require(nonTerrain.success() && nonTerrain.source().equals(source),
                "non-terrain shaders must pass through byte-for-byte");
        var unsupportedTerrain = LabPbrShaderPatcher.patch("sodium", "blocks/block_layer_opaque",
                MetallumMaterialShaderPatcher.Stage.FRAGMENT, source);
        require(!unsupportedTerrain.success() && unsupportedTerrain.source().equals(source),
                "a stale terrain source must fail closed without mutation");
    }

    private static void testSpecularChannelDecoding() {
        require(close(decodeWetRoughness(0.75f, 0.0f, 0.0f), 0.25f),
                "dry perceptual roughness should map to 1 - smoothness");
        require(close(decodeDielectricF0(10), 10.0f / 255.0f),
                "LabPBR 1.3 dielectric F0 is stored linearly in G");
        require(isMetalF0Code(230) && isMetalF0Code(255) && !isMetalF0Code(229),
                "LabPBR metal IDs must begin at 230");
        float[] gold = hardcodedMetalF0(231);
        require(gold != null && close(gold[0], 0.9442f) && close(gold[1], 0.7761f)
                        && close(gold[2], 0.3734f),
                "gold F0 should use the N/K-derived colored conductor values");
        float[] albedo = {0.8f, 0.4f, 0.2f};
        float[] tintedGold = labPbrMetalF0(231, albedo);
        require(tintedGold != null && close(tintedGold[0], gold[0] * albedo[0])
                        && close(tintedGold[1], gold[1] * albedo[1])
                        && close(tintedGold[2], gold[2] * albedo[2]),
                "predefined LabPBR conductor F0 is tinted by the authored albedo");
        require(hardcodedMetalF0(255) == null,
                "custom metal ID uses the albedo as F0 instead of a predefined table");
        float[] reserved = labPbrMetalF0(241, albedo);
        float[] custom = labPbrMetalF0(255, albedo);
        require(reserved != null && custom != null && close(reserved[0], albedo[0])
                        && close(custom[2], albedo[2]),
                "reserved metal IDs and custom metal use albedo F0 fallback");
        require(close(decodePorosity(64.0f / 255.0f), 1.0f)
                        && close(decodePorosity(65.0f / 255.0f), 0.0f),
                "LabPBR SSS codes must never leak into the porosity response");
        require(close(decodeEmissionStrength(254), 4.0f)
                        && close(decodeEmissionStrength(255), 0.0f),
                "specular alpha 254 is full emission and 255 means no emission");
    }

    private static void testWetFilmUsesPorosity() {
        float dry = decodeWetRoughness(0.50f, 0.0f, 0.0f);
        float nonporousWet = decodeWetRoughness(0.50f, 1.0f, 0.0f);
        float porousWet = decodeWetRoughness(0.50f, 1.0f, 1.0f);
        require(close(dry, 0.50f) && close(nonporousWet, 0.14f) && close(porousWet, 0.50f),
                "nonporous wet film smooths while porous material retains authored roughness");
    }

    private static void testThinSubsurfaceBlueMappingAndCelestialSplit() {
        require(close(LabPbrFormat.decodeSubsurfaceWeight(64), 0.0f),
                "the top porosity code must not create SSS");
        require(close(LabPbrFormat.decodeSubsurfaceWeight(65), 0.0f),
                "LabPBR SSS code 65 is the zero point");
        require(Math.abs(LabPbrFormat.decodeSubsurfaceWeight(66)
                        - LabPbrFormat.SSS_MAX_WEIGHT / 190.0f) < 1.0e-6f,
                "LabPBR SSS increments must map linearly from code 65");
        int tiedPorosityMip = LabPbrMipmaps.specularMipPixel(
                0xff000040, 0xff000040, 0xff0000ff, 0xff0000ff);
        int sssMajorityMip = LabPbrMipmaps.specularMipPixel(
                0xff000040, 0xff0000ff, 0xff0000ff, 0xff0000ff);
        require((tiedPorosityMip & 0xff) == 64 && (sssMajorityMip & 0xff) == 255,
                "material mips choose one side of the porosity/SSS boundary without averaging across ranges");
        require(close(LabPbrFormat.decodeSubsurfaceWeight(255), LabPbrFormat.SSS_MAX_WEIGHT)
                        && close(LabPbrFormat.decodeSubsurfaceWeight(256), 0.0f),
                "SSS must clamp at its configured cap and reject out-of-range byte values");
        require(close(LabPbrFormat.decodeSubsurfaceWeight(255, 0.5f), 0.30f)
                        && close(LabPbrFormat.decodeSubsurfaceWeight(255, 1.25f), 0.75f)
                        && close(LabPbrFormat.decodeSubsurfaceWeight(255, Float.NaN), LabPbrFormat.SSS_MAX_WEIGHT),
                "SSS strength must stay within its configured bound and use a safe non-finite fallback");
        require(close(LabPbrFormat.decodeSubsurfaceWeight(255, 1.0f, 0.0f), 0.0f)
                        && close(LabPbrFormat.decodeSubsurfaceWeight(255, 1.0f, 1.10f), 0.66f)
                        && close(LabPbrFormat.decodeSubsurfaceWeight(255, 1.25f, 1.25f), 0.9375f)
                        && close(LabPbrFormat.decodeSubsurfaceWeight(255, 4.0f, 1.25f),
                                LabPbrFormat.SSS_MAX_EFFECTIVE_WEIGHT)
                        && close(LabPbrFormat.decodeSubsurfaceWeight(255, 1.0f, Float.POSITIVE_INFINITY),
                                LabPbrFormat.SSS_MAX_WEIGHT),
                "Style SSS strength is independently bounded and cannot exceed the conservative combined cap");
        require(!LabPbrFormat.hasSpecular(LabPbrFormat.NORMAL_PRESENT)
                        && LabPbrFormat.hasSpecular(LabPbrFormat.SPECULAR_PRESENT),
                "the existing presence marker continues to gate material properties independently");
        String disabledDeclarations = LabPbrShaderPatcher.samplerDeclarations(false);
        String enabledDeclarations = LabPbrShaderPatcher.samplerDeclarations(true);
        require(LabPbrShaderPatcher.thinSssShaderEnabled("normal fragment", true)
                        && !LabPbrShaderPatcher.thinSssShaderEnabled(
                                "#define METALLUM_REFLECTION_AMBIENT_ONLY", true)
                        && !LabPbrShaderPatcher.thinSssShaderEnabled("normal fragment", false)
                        && !LabPbrShaderPatcher.thinSssShaderEnabled("ambient specialization", true, false)
                        && LabPbrShaderPatcher.thinSssShaderEnabled("full specialization", true, true),
                "ambient-only variants and disabled runs must retain the celestial-free path");
        require(!disabledDeclarations.contains("metallumLabPbrSssWeightV1")
                        && !disabledDeclarations.contains("metallumLabPbrSssCodeV1")
                        && count(disabledDeclarations, "layout(binding =") == 2
                        && enabledDeclarations.contains("float metallumLabPbrSssWeightV1 = 0.0;")
                        && enabledDeclarations.contains("textureSize(dataMap, 0)")
                        && enabledDeclarations.contains("float lod = floor(")
                        && enabledDeclarations.contains("return textureLod(dataMap, uv, lod);")
                        && disabledDeclarations.equals(enabledDeclarations.replace(
                                "float metallumLabPbrSssWeightV1 = 0.0;\n", "")),
                "SSS leaves the common LabPBR sampler declarations and sample helper unchanged");
        String disabledSssHook = LabPbrShaderPatcher.sssDecodeHook(false);
        String sssDecode = LabPbrShaderPatcher.sssDecodeHook(true);
        String scaledSssDecode = LabPbrShaderPatcher.sssDecodeHook(true, 0.14f);
        String styledSssDecode = LabPbrShaderPatcher.sssDecodeHook(true, 0.60f,
                LabPbrShaderPatcher.styleStrengthExpression(true), LabPbrFormat.SSS_MAX_EFFECTIVE_WEIGHT);
        require(disabledSssHook.isEmpty() && count(disabledSssHook, "texelFetch(") == 0
                        && count(sssDecode, "texelFetch(") == 1
                        && scaledSssDecode.contains("min(0.14, 0.14 * metallumLabPbrSssDecodedV1 * metallumLabPbrStyleSssStrengthV1)")
                        && styledSssDecode.contains("metallumEnvironment.styleLightingAndSss.z")
                        && styledSssDecode.contains("* metallumLabPbrStyleSssStrengthV1)")
                        && styledSssDecode.contains("min(3.0, 0.6 * metallumLabPbrSssDecodedV1")
                        && sssDecode.contains("texelFetch(" + LabPbrShaderPatcher.SPECULAR_SAMPLER + ","),
                "SSS OFF adds zero fetches; the uniform style strength scales only its bounded directional weight");
        require(sssDecode.contains("!any(isnan(v_TexCoord))")
                        && sssDecode.contains("!any(isinf(v_TexCoord))")
                        && sssDecode.contains("greaterThanEqual(v_TexCoord, vec2(0.0))")
                        && sssDecode.contains("lessThanEqual(v_TexCoord, vec2(1.0))")
                        && sssDecode.contains("textureQueryLevels(" + LabPbrShaderPatcher.SPECULAR_SAMPLER + ")")
                        && sssDecode.contains("int metallumLabPbrSssLodV1")
                        && sssDecode.contains("textureSize(" + LabPbrShaderPatcher.SPECULAR_SAMPLER + ", metallumLabPbrSssLodV1)")
                        && sssDecode.contains("!isnan(metallumLabPbrSssBlueV1)")
                        && sssDecode.contains("metallumLabPbrSssCodeV1 >= 65")
                        && sssDecode.contains("metallumLabPbrSssCodeV1 <= 255")
                        && !sssDecode.contains("metallumLabPbrHasSpecular"),
                "the SSS fetch uses its own integer specular LOD and rejects invalid UV or blue data");

        String environment = "vec3 metallumEvaluateEnvironmentV1(vec3 normal);\n"
                + "vec3 metallumEvaluateEnvironmentV1() {\n"
                + "    float nDotL = max(dot(normal, toLight), 0.0);\n"
                + "    float directionalWeight = skyOcclusion * nDotL;\n"
                + "    float sunVisibility = 1.0;\n"
                + "    if (directionalWeight > 0.0) {\n"
                + "        sunVisibility = metallumSunVisibilityV1(viewPosition, normal);\n"
                + "    }\n"
                + "    float cloudTransmittance = 1.0;\n"
                + "    if (directionalWeight > 0.0 && sunVisibility > 0.0) {\n"
                + "        cloudTransmittance = metallumCloudTransmittanceV1(viewPosition);\n"
                + "    }\n"
                + "    return vec3(directionalWeight * sunVisibility * cloudTransmittance);\n"
                + "}";
        String split = LabPbrShaderPatcher.patchThinSssDirectionalSplit(environment);
        String lowerWeightSplit = LabPbrShaderPatcher.patchThinSssDirectionalSplit(environment, 0.14f);
        require(split != null
                        && split.contains("metallumThinSssWeight = min(0.8, clamp(")
                        && split.contains("max(metallumFrontCelestial, metallumThinSssWeight * metallumBackCelestial)")
                        && !split.contains("(1.0 - metallumThinSssWeight) * metallumFrontCelestial"),
                "thin SSS must preserve front illumination and use the bounded back lobe");
        require(lowerWeightSplit != null && lowerWeightSplit.contains("clamp(metallumLabPbrSssWeightV1, 0.0, 0.14)"),
                "user SSS strength must scale the same directional split without adding a glow term");
        require(count(split, "metallumSunVisibilityV1(viewPosition,") == 1
                        && split.contains("dot(normal, toLight) < 0.0 ? -normal : normal")
                        && count(split, "metallumCloudTransmittanceV1(viewPosition)") == 1
                        && split.contains("if (directionalWeight > 0.0)")
                        && split.contains("directionalWeight * sunVisibility * cloudTransmittance"),
                "back-side weighting must orient only its CSM receiver bias toward light and retain cloud/shadow visibility");

        String mappedEnvironment = environment.replace(
                "metallumSunVisibilityV1(viewPosition, normal)",
                "metallumSunVisibilityV1(viewPosition, metallumLabPbrHasNormalV1"
                        + " ? metallumLabPbrGeometricNormalV1 : normal)");
        String mappedSplit = LabPbrShaderPatcher.patchThinSssDirectionalSplit(mappedEnvironment);
        require(mappedSplit != null
                        && mappedSplit.contains("dot(metallumLabPbrGeometricNormalV1, toLight) < 0.0")
                        && mappedSplit.contains("? -metallumLabPbrGeometricNormalV1 : metallumLabPbrGeometricNormalV1)")
                        && mappedSplit.contains("(dot(normal, toLight) < 0.0 ? -normal : normal))"),
                "SSS CSM bias must orient the geometric receiver normal while retaining the unmapped vanilla fallback");
    }

    private static void testBaselinePerAtlasSamplerBindings() {
        String source = readSource("src/main/java/com/metallum/client/metal/render/MetalRenderPass.java");
        require(source.contains("((MetalGpuSampler) normal.getSampler()).unbiasedNativeHandle()")
                        && source.contains("((MetalGpuSampler) specular.getSampler()).unbiasedNativeHandle()")
                        && !source.contains("getClampToEdge(FilterMode.NEAREST, true)"),
                "normal and specular atlases must retain their baseline per-atlas samplers for both SSS states");
    }

    private static String readSource(String relativePath) {
        try {
            return Files.readString(Path.of(relativePath));
        } catch (IOException failure) {
            throw new AssertionError("Could not read source contract " + relativePath, failure);
        }
    }

    private static void testThinSssDefaultTargetsWhenServerOmitsMetallumTag() {
        require(ThinSssMaterialPolicy.isDefaultTarget(
                        id("minecraft", "oak_leaves"), true, false)
                        && ThinSssMaterialPolicy.isDefaultTarget(
                                id("example", "modded_leaves"), true, false),
                "the synchronized minecraft:leaves tag covers vanilla and modded leaves without the Metallum tag");
        require(ThinSssMaterialPolicy.isDefaultTarget(id("minecraft", "short_grass"), false, false)
                        && ThinSssMaterialPolicy.isDefaultTarget(id("minecraft", "tall_grass"), false, false)
                        && ThinSssMaterialPolicy.isDefaultTarget(id("minecraft", "fern"), false, false)
                        && ThinSssMaterialPolicy.isDefaultTarget(id("minecraft", "large_fern"), false, false)
                        && ThinSssMaterialPolicy.isDefaultTarget(id("minecraft", "vine"), false, false)
                        && ThinSssMaterialPolicy.isDefaultTarget(id("minecraft", "pale_hanging_moss"), false, false)
                        && ThinSssMaterialPolicy.isDefaultTarget(id("minecraft", "sugar_cane"), false, false)
                        && ThinSssMaterialPolicy.isDefaultTarget(id("minecraft", "hanging_roots"), false, false)
                        && !ThinSssMaterialPolicy.isDefaultTarget(id("minecraft", "oak_log"), false, false)
                        && !ThinSssMaterialPolicy.isDefaultTarget(id("minecraft", "iron_bars"), false, false),
                "the four vanilla plant IDs remain default targets when server tags omit Metallum");
        require(ThinSssMaterialPolicy.isDefaultTarget(id("example", "pack_extension"), false, true)
                        && !ThinSssMaterialPolicy.isDefaultTarget(id("minecraft", "stone"), false, false)
                        && !ThinSssMaterialPolicy.isDefaultTarget(id("minecraft", "white_wool"), false, false),
                "the optional Metallum tag only adds targets; unknown blocks and wool stay off by default");
    }

    private static void testThinSssAtlasAllocationPlans() {
        LabPbrAtlasBuildPlan pureFallback = LabPbrAtlasBuildPlan.resolve(0, 4, true);
        require(!pureFallback.fullNormalAtlas() && pureFallback.fullSpecularAtlas(),
                "pure tag fallback keeps the all-zero presence marker in the neutral normal atlas");
        require(LabPbrFormat.presenceAlpha(false, false) == 0
                        && !LabPbrFormat.hasNormal(0) && !LabPbrFormat.hasSpecular(0),
                "pure tag fallback does not forge authored normal/specular presence");
        LabPbrAtlasBuildPlan mixedAuthored = LabPbrAtlasBuildPlan.resolve(1, 4, true);
        require(mixedAuthored.fullNormalAtlas() && mixedAuthored.fullSpecularAtlas(),
                "any authored normal or specular map retains per-sprite normal presence markers");
        LabPbrAtlasBuildPlan disabled = LabPbrAtlasBuildPlan.resolve(0, 4, false);
        require(!disabled.fullNormalAtlas() && !disabled.fullSpecularAtlas(),
                "disabled SSS does not allocate full atlases for tag fallback");
        require(LabPbrAtlasBuildPlan.estimateRgba8MipBytes(1, 1, 0) == 4L
                        && LabPbrAtlasBuildPlan.estimateRgba8MipBytes(4, 2, 2) == 44L,
                "allocation diagnostics count each texture's own RGBA8 mip dimensions");
        require(LabPbrFormat.hasCurrentAtlasGeneration(true, true)
                        && !LabPbrFormat.hasCurrentAtlasGeneration(false, true)
                        && !LabPbrFormat.hasCurrentAtlasGeneration(true, false)
                        && close(LabPbrFormat.decodeSubsurfaceWeight(255, true, true),
                                LabPbrFormat.SSS_MAX_WEIGHT)
                        && close(LabPbrFormat.decodeSubsurfaceWeight(255, false, true), 0.0f)
                        && close(LabPbrFormat.decodeSubsurfaceWeight(255, true, false), 0.0f),
                "SSS decode is gated by UV validity and a current published atlas generation");
        require(LabPbrShaderPatcher.samplerDeclarations(true)
                        .contains("textureSize(dataMap, 0)")
                        && LabPbrMipmaps.specularMipPixel(0xff000040, 0xff0000ff,
                                0xff0000ff, 0xff0000ff) == 0xff0000ff,
                "the specular sample and mip generation use their own data dimensions and preserve material class");
    }

    private static net.minecraft.resources.Identifier id(String namespace, String path) {
        return net.minecraft.resources.Identifier.fromNamespaceAndPath(namespace, path);
    }

    private static int count(String source, String token) {
        int count = 0;
        int offset = 0;
        while ((offset = source.indexOf(token, offset)) >= 0) {
            count++;
            offset += token.length();
        }
        return count;
    }

    private static void testThinSssModelGraphAndLifecyclePolicies() {
        FakePart leafVariant = new FakePart("leaf-sprite");
        FakePart grassVariant = new FakePart("grass-sprite");
        FakeModel sharedVariant = new FakeModel(ThinSssModelGraphWalker.Kind.PART, leafVariant, List.of());
        FakeModel graph = new FakeModel(ThinSssModelGraphWalker.Kind.MULTIPART, null, List.of(
                new FakeModel(ThinSssModelGraphWalker.Kind.WEIGHTED, null, List.of(
                        sharedVariant, new FakeModel(ThinSssModelGraphWalker.Kind.PART, grassVariant, List.of()))),
                sharedVariant));
        java.util.List<String> visited = new java.util.ArrayList<>();
        ThinSssModelGraphWalker.walk(graph, model -> new ThinSssModelGraphWalker.Node<>(
                model.kind(), model.part(), model.children()), part -> visited.add(part.sprite()), ignored -> {});
        require(visited.equals(java.util.List.of("leaf-sprite", "grass-sprite")),
                "the model walker must visit all weighted and multipart alternatives, deduplicating shared nodes");

        List<String> partialVisited = new java.util.ArrayList<>();
        List<FakeModel> unresolved = new java.util.ArrayList<>();
        FakeModel partialGraph = new FakeModel(ThinSssModelGraphWalker.Kind.MULTIPART, null, List.of(
                new FakeModel(ThinSssModelGraphWalker.Kind.PART, leafVariant, List.of()),
                new FakeModel(ThinSssModelGraphWalker.Kind.UNKNOWN, null, List.of()),
                new FakeModel(ThinSssModelGraphWalker.Kind.PART, grassVariant, List.of())));
        boolean graphComplete = ThinSssModelGraphWalker.walk(partialGraph,
                model -> new ThinSssModelGraphWalker.Node<>(model.kind(), model.part(), model.children()),
                part -> partialVisited.add(part.sprite()), unresolved::add);
        require(!graphComplete && partialVisited.equals(List.of("leaf-sprite", "grass-sprite"))
                        && unresolved.size() == 1,
                "unknown nodes mark only their branch incomplete and do not hide known siblings");

        ThinSssSpriteEligibility targetOnlyUnknown = new ThinSssSpriteEligibility();
        targetOnlyUnknown.recordSprite(id("example", "known_leaf"), true);
        targetOnlyUnknown.recordUnresolvedModel(true);
        require(targetOnlyUnknown.eligibleSprites().contains(id("example", "known_leaf")),
                "an unknown target graph loses only its own coverage and preserves proven target-only leaves");

        ThinSssSpriteEligibility hiddenNonTargetUse = new ThinSssSpriteEligibility();
        hiddenNonTargetUse.recordSprite(id("minecraft", "oak_leaves"), true);
        hiddenNonTargetUse.recordUnresolvedModel(false);
        require(hiddenNonTargetUse.eligibleSprites().isEmpty(),
                "an unknown non-target graph may share any atlas sprite, so tag fallback stays globally fail-closed");
        require(LabPbrFormat.isTargetOnlySpriteUse(true, false)
                        && !LabPbrFormat.isTargetOnlySpriteUse(true, true)
                        && !LabPbrFormat.isTargetOnlySpriteUse(false, false),
                "fallback requires target-only sprite use; shared and non-target uses are rejected");
        require(!LabPbrFormat.useDefaultSssFallback(true, true)
                        && LabPbrFormat.useDefaultSssFallback(false, true)
                        && !LabPbrFormat.useDefaultSssFallback(false, false),
                "any valid authored _s remains authoritative over tag fallback");

        ThinSssGenerationState state = new ThinSssGenerationState();
        state.tagsApplied();
        state.modelsStaged();
        require(!state.snapshot().publishable(), "staged models are hidden until resource reload completion");
        state.modelsReloadFinished();
        ThinSssGenerationState.Snapshot current = state.snapshot();
        require(state.isCurrentAndPublishable(current), "completed models plus applied tags may publish");
        state.beginResourceReload();
        require(!state.isCurrentAndPublishable(current) && !state.snapshot().publishable(),
                "reload invalidates the prior generation before replacement models publish");
        state.modelsStaged();
        state.tagsApplied();
        require(!state.snapshot().publishable(), "a tag update cannot publish uncommitted model data");
        state.modelsReloadFinished();
        require(state.snapshot().publishable(), "the latest model and tag generations publish after reload completion");
        state.disconnected();
        require(!state.snapshot().publishable(), "disconnect invalidates server-specific tag fallback");
    }

    private record FakePart(String sprite) {}
    private record FakeModel(ThinSssModelGraphWalker.Kind kind, FakePart part, java.util.List<FakeModel> children) {}

    private static void testTangentFramesForRotatedMirroredAndBackFacingSurfaces() {
        float[] normal = {0, 0, 1};
        float[] dpdx = {1, 0, 0}, dpdy = {0, 1, 0};
        float[] rightTilt = {0.75f, 0.5f};

        float[] rotated = decodeTangentNormal(normal, dpdx, dpdy,
                new float[]{0, -1}, new float[]{1, 0}, rightTilt);
        require(close(rotated[0], 0.0f) && rotated[1] > 0.49f,
                "rotated UVs must rotate tangent-space X with the authored texture");

        float[] mirrored = decodeTangentNormal(normal, dpdx, dpdy,
                new float[]{-1, 0}, new float[]{0, 1}, rightTilt);
        require(mirrored[0] < -0.49f && close(mirrored[1], 0.0f),
                "mirrored UVs must keep the tangent handedness from the signed determinant");

        float[] backFacing = decodeTangentNormal(new float[]{0, 0, -1},
                dpdx, dpdy, new float[]{1, 0}, new float[]{0, 1}, new float[]{0.5f, 0.5f});
        require(close(backFacing[0], 0.0f) && close(backFacing[1], 0.0f)
                        && backFacing[2] < -0.999f,
                "a flat normal map must preserve the face-forward geometric normal on backfaces");

        float[] tinyFootprint = decodeTangentNormal(normal,
                new float[]{1.0e-8f, 0, 0}, new float[]{0, 1.0e-8f, 0},
                new float[]{1.0e-8f, 0}, new float[]{0, 1.0e-8f}, rightTilt);
        require(tinyFootprint[0] > 0.49f && close(tinyFootprint[1], 0.0f),
                "large sprites with tiny UV/position derivatives must retain a stable tangent frame");

        float[] degenerate = decodeTangentNormal(normal, dpdx, dpdy,
                new float[]{0, 0}, new float[]{0, 0}, rightTilt);
        require(close(degenerate[0], 0.0f) && close(degenerate[1], 0.0f)
                        && degenerate[2] > 0.999f,
                "degenerate UV derivatives must fall back to the geometric normal");
    }

    // Test-local LabPBR 1.3 reference, paired with actual generated-shader compilation in
    // LabPbrCodegenTests. These routines deliberately do not expand the production API.
    private static float decodePorosity(float encodedBlue) {
        int code = Math.round(clamp(encodedBlue, 0, 1) * 255);
        return code <= 64 ? code / 64.0f : 0.0f;
    }

    private static boolean isMetalF0Code(int code) { return code >= 230 && code <= 255; }

    private static float decodeDielectricF0(int code) {
        return isMetalF0Code(code) ? 0.04f : clamp(code / 255.0f, 0.0f, 0.90f);
    }

    private static float[] hardcodedMetalF0(int code) {
        return switch (code) {
            case 230 -> new float[]{0.5312f, 0.5124f, 0.4958f};
            case 231 -> new float[]{0.9442f, 0.7761f, 0.3734f};
            case 232 -> new float[]{0.9123f, 0.9139f, 0.9197f};
            case 233 -> new float[]{0.5556f, 0.5545f, 0.5548f};
            case 234 -> new float[]{0.9260f, 0.7209f, 0.5042f};
            case 235 -> new float[]{0.6325f, 0.6259f, 0.6415f};
            case 236 -> new float[]{0.6788f, 0.6424f, 0.5884f};
            case 237 -> new float[]{0.9620f, 0.9495f, 0.9221f};
            default -> null;
        };
    }

    private static float[] labPbrMetalF0(int code, float[] albedo) {
        float[] conductor = hardcodedMetalF0(code);
        if (conductor != null) return new float[]{conductor[0] * albedo[0],
                conductor[1] * albedo[1], conductor[2] * albedo[2]};
        return isMetalF0Code(code) ? albedo.clone() : null;
    }

    private static float decodeEmissionStrength(int alphaCode) {
        return alphaCode >= 0 && alphaCode < 255 ? 4.0f * alphaCode / 254.0f : 0.0f;
    }

    private static float decodeWetRoughness(float smoothness, float wetness, float porosity) {
        float roughness = clamp(1.0f - clamp(smoothness, 0, 1), 0.045f, 1.0f);
        float wetFilm = clamp(wetness, 0, 1) * (1.0f - clamp(porosity, 0, 1));
        return mix(roughness, Math.min(roughness, 0.14f), wetFilm);
    }

    private static float[] decodeTangentNormal(float[] normal, float[] dpdx, float[] dpdy,
            float[] duvdx, float[] duvdy, float[] encodedXY) {
        float[] n = normalize(normal);
        float uvScale = Math.max(Math.max(Math.abs(duvdx[0]), Math.abs(duvdx[1])),
                Math.max(Math.abs(duvdy[0]), Math.abs(duvdy[1])));
        float positionScale = Math.max(maxAbs(dpdx), maxAbs(dpdy));
        if (!Float.isFinite(uvScale) || uvScale < 1.0e-20f
                || !Float.isFinite(positionScale) || positionScale < 1.0e-20f) return n;
        float[] ux = {duvdx[0] / uvScale, duvdx[1] / uvScale};
        float[] uy = {duvdy[0] / uvScale, duvdy[1] / uvScale};
        float[] px = scale(dpdx, 1.0f / positionScale), py = scale(dpdy, 1.0f / positionScale);
        float determinant = ux[0] * uy[1] - ux[1] * uy[0];
        if (!Float.isFinite(determinant) || Math.abs(determinant) < 1.0e-6f) return n;
        float[] tangent = scale(sub(scale(px, uy[1]), scale(py, ux[1])), 1.0f / determinant);
        tangent = sub(tangent, scale(n, dot(n, tangent)));
        if (!Float.isFinite(dot(tangent, tangent)) || dot(tangent, tangent) < 1.0e-10f) return n;
        tangent = normalize(tangent);
        float[] bitangent = scale(sub(scale(py, ux[0]), scale(px, uy[0])), 1.0f / determinant);
        bitangent = sub(bitangent, scale(n, dot(n, bitangent)));
        bitangent = sub(bitangent, scale(tangent, dot(tangent, bitangent)));
        if (!Float.isFinite(dot(bitangent, bitangent)) || dot(bitangent, bitangent) < 1.0e-10f) return n;
        bitangent = normalize(bitangent);
        float x = encodedXY[0] * 2 - 1, y = encodedXY[1] * 2 - 1;
        float z = (float) Math.sqrt(Math.max(1 - x * x - y * y, 0));
        return normalize(add(add(scale(tangent, x), scale(bitangent, y)), scale(n, z)));
    }

    private static float clamp(float value, float lo, float hi) { return Math.max(lo, Math.min(hi, value)); }
    private static float mix(float a, float b, float weight) { return a * (1 - weight) + b * weight; }
    private static float dot(float[] a, float[] b) { return a[0]*b[0] + a[1]*b[1] + a[2]*b[2]; }
    private static float[] add(float[] a, float[] b) { return new float[]{a[0]+b[0], a[1]+b[1], a[2]+b[2]}; }
    private static float[] sub(float[] a, float[] b) { return new float[]{a[0]-b[0], a[1]-b[1], a[2]-b[2]}; }
    private static float[] scale(float[] a, float s) { return new float[]{a[0]*s, a[1]*s, a[2]*s}; }
    private static float[] normalize(float[] a) {
        float lengthSquared = dot(a, a);
        if (!Float.isFinite(lengthSquared) || lengthSquared <= 1.0e-20f) return new float[]{0, 0, 1};
        return scale(a, 1.0f / (float) Math.sqrt(lengthSquared));
    }
    private static float maxAbs(float[] a) { return Math.max(Math.abs(a[0]), Math.max(Math.abs(a[1]), Math.abs(a[2]))); }

    private static boolean close(float actual, float expected) {
        return Math.abs(actual - expected) < 0.002f;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
