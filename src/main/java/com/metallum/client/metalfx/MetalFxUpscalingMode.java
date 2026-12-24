package com.metallum.client.metalfx;

import java.util.Locale;

/** Unified dropdown selection for MetalFX upscaling in Sodium GUI. */
public enum MetalFxUpscalingMode {
    OFF("metallum.options.metalfx_upscaling.off"),
    SPATIAL("metallum.options.metalfx_upscaling.spatial"),
    SPATIAL_FI("metallum.options.metalfx_upscaling.spatial_fi"),
    TEMPORAL("metallum.options.metalfx_upscaling.temporal"),
    TEMPORAL_FI("metallum.options.metalfx_upscaling.temporal_fi");

    private final String translationKey;

    MetalFxUpscalingMode(final String translationKey) {
        this.translationKey = translationKey;
    }

    public String translationKey() {
        return this.translationKey;
    }

    public MetalFxUpscalingMode upscalerOnly() {
        return switch (this) {
            case SPATIAL_FI -> SPATIAL;
            case TEMPORAL_FI -> TEMPORAL;
            default -> this;
        };
    }

    public boolean isEnabled() {
        return this != OFF;
    }

    public boolean isFrameInterpolationEnabled() {
        return this == SPATIAL_FI || this == TEMPORAL_FI;
    }

    public static MetalFxUpscalingMode parse(final String value) {
        if (value == null || value.isBlank()) {
            return OFF;
        }
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return OFF;
        }
    }
}
