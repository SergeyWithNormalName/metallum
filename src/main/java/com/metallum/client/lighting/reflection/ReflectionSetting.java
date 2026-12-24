package com.metallum.client.lighting.reflection;

/** Stable file encodings. The menu edits ray sources and material coverage independently. */
public enum ReflectionSetting {
    OFF("off", ReflectionTechnology.OFF, false),
    WATER_SSR("water_ssr", ReflectionTechnology.SSR, false),
    WATER_ONLY("water_only", ReflectionTechnology.HYBRID, false),
    ALL("all", ReflectionTechnology.HYBRID, true),
    ALL_SSR("all_ssr", ReflectionTechnology.SSR, true),
    WATER_GEOMETRY("water_geometry", ReflectionTechnology.GEOMETRY, false),
    ALL_GEOMETRY("all_geometry", ReflectionTechnology.GEOMETRY, true);

    private final String persistentName;
    private final ReflectionTechnology technology;
    private final boolean allSurfaces;

    ReflectionSetting(String persistentName, ReflectionTechnology technology, boolean allSurfaces) {
        this.persistentName = persistentName;
        this.technology = technology;
        this.allSurfaces = allSurfaces;
    }

    public static ReflectionSetting of(ReflectionTechnology technology, boolean all) {
        return switch (technology) {
            case OFF -> OFF;
            case SSR -> all ? ALL_SSR : WATER_SSR;
            case GEOMETRY -> all ? ALL_GEOMETRY : WATER_GEOMETRY;
            case HYBRID -> all ? ALL : WATER_ONLY;
        };
    }

    static ReflectionSetting parseScope(String value) {
        if (value != null) {
            String key = value.trim();
            if ("true".equalsIgnoreCase(key)) return ALL;
            for (var scope : values()) {
                if (scope != OFF && scope.persistentName.equalsIgnoreCase(key)) return scope;
            }
        }
        return WATER_ONLY;
    }

    public String persistentName() { return persistentName; }
    public ReflectionTechnology technology() { return technology; }
    public boolean allSurfaces() { return allSurfaces; }

    /** All user-selectable sources share one renderer. The old standalone paths are diagnostic only. */
    public WaterReflectionMode mode() {
        return this == OFF ? WaterReflectionMode.OFF : WaterReflectionMode.HYBRID;
    }
}
