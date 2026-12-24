import AppKit
import Darwin
import Foundation
import Metal
import QuartzCore

/**
 * Immutable AppKit display contract captured on the main thread.
 *
 * `minimumRefreshInterval` is the fastest display interval and
 * `maximumRefreshInterval` is the slowest interval accepted by Adaptive-Sync.
 * They are intentionally kept separate from `maximumFramesPerSecond`: system
 * policy can alter the usable interval range without changing the panel's
 * advertised maximum.
 */
struct MetallumDisplayTimingSnapshot: Sendable {
    static let unavailable = MetallumDisplayTimingSnapshot(
        displayID: 0,
        maximumFramesPerSecond: 0,
        minimumRefreshInterval: 0,
        maximumRefreshInterval: 0,
        displayUpdateGranularity: 0,
        lastDisplayUpdateTimestamp: 0,
        fullscreen: false,
        isBuiltin: false
    )

    let displayID: UInt32
    let maximumFramesPerSecond: Int
    let minimumRefreshInterval: Double
    let maximumRefreshInterval: Double
    let displayUpdateGranularity: Double
    let lastDisplayUpdateTimestamp: Double
    let fullscreen: Bool
    let isBuiltin: Bool

    var isValid: Bool {
        maximumFramesPerSecond > 0
            && minimumRefreshInterval.isFinite
            && maximumRefreshInterval.isFinite
            && minimumRefreshInterval > 0
            && maximumRefreshInterval >= minimumRefreshInterval
    }

    var supportsVariableRefreshRate: Bool {
        isValid && maximumRefreshInterval - minimumRefreshInterval > 0.000_001
    }

    var adaptiveSchedulingActive: Bool {
        supportsVariableRefreshRate && fullscreen
    }

    func hasSameSchedulingContract(as other: MetallumDisplayTimingSnapshot) -> Bool {
        displayID == other.displayID
            && maximumFramesPerSecond == other.maximumFramesPerSecond
            && abs(minimumRefreshInterval - other.minimumRefreshInterval) < 0.000_001
            && abs(maximumRefreshInterval - other.maximumRefreshInterval) < 0.000_001
            && abs(displayUpdateGranularity - other.displayUpdateGranularity) < 0.000_001
            && fullscreen == other.fullscreen
    }
}

/** Monotonic nanosecond clock shared by render, interpolation and pacing code. */
enum MetallumMonotonicClock {
    private static let timebase: mach_timebase_info_data_t = {
        var info = mach_timebase_info_data_t()
        mach_timebase_info(&info)
        return info
    }()

    static func nowNanoseconds() -> UInt64 {
        let ticks = mach_absolute_time()
        return UInt64(
            Double(ticks) * Double(timebase.numer) / Double(timebase.denom)
        )
    }

    static func machTicks(forNanoseconds nanoseconds: UInt64) -> UInt64 {
        UInt64(
            Double(nanoseconds) * Double(timebase.denom) / Double(timebase.numer)
        )
    }
}

/**
 * Absolute Mach-time timer used only by the dedicated FI presentation worker.
 * Metal presentation itself remains asynchronous.  The timer never runs on
 * the Java render thread and never holds a renderer/coordinator lock.
 */
final class MetallumPrecisionDeadlineTimer: @unchecked Sendable {
    private let timerQueue: Int32

    init() {
        timerQueue = kqueue()
    }

    deinit {
        if timerQueue >= 0 {
            close(timerQueue)
        }
    }

    @discardableResult
    func wait(untilNanoseconds deadlineNanoseconds: UInt64) -> Bool {
        if MetallumMonotonicClock.nowNanoseconds() >= deadlineNanoseconds {
            return true
        }

        let deadlineTicks = MetallumMonotonicClock.machTicks(
            forNanoseconds: deadlineNanoseconds
        )
        if timerQueue < 0 {
            return mach_wait_until(deadlineTicks) == KERN_SUCCESS
        }

        var timerEvent = kevent64_s()
        timerEvent.ident = 1
        timerEvent.filter = Int16(EVFILT_TIMER)
        timerEvent.flags = UInt16(EV_ADD | EV_ONESHOT | EV_ENABLE)
        timerEvent.fflags = UInt32(
            NOTE_CRITICAL | NOTE_LEEWAY | NOTE_MACHTIME | NOTE_ABSOLUTE
        )
        timerEvent.data = Int64(min(deadlineTicks, UInt64(Int64.max)))
        // Keep timer coalescing leeway at zero for the real-frame midpoint.
        timerEvent.ext.1 = 0

        var eventOut = kevent64_s()
        var timeout = timespec(tv_sec: 0, tv_nsec: 100_000_000)
        while MetallumMonotonicClock.nowNanoseconds() < deadlineNanoseconds {
            let result = kevent64(
                timerQueue,
                &timerEvent,
                1,
                &eventOut,
                1,
                0,
                &timeout
            )
            if result > 0 {
                return true
            }
            if result < 0 && errno != EINTR {
                return mach_wait_until(deadlineTicks) == KERN_SUCCESS
            }
        }
        return true
    }
}

/**
 * Shared adaptive scheduler for both the ordinary real-only presenter and the
 * MetalFX generated/real presenter.
 *
 * The scheduler changes presentation timing only.  It never changes render
 * dimensions, scaler presets, HDR values, texture formats or image contents.
 */
final class MetallumExtendedProMotionScheduler: @unchecked Sendable {
    enum PlanValidation: Equatable {
        case current
        case staleDisplayPlan
        case displaySyncUnavailable
        case schedulerDisabled
    }

    enum Mode: String, Sendable {
        case unmanaged
        case fixedRefresh
        case adaptiveRefresh
    }

    enum PresentationKind: UInt8, Sendable {
        case realOnly = 0
        case generated = 1
        case interpolatedReal = 2
    }

    enum InterpolationRejection: String, Sendable {
        case disabled
        case displayUnavailable
        case displaySyncDisabled
        case warmingUp
        case realCadenceTooFast
        case realCadenceTooSlow
        case fixedCadenceMismatch
        case awaitingSteadyThirty
    }

    struct Plan: Sendable {
        let displayGeneration: UInt64
        let mode: Mode
        /** On-glass cadence target used by telemetry and pair scheduling. */
        let presentationIntervalSeconds: Double
        let targetFramesPerSecond: Double
        /** Lower bound on how long the previous drawable remains visible. */
        let minimumPresentationDurationSeconds: Double
        let useTimedPresentation: Bool
        let usesDisplayAlignedPairCadence: Bool

        var requiresProductionMidpointGate: Bool {
            useTimedPresentation && !usesDisplayAlignedPairCadence
        }
    }

    struct InterpolationDecision: Sendable {
        let plan: Plan?
        let rejection: InterpolationRejection?
        let schedulesGeneratedFrame: Bool
        /** Sequential source history may be encoded while presentation stays real-only. */
        let historyEligible: Bool
        /** Rolling arithmetic source window used to admit history cadence. */
        let sourceHistoryWindowSampleCount: Int
        let sourceHistoryWindowMeanIntervalSeconds: Double
        let adaptiveSchedulingActive: Bool
        let sourceHistoryCadenceArmed: Bool

        init(
            plan: Plan?,
            rejection: InterpolationRejection?,
            schedulesGeneratedFrame: Bool? = nil,
            historyEligible: Bool = false,
            sourceHistoryWindowSampleCount: Int = 0,
            sourceHistoryWindowMeanIntervalSeconds: Double = 0,
            adaptiveSchedulingActive: Bool = false,
            sourceHistoryCadenceArmed: Bool = false
        ) {
            self.plan = plan
            self.rejection = rejection
            self.schedulesGeneratedFrame = schedulesGeneratedFrame ?? (plan != nil)
            self.historyEligible = historyEligible
            self.sourceHistoryWindowSampleCount = sourceHistoryWindowSampleCount
            self.sourceHistoryWindowMeanIntervalSeconds = sourceHistoryWindowMeanIntervalSeconds
            self.adaptiveSchedulingActive = adaptiveSchedulingActive
            self.sourceHistoryCadenceArmed = sourceHistoryCadenceArmed
        }
    }

    /**
     * One immutable observation from CAMetalDrawable's presented callback.
     * Coordinator policy may consume it after the scheduler lock is released;
     * command-buffer completion and CPU submission time never enter this ABI.
     */
    struct OnGlassPresentationFeedback: Sendable {
        let presentedTimeSeconds: Double
        let currentGeneration: Bool
        let validTimestamp: Bool
        let trackedPresentation: Bool
        let comparableFiInterval: Bool
        let unexpectedFiTransition: Bool
        let targetMissed: Bool
        let severeLate: Bool
        let outOfOrder: Bool
        let retargetBoundary: Bool
    }

    struct PanelEndpoint: Sendable {
        let nanoseconds: UInt64
        let kind: UInt8
        let displayGeneration: UInt64
    }

    struct Snapshot: Sendable {
        let enabled: Bool
        let displayGeneration: UInt64
        let display: MetallumDisplayTimingSnapshot
        let mode: Mode
        let targetFramesPerSecond: Double
        let timedPresentationRequests: UInt64
        let plainPresentationRequests: UInt64
        let presentedRealOnly: UInt64
        let presentedGenerated: UInt64
        let presentedInterpolatedReal: UInt64
        let skippedPresentations: UInt64
        let stalePresentationCallbacks: UInt64
        let outOfOrderPresentations: UInt64
        let targetMisses: UInt64
        let retargetBoundaries: UInt64
        let rateTransitions: UInt64
        /** Callback interval totals are cumulative only within this reset epoch. */
        let presentedIntervalEpoch: UInt64
        let presentedIntervalSampleCount: UInt64
        let presentedIntervalSumSeconds: Double
        let lastPresentedTimeSeconds: Double
        let meanPresentedIntervalSeconds: Double
        let presentationIntervals: [UInt64]
        let recentPresentationKinds: [UInt8]
        let panelEndpointSamples: UInt64
        let panelEndpointDiscards: UInt64
        let lastPanelEndpointDiscardTime: UInt64
        let panelEndpoints: [PanelEndpoint]

        var report: [String: Any] {
            let bucketCount = Set(presentationIntervals.map { ($0 + 125_000) / 250_000 }).count
            var payload: [String: Any] = [
                "enabled": enabled,
                "mode": mode.rawValue,
                "display_generation": displayGeneration,
                "display_id": display.displayID,
                "display_maximum_fps": display.maximumFramesPerSecond,
                "display_minimum_refresh_hz": display.maximumRefreshInterval > 0
                    ? 1.0 / display.maximumRefreshInterval : 0.0,
                "display_minimum_interval_ms": display.minimumRefreshInterval * 1_000.0,
                "display_maximum_interval_ms": display.maximumRefreshInterval * 1_000.0,
                "display_update_granularity_ms": display.displayUpdateGranularity * 1_000.0,
                "display_last_update_timestamp": display.lastDisplayUpdateTimestamp,
                "fullscreen": display.fullscreen,
                "display_is_builtin": display.isBuiltin,
                "variable_refresh_supported": display.supportsVariableRefreshRate,
                "adaptive_scheduling_active": display.adaptiveSchedulingActive,
                "target_presented_fps": targetFramesPerSecond,
                "timed_present_requests": timedPresentationRequests,
                "plain_present_requests": plainPresentationRequests,
                "presented_real_only": presentedRealOnly,
                "presented_generated": presentedGenerated,
                "presented_interpolated_real": presentedInterpolatedReal,
                "skipped_presentations": skippedPresentations,
                "stale_presentation_callbacks": stalePresentationCallbacks,
                "out_of_order_presentations": outOfOrderPresentations,
                "target_misses": targetMisses,
                "retarget_boundaries": retargetBoundaries,
                "rate_transitions": rateTransitions,
                // Actual drawable presentedTime samples, independent of the
                // legacy GPU report's CPU submission `present_interval_ms`.
                "on_panel_interval_epoch": presentedIntervalEpoch,
                "on_panel_interval_samples": presentedIntervalSampleCount,
                "on_panel_interval_sum_seconds": presentedIntervalSumSeconds,
                "on_panel_last_presented_time_seconds": lastPresentedTimeSeconds,
                "mean_present_interval_ms": meanPresentedIntervalSeconds * 1_000.0,
                "presentation_interval_histogram_buckets": bucketCount
            ]
            if MetallumExtendedProMotionScheduler.exportsPanelIntervals {
                // Ends at on_panel_interval_samples in the current epoch, allowing
                // offline consumers to use only intervals covered by two reports.
                payload["on_panel_recent_intervals_ns"] = presentationIntervals
                payload["on_panel_recent_interval_end_kinds"] = recentPresentationKinds
                payload["on_panel_endpoint_samples"] = panelEndpointSamples
                payload["on_panel_endpoint_discards"] = panelEndpointDiscards
                payload["on_panel_last_discard_mono_ns"] = lastPanelEndpointDiscardTime
                payload["on_panel_recent_endpoints"] = panelEndpoints.map {
                    [$0.nanoseconds, UInt64($0.kind), $0.displayGeneration]
                }
            }
            return payload
        }
    }

    private struct CadenceEstimator {
        private static let admissionWindowSize = 16

        private(set) var sampleCount = 0
        private(set) var mean = 0.0
        private(set) var deviation = 0.0
        private var admissionWindow = [Double](
            repeating: 0,
            count: CadenceEstimator.admissionWindowSize
        )
        private var admissionWindowCount = 0
        private var admissionWindowCursor = 0
        private var admissionWindowSum = 0.0

        var admissionWindowSampleCount: Int {
            admissionWindowCount
        }

        mutating func reset() {
            sampleCount = 0
            mean = 0
            deviation = 0
            admissionWindowCount = 0
            admissionWindowCursor = 0
            admissionWindowSum = 0
        }

        @discardableResult
        mutating func observe(_ sample: Double, range: ClosedRange<Double>) -> Bool {
            guard sample.isFinite, range.contains(sample) else { return false }
            if admissionWindowCount == Self.admissionWindowSize {
                admissionWindowSum -= admissionWindow[admissionWindowCursor]
            } else {
                admissionWindowCount += 1
            }
            admissionWindow[admissionWindowCursor] = sample
            admissionWindowSum += sample
            admissionWindowCursor = (admissionWindowCursor + 1) % Self.admissionWindowSize
            if sampleCount == 0 {
                mean = sample
                deviation = 0
                sampleCount = 1
                return true
            }

            let error = sample - mean
            // Slowdowns receive more weight so the scheduler lowers its target
            // before repeated missed presents.  Speedups require sustained
            // evidence and are deliberately approached more slowly.
            let alpha = error > 0 ? 0.28 : 0.12
            mean += alpha * error
            deviation += 0.18 * (abs(error) - deviation)
            if sampleCount < Int.max {
                sampleCount += 1
            }
            return true
        }

        /** Arithmetic source-rate estimate without the EMA's deliberate late-sample bias. */
        var admissionMean: Double {
            admissionWindowCount > 0
                ? admissionWindowSum / Double(admissionWindowCount) : 0
        }

        var hasStableThirtyFps: Bool {
            // The slow Spatial tier uses a whole sustained window. A mean
            // near 30 alone could instead be alternating short/long sources.
            guard admissionWindowCount == Self.admissionWindowSize,
                  (1.0 / 30.6...1.0 / 29.4).contains(admissionMean) else { return false }
            var isolatedWakeError = false
            for interval in admissionWindow {
                let error = abs(interval - MetallumExtendedProMotionScheduler.steadyThirtySourceInterval)
                guard error > 0.004 else { continue }
                // One late or early software-limiter wake can occupy the
                // rolling window for half a second. Keep the exact cadence
                // through it only if the other 15 samples fit tightly.
                guard !isolatedWakeError, error <= 0.008 else { return false }
                isolatedWakeError = true
            }
            return true
        }

        var canHoldReducedSteadyThirty: Bool {
            // A confirmed stream may cross the strict admission mean locally,
            // but four medium wake errors are still the most we may retain.
            guard admissionWindowCount == Self.admissionWindowSize,
                  (1.0 / 31.5...1.0 / 28.5).contains(admissionMean) else { return false }
            var mediumWakeErrors = 0
            for interval in admissionWindow {
                let error = abs(interval - MetallumExtendedProMotionScheduler.steadyThirtySourceInterval)
                guard error <= 0.008 else { return false }
                if error > 0.004 {
                    mediumWakeErrors += 1
                    guard mediumWakeErrors <= 4 else { return false }
                }
            }
            return true
        }

        var sustainableInterval: Double {
            guard sampleCount > 0 else { return 0 }
            // Keep a small jitter reserve without turning a single spike into
            // a permanent low-rate mode.
            return mean + min(deviation * 0.5, mean * 0.02)
        }
    }

    private static let phaseProbePairedRealMinimum =
        ProcessInfo.processInfo.environment["METALLUM_FI_LOWRES_TEMPORAL_PROBE"] == "1"
        && ProcessInfo.processInfo.environment["METALLUM_FI_REAL_PHASE_PROBE"] == "minimum_duration"

