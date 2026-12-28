package com.metallum.client.gui.style;

import com.metallum.client.material.labpbr.ThinSssConfig;
import com.metallum.client.renderer.style.AppearancePreset;
import com.metallum.client.renderer.style.AtmosphereProfile;
import com.metallum.client.renderer.style.CelestialLightingProfile;
import com.metallum.client.renderer.style.CloudStyleProfile;
import com.metallum.client.renderer.style.ColorGradingProfile;
import com.metallum.client.renderer.style.ContextOverrideProfile;
import com.metallum.client.renderer.style.LinearColor;
import com.metallum.client.renderer.style.StyleContext;
import com.metallum.client.renderer.style.StyleContextOverrides;
import com.metallum.client.renderer.style.StyleCustomization;
import com.metallum.client.renderer.style.VisualStyle;
import com.metallum.client.renderer.style.VisualStyleDefinition;
import com.metallum.client.renderer.style.VisualStyleProfile;
import com.metallum.client.renderer.style.VisualStyleRegistry;
import com.metallum.client.renderer.style.WaterStyleProfile;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/**
 * Unified immutable editing state for a full visual style (all engine parameters, post-process, and contextual
 * dimension overrides), paired with its parent baseline for modified markers, single-parameter resets, and sparse
 * delta saving.
 */
