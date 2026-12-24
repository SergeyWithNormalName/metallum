package com.metallum.client.lighting.reflection.geometry;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/** Immutable, depth-first BVH with escape indices: no fragment stack or block approximations. */
public final class GeometryReflectionBvh {
    public static final int MAX_TRIANGLES = GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.OFF
            ? 32768 : 1048576;
    /** Two metadata vectors followed by the configured full-field known-cell mask. */
    public static final int HEADER_VECTORS = 2 + (GeometryReflectionRangeConfig.COVERAGE_CELLS + 3) / 4;
    public static final int NODE_VECTORS = 3;
    public static final int TRIANGLE_VECTORS = 9;
    static final int SUPPLEMENTAL_SOURCE_FLAGS = ChestReflectionBindingAbi.ATLAS_FLAG
            | GeometryReflectionEntityTextureArray.ARRAY_SOURCE_FLAG
            | GeometryReflectionModelSourceCompiler.MODEL_SOURCE_FLAG;
    // node[2].x is the leaf size; node[2].y describes visible model sources in this subtree.
    private static final int NODE_SUPPLEMENTAL_FLAGS_OFFSET = 9;
    private static final int TRIANGLE_SOURCE_FLAGS_OFFSET = TRIANGLE_VECTORS * 4 - 1;
    public static final int MAX_FLOATS = (HEADER_VECTORS + MAX_TRIANGLES * 2 * NODE_VECTORS
            + MAX_TRIANGLES * TRIANGLE_VECTORS) * 4;
    private static final int LEAF_TRIANGLE_LIMIT = 4;
    private static final Comparator<Primitive> X_ORDER = Comparator.comparingDouble(p -> p.centerX);
    private static final Comparator<Primitive> Y_ORDER = Comparator.comparingDouble(p -> p.centerY);
    private static final Comparator<Primitive> Z_ORDER = Comparator.comparingDouble(p -> p.centerZ);
    private final Primitive[] triangles;
    private final int triangleCount;
    private final Primitive[] mergeScratch;
    private final float[] packed;
    private int nodeCount;

    /** A source mesh in section coordinates. Its arrays stay immutable until packing finishes. */
    record SourceMesh(float[][] triangles, int offsetX, int offsetY, int offsetZ, int modelFlags, int layer) {
        SourceMesh(float[][] triangles, int offsetX, int offsetY, int offsetZ) {
            this(triangles, offsetX, offsetY, offsetZ, 0, -1);
        }
    }

    /** Render-thread staging storage. Never shared with a submitted GPU buffer or a retained pose. */
    public static final class ModelScratch {
        private final Primitive[] order = new Primitive[GeometryReflectionModelCapture.MAX_TRIANGLES_PER_FRAME];
        private final Primitive[] merge = new Primitive[order.length >>> 1];
        private final float[] upload = new float[GeometryReflectionDynamicModels.MAX_FLOATS];
        private int usedFloats;

        public int usedFloats() { return usedFloats; }

        private float[] begin(int size, int trianglesStart) {
            // Nodes and reserved header lanes need zeroes. Every triangle is overwritten in full.
            Arrays.fill(upload, 0, trianglesStart, 0.0f);
            usedFloats = size;
            return upload;
        }

        private void releaseSources(int count) {
            for (int i = 0; i < count; i++) {
                Primitive triangle = order[i];
                if (triangle != null) {
                    triangle.source = null;
                    triangle.data = null;
                }
            }
        }
    }

    private GeometryReflectionBvh(float[][] triangles, float[] packed) {
        this.triangleCount = triangles.length;
        this.triangles = new Primitive[triangleCount];
        this.mergeScratch = null;
        for (int i = 0; i < triangles.length; i++) {
            this.triangles[i] = new Primitive();
            this.triangles[i].local(triangles[i], i);
        }
        this.packed = packed;
    }

