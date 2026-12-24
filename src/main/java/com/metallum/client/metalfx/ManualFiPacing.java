package com.metallum.client.metalfx;

import com.metallum.client.renderer.interpolation.AdaptiveSpatialFrameInterpolationPolicy;

/** A temporary source cap belongs to a qualifying manual FI attempt. */
final class ManualFiPacing {
    static final long PROGRESS_TIMEOUT_NANOS = 4_000_000_000L;
    static final long RETRY_DELAY_NANOS =
            AdaptiveSpatialFrameInterpolationPolicy.FAILED_PROBATION_RETRY_HOLDOFF_NANOSECONDS;
    private static final double MINIMUM_EXPECTED_OUTPUT_GAIN = 1.18;
    private static final long SOURCE_WARMUP_NANOS = 6_000_000_000L;
    private static final long STARTUP_MAX_NANOS = 9_000_000_000L;
    private static final long PROOF_PROGRESS_MAX_AGE_NANOS = 1_250_000_000L;
    private static final double STARTUP_MINIMUM_SOURCE_RATIO = 0.90;
    private static final long MIN_WARM_PROOF_NANOS = 6_000_000_000L;
    private static final long WARM_RETRY_COOLDOWN_NANOS = 750_000_000L;
    private static final long WARM_WORKSPACE_GRACE_NANOS = 2_500_000_000L;
    private static final long WARM_RETRY_LIMIT_NANOS = 30_000_000_000L;

    private int requestedSourceRate;
    private int targetSourceRate;
    private int sourceLimit;
    private int qualifyingSourceRate;
    private int qualifiedSourceFrames;
    private long lastProgressNanos;
    private long firstProofPresentationNanos;
    private long lastProofPresentationNanos;
    private long sourceCollapseSinceNanos;
    private int consecutiveBackpressure;
    private boolean healthyProgressSeen;
    private boolean needsStartupProof;
    private long retryAtNanos;
    private boolean waitingToRetry;
    private long observedSession = -1;
    private long observedGenerated;
    private long confirmedCadenceSince = Long.MIN_VALUE;
    private long retainedWorkspaceUntil = Long.MIN_VALUE;
    private long lastWarmRetry = Long.MIN_VALUE;
    private long lastHardTransportAt = Long.MIN_VALUE;
    private long lastQueuePressureAt = Long.MIN_VALUE;

    void update(
            int requestedSourceRate, int fallbackSourceRate, double sourceFps,
            boolean requestedHasHeadroom, boolean fallbackHasHeadroom, boolean healthyOnGlass,
            long session, long generated, long now,
            boolean transportFailure, boolean queuePressure, boolean temporal
    ) {
        if (this.requestedSourceRate != requestedSourceRate) {
            reset();
            this.requestedSourceRate = requestedSourceRate;
            targetSourceRate = requestedSourceRate;
        }
        if (requestedSourceRate <= 0) return;
        if (transportFailure) lastHardTransportAt = now;
        if (queuePressure) lastQueuePressureAt = now;

        if (sourceLimit == 0) {
            if (retainingWorkspaceAt(now) && transportFailure) {
                retainedWorkspaceUntil = Long.MIN_VALUE;
                retryAtNanos = now + RETRY_DELAY_NANOS;
                qualifiedSourceFrames = 0;
                return;
            }
            int candidate = requestedHasHeadroom && canImproveCadence(requestedSourceRate, sourceFps)
                    ? requestedSourceRate
                    : fallbackHasHeadroom && canImproveCadence(fallbackSourceRate, sourceFps)
                            ? fallbackSourceRate : 0;
            if (qualifyingSourceRate != candidate) {
                qualifyingSourceRate = candidate;
                qualifiedSourceFrames = 0;
            }
            if (candidate == 0 || waitingToRetry && now - retryAtNanos < 0) {
                qualifiedSourceFrames = 0;
                return;
            }
            qualifiedSourceFrames++;
            if (qualifiedSourceFrames < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES) return;
            qualifiedSourceFrames = 0;
            waitingToRetry = false;
            targetSourceRate = candidate;
            sourceLimit = candidate;
            lastProgressNanos = now;
            firstProofPresentationNanos = Long.MIN_VALUE;
            lastProofPresentationNanos = Long.MIN_VALUE;
            sourceCollapseSinceNanos = Long.MIN_VALUE;
            consecutiveBackpressure = 0;
            healthyProgressSeen = false;
            confirmedCadenceSince = Long.MIN_VALUE;
            retainedWorkspaceUntil = Long.MIN_VALUE;
            // Linked Temporal has to replace the scaler and warm its FI
            // history before the on-glass health window can start.
            needsStartupProof = targetSourceRate == 30 || temporal;
            observedSession = session;
            observedGenerated = generated;
            return;
        }

        boolean startup = needsStartupProof && !healthyProgressSeen;
        if (startup && (leaseExpired(now)
                || startupUnsafe(sourceFps, transportFailure, queuePressure, now))) {
            expire(now, false);
            return;
        }

        if (session != observedSession) confirmedCadenceSince = Long.MIN_VALUE;
        // A new coordinator's initial counter or a GPU completion cannot prove displayed progress.
        if (session == observedSession && generated > observedGenerated) {
            if (healthyOnGlass) {
                if (confirmedCadenceSince == Long.MIN_VALUE
                        || now - lastProgressNanos > PROOF_PROGRESS_MAX_AGE_NANOS) {
                    confirmedCadenceSince = now;
                }
                lastProgressNanos = now;
                healthyProgressSeen = true;
            } else if (startup) {
                if (firstProofPresentationNanos == Long.MIN_VALUE) firstProofPresentationNanos = now;
                lastProofPresentationNanos = now;
            }
        }
        observedSession = session;
        observedGenerated = generated;
        if (leaseExpired(now)) {
            boolean warm = temporal && targetSourceRate == 30
                    && healthyProgressSeen && confirmedCadenceSince != Long.MIN_VALUE
                    && lastProgressNanos - confirmedCadenceSince >= MIN_WARM_PROOF_NANOS
                    && elapsedAtLeast(lastHardTransportAt, now, PROGRESS_TIMEOUT_NANOS)
                    && elapsedAtLeast(lastQueuePressureAt, now, PROOF_PROGRESS_MAX_AGE_NANOS)
                    && elapsedAtLeast(lastWarmRetry, now, WARM_RETRY_LIMIT_NANOS);
            expire(now, warm);
        }
    }

