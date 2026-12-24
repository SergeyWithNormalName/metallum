package com.metallum.client.metalfx;

import com.metallum.Metallum;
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

/** Modular HUD overlay preferences shared between settings UI, HUD renderer, and benchmark overrides. */
public record OverlaySettings(
        boolean fps,
        boolean generatedFrames,
        boolean resolution,
        boolean frameTimings,
        boolean frameGraphs,
        boolean presentationDetails
) {
    private static final String FILE_NAME = "metallum-overlay.properties";
    public static final OverlaySettings OFF = new OverlaySettings(false, false, false, false, false, false);
    public static final OverlaySettings FPS_ONLY = new OverlaySettings(true, false, false, false, false, false);
    public static final OverlaySettings FULL = new OverlaySettings(true, true, true, true, true, true);

    private static volatile OverlaySettings current;
    private static volatile boolean loaded;

    public boolean anyEnabled() {
        return this.fps
                || this.generatedFrames
                || this.resolution
                || this.frameTimings
                || this.frameGraphs
                || this.presentationDetails;
    }

    public boolean needsTimingHistory() {
        return this.frameTimings || this.frameGraphs;
    }

    public ResolutionOverlayMode toLegacyMode() {
        if (!anyEnabled()) {
            return ResolutionOverlayMode.OFF;
        }
        if (this.fps && !this.generatedFrames && !this.resolution
                && !this.frameTimings && !this.frameGraphs && !this.presentationDetails) {
            return ResolutionOverlayMode.FPS_ONLY;
        }
        return ResolutionOverlayMode.FULL;
    }

    public static OverlaySettings fromLegacyMode(final ResolutionOverlayMode mode) {
        if (mode == null) {
            return OFF;
        }
        return switch (mode) {
            case OFF -> OFF;
            case FPS_ONLY -> FPS_ONLY;
            case FULL -> FULL;
        };
    }

    public OverlaySettings withFps(final boolean enabled) {
        return new OverlaySettings(enabled, this.generatedFrames, this.resolution,
                this.frameTimings, this.frameGraphs, this.presentationDetails);
    }

    public OverlaySettings withGeneratedFrames(final boolean enabled) {
        return new OverlaySettings(this.fps, enabled, this.resolution,
                this.frameTimings, this.frameGraphs, this.presentationDetails);
    }

    public OverlaySettings withResolution(final boolean enabled) {
        return new OverlaySettings(this.fps, this.generatedFrames, enabled,
                this.frameTimings, this.frameGraphs, this.presentationDetails);
    }

    public OverlaySettings withFrameTimings(final boolean enabled) {
        return new OverlaySettings(this.fps, this.generatedFrames, this.resolution,
                enabled, this.frameGraphs, this.presentationDetails);
    }

    public OverlaySettings withFrameGraphs(final boolean enabled) {
        return new OverlaySettings(this.fps, this.generatedFrames, this.resolution,
                this.frameTimings, enabled, this.presentationDetails);
    }

    public OverlaySettings withPresentationDetails(final boolean enabled) {
        return new OverlaySettings(this.fps, this.generatedFrames, this.resolution,
                this.frameTimings, this.frameGraphs, enabled);
    }

    public static OverlaySettings load() {
        if (loaded && current != null) {
            return current;
        }
        synchronized (OverlaySettings.class) {
            if (!loaded || current == null) {
                current = readFromDisk();
                loaded = true;
            }
            return current;
        }
    }

    public static synchronized void save(final OverlaySettings next) {
        OverlaySettings previous = load();
        OverlaySettings normalized = next == null ? OFF : next;
        if (previous.anyEnabled() != normalized.anyEnabled()
                || (!previous.needsTimingHistory() && normalized.needsTimingHistory())) {
            DrsResolutionOverlayHud.resetFrameTimings();
        }
        current = normalized;
        loaded = true;
        writeToDisk(normalized);
    }

    public static synchronized void resetForTesting() {
        loaded = false;
        current = null;
    }

    static OverlaySettings fromProperties(final Properties properties) {
        boolean hasModularKeys = properties.containsKey("overlay_fps")
                || properties.containsKey("overlay_generated_frames")
                || properties.containsKey("overlay_resolution")
                || properties.containsKey("overlay_frame_timings")
                || properties.containsKey("overlay_frame_graphs")
                || properties.containsKey("overlay_presentation_details");
        if (!hasModularKeys) {
            String rawMode = properties.getProperty("overlay_mode");
            if (rawMode != null) {
                try {
                    return fromLegacyMode(ResolutionOverlayMode.valueOf(rawMode.strip().toUpperCase(Locale.ROOT)));
                } catch (IllegalArgumentException ignored) {
                    return OFF;
                }
            }
            return OFF;
        }
        return new OverlaySettings(
                Boolean.parseBoolean(properties.getProperty("overlay_fps", "false")),
                Boolean.parseBoolean(properties.getProperty("overlay_generated_frames", "false")),
                Boolean.parseBoolean(properties.getProperty("overlay_resolution", "false")),
                Boolean.parseBoolean(properties.getProperty("overlay_frame_timings", "false")),
                Boolean.parseBoolean(properties.getProperty("overlay_frame_graphs", "false")),
                Boolean.parseBoolean(properties.getProperty("overlay_presentation_details", "false"))
        );
    }

    private static OverlaySettings readFromDisk() {
        try {
            Path path = configPath();
            if (path == null || !Files.isRegularFile(path)) {
                return OFF;
            }
            Properties properties = new Properties();
            try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                properties.load(reader);
                return fromProperties(properties);
            }
        } catch (IOException | RuntimeException | LinkageError ignored) {
            return OFF;
        }
    }

    private static void writeToDisk(final OverlaySettings settings) {
        try {
            Path path = configPath();
            if (path == null) {
                return;
            }
            Properties properties = new Properties();
            properties.setProperty("overlay_mode", settings.toLegacyMode().name().toLowerCase(Locale.ROOT));
            properties.setProperty("overlay_fps", Boolean.toString(settings.fps));
            properties.setProperty("overlay_generated_frames", Boolean.toString(settings.generatedFrames));
            properties.setProperty("overlay_resolution", Boolean.toString(settings.resolution));
            properties.setProperty("overlay_frame_timings", Boolean.toString(settings.frameTimings));
            properties.setProperty("overlay_frame_graphs", Boolean.toString(settings.frameGraphs));
            properties.setProperty("overlay_presentation_details", Boolean.toString(settings.presentationDetails));
            if (path.getParent() != null) {
                Files.createDirectories(path.getParent());
            }
            Path temporary = Files.createTempFile(path.getParent(), FILE_NAME, ".tmp");
            try {
                try (Writer writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
                    properties.store(writer, "Metallum Overlay settings");
                }
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(temporary);
            }
        } catch (IOException | RuntimeException | LinkageError exception) {
            Metallum.LOGGER.warn("Failed to save Metallum overlay settings", exception);
        }
    }

    private static Path configPath() {
        try {
            return FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
    }
}
