package com.metallum.client.renderer;

/** Layout constants for Planar Reflections on water. */
public final class PlanarReflectionLayout {
    public static final int TEXTURE_SLOT = 11;
    public static final int SAMPLER_SLOT = 11;
    public static final int GEOMETRY_BASE_BUFFER_SLOT = 8;
    // First vec4: plane Y, valid flag, main-to-capture UV scale X and Y.
    public static final int GEOMETRY_BASE_SLOT_STRIDE_BYTES = 256;

    /** Water waves hide the remaining low-frequency sampling error at this quarter-resolution target. */
    public static final float DEFAULT_RESOLUTION_SCALE = 0.25f;

    /** Re-render world geometry at 30 Hz while the water sample and wave distortion remain 60 Hz. */
    public static final int DEFAULT_UPDATE_INTERVAL_FRAMES = 2;

    public static int geometryGuardPixels(final int innerExtent) {
        // Reserve the maximum normal-induced offset in main-view pixels plus the
        // four-tap footprint, hardware bilinear filtering and one texel of falloff.
        return (int) Math.ceil(innerExtent * 0.024) + 3;
    }

    private PlanarReflectionLayout() {
    }
}
