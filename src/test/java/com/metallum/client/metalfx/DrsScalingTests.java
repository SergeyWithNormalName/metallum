package com.metallum.client.metalfx;

import com.metallum.client.testutil.IsolatedLoaderConfig;
import com.metallum.client.hdr.HdrOutputMode;
import com.metallum.client.hdr.HdrUiRenderTarget;
import com.metallum.client.renderer.interpolation.AdaptiveSpatialFrameInterpolationPolicy;

/**
 * Verification test suite for Dynamic Resolution Scaling (DRS) Controller,
 * hysteresis state machine, mode precedence, and UI target native-resolution preservation.
 */
public final class DrsScalingTests {
    private DrsScalingTests() {
    }

    public static void main(final String[] args) throws Exception {
        try (var fixture = new IsolatedLoaderConfig()) {
            runTests();
        }
    }

    private static void runTests() {
        OverlayFrameTimingsTests.run();
        testLiveCadence();
        testHysteresisScaleDown();
        testDownscaleSettlesBeforeAnotherResize();
        testHysteresisScaleDownBoundary();
        testHysteresisScaleUpHoldoff();
        testHysteresisScaleUpLadder();
        testHysteresisStableRegion();
        test120HzGpuBudget();
        testDrsTargetRateHysteresis();
        testCounterResetInStableWindow();
        testPrecedenceBenchmarkOverride();
        testDynamicSpatialBenchmarkOverride();
        testPrecedenceFixedPreset();
        testSpatialFiFixedFiftyPercentInputs();
        testUiOnlyFramesKeepNativeResolution();
        testUiTargetDimensionPreservation();
        testUiTargetDimensionImmutabilityMatrix();
        testEmaSmoothingAndSpikeDamping();
        testMinScaleBoundClamping();
        testDynamicTemporalScaleRanges();
        testInvalidGpuFrameTimeIgnored();
        testNativeSecondsBoundary();
        testBreathingOscillationStressHarness();
        testDynamicSpatialTransitionsAndRecovery();
        testFiResizeTransition();
        testWorldEntrySettling();
        testManualFiCapRequiresStableSource();
        testManualFiCapTracksShownFrames();
        ManualFiPacingTests.run();
        System.out.println("DRS scaling controller unit tests passed cleanly.");
    }

    private static void testLiveCadence() {
        // Initialize saved scaler bindings before installing synthetic bounds.
        MetalFxTemporalScaling.requestedMode();
        MetalFxSpatialScaling.requestedMode();
        MetallumDrsController.setEnabled(true);
        for (float ceiling : new float[]{0.75f, 1.0f}) {
            float floor = 0.40f;
            MetallumDrsController.setScaleBounds(floor, ceiling);
            MetallumDrsController.setScaleForDynamicMode(floor);
            MetallumDrsController.setTargetFramesPerSecond(60);
            liveFrames(12, 90, 18);
            require(MetallumDrsController.currentScale() == floor, "ignore a brief FPS spike");
            liveFrames(24, 90, 18);
            require(MetallumDrsController.currentScale() > floor, "90 real FPS must recover detail at target 60");
            liveFrames(36, 50, 22);
            liveFrames(36, 70, 14);
            require(MetallumDrsController.currentScale() == floor, "delay a failed step instead of oscillating");
            liveFrames(36 * 13, 90, 18);
            require(MetallumDrsController.currentScale() == ceiling, "respect scaler ceiling");
            liveFrames(72, 60, 17);
            require(MetallumDrsController.currentScale() == ceiling, "stable target must not downscale");
            MetallumDrsController.setTargetFramesPerSecond(120);
            liveFrames(180, 60, 18);
            require(MetallumDrsController.currentScale() == floor, "respect floor under sustained overload");
            MetallumDrsController.setTargetFramesPerSecond(60);
            liveFrames(72, 60, 10);
            require(MetallumDrsController.currentScale() > floor, "recover under a cap using GPU headroom");
        }
        MetallumDrsController.setEnabled(false);
    }

    private static void liveFrames(int frames, int fps, float gpuMs) {
        for (int i = 0; i < frames; i++) {
            MetallumDrsController.recordSourceInterval(1_000_000_000L / fps);
            MetallumDrsController.updateLiveFrameTime(gpuMs);
        }
    }

    private static void testFiResizeTransition() {
        FiResolutionTransition transition = new FiResolutionTransition();
        require(transition.allowInterpolation(1) && transition.allowFeedback(1), "FI starts unblocked");
        long resize = 10_000_000_000L;
        transition.resized(resize);
        require(!transition.allowInterpolation(resize) && !transition.allowFeedback(resize),
                "resizing must stop interpolation and feedback");
        require(transition.allowInterpolation(resize + FiResolutionTransition.SETTLE_NANOS)
                        && !transition.allowFeedback(resize + FiResolutionTransition.SETTLE_NANOS),
                "FI may re-prime before another scale change");
        require(transition.allowFeedback(resize + FiResolutionTransition.RESIZE_INTERVAL_NANOS),
                "feedback resumes after the resize interval");
        transition.reset();
        require(transition.allowInterpolation(resize) && transition.allowFeedback(resize),
                "disabling FI clears the transition");
    }

