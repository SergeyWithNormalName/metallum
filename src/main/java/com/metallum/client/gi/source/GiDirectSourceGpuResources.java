package com.metallum.client.gi.source;

import com.metallum.client.gi.semantic.GiSemanticDirectFieldView;
import com.metallum.client.lighting.AdvancedLight;
import com.metallum.client.lighting.AdvancedLightRegistry;
import com.metallum.client.lighting.LightWorldToken;
import com.metallum.client.metal.render.bridge.MetalNativeBridge;
import org.jspecify.annotations.Nullable;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/** Render-thread owner of the private, field-only G3 direct-irradiance resources. */
public final class GiDirectSourceGpuResources implements AutoCloseable {
    static final int MAX_PENDING_BATCHES = 3;
    public static final int ABI_VERSION = 4;
    public static final int LAYOUT_BYTES = 160;
    public static final int HEADER_BYTES = 160;
    public static final int BRICK_BYTES = 32;
    public static final int CELL_BYTES = GiSemanticDirectFieldView.CELL_BYTES;
    public static final int SOURCE_BYTES = 112;
    public static final int STATS_BYTES = 168;
    public static final int CAPTURE_DIRECT_BYTES = 49_152;
    public static final int CAPTURE_GEOMETRY_BYTES = 1_024;
    /** Benchmark-only, asynchronous C0 texel probe. It is native-disabled unless explicitly armed. */
    public static final int DEBUG_PROBE_ABI_VERSION = 2;
    public static final int DEBUG_PROBE_LAYOUT_BYTES = 64;
    public static final int DEBUG_PROBE_REQUEST_BYTES = 120;
    public static final int DEBUG_PROBE_RESULT_BYTES = 896;
    public static final int DEBUG_PROBE_MAX_SAMPLES = 7;
    public static final long JAVA_PERSISTENT_PACKET_BYTES = HEADER_BYTES
            + (long) GiDirectSourceLayout.MAX_DRAIN_PER_FRAME * BRICK_BYTES
            + (long) GiDirectSourceLayout.MAX_DRAIN_PER_FRAME
            * GiSemanticDirectFieldView.CELLS_PER_BRICK * CELL_BYTES
            + (long) GiDirectSourceLayout.MAX_DRAIN_PER_FRAME
            * GiDirectSourceLayout.MAX_STATIC_SOURCES_PER_BRICK * SOURCE_BYTES
            + STATS_BYTES;

    public static final int STATUS_OK = 1;
    public static final int STATUS_INVALID = -1;
    public static final int STATUS_BUSY = -2;
    public static final int STATUS_STALE = -3;
    public static final int STATUS_CAPTURE_CONSUMED = -4;
    public static final int STATUS_WRONG_THREAD = -5;
    public static final int STATUS_REJECTED = -6;

    /** Raw G3 geometry values emitted by {@code MetallumGiField.metal}; never treat UNKNOWN as air. */
    public static final int GEOMETRY_UNKNOWN = 0;
    public static final int GEOMETRY_EMPTY = 1;
    public static final int GEOMETRY_CONTENT = 2;
    public static final int GEOMETRY_FALLBACK = 3;

    private static final int RGBA16_FLOAT = 115;
    private static final int R8_UINT = 13;
    private static final ValueLayout.OfInt LE_INT = ValueLayout.JAVA_INT
            .withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfLong LE_LONG = ValueLayout.JAVA_LONG
            .withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfFloat LE_FLOAT = ValueLayout.JAVA_FLOAT
            .withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfByte BYTE = ValueLayout.JAVA_BYTE;

