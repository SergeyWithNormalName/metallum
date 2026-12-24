package com.metallum.client.gui.style;

import com.metallum.client.renderer.style.ColorGradingProfile;
import com.metallum.client.renderer.style.ContextOverrideProfile;
import com.metallum.client.renderer.style.LinearColor;
import com.metallum.client.renderer.style.ResolvedStyleFrame;
import com.metallum.client.renderer.style.StyleContextOverrides;
import com.metallum.client.renderer.style.StyleWorldPreviewOverride;
import com.metallum.client.renderer.style.TonemapOperator;
import com.metallum.client.renderer.style.VisualStyle;
import com.metallum.client.renderer.style.VisualStyleDefinition;
import com.metallum.client.renderer.style.VisualStyleJsonCodec;
import com.metallum.client.renderer.style.VisualStyleRegistry;

import java.io.ByteArrayOutputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.zip.GZIPOutputStream;

/**
 * Dependency-free tests for Stage 5 features:
 * <ul>
 *   <li>{@link StyleShareCodec} MACLUMA1 compression, raw JSON auto-detect, and zip-bomb / malformed guards</li>
 *   <li>{@link StylePreviewWidget} split-screen clamp, divider mapping, and label-fit logic</li>
 *   <li>{@link StylePreviewUniformsAbi} 864-byte ABI layout, scene routing, and 30 FPS water schedule tracker</li>
 *   <li>{@link MetalStylePreviewRenderer} headless fallback safety and clean close()</li>
 * </ul>
 */
public final class Stage5PreviewAndSharingTests {
    private Stage5PreviewAndSharingTests() {
    }

    public static void main(final String[] args) throws Exception {
        testShareCodecRoundTripAndRawJsonFallback();
        testShareCodecGuardsZipBombsAndCorruption();
        testSplitScreenMathAndCompareModel();
        testPreviewUniformsAbiAndScheduleTracker();
        testHeadlessMetalPreviewFallbackSafety();
        testWorldPreviewOverrideLifecycle();
        testWorldSceneModeAndBaseCaptureStateMachine();
        testBuiltInStyleNameKeyContract();
        System.out.println("Stage 5 preview & sharing unit tests passed");
    }

    private static void testShareCodecRoundTripAndRawJsonFallback() throws Exception {
        Path tempDir = Files.createTempDirectory("metallum-stage5-share-");
        try {
            VisualStyleRegistry registry = new VisualStyleRegistry(Stage5PreviewAndSharingTests.class.getClassLoader(), tempDir);
            FilePresetRepository repo = new FilePresetRepository(registry, tempDir.resolve("styles"), null);
            PresetEntry baseRealism = repo.listAll().stream()
                    .filter(entry -> entry.builtIn() && entry.id().equals(VisualStyle.REALISM.styleId()))
                    .findFirst()
                    .orElseThrow();

            StyleDraft custom = baseRealism.toDraft()
                    .withName("Nordic Cinema")
                    .withHdrStrength(1.62f)
                    .withColorGrading(new ColorGradingProfile(
                            TonemapOperator.AGX, 0.35f, false, -1.0f, 1.5f, 1.2f,
                            1.18f, 1.08f, 0.14f, -0.15f, 0.06f, 0.22f,
                            "metallum:warm_film", 0.72f
                    ))
                    .withActiveContext(com.metallum.client.renderer.style.StyleContext.NETHER)
                    .withActiveContextDraft(new StyleDraft.ContextDraft(
                            true,
                            ContextOverrideProfile.EMPTY
                                    .withFogDensityScale(1.45f)
                                    .withExposureOffsetEv(-0.4f)
                    ));

            VisualStyleDefinition customDef = custom.toDefinition();
            String code = StyleShareCodec.encode(customDef, baseRealism.definition());
            require(code.startsWith(StyleShareCodec.PREFIX), "Share code must start with MACLUMA1:");
            require(!code.contains("\n") && !code.contains(" "), "Share code must be single-line");

            // Allow chat clients wrapping whitespace inside MACLUMA1 payload
            String wrapped = "  " + code.substring(0, 20) + "\n" + code.substring(20) + "  ";
            VisualStyleDefinition importedFromCode = repo.importJson(wrapped);
            require(importedFromCode.name().equals("Nordic Cinema"), "Decoded preset name mismatch");
            require(Math.abs(importedFromCode.postProcess().hdrStrength() - 1.62f) < 1.0e-5f,
                    "Decoded HDR strength mismatch");
            require(importedFromCode.postProcess().colorGrading().tonemapOperator() == TonemapOperator.AGX,
                    "Decoded tonemap operator mismatch");
            require(Math.abs(importedFromCode.overrides().get(com.metallum.client.renderer.style.StyleContext.NETHER)
                    .fogDensityScale() - 1.45f) < 1.0e-5f,
                    "Decoded Nether override mismatch");

            // Raw pretty JSON remains directly importable
            String prettyJson = repo.exportJson(customDef, baseRealism.definition());
            require(prettyJson.trim().startsWith("{"), "Expected raw JSON object");
            VisualStyleDefinition importedFromJson = repo.importJson(prettyJson);
            require(importedFromJson.postProcess().colorGrading().equals(customDef.postProcess().colorGrading()),
                    "Raw JSON import fallback must preserve ColorGradingProfile");
        } finally {
            deleteRecursively(tempDir);
        }
    }

