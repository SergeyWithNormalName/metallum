package com.metallum.client.lighting.reflection;

import com.metallum.Metallum;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionRuntime;
import com.metallum.client.metal.render.PlanarReflectionConfig;
import com.metallum.client.renderer.LightingPreset;
import com.metallum.client.renderer.RendererConfig;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.nio.file.Path;
import java.util.Properties;

/** Publishes a complete reflection selection only after its atomic save. Explicit startup overrides still select legacy paths for diagnostics. */
public final class WaterReflectionConfig {
    public static final String FILE_NAME = "metallum-reflections.properties";
    public static final String KEY_MODE = "water_reflection_mode";
    public static final String KEY_SCOPE = "reflection_scope";
    public static final String PROPERTY_MODE = "metallum.water_reflection_mode";
    public static final String PROPERTY_SCOPE = "metallum.reflection_scope";

    private static final String LEGACY_VOXEL_FILE = "metallum-vertex-reflection.properties";
    private static final String LEGACY_PLANAR_FILE = "metallum-water-planar-reflections.properties";

    private static final String KEY_QUALITY = "ssr_quality";
    private static final String KEY_DISTANCE = "geometry_distance";
    private static volatile Settings persisted;

    // OFF retains the previous source and coverage for the next enable.
    record Settings(boolean enabled, ReflectionSetting scope, SsrQuality quality, ReflectionDistance distance) {
        WaterReflectionMode mode() {
            return enabled ? WaterReflectionMode.HYBRID : WaterReflectionMode.OFF;
        }

        static Settings parse(Properties properties, LightingPreset preset) {
            WaterReflectionMode mode = WaterReflectionMode.fromString(properties.getProperty(KEY_MODE));
            return new Settings(mode != WaterReflectionMode.OFF,
                    ReflectionSetting.parseScope(properties.getProperty(KEY_SCOPE)),
                    SsrQuality.parse(properties.getProperty(KEY_QUALITY), preset),
                    ReflectionDistance.parse(properties.getProperty(KEY_DISTANCE)));
        }

        void store(Properties properties) {
            properties.setProperty(KEY_MODE, mode().persistentName());
            properties.setProperty(KEY_SCOPE, scope.persistentName());
            properties.setProperty(KEY_QUALITY, quality.name().toLowerCase(java.util.Locale.ROOT));
            properties.setProperty(KEY_DISTANCE, Integer.toString(distance.blocks()));
        }
    }

    private WaterReflectionConfig() {}

    private static Settings settings() {
        Settings snapshot = persisted;
        if (snapshot != null) return snapshot;
        synchronized (WaterReflectionConfig.class) {
            if (persisted == null) persisted = read(path());
            return persisted;
        }
    }

    public static WaterReflectionMode getPersistedMode() {
        String forced = System.getProperty(PROPERTY_MODE);
        return forced != null && !forced.isBlank() ? WaterReflectionMode.fromString(forced) : settings().mode();
    }

    private static ReflectionSetting scope() {
        String forced = System.getProperty(PROPERTY_SCOPE);
        return forced != null && !forced.isBlank() ? ReflectionSetting.parseScope(forced) : settings().scope();
    }

    public static boolean isPersistedAllSurfaces() {
        return scope().allSurfaces();
    }

    public static boolean areAllSurfacesReflected() {
        return getActiveMode() != WaterReflectionMode.OFF && isPersistedAllSurfaces();
    }

    public static ReflectionSetting getReflectionSetting() {
        return getPersistedMode() == WaterReflectionMode.OFF ? ReflectionSetting.OFF : scope();
    }

    public static ReflectionTechnology getTechnology() {
        return getReflectionSetting().technology();
    }

    public static SsrQuality getSsrQuality() {
        return settings().quality();
    }

    public static ReflectionDistance getDistance() {
        return settings().distance();
    }

