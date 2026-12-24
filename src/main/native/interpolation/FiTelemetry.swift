import Foundation
import Metal
import MetalFX
import QuartzCore

/** Process-wide counters emitted through the existing JSONL GPU telemetry. */
final class MetallumFrameInterpolationTelemetry: @unchecked Sendable {
    static let shared = MetallumFrameInterpolationTelemetry()

    enum GeneratedDeadlineStage: String, Sendable {
        case outputReadiness = "output_readiness"
        case beforeDrawable = "before_drawable"
        case drawableAcquisition = "drawable_acquisition"
        case encodeOrCommit = "encode_or_commit"
        case syntheticPacing = "synthetic_pacing"
    }

    struct GeneratedDeadlineMissCounts {
        private(set) var outputReadiness = 0
        private(set) var beforeDrawable = 0
        private(set) var drawableAcquisition = 0
        private(set) var encodeOrCommit = 0
        private(set) var syntheticPacing = 0

        var total: Int {
            outputReadiness + beforeDrawable + drawableAcquisition + encodeOrCommit + syntheticPacing
        }

        mutating func record(_ stage: GeneratedDeadlineStage) {
            switch stage {
            case .outputReadiness: outputReadiness += 1
            case .beforeDrawable: beforeDrawable += 1
            case .drawableAcquisition: drawableAcquisition += 1
            case .encodeOrCommit: encodeOrCommit += 1
            case .syntheticPacing: syntheticPacing += 1
            }
        }
    }

    struct Snapshot {
        let acceptedPairs: Int
        let primingPairs: Int
        let completedQualifiedPairs: Int
        let generatedPresentations: Int
        let realPresentations: Int
        let realOnlyPresentations: Int
        let droppedGeneratedLate: Int
        let generatedDeadlineMissCounts: GeneratedDeadlineMissCounts
        let generatedPresentationFailures: Int
        let productionStalePlanFailures: Int
        let productionAdmissionFailures: Int
        let generatedPresenterGpuFailures: Int
        let productionSetupFailures: Int
        let sourceProducerGpuFailures: Int
        let mandatoryRealPresentationFailures: Int
        let backpressureDrops: Int
        let sourceAttempts: Int
        let schedulerAcceptedFrames: Int
        let schedulerWarmingFrames: Int
        let schedulerTooSlowFrames: Int
        let schedulerTooFastFrames: Int
        let fixedPanelPairPlans: Int
        let schedulerFixedCadenceMismatches: Int
        let coordinatorRealOnlyFrames: Int
        let interpolationFailures: Int
        let rawCadenceTooSlowFrames: Int
        let sourceDeltaSamples: Int
        let sourceDeltaNanosecondsTotal: UInt64
        let sourceDeltaMeanNanoseconds: UInt64
        let sourceDeltaStdDevNanoseconds: UInt64
        let rendererGpuSamples: Int
        let rendererGpuNanosecondsTotal: UInt64
        let interpolationGpuSamples: Int
        let interpolationGpuNanosecondsTotal: UInt64
        let presentationGpuSamples: Int
        let presentationGpuNanosecondsTotal: UInt64
        let presentationGpuFullSpanSamples: Int
        let presentationGpuFullSpanNanosecondsTotal: UInt64
        let presenterReadyWaitSamples: Int
        let presenterReadyWaitNanosecondsTotal: UInt64
        let presenterMidpointWaitSamples: Int
        let presenterMidpointWaitNanosecondsTotal: UInt64
        let rendererReuseWaitSamples: Int
        let rendererReuseWaitNanosecondsTotal: UInt64
        let gpuTimingProbeMisses: Int
        let outOfOrderPresentations: Int
        let targetMisses: Int
        let timedIntervals: Int
        let timedIntervalNanosecondsTotal: UInt64
        let generatedToRealIntervals: Int
        let generatedToRealNanosecondsTotal: UInt64
        let generatedToRealMisses: Int
        let realToGeneratedIntervals: Int
        let realToGeneratedNanosecondsTotal: UInt64
        let realToGeneratedMisses: Int
        let target120Intervals: Int
        let target80Intervals: Int
        let target60Intervals: Int
        let intervalsOver22Milliseconds: Int
        let timedTargetNanosecondsTotal: UInt64
        let timedMeanSlackNanosecondsTotal: UInt64
        let severeLateIntervals: Int
        let retargetBoundaryIntervals: Int
        let admissionWaits: Int
        let admissionWaitNanosecondsTotal: UInt64
        let severeGeneratedToRealIntervals: Int
        let severeRealToGeneratedIntervals: Int
        let productionGateSignals: Int
        let productionGateLatenessNanosecondsTotal: UInt64
        let productionGateLatenessMaximumNanoseconds: UInt64
        let generatedDrawableWaitSamples: Int
        let generatedDrawableWaitNanosecondsTotal: UInt64
        let generatedDrawableWaitMaximumNanoseconds: UInt64
        let realDrawableWaitSamples: Int
        let realDrawableWaitNanosecondsTotal: UInt64
        let realDrawableWaitMaximumNanoseconds: UInt64
        let maximumHistogramBuckets: Int

        var generatedDeadlineMisses: Int { generatedDeadlineMissCounts.total }