    private static let exportsPanelIntervals =
        ProcessInfo.processInfo.environment["METALLUM_BENCHMARK_PANEL_INTERVALS"] == "1"
    private static let intervalRingSize = exportsPanelIntervals ? 1024 : 128
    private static let endpointRingSize = exportsPanelIntervals ? 4096 : 0
    private static let interpolationWarmupSamples = 8
    private static let fasterTargetConfirmationSamples = 8
    private static let interpolationAdmissionConfirmationSamples = 8
    private static let displayAlignedPairRelativeTolerance = 0.005
    static let minimumInterpolationSourceInterval = 1.0 / 240.0
    /**
     * History continuity and sustainable cadence are different contracts.
     * The scheduler accepts individual CPU hand-off samples as far as 20 FPS;
     * the coordinator separately decides whether such a gap preserves image
     * history. The sustained stream normally uses the 35-FPS floor. Spatial
     * input can also qualify for the separate steady 30-to-60 tier.
     */
    static let nominalMaximumInterpolationSourceInterval = 1.0 / 35.0
    // Do not blur the inclusive 35-FPS floor with a percentage allowance.
    // Per-sample outliers remain separately bounded by the 20-FPS sample guard.
    static let maximumSustainableInterpolationSourceInterval =
        nominalMaximumInterpolationSourceInterval + 0.000_001
    static let maximumInterpolationSourceSampleInterval = 1.0 / 20.0
    static let steadyThirtySourceInterval = 1.0 / 30.0

    private let lock = NSLock()
    private let enabled: Bool
    private var display = MetallumDisplayTimingSnapshot.unavailable
    private var displayGeneration: UInt64 = 0
    private var displaySyncEnabled = true
    private var realOnlyCadence = CadenceEstimator()
    private var interpolationCadence = CadenceEstimator()
    private var renderGpuCadence = CadenceEstimator()
    private var realOnlySelectedInterval = 0.0
    private var interpolationSelectedInterval = 0.0
    private var fasterRealOnlyConfirmations = 0
    private var fasterInterpolationConfirmations = 0
    private var interpolationCadenceArmed = false
    private var strictReducedThirtyAcquired = false
    private var interpolationCadenceGoodWindows = 0
    private var interpolationCadenceSlowWindows = 0
    /** Fractional optional-generation quota when source cadence exceeds half the panel rate. */
    private var interpolationGenerationAccumulator = 0.0
    private var lastUncappedSamplePacing = false
    private var currentMode: Mode = .unmanaged
    private var currentTargetFramesPerSecond = 0.0
    private var timedPresentationRequests: UInt64 = 0
    private var plainPresentationRequests: UInt64 = 0
    private var presentedRealOnly: UInt64 = 0
    private var presentedGenerated: UInt64 = 0
    private var presentedInterpolatedReal: UInt64 = 0
    private var skippedPresentations: UInt64 = 0
    private var stalePresentationCallbacks: UInt64 = 0
    /// Actual CAMetalDrawable callback timestamps that regress within the
    /// current display generation.  A correct single-queue FI path stays 0.
    private var outOfOrderPresentations: UInt64 = 0
    private var targetMisses: UInt64 = 0
    private var retargetBoundaries: UInt64 = 0
    private var rateTransitions: UInt64 = 0
    private var lastPresentedTime = 0.0
    private var lastActualRealPhase = 0.0
    private var lastRequestedRealPhase = 0.0

    struct PairPhase {
        let generated: Double
        let real: Double
    }

    static func forecastPairPhase(
        anchor: Double, lastRequest: Double, now: Double, step: Double
    ) -> PairPhase? {
        guard anchor > 0, now >= anchor, now - anchor <= 0.080 else { return nil }
        let earliest = max(now + 1.0 / 120.0, lastRequest + step, anchor + step)
        let ordinal = ceil((earliest - anchor) / step - 0.000_001)
        let generated = anchor + ordinal * step
        let real = generated + step
        guard real - now <= 0.047 else { return nil }
        return PairPhase(generated: generated, real: real)
    }

    func forecastPairPhase(_ plan: Plan) -> PairPhase? {
        lock.lock()
        defer { lock.unlock() }
        guard isPlanCurrentLocked(plan), plan.usesDisplayAlignedPairCadence,
              plan.mode == .adaptiveRefresh, display.isBuiltin, display.fullscreen,
              display.maximumFramesPerSecond == 120,
              abs(plan.targetFramesPerSecond - 60) < 0.1 else { return nil }
        return Self.forecastPairPhase(
            anchor: lastActualRealPhase, lastRequest: lastRequestedRealPhase,
            now: CACurrentMediaTime(), step: plan.presentationIntervalSeconds
        )
    }
    private var presentedIntervalEpoch: UInt64 = 0
    private var presentedIntervalSum = 0.0
    private var presentedIntervalCount: UInt64 = 0
    private var intervalRing = [UInt64](repeating: 0, count: intervalRingSize)
    private var intervalEndKindRing = [UInt8](repeating: 0, count: exportsPanelIntervals ? intervalRingSize : 0)
    // Physical endpoints survive cadence resets; neither this ring nor its counter
    // participates in scheduling. Storage exists only for benchmark measurement.
    private var endpointRing = [PanelEndpoint](repeating: PanelEndpoint(nanoseconds: 0, kind: 0, displayGeneration: 0), count: endpointRingSize)
    private var endpointRingCount = 0
    private var endpointRingCursor = 0
    private var endpointSamples: UInt64 = 0
    private var lastEndpointNanoseconds: UInt64 = 0
    private var endpointDiscards: UInt64 = 0
    private var lastEndpointDiscardTime: UInt64 = 0
    private var intervalRingCount = 0
    private var intervalRingCursor = 0
    private var lastPresentationTrackedTarget = false
    private var lastPresentationTargetInterval = 0.0
    private var lastPresentationKind: PresentationKind?
    private var reportedFirstGeneratedProfilePresentation = false
    private var reportedFirstInterpolatedRealProfilePresentation = false
    private var reportedFirstComparableProfileInterval = false

    private static let frameRateProfileDiagnosticsEnabled =
        ProcessInfo.processInfo.environment["METALLUM_BENCHMARK_PROFILE_SMOKE"] == "1"

    init(enabled: Bool = ProcessInfo.processInfo.environment[
        "METALLUM_PROMOTION_SCHEDULER"
    ] != "0") {
        self.enabled = enabled
    }

    func updateDisplay(_ next: MetallumDisplayTimingSnapshot) {
        let presenter = MetallumCompletedDrawablePresenter.shared
        presenter.beginEpochWrite()
        defer { presenter.endEpochWrite() }
        lock.lock()
        defer { lock.unlock() }
        let contractChanged = !display.hasSameSchedulingContract(as: next)
        display = next
        if contractChanged {
            displayGeneration &+= 1
            resetEstimatorsLocked()
        }
    }

    func updateDisplaySyncEnabled(_ enabled: Bool) {
        let presenter = MetallumCompletedDrawablePresenter.shared
        presenter.beginEpochWrite()
        defer { presenter.endEpochWrite() }
        lock.lock()
        defer { lock.unlock() }
        if displaySyncEnabled != enabled {
            displaySyncEnabled = enabled
            displayGeneration &+= 1
            resetEstimatorsLocked()
        }
    }

    /**
     * A renderer/FI history discontinuity also invalidates the cadence window.
     * Keeping pre-stall samples would allow a new history chain to bypass the
     * stable-source warm-up required by MetalFX.
     */
    func resetFrameInterpolationCadence(preservingAcceptedPlans: Bool = false) {
        let presenter = MetallumCompletedDrawablePresenter.shared
        presenter.beginEpochWrite()
        defer { presenter.endEpochWrite() }
        lock.lock()
        // A source discontinuity belongs to the new/future history chain.  It
        // must not cancel an older G_N/R_N pair that was valid when accepted
        // and is already queued for presentation.  Display/VSync mutations,
        // on the other hand, invalidate every outstanding plan.
        if !preservingAcceptedPlans {
            displayGeneration &+= 1
        }
        resetEstimatorsLocked()
        lock.unlock()
    }

    func realOnlyPlan(
        renderDeltaSeconds: Double,
        displaySyncEnabled requestedDisplaySync: Bool
    ) -> Plan {
        let presenter = MetallumCompletedDrawablePresenter.shared
        presenter.beginEpochWrite()
        defer { presenter.endEpochWrite() }
        lock.lock()
        defer { lock.unlock() }
        synchronizeDisplaySyncLocked(requestedDisplaySync)
        guard enabled, requestedDisplaySync, display.isValid else {
            currentMode = .unmanaged
            currentTargetFramesPerSecond = 0
            return unmanagedPlanLocked()
        }

        // This path owns no cadence.  GLFW/CAMetalLayer's ordinary synced
        // present already chooses the next legal vblank, while feeding the
        // Minecraft frame delta back into `afterMinimumDuration` created a
        // second limiter (including the historical 24-FPS floor).  Keep the
        // display model for telemetry and FI admission, but do not throttle
        // real-only frames here.
        let mode: Mode = display.adaptiveSchedulingActive ? .adaptiveRefresh : .fixedRefresh
        let interval = fastestIntervalLocked()
        publishTargetLocked(mode: mode, interval: interval)
        return Plan(
            displayGeneration: displayGeneration,
            mode: mode,
            presentationIntervalSeconds: interval,
            targetFramesPerSecond: 1.0 / interval,
            minimumPresentationDurationSeconds: 0,
            useTimedPresentation: false,
            usesDisplayAlignedPairCadence: false
        )
    }

    func frameInterpolationPlan(
        realDeltaSeconds: Double,
        displaySyncEnabled requestedDisplaySync: Bool,
        allowsSteadyThirtyFps: Bool = false,
        fixedPanelSourceRate: Int = 0,
        allowsReducedTemporalCadenceHold: Bool = false,
        requestedTargetFps: Int = 0,
        uncappedSamplePacing: Bool = false
    ) -> InterpolationDecision {
        let presenter = MetallumCompletedDrawablePresenter.shared
        presenter.beginEpochWrite()
        defer { presenter.endEpochWrite() }
        lock.lock()
        defer { lock.unlock() }
        synchronizeDisplaySyncLocked(requestedDisplaySync)
        guard enabled else {
            return InterpolationDecision(plan: nil, rejection: .disabled)
        }
        let admitsFixedSixty = display.maximumFramesPerSecond == 60
            && (uncappedSamplePacing || allowsSteadyThirtyFps && requestedTargetFps == 60)
        guard display.isValid, display.maximumFramesPerSecond >= 70 || admitsFixedSixty else {
            return InterpolationDecision(plan: nil, rejection: .displayUnavailable)
        }
        guard requestedDisplaySync else {
            return InterpolationDecision(plan: nil, rejection: .displaySyncDisabled)
        }
        if uncappedSamplePacing {
            if !lastUncappedSamplePacing {
                interpolationGenerationAccumulator = 0
            }
            lastUncappedSamplePacing = true
            return sampleInterpolationPlan(realDeltaSeconds: realDeltaSeconds)
        }
        if lastUncappedSamplePacing {
            interpolationGenerationAccumulator = 0
        }
        lastUncappedSamplePacing = false
        guard realDeltaSeconds.isFinite,
              realDeltaSeconds >= Self.minimumInterpolationSourceInterval else {
            return InterpolationDecision(plan: nil, rejection: .realCadenceTooFast)
        }
        let maximumSampleInterval = Self.maximumInterpolationSourceSampleInterval
        guard realDeltaSeconds <= maximumSampleInterval else {
            return InterpolationDecision(plan: nil, rejection: .realCadenceTooSlow)
        }
        let fastest = fastestIntervalLocked()
        guard interpolationCadence.observe(
            realDeltaSeconds,
            // This is the CPU hand-off interval between sequential sources.
            // Sustained cadence is decided by the unbiased window below;
            // one late software-limiter wake is not a history discontinuity.
            range: Self.minimumInterpolationSourceInterval...maximumSampleInterval
        ) else {
            return InterpolationDecision(plan: nil, rejection: .realCadenceTooSlow)
        }
        let supportsReducedHold = allowsReducedTemporalCadenceHold && allowsSteadyThirtyFps
            && display.adaptiveSchedulingActive && display.isBuiltin && display.maximumFramesPerSecond == 120
        let strictlySteadyThirty = allowsSteadyThirtyFps && interpolationCadence.hasStableThirtyFps
        let holdsConfirmedThirty = supportsReducedHold && strictReducedThirtyAcquired
            && interpolationCadence.canHoldReducedSteadyThirty
        let steadyThirty = strictlySteadyThirty || holdsConfirmedThirty
        let sustainableCadence = steadyThirty || interpolationCadence.admissionMean
            <= Self.maximumSustainableInterpolationSourceInterval
        updateInterpolationAdmissionLocked(sustainable: sustainableCadence)
        strictReducedThirtyAcquired = supportsReducedHold && steadyThirty
            && interpolationCadenceArmed
        if strictReducedThirtyAcquired,
           abs(realDeltaSeconds - Self.steadyThirtySourceInterval) > 0.004 {
            // Skip only the noisy presentation member. Its adjacent source
            // identity and inputs can still advance MetalFX's bounded history.
            return interpolationDecision(plan: nil, rejection: .warmingUp, historyEligible: true)
        }
        if allowsSteadyThirtyFps,
           (1.0 / 32.0...1.0 / 27.0).contains(interpolationCadence.admissionMean),
           !steadyThirty || !interpolationCadenceArmed {
            // Real presentation continues while this source window settles.
            // Do not temporarily retarget the explicit 60 Hz stream.
            return interpolationDecision(plan: nil, rejection: .awaitingSteadyThirty)
        }
        guard interpolationCadence.sampleCount >= Self.interpolationWarmupSamples else {
            return interpolationDecision(
                plan: nil,
                rejection: .warmingUp,
                historyEligible: sustainableCadence
            )
        }
        guard interpolationCadenceArmed else {
            return interpolationDecision(
                plan: nil,
                rejection: sustainableCadence ? .warmingUp : .realCadenceTooSlow,
                historyEligible: sustainableCadence
            )
        }

        // FI must follow the cadence of mandatory real frames.  Retargeting it
        // to an individual command buffer's GPU duration would silently cap or
        // discard real frames when queues overlap, which is outside scheduler
        // ownership and would increase input latency.
        let measuredRealInterval = interpolationCadence.admissionMean
        // Preserve the true two-times source target. Adaptive displays realize
        // noninteger ratios through legal neighboring refresh intervals and
        // presentedTime feedback; rounding the target to one panel step would
        // silently turn 45 -> 90 into 80 or 60 Hz.
        // Clamp the requested pair cadence to the panel maximum. If the source
        // stream is faster than half that rate, schedule generated frames only
        // for the fractional quota left by real inputs; never overproduce
        // generated+real pairs beyond the display's legal cadence.
        let pairInterval = steadyThirty ? Self.steadyThirtySourceInterval * 0.5 : measuredRealInterval * 0.5
        // The explicit shared FPS limit is an upper bound. On a fixed panel,
        // quantization may lower delivered cadence further, but may never
        // raise it above the user's target.
        let requestedTargetInterval = requestedTargetFps > 0 ? 1.0 / Double(requestedTargetFps) : 0.0
        var minimumTargetInterval = requestedTargetInterval
        if requestedTargetInterval > 0, !display.adaptiveSchedulingActive {
            minimumTargetInterval = ceil(requestedTargetInterval / fastest - 0.000_001) * fastest
        }
        var candidate = max(pairInterval, max(fastest, minimumTargetInterval))
        if !display.adaptiveSchedulingActive {
            candidate = quantizedIntervalLocked(candidate, allowFixedMultiples: true)
            candidate = max(candidate, minimumTargetInterval)
        }

        if !display.adaptiveSchedulingActive {
            // A fixed display can only show evenly spaced factor cadences.  Do
            // not claim 80 presented FPS on a fixed 120 Hz mode, for example.
            let expectedRealInterval = candidate * 2.0
            // Fixed-mode admission is a source-rate question. Reusing the
            // deliberately late-biased target estimator here rejects an
            // otherwise healthy representable source cadence on a fixed-rate
            // display even though its arithmetic mean matches 2x cadence.
            let relativeError = abs(interpolationCadence.admissionMean - expectedRealInterval)
                / expectedRealInterval
            guard relativeError <= (steadyThirty ? 0.02 : 0.01) else {
                // There is no display slot for a generated frame at this
                // cadence. Keep tracking real sources without encoding FI
                // history until the cadence can actually be presented.
                return interpolationDecision(
                    plan: nil,
                    rejection: .fixedCadenceMismatch
                )
            }
        } else if candidate > display.maximumRefreshInterval + 0.000_001 {
            return interpolationDecision(
                plan: nil,
                rejection: .realCadenceTooSlow,
                historyEligible: sustainableCadence
            )
        }

        interpolationSelectedInterval = stabilizedIntervalLocked(
            current: interpolationSelectedInterval,
            candidate: candidate,
            fasterConfirmations: &fasterInterpolationConfirmations
        )
        let interval = max(interpolationSelectedInterval, max(fastest, minimumTargetInterval))
        let mode: Mode = display.adaptiveSchedulingActive ? .adaptiveRefresh : .fixedRefresh
        // An exact panel divisor can be enforced by CAMetalLayer relative to
        // the previous drawable's real presentation. A source-ready timer
        // cannot track that phase and only holds the composite GPU buffer.
        // Fractional adaptive rates retain their existing midpoint gate.
        let displayInterval = (interval / fastest).rounded() * fastest
        let fixedLimiterMatchesPanel = mode == .fixedRefresh && fixedPanelSourceRate >= 35
            && abs(0.5 / Double(fixedPanelSourceRate) - displayInterval) <= displayInterval * 0.01
        let alignsToDisplay = (steadyThirty || fixedLimiterMatchesPanel)
            && abs(interval - displayInterval) <= displayInterval * Self.displayAlignedPairRelativeTolerance
        var minimumDuration = alignsToDisplay ? displayInterval : fastest
        if steadyThirty, alignsToDisplay, display.adaptiveSchedulingActive,
           display.isBuiltin, display.maximumFramesPerSecond == 120 {
            // Give the scheduler half a hardware step of headroom before the
            // 60 Hz scan without admitting the preceding 12.5 ms opportunity.
            minimumDuration = max(fastest, displayInterval - display.displayUpdateGranularity * 0.5)
        }
        // The opt-in fixed path changes transport after admission. Preserve
        // the existing target and fractional G quota computed from sources.
        let targetInterval = (steadyThirty) && alignsToDisplay ? displayInterval : interval
        publishTargetLocked(mode: mode, interval: targetInterval)
        let generatedPerRealFrame = min(max(measuredRealInterval / targetInterval - 1.0, 0.0), 1.0)
        interpolationGenerationAccumulator += generatedPerRealFrame
        let schedulesGeneratedFrame = interpolationGenerationAccumulator >= 1.0
        if schedulesGeneratedFrame {
            interpolationGenerationAccumulator -= 1.0
        }
        return interpolationDecision(
            plan: Plan(
                displayGeneration: displayGeneration,
                mode: mode,
                presentationIntervalSeconds: targetInterval,
                targetFramesPerSecond: 1.0 / targetInterval,
                minimumPresentationDurationSeconds: minimumDuration,
                useTimedPresentation: true,
                usesDisplayAlignedPairCadence: alignsToDisplay
            ),
            rejection: nil,
            schedulesGeneratedFrame: schedulesGeneratedFrame,
            historyEligible: sustainableCadence
        )
    }

