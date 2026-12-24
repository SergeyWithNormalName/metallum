package com.metallum.client.renderer.interpolation;

/** Session-local overload recovery. A different coordinator can run the next probe. */
public final class FrameInterpolationRecovery {
    private static final long INITIAL_BACKOFF_NANOS = 1_000_000_000L;
    private static final long MAX_BACKOFF_NANOS = 4 * INITIAL_BACKOFF_NANOS;
    private static final long HEALTHY_DWELL_NANOS = INITIAL_BACKOFF_NANOS;
    private static final int REQUIRED_HEALTHY_FRAMES = 8;

    private FrameInterpolationRuntimeStatus.Reason reason;
    private long retryAt;
    private long nextBackoff = INITIAL_BACKOFF_NANOS;
    private long healthySince = Long.MIN_VALUE;
    private int healthyFrames;

    public FrameInterpolationRuntimeStatus.Reason pauseReason() {
        return this.reason;
    }

    public void pause(final FrameInterpolationRuntimeStatus.Reason cause, final long now) {
        this.reason = cause;
        this.retryAt = now + this.nextBackoff;
        this.nextBackoff = Math.min(this.nextBackoff * 2L, MAX_BACKOFF_NANOS);
        this.healthySince = Long.MIN_VALUE;
        this.healthyFrames = 0;
    }

    public boolean considerRetry(final long now, final boolean sourceHealthy) {
        if (this.reason == null) return true;
        if (now - this.retryAt < 0 || !sourceHealthy) {
            this.healthyFrames = 0;
            return false;
        }
        if (++this.healthyFrames < REQUIRED_HEALTHY_FRAMES) return false;
        this.reason = null;
        return true;
    }

    public void observeDisplayedHealth(final long now, final boolean active) {
        if (!active) {
            this.healthySince = Long.MIN_VALUE;
        } else if (this.healthySince == Long.MIN_VALUE) {
            this.healthySince = now;
        } else if (now - this.healthySince >= HEALTHY_DWELL_NANOS) {
            this.nextBackoff = INITIAL_BACKOFF_NANOS;
        }
    }
}