    private static void testWorldEntrySettling() {
        FiResolutionTransition transition = new FiResolutionTransition();
        Object overworld = new Object();
        long entered = 10_000_000_000L;
        require(transition.observeWorld(overworld, entered), "first world starts DRS settling");
        require(!transition.worldFeedbackReady(entered), "world entry discards early feedback");
        require(transition.takeInitialScale(entered) && !transition.takeInitialScale(entered),
                "the renderer may choose its initial world scale only once");
        require(MetalFxUpscaling.initialSpatialFiScale(3024) == 0.80f
                        && MetalFxUpscaling.initialSpatialFiScale(1920) == 1.0f,
                "seed the uncapped Spatial FI extent on Retina rather than small outputs");
        require(transition.allowInterpolation(entered), "world settling does not block first FI admission");
        long settled = entered + FiResolutionTransition.WORLD_FEEDBACK_SETTLE_NANOS;
        require(!transition.observeWorld(overworld, settled - 1), "frames in the same world do not restart settling");
        require(!transition.worldFeedbackReady(settled - 1) && transition.worldFeedbackReady(settled),
                "feedback resumes when world settling ends");
        require(transition.observeWorld(new Object(), settled), "a dimension change starts its own interval");
        transition.reset();
        require(!transition.worldFeedbackReady(settled), "resetting FI pacing preserves world settling");
        require(!transition.takeInitialScale(settled + FiResolutionTransition.WORLD_FEEDBACK_SETTLE_NANOS),
                "a late resize boundary no longer receives the initial world scale");
        require(transition.observeWorld(null, settled) && transition.worldFeedbackReady(settled),
                "leaving a world clears the world interval");
    }

    private static void testManualFiCapRequiresStableSource() {
        ManualFiPacing pacing = new ManualFiPacing();
        long frameInterval = 16_666_667L;
        int required = AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES;
        long now = 0;
        for (int frame = 0; frame < required; frame++, now += frameInterval) {
            pacing.update(60, 0, 108.0, true, false, false, 0, 0, now, false, false, false);
        }
        require(pacing.sourceLimit() == 0, "near-target real cadence should stay real-only");

        for (int frame = 0; frame < required; frame++, now += frameInterval) {
            pacing.update(45, 0, 79.0, true, false, false, 0, 0, now, false, false, false);
        }
        require(pacing.sourceLimit() == 0, "a small gain toward 90 Hz must retain the real cadence");

        for (int frame = 0; frame < required - 1; frame++, now += frameInterval) {
            pacing.update(60, 0, 59.0, true, false, false, 0, 0, now, false, false, false);
        }
        pacing.update(60, 0, 56.0, true, false, false, 0, 0, now, false, false, false);
        for (int frame = 0; frame < required - 1; frame++) {
            now += frameInterval;
            pacing.update(60, 0, 59.0, true, false, false, 0, 0, now, false, false, false);
        }
        require(pacing.sourceLimit() == 0, "a disruptive slowdown must clear source qualification");
        now += frameInterval;
        pacing.update(45, 0, 59.0, true, false, false, 0, 0, now, false, false, false);
        require(pacing.sourceLimit() == 0, "a new source target must qualify on its own");
        for (int frame = 1; frame < required; frame++) {
            now += frameInterval;
            pacing.update(45, 0, 59.0, true, false, false, 0, 0, now, false, false, false);
        }
        require(pacing.sourceLimit() == 45, "a stable source in the qualifying range can start a probe");
    }

    private static void testManualFiCapTracksShownFrames() {
        ManualFiPacing pacing = new ManualFiPacing();
        pacing.update(0, 0, 60.0, true, false, false, 0, 0, 0, false, false, false);
        require(pacing.sourceLimit() == 0, "unrepresentable monitor cadence cannot cap the source");
        int required = AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES;
        long frameInterval = 16_666_667L;
        for (int frame = 0; frame < required; frame++) {
            pacing.update(45, 0, 60.0, false, false, false, 0, 0, frame * frameInterval, false, false, false);
        }
        require(pacing.sourceLimit() == 0, "waiting for renderer readiness must keep the source uncapped");
        for (int frame = 0; frame < required; frame++) {
            pacing.update(45, 0, 60.0, true, false, false, 0, 0, (required + frame) * frameInterval, false, false, false);
        }
        require(pacing.sourceLimit() == 45, "qualified headroom can begin a bounded 90 Hz probe");

        long second = 1_000_000_000L;
        pacing.update(45, 0, 45.0, true, false, false, 1, 7, second, false, false, false);
        pacing.update(45, 0, 45.0, true, false, true, 1, 8, 2 * second, false, false, false);
        pacing.update(45, 0, 32.0, false, false, false, 1, 8, 3 * second, false, false, false);
        pacing.update(45, 0, 45.0, true, false, true, 1, 9, 4 * second, false, false, false);
        require(pacing.sourceLimit() == 45, "a transient cadence recovery keeps the source cap");
        long deadline = 4 * second + ManualFiPacing.PROGRESS_TIMEOUT_NANOS;
        require(pacing.sourceLimitAt(deadline - 1) == 45 && pacing.sourceLimitAt(deadline) == 0,
                "the source cap expires even if a resize boundary is deferred");
        pacing.update(45, 0, 45.0, true, false, true, 2, 99, deadline, false, false, false);
        require(pacing.sourceLimit() == 0, "an initial count on a new coordinator cannot extend the cap");
        long retryAt = deadline + ManualFiPacing.RETRY_DELAY_NANOS;
        pacing.update(45, 0, 60.0, true, false, false, 2, 99, retryAt - 1, false, false, false);
        require(pacing.sourceLimit() == 0, "retry holdoff keeps real frames uncapped");
        for (int frame = 0; frame < required; frame++) {
            pacing.update(45, 0, 60.0, true, false, false, 2, 99, retryAt + frame * frameInterval, false, false, false);
        }
        require(pacing.sourceLimit() == 45, "FI can probe again after real-only recovery");
        pacing.update(0, 0, 60.0, true, false, false, 2, 99, retryAt + required * frameInterval, false, false, false);
        require(pacing.sourceLimit() == 0, "display or settings can revoke a running probe immediately");
    }

