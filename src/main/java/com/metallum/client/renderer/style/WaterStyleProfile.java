package com.metallum.client.renderer.style;

import java.util.Objects;

/**
 * Immutable L8 water appearance policy for one visual style.
 *
 * <p>All optical fields are uploaded per frame through the expanded environment uniform
 * buffer, allowing unlimited styles and live real-time editing without shader recompilation.</p>
 */
public record WaterStyleProfile(
        boolean enhanced,
        boolean preservesPreReflectionAppearance,
        float waveStrength,
        float displacementStrength,
        float reflectionStrength,
        float refractionStrength,
        float reflectionBodyStrength,
        float causticStrength,
        float roughness,
        float transmission,
        float opticalDepth,
        LinearColor absorption,
        float waveScale,
        float waveSpeed,
        float skyReflectionStrength
) {
    public static final float MIN_WAVE_SCALE = 0.25f;
    public static final float MAX_WAVE_SCALE = 4.0f;
    public static final float MIN_WAVE_SPEED = 0.0f;
    public static final float MAX_WAVE_SPEED = 3.0f;

    public WaterStyleProfile {
        requireUnit(waveStrength, "waveStrength");
        requireUnit(displacementStrength, "displacementStrength");
        requireUnit(reflectionStrength, "reflectionStrength");
        requireUnit(refractionStrength, "refractionStrength");
        requireUnit(reflectionBodyStrength, "reflectionBodyStrength");
        requireUnit(causticStrength, "causticStrength");
        requireUnit(roughness, "roughness");
        requireUnit(transmission, "transmission");
        requireNonNegative(opticalDepth, "opticalDepth");
        Objects.requireNonNull(absorption, "absorption");
        requireRange(waveScale, MIN_WAVE_SCALE, MAX_WAVE_SCALE, "waveScale");
        requireRange(waveSpeed, MIN_WAVE_SPEED, MAX_WAVE_SPEED, "waveSpeed");
        requireUnit(skyReflectionStrength, "skyReflectionStrength");
        if (!enhanced && (preservesPreReflectionAppearance
                || displacementStrength != 0.0f
                || reflectionStrength != 0.0f
                || refractionStrength != 0.0f
                || reflectionBodyStrength != 0.0f
                || causticStrength != 0.0f
                || transmission != 0.0f
                || opticalDepth != 0.0f
                || skyReflectionStrength != 0.0f
                || !absorption.equals(LinearColor.BLACK))) {
            throw new IllegalArgumentException("disabled water profile must be an optical identity");
        }
    }

    /** Constructor for profiles without explicit wave timing or sky reflection settings. */
    public WaterStyleProfile(
            final boolean enhanced,
            final boolean preservesPreReflectionAppearance,
            final float waveStrength,
            final float displacementStrength,
            final float reflectionStrength,
            final float refractionStrength,
            final float reflectionBodyStrength,
            final float causticStrength,
            final float roughness,
            final float transmission,
            final float opticalDepth,
            final LinearColor absorption
    ) {
        this(
                enhanced, preservesPreReflectionAppearance, waveStrength, displacementStrength,
                reflectionStrength, refractionStrength, reflectionBodyStrength, causticStrength,
                roughness, transmission, opticalDepth, absorption, 1.0f, 1.0f,
                defaultSkyReflectionStrength(enhanced, preservesPreReflectionAppearance)
        );
    }

    /** Creates a profile without explicit wave timing or sky reflection settings. */
    public static WaterStyleProfile sanitized(
            final boolean enhanced,
            final boolean preservesPreReflectionAppearance,
            final float waveStrength,
            final float displacementStrength,
            final float reflectionStrength,
            final float refractionStrength,
            final float reflectionBodyStrength,
            final float causticStrength,
            final float roughness,
            final float transmission,
            final float opticalDepth,
            final LinearColor absorption
    ) {
        return sanitized(
                enhanced, preservesPreReflectionAppearance, waveStrength, displacementStrength,
                reflectionStrength, refractionStrength, reflectionBodyStrength, causticStrength,
                roughness, transmission, opticalDepth, absorption, 1.0f, 1.0f,
                defaultSkyReflectionStrength(enhanced, preservesPreReflectionAppearance)
        );
    }

    /** Returns a valid {@link WaterStyleProfile} enforcing the disabled-optics contract when {@code enhanced == false}. */
    public static WaterStyleProfile sanitized(
            final boolean enhanced,
            final boolean preservesPreReflectionAppearance,
            final float waveStrength,
            final float displacementStrength,
            final float reflectionStrength,
            final float refractionStrength,
            final float reflectionBodyStrength,
            final float causticStrength,
            final float roughness,
            final float transmission,
            final float opticalDepth,
            final LinearColor absorption,
            final float waveScale,
            final float waveSpeed,
            final float skyReflectionStrength
    ) {
        float safeScale = Float.isFinite(waveScale) ? Math.clamp(waveScale, MIN_WAVE_SCALE, MAX_WAVE_SCALE) : 1.0f;
        float safeSpeed = Float.isFinite(waveSpeed) ? Math.clamp(waveSpeed, MIN_WAVE_SPEED, MAX_WAVE_SPEED) : 1.0f;
        if (!enhanced) {
            return new WaterStyleProfile(
                    false,
                    false,
                    Math.clamp(waveStrength, 0.0f, 1.0f),
                    0.0f,
                    0.0f,
                    0.0f,
                    0.0f,
                    0.0f,
                    Math.clamp(roughness, 0.0f, 1.0f),
                    0.0f,
                    0.0f,
                    LinearColor.BLACK,
                    safeScale,
                    safeSpeed,
                    0.0f
            );
        }
        return new WaterStyleProfile(
                true,
                preservesPreReflectionAppearance,
                waveStrength,
                displacementStrength,
                reflectionStrength,
                refractionStrength,
                reflectionBodyStrength,
                causticStrength,
                roughness,
                transmission,
                opticalDepth,
                absorption,
                safeScale,
                safeSpeed,
                skyReflectionStrength
        );
    }

    /** Returns true when both L8 optics and surface distortion are disabled. */
    public boolean isVanillaIdentity() {
        return !this.enhanced && this.waveStrength == 0.0f;
    }

    private static float defaultSkyReflectionStrength(final boolean enhanced, final boolean preserveAppearance) {
        return enhanced && !preserveAppearance ? 0.58f : 0.0f;
    }

    /** Weight for physical Beer-Lambert shoreline optics. */
    public float shoreOpticsWeight() {
        return (this.enhanced && !this.preservesPreReflectionAppearance) ? 1.0f : 0.0f;
    }

    /** Smooth turquoise inscatter weight for high-transmission, low-absorption stylized water. */
    public float waterInscatterWeight() {
        if (!this.enhanced || this.preservesPreReflectionAppearance) {
            return 0.0f;
        }
        float transmissionFactor = Math.clamp((this.transmission - 0.40f) / 0.10f, 0.0f, 1.0f);
        float clarityFactor = 1.0f - Math.clamp((this.absorption.red() - 0.06f) / 0.08f, 0.0f, 1.0f);
        return transmissionFactor * clarityFactor;
    }

    private static void requireUnit(final float value, final String name) {
        requireFinite(value, name);
        if (value < 0.0f || value > 1.0f) {
            throw new IllegalArgumentException(name + " must be within [0.0, 1.0]");
        }
    }

    private static void requireRange(final float value, final float min, final float max, final String name) {
        requireFinite(value, name);
        if (value < min || value > max) {
            throw new IllegalArgumentException(name + " must be within [" + min + ", " + max + "]");
        }
    }

    private static void requireNonNegative(final float value, final String name) {
        requireFinite(value, name);
        if (value < 0.0f) {
            throw new IllegalArgumentException(name + " must be non-negative");
        }
    }

    private static void requireFinite(final float value, final String name) {
        if (!Float.isFinite(value)) {
            throw new IllegalArgumentException(name + " must be finite");
        }
    }
}
