package com.metallum.client.metalfx;

/** Gives a resized renderer time to rebuild and re-prime FI before another resize. */
final class FiResolutionTransition {
    static final long SETTLE_NANOS = 1_500_000_000L;
    static final long RESIZE_INTERVAL_NANOS = 3_000_000_000L;
    static final long WORLD_FEEDBACK_SETTLE_NANOS = 3_000_000_000L;
    private Object world;
    private long worldStarted = Long.MIN_VALUE;
    private long lastResize = Long.MIN_VALUE;
    private boolean initialScalePending;

    boolean observeWorld(final Object current, final long now) {
        if (this.world == current) return false;
        this.world = current;
        this.worldStarted = current == null ? Long.MIN_VALUE : now;
        this.initialScalePending = current != null;
        reset();
        return true;
    }

    boolean worldFeedbackReady(final long now) {
        return this.worldStarted == Long.MIN_VALUE || now - this.worldStarted >= WORLD_FEEDBACK_SETTLE_NANOS;
    }

    boolean takeInitialScale(final long now) {
        boolean available = this.initialScalePending && !worldFeedbackReady(now);
        this.initialScalePending = false;
        return available;
    }

    void reset() { lastResize = Long.MIN_VALUE; }

    void resized(long now) { lastResize = now; }

    boolean allowInterpolation(long now) {
        return lastResize == Long.MIN_VALUE || now - lastResize >= SETTLE_NANOS;
    }

    boolean allowFeedback(long now) {
        return lastResize == Long.MIN_VALUE || now - lastResize >= RESIZE_INTERVAL_NANOS;
    }
}
