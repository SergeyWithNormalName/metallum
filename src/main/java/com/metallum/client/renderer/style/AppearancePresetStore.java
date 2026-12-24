package com.metallum.client.renderer.style;

import com.metallum.client.material.labpbr.ThinSssConfig;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;

/** Bounded, versioned storage accessed only from settings UI, never from the render loop. */
public final class AppearancePresetStore {
    public static final String FILE_NAME = "metallum-appearance-presets.properties";
    public static final int SLOT_COUNT = 3;
    private static final long MAX_FILE_BYTES = 64 * 1024;
    private final Path path;

    public AppearancePresetStore(final Path path) {
        this.path = Objects.requireNonNull(path, "path");
    }

    /** A malformed slot is unavailable; other valid slots remain usable. */
    public Optional<AppearancePreset> load(final int slot) throws IOException {
        String prefix = prefix(slot);
        Properties properties = read();
        return parse(properties, prefix);
    }

    /** The applied custom look is independent of the three named library slots. */
    public Optional<AppearancePreset> loadActive() throws IOException {
        return parse(read(), "active.");
    }

    public void save(final int slot, final AppearancePreset preset) throws IOException {
        String prefix = prefix(slot);
        Objects.requireNonNull(preset, "preset");
        Properties properties = read();
        writePreset(properties, prefix, preset);
        write(properties);
    }

    public void saveActive(final AppearancePreset preset) throws IOException {
        Properties properties = read();
        writePreset(properties, "active.", Objects.requireNonNull(preset, "preset"));
        properties.setProperty("godRayIntensity", Float.toString(preset.godRayIntensity()));
        write(properties);
    }

    void saveBuiltInSelection(final float godRayIntensity) throws IOException {
        Properties properties = read();
        properties.keySet().removeIf(key -> key.toString().startsWith("active."));
        properties.setProperty("godRayIntensity", Float.toString(godRayIntensity));
        write(properties);
    }

    public Optional<Float> loadGodRayIntensity() throws IOException {
        String value = read().getProperty("godRayIntensity");
        if (value == null) {
            return Optional.empty();
        }
        try {
            float intensity = Float.parseFloat(value);
            if (Float.isFinite(intensity) && intensity >= 0 && intensity <= 1) {
                return Optional.of(intensity);
            }
        } catch (NumberFormatException invalid) {
            // Preserve malformed values until an explicit user edit.
        }
        return Optional.empty();
    }

    public void saveGodRayIntensity(final float intensity) throws IOException {
        if (!Float.isFinite(intensity) || intensity < 0 || intensity > 1) {
            throw new IllegalArgumentException("God-ray intensity outside supported range");
        }
        Properties properties = read();
        properties.setProperty("godRayIntensity", Float.toString(intensity));
        write(properties);
    }

    /** Choosing a different built-in style clears just the applied override, not saved looks. */
    public void clearActive() throws IOException {
        if (!Files.exists(path)) {
            return;
        }
        Properties properties = read();
        properties.keySet().removeIf(key -> key.toString().startsWith("active."));
        write(properties);
    }

    public boolean rename(final int slot, final String name) throws IOException {
        String prefix = prefix(slot);
        Properties properties = read();
        Optional<AppearancePreset> preset = parse(properties, prefix);
        if (preset.isEmpty()) {
            return false;
        }
        properties.setProperty(prefix + "name", preset.get().withName(name).name());
        write(properties);
        return true;
    }

    public void delete(final int slot) throws IOException {
        String prefix = prefix(slot);
        if (!Files.exists(path)) {
            return;
        }
        Properties properties = read();
        properties.keySet().removeIf(key -> key.toString().startsWith(prefix));
        write(properties);
    }

