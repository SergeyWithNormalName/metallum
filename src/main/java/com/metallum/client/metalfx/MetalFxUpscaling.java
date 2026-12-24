package com.metallum.client.metalfx;

import com.metallum.Metallum;
import com.metallum.client.metal.render.bridge.MetalNativeBridge;
import com.metallum.client.metal.render.MetalDevice;
import com.metallum.client.renderer.RendererConfig;
import com.metallum.client.renderer.interpolation.AdaptiveSpatialFrameInterpolationPolicy;
import com.metallum.client.renderer.interpolation.AdaptiveSpatialSourceRatePolicy;
import com.metallum.client.renderer.interpolation.AdaptiveFrameRateModeController;
import com.metallum.client.renderer.interpolation.CurrentDisplayRefreshRate;
import com.metallum.client.renderer.interpolation.FrameRateMode;
import com.metallum.client.renderer.interpolation.FrameRateModeSettings;
import com.metallum.client.renderer.interpolation.FrameRateProfileSmokeStimulus;
import com.metallum.client.renderer.interpolation.FrameInterpolationRuntimeStatus;
import net.minecraft.client.Minecraft;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.Arrays;
import java.util.Locale;

/** Single source of truth for world sizing while preserving the two native scaler implementations. */
public final class MetalFxUpscaling {
    public enum Type {
        NONE,
        SPATIAL,
        TEMPORAL
    }

    public record Dimensions(int displayWidth, int displayHeight, int renderWidth, int renderHeight) {
        public float actualWidthScale() {
            return this.renderWidth / (float) this.displayWidth;
        }

        public float actualHeightScale() {
            return this.renderHeight / (float) this.displayHeight;
        }

        public float actualPixelScale() {
            return (this.renderWidth * (float) this.renderHeight)
                    / (this.displayWidth * (float) this.displayHeight);
        }
    }

    private static final AdaptiveSpatialFrameInterpolationPolicy ADAPTIVE_FI_POLICY =
            new AdaptiveSpatialFrameInterpolationPolicy();
    private static final AdaptiveSpatialSourceRatePolicy ADAPTIVE_SOURCE_RATE_POLICY =
            new AdaptiveSpatialSourceRatePolicy();
    private static final AdaptiveFrameRateModeController FRAME_RATE_MODE_CONTROLLER =
            new AdaptiveFrameRateModeController();
    private static volatile SpatialFrameInterpolationTarget spatialFrameInterpolationTarget =
            SpatialFrameInterpolationTarget.HZ_120;
    private static AdaptiveSpatialSourceRatePolicy.Decision adaptiveSourceRateDecision =
            new AdaptiveSpatialSourceRatePolicy.Decision(
                    AdaptiveSpatialSourceRatePolicy.Phase.REAL_ONLY,
                    AdaptiveSpatialSourceRatePolicy.Reason.USER_DISABLED,
                    60,
                    120,
                    false,
                    false
            );
    private static boolean adaptiveSpatialSourceLimitActive;
    private static final AdaptiveDrsTargetPolicy DRS_TARGET_POLICY = new AdaptiveDrsTargetPolicy();
    private static final FiResolutionTransition FI_RESOLUTION_TRANSITION = new FiResolutionTransition();
    private static final ManualFiPacing MANUAL_FI_PACING = new ManualFiPacing();
    private static final boolean FIXED_PANEL_FI_PACING = Boolean.getBoolean("metallum.fi.fixedPanelPacing");
    private static final int ADAPTIVE_SNAPSHOT_FIELDS = 30;
    private static final int ADAPTIVE_SOURCE_ATTEMPTS_SELECTOR = 5;
    private static final long[] TELEMETRY_LAST = new long[ADAPTIVE_SNAPSHOT_FIELDS];
    private static final long[] TELEMETRY_CURRENT = new long[ADAPTIVE_SNAPSHOT_FIELDS];
    private static final double[] TELEMETRY_GPU_MS = {Double.NaN, Double.NaN, Double.NaN};
    private static final long[] TELEMETRY_GPU_SAMPLES = new long[3];
    private static final int[] GPU_COUNT_FIELDS = {0, 2, 4};
    private static final int[] GPU_TOTAL_FIELDS = {1, 3, 5};
    private static final AdaptivePresentationPacingWindow PACING_WINDOW =
            new AdaptivePresentationPacingWindow();
    private static final ThreadMXBean THREAD_CPU_TIME = ManagementFactory.getThreadMXBean();
    private static volatile boolean worldFrameActive;
    private static long rendererFrameStartNanos = Long.MIN_VALUE;
    private static long previousRendererFrameStartNanos = Long.MIN_VALUE;
    private static long previousFrameRatePolicyFrameStartNanos = Long.MIN_VALUE;
    private static long currentFrameRatePolicyFrameStartNanos = Long.MIN_VALUE;
    private static long lastAdaptiveEvaluationFrameStartNanos = Long.MIN_VALUE;
    private static long lastFrameRateModeEvaluationFrameStartNanos = Long.MIN_VALUE;
    private static long lastRendererGpuAgeFrameStartNanos = Long.MIN_VALUE;
    private static long rendererCpuStartNanos = Long.MIN_VALUE;
    private static double sourceIntervalMeanNanoseconds;
    private static double sourceIntervalVarianceNanosecondsSquared;
    private static int sourceIntervalSamples;
    private static double profileSourceIntervalMeanNanoseconds;
    private static int profileSourceIntervalSamples;
    private static double rendererCpuFrameMilliseconds = Double.NaN;
    // Native stage 0 is the source-render command buffer used for FI budgets.
    private static double latestRendererGpuMilliseconds = Double.NaN;
    private static long latestRendererGpuSamples;
    private static int rendererGpuSampleAgeFrames = Integer.MAX_VALUE;
    // The DRS consumer reports a whole presented command buffer. Keep this
    // bootstrap/DRS series separate so it cannot overwrite stage-0 source cost.
    private static double latestPresentedGpuMilliseconds = Double.NaN;
    private static long latestPresentedGpuSamples;
    private static double lastInterpolationCostAtPause = Double.NaN;
    private static int presentedGpuSampleAgeFrames = Integer.MAX_VALUE;
    private static boolean rendererGpuSampleUpdatedThisFrame;
    private static boolean adaptiveInputsInvalidated = true;
    private static boolean rebaselineNextTelemetrySnapshot = true;
    private static long lastAdaptiveSourceAttempts = Long.MIN_VALUE;
    private static boolean adaptiveSourceTicketSeen;
    private static int interpolationGpuSampleAgeFrames = Integer.MAX_VALUE;
    private static int presentationGpuSampleAgeFrames = Integer.MAX_VALUE;
    private static long backpressureDropsThisFrame;
    private static long lateGeneratedDropsThisFrame;
    private static long generatedDeadlineMissesThisFrame;
    private static long generatedPresentationFailuresThisFrame;
    private static long productionStalePlanFailuresThisFrame;
    private static long productionAdmissionFailuresThisFrame;
    private static long generatedPresenterGpuFailuresThisFrame;
    private static long interpolationGpuFailuresThisFrame;
    private static long productionSetupFailuresThisFrame;
    private static long sourceProducerGpuFailuresThisFrame;
    private static long mandatoryRealPresentationFailuresThisFrame;
    private static long onGlassIntervalSamples;
    private static long rollingMisses;
    private static long rollingPacingIntervals;
    private static long rollingDrawableWaitSamples;
    private static long rollingDrawableWaitNanoseconds;
    private static double presentationMissRatio;
    private static double meanDrawableWaitMilliseconds;
    private static long lastAdaptiveAdmissionLogNanos = Long.MIN_VALUE;
    private static boolean lastLoggedAdaptiveRequested;
    private static boolean lastLoggedAdaptiveSupported;
    private static AdaptiveSpatialSourceRatePolicy.Phase lastLoggedAdaptiveSourcePhase;
    private static AdaptiveSpatialSourceRatePolicy.Reason lastLoggedAdaptiveSourceReason;
    private static AdaptiveSpatialFrameInterpolationPolicy.Mode lastLoggedAdaptiveFiMode;
    private static AdaptiveSpatialFrameInterpolationPolicy.Reason lastLoggedAdaptiveFiReason;
    private static FrameRateMode lastLoggedProfileMode;
    private static AdaptiveFrameRateModeController.Phase lastLoggedProfilePhase;
    private static boolean lastLoggedProfileAdmissionAllowed;
    private static int lastLoggedProfileSourceLimit = Integer.MIN_VALUE;
    private static int lastLoggedProfileDrsTarget = Integer.MIN_VALUE;

    static {
        Arrays.fill(TELEMETRY_LAST, Long.MIN_VALUE);
        try {
            if (THREAD_CPU_TIME.isCurrentThreadCpuTimeSupported()
                    && !THREAD_CPU_TIME.isThreadCpuTimeEnabled()) {
                THREAD_CPU_TIME.setThreadCpuTimeEnabled(true);
            }
        } catch (SecurityException | UnsupportedOperationException ignored) {
            // CPU classification is disabled when the VM cannot expose thread time.
        }
    }

    private MetalFxUpscaling() {
    }

    public static boolean isResolutionOverlayEnabled() {
        return OverlaySettings.load().anyEnabled();
    }

    public static void setResolutionOverlayEnabled(final boolean enabled) {
        OverlaySettings.save(enabled ? OverlaySettings.FULL : OverlaySettings.OFF);
    }

    public static ResolutionOverlayMode resolutionOverlayMode() {
        return OverlaySettings.load().toLegacyMode();
    }

    public static void setResolutionOverlayMode(final ResolutionOverlayMode mode) {
        OverlaySettings.save(OverlaySettings.fromLegacyMode(mode));
    }

    public static void resetOverlayForTesting() {
        OverlaySettings.resetForTesting();
    }

    public static int spatialFrameInterpolationTargetHz() {
        return isBenchmarkScalerOverrideActive() ? spatialFrameInterpolationTarget.framesPerSecond()
                : MetalFxRenderSettings.getTargetFps();
    }

    public static void setSpatialFrameInterpolationTarget(
            final SpatialFrameInterpolationTarget target
    ) {
        spatialFrameInterpolationTarget = target == null
                ? SpatialFrameInterpolationTarget.HZ_120 : target;
        resetAdaptiveSpatialFrameInterpolation();
    }

