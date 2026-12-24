package com.metallum.client.metalfx;

import java.util.Properties;

/** Pure checks for the persistent native Apple MetalFX Temporal preset surface. */
public final class TemporalScalingTests {
    private TemporalScalingTests() {
    }

    public static void main(final String[] args) {
        testModeParsing();
        testPresetDimensions();
        testOddAndTinyDimensions();
        testBenchmarkOverrides();
        testFrameInterpolationSessionOverridePrecedence();
        testEffectiveSelection();
        testDynamicNativeTemporalTransitionContract();
        testResolutionPreferences();
        System.out.println("Native Apple MetalFX Temporal preset validation passed");
    }

    private static void testModeParsing() {
        Properties properties = new Properties();
        require(MetalFxTemporalScaling.from(properties) == TemporalScalingMode.OFF, "default mode");
        properties.setProperty("mode", "quality");
        require(MetalFxTemporalScaling.from(properties) == TemporalScalingMode.QUALITY, "quality parsing");
        properties.setProperty("mode", "PERFORMANCE");
        require(MetalFxTemporalScaling.from(properties) == TemporalScalingMode.PERFORMANCE, "performance parsing");
        properties.setProperty("mode", "ultra_performance");
        require(MetalFxTemporalScaling.from(properties) == TemporalScalingMode.ULTRA_PERFORMANCE,
                "ultra-performance parsing");
        properties.setProperty("mode", "corrupt");
        require(MetalFxTemporalScaling.from(properties) == TemporalScalingMode.OFF, "corrupt fallback");
    }

    private static void testPresetDimensions() {
        require(Math.abs(TemporalScalingMode.QUALITY.linearScale() - 0.75f) <= 1.0e-6f,
                "quality linear scale");
        MetalFxTemporalScaling.Dimensions off = MetalFxTemporalScaling.dimensions(
                TemporalScalingMode.OFF, 3024, 1964
        );
        require(off.renderWidth() == 3024 && off.renderHeight() == 1964, "off dimensions");

        MetalFxTemporalScaling.Dimensions quality = MetalFxTemporalScaling.dimensions(
                TemporalScalingMode.QUALITY, 3024, 1964
        );
        require(quality.renderWidth() == 2268 && quality.renderHeight() == 1473, "quality dimensions");
        require(Math.abs(quality.actualPixelScale() - 0.5625f) < 0.0001f, "quality pixel workload");

        MetalFxTemporalScaling.Dimensions performance = MetalFxTemporalScaling.dimensions(
                TemporalScalingMode.PERFORMANCE, 3024, 1964
        );
        require(performance.renderWidth() == 1512 && performance.renderHeight() == 982,
                "performance dimensions");
        require(Math.abs(performance.actualPixelScale() - 0.25f) < 0.0001f, "performance pixel workload");

        MetalFxTemporalScaling.Dimensions ultra = MetalFxTemporalScaling.dimensions(
                TemporalScalingMode.ULTRA_PERFORMANCE, 3024, 1964
        );
        require(ultra.renderWidth() == 1210 && ultra.renderHeight() == 786, "ultra dimensions");
        require(Math.abs(ultra.actualPixelScale() - 0.16f) < 0.0005f,
                "ultra pixel workload");
    }

    private static void testOddAndTinyDimensions() {
        for (int[] display : new int[][] {{1, 1}, {1279, 719}, {1513, 983}, {2560, 1440}, {5120, 2880}}) {
            for (TemporalScalingMode mode : TemporalScalingMode.values()) {
                MetalFxTemporalScaling.Dimensions dimensions = MetalFxTemporalScaling.dimensions(
                        mode, display[0], display[1]
                );
                require(dimensions.renderWidth() >= 1 && dimensions.renderHeight() >= 1,
                        "positive render dimensions");
                require(dimensions.renderWidth() <= dimensions.displayWidth()
                                && dimensions.renderHeight() <= dimensions.displayHeight(),
                        "render dimensions clamp");
            }
        }
    }