    public record PreparedBatch(
            MemorySegment header,
            MemorySegment bricks,
            MemorySegment cells,
            MemorySegment sources,
            int dirtyBrickCount,
            int sourceCount
    ) {
        public PreparedBatch {
            Objects.requireNonNull(header, "header");
            Objects.requireNonNull(bricks, "bricks");
            Objects.requireNonNull(cells, "cells");
            Objects.requireNonNull(sources, "sources");
            if (header.byteSize() != HEADER_BYTES || dirtyBrickCount <= 0
                    || dirtyBrickCount > GiDirectSourceLayout.MAX_DRAIN_PER_FRAME
                    || bricks.byteSize() != (long) dirtyBrickCount * BRICK_BYTES
                    || cells.byteSize() != (long) dirtyBrickCount
                    * GiDirectSourceLayout.BRICK_EDGE_CELLS
                    * GiDirectSourceLayout.BRICK_EDGE_CELLS
                    * GiDirectSourceLayout.BRICK_EDGE_CELLS * CELL_BYTES
                    || sourceCount < 0
                    || sourceCount > dirtyBrickCount
                    * GiDirectSourceLayout.MAX_STATIC_SOURCES_PER_BRICK
                    || sources.byteSize() != (long) sourceCount * SOURCE_BYTES) {
                throw new IllegalArgumentException("Invalid G3 direct-source batch slices");
            }
        }

        /**
         * Batch-local proof from the exact CPU packet consumed by direct_inject_v1.
         * Non-content cells exit after clearing their faces. Emission uses only the
         * cell payload, so a brick without lights or sky cannot trace any rays.
         */
        int geometryIndependentMask() {
            boolean environment = header.get(LE_FLOAT, 108L) != 0.0f
                    || header.get(LE_FLOAT, 140L) != 0.0f;
            int mask = 0;
            for (int i = 0; i < dirtyBrickCount; i++) {
                if ((!environment && bricks.get(LE_INT, (long) i * BRICK_BYTES + 20L) == 0)
                        || !hasContent(i)) {
                    mask |= 1 << i;
                }
            }
            return mask;
        }

        /**
         * Conservative footprint of the geometry reads in MetallumGiField.metal.
         * C0 has unit cells and no fine topology traversal. Sky and sun never step
         * against their direction. A point-light supercover stays between the
         * receiving face and its endpoint, including both cells at a boundary.
         * Overestimate by a cell around each endpoint for ties and the face bias.
         */
        long nearGeometryReads(int index, int brickId) {
            int x = brickId & 3, y = (brickId >>> 2) & 3, z = brickId >>> 4;
            long mask = 1L << brickId;
            if (header.get(LE_FLOAT, 140L) != 0.0f) mask |= box(x, x, y, 3, z, z);
            if (header.get(LE_FLOAT, 108L) != 0.0f) {
                float dx = header.get(LE_FLOAT, 96L);
                float dy = header.get(LE_FLOAT, 100L);
                float dz = header.get(LE_FLOAT, 104L);
                if (!Float.isFinite(dx) || !Float.isFinite(dy) || !Float.isFinite(dz)) return -1L;
                mask |= box(dx < 0 ? 0 : x, dx > 0 ? 3 : x,
                        dy < 0 ? 0 : y, dy > 0 ? 3 : y, dz < 0 ? 0 : z, dz > 0 ? 3 : z);
            }
            int first = bricks.get(LE_INT, (long) index * BRICK_BYTES + 16);
            int count = bricks.get(LE_INT, (long) index * BRICK_BYTES + 20);
            if (first < 0 || count < 0 || first > sourceCount - count) return -1L;
            for (int i = first; i < first + count; i++) {
                long offset = (long) i * SOURCE_BYTES;
                float sx = sources.get(LE_FLOAT, offset);
                float sy = sources.get(LE_FLOAT, offset + 4);
                float sz = sources.get(LE_FLOAT, offset + 8);
                if (!Float.isFinite(sx) || !Float.isFinite(sy) || !Float.isFinite(sz)) return -1L;
                // The shader rejects exterior endpoints before reading geometry.
                if (sx < 0 || sx >= 32 || sy < 0 || sy >= 32 || sz < 0 || sz >= 32) continue;
                mask |= box(lower(x, sx), upper(x, sx), lower(y, sy), upper(y, sy),
                        lower(z, sz), upper(z, sz));
            }
            return mask;
        }

        private static int lower(int brick, float cell) {
            return Math.min(brick, Math.max(0, ((int) cell - 1) >> 3));
        }

        private static int upper(int brick, float cell) {
            return Math.max(brick, Math.min(3, ((int) cell + 1) >> 3));
        }

        // Four bits per row, four rows per plane. Bounds are inclusive.
        static long box(int x0, int x1, int y0, int y1, int z0, int z1) {
            int row = (2 << x1) - (1 << x0);
            int plane = (row * 0x1111) & ((1 << (4 * (y1 + 1))) - (1 << (4 * y0)));
            return (plane * 0x0001_0001_0001_0001L) & (-1L << (16 * z0)) & (-1L >>> (16 * (3 - z1)));
        }

        private boolean hasContent(final int batchIndex) {
            long base = (long) batchIndex * GiSemanticDirectFieldView.CELLS_PER_BRICK * CELL_BYTES;
            for (int cell = 0; cell < GiSemanticDirectFieldView.CELLS_PER_BRICK; cell++) {
                if (cells.get(BYTE, base + (long) cell * CELL_BYTES + 8L) == GEOMETRY_CONTENT) return true;
            }
            return false;
        }
    }

    public record Stats(
            boolean ready,
            boolean buildInFlight,
            long worldGeneration,
            long clipmapGeneration,
            long paletteGeneration,
            long contentGeneration,
            long staticSourceEpoch,
            long environmentEpoch,
            long persistentBytes,
            long stagingBytes,
            long readbackBytes,
            long batches,
            long dirtyBricks,
            long geometryApplyDispatches,
            long directInjectDispatches,
            long staleRejects,
            long busyRejects,
            long rejectedCount,
            long zeroStaticSourceBatches,
            long fullVolumeRebuilds,
            int nearOriginX,
            int nearOriginY,
            int nearOriginZ
    ) {
        public long accountedBytes() {
            return Math.addExact(persistentBytes, Math.addExact(stagingBytes, readbackBytes));
        }
    }

    /** Six consecutive direct-RGB atlas planes ordered -X,+X,-Y,+Y,-Z,+Z; alpha is unused. */
    public record Capture(short[] directRgbaFloat16, byte[] geometryState) {
        public Capture {
            directRgbaFloat16 = directRgbaFloat16.clone();
            geometryState = geometryState.clone();
        }
    }

    public record DebugProbeSample(
            int worldX,
            int worldY,
            int worldZ,
            int localX,
            int localY,
            int localZ,
            float[] directFaceRgb,
            int geometryState,
            int flags
    ) {
        public DebugProbeSample {
            directFaceRgb = directFaceRgb.clone();
            if (directFaceRgb.length != 18) {
                throw new IllegalArgumentException("G3 debug sample must contain six RGB faces");
            }
        }

        @Override public float[] directFaceRgb() { return directFaceRgb.clone(); }

        public float[] strongestFaceRgb() {
            int strongestFace = 0;
            float strongestEnergy = -1.0F;
            for (int face = 0; face < 6; face++) {
                float energy = directFaceRgb[face * 3] + directFaceRgb[face * 3 + 1]
                        + directFaceRgb[face * 3 + 2];
                if (energy > strongestEnergy) {
                    strongestEnergy = energy;
                    strongestFace = face;
                }
            }
            return new float[] { directFaceRgb[strongestFace * 3],
                    directFaceRgb[strongestFace * 3 + 1], directFaceRgb[strongestFace * 3 + 2] };
        }

        public boolean hasRedDominantFace() {
            for (int face = 0; face < 6; face++) {
                float red = directFaceRgb[face * 3];
                if (red > 0.0F && red > directFaceRgb[face * 3 + 1]
                        && red > directFaceRgb[face * 3 + 2]) return true;
            }
            return false;
        }

        public boolean directFacesAreFinite() {
            for (float channel : directFaceRgb) if (!Float.isFinite(channel)) return false;
            return true;
        }

        public boolean directFacesAreZero() {
            for (float channel : directFaceRgb) if (channel != 0.0F) return false;
            return true;
        }

        public String directFacesSummary() {
            String[] names = { "-X", "+X", "-Y", "+Y", "-Z", "+Z" };
            StringBuilder out = new StringBuilder(192).append('[');
            for (int face = 0; face < names.length; face++) {
                if (face != 0) out.append(';');
                out.append(names[face]).append(':').append(directFaceRgb[face * 3]).append(',')
                        .append(directFaceRgb[face * 3 + 1]).append(',')
                        .append(directFaceRgb[face * 3 + 2]);
            }
            return out.append(']').toString();
        }
    }

