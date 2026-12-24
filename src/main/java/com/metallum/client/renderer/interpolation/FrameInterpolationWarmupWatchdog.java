package com.metallum.client.renderer.interpolation;

import java.util.Objects;

/** Bounds FI warm-up only while same-session displayed-G progress is absent. */
public final class FrameInterpolationWarmupWatchdog {
    public static final long ACTIVE_NO_PROGRESS_BUDGET_NANOS = 8_000_000_000L;
    public static final long MAXIMUM_FRAME_SAMPLE_NANOS = 50_000_000L;

    private long sessionId = -1L;
    private long presentedGeneratedCount;
    private boolean hasPresentedCount;
    private long activeNoProgressNanos;
    private long lastActiveFrameNanos;
    private boolean hasLastActiveFrame;

    /** Starts a fresh coordinator probation without treating its initial count as progress. */
    public void resetForSession(final long newSessionId, final long shownCount) {
        if (newSessionId < 0L || shownCount < 0L) {
            throw new IllegalArgumentException("FI watchdog session and shown count must be non-negative");
        }
        this.sessionId = newSessionId;
        this.presentedGeneratedCount = shownCount;
        this.hasPresentedCount = true;
        this.activeNoProgressNanos = 0L;
        this.hasLastActiveFrame = false;
    }

    /** Clears state when no coordinator owns the FI session. */
    public void reset() {
        this.sessionId = -1L;
        this.presentedGeneratedCount = 0L;
        this.hasPresentedCount = false;
        this.activeNoProgressNanos = 0L;
        this.hasLastActiveFrame = false;
    }

    /**
     * Consumes only the coordinator's same-session shown-G counter. GPU output
     * completions and absent/invalid presentation callbacks cannot reset this
     * budget because they do not advance {@code presentedGeneratedCount}.
     */
    public boolean observe(
            final FrameInterpolationRuntimeStatus status,
            final boolean activeGameplay,
            final long nowNanos
    ) {
        Objects.requireNonNull(status, "status");
        if (this.sessionId >= 0L && status.sessionId() < this.sessionId) {
            // An old coordinator can never reset or prolong the current
            // coordinator's probation if a late status reaches this boundary.
            return false;
        }
        if (status.sessionId() != this.sessionId) {
            this.resetForSession(status.sessionId(), status.presentedGeneratedCount());
        }

        boolean shownProgress = false;
        long currentCount = status.presentedGeneratedCount();
        if (!this.hasPresentedCount) {
            this.presentedGeneratedCount = currentCount;
            this.hasPresentedCount = true;
        } else if (currentCount > this.presentedGeneratedCount) {
            shownProgress = true;
            this.presentedGeneratedCount = currentCount;
            this.activeNoProgressNanos = 0L;
        } else if (currentCount < this.presentedGeneratedCount) {
            // A same-session counter reset is not progress. Rebase so a later
            // monotonic increase is observable without forgiving the stall.
            this.presentedGeneratedCount = currentCount;
        }

        boolean cadenceCooldown = status.state() == FrameInterpolationRuntimeStatus.State.WARMING
                && status.reason() == FrameInterpolationRuntimeStatus.Reason.ON_GLASS_CADENCE;
        if (status.state() == FrameInterpolationRuntimeStatus.State.ACTIVE || cadenceCooldown) {
            // Native ACTIVE proof and native cadence reprobe own their timing.
            this.activeNoProgressNanos = 0L;
            this.hasLastActiveFrame = false;
            return false;
        }

        boolean measuringOnGlass = status.state() == FrameInterpolationRuntimeStatus.State.WARMING
                && status.reason()
                == FrameInterpolationRuntimeStatus.Reason.MEASURING_ON_GLASS;
        if (!measuringOnGlass || !activeGameplay) {
            this.hasLastActiveFrame = false;
            return false;
        }

        if (shownProgress) {
            this.activeNoProgressNanos = 0L;
        } else if (this.hasLastActiveFrame) {
            long sample = boundedSample(
                    this.lastActiveFrameNanos,
                    nowNanos,
                    MAXIMUM_FRAME_SAMPLE_NANOS
            );
            long remaining = ACTIVE_NO_PROGRESS_BUDGET_NANOS - this.activeNoProgressNanos;
            this.activeNoProgressNanos = sample >= remaining
                    ? ACTIVE_NO_PROGRESS_BUDGET_NANOS
                    : this.activeNoProgressNanos + sample;
        }
        this.lastActiveFrameNanos = nowNanos;
        this.hasLastActiveFrame = true;
        return FrameInterpolationRuntimeStatus.warmupBudgetExhausted(
                status.state(),
                status.reason(),
                this.activeNoProgressNanos,
                ACTIVE_NO_PROGRESS_BUDGET_NANOS
        );
    }

    public long activeNoProgressNanos() {
        return this.activeNoProgressNanos;
    }

    private static long boundedSample(
            final long previousFrameNanos,
            final long currentFrameNanos,
            final long maximumContributionNanos
    ) {
        // nanoTime is a wrapping signed counter. Modular subtraction remains
        // positive for real frame gaps (far below 2^63 nanoseconds).
        long delta = currentFrameNanos - previousFrameNanos;
        return delta > 0L ? Math.min(delta, maximumContributionNanos) : 0L;
    }
}