    /**
     * Apple-sample style uncapped pacing. Each valid adjacent source pair is
     * timed from its own measured interval; rolling target adaptation and its
     * probation/quota policy do not steer the pair rate. The sole quota limits
     * generated work to drawable capacity when the source is faster than the
     * active panel cadence.
     */
    private func sampleInterpolationPlan(realDeltaSeconds: Double) -> InterpolationDecision {
        guard realDeltaSeconds.isFinite,
              realDeltaSeconds >= Self.minimumInterpolationSourceInterval else {
            return InterpolationDecision(
                plan: nil, rejection: .realCadenceTooFast,
                adaptiveSchedulingActive: display.adaptiveSchedulingActive
            )
        }
        guard realDeltaSeconds <= Self.maximumInterpolationSourceSampleInterval else {
            return InterpolationDecision(
                plan: nil, rejection: .realCadenceTooSlow,
                adaptiveSchedulingActive: display.adaptiveSchedulingActive
            )
        }

        let fastest = fastestIntervalLocked()
        let sampledPairInterval = realDeltaSeconds * 0.5
        // Preserve the measured two-times source cadence. The drawable/VSync
        // path selects legal panel slots; changing this interval to a rounded
        // cadence would reintroduce target hunting in the uncapped path.
        let interval = max(sampledPairInterval, fastest)

        let displayedPairInterval = max(
            fastest,
            (interval / fastest).rounded() * fastest
        )
        let steadyThirty = abs(realDeltaSeconds - Self.steadyThirtySourceInterval) <= 0.002
        let alignsToDisplay = abs(interval - displayedPairInterval)
                <= displayedPairInterval * Self.displayAlignedPairRelativeTolerance
            && (steadyThirty || abs(sampledPairInterval - displayedPairInterval)
                <= displayedPairInterval * Self.displayAlignedPairRelativeTolerance)
        let generatedPerRealFrame = min(max(realDeltaSeconds / interval - 1.0, 0.0), 1.0)
        interpolationGenerationAccumulator += generatedPerRealFrame
        let schedulesGeneratedFrame = interpolationGenerationAccumulator >= 1.0 - 1e-9
        if schedulesGeneratedFrame {
            interpolationGenerationAccumulator = max(0.0, interpolationGenerationAccumulator - 1.0)
        }
        let mode: Mode = display.adaptiveSchedulingActive ? .adaptiveRefresh : .fixedRefresh
        let targetHz = 1.0 / interval
        publishTargetLocked(mode: mode, interval: interval)
        return InterpolationDecision(
            plan: Plan(
                displayGeneration: displayGeneration,
                mode: mode,
                presentationIntervalSeconds: interval,
                targetFramesPerSecond: targetHz,
                minimumPresentationDurationSeconds: alignsToDisplay ? displayedPairInterval : fastest,
                useTimedPresentation: true,
                usesDisplayAlignedPairCadence: alignsToDisplay
            ),
            rejection: generatedPerRealFrame > 0 ? nil : .realCadenceTooFast,
            schedulesGeneratedFrame: schedulesGeneratedFrame,
            historyEligible: true,
            sourceHistoryWindowSampleCount: 1,
            sourceHistoryWindowMeanIntervalSeconds: realDeltaSeconds,
            adaptiveSchedulingActive: display.adaptiveSchedulingActive,
            sourceHistoryCadenceArmed: true
        )
    }

    /** Camera/sample cadence for the locked 30→60 tier. The ready timestamp
     * still governs transport gaps, ordered admission, and actual deadlines. */
    static func productionCadenceDeltaSeconds(
        readyDeltaSeconds: Double,
        renderDeltaSeconds: Float,
        cappedThirty: Bool
    ) -> Double {
        guard cappedThirty else { return readyDeltaSeconds }
        let sample = Double(renderDeltaSeconds)
        let maximumSampleInterval = maximumInterpolationSourceSampleInterval
        guard sample.isFinite,
              (minimumInterpolationSourceInterval...maximumSampleInterval).contains(sample)
        else { return readyDeltaSeconds }
        return sample
    }

    /** Checks whether the requested manual source ceiling can produce evenly paced pairs. */
    func manualInterpolationSourceRate(outputTarget: Int, userLimit: Int, allowsSteadyThirty: Bool) -> Int {
        lock.lock()
        defer { lock.unlock() }
        guard enabled, display.isValid, display.maximumFramesPerSecond >= 70 else { return 0 }
        let target = min(outputTarget, display.maximumFramesPerSecond) / 2
        let sourceRate = userLimit > 0 ? min(target, userLimit) : target
        guard sourceRate >= 35 || (sourceRate == 30 && allowsSteadyThirty) else { return 0 }
        let outputInterval = 0.5 / Double(sourceRate)
        if display.adaptiveSchedulingActive {
            return outputInterval <= display.maximumRefreshInterval + 0.000_001 ? sourceRate : 0
        }
        let panelInterval = quantizedIntervalLocked(outputInterval, allowFixedMultiples: true)
        let tolerance = sourceRate == 30 ? 0.02 : 0.01
        return abs(outputInterval - panelInterval) <= panelInterval * tolerance ? sourceRate : 0
    }

    /** Caller holds `lock`; copy the current admission window into the decision value. */
    private func interpolationDecision(
        plan: Plan?,
        rejection: InterpolationRejection?,
        schedulesGeneratedFrame: Bool? = nil,
        historyEligible: Bool = false
    ) -> InterpolationDecision {
        InterpolationDecision(
            plan: plan,
            rejection: rejection,
            schedulesGeneratedFrame: schedulesGeneratedFrame,
            historyEligible: historyEligible,
            sourceHistoryWindowSampleCount: interpolationCadence.admissionWindowSampleCount,
            sourceHistoryWindowMeanIntervalSeconds: interpolationCadence.admissionMean,
            adaptiveSchedulingActive: display.adaptiveSchedulingActive,
            sourceHistoryCadenceArmed: interpolationCadenceArmed
        )
    }

    /**
     * While FI is armed but still priming/recovering cadence, keep mandatory
     * real frames coordinator-owned but do not add a second FPS limiter. The
     * ordinary VSync path already selects a legal vblank; timed presentation
     * begins only after a generated/real pair has been admitted.
     */
    func frameInterpolationBaseRealPlan(
        displaySyncEnabled requestedDisplaySync: Bool,
        allowFixedSixtyHz: Bool = false
    ) -> Plan? {
        let presenter = MetallumCompletedDrawablePresenter.shared
        presenter.beginEpochWrite()
        defer { presenter.endEpochWrite() }
        lock.lock()
        defer { lock.unlock() }
        synchronizeDisplaySyncLocked(requestedDisplaySync)
        guard enabled, requestedDisplaySync, display.isValid,
              display.maximumFramesPerSecond >= 70
                || allowFixedSixtyHz && display.maximumFramesPerSecond == 60 else { return nil }
        // This interval describes the expected cadence of the one real member
        // while FI is recovering (60 real on a 120-Hz panel). It remains
        // telemetry only because useTimedPresentation is false below.
        let interval = quantizedIntervalLocked(
            fastestIntervalLocked() * 2.0,
            allowFixedMultiples: true
        )
        let mode: Mode = display.adaptiveSchedulingActive ? .adaptiveRefresh : .fixedRefresh
        publishTargetLocked(mode: mode, interval: interval)
        return Plan(
            displayGeneration: displayGeneration,
            mode: mode,
            presentationIntervalSeconds: interval,
            targetFramesPerSecond: 1.0 / interval,
            minimumPresentationDurationSeconds: 0,
            useTimedPresentation: false,
            usesDisplayAlignedPairCadence: false
        )
    }

    func validationStatus(for plan: Plan) -> PlanValidation {
        lock.lock()
        defer { lock.unlock() }
        guard enabled else { return .schedulerDisabled }
        guard displaySyncEnabled else { return .displaySyncUnavailable }
        guard plan.displayGeneration == displayGeneration else { return .staleDisplayPlan }
        return .current
    }

    func isCurrent(_ plan: Plan) -> Bool {
        validationStatus(for: plan) == .current
    }

    /** A proven 60-to-120 pair relies on Metal's existing one-tick minimum. */
    func canPresentAdaptivePanelFloorPairWithoutMidpoint(
        _ plan: Plan,
        sourceIntervalSeconds: Double,
        onGlassActive: Bool
    ) -> Bool {
        guard onGlassActive, plan.mode == .adaptiveRefresh,
              plan.requiresProductionMidpointGate else { return false }
        lock.lock()
        defer { lock.unlock() }
        guard isPlanCurrentLocked(plan), display.adaptiveSchedulingActive,
              display.isBuiltin, display.maximumFramesPerSecond == 120 else { return false }
        let panelInterval = fastestIntervalLocked()
        let tolerance = panelInterval * Self.displayAlignedPairRelativeTolerance
        return abs(panelInterval - 1.0 / 120.0) <= tolerance
            && abs(plan.presentationIntervalSeconds - panelInterval) <= tolerance
            && abs(plan.minimumPresentationDurationSeconds - panelInterval) <= tolerance
            && abs(sourceIntervalSeconds * 0.5 - panelInterval) <= tolerance
    }

    /**
     * The generated drawable is encoded after the FI-ready CPU callback, so
     * its first eligible scan boundary trails the timer anchor. One quarter of
     * the panel update step compensates that phase without adding another full
     * refresh opportunity or changing fixed-refresh pacing.
     */
    func midpointSubmissionCompensationSeconds(for plan: Plan) -> Double {
        lock.lock()
        defer { lock.unlock() }
        guard enabled,
              displaySyncEnabled,
              plan.displayGeneration == displayGeneration,
              display.adaptiveSchedulingActive else {
            return 0
        }
        return max(display.displayUpdateGranularity, 0) * 0.25
    }

    func recordRenderCompletion(
        _ commandBuffer: MTLCommandBuffer,
        gpuDurationOverrideSeconds: Double? = nil
    ) {
        guard commandBuffer.status == .completed, commandBuffer.error == nil else { return }
        let duration = gpuDurationOverrideSeconds
            ?? (commandBuffer.gpuEndTime - commandBuffer.gpuStartTime)
        guard duration.isFinite, duration > 0 else { return }
        lock.lock()
        _ = renderGpuCadence.observe(duration, range: (1.0 / 10_000.0)...0.250)
        lock.unlock()
    }

    func present(
        commandBuffer: MTLCommandBuffer,
        drawable: CAMetalDrawable,
        kind: PresentationKind,
        plan: Plan,
        phase: PairPhase? = nil,
        onPresented: ((OnGlassPresentationFeedback) -> Void)? = nil,
        enqueueCompletedDrawable: (() -> Void)? = nil
    ) {
        drawable.addPresentedHandler { [weak self] presented in
            // Pool ownership and cadence accounting are separate contracts.
            // A stale-generation or zero-time callback can be unusable for
            // cadence telemetry while still being the exact physical signal
            // that this drawable reached the display.
            guard let feedback = self?.recordPresented(
                kind: kind,
                presentedTime: presented.presentedTime,
                targetInterval: plan.presentationIntervalSeconds,
                planGeneration: plan.displayGeneration,
                tracksTarget: plan.useTimedPresentation
            ) else { return }
            onPresented?(feedback)
        }
        if kind == .realOnly {
            commandBuffer.addCompletedHandler { [weak self] completed in
                self?.recordRenderCompletion(completed)
            }
        }

        if kind == .realOnly, !plan.useTimedPresentation, let enqueueCompletedDrawable {
            enqueueCompletedDrawable()
            return
        }

        lock.lock()
        if plan.useTimedPresentation && isPlanCurrentLocked(plan) {
            timedPresentationRequests &+= 1
            if let phase, kind != .realOnly {
                let target = kind == .generated ? phase.generated : phase.real
                if kind == .generated {
                    lastRequestedRealPhase = phase.real
                }
                lock.unlock()
                if target > CACurrentMediaTime() {
                    commandBuffer.present(drawable, atTime: target)
                } else {
                    commandBuffer.present(drawable)
                }
                return
            }
            let pairedRealOffset = Self.phaseProbePairedRealMinimum
                && kind == .interpolatedReal && plan.usesDisplayAlignedPairCadence
                && display.isBuiltin && display.maximumFramesPerSecond == 120
                && abs(plan.targetFramesPerSecond - 60.0) < 0.1
                ? max(display.displayUpdateGranularity, 0) : 0
            lock.unlock()
            commandBuffer.present(
                drawable,
                afterMinimumDuration: plan.minimumPresentationDurationSeconds + pairedRealOffset
            )
        } else {
            plainPresentationRequests &+= 1
            lock.unlock()
            commandBuffer.present(drawable)
        }
    }

    func countCompletedDrawableRequest() {
        lock.lock()
        timedPresentationRequests &+= 1
        lock.unlock()
    }

    func snapshot() -> Snapshot {
        lock.lock()
        defer { lock.unlock() }
        var intervals: [UInt64] = []
        var recentKinds: [UInt8] = []
        var endpoints: [PanelEndpoint] = []
        if Self.exportsPanelIntervals {
            endpoints.reserveCapacity(endpointRingCount)
            let start = endpointRingCount == Self.endpointRingSize ? endpointRingCursor : 0
            for offset in 0..<endpointRingCount {
                endpoints.append(endpointRing[(start + offset) % Self.endpointRingSize])
            }
        }
        intervals.reserveCapacity(intervalRingCount)
        if Self.exportsPanelIntervals { recentKinds.reserveCapacity(intervalRingCount) }
        if intervalRingCount > 0 {
            let start = intervalRingCount == Self.intervalRingSize ? intervalRingCursor : 0
            for offset in 0..<intervalRingCount {
                let index = (start + offset) % Self.intervalRingSize
                intervals.append(intervalRing[index])
                if Self.exportsPanelIntervals { recentKinds.append(intervalEndKindRing[index]) }
            }
        }
        return Snapshot(
            enabled: enabled,
            displayGeneration: displayGeneration,
            display: display,
            mode: currentMode,
            targetFramesPerSecond: currentTargetFramesPerSecond,
            timedPresentationRequests: timedPresentationRequests,
            plainPresentationRequests: plainPresentationRequests,
            presentedRealOnly: presentedRealOnly,
            presentedGenerated: presentedGenerated,
            presentedInterpolatedReal: presentedInterpolatedReal,
            skippedPresentations: skippedPresentations,
            stalePresentationCallbacks: stalePresentationCallbacks,
            outOfOrderPresentations: outOfOrderPresentations,
            targetMisses: targetMisses,
            retargetBoundaries: retargetBoundaries,
            rateTransitions: rateTransitions,
            presentedIntervalEpoch: presentedIntervalEpoch,
            presentedIntervalSampleCount: presentedIntervalCount,
            presentedIntervalSumSeconds: presentedIntervalSum,
            lastPresentedTimeSeconds: lastPresentedTime,
            meanPresentedIntervalSeconds: presentedIntervalCount > 0
                ? presentedIntervalSum / Double(presentedIntervalCount) : 0,
            presentationIntervals: intervals,
            recentPresentationKinds: recentKinds,
            panelEndpointSamples: endpointSamples,
            panelEndpointDiscards: endpointDiscards,
            lastPanelEndpointDiscardTime: lastEndpointDiscardTime,
            panelEndpoints: endpoints
        )
    }

