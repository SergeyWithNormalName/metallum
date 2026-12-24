package com.metallum.client.renderer.interpolation;

/** CPU-only transition tests for the render-thread frame-rate profile controller. */
public final class AdaptiveFrameRateModeControllerTests {
    private AdaptiveFrameRateModeControllerTests() {
    }

    public static void main(final String[] args) {
        testFiRecoveryRequiresDwellAndFreshSources();
        testSelectableProfilesAndDrsFloorEligibility();
        testNoGenerationNeverRequestsInterpolation();
        testMaximumSmoothnessWaitsForDwellAndTracksMonitorRefresh();
        testSelectedOutputTargets();
        testMaximumSmoothnessCapSurvivesTransientFiPhasesAndGameplayGates();
        testMaximumSmoothnessUsesSparseDownscaleAndUpscaleReprime();
        testMaximumSmoothnessRequiresMeasuredSourceFloorAndStableRecovery();
        testFiPhasesFailOpenAfterProlongedStaleness();
        testRealOnlyProbeCountsOnlyFreshFrames();
        testNoChangeResizeAttemptHasBoundedRetryHoldoff();
        testMaximumSmoothnessRequiresVsyncAndSupportedRefresh();
        testStableFpsNeedsExplainedSustainedShortfall();
        testStableFiPreparationAndCadenceGapPreserveExtent();
        testStableFiSurvivesOrdinaryJitterAndStaleSamples();
        testStableFiCanDownscaleWithoutRespondingToOrdinaryMisses();
        testProfileSmokeResizeHoldsAppliedExtentThroughReprime();
        testStableFiUsesBoundedRecoveryProbeAndHoldoff();
        testUserLimitAtOrBelowTargetSuppressesStableFi();
        System.out.println("Adaptive frame-rate mode controller CPU tests passed");
    }

    private static void testFiRecoveryRequiresDwellAndFreshSources() {
        var recovery = new FrameInterpolationRecovery();
        var cause = FrameInterpolationRuntimeStatus.Reason.WARMUP_TIMEOUT;
        long start = 1_000_000_000L;
        recovery.pause(cause, start);
        require(!recovery.considerRetry(start + 999_999_999L, true), "first cooldown must elapse");
        for (int i = 0; i < 7; i++) {
            require(!recovery.considerRetry(start + 1_000_000_000L + i, true), "must sample eight real frames");
        }
        require(!recovery.considerRetry(start + 1_000_000_010L, false), "bad source interrupts qualification");
        for (int i = 0; i < 8; i++) {
            require(recovery.considerRetry(start + 1_000_000_020L + i, true) == (i == 7),
                    "retry only after eight consecutive healthy frames");
        }
        long retry = start + 1_100_000_000L;
        recovery.pause(cause, retry);
        require(!recovery.considerRetry(retry + 1_999_999_999L, true), "failed retry doubles backoff");
        recovery.observeDisplayedHealth(retry + 2_000_000_000L, true);
        recovery.observeDisplayedHealth(retry + 3_000_000_000L, true);
        long failure = retry + 3_100_000_000L;
        recovery.pause(cause, failure);
        for (int i = 0; i < 8; i++) {
            require(recovery.considerRetry(failure + 1_000_000_000L + i, true) == (i == 7),
                    "confirmed on-screen cadence restores the short backoff");
        }
    }

    private static void testSelectedOutputTargets() {
        for (int output : new int[] {60, 90, 120}) {
            AdaptiveFrameRateModeController controller = new AdaptiveFrameRateModeController();
            controller.update(FrameRateMode.MAXIMUM_SMOOTHNESS, 120, output, 120, true, true,
                    true, output / 2.0, 8, 8.0, 8, 0, 10.0, 0.8f, 0.5f, 1.0, 0L);
            require(controller.sourceLimitHz() == output / 2 && controller.drsTargetHz() == output / 2,
                    "selected output must set its half-rate source budget: " + output);
        }
    }

    private static void testSelectableProfilesAndDrsFloorEligibility() {
        require(FrameRateMode.selectableValues().size() == 3
                        && FrameRateMode.selectableValues().contains(FrameRateMode.MANUAL)
                        && FrameRateMode.selectableValues().contains(FrameRateMode.BALANCE)
                        && FrameRateMode.selectableValues().contains(FrameRateMode.NO_GENERATION)
                        && !FrameRateMode.selectableValues().contains(FrameRateMode.MAXIMUM_SMOOTHNESS)
                        && !FrameRateMode.selectableValues().contains(FrameRateMode.STABLE_FPS),
                "Manual and the three supported automatic profiles are selectable");
        require(FrameRateMode.NO_GENERATION.usesAutomaticSpatialDrsFloor()
                        && FrameRateMode.MAXIMUM_SMOOTHNESS.usesAutomaticSpatialDrsFloor()
                        && !FrameRateMode.MANUAL.usesAutomaticSpatialDrsFloor()
                        && !FrameRateMode.STABLE_FPS.usesAutomaticSpatialDrsFloor(),
                "the 0.40 DRS floor is limited to supported automatic profiles");
    }

