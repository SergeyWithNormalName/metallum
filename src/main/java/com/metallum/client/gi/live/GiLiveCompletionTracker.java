package com.metallum.client.gi.live;

import org.jspecify.annotations.Nullable;

/** Completion proof for one preparation or a bounded group of disjoint near-field writes. */
final class GiLiveCompletionTracker {
    static final int MAX_ASYNC_COMPLETION_FAILURES = 3;

    enum State {
        IDLE,
        IN_FLIGHT,
        COMPLETED_CURRENT,
        FAILED_CURRENT,
        STALE_COMPLETION,
        INVALID_COMPLETION
    }

    private boolean pending;
    private final int[] batchCounts = new int[GiLiveLayout.IN_FLIGHT_SLOTS];
    private int dispatchCount;
    private int cascade;
    private boolean preparedCascade;
    private boolean remapOnly;
    private long batchMask;
    private long epochVersion;
    private long dispatchBaseline;
    private long rejectBaseline;
    private int consecutiveFailures;

    void admit(
            final int acceptedBatchCount,
            final int acceptedCascade,
            final boolean acceptedPreparedCascade,
            final long acceptedBatchMask,
            final long acceptedEpochVersion,
            final long acceptedDispatchBaseline,
            final long acceptedRejectBaseline
    ) {
        boolean acceptedRemapOnly = acceptedBatchCount == 0;
        if (this.pending
                || acceptedBatchCount < 0
                || acceptedBatchCount > GiLiveLayout.MAX_BRICKS_PER_SUBMIT
                || acceptedCascade < 0 || acceptedCascade >= GiLiveLayout.CASCADE_COUNT
                || Long.bitCount(acceptedBatchMask) != acceptedBatchCount
                || acceptedRemapOnly && !acceptedPreparedCascade
                || acceptedEpochVersion <= 0L
                || acceptedDispatchBaseline < 0L || acceptedRejectBaseline < 0L) {
            throw new IllegalArgumentException("Invalid G6 accepted-batch proof");
        }
        this.pending = true;
        this.batchCounts[0] = acceptedBatchCount;
        this.dispatchCount = 1;
        this.cascade = acceptedCascade;
        this.preparedCascade = acceptedPreparedCascade;
        this.remapOnly = acceptedRemapOnly;
        this.batchMask = acceptedBatchMask;
        this.epochVersion = acceptedEpochVersion;
        this.dispatchBaseline = acceptedDispatchBaseline;
        this.rejectBaseline = acceptedRejectBaseline;
    }

    boolean canExtend(@Nullable GiLiveEpoch epoch, long nativeGeneration, long dispatches, long rejects) {
        return pending && epoch != null && epoch.version() == epochVersion && nativeGeneration == epochVersion
                && cascade == 0 && !preparedCascade && dispatchCount < batchCounts.length
                && rejects == rejectBaseline && dispatches >= dispatchBaseline
                && dispatches - dispatchBaseline < dispatchCount;
    }

    void append(int count, long mask) {
        if (!pending || preparedCascade || cascade != 0 || dispatchCount >= batchCounts.length
                || count <= 0 || count > GiLiveLayout.MAX_BRICKS_PER_SUBMIT
                || Long.bitCount(mask) != count || (batchMask & mask) != 0L) {
            throw new IllegalArgumentException("Invalid G6 continuation");
        }
        batchCounts[dispatchCount++] = count;
        batchMask |= mask;
    }

    State classify(
            final @Nullable GiLiveEpoch activeEpoch,
            final boolean buildInFlight,
            final long nativeFieldGeneration,
            final long transportDispatches,
            final long rejectedCount
    ) {
        if (!this.pending) return State.IDLE;
        if (buildInFlight) return State.IN_FLIGHT;
        // A group owns the same semantic packet and epoch. Retire only after
        // the last GPU callback and exact accounting for every submitted write.
        long succeeded = transportDispatches - this.dispatchBaseline;
        boolean completed = transportDispatches >= this.dispatchBaseline && succeeded == this.dispatchCount
                && rejectedCount == this.rejectBaseline;
        boolean failed = transportDispatches >= this.dispatchBaseline && succeeded == this.dispatchCount - 1L
                && exactlyOneGreater(rejectedCount, this.rejectBaseline);
        // Classify the counter receipt before considering rotation. An impossible receipt is a
        // terminal native contract violation even when the accepted epoch has become stale.
        if (!completed && !failed) return State.INVALID_COMPLETION;
        if (activeEpoch == null || activeEpoch.version() != this.epochVersion) {
            return State.STALE_COMPLETION;
        }
        if (nativeFieldGeneration != this.epochVersion) {
            return State.INVALID_COMPLETION;
        }
        return completed ? State.COMPLETED_CURRENT : State.FAILED_CURRENT;
    }

    boolean recordFailure() {
        this.consecutiveFailures = Math.incrementExact(this.consecutiveFailures);
        return this.consecutiveFailures >= MAX_ASYNC_COMPLETION_FAILURES;
    }

    void recordSuccess() {
        this.consecutiveFailures = 0;
    }

    void beginEpoch() {
        this.consecutiveFailures = 0;
    }

    void resetFailureStreak() {
        this.consecutiveFailures = 0;
    }

    boolean pending() { return this.pending; }
    int batchCount() { return pending ? batchCounts[0] : 0; }
    int dispatchCount() { return dispatchCount; }
    int batchCount(int packet) { return batchCounts[packet]; }
    int cascade() { return this.cascade; }
    boolean preparedCascade() { return this.preparedCascade; }
    boolean remapOnly() { return this.remapOnly; }
    long batchMask() { return this.batchMask; }
    long epochVersion() { return this.epochVersion; }
    int consecutiveFailures() { return this.consecutiveFailures; }

    void clearAccepted() {
        this.pending = false;
        this.dispatchCount = 0;
        this.cascade = 0;
        this.preparedCascade = false;
        this.remapOnly = false;
        this.batchMask = 0L;
        this.epochVersion = 0L;
        this.dispatchBaseline = 0L;
        this.rejectBaseline = 0L;
    }

    private static boolean exactlyOneGreater(final long value, final long baseline) {
        return baseline >= 0L && baseline != Long.MAX_VALUE && value == baseline + 1L;
    }
}
