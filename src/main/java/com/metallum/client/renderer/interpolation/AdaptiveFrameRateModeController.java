package com.metallum.client.renderer.interpolation;

import com.metallum.client.metalfx.MetallumDrsController;

/**
 * Small render-thread policy for the three high-level pacing profiles. It uses
 * existing completed GPU/CPU telemetry and brackets rare Spatial extent changes
 * with a real-only resize/re-prime interval.
 */
public final class AdaptiveFrameRateModeController {
    public enum Phase {
        MANUAL, NO_GENERATION, PREPARING, MAXIMUM_FI, STABLE_DRS, FI_PREPARING, STABLE_FI,
        RESCALING, RESIZE_SETTLING, REAL_ONLY_PROBE
    }

    // Initial transition defaults; tune from controlled runtime evidence, not FPS estimates alone.
    public static final int MAX_GPU_SAMPLE_AGE_FRAMES = 24;
    public static final int MIN_CADENCE_SAMPLES = 8;
    public static final long DRS_SETTLE_NANOSECONDS = 750_000_000L;
    public static final long BELOW_TARGET_CONFIRMATION_NANOSECONDS = 1_000_000_000L;
    public static final long HEADROOM_CONFIRMATION_NANOSECONDS = 2_000_000_000L;
    public static final long NATIVE_FULL_RATE_CONFIRMATION_NANOSECONDS = 1_000_000_000L;
    public static final long SCALE_PRESSURE_CONFIRMATION_NANOSECONDS = 500_000_000L;
    public static final long SCALE_HEADROOM_CONFIRMATION_NANOSECONDS = 2_000_000_000L;
    public static final long NO_CHANGE_RESCALE_HOLDOFF_NANOSECONDS = 5_000_000_000L;
    public static final long FAILED_PROBE_HOLDOFF_NANOSECONDS = 15_000_000_000L;
    /** Preserve a brief telemetry gap, then fail open from FI to DRS. */
    public static final long TELEMETRY_STALE_FI_GRACE_NANOSECONDS = 1_000_000_000L;
    /** Match the measured source-rate policy before leaving an active FI path. */
    public static final long SOURCE_FLOOR_FALLBACK_CONFIRMATION_NANOSECONDS = 1_000_000_000L;
    /** Match the native source-floor recovery dwell before asking for FI again. */
    public static final long SOURCE_FLOOR_RECOVERY_HOLDOFF_NANOSECONDS = 2_000_000_000L;
    public static final int REAL_ONLY_PROBE_FRAMES = 8;
    public static final double HEADROOM_FRACTION = 0.90;
    public static final double DRS_HIGH_BUDGET_FRACTION = 0.93;
    public static final double DRS_LOW_BUDGET_FRACTION = 0.81;
    public static final double STABLE_TARGET_FPS = 60.0;

    private FrameRateMode mode = FrameRateMode.MANUAL;
    private Phase phase = Phase.MANUAL;
    private float lastScale = Float.NaN;
    private long scaleStableSinceNanos = Long.MIN_VALUE;
    private long belowTargetSinceNanos = Long.MIN_VALUE;
    private long nativeFullRateSinceNanos = Long.MIN_VALUE;
    private long headroomSinceNanos = Long.MIN_VALUE;
    private long scalePressureSinceNanos = Long.MIN_VALUE;
    private long scaleHeadroomSinceNanos = Long.MIN_VALUE;
    private long rescaleStartedNanos = Long.MIN_VALUE;
    private long scaleTransitionRetryAfterNanos = Long.MIN_VALUE;
    private boolean controlledScaleTransitionForSmoke;
    private Phase rescaleResumePhase = Phase.PREPARING;
    private boolean rescaleExtentChanged;
    private long lastFailedProbeNanos = Long.MIN_VALUE;
    private long telemetryStaleSinceNanos = Long.MIN_VALUE;
    private long sourceBelowFloorSinceNanos = Long.MIN_VALUE;
    private long sourceFloorRecoverySinceNanos = Long.MIN_VALUE;
    private boolean sourceFloorRecoveryRequired;
    private int probeFramesRemaining;
    private int panelRefreshHz;
    private int sourceLimitHz;
    private int drsTargetHz;