    /** Deterministic native-harness hook for the callback-order counter. */
    @discardableResult
    func recordPresentationForTests(
        kind: PresentationKind,
        presentedTime: Double,
        targetInterval: Double,
        tracksTarget: Bool = true,
        planGeneration: UInt64? = nil
    ) -> OnGlassPresentationFeedback {
        lock.lock()
        let generation = planGeneration ?? displayGeneration
        lock.unlock()
        return recordPresented(
            kind: kind,
            presentedTime: presentedTime,
            targetInterval: targetInterval,
            planGeneration: generation,
            tracksTarget: tracksTarget
        )
    }

    private func synchronizeDisplaySyncLocked(_ requested: Bool) {
        if displaySyncEnabled != requested {
            displaySyncEnabled = requested
            displayGeneration &+= 1
            resetEstimatorsLocked()
        }
    }

    private func unmanagedPlanLocked() -> Plan {
        Plan(
            displayGeneration: displayGeneration,
            mode: .unmanaged,
            presentationIntervalSeconds: 0,
            targetFramesPerSecond: 0,
            minimumPresentationDurationSeconds: 0,
            useTimedPresentation: false,
            usesDisplayAlignedPairCadence: false
        )
    }

    private func fastestIntervalLocked() -> Double {
        if display.minimumRefreshInterval > 0 {
            return display.minimumRefreshInterval
        }
        return display.maximumFramesPerSecond > 0
            ? 1.0 / Double(display.maximumFramesPerSecond) : 1.0 / 60.0
    }

    private func adaptiveSlowestIntervalLocked(
        minimumTotalFramesPerSecond: Double
    ) -> Double {
        let policyMaximum = 1.0 / minimumTotalFramesPerSecond
        if display.adaptiveSchedulingActive {
            return min(display.maximumRefreshInterval, policyMaximum)
        }
        return policyMaximum
    }

    private func quantizedIntervalLocked(
        _ interval: Double,
        allowFixedMultiples: Bool,
        useNearestAdaptiveStep: Bool = false
    ) -> Double {
        let fastest = fastestIntervalLocked()
        if !display.adaptiveSchedulingActive {
            guard allowFixedMultiples else { return fastest }
            // Windowed ProMotion still reports the panel's variable interval
            // range, but macOS only enables Adaptive-Sync for fullscreen
            // content. Snap to the nearest fixed-refresh multiple; the source
            // cadence check below rejects ratios outside its 1% tolerance.
            // Rounding up here incorrectly turns a near-60 source with ordinary
            // limiter jitter into a 60 Hz target on a fixed 120 Hz display.
            let nearestMultiple = max(1, floor(interval / fastest + 0.5))
            return nearestMultiple * fastest
        }
        let granularity = display.displayUpdateGranularity
        guard granularity.isFinite, granularity > 0 else { return interval }
        let rawSteps = max(0, (interval - fastest) / granularity)
        // A directional ceil/floor is unstable at a legal cadence boundary:
        // 24.8 ms of source time would floor to 120 output FPS, while 25.6 ms
        // would ceil to 60.  Both are ordinary jitter around the same 40 -> 80
        // contract.  Choose the nearest ProMotion step; fixed refresh keeps
        // its separate exact-multiple policy above.
        let steps = useNearestAdaptiveStep
            ? floor(rawSteps + 0.5)
            : ceil(rawSteps - 0.000_001)
        return min(
            fastest + steps * granularity,
            display.maximumRefreshInterval
        )
    }

    private func stabilizedIntervalLocked(
        current: Double,
        candidate: Double,
        fasterConfirmations: inout Int
    ) -> Double {
        guard current > 0 else {
            fasterConfirmations = 0
            return candidate
        }
        let relativeDifference = abs(candidate - current) / current
        guard relativeDifference > 0.015 else {
            fasterConfirmations = 0
            return current
        }
        if candidate > current {
            // Lower refresh immediately when the workload becomes slower.
            fasterConfirmations = 0
            rateTransitions &+= 1
            return candidate
        }
        fasterConfirmations += 1
        guard fasterConfirmations >= Self.fasterTargetConfirmationSamples else {
            return current
        }
        fasterConfirmations = 0
        rateTransitions &+= 1
        return candidate
    }

    private func publishTargetLocked(mode: Mode, interval: Double) {
        currentMode = mode
        currentTargetFramesPerSecond = interval > 0 ? 1.0 / interval : 0
    }

    private func isPlanCurrentLocked(_ plan: Plan) -> Bool {
        enabled && displaySyncEnabled && plan.displayGeneration == displayGeneration
    }

    /**
     * A small cadence latch prevents a rolling window at the 35-FPS floor
     * from enabling/disabling FI every other source. Initial warm-up supplies
     * the same eight good windows; a sustained slowdown or recovery must then
     * remain visible for eight consecutive window updates.
     */
    private func updateInterpolationAdmissionLocked(sustainable: Bool) {
        if interpolationCadenceArmed {
            interpolationCadenceGoodWindows = 0
            if sustainable {
                interpolationCadenceSlowWindows = 0
                return
            }
            interpolationCadenceSlowWindows += 1
            if interpolationCadenceSlowWindows
                >= Self.interpolationAdmissionConfirmationSamples {
                interpolationCadenceArmed = false
                interpolationCadenceSlowWindows = 0
            }
            return
        }
        interpolationCadenceSlowWindows = 0
        if sustainable {
            interpolationCadenceGoodWindows += 1
            if interpolationCadenceGoodWindows
                >= Self.interpolationAdmissionConfirmationSamples {
                interpolationCadenceArmed = true
                interpolationCadenceGoodWindows = 0
            }
        } else {
            interpolationCadenceGoodWindows = 0
        }
    }

    private func recordPanelEndpointDiscardLocked() {
        guard Self.exportsPanelIntervals else { return }
        endpointDiscards &+= 1
        lastEndpointDiscardTime = MetallumMonotonicClock.nowNanoseconds()
    }

    private func recordPresented(
        kind: PresentationKind,
        presentedTime: Double,
        targetInterval: Double,
        planGeneration: UInt64,
        tracksTarget: Bool
    ) -> OnGlassPresentationFeedback {
        var recordGenerated = false
        var recordInterpolatedReal = false
        var recordRealOnly = false
        var recordOutOfOrder = false
        var recordTargetMiss = false
        var recordRetargetBoundary = false
        var reportFirstGeneratedProfilePresentation = false
        var reportFirstInterpolatedRealProfilePresentation = false
        var reportFirstComparableProfileInterval = false
        var profileAdaptiveSchedulingActive = false
        var profileSourceHistoryWindowSampleCount = 0
        var profileSourceHistoryMeanIntervalSeconds = 0.0
        var profilePreviousPresentedTimeSeconds = 0.0
        var comparableFiInterval = false
        var unexpectedFiTransition = false
        var severeLate = false
        var timedIntervalRecord: (
            seconds: Double,
            targetSeconds: Double,
            meanSlackSeconds: Double,
            transition: Int,
            missed: Bool,
            severe: Bool
        )?
        lock.lock()
        guard presentedTime.isFinite, presentedTime > 0 else {
            skippedPresentations &+= 1
            recordPanelEndpointDiscardLocked()
            let currentGeneration = planGeneration == displayGeneration
            lock.unlock()
            return OnGlassPresentationFeedback(
                presentedTimeSeconds: presentedTime,
                currentGeneration: currentGeneration,
                validTimestamp: false,
                trackedPresentation: tracksTarget,
                comparableFiInterval: false,
                unexpectedFiTransition: false,
                targetMissed: false,
                severeLate: false,
                outOfOrder: false,
                retargetBoundary: false
            )
        }
        switch kind {
        case .realOnly:
            presentedRealOnly &+= 1
            recordRealOnly = true
        case .generated:
            presentedGenerated &+= 1
            recordGenerated = true
        case .interpolatedReal:
            presentedInterpolatedReal &+= 1
            recordInterpolatedReal = true
        }

        // A drawable submitted before a screen/fullscreen transition can call
        // back after the new display generation is installed.  Count that it
        // really reached a display, but keep its timestamp out of the new
        // generation's cadence window.
        guard planGeneration == displayGeneration else {
            stalePresentationCallbacks &+= 1
            recordPanelEndpointDiscardLocked()
            lock.unlock()
            if recordGenerated {
                MetallumFrameInterpolationTelemetry.shared.recordGeneratedPresentation()
            } else if recordInterpolatedReal {
                MetallumFrameInterpolationTelemetry.shared.recordRealPresentation()
            } else if recordRealOnly {
                MetallumFrameInterpolationTelemetry.shared.recordRealOnlyPresentation()
            }
            return OnGlassPresentationFeedback(
                presentedTimeSeconds: presentedTime,
                currentGeneration: false,
                validTimestamp: true,
                trackedPresentation: tracksTarget,
                comparableFiInterval: false,
                unexpectedFiTransition: false,
                targetMissed: false,
                severeLate: false,
                outOfOrder: false,
                retargetBoundary: false
            )
        }

        // The exported sequence is independently monotonic even across soft cadence
        // resets, and never admits stale display generations or invalid timestamps.
        if Self.exportsPanelIntervals {
            let scaledNanoseconds = (presentedTime * 1_000_000_000.0).rounded(.down)
            if scaledNanoseconds.isFinite, scaledNanoseconds < Double(UInt64.max),
               scaledNanoseconds >= 1 {
                let nanos = UInt64(scaledNanoseconds)
                if nanos > lastEndpointNanoseconds {
                    endpointRing[endpointRingCursor] = PanelEndpoint(
                        nanoseconds: nanos, kind: kind.rawValue, displayGeneration: planGeneration)
                    endpointRingCursor = (endpointRingCursor + 1) % Self.endpointRingSize
                    endpointRingCount = min(endpointRingCount + 1, Self.endpointRingSize)
                    endpointSamples &+= 1
                    lastEndpointNanoseconds = nanos
                } else {
                    recordPanelEndpointDiscardLocked()
                }
            } else {
                recordPanelEndpointDiscardLocked()
            }
        }

        if Self.frameRateProfileDiagnosticsEnabled {
            profileAdaptiveSchedulingActive = display.adaptiveSchedulingActive
            profileSourceHistoryWindowSampleCount = interpolationCadence.admissionWindowSampleCount
            profileSourceHistoryMeanIntervalSeconds = interpolationCadence.admissionMean
            if recordGenerated, !reportedFirstGeneratedProfilePresentation {
                reportedFirstGeneratedProfilePresentation = true
                reportFirstGeneratedProfilePresentation = true
            } else if recordInterpolatedReal,
                      !reportedFirstInterpolatedRealProfilePresentation {
                reportedFirstInterpolatedRealProfilePresentation = true
                reportFirstInterpolatedRealProfilePresentation = true
            }
        }

        if lastPresentedTime > 0 {
            let sameTarget = tracksTarget
                && lastPresentationTrackedTarget
                && targetInterval > 0
                && lastPresentationTargetInterval > 0
                // Source cadence estimates move slightly from frame to frame.
                // Treat targets within 3% as one cadence contract so the FI
                // alternation window is not reset by normal limiter jitter.
                && abs(targetInterval - lastPresentationTargetInterval)
                    <= max(0.000_001, max(targetInterval, lastPresentationTargetInterval) * 0.03)
            let alternatingFiKinds = (lastPresentationKind == .generated
                    && kind == .interpolatedReal)
                || (lastPresentationKind == .interpolatedReal && kind == .generated)
            let bothFiKinds = (lastPresentationKind == .generated
                    || lastPresentationKind == .interpolatedReal)
                && (kind == .generated || kind == .interpolatedReal)
            unexpectedFiTransition = sameTarget && bothFiKinds && !alternatingFiKinds
            if presentedTime + 0.000_001 < lastPresentedTime {
                // This is an on-glass order regression, not a submission
                // counter.  It makes hidden dual-presenter races visible in
                // the existing scheduler telemetry export.
                outOfOrderPresentations &+= 1
                recordOutOfOrder = true
                comparableFiInterval = sameTarget && alternatingFiKinds
                severeLate = comparableFiInterval
            } else if presentedTime > lastPresentedTime {
                let interval = presentedTime - lastPresentedTime
                presentedIntervalSum += interval
                presentedIntervalCount &+= 1
                let nanoseconds = UInt64(min(interval * 1_000_000_000.0, Double(UInt64.max)))
                intervalRing[intervalRingCursor] = nanoseconds
                if Self.exportsPanelIntervals { intervalEndKindRing[intervalRingCursor] = kind.rawValue }
                intervalRingCursor = (intervalRingCursor + 1) % Self.intervalRingSize
                intervalRingCount = min(intervalRingCount + 1, Self.intervalRingSize)
                // A ProMotion panel can realize an intermediate average rate
                // by alternating the two adjacent hardware intervals.  For
                // example, its advertised 4.1667-ms granularity permits an
                // 80-Hz stream as 8.33/16.67 ms around a 12.5-ms target.  The
                // old percentage-only threshold falsely called every upper
                // legal step a miss.  Allow exactly one adaptive hardware
                // step (plus timestamp epsilon); a skipped additional step is
                // still counted and remains a benchmark failure signal.
                let adaptiveStep = display.adaptiveSchedulingActive
                    ? max(display.displayUpdateGranularity, 0) : 0
                let targetTolerance = max(
                    targetInterval * 0.25,
                    adaptiveStep + 0.000_250
                )
                if sameTarget,
                   interval > targetInterval + targetTolerance {
                    targetMisses &+= 1
                    recordTargetMiss = true
                }
                if tracksTarget, lastPresentationTrackedTarget, !sameTarget {
                    retargetBoundaries &+= 1
                    recordRetargetBoundary = true
                }
                if sameTarget {
                    let transition: Int
                    if lastPresentationKind == .generated, kind == .interpolatedReal {
                        transition = 1
                    } else if lastPresentationKind == .interpolatedReal, kind == .generated {
                        transition = 2
                    } else {
                        transition = 0
                    }
                    let meanSlack = max(adaptiveStep * 0.25, 0.000_250)
                    let severeTolerance = max(
                        targetInterval * 0.50,
                        adaptiveStep * 2.0 + 0.000_250
                    )
                    comparableFiInterval = transition != 0
                    severeLate = comparableFiInterval
                        && interval > targetInterval + severeTolerance
                    timedIntervalRecord = (
                        seconds: interval,
                        targetSeconds: targetInterval,
                        meanSlackSeconds: meanSlack,
                        transition: transition,
                        missed: recordTargetMiss,
                        severe: severeLate
                    )
                }
            }
        }
        if Self.frameRateProfileDiagnosticsEnabled,
           comparableFiInterval,
           !reportedFirstComparableProfileInterval {
            reportedFirstComparableProfileInterval = true
            reportFirstComparableProfileInterval = true
            profilePreviousPresentedTimeSeconds = lastPresentedTime
        }
        if presentedTime > lastPresentedTime {
            // Timestamp, frame kind and target describe one physical
            // predecessor. A late callback for an earlier frame still counts
            // as an order fault but cannot relabel that predecessor.
            lastPresentedTime = presentedTime
            if kind != .generated {
                lastActualRealPhase = presentedTime
            }
            lastPresentationTrackedTarget = tracksTarget
            lastPresentationTargetInterval = tracksTarget ? targetInterval : 0
            lastPresentationKind = kind
        }
        lock.unlock()

        if reportFirstGeneratedProfilePresentation {
            MetallumFrameInterpolationTelemetry.shared.recordBoundedDiagnostic(
                "profile-first-generated-presentation",
                message: "[metallum] FRAME_RATE_PROFILE_FIRST_ON_GLASS kind=generated presented_time_seconds=\(presentedTime) monotonic_nanos=\(MetallumMonotonicClock.nowNanoseconds()) adaptive_scheduling_active=\(profileAdaptiveSchedulingActive) source_history_window_samples=\(profileSourceHistoryWindowSampleCount) source_history_mean_ms=\(profileSourceHistoryMeanIntervalSeconds * 1_000.0)",
                limit: 1
            )
        } else if reportFirstInterpolatedRealProfilePresentation {
            MetallumFrameInterpolationTelemetry.shared.recordBoundedDiagnostic(
                "profile-first-interpolated-real-presentation",
                message: "[metallum] FRAME_RATE_PROFILE_FIRST_ON_GLASS kind=interpolated_real presented_time_seconds=\(presentedTime) monotonic_nanos=\(MetallumMonotonicClock.nowNanoseconds()) adaptive_scheduling_active=\(profileAdaptiveSchedulingActive) source_history_window_samples=\(profileSourceHistoryWindowSampleCount) source_history_mean_ms=\(profileSourceHistoryMeanIntervalSeconds * 1_000.0)",
                limit: 1
            )
        }
        if reportFirstComparableProfileInterval {
            MetallumFrameInterpolationTelemetry.shared.recordBoundedDiagnostic(
                "profile-first-comparable-fi-pair",
                message: "[metallum] FRAME_RATE_PROFILE_FIRST_COMPARABLE_FI_PAIR previous_presented_time_seconds=\(profilePreviousPresentedTimeSeconds) current_presented_time_seconds=\(presentedTime) interval_ms=\((presentedTime - profilePreviousPresentedTimeSeconds) * 1_000.0) pair_ordered=\(presentedTime >= profilePreviousPresentedTimeSeconds) target_interval_ms=\(targetInterval * 1_000.0) adaptive_scheduling_active=\(profileAdaptiveSchedulingActive) source_history_window_samples=\(profileSourceHistoryWindowSampleCount) source_history_mean_ms=\(profileSourceHistoryMeanIntervalSeconds * 1_000.0)",
                limit: 1
            )
        }

        // Existing FI counters now describe frames that actually reached the
        // display, not merely command buffers that completed on the GPU.
        if recordGenerated {
            MetallumFrameInterpolationTelemetry.shared.recordGeneratedPresentation()
        } else if recordInterpolatedReal {
            MetallumFrameInterpolationTelemetry.shared.recordRealPresentation()
        } else if recordRealOnly {
            MetallumFrameInterpolationTelemetry.shared.recordRealOnlyPresentation()
        }
        if recordOutOfOrder {
            MetallumFrameInterpolationTelemetry.shared.recordOutOfOrderPresentation()
        }
        if recordTargetMiss {
            MetallumFrameInterpolationTelemetry.shared.recordTargetMiss()
        }
        if recordRetargetBoundary {
            MetallumFrameInterpolationTelemetry.shared.recordRetargetBoundary()
        }
        if let timedIntervalRecord {
            MetallumFrameInterpolationTelemetry.shared.recordTimedInterval(
                seconds: timedIntervalRecord.seconds,
                targetSeconds: timedIntervalRecord.targetSeconds,
                meanSlackSeconds: timedIntervalRecord.meanSlackSeconds,
                transition: timedIntervalRecord.transition,
                missed: timedIntervalRecord.missed,
                severe: timedIntervalRecord.severe
            )
        }
        return OnGlassPresentationFeedback(
            presentedTimeSeconds: presentedTime,
            currentGeneration: true,
            validTimestamp: true,
            trackedPresentation: tracksTarget,
            comparableFiInterval: comparableFiInterval,
            unexpectedFiTransition: unexpectedFiTransition,
            targetMissed: recordTargetMiss,
            severeLate: severeLate,
            outOfOrder: recordOutOfOrder,
            retargetBoundary: recordRetargetBoundary
        )
    }

