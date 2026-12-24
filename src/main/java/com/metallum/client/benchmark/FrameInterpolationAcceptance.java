package com.metallum.client.benchmark;

/** Pure presentation and cadence criteria. No access to the client or native counters. */
final class FrameInterpolationAcceptance {
    private FrameInterpolationAcceptance() {}

    private static final long FI_CADENCE_SNAPSHOT_INTERVAL_NANOS = 33_333_334L;
    private static final long FI_TRANSPORT_MAX_BACKPRESSURE_PERCENT = 5L;
    private static final long FI_TRANSPORT_MIN_GENERATED_PERCENT = 80L;

    /** A process-lifetime native counter must not regress inside one benchmark segment. */
    static long frameInterpolationTransportCounterDelta(final long start, final long end) {
        return end >= start ? end - start : -1L;
    }

    /**
     * Requires a useful generated cadence and one mandatory real presentation
     * per measured source attempt to reach glass. Accepted encodes include
     * priming and submissions that may not complete, so they are telemetry
     * only and are never treated as proof of displayed output. A small bounded
     * backpressure allowance covers isolated queue pressure while hard late
     * drops and presentation ordering faults remain disqualifying.
     */
    static boolean hasHealthyFrameInterpolationTransport(
            final long acceptedPairs,
            final long generatedPresentations,
            final long realPresentations,
            final long realOnlyPresentations,
            final long sourceAttempts,
            final long droppedGeneratedLate,
            final long backpressureDrops,
            final long outOfOrderPresentations,
            final long minimumGenerated,
            final long measuredFrames,
            final long boundarySkew
    ) {
        return hasHealthyFrameInterpolationTransport(
                acceptedPairs,
                generatedPresentations,
                realPresentations,
                realOnlyPresentations,
                sourceAttempts,
                droppedGeneratedLate,
                backpressureDrops,
                outOfOrderPresentations,
                minimumGenerated,
                measuredFrames,
                measuredFrames,
                boundarySkew
        );
    }

    /**
     * Validates cap-sequence diagnostics against only phases where FI is
     * eligible by design. Every source still requires its mandatory real
     * presentation, and the transport safety limits remain unchanged.
     */
    static boolean hasHealthyFrameInterpolationTransport(
            final long acceptedPairs,
            final long generatedPresentations,
            final long realPresentations,
            final long realOnlyPresentations,
            final long sourceAttempts,
            final long droppedGeneratedLate,
            final long backpressureDrops,
            final long outOfOrderPresentations,
            final long minimumGenerated,
            final long measuredFrames,
            final long generationEligibleSourceFrames,
            final long boundarySkew
    ) {
        if (acceptedPairs < 0L || generatedPresentations < 0L || realPresentations < 0L
                || realOnlyPresentations < 0L || sourceAttempts < 0L
                || droppedGeneratedLate < 0L || backpressureDrops < 0L
                || outOfOrderPresentations < 0L
                || minimumGenerated < 0L || measuredFrames < 0L
                || generationEligibleSourceFrames < 0L
                || generationEligibleSourceFrames > measuredFrames
                || boundarySkew < 0L) {
            return false;
        }
        long minimumReal = Math.max(measuredFrames - boundarySkew, 0L);
        long minimumRealForGenerated = Math.max(generatedPresentations - boundarySkew, 0L);
        long measuredGeneratedFloor = generationEligibleSourceFrames / 100L
                * FI_TRANSPORT_MIN_GENERATED_PERCENT
                + (generationEligibleSourceFrames % 100L * FI_TRANSPORT_MIN_GENERATED_PERCENT + 99L) / 100L;
        long requiredGenerated = Math.max(
                minimumGenerated,
                Math.max(measuredGeneratedFloor - Math.min(boundarySkew, measuredGeneratedFloor), 0L)
        );
        long maximumBackpressure = measuredFrames / 100L * FI_TRANSPORT_MAX_BACKPRESSURE_PERCENT
                + (measuredFrames % 100L * FI_TRANSPORT_MAX_BACKPRESSURE_PERCENT + 99L) / 100L;
        long totalRealPresentations = realPresentations + realOnlyPresentations;
        long maximumMeasured = measuredFrames > Long.MAX_VALUE - boundarySkew
                ? Long.MAX_VALUE : measuredFrames + boundarySkew;
        long minimumEligibleSourceAttempts = Math.max(generationEligibleSourceFrames - boundarySkew, 0L);
        return generatedPresentations >= requiredGenerated
                && sourceAttempts >= minimumEligibleSourceAttempts
                && sourceAttempts <= maximumMeasured
                && totalRealPresentations >= minimumReal
                && totalRealPresentations <= maximumMeasured
                && realPresentations >= minimumRealForGenerated
                && generatedPresentations <= acceptedPairs + boundarySkew
                && acceptedPairs <= sourceAttempts + boundarySkew
                && droppedGeneratedLate == 0L
                && backpressureDrops <= maximumBackpressure
                && outOfOrderPresentations == 0L;
    }