    /**
     * Resolves the mode active in the current rendering session.
     *
     * <p>If {@link WaterReflectionMode#VOXELS} is persisted but the current JVM booted
     * without the required vertex layout admission, this returns {@link WaterReflectionMode#OFF}
     * to protect the active world against carrier/layout conflicts until restart.</p>
     */
    public static WaterReflectionMode getActiveMode() {
        WaterReflectionMode persisted = getPersistedMode();
        if (persisted == WaterReflectionMode.VOXELS) {
            return VertexReflectionExperiment.isLayoutEnabled()
                    ? WaterReflectionMode.VOXELS
                    : WaterReflectionMode.OFF;
        }
        if (persisted == WaterReflectionMode.GEOMETRY && !GeometryReflectionRuntime.layoutEnabled())
            return WaterReflectionMode.OFF;
        if (persisted == WaterReflectionMode.HYBRID && !GeometryReflectionRuntime.hybridLayoutEnabled())
            return WaterReflectionMode.OFF;
        return persisted;
    }

    public static boolean isVoxelActive() {
        return getActiveMode() == WaterReflectionMode.VOXELS;
    }

    public static boolean isScreenSpaceActive() {
        WaterReflectionMode mode = getActiveMode();
        return mode == WaterReflectionMode.HYBRID
                ? GeometryReflectionRuntime.traceTechnology().usesScreenSpace() : mode.usesScreenSpace();
    }

    public static boolean isOff() {
        return getActiveMode() == WaterReflectionMode.OFF;
    }

    /**
     * Checks if switching to {@code targetMode} requires a full game restart from
     * the perspective of the current active session's vertex layout.
     */
    public static boolean isRestartRequiredFor(final WaterReflectionMode targetMode) {
        boolean geometryLayout = GeometryReflectionRuntime.layoutEnabled();
        if (geometryLayout != (targetMode == WaterReflectionMode.GEOMETRY)) return true;
        if (GeometryReflectionRuntime.hybridLayoutEnabled() != (targetMode == WaterReflectionMode.HYBRID)) return true;
        boolean sessionLayoutEnabled = VertexReflectionExperiment.isLayoutEnabled();
        if (!sessionLayoutEnabled && targetMode == WaterReflectionMode.VOXELS) {
            return true;
        }
        if (sessionLayoutEnabled && targetMode != WaterReflectionMode.VOXELS) {
            return true;
        }
        return false;
    }

    public static boolean isRestartRequiredFor(final ReflectionSetting target) {
        ReflectionSetting resolved = target == null ? ReflectionSetting.OFF : target;
        return isRestartRequiredFor(resolved.mode())
                || (resolved.mode() == WaterReflectionMode.HYBRID
                && GeometryReflectionRuntime.screenOnlyLayout() != (resolved.technology() == ReflectionTechnology.SSR));
    }

    public static void setTechnology(ReflectionTechnology technology) {
        setReflectionSetting(ReflectionSetting.of(technology, isPersistedAllSurfaces()));
    }

    public static void setAllSurfaces(boolean all) {
        setReflectionSetting(ReflectionSetting.of(getTechnology(), all));
    }

    public static synchronized void setSsrQuality(SsrQuality quality) {
        Settings old = settings();
        commit(new Settings(old.enabled, old.scope, quality, old.distance));
    }

    public static synchronized void setDistance(ReflectionDistance distance) {
        Settings old = settings();
        commit(new Settings(old.enabled, old.scope, old.quality, distance));
    }

    public static void applyPreset(ReflectionSetting setting, LightingPreset preset) {
        select(setting, SsrQuality.forPreset(preset), ReflectionDistance.FULL);
    }

    public static void setReflectionSetting(ReflectionSetting setting) {
        Settings old = settings();
        select(setting, old.quality, old.distance);
    }

