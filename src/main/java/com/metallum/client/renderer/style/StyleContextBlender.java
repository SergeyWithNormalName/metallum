package com.metallum.client.renderer.style;

import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.material.FogType;

import java.util.Objects;

/**
 * Computes smooth temporal context weights (dimension, cave skylight occlusion, underwater immersion)
 * and resolves a frame-consistent {@link ResolvedStyleFrame} via linear/color interpolation.
 */
public final class StyleContextBlender {
    public enum DimensionKind {
        OVERWORLD,
        NETHER,
        THE_END
    }

    /** Cave transition time constant (~1.25s to reach 90% response, prevents flickering under tree leaves). */
    public static final double CAVE_TAU_SECONDS = 0.55;
    /** Underwater transition time constant (~0.25s to reach 90% response). */
    public static final double UNDERWATER_TAU_SECONDS = 0.11;

    private static final StyleContextBlender GLOBAL = new StyleContextBlender();

    private boolean initialized;
    private DimensionKind lastDimension = DimensionKind.OVERWORLD;
    private float netherWeight;
    private float endWeight;
    private float caveWeight;
    private float underwaterWeight;

    public static StyleContextBlender global() {
        return GLOBAL;
    }

    public synchronized void reset() {
        this.initialized = false;
        this.lastDimension = DimensionKind.OVERWORLD;
        this.netherWeight = 0.0f;
        this.endWeight = 0.0f;
        this.caveWeight = 0.0f;
        this.underwaterWeight = 0.0f;
    }

    /** Updates weights directly from active Minecraft client level & camera. Safe when null. */
    public synchronized void updateFromClient(
            final ClientLevel level,
            final Camera camera,
            final float deltaSeconds
    ) {
        if (level == null || camera == null) {
            reset();
            return;
        }
        DimensionKind dim = detectDimension(level);
        int skyLight = dim == DimensionKind.OVERWORLD
                ? level.getBrightness(LightLayer.SKY, camera.blockPosition())
                : 0;
        boolean inWater = camera.getFluidInCamera() == FogType.WATER;
        step(dim, skyLight, inWater, deltaSeconds);
    }

    /** Pure deterministic simulation step (reused by both runtime and unit tests). */
    public synchronized void step(
            final DimensionKind dim,
            final int skyLight,
            final boolean inWater,
            final double deltaSeconds
    ) {
        Objects.requireNonNull(dim, "dim");
        float targetNether = dim == DimensionKind.NETHER ? 1.0f : 0.0f;
        float targetEnd = dim == DimensionKind.THE_END ? 1.0f : 0.0f;
        float targetCave = computeCaveTarget(dim, skyLight);
        float targetUnderwater = inWater ? 1.0f : 0.0f;

        if (!this.initialized || dim != this.lastDimension) {
            this.initialized = true;
            this.lastDimension = dim;
            this.netherWeight = targetNether;
            this.endWeight = targetEnd;
            this.caveWeight = targetCave;
            this.underwaterWeight = targetUnderwater;
            return;
        }

        double dt = Double.isFinite(deltaSeconds) ? Math.clamp(deltaSeconds, 0.0, 0.25) : 0.0;
        this.netherWeight = targetNether;
        this.endWeight = targetEnd;
        if (dt > 0.0) {
            float caveAlpha = (float) (1.0 - Math.exp(-dt / CAVE_TAU_SECONDS));
            float waterAlpha = (float) (1.0 - Math.exp(-dt / UNDERWATER_TAU_SECONDS));
            this.caveWeight = clamp01(this.caveWeight + (targetCave - this.caveWeight) * caveAlpha);
            this.underwaterWeight = clamp01(this.underwaterWeight + (targetUnderwater - this.underwaterWeight) * waterAlpha);
        }
    }

    public static float computeCaveTarget(final DimensionKind dim, final int skyLight) {
        if (dim != DimensionKind.OVERWORLD) {
            return 0.0f;
        }
        int clamped = Math.clamp(skyLight, 0, 15);
        if (clamped <= 3) {
            return 1.0f;
        }
        if (clamped >= 9) {
            return 0.0f;
        }
        return 1.0f - smoothstep(3.0f, 9.0f, clamped);
    }

    public synchronized float netherWeight() { return netherWeight; }
    public synchronized float endWeight() { return endWeight; }
    public synchronized float caveWeight() { return caveWeight; }
    public synchronized float underwaterWeight() { return underwaterWeight; }

