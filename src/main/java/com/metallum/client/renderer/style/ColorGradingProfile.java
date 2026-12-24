package com.metallum.client.renderer.style;

import java.util.Objects;

/**
 * Immutable post-processing, tonemapping, color grading, and 3D LUT configuration per style.
 * Defaults preserve pre-Stage-3A brightness and color identically ({@link TonemapOperator#VANILLA}, neutral grading).
 */
public record ColorGradingProfile(
        TonemapOperator tonemapOperator,
        float exposureEv,
        boolean autoExposureEnabled,
        float autoExposureMinEv,
        float autoExposureMaxEv,
        float autoExposureSpeed,
        float contrast,
        float saturation,
        float vibrance,
        float whiteBalanceTemp,
        float whiteBalanceTint,
        float vignetteStrength,
        String lutId,
        float lutStrength
) {
    public static final String LUT_NONE = "none";

    public static final float MIN_EXPOSURE_EV = -3.0f;
    public static final float MAX_EXPOSURE_EV = 3.0f;
    public static final float MIN_AUTO_MIN_EV = -4.0f;
    public static final float MAX_AUTO_MIN_EV = 2.0f;
    public static final float MIN_AUTO_MAX_EV = -2.0f;
    public static final float MAX_AUTO_MAX_EV = 4.0f;
    public static final float MIN_AUTO_SPEED = 0.1f;
    public static final float MAX_AUTO_SPEED = 10.0f;
    public static final float MIN_CONTRAST = 0.5f;
    public static final float MAX_CONTRAST = 1.8f;
    public static final float MIN_SATURATION = 0.0f;
    public static final float MAX_SATURATION = 2.0f;
    public static final float MIN_VIBRANCE = -1.0f;
    public static final float MAX_VIBRANCE = 1.0f;
    public static final float MIN_WHITE_BALANCE = -1.0f;
    public static final float MAX_WHITE_BALANCE = 1.0f;

    public static final ColorGradingProfile DEFAULTS = new ColorGradingProfile(
            TonemapOperator.VANILLA,
            0.0f,
            false,
            -2.0f,
            2.0f,
            2.5f,
            1.0f,
            1.0f,
            0.0f,
            0.0f,
            0.0f,
            0.0f,
            LUT_NONE,
            1.0f
    );

    public ColorGradingProfile {
        tonemapOperator = tonemapOperator == null ? TonemapOperator.VANILLA : tonemapOperator;
        exposureEv = clampFinite(exposureEv, MIN_EXPOSURE_EV, MAX_EXPOSURE_EV, 0.0f);
        autoExposureMinEv = clampFinite(autoExposureMinEv, MIN_AUTO_MIN_EV, MAX_AUTO_MIN_EV, -2.0f);
        autoExposureMaxEv = clampFinite(autoExposureMaxEv, MIN_AUTO_MAX_EV, MAX_AUTO_MAX_EV, 2.0f);
        if (autoExposureMaxEv < autoExposureMinEv) {
            autoExposureMaxEv = autoExposureMinEv;
        }
        autoExposureSpeed = clampFinite(autoExposureSpeed, MIN_AUTO_SPEED, MAX_AUTO_SPEED, 2.5f);
        contrast = clampFinite(contrast, MIN_CONTRAST, MAX_CONTRAST, 1.0f);
        saturation = clampFinite(saturation, MIN_SATURATION, MAX_SATURATION, 1.0f);
        vibrance = clampFinite(vibrance, MIN_VIBRANCE, MAX_VIBRANCE, 0.0f);
        whiteBalanceTemp = clampFinite(whiteBalanceTemp, MIN_WHITE_BALANCE, MAX_WHITE_BALANCE, 0.0f);
        whiteBalanceTint = clampFinite(whiteBalanceTint, MIN_WHITE_BALANCE, MAX_WHITE_BALANCE, 0.0f);
        vignetteStrength = clampFinite(vignetteStrength, 0.0f, 1.0f, 0.0f);
        lutId = (lutId == null || lutId.isBlank()) ? LUT_NONE : lutId.strip();
        lutStrength = clampFinite(lutStrength, 0.0f, 1.0f, 1.0f);
    }

    public boolean hasLut() {
        return !LUT_NONE.equalsIgnoreCase(lutId);
    }

    public ColorGradingProfile withTonemapOperator(final TonemapOperator v) {
        return new ColorGradingProfile(v, exposureEv, autoExposureEnabled, autoExposureMinEv, autoExposureMaxEv,
                autoExposureSpeed, contrast, saturation, vibrance, whiteBalanceTemp, whiteBalanceTint,
                vignetteStrength, lutId, lutStrength);
    }

    public ColorGradingProfile withExposureEv(final float v) {
        return new ColorGradingProfile(tonemapOperator, v, autoExposureEnabled, autoExposureMinEv, autoExposureMaxEv,
                autoExposureSpeed, contrast, saturation, vibrance, whiteBalanceTemp, whiteBalanceTint,
                vignetteStrength, lutId, lutStrength);
    }

    public ColorGradingProfile withAutoExposureEnabled(final boolean v) {
        return new ColorGradingProfile(tonemapOperator, exposureEv, v, autoExposureMinEv, autoExposureMaxEv,
                autoExposureSpeed, contrast, saturation, vibrance, whiteBalanceTemp, whiteBalanceTint,
                vignetteStrength, lutId, lutStrength);
    }

    public ColorGradingProfile withAutoExposureMinEv(final float v) {
        float clampedMin = clampFinite(v, MIN_AUTO_MIN_EV, MAX_AUTO_MIN_EV, -2.0f);
        float adjustedMax = Math.max(clampedMin, autoExposureMaxEv);
        return new ColorGradingProfile(tonemapOperator, exposureEv, autoExposureEnabled, clampedMin, adjustedMax,
                autoExposureSpeed, contrast, saturation, vibrance, whiteBalanceTemp, whiteBalanceTint,
                vignetteStrength, lutId, lutStrength);
    }

    public ColorGradingProfile withAutoExposureMaxEv(final float v) {
        float clampedMax = clampFinite(v, MIN_AUTO_MAX_EV, MAX_AUTO_MAX_EV, 2.0f);
        float adjustedMin = Math.min(autoExposureMinEv, clampedMax);
        return new ColorGradingProfile(tonemapOperator, exposureEv, autoExposureEnabled, adjustedMin, clampedMax,
                autoExposureSpeed, contrast, saturation, vibrance, whiteBalanceTemp, whiteBalanceTint,
                vignetteStrength, lutId, lutStrength);
    }

    public ColorGradingProfile withAutoExposureSpeed(final float v) {
        return new ColorGradingProfile(tonemapOperator, exposureEv, autoExposureEnabled, autoExposureMinEv, autoExposureMaxEv,
                v, contrast, saturation, vibrance, whiteBalanceTemp, whiteBalanceTint,
                vignetteStrength, lutId, lutStrength);
    }

    public ColorGradingProfile withContrast(final float v) {
        return new ColorGradingProfile(tonemapOperator, exposureEv, autoExposureEnabled, autoExposureMinEv, autoExposureMaxEv,
                autoExposureSpeed, v, saturation, vibrance, whiteBalanceTemp, whiteBalanceTint,
                vignetteStrength, lutId, lutStrength);
    }

    public ColorGradingProfile withSaturation(final float v) {
        return new ColorGradingProfile(tonemapOperator, exposureEv, autoExposureEnabled, autoExposureMinEv, autoExposureMaxEv,
                autoExposureSpeed, contrast, v, vibrance, whiteBalanceTemp, whiteBalanceTint,
                vignetteStrength, lutId, lutStrength);
    }

    public ColorGradingProfile withVibrance(final float v) {
        return new ColorGradingProfile(tonemapOperator, exposureEv, autoExposureEnabled, autoExposureMinEv, autoExposureMaxEv,
                autoExposureSpeed, contrast, saturation, v, whiteBalanceTemp, whiteBalanceTint,
                vignetteStrength, lutId, lutStrength);
    }

    public ColorGradingProfile withWhiteBalanceTemp(final float v) {
        return new ColorGradingProfile(tonemapOperator, exposureEv, autoExposureEnabled, autoExposureMinEv, autoExposureMaxEv,
                autoExposureSpeed, contrast, saturation, vibrance, v, whiteBalanceTint,
                vignetteStrength, lutId, lutStrength);
    }

    public ColorGradingProfile withWhiteBalanceTint(final float v) {
        return new ColorGradingProfile(tonemapOperator, exposureEv, autoExposureEnabled, autoExposureMinEv, autoExposureMaxEv,
                autoExposureSpeed, contrast, saturation, vibrance, whiteBalanceTemp, v,
                vignetteStrength, lutId, lutStrength);
    }

    public ColorGradingProfile withVignetteStrength(final float v) {
        return new ColorGradingProfile(tonemapOperator, exposureEv, autoExposureEnabled, autoExposureMinEv, autoExposureMaxEv,
                autoExposureSpeed, contrast, saturation, vibrance, whiteBalanceTemp, whiteBalanceTint,
                v, lutId, lutStrength);
    }

    public ColorGradingProfile withLutId(final String v) {
        return new ColorGradingProfile(tonemapOperator, exposureEv, autoExposureEnabled, autoExposureMinEv, autoExposureMaxEv,
                autoExposureSpeed, contrast, saturation, vibrance, whiteBalanceTemp, whiteBalanceTint,
                vignetteStrength, Objects.requireNonNullElse(v, LUT_NONE), lutStrength);
    }

    public ColorGradingProfile withLutStrength(final float v) {
        return new ColorGradingProfile(tonemapOperator, exposureEv, autoExposureEnabled, autoExposureMinEv, autoExposureMaxEv,
                autoExposureSpeed, contrast, saturation, vibrance, whiteBalanceTemp, whiteBalanceTint,
                vignetteStrength, lutId, v);
    }

    private static float clampFinite(final float v, final float min, final float max, final float fallback) {
        return Float.isFinite(v) ? Math.clamp(v, min, max) : fallback;
    }
}