    /** Allocation-free; call once per render source frame. */
    public synchronized void update(
            final FrameRateMode selectedMode,
            final int actualPanelRefreshHz,
            final int userFrameLimit,
            final boolean displaySyncEnabled,
            final boolean frameInterpolationSupported,
            final boolean rendererGenerationStable,
            final double sourceFramesPerSecond,
            final int sourceCadenceSamples,
            final double gpuMilliseconds,
            final int gpuSamples,
            final int gpuSampleAgeFrames,
            final double cpuFrameMilliseconds,
            final float currentScale,
            final float minimumScale,
            final double interpolationAndPresentationGpuMilliseconds,
            final long nowNanos
    ) {
        update(selectedMode, actualPanelRefreshHz, actualPanelRefreshHz, userFrameLimit,
                displaySyncEnabled, frameInterpolationSupported, rendererGenerationStable,
                sourceFramesPerSecond, sourceCadenceSamples, gpuMilliseconds, gpuSamples,
                gpuSampleAgeFrames, cpuFrameMilliseconds, currentScale, minimumScale,
                interpolationAndPresentationGpuMilliseconds, nowNanos);
    }

    public synchronized void update(
            final FrameRateMode selectedMode,
            final int actualPanelRefreshHz,
            final int requestedOutputHz,
            final int userFrameLimit,
            final boolean displaySyncEnabled,
            final boolean frameInterpolationSupported,
            final boolean rendererGenerationStable,
            final double sourceFramesPerSecond,
            final int sourceCadenceSamples,
            final double gpuMilliseconds,
            final int gpuSamples,
            final int gpuSampleAgeFrames,
            final double cpuFrameMilliseconds,
            final float currentScale,
            final float minimumScale,
            final double interpolationAndPresentationGpuMilliseconds,
            final long nowNanos
    ) {
        FrameRateMode normalized = selectedMode == null ? FrameRateMode.MANUAL : selectedMode;
        if (this.mode != normalized) {
            resetForMode(normalized, actualPanelRefreshHz, currentScale, nowNanos);
        }
        if (actualPanelRefreshHz > 0 && this.panelRefreshHz != actualPanelRefreshHz) {
            this.panelRefreshHz = actualPanelRefreshHz;
            if (this.mode == FrameRateMode.MAXIMUM_SMOOTHNESS
                    && this.phase == Phase.MAXIMUM_FI
                    && !fiPathAvailable(displaySyncEnabled, frameInterpolationSupported, actualPanelRefreshHz)) {
                this.phase = Phase.PREPARING;
                this.scaleStableSinceNanos = nowNanos;
            }
        }
        this.sourceLimitHz = 0;
        this.drsTargetHz = 0;
        if (this.mode == FrameRateMode.MANUAL) {
            this.phase = Phase.MANUAL;
            return;
        }
        if (this.mode == FrameRateMode.NO_GENERATION || this.mode == FrameRateMode.BALANCE) {
            this.phase = Phase.NO_GENERATION;
            return;
        }
        if (this.mode == FrameRateMode.MAXIMUM_SMOOTHNESS) {
            int halfRefresh = actualPanelRefreshHz > 0 ? Math.min(actualPanelRefreshHz, requestedOutputHz) / 2 : 0;
            int profileTarget = capToUserLimit(halfRefresh, userFrameLimit);
            boolean profileDisplaySupported = fiPathAvailable(
                    displaySyncEnabled, frameInterpolationSupported, actualPanelRefreshHz
            ) && profileTarget > 0;
            // The source cadence cap belongs to the selected profile. FI can
            // temporarily leave MAXIMUM_FI while telemetry or the Spatial
            // extent is being re-primed; that must not change presentation pacing.
            this.sourceLimitHz = profileDisplaySupported ? profileTarget : 0;
        }

        float scale = Float.isFinite(currentScale) ? currentScale : 1.0f;
        boolean scaleChanged = !Float.isFinite(this.lastScale) || Math.abs(scale - this.lastScale) > 0.005f;
        if (scaleChanged) {
            this.lastScale = scale;
            this.scaleStableSinceNanos = nowNanos;
            if (this.phase == Phase.RESCALING || this.phase == Phase.RESIZE_SETTLING) {
                this.rescaleExtentChanged = true;
                if (this.phase == Phase.RESCALING) {
                    this.phase = Phase.RESIZE_SETTLING;
                }
            }
        }

        boolean telemetryFresh = rendererGenerationStable
                && sourceCadenceSamples >= MIN_CADENCE_SAMPLES
                && gpuSamples >= MIN_CADENCE_SAMPLES
                && gpuSampleAgeFrames >= 0
                && gpuSampleAgeFrames <= MAX_GPU_SAMPLE_AGE_FRAMES
                && Double.isFinite(sourceFramesPerSecond)
                && Double.isFinite(gpuMilliseconds) && gpuMilliseconds > 0.0;
        boolean staleGraceExpired = updateTelemetryFreshness(telemetryFresh, nowNanos);
        boolean allowSteadyThirty = this.mode == FrameRateMode.MAXIMUM_SMOOTHNESS
                && (userFrameLimit == 30 || this.sourceLimitHz == 30);
        boolean sourceFloorReady = updateSourceFloor(
                telemetryFresh, sourceFramesPerSecond, allowSteadyThirty, nowNanos
        );
        boolean persistentSourceBelowFloor = isPersistentSourceBelowFloor(
                telemetryFresh, sourceFramesPerSecond, allowSteadyThirty, nowNanos
        );

        if (this.mode == FrameRateMode.MAXIMUM_SMOOTHNESS) {
            int halfRefresh = actualPanelRefreshHz > 0 ? Math.min(actualPanelRefreshHz, requestedOutputHz) / 2 : 0;
            int target = capToUserLimit(halfRefresh, userFrameLimit);
            boolean fiAvailable = fiPathAvailable(
                    displaySyncEnabled, frameInterpolationSupported, actualPanelRefreshHz
            ) && AdaptiveSpatialSourceRatePolicy.sourceRateMeetsFloor(target, allowSteadyThirty);
            this.drsTargetHz = fiAvailable
                    ? target
                    : userFrameLimit > 0 ? userFrameLimit : (int) STABLE_TARGET_FPS;
            if (staleGraceExpired && this.phase == Phase.MAXIMUM_FI) {
                // Drop the stale FI phase and frozen spatial extent; the profile-owned
                // source cap remains independent of FI telemetry and admission.
                this.phase = Phase.PREPARING;
                this.scaleStableSinceNanos = nowNanos;
                this.sourceFloorRecoveryRequired = true;
                this.sourceFloorRecoverySinceNanos = Long.MIN_VALUE;
                clearFiTransitionEvidence();
                return;
            }
            if (this.phase == Phase.MAXIMUM_FI && persistentSourceBelowFloor) {
                // A short dip may be normal variation. A confirmed under-floor source
                // returns to DRS and must recover through the native source-floor dwell.
                this.phase = Phase.PREPARING;
                this.scaleStableSinceNanos = nowNanos;
                clearFiTransitionEvidence();
                return;
            }
            if (this.phase == Phase.MAXIMUM_FI && !fiAvailable) {
                this.phase = Phase.PREPARING;
                this.scaleStableSinceNanos = nowNanos;
            }
            if (!fiAvailable && (this.phase == Phase.RESCALING || this.phase == Phase.RESIZE_SETTLING)) {
                this.phase = Phase.PREPARING;
                clearScaleTransition();
            }
            if (this.phase == Phase.RESCALING || this.phase == Phase.RESIZE_SETTLING) {
                if (!finishScaleTransition(telemetryFresh, rendererGenerationStable, nowNanos)) return;
            }
            if (this.phase == Phase.MAXIMUM_FI) {
                updateMaximumSmoothnessScalePolicy(
                        telemetryFresh, scale, minimumScale, gpuMilliseconds,
                        interpolationAndPresentationGpuMilliseconds, nowNanos
                );
                return;
            }
            if (this.phase != Phase.MAXIMUM_FI) {
                this.phase = Phase.PREPARING;
                if (fiAvailable && telemetryFresh && sourceFloorReady
                        && this.scaleStableSinceNanos != Long.MIN_VALUE
                        && nowNanos - this.scaleStableSinceNanos >= DRS_SETTLE_NANOSECONDS) {
                    this.phase = Phase.MAXIMUM_FI;
                }
            }
            if (this.phase == Phase.MAXIMUM_FI) {
                this.scalePressureSinceNanos = Long.MIN_VALUE;
                this.scaleHeadroomSinceNanos = Long.MIN_VALUE;
            }
            return;
        }

        this.drsTargetHz = Math.min((int) STABLE_TARGET_FPS,
                userFrameLimit > 0 ? userFrameLimit : (int) STABLE_TARGET_FPS);
        if (staleGraceExpired && (this.phase == Phase.FI_PREPARING
                || this.phase == Phase.STABLE_FI || this.phase == Phase.REAL_ONLY_PROBE)) {
            // Native cadence/history checks remain authoritative. If Java-side telemetry
            // stays unknown beyond the grace, stop holding FI and let DRS recover.
            this.phase = Phase.STABLE_DRS;
            this.sourceFloorRecoveryRequired = true;
            this.sourceFloorRecoverySinceNanos = Long.MIN_VALUE;
            clearFiTransitionEvidence();
            return;
        }
        if (this.phase == Phase.FI_PREPARING) {
            if (!fiPathAvailable(displaySyncEnabled, frameInterpolationSupported, actualPanelRefreshHz)) {
                this.phase = Phase.STABLE_DRS;
                this.belowTargetSinceNanos = Long.MIN_VALUE;
                return;
            }
            // Keep the Spatial extent fixed while a transient cadence/history gap
            // is being re-primed. The native scheduler may temporarily route
            // REAL_ONLY, but resizing here would invalidate the same history and
            // restart the admission window.
            if (!telemetryFresh) return;
            if (sourceFramesPerSecond >= STABLE_TARGET_FPS || persistentSourceBelowFloor) {
                this.phase = Phase.STABLE_DRS;
                this.belowTargetSinceNanos = Long.MIN_VALUE;
                return;
            }
            if (!sourceFloorReady) return;
            boolean gpuLimitedAtFloor = scale <= minimumScale + 0.005f
                    && projectedNativeGpuMilliseconds(gpuMilliseconds, scale)
                            > 1_000.0 / STABLE_TARGET_FPS;
            boolean cpuLimited = Double.isFinite(cpuFrameMilliseconds)
                    && cpuFrameMilliseconds > 1_000.0 / STABLE_TARGET_FPS;
            if (!gpuLimitedAtFloor && !cpuLimited) {
                this.phase = Phase.STABLE_DRS;
                this.belowTargetSinceNanos = Long.MIN_VALUE;
                return;
            }
            if (this.scaleStableSinceNanos != Long.MIN_VALUE
                    && nowNanos - this.scaleStableSinceNanos >= DRS_SETTLE_NANOSECONDS) {
                this.phase = Phase.STABLE_FI;
                this.belowTargetSinceNanos = Long.MIN_VALUE;
                this.headroomSinceNanos = Long.MIN_VALUE;
            }
            return;
        }

        if (this.phase == Phase.STABLE_DRS) {
            if (!telemetryFresh || sourceFramesPerSecond >= STABLE_TARGET_FPS) {
                this.belowTargetSinceNanos = Long.MIN_VALUE;
                return;
            }
            if (userFrameLimit > 0 && userFrameLimit <= STABLE_TARGET_FPS) {
                this.belowTargetSinceNanos = Long.MIN_VALUE;
                return;
            }
            if (this.belowTargetSinceNanos == Long.MIN_VALUE) {
                this.belowTargetSinceNanos = nowNanos;
                return;
            }
            boolean gpuLimitedAtFloor = scale <= minimumScale + 0.005f
                    && projectedNativeGpuMilliseconds(gpuMilliseconds, scale)
                            > 1_000.0 / STABLE_TARGET_FPS;
            boolean cpuLimited = Double.isFinite(cpuFrameMilliseconds)
                    && cpuFrameMilliseconds > 1_000.0 / STABLE_TARGET_FPS;
            if (nowNanos - this.belowTargetSinceNanos >= BELOW_TARGET_CONFIRMATION_NANOSECONDS
                    && (gpuLimitedAtFloor || cpuLimited)
                    && sourceFloorReady
                    && fiPathAvailable(displaySyncEnabled, frameInterpolationSupported, actualPanelRefreshHz)) {
                if (this.scaleStableSinceNanos != Long.MIN_VALUE
                        && nowNanos - this.scaleStableSinceNanos >= DRS_SETTLE_NANOSECONDS) {
                    this.phase = Phase.STABLE_FI;
                    this.belowTargetSinceNanos = Long.MIN_VALUE;
                    this.headroomSinceNanos = Long.MIN_VALUE;
                } else {
                    this.phase = Phase.FI_PREPARING;
                }
            }
            return;
        }

        if (this.phase == Phase.RESCALING || this.phase == Phase.RESIZE_SETTLING) {
            if (!fiPathAvailable(displaySyncEnabled, frameInterpolationSupported, actualPanelRefreshHz)) {
                this.phase = Phase.STABLE_DRS;
                clearScaleTransition();
                return;
            }
            if (!finishScaleTransition(telemetryFresh, rendererGenerationStable, nowNanos)) return;
        }

        if ((this.phase == Phase.STABLE_FI || this.phase == Phase.REAL_ONLY_PROBE)
                && persistentSourceBelowFloor) {
            this.phase = Phase.STABLE_DRS;
            clearFiTransitionEvidence();
            return;
        }

        if (this.phase == Phase.STABLE_FI) {
            boolean scaleRetryReady = this.scaleTransitionRetryAfterNanos == Long.MIN_VALUE
                    || nowNanos >= this.scaleTransitionRetryAfterNanos;
            if (scaleRetryReady && telemetryFresh && scale > minimumScale + 0.005f
                    && gpuMilliseconds > (1_000.0 / STABLE_TARGET_FPS) * DRS_HIGH_BUDGET_FRACTION) {
                if (this.scalePressureSinceNanos == Long.MIN_VALUE) {
                    this.scalePressureSinceNanos = nowNanos;
                } else if (nowNanos - this.scalePressureSinceNanos
                        >= SCALE_PRESSURE_CONFIRMATION_NANOSECONDS) {
                    beginScaleTransition(Phase.STABLE_FI, nowNanos);
                    return;
                }
            } else {
                this.scalePressureSinceNanos = Long.MIN_VALUE;
            }
            boolean nativeFullRate = telemetryFresh && actualPanelRefreshHz > 0
                    && sourceFramesPerSecond >= actualPanelRefreshHz * 0.90;
            if (nativeFullRate) {
                if (this.nativeFullRateSinceNanos == Long.MIN_VALUE) {
                    this.nativeFullRateSinceNanos = nowNanos;
                } else if (nowNanos - this.nativeFullRateSinceNanos
                        >= NATIVE_FULL_RATE_CONFIRMATION_NANOSECONDS) {
                // The existing FI policy also recognizes sustained native
                // full-refresh cadence. Continue in native DRS and restore
                // scale gradually rather than holding the generated path.
                    this.phase = Phase.STABLE_DRS;
                    this.belowTargetSinceNanos = Long.MIN_VALUE;
                    this.headroomSinceNanos = Long.MIN_VALUE;
                    this.nativeFullRateSinceNanos = Long.MIN_VALUE;
                    this.scalePressureSinceNanos = Long.MIN_VALUE;
                    return;
                }
            } else {
                this.nativeFullRateSinceNanos = Long.MIN_VALUE;
            }
            boolean headroom = telemetryFresh
                    && sourceFramesPerSecond >= STABLE_TARGET_FPS
                    && projectedNativeGpuMilliseconds(gpuMilliseconds, scale)
                            <= (1_000.0 / STABLE_TARGET_FPS) * HEADROOM_FRACTION
                    && Double.isFinite(cpuFrameMilliseconds)
                    && cpuFrameMilliseconds <= (1_000.0 / STABLE_TARGET_FPS) * HEADROOM_FRACTION;
            if (!headroom || !fiPathAvailable(
                    displaySyncEnabled, frameInterpolationSupported, actualPanelRefreshHz)) {
                this.headroomSinceNanos = Long.MIN_VALUE;
                if (!fiPathAvailable(displaySyncEnabled, frameInterpolationSupported, actualPanelRefreshHz)) {
                    this.phase = Phase.STABLE_DRS;
                }
                return;
            }
            if (this.headroomSinceNanos == Long.MIN_VALUE) {
                this.headroomSinceNanos = nowNanos;
                return;
            }
            boolean retryReady = this.lastFailedProbeNanos == Long.MIN_VALUE
                    || nowNanos - this.lastFailedProbeNanos >= FAILED_PROBE_HOLDOFF_NANOSECONDS;
            if (retryReady && nowNanos - this.headroomSinceNanos >= HEADROOM_CONFIRMATION_NANOSECONDS) {
                this.phase = Phase.REAL_ONLY_PROBE;
                this.probeFramesRemaining = REAL_ONLY_PROBE_FRAMES;
                this.headroomSinceNanos = Long.MIN_VALUE;
            }
            return;
        }

        if (this.phase == Phase.REAL_ONLY_PROBE) {
            // Count only fresh source/GPU observations. A stale frame cannot prove
            // that the real-only recovery probe has completed.
            if (!telemetryFresh || !sourceFloorReady) return;
            if (this.probeFramesRemaining > 0) this.probeFramesRemaining--;
            if (this.probeFramesRemaining == 0) {
                boolean recovered = telemetryFresh
                        && sourceFramesPerSecond >= STABLE_TARGET_FPS
                        && projectedNativeGpuMilliseconds(gpuMilliseconds, scale)
                                <= (1_000.0 / STABLE_TARGET_FPS) * HEADROOM_FRACTION
                        && Double.isFinite(cpuFrameMilliseconds)
                        && cpuFrameMilliseconds <= (1_000.0 / STABLE_TARGET_FPS) * HEADROOM_FRACTION;
                if (recovered) {
                    this.phase = Phase.STABLE_DRS;
                    this.belowTargetSinceNanos = Long.MIN_VALUE;
                } else {
                    this.phase = Phase.STABLE_FI;
                    this.lastFailedProbeNanos = nowNanos;
                }
            }
            return;
        }

        // Any future/unknown profile state fails closed to the DRS-only path.
        this.phase = Phase.STABLE_DRS;
    }