    public record DebugProbeCapture(
            long worldGeneration,
            long clipmapGeneration,
            long paletteGeneration,
            long contentGeneration,
            long staticSourceEpoch,
            long environmentEpoch,
            int[] nearOrigin,
            int sampleValidMask,
            DebugProbeSample[] samples
    ) {
        public DebugProbeCapture {
            nearOrigin = nearOrigin.clone();
            samples = samples.clone();
        }
    }

    private final Thread ownerThread;
    private final Consumer<MemorySegment> deferredRelease;
    private final Arena arena;
    private final MemorySegment header;
    private final MemorySegment bricks;
    private final MemorySegment cells;
    private final MemorySegment sources;
    private final MemorySegment stats;
    private final MemorySegment debugProbeRequest;
    private final MemorySegment debugProbeResult;
    private int debugProbeLastStatus = STATUS_INVALID;
    private MemorySegment context;

    private GiDirectSourceGpuResources(
            final MemorySegment context,
            final Consumer<MemorySegment> deferredRelease,
            final Arena arena
    ) {
        this.ownerThread = Thread.currentThread();
        this.context = context;
        this.deferredRelease = deferredRelease;
        this.arena = arena;
        this.header = arena.allocate(HEADER_BYTES, Long.BYTES);
        this.bricks = arena.allocate(
                (long) GiDirectSourceLayout.MAX_DRAIN_PER_FRAME * BRICK_BYTES, Long.BYTES);
        this.cells = arena.allocate(
                (long) GiDirectSourceLayout.MAX_DRAIN_PER_FRAME
                        * GiSemanticDirectFieldView.CELLS_PER_BRICK * CELL_BYTES,
                Long.BYTES
        );
        this.sources = arena.allocate(
                (long) GiDirectSourceLayout.MAX_DRAIN_PER_FRAME
                        * GiDirectSourceLayout.MAX_STATIC_SOURCES_PER_BRICK * SOURCE_BYTES,
                Long.BYTES
        );
        this.stats = arena.allocate(STATS_BYTES, Long.BYTES);
        this.debugProbeRequest = arena.allocate(DEBUG_PROBE_REQUEST_BYTES, Long.BYTES);
        this.debugProbeResult = arena.allocate(DEBUG_PROBE_RESULT_BYTES, Long.BYTES);
    }

    public static void validateNativeAbi() {
        if (MetalNativeBridge.metallum_gi_direct_source_abi_version_v1() != ABI_VERSION) {
            throw new IllegalStateException("Native G3 direct-source ABI version mismatch");
        }
        int[] expected = {
                ABI_VERSION, LAYOUT_BYTES, HEADER_BYTES, BRICK_BYTES, CELL_BYTES, SOURCE_BYTES,
                STATS_BYTES, GiDirectSourceLayout.CASCADE_COUNT,
                GiDirectSourceLayout.CELLS_PER_AXIS, GiDirectSourceLayout.BRICK_EDGE_CELLS,
                GiDirectSourceLayout.MAX_DRAIN_PER_FRAME,
                GiDirectSourceLayout.MAX_STATIC_SOURCES_PER_BRICK,
                3, 1, 4, 8, RGBA16_FLOAT, R8_UINT,
                STATUS_STALE, STATUS_BUSY, STATUS_CAPTURE_CONSUMED, STATUS_WRONG_THREAD,
                STATUS_REJECTED, CAPTURE_DIRECT_BYTES, CAPTURE_GEOMETRY_BYTES
        };
        try (Arena probe = Arena.ofConfined()) {
            MemorySegment layout = probe.allocate(LAYOUT_BYTES, Long.BYTES);
            layout.fill((byte) 0x55);
            int status = MetalNativeBridge.metallum_gi_direct_source_layout_v1(
                    layout, layout.byteSize());
            if (status != STATUS_OK) {
                throw new IllegalStateException("Native G3 direct-source layout query failed: " + status);
            }
            for (int index = 0; index < expected.length; index++) {
                int actual = layout.get(LE_INT, (long) index * Integer.BYTES);
                if (actual != expected[index]) {
                    throw new IllegalStateException("Native G3 layout mismatch at word " + index
                            + ": expected " + expected[index] + ", got " + actual);
                }
            }
            for (int index = expected.length; index < LAYOUT_BYTES / Integer.BYTES; index++) {
                if (layout.get(LE_INT, (long) index * Integer.BYTES) != 0) {
                    throw new IllegalStateException("Native G3 reserved layout word is non-zero: " + index);
                }
            }
        }
    }

    private static void validateNativeDebugProbeAbi() {
        if (MetalNativeBridge.metallum_gi_direct_debug_probe_abi_version_v1()
                != DEBUG_PROBE_ABI_VERSION) {
            throw new IllegalStateException("Native G3 debug probe ABI version mismatch");
        }
        int[] expected = {
                DEBUG_PROBE_ABI_VERSION, DEBUG_PROBE_LAYOUT_BYTES,
                DEBUG_PROBE_REQUEST_BYTES, DEBUG_PROBE_RESULT_BYTES,
                DEBUG_PROBE_MAX_SAMPLES, STATUS_OK, STATUS_INVALID, STATUS_BUSY,
                STATUS_STALE, STATUS_WRONG_THREAD, STATUS_REJECTED,
                DEBUG_PROBE_MAX_SAMPLES * 7 * 256
        };
        try (Arena probe = Arena.ofConfined()) {
            MemorySegment layout = probe.allocate(DEBUG_PROBE_LAYOUT_BYTES, Long.BYTES);
            layout.fill((byte) 0x55);
            int status = MetalNativeBridge.metallum_gi_direct_debug_probe_layout_v1(
                    layout, layout.byteSize());
            if (status != STATUS_OK) {
                throw new IllegalStateException("Native G3 debug probe layout query failed: " + status);
            }
            for (int index = 0; index < expected.length; index++) {
                int actual = layout.get(LE_INT, (long) index * Integer.BYTES);
                if (actual != expected[index]) {
                    throw new IllegalStateException("Native G3 debug probe layout mismatch at word "
                            + index + ": expected " + expected[index] + ", got " + actual);
                }
            }
            for (int index = expected.length; index < DEBUG_PROBE_LAYOUT_BYTES / Integer.BYTES;
                    index++) {
                if (layout.get(LE_INT, (long) index * Integer.BYTES) != 0) {
                    throw new IllegalStateException(
                            "Native G3 debug probe reserved layout word is non-zero: " + index);
                }
            }
        }
    }

