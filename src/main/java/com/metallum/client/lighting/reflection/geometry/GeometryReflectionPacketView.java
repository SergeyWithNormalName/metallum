package com.metallum.client.lighting.reflection.geometry;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Objects;

/** Immutable logical coverage projected into one unchanged packed-BVH storage frame. */
public final class GeometryReflectionPacketView {
    private final Object geometryIdentity;
    private final int storageOriginX, storageOriginY, storageOriginZ;
    private final int targetOriginX, targetOriginY, targetOriginZ;
    private final int widthXZ, widthY;
    private final boolean[] targetKnown, storageKnown;

    public GeometryReflectionPacketView(Object geometryIdentity,
            int storageOriginX, int storageOriginY, int storageOriginZ,
            int targetOriginX, int targetOriginY, int targetOriginZ,
            int widthXZ, int widthY, boolean[] targetKnown) {
        this.geometryIdentity = Objects.requireNonNull(geometryIdentity, "geometryIdentity");
        if (widthXZ <= 0 || widthY <= 0) throw new IllegalArgumentException("packet dimensions must be positive");
        int cells = Math.multiplyExact(Math.multiplyExact(widthXZ, widthY), widthXZ);
        if (targetKnown == null || targetKnown.length != cells)
            throw new IllegalArgumentException("target coverage dimensions differ from packet field");
        this.storageOriginX = storageOriginX; this.storageOriginY = storageOriginY; this.storageOriginZ = storageOriginZ;
        this.targetOriginX = targetOriginX; this.targetOriginY = targetOriginY; this.targetOriginZ = targetOriginZ;
        this.widthXZ = widthXZ; this.widthY = widthY;
        this.targetKnown = targetKnown.clone();
        this.storageKnown = projectToStorage(this.targetKnown, storageOriginX, storageOriginY, storageOriginZ,
                targetOriginX, targetOriginY, targetOriginZ, widthXZ, widthY);
    }

    /** Token identifies only the immutable geometry backing; it does not retain that backing. */
    public Object geometryIdentity() { return geometryIdentity; }
    public int storageOriginX() { return storageOriginX; }
    public int storageOriginY() { return storageOriginY; }
    public int storageOriginZ() { return storageOriginZ; }
    public int targetOriginX() { return targetOriginX; }
    public int targetOriginY() { return targetOriginY; }
    public int targetOriginZ() { return targetOriginZ; }
    public boolean targetKnownAt(int cell) { return targetKnown[cell]; }
    public boolean storageKnownAt(int cell) { return storageKnown[cell]; }
    public boolean[] targetKnownCopy() { return targetKnown.clone(); }
    public boolean[] storageKnownCopy() { return storageKnown.clone(); }

    /** Write only the legacy header version and coverage words into an already-free slot. */
    public void writeMetadata(MemorySegment target, long generation) {
        Objects.requireNonNull(target, "target");
        long required = (8L + storageKnown.length) * Float.BYTES;
        if (target.byteSize() < required) throw new IllegalArgumentException("reflection metadata target too small");
        target.set(ValueLayout.JAVA_FLOAT, 7L * Float.BYTES, (float)(generation & 0xffffffL));
        for (int cell = 0; cell < storageKnown.length; cell++)
            target.set(ValueLayout.JAVA_FLOAT, (8L + cell) * Float.BYTES, storageKnown[cell] ? 1f : 0f);
    }

    /** Camera center guard used to schedule a full source rebuild before field-edge loss. */
    public boolean needsStorageRefresh(int nextTargetX, int nextTargetY, int nextTargetZ) {
        long x = (long)nextTargetX + widthXZ / 2L - storageOriginX;
        long y = (long)nextTargetY + widthY / 2L - storageOriginY;
        long z = (long)nextTargetZ + widthXZ / 2L - storageOriginZ;
        int xzGuard = Math.max(1, widthXZ / 4);
        int yGuard = Math.max(1, widthY / 4);
        return x < xzGuard || x >= widthXZ - xzGuard
                || z < xzGuard || z >= widthXZ - xzGuard
                || y < yGuard || y >= widthY - yGuard;
    }

    /** A target source cell outside the immutable geometry field has no packet hit authority. */
    public boolean targetCellFitsStorage(int targetX, int targetY, int targetZ) {
        return inside((long)targetX - storageOriginX, (long)targetY - storageOriginY,
                (long)targetZ - storageOriginZ, widthXZ, widthY);
    }

    static boolean[] projectToStorage(boolean[] targetKnown,
            int storageOriginX, int storageOriginY, int storageOriginZ,
            int targetOriginX, int targetOriginY, int targetOriginZ,
            int widthXZ, int widthY) {
        int cells = Math.multiplyExact(Math.multiplyExact(widthXZ, widthY), widthXZ);
        if (targetKnown == null || targetKnown.length != cells)
            throw new IllegalArgumentException("target coverage dimensions differ from packet field");
        boolean[] projected = new boolean[cells];
        for (int z = 0; z < widthXZ; z++) for (int y = 0; y < widthY; y++) for (int x = 0; x < widthXZ; x++) {
            int targetCell = cellIndex(x, y, z, widthXZ, widthY);
            if (!targetKnown[targetCell]) continue;
            long sx = (long)targetOriginX + x - storageOriginX;
            long sy = (long)targetOriginY + y - storageOriginY;
            long sz = (long)targetOriginZ + z - storageOriginZ;
            if (inside(sx, sy, sz, widthXZ, widthY))
                projected[cellIndex((int)sx, (int)sy, (int)sz, widthXZ, widthY)] = true;
        }
        return projected;
    }

    private static boolean inside(long x, long y, long z, int widthXZ, int widthY) {
        return x >= 0 && x < widthXZ && y >= 0 && y < widthY && z >= 0 && z < widthXZ;
    }

    static int cellIndex(int x, int y, int z, int widthXZ, int widthY) {
        return x + widthXZ * (y + widthY * z);
    }
}
