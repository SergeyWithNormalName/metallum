package com.metallum.client.renderer.style;

import java.util.Objects;

/**
 * Sparse per-context overrides applied smoothly via runtime lerp when active.
 * Nullable fields fall back to the active base style profile.
 */
public record ContextOverrideProfile(
        LinearColor fogColor,
        Float fogStartRatio,
        Float fogDensityScale,
        LinearColor ambientTint,
        Float ambientIntensityScale,
        LinearColor blocklightColor,
        Float blocklightIntensity,
        Float giDiffuseStrength,
        Float exposureOffsetEv,
        String lutId,
        Float lutStrength,
        LinearColor underwaterTint,
        LinearColor underwaterAbsorption,
        Float causticStrength
) {
    public static final ContextOverrideProfile EMPTY = new ContextOverrideProfile(
            null, null, null, null, null, null, null, null, null, null, null, null, null, null
    );

    public ContextOverrideProfile {
        fogStartRatio = clampNullable(fogStartRatio, 0.05f, 1.0f);
        fogDensityScale = clampNullable(fogDensityScale, 0.1f, 4.0f);
        ambientIntensityScale = clampNullable(ambientIntensityScale, 0.0f, 3.0f);
        blocklightIntensity = clampNullable(blocklightIntensity, 0.0f, VisualStyleProfile.MAX_BLOCKLIGHT_INTENSITY);
        giDiffuseStrength = clampNullable(giDiffuseStrength, 0.0f, VisualStyleProfile.MAX_EFFECT_STRENGTH);
        exposureOffsetEv = clampNullable(exposureOffsetEv, ColorGradingProfile.MIN_EXPOSURE_EV, ColorGradingProfile.MAX_EXPOSURE_EV);
        lutId = (lutId == null || lutId.isBlank()) ? null : lutId.strip();
        lutStrength = clampNullable(lutStrength, 0.0f, 1.0f);
        causticStrength = clampNullable(causticStrength, 0.0f, 1.0f);
    }

    public boolean isEmpty() {
        return fogColor == null && fogStartRatio == null && fogDensityScale == null
                && ambientTint == null && ambientIntensityScale == null
                && blocklightColor == null && blocklightIntensity == null
                && giDiffuseStrength == null && exposureOffsetEv == null
                && lutId == null && lutStrength == null
                && underwaterTint == null && underwaterAbsorption == null && causticStrength == null;
    }

    /** Sparse child override inheritance over a parent override (null inherits parent value). */
    public ContextOverrideProfile mergeOver(final ContextOverrideProfile parent) {
        if (parent == null || parent.isEmpty()) {
            return this;
        }
        return new ContextOverrideProfile(
                fogColor != null ? fogColor : parent.fogColor,
                fogStartRatio != null ? fogStartRatio : parent.fogStartRatio,
                fogDensityScale != null ? fogDensityScale : parent.fogDensityScale,
                ambientTint != null ? ambientTint : parent.ambientTint,
                ambientIntensityScale != null ? ambientIntensityScale : parent.ambientIntensityScale,
                blocklightColor != null ? blocklightColor : parent.blocklightColor,
                blocklightIntensity != null ? blocklightIntensity : parent.blocklightIntensity,
                giDiffuseStrength != null ? giDiffuseStrength : parent.giDiffuseStrength,
                exposureOffsetEv != null ? exposureOffsetEv : parent.exposureOffsetEv,
                lutId != null ? lutId : parent.lutId,
                lutStrength != null ? lutStrength : parent.lutStrength,
                underwaterTint != null ? underwaterTint : parent.underwaterTint,
                underwaterAbsorption != null ? underwaterAbsorption : parent.underwaterAbsorption,
                causticStrength != null ? causticStrength : parent.causticStrength
        );
    }

    public ContextOverrideProfile withFogColor(final LinearColor v) {
        return new ContextOverrideProfile(v, fogStartRatio, fogDensityScale, ambientTint, ambientIntensityScale,
                blocklightColor, blocklightIntensity, giDiffuseStrength, exposureOffsetEv, lutId, lutStrength,
                underwaterTint, underwaterAbsorption, causticStrength);
    }

    public ContextOverrideProfile withFogStartRatio(final Float v) {
        return new ContextOverrideProfile(fogColor, v, fogDensityScale, ambientTint, ambientIntensityScale,
                blocklightColor, blocklightIntensity, giDiffuseStrength, exposureOffsetEv, lutId, lutStrength,
                underwaterTint, underwaterAbsorption, causticStrength);
    }

    public ContextOverrideProfile withFogDensityScale(final Float v) {
        return new ContextOverrideProfile(fogColor, fogStartRatio, v, ambientTint, ambientIntensityScale,
                blocklightColor, blocklightIntensity, giDiffuseStrength, exposureOffsetEv, lutId, lutStrength,
                underwaterTint, underwaterAbsorption, causticStrength);
    }

    public ContextOverrideProfile withAmbientTint(final LinearColor v) {
        return new ContextOverrideProfile(fogColor, fogStartRatio, fogDensityScale, v, ambientIntensityScale,
                blocklightColor, blocklightIntensity, giDiffuseStrength, exposureOffsetEv, lutId, lutStrength,
                underwaterTint, underwaterAbsorption, causticStrength);
    }

    public ContextOverrideProfile withAmbientIntensityScale(final Float v) {
        return new ContextOverrideProfile(fogColor, fogStartRatio, fogDensityScale, ambientTint, v,
                blocklightColor, blocklightIntensity, giDiffuseStrength, exposureOffsetEv, lutId, lutStrength,
                underwaterTint, underwaterAbsorption, causticStrength);
    }

    public ContextOverrideProfile withBlocklightColor(final LinearColor v) {
        return new ContextOverrideProfile(fogColor, fogStartRatio, fogDensityScale, ambientTint, ambientIntensityScale,
                v, blocklightIntensity, giDiffuseStrength, exposureOffsetEv, lutId, lutStrength,
                underwaterTint, underwaterAbsorption, causticStrength);
    }

    public ContextOverrideProfile withBlocklightIntensity(final Float v) {
        return new ContextOverrideProfile(fogColor, fogStartRatio, fogDensityScale, ambientTint, ambientIntensityScale,
                blocklightColor, v, giDiffuseStrength, exposureOffsetEv, lutId, lutStrength,
                underwaterTint, underwaterAbsorption, causticStrength);
    }

    public ContextOverrideProfile withGiDiffuseStrength(final Float v) {
        return new ContextOverrideProfile(fogColor, fogStartRatio, fogDensityScale, ambientTint, ambientIntensityScale,
                blocklightColor, blocklightIntensity, v, exposureOffsetEv, lutId, lutStrength,
                underwaterTint, underwaterAbsorption, causticStrength);
    }

    public ContextOverrideProfile withExposureOffsetEv(final Float v) {
        return new ContextOverrideProfile(fogColor, fogStartRatio, fogDensityScale, ambientTint, ambientIntensityScale,
                blocklightColor, blocklightIntensity, giDiffuseStrength, v, lutId, lutStrength,
                underwaterTint, underwaterAbsorption, causticStrength);
    }

    public ContextOverrideProfile withLutId(final String v) {
        return new ContextOverrideProfile(fogColor, fogStartRatio, fogDensityScale, ambientTint, ambientIntensityScale,
                blocklightColor, blocklightIntensity, giDiffuseStrength, exposureOffsetEv, v, lutStrength,
                underwaterTint, underwaterAbsorption, causticStrength);
    }

    public ContextOverrideProfile withLutStrength(final Float v) {
        return new ContextOverrideProfile(fogColor, fogStartRatio, fogDensityScale, ambientTint, ambientIntensityScale,
                blocklightColor, blocklightIntensity, giDiffuseStrength, exposureOffsetEv, lutId, v,
                underwaterTint, underwaterAbsorption, causticStrength);
    }

    public ContextOverrideProfile withUnderwaterTint(final LinearColor v) {
        return new ContextOverrideProfile(fogColor, fogStartRatio, fogDensityScale, ambientTint, ambientIntensityScale,
                blocklightColor, blocklightIntensity, giDiffuseStrength, exposureOffsetEv, lutId, lutStrength,
                v, underwaterAbsorption, causticStrength);
    }

    public ContextOverrideProfile withUnderwaterAbsorption(final LinearColor v) {
        return new ContextOverrideProfile(fogColor, fogStartRatio, fogDensityScale, ambientTint, ambientIntensityScale,
                blocklightColor, blocklightIntensity, giDiffuseStrength, exposureOffsetEv, lutId, lutStrength,
                underwaterTint, v, causticStrength);
    }

    public ContextOverrideProfile withCausticStrength(final Float v) {
        return new ContextOverrideProfile(fogColor, fogStartRatio, fogDensityScale, ambientTint, ambientIntensityScale,
                blocklightColor, blocklightIntensity, giDiffuseStrength, exposureOffsetEv, lutId, lutStrength,
                underwaterTint, underwaterAbsorption, v);
    }

    private static Float clampNullable(final Float value, final float min, final float max) {
        if (value == null) {
            return null;
        }
        return Float.isFinite(value) ? Math.clamp(value, min, max) : null;
    }

    public static boolean nullableColorEquals(final LinearColor a, final LinearColor b) {
        if (a == null && b == null) return true;
        if (a == null || b == null) return false;
        return Math.abs(a.red() - b.red()) <= 1.0e-5f
                && Math.abs(a.green() - b.green()) <= 1.0e-5f
                && Math.abs(a.blue() - b.blue()) <= 1.0e-5f;
    }

    public static boolean nullableFloatEquals(final Float a, final Float b) {
        if (a == null && b == null) return true;
        if (a == null || b == null) return false;
        return Math.abs(a - b) <= 1.0e-5f;
    }
}