    public synchronized boolean frameInterpolationRequested() {
        return this.phase == Phase.MAXIMUM_FI
                || this.phase == Phase.STABLE_FI;
    }

    public synchronized boolean freezeResolution() {
        return this.controlledScaleTransitionForSmoke
                || this.phase == Phase.MAXIMUM_FI
                || this.phase == Phase.FI_PREPARING
                || this.phase == Phase.STABLE_FI
                || this.phase == Phase.RESIZE_SETTLING
                || this.phase == Phase.REAL_ONLY_PROBE;
    }

    public synchronized int sourceLimitHz() {
        return this.sourceLimitHz;
    }

    /** Returns the profile cap only during active foreground gameplay. */
    public synchronized int sourceLimitHz(final boolean activeGameplay) {
        return activeGameplay && this.mode == FrameRateMode.MAXIMUM_SMOOTHNESS
                ? this.sourceLimitHz : 0;
    }

    /** Pure foreground-gameplay gate shared with the runtime cap and CPU tests. */
    public static boolean isForegroundGameplay(
            final boolean hasWorld,
            final boolean hasPlayer,
            final boolean windowActive,
            final boolean paused
    ) {
        return hasWorld && hasPlayer && windowActive && !paused;
    }

    public synchronized int drsTargetHz() {
        return this.drsTargetHz;
    }

