package com.metallum.client.lighting.reflection.geometry;

import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Random;

/** Byte-for-byte oracle for the source packet's canonical little-endian digest stream. */
public final class GeometryReflectionSourceDigestTests {
    public static void main(String[] args) throws Exception {
        run();
        System.out.println("GEOMETRY_REFLECTION_SOURCE_DIGEST PASS");
    }

    static void run() throws Exception {
        for (int count : new int[]{0, 1, 2047, 2048, 2049, 4096, 4101, 163000}) {
            GeometryReflectionSourceDigest actual = new GeometryReflectionSourceDigest();
            MessageDigest expected = MessageDigest.getInstance("SHA-256");
            Random random = new Random(12345);
            // Version, signed coordinates/section key, triangle and provenance metadata.
            putInt(actual, expected, 1);
            putLong(actual, expected, 0x89abcdef01234567L);
            putInt(actual, expected, count);
            for (int i = 0; i < count; i++) {
                int[] bits = {0, 0x80000000, 0x7fc12345, 0x7fa12345,
                        0x7f800000, 0xff800000, random.nextInt()};
                for (int value : bits) putInt(actual, expected,
                        Float.floatToRawIntBits(Float.intBitsToFloat(value)));
                putInt(actual, expected, i % 2);
            }
            if (!Arrays.equals(expected.digest(), actual.digest())) {
                throw new AssertionError("source digest differs for count " + count);
            }
        }
        // Exact empty stream and buffer boundary independent of packet header.
        for (int count : new int[]{0, 2047, 2048, 2049, 4096}) {
            GeometryReflectionSourceDigest actual = new GeometryReflectionSourceDigest();
            MessageDigest expected = MessageDigest.getInstance("SHA-256");
            for (int i = 0; i < count; i++) putInt(actual, expected, i * 0x1020304);
            if (!Arrays.equals(expected.digest(), actual.digest())) throw new AssertionError("boundary " + count);
        }
    }

    private static void putInt(GeometryReflectionSourceDigest actual, MessageDigest expected, int v) {
        actual.updateInt(v);
        expected.update((byte) v); expected.update((byte) (v >>> 8));
        expected.update((byte) (v >>> 16)); expected.update((byte) (v >>> 24));
    }
    private static void putLong(GeometryReflectionSourceDigest actual, MessageDigest expected, long v) {
        actual.updateLong(v);
        int lo = (int) v, hi = (int) (v >>> 32);
        expected.update((byte) lo); expected.update((byte) (lo >>> 8));
        expected.update((byte) (lo >>> 16)); expected.update((byte) (lo >>> 24));
        expected.update((byte) hi); expected.update((byte) (hi >>> 8));
        expected.update((byte) (hi >>> 16)); expected.update((byte) (hi >>> 24));
    }
}
