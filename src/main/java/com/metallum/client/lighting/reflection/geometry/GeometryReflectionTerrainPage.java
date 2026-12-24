package com.metallum.client.lighting.reflection.geometry;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Arrays;
import java.util.Objects;
import net.minecraft.core.SectionPos;

/** Immutable full-detail reflection mesh packed in its owning section's block coordinates. */
public final class GeometryReflectionTerrainPage {
    private static final int ROOT = GeometryReflectionBvh.HEADER_VECTORS * 4;
    private static final boolean[] EXTERNAL_COVERAGE = new boolean[GeometryReflectionRangeConfig.COVERAGE_CELLS];
    private static final float[] EMPTY = GeometryReflectionBvh.build(new float[0][], 0, 0, 0, EXTERNAL_COVERAGE, 0);

    private final int sectionX;
    private final int sectionY;
    private final int sectionZ;
    private final long sectionKey;
    private final GeometryReflectionCellBounds bounds;
    private final float[] packed;

    private GeometryReflectionTerrainPage(int sectionX, int sectionY, int sectionZ, float[] packed) {
        this.sectionX = sectionX;
        this.sectionY = sectionY;
        this.sectionZ = sectionZ;
        this.sectionKey = SectionPos.asLong(sectionX, sectionY, sectionZ);
        this.packed = packed;
        bounds = isEmpty() ? GeometryReflectionCellBounds.emptyBounds()
                : new GeometryReflectionCellBounds(packed[ROOT], packed[ROOT + 1], packed[ROOT + 2],
                        packed[ROOT + 4], packed[ROOT + 5], packed[ROOT + 6], true, false);
    }

    /**
     * Pack the complete, accepted source. The caller owns source lifetime until this method returns.
     * Page metadata uses the same node and triangle records as the original reflection packet.
     * The world index supplies coverage, storage offset and page identity independently.
     */
    public static GeometryReflectionTerrainPage build(int sectionX, int sectionY, int sectionZ,
            float[][] triangles) {
        return pack(sectionX, sectionY, sectionZ, canonicalOrder(triangles));
    }

    static GeometryReflectionTerrainPage buildCanonical(int sectionX, int sectionY, int sectionZ,
            float[][] ordered) {
        validate(ordered);
        return pack(sectionX, sectionY, sectionZ, ordered);
    }

    static GeometryReflectionTerrainPage buildFastCanonical(int sectionX, int sectionY, int sectionZ,
            float[][] ordered) {
        validate(ordered);
        float[] packed = ordered.length == 0 ? EMPTY : GeometryReflectionBvh.buildLocalBuckets(ordered, EXTERNAL_COVERAGE);
        return new GeometryReflectionTerrainPage(sectionX, sectionY, sectionZ,
                observeScope(ordered, packed));
    }

    private static GeometryReflectionTerrainPage pack(int sectionX, int sectionY, int sectionZ,
            float[][] ordered) {
        if (ordered.length == 0) return new GeometryReflectionTerrainPage(sectionX, sectionY, sectionZ, EMPTY);
        float[] packed = GeometryReflectionBvh.buildLocalCanonical(ordered, EXTERNAL_COVERAGE);
        return new GeometryReflectionTerrainPage(sectionX, sectionY, sectionZ,
                observeScope(ordered, packed));
    }

    private static float[] observeScope(float[][] ordered, float[] packed) {
        if (ordered.length > 4) {
            // Local pages carry no generation in metadata.w. A positive stamp certifies
            // that changing traversal order cannot move a local UNKNOWN past an overlay.
            for (float[] t : ordered) {
                if ((((int)t[GeometryReflectionMesh.TRIANGLE_FLOATS - 1]) & 32) != 0) return packed;
            }
            packed[7] = 21153;
        }
        return packed;
    }

    private static void validate(float[][] triangles) {
        Objects.requireNonNull(triangles, "reflection source");
        if (triangles.length > GeometryReflectionBvh.MAX_TRIANGLES)
            throw new IllegalArgumentException("reflection page exceeds the triangle budget");
        for (float[] triangle : triangles) {
            if (triangle == null || triangle.length != GeometryReflectionMesh.TRIANGLE_FLOATS)
                throw new IllegalArgumentException("malformed reflection page triangle");
            for (float value : triangle) {
                if (!Float.isFinite(value)) throw new IllegalArgumentException("nonfinite reflection page triangle");
            }
        }
    }

    static float[][] canonicalOrder(float[][] triangles) {
        validate(triangles);
        // The BVH builder preserves inherited order on equal centroids. Start from a canonical
        // order so equivalent Sodium task ordering cannot change section-local hit identities.
        float[][] ordered = triangles.clone();
        Arrays.sort(ordered, GeometryReflectionTerrainPage::compareTriangles);
        return ordered;
    }

