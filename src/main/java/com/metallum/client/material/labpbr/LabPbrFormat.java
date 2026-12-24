package com.metallum.client.material.labpbr;

import java.util.Locale;
import java.util.Properties;

/** Small, CPU-only helpers for the LabPBR sidecar convention. */
public final class LabPbrFormat {
    public static final int SSS_FIRST_CODE = 65;
    public static final int SSS_LAST_CODE = 255;
    /** Default maximum authored back-side directional weight. */
    public static final float SSS_MAX_WEIGHT = 0.60f;
    /** User multiplier range, applied to the existing per-style contribution. */
    public static final float SSS_MAX_STRENGTH = 4.0f;
    /** Per-style multiplier range, applied after the user multiplier. */
    public static final float SSS_MAX_STYLE_STRENGTH = 1.25f;
    /** Artistic ceiling for the independent, light-gated back-scatter lobe. */
    public static final float SSS_MAX_EFFECTIVE_WEIGHT = 3.0f;
    public static final int NORMAL_PRESENT = 0x55;
    public static final int SPECULAR_PRESENT = 0xaa;
    public static final int BOTH_PRESENT = 0xff;

    private LabPbrFormat() {}

    /**
     * An absent declaration is common in packs and is treated as LabPBR 1.3.
     * An explicit non-LabPBR or unsupported version disables these sidecars.
     */
    public static boolean acceptsTextureProperties(Properties properties) {
        if (properties == null || !properties.containsKey("format")) return true;
        String format = properties.getProperty("format", "").trim().toLowerCase(Locale.ROOT);
        return format.equals("lab-pbr") || format.equals("lab-pbr/1.3");
    }

    public static int presenceAlpha(boolean normalPresent, boolean specularPresent) {
        if (normalPresent && specularPresent) return BOTH_PRESENT;
        if (normalPresent) return NORMAL_PRESENT;
        if (specularPresent) return SPECULAR_PRESENT;
        return 0;
    }

    public static boolean hasNormal(int encodedAlpha) {
        return encodedAlpha == NORMAL_PRESENT || encodedAlpha == BOTH_PRESENT;
    }

    public static boolean hasSpecular(int encodedAlpha) {
        return encodedAlpha == SPECULAR_PRESENT || encodedAlpha == BOTH_PRESENT;
    }

    public static boolean hasAtLeastBasePriority(String basePackId, String sidecarPackId,
                                                 int basePriority, int sidecarPriority) {
        return basePackId.equals(sidecarPackId) || sidecarPriority >= basePriority;
    }

    /** LabPBR 1.3 blue channel: codes 0..64 are porosity, 65..255 encode SSS amount. */
    public static float decodeSubsurfaceWeight(int encodedBlue) {
        if (encodedBlue < SSS_FIRST_CODE || encodedBlue > SSS_LAST_CODE) return 0.0f;
        float decoded = (encodedBlue - SSS_FIRST_CODE) / 190.0f;
        return Math.min(SSS_MAX_WEIGHT, SSS_MAX_WEIGHT * decoded);
    }

    /** Bounded appearance control that scales the authored back-scatter lobe. */
    public static float decodeSubsurfaceWeight(int encodedBlue, float strength) {
        float safeStrength = Float.isFinite(strength)
                ? Math.clamp(strength, 0.0f, SSS_MAX_STRENGTH) : 1.0f;
        return Math.min(SSS_MAX_WEIGHT * SSS_MAX_STRENGTH,
                decodeSubsurfaceWeight(encodedBlue) * safeStrength);
    }

    /** Combines the user multiplier with the validated active-style override. */
    public static float decodeSubsurfaceWeight(int encodedBlue, float strength, float styleStrength) {
        float safeStyleStrength = Float.isFinite(styleStrength)
                ? Math.clamp(styleStrength, 0.0f, SSS_MAX_STYLE_STRENGTH) : 1.0f;
        return Math.min(SSS_MAX_EFFECTIVE_WEIGHT,
                decodeSubsurfaceWeight(encodedBlue, strength) * safeStyleStrength);
    }

    /** Returns the shader-side authored-weight ceiling for a bounded user strength. */
    public static float effectiveSssMaxWeight(float strength) {
        float safeStrength = Float.isFinite(strength)
                ? Math.clamp(strength, 0.0f, SSS_MAX_STRENGTH) : 1.0f;
        return Math.min(SSS_MAX_WEIGHT * SSS_MAX_STRENGTH, SSS_MAX_WEIGHT * safeStrength);
    }

    public static float effectiveStyledSssMaxWeight(float strength) {
        return Math.min(SSS_MAX_EFFECTIVE_WEIGHT,
                effectiveSssMaxWeight(strength) * SSS_MAX_STYLE_STRENGTH);
    }

    /** CPU reference: invalid coordinates or a stale/unpublished companion generation mean no SSS. */
    public static float decodeSubsurfaceWeight(int encodedBlue, boolean uvValid, boolean atlasGenerationValid) {
        return uvValid && atlasGenerationValid ? decodeSubsurfaceWeight(encodedBlue) : 0.0f;
    }

    static boolean hasCurrentAtlasGeneration(boolean baseTextureMatches, boolean specularAtlasPublished) {
        return baseTextureMatches && specularAtlasPublished;
    }

    public static boolean isTargetOnlySpriteUse(boolean targetUse, boolean nonTargetOrUnknownUse) {
        return targetUse && !nonTargetOrUnknownUse;
    }

    public static boolean useDefaultSssFallback(boolean validAuthoredSpecular, boolean eligibleTagSprite) {
        return !validAuthoredSpecular && eligibleTagSprite;
    }
}