    private static void testShareCodecGuardsZipBombsAndCorruption() {
        expectIllegalArg(() -> StyleShareCodec.decodeToJson(null), "Null clipboard");
        expectIllegalArg(() -> StyleShareCodec.decodeToJson("   "), "Blank clipboard");
        expectIllegalArg(() -> StyleShareCodec.decodeToJson("NOTACODE:abc"), "Wrong prefix");
        expectIllegalArg(() -> StyleShareCodec.decodeToJson("MACLUMA1:"), "Empty payload");
        expectIllegalArg(() -> StyleShareCodec.decodeToJson("MACLUMA1:!!!invalid_base64!!!"), "Bad base64");
        expectIllegalArg(
                () -> StyleShareCodec.decodeToJson("MACLUMA1:" + Base64.getUrlEncoder().withoutPadding()
                        .encodeToString("not-gzip".getBytes(StandardCharsets.US_ASCII))),
                "Corrupt gzip stream"
        );

        // Invalid UTF-8 bytes wrapped in valid gzip must be rejected strictly
        byte[] badUtf8Gzip = gzip(new byte[]{(byte) 0xFF, (byte) 0xFE, (byte) 0xFD, (byte) 0x80});
        String badUtf8Code = StyleShareCodec.PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(badUtf8Gzip);
        expectIllegalArg(() -> StyleShareCodec.decodeToJson(badUtf8Code), "Invalid UTF-8 payload");

        // Zip bomb (> 64 KB decompressed)
        byte[] bombRaw = new byte[StyleShareCodec.MAX_DECOMPRESSED_BYTES + 2048];
        java.util.Arrays.fill(bombRaw, (byte) 'a');
        String bombCode = StyleShareCodec.PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(gzip(bombRaw));
        expectIllegalArg(() -> StyleShareCodec.decodeToJson(bombCode), "Zip bomb exceeding 64 KB limit");
    }

    private static void testSplitScreenMathAndCompareModel() {
        require(Math.abs(StylePreviewWidget.clampSplitPos(-2.0f) - StylePreviewWidget.MIN_SPLIT) < 1.0e-6f,
                "Negative split must clamp to MIN_SPLIT");
        require(Math.abs(StylePreviewWidget.clampSplitPos(9.0f) - StylePreviewWidget.MAX_SPLIT) < 1.0e-6f,
                "Overflow split must clamp to MAX_SPLIT");
        require(Math.abs(StylePreviewWidget.clampSplitPos(Float.NaN) - 0.5f) < 1.0e-6f,
                "NaN split must recover to 0.5");

        int sx = StylePreviewWidget.splitX(100, 200, 0.25f);
        require(sx == 150, "Expected splitX=150 for x=100,w=200,0.25, got " + sx);
        float fromMouse = StylePreviewWidget.computeSplitFromMouse(100.0, 100, 200);
        require(Math.abs(fromMouse - StylePreviewWidget.MIN_SPLIT) < 1.0e-6f,
                "Edge click must clamp to MIN_SPLIT");

        require(!StylePreviewWidget.canFitLabel(20, 24), "Label wider than half preview must hide");
        require(StylePreviewWidget.canFitLabel(40, 24), "Label with >= 8px margin must fit");

        StylePreviewWidget.CompareModel model = new StylePreviewWidget.CompareModel();
        require(!model.enabled(), "Compare must default to disabled");
        model.toggle();
        require(model.enabled() && Math.abs(model.splitPos() - 0.5f) < 1.0e-6f,
                "Toggling compare on must initialize at 0.5");
        model.setSplitPos(0.88f);
        model.toggle();
        model.toggle();
        require(Math.abs(model.splitPos() - 0.88f) < 1.0e-6f,
                "Remembered split position should persist across toggles while valid");
    }

