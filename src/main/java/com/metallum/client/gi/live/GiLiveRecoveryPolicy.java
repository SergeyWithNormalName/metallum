package com.metallum.client.gi.live;

/** Fixed-storage, per-device bound for retrying typed transient G6 command-buffer failures. */
final class GiLiveRecoveryPolicy {
    static final int MAX_RECOVERIES_PER_EPISODE = 3;
    static final int INITIAL_BACKOFF_SUBMITS = 60;
    static final int MAX_BACKOFF_SUBMITS = 240;
    static final int HEALTHY_BATCHES_TO_RESET_EPISODE = 8;

    private int recoveryCount;
    private int healthyBatchStreak;
    private long resumeSubmitIndex = -1L;

    /** Returns the admitted backoff, or -1 when this unhealthy episode exhausted its budget. */
    int schedule(final long currentSubmitIndex) {
        if (currentSubmitIndex < 0L
                || this.recoveryCount >= MAX_RECOVERIES_PER_EPISODE
                || this.resumeSubmitIndex >= 0L) {
            return -1;
        }
        int shift = Math.min(this.recoveryCount, 2);
        int backoff = Math.min(INITIAL_BACKOFF_SUBMITS << shift, MAX_BACKOFF_SUBMITS);
        this.resumeSubmitIndex = Math.addExact(currentSubmitIndex, backoff);
        this.recoveryCount++;
        return backoff;
    }

    /** A typed retryable failure breaks the run of successful batches needed to reset backoff. */
    void observeFailedBatch() {
        this.healthyBatchStreak = 0;
    }

    /** Reset the episode budget only after several exact successful GPU batch receipts. */
    void observeSuccessfulBatch() {
        if (this.healthyBatchStreak < HEALTHY_BATCHES_TO_RESET_EPISODE) {
            this.healthyBatchStreak++;
        }
        if (this.healthyBatchStreak == HEALTHY_BATCHES_TO_RESET_EPISODE) {
            this.recoveryCount = 0;
            this.healthyBatchStreak = 0;
        }
    }

    boolean coolingDown(final long submitIndex) {
        return submitIndex < 0L || (this.resumeSubmitIndex >= 0L
                && submitIndex < this.resumeSubmitIndex);
    }

    /** Returns true once when the delayed retry window opens. */
    boolean finishCooldownIfDue(final long submitIndex) {
        if (this.resumeSubmitIndex < 0L || submitIndex < this.resumeSubmitIndex) {
            return false;
        }
        this.resumeSubmitIndex = -1L;
        return true;
    }

    int recoveryCount() { return this.recoveryCount; }
    int healthyBatchStreak() { return this.healthyBatchStreak; }
    long resumeSubmitIndex() { return this.resumeSubmitIndex; }
}
