package com.metallum.client.renderer.style;

import com.metallum.client.gui.style.FilePresetRepository;
import com.metallum.client.gui.style.PresetEntry;
import com.metallum.client.gui.style.StyleDraft;
import com.metallum.client.gui.style.StyleEditSession;
import com.metallum.client.hdr.HdrConfig;
import com.metallum.client.hdr.HdrMode;
import com.metallum.client.hdr.HdrSourceEncoding;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Unit tests for Stage 3A post-processing, color grading, Adobe .cube 3D LUT parsing,
 * 3-layer LUT registry, sparse JSON round-trip / backward compatibility, and session rollback.
 */
public final class ColorGradingAndLutTests {
    private ColorGradingAndLutTests() {
    }

    public static void main(final String[] args) throws Exception {
        testCubeLutParserAndAxisOrder();
        testLutRegistryBuiltInAndReload();
        testColorGradingDefaultsAndInvariants();
        testTonemapReferenceCurves();
        testJsonSparseDeltaAndBackwardCompatibility();
        testEditSessionColorGradingRollback();
        System.out.println("Color grading and 3D LUT tests passed");
    }

    private static void testCubeLutParserAndAxisOrder() {
        String cube = """
                # Comment header
                TITLE "Test Asymmetric Cube"
                DOMAIN_MIN 0.1 0.2 0.0
                DOMAIN_MAX 0.9 1.0 1.0
                LUT_3D_SIZE 2
                0.00 0.00 0.00
                1.00 0.00 0.00
                0.00 0.80 0.00
                1.00 0.80 0.00
                0.00 0.00 0.60
                1.00 0.00 0.60
                0.00 0.80 0.60
                1.00 0.80 0.60
                """;
        CubeLut parsed = CubeLutParser.parse(cube, "custom:test", "custom:test", CubeLut.SourceLayer.USER, 12345L, null);
        require(parsed.size() == 2, "Expected LUT size 2");
        require("Test Asymmetric Cube".equals(parsed.title()), "Expected parsed TITLE");
        require(Math.abs(parsed.domainMinR() - 0.1f) < 1.0e-5f
                        && Math.abs(parsed.domainMaxR() - 0.9f) < 1.0e-5f,
                "Expected parsed DOMAIN_MIN/DOMAIN_MAX");

        // At domainMaxR (0.9), domainMinG (0.2), domainMinB (0.0) -> (r=1, g=0, b=0) -> [1.0, 0.0, 0.0]
        float[] rAxis = new float[3];
        parsed.sampleTrilinear(0.9f, 0.2f, 0.0f, rAxis);
        require(Math.abs(rAxis[0] - 1.0f) < 1.0e-4f && rAxis[1] < 1.0e-4f && rAxis[2] < 1.0e-4f,
                "R axis must vary fastest (X coordinate)");
        // At domainMinR (0.1), domainMaxG (1.0), domainMinB (0.0) -> (r=0, g=1, b=0) -> [0.0, 0.8, 0.0]
        float[] gAxis = new float[3];
        parsed.sampleTrilinear(0.1f, 1.0f, 0.0f, gAxis);
        require(gAxis[0] < 1.0e-4f && Math.abs(gAxis[1] - 0.8f) < 1.0e-4f && gAxis[2] < 1.0e-4f,
                "G axis must vary middle (Y coordinate)");
        // At domainMinR (0.1), domainMinG (0.2), domainMaxB (1.0) -> (r=0, g=0, b=1) -> [0.0, 0.0, 0.6]
        float[] bAxis = new float[3];
        parsed.sampleTrilinear(0.1f, 0.2f, 1.0f, bAxis);
        require(bAxis[0] < 1.0e-4f && bAxis[1] < 1.0e-4f && Math.abs(bAxis[2] - 0.6f) < 1.0e-4f,
                "B axis must vary slowest (Z coordinate)");

        // Reject 1D LUTs, corrupt rows, truncated tables, and invalid domain
        assertRejected("LUT_1D_SIZE 16\n0.0 0.0 0.0\n", "1D LUT");
        assertRejected("LUT_3D_SIZE 2\n0.0 0.0 0.0\n", "Truncated LUT");
        assertRejected("LUT_3D_SIZE 1\n0.0 0.0 0.0\n", "Size < 2");
        assertRejected("LUT_3D_SIZE 2\nDOMAIN_MIN 1.0 0.0 0.0\nDOMAIN_MAX 0.5 1.0 1.0\n"
                + "0 0 0\n1 0 0\n0 1 0\n1 1 0\n0 0 1\n1 0 1\n0 1 1\n1 1 1\n", "Inverted domain");
        assertRejected("LUT_3D_SIZE 2\nNaN 0 0\n1 0 0\n0 1 0\n1 1 0\n0 0 1\n1 0 1\n0 1 1\n1 1 1\n", "NaN sample");
    }