        var report: [String: Any] {
            [
                "accepted_pairs": acceptedPairs,
                "priming_pairs": primingPairs,
                "qualified_pair_outputs_completed": completedQualifiedPairs,
                "generated_presentations": generatedPresentations,
                "real_presentations": realPresentations,
                "real_only_presentations": realOnlyPresentations,
                "dropped_generated_late": droppedGeneratedLate,
                "generated_deadline_misses": generatedDeadlineMisses,
                "generated_deadline_misses_output_readiness": generatedDeadlineMissCounts.outputReadiness,
                "generated_deadline_misses_before_drawable": generatedDeadlineMissCounts.beforeDrawable,
                "generated_deadline_misses_drawable_acquisition": generatedDeadlineMissCounts.drawableAcquisition,
                "generated_deadline_misses_encode_or_commit": generatedDeadlineMissCounts.encodeOrCommit,
                "generated_deadline_misses_synthetic_pacing": generatedDeadlineMissCounts.syntheticPacing,
                "generated_presentation_failures": generatedPresentationFailures,
                "production_stale_pacing_plan_drops": productionStalePlanFailures,
                // Keep the legacy key for readers that predate the drop/failure split.
                "production_stale_plan_failures": productionStalePlanFailures,
                "production_admission_failures": productionAdmissionFailures,
                "generated_presenter_gpu_failures": generatedPresenterGpuFailures,
                "production_setup_failures": productionSetupFailures,
                "source_producer_gpu_failures": sourceProducerGpuFailures,
                "mandatory_real_presentation_failures": mandatoryRealPresentationFailures,
                "backpressure_drops": backpressureDrops,
                "source_attempts": sourceAttempts,
                "scheduler_accepted_frames": schedulerAcceptedFrames,
                "scheduler_warming_frames": schedulerWarmingFrames,
                "scheduler_too_slow_frames": schedulerTooSlowFrames,
                "scheduler_too_fast_frames": schedulerTooFastFrames,
                "fixed_panel_pair_plans": fixedPanelPairPlans,
                "scheduler_fixed_cadence_mismatches": schedulerFixedCadenceMismatches,
                "coordinator_real_only_frames": coordinatorRealOnlyFrames,
                "interpolation_failures": interpolationFailures,
                "raw_cadence_too_slow_frames": rawCadenceTooSlowFrames,
                "source_delta_samples": sourceDeltaSamples,
                "source_delta_nanoseconds_total": sourceDeltaNanosecondsTotal,
                "source_delta_mean_nanoseconds": sourceDeltaMeanNanoseconds,
                "source_delta_stddev_nanoseconds": sourceDeltaStdDevNanoseconds,
                "renderer_gpu_samples": rendererGpuSamples,
                "renderer_gpu_nanoseconds_total": rendererGpuNanosecondsTotal,
                "interpolation_gpu_samples": interpolationGpuSamples,
                "interpolation_gpu_nanoseconds_total": interpolationGpuNanosecondsTotal,
                "presentation_gpu_samples": presentationGpuSamples,
                "presentation_gpu_nanoseconds_total": presentationGpuNanosecondsTotal,
                "presentation_gpu_full_span_samples": presentationGpuFullSpanSamples,
                "presentation_gpu_full_span_nanoseconds_total": presentationGpuFullSpanNanosecondsTotal,
                "presenter_ready_wait_samples": presenterReadyWaitSamples,
                "presenter_ready_wait_nanoseconds_total": presenterReadyWaitNanosecondsTotal,
                "presenter_midpoint_wait_samples": presenterMidpointWaitSamples,
                "presenter_midpoint_wait_nanoseconds_total": presenterMidpointWaitNanosecondsTotal,
                "renderer_reuse_wait_samples": rendererReuseWaitSamples,
                "renderer_reuse_wait_nanoseconds_total": rendererReuseWaitNanosecondsTotal,
                "gpu_timing_probe_misses": gpuTimingProbeMisses,
                "out_of_order_presentations": outOfOrderPresentations,
                "target_misses": targetMisses,
                "timed_intervals": timedIntervals,
                "timed_interval_nanoseconds_total": timedIntervalNanosecondsTotal,
                "generated_to_real_intervals": generatedToRealIntervals,
                "generated_to_real_nanoseconds_total": generatedToRealNanosecondsTotal,
                "generated_to_real_misses": generatedToRealMisses,
                "real_to_generated_intervals": realToGeneratedIntervals,
                "real_to_generated_nanoseconds_total": realToGeneratedNanosecondsTotal,
                "real_to_generated_misses": realToGeneratedMisses,
                "target_120_intervals": target120Intervals,
                "target_80_intervals": target80Intervals,
                "target_60_intervals": target60Intervals,
                "intervals_over_22_ms": intervalsOver22Milliseconds,
                "timed_target_nanoseconds_total": timedTargetNanosecondsTotal,
                "timed_mean_slack_nanoseconds_total": timedMeanSlackNanosecondsTotal,
                "severe_late_intervals": severeLateIntervals,
                "retarget_boundary_intervals": retargetBoundaryIntervals,
                "admission_waits": admissionWaits,
                "admission_wait_nanoseconds_total": admissionWaitNanosecondsTotal,
                "severe_generated_to_real_intervals": severeGeneratedToRealIntervals,
                "severe_real_to_generated_intervals": severeRealToGeneratedIntervals,
                "production_gate_signals": productionGateSignals,
                "production_gate_lateness_nanoseconds_total": productionGateLatenessNanosecondsTotal,
                "production_gate_lateness_maximum_nanoseconds": productionGateLatenessMaximumNanoseconds,
                "generated_drawable_wait_samples": generatedDrawableWaitSamples,
                "generated_drawable_wait_nanoseconds_total": generatedDrawableWaitNanosecondsTotal,
                "generated_drawable_wait_maximum_nanoseconds": generatedDrawableWaitMaximumNanoseconds,
                "real_drawable_wait_samples": realDrawableWaitSamples,
                "real_drawable_wait_nanoseconds_total": realDrawableWaitNanosecondsTotal,
                "real_drawable_wait_maximum_nanoseconds": realDrawableWaitMaximumNanoseconds,
                "maximum_pacing_histogram_buckets": maximumHistogramBuckets
            ]
        }
    }

