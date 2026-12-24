package com.metallum.client.renderer.style;

/** Normalized artistic controls for the existing Minecraft cloud layer. */
public record CloudStyleProfile(float thickness, float softness, float rim) {
    public static final CloudStyleProfile IDENTITY = new CloudStyleProfile(0.0f, 0.0f, 0.0f);

    public CloudStyleProfile {
        requireUnit(thickness, "thickness");
        requireUnit(softness, "softness");
        requireUnit(rim, "rim");
    }

    public boolean active() {
        return thickness > 0.0f || softness > 0.0f || rim > 0.0f;
    }

    private static void requireUnit(final float value, final String name) {
        if (!Float.isFinite(value) || value < 0.0f || value > 1.0f) {
            throw new IllegalArgumentException("Cloud " + name + " must be finite and within [0, 1]");
        }
    }
}
