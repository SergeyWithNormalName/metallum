package com.metallum.client.lighting.reflection;

import com.metallum.client.renderer.LightingPreset;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/** Deterministic contract and migration tests for authoritative water reflection configuration. */
public final class WaterReflectionConfigTests {
    private WaterReflectionConfigTests() {
    }

    public static void main(final String[] args) {
        testModeParsing();
        testSourceAndDetailSettings();
        testMissingConfigDefaultsToAllSurfaces();
        testLegacyVoxelMigration();
        testLegacyPlanarMigrationDefaultsToOff();
        testPersistenceRoundTrip();
        testUnreadableFilePreserved();
        testSystemPropertyOverride();
        testRestartSemantics();
        System.out.println("WaterReflectionConfigTests passed successfully.");
    }

    private static void testSourceAndDetailSettings() {
        Properties properties = new Properties();
        properties.setProperty("geometry_field_width", "192");
        for (ReflectionSetting scope : ReflectionSetting.values()) {
            if (scope == ReflectionSetting.OFF) continue;
            for (boolean enabled : new boolean[]{true, false}) {
                var selection = new WaterReflectionConfig.Settings(enabled, scope, SsrQuality.HIGH, ReflectionDistance.SHORT);
                selection.store(properties);
                require(WaterReflectionConfig.Settings.parse(properties, LightingPreset.PERFORMANCE).equals(selection),
                        "lost selection " + selection);
                require("192".equals(properties.getProperty("geometry_field_width")), "field size overwritten");
                require(ReflectionSetting.of(scope.technology(), scope.allSurfaces()) == scope, "ambiguous scope");
            }
        }
        properties.clear();
        properties.setProperty(WaterReflectionConfig.KEY_MODE, "hybrid");
        properties.setProperty(WaterReflectionConfig.KEY_SCOPE, "water_ssr");
        properties.setProperty("ssr_quality", "unknown");
        properties.setProperty("geometry_distance", "-1");
        for (LightingPreset preset : LightingPreset.values()) {
            var settings = WaterReflectionConfig.Settings.parse(properties, preset);
            require(settings.enabled() && settings.scope() == ReflectionSetting.WATER_SSR
                    && settings.distance() == ReflectionDistance.FULL && settings.quality() == SsrQuality.forPreset(preset),
                    "invalid detail changed legacy ray sources or distance");
        }
    }

    private static void testModeParsing() {
        require(WaterReflectionMode.fromString(null) == WaterReflectionMode.OFF, "null must parse to OFF");
        require(WaterReflectionMode.fromString("") == WaterReflectionMode.OFF, "empty must parse to OFF");
        require(WaterReflectionMode.fromString("unknown") == WaterReflectionMode.OFF, "unknown must parse to OFF");
        require(WaterReflectionMode.fromString("off") == WaterReflectionMode.OFF, "off must parse to OFF");
        require(WaterReflectionMode.fromString("OFF") == WaterReflectionMode.OFF, "OFF must parse to OFF");

        require(WaterReflectionMode.fromString("voxels") == WaterReflectionMode.VOXELS, "voxels must parse to VOXELS");
        require(WaterReflectionMode.fromString("voxel") == WaterReflectionMode.VOXELS, "voxel must parse to VOXELS");
        require(WaterReflectionMode.fromString("VOXELS") == WaterReflectionMode.VOXELS, "VOXELS must parse to VOXELS");

        require(WaterReflectionMode.fromString("screen_space") == WaterReflectionMode.SCREEN_SPACE,
                "screen_space must parse to SCREEN_SPACE");
        require(WaterReflectionMode.fromString("screenspace") == WaterReflectionMode.SCREEN_SPACE,
                "screenspace must parse to SCREEN_SPACE");
        require(WaterReflectionMode.fromString("ssr") == WaterReflectionMode.SCREEN_SPACE,
                "ssr must parse to SCREEN_SPACE");
    }

    private static void testMissingConfigDefaultsToAllSurfaces() {
        try {
            Path tempDir = Files.createTempDirectory("metallum-refl-test-");
            Path configPath = tempDir.resolve("metallum-reflections.properties");
            WaterReflectionMode mode = WaterReflectionConfig.load(configPath);
            require(mode == WaterReflectionMode.HYBRID,
                    "fresh config must enable the shared Hi-Z renderer");
            require(Files.readString(configPath).contains("reflection_scope=all"),
                    "Fresh Medium must start with Hybrid on all surfaces");
            Files.writeString(configPath, "water_reflection_mode=hybrid\n");
            require(WaterReflectionConfig.load(configPath) == WaterReflectionMode.HYBRID
                            && !Files.readString(configPath).contains("water_ssr"),
                    "Existing hybrid water profiles must keep geometry");
            require(Files.readString(configPath).contains("ssr_quality="),
                    "missing quality should be inferred only once");
            String disabled = "water_reflection_mode=off\nreflection_scope=all_geometry\n";
            Files.writeString(configPath, disabled);
            require(WaterReflectionConfig.load(configPath) == WaterReflectionMode.OFF
                    && disabled.equals(Files.readString(configPath)), "migration rewrote an explicit OFF");
        } catch (IOException exception) {
            throw new AssertionError("testMissingConfigDefaultsToAllSurfaces failed", exception);
        }
    }