    private func resetEstimatorsLocked() {
        realOnlyCadence.reset()
        interpolationCadence.reset()
        renderGpuCadence.reset()
        realOnlySelectedInterval = 0
        interpolationSelectedInterval = 0
        fasterRealOnlyConfirmations = 0
        fasterInterpolationConfirmations = 0
        strictReducedThirtyAcquired = false
        interpolationCadenceArmed = false
        interpolationCadenceGoodWindows = 0
        interpolationCadenceSlowWindows = 0
        interpolationGenerationAccumulator = 0
        lastUncappedSamplePacing = false
        currentMode = .unmanaged
        currentTargetFramesPerSecond = 0
        lastPresentedTime = 0
        lastActualRealPhase = 0
        lastRequestedRealPhase = 0
        // Interval statistics describe one display/sync contract.  Keeping
        // samples from the previous screen or fullscreen state would make the
        // histogram report a transition as persistent pacing jitter.
        // Accepted FI plans can survive a cadence reset without changing
        // displayGeneration. Report deltas must also match this reset epoch.
        presentedIntervalEpoch &+= 1
        presentedIntervalSum = 0
        presentedIntervalCount = 0
        intervalRingCount = 0
        intervalRingCursor = 0
        lastPresentationTrackedTarget = false
        lastPresentationTargetInterval = 0
        lastPresentationKind = nil
    }
}

/** One scheduler per CAMetalLayer; AppKit objects stay weakly referenced. */
final class MetallumExtendedProMotionSchedulerRegistry: @unchecked Sendable {
    static let shared = MetallumExtendedProMotionSchedulerRegistry()

    private final class Binding {
        weak var layer: CAMetalLayer?
        weak var view: NSView?
        let viewID: ObjectIdentifier?
        let scheduler: MetallumExtendedProMotionScheduler

        init(
            layer: CAMetalLayer,
            view: NSView?,
            scheduler: MetallumExtendedProMotionScheduler
        ) {
            self.layer = layer
            self.view = view
            self.viewID = view.map(ObjectIdentifier.init)
            self.scheduler = scheduler
        }
    }

    private let lock = NSLock()
    private var bindings: [ObjectIdentifier: Binding] = [:]

    private init() {
    }

    func bind(layer: CAMetalLayer, view: NSView) {
        let key = ObjectIdentifier(layer)
        lock.lock()
        let scheduler = bindings[key]?.scheduler ?? MetallumExtendedProMotionScheduler()
        bindings[key] = Binding(layer: layer, view: view, scheduler: scheduler)
        lock.unlock()
        if let window = view.window {
            update(window: window)
        }
    }

    func unbind(layer: CAMetalLayer) {
        lock.lock()
        bindings.removeValue(forKey: ObjectIdentifier(layer))
        lock.unlock()
    }

    func unbind(view: NSView) {
        let viewID = ObjectIdentifier(view)
        lock.lock()
        bindings = bindings.filter { _, binding in binding.viewID != viewID }
        lock.unlock()
    }

    func scheduler(for layer: CAMetalLayer) -> MetallumExtendedProMotionScheduler {
        let key = ObjectIdentifier(layer)
        lock.lock()
        if let existing = bindings[key]?.scheduler {
            lock.unlock()
            return existing
        }
        let scheduler = MetallumExtendedProMotionScheduler()
        bindings[key] = Binding(layer: layer, view: nil, scheduler: scheduler)
        lock.unlock()
        return scheduler
    }

    /** Must be called on the AppKit/main thread. */
    func update(window: NSWindow) {
        let next = Self.capture(window: window)
        lock.lock()
        let schedulers = bindings.values.compactMap { binding -> MetallumExtendedProMotionScheduler? in
            guard binding.view?.window === window else { return nil }
            return binding.scheduler
        }
        lock.unlock()
        for scheduler in schedulers {
            scheduler.updateDisplay(next)
        }
    }

    func report() -> [String: Any] {
        lock.lock()
        let scheduler = bindings.values.first?.scheduler
        lock.unlock()
        return scheduler?.snapshot().report ?? [
            "enabled": ProcessInfo.processInfo.environment["METALLUM_PROMOTION_SCHEDULER"] != "0",
            "mode": MetallumExtendedProMotionScheduler.Mode.unmanaged.rawValue
        ]
    }

    private static func capture(window: NSWindow) -> MetallumDisplayTimingSnapshot {
        guard let screen = window.screen else { return .unavailable }
        let rawDisplayID = screen.deviceDescription[
            NSDeviceDescriptionKey("NSScreenNumber")
        ] as? NSNumber
        return MetallumDisplayTimingSnapshot(
            displayID: rawDisplayID?.uint32Value ?? 0,
            maximumFramesPerSecond: max(screen.maximumFramesPerSecond, 0),
            minimumRefreshInterval: max(screen.minimumRefreshInterval, 0),
            maximumRefreshInterval: max(screen.maximumRefreshInterval, 0),
            displayUpdateGranularity: max(screen.displayUpdateGranularity, 0),
            lastDisplayUpdateTimestamp: max(screen.lastDisplayUpdateTimestamp, 0),
            fullscreen: isFullscreenPresentation(window: window, screen: screen),
            isBuiltin: rawDisplayID.map { CGDisplayIsBuiltin($0.uint32Value) != 0 } ?? false
        )
    }

    /**
     * GLFW monitor-attached fullscreen is normally a borderless NSWindow and
     * does not set AppKit's `.fullScreen` style bit.  Treating only that bit as
     * authoritative disabled ProMotion exactly in the Minecraft path.  A
     * borderless window whose frame covers its attached screen is the native
     * contract GLFW exposes; titled maximized windows deliberately stay out.
     */
    private static func isFullscreenPresentation(window: NSWindow, screen: NSScreen) -> Bool {
        if window.styleMask.contains(.fullScreen) {
            return true
        }
        guard !window.styleMask.contains(.titled) else { return false }
        let tolerance = max(1.0 / max(screen.backingScaleFactor, 1.0), 0.5)
        let frame = window.frame
        let screenFrame = screen.frame
        return abs(frame.origin.x - screenFrame.origin.x) <= tolerance
            && abs(frame.origin.y - screenFrame.origin.y) <= tolerance
            && abs(frame.width - screenFrame.width) <= tolerance
            && abs(frame.height - screenFrame.height) <= tolerance
    }
}

@_cdecl("metallum_frame_interpolation_manual_source_rate_v1")
public func metallum_frame_interpolation_manual_source_rate_v1(
    _ layer: CAMetalLayer?, _ outputTarget: Int32, _ userLimit: Int32, _ allowsSteadyThirty: Int32
) -> Int32 {
    guard let layer else { return 0 }
    return Int32(MetallumExtendedProMotionSchedulerRegistry.shared.scheduler(for: layer)
        .manualInterpolationSourceRate(outputTarget: Int(outputTarget), userLimit: Int(userLimit),
                                       allowsSteadyThirty: allowsSteadyThirty != 0))
}