    let lock = NSLock()
    /** Diagnostic refusal logs are bounded per cause; no per-frame tracing. */
    private var boundedDiagnosticCounts: [String: Int] = [:]
    /** Fixed-size sample window used only by Tier-B FI transport diagnostics. */
    private let collectTimedIntervalPercentiles: Bool
    private var timedIntervalPercentileSamples: [UInt64] = []
    private var timedIntervalPercentileSampleCount = 0
    private var sourceToRealPresentationLatencySamples: [UInt64] = []
    private var sourceToRealPresentationLatencySampleCount = 0
    private var acceptedPairs = 0
    private var primingPairs = 0
    private var completedQualifiedPairs = 0
    private var generatedPresentations = 0
    private var realPresentations = 0
    private var realOnlyPresentations = 0
    var droppedGeneratedLate = 0
    private var generatedDeadlineMissCounts = GeneratedDeadlineMissCounts()
    private var generatedPresentationFailures = 0
    private var productionStalePlanFailures = 0
    private var productionAdmissionFailures = 0
    private var generatedPresenterGpuFailures = 0
    private var productionSetupFailures = 0
    private var sourceProducerGpuFailures = 0
    private var mandatoryRealPresentationFailures = 0
    private var backpressureDrops = 0
    private var sourceAttempts = 0
    private var schedulerAcceptedFrames = 0
    private var schedulerWarmingFrames = 0
    private var schedulerTooSlowFrames = 0
    private var schedulerTooFastFrames = 0
    private var fixedPanelPairPlans = 0
    private var schedulerFixedCadenceMismatches = 0
    private var coordinatorRealOnlyFrames = 0
    private var interpolationFailures = 0
    private var rawCadenceTooSlowFrames = 0
    private var sourceDeltaSamples = 0
    private var sourceDeltaNanosecondsTotal: UInt64 = 0
    private var sourceDeltaMeanNanoseconds = 0.0
    private var sourceDeltaVarianceNanosecondsSquared = 0.0
    private var rendererGpuSamples = 0
    private var rendererGpuNanosecondsTotal: UInt64 = 0
    private var interpolationGpuSamples = 0
    private var interpolationGpuNanosecondsTotal: UInt64 = 0
    private var presentationGpuSamples = 0
    private var presentationGpuNanosecondsTotal: UInt64 = 0
    private var presentationGpuFullSpanSamples = 0
    private var presentationGpuFullSpanNanosecondsTotal: UInt64 = 0
    private var presenterReadyWaitSamples = 0
    private var presenterReadyWaitNanosecondsTotal: UInt64 = 0
    private var presenterMidpointWaitSamples = 0
    private var presenterMidpointWaitNanosecondsTotal: UInt64 = 0
    private var rendererReuseWaitSamples = 0
    private var rendererReuseWaitNanosecondsTotal: UInt64 = 0
    private var gpuTimingProbeMisses = 0
    private var outOfOrderPresentations = 0
    var targetMisses = 0
    private var timedIntervals = 0
    private var timedIntervalNanosecondsTotal: UInt64 = 0
    private var generatedToRealIntervals = 0
    private var generatedToRealNanosecondsTotal: UInt64 = 0
    private var generatedToRealMisses = 0
    private var realToGeneratedIntervals = 0
    private var realToGeneratedNanosecondsTotal: UInt64 = 0
    private var realToGeneratedMisses = 0
    private var target120Intervals = 0
    private var target80Intervals = 0
    private var target60Intervals = 0
    private var intervalsOver22Milliseconds = 0
    private var timedTargetNanosecondsTotal: UInt64 = 0
    private var timedMeanSlackNanosecondsTotal: UInt64 = 0
    private var severeLateIntervals = 0
    private var retargetBoundaryIntervals = 0
    private var admissionWaits = 0
    private var admissionWaitNanosecondsTotal: UInt64 = 0
    private var severeGeneratedToRealIntervals = 0
    private var severeRealToGeneratedIntervals = 0
    private var productionGateSignals = 0
    private var productionGateLatenessNanosecondsTotal: UInt64 = 0
    private var productionGateLatenessMaximumNanoseconds: UInt64 = 0
    private var generatedDrawableWaitSamples = 0
    private var generatedDrawableWaitNanosecondsTotal: UInt64 = 0
    private var generatedDrawableWaitMaximumNanoseconds: UInt64 = 0
    private var realDrawableWaitSamples = 0
    private var realDrawableWaitNanosecondsTotal: UInt64 = 0
    private var realDrawableWaitMaximumNanoseconds: UInt64 = 0
    private var maximumHistogramBuckets = 0

    private static func saturatedUInt64(_ value: Double) -> UInt64 {
        guard value.isFinite, value > 0 else { return 0 }
        if value >= Double(UInt64.max) { return UInt64.max }
        return UInt64(value)
    }

    private init() {
        collectTimedIntervalPercentiles = ProcessInfo.processInfo.environment[
            "METALLUM_L2_TIMING_DETAIL"
        ] == "1"
        if collectTimedIntervalPercentiles {
            timedIntervalPercentileSamples = [UInt64](repeating: 0, count: 8192)
            sourceToRealPresentationLatencySamples = [UInt64](repeating: 0, count: 8192)
        }
    }

    func recordAcceptedPair() {
        lock.lock()
        acceptedPairs += 1
        lock.unlock()
    }

    func recordPrimingPair() {
        lock.lock()
        primingPairs += 1
        lock.unlock()
    }

    func recordQualifiedPairOutputCompleted() {
        lock.lock()
        completedQualifiedPairs += 1
        lock.unlock()
    }

    func recordBackpressureDrop() {
        lock.lock()
        backpressureDrops += 1
        lock.unlock()
    }

    func recordBoundedDiagnostic(_ key: String, message: String, limit: Int = 8) {
        lock.lock()
        let count = boundedDiagnosticCounts[key, default: 0]
        if count < limit {
            boundedDiagnosticCounts[key] = count + 1
        }
        lock.unlock()
        guard count < limit else { return }
        NSLog("%@", message as NSString)
    }

    /** CPU-side admission wait only; GPU event waits are kept in their own counters. */
    func recordAdmissionWait(nanoseconds: UInt64) {
        guard nanoseconds > 0 else { return }
        lock.lock()
        admissionWaits += 1
        admissionWaitNanosecondsTotal &+= nanoseconds
        lock.unlock()
    }

    func recordProductionGateRelease(latenessNanoseconds: UInt64) {
        lock.lock()
        productionGateSignals += 1
        productionGateLatenessNanosecondsTotal &+= latenessNanoseconds
        productionGateLatenessMaximumNanoseconds = max(
            productionGateLatenessMaximumNanoseconds,
            latenessNanoseconds
        )
        lock.unlock()
    }

