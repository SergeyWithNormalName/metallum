package com.metallum.client.renderer.interpolation;

import java.util.Objects;

/**
 * Derives the Spatial FI output cadence from the measured source stream.
 * It never changes Minecraft's frame-rate option: generated work is admitted
 * against the user's actual source cadence and the display maximum.
 */
public final class AdaptiveSpatialSourceRatePolicy {
    public enum Phase { REAL_ONLY, PREPARING_SOURCE_60, FI_SERVICE, REAL_120_PROBE }
    public enum Reason {
        USER_DISABLED, UNSUPPORTED, DISPLAY_SYNC_DISABLED, GENERATION_UNSTABLE,
        TARGET_60, TARGET_60_FALLBACK, USER_SOURCE_CAP_60, USER_CAP_BLOCKS_REAL_120_PROBE,
        REAL_120_HEALTHY, WAITING_FOR_DRS_FLOOR, SOURCE_BELOW_MINIMUM, SOURCE_CADENCE_UNSTABLE, CPU_BOUND,
        GPU_BUDGET_UNPROVEN, INSUFFICIENT_GPU_HEADROOM, WAITING_FOR_STABLE_SOURCE,
        PREPARING_60_REAL, SOURCE_60_READY, FI_PROBATION, FI_SERVICE,
        PROBE_WAITING_FOR_HEADROOM, FI_FAILED_CAP_RESTORED, PROBING_120_REAL,
        REAL_120_RECOVERED, PROBE_FAILED_CAP_RESTORED, USER_LIMIT_CHANGED
    }

    public record Observation(
            boolean requested, boolean supported, boolean displaySyncEnabled,
            int displayRefreshHz, int requestedOutputHz, int userFrameLimit,
            double sourceFramesPerSecond, double sourceJitterRatio, int sourceCadenceSamples,
            double rendererGpuMilliseconds, int rendererGpuSamples, int rendererGpuSampleAgeFrames,
            double cpuFrameMilliseconds, boolean drsAtMinimumScale,
            boolean rendererGenerationStable, boolean historyValid,
            boolean frameInterpolationCandidateActive
    ) {
        public Observation {
            if (displayRefreshHz < 0 || requestedOutputHz < 0
                    || userFrameLimit < -1 || sourceCadenceSamples < 0
                    || rendererGpuSamples < 0 || rendererGpuSampleAgeFrames < 0) {
                throw new IllegalArgumentException("invalid adaptive source-rate observation");
            }
        }
    }

    public record Decision(
            Phase phase, Reason reason, int targetOutputHz, int requestedOutputHz,
            boolean sourceLimitActive, boolean allowFrameInterpolation
    ) {
        public Decision {
            Objects.requireNonNull(phase, "phase");
            Objects.requireNonNull(reason, "reason");
            if (targetOutputHz < 0 || requestedOutputHz < 0) {
                throw new IllegalArgumentException("invalid adaptive Spatial FI target");
            }
            if (sourceLimitActive) {
                throw new IllegalArgumentException("adaptive FI must not override the user's source cap");
            }
        }
    }

    /** Compatibility constant only; the adaptive policy no longer applies this cap. */
    public static final int TEMPORARY_SOURCE_LIMIT_HZ = 60;
    public static final int QUALIFYING_CADENCE_FRAMES = 24;
    public static final int PREPARATION_CADENCE_FRAMES = 24;
    public static final int FI_FAILURE_CONFIRMATION_FRAMES = 3;
    public static final int MIN_CADENCE_SAMPLES = 8;
    public static final int REAL_120_MIN_FPS = 108;
    public static final long SOURCE_PREPARATION_DEADLINE_NANOSECONDS = 3_000_000_000L;
    public static final long FI_ADMISSION_DEADLINE_NANOSECONDS = 3_000_000_000L;
    public static final long FI_SERVICE_DWELL_NANOSECONDS = 45_000_000_000L;
    public static final long REAL_PROBE_DEADLINE_NANOSECONDS = 3_000_000_000L;
    public static final long RETRY_HOLDOFF_NANOSECONDS = 30_000_000_000L;
    public static final double AUTO_SOURCE_GPU_BUDGET_FRACTION = 0.38;
    public static final double AUTO_SOURCE_CPU_LIMIT_MILLISECONDS = 11.0;
    public static final double REAL_120_PROBE_CPU_BUDGET_FRACTION = 0.82;
    public static final double MIN_SOURCE_FPS = 35.0;
    static final int LOW_CADENCE_TARGET_FPS = 60;
    private static final double LOW_CADENCE_SOURCE_FPS = LOW_CADENCE_TARGET_FPS / 2.0;
    private static final double LOW_CADENCE_SOURCE_TOLERANCE_FPS = 0.6;
    private static final double LOW_CADENCE_MAX_JITTER_RATIO = 0.12;

