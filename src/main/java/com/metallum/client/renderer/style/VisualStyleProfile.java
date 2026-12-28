package com.metallum.client.renderer.style;

import java.util.Objects;

/**
 * Immutable profile holding style-specific rendering policies.
 */
public record VisualStyleProfile(
        CelestialLightingProfile celestialLighting,
        AtmosphereProfile atmosphere,
        WaterStyleProfile water,
        float giDiffuseStrength,
        float thinSssStrength,
        LinearColor blocklightColor,
        float blocklightIntensity,
        float giBounceSaturation,
        float emissiveStrength,
        float rainWetnessStrength,
        CloudStyleProfile clouds,
        float localGodRayStrength,
        float plantSwayStrength,
        float heatHazeStrength
) {
    public static final float DEFAULT_EFFECT_STRENGTH = 1.0f;
    public static final float MAX_EFFECT_STRENGTH = 1.25f;
    public static final LinearColor DEFAULT_BLOCKLIGHT_COLOR = new LinearColor(1.0f, 0.72f, 0.42f);
    public static final float MAX_BLOCKLIGHT_INTENSITY = 3.0f;
    public static final float MAX_GI_BOUNCE_SATURATION = 2.0f;
    public static final float MAX_EMISSIVE_STRENGTH = 4.0f;
    public static final float MAX_RAIN_WETNESS_STRENGTH = 2.0f;
    public static final float DEFAULT_LOCAL_GOD_RAY_STRENGTH = 1.0f;
    public static final float MAX_LOCAL_GOD_RAY_STRENGTH = 2.0f;

    public static final float DEFAULT_PLANT_SWAY = 1.0f;
    public static final float MAX_PLANT_SWAY = 2.0f;

    public VisualStyleProfile {
        requireBounded(heatHazeStrength, 0.0f, 1.0f, "heatHazeStrength");
        requireBounded(plantSwayStrength, 0.0f, MAX_PLANT_SWAY, "plantSwayStrength");
        Objects.requireNonNull(celestialLighting, "celestialLighting");
        Objects.requireNonNull(atmosphere, "atmosphere");
        Objects.requireNonNull(water, "water");
        Objects.requireNonNull(clouds, "clouds");
        requireEffectStrength(giDiffuseStrength, "giDiffuseStrength");
        requireEffectStrength(thinSssStrength, "thinSssStrength");
        blocklightColor = blocklightColor == null ? DEFAULT_BLOCKLIGHT_COLOR : blocklightColor;
        requireBounded(blocklightIntensity, 0.0f, MAX_BLOCKLIGHT_INTENSITY, "blocklightIntensity");
        requireBounded(giBounceSaturation, 0.0f, MAX_GI_BOUNCE_SATURATION, "giBounceSaturation");
        requireBounded(emissiveStrength, 0.0f, MAX_EMISSIVE_STRENGTH, "emissiveStrength");
        requireBounded(rainWetnessStrength, 0.0f, MAX_RAIN_WETNESS_STRENGTH, "rainWetnessStrength");
        requireBounded(localGodRayStrength, 0.0f, MAX_LOCAL_GOD_RAY_STRENGTH, "localGodRayStrength");
    }

    /** Existing user profiles inherit neutral effect strengths. */
    public VisualStyleProfile(
            final CelestialLightingProfile celestialLighting,
            final AtmosphereProfile atmosphere,
            final WaterStyleProfile water
    ) {
        this(celestialLighting, atmosphere, water, DEFAULT_EFFECT_STRENGTH, DEFAULT_EFFECT_STRENGTH);
    }

    /** Backward-compatible 5-arg constructor defaulting Stage 3B lighting & LabPBR multipliers to identity. */
    public VisualStyleProfile(
            final CelestialLightingProfile celestialLighting,
            final AtmosphereProfile atmosphere,
            final WaterStyleProfile water,
            final float giDiffuseStrength,
            final float thinSssStrength
    ) {
        this(
                celestialLighting, atmosphere, water, giDiffuseStrength, thinSssStrength,
                DEFAULT_BLOCKLIGHT_COLOR, 1.0f, 1.0f, 1.0f, 1.0f
        );
    }

    /** Profiles authored before cloud styling keep the unmodified cloud layer. */
    public VisualStyleProfile(
            final CelestialLightingProfile celestialLighting,
            final AtmosphereProfile atmosphere,
            final WaterStyleProfile water,
            final float giDiffuseStrength,
            final float thinSssStrength,
            final LinearColor blocklightColor,
            final float blocklightIntensity,
            final float giBounceSaturation,
            final float emissiveStrength,
            final float rainWetnessStrength
    ) {
        this(celestialLighting, atmosphere, water, giDiffuseStrength, thinSssStrength,
                blocklightColor, blocklightIntensity, giBounceSaturation, emissiveStrength,
                rainWetnessStrength, CloudStyleProfile.IDENTITY, DEFAULT_LOCAL_GOD_RAY_STRENGTH);
    }

    /** Backward-compatible 11-arg constructor defaulting local god-ray strength to 1.0. */
    public VisualStyleProfile(
            final CelestialLightingProfile celestialLighting,
            final AtmosphereProfile atmosphere,
            final WaterStyleProfile water,
            final float giDiffuseStrength,
            final float thinSssStrength,
            final LinearColor blocklightColor,
            final float blocklightIntensity,
            final float giBounceSaturation,
            final float emissiveStrength,
            final float rainWetnessStrength,
            final CloudStyleProfile clouds
    ) {
        this(celestialLighting, atmosphere, water, giDiffuseStrength, thinSssStrength,
                blocklightColor, blocklightIntensity, giBounceSaturation, emissiveStrength,
                rainWetnessStrength, clouds, DEFAULT_LOCAL_GOD_RAY_STRENGTH);
    }

    public VisualStyleProfile(CelestialLightingProfile celestialLighting, AtmosphereProfile atmosphere,
            WaterStyleProfile water, float giDiffuseStrength, float thinSssStrength, LinearColor blocklightColor,
            float blocklightIntensity, float giBounceSaturation, float emissiveStrength, float rainWetnessStrength,
            CloudStyleProfile clouds, float localGodRayStrength) {
        this(celestialLighting, atmosphere, water, giDiffuseStrength, thinSssStrength, blocklightColor,
                blocklightIntensity, giBounceSaturation, emissiveStrength, rainWetnessStrength, clouds,
                localGodRayStrength, DEFAULT_PLANT_SWAY, DEFAULT_EFFECT_STRENGTH);
    }

    public VisualStyleProfile withHeatHazeStrength(float value) {
        return new VisualStyleProfile(celestialLighting, atmosphere, water, giDiffuseStrength, thinSssStrength,
                blocklightColor, blocklightIntensity, giBounceSaturation, emissiveStrength, rainWetnessStrength,
                clouds, localGodRayStrength, plantSwayStrength,
                Math.clamp(Float.isFinite(value) ? value : DEFAULT_EFFECT_STRENGTH, 0.0f, 1.0f));
    }

    public VisualStyleProfile withPlantSwayStrength(float value) {
        return new VisualStyleProfile(celestialLighting, atmosphere, water, giDiffuseStrength, thinSssStrength,
                blocklightColor, blocklightIntensity, giBounceSaturation, emissiveStrength, rainWetnessStrength,
                clouds, localGodRayStrength, Math.clamp(Float.isFinite(value) ? value : DEFAULT_PLANT_SWAY,
                        0.0f, MAX_PLANT_SWAY), heatHazeStrength);
    }

    public VisualStyleProfile withClouds(final CloudStyleProfile nextClouds) {
        return new VisualStyleProfile(celestialLighting, atmosphere, water, giDiffuseStrength, thinSssStrength,
                blocklightColor, blocklightIntensity, giBounceSaturation, emissiveStrength,
                rainWetnessStrength, nextClouds, localGodRayStrength, plantSwayStrength, heatHazeStrength);
    }

    public VisualStyleProfile withLocalGodRayStrength(final float nextLocalGodRayStrength) {
        return new VisualStyleProfile(celestialLighting, atmosphere, water, giDiffuseStrength, thinSssStrength,
                blocklightColor, blocklightIntensity, giBounceSaturation, emissiveStrength,
                rainWetnessStrength, clouds,
                Math.clamp(Float.isFinite(nextLocalGodRayStrength) ? nextLocalGodRayStrength : DEFAULT_LOCAL_GOD_RAY_STRENGTH,
                        0.0f, MAX_LOCAL_GOD_RAY_STRENGTH), plantSwayStrength, heatHazeStrength);
    }

    public VisualStyleProfile withExtendedLighting(
            final float nextGiDiffuse,
            final float nextThinSss,
            final LinearColor nextBlocklightColor,
            final float nextBlocklightIntensity,
            final float nextGiBounceSaturation,
            final float nextEmissiveStrength,
            final float nextRainWetnessStrength
    ) {
        return new VisualStyleProfile(
                celestialLighting, atmosphere, water,
                Math.clamp(nextGiDiffuse, 0.0f, MAX_EFFECT_STRENGTH),
                Math.clamp(nextThinSss, 0.0f, MAX_EFFECT_STRENGTH),
                nextBlocklightColor == null ? DEFAULT_BLOCKLIGHT_COLOR : nextBlocklightColor,
                Math.clamp(nextBlocklightIntensity, 0.0f, MAX_BLOCKLIGHT_INTENSITY),
                Math.clamp(nextGiBounceSaturation, 0.0f, MAX_GI_BOUNCE_SATURATION),
                Math.clamp(nextEmissiveStrength, 0.0f, MAX_EMISSIVE_STRENGTH),
                Math.clamp(nextRainWetnessStrength, 0.0f, MAX_RAIN_WETNESS_STRENGTH),
                clouds,
                localGodRayStrength, plantSwayStrength, heatHazeStrength
        );
    }

    /**
     * Normalized GPU chromatic multiplier relative to {@link #DEFAULT_BLOCKLIGHT_COLOR}.
     * Equals exact {@code (1, 1, 1)} for the default warm torch color so existing lighting is unchanged.
     */
    public LinearColor normalizedBlocklightTint() {
        float r = Math.clamp(blocklightColor.red() / Math.max(DEFAULT_BLOCKLIGHT_COLOR.red(), 1.0e-4f), 0.0f, 4.0f);
        float g = Math.clamp(blocklightColor.green() / Math.max(DEFAULT_BLOCKLIGHT_COLOR.green(), 1.0e-4f), 0.0f, 4.0f);
        float b = Math.clamp(blocklightColor.blue() / Math.max(DEFAULT_BLOCKLIGHT_COLOR.blue(), 1.0e-4f), 0.0f, 4.0f);
        return new LinearColor(r, g, b);
    }

    private static void requireEffectStrength(final float value, final String name) {
        if (!Float.isFinite(value) || value < 0.0f || value > MAX_EFFECT_STRENGTH) {
            throw new IllegalArgumentException(name + " must be finite and within [0.0, 1.25]");
        }
    }

    private static void requireBounded(final float value, final float min, final float max, final String name) {
        if (!Float.isFinite(value) || value < min || value > max) {
            throw new IllegalArgumentException(name + " must be finite and within [" + min + ", " + max + "]");
        }
    }
}
