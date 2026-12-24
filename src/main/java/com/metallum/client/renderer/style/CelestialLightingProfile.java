package com.metallum.client.renderer.style;

import java.util.Objects;

/**
 * Immutable celestial lighting policy defining style-specific sun, moon, and transition curves.
 */
public record CelestialLightingProfile(
        LinearColor normalSunColor,
        LinearColor horizonSunColor,
        float sunTransitionMinAltitude,
        float sunTransitionMaxAltitude,
        float sunIntensityScale,
        LinearColor moonColor,
        float moonIntensityScale,
        float moonPhaseFloor,
        float moonPhaseResponse,
        LinearColor daySkyTint,
        LinearColor sunsetSkyTint,
        LinearColor nightSkyTint,
        float skyIntensityScale,
        LinearColor dayAmbientTint,
        LinearColor nightAmbientTint,
        float ambientIntensityScale,
        float sunPathRotation
) {
    public static final float MIN_SUN_PATH_ROTATION = -90.0f;
    public static final float MAX_SUN_PATH_ROTATION = 90.0f;

    public CelestialLightingProfile {
        Objects.requireNonNull(normalSunColor, "normalSunColor");
        Objects.requireNonNull(horizonSunColor, "horizonSunColor");
        requireFinite(sunTransitionMinAltitude, "sunTransitionMinAltitude");
        requireFinite(sunTransitionMaxAltitude, "sunTransitionMaxAltitude");
        if (sunTransitionMinAltitude < 0.0f) {
            throw new IllegalArgumentException("sunTransitionMinAltitude must be non-negative");
        }
        if (sunTransitionMaxAltitude < sunTransitionMinAltitude) {
            throw new IllegalArgumentException("sunTransitionMaxAltitude must be >= sunTransitionMinAltitude");
        }
        requireNonNegative(sunIntensityScale, "sunIntensityScale");
        Objects.requireNonNull(moonColor, "moonColor");
        requireNonNegative(moonIntensityScale, "moonIntensityScale");
        requireUnitRange(moonPhaseFloor, "moonPhaseFloor");
        requireNonNegative(moonPhaseResponse, "moonPhaseResponse");
        Objects.requireNonNull(daySkyTint, "daySkyTint");
        Objects.requireNonNull(sunsetSkyTint, "sunsetSkyTint");
        Objects.requireNonNull(nightSkyTint, "nightSkyTint");
        requireNonNegative(skyIntensityScale, "skyIntensityScale");
        Objects.requireNonNull(dayAmbientTint, "dayAmbientTint");
        Objects.requireNonNull(nightAmbientTint, "nightAmbientTint");
        requireNonNegative(ambientIntensityScale, "ambientIntensityScale");
        requireFinite(sunPathRotation, "sunPathRotation");
        if (sunPathRotation < MIN_SUN_PATH_ROTATION || sunPathRotation > MAX_SUN_PATH_ROTATION) {
            throw new IllegalArgumentException("sunPathRotation must be within [-90.0, 90.0]");
        }
    }

    /**
     * Backward-compatible 16-parameter constructor defaulting {@code sunPathRotation} to {@code 0.0}.
     */
    public CelestialLightingProfile(
            final LinearColor normalSunColor,
            final LinearColor horizonSunColor,
            final float sunTransitionMinAltitude,
            final float sunTransitionMaxAltitude,
            final float sunIntensityScale,
            final LinearColor moonColor,
            final float moonIntensityScale,
            final float moonPhaseFloor,
            final float moonPhaseResponse,
            final LinearColor daySkyTint,
            final LinearColor sunsetSkyTint,
            final LinearColor nightSkyTint,
            final float skyIntensityScale,
            final LinearColor dayAmbientTint,
            final LinearColor nightAmbientTint,
            final float ambientIntensityScale
    ) {
        this(
                normalSunColor,
                horizonSunColor,
                sunTransitionMinAltitude,
                sunTransitionMaxAltitude,
                sunIntensityScale,
                moonColor,
                moonIntensityScale,
                moonPhaseFloor,
                moonPhaseResponse,
                daySkyTint,
                sunsetSkyTint,
                nightSkyTint,
                skyIntensityScale,
                dayAmbientTint,
                nightAmbientTint,
                ambientIntensityScale,
                0.0f
        );
    }

    /**
     * Backward-compatible 9-parameter constructor defaulting sky and ambient modulations to identity.
     */
    public CelestialLightingProfile(
            final LinearColor normalSunColor,
            final LinearColor horizonSunColor,
            final float sunTransitionMinAltitude,
            final float sunTransitionMaxAltitude,
            final float sunIntensityScale,
            final LinearColor moonColor,
            final float moonIntensityScale,
            final float moonPhaseFloor,
            final float moonPhaseResponse
    ) {
        this(
                normalSunColor,
                horizonSunColor,
                sunTransitionMinAltitude,
                sunTransitionMaxAltitude,
                sunIntensityScale,
                moonColor,
                moonIntensityScale,
                moonPhaseFloor,
                moonPhaseResponse,
                LinearColor.WHITE,
                LinearColor.WHITE,
                LinearColor.WHITE,
                1.0f,
                LinearColor.WHITE,
                LinearColor.WHITE,
                1.0f,
                0.0f
        );
    }

    public CelestialLightingProfile withSunPathRotation(final float rotationDeg) {
        float clamped = Float.isFinite(rotationDeg)
                ? Math.clamp(rotationDeg, MIN_SUN_PATH_ROTATION, MAX_SUN_PATH_ROTATION)
                : 0.0f;
        return new CelestialLightingProfile(
                normalSunColor, horizonSunColor, sunTransitionMinAltitude, sunTransitionMaxAltitude, sunIntensityScale,
                moonColor, moonIntensityScale, moonPhaseFloor, moonPhaseResponse,
                daySkyTint, sunsetSkyTint, nightSkyTint, skyIntensityScale,
                dayAmbientTint, nightAmbientTint, ambientIntensityScale, clamped
        );
    }

    /**
     * Evaluates the sun directional light color at the specified celestial altitude.
     *
     * <p>Preserves the high-sun reference luminance across the transition to decouple
     * chromaticity change from accidental energy loss.</p>
     */
    public LinearColor evaluateSunColor(final float altitude) {
        if (this.normalSunColor.equals(this.horizonSunColor)) {
            return this.normalSunColor;
        }
        float clampedAltitude = Math.max(altitude, 0.0f);
        float warmth = 1.0f - smoothstep(this.sunTransitionMinAltitude, this.sunTransitionMaxAltitude, clampedAltitude);
        LinearColor rawColor = LinearColor.lerp(this.normalSunColor, this.horizonSunColor, warmth);
        float refY = this.normalSunColor.luminance();
        float rawY = rawColor.luminance();
        return rawY > 1.0e-6f ? rawColor.scale(refY / rawY) : rawColor;
    }

    /**
     * Evaluates the lunar phase directional contribution scale.
     */
    public float evaluateMoonPhaseScale(final float moonPhaseBrightness) {
        float safePhase = Math.clamp(moonPhaseBrightness, 0.0f, 1.0f);
        return this.moonPhaseFloor + this.moonPhaseResponse * safePhase;
    }

    /**
     * Evaluates the style-specific sky irradiance modulation (color tint scaled by intensity).
     */
    public LinearColor evaluateSkyModulation(final float altitude, final boolean moon) {
        if (moon) {
            return this.nightSkyTint.scale(this.skyIntensityScale);
        }
        if (this.daySkyTint.equals(this.sunsetSkyTint)) {
            return this.daySkyTint.scale(this.skyIntensityScale);
        }
        float clampedAltitude = Math.max(altitude, 0.0f);
        float warmth = 1.0f - smoothstep(this.sunTransitionMinAltitude, this.sunTransitionMaxAltitude, clampedAltitude);
        LinearColor blended = LinearColor.lerp(this.daySkyTint, this.sunsetSkyTint, warmth);
        return blended.scale(this.skyIntensityScale);
    }

    /**
     * Evaluates the style-specific ambient radiance modulation (color tint scaled by intensity).
     */
    public LinearColor evaluateAmbientModulation(final float altitude, final boolean moon) {
        LinearColor tint = moon ? this.nightAmbientTint : this.dayAmbientTint;
        return tint.scale(this.ambientIntensityScale);
    }

    private static float smoothstep(final float low, final float high, final float value) {
        if (high <= low) {
            return value >= high ? 1.0f : 0.0f;
        }
        float t = Math.clamp((value - low) / (high - low), 0.0f, 1.0f);
        return t * t * (3.0f - 2.0f * t);
    }

    private static void requireFinite(final float value, final String name) {
        if (!Float.isFinite(value)) {
            throw new IllegalArgumentException(name + " must be finite");
        }
    }

    private static void requireNonNegative(final float value, final String name) {
        requireFinite(value, name);
        if (value < 0.0f) {
            throw new IllegalArgumentException(name + " must be non-negative");
        }
    }

    private static void requireUnitRange(final float value, final String name) {
        requireFinite(value, name);
        if (value < 0.0f || value > 1.0f) {
            throw new IllegalArgumentException(name + " must be within [0.0, 1.0]");
        }
    }
}
