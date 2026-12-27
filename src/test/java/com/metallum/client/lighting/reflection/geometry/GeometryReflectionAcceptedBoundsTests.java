package com.metallum.client.lighting.reflection.geometry;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;

public final class GeometryReflectionAcceptedBoundsTests {
    private static final int QUAD_BYTES = 4 * GeometryReflectionMesh.STRIDE;
    private static final int MAX_POSITION = (1 << 20) - 1;
    private static final double PADDING = .0001;

    public static void main(String[] args) {
        exactOutlyingPositionsAcrossBothPasses();
        emptyStreams();
        nonQuadInvalidatesEarlierPasses();
        combinedRoundedScanBudget();
    }

    private static void exactOutlyingPositionsAcrossBothPasses() {
        ByteBuffer solid = quad(new int[][] {
                {0, 700_000, 1_600}, {5_000, 0, 65_000}, {700_000, 1_000, 2_000}, {10_000, 10_000, 1_000}
        });
        ByteBuffer cutout = quad(new int[][] {
                {MAX_POSITION, 6_000, 2_000}, {1_000, MAX_POSITION, 666_000},
                {10, 22, 0}, {15, 5_300, MAX_POSITION}
        });
        var observer = new GeometryReflectionMesh.AcceptedBounds();
        observer.add(solid);
        observer.add(cutout);
        check(solid.position() == 11 && solid.limit() == 11 + QUAD_BYTES && solid.order() == ByteOrder.BIG_ENDIAN,
                "the collector preserves the positioned read-only buffer");

        int sectionX = -1_000_003, sectionY = -13, sectionZ = 1_800_002;
        var bounds = observer.bounds(sectionX, sectionY, sectionZ);
        double[] origins = {sectionX * 16.0, sectionY * 16.0, sectionZ * 16.0};
        double[] min = {bounds.minX(), bounds.minY(), bounds.minZ()};
        double[] max = {bounds.maxX(), bounds.maxY(), bounds.maxZ()};
        var triangles = new ArrayList<float[]>();
        GeometryReflectionMesh.append(solid, 0, 0, 0, triangles, 4);
        GeometryReflectionMesh.append(cutout, 0, 0, 0, triangles, 4, false, null);
        for (int axis = 0; axis < 3; axis++) {
            check(min[axis] == origins[axis] - 8.0 - PADDING, "the compact minimum can overhang the owned section");
            check(max[axis] == origins[axis] + 24.0 - 1.0 / 32768 + PADDING,
                    "the compact maximum can overhang and respects the fixed-point endpoint");
            for (float[] triangle : triangles) for (int corner = 0; corner < 3; corner++) {
                double point = origins[axis] + triangle[corner * 4 + axis];
                check(min[axis] < point && point < max[axis], "every complete decoder vertex is conservatively enclosed");
            }
        }
    }

    private static void emptyStreams() {
        var observer = new GeometryReflectionMesh.AcceptedBounds();
        observer.add(ByteBuffer.allocate(0));
        observer.add(ByteBuffer.allocate(0));
        check(observer.bounds(0, 0, 0) == null, "two checked empty passes give no terrain bounds");
    }

    private static void nonQuadInvalidatesEarlierPasses() {
        var observer = new GeometryReflectionMesh.AcceptedBounds();
        observer.add(ByteBuffer.allocate(QUAD_BYTES));
        expect(IllegalArgumentException.class, () -> observer.add(ByteBuffer.allocate(GeometryReflectionMesh.STRIDE)));
        expect(IllegalStateException.class, () -> observer.bounds(0, 0, 0));
    }

    private static void combinedRoundedScanBudget() {
        int budget = 16 * 1024 * 1024;
        int totalQuads = budget / QUAD_BYTES;
        var bytes = ByteBuffer.allocateDirect((totalQuads / 2 + 1) * QUAD_BYTES);
        var observer = new GeometryReflectionMesh.AcceptedBounds();
        observer.add(bytes.duplicate().limit(totalQuads / 2 * QUAD_BYTES));
        observer.add(bytes);
        check(observer.bounds(0, 0, 0) != null, "two aligned passes can consume the entire combined scan budget");
        expect(IllegalArgumentException.class, () -> observer.add(bytes.duplicate().limit(QUAD_BYTES)));
        expect(IllegalStateException.class, () -> observer.bounds(0, 0, 0));
    }

    private static ByteBuffer quad(int[][] positions) {
        ByteBuffer bytes = ByteBuffer.allocateDirect(11 + QUAD_BYTES + 9);
        ByteBuffer little = bytes.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < positions.length; i++) {
            int hi = 0, lo = 0;
            for (int axis = 0; axis < 3; axis++) {
                int fixed = positions[i][axis];
                hi |= ((fixed >>> 10) & 1023) << (axis * 10);
                lo |= (fixed & 1023) << (axis * 10);
            }
            int offset = 11 + GeometryReflectionMesh.STRIDE * i;
            little.putInt(offset, hi | 0x80000000).putInt(offset + 4, lo | 0x40000000);
            little.putInt(offset + 8, 0x7755DDAA).putInt(offset + 12, 0xBADC0FFE).putInt(offset + 16, 0x4A831927);
        }
        return bytes.position(11).limit(11 + QUAD_BYTES).asReadOnlyBuffer();
    }

    private static void expect(Class<? extends RuntimeException> type, Runnable test) {
        try { test.run(); } catch (RuntimeException failure) {
            if (type.isInstance(failure)) return;
            throw failure;
        }
        throw new AssertionError("expected " + type.getSimpleName());
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