    func recordDrawableWait(generated: Bool, nanoseconds: UInt64) {
        lock.lock()
        if generated {
            generatedDrawableWaitSamples += 1
            generatedDrawableWaitNanosecondsTotal &+= nanoseconds
            generatedDrawableWaitMaximumNanoseconds = max(
                generatedDrawableWaitMaximumNanoseconds,
                nanoseconds
            )
        } else {
            realDrawableWaitSamples += 1
            realDrawableWaitNanosecondsTotal &+= nanoseconds
            realDrawableWaitMaximumNanoseconds = max(
                realDrawableWaitMaximumNanoseconds,
                nanoseconds
            )
        }
        lock.unlock()
    }

    func recordSourceAttempt(deltaSeconds: Double?) {
        lock.lock()
        sourceAttempts += 1
        if let deltaSeconds, deltaSeconds.isFinite, deltaSeconds > 0 {
            sourceDeltaSamples += 1
            let nanoseconds = UInt64(min(deltaSeconds * 1_000_000_000.0, Double(UInt64.max)))
            sourceDeltaNanosecondsTotal &+= nanoseconds
            let sampleNanoseconds = Double(nanoseconds)
            if sourceDeltaSamples == 1 {
                sourceDeltaMeanNanoseconds = sampleNanoseconds
                sourceDeltaVarianceNanosecondsSquared = 0.0
            } else {
                let alpha = 0.10
                let difference = sampleNanoseconds - sourceDeltaMeanNanoseconds
                sourceDeltaMeanNanoseconds += alpha * difference
                sourceDeltaVarianceNanosecondsSquared = max(
                    (1.0 - alpha) * (
                        sourceDeltaVarianceNanosecondsSquared
                            + alpha * difference * difference
                    ),
                    0.0
                )
            }
            if deltaSeconds
                > MetallumExtendedProMotionScheduler.maximumInterpolationSourceSampleInterval {
                rawCadenceTooSlowFrames += 1
            }
        }
        lock.unlock()
    }

    func recordGpuDuration(stage: Int, seconds: Double) {
        guard seconds.isFinite, seconds > 0 else { return }
        let nanoseconds = UInt64(min(seconds * 1_000_000_000.0, Double(UInt64.max)))
        lock.lock()
        switch stage {
        case 0:
            rendererGpuSamples += 1
            rendererGpuNanosecondsTotal &+= nanoseconds
        case 1:
            interpolationGpuSamples += 1
            interpolationGpuNanosecondsTotal &+= nanoseconds
        case 2:
            presentationGpuSamples += 1
            presentationGpuNanosecondsTotal &+= nanoseconds
        default:
            break
        }
        lock.unlock()
    }

    func recordRendererReuseWait(nanoseconds: UInt64) {
        lock.lock()
        rendererReuseWaitSamples += 1
        rendererReuseWaitNanosecondsTotal &+= nanoseconds
        lock.unlock()
    }

    func recordPresenterGpuTiming(
        executionNanoseconds: UInt64,
        readyWaitNanoseconds: UInt64?,
        midpointWaitNanoseconds: UInt64?,
        fullSpanSeconds: Double
    ) {
        lock.lock()
        if executionNanoseconds > 0 {
            presentationGpuSamples += 1
            presentationGpuNanosecondsTotal &+= executionNanoseconds
        }
        if let readyWaitNanoseconds {
            presenterReadyWaitSamples += 1
            presenterReadyWaitNanosecondsTotal &+= readyWaitNanoseconds
        }
        if let midpointWaitNanoseconds {
            presenterMidpointWaitSamples += 1
            presenterMidpointWaitNanosecondsTotal &+= midpointWaitNanoseconds
        }
        if fullSpanSeconds.isFinite, fullSpanSeconds > 0 {
            presentationGpuFullSpanSamples += 1
            let span = min(fullSpanSeconds * 1_000_000_000.0, Double(UInt64.max))
            presentationGpuFullSpanNanosecondsTotal &+= UInt64(span)
        }
        lock.unlock()
    }

    func recordGpuTimingProbeMiss() {
        lock.lock()
        gpuTimingProbeMisses += 1
        lock.unlock()
    }

    func recordSchedulerAccepted(fixedPanel: Bool) {
        lock.lock()
        schedulerAcceptedFrames += 1
        if fixedPanel { fixedPanelPairPlans += 1 }
        lock.unlock()
    }

    func recordSchedulerRejection(
        _ rejection: MetallumExtendedProMotionScheduler.InterpolationRejection?
    ) {
        lock.lock()
        switch rejection {
        case .warmingUp:
            schedulerWarmingFrames += 1
        case .realCadenceTooSlow:
            schedulerTooSlowFrames += 1
        case .realCadenceTooFast:
            schedulerTooFastFrames += 1
        case .fixedCadenceMismatch:
            schedulerTooFastFrames += 1
            schedulerFixedCadenceMismatches += 1
        default:
            schedulerWarmingFrames += 1
        }
        lock.unlock()
    }

    func recordCoordinatorRealOnly() {
        lock.lock()
        coordinatorRealOnlyFrames += 1
        lock.unlock()
    }

    func recordInterpolationFailure() {
        lock.lock()
        interpolationFailures += 1
        lock.unlock()
    }

    func recordOutOfOrderPresentation() {
        lock.lock()
        outOfOrderPresentations += 1
        lock.unlock()
    }

    func recordTargetMiss() {
        lock.lock()
        targetMisses += 1
        lock.unlock()
    }

    func recordSourceToRealPresentationLatency(nanoseconds: UInt64) {
        guard collectTimedIntervalPercentiles, nanoseconds > 0 else { return }
        lock.lock()
        if sourceToRealPresentationLatencySampleCount
                < sourceToRealPresentationLatencySamples.count {
            sourceToRealPresentationLatencySamples[sourceToRealPresentationLatencySampleCount]
                = nanoseconds
            sourceToRealPresentationLatencySampleCount += 1
        }
        lock.unlock()
    }