    /** Cached render-loop telemetry formatted only when the optional HUD is visible. */
    public static String adaptiveTelemetrySummary() {
        long realShown = TELEMETRY_CURRENT[9] + TELEMETRY_CURRENT[10];
        long generatedShown = TELEMETRY_CURRENT[8];
        String rendererGpu = finiteLabel(TELEMETRY_GPU_MS[0]);
        String interpolationGpu = finiteLabel(recentGpuMilliseconds(1));
        String outputGpu = finiteLabel(recentGpuMilliseconds(2));
        String wait = Double.isFinite(meanDrawableWaitMilliseconds)
                ? String.format(Locale.ROOT, "%.2f", meanDrawableWaitMilliseconds) : "—";
        String misses = onGlassIntervalSamples > 0 && Double.isFinite(presentationMissRatio)
                ? String.format(Locale.ROOT, "%.1f%%", presentationMissRatio * 100.0) : "—";
        return String.format(
                Locale.ROOT,
                "Shown total R/G: %d/%d | GPU render/FI/output: %s/%s/%s ms | wait %s ms | misses %s",
                realShown,
                generatedShown,
                rendererGpu,
                interpolationGpu,
                outputGpu,
                wait,
                misses
        );
    }

    public static double sourceCadenceFramesPerSecond() {
        return sourceIntervalMeanNanoseconds > 0.0
                ? 1_000_000_000.0 / sourceIntervalMeanNanoseconds : Double.NaN;
    }

    private static String finiteLabel(final double value) {
        return Double.isFinite(value) && value >= 0.0
                ? String.format(Locale.ROOT, "%.2f", value) : "—";
    }

    /** Starts DRS settling only when the level identity changes, including dimension transitions. */
    public static synchronized void observeWorldForDynamicResolution(final net.minecraft.client.multiplayer.ClientLevel level) {
        if (FI_RESOLUTION_TRANSITION.observeWorld(level, System.nanoTime())) {
            MetallumDrsController.clearFeedbackHistory();
        }
    }

    /** Selects the world rendering path before surface acquisition and GUI extraction. */
    public static synchronized void setWorldFrameActive(final boolean active) {
        if (worldFrameActive == active) {
            return;
        }
        worldFrameActive = active;
        MetallumDrsController.clearFeedbackHistory();
        MANUAL_FI_PACING.reset();
        FRAME_RATE_MODE_CONTROLLER.reset();
        DRS_TARGET_POLICY.reset();
        previousFrameRatePolicyFrameStartNanos = Long.MIN_VALUE;
        currentFrameRatePolicyFrameStartNanos = Long.MIN_VALUE;
        profileSourceIntervalMeanNanoseconds = 0.0;
        profileSourceIntervalSamples = 0;
        resetSourceCadence();
        invalidateAdaptiveTelemetryState();
    }

    public static boolean isWorldFrameActive() {
        return worldFrameActive;
    }

    /** Called at the render method boundary to measure source cadence and CPU work. */
    public static synchronized void recordRendererFrameStart(final long nowNanos) {
        if (!worldFrameActive) {
            return;
        }
        if (previousFrameRatePolicyFrameStartNanos != Long.MIN_VALUE) {
            long profileInterval = nowNanos - previousFrameRatePolicyFrameStartNanos;
            MetallumDrsController.recordSourceInterval(profileInterval);
            if (profileInterval >= 2_000_000L && profileInterval <= 250_000_000L) {
                profileSourceIntervalMeanNanoseconds = profileSourceIntervalSamples == 0
                        ? profileInterval
                        : profileSourceIntervalMeanNanoseconds
                                + 0.10 * (profileInterval - profileSourceIntervalMeanNanoseconds);
                profileSourceIntervalSamples = Math.min(profileSourceIntervalSamples + 1, 100_000);
            } else if (profileInterval > 250_000_000L) {
                profileSourceIntervalMeanNanoseconds = 0.0;
                profileSourceIntervalSamples = 0;
            }
        }
        previousFrameRatePolicyFrameStartNanos = nowNanos;
        currentFrameRatePolicyFrameStartNanos = nowNanos;
        if (previousRendererFrameStartNanos != Long.MIN_VALUE) {
            long interval = nowNanos - previousRendererFrameStartNanos;
            if (interval >= 2_000_000L && interval <= 250_000_000L) {
                if (sourceIntervalSamples == 0) {
                    sourceIntervalMeanNanoseconds = interval;
                    sourceIntervalVarianceNanosecondsSquared = 0.0;
                } else {
                    double difference = interval - sourceIntervalMeanNanoseconds;
                    sourceIntervalMeanNanoseconds += 0.10 * difference;
                    sourceIntervalVarianceNanosecondsSquared = Math.max(
                            0.90 * (sourceIntervalVarianceNanosecondsSquared
                                    + 0.10 * difference * difference),
                            0.0
                    );
                }
                sourceIntervalSamples = Math.min(sourceIntervalSamples + 1, 100_000);
            } else if (interval > 250_000_000L) {
                sourceIntervalMeanNanoseconds = 0.0;
                sourceIntervalVarianceNanosecondsSquared = 0.0;
                sourceIntervalSamples = 0;
            }
        }
        previousRendererFrameStartNanos = nowNanos;
        rendererFrameStartNanos = nowNanos;
        rendererCpuStartNanos = currentThreadCpuTimeNanos();
    }

    public static synchronized void recordRendererFrameEnd(final long nowNanos) {
        if (rendererFrameStartNanos == Long.MIN_VALUE) {
            rendererCpuFrameMilliseconds = Double.NaN;
            return;
        }
        long elapsedCpu = currentThreadCpuTimeNanos() - rendererCpuStartNanos;
        rendererCpuFrameMilliseconds = rendererCpuStartNanos >= 0 && elapsedCpu > 0
                ? elapsedCpu / 1_000_000.0 : Double.NaN;
        rendererFrameStartNanos = Long.MIN_VALUE;
        rendererCpuStartNanos = Long.MIN_VALUE;
    }

    private static long currentThreadCpuTimeNanos() {
        try {
            if (!THREAD_CPU_TIME.isThreadCpuTimeEnabled()) return -1L;
            return THREAD_CPU_TIME.getCurrentThreadCpuTime();
        } catch (SecurityException | UnsupportedOperationException ignored) {
            return -1L;
        }
    }

    public static synchronized AdaptiveSpatialFrameInterpolationPolicy.Mode
            updateAdaptiveSpatialFrameInterpolation(
                    final boolean requested,
                    final boolean supported,
                    final boolean displaySyncEnabled,
                    final int displayRefreshHz,
                    final boolean rendererGenerationStable,
                    final boolean historyValid,
                    final boolean profileAdmissionAllowed
    ) {
        boolean adaptiveInputsValid = requested && profileAdmissionAllowed && supported && displaySyncEnabled
                && displayRefreshHz >= 60 && rendererGenerationStable && historyValid;
        if (!adaptiveInputsValid) {
            invalidateAdaptiveTelemetryState();
        } else if (adaptiveInputsInvalidated) {
            // A renderer/display generation or FI off/on transition starts a
            // fresh telemetry epoch. The next native snapshot becomes its baseline.
            adaptiveInputsInvalidated = false;
            rebaselineNextTelemetrySnapshot = true;
        }
        // publishRendererGenerationState runs at the render HEAD and can run
        // again later when projection state is captured. Advance adaptive
        // hysteresis once per source frame, not once per Java call site.
        long frameToken = currentFrameRatePolicyFrameStartNanos;
        if (frameToken != Long.MIN_VALUE
                && frameToken == lastAdaptiveEvaluationFrameStartNanos) {
            return ADAPTIVE_FI_POLICY.currentMode();
        }
        if (frameToken != Long.MIN_VALUE) {
            lastAdaptiveEvaluationFrameStartNanos = frameToken;
        }
        double sourceFps = sourceIntervalMeanNanoseconds > 0.0
                ? 1_000_000_000.0 / sourceIntervalMeanNanoseconds : Double.NaN;
        double sourceJitterRatio = sourceIntervalMeanNanoseconds > 0.0
                ? Math.sqrt(sourceIntervalVarianceNanosecondsSquared) / sourceIntervalMeanNanoseconds
                : Double.NaN;
        if (FrameRateProfileSmokeStimulus.ordinaryJitter()) {
            // This is an explicitly labeled policy stimulus, not a claim that
            // the client generated this cadence distribution on the panel.
            sourceJitterRatio = 0.05;
        }
        boolean sourceRendererGpuAvailable = latestRendererGpuSamples > 0
                && AdaptiveSpatialFrameInterpolationPolicy.isAdaptiveGpuSampleFresh(rendererGpuSampleAgeFrames)
                && Double.isFinite(latestRendererGpuMilliseconds)
                && latestRendererGpuMilliseconds > 0.0;
        boolean presentedGpuAvailable = latestPresentedGpuSamples > 0
                && AdaptiveSpatialFrameInterpolationPolicy.isAdaptiveGpuSampleFresh(presentedGpuSampleAgeFrames)
                && Double.isFinite(latestPresentedGpuMilliseconds)
                && latestPresentedGpuMilliseconds > 0.0;
        // Prefer isolated native stage-0 once the coordinator is providing it.
        // Before then, the DRS whole-present measurement is only a bootstrap
        // upper bound and is tagged separately in diagnostics.
        double rendererGpuMs = sourceRendererGpuAvailable
                ? latestRendererGpuMilliseconds
                : presentedGpuAvailable ? latestPresentedGpuMilliseconds : Double.NaN;
        int rendererGpuSamples = sourceRendererGpuAvailable
                ? Math.toIntExact(Math.min(latestRendererGpuSamples, Integer.MAX_VALUE))
                : presentedGpuAvailable
                        ? Math.toIntExact(Math.min(latestPresentedGpuSamples, Integer.MAX_VALUE)) : 0;
        int rendererGpuAgeFrames = sourceRendererGpuAvailable
                ? rendererGpuSampleAgeFrames
                : presentedGpuAvailable ? presentedGpuSampleAgeFrames : Integer.MAX_VALUE;
        String rendererGpuSource = sourceRendererGpuAvailable
                ? "SOURCE_RENDERER_CB"
                : presentedGpuAvailable ? "PRESENTED_CB_BOOTSTRAP" : "UNPROVEN";
        Minecraft minecraft = Minecraft.getInstance();
        int userFrameLimit = minecraft == null || minecraft.options == null
                ? 60 : minecraft.options.framerateLimit().get();
        int profileSourceLimit = frameRateProfileSourceLimitHz();
        if (profileSourceLimit > 0 && (userFrameLimit <= 0 || profileSourceLimit < userFrameLimit)) {
            userFrameLimit = profileSourceLimit;
        }
        float drsMinimumScale = MetallumDrsController.minScaleBound();
        boolean drsAtMinimumScale = MetallumDrsController.isEnabled()
                && MetallumDrsController.currentScale() <= drsMinimumScale + 0.005f
                && MetallumDrsController.scaleDownSettleCounter() == 0;
        AdaptiveSpatialSourceRatePolicy.Decision sourceRateDecision =
                ADAPTIVE_SOURCE_RATE_POLICY.update(
                        new AdaptiveSpatialSourceRatePolicy.Observation(
                                requested,
                                supported,
                                displaySyncEnabled,
                                displayRefreshHz,
                                spatialFrameInterpolationTargetHz(),
                                userFrameLimit,
                                sourceFps,
                                sourceJitterRatio,
                                sourceIntervalSamples,
                                rendererGpuMs,
                                rendererGpuSamples,
                                rendererGpuAgeFrames,
                                rendererCpuFrameMilliseconds,
                                drsAtMinimumScale,
                                rendererGenerationStable,
                                historyValid,
                                ADAPTIVE_FI_POLICY.currentMode()
                                        == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI
                        ),
                        System.nanoTime()
                );
        adaptiveSourceRateDecision = sourceRateDecision;
        if (adaptiveSpatialSourceLimitActive != sourceRateDecision.sourceLimitActive()) {
            adaptiveSpatialSourceLimitActive = sourceRateDecision.sourceLimitActive();
            // Discard the old source cadence and GPU window at both the
            // automatic 60-Hz transition and the controlled real-only probe.
            invalidateAdaptiveTelemetryState();
        }
        long decisionNanos = System.nanoTime();
        FrameRateMode frameRateMode = FrameRateModeSettings.mode();
        AdaptiveSpatialFrameInterpolationPolicy.Mode mode = ADAPTIVE_FI_POLICY.updateInPlace(
                // Keep the actual user request separate from the source-rate
                // admission result. The FI policy must see a temporary source
                // floor miss so it can debounce fallback/recovery instead of
                // treating it as a user disable and resetting that state.
                requested,
                supported,
                displaySyncEnabled,
                displayRefreshHz,
                sourceRateDecision.targetOutputHz(),
                sourceFps,
                sourceJitterRatio,
                sourceIntervalSamples,
                rendererGpuMs,
                rendererGpuSamples,
                adaptiveGpuMilliseconds(1),
                adaptiveGpuSamples(1),
                adaptiveGpuMilliseconds(2),
                adaptiveGpuSamples(2),
                rendererCpuFrameMilliseconds,
                meanDrawableWaitMilliseconds,
                presentationMissRatio,
                Math.toIntExact(Math.min(onGlassIntervalSamples, Integer.MAX_VALUE)),
                backpressureDropsThisFrame,
                generatedDeadlineMissesThisFrame,
                generatedPresentationFailuresThisFrame,
                productionStalePlanFailuresThisFrame,
                productionAdmissionFailuresThisFrame,
                generatedPresenterGpuFailuresThisFrame,
                interpolationGpuFailuresThisFrame,
                productionSetupFailuresThisFrame,
                sourceProducerGpuFailuresThisFrame,
                mandatoryRealPresentationFailuresThisFrame,
                rendererGenerationStable,
                historyValid,
                adaptiveSourceTicketSeen,
                rendererGpuSampleAgeFrames,
                interpolationGpuSampleAgeFrames,
                presentationGpuSampleAgeFrames,
                frameRateMode != FrameRateMode.STABLE_FPS,
                profileAdmissionAllowed,
                userFrameLimit == 30,
                frameRateMode == FrameRateMode.MANUAL && profileSourceLimit > 0,
                decisionNanos
        );
        logAdaptiveAdmission(
                requested,
                supported,
                profileAdmissionAllowed,
                displaySyncEnabled,
                displayRefreshHz,
                userFrameLimit,
                drsAtMinimumScale,
                rendererGenerationStable,
                historyValid,
                sourceFps,
                sourceJitterRatio,
                rendererGpuSource,
                rendererGpuMs,
                rendererGpuSamples,
                rendererGpuAgeFrames,
                latestPresentedGpuMilliseconds,
                latestPresentedGpuSamples,
                presentedGpuSampleAgeFrames,
                adaptiveGpuSampleAgeFrames(1),
                adaptiveGpuSampleAgeFrames(2),
                sourceRateDecision,
                ADAPTIVE_FI_POLICY.currentDecision(),
                decisionNanos
        );
        return mode;
    }