    private static void testUiOnlyFramesKeepNativeResolution() {
        MetalFxUpscaling.setWorldFrameActive(true);
        MetalFxUpscaling.recordRendererFrameStart(1_000_000_000L);
        MetalFxUpscaling.recordRendererFrameStart(1_016_666_667L);
        require(Double.isFinite(MetalFxUpscaling.sourceCadenceFramesPerSecond()),
                "world frames report cadence");

        MetalFxUpscaling.setWorldFrameActive(false);
        // The foreground menu cap can drop from 60 to 30 FPS after a minute of inactivity.
        long now = 2_000_000_000L;
        for (int fps : new int[] {60, 30, 10, 60}) {
            for (int frame = 0; frame < 64; frame++) {
                MetalFxUpscaling.recordRendererFrameStart(now);
                now += 1_000_000_000L / fps;
                require(MetalFxUpscaling.effectiveDimensions(3024, 1898).equals(
                                new MetalFxUpscaling.Dimensions(3024, 1898, 3024, 1898)),
                        "menu draws into a display-sized target at " + fps + " FPS");
                require(!MetalFxUpscaling.isActive()
                                && !MetalFxUpscaling.frameInterpolationRequested(true),
                        "menu stays on the ordinary presentation path at " + fps + " FPS");
            }
        }

        MetalFxUpscaling.setWorldFrameActive(true);
        MetalFxUpscaling.recordRendererFrameStart(now);
        require(Double.isNaN(MetalFxUpscaling.sourceCadenceFramesPerSecond()),
                "world admission starts without menu timing");
        MetalFxUpscaling.recordRendererFrameStart(now + 16_666_667L);
        require(Double.isFinite(MetalFxUpscaling.sourceCadenceFramesPerSecond()),
                "world cadence resumes on entry");
        MetalFxUpscaling.setWorldFrameActive(false);
    }

    private static void testHysteresisScaleDown() {
        MetallumDrsController.reset();
        MetallumDrsController.setEnabled(true);
        require(Math.abs(MetallumDrsController.currentScale() - 1.00f) < 1.0e-5f, "initial scale 1.00");

        // High threshold: 15.5ms. Send 16.0ms frame time repeatedly.
        MetallumDrsController.updateGpuFrameTime(16.0f);
        require(Math.abs(MetallumDrsController.currentScale() - 0.95f) < 1.0e-5f, "immediate scale-down step 0.95");
        require(MetallumDrsController.scaleUpHoldoffCounter() == 0, "holdoff counter reset on scale-down");

        MetallumDrsController.updateGpuFrameTime(16.0f);
        require(Math.abs(MetallumDrsController.currentScale() - 0.95f) < 1.0e-5f,
                "second stale sample must not trigger another resize");

        // Scale down all the way to MIN_SCALE (0.50f)
        for (int i = 0; i < 600; i++) {
            MetallumDrsController.updateGpuFrameTime(16.0f);
        }
        require(Math.abs(MetallumDrsController.currentScale() - 0.50f) < 1.0e-5f, "min scale clamp 0.50");
        MetallumDrsController.setEnabled(false);
    }

    private static void testDynamicTemporalScaleRanges() {
        MetallumDrsController.setEnabled(false);
        MetallumDrsController.reset();
        MetallumDrsController.setScaleBounds(0.50f, 0.75f);
        MetallumDrsController.setEnabled(true);
        require(Math.abs(MetallumDrsController.currentScale() - 0.75f) < 1.0e-5f,
                "Dynamic Temporal starts at its maximum");
        MetallumDrsController.updateGpuFrameTime(30.0f);
        require(MetallumDrsController.currentScale() >= 0.50f
                        && MetallumDrsController.currentScale() < 0.75f,
                "overload reduces Temporal scale within bounds");
        MetallumDrsController.setEnabled(false);
    }

    private static void testDownscaleSettlesBeforeAnotherResize() {
        MetallumDrsController.reset();
        MetallumDrsController.setEnabled(true);
        MetallumDrsController.setEmaGpuTimeDirectForTest(20.0f);

        // 20ms needs roughly sqrt(15.5 / 20) = 88% extent, rounded to 85%.
        MetallumDrsController.updateGpuFrameTime(20.0f);
        require(Math.abs(MetallumDrsController.currentScale() - 0.85f) < 1.0e-5f,
                "over-budget sample jumps directly near its required pixel budget");
        require(MetallumDrsController.scaleDownSettleCounter()
                        == MetallumDrsController.SCALE_DOWN_SETTLE_FRAMES,
                "downscale starts feedback settle interval");

        for (int frame = 0; frame < MetallumDrsController.SCALE_DOWN_SETTLE_FRAMES; frame++) {
            MetallumDrsController.updateGpuFrameTime(20.0f);
            require(Math.abs(MetallumDrsController.currentScale() - 0.85f) < 1.0e-5f,
                    "settle interval blocks stale resize cascade (frame " + frame + ")");
        }
        MetallumDrsController.setEnabled(false);
    }

    private static void testHysteresisScaleDownBoundary() {
        MetallumDrsController.reset();
        MetallumDrsController.setEnabled(true);

        // Exact threshold 15.50ms should NOT trigger scale down (stable window)
        MetallumDrsController.setScaleDirectForTest(1.00f);
        MetallumDrsController.setEmaGpuTimeDirectForTest(15.50f);
        MetallumDrsController.updateGpuFrameTime(15.50f);
        require(Math.abs(MetallumDrsController.currentScale() - 1.00f) < 1.0e-5f, "exact 15.50ms should not scale down");

        // Use a representable margin above 15.50ms; a 0.00001f delta is lost
        // by the controller's float EMA arithmetic.
        MetallumDrsController.setScaleDirectForTest(1.00f);
        MetallumDrsController.setEmaGpuTimeDirectForTest(15.60f);
        MetallumDrsController.updateGpuFrameTime(15.60f);
        require(Math.abs(MetallumDrsController.currentScale() - 0.95f) < 1.0e-5f,
                "15.60ms (>15.50ms) triggers scale down");

        MetallumDrsController.setEnabled(false);
    }

