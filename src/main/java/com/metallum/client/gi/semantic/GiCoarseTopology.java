package com.metallum.client.gi.semantic;

/** Fine occupancy proof retained from the same accepted G2 section as its material reduction. */
public final class GiCoarseTopology {
    public static final int CELL_COUNT = 32 * 32 * 32;
    public static final long CPU_BYTES = (long) CELL_COUNT * (1 + 8) * Long.BYTES
            + 3L * CELL_COUNT + 256L;

    private GiCoarseTopology() { }

    public static boolean occupied(long[] words, int base, int edge, int x, int y, int z) {
        int bit = (z * edge + y) * edge + x;
        return (words[base + (bit >>> 6)] & (1L << (bit & 63))) != 0L;
    }

    /** Every touched fine voxel blocks, except the exact emitting voxel. */
    public static boolean emitterCanExit(long[] words, int base, int edge,
                                          int sourceX, int sourceY, int sourceZ, int face) {
        int axis = face >>> 1;
        int sign = (face & 1) == 0 ? -1 : 1;
        double sx = sourceX + 0.5, sy = sourceY + 0.5, sz = sourceZ + 0.5;
        double tx = axis == 0 ? (sign < 0 ? -0.0001 : edge + 0.0001) : edge * 0.5;
        double ty = axis == 1 ? (sign < 0 ? -0.0001 : edge + 0.0001) : edge * 0.5;
        double tz = axis == 2 ? (sign < 0 ? -0.0001 : edge + 0.0001) : edge * 0.5;
        double dx = tx - sx, dy = ty - sy, dz = tz - sz;
        int stepX = Double.compare(dx, 0), stepY = Double.compare(dy, 0), stepZ = Double.compare(dz, 0);
        int x = sourceX, y = sourceY, z = sourceZ;
        double deltaX = dx == 0 ? Double.POSITIVE_INFINITY : Math.abs(1 / dx);
        double deltaY = dy == 0 ? Double.POSITIVE_INFINITY : Math.abs(1 / dy);
        double deltaZ = dz == 0 ? Double.POSITIVE_INFINITY : Math.abs(1 / dz);
        double nextX = deltaX * 0.5, nextY = deltaY * 0.5, nextZ = deltaZ * 0.5;
        for (int iteration = 0; iteration < 3 * edge + 4; iteration++) {
            double next = Math.min(nextX, Math.min(nextY, nextZ));
            int tied = (Math.abs(nextX - next) <= 1e-9 ? 1 : 0)
                    | (Math.abs(nextY - next) <= 1e-9 ? 2 : 0)
                    | (Math.abs(nextZ - next) <= 1e-9 ? 4 : 0);
            if (tied == 0) return false;
            for (int subset = 1; subset < 8; subset++) {
                if ((subset & ~tied) != 0) continue;
                int cx = x + ((subset & 1) != 0 ? stepX : 0);
                int cy = y + ((subset & 2) != 0 ? stepY : 0);
                int cz = z + ((subset & 4) != 0 ? stepZ : 0);
                if (cx < 0 || cy < 0 || cz < 0 || cx >= edge || cy >= edge || cz >= edge) continue;
                if ((cx != sourceX || cy != sourceY || cz != sourceZ)
                        && occupied(words, base, edge, cx, cy, cz)) return false;
            }
            if (next >= 1) return true;
            if ((tied & 1) != 0) { x += stepX; nextX += deltaX; }
            if ((tied & 2) != 0) { y += stepY; nextY += deltaY; }
            if ((tied & 4) != 0) { z += stepZ; nextZ += deltaZ; }
        }
        return false;
    }
}
