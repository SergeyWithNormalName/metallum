package com.metallum.client.metal.render;

import com.metallum.Metallum;
import com.metallum.client.renderer.LightingPreset;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Properties;

/** Saved runtime toggle for the static-source L5 local scattering option. */
public final class GodRayLocalPrototypeConfig {
    private static final String FILE_NAME = "metallum-local-god-rays.properties";
    private static volatile Boolean savedPreference = loadSavedPreference();

    private GodRayLocalPrototypeConfig() {
    }

    public static boolean savedEnabled() {
        return !Boolean.FALSE.equals(savedPreference);
    }

    /** Old profiles without a local preference inherit the default of their lighting budget. */
    public static boolean requestedFor(final LightingPreset preset) {
        Boolean preference = savedPreference;
        return preference == null ? preset == LightingPreset.ULTRA : preference;
    }

    public static synchronized void setSavedEnabled(final boolean enabled) {
        if (Objects.equals(savedPreference, enabled)) {
            return;
        }
        save(enabled);
        savedPreference = enabled;
    }

    /** Use the cached static-source path when the local-ray option is explicitly enabled. */
    static boolean batchSourcesEnabled() {
        return savedEnabled();
    }


    private static Boolean loadSavedPreference() {
        Path path = configPath();
        if (!Files.isRegularFile(path)) {
            return null;
        }
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            properties.load(reader);
            String enabled = properties.getProperty("enabled");
            return enabled == null ? null : Boolean.parseBoolean(enabled);
        } catch (IOException | RuntimeException failure) {
            Metallum.LOGGER.warn("Could not read local God-Rays setting; using the lighting budget default", failure);
            return null;
        }
    }

    private static void save(final boolean enabled) {
        Path path = configPath();
        Properties properties = new Properties();
        if (Files.isRegularFile(path)) {
            try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                properties.load(reader);
            } catch (IOException failure) {
                Metallum.LOGGER.warn("Could not preserve local God-Rays settings at {}", path, failure);
            }
        }
        properties.setProperty("enabled", Boolean.toString(enabled));
        try {
            Files.createDirectories(path.getParent());
            try (Writer writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
                properties.store(writer, "Metallum local God Rays");
            }
        } catch (IOException failure) {
            Metallum.LOGGER.warn("Could not save local God-Rays setting at {}", path, failure);
        }
    }

    private static Path configPath() {
        try {
            return FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
        } catch (RuntimeException | LinkageError unavailableLoader) {
            return Path.of("config").resolve(FILE_NAME);
        }
    }
}