    private static void testBenchmarkOverrides() {
        require(MetalFxTemporalScaling.selectRequestedMode(
                        TemporalScalingMode.QUALITY,
                        null
                ) == TemporalScalingMode.QUALITY,
                "persisted Temporal mode without override");
        require(MetalFxTemporalScaling.selectRequestedMode(
                        TemporalScalingMode.QUALITY,
                        TemporalScalingMode.PERFORMANCE
                ) == TemporalScalingMode.PERFORMANCE,
                "Temporal benchmark override wins");
        require(BenchmarkScalingMode.parse("temporal_performance")
                        == BenchmarkScalingMode.TEMPORAL_PERFORMANCE,
                "Temporal benchmark parsing");
        require(BenchmarkScalingMode.TEMPORAL.temporalMode() == TemporalScalingMode.TEMPORAL,
                "native Temporal benchmark keeps a 1.0 input scale");
        require(BenchmarkScalingMode.TEMPORAL_PERFORMANCE.spatialMode() == SpatialScalingMode.OFF,
                "Temporal benchmark disables Spatial");
        require(BenchmarkScalingMode.TEMPORAL_PERFORMANCE.temporalMode()
                        == TemporalScalingMode.PERFORMANCE,
                "Temporal benchmark selects requested preset");
    }

    private static void testEffectiveSelection() {
        require(MetalFxTemporalScaling.selectEffectiveMode(
                        TemporalScalingMode.QUALITY,
                        TemporalScalingMode.PERFORMANCE,
                        false,
                        true
                ) == TemporalScalingMode.PERFORMANCE,
                "Benchmark override must also select the effective Temporal mode");
        require(MetalFxTemporalScaling.selectEffectiveMode(
                        TemporalScalingMode.QUALITY,
                        TemporalScalingMode.PERFORMANCE,
                        true,
                        true
                ) == TemporalScalingMode.OFF,
                "Runtime disable must override a benchmark Temporal mode");
        require(MetalFxTemporalScaling.selectEffectiveMode(
                        TemporalScalingMode.QUALITY,
                        null,
                        false,
                        false
                ) == TemporalScalingMode.OFF,
                "Unsupported devices must reject the selected Temporal mode");
    }

    private static void testFrameInterpolationSessionOverridePrecedence() {
        require(MetalFxTemporalScaling.selectRequestedMode(
                        TemporalScalingMode.TEMPORAL,
                        TemporalScalingMode.ULTRA_PERFORMANCE,
                        null
                ) == TemporalScalingMode.ULTRA_PERFORMANCE,
                "FI session profile must replace persisted Dynamic Temporal without saving it");
        require(MetalFxTemporalScaling.selectRequestedMode(
                        TemporalScalingMode.QUALITY,
                        TemporalScalingMode.ULTRA_PERFORMANCE,
                        TemporalScalingMode.PERFORMANCE
                ) == TemporalScalingMode.PERFORMANCE,
                "benchmark instrumentation must retain highest override precedence");
        require(MetalFxTemporalScaling.selectRequestedMode(
                        TemporalScalingMode.QUALITY,
                        null,
                        null
                ) == TemporalScalingMode.QUALITY,
                "clearing FI Auto must restore the persisted Temporal preset");
        require(MetalFxTemporalScaling.selectEffectiveMode(
                        TemporalScalingMode.TEMPORAL,
                        TemporalScalingMode.ULTRA_PERFORMANCE,
                        null,
                        true,
                        true
                ) == TemporalScalingMode.OFF,
                "runtime failure must remain fail-closed under the FI session override");
    }

    private static void testDynamicNativeTemporalTransitionContract() {
        require(MetalFxTemporalScaling.DYNAMIC_TEMPORAL_SCALE == 0.50f
                        && MetalFxTemporalScaling.DYNAMIC_TEMPORAL_MAX_SCALE == 0.75f,
                "Dynamic Temporal uses a 50–75% range");
        require(MetalFxTemporalScaling.dynamicMinimumScale(1.0f) == 0.75f
                        && MetalFxTemporalScaling.dynamicMinimumScale(0.4f) == 0.50f
                        && MetalFxTemporalScaling.dynamicMinimumScale(0.6f) == 0.6f,
                "Temporal minimum stays within the supported dynamic range");
    }

