package com.metallum.client.renderer;

import com.metallum.client.lighting.reflection.ReflectionDistance;
import com.metallum.client.lighting.reflection.ReflectionSetting;
import com.metallum.client.lighting.reflection.SsrQuality;
import com.metallum.client.lighting.reflection.WaterReflectionConfig;
import com.metallum.client.lighting.reflection.WaterReflectionMode;
import com.metallum.client.material.labpbr.ThinSssConfig;
import com.metallum.client.material.labpbr.ThinSssMode;
import com.metallum.client.metalfx.MetalFxUpscaling;
import com.metallum.client.metalfx.MetalFxUpscalingMode;
import com.metallum.client.metalfx.MetallumDrsController;
import com.metallum.client.renderer.style.VisualStyle;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/** CPU sentinel and roundtrip tests for quality and adaptive scaling. No native feedback. */
public final class GraphicsPresetPolicyTests {
    public static void main(final String[] args) throws IOException {
        Path directory = Files.createTempDirectory("metallum-quality-policy-roundtrip-");
        Path rendererFile = directory.resolve("renderer.properties");
        // setMode drives these real fallback files even in this CPU-only JVM.
        // Restore them before another JavaExec starts with its own startup shader layout.
        Map<Path, byte[]> reflectionConfigBefore = new LinkedHashMap<>();
        for (String name : new String[] {"metallum-reflections.properties", "metallum-frame-rate.properties",
                "metallum-metalfx.properties", "metallum-metalfx-temporal.properties", "metallum-metalfx-render.properties",
                "metallum-vertex-reflection.properties", "metallum-water-planar-reflections.properties",
                "metallum-graphics-quality.properties", "metallum-local-god-rays.properties", ThinSssConfig.FILE_NAME}) {
            Path path = Path.of("config", name);
            reflectionConfigBefore.put(path, Files.isRegularFile(path) ? Files.readAllBytes(path) : null);
        }
        GraphicsPresetSelectionStore.resetForTesting();
        int cases = 0;
        try {
            RendererConfig legacyBalanced = new RendererConfig(true, LightingPreset.BALANCED,
                    false, true, com.metallum.client.renderer.style.VisualStyle.REALISM,
                    GlobalIlluminationMode.OFF, true);
            require(GraphicsPreset.detect(legacyBalanced, ReflectionSetting.WATER_ONLY, false)
                            == GraphicsPreset.CUSTOM,
                    "Legacy mixed settings must display Custom");
            RendererConfig lowTierConfig = legacyBalanced.withLightingPreset(LightingPreset.PERFORMANCE)
                    .withCelestialGodRays(true).withDynamicShadows(false).withHeatHaze(false);
            require(GraphicsPreset.detect(lowTierConfig, ReflectionSetting.OFF, false) == GraphicsPreset.LOW
                            && GraphicsPreset.detect(lowTierConfig, ReflectionSetting.WATER_SSR, false) == GraphicsPreset.CUSTOM
                            && GraphicsPreset.detect(lowTierConfig.withDynamicShadows(true),
                                    ReflectionSetting.OFF, false) == GraphicsPreset.CUSTOM
                            && GraphicsPreset.detect(lowTierConfig, ReflectionSetting.WATER_ONLY, false)
                                    == GraphicsPreset.CUSTOM,
                    "Low requires celestial rays and reflections off without dynamic shadows");
            var oldLow = new java.util.Properties();
            oldLow.setProperty("schemaVersion", "6");
            oldLow.setProperty("lightingPreset", "performance");
            require(!RendererConfig.from(oldLow).dynamicShadows(),
                    "Existing Low profiles without an explicit preference must default to dynamic shadows off");
            require(!RendererConfig.from(oldLow).heatHaze(),
                    "Old Low profiles must start with heat haze off");
            oldLow.setProperty("heatHaze", "true");
            require(RendererConfig.from(oldLow).heatHaze()
                            && GraphicsPreset.detect(lowTierConfig.withHeatHaze(true), ReflectionSetting.OFF, false)
                                    == GraphicsPreset.CUSTOM,
                    "An explicit Low heat haze opt-in must be honored as Custom");
            oldLow.setProperty("dynamicShadows", "true");
            require(RendererConfig.from(oldLow).dynamicShadows(),
                    "An explicit dynamic shadow preference must remain available on Low");
            RendererConfig medium = legacyBalanced;
            RendererConfig withoutHaze = medium.withHeatHaze(false);
            require(medium.heatHaze()
                            && GraphicsPreset.detect(withoutHaze, ReflectionSetting.ALL, false)
                                    == GraphicsPreset.CUSTOM
                            && withoutHaze.withLightingPreset(LightingPreset.HIGH)
                                    .withVisualStyle(VisualStyle.NATURAL).withDynamicShadows(false)
                                    .withCelestialGodRays(false).save(rendererFile)
                            && !RendererConfig.load(rendererFile).heatHaze(),
                    "Lighting and style edits must preserve a manual heat haze setting on disk");
            RendererConfig withoutDynamicShadows = medium.withDynamicShadows(false);
            require(medium.dynamicShadows()
                            && GraphicsPreset.detect(withoutDynamicShadows, ReflectionSetting.ALL, false)
                                    == GraphicsPreset.CUSTOM
                            && withoutDynamicShadows.withVisualStyle(VisualStyle.NATURAL).save(rendererFile)
                            && !RendererConfig.load(rendererFile).dynamicShadows(),
                    "Disabling dynamic shadows must persist and change the preset label to Custom");
            require(GraphicsPreset.detect(medium, ReflectionSetting.ALL, false) == GraphicsPreset.MEDIUM
                            && GraphicsPreset.detect(medium, ReflectionSetting.WATER_SSR, false) == GraphicsPreset.CUSTOM
                            && GraphicsPreset.detect(medium.withCelestialGodRays(false),
                                    ReflectionSetting.ALL, false) == GraphicsPreset.CUSTOM
                            && GraphicsPreset.detect(medium, ReflectionSetting.ALL, true)
                                    == GraphicsPreset.CUSTOM
                            && GraphicsPreset.detect(medium, ReflectionSetting.WATER_ONLY, false)
                                    == GraphicsPreset.CUSTOM,
                    "Medium requires full hybrid reflections and only celestial rays");
            RendererConfig high = medium.withLightingPreset(LightingPreset.HIGH)
                    .withGlobalIllumination(GlobalIlluminationMode.DYNAMIC);
            require(GraphicsPreset.detect(high, ReflectionSetting.ALL, false) == GraphicsPreset.HIGH
                            && GraphicsPreset.detect(high, ReflectionSetting.WATER_ONLY, false) == GraphicsPreset.CUSTOM
                            && GraphicsPreset.detect(high, ReflectionSetting.ALL, true) == GraphicsPreset.CUSTOM
                            && GraphicsPreset.detect(high.withCelestialGodRays(false), ReflectionSetting.ALL, false)
                                    == GraphicsPreset.CUSTOM,
                    "High requires all surfaces and celestial rays");
            RendererConfig ultra = high.withLightingPreset(LightingPreset.ULTRA);
            require(GraphicsPreset.detect(ultra, ReflectionSetting.ALL, true) == GraphicsPreset.ULTRA
                            && GraphicsPreset.detect(ultra, ReflectionSetting.ALL, false) == GraphicsPreset.CUSTOM,
                    "Ultra requires local rays as well as the Ultra budgets");
            SunShadowLayout.Budget mediumSun = SunShadowLayout.forPreset(LightingPreset.BALANCED);
            SunShadowLayout.Budget highSun = SunShadowLayout.forPreset(LightingPreset.HIGH);
            LocalVoxelShadowLayout.Budget mediumLocal = LocalVoxelShadowLayout.forPreset(LightingPreset.BALANCED);
            LocalVoxelShadowLayout.Budget highLocal = LocalVoxelShadowLayout.forPreset(LightingPreset.HIGH);
            require(mediumSun.resolution() == 1024 && highSun.resolution() == 1280
                            && mediumSun.cascadeCount() == highSun.cascadeCount()
                            && mediumSun.maximumDistance() == 160.0f
                            && highSun.maximumDistance() == 192.0f
                            && highSun.totalBytes() > mediumSun.totalBytes()
                            && highSun.totalBytes() < SunShadowLayout.forPreset(LightingPreset.ULTRA).totalBytes()
                            && AdvancedLightingLayout.forGeneration(LightingPreset.HIGH, 1920, 1080)
                                    .equals(AdvancedLightingLayout.forGeneration(LightingPreset.BALANCED, 1920, 1080))
                            && LocalVoxelShadowAtlasLayout.forPreset(LightingPreset.HIGH)
                                    .equals(LocalVoxelShadowAtlasLayout.forPreset(LightingPreset.BALANCED))
                            && highLocal.shadowedLocalLights() == mediumLocal.shadowedLocalLights()
                            && highLocal.maxSteps() == mediumLocal.maxSteps()
                            && highLocal.maxEntityProxies() == mediumLocal.maxEntityProxies()
                            && highLocal.totalDedicatedBytes() == mediumLocal.totalDedicatedBytes()
                            && highLocal.dynamicShadows().heroSlots() == mediumLocal.dynamicShadows().heroSlots()
                            && highLocal.dynamicShadows().pageEdge() == mediumLocal.dynamicShadows().pageEdge()
                            && highLocal.dynamicShadows().atlasBytes() == mediumLocal.dynamicShadows().atlasBytes(),
                    "High must raise only sun-shadow resolution while retaining Medium GI/local-work budgets");
            require(SunShadowLayout.forPreset(LightingPreset.BALANCED).resolution() == 1024
                            && SunShadowLayout.forPreset(LightingPreset.ULTRA).resolution() == 1536
                            && LocalVoxelShadowAtlasLayout.forPreset(LightingPreset.BALANCED).atlasBytes()
                                    < LocalVoxelShadowAtlasLayout.forPreset(LightingPreset.ULTRA).atlasBytes(),
                    "Ultra must be distinguished from High by the existing confirmed shadow budgets");
            var offered = java.util.EnumSet.copyOf(GraphicsPreset.selectableValues());
            offered.remove(GraphicsPreset.CUSTOM);
            require(offered.equals(java.util.EnumSet.of(GraphicsPreset.LOW, GraphicsPreset.MEDIUM,
                            GraphicsPreset.HIGH, GraphicsPreset.ULTRA)), "Offer exactly four selectable tiers");
            for (GraphicsPreset preset : GraphicsPreset.selectableValues()) {
                if (preset == GraphicsPreset.CUSTOM) {
                    continue;
                }
                for (int featureCase = 0; featureCase < 3; featureCase++) {
                    boolean advanced = featureCase != 0;
                    GlobalIlluminationMode gi = featureCase == 2
                            ? GlobalIlluminationMode.DYNAMIC : GlobalIlluminationMode.OFF;
                    for (WaterReflectionMode reflections : WaterReflectionMode.values()) {
                        for (MetalFxUpscalingMode reconstruction : MetalFxUpscalingMode.values()) {
                            MetalFxUpscaling.setRequestedMode(reconstruction);
                            WaterReflectionConfig.setMode(reflections);
                            RendererConfig.load().withImprovedLighting(advanced).withGlobalIllumination(gi)
                                    .withVisualStyle(VisualStyle.REALISM).withVoxelDebugChecksum(true).save();
                            RendererConfig before = RendererConfig.load();
                            var display = com.metallum.client.metalfx.MetalFxRenderSettings.load();
                            MetallumDrsController.setScaleBounds(0.85f, 0.95f);
                            MetallumDrsController.setScaleDirectForTest(0.90f);
                            GraphicsPreset.apply(preset);
                            RendererConfig selected = RendererConfig.load();
                            LightingPreset expectedQuality = switch (preset) {
                                case LOW, PERFORMANCE -> LightingPreset.PERFORMANCE;
                                case MEDIUM, BALANCED -> LightingPreset.BALANCED;
                                case HIGH -> LightingPreset.HIGH;
                                case ULTRA -> LightingPreset.ULTRA;
                                case CUSTOM -> throw new AssertionError("Custom is display-only");
                            };
                            GlobalIlluminationMode expectedGi = preset == GraphicsPreset.LOW || preset == GraphicsPreset.MEDIUM
                                    ? GlobalIlluminationMode.OFF : GlobalIlluminationMode.DYNAMIC;
                            require(selected.equals(before.withImprovedLighting(true)
                                            .withLightingPreset(expectedQuality).withGlobalIllumination(expectedGi)
                                            .withCelestialGodRays(true)
                                            .withDynamicShadows(preset != GraphicsPreset.LOW)
                                            .withHeatHaze(preset != GraphicsPreset.LOW)),
                                    "Quality click missed settings or changed unrelated preferences");
                            GodRaysMode expectedRays = switch (preset) {
                                case LOW, MEDIUM, HIGH -> GodRaysMode.SUN;
                                case ULTRA -> GodRaysMode.ALL;
                                default -> throw new AssertionError(preset);
                            };
                            require(GodRaysMode.detect() == expectedRays,
                                    "Quality click did not apply the intended full ray mode");
                            ThinSssMode expectedSss = switch (preset) {
                                case LOW -> ThinSssMode.OFF;
                                case MEDIUM -> ThinSssMode.SUN;
                                case HIGH, ULTRA -> ThinSssMode.ALL;
                                default -> throw new AssertionError(preset);
                            };
                            require(ThinSssConfig.requestedMode() == expectedSss,
                                    "Unexpected foliage transmission mode for " + preset);
                            WaterReflectionMode expectedReflections = switch (preset) {
                                case LOW, PERFORMANCE -> WaterReflectionMode.OFF;
                                case MEDIUM, BALANCED, HIGH, ULTRA -> WaterReflectionMode.HYBRID;
                                case CUSTOM -> throw new AssertionError("Custom is display-only");
                            };
                            ReflectionSetting expectedScope = switch (preset) {
                                case LOW, PERFORMANCE -> ReflectionSetting.OFF;
                                case MEDIUM, BALANCED, HIGH, ULTRA -> ReflectionSetting.ALL;
                                case CUSTOM -> throw new AssertionError("Custom is display-only");
                            };
                            require(WaterReflectionConfig.getPersistedMode() == expectedReflections
                                            && WaterReflectionConfig.getReflectionSetting() == expectedScope
                                            && WaterReflectionConfig.getSsrQuality() == SsrQuality.forPreset(selected.lightingPreset())
                                            && WaterReflectionConfig.getDistance() == ReflectionDistance.FULL,
                                    "Quality click did not apply the deterministic reflection tier");
                            require(GraphicsPresetSelectionStore.load() == preset,
                                    "Explicit tier identity was not persisted for the shared Medium/High quality knobs");
                            var after = com.metallum.client.metalfx.MetalFxRenderSettings.load();
                            require(after.outputResolution() == display.outputResolution()
                                            && after.targetFps() == display.targetFps()
                                            && after.fpsLimitEnabled() == display.fpsLimitEnabled(),
                                    "Quality must preserve display and pacing preferences");
                            require(MetalFxUpscaling.requestedMode().upscalerOnly() == (preset == GraphicsPreset.LOW
                                            ? MetalFxUpscalingMode.SPATIAL : MetalFxUpscalingMode.TEMPORAL)
                                            && MetallumDrsController.isEnabled()
                                            && close(MetallumDrsController.currentScale(), 0.50f),
                                    "Tier must start its adaptive scaler at 50%");
                            GraphicsPreset expectedDetected = preset;
                            require(GraphicsPreset.detect() == expectedDetected,
                                    "Detection depends on orthogonal feature or reconstruction choices");
                            require(selected.save(rendererFile), "Renderer config failed to save");
                            RendererConfig reopened = RendererConfig.load(rendererFile);
                            WaterReflectionConfig.resetForTesting();
                            require(reopened.equals(selected)
                                            && GraphicsPreset.detect(reopened) == expectedDetected,
                                    "Quality request or sentinel flags failed persistent roundtrip");
                            cases++;
                        }
                    }
                }
            }
            GraphicsPreset.apply(GraphicsPreset.LOW);
            WaterReflectionConfig.setDistance(ReflectionDistance.SHORT);
            require(GraphicsPreset.detect() == GraphicsPreset.LOW,
                    "A disabled distance setting must not change the Low preset label");
            GraphicsPreset.apply(GraphicsPreset.MEDIUM);
            WaterReflectionConfig.setSsrQuality(SsrQuality.LOW);
            require(GraphicsPreset.detect() == GraphicsPreset.CUSTOM,
                    "Custom SSR resolution must change the detected preset");
            WaterReflectionConfig.setSsrQuality(SsrQuality.MEDIUM);
            require(GraphicsPreset.detect() == GraphicsPreset.MEDIUM,
                    "Reverting the SSR change must recover Medium");
            WaterReflectionConfig.setDistance(ReflectionDistance.SHORT);
            require(GraphicsPreset.detect() == GraphicsPreset.CUSTOM,
                    "Custom world-ray distance must change the detected preset");
            RendererConfig sentinel = RendererConfig.load();
            GraphicsPreset.apply(GraphicsPreset.CUSTOM);
            require(RendererConfig.load().equals(sentinel), "Custom must remain a no-op");
            System.out.println("Quick quality policy: " + cases + " CPU sentinel/roundtrip cases passed;"
                    + " Style, target FPS and diagnostics retained; each tier applies its lighting/GI/reflection/rays policy;"
                    + " adaptive scaler verified.");
        } finally {
            for (var entry : reflectionConfigBefore.entrySet()) {
                if (entry.getValue() == null) {
                    Files.deleteIfExists(entry.getKey());
                } else {
                    Files.write(entry.getKey(), entry.getValue());
                }
            }
            GraphicsPresetSelectionStore.resetForTesting();
            Files.deleteIfExists(rendererFile);
            Files.deleteIfExists(directory);
        }
    }

    private static boolean close(final float value, final float expected) {
        return Math.abs(value - expected) < 1.0e-5f;
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