    private static void testLegacyVoxelMigration() {
        try {
            Path tempDir = Files.createTempDirectory("metallum-refl-mig-voxel-");
            Path legacyVoxel = tempDir.resolve("metallum-vertex-reflection.properties");
            Files.writeString(legacyVoxel, "enabled=true\n");

            Path configPath = tempDir.resolve("metallum-reflections.properties");
            WaterReflectionMode mode = WaterReflectionConfig.load(configPath);
            require(mode == WaterReflectionMode.HYBRID,
                    "legacy voxel enabled=true must migrate to HYBRID");
            require(Files.isRegularFile(configPath), "migrated config must be saved");

            // Verify file content
            Properties props = new Properties();
            try (var reader = Files.newBufferedReader(configPath)) {
                props.load(reader);
            }
            require("hybrid".equals(props.getProperty("water_reflection_mode")),
                    "saved mode in properties must be 'hybrid'");
        } catch (IOException exception) {
            throw new AssertionError("testLegacyVoxelMigration failed", exception);
        }
    }

    private static void testLegacyPlanarMigrationDefaultsToOff() {
        try {
            Path tempDir = Files.createTempDirectory("metallum-refl-mig-planar-");
            Path legacyPlanar = tempDir.resolve("metallum-water-planar-reflections.properties");
            Files.writeString(legacyPlanar, "enabled=true\n");

            Path configPath = tempDir.resolve("metallum-reflections.properties");
            WaterReflectionMode mode = WaterReflectionConfig.load(configPath);
            require(mode == WaterReflectionMode.OFF,
                    "legacy planar reflection must migrate to OFF (planar deprecated)");
        } catch (IOException exception) {
            throw new AssertionError("testLegacyPlanarMigrationDefaultsToOff failed", exception);
        }
    }

    private static void testUnreadableFilePreserved() {
        try {
            Path dir = Files.createTempDirectory("metallum-refl-damaged-");
            Path path = dir.resolve(WaterReflectionConfig.FILE_NAME);
            String broken = "other=\\u000g\n";
            String off = "water_reflection_mode=off\n";
            Files.writeString(dir.resolve("metallum-vertex-reflection.properties"), "enabled=true\n");
            for (String input : new String[] { broken + off, off + broken, "", "reflection_scope=all\n" }) {
                Files.writeString(path, input);
                require(WaterReflectionConfig.load(path) == WaterReflectionMode.OFF, "damaged config enabled Hybrid");
                require(input.equals(Files.readString(path)), "migration overwrote a damaged config");
                if (input.contains(broken)) {
                    WaterReflectionConfig.save(path, WaterReflectionMode.HYBRID);
                    require(input.equals(Files.readString(path)), "save lost malformed user data");
                }
            }
            Files.delete(path);
            Files.createDirectory(path);
            require(WaterReflectionConfig.load(path) == WaterReflectionMode.OFF && Files.isDirectory(path),
                    "an invalid file type must fail closed");
        } catch (IOException exception) {
            throw new AssertionError(exception);
        }
    }

    private static void testPersistenceRoundTrip() {
        try {
            Path tempDir = Files.createTempDirectory("metallum-refl-roundtrip-");
            Path configPath = tempDir.resolve("metallum-reflections.properties");

            for (WaterReflectionMode mode : WaterReflectionMode.values()) {
                WaterReflectionConfig.save(configPath, mode);
                WaterReflectionMode loaded = WaterReflectionConfig.load(configPath);
                WaterReflectionMode expected = mode == WaterReflectionMode.OFF
                        ? WaterReflectionMode.OFF : WaterReflectionMode.HYBRID;
                require(loaded == expected, "migration failed for mode: " + mode);
                require(Files.readString(configPath).contains("water_reflection_mode=" + expected.persistentName()),
                        "migration must persist the canonical enabled choice");
            }
        } catch (IOException exception) {
            throw new AssertionError("testPersistenceRoundTrip failed", exception);
        }
    }

    private static void testSystemPropertyOverride() {
        String key = WaterReflectionConfig.PROPERTY_MODE;
        String previous = System.getProperty(key);
        try {
            System.setProperty(key, "voxels");
            require(WaterReflectionConfig.getPersistedMode() == WaterReflectionMode.VOXELS,
                    "system property override must take precedence");

            System.setProperty(key, "screen_space");
            require(WaterReflectionConfig.getPersistedMode() == WaterReflectionMode.SCREEN_SPACE,
                    "system property override must support screen_space");

            System.setProperty(key, "off");
            require(WaterReflectionConfig.getPersistedMode() == WaterReflectionMode.OFF,
                    "system property override must support off");
        } finally {
            if (previous != null) {
                System.setProperty(key, previous);
            } else {
                System.clearProperty(key);
            }
            WaterReflectionConfig.resetForTesting();
        }
    }

    private static void testRestartSemantics() {
        boolean geometryLayout = com.metallum.client.lighting.reflection.geometry.GeometryReflectionRuntime.layoutEnabled();
        boolean voxelLayout = VertexReflectionExperiment.isLayoutEnabled();
        boolean hybridLayout = com.metallum.client.lighting.reflection.geometry.GeometryReflectionRuntime.hybridLayoutEnabled();
        require(WaterReflectionMode.fromString("hybrid") == WaterReflectionMode.HYBRID, "hybrid mode must round-trip");
        for (WaterReflectionMode mode : WaterReflectionMode.values()) {
            boolean expectedRestart = geometryLayout != (mode == WaterReflectionMode.GEOMETRY)
                    || voxelLayout != (mode == WaterReflectionMode.VOXELS)
                    || hybridLayout != (mode == WaterReflectionMode.HYBRID);
            require(WaterReflectionConfig.isRestartRequiredFor(mode) == expectedRestart,
                    "restart decision must match the session's Geometry/Voxels layout for " + mode);
        }
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
