package com.metallum.client.renderer.style;

import com.metallum.client.material.labpbr.ThinSssConfig;

import java.nio.file.Path;
import java.util.Objects;

/**
 * Complete resolved definition for a data-driven visual style (built-in, resource-pack, or user JSON).
 */
public record VisualStyleDefinition(
        String id,
        String name,
        String nameKey,
        String parentId,
        SourceLayer sourceLayer,
        VisualStyleProfile profile,
        PostProcess postProcess,
        Path userFilePath,
        StyleContextOverrides overrides
) {
    /** Backward-compatible 7-arg constructor defaulting {@code overrides} to {@link StyleContextOverrides#EMPTY}. */
    public VisualStyleDefinition(
            final String id,
            final String name,
            final String parentId,
            final SourceLayer sourceLayer,
            final VisualStyleProfile profile,
            final PostProcess postProcess,
            final Path userFilePath
    ) {
        this(id, name, null, parentId, sourceLayer, profile, postProcess, userFilePath, StyleContextOverrides.EMPTY);
    }

    /** Backward-compatible 8-arg constructor without {@code nameKey}. */
    public VisualStyleDefinition(
            final String id,
            final String name,
            final String parentId,
            final SourceLayer sourceLayer,
            final VisualStyleProfile profile,
            final PostProcess postProcess,
            final Path userFilePath,
            final StyleContextOverrides overrides
    ) {
        this(id, name, null, parentId, sourceLayer, profile, postProcess, userFilePath, overrides);
    }
    public enum SourceLayer {
        BUILTIN,
        RESOURCE_PACK,
        USER
    }

    public record PostProcess(
            float hdrStrength,
            float bloomStrength,
            float godRayIntensity,
            float sunsetWarmth,
            float thinSssUserStrength,
            ColorGradingProfile colorGrading
    ) {
        public static final PostProcess DEFAULTS = new PostProcess(
                1.0f, 0.22f, 0.30f, 1.0f, ThinSssConfig.DEFAULT_STRENGTH, ColorGradingProfile.DEFAULTS);

        public PostProcess(
                final float hdrStrength,
                final float bloomStrength,
                final float godRayIntensity,
                final float sunsetWarmth,
                final float thinSssUserStrength
        ) {
            this(hdrStrength, bloomStrength, godRayIntensity, sunsetWarmth, thinSssUserStrength,
                    ColorGradingProfile.DEFAULTS);
        }

        public PostProcess {
            hdrStrength = clampFinite(hdrStrength, 0.0f, 2.0f, 1.0f);
            bloomStrength = clampFinite(bloomStrength, 0.0f, 1.0f, 0.22f);
            godRayIntensity = clampFinite(godRayIntensity, 0.0f, 1.0f, 0.30f);
            sunsetWarmth = clampFinite(sunsetWarmth, 0.0f, 1.0f, 1.0f);
            thinSssUserStrength = clampFinite(thinSssUserStrength, 0.0f, ThinSssConfig.MAX_STRENGTH, ThinSssConfig.DEFAULT_STRENGTH);
            colorGrading = colorGrading == null ? ColorGradingProfile.DEFAULTS : colorGrading;
        }

        public PostProcess withColorGrading(final ColorGradingProfile next) {
            return new PostProcess(hdrStrength, bloomStrength, godRayIntensity, sunsetWarmth, thinSssUserStrength, next);
        }

        private static float clampFinite(final float v, final float min, final float max, final float fallback) {
            return Float.isFinite(v) ? Math.clamp(v, min, max) : fallback;
        }
    }

    public VisualStyleDefinition {
        id = Objects.requireNonNull(id, "id").strip();
        name = Objects.requireNonNull(name, "name").strip();
        nameKey = nameKey == null || nameKey.isBlank() ? null : nameKey.strip();
        parentId = parentId == null || parentId.isBlank() ? null : parentId.strip();
        Objects.requireNonNull(sourceLayer, "sourceLayer");
        Objects.requireNonNull(profile, "profile");
        postProcess = postProcess == null ? PostProcess.DEFAULTS : postProcess;
        overrides = overrides == null ? StyleContextOverrides.EMPTY : overrides;
    }

    /**
     * Resolves the user-facing display name using {@code nameKey} when present and translated in the active
     * client resource packs; falls back cleanly to {@link #name()} for user presets or headless tests.
     */
    public String localizedName() {
        String key = effectiveNameKey();
        if (key != null) {
            try {
                String translated = net.minecraft.client.resources.language.I18n.get(key);
                if (translated != null && !translated.isBlank() && !translated.equals(key)) {
                    return translated;
                }
            } catch (Throwable ignored) {
                // Headless / early-init unit test run without initialized I18n
            }
        }
        return name;
    }

    private String effectiveNameKey() {
        if (nameKey != null) {
            return nameKey;
        }
        if (sourceLayer == SourceLayer.BUILTIN) {
            return VisualStyle.tryParse(id)
                    .map(style -> "metallum.style." + style.persistentName())
                    .orElse(null);
        }
        return null;
    }

    public boolean isBuiltInLayer() {
        return sourceLayer == SourceLayer.BUILTIN;
    }

    public boolean isUserOwned() {
        return sourceLayer == SourceLayer.USER;
    }

    /** Returns the effective profile after applying {@link PostProcess#sunsetWarmth()} scaling. */
    public VisualStyleProfile effectiveProfile() {
        return applySunsetWarmth(profile, postProcess.sunsetWarmth());
    }

    /** Applies the global sunset warmth scalar cleanly without duplicating fogStart or nightCoolness state. */
    public static VisualStyleProfile applySunsetWarmth(final VisualStyleProfile base, final float sunsetWarmth) {
        Objects.requireNonNull(base, "base");
        float safeWarmth = Float.isFinite(sunsetWarmth) ? Math.clamp(sunsetWarmth, 0.0f, 1.0f) : 1.0f;
        if (Math.abs(safeWarmth - 1.0f) <= 1.0e-5f) {
            return base;
        }
        CelestialLightingProfile sun = base.celestialLighting();
        LinearColor horizon = LinearColor.lerp(sun.normalSunColor(), sun.horizonSunColor(), safeWarmth);
        AtmosphereProfile fog = base.atmosphere();
        return new VisualStyleProfile(
                new CelestialLightingProfile(
                        sun.normalSunColor(), horizon,
                        sun.sunTransitionMinAltitude(), sun.sunTransitionMaxAltitude(), sun.sunIntensityScale(),
                        sun.moonColor(), sun.moonIntensityScale(), sun.moonPhaseFloor(), sun.moonPhaseResponse(),
                        sun.daySkyTint(), sun.sunsetSkyTint(), sun.nightSkyTint(), sun.skyIntensityScale(),
                        sun.dayAmbientTint(), sun.nightAmbientTint(), sun.ambientIntensityScale(), sun.sunPathRotation()
                ),
                new AtmosphereProfile(
                        fog.fogDistanceStartRatio(),
                        fog.sunsetAtmosphereWeight() * safeWarmth,
                        fog.nightCoolWeight(),
                        fog.rainDistanceScale(),
                        fog.thunderDistanceScale(),
                        fog.weatherDarkeningScale(),
                        fog.dayAtmosphereWeight(),
                        fog.dayAtmosphereTint(), fog.mistDensity()
                ),
                base.water(),
                base.giDiffuseStrength(),
                base.thinSssStrength(),
                base.blocklightColor(),
                base.blocklightIntensity(),
                base.giBounceSaturation(),
                base.emissiveStrength(),
                base.rainWetnessStrength(),
                base.clouds(),
                base.localGodRayStrength(), base.plantSwayStrength(), base.heatHazeStrength()
        );
    }

    /** Best-effort mapping to one of the five legacy enum slots for {@code RendererConfig} compatibility. */
    public VisualStyle closestLegacyStyle(final VisualStyleRegistry registry) {
        var direct = VisualStyle.tryParse(id);
        if (direct.isPresent()) {
            return direct.get();
        }
        String cursor = parentId;
        int depth = 0;
        while (cursor != null && depth++ < 16) {
            var match = VisualStyle.tryParse(cursor);
            if (match.isPresent()) {
                return match.get();
            }
            if (registry == null) {
                break;
            }
            var parentDef = registry.findRawParentId(cursor);
            cursor = parentDef.orElse(null);
        }
        return VisualStyle.REALISM;
    }
}
