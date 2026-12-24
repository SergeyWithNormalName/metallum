package com.metallum.client.lighting.reflection;

/** Maximum travel along a world ray, independent of the size of the resident field. */
public enum ReflectionDistance {
    SHORT(32), MEDIUM(64), FULL(96);

    private final int blocks;

    ReflectionDistance(int blocks) {
        this.blocks = blocks;
    }

    public int blocks() {
        return blocks;
    }

    static ReflectionDistance parse(String value) {
        if ("32".equals(value)) return SHORT;
        if ("64".equals(value)) return MEDIUM;
        return FULL;
    }
}