    private static void select(ReflectionSetting setting, SsrQuality quality, ReflectionDistance distance) {
        // Resolve the startup layout before changing any settings it depends on.
        GeometryReflectionRuntime.hybridLayoutEnabled();
        boolean enabled = setting != null && setting != ReflectionSetting.OFF;
        if (!commit(new Settings(enabled, enabled ? setting : settings().scope, quality, distance))) return;
        VertexReflectionExperimentConfig.setEnabled(false);
        PlanarReflectionConfig.setEnabled(false);
        if (GeometryReflectionRuntime.layoutEnabled() && !GeometryReflectionRuntime.active())
            com.metallum.client.lighting.reflection.geometry.GeometryReflectionScene.global().suspend();
    }

    private static synchronized boolean commit(Settings next) {
        Path config = path();
        Properties properties = readSettings(config);
        if (properties == null) return false;
        next.store(properties);
        if (!writeSettings(config, properties)) return false;
        persisted = next;
        return true;
    }

    public static void setMode(WaterReflectionMode mode) {
        setTechnology(mode == null ? ReflectionTechnology.OFF : switch (mode) {
            case OFF -> ReflectionTechnology.OFF;
            case GEOMETRY -> ReflectionTechnology.GEOMETRY;
            case SCREEN_SPACE -> ReflectionTechnology.SSR;
            case HYBRID, VOXELS -> ReflectionTechnology.HYBRID;
        });
    }

    static WaterReflectionMode load(Path configPath) {
        return read(configPath).mode();
    }

    private static Settings read(Path configPath) {
        LightingPreset preset = RendererConfig.load().lightingPreset();
        if (Files.notExists(configPath, LinkOption.NOFOLLOW_LINKS)) {
            ReflectionSetting migrated = migrateLegacySettings(configPath.getParent());
            boolean enabled = migrated != ReflectionSetting.OFF;
            Settings defaults = new Settings(enabled, enabled ? migrated : ReflectionSetting.WATER_ONLY,
                    SsrQuality.forPreset(preset), ReflectionDistance.FULL);
            Properties initial = new Properties();
            defaults.store(initial);
            writeSettings(configPath, initial);
            return defaults;
        }
        // Never replace a damaged file with defaults or silently enable an explicit OFF.
        Properties properties = readSettings(configPath);
        if (properties == null) return Settings.parse(new Properties(), preset);
        Settings loaded = Settings.parse(properties, preset);
        WaterReflectionMode previous = WaterReflectionMode.fromString(properties.getProperty(KEY_MODE));
        // Freeze the inferred SSR tier once. Later edits to lighting alone must
        // not change reflection quality on the next launch.
        if (loaded.enabled() && (previous != loaded.mode() || !properties.containsKey(KEY_QUALITY))) {
            properties.setProperty(KEY_MODE, loaded.mode().persistentName());
            properties.putIfAbsent(KEY_QUALITY, loaded.quality().name().toLowerCase(java.util.Locale.ROOT));
            writeSettings(configPath, properties);
        }
        return loaded;
    }

    private static ReflectionSetting migrateLegacySettings(final Path configDir) {
        if (configDir != null) {
            Path legacyVoxelPath = configDir.resolve(LEGACY_VOXEL_FILE);
            if (Files.isRegularFile(legacyVoxelPath)) {
                Properties properties = new Properties();
                try (Reader reader = Files.newBufferedReader(legacyVoxelPath, StandardCharsets.UTF_8)) {
                    properties.load(reader);
                    if (Boolean.parseBoolean(properties.getProperty("enabled", "false"))) {
                        Metallum.LOGGER.info("Migrated legacy voxel reflection setting: HYBRID");
                        return ReflectionSetting.WATER_ONLY;
                    }
                } catch (IOException | IllegalArgumentException malformed) {
                    Metallum.LOGGER.warn("Cannot read legacy reflection settings in {}", configDir, malformed);
                    return ReflectionSetting.OFF;
                }
            }

            Path legacyPlanarPath = configDir.resolve(LEGACY_PLANAR_FILE);
            if (Files.isRegularFile(legacyPlanarPath)) {
                Properties properties = new Properties();
                try (Reader reader = Files.newBufferedReader(legacyPlanarPath, StandardCharsets.UTF_8)) {
                    properties.load(reader);
                    if (Boolean.parseBoolean(properties.getProperty("enabled", "false"))) {
                        Metallum.LOGGER.info("Legacy planar reflection detected; planar is deprecated, migrating to OFF");
                        return ReflectionSetting.OFF;
                    }
                } catch (IOException | IllegalArgumentException malformed) {
                    Metallum.LOGGER.warn("Cannot read legacy reflection settings in {}", configDir, malformed);
                    return ReflectionSetting.OFF;
                }
            }
        }
        // Fresh profiles use Medium’s full hybrid reflections. An explicit saved OFF is handled above.
        return ReflectionSetting.ALL;
    }

