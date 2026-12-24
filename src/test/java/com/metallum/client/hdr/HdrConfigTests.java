package com.metallum.client.hdr;

import java.util.Properties;
import java.util.HashMap;
import java.util.Map;

public final class HdrConfigTests {
    private HdrConfigTests() {
    }

    public static void main(final String[] args) {
        DistantHorizonsShaderTests.run();
        testConfigurationParsing();
        testCapabilitySanitization();
        testOutputModeResolution();
        testLayerHeadroomPolicy();
        testSemanticState();
        testSceneState();
        testPipelineShaderFlavorPolicy();
        testSceneLinearShaderPatchingAndGate();
        SceneLinearClearColorTests.run();
        testSodiumShaderPatching();
        testVanillaShaderPatching();
        testLightmapShaderPatching();
    }

    private static void testConfigurationParsing() {
        Properties properties = new Properties();
        properties.setProperty("mode", "enhanced");
        properties.setProperty("sourceEncoding", "linear");
        properties.setProperty("hdrStrength", "1.4");
        properties.setProperty("bloomStrength", "0.3");
        properties.setProperty("diagnosticPattern", "true");

        HdrConfig config = HdrConfig.from(properties);
        require(config.mode() == HdrMode.ENHANCED, "mode parsing");
        require(config.mode().asUserPreference() == HdrMode.AUTO, "saved Enhanced uses automatic HDR");
        require(HdrMode.parse("edr").asUserPreference() == HdrMode.AUTO, "saved EDR uses automatic HDR");
        require(HdrMode.parse("scene").asUserPreference() == HdrMode.SCENE,
                "saved Scene retains its benchmark identity and uses the full HDR path");
        require(HdrMode.parse("sdr").asUserPreference() == HdrMode.OFF, "saved SDR stays off");
        require(config.sourceEncoding() == HdrSourceEncoding.LINEAR, "source encoding parsing");
        require(config.hdrStrength() == 1.4f, "HDR strength parsing");
        require(config.bloomStrength() == 0.3f, "bloom strength parsing");
        require(config.diagnosticPattern(), "diagnostic flag parsing");
        require(!config.experimentalFp16(), "legacy FP16 flag defaults off");

        properties.setProperty("mode", "scene");
        require(HdrConfig.from(properties).mode() == HdrMode.SCENE, "scene mode parsing");
        properties.setProperty("mode", "hdr_scene");
        require(HdrConfig.from(properties).mode() == HdrMode.SCENE, "hdr_scene alias parsing");
        properties.setProperty("mode", "full");
        require(HdrConfig.from(properties).mode() == HdrMode.SCENE, "full alias parsing");

        HdrConfig defaults = HdrConfig.from(new Properties());
        require(defaults.mode() == HdrMode.AUTO, "default mode");
        require(defaults.sourceEncoding() == HdrSourceEncoding.SRGB, "default source encoding");
        require(!defaults.experimentalFp16(), "deprecated flag is absent from new defaults");
        require(HdrSourceEncoding.SRGB.nativeValue(false) == 0, "RGBA8 uses bounded sRGB source contract");
        require(HdrSourceEncoding.SRGB.nativeValue(true) == 1, "FP16 uses extended sRGB source contract");
        require(HdrSourceEncoding.LINEAR.nativeValue(true) == 2, "explicit linear source contract is retained");
        require(!defaults.diagnosticPattern(), "default diagnostic flag");
        require(defaults.withDiagnosticPattern(true).diagnosticPattern(), "diagnostic flag can be enabled");
        require(!defaults.withDiagnosticPattern(true).withDiagnosticPattern(false).diagnosticPattern(), "diagnostic flag can be disabled");

        Properties invalid = new Properties();
        invalid.setProperty("hdrStrength", "NaN");
        invalid.setProperty("bloomStrength", "Infinity");
        HdrConfig sanitized = HdrConfig.from(invalid);
        require(sanitized.hdrStrength() == 1.0f, "non-finite HDR strength fallback");
        require(sanitized.bloomStrength() == 0.22f, "non-finite bloom fallback");

        Properties outOfRange = new Properties();
        outOfRange.setProperty("hdrStrength", "-1");
        outOfRange.setProperty("bloomStrength", "4");
        HdrConfig clamped = HdrConfig.from(outOfRange);
        require(clamped.hdrStrength() == 0.0f, "HDR strength lower clamp");
        require(clamped.bloomStrength() == 1.0f, "bloom strength upper clamp");
    }

