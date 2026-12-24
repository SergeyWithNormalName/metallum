package com.metallum.client.lighting.water;

import com.metallum.Metallum;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * User-configurable strength setting for underwater water caustics.
 * Defaults to 50% for soft, aesthetic underwater caustics without harsh glare.
 */
public final class WaterCausticsConfig {
    public static final String CAUSTIC_STRENGTH_PROPERTY = "metallum.waterCaustics.strength";
    public static final float DEFAULT_STRENGTH = 0.50f;
    private static final String FILE_NAME = "metallum-water-caustics.properties";
    private static final String STRENGTH_KEY = "causticStrength";

    private static volatile Float cachedStrength;

    private WaterCausticsConfig() { }

    public static float getStrength() {
        Float override = propertyOverride();
        if (override != null) {
            return override;
        }
        Float val = cachedStrength;
        if (val != null) {
            return val;
        }
        synchronized (WaterCausticsConfig.class) {
            if (cachedStrength == null) {
                try {
                    cachedStrength = load(path());
                } catch (Throwable e) {
                    cachedStrength = DEFAULT_STRENGTH;
                }
            }
            return cachedStrength;
        }
    }

    public static int getStrengthPercent() {
        return Math.round(getStrength() * 100.0f);
    }

    public static void setStrengthPercent(final int percent) {
        setStrength(Math.clamp(percent / 100.0f, 0.0f, 1.0f));
    }

    public static void setStrength(final float value) {
        float clamped = Math.clamp(value, 0.0f, 1.0f);
        synchronized (WaterCausticsConfig.class) {
            cachedStrength = clamped;
            try {
                save(path(), clamped);
            } catch (Throwable e) {
                // Ignore during test execution
            }
        }
    }

    private static Float propertyOverride() {
        String val = System.getProperty(CAUSTIC_STRENGTH_PROPERTY);
        if (val == null) {
            return null;
        }
        try {
            return Math.clamp(Float.parseFloat(val.trim()), 0.0f, 1.0f);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Path path() {
        return FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
    }

    static float load(final Path path) {
        if (!Files.isRegularFile(path)) {
            return DEFAULT_STRENGTH;
        }
        Properties props = new Properties();
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            props.load(reader);
            String val = props.getProperty(STRENGTH_KEY);
            if (val != null) {
                return Math.clamp(Float.parseFloat(val.trim()), 0.0f, 1.0f);
            }
        } catch (Exception e) {
            Metallum.LOGGER.warn("Failed to load caustics config from {}", path, e);
        }
        return DEFAULT_STRENGTH;
    }

    private static void save(final Path path, final float value) {
        Properties props = new Properties();
        props.setProperty(STRENGTH_KEY, Float.toString(value));
        try (Writer writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
            props.store(writer, "Metallum Water Caustics Configuration");
        } catch (IOException e) {
            Metallum.LOGGER.warn("Failed to save caustics config to {}", path, e);
        }
    }

    public static void resetForTests() {
        synchronized (WaterCausticsConfig.class) {
            cachedStrength = null;
        }
    }
}