    public synchronized Phase phase() {
        return this.phase;
    }

    /** Arms one harness-only real-only resize interval while a profile FI phase is active. */
    public synchronized boolean beginControlledScaleTransitionForSmoke(final long nowNanos) {
        return beginControlledScaleTransitionForSmoke(FrameRateProfileSmokeStimulus.enabled(), nowNanos);
    }

    synchronized boolean beginControlledScaleTransitionForSmoke(
            final boolean smokeEnabled,
            final long nowNanos
    ) {
        if (!smokeEnabled
                || (this.phase != Phase.MAXIMUM_FI && this.phase != Phase.STABLE_FI)) {
            return false;
        }
        beginScaleTransition(this.phase, nowNanos);
        this.controlledScaleTransitionForSmoke = true;
        return true;
    }

    public synchronized void reset() {
        resetForMode(FrameRateMode.MANUAL, 0, 1.0f, System.nanoTime());
    }

    private void resetForMode(
            final FrameRateMode nextMode,
            final int refreshHz,
            final float currentScale,
            final long nowNanos
    ) {
        this.mode = nextMode;
        this.controlledScaleTransitionForSmoke = false;
        this.phase = switch (nextMode) {
            case MANUAL -> Phase.MANUAL;
            case BALANCE, NO_GENERATION -> Phase.NO_GENERATION;
            case MAXIMUM_SMOOTHNESS -> Phase.PREPARING;
            case STABLE_FPS -> Phase.STABLE_DRS;
        };
        this.panelRefreshHz = refreshHz;
        this.lastScale = Float.isFinite(currentScale) ? currentScale : 1.0f;
        this.scaleStableSinceNanos = nowNanos;
        this.belowTargetSinceNanos = Long.MIN_VALUE;
        this.nativeFullRateSinceNanos = Long.MIN_VALUE;
        this.headroomSinceNanos = Long.MIN_VALUE;
        this.scalePressureSinceNanos = Long.MIN_VALUE;
        this.scaleHeadroomSinceNanos = Long.MIN_VALUE;
        this.rescaleStartedNanos = Long.MIN_VALUE;
        this.scaleTransitionRetryAfterNanos = Long.MIN_VALUE;
        this.rescaleResumePhase = Phase.PREPARING;
        this.rescaleExtentChanged = false;
        this.lastFailedProbeNanos = Long.MIN_VALUE;
        this.telemetryStaleSinceNanos = Long.MIN_VALUE;
        this.sourceBelowFloorSinceNanos = Long.MIN_VALUE;
        this.sourceFloorRecoverySinceNanos = Long.MIN_VALUE;
        this.sourceFloorRecoveryRequired = false;
        this.probeFramesRemaining = 0;
        this.sourceLimitHz = 0;
        this.drsTargetHz = 0;
    }