    private static void testCapabilitySanitization() {
        EdrCapabilities invalid = new EdrCapabilities(Float.NaN, -4.0f);
        require(invalid.equals(EdrCapabilities.SDR), "invalid EDR values fall back to SDR");

        EdrCapabilities reversed = new EdrCapabilities(3.0f, 2.0f);
        require(reversed.currentHeadroom() == 3.0f, "current headroom is retained");
        require(reversed.potentialHeadroom() == 3.0f, "potential is never below current");
    }

    private static void testOutputModeResolution() {
        EdrCapabilities hdr = new EdrCapabilities(2.0f, 8.0f);
        require(HdrMode.AUTO.resolve(hdr) == HdrOutputMode.ENHANCED, "auto enables enhanced HDR on an HDR display");
        require(HdrMode.SCENE.resolve(hdr) == HdrOutputMode.ENHANCED, "scene mode uses enhanced HDR output");
        require(HdrMode.ENHANCED.resolve(hdr) == HdrOutputMode.ENHANCED, "enhanced mode on HDR display");
        require(HdrMode.EDR.resolve(hdr) == HdrOutputMode.EDR, "explicit EDR output mode");
        require(HdrMode.OFF.resolve(hdr) == HdrOutputMode.SDR, "explicit SDR mode");
        require(HdrMode.SCENE.resolve(EdrCapabilities.SDR) == HdrOutputMode.SDR, "scene mode falls back on an SDR display");
        require(HdrMode.ENHANCED.resolve(EdrCapabilities.SDR) == HdrOutputMode.SDR, "SDR display fallback");
    }

    private static void testLayerHeadroomPolicy() {
        EdrCapabilities bootstrap = new EdrCapabilities(1.0f, 4.0f);
        require(
                HdrLayerPolicy.requestedContentsHeadroom(HdrOutputMode.ENHANCED, false, bootstrap) == 4.0f,
                "HDR layer request uses potential headroom to bootstrap EDR"
        );

        EdrCapabilities active = new EdrCapabilities(3.0f, 4.0f);
        require(
                HdrLayerPolicy.requestedContentsHeadroom(HdrOutputMode.ENHANCED, false, active) == 4.0f,
                "live display headroom does not feed the layer content declaration"
        );
        require(
                HdrLayerPolicy.requestedContentsHeadroom(
                        HdrOutputMode.EDR,
                        false,
                        new EdrCapabilities(1.2f, 1.8f)
                ) == 1.8f,
                "normal EDR output requests the display potential"
        );
        require(
                HdrLayerPolicy.requestedContentsHeadroom(
                        HdrOutputMode.ENHANCED,
                        false,
                        new EdrCapabilities(4.0f, 12.0f)
                ) == HdrConfig.OUTPUT_HEADROOM,
                "layer request is capped to the renderer output range"
        );
        require(
                HdrLayerPolicy.requestedContentsHeadroom(HdrOutputMode.EDR, true, bootstrap)
                        == HdrConfig.OUTPUT_HEADROOM,
                "HDR diagnostic ramp requests its full eight-times range"
        );
        require(
                HdrLayerPolicy.requestedContentsHeadroom(HdrOutputMode.SDR, true, bootstrap) == 1.0f,
                "SDR output never requests EDR even for diagnostics"
        );
        require(
                HdrLayerPolicy.requestedContentsHeadroom(HdrOutputMode.EDR, false, EdrCapabilities.SDR) == 1.0f,
                "forced EDR on an SDR display does not invent headroom"
        );
    }

    private static void testSemanticState() {
        require(!HdrSemanticState.isRequested(), "semantic MRT defaults off");
        EdrCapabilities hdr = new EdrCapabilities(1.0f, 4.0f);
        HdrSemanticState.configure(HdrMode.AUTO, hdr);
        require(HdrSemanticState.isRequested(), "auto requests semantic MRT on an HDR display");
        HdrSemanticState.configure(HdrMode.SCENE, hdr);
        require(HdrSemanticState.isRequested(), "scene mode requests semantic MRT");
        HdrSemanticState.configure(HdrMode.ENHANCED, hdr);
        require(HdrSemanticState.isRequested(), "enhanced mode keeps semantic MRT");
        HdrSemanticState.configure(HdrMode.EDR, hdr);
        require(!HdrSemanticState.isRequested(), "EDR mode avoids semantic MRT");
        HdrSemanticState.configure(HdrMode.ENHANCED, EdrCapabilities.SDR);
        require(!HdrSemanticState.isRequested(), "SDR displays avoid semantic MRT");
        HdrSemanticState.configure(HdrMode.OFF, hdr);
        require(!HdrSemanticState.isRequested(), "off mode avoids semantic MRT");
    }