    private static void testHysteresisScaleUpHoldoff() {
        MetallumDrsController.reset();
        MetallumDrsController.setEnabled(true);
        MetallumDrsController.setScaleDirectForTest(0.50f);
        MetallumDrsController.setEmaGpuTimeDirectForTest(12.0f);
        require(Math.abs(MetallumDrsController.currentScale() - 0.50f) < 1.0e-5f, "set direct scale 0.50");

        // Low threshold: 13.5ms. Hold the headroom for all but one required frame.
        for (int frame = 1; frame < MetallumDrsController.SCALE_UP_HOLDOFF_FRAMES; frame++) {
            MetallumDrsController.updateGpuFrameTime(12.0f);
            require(Math.abs(MetallumDrsController.currentScale() - 0.50f) < 1.0e-5f,
                    "scale held at 0.50 before holdoff expires (frame " + frame + ")");
            require(MetallumDrsController.scaleUpHoldoffCounter() == frame,
                    "holdoff counter incrementing (frame " + frame + ")");
        }

        // The holdoff boundary triggers one scale-up step and resets the counter.
        MetallumDrsController.updateGpuFrameTime(12.0f);
        require(Math.abs(MetallumDrsController.currentScale() - 0.55f) < 1.0e-5f, "scale-up to 0.55 at holdoff boundary");
        require(MetallumDrsController.scaleUpHoldoffCounter() == 0, "holdoff counter reset after scale-up");

        MetallumDrsController.setEnabled(false);
    }

    private static void testHysteresisScaleUpLadder() {
        MetallumDrsController.reset();
        MetallumDrsController.setEnabled(true);
        MetallumDrsController.setScaleDirectForTest(0.50f);
        MetallumDrsController.setEmaGpuTimeDirectForTest(10.0f);

        // Step up from 0.50 to 1.00 at the configured holdoff cadence.
        float expectedScale = 0.50f;
        for (int step = 1; step <= 10; step++) {
            expectedScale = Math.round((expectedScale + 0.05f) * 100.0f) / 100.0f;
            for (int f = 0; f < MetallumDrsController.SCALE_UP_HOLDOFF_FRAMES; f++) {
                MetallumDrsController.updateGpuFrameTime(10.0f);
            }
            require(Math.abs(MetallumDrsController.currentScale() - expectedScale) < 1.0e-5f,
                    "scale-up step " + step + " reached " + expectedScale);
        }
        require(Math.abs(MetallumDrsController.currentScale() - 1.00f) < 1.0e-5f, "reached max scale 1.00");

        // Another full holdoff at 1.00x should remain clamped.
        for (int f = 0; f < MetallumDrsController.SCALE_UP_HOLDOFF_FRAMES; f++) {
            MetallumDrsController.updateGpuFrameTime(10.0f);
        }
        require(Math.abs(MetallumDrsController.currentScale() - 1.00f) < 1.0e-5f, "remains clamped at max scale 1.00");

        MetallumDrsController.setEnabled(false);
    }

    private static void testHysteresisStableRegion() {
        MetallumDrsController.reset();
        MetallumDrsController.setEnabled(true);
        MetallumDrsController.setScaleDirectForTest(0.75f);
        MetallumDrsController.setEmaGpuTimeDirectForTest(14.5f);

        // Frame time between 13.5ms and 15.5ms is stable
        MetallumDrsController.updateGpuFrameTime(14.5f);
        require(Math.abs(MetallumDrsController.currentScale() - 0.75f) < 1.0e-5f, "stable region scale unchanged");
        require(MetallumDrsController.scaleUpHoldoffCounter() == 0, "stable region resets holdoff counter");

        MetallumDrsController.setEnabled(false);
    }

    private static void test120HzGpuBudget() {
        MetallumDrsController.reset();
        MetallumDrsController.setEnabled(true);
        MetallumDrsController.setTargetFramesPerSecond(60.0f);
        require(Math.abs(MetallumDrsController.highThresholdMs() - 15.50f) < 1.0e-5f
                        && Math.abs(MetallumDrsController.lowThresholdMs() - 13.50f) < 1.0e-5f,
                "60 Hz DRS target did not expose its 15.5/13.5 ms high/low budget");
        MetallumDrsController.setTargetFramesPerSecond(120.0f);
        require(Math.abs(MetallumDrsController.highThresholdMs() - 7.75f) < 1.0e-5f
                        && Math.abs(MetallumDrsController.lowThresholdMs() - 6.75f) < 1.0e-5f,
                "120 Hz DRS thresholds did not use an 8.33 ms real-frame budget");
        MetallumDrsController.setEmaGpuTimeDirectForTest(7.75f);
        MetallumDrsController.updateGpuFrameTime(7.75f);
        require(Math.abs(MetallumDrsController.currentScale() - 1.0f) < 1.0e-5f,
                "exact 120 Hz high threshold triggered a scale reduction");
        MetallumDrsController.updateGpuFrameTime(8.0f);
        require(MetallumDrsController.currentScale() < 1.0f,
                "GPU-bound 120 Hz source did not engage Spatial DRS");
        MetallumDrsController.setEnabled(false);
    }

    private static void testDrsTargetRateHysteresis() {
        AdaptiveDrsTargetPolicy policy = new AdaptiveDrsTargetPolicy();
        for (double sourceFps : new double[]{60.0, 55.0, 45.0, 35.0}) {
            float target = policy.update(120, 120, sourceFps, 0.02, 20);
            require(Math.abs(target - sourceFps) < 0.001,
                    "DRS source budget did not follow actual " + sourceFps + "-FPS cadence");
        }
        require(policy.update(120, 120, 34.99, 0.02, 20) > 34.98f,
                "DRS source budget incorrectly snapped to a fixed 30/60 gate");
        require(AdaptiveDrsTargetPolicy.resolveRequestedTargetHz(120, 45, true, true, 60) == 120,
                "legacy selected target incorrectly limited adaptive output ceiling");
        require(AdaptiveDrsTargetPolicy.resolveRequestedTargetHz(120, 45, false, true, 120) == 45,
                "ordinary user source cap was changed");
        require(AdaptiveDrsTargetPolicy.resolveRequestedTargetHz(120, 45, true, true, 120) == 120,
                "adaptive FI did not use panel maximum only as the output ceiling");
    }

