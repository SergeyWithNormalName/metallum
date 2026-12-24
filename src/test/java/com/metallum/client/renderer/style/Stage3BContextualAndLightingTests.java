package com.metallum.client.renderer.style;

import com.metallum.client.gui.style.FilePresetRepository;
import com.metallum.client.gui.style.PresetEntry;
import com.metallum.client.gui.style.StyleCategory;
import com.metallum.client.gui.style.StyleDraft;
import com.metallum.client.gui.style.StyleEditSession;
import com.metallum.client.gui.style.StyleParameterRegistry;
import com.metallum.client.gui.style.StyleParameterSpec;
import com.metallum.client.hdr.HdrConfig;
import com.metallum.client.hdr.HdrMode;
import com.metallum.client.hdr.HdrSourceEncoding;
import com.metallum.client.lighting.EnvironmentDescriptor;
import com.metallum.client.lighting.SunShadowFrame;
import com.metallum.client.lighting.shader.EnvironmentShadowBindingAbi;
import com.metallum.client.metal.render.SunShadowGpuResources;
import com.metallum.client.renderer.DisplayOutputMode;
import com.metallum.client.renderer.LightingModel;
import com.metallum.client.renderer.LightingPreset;
import com.metallum.client.renderer.MetalExecutorKind;
import com.metallum.client.renderer.RenderContractMode;
import com.metallum.client.renderer.RendererFeatureMask;
import com.metallum.client.renderer.RendererGenerationConfig;
import com.metallum.client.renderer.SunShadowLayout;
import com.metallum.client.renderer.temporal.FrameContract;
import com.metallum.client.renderer.temporal.FrameState;
import com.metallum.client.renderer.temporal.Matrix4;
import org.joml.Matrix4f;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Verifies Stage 3B features:
 * - Celestial sunPathRotation 3D arc tilt & SunShadowFrame cascade validity at +/-90 degrees
 * - 640-byte EnvironmentShadow GPU uniform ABI & Stage 3B shader patcher hooks
 * - StyleContextBlender smooth cave/underwater/dimension transitions & reset()
 * - Sparse overrides JSON serialization and extends inheritance
 * - DIMENSIONS UI context switching, underwater visibility gating, and StyleEditSession rollback
 */
public final class Stage3BContextualAndLightingTests {
    private Stage3BContextualAndLightingTests() {
    }

    public static void main(final String[] args) throws Exception {
        testSunPathRotationGeometryAndShadowMatrixStability();
        testStage3BGpuUniformAbiAndShaderHooks();
        testStyleContextBlenderSmoothingAndLerping();
        testEndWithSkylight();
        testOverridesJsonSerializationAndInheritance();
        testDimensionsUiContextSwitchingAndRollback();
        System.out.println("Stage 3B contextual overrides & extended lighting tests passed");
    }