    private GeometryReflectionBvh(List<SourceMesh> meshes, int triangleCount, float[] packed, ModelScratch scratch) {
        this.triangleCount = triangleCount;
        this.triangles = scratch == null ? new Primitive[triangleCount] : scratch.order;
        // Dynamic packets sort many small ranges. Reuse one bounded left-run
        // buffer for the entire build instead of allocating a TimSort per node.
        this.mergeScratch = triangleCount > LEAF_TRIANGLE_LIMIT
                && triangleCount <= GeometryReflectionModelCapture.MAX_TRIANGLES_PER_FRAME
                ? (scratch == null ? new Primitive[triangleCount >>> 1] : scratch.merge) : null;
        int index = 0;
        for (SourceMesh mesh : meshes) {
            for (float[] data : mesh.triangles()) {
                if (triangles[index] == null) triangles[index] = new Primitive();
                triangles[index++].translated(data, mesh);
            }
        }
        if (index != triangleCount) throw new IllegalArgumentException("reflection triangle count");
        this.packed = packed;
    }

    public static float[] build(float[][] triangles, int ox, int oy, int oz, boolean[] known, long generation) {
        int triBase = triangleBase(triangles.length, known);
        float[] packed = new float[(triBase + triangles.length * TRIANGLE_VECTORS) * 4];
        return new GeometryReflectionBvh(triangles, packed).pack(triBase, ox, oy, oz, known, generation, false);
    }

    static float[] build(List<SourceMesh> meshes, int triangleCount, int ox, int oy, int oz,
            boolean[] known, long generation) {
        return build(meshes, triangleCount, ox, oy, oz, known, generation, null);
    }

    static float[] build(List<SourceMesh> meshes, int triangleCount, int ox, int oy, int oz,
            boolean[] known, long generation, ModelScratch scratch) {
        int triBase = triangleBase(triangleCount, known);
        if (scratch != null && triangleCount > scratch.order.length)
            throw new IllegalArgumentException("reflection model budget");
        int size = (triBase + triangleCount * TRIANGLE_VECTORS) * 4;
        float[] packed = scratch == null ? new float[size] : scratch.begin(size, triBase * 4);
        try {
            return new GeometryReflectionBvh(meshes, triangleCount, packed, scratch)
                    .pack(triBase, ox, oy, oz, known, generation, false);
        } finally {
            if (scratch != null) scratch.releaseSources(triangleCount);
        }
    }

    static float[] buildLocalCanonical(float[][] ordered, boolean[] known) {
        int triBase = triangleBase(ordered.length, known);
        float[] packed = new float[(triBase + ordered.length * TRIANGLE_VECTORS) * 4];
        return new GeometryReflectionBvh(ordered, packed).pack(triBase, 0, 0, 0, known, 0, true);
    }

    /** Exact local tree prepared in linear time from already canonical source triangles. */
    static float[] buildLocalBuckets(float[][] ordered, boolean[] known) {
        if (ordered.length > MAX_TRIANGLES || known.length != GeometryReflectionRangeConfig.COVERAGE_CELLS)
            throw new IllegalArgumentException("reflection scene budget");
        return new BucketPage(ordered, known).packed;
    }

    private static int triangleBase(int triangleCount, boolean[] known) {
        if (triangleCount < 0 || triangleCount > MAX_TRIANGLES
                || known.length != GeometryReflectionRangeConfig.COVERAGE_CELLS)
            throw new IllegalArgumentException("reflection scene budget");
        return HEADER_VECTORS + requiredNodes(triangleCount) * NODE_VECTORS;
    }

    private float[] pack(int triBase, int ox, int oy, int oz, boolean[] known, long generation, boolean localIds) {
        if (triangleCount > 0) node(0, triangleCount, -1);
        writeHeader(packed, triBase, ox, oy, oz, known, generation, nodeCount, triangleCount);
        for (int i = 0; i < triangleCount; i++) {
            int base = (triBase + i * TRIANGLE_VECTORS) * 4;
            triangles[i].copyTo(packed, base);
            packed[base + 11] = localIds ? triangles[i].ordinal : i;
        }
        return packed;
    }

    private static void writeHeader(float[] packed, int triBase, int ox, int oy, int oz,
            boolean[] known, long generation, int nodeCount, int triangleCount) {
        packed[0] = ox; packed[1] = oy; packed[2] = oz; packed[3] = 1;
        packed[4] = nodeCount; packed[5] = triBase; packed[6] = triangleCount; packed[7] = generation & 0xffffff;
        for (int i = 0; i < known.length; i++) packed[8 + i] = known[i] ? 1 : 0;
    }

