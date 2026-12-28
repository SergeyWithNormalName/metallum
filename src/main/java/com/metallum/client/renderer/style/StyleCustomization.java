package com.metallum.client.renderer.style;

import java.util.Objects;

/** Bounded artistic overrides consumed by existing CPU lighting and atmosphere policies. */
public record StyleCustomization(float sunsetWarmth, float fogStart, float nightCoolness) {
    public StyleCustomization {
        requireRange(sunsetWarmth, 0.0f, 1.0f);
        requireRange(fogStart, 0.25f, 1.0f);
        requireRange(nightCoolness, 0.0f, 1.0f);
    }

    public static StyleCustomization defaults(final VisualStyle style) {
        AtmosphereProfile atmosphere = VisualStyleProfiles.profile(style).atmosphere();
        return new StyleCustomization(1.0f, atmosphere.fogDistanceStartRatio(), atmosphere.nightCoolWeight());
    }

    /** Allocates only when an applied setting changes, never on a frame read. */
    public VisualStyleProfile apply(final VisualStyle style) {
        VisualStyleProfile base = VisualStyleProfiles.profile(Objects.requireNonNull(style, "style"));
        if (equals(defaults(style))) {
            return base;
        }
        CelestialLightingProfile sun = base.celestialLighting();
        LinearColor horizon = LinearColor.lerp(sun.normalSunColor(), sun.horizonSunColor(), sunsetWarmth);
        AtmosphereProfile fog = base.atmosphere();
        return new VisualStyleProfile(new CelestialLightingProfile(sun.normalSunColor(), horizon,
                sun.sunTransitionMinAltitude(), sun.sunTransitionMaxAltitude(), sun.sunIntensityScale(),
                sun.moonColor(), sun.moonIntensityScale(), sun.moonPhaseFloor(), sun.moonPhaseResponse(),
                sun.daySkyTint(), sun.sunsetSkyTint(), sun.nightSkyTint(), sun.skyIntensityScale(),
                sun.dayAmbientTint(), sun.nightAmbientTint(), sun.ambientIntensityScale(), sun.sunPathRotation()),
                new AtmosphereProfile(fogStart, fog.sunsetAtmosphereWeight() * sunsetWarmth, nightCoolness,
                        fog.rainDistanceScale(), fog.thunderDistanceScale(), fog.weatherDarkeningScale(),
                        fog.dayAtmosphereWeight(), fog.dayAtmosphereTint(), fog.mistDensity()),
                base.water(), base.giDiffuseStrength(), base.thinSssStrength(),
                base.blocklightColor(), base.blocklightIntensity(), base.giBounceSaturation(),
                base.emissiveStrength(), base.rainWetnessStrength(), base.clouds(),
                base.localGodRayStrength(), base.plantSwayStrength(), base.heatHazeStrength());
    }

    private static void requireRange(final float value, final float minimum, final float maximum) {
        if (!Float.isFinite(value) || value < minimum || value > maximum) {
            throw new IllegalArgumentException("Style parameter outside supported range");
        }
    }
}
