package com.metallum.client.renderer;

import com.metallum.client.lighting.reflection.ReflectionDistance;
import com.metallum.client.lighting.reflection.ReflectionSetting;
import com.metallum.client.lighting.reflection.SsrQuality;
import com.metallum.client.lighting.reflection.WaterReflectionConfig;
import com.metallum.client.material.labpbr.ThinSssConfig;
import com.metallum.client.material.labpbr.ThinSssMode;
import com.metallum.client.metal.render.GodRayLocalPrototypeConfig;
import com.metallum.client.metalfx.MetalFxUpscalingMode;
import com.metallum.client.renderer.interpolation.FrameRateMode;
import com.metallum.client.renderer.interpolation.FrameRateModeSettings;

import java.util.Locale;
import java.util.Objects;

public enum GraphicsPreset {
    LOW("low", new Quality(FrameRateMode.NO_GENERATION, LightingPreset.PERFORMANCE, GlobalIlluminationMode.OFF,
            ReflectionSetting.OFF, GodRaysMode.SUN, false)),
    MEDIUM("medium", new Quality(FrameRateMode.BALANCE, LightingPreset.BALANCED, GlobalIlluminationMode.OFF,
            ReflectionSetting.ALL, GodRaysMode.SUN, true)),
    HIGH("high", new Quality(FrameRateMode.BALANCE, LightingPreset.HIGH, GlobalIlluminationMode.DYNAMIC,
            ReflectionSetting.ALL, GodRaysMode.SUN, true)),
    ULTRA("ultra", new Quality(FrameRateMode.BALANCE, LightingPreset.ULTRA, GlobalIlluminationMode.DYNAMIC,
            ReflectionSetting.ALL, GodRaysMode.ALL, true)),
    CUSTOM("custom", null),
    /** Persisted Sodium enum aliases retained so older option files still deserialize. */
    @Deprecated PERFORMANCE("low", null),
    @Deprecated BALANCED("medium", null);

    public record Quality(FrameRateMode profile, LightingPreset lighting, GlobalIlluminationMode gi,
                          ReflectionSetting reflections, GodRaysMode rays, boolean dynamicShadows) {
        public MetalFxUpscalingMode scaler() {
            return profile == FrameRateMode.NO_GENERATION ? MetalFxUpscalingMode.SPATIAL : MetalFxUpscalingMode.TEMPORAL;
        }

        public ThinSssMode thinSssMode() {
            return ThinSssConfig.modeFor(lighting);
        }

        public boolean heatHaze() {
            return HeatHazeConfig.defaultFor(lighting);
        }

        public SsrQuality ssrQuality() {
            return SsrQuality.forPreset(lighting);
        }

        public ReflectionDistance reflectionDistance() {
            return ReflectionDistance.FULL;
        }

        public boolean matchesReflectionDetail(final SsrQuality resolution, final ReflectionDistance distance) {
            // A retained value in a disabled control does not change the rendered preset.
            return (!reflections.technology().usesScreenSpace() || ssrQuality() == resolution)
                    && (!reflections.technology().usesGeometry() || reflectionDistance() == distance);
        }

        RendererConfig configure(final RendererConfig current) {
            return current.withImprovedLighting(true).withLightingPreset(lighting)
                    .withGlobalIllumination(gi).withCelestialGodRays(rays.celestial())
                    .withDynamicShadows(dynamicShadows).withHeatHaze(heatHaze());
        }

        private boolean matches(final RendererConfig config, final ReflectionSetting reflections,
                                final boolean localRays) {
            return config.improvedLighting() && lighting == config.lightingPreset()
                    && gi == config.globalIllumination() && this.reflections == reflections
                    && rays.matches(config, localRays) && dynamicShadows == config.dynamicShadows()
                    && heatHaze() == config.heatHaze();
        }
    }

    /** Selectable values; legacy IDs remain readable, while Custom is display-only. */
    public static java.util.Set<GraphicsPreset> selectableValues() {
        return detect() == CUSTOM ? java.util.EnumSet.range(LOW, CUSTOM)
                : java.util.EnumSet.range(LOW, ULTRA);
    }

    private GraphicsPreset canonical() {
        return switch (this) {
            case PERFORMANCE -> LOW;
            case BALANCED -> MEDIUM;
            default -> this;
        };
    }

    private final String translationKey;
    private final Quality quality;

    GraphicsPreset(final String name, final Quality quality) {
        this.translationKey = "metallum.options.graphics_preset." + name;
        this.quality = quality;
    }

    public String translationKey() {
        return this.translationKey;
    }

    public Quality quality() {
        return canonical().quality;
    }

    /** Derive the label from every setting written by the preset. */
    public static GraphicsPreset detect() {
        return detect(RendererConfig.load());
    }

    public static GraphicsPreset detect(final RendererConfig config) {
        GraphicsPreset tier = detect(config, WaterReflectionConfig.getReflectionSetting(),
                GodRayLocalPrototypeConfig.requestedFor(config.lightingPreset()));
        if (tier == CUSTOM || tier.quality.profile() != FrameRateModeSettings.mode()
                || tier.quality.thinSssMode() != ThinSssConfig.requestedMode()) return CUSTOM;
        return tier.quality.matchesReflectionDetail(WaterReflectionConfig.getSsrQuality(),
                WaterReflectionConfig.getDistance()) ? tier : CUSTOM;
    }

    static GraphicsPreset detect(
            final RendererConfig config, final ReflectionSetting reflectionSetting, final boolean localRays
    ) {
        if (LOW.quality.matches(config, reflectionSetting, localRays)) return LOW;
        if (MEDIUM.quality.matches(config, reflectionSetting, localRays)) return MEDIUM;
        if (HIGH.quality.matches(config, reflectionSetting, localRays)) return HIGH;
        if (ULTRA.quality.matches(config, reflectionSetting, localRays)) return ULTRA;
        return CUSTOM;
    }

    public static void apply(final GraphicsPreset preset) {
        GraphicsPreset selected = Objects.requireNonNull(preset, "preset").canonical();
        Quality quality = selected.quality;
        if (quality == null) return;

        RendererConfig updated = quality.configure(RendererConfig.load());
        WaterReflectionConfig.applyPreset(quality.reflections(), quality.lighting());
        quality.rays().save(updated);
        ThinSssConfig.setRequestedMode(quality.thinSssMode());
        FrameRateModeSettings.setModeFromUi(quality.profile());
        GraphicsPresetSelectionStore.save(selected);
    }

    public static GraphicsPreset parse(final String value) {
        if (value == null || value.isBlank()) {
            return MEDIUM;
        }
        try {
            String normalized = value.strip().toUpperCase(Locale.ROOT);
            return switch (normalized) {
                case "PERFORMANCE" -> PERFORMANCE;
                case "BALANCED" -> BALANCED;
                case "STANDARD", "STANDART" -> MEDIUM;
                default -> valueOf(normalized);
            };
        } catch (IllegalArgumentException ignored) {
            return MEDIUM;
        }
    }
}