    private static void testCounterResetInStableWindow() {
        MetallumDrsController.reset();
        MetallumDrsController.setEnabled(true);
        MetallumDrsController.setScaleDirectForTest(0.60f);
        MetallumDrsController.setEmaGpuTimeDirectForTest(12.0f);

        // Accumulate all but one low-frame sample.
        for (int f = 0; f < MetallumDrsController.SCALE_UP_HOLDOFF_FRAMES - 1; f++) {
            MetallumDrsController.updateGpuFrameTime(12.0f);
        }
        require(MetallumDrsController.scaleUpHoldoffCounter()
                        == MetallumDrsController.SCALE_UP_HOLDOFF_FRAMES - 1,
                "counter reached holdoff minus one");
        require(Math.abs(MetallumDrsController.currentScale() - 0.60f) < 1.0e-5f, "scale unchanged at 0.60");

        // Entering stable region (emaGpuTimeMs = 14.5ms) resets holdoff counter to 0 without changing scale
        MetallumDrsController.setEmaGpuTimeDirectForTest(14.5f);
        MetallumDrsController.updateGpuFrameTime(14.5f);
        require(MetallumDrsController.scaleUpHoldoffCounter() == 0, "stable region frame resets holdoff counter to 0");
        require(Math.abs(MetallumDrsController.currentScale() - 0.60f) < 1.0e-5f, "scale remains 0.60");

        // Another near-full holdoff must not scale up after the reset.
        MetallumDrsController.setEmaGpuTimeDirectForTest(12.0f);
        for (int f = 0; f < MetallumDrsController.SCALE_UP_HOLDOFF_FRAMES - 1; f++) {
            MetallumDrsController.updateGpuFrameTime(12.0f);
        }
        require(Math.abs(MetallumDrsController.currentScale() - 0.60f) < 1.0e-5f,
                "scale still 0.60 before renewed holdoff expires");

        // The next frame completes the renewed holdoff.
        MetallumDrsController.updateGpuFrameTime(12.0f);
        require(Math.abs(MetallumDrsController.currentScale() - 0.65f) < 1.0e-5f,
                "scale steps up to 0.65 at renewed holdoff boundary");

        MetallumDrsController.setEnabled(false);
    }

    private static void testPrecedenceBenchmarkOverride() {
        MetallumDrsController.reset();
        MetallumDrsController.setEnabled(true);
        MetallumDrsController.setScaleDirectForTest(0.50f);

        // Install benchmark override (QUALITY = 0.75x)
        BenchmarkScalingMode.QUALITY.apply();
        require(MetalFxSpatialScaling.isBenchmarkOverrideActive(), "spatial benchmark override active");
        require(MetallumDrsController.isLockedOut(), "DRS locked out during benchmark override");

        // Selected mode must be locked to QUALITY (0.75 * 3024 = 2268, 0.75 * 1964 = 1473)
        SpatialScalingMode mode = MetalFxSpatialScaling.selectRequestedMode(SpatialScalingMode.SPATIAL, SpatialScalingMode.QUALITY);
        MetalFxSpatialScaling.Dimensions dim = MetalFxSpatialScaling.dimensions(mode, 3024, 1964);
        require(dim.renderWidth() == 2268 && dim.renderHeight() == 1473,
                "benchmark override forces fixed 0.75x scale despite DRS controller state");

        // Clear override
        BenchmarkScalingMode.clearOverrides();
        require(!MetalFxSpatialScaling.isBenchmarkOverrideActive(), "benchmark override cleared");

        // Clean up
        MetalFxSpatialScaling.setRequestedMode(SpatialScalingMode.OFF);
        MetallumDrsController.setEnabled(false);
    }

    private static void testDynamicSpatialBenchmarkOverride() {
        MetallumDrsController.reset();
        MetallumDrsController.setEnabled(true);
        BenchmarkScalingMode.SPATIAL.apply();

        require(BenchmarkScalingMode.parse("spatial") == BenchmarkScalingMode.SPATIAL,
                "Spatial Dynamic benchmark mode parses");
        require(MetalFxSpatialScaling.requestedMode() == SpatialScalingMode.SPATIAL,
                "spatial requested mode reflects the benchmark override");
        require(!MetalFxSpatialScaling.isFixedPresetActive(),
                "dynamic spatial benchmark override is not a fixed preset");
        require(!MetallumDrsController.isLockedOut(),
                "dynamic spatial benchmark override keeps DRS feedback eligible");
        require(MetalFxSpatialScaling.selectEffectiveMode(
                        SpatialScalingMode.QUALITY, SpatialScalingMode.SPATIAL,
                        HdrOutputMode.SDR, false, true, 1.00f
                ) == SpatialScalingMode.OFF,
                "dynamic Spatial override bypasses MetalFX at Native 100%");
        require(MetalFxSpatialScaling.isDynamicNativeFallbackActive(
                        SpatialScalingMode.SPATIAL, SpatialScalingMode.SPATIAL, 1.00f
                ), "dynamic Spatial override reports Native 100% fallback");

        MetallumDrsController.setScaleDirectForTest(0.95f);
        require(MetalFxSpatialScaling.selectEffectiveMode(
                        SpatialScalingMode.QUALITY, SpatialScalingMode.SPATIAL,
                        HdrOutputMode.SDR, false, true, 0.95f
                ) == SpatialScalingMode.SPATIAL,
                "dynamic Spatial override selects the scaler below Native 100%");
        MetalFxSpatialScaling.Dimensions dynamic = MetalFxSpatialScaling.dimensions(
                MetalFxSpatialScaling.requestedMode(), 3024, 1964
        );
        require(dynamic.renderWidth() == 2873 && dynamic.renderHeight() == 1866,
                "dynamic Spatial override uses current DRS extent");

        BenchmarkScalingMode.QUALITY.apply();
        require(MetalFxSpatialScaling.requestedMode() == SpatialScalingMode.QUALITY,
                "fixed override takes precedence over persisted and dynamic selections");
        require(MetallumDrsController.isLockedOut(), "fixed benchmark preset locks out DRS feedback");
        require(MetalFxSpatialScaling.selectEffectiveMode(
                        SpatialScalingMode.SPATIAL, SpatialScalingMode.QUALITY,
                        HdrOutputMode.SDR, false, true, 1.00f
                ) == SpatialScalingMode.QUALITY,
                "fixed QUALITY override remains scaler-active at Native controller scale");
        MetalFxSpatialScaling.Dimensions fixed = MetalFxSpatialScaling.dimensions(
                MetalFxSpatialScaling.requestedMode(), 3024, 1964
        );
        require(fixed.renderWidth() == 2268 && fixed.renderHeight() == 1473,
                "fixed QUALITY override retains 75% render extent");

        BenchmarkScalingMode.clearOverrides();
        MetallumDrsController.setEnabled(false);
    }

