package com.metallum.client.benchmark;

import com.metallum.client.renderer.interpolation.FrameInterpolationRuntimeStatus;
import com.metallum.client.metalfx.BenchmarkScalingMode;
import com.metallum.client.gi.live.GiLiveGpuResources;
import com.metallum.client.gi.semantic.GiSemanticValidity;
import com.metallum.client.gi.source.GiDirectSourceGpuResources;

import java.util.List;

public final class BenchmarkWindowContractTests {
    private BenchmarkWindowContractTests() {
    }

    public static void main(final String[] args) {
        BenchmarkReportWaitTests.main(args);
        countsSubmittedTerrainIndicesAcrossBatches();
        acceptsHiDpiLogicalWindowForExactBackingFramebuffer();
        rejectsWrongBackingFramebuffer();
        rejectsNonLiveLogicalWindow();
        retriesInactiveBenchmarkWindowFocusWithoutSpammingActiveRuns();
        closesNativeTimingAfterTheLastAdmittedSubmission();
        emitsFrozenEvidenceOnlyAfterRouteApply();
        waitsForInitialClientTerrainBeforeBuildingTheDenseCave();
        acceptsOnlyOneFrozenOffModeForG4();
        acceptsRequiredOnGlassGeneratedDelta();
        classifiesOnlyPreviouslyQualifiedAdvancedTelemetryGapsAsPending();
        rejectsInsufficientOrRegressingGeneratedCounter();
        derivesMonotonicFiTransportCounterDelta();
        acceptsHealthyFiTransportWithBoundedSnapshotSkew();
        rejectsMissingRealFramesAndUnboundedBackpressure();
        retainsLiveStabilityWindowBeforeRestoration();
        acceptsQuantizedProMotionCadenceByAggregateMean();
        rejectsSlowOrSparseFiCadenceAndLateTails();
        validatesOnlyRuntimeGateFallbackReasons();
        requiresStableG6OrbitGenerationAndLatencyEvidence();
        requiresIndependentG6MutationGenerationAndSampleEvidence();
        acceptsG6ClearWithoutRestoringRouteClock();
        requiresNewCurrentG6TerrainBindingAfterChunkReload();
        scopesG6TerrainQueueGateToBindingRecovery();
        validatesExactG6MatrixFinalCensus();
        keepsTeleportAllCascadeStabilizationSeparateFromTheNearSla();
        keepsNetherReturnFullFieldSerializationBounded();
        requiresSufficientG6MatrixRecoveryWindows();
        requiresSufficientG6MatrixScrollWindows();
        acceptsNearOnlyCoverageForRapidScrollAndTeleportOutHandoff();
        requiresExactGiVisualProbeScheduleAndSeparatedTransportPath();
        requiresSourceOffVisualProbeToRemainANonMutatingNegativeControl();
        requiresExactKnownG2CellsBeforeSourceOffReadiness();
        requiresVisualProbeBindingBaselineBeforeStationaryCaptures();
        requiresGiVisualProbeLifecycleStopsAfterArtifactValidation();
        requiresExactAndCausalGiVisualProbeDirectReceipt();
        requiresSampleableColoredGiVisualProbeFieldReceipt();
        boundsGiVisualProbeStaleFieldRetry();
        System.out.println("Benchmark window contract tests passed");
    }