/** Deterministic policy and precision-timer validation loaded by the native harness. */
@_cdecl("metallum_extended_promotion_scheduler_stress_v1")
public func metallum_extended_promotion_scheduler_stress_v1() -> Int32 {
    let adaptive = MetallumDisplayTimingSnapshot(
        displayID: 1,
        maximumFramesPerSecond: 120,
        minimumRefreshInterval: 1.0 / 120.0,
        maximumRefreshInterval: 1.0 / 48.0,
        displayUpdateGranularity: 0,
        lastDisplayUpdateTimestamp: 1,
        fullscreen: true,
        isBuiltin: true
    )
    let scheduler = MetallumExtendedProMotionScheduler(enabled: true)
    scheduler.updateDisplay(adaptive)
    guard scheduler.manualInterpolationSourceRate(outputTarget: 90, userLimit: 260, allowsSteadyThirty: true) == 45,
          scheduler.manualInterpolationSourceRate(outputTarget: 120, userLimit: 30, allowsSteadyThirty: true) == 30,
          scheduler.manualInterpolationSourceRate(outputTarget: 120, userLimit: 30, allowsSteadyThirty: false) == 0,
          scheduler.manualInterpolationSourceRate(outputTarget: 120, userLimit: 32, allowsSteadyThirty: true) == 0
    else { return -58 }

    // A 30-FPS renderer can hand sources over early/late according to how
    // much CPU encoding each frame needed. Reproduce capped render starts
    // from an observed Nether replay and validate the actual scheduler plan.
    let cappedScheduler = MetallumExtendedProMotionScheduler(enabled: true)
    cappedScheduler.updateDisplay(adaptive)
    let handoffIntervals = [0.047_14, 0.044_43, 0.028_65, 0.044_19, 0.019_95, 0.038_01, 0.023_81]
    var cappedDecision = MetallumExtendedProMotionScheduler.InterpolationDecision(
        plan: nil, rejection: .warmingUp
    )
    for index in 0..<48 {
        let handoff = handoffIntervals[index % handoffIntervals.count]
        let renderDelta: Float = index.isMultiple(of: 3) ? 0.034 : 0.033
        guard MetallumExtendedProMotionScheduler.productionCadenceDeltaSeconds(
            readyDeltaSeconds: handoff, renderDeltaSeconds: renderDelta, cappedThirty: false
        ) == handoff else { return -73 }
        cappedDecision = cappedScheduler.frameInterpolationPlan(
            realDeltaSeconds: MetallumExtendedProMotionScheduler.productionCadenceDeltaSeconds(
                readyDeltaSeconds: handoff, renderDeltaSeconds: renderDelta, cappedThirty: true
            ),
            displaySyncEnabled: true,
            allowsSteadyThirtyFps: true
        )
    }
    guard let cappedPlan = cappedDecision.plan,
          cappedDecision.historyEligible, cappedDecision.sourceHistoryCadenceArmed,
          abs(cappedPlan.targetFramesPerSecond - 60.0) < 0.000_1 else { return -74 }

    // The render timestamp is optional evidence for cadence. An invalid
    // sample keeps the original accepted-source clock and its existing gates.
    let acceptedDelta = 1.0 / 30.0
    let invalidRenderSamples: [Float] = [-.infinity, -0.01, 0, 0.001, 0.051, .infinity, .nan]
    for invalid in invalidRenderSamples {
        guard MetallumExtendedProMotionScheduler.productionCadenceDeltaSeconds(
            readyDeltaSeconds: acceptedDelta, renderDeltaSeconds: invalid, cappedThirty: true
        ) == acceptedDelta else { return -75 }
    }

    let warmupScheduler = MetallumExtendedProMotionScheduler(enabled: true)
    warmupScheduler.updateDisplay(adaptive)
    let warmupDecision = warmupScheduler.frameInterpolationPlan(
        realDeltaSeconds: 1.0 / 60.0,
            displaySyncEnabled: true
    )
    guard warmupDecision.plan == nil,
          warmupDecision.rejection == .warmingUp,
          warmupDecision.historyEligible else { return -21 }

    var decision = MetallumExtendedProMotionScheduler.InterpolationDecision(
        plan: nil,
        rejection: .warmingUp
    )
    for _ in 0..<8 {
        decision = scheduler.frameInterpolationPlan(
            realDeltaSeconds: 1.0 / 60.0,
            displaySyncEnabled: true
        )
    }
    guard let sixtyToOneTwenty = decision.plan,
          sixtyToOneTwenty.mode == .adaptiveRefresh,
          sixtyToOneTwenty.useTimedPresentation,
          abs(sixtyToOneTwenty.minimumPresentationDurationSeconds - 1.0 / 120.0)
            < 0.000_001,
          abs(sixtyToOneTwenty.targetFramesPerSecond - 120.0) < 0.5 else {
        return -1
    }
    guard decision.historyEligible else { return -20 }
    guard scheduler.canPresentAdaptivePanelFloorPairWithoutMidpoint(
        sixtyToOneTwenty, sourceIntervalSeconds: 1.0 / 60.0, onGlassActive: true
    ), !scheduler.canPresentAdaptivePanelFloorPairWithoutMidpoint(
        sixtyToOneTwenty, sourceIntervalSeconds: 1.0 / 60.0, onGlassActive: false
    ), !scheduler.canPresentAdaptivePanelFloorPairWithoutMidpoint(
        sixtyToOneTwenty, sourceIntervalSeconds: 1.0 / 59.0, onGlassActive: true
    ), !scheduler.canPresentAdaptivePanelFloorPairWithoutMidpoint(
        sixtyToOneTwenty, sourceIntervalSeconds: 1.0 / 65.0, onGlassActive: true
    ) else { return -65 }

    for (sourceFps, expectedOutputFps) in [(60.0, 120.0), (55.0, 110.0),
                                           (45.0, 90.0), (35.0, 70.0)] {
        let rateScheduler = MetallumExtendedProMotionScheduler(enabled: true)
        rateScheduler.updateDisplay(adaptive)
        var rateDecision = MetallumExtendedProMotionScheduler.InterpolationDecision(
            plan: nil, rejection: .warmingUp
        )
        for _ in 0..<8 {
            rateDecision = rateScheduler.frameInterpolationPlan(
                realDeltaSeconds: 1.0 / sourceFps,
                displaySyncEnabled: true
            )
        }
        guard let ratePlan = rateDecision.plan,
              ratePlan.mode == .adaptiveRefresh,
              abs(ratePlan.targetFramesPerSecond - expectedOutputFps) < 0.5,
              rateDecision.historyEligible else {
            return -40
        }
        guard rateScheduler.canPresentAdaptivePanelFloorPairWithoutMidpoint(
            ratePlan, sourceIntervalSeconds: 1.0 / sourceFps, onGlassActive: true
        ) == (sourceFps == 60) else { return -66 }
        if sourceFps == 60 {
            rateScheduler.updateDisplaySyncEnabled(false)
            guard !rateScheduler.canPresentAdaptivePanelFloorPairWithoutMidpoint(
                ratePlan, sourceIntervalSeconds: 1.0 / 60.0, onGlassActive: true
            ) else { return -67 }
            rateScheduler.updateDisplaySyncEnabled(true)
            guard !rateScheduler.canPresentAdaptivePanelFloorPairWithoutMidpoint(
                ratePlan, sourceIntervalSeconds: 1.0 / 60.0, onGlassActive: true
            ) else { return -68 }
        }
    }
    // A source above half refresh must cap total real+generated output at the
    // panel maximum by scheduling a fractional number of generated frames.
    let panelCappedScheduler = MetallumExtendedProMotionScheduler(enabled: true)
    panelCappedScheduler.updateDisplay(adaptive)
    var panelCappedAccepted = 0
    var panelCappedGenerated = 0
    for _ in 0..<600 {
        let panelCapped = panelCappedScheduler.frameInterpolationPlan(
            realDeltaSeconds: 1.0 / 65.0,
            displaySyncEnabled: true
        )
        guard let plan = panelCapped.plan,
              abs(plan.targetFramesPerSecond - 120.0) < 0.5 else {
            if panelCapped.plan != nil { return -46 }
            continue
        }
        panelCappedAccepted += 1
        guard panelCapped.historyEligible else { return -49 }
        if panelCapped.schedulesGeneratedFrame {
            panelCappedGenerated += 1
        }
    }
    guard panelCappedAccepted >= 500,
          panelCappedGenerated > 0,
          panelCappedGenerated < panelCappedAccepted else {
        return -47
    }
    let panelCappedOutputFps = 65.0
        * (1.0 + Double(panelCappedGenerated) / Double(panelCappedAccepted))
    guard abs(panelCappedOutputFps - 120.0) < 0.5 else {
        return -48
    }

    let belowFloorScheduler = MetallumExtendedProMotionScheduler(enabled: true)
    belowFloorScheduler.updateDisplay(adaptive)
    var belowFloorDecision = MetallumExtendedProMotionScheduler.InterpolationDecision(
        plan: nil, rejection: .warmingUp
    )
    for _ in 0..<16 {
        belowFloorDecision = belowFloorScheduler.frameInterpolationPlan(
            realDeltaSeconds: 1.0 / 34.99,
            displaySyncEnabled: true
        )
    }
    guard belowFloorDecision.plan == nil,
          belowFloorDecision.rejection == .realCadenceTooSlow,
          !belowFloorDecision.historyEligible else {
        return -41
    }
    // Recovery above the floor re-arms only after the same stable-window
    // evidence, and returns to the measured 2x target without changing caps.
    var recoveryDecision = belowFloorDecision
    for _ in 0..<16 {
        recoveryDecision = belowFloorScheduler.frameInterpolationPlan(
            realDeltaSeconds: 1.0 / 45.0,
            displaySyncEnabled: true
        )
    }
    guard let recoveredPlan = recoveryDecision.plan,
          abs(recoveredPlan.targetFramesPerSecond - 90.0) < 0.5 else {
        return -42
    }

    let adaptiveForty = MetallumExtendedProMotionScheduler(enabled: true)
    adaptiveForty.updateDisplay(adaptive)
    var fortyToEighty = MetallumExtendedProMotionScheduler.InterpolationDecision(
        plan: nil,
        rejection: .warmingUp
    )
    for _ in 0..<8 {
        fortyToEighty = adaptiveForty.frameInterpolationPlan(
            realDeltaSeconds: 1.0 / 40.0,
            displaySyncEnabled: true
        )
    }
    guard let adaptivePlan = fortyToEighty.plan,
          adaptivePlan.mode == .adaptiveRefresh,
          abs(adaptivePlan.targetFramesPerSecond - 80.0) < 0.5 else {
        return -2
    }

    // Real ProMotion panels advertise discrete update granularity, but the
    // requested FI interval remains the measured source interval / 2. The
    // display realizes this target with neighboring legal scan intervals.
    let granularAdaptive = MetallumDisplayTimingSnapshot(
        displayID: 1,
        maximumFramesPerSecond: 120,
        minimumRefreshInterval: 1.0 / 120.0,
        maximumRefreshInterval: 1.0 / 24.0,
        displayUpdateGranularity: 1.0 / 240.0,
        lastDisplayUpdateTimestamp: 1,
        fullscreen: true,
        isBuiltin: true
    )
    let granularThirty = MetallumExtendedProMotionScheduler(enabled: true)
    granularThirty.updateDisplay(granularAdaptive)
    var granularThirtyPlan: MetallumExtendedProMotionScheduler.Plan?
    for _ in 0..<48 {
        granularThirtyPlan = granularThirty.frameInterpolationPlan(
            realDeltaSeconds: 1.0 / 30.0, displaySyncEnabled: true, allowsSteadyThirtyFps: true
        ).plan
    }
    guard let granularThirtyPlan, granularThirtyPlan.usesDisplayAlignedPairCadence,
          abs(granularThirtyPlan.presentationIntervalSeconds - 1.0 / 60.0) < 0.000_001,
          abs(granularThirtyPlan.minimumPresentationDurationSeconds - (1.0 / 60.0 - 1.0 / 480.0))
            < 0.000_001 else { return -68 }

    let granularForty = MetallumExtendedProMotionScheduler(enabled: true)
    granularForty.updateDisplay(granularAdaptive)
    guard granularForty.manualInterpolationSourceRate(
            outputTarget: 80, userLimit: 260, allowsSteadyThirty: true) == 40 else { return -58 }
    var granularDecision = MetallumExtendedProMotionScheduler.InterpolationDecision(
        plan: nil,
        rejection: .warmingUp
    )
    for _ in 0..<8 {
        granularDecision = granularForty.frameInterpolationPlan(
            realDeltaSeconds: 0.0256,
            displaySyncEnabled: true
        )
    }
    guard let granularPlan = granularDecision.plan,
          abs(granularPlan.targetFramesPerSecond - (2.0 / 0.0256)) < 0.5,
          abs(granularForty.midpointSubmissionCompensationSeconds(for: granularPlan)
                - 1.0 / 960.0) < 0.000_001 else {
        return -24
    }
    let granularFortyFastSide = MetallumExtendedProMotionScheduler(enabled: true)
    granularFortyFastSide.updateDisplay(granularAdaptive)
    var granularFastDecision = MetallumExtendedProMotionScheduler.InterpolationDecision(
        plan: nil,
        rejection: .warmingUp
    )
    for _ in 0..<8 {
        granularFastDecision = granularFortyFastSide.frameInterpolationPlan(
            realDeltaSeconds: 0.0248,
            displaySyncEnabled: true
        )
    }
    guard let granularFastPlan = granularFastDecision.plan,
          abs(granularFastPlan.targetFramesPerSecond - (2.0 / 0.0248)) < 0.5 else {
        return -31
    }

    let realOnly = MetallumExtendedProMotionScheduler(enabled: true)
    realOnly.updateDisplay(adaptive)
    var realOnlyPlan = realOnly.realOnlyPlan(
        renderDeltaSeconds: 1.0 / 60.0,
        displaySyncEnabled: true
    )
    for _ in 0..<8 {
        realOnlyPlan = realOnly.realOnlyPlan(
            renderDeltaSeconds: 1.0 / 60.0,
            displaySyncEnabled: true
        )
    }
    guard realOnlyPlan.mode == .adaptiveRefresh,
          !realOnlyPlan.useTimedPresentation,
          abs(realOnlyPlan.targetFramesPerSecond - 120.0) < 0.5 else {
        return -3
    }

    guard let primingPlan = scheduler.frameInterpolationBaseRealPlan(
        displaySyncEnabled: true
    ), !primingPlan.useTimedPresentation,
       primingPlan.minimumPresentationDurationSeconds == 0,
       abs(primingPlan.targetFramesPerSecond - 60.0) < 0.5 else {
        return -4
    }

    let resetScheduler = MetallumExtendedProMotionScheduler(enabled: true)
    resetScheduler.updateDisplay(adaptive)
    var preResetPlan: MetallumExtendedProMotionScheduler.Plan?
    for _ in 0..<8 {
        preResetPlan = resetScheduler.frameInterpolationPlan(
            realDeltaSeconds: 1.0 / 60.0,
            displaySyncEnabled: true
        ).plan
    }
    guard let preResetPlan else { return -17 }
    resetScheduler.resetFrameInterpolationCadence()
    guard !resetScheduler.isCurrent(preResetPlan),
          resetScheduler.snapshot().mode == .unmanaged,
          resetScheduler.snapshot().targetFramesPerSecond == 0 else {
        return -18
    }
    for sample in 1...8 {
        let recovered = resetScheduler.frameInterpolationPlan(
            realDeltaSeconds: 1.0 / 60.0,
            displaySyncEnabled: true
        )
        if sample < 8 {
            guard recovered.plan == nil, recovered.rejection == .warmingUp else { return -19 }
        } else {
            guard let plan = recovered.plan,
                  plan.displayGeneration != preResetPlan.displayGeneration,
                  abs(plan.targetFramesPerSecond - 120.0) < 0.5 else { return -20 }
        }
    }

    let futureResetScheduler = MetallumExtendedProMotionScheduler(enabled: true)
    futureResetScheduler.updateDisplay(adaptive)
    var acceptedBeforeFutureReset: MetallumExtendedProMotionScheduler.Plan?
    for _ in 0..<8 {
        acceptedBeforeFutureReset = futureResetScheduler.frameInterpolationPlan(
            realDeltaSeconds: 1.0 / 60.0,
            displaySyncEnabled: true
        ).plan
    }
    guard let acceptedBeforeFutureReset else { return -25 }
    futureResetScheduler.resetFrameInterpolationCadence(preservingAcceptedPlans: true)
    guard futureResetScheduler.isCurrent(acceptedBeforeFutureReset),
          futureResetScheduler.snapshot().mode == .unmanaged else {
        return -26
    }

    let jitterScheduler = MetallumExtendedProMotionScheduler(enabled: true)
    jitterScheduler.updateDisplay(adaptive)
    var jitterDecision = MetallumExtendedProMotionScheduler.InterpolationDecision(
        plan: nil, rejection: .warmingUp
    )
    for delta in [1.0 / 60.0, 1.0 / 60.0, 1.0 / 60.0, 1.0 / 60.0,
                  1.0 / 60.0, 1.0 / 60.0, 0.015, 0.032] {
        jitterDecision = jitterScheduler.frameInterpolationPlan(
            realDeltaSeconds: delta, displaySyncEnabled: true
        )
    }
    guard jitterDecision.plan != nil else { return -5 }

    let tooSlowScheduler = MetallumExtendedProMotionScheduler(enabled: true)
    tooSlowScheduler.updateDisplay(adaptive)
    var tooSlow = MetallumExtendedProMotionScheduler.InterpolationDecision(
        plan: nil, rejection: .warmingUp
    )
    for _ in 0..<8 {
        tooSlow = tooSlowScheduler.frameInterpolationPlan(
            realDeltaSeconds: 1.0 / 25.0,
            displaySyncEnabled: true
        )
    }
    guard tooSlow.plan == nil, tooSlow.rejection == .realCadenceTooSlow,
          let tooSlowBase = tooSlowScheduler.frameInterpolationBaseRealPlan(
            displaySyncEnabled: true
          ), !tooSlowBase.useTimedPresentation else {
        return -21
    }

    // Exercise source jitter around the new 35-FPS inclusive floor. A stable
    // mean above the floor must keep its source-derived 2x target.
    let limiterJitterScheduler = MetallumExtendedProMotionScheduler(enabled: true)
    limiterJitterScheduler.updateDisplay(adaptive)
    var limiterJitterDecision = MetallumExtendedProMotionScheduler.InterpolationDecision(
        plan: nil, rejection: .warmingUp
    )
    for _ in 0..<8 {
        limiterJitterDecision = limiterJitterScheduler.frameInterpolationPlan(
            realDeltaSeconds: 1.0 / 35.0,
            displaySyncEnabled: true
        )
    }
    guard limiterJitterDecision.plan != nil else { return -32 }
    for index in 0..<300 {
        // 20% 29.0-ms wakes and 80% 27.8-ms wakes average ~35.66 FPS.
        // Two slow then eight fast samples preserve the 35-FPS floor and
        // exercise the scheduler's eight-sample faster-rate confirmation.
        let delta = index % 10 < 2 ? 0.029_0 : 0.027_8
        limiterJitterDecision = limiterJitterScheduler.frameInterpolationPlan(
            realDeltaSeconds: delta,
            displaySyncEnabled: true
        )
        guard let limiterJitterPlan = limiterJitterDecision.plan,
              (68.0...72.0).contains(limiterJitterPlan.targetFramesPerSecond) else {
            return -32
        }
    }
    guard let settledLimiterJitterPlan = limiterJitterDecision.plan,
          abs(settledLimiterJitterPlan.targetFramesPerSecond - (2.0 / 0.028_04)) < 0.5 else {
        return -45
    }

    let belowMinimumRateScheduler = MetallumExtendedProMotionScheduler(enabled: true)
    belowMinimumRateScheduler.updateDisplay(adaptive)
    var belowMinimumRate = MetallumExtendedProMotionScheduler.InterpolationDecision(
        plan: nil, rejection: .warmingUp
    )
    for _ in 0..<32 {
        belowMinimumRate = belowMinimumRateScheduler.frameInterpolationPlan(
            realDeltaSeconds: 1.0 / 29.0,
            displaySyncEnabled: true
        )
    }
    guard belowMinimumRate.plan == nil,
          belowMinimumRate.rejection == .realCadenceTooSlow else {
        return -33
    }

    let cadenceRecoveryScheduler = MetallumExtendedProMotionScheduler(enabled: true)
    cadenceRecoveryScheduler.updateDisplay(adaptive)
    var cadenceRecovery = MetallumExtendedProMotionScheduler.InterpolationDecision(
        plan: nil, rejection: .warmingUp
    )
    for _ in 0..<8 {
        cadenceRecovery = cadenceRecoveryScheduler.frameInterpolationPlan(
            realDeltaSeconds: 1.0 / 35.0,
            displaySyncEnabled: true
        )
    }
    guard cadenceRecovery.plan != nil else { return -34 }
    for _ in 0..<32 {
        cadenceRecovery = cadenceRecoveryScheduler.frameInterpolationPlan(
            realDeltaSeconds: 1.0 / 29.0,
            displaySyncEnabled: true
        )
    }
    guard cadenceRecovery.plan == nil,
          cadenceRecovery.rejection == .realCadenceTooSlow else {
        return -35
    }
    for _ in 0..<32 {
        cadenceRecovery = cadenceRecoveryScheduler.frameInterpolationPlan(
            realDeltaSeconds: 1.0 / 35.0,
            displaySyncEnabled: true
        )
    }
    guard let recoveredCadencePlan = cadenceRecovery.plan,
          abs(recoveredCadencePlan.targetFramesPerSecond - 70.0) < 0.5 else {
        return -46
    }

    // Source above half refresh is accepted at the panel cap; the quota starts
    // with real-only frames until enough generated-frame credit accumulates.
    let cappedRefreshScheduler = MetallumExtendedProMotionScheduler(enabled: true)
    cappedRefreshScheduler.updateDisplay(adaptive)
    var cappedRefresh = MetallumExtendedProMotionScheduler.InterpolationDecision(
        plan: nil, rejection: .warmingUp
    )
    for _ in 0..<8 {
        cappedRefresh = cappedRefreshScheduler.frameInterpolationPlan(
            realDeltaSeconds: 1.0 / 90.0, displaySyncEnabled: true
        )
    }
    guard let cappedRefreshPlan = cappedRefresh.plan,
          abs(cappedRefreshPlan.targetFramesPerSecond - 120.0) < 0.5,
          cappedRefresh.rejection == nil else {
        return -6
    }
    let noSync = scheduler.frameInterpolationPlan(
        realDeltaSeconds: 1.0 / 60.0,
        displaySyncEnabled: false
    )
    guard noSync.plan == nil, noSync.rejection == .displaySyncDisabled else {
        return -7
    }
    guard !scheduler.isCurrent(sixtyToOneTwenty) else { return -22 }
    var resynchronizedPlan: MetallumExtendedProMotionScheduler.Plan?
    for _ in 0..<8 {
        resynchronizedPlan = scheduler.frameInterpolationPlan(
            realDeltaSeconds: 1.0 / 60.0,
            displaySyncEnabled: true
        ).plan
    }
    guard let resynchronizedPlan,
          resynchronizedPlan.displayGeneration != sixtyToOneTwenty.displayGeneration else {
        return -23
    }

    let unmanagedRealOnly = realOnly.realOnlyPlan(
        renderDeltaSeconds: 1.0 / 60.0,
        displaySyncEnabled: false
    )
    guard unmanagedRealOnly.mode == .unmanaged,
          !unmanagedRealOnly.useTimedPresentation else {
        return -8
    }

    let windowed = MetallumDisplayTimingSnapshot(
        displayID: 1,
        maximumFramesPerSecond: 120,
        minimumRefreshInterval: 1.0 / 120.0,
        maximumRefreshInterval: 1.0 / 48.0,
        displayUpdateGranularity: 0,
        lastDisplayUpdateTimestamp: 2,
        fullscreen: false,
        isBuiltin: false
    )
    let windowedScheduler = MetallumExtendedProMotionScheduler(enabled: true)
    windowedScheduler.updateDisplay(windowed)
    let alignedPair = MetallumExtendedProMotionScheduler(enabled: true)
    let ordinaryPair = MetallumExtendedProMotionScheduler(enabled: true)
    alignedPair.updateDisplay(windowed)
    ordinaryPair.updateDisplay(windowed)
    var alignedPlans = 0
    var rejectedPlans = 0
    for source in 0..<240 {
        let delta = source < 16 ? 0.0162 : source >= 200 ? 1.0 / 55.0
            : source % 10 < 3 ? 0.0170 : 0.01653
        let candidate = alignedPair.frameInterpolationPlan(
            realDeltaSeconds: delta, displaySyncEnabled: true, fixedPanelSourceRate: 60
        )
        let ordinary = ordinaryPair.frameInterpolationPlan(
            realDeltaSeconds: delta, displaySyncEnabled: true
        )
        guard candidate.rejection == ordinary.rejection,
              candidate.historyEligible == ordinary.historyEligible,
              candidate.schedulesGeneratedFrame == ordinary.schedulesGeneratedFrame,
              candidate.plan?.presentationIntervalSeconds == ordinary.plan?.presentationIntervalSeconds else {
            return -60
        }
        if let plan = candidate.plan {
            guard plan.mode == .fixedRefresh, plan.usesDisplayAlignedPairCadence,
                  !plan.requiresProductionMidpointGate,
                  ordinary.plan?.requiresProductionMidpointGate == true,
                  abs(plan.minimumPresentationDurationSeconds - 1.0 / 120.0) < 0.000_001 else {
                return -61
            }
            alignedPlans += 1
        } else if candidate.rejection == .fixedCadenceMismatch {
            rejectedPlans += 1
        }
    }
    guard alignedPlans > 120, rejectedPlans > 20 else { return -62 }
    let incompatibleLimiter = MetallumExtendedProMotionScheduler(enabled: true)
    incompatibleLimiter.updateDisplay(windowed)
    var incompatibleDecision: MetallumExtendedProMotionScheduler.InterpolationDecision?
    for _ in 0..<16 {
        incompatibleDecision = incompatibleLimiter.frameInterpolationPlan(
            realDeltaSeconds: 1.0 / 60.0, displaySyncEnabled: true, fixedPanelSourceRate: 45
        )
    }
    guard let incompatiblePlan = incompatibleDecision?.plan,
          incompatiblePlan.requiresProductionMidpointGate,
          !incompatibleLimiter.canPresentAdaptivePanelFloorPairWithoutMidpoint(
              incompatiblePlan, sourceIntervalSeconds: 1.0 / 60.0, onGlassActive: true
          ) else { return -63 }
    let windowedRealOnly = windowedScheduler.realOnlyPlan(
        renderDeltaSeconds: 1.0 / 60.0,
        displaySyncEnabled: true
    )
    guard windowedRealOnly.mode == .fixedRefresh,
          !windowedRealOnly.useTimedPresentation else {
        return -9
    }
    let fixedLimiterJitterScheduler = MetallumExtendedProMotionScheduler(enabled: true)
    fixedLimiterJitterScheduler.updateDisplay(windowed)
    var fixedLimiterJitter = MetallumExtendedProMotionScheduler.InterpolationDecision(
        plan: nil,
        rejection: .warmingUp
    )
    for index in 0..<300 {
        fixedLimiterJitter = fixedLimiterJitterScheduler.frameInterpolationPlan(
            realDeltaSeconds: index % 10 < 3 ? 0.017_0 : 0.016_53,
            displaySyncEnabled: true
        )
        if index >= 15 {
            guard let plan = fixedLimiterJitter.plan,
                  plan.mode == .fixedRefresh,
                  abs(plan.targetFramesPerSecond - 120.0) < 0.5 else {
                return -36
            }
        }
    }
    var invalidWindowedFi = MetallumExtendedProMotionScheduler.InterpolationDecision(
        plan: nil,
        rejection: .warmingUp
    )
    for _ in 0..<8 {
        invalidWindowedFi = windowedScheduler.frameInterpolationPlan(
            realDeltaSeconds: 1.0 / 40.0,
            displaySyncEnabled: true
        )
    }
    guard invalidWindowedFi.plan == nil,
          invalidWindowedFi.rejection == .fixedCadenceMismatch,
          !invalidWindowedFi.historyEligible else {
        return -10
    }
    let steadyThirtyScheduler = MetallumExtendedProMotionScheduler(enabled: true)
    steadyThirtyScheduler.updateDisplay(windowed)
    var thirtyDecision = MetallumExtendedProMotionScheduler.InterpolationDecision(
        plan: nil,
        rejection: .warmingUp
    )
    for index in 0..<32 {
        thirtyDecision = steadyThirtyScheduler.frameInterpolationPlan(
            realDeltaSeconds: index.isMultiple(of: 2) ? 0.032_5 : 0.034_1,
            displaySyncEnabled: true,
            allowsSteadyThirtyFps: true
        )
        if index < 15, thirtyDecision.plan != nil { return -48 }
    }
    guard let thirtyPlan = thirtyDecision.plan,
          thirtyDecision.historyEligible,
          !thirtyPlan.requiresProductionMidpointGate,
          abs(thirtyPlan.minimumPresentationDurationSeconds - 1.0 / 60.0)
            < 0.000_001 else {
        return -49
    }
    thirtyDecision = steadyThirtyScheduler.frameInterpolationPlan(
        realDeltaSeconds: 0.039_5,
        displaySyncEnabled: true,
        allowsSteadyThirtyFps: true
    )
    guard thirtyDecision.plan?.usesDisplayAlignedPairCadence == true,
          thirtyDecision.historyEligible else { return -51 }
    thirtyDecision = steadyThirtyScheduler.frameInterpolationPlan(
        realDeltaSeconds: 0.027_5,
        displaySyncEnabled: true,
        allowsSteadyThirtyFps: true
    )
    guard thirtyDecision.plan == nil,
          thirtyDecision.rejection == .awaitingSteadyThirty,
          !thirtyDecision.historyEligible else { return -52 }
    for index in 0..<32 {
        // The average is still 30, but half the inputs would miss their slot.
        thirtyDecision = steadyThirtyScheduler.frameInterpolationPlan(
            realDeltaSeconds: (1.0 / 30.0) + (index.isMultiple(of: 2) ? 0.010 : -0.010),
            displaySyncEnabled: true,
            allowsSteadyThirtyFps: true
        )
    }
    guard thirtyDecision.plan == nil,
          thirtyDecision.rejection == .awaitingSteadyThirty,
          !thirtyDecision.historyEligible else {
        return -50
    }
    for _ in 0..<24 {
        thirtyDecision = steadyThirtyScheduler.frameInterpolationPlan(
            realDeltaSeconds: 1.0 / 30.0,
            displaySyncEnabled: true,
            allowsSteadyThirtyFps: true
        )
    }
    guard thirtyDecision.plan?.usesDisplayAlignedPairCadence == true,
          thirtyDecision.historyEligible else { return -53 }
    // A sustained mismatch has no display slot for a generated frame. It
    // must not keep feeding the GPU, and compatible cadence can recover on
    // the same display when the source stream changes.
    for _ in 0..<24 {
        invalidWindowedFi = windowedScheduler.frameInterpolationPlan(
            realDeltaSeconds: 1.0 / 40.0,
            displaySyncEnabled: true
        )
        guard invalidWindowedFi.plan == nil,
              invalidWindowedFi.rejection == .fixedCadenceMismatch,
              !invalidWindowedFi.historyEligible else { return -10 }
    }
    for _ in 0..<24 {
        invalidWindowedFi = windowedScheduler.frameInterpolationPlan(
            realDeltaSeconds: 1.0 / 60.0,
            displaySyncEnabled: true
        )
    }
    guard let recoveredWindowedPlan = invalidWindowedFi.plan,
          recoveredWindowedPlan.mode == .fixedRefresh,
          invalidWindowedFi.historyEligible else { return -10 }
    windowedScheduler.updateDisplay(granularAdaptive)
    guard windowedScheduler.validationStatus(for: recoveredWindowedPlan) == .staleDisplayPlan else { return -10 }
    for _ in 0..<8 {
        invalidWindowedFi = windowedScheduler.frameInterpolationPlan(
            realDeltaSeconds: 1.0 / 56.75,
            displaySyncEnabled: true
        )
    }
    guard invalidWindowedFi.plan?.mode == .adaptiveRefresh,
          invalidWindowedFi.adaptiveSchedulingActive,
          invalidWindowedFi.historyEligible else { return -10 }

    let fixedRefresh120 = MetallumDisplayTimingSnapshot(
        displayID: 2,
        maximumFramesPerSecond: 120,
        minimumRefreshInterval: 1.0 / 120.0,
        maximumRefreshInterval: 1.0 / 120.0,
        displayUpdateGranularity: 1.0 / 120.0,
        lastDisplayUpdateTimestamp: 2,
        fullscreen: true,
        isBuiltin: true
    )
    scheduler.updateDisplay(fixedRefresh120)
    var fixedDecision = scheduler.frameInterpolationPlan(
        realDeltaSeconds: 1.0 / 60.0,
        displaySyncEnabled: true
    )
    for _ in 0..<7 {
        fixedDecision = scheduler.frameInterpolationPlan(
            realDeltaSeconds: 1.0 / 60.0,
            displaySyncEnabled: true
        )
    }
    guard let fixedPlan = fixedDecision.plan,
          fixedPlan.mode == .fixedRefresh,
          abs(fixedPlan.targetFramesPerSecond - 120.0) < 0.5 else {
        return -11
    }
    let fixedNonRepresentable = MetallumExtendedProMotionScheduler(enabled: true)
    fixedNonRepresentable.updateDisplay(fixedRefresh120)
    guard fixedNonRepresentable.manualInterpolationSourceRate(
            outputTarget: 80, userLimit: 260, allowsSteadyThirty: true) == 0,
          fixedNonRepresentable.manualInterpolationSourceRate(
            outputTarget: 120, userLimit: 260, allowsSteadyThirty: true) == 60,
          fixedNonRepresentable.manualInterpolationSourceRate(
            outputTarget: 60, userLimit: 260, allowsSteadyThirty: true) == 30
    else { return -59 }
    var fixedNonRepresentableDecision = MetallumExtendedProMotionScheduler.InterpolationDecision(
        plan: nil, rejection: .warmingUp
    )
    for _ in 0..<16 {
        fixedNonRepresentableDecision = fixedNonRepresentable.frameInterpolationPlan(
            realDeltaSeconds: 1.0 / 55.0,
            displaySyncEnabled: true
        )
    }
    guard fixedNonRepresentableDecision.plan == nil,
          fixedNonRepresentableDecision.rejection == .fixedCadenceMismatch else {
        return -43
    }
    let fixedCappedSource = MetallumExtendedProMotionScheduler(enabled: true)
    fixedCappedSource.updateDisplay(fixedRefresh120)
    var fixedCappedDecision = MetallumExtendedProMotionScheduler.InterpolationDecision(
        plan: nil, rejection: .warmingUp
    )
    for _ in 0..<16 {
        fixedCappedDecision = fixedCappedSource.frameInterpolationPlan(
            realDeltaSeconds: 1.0 / 65.0,
            displaySyncEnabled: true
        )
    }
    guard fixedCappedDecision.plan == nil,
          fixedCappedDecision.rejection == .fixedCadenceMismatch else {
        return -49
    }
    guard !scheduler.isCurrent(sixtyToOneTwenty) else { return -12 }

    let callbackOrder = MetallumExtendedProMotionScheduler(enabled: true)
    callbackOrder.updateDisplay(adaptive)
    let generatedBefore = metallum_frame_interpolation_presented_generated_count_v1()
    callbackOrder.recordPresentationForTests(
        kind: .generated, presentedTime: 10.0, targetInterval: 1.0 / 120.0
    )
    callbackOrder.recordPresentationForTests(
        kind: .interpolatedReal, presentedTime: 10.0 + 1.0 / 120.0,
        targetInterval: 1.0 / 120.0
    )
    guard callbackOrder.snapshot().outOfOrderPresentations == 0 else { return -13 }
    callbackOrder.recordPresentationForTests(
        kind: .generated, presentedTime: 10.0 + 0.5 / 120.0,
        targetInterval: 1.0 / 120.0
    )
    guard callbackOrder.snapshot().outOfOrderPresentations == 1 else { return -14 }
    guard metallum_frame_interpolation_presented_generated_count_v1()
            == generatedBefore + 2 else {
        return -15
    }
    callbackOrder.recordPresentationForTests(
        kind: .generated, presentedTime: 0, targetInterval: 1.0 / 120.0
    )
    guard metallum_frame_interpolation_presented_generated_count_v1()
            == generatedBefore + 2 else {
        return -16
    }
    let afterOutOfOrder = callbackOrder.recordPresentationForTests(
        kind: .generated, presentedTime: 10.0 + 2.0 / 120.0, targetInterval: 1.0 / 120.0
    )
    guard afterOutOfOrder.comparableFiInterval,
          !afterOutOfOrder.unexpectedFiTransition,
          !afterOutOfOrder.outOfOrder else { return -51 }

    let targetBoundary = MetallumExtendedProMotionScheduler(enabled: true)
    targetBoundary.updateDisplay(adaptive)
    targetBoundary.recordPresentationForTests(
        kind: .realOnly,
        presentedTime: 20.0,
        targetInterval: 1.0 / 40.0,
        tracksTarget: false
    )
    targetBoundary.recordPresentationForTests(
        kind: .generated,
        presentedTime: 20.025,
        targetInterval: 1.0 / 80.0
    )
    guard targetBoundary.snapshot().targetMisses == 0 else { return -27 }
    targetBoundary.recordPresentationForTests(
        kind: .interpolatedReal,
        presentedTime: 20.050,
        targetInterval: 1.0 / 80.0
    )
    guard targetBoundary.snapshot().targetMisses == 1 else { return -28 }

    let granularTarget = MetallumExtendedProMotionScheduler(enabled: true)
    granularTarget.updateDisplay(granularAdaptive)
    granularTarget.recordPresentationForTests(
        kind: .generated,
        presentedTime: 30.0,
        targetInterval: 1.0 / 80.0
    )
    granularTarget.recordPresentationForTests(
        kind: .interpolatedReal,
        presentedTime: 30.0 + 1.0 / 60.0,
        targetInterval: 1.0 / 80.0
    )
    guard granularTarget.snapshot().targetMisses == 0 else { return -29 }
    granularTarget.recordPresentationForTests(
        kind: .generated,
        presentedTime: 30.0 + 1.0 / 60.0 + 1.0 / 48.0,
        targetInterval: 1.0 / 80.0
    )
    guard granularTarget.snapshot().targetMisses == 1 else { return -30 }

    // 90-Hz average output on a 120-Hz ProMotion panel uses legal adjacent
    // scan intervals (one 8.33 ms step and two 12.5 ms steps per cycle).
    // These are panel-quantized presentations, not target misses or retargets.
    let ninetyHertzFeedback = MetallumExtendedProMotionScheduler(enabled: true)
    ninetyHertzFeedback.updateDisplay(granularAdaptive)
    var ninetyTime = 50.0
    for sample in 0..<13 {
        let kind: MetallumExtendedProMotionScheduler.PresentationKind =
            sample.isMultiple(of: 2) ? .generated : .interpolatedReal
        ninetyHertzFeedback.recordPresentationForTests(
            kind: kind, presentedTime: ninetyTime, targetInterval: 1.0 / 90.0
        )
        if sample < 12 {
            let cycle = sample % 3
            ninetyTime += cycle == 0 ? 1.0 / 120.0 : 1.0 / 80.0
        }
    }
    let ninetyFeedback = ninetyHertzFeedback.snapshot()
    guard ninetyFeedback.targetMisses == 0,
          ninetyFeedback.retargetBoundaries == 0,
          ninetyFeedback.presentedIntervalSampleCount == 12,
          abs(ninetyFeedback.presentedIntervalSumSeconds / 12.0 - 1.0 / 90.0) < 0.000_01 else {
        return -44
    }

    let retargeted = MetallumExtendedProMotionScheduler(enabled: true)
    retargeted.updateDisplay(granularAdaptive)
    retargeted.recordPresentationForTests(
        kind: .generated,
        presentedTime: 40.0,
        targetInterval: 1.0 / 60.0
    )
    retargeted.recordPresentationForTests(
        kind: .interpolatedReal,
        presentedTime: 40.025,
        targetInterval: 1.0 / 80.0
    )
    guard retargeted.snapshot().targetMisses == 0,
          retargeted.snapshot().retargetBoundaries == 1 else { return -31 }

    // Scalar exports permit report-boundary means from actual presentedTime
    // callbacks. First/duplicate/invalid/out-of-order callbacks add no interval.
    let intervalExports = MetallumExtendedProMotionScheduler(enabled: true)
    intervalExports.updateDisplay(adaptive)
    let emptyIntervals = intervalExports.snapshot()
    guard emptyIntervals.presentedIntervalSampleCount == 0,
          emptyIntervals.presentedIntervalSumSeconds == 0,
          emptyIntervals.lastPresentedTimeSeconds == 0 else { return -50 }
    intervalExports.recordPresentationForTests(
        kind: .realOnly, presentedTime: 50.0, targetInterval: 0,
        tracksTarget: false
    )
    let seededIntervals = intervalExports.snapshot()
    guard seededIntervals.presentedIntervalSampleCount == 0,
          seededIntervals.presentedIntervalSumSeconds == 0,
          seededIntervals.lastPresentedTimeSeconds == 50.0 else { return -51 }
    intervalExports.recordPresentationForTests(
        kind: .generated, presentedTime: 50.125, targetInterval: 0,
        tracksTarget: false
    )
    let firstInterval = intervalExports.snapshot()
    intervalExports.recordPresentationForTests(
        kind: .interpolatedReal, presentedTime: 50.375, targetInterval: 0,
        tracksTarget: false
    )
    let secondInterval = intervalExports.snapshot()
    guard firstInterval.presentedIntervalSampleCount == 1,
          firstInterval.presentedIntervalSumSeconds == 0.125,
          secondInterval.presentedIntervalSampleCount == 2,
          secondInterval.presentedIntervalSumSeconds == 0.375,
          secondInterval.lastPresentedTimeSeconds == 50.375,
          secondInterval.presentedIntervalEpoch == firstInterval.presentedIntervalEpoch,
          secondInterval.presentedRealOnly == 1,
          secondInterval.presentedGenerated == 1,
          secondInterval.presentedInterpolatedReal == 1 else { return -52 }
    let deltaCount = secondInterval.presentedIntervalSampleCount
        - firstInterval.presentedIntervalSampleCount
    let deltaSum = secondInterval.presentedIntervalSumSeconds
        - firstInterval.presentedIntervalSumSeconds
    guard deltaCount == 1, deltaSum / Double(deltaCount) == 0.250 else { return -53 }
    for timestamp in [0.0, Double.nan, 50.375, 50.250] {
        intervalExports.recordPresentationForTests(
            kind: .realOnly, presentedTime: timestamp, targetInterval: 0,
            tracksTarget: false
        )
    }
    let ignoredIntervals = intervalExports.snapshot()
    guard ignoredIntervals.presentedIntervalSampleCount == 2,
          ignoredIntervals.presentedIntervalSumSeconds == 0.375,
          ignoredIntervals.lastPresentedTimeSeconds == 50.375,
          ignoredIntervals.skippedPresentations == 2,
          ignoredIntervals.outOfOrderPresentations == 1,
          ignoredIntervals.report["on_panel_interval_samples"] as? UInt64 == 2,
          ignoredIntervals.report["on_panel_interval_sum_seconds"] as? Double == 0.375,
          ignoredIntervals.report["on_panel_last_presented_time_seconds"] as? Double == 50.375,
          ignoredIntervals.report["on_panel_interval_epoch"] as? UInt64
            == ignoredIntervals.presentedIntervalEpoch else { return -54 }
    let exactPanelExport = ProcessInfo.processInfo.environment["METALLUM_BENCHMARK_PANEL_INTERVALS"] == "1"
    if exactPanelExport {
        guard ignoredIntervals.report["on_panel_recent_intervals_ns"] as? [UInt64]
                == [125_000_000, 250_000_000],
              ignoredIntervals.report["on_panel_recent_interval_end_kinds"] as? [UInt8] == [1, 2],
              ignoredIntervals.report["on_panel_endpoint_samples"] as? UInt64 == 3,
              ignoredIntervals.report["on_panel_endpoint_discards"] as? UInt64 == 4,
              ignoredIntervals.lastPanelEndpointDiscardTime > 0,
              ignoredIntervals.report["on_panel_recent_endpoints"] as? [[UInt64]] == [
                [50_000_000_000, 0, ignoredIntervals.displayGeneration],
                [50_125_000_000, 1, ignoredIntervals.displayGeneration],
                [50_375_000_000, 2, ignoredIntervals.displayGeneration]
              ] else { return -64 }
    } else {
        guard ignoredIntervals.report["on_panel_recent_intervals_ns"] == nil,
              ignoredIntervals.report["on_panel_recent_interval_end_kinds"] == nil,
              ignoredIntervals.report["on_panel_endpoint_samples"] == nil,
              ignoredIntervals.report["on_panel_recent_endpoints"] == nil
            else { return -64 }
    }
    intervalExports.resetFrameInterpolationCadence(preservingAcceptedPlans: true)
    let sameGenerationReset = intervalExports.snapshot()
    guard sameGenerationReset.displayGeneration == ignoredIntervals.displayGeneration,
          sameGenerationReset.presentedIntervalEpoch
            == ignoredIntervals.presentedIntervalEpoch + 1,
          sameGenerationReset.presentedIntervalSampleCount == 0,
          sameGenerationReset.presentedIntervalSumSeconds == 0,
          sameGenerationReset.lastPresentedTimeSeconds == 0,
          sameGenerationReset.presentedGenerated == ignoredIntervals.presentedGenerated
            else { return -55 }
    intervalExports.recordPresentationForTests(
        kind: .realOnly, presentedTime: 80.0, targetInterval: 0,
        tracksTarget: false
    )
    let afterSoftReset = intervalExports.snapshot()
    guard afterSoftReset.presentedIntervalSampleCount == 0 else { return -56 }
    if exactPanelExport {
        guard afterSoftReset.panelEndpointSamples == 4,
              afterSoftReset.panelEndpoints.map(\.nanoseconds) == [
                50_000_000_000, 50_125_000_000, 50_375_000_000, 80_000_000_000
              ], afterSoftReset.panelEndpoints.last?.displayGeneration == sameGenerationReset.displayGeneration
            else { return -65 }
        intervalExports.recordPresentationForTests(kind: .generated, presentedTime: 79.0,
                targetInterval: 0, tracksTarget: false)
        intervalExports.recordPresentationForTests(kind: .generated, presentedTime: 81.0,
                targetInterval: 0, tracksTarget: false,
                planGeneration: sameGenerationReset.displayGeneration &+ 1)
        guard intervalExports.snapshot().panelEndpointSamples == 4 else { return -66 }
        let wrapScheduler = MetallumExtendedProMotionScheduler(enabled: true)
        wrapScheduler.updateDisplay(adaptive)
        for index in 1...4100 {
            wrapScheduler.recordPresentationForTests(kind: .realOnly,
                    presentedTime: Double(index), targetInterval: 0, tracksTarget: false)
        }
        let wrapped = wrapScheduler.snapshot()
        guard wrapped.panelEndpointSamples == 4100, wrapped.panelEndpoints.count == 4096,
              wrapped.panelEndpoints.first?.nanoseconds == 5_000_000_000,
              wrapped.panelEndpoints.last?.nanoseconds == 4_100_000_000_000 else { return -67 }
    }
    intervalExports.updateDisplaySyncEnabled(false)
    let displayReset = intervalExports.snapshot()
    guard displayReset.displayGeneration == sameGenerationReset.displayGeneration + 1,
          displayReset.presentedIntervalEpoch == sameGenerationReset.presentedIntervalEpoch + 1,
          displayReset.presentedIntervalSampleCount == 0,
          displayReset.presentedIntervalSumSeconds == 0,
          displayReset.lastPresentedTimeSeconds == 0 else { return -57 }

    // Explicit uncapped policy follows each source sample directly and does
    // not wait for the legacy rolling-window admission or retarget hysteresis.
    let uncappedSampleScheduler = MetallumExtendedProMotionScheduler(enabled: true)
    uncappedSampleScheduler.updateDisplay(adaptive)
    let uncappedSixty = uncappedSampleScheduler.frameInterpolationPlan(
        realDeltaSeconds: 1.0 / 60.0,
        displaySyncEnabled: true,
        uncappedSamplePacing: true
    )
    guard let uncappedSixtyPlan = uncappedSixty.plan,
          abs(uncappedSixtyPlan.targetFramesPerSecond - 120.0) < 0.5,
          uncappedSixty.schedulesGeneratedFrame,
          uncappedSixty.historyEligible,
          uncappedSixty.sourceHistoryWindowSampleCount == 1 else { return -74 }
    let uncappedFifty = uncappedSampleScheduler.frameInterpolationPlan(
        realDeltaSeconds: 1.0 / 50.0,
        displaySyncEnabled: true,
        uncappedSamplePacing: true
    )
    guard let uncappedFiftyPlan = uncappedFifty.plan,
          abs(uncappedFiftyPlan.targetFramesPerSecond - 100.0) < 0.5,
          uncappedFifty.historyEligible else { return -75 }

    let adaptiveTargetCap = MetallumExtendedProMotionScheduler(enabled: true)
    adaptiveTargetCap.updateDisplay(adaptive)
    var adaptiveTargetDecision = MetallumExtendedProMotionScheduler.InterpolationDecision(
        plan: nil, rejection: .warmingUp
    )
    for _ in 0..<16 {
        adaptiveTargetDecision = adaptiveTargetCap.frameInterpolationPlan(
            realDeltaSeconds: 1.0 / 50.0,
            displaySyncEnabled: true,
            requestedTargetFps: 100
        )
    }
    guard let adaptiveTargetPlan = adaptiveTargetDecision.plan,
          adaptiveTargetPlan.targetFramesPerSecond <= 100.5,
          adaptiveTargetPlan.targetFramesPerSecond >= 99.5 else { return -79 }

    // A fixed 60-Hz panel can show a steady 30->60 pair. With 60 real FPS
    // there is no extra display slot.
    let fixedSixtyDisplay = MetallumDisplayTimingSnapshot(
        displayID: 2,
        maximumFramesPerSecond: 60,
        minimumRefreshInterval: 1.0 / 60.0,
        maximumRefreshInterval: 1.0 / 60.0,
        displayUpdateGranularity: 0,
        lastDisplayUpdateTimestamp: 1,
        fullscreen: true,
        isBuiltin: true
    )
    let uncappedFixedSixty = MetallumExtendedProMotionScheduler(enabled: true)
    uncappedFixedSixty.updateDisplay(fixedSixtyDisplay)
    let thirtyToSixty = uncappedFixedSixty.frameInterpolationPlan(
        realDeltaSeconds: 1.0 / 30.0,
        displaySyncEnabled: true,
        uncappedSamplePacing: true
    )
    guard let thirtyToSixtyPlan = thirtyToSixty.plan,
          abs(thirtyToSixtyPlan.targetFramesPerSecond - 60.0) < 0.5,
          thirtyToSixtyPlan.usesDisplayAlignedPairCadence,
          thirtyToSixty.schedulesGeneratedFrame else { return -76 }
    let sixtyRealOnly = uncappedFixedSixty.frameInterpolationPlan(
        realDeltaSeconds: 1.0 / 60.0,
        displaySyncEnabled: true,
        uncappedSamplePacing: true
    )
    guard let sixtyRealOnlyPlan = sixtyRealOnly.plan,
          abs(sixtyRealOnlyPlan.targetFramesPerSecond - 60.0) < 0.5,
          sixtyRealOnly.rejection == .realCadenceTooFast,
          !sixtyRealOnly.schedulesGeneratedFrame else { return -77 }
    var fixedSixtyGeneratedCount = 0
    for _ in 0..<5 {
        let fractionalPanelPlan = uncappedFixedSixty.frameInterpolationPlan(
            realDeltaSeconds: 1.0 / 50.0,
            displaySyncEnabled: true,
            allowsSteadyThirtyFps: true,
            uncappedSamplePacing: true
        )
        guard let fractionalPlan = fractionalPanelPlan.plan,
              fractionalPlan.targetFramesPerSecond <= 60.5 else { return -80 }
        if fractionalPanelPlan.schedulesGeneratedFrame {
            fixedSixtyGeneratedCount += 1
        }
    }
    guard fixedSixtyGeneratedCount == 1 else { return -81 }

    // A selected target is an upper bound; a fixed 120-Hz panel must not
    // round an unsupported 100-Hz request upward to 120.
    let fixedOneTwenty = MetallumExtendedProMotionScheduler(enabled: true)
    fixedOneTwenty.updateDisplay(windowed)
    let uncappedFixedEighty = fixedOneTwenty.frameInterpolationPlan(
        realDeltaSeconds: 1.0 / 40.0,
        displaySyncEnabled: true,
        uncappedSamplePacing: true
    )
    guard let fixedEightyPlan = uncappedFixedEighty.plan,
          abs(fixedEightyPlan.targetFramesPerSecond - 80.0) < 0.5,
          fixedEightyPlan.requiresProductionMidpointGate,
          uncappedFixedEighty.schedulesGeneratedFrame else { return -82 }
    var targetCappedDecision = MetallumExtendedProMotionScheduler.InterpolationDecision(
        plan: nil, rejection: .warmingUp
    )
    for _ in 0..<16 {
        targetCappedDecision = fixedOneTwenty.frameInterpolationPlan(
            realDeltaSeconds: 1.0 / 50.0,
            displaySyncEnabled: true,
            requestedTargetFps: 100
        )
    }
    guard targetCappedDecision.plan == nil,
          targetCappedDecision.rejection == .fixedCadenceMismatch else { return -78 }

    let timer = MetallumPrecisionDeadlineTimer()
    let start = MetallumMonotonicClock.nowNanoseconds()
    guard timer.wait(untilNanoseconds: start + 2_000_000) else { return -11 }
    let elapsed = MetallumMonotonicClock.nowNanoseconds() - start
    guard elapsed >= 1_500_000, elapsed < 500_000_000 else { return -12 }
    return 1
}


