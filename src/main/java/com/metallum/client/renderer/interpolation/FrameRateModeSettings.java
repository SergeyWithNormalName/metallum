package com.metallum.client.renderer.interpolation;

import com.metallum.Metallum;
import com.metallum.client.metalfx.MetalFxRenderSettings;
import com.metallum.client.metalfx.MetalFxSpatialScaling;
import com.metallum.client.metalfx.MetalFxTemporalScaling;
import com.metallum.client.metalfx.MetalFxUpscaling;
import com.metallum.client.metalfx.SpatialScalingMode;
import com.metallum.client.metalfx.TemporalScalingMode;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Properties;

/** Persists the optional high-level pacing choice without migrating legacy renderer settings. */
public final class FrameRateModeSettings {
    private static final String FILE_NAME = "metallum-frame-rate.properties";
    private static volatile FrameRateMode mode;
    private static volatile boolean profileRuntimeApplied;

    private FrameRateModeSettings() {
    }

    public static FrameRateMode mode() {
        FrameRateMode current = mode;
        if (current != null) return current;
        synchronized (FrameRateModeSettings.class) {
            if (mode == null) mode = loadFromConfigDirectory();
            return mode;
        }
    }

    public static void setMode(final FrameRateMode selected) {
        FrameRateMode normalized = selected == null ? FrameRateMode.MANUAL : selected;
        synchronized (FrameRateModeSettings.class) {
            mode = normalized;
            saveToConfigDirectory(normalized);
        }
    }

    /** Applies a top-level choice and synchronizes the underlying preset-owned options. */
    public static void setModeFromUi(final FrameRateMode selected) {
        FrameRateMode next = selected == null ? FrameRateMode.MANUAL : selected;
        if (next != FrameRateMode.MANUAL && next != FrameRateMode.BALANCE && next != FrameRateMode.NO_GENERATION) {
            next = FrameRateMode.NO_GENERATION;
        }
        FrameRateMode previous = mode();
        if (next == FrameRateMode.MANUAL) {
            if (previous != FrameRateMode.MANUAL) {
                leaveProfileForAdvancedOverride(true);
                return;
            }
            setMode(FrameRateMode.MANUAL);
            return;
        }
        if (next == FrameRateMode.BALANCE) {
            MetalFxTemporalScaling.setRequestedMode(TemporalScalingMode.TEMPORAL);
            MetalFxRenderSettings.setMinimumScale(MetalFxRenderSettings.MinimumScale.AUTO);
        } else if (next == FrameRateMode.NO_GENERATION) {
            MetalFxSpatialScaling.setRequestedMode(SpatialScalingMode.SPATIAL);
            MetalFxRenderSettings.setMinimumScale(MetalFxRenderSettings.MinimumScale.AUTO);
        }
        mode = next;
        saveToConfigDirectory(next);
        MetalFxUpscaling.resetAdaptiveSpatialFrameInterpolation();
        MetalFxUpscaling.setFrameRateModeProfileOverride(next);
        profileRuntimeApplied = true;
    }

    /** Clearing a quick profile toggle does not select Manual. */
    public static boolean quickProfileSelected(final FrameRateMode profile) {
        return profile != null && profile != FrameRateMode.MANUAL && mode() == profile;
    }

    public static void setQuickProfileSelected(final FrameRateMode profile, final boolean selected) {
        if (selected && profile != null && profile != FrameRateMode.MANUAL) {
            setModeFromUi(profile);
        }
    }

    /** An explicit advanced scaler choice takes precedence and leaves profile mode. */
    public static void leaveProfileForAdvancedOverride() {
        leaveProfileForAdvancedOverride(false);
    }

    /**
     * Leaves the active automatic profile for Custom mode, optionally persisting the
     * active profile's scaler and AUTO floor when a non-upscaler option triggered the exit.
     */
    public static void leaveProfileForAdvancedOverride(final boolean materializeActiveScaler) {
        FrameRateMode previous = mode();
        if (previous != FrameRateMode.MANUAL) {
            if (materializeActiveScaler) {
                materializeProfileScaling(previous);
            }
            MetalFxUpscaling.resetAdaptiveSpatialFrameInterpolation();
            MetalFxUpscaling.setFrameRateModeProfileOverride(FrameRateMode.MANUAL);
        }
        mode = FrameRateMode.MANUAL;
        profileRuntimeApplied = false;
        saveToConfigDirectory(FrameRateMode.MANUAL);
    }