    private static void logAdaptiveAdmission(
            final boolean requested,
            final boolean supported,
            final boolean profileAdmissionAllowed,
            final boolean displaySyncEnabled,
            final int displayRefreshHz,
            final int userFrameLimit,
            final boolean drsAtMinimumScale,
            final boolean rendererGenerationStable,
            final boolean historyValid,
            final double sourceFps,
            final double sourceJitterRatio,
            final String rendererGpuSource,
            final double rendererGpuMilliseconds,
            final int rendererGpuSamples,
            final int rendererGpuAgeFrames,
            final double presentedGpuMilliseconds,
            final long presentedGpuSamples,
            final int presentedGpuAgeFrames,
            final int interpolationGpuAgeFrames,
            final int outputGpuAgeFrames,
            final AdaptiveSpatialSourceRatePolicy.Decision sourceDecision,
            final AdaptiveSpatialFrameInterpolationPolicy.Decision fiDecision,
            final long nowNanos
    ) {
        FrameRateMode profileMode = FrameRateModeSettings.mode();
        AdaptiveFrameRateModeController.Phase profilePhase = FRAME_RATE_MODE_CONTROLLER.phase();
        int profileSourceLimit = FRAME_RATE_MODE_CONTROLLER.sourceLimitHz();
        int profileDrsTarget = FRAME_RATE_MODE_CONTROLLER.drsTargetHz();
        boolean profileStateChanged = profileMode != lastLoggedProfileMode
                || profilePhase != lastLoggedProfilePhase
                || profileAdmissionAllowed != lastLoggedProfileAdmissionAllowed
                || profileSourceLimit != lastLoggedProfileSourceLimit
                || profileDrsTarget != lastLoggedProfileDrsTarget;
        boolean stateChanged = requested != lastLoggedAdaptiveRequested
                || supported != lastLoggedAdaptiveSupported
                || sourceDecision.phase() != lastLoggedAdaptiveSourcePhase
                || sourceDecision.reason() != lastLoggedAdaptiveSourceReason
                || fiDecision.mode() != lastLoggedAdaptiveFiMode
                || fiDecision.reason().reportsImmediateAdmissionChangeFrom(lastLoggedAdaptiveFiReason)
                || profileStateChanged;
        boolean periodicDiagnostics = requested || isBenchmarkScalerOverrideActive()
                || FrameRateProfileSmokeStimulus.enabled();
        if (!stateChanged && (!periodicDiagnostics || lastAdaptiveAdmissionLogNanos != Long.MIN_VALUE
                && nowNanos - lastAdaptiveAdmissionLogNanos < 1_000_000_000L)) {
            return;
        }
        lastAdaptiveAdmissionLogNanos = nowNanos;
        lastLoggedAdaptiveRequested = requested;
        lastLoggedAdaptiveSupported = supported;
        lastLoggedAdaptiveSourcePhase = sourceDecision.phase();
        lastLoggedAdaptiveSourceReason = sourceDecision.reason();
        lastLoggedAdaptiveFiMode = fiDecision.mode();
        lastLoggedAdaptiveFiReason = fiDecision.reason();
        lastLoggedProfileMode = profileMode;
        lastLoggedProfilePhase = profilePhase;
        lastLoggedProfileAdmissionAllowed = profileAdmissionAllowed;
        lastLoggedProfileSourceLimit = profileSourceLimit;
        lastLoggedProfileDrsTarget = profileDrsTarget;
        Metallum.LOGGER.info(
                "Adaptive Spatial FI admission requested={} supported={} profile_mode={} profile_phase={} profile_admission_allowed={} vsync={} refresh_hz={} user_cap_fps={} requested_target_hz={} effective_target_hz={} source_phase={} source_reason={} source_cap_active={} source_allow_fi={} fi_mode={} fi_reason={} confirmation_frames={} recovery_gate_mask={} source_fps={} source_jitter={} cadence_samples={} renderer_gpu_source={} renderer_gpu_ms={} renderer_gpu_samples={} renderer_gpu_age_frames={} presented_gpu_ms={} presented_gpu_samples={} presented_gpu_age_frames={} fi_gpu_ms={} fi_gpu_samples={} fi_gpu_age_frames={} output_gpu_ms={} output_gpu_samples={} output_gpu_age_frames={} cpu_frame_ms={} drs_at_floor={} on_glass_intervals={} miss_ratio={} drawable_wait_ms={} backpressure_drops={} late_generated_drops={} generated_deadline_misses={} generated_presentation_failures={} stale_pacing_plan_drops={} production_admission_failures={} generated_presenter_gpu_failures={} interpolation_gpu_failures={} production_setup_failures={} source_producer_gpu_failures={} mandatory_real_presentation_failures={} renderer_stable={} history_valid={} at_nanos={}",
                requested,
                supported,
                profileMode,
                profilePhase,
                profileAdmissionAllowed,
                displaySyncEnabled,
                displayRefreshHz,
                userFrameLimit,
                sourceDecision.requestedOutputHz(),
                sourceDecision.targetOutputHz(),
                sourceDecision.phase(),
                sourceDecision.reason(),
                sourceDecision.sourceLimitActive(),
                sourceDecision.allowFrameInterpolation(),
                fiDecision.mode(),
                fiDecision.reason(),
                fiDecision.confirmationFrames(),
                ADAPTIVE_FI_POLICY.recoveryGateMask(nowNanos),
                finiteLabel(sourceFps),
                finiteLabel(sourceJitterRatio),
                sourceIntervalSamples,
                rendererGpuSource,
                finiteLabel(rendererGpuMilliseconds),
                rendererGpuSamples,
                rendererGpuAgeFrames,
                finiteLabel(presentedGpuMilliseconds),
                presentedGpuSamples,
                presentedGpuAgeFrames,
                finiteLabel(adaptiveGpuMilliseconds(1)),
                adaptiveGpuSamples(1),
                interpolationGpuAgeFrames,
                finiteLabel(adaptiveGpuMilliseconds(2)),
                adaptiveGpuSamples(2),
                outputGpuAgeFrames,
                finiteLabel(rendererCpuFrameMilliseconds),
                drsAtMinimumScale,
                onGlassIntervalSamples,
                finiteLabel(presentationMissRatio),
                finiteLabel(meanDrawableWaitMilliseconds),
                backpressureDropsThisFrame,
                lateGeneratedDropsThisFrame,
                generatedDeadlineMissesThisFrame,
                generatedPresentationFailuresThisFrame,
                productionStalePlanFailuresThisFrame,
                productionAdmissionFailuresThisFrame,
                generatedPresenterGpuFailuresThisFrame,
                interpolationGpuFailuresThisFrame,
                productionSetupFailuresThisFrame,
                sourceProducerGpuFailuresThisFrame,
                mandatoryRealPresentationFailuresThisFrame,
                rendererGenerationStable,
                historyValid,
                nowNanos
        );
        if (FrameRateProfileSmokeStimulus.enabled()) {
            logFrameRateProfileReceipt(
                    profileMode,
                    profilePhase,
                    profileSourceLimit,
                    profileDrsTarget,
                    requested,
                    supported,
                    displayRefreshHz,
                    sourceFps,
                    sourceJitterRatio,
                    rendererGenerationStable,
                    fiDecision,
                    nowNanos
            );
        }
    }

