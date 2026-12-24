package com.metallum.client.renderer.interpolation;

import java.util.Objects;

/**
 * Hysteretic admission for the optional Spatial + Frame Interpolation path.
 * This policy prefers a stable real source stream and treats generated work as
 * disposable whenever GPU budget or presentation evidence is insufficient.
 */
public final class AdaptiveSpatialFrameInterpolationPolicy {
    public enum Mode {
        REAL_ONLY,
        SPATIAL_FI
    }

    public enum Reason {
        USER_DISABLED,
        UNSUPPORTED,
        DISPLAY_SYNC_DISABLED,
        REAL_CADENCE_HEALTHY,
        SOURCE_BELOW_MINIMUM,
        SOURCE_RECOVERY_STABILIZING,
        SOURCE_CADENCE_UNSTABLE,
        PROFILE_PREPARING,
        CPU_BOUND,
        INSUFFICIENT_GPU_HEADROOM,
        GPU_COST_UNPROVEN,
        PACING_UNPROVEN,
        PACING_UNHEALTHY,
        QUEUE_PRESSURE,
        PRESENTATION_FAILURE,
        GPU_FAILURE,
        SUBMISSION_FAILURE,
        ADMISSION_FAILURE,
        HISTORY_INVALID,
        WAITING_FOR_FIXED_DISPLAY_CADENCE,
        WAITING_FOR_STEADY_SOURCE_CADENCE,
        WARMING,
        SPATIAL_FI_ADMITTED;

        private boolean isIntentionalCadenceWait() {
            return this == WAITING_FOR_FIXED_DISPLAY_CADENCE || this == WAITING_FOR_STEADY_SOURCE_CADENCE;
        }

        /** Samples ordinary cadence threshold crossings at the regular log interval. */
        public boolean reportsImmediateAdmissionChangeFrom(final Reason previous) {
            return this != previous
                    && !(this.isIntentionalCadenceWait() && previous == SPATIAL_FI_ADMITTED)
                    && !(this == SPATIAL_FI_ADMITTED && previous != null && previous.isIntentionalCadenceWait());
        }
    }

    public record Observation(
            boolean requested,
            boolean supported,
            boolean displaySyncEnabled,
            int displayRefreshHz,
            double sourceFramesPerSecond,
            double sourceJitterRatio,
            int sourceCadenceSamples,
            double rendererGpuMilliseconds,
            int rendererGpuSamples,
            double interpolationGpuMilliseconds,
            int interpolationGpuSamples,
            double presentationGpuMilliseconds,
            int presentationGpuSamples,
            double cpuFrameMilliseconds,
            double meanDrawableWaitMilliseconds,
            double presentationMissRatio,
            int onGlassIntervalSamples,
            long backpressureDrops,
            long generatedDeadlineMisses,
            long generatedPresentationFailures,
            long productionStalePlanFailures,
            long productionAdmissionFailures,
            long generatedPresenterGpuFailures,
            long interpolationGpuFailures,
            long productionSetupFailures,
            long sourceProducerGpuFailures,
            long mandatoryRealPresentationFailures,
            boolean rendererGenerationStable,
            boolean historyValid,
            boolean sourceTicketReady,
            int rendererGpuSampleAgeFrames,
            int interpolationGpuSampleAgeFrames,
            int presentationGpuSampleAgeFrames
    ) {
        public Observation {
            if (displayRefreshHz < 0 || sourceCadenceSamples < 0
                    || rendererGpuSamples < 0 || interpolationGpuSamples < 0
                    || presentationGpuSamples < 0 || onGlassIntervalSamples < 0
                    || rendererGpuSampleAgeFrames < 0 || interpolationGpuSampleAgeFrames < 0
                    || presentationGpuSampleAgeFrames < 0
                    || backpressureDrops < 0 || generatedDeadlineMisses < 0
                    || generatedPresentationFailures < 0 || productionStalePlanFailures < 0
                    || productionAdmissionFailures < 0 || generatedPresenterGpuFailures < 0
                    || interpolationGpuFailures < 0 || productionSetupFailures < 0
                    || sourceProducerGpuFailures < 0 || mandatoryRealPresentationFailures < 0) {
                throw new IllegalArgumentException("negative adaptive FI observation counter");
            }
        }
    }

    public record Decision(Mode mode, Reason reason, int confirmationFrames) {
        public Decision {
            Objects.requireNonNull(mode, "mode");
            Objects.requireNonNull(reason, "reason");
        }

        public boolean frameInterpolationEnabled() {
            return this.mode == Mode.SPATIAL_FI;
        }
    }

