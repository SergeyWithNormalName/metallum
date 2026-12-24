package com.metallum.client.lighting.reflection;

import java.util.Locale;

/** Startup pipeline family. The shared HYBRID pipeline selects ray sources via ReflectionTechnology. */
public enum WaterReflectionMode {
    OFF("off"),
    VOXELS("voxels"),
    SCREEN_SPACE("screen_space"),
    HYBRID("hybrid"),
    GEOMETRY("geometry");

    private final String persistentName;

    WaterReflectionMode(final String persistentName) {
        this.persistentName = persistentName;
    }

    public String persistentName() {
        return this.persistentName;
    }

    public boolean usesScreenSpace() {
        return this == SCREEN_SPACE || this == HYBRID;
    }

    public static WaterReflectionMode fromString(final String raw) {
        if (raw == null) {
            return OFF;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "voxels", "voxel" -> VOXELS;
            case "geometry", "triangles" -> GEOMETRY;
            case "screen_space", "screenspace", "ssr" -> SCREEN_SPACE;
            case "hybrid" -> HYBRID;
            default -> OFF;
        };
    }
}
