package com.metallum.client.metal.render;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;
import java.util.Objects;

/** Synchronous X-row scatter from the immutable mirror payload into cleared level storage. */
final class DynamicShapeProxyPacking {
    private static final ValueLayout.OfShort LE_SHORT = ValueLayout.JAVA_SHORT
            .withOrder(ByteOrder.LITTLE_ENDIAN);

    private DynamicShapeProxyPacking() {
    }

    /**
     * The caller clears the complete level once, and visits non-overlapping accepted brick
     * destinations. Copying zero IDs then matches the old skip-zero scalar scatter exactly.
     * The source is read synchronously and no foreign segment is retained here.
     */
    static void copyBrick(
            final MemorySegment source,
            final MemorySegment destination,
            final int baseDimension,
            final int baseEdge,
            final int destinationBrickX,
            final int destinationBrickY,
            final int destinationBrickZ
    ) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(destination, "destination");
        if (baseEdge <= 0 || baseDimension <= 0 || baseDimension % baseEdge != 0) {
            throw new IllegalArgumentException("Invalid shape brick/level dimensions");
        }
        int brickDimension = baseDimension / baseEdge;
        int brickRows = Math.multiplyExact(baseEdge, baseEdge);
        int brickCells = Math.multiplyExact(brickRows, baseEdge);
        long levelCells = Math.multiplyExact(
                Math.multiplyExact((long) baseDimension, baseDimension), baseDimension
        );
        long levelBytes = Math.multiplyExact(levelCells, Short.BYTES);
        if (source.byteSize() != (long) brickCells * Short.BYTES || destination.byteSize() < levelBytes
                || destinationBrickX < 0 || destinationBrickX >= brickDimension
                || destinationBrickY < 0 || destinationBrickY >= brickDimension
                || destinationBrickZ < 0 || destinationBrickZ >= brickDimension) {
            throw new IllegalArgumentException("Shape brick exceeds its level contract");
        }
        int baseX = destinationBrickX * baseEdge;
        int baseY = destinationBrickY * baseEdge;
        int baseZ = destinationBrickZ * baseEdge;
        for (int z = 0; z < baseEdge; z++) {
            for (int y = 0; y < baseEdge; y++) {
                int sourceIndex = (z * baseEdge + y) * baseEdge;
                long destinationIndex = ((long) (baseZ + z) * baseDimension + baseY + y)
                        * baseDimension + baseX;
                MemorySegment.copy(source, ValueLayout.JAVA_SHORT, (long) sourceIndex * Short.BYTES,
                        destination, LE_SHORT,
                        destinationIndex * Short.BYTES, baseEdge);
            }
        }
    }
}