    private static void countsSubmittedTerrainIndicesAcrossBatches() {
        var counter = new TerrainBatchVolume.Counter();
        try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
            var commands = org.lwjgl.vulkan.VkDrawIndexedIndirectCommand.calloc(2, stack);
            commands.get(0).indexCount(6).instanceCount(2);
            commands.get(1).indexCount(9).instanceCount(1);
            int stride = commands.get(0).sizeof();
            counter.record(commands.address(), 2 * stride);
            counter.record(commands.address(), stride);
            counter.endFrame();
            counter.endFrame();
            require(counter.batches == 2 && counter.draws == 3 && counter.indices == 33
                            && counter.frames == 2 && counter.minimum == 0 && counter.maximum == 33,
                    "Terrain census must count instances, repeated batches and cached frames");
        }
    }

    private static void acceptsHiDpiLogicalWindowForExactBackingFramebuffer() {
        require(BenchmarkDisplay.hasExactTargetFramebuffer(
                        3024, 1964, 3024, 1964, 1512, 982),
                "Retina logical points must not invalidate the exact backing framebuffer");
    }

    private static void rejectsWrongBackingFramebuffer() {
        require(!BenchmarkDisplay.hasExactTargetFramebuffer(
                        3022, 1964, 3024, 1964, 1512, 982),
                "wrong backing width must fail the benchmark contract");
    }

    private static void rejectsNonLiveLogicalWindow() {
        require(!BenchmarkDisplay.hasExactTargetFramebuffer(
                        3024, 1964, 3024, 1964, 0, 982),
                "zero-width logical window must fail the benchmark contract");
    }

    private static void retriesInactiveBenchmarkWindowFocusWithoutSpammingActiveRuns() {
        require(MetalFxBenchmarkController.shouldRequestBenchmarkWindowFocus(false, 0)
                        && MetalFxBenchmarkController.shouldRequestBenchmarkWindowFocus(false, 30)
                        && !MetalFxBenchmarkController.shouldRequestBenchmarkWindowFocus(false, 29),
                "an inactive benchmark window must receive bounded focus retries");
        require(!MetalFxBenchmarkController.shouldRequestBenchmarkWindowFocus(true, 0)
                        && !MetalFxBenchmarkController.shouldRequestBenchmarkWindowFocus(true, 30),
                "an already active benchmark window must not receive focus requests");
    }

    private static void closesNativeTimingAfterTheLastAdmittedSubmission() {
        require(MetalFxBenchmarkController.shouldCloseBenchmarkTiming(true, 1200, 1200),
                "an exact admitted source census must close native timing after submission");
        require(!MetalFxBenchmarkController.shouldCloseBenchmarkTiming(false, 1200, 1200)
                        && !MetalFxBenchmarkController.shouldCloseBenchmarkTiming(true, 1199, 1200)
                        && !MetalFxBenchmarkController.shouldCloseBenchmarkTiming(true, 1201, 1200)
                        && !MetalFxBenchmarkController.shouldCloseBenchmarkTiming(true, 0, 0),
                "start, incomplete, overrun and empty boundaries must not close MEASURE");
    }

    private static void emitsFrozenEvidenceOnlyAfterRouteApply() {
        require(!MetalFxBenchmarkController.shouldEmitServerTicksFrozenEvidence(false, false, true),
                "server freeze evidence must not precede ROUTE_APPLY");
        require(!MetalFxBenchmarkController.shouldEmitServerTicksFrozenEvidence(true, false, false),
                "server freeze evidence requires an observed frozen server");
        require(MetalFxBenchmarkController.shouldEmitServerTicksFrozenEvidence(true, false, true),
                "server freeze evidence must follow ROUTE_APPLY after server confirmation");
        require(!MetalFxBenchmarkController.shouldEmitServerTicksFrozenEvidence(true, true, true),
                "server freeze evidence must be emitted exactly once");
    }

    private static void waitsForInitialClientTerrainBeforeBuildingTheDenseCave() {
        require(!MetalFxBenchmarkController.denseCaveInitialTerrainReady(true, false)
                        && !MetalFxBenchmarkController.denseCaveInitialTerrainReady(true, true),
                "a visible level loading screen must defer dense cave preparation");
        require(!MetalFxBenchmarkController.denseCaveInitialTerrainReady(false, false),
                "the first Sodium terrain builds must finish before dense cave preparation");
        require(MetalFxBenchmarkController.denseCaveInitialTerrainReady(false, true),
                "a loaded client with finished terrain can prepare the dense cave");
    }

    private static void acceptsOnlyOneFrozenOffModeForG4() {
        require(MetalFxBenchmarkController.isFrozenG4Sequence(
                        List.of(BenchmarkScalingMode.OFF)),
                "one OFF segment must be the only frozen G4 sequence");
        require(!MetalFxBenchmarkController.isFrozenG4Sequence(List.of())
                        && !MetalFxBenchmarkController.isFrozenG4Sequence(List.of(
                        BenchmarkScalingMode.OFF, BenchmarkScalingMode.OFF))
                        && !MetalFxBenchmarkController.isFrozenG4Sequence(List.of(
                        BenchmarkScalingMode.QUALITY)),
                "G4 admitted a missing, changing, or scaled benchmark sequence");
    }

    private static void classifiesOnlyPreviouslyQualifiedAdvancedTelemetryGapsAsPending() {
        for (int mask = 0; mask < 256; mask++) {
            var reload = new BenchmarkLightingAdmission.Decision(
                    BenchmarkLightingAdmission.RequiredModel.ADVANCED,
                    "6", (mask & 1) != 0, "advanced", "vanilla",
                    (mask & 2) == 0, (mask & 4) == 0, (mask & 8) == 0,
                    (mask & 16) == 0 ? 4L : -1L, 7L, (mask & 32) == 0, "pending generation");
            require(MetalFxBenchmarkController.isG6ReloadHandoff(
                            reload, (mask & 64) == 0, (mask & 128) == 0) == (mask == 0),
                    "G6 reload must prove an admitted loading overlay and healthy previous frame");
            require(!BenchmarkLightingAdmission.isAdvancedFrameHealthRequalificationPending(reload, true),
                    "a reload transition must not qualify for normal timing");
        }
        BenchmarkLightingAdmission.Decision gap = new BenchmarkLightingAdmission.Decision(
                BenchmarkLightingAdmission.RequiredModel.ADVANCED,
                "5", false, "advanced", "advanced",
                false, false, false, -1L, 17L, true,
                "Advanced frame health was not observed"
        );
        require(BenchmarkLightingAdmission.isAdvancedFrameHealthRequalificationPending(gap, true),
                "previously qualified Advanced frame-health gap was not marked pending");
        require(!BenchmarkLightingAdmission.isAdvancedFrameHealthRequalificationPending(gap, false),
                "first-ever missing Advanced telemetry was treated as a recoverable gap");
        require(!BenchmarkLightingAdmission.isAdvancedFrameHealthRequalificationPending(
                        new BenchmarkLightingAdmission.Decision(
                                BenchmarkLightingAdmission.RequiredModel.ADVANCED,
                                "5", false, "advanced", "advanced",
                                false, false, false, 31L, 17L, true,
                                "Advanced frame health was not observed"), true),
                "a known generation with missing health was treated as a generation transition");
        require(!BenchmarkLightingAdmission.isAdvancedFrameHealthRequalificationPending(
                        new BenchmarkLightingAdmission.Decision(
                                BenchmarkLightingAdmission.RequiredModel.ADVANCED,
                                "5", false, "advanced", "advanced",
                                false, false, false, -1L, 17L, false,
                                "native admission failed"), true),
                "a native admission blocker was masked as a telemetry gap");
        require(!BenchmarkLightingAdmission.isAdvancedFrameHealthRequalificationPending(
                        new BenchmarkLightingAdmission.Decision(
                                BenchmarkLightingAdmission.RequiredModel.ADVANCED,
                                "5", false, "vanilla", "advanced",
                                false, false, false, -1L, 17L, true,
                                "Advanced frame health was not observed"), true),
                "a request mismatch was masked as a telemetry gap");
    }

    private static void acceptsRequiredOnGlassGeneratedDelta() {
        require(FrameInterpolationAcceptance.hasMinimumGeneratedPresentations(41L, 52L, 11L),
                "exact on-glass generated delta must satisfy the FI minimum");
    }

    private static void rejectsInsufficientOrRegressingGeneratedCounter() {
        require(!FrameInterpolationAcceptance.hasMinimumGeneratedPresentations(41L, 51L, 11L),
                "insufficient generated delta must fail FI validation");
        require(!FrameInterpolationAcceptance.hasMinimumGeneratedPresentations(52L, 41L, 1L),
                "a regressing generated counter must fail FI validation");
    }

    private static void derivesMonotonicFiTransportCounterDelta() {
        require(FrameInterpolationAcceptance.frameInterpolationTransportCounterDelta(17L, 29L) == 12L,
                "FI transport diagnostics must report the measurement-boundary delta");
        require(FrameInterpolationAcceptance.frameInterpolationTransportCounterDelta(29L, 17L) == -1L,
                "a regressing process-lifetime FI transport counter must remain visible");
    }

    private static void acceptsHealthyFiTransportWithBoundedSnapshotSkew() {
        require(FrameInterpolationAcceptance.hasHealthyFrameInterpolationTransport(
                        240L, 241L, 298L, 0L, 300L, 0L, 0L, 0L, 240L, 300L, 2L),
                "two in-flight callbacks may straddle the benchmark counter snapshots");
        require(FrameInterpolationAcceptance.hasHealthyFrameInterpolationTransport(
                        200L, 202L, 248L, 0L, 250L, 0L, 0L, 0L, 200L, 250L, 2L),
                "generated presentations at the declared callback-skew bound must be accepted");
        require(!FrameInterpolationAcceptance.hasHealthyFrameInterpolationTransport(
                        200L, 204L, 248L, 0L, 250L, 0L, 0L, 0L, 200L, 250L, 2L),
                "generated presentations beyond the declared callback-skew bound must fail");
        require(FrameInterpolationAcceptance.hasHealthyFrameInterpolationTransport(
                        290L, 250L, 280L, 20L, 300L, 0L, 10L, 0L, 240L, 300L, 2L),
                "priming and precompletion encodes do not invalidate useful displayed output, and isolated queue pressure is bounded");
        require(FrameInterpolationAcceptance.hasHealthyFrameInterpolationTransport(
                        927L, 844L, 844L, 356L, 1_045L, 0L, 8L, 0L, 12L, 1_200L, 900L, 2L),
                "a cap-sequence diagnostic excludes the measured below-floor phase from the generated-output denominator");
        require(!FrameInterpolationAcceptance.hasHealthyFrameInterpolationTransport(
                        927L, 844L, 844L, 356L, 1_045L, 0L, 8L, 0L, 12L, 1_200L, 1_200L, 2L),
                "single-cap validation retains its full measured-frame generated-output floor");
    }

    private static void rejectsMissingRealFramesAndUnboundedBackpressure() {
        require(!FrameInterpolationAcceptance.hasHealthyFrameInterpolationTransport(
                        250L, 250L, 250L, 0L, 300L, 0L, 0L, 0L, 240L, 300L, 2L),
                "generated output must not hide missing mandatory real presentations");
        require(!FrameInterpolationAcceptance.hasHealthyFrameInterpolationTransport(
                        250L, 250L, 300L, 0L, 300L, 0L, 16L, 0L, 240L, 300L, 2L),
                "sustained backpressure above five percent must fail FI validation");
        require(!FrameInterpolationAcceptance.hasHealthyFrameInterpolationTransport(
                        -1L, 250L, 300L, 0L, 300L, 0L, 0L, 0L, 240L, 300L, 2L),
                "regressing transport counters must fail the FI contract");
        require(!FrameInterpolationAcceptance.hasHealthyFrameInterpolationTransport(
                        300L, 237L, 298L, 0L, 300L, 0L, 0L, 0L, 100L, 300L, 2L),
                "accepted encodes cannot substitute for the minimum measured generated output");
        require(!FrameInterpolationAcceptance.hasHealthyFrameInterpolationTransport(
                        240L, 240L, 298L, 0L, 300L, 1L, 0L, 0L, 240L, 300L, 2L),
                "a late generated drop must fail the stable FI profile");
        require(!FrameInterpolationAcceptance.hasHealthyFrameInterpolationTransport(
                        240L, 240L, 298L, 0L, 300L, 0L, 0L, 1L, 240L, 300L, 2L),
                "an on-glass order regression must fail the FI transport contract");
        require(!FrameInterpolationAcceptance.hasHealthyFrameInterpolationTransport(
                        240L, 240L, 298L, 0L, 303L, 0L, 0L, 0L, 240L, 300L, 2L),
                "unexpected source-attempt count drift must fail the measured window");
        require(!FrameInterpolationAcceptance.hasHealthyFrameInterpolationTransport(
                        927L, 717L, 844L, 356L, 1_045L, 0L, 8L, 0L, 12L, 1_200L, 900L, 2L),
                "cap-sequence diagnostics still enforce the generated-output floor for eligible phases");
    }

    private static void retainsLiveStabilityWindowBeforeRestoration() {
        require(NightStabilityWorkload.restorationFrame(600) == 120,
                "a 600-frame measurement must leave enough live time for server ticks");
        require(NightStabilityWorkload.restorationFrame(1_200) == 600,
                "long measurements retain their final 600-frame restoration window");
        require(NightStabilityWorkload.restorationFrame(300) == 120,
                "short measurements still provide a meaningful live-simulation interval");
        require(NightStabilityWorkload.restorationFrame(1) == 0,
                "a one-frame measurement cannot schedule restoration beyond its end");
    }

    private static void acceptsQuantizedProMotionCadenceByAggregateMean() {
        require(FrameInterpolationAcceptance.shouldFailFrameInterpolationCadence(false, false),
                "ordinary FI validation must keep rejecting an unhealthy cadence");
        require(!FrameInterpolationAcceptance.shouldFailFrameInterpolationCadence(false, true),
                "explicit non-attested visual capture must report cadence without aborting its screenshot");
        require(!FrameInterpolationAcceptance.shouldFailFrameInterpolationCadence(true, true),
                "healthy cadence remains accepted in visual-only mode");
        require(FrameInterpolationAcceptance.hasHealthyFrameInterpolationCadence(
                        240L,
                        480L,
                        6_000_000_000L,
                        6_000_000_000L,
                        500_000_000L,
                        238L,
                        24L,
                        7L,
                        240L,
                        2L),
                "legal alternating ProMotion steps must pass by their aggregate mean");
        require(FrameInterpolationAcceptance.hasPreferredFrameInterpolationMinorLateTail(
                        480L, 24L, 2L),
                "the preferred p95 minor-late target must accept its exact boundary");
    }

    private static void rejectsSlowOrSparseFiCadenceAndLateTails() {
        require(!FrameInterpolationAcceptance.hasHealthyFrameInterpolationCadence(
                        240L, 480L, 6_720_000_000L, 6_000_000_000L, 500_000_000L,
                        238L, 0L, 0L, 240L, 2L),
                "a sustained 14-ms stream must fail an 80-Hz aggregate cadence budget");
        require(!FrameInterpolationAcceptance.hasHealthyFrameInterpolationCadence(
                        240L, 479L, 5_987_500_000L, 5_987_500_000L, 498_958_333L,
                        238L, 0L, 0L, 240L, 2L),
                "insufficient stable on-glass interval coverage must fail");
        require(FrameInterpolationAcceptance.hasHealthyFrameInterpolationCadence(
                        240L, 480L, 6_000_000_000L, 6_000_000_000L, 500_000_000L,
                        238L, 27L, 0L, 240L, 2L),
                "a missed preferred p95 target must not masquerade as transport failure");
        require(!FrameInterpolationAcceptance.hasPreferredFrameInterpolationMinorLateTail(
                        480L, 27L, 2L),
                "more than the preferred p95 minor-late budget must remain visible as a warning");
        require(!FrameInterpolationAcceptance.hasHealthyFrameInterpolationCadence(
                        240L, 480L, 6_000_000_000L, 6_000_000_000L, 500_000_000L,
                        238L, 0L, 8L, 240L, 2L),
                "more than the p99 severe-late budget must fail");
    }

    private static void validatesOnlyRuntimeGateFallbackReasons() {
        require(FrameInterpolationMeasurement.isFrameInterpolationRuntimeFallbackReason(
                        FrameInterpolationRuntimeStatus.Reason.ON_GLASS_CADENCE
                ) && FrameInterpolationMeasurement.isFrameInterpolationRuntimeFallbackReason(
                        FrameInterpolationRuntimeStatus.Reason.ON_GLASS_TIMESTAMP
                ) && FrameInterpolationMeasurement.isFrameInterpolationRuntimeFallbackReason(
                        FrameInterpolationRuntimeStatus.Reason.WARMUP_TIMEOUT
                ),
                "FI runtime gate reasons did not admit safe-fallback validation");
        require(!FrameInterpolationMeasurement.isFrameInterpolationRuntimeFallbackReason(
                        FrameInterpolationRuntimeStatus.Reason.NATIVE_FACTORY_UNAVAILABLE
                ) && !FrameInterpolationMeasurement.isFrameInterpolationRuntimeFallbackReason(
                        FrameInterpolationRuntimeStatus.Reason.COORDINATOR_NOT_INSTALLED
                ),
                "unsupported or uninstalled FI was mislabeled as a runtime safe fallback");
    }

    private static void requiresIndependentG6MutationGenerationAndSampleEvidence() {
        require(MetalFxBenchmarkController.g6MatrixMutationRecovered(41L, 42L, 7L, 8L),
                "one new field generation and one class sample must close a G6 mutation");
        require(!MetalFxBenchmarkController.g6MatrixMutationRecovered(41L, 41L, 7L, 8L),
                "a prior mutation's generation must not close the next G6 mutation");
        require(!MetalFxBenchmarkController.g6MatrixMutationRecovered(41L, 42L, 7L, 7L),
                "a generation advance without the expected latency sample must fail");
        require(!MetalFxBenchmarkController.g6MatrixMutationRecovered(41L, 43L, 7L, 9L),
                "coalesced or unrelated extra samples must not qualify one matrix mutation");
        require(MetalFxBenchmarkController.g6MatrixLocalEnvironmentStable(41, 41, 3, 3)
                        && MetalFxBenchmarkController.g6MatrixLocalEnvironmentStable(41, 42, 3, 3),
                "local sources must survive clock changes without rebuilding the field");
        require(!MetalFxBenchmarkController.g6MatrixLocalEnvironmentStable(41, 40, 3, 3)
                        && !MetalFxBenchmarkController.g6MatrixLocalEnvironmentStable(41, 42, 3, 4)
                        && !MetalFxBenchmarkController.g6MatrixLocalEnvironmentStable(41, 41, -1, -1)
                        && !MetalFxBenchmarkController.g6MatrixLocalEnvironmentStable(0, 41, 3, 3),
                "stale fields, missing receipts and unrelated resets must fail the local matrix");
    }

    private static void requiresStableG6OrbitGenerationAndLatencyEvidence() {
        require(MetalFxBenchmarkController.g6MatrixOrbitStable(
                        41L, 41L, 2L, 2L, 3L, 3L, 4L, 4L, 5L, 5L),
                "camera-only orbit must preserve field generation and every latency class");
        require(!MetalFxBenchmarkController.g6MatrixOrbitStable(
                        41L, 42L, 2L, 2L, 3L, 3L, 4L, 4L, 5L, 5L),
                "an orbit-triggered field rebuild must fail the stationary-source control");
        require(!MetalFxBenchmarkController.g6MatrixOrbitStable(
                        41L, 41L, 2L, 2L, 3L, 3L, 4L, 5L, 5L, 5L),
                "an orbit-triggered latency sample must fail the stationary-source control");
    }

    private static void acceptsG6ClearWithoutRestoringRouteClock() {
        require(MetalFxBenchmarkController.g6MatrixClearVisible(true, 0.0F),
                "CLEAR must become visible after its single weather mutation");
        require(!MetalFxBenchmarkController.g6MatrixClearVisible(false, 0.0F)
                        && !MetalFxBenchmarkController.g6MatrixClearVisible(true, 0.25F),
                "CLEAR must still reject another dimension or incomplete weather clearing");
    }

    private static void requiresNewCurrentG6TerrainBindingAfterChunkReload() {
        require(MetalFxBenchmarkController.g6MatrixTerrainReloadRecovered(
                        100L, 3L, 101L, 3L, 3L, 1, true, true, true),
                "F3+A must observe a newer exact current terrain bind on the same device");
        require(!MetalFxBenchmarkController.g6MatrixTerrainReloadRecovered(
                        100L, 3L, 100L, 3L, 3L, 1, true, true, true),
                "a pre-F3+A terrain receipt must not qualify the reload");
        require(!MetalFxBenchmarkController.g6MatrixTerrainReloadRecovered(
                        100L, 3L, 101L, 4L, 4L, 1, true, true, true),
                "F3+A must not silently cross a device generation");
        require(!MetalFxBenchmarkController.g6MatrixTerrainReloadRecovered(
                        100L, 3L, 101L, 3L, 3L, 0, true, true, true),
                "a fallback terrain bind must fail the F3+A receipt");
    }

    private static void scopesG6TerrainQueueGateToBindingRecovery() {
        require(MetalFxBenchmarkController.g6MatrixTerrainQueueGateSatisfied(false, false),
                "field/dimension recovery must not wait on an unrelated terrain queue");
        require(MetalFxBenchmarkController.g6MatrixTerrainQueueGateSatisfied(true, true)
                        && !MetalFxBenchmarkController.g6MatrixTerrainQueueGateSatisfied(
                        true, false),
                "terrain reload recovery must still require a drained terrain queue");
    }

    private static void validatesExactG6MatrixFinalCensus() {
        MetalFxBenchmarkController.G6MatrixFinalCensus clean = g6FinalCensus(
                0L, 100L, true, 24_000_000L, 1L, true);
        require(clean.queueConverged() && clean.accountingStable()
                        && clean.latencyCensusComplete() && clean.passed(),
                "an exact drained/stable/all-SLA final census must pass");
        require(!g6FinalCensus(1L, 100L, true, 24_000_000L, 1L, true).passed()
                        && !g6FinalCensus(
                        0L, 99L, true, 24_000_000L, 1L, true).passed()
                        && !g6FinalCensus(
                        0L, 100L, true, 24_000_001L, 1L, true).passed()
                        && !g6FinalCensus(
                        0L, 100L, true, 24_000_000L, 0L, true).passed()
                        && !g6FinalCensus(
                        0L, 100L, true, 24_000_000L, 1L, false).passed(),
                "pending/misalgebra/accounting/sample/SLA failures must remain fail-closed");
    }

    private static MetalFxBenchmarkController.G6MatrixFinalCensus g6FinalCensus(
            final long queuePending,
            final long queueQueued,
            final boolean queueAlgebra,
            final long accountedCurrent,
            final long fullResetSamples,
            final boolean fullResetSla
    ) {
        return new MetalFxBenchmarkController.G6MatrixFinalCensus(
                queuePending, 0L, queueQueued, 90L, 10L, queueAlgebra,
                accountedCurrent, 24_000_000L, 24_000_000L,
                1L, 1L, 2L, true,
                2L, 2L, 3L, true,
                3L, 8L, 12L, true,
                fullResetSamples, 20L, 30L, fullResetSla
        );
    }

    private static void requiresSufficientG6MatrixRecoveryWindows() {
        require(g6RecoveryWindows(
                        490, 760, 1030, 1230, 1430, 1630, 1830,
                        2170, 2430, 2620, 3090),
                "the canonical G6 matrix must satisfy every recovery window floor");
        require(!g6RecoveryWindows(
                        490, 759, 1030, 1230, 1430, 1630, 1830,
                        2170, 2430, 2620, 3090)
                        && !g6RecoveryWindows(
                        490, 760, 1029, 1230, 1430, 1630, 1830,
                        2170, 2430, 2620, 3090),
                "both reload recovery windows must preserve the 270-frame floor");
        require(!g6RecoveryWindows(
                        490, 760, 1030, 1229, 1430, 1630, 1830,
                        2170, 2430, 2620, 3090)
                        && !g6RecoveryWindows(
                        490, 760, 1030, 1230, 1429, 1630, 1830,
                        2170, 2430, 2620, 3090)
                        && !g6RecoveryWindows(
                        490, 760, 1030, 1230, 1430, 1629, 1830,
                        2170, 2430, 2620, 3090)
                        && !g6RecoveryWindows(
                        490, 760, 1030, 1230, 1430, 1630, 1829,
                        2170, 2430, 2620, 3090),
                "static and clear-to-stream recovery windows must preserve 200 frames");
        require(!g6RecoveryWindows(
                        490, 760, 1030, 1230, 1430, 1630, 1830,
                        2170, 2429, 2620, 3090)
                        && !g6RecoveryWindows(
                        490, 760, 1030, 1230, 1430, 1630, 1830,
                        2170, 2430, 2619, 3090)
                        && !g6RecoveryWindows(
                        490, 760, 1030, 1230, 1430, 1630, 1830,
                        2170, 2430, 2620, 3089)
                        && !g6RecoveryWindows(
                        490, 760, 1030, 1230, 1430, 1630, 1830,
                        2170, 2430, 2620, 3131),
                "teleport/reset handoff must preserve 260/190 frames and dimension windows 470");
    }

    private static void requiresSufficientG6MatrixScrollWindows() {
        require(MetalFxBenchmarkController.g6MatrixScrollWindowsSufficient(
                        1830, 40, 8, 2170),
                "canonical rapid scroll must preserve near-step and final convergence windows");
        require(!MetalFxBenchmarkController.g6MatrixScrollWindowsSufficient(
                        1830, 39, 8, 2170)
                        && !MetalFxBenchmarkController.g6MatrixScrollWindowsSufficient(
                        1830, 61, 8, 2340)
                        && !MetalFxBenchmarkController.g6MatrixScrollWindowsSufficient(
                        1830, 40, 8, 2169)
                        && !MetalFxBenchmarkController.g6MatrixScrollWindowsSufficient(
                        1830, 40, 7, 2170),
                "rapid scroll accepted an unsafe cadence, tail, or topology");
    }

    private static void keepsTeleportAllCascadeStabilizationSeparateFromTheNearSla() {
        int teleport = MetalFxBenchmarkController
                .g6MatrixAllCascadeStabilizationTimeoutFrames(true, false);
        int dimension = MetalFxBenchmarkController
                .g6MatrixAllCascadeStabilizationTimeoutFrames(false, true);
        int regular = MetalFxBenchmarkController
                .g6MatrixAllCascadeStabilizationTimeoutFrames(false, false);
        require(teleport == 260 && dimension == 470 && regular == 180,
                "reset actions lost their harness-only all-cascade stabilization budgets");
    }

    private static void keepsNetherReturnFullFieldSerializationBounded() {
        require(!MetalFxBenchmarkController.g6MatrixPreActionCleanWaitExpired(3090, 3090)
                        && !MetalFxBenchmarkController.g6MatrixPreActionCleanWaitExpired(3154, 3090)
                        && MetalFxBenchmarkController.g6MatrixPreActionCleanWaitExpired(3155, 3090),
                "NETHER_RETURN full-field serialization lost its inclusive 64-frame bound");
    }

    private static void acceptsNearOnlyCoverageForRapidScrollAndTeleportOutHandoff() {
        require(MetalFxBenchmarkController.g6MatrixRecoveryCoverageReady(1, true, true)
                        && MetalFxBenchmarkController.g6MatrixRecoveryCoverageReady(3, true, true)
                        && !MetalFxBenchmarkController.g6MatrixRecoveryCoverageReady(2, false, true),
                "rapid scroll and TELEPORT_OUT handoff did not require exact near coverage");
        require(MetalFxBenchmarkController.g6MatrixRecoveryCoverageReady(7, false, false)
                        && !MetalFxBenchmarkController.g6MatrixRecoveryCoverageReady(7, true, false)
                        && !MetalFxBenchmarkController.g6MatrixRecoveryCoverageReady(1, false, false),
                "TELEPORT_RETURN or dimension recovery accepted a partial or in-flight field");
    }

    private static void requiresExactGiVisualProbeScheduleAndSeparatedTransportPath() {
        require(MetalFxBenchmarkController.visualProbeScheduleIsExact(
                        300, 570, 810, 620, 770,
                        0.08D, 2.0F, 1.0F, 120, new int[] {570, 600, 660, 720}),
                "GI visual probe must hold the first two captures stationary and then capture motion");
        require(!MetalFxBenchmarkController.visualProbeScheduleIsExact(
                        300, 570, 810, 620, 771,
                        0.08D, 2.0F, 1.0F, 120, new int[] {570, 600, 660, 720}),
                "GI visual probe accepted a changed movement interval");
        require(!MetalFxBenchmarkController.visualProbeScheduleIsExact(
                        300, 570, 810, 620, 770,
                        0.0D, 2.0F, 1.0F, 120, new int[] {570, 600, 660, 720}),
                "GI visual probe accepted a motion schedule without translation");
        require(MetalFxBenchmarkController.visualProbeOneBouncePathIsSeparated()
                        && MetalFxBenchmarkController.visualProbeTransportRayIsExact(),
                "GI visual probe must prove an occluded direct path and a lattice-valid bounce");
        require(!MetalFxBenchmarkController.visualProbeDirectDdaPathClear(
                        82, 77, -110, 80, 75, -112)
                        && MetalFxBenchmarkController.visualProbeDirectDdaPathClear(
                        84, 77, -110, 80, 75, -112)
                        && MetalFxBenchmarkController.visualProbeSupercoverPathClear(
                        82, 77, -110, 84, 77, -110)
                        && MetalFxBenchmarkController.visualProbeLegacyDiagonalPathIsBlocked(),
                "GI visual probe must use the exact k=2 receiver shadow, direct path, and open transport cell");
        require(!MetalFxBenchmarkController.visualProbeReadinessDeadlineExpired(560, 300)
                        && MetalFxBenchmarkController.visualProbeReadinessDeadlineExpired(561, 300),
                "GI visual probe readiness barrier must close before the first absolute capture");
        int scheduledMotionFrames = 0;
        for (int frame = 620; frame < 780; frame++) {
            boolean scheduled = MetalFxBenchmarkController.visualProbeVideoFrameIsScheduled(
                    frame, 620, 780, 4
            );
            if (scheduled) scheduledMotionFrames++;
            require(scheduled == (frame >= 620 && frame < 780 && (frame - 620) % 4 == 0),
                    "GI motion preview changed its fixed no-alias four-frame cadence");
        }
        require(scheduledMotionFrames == 40
                        && !MetalFxBenchmarkController.visualProbeVideoFrameIsScheduled(780, 620, 780, 4)
                        && !MetalFxBenchmarkController.visualProbeVideoFrameIsScheduled(620, 780, 620, 4),
                "GI motion preview must have exactly 40 scheduled frames in its half-open interval");
    }

    private static void requiresGiVisualProbeLifecycleStopsAfterArtifactValidation() {
        require(MetalFxBenchmarkController.visualImageProbeLifecycleComplete(true, true),
                "validated raw image artifacts must stop lifecycle reinitialization after probe close");
        require(!MetalFxBenchmarkController.visualImageProbeLifecycleComplete(true, false),
                "an enabled image probe must remain active until artifacts are validated");
        require(MetalFxBenchmarkController.visualImageProbeLifecycleComplete(false, false),
                "disabled image probing must not require lifecycle allocation");
    }

    private static void requiresVisualProbeBindingBaselineBeforeStationaryCaptures() {
        require(MetalFxBenchmarkController.visualProbeBindingCountersPass(
                        2, 10, 2, 11, 13, true),
                "stationary and motion captures must advance field bindings without zero bindings");
        require(!MetalFxBenchmarkController.visualProbeBindingCountersPass(
                        2, 10, 3, 11, 14, true),
                "visual capture accepted a zero binding after the readiness baseline");
        require(!MetalFxBenchmarkController.visualProbeBindingCountersPass(
                        2, 10, 2, 10, 12, true),
                "visual capture accepted without a field binding advance");
        require(!MetalFxBenchmarkController.visualProbeBindingCountersPass(
                        2, 10, 2, 11, 12, true),
                "visual capture accepted inconsistent terrain binding counters");
        require(!MetalFxBenchmarkController.visualProbeBindingCountersPass(
                        2, 10, 2, 11, 13, false),
                "visual capture accepted an unusable or stale latest field binding");
    }

    private static void requiresSourceOffVisualProbeToRemainANonMutatingNegativeControl() {
        require(MetalFxBenchmarkController.visualProbeAirNegativeControl(true, false),
                "GI source-off visual arm must select its AIR/no-mutation completion path");
        require(!MetalFxBenchmarkController.visualProbeAirNegativeControl(true, true),
                "GI positive visual arm must retain the real torch mutation and rebuild telemetry");
        require(!MetalFxBenchmarkController.visualProbeAirNegativeControl(false, false)
                        && !MetalFxBenchmarkController.visualProbeAirNegativeControl(false, true),
                "ordinary routes and G6 matrix routes must not inherit the visual source-off bypass");
    }

    private static void requiresExactKnownG2CellsBeforeSourceOffReadiness() {
        require(MetalFxBenchmarkController.visualProbeSemanticCellsKnown(
                        1, GiSemanticValidity.KNOWN_CONTENT,
                        2, GiSemanticValidity.KNOWN_CONTENT,
                        3, GiSemanticValidity.KNOWN_CONTENT,
                        4, GiSemanticValidity.KNOWN_EMPTY,
                        5, GiSemanticValidity.KNOWN_CONTENT),
                "source-off readiness must accept exact known rig cells, including the known-empty receiver gap");
        require(!MetalFxBenchmarkController.visualProbeSemanticCellsKnown(
                        1, GiSemanticValidity.KNOWN_CONTENT,
                        2, GiSemanticValidity.UNKNOWN,
                        3, GiSemanticValidity.KNOWN_CONTENT,
                        4, GiSemanticValidity.KNOWN_EMPTY,
                        5, GiSemanticValidity.KNOWN_CONTENT),
                "source-off readiness must wait when any exact rig cell is still unknown");
        require(!MetalFxBenchmarkController.visualProbeSemanticCellsKnown(
                        -1, GiSemanticValidity.KNOWN_CONTENT,
                        2, GiSemanticValidity.KNOWN_CONTENT,
                        3, GiSemanticValidity.KNOWN_CONTENT,
                        4, GiSemanticValidity.KNOWN_EMPTY,
                        5, GiSemanticValidity.KNOWN_CONTENT),
                "source-off readiness must reject a rig cell outside near-cascade coverage");
    }

    private static void requiresSampleableColoredGiVisualProbeFieldReceipt() {
        GiLiveGpuResources.DebugProbeSample[] samples = {
                debugProbeSample(0, 82, 76, -110, 0.2F, 0.16F, 0.12F),
                debugProbeSample(0, 82, 77, -110, 0.3F, 0.012F, 0.001F),
                debugProbeSample(0, 82, 78, -110, 0.1F, 0.08F, 0.05F),
                debugProbeSample(0, 84, 77, -110, 0.4F, 0.05F, 0.01F),
                debugProbeSample(0, 81, 76, -111, 0.0F, 0.0F, 0.0F),
                debugProbeSample(1, 82, 77, -110, 0.01F, 0.01F, 0.01F),
                debugProbeSample(2, 82, 77, -110, 0.01F, 0.01F, 0.01F),
        };
        GiLiveGpuResources.DebugProbeCapture capture = new GiLiveGpuResources.DebugProbeCapture(
                1L, 1L, 1L, 1L, 1L, 1L, 1L, 1L, 0L,
                new int[9], 7, 7, 0x7F, samples
        );
        require(MetalFxBenchmarkController.visualProbeGpuFieldProbePasses(capture),
                "GI visual GPU field receipt must accept a raw red bounce at its white receiver");
        require(MetalFxBenchmarkController.visualProbeExpectedBounceColorMatches(
                        samples[1], 0.80F, 0.12F, 0.06F, 1.0F, 0.26F, 0.035F, 0.24F),
                "GI field color must follow measured reflector albedo multiplied by incident direct light");
        GiLiveGpuResources.DebugProbeSample wrongHue = debugProbeSample(
                0, 82, 77, -110, 0.10F, 0.20F, 0.30F
        );
        require(!MetalFxBenchmarkController.visualProbeExpectedBounceColorMatches(
                        wrongHue, 0.80F, 0.12F, 0.06F, 1.0F, 0.26F, 0.035F, 0.24F),
                "GI field color accepted a hue unrelated to measured rho times incident irradiance");
        samples[0] = debugProbeSample(0, 82, 76, -110, 0.0F, 0.0F, 0.0F);
        samples[2] = debugProbeSample(0, 82, 78, -110, 0.0F, 0.0F, 0.0F);
        samples[3] = debugProbeSample(0, 84, 77, -110, 0.0F, 0.0F, 0.0F);
        GiLiveGpuResources.DebugProbeCapture exactReceiverCapture = new GiLiveGpuResources.DebugProbeCapture(
                1L, 1L, 1L, 1L, 1L, 1L, 1L, 1L, 0L,
                new int[9], 7, 7, 0x7F, samples
        );
        require(MetalFxBenchmarkController.visualProbeGpuFieldProbePasses(exactReceiverCapture),
                "GI visual GPU field receipt rejected the exact receiver for adjacent or source controls");
        samples[1] = debugProbeSample(0, 82, 77, -110, 0.04F, 0.05F, 0.01F);
        GiLiveGpuResources.DebugProbeCapture nonRedCapture = new GiLiveGpuResources.DebugProbeCapture(
                1L, 1L, 1L, 1L, 1L, 1L, 1L, 1L, 0L,
                new int[9], 7, 7, 0x7F, samples
        );
        require(!MetalFxBenchmarkController.visualProbeGpuFieldProbePasses(nonRedCapture),
                "GI visual GPU field receipt accepted a white receiver without raw red dominance");

        samples[1] = debugProbeSample(0, 82, 77, -110, 0.30F, 0.11F, 0.003F);
        GiLiveGpuResources.DebugProbeCapture greenCapture = new GiLiveGpuResources.DebugProbeCapture(
                1L, 1L, 1L, 1L, 1L, 1L, 1L, 1L, 0L,
                new int[9], 7, 7, 0x7F, samples
        );
        require(MetalFxBenchmarkController.visualProbeGpuFieldProbePasses(greenCapture, "green", true),
                "green reflector did not match rho times the warm direct irradiance");
        samples[1] = debugProbeSample(0, 82, 77, -110, 0.007F, 0.0018F, 0.00012F);
        GiLiveGpuResources.DebugProbeCapture blackCapture = new GiLiveGpuResources.DebugProbeCapture(
                1L, 1L, 1L, 1L, 1L, 1L, 1L, 1L, 0L,
                new int[9], 7, 7, 0x7F, samples
        );
        require(MetalFxBenchmarkController.visualProbeGpuFieldProbePasses(blackCapture, "black", true),
                "black reflector must accept finite low-energy field data without requiring exact zero");
        for (int index = 0; index < samples.length; index++) {
            int cascade = index < 5 ? 0 : index - 4;
            int x = index == 3 ? 84 : index == 4 ? 81 : 82;
            int y = index == 0 ? 76 : index == 2 ? 78 : index == 4 ? 76 : 77;
            int z = index == 4 ? -111 : -110;
            samples[index] = debugProbeSample(cascade, x, y, z, 0.0F, 0.0F, 0.0F);
        }
        GiLiveGpuResources.DebugProbeCapture sourceOffCapture = new GiLiveGpuResources.DebugProbeCapture(
                1L, 1L, 1L, 1L, 1L, 1L, 1L, 1L, 0L,
                new int[9], 7, 7, 0x7F, samples
        );
        require(MetalFxBenchmarkController.visualProbeGpuFieldProbePasses(sourceOffCapture, "red", false),
                "source-off visual probe must require exact zero across every sampled SH channel");
    }

    private static void requiresExactAndCausalGiVisualProbeDirectReceipt() {
        GiDirectSourceGpuResources.DebugProbeSample[] samples = {
                directProbeSample(82, 77, -110, 0.0F, 0.0F, 0.0F,
                        GiDirectSourceGpuResources.GEOMETRY_CONTENT),
                directProbeSample(84, 77, -110, 0.6F, 0.1F, 0.02F,
                        GiDirectSourceGpuResources.GEOMETRY_CONTENT),
                directProbeSample(81, 76, -111, 0.0F, 0.0F, 0.0F,
                        GiDirectSourceGpuResources.GEOMETRY_CONTENT),
                directProbeSample(83, 77, -110, 0.0F, 0.0F, 0.0F,
                        GiDirectSourceGpuResources.GEOMETRY_EMPTY),
                directProbeSample(80, 75, -112, 0.0F, 0.0F, 0.0F,
                        GiDirectSourceGpuResources.GEOMETRY_CONTENT),
                directProbeSample(82, 76, -110, 0.0F, 0.0F, 0.0F,
                        GiDirectSourceGpuResources.GEOMETRY_CONTENT),
                directProbeSample(82, 78, -110, 0.0F, 0.0F, 0.0F,
                        GiDirectSourceGpuResources.GEOMETRY_CONTENT)
        };
        GiDirectSourceGpuResources.DebugProbeCapture capture = new GiDirectSourceGpuResources.DebugProbeCapture(
                1L, 1L, 1L, 1L, 1L, 1L, new int[] {0, 0, 0}, 0x7F, samples
        );
        require(MetalFxBenchmarkController.visualProbeGpuDirectProbePasses(capture),
                "G3 direct receipt must accept known EMPTY and causal red source evidence");

        GiDirectSourceGpuResources.DebugProbeSample[] sourceOffSamples = samples.clone();
        sourceOffSamples[1] = directProbeSample(84, 77, -110, 0.0F, 0.0F, 0.0F,
                GiDirectSourceGpuResources.GEOMETRY_CONTENT);
        GiDirectSourceGpuResources.DebugProbeCapture sourceOffCapture = new GiDirectSourceGpuResources.DebugProbeCapture(
                1L, 1L, 1L, 1L, 1L, 1L, new int[] {0, 0, 0}, 0x7F, sourceOffSamples
        );
        require(MetalFxBenchmarkController.visualProbeGpuDirectProbePasses(sourceOffCapture, false),
                "source-off G3 receipt must prove zero direct radiance at every sample");

        samples[3] = directProbeSample(83, 77, -110, 0.0F, 0.0F, 0.0F,
                GiDirectSourceGpuResources.GEOMETRY_UNKNOWN);
        require(!MetalFxBenchmarkController.visualProbeGpuDirectProbePasses(new GiDirectSourceGpuResources.DebugProbeCapture(
                        1L, 1L, 1L, 1L, 1L, 1L, new int[] {0, 0, 0}, 0x7F, samples)),
                "G3 direct receipt accepted UNKNOWN as empty air");

        samples[3] = directProbeSample(83, 77, -110, 0.0F, 0.0F, 0.0F,
                GiDirectSourceGpuResources.GEOMETRY_FALLBACK);
        require(!MetalFxBenchmarkController.visualProbeGpuDirectProbePasses(new GiDirectSourceGpuResources.DebugProbeCapture(
                        1L, 1L, 1L, 1L, 1L, 1L, new int[] {0, 0, 0}, 0x7F, samples)),
                "G3 direct receipt accepted FALLBACK as empty air");

        samples[3] = directProbeSample(83, 77, -110, 0.0F, 0.0F, 0.0F,
                GiDirectSourceGpuResources.GEOMETRY_EMPTY);
        samples[0] = directProbeSample(82, 77, -110, 0.01F, 0.0F, 0.0F,
                GiDirectSourceGpuResources.GEOMETRY_CONTENT);
        require(!MetalFxBenchmarkController.visualProbeGpuDirectProbePasses(new GiDirectSourceGpuResources.DebugProbeCapture(
                        1L, 1L, 1L, 1L, 1L, 1L, new int[] {0, 0, 0}, 0x7F, samples)),
                "G3 direct receipt accepted direct light on the occluded white receiver");

        samples[0] = directProbeSample(82, 77, -110, 0.0F, 0.0F, 0.0F,
                GiDirectSourceGpuResources.GEOMETRY_CONTENT);
        samples[1] = directProbeSample(84, 77, -110, 0.0F, 0.0F, 0.0F,
                GiDirectSourceGpuResources.GEOMETRY_CONTENT);
        require(!MetalFxBenchmarkController.visualProbeGpuDirectProbePasses(new GiDirectSourceGpuResources.DebugProbeCapture(
                        1L, 1L, 1L, 1L, 1L, 1L, new int[] {0, 0, 0}, 0x7F, samples)),
                "G3 direct receipt accepted a zero red reflector");
    }

    private static GiDirectSourceGpuResources.DebugProbeSample directProbeSample(
            final int worldX, final int worldY, final int worldZ,
            final float red, final float green, final float blue,
            final int geometry
    ) {
        float[] directFaces = new float[18];
        directFaces[3] = red;
        directFaces[4] = green;
        directFaces[5] = blue;
        return new GiDirectSourceGpuResources.DebugProbeSample(
                worldX, worldY, worldZ, 0, 0, 0, directFaces, geometry, 1
        );
    }

    private static void boundsGiVisualProbeStaleFieldRetry() {
        require(MetalFxBenchmarkController.visualProbeGpuFieldProbeShouldRetry(-3, 1)
                        && MetalFxBenchmarkController.visualProbeGpuFieldProbeShouldRetry(-3, 2)
                        && !MetalFxBenchmarkController.visualProbeGpuFieldProbeShouldRetry(-3, 3)
                        && !MetalFxBenchmarkController.visualProbeGpuFieldProbeShouldRetry(-2, 1),
                "GI visual GPU field probe must retry only bounded STALE readbacks, never BUSY polls");
    }

    private static GiLiveGpuResources.DebugProbeSample debugProbeSample(
            final int cascade, final int worldX, final int worldY, final int worldZ,
            final float red, final float green, final float blue
    ) {
        return new GiLiveGpuResources.DebugProbeSample(
                cascade, worldX, worldY, worldZ, 0, 0, 0, 0,
                new float[] {red, green, blue, red, green, blue,
                        red, green, blue, red, green, blue,
                        red, green, blue, red, green, blue},
                255, 63
        );
    }

    private static boolean g6RecoveryWindows(
            final long chunkReloadFrame,
            final long resourceReloadFrame,
            final long dayFrame,
            final long nightFrame,
            final long rainFrame,
            final long clearFrame,
            final long streamStartFrame,
            final long teleportFrame,
            final long teleportReturnFrame,
            final long netherEnterFrame,
            final long netherReturnFrame
    ) {
        return MetalFxBenchmarkController.g6MatrixRecoveryWindowsSufficient(
                chunkReloadFrame, resourceReloadFrame, dayFrame, nightFrame,
                rainFrame, clearFrame, streamStartFrame, teleportFrame,
                teleportReturnFrame, netherEnterFrame, netherReturnFrame, 3600
        );
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
