package com.metallum.client.gi.semantic;

import java.util.Arrays;

/** Fixed-capacity render-thread retry ownership for G2 captures skipped by candidate pressure. */
final class GiSemanticCaptureRetryQueue {
    enum OfferResult { ENQUEUED, ALREADY_PENDING, CAPACITY }

    private static final int CAPACITY = GiSemanticFieldAssembler.MAX_RESIDENT_SECTION_TAGS;
    private static final int HASH_CAPACITY = 1 << 14;
    private static final int HASH_MASK = HASH_CAPACITY - 1;

    static {
        if (CAPACITY >= HASH_CAPACITY) throw new IllegalStateException("G2 retry hash needs free slots");
    }

    private final long[] keys = new long[CAPACITY];
    private final long[] nextAttemptFrames = new long[CAPACITY];
    private final int[] previous = new int[CAPACITY];
    private final int[] next = new int[CAPACITY];
    private final int[] freeNext = new int[CAPACITY];
    private final long[] hashKeys = new long[HASH_CAPACITY];
    private final int[] hashSlots = new int[HASH_CAPACITY];
    private final boolean[] hashOccupied = new boolean[HASH_CAPACITY];

    private int freeHead;
    private int head = -1;
    private int tail = -1;
    private int size;

    GiSemanticCaptureRetryQueue() {
        for (int slot = 0; slot < CAPACITY; slot++) {
            this.freeNext[slot] = slot + 1;
        }
        this.freeNext[CAPACITY - 1] = -1;
    }

    OfferResult offer(final long sectionKey, final long nextAttemptFrame) {
        if (nextAttemptFrame < 0L) {
            throw new IllegalArgumentException("G2 retry frame must be non-negative");
        }
        if (findSlot(sectionKey) >= 0) return OfferResult.ALREADY_PENDING;
        if (this.freeHead < 0) return OfferResult.CAPACITY;

        int slot = this.freeHead;
        insertHash(sectionKey, slot);
        this.freeHead = this.freeNext[slot];
        this.keys[slot] = sectionKey;
        this.nextAttemptFrames[slot] = nextAttemptFrame;
        this.previous[slot] = this.tail;
        this.next[slot] = -1;
        if (this.tail >= 0) this.next[this.tail] = slot;
        else this.head = slot;
        this.tail = slot;
        this.size++;
        return OfferResult.ENQUEUED;
    }

    /** Returns an eligible key while retaining its ownership until successful G2 publication. */
    boolean poll(final long frame, final long[] destination) {
        if (frame < 0L || destination == null || destination.length == 0) {
            throw new IllegalArgumentException("Invalid G2 retry poll destination or frame");
        }
        int slot = this.head;
        int inspected = 0;
        while (slot >= 0 && inspected++ < this.size) {
            int following = this.next[slot];
            if (frame >= this.nextAttemptFrames[slot]) {
                destination[0] = this.keys[slot];
                moveToTail(slot);
                return true;
            }
            slot = following;
        }
        return false;
    }

    void defer(final long sectionKey, final long nextAttemptFrame) {
        if (nextAttemptFrame < 0L) {
            throw new IllegalArgumentException("G2 retry frame must be non-negative");
        }
        int slot = findSlot(sectionKey);
        if (slot >= 0) {
            this.nextAttemptFrames[slot] = Math.max(
                    this.nextAttemptFrames[slot], nextAttemptFrame
            );
        }
    }

    boolean cancel(final long sectionKey) {
        int slot = findSlot(sectionKey);
        if (slot < 0) return false;
        removeSlot(slot);
        return true;
    }

    /** Drops retry keys as soon as camera movement moves them outside the supported field. */
    void retainCurrentField(final GiSemanticFieldAssembler assembler) {
        int slot = this.head;
        while (slot >= 0) {
            int following = this.next[slot];
            if (!assembler.containsSection(this.keys[slot])) removeSlot(slot);
            slot = following;
        }
    }

    int size() { return this.size; }

    void clear() {
        Arrays.fill(this.hashOccupied, false);
        this.head = -1;
        this.tail = -1;
        this.size = 0;
        this.freeHead = 0;
        for (int slot = 0; slot < CAPACITY; slot++) {
            this.freeNext[slot] = slot + 1;
        }
        this.freeNext[CAPACITY - 1] = -1;
    }

    private void moveToTail(final int slot) {
        if (slot == this.tail) return;
        int before = this.previous[slot];
        int after = this.next[slot];
        if (before >= 0) this.next[before] = after;
        else this.head = after;
        this.previous[after] = before;
        this.previous[slot] = this.tail;
        this.next[slot] = -1;
        this.next[this.tail] = slot;
        this.tail = slot;
    }

    private void removeSlot(final int slot) {
        int before = this.previous[slot];
        int after = this.next[slot];
        if (before >= 0) this.next[before] = after;
        else this.head = after;
        if (after >= 0) this.previous[after] = before;
        else this.tail = before;
        removeHash(this.keys[slot]);
        this.freeNext[slot] = this.freeHead;
        this.freeHead = slot;
        this.size--;
    }

    private int findSlot(final long key) {
        int index = hash(key) & HASH_MASK;
        while (this.hashOccupied[index]) {
            if (this.hashKeys[index] == key) return this.hashSlots[index];
            index = (index + 1) & HASH_MASK;
        }
        return -1;
    }

    private void insertHash(final long key, final int slot) {
        int index = hash(key) & HASH_MASK;
        while (this.hashOccupied[index]) {
            index = (index + 1) & HASH_MASK;
        }
        this.hashKeys[index] = key;
        this.hashSlots[index] = slot;
        this.hashOccupied[index] = true;
    }

    private void removeHash(final long key) {
        int hole = hash(key) & HASH_MASK;
        while (this.hashOccupied[hole] && this.hashKeys[hole] != key) {
            hole = (hole + 1) & HASH_MASK;
        }
        if (!this.hashOccupied[hole]) return;
        // Backshift entries whose original probe crosses the hole, preserving every lookup
        // while keeping misses bounded by the live cluster rather than the queue's history.
        for (int index = (hole + 1) & HASH_MASK; this.hashOccupied[index];
                index = (index + 1) & HASH_MASK) {
            int home = hash(this.hashKeys[index]) & HASH_MASK;
            if (((hole - home) & HASH_MASK) < ((index - home) & HASH_MASK)) {
                this.hashKeys[hole] = this.hashKeys[index];
                this.hashSlots[hole] = this.hashSlots[index];
                hole = index;
            }
        }
        this.hashOccupied[hole] = false;
    }

    private static int hash(final long key) {
        long mixed = key * 0x9E3779B97F4A7C15L;
        mixed ^= mixed >>> 32;
        return (int) mixed;
    }
}