    private static void materializeProfileScaling(final FrameRateMode previous) {
        if (previous == FrameRateMode.BALANCE) {
            MetalFxTemporalScaling.setRequestedMode(TemporalScalingMode.TEMPORAL);
            MetalFxRenderSettings.setMinimumScale(MetalFxRenderSettings.MinimumScale.AUTO);
        } else if (previous == FrameRateMode.NO_GENERATION || previous == FrameRateMode.MAXIMUM_SMOOTHNESS) {
            MetalFxSpatialScaling.setRequestedMode(SpatialScalingMode.SPATIAL);
            MetalFxRenderSettings.setMinimumScale(MetalFxRenderSettings.MinimumScale.AUTO);
        }
    }

    /** Reapplies the profile-owned scaler once after loading a saved profile. */
    public static synchronized void ensureProfileRuntimeApplied() {
        if (mode() == FrameRateMode.MANUAL || profileRuntimeApplied) return;
        MetalFxUpscaling.setFrameRateModeProfileOverride(mode());
        profileRuntimeApplied = true;
    }

    static void resetForTesting() {
        mode = null;
        profileRuntimeApplied = false;
    }

    public static boolean isFreshProfile(final Path configDirectory) {
        return Files.notExists(configDirectory.resolve(FILE_NAME))
                && Files.notExists(configDirectory.resolve("metallum-renderer.properties"))
                && Files.notExists(configDirectory.resolve("metallum-metalfx.properties"))
                && Files.notExists(configDirectory.resolve("metallum-metalfx-temporal.properties"))
                && Files.notExists(configDirectory.resolve("metallum-metalfx-render.properties"))
                && Files.notExists(configDirectory.resolve("metallum-graphics-quality.properties"))
                && Files.notExists(configDirectory.resolve("metallum-reflections.properties"));
    }

    private static FrameRateMode loadFromConfigDirectory() {
        try {
            Path configDirectory = FabricLoader.getInstance().getConfigDir();
            if (configDirectory == null) return FrameRateMode.MANUAL;
            Path path = configDirectory.resolve(FILE_NAME);
            if (!Files.isRegularFile(path)) {
                return isFreshProfile(configDirectory) ? FrameRateMode.BALANCE : FrameRateMode.MANUAL;
            }
            Properties properties = new Properties();
            try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                properties.load(reader);
            }
            if (!"1".equals(properties.getProperty("schemaVersion", "1").strip())) {
                return FrameRateMode.MANUAL;
            }
            FrameRateMode loaded = FrameRateMode.valueOf(
                    properties.getProperty("mode", "MANUAL").strip().toUpperCase(Locale.ROOT)
            );
            if (loaded == FrameRateMode.STABLE_FPS || loaded == FrameRateMode.MAXIMUM_SMOOTHNESS) {
                // This legacy profile is no longer selectable. Prefer the safe
                // no-generation behavior so loading old settings cannot enable FI.
                Metallum.LOGGER.info(
                        "Migrating retired {} frame-rate profile to NO_GENERATION", loaded
                );
                saveToConfigDirectory(FrameRateMode.NO_GENERATION);
                return FrameRateMode.NO_GENERATION;
            }
            return loaded;
        } catch (IOException | RuntimeException | LinkageError failure) {
            Metallum.LOGGER.warn("Unable to read frame-rate mode; keeping legacy manual settings", failure);
            return FrameRateMode.MANUAL;
        }
    }

    private static void saveToConfigDirectory(final FrameRateMode selected) {
        try {
            Path configDirectory = FabricLoader.getInstance().getConfigDir();
            if (configDirectory == null) return;
            Files.createDirectories(configDirectory);
            Path destination = configDirectory.resolve(FILE_NAME);
            Path temporary = destination.resolveSibling(destination.getFileName() + ".tmp");
            Properties properties = new Properties();
            properties.setProperty("schemaVersion", "1");
            properties.setProperty("mode", selected.name());
            try (Writer writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
                properties.store(writer, "Metallum frame pacing profile");
            }
            try {
                Files.move(temporary, destination,
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicMoveUnavailable) {
                Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException | LinkageError failure) {
            Metallum.LOGGER.warn("Unable to save frame-rate mode; keeping current session selection", failure);
        }
    }
}