    private static boolean fiPathAvailable(
            final boolean displaySyncEnabled,
            final boolean frameInterpolationSupported,
            final int refreshHz
    ) {
        return displaySyncEnabled && frameInterpolationSupported && refreshHz >= 70;
    }

    private static int capToUserLimit(final int panelCap, final int userLimit) {
        if (panelCap <= 0) return 0;
        return userLimit > 0 ? Math.min(panelCap, userLimit) : panelCap;
    }

    private static double projectedNativeGpuMilliseconds(final double measuredGpuMilliseconds, final float scale) {
        if (!Double.isFinite(measuredGpuMilliseconds) || measuredGpuMilliseconds <= 0.0) {
            return Double.NaN;
        }
        double safeScale = Math.max(0.40, Math.min(1.0, scale));
        return measuredGpuMilliseconds / (safeScale * safeScale);
    }

    private boolean updateTelemetryFreshness(final boolean telemetryFresh, final long nowNanos) {
        if (telemetryFresh) {
            this.telemetryStaleSinceNanos = Long.MIN_VALUE;
            return false;
        }
        if (this.telemetryStaleSinceNanos == Long.MIN_VALUE || nowNanos < this.telemetryStaleSinceNanos) {
            this.telemetryStaleSinceNanos = nowNanos;
        }
        return nowNanos - this.telemetryStaleSinceNanos
                >= TELEMETRY_STALE_FI_GRACE_NANOSECONDS;
    }