public record StyleDraft(
        String styleId,
        String parentId,
        String name,
        VisualStyle baseStyle,
        VisualStyleProfile profile,
        WaterDraft waterDraft,
        VisualStyleDefinition.PostProcess postProcess,
        StyleContextOverrides overrides,
        StyleContext activeContext,
        Map<StyleContext, ContextDraft> contextDrafts,
        VisualStyleProfile parentProfile,
        VisualStyleDefinition.PostProcess parentPostProcess,
        StyleContextOverrides parentOverrides
) {
    public static final float DEFAULT_HDR_STRENGTH = 1.0f;
    public static final float DEFAULT_BLOOM_STRENGTH = 0.22f;
    public static final float DEFAULT_GOD_RAY_INTENSITY = 0.30f;

    /** Raw contextual override values retained in the editor even when {@code enabled == false}. */
    public record ContextDraft(
            boolean enabled,
            ContextOverrideProfile values
    ) {
        public static final ContextDraft EMPTY = new ContextDraft(false, ContextOverrideProfile.EMPTY);

        public ContextDraft {
            values = values != null ? values : ContextOverrideProfile.EMPTY;
        }

        public static ContextDraft fromProfile(final ContextOverrideProfile profile) {
            ContextOverrideProfile safe = profile != null ? profile : ContextOverrideProfile.EMPTY;
            return new ContextDraft(!safe.isEmpty(), safe);
        }

        public ContextDraft withEnabled(final boolean nextEnabled) {
            return new ContextDraft(nextEnabled, values);
        }

        public ContextDraft withValues(final ContextOverrideProfile nextValues) {
            return new ContextDraft(enabled, nextValues);
        }

        public ContextOverrideProfile toValidProfile() {
            return enabled ? values : ContextOverrideProfile.EMPTY;
        }
    }

    /** Raw water values retained in the editor even when {@code enhanced == false}. */
    public record WaterDraft(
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
        public WaterDraft {
            waveStrength = clampUnit(waveStrength);
            displacementStrength = clampUnit(displacementStrength);
            reflectionStrength = clampUnit(reflectionStrength);
            refractionStrength = clampUnit(refractionStrength);
            reflectionBodyStrength = clampUnit(reflectionBodyStrength);
            causticStrength = clampUnit(causticStrength);
            roughness = Math.clamp(Float.isFinite(roughness) ? roughness : 0.055f, 0.0f, 1.0f);
            transmission = clampUnit(transmission);
            opticalDepth = Math.max(0.0f, Float.isFinite(opticalDepth) ? opticalDepth : 0.0f);
            absorption = Objects.requireNonNull(absorption, "absorption");
            waveScale = Float.isFinite(waveScale)
                    ? Math.clamp(waveScale, WaterStyleProfile.MIN_WAVE_SCALE, WaterStyleProfile.MAX_WAVE_SCALE)
                    : 1.0f;
            waveSpeed = Float.isFinite(waveSpeed)
                    ? Math.clamp(waveSpeed, WaterStyleProfile.MIN_WAVE_SPEED, WaterStyleProfile.MAX_WAVE_SPEED)
                    : 1.0f;
            skyReflectionStrength = clampUnit(skyReflectionStrength);
        }

        public static WaterDraft fromProfile(final WaterStyleProfile water) {
            return new WaterDraft(
                    water.enhanced(),
                    water.preservesPreReflectionAppearance(),
                    water.waveStrength(),
                    water.displacementStrength(),
                    water.reflectionStrength(),
                    water.refractionStrength(),
                    water.reflectionBodyStrength(),
                    water.causticStrength(),
                    water.roughness(),
                    water.transmission(),
                    water.opticalDepth(),
                    water.absorption(),
                    water.waveScale(),
                    water.waveSpeed(),
                    water.skyReflectionStrength()
            );
        }

        public WaterStyleProfile toValidWaterProfile() {
            return WaterStyleProfile.sanitized(
                    enhanced,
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
                    waveScale,
                    waveSpeed,
                    skyReflectionStrength
            );
        }

        public WaterDraft withWaveScale(final float nextScale) {
            return new WaterDraft(enhanced, preservesPreReflectionAppearance, waveStrength, displacementStrength,
                    reflectionStrength, refractionStrength, reflectionBodyStrength, causticStrength,
                    roughness, transmission, opticalDepth, absorption, nextScale, waveSpeed, skyReflectionStrength);
        }

        public WaterDraft withWaveSpeed(final float nextSpeed) {
            return new WaterDraft(enhanced, preservesPreReflectionAppearance, waveStrength, displacementStrength,
                    reflectionStrength, refractionStrength, reflectionBodyStrength, causticStrength,
                    roughness, transmission, opticalDepth, absorption, waveScale, nextSpeed, skyReflectionStrength);
        }

        public WaterDraft withSkyReflectionStrength(final float strength) {
            return new WaterDraft(enhanced, preservesPreReflectionAppearance, waveStrength, displacementStrength,
                    reflectionStrength, refractionStrength, reflectionBodyStrength, causticStrength,
                    roughness, transmission, opticalDepth, absorption, waveScale, waveSpeed, strength);
        }

        private static float clampUnit(final float v) {
            return Float.isFinite(v) ? Math.clamp(v, 0.0f, 1.0f) : 0.0f;
        }
    }

    public StyleDraft(
            final String styleId,
            final String parentId,
            final String name,
            final VisualStyle baseStyle,
            final VisualStyleProfile profile,
            final WaterDraft waterDraft,
            final VisualStyleDefinition.PostProcess postProcess,
            final VisualStyleProfile parentProfile,
            final VisualStyleDefinition.PostProcess parentPostProcess
    ) {
        this(styleId, parentId, name, baseStyle, profile, waterDraft, postProcess,
                StyleContextOverrides.EMPTY, StyleContext.NETHER, Map.of(),
                parentProfile, parentPostProcess, StyleContextOverrides.EMPTY);
    }

    public StyleDraft {
        styleId = Objects.requireNonNull(styleId, "styleId").strip();
        parentId = (parentId == null || parentId.isBlank()) ? null : parentId.strip();
        name = Objects.requireNonNull(name, "name").strip();
        Objects.requireNonNull(baseStyle, "baseStyle");
        Objects.requireNonNull(profile, "profile");
        Objects.requireNonNull(waterDraft, "waterDraft");
        Objects.requireNonNull(postProcess, "postProcess");
        overrides = overrides != null ? overrides : StyleContextOverrides.EMPTY;
        activeContext = activeContext != null ? activeContext : StyleContext.NETHER;
        EnumMap<StyleContext, ContextDraft> normalized = new EnumMap<>(StyleContext.class);
        for (StyleContext ctx : StyleContext.values()) {
            ContextDraft existing = contextDrafts != null ? contextDrafts.get(ctx) : null;
            normalized.put(ctx, existing != null ? existing : ContextDraft.fromProfile(overrides.get(ctx)));
        }
        contextDrafts = Collections.unmodifiableMap(normalized);
        Objects.requireNonNull(parentProfile, "parentProfile");
        Objects.requireNonNull(parentPostProcess, "parentPostProcess");
        parentOverrides = parentOverrides != null ? parentOverrides : StyleContextOverrides.EMPTY;
    }

    public static StyleDraft fromDefinition(
            final VisualStyleDefinition definition,
            final VisualStyleDefinition parent
    ) {
        Objects.requireNonNull(definition, "definition");
        VisualStyleDefinition baseline = parent != null ? parent : definition;
        VisualStyle base = definition.closestLegacyStyle(VisualStyleRegistry.global());
        return new StyleDraft(
                definition.id(),
                definition.parentId(),
                definition.name(),
                base,
                definition.profile(),
                WaterDraft.fromProfile(definition.profile().water()),
                definition.postProcess(),
                definition.overrides(),
                StyleContext.NETHER,
                contextDraftMap(definition.overrides()),
                baseline.profile(),
                baseline.postProcess(),
                baseline.overrides()
        );
    }

    private static Map<StyleContext, ContextDraft> contextDraftMap(final StyleContextOverrides overrides) {
        EnumMap<StyleContext, ContextDraft> map = new EnumMap<>(StyleContext.class);
        StyleContextOverrides safe = overrides != null ? overrides : StyleContextOverrides.EMPTY;
        for (StyleContext ctx : StyleContext.values()) {
            map.put(ctx, ContextDraft.fromProfile(safe.get(ctx)));
        }
        return map;
    }

    public static StyleDraft defaultsFor(final VisualStyle style, final String name) {
        VisualStyleDefinition def = VisualStyleRegistry.global().resolveOrDefault(style.styleId());
        return fromDefinition(def, def).withName(name);
    }

    public static StyleDraft fromAppearancePreset(final AppearancePreset preset) {
        Objects.requireNonNull(preset, "preset");
        VisualStyleDefinition parent = VisualStyleRegistry.global().resolveOrDefault(preset.style().styleId());
        AtmosphereProfile baseAtmo = parent.profile().atmosphere();
        AtmosphereProfile atmo = new AtmosphereProfile(
                preset.customization().fogStart(),
                baseAtmo.sunsetAtmosphereWeight(),
                preset.customization().nightCoolness(),
                baseAtmo.rainDistanceScale(),
                baseAtmo.thunderDistanceScale(),
                baseAtmo.weatherDarkeningScale(),
                baseAtmo.dayAtmosphereWeight(),
                baseAtmo.dayAtmosphereTint(), baseAtmo.mistDensity()
        );
        VisualStyleProfile profile = new VisualStyleProfile(
                parent.profile().celestialLighting(),
                atmo,
                parent.profile().water(),
                parent.profile().giDiffuseStrength(),
                parent.profile().thinSssStrength(),
                parent.profile().blocklightColor(),
                parent.profile().blocklightIntensity(),
                parent.profile().giBounceSaturation(),
                parent.profile().emissiveStrength(),
                parent.profile().rainWetnessStrength(),
                parent.profile().clouds(),
                parent.profile().localGodRayStrength(), parent.profile().plantSwayStrength(), parent.profile().heatHazeStrength()
        );
        VisualStyleDefinition.PostProcess post = new VisualStyleDefinition.PostProcess(
                preset.hdrStrength(),
                preset.bloomStrength(),
                preset.godRayIntensity(),
                preset.customization().sunsetWarmth(),
                preset.thinSssStrength()
        );
        return new StyleDraft(
                parent.id(),
                parent.id(),
                preset.name(),
                preset.style(),
                profile,
                WaterDraft.fromProfile(profile.water()),
                post,
                parent.overrides(),
                StyleContext.NETHER,
                contextDraftMap(parent.overrides()),
                parent.profile(),
                parent.postProcess(),
                parent.overrides()
        );
    }

    /** Effective profile sent to CPU environment/fog policies and GPU uniforms. */
    public VisualStyleProfile effectiveProfile() {
        return VisualStyleDefinition.applySunsetWarmth(profile, postProcess.sunsetWarmth());
    }

    public VisualStyleDefinition toDefinition() {
        return new VisualStyleDefinition(
                styleId,
                name.isEmpty() ? "Custom Style" : name,
                parentId,
                VisualStyleDefinition.SourceLayer.USER,
                profile,
                postProcess,
                null,
                overrides
        );
    }

    public StyleCustomization customization() {
        AtmosphereProfile atmo = profile.atmosphere();
        return new StyleCustomization(
                postProcess.sunsetWarmth(),
                Math.clamp(atmo.fogDistanceStartRatio(), 0.25f, 1.0f),
                atmo.nightCoolWeight()
        );
    }

    public AppearancePreset toAppearancePreset() {
        String safeName = name.isEmpty() ? "My look" : name;
        if (safeName.length() > AppearancePreset.MAX_NAME_LENGTH) {
            safeName = safeName.substring(0, AppearancePreset.MAX_NAME_LENGTH);
        }
        return new AppearancePreset(
                safeName,
                baseStyle,
                postProcess.hdrStrength(),
                postProcess.bloomStrength(),
                postProcess.godRayIntensity(),
                customization(),
                postProcess.thinSssUserStrength()
        );
    }

    public float hdrStrength() { return postProcess.hdrStrength(); }
    public float bloomStrength() { return postProcess.bloomStrength(); }
    public float godRayIntensity() { return postProcess.godRayIntensity(); }
    public float sunsetWarmth() { return postProcess.sunsetWarmth(); }
    public float fogStart() { return profile.atmosphere().fogDistanceStartRatio(); }
    public float nightCoolness() { return profile.atmosphere().nightCoolWeight(); }
    public float thinSssStrength() { return postProcess.thinSssUserStrength(); }
    public ColorGradingProfile colorGrading() { return postProcess.colorGrading(); }

    public StyleDraft withName(final String newName) {
        return new StyleDraft(styleId, parentId, newName, baseStyle, profile, waterDraft, postProcess,
                overrides, activeContext, contextDrafts, parentProfile, parentPostProcess, parentOverrides);
    }

    public StyleDraft withPostProcess(final VisualStyleDefinition.PostProcess nextPost) {
        return new StyleDraft(styleId, parentId, name, baseStyle, profile, waterDraft, nextPost,
                overrides, activeContext, contextDrafts, parentProfile, parentPostProcess, parentOverrides);
    }

    public StyleDraft withColorGrading(final ColorGradingProfile nextGrading) {
        return withPostProcess(postProcess.withColorGrading(nextGrading));
    }

    public StyleDraft withHdrStrength(final float v) {
        return withPostProcess(new VisualStyleDefinition.PostProcess(
                v, postProcess.bloomStrength(), postProcess.godRayIntensity(),
                postProcess.sunsetWarmth(), postProcess.thinSssUserStrength(), postProcess.colorGrading()));
    }

    public StyleDraft withBloomStrength(final float v) {
        return withPostProcess(new VisualStyleDefinition.PostProcess(
                postProcess.hdrStrength(), v, postProcess.godRayIntensity(),
                postProcess.sunsetWarmth(), postProcess.thinSssUserStrength(), postProcess.colorGrading()));
    }

    public StyleDraft withGodRayIntensity(final float v) {
        return withPostProcess(new VisualStyleDefinition.PostProcess(
                postProcess.hdrStrength(), postProcess.bloomStrength(), v,
                postProcess.sunsetWarmth(), postProcess.thinSssUserStrength(), postProcess.colorGrading()));
    }

    public StyleDraft withSunsetWarmth(final float v) {
        return withPostProcess(new VisualStyleDefinition.PostProcess(
                postProcess.hdrStrength(), postProcess.bloomStrength(), postProcess.godRayIntensity(),
                v, postProcess.thinSssUserStrength(), postProcess.colorGrading()));
    }

    public StyleDraft withThinSssStrength(final float v) {
        return withPostProcess(new VisualStyleDefinition.PostProcess(
                postProcess.hdrStrength(), postProcess.bloomStrength(), postProcess.godRayIntensity(),
                postProcess.sunsetWarmth(), v, postProcess.colorGrading()));
    }

    private StyleDraft withProfile(final VisualStyleProfile nextProfile, final WaterDraft nextWater) {
        return new StyleDraft(styleId, parentId, name, baseStyle, nextProfile, nextWater, postProcess,
                overrides, activeContext, contextDrafts, parentProfile, parentPostProcess, parentOverrides);
    }

    public StyleDraft withCelestial(final CelestialLightingProfile cel) {
        return withProfile(new VisualStyleProfile(
                cel, profile.atmosphere(), profile.water(),
                profile.giDiffuseStrength(), profile.thinSssStrength(),
                profile.blocklightColor(), profile.blocklightIntensity(),
                profile.giBounceSaturation(), profile.emissiveStrength(), profile.rainWetnessStrength(),
                profile.clouds(), profile.localGodRayStrength(), profile.plantSwayStrength(), profile.heatHazeStrength()),
                waterDraft);
    }

    public StyleDraft withAtmosphere(final AtmosphereProfile atmo) {
        return withProfile(new VisualStyleProfile(
                profile.celestialLighting(), atmo, profile.water(),
                profile.giDiffuseStrength(), profile.thinSssStrength(),
                profile.blocklightColor(), profile.blocklightIntensity(),
                profile.giBounceSaturation(), profile.emissiveStrength(), profile.rainWetnessStrength(),
                profile.clouds(), profile.localGodRayStrength(), profile.plantSwayStrength(), profile.heatHazeStrength()),
                waterDraft);
    }

    public StyleDraft withClouds(final CloudStyleProfile clouds) {
        return withProfile(profile.withClouds(clouds), waterDraft);
    }

    public StyleDraft withHeatHazeStrength(final float strength) {
        return withProfile(profile.withHeatHazeStrength(strength), waterDraft);
    }

    public StyleDraft withPlantSwayStrength(final float strength) {
        return withProfile(profile.withPlantSwayStrength(strength), waterDraft);
    }

    public StyleDraft withLocalGodRayStrength(final float strength) {
        return withProfile(profile.withLocalGodRayStrength(strength), waterDraft);
    }

    public StyleDraft withFogStart(final float fogStart) {
        AtmosphereProfile a = profile.atmosphere();
        return withAtmosphere(new AtmosphereProfile(
                Math.clamp(fogStart, 0.25f, 1.0f),
                a.sunsetAtmosphereWeight(), a.nightCoolWeight(),
                a.rainDistanceScale(), a.thunderDistanceScale(), a.weatherDarkeningScale(),
                a.dayAtmosphereWeight(), a.dayAtmosphereTint(), a.mistDensity()
        ));
    }

    public StyleDraft withNightCoolness(final float nightCool) {
        AtmosphereProfile a = profile.atmosphere();
        return withAtmosphere(new AtmosphereProfile(
                a.fogDistanceStartRatio(),
                a.sunsetAtmosphereWeight(), Math.clamp(nightCool, 0.0f, 1.0f),
                a.rainDistanceScale(), a.thunderDistanceScale(), a.weatherDarkeningScale(),
                a.dayAtmosphereWeight(), a.dayAtmosphereTint(), a.mistDensity()
        ));
    }

    public StyleDraft withWaterDraft(final WaterDraft nextWater) {
        WaterStyleProfile valid = nextWater.toValidWaterProfile();
        return withProfile(new VisualStyleProfile(
                profile.celestialLighting(), profile.atmosphere(), valid,
                profile.giDiffuseStrength(), profile.thinSssStrength(),
                profile.blocklightColor(), profile.blocklightIntensity(),
                profile.giBounceSaturation(), profile.emissiveStrength(), profile.rainWetnessStrength(),
                profile.clouds(), profile.localGodRayStrength(), profile.plantSwayStrength(), profile.heatHazeStrength()),
                nextWater);
    }

    public StyleDraft withLighting(final float giDiffuseStrength, final float thinSssStyleStrength) {
        return withProfile(new VisualStyleProfile(
                profile.celestialLighting(), profile.atmosphere(), profile.water(),
                Math.clamp(giDiffuseStrength, 0.0f, VisualStyleProfile.MAX_EFFECT_STRENGTH),
                Math.clamp(thinSssStyleStrength, 0.0f, VisualStyleProfile.MAX_EFFECT_STRENGTH),
                profile.blocklightColor(), profile.blocklightIntensity(),
                profile.giBounceSaturation(), profile.emissiveStrength(), profile.rainWetnessStrength(),
                profile.clouds(), profile.localGodRayStrength(), profile.plantSwayStrength(), profile.heatHazeStrength()),
                waterDraft);
    }

    public StyleDraft withExtendedLighting(
            final LinearColor blocklightColor,
            final float blocklightIntensity,
            final float giBounceSaturation,
            final float emissiveStrength,
            final float rainWetnessStrength
    ) {
        return withProfile(profile.withExtendedLighting(
                profile.giDiffuseStrength(), profile.thinSssStrength(),
                blocklightColor, blocklightIntensity, giBounceSaturation, emissiveStrength, rainWetnessStrength),
                waterDraft);
    }

    public StyleDraft withBlocklightColor(final LinearColor color) {
        return withExtendedLighting(color, profile.blocklightIntensity(), profile.giBounceSaturation(),
                profile.emissiveStrength(), profile.rainWetnessStrength());
    }

    public StyleDraft withBlocklightIntensity(final float intensity) {
        return withExtendedLighting(profile.blocklightColor(), intensity, profile.giBounceSaturation(),
                profile.emissiveStrength(), profile.rainWetnessStrength());
    }

    public StyleDraft withGiBounceSaturation(final float saturation) {
        return withExtendedLighting(profile.blocklightColor(), profile.blocklightIntensity(), saturation,
                profile.emissiveStrength(), profile.rainWetnessStrength());
    }

    public StyleDraft withEmissiveStrength(final float strength) {
        return withExtendedLighting(profile.blocklightColor(), profile.blocklightIntensity(),
                profile.giBounceSaturation(), strength, profile.rainWetnessStrength());
    }

    public StyleDraft withRainWetnessStrength(final float strength) {
        return withExtendedLighting(profile.blocklightColor(), profile.blocklightIntensity(),
                profile.giBounceSaturation(), profile.emissiveStrength(), strength);
    }

    public ContextDraft activeContextDraft() {
        return contextDrafts.getOrDefault(activeContext, ContextDraft.EMPTY);
    }

    public ContextOverrideProfile parentActiveContextOverride() {
        return parentOverrides.get(activeContext);
    }

    public StyleDraft withActiveContext(final StyleContext nextContext) {
        StyleContext target = nextContext != null ? nextContext : StyleContext.NETHER;
        if (target == activeContext) {
            return this;
        }
        return new StyleDraft(styleId, parentId, name, baseStyle, profile, waterDraft, postProcess,
                overrides, target, contextDrafts, parentProfile, parentPostProcess, parentOverrides);
    }

    public StyleDraft withActiveContextDraft(final ContextDraft nextContextDraft) {
        ContextDraft safe = nextContextDraft != null ? nextContextDraft : ContextDraft.EMPTY;
        EnumMap<StyleContext, ContextDraft> nextMap = new EnumMap<>(StyleContext.class);
        nextMap.putAll(contextDrafts);
        nextMap.put(activeContext, safe);
        EnumMap<StyleContext, ContextOverrideProfile> overrideMap = new EnumMap<>(StyleContext.class);
        for (StyleContext ctx : StyleContext.values()) {
            ContextOverrideProfile valid = nextMap.getOrDefault(ctx, ContextDraft.EMPTY).toValidProfile();
            if (!valid.isEmpty()) {
                overrideMap.put(ctx, valid);
            }
        }
        StyleContextOverrides nextOverrides = StyleContextOverrides.of(overrideMap);
        return new StyleDraft(styleId, parentId, name, baseStyle, profile, waterDraft, postProcess,
                nextOverrides, activeContext, nextMap, parentProfile, parentPostProcess, parentOverrides);
    }

    public StyleDraft updateActiveContextValues(
            final java.util.function.UnaryOperator<ContextOverrideProfile> updater
    ) {
        ContextDraft current = activeContextDraft();
        ContextOverrideProfile nextValues = updater.apply(current.values());
        return withActiveContextDraft(new ContextDraft(current.enabled(), nextValues));
    }

    public boolean sameValues(final StyleDraft other) {
        if (other == null) {
            return false;
        }
        return profile.equals(other.profile)
                && postProcess.equals(other.postProcess)
                && overrides.equals(other.overrides);
    }

    /** Returns a snapshot draft populated with this draft's parent/baseline parameters (for Base comparison capture). */
    public StyleDraft asParentBaselineDraft() {
        StyleContextOverrides baseOverrides = parentOverrides != null ? parentOverrides : StyleContextOverrides.EMPTY;
        return new StyleDraft(
                parentId != null ? parentId : styleId,
                parentId,
                name,
                baseStyle,
                parentProfile,
                WaterDraft.fromProfile(parentProfile.water()),
                parentPostProcess,
                baseOverrides,
                activeContext,
                contextDraftMap(baseOverrides),
                parentProfile,
                parentPostProcess,
                baseOverrides
        );
    }
}
