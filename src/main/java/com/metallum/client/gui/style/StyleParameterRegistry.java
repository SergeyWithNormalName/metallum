package com.metallum.client.gui.style;

import com.metallum.client.gi.receiver.GiReceiverRuntime;
import com.metallum.client.hdr.HdrConfig;
import com.metallum.client.hdr.HdrMode;
import com.metallum.client.material.labpbr.ThinSssConfig;
import com.metallum.client.metal.render.GodRayCelestialPrototypeConfig;
import com.metallum.client.metal.render.GodRayLocalPrototypeConfig;
import com.metallum.client.metal.render.MetalDevice;
import com.metallum.client.renderer.RendererConfig;
import com.metallum.client.renderer.style.AtmosphereProfile;
import com.metallum.client.renderer.style.CelestialLightingProfile;
import com.metallum.client.renderer.style.CloudStyleProfile;
import com.metallum.client.renderer.style.ColorGradingProfile;
import com.metallum.client.renderer.style.ContextOverrideProfile;
import com.metallum.client.renderer.style.CubeLut;
import com.metallum.client.renderer.style.LinearColor;
import com.metallum.client.renderer.style.LutRegistry;
import com.metallum.client.renderer.style.StyleContext;
import com.metallum.client.renderer.style.TonemapOperator;
import com.metallum.client.renderer.style.VisualStyleProfile;
import com.metallum.client.renderer.style.WaterStyleProfile;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Authoritative declarative registry of all parameters exposed in the Style Editor.
 * Covers all engine style parameters across BASIC, CELESTIAL, ATMOSPHERE, WATER,
 * and LIGHTING_MATERIALS with live GPU/CPU updates and no restart flags.
 */
public final class StyleParameterRegistry {
    public interface FeatureGateProvider {
        boolean isHdrEnabled();
        boolean isGodRaysEnabled();
        default boolean isLocalGodRaysEnabled() { return isGodRaysEnabled(); }
        boolean isGiEnabled();
        boolean isThinSssEnabled();
    }

    public static final FeatureGateProvider LIVE_FEATURE_GATES = new FeatureGateProvider() {
        @Override
        public boolean isHdrEnabled() {
            MetalDevice device = MetalDevice.getInstance();
            HdrConfig cfg = device != null ? device.hdrConfig() : HdrConfig.load();
            return cfg.mode() != HdrMode.OFF;
        }

        @Override
        public boolean isGodRaysEnabled() {
            return GodRayCelestialPrototypeConfig.savedEnabled() || GodRayLocalPrototypeConfig.savedEnabled();
        }

        @Override
        public boolean isLocalGodRaysEnabled() {
            RendererConfig cfg = RendererConfig.load();
            return cfg.improvedLighting() && GodRayLocalPrototypeConfig.requestedFor(cfg.lightingPreset());
        }

        @Override
        public boolean isGiEnabled() {
            return GiReceiverRuntime.isRequested();
        }

        @Override
        public boolean isThinSssEnabled() {
            return ThinSssConfig.activeForThisRun();
        }
    };

    private final List<StyleParameterSpec<?>> parameters;

    private StyleParameterRegistry(final List<StyleParameterSpec<?>> parameters) {
        this.parameters = List.copyOf(parameters);
    }

    public static StyleParameterRegistry createDefault() {
        return createWithFeatureGates(LIVE_FEATURE_GATES);
    }