    private static void logFrameRateProfileReceipt(
            final FrameRateMode profileMode,
            final AdaptiveFrameRateModeController.Phase profilePhase,
            final int sourceLimitHz,
            final int drsTargetHz,
            final boolean requested,
            final boolean supported,
            final int refreshHz,
            final double sourceFps,
            final double jitterRatio,
            final boolean rendererGenerationStable,
            final AdaptiveSpatialFrameInterpolationPolicy.Decision fiDecision,
            final long nowNanos
    ) {
        Minecraft minecraft = Minecraft.getInstance();
        int displayWidth = minecraft == null ? 0 : minecraft.getWindow().getWidth();
        int displayHeight = minecraft == null ? 0 : minecraft.getWindow().getHeight();
        int renderWidth = 0;
        int renderHeight = 0;
        if (displayWidth > 0 && displayHeight > 0) {
            Dimensions dimensions = effectiveDimensions(displayWidth, displayHeight);
            renderWidth = dimensions.renderWidth();
            renderHeight = dimensions.renderHeight();
        }
        MetalDevice device = MetalDevice.getInstance();
        long rendererGeneration = device == null ? -1L : device.signedMetalLabRendererGeneration();
        FrameInterpolationRuntimeStatus runtime = device == null
                ? null : device.frameInterpolationRuntimeStatus();
        String runtimeState = runtime == null ? "UNAVAILABLE" : runtime.state().name();
        String runtimeReason = runtime == null ? "DEVICE_UNAVAILABLE" : runtime.reason().name();
        long session = runtime == null ? -1L : runtime.sessionId();
        long generated = runtime == null ? 0L : runtime.presentedGeneratedCount();
        int appliedSourceLimit = device == null ? 0 : device.frameInterpolationSourceLimitHz();
        Metallum.LOGGER.info(
                "FRAME_RATE_PROFILE_RECEIPT mode={} phase={} refresh_hz={} source_cap_hz={} source_cap_applied_hz={} drs_target_hz={} drs_scale={} drs_min_scale={} display_extent={}x{} render_extent={}x{} renderer_generation={} renderer_stable={} requested_fi={} supported_fi={} fi_mode={} fi_reason={} fi_runtime_state={} fi_runtime_reason={} fi_session={} generated_presented={} source_fps={} source_jitter={} cadence_samples={} jitter_stimulus={} at_nanos={}",
                profileMode,
                profilePhase,
                refreshHz,
                sourceLimitHz,
                appliedSourceLimit,
                drsTargetHz,
                finiteLabel(MetallumDrsController.currentScale()),
                finiteLabel(MetallumDrsController.minScaleBound()),
                displayWidth,
                displayHeight,
                renderWidth,
                renderHeight,
                rendererGeneration,
                rendererGenerationStable,
                requested,
                supported,
                fiDecision.mode(),
                fiDecision.reason(),
                runtimeState,
                runtimeReason,
                session,
                generated,
                finiteLabel(sourceFps),
                finiteLabel(jitterRatio),
                profileSourceIntervalSamples,
                FrameRateProfileSmokeStimulus.ordinaryJitter(),
                nowNanos
        );
    }

    public static synchronized boolean adaptiveSpatialSourceLimitActive() {
        return adaptiveSpatialSourceLimitActive;
    }

    public static synchronized AdaptiveSpatialFrameInterpolationPolicy.Mode
            adaptiveSpatialFrameInterpolationMode() {
        return ADAPTIVE_FI_POLICY.currentMode();
    }

    /** Updates the high-level profile once per source frame using already collected telemetry. */
    public static synchronized void updateFrameRateModePolicy(
            final int actualPanelRefreshHz,
            final boolean displaySyncEnabled,
            final boolean frameInterpolationSupported,
            final boolean rendererGenerationStable,
            final boolean frameInterpolationOnGlassActive
    ) {
        if (!worldFrameActive) {
            return;
        }
        long frameToken = currentFrameRatePolicyFrameStartNanos;
        if (frameToken != Long.MIN_VALUE
                && frameToken == lastFrameRateModeEvaluationFrameStartNanos) {
            return;
        }
        if (frameToken != Long.MIN_VALUE) {
            lastFrameRateModeEvaluationFrameStartNanos = frameToken;
        }
        // Benchmarks install concrete scaler overrides and own their DRS target.
        // Suspend the high-level profile for their duration; the next source
        // frame after the override clears will reinitialize its dwell windows.
        if (isBenchmarkScalerOverrideActive()) {
            FRAME_RATE_MODE_CONTROLLER.reset();
            return;
        }
        double sourceFps = profileSourceIntervalMeanNanoseconds > 0.0
                ? 1_000_000_000.0 / profileSourceIntervalMeanNanoseconds : Double.NaN;
        double gpuMs = latestRendererGpuMilliseconds;
        int gpuSamples = Math.toIntExact(Math.min(latestRendererGpuSamples, Integer.MAX_VALUE));
        int gpuAge = rendererGpuSampleAgeFrames;
        boolean freshSourceGpu = gpuSamples > 0 && Double.isFinite(gpuMs)
                && AdaptiveSpatialFrameInterpolationPolicy.isAdaptiveGpuSampleFresh(gpuAge);
        if (!freshSourceGpu) {
            gpuMs = latestPresentedGpuMilliseconds;
            gpuSamples = Math.toIntExact(Math.min(latestPresentedGpuSamples, Integer.MAX_VALUE));
            gpuAge = presentedGpuSampleAgeFrames;
        }
        double pairGpuMs = frameInterpolationOnGlassActive
                && onGlassIntervalSamples > 0 && freshSourceGpu
                        ? adaptiveGpuMilliseconds(1) + 2.0 * adaptiveGpuMilliseconds(2)
                        : Double.NaN;
        Minecraft minecraft = Minecraft.getInstance();
        int userFrameLimit = minecraft == null || minecraft.options == null
                ? 60 : minecraft.options.framerateLimit().get();
        int cadenceSamples = profileSourceIntervalSamples;
        FRAME_RATE_MODE_CONTROLLER.update(
                FrameRateModeSettings.mode(),
                actualPanelRefreshHz,
                MetalFxRenderSettings.getTargetFps(),
                userFrameLimit,
                displaySyncEnabled,
                frameInterpolationSupported,
                rendererGenerationStable,
                sourceFps,
                cadenceSamples,
                gpuMs,
                gpuSamples,
                gpuAge,
                rendererCpuFrameMilliseconds,
                MetallumDrsController.currentScale(),
                MetallumDrsController.minScaleBound(),
                pairGpuMs,
                System.nanoTime()
        );
    }

    public static boolean hasExplicitThirtyFpsSourceLimit() {
        Minecraft minecraft = Minecraft.getInstance();
        if (isFpsLimitActive()) return frameRateProfileSourceLimitHz() == 30;
        return minecraft != null && minecraft.options != null && minecraft.options.framerateLimit().get() == 30;
    }

    public static boolean frameInterpolationRequested(final boolean legacyRequest) {
        if (!worldFrameActive || !RendererConfig.frameInterpolationDiagnosticsEnabled()) {
            return false;
        }
        if (isBenchmarkScalerOverrideActive()) {
            return legacyRequest;
        }
        return frameInterpolationIntent(legacyRequest)
                && (!isFpsLimitActive() || frameRateProfileSourceLimitHz() > 0);
    }

    static boolean manualDynamicFiActive() {
        return worldFrameActive && isFpsLimitActive() && manualFrameInterpolationTargetSourceHz() > 0
                && !MetalFxTemporalScaling.isRequested() && MetalFxSpatialScaling.savedRequestedMode().isDynamic();
    }

    /** Experimental FI requires an explicit Manual setting or a benchmark override. */
    public static boolean frameInterpolationIntent(final boolean requested) {
        return RendererConfig.frameInterpolationDiagnosticsEnabled() && requested
                && (isBenchmarkScalerOverrideActive() || FrameRateModeSettings.mode() == FrameRateMode.MANUAL);
    }

    public static boolean frameRateProfileOwnsSpatialPath() {
        return !isBenchmarkScalerOverrideActive()
                && FrameRateModeSettings.mode().usesAutomaticSpatialDrsFloor();
    }

    public static boolean frameRateProfileFreezesResolution() {
        if (isBenchmarkScalerOverrideActive()) return false;
        // Resolution ownership follows the high-level profile state. In an FI
        // phase, native admission may still be warming or temporarily REAL_ONLY
        // (for example after one source-history gap). Letting DRS resize in
        // that interval invalidates the same history and can create an
        // admission/rescale loop. The profile controller itself leaves the FI
        // phase through RESCALING when GPU pressure requires a new extent.
        return FRAME_RATE_MODE_CONTROLLER.freezeResolution();
    }

    public static int frameRateProfileSourceLimitHz() {
        return isFpsLimitActive() ? manualFrameInterpolationSourceLimitHz() : 0;
    }

    private static synchronized int manualFrameInterpolationSourceLimitHz() {
        long now = System.nanoTime();
        return FI_RESOLUTION_TRANSITION.allowInterpolation(now) ? MANUAL_FI_PACING.sourceLimitAt(now) : 0;
    }

    public static synchronized boolean manualFrameInterpolationRetainsWorkspace() {
        return MANUAL_FI_PACING.retainingWorkspaceAt(System.nanoTime());
    }

    public static synchronized boolean manualFrameInterpolationWorkspaceActive() {
        long now = System.nanoTime();
        return MANUAL_FI_PACING.sourceLimitAt(now) > 0 || MANUAL_FI_PACING.retainingWorkspaceAt(now);
    }

    public static synchronized boolean manualFrameInterpolationProbeActive() {
        return MANUAL_FI_PACING.sourceLimitAt(System.nanoTime()) > 0;
    }