    private boolean updateSourceFloor(
            final boolean telemetryFresh,
            final double sourceFramesPerSecond,
            final boolean allowSteadyThirty,
            final long nowNanos
    ) {
        if (!telemetryFresh || !Double.isFinite(sourceFramesPerSecond)) {
            this.sourceBelowFloorSinceNanos = Long.MIN_VALUE;
            this.sourceFloorRecoverySinceNanos = Long.MIN_VALUE;
            return false;
        }
        if (!AdaptiveSpatialSourceRatePolicy.sourceRateMeetsFloor(sourceFramesPerSecond, allowSteadyThirty)) {
            this.sourceFloorRecoverySinceNanos = Long.MIN_VALUE;
            if (this.sourceBelowFloorSinceNanos == Long.MIN_VALUE
                    || nowNanos < this.sourceBelowFloorSinceNanos) {
                this.sourceBelowFloorSinceNanos = nowNanos;
            }
            if (nowNanos - this.sourceBelowFloorSinceNanos
                    >= SOURCE_FLOOR_FALLBACK_CONFIRMATION_NANOSECONDS) {
                this.sourceFloorRecoveryRequired = true;
            }
            return false;
        }
        this.sourceBelowFloorSinceNanos = Long.MIN_VALUE;
        if (!this.sourceFloorRecoveryRequired) {
            this.sourceFloorRecoverySinceNanos = Long.MIN_VALUE;
            return true;
        }
        if (this.sourceFloorRecoverySinceNanos == Long.MIN_VALUE
                || nowNanos < this.sourceFloorRecoverySinceNanos) {
            this.sourceFloorRecoverySinceNanos = nowNanos;
        }
        if (nowNanos - this.sourceFloorRecoverySinceNanos
                < SOURCE_FLOOR_RECOVERY_HOLDOFF_NANOSECONDS) {
            return false;
        }
        this.sourceFloorRecoveryRequired = false;
        this.sourceFloorRecoverySinceNanos = Long.MIN_VALUE;
        return true;
    }