    /**
     * Read-only on-glass cadence attribution. Transition: 1 = G->R, 2 = R->G.
     * Values come only from CAMetalDrawable.presentedTime callbacks.
     */
    func recordTimedInterval(
        seconds: Double,
        targetSeconds: Double,
        meanSlackSeconds: Double,
        transition: Int,
        missed: Bool,
        severe: Bool
    ) {
        guard seconds.isFinite, seconds > 0,
              targetSeconds.isFinite, targetSeconds > 0,
              meanSlackSeconds.isFinite, meanSlackSeconds >= 0 else { return }
        let nanoseconds = UInt64(min(seconds * 1_000_000_000.0, Double(UInt64.max)))
        let targetNanoseconds = UInt64(min(
            targetSeconds * 1_000_000_000.0,
            Double(UInt64.max)
        ))
        let meanSlackNanoseconds = UInt64(min(
            meanSlackSeconds * 1_000_000_000.0,
            Double(UInt64.max)
        ))
        lock.lock()
        timedIntervals += 1
        timedIntervalNanosecondsTotal &+= nanoseconds
        if collectTimedIntervalPercentiles,
           timedIntervalPercentileSampleCount < timedIntervalPercentileSamples.count {
            timedIntervalPercentileSamples[timedIntervalPercentileSampleCount] = nanoseconds
            timedIntervalPercentileSampleCount += 1
        }
        timedTargetNanosecondsTotal &+= targetNanoseconds
        timedMeanSlackNanosecondsTotal &+= meanSlackNanoseconds
        if severe {
            severeLateIntervals += 1
        }
        if seconds > 0.022 {
            intervalsOver22Milliseconds += 1
        }
        switch transition {
        case 1:
            generatedToRealIntervals += 1
            generatedToRealNanosecondsTotal &+= nanoseconds
            if missed { generatedToRealMisses += 1 }
            if severe { severeGeneratedToRealIntervals += 1 }
        case 2:
            realToGeneratedIntervals += 1
            realToGeneratedNanosecondsTotal &+= nanoseconds
            if missed { realToGeneratedMisses += 1 }
            if severe { severeRealToGeneratedIntervals += 1 }
        default:
            break
        }
        let targetHz = 1.0 / targetSeconds
        let distance120 = abs(targetHz - 120.0)
        let distance80 = abs(targetHz - 80.0)
        let distance60 = abs(targetHz - 60.0)
        if distance120 <= distance80, distance120 <= distance60 {
            target120Intervals += 1
        } else if distance80 <= distance60 {
            target80Intervals += 1
        } else {
            target60Intervals += 1
        }
        lock.unlock()
    }

    func resetTimedIntervalPercentileWindow() {
        lock.lock()
        timedIntervalPercentileSampleCount = 0
        sourceToRealPresentationLatencySampleCount = 0
        lock.unlock()
    }

    func timedIntervalPercentileNanoseconds(_ percentile: Int32) -> UInt64 {
        guard collectTimedIntervalPercentiles, percentile > 0, percentile <= 100 else {
            return 0
        }
        lock.lock()
        let count = timedIntervalPercentileSampleCount
        let samples = Array(timedIntervalPercentileSamples.prefix(count))
        lock.unlock()
        guard !samples.isEmpty else { return 0 }
        let sorted = samples.sorted()
        let rank = max(Int(ceil(Double(sorted.count) * Double(percentile) / 100.0)), 1)
        return sorted[min(rank - 1, sorted.count - 1)]
    }

    func sourceToRealPresentationLatencyPercentileNanoseconds(_ percentile: Int32) -> UInt64 {
        guard collectTimedIntervalPercentiles, percentile > 0, percentile <= 100 else {
            return 0
        }
        lock.lock()
        let count = sourceToRealPresentationLatencySampleCount
        let samples = Array(sourceToRealPresentationLatencySamples.prefix(count))
        lock.unlock()
        guard !samples.isEmpty else { return 0 }
        let sorted = samples.sorted()
        let rank = max(Int(ceil(Double(sorted.count) * Double(percentile) / 100.0)), 1)
        return sorted[min(rank - 1, sorted.count - 1)]
    }

    func recordRetargetBoundary() {
        lock.lock()
        retargetBoundaryIntervals += 1
        lock.unlock()
    }

    func recordGeneratedPresentation() {
        lock.lock()
        generatedPresentations += 1
        lock.unlock()
    }

    func recordRealPresentation() {
        lock.lock()
        realPresentations += 1
        lock.unlock()
    }

    func recordRealOnlyPresentation() {
        lock.lock()
        realOnlyPresentations += 1
        lock.unlock()
    }

    /** Aggregate compatibility counter; admission consumes the typed counters below. */
    func recordLateGeneratedDrop() {
        lock.lock()
        droppedGeneratedLate += 1
        lock.unlock()
    }

    func recordGeneratedDeadlineMiss(_ stage: GeneratedDeadlineStage) {
        lock.lock()
        generatedDeadlineMissCounts.record(stage)
        lock.unlock()
    }

    func recordGeneratedPresentationFailure() {
        lock.lock()
        generatedPresentationFailures += 1
        lock.unlock()
    }

    func recordProductionStalePacingPlanDrop() {
        lock.lock()
        productionStalePlanFailures += 1
        lock.unlock()
    }

    func recordProductionAdmissionFailure() {
        lock.lock()
        productionAdmissionFailures += 1
        lock.unlock()
    }

    func recordGeneratedPresenterGpuFailure() {
        lock.lock()
        generatedPresenterGpuFailures += 1
        lock.unlock()
    }

    func recordProductionSetupFailure() {
        lock.lock()
        productionSetupFailures += 1
        lock.unlock()
    }

    func recordSourceProducerGpuFailure() {
        lock.lock()
        sourceProducerGpuFailures += 1
        lock.unlock()
    }

    func recordMandatoryRealPresentationFailure() {
        lock.lock()
        mandatoryRealPresentationFailures += 1
        lock.unlock()
    }

    func recordHistogramBuckets(_ count: Int) {
        lock.lock()
        maximumHistogramBuckets = max(maximumHistogramBuckets, count)
        lock.unlock()
    }