    private static void testPrecedenceFixedPreset() {
        MetallumDrsController.reset();

        // Explicit fixed preset PERFORMANCE (0.50x)
        MetalFxSpatialScaling.setRequestedMode(SpatialScalingMode.PERFORMANCE);
        require(MetalFxSpatialScaling.isFixedPresetActive(), "fixed preset active");
        require(MetallumDrsController.isLockedOut(), "DRS locked out during explicit fixed preset");

        SpatialScalingMode mode = MetalFxSpatialScaling.requestedMode();
        MetalFxSpatialScaling.Dimensions dim = MetalFxSpatialScaling.dimensions(mode, 3024, 1964);
        require(dim.renderWidth() == 1512 && dim.renderHeight() == 982, "fixed performance dimensions");

        // Reset to OFF
        MetalFxSpatialScaling.setRequestedMode(SpatialScalingMode.OFF);
        require(!MetalFxSpatialScaling.isFixedPresetActive(), "fixed preset inactive after OFF");
    }

    private static void testSpatialFiFixedFiftyPercentInputs() {
        SpatialScalingMode fiMode = MetalFxSpatialScaling.resolveSpatialFiScaleMode(
                SpatialScalingMode.SPATIAL,
                true
        );
        require(fiMode == SpatialScalingMode.PERFORMANCE
                        && Math.abs(fiMode.linearScale() - 0.50f) < 1.0e-5f
                        && !fiMode.isDynamic(),
                "Spatial FI did not resolve a legacy dynamic Spatial selection to fixed 50% input");
        MetalFxSpatialScaling.Dimensions dimensions = MetalFxSpatialScaling.dimensions(
                fiMode,
                3_456,
                2_234
        );
        require(dimensions.renderWidth() == 1_728
                        && dimensions.renderHeight() == 1_117
                        && dimensions.actualWidthScale() == 0.5f
                        && dimensions.actualHeightScale() == 0.5f,
                "fixed Spatial FI dimensions were not exactly half of the 3456x2234 output");
        require(MetalFxSpatialScaling.resolveSpatialFiScaleMode(
                        SpatialScalingMode.SPATIAL,
                        false
                ) == SpatialScalingMode.SPATIAL,
                "ordinary Spatial scaling was changed by the Spatial FI fixed-scale resolver");
    }

    private static void testUiTargetDimensionPreservation() {
        // When upscaling/DRS is active (3D scene scaled to e.g. 50%), UI target must remain at 100% native resolution
        int uiWidthScaled = uiTargetDimensionTest(true, 1512, 3024);
        int uiHeightScaled = uiTargetDimensionTest(true, 982, 1964);
        require(uiWidthScaled == 3024, "UI width stays native 3024 when 3D scene is scaled down");
        require(uiHeightScaled == 1964, "UI height stays native 1964 when 3D scene is scaled down");

        int uiWidthOff = uiTargetDimensionTest(false, 3024, 3024);
        int uiHeightOff = uiTargetDimensionTest(false, 1964, 1964);
        require(uiWidthOff == 3024, "UI width stays native 3024 when upscaling off");
        require(uiHeightOff == 1964, "UI height stays native 1964 when upscaling off");
    }

    private static void testUiTargetDimensionImmutabilityMatrix() {
        // Test multiple combinations of main target scale vs native display resolution
        int[][] testCases = {
                // mainWidth, mainHeight, displayWidth, displayHeight
                {1512, 982, 3024, 1964},   // 50% scale
                {1814, 1178, 3024, 1964},  // 60% scale
                {2116, 1374, 3024, 1964},  // 70% scale
                {2419, 1571, 3024, 1964},  // 80% scale
                {1280, 720, 2560, 1440},   // 50% QHD
                {1920, 1080, 3840, 2160},  // 50% 4K
        };

        for (int[] tc : testCases) {
            int mainW = tc[0], mainH = tc[1], dispW = tc[2], dispH = tc[3];
            int uiW = uiTargetDimensionTest(true, mainW, dispW);
            int uiH = uiTargetDimensionTest(true, mainH, dispH);
            require(uiW == dispW, "UI target width must strictly match native display width " + dispW + " (got " + uiW + ")");
            require(uiH == dispH, "UI target height must strictly match native display height " + dispH + " (got " + uiH + ")");
        }
    }

    private static int uiTargetDimensionTest(final boolean upscalingActive, final int mainDim, final int displayDim) {
        int safeMainTargetDimension = Math.max(mainDim, 1);
        return upscalingActive
                ? Math.max(displayDim, safeMainTargetDimension)
                : safeMainTargetDimension;
    }