    private static void testPreviewUniformsAbiAndScheduleTracker() {
        require(StylePreviewUniformsAbi.resolveSceneId(StyleCategory.BASIC, PreviewCondition.DAY) == StylePreviewUniformsAbi.SCENE_VALLEY,
                "BASIC -> SCENE_VALLEY");
        require(StylePreviewUniformsAbi.resolveSceneId(StyleCategory.ATMOSPHERE, PreviewCondition.RAIN) == StylePreviewUniformsAbi.SCENE_MOUNTAINS,
                "ATMOSPHERE.RAIN -> SCENE_MOUNTAINS");
        require(StylePreviewUniformsAbi.resolveConditionMode(PreviewCondition.THUNDER) == StylePreviewUniformsAbi.COND_THUNDER,
                "THUNDER -> COND_THUNDER");
        require(StylePreviewUniformsAbi.resolveSceneId(StyleCategory.WATER, PreviewCondition.ABOVE_WATER) == StylePreviewUniformsAbi.SCENE_WATER_SURFACE,
                "WATER.ABOVE_WATER -> SCENE_WATER_SURFACE");
        require(StylePreviewUniformsAbi.resolveSceneId(StyleCategory.WATER, PreviewCondition.UNDERWATER) == StylePreviewUniformsAbi.SCENE_WATER_UNDER,
                "WATER.UNDERWATER -> SCENE_WATER_UNDER");
        require(StylePreviewUniformsAbi.resolveSceneId(StyleCategory.DIMENSIONS, PreviewCondition.CAVE) == StylePreviewUniformsAbi.SCENE_CAVE,
                "DIMENSIONS.CAVE -> SCENE_CAVE");

        StyleDraft realism = StyleDraft.defaultsFor(VisualStyle.REALISM, "Realism")
                .withColorGrading(ColorGradingProfile.DEFAULTS.withTonemapOperator(TonemapOperator.ACES).withExposureEv(0.75f));
        StyleDraft vanilla = StyleDraft.defaultsFor(VisualStyle.VANILLA, "Vanilla");

        require(StylePreviewUniformsAbi.isAnimatedWaterScene(StyleCategory.WATER, PreviewCondition.ABOVE_WATER, realism.effectiveProfile()),
                "Water surface must animate");
        require(StylePreviewUniformsAbi.isAnimatedWaterScene(StyleCategory.BASIC, PreviewCondition.DAY, realism.effectiveProfile()),
                "Valley with enhanced waves must animate");
        require(!StylePreviewUniformsAbi.isAnimatedWaterScene(StyleCategory.COLOR_POST, PreviewCondition.DAY, vanilla.effectiveProfile()),
                "Static Color Post scene must stay dirty-only");

        ResolvedStyleFrame baseFrame = ResolvedStyleFrame.identity(vanilla.effectiveProfile(), vanilla.colorGrading());
        ResolvedStyleFrame draftFrame = StylePreviewUniformsAbi.resolvePreviewFrame(
                StyleCategory.COLOR_POST, PreviewCondition.NIGHT,
                realism.effectiveProfile(), realism.colorGrading(), StyleContextOverrides.EMPTY);

        try (Arena arena = Arena.ofConfined()) {
            MemorySegment seg = arena.allocate(StylePreviewUniformsAbi.TOTAL_BYTES);
            StylePreviewUniformsAbi.packUniforms(
                    seg, StyleCategory.COLOR_POST, PreviewCondition.NIGHT, 1.5f,
                    true, 0.35f,
                    baseFrame, vanilla.postProcess(),
                    draftFrame, realism.postProcess()
            );
            ByteBuffer view = seg.asByteBuffer().order(ByteOrder.nativeOrder());
            require(view.getInt(0) == StylePreviewUniformsAbi.SCENE_COLOR_CONTRAST, "Header sceneId mismatch");
            require(view.getInt(4) == StylePreviewUniformsAbi.COND_NIGHT, "Header condMode mismatch");
            require(Math.abs(view.getFloat(12) - 0.35f) < 1.0e-5f, "Header splitPos mismatch");
            require(view.getInt(24) == 1, "Header compareEnabled flag mismatch");
            require(view.getFloat(StylePreviewUniformsAbi.BASE_OFFSET + 400) == vanilla.effectiveProfile().clouds().thickness()
                            && view.getFloat(StylePreviewUniformsAbi.DRAFT_OFFSET + 408) == draftFrame.profile().clouds().rim(),
                    "Cloud sliders must reach both sides of the scene preview");
            require(view.getInt(StylePreviewUniformsAbi.BASE_OFFSET + 320) == vanilla.colorGrading().tonemapOperator().nativeId(),
                    "Base tonemap operator offset mismatch");
            require(view.getInt(StylePreviewUniformsAbi.DRAFT_OFFSET + 320) == TonemapOperator.ACES.nativeId(),
                    "Draft tonemap operator offset mismatch");
            require(Math.abs(view.getFloat(StylePreviewUniformsAbi.DRAFT_OFFSET + 324) - 0.75f) < 1.0e-5f,
                    "Draft exposureEv offset mismatch");
        }

        // Dirty-only + 30 FPS water throttle verification
        StylePreviewUniformsAbi.RenderScheduleTracker tracker = new StylePreviewUniformsAbi.RenderScheduleTracker();
        long t0 = 1_000_000_000L;
        require(tracker.shouldRender(StyleCategory.COLOR_POST, PreviewCondition.DAY, realism, false, 0.5f, t0, true),
                "First frame must always render");
        tracker.recordRendered(StyleCategory.COLOR_POST, PreviewCondition.DAY, realism, false, 0.5f, t0);
        require(!tracker.shouldRender(StyleCategory.COLOR_POST, PreviewCondition.DAY, realism, false, 0.5f, t0 + 1_000_000_000L, true),
                "Static scene with identical state must not re-render");
        require(tracker.shouldRender(StyleCategory.COLOR_POST, PreviewCondition.DAY, realism, true, 0.5f, t0 + 1_000_000_000L, true),
                "Toggling split-screen must mark dirty");
        require(tracker.shouldRender(StyleCategory.WATER, PreviewCondition.ABOVE_WATER, realism, false, 0.5f, t0 + 2_000_000_000L, true),
                "Switching to water category must render immediately");
        tracker.recordRendered(StyleCategory.WATER, PreviewCondition.ABOVE_WATER, realism, false, 0.5f, t0 + 2_000_000_000L);
        require(!tracker.shouldRender(StyleCategory.WATER, PreviewCondition.ABOVE_WATER, realism, false, 0.5f, t0 + 2_005_000_000L, true),
                "Water scene within 5ms must be capped by 30 FPS throttle");
        require(tracker.shouldRender(StyleCategory.WATER, PreviewCondition.ABOVE_WATER, realism, false, 0.5f,
                t0 + 2_000_000_000L + StylePreviewUniformsAbi.WATER_ANIMATION_INTERVAL_NANOS, true),
                "Water scene after 33.3ms must advance animation frame");
        require(tracker.shouldRender(StyleCategory.COLOR_POST, PreviewCondition.DAY, realism, false, 0.5f, t0, false),
                "Missing GPU target texture must force re-render");
    }