    func snapshot() -> Snapshot {
        lock.lock()
        defer { lock.unlock() }
        return Snapshot(
            acceptedPairs: acceptedPairs,
            primingPairs: primingPairs,
            completedQualifiedPairs: completedQualifiedPairs,
            generatedPresentations: generatedPresentations,
            realPresentations: realPresentations,
            realOnlyPresentations: realOnlyPresentations,
            droppedGeneratedLate: droppedGeneratedLate,
            generatedDeadlineMissCounts: generatedDeadlineMissCounts,
            generatedPresentationFailures: generatedPresentationFailures,
            productionStalePlanFailures: productionStalePlanFailures,
            productionAdmissionFailures: productionAdmissionFailures,
            generatedPresenterGpuFailures: generatedPresenterGpuFailures,
            productionSetupFailures: productionSetupFailures,
            sourceProducerGpuFailures: sourceProducerGpuFailures,
            mandatoryRealPresentationFailures: mandatoryRealPresentationFailures,
            backpressureDrops: backpressureDrops,
            sourceAttempts: sourceAttempts,
            schedulerAcceptedFrames: schedulerAcceptedFrames,
            schedulerWarmingFrames: schedulerWarmingFrames,
            schedulerTooSlowFrames: schedulerTooSlowFrames,
            schedulerTooFastFrames: schedulerTooFastFrames,
            fixedPanelPairPlans: fixedPanelPairPlans,
            schedulerFixedCadenceMismatches: schedulerFixedCadenceMismatches,
            coordinatorRealOnlyFrames: coordinatorRealOnlyFrames,
            interpolationFailures: interpolationFailures,
            rawCadenceTooSlowFrames: rawCadenceTooSlowFrames,
            sourceDeltaSamples: sourceDeltaSamples,
            sourceDeltaNanosecondsTotal: sourceDeltaNanosecondsTotal,
            sourceDeltaMeanNanoseconds: Self.saturatedUInt64(sourceDeltaMeanNanoseconds),
            sourceDeltaStdDevNanoseconds: Self.saturatedUInt64(
                sourceDeltaVarianceNanosecondsSquared.squareRoot()
            ),
            rendererGpuSamples: rendererGpuSamples,
            rendererGpuNanosecondsTotal: rendererGpuNanosecondsTotal,
            interpolationGpuSamples: interpolationGpuSamples,
            interpolationGpuNanosecondsTotal: interpolationGpuNanosecondsTotal,
            presentationGpuSamples: presentationGpuSamples,
            presentationGpuNanosecondsTotal: presentationGpuNanosecondsTotal,
            presentationGpuFullSpanSamples: presentationGpuFullSpanSamples,
            presentationGpuFullSpanNanosecondsTotal: presentationGpuFullSpanNanosecondsTotal,
            presenterReadyWaitSamples: presenterReadyWaitSamples,
            presenterReadyWaitNanosecondsTotal: presenterReadyWaitNanosecondsTotal,
            presenterMidpointWaitSamples: presenterMidpointWaitSamples,
            presenterMidpointWaitNanosecondsTotal: presenterMidpointWaitNanosecondsTotal,
            rendererReuseWaitSamples: rendererReuseWaitSamples,
            rendererReuseWaitNanosecondsTotal: rendererReuseWaitNanosecondsTotal,
            gpuTimingProbeMisses: gpuTimingProbeMisses,
            outOfOrderPresentations: outOfOrderPresentations,
            targetMisses: targetMisses,
            timedIntervals: timedIntervals,
            timedIntervalNanosecondsTotal: timedIntervalNanosecondsTotal,
            generatedToRealIntervals: generatedToRealIntervals,
            generatedToRealNanosecondsTotal: generatedToRealNanosecondsTotal,
            generatedToRealMisses: generatedToRealMisses,
            realToGeneratedIntervals: realToGeneratedIntervals,
            realToGeneratedNanosecondsTotal: realToGeneratedNanosecondsTotal,
            realToGeneratedMisses: realToGeneratedMisses,
            target120Intervals: target120Intervals,
            target80Intervals: target80Intervals,
            target60Intervals: target60Intervals,
            intervalsOver22Milliseconds: intervalsOver22Milliseconds,
            timedTargetNanosecondsTotal: timedTargetNanosecondsTotal,
            timedMeanSlackNanosecondsTotal: timedMeanSlackNanosecondsTotal,
            severeLateIntervals: severeLateIntervals,
            retargetBoundaryIntervals: retargetBoundaryIntervals,
            admissionWaits: admissionWaits,
            admissionWaitNanosecondsTotal: admissionWaitNanosecondsTotal,
            severeGeneratedToRealIntervals: severeGeneratedToRealIntervals,
            severeRealToGeneratedIntervals: severeRealToGeneratedIntervals,
            productionGateSignals: productionGateSignals,
            productionGateLatenessNanosecondsTotal: productionGateLatenessNanosecondsTotal,
            productionGateLatenessMaximumNanoseconds: productionGateLatenessMaximumNanoseconds,
            generatedDrawableWaitSamples: generatedDrawableWaitSamples,
            generatedDrawableWaitNanosecondsTotal: generatedDrawableWaitNanosecondsTotal,
            generatedDrawableWaitMaximumNanoseconds: generatedDrawableWaitMaximumNanoseconds,
            realDrawableWaitSamples: realDrawableWaitSamples,
            realDrawableWaitNanosecondsTotal: realDrawableWaitNanosecondsTotal,
            realDrawableWaitMaximumNanoseconds: realDrawableWaitMaximumNanoseconds,
            maximumHistogramBuckets: maximumHistogramBuckets
        )
    }
}

/**
 * Read-only HUD counter. This is deliberately the on-screen presentation
 * counter populated by CAMetalDrawable.addPresentedHandler, not the number of
 * accepted pairs, interpolation encodes, or submitted command buffers.
 */
@_cdecl("metallum_frame_interpolation_presented_generated_count_v1")
public func metallum_frame_interpolation_presented_generated_count_v1() -> UInt64 {
    UInt64(max(MetallumFrameInterpolationTelemetry.shared.snapshot().generatedPresentations, 0))
}