    private static void assertRejected(final String content, final String label) {
        try {
            CubeLutParser.parse(content, "invalid:test", "invalid:test", CubeLut.SourceLayer.USER, 12346L, null);
            throw new AssertionError("Expected CubeLutParser to reject " + label);
        } catch (IllegalArgumentException expected) {
            // expected
        }
    }

    private static void testLutRegistryBuiltInAndReload() throws Exception {
        Path tempDir = Files.createTempDirectory("metallum-lut-reg-");
        try {
            LutRegistry registry = new LutRegistry(ColorGradingAndLutTests.class.getClassLoader(), tempDir);
            registry.reload();
            List<CubeLut> all = registry.all();
            require(all.size() >= 3, "Expected at least 3 built-in 3D LUTs");
            CubeLut warm = registry.find("metallum:warm_film").orElseThrow();
            CubeLut cold = registry.find("metallum:cold_cinema").orElseThrow();
            CubeLut vintage = registry.find("metallum:vintage_matte").orElseThrow();
            require(warm.size() == 17 && cold.size() == 17 && vintage.size() == 17,
                    "Built-in LUTs must be 17x17x17");
            require(warm.cacheKey() != 0L && warm.cacheKey() != cold.cacheKey(),
                    "LUT cache keys must be non-zero and distinct");

            // Drop a valid user LUT + corrupt file, then reload and modify user LUT to confirm cacheKey changes
            Path userCube = tempDir.resolve("sunset_custom.cube");
            Files.writeString(userCube, """
                    TITLE "Sunset Custom"
                    LUT_3D_SIZE 2
                    0 0 0
                    1 0 0
                    0 1 0
                    1 1 0
                    0 0 1
                    1 0 1
                    0 1 1
                    1 1 1
                    """);
            Files.writeString(tempDir.resolve("broken.cube"), "not a cube lut");
            registry.reload();
            CubeLut firstLoad = registry.find("custom:sunset-custom")
                    .orElseThrow(() -> new AssertionError("User LUT must load on reload"));
            long firstKey = firstLoad.cacheKey();

            Files.writeString(userCube, """
                    TITLE "Sunset Custom"
                    LUT_3D_SIZE 2
                    0 0 0
                    0.95 0 0
                    0 1 0
                    1 1 0
                    0 0 1
                    1 0 1
                    0 1 1
                    1 1 1
                    """);
            registry.reload();
            CubeLut reloaded = registry.find("custom:sunset-custom").orElseThrow();
            require(reloaded.cacheKey() != firstKey,
                    "Modified .cube content must invalidate GPU cacheKey");
        } finally {
            deleteRecursively(tempDir);
        }
    }