    private int requestedOutputHz = 120;
    private int lastTargetOutputHz = 120;
    private Reason lastReason = Reason.USER_DISABLED;

    public synchronized Decision update(final Observation observation, final long nowNanos) {
        Objects.requireNonNull(observation, "observation");
        this.requestedOutputHz = observation.requestedOutputHz();
        boolean allowSteadyThirty = observation.userFrameLimit() == 30;
        int target = derivedOutputTarget(observation.sourceFramesPerSecond(),
                observation.displayRefreshHz(), allowSteadyThirty);
        this.lastTargetOutputHz = target;
        Reason reason;
        boolean allow = false;
        if (!observation.requested()) reason = Reason.USER_DISABLED;
        else if (!observation.supported() || observation.displayRefreshHz() < 2 * MIN_SOURCE_FPS) reason = Reason.UNSUPPORTED;
        else if (!observation.displaySyncEnabled()) reason = Reason.DISPLAY_SYNC_DISABLED;
        else if (!observation.rendererGenerationStable() || !observation.historyValid()) {
            reason = Reason.GENERATION_UNSTABLE;
        } else if (Double.isFinite(observation.sourceFramesPerSecond())
                && !sourceRateMeetsFloor(observation.sourceFramesPerSecond(), allowSteadyThirty)) {
            reason = Reason.SOURCE_BELOW_MINIMUM;
        } else if (!Double.isFinite(observation.sourceFramesPerSecond())
                || observation.sourceCadenceSamples() < MIN_CADENCE_SAMPLES
                || !Double.isFinite(observation.sourceJitterRatio())
                || observation.sourceJitterRatio() < 0.0
                || !supportsCadenceJitter(
                        observation.sourceFramesPerSecond(), observation.sourceJitterRatio())) {
            reason = Reason.SOURCE_CADENCE_UNSTABLE;
        } else if (target < LOW_CADENCE_TARGET_FPS) {
            reason = Reason.SOURCE_BELOW_MINIMUM;
        } else {
            allow = true;
            reason = Reason.FI_SERVICE;
        }
        this.lastReason = reason;
        return new Decision(Phase.REAL_ONLY, reason, target, this.requestedOutputHz, false, allow);
    }

    public synchronized Decision currentDecision(final int displayRefreshHz) {
        int target = displayRefreshHz > 0 ? Math.min(this.lastTargetOutputHz, displayRefreshHz)
                : this.lastTargetOutputHz;
        return new Decision(Phase.REAL_ONLY, this.lastReason, target, this.requestedOutputHz, false, false);
    }

    public synchronized void reset() {
        this.lastReason = Reason.USER_DISABLED;
        this.lastTargetOutputHz = this.requestedOutputHz;
    }

    public static int derivedOutputTarget(final double sourceFps, final int displayMaximumFps) {
        return derivedOutputTarget(sourceFps, displayMaximumFps, false);
    }

    static int derivedOutputTarget(
            final double sourceFps, final int displayMaximumFps, final boolean allowSteadyThirty
    ) {
        if (!Double.isFinite(sourceFps) || sourceFps <= 0.0 || displayMaximumFps <= 0) return 0;
        long doubled = allowSteadyThirty && isLowCadenceSourceRate(sourceFps)
                ? LOW_CADENCE_TARGET_FPS : Math.round(sourceFps * 2.0);
        return (int) Math.min(Math.min(doubled, Integer.MAX_VALUE), displayMaximumFps);
    }

    static boolean sourceRateMeetsFloor(final double sourceFps, final boolean allowSteadyThirty) {
        return sourceFps >= MIN_SOURCE_FPS || (allowSteadyThirty && isLowCadenceSourceRate(sourceFps));
    }

    static boolean isLowCadenceSourceRate(final double sourceFps) {
        return sourceFps >= LOW_CADENCE_SOURCE_FPS - LOW_CADENCE_SOURCE_TOLERANCE_FPS
                && sourceFps <= LOW_CADENCE_SOURCE_FPS + LOW_CADENCE_SOURCE_TOLERANCE_FPS;
    }

    static boolean supportsCadenceJitter(final double sourceFps, final double sourceJitterRatio) {
        return !isLowCadenceSourceRate(sourceFps)
                || sourceJitterRatio <= LOW_CADENCE_MAX_JITTER_RATIO;
    }
}