    public static final int ENABLE_CONFIRMATION_FRAMES = 24;
    public static final int DISABLE_CONFIRMATION_FRAMES = 3;
    public static final double NATIVE_FULL_RATE_FRACTION = 0.90;
    /**
     * GPU timestamps are sampled from a bounded native pool while FI tickets
     * and presented drawables complete asynchronously. Keep the last reliable
     * cost for six production-ticket sample periods (about 400 ms at 60 FPS);
     * native on-glass, sustained-miss, and queue gates remain the live safety
     * checks while a fresh timestamp is pending.
     */
    public static final int MAX_ADAPTIVE_GPU_SAMPLE_AGE_FRAMES = 24;

    public static boolean isAdaptiveGpuSampleFresh(final int ageFrames) {
        return ageFrames >= 0 && ageFrames <= MAX_ADAPTIVE_GPU_SAMPLE_AGE_FRAMES;
    }
    public static final long MODE_HOLDOFF_NANOSECONDS = 1_000_000_000L;
    /** Require a stable above-floor source stream before restoring FI after a floor fallback. */
    public static final long SOURCE_FLOOR_RECOVERY_HOLDOFF_NANOSECONDS = 2_000_000_000L;
    /** Wait for a sustained departure from a supported source cadence before falling back. */
    public static final long SOURCE_FLOOR_CONFIRMATION_NANOSECONDS = 1_000_000_000L;
    public static final long FAILED_PROBATION_RETRY_HOLDOFF_NANOSECONDS = 30_000_000_000L;
    /** Allow asynchronous FI timing timestamps to go stale briefly before fail-open. */
    public static final long GPU_COST_UNPROVEN_FALLBACK_GRACE_NANOSECONDS = 2_000_000_000L;
    private static final int MIN_CADENCE_SAMPLES = 8;
    private static final int MIN_FI_GPU_SAMPLES = 4;
    private static final int MIN_PRESENTATION_GPU_SAMPLES = 8;
    private static final int MIN_ON_GLASS_INTERVAL_SAMPLES = 32;
    // The Java rolling window is only a telemetry-presence check; a variable
    // source rate can leave it with very few callbacks while FI is progressing.
    // Native production pacing owns the sustained miss, severe-lateness,
    // ordering, and timestamp limits once at least one sample exists.
    private static final int MIN_ACTIVE_ON_GLASS_INTERVAL_SAMPLES = 1;
    // Source-rate variation is measured for target selection, not rejected by
    // a fixed jitter percentage. Presentation, queue, and GPU health remain the
    // active quality guardrails.
    // Initial admission only requires a fresh renderer-stage timing sample.
    // Unpaired source-stage averages are not comparable to source cadence;
    // bounded FI probation measures actual interpolation and presentation cost.
    private static final double ALIGNED_PROBE_RENDER_GPU_BUDGET_FRACTION = 0.85;
    private static final double ALIGNED_PROBE_FI_GPU_BUDGET_FRACTION = 0.35;
    private static final double ALIGNED_PROBE_COMBINED_GPU_BUDGET_FRACTION = 0.95;
    private static final double ALIGNED_PROBE_OUTPUT_GPU_BUDGET_FRACTION = 0.35;
    /** Bounded GPU/pacing probation starts at the first valid coordinator source ticket. */
    public static final long STARTUP_GRACE_NANOSECONDS = 1_000_000_000L;

    private Mode mode = Mode.REAL_ONLY;
    private Reason lastReason = Reason.WARMING;
    private int eligibleFrames;
    private int ineligibleFrames;
    private int fullRateFrames;
    private long sourceBelowMinimumSinceNanos = Long.MIN_VALUE;
    private long modeChangedAtNanos = Long.MIN_VALUE;
    private long fiProbationStartedAtNanos = Long.MIN_VALUE;
    private long fiGpuCostUnprovenSinceNanos = Long.MIN_VALUE;
    private boolean fiGpuCostProven;
    private FrameInterpolationRuntimeStatus.Reason nativeCadenceWait =
            FrameInterpolationRuntimeStatus.Reason.NONE;
    private long intentionalCadenceWaitStartedAtNanos;
    private long lastFailedProbationNanos = Long.MIN_VALUE;
    private long lastSourceFloorFallbackNanos = Long.MIN_VALUE;

    public synchronized Decision update(final Observation observation, final long nowNanos) {
        return this.update(observation, true, nowNanos);
    }

    /**
     * Evaluates the FI policy while keeping profile intent separate from the
     * profile controller's temporary admission phase.
     */
    public synchronized Decision update(
            final Observation observation,
            final boolean profileAdmissionAllowed,
            final long nowNanos
    ) {
        return this.update(observation, profileAdmissionAllowed, false, nowNanos);
    }

    public synchronized Decision update(
            final Observation observation,
            final boolean profileAdmissionAllowed,
            final boolean allowSteadyThirty,
            final long nowNanos
    ) {
        return this.update(observation, profileAdmissionAllowed, allowSteadyThirty, false, nowNanos);
    }