    private static void testColorGradingDefaultsAndInvariants() {
        ColorGradingProfile defaults = ColorGradingProfile.DEFAULTS;
        require(defaults.tonemapOperator() == TonemapOperator.VANILLA,
                "Default tonemapper must be VANILLA to keep existing styles unchanged");
        require(!defaults.autoExposureEnabled() && !defaults.hasLut(),
                "Default autoExposureEnabled and LUT must start disabled");

        ColorGradingProfile clamped = defaults
                .withAutoExposureMinEv(1.5f)
                .withAutoExposureMaxEv(-0.5f)
                .withExposureEv(Float.NaN)
                .withContrast(5.0f)
                .withSaturation(-1.0f);
        require(clamped.autoExposureMinEv() <= clamped.autoExposureMaxEv(),
                "autoExposureMinEv must auto-clamp <= autoExposureMaxEv");
        require(Float.isFinite(clamped.exposureEv()) && clamped.exposureEv() == 0.0f,
                "Non-finite exposureEv must fall back safely");
        require(Math.abs(clamped.contrast() - ColorGradingProfile.MAX_CONTRAST) < 1.0e-5f
                        && clamped.saturation() == ColorGradingProfile.MIN_SATURATION,
                "Grading multipliers must clamp to legal bounds");

        var grades = new java.util.HashSet<ColorGradingProfile>();
        for (VisualStyle style : VisualStyle.selectableValues()) {
            var def = VisualStyleRegistry.global().find(style.styleId()).orElseThrow();
            var grade = def.postProcess().colorGrading();
            require(grades.add(grade), "Duplicate palette for " + style);
            require(grade.equals(ColorGradingProfile.DEFAULTS) == (style == VisualStyle.VANILLA),
                    "Only Vanilla should have identity grading");
            require(!grade.autoExposureEnabled() && grade.lutId().equals(ColorGradingProfile.LUT_NONE),
                    "Built-in styles should not require auto-exposure or external LUTs");
        }
        require(grades.size() == 4, "Expected four selectable palettes");
    }

    private static void testTonemapReferenceCurves() {
        float[] testLuminances = {0.0f, 0.05f, 0.18f, 0.5f, 1.0f, 2.5f, 10.0f};
        for (TonemapOperator op : TonemapOperator.values()) {
            float prev = -1.0f;
            for (float v : testLuminances) {
                float[] mapped = referenceTonemapSdr(v, v, v, op);
                for (float ch : mapped) {
                    require(Float.isFinite(ch) && ch >= 0.0f && ch <= 1.0001f,
                            "Non-finite or out-of-range SDR tonemap output for " + op);
                }
                require(mapped[0] + 1.0e-5f >= prev,
                        "Tonemap operator " + op + " must be monotonically non-decreasing in luminance");
                prev = mapped[0];
            }
        }
        // Bright highlight separation between VANILLA vs AGX vs ACES
        float vanillaMid = referenceTonemapSdr(1.0f, 1.0f, 1.0f, TonemapOperator.VANILLA)[0];
        float acesMid = referenceTonemapSdr(1.0f, 1.0f, 1.0f, TonemapOperator.ACES)[0];
        float agxMid = referenceTonemapSdr(1.0f, 1.0f, 1.0f, TonemapOperator.AGX)[0];
        require(Math.abs(vanillaMid - acesMid) > 0.05f && Math.abs(acesMid - agxMid) > 0.01f,
                "Tonemapper operators must produce distinct response curves");
    }

