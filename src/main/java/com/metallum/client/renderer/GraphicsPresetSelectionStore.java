package com.metallum.client.renderer;

import com.metallum.Metallum;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/** Records the last explicitly applied tier for compatibility with existing profiles. */
final class GraphicsPresetSelectionStore {
    private static final String FILE_NAME = "metallum-graphics-quality.properties";
    private static final String PRESET_KEY = "selectedPreset";

    private static Path cachedPath;
    private static GraphicsPreset cachedPreset;
    private static boolean cached;

    private GraphicsPresetSelectionStore() {}

    static synchronized GraphicsPreset load() {
        Path path = configPath();
        if (path == null) return null;
        if (cached && path.equals(cachedPath)) return cachedPreset;
        cachedPath = path;
        cached = true;
        cachedPreset = null;
        if (!Files.isRegularFile(path)) return null;
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            properties.load(reader);
            String raw = properties.getProperty(PRESET_KEY);
            if (raw == null || raw.isBlank()) return null;
            GraphicsPreset parsed = GraphicsPreset.valueOf(raw.strip().toUpperCase(java.util.Locale.ROOT));
            if (parsed == GraphicsPreset.LOW || parsed == GraphicsPreset.MEDIUM
                    || parsed == GraphicsPreset.HIGH || parsed == GraphicsPreset.ULTRA) {
                cachedPreset = parsed;
            }
        } catch (IOException | IllegalArgumentException failure) {
            Metallum.LOGGER.warn("Could not read saved graphics quality selection; deriving it from active settings", failure);
        }
        return cachedPreset;
    }

    static synchronized void save(final GraphicsPreset preset) {
        if (preset == null || preset == GraphicsPreset.CUSTOM
                || preset == GraphicsPreset.PERFORMANCE || preset == GraphicsPreset.BALANCED) return;
        Path path = configPath();
        if (path == null) return;
        Properties properties = new Properties();
        properties.setProperty(PRESET_KEY, preset.name());
        try {
            Files.createDirectories(path.getParent());
            try (Writer writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
                properties.store(writer, "Metallum graphics quality selection");
            }
            cachedPath = path;
            cachedPreset = preset;
            cached = true;
        } catch (IOException failure) {
            cachedPath = null;
            cachedPreset = null;
            cached = false;
            Metallum.LOGGER.warn("Could not save graphics quality selection at {}", path, failure);
        }
    }

    static synchronized void resetForTesting() {
        cachedPath = null;
        cachedPreset = null;
        cached = false;
    }

    private static Path configPath() {
        try {
            Path directory = FabricLoader.getInstance().getConfigDir();
            return directory == null ? Path.of("config").resolve(FILE_NAME) : directory.resolve(FILE_NAME);
        } catch (RuntimeException unavailableLoader) {
            return Path.of("config").resolve(FILE_NAME);
        }
    }
}