    private static void testSceneState() {
        Properties properties = new Properties();
        properties.setProperty("mode", "auto");
        HdrConfig automatic = HdrConfig.from(properties);
        EdrCapabilities hdr = new EdrCapabilities(1.0f, 4.0f);

        HdrSceneState.reset();
        require(!HdrSceneState.isRequested(), "FP16 scene path defaults off before device policy");
        HdrSceneState.configure(automatic, hdr);
        require(HdrSceneState.isRequested(), "auto requests the FP16 scene path on an HDR display");
        require(HdrSceneState.sourceEncoding() == HdrSourceEncoding.SRGB, "scene source contract follows configuration");
        HdrSceneState.configure(automatic, EdrCapabilities.SDR);
        require(!HdrSceneState.isRequested(), "FP16 scene path stays off on SDR displays");

        properties.setProperty("mode", "scene");
        HdrSceneState.configure(HdrConfig.from(properties), hdr);
        require(HdrSceneState.isRequested(), "explicit scene mode requests FP16 without the legacy flag");

        properties.setProperty("mode", "enhanced");
        HdrSceneState.configure(HdrConfig.from(properties), hdr);
        require(!HdrSceneState.isRequested(), "enhanced mode keeps the legacy semantic compositor by default");
        properties.setProperty("experimentalFp16", "true");
        HdrSceneState.configure(HdrConfig.from(properties), hdr);
        require(HdrSceneState.isRequested(), "legacy flag still enables FP16 for enhanced mode");

        properties.setProperty("mode", "edr");
        HdrSceneState.configure(HdrConfig.from(properties), hdr);
        require(!HdrSceneState.isRequested(), "EDR mode does not request the scene compositor");

        properties.setProperty("mode", "off");
        HdrSceneState.configure(HdrConfig.from(properties), hdr);
        require(!HdrSceneState.isRequested(), "explicit SDR mode disables FP16 scene path");
        HdrSceneState.reset();
        require(HdrSceneState.sourceEncoding() == HdrSourceEncoding.SRGB, "scene source contract reset");
        require(Math.abs(HdrScreenshot.linearToSrgb(0.21404114f) - 0.5f) < 0.0001f, "linear screenshot conversion");
    }

    private static void testPipelineShaderFlavorPolicy() {
        HdrPipelinePolicy.Role item = HdrPipelinePolicy.classify(
                "minecraft", "pipeline/item_cutout",
                "minecraft", "core/item",
                "minecraft", "core/item"
        );
        require(item == HdrPipelinePolicy.Role.SCENE_RASTER, "vanilla item scene policy");
        require(
                HdrPipelinePolicy.selectFlavor(item, true, true) == HdrShaderFlavor.SCENE_RASTER_LINEAR,
                "known FP16 scene raster selects raster-linear"
        );
        require(
                HdrPipelinePolicy.selectFlavor(item, true, false) == HdrShaderFlavor.LEGACY,
                "known RGBA8 raster always stays legacy"
        );
        require(
                HdrPipelinePolicy.selectFlavor(item, false, true) == HdrShaderFlavor.LEGACY,
                "FP16 raster stays legacy outside scene HDR"
        );

        HdrPipelinePolicy.Role post = HdrPipelinePolicy.classify(
                "minecraft", "pipeline/post/box_blur",
                "minecraft", "post/rotscale",
                "minecraft", "post/box_blur"
        );
        require(post == HdrPipelinePolicy.Role.SCENE_POST, "vanilla blur scene-post policy");
        require(
                HdrPipelinePolicy.selectFlavor(post, true, true) == HdrShaderFlavor.SCENE_POST_LINEAR,
                "FP16 scene post selects post-linear"
        );
        require(
                HdrPipelinePolicy.selectFlavor(post, true, false) == HdrShaderFlavor.LEGACY,
                "RGBA8 GUI blur stays legacy"
        );

        HdrPipelinePolicy.Role lightmap = HdrPipelinePolicy.classify(
                "minecraft", "pipeline/lightmap",
                "minecraft", "core/screenquad",
                "minecraft", "core/lightmap"
        );
        require(lightmap == HdrPipelinePolicy.Role.LIGHTMAP_DATA, "lightmap data policy");
        require(
                HdrPipelinePolicy.selectFlavor(lightmap, true, true) == HdrShaderFlavor.LEGACY,
                "FP16 lightmap never selects scene-color flavor"
        );

        HdrPipelinePolicy.Role sodium = HdrPipelinePolicy.classify(
                "sodium", "pipeline/translucent_terrain",
                "sodium", "blocks/block_layer_opaque",
                "sodium", "blocks/block_layer_opaque"
        );
        require(sodium == HdrPipelinePolicy.Role.SCENE_RASTER, "Sodium terrain scene policy");
        require(
                HdrPipelinePolicy.selectFlavor(sodium, true, true) == HdrShaderFlavor.SCENE_RASTER_LINEAR,
                "Sodium FP16 terrain selects raster-linear"
        );

        HdrPipelinePolicy.Role unknown = HdrPipelinePolicy.classify(
                "examplemod", "pipeline/custom",
                "examplemod", "core/custom",
                "examplemod", "core/custom"
        );
        require(unknown == HdrPipelinePolicy.Role.UNKNOWN, "unknown mod pipeline policy");
        require(
                HdrPipelinePolicy.selectFlavor(unknown, true, true) == HdrShaderFlavor.LEGACY,
                "unknown FP16 pipeline safely stays legacy"
        );
    }

