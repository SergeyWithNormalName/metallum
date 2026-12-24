package com.metallum.client.metalfx;

import java.util.Arrays;

/**
 * Bounded presented-time evidence for FI admission, aged by monotonic time.
 * Render/resize boundaries can poll the same native counters more than once
 * per source frame. Empty polls must not evict fresh presentation evidence.
 * Only actual native counter deltas enter this window; GPU completions and
 * source-frame submissions do not establish on-glass progress.
 */
public final class AdaptivePresentationPacingWindow {
    public static final long WINDOW_NANOSECONDS = 1_000_000_000L;
    private static final int BUCKET_COUNT = 64;
    private static final long BUCKET_NANOSECONDS = WINDOW_NANOSECONDS / BUCKET_COUNT;

    private final long[] missDeltas = new long[BUCKET_COUNT];
    private final long[] intervalDeltas = new long[BUCKET_COUNT];
    private final long[] drawableWaitCountDeltas = new long[BUCKET_COUNT];
    private final long[] drawableWaitNanosecondDeltas = new long[BUCKET_COUNT];
    private long lastBucket = Long.MIN_VALUE;
    private int cursor;
    private long misses;
    private long intervals;
    private long drawableWaitSamples;
    private long drawableWaitNanoseconds;

    /**
     * Accumulates repeated polls in the same 15.625-ms bucket. Evidence expires
     * within one second, at most one bucket early; a long gap clears all data.
     */
    public void observe(
            final long nowNanos,
            final long newMisses,
            final long newIntervals,
            final long newDrawableWaitSamples,
            final long newDrawableWaitNanoseconds
    ) {
        long bucket = Math.floorDiv(nowNanos, BUCKET_NANOSECONDS);
        if (this.lastBucket != Long.MIN_VALUE) {
            long elapsedBuckets = bucket - this.lastBucket;
            if (elapsedBuckets < 0 || elapsedBuckets >= BUCKET_COUNT) {
                this.reset();
            } else {
                for (long step = 0; step < elapsedBuckets; step++) {
                    this.cursor = (this.cursor + 1) % BUCKET_COUNT;
                    this.misses -= this.missDeltas[this.cursor];
                    this.intervals -= this.intervalDeltas[this.cursor];
                    this.drawableWaitSamples -= this.drawableWaitCountDeltas[this.cursor];
                    this.drawableWaitNanoseconds -= this.drawableWaitNanosecondDeltas[this.cursor];
                    this.missDeltas[this.cursor] = 0L;
                    this.intervalDeltas[this.cursor] = 0L;
                    this.drawableWaitCountDeltas[this.cursor] = 0L;
                    this.drawableWaitNanosecondDeltas[this.cursor] = 0L;
                }
            }
        }
        this.lastBucket = bucket;
        this.missDeltas[this.cursor] += newMisses;
        this.intervalDeltas[this.cursor] += newIntervals;
        this.drawableWaitCountDeltas[this.cursor] += newDrawableWaitSamples;
        this.drawableWaitNanosecondDeltas[this.cursor] += newDrawableWaitNanoseconds;
        this.misses += newMisses;
        this.intervals += newIntervals;
        this.drawableWaitSamples += newDrawableWaitSamples;
        this.drawableWaitNanoseconds += newDrawableWaitNanoseconds;
    }

    /** A renderer/display/FI telemetry epoch must not inherit old evidence. */
    public void reset() {
        Arrays.fill(this.missDeltas, 0L);
        Arrays.fill(this.intervalDeltas, 0L);
        Arrays.fill(this.drawableWaitCountDeltas, 0L);
        Arrays.fill(this.drawableWaitNanosecondDeltas, 0L);
        this.lastBucket = Long.MIN_VALUE;
        this.cursor = 0;
        this.misses = 0L;
        this.intervals = 0L;
        this.drawableWaitSamples = 0L;
        this.drawableWaitNanoseconds = 0L;
    }

    public long misses() {
        return this.misses;
    }

    public long intervals() {
        return this.intervals;
    }

    public long drawableWaitSamples() {
        return this.drawableWaitSamples;
    }

    public long drawableWaitNanoseconds() {
        return this.drawableWaitNanoseconds;
    }
}