    private static void testHeadlessMetalPreviewFallbackSafety() {
        MetalStylePreviewRenderer renderer = new MetalStylePreviewRenderer();
        StyleDraft draft = StyleDraft.defaultsFor(VisualStyle.REALISM, "Realism");
        require(renderer.isDirtyForTest(StyleCategory.BASIC, PreviewCondition.DAY, draft,
                StylePreviewRenderer.CompareState.OFF, 1_000_000_000L),
                "Fresh renderer must be dirty before first render");
        renderer.close();
        renderer.close();
    }

    private static void testWorldPreviewOverrideLifecycle() {
        try {
            StyleWorldPreviewOverride.clearForTest();
            require(!StyleWorldPreviewOverride.isAnyActive(), "Override must start inactive");
            require(StyleWorldPreviewOverride.applyTimeTickOverride(30_000L) == 30_000L,
                    "No time override must preserve exact ticks");
            require(Math.abs(StyleWorldPreviewOverride.overrideRainLevel(0.42f) - 0.42f) < 1.0e-6f,
                    "No weather override must preserve exact rain");

            StyleWorldPreviewOverride.setModesForTest(
                    StyleWorldPreviewOverride.TimeMode.SUNSET,
                    StyleWorldPreviewOverride.WeatherMode.NONE
            );
            require(StyleWorldPreviewOverride.hasTimeOverride() && !StyleWorldPreviewOverride.hasWeatherOverride(),
                    "Time-only override must leave weather untouched");
            require(StyleWorldPreviewOverride.applyTimeTickOverride(50_000L) == 48_000L + StyleWorldPreviewOverride.TIME_SUNSET_TICKS,
                    "Time override must preserve day count while setting sunset ticks");

            StyleWorldPreviewOverride.setModesForTest(
                    StyleWorldPreviewOverride.TimeMode.NIGHT,
                    StyleWorldPreviewOverride.WeatherMode.THUNDER
            );
            require(StyleWorldPreviewOverride.overrideRainLevel(0.0f) == 1.0f
                    && StyleWorldPreviewOverride.overrideThunderLevel(0.0f) == 1.0f,
                    "Thunder override must force rain=1 and thunder=1");

            StyleWorldPreviewOverride.clearForTest();
            require(!StyleWorldPreviewOverride.isAnyActive(), "clear() must reset all overrides");
            require(StyleWorldPreviewOverride.applyTimeTickOverride(15_432L) == 15_432L,
                    "After clear(), exact world ticks must resume");
        } finally {
            StyleWorldPreviewOverride.clearForTest();
        }
    }