    public synchronized Decision update(
            final Observation observation,
            final boolean profileAdmissionAllowed,
            final boolean allowSteadyThirty,
            final boolean manualSourceLeaseActive,
            final long nowNanos
    ) {
        Objects.requireNonNull(observation, "observation");
        Mode mode = this.updateInPlace(
                observation.requested(),
                observation.supported(),
                observation.displaySyncEnabled(),
                observation.displayRefreshHz(),
                AdaptiveSpatialSourceRatePolicy.derivedOutputTarget(
                        observation.sourceFramesPerSecond(), observation.displayRefreshHz(), allowSteadyThirty),
                observation.sourceFramesPerSecond(),
                observation.sourceJitterRatio(),
                observation.sourceCadenceSamples(),
                observation.rendererGpuMilliseconds(),
                observation.rendererGpuSamples(),
                observation.interpolationGpuMilliseconds(),
                observation.interpolationGpuSamples(),
                observation.presentationGpuMilliseconds(),
                observation.presentationGpuSamples(),
                observation.cpuFrameMilliseconds(),
                observation.meanDrawableWaitMilliseconds(),
                observation.presentationMissRatio(),
                observation.onGlassIntervalSamples(),
                observation.backpressureDrops(),
                observation.generatedDeadlineMisses(),
                observation.generatedPresentationFailures(),
                observation.productionStalePlanFailures(),
                observation.productionAdmissionFailures(),
                observation.generatedPresenterGpuFailures(),
                observation.interpolationGpuFailures(),
                observation.productionSetupFailures(),
                observation.sourceProducerGpuFailures(),
                observation.mandatoryRealPresentationFailures(),
                observation.rendererGenerationStable(),
                observation.historyValid(),
                observation.sourceTicketReady(),
                observation.rendererGpuSampleAgeFrames(),
                observation.interpolationGpuSampleAgeFrames(),
                observation.presentationGpuSampleAgeFrames(),
                true,
                profileAdmissionAllowed,
                allowSteadyThirty,
                manualSourceLeaseActive,
                nowNanos
        );
        return new Decision(mode, this.lastReason, this.eligibleFrames);
    }