    public synchronized ResolvedStyleFrame resolve(
            final VisualStyleProfile baseProfile,
            final ColorGradingProfile baseGrading,
            final StyleContextOverrides overrides
    ) {
        return resolveWithWeights(
                baseProfile,
                baseGrading,
                overrides,
                this.netherWeight,
                this.endWeight,
                this.caveWeight,
                this.underwaterWeight
        );
    }

    /** Resolves a frame deterministically for arbitrary explicit context weights (pure/stateless). */
    public static ResolvedStyleFrame resolveWithWeights(
            final VisualStyleProfile baseProfile,
            final ColorGradingProfile baseGrading,
            final StyleContextOverrides overrides,
            final float netherW,
            final float endW,
            final float caveW,
            final float underwaterW
    ) {
        Objects.requireNonNull(baseProfile, "baseProfile");
        ColorGradingProfile safeGrading = baseGrading == null ? ColorGradingProfile.DEFAULTS : baseGrading;
        if (overrides == null || overrides.isEmpty()) {
            return ResolvedStyleFrame.identity(baseProfile, safeGrading);
        }

        float nw = clamp01(netherW);
        float ew = clamp01(endW);
        float cw = clamp01(caveW);
        float uw = clamp01(underwaterW);
        if (nw <= 1.0e-5f && ew <= 1.0e-5f && cw <= 1.0e-5f && uw <= 1.0e-5f) {
            return ResolvedStyleFrame.identity(baseProfile, safeGrading);
        }

        StateAccumulator acc = new StateAccumulator(baseProfile, safeGrading);
        applyIfActive(acc, overrides.get(StyleContext.NETHER), nw, false);
        applyIfActive(acc, overrides.get(StyleContext.THE_END), ew, false);
        applyIfActive(acc, overrides.get(StyleContext.CAVE), cw, false);
        applyIfActive(acc, overrides.get(StyleContext.UNDERWATER), uw, true);
        return acc.build(nw, ew, cw, uw);
    }