    static boolean intersectionLane(int lane) {
        if (lane < 12) return lane != 11;
        if (lane < 24) return (lane & 3) < 2; // UV, then block/sky light.
        return (lane & 3) == 3; // RGB tint, then source flags.
    }

    private static int compareTriangles(float[] left, float[] right) {
        int intersectionOrder = compareLanes(left, right, true);
        return intersectionOrder != 0 ? intersectionOrder : compareLanes(left, right, false);
    }

    private static int compareLanes(float[] left, float[] right, boolean intersections) {
        for (int lane = 0; lane < GeometryReflectionMesh.TRIANGLE_FLOATS; lane++) {
            if (lane == 11 || intersectionLane(lane) != intersections) continue;
            int order = Integer.compareUnsigned(Float.floatToRawIntBits(left[lane]), Float.floatToRawIntBits(right[lane]));
            if (order != 0) return order;
        }
        return 0;
    }

    public int sectionX() { return sectionX; }
    public int sectionY() { return sectionY; }
    public int sectionZ() { return sectionZ; }
    public long sectionKey() { return sectionKey; }
    public GeometryReflectionCellBounds bounds() { return bounds; }
    public int nodeCount() { return (int) packed[4]; }
    public int triangleCount() { return (int) packed[6]; }
    public boolean isEmpty() { return triangleCount() == 0; }
    public long byteLength() { return packed.length * (long) Float.BYTES; }

    public void copyTo(MemorySegment target, long offset) {
        MemorySegment.copy(MemorySegment.ofArray(packed), 0, target, offset, byteLength());
    }

    /**
     * Preserve the directory and node ABI. At the triangle offset, store packed XYZ
     * vertices followed by the material records. GPU traversal needs only the first stream.
     */
    public void copyTraversalStreamsTo(MemorySegment target, long offset) {
        copyTraversalStreamsTo(target, offset, null);
    }

    // Only the traversal layout can scatter its cold stream. Section coverage
    // lives in the directory, leaving the page mask available for a chunk table.
    private int chunkShift() {
        int shift = 11; // 2,048 material records, 216 KiB
        while (triangleCount() > (EXTERNAL_COVERAGE.length << shift)) shift++;
        return shift;
    }

    public int traversalPartCount() {
        return 1 + Math.ceilDiv(triangleCount(), 1 << chunkShift());
    }

    public long traversalPartBytes(int part) {
        if (part == 0) return byteLength() - 27L * Float.BYTES * triangleCount();
        int records = 1 << chunkShift();
        return 27L * Float.BYTES * Math.min(records, triangleCount() - (part - 1) * records);
    }

    /** Part zero keeps header, nodes and positions together. All starts are float4 aligned. */
    public void copyTraversalStreamsTo(MemorySegment target, long offset, long[] parts) {
        int first = (int) packed[5] * 4;
        int shift = parts == null ? 0 : chunkShift();
        if (parts != null && (parts.length != traversalPartCount() || parts[0] != offset)) {
            throw new IllegalArgumentException("Invalid reflection page layout");
        }
        MemorySegment.copy(MemorySegment.ofArray(packed), 0, target, offset, first * (long) Float.BYTES);
        if (parts != null) {
            // queryPage recognizes the negative shift in place of the positive
            // primitive count. Signed float4 offsets are exact throughout the arena.
            target.setAtIndex(ValueLayout.JAVA_FLOAT, offset / Float.BYTES + 6, -shift);
            for (int i = 1; i < parts.length; i++) {
                target.setAtIndex(ValueLayout.JAVA_FLOAT, offset / Float.BYTES + 8 + i - 1,
                        (parts[i] - offset) / 16);
            }
        }
        long hot = offset / Float.BYTES + first;
        long cold = hot + (long) triangleCount() * 9;
        int mask = (1 << shift) - 1;
        for (int triangle = first, index = 0; triangle < packed.length;
             triangle += GeometryReflectionMesh.TRIANGLE_FLOATS, index++) {
            if (parts != null && (index & mask) == 0) cold = parts[1 + (index >>> shift)] / Float.BYTES;
            for (int lane = 0; lane < 12; lane++) {
                if ((lane & 3) == 3) target.setAtIndex(ValueLayout.JAVA_FLOAT, cold++, packed[triangle + lane]);
                else target.setAtIndex(ValueLayout.JAVA_FLOAT, hot++, packed[triangle + lane]);
            }
            for (int lane = 12; lane < GeometryReflectionMesh.TRIANGLE_FLOATS; lane++) {
                target.setAtIndex(ValueLayout.JAVA_FLOAT, cold++, packed[triangle + lane]);
            }
        }
    }
}