    private static int requiredNodes(int triangleCount) {
        if (triangleCount == 0) return 0;
        if (triangleCount <= LEAF_TRIANGLE_LIMIT) return 1;
        // The deepest full level with average group size above the leaf limit.
        int groups = Integer.highestOneBit((triangleCount - 1) / LEAF_TRIANGLE_LIMIT);
        // Equal-size splits differ by at most one triangle per group. Count the
        // groups above the limit, which each split into exactly two leaves.
        int extraLeaves = Math.min(groups, triangleCount - LEAF_TRIANGLE_LIMIT * groups);
        return 2 * (groups + extraLeaves) - 1;
    }

    // Float.compare preserves the signed-zero / equal-key ordering of the
    // original comparingDouble on float centroids. Left wins every tie.
    private void sortModels(int from, int to, int axis) {
        if (to - from <= 12) {
            for (int i = from + 1; i < to; i++) {
                Primitive value = triangles[i];
                float key = value.center(axis);
                int j = i;
                while (j > from && Float.compare(triangles[j - 1].center(axis), key) > 0) {
                    triangles[j] = triangles[j - 1];
                    j--;
                }
                triangles[j] = value;
            }
            return;
        }
        int mid = (from + to) >>> 1;
        sortModels(from, mid, axis);
        sortModels(mid, to, axis);
        if (Float.compare(triangles[mid - 1].center(axis), triangles[mid].center(axis)) <= 0) return;
        int count = mid - from;
        System.arraycopy(triangles, from, mergeScratch, 0, count);
        int a = 0, b = mid, out = from;
        while (a < count && b < to) {
            triangles[out++] = Float.compare(mergeScratch[a].center(axis), triangles[b].center(axis)) <= 0
                    ? mergeScratch[a++] : triangles[b++];
        }
        if (a < count) System.arraycopy(mergeScratch, a, triangles, out, count - a);
    }

    private int node(int from, int to, int parentAxis) {
        int index = nodeCount++, base = (HEADER_VECTORS + index * NODE_VECTORS) * 4;
        Arrays.fill(packed, base, base + 3, Float.POSITIVE_INFINITY);
        Arrays.fill(packed, base + 4, base + 7, Float.NEGATIVE_INFINITY);
        for (int i = from; i < to; i++) {
            Primitive triangle = triangles[i];
            packed[base] = Math.min(packed[base], triangle.minX);
            packed[base + 1] = Math.min(packed[base + 1], triangle.minY);
            packed[base + 2] = Math.min(packed[base + 2], triangle.minZ);
            packed[base + 4] = Math.max(packed[base + 4], triangle.maxX);
            packed[base + 5] = Math.max(packed[base + 5], triangle.maxY);
            packed[base + 6] = Math.max(packed[base + 6], triangle.maxZ);
        }
        packed[base + 7] = -1;
        if (to - from <= LEAF_TRIANGLE_LIMIT) {
            packed[base + 7] = from;
            packed[base + 8] = to - from;
            int supplemental = 0;
            for (int i = from; i < to; i++) {
                int flags = triangles[i].flags(TRIANGLE_SOURCE_FLAGS_OFFSET);
                // Flag 32 records describe unknown volumes, never a visible object.
                if ((flags & 32) == 0) {
                    supplemental |= flags & SUPPLEMENTAL_SOURCE_FLAGS;
                }
            }
            packed[base + NODE_SUPPLEMENTAL_FLAGS_OFFSET] = supplemental;
        } else {
            int axis = 0;
            for (int a = 1; a < 3; a++) {
                if (packed[base + 4 + a] - packed[base + a] > packed[base + 4 + axis] - packed[base + axis]) {
                    axis = a;
                }
            }
            if (mergeScratch == null) {
                Arrays.sort(triangles, from, to, switch (axis) {
                    case 0 -> X_ORDER;
                    case 1 -> Y_ORDER;
                    default -> Z_ORDER;
                });
            } else if (axis != parentAxis) {
                // A child range is already sorted on its parent axis.
                sortModels(from, to, axis);
            }
            int mid = (from + to) >>> 1;
            int left = node(from, mid, axis);
            int right = node(mid, to, axis);
            int flagsStart = HEADER_VECTORS * 4 + NODE_SUPPLEMENTAL_FLAGS_OFFSET;
            int nodeFloats = NODE_VECTORS * 4;
            packed[base + NODE_SUPPLEMENTAL_FLAGS_OFFSET] =
                    (int) packed[flagsStart + left * nodeFloats]
                    | (int) packed[flagsStart + right * nodeFloats];
        }
        packed[base + 3] = nodeCount;
        return index;
    }