    /** Allocation-free update used from the render loop. */
    public synchronized Mode updateInPlace(
            final boolean requested,
            final boolean supported,
            final boolean displaySyncEnabled,
            final int displayRefreshHz,
            final int outputTargetHz,
            final double sourceFramesPerSecond,
            final double sourceJitterRatio,
            final int sourceCadenceSamples,
            final double rendererGpuMilliseconds,
            final int rendererGpuSamples,
            final double interpolationGpuMilliseconds,
            final int interpolationGpuSamples,
            final double presentationGpuMilliseconds,
            final int presentationGpuSamples,
            final double cpuFrameMilliseconds,
            final double meanDrawableWaitMilliseconds,
            final double presentationMissRatio,
            final int onGlassIntervalSamples,
            final long backpressureDrops,
            final long generatedDeadlineMisses,
            final long generatedPresentationFailures,
            final long productionStalePlanFailures,
            final long productionAdmissionFailures,
            final long generatedPresenterGpuFailures,
            final long interpolationGpuFailures,
            final long productionSetupFailures,
            final long sourceProducerGpuFailures,
            final long mandatoryRealPresentationFailures,
            final boolean rendererGenerationStable,
            final boolean historyValid,
            final boolean sourceTicketReady,
            final int rendererGpuSampleAgeFrames,
            final int interpolationGpuSampleAgeFrames,
            final int presentationGpuSampleAgeFrames,
            final boolean allowNativeFullRateFallback,
            final boolean profileAdmissionAllowed,
            final boolean allowSteadyThirty,
            final boolean manualSourceLeaseActive,
            final long nowNanos
    ) {
        Reason ineligible = null;
        if (!requested) ineligible = Reason.USER_DISABLED;
        else if (!supported || displayRefreshHz < 70) ineligible = Reason.UNSUPPORTED;
        else if (!displaySyncEnabled) ineligible = Reason.DISPLAY_SYNC_DISABLED;
        else if (!rendererGenerationStable || !historyValid) {
            this.forceRealOnly(Reason.HISTORY_INVALID, nowNanos);
            return this.mode;
        } else if (interpolationGpuFailures > 0 || generatedPresenterGpuFailures > 0
                || sourceProducerGpuFailures > 0) {
            this.forceRealOnly(Reason.GPU_FAILURE, nowNanos);
            return this.mode;
        } else if (generatedPresentationFailures > 0 || mandatoryRealPresentationFailures > 0) {
            this.forceRealOnly(Reason.PRESENTATION_FAILURE, nowNanos);
            return this.mode;
        } else if (productionSetupFailures > 0) {
            this.forceRealOnly(Reason.SUBMISSION_FAILURE, nowNanos);
            return this.mode;
        } else if (productionAdmissionFailures > 0) {
            this.forceRealOnly(Reason.ADMISSION_FAILURE, nowNanos);
            return this.mode;
        }
        // Pure generated deadline misses remain pacing telemetry; the native
        // bounded scheduler drops the optional member and keeps mandatory real.
        // Never use the legacy aggregate late-drop counter for hard admission.
        if (ineligible != null) {
            this.forceRealOnly(ineligible, nowNanos);
            return this.mode;
        }

        double realFps = sourceFramesPerSecond;
        boolean rateMeetsFloor =
                AdaptiveSpatialSourceRatePolicy.sourceRateMeetsFloor(realFps, allowSteadyThirty);
        // Keep the real-source floor distinct from missing or malformed
        // cadence telemetry. The target is capped at the panel maximum; it
        // need not equal exactly twice the measured source cadence.
        if (finitePositive(realFps)
                && !rateMeetsFloor) {
            if (this.sourceBelowMinimumSinceNanos == Long.MIN_VALUE) {
                this.sourceBelowMinimumSinceNanos = nowNanos;
            }
            if (nowNanos - this.sourceBelowMinimumSinceNanos
                    >= SOURCE_FLOOR_CONFIRMATION_NANOSECONDS) {
                // A sustained source-floor fallback supersedes any older FI
                // probation quarantine. Recovery still waits for this floor
                // interval to end, the source-floor dwell, and fresh healthy
                // confirmation frames.
                this.lastSourceFloorFallbackNanos = nowNanos;
                this.lastFailedProbationNanos = Long.MIN_VALUE;
                this.recordIneligible(Reason.SOURCE_BELOW_MINIMUM, nowNanos);
            }
            // Keep current FI or recovery eligibility through short excursions
            // from an admitted source cadence. A sustained excursion still
            // enters the existing bounded real-only fallback.
            return this.mode;
        }
        this.sourceBelowMinimumSinceNanos = Long.MIN_VALUE;
        boolean retainManualCoordinator = manualSourceLeaseActive && profileAdmissionAllowed
                && this.mode == Mode.SPATIAL_FI;
        // Integer Java telemetry is rounded for display; the native scheduler
        // retains the fractional interval and accounts for panel quantization.
        if (outputTargetHz < AdaptiveSpatialSourceRatePolicy.LOW_CADENCE_TARGET_FPS
                || outputTargetHz > displayRefreshHz) {
            this.recordUnstableSourceCadence(retainManualCoordinator, nowNanos);
            return this.mode;
        }
        boolean cadenceValid = finitePositive(realFps)
                && rateMeetsFloor
                && sourceCadenceSamples >= MIN_CADENCE_SAMPLES
                && finiteNonnegative(sourceJitterRatio)
                && AdaptiveSpatialSourceRatePolicy.supportsCadenceJitter(realFps, sourceJitterRatio);

        if (allowNativeFullRateFallback && cadenceValid && realFps >= displayRefreshHz * NATIVE_FULL_RATE_FRACTION) {
            this.fullRateFrames++;
            this.eligibleFrames = 0;
            this.ineligibleFrames = 0;
            if (this.mode == Mode.SPATIAL_FI && this.fullRateFrames >= DISABLE_CONFIRMATION_FRAMES) {
                this.switchMode(Mode.REAL_ONLY, Reason.REAL_CADENCE_HEALTHY, nowNanos);
            }
            this.lastReason = Reason.REAL_CADENCE_HEALTHY;
            return this.mode;
        }
        this.fullRateFrames = 0;

        if (!cadenceValid) {
            this.recordUnstableSourceCadence(retainManualCoordinator, nowNanos);
            return this.mode;
        }

        // The floor-fallback dwell starts when FI actually switches to
        // real-only. While fallback is active, below-floor observations reset
        // eligibleFrames above, so recovery still requires 24 consecutive
        // healthy frames; they must not restart the elapsed dwell one sample
        // at a time or a long real-only period could never recover.
        if (this.mode == Mode.REAL_ONLY
                && this.lastSourceFloorFallbackNanos != Long.MIN_VALUE
                && nowNanos - this.lastSourceFloorFallbackNanos
                        < this.sourceFloorRecoveryHoldoffNanos()) {
            this.eligibleFrames = 0;
            this.lastReason = Reason.SOURCE_RECOVERY_STABILIZING;
            return this.mode;
        }

        if (!profileAdmissionAllowed) {
            // The profile controller owns this temporary real-only interval.
            // Keep the user's request intact and avoid treating PREPARING as a
            // user disable or a failed FI probation (which has a 30 s retry).
            this.eligibleFrames = 0;
            this.ineligibleFrames = 0;
            this.fullRateFrames = 0;
            if (this.mode == Mode.SPATIAL_FI) {
                this.switchMode(Mode.REAL_ONLY, Reason.PROFILE_PREPARING, nowNanos);
            } else {
                this.lastReason = Reason.PROFILE_PREPARING;
            }
            return this.mode;
        }

        if (this.mode == Mode.SPATIAL_FI) {
            if (this.fiProbationStartedAtNanos == Long.MIN_VALUE) {
                if (!sourceTicketReady) {
                    // World/renderer startup can take longer than the FI
                    // probation itself. No source ticket means there is no
                    // evidence yet that FI has stalled or missed its budget.
                    this.eligibleFrames = 0;
                    this.ineligibleFrames = 0;
                    this.lastReason = Reason.WARMING;
                    return this.mode;
                }
                this.fiProbationStartedAtNanos = nowNanos;
            }
        }

        double sourceBudgetMs = 1_000.0 / realFps;
        boolean probationWindowOpen = this.mode == Mode.SPATIAL_FI
                && this.fiProbationStartedAtNanos != Long.MIN_VALUE
                && nowNanos - this.fiProbationStartedAtNanos <= STARTUP_GRACE_NANOSECONDS;
        boolean rendererGpuMeasured = rendererGpuSamples > 0
                && finitePositive(rendererGpuMilliseconds);
        if (!rendererGpuMeasured && !probationWindowOpen) {
            this.recordIneligible(Reason.PACING_UNPROVEN, nowNanos);
            return this.mode;
        }

        // Retain the native source estimator during an intentional wait.
        // Missing FI telemetry is expected until native can offer a pair.
        if (this.mode == Mode.SPATIAL_FI
                && this.nativeCadenceWait != FrameInterpolationRuntimeStatus.Reason.NONE) {
            this.ineligibleFrames = 0;
            this.eligibleFrames = 0;
            this.lastReason = switch (this.nativeCadenceWait) {
                case WAITING_FOR_FIXED_DISPLAY_CADENCE -> Reason.WAITING_FOR_FIXED_DISPLAY_CADENCE;
                case WAITING_FOR_STEADY_SOURCE_CADENCE -> Reason.WAITING_FOR_STEADY_SOURCE_CADENCE;
                default -> Reason.WARMING;
            };
            return this.mode;
        }

        boolean fiGpuMeasured = interpolationGpuSamples >= MIN_FI_GPU_SAMPLES
                && presentationGpuSamples >= MIN_PRESENTATION_GPU_SAMPLES
                && finitePositive(interpolationGpuMilliseconds)
                && finitePositive(presentationGpuMilliseconds);
        if (this.mode == Mode.SPATIAL_FI && fiGpuMeasured) {
            this.fiGpuCostProven = true;
            this.fiGpuCostUnprovenSinceNanos = Long.MIN_VALUE;
        } else if (this.mode == Mode.SPATIAL_FI && sourceTicketReady
                && this.fiGpuCostUnprovenSinceNanos == Long.MIN_VALUE) {
            this.fiGpuCostUnprovenSinceNanos = nowNanos;
        }
        boolean staleTimingHasProgress = sourceTicketReady
                && onGlassIntervalSamples > 0
                && finiteNonnegative(presentationMissRatio)
                && finiteNonnegative(meanDrawableWaitMilliseconds)
                && backpressureDrops == 0;
        // A missing first FI timestamp is the same asynchronous telemetry
        // gap as a stale timestamp after an earlier sample. Give both cases
        // the same bounded window; the shorter startup probation must not turn
        // a temporarily empty timestamp pool into an early cost failure.
        long gpuCostUnprovenGraceNanos = GPU_COST_UNPROVEN_FALLBACK_GRACE_NANOSECONDS;
        boolean fiGpuStartupGraceOpen = probationWindowOpen && !this.fiGpuCostProven;
        boolean gpuCostUnprovenGraceOpen = this.mode == Mode.SPATIAL_FI
                && !fiGpuMeasured
                && this.fiGpuCostUnprovenSinceNanos != Long.MIN_VALUE
                && (!this.fiGpuCostProven || staleTimingHasProgress)
                && nowNanos - this.fiGpuCostUnprovenSinceNanos
                        < gpuCostUnprovenGraceNanos;
        if (gpuCostUnprovenGraceOpen) {
            // An absent/stale async timestamp is not a GPU failure. Keep the
            // optional path bounded, but do not count this as repeated
            // per-frame ineligibility while its timing sample is pending.
            this.ineligibleFrames = 0;
            this.eligibleFrames = 0;
        }
        if (this.mode == Mode.SPATIAL_FI && !fiGpuMeasured
                && !fiGpuStartupGraceOpen && !gpuCostUnprovenGraceOpen) {
            this.recordIneligible(Reason.GPU_COST_UNPROVEN, nowNanos);
            return this.mode;
        }
        boolean gpuBudgetFits;
        boolean alignedStageSamples = rendererGpuSampleAgeFrames == 0
                && interpolationGpuSampleAgeFrames == 0
                && presentationGpuSampleAgeFrames == 0;
        if (this.mode == Mode.SPATIAL_FI && fiGpuMeasured) {
            // Stage timestamps complete asynchronously and are not a paired
            // per-source measurement. Once FI has actual GPU/presentation
            // samples, use on-glass progress, misses, queue pressure, and typed
            // faults instead of vetoing on unaligned stage averages.
            gpuBudgetFits = rendererGpuMeasured;
        } else if (this.mode == Mode.REAL_ONLY) {
            if (fiGpuMeasured && alignedStageSamples) {
                double outputIntervalMs = 1_000.0 / outputTargetHz;
                gpuBudgetFits = rendererGpuMeasured
                        && rendererGpuMilliseconds <= sourceBudgetMs * ALIGNED_PROBE_RENDER_GPU_BUDGET_FRACTION
                        && interpolationGpuMilliseconds <= sourceBudgetMs * ALIGNED_PROBE_FI_GPU_BUDGET_FRACTION
                        && rendererGpuMilliseconds + interpolationGpuMilliseconds
                                <= sourceBudgetMs * ALIGNED_PROBE_COMBINED_GPU_BUDGET_FRACTION
                        && presentationGpuMilliseconds <= outputIntervalMs * ALIGNED_PROBE_OUTPUT_GPU_BUDGET_FRACTION;
            } else {
                // A renderer-only average, including the presented-callback
                // bootstrap, is not a paired source/FI queue measurement. Use
                // it to confirm timings exist; the one-second probation then
                // measures real FI progress and the native bounded queue and
                // on-glass gates decide whether the path can remain active.
                gpuBudgetFits = rendererGpuMeasured;
            }
        } else {
            gpuBudgetFits = false;
        }
        if (!gpuBudgetFits && !probationWindowOpen && !gpuCostUnprovenGraceOpen) {
            this.recordIneligible(Reason.INSUFFICIENT_GPU_HEADROOM, nowNanos);
            return this.mode;
        }

        int pacingSampleFloor = this.mode == Mode.SPATIAL_FI
                ? MIN_ACTIVE_ON_GLASS_INTERVAL_SAMPLES
                : MIN_ON_GLASS_INTERVAL_SAMPLES;
        boolean pacingMeasured = onGlassIntervalSamples >= pacingSampleFloor;
        // Keep pacing values observable and reject missing/malformed feedback,
        // but treat ordinary target misses and drawable acquisition waits as
        // scheduling input rather than per-frame mode switches. The native
        // gate retains sustained target-miss/severe-lateness circuit breakers.
        boolean pacingHealthy = pacingMeasured
                && finiteNonnegative(presentationMissRatio)
                && finiteNonnegative(meanDrawableWaitMilliseconds);
        if (this.mode == Mode.SPATIAL_FI && !pacingMeasured
                && !probationWindowOpen) {
            this.recordIneligible(Reason.PACING_UNPROVEN, nowNanos);
            return this.mode;
        }
        if (pacingMeasured && !pacingHealthy && !probationWindowOpen) {
            this.recordIneligible(Reason.PACING_UNHEALTHY, nowNanos);
            return this.mode;
        }

        // Queue pressure drops only this optional pair. Process source-floor,
        // profile, GPU-cost and pacing gates first so this transient signal
        // cannot hide a persistent failure; retry on the next source frame.
        if (backpressureDrops > 0) {
            this.recordTransientBackpressure();
            return this.mode;
        }

        this.ineligibleFrames = 0;
        this.eligibleFrames++;
        if (this.mode == Mode.REAL_ONLY) {
            boolean holdoffElapsed = this.modeChangedAtNanos == Long.MIN_VALUE
                    || nowNanos - this.modeChangedAtNanos >= MODE_HOLDOFF_NANOSECONDS;
            boolean failedProbationRetryElapsed = this.lastFailedProbationNanos == Long.MIN_VALUE
                    || nowNanos - this.lastFailedProbationNanos
                            >= FAILED_PROBATION_RETRY_HOLDOFF_NANOSECONDS;
            if (this.eligibleFrames >= ENABLE_CONFIRMATION_FRAMES
                    && holdoffElapsed && failedProbationRetryElapsed) {
                this.switchMode(Mode.SPATIAL_FI, Reason.SPATIAL_FI_ADMITTED, nowNanos);
                return this.mode;
            }
            this.lastReason = Reason.WARMING;
            return this.mode;
        }

        this.lastReason = Reason.SPATIAL_FI_ADMITTED;
        return this.mode;
    }

