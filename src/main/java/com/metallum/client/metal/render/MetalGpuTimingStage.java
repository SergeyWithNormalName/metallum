package com.metallum.client.metal.render;

/** Stable Java/native identifiers for the opt-in per-stage GPU profiler. */
public enum MetalGpuTimingStage {
    NONE(-1),
    WORLD_OPAQUE(0),
    TRANSLUCENT(1),
    ENTITIES(2),
    HDR_EXTRACT(3),
    HISTOGRAM_EXPOSURE(4),
    BLOOM_HORIZONTAL(5), // Historical ABI slot now records the combined bloom pass.
    BLOOM_VERTICAL(6),   // Reserved to keep following native stage IDs stable.
    HDR_RECONSTRUCTION(7),
    METAL_FX(8),
    UI_SEED(9),
    UI(10),
    PRESENT(11),
    /** Native display mapper already owns this historical slot. */
    ACTUAL_HDR_DISPLAY(12),
    LIGHT_UPLOAD_CLUSTER_BUILD(13),
    SUN_SHADOW(14),
    VOXEL_UPDATE(15),
    /** Reserved for the future bounded player-attached local-shadow compute pass. */
    DYNAMIC_LOCAL_SHADOW(16),
    /** Native Temporal depth-to-motion/reactive generation. */
    TEMPORAL_INPUTS(17),
    /** Native depth-equal entity velocity replay, emitted only when packets exist. */
    TEMPORAL_ENTITY_REPLAY(18),
    /** MetalFX Frame Interpolator encode; presentation stages follow in stage 7. */
    FRAME_INTERPOLATION(19),
    /** Bounded G3 geometry apply plus direct-source injection for dirty bricks. */
    GI_INJECT(20),
    /** Frozen near-cascade G4 bounce initialization plus one Jacobi transport. */
    GI_TRANSPORT(21),
    /** Half-resolution water receiver capture and reduced Geometry queries. */
    WATER_REFLECTION_CAPTURE(22),
    WATER_REFLECTION_CLASSIFY(23),
    WATER_REFLECTION_HI_Z(24),
    WATER_REFLECTION_TRACE(25),
    REFLECTION_COMPACTION(26),
    REFLECTION_WORLD_FALLBACK(27),
    REFLECTION_OPAQUE_RESOLVE(28),
    WORLD_CUTOUT(29),
    GOD_RAY_LOCAL(30);

    public static final int PROFILED_STAGE_COUNT = 31;

    private final int nativeId;

    MetalGpuTimingStage(final int nativeId) {
        this.nativeId = nativeId;
    }

    int nativeId() {
        return this.nativeId;
    }
}
