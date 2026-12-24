package com.metallum.client.benchmark;

import static com.metallum.client.benchmark.FrameInterpolationAcceptance.*;
import static com.metallum.client.benchmark.FrameInterpolationCounters.*;

import com.metallum.Metallum;
import com.metallum.client.metal.render.MetalDevice;
import com.metallum.client.metal.render.bridge.MetalNativeBridge;
import com.metallum.client.renderer.interpolation.FrameInterpolationRuntimeStatus;
import java.util.List;

/** One measurement interval. A non-null result is a failure reason for the controller. */
final class FrameInterpolationMeasurement {
    private final boolean fiCadenceDiagnosticOnly;
    private final int fiMinimumGenerated;
    private final int measureFrames;
    private final List<Integer> sourceCapSequence;
    private final int sourceCapPhaseFrames;
    private boolean fiGeneratedMeasurementStarted;
    private long fiGeneratedMeasurementStart;
    private FrameInterpolationRuntimeStatus fiRuntimeMeasurementStart;
    private final long[] fiTransportMeasurementStart = new long[FI_TRANSPORT_COUNTER_COUNT];
    /** Practical process-counter snapshot tolerance for the two-deep coordinator. */
    private static final long FI_TRANSPORT_SNAPSHOT_TOLERANCE = 2L;
    /** A requested cap of 35 can average below the runtime's 35-FPS FI floor. */
    private static final int FI_TRANSPORT_MIN_ELIGIBLE_SOURCE_CAP_FPS = 36;

    FrameInterpolationMeasurement(boolean diagnostic, int minimum, int frames, List<Integer> caps, int phaseFrames) {
        this.fiCadenceDiagnosticOnly = diagnostic;
        this.fiMinimumGenerated = minimum;
        this.measureFrames = frames;
        this.sourceCapSequence = caps;
        this.sourceCapPhaseFrames = phaseFrames;
    }

    boolean started() {
        return this.fiGeneratedMeasurementStarted;
    }

    private long delta(long[] counters, int selector) {
        return frameInterpolationTransportCounterDelta(this.fiTransportMeasurementStart[selector], counters[selector]);
    }

    String begin() {
        try {
            String expectedFiMethod = System.getenv().getOrDefault(
                    "METALLUM_BENCHMARK_FI_METHOD", "temporal"
            );
            if (expectedFiMethod.equals("spatial")) {
                int expectedTargetHz = Integer.parseInt(System.getenv().getOrDefault(
                        "METALLUM_BENCHMARK_FI_TARGET_HZ", "120"
                ));
                com.metallum.client.metalfx.MetalFxUpscalingMode requestedMode =
                        com.metallum.client.metalfx.MetalFxUpscaling.requestedMode();
                int actualTargetHz = com.metallum.client.metalfx.MetalFxUpscaling
                        .spatialFrameInterpolationTargetHz();
                boolean correctSpatialMode = requestedMode
                        == com.metallum.client.metalfx.MetalFxUpscalingMode.SPATIAL_FI;
                boolean correctTarget = actualTargetHz == expectedTargetHz;
                Metallum.LOGGER.info(
                        "METALLUM_BENCHMARK EVENT=FI_PROFILE method=spatial target_hz={} requested_mode={} status={}",
                        actualTargetHz,
                        requestedMode,
                        correctSpatialMode && correctTarget ? "PASS" : "FAIL"
                );
                if (!correctSpatialMode || !correctTarget) {
                    return "Spatial FI validation reached MEASURE_START with the wrong mode or target";
                }
            }
            MetalNativeBridge.metallum_frame_interpolation_timed_interval_percentiles_reset_v1();
            for (int selector = 0; selector < FI_TRANSPORT_COUNTER_COUNT; selector++) {
                this.fiTransportMeasurementStart[selector] =
                        MetalNativeBridge.metallum_frame_interpolation_telemetry_counter_v1(selector);
            }
            this.fiGeneratedMeasurementStart =
                    this.fiTransportMeasurementStart[FI_TRANSPORT_GENERATED_PRESENTATIONS];
            MetalDevice device = MetalDevice.getInstance();
            this.fiRuntimeMeasurementStart = device == null
                    ? null : device.frameInterpolationRuntimeStatus();
            if (this.fiRuntimeMeasurementStart == null) {
                Metallum.LOGGER.info(
                        "METALLUM_BENCHMARK EVENT=FI_RUNTIME_START state=MISSING reason=DEVICE_UNAVAILABLE"
                );
            } else {
                Metallum.LOGGER.info(
                        "METALLUM_BENCHMARK EVENT=FI_RUNTIME_START state={} reason={} session={} session_generated_presented={}",
                        this.fiRuntimeMeasurementStart.state(),
                        this.fiRuntimeMeasurementStart.reason(),
                        this.fiRuntimeMeasurementStart.sessionId(),
                        this.fiRuntimeMeasurementStart.presentedGeneratedCount()
                );
            }
            this.fiGeneratedMeasurementStarted = true;
            return null;
        } catch (RuntimeException | LinkageError unavailable) {
            Metallum.LOGGER.error(
                    "METALLUM_BENCHMARK EVENT=FI_GENERATED_FAIL reason=counter_unavailable"
            );
            return "FI generated presentation counter is unavailable";
        }
    }