    private static Optional<AppearancePreset> parse(final Properties properties, final String prefix) {
        try {
            VisualStyle style = VisualStyle.valueOf(required(properties, prefix + "style").strip().toUpperCase(Locale.ROOT));
            // Old slots have no override fields. A partial schema-2 override is damaged, never defaulted silently.
            String marker = properties.getProperty(prefix + "customized");
            boolean hasOverride = properties.containsKey(prefix + "sunsetWarmth")
                    || properties.containsKey(prefix + "fogStart") || properties.containsKey(prefix + "nightCoolness");
            if ((marker != null && !marker.equals("true")) || (marker == null && hasOverride)) {
                throw new IllegalArgumentException("Incomplete custom appearance");
            }
            StyleCustomization customization = "1".equals(properties.getProperty("schemaVersion"))
                    || properties.getProperty(prefix + "customized") == null
                    ? StyleCustomization.defaults(style)
                    : new StyleCustomization(
                            Float.parseFloat(required(properties, prefix + "sunsetWarmth")),
                            Float.parseFloat(required(properties, prefix + "fogStart")),
                            Float.parseFloat(required(properties, prefix + "nightCoolness")));
            String savedSssStrength = properties.getProperty(prefix + "thinSssStrength");
            // Legacy schema-1/2 entries keep inheriting the global request after schema upgrade.
            boolean inheritsGlobalSssStrength = "global".equals(
                    properties.getProperty(prefix + "thinSssStrengthSource"));
            if ("3".equals(properties.getProperty("schemaVersion"))
                    && savedSssStrength == null && !inheritsGlobalSssStrength) {
                throw new IllegalArgumentException("Missing schema-3 SSS strength");
            }
            float thinSssStrength = Float.parseFloat(savedSssStrength == null
                    ? Float.toString(ThinSssConfig.requestedStrength()) : savedSssStrength);
            return Optional.of(new AppearancePreset(required(properties, prefix + "name"), style,
                    Float.parseFloat(required(properties, prefix + "hdrStrength")),
                    Float.parseFloat(required(properties, prefix + "bloomStrength")),
                    Float.parseFloat(required(properties, prefix + "godRayIntensity")), customization,
                    thinSssStrength));
        } catch (IllegalArgumentException invalidSlot) {
            return Optional.empty();
        }
    }

    private static void writePreset(final Properties properties, final String prefix, final AppearancePreset preset) {
        properties.remove(prefix + "thinSssStrengthSource");
        properties.setProperty(prefix + "name", preset.name());
        properties.setProperty(prefix + "style", preset.style().persistentName());
        properties.setProperty(prefix + "hdrStrength", Float.toString(preset.hdrStrength()));
        properties.setProperty(prefix + "bloomStrength", Float.toString(preset.bloomStrength()));
        properties.setProperty(prefix + "godRayIntensity", Float.toString(preset.godRayIntensity()));
        properties.setProperty(prefix + "customized", "true");
        properties.setProperty(prefix + "sunsetWarmth", Float.toString(preset.customization().sunsetWarmth()));
        properties.setProperty(prefix + "fogStart", Float.toString(preset.customization().fogStart()));
        properties.setProperty(prefix + "nightCoolness", Float.toString(preset.customization().nightCoolness()));
        properties.setProperty(prefix + "thinSssStrength", Float.toString(preset.thinSssStrength()));
    }

    private void write(final Properties properties) throws IOException {
        if (!"3".equals(properties.getProperty("schemaVersion"))) {
            markLegacyGlobalSssInheritance(properties, "slot.", SLOT_COUNT);
            markLegacyGlobalSssInheritance(properties, "active.", 1);
        }
        properties.setProperty("schemaVersion", "3");
        Path parent = path.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        Path temporary = Files.createTempFile(parent, "metallum-appearance-presets-", ".tmp");
        try {
            try (Writer writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
                properties.store(writer, "Metallum named appearance presets (schema 3)");
            }
            if (Files.size(temporary) > MAX_FILE_BYTES) {
                throw new IOException("Appearance preset file would exceed supported size");
            }
            try {
                Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** Preserve the old inherit-current-strength behavior when the shared file upgrades. */
    private static void markLegacyGlobalSssInheritance(
            final Properties properties,
            final String prefix,
            final int count
    ) {
        for (int index = 1; index <= count; index++) {
            String entryPrefix = prefix.equals("active.") ? prefix : prefix + index + ".";
            if (properties.containsKey(entryPrefix + "thinSssStrength")
                    || properties.containsKey(entryPrefix + "thinSssStrengthSource")) continue;
            if (parse(properties, entryPrefix).isPresent()) {
                properties.setProperty(entryPrefix + "thinSssStrengthSource", "global");
            }
        }
    }

    private Properties read() throws IOException {
        Properties properties = new Properties();
        if (!Files.exists(path)) {
            return properties;
        }
        if (!Files.isRegularFile(path) || Files.size(path) > MAX_FILE_BYTES) {
            throw new IOException("Invalid or oversized appearance preset file");
        }
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            properties.load(reader);
        } catch (IllegalArgumentException malformed) {
            throw new IOException("Unreadable appearance preset file", malformed);
        }
        if (!"1".equals(properties.getProperty("schemaVersion"))
                && !"2".equals(properties.getProperty("schemaVersion"))
                && !"3".equals(properties.getProperty("schemaVersion"))) {
            throw new IOException("Unsupported appearance preset schema; preserving file");
        }
        return properties;
    }

    private static String required(final Properties properties, final String key) {
        String value = properties.getProperty(key);
        if (value == null) {
            throw new IllegalArgumentException("Missing appearance value");
        }
        return value;
    }

    private static String prefix(final int slot) {
        if (slot < 1 || slot > SLOT_COUNT) {
            throw new IllegalArgumentException("Invalid appearance slot");
        }
        return "slot." + slot + ".";
    }
}