    private static void applyIfActive(
            final StateAccumulator acc,
            final ContextOverrideProfile ov,
            final float weight,
            final boolean isUnderwater
    ) {
        if (ov == null || ov.isEmpty() || weight <= 1.0e-5f) {
            return;
        }
        if (ov.fogColor() != null) {
            acc.fogColor = acc.fogColor == null
                    ? ov.fogColor()
                    : LinearColor.lerp(acc.fogColor, ov.fogColor(), weight);
            acc.fogColorWeight = clamp01(acc.fogColorWeight + (1.0f - acc.fogColorWeight) * weight);
        }
        if (ov.fogStartRatio() != null) {
            acc.fogStartRatio = lerp(acc.fogStartRatio, ov.fogStartRatio(), weight);
            acc.fogStartRatioWeight = clamp01(acc.fogStartRatioWeight + (1.0f - acc.fogStartRatioWeight) * weight);
        }
        if (ov.fogDensityScale() != null) {
            acc.fogDensityScale = lerp(acc.fogDensityScale, ov.fogDensityScale(), weight);
        }
        if (ov.ambientTint() != null) {
            acc.dayAmbient = LinearColor.lerp(acc.dayAmbient, ov.ambientTint(), weight);
            acc.nightAmbient = LinearColor.lerp(acc.nightAmbient, ov.ambientTint(), weight);
            acc.ambientOverride = acc.ambientOverride == null
                    ? ov.ambientTint()
                    : LinearColor.lerp(acc.ambientOverride, ov.ambientTint(), weight);
            acc.ambientWeight = clamp01(acc.ambientWeight + (1.0f - acc.ambientWeight) * weight);
        }
        if (ov.ambientIntensityScale() != null) {
            acc.ambientIntensity = lerp(acc.ambientIntensity, ov.ambientIntensityScale(), weight);
            acc.ambientIntensityOverride = lerp(acc.ambientIntensityOverride, ov.ambientIntensityScale(), weight);
            acc.ambientIntensityWeight = clamp01(acc.ambientIntensityWeight + (1.0f - acc.ambientIntensityWeight) * weight);
        }
        if (ov.blocklightColor() != null) {
            acc.blocklightColor = LinearColor.lerp(acc.blocklightColor, ov.blocklightColor(), weight);
        }
        if (ov.blocklightIntensity() != null) {
            acc.blocklightIntensity = lerp(acc.blocklightIntensity, ov.blocklightIntensity(), weight);
        }
        if (ov.giDiffuseStrength() != null) {
            acc.giDiffuseStrength = lerp(acc.giDiffuseStrength, ov.giDiffuseStrength(), weight);
        }
        if (ov.exposureOffsetEv() != null) {
            acc.exposureEv = Math.clamp(acc.exposureEv + ov.exposureOffsetEv() * weight,
                    ColorGradingProfile.MIN_EXPOSURE_EV, ColorGradingProfile.MAX_EXPOSURE_EV);
        }
        if (ov.lutId() != null) {
            boolean baseHadLut = !ColorGradingProfile.LUT_NONE.equalsIgnoreCase(acc.lutId);
            boolean ovWantsNone = ColorGradingProfile.LUT_NONE.equalsIgnoreCase(ov.lutId());
            if (ovWantsNone) {
                if (weight > acc.dominantLutWeight && weight >= 0.5f) {
                    acc.lutId = ColorGradingProfile.LUT_NONE;
                    acc.dominantLutWeight = weight;
                }
                acc.lutStrength = lerp(acc.lutStrength, 0.0f, weight);
            } else {
                float targetStrength = ov.lutStrength() != null ? ov.lutStrength() : 1.0f;
                if (!baseHadLut) {
                    if (weight >= acc.dominantLutWeight) {
                        acc.lutId = ov.lutId();
                        acc.dominantLutWeight = weight;
                    }
                    acc.lutStrength = targetStrength * weight;
                } else {
                    if (weight >= 0.5f && weight >= acc.dominantLutWeight) {
                        acc.lutId = ov.lutId();
                        acc.dominantLutWeight = weight;
                    }
                    acc.lutStrength = lerp(acc.lutStrength, targetStrength, weight);
                }
            }
        } else if (ov.lutStrength() != null) {
            acc.lutStrength = lerp(acc.lutStrength, ov.lutStrength(), weight);
        }

        if (isUnderwater) {
            if (ov.underwaterTint() != null) {
                acc.underwaterTint = acc.underwaterTint == null
                        ? ov.underwaterTint()
                        : LinearColor.lerp(acc.underwaterTint, ov.underwaterTint(), weight);
                acc.underwaterTintWeight = clamp01(acc.underwaterTintWeight + (1.0f - acc.underwaterTintWeight) * weight);
            }
            if (ov.underwaterAbsorption() != null && acc.waterEnhanced) {
                acc.waterAbsorption = LinearColor.lerp(acc.waterAbsorption, ov.underwaterAbsorption(), weight);
            }
            if (ov.causticStrength() != null && acc.waterEnhanced) {
                acc.waterCaustics = lerp(acc.waterCaustics, ov.causticStrength(), weight);
            }
        }
    }

    private static DimensionKind detectDimension(final ClientLevel level) {
        return dimensionKind(level.dimension() == Level.END || level.dimensionTypeRegistration().is(BuiltinDimensionTypes.END),
                level.dimensionType().hasSkyLight());
    }

    static DimensionKind dimensionKind(final boolean end, final boolean skyLight) {
        // The built-in End has skylight in 26.x.
        if (end) return DimensionKind.THE_END;
        return skyLight ? DimensionKind.OVERWORLD : DimensionKind.NETHER;
    }

    private static float lerp(final float a, final float b, final float t) {
        return a + (b - a) * clamp01(t);
    }

    private static float clamp01(final float v) {
        return Float.isFinite(v) ? Math.clamp(v, 0.0f, 1.0f) : 0.0f;
    }

    private static float smoothstep(final float edge0, final float edge1, final float x) {
        float t = clamp01((x - edge0) / Math.max(edge1 - edge0, 1.0e-5f));
        return t * t * (3.0f - 2.0f * t);
    }

    private static final class StateAccumulator {
        final VisualStyleProfile base;
        final ColorGradingProfile baseGrading;
        LinearColor fogColor;
        float fogColorWeight;
        float fogStartRatio;
        float fogStartRatioWeight;
        float fogDensityScale = 1.0f;
        LinearColor dayAmbient;
        LinearColor nightAmbient;
        float ambientIntensity;
        LinearColor ambientOverride;
        float ambientWeight;
        float ambientIntensityOverride;
        float ambientIntensityWeight;
        LinearColor blocklightColor;
        float blocklightIntensity;
        float giDiffuseStrength;
        float exposureEv;
        String lutId;
        float lutStrength;
        float dominantLutWeight;
        final boolean waterEnhanced;
        LinearColor waterAbsorption;
        float waterCaustics;
        LinearColor underwaterTint;
        float underwaterTintWeight;