    String finish() {
        if (!this.fiGeneratedMeasurementStarted) {
            Metallum.LOGGER.error(
                    "METALLUM_BENCHMARK EVENT=FI_GENERATED_FAIL reason=counter_start_missing"
            );
            return "FI generated presentation counter was not sampled at MEASURE_START";
        }
        final long acceptedPairsEnd;
        final long generatedEnd;
        final long realPresentationsEnd;
        final long droppedGeneratedLateEnd;
        final long backpressureDropsEnd;
        final long sourceAttemptsEnd;
        final long schedulerAcceptedEnd;
        final long schedulerWarmingEnd;
        final long schedulerTooSlowEnd;
        final long schedulerTooFastEnd;
        final long coordinatorRealOnlyEnd;
        final long interpolationFailuresEnd;
        final long rawCadenceTooSlowEnd;
        final long sourceDeltaNanosEnd;
        final long sourceDeltaSamplesEnd;
        final long outOfOrderPresentationsEnd;
        final long targetMissesEnd;
        final long timedIntervalP50Nanos;
        final long timedIntervalP95Nanos;
        final long sourcePresentLatencyP50Nanos;
        final long sourcePresentLatencyP95Nanos;
        final long[] cadenceDiagnosticsEnd = new long[FI_TRANSPORT_COUNTER_COUNT];
        try {
            acceptedPairsEnd = MetalNativeBridge.metallum_frame_interpolation_telemetry_counter_v1(
                    FI_TRANSPORT_ACCEPTED_PAIRS
            );
            generatedEnd = MetalNativeBridge.metallum_frame_interpolation_telemetry_counter_v1(
                    FI_TRANSPORT_GENERATED_PRESENTATIONS
            );
            realPresentationsEnd = MetalNativeBridge.metallum_frame_interpolation_telemetry_counter_v1(
                    FI_TRANSPORT_REAL_PRESENTATIONS
            );
            droppedGeneratedLateEnd = MetalNativeBridge.metallum_frame_interpolation_telemetry_counter_v1(
                    FI_TRANSPORT_DROPPED_GENERATED_LATE
            );
            backpressureDropsEnd = MetalNativeBridge.metallum_frame_interpolation_telemetry_counter_v1(
                    FI_TRANSPORT_BACKPRESSURE_DROPS
            );
            sourceAttemptsEnd = MetalNativeBridge.metallum_frame_interpolation_telemetry_counter_v1(
                    FI_TRANSPORT_SOURCE_ATTEMPTS
            );
            schedulerAcceptedEnd = MetalNativeBridge.metallum_frame_interpolation_telemetry_counter_v1(
                    FI_TRANSPORT_SCHEDULER_ACCEPTED
            );
            schedulerWarmingEnd = MetalNativeBridge.metallum_frame_interpolation_telemetry_counter_v1(
                    FI_TRANSPORT_SCHEDULER_WARMING
            );
            schedulerTooSlowEnd = MetalNativeBridge.metallum_frame_interpolation_telemetry_counter_v1(
                    FI_TRANSPORT_SCHEDULER_TOO_SLOW
            );
            schedulerTooFastEnd = MetalNativeBridge.metallum_frame_interpolation_telemetry_counter_v1(
                    FI_TRANSPORT_SCHEDULER_TOO_FAST
            );
            coordinatorRealOnlyEnd = MetalNativeBridge.metallum_frame_interpolation_telemetry_counter_v1(
                    FI_TRANSPORT_COORDINATOR_REAL_ONLY
            );
            interpolationFailuresEnd = MetalNativeBridge.metallum_frame_interpolation_telemetry_counter_v1(
                    FI_TRANSPORT_INTERPOLATION_FAILURES
            );
            rawCadenceTooSlowEnd = MetalNativeBridge.metallum_frame_interpolation_telemetry_counter_v1(
                    FI_TRANSPORT_RAW_CADENCE_TOO_SLOW
            );
            sourceDeltaNanosEnd = MetalNativeBridge.metallum_frame_interpolation_telemetry_counter_v1(
                    FI_TRANSPORT_SOURCE_DELTA_NANOS
            );
            sourceDeltaSamplesEnd = MetalNativeBridge.metallum_frame_interpolation_telemetry_counter_v1(
                    FI_TRANSPORT_SOURCE_DELTA_SAMPLES
            );
            outOfOrderPresentationsEnd = MetalNativeBridge.metallum_frame_interpolation_telemetry_counter_v1(
                    FI_TRANSPORT_OUT_OF_ORDER_PRESENTATIONS
            );
            targetMissesEnd = MetalNativeBridge.metallum_frame_interpolation_telemetry_counter_v1(
                    FI_TRANSPORT_TARGET_MISSES
            );
            for (int selector = FI_TRANSPORT_TIMED_INTERVALS;
                    selector < FI_TRANSPORT_COUNTER_COUNT;
                    selector++) {
                cadenceDiagnosticsEnd[selector] =
                        MetalNativeBridge.metallum_frame_interpolation_telemetry_counter_v1(selector);
            }
            timedIntervalP50Nanos =
                    MetalNativeBridge.metallum_frame_interpolation_timed_interval_percentile_v1(50);
            timedIntervalP95Nanos =
                    MetalNativeBridge.metallum_frame_interpolation_timed_interval_percentile_v1(95);
            sourcePresentLatencyP50Nanos =
                    MetalNativeBridge.metallum_frame_interpolation_source_present_latency_percentile_v1(50);
            sourcePresentLatencyP95Nanos =
                    MetalNativeBridge.metallum_frame_interpolation_source_present_latency_percentile_v1(95);
        } catch (RuntimeException | LinkageError unavailable) {
            Metallum.LOGGER.error(
                    "METALLUM_BENCHMARK EVENT=FI_GENERATED_FAIL reason=counter_unavailable"
            );
            return "FI generated presentation counter is unavailable";
        }
        long acceptedPairsDelta = frameInterpolationTransportCounterDelta(
                this.fiTransportMeasurementStart[FI_TRANSPORT_ACCEPTED_PAIRS], acceptedPairsEnd
        );
        long primingPairsDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_PRIMING_PAIRS);
        long completedQualifiedPairsDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_QUALIFIED_PAIRS_COMPLETED);
        long generatedDeadlineMissesDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_GENERATED_DEADLINE_MISSES);
        long generatedPresentationFailuresDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_GENERATED_PRESENTATION_FAILURES);
        long stalePlanFailuresDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_STALE_PLAN_FAILURES);
        long admissionFailuresDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_ADMISSION_FAILURES);
        long generatedPresenterGpuFailuresDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_GENERATED_PRESENTER_GPU_FAILURES);
        long productionSetupFailuresDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_PRODUCTION_SETUP_FAILURES);
        long sourceProducerGpuFailuresDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_SOURCE_PRODUCER_GPU_FAILURES);
        long mandatoryRealPresentationFailuresDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_MANDATORY_REAL_PRESENTATION_FAILURES);
        long generatedDelta = frameInterpolationTransportCounterDelta(
                this.fiGeneratedMeasurementStart, generatedEnd
        );
        long realPresentationsDelta = frameInterpolationTransportCounterDelta(
                this.fiTransportMeasurementStart[FI_TRANSPORT_REAL_PRESENTATIONS], realPresentationsEnd
        );
        long droppedGeneratedLateDelta = frameInterpolationTransportCounterDelta(
                this.fiTransportMeasurementStart[FI_TRANSPORT_DROPPED_GENERATED_LATE], droppedGeneratedLateEnd
        );
        long backpressureDropsDelta = frameInterpolationTransportCounterDelta(
                this.fiTransportMeasurementStart[FI_TRANSPORT_BACKPRESSURE_DROPS], backpressureDropsEnd
        );
        long sourceAttemptsDelta = frameInterpolationTransportCounterDelta(
                this.fiTransportMeasurementStart[FI_TRANSPORT_SOURCE_ATTEMPTS], sourceAttemptsEnd
        );
        long schedulerAcceptedDelta = frameInterpolationTransportCounterDelta(
                this.fiTransportMeasurementStart[FI_TRANSPORT_SCHEDULER_ACCEPTED], schedulerAcceptedEnd
        );
        long schedulerWarmingDelta = frameInterpolationTransportCounterDelta(
                this.fiTransportMeasurementStart[FI_TRANSPORT_SCHEDULER_WARMING], schedulerWarmingEnd
        );
        long schedulerTooSlowDelta = frameInterpolationTransportCounterDelta(
                this.fiTransportMeasurementStart[FI_TRANSPORT_SCHEDULER_TOO_SLOW], schedulerTooSlowEnd
        );
        long schedulerTooFastDelta = frameInterpolationTransportCounterDelta(
                this.fiTransportMeasurementStart[FI_TRANSPORT_SCHEDULER_TOO_FAST], schedulerTooFastEnd
        );
        long coordinatorRealOnlyDelta = frameInterpolationTransportCounterDelta(
                this.fiTransportMeasurementStart[FI_TRANSPORT_COORDINATOR_REAL_ONLY], coordinatorRealOnlyEnd
        );
        long interpolationFailuresDelta = frameInterpolationTransportCounterDelta(
                this.fiTransportMeasurementStart[FI_TRANSPORT_INTERPOLATION_FAILURES], interpolationFailuresEnd
        );
        long rawCadenceTooSlowDelta = frameInterpolationTransportCounterDelta(
                this.fiTransportMeasurementStart[FI_TRANSPORT_RAW_CADENCE_TOO_SLOW], rawCadenceTooSlowEnd
        );
        long sourceDeltaNanosDelta = frameInterpolationTransportCounterDelta(
                this.fiTransportMeasurementStart[FI_TRANSPORT_SOURCE_DELTA_NANOS], sourceDeltaNanosEnd
        );
        long sourceDeltaSamplesDelta = frameInterpolationTransportCounterDelta(
                this.fiTransportMeasurementStart[FI_TRANSPORT_SOURCE_DELTA_SAMPLES], sourceDeltaSamplesEnd
        );
        long outOfOrderPresentationsDelta = frameInterpolationTransportCounterDelta(
                this.fiTransportMeasurementStart[FI_TRANSPORT_OUT_OF_ORDER_PRESENTATIONS],
                outOfOrderPresentationsEnd
        );
        long targetMissesDelta = frameInterpolationTransportCounterDelta(
                this.fiTransportMeasurementStart[FI_TRANSPORT_TARGET_MISSES], targetMissesEnd
        );
        double sourceDeltaMeanMilliseconds = sourceDeltaSamplesDelta > 0L && sourceDeltaNanosDelta >= 0L
                ? (double) sourceDeltaNanosDelta / (double) sourceDeltaSamplesDelta / 1_000_000.0
                : -1.0;
        long timedIntervalsDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_TIMED_INTERVALS);
        long timedIntervalNanosDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_TIMED_INTERVAL_NANOS);
        long generatedToRealIntervalsDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_GENERATED_TO_REAL_INTERVALS);
        long generatedToRealNanosDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_GENERATED_TO_REAL_NANOS);
        long generatedToRealMissesDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_GENERATED_TO_REAL_MISSES);
        long realToGeneratedIntervalsDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_REAL_TO_GENERATED_INTERVALS);
        long realToGeneratedNanosDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_REAL_TO_GENERATED_NANOS);
        long realToGeneratedMissesDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_REAL_TO_GENERATED_MISSES);
        long target120IntervalsDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_TARGET_120_INTERVALS);
        long target80IntervalsDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_TARGET_80_INTERVALS);
        long target60IntervalsDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_TARGET_60_INTERVALS);
        long intervalsOver22MillisecondsDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_INTERVALS_OVER_22_MS);
        long timedTargetNanosDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_TIMED_TARGET_NANOS);
        long timedMeanSlackNanosDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_TIMED_MEAN_SLACK_NANOS);
        long severeLateIntervalsDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_SEVERE_LATE_INTERVALS);
        long retargetBoundariesDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_RETARGET_BOUNDARIES);
        long admissionWaitsDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_ADMISSION_WAITS);
        long admissionWaitNanosDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_ADMISSION_WAIT_NANOS);
        long severeGeneratedToRealDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_SEVERE_GENERATED_TO_REAL);
        long severeRealToGeneratedDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_SEVERE_REAL_TO_GENERATED);
        long severeOtherDelta = Math.max(
                severeLateIntervalsDelta - severeGeneratedToRealDelta - severeRealToGeneratedDelta,
                0L
        );
        long gateReleasesDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_GATE_RELEASES);
        long gateLatenessNanosDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_GATE_LATENESS_NANOS);
        long gateLatenessMaximumNanos = cadenceDiagnosticsEnd[FI_TRANSPORT_GATE_LATENESS_MAX_NANOS];
        long generatedDrawableWaitSamplesDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_GENERATED_DRAWABLE_WAIT_SAMPLES);
        long generatedDrawableWaitNanosDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_GENERATED_DRAWABLE_WAIT_NANOS);
        long generatedDrawableWaitMaximumNanos =
                cadenceDiagnosticsEnd[FI_TRANSPORT_GENERATED_DRAWABLE_WAIT_MAX_NANOS];
        long realDrawableWaitSamplesDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_REAL_DRAWABLE_WAIT_SAMPLES);
        long realDrawableWaitNanosDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_REAL_DRAWABLE_WAIT_NANOS);
        long realDrawableWaitMaximumNanos =
                cadenceDiagnosticsEnd[FI_TRANSPORT_REAL_DRAWABLE_WAIT_MAX_NANOS];
        long realOnlyPresentationsDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_REAL_ONLY_PRESENTATIONS);
        double timedIntervalMeanMilliseconds = timedIntervalsDelta > 0L
                ? (double) timedIntervalNanosDelta / (double) timedIntervalsDelta / 1_000_000.0
                : -1.0;
        double timedTargetMeanMilliseconds = timedIntervalsDelta > 0L
                ? (double) timedTargetNanosDelta / (double) timedIntervalsDelta / 1_000_000.0
                : -1.0;
        double timedMeanSlackMilliseconds = timedIntervalsDelta > 0L
                ? (double) timedMeanSlackNanosDelta / (double) timedIntervalsDelta / 1_000_000.0
                : -1.0;
        double generatedToRealMeanMilliseconds = generatedToRealIntervalsDelta > 0L
                ? (double) generatedToRealNanosDelta
                        / (double) generatedToRealIntervalsDelta / 1_000_000.0
                : -1.0;
        double realToGeneratedMeanMilliseconds = realToGeneratedIntervalsDelta > 0L
                ? (double) realToGeneratedNanosDelta
                        / (double) realToGeneratedIntervalsDelta / 1_000_000.0
                : -1.0;
        double admissionWaitMeanMilliseconds = admissionWaitsDelta > 0L
                && admissionWaitNanosDelta >= 0L
                ? (double) admissionWaitNanosDelta / (double) admissionWaitsDelta / 1_000_000.0
                : 0.0;
        double gateLatenessMeanMilliseconds = gateReleasesDelta > 0L
                ? (double) gateLatenessNanosDelta / (double) gateReleasesDelta / 1_000_000.0
                : 0.0;
        double generatedDrawableWaitMeanMilliseconds = generatedDrawableWaitSamplesDelta > 0L
                ? (double) generatedDrawableWaitNanosDelta
                        / (double) generatedDrawableWaitSamplesDelta / 1_000_000.0
                : 0.0;
        double realDrawableWaitMeanMilliseconds = realDrawableWaitSamplesDelta > 0L
                ? (double) realDrawableWaitNanosDelta
                        / (double) realDrawableWaitSamplesDelta / 1_000_000.0
                : 0.0;
        long rendererGpuSamplesDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_RENDERER_GPU_SAMPLES);
        long rendererGpuNanosecondsDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_RENDERER_GPU_NANOS);
        long fiGpuSamplesDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_FI_GPU_SAMPLES);
        long fiGpuNanosecondsDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_FI_GPU_NANOS);
        long presenterGpuSamplesDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_PRESENTER_GPU_SAMPLES);
        long presenterGpuNanosecondsDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_PRESENTER_GPU_NANOS);
        long rendererReuseWaitSamplesDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_RENDERER_REUSE_WAIT_SAMPLES);
        long rendererReuseWaitNanosecondsDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_RENDERER_REUSE_WAIT_NANOS);
        long presenterReadyWaitSamplesDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_PRESENTER_READY_WAIT_SAMPLES);
        long presenterReadyWaitNanosecondsDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_PRESENTER_READY_WAIT_NANOS);
        long presenterMidpointWaitSamplesDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_PRESENTER_MIDPOINT_WAIT_SAMPLES);
        long presenterMidpointWaitNanosecondsDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_PRESENTER_MIDPOINT_WAIT_NANOS);
        long presenterFullSpanSamplesDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_PRESENTER_FULL_SPAN_SAMPLES);
        long presenterFullSpanNanosecondsDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_PRESENTER_FULL_SPAN_NANOS);
        long gpuTimingProbeMissesDelta = delta(cadenceDiagnosticsEnd, FI_TRANSPORT_GPU_TIMING_PROBE_MISSES);
        double rendererGpuMeanMilliseconds = rendererGpuSamplesDelta > 0L
                ? (double) rendererGpuNanosecondsDelta / rendererGpuSamplesDelta / 1_000_000.0
                : -1.0;
        double fiGpuMeanMilliseconds = fiGpuSamplesDelta > 0L
                ? (double) fiGpuNanosecondsDelta / fiGpuSamplesDelta / 1_000_000.0
                : -1.0;
        double presenterGpuMeanMilliseconds = presenterGpuSamplesDelta > 0L
                ? (double) presenterGpuNanosecondsDelta / presenterGpuSamplesDelta / 1_000_000.0
                : -1.0;
        double rendererReuseWaitMeanMilliseconds = rendererReuseWaitSamplesDelta > 0L
                ? (double) rendererReuseWaitNanosecondsDelta
                        / rendererReuseWaitSamplesDelta / 1_000_000.0
                : -1.0;
        double presenterReadyWaitMeanMilliseconds = presenterReadyWaitSamplesDelta > 0L
                ? (double) presenterReadyWaitNanosecondsDelta
                        / presenterReadyWaitSamplesDelta / 1_000_000.0
                : -1.0;
        double presenterMidpointWaitMeanMilliseconds = presenterMidpointWaitSamplesDelta > 0L
                ? (double) presenterMidpointWaitNanosecondsDelta
                        / presenterMidpointWaitSamplesDelta / 1_000_000.0
                : -1.0;
        double presenterFullSpanMeanMilliseconds = presenterFullSpanSamplesDelta > 0L
                ? (double) presenterFullSpanNanosecondsDelta
                        / presenterFullSpanSamplesDelta / 1_000_000.0
                : -1.0;
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=FI_TRANSPORT_TELEMETRY accepted_pairs_delta={} priming_pairs_delta={} generated_presentations_delta={} real_presentations_delta={} real_only_presentations_delta={} dropped_generated_late_delta={} backpressure_drops_delta={} out_of_order_presentations_delta={} target_misses_delta={}",
                acceptedPairsDelta,
                primingPairsDelta,
                generatedDelta,
                realPresentationsDelta,
                realOnlyPresentationsDelta,
                droppedGeneratedLateDelta,
                backpressureDropsDelta,
                outOfOrderPresentationsDelta,
                targetMissesDelta
        );
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=FI_PAIR_OUTPUT_TELEMETRY accepted_pair_encodes_delta={} accepted_pair_semantics=includes_priming_and_precompletion_submissions priming_pair_encodes_delta={} qualified_pair_outputs_completed_delta={} generated_presentations_delta={}",
                acceptedPairsDelta,
                primingPairsDelta,
                completedQualifiedPairsDelta,
                generatedDelta
        );
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=FI_TYPED_FAILURE_TELEMETRY generated_deadline_misses_delta={} generated_presentation_failures_delta={} admission_failures_delta={} generated_presenter_gpu_failures_delta={} production_setup_failures_delta={} source_producer_gpu_failures_delta={} mandatory_real_presentation_failures_delta={}",
                generatedDeadlineMissesDelta,
                generatedPresentationFailuresDelta,
                admissionFailuresDelta,
                generatedPresenterGpuFailuresDelta,
                productionSetupFailuresDelta,
                sourceProducerGpuFailuresDelta,
                mandatoryRealPresentationFailuresDelta
        );
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=FI_PACING_PLAN_TELEMETRY stale_pacing_plan_drops_delta={}",
                stalePlanFailuresDelta
        );
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=FI_ADMISSION_TELEMETRY source_attempts_delta={} source_delta_samples_delta={} scheduler_accepted_delta={} scheduler_warming_delta={} scheduler_too_slow_delta={} scheduler_too_fast_delta={} coordinator_real_only_delta={} interpolation_failures_delta={} raw_cadence_too_slow_delta={} source_delta_mean_ms={} admission_waits_delta={} admission_wait_mean_ms={}",
                sourceAttemptsDelta,
                sourceDeltaSamplesDelta,
                schedulerAcceptedDelta,
                schedulerWarmingDelta,
                schedulerTooSlowDelta,
                schedulerTooFastDelta,
                coordinatorRealOnlyDelta,
                interpolationFailuresDelta,
                rawCadenceTooSlowDelta,
                sourceDeltaMeanMilliseconds,
                admissionWaitsDelta,
                admissionWaitMeanMilliseconds
        );
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=FI_GPU_TIMING renderer_exec_samples_delta={} renderer_exec_mean_ms={} fi_exec_samples_delta={} fi_exec_mean_ms={} presenter_exec_samples_delta={} presenter_exec_mean_ms={} renderer_reuse_wait_samples_delta={} renderer_reuse_wait_mean_ms={} presenter_ready_wait_samples_delta={} presenter_ready_wait_mean_ms={} presenter_midpoint_wait_samples_delta={} presenter_midpoint_wait_mean_ms={} presenter_full_span_samples_delta={} presenter_full_span_mean_ms={} probe_misses_delta={} fi_explicit_event_wait=none_same_producer_queue",
                rendererGpuSamplesDelta,
                rendererGpuMeanMilliseconds,
                fiGpuSamplesDelta,
                fiGpuMeanMilliseconds,
                presenterGpuSamplesDelta,
                presenterGpuMeanMilliseconds,
                rendererReuseWaitSamplesDelta,
                rendererReuseWaitMeanMilliseconds,
                presenterReadyWaitSamplesDelta,
                presenterReadyWaitMeanMilliseconds,
                presenterMidpointWaitSamplesDelta,
                presenterMidpointWaitMeanMilliseconds,
                presenterFullSpanSamplesDelta,
                presenterFullSpanMeanMilliseconds,
                gpuTimingProbeMissesDelta
        );
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=FI_ON_GLASS_CADENCE timed_intervals_delta={} timed_mean_ms={} timed_p50_ms={} timed_p95_ms={} source_present_p50_ms={} source_present_p95_ms={} target_mean_ms={} mean_slack_ms={} generated_to_real_intervals_delta={} generated_to_real_mean_ms={} generated_to_real_misses_delta={} real_to_generated_intervals_delta={} real_to_generated_mean_ms={} real_to_generated_misses_delta={} target_120_delta={} target_80_delta={} target_60_delta={} intervals_over_22_ms_delta={} severe_late_delta={} retarget_boundaries_delta={}",
                timedIntervalsDelta,
                timedIntervalMeanMilliseconds,
                timedIntervalP50Nanos / 1_000_000.0,
                timedIntervalP95Nanos / 1_000_000.0,
                sourcePresentLatencyP50Nanos / 1_000_000.0,
                sourcePresentLatencyP95Nanos / 1_000_000.0,
                timedTargetMeanMilliseconds,
                timedMeanSlackMilliseconds,
                generatedToRealIntervalsDelta,
                generatedToRealMeanMilliseconds,
                generatedToRealMissesDelta,
                realToGeneratedIntervalsDelta,
                realToGeneratedMeanMilliseconds,
                realToGeneratedMissesDelta,
                target120IntervalsDelta,
                target80IntervalsDelta,
                target60IntervalsDelta,
                intervalsOver22MillisecondsDelta,
                severeLateIntervalsDelta,
                retargetBoundariesDelta
        );
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=FI_PHASE_DIAGNOSTICS severe_generated_to_real_delta={} severe_real_to_generated_delta={} severe_other_delta={} gate_releases_delta={} gate_lateness_mean_ms={} gate_lateness_process_max_ms={} generated_drawable_wait_samples_delta={} generated_drawable_wait_mean_ms={} generated_drawable_wait_process_max_ms={} real_drawable_wait_samples_delta={} real_drawable_wait_mean_ms={} real_drawable_wait_process_max_ms={}",
                severeGeneratedToRealDelta,
                severeRealToGeneratedDelta,
                severeOtherDelta,
                gateReleasesDelta,
                gateLatenessMeanMilliseconds,
                gateLatenessMaximumNanos / 1_000_000.0,
                generatedDrawableWaitSamplesDelta,
                generatedDrawableWaitMeanMilliseconds,
                generatedDrawableWaitMaximumNanos / 1_000_000.0,
                realDrawableWaitSamplesDelta,
                realDrawableWaitMeanMilliseconds,
                realDrawableWaitMaximumNanos / 1_000_000.0
        );
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=FI_TELEMETRY generated_delta={}",
                generatedDelta
        );
        MetalDevice device = MetalDevice.getInstance();
        FrameInterpolationRuntimeStatus runtime = device == null
                ? null : device.frameInterpolationRuntimeStatus();
        if (runtime != null) {
            Metallum.LOGGER.info(
                    "METALLUM_BENCHMARK EVENT=FI_RUNTIME_STATUS state={} reason={} session={} session_generated_presented={}",
                    runtime.state(),
                    runtime.reason(),
                    runtime.sessionId(),
                    runtime.presentedGeneratedCount()
            );
        }
        if (this.fiRuntimeMeasurementStart != null
                && this.fiRuntimeMeasurementStart.state()
                == FrameInterpolationRuntimeStatus.State.UNAVAILABLE
                && isFrameInterpolationRuntimeFallbackReason(
                        this.fiRuntimeMeasurementStart.reason()
                )) {
            boolean safeFallback = generatedDelta == 0L
                    && realOnlyPresentationsDelta
                    >= Math.max(0L, this.measureFrames - FI_TRANSPORT_SNAPSHOT_TOLERANCE);
            Metallum.LOGGER.info(
                    "METALLUM_BENCHMARK EVENT={} generated_tail_delta={} real_only_tail_delta={} measured_frames={} boundary_skew={} reason={}",
                    safeFallback ? "FI_FALLBACK_COMPLETE" : "FI_FALLBACK_FAIL",
                    generatedDelta,
                    realOnlyPresentationsDelta,
                    this.measureFrames,
                    FI_TRANSPORT_SNAPSHOT_TOLERANCE,
                    this.fiRuntimeMeasurementStart.reason()
            );
            if (!safeFallback) {
                return "FI unavailable fallback did not preserve an uninterrupted real-only stream";
            }
        }
        // Safe fallback is a renderer-readiness proof, not an FI success.
        // The strict --fi-validation contract below still requires ACTIVE.
        if (runtime == null
                || runtime.state() != FrameInterpolationRuntimeStatus.State.ACTIVE) {
            String state = runtime == null ? "MISSING" : runtime.state().name();
            String reason = runtime == null ? "DEVICE_UNAVAILABLE" : runtime.reason().name();
            Metallum.LOGGER.error(
                    "METALLUM_BENCHMARK EVENT=FI_RUNTIME_FAIL state={} reason={} real_only_presentations_delta={}",
                    state,
                    reason,
                    realOnlyPresentationsDelta
            );
            return "FI did not reach and retain an on-glass Active state (state="
                            + state + ", reason=" + reason + ")";
        }
        if (!hasMinimumGeneratedPresentations(
                this.fiGeneratedMeasurementStart,
                generatedEnd,
                this.fiMinimumGenerated
        )) {
            Metallum.LOGGER.error(
                    "METALLUM_BENCHMARK EVENT=FI_GENERATED_FAIL generated_delta={} minimum={}",
                    generatedDelta,
                    this.fiMinimumGenerated
            );
            return "FI generated presentations below required minimum (generated_delta="
                            + generatedDelta + ", minimum=" + this.fiMinimumGenerated + ")";
        }
        long generationEligibleSourceFrames = this.measureFrames;
        if (!this.sourceCapSequence.isEmpty()) {
            long eligiblePhases = this.sourceCapSequence.stream()
                    .filter(cap -> cap >= FI_TRANSPORT_MIN_ELIGIBLE_SOURCE_CAP_FPS)
                    .count();
            generationEligibleSourceFrames = Math.min(
                    this.measureFrames,
                    eligiblePhases * this.sourceCapPhaseFrames
            );
        }
        if (!hasHealthyFrameInterpolationTransport(
                acceptedPairsDelta,
                generatedDelta,
                realPresentationsDelta,
                realOnlyPresentationsDelta,
                sourceAttemptsDelta,
                droppedGeneratedLateDelta,
                backpressureDropsDelta,
                outOfOrderPresentationsDelta,
                this.fiMinimumGenerated,
                this.measureFrames,
                generationEligibleSourceFrames,
                FI_TRANSPORT_SNAPSHOT_TOLERANCE
        )) {
            Metallum.LOGGER.error(
                    "METALLUM_BENCHMARK EVENT=FI_TRANSPORT_FAIL accepted_pairs_delta={} generated_presentations_delta={} real_presentations_delta={} real_only_presentations_delta={} source_attempts_delta={} backpressure_drops_delta={} out_of_order_presentations_delta={} target_misses_delta={} minimum_generated={} measured_frames={} generation_eligible_source_frames={} boundary_skew={}",
                    acceptedPairsDelta,
                    generatedDelta,
                    realPresentationsDelta,
                    realOnlyPresentationsDelta,
                    sourceAttemptsDelta,
                    backpressureDropsDelta,
                    outOfOrderPresentationsDelta,
                    targetMissesDelta,
                    this.fiMinimumGenerated,
                    this.measureFrames,
                    generationEligibleSourceFrames,
                    FI_TRANSPORT_SNAPSHOT_TOLERANCE
            );
            return "FI transport did not preserve generated/mandatory-real presentation "
                            + "within the bounded queue budget";
        }
        boolean healthyCadence = hasHealthyFrameInterpolationCadence(
                generatedDelta,
                timedIntervalsDelta,
                timedIntervalNanosDelta,
                timedTargetNanosDelta,
                timedMeanSlackNanosDelta,
                generatedToRealIntervalsDelta,
                targetMissesDelta,
                severeLateIntervalsDelta,
                this.fiMinimumGenerated,
                FI_TRANSPORT_SNAPSHOT_TOLERANCE
        );
        if (!healthyCadence && this.fiCadenceDiagnosticOnly) {
            Metallum.LOGGER.warn(
                    "METALLUM_BENCHMARK EVENT=FI_CADENCE_DIAGNOSTIC_ONLY status=CONTINUE "
                            + "reason=non_attested_visual_capture generated_presentations_delta={} "
                            + "timed_intervals_delta={} timed_mean_ms={} target_mean_ms={} "
                            + "severe_late_delta={} retarget_boundaries_delta={}",
                    generatedDelta,
                    timedIntervalsDelta,
                    timedIntervalMeanMilliseconds,
                    timedTargetMeanMilliseconds,
                    severeLateIntervalsDelta,
                    retargetBoundariesDelta
            );
        } else if (shouldFailFrameInterpolationCadence(
                healthyCadence, this.fiCadenceDiagnosticOnly
        )) {
            Metallum.LOGGER.error(
                    "METALLUM_BENCHMARK EVENT=FI_CADENCE_FAIL generated_presentations_delta={} timed_intervals_delta={} timed_mean_ms={} target_mean_ms={} mean_slack_ms={} generated_to_real_intervals_delta={} stable_target_misses_delta={} severe_late_delta={} retarget_boundaries_delta={} minimum_generated={} boundary_skew={}",
                    generatedDelta,
                    timedIntervalsDelta,
                    timedIntervalMeanMilliseconds,
                    timedTargetMeanMilliseconds,
                    timedMeanSlackMilliseconds,
                    generatedToRealIntervalsDelta,
                    targetMissesDelta,
                    severeLateIntervalsDelta,
                    retargetBoundariesDelta,
                    this.fiMinimumGenerated,
                    FI_TRANSPORT_SNAPSHOT_TOLERANCE
            );
            return "FI on-glass cadence did not meet the stable ProMotion contract";
        }
        if (!hasPreferredFrameInterpolationMinorLateTail(
                timedIntervalsDelta,
                targetMissesDelta,
                FI_TRANSPORT_SNAPSHOT_TOLERANCE
        )) {
            Metallum.LOGGER.warn(
                    "METALLUM_BENCHMARK EVENT=FI_CADENCE_WARNING reason=minor_late_tail stable_target_misses_delta={} timed_intervals_delta={} preferred_maximum={}",
                    targetMissesDelta,
                    timedIntervalsDelta,
                    saturatedAdd(ceilDivide(timedIntervalsDelta, 20L),
                            FI_TRANSPORT_SNAPSHOT_TOLERANCE)
            );
        }
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=FI_GENERATED_COMPLETE generated_delta={} minimum={}",
                generatedDelta,
                this.fiMinimumGenerated
        );
        return null;
    }

    static boolean isFrameInterpolationRuntimeFallbackReason(
            final FrameInterpolationRuntimeStatus.Reason reason
    ) {
        return reason == FrameInterpolationRuntimeStatus.Reason.ON_GLASS_CADENCE
                || reason == FrameInterpolationRuntimeStatus.Reason.ON_GLASS_TIMESTAMP
                || reason == FrameInterpolationRuntimeStatus.Reason.WARMUP_TIMEOUT;
    }
}
