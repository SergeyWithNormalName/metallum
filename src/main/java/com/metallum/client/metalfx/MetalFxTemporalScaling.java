package com.metallum.client.metalfx;

import com.metallum.Metallum;
import com.metallum.client.metal.render.MetalDevice;
import com.metallum.client.renderer.interpolation.FrameRateMode;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;

/** Persistent Temporal policy. Spatial and Temporal remain mutually exclusive renderer paths. */
public final class MetalFxTemporalScaling {
    static final float DYNAMIC_TEMPORAL_SCALE = 0.50f;
    static final float DYNAMIC_TEMPORAL_MAX_SCALE = 0.75f;
    public record Dimensions(int displayWidth, int displayHeight, int renderWidth, int renderHeight) {
        public float actualWidthScale() {
            return this.renderWidth / (float) this.displayWidth;
        }

        public float actualHeightScale() {
            return this.renderHeight / (float) this.displayHeight;
        }

        public float actualPixelScale() {
            return (this.renderWidth * (float) this.renderHeight)
                    / (this.displayWidth * (float) this.displayHeight);
        }
    }

    private static final String FILE_NAME = "metallum-metalfx-temporal.properties";
    private static final AtomicBoolean RESIZE_PENDING = new AtomicBoolean();
    private static volatile TemporalScalingMode requestedMode = TemporalScalingMode.OFF;
    private static volatile boolean configLoaded;
    private static volatile boolean runtimeDisabled;
    /** Explicit FI Auto profile; never serialized into the user's Temporal preset. */
    private static volatile TemporalScalingMode frameInterpolationSessionOverride;
    private static volatile TemporalScalingMode benchmarkOverride;
    private static volatile FrameRateMode frameRateProfileOverride = FrameRateMode.MANUAL;

    private MetalFxTemporalScaling() {
    }

    public static boolean isBenchmarkOverrideActive() {
        return benchmarkOverride != null;
    }

    public static boolean isFixedPresetActive() {
        return requestedMode().isFixedPreset();
    }

    public static void requestRendererResize() {
        RESIZE_PENDING.set(true);
    }

    public static TemporalScalingMode requestedMode() {
        ensureConfigLoaded();
        if (benchmarkOverride == null && frameRateProfileOverride != FrameRateMode.MANUAL) {
            return frameRateProfileOverride == FrameRateMode.BALANCE
                    ? TemporalScalingMode.TEMPORAL : TemporalScalingMode.OFF;
        }
        return selectRequestedMode(
                requestedMode, frameInterpolationSessionOverride, benchmarkOverride
        );
    }

    public static TemporalScalingMode savedRequestedMode() {
        ensureConfigLoaded();
        return requestedMode;
    }

    public static TemporalScalingMode effectiveMode() {
        if (!MetalFxUpscaling.isWorldFrameActive()) {
            return TemporalScalingMode.OFF;
        }
        MetalDevice device = MetalDevice.getInstance();
        return runtimeDisabled || device == null || !device.supportsTemporalScaling()
                ? TemporalScalingMode.OFF : requestedMode();
    }

    public static boolean isActive() {
        return effectiveMode().enabled();
    }

    public static boolean isRequested() {
        return requestedMode().enabled();
    }

    public static boolean isSupported() {
        MetalDevice device = MetalDevice.getInstance();
        return device != null && device.supportsTemporalScaling();
    }

    public static boolean isRuntimeDisabled() {
        return runtimeDisabled;
    }

    static float dynamicMinimumScale(final float requested) {
        return Math.clamp(requested, DYNAMIC_TEMPORAL_SCALE, DYNAMIC_TEMPORAL_MAX_SCALE);
    }

    static void configureDynamicBounds() {
        MetalDevice device = MetalDevice.getInstance();
        boolean balance = !isBenchmarkOverrideActive() && frameRateProfileOverride == FrameRateMode.BALANCE;
        float minimum = balance && device != null && device.supportsTemporalFortyPercent()
                ? MetallumDrsController.ABSOLUTE_MIN_SCALE
                : balance || isBenchmarkOverrideActive() ? DYNAMIC_TEMPORAL_SCALE
                : MetalFxRenderSettings.load().minimumScale().manualTemporalPercent() / 100.0f;
        MetallumDrsController.setScaleBounds(balance ? minimum : dynamicMinimumScale(minimum),
                DYNAMIC_TEMPORAL_MAX_SCALE);
        MetallumDrsController.setScaleForDynamicMode(MetallumDrsController.currentScale());
    }