    private static boolean canImproveCadence(int rate, double sourceFps) {
        // Keep enough output gain to cover missed pairs and the lower rate of input samples.
        return rate > 0 && sourceFps >= rate * 0.95
                && 2.0 * rate >= sourceFps * MINIMUM_EXPECTED_OUTPUT_GAIN;
    }

    private boolean startupUnsafe(double sourceFps, boolean transportFailure, boolean queuePressure, long now) {
        if (Double.isFinite(sourceFps) && sourceFps < targetSourceRate * STARTUP_MINIMUM_SOURCE_RATIO) {
            if (sourceCollapseSinceNanos == Long.MIN_VALUE) sourceCollapseSinceNanos = now;
        } else {
            sourceCollapseSinceNanos = Long.MIN_VALUE;
        }
        consecutiveBackpressure = queuePressure ? consecutiveBackpressure + 1 : 0;
        return transportFailure
                || consecutiveBackpressure >= AdaptiveSpatialFrameInterpolationPolicy.DISABLE_CONFIRMATION_FRAMES
                || sourceCollapseSinceNanos != Long.MIN_VALUE
                && now - sourceCollapseSinceNanos
                        >= AdaptiveSpatialFrameInterpolationPolicy.SOURCE_FLOOR_CONFIRMATION_NANOSECONDS;
    }

    private boolean leaseExpired(long now) {
        long elapsed = now - lastProgressNanos;
        if (!needsStartupProof || healthyProgressSeen) return elapsed >= PROGRESS_TIMEOUT_NANOS;
        // Wait for Java cadence confirmation, renderer creation and native
        // source priming. Only a displayed generated frame begins proof.
        if (firstProofPresentationNanos == Long.MIN_VALUE) return elapsed >= SOURCE_WARMUP_NANOS;
        // The native health gate needs 120 comparable physical intervals.
        // Progress from a restarted coordinator cannot re-arm these clocks.
        return elapsed >= STARTUP_MAX_NANOS
                || now - firstProofPresentationNanos >= PROGRESS_TIMEOUT_NANOS
                || now - lastProofPresentationNanos >= PROOF_PROGRESS_MAX_AGE_NANOS;
    }

    private static boolean elapsedAtLeast(long previous, long now, long delta) {
        return previous == Long.MIN_VALUE || now - previous >= delta;
    }

    private void expire(long now, boolean warmRetry) {
        sourceLimit = 0;
        targetSourceRate = requestedSourceRate;
        waitingToRetry = true;
        retryAtNanos = now + (warmRetry ? WARM_RETRY_COOLDOWN_NANOS : RETRY_DELAY_NANOS);
        if (warmRetry) {
            retainedWorkspaceUntil = now + WARM_WORKSPACE_GRACE_NANOS;
            lastWarmRetry = now;
        } else {
            retainedWorkspaceUntil = Long.MIN_VALUE;
        }
    }

    boolean retainingWorkspaceAt(long now) {
        return waitingToRetry && retainedWorkspaceUntil != Long.MIN_VALUE
                && now - retainedWorkspaceUntil < 0;
    }

    int targetSourceRate() { return targetSourceRate; }

    boolean retryPending() { return waitingToRetry; }

    int sourceLimit() { return sourceLimit; }

    int sourceLimitAt(long now) {
        // A renderer can defer resize preparation while a tick task has a
        // command buffer open. That cannot prolong a stale gameplay cap.
        return leaseExpired(now) ? 0 : sourceLimit;
    }

    void reset() {
        requestedSourceRate = 0;
        targetSourceRate = 0;
        sourceLimit = 0;
        qualifyingSourceRate = 0;
        qualifiedSourceFrames = 0;
        waitingToRetry = false;
        retainedWorkspaceUntil = Long.MIN_VALUE;
        lastWarmRetry = Long.MIN_VALUE;
        lastHardTransportAt = Long.MIN_VALUE;
        lastQueuePressureAt = Long.MIN_VALUE;
        confirmedCadenceSince = Long.MIN_VALUE;
    }
}