    private static void testSceneLinearShaderPatchingAndGate() {
        String raster = "#version 330\nout vec4 fragColor;\nvoid main() {\n"
                + "    fragColor = vec4(0.5, 1.5, -0.5, 0.25);\n}\n";
        SceneLinearShaderPatcher.Result rasterPatch = SceneLinearShaderPatcher.patch(
                "minecraft",
                "core/item",
                SceneLinearShaderPatcher.Stage.FRAGMENT,
                HdrShaderFlavor.SCENE_RASTER_LINEAR,
                raster
        );
        require(rasterPatch.success(), "raster boundary patch succeeds");
        require(SceneLinearShaderPatcher.isRasterPatched(rasterPatch.source()), "raster boundary marker");
        require(
                SceneLinearShaderPatcher.patch(
                        "minecraft",
                        "core/item",
                        SceneLinearShaderPatcher.Stage.FRAGMENT,
                        HdrShaderFlavor.SCENE_RASTER_LINEAR,
                        rasterPatch.source()
                ).source().equals(rasterPatch.source()),
                "raster boundary patch is idempotent"
        );
        require(
                SceneLinearShaderPatcher.patch(
                        "minecraft",
                        "core/item",
                        SceneLinearShaderPatcher.Stage.VERTEX,
                        HdrShaderFlavor.SCENE_RASTER_LINEAR,
                        raster
                ).source().equals(raster),
                "scene raster vertex source stays unchanged"
        );
        require(
                !SceneLinearShaderPatcher.patch(
                        "minecraft",
                        "core/item",
                        SceneLinearShaderPatcher.Stage.FRAGMENT,
                        HdrShaderFlavor.SCENE_RASTER_LINEAR,
                        "void main() {}"
                ).success(),
                "malformed raster source fails closed"
        );

        String invert = "#version 330\nuniform sampler2D InSampler;\nin vec2 texCoord;\n"
                + "out vec4 fragColor;\nvoid main() {\n"
                + "    vec4 diffuseColor = texture(InSampler, texCoord);\n"
                + "    fragColor = vec4((1.0 - diffuseColor).rgb, 1.0);\n}\n";
        SceneLinearShaderPatcher.Result postPatch = SceneLinearShaderPatcher.patch(
                "minecraft",
                "post/invert",
                SceneLinearShaderPatcher.Stage.FRAGMENT,
                HdrShaderFlavor.SCENE_POST_LINEAR,
                invert
        );
        require(postPatch.success(), "display-authored post patch succeeds");
        require(SceneLinearShaderPatcher.isDisplayPostPatched(postPatch.source()), "post encode/decode wrapper");
        require(
                SceneLinearShaderPatcher.patch(
                        "minecraft",
                        "post/invert",
                        SceneLinearShaderPatcher.Stage.FRAGMENT,
                        HdrShaderFlavor.SCENE_POST_LINEAR,
                        postPatch.source()
                ).source().equals(postPatch.source()),
                "display-authored post patch is idempotent"
        );
        require(
                SceneLinearShaderPatcher.patch(
                        "minecraft",
                        "post/box_blur",
                        SceneLinearShaderPatcher.Stage.FRAGMENT,
                        HdrShaderFlavor.SCENE_POST_LINEAR,
                        raster
                ).source().equals(raster),
                "linear blur remains pass-through"
        );

        float halfLinear = SceneLinearShaderPatcher.extendedSrgbToLinear(0.5f);
        require(Math.abs(halfLinear - 0.21404114f) < 0.00001f, "exact sRGB boundary decode");
        require(
                Math.abs(SceneLinearShaderPatcher.extendedSrgbToLinear(-0.5f) + halfLinear) < 0.00001f,
                "extended sRGB decode preserves negative sign"
        );
        require(
                Math.abs(SceneLinearShaderPatcher.linearToExtendedSrgb(halfLinear) - 0.5f) < 0.00001f,
                "linear boundary encoding round trip"
        );

        Map<SceneLinearPreflightGate.ShaderKey, String> sources = requiredSceneShaderSources(raster);
        SceneLinearPreflightGate.Evaluation active = SceneLinearPreflightGate.evaluate(
                sources,
                true,
                false,
                true
        );
        require(active.active(), "complete vanilla and Sodium source generation passes preflight");

        Map<SceneLinearPreflightGate.ShaderKey, String> missing = new HashMap<>(sources);
        missing.remove(new SceneLinearPreflightGate.ShaderKey(
                "minecraft",
                "core/item",
                SceneLinearShaderPatcher.Stage.FRAGMENT
        ));
        require(
                !SceneLinearPreflightGate.evaluate(missing, true, false, true).active(),
                "missing required raster source disables the entire generation"
        );
        require(
                !SceneLinearPreflightGate.evaluate(sources, true, true, true).active(),
                "Iris disables the linear scene contract"
        );

        Properties linearProperties = new Properties();
        linearProperties.setProperty("mode", "scene");
        linearProperties.setProperty("sourceEncoding", "linear");
        HdrSceneState.reset();
        SceneLinearPreflightGate.resetForTests();
        HdrSceneState.configure(HdrConfig.from(linearProperties), new EdrCapabilities(1.0f, 4.0f));
        require(
                HdrSceneState.configuredSourceEncoding() == HdrSourceEncoding.LINEAR,
                "configured source encoding is retained"
        );
        require(
                HdrSceneState.sourceEncoding() == HdrSourceEncoding.SRGB,
                "failed or pending preflight forces the legacy gamma contract"
        );
        SceneLinearPreflightGate.beginCandidate(active);
        require(!SceneLinearPreflightGate.isActive(), "candidate stays invisible before pipeline compilation commits");
        require(SceneLinearPreflightGate.shouldCompileSceneVariants(), "active candidate compiles scene variants");
        require(
                HdrSceneState.sourceEncoding() == HdrSourceEncoding.SRGB,
                "pending candidate keeps presentation on the legacy gamma contract"
        );
        SceneLinearPreflightGate.commitCandidate();
        require(HdrSceneState.sourceEncoding() == HdrSourceEncoding.LINEAR, "committed gate selects linear source encoding");

        SceneLinearPreflightGate.beginCandidate(active);
        SceneLinearPreflightGate.rejectSceneVariant("synthetic compile failure");
        require(!SceneLinearPreflightGate.shouldCompileSceneVariants(), "compile failure stops optional variants");
        SceneLinearPreflightGate.commitCandidate();
        require(!SceneLinearPreflightGate.isActive(), "rejected generation cannot become active at apply return");
        require(
                HdrSceneState.sourceEncoding() == HdrSourceEncoding.SRGB,
                "rejected generation atomically retains the gamma contract"
        );

        SceneLinearPreflightGate.install(active);
        require(HdrSceneState.sourceEncoding() == HdrSourceEncoding.LINEAR, "directly installed gate selects linear source encoding");
        SceneLinearPreflightGate.install(new SceneLinearPreflightGate.Evaluation(false, "test fallback"));
        require(HdrSceneState.sourceEncoding() == HdrSourceEncoding.SRGB, "gate failure atomically restores gamma");
        SceneLinearPreflightGate.resetForTests();
        HdrSceneState.reset();
    }