    public synchronized Decision currentDecision() {
        return this.decision(this.lastReason);
    }

    /** Returns the current mode without allocating a diagnostic record. */
    public synchronized Mode currentMode() {
        return this.mode;
    }

    /** Diagnostic bitmask for the gates that can still hold a real-only recovery. */
    public synchronized int recoveryGateMask(final long nowNanos) {
        if (this.mode != Mode.REAL_ONLY) {
            return 0;
        }
        int confirmationMask = this.eligibleFrames < ENABLE_CONFIRMATION_FRAMES ? 1 : 0;
        return confirmationMask | this.timedRecoveryGateMask(nowNanos);
    }

    /** The manual source cap must not spend its probation waiting out these same holds. */
    public synchronized boolean recoveryDwellElapsed(final long nowNanos) {
        return this.mode != Mode.REAL_ONLY || this.timedRecoveryGateMask(nowNanos) == 0;
    }

    private int timedRecoveryGateMask(final long nowNanos) {
        int mask = 0;
        if (this.modeChangedAtNanos != Long.MIN_VALUE
                && nowNanos - this.modeChangedAtNanos < MODE_HOLDOFF_NANOSECONDS) mask |= 2;
        if (this.lastFailedProbationNanos != Long.MIN_VALUE
                && nowNanos - this.lastFailedProbationNanos
                        < FAILED_PROBATION_RETRY_HOLDOFF_NANOSECONDS) mask |= 4;
        if (this.lastSourceFloorFallbackNanos != Long.MIN_VALUE
                && nowNanos - this.lastSourceFloorFallbackNanos
                        < this.sourceFloorRecoveryHoldoffNanos()) mask |= 8;
        return mask;
    }