    private static void testEndWithSkylight() throws IOException {
        try (var in = Stage3BContextualAndLightingTests.class.getResourceAsStream(
                "/data/minecraft/dimension_type/the_end.json")) {
            require(in != null, "Missing Minecraft End dimension data");
            var data = com.google.gson.JsonParser.parseReader(new java.io.InputStreamReader(
                    in, java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
            boolean skylight = data.get("has_skylight").getAsBoolean();
            var blender = new StyleContextBlender();
            blender.step(StyleContextBlender.dimensionKind(true, skylight), 0, false, 0.016);
            require(blender.endWeight() == 1 && blender.caveWeight() == 0, "End must win over skylight heuristics");
            blender.step(StyleContextBlender.dimensionKind(false, true), 15, false, 0.016);
            require(blender.endWeight() == 0 && blender.netherWeight() == 0, "Overworld must reset End context");
            blender.step(StyleContextBlender.dimensionKind(false, false), 0, false, 0.016);
            require(blender.netherWeight() == 1, "Nether context without skylight");
        }
    }

    private static void testSunPathRotationGeometryAndShadowMatrixStability() {
        CelestialLightingProfile baseCelestial = VisualStyleProfiles.profile(VisualStyle.REALISM).celestialLighting();
        EnvironmentDescriptor baseline = EnvironmentDescriptor.celestial(
                EnvironmentDescriptor.Medium.AIR, 0.0f, 1.0f, 1.0f, 1.0f,
                1.0f, 0.8f, 0.8f, 0.8f, 0.0f, 0.0f, 1.0f);
        EnvironmentDescriptor zeroTilt = EnvironmentDescriptor.celestial(
                EnvironmentDescriptor.Medium.AIR, 0.0f, 1.0f, 1.0f, 1.0f,
                1.0f, 0.8f, 0.8f, 0.8f, 0.0f, 0.0f, 1.0f,
                baseCelestial.withSunPathRotation(0.0f), 64.0f);
        require(baseline.toLightX() == zeroTilt.toLightX()
                        && baseline.toLightY() == zeroTilt.toLightY()
                        && baseline.toLightZ() == zeroTilt.toLightZ()
                        && zeroTilt.toLightZ() == 0.0f,
                "sunPathRotation == 0 must preserve exact celestial vector");

        EnvironmentDescriptor tilted = EnvironmentDescriptor.celestial(
                EnvironmentDescriptor.Medium.AIR, 0.0f, 1.0f, 1.0f, 1.0f,
                1.0f, 0.8f, 0.8f, 0.8f, 0.0f, 0.0f, 1.0f,
                baseCelestial.withSunPathRotation(35.0f), 64.0f);
        float len = (float) Math.sqrt(tilted.toLightX() * tilted.toLightX()
                + tilted.toLightY() * tilted.toLightY()
                + tilted.toLightZ() * tilted.toLightZ());
        require(Math.abs(len - 1.0f) < 1.0e-5f, "Tilted celestial direction must remain unit length");
        double expectedSin = Math.sin(Math.toRadians(35.0));
        require(Math.abs(tilted.toLightZ() - expectedSin) < 1.0e-4f,
                "sunPathRotation=+35 deg at noon should tilt light Z by sin(35 deg)");

        // Up to +/-86 deg (including |toLightZ| > 0.996 where up swaps from Z to Y), cascade matrices stay non-singular;
        // at exact +/-90 deg the ecliptic rests on the horizon so SunShadowFrame.plan degrades safely without error.
        SunShadowLayout.Budget budget = SunShadowLayout.forPreset(LightingPreset.BALANCED);
        FrameState frameState = testFrameState();
        for (float tilt : new float[]{-86.0f, -45.0f, 0.0f, 45.0f, 86.0f}) {
            EnvironmentDescriptor extreme = EnvironmentDescriptor.celestial(
                    EnvironmentDescriptor.Medium.AIR, 0.0f, 1.0f, 1.0f, 1.0f,
                    1.0f, 0.8f, 0.8f, 0.8f, 0.0f, 0.0f, 1.0f,
                    baseCelestial.withSunPathRotation(tilt), 64.0f);
            SunShadowFrame planned = SunShadowFrame.plan(extreme, budget, frameState);
            require(planned.needsShadowPass(), "Shadow pass expected for noon tilt " + tilt);
            for (int c = 0; c < budget.cascadeCount(); c++) {
                float det = planned.shadowFromWorldRelative(c).determinant();
                require(Float.isFinite(det) && Math.abs(det) > 1.0e-12f,
                        "Cascade " + c + " matrix became singular at sunPathRotation=" + tilt);
            }
        }
        for (float horizonTilt : new float[]{-90.0f, 90.0f}) {
            EnvironmentDescriptor horizonEdge = EnvironmentDescriptor.celestial(
                    EnvironmentDescriptor.Medium.AIR, 0.0f, 1.0f, 1.0f, 1.0f,
                    1.0f, 0.8f, 0.8f, 0.8f, 0.0f, 0.0f, 1.0f,
                    baseCelestial.withSunPathRotation(horizonTilt), 64.0f);
            SunShadowFrame planned = SunShadowFrame.plan(horizonEdge, budget, frameState);
            require(!planned.needsShadowPass(),
                    "Exact +/-90 deg noon ecliptic sits on horizon and cleanly disables shadow pass");
        }
    }

    private static void testStage3BGpuUniformAbiAndShaderHooks() {
        require(SunShadowLayout.PARAMS_BYTES == 640, "Uniform ring slot size must stay 640 bytes");
        require(EnvironmentShadowBindingAbi.STYLE_BLOCKLIGHT_AND_GI_OFFSET == 592
                        && EnvironmentShadowBindingAbi.STYLE_SURFACE_AND_WAVE_OFFSET == 608
                        && EnvironmentShadowBindingAbi.STYLE_WATER_TIMING_EXT_OFFSET == 624,
                "Stage 3B style uniform offsets shifted unexpectedly");

        VisualStyleProfile defaults = VisualStyleProfiles.profile(VisualStyle.REALISM);
        LinearColor defaultTint = defaults.normalizedBlocklightTint();
        require(Math.abs(defaultTint.red() - 1.0f) < 1.0e-5f
                        && Math.abs(defaultTint.green() - 1.0f) < 1.0e-5f
                        && Math.abs(defaultTint.blue() - 1.0f) < 1.0e-5f,
                "Default blocklight color must normalize to (1, 1, 1) for 100% baseline parity");

        VisualStyleRuntime.resetForTests();
        VisualStyleProfile customProfile = new VisualStyleProfile(
                defaults.celestialLighting(),
                defaults.atmosphere(),
                WaterStyleProfile.sanitized(
                        true, false, 0.5f, 0.3f, 0.8f, 0.4f, 0.5f, 0.7f,
                        0.06f, 0.8f, 5.0f, new LinearColor(0.2f, 0.6f, 0.8f),
                        1.85f, 1.40f, 0.42f),
                defaults.giDiffuseStrength(),
                defaults.thinSssStrength(),
                new LinearColor(0.5f, 0.72f, 0.84f),
                1.75f,
                1.35f,
                2.2f,
                0.65f
        );
        VisualStyleRuntime.setFullAppearance(
                "custom:stage3b", VisualStyle.REALISM,
                StyleCustomization.defaults(VisualStyle.REALISM),
                customProfile, ColorGradingProfile.DEFAULTS, StyleContextOverrides.EMPTY);

        ByteBuffer packet = ByteBuffer.allocate(SunShadowLayout.PARAMS_BYTES).order(ByteOrder.nativeOrder());
        SunShadowGpuResources.writeStyleUniformsForTest(packet);
        LinearColor expectedTint = customProfile.normalizedBlocklightTint();
        require(close(packet.getFloat(592), expectedTint.red())
                        && close(packet.getFloat(596), expectedTint.green())
                        && close(packet.getFloat(600), expectedTint.blue())
                        && close(packet.getFloat(604), 1.75f),
                "Offset 592 must pack normalized blocklightTint + blocklightIntensity");
        require(close(packet.getFloat(608), 1.35f)
                        && close(packet.getFloat(612), 2.2f)
                        && close(packet.getFloat(616), 0.65f)
                        && close(packet.getFloat(620), 1.85f),
                "Offset 608 must pack giBounceSaturation, emissiveStrength, rainWetnessStrength, waterWaveScale");
        require(close(packet.getFloat(624), 1.40f) && close(packet.getFloat(636), 0.42f),
                "Offsets 624 and 636 must pack wave speed and water sky reflection strength");
        VisualStyleRuntime.resetForTests();
    }

    private static void testStyleContextBlenderSmoothingAndLerping() {
        StyleContextOverrides overrides = StyleContextOverrides.of(Map.of(
                StyleContext.CAVE, new ContextOverrideProfile(
                        new LinearColor(0.02f, 0.03f, 0.06f),
                        0.40f,
                        1.50f,
                        new LinearColor(0.25f, 0.30f, 0.45f),
                        0.80f,
                        new LinearColor(1.0f, 0.60f, 0.30f),
                        1.80f,
                        1.45f,
                        0.75f,
                        "metallum:warm_film",
                        0.80f,
                        null, null, null
                ),
                StyleContext.UNDERWATER, new ContextOverrideProfile(
                        null, null, 2.0f,
                        null, null, null, null, null,
                        -0.50f, null, null,
                        new LinearColor(0.05f, 0.35f, 0.65f),
                        new LinearColor(0.15f, 0.55f, 0.85f),
                        0.95f
                )
        ));

        VisualStyleProfile baseProfile = VisualStyleProfiles.profile(VisualStyle.REALISM);
        ColorGradingProfile baseGrading = ColorGradingProfile.DEFAULTS.withExposureEv(0.25f);
        StyleContextBlender blender = new StyleContextBlender();

        // Spawn in sunlit Overworld -> weight starts cleanly at 0
        blender.step(StyleContextBlender.DimensionKind.OVERWORLD, 15, false, 0.016);
        require(blender.resolve(baseProfile, baseGrading, overrides).caveWeight() == 0.0f,
                "Sunlit Overworld spawn should have caveWeight == 0");

        // Enter deep cave (skyLight=0): smoothly ramps over ~1.25s without snapping on frame 1
        blender.step(StyleContextBlender.DimensionKind.OVERWORLD, 0, false, 0.05);
        ResolvedStyleFrame frameEarly = blender.resolve(baseProfile, baseGrading, overrides);
        require(frameEarly.caveWeight() > 0.01f && frameEarly.caveWeight() < 0.25f,
                "Cave weight should ramp gradually over first 50ms, was " + frameEarly.caveWeight());
        require(Float.isFinite(frameEarly.fogDensityScale()), "Fog density scale must remain finite");

        for (int i = 0; i < 40; i++) {
            blender.step(StyleContextBlender.DimensionKind.OVERWORLD, 0, false, 0.05);
        }
        ResolvedStyleFrame frameCaveSettled = blender.resolve(baseProfile, baseGrading, overrides);
        require(close(frameCaveSettled.profile().water().skyReflectionStrength(),
                        baseProfile.water().skyReflectionStrength()),
                "Contextual water resolution must preserve authored sky reflection strength");
        require(frameCaveSettled.profile().clouds().equals(baseProfile.clouds()),
                "Contextual resolution must preserve authored cloud styling");
        require(frameCaveSettled.caveWeight() > 0.96f,
                "Cave weight should settle near 1.0 after 2 seconds, was " + frameCaveSettled.caveWeight());
        require(frameCaveSettled.colorGrading().exposureEv() > 0.95f,
                "Settled cave should blend exposureEv toward 0.25 + 0.75 = 1.0");
        require("metallum:warm_film".equals(frameCaveSettled.colorGrading().lutId())
                        && frameCaveSettled.colorGrading().lutStrength() > 0.75f,
                "Settled cave must activate context LUT and LUT strength");

        // Submerge underwater: fast response (~0.25s)
        blender.step(StyleContextBlender.DimensionKind.OVERWORLD, 15, true, 0.25);
        ResolvedStyleFrame underwaterQuick = blender.resolve(baseProfile, baseGrading, overrides);
        require(underwaterQuick.underwaterWeight() > 0.85f,
                "Underwater factor must respond quickly (~0.25s), was " + underwaterQuick.underwaterWeight());
        require(underwaterQuick.underwaterTintWeight() > 0.85f
                        && underwaterQuick.profile().water().causticStrength() > baseProfile.water().causticStrength(),
                "Underwater override must blend tint and causticStrength");

        // Reset restores exact identity baseline
        blender.reset();
        ResolvedStyleFrame resetFrame = blender.resolve(baseProfile, baseGrading, overrides);
        require(resetFrame.caveWeight() == 0.0f && resetFrame.underwaterWeight() == 0.0f
                        && !resetFrame.hasAnyContextFogOverride(),
                "Blender reset() must immediately zero all contextual weights");
    }

    private static void testOverridesJsonSerializationAndInheritance() throws IOException {
        Path tempDir = Files.createTempDirectory("metallum-stage3b-json-");
        try {
            Files.writeString(tempDir.resolve("base_dim.json"), """
                    {
                      "schemaVersion": 1,
                      "id": "custom:base_dim",
                      "name": "Base Dimension Pack",
                      "extends": "metallum:realism",
                      "celestial": {
                        "sunPathRotation": 22.5
                      },
                      "water": {
                        "waveScale": 1.65,
                        "waveSpeed": 1.25
                      },
                      "lighting": {
                        "blocklightColor": "#ffaa55",
                        "blocklightIntensity": 1.45,
                        "giBounceSaturation": 1.25,
                        "emissiveStrength": 1.80,
                        "rainWetnessStrength": 0.90
                      },
                      "overrides": {
                        "nether": {
                          "fogDensityScale": 1.35,
                          "exposureOffsetEv": -0.40
                        },
                        "cave": {
                          "blocklightIntensity": 2.10,
                          "lutId": "metallum:warm_film",
                          "lutStrength": 0.70
                        }
                      }
                    }
                    """);

            Files.writeString(tempDir.resolve("child_dim.json"), """
                    {
                      "schemaVersion": 1,
                      "id": "custom:child_dim",
                      "name": "Child Dimension Pack",
                      "extends": "custom:base_dim",
                      "clouds": { "softness": 0.29 },
                      "water": {
                        "skyReflectionStrength": 0.36
                      },
                      "overrides": {
                        "nether": {
                          "fogDensityScale": 1.80
                        },
                        "cave": {
                          "enabled": false
                        }
                      }
                    }
                    """);

            VisualStyleRegistry reg = new VisualStyleRegistry(Stage3BContextualAndLightingTests.class.getClassLoader(), tempDir);
            VisualStyleDefinition base = reg.find("custom:base_dim").orElseThrow();
            VisualStyleDefinition child = reg.find("custom:child_dim").orElseThrow();

            require(Math.abs(base.profile().celestialLighting().sunPathRotation() - 22.5f) < 1.0e-4f,
                    "sunPathRotation failed JSON load");
            require(Math.abs(base.profile().water().waveScale() - 1.65f) < 1.0e-4f
                            && Math.abs(base.profile().water().waveSpeed() - 1.25f) < 1.0e-4f,
                    "water waveScale/waveSpeed failed JSON load");
            require(close(base.profile().water().skyReflectionStrength(),
                            reg.find("metallum:realism").orElseThrow().profile().water().skyReflectionStrength())
                            && close(child.profile().water().skyReflectionStrength(), 0.36f),
                    "Older style JSON must inherit sky reflection; an explicit child value must override it");
            CloudStyleProfile realismClouds = reg.find("metallum:realism").orElseThrow().profile().clouds();
            require(base.profile().clouds().equals(realismClouds)
                            && child.profile().clouds().equals(new CloudStyleProfile(
                                    realismClouds.thickness(), 0.29f, realismClouds.rim())),
                    "Older style JSON must inherit the cloud profile and sparse overrides must preserve siblings");
            require(Math.abs(base.profile().blocklightIntensity() - 1.45f) < 1.0e-4f
                            && Math.abs(base.profile().giBounceSaturation() - 1.25f) < 1.0e-4f
                            && Math.abs(base.profile().emissiveStrength() - 1.80f) < 1.0e-4f
                            && Math.abs(base.profile().rainWetnessStrength() - 0.90f) < 1.0e-4f,
                    "Extended lighting fields failed JSON load");

            ContextOverrideProfile childNether = child.overrides().get(StyleContext.NETHER);
            require(Math.abs(childNether.fogDensityScale() - 1.80f) < 1.0e-4f
                            && childNether.exposureOffsetEv() != null
                            && Math.abs(childNether.exposureOffsetEv() - (-0.40f)) < 1.0e-4f,
                    "Sparse extends override must keep parent exposureOffsetEv while overriding fogDensityScale");
            require(child.overrides().get(StyleContext.CAVE).isEmpty(),
                    "Child overrides.cave.enabled=false must clear inherited parent cave override");

            // Write sparse child to disk and re-read
            Path roundTripFile = tempDir.resolve("child_dim.json");
            String written = VisualStyleJsonCodec.toJson(child, base);
            Files.writeString(roundTripFile, written);
            require(written.contains("\"cave\"") && written.contains("\"enabled\": false"),
                    "Disabling an inherited context override must emit enabled=false in sparse JSON delta");

            VisualStyleRegistry reloadedReg = new VisualStyleRegistry(
                    Stage3BContextualAndLightingTests.class.getClassLoader(), tempDir);
            VisualStyleDefinition reloaded = reloadedReg.find("custom:child_dim").orElseThrow();
            require(reloaded.overrides().equals(child.overrides()),
                    "Sparse JSON write -> reload must preserve context overrides identically");
            require(close(reloaded.profile().water().skyReflectionStrength(), 0.36f),
                    "Sparse JSON write -> reload must preserve water sky reflection strength");
            require(reloaded.profile().clouds().equals(child.profile().clouds()),
                    "Sparse JSON write -> reload must preserve the edited cloud profile");
        } finally {
            deleteRecursively(tempDir);
        }
    }

    private static void testDimensionsUiContextSwitchingAndRollback() throws Exception {
        VisualStyleRuntime.resetForTests();
        StyleParameterRegistry registry = StyleParameterRegistry.createWithFeatureGates(
                new StyleParameterRegistry.FeatureGateProvider() {
                    @Override public boolean isHdrEnabled() { return true; }
                    @Override public boolean isGodRaysEnabled() { return true; }
                    @Override public boolean isGiEnabled() { return true; }
                    @Override public boolean isThinSssEnabled() { return true; }
                }
        );

        StyleDraft netherDraft = StyleDraft.defaultsFor(VisualStyle.REALISM, "Test")
                .withActiveContext(StyleContext.NETHER);
        StyleDraft underwaterDraft = netherDraft.withActiveContext(StyleContext.UNDERWATER);

        List<StyleParameterSpec<?>> netherVisible = registry.filter(StyleCategory.DIMENSIONS, "", false, netherDraft);
        List<StyleParameterSpec<?>> underwaterVisible = registry.filter(StyleCategory.DIMENSIONS, "", false, underwaterDraft);
        require(netherVisible.size() == 12,
                "Nether/End/Cave should show 12 context parameters, got " + netherVisible.size());
        require(underwaterVisible.size() == 15,
                "Underwater context must reveal the 3 underwater-specific fields (15 total), got "
                        + underwaterVisible.size());

        // Toggle override on & off preserves drafted values while emitting empty runtime override when off
        @SuppressWarnings("unchecked")
        StyleParameterSpec<Boolean> ctxEnabledSpec =
                (StyleParameterSpec<Boolean>) registry.byCategory(StyleCategory.DIMENSIONS).stream()
                        .filter(s -> s.id().equals("ctx_override_enabled"))
                        .findFirst().orElseThrow();
        @SuppressWarnings("unchecked")
        StyleParameterSpec<Float> ctxExposureSpec =
                (StyleParameterSpec<Float>) registry.byCategory(StyleCategory.DIMENSIONS).stream()
                        .filter(s -> s.id().equals("ctx_exposure_offset_ev"))
                        .findFirst().orElseThrow();

        StyleDraft d1 = ctxEnabledSpec.set(netherDraft, true);
        d1 = ctxExposureSpec.set(d1, -1.25f);
        require(d1.overrides().get(StyleContext.NETHER).exposureOffsetEv() != null
                        && Math.abs(d1.overrides().get(StyleContext.NETHER).exposureOffsetEv() - (-1.25f)) < 1.0e-5f,
                "Enabling and adjusting ctx_exposure_offset_ev must update overrides");
        StyleDraft dOff = ctxEnabledSpec.set(d1, false);
        require(dOff.overrides().get(StyleContext.NETHER).isEmpty()
                        && dOff.activeContextDraft().values().exposureOffsetEv() != null,
                "Disabling ctx_override_enabled must retain slider values in ContextDraft while emitting EMPTY override");

        // StyleEditSession context switch does not mark session dirty; rollback clears forced context & overrides
        Path tempDir = Files.createTempDirectory("metallum-stage3b-session-");
        try {
            Path stylesDir = tempDir.resolve("styles");
            VisualStyleRegistry styleReg = new VisualStyleRegistry(
                    Stage3BContextualAndLightingTests.class.getClassLoader(), stylesDir);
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
                            Optional.empty(),
                            VisualStyleRuntime.activeOverrides()
                    );
                }

                @Override
                public void preview(final StyleDraft draft, final StyleEditSession.Snapshot baseline) {
                    VisualStyleRuntime.setFullAppearance(
                            draft.styleId(),
                            draft.baseStyle(),
                            draft.customization(),
                            draft.effectiveProfile(),
                            draft.colorGrading(),
                            draft.overrides()
                    );
                }

                @Override
                public void rollback(final StyleEditSession.Snapshot baseline) {
                    VisualStyleRuntime.setPreviewForcedContext(null);
                    VisualStyleRuntime.resetContextBlender();
                    VisualStyleRuntime.setFullAppearance(
                            baseline.styleId(),
                            baseline.style(),
                            baseline.customization(),
                            baseline.profile(),
                            baseline.colorGrading(),
                            baseline.overrides()
                    );
                }

                @Override
                public void commit(
                        final StyleDraft draft,
                        final PresetEntry selectedPreset,
                        final boolean clearActiveOverride,
                        final StyleEditSession.Snapshot baseline
                ) {
                    VisualStyleRuntime.setPreviewForcedContext(null);
                }
            };
            StyleEditSession session = new StyleEditSession(repo, runtimeBridge);

            session.setActiveContext(StyleContext.UNDERWATER);
            require(!session.hasSessionChanges() && !session.isDirty(),
                    "Switching Dimensions context tab must not mark preset as modified/dirty");

            VisualStyleRuntime.setPreviewForcedContext(StyleContext.UNDERWATER);
            session.updateDraft(ctxEnabledSpec.set(session.draft(), true));
            session.updateDraft(ctxExposureSpec.set(session.draft(), 0.85f));
            require(!VisualStyleRuntime.activeOverrides().isEmpty(),
                    "Preview must push contextual overrides into VisualStyleRuntime");

            session.rollback();
            require(VisualStyleRuntime.activeResolvedFrame().underwaterWeight() == 0.0f
                            && VisualStyleRuntime.activeResolvedFrame().caveWeight() == 0.0f
                            && VisualStyleRuntime.activeOverrides().isEmpty(),
                    "Session rollback must clear forced preview context and restore empty baseline overrides");
        } finally {
            VisualStyleRuntime.resetForTests();
            deleteRecursively(tempDir);
        }
    }

    private static FrameState testFrameState() {
        Matrix4f identity = new Matrix4f();
        Matrix4 camera = Matrix4.ofJoml(identity);
        Matrix4 view = Matrix4.ofJoml(new Matrix4f(identity).invert());
        Matrix4 proj = Matrix4.ofJoml(new Matrix4f().setPerspective(
                (float) Math.toRadians(70.0), 16.0f / 9.0f, 0.05f, 1024.0f, true));
        FrameState.Transforms transforms = new FrameState.Transforms(camera, view, proj, camera, view, proj);
        return new FrameState(
                FrameContract.temporalPreparationV1(),
                1L, 4L, 0L, 1L, 9L, 1L,
                RenderContractMode.METALLUM, LightingModel.ADVANCED, DisplayOutputMode.SDR,
                LightingPreset.BALANCED, RendererFeatureMask.NONE, MetalExecutorKind.METAL3,
                RendererGenerationConfig.CURRENT_FRAME_RESOURCE_CONTRACT_VERSION,
                FrameState.ResourceBytes.NONE, FrameState.AdvancedLightingWork.NONE,
                transforms, transforms,
                new FrameState.Extent(1920, 1080), new FrameState.Extent(1920, 1080),
                1.0, 1.0, FrameState.JitterOffset.ZERO, Set.of(),
                1L, 1, 1.0 / 60.0, 0.05, 1024.0,
                new FrameState.CameraPosition(0.0, 80.0, 0.0),
                new FrameState.CameraPosition(0.0, 80.0, 0.0),
                2L, 3L, 1.0, 1.0
        );
    }

    private static boolean close(final float a, final float b) {
        return Math.abs(a - b) <= 1.0e-5f;
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void deleteRecursively(final Path root) throws IOException {
        try (var stream = Files.walk(root)) {
            for (Path p : stream.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }
}
