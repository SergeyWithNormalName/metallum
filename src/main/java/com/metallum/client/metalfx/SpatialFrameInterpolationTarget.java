package com.metallum.client.metalfx;

/** User-selected output cadence for Spatial Frame Interpolation. */
public enum SpatialFrameInterpolationTarget {
    HZ_60(60, "metallum.options.spatial_fi_target.60"),
    HZ_120(120, "metallum.options.spatial_fi_target.120");

    private final int framesPerSecond;
    private final String translationKey;

    SpatialFrameInterpolationTarget(final int framesPerSecond, final String translationKey) {
        this.framesPerSecond = framesPerSecond;
        this.translationKey = translationKey;
    }

    public int framesPerSecond() {
        return this.framesPerSecond;
    }

    public String translationKey() {
        return this.translationKey;
    }
}