    private static Map<SceneLinearPreflightGate.ShaderKey, String> requiredSceneShaderSources(
            final String raster
    ) {
        Map<SceneLinearPreflightGate.ShaderKey, String> sources = new HashMap<>();
        for (String path : HdrPipelinePolicy.requiredVanillaRasterFragmentShaders()) {
            sources.put(
                    new SceneLinearPreflightGate.ShaderKey(
                            "minecraft",
                            path,
                            SceneLinearShaderPatcher.Stage.FRAGMENT
                    ),
                    raster
            );
        }
        sources.put(
                new SceneLinearPreflightGate.ShaderKey(
                        "sodium",
                        "blocks/block_layer_opaque",
                        SceneLinearShaderPatcher.Stage.FRAGMENT
                ),
                raster
        );
        sources.put(
                new SceneLinearPreflightGate.ShaderKey(
                        "minecraft",
                        "post/invert",
                        SceneLinearShaderPatcher.Stage.FRAGMENT
                ),
                "out vec4 fragColor;\nvoid main() {\n"
                        + "    vec4 diffuseColor = texture(InSampler, texCoord);\n"
                        + "    fragColor = diffuseColor;\n}\n"
        );
        sources.put(
                new SceneLinearPreflightGate.ShaderKey(
                        "minecraft",
                        "post/color_convolve",
                        SceneLinearShaderPatcher.Stage.FRAGMENT
                ),
                "out vec4 fragColor;\nvoid main() {\n"
                        + "    vec4 InTexel = texture(InSampler, texCoord);\n"
                        + "    fragColor = InTexel;\n}\n"
        );
        sources.put(
                new SceneLinearPreflightGate.ShaderKey(
                        "minecraft",
                        "post/bits",
                        SceneLinearShaderPatcher.Stage.FRAGMENT
                ),
                "out vec4 fragColor;\nvoid main() {\n"
                        + "    vec2 fractPix = vec2(0.0);\n"
                        + "    vec4 baseTexel = texture(InSampler, texCoord - fractPix);\n"
                        + "    fragColor = baseTexel;\n}\n"
        );
        return sources;
    }