    /** A manual request may legitimately be waiting for enough renderer headroom. */
    public static synchronized FrameInterpolationRuntimeStatus.Reason manualFrameInterpolationPendingReason() {
        if (MANUAL_FI_PACING.targetSourceRate() <= 0 || manualFrameInterpolationProbeActive()) {
            return FrameInterpolationRuntimeStatus.Reason.COORDINATOR_NOT_INSTALLED;
        }
        return MANUAL_FI_PACING.retryPending()
                ? FrameInterpolationRuntimeStatus.Reason.MANUAL_RETRY_PENDING
                : FrameInterpolationRuntimeStatus.Reason.MANUAL_SOURCE_BUDGET;
    }

    /** Experimental panel cadence uses only the limiter currently applied by Manual FI. */
    public static int manualFrameInterpolationPanelSourceRate() {
        return FIXED_PANEL_FI_PACING && FrameRateModeSettings.mode() == FrameRateMode.MANUAL
                ? frameRateProfileSourceLimitHz() : 0;
    }

    static synchronized int manualFrameInterpolationTargetSourceHz() {
        return MANUAL_FI_PACING.targetSourceRate();
    }

    public static synchronized void recordFrameInterpolationPause() {
        MANUAL_FI_PACING.reset();
        long samples = MetalNativeBridge.metallum_frame_interpolation_telemetry_counter_v1(49);
        long time = MetalNativeBridge.metallum_frame_interpolation_telemetry_counter_v1(50);
        if (samples > 0 && time > 0) lastInterpolationCostAtPause = time / (1_000_000.0 * samples);
    }

    public static synchronized boolean hasFrameInterpolationRecoveryHeadroom(
            final int targetSourceRate, final int panelRate
    ) {
        // Vanilla's explicit 30 FPS ceiling is also a valid diagnostic
        // source. Waiting for 35 FPS would permanently prevent recovery.
        int probeRate = targetSourceRate > 0 ? targetSourceRate
                : Math.min(hasExplicitThirtyFpsSourceLimit() ? 30 : 35, panelRate / 2);
        double sourceFps = 1_000_000_000.0 / profileSourceIntervalMeanNanoseconds;
        if (probeRate < 30 || profileSourceIntervalSamples < AdaptiveFrameRateModeController.MIN_CADENCE_SAMPLES
                || !Double.isFinite(sourceFps) || sourceFps < 0.95 * probeRate
                || latestPresentedGpuSamples < AdaptiveFrameRateModeController.MIN_CADENCE_SAMPLES
                || !AdaptiveSpatialFrameInterpolationPolicy.isAdaptiveGpuSampleFresh(presentedGpuSampleAgeFrames)
                || latestPresentedGpuMilliseconds > 850.0 / probeRate) return false;

        // Source and interpolation run serially on the producer queue. Retry
        // only when the observed work still leaves room to beat real-only.
        double fiGpuMilliseconds = lastInterpolationCostAtPause;
        if (!Double.isFinite(fiGpuMilliseconds) || fiGpuMilliseconds <= 0.0) return true;
        double pairRate = 2_000.0 / (latestPresentedGpuMilliseconds + fiGpuMilliseconds);
        double attainableRate = Math.min(Math.min(pairRate, 2.0 * sourceFps), panelRate);
        return attainableRate >= 1.05 * sourceFps;
    }

    /** Updates the temporary cap at the resize boundary with the latest completed timings. */
    public static synchronized void updateManualFrameInterpolationPacing(
            final int requestedSourceRate, final int fallbackSourceRate, final boolean rendererGenerationAvailable,
            final boolean onGlassActive,
            final long session, final long generated
    ) {
        long now = System.nanoTime();
        double sourceFps = profileSourceIntervalMeanNanoseconds > 0.0
                ? 1_000_000_000.0 / profileSourceIntervalMeanNanoseconds : Double.NaN;
        boolean temporal = MetalFxTemporalScaling.isRequested();
        boolean canProbe = requestedSourceRate > 0 && rendererGenerationAvailable
                && FI_RESOLUTION_TRANSITION.allowInterpolation(now)
                && (temporal || ADAPTIVE_FI_POLICY.recoveryDwellElapsed(now))
                && profileSourceIntervalSamples >= AdaptiveFrameRateModeController.MIN_CADENCE_SAMPLES
                && latestPresentedGpuSamples >= AdaptiveFrameRateModeController.MIN_CADENCE_SAMPLES
                && AdaptiveSpatialFrameInterpolationPolicy.isAdaptiveGpuSampleFresh(presentedGpuSampleAgeFrames);
        int lastTarget = MANUAL_FI_PACING.targetSourceRate();
        int lastCap = MANUAL_FI_PACING.sourceLimit();
        boolean transportFailure = generatedPresentationFailuresThisFrame > 0 || productionAdmissionFailuresThisFrame > 0
                || generatedPresenterGpuFailuresThisFrame > 0 || interpolationGpuFailuresThisFrame > 0
                || productionSetupFailuresThisFrame > 0 || sourceProducerGpuFailuresThisFrame > 0
                || mandatoryRealPresentationFailuresThisFrame > 0;
        MANUAL_FI_PACING.update(requestedSourceRate, fallbackSourceRate, sourceFps,
                canProbe && latestPresentedGpuMilliseconds <= 850.0 / requestedSourceRate,
                canProbe && fallbackSourceRate > 0 && latestPresentedGpuMilliseconds <= 850.0 / fallbackSourceRate,
                onGlassActive, session, generated, now,
                transportFailure, backpressureDropsThisFrame > 0, temporal);
        int targetSourceRate = MANUAL_FI_PACING.targetSourceRate();
        if (lastTarget != targetSourceRate || lastCap != MANUAL_FI_PACING.sourceLimit()) {
            Metallum.LOGGER.info("Manual FI pacing: requested_source_hz={} source_target_hz={} source_cap_hz={} shown_generated={} real_fps={} render_gpu_ms={}",
                    requestedSourceRate, targetSourceRate, MANUAL_FI_PACING.sourceLimit(), generated,
                    finiteLabel(sourceFps), finiteLabel(latestPresentedGpuMilliseconds));
        }
    }

    public static int frameRateProfileDrsTargetHz() {
        return isBenchmarkScalerOverrideActive() ? 0 : FRAME_RATE_MODE_CONTROLLER.drsTargetHz();
    }

    public static AdaptiveFrameRateModeController.Phase frameRateProfilePhase() {
        return FRAME_RATE_MODE_CONTROLLER.phase();
    }

    /** Requests one small real renderer resize, available only to the guarded profile smoke. */
    public static boolean requestFrameRateProfileSmokeResize() {
        if (!FrameRateProfileSmokeStimulus.enabled()
                || !FRAME_RATE_MODE_CONTROLLER.beginControlledScaleTransitionForSmoke(System.nanoTime())) {
            return false;
        }
        return true;
    }

    public static boolean isBenchmarkScalerOverrideActive() {
        return MetalFxSpatialScaling.isBenchmarkOverrideActive()
                || MetalFxTemporalScaling.isBenchmarkOverrideActive();
    }

    public static boolean isFpsLimitActive() {
        return worldFrameActive && MetalDevice.getInstance() != null
                && !isBenchmarkScalerOverrideActive() && MetalFxRenderSettings.isFpsLimitEnabled();
    }

    public static boolean isAdaptiveSpatialFiRequested() {
        return !MetalFxTemporalScaling.isRequested()
                && MetalFxSpatialScaling.isRequested()
                && frameInterpolationRequested(
                        com.metallum.client.renderer.RendererConfig.load().frameInterpolation());
    }


    public static synchronized String adaptiveSpatialFrameInterpolationLabel(
            final AdaptiveSpatialFrameInterpolationPolicy.Mode mode
    ) {
        return adaptiveSpatialFrameInterpolationLabel(
                mode, ADAPTIVE_FI_POLICY.currentDecision().reason());
    }

    public static synchronized String adaptiveSpatialFrameInterpolationLabel(
            final AdaptiveSpatialFrameInterpolationPolicy.Mode mode,
            final AdaptiveSpatialFrameInterpolationPolicy.Reason fiReason
    ) {
        return AdaptiveSpatialFrameInterpolationPolicy.statusLabel(
                mode, fiReason, adaptiveSourceRateDecision.targetOutputHz());
    }

    private static String targetLabel(final AdaptiveSpatialSourceRatePolicy.Decision decision) {
        return String.format(Locale.ROOT, "adaptive %d Hz", decision.targetOutputHz());
    }

    public static synchronized void observeNativeCadenceStatus(
            final FrameInterpolationRuntimeStatus status, final long nowNanos
    ) {
        ADAPTIVE_FI_POLICY.observeNativeCadenceStatus(status, nowNanos);
    }

    public static synchronized void resetAdaptiveSpatialFrameInterpolation() {
        FI_RESOLUTION_TRANSITION.reset();
        MANUAL_FI_PACING.reset();
        ADAPTIVE_SOURCE_RATE_POLICY.reset();
        ADAPTIVE_FI_POLICY.reset(System.nanoTime());
        adaptiveSourceRateDecision = new AdaptiveSpatialSourceRatePolicy.Decision(
                AdaptiveSpatialSourceRatePolicy.Phase.REAL_ONLY,
                AdaptiveSpatialSourceRatePolicy.Reason.USER_DISABLED,
                60,
                120,
                false,
                false
        );
        adaptiveSpatialSourceLimitActive = false;
        FRAME_RATE_MODE_CONTROLLER.reset();
        lastFrameRateModeEvaluationFrameStartNanos = Long.MIN_VALUE;
        previousFrameRatePolicyFrameStartNanos = Long.MIN_VALUE;
        profileSourceIntervalMeanNanoseconds = 0.0;
        profileSourceIntervalSamples = 0;
        lastAdaptiveAdmissionLogNanos = Long.MIN_VALUE;
        lastLoggedAdaptiveSourcePhase = null;
        lastLoggedAdaptiveSourceReason = null;
        lastLoggedAdaptiveFiMode = null;
        lastLoggedAdaptiveFiReason = null;
        lastLoggedProfileMode = null;
        lastLoggedProfilePhase = null;
        lastLoggedProfileAdmissionAllowed = false;
        lastLoggedProfileSourceLimit = Integer.MIN_VALUE;
        lastLoggedProfileDrsTarget = Integer.MIN_VALUE;
        FrameRateProfileSmokeStimulus.clear();
        invalidateAdaptiveTelemetryState();
    }

    private static void resetSourceCadence() {
        sourceIntervalMeanNanoseconds = 0.0;
        sourceIntervalVarianceNanosecondsSquared = 0.0;
        sourceIntervalSamples = 0;
        previousRendererFrameStartNanos = Long.MIN_VALUE;
    }

