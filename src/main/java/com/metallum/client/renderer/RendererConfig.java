package com.metallum.client.renderer;

import com.metallum.Metallum;
import com.metallum.client.renderer.interpolation.FrameRateMode;
import com.metallum.client.renderer.interpolation.FrameRateModeSettings;
import com.metallum.client.renderer.style.VisualStyle;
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

/** Advanced-lighting user policy; material, HDR, Visual Style and Spatial selection remain independent. */
public record RendererConfig(
        boolean improvedLighting,
        LightingPreset lightingPreset,
        boolean frameInterpolation,
        boolean voxelDebugChecksum,
        VisualStyle visualStyle,
        GlobalIlluminationMode globalIllumination,
        boolean celestialGodRays,
        boolean dynamicShadows,
        boolean heatHaze
) {
    public static final int SCHEMA_VERSION = 6;
    private static final String FILE_NAME = "metallum-renderer.properties";

    /** Disk-load provenance: defaults are safe for an interactive client but invalidate a benchmark. */
    public enum LoadDisposition {
        CURRENT,
        CREATED_DEFAULTS,
        MIGRATED_V1,
        MIGRATED_V2,
        MIGRATED_V3,
        MIGRATED_V4,
        MIGRATED_V5,
        FALLBACK_IO,
        FALLBACK_UNKNOWN_SCHEMA,
        FALLBACK_MALFORMED
    }

    public record LoadStatus(String parsedSchema, boolean defaultsUsed, LoadDisposition disposition) {
        public LoadStatus {
            parsedSchema = parsedSchema == null || parsedSchema.isBlank() ? "missing" : parsedSchema.strip();
            if (disposition == null) {
                throw new NullPointerException("disposition");
            }
        }
    }

    private record LoadResult(RendererConfig config, LoadStatus status) {
    }

    private static volatile LoadStatus lastLoadStatus = new LoadStatus(
            "not-loaded", true, LoadDisposition.FALLBACK_IO
    );

    public RendererConfig {
        if (lightingPreset == null) {
            throw new NullPointerException("lightingPreset");
        }
        if (visualStyle == null) {
            throw new NullPointerException("visualStyle");
        }
        if (globalIllumination == null) {
            throw new NullPointerException("globalIllumination");
        }
    }

    public RendererConfig(
            final boolean improvedLighting, final LightingPreset lightingPreset, final boolean frameInterpolation,
            final boolean voxelDebugChecksum, final VisualStyle visualStyle,
            final GlobalIlluminationMode globalIllumination, final boolean celestialGodRays
    ) {
        this(improvedLighting, lightingPreset, frameInterpolation, voxelDebugChecksum,
                visualStyle, globalIllumination, celestialGodRays, lightingPreset != LightingPreset.PERFORMANCE);
    }

    public RendererConfig(
            final boolean improvedLighting, final LightingPreset lightingPreset, final boolean frameInterpolation,
            final boolean voxelDebugChecksum, final VisualStyle visualStyle,
            final GlobalIlluminationMode globalIllumination, final boolean celestialGodRays,
            final boolean dynamicShadows
    ) {
        this(improvedLighting, lightingPreset, frameInterpolation, voxelDebugChecksum, visualStyle,
                globalIllumination, celestialGodRays, dynamicShadows, HeatHazeConfig.defaultFor(lightingPreset));
    }

    private static volatile RendererConfig activeConfig;
    private static volatile Path freshStartupDirectory;

    public static RendererConfig defaults() {
        return new RendererConfig(
                false, LightingPreset.BALANCED, false, false,
                VisualStyle.VANILLA, GlobalIlluminationMode.OFF, false
        );
    }

    private static RendererConfig freshProfileDefaults() {
        return GraphicsPreset.MEDIUM.quality().configure(defaults().withVisualStyle(VisualStyle.REALISM));
    }

    public static RendererConfig load() {
        RendererConfig cached = activeConfig;
        if (cached != null) {
            return cached;
        }
        try {
            Path configDirectory = FabricLoader.getInstance().getConfigDir();
            if (configDirectory != null) {
                if (configDirectory.equals(freshStartupDirectory)
                        || FrameRateModeSettings.isFreshProfile(configDirectory)) {
                    RendererConfig initial = freshProfileDefaults();
                    if (initial.save(configDirectory.resolve(FILE_NAME))) {
                        GraphicsPresetSelectionStore.save(GraphicsPreset.MEDIUM);
                        FrameRateModeSettings.setMode(FrameRateMode.BALANCE);
                    }
                    freshStartupDirectory = null;
                    lastLoadStatus = new LoadStatus("missing", true, LoadDisposition.CREATED_DEFAULTS);
                    activeConfig = initial;
                    return initial;
                }
                RendererConfig loaded = load(configDirectory.resolve(FILE_NAME));
                activeConfig = loaded;
                return loaded;
            }
        } catch (RuntimeException | LinkageError ignored) {
        }
        RendererConfig def = defaults();
        activeConfig = def;
        return def;
    }

    public static void resetForTesting() {
        activeConfig = null;
        freshStartupDirectory = null;
    }

    /**
     * Reads the persistent policy for the early mixin gate without creating, migrating or
     * rewriting the file and without changing benchmark load provenance.
     */
    public static RendererConfig loadForStartupGate() {
        // Plain JVM contract tests load renderer classes without a Fabric game directory.
        // Some Fabric Loader versions fail inside getConfigDir() before they can return null,
        // so the complete lookup must remain behind this fail-closed boundary. A real client
        // startup supplies the directory before mixin selection.
        try {
            Path configDirectory = FabricLoader.getInstance().getConfigDir();
            if (configDirectory == null) return defaults();
            if (configDirectory.equals(freshStartupDirectory)
                    || FrameRateModeSettings.isFreshProfile(configDirectory)) {
                freshStartupDirectory = configDirectory;
                return freshProfileDefaults();
            }
            return loadForStartupGate(configDirectory.resolve(FILE_NAME));
        } catch (RuntimeException | LinkageError unavailableLoader) {
            return defaults();
        }
    }

    static RendererConfig loadForStartupGate(final Path path) {
        if (!Files.isRegularFile(path)) {
            return defaults();
        }
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            properties.load(reader);
            return from(properties);
        } catch (IOException | IllegalArgumentException exception) {
            Metallum.LOGGER.warn(
                    "Failed to read {} for the startup mixin gate; keeping global illumination off",
                    path,
                    exception
            );
            return defaults();
        }
    }

    static RendererConfig load(final Path path) {
        LoadResult loaded = loadWithStatus(path);
        lastLoadStatus = loaded.status();
        return loaded.config();
    }

    /** Last file provenance consumed by startup/benchmark admission. */
    public static LoadStatus lastLoadStatus() {
        return lastLoadStatus;
    }

    static LoadResult loadWithStatus(final Path path) {
        if (!Files.isRegularFile(path)) {
            RendererConfig defaults = defaults();
            defaults.save(path);
            return loaded(defaults, "missing", true, LoadDisposition.CREATED_DEFAULTS);
        }

        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            properties.load(reader);
        } catch (IOException | IllegalArgumentException exception) {
            Metallum.LOGGER.warn(
                    "Failed to read {}, using fail-closed renderer defaults without rewriting it",
                    path,
                    exception
            );
            return loaded(defaults(), "unreadable", true, LoadDisposition.FALLBACK_IO);
        }

        String rawVersion = properties.getProperty("schemaVersion");
        if (rawVersion == null) {
            RendererConfig migrated = parseV1(properties);
            if (migrated == null) {
                Metallum.LOGGER.warn(
                        "Malformed v1 renderer config at {}; using defaults without rewriting it",
                        path
                );
                return loaded(defaults(), "missing", true, LoadDisposition.FALLBACK_MALFORMED);
            }
            if (migrated.save(path)) {
                Metallum.LOGGER.info(
                        "Migrated renderer config {} from schema 1 to schema {}; Advanced lighting is Off, style is Vanilla",
                        path,
                        SCHEMA_VERSION
                );
            }
            return loaded(migrated, "1", false, LoadDisposition.MIGRATED_V1);
        }
        String normalizedVersion = rawVersion.strip();
        if ("2".equals(normalizedVersion)) {
            RendererConfig migrated = parseV2(properties);
            if (migrated == null) {
                Metallum.LOGGER.warn(
                        "Malformed renderer config schema 2 at {}; using defaults without rewriting it",
                        path
                );
                return loaded(defaults(), normalizedVersion, true, LoadDisposition.FALLBACK_MALFORMED);
            }
            if (migrated.save(path)) {
                Metallum.LOGGER.info(
                        "Migrated renderer config {} from schema 2 to {}; L5 GPU checksum is Off, style is Vanilla",
                        path,
                        SCHEMA_VERSION
                );
            }
            return loaded(migrated, "2", false, LoadDisposition.MIGRATED_V2);
        }
        if ("3".equals(normalizedVersion)) {
            RendererConfig migrated = parseV3(properties);
            if (migrated == null) {
                Metallum.LOGGER.warn(
                        "Malformed renderer config schema 3 at {}; using defaults without rewriting it",
                        path
                );
                return loaded(defaults(), normalizedVersion, true, LoadDisposition.FALLBACK_MALFORMED);
            }
            if (migrated.save(path)) {
                Metallum.LOGGER.info(
                        "Migrated renderer config {} from schema 3 to {}; style is Vanilla",
                        path,
                        SCHEMA_VERSION
                );
            }
            return loaded(migrated, "3", false, LoadDisposition.MIGRATED_V3);
        }
        if ("4".equals(normalizedVersion)) {
            RendererConfig migrated = parseV4(properties);
            if (migrated == null) {
                Metallum.LOGGER.warn(
                        "Malformed renderer config schema 4 at {}; using defaults without rewriting it",
                        path
                );
                return loaded(defaults(), normalizedVersion, true, LoadDisposition.FALLBACK_MALFORMED);
            }
            if (migrated.save(path)) {
                Metallum.LOGGER.info(
                        "Migrated renderer config {} from schema 4 to {}; global illumination is Off",
                        path,
                        SCHEMA_VERSION
                );
            }
            return loaded(migrated, "4", false, LoadDisposition.MIGRATED_V4);
        }
        if ("5".equals(normalizedVersion)) {
            RendererConfig migrated = parseV5(properties);
            if (migrated == null) {
                Metallum.LOGGER.warn(
                        "Malformed renderer config schema 5 at {}; using defaults without rewriting it",
                        path
                );
                return loaded(defaults(), normalizedVersion, true, LoadDisposition.FALLBACK_MALFORMED);
            }
            if (migrated.save(path)) {
                Metallum.LOGGER.info(
                        "Migrated renderer config {} from schema 5 to {}; celestial God Rays default to Off",
                        path,
                        SCHEMA_VERSION
                );
            }
            return loaded(migrated, "5", false, LoadDisposition.MIGRATED_V5);
        }
        if (!Integer.toString(SCHEMA_VERSION).equals(normalizedVersion)) {
            Metallum.LOGGER.warn(
                    "Unknown renderer config schema '{}' at {}; using defaults without rewriting it",
                    rawVersion,
                    path
            );
            return loaded(defaults(), normalizedVersion, true, LoadDisposition.FALLBACK_UNKNOWN_SCHEMA);
        }
        RendererConfig parsed = parseV6(properties);
        if (parsed == null) {
            Metallum.LOGGER.warn(
                    "Malformed renderer config schema {} at {}; using defaults without rewriting it",
                    SCHEMA_VERSION,
                    path
            );
            return loaded(defaults(), normalizedVersion, true, LoadDisposition.FALLBACK_MALFORMED);
        }
        return loaded(parsed, normalizedVersion, false, LoadDisposition.CURRENT);
    }

    private static LoadResult loaded(
            final RendererConfig config,
            final String parsedSchema,
            final boolean defaultsUsed,
            final LoadDisposition disposition
    ) {
        return new LoadResult(config, new LoadStatus(parsedSchema, defaultsUsed, disposition));
    }

    public RendererConfig withImprovedLighting(final boolean enabled) {
        return new RendererConfig(
                enabled, this.lightingPreset, this.frameInterpolation, this.voxelDebugChecksum,
                this.visualStyle, this.globalIllumination, this.celestialGodRays, this.dynamicShadows, this.heatHaze
        );
    }

    public RendererConfig withLightingPreset(final LightingPreset preset) {
        return new RendererConfig(
                this.improvedLighting, preset, this.frameInterpolation, this.voxelDebugChecksum,
                this.visualStyle,
                this.globalIllumination,
                this.celestialGodRays, this.dynamicShadows, this.heatHaze
        );
    }

    public RendererConfig withFrameInterpolation(final boolean enabled) {
        return new RendererConfig(
                this.improvedLighting, this.lightingPreset, enabled, this.voxelDebugChecksum,
                this.visualStyle, this.globalIllumination, this.celestialGodRays, this.dynamicShadows, this.heatHaze
        );
    }

    public RendererConfig withVoxelDebugChecksum(final boolean enabled) {
        return new RendererConfig(
                this.improvedLighting, this.lightingPreset, this.frameInterpolation, enabled,
                this.visualStyle, this.globalIllumination, this.celestialGodRays, this.dynamicShadows, this.heatHaze
        );
    }

    public RendererConfig withVisualStyle(final VisualStyle style) {
        return new RendererConfig(
                this.improvedLighting, this.lightingPreset, this.frameInterpolation,
                this.voxelDebugChecksum, style, this.globalIllumination, this.celestialGodRays, this.dynamicShadows, this.heatHaze
        );
    }

    public RendererConfig withGlobalIllumination(final GlobalIlluminationMode mode) {
        return new RendererConfig(
                this.improvedLighting, this.lightingPreset, this.frameInterpolation,
                this.voxelDebugChecksum, this.visualStyle, mode, this.celestialGodRays, this.dynamicShadows, this.heatHaze
        );
    }

    public RendererConfig withCelestialGodRays(final boolean enabled) {
        return new RendererConfig(
                this.improvedLighting, this.lightingPreset, this.frameInterpolation,
                this.voxelDebugChecksum, this.visualStyle, this.globalIllumination, enabled, this.dynamicShadows, this.heatHaze
        );
    }

    public RendererConfig withDynamicShadows(final boolean enabled) {
        return new RendererConfig(
                this.improvedLighting, this.lightingPreset, this.frameInterpolation, this.voxelDebugChecksum,
                this.visualStyle, this.globalIllumination, this.celestialGodRays, enabled, this.heatHaze
        );
    }

    public RendererConfig withHeatHaze(final boolean enabled) {
        return new RendererConfig(
                this.improvedLighting, this.lightingPreset, this.frameInterpolation, this.voxelDebugChecksum,
                this.visualStyle, this.globalIllumination, this.celestialGodRays, this.dynamicShadows, enabled
        );
    }

    public static boolean frameInterpolationDiagnosticsEnabled() {
        return Boolean.getBoolean("metallum.frameInterpolation.experimental");
    }

    public void save() {
        Path directory;
        try {
            directory = FabricLoader.getInstance().getConfigDir();
        } catch (RuntimeException | LinkageError unavailable) {
            directory = null;
        }
        if (directory == null) {
            // Standalone settings tests have no Fabric game directory.
            activeConfig = persistedConfig();
            return;
        }
        try {
            saveChecked(directory);
        } catch (IOException failure) {
            Metallum.LOGGER.warn("Renderer settings were not applied", failure);
        }
    }

    private RendererConfig persistedConfig() {
        return frameInterpolation && !frameInterpolationDiagnosticsEnabled()
                ? withFrameInterpolation(false) : this;
    }

    /** Publish the cache only after the settings file has been replaced successfully. */
    public void saveChecked(final Path configDirectory) throws IOException {
        RendererConfig persisted = persistedConfig();
        if (!persisted.save(configDirectory.resolve(FILE_NAME))) {
            throw new IOException("Could not save " + configDirectory.resolve(FILE_NAME));
        }
        activeConfig = persisted;
    }

    boolean save(final Path path) {
        Properties properties = readExistingProperties(path);
        if (properties == null) return false;
        properties.remove("denseLightOptimization");
        properties.remove("distantLightGrouping");
        properties.putAll(toProperties(this));
        return writeProperties(path, properties, "Metallum renderer settings (schema 6)");
    }

    static RendererConfig from(final Properties properties) {
        String version = properties.getProperty("schemaVersion");
        RendererConfig parsed = version == null
                ? parseV1(properties)
                : switch (version.strip()) {
                    case "2" -> parseV2(properties);
                    case "3" -> parseV3(properties);
                    case "4" -> parseV4(properties);
                    case "5" -> parseV5(properties);
                    case "6" -> parseV6(properties);
                    default -> null;
                };
        return parsed != null ? parsed : defaults();
    }

    private static RendererConfig parseV1(final Properties properties) {
        Boolean oldLighting = strictBoolean(properties, "improvedLighting", false);
        Boolean interpolation = strictBoolean(properties, "frameInterpolation", false);
        LightingPreset preset = strictPreset(properties, "lightingPreset", LightingPreset.BALANCED);
        if (oldLighting == null || interpolation == null || preset == null) {
            return null;
        }
        return new RendererConfig(
                false, preset, interpolation && frameInterpolationDiagnosticsEnabled(), false,
                VisualStyle.VANILLA, GlobalIlluminationMode.OFF, false
        );
    }

    private static RendererConfig parseV2(final Properties properties) {
        Boolean advanced = strictBoolean(properties, "improvedLighting", false);
        Boolean interpolation = strictBoolean(properties, "frameInterpolation", false);
        LightingPreset preset = strictPreset(properties, "lightingPreset", LightingPreset.BALANCED);
        if (advanced == null || interpolation == null || preset == null) {
            return null;
        }
        return new RendererConfig(
                advanced, preset, interpolation && frameInterpolationDiagnosticsEnabled(), false,
                VisualStyle.VANILLA, GlobalIlluminationMode.OFF, false
        );
    }

    private static RendererConfig parseV3(final Properties properties) {
        Boolean advanced = strictBoolean(properties, "improvedLighting", false);
        Boolean interpolation = strictBoolean(properties, "frameInterpolation", false);
        Boolean voxelChecksum = strictBoolean(properties, "voxelDebugChecksum", false);
        LightingPreset preset = strictPreset(properties, "lightingPreset", LightingPreset.BALANCED);
        if (advanced == null || interpolation == null || voxelChecksum == null || preset == null) {
            return null;
        }
        return new RendererConfig(
                advanced, preset, interpolation && frameInterpolationDiagnosticsEnabled(), voxelChecksum,
                VisualStyle.VANILLA, GlobalIlluminationMode.OFF, false
        );
    }

    private static RendererConfig parseV4(final Properties properties) {
        Boolean advanced = strictBoolean(properties, "improvedLighting", false);
        Boolean interpolation = strictBoolean(properties, "frameInterpolation", false);
        Boolean voxelChecksum = strictBoolean(properties, "voxelDebugChecksum", false);
        LightingPreset preset = strictPreset(properties, "lightingPreset", LightingPreset.BALANCED);
        VisualStyle style = strictStyle(properties, "visualStyle", VisualStyle.VANILLA);
        if (advanced == null || interpolation == null || voxelChecksum == null || preset == null || style == null) {
            return null;
        }
        return new RendererConfig(
                advanced, preset, interpolation && frameInterpolationDiagnosticsEnabled(), voxelChecksum,
                style, GlobalIlluminationMode.OFF, false
        );
    }

    private static RendererConfig parseV5(final Properties properties) {
        RendererConfig base = parseV4(properties);
        GlobalIlluminationMode gi = strictGlobalIlluminationMode(
                properties, "globalIllumination", GlobalIlluminationMode.OFF
        );
        if (base == null || gi == null) {
            return null;
        }
        return new RendererConfig(
                base.improvedLighting, base.lightingPreset, base.frameInterpolation,
                base.voxelDebugChecksum, base.visualStyle, gi, false
        );
    }

    private static RendererConfig parseV6(final Properties properties) {
        RendererConfig base = parseV5(properties);
        if (base == null) {
            return null;
        }
        Boolean celestialGodRays = strictBoolean(properties, "celestialGodRays", false);
        Boolean dynamicShadows = strictBoolean(properties, "dynamicShadows", base.dynamicShadows());
        Boolean heatHaze = strictBoolean(properties, "heatHaze", base.heatHaze());
        if (celestialGodRays == null || dynamicShadows == null || heatHaze == null) {
            return null;
        }
        return new RendererConfig(
                base.improvedLighting, base.lightingPreset, base.frameInterpolation,
                base.voxelDebugChecksum, base.visualStyle, base.globalIllumination, celestialGodRays, dynamicShadows, heatHaze
        );
    }

    private static Boolean strictBoolean(
            final Properties properties,
            final String key,
            final boolean defaultValue
    ) {
        String value = properties.getProperty(key);
        if (value == null) {
            return defaultValue;
        }
        return switch (value.strip().toLowerCase(Locale.ROOT)) {
            case "true" -> true;
            case "false" -> false;
            default -> null;
        };
    }

    private static LightingPreset strictPreset(
            final Properties properties,
            final String key,
            final LightingPreset defaultValue
    ) {
        String value = properties.getProperty(key);
        if (value == null) {
            return defaultValue;
        }
        try {
            return LightingPreset.valueOf(value.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private static VisualStyle strictStyle(
            final Properties properties,
            final String key,
            final VisualStyle defaultValue
    ) {
        String value = properties.getProperty(key);
        if (value == null) {
            return defaultValue;
        }
        try {
            return VisualStyle.valueOf(value.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private static GlobalIlluminationMode strictGlobalIlluminationMode(
            final Properties properties,
            final String key,
            final GlobalIlluminationMode defaultValue
    ) {
        String value = properties.getProperty(key);
        if (value == null) {
            return defaultValue;
        }
        try {
            return GlobalIlluminationMode.valueOf(value.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private static Properties toProperties(final RendererConfig config) {
        Properties properties = new Properties();
        properties.setProperty("schemaVersion", Integer.toString(SCHEMA_VERSION));
        properties.setProperty("improvedLighting", Boolean.toString(config.improvedLighting));
        properties.setProperty(
                "lightingPreset",
                config.lightingPreset.name().toLowerCase(Locale.ROOT)
        );
        properties.setProperty("frameInterpolation", Boolean.toString(config.frameInterpolation && frameInterpolationDiagnosticsEnabled()));
        properties.setProperty("voxelDebugChecksum", Boolean.toString(config.voxelDebugChecksum));
        properties.setProperty("visualStyle", config.visualStyle.persistentName());
        properties.setProperty("globalIllumination", config.globalIllumination.persistentName());
        properties.setProperty("celestialGodRays", Boolean.toString(config.celestialGodRays));
        properties.setProperty("dynamicShadows", Boolean.toString(config.dynamicShadows));
        properties.setProperty("heatHaze", Boolean.toString(config.heatHaze));
        return properties;
    }

    /** Preserve renderer settings owned by other subsystems when this record is updated. */
    private static Properties readExistingProperties(final Path path) {
        Properties properties = new Properties();
        if (!Files.isRegularFile(path)) {
            return properties;
        }
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            properties.load(reader);
        } catch (IOException | IllegalArgumentException exception) {
            Metallum.LOGGER.warn("Could not read renderer settings at {}; preserving existing file", path, exception);
            return null;
        }
        return properties;
    }

    private static boolean writeProperties(
            final Path path,
            final Properties properties,
            final String comment
    ) {
        Path temporary = null;
        try {
            Path parent = path.toAbsolutePath().getParent();
            Files.createDirectories(parent);
            temporary = Files.createTempFile(parent, path.getFileName().toString(), ".tmp");
            try (Writer writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
                properties.store(writer, comment);
            }
            Files.move(
                    temporary,
                    path,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
            );
            return true;
        } catch (IOException exception) {
            Metallum.LOGGER.warn("Failed to atomically write renderer config at {}", path, exception);
            return false;
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException ignored) {
                    // Best effort cleanup; the write failure was already logged.
                }
            }
        }
    }
}
