package com.metallum.client.benchmark;

import com.metallum.Metallum;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkDrawIndexedIndirectCommand;

/**
 * Render-thread census of CPU-authored Sodium commands at snapshot time.
 * Counts submitted indices, not surviving fragments. A cached sun map does not
 * submit static geometry on every frame, so keep its traffic separate.
 */
public final class TerrainBatchVolume {
    private static TerrainBatchVolume current;

    private final Counter world = new Counter();
    private final Counter shadows = new Counter();
    private int tileGroups;
    private int tileResolves;
    private int joinedTileGroups;
    private int terrainJoins;
    private long peakMappedEnd;
    private long largestMappedBuffer;
    private long secondaryBatches;

    static void begin() {
        current = new TerrainBatchVolume();
    }

    public static void record(long address, int bytes, boolean shadow) {
        TerrainBatchVolume sum = current;
        if (sum == null) return;
        (shadow ? sum.shadows : sum.world).record(address, bytes);
    }

    public static void recordTerrainJoin() {
        if (current != null) current.terrainJoins++;
    }

    public static void recordJoinedSnapshot(long address, int bytes, long end, long capacity, boolean secondary) {
        TerrainBatchVolume sum = current;
        if (sum == null) return;
        sum.world.record(address, bytes);
        sum.peakMappedEnd = Math.max(sum.peakMappedEnd, end);
        sum.largestMappedBuffer = Math.max(sum.largestMappedBuffer, capacity);
        if (secondary) sum.secondaryBatches++;
    }

    /** Distinguish real SOLID + CUTOUT tile reuse from a prewarmed but idle pipeline. */
    public static void recordTileLighting(int resolves, boolean joinedCutout) {
        TerrainBatchVolume sum = current;
        if (sum == null) return;
        sum.tileGroups++;
        sum.tileResolves += resolves;
        if (resolves == 1 && joinedCutout) sum.joinedTileGroups++;
    }

    static void endFrame() {
        TerrainBatchVolume sum = current;
        if (sum == null) return;
        sum.world.endFrame();
        sum.shadows.endFrame();
    }

    static void finish() {
        TerrainBatchVolume sum = current;
        current = null;
        if (sum == null) return;
        sum.world.report("world");
        sum.shadows.report("shadow");
        if (sum.terrainJoins != 0) {
            Metallum.LOGGER.info("METALLUM_TERRAIN_JOINS frames={} joined={}", sum.world.frames, sum.terrainJoins);
        }
        if (sum.largestMappedBuffer != 0) {
            Metallum.LOGGER.info("METALLUM_JOINED_SNAPSHOTS peak_end={} largest_buffer={} secondary_batches={}",
                    sum.peakMappedEnd, sum.largestMappedBuffer, sum.secondaryBatches);
        }
        if (sum.tileGroups != 0) {
            Metallum.LOGGER.info("METALLUM_TILE_LIGHTING_VOLUME frames={} groups={} resolves={} joined={}",
                    sum.world.frames, sum.tileGroups, sum.tileResolves, sum.joinedTileGroups);
        }
    }

    static final class Counter {
        long batches;
        long draws;
        long indices;
        long minimum = Long.MAX_VALUE;
        long maximum;
        int frames;
        private long frameIndices;

        void record(long address, int bytes) {
            int stride = VkDrawIndexedIndirectCommand.SIZEOF;
            if (address == MemoryUtil.NULL || bytes <= 0 || bytes % stride != 0) {
                throw new IllegalArgumentException("Invalid indexed indirect batch");
            }
            batches++;
            draws += bytes / stride;
            for (int offset = 0; offset < bytes; offset += stride) {
                long count = Integer.toUnsignedLong(MemoryUtil.memGetInt(
                        address + offset + VkDrawIndexedIndirectCommand.INDEXCOUNT));
                long instances = Integer.toUnsignedLong(MemoryUtil.memGetInt(
                        address + offset + VkDrawIndexedIndirectCommand.INSTANCECOUNT));
                frameIndices += count * instances;
            }
        }

        void endFrame() {
            frames++;
            indices += frameIndices;
            minimum = Math.min(minimum, frameIndices);
            maximum = Math.max(maximum, frameIndices);
            frameIndices = 0;
        }

        void report(String pass) {
            if (batches == 0) return;
            Metallum.LOGGER.info("METALLUM_TERRAIN_VOLUME pass={} frames={} batches={} draws={} indices={} min={} max={}",
                    pass, frames, batches, draws, indices, minimum, maximum);
        }
    }
}
