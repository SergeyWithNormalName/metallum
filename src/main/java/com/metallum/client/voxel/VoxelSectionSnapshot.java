package com.metallum.client.voxel;

import java.util.Arrays;

/** Immutable 16^3, 4x-subdivision source data for one accepted Sodium section. */
public final class VoxelSectionSnapshot {
    public static final int SECTION_EDGE = 16;
    public static final int BLOCK_COUNT = SECTION_EDGE * SECTION_EDGE * SECTION_EDGE;
    public static final int SOURCE_SUBDIVISION = 4;
    // The arrays never escape, including through the public copy accessors.
    private static final byte[] ZERO_BYTES = new byte[BLOCK_COUNT];
    private static final short[] ZERO_SHAPES = new short[BLOCK_COUNT];
    private static final long[] AIR_MASKS = new long[BLOCK_COUNT];
    private static final long[] SOLID_MASKS = new long[BLOCK_COUNT];
    static { Arrays.fill(SOLID_MASKS, -1L); }
    private static final VoxelSectionSnapshot EMPTY = new VoxelSectionSnapshot(
            AIR_MASKS, ZERO_BYTES, ZERO_BYTES, ZERO_SHAPES, true);

    private final long[] occupancyMasks;
    private final byte[] optical;
    private final byte[] chromaticIds;
    private final short[] shapeProxyIds;

    public VoxelSectionSnapshot(final long[] occupancyMasks, final byte[] optical) {
        this(occupancyMasks, optical, ZERO_BYTES, ZERO_SHAPES);
    }

    public VoxelSectionSnapshot(
            final long[] occupancyMasks,
            final byte[] optical,
            final byte[] chromaticIds
    ) {
        this(occupancyMasks, optical, chromaticIds, ZERO_SHAPES);
    }

    public VoxelSectionSnapshot(
            final long[] occupancyMasks,
            final byte[] optical,
            final byte[] chromaticIds,
            final short[] shapeProxyIds
    ) {
        this(occupancyMasks, optical, chromaticIds, shapeProxyIds, false);
    }

    /** Only the extractor calls this with freshly allocated, unaliased arrays. */
    static VoxelSectionSnapshot takeExtracted(long[] masks, byte[] optical, byte[] chromatic, short[] shapes) {
        return new VoxelSectionSnapshot(masks, optical, chromatic, shapes, true);
    }

    private VoxelSectionSnapshot(long[] occupancyMasks, byte[] optical, byte[] chromaticIds,
                                 short[] shapeProxyIds, boolean owned) {
        if (occupancyMasks == null || occupancyMasks.length != BLOCK_COUNT) {
            throw new IllegalArgumentException("Voxel section requires exactly 4096 occupancy masks");
        }
        if (optical == null || optical.length != BLOCK_COUNT) {
            throw new IllegalArgumentException("Voxel section requires exactly 4096 optical values");
        }
        if (chromaticIds == null || chromaticIds.length != BLOCK_COUNT) {
            throw new IllegalArgumentException("Voxel section requires exactly 4096 chromatic values");
        }
        if (shapeProxyIds == null || shapeProxyIds.length != BLOCK_COUNT) {
            throw new IllegalArgumentException("Voxel section requires exactly 4096 shape proxy IDs");
        }
        for (byte chromaticId : chromaticIds) {
            int id = Byte.toUnsignedInt(chromaticId);
            if (id > VoxelChromaticFilter.MAX_ID) {
                throw new IllegalArgumentException("Voxel section contains an invalid chromatic palette ID");
            }
        }
        this.occupancyMasks = Arrays.equals(occupancyMasks, AIR_MASKS) ? AIR_MASKS
                : Arrays.equals(occupancyMasks, SOLID_MASKS) ? SOLID_MASKS
                : owned ? occupancyMasks : occupancyMasks.clone();
        this.optical = Arrays.equals(optical, ZERO_BYTES) ? ZERO_BYTES : owned ? optical : optical.clone();
        this.chromaticIds = Arrays.equals(chromaticIds, ZERO_BYTES) ? ZERO_BYTES
                : owned ? chromaticIds : chromaticIds.clone();
        this.shapeProxyIds = Arrays.equals(shapeProxyIds, ZERO_SHAPES) ? ZERO_SHAPES
                : owned ? shapeProxyIds : shapeProxyIds.clone();
    }

    /** Shared immutable zero snapshot used by Sodium's no-mesh empty-section result. */
    public static VoxelSectionSnapshot empty() {
        return EMPTY;
    }

    public long occupancyMask(final int localIndex) {
        requireLocalIndex(localIndex);
        return this.occupancyMasks[localIndex];
    }

    public byte optical(final int localIndex) {
        requireLocalIndex(localIndex);
        return this.optical[localIndex];
    }

    public long[] occupancyMasks() {
        return Arrays.copyOf(this.occupancyMasks, this.occupancyMasks.length);
    }

    public byte[] opticalValues() {
        return Arrays.copyOf(this.optical, this.optical.length);
    }

    public byte chromaticId(final int localIndex) {
        requireLocalIndex(localIndex);
        return this.chromaticIds[localIndex];
    }

    public byte[] chromaticIds() {
        return Arrays.copyOf(this.chromaticIds, this.chromaticIds.length);
    }

    public short shapeProxyId(final int localIndex) {
        requireLocalIndex(localIndex);
        return this.shapeProxyIds[localIndex];
    }

    public short[] shapeProxyIds() {
        return Arrays.copyOf(this.shapeProxyIds, this.shapeProxyIds.length);
    }

    long occupancyMaskUnchecked(final int localIndex) {
        return this.occupancyMasks[localIndex];
    }

    byte opticalUnchecked(final int localIndex) {
        return this.optical[localIndex];
    }

    byte chromaticIdUnchecked(final int localIndex) {
        return this.chromaticIds[localIndex];
    }

    short shapeProxyIdUnchecked(final int localIndex) {
        return this.shapeProxyIds[localIndex];
    }

    private static void requireLocalIndex(final int localIndex) {
        if (localIndex < 0 || localIndex >= BLOCK_COUNT) {
            throw new IllegalArgumentException("localIndex is outside a 16^3 section");
        }
    }
}
