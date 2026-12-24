package com.metallum.client.metalfx;

/**
 * Gameplay uses real render intervals and smoothed GPU time. FI and benchmark
 * profiles use the separate GPU-only hysteresis path below. Both paths share
 * the active scaler's bounds and notify the same resize boundary.
 */
public final class MetallumDrsController {
    public static final float TARGET_FRAME_TIME_MS = 16.666666f;
    // Keep a small GPU headroom below the 60 FPS frame budget. The lower
    // threshold prevents the controller from immediately undoing a downscale
    // during ordinary frame-time noise.
    public static final float HIGH_THRESHOLD_MS = 15.50f;
    public static final float LOW_THRESHOLD_MS = 13.50f;
    public static final float MIN_SCALE = 0.50f;
    public static final float ABSOLUTE_MIN_SCALE = 0.40f;
    public static final float MAX_SCALE = 1.00f;
    public static final float SCALE_STEP = 0.05f;
    /** Twelve fresh low-GPU frames before recovering one 5% resolution step. */
    public static final int SCALE_UP_HOLDOFF_FRAMES = 12;
    /**
     * Two completed renderer-ring turns reject stale samples while keeping
     * downsizing faster than the 12-frame quality recovery.
     */
    public static final int SCALE_DOWN_SETTLE_FRAMES = 6;
    public static final float EMA_ALPHA = 0.10f;

    // Renderer intervals include CPU work and pacing, but exclude generated frames.
    // A presented command buffer can span more than one overlapping source interval.
    private static final int CADENCE_WINDOW = 36;
    private static int cadenceFrames;
    private static double cadenceSeconds;
    private static int recoveryDelay; // Measured in cadence windows.
    private static float lastRaisedScale;
    private static boolean enabled = false;
    private static float currentScale = MAX_SCALE;
    /** Zero means no completed GPU sample has arrived for this DRS session yet. */
    private static float emaGpuTimeMs = 0.0f;
    private static int scaleUpHoldoffCounter = 0;
    private static int scaleDownSettleCounter = 0;
    private static float minScaleBound = MIN_SCALE;
    /** Dynamic Temporal narrows this without changing the normal Spatial DRS policy. */
    private static float maxScaleBound = MAX_SCALE;
    private static float targetFramesPerSecond = 60.0f;

    private MetallumDrsController() {
    }

    public static synchronized boolean isEnabled() {
        return enabled;
    }

    public static synchronized void setEnabled(final boolean isEnabled) {
        if (enabled != isEnabled) {
            enabled = isEnabled;
            if (!enabled) {
                reset();
            } else {
                currentScale = maxScaleBound;
                clearFeedbackHistory();
                applyScaleChange();
            }
        }
    }

    public static synchronized float currentScale() {
        return currentScale;
    }

    public static synchronized float emaGpuTimeMs() {
        return emaGpuTimeMs;
    }

    public static synchronized int scaleUpHoldoffCounter() {
        return scaleUpHoldoffCounter;
    }

    public static synchronized int scaleDownSettleCounter() {
        return scaleDownSettleCounter;
    }

    public static synchronized float minScaleBound() {
        return minScaleBound;
    }

    public static synchronized float maxScaleBound() {
        return maxScaleBound;
    }

    public static synchronized float targetFramesPerSecond() {
        return targetFramesPerSecond;
    }

    /** Selects the real-frame GPU budget used by Spatial DRS. */
    public static synchronized void setTargetFramesPerSecond(final float targetFps) {
        float normalized = Float.isFinite(targetFps) && targetFps > 0.0f
                ? targetFps : 60.0f;
        if (Math.abs(targetFramesPerSecond - normalized) < 0.25f) return;
        targetFramesPerSecond = normalized;
        clearFeedbackHistory();
    }

    public static synchronized float highThresholdMs() {
        return 1_000.0f / targetFramesPerSecond * 0.93f;
    }

    public static synchronized float lowThresholdMs() {
        return 1_000.0f / targetFramesPerSecond * 0.81f;
    }

    public static synchronized void setMinScaleBound(final float minBound) {
        setScaleBounds(minBound, maxScaleBound);
    }

