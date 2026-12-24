package com.metallum.client.lighting.reflection.geometry;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Arrays;
import java.util.Random;
import net.minecraft.core.SectionPos;

/** Terrain stays local and transport preserves the renderer's complete triangle payload. */
public final class GeometryReflectionTerrainPageTests {
    private GeometryReflectionTerrainPageTests() {}

    public static void main(String[] args) {
        runAll();
    }

    static void runAll() {
        testExactLocalUpload();
        testTraversalStreamUpload();
        testStableTies();
        testBucketPageNearestAndMaterial();
        testEmptyAndMalformedSources();
        System.out.println("GEOMETRY_REFLECTION_TERRAIN_PAGE_CPU PASS local ABI, protrusions, stable ties, bucket nearest/material, immutable upload");
    }

    private static void testTraversalStreamUpload() {
        GeometryReflectionTerrainPage page = GeometryReflectionTerrainPage.build(0, 0, 0,
                new float[][] {triangle(3.0f, 0.35f), triangle(7.0f, 0.65f)});
        float[] old = copy(page);
        int first = (int) old[5] * 4;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment output = arena.allocate(page.byteLength() + 32, 16);
            output.fill((byte) 0x7c);
            page.copyTraversalStreamsTo(output, 16);
            check(output.get(ValueLayout.JAVA_BYTE, 15) == (byte) 0x7c
                    && output.get(ValueLayout.JAVA_BYTE, 16 + page.byteLength()) == (byte) 0x7c, "stream extent");
            float[] streams = output.asSlice(16, page.byteLength()).toArray(ValueLayout.JAVA_FLOAT);
            check(Arrays.equals(old, 0, first, streams, 0, first), "header/node ABI");
            int hot = first;
            int cold = first + page.triangleCount() * 9;
            for (int offset = first; offset < old.length; offset += GeometryReflectionMesh.TRIANGLE_FLOATS) {
                for (int lane = 0; lane < GeometryReflectionMesh.TRIANGLE_FLOATS; lane++) {
                    float actual = lane < 12 && (lane & 3) != 3 ? streams[hot++] : streams[cold++];
                    check(Float.floatToRawIntBits(actual) == Float.floatToRawIntBits(old[offset + lane]),
                            "position/material stream bit preservation");
                }
            }
            check(hot == first + page.triangleCount() * 9 && cold == streams.length, "9/27 split");
        }
    }

    private static void testExactLocalUpload() {
        float[] source = triangle(23.75f, 0.25f);
        source[4] = -7.25f;
        source[8] = 16.125f;
        GeometryReflectionTerrainPage page = GeometryReflectionTerrainPage.build(-1_875_000, -4, 1_874_999,
                new float[][] {source});
        check(page.sectionX() == -1_875_000 && page.sectionY() == -4 && page.sectionZ() == 1_874_999
                && page.sectionKey() == SectionPos.asLong(-1_875_000, -4, 1_874_999), "absolute section identity");
        GeometryReflectionCellBounds bounds = page.bounds();
        check(bounds.known() && !bounds.empty() && bounds.minX() == -7.25f && bounds.maxX() == 23.75f,
                "bounds retain actual geometry protruding either side of a section");

        float[] uploaded = copy(page);
        int root = GeometryReflectionBvh.HEADER_VECTORS * 4;
        check(uploaded[0] == 0 && uploaded[1] == 0 && uploaded[2] == 0 && uploaded[3] == 1, "local packet origin");
        check(page.nodeCount() == 1 && page.triangleCount() == 1 && uploaded[4] == 1 && uploaded[6] == 1
                && uploaded[root + 3] == 1 && uploaded[root + 7] == 0 && uploaded[root + 8] == 1,
                "root and triangle lanes retain existing GPU offsets");
        for (int lane = 8; lane < root; lane++) check(uploaded[lane] == 0, "world index owns coverage");
        check(uploaded.length == (int) uploaded[5] * 4 + GeometryReflectionMesh.TRIANGLE_FLOATS,
                "upload uses exactly the occupied bytes");
        int start = (int) uploaded[5] * 4;
        for (int lane = 0; lane < source.length; lane++) {
            float expected = lane == 11 ? 0f : source[lane];
            check(Float.floatToRawIntBits(uploaded[start + lane]) == Float.floatToRawIntBits(expected),
                    "triangle source bits " + lane);
        }
        source[4] = 12f;
        uploaded[start + 4] = 12f;
        check(copy(page)[start + 4] == -7.25f && page.bounds().minX() == -7.25f,
                "source and upload target cannot mutate the page");
    }

    private static void testStableTies() {
        float[] first = triangle(1f, .125f);
        float[] differentUv = triangle(1f, .75f);
        float[] differentTint = differentUv.clone();
        differentTint[24] = .4f;
        float[] differentLight = differentUv.clone();
        differentLight[14] = .35f;
        float[] differentFlag = differentUv.clone();
        differentFlag[35] = 4;
        float[] sameWithoutId = differentUv.clone();
        sameWithoutId[11] = 77;
        float[][] original = {first, differentUv, differentTint, differentLight, differentFlag, sameWithoutId};
        float[][] reordered = {differentTint, sameWithoutId, differentLight, first, differentFlag, differentUv};

        GeometryReflectionTerrainPage near = GeometryReflectionTerrainPage.build(4, 3, 2, original);
        GeometryReflectionTerrainPage far = GeometryReflectionTerrainPage.build(3, 3, 2, reordered);
        float[] packed = copy(near);
        check(Arrays.equals(packed, copy(far)), "all equal-centroid source orderings give identical page-local IDs");
        check(near.sectionKey() != far.sectionKey(), "same payload in separate sections has independent world keys");
        check(original[0] == first && original[1] == differentUv && original[5] == sameWithoutId,
                "canonical sorting does not reorder the producer's array");
        int start = (int) packed[5] * 4;
        for (int i = 0; i < near.triangleCount(); i++) {
            check(packed[start + i * GeometryReflectionMesh.TRIANGLE_FLOATS + 11] == i,
                    "page-local primitive identity remains unique within the page");
        }
    }

    private static void testBucketPageNearestAndMaterial() {
        float[] lowerBucket = surface(5, -2, 0, 12, 0, -2, 16, .75f, 2);
        float[] higherBucket = surface(5, 4, 4, 16, 4, 6, 15, .8f, ChestReflectionBindingAbi.ATLAS_FLAG);
        float[] transparent = surface(2, 3, 3, 14, 3, 3, 14, .25f, 4);
        transparent[3] = .5f;
        float[] protruding = surface(-7, 17, 2, 21, 2, 17, 6, .8f, 0);
        float[][] mixed = new float[1504][];
        mixed[0] = transparent;
        mixed[1] = lowerBucket;
        mixed[2] = higherBucket;
        mixed[3] = protruding;
        Random random = new Random(4217);
        for (int i = 4; i < mixed.length; i++) {
            float x = 6 + random.nextInt(80) / 8f;
            float y = random.nextInt(128) / 8f;
            float z = random.nextInt(128) / 8f;
            mixed[i] = surface(x, y, z, y + .75f, z, y, z + 1, random.nextFloat(), i % 2 * 2);
            mixed[i][3] = i % 3 == 0 ? .5f : 0;
        }
        float[][] ordered = GeometryReflectionTerrainPage.canonicalOrder(mixed);
        var fastPage = GeometryReflectionTerrainPage.buildFastCanonical(7, 3, -2, ordered);
        var regularPage = GeometryReflectionTerrainPage.buildCanonical(7, 3, -2, ordered);
        float[] fast = copy(fastPage);
        float[] regular = copy(regularPage);
        check(fastPage.bounds().equals(regularPage.bounds()) && fastPage.bounds().minX() == -7
                        && fastPage.bounds().maxY() == 21,
                "bucket bounds contain the original protruding geometry");
        verifyCanonicalRecords(fast, ordered);
        verifyCanonicalRecords(regular, ordered);
        int root = GeometryReflectionBvh.HEADER_VECTORS * 4;
        check((int) fast[root + 9] == ChestReflectionBindingAbi.ATLAS_FLAG
                        && fast[root + 3] == fastPage.nodeCount(),
                "root keeps exact escape offset and supplemental source flags");

        Hit tie = bruteHit(ordered, -10, 6, 6);
        check(tie.distance() == 15 && tie.flags() == ChestReflectionBindingAbi.ATLAS_FLAG,
                "transparent near hit is skipped; canonical opposite-material tie is deterministic");
        check(tie.equals(tracePage(fast, -10, 6, 6)) && tie.equals(tracePage(regular, -10, 6, 6)),
                "spatial tree order does not change the material winner");
        Hit outside = bruteHit(ordered, -10, 18, 3);
        check(outside.distance() == 3 && outside.equals(tracePage(fast, -10, 18, 3)),
                "a ray beyond the section's block extent finds its protruding primitive");
        for (int i = 0; i < 800; i++) {
            double y = random.nextDouble() * 17, z = random.nextDouble() * 17;
            Hit expected = bruteHit(ordered, -10, y, z);
            check(expected.equals(tracePage(fast, -10, y, z))
                            && expected.equals(tracePage(regular, -10, y, z)),
                    "independent nearest/cutout oracle agrees with both local trees");
        }

        float[] legacy = GeometryReflectionBvh.build(ordered, 0, 0, 0,
                new boolean[GeometryReflectionRangeConfig.COVERAGE_CELLS], 0);
        int start = (int) legacy[5] * 4;
        for (int i = 0; i < ordered.length; i++)
            check(legacy[start + i * GeometryReflectionMesh.TRIANGLE_FLOATS + 11] == i,
                    "non-page packets keep physical triangle indices");
    }

    private static float[] surface(float x, float y0, float z0, float y1, float z1, float y2, float z2,
            float u, int flags) {
        float[] tri = new float[GeometryReflectionMesh.TRIANGLE_FLOATS];
        tri[0] = tri[4] = tri[8] = x;
        tri[1] = y0; tri[2] = z0;
        tri[5] = y1; tri[6] = z1;
        tri[9] = y2; tri[10] = z2;
        tri[12] = tri[16] = tri[20] = u;
        tri[35] = flags;
        return tri;
    }

    private static void verifyCanonicalRecords(float[] packed, float[][] ordered) {
        int start = (int) packed[5] * 4;
        int width = GeometryReflectionMesh.TRIANGLE_FLOATS;
        check(packed.length == start + ordered.length * width, "page owns only occupied bytes");
        boolean[] seen = new boolean[ordered.length];
        for (int i = 0; i < ordered.length; i++) {
            int index = start + i * width, ordinal = (int) packed[index + 11];
            check(ordinal >= 0 && ordinal < ordered.length && !seen[ordinal], "unique canonical ordinal");
            seen[ordinal] = true;
            for (int lane = 0; lane < width; lane++) {
                if (lane == 11) continue;
                check(Float.floatToRawIntBits(packed[index + lane]) == Float.floatToRawIntBits(ordered[ordinal][lane]),
                        "all geometric and material lanes retain original bits");
            }
        }
    }

    private record Hit(double distance, int ordinal, int flags) { }
    private static final Hit MISS = new Hit(Double.POSITIVE_INFINITY, Integer.MAX_VALUE, 0);

    private static Hit bruteHit(float[][] canonical, double x, double y, double z) {
        Hit hit = MISS;
        for (int i = 0; i < canonical.length; i++) hit = surfaceHit(hit, canonical[i], 0, i, x, y, z);
        return hit;
    }

    private static Hit tracePage(float[] page, double x, double y, double z) {
        int nodeCount = (int) page[4], triangles = (int) page[5] * 4;
        int stride = GeometryReflectionBvh.NODE_VECTORS * 4;
        int root = GeometryReflectionBvh.HEADER_VECTORS * 4;
        Hit hit = MISS;
        for (int node = 0; node < nodeCount;) {
            int index = root + node * stride;
            int escape = (int) page[index + 3], first = (int) page[index + 7], count = (int) page[index + 8];
            check(escape > node && escape <= nodeCount, "forward-only valid escape");
            if (y < page[index + 1] || y > page[index + 5] || z < page[index + 2] || z > page[index + 6]
                    || x > page[index + 4] || page[index] - x > hit.distance()) {
                node = escape;
                continue;
            }
            if (first >= 0) {
                check(count > 0 && count <= 4 && first + count <= page[6], "GPU-compatible leaf");
                for (int i = first; i < first + count; i++) {
                    int offset = triangles + i * GeometryReflectionMesh.TRIANGLE_FLOATS;
                    hit = surfaceHit(hit, page, offset, (int) page[offset + 11], x, y, z);
                }
            }
            node++;
        }
        return hit;
    }

    /** Analytic +X rays and a deterministic alpha texture alpha(u)=u for the generated fixture. */
    private static Hit surfaceHit(Hit previous, float[] tri, int offset, int ordinal, double x, double y, double z) {
        double distance = tri[offset] - x;
        if (distance <= 0 || distance > previous.distance()
                || distance == previous.distance() && ordinal >= previous.ordinal()) return previous;
        double y0 = tri[offset + 1], z0 = tri[offset + 2];
        double dy1 = tri[offset + 5] - y0, dz1 = tri[offset + 6] - z0;
        double dy2 = tri[offset + 9] - y0, dz2 = tri[offset + 10] - z0;
        double determinant = dy1 * dz2 - dz1 * dy2;
        double b = ((y - y0) * dz2 - (z - z0) * dy2) / determinant;
        double c = ((z - z0) * dy1 - (y - y0) * dz1) / determinant;
        if (b < 0 || c < 0 || b + c > 1) return previous;
        double alpha = (1 - b - c) * tri[offset + 12] + b * tri[offset + 16] + c * tri[offset + 20];
        if (alpha < tri[offset + 3]) return previous;
        return new Hit(distance, ordinal, (int) tri[offset + 35]);
    }

    private static void testEmptyAndMalformedSources() {
        GeometryReflectionTerrainPage empty = GeometryReflectionTerrainPage.build(-2, 2, 0, new float[0][]);
        check(empty.isEmpty() && empty.nodeCount() == 0 && empty.bounds().known() && empty.bounds().empty(),
                "proven empty is distinct from unknown");
        check(empty.byteLength() == GeometryReflectionBvh.HEADER_VECTORS * 16L, "empty page contains just the ABI header");
        check(Arrays.equals(copy(empty), copy(GeometryReflectionTerrainPage.buildFastCanonical(-2, 2, 0,
                new float[0][]))), "fast empty page retains the ABI header");
        expectInvalid(new float[][] {null});
        expectInvalid(new float[][] {new float[35]});
        float[] nonfinite = triangle(1f, .1f);
        nonfinite[0] = Float.NaN;
        expectInvalid(new float[][] {nonfinite});
        expectInvalid(new float[GeometryReflectionBvh.MAX_TRIANGLES + 1][]);
    }

    private static float[] triangle(float x, float u) {
        float[] packed = new float[GeometryReflectionMesh.TRIANGLE_FLOATS];
        packed[0] = packed[4] = packed[8] = x;
        packed[5] = 3.5f;
        packed[10] = 15.5f;
        packed[3] = .5f;
        packed[7] = .25f;
        packed[11] = 1f;
        packed[12] = u;
        packed[13] = -0.0f;
        packed[14] = .75f;
        packed[24] = .45f;
        packed[35] = 2;
        return packed;
    }

    private static float[] copy(GeometryReflectionTerrainPage page) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment output = arena.allocate(page.byteLength() + 32, 16);
            output.fill((byte) 0xab);
            page.copyTo(output, 16);
            check(output.get(ValueLayout.JAVA_BYTE, 15) == (byte) 0xab
                    && output.get(ValueLayout.JAVA_BYTE, 16 + page.byteLength()) == (byte) 0xab, "upload extent");
            return output.asSlice(16, page.byteLength()).toArray(ValueLayout.JAVA_FLOAT);
        }
    }

    private static void expectInvalid(float[][] bad) {
        try {
            GeometryReflectionTerrainPage.build(0, 0, 0, bad);
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("invalid complete mesh was admitted");
    }

    private static void check(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }
}