    public static void setRequestedMode(final TemporalScalingMode mode) {
        ensureConfigLoaded();
        TemporalScalingMode selected = mode == null ? TemporalScalingMode.OFF : mode;
        TemporalScalingMode previous = requestedMode;
        boolean wasRuntimeDisabled = runtimeDisabled;
        requestedMode = selected;
        runtimeDisabled = false;
        initializeDynamicSession(requestedMode());
        saveSettings(selected);
        if (selected.enabled()) {
            MetalFxSpatialScaling.disableForTemporalSelection();
            if (requestedMode().isDynamic()) {
                MetallumDrsController.setEnabled(true);
            } else {
                MetallumDrsController.setEnabled(false);
            }
        } else {
            if (!MetalFxSpatialScaling.isActive()) {
                MetallumDrsController.setEnabled(false);
            }
        }
        if (previous != selected || wasRuntimeDisabled) {
            requestRendererResize();
        }
    }

    static void disableForSpatialSelection() {
        ensureConfigLoaded();
        if (requestedMode == TemporalScalingMode.OFF && !runtimeDisabled) {
            return;
        }
        requestedMode = TemporalScalingMode.OFF;
        runtimeDisabled = false;
        restoreDefaultScaleBounds();
        saveSettings(TemporalScalingMode.OFF);
        requestRendererResize();
    }

    /**
     * Installs the explicit, non-persistent Temporal preset required by FI
     * Auto. Benchmark instrumentation has higher precedence; the user's saved
     * Temporal/Spatial selection is never rewritten.
     */
    public static void setFrameInterpolationSessionOverride(final TemporalScalingMode mode) {
        ensureConfigLoaded();
        if (frameRateProfileOverride != FrameRateMode.MANUAL && benchmarkOverride == null) {
            frameInterpolationSessionOverride = null;
            return;
        }
        TemporalScalingMode concreteMode = mode != null && mode.isFixedPreset() ? mode : null;
        TemporalScalingMode previous = frameInterpolationSessionOverride;
        if (previous == concreteMode) {
            return;
        }
        frameInterpolationSessionOverride = concreteMode;
        runtimeDisabled = false;
        initializeDynamicSession(requestedMode());
        MetallumDrsController.setEnabled(requestedMode().isDynamic());
        requestRendererResize();
    }

    public static void setFrameRateProfileOverride(final FrameRateMode mode) {
        ensureConfigLoaded();
        if (frameRateProfileOverride == mode) return;
        frameRateProfileOverride = mode;
        frameInterpolationSessionOverride = null;
        runtimeDisabled = false;
        initializeDynamicSession(requestedMode());
        requestRendererResize();
    }

    /** Installs a non-persistent concrete preset for the automated benchmark. */
    public static void setBenchmarkOverride(final TemporalScalingMode mode) {
        ensureConfigLoaded();
        TemporalScalingMode concreteMode = mode == null ? TemporalScalingMode.OFF : mode;
        TemporalScalingMode previous = benchmarkOverride;
        boolean wasRuntimeDisabled = runtimeDisabled;
        benchmarkOverride = concreteMode;
        runtimeDisabled = false;
        restoreDefaultScaleBounds();
        if (previous != concreteMode || wasRuntimeDisabled) {
            requestRendererResize();
        }
    }

    /** Restores the persisted user preset after an automated benchmark. */
    public static void clearBenchmarkOverride() {
        ensureConfigLoaded();
        if (benchmarkOverride == null) {
            return;
        }
        benchmarkOverride = null;
        runtimeDisabled = false;
        initializeDynamicSession(requestedMode());
        requestRendererResize();
    }

    public static void disableRuntimeAfterFailure(final Throwable cause) {
        if (runtimeDisabled) {
            return;
        }
        runtimeDisabled = true;
        restoreDefaultScaleBounds();
        Metallum.LOGGER.error(
                "MetalFX temporal scaling failed; falling back to native-resolution rendering",
                cause
        );
        requestRendererResize();
    }

    public static Dimensions dimensions(
            final TemporalScalingMode mode,
            final int displayWidth,
            final int displayHeight
    ) {
        int safeDisplayWidth = Math.max(displayWidth, 1);
        int safeDisplayHeight = Math.max(displayHeight, 1);
        TemporalScalingMode safeMode = mode == null ? TemporalScalingMode.OFF : mode;
        if (!safeMode.enabled()) {
            return new Dimensions(safeDisplayWidth, safeDisplayHeight, safeDisplayWidth, safeDisplayHeight);
        }
        float scale = safeMode.isDynamic()
                ? MetallumDrsController.currentScale()
                : safeMode.linearScale();
        return new Dimensions(
                safeDisplayWidth,
                safeDisplayHeight,
                scaledDimension(safeDisplayWidth, scale),
                scaledDimension(safeDisplayHeight, scale)
        );
    }