    private static void invalidateAdaptiveTelemetryState() {
        if (adaptiveInputsInvalidated) {
            return;
        }
        adaptiveInputsInvalidated = true;
        rebaselineNextTelemetrySnapshot = true;
        lastAdaptiveSourceAttempts = Long.MIN_VALUE;
        adaptiveSourceTicketSeen = false;
        Arrays.fill(TELEMETRY_GPU_MS, Double.NaN);
        Arrays.fill(TELEMETRY_GPU_SAMPLES, 0L);
        PACING_WINDOW.reset();
        resetSourceCadence();
        latestRendererGpuMilliseconds = Double.NaN;
        latestRendererGpuSamples = 0L;
        rendererGpuSampleAgeFrames = Integer.MAX_VALUE;
        lastRendererGpuAgeFrameStartNanos = Long.MIN_VALUE;
        latestPresentedGpuMilliseconds = Double.NaN;
        latestPresentedGpuSamples = 0L;
        presentedGpuSampleAgeFrames = Integer.MAX_VALUE;
        rendererGpuSampleUpdatedThisFrame = false;
        interpolationGpuSampleAgeFrames = Integer.MAX_VALUE;
        presentationGpuSampleAgeFrames = Integer.MAX_VALUE;
        rendererCpuFrameMilliseconds = Double.NaN;
        clearAdaptiveSignalDeltas();
        onGlassIntervalSamples = 0L;
        rollingMisses = 0L;
        rollingPacingIntervals = 0L;
        rollingDrawableWaitSamples = 0L;
        rollingDrawableWaitNanoseconds = 0L;
        presentationMissRatio = Double.NaN;
        meanDrawableWaitMilliseconds = Double.NaN;
    }

    private static void clearAdaptiveSignalDeltas() {
        backpressureDropsThisFrame = 0L;
        lateGeneratedDropsThisFrame = 0L;
        generatedDeadlineMissesThisFrame = 0L;
        generatedPresentationFailuresThisFrame = 0L;
        productionStalePlanFailuresThisFrame = 0L;
        productionAdmissionFailuresThisFrame = 0L;
        generatedPresenterGpuFailuresThisFrame = 0L;
        interpolationGpuFailuresThisFrame = 0L;
        productionSetupFailuresThisFrame = 0L;
        sourceProducerGpuFailuresThisFrame = 0L;
        mandatoryRealPresentationFailuresThisFrame = 0L;
    }

    private static double recentGpuMilliseconds(final int stage) {
        return stage < 0 || stage >= TELEMETRY_GPU_MS.length
                || (stage > 0 && gpuSampleAge(stage) > 60)
                ? Double.NaN : TELEMETRY_GPU_MS[stage];
    }

    private static int recentGpuSamples(final int stage) {
        if (stage < 0 || stage >= TELEMETRY_GPU_SAMPLES.length
                || (stage > 0 && gpuSampleAge(stage) > 60)) {
            return 0;
        }
        return Math.toIntExact(Math.min(TELEMETRY_GPU_SAMPLES[stage], Integer.MAX_VALUE));
    }

    private static double adaptiveGpuMilliseconds(final int stage) {
        if (stage <= 0 || stage >= TELEMETRY_GPU_MS.length
                || !AdaptiveSpatialFrameInterpolationPolicy.isAdaptiveGpuSampleFresh(gpuSampleAge(stage))) {
            return Double.NaN;
        }
        return TELEMETRY_GPU_MS[stage];
    }

    private static int adaptiveGpuSamples(final int stage) {
        if (stage <= 0 || stage >= TELEMETRY_GPU_SAMPLES.length
                || !AdaptiveSpatialFrameInterpolationPolicy.isAdaptiveGpuSampleFresh(gpuSampleAge(stage))) {
            return 0;
        }
        return Math.toIntExact(Math.min(TELEMETRY_GPU_SAMPLES[stage], Integer.MAX_VALUE));
    }

    private static int adaptiveGpuSampleAgeFrames(final int stage) {
        if (stage <= 0 || stage >= TELEMETRY_GPU_MS.length) return Integer.MAX_VALUE;
        return gpuSampleAge(stage);
    }

    private static int gpuSampleAge(final int stage) {
        return stage == 1 ? interpolationGpuSampleAgeFrames : presentationGpuSampleAgeFrames;
    }

    public static Type activeType() {
        if (MetalFxTemporalScaling.isActive()) {
            return Type.TEMPORAL;
        }
        if (MetalFxSpatialScaling.isActive()) {
            return Type.SPATIAL;
        }
        return Type.NONE;
    }

    public static boolean isActive() {
        return activeType() != Type.NONE;
    }

    /** Spatial can be active only when the user selected the Spatial mode. */
    public static boolean isSpatialPathActive() {
        return MetalFxSpatialScaling.isActive();
    }

    public static MetalFxUpscalingMode requestedMode() {
        if (MetalFxTemporalScaling.isRequested()) {
            if (com.metallum.client.renderer.RendererConfig.load().frameInterpolation()) {
                return MetalFxUpscalingMode.TEMPORAL_FI;
            }
            return MetalFxUpscalingMode.TEMPORAL;
        }
        if (MetalFxSpatialScaling.isRequested()) {
            if (com.metallum.client.renderer.RendererConfig.load().frameInterpolation()) {
                return MetalFxUpscalingMode.SPATIAL_FI;
            }
            return MetalFxUpscalingMode.SPATIAL;
        }
        return MetalFxUpscalingMode.OFF;
    }

    /** Returns the saved advanced choice even while a top-level profile owns runtime rendering. */
    public static MetalFxUpscalingMode savedRequestedMode() {
        if (MetalFxTemporalScaling.savedRequestedMode().enabled()) {
            return com.metallum.client.renderer.RendererConfig.load().frameInterpolation()
                    ? MetalFxUpscalingMode.TEMPORAL_FI : MetalFxUpscalingMode.TEMPORAL;
        }
        SpatialScalingMode savedSpatial = MetalFxSpatialScaling.savedRequestedMode();
        if (savedSpatial.enabled() || savedSpatial == SpatialScalingMode.AUTO) {
            return com.metallum.client.renderer.RendererConfig.load().frameInterpolation()
                    ? MetalFxUpscalingMode.SPATIAL_FI : MetalFxUpscalingMode.SPATIAL;
        }
        return MetalFxUpscalingMode.OFF;
    }

    /** Applies a legacy composite selection for callers that explicitly request both settings. */
    public static void setRequestedMode(final MetalFxUpscalingMode mode) {
        MetalFxUpscalingMode selected = mode == null ? MetalFxUpscalingMode.OFF : mode;
        applyUpscalerMode(selected);
        setFrameInterpolation(selected.isFrameInterpolationEnabled());
    }

    public static void setRequestedModeFromAdvancedConfig(final MetalFxUpscalingMode mode) {
        FrameRateModeSettings.leaveProfileForAdvancedOverride(false);
        applyUpscalerMode(mode == null ? MetalFxUpscalingMode.OFF : mode.upscalerOnly());
        setFrameInterpolation(false);
    }

    public static void setMinimumScaleFromAdvancedConfig(final int sliderValue) {
        MetalFxRenderSettings.MinimumScale scale = MetalFxRenderSettings.MinimumScale.fromSliderValue(sliderValue);
        FrameRateModeSettings.leaveProfileForAdvancedOverride(true);
        MetalFxRenderSettings.setMinimumScale(scale);
    }

    private static void applyUpscalerMode(final MetalFxUpscalingMode mode) {
        resetAdaptiveSpatialFrameInterpolation();
        switch (mode) {
            case OFF -> {
                MetalFxSpatialScaling.setRequestedMode(SpatialScalingMode.OFF);
                MetalFxTemporalScaling.setRequestedMode(TemporalScalingMode.OFF);
                MetallumDrsController.setEnabled(false);
            }
            case SPATIAL -> MetalFxSpatialScaling.setRequestedMode(SpatialScalingMode.SPATIAL);
            case SPATIAL_FI -> MetalFxSpatialScaling.setRequestedMode(SpatialScalingMode.PERFORMANCE);
            case TEMPORAL, TEMPORAL_FI -> MetalFxTemporalScaling.setRequestedMode(TemporalScalingMode.TEMPORAL);
        }
    }

    public static void setFrameInterpolationFromAdvancedConfig(final boolean enabled) {
        FrameRateModeSettings.leaveProfileForAdvancedOverride();
        setFrameInterpolation(enabled);
        resetAdaptiveSpatialFrameInterpolation();
    }

    public static boolean savedFrameInterpolation() {
        return RendererConfig.load().frameInterpolation();
    }

    public static MetalFxRenderSettings.OutputResolution outputResolution() {
        return isBenchmarkScalerOverrideActive() ? MetalFxRenderSettings.OutputResolution.NATIVE
                : MetalFxRenderSettings.load().outputResolution();
    }

    /** Activates a top-level profile without overwriting independent saved scaler/FI choices. */
    public static void setFrameRateModeProfileOverride(final FrameRateMode mode) {
        MetalFxTemporalScaling.setFrameRateProfileOverride(mode);
        MetalFxSpatialScaling.setFrameRateProfileOverride(mode.usesAutomaticSpatialDrsFloor());
        if (mode != FrameRateMode.MANUAL) {
            MetallumDrsController.setEnabled(true);
            if (!isBenchmarkScalerOverrideActive()) {
                if (mode == FrameRateMode.NO_GENERATION) {
                    MetallumDrsController.setScaleBounds(MetallumDrsController.ABSOLUTE_MIN_SCALE,
                            MetallumDrsController.MAX_SCALE);
                }
                MetallumDrsController.setScaleForDynamicMode(MetallumDrsController.MIN_SCALE);
                MetallumDrsController.clearFeedbackHistory();
            }
            return;
        }
        boolean temporalDynamic = MetalFxTemporalScaling.isRequested()
                && MetalFxTemporalScaling.requestedMode().isDynamic();
        boolean spatialDynamic = !MetalFxTemporalScaling.isRequested()
                && MetalFxSpatialScaling.isRequested()
                && MetalFxSpatialScaling.requestedMode().isDynamic();
        MetallumDrsController.setEnabled(temporalDynamic || spatialDynamic);
    }

    private static void setFrameInterpolation(final boolean enabled) {
        RendererConfig current = RendererConfig.load();
        boolean allowed = enabled && RendererConfig.frameInterpolationDiagnosticsEnabled();
        if (current.frameInterpolation() != allowed) {
            current.withFrameInterpolation(allowed).save();
        }
    }

