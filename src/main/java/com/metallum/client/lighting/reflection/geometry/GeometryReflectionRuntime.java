package com.metallum.client.lighting.reflection.geometry;

import com.metallum.client.lighting.reflection.ReflectionTechnology;
import com.metallum.client.lighting.reflection.WaterReflectionConfig;
import com.metallum.client.lighting.reflection.WaterReflectionMode;
import com.mojang.blaze3d.systems.RenderSystem;

/** Startup shader layout admission; a live mode change cannot add unbound SSBOs. */
public final class GeometryReflectionRuntime {
    private static final boolean LAYOUT = WaterReflectionConfig.getPersistedMode() == WaterReflectionMode.GEOMETRY;
    private static final boolean HYBRID_LAYOUT = WaterReflectionConfig.getPersistedMode() == WaterReflectionMode.HYBRID;
    // Capture depends on the source layout, independently of the receiver materials.
    private static final boolean SCREEN_ONLY = HYBRID_LAYOUT
            && WaterReflectionConfig.getTechnology() == ReflectionTechnology.SSR;
    private static final boolean LEGACY_COMPUTE_OPT_IN = Boolean.getBoolean("metallum.reflection.water.computeHiZ");
    private static final ProfileMode PROFILE = parseProfile(System.getProperty("metallum.geometryReflection.profile", "full"));
    private static final boolean PAGED_TERRAIN = releasedOption("pagedTerrain");
    private static final boolean DETACHED_TERRAIN = Boolean.getBoolean("metallum.geometryReflection.detachedTerrain");
    private static final boolean CELL_LOOKUP = releasedOption("cellLookup");
    private static final ThreadLocal<Boolean> METAL_STARTUP = new ThreadLocal<>();

    private GeometryReflectionRuntime() {}

    /** The proven production profile is the default. Preserve explicit true/false overrides. */
    public static boolean releasedOption(String name) {
        return Boolean.parseBoolean(System.getProperty("metallum.geometryReflection." + name, "true"));
    }

    /** Only the native Metal backend enters this scope before RenderSystem installs its device. */
    public static MetalStartup beginMetalStartup() {
        return new MetalStartup();
    }

    public static final class MetalStartup implements AutoCloseable {
        private final boolean nested = Boolean.TRUE.equals(METAL_STARTUP.get());

        private MetalStartup() {
            if (!nested) METAL_STARTUP.set(true);
        }

        @Override public void close() {
            if (!nested) METAL_STARTUP.remove();
        }
    }
    public enum ProfileMode { OFF, FULL, SIMPLIFIED }

    /** Full-detail expanded field by default; experimental profiles require a startup override. */
    public static ProfileMode profileMode() { return PROFILE; }
    private static ProfileMode parseProfile(String value) {
        if (value == null) return ProfileMode.OFF;
        return switch (value.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "full" -> ProfileMode.FULL;
            case "simplified" -> ProfileMode.SIMPLIFIED;
            default -> ProfileMode.OFF;
        };
    }
    public static boolean layoutEnabled() {
        if (!LAYOUT) return false;
        var device = RenderSystem.tryGetDevice();
        return device == null || "Metal".equals(device.getDeviceInfo().backendName());
    }
    public static boolean pagedTerrainEnabled() {
        if (!PAGED_TERRAIN || !LAYOUT || !GeometryReflectionDynamicModels.active()) return false;
        var device = RenderSystem.tryGetDevice();
        return device == null ? Boolean.TRUE.equals(METAL_STARTUP.get()) : "Metal".equals(device.getDeviceInfo().backendName());
    }
    public static boolean hybridLayoutEnabled() { return HYBRID_LAYOUT; }

    public static boolean screenOnlyLayout() { return SCREEN_ONLY; }

    /** A pending restart cannot supply world pages that were never captured. */
    public static ReflectionTechnology traceTechnology() {
        if (!hybridRequested()) return ReflectionTechnology.OFF;
        if (!HYBRID_LAYOUT) return ReflectionTechnology.HYBRID; // Legacy compute override.
        return SCREEN_ONLY ? ReflectionTechnology.SSR : WaterReflectionConfig.getTechnology();
    }

    public static boolean receiverCensusEnabled() { return HYBRID_LAYOUT || LEGACY_COMPUTE_OPT_IN; }

    public static boolean hybridRequested() {
        WaterReflectionMode mode = WaterReflectionConfig.getActiveMode();
        return mode == WaterReflectionMode.HYBRID
                || (LEGACY_COMPUTE_OPT_IN && mode == WaterReflectionMode.SCREEN_SPACE);
    }

    public static boolean computeSourcesActive() {
        // Match the startup generation request, not a transient frame or a pending menu change.
        if (SCREEN_ONLY || !hybridRequested()
                || !com.metallum.client.lighting.AdvancedLightingRuntime.isRequested()) return false;
        var device = RenderSystem.tryGetDevice();
        return device != null && "Metal".equals(device.getDeviceInfo().backendName());
    }

    public static boolean sourceActive() { return active() || computeSourcesActive(); }
    public static boolean pagedSourcesEnabled() { return pagedTerrainEnabled() || computeSourcesActive(); }
    public static boolean cellLookupEnabled() { return CELL_LOOKUP && pagedTerrainEnabled(); }
    public static boolean detachedTerrainEnabled() { return DETACHED_TERRAIN && pagedTerrainEnabled(); }
    public static boolean active() { return layoutEnabled()
            && WaterReflectionConfig.getActiveMode() == WaterReflectionMode.GEOMETRY; }
}