    public synchronized void reset(final long nowNanos) {
        this.nativeCadenceWait = FrameInterpolationRuntimeStatus.Reason.NONE;
        this.forceRealOnly(Reason.WARMING, nowNanos);
    }

    /** Exclude an intentional source or display cadence wait from the FI probation. */
    public synchronized void observeNativeCadenceStatus(
            final FrameInterpolationRuntimeStatus status, final long nowNanos
    ) {
        if (this.mode != Mode.SPATIAL_FI) {
            this.nativeCadenceWait = FrameInterpolationRuntimeStatus.Reason.NONE;
            return;
        }
        var next = FrameInterpolationRuntimeStatus.Reason.NONE;
        if (status != null && status.state() == FrameInterpolationRuntimeStatus.State.WARMING
                && (status.reason() == FrameInterpolationRuntimeStatus.Reason.ON_GLASS_CADENCE
                    || status.reason().isIntentionalCadenceWait())) {
            next = status.reason();
        }
        if (this.nativeCadenceWait == next) return;
        if (this.nativeCadenceWait == FrameInterpolationRuntimeStatus.Reason.ON_GLASS_CADENCE) {
            // Native has finished a cooldown and qualified a new source probe.
            this.fiProbationStartedAtNanos = nowNanos;
            this.fiGpuCostUnprovenSinceNanos = Long.MIN_VALUE;
            this.fiGpuCostProven = false;
        } else if (this.nativeCadenceWait.isIntentionalCadenceWait()) {
            this.fiProbationStartedAtNanos = this.excludeIntentionalCadenceWait(
                    this.fiProbationStartedAtNanos, nowNanos);
            this.fiGpuCostUnprovenSinceNanos = this.excludeIntentionalCadenceWait(
                    this.fiGpuCostUnprovenSinceNanos, nowNanos);
        }
        this.nativeCadenceWait = next;
        if (next.isIntentionalCadenceWait()) {
            this.intentionalCadenceWaitStartedAtNanos = nowNanos;
        }
    }

