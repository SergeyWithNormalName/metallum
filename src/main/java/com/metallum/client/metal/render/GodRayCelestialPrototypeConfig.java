package com.metallum.client.metal.render;

import com.metallum.Metallum;
import com.metallum.client.renderer.RendererConfig;

/** Saved preference and effective runtime toggle for celestial scattering. */
public final class GodRayCelestialPrototypeConfig {
    public static final String ENABLE_PROPERTY = "metallum.experimental.godRays.celestial";
    static final String ANISOTROPY_G_PROPERTY =
            "metallum.experimental.godRays.celestial.anisotropyG";

    private static final Boolean OVERRIDE = readOverride();

    private GodRayCelestialPrototypeConfig() {
    }

    /** The saved UI preference; intentionally independent of the JVM override. */
    public static boolean savedEnabled() {
        return RendererConfig.load().celestialGodRays();
    }

    /** An explicit valid JVM property overrides the saved preference. */
    public static boolean enabled() {
        return OVERRIDE == null ? savedEnabled() : OVERRIDE;
    }

    private static Boolean readOverride() {
        final String raw;
        try {
            raw = System.getProperty(ENABLE_PROPERTY);
        } catch (SecurityException denied) {
            Metallum.LOGGER.warn("Cannot read {}; using the saved celestial God Rays setting",
                    ENABLE_PROPERTY, denied);
            return null;
        }
        if (raw == null || raw.isBlank()) {
            return null;
        }
        if ("true".equalsIgnoreCase(raw.trim())) {
            return true;
        }
        if ("false".equalsIgnoreCase(raw.trim())) {
            return false;
        }
        Metallum.LOGGER.warn("Ignoring invalid {}; expected true or false; using the saved setting",
                ENABLE_PROPERTY);
        return null;
    }

    static float anisotropyG() {
        String raw = System.getProperty(ANISOTROPY_G_PROPERTY);
        if (raw == null || raw.isBlank()) {
            return 0.15f;
        }
        final float value;
        try {
            value = Float.parseFloat(raw);
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException(ANISOTROPY_G_PROPERTY + " must be a finite number", exception);
        }
        if (!Float.isFinite(value) || value < -0.85f || value > 0.85f) {
            throw new IllegalArgumentException(ANISOTROPY_G_PROPERTY + " must be in [-0.85, 0.85]");
        }
        return value;
    }
}
