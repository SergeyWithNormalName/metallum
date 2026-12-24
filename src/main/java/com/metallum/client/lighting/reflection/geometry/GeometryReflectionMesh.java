package com.metallum.client.lighting.reflection.geometry;

import com.metallum.client.lighting.SurfaceMaterialPolicy;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;

/** Decode the exact accepted Sodium 0.9.1 compact stream. Never substitute block cubes. */
public final class GeometryReflectionMesh {
    public static final int STRIDE = 20;
    public static final int TRIANGLE_FLOATS = 36;
    private static final int QUAD_BYTES = STRIDE * 4;
    private static final int MAX_ACCEPTED_BOUNDS_BYTES = 16 * 1024 * 1024;
    private static final double ACCEPTED_BOUNDS_PADDING = 0.0001;
    private static final int[] INDICES = {0, 1, 2, 2, 3, 0};
    private GeometryReflectionMesh() {}

    /** Sidecar captured from the exact accepted Sodium pass and compact quad byte. */
    public record QuadSource(boolean solidPass, int compactMaterial) {}

    /** Position-only bound for the accepted SOLID/CUTOUT streams, with a combined scan limit. */
    public static final class AcceptedBounds {
        private int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        private int maxX, maxY, maxZ, scannedBytes;
        private boolean invalid;

        public void add(ByteBuffer source) {
            if (invalid) throw new IllegalStateException("untrusted accepted mesh bounds");
            int length = source.remaining();
            if (length % QUAD_BYTES != 0 || length > MAX_ACCEPTED_BOUNDS_BYTES - scannedBytes) {
                invalid = true;
                throw new IllegalArgumentException("invalid or oversized accepted compact mesh");
            }
            ByteBuffer bytes = source.duplicate().order(ByteOrder.LITTLE_ENDIAN);
            for (int offset = bytes.position(); offset < bytes.limit(); offset += STRIDE) {
                int hi = bytes.getInt(offset), lo = bytes.getInt(offset + 4);
                int x = packedPosition(hi, lo, 0), y = packedPosition(hi, lo, 10), z = packedPosition(hi, lo, 20);
                minX = Math.min(minX, x);
                minY = Math.min(minY, y);
                minZ = Math.min(minZ, z);
                maxX = Math.max(maxX, x);
                maxY = Math.max(maxY, y);
                maxZ = Math.max(maxZ, z);
            }
            scannedBytes += length;
        }

        /** Returns null only if all supplied streams are valid and contain no vertices. */
        public GeometryReflectionTerrainPagePublisher.UnknownBounds bounds(int sectionX, int sectionY, int sectionZ) {
            if (invalid) throw new IllegalStateException("untrusted accepted mesh bounds");
            if (scannedBytes == 0) return null;
            double x = sectionX * 16.0, y = sectionY * 16.0, z = sectionZ * 16.0;
            return new GeometryReflectionTerrainPagePublisher.UnknownBounds(
                    x + decodePosition(minX) - ACCEPTED_BOUNDS_PADDING,
                    y + decodePosition(minY) - ACCEPTED_BOUNDS_PADDING,
                    z + decodePosition(minZ) - ACCEPTED_BOUNDS_PADDING,
                    x + decodePosition(maxX) + ACCEPTED_BOUNDS_PADDING,
                    y + decodePosition(maxY) + ACCEPTED_BOUNDS_PADDING,
                    z + decodePosition(maxZ) + ACCEPTED_BOUNDS_PADDING);
        }
    }

    public static void append(ByteBuffer source, int sx, int sy, int sz, List<float[]> triangles, int cap) {
        append(source, sx, sy, sz, triangles, cap, true, null);
    }