    public static @Nullable GiDirectSourceGpuResources create(
            final MemorySegment device,
            final MemorySegment commandQueue,
            final long worldGeneration,
            final Consumer<MemorySegment> deferredRelease
    ) {
        Objects.requireNonNull(deferredRelease, "deferredRelease");
        if (worldGeneration <= 0L || MetalNativeBridge.isNullHandle(device)
                || MetalNativeBridge.isNullHandle(commandQueue)) {
            return null;
        }
        validateNativeAbi();
        validateNativeDebugProbeAbi();
        MemorySegment context = MetalNativeBridge.metallum_gi_direct_source_create_context_v1(
                device, commandQueue, worldGeneration);
        if (MetalNativeBridge.isNullHandle(context)) {
            return null;
        }
        Arena arena = Arena.ofConfined();
        try {
            return new GiDirectSourceGpuResources(context, deferredRelease, arena);
        } catch (RuntimeException failure) {
            arena.close();
            MetalNativeBridge.metallum_gi_direct_source_release_context_v1(context);
            throw failure;
        }
    }

    public PreparedBatch prepare(
            final GiDirectSourceEpoch epoch,
            final GiSemanticDirectFieldView field,
            final GiEnvironmentSource environment,
            final AdvancedLightRegistry registry,
            final int[] dirtyBricks,
            final int dirtyBrickCount,
            final AdvancedLight[] sourceScratch
    ) {
        return prepare(
                epoch, field, environment, registry, null,
                dirtyBricks, dirtyBrickCount, sourceScratch
        );
    }