    public static final int DEFAULT_FIELD_WIDTH = 128;

    public static synchronized int getFieldWidth() {
        Properties properties = readSettings(path());
        if (properties == null) return DEFAULT_FIELD_WIDTH;
        String value = properties.getProperty("geometry_field_width");
        if ("64".equals(value)) return 64;
        if ("192".equals(value)) return 192;
        if ("256".equals(value)) return 256;
        return DEFAULT_FIELD_WIDTH;
    }

    public static synchronized void setFieldWidth(final int width) {
        if (width < 64 || width > 256 || width % 64 != 0) {
            throw new IllegalArgumentException("Invalid Geometry reflection field width: " + width);
        }
        Path config = path();
        // Preserve the active reflection mode, including on a fresh profile.
        WaterReflectionMode mode = getPersistedMode();
        Properties properties = readSettings(config);
        if (properties == null) return;
        properties.putIfAbsent(KEY_MODE, mode.persistentName());
        properties.setProperty("geometry_field_width", Integer.toString(width));
        writeSettings(config, properties);
    }

    private static Properties readSettings(final Path config) {
        Properties properties = new Properties();
        if (!Files.notExists(config, LinkOption.NOFOLLOW_LINKS)) {
            try (Reader reader = Files.newBufferedReader(config, StandardCharsets.UTF_8)) {
                properties.load(reader);
            } catch (IOException | IllegalArgumentException exception) {
                Metallum.LOGGER.warn("Preserving unreadable reflection config at {}", config, exception);
                return null;
            }
        }
        return properties;
    }

    static void save(final Path configPath, final WaterReflectionMode mode) {
        Properties properties = readSettings(configPath);
        if (properties == null) return;
        properties.setProperty(KEY_MODE, mode.persistentName());
        properties.putIfAbsent(KEY_SCOPE, ReflectionSetting.WATER_ONLY.persistentName());
        writeSettings(configPath, properties);
    }

    private static boolean writeSettings(final Path configPath, final Properties properties) {
        Path temporary = null;
        try {
            Path destination = Files.isSymbolicLink(configPath) ? configPath.toRealPath() : configPath.toAbsolutePath();
            Files.createDirectories(destination.getParent());
            temporary = Files.createTempFile(destination.getParent(), FILE_NAME, ".tmp");
            try (Writer writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
                properties.store(writer, "MacLuma reflection renderer and ray sources");
            }
            try {
                Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException exception) {
            Metallum.LOGGER.warn("Failed to save water reflection config at {}", configPath, exception);
            return false;
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException failure) {
                    Metallum.LOGGER.warn("Could not remove temporary settings at {}", temporary, failure);
                }
            }
        }
    }

    static Path path() {
        try {
            return FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
        } catch (RuntimeException uninitialized) {
            return Path.of("config").resolve(FILE_NAME);
        }
    }

    public static void resetForTesting() {
        synchronized (WaterReflectionConfig.class) {
            persisted = null;
        }
    }
}