    private static void testSodiumShaderPatching() {
        String vertex = "out vec2 v_TexCoord;\nvoid main() {\n    _vert_init();\n}";
        String patchedVertex = SodiumHdrShaderPatcher.patchVertexSource(vertex);
        require(patchedVertex.contains("flat out uint metallumHdrMaterial;"), "Sodium vertex material varying");
        require(patchedVertex.contains("metallumHdrMaterial = _material_params;"), "full Sodium material forwarding");
        require(SodiumHdrShaderPatcher.patchVertexSource(patchedVertex).equals(patchedVertex), "vertex patch idempotence");

        String assignment = "    fragColor = _linearFog(color, v_FragDistance, u_FogColor, u_EnvironmentFog, u_RenderFog, fadeFactor);";
        String fragment = "in vec2 v_TexCoord;\nout vec4 fragColor;\nvoid main() {\n" + assignment + "\n}";
        String patchedFragment = SodiumHdrShaderPatcher.patchFragmentSource(fragment);
        require(patchedFragment.contains("flat in uint metallumHdrMaterial;"), "Sodium fragment material varying");
        require(patchedFragment.contains("layout(location = 1) out vec4 metallumHdrSemantic;"), "Sodium semantic MRT output");
        require(patchedFragment.contains("clamp(fragColor.a, 0.0, 1.0)"), "Sodium translucent emission scales with visible alpha");
        require(patchedFragment.contains("float(metallumHdrSourceEmission) / 15.0"), "Sodium source emission is normalized before coverage encoding");
        require(patchedFragment.contains("0x3fu) metallumHdrSourceEmission = 15u")
                && patchedFragment.contains("0x37u) metallumHdrSourceEmission = 10u"),
                "The legacy emission target must see light levels instead of reserved flame codes");
        require(patchedFragment.contains("metallumHdrGlassMaterial ? 0u"),
                "glass subtype codes in the material byte must not create false HDR emission");
        require(patchedFragment.contains("* 127.0"), "Sodium semantic strength uses seven-bit precision");
        require(patchedFragment.contains("metallumHdrExact << 7u"), "Sodium exact flag occupies the semantic high bit");
        require(patchedFragment.contains("gl_FragCoord.z"), "Sodium semantic depth packing");
        require(patchedFragment.contains("16777215.0"), "24-bit semantic depth precision");
        require(!patchedFragment.contains("fragColor.a ="), "main color alpha remains untouched");
        require(SodiumHdrShaderPatcher.patchFragmentSource(patchedFragment).equals(patchedFragment), "fragment patch idempotence");
        require(SodiumHdrShaderPatcher.encodeVertexSemantic(7, false) == 7, "block light strength encoding");
        require(SodiumHdrShaderPatcher.encodeVertexSemantic(15, true) == 31, "exact emissive encoding");
        require(SodiumHdrShaderPatcher.encodeVertexSemantic(0, true) == 0, "zero emission is never marked");
        require(SodiumHdrShaderPatcher.encodeVertexSemantic(20, false) == 15, "emission strength clamp");
        require(SodiumHdrShaderPatcher.packMaterialBits(5, 31) == 253, "Sodium material semantic packing");
        require(SodiumHdrShaderPatcher.packMaterialBits(0x45, 31) == 0x45, "unknown Sodium bits are preserved");
        require(SodiumHdrShaderPatcher.HDR_MATERIAL_MASK == 0xf8, "only Sodium 0.9.0 unused material bits are occupied");
        require(SodiumHdrShaderPatcher.patchVertexSource("void main() {}").equals("void main() {}"), "unknown shader stays unchanged");
    }

