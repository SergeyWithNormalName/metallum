package com.metallum.client.metal.render;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.chunk.status.ChunkStatus;

import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.util.Arrays;

/** Ice at the entry plane of the underwater shaft field, packed as one bit per world column. */
final class UnderwaterIceOcclusion {
    // The 26-block view march and up to 30 blocks of refracted light travel fit
    // inside this footprint even with the origin snapped to a chunk.
    static final int SIZE = 144;
    static final int WORD_COUNT = SIZE * SIZE / Integer.SIZE;
    private static final int CHUNK_SIZE = 16;
    private static final int RADIUS = 64;
    private static final long REFRESH_NANOS = 100_000_000L;

    private final int[] columns = new int[WORD_COUNT];
    private WeakReference<ClientLevel> level = new WeakReference<>(null);
    private int originX;
    private int originZ;
    private int surfaceBlockY;
    private long refreshedAt;
    private boolean hasIce;

    void refresh(ClientLevel currentLevel, double cameraX, double cameraZ, float surfaceY) {
        int x = Math.floorDiv((int) Math.floor(cameraX), CHUNK_SIZE) * CHUNK_SIZE - RADIUS;
        int z = Math.floorDiv((int) Math.floor(cameraZ), CHUNK_SIZE) * CHUNK_SIZE - RADIUS;
        int y = (int) Math.floor(surfaceY);
        long now = System.nanoTime();
        if (this.level.refersTo(currentLevel) && this.originX == x && this.originZ == z
                && this.surfaceBlockY == y && now - this.refreshedAt < REFRESH_NANOS) {
            return;
        }
        if (!this.level.refersTo(currentLevel)) this.level = new WeakReference<>(currentLevel);
        this.originX = x;
        this.originZ = z;
        this.surfaceBlockY = y;
        this.refreshedAt = now;
        Arrays.fill(this.columns, 0);
        this.hasIce = false;

        // The local water surface can be slightly below the first block of ice.
        // Include the neighboring layers for a stepped or partially submerged sheet.
        int bottom = Math.max(currentLevel.getMinY(), y - 1);
        int top = Math.min(currentLevel.getMaxY(), y + 1);
        for (int dz = 0; dz < SIZE; dz += CHUNK_SIZE) {
            for (int dx = 0; dx < SIZE; dx += CHUNK_SIZE) {
                var chunk = currentLevel.getChunkSource().getChunk(
                        (x + dx) >> 4, (z + dz) >> 4, ChunkStatus.FULL, false);
                if (chunk == null) continue;
                for (int layer = bottom; layer <= top; layer++) {
                    var section = chunk.getSection(chunk.getSectionIndex(layer));
                    if (!section.maybeHas(state -> state.is(BlockTags.ICE))) continue;
                    for (int localZ = 0; localZ < CHUNK_SIZE; localZ++) {
                        int row = (dz + localZ) * SIZE + dx;
                        for (int localX = 0; localX < CHUNK_SIZE; localX++) {
                            if (section.getBlockState(localX, layer & 15, localZ).is(BlockTags.ICE)) {
                                int column = row + localX;
                                this.columns[column >>> 5] |= 1 << (column & 31);
                                this.hasIce = true;
                            }
                        }
                    }
                }
            }
        }
    }

    void writeUniforms(ByteBuffer packet) {
        packet.putFloat(this.hasIce ? SIZE : 0).putFloat(this.originX).putFloat(this.originZ);
    }

    void writeColumns(ByteBuffer storage, int byteOffset) {
        if (!this.hasIce) return;
        for (int word = 0; word < WORD_COUNT; word++) {
            storage.putInt(byteOffset + word * Integer.BYTES, this.columns[word]);
        }
    }
}