        StateAccumulator(final VisualStyleProfile base, final ColorGradingProfile baseGrading) {
            this.base = base;
            this.baseGrading = baseGrading;
            this.fogStartRatio = base.atmosphere().fogDistanceStartRatio();
            this.dayAmbient = base.celestialLighting().dayAmbientTint();
            this.nightAmbient = base.celestialLighting().nightAmbientTint();
            this.ambientIntensity = base.celestialLighting().ambientIntensityScale();
            this.ambientIntensityOverride = this.ambientIntensity;
            this.blocklightColor = base.blocklightColor();
            this.blocklightIntensity = base.blocklightIntensity();
            this.giDiffuseStrength = base.giDiffuseStrength();
            this.exposureEv = baseGrading.exposureEv();
            this.lutId = baseGrading.lutId();
            this.lutStrength = baseGrading.lutStrength();
            this.waterEnhanced = base.water().enhanced();
            this.waterAbsorption = base.water().absorption();
            this.waterCaustics = base.water().causticStrength();
        }

        ResolvedStyleFrame build(final float nw, final float ew, final float cw, final float uw) {
            CelestialLightingProfile c = base.celestialLighting();
            CelestialLightingProfile resolvedCel = new CelestialLightingProfile(
                    c.normalSunColor(), c.horizonSunColor(), c.sunTransitionMinAltitude(), c.sunTransitionMaxAltitude(),
                    c.sunIntensityScale(), c.moonColor(), c.moonIntensityScale(), c.moonPhaseFloor(), c.moonPhaseResponse(),
                    c.daySkyTint(), c.sunsetSkyTint(), c.nightSkyTint(), c.skyIntensityScale(),
                    dayAmbient, nightAmbient, Math.max(0.0f, ambientIntensity), c.sunPathRotation()
            );
            AtmosphereProfile a = base.atmosphere();
            AtmosphereProfile resolvedAtmo = new AtmosphereProfile(
                    Math.clamp(fogStartRatio, 0.05f, 1.0f), a.sunsetAtmosphereWeight(), a.nightCoolWeight(),
                    a.rainDistanceScale(), a.thunderDistanceScale(), a.weatherDarkeningScale(),
                    a.dayAtmosphereWeight(), a.dayAtmosphereTint(), a.mistDensity()
            );
            WaterStyleProfile w = base.water();
            WaterStyleProfile resolvedWater = WaterStyleProfile.sanitized(
                    w.enhanced(), w.preservesPreReflectionAppearance(), w.waveStrength(), w.displacementStrength(),
                    w.reflectionStrength(), w.refractionStrength(), w.reflectionBodyStrength(),
                    waterEnhanced ? Math.clamp(waterCaustics, 0.0f, 1.0f) : 0.0f,
                    w.roughness(), w.transmission(), w.opticalDepth(),
                    waterEnhanced ? waterAbsorption : LinearColor.BLACK,
                    w.waveScale(), w.waveSpeed(), w.skyReflectionStrength()
            );
            VisualStyleProfile resolvedProfile = new VisualStyleProfile(
                    resolvedCel, resolvedAtmo, resolvedWater,
                    Math.clamp(giDiffuseStrength, 0.0f, VisualStyleProfile.MAX_EFFECT_STRENGTH),
                    base.thinSssStrength(),
                    blocklightColor,
                    Math.clamp(blocklightIntensity, 0.0f, VisualStyleProfile.MAX_BLOCKLIGHT_INTENSITY),
                    base.giBounceSaturation(),
                    base.emissiveStrength(),
                    base.rainWetnessStrength(),
                    base.clouds(),
                    base.localGodRayStrength(), base.plantSwayStrength(), base.heatHazeStrength()
            );
            ColorGradingProfile resolvedGrading = baseGrading
                    .withExposureEv(exposureEv)
                    .withLutId(lutId)
                    .withLutStrength(lutStrength);
            return new ResolvedStyleFrame(
                    resolvedProfile,
                    resolvedGrading,
                    fogColor,
                    fogColorWeight,
                    Math.clamp(fogStartRatio, 0.05f, 1.0f),
                    fogStartRatioWeight,
                    Math.clamp(fogDensityScale, 0.1f, 4.0f),
                    underwaterTint,
                    underwaterTintWeight,
                    ambientOverride,
                    ambientWeight,
                    ambientIntensityOverride,
                    ambientIntensityWeight,
                    nw, ew, cw, uw
            );
        }
    }
}
