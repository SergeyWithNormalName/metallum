package com.metallum.client.metal.render;

import com.metallum.client.gi.source.GiDirectSourceLayout;

import java.nio.ByteBuffer;
import java.util.List;

/** Per-brick cached static-source table at fragment buffer 26; the legacy 256-byte uniforms stay unchanged. */
final class GodRayLocalPrototypeBatchAbi {
    static final int MAX_SOURCES =
            GiDirectSourceLayout.TOTAL_BRICKS * GiDirectSourceLayout.MAX_STATIC_SOURCES_PER_BRICK;
    static final int BRICK_BUCKET_COUNT = GiDirectSourceLayout.TOTAL_BRICKS;
    static final int BUFFER_SLOT = 26;
    static final int HEADER_BYTES = 64;
    static final int BUCKET_BYTES = Integer.BYTES
            + GiDirectSourceLayout.MAX_STATIC_SOURCES_PER_BRICK * Integer.BYTES;
    static final int SOURCE_BYTES = 48;
    static final int BUCKETS_OFFSET = HEADER_BYTES;
    static final int SOURCES_OFFSET = BUCKETS_OFFSET + BRICK_BUCKET_COUNT * BUCKET_BYTES;
    static final int PAYLOAD_BYTES = SOURCES_OFFSET + MAX_SOURCES * SOURCE_BYTES;
    static final int STRIDE_BYTES = align(PAYLOAD_BYTES, 256);
    private static final long CENTER_BLOCK_EMITTER = Long.MIN_VALUE;

    private GodRayLocalPrototypeBatchAbi() {
    }

    static void write(
            final ByteBuffer target,
            final GodRayLocalPrototypeSourceSelector.SourceBatchFrame sourceBatch,
            final double cameraBlockX,
            final double cameraBlockY,
            final double cameraBlockZ
    ) {
        if (target.capacity() < STRIDE_BYTES || sourceBatch == null
                || sourceBatch.sources().isEmpty() || sourceBatch.sources().size() > MAX_SOURCES) {
            throw new IllegalArgumentException("Local God-Ray source-table buffer or source count is invalid");
        }
        int cameraX = checkedBlock(cameraBlockX);
        int cameraY = checkedBlock(cameraBlockY);
        int cameraZ = checkedBlock(cameraBlockZ);
        ByteBuffer packet = target.duplicate().order(target.order());
        packet.clear();
        for (int offset = 0; offset < STRIDE_BYTES; offset += Integer.BYTES) {
            packet.putInt(offset, 0);
        }
        packet.position(0);
        packet.putInt(sourceBatch.sources().size());
        packet.putInt(BRICK_BUCKET_COUNT);
        packet.putLong(sourceBatch.grid().revision());
        for (int cascade = 0; cascade < GiDirectSourceLayout.CASCADE_COUNT; cascade++) {
            packet.putInt(Math.subtractExact(sourceBatch.grid().originBlock(cascade, 0), cameraX));
            packet.putInt(Math.subtractExact(sourceBatch.grid().originBlock(cascade, 1), cameraY));
            packet.putInt(Math.subtractExact(sourceBatch.grid().originBlock(cascade, 2), cameraZ));
            packet.putInt(GiDirectSourceLayout.cellSizeBlocks(cascade));
        }
        if (packet.position() != HEADER_BYTES) {
            throw new IllegalStateException("Local God-Ray source-table header ABI layout mismatch");
        }

        packet.position(BUCKETS_OFFSET);
        for (int brick = 0; brick < BRICK_BUCKET_COUNT; brick++) {
            int sourceCount = sourceBatch.grid().sourceCountForBrick(brick);
            if (sourceCount > GiDirectSourceLayout.MAX_STATIC_SOURCES_PER_BRICK) {
                throw new IllegalArgumentException("Local God-Ray brick exceeded the 16-source cap");
            }
            packet.putInt(sourceCount);
            for (int slot = 0; slot < sourceCount; slot++) {
                packet.putInt(sourceBatch.grid().sourceIndexForBrickSlot(brick, slot));
            }
            for (int pad = sourceCount; pad < GiDirectSourceLayout.MAX_STATIC_SOURCES_PER_BRICK; pad++) {
                packet.putInt(0);
            }
        }
        if (packet.position() != SOURCES_OFFSET) {
            throw new IllegalStateException("Local God-Ray source-table bucket ABI layout mismatch");
        }

        packet.position(SOURCES_OFFSET);
        List<GodRayLocalPrototypeSourceSelector.SourceRecord> sources = sourceBatch.sources();
        for (GodRayLocalPrototypeSourceSelector.SourceRecord source : sources) {
            packet.putFloat(relativeFloat(source.x() - cameraX));
            packet.putFloat(relativeFloat(source.y() - cameraY));
            packet.putFloat(relativeFloat(source.z() - cameraZ));
            packet.putFloat(source.radius());
            packet.putFloat(source.red()).putFloat(source.green()).putFloat(source.blue())
                    .putFloat(source.intensity());
            long generationAndEmitter = source.generation()
                    | (source.emitsFromCenterBlock() ? CENTER_BLOCK_EMITTER : 0L);
            packet.putLong(source.stableId()).putLong(generationAndEmitter);
        }
        if (packet.position() != SOURCES_OFFSET + sources.size() * SOURCE_BYTES) {
            throw new IllegalStateException("Local God-Ray source pool ABI layout mismatch");
        }
    }

    private static int checkedBlock(final double value) {
        double floor = Math.floor(value);
        if (!Double.isFinite(floor) || floor < Integer.MIN_VALUE || floor > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Local God-Ray camera block is not int-representable");
        }
        return (int) floor;
    }

    private static float relativeFloat(final double value) {
        if (!Double.isFinite(value) || value < -Float.MAX_VALUE || value > Float.MAX_VALUE) {
            throw new IllegalArgumentException("Local God-Ray source position is not float-representable");
        }
        return (float) value;
    }

    private static int align(final int value, final int alignment) {
        return Math.addExact(value, alignment - 1) & -alignment;
    }
}