    /**
     * Validates only stable-target CAMetalDrawable callback intervals. Legal
     * ProMotion step alternation is judged by its aggregate mean, while the
     * severe p99 tail remains independently bounded. The preferred p95 minor
     * tail is reported separately as a quality warning. Target changes are
     * excluded natively instead of being mispriced against the newer target.
     */
    static boolean hasHealthyFrameInterpolationCadence(
            final long generatedPresentations,
            final long timedIntervals,
            final long observedNanoseconds,
            final long targetNanoseconds,
            final long meanSlackNanoseconds,
            final long generatedToRealIntervals,
            final long stableTargetMisses,
            final long severeLateIntervals,
            final long minimumGenerated,
            final long boundarySkew
    ) {
        if (generatedPresentations < 0L || timedIntervals < 0L
                || observedNanoseconds < 0L || targetNanoseconds <= 0L
                || meanSlackNanoseconds < 0L || generatedToRealIntervals < 0L
                || stableTargetMisses < 0L || severeLateIntervals < 0L
                || minimumGenerated < 0L || boundarySkew < 0L) {
            return false;
        }
        long minimumTimedIntervals = minimumGenerated > Long.MAX_VALUE / 2L
                ? Long.MAX_VALUE : minimumGenerated * 2L;
        long minimumGeneratedToReal = Math.max(minimumGenerated - boundarySkew, 0L);
        long snapshotAllowance = saturatedMultiply(
                boundarySkew,
                FI_CADENCE_SNAPSHOT_INTERVAL_NANOS
        );
        long aggregateBudget = saturatedAdd(
                saturatedAdd(targetNanoseconds, meanSlackNanoseconds),
                snapshotAllowance
        );
        long maximumSevereLate = saturatedAdd(ceilDivide(timedIntervals, 100L), boundarySkew);
        return generatedPresentations >= minimumGenerated
                && timedIntervals >= minimumTimedIntervals
                && generatedToRealIntervals >= minimumGeneratedToReal
                && observedNanoseconds <= aggregateBudget
                && severeLateIntervals <= maximumSevereLate;
    }

    static boolean shouldFailFrameInterpolationCadence(
            final boolean healthyCadence, final boolean diagnosticOnly
    ) {
        return !healthyCadence && !diagnosticOnly;
    }

    /** Preferred p95 QoS target; reported as a warning, not FI delivery failure. */
    static boolean hasPreferredFrameInterpolationMinorLateTail(
            final long timedIntervals,
            final long stableTargetMisses,
            final long boundarySkew
    ) {
        if (timedIntervals <= 0L || stableTargetMisses < 0L || boundarySkew < 0L) {
            return false;
        }
        return stableTargetMisses <= saturatedAdd(
                ceilDivide(timedIntervals, 20L),
                boundarySkew
        );
    }

    static long ceilDivide(final long value, final long divisor) {
        return value / divisor + (value % divisor == 0L ? 0L : 1L);
    }

    static long saturatedAdd(final long left, final long right) {
        return left > Long.MAX_VALUE - right ? Long.MAX_VALUE : left + right;
    }

    static long saturatedMultiply(final long left, final long right) {
        return left != 0L && right > Long.MAX_VALUE / left ? Long.MAX_VALUE : left * right;
    }

    /**
     * The native counter advances only from CAMetalDrawable presented handlers
     * for generated frames. It deliberately excludes the source and real
     * frames that keep interpolation fail-open.
     */
    static boolean hasMinimumGeneratedPresentations(
            final long generatedStart,
            final long generatedEnd,
            final long minimum
    ) {
        return minimum >= 0L
                && Long.compareUnsigned(generatedEnd, generatedStart) >= 0
                && Long.compareUnsigned(generatedEnd - generatedStart, minimum) >= 0;
    }
}