    private static void testVanillaShaderPatching() {
        String entityAssignment = "    fragColor = apply_fog(color, sphericalVertexDistance, cylindricalVertexDistance, FogEnvironmentalStart, FogEnvironmentalEnd, FogRenderDistanceStart, FogRenderDistanceEnd, FogColor);";
        String entity = "out vec4 fragColor;\nvoid main() {\n" + entityAssignment + "\n}";
        String patchedEntity = VanillaHdrShaderPatcher.patchFragmentSource(VanillaHdrShaderPatcher.ENTITY, entity);
        require(patchedEntity.contains("#ifdef EMISSIVE\nlayout(location = 1) out vec4 metallumHdrSemantic;\n#endif"), "entity MRT declaration is emissive-only");
        require(patchedEntity.contains("#ifdef EMISSIVE\n    float metallumHdrCoverage"), "entity semantic write is emissive-only");
        require(patchedEntity.contains("float metallumHdrCoverage = clamp(fragColor.a, 0.0, 1.0);"), "entity strength follows visible alpha");
        require(patchedEntity.contains("(15.0 / 15.0)"), "entity source emission is normalized");
        require(patchedEntity.contains("* 127.0"), "entity semantic strength uses seven-bit precision");
        require(patchedEntity.contains("(128u | metallumHdrStrength)"), "entity exact semantic flag");
        require(!patchedEntity.contains("discard;"), "entity patch never changes main color coverage");
        require(VanillaHdrShaderPatcher.patchFragmentSource(VanillaHdrShaderPatcher.ENTITY, patchedEntity).equals(patchedEntity), "entity patch idempotence");

        requireVanillaPatch(
                VanillaHdrShaderPatcher.BEACON_BEAM,
                "    fragColor = apply_fog(color, fragmentDistance, fragmentDistance, FogEnvironmentalStart, FogEnvironmentalEnd, FogRenderDistanceStart, FogRenderDistanceEnd, FogColor);",
                15,
                true,
                "beacon"
        );
        requireVanillaPatch(
                VanillaHdrShaderPatcher.LIGHTNING,
                "    fragColor = vertexColor * ColorModulator * (1.0f - total_fog_value(sphericalVertexDistance, cylindricalVertexDistance, FogEnvironmentalStart, FogEnvironmentalEnd, FogRenderDistanceStart, FogRenderDistanceEnd));",
                15,
                true,
                "lightning"
        );
        requireVanillaPatch(
                VanillaHdrShaderPatcher.STARS,
                "    fragColor = ColorModulator;",
                7,
                false,
                "stars"
        );
        String celestial = "out vec4 fragColor;\nvoid main() {\n"
                + "    vec4 color = texture(Sampler0, texCoord0);\n"
                + "    if (color.a == 0.0) { discard; }\n"
                + "    fragColor = color * ColorModulator;\n}";
        require(!VanillaHdrShaderPatcher.isTarget("core/position_tex"), "celestial texture quad is not a frame-wide semantic mask");
        require(VanillaHdrShaderPatcher.patchFragmentSource("core/position_tex", celestial).equals(celestial), "celestial texture quad stays on scene-wide HDR reconstruction");

        String unknown = "out vec4 fragColor;\nvoid main() {\n    fragColor = ColorModulator;\n}";
        require(VanillaHdrShaderPatcher.patchFragmentSource("core/gui", unknown).equals(unknown), "GUI shader is never patched");
        require(VanillaHdrShaderPatcher.patchFragmentSource(VanillaHdrShaderPatcher.STARS, "out vec4 fragColor;\nvoid main() {}").equals("out vec4 fragColor;\nvoid main() {}"), "anchor mismatch stays unchanged");
    }