    private boolean isPersistentSourceBelowFloor(
            final boolean telemetryFresh,
            final double sourceFramesPerSecond,
            final boolean allowSteadyThirty,
            final long nowNanos
    ) {
        return telemetryFresh && Double.isFinite(sourceFramesPerSecond)
                && !AdaptiveSpatialSourceRatePolicy.sourceRateMeetsFloor(sourceFramesPerSecond, allowSteadyThirty)
                && this.sourceBelowFloorSinceNanos != Long.MIN_VALUE
                && nowNanos - this.sourceBelowFloorSinceNanos
                        >= SOURCE_FLOOR_FALLBACK_CONFIRMATION_NANOSECONDS;
    }

    private void clearFiTransitionEvidence() {
        this.belowTargetSinceNanos = Long.MIN_VALUE;
        this.nativeFullRateSinceNanos = Long.MIN_VALUE;
        this.headroomSinceNanos = Long.MIN_VALUE;
        this.scalePressureSinceNanos = Long.MIN_VALUE;
        this.scaleHeadroomSinceNanos = Long.MIN_VALUE;
    }

    private void updateMaximumSmoothnessScalePolicy(
            final boolean telemetryFresh,
            final float scale,
            final float minimumScale,
            final double gpuMilliseconds,
            final double interpolationAndPresentationGpuMilliseconds,
            final long nowNanos
    ) {
        if (!telemetryFresh || this.drsTargetHz <= 0) {
            this.scalePressureSinceNanos = Long.MIN_VALUE;
            this.scaleHeadroomSinceNanos = Long.MIN_VALUE;
            return;
        }
        double frameBudgetMs = 1_000.0 / this.drsTargetHz;
        boolean retryReady = this.scaleTransitionRetryAfterNanos == Long.MIN_VALUE
                || nowNanos >= this.scaleTransitionRetryAfterNanos;
        boolean overloaded = retryReady && scale > minimumScale + 0.005f
                && gpuMilliseconds > frameBudgetMs * DRS_HIGH_BUDGET_FRACTION;
        // Rendering alone looks fast during FI warmup and after a resize.
        // Require displayed FI and headroom for the complete pair before
        // upscaling would invalidate that very history and restart warmup.
        boolean headroom = retryReady && scale < 0.995f
                && interpolationAndPresentationGpuMilliseconds > 0.0
                && gpuMilliseconds + interpolationAndPresentationGpuMilliseconds
                        < frameBudgetMs * DRS_LOW_BUDGET_FRACTION;
        if (overloaded) {
            this.scaleHeadroomSinceNanos = Long.MIN_VALUE;
            if (this.scalePressureSinceNanos == Long.MIN_VALUE) {
                this.scalePressureSinceNanos = nowNanos;
            } else if (nowNanos - this.scalePressureSinceNanos
                    >= SCALE_PRESSURE_CONFIRMATION_NANOSECONDS) {
                beginScaleTransition(Phase.MAXIMUM_FI, nowNanos);
            }
            return;
        }
        this.scalePressureSinceNanos = Long.MIN_VALUE;
        if (headroom) {
            if (this.scaleHeadroomSinceNanos == Long.MIN_VALUE) {
                this.scaleHeadroomSinceNanos = nowNanos;
            } else if (nowNanos - this.scaleHeadroomSinceNanos
                    >= SCALE_HEADROOM_CONFIRMATION_NANOSECONDS) {
                beginScaleTransition(Phase.MAXIMUM_FI, nowNanos);
            }
        } else {
            this.scaleHeadroomSinceNanos = Long.MIN_VALUE;
        }
    }