    private static void testWorldSceneModeAndBaseCaptureStateMachine() {
        require(PreviewSourceMode.resolveEffective(false, PreviewSourceMode.WORLD) == PreviewSourceMode.SCENE,
                "Main menu (no world) must always use SCENE mode");
        require(PreviewSourceMode.resolveEffective(true, PreviewSourceMode.WORLD) == PreviewSourceMode.WORLD,
                "Loaded world must default to WORLD mode");
        require(PreviewSourceMode.resolveEffective(true, PreviewSourceMode.SCENE) == PreviewSourceMode.SCENE,
                "Manual toggle to SCENE must stay SCENE even in world");
        require(StyleCategory.BASIC.conditionsFor(true).getFirst() == PreviewCondition.AS_IN_WORLD,
                "World mode BASIC must prepend AS_IN_WORLD");
        require(!StyleCategory.BASIC.conditions().contains(PreviewCondition.AS_IN_WORLD),
                "Scene mode BASIC conditions must remain clean");

        LiveWorldPreviewCapturer.BaseCaptureStateMachine sm = new LiveWorldPreviewCapturer.BaseCaptureStateMachine();
        require(sm.phase() == LiveWorldPreviewCapturer.BaseCapturePhase.IDLE, "Must start IDLE");
        require(!sm.beginWorldFrame(), "IDLE must not trigger Base capture frame");

        // Enable Split-Screen compare -> arms 1-frame Base capture
        sm.updateInputs(true, "base-v1");
        require(sm.phase() == LiveWorldPreviewCapturer.BaseCapturePhase.NEED_BASE_CAPTURE,
                "Enabling compare must arm Base capture");
        require(sm.beginWorldFrame(), "Next world frame must swap transiently to Base");
        require(sm.phase() == LiveWorldPreviewCapturer.BaseCapturePhase.CAPTURING_BASE_THIS_FRAME,
                "Phase must enter CAPTURING_BASE_THIS_FRAME");
        require(sm.consumeCaptureTargetIsBase(), "Capture point must direct to liveBaseTexture");
        require(sm.phase() == LiveWorldPreviewCapturer.BaseCapturePhase.READY,
                "Post-capture must mark Base READY and keep subsequent frames on Draft");

        // Changing slider on Draft ONLY (same baseKey) must NOT re-capture Base
        sm.updateInputs(true, "base-v1");
        require(sm.phase() == LiveWorldPreviewCapturer.BaseCapturePhase.READY,
                "Draft-only slider changes must keep cached liveBaseTexture READY");

        // Changing condition or window size (new baseKey) must re-arm 1-frame Base capture
        sm.updateInputs(true, "base-v2");
        require(sm.phase() == LiveWorldPreviewCapturer.BaseCapturePhase.NEED_BASE_CAPTURE,
                "Base key change must trigger re-capture");

        sm.updateInputs(false, null);
        require(sm.phase() == LiveWorldPreviewCapturer.BaseCapturePhase.IDLE,
                "Disabling compare must return to IDLE");
    }