    private static void testResolutionPreferences() {
        Properties properties = new Properties();
        require(MetalFxRenderSettings.from(properties).outputResolution()
                        == MetalFxRenderSettings.OutputResolution.NATIVE,
                "Old profiles must default to native output");
        properties.setProperty("outputResolution", "full_hd");
        properties.setProperty("minimumScale", "p50");
        MetalFxRenderSettings settings = MetalFxRenderSettings.from(properties);
        double scale = settings.outputResolution().scale(3840, 2160);
        int width = MetalFxRenderSettings.OutputResolution.scaledDimension(3840, scale);
        int height = MetalFxRenderSettings.OutputResolution.scaledDimension(2160, scale);
        require(width == 1920 && height == 1080, "Full HD output on a 4K 16:9 surface");
        float floor = settings.minimumScale().resolve(0.5f, 0.5f);
        require(MetalFxRenderSettings.OutputResolution.scaledDimension(width, floor) == 960
                        && MetalFxRenderSettings.OutputResolution.scaledDimension(height, floor) == 540,
                "The DRS floor is relative to the selected output, not the framebuffer");
        require(settings.outputResolution().scale(1280, 720) == 1.0,
                "A target above the current framebuffer must leave it at native size");
        scale = settings.outputResolution().scale(2560, 1600);
        require(MetalFxRenderSettings.OutputResolution.scaledDimension(2560, scale) == 1728
                        && MetalFxRenderSettings.OutputResolution.scaledDimension(1600, scale) == 1080,
                "Height-based caps must preserve a 16:10 framebuffer aspect ratio");
        for (int[] viewport : new int[][]{{3024, 1964}, {3440, 1440}, {1728, 1117}, {1920, 1200}}) {
            for (MetalFxRenderSettings.OutputResolution resolution :
                    MetalFxRenderSettings.OutputResolution.choicesFor(viewport[0], viewport[1])) {
                double choiceScale = resolution.scale(viewport[0], viewport[1]);
                int targetWidth = MetalFxRenderSettings.OutputResolution.scaledDimension(viewport[0], choiceScale);
                int targetHeight = MetalFxRenderSettings.OutputResolution.scaledDimension(viewport[1], choiceScale);
                require(Math.abs((long) targetWidth * viewport[1] - (long) targetHeight * viewport[0])
                                <= Math.max(viewport[0], viewport[1]),
                        "Resolution choices must retain the active viewport aspect ratio");
                require(resolution == MetalFxRenderSettings.OutputResolution.NATIVE
                                || targetHeight < viewport[1],
                        "Non-native choices equal to the viewport must be omitted");
            }
        }
        require(MetalFxRenderSettings.OutputResolution.choicesFor(1280, 720).size() == 1,
                "Small windowed viewports should expose only Native when all caps exceed the viewport");
        require(MetalFxRenderSettings.OutputResolution.FULL_HD.label(3440, 1440).equals("2580 × 1080"),
                "Option labels must derive width from the active ultrawide display ratio");
        require(MetalFxRenderSettings.OutputResolution.choicesFor(2560, 1600).stream()
                        .anyMatch(resolution -> resolution.label(2560, 1600).equals("1920 × 1200")),
                "The resolution catalog must offer 1920 × 1200 for 16:10 framebuffers");
        require(MetalFxRenderSettings.MinimumScale.P40.resolve(0.5f, 0.5f) == 0.5f
                        && MetalFxRenderSettings.MinimumScale.P40.resolve(0.5f, 0.4f) == 0.4f
                        && MetalFxRenderSettings.MinimumScale.P70.resolve(0.5f, 0.5f) == 0.7f,
                "The user floor must respect the scaler's supported minimum");
        for (MetalFxRenderSettings.OutputResolution resolution : MetalFxRenderSettings.OutputResolution.values()) {
            properties.setProperty("outputResolution", resolution.name());
            require(MetalFxRenderSettings.from(properties).outputResolution() == resolution,
                    "Each saved output resolution must survive settings loading");
        }
        for (MetalFxRenderSettings.MinimumScale choice : MetalFxRenderSettings.MinimumScale.values()) {
            require(MetalFxRenderSettings.MinimumScale.fromSliderValue(choice.sliderValue()) == choice,
                    "Slider must preserve each existing saved minimum scale");
        }
        for (SpatialFrameInterpolationTarget target : SpatialFrameInterpolationTarget.values()) {
            properties.setProperty("targetFrameRate", target.name());
            require(MetalFxRenderSettings.from(properties).targetFps() == target.framesPerSecond(),
                    "Legacy target frame rates must survive settings loading");
        }
        for (String legacyTarget : new String[]{"hz_80", "80", " hz_90 ", "90"}) {
            properties.setProperty("targetFrameRate", legacyTarget);
            require(MetalFxRenderSettings.from(properties).targetFps() == 60,
                    "A legacy 80 or 90 FPS choice must migrate to 60 FPS");
        }
        require(!MetalFxRenderSettings.from(properties).fpsLimitEnabled(),
                "Old settings must leave the MetalFX FPS limit disabled");
        properties.setProperty("fpsLimitEnabled", "true");
        for (int fps : new int[]{1, 47, 80, 90, 165, 360}) {
            properties.setProperty("targetFps", Integer.toString(fps));
            MetalFxRenderSettings capped = MetalFxRenderSettings.from(properties);
            require(capped.fpsLimitEnabled() && capped.targetFps() == fps,
                    "The saved FPS limit and exact slider value must survive settings loading");
        }
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

}
