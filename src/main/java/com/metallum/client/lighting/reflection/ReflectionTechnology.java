package com.metallum.client.lighting.reflection;

/** Ray sources available on the shared Hi-Z receiver path. */
public enum ReflectionTechnology {
    OFF, SSR, GEOMETRY, HYBRID;

    public boolean usesScreenSpace() {
        return this == SSR || this == HYBRID;
    }

    public boolean usesGeometry() {
        return this == GEOMETRY || this == HYBRID;
    }
}