@_cdecl("metallum_reduced_steady_thirty_hysteresis_probe_stress_v1")
public func metallum_reduced_steady_thirty_hysteresis_probe_stress_v1() -> Int32 {
    let exactPanel = MetallumDisplayTimingSnapshot(
        displayID: 1, maximumFramesPerSecond: 120, minimumRefreshInterval: 1.0 / 120.0,
        maximumRefreshInterval: 1.0 / 48.0, displayUpdateGranularity: 1.0 / 240.0,
        lastDisplayUpdateTimestamp: 1, fullscreen: true, isBuiltin: true
    )
    let scheduler = MetallumExtendedProMotionScheduler(enabled: true)
    scheduler.updateDisplay(exactPanel)
    func sample(_ seconds: Double) -> MetallumExtendedProMotionScheduler.InterpolationDecision {
        scheduler.frameInterpolationPlan(
            realDeltaSeconds: seconds, displaySyncEnabled: true, allowsSteadyThirtyFps: true,
            allowsReducedTemporalCadenceHold: true
        )
    }
    let base = 1.0 / 30.0
    for _ in 0..<24 { _ = sample(base) }
    guard sample(base).plan?.usesDisplayAlignedPairCadence == true else { return -1 }
    let slow = sample(0.039)
    guard slow.plan == nil, slow.historyEligible,
          sample(base).plan?.targetFramesPerSecond == 60 else { return -2 }
    let fast = sample(0.027)
    guard fast.plan == nil, fast.historyEligible,
          sample(base).plan?.targetFramesPerSecond == 60 else { return -3 }
    let severe = sample(0.046)
    guard severe.plan == nil, !severe.historyEligible else { return -4 }
    scheduler.resetFrameInterpolationCadence()
    guard sample(base).plan == nil else { return -5 }
    return 1
}


@_cdecl("metallum_phase_feedback_probe_stress_v1")
public func metallum_phase_feedback_probe_stress_v1() -> Int32 {
    let step = 1.0 / 60.0
    func forecast(_ anchor: Double, _ previous: Double, _ now: Double) -> MetallumExtendedProMotionScheduler.PairPhase? {
        MetallumExtendedProMotionScheduler.forecastPairPhase(anchor: anchor, lastRequest: previous, now: now, step: step)
    }
    guard let first = forecast(1, 0, 1.005),
          abs(first.generated - (1 + step)) < 1e-6,
          abs(first.real - first.generated - step) < 1e-6,
          let second = forecast(first.real + 0.004, first.real, first.real + 0.008),
          abs(second.generated - (first.real + 0.004 + step)) < 1e-6,
          forecast(1, 0, 1.081) == nil,
          forecast(1, first.real + step, 1.008) == nil,
          forecast(0, 0, 1) == nil else { return -1 }
    return 1
}