    private static float[] referenceTonemapSdr(final float r, final float g, final float b, final TonemapOperator op) {
        return switch (op) {
            case VANILLA -> new float[]{Math.clamp(r, 0.0f, 1.0f), Math.clamp(g, 0.0f, 1.0f), Math.clamp(b, 0.0f, 1.0f)};
            case FILMIC -> {
                float[] c = {hable(r * 2.0f), hable(g * 2.0f), hable(b * 2.0f)};
                float ws = 1.0f / hable(11.2f);
                yield new float[]{Math.clamp(c[0] * ws, 0.0f, 1.0f), Math.clamp(c[1] * ws, 0.0f, 1.0f), Math.clamp(c[2] * ws, 0.0f, 1.0f)};
            }
            case PBR_NEUTRAL -> {
                float xMin = Math.min(r, Math.min(g, b));
                float offset = xMin < 0.08f ? xMin - 6.25f * xMin * xMin : 0.04f;
                float cr = r - offset, cg = g - offset, cb = b - offset;
                float peak = Math.max(cr, Math.max(cg, cb));
                float start = 0.76f;
                if (peak < start) {
                    yield new float[]{Math.clamp(cr, 0.0f, 1.0f), Math.clamp(cg, 0.0f, 1.0f), Math.clamp(cb, 0.0f, 1.0f)};
                }
                float d = 1.0f - start;
                float newPeak = 1.0f - d * d / Math.max(peak + d - start, 1.0e-5f);
                float scale = newPeak / Math.max(peak, 1.0e-6f);
                cr *= scale; cg *= scale; cb *= scale;
                float desat = 1.0f - 1.0f / (0.15f * (peak - newPeak) + 1.0f);
                yield new float[]{
                        Math.clamp(cr + (newPeak - cr) * desat, 0.0f, 1.0f),
                        Math.clamp(cg + (newPeak - cg) * desat, 0.0f, 1.0f),
                        Math.clamp(cb + (newPeak - cb) * desat, 0.0f, 1.0f)
                };
            }
            case ACES -> new float[]{aces(r), aces(g), aces(b)};
            case AGX -> {
                double[] v = {
                        0.842479062253094 * r + 0.0784335999999992 * g + 0.0792237451477643 * b,
                        0.0423282422610123 * r + 0.878468636469772 * g + 0.0791661274605434 * b,
                        0.0423756549057051 * r + 0.0784336 * g + 0.879142973793104 * b
                };
                double minEv = -12.47393, maxEv = 4.026069;
                double[] t = new double[3];
                for (int i = 0; i < 3; i++) {
                    double ev = Math.clamp(Math.log(Math.max(v[i], 1.0e-10)) / Math.log(2.0), minEv, maxEv);
                    double x = (ev - minEv) / (maxEv - minEv);
                    double x2 = x * x, x4 = x2 * x2;
                    t[i] = 15.5 * x4 * x2 - 40.14 * x4 * x + 31.96 * x4 - 6.868 * x2 * x + 0.4298 * x2 + 0.1191 * x - 0.00232;
                }
                double outR = Math.clamp(1.19687900512017 * t[0] - 0.0980208811401368 * t[1] - 0.0990297440797205 * t[2], 0.0, 1.0);
                double outG = Math.clamp(-0.0528968517574562 * t[0] + 1.15190312990417 * t[1] - 0.0989611768448433 * t[2], 0.0, 1.0);
                double outB = Math.clamp(-0.0529716355144438 * t[0] - 0.0980434501171241 * t[1] + 1.15107367264116 * t[2], 0.0, 1.0);
                yield new float[]{(float) Math.pow(outR, 2.2), (float) Math.pow(outG, 2.2), (float) Math.pow(outB, 2.2)};
            }
        };
    }

    private static float hable(final float x) {
        float num = x * (0.15f * x + 0.05f) + 0.004f;
        float den = x * (0.15f * x + 0.50f) + 0.06f;
        return num / Math.max(den, 1.0e-5f) - (0.02f / 0.30f);
    }

    private static float aces(final float x) {
        float a = x * (2.51f * x + 0.03f);
        float b = x * (2.43f * x + 0.59f) + 0.14f;
        return Math.clamp(a / Math.max(b, 1.0e-5f), 0.0f, 1.0f);
    }

    private static void testJsonSparseDeltaAndBackwardCompatibility() throws Exception {
        Path tempDir = Files.createTempDirectory("metallum-grading-json-");
        try {
            // Pre-Stage-3A legacy JSON without postProcess color grading fields
            String pre3aJson = """
                    {
                      "schemaVersion": 1,
                      "id": "custom:legacy_pre3a",
                      "name": "Legacy Pre3A",
                      "extends": "metallum:natural",
                      "postProcess": {
                        "hdrStrength": 1.25
                      }
                    }
                    """;
            Files.writeString(tempDir.resolve("legacy_pre3a.json"), pre3aJson);
            VisualStyleRegistry registry = new VisualStyleRegistry(ColorGradingAndLutTests.class.getClassLoader(), tempDir);
            VisualStyleDefinition legacyDef = registry.find("custom:legacy_pre3a").orElseThrow();
            require(Math.abs(legacyDef.postProcess().hdrStrength() - 1.25f) < 1.0e-5f
                            && legacyDef.postProcess().colorGrading().equals(ColorGradingProfile.DEFAULTS),
                    "Pre-Stage-3A JSON must load cleanly with neutral VANILLA color grading defaults");

            // Sparse delta write + reload with modified grading + LUT
            VisualStyleDefinition parent = registry.resolveOrDefault("metallum:natural");
            ColorGradingProfile graded = ColorGradingProfile.DEFAULTS
                    .withTonemapOperator(TonemapOperator.AGX)
                    .withExposureEv(0.65f)
                    .withAutoExposureEnabled(true)
                    .withContrast(1.18f)
                    .withLutId("metallum:warm_film")
                    .withLutStrength(0.85f)
                    .withVignetteStrength(0.25f);
            VisualStyleDefinition custom = new VisualStyleDefinition(
                    "custom:film_grade",
                    "Film Grade",
                    parent.id(),
                    VisualStyleDefinition.SourceLayer.USER,
                    parent.profile(),
                    parent.postProcess().withColorGrading(graded),
                    tempDir.resolve("film_grade.json")
            );
            String sparseJson = VisualStyleJsonCodec.toJson(custom, parent);
            require(sparseJson.contains("\"tonemapOperator\": \"agx\"")
                            && sparseJson.contains("\"lutId\": \"metallum:warm_film\"")
                            && !sparseJson.contains("saturation"),
                    "Sparse delta JSON must write changed grading fields and omit unchanged defaults");
            Files.writeString(tempDir.resolve("film_grade.json"), sparseJson);
            registry.reload();
            VisualStyleDefinition roundTripped = registry.find("custom:film_grade").orElseThrow();
            require(roundTripped.postProcess().colorGrading().equals(graded),
                    "Sparse JSON write -> registry reload must round-trip all ColorGradingProfile fields identically");
        } finally {
            deleteRecursively(tempDir);
        }
    }