    private static final class BucketPage {
        private static final int BUCKET_COUNT = 64;
        private final float[][] ordered;
        private final int[] starts = new int[BUCKET_COUNT + 1];
        private final int[] ordinals;
        private final float[] packed;
        private final int triBase;
        private int nodeCount;

        BucketPage(float[][] ordered, boolean[] known) {
            this.ordered = ordered;
            ordinals = new int[ordered.length];
            for (float[] triangle : ordered) starts[bucket(triangle) + 1]++;
            for (int bucket = 0; bucket < BUCKET_COUNT; bucket++) starts[bucket + 1] += starts[bucket];
            int[] next = starts.clone();
            for (int i = 0; i < ordered.length; i++) ordinals[next[bucket(ordered[i])]++] = i;

            int expected = bucketNodes(0, BUCKET_COUNT);
            triBase = HEADER_VECTORS + expected * NODE_VECTORS;
            packed = new float[(triBase + ordered.length * TRIANGLE_VECTORS) * 4];
            if (ordered.length != 0) bucketNode(0, BUCKET_COUNT);
            writeHeader(packed, triBase, 0, 0, 0, known, 0, nodeCount, ordered.length);
        }

        private static int bucket(float[] triangle) {
            int x = bucketAxis(triangle[0], triangle[4], triangle[8]);
            int y = bucketAxis(triangle[1], triangle[5], triangle[9]);
            int z = bucketAxis(triangle[2], triangle[6], triangle[10]);
            return (x & 1) | ((y & 1) << 1) | ((z & 1) << 2)
                    | ((x & 2) << 2) | ((y & 2) << 3) | ((z & 2) << 4);
        }

        private static int bucketAxis(float a, float b, float c) {
            // One bucket per four blocks. Clamp only the centroid's bucket;
            // the packed primitives and bounding boxes keep all protrusions.
            return Math.max(0, Math.min(3, (int) ((a + b + c) / 12.0f)));
        }

        private int bucketNodes(int low, int high) {
            int size = starts[high] - starts[low];
            if (size <= LEAF_TRIANGLE_LIMIT || high - low == 1) return requiredNodes(size);
            int mid = (low + high) >>> 1;
            int left = bucketNodes(low, mid), right = bucketNodes(mid, high);
            return left + right + (left != 0 && right != 0 ? 1 : 0);
        }

        private int bucketNode(int low, int high) {
            int from = starts[low], to = starts[high];
            if (to - from <= LEAF_TRIANGLE_LIMIT || high - low == 1) return groupNode(from, to);
            int mid = (low + high) >>> 1;
            if (starts[mid] == from) return bucketNode(mid, high);
            if (starts[mid] == to) return bucketNode(low, mid);
            int index = nodeCount++;
            finishBranch(index, bucketNode(low, mid), bucketNode(mid, high));
            return index;
        }