    private void beginScaleTransition(final Phase resumePhase, final long nowNanos) {
        this.controlledScaleTransitionForSmoke = false;
        this.phase = Phase.RESCALING;
        this.rescaleResumePhase = resumePhase;
        this.rescaleStartedNanos = nowNanos;
        this.scaleStableSinceNanos = nowNanos;
        this.scalePressureSinceNanos = Long.MIN_VALUE;
        this.scaleHeadroomSinceNanos = Long.MIN_VALUE;
        this.belowTargetSinceNanos = Long.MIN_VALUE;
        this.nativeFullRateSinceNanos = Long.MIN_VALUE;
        this.headroomSinceNanos = Long.MIN_VALUE;
    }

    private boolean finishScaleTransition(
            final boolean telemetryFresh,
            final boolean rendererGenerationStable,
            final long nowNanos
    ) {
        if (this.phase == Phase.RESCALING && this.rescaleStartedNanos != Long.MIN_VALUE
                && nowNanos - this.rescaleStartedNanos >= DRS_SETTLE_NANOSECONDS) {
            // The controller found no new extent to apply. Re-prime only if
            // renderer and telemetry are still current, just as after resize.
            this.phase = Phase.RESIZE_SETTLING;
        }
        if (this.phase != Phase.RESIZE_SETTLING || !telemetryFresh || !rendererGenerationStable
                || this.scaleStableSinceNanos == Long.MIN_VALUE
                || nowNanos - this.scaleStableSinceNanos < DRS_SETTLE_NANOSECONDS) {
            return false;
        }
        this.phase = this.rescaleResumePhase;
        if (!this.rescaleExtentChanged) {
            this.scaleTransitionRetryAfterNanos = nowNanos + NO_CHANGE_RESCALE_HOLDOFF_NANOSECONDS;
        }
        clearScaleTransition();
        return true;
    }

    private void clearScaleTransition() {
        this.controlledScaleTransitionForSmoke = false;
        this.rescaleStartedNanos = Long.MIN_VALUE;
        this.rescaleResumePhase = Phase.PREPARING;
        this.rescaleExtentChanged = false;
        this.scalePressureSinceNanos = Long.MIN_VALUE;
        this.scaleHeadroomSinceNanos = Long.MIN_VALUE;
        this.belowTargetSinceNanos = Long.MIN_VALUE;
        this.nativeFullRateSinceNanos = Long.MIN_VALUE;
        this.headroomSinceNanos = Long.MIN_VALUE;
    }
}