    private static void testLightmapShaderPatching() {
        String clamp = "    color = clamp(color, 0.0, 1.0);";
        String gamma = "    vec3 notGamma = notGamma(color);\n"
                + "    color = mix(color, notGamma, lightmapInfo.BrightnessFactor);";
        String output = "    fragColor = vec4(color, 1.0);";
        String source = "void main() {\n" + clamp + "\n" + gamma + "\n" + output + "\n}";

        require(LightmapHdrShaderPatcher.isTarget("core/lightmap"), "vanilla lightmap target");
        require(!LightmapHdrShaderPatcher.isTarget("core/gui"), "non-lightmap shader is not targeted");

        String patched = LightmapHdrShaderPatcher.patchFragmentSource(source);
        require(LightmapHdrShaderPatcher.isPatched(patched), "lightmap patch marker");
        require(patched.contains("vec3 metallumHdrUnclampedColor = max(color, vec3(0.0));"), "unclamped light is preserved");
        require(patched.contains(clamp), "vanilla SDR clamp remains the base curve");
        require(patched.contains(gamma), "vanilla brightness curve remains unchanged");
        require(patched.contains("max(metallumHdrUnclampedColor - vec3(1.0), vec3(0.0))"), "only lighting excess above SDR white is extended");
        require(patched.contains("metallumHdrExcess / (vec3(1.0) + metallumHdrExcess)"), "lighting excess uses a bounded shoulder");
        require(patched.contains("fragColor = vec4(color + metallumHdrCompressedExcess, 1.0);"), "compressed excess is added after the vanilla base");
        require(LightmapHdrShaderPatcher.patchFragmentSource(patched).equals(patched), "lightmap patch idempotence");

        String missingOutput = "void main() {\n" + clamp + "\n}";
        require(LightmapHdrShaderPatcher.patchFragmentSource(missingOutput).equals(missingOutput), "missing lightmap output anchor stays unchanged");

        String duplicateClamp = "void main() {\n" + clamp + "\n" + clamp + "\n" + output + "\n}";
        require(LightmapHdrShaderPatcher.patchFragmentSource(duplicateClamp).equals(duplicateClamp), "ambiguous lightmap clamp anchors stay unchanged");

        String partialPatch = "void main() {\n    // METALLUM_HDR_LIGHTMAP_EXCESS\n" + clamp + "\n" + output + "\n}";
        require(!LightmapHdrShaderPatcher.isPatched(partialPatch), "partial lightmap patch is not accepted");
        require(LightmapHdrShaderPatcher.patchFragmentSource(partialPatch).equals(partialPatch), "partial lightmap patch fails safely");
    }

    private static void requireVanillaPatch(
            final String path,
            final String assignment,
            final int emission,
            final boolean exact,
            final String label
    ) {
        String source = "out vec4 fragColor;\nvoid main() {\n" + assignment + "\n}";
        String patched = VanillaHdrShaderPatcher.patchFragmentSource(path, source);
        require(patched.contains("layout(location = 1) out vec4 metallumHdrSemantic;"), label + " MRT output");
        require(patched.contains("float metallumHdrCoverage = clamp(fragColor.a, 0.0, 1.0);"), label + " alpha-scaled coverage");
        require(patched.contains("(" + emission + ".0 / 15.0)"), label + " normalized source emission");
        require(patched.contains("* 127.0"), label + " seven-bit semantic strength");
        require(patched.contains("(" + (exact ? 128 : 0) + "u | metallumHdrStrength)"), label + " semantic exact flag");
        require(patched.contains("gl_FragCoord.z"), label + " depth packing");
        require(!patched.contains("fragColor.a ="), label + " main color alpha remains untouched");
        require(VanillaHdrShaderPatcher.patchFragmentSource(path, patched).equals(patched), label + " patch idempotence");
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