        private int groupNode(int from, int to) {
            int index = nodeCount++;
            if (to - from > LEAF_TRIANGLE_LIMIT) {
                int mid = (from + to) >>> 1;
                finishBranch(index, groupNode(from, mid), groupNode(mid, to));
                return index;
            }
            int base = nodeBase(index);
            Arrays.fill(packed, base, base + 3, Float.POSITIVE_INFINITY);
            Arrays.fill(packed, base + 4, base + 7, Float.NEGATIVE_INFINITY);
            int supplemental = 0;
            for (int i = from; i < to; i++) {
                int ordinal = ordinals[i];
                float[] data = ordered[ordinal];
                for (int axis = 0; axis < 3; axis++) {
                    float low = Math.min(Math.min(data[axis], data[axis + 4]), data[axis + 8]);
                    float high = Math.max(Math.max(data[axis], data[axis + 4]), data[axis + 8]);
                    packed[base + axis] = Math.min(packed[base + axis], low);
                    packed[base + 4 + axis] = Math.max(packed[base + 4 + axis], high);
                }
                int flags = (int) data[TRIANGLE_SOURCE_FLAGS_OFFSET];
                if ((flags & 32) == 0) supplemental |= flags & SUPPLEMENTAL_SOURCE_FLAGS;
                int triangleOffset = (triBase + i * TRIANGLE_VECTORS) * 4;
                System.arraycopy(data, 0, packed, triangleOffset, data.length);
                packed[triangleOffset + 11] = ordinal;
            }
            packed[base + 3] = nodeCount;
            packed[base + 7] = from;
            packed[base + 8] = to - from;
            packed[base + NODE_SUPPLEMENTAL_FLAGS_OFFSET] = supplemental;
            return index;
        }

        private void finishBranch(int index, int left, int right) {
            int base = nodeBase(index), a = nodeBase(left), b = nodeBase(right);
            for (int axis = 0; axis < 3; axis++) {
                packed[base + axis] = Math.min(packed[a + axis], packed[b + axis]);
                packed[base + 4 + axis] = Math.max(packed[a + 4 + axis], packed[b + 4 + axis]);
            }
            packed[base + 3] = nodeCount;
            packed[base + 7] = -1;
            packed[base + NODE_SUPPLEMENTAL_FLAGS_OFFSET] = (int) packed[a + NODE_SUPPLEMENTAL_FLAGS_OFFSET]
                    | (int) packed[b + NODE_SUPPLEMENTAL_FLAGS_OFFSET];
        }

        private static int nodeBase(int index) { return (HEADER_VECTORS + index * NODE_VECTORS) * 4; }
    }

    private static final class Primitive {
        private float[] data;
        private SourceMesh source;
        private int ordinal;
        private float centerX, centerY, centerZ, minX, minY, minZ, maxX, maxY, maxZ;

        float center(int axis) {
            return axis == 0 ? centerX : axis == 1 ? centerY : centerZ;
        }

        void local(float[] data, int ordinal) {
            this.data = data;
            this.ordinal = ordinal;
            fromVertices(data[0], data[1], data[2], data[4], data[5], data[6], data[8], data[9], data[10]);
        }

        void translated(float[] data, SourceMesh source) {
            this.data = data;
            this.source = source;
            fromVertices(data[0] + source.offsetX(), data[1] + source.offsetY(), data[2] + source.offsetZ(),
                    data[4] + source.offsetX(), data[5] + source.offsetY(), data[6] + source.offsetZ(),
                    data[8] + source.offsetX(), data[9] + source.offsetY(), data[10] + source.offsetZ());
        }

        private void fromVertices(float ax, float ay, float az, float bx, float by, float bz,
                float cx, float cy, float cz) {
            // Keep translation before reduction and retain the original float operation order.
            centerX = (ax + bx + cx) / 3;
            centerY = (ay + by + cy) / 3;
            centerZ = (az + bz + cz) / 3;
            minX = Math.min(Math.min(ax, bx), cx);
            minY = Math.min(Math.min(ay, by), cy);
            minZ = Math.min(Math.min(az, bz), cz);
            maxX = Math.max(Math.max(ax, bx), cx);
            maxY = Math.max(Math.max(ay, by), cy);
            maxZ = Math.max(Math.max(az, bz), cz);
        }

        int flags(int lane) {
            int result = (int) data[lane];
            if (source == null) return result;
            result |= source.modelFlags();
            return source.layer() < 0 ? result : GeometryReflectionEntityTextureArray.flagsWithLayer(result, source.layer());
        }

        void copyTo(float[] packed, int base) {
            System.arraycopy(data, 0, packed, base, data.length);
            if (source == null) return;
            for (int lane = 0; lane < 12; lane += 4) {
                packed[base + lane] += source.offsetX();
                packed[base + lane + 1] += source.offsetY();
                packed[base + lane + 2] += source.offsetZ();
                if (source.modelFlags() != 0) packed[base + lane + 27] = flags(lane + 27);
            }
        }
    }
}