    private static void testEditSessionColorGradingRollback() throws Exception {
        VisualStyleRuntime.resetForTests();
        Path tempDir = Files.createTempDirectory("metallum-grading-session-");
        try {
            Path stylesDir = tempDir.resolve("styles");
            VisualStyleRegistry styleReg = new VisualStyleRegistry(ColorGradingAndLutTests.class.getClassLoader(), stylesDir);
            FilePresetRepository repo = new FilePresetRepository(styleReg, stylesDir, null);

            StyleEditSession.RuntimeBridge runtimeBridge = new StyleEditSession.RuntimeBridge() {
                @Override
                public StyleEditSession.Snapshot capture() {
                    return new StyleEditSession.Snapshot(
                            VisualStyleRuntime.activeStyleId(),
                            VisualStyleRuntime.activeStyle(),
                            VisualStyleRuntime.activeCustomization(),
                            VisualStyleRuntime.activeProfile(),
                            VisualStyleRuntime.activeColorGrading(),
                            new HdrConfig(HdrMode.AUTO, HdrSourceEncoding.SRGB, 1.0f, 0.22f, false, false),
                            0.30f,
                            1.0f,
                            Optional.empty(),
                            Optional.empty()
                    );
                }

                @Override
                public void preview(final StyleDraft draft, final StyleEditSession.Snapshot baseline) {
                    VisualStyleRuntime.setFullAppearance(
                            draft.styleId(),
                            draft.baseStyle(),
                            draft.customization(),
                            draft.effectiveProfile(),
                            draft.colorGrading()
                    );
                }

                @Override
                public void rollback(final StyleEditSession.Snapshot baseline) {
                    VisualStyleRuntime.setFullAppearance(
                            baseline.styleId(),
                            baseline.style(),
                            baseline.customization(),
                            baseline.profile(),
                            baseline.colorGrading()
                    );
                }

                @Override
                public void commit(
                        final StyleDraft draft,
                        final PresetEntry selectedPreset,
                        final boolean clearActiveOverride,
                        final StyleEditSession.Snapshot baseline
                ) {
                }
            };

            StyleEditSession session = new StyleEditSession(repo, runtimeBridge);
            ColorGradingProfile initialGrading = VisualStyleRuntime.activeColorGrading();
            ColorGradingProfile editedGrading = initialGrading
                    .withTonemapOperator(TonemapOperator.ACES)
                    .withExposureEv(-0.45f)
                    .withLutId("metallum:cold_cinema");
            session.updateDraft(session.draft().withColorGrading(editedGrading));
            require(VisualStyleRuntime.activeColorGrading().equals(editedGrading),
                    "Live preview must push updated ColorGradingProfile to VisualStyleRuntime");

            session.rollback();
            require(VisualStyleRuntime.activeColorGrading().equals(initialGrading),
                    "Cancel rollback must restore pre-edit ColorGradingProfile in VisualStyleRuntime");
        } finally {
            VisualStyleRuntime.resetForTests();
            deleteRecursively(tempDir);
        }
    }

    private static void deleteRecursively(final Path root) throws IOException {
        try (var stream = Files.walk(root)) {
            for (Path p : stream.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