    public static void append(ByteBuffer source, int sx, int sy, int sz, List<float[]> triangles, int cap,
            boolean solidPass, List<QuadSource> provenance) {
        ByteBuffer bytes = source.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        if (bytes.remaining() % QUAD_BYTES != 0) throw new IllegalArgumentException("non-quad compact mesh");
        for (int offset = bytes.position(); offset < bytes.limit(); offset += QUAD_BYTES) {
            if (triangles.size() + 2 > cap) throw new IllegalArgumentException("reflection section triangle cap");
            float[][] v = new float[4][];
            for (int i = 0; i < 4; i++) v[i] = vertex(bytes, offset + i * STRIDE, sx, sy, sz);
            int material = Byte.toUnsignedInt(bytes.get(offset + 18));
            if (provenance != null) provenance.add(new QuadSource(solidPass, material));
            // The two reserved vine tags still draw as ordinary cutouts. Only the
            // fruit mask emits so associateOverlays can pair it with the base.
            boolean vine = material == SurfaceMaterialPolicy.CAVE_VINE_CARRIER;
            boolean berryCutout = vine || material == SurfaceMaterialPolicy.GLOW_BERRY_CARRIER;
            float cutoff = berryCutout ? .5f : switch ((material >>> 1) & 3) {
                case 1 -> .1f;
                case 2 -> .5f;
                case 3 -> 1f;
                default -> 0f;
            };
            float emission = vine || SurfaceMaterialPolicy.isIceMaterialCarrier(material)
                    ? 0.0f : ((material >>> 3) & 15) / 15f;
            for (int t = 0; t < 2; t++) {
                float[] tri = new float[TRIANGLE_FLOATS];
                for (int corner = 0; corner < 3; corner++) {
                    float[] a = v[INDICES[t * 3 + corner]];
                    System.arraycopy(a, 0, tri, corner * 4, 3);
                    System.arraycopy(a, 3, tri, 12 + corner * 4, 4);
                    System.arraycopy(a, 7, tri, 24 + corner * 4, 4);
                }
                tri[3] = cutoff;
                tri[7] = emission;
                triangles.add(tri);
            }
        }
    }

    private record Position(float ax, float ay, float az, float bx, float by, float bz, float cx, float cy, float cz) {
        static Position of(float[] t) { return new Position(t[0],t[1],t[2],t[4],t[5],t[6],t[8],t[9],t[10]); }
    }
    /** An emissive sidecar is shading on its base face, never a second opaque surface. */
    public static void associateOverlays(List<float[]> triangles) {
        Map<Position, Boolean> bases = new HashMap<>();
        for (float[] t : triangles) if (t[7] == 0f) bases.put(Position.of(t), Boolean.TRUE);
        for (float[] t : triangles) if (t[7] > 0f && bases.containsKey(Position.of(t))) t[35] = (int)t[35] | 1;
    }

    private static float[] vertex(ByteBuffer b, int offset, int sx, int sy, int sz) {
        int hi = b.getInt(offset), lo = b.getInt(offset + 4), color = b.getInt(offset + 8), uv = b.getInt(offset + 12);
        float[] v = new float[11];
        for (int axis = 0; axis < 3; axis++) v[axis] = decodePosition(packedPosition(hi, lo, axis * 10));
        v[3] = (uv & 32767) / 32768f;
        v[4] = ((uv >>> 16) & 32767) / 32768f;
        v[5] = Byte.toUnsignedInt(b.get(offset + 16)) / 256f;
        v[6] = Byte.toUnsignedInt(b.get(offset + 17)) / 256f;
        // Forward HDR decodes at the vertex, before interpolation. Preserve that order.
        v[7] = linear((color & 255) / 255f);
        v[8] = linear(((color >>> 8) & 255) / 255f);
        v[9] = linear(((color >>> 16) & 255) / 255f);
        // Existing color.w lanes: bit0 emission sidecar, bits1/2 Sodium U/V shrink signs.
        v[10] = ((uv >>> 15) & 1) << 1 | ((uv >>> 31) & 1) << 2;
        return v;
    }

    private static int packedPosition(int hi, int lo, int shift) {
        return (((hi >>> shift) & 1023) << 10) | ((lo >>> shift) & 1023);
    }

    private static float decodePosition(int packed) {
        return packed * (32f / 1048576f) - 8f;
    }

    private static float linear(float value) {
        return value <= .04045f ? value / 12.92f : (float)Math.pow((value + .055f) / 1.055f, 2.4);
    }
}