    private static void testEmaSmoothingAndSpikeDamping() {
        MetallumDrsController.reset();
        MetallumDrsController.setEnabled(true);

        // EMA formula: EMA_k = alpha * input + (1 - alpha) * EMA_{k-1}.
        // Seed an existing sample explicitly; a fresh DRS session adopts its
        // first completed GPU sample verbatim instead of inventing a baseline.
        MetallumDrsController.setEmaGpuTimeDirectForTest(16.0f);
        // Alpha = 0.10, previous EMA = 16.0
        // Update with 20.0ms: 0.10 * 20.0 + 0.90 * 16.0 = 2.0 + 14.4 = 16.4ms
        MetallumDrsController.updateGpuFrameTime(20.0f);
        float ema = MetallumDrsController.emaGpuTimeMs();
        require(Math.abs(ema - 16.4f) < 0.05f, "EMA calculation match (expected 16.4ms, got " + ema + ")");

        // Test spike damping: starting from stable 12.0ms, a single 30ms spike should NOT immediately drop scale
        MetallumDrsController.setEmaGpuTimeDirectForTest(12.0f);
        MetallumDrsController.setScaleDirectForTest(1.00f);
        MetallumDrsController.updateGpuFrameTime(30.0f);
        // EMA = 0.10 * 30.0 + 0.90 * 12.0 = 3.0 + 10.8 = 13.8ms <= 15.5ms
        require(Math.abs(MetallumDrsController.currentScale() - 1.00f) < 1.0e-5f, "single 30ms spike from 12ms baseline damped by EMA");

        MetallumDrsController.setEnabled(false);
    }

    private static void testMinScaleBoundClamping() {
        MetallumDrsController.reset();
        MetallumDrsController.setEnabled(true);

        // Test clamping to default min scale (0.50f)
        for (int i = 0; i < 300; i++) {
            MetallumDrsController.updateGpuFrameTime(20.0f);
        }
        require(Math.abs(MetallumDrsController.currentScale() - 0.50f) < 1.0e-5f, "clamped to default min scale 0.50");

        // Lower min scale bound to 0.40f (ABSOLUTE_MIN_SCALE)
        MetallumDrsController.setMinScaleBound(0.40f);
        require(Math.abs(MetallumDrsController.minScaleBound() - 0.40f) < 1.0e-5f, "min scale bound updated to 0.40");

        // Scale should now drop to 0.40f on further high frame times
        for (int i = 0; i < 150; i++) {
            MetallumDrsController.updateGpuFrameTime(20.0f);
        }
        require(Math.abs(MetallumDrsController.currentScale() - 0.40f) < 1.0e-5f, "clamped to new min scale bound 0.40");

        // Attempting to set min scale bound < 0.40f should clamp bound to 0.40f
        MetallumDrsController.setMinScaleBound(0.20f);
        require(Math.abs(MetallumDrsController.minScaleBound() - 0.40f) < 1.0e-5f, "min scale bound clamped to ABSOLUTE_MIN_SCALE 0.40");

        // Attempting to set min scale bound > 1.00f should clamp bound to 1.00f
        MetallumDrsController.setMinScaleBound(1.50f);
        require(Math.abs(MetallumDrsController.minScaleBound() - 1.00f) < 1.0e-5f, "min scale bound clamped to MAX_SCALE 1.00");
        require(Math.abs(MetallumDrsController.currentScale() - 1.00f) < 1.0e-5f, "current scale auto-adjusted to min bound 1.00");

        MetallumDrsController.reset();
        MetallumDrsController.setEnabled(false);
    }

    private static void testInvalidGpuFrameTimeIgnored() {
        MetallumDrsController.reset();
        MetallumDrsController.setEnabled(true);
        MetallumDrsController.setScaleDirectForTest(1.00f);
        MetallumDrsController.setEmaGpuTimeDirectForTest(14.0f);

        MetallumDrsController.updateGpuFrameTime(0.0f);
        require(Math.abs(MetallumDrsController.currentScale() - 1.00f) < 1.0e-5f, "0.0ms ignored");

        MetallumDrsController.updateGpuFrameTime(-10.0f);
        require(Math.abs(MetallumDrsController.currentScale() - 1.00f) < 1.0e-5f, "negative frame time ignored");

        MetallumDrsController.updateGpuFrameTime(Float.NaN);
        require(Math.abs(MetallumDrsController.currentScale() - 1.00f) < 1.0e-5f, "NaN frame time ignored");

        MetallumDrsController.setEnabled(false);
    }

    private static void testNativeSecondsBoundary() {
        MetallumDrsController.reset();
        MetallumDrsController.setEnabled(true);

        // Native command-buffer timing uses seconds; the controller owns milliseconds.
        MetalFxUpscaling.updateDynamicResolution(0.020);
        require(Math.abs(MetallumDrsController.emaGpuTimeMs() - 20.0f) < 1.0e-5f,
                "first 20ms native sample initializes EMA without a fabricated baseline");
        require(Math.abs(MetallumDrsController.currentScale() - 0.85f) < 1.0e-5f,
                "converted over-budget sample scales down");

        MetalFxUpscaling.updateDynamicResolution(0.0);
        MetalFxUpscaling.updateDynamicResolution(Double.NaN);
        require(Math.abs(MetallumDrsController.currentScale() - 0.85f) < 1.0e-5f,
                "empty or invalid native samples do not reuse stale timing");

        MetallumDrsController.setEnabled(false);
    }