    /**
     * Feeds DRS with one fresh, completed GPU sample from the command buffer
     * that rendered the real frame. The native side returns zero until it has
     * a new completion, so sampling once per render frame is sufficient.
     */
    public static void updateDynamicResolution() {
        FrameRateModeSettings.ensureProfileRuntimeApplied();
        // The title panorama and loading UI render at display resolution.
        // Their 60/30/10 FPS menu/AFK caps must never drive world scaler transitions.
        if (!worldFrameActive && !isResolutionOverlayEnabled()) {
            return;
        }
        // Configuration is lazily loaded, including on the first rendered
        // frame after a client restart. Derive controller ownership from the
        // admitted scaler every frame so a persisted dynamic choice cannot
        // silently behave like a fixed preset until the user changes it again.
        boolean temporalDynamic = worldFrameActive && MetalFxTemporalScaling.requestedMode().isDynamic()
                && !MetalFxTemporalScaling.isRuntimeDisabled();
        boolean profileOwnsSpatial = frameRateProfileOwnsSpatialPath();
        boolean benchmarkOverride = isBenchmarkScalerOverrideActive();
        boolean interpolationIntent = frameInterpolationIntent(savedFrameInterpolation());
        boolean spatialFrameInterpolationRequested = !MetalFxTemporalScaling.isRequested()
                && MetalFxSpatialScaling.isRequested()
                && !MetalFxSpatialScaling.isRuntimeDisabled()
                && interpolationIntent;
        boolean spatialDynamic = worldFrameActive && !MetalFxTemporalScaling.isRequested()
                && MetalFxSpatialScaling.isRequested()
                && !MetalFxSpatialScaling.isRuntimeDisabled()
                && MetalFxSpatialScaling.requestedMode().isDynamic()
                && (!spatialFrameInterpolationRequested || !benchmarkOverride);
        boolean dynamic = temporalDynamic || spatialDynamic;
        boolean guardFiResize = !benchmarkOverride && interpolationIntent && !temporalDynamic;
        boolean profileFreeze = profileOwnsSpatial && FrameRateProfileSmokeStimulus.enabled()
                && frameRateProfileFreezesResolution();
        if (dynamic) {
            MetallumDrsController.setEnabled(true);
            if (temporalDynamic) {
                MetalFxTemporalScaling.configureDynamicBounds();
            } else if (spatialDynamic) {
                float automaticFloor = profileOwnsSpatial
                        ? MetallumDrsController.ABSOLUTE_MIN_SCALE
                        : MetallumDrsController.MIN_SCALE;
                float minimumScale = isBenchmarkScalerOverrideActive() || profileOwnsSpatial
                        ? automaticFloor
                        : MetalFxRenderSettings.load().minimumScale().resolve(
                                automaticFloor, MetallumDrsController.ABSOLUTE_MIN_SCALE);
                float previousScale = MetallumDrsController.currentScale();
                MetallumDrsController.setScaleBounds(minimumScale, MetallumDrsController.MAX_SCALE);
                long now = System.nanoTime();
                if (FI_RESOLUTION_TRANSITION.takeInitialScale(now) && guardFiResize && !profileOwnsSpatial && !isFpsLimitActive()
                        && previousScale == MetallumDrsController.MAX_SCALE) {
                    int width = MetalFxSpatialScaling.configuredDisplayWidth(1);
                    int height = MetalFxSpatialScaling.configuredDisplayHeight(1);
                    int outputWidth = MetalFxRenderSettings.OutputResolution.scaledDimension(
                            width, outputResolution().scale(width, height));
                    MetallumDrsController.setScaleForDynamicMode(initialSpatialFiScale(outputWidth));
                }
                if (guardFiResize) recordFiResize(previousScale, now);
            }
        } else if (worldFrameActive) {
            // Disabling resets the controller to its fixed/manual 0.50 floor.
            MetallumDrsController.setEnabled(false);
        }
        boolean measureFi = worldFrameActive && interpolationIntent;
        boolean overlay = isResolutionOverlayEnabled();
        if (!dynamic) {
            DRS_TARGET_POLICY.reset();
            if (!overlay && !measureFi) {
                return;
            }
            // Fixed scaler profiles also need fresh FI timing and failure feedback.
            if (measureFi) {
                refreshAdaptiveTelemetry();
            }
        } else {
            refreshAdaptiveTelemetry();
            MetalDevice device = MetalDevice.getInstance();
            int displayRefreshHz = device == null ? 60 : device.displayRefreshRateHz();
            double sourceFps = sourceIntervalMeanNanoseconds > 0.0
                    ? 1_000_000_000.0 / sourceIntervalMeanNanoseconds : 0.0;
            Minecraft minecraft = Minecraft.getInstance();
            int requestedFps = minecraft == null || minecraft.options == null
                    ? 60 : minecraft.options.framerateLimit().get();
            boolean displaySyncEnabled = minecraft != null
                    && minecraft.options != null
                    && minecraft.options.enableVsync().get();
            if (!isBenchmarkScalerOverrideActive()) {
                int sourceLimit = frameRateProfileSourceLimitHz();
                float target = sourceLimit > 0 ? sourceLimit : MetalFxRenderSettings.getTargetFps();
                if (temporalDynamic && interpolationIntent && sourceLimit <= 0
                        && displaySyncEnabled && device != null && device.supportsRequestedFrameInterpolation()) {
                    // FI can fill the display between real frames. Budget the
                    // renderer against the intended real cadence, even while warming.
                    target = Math.min(target, displayRefreshHz * 0.5f);
                }
                // The explicit MacLuma limiter replaces vanilla's cap during play.
                if (!interpolationIntent && !isFpsLimitActive() && requestedFps > 0 && requestedFps < 260) {
                    target = Math.min(target, requestedFps);
                }
                MetallumDrsController.setTargetFramesPerSecond(target);
            } else {
                requestedFps = AdaptiveDrsTargetPolicy.resolveRequestedTargetHz(
                        displayRefreshHz,
                        requestedFps,
                        spatialFrameInterpolationRequested,
                        displaySyncEnabled,
                        spatialFrameInterpolationTargetHz()
                );
                MetallumDrsController.setTargetFramesPerSecond(
                        DRS_TARGET_POLICY.update(
                            displayRefreshHz,
                            requestedFps,
                            sourceFps,
                            sourceIntervalMeanNanoseconds > 0.0
                                    ? Math.sqrt(sourceIntervalVarianceNanosecondsSquared)
                                            / sourceIntervalMeanNanoseconds
                                    : Double.NaN,
                            sourceIntervalSamples
                        )
                );
            }
        }

        double completedFrameSeconds;
        try {
            // One consumer: the HUD must never take a second sample away from DRS.
            completedFrameSeconds = MetalNativeBridge.metallum_drs_consume_completed_frame_time_seconds();
        } catch (RuntimeException | LinkageError unavailable) {
            if (overlay) DrsResolutionOverlayHud.gpuTimingUnavailable();
            if (dynamic) throw unavailable; // Preserve the existing DRS failure contract.
            return; // Optional native/fixed-resolution HUD telemetry fails in isolation.
        }
        if (overlay) {
            DrsResolutionOverlayHud.completedGpuSeconds(completedFrameSeconds);
        }
        long now = System.nanoTime();
        boolean allowFeedback = !profileFreeze && (benchmarkOverride
                || FI_RESOLUTION_TRANSITION.worldFeedbackReady(now)
                    && (!guardFiResize || FI_RESOLUTION_TRANSITION.allowFeedback(now)));
        if (dynamic) {
            boolean live = !benchmarkOverride && !interpolationIntent;
            if (Double.isFinite(completedFrameSeconds) && completedFrameSeconds > 0.0) {
                latestPresentedGpuMilliseconds = completedFrameSeconds * 1_000.0;
                latestPresentedGpuSamples = saturatingAdd(latestPresentedGpuSamples, 1L);
                presentedGpuSampleAgeFrames = 0;
                if (allowFeedback) {
                    updateScalerFeedback(completedFrameSeconds, guardFiResize, now, live);
                }
            } else if (rendererGpuSampleUpdatedThisFrame
                    && Double.isFinite(TELEMETRY_GPU_MS[0])) {
                if (allowFeedback) {
                    updateScalerFeedback(TELEMETRY_GPU_MS[0] / 1_000.0, guardFiResize, now, live);
                }
            } else {
                presentedGpuSampleAgeFrames = saturatingIncrement(presentedGpuSampleAgeFrames);
            }
        } else if (measureFi) {
            if (Double.isFinite(completedFrameSeconds) && completedFrameSeconds > 0.0) {
                latestPresentedGpuMilliseconds = completedFrameSeconds * 1_000.0;
                latestPresentedGpuSamples = saturatingAdd(latestPresentedGpuSamples, 1L);
                presentedGpuSampleAgeFrames = 0;
            } else {
                presentedGpuSampleAgeFrames = saturatingIncrement(presentedGpuSampleAgeFrames);
            }
        }
    }