    /** G6 overload merging an exact dynamic publication into the existing fixed source packet. */
    public PreparedBatch prepare(
            final GiDirectSourceEpoch epoch,
            final GiSemanticDirectFieldView field,
            final GiEnvironmentSource environment,
            final AdvancedLightRegistry registry,
            final @Nullable GiDynamicSourceSnapshot dynamicSources,
            final int[] dirtyBricks,
            final int dirtyBrickCount,
            final AdvancedLight[] sourceScratch
    ) {
        assertUsable();
        Objects.requireNonNull(epoch, "epoch");
        Objects.requireNonNull(field, "field");
        Objects.requireNonNull(environment, "environment");
        Objects.requireNonNull(registry, "registry");
        Objects.requireNonNull(dirtyBricks, "dirtyBricks");
        Objects.requireNonNull(sourceScratch, "sourceScratch");
        if (dirtyBrickCount <= 0 || dirtyBrickCount > GiDirectSourceLayout.MAX_DRAIN_PER_FRAME
                || dirtyBrickCount > dirtyBricks.length
                || sourceScratch.length < GiDirectSourceLayout.MAX_STATIC_SOURCES_PER_BRICK) {
            throw new IllegalArgumentException("G3 direct-source preparation exceeds fixed bounds");
        }
        if (!field.world().dimensionId().equals(epoch.staticLightWorld().dimensionId())
                || field.world().worldGeneration() != epoch.g2WorldGeneration()
                || field.world().resourceEpoch() != epoch.g2ResourceEpoch()
                || field.world().materialEpoch() != epoch.g2MaterialEpoch()
                || field.clipmapGeneration() != epoch.g2ClipmapGeneration()
                || field.paletteGeneration() != epoch.g2PaletteGeneration()
                || field.contentGeneration() != epoch.g2ContentGeneration()
                || environment.epoch() != epoch.environmentEpoch()) {
            throw new IllegalArgumentException("G3 source inputs do not match their epoch");
        }
        if (dynamicSources != null
                && !dynamicSources.epoch().world().equals(epoch.staticLightWorld())) {
            throw new IllegalArgumentException(
                    "G6 dynamic-source publication does not match the G3 world"
            );
        }

        this.header.fill((byte) 0);
        this.header.set(LE_INT, 0L, ABI_VERSION);
        this.header.set(LE_INT, 4L, HEADER_BYTES);
        this.header.set(LE_LONG, 8L, epoch.g2WorldGeneration());
        this.header.set(LE_LONG, 16L, epoch.g2ClipmapGeneration());
        this.header.set(LE_LONG, 24L, epoch.g2PaletteGeneration());
        this.header.set(LE_LONG, 32L, epoch.g2ContentGeneration());
        this.header.set(LE_LONG, 40L, epoch.staticLightRegistryEpoch());
        this.header.set(LE_LONG, 48L, epoch.environmentEpoch());
        for (int index = 0; index < 9; index++) {
            this.header.set(LE_INT, 56L + (long) index * Integer.BYTES,
                    field.originComponent(index));
        }
        float sunEnabled = environment.directionalRed() + environment.directionalGreen()
                + environment.directionalBlue() > 0.0F ? 1.0F : 0.0F;
        putFloat4(this.header, 96L, environment.toLightX(), environment.toLightY(),
                environment.toLightZ(), sunEnabled);
        putFloat4(this.header, 112L, environment.directionalRed(),
                environment.directionalGreen(), environment.directionalBlue(), sunEnabled);
        float skyEnabled = environment.skyRed() + environment.skyGreen()
                + environment.skyBlue() > 0.0F ? 1.0F : 0.0F;
        putFloat4(this.header, 128L, environment.skyRed(), environment.skyGreen(),
                environment.skyBlue(), skyEnabled);
        this.header.set(LE_INT, 144L, dirtyBrickCount);

        int totalSources = 0;
        for (int batchIndex = 0; batchIndex < dirtyBrickCount; batchIndex++) {
            int brickId = dirtyBricks[batchIndex];
            GiDirectSourceLayout.validateBrickId(brickId);
            int cascade = GiDirectSourceLayout.cascadeForBrickId(brickId);
            int brickX = GiDirectSourceLayout.brickX(brickId);
            int brickY = GiDirectSourceLayout.brickY(brickId);
            int brickZ = GiDirectSourceLayout.brickZ(brickId);
            int originIndex = cascade * 3;
            int originX = field.originComponent(originIndex);
            int originY = field.originComponent(originIndex + 1);
            int originZ = field.originComponent(originIndex + 2);
            int minX = GiDirectSourceLayout.brickMinWorldBlock(cascade, originX, brickX);
            int minY = GiDirectSourceLayout.brickMinWorldBlock(cascade, originY, brickY);
            int minZ = GiDirectSourceLayout.brickMinWorldBlock(cascade, originZ, brickZ);
            int span = GiDirectSourceLayout.BRICK_EDGE_CELLS
                    * GiDirectSourceLayout.cellSizeBlocks(cascade);
            int selected = registry.copyStaticSourcesForGi(
                    epoch.staticLightWorld(),
                    minX, minY, minZ, (double) minX + span, (double) minY + span,
                    (double) minZ + span,
                    sourceScratch, 0, GiDirectSourceLayout.MAX_STATIC_SOURCES_PER_BRICK
            );
            selected = mergeDynamicSourcesForBrick(
                    dynamicSources,
                    minX, minY, minZ,
                    (double) minX + span, (double) minY + span, (double) minZ + span,
                    sourceScratch, selected
            );

            long brickOffset = (long) batchIndex * BRICK_BYTES;
            this.bricks.asSlice(brickOffset, BRICK_BYTES).fill((byte) 0);
            this.bricks.set(LE_INT, brickOffset, cascade);
            this.bricks.set(LE_INT, brickOffset + 4L, brickX);
            this.bricks.set(LE_INT, brickOffset + 8L, brickY);
            this.bricks.set(LE_INT, brickOffset + 12L, brickZ);
            this.bricks.set(LE_INT, brickOffset + 16L, totalSources);
            this.bricks.set(LE_INT, brickOffset + 20L, selected);
            long stamp = field.brickContentStamp(brickId);
            if (stamp <= 0L) {
                throw new IllegalStateException("G3 dirty brick has no accepted content stamp");
            }
            this.bricks.set(LE_LONG, brickOffset + 24L, stamp);
            field.copyBrick(
                    brickId,
                    this.cells,
                    (long) batchIndex * GiSemanticDirectFieldView.CELLS_PER_BRICK * CELL_BYTES,
                    CELL_BYTES
            );

            for (int sourceIndex = 0; sourceIndex < selected; sourceIndex++) {
                AdvancedLight source = sourceScratch[sourceIndex];
                long sourceOffset = (long) totalSources * SOURCE_BYTES;
                putFloat4(this.sources, sourceOffset,
                        (float) (source.x() - originX),
                        (float) (source.y() - originY),
                        (float) (source.z() - originZ),
                        source.radius());
                putFloat4(this.sources, sourceOffset + 16L,
                        source.red(), source.green(), source.blue(), source.intensity());
                field.copyFineSourceCell(cascade, (int) Math.floor(source.x()),
                        (int) Math.floor(source.y()), (int) Math.floor(source.z()), this.sources, sourceOffset + 32L);
                totalSources++;
            }
        }
        this.header.set(LE_INT, 148L, totalSources);
        return new PreparedBatch(
                this.header,
                this.bricks.asSlice(0L, (long) dirtyBrickCount * BRICK_BYTES),
                this.cells.asSlice(0L, (long) dirtyBrickCount
                        * GiSemanticDirectFieldView.CELLS_PER_BRICK * CELL_BYTES),
                this.sources.asSlice(0L, (long) totalSources * SOURCE_BYTES),
                dirtyBrickCount,
                totalSources
        );
    }

    /**
     * Allocation-free camera-independent merge shared by live preparation and focused CPU tests.
     * The destination prefix remains globally ordered and deduplicated by stable source ID.
     */
    static int mergeDynamicSourcesForBrick(
            final @Nullable GiDynamicSourceSnapshot dynamicSources,
            final double minX,
            final double minY,
            final double minZ,
            final double maxX,
            final double maxY,
            final double maxZ,
            final AdvancedLight[] destination,
            final int staticSourceCount
    ) {
        if (!Double.isFinite(minX) || !Double.isFinite(minY) || !Double.isFinite(minZ)
                || !Double.isFinite(maxX) || !Double.isFinite(maxY)
                || !Double.isFinite(maxZ) || minX > maxX || minY > maxY || minZ > maxZ) {
            throw new IllegalArgumentException("G6 dynamic-source brick bounds are invalid");
        }
        if (destination == null || staticSourceCount < 0
                || staticSourceCount > GiDirectSourceLayout.MAX_STATIC_SOURCES_PER_BRICK
                || destination.length < GiDirectSourceLayout.MAX_STATIC_SOURCES_PER_BRICK) {
            throw new IllegalArgumentException("G6 dynamic-source destination is invalid");
        }
        int selected = 0;
        for (int index = 0; index < staticSourceCount; index++) {
            selected = offerSourceTopK(destination, selected, destination[index]);
        }
        if (dynamicSources == null) {
            return selected;
        }
        List<AdvancedLight> sources = dynamicSources.sources();
        for (int index = 0; index < sources.size(); index++) {
            AdvancedLight source = sources.get(index);
            if (intersectsSphere(source, minX, minY, minZ, maxX, maxY, maxZ)) {
                selected = offerSourceTopK(destination, selected, source);
            }
        }
        return selected;
    }