    /**
     * Changes the active DRS interval without forcing native 100% down to a
     * Spatial maximum. A later overloaded sample makes that first transition.
     */
    public static synchronized void setScaleBounds(final float minBound, final float maxBound) {
        minScaleBound = Math.clamp(minBound, ABSOLUTE_MIN_SCALE, MAX_SCALE);
        maxScaleBound = Math.clamp(maxBound, minScaleBound, MAX_SCALE);
        if (currentScale < minScaleBound) {
            currentScale = minScaleBound;
            clearFeedbackHistory();
            applyScaleChange();
        }
    }

    static synchronized void clearFeedbackHistory() {
        cadenceFrames = 0;
        cadenceSeconds = 0;
        recoveryDelay = 0;
        lastRaisedScale = 0;
        emaGpuTimeMs = 0.0f;
        scaleUpHoldoffCounter = 0;
        scaleDownSettleCounter = 0;
    }

    public static synchronized void reset() {
        currentScale = MAX_SCALE;
        clearFeedbackHistory();
        minScaleBound = MIN_SCALE;
        maxScaleBound = MAX_SCALE;
        targetFramesPerSecond = 60.0f;
    }

    public static synchronized void setScaleDirectForTest(final float scale) {
        float clamped = Math.clamp(scale, ABSOLUTE_MIN_SCALE, MAX_SCALE);
        if (Math.abs(currentScale - clamped) > 1.0e-5f) {
            currentScale = clamped;
            scaleDownSettleCounter = 0;
            applyScaleChange();
        }
    }

    /** Sets the initial extent of an already-selected dynamic scaler without reusing old feedback. */
    static synchronized void setScaleForDynamicMode(final float scale) {
        float clamped = Math.clamp(scale, minScaleBound, maxScaleBound);
        if (Math.abs(currentScale - clamped) > 1.0e-5f) {
            currentScale = clamped;
            clearFeedbackHistory();
            applyScaleChange();
        }
    }

    public static synchronized void setEmaGpuTimeDirectForTest(final float emaMs) {
        emaGpuTimeMs = emaMs;
    }

    public static synchronized boolean isLockedOut() {
        if (MetalFxUpscaling.manualDynamicFiActive()) return false;
        // Preserve the historical benchmark lock except for the explicit live
        // Spatial diagnostic, which needs the same feedback as normal play.
        boolean dynamicTemporalBenchmark = MetalFxTemporalScaling.isBenchmarkOverrideActive()
                && MetalFxTemporalScaling.requestedMode().isDynamic();
        boolean dynamicSpatialBenchmark = MetalFxSpatialScaling.isBenchmarkOverrideActive()
                && MetalFxSpatialScaling.requestedMode() == SpatialScalingMode.SPATIAL
                && !MetalFxTemporalScaling.isRequested();
        return ((MetalFxSpatialScaling.isBenchmarkOverrideActive()
                || MetalFxTemporalScaling.isBenchmarkOverrideActive()) && !dynamicSpatialBenchmark && !dynamicTemporalBenchmark)
                || MetalFxSpatialScaling.isFixedPresetActive()
                || MetalFxTemporalScaling.isFixedPresetActive();
    }

    /** One real render start per interval. Discard stale intervals after pauses or resizes. */
    static synchronized void recordSourceInterval(final long nanos) {
        if (!enabled) return;
        if (nanos < 2_000_000L || nanos > 250_000_000L) {
            cadenceFrames = 0;
            cadenceSeconds = 0;
            return;
        }
        // GPU completion may miss the window boundary. Keep collecting for
        // another window before expiring the observations.
        if (cadenceFrames >= 2 * CADENCE_WINDOW) {
            cadenceFrames = 0;
            cadenceSeconds = 0;
        }
        cadenceSeconds += nanos * 1.0e-9;
        cadenceFrames++;
    }

