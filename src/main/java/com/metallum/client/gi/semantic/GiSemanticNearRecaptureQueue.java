package com.metallum.client.gi.semantic;

/** Fixed camera-local retry slots; scheduling remains owned by Sodium on the render thread. */
public final class GiSemanticNearRecaptureQueue {
    public static final int MAX_SECTIONS = 27;
    public static final int MAX_REQUESTS_PER_FRAME = 2;
    public static final int RETRY_FRAMES = 32;
    private final long[] keys = new long[MAX_SECTIONS];
    private final long[] nextAttempts = new long[MAX_SECTIONS];
    private final long[] previousKeys = new long[MAX_SECTIONS];
    private final long[] previousAttempts = new long[MAX_SECTIONS];
    private int count;
    private int originX = Integer.MIN_VALUE;
    private int originY;
    private int originZ;
    private long worldGeneration;
    private long paletteGeneration;

    public void refresh(final int x, final int y, final int z,
                        final long worldGeneration, final long paletteGeneration) {
        if (this.count > 0 && x == this.originX && y == this.originY && z == this.originZ
                && worldGeneration == this.worldGeneration && paletteGeneration == this.paletteGeneration) return;
        boolean compatible = worldGeneration == this.worldGeneration && paletteGeneration == this.paletteGeneration;
        int previousCount = compatible ? this.count : 0;
        System.arraycopy(this.keys, 0, this.previousKeys, 0, previousCount);
        System.arraycopy(this.nextAttempts, 0, this.previousAttempts, 0, previousCount);
        this.count = 0;
        this.originX = x;
        this.originY = y;
        this.originZ = z;
        this.worldGeneration = worldGeneration;
        this.paletteGeneration = paletteGeneration;
        int minX = Math.floorDiv(x, 16), maxX = Math.floorDiv(Math.addExact(x, 31), 16);
        int minY = Math.floorDiv(y, 16), maxY = Math.floorDiv(Math.addExact(y, 31), 16);
        int minZ = Math.floorDiv(z, 16), maxZ = Math.floorDiv(Math.addExact(z, 31), 16);
        for (int sy = minY; sy <= maxY; sy++) for (int sz = minZ; sz <= maxZ; sz++)
            for (int sx = minX; sx <= maxX; sx++) {
                long key = GiSemanticCoordinates.sectionKey(sx, sy, sz);
                int slot = this.count++;
                this.keys[slot] = key;
                this.nextAttempts[slot] = 0L;
                for (int prior = 0; prior < previousCount; prior++) if (this.previousKeys[prior] == key) {
                    this.nextAttempts[slot] = this.previousAttempts[prior];
                    break;
                }
            }
        // Near-first requests with a deterministic tie order, only on a snapped-origin change.
        for (int i = 1; i < this.count; i++) {
            long key = this.keys[i], attempt = this.nextAttempts[i];
            long distance = squaredDistance(key, x, y, z);
            int j = i;
            while (j > 0 && squaredDistance(this.keys[j - 1], x, y, z) > distance) {
                this.keys[j] = this.keys[j - 1];
                this.nextAttempts[j] = this.nextAttempts[j - 1];
                j--;
            }
            this.keys[j] = key;
            this.nextAttempts[j] = attempt;
        }
    }

    public int size() { return this.count; }
    public long sectionKey(final int slot) { requireSlot(slot); return this.keys[slot]; }
    public boolean canAttempt(final int slot, final long frame) {
        requireSlot(slot);
        return frame >= this.nextAttempts[slot];
    }
    public void attempted(final int slot, final long frame) {
        requireSlot(slot);
        this.nextAttempts[slot] = Math.addExact(frame, RETRY_FRAMES);
    }
    private void requireSlot(final int slot) {
        if (slot < 0 || slot >= this.count) throw new IndexOutOfBoundsException("G2 near recapture slot");
    }
    private static long squaredDistance(final long key, final int x, final int y, final int z) {
        long dx = (long) GiSemanticCoordinates.sectionX(key) * 16L + 8L - ((long) x + 16L);
        long dy = (long) GiSemanticCoordinates.sectionY(key) * 16L + 8L - ((long) y + 16L);
        long dz = (long) GiSemanticCoordinates.sectionZ(key) * 16L + 8L - ((long) z + 16L);
        return dx * dx + dy * dy + dz * dz;
    }
}
