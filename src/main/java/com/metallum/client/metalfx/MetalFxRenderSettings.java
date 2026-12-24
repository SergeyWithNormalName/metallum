package com.metallum.client.metalfx;

import com.metallum.Metallum;
import com.metallum.client.metal.render.MetalDevice;
import com.metallum.client.renderer.interpolation.CurrentDisplayRefreshRate;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Properties;

/** User preferences shared by the renderer and the Metal surface. */
public record MetalFxRenderSettings(OutputResolution outputResolution, MinimumScale minimumScale,
                                    int targetFps, boolean fpsLimitEnabled) {
    public static final int MAX_TARGET_FPS = 1_000;
    private static final String FILE_NAME = "metallum-metalfx-render.properties";
    private static final int DEFAULT_TARGET_FPS = 120;
    private static final MetalFxRenderSettings DEFAULTS =
            new MetalFxRenderSettings(OutputResolution.NATIVE, MinimumScale.AUTO, DEFAULT_TARGET_FPS, false);
    private static volatile MetalFxRenderSettings current;

    public enum OutputResolution {
        NATIVE(0),
        HD(720),
        HD_PLUS(900),
        FULL_HD(1080),
        WUXGA(1200),
        QHD(1440),
        QHD_PLUS(1600),
        P1800(1800),
        UHD(2160);

        private final int height;

        OutputResolution(final int height) {
            this.height = height;
        }

        /** Label the maximum output size for the active framebuffer, preserving its aspect ratio. */
        public String label(final int framebufferWidth, final int framebufferHeight) {
            if (this == NATIVE || framebufferWidth <= 0 || framebufferHeight <= 0) return "Native";
            int outputWidth = scaledDimension(framebufferWidth, scale(framebufferWidth, framebufferHeight));
            int outputHeight = scaledDimension(framebufferHeight, scale(framebufferWidth, framebufferHeight));
            return outputWidth + " × " + outputHeight;
        }

        /** Presets are vertical-resolution caps; their width follows the active viewport/display. */
        public static EnumSet<OutputResolution> choicesFor(final int framebufferWidth, final int framebufferHeight) {
            var choices = EnumSet.of(NATIVE);
            if (framebufferWidth > 0 && framebufferHeight > 0) {
                for (OutputResolution resolution : values()) {
                    if (resolution != NATIVE && resolution.height < framebufferHeight) {
                        choices.add(resolution);
                    }
                }
            }
            return choices;
        }

        public static int scaledDimension(final int framebufferDimension, final double scale) {
            return Math.max(1, (int) Math.round(framebufferDimension * scale));
        }

        public double scale(final int framebufferWidth, final int framebufferHeight) {
            return this == NATIVE || framebufferWidth <= 0 || framebufferHeight <= 0 ? 1.0
                    : Math.min(1.0, (double) this.height / framebufferHeight);
        }
    }

    public enum MinimumScale {
        AUTO(0), P40(40), P45(45), P50(50), P55(55), P60(60), P65(65), P70(70),
        P75(75), P80(80), P85(85), P90(90), P95(95), P100(100);

        private final int percent;

        MinimumScale(final int percent) {
            this.percent = percent;
        }

        public int percent() {
            return this.percent;
        }

        /** The position below 40% represents the existing automatic policy. */
        public int sliderValue() {
            return this == AUTO ? 35 : this.percent;
        }

        public static MinimumScale fromSliderValue(final int value) {
            for (MinimumScale scale : values()) {
                if (scale.sliderValue() == value) return scale;
            }
            throw new IllegalArgumentException("Unsupported minimum scale slider value: " + value);
        }

        public int manualTemporalPercent() {
            return Math.clamp(percent, 50, 75);
        }

        float resolve(final float automatic, final float supportedMinimum) {
            return this == AUTO ? automatic : Math.max(this.percent / 100.0f, supportedMinimum);
        }

    }

    public static MetalFxRenderSettings load() {
        MetalFxRenderSettings settings = current;
        return settings != null ? settings : initialize();
    }

    private static synchronized MetalFxRenderSettings initialize() {
        if (current == null) {
            MetalFxRenderSettings loaded = DEFAULTS;
            try {
                Path path = configPath();
                if (path != null && Files.isRegularFile(path)) {
                    Properties properties = new Properties();
                    try (var input = Files.newInputStream(path)) {
                        properties.load(input);
                    }
                    loaded = from(properties);
                }
            } catch (IOException | IllegalArgumentException exception) {
                Metallum.LOGGER.warn("Failed to load MetalFX render settings", exception);
            }
            current = loaded;
        }
        return current;
    }

    static MetalFxRenderSettings from(final Properties properties) {
        return new MetalFxRenderSettings(
                parse(properties.getProperty("outputResolution"), OutputResolution.NATIVE),
                parse(properties.getProperty("minimumScale"), MinimumScale.AUTO),
                readTargetFps(properties),
                Boolean.parseBoolean(properties.getProperty("fpsLimitEnabled", "false").strip()));
    }

    private static int readTargetFps(final Properties properties) {
        String target = properties.getProperty("targetFps");
        if (target != null) {
            try {
                int fps = Integer.parseInt(target.strip());
                if (fps >= 1 && fps <= MAX_TARGET_FPS) return fps;
            } catch (NumberFormatException ignored) {
                // Fall back to the legacy value or the default.
            }
        }
        return switch (properties.getProperty("targetFrameRate", "").strip().toUpperCase(Locale.ROOT)) {
            case "HZ_60", "60", "HZ_80", "80", "HZ_90", "90" -> 60;
            default -> DEFAULT_TARGET_FPS;
        };
    }

    private static <E extends Enum<E>> E parse(final String setting, final E fallback) {
        if (setting == null) return fallback;
        try {
            return Enum.valueOf(fallback.getDeclaringClass(), setting.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return fallback;
        }
    }

    public static synchronized void setOutputResolution(final OutputResolution resolution) {
        MetalFxRenderSettings old = load();
        save(new MetalFxRenderSettings(resolution, old.minimumScale(), old.targetFps(), old.fpsLimitEnabled()));
    }

    public static synchronized void setMinimumScale(final MinimumScale scale) {
        MetalFxRenderSettings old = load();
        save(new MetalFxRenderSettings(old.outputResolution(), scale, old.targetFps(), old.fpsLimitEnabled()));
        MetalFxSpatialScaling.requestRendererResize();
        MetalFxTemporalScaling.requestRendererResize();
    }

    public static int getMaxTargetFps() {
        MetalDevice device = MetalDevice.getInstance();
        int refreshRate = device == null ? CurrentDisplayRefreshRate.query(60) : device.displayRefreshRateHz();
        return refreshRate > 0 ? Math.min(refreshRate, MAX_TARGET_FPS) : 60;
    }

    public static int getTargetFps() {
        return Math.min(load().targetFps(), getMaxTargetFps());
    }

    public static void setTargetFps(final int target) {
        int fps = Math.clamp(target, 1, getMaxTargetFps());
        synchronized (MetalFxRenderSettings.class) {
            MetalFxRenderSettings old = load();
            if (old.targetFps() == fps) return;
            save(new MetalFxRenderSettings(old.outputResolution(), old.minimumScale(), fps, old.fpsLimitEnabled()));
        }
        MetalFxUpscaling.resetAdaptiveSpatialFrameInterpolation();
    }

    public static boolean isFpsLimitEnabled() {
        return load().fpsLimitEnabled();
    }

    public static void setFpsLimitEnabled(final boolean enabled) {
        synchronized (MetalFxRenderSettings.class) {
            MetalFxRenderSettings old = load();
            if (old.fpsLimitEnabled() == enabled) return;
            save(new MetalFxRenderSettings(old.outputResolution(), old.minimumScale(), old.targetFps(), enabled));
        }
        MetalFxUpscaling.resetAdaptiveSpatialFrameInterpolation();
    }

    private static void save(final MetalFxRenderSettings settings) {
        Path path = configPath();
        if (path != null) {
            Properties properties = new Properties();
            properties.setProperty("outputResolution", settings.outputResolution().name());
            properties.setProperty("minimumScale", settings.minimumScale().name());
            properties.setProperty("targetFps", Integer.toString(settings.targetFps()));
            properties.setProperty("fpsLimitEnabled", Boolean.toString(settings.fpsLimitEnabled()));
            try {
                Files.createDirectories(path.getParent());
                Path temporary = Files.createTempFile(path.getParent(), FILE_NAME, ".tmp");
                try {
                    try (var output = Files.newOutputStream(temporary)) {
                        properties.store(output, "Metallum MetalFX render settings");
                    }
                    Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE);
                } finally {
                    Files.deleteIfExists(temporary);
                }
            } catch (IOException exception) {
                Metallum.LOGGER.warn("Failed to save MetalFX render settings", exception);
            }
        }
        current = settings;
    }

    private static Path configPath() {
        try {
            return FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
    }
}