/**
 * Selector-based read-only transport telemetry for the live FI benchmark.
 *
 * These are process-lifetime counters.  The benchmark takes two snapshots and
 * reports their deltas; no per-frame packet, allocation, or CPU readback is
 * introduced by this diagnostic ABI.
 *
 * 0 accepted pairs, 1 generated presentations, 2 real presentations,
 * 3 generated frames dropped late, 4 admission backpressure drops,
 * 5 source attempts, 6 scheduler-accepted sources, 7 scheduler warm-up,
 * 8 too-slow cadence, 9 too-fast/fixed mismatch, 10 coordinator real-only,
 * 11 interpolation failures, 12 raw source deltas slower than 30 FPS,
 * 13 accumulated source-delta nanoseconds, 14 valid source-delta samples,
 * 15 out-of-order on-glass callbacks, 16 missed presentation targets,
 * 17 timed intervals, 18 timed interval nanoseconds, 19 G->R intervals,
 * 20 G->R nanoseconds, 21 G->R misses, 22 R->G intervals,
 * 23 R->G nanoseconds, 24 R->G misses, 25/26/27 target 120/80/60 counts,
 * 28 intervals longer than 22 ms, 29 exact target interval nanoseconds,
 * 30 aggregate hardware-derived mean slack nanoseconds,
 * 31 severe same-target late intervals, 32 target-transition boundaries,
 * 33 bounded admission waits, 34 accumulated admission-wait nanoseconds,
 * 35/36 severe G->R/R->G intervals, 37 gate releases, 38/39 gate lateness
 * total/maximum, 40/41/42 generated drawable wait samples/total/maximum,
 * 43/44/45 real drawable wait samples/total/maximum,
 * 46 ordinary real-only drawable presentations; 47/48 renderer GPU sample
 * count/total ns, 49/50 MetalFX FI GPU sample count/total ns, 51/52 output
 * sampled presenter-execution GPU count/total ns, 53/54 source cadence EMA
 * mean/stddev ns, 55/56 source-ring reuse wait count/total ns, 57/58 presenter
 * ready wait count/total ns, 59/60 midpoint wait count/total ns, 61/62 full
 * presenter span count/total ns, 63 failed or unavailable probe samples,
 * 64 reset/priming MetalFX history encodes, 65 pure generated deadline misses,
 * 66 generated-presentation failures, 67 stale production-plan failures,
 * 68 production reservation failures, 69 generated-presenter GPU failures,
 * 70 production setup failures, 71 source-producer GPU failures, and
 * 72 mandatory-real presentation failures, and 73 completed qualified FI
 * output signals (MetalFX wrote the generated texture; not an on-glass present).
 */
@_cdecl("metallum_frame_interpolation_telemetry_counter_v1")
public func metallum_frame_interpolation_telemetry_counter_v1(_ selector: Int32) -> UInt64 {
    let snapshot = MetallumFrameInterpolationTelemetry.shared.snapshot()
    let value: Int
    switch selector {
    case 0: value = snapshot.acceptedPairs
    case 1: value = snapshot.generatedPresentations
    case 2: value = snapshot.realPresentations
    case 3: value = snapshot.droppedGeneratedLate
    case 4: value = snapshot.backpressureDrops
    case 5: value = snapshot.sourceAttempts
    case 6: value = snapshot.schedulerAcceptedFrames
    case 7: value = snapshot.schedulerWarmingFrames
    case 8: value = snapshot.schedulerTooSlowFrames
    case 9: value = snapshot.schedulerTooFastFrames
    case 10: value = snapshot.coordinatorRealOnlyFrames
    case 11: value = snapshot.interpolationFailures
    case 12: value = snapshot.rawCadenceTooSlowFrames
    case 13: return snapshot.sourceDeltaNanosecondsTotal
    case 14: value = snapshot.sourceDeltaSamples
    case 15: value = snapshot.outOfOrderPresentations
    case 16: value = snapshot.targetMisses
    case 17: value = snapshot.timedIntervals
    case 18: return snapshot.timedIntervalNanosecondsTotal
    case 19: value = snapshot.generatedToRealIntervals
    case 20: return snapshot.generatedToRealNanosecondsTotal
    case 21: value = snapshot.generatedToRealMisses
    case 22: value = snapshot.realToGeneratedIntervals
    case 23: return snapshot.realToGeneratedNanosecondsTotal
    case 24: value = snapshot.realToGeneratedMisses
    case 25: value = snapshot.target120Intervals
    case 26: value = snapshot.target80Intervals
    case 27: value = snapshot.target60Intervals
    case 28: value = snapshot.intervalsOver22Milliseconds
    case 29: return snapshot.timedTargetNanosecondsTotal
    case 30: return snapshot.timedMeanSlackNanosecondsTotal
    case 31: value = snapshot.severeLateIntervals
    case 32: value = snapshot.retargetBoundaryIntervals
    case 33: value = snapshot.admissionWaits
    case 34: return snapshot.admissionWaitNanosecondsTotal
    case 35: value = snapshot.severeGeneratedToRealIntervals
    case 36: value = snapshot.severeRealToGeneratedIntervals
    case 37: value = snapshot.productionGateSignals
    case 38: return snapshot.productionGateLatenessNanosecondsTotal
    case 39: return snapshot.productionGateLatenessMaximumNanoseconds
    case 40: value = snapshot.generatedDrawableWaitSamples
    case 41: return snapshot.generatedDrawableWaitNanosecondsTotal
    case 42: return snapshot.generatedDrawableWaitMaximumNanoseconds
    case 43: value = snapshot.realDrawableWaitSamples
    case 44: return snapshot.realDrawableWaitNanosecondsTotal
    case 45: return snapshot.realDrawableWaitMaximumNanoseconds
    case 46: value = snapshot.realOnlyPresentations
    case 47: value = snapshot.rendererGpuSamples
    case 48: return snapshot.rendererGpuNanosecondsTotal
    case 49: value = snapshot.interpolationGpuSamples
    case 50: return snapshot.interpolationGpuNanosecondsTotal
    case 51: value = snapshot.presentationGpuSamples
    case 52: return snapshot.presentationGpuNanosecondsTotal
    case 53: return snapshot.sourceDeltaMeanNanoseconds
    case 54: return snapshot.sourceDeltaStdDevNanoseconds
    case 55: value = snapshot.rendererReuseWaitSamples
    case 56: return snapshot.rendererReuseWaitNanosecondsTotal
    case 57: value = snapshot.presenterReadyWaitSamples
    case 58: return snapshot.presenterReadyWaitNanosecondsTotal
    case 59: value = snapshot.presenterMidpointWaitSamples
    case 60: return snapshot.presenterMidpointWaitNanosecondsTotal
    case 61: value = snapshot.presentationGpuFullSpanSamples
    case 62: return snapshot.presentationGpuFullSpanNanosecondsTotal
    case 63: value = snapshot.gpuTimingProbeMisses
    case 64: value = snapshot.primingPairs
    case 65: value = snapshot.generatedDeadlineMisses
    case 66: value = snapshot.generatedPresentationFailures
    case 67: value = snapshot.productionStalePlanFailures
    case 68: value = snapshot.productionAdmissionFailures
    case 69: value = snapshot.generatedPresenterGpuFailures
    case 70: value = snapshot.productionSetupFailures
    case 71: value = snapshot.sourceProducerGpuFailures
    case 72: value = snapshot.mandatoryRealPresentationFailures
    case 73: value = snapshot.completedQualifiedPairs
    default: return 0
    }
    return UInt64(max(value, 0))
}