    private static void refreshAdaptiveTelemetry() {
        rendererGpuSampleUpdatedThisFrame = false;
        // Admission runs before GameRenderer.render. Use the last completed
        // render's token, which survives recordRendererFrameEnd.
        long ageFrameToken = currentFrameRatePolicyFrameStartNanos;
        long lastAgedFrameToken = lastRendererGpuAgeFrameStartNanos;
        boolean advanceRendererGpuAge = ageFrameToken != Long.MIN_VALUE
                && ageFrameToken != lastAgedFrameToken;
        if (advanceRendererGpuAge) {
            lastRendererGpuAgeFrameStartNanos = ageFrameToken;
        }
        if (MetalNativeBridge.metallum_frame_interpolation_adaptive_snapshot_v1() != 1) {
            if (!adaptiveInputsInvalidated) {
                if (advanceRendererGpuAge) {
                    rendererGpuSampleAgeFrames = advanceRendererGpuSampleAgeForFrame(
                            rendererGpuSampleAgeFrames, ageFrameToken, lastAgedFrameToken
                    );
                }
                interpolationGpuSampleAgeFrames = saturatingIncrement(interpolationGpuSampleAgeFrames);
                presentationGpuSampleAgeFrames = saturatingIncrement(presentationGpuSampleAgeFrames);
                clearAdaptiveSignalDeltas();
                advancePacingWindow(0, 0, 0, 0);
            }
            return;
        }
        for (int field = 0; field < ADAPTIVE_SNAPSHOT_FIELDS; field++) {
            TELEMETRY_CURRENT[field] =
                    MetalNativeBridge.metallum_frame_interpolation_adaptive_snapshot_field_v1(field);
        }

        long sourceAttempts = MetalNativeBridge.metallum_frame_interpolation_telemetry_counter_v1(
                ADAPTIVE_SOURCE_ATTEMPTS_SELECTOR
        );
        if (adaptiveInputsInvalidated || rebaselineNextTelemetrySnapshot
                || lastAdaptiveSourceAttempts == Long.MIN_VALUE) {
            lastAdaptiveSourceAttempts = sourceAttempts;
            adaptiveSourceTicketSeen = false;
        } else if (sourceAttempts > lastAdaptiveSourceAttempts) {
            // sourceAttempts advances only when a committed production ticket
            // crosses the coordinator's publish frontier in this telemetry epoch.
            adaptiveSourceTicketSeen = true;
        }
        lastAdaptiveSourceAttempts = sourceAttempts;

        if (adaptiveInputsInvalidated || rebaselineNextTelemetrySnapshot) {
            System.arraycopy(TELEMETRY_CURRENT, 0, TELEMETRY_LAST, 0, ADAPTIVE_SNAPSHOT_FIELDS);
            clearAdaptiveSignalDeltas();
            rebaselineNextTelemetrySnapshot = false;
            return;
        }

        for (int stage = 0; stage < GPU_COUNT_FIELDS.length; stage++) {
            int countField = GPU_COUNT_FIELDS[stage];
            int totalField = GPU_TOTAL_FIELDS[stage];
            long countDelta = counterDelta(TELEMETRY_CURRENT, countField);
            long totalDelta = counterDelta(TELEMETRY_CURRENT, totalField);
            if (countDelta > 0 && totalDelta > 0) {
                double sampleMs = totalDelta / (double) countDelta / 1_000_000.0;
                TELEMETRY_GPU_MS[stage] = Double.isFinite(TELEMETRY_GPU_MS[stage])
                        ? TELEMETRY_GPU_MS[stage] * 0.75 + sampleMs * 0.25
                        : sampleMs;
                TELEMETRY_GPU_SAMPLES[stage] = saturatingAdd(
                        TELEMETRY_GPU_SAMPLES[stage], countDelta
                );
                if (stage == 0) {
                    latestRendererGpuMilliseconds = TELEMETRY_GPU_MS[stage];
                    latestRendererGpuSamples = TELEMETRY_GPU_SAMPLES[stage];
                    rendererGpuSampleAgeFrames = 0;
                    rendererGpuSampleUpdatedThisFrame = true;
                } else if (stage == 1) {
                    interpolationGpuSampleAgeFrames = 0;
                } else if (stage == 2) {
                    presentationGpuSampleAgeFrames = 0;
                }
            } else if (stage == 0 && advanceRendererGpuAge) {
                rendererGpuSampleAgeFrames = advanceRendererGpuSampleAgeForFrame(
                        rendererGpuSampleAgeFrames, ageFrameToken, lastAgedFrameToken
                );
            } else if (stage == 1) {
                interpolationGpuSampleAgeFrames = saturatingIncrement(interpolationGpuSampleAgeFrames);
            } else if (stage == 2) {
                presentationGpuSampleAgeFrames = saturatingIncrement(presentationGpuSampleAgeFrames);
            }
        }

        backpressureDropsThisFrame = counterDelta(TELEMETRY_CURRENT, 13);
        lateGeneratedDropsThisFrame = counterDelta(TELEMETRY_CURRENT, 16);
        generatedDeadlineMissesThisFrame = counterDelta(TELEMETRY_CURRENT, 21);
        generatedPresentationFailuresThisFrame = counterDelta(TELEMETRY_CURRENT, 22);
        productionStalePlanFailuresThisFrame = counterDelta(TELEMETRY_CURRENT, 23);
        productionAdmissionFailuresThisFrame = counterDelta(TELEMETRY_CURRENT, 24);
        generatedPresenterGpuFailuresThisFrame = counterDelta(TELEMETRY_CURRENT, 25);
        interpolationGpuFailuresThisFrame = counterDelta(TELEMETRY_CURRENT, 26);
        productionSetupFailuresThisFrame = counterDelta(TELEMETRY_CURRENT, 27);
        sourceProducerGpuFailuresThisFrame = counterDelta(TELEMETRY_CURRENT, 28);
        mandatoryRealPresentationFailuresThisFrame = counterDelta(TELEMETRY_CURRENT, 29);
        long missDelta = counterDelta(TELEMETRY_CURRENT, 11);
        long intervalDelta = counterDelta(TELEMETRY_CURRENT, 12);
        long drawableWaitSamplesDelta = counterDelta(TELEMETRY_CURRENT, 17)
                + counterDelta(TELEMETRY_CURRENT, 19);
        long drawableWaitNanosecondsDelta = counterDelta(TELEMETRY_CURRENT, 18)
                + counterDelta(TELEMETRY_CURRENT, 20);
        advancePacingWindow(
                missDelta,
                intervalDelta,
                drawableWaitSamplesDelta,
                drawableWaitNanosecondsDelta
        );
        System.arraycopy(TELEMETRY_CURRENT, 0, TELEMETRY_LAST, 0, ADAPTIVE_SNAPSHOT_FIELDS);
    }

    private static void advancePacingWindow(
            final long misses,
            final long intervals,
            final long drawableWaitSamples,
            final long drawableWaitNanoseconds
    ) {
        PACING_WINDOW.observe(
                System.nanoTime(), misses, intervals,
                drawableWaitSamples, drawableWaitNanoseconds
        );
        rollingMisses = PACING_WINDOW.misses();
        rollingPacingIntervals = PACING_WINDOW.intervals();
        rollingDrawableWaitSamples = PACING_WINDOW.drawableWaitSamples();
        rollingDrawableWaitNanoseconds = PACING_WINDOW.drawableWaitNanoseconds();
        // Publish expiry on empty/unavailable snapshot polls as well. A native
        // telemetry gap must not leave an old on-glass count visible forever.
        onGlassIntervalSamples = rollingPacingIntervals;
        presentationMissRatio = rollingPacingIntervals > 0
                ? rollingMisses / (double) rollingPacingIntervals : 0.0;
        meanDrawableWaitMilliseconds = rollingDrawableWaitSamples > 0
                ? rollingDrawableWaitNanoseconds / (double) rollingDrawableWaitSamples / 1_000_000.0
                : 0.0;
    }

    private static long counterDelta(final long[] current, final int field) {
        long previous = TELEMETRY_LAST[field];
        if (previous == Long.MIN_VALUE || current[field] < previous) {
            return 0L;
        }
        return current[field] - previous;
    }

    private static long saturatingAdd(final long value, final long increment) {
        return increment > Long.MAX_VALUE - value ? Long.MAX_VALUE : value + increment;
    }

    static int advanceRendererGpuSampleAgeForFrame(
            final int currentAge,
            final long frameToken,
            final long lastAgedFrameToken
    ) {
        if (frameToken == Long.MIN_VALUE || frameToken == lastAgedFrameToken) {
            return currentAge;
        }
        return saturatingIncrement(currentAge);
    }

    private static int saturatingIncrement(final int value) {
        return value >= Integer.MAX_VALUE ? Integer.MAX_VALUE : Math.max(value, 0) + 1;
    }

    static float initialSpatialFiScale(final int outputWidth) {
        // A Retina world frame can start within a reasonable GPU budget while initial timing settles.
        // The user's floor still clamps this seed, and fresh completed timings own subsequent steps.
        return outputWidth >= 2560 ? 0.80f : MetallumDrsController.MAX_SCALE;
    }

    /** Package-private so the native seconds-to-milliseconds boundary stays unit-testable. */
    static void updateDynamicResolution(final double completedFrameSeconds) {
        if (!Double.isFinite(completedFrameSeconds) || completedFrameSeconds <= 0.0) {
            return;
        }
        MetallumDrsController.updateGpuFrameTime((float) (completedFrameSeconds * 1_000.0));
    }

    private static void updateScalerFeedback(
            final double seconds, final boolean guardFiResize, final long now, final boolean live
    ) {
        if (live) {
            MetallumDrsController.updateLiveFrameTime((float) (seconds * 1_000.0));
            return;
        }
        float previousScale = MetallumDrsController.currentScale();
        updateDynamicResolution(seconds);
        if (guardFiResize) recordFiResize(previousScale, now);
    }

    private static void recordFiResize(final float previousScale, final long now) {
        if (Math.abs(previousScale - MetallumDrsController.currentScale()) > 1.0e-5f) {
            FI_RESOLUTION_TRANSITION.resized(now);
            MetallumDrsController.clearFeedbackHistory();
        }
    }

    public static Dimensions effectiveDimensions(final int framebufferWidth, final int framebufferHeight) {
        int width = Math.max(framebufferWidth, 1);
        int height = Math.max(framebufferHeight, 1);
        if (!worldFrameActive) {
            return new Dimensions(width, height, width, height);
        }
        double scale = outputResolution().scale(width, height);
        int displayWidth = MetalFxRenderSettings.OutputResolution.scaledDimension(width, scale);
        int displayHeight = MetalFxRenderSettings.OutputResolution.scaledDimension(height, scale);
        if (activeType() == Type.TEMPORAL) {
            MetalFxTemporalScaling.Dimensions dimensions = MetalFxTemporalScaling.effectiveDimensions(
                    displayWidth, displayHeight
            );
            return new Dimensions(
                    dimensions.displayWidth(), dimensions.displayHeight(),
                    dimensions.renderWidth(), dimensions.renderHeight()
            );
        }
        MetalFxSpatialScaling.Dimensions dimensions = MetalFxSpatialScaling.effectiveDimensions(
                displayWidth, displayHeight
        );
        return new Dimensions(
                dimensions.displayWidth(), dimensions.displayHeight(),
                dimensions.renderWidth(), dimensions.renderHeight()
        );
    }

    public static void recordDisplaySize(final int width, final int height) {
        MetalFxSpatialScaling.recordDisplaySize(width, height);
    }

    public static int configuredDisplayWidth(final int fallback) {
        return MetalFxSpatialScaling.configuredDisplayWidth(fallback);
    }

    public static int configuredDisplayHeight(final int fallback) {
        return MetalFxSpatialScaling.configuredDisplayHeight(fallback);
    }

    public static boolean consumePendingResize() {
        boolean spatialPending = MetalFxSpatialScaling.consumePendingResize();
        boolean temporalPending = MetalFxTemporalScaling.consumePendingResize();
        return spatialPending || temporalPending;
    }

    public static void disableRuntimeAfterFailure(final Throwable cause) {
        if (activeType() == Type.TEMPORAL) {
            MetalFxTemporalScaling.disableRuntimeAfterFailure(cause);
        } else {
            MetalFxSpatialScaling.disableRuntimeAfterFailure(cause);
        }
    }
}