    private static int offerSourceTopK(
            final AdvancedLight[] destination,
            int selected,
            final AdvancedLight source
    ) {
        Objects.requireNonNull(source, "source");
        for (int index = 0; index < selected; index++) {
            if (destination[index].stableId() != source.stableId()) {
                continue;
            }
            if (AdvancedLight.PRIORITY_ORDER.compare(source, destination[index]) >= 0) {
                return selected;
            }
            int copyCount = selected - index - 1;
            if (copyCount > 0) {
                System.arraycopy(destination, index + 1, destination, index, copyCount);
            }
            destination[--selected] = null;
            break;
        }

        int insertion = 0;
        while (insertion < selected
                && AdvancedLight.PRIORITY_ORDER.compare(destination[insertion], source) <= 0) {
            insertion++;
        }
        int capacity = GiDirectSourceLayout.MAX_STATIC_SOURCES_PER_BRICK;
        if (insertion >= capacity) {
            return selected;
        }
        int nextCount = Math.min(capacity, selected + 1);
        int copyCount = nextCount - insertion - 1;
        if (copyCount > 0) {
            System.arraycopy(
                    destination, insertion,
                    destination, insertion + 1,
                    copyCount
            );
        }
        destination[insertion] = source;
        return nextCount;
    }

    static boolean intersectsSphere(
            final AdvancedLight source,
            final double minX,
            final double minY,
            final double minZ,
            final double maxX,
            final double maxY,
            final double maxZ
    ) {
        double dx = Math.max(minX, Math.min(maxX, source.x())) - source.x();
        double dy = Math.max(minY, Math.min(maxY, source.y())) - source.y();
        double dz = Math.max(minZ, Math.min(maxZ, source.z())) - source.z();
        return dx * dx + dy * dy + dz * dz
                <= (double) source.radius() * source.radius();
    }

    public int encode(
            final MemorySegment commandBuffer,
            final MemorySegment fence,
            final PreparedBatch batch
    ) {
        assertUsable();
        Objects.requireNonNull(batch, "batch");
        return MetalNativeBridge.metallum_gi_direct_source_encode_dirty_v1(
                this.context, commandBuffer, fence,
                batch.header(), batch.bricks(), batch.cells(), batch.sources());
    }

    /**
     * Allocation-free zero-dirty epoch adoption. Native validates that the ready field has the
     * exact same structural origins and environment payload before changing metadata only.
     */
    public int relabelMetadataOnly(
            final GiDirectSourceEpoch epoch,
            final GiEnvironmentSource environment,
            final int[] origins
    ) {
        assertUsable();
        Objects.requireNonNull(epoch, "epoch");
        Objects.requireNonNull(environment, "environment");
        Objects.requireNonNull(origins, "origins");
        if (origins.length != 9 || environment.epoch() != epoch.environmentEpoch()) {
            throw new IllegalArgumentException("G3 metadata-only relabel inputs do not match");
        }

        this.header.fill((byte) 0);
        this.header.set(LE_INT, 0L, ABI_VERSION);
        this.header.set(LE_INT, 4L, HEADER_BYTES);
        this.header.set(LE_LONG, 8L, epoch.g2WorldGeneration());
        this.header.set(LE_LONG, 16L, epoch.g2ClipmapGeneration());
        this.header.set(LE_LONG, 24L, epoch.g2PaletteGeneration());
        this.header.set(LE_LONG, 32L, epoch.g2ContentGeneration());
        this.header.set(LE_LONG, 40L, epoch.staticLightRegistryEpoch());
        this.header.set(LE_LONG, 48L, epoch.environmentEpoch());
        for (int index = 0; index < origins.length; index++) {
            this.header.set(LE_INT, 56L + (long) index * Integer.BYTES, origins[index]);
        }
        float sunEnabled = environment.directionalRed() + environment.directionalGreen()
                + environment.directionalBlue() > 0.0F ? 1.0F : 0.0F;
        putFloat4(this.header, 96L, environment.toLightX(), environment.toLightY(),
                environment.toLightZ(), sunEnabled);
        putFloat4(this.header, 112L, environment.directionalRed(),
                environment.directionalGreen(), environment.directionalBlue(), sunEnabled);
        float skyEnabled = environment.skyRed() + environment.skyGreen()
                + environment.skyBlue() > 0.0F ? 1.0F : 0.0F;
        putFloat4(this.header, 128L, environment.skyRed(), environment.skyGreen(),
                environment.skyBlue(), skyEnabled);
        return MetalNativeBridge.metallum_gi_direct_source_relabel_v1(
                this.context, this.header
        );
    }

    public int reset(final GiDirectSourceEpoch epoch) {
        assertUsable();
        Objects.requireNonNull(epoch, "epoch");
        return MetalNativeBridge.metallum_gi_direct_source_reset_v1(
                this.context,
                epoch.g2WorldGeneration(), epoch.g2ClipmapGeneration(),
                epoch.g2PaletteGeneration(), epoch.g2ContentGeneration(),
                epoch.staticLightRegistryEpoch(), epoch.environmentEpoch()
        );
    }

    public boolean awaitReady(final long timeoutMillis) {
        assertUsable();
        if (timeoutMillis <= 0L) {
            throw new IllegalArgumentException("G3 await timeout must be positive");
        }
        return MetalNativeBridge.metallum_gi_direct_source_await_ready_v1(
                this.context, timeoutMillis) == STATUS_OK;
    }

    /**
     * Allocation-free poll for a bounded group of native-accepted asynchronous batches. The completion handler
     * serializes these counters with {@code buildInFlight}, so OK proves that native published
     * {@code ready=true}; REJECTED means the accepted command buffer completed unsuccessfully.
     */
    int pollAcceptedBatchCompletion(
            final GiDirectSourceEpoch acceptedEpoch,
            final long batchesBaseline,
            final long rejectedBaseline, final int count
    ) {
        assertUsable();
        Objects.requireNonNull(acceptedEpoch, "acceptedEpoch");
        queryStatsPacket();
        if (this.stats.get(LE_INT, 4L) == 1) return STATUS_BUSY;
        return completedGroupStatus(count, batchesBaseline, rejectedBaseline,
                this.stats.get(LE_LONG, 80L), this.stats.get(LE_LONG, 128L), queriedFieldMatches(acceptedEpoch));
    }