    private long excludeIntentionalCadenceWait(final long startedAtNanos, final long nowNanos) {
        if (startedAtNanos == Long.MIN_VALUE) return startedAtNanos;
        long pauseStart = Math.max(startedAtNanos, this.intentionalCadenceWaitStartedAtNanos);
        long paused = Math.max(0L, nowNanos - pauseStart);
        return startedAtNanos + paused;
    }

    private void recordUnstableSourceCadence(final boolean retainManualCoordinator, final long nowNanos) {
        if (retainManualCoordinator) {
            // Native independently reprimes source history and suppresses invalid pairs.
            // Keep its ordered real presenter while Java refills cadence samples.
            // Sustained loss of healthy generated progress expires the manual lease.
            this.eligibleFrames = 0;
            this.ineligibleFrames = 0;
            this.lastReason = Reason.SOURCE_CADENCE_UNSTABLE;
        } else {
            this.recordIneligible(Reason.SOURCE_CADENCE_UNSTABLE, nowNanos);
        }
    }

    private void recordIneligible(final Reason reason, final long nowNanos) {
        this.eligibleFrames = 0;
        this.ineligibleFrames++;
        if (this.mode == Mode.SPATIAL_FI
                && this.ineligibleFrames >= DISABLE_CONFIRMATION_FRAMES) {
            this.switchMode(Mode.REAL_ONLY, reason, nowNanos);
            // A temporary source-rate dip below the hard 35-FPS floor is a
            // real-only fallback, but it should not quarantine healthy FI for
            // the full failed-probation retry delay after cadence recovers.
            if (reason != Reason.SOURCE_BELOW_MINIMUM
                    && reason != Reason.SOURCE_CADENCE_UNSTABLE
                    && reason != Reason.GPU_COST_UNPROVEN
                    && reason != Reason.PACING_UNPROVEN) {
                // Missing cadence or pacing samples are not evidence that FI
                // itself failed. Keep the ordinary mode holdoff and healthy
                // source confirmation, then let a bounded FI probation measure
                // fresh on-glass progress. Confirmed queue/health faults retain
                // the longer retry quarantine. Missing FI cost data has its own
                // two-second bound and short mode holdoff.
                this.lastFailedProbationNanos = nowNanos;
            }
        }
        this.lastReason = reason;
    }