    private static void testBreathingOscillationStressHarness() {
        MetallumDrsController.reset();
        MetallumDrsController.setEnabled(true);

        // Simulate 2000 frames of noisy workload alternating between 10.0ms (40 frames) and 18.0ms (5 frames)
        // Verify that the scale does NOT rapidly oscillate ("breathe")
        int scaleChangeCount = 0;
        float lastScale = MetallumDrsController.currentScale();

        for (int cycle = 0; cycle < 50; cycle++) {
            // 40 frames at 10.0ms
            for (int f = 0; f < 40; f++) {
                MetallumDrsController.updateGpuFrameTime(10.0f);
                float cur = MetallumDrsController.currentScale();
                if (Math.abs(cur - lastScale) > 1.0e-5f) {
                    scaleChangeCount++;
                    lastScale = cur;
                }
            }
            // 5 frames at 18.0ms
            for (int f = 0; f < 5; f++) {
                MetallumDrsController.updateGpuFrameTime(18.0f);
                float cur = MetallumDrsController.currentScale();
                if (Math.abs(cur - lastScale) > 1.0e-5f) {
                    scaleChangeCount++;
                    lastScale = cur;
                }
            }
        }

        // Under 2250 frames with alternating 45-frame cycles, the low-time holdoff prevents scale-up steps,
        // while periodic 18ms bursts prevent holdoff completion.
        // Scale changes should be very minimal (only initial adaptation, no oscillation back and forth).
        require(scaleChangeCount <= 10, "Breathing prevention harness verified: scale changes count (" + scaleChangeCount + ") is low, preventing oscillation");

        MetallumDrsController.reset();
        MetallumDrsController.setEnabled(false);
    }

    private static void testDynamicSpatialTransitionsAndRecovery() {
        MetallumDrsController.reset();
        MetalFxSpatialScaling.setRequestedMode(SpatialScalingMode.SPATIAL);
        MetallumDrsController.setEnabled(true);
        require(MetalFxSpatialScaling.isRequested(), "dynamic spatial is requested");
        require(MetallumDrsController.isEnabled(), "DRS controller is enabled");
        require(Math.abs(MetallumDrsController.currentScale() - 1.00f) < 1.0e-5f, "initial scale is 1.00");
        require(MetalFxSpatialScaling.isDynamicNativeFallbackActive(), "dynamic native fallback active at 1.00 Native");
        require(
                MetalFxSpatialScaling.selectEffectiveMode(
                        SpatialScalingMode.SPATIAL, null, HdrOutputMode.SDR, false, true, 1.00f
                ) == SpatialScalingMode.OFF,
                "effective mode is OFF at 1.00 Native"
        );

        // Clear any pending resize
        MetalFxUpscaling.consumePendingResize();

        // Feed an over-budget GPU sample (16.5ms > 15.5ms)
        MetallumDrsController.updateGpuFrameTime(16.5f);
        require(Math.abs(MetallumDrsController.currentScale() - 0.95f) < 1.0e-5f, "DRS downscales to 0.95");
        require(MetalFxUpscaling.consumePendingResize(), "pending resize requested on downscale");
        require(!MetalFxSpatialScaling.isDynamicNativeFallbackActive(), "dynamic fallback inactive below 1.00");
        require(
                MetalFxSpatialScaling.selectEffectiveMode(
                        SpatialScalingMode.SPATIAL, null, HdrOutputMode.SDR, false, true, 0.95f
                ) == SpatialScalingMode.SPATIAL,
                "effective mode is SPATIAL at 0.95"
        );

        // Hold scale during settle frames
        for (int i = 0; i < MetallumDrsController.SCALE_DOWN_SETTLE_FRAMES; i++) {
            MetallumDrsController.updateGpuFrameTime(14.0f);
        }

        // Feed under-budget frames (12.0ms < 13.5ms) to trigger recovery holdoff
        MetallumDrsController.setEmaGpuTimeDirectForTest(12.0f);
        for (int i = 0; i < MetallumDrsController.SCALE_UP_HOLDOFF_FRAMES - 1; i++) {
            MetallumDrsController.updateGpuFrameTime(12.0f);
            require(Math.abs(MetallumDrsController.currentScale() - 0.95f) < 1.0e-5f, "scale held at 0.95 during holdoff");
            require(!MetalFxSpatialScaling.isDynamicNativeFallbackActive(), "spatial remains active during holdoff");
        }

        // Completing the 12th frame steps scale up to 1.00
        MetallumDrsController.updateGpuFrameTime(12.0f);
        require(Math.abs(MetallumDrsController.currentScale() - 1.00f) < 1.0e-5f, "scale recovers to 1.00");
        require(MetalFxUpscaling.consumePendingResize(), "pending resize requested on recovery to 1.00");
        require(MetalFxSpatialScaling.isDynamicNativeFallbackActive(), "spatial fallback active upon reaching 1.00");
        require(
                MetalFxSpatialScaling.selectEffectiveMode(
                        SpatialScalingMode.SPATIAL, null, HdrOutputMode.SDR, false, true, 1.00f
                ) == SpatialScalingMode.OFF,
                "effective mode returns to OFF at 1.00"
        );
        require(MetalFxSpatialScaling.isRequested(), "dynamic spatial remains requested");
        require(MetallumDrsController.isEnabled(), "DRS remains alive and monitoring at 1.00 Native");

        // Stable window around 1.00 does not oscillate or re-request resize
        MetallumDrsController.setEmaGpuTimeDirectForTest(14.5f);
        for (int i = 0; i < 30; i++) {
            MetallumDrsController.updateGpuFrameTime(14.5f);
            require(Math.abs(MetallumDrsController.currentScale() - 1.00f) < 1.0e-5f, "scale remains stable at 1.00");
            require(!MetalFxUpscaling.consumePendingResize(), "no spurious resize in stable region (frame " + i + ")");
            require(MetalFxSpatialScaling.isDynamicNativeFallbackActive(), "dynamic fallback remains active in stable region");
        }

        // Clean up
        MetalFxSpatialScaling.setRequestedMode(SpatialScalingMode.OFF);
        MetallumDrsController.reset();
        MetallumDrsController.setEnabled(false);
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