    static int completedGroupStatus(int count, long batchesBaseline, long rejectedBaseline,
                                    long batches, long rejected, boolean currentReady) {
        if (count < 1 || count > MAX_PENDING_BATCHES || batchesBaseline < 0L || rejectedBaseline < 0L
                || batches < batchesBaseline || rejected < rejectedBaseline) return STATUS_INVALID;
        long succeeded = batches - batchesBaseline;
        if (succeeded == count - 1L && rejected - rejectedBaseline == 1L) return STATUS_REJECTED;
        if (succeeded == count && rejected == rejectedBaseline && currentReady) return STATUS_OK;
        return STATUS_INVALID;
    }

    /** Captures both counters before encode and tests the ready field in the same snapshot. */
    boolean captureCompletionBaselines(final long[] destination, final GiDirectSourceEpoch epoch) {
        assertUsable();
        Objects.requireNonNull(destination, "destination");
        if (destination.length < 2) {
            throw new IllegalArgumentException("G3 completion baseline destination is too small");
        }
        queryStatsPacket();
        if (this.stats.get(LE_INT, 4L) != 0) {
            throw new IllegalStateException("G3 completion baseline captured during a build");
        }
        destination[0] = this.stats.get(LE_LONG, 80L);
        destination[1] = this.stats.get(LE_LONG, 128L);
        return queriedFieldMatches(epoch);
    }

    public Stats stats() {
        assertUsable();
        queryStatsPacket();
        return new Stats(
                this.stats.get(LE_INT, 0L) == 1,
                this.stats.get(LE_INT, 4L) == 1,
                this.stats.get(LE_LONG, 8L), this.stats.get(LE_LONG, 16L),
                this.stats.get(LE_LONG, 24L), this.stats.get(LE_LONG, 32L),
                this.stats.get(LE_LONG, 40L), this.stats.get(LE_LONG, 48L),
                this.stats.get(LE_LONG, 56L), this.stats.get(LE_LONG, 64L),
                this.stats.get(LE_LONG, 72L), this.stats.get(LE_LONG, 80L),
                this.stats.get(LE_LONG, 88L), this.stats.get(LE_LONG, 96L),
                this.stats.get(LE_LONG, 104L), this.stats.get(LE_LONG, 112L),
                this.stats.get(LE_LONG, 120L), this.stats.get(LE_LONG, 128L),
                this.stats.get(LE_LONG, 136L), this.stats.get(LE_LONG, 144L),
                this.stats.get(LE_INT, 152L), this.stats.get(LE_INT, 156L),
                this.stats.get(LE_INT, 160L)
        );
    }

    /** Allocation-free readiness check used by the live G6 submit path. */
    boolean fieldMatches(final GiDirectSourceEpoch epoch) {
        assertUsable();
        Objects.requireNonNull(epoch, "epoch");
        queryStatsPacket();
        return queriedFieldMatches(epoch);
    }

    private boolean queriedFieldMatches(final GiDirectSourceEpoch epoch) {
        return this.stats.get(LE_INT, 0L) == 1
                && this.stats.get(LE_INT, 4L) == 0
                && this.stats.get(LE_LONG, 8L) == epoch.g2WorldGeneration()
                && this.stats.get(LE_LONG, 16L) == epoch.g2ClipmapGeneration()
                && this.stats.get(LE_LONG, 24L) == epoch.g2PaletteGeneration()
                && this.stats.get(LE_LONG, 32L) == epoch.g2ContentGeneration()
                && this.stats.get(LE_LONG, 40L) == epoch.staticLightRegistryEpoch()
                && this.stats.get(LE_LONG, 48L) == epoch.environmentEpoch();
    }

    private void queryStatsPacket() {
        this.stats.fill((byte) 0);
        int status = MetalNativeBridge.metallum_gi_direct_source_get_stats_v1(
                this.context, this.stats, this.stats.byteSize());
        if (status != STATUS_OK) {
            throw new IllegalStateException("Native G3 stats query failed: " + status);
        }
    }

    public int publishScheduler(final GiDirectDirtyQueue.Telemetry telemetry) {
        assertUsable();
        Objects.requireNonNull(telemetry, "telemetry");
        return MetalNativeBridge.metallum_gi_direct_source_publish_scheduler_v1(
                this.context,
                telemetry.queued(), telemetry.completed(), telemetry.discarded(),
                Math.addExact(telemetry.pending(), telemetry.inFlight()),
                telemetry.fullVolumeRebuilds()
        );
    }

    /** Allocation-free render-loop form; immutable snapshots remain available to diagnostics. */
    int publishScheduler(final GiDirectDirtyQueue queue) {
        assertUsable();
        Objects.requireNonNull(queue, "queue");
        return MetalNativeBridge.metallum_gi_direct_source_publish_scheduler_v1(
                this.context,
                queue.queuedCount(), queue.completedCount(), queue.discardedCount(),
                queue.ownedCount(), queue.fullVolumeRebuildCount()
        );
    }

    /** Opaque native owner passed only to the separately gated frozen G4 build. */
    MemorySegment transportContextHandle() {
        assertUsable();
        return this.context;
    }

    /** Test/debug-only raw slice; never used by the frame loop. */
    public @Nullable Capture captureSliceOnce(final int cascade, final int slice) {
        assertUsable();
        if (cascade < 0 || cascade >= GiDirectSourceLayout.CASCADE_COUNT
                || slice < 0 || slice >= GiDirectSourceLayout.CELLS_PER_AXIS) {
            throw new IllegalArgumentException("G3 capture slice is outside the field");
        }
        try (Arena captureArena = Arena.ofConfined()) {
            MemorySegment direct = captureArena.allocate(CAPTURE_DIRECT_BYTES, Long.BYTES);
            MemorySegment geometry = captureArena.allocate(CAPTURE_GEOMETRY_BYTES, Long.BYTES);
            int status = MetalNativeBridge.metallum_gi_direct_source_capture_slice_once_v1(
                    this.context, cascade, slice, direct, geometry);
            if (status != STATUS_OK) {
                return null;
            }
            short[] directArray = new short[CAPTURE_DIRECT_BYTES / Short.BYTES];
            byte[] geometryArray = new byte[CAPTURE_GEOMETRY_BYTES];
            MemorySegment.copy(direct, 0L, MemorySegment.ofArray(directArray), 0L,
                    CAPTURE_DIRECT_BYTES);
            MemorySegment.copy(geometry, 0L, MemorySegment.ofArray(geometryArray), 0L,
                    CAPTURE_GEOMETRY_BYTES);
            return new Capture(directArray, geometryArray);
        }
    }

