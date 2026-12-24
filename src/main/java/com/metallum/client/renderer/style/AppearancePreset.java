package com.metallum.client.renderer.style;

import com.metallum.client.material.labpbr.ThinSssConfig;

import java.util.Objects;

/** User-owned artistic values only; never contains renderer or quality budgets. */
public record AppearancePreset(
        String name, VisualStyle style, float hdrStrength, float bloomStrength, float godRayIntensity,
        StyleCustomization customization, float thinSssStrength
) {
    public static final int MAX_NAME_LENGTH = 40;

    public AppearancePreset {
        name = Objects.requireNonNull(name, "name").strip();
        if (name.isEmpty() || name.length() > MAX_NAME_LENGTH
                || name.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Preset name must contain 1–40 printable characters");
        }
        Objects.requireNonNull(style, "style");
        Objects.requireNonNull(customization, "customization");
        requireRange(hdrStrength, 2.0f);
        requireRange(bloomStrength, 1.0f);
        requireRange(godRayIntensity, 1.0f);
        requireRange(thinSssStrength, ThinSssConfig.MAX_STRENGTH);
    }

    /** Existing schema-2 callers keep the safe default SSS strength. */
    public AppearancePreset(final String name, final VisualStyle style, final float hdrStrength,
                            final float bloomStrength, final float godRayIntensity,
                            final StyleCustomization customization) {
        this(name, style, hdrStrength, bloomStrength, godRayIntensity, customization,
                ThinSssConfig.DEFAULT_STRENGTH);
    }

    /** Schema-1 callers retain each built-in style's exact artistic defaults. */
    public AppearancePreset(final String name, final VisualStyle style, final float hdrStrength,
                            final float bloomStrength, final float godRayIntensity) {
        this(name, style, hdrStrength, bloomStrength, godRayIntensity, StyleCustomization.defaults(style),
                ThinSssConfig.DEFAULT_STRENGTH);
    }

    public AppearancePreset withName(final String newName) {
        return new AppearancePreset(newName, style, hdrStrength, bloomStrength, godRayIntensity,
                customization, thinSssStrength);
    }

    private static void requireRange(final float value, final float maximum) {
        if (!Float.isFinite(value) || value < 0.0f || value > maximum) {
            throw new IllegalArgumentException("Appearance value outside supported range");
        }
    }
}