    private static void testBuiltInStyleNameKeyContract() {
        VisualStyleRegistry reg = VisualStyleRegistry.global();
        for (VisualStyle style : VisualStyle.values()) {
            VisualStyleDefinition def = reg.find(style.styleId()).orElseThrow();
            String expectedKey = "metallum.style." + style.persistentName();
            require(expectedKey.equals(def.nameKey()),
                    "Built-in style " + style.styleId() + " missing expected nameKey " + expectedKey + ", got " + def.nameKey());
        }
        // Extending a built-in style as a user preset must NEVER inherit the built-in nameKey
        VisualStyleDefinition realism = reg.find(VisualStyle.REALISM.styleId()).orElseThrow();
        VisualStyleJsonCodec.RawStyleDocument userRaw = VisualStyleJsonCodec.parseRaw("""
                {"schemaVersion":1,"id":"custom:my_preset","name":"My Preset","extends":"metallum:realism"}
                """, null);
        VisualStyleDefinition userDef = VisualStyleJsonCodec.resolveAgainstParent(
                userRaw, realism, VisualStyleDefinition.SourceLayer.USER, null, false);
        require(userDef.nameKey() == null && "My Preset".equals(userDef.localizedName()),
                "User preset must never inherit parent's nameKey");

        // Re-enumerating the mod's bundled JSONs via ResourceManager must keep SourceLayer.BUILTIN.
        try (var stream = VisualStyleRegistry.class.getClassLoader()
                .getResourceAsStream("assets/metallum/styles/realism.json")) {
            require(stream != null, "Missing built-in realism.json resource");
            byte[] realismBytes = stream.readAllBytes();
            var packLoc = net.minecraft.resources.Identifier.fromNamespaceAndPath("metallum", "styles/realism.json");
            var mockPack = (net.minecraft.server.packs.PackResources) java.lang.reflect.Proxy.newProxyInstance(
                    VisualStyleRegistry.class.getClassLoader(),
                    new Class<?>[]{net.minecraft.server.packs.PackResources.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "packId" -> "fabric";
                        default -> null;
                    });
            var bundledRes = new net.minecraft.server.packs.resources.Resource(
                    mockPack, () -> new java.io.ByteArrayInputStream(realismBytes));
            var rm = (net.minecraft.server.packs.resources.ResourceManager) java.lang.reflect.Proxy.newProxyInstance(
                    VisualStyleRegistry.class.getClassLoader(),
                    new Class<?>[]{net.minecraft.server.packs.resources.ResourceManager.class},
                    (proxy, method, args) -> "listResources".equals(method.getName())
                            ? java.util.Map.of(packLoc, bundledRes)
                            : null);
            var isolatedReg = new VisualStyleRegistry(VisualStyleRegistry.class.getClassLoader(), null);
            isolatedReg.reloadWithResourceManager(rm);
            VisualStyleDefinition reloadedRealism = isolatedReg.find("metallum:realism").orElseThrow();
            require(reloadedRealism.isBuiltInLayer(),
                    "Bundled realism.json enumerated by ResourceManager must remain SourceLayer.BUILTIN");
        } catch (java.io.IOException io) {
            throw new RuntimeException(io);
        }
    }

    private static byte[] gzip(final byte[] payload) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
                gzip.write(payload);
            }
            return out.toByteArray();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static void expectIllegalArg(final Runnable action, final String context) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("Expected IllegalArgumentException for: " + context);
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void deleteRecursively(final Path root) throws Exception {
        if (!Files.exists(root)) {
            return;
        }
        try (var stream = Files.walk(root)) {
            for (Path path : stream.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }
}