    /**
     * Starts a benchmark-only C0 point capture.  The request is written into a preallocated
     * packet and native returns immediately after committing its blit command buffer.
     */
    public int beginDebugProbe(
            final int[] worldXs,
            final int[] worldYs,
            final int[] worldZs
    ) {
        assertUsable();
        Objects.requireNonNull(worldXs, "worldXs");
        Objects.requireNonNull(worldYs, "worldYs");
        Objects.requireNonNull(worldZs, "worldZs");
        int count = worldXs.length;
        if (count <= 0 || count > DEBUG_PROBE_MAX_SAMPLES
                || worldYs.length != count || worldZs.length != count) {
            throw new IllegalArgumentException("G3 debug probe sample arrays are invalid");
        }
        this.debugProbeRequest.fill((byte) 0);
        this.debugProbeRequest.set(LE_INT, 0L, DEBUG_PROBE_ABI_VERSION);
        this.debugProbeRequest.set(LE_INT, 4L, count);
        for (int index = 0; index < count; index++) {
            long offset = 8L + (long) index * 16L;
            this.debugProbeRequest.set(LE_INT, offset, worldXs[index]);
            this.debugProbeRequest.set(LE_INT, offset + 4L, worldYs[index]);
            this.debugProbeRequest.set(LE_INT, offset + 8L, worldZs[index]);
        }
        this.debugProbeLastStatus = MetalNativeBridge.metallum_gi_direct_begin_debug_probe_v1(
                this.context, this.debugProbeRequest
        );
        return this.debugProbeLastStatus;
    }

    /**
     * Non-blocking benchmark poll. {@code null} means the native blit is still pending or its
     * snapshot became stale; callers inspect {@link #debugProbeLastStatus()} for a bounded retry.
     */
    public @Nullable DebugProbeCapture pollDebugProbe() {
        assertUsable();
        this.debugProbeResult.fill((byte) 0);
        int status = MetalNativeBridge.metallum_gi_direct_poll_debug_probe_v1(
                this.context, this.debugProbeResult
        );
        this.debugProbeLastStatus = status;
        if (status != STATUS_OK) {
            return null;
        }
        if (this.debugProbeResult.get(LE_INT, 0L) != DEBUG_PROBE_ABI_VERSION) {
            throw new IllegalStateException("Native G3 debug probe returned the wrong ABI version");
        }
        int count = this.debugProbeResult.get(LE_INT, 4L);
        if (count <= 0 || count > DEBUG_PROBE_MAX_SAMPLES) {
            throw new IllegalStateException("Native G3 debug probe returned an invalid sample count");
        }
        DebugProbeSample[] samples = new DebugProbeSample[count];
        for (int index = 0; index < count; index++) {
            long offset = 128L + (long) index * 104L;
            float[] directFaceRgb = new float[18];
            for (int channel = 0; channel < directFaceRgb.length; channel++) {
                directFaceRgb[channel] = this.debugProbeResult.get(LE_FLOAT, offset + 24L
                        + (long) channel * Float.BYTES);
            }
            samples[index] = new DebugProbeSample(
                    this.debugProbeResult.get(LE_INT, offset),
                    this.debugProbeResult.get(LE_INT, offset + 4L),
                    this.debugProbeResult.get(LE_INT, offset + 8L),
                    this.debugProbeResult.get(LE_INT, offset + 12L),
                    this.debugProbeResult.get(LE_INT, offset + 16L),
                    this.debugProbeResult.get(LE_INT, offset + 20L),
                    directFaceRgb,
                    Byte.toUnsignedInt(this.debugProbeResult.get(BYTE, offset + 96L)),
                    this.debugProbeResult.get(LE_INT, offset + 100L)
            );
        }
        return new DebugProbeCapture(
                this.debugProbeResult.get(LE_LONG, 8L),
                this.debugProbeResult.get(LE_LONG, 16L),
                this.debugProbeResult.get(LE_LONG, 24L),
                this.debugProbeResult.get(LE_LONG, 32L),
                this.debugProbeResult.get(LE_LONG, 40L),
                this.debugProbeResult.get(LE_LONG, 48L),
                new int[] {
                        this.debugProbeResult.get(LE_INT, 56L),
                        this.debugProbeResult.get(LE_INT, 60L),
                        this.debugProbeResult.get(LE_INT, 64L)
                },
                this.debugProbeResult.get(LE_INT, 68L),
                samples
        );
    }

    public int debugProbeLastStatus() {
        assertUsable();
        return this.debugProbeLastStatus;
    }

    /** Coordinator-side identity rejection after the native snapshot completed. */
    void markDebugProbeStale() {
        assertUsable();
        this.debugProbeLastStatus = STATUS_STALE;
    }

    @Override
    public void close() {
        if (MetalNativeBridge.isNullHandle(this.context)) {
            return;
        }
        assertOwnerThread();
        MemorySegment stale = this.context;
        this.context = MemorySegment.NULL;
        this.deferredRelease.accept(stale);
        this.arena.close();
    }

    private static void putFloat4(
            final MemorySegment destination,
            final long offset,
            final float x, final float y, final float z, final float w
    ) {
        destination.set(LE_FLOAT, offset, x);
        destination.set(LE_FLOAT, offset + 4L, y);
        destination.set(LE_FLOAT, offset + 8L, z);
        destination.set(LE_FLOAT, offset + 12L, w);
    }

    private void assertUsable() {
        assertOwnerThread();
        if (MetalNativeBridge.isNullHandle(this.context)) {
            throw new IllegalStateException("G3 direct-source resources are closed");
        }
    }

    private void assertOwnerThread() {
        if (Thread.currentThread() != this.ownerThread) {
            throw new IllegalStateException("G3 direct-source resources are render-thread confined");
        }
    }
}