/** Resets only the fixed-size, Tier-B on-glass interval sample window. */
@_cdecl("metallum_frame_interpolation_timed_interval_percentiles_reset_v1")
public func metallum_frame_interpolation_timed_interval_percentiles_reset_v1() {
    MetallumFrameInterpolationTelemetry.shared.resetTimedIntervalPercentileWindow()
}

/** Returns a nearest-rank on-glass interval percentile in nanoseconds. */
@_cdecl("metallum_frame_interpolation_timed_interval_percentile_v1")
public func metallum_frame_interpolation_timed_interval_percentile_v1(
    _ percentile: Int32
) -> UInt64 {
    MetallumFrameInterpolationTelemetry.shared.timedIntervalPercentileNanoseconds(percentile)
}

/** Returns a source-ready-to-real-on-glass latency percentile in nanoseconds. */
@_cdecl("metallum_frame_interpolation_source_present_latency_percentile_v1")
public func metallum_frame_interpolation_source_present_latency_percentile_v1(
    _ percentile: Int32
) -> UInt64 {
    MetallumFrameInterpolationTelemetry.shared
        .sourceToRealPresentationLatencyPercentileNanoseconds(percentile)
}

/**
 * One lock-consistent snapshot for adaptive policy and the resolution HUD.
 * Output fields are stable UInt64 slots; Java owns and reuses the destination
 * memory so this call adds neither a per-frame allocation nor 50+ FFI calls.
 * Fields: renderer GPU count/ns, FI GPU count/ns, output GPU count/ns,
 * source mean/stddev ns, generated/real/real-only presented counts,
 * target misses/timed intervals, backpressure drops, admission waits/ns,
 * late generated drops, generated drawable wait count/ns, real drawable
 * wait count/ns, generated deadline misses, generated presentation failures,
 * stale-plan failures, admission failures, generated-presenter GPU failures,
 * and FI interpolation GPU failures (fields 21-26); then production setup
 * failures, source-producer command-buffer GPU failures, and mandatory-real
 * presentation failures (fields 27-29).
 */
@_cdecl("metallum_frame_interpolation_adaptive_snapshot_v1")
public func metallum_frame_interpolation_adaptive_snapshot_v1(
    _ destination: UnsafeMutablePointer<UInt64>?
) -> Int32 {
    guard let destination else { return -1 }
    let snapshot = MetallumFrameInterpolationTelemetry.shared.snapshot()
    destination[0] = UInt64(max(snapshot.rendererGpuSamples, 0))
    destination[1] = snapshot.rendererGpuNanosecondsTotal
    destination[2] = UInt64(max(snapshot.interpolationGpuSamples, 0))
    destination[3] = snapshot.interpolationGpuNanosecondsTotal
    destination[4] = UInt64(max(snapshot.presentationGpuSamples, 0))
    destination[5] = snapshot.presentationGpuNanosecondsTotal
    destination[6] = snapshot.sourceDeltaMeanNanoseconds
    destination[7] = snapshot.sourceDeltaStdDevNanoseconds
    destination[8] = UInt64(max(snapshot.generatedPresentations, 0))
    destination[9] = UInt64(max(snapshot.realPresentations, 0))
    destination[10] = UInt64(max(snapshot.realOnlyPresentations, 0))
    destination[11] = UInt64(max(snapshot.targetMisses, 0))
    destination[12] = UInt64(max(snapshot.timedIntervals, 0))
    destination[13] = UInt64(max(snapshot.backpressureDrops, 0))
    destination[14] = UInt64(max(snapshot.admissionWaits, 0))
    destination[15] = snapshot.admissionWaitNanosecondsTotal
    destination[16] = UInt64(max(snapshot.droppedGeneratedLate, 0))
    destination[17] = UInt64(max(snapshot.generatedDrawableWaitSamples, 0))
    destination[18] = snapshot.generatedDrawableWaitNanosecondsTotal
    destination[19] = UInt64(max(snapshot.realDrawableWaitSamples, 0))
    destination[20] = snapshot.realDrawableWaitNanosecondsTotal
    destination[21] = UInt64(max(snapshot.generatedDeadlineMisses, 0))
    destination[22] = UInt64(max(snapshot.generatedPresentationFailures, 0))
    destination[23] = UInt64(max(snapshot.productionStalePlanFailures, 0))
    destination[24] = UInt64(max(snapshot.productionAdmissionFailures, 0))
    destination[25] = UInt64(max(snapshot.generatedPresenterGpuFailures, 0))
    destination[26] = UInt64(max(snapshot.interpolationFailures, 0))
    destination[27] = UInt64(max(snapshot.productionSetupFailures, 0))
    destination[28] = UInt64(max(snapshot.sourceProducerGpuFailures, 0))
    destination[29] = UInt64(max(snapshot.mandatoryRealPresentationFailures, 0))
    return 1
}