    /**
     * A bounded native admission rejection skips this pair; it is not a
     * persistent FI failure. Retry on the next source frame without latching
     * a global mode switch or the failed-probation quarantine.
     */
    private void recordTransientBackpressure() {
        this.ineligibleFrames = 0;
        if (this.mode == Mode.REAL_ONLY) {
            this.eligibleFrames = 0;
        }
        this.lastReason = Reason.QUEUE_PRESSURE;
    }

    private void forceRealOnly(final Reason reason, final long nowNanos) {
        this.eligibleFrames = 0;
        this.ineligibleFrames = 0;
        this.fullRateFrames = 0;
        this.switchMode(Mode.REAL_ONLY, reason, nowNanos);
    }

    private void switchMode(final Mode next, final Reason reason, final long nowNanos) {
        if (this.mode != next) {
            this.mode = next;
            this.nativeCadenceWait = FrameInterpolationRuntimeStatus.Reason.NONE;
            this.modeChangedAtNanos = nowNanos;
            this.fiProbationStartedAtNanos = Long.MIN_VALUE;
            this.fiGpuCostUnprovenSinceNanos = Long.MIN_VALUE;
            this.fiGpuCostProven = false;
            this.eligibleFrames = 0;
            this.ineligibleFrames = 0;
        }
        this.lastReason = reason;
    }

    private long sourceFloorRecoveryHoldoffNanos() {
        return SOURCE_FLOOR_RECOVERY_HOLDOFF_NANOSECONDS;
    }

    /** User-visible status must reflect the FI controller's actual fallback reason. */
    public static String statusLabel(final Mode mode, final Reason reason, final int targetOutputHz) {
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(reason, "reason");
        if (mode == Mode.SPATIAL_FI && !reason.isIntentionalCadenceWait()) {
            return String.format(java.util.Locale.ROOT,
                    "FI: active — adaptive %d Hz output", targetOutputHz);
        }
        return switch (reason) {
            case USER_DISABLED -> "FI: off";
            case UNSUPPORTED -> "FI: unavailable — Spatial FI unsupported";
            case DISPLAY_SYNC_DISABLED -> "FI: disabled — VSync is off";
            case HISTORY_INVALID -> "FI: real-only — frame history invalid";
            case QUEUE_PRESSURE -> "FI: real-only — generated-frame queue pressure";
            case PRESENTATION_FAILURE -> "FI: real-only — FI presentation failed";
            case GPU_FAILURE -> "FI: real-only — FI GPU command buffer failed";
            case SUBMISSION_FAILURE -> "FI: real-only — native FI submission failed";
            case ADMISSION_FAILURE -> "FI: real-only — native FI admission failed";
            case PACING_UNPROVEN -> "FI: real-only — measuring on-glass pacing";
            case PACING_UNHEALTHY -> "FI: real-only — on-glass pacing unhealthy";
            case GPU_COST_UNPROVEN -> "FI: real-only — measuring FI GPU cost";
            case INSUFFICIENT_GPU_HEADROOM -> "FI: real-only — GPU headroom low";
            case CPU_BOUND -> "FI: real-only — CPU bound";
            case SOURCE_BELOW_MINIMUM -> "FI: real-only — source rate outside supported cadence";
            case SOURCE_RECOVERY_STABILIZING -> "FI: real-only — stabilizing source after FPS recovery";
            case SOURCE_CADENCE_UNSTABLE -> "FI: real-only — cadence samples unavailable or invalid";
            case PROFILE_PREPARING -> "FI: real-only — selected profile is preparing";
            case WAITING_FOR_FIXED_DISPLAY_CADENCE -> "FI: Waiting for source cadence to match fixed refresh";
            case WAITING_FOR_STEADY_SOURCE_CADENCE -> "FI: Waiting for a steady 30 FPS source";
            case REAL_CADENCE_HEALTHY -> "FI: real-only — source cadence is already high";
            case SPATIAL_FI_ADMITTED -> String.format(java.util.Locale.ROOT,
                    "FI: active — adaptive %d Hz output", targetOutputHz);
            case WARMING -> "FI: warming — measuring source and presentation cadence";
        };
    }

    private Decision decision(final Reason reason) {
        return new Decision(this.mode, reason, this.eligibleFrames);
    }

    private static boolean finitePositive(final double value) {
        return Double.isFinite(value) && value > 0.0;
    }

    private static boolean finiteNonnegative(final double value) {
        return Double.isFinite(value) && value >= 0.0;
    }
}