    private static void testNoGenerationNeverRequestsInterpolation() {
        AdaptiveFrameRateModeController controller = new AdaptiveFrameRateModeController();
        update(controller, FrameRateMode.NO_GENERATION, 120, 0, true, true,
                true, 48.0, 8, 12.0, 8, 0, 12.0, 0.75f, 0.50f, 1_000_000_000L);
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.NO_GENERATION,
                "No Generation phase");
        require(!controller.frameInterpolationRequested(), "No Generation must keep FI disabled");
        require(!controller.freezeResolution(), "No Generation must leave DRS active");
    }

    private static void testMaximumSmoothnessWaitsForDwellAndTracksMonitorRefresh() {
        AdaptiveFrameRateModeController controller = new AdaptiveFrameRateModeController();
        update(controller, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 60.0, 8, 8.0, 8, 0, 10.0, 0.80f, 0.50f, 0L);
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.PREPARING,
                "maximum smoothness starts by preparing DRS");
        require(!controller.frameInterpolationRequested(), "FI must wait for the DRS settle interval");
        require(controller.drsTargetHz() == 60, "120 Hz monitor should target 60 source FPS");

        long beforeDwell = AdaptiveFrameRateModeController.DRS_SETTLE_NANOSECONDS - 1;
        update(controller, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 60.0, 8, 8.0, 8, 0, 10.0, 0.80f, 0.50f, beforeDwell);
        require(!controller.frameInterpolationRequested(), "FI must not start before DRS settles");

        update(controller, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 60.0, 8, 8.0, 8, 0, 10.0, 0.80f, 0.50f,
                AdaptiveFrameRateModeController.DRS_SETTLE_NANOSECONDS);
        require(controller.frameInterpolationRequested(), "FI should start after fresh samples and DRS dwell");
        require(controller.freezeResolution(), "FI history requires stable Spatial extent");
        require(controller.sourceLimitHz() == 60, "120 Hz source cap");

        update(controller, FrameRateMode.MAXIMUM_SMOOTHNESS, 144, 0, true, true,
                true, 72.0, 8, 8.0, 8, 0, 10.0, 0.80f, 0.50f,
                AdaptiveFrameRateModeController.DRS_SETTLE_NANOSECONDS + 1);
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.MAXIMUM_FI,
                "monitor refresh change should keep a healthy FI phase");
        require(controller.sourceLimitHz() == 72 && controller.drsTargetHz() == 72,
                "144 Hz monitor should recalculate the source cap to 72 FPS");

        update(controller, FrameRateMode.MAXIMUM_SMOOTHNESS, 160, 55, true, true,
                true, 72.0, 8, 8.0, 8, 0, 10.0, 0.80f, 0.50f,
                AdaptiveFrameRateModeController.DRS_SETTLE_NANOSECONDS + 2);
        require(controller.sourceLimitHz() == 55 && controller.drsTargetHz() == 55,
                "user FPS limit must bound monitor-derived source cap");
    }

    private static void testMaximumSmoothnessCapSurvivesTransientFiPhasesAndGameplayGates() {
        AdaptiveFrameRateModeController controller = new AdaptiveFrameRateModeController();
        update(controller, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 60.0, 8, 8.0, 8, 0, 10.0, 0.80f, 0.50f, 0L);
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.PREPARING
                        && !controller.frameInterpolationRequested()
                        && controller.sourceLimitHz() == 60,
                "warmup must already use the supported 120-to-60 source cap");
        require(controller.sourceLimitHz(true) == 60 && controller.sourceLimitHz(false) == 0,
                "the cap is available in foreground gameplay and released while inactive");
        require(AdaptiveFrameRateModeController.isForegroundGameplay(true, true, true, false),
                "an active, unpaused world is foreground gameplay");
        require(!AdaptiveFrameRateModeController.isForegroundGameplay(false, false, true, false),
                "menus without a world must not retain the profile cap");
        require(!AdaptiveFrameRateModeController.isForegroundGameplay(true, true, false, false),
                "unfocused windows must not retain the profile cap");
        require(!AdaptiveFrameRateModeController.isForegroundGameplay(true, true, true, true),
                "paused gameplay must not retain the profile cap");

        update(controller, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, false, true,
                true, 60.0, 8, 8.0, 8, 0, 10.0, 0.80f, 0.50f, 1L);
        require(controller.sourceLimitHz() == 0,
                "turning display sync off must remove the profile cap immediately");

        update(controller, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 20, true, true,
                true, 60.0, 8, 8.0, 8, 0, 10.0, 0.80f, 0.50f, 2L);
        require(controller.sourceLimitHz() == 20 && !controller.frameInterpolationRequested(),
                "the user limit remains the ceiling even when it is below FI admission floor");

        update(controller, FrameRateMode.MANUAL, 120, 0, true, true,
                true, 60.0, 8, 8.0, 8, 0, 10.0, 0.80f, 0.50f, 3L);
        require(controller.sourceLimitHz(true) == 0,
                "Manual mode must not inherit a stale Maximum Smoothness cap");
    }

    private static void testMaximumSmoothnessRequiresVsyncAndSupportedRefresh() {
        AdaptiveFrameRateModeController controller = new AdaptiveFrameRateModeController();
        update(controller, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, false, true,
                true, 60.0, 8, 8.0, 8, 0, 10.0, 0.80f, 0.50f, 0L);
        require(!controller.frameInterpolationRequested() && controller.sourceLimitHz() == 0,
                "VSync-off must stay DRS-only without a half-refresh cap");

        update(controller, FrameRateMode.MAXIMUM_SMOOTHNESS, 60, 0, true, true,
                true, 60.0, 8, 8.0, 8, 0, 10.0, 0.80f, 0.50f, 1_000_000_000L);
        require(!controller.frameInterpolationRequested() && controller.sourceLimitHz() == 0,
                "unsupported low refresh must not request FI or cap the source rate");

        update(controller, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, false,
                true, 60.0, 8, 8.0, 8, 0, 10.0, 0.80f, 0.50f, 2_000_000_000L);
        require(controller.sourceLimitHz() == 0,
                "a display without the FI capability must not receive the profile cap");
    }

    private static void testMaximumSmoothnessRequiresMeasuredSourceFloorAndStableRecovery() {
        AdaptiveFrameRateModeController lowCadence = new AdaptiveFrameRateModeController();
        update(lowCadence, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 30, true, true,
                true, 29.8, 8, 8.0, 8, 0, 10.0, 0.80f, 0.50f, 0L);
        update(lowCadence, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 30, true, true,
                true, 29.8, 8, 8.0, 8, 0, 10.0, 0.80f, 0.50f,
                AdaptiveFrameRateModeController.DRS_SETTLE_NANOSECONDS);
        require(lowCadence.sourceLimitHz() == 30 && lowCadence.frameInterpolationRequested(),
                "the 30-FPS source cap should allow the native cadence probe to start");

        AdaptiveFrameRateModeController preparing = new AdaptiveFrameRateModeController();
        update(preparing, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 34.9, 8, 8.0, 8, 0, 10.0, 0.80f, 0.50f, 0L);
        update(preparing, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 34.9, 8, 8.0, 8, 0, 10.0, 0.80f, 0.50f,
                AdaptiveFrameRateModeController.DRS_SETTLE_NANOSECONDS);
        require(preparing.phase() == AdaptiveFrameRateModeController.Phase.PREPARING
                        && !preparing.frameInterpolationRequested() && !preparing.freezeResolution()
                        && preparing.sourceLimitHz() == 60,
                "a source below 35 FPS must block FI while retaining the selected profile cap");

        long underFloorConfirmed = AdaptiveFrameRateModeController.SOURCE_FLOOR_FALLBACK_CONFIRMATION_NANOSECONDS;
        update(preparing, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 34.9, 8, 8.0, 8, 0, 10.0, 0.80f, 0.50f, underFloorConfirmed);
        long recoveredAt = underFloorConfirmed + 1L;
        update(preparing, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 36.0, 8, 8.0, 8, 0, 10.0, 0.80f, 0.50f, recoveredAt);
        update(preparing, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 36.0, 8, 8.0, 8, 0, 10.0, 0.80f, 0.50f,
                recoveredAt + AdaptiveFrameRateModeController.SOURCE_FLOOR_RECOVERY_HOLDOFF_NANOSECONDS - 1L);
        require(!preparing.frameInterpolationRequested() && !preparing.freezeResolution(),
                "a brief return above the source floor must not immediately re-enable FI");
        update(preparing, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 36.0, 8, 8.0, 8, 0, 10.0, 0.80f, 0.50f,
                recoveredAt + AdaptiveFrameRateModeController.SOURCE_FLOOR_RECOVERY_HOLDOFF_NANOSECONDS);
        require(preparing.phase() == AdaptiveFrameRateModeController.Phase.MAXIMUM_FI
                        && preparing.frameInterpolationRequested() && preparing.freezeResolution()
                        && preparing.sourceLimitHz() == 60,
                "sustained fresh source-floor recovery should restore the 60-to-120 profile");

        AdaptiveFrameRateModeController active = new AdaptiveFrameRateModeController();
        update(active, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 60.0, 8, 8.0, 8, 0, 10.0, 0.80f, 0.50f, 0L);
        long fiAt = AdaptiveFrameRateModeController.DRS_SETTLE_NANOSECONDS;
        update(active, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 60.0, 8, 8.0, 8, 0, 10.0, 0.80f, 0.50f, fiAt);
        require(active.frameInterpolationRequested(), "fixture must enter Maximum Smoothness FI");
        long underFloorStart = fiAt + 50_000_000L;
        update(active, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 34.9, 8, 8.0, 8, 0, 10.0, 0.80f, 0.50f, underFloorStart);
        update(active, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 34.9, 8, 8.0, 8, 0, 10.0, 0.80f, 0.50f,
                underFloorStart + AdaptiveFrameRateModeController.SOURCE_FLOOR_FALLBACK_CONFIRMATION_NANOSECONDS - 1L);
        require(active.frameInterpolationRequested(), "a brief source-floor dip must not flap FI off");
        update(active, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 34.9, 8, 8.0, 8, 0, 10.0, 0.80f, 0.50f,
                underFloorStart + AdaptiveFrameRateModeController.SOURCE_FLOOR_FALLBACK_CONFIRMATION_NANOSECONDS);
        require(active.phase() == AdaptiveFrameRateModeController.Phase.PREPARING
                        && !active.frameInterpolationRequested() && !active.freezeResolution()
                        && active.sourceLimitHz() == 60,
                "persistent source below 35 FPS must return Maximum Smoothness to unfrozen DRS without losing its 60 FPS cap");

        long activeRecoveryAt = underFloorStart
                + AdaptiveFrameRateModeController.SOURCE_FLOOR_FALLBACK_CONFIRMATION_NANOSECONDS + 1L;
        update(active, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 36.0, 8, 8.0, 8, 0, 10.0, 0.80f, 0.50f, activeRecoveryAt);
        update(active, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 36.0, 8, 8.0, 8, 0, 10.0, 0.80f, 0.50f,
                activeRecoveryAt + AdaptiveFrameRateModeController.SOURCE_FLOOR_RECOVERY_HOLDOFF_NANOSECONDS - 1L);
        require(!active.frameInterpolationRequested() && !active.freezeResolution(),
                "under-floor recovery must respect its full dwell before restoring FI");
        update(active, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 36.0, 8, 8.0, 8, 0, 10.0, 0.80f, 0.50f,
                activeRecoveryAt + AdaptiveFrameRateModeController.SOURCE_FLOOR_RECOVERY_HOLDOFF_NANOSECONDS);
        require(active.phase() == AdaptiveFrameRateModeController.Phase.MAXIMUM_FI
                        && active.frameInterpolationRequested(),
                "Maximum Smoothness should recover after stable source-floor cadence returns");

        long staleAt = activeRecoveryAt
                + AdaptiveFrameRateModeController.SOURCE_FLOOR_RECOVERY_HOLDOFF_NANOSECONDS + 1L;
        update(active, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 36.0, 8, 8.0, 8,
                AdaptiveFrameRateModeController.MAX_GPU_SAMPLE_AGE_FRAMES + 1,
                10.0, 0.80f, 0.50f, staleAt);
        require(active.frameInterpolationRequested() && active.freezeResolution(),
                "one stale sample must preserve an active Maximum Smoothness extent");
        update(active, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 36.0, 8, 8.0, 8,
                AdaptiveFrameRateModeController.MAX_GPU_SAMPLE_AGE_FRAMES + 1,
                10.0, 0.80f, 0.50f,
                staleAt + AdaptiveFrameRateModeController.TELEMETRY_STALE_FI_GRACE_NANOSECONDS);
        require(active.phase() == AdaptiveFrameRateModeController.Phase.PREPARING
                        && !active.frameInterpolationRequested() && !active.freezeResolution()
                        && active.sourceLimitHz() == 60,
                "prolonged stale telemetry must release FI while retaining Maximum Smoothness pacing");
    }

    private static void testFiPhasesFailOpenAfterProlongedStaleness() {
        AdaptiveFrameRateModeController stable = stableFiController();
        long staleAt = 1_100_000_000L;
        update(stable, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 55.0, 8, 9.0, 8,
                AdaptiveFrameRateModeController.MAX_GPU_SAMPLE_AGE_FRAMES + 1,
                12.0, 0.50f, 0.50f, staleAt);
        require(stable.phase() == AdaptiveFrameRateModeController.Phase.STABLE_FI
                        && stable.frameInterpolationRequested() && stable.freezeResolution(),
                "one stale telemetry interval must preserve the stable FI extent");
        long staleDeadline = staleAt + AdaptiveFrameRateModeController.TELEMETRY_STALE_FI_GRACE_NANOSECONDS;
        update(stable, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 55.0, 8, 9.0, 8,
                AdaptiveFrameRateModeController.MAX_GPU_SAMPLE_AGE_FRAMES + 1,
                12.0, 0.50f, 0.50f, staleDeadline - 1L);
        require(stable.frameInterpolationRequested() && stable.freezeResolution(),
                "FI should retain its extent through the bounded stale grace");
        update(stable, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 55.0, 8, 9.0, 8,
                AdaptiveFrameRateModeController.MAX_GPU_SAMPLE_AGE_FRAMES + 1,
                12.0, 0.50f, 0.50f, staleDeadline);
        require(stable.phase() == AdaptiveFrameRateModeController.Phase.STABLE_DRS
                        && !stable.frameInterpolationRequested() && !stable.freezeResolution(),
                "prolonged stale FI telemetry must fail open to DRS");

        long freshAgain = staleDeadline + 1L;
        update(stable, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 55.0, 8, 9.0, 8, 0, 12.0, 0.50f, 0.50f, freshAgain);
        require(stable.phase() == AdaptiveFrameRateModeController.Phase.STABLE_DRS
                        && !stable.frameInterpolationRequested(),
                "fresh telemetry must not skip the native source-floor recovery dwell");
        update(stable, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 55.0, 8, 9.0, 8, 0, 12.0, 0.50f, 0.50f,
                freshAgain + AdaptiveFrameRateModeController.SOURCE_FLOOR_RECOVERY_HOLDOFF_NANOSECONDS - 1L);
        require(!stable.frameInterpolationRequested(),
                "FI must stay disabled until the full source-floor recovery dwell expires");
        update(stable, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 55.0, 8, 9.0, 8, 0, 12.0, 0.50f, 0.50f,
                freshAgain + AdaptiveFrameRateModeController.SOURCE_FLOOR_RECOVERY_HOLDOFF_NANOSECONDS);
        require(stable.phase() == AdaptiveFrameRateModeController.Phase.STABLE_FI,
                "stable FI may recover after fresh telemetry and the source-floor dwell");

        AdaptiveFrameRateModeController preparing = new AdaptiveFrameRateModeController();
        update(preparing, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 55.0, 8, 9.0, 8, 0, 18.0, 0.80f, 0.50f, 0L);
        long scaleChangeAt = AdaptiveFrameRateModeController.BELOW_TARGET_CONFIRMATION_NANOSECONDS
                - 100_000_000L;
        update(preparing, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 55.0, 8, 9.0, 8, 0, 18.0, 0.75f, 0.50f, scaleChangeAt);
        long belowTargetConfirmed = AdaptiveFrameRateModeController.BELOW_TARGET_CONFIRMATION_NANOSECONDS;
        update(preparing, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 55.0, 8, 9.0, 8, 0, 18.0, 0.75f, 0.50f, belowTargetConfirmed);
        require(preparing.phase() == AdaptiveFrameRateModeController.Phase.FI_PREPARING
                        && preparing.freezeResolution() && !preparing.frameInterpolationRequested(),
                "fixture must enter FI preparation with a pending extent dwell");
        long preparingStaleAt = belowTargetConfirmed + 100_000_000L;
        update(preparing, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                false, Double.NaN, 0, 9.0, 8, 0, 18.0, 0.75f, 0.50f, preparingStaleAt);
        require(preparing.phase() == AdaptiveFrameRateModeController.Phase.FI_PREPARING
                        && preparing.freezeResolution(),
                "a transient FI-preparation gap must preserve the current extent");
        update(preparing, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                false, Double.NaN, 0, 9.0, 8, 0, 18.0, 0.75f, 0.50f,
                preparingStaleAt + AdaptiveFrameRateModeController.TELEMETRY_STALE_FI_GRACE_NANOSECONDS);
        require(preparing.phase() == AdaptiveFrameRateModeController.Phase.STABLE_DRS
                        && !preparing.freezeResolution(),
                "FI preparation must not hold DRS indefinitely when source history stays unknown");
    }

    private static void testRealOnlyProbeCountsOnlyFreshFrames() {
        AdaptiveFrameRateModeController controller = stableFiController();
        long probeStart = enterRealOnlyProbe(controller);
        long staleStart = probeStart + 1L;
        for (int frame = 0; frame < AdaptiveFrameRateModeController.REAL_ONLY_PROBE_FRAMES; frame++) {
            update(controller, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                    true, 60.0, 8, 3.0, 8,
                    AdaptiveFrameRateModeController.MAX_GPU_SAMPLE_AGE_FRAMES + 1,
                    14.0, 0.50f, 0.50f, staleStart + frame * 10_000_000L);
        }
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.REAL_ONLY_PROBE
                        && !controller.frameInterpolationRequested() && controller.freezeResolution(),
                "stale observations must not consume the eight-frame real-only probe");
        for (int frame = 0; frame < AdaptiveFrameRateModeController.REAL_ONLY_PROBE_FRAMES - 1; frame++) {
            update(controller, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                    true, 60.0, 8, 3.0, 8, 0, 14.0, 0.50f, 0.50f,
                    staleStart + 100_000_000L + frame * 10_000_000L);
        }
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.REAL_ONLY_PROBE,
                "probe must still need eight fresh observations after stale frames");
        update(controller, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 60.0, 8, 3.0, 8, 0, 14.0, 0.50f, 0.50f,
                staleStart + 180_000_000L);
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.STABLE_DRS
                        && !controller.frameInterpolationRequested(),
                "eight fresh healthy observations should complete the real-only probe");

        AdaptiveFrameRateModeController timeout = stableFiController();
        long timeoutProbeStart = enterRealOnlyProbe(timeout);
        long timeoutStaleAt = timeoutProbeStart + 1L;
        update(timeout, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 60.0, 8, 3.0, 8,
                AdaptiveFrameRateModeController.MAX_GPU_SAMPLE_AGE_FRAMES + 1,
                14.0, 0.50f, 0.50f, timeoutStaleAt);
        update(timeout, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 60.0, 8, 3.0, 8,
                AdaptiveFrameRateModeController.MAX_GPU_SAMPLE_AGE_FRAMES + 1,
                14.0, 0.50f, 0.50f,
                timeoutStaleAt + AdaptiveFrameRateModeController.TELEMETRY_STALE_FI_GRACE_NANOSECONDS);
        require(timeout.phase() == AdaptiveFrameRateModeController.Phase.STABLE_DRS
                        && !timeout.frameInterpolationRequested() && !timeout.freezeResolution(),
                "a real-only probe with prolonged stale telemetry must fail open to DRS");
    }

    private static long enterRealOnlyProbe(final AdaptiveFrameRateModeController controller) {
        long headroomStart = AdaptiveFrameRateModeController.HEADROOM_CONFIRMATION_NANOSECONDS
                + AdaptiveFrameRateModeController.BELOW_TARGET_CONFIRMATION_NANOSECONDS;
        update(controller, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 60.0, 8, 3.0, 8, 0, 14.0, 0.50f, 0.50f, headroomStart);
        long probeStart = headroomStart + AdaptiveFrameRateModeController.HEADROOM_CONFIRMATION_NANOSECONDS;
        update(controller, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 60.0, 8, 3.0, 8, 0, 14.0, 0.50f, 0.50f, probeStart);
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.REAL_ONLY_PROBE,
                "fixture must enter the bounded real-only probe");
        return probeStart;
    }

    private static void testMaximumSmoothnessUsesSparseDownscaleAndUpscaleReprime() {
        AdaptiveFrameRateModeController controller = new AdaptiveFrameRateModeController();
        update(controller, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 60.0, 8, 8.0, 8, 0, 12.0, 0.80f, 0.50f, 0L);
        update(controller, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 60.0, 8, 8.0, 8, 0, 12.0, 0.80f, 0.50f,
                AdaptiveFrameRateModeController.DRS_SETTLE_NANOSECONDS);
        require(controller.frameInterpolationRequested(), "fixture must reach maximum smoothness FI");

        long pressureStart = AdaptiveFrameRateModeController.DRS_SETTLE_NANOSECONDS + 1;
        update(controller, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 58.0, 8, 16.0, 8, 0, 18.0, 0.80f, 0.50f, pressureStart);
        update(controller, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 58.0, 8, 16.0, 8, 0, 18.0, 0.80f, 0.50f,
                pressureStart + AdaptiveFrameRateModeController.SCALE_PRESSURE_CONFIRMATION_NANOSECONDS);
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.RESCALING,
                "sustained GPU pressure should request a real-only DRS resize window");
        require(!controller.frameInterpolationRequested() && !controller.freezeResolution(),
                "DRS must be allowed to downscale while FI is drained");
        require(controller.sourceLimitHz() == 60,
                "profile source cap must remain through the real-only resize");

        long resizeAt = pressureStart + AdaptiveFrameRateModeController.SCALE_PRESSURE_CONFIRMATION_NANOSECONDS + 1;
        update(controller, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                false, 58.0, 8, 12.0, 8, 0, 18.0, 0.75f, 0.50f, resizeAt);
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.RESIZE_SETTLING
                        && controller.freezeResolution() && !controller.frameInterpolationRequested()
                        && controller.sourceLimitHz() == 60,
                "extent change must drain FI and freeze DRS for generation/history re-prime while retaining the 60 FPS cap");
        update(controller, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 60.0, 8, 12.0, 8, 0, 14.0, 0.75f, 0.50f,
                resizeAt + AdaptiveFrameRateModeController.DRS_SETTLE_NANOSECONDS);
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.MAXIMUM_FI
                        && controller.frameInterpolationRequested() && controller.sourceLimitHz() == 60,
                "FI should resume after the resized generation and extent settle");

        long headroomStart = resizeAt + AdaptiveFrameRateModeController.DRS_SETTLE_NANOSECONDS + 1;
        update(controller, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 60.0, 8, 7.76, 8, 0, 12.0, 0.75f, 0.50f, headroomStart);
        long headroomDwell = AdaptiveFrameRateModeController.SCALE_HEADROOM_CONFIRMATION_NANOSECONDS;
        update(controller, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 60.0, 8, 7.76, 8, 0, 12.0, 0.75f, 0.50f, headroomStart + headroomDwell);
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.MAXIMUM_FI,
                "real-only warmup timings must not restart FI with a speculative upscale");

        long expensivePair = headroomStart + headroomDwell + 1;
        controller.update(FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 60.0, 8, 7.76, 8, 0, 12.0, 0.75f, 0.50f, 7.6, expensivePair);
        controller.update(FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 60.0, 8, 7.76, 8, 0, 12.0, 0.75f, 0.50f, 7.6, expensivePair + headroomDwell);
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.MAXIMUM_FI,
                "displayed FI still needs complete-pair GPU headroom before upscaling");

        long healthyPair = expensivePair + headroomDwell + 1;
        controller.update(FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 60.0, 8, 8.0, 8, 0, 12.0, 0.75f, 0.50f, 3.0, healthyPair);
        controller.update(FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 60.0, 8, 8.0, 8, 0, 12.0, 0.75f, 0.50f, 3.0, healthyPair + headroomDwell);
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.RESCALING,
                "displayed FI with sustained complete-pair headroom should allow a sparse upscale");
        long upscaleAt = healthyPair + headroomDwell + 1;
        update(controller, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                false, 60.0, 8, 8.0, 8, 0, 12.0, 0.80f, 0.50f, upscaleAt);
        update(controller, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 60.0, 8, 8.0, 8, 0, 12.0, 0.80f, 0.50f,
                upscaleAt + AdaptiveFrameRateModeController.DRS_SETTLE_NANOSECONDS);
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.MAXIMUM_FI
                        && controller.frameInterpolationRequested(),
                "FI should resume after sparse upscale and history re-prime");
    }

    private static void testNoChangeResizeAttemptHasBoundedRetryHoldoff() {
        AdaptiveFrameRateModeController controller = new AdaptiveFrameRateModeController();
        update(controller, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 60.0, 8, 8.0, 8, 0, 12.0, 0.80f, 0.50f, 0L);
        update(controller, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 60.0, 8, 8.0, 8, 0, 12.0, 0.80f, 0.50f,
                AdaptiveFrameRateModeController.DRS_SETTLE_NANOSECONDS);

        long pressureStart = AdaptiveFrameRateModeController.DRS_SETTLE_NANOSECONDS + 1;
        update(controller, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 58.0, 8, 16.0, 8, 0, 18.0, 0.80f, 0.50f, pressureStart);
        update(controller, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 58.0, 8, 16.0, 8, 0, 18.0, 0.80f, 0.50f,
                pressureStart + AdaptiveFrameRateModeController.SCALE_PRESSURE_CONFIRMATION_NANOSECONDS);
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.RESCALING,
                "fixture must request a resize attempt");

        long rescaleAt = pressureStart + AdaptiveFrameRateModeController.SCALE_PRESSURE_CONFIRMATION_NANOSECONDS;
        long finishAt = rescaleAt + AdaptiveFrameRateModeController.DRS_SETTLE_NANOSECONDS;
        update(controller, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 58.0, 8, 16.0, 8, 0, 18.0, 0.80f, 0.50f, finishAt);
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.MAXIMUM_FI
                        && controller.frameInterpolationRequested(),
                "profile should restore FI if a stable resize window produced no extent change");

        update(controller, FrameRateMode.MAXIMUM_SMOOTHNESS, 120, 0, true, true,
                true, 58.0, 8, 16.0, 8, 0, 18.0, 0.80f, 0.50f,
                finishAt + AdaptiveFrameRateModeController.NO_CHANGE_RESCALE_HOLDOFF_NANOSECONDS - 1);
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.MAXIMUM_FI,
                "no-change attempt must not repeatedly pause FI during its retry holdoff");
    }

    private static void testStableFpsNeedsExplainedSustainedShortfall() {
        AdaptiveFrameRateModeController controller = new AdaptiveFrameRateModeController();
        update(controller, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 55.0, 8, 9.0, 8, 0, 12.0, 0.50f, 0.50f, 0L);
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.STABLE_DRS,
                "stable profile starts with DRS");
        require(!controller.frameInterpolationRequested(), "shortfall must be confirmed before FI");

        long afterDwellBeforeShortfall = AdaptiveFrameRateModeController.DRS_SETTLE_NANOSECONDS;
        update(controller, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 55.0, 8, 9.0, 8, 0, 12.0, 0.50f, 0.50f,
                afterDwellBeforeShortfall);
        require(!controller.frameInterpolationRequested(), "one second of source shortfall is required");

        long afterShortfall = AdaptiveFrameRateModeController.BELOW_TARGET_CONFIRMATION_NANOSECONDS;
        update(controller, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 55.0, 8, 9.0, 8, 0, 12.0, 0.50f, 0.50f, afterShortfall);
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.STABLE_FI,
                "confirmed shortfall plus GPU pressure at minimum scale should request FI");

        AdaptiveFrameRateModeController unexplained = new AdaptiveFrameRateModeController();
        update(unexplained, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 55.0, 8, 5.0, 8, 0, 12.0, 0.80f, 0.50f, 0L);
        update(unexplained, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 55.0, 8, 5.0, 8, 0, 12.0, 0.80f, 0.50f,
                AdaptiveFrameRateModeController.BELOW_TARGET_CONFIRMATION_NANOSECONDS + 1);
        require(!unexplained.frameInterpolationRequested(),
                "unexplained shortfall above minimum scale must not trigger FI");
    }

    private static void testStableFiSurvivesOrdinaryJitterAndStaleSamples() {
        AdaptiveFrameRateModeController controller = stableFiController();
        update(controller, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 58.0, 8, 9.0, 8, 0, 12.0, 0.50f, 0.50f, 1_200_000_000L);
        require(controller.frameInterpolationRequested(), "ordinary under-target cadence must not disable FI");
        update(controller, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 61.0, 8, 9.0, 8, 0, 12.0, 0.50f, 0.50f, 1_300_000_000L);
        require(controller.frameInterpolationRequested(), "brief target recovery is not enough to probe native");
        update(controller, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 58.0, 8, 9.0, 8, 30, 12.0, 0.50f, 0.50f, 1_400_000_000L);
        require(controller.frameInterpolationRequested(), "stale timing must freeze FI transitions, not demote");
    }

    private static void testStableFiPreparationAndCadenceGapPreserveExtent() {
        AdaptiveFrameRateModeController belowFloor = new AdaptiveFrameRateModeController();
        update(belowFloor, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 34.9, 8, 16.0, 8, 0, 18.0, 0.50f, 0.50f, 0L);
        update(belowFloor, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 34.9, 8, 16.0, 8, 0, 18.0, 0.50f, 0.50f,
                2 * AdaptiveFrameRateModeController.BELOW_TARGET_CONFIRMATION_NANOSECONDS);
        require(belowFloor.phase() == AdaptiveFrameRateModeController.Phase.STABLE_DRS
                        && !belowFloor.frameInterpolationRequested() && !belowFloor.freezeResolution(),
                "the existing 35 FPS source floor must still reject sub-floor FI admission");

        AdaptiveFrameRateModeController controller = new AdaptiveFrameRateModeController();
        update(controller, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 55.0, 8, 9.0, 8, 0, 18.0, 0.80f, 0.50f, 0L);
        long scaleChangeAt = AdaptiveFrameRateModeController.BELOW_TARGET_CONFIRMATION_NANOSECONDS
                - 100_000_000L;
        update(controller, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 55.0, 8, 9.0, 8, 0, 18.0, 0.75f, 0.50f, scaleChangeAt);
        long belowTargetConfirmed = AdaptiveFrameRateModeController.BELOW_TARGET_CONFIRMATION_NANOSECONDS;
        update(controller, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 55.0, 8, 9.0, 8, 0, 18.0, 0.75f, 0.50f, belowTargetConfirmed);
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.FI_PREPARING
                        && !controller.frameInterpolationRequested() && controller.freezeResolution(),
                "CPU-limited FI admission must hold the current extent while DRS finishes settling");

        update(controller, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                false, Double.NaN, 0, 9.0, 8, 0, 18.0, 0.75f, 0.50f,
                belowTargetConfirmed + 100_000_000L);
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.FI_PREPARING
                        && controller.freezeResolution(),
                "a temporary source-history gap must not reopen DRS during FI preparation");

        long reprimeAt = scaleChangeAt + AdaptiveFrameRateModeController.DRS_SETTLE_NANOSECONDS;
        update(controller, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 55.0, 8, 9.0, 8, 0, 18.0, 0.75f, 0.50f, reprimeAt);
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.STABLE_FI
                        && controller.frameInterpolationRequested() && controller.freezeResolution(),
                "fresh source history should admit FI at the same stable extent");

        update(controller, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                false, Double.NaN, 0, 9.0, 8, 0, 18.0, 0.75f, 0.50f,
                reprimeAt + 100_000_000L);
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.STABLE_FI
                        && controller.frameInterpolationRequested() && controller.freezeResolution(),
                "native REAL_ONLY recovery must preserve the FI extent until history re-primes");
        update(controller, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 55.0, 8, 9.0, 8, 0, 18.0, 0.75f, 0.50f,
                reprimeAt + 200_000_000L);
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.STABLE_FI
                        && controller.freezeResolution(),
                "history re-prime must resume at the unchanged extent without DRS ping-pong");

        long pressureStart = reprimeAt + 300_000_000L;
        update(controller, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 55.0, 8, 16.0, 8, 0, 18.0, 0.75f, 0.50f, pressureStart);
        update(controller, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 55.0, 8, 16.0, 8, 0, 18.0, 0.75f, 0.50f,
                pressureStart + AdaptiveFrameRateModeController.SCALE_PRESSURE_CONFIRMATION_NANOSECONDS);
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.RESCALING
                        && !controller.frameInterpolationRequested() && !controller.freezeResolution(),
                "confirmed sustained GPU overload must still permit a bounded DRS downscale");
        long resizeAt = pressureStart
                + AdaptiveFrameRateModeController.SCALE_PRESSURE_CONFIRMATION_NANOSECONDS + 1L;
        update(controller, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                false, 55.0, 8, 12.0, 8, 0, 18.0, 0.70f, 0.50f, resizeAt);
        update(controller, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 55.0, 8, 12.0, 8, 0, 18.0, 0.70f, 0.50f,
                resizeAt + AdaptiveFrameRateModeController.DRS_SETTLE_NANOSECONDS);
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.STABLE_FI
                        && controller.frameInterpolationRequested() && controller.freezeResolution(),
                "FI should recover after the confirmed overload resize settles");
    }

    private static void testStableFiCanDownscaleWithoutRespondingToOrdinaryMisses() {
        AdaptiveFrameRateModeController controller = new AdaptiveFrameRateModeController();
        update(controller, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 55.0, 8, 9.0, 8, 0, 18.0, 0.80f, 0.50f, 0L);
        update(controller, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 55.0, 8, 9.0, 8, 0, 18.0, 0.80f, 0.50f,
                AdaptiveFrameRateModeController.BELOW_TARGET_CONFIRMATION_NANOSECONDS);
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.STABLE_FI,
                "CPU-explained shortfall can request FI above min DRS scale");

        long pressureStart = AdaptiveFrameRateModeController.BELOW_TARGET_CONFIRMATION_NANOSECONDS + 1;
        update(controller, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 58.0, 8, 16.0, 8, 0, 18.0, 0.80f, 0.50f, pressureStart);
        require(controller.frameInterpolationRequested(), "single heavy sample must not disable FI");
        update(controller, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 58.0, 8, 16.0, 8, 0, 18.0, 0.80f, 0.50f,
                pressureStart + AdaptiveFrameRateModeController.SCALE_PRESSURE_CONFIRMATION_NANOSECONDS);
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.RESCALING
                        && !controller.frameInterpolationRequested() && !controller.freezeResolution(),
                "only confirmed GPU pressure should open a brief real-only DRS resize window");

        long resizeAt = pressureStart + AdaptiveFrameRateModeController.SCALE_PRESSURE_CONFIRMATION_NANOSECONDS + 1;
        update(controller, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                false, 58.0, 8, 12.0, 8, 0, 18.0, 0.75f, 0.50f, resizeAt);
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.RESIZE_SETTLING
                        && controller.freezeResolution(),
                "new extent waits for renderer generation and temporal history to re-prime");
        update(controller, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 58.0, 8, 12.0, 8, 0, 18.0, 0.75f, 0.50f,
                resizeAt + AdaptiveFrameRateModeController.DRS_SETTLE_NANOSECONDS);
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.STABLE_FI
                        && controller.frameInterpolationRequested(),
                "FI resumes after the controlled DRS resize settles");
    }

    private static void testStableFiUsesBoundedRecoveryProbeAndHoldoff() {
        AdaptiveFrameRateModeController success = stableFiController();
        long probeStart = AdaptiveFrameRateModeController.HEADROOM_CONFIRMATION_NANOSECONDS
                + AdaptiveFrameRateModeController.BELOW_TARGET_CONFIRMATION_NANOSECONDS;
        update(success, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 60.0, 8, 3.0, 8, 0, 14.0, 0.50f, 0.50f, probeStart);
        update(success, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 60.0, 8, 3.0, 8, 0, 14.0, 0.50f, 0.50f,
                probeStart + AdaptiveFrameRateModeController.HEADROOM_CONFIRMATION_NANOSECONDS);
        require(success.phase() == AdaptiveFrameRateModeController.Phase.REAL_ONLY_PROBE,
                "confirmed headroom starts a bounded real-only probe");
        require(success.freezeResolution(), "probe must preserve the Spatial history extent");
        for (int frame = 1; frame <= AdaptiveFrameRateModeController.REAL_ONLY_PROBE_FRAMES; frame++) {
            update(success, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                    true, 60.0, 8, 3.0, 8, 0, 14.0, 0.50f, 0.50f,
                    probeStart + AdaptiveFrameRateModeController.HEADROOM_CONFIRMATION_NANOSECONDS + frame);
        }
        require(success.phase() == AdaptiveFrameRateModeController.Phase.STABLE_DRS,
                "successful bounded probe returns to native DRS");
        require(!success.frameInterpolationRequested(), "successful probe turns FI off");

        AdaptiveFrameRateModeController failure = stableFiController();
        update(failure, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 60.0, 8, 3.0, 8, 0, 14.0, 0.50f, 0.50f, probeStart);
        update(failure, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 60.0, 8, 3.0, 8, 0, 14.0, 0.50f, 0.50f,
                probeStart + AdaptiveFrameRateModeController.HEADROOM_CONFIRMATION_NANOSECONDS);
        require(failure.phase() == AdaptiveFrameRateModeController.Phase.REAL_ONLY_PROBE,
                "failed-probe fixture enters probe");
        for (int frame = 1; frame <= AdaptiveFrameRateModeController.REAL_ONLY_PROBE_FRAMES; frame++) {
            update(failure, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                    true, 55.0, 8, 9.0, 8, 0, 18.0, 0.50f, 0.50f,
                    probeStart + AdaptiveFrameRateModeController.HEADROOM_CONFIRMATION_NANOSECONDS + frame);
        }
        require(failure.phase() == AdaptiveFrameRateModeController.Phase.STABLE_FI,
                "unsuccessful native probe restores FI");

        long failedProbeAt = probeStart + AdaptiveFrameRateModeController.HEADROOM_CONFIRMATION_NANOSECONDS
                + AdaptiveFrameRateModeController.REAL_ONLY_PROBE_FRAMES;
        long retryAttempt = failedProbeAt + 5_000_000_000L;
        update(failure, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 60.0, 8, 3.0, 8, 0, 14.0, 0.50f, 0.50f, retryAttempt);
        update(failure, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 60.0, 8, 3.0, 8, 0, 14.0, 0.50f, 0.50f,
                failedProbeAt + AdaptiveFrameRateModeController.FAILED_PROBE_HOLDOFF_NANOSECONDS - 1);
        require(failure.phase() == AdaptiveFrameRateModeController.Phase.STABLE_FI,
                "failed probe holdoff must prevent an immediate retry");
        update(failure, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 60.0, 8, 3.0, 8, 0, 14.0, 0.50f, 0.50f,
                failedProbeAt + AdaptiveFrameRateModeController.FAILED_PROBE_HOLDOFF_NANOSECONDS + 1);
        require(failure.phase() == AdaptiveFrameRateModeController.Phase.REAL_ONLY_PROBE,
                "headroom already confirmed during holdoff permits retry once holdoff expires");
    }

    private static void testProfileSmokeResizeHoldsAppliedExtentThroughReprime() {
        AdaptiveFrameRateModeController controller = stableFiController();
        long resizeAt = 300_000_000L;
        require(controller.beginControlledScaleTransitionForSmoke(true, resizeAt),
                "guarded profile smoke can begin one controlled resize from active FI");
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.RESCALING
                        && !controller.frameInterpolationRequested() && controller.freezeResolution(),
                "controlled smoke resize pauses FI and holds the requested extent against DRS feedback");

        update(controller, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                false, 55.0, 8, 12.0, 8, 0, 18.0, 0.55f, 0.50f, resizeAt + 1L);
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.RESIZE_SETTLING
                        && controller.freezeResolution(),
                "applied test extent remains frozen while renderer generation is unstable");
        update(controller, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 55.0, 8, 12.0, 8, 0, 18.0, 0.55f, 0.50f,
                resizeAt + AdaptiveFrameRateModeController.DRS_SETTLE_NANOSECONDS + 10L);
        require(controller.phase() == AdaptiveFrameRateModeController.Phase.STABLE_FI
                        && controller.frameInterpolationRequested() && controller.freezeResolution(),
                "smoke FI resumes only after the distinct extent has re-primed");
    }

    private static void testUserLimitAtOrBelowTargetSuppressesStableFi() {
        AdaptiveFrameRateModeController controller = new AdaptiveFrameRateModeController();
        update(controller, FrameRateMode.STABLE_FPS, 120, 60, true, true,
                true, 45.0, 8, 9.0, 8, 0, 18.0, 0.50f, 0.50f, 0L);
        update(controller, FrameRateMode.STABLE_FPS, 120, 60, true, true,
                true, 45.0, 8, 9.0, 8, 0, 18.0, 0.50f, 0.50f,
                2 * AdaptiveFrameRateModeController.BELOW_TARGET_CONFIRMATION_NANOSECONDS);
        require(!controller.frameInterpolationRequested(),
                "user limit <=60 is intentional and must suppress automatic FI");
    }

    private static AdaptiveFrameRateModeController stableFiController() {
        AdaptiveFrameRateModeController controller = new AdaptiveFrameRateModeController();
        update(controller, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 55.0, 8, 9.0, 8, 0, 12.0, 0.50f, 0.50f, 0L);
        update(controller, FrameRateMode.STABLE_FPS, 120, 0, true, true,
                true, 55.0, 8, 9.0, 8, 0, 12.0, 0.50f, 0.50f,
                AdaptiveFrameRateModeController.BELOW_TARGET_CONFIRMATION_NANOSECONDS);
        require(controller.frameInterpolationRequested(), "fixture must reach stable FI");
        return controller;
    }

    private static void update(
            AdaptiveFrameRateModeController controller,
            FrameRateMode mode,
            int refreshHz,
            int userFrameLimit,
            boolean vsync,
            boolean fiSupported,
            boolean generationStable,
            double sourceFps,
            int cadenceSamples,
            double gpuMs,
            int gpuSamples,
            int gpuSampleAge,
            double cpuMs,
            float scale,
            float minimumScale,
            long nowNanos
    ) {
        controller.update(mode, refreshHz, userFrameLimit, vsync, fiSupported, generationStable,
                sourceFps, cadenceSamples, gpuMs, gpuSamples, gpuSampleAge, cpuMs,
                scale, minimumScale, Double.NaN, nowNanos);
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) throw new AssertionError(message);
    }
}