    public static Dimensions effectiveDimensions(final int displayWidth, final int displayHeight) {
        return dimensions(effectiveMode(), displayWidth, displayHeight);
    }

    public static boolean consumePendingResize() {
        return RESIZE_PENDING.getAndSet(false);
    }

    static TemporalScalingMode from(final Properties properties) {
        return TemporalScalingMode.parse(properties.getProperty("mode"));
    }

    static TemporalScalingMode selectRequestedMode(
            final TemporalScalingMode persistedMode,
            final TemporalScalingMode overrideMode
    ) {
        return selectRequestedMode(persistedMode, null, overrideMode);
    }

    static TemporalScalingMode selectRequestedMode(
            final TemporalScalingMode persistedMode,
            final TemporalScalingMode frameInterpolationOverride,
            final TemporalScalingMode benchmarkMode
    ) {
        if (benchmarkMode != null) {
            return benchmarkMode;
        }
        if (frameInterpolationOverride != null) {
            return frameInterpolationOverride;
        }
        return persistedMode == null ? TemporalScalingMode.OFF : persistedMode;
    }

    /** Applies the one canonical requested-mode selector before runtime admission. */
    static TemporalScalingMode selectEffectiveMode(
            final TemporalScalingMode persistedMode,
            final TemporalScalingMode overrideMode,
            final boolean disabledAtRuntime,
            final boolean supportedByDevice
    ) {
        return selectEffectiveMode(
                persistedMode, null, overrideMode, disabledAtRuntime, supportedByDevice
        );
    }

    static TemporalScalingMode selectEffectiveMode(
            final TemporalScalingMode persistedMode,
            final TemporalScalingMode frameInterpolationOverride,
            final TemporalScalingMode benchmarkMode,
            final boolean disabledAtRuntime,
            final boolean supportedByDevice
    ) {
        TemporalScalingMode selected = selectRequestedMode(
                persistedMode, frameInterpolationOverride, benchmarkMode
        );
        return disabledAtRuntime || !supportedByDevice ? TemporalScalingMode.OFF : selected;
    }

    private static void initializeDynamicSession(final TemporalScalingMode selected) {
        if (selected != null && selected.isDynamic()) {
            configureDynamicBounds();
        } else {
            restoreDefaultScaleBounds();
        }
    }

    private static void restoreDefaultScaleBounds() {
        MetallumDrsController.setScaleBounds(MetallumDrsController.MIN_SCALE, MetallumDrsController.MAX_SCALE);
    }

    private static int scaledDimension(final int displayDimension, final float scale) {
        return Math.clamp(Math.round(displayDimension * scale), 1, displayDimension);
    }

    private record Settings(TemporalScalingMode mode) {
    }

    private static Settings loadSettings() {
        try {
            Path path = configPath();
            if (!Files.isRegularFile(path)) {
                return new Settings(TemporalScalingMode.OFF);
            }
            Properties properties = new Properties();
            try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                properties.load(reader);
                return new Settings(from(properties));
            } catch (IOException exception) {
                Metallum.LOGGER.warn("Failed to read {}, using MetalFX Temporal defaults", path, exception);
            }
        } catch (RuntimeException ignored) {
            return new Settings(TemporalScalingMode.OFF);
        }
        return new Settings(TemporalScalingMode.OFF);
    }

    private static void ensureConfigLoaded() {
        if (configLoaded) {
            return;
        }
        synchronized (MetalFxTemporalScaling.class) {
            if (!configLoaded) {
                Settings settings = loadSettings();
                requestedMode = settings.mode();
                // Loading a saved Dynamic choice bypasses setRequestedMode(),
                // so it must still pin the first frame to Native 100% before
                // completed GPU samples can admit Temporal at 50%.
                initializeDynamicSession(requestedMode);
                configLoaded = true;
            }
        }
    }

    private static void saveSettings(final TemporalScalingMode mode) {
        final Path path;
        try {
            path = configPath();
        } catch (RuntimeException exception) {
            return;
        }
        Properties properties = new Properties();
        properties.setProperty("mode", mode.name().toLowerCase(Locale.ROOT));
        try {
            Files.createDirectories(path.getParent());
            try (Writer writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
                properties.store(writer, "Metallum MetalFX Temporal settings");
            }
        } catch (IOException exception) {
            Metallum.LOGGER.warn("Failed to save MetalFX Temporal config at {}", path, exception);
        }
    }

    private static Path configPath() {
        return FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
    }
}