    /** Live DRS only. FI and benchmark overrides retain their own pacing contracts. */
    static synchronized void updateLiveFrameTime(final float gpuMs) {
        if (!enabled || !Float.isFinite(gpuMs) || gpuMs <= 0 || isLockedOut()) return;
        emaGpuTimeMs = emaGpuTimeMs == 0 ? gpuMs : EMA_ALPHA * gpuMs + (1 - EMA_ALPHA) * emaGpuTimeMs;
        if (cadenceFrames < CADENCE_WINDOW) return;
        double ratio = cadenceFrames / (cadenceSeconds * targetFramesPerSecond);
        cadenceFrames = 0;
        cadenceSeconds = 0;
        float previous = currentScale;
        // Near a hard cap, only GPU headroom can reveal spare capacity. Above
        // target, sustained real throughput outweighs inflated buffer duration.
        if (ratio < 0.97 && emaGpuTimeMs > highThresholdMs()) {
            // Estimate the affordable pixel count. Bound the change after a stall.
            float factor = Math.max(0.75f, (float) Math.sqrt(ratio));
            currentScale = roundedDownScale(currentScale * factor);
            if (currentScale < previous && previous == lastRaisedScale) {
                recoveryDelay = 6;
            }
            lastRaisedScale = 0;
        } else if (ratio >= 1.13 || (ratio >= 0.97 && emaGpuTimeMs < lowThresholdMs())) {
            if (currentScale < maxScaleBound && (recoveryDelay == 0 || ratio > 1.30)) {
                currentScale = Math.min(maxScaleBound, Math.round((currentScale + SCALE_STEP) * 100) / 100f);
                lastRaisedScale = currentScale;
            }
        }
        if (recoveryDelay > 0) recoveryDelay--;
        if (Math.abs(previous - currentScale) > 1.0e-5f) {
            emaGpuTimeMs = 0;
            applyScaleChange();
        }
    }

    public static synchronized void updateGpuFrameTime(final float gpuTimeMs) {
        if (!enabled || !Float.isFinite(gpuTimeMs) || gpuTimeMs <= 0.0f) {
            return;
        }

        if (isLockedOut()) {
            return;
        }

        if (emaGpuTimeMs <= 0.0f) {
            emaGpuTimeMs = gpuTimeMs;
        } else {
            emaGpuTimeMs = EMA_ALPHA * gpuTimeMs + (1.0f - EMA_ALPHA) * emaGpuTimeMs;
        }

        if (scaleDownSettleCounter > 0) {
            scaleDownSettleCounter--;
            scaleUpHoldoffCounter = 0;
            return;
        }

        float highThreshold = highThresholdMs();
        float lowThreshold = lowThresholdMs();
        if (emaGpuTimeMs > highThreshold) {
            scaleUpHoldoffCounter = 0;
            if (currentScale > minScaleBound) {
                // Pixel-bound work approximately follows the square of the
                // linear extent. Jump directly toward the measured budget
                // instead of resizing once for every stale completed sample.
                float requestedScale = currentScale * (float) Math.sqrt(
                        highThreshold / emaGpuTimeMs
                );
                float newScale = roundedDownScale(requestedScale);
                if (Math.abs(newScale - currentScale) > 1.0e-5f) {
                    currentScale = newScale;
                    scaleDownSettleCounter = SCALE_DOWN_SETTLE_FRAMES;
                    applyScaleChange();
                }
            }
        } else if (emaGpuTimeMs < lowThreshold) {
            scaleUpHoldoffCounter++;
            if (scaleUpHoldoffCounter >= SCALE_UP_HOLDOFF_FRAMES) {
                scaleUpHoldoffCounter = 0;
                if (currentScale < maxScaleBound) {
                    float newScale = Math.min(maxScaleBound, Math.round((currentScale + SCALE_STEP) * 100.0f) / 100.0f);
                    if (Math.abs(newScale - currentScale) > 1.0e-5f) {
                        currentScale = newScale;
                        applyScaleChange();
                    }
                }
            }
        } else {
            // Stable frame budget region between the current target thresholds.
            scaleUpHoldoffCounter = 0;
        }
    }

    private static void applyScaleChange() {
        MetalFxSpatialScaling.requestRendererResize();
        MetalFxTemporalScaling.requestRendererResize();
    }

    private static float roundedDownScale(final float requestedScale) {
        float bounded = Math.clamp(requestedScale, minScaleBound, maxScaleBound);
        float stepped = (float) Math.floor((bounded + 1.0e-5f) / SCALE_STEP) * SCALE_STEP;
        return Math.max(minScaleBound, Math.round(stepped * 100.0f) / 100.0f);
    }
}
