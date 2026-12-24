package com.metallum.client.lighting;

/** Source parameters before a stable id and registry generation are assigned. */
public record LightTemplate(
        LightSourceKind kind,
        double x,
        double y,
        double z,
        float radius,
        float red,
        float green,
        float blue,
        float intensity,
        int priority,
        boolean denseCellEligible,
        EmitterShape emitterShape
) {
    /** Shape codes occupy bits 3 and 5–7 of the existing light metadata word.
     * Keep the cube bit exclusive so older shaders can ignore compact sources. */
    public enum EmitterShape {
        NONE(0), CUBE(8), TORCH(32), EAST(64), WEST(96), SOUTH(128), NORTH(160), LANTERN(192);

        public final int flags;

        EmitterShape(int flags) {
            this.flags = flags;
        }
    }

    public boolean fullCubeEmitter() {
        return emitterShape == EmitterShape.CUBE;
    }

    public LightTemplate(LightSourceKind kind, double x, double y, double z, float radius,
            float red, float green, float blue, float intensity, int priority,
            boolean denseCellEligible, boolean fullCubeEmitter) {
        this(kind, x, y, z, radius, red, green, blue, intensity, priority, denseCellEligible,
                fullCubeEmitter ? EmitterShape.CUBE : EmitterShape.NONE);
    }

    public LightTemplate(
            final LightSourceKind kind, final double x, final double y, final double z,
            final float radius, final float red, final float green, final float blue,
            final float intensity, final int priority, final boolean denseCellEligible
    ) {
        this(kind, x, y, z, radius, red, green, blue, intensity, priority, denseCellEligible, false);
    }
    public LightTemplate(
            final LightSourceKind kind,
            final double x,
            final double y,
            final double z,
            final float radius,
            final float red,
            final float green,
            final float blue,
            final float intensity,
            final int priority
    ) {
        this(kind, x, y, z, radius, red, green, blue, intensity, priority, false, false);
    }

    public LightTemplate {
        java.util.Objects.requireNonNull(emitterShape);
        if (kind == null) {
            throw new NullPointerException("kind");
        }
        requireFinite(x, "x");
        requireFinite(y, "y");
        requireFinite(z, "z");
        requirePositiveFinite(radius, "radius");
        requireNonNegativeFinite(red, "red");
        requireNonNegativeFinite(green, "green");
        requireNonNegativeFinite(blue, "blue");
        requirePositiveFinite(intensity, "intensity");
        if (red == 0.0F && green == 0.0F && blue == 0.0F) {
            throw new IllegalArgumentException("A light cannot have a black linear color");
        }
    }

    public AdvancedLight materialize(final long stableId, final long generation) {
        return new AdvancedLight(
                stableId,
                generation,
                this.kind,
                this.x,
                this.y,
                this.z,
                this.radius,
                this.red,
                this.green,
                this.blue,
                this.intensity,
                this.priority,
                this.denseCellEligible,
                this.emitterShape
        );
    }

    private static void requireFinite(final double value, final String name) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException(name + " must be finite");
        }
    }

    private static void requirePositiveFinite(final float value, final String name) {
        if (!Float.isFinite(value) || value <= 0.0F) {
            throw new IllegalArgumentException(name + " must be finite and positive");
        }
    }

    private static void requireNonNegativeFinite(final float value, final String name) {
        if (!Float.isFinite(value) || value < 0.0F) {
            throw new IllegalArgumentException(name + " must be finite and non-negative");
        }
    }
}
