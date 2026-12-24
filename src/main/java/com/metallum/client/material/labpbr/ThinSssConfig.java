package com.metallum.client.material.labpbr;

import com.metallum.Metallum;
import com.metallum.client.renderer.LightingPreset;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;

/** Restart-required policy for celestial and shadowed-local thin-material SSS. */
public final class ThinSssConfig {
    public static final String FILE_NAME = "metallum-thin-sss.properties";
    public static final float DEFAULT_STRENGTH = 1.0f;
    public static final float MAX_STRENGTH = LabPbrFormat.SSS_MAX_STRENGTH;
    private static volatile ThinSssMode requested = ThinSssMode.SUN;
    private static volatile float requestedStrength = loadRequestedStrength();
    private static volatile float runtimeStrength = requestedStrength;
    private static volatile ThinSssMode activeAtStartup = ThinSssMode.OFF;
    private static volatile float activeStrength = DEFAULT_STRENGTH;
    private static volatile boolean startupCaptured;
    private static volatile boolean rendererStrengthCaptured;

    private ThinSssConfig() {}

    /** Called by the mixin config plugin before any settings UI can change persisted values. */
    public static synchronized void initializeAtStartup(boolean rendererPathAvailable, LightingPreset preset) {
        if (startupCaptured) return;
        requested = loadRequested(modeFor(preset));
        activeAtStartup = rendererPathAvailable ? requested : ThinSssMode.OFF;
        activeStrength = requestedStrength;
        runtimeStrength = requestedStrength;
        startupCaptured = true;
        Metallum.LOGGER.info("Thin Material SSS startup: requested={} strength={} renderer_path_available={} active={} mode={}",
                requested(), activeStrength, rendererPathAvailable, activeForThisRun(), activeAtStartup);
    }

    public static boolean activeForThisRun() { return activeMode() != ThinSssMode.OFF; }

    public static ThinSssMode activeMode() { return startupCaptured ? activeAtStartup : ThinSssMode.OFF; }
    public static ThinSssMode requestedMode() { return requested; }
    public static boolean requested() { return requested != ThinSssMode.OFF; }
    public static float requestedStrength() { return requestedStrength; }

    public static ThinSssMode modeFor(LightingPreset preset) {
        return switch (preset) {
            case PERFORMANCE -> ThinSssMode.OFF;
            case BALANCED -> ThinSssMode.SUN;
            case HIGH, ULTRA -> ThinSssMode.ALL;
        };
    }

    /** Positive strengths share a shader variant. Zero selects ordinary shading. */
    public static float runtimeStrength() { return runtimeStrength; }

    /** Updates the in-memory live multiplier immediately for real-time preview without disk writes. */
    public static void setRuntimeStrength(float strength) {
        if (!Float.isFinite(strength) || strength < 0.0f || strength > MAX_STRENGTH) {
            throw new IllegalArgumentException("Thin SSS strength outside supported range");
        }
        runtimeStrength = strength;
    }

    /** Legacy alias; live shader pipelines read {@link #runtimeStrength()} via GPU uniform. */
    public static float shaderStrength() { return startupCaptured ? runtimeStrength : requestedStrength; }

    /** Called after the active named appearance is loaded and before renderer pipelines are built. */
    public static synchronized void captureRendererStartupStrength() {
        if (!startupCaptured || rendererStrengthCaptured) return;
        activeStrength = requestedStrength;
        runtimeStrength = requestedStrength;
        rendererStrengthCaptured = true;
        Metallum.LOGGER.info(
                "Thin Material SSS renderer strength captured after appearance load: {}",
                activeStrength);
    }

    public static synchronized void setRequestedMode(ThinSssMode mode) {
        try {
            savePropertyChecked("mode", mode.name());
            requested = mode;
        } catch (IOException failure) {
            Metallum.LOGGER.warn("Could not save thin-material SSS setting", failure);
        }
    }

    public static synchronized void setRequestedStrength(float strength) {
        try {
            saveStrengthChecked(strength);
        } catch (IOException failure) {
            Metallum.LOGGER.warn("Could not save thin-material SSS strength", failure);
        }
        applySavedStrength(strength);
    }

    /** The style editor publishes the new strength only after all its files were written. */
    public static synchronized void saveStrengthChecked(float strength) throws IOException {
        if (!Float.isFinite(strength) || strength < 0.0f || strength > MAX_STRENGTH) {
            throw new IllegalArgumentException("Thin SSS strength outside supported range");
        }
        if (Float.compare(requestedStrength, strength) != 0) {
            savePropertyChecked("strength", Float.toString(strength));
        }
    }

    public static synchronized void applySavedStrength(float strength) {
        setRuntimeStrength(strength);
        activeStrength = strength;
        requestedStrength = strength;
    }

    static ThinSssMode readMode(Properties properties, ThinSssMode fallback) {
        String mode = properties.getProperty("mode");
        if (mode != null) return ThinSssMode.valueOf(mode.strip().toUpperCase(java.util.Locale.ROOT));
        String legacy = properties.getProperty("enabled");
        if (legacy == null) return fallback;
        if (!Boolean.parseBoolean(legacy)) return ThinSssMode.OFF;
        // Preserve an explicit opt-in on Low. Medium adopts its new default.
        return fallback == ThinSssMode.SUN ? ThinSssMode.SUN : ThinSssMode.ALL;
    }

    private static ThinSssMode loadRequested(ThinSssMode fallback) {
        Path path = configPath();
        if (path == null) return ThinSssMode.OFF;
        if (!Files.isRegularFile(path)) return fallback;
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            properties.load(reader);
            return readMode(properties, fallback);
        } catch (IOException | RuntimeException failure) {
            Metallum.LOGGER.warn("Could not read thin-material SSS setting; keeping it disabled", failure);
            return ThinSssMode.OFF;
        }
    }

    private static float loadRequestedStrength() {
        Path path = configPath();
        if (path == null || !Files.isRegularFile(path)) return DEFAULT_STRENGTH;
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            properties.load(reader);
            float value = Float.parseFloat(properties.getProperty("strength", Float.toString(DEFAULT_STRENGTH)));
            return Float.isFinite(value) && value >= 0.0f && value <= MAX_STRENGTH
                    ? value : DEFAULT_STRENGTH;
        } catch (IOException | RuntimeException failure) {
            Metallum.LOGGER.warn("Could not read thin-material SSS strength; using safe default", failure);
            return DEFAULT_STRENGTH;
        }
    }

    private static void savePropertyChecked(String key, String value) throws IOException {
        Path path = configPath();
        if (path == null) return;
        Properties properties = new Properties();
        if (Files.isRegularFile(path)) {
            try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                properties.load(reader);
            } catch (IllegalArgumentException failure) {
                throw new IOException("Could not preserve existing thin-material SSS settings", failure);
            }
        }
        if ("mode".equals(key)) properties.remove("enabled");
        properties.setProperty(key, value);
        Files.createDirectories(path.getParent());
        Path temporary = Files.createTempFile(path.getParent(), "metallum-thin-sss-", ".tmp");
        try {
            try (Writer writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
                properties.store(writer, "Metallum thin-material SSS; restart required");
            }
            try {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException atomicMoveUnavailable) {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static Path configPath() {
        try {
            Path directory = FabricLoader.getInstance().getConfigDir();
            return directory == null ? null : directory.resolve(FILE_NAME);
        } catch (RuntimeException | LinkageError unavailableLoader) {
            return null;
        }
    }
}
