package com.metallum.client.renderer.interpolation;

import java.util.Locale;
import java.util.EnumSet;
import java.util.Set;

/** Persisted scaler profiles used by quality tiers and manual overrides. */
public enum FrameRateMode {
    MANUAL,
    BALANCE,
    NO_GENERATION,
    MAXIMUM_SMOOTHNESS,
    STABLE_FPS;

    public String translationKey() {
        return "metallum.options.frame_rate_mode." + name().toLowerCase(Locale.ROOT);
    }

    public String tooltipKey() {
        return "metallum.options.frame_rate_mode.tooltip." + name().toLowerCase(Locale.ROOT);
    }

    /** Supported saved modes. Retired modes remain parseable for migration. */
    public static Set<FrameRateMode> selectableValues() {
        return EnumSet.of(MANUAL, BALANCE, NO_GENERATION);
    }

    /** Only automatic user profiles may use the existing 0.40 DRS safety floor. */
    public boolean usesAutomaticSpatialDrsFloor() {
        return this == NO_GENERATION || this == MAXIMUM_SMOOTHNESS;
    }

    /**
     * User intent is owned by the high-level profile except in Manual, where
     * the saved advanced Frame Interpolation toggle remains authoritative.
     */
    public boolean requestsFrameInterpolation(final boolean legacyRequest) {
        return switch (this) {
            case MANUAL, STABLE_FPS -> legacyRequest;
            case BALANCE, NO_GENERATION -> false;
            case MAXIMUM_SMOOTHNESS -> true;
        };
    }
}