    public static StyleParameterRegistry createWithFeatureGates(final FeatureGateProvider gates) {
        Objects.requireNonNull(gates, "gates");
        List<StyleParameterSpec<?>> specs = new ArrayList<>();

        Function<Float, Component> percentFormatter = value -> Component.literal(Math.round(value * 100.0f) + "%");
        Function<Float, Component> signedPercentFormatter = value -> {
            int pct = Math.round(value * 100.0f);
            return Component.literal((pct > 0 ? "+" : "") + pct + "%");
        };
        Function<Float, Component> evFormatter = value -> Component.literal(String.format(Locale.ROOT, "%+.2f EV", value));
        Function<Float, Component> degreesFormatter = value -> Component.literal(String.format(Locale.ROOT, "%+.0f°", value));
        Function<Float, Component> speedFormatter = value -> Component.literal(String.format(Locale.ROOT, "%.1f×", value));
        Function<Float, Component> scale2Formatter = value -> Component.literal(String.format(Locale.ROOT, "%.2f×", value));
        Function<Float, Component> decimal2Formatter = value -> Component.literal(String.format(Locale.ROOT, "%.2f", value));
        Function<Float, Component> decimal3Formatter = value -> Component.literal(String.format(Locale.ROOT, "%.3f", value));
        Function<Float, Component> metersFormatter = value -> Component.literal(String.format(Locale.ROOT, "%.1f м", value));

        Supplier<StyleParameterSpec.Availability> hdrAvailability = () -> gates.isHdrEnabled()
                ? StyleParameterSpec.Availability.AVAILABLE
                : StyleParameterSpec.Availability.disabled(Component.translatable("metallum.presets.requires.hdr"));
        Supplier<StyleParameterSpec.Availability> raysAvailability = () -> gates.isGodRaysEnabled()
                ? StyleParameterSpec.Availability.AVAILABLE
                : StyleParameterSpec.Availability.disabled(Component.translatable("metallum.presets.requires.god_rays"));
        Supplier<StyleParameterSpec.Availability> localRaysAvailability = () -> gates.isLocalGodRaysEnabled()
                ? StyleParameterSpec.Availability.AVAILABLE
                : StyleParameterSpec.Availability.disabled(Component.translatable("metallum.presets.requires.local_god_rays"));
        Supplier<StyleParameterSpec.Availability> giAvailability = () -> gates.isGiEnabled()
                ? StyleParameterSpec.Availability.AVAILABLE
                : StyleParameterSpec.Availability.disabled(Component.translatable("metallum.presets.requires.gi"));
        Supplier<StyleParameterSpec.Availability> thinSssAvailability = () -> gates.isThinSssEnabled()
                ? StyleParameterSpec.Availability.AVAILABLE
                : StyleParameterSpec.Availability.disabled(Component.translatable("metallum.presets.requires.thin_sss"));
        Function<StyleDraft, StyleParameterSpec.Availability> waterOpticsAvailability = draft -> draft.waterDraft().enhanced()
                ? StyleParameterSpec.Availability.AVAILABLE
                : StyleParameterSpec.Availability.disabled(Component.translatable("metallum.presets.requires.water_enhanced"));

        // ======================== BASIC ========================
        specs.add(StyleParameterSpec.slider("hdr_strength")
                .category(StyleCategory.BASIC)
                .section("metallum.presets.section.basic_effects")
                .nameKey("metallum.presets.param.hdr")
                .tooltipKey("metallum.options.hdr_strength.tooltip")
                .range(0.0f, 2.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(StyleDraft::hdrStrength)
                .setter(StyleDraft::withHdrStrength)
                .defaultValue(d -> d.parentPostProcess().hdrStrength())
                .availability(ignored -> hdrAvailability.get())
                .build());

        specs.add(StyleParameterSpec.slider("bloom_strength")
                .category(StyleCategory.BASIC)
                .section("metallum.presets.section.basic_effects")
                .nameKey("metallum.presets.param.bloom")
                .tooltipKey("metallum.options.bloom_strength.tooltip")
                .range(0.0f, 1.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(StyleDraft::bloomStrength)
                .setter(StyleDraft::withBloomStrength)
                .defaultValue(d -> d.parentPostProcess().bloomStrength())
                .availability(ignored -> hdrAvailability.get())
                .build());

        specs.add(StyleParameterSpec.slider("god_ray_intensity")
                .category(StyleCategory.BASIC)
                .section("metallum.presets.section.basic_effects")
                .nameKey("metallum.presets.param.rays")
                .tooltipKey("metallum.options.god_ray_intensity.tooltip")
                .range(0.0f, 1.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(StyleDraft::godRayIntensity)
                .setter(StyleDraft::withGodRayIntensity)
                .defaultValue(d -> d.parentPostProcess().godRayIntensity())
                .availability(ignored -> raysAvailability.get())
                .build());

        specs.add(StyleParameterSpec.slider("local_god_ray_strength")
                .category(StyleCategory.BASIC)
                .section("metallum.presets.section.basic_effects")
                .nameKey("metallum.presets.param.local_rays")
                .tooltipKey("metallum.presets.param.local_rays.tooltip")
                .range(0.0f, VisualStyleProfile.MAX_LOCAL_GOD_RAY_STRENGTH, 0.01f)
                .formatter(percentFormatter)
                .getter(d -> d.profile().localGodRayStrength())
                .setter(StyleDraft::withLocalGodRayStrength)
                .defaultValue(d -> d.parentProfile().localGodRayStrength())
                .availability(ignored -> localRaysAvailability.get())
                .build());

        specs.add(StyleParameterSpec.slider("heat_haze_strength")
                .category(StyleCategory.BASIC)
                .section("metallum.presets.section.basic_effects")
                .nameKey("metallum.options.heat_haze.name")
                .tooltipKey("metallum.options.heat_haze.tooltip")
                .range(0.0f, 1.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(d -> d.profile().heatHazeStrength())
                .setter(StyleDraft::withHeatHazeStrength)
                .defaultValue(d -> d.parentProfile().heatHazeStrength())
                .build());

        specs.add(StyleParameterSpec.slider("plant_sway_strength")
                .category(StyleCategory.BASIC)
                .section("metallum.presets.section.basic_effects")
                .nameKey("metallum.presets.param.plant_sway")
                .tooltipKey("metallum.presets.param.plant_sway.tooltip")
                .range(0.0f, VisualStyleProfile.MAX_PLANT_SWAY, 0.01f)
                .formatter(percentFormatter)
                .getter(d -> d.profile().plantSwayStrength())
                .setter(StyleDraft::withPlantSwayStrength)
                .defaultValue(d -> d.parentProfile().plantSwayStrength())
                .build());

        specs.add(StyleParameterSpec.slider("sunset_warmth")
                .category(StyleCategory.BASIC)
                .section("metallum.presets.section.atmosphere")
                .nameKey("metallum.presets.param.sunset")
                .tooltipKey("metallum.presets.param.sunset.tooltip")
                .range(0.0f, 1.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(StyleDraft::sunsetWarmth)
                .setter(StyleDraft::withSunsetWarmth)
                .defaultValue(d -> d.parentPostProcess().sunsetWarmth())
                .availability(draft -> {
                    CelestialLightingProfile celestial = draft.profile().celestialLighting();
                    if (celestial.normalSunColor().equals(celestial.horizonSunColor())) {
                        return StyleParameterSpec.Availability.disabled(
                                Component.translatable("metallum.presets.requires.non_vanilla_sunset"));
                    }
                    return StyleParameterSpec.Availability.AVAILABLE;
                })
                .build());

        specs.add(StyleParameterSpec.slider("fog_start")
                .category(StyleCategory.BASIC)
                .section("metallum.presets.section.atmosphere")
                .nameKey("metallum.presets.param.fog")
                .tooltipKey("metallum.presets.param.fog.tooltip")
                .range(0.25f, 1.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(StyleDraft::fogStart)
                .setter(StyleDraft::withFogStart)
                .defaultValue(d -> d.parentProfile().atmosphere().fogDistanceStartRatio())
                .build());

        specs.add(StyleParameterSpec.slider("night_coolness")
                .category(StyleCategory.BASIC)
                .section("metallum.presets.section.atmosphere")
                .nameKey("metallum.presets.param.night")
                .tooltipKey("metallum.presets.param.night.tooltip")
                .range(0.0f, 1.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(StyleDraft::nightCoolness)
                .setter(StyleDraft::withNightCoolness)
                .defaultValue(d -> d.parentProfile().atmosphere().nightCoolWeight())
                .build());

        specs.add(StyleParameterSpec.slider("thin_sss_strength")
                .category(StyleCategory.BASIC)
                .section("metallum.presets.section.materials")
                .nameKey("metallum.presets.param.sss")
                .tooltipKey("metallum.presets.edit.sss.tooltip")
                .range(0.0f, ThinSssConfig.MAX_STRENGTH, 0.01f)
                .formatter(percentFormatter)
                .getter(StyleDraft::thinSssStrength)
                .setter(StyleDraft::withThinSssStrength)
                .defaultValue(d -> d.parentPostProcess().thinSssUserStrength())
                .availability(ignored -> thinSssAvailability.get())
                .build());

        // ======================== CELESTIAL (17 fields) ========================
        specs.add(StyleParameterSpec.color("sun_normal_color")
                .category(StyleCategory.CELESTIAL)
                .section("metallum.presets.section.celestial_sun")
                .nameKey("metallum.presets.param.sun_normal_color")
                .tooltipKey("metallum.presets.param.sun_normal_color.tooltip")
                .getter(d -> d.profile().celestialLighting().normalSunColor())
                .setter((d, v) -> updateCelestial(d, c -> new CelestialLightingProfile(
                        v, c.horizonSunColor(), c.sunTransitionMinAltitude(), c.sunTransitionMaxAltitude(), c.sunIntensityScale(),
                        c.moonColor(), c.moonIntensityScale(), c.moonPhaseFloor(), c.moonPhaseResponse(),
                        c.daySkyTint(), c.sunsetSkyTint(), c.nightSkyTint(), c.skyIntensityScale(),
                        c.dayAmbientTint(), c.nightAmbientTint(), c.ambientIntensityScale(), c.sunPathRotation())))
                .defaultValue(d -> d.parentProfile().celestialLighting().normalSunColor())
                .build());

        specs.add(StyleParameterSpec.color("sun_horizon_color")
                .category(StyleCategory.CELESTIAL)
                .section("metallum.presets.section.celestial_sun")
                .nameKey("metallum.presets.param.sun_horizon_color")
                .tooltipKey("metallum.presets.param.sun_horizon_color.tooltip")
                .getter(d -> d.profile().celestialLighting().horizonSunColor())
                .setter((d, v) -> updateCelestial(d, c -> new CelestialLightingProfile(
                        c.normalSunColor(), v, c.sunTransitionMinAltitude(), c.sunTransitionMaxAltitude(), c.sunIntensityScale(),
                        c.moonColor(), c.moonIntensityScale(), c.moonPhaseFloor(), c.moonPhaseResponse(),
                        c.daySkyTint(), c.sunsetSkyTint(), c.nightSkyTint(), c.skyIntensityScale(),
                        c.dayAmbientTint(), c.nightAmbientTint(), c.ambientIntensityScale(), c.sunPathRotation())))
                .defaultValue(d -> d.parentProfile().celestialLighting().horizonSunColor())
                .build());

        specs.add(StyleParameterSpec.slider("sun_transition_min_altitude")
                .category(StyleCategory.CELESTIAL)
                .section("metallum.presets.section.celestial_sun")
                .nameKey("metallum.presets.param.sun_min_alt")
                .tooltipKey("metallum.presets.param.sun_min_alt.tooltip")
                .range(0.0f, 0.45f, 0.005f)
                .formatter(decimal3Formatter)
                .getter(d -> d.profile().celestialLighting().sunTransitionMinAltitude())
                .setter((d, v) -> updateCelestial(d, c -> {
                    float min = Math.clamp(v, 0.0f, 0.45f);
                    float max = Math.max(min, c.sunTransitionMaxAltitude());
                    return new CelestialLightingProfile(
                            c.normalSunColor(), c.horizonSunColor(), min, max, c.sunIntensityScale(),
                            c.moonColor(), c.moonIntensityScale(), c.moonPhaseFloor(), c.moonPhaseResponse(),
                            c.daySkyTint(), c.sunsetSkyTint(), c.nightSkyTint(), c.skyIntensityScale(),
                            c.dayAmbientTint(), c.nightAmbientTint(), c.ambientIntensityScale(), c.sunPathRotation());
                }))
                .defaultValue(d -> d.parentProfile().celestialLighting().sunTransitionMinAltitude())
                .build());

        specs.add(StyleParameterSpec.slider("sun_transition_max_altitude")
                .category(StyleCategory.CELESTIAL)
                .section("metallum.presets.section.celestial_sun")
                .nameKey("metallum.presets.param.sun_max_alt")
                .tooltipKey("metallum.presets.param.sun_max_alt.tooltip")
                .range(0.0f, 0.80f, 0.005f)
                .formatter(decimal3Formatter)
                .getter(d -> d.profile().celestialLighting().sunTransitionMaxAltitude())
                .setter((d, v) -> updateCelestial(d, c -> {
                    float max = Math.clamp(v, 0.0f, 0.80f);
                    float min = Math.min(c.sunTransitionMinAltitude(), max);
                    return new CelestialLightingProfile(
                            c.normalSunColor(), c.horizonSunColor(), min, max, c.sunIntensityScale(),
                            c.moonColor(), c.moonIntensityScale(), c.moonPhaseFloor(), c.moonPhaseResponse(),
                            c.daySkyTint(), c.sunsetSkyTint(), c.nightSkyTint(), c.skyIntensityScale(),
                            c.dayAmbientTint(), c.nightAmbientTint(), c.ambientIntensityScale(), c.sunPathRotation());
                }))
                .defaultValue(d -> d.parentProfile().celestialLighting().sunTransitionMaxAltitude())
                .build());

        specs.add(StyleParameterSpec.slider("sun_intensity_scale")
                .category(StyleCategory.CELESTIAL)
                .section("metallum.presets.section.celestial_sun")
                .nameKey("metallum.presets.param.sun_intensity")
                .tooltipKey("metallum.presets.param.sun_intensity.tooltip")
                .range(0.0f, 3.0f, 0.02f)
                .formatter(decimal2Formatter)
                .getter(d -> d.profile().celestialLighting().sunIntensityScale())
                .setter((d, v) -> updateCelestial(d, c -> new CelestialLightingProfile(
                        c.normalSunColor(), c.horizonSunColor(), c.sunTransitionMinAltitude(), c.sunTransitionMaxAltitude(), Math.max(0.0f, v),
                        c.moonColor(), c.moonIntensityScale(), c.moonPhaseFloor(), c.moonPhaseResponse(),
                        c.daySkyTint(), c.sunsetSkyTint(), c.nightSkyTint(), c.skyIntensityScale(),
                        c.dayAmbientTint(), c.nightAmbientTint(), c.ambientIntensityScale(), c.sunPathRotation())))
                .defaultValue(d -> d.parentProfile().celestialLighting().sunIntensityScale())
                .build());

        specs.add(StyleParameterSpec.slider("sun_path_rotation")
                .category(StyleCategory.CELESTIAL)
                .section("metallum.presets.section.celestial_sun")
                .nameKey("metallum.presets.param.sun_path_rotation")
                .tooltipKey("metallum.presets.param.sun_path_rotation.tooltip")
                .range(CelestialLightingProfile.MIN_SUN_PATH_ROTATION, CelestialLightingProfile.MAX_SUN_PATH_ROTATION, 1.0f)
                .formatter(degreesFormatter)
                .getter(d -> d.profile().celestialLighting().sunPathRotation())
                .setter((d, v) -> updateCelestial(d, c -> c.withSunPathRotation(v)))
                .defaultValue(d -> d.parentProfile().celestialLighting().sunPathRotation())
                .build());

        specs.add(StyleParameterSpec.color("moon_color")
                .category(StyleCategory.CELESTIAL)
                .section("metallum.presets.section.celestial_moon")
                .nameKey("metallum.presets.param.moon_color")
                .tooltipKey("metallum.presets.param.moon_color.tooltip")
                .getter(d -> d.profile().celestialLighting().moonColor())
                .setter((d, v) -> updateCelestial(d, c -> new CelestialLightingProfile(
                        c.normalSunColor(), c.horizonSunColor(), c.sunTransitionMinAltitude(), c.sunTransitionMaxAltitude(), c.sunIntensityScale(),
                        v, c.moonIntensityScale(), c.moonPhaseFloor(), c.moonPhaseResponse(),
                        c.daySkyTint(), c.sunsetSkyTint(), c.nightSkyTint(), c.skyIntensityScale(),
                        c.dayAmbientTint(), c.nightAmbientTint(), c.ambientIntensityScale(), c.sunPathRotation())))
                .defaultValue(d -> d.parentProfile().celestialLighting().moonColor())
                .build());

        specs.add(StyleParameterSpec.slider("moon_intensity_scale")
                .category(StyleCategory.CELESTIAL)
                .section("metallum.presets.section.celestial_moon")
                .nameKey("metallum.presets.param.moon_intensity")
                .tooltipKey("metallum.presets.param.moon_intensity.tooltip")
                .range(0.0f, 1.5f, 0.01f)
                .formatter(decimal2Formatter)
                .getter(d -> d.profile().celestialLighting().moonIntensityScale())
                .setter((d, v) -> updateCelestial(d, c -> new CelestialLightingProfile(
                        c.normalSunColor(), c.horizonSunColor(), c.sunTransitionMinAltitude(), c.sunTransitionMaxAltitude(), c.sunIntensityScale(),
                        c.moonColor(), Math.max(0.0f, v), c.moonPhaseFloor(), c.moonPhaseResponse(),
                        c.daySkyTint(), c.sunsetSkyTint(), c.nightSkyTint(), c.skyIntensityScale(),
                        c.dayAmbientTint(), c.nightAmbientTint(), c.ambientIntensityScale(), c.sunPathRotation())))
                .defaultValue(d -> d.parentProfile().celestialLighting().moonIntensityScale())
                .build());

        specs.add(StyleParameterSpec.slider("moon_phase_floor")
                .category(StyleCategory.CELESTIAL)
                .section("metallum.presets.section.celestial_moon")
                .nameKey("metallum.presets.param.moon_phase_floor")
                .tooltipKey("metallum.presets.param.moon_phase_floor.tooltip")
                .range(0.0f, 1.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(d -> d.profile().celestialLighting().moonPhaseFloor())
                .setter((d, v) -> updateCelestial(d, c -> new CelestialLightingProfile(
                        c.normalSunColor(), c.horizonSunColor(), c.sunTransitionMinAltitude(), c.sunTransitionMaxAltitude(), c.sunIntensityScale(),
                        c.moonColor(), c.moonIntensityScale(), Math.clamp(v, 0.0f, 1.0f), c.moonPhaseResponse(),
                        c.daySkyTint(), c.sunsetSkyTint(), c.nightSkyTint(), c.skyIntensityScale(),
                        c.dayAmbientTint(), c.nightAmbientTint(), c.ambientIntensityScale(), c.sunPathRotation())))
                .defaultValue(d -> d.parentProfile().celestialLighting().moonPhaseFloor())
                .build());

        specs.add(StyleParameterSpec.slider("moon_phase_response")
                .category(StyleCategory.CELESTIAL)
                .section("metallum.presets.section.celestial_moon")
                .nameKey("metallum.presets.param.moon_phase_response")
                .tooltipKey("metallum.presets.param.moon_phase_response.tooltip")
                .range(0.0f, 2.0f, 0.01f)
                .formatter(decimal2Formatter)
                .getter(d -> d.profile().celestialLighting().moonPhaseResponse())
                .setter((d, v) -> updateCelestial(d, c -> new CelestialLightingProfile(
                        c.normalSunColor(), c.horizonSunColor(), c.sunTransitionMinAltitude(), c.sunTransitionMaxAltitude(), c.sunIntensityScale(),
                        c.moonColor(), c.moonIntensityScale(), c.moonPhaseFloor(), Math.max(0.0f, v),
                        c.daySkyTint(), c.sunsetSkyTint(), c.nightSkyTint(), c.skyIntensityScale(),
                        c.dayAmbientTint(), c.nightAmbientTint(), c.ambientIntensityScale(), c.sunPathRotation())))
                .defaultValue(d -> d.parentProfile().celestialLighting().moonPhaseResponse())
                .build());

        specs.add(StyleParameterSpec.color("day_sky_tint")
                .category(StyleCategory.CELESTIAL)
                .section("metallum.presets.section.celestial_sky")
                .nameKey("metallum.presets.param.day_sky_tint")
                .tooltipKey("metallum.presets.param.day_sky_tint.tooltip")
                .getter(d -> d.profile().celestialLighting().daySkyTint())
                .setter((d, v) -> updateCelestial(d, c -> new CelestialLightingProfile(
                        c.normalSunColor(), c.horizonSunColor(), c.sunTransitionMinAltitude(), c.sunTransitionMaxAltitude(), c.sunIntensityScale(),
                        c.moonColor(), c.moonIntensityScale(), c.moonPhaseFloor(), c.moonPhaseResponse(),
                        v, c.sunsetSkyTint(), c.nightSkyTint(), c.skyIntensityScale(),
                        c.dayAmbientTint(), c.nightAmbientTint(), c.ambientIntensityScale(), c.sunPathRotation())))
                .defaultValue(d -> d.parentProfile().celestialLighting().daySkyTint())
                .build());

        specs.add(StyleParameterSpec.color("sunset_sky_tint")
                .category(StyleCategory.CELESTIAL)
                .section("metallum.presets.section.celestial_sky")
                .nameKey("metallum.presets.param.sunset_sky_tint")
                .tooltipKey("metallum.presets.param.sunset_sky_tint.tooltip")
                .getter(d -> d.profile().celestialLighting().sunsetSkyTint())
                .setter((d, v) -> updateCelestial(d, c -> new CelestialLightingProfile(
                        c.normalSunColor(), c.horizonSunColor(), c.sunTransitionMinAltitude(), c.sunTransitionMaxAltitude(), c.sunIntensityScale(),
                        c.moonColor(), c.moonIntensityScale(), c.moonPhaseFloor(), c.moonPhaseResponse(),
                        c.daySkyTint(), v, c.nightSkyTint(), c.skyIntensityScale(),
                        c.dayAmbientTint(), c.nightAmbientTint(), c.ambientIntensityScale(), c.sunPathRotation())))
                .defaultValue(d -> d.parentProfile().celestialLighting().sunsetSkyTint())
                .build());

        specs.add(StyleParameterSpec.color("night_sky_tint")
                .category(StyleCategory.CELESTIAL)
                .section("metallum.presets.section.celestial_sky")
                .nameKey("metallum.presets.param.night_sky_tint")
                .tooltipKey("metallum.presets.param.night_sky_tint.tooltip")
                .getter(d -> d.profile().celestialLighting().nightSkyTint())
                .setter((d, v) -> updateCelestial(d, c -> new CelestialLightingProfile(
                        c.normalSunColor(), c.horizonSunColor(), c.sunTransitionMinAltitude(), c.sunTransitionMaxAltitude(), c.sunIntensityScale(),
                        c.moonColor(), c.moonIntensityScale(), c.moonPhaseFloor(), c.moonPhaseResponse(),
                        c.daySkyTint(), c.sunsetSkyTint(), v, c.skyIntensityScale(),
                        c.dayAmbientTint(), c.nightAmbientTint(), c.ambientIntensityScale(), c.sunPathRotation())))
                .defaultValue(d -> d.parentProfile().celestialLighting().nightSkyTint())
                .build());

        specs.add(StyleParameterSpec.slider("sky_intensity_scale")
                .category(StyleCategory.CELESTIAL)
                .section("metallum.presets.section.celestial_sky")
                .nameKey("metallum.presets.param.sky_intensity")
                .tooltipKey("metallum.presets.param.sky_intensity.tooltip")
                .range(0.0f, 2.5f, 0.01f)
                .formatter(decimal2Formatter)
                .getter(d -> d.profile().celestialLighting().skyIntensityScale())
                .setter((d, v) -> updateCelestial(d, c -> new CelestialLightingProfile(
                        c.normalSunColor(), c.horizonSunColor(), c.sunTransitionMinAltitude(), c.sunTransitionMaxAltitude(), c.sunIntensityScale(),
                        c.moonColor(), c.moonIntensityScale(), c.moonPhaseFloor(), c.moonPhaseResponse(),
                        c.daySkyTint(), c.sunsetSkyTint(), c.nightSkyTint(), Math.max(0.0f, v),
                        c.dayAmbientTint(), c.nightAmbientTint(), c.ambientIntensityScale(), c.sunPathRotation())))
                .defaultValue(d -> d.parentProfile().celestialLighting().skyIntensityScale())
                .build());

        specs.add(StyleParameterSpec.color("day_ambient_tint")
                .category(StyleCategory.CELESTIAL)
                .section("metallum.presets.section.celestial_ambient")
                .nameKey("metallum.presets.param.day_ambient_tint")
                .tooltipKey("metallum.presets.param.day_ambient_tint.tooltip")
                .getter(d -> d.profile().celestialLighting().dayAmbientTint())
                .setter((d, v) -> updateCelestial(d, c -> new CelestialLightingProfile(
                        c.normalSunColor(), c.horizonSunColor(), c.sunTransitionMinAltitude(), c.sunTransitionMaxAltitude(), c.sunIntensityScale(),
                        c.moonColor(), c.moonIntensityScale(), c.moonPhaseFloor(), c.moonPhaseResponse(),
                        c.daySkyTint(), c.sunsetSkyTint(), c.nightSkyTint(), c.skyIntensityScale(),
                        v, c.nightAmbientTint(), c.ambientIntensityScale(), c.sunPathRotation())))
                .defaultValue(d -> d.parentProfile().celestialLighting().dayAmbientTint())
                .build());

        specs.add(StyleParameterSpec.color("night_ambient_tint")
                .category(StyleCategory.CELESTIAL)
                .section("metallum.presets.section.celestial_ambient")
                .nameKey("metallum.presets.param.night_ambient_tint")
                .tooltipKey("metallum.presets.param.night_ambient_tint.tooltip")
                .getter(d -> d.profile().celestialLighting().nightAmbientTint())
                .setter((d, v) -> updateCelestial(d, c -> new CelestialLightingProfile(
                        c.normalSunColor(), c.horizonSunColor(), c.sunTransitionMinAltitude(), c.sunTransitionMaxAltitude(), c.sunIntensityScale(),
                        c.moonColor(), c.moonIntensityScale(), c.moonPhaseFloor(), c.moonPhaseResponse(),
                        c.daySkyTint(), c.sunsetSkyTint(), c.nightSkyTint(), c.skyIntensityScale(),
                        c.dayAmbientTint(), v, c.ambientIntensityScale(), c.sunPathRotation())))
                .defaultValue(d -> d.parentProfile().celestialLighting().nightAmbientTint())
                .build());

        specs.add(StyleParameterSpec.slider("ambient_intensity_scale")
                .category(StyleCategory.CELESTIAL)
                .section("metallum.presets.section.celestial_ambient")
                .nameKey("metallum.presets.param.ambient_intensity")
                .tooltipKey("metallum.presets.param.ambient_intensity.tooltip")
                .range(0.0f, 2.5f, 0.01f)
                .formatter(decimal2Formatter)
                .getter(d -> d.profile().celestialLighting().ambientIntensityScale())
                .setter((d, v) -> updateCelestial(d, c -> new CelestialLightingProfile(
                        c.normalSunColor(), c.horizonSunColor(), c.sunTransitionMinAltitude(), c.sunTransitionMaxAltitude(), c.sunIntensityScale(),
                        c.moonColor(), c.moonIntensityScale(), c.moonPhaseFloor(), c.moonPhaseResponse(),
                        c.daySkyTint(), c.sunsetSkyTint(), c.nightSkyTint(), c.skyIntensityScale(),
                        c.dayAmbientTint(), c.nightAmbientTint(), Math.max(0.0f, v), c.sunPathRotation())))
                .defaultValue(d -> d.parentProfile().celestialLighting().ambientIntensityScale())
                .build());

        // ======================== ATMOSPHERE ========================
        specs.add(StyleParameterSpec.slider("atmo_fog_distance_start_ratio")
                .category(StyleCategory.ATMOSPHERE)
                .section("metallum.presets.section.atmosphere_fog")
                .nameKey("metallum.presets.param.fog")
                .tooltipKey("metallum.presets.param.fog.tooltip")
                .range(0.25f, 1.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(StyleDraft::fogStart)
                .setter(StyleDraft::withFogStart)
                .defaultValue(d -> d.parentProfile().atmosphere().fogDistanceStartRatio())
                .build());

        specs.add(StyleParameterSpec.slider("atmo_mist_density")
                .category(StyleCategory.ATMOSPHERE)
                .section("metallum.presets.section.atmosphere_fog")
                .nameKey("metallum.presets.param.mist_density")
                .tooltipKey("metallum.presets.param.mist_density.tooltip")
                .range(0.0f, 1.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(d -> d.profile().atmosphere().mistDensity())
                .setter((d, v) -> updateAtmosphere(d, a -> new AtmosphereProfile(
                        a.fogDistanceStartRatio(), a.sunsetAtmosphereWeight(), a.nightCoolWeight(),
                        a.rainDistanceScale(), a.thunderDistanceScale(), a.weatherDarkeningScale(),
                        a.dayAtmosphereWeight(), a.dayAtmosphereTint(), Math.clamp(v, 0.0f, 1.0f))))
                .defaultValue(d -> d.parentProfile().atmosphere().mistDensity())
                .build());

        specs.add(StyleParameterSpec.slider("atmo_day_weight")
                .category(StyleCategory.ATMOSPHERE)
                .section("metallum.presets.section.atmosphere_fog")
                .nameKey("metallum.presets.param.day_atmo_weight")
                .tooltipKey("metallum.presets.param.day_atmo_weight.tooltip")
                .range(0.0f, 1.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(d -> d.profile().atmosphere().dayAtmosphereWeight())
                .setter((d, v) -> updateAtmosphere(d, a -> new AtmosphereProfile(
                        a.fogDistanceStartRatio(), a.sunsetAtmosphereWeight(), a.nightCoolWeight(),
                        a.rainDistanceScale(), a.thunderDistanceScale(), a.weatherDarkeningScale(),
                        Math.clamp(v, 0.0f, 1.0f), a.dayAtmosphereTint(), a.mistDensity())))
                .defaultValue(d -> d.parentProfile().atmosphere().dayAtmosphereWeight())
                .build());

        specs.add(StyleParameterSpec.color("atmo_day_tint")
                .category(StyleCategory.ATMOSPHERE)
                .section("metallum.presets.section.atmosphere_fog")
                .nameKey("metallum.presets.param.day_atmo_tint")
                .tooltipKey("metallum.presets.param.day_atmo_tint.tooltip")
                .getter(d -> d.profile().atmosphere().dayAtmosphereTint())
                .setter((d, v) -> updateAtmosphere(d, a -> new AtmosphereProfile(
                        a.fogDistanceStartRatio(), a.sunsetAtmosphereWeight(), a.nightCoolWeight(),
                        a.rainDistanceScale(), a.thunderDistanceScale(), a.weatherDarkeningScale(),
                        a.dayAtmosphereWeight(), v, a.mistDensity())))
                .defaultValue(d -> d.parentProfile().atmosphere().dayAtmosphereTint())
                .build());

        specs.add(StyleParameterSpec.slider("atmo_sunset_weight")
                .category(StyleCategory.ATMOSPHERE)
                .section("metallum.presets.section.atmosphere_fog")
                .nameKey("metallum.presets.param.sunset_atmo_weight")
                .tooltipKey("metallum.presets.param.sunset_atmo_weight.tooltip")
                .range(0.0f, 1.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(d -> d.profile().atmosphere().sunsetAtmosphereWeight())
                .setter((d, v) -> updateAtmosphere(d, a -> new AtmosphereProfile(
                        a.fogDistanceStartRatio(), Math.clamp(v, 0.0f, 1.0f), a.nightCoolWeight(),
                        a.rainDistanceScale(), a.thunderDistanceScale(), a.weatherDarkeningScale(),
                        a.dayAtmosphereWeight(), a.dayAtmosphereTint(), a.mistDensity())))
                .defaultValue(d -> d.parentProfile().atmosphere().sunsetAtmosphereWeight())
                .build());

        specs.add(StyleParameterSpec.slider("atmo_night_cool_weight")
                .category(StyleCategory.ATMOSPHERE)
                .section("metallum.presets.section.atmosphere_weather")
                .nameKey("metallum.presets.param.night")
                .tooltipKey("metallum.presets.param.night.tooltip")
                .range(0.0f, 1.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(StyleDraft::nightCoolness)
                .setter(StyleDraft::withNightCoolness)
                .defaultValue(d -> d.parentProfile().atmosphere().nightCoolWeight())
                .build());

        specs.add(StyleParameterSpec.slider("atmo_rain_distance_scale")
                .category(StyleCategory.ATMOSPHERE)
                .section("metallum.presets.section.atmosphere_weather")
                .nameKey("metallum.presets.param.rain_distance_scale")
                .tooltipKey("metallum.presets.param.rain_distance_scale.tooltip")
                .range(0.0f, 1.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(d -> d.profile().atmosphere().rainDistanceScale())
                .setter((d, v) -> updateAtmosphere(d, a -> new AtmosphereProfile(
                        a.fogDistanceStartRatio(), a.sunsetAtmosphereWeight(), a.nightCoolWeight(),
                        Math.clamp(v, 0.0f, 1.0f), a.thunderDistanceScale(), a.weatherDarkeningScale(),
                        a.dayAtmosphereWeight(), a.dayAtmosphereTint(), a.mistDensity())))
                .defaultValue(d -> d.parentProfile().atmosphere().rainDistanceScale())
                .build());

        specs.add(StyleParameterSpec.slider("atmo_thunder_distance_scale")
                .category(StyleCategory.ATMOSPHERE)
                .section("metallum.presets.section.atmosphere_weather")
                .nameKey("metallum.presets.param.thunder_distance_scale")
                .tooltipKey("metallum.presets.param.thunder_distance_scale.tooltip")
                .range(0.0f, 1.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(d -> d.profile().atmosphere().thunderDistanceScale())
                .setter((d, v) -> updateAtmosphere(d, a -> new AtmosphereProfile(
                        a.fogDistanceStartRatio(), a.sunsetAtmosphereWeight(), a.nightCoolWeight(),
                        a.rainDistanceScale(), Math.clamp(v, 0.0f, 1.0f), a.weatherDarkeningScale(),
                        a.dayAtmosphereWeight(), a.dayAtmosphereTint(), a.mistDensity())))
                .defaultValue(d -> d.parentProfile().atmosphere().thunderDistanceScale())
                .build());

        specs.add(StyleParameterSpec.slider("atmo_weather_darkening_scale")
                .category(StyleCategory.ATMOSPHERE)
                .section("metallum.presets.section.atmosphere_weather")
                .nameKey("metallum.presets.param.weather_darkening_scale")
                .tooltipKey("metallum.presets.param.weather_darkening_scale.tooltip")
                .range(0.0f, 1.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(d -> d.profile().atmosphere().weatherDarkeningScale())
                .setter((d, v) -> updateAtmosphere(d, a -> new AtmosphereProfile(
                        a.fogDistanceStartRatio(), a.sunsetAtmosphereWeight(), a.nightCoolWeight(),
                        a.rainDistanceScale(), a.thunderDistanceScale(), Math.clamp(v, 0.0f, 1.0f),
                        a.dayAtmosphereWeight(), a.dayAtmosphereTint(), a.mistDensity())))
                .defaultValue(d -> d.parentProfile().atmosphere().weatherDarkeningScale())
                .build());

        specs.add(StyleParameterSpec.slider("cloud_thickness")
                .category(StyleCategory.ATMOSPHERE)
                .section("metallum.presets.section.atmosphere_clouds")
                .nameKey("metallum.presets.param.cloud_thickness")
                .tooltipKey("metallum.presets.param.cloud_thickness.tooltip")
                .range(0.0f, 1.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(d -> d.profile().clouds().thickness())
                .setter((d, v) -> d.withClouds(new CloudStyleProfile(
                        v, d.profile().clouds().softness(), d.profile().clouds().rim())))
                .defaultValue(d -> d.parentProfile().clouds().thickness())
                .build());

        specs.add(StyleParameterSpec.slider("cloud_softness")
                .category(StyleCategory.ATMOSPHERE)
                .section("metallum.presets.section.atmosphere_clouds")
                .nameKey("metallum.presets.param.cloud_softness")
                .tooltipKey("metallum.presets.param.cloud_softness.tooltip")
                .range(0.0f, 1.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(d -> d.profile().clouds().softness())
                .setter((d, v) -> d.withClouds(new CloudStyleProfile(
                        d.profile().clouds().thickness(), v, d.profile().clouds().rim())))
                .defaultValue(d -> d.parentProfile().clouds().softness())
                .build());

        specs.add(StyleParameterSpec.slider("cloud_rim")
                .category(StyleCategory.ATMOSPHERE)
                .section("metallum.presets.section.atmosphere_clouds")
                .nameKey("metallum.presets.param.cloud_rim")
                .tooltipKey("metallum.presets.param.cloud_rim.tooltip")
                .range(0.0f, 1.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(d -> d.profile().clouds().rim())
                .setter((d, v) -> d.withClouds(new CloudStyleProfile(
                        d.profile().clouds().thickness(), d.profile().clouds().softness(), v)))
                .defaultValue(d -> d.parentProfile().clouds().rim())
                .build());

        // ======================== WATER ========================
        specs.add(StyleParameterSpec.toggle("water_enhanced")
                .category(StyleCategory.WATER)
                .section("metallum.presets.section.water_general")
                .nameKey("metallum.presets.param.water_enhanced")
                .tooltipKey("metallum.presets.param.water_enhanced.tooltip")
                .getter(d -> d.waterDraft().enhanced())
                .setter((d, v) -> d.withWaterDraft(new StyleDraft.WaterDraft(
                        v, d.waterDraft().preservesPreReflectionAppearance(), d.waterDraft().waveStrength(),
                        d.waterDraft().displacementStrength(), d.waterDraft().reflectionStrength(),
                        d.waterDraft().refractionStrength(), d.waterDraft().reflectionBodyStrength(),
                        d.waterDraft().causticStrength(), d.waterDraft().roughness(),
                        d.waterDraft().transmission(), d.waterDraft().opticalDepth(), d.waterDraft().absorption(),
                        d.waterDraft().waveScale(), d.waterDraft().waveSpeed(),
                        d.waterDraft().skyReflectionStrength())))
                .defaultValue(d -> d.parentProfile().water().enhanced())
                .build());

        specs.add(StyleParameterSpec.toggle("water_preserve_appearance")
                .category(StyleCategory.WATER)
                .section("metallum.presets.section.water_general")
                .nameKey("metallum.presets.param.water_preserve_appearance")
                .tooltipKey("metallum.presets.param.water_preserve_appearance.tooltip")
                .getter(d -> d.waterDraft().preservesPreReflectionAppearance())
                .setter((d, v) -> d.withWaterDraft(new StyleDraft.WaterDraft(
                        d.waterDraft().enhanced(), v, d.waterDraft().waveStrength(),
                        d.waterDraft().displacementStrength(), d.waterDraft().reflectionStrength(),
                        d.waterDraft().refractionStrength(), d.waterDraft().reflectionBodyStrength(),
                        d.waterDraft().causticStrength(), d.waterDraft().roughness(),
                        d.waterDraft().transmission(), d.waterDraft().opticalDepth(), d.waterDraft().absorption(),
                        d.waterDraft().waveScale(), d.waterDraft().waveSpeed(),
                        d.waterDraft().skyReflectionStrength())))
                .defaultValue(d -> d.parentProfile().water().preservesPreReflectionAppearance())
                .availability(waterOpticsAvailability)
                .build());

        specs.add(StyleParameterSpec.slider("water_wave_strength")
                .category(StyleCategory.WATER)
                .section("metallum.presets.section.water_general")
                .nameKey("metallum.presets.param.water_wave_strength")
                .tooltipKey("metallum.presets.param.water_wave_strength.tooltip")
                .range(0.0f, 1.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(d -> d.waterDraft().waveStrength())
                .setter((d, v) -> d.withWaterDraft(new StyleDraft.WaterDraft(
                        d.waterDraft().enhanced(), d.waterDraft().preservesPreReflectionAppearance(), v,
                        d.waterDraft().displacementStrength(), d.waterDraft().reflectionStrength(),
                        d.waterDraft().refractionStrength(), d.waterDraft().reflectionBodyStrength(),
                        d.waterDraft().causticStrength(), d.waterDraft().roughness(),
                        d.waterDraft().transmission(), d.waterDraft().opticalDepth(), d.waterDraft().absorption(),
                        d.waterDraft().waveScale(), d.waterDraft().waveSpeed(),
                        d.waterDraft().skyReflectionStrength())))
                .defaultValue(d -> d.parentProfile().water().waveStrength())
                .build());

        specs.add(StyleParameterSpec.slider("water_displacement_strength")
                .category(StyleCategory.WATER)
                .section("metallum.presets.section.water_surface")
                .nameKey("metallum.presets.param.water_displacement")
                .tooltipKey("metallum.presets.param.water_displacement.tooltip")
                .range(0.0f, 1.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(d -> d.waterDraft().displacementStrength())
                .setter((d, v) -> d.withWaterDraft(new StyleDraft.WaterDraft(
                        d.waterDraft().enhanced(), d.waterDraft().preservesPreReflectionAppearance(),
                        d.waterDraft().waveStrength(), v, d.waterDraft().reflectionStrength(),
                        d.waterDraft().refractionStrength(), d.waterDraft().reflectionBodyStrength(),
                        d.waterDraft().causticStrength(), d.waterDraft().roughness(),
                        d.waterDraft().transmission(), d.waterDraft().opticalDepth(), d.waterDraft().absorption(),
                        d.waterDraft().waveScale(), d.waterDraft().waveSpeed(),
                        d.waterDraft().skyReflectionStrength())))
                .defaultValue(d -> d.parentProfile().water().displacementStrength())
                .availability(waterOpticsAvailability)
                .build());

        specs.add(StyleParameterSpec.slider("water_wave_scale")
                .category(StyleCategory.WATER)
                .section("metallum.presets.section.water_surface")
                .nameKey("metallum.presets.param.water_wave_scale")
                .tooltipKey("metallum.presets.param.water_wave_scale.tooltip")
                .range(WaterStyleProfile.MIN_WAVE_SCALE, WaterStyleProfile.MAX_WAVE_SCALE, 0.05f)
                .formatter(scale2Formatter)
                .getter(d -> d.waterDraft().waveScale())
                .setter((d, v) -> d.withWaterDraft(d.waterDraft().withWaveScale(v)))
                .defaultValue(d -> d.parentProfile().water().waveScale())
                .availability(waterOpticsAvailability)
                .build());

        specs.add(StyleParameterSpec.slider("water_wave_speed")
                .category(StyleCategory.WATER)
                .section("metallum.presets.section.water_surface")
                .nameKey("metallum.presets.param.water_wave_speed")
                .tooltipKey("metallum.presets.param.water_wave_speed.tooltip")
                .range(WaterStyleProfile.MIN_WAVE_SPEED, WaterStyleProfile.MAX_WAVE_SPEED, 0.05f)
                .formatter(scale2Formatter)
                .getter(d -> d.waterDraft().waveSpeed())
                .setter((d, v) -> d.withWaterDraft(d.waterDraft().withWaveSpeed(v)))
                .defaultValue(d -> d.parentProfile().water().waveSpeed())
                .availability(waterOpticsAvailability)
                .build());

        specs.add(StyleParameterSpec.slider("water_roughness")
                .category(StyleCategory.WATER)
                .section("metallum.presets.section.water_surface")
                .nameKey("metallum.presets.param.water_roughness")
                .tooltipKey("metallum.presets.param.water_roughness.tooltip")
                .range(0.005f, 0.50f, 0.005f)
                .formatter(decimal3Formatter)
                .getter(d -> d.waterDraft().roughness())
                .setter((d, v) -> d.withWaterDraft(new StyleDraft.WaterDraft(
                        d.waterDraft().enhanced(), d.waterDraft().preservesPreReflectionAppearance(),
                        d.waterDraft().waveStrength(), d.waterDraft().displacementStrength(),
                        d.waterDraft().reflectionStrength(), d.waterDraft().refractionStrength(),
                        d.waterDraft().reflectionBodyStrength(), d.waterDraft().causticStrength(),
                        v, d.waterDraft().transmission(), d.waterDraft().opticalDepth(), d.waterDraft().absorption(),
                        d.waterDraft().waveScale(), d.waterDraft().waveSpeed(),
                        d.waterDraft().skyReflectionStrength())))
                .defaultValue(d -> d.parentProfile().water().roughness())
                .availability(waterOpticsAvailability)
                .build());

        specs.add(StyleParameterSpec.slider("water_reflection_strength")
                .category(StyleCategory.WATER)
                .section("metallum.presets.section.water_surface")
                .nameKey("metallum.presets.param.water_reflection")
                .tooltipKey("metallum.presets.param.water_reflection.tooltip")
                .range(0.0f, 1.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(d -> d.waterDraft().reflectionStrength())
                .setter((d, v) -> d.withWaterDraft(new StyleDraft.WaterDraft(
                        d.waterDraft().enhanced(), d.waterDraft().preservesPreReflectionAppearance(),
                        d.waterDraft().waveStrength(), d.waterDraft().displacementStrength(),
                        v, d.waterDraft().refractionStrength(),
                        d.waterDraft().reflectionBodyStrength(), d.waterDraft().causticStrength(),
                        d.waterDraft().roughness(), d.waterDraft().transmission(),
                        d.waterDraft().opticalDepth(), d.waterDraft().absorption(),
                        d.waterDraft().waveScale(), d.waterDraft().waveSpeed(),
                        d.waterDraft().skyReflectionStrength())))
                .defaultValue(d -> d.parentProfile().water().reflectionStrength())
                .availability(waterOpticsAvailability)
                .build());

        specs.add(StyleParameterSpec.slider("water_sky_reflection_strength")
                .category(StyleCategory.WATER)
                .section("metallum.presets.section.water_surface")
                .nameKey("metallum.presets.param.water_sky_reflection")
                .tooltipKey("metallum.presets.param.water_sky_reflection.tooltip")
                .range(0.0f, 1.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(d -> d.waterDraft().skyReflectionStrength())
                .setter((d, v) -> d.withWaterDraft(d.waterDraft().withSkyReflectionStrength(v)))
                .defaultValue(d -> d.parentProfile().water().skyReflectionStrength())
                .availability(waterOpticsAvailability)
                .build());

        specs.add(StyleParameterSpec.slider("water_reflection_body_strength")
                .category(StyleCategory.WATER)
                .section("metallum.presets.section.water_surface")
                .nameKey("metallum.presets.param.water_reflection_body")
                .tooltipKey("metallum.presets.param.water_reflection_body.tooltip")
                .range(0.0f, 1.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(d -> d.waterDraft().reflectionBodyStrength())
                .setter((d, v) -> d.withWaterDraft(new StyleDraft.WaterDraft(
                        d.waterDraft().enhanced(), d.waterDraft().preservesPreReflectionAppearance(),
                        d.waterDraft().waveStrength(), d.waterDraft().displacementStrength(),
                        d.waterDraft().reflectionStrength(), d.waterDraft().refractionStrength(),
                        v, d.waterDraft().causticStrength(),
                        d.waterDraft().roughness(), d.waterDraft().transmission(),
                        d.waterDraft().opticalDepth(), d.waterDraft().absorption(),
                        d.waterDraft().waveScale(), d.waterDraft().waveSpeed(),
                        d.waterDraft().skyReflectionStrength())))
                .defaultValue(d -> d.parentProfile().water().reflectionBodyStrength())
                .availability(waterOpticsAvailability)
                .build());

        specs.add(StyleParameterSpec.slider("water_refraction_strength")
                .category(StyleCategory.WATER)
                .section("metallum.presets.section.water_optics")
                .nameKey("metallum.presets.param.water_refraction")
                .tooltipKey("metallum.presets.param.water_refraction.tooltip")
                .range(0.0f, 1.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(d -> d.waterDraft().refractionStrength())
                .setter((d, v) -> d.withWaterDraft(new StyleDraft.WaterDraft(
                        d.waterDraft().enhanced(), d.waterDraft().preservesPreReflectionAppearance(),
                        d.waterDraft().waveStrength(), d.waterDraft().displacementStrength(),
                        d.waterDraft().reflectionStrength(), v,
                        d.waterDraft().reflectionBodyStrength(), d.waterDraft().causticStrength(),
                        d.waterDraft().roughness(), d.waterDraft().transmission(),
                        d.waterDraft().opticalDepth(), d.waterDraft().absorption(),
                        d.waterDraft().waveScale(), d.waterDraft().waveSpeed(),
                        d.waterDraft().skyReflectionStrength())))
                .defaultValue(d -> d.parentProfile().water().refractionStrength())
                .availability(waterOpticsAvailability)
                .build());

        specs.add(StyleParameterSpec.slider("water_caustic_strength")
                .category(StyleCategory.WATER)
                .section("metallum.presets.section.water_optics")
                .nameKey("metallum.presets.param.water_caustics")
                .tooltipKey("metallum.options.water_caustics_strength.tooltip")
                .range(0.0f, 1.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(d -> d.waterDraft().causticStrength())
                .setter((d, v) -> d.withWaterDraft(new StyleDraft.WaterDraft(
                        d.waterDraft().enhanced(), d.waterDraft().preservesPreReflectionAppearance(),
                        d.waterDraft().waveStrength(), d.waterDraft().displacementStrength(),
                        d.waterDraft().reflectionStrength(), d.waterDraft().refractionStrength(),
                        d.waterDraft().reflectionBodyStrength(), v,
                        d.waterDraft().roughness(), d.waterDraft().transmission(),
                        d.waterDraft().opticalDepth(), d.waterDraft().absorption(),
                        d.waterDraft().waveScale(), d.waterDraft().waveSpeed(),
                        d.waterDraft().skyReflectionStrength())))
                .defaultValue(d -> d.parentProfile().water().causticStrength())
                .availability(waterOpticsAvailability)
                .build());

        specs.add(StyleParameterSpec.slider("water_transmission")
                .category(StyleCategory.WATER)
                .section("metallum.presets.section.water_optics")
                .nameKey("metallum.presets.param.water_transmission")
                .tooltipKey("metallum.presets.param.water_transmission.tooltip")
                .range(0.0f, 1.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(d -> d.waterDraft().transmission())
                .setter((d, v) -> d.withWaterDraft(new StyleDraft.WaterDraft(
                        d.waterDraft().enhanced(), d.waterDraft().preservesPreReflectionAppearance(),
                        d.waterDraft().waveStrength(), d.waterDraft().displacementStrength(),
                        d.waterDraft().reflectionStrength(), d.waterDraft().refractionStrength(),
                        d.waterDraft().reflectionBodyStrength(), d.waterDraft().causticStrength(),
                        d.waterDraft().roughness(), v, d.waterDraft().opticalDepth(), d.waterDraft().absorption(),
                        d.waterDraft().waveScale(), d.waterDraft().waveSpeed(),
                        d.waterDraft().skyReflectionStrength())))
                .defaultValue(d -> d.parentProfile().water().transmission())
                .availability(waterOpticsAvailability)
                .build());

        specs.add(StyleParameterSpec.slider("water_optical_depth")
                .category(StyleCategory.WATER)
                .section("metallum.presets.section.water_optics")
                .nameKey("metallum.presets.param.water_optical_depth")
                .tooltipKey("metallum.presets.param.water_optical_depth.tooltip")
                .range(0.0f, 16.0f, 0.1f)
                .formatter(metersFormatter)
                .getter(d -> d.waterDraft().opticalDepth())
                .setter((d, v) -> d.withWaterDraft(new StyleDraft.WaterDraft(
                        d.waterDraft().enhanced(), d.waterDraft().preservesPreReflectionAppearance(),
                        d.waterDraft().waveStrength(), d.waterDraft().displacementStrength(),
                        d.waterDraft().reflectionStrength(), d.waterDraft().refractionStrength(),
                        d.waterDraft().reflectionBodyStrength(), d.waterDraft().causticStrength(),
                        d.waterDraft().roughness(), d.waterDraft().transmission(), Math.max(0.0f, v),
                        d.waterDraft().absorption(),
                        d.waterDraft().waveScale(), d.waterDraft().waveSpeed(),
                        d.waterDraft().skyReflectionStrength())))
                .defaultValue(d -> d.parentProfile().water().opticalDepth())
                .availability(waterOpticsAvailability)
                .build());

        specs.add(StyleParameterSpec.color("water_absorption_color")
                .category(StyleCategory.WATER)
                .section("metallum.presets.section.water_optics")
                .nameKey("metallum.presets.param.water_absorption")
                .tooltipKey("metallum.presets.param.water_absorption.tooltip")
                .getter(d -> d.waterDraft().absorption())
                .setter((d, v) -> d.withWaterDraft(new StyleDraft.WaterDraft(
                        d.waterDraft().enhanced(), d.waterDraft().preservesPreReflectionAppearance(),
                        d.waterDraft().waveStrength(), d.waterDraft().displacementStrength(),
                        d.waterDraft().reflectionStrength(), d.waterDraft().refractionStrength(),
                        d.waterDraft().reflectionBodyStrength(), d.waterDraft().causticStrength(),
                        d.waterDraft().roughness(), d.waterDraft().transmission(), d.waterDraft().opticalDepth(), v,
                        d.waterDraft().waveScale(), d.waterDraft().waveSpeed(),
                        d.waterDraft().skyReflectionStrength())))
                .defaultValue(d -> d.parentProfile().water().absorption())
                .availability(waterOpticsAvailability)
                .build());

        // ======================== LIGHTING & MATERIALS ========================
        specs.add(StyleParameterSpec.slider("gi_diffuse_strength")
                .category(StyleCategory.LIGHTING_MATERIALS)
                .section("metallum.presets.section.lighting_gi")
                .nameKey("metallum.presets.param.gi_diffuse_strength")
                .tooltipKey("metallum.presets.param.gi_diffuse_strength.tooltip")
                .range(0.0f, VisualStyleProfile.MAX_EFFECT_STRENGTH, 0.01f)
                .formatter(percentFormatter)
                .getter(d -> d.profile().giDiffuseStrength())
                .setter((d, v) -> d.withLighting(v, d.profile().thinSssStrength()))
                .defaultValue(d -> d.parentProfile().giDiffuseStrength())
                .availability(ignored -> giAvailability.get())
                .build());

        specs.add(StyleParameterSpec.slider("gi_bounce_saturation")
                .category(StyleCategory.LIGHTING_MATERIALS)
                .section("metallum.presets.section.lighting_gi")
                .nameKey("metallum.presets.param.gi_bounce_saturation")
                .tooltipKey("metallum.presets.param.gi_bounce_saturation.tooltip")
                .range(0.0f, VisualStyleProfile.MAX_GI_BOUNCE_SATURATION, 0.01f)
                .formatter(percentFormatter)
                .getter(d -> d.profile().giBounceSaturation())
                .setter(StyleDraft::withGiBounceSaturation)
                .defaultValue(d -> d.parentProfile().giBounceSaturation())
                .availability(ignored -> giAvailability.get())
                .build());

        specs.add(StyleParameterSpec.color("blocklight_color")
                .category(StyleCategory.LIGHTING_MATERIALS)
                .section("metallum.presets.section.lighting_blocklight")
                .nameKey("metallum.presets.param.blocklight_color")
                .tooltipKey("metallum.presets.param.blocklight_color.tooltip")
                .getter(d -> d.profile().blocklightColor())
                .setter(StyleDraft::withBlocklightColor)
                .defaultValue(d -> d.parentProfile().blocklightColor())
                .build());

        specs.add(StyleParameterSpec.slider("blocklight_intensity")
                .category(StyleCategory.LIGHTING_MATERIALS)
                .section("metallum.presets.section.lighting_blocklight")
                .nameKey("metallum.presets.param.blocklight_intensity")
                .tooltipKey("metallum.presets.param.blocklight_intensity.tooltip")
                .range(0.0f, VisualStyleProfile.MAX_BLOCKLIGHT_INTENSITY, 0.05f)
                .formatter(decimal2Formatter)
                .getter(d -> d.profile().blocklightIntensity())
                .setter(StyleDraft::withBlocklightIntensity)
                .defaultValue(d -> d.parentProfile().blocklightIntensity())
                .build());

        specs.add(StyleParameterSpec.slider("light_local_god_ray_strength")
                .category(StyleCategory.LIGHTING_MATERIALS)
                .section("metallum.presets.section.lighting_blocklight")
                .nameKey("metallum.presets.param.local_rays")
                .tooltipKey("metallum.presets.param.local_rays.tooltip")
                .range(0.0f, VisualStyleProfile.MAX_LOCAL_GOD_RAY_STRENGTH, 0.01f)
                .formatter(percentFormatter)
                .getter(d -> d.profile().localGodRayStrength())
                .setter(StyleDraft::withLocalGodRayStrength)
                .defaultValue(d -> d.parentProfile().localGodRayStrength())
                .availability(ignored -> localRaysAvailability.get())
                .build());

        specs.add(StyleParameterSpec.slider("light_thin_sss_strength")
                .category(StyleCategory.LIGHTING_MATERIALS)
                .section("metallum.presets.section.lighting_materials")
                .nameKey("metallum.presets.param.sss")
                .tooltipKey("metallum.presets.edit.sss.tooltip")
                .range(0.0f, ThinSssConfig.MAX_STRENGTH, 0.01f)
                .formatter(percentFormatter)
                .getter(StyleDraft::thinSssStrength)
                .setter(StyleDraft::withThinSssStrength)
                .defaultValue(d -> d.parentPostProcess().thinSssUserStrength())
                .availability(ignored -> thinSssAvailability.get())
                .build());

        specs.add(StyleParameterSpec.slider("emissive_strength")
                .category(StyleCategory.LIGHTING_MATERIALS)
                .section("metallum.presets.section.lighting_materials")
                .nameKey("metallum.presets.param.emissive_strength")
                .tooltipKey("metallum.presets.param.emissive_strength.tooltip")
                .range(0.0f, VisualStyleProfile.MAX_EMISSIVE_STRENGTH, 0.05f)
                .formatter(decimal2Formatter)
                .getter(d -> d.profile().emissiveStrength())
                .setter(StyleDraft::withEmissiveStrength)
                .defaultValue(d -> d.parentProfile().emissiveStrength())
                .build());

        specs.add(StyleParameterSpec.slider("rain_wetness_strength")
                .category(StyleCategory.LIGHTING_MATERIALS)
                .section("metallum.presets.section.lighting_materials")
                .nameKey("metallum.presets.param.rain_wetness_strength")
                .tooltipKey("metallum.presets.param.rain_wetness_strength.tooltip")
                .range(0.0f, VisualStyleProfile.MAX_RAIN_WETNESS_STRENGTH, 0.01f)
                .formatter(percentFormatter)
                .getter(d -> d.profile().rainWetnessStrength())
                .setter(StyleDraft::withRainWetnessStrength)
                .defaultValue(d -> d.parentProfile().rainWetnessStrength())
                .build());

        // ======================== COLOR_POST ========================
        Supplier<Function<StyleDraft, StyleParameterSpec.Availability>> autoExposureAvailability = () -> draft ->
                draft.colorGrading().autoExposureEnabled()
                        ? StyleParameterSpec.Availability.AVAILABLE
                        : StyleParameterSpec.Availability.disabled(
                                Component.translatable("metallum.presets.requires.auto_exposure"));

        specs.add(StyleParameterSpec.<TonemapOperator>cycle("tonemap_operator")
                .category(StyleCategory.COLOR_POST)
                .section("metallum.presets.section.tonemapping")
                .nameKey("metallum.presets.param.tonemap_operator")
                .tooltipKey("metallum.presets.param.tonemap_operator.tooltip")
                .choices(List.of(TonemapOperator.values()))
                .formatter(op -> Component.translatable(op.translationKey()))
                .getter(d -> d.colorGrading().tonemapOperator())
                .setter((d, v) -> d.withColorGrading(d.colorGrading().withTonemapOperator(v)))
                .defaultValue(d -> d.parentPostProcess().colorGrading().tonemapOperator())
                .build());

        specs.add(StyleParameterSpec.slider("exposure_ev")
                .category(StyleCategory.COLOR_POST)
                .section("metallum.presets.section.tonemapping")
                .nameKey("metallum.presets.param.exposure_ev")
                .tooltipKey("metallum.presets.param.exposure_ev.tooltip")
                .range(ColorGradingProfile.MIN_EXPOSURE_EV, ColorGradingProfile.MAX_EXPOSURE_EV, 0.05f)
                .formatter(evFormatter)
                .getter(d -> d.colorGrading().exposureEv())
                .setter((d, v) -> d.withColorGrading(d.colorGrading().withExposureEv(v)))
                .defaultValue(d -> d.parentPostProcess().colorGrading().exposureEv())
                .build());

        specs.add(StyleParameterSpec.toggle("auto_exposure_enabled")
                .category(StyleCategory.COLOR_POST)
                .section("metallum.presets.section.tonemapping")
                .nameKey("metallum.presets.param.auto_exposure_enabled")
                .tooltipKey("metallum.presets.param.auto_exposure_enabled.tooltip")
                .getter(d -> d.colorGrading().autoExposureEnabled())
                .setter((d, v) -> d.withColorGrading(d.colorGrading().withAutoExposureEnabled(v)))
                .defaultValue(d -> d.parentPostProcess().colorGrading().autoExposureEnabled())
                .build());

        specs.add(StyleParameterSpec.slider("auto_exposure_min_ev")
                .category(StyleCategory.COLOR_POST)
                .section("metallum.presets.section.tonemapping")
                .nameKey("metallum.presets.param.auto_exposure_min_ev")
                .tooltipKey("metallum.presets.param.auto_exposure_min_ev.tooltip")
                .range(ColorGradingProfile.MIN_AUTO_MIN_EV, ColorGradingProfile.MAX_AUTO_MIN_EV, 0.1f)
                .formatter(evFormatter)
                .getter(d -> d.colorGrading().autoExposureMinEv())
                .setter((d, v) -> d.withColorGrading(d.colorGrading().withAutoExposureMinEv(v)))
                .defaultValue(d -> d.parentPostProcess().colorGrading().autoExposureMinEv())
                .availability(autoExposureAvailability.get())
                .build());

        specs.add(StyleParameterSpec.slider("auto_exposure_max_ev")
                .category(StyleCategory.COLOR_POST)
                .section("metallum.presets.section.tonemapping")
                .nameKey("metallum.presets.param.auto_exposure_max_ev")
                .tooltipKey("metallum.presets.param.auto_exposure_max_ev.tooltip")
                .range(ColorGradingProfile.MIN_AUTO_MAX_EV, ColorGradingProfile.MAX_AUTO_MAX_EV, 0.1f)
                .formatter(evFormatter)
                .getter(d -> d.colorGrading().autoExposureMaxEv())
                .setter((d, v) -> d.withColorGrading(d.colorGrading().withAutoExposureMaxEv(v)))
                .defaultValue(d -> d.parentPostProcess().colorGrading().autoExposureMaxEv())
                .availability(autoExposureAvailability.get())
                .build());

        specs.add(StyleParameterSpec.slider("auto_exposure_speed")
                .category(StyleCategory.COLOR_POST)
                .section("metallum.presets.section.tonemapping")
                .nameKey("metallum.presets.param.auto_exposure_speed")
                .tooltipKey("metallum.presets.param.auto_exposure_speed.tooltip")
                .range(ColorGradingProfile.MIN_AUTO_SPEED, ColorGradingProfile.MAX_AUTO_SPEED, 0.1f)
                .formatter(speedFormatter)
                .getter(d -> d.colorGrading().autoExposureSpeed())
                .setter((d, v) -> d.withColorGrading(d.colorGrading().withAutoExposureSpeed(v)))
                .defaultValue(d -> d.parentPostProcess().colorGrading().autoExposureSpeed())
                .availability(autoExposureAvailability.get())
                .build());

        specs.add(StyleParameterSpec.slider("contrast")
                .category(StyleCategory.COLOR_POST)
                .section("metallum.presets.section.color_grading")
                .nameKey("metallum.presets.param.contrast")
                .tooltipKey("metallum.presets.param.contrast.tooltip")
                .range(ColorGradingProfile.MIN_CONTRAST, ColorGradingProfile.MAX_CONTRAST, 0.01f)
                .formatter(percentFormatter)
                .getter(d -> d.colorGrading().contrast())
                .setter((d, v) -> d.withColorGrading(d.colorGrading().withContrast(v)))
                .defaultValue(d -> d.parentPostProcess().colorGrading().contrast())
                .build());

        specs.add(StyleParameterSpec.slider("saturation")
                .category(StyleCategory.COLOR_POST)
                .section("metallum.presets.section.color_grading")
                .nameKey("metallum.presets.param.saturation")
                .tooltipKey("metallum.presets.param.saturation.tooltip")
                .range(ColorGradingProfile.MIN_SATURATION, ColorGradingProfile.MAX_SATURATION, 0.01f)
                .formatter(percentFormatter)
                .getter(d -> d.colorGrading().saturation())
                .setter((d, v) -> d.withColorGrading(d.colorGrading().withSaturation(v)))
                .defaultValue(d -> d.parentPostProcess().colorGrading().saturation())
                .build());

        specs.add(StyleParameterSpec.slider("vibrance")
                .category(StyleCategory.COLOR_POST)
                .section("metallum.presets.section.color_grading")
                .nameKey("metallum.presets.param.vibrance")
                .tooltipKey("metallum.presets.param.vibrance.tooltip")
                .range(-1.0f, 1.0f, 0.01f)
                .formatter(signedPercentFormatter)
                .getter(d -> d.colorGrading().vibrance())
                .setter((d, v) -> d.withColorGrading(d.colorGrading().withVibrance(v)))
                .defaultValue(d -> d.parentPostProcess().colorGrading().vibrance())
                .build());

        specs.add(StyleParameterSpec.slider("white_balance_temp")
                .category(StyleCategory.COLOR_POST)
                .section("metallum.presets.section.color_grading")
                .nameKey("metallum.presets.param.white_balance_temp")
                .tooltipKey("metallum.presets.param.white_balance_temp.tooltip")
                .range(-1.0f, 1.0f, 0.01f)
                .formatter(signedPercentFormatter)
                .getter(d -> d.colorGrading().whiteBalanceTemp())
                .setter((d, v) -> d.withColorGrading(d.colorGrading().withWhiteBalanceTemp(v)))
                .defaultValue(d -> d.parentPostProcess().colorGrading().whiteBalanceTemp())
                .build());

        specs.add(StyleParameterSpec.slider("white_balance_tint")
                .category(StyleCategory.COLOR_POST)
                .section("metallum.presets.section.color_grading")
                .nameKey("metallum.presets.param.white_balance_tint")
                .tooltipKey("metallum.presets.param.white_balance_tint.tooltip")
                .range(-1.0f, 1.0f, 0.01f)
                .formatter(signedPercentFormatter)
                .getter(d -> d.colorGrading().whiteBalanceTint())
                .setter((d, v) -> d.withColorGrading(d.colorGrading().withWhiteBalanceTint(v)))
                .defaultValue(d -> d.parentPostProcess().colorGrading().whiteBalanceTint())
                .build());

        specs.add(StyleParameterSpec.resourcePicker("lut_id")
                .category(StyleCategory.COLOR_POST)
                .section("metallum.presets.section.lut_effects")
                .nameKey("metallum.presets.param.lut_id")
                .tooltipKey("metallum.presets.param.lut_id.tooltip")
                .formatter(id -> {
                    if (id == null || id.isBlank() || ColorGradingProfile.LUT_NONE.equalsIgnoreCase(id)) {
                        return Component.translatable("metallum.presets.lut.none");
                    }
                    return LutRegistry.global().find(id)
                            .<Component>map(lut -> Component.literal(lut.title()))
                            .orElseGet(() -> Component.literal(id));
                })
                .getter(d -> d.colorGrading().lutId())
                .setter((d, v) -> d.withColorGrading(d.colorGrading().withLutId(v)))
                .defaultValue(d -> d.parentPostProcess().colorGrading().lutId())
                .build());

        specs.add(StyleParameterSpec.slider("lut_strength")
                .category(StyleCategory.COLOR_POST)
                .section("metallum.presets.section.lut_effects")
                .nameKey("metallum.presets.param.lut_strength")
                .tooltipKey("metallum.presets.param.lut_strength.tooltip")
                .range(0.0f, 1.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(d -> d.colorGrading().lutStrength())
                .setter((d, v) -> d.withColorGrading(d.colorGrading().withLutStrength(v)))
                .defaultValue(d -> d.parentPostProcess().colorGrading().lutStrength())
                .availability(draft -> draft.colorGrading().hasLut()
                        ? StyleParameterSpec.Availability.AVAILABLE
                        : StyleParameterSpec.Availability.disabled(
                                Component.translatable("metallum.presets.requires.lut")))
                .build());

        specs.add(StyleParameterSpec.slider("vignette_strength")
                .category(StyleCategory.COLOR_POST)
                .section("metallum.presets.section.lut_effects")
                .nameKey("metallum.presets.param.vignette_strength")
                .tooltipKey("metallum.presets.param.vignette_strength.tooltip")
                .range(0.0f, 1.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(d -> d.colorGrading().vignetteStrength())
                .setter((d, v) -> d.withColorGrading(d.colorGrading().withVignetteStrength(v)))
                .defaultValue(d -> d.parentPostProcess().colorGrading().vignetteStrength())
                .build());

        specs.add(StyleParameterSpec.slider("post_hdr_strength")
                .category(StyleCategory.COLOR_POST)
                .section("metallum.presets.section.lut_effects")
                .nameKey("metallum.presets.param.hdr")
                .tooltipKey("metallum.options.hdr_strength.tooltip")
                .range(0.0f, 2.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(StyleDraft::hdrStrength)
                .setter(StyleDraft::withHdrStrength)
                .defaultValue(d -> d.parentPostProcess().hdrStrength())
                .availability(ignored -> hdrAvailability.get())
                .build());

        specs.add(StyleParameterSpec.slider("post_bloom_strength")
                .category(StyleCategory.COLOR_POST)
                .section("metallum.presets.section.lut_effects")
                .nameKey("metallum.presets.param.bloom")
                .tooltipKey("metallum.options.bloom_strength.tooltip")
                .range(0.0f, 1.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(StyleDraft::bloomStrength)
                .setter(StyleDraft::withBloomStrength)
                .defaultValue(d -> d.parentPostProcess().bloomStrength())
                .availability(ignored -> hdrAvailability.get())
                .build());

        specs.add(StyleParameterSpec.slider("post_god_ray_intensity")
                .category(StyleCategory.COLOR_POST)
                .section("metallum.presets.section.lut_effects")
                .nameKey("metallum.presets.param.rays")
                .tooltipKey("metallum.options.god_ray_intensity.tooltip")
                .range(0.0f, 1.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(StyleDraft::godRayIntensity)
                .setter(StyleDraft::withGodRayIntensity)
                .defaultValue(d -> d.parentPostProcess().godRayIntensity())
                .availability(ignored -> raysAvailability.get())
                .build());

        // ======================== DIMENSIONS & CONTEXT OVERRIDES ========================
        Function<StyleDraft, StyleParameterSpec.Availability> contextEnabledAvailability = d ->
                d.activeContextDraft().enabled()
                        ? StyleParameterSpec.Availability.AVAILABLE
                        : StyleParameterSpec.Availability.disabled(
                                Component.translatable("metallum.presets.requires.context_override"));
        Function<StyleDraft, StyleParameterSpec.Availability> contextGiAvailability = d -> {
            StyleParameterSpec.Availability ctxAvail = contextEnabledAvailability.apply(d);
            return !ctxAvail.available() ? ctxAvail : giAvailability.get();
        };
        Function<StyleDraft, StyleParameterSpec.Availability> contextLutStrengthAvailability = d -> {
            StyleParameterSpec.Availability ctxAvail = contextEnabledAvailability.apply(d);
            if (!ctxAvail.available()) {
                return ctxAvail;
            }
            boolean hasLut = d.activeContextDraft().values().lutId() != null || d.colorGrading().hasLut();
            return hasLut
                    ? StyleParameterSpec.Availability.AVAILABLE
                    : StyleParameterSpec.Availability.disabled(Component.translatable("metallum.presets.requires.lut"));
        };
        Function<StyleDraft, StyleParameterSpec.Availability> contextWaterOpticsAvailability = d -> {
            StyleParameterSpec.Availability ctxAvail = contextEnabledAvailability.apply(d);
            return !ctxAvail.available() ? ctxAvail : waterOpticsAvailability.apply(d);
        };

        specs.add(StyleParameterSpec.toggle("ctx_override_enabled")
                .category(StyleCategory.DIMENSIONS)
                .section("metallum.presets.section.dim_context")
                .nameKey("metallum.presets.param.ctx_override_enabled")
                .tooltipKey("metallum.presets.param.ctx_override_enabled.tooltip")
                .getter(d -> d.activeContextDraft().enabled())
                .setter((d, v) -> d.withActiveContextDraft(d.activeContextDraft().withEnabled(v)))
                .defaultValue(d -> !d.parentActiveContextOverride().isEmpty())
                .build());

        specs.add(StyleParameterSpec.color("ctx_fog_color")
                .category(StyleCategory.DIMENSIONS)
                .section("metallum.presets.section.dim_fog")
                .nameKey("metallum.presets.param.ctx_fog_color")
                .tooltipKey("metallum.presets.param.ctx_fog_color.tooltip")
                .getter(d -> ctxFogColor(d.activeContext(), d.activeContextDraft().values()))
                .setter((d, v) -> d.updateActiveContextValues(ov -> ov.withFogColor(v)))
                .defaultValue(d -> ctxFogColor(d.activeContext(), d.parentActiveContextOverride()))
                .availability(contextEnabledAvailability)
                .build());

        specs.add(StyleParameterSpec.slider("ctx_fog_start_ratio")
                .category(StyleCategory.DIMENSIONS)
                .section("metallum.presets.section.dim_fog")
                .nameKey("metallum.presets.param.ctx_fog_start")
                .tooltipKey("metallum.presets.param.ctx_fog_start.tooltip")
                .range(0.05f, 1.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(d -> ctxFogStart(d, d.activeContextDraft().values()))
                .setter((d, v) -> d.updateActiveContextValues(ov -> ov.withFogStartRatio(v)))
                .defaultValue(d -> ctxFogStart(d, d.parentActiveContextOverride()))
                .availability(contextEnabledAvailability)
                .build());

        specs.add(StyleParameterSpec.slider("ctx_fog_density_scale")
                .category(StyleCategory.DIMENSIONS)
                .section("metallum.presets.section.dim_fog")
                .nameKey("metallum.presets.param.ctx_fog_density")
                .tooltipKey("metallum.presets.param.ctx_fog_density.tooltip")
                .range(0.10f, 4.0f, 0.05f)
                .formatter(scale2Formatter)
                .getter(d -> ctxFogDensity(d.activeContextDraft().values()))
                .setter((d, v) -> d.updateActiveContextValues(ov -> ov.withFogDensityScale(v)))
                .defaultValue(d -> ctxFogDensity(d.parentActiveContextOverride()))
                .availability(contextEnabledAvailability)
                .build());

        specs.add(StyleParameterSpec.color("ctx_ambient_tint")
                .category(StyleCategory.DIMENSIONS)
                .section("metallum.presets.section.dim_lighting")
                .nameKey("metallum.presets.param.ctx_ambient_tint")
                .tooltipKey("metallum.presets.param.ctx_ambient_tint.tooltip")
                .getter(d -> ctxAmbientTint(d, d.activeContextDraft().values()))
                .setter((d, v) -> d.updateActiveContextValues(ov -> ov.withAmbientTint(v)))
                .defaultValue(d -> ctxAmbientTint(d, d.parentActiveContextOverride()))
                .availability(contextEnabledAvailability)
                .build());

        specs.add(StyleParameterSpec.slider("ctx_ambient_intensity_scale")
                .category(StyleCategory.DIMENSIONS)
                .section("metallum.presets.section.dim_lighting")
                .nameKey("metallum.presets.param.ctx_ambient_intensity")
                .tooltipKey("metallum.presets.param.ctx_ambient_intensity.tooltip")
                .range(0.0f, 3.0f, 0.05f)
                .formatter(decimal2Formatter)
                .getter(d -> ctxAmbientIntensity(d.activeContextDraft().values()))
                .setter((d, v) -> d.updateActiveContextValues(ov -> ov.withAmbientIntensityScale(v)))
                .defaultValue(d -> ctxAmbientIntensity(d.parentActiveContextOverride()))
                .availability(contextEnabledAvailability)
                .build());

        specs.add(StyleParameterSpec.color("ctx_blocklight_color")
                .category(StyleCategory.DIMENSIONS)
                .section("metallum.presets.section.dim_lighting")
                .nameKey("metallum.presets.param.ctx_blocklight_color")
                .tooltipKey("metallum.presets.param.ctx_blocklight_color.tooltip")
                .getter(d -> ctxBlocklightColor(d, d.activeContextDraft().values()))
                .setter((d, v) -> d.updateActiveContextValues(ov -> ov.withBlocklightColor(v)))
                .defaultValue(d -> ctxBlocklightColor(d, d.parentActiveContextOverride()))
                .availability(contextEnabledAvailability)
                .build());

        specs.add(StyleParameterSpec.slider("ctx_blocklight_intensity")
                .category(StyleCategory.DIMENSIONS)
                .section("metallum.presets.section.dim_lighting")
                .nameKey("metallum.presets.param.ctx_blocklight_intensity")
                .tooltipKey("metallum.presets.param.ctx_blocklight_intensity.tooltip")
                .range(0.0f, VisualStyleProfile.MAX_BLOCKLIGHT_INTENSITY, 0.05f)
                .formatter(decimal2Formatter)
                .getter(d -> ctxBlocklightIntensity(d, d.activeContextDraft().values()))
                .setter((d, v) -> d.updateActiveContextValues(ov -> ov.withBlocklightIntensity(v)))
                .defaultValue(d -> ctxBlocklightIntensity(d, d.parentActiveContextOverride()))
                .availability(contextEnabledAvailability)
                .build());

        specs.add(StyleParameterSpec.slider("ctx_gi_diffuse_strength")
                .category(StyleCategory.DIMENSIONS)
                .section("metallum.presets.section.dim_lighting")
                .nameKey("metallum.presets.param.ctx_gi_strength")
                .tooltipKey("metallum.presets.param.ctx_gi_strength.tooltip")
                .range(0.0f, VisualStyleProfile.MAX_EFFECT_STRENGTH, 0.01f)
                .formatter(percentFormatter)
                .getter(d -> ctxGiStrength(d, d.activeContextDraft().values()))
                .setter((d, v) -> d.updateActiveContextValues(ov -> ov.withGiDiffuseStrength(v)))
                .defaultValue(d -> ctxGiStrength(d, d.parentActiveContextOverride()))
                .availability(contextGiAvailability)
                .build());

        specs.add(StyleParameterSpec.slider("ctx_exposure_offset_ev")
                .category(StyleCategory.DIMENSIONS)
                .section("metallum.presets.section.dim_tone_lut")
                .nameKey("metallum.presets.param.ctx_exposure_offset")
                .tooltipKey("metallum.presets.param.ctx_exposure_offset.tooltip")
                .range(ColorGradingProfile.MIN_EXPOSURE_EV, ColorGradingProfile.MAX_EXPOSURE_EV, 0.05f)
                .formatter(evFormatter)
                .getter(d -> ctxExposureOffset(d.activeContextDraft().values()))
                .setter((d, v) -> d.updateActiveContextValues(ov -> ov.withExposureOffsetEv(v)))
                .defaultValue(d -> ctxExposureOffset(d.parentActiveContextOverride()))
                .availability(contextEnabledAvailability)
                .build());

        specs.add(StyleParameterSpec.resourcePicker("ctx_lut_id")
                .category(StyleCategory.DIMENSIONS)
                .section("metallum.presets.section.dim_tone_lut")
                .nameKey("metallum.presets.param.ctx_lut_id")
                .tooltipKey("metallum.presets.param.ctx_lut_id.tooltip")
                .formatter(id -> {
                    if (id == null || id.isBlank() || ColorGradingProfile.LUT_NONE.equalsIgnoreCase(id)) {
                        return Component.translatable("metallum.presets.lut.none");
                    }
                    return LutRegistry.global().find(id)
                            .<Component>map(lut -> Component.literal(lut.title()))
                            .orElseGet(() -> Component.literal(id));
                })
                .getter(d -> ctxLutId(d.activeContextDraft().values()))
                .setter((d, v) -> d.updateActiveContextValues(ov ->
                        ov.withLutId((v == null || v.isBlank() || ColorGradingProfile.LUT_NONE.equalsIgnoreCase(v))
                                ? null : v)))
                .defaultValue(d -> ctxLutId(d.parentActiveContextOverride()))
                .availability(contextEnabledAvailability)
                .build());

        specs.add(StyleParameterSpec.slider("ctx_lut_strength")
                .category(StyleCategory.DIMENSIONS)
                .section("metallum.presets.section.dim_tone_lut")
                .nameKey("metallum.presets.param.ctx_lut_strength")
                .tooltipKey("metallum.presets.param.ctx_lut_strength.tooltip")
                .range(0.0f, 1.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(d -> ctxLutStrength(d, d.activeContextDraft().values()))
                .setter((d, v) -> d.updateActiveContextValues(ov -> ov.withLutStrength(v)))
                .defaultValue(d -> ctxLutStrength(d, d.parentActiveContextOverride()))
                .availability(contextLutStrengthAvailability)
                .build());

        specs.add(StyleParameterSpec.color("ctx_underwater_tint")
                .category(StyleCategory.DIMENSIONS)
                .section("metallum.presets.section.dim_underwater")
                .nameKey("metallum.presets.param.ctx_underwater_tint")
                .tooltipKey("metallum.presets.param.ctx_underwater_tint.tooltip")
                .getter(d -> ctxUnderwaterTint(d.activeContextDraft().values()))
                .setter((d, v) -> d.updateActiveContextValues(ov -> ov.withUnderwaterTint(v)))
                .defaultValue(d -> ctxUnderwaterTint(d.parentActiveContextOverride()))
                .availability(contextEnabledAvailability)
                .visibleWhen(d -> d.activeContext() == StyleContext.UNDERWATER)
                .build());

        specs.add(StyleParameterSpec.color("ctx_underwater_absorption")
                .category(StyleCategory.DIMENSIONS)
                .section("metallum.presets.section.dim_underwater")
                .nameKey("metallum.presets.param.ctx_underwater_absorption")
                .tooltipKey("metallum.presets.param.ctx_underwater_absorption.tooltip")
                .getter(d -> ctxUnderwaterAbsorption(d, d.activeContextDraft().values()))
                .setter((d, v) -> d.updateActiveContextValues(ov -> ov.withUnderwaterAbsorption(v)))
                .defaultValue(d -> ctxUnderwaterAbsorption(d, d.parentActiveContextOverride()))
                .availability(contextWaterOpticsAvailability)
                .visibleWhen(d -> d.activeContext() == StyleContext.UNDERWATER)
                .build());

        specs.add(StyleParameterSpec.slider("ctx_caustic_strength")
                .category(StyleCategory.DIMENSIONS)
                .section("metallum.presets.section.dim_underwater")
                .nameKey("metallum.presets.param.ctx_caustic_strength")
                .tooltipKey("metallum.presets.param.ctx_caustic_strength.tooltip")
                .range(0.0f, 1.0f, 0.01f)
                .formatter(percentFormatter)
                .getter(d -> ctxCausticStrength(d, d.activeContextDraft().values()))
                .setter((d, v) -> d.updateActiveContextValues(ov -> ov.withCausticStrength(v)))
                .defaultValue(d -> ctxCausticStrength(d, d.parentActiveContextOverride()))
                .availability(contextWaterOpticsAvailability)
                .visibleWhen(d -> d.activeContext() == StyleContext.UNDERWATER)
                .build());

        return new StyleParameterRegistry(specs);
    }

    private static final LinearColor DEFAULT_NETHER_FOG = LinearColor.fromSrgb(0.20f, 0.03f, 0.02f);
    private static final LinearColor DEFAULT_END_FOG = LinearColor.fromSrgb(0.09f, 0.07f, 0.12f);
    private static final LinearColor DEFAULT_CAVE_FOG = LinearColor.fromSrgb(0.03f, 0.04f, 0.06f);
    private static final LinearColor DEFAULT_UNDERWATER_FOG = LinearColor.fromSrgb(0.04f, 0.20f, 0.36f);
    private static final LinearColor DEFAULT_UNDERWATER_TINT = new LinearColor(0.10f, 0.40f, 0.68f);

    private static LinearColor ctxFogColor(final StyleContext ctx, final ContextOverrideProfile ov) {
        if (ov.fogColor() != null) {
            return ov.fogColor();
        }
        return switch (ctx) {
            case NETHER -> DEFAULT_NETHER_FOG;
            case THE_END -> DEFAULT_END_FOG;
            case CAVE -> DEFAULT_CAVE_FOG;
            case UNDERWATER -> DEFAULT_UNDERWATER_FOG;
        };
    }

    private static float ctxFogStart(final StyleDraft d, final ContextOverrideProfile ov) {
        return ov.fogStartRatio() != null ? ov.fogStartRatio() : d.profile().atmosphere().fogDistanceStartRatio();
    }

    private static float ctxFogDensity(final ContextOverrideProfile ov) {
        return ov.fogDensityScale() != null ? ov.fogDensityScale() : 1.0f;
    }

    private static LinearColor ctxAmbientTint(final StyleDraft d, final ContextOverrideProfile ov) {
        return ov.ambientTint() != null ? ov.ambientTint() : d.profile().celestialLighting().dayAmbientTint();
    }

    private static float ctxAmbientIntensity(final ContextOverrideProfile ov) {
        return ov.ambientIntensityScale() != null ? ov.ambientIntensityScale() : 1.0f;
    }

    private static LinearColor ctxBlocklightColor(final StyleDraft d, final ContextOverrideProfile ov) {
        return ov.blocklightColor() != null ? ov.blocklightColor() : d.profile().blocklightColor();
    }

    private static float ctxBlocklightIntensity(final StyleDraft d, final ContextOverrideProfile ov) {
        return ov.blocklightIntensity() != null ? ov.blocklightIntensity() : d.profile().blocklightIntensity();
    }

    private static float ctxGiStrength(final StyleDraft d, final ContextOverrideProfile ov) {
        return ov.giDiffuseStrength() != null ? ov.giDiffuseStrength() : d.profile().giDiffuseStrength();
    }

    private static float ctxExposureOffset(final ContextOverrideProfile ov) {
        return ov.exposureOffsetEv() != null ? ov.exposureOffsetEv() : 0.0f;
    }

    private static String ctxLutId(final ContextOverrideProfile ov) {
        return ov.lutId() != null ? ov.lutId() : ColorGradingProfile.LUT_NONE;
    }

    private static float ctxLutStrength(final StyleDraft d, final ContextOverrideProfile ov) {
        return ov.lutStrength() != null ? ov.lutStrength() : d.colorGrading().lutStrength();
    }

    private static LinearColor ctxUnderwaterTint(final ContextOverrideProfile ov) {
        return ov.underwaterTint() != null ? ov.underwaterTint() : DEFAULT_UNDERWATER_TINT;
    }

    private static LinearColor ctxUnderwaterAbsorption(final StyleDraft d, final ContextOverrideProfile ov) {
        return ov.underwaterAbsorption() != null ? ov.underwaterAbsorption() : d.waterDraft().absorption();
    }

    private static float ctxCausticStrength(final StyleDraft d, final ContextOverrideProfile ov) {
        return ov.causticStrength() != null ? ov.causticStrength() : d.waterDraft().causticStrength();
    }

    private static StyleDraft updateCelestial(
            final StyleDraft draft,
            final Function<CelestialLightingProfile, CelestialLightingProfile> updater
    ) {
        return draft.withCelestial(updater.apply(draft.profile().celestialLighting()));
    }

    private static StyleDraft updateAtmosphere(
            final StyleDraft draft,
            final Function<AtmosphereProfile, AtmosphereProfile> updater
    ) {
        return draft.withAtmosphere(updater.apply(draft.profile().atmosphere()));
    }

    public List<StyleParameterSpec<?>> all() {
        return parameters;
    }

    public List<StyleCategory> nonEmptyCategories() {
        Set<StyleCategory> present = EnumSet.noneOf(StyleCategory.class);
        for (StyleParameterSpec<?> spec : parameters) {
            present.add(spec.category());
        }
        List<StyleCategory> ordered = new ArrayList<>();
        for (StyleCategory category : StyleCategory.values()) {
            if (present.contains(category)) {
                ordered.add(category);
            }
        }
        return ordered;
    }

    public List<StyleParameterSpec<?>> byCategory(final StyleCategory category) {
        List<StyleParameterSpec<?>> result = new ArrayList<>();
        for (StyleParameterSpec<?> spec : parameters) {
            if (spec.category() == category) {
                result.add(spec);
            }
        }
        return result;
    }

    public List<StyleParameterSpec<?>> filter(
            final StyleCategory category,
            final String searchQuery,
            final boolean modifiedOnly,
            final StyleDraft draft
    ) {
        String query = searchQuery == null ? "" : searchQuery.trim().toLowerCase(Locale.ROOT);
        boolean searching = !query.isEmpty();
        List<StyleParameterSpec<?>> source = searching ? parameters : byCategory(category);
        List<StyleParameterSpec<?>> filtered = new ArrayList<>();
        for (StyleParameterSpec<?> spec : source) {
            if (!spec.isVisible(draft)) {
                continue;
            }
            if (modifiedOnly && !spec.isModified(draft)) {
                continue;
            }
            if (searching) {
                String name = spec.displayName().getString().toLowerCase(Locale.ROOT);
                String section = Component.translatable(spec.sectionKey()).getString().toLowerCase(Locale.ROOT);
                String id = spec.id().toLowerCase(Locale.ROOT);
                if (!name.contains(query) && !section.contains(query) && !id.contains(query)) {
                    continue;
                }
            }
            filtered.add(spec);
        }
        return filtered;
    }
}
