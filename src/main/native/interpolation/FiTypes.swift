import Foundation
import Metal
import MetalFX
import QuartzCore

enum ProductionPresentationOutcome {
    case presented
    case dropped
    case failed

    var recordsGeneratedPresentationFailure: Bool {
        if case .failed = self { return true }
        return false
    }

    var dropsGeneratedMember: Bool {
        if case .presented = self { return false }
        return true
    }
}

enum ProductionPlanDisposition: Equatable {
    case proceed
    case dropOptionalGenerated
    case inputHistoryInvalid
    case schedulerUnavailable
}

// Source flags are carried by the existing prepare-v2 Int32 argument.
enum ProductionSourceFlags {
    static let spatialHdrPrecomposed: Int32 = 1 << 0
    static let steadyThirtyFps: Int32 = 1 << 1
    static let targetFpsLimited: Int32 = 1 << 2
    static let uncappedSamplePacing: Int32 = 1 << 3
    static let panelSourceRateShift: Int32 = 8
    static let panelSourceRateMask: Int32 = 0xff << panelSourceRateShift
    static let targetFpsShift: Int32 = 16
    static let targetFpsMask: Int32 = 0x3ff << targetFpsShift
}

extension MetallumFrameInterpolationCoordinator {
    struct Key: Hashable {
        let deviceID: ObjectIdentifier
        let layerID: ObjectIdentifier
        let width: Int
        let height: Int
        let drawableWidth: Int
        let drawableHeight: Int
        let inputWidth: Int
        let inputHeight: Int
        let pixelFormat: MTLPixelFormat
        let rendererGeneration: UInt64
        /// Spatial scalers are not MTLFXFrameInterpolatableScaler instances.
        /// Keep this immutable in the generation key so history can never cross
        /// between linked-Temporal and standalone Spatial interpolation.
        let usesSpatialInputs: Bool
        let usesDynamicTemporalInputs: Bool

        var borrowsProducerInputs: Bool { usesSpatialInputs || usesDynamicTemporalInputs }

        /// Spatial synthesizes at the render extent.
        /// Linked Temporal preserves its original display-sized SDK path.
        var usesStandaloneInterpolation: Bool { usesSpatialInputs }
        var worldWidth: Int { usesStandaloneInterpolation ? inputWidth : width }
        var worldHeight: Int { usesStandaloneInterpolation ? inputHeight : height }

        var isDrawableSized: Bool {
            width > 0 && height > 0
        }

        init?(
            device: MTLDevice,
            layer: CAMetalLayer,
            width: Int,
            height: Int,
            pixelFormat: MTLPixelFormat,
            rendererGeneration: UInt64
        ) {
            guard width >= 0,
                  height >= 0,
                  pixelFormat != .invalid,
                  layer.device === device else {
                return nil
            }
            self.deviceID = ObjectIdentifier(device)
            self.layerID = ObjectIdentifier(layer)
            self.width = width
            self.height = height
            self.drawableWidth = width
            self.drawableHeight = height
            // The stage-4/8 validation ABI only supplied output extent.  It
            // intentionally retains its historical half-resolution test
            // profile; production v2 provides the exact fixed-Temporal input
            // extent below.
            self.inputWidth = max(width / 2, 1)
            self.inputHeight = max(height / 2, 1)
            self.pixelFormat = pixelFormat
            self.rendererGeneration = rendererGeneration
            self.usesSpatialInputs = false
            self.usesDynamicTemporalInputs = false
        }

        init?(
            device: MTLDevice,
            layer: CAMetalLayer,
            inputWidth: Int,
            inputHeight: Int,
            width: Int,
            height: Int,
            pixelFormat: MTLPixelFormat,
            rendererGeneration: UInt64,
            usesSpatialInputs: Bool = false,
            usesDynamicTemporalInputs: Bool = false
        ) {
            guard inputWidth > 0,
                  inputHeight > 0,
                  width > 0,
                  height > 0,
                  pixelFormat != .invalid,
                  layer.device === device else {
                return nil
            }
            self.deviceID = ObjectIdentifier(device)
            self.layerID = ObjectIdentifier(layer)
            self.width = width
            self.height = height
            let drawableSize = layer.drawableSize
            self.drawableWidth = drawableSize.width >= 1 && drawableSize.width <= CGFloat(Int32.max)
                ? Int(drawableSize.width.rounded()) : width
            self.drawableHeight = drawableSize.height >= 1 && drawableSize.height <= CGFloat(Int32.max)
                ? Int(drawableSize.height.rounded()) : height
            self.inputWidth = inputWidth
            self.inputHeight = inputHeight
            self.pixelFormat = pixelFormat
            self.rendererGeneration = rendererGeneration
            self.usesSpatialInputs = usesSpatialInputs
            self.usesDynamicTemporalInputs = usesDynamicTemporalInputs
        }
    }

    enum SlotState {
        case free
        case realFrameReserved
        case history
    }

    /**
     * The MetalFX history is deliberately separate from ticket ownership.
     * A ticket protects a renderer command buffer; this state protects the
     * exact previous color submitted to the interpolator.
     */
    enum HistoryState {
        case primingFirst
        case primingSecond
        case active
    }

    struct Slot {
        let realColor: MTLTexture
        let generatedColor: MTLTexture?
        let finalSpatialOutput: MTLTexture?
        let depth: MTLTexture?
        let motion: MTLTexture?
        // The UI remains an SDR texture.  Both present members consume this
        // exact texture through the same composite path; it is never fed to
        // MetalFX or included in world-color history.
        let sdrUi: MTLTexture
        /// This is the only cross-queue ownership fence for this physical
        /// ring slot.  A later producer waits here before it overwrites any
        /// texture in the slot; the real presentation signals it after its
        /// final composite has consumed the slot.
        let reuseFence: MTLSharedEvent
        var state: SlotState
        /// The ticket currently allowed to change `state`.  A completed
        /// presentation callback may arrive after this physical slot has been
        /// reserved by a newer source, so callbacks must never use an index as
        /// identity on its own.
        var ownerTicket: UInt64?
        var ownershipEpoch: UInt64
        /// Identity and reset epoch for the exact production frame written to realColor.
        var productionSource: AcceptedProductionSource?
        var productionEpoch: UInt64
        /// Last signal encoded by a real presentation that read this slot.
        /// It is intentionally updated only after that command buffer commits;
        /// a pre-commit failure must not manufacture an unsatisfiable wait.
        var reusableFenceValue: UInt64
        /// Per-slot monotonic values avoid coupling unrelated ring slots and
        /// let a stale CPU completion signal only the exact retired use.
        var nextFenceSignalValue: UInt64
    }

    struct ReasonCounters {
        var priming = 0
        var unsupported = 0
        var inputContract = 0
        var reset = 0
        var encoded = 0

        mutating func record(_ status: TicketStatus) {
            switch status {
            case .bypassPriming:
                priming += 1
            case .bypassUnsupported:
                unsupported += 1
            case .bypassInputContract:
                inputContract += 1
            default:
                break
            }
        }
    }

    enum LifecycleStatus: Int32 {
        case ready = 1
        case suspendedZeroSize = 2
        case backpressure = 3
        case invalidContext = -1
        case drainTimedOut = -2
        case released = -3
    }

    /** Stable Java bridge statuses.  Do not reuse lifecycle status values. */
    enum TicketStatus: Int32 {
        case prepared = 1
        case bypassDisabled = 2
        case bypassUnsupported = 3
        case bypassPriming = 4
        case bypassCadence = 5
        case bypassBackpressure = 6
        case bypassNoUi = 7
        case bypassGeneration = 8
        case bypassInputContract = 9
        case noDrawable = 10
        case staleTicket = 11
        case transientFailure = 12
        case fatalForGeneration = -1
    }

    enum TicketState {
        case prepared
        case published
    }

    /** Synthetic Stage-7 declaration retained for pacing regression tests. */
    struct PacingWork {
        let epoch: UInt64
        let generatedPresentationID: UInt64
        let realPresentationID: UInt64
        let generatedDeadlineNanoseconds: UInt64
        let realDeadlineNanoseconds: UInt64
    }

    struct ProductionPacingWork {
        let ticket: UInt64
        let includeGenerated: Bool
    }

    enum ProductionGeneratedReadiness {
        case ready(readyNanoseconds: UInt64)
        case late
        case unavailable
    }

    /** One preallocated-thread midpoint signal; it never owns a drawable. */
    struct ProductionMidpointSignal {
        let ticket: UInt64
        let deadlineNanoseconds: UInt64
        let eventValue: UInt64
    }

    struct ProductionPresentationGate {
        let event: MTLSharedEvent
        let eventValue: UInt64
    }

    /** Stable low-byte values exported by runtimeStatusPacked(). */
    enum RuntimeState: UInt64 {
        case disabled = 0
        case warming = 1
        case active = 2
        case unavailable = 3
    }

    /** Stable second-byte reason values exported by runtimeStatusPacked(). */
    enum RuntimeReason: UInt64 {
        case none = 0
        case measuringOnGlass = 1
        case onGlassCadence = 2
        case onGlassTimestamp = 3
        case nativeInterpolatorUnavailable = 4
        case awaitingProductionSource = 5
        case waitingForFixedDisplayCadence = 6
        case waitingForSteadySourceCadence = 7
        case queuePressure = 8

        var isIntentionalCadenceWait: Bool {
            self == .waitingForFixedDisplayCadence || self == .waitingForSteadySourceCadence
        }
    }

    struct FixedPanelCadence: Equatable {
        let displayGeneration: UInt64
        let sourceRate: Int

        var outputIntervalSeconds: Double { 0.5 / Double(sourceRate) }
    }

    /**
     * Session-local circuit breaker fed exclusively by drawable presentedTime.
     * A complete block is both the warm-up proof and the continuing health
     * check. One degraded block is treated as a transient; two consecutive
     * degraded blocks fail open. Cadence degradation and discarded drawables
     * permit a bounded real-only cooldown and fresh-source reprobe. Invalid
     * timestamps and reverse ordering remain unavailable.
     */
    struct ProductionOnGlassHealthGate {
        enum EpochObservation: Equatable {
            case staleEpoch
            case accepted
            case tripped
        }

        static let evaluationIntervalCount = 120
        // Target misses are expected under variable source cadence and panel
        // quantization. Keep moderate late intervals as telemetry; only a
        // sustained majority of missed target intervals or repeated severe
        // stalls may fail open. Timestamp/order faults remain immediate.
        static let maximumTargetMisses = 48
        static let maximumSevereIntervals = 8
        static let maximumConsecutiveUnhealthyBlocks = 2
        static let maximumTimestampFaults = 1
        static let cadenceRecoveryCooldownNanoseconds: UInt64 = 1_000_000_000
        static let maximumDrawableDiscardCooldownNanoseconds: UInt64 = 4_000_000_000
        static let cadenceRecoverySourceCount = 8

        private(set) var runtimeState: RuntimeState = .warming
        private(set) var runtimeReason: RuntimeReason = .awaitingProductionSource
        private(set) var currentRecoveryCooldownNanoseconds = Self.cadenceRecoveryCooldownNanoseconds
        private var comparableIntervals = 0
        private var targetMisses = 0
        private var severeIntervals = 0
        private var unexpectedTransitions = 0
        private var consecutiveUnhealthyBlocks = 0
        private var timestampFaults = 0
        private var discardedTimedDrawables = 0
        private var hasSeenGeneratedPresentation = false
        private var cadenceRecoveryNotBeforeNanoseconds: UInt64 = 0
        private var cadenceRecoverySources = 0
        private var pressureWindowStartedAt: UInt64 = 0
        private var pressureSamples = 0
        private var nextDrawableDiscardCooldownNanoseconds = Self.cadenceRecoveryCooldownNanoseconds
        private var fixedPanelBlockStart: (cadence: FixedPanelCadence, seconds: Double)?
        private var lastHealthyFixedPanelBlock: (cadence: FixedPanelCadence, seconds: Double)?
        private var lastFixedPanelGenerated: (cadence: FixedPanelCadence, seconds: Double)?

        var isCadenceRecovering: Bool {
            runtimeState == .warming && (runtimeReason == .onGlassCadence || runtimeReason == .queuePressure)
        }

        var allowsGeneratedPresentation: Bool {
            runtimeState != .unavailable && !isCadenceRecovering
        }

        mutating func observeIntentionalCadenceWait(
            _ reason: RuntimeReason?,
            fixedPanelCadence: FixedPanelCadence? = nil,
            nowSeconds: Double = 0
        ) {
            guard allowsGeneratedPresentation else { return }
            if let reason, reason.isIntentionalCadenceWait {
                if reason == .waitingForFixedDisplayCadence,
                   runtimeState == .active,
                   let fixedPanelCadence,
                   let healthy = lastHealthyFixedPanelBlock, healthy.cadence == fixedPanelCadence,
                   let latest = lastFixedPanelGenerated, latest.cadence == fixedPanelCadence,
                   nowSeconds >= max(healthy.seconds, latest.seconds),
                   nowSeconds - healthy.seconds <= Self.fixedPanelBlockDuration(fixedPanelCadence),
                   nowSeconds - latest.seconds <= Double(Self.cadenceRecoverySourceCount * 2)
                        * fixedPanelCadence.outputIntervalSeconds {
                    // Continue reporting recent on-glass health. The scheduler
                    // still rejects this pair and presents the source real-only.
                    return
                }
                runtimeState = .warming
                runtimeReason = reason
            } else if runtimeReason.isIntentionalCadenceWait {
                runtimeReason = .measuringOnGlass
            }
        }

        private static func fixedPanelBlockDuration(_ cadence: FixedPanelCadence) -> Double {
            Double(evaluationIntervalCount - 1 + maximumSevereIntervals) * cadence.outputIntervalSeconds
        }

        mutating func invalidateFixedPanelProof() {
            fixedPanelBlockStart = nil
            lastHealthyFixedPanelBlock = nil
            lastFixedPanelGenerated = nil
        }

        @discardableResult
        mutating func observeProductionSource(
            nowNanoseconds: UInt64 = 0,
            sourceEligibleForReprobe: Bool = false
        ) -> Bool {
            if runtimeState == .warming, runtimeReason == .awaitingProductionSource {
                runtimeReason = .measuringOnGlass
                return false
            }
            guard isCadenceRecovering else { return false }
            guard nowNanoseconds >= cadenceRecoveryNotBeforeNanoseconds,
                  sourceEligibleForReprobe else {
                cadenceRecoverySources = 0
                return false
            }
            cadenceRecoverySources += 1
            guard cadenceRecoverySources >= Self.cadenceRecoverySourceCount else { return false }
            cadenceRecoverySources = 0
            cadenceRecoveryNotBeforeNanoseconds = 0
            hasSeenGeneratedPresentation = false
            resetBlock()
            runtimeReason = .measuringOnGlass
            return true
        }

        mutating func observe(
            _ feedback: MetallumExtendedProMotionScheduler.OnGlassPresentationFeedback,
            generatedPresentation: Bool,
            submissionEpoch: UInt64,
            currentEpoch: UInt64,
            fixedPanelCadence: FixedPanelCadence? = nil
        ) -> EpochObservation {
            guard submissionEpoch == currentEpoch else { return .staleEpoch }
            return observe(
                feedback, generatedPresentation: generatedPresentation, fixedPanelCadence: fixedPanelCadence
            )
                ? .tripped : .accepted
        }

        mutating func observe(
            _ feedback: MetallumExtendedProMotionScheduler.OnGlassPresentationFeedback,
            generatedPresentation: Bool,
            nowNanoseconds: UInt64 = 0,
            fixedPanelCadence: FixedPanelCadence? = nil
        ) -> Bool {
            guard allowsGeneratedPresentation, feedback.currentGeneration else {
                return false
            }
            if feedback.validTimestamp, generatedPresentation {
                hasSeenGeneratedPresentation = true
                // A displayed G proves that delivery recovered between bursts.
                // Stale epochs, real frames and GPU completions cannot do this.
                pressureSamples = 0
                pressureWindowStartedAt = 0
            }
            guard feedback.validTimestamp else {
                guard feedback.trackedPresentation,
                      hasSeenGeneratedPresentation || generatedPresentation else {
                    return false
                }
                invalidateFixedPanelProof()
                // Metal reports zero if the compositor never displays a
                // drawable. Stop adding G during a burst of real drops,
                // then qualify fresh sources instead of disabling FI until
                // the game restarts. Malformed timestamps still fail hard.
                if feedback.presentedTimeSeconds == 0 {
                    discardedTimedDrawables += 1
                    if discardedTimedDrawables > Self.maximumTimestampFaults {
                        return beginCadenceRecovery(nowNanoseconds: nowNanoseconds, drawableDiscard: true)
                    }
                    return false
                }
                timestampFaults += 1
                if timestampFaults > Self.maximumTimestampFaults {
                    return trip(.onGlassTimestamp)
                }
                return false
            }
            if feedback.outOfOrder, feedback.trackedPresentation,
               hasSeenGeneratedPresentation {
                invalidateFixedPanelProof()
                timestampFaults += 1
                if timestampFaults > Self.maximumTimestampFaults {
                    return trip(.onGlassTimestamp)
                }
                return false
            }
            if let fixedPanelCadence, generatedPresentation {
                lastFixedPanelGenerated = (fixedPanelCadence, feedback.presentedTimeSeconds)
            }
            timestampFaults = 0
            if feedback.trackedPresentation {
                discardedTimedDrawables = 0
            }
            if feedback.retargetBoundary {
                invalidateFixedPanelProof()
                // The crossing interval is incomparable, but valid intervals
                // before and after a source-derived cadence retarget remain
                // evidence for this display generation. Keep the bounded
                // health window and skip only this boundary interval.
                return false
            }
            let unexpectedTransition = feedback.unexpectedFiTransition
                && hasSeenGeneratedPresentation
            guard feedback.comparableFiInterval || unexpectedTransition else { return false }

            if unexpectedTransition { invalidateFixedPanelProof() }
            if comparableIntervals == 0, feedback.comparableFiInterval, let fixedPanelCadence {
                fixedPanelBlockStart = (fixedPanelCadence, feedback.presentedTimeSeconds)
            } else if fixedPanelBlockStart?.cadence != fixedPanelCadence {
                fixedPanelBlockStart = nil
            }
            comparableIntervals += 1
            if feedback.targetMissed || unexpectedTransition { targetMisses += 1 }
            if feedback.severeLate || unexpectedTransition { severeIntervals += 1 }
            if unexpectedTransition { unexpectedTransitions += 1 }
            guard comparableIntervals >= Self.evaluationIntervalCount else { return false }

            if targetMisses > Self.maximumTargetMisses
                    || severeIntervals > Self.maximumSevereIntervals {
                invalidateFixedPanelProof()
                NSLog(
                    "[metallum] FI_ON_GLASS_GATE_DEGRADED intervals=%ld target_misses=%ld maximum_target_misses=%ld severe_intervals=%ld maximum_severe_intervals=%ld consecutive_unhealthy_blocks=%ld required_consecutive_blocks=%ld unexpected_transitions=%ld",
                    comparableIntervals, targetMisses, Self.maximumTargetMisses,
                    severeIntervals, Self.maximumSevereIntervals,
                    consecutiveUnhealthyBlocks + 1,
                    Self.maximumConsecutiveUnhealthyBlocks,
                    unexpectedTransitions
                )
                consecutiveUnhealthyBlocks += 1
                if consecutiveUnhealthyBlocks >= Self.maximumConsecutiveUnhealthyBlocks {
                    return beginCadenceRecovery(nowNanoseconds: nowNanoseconds)
                }
                resetBlock()
                return false
            }
            consecutiveUnhealthyBlocks = 0
            nextDrawableDiscardCooldownNanoseconds = Self.cadenceRecoveryCooldownNanoseconds
            if let start = fixedPanelBlockStart {
                let span = feedback.presentedTimeSeconds - start.seconds
                if span > 0, span <= Self.fixedPanelBlockDuration(start.cadence) {
                    lastHealthyFixedPanelBlock = (start.cadence, feedback.presentedTimeSeconds)
                }
            }
            resetBlock()
            // An accepted pair can report after scheduling stopped admitting
            // new pairs. Count it and preserve the current source wait.
            guard !runtimeReason.isIntentionalCadenceWait else { return false }
            runtimeState = .active
            runtimeReason = .none
            return false
        }

        mutating func observeTransportPressure(nowNanoseconds: UInt64) -> Bool {
            guard allowsGeneratedPresentation else { return false }
            if pressureWindowStartedAt == 0 || nowNanoseconds &- pressureWindowStartedAt >= 250_000_000 {
                pressureWindowStartedAt = nowNanoseconds
                pressureSamples = 0
            }
            pressureSamples += 1
            guard pressureSamples >= 3 else { return false }
            pressureSamples = 0
            pressureWindowStartedAt = 0
            return beginCadenceRecovery(nowNanoseconds: nowNanoseconds, reason: .queuePressure)
        }

        private mutating func beginCadenceRecovery(
            nowNanoseconds: UInt64,
            drawableDiscard: Bool = false,
            reason: RuntimeReason = .onGlassCadence
        ) -> Bool {
            let now = nowNanoseconds == 0
                ? MetallumMonotonicClock.nowNanoseconds() : nowNanoseconds
            let cooldown = drawableDiscard
                ? nextDrawableDiscardCooldownNanoseconds : Self.cadenceRecoveryCooldownNanoseconds
            if drawableDiscard {
                // Repeated compositor skips before any healthy displayed
                // block warrant a longer real-only interval between probes.
                nextDrawableDiscardCooldownNanoseconds = min(
                    cooldown * 2, Self.maximumDrawableDiscardCooldownNanoseconds
                )
            }
            currentRecoveryCooldownNanoseconds = cooldown
            cadenceRecoveryNotBeforeNanoseconds = now > UInt64.max - cooldown
                ? UInt64.max : now + cooldown
            cadenceRecoverySources = 0
            consecutiveUnhealthyBlocks = 0
            hasSeenGeneratedPresentation = false
            invalidateFixedPanelProof()
            runtimeState = .warming
            runtimeReason = reason
            resetBlock()
            return true
        }

        private mutating func trip(_ reason: RuntimeReason) -> Bool {
            invalidateFixedPanelProof()
            runtimeState = .unavailable
            runtimeReason = reason
            consecutiveUnhealthyBlocks = 0
            resetBlock()
            return true
        }

        private mutating func resetBlock() {
            fixedPanelBlockStart = nil
            comparableIntervals = 0
            targetMisses = 0
            severeIntervals = 0
            unexpectedTransitions = 0
            timestampFaults = 0
            discardedTimedDrawables = 0
        }
    }

    enum PacingRecordKind: Equatable {
        case generated
        case real
        case droppedGeneratedLate
    }

    enum ProductionAdmissionPhase: UInt8, Sendable {
        case admitted = 0
        case producerReady = 1
        case scheduled = 2
        case preparingDrawable = 3
        case waitingDrawable = 4
        case encodingPresentation = 5
        case generatedCommit = 6
        case generatedSubmitted = 7
        case realCommit = 8
        case realCommitted = 9

        var label: String {
            switch self {
            case .admitted: return "admitted"
            case .producerReady: return "producer_ready"
            case .scheduled: return "scheduled"
            case .preparingDrawable: return "preparing_drawable"
            case .waitingDrawable: return "waiting_drawable"
            case .encodingPresentation: return "encoding_presentation"
            case .generatedCommit: return "generated_commit"
            case .generatedSubmitted: return "generated_submitted"
            case .realCommit: return "real_commit"
            case .realCommitted: return "real_committed"
            }
        }
    }

    struct PacingRecord {
        let presentationID: UInt64
        let kind: PacingRecordKind
        let timestampNanoseconds: UInt64
    }

    struct PresentationTrace: Sendable {
        var producerReadyNs: UInt64 = 0
        var interpolationReadyNs: UInt64 = 0
        var scheduledNs: UInt64 = 0
        var workerStartedNs: UInt64 = 0
        var workerStateAcquiredNs: UInt64 = 0
        var generatedDeadlineNs: UInt64 = 0
        var generatedDrawableEnterNs: UInt64 = 0
        var generatedDrawableReturnNs: UInt64 = 0
        var generatedCommitPendingNs: UInt64 = 0
        var generatedCommitEnterNs: UInt64 = 0
        var generatedCommitReturnNs: UInt64 = 0
        var midpointDeadlineNs: UInt64 = 0
        var realDrawablePendingNs: UInt64 = 0
        var realDrawableEnterNs: UInt64 = 0
        var realDrawableReturnNs: UInt64 = 0
        var realEncodeStartedNs: UInt64 = 0
        var realCommitPendingNs: UInt64 = 0
        var realCommitEnterNs: UInt64 = 0
        var realCommitReturnNs: UInt64 = 0
        var realFencePublishedNs: UInt64 = 0
        var memberGenerated = true
    }

    struct PresentationTraceReceipt: Sendable {
        let event: String
        let cause: String
        let contextNs: UInt64
        let receiptIndex: Int
        let windowStartNs: UInt64
        let nowNs: UInt64
        let rejectedFrame: UInt64
        let rejectedSubmit: UInt64
        let ticket: UInt64
        let frame: UInt64
        let submit: UInt64
        let generation: UInt64
        let productionEpoch: UInt64
        let slot: Int
        let slotEpoch: UInt64
        let phase: ProductionAdmissionPhase
        let phaseStartedNs: UInt64
        let trace: PresentationTrace
        let admissionCount: Int
        let realRetries: Int
        let generatedSubmitIntent: Bool
        let realCommitInProgress: Bool
        let realSubmitted: Bool
        let gateValue: UInt64
        let gateSignaledValue: UInt64
        let fenceValue: UInt64
        let fencePublished: Bool
    }

    final class Ticket {
        let slot: Int
        let commandBuffer: MTLCommandBuffer
        var production: ProductionPresentation?
        var state: TicketState = .prepared
        var commandBufferCompleted = false
        var productionScheduled = false
        var generatedPresentationEncoded = false
        var generatedPresentationSuppressed = false
        var generatedPresentationSubmitted = false
        var fiEnqueued = false
        var fiCompleted = false
        var fiPredecessorSlot: Int?
        var fiPairQualified = false
        var productionEpoch: UInt64 = 0
        var renderReadyEventValue: UInt64 = 0
        var interpolationReadyEventValue: UInt64 = 0
        var producerOutputSignaled = false
        var producerReadyTimestampNanoseconds: UInt64 = 0
        var producerFailed = false
        var producerFailureWatchdogDeadline: UInt64?
        var interpolationOutputSignaled = false
        var interpolationReadyTimestampNanoseconds: UInt64 = 0
        var interpolationFailed = false
        var resetsInterpolator = false
        var mandatoryRealRetries = 0
        var realPresentGateValue: UInt64 = 0
        var realPresentationSubmitted = false
        /// Immutable reservation identity for the source producer.  This is
        /// compared with the slot before a late callback is allowed to mutate
        /// slot state, preventing ABA after triple-ring reuse.
        var slotEpoch: UInt64 = 0
        var reuseFence: MTLSharedEvent?
        var reuseFenceWaitValue: UInt64 = 0
        var realPresentationFenceValue: UInt64 = 0
        var realPresentationFencePublished = false
        var realPresentationFenceCpuSignaled = false
        var realPresentationCompleted = false
        /** Serializes a completion that can race the CPU return from commit(). */
        var realPresentationCommitInProgress = false
        var deferredRealPresentationCompletionSucceeded: Bool?
        var realPresentationCompletionFinalized = false
        var realPresentationPublicationFailed = false
        /// Once R has committed, the ticket stays retained for completion and
        /// retry bookkeeping but no longer consumes producer-admission budget.
        var admissionDetached = false
        var admissionStartedAtNanoseconds: UInt64 = 0
        var admissionPhase: ProductionAdmissionPhase = .admitted
        var admissionPhaseStartedAtNanoseconds: UInt64 = 0
        var presentationTrace = PresentationTrace()
        var presentationTraceRejectionObserved = false
        var abandoned = false
        /// Kept explicit so native lifecycle tests can exercise admission
        /// ownership without manufacturing a full renderer frame snapshot.
        let isProductionTicket: Bool

        init(
            slot: Int,
            commandBuffer: MTLCommandBuffer,
            production: ProductionPresentation? = nil,
            slotEpoch: UInt64 = 0,
            reuseFence: MTLSharedEvent? = nil,
            reuseFenceWaitValue: UInt64 = 0,
            realPresentationFenceValue: UInt64 = 0,
            isProductionTicket: Bool = false
        ) {
            self.slot = slot
            self.commandBuffer = commandBuffer
            self.production = production
            self.slotEpoch = slotEpoch
            self.reuseFence = reuseFence
            self.reuseFenceWaitValue = reuseFenceWaitValue
            self.realPresentationFenceValue = realPresentationFenceValue
            self.isProductionTicket = isProductionTicket
        }
    }

    /** Exact post-world presentation settings captured with a production ticket. */
    struct ProductionPresentation {
        let frame: MetallumRendererFrameStateSnapshot
        /** Retained current-frame inputs; Spatial FI consumes these after producer queue order. */
        let inputDepth: MTLTexture
        let inputMotion: MTLTexture
        /** CPU hand-off after source encoding, before coordinator admission can block. */
        let sourceReadyTimestampNanoseconds: UInt64
        let allowsSteadyThirtyFps: Bool
        let fixedPanelSourceRate: Int
        let requestedTargetFps: Int
        let uncappedSamplePacing: Bool

        var pacingPlan: MetallumExtendedProMotionScheduler.Plan
        var allowsInterpolation: Bool
        var historyEligible: Bool
        var sourceDeltaSeconds: Double
        var sourceHistoryWindowSampleCount = 0
        var sourceHistoryWindowMeanIntervalSeconds = 0.0
        var sourceHistoryAdaptiveSchedulingActive = false
        var sourceHistoryCadenceArmed = false
        let outputMode: Int32
        let sourceEncoding: Int32
        let materialGenerationActive: Int32
        let diagnosticPattern: Int32
        let currentHeadroom: Float
        let hdrStrength: Float
        let bloomStrength: Float
    }

    /** Monotonic CPU hand-off identity of the last real source accepted after commit. */
    struct AcceptedProductionSource {
        let timestampNanoseconds: UInt64
        let frameId: UInt64
        let submitIndex: UInt64
        let rendererGenerationId: UInt64
        let historyGeneration: UInt64
        let renderContractGenerationId: UInt64
        let outputGenerationId: UInt64
        let worldIdentity: UInt64
        let dimensionIdentity: UInt64
        let resetMask: UInt64
        let jitter: SIMD2<Float>
        let view: simd_float4x4
        let projection: simd_float4x4
        let cameraPosition: SIMD3<Double>

        init(timestampNanoseconds: UInt64, frame: MetallumRendererFrameStateSnapshot) {
            self.timestampNanoseconds = timestampNanoseconds
            self.frameId = frame.frameId
            self.submitIndex = frame.submitIndex
            self.rendererGenerationId = frame.rendererGenerationId
            self.historyGeneration = frame.historyGeneration
            self.renderContractGenerationId = frame.renderContractGenerationId
            self.outputGenerationId = frame.outputGenerationId
            self.worldIdentity = frame.worldIdentity
            self.dimensionIdentity = frame.dimensionIdentity
            self.resetMask = frame.resetMask
            self.jitter = SIMD2(frame.jitterX, frame.jitterY)
            self.view = frame.currentUnjitteredView
            self.projection = frame.currentUnjitteredProjection
            self.cameraPosition = frame.currentCameraPosition
        }

        func matches(_ frame: MetallumRendererFrameStateSnapshot) -> Bool {
            frameId == frame.frameId
                && submitIndex == frame.submitIndex
                && sameGeneration(as: frame)
        }

        func matches(_ source: AcceptedProductionSource) -> Bool {
            frameId == source.frameId
                && submitIndex == source.submitIndex
                && rendererGenerationId == source.rendererGenerationId
                && historyGeneration == source.historyGeneration
                && renderContractGenerationId == source.renderContractGenerationId
                && outputGenerationId == source.outputGenerationId
                && worldIdentity == source.worldIdentity
                && dimensionIdentity == source.dimensionIdentity
                && resetMask == source.resetMask
        }

        func isImmediatePredecessor(of frame: MetallumRendererFrameStateSnapshot) -> Bool {
            frameId != UInt64.max
                && submitIndex != UInt64.max
                && frame.frameId == frameId + 1
                && frame.submitIndex == submitIndex + 1
                && sameGeneration(as: frame)
        }

        func isImmediatePredecessor(of source: AcceptedProductionSource) -> Bool {
            frameId != UInt64.max
                && submitIndex != UInt64.max
                && source.frameId == frameId + 1
                && source.submitIndex == submitIndex + 1
                && rendererGenerationId == source.rendererGenerationId
                && historyGeneration == source.historyGeneration
                && renderContractGenerationId == source.renderContractGenerationId
                && outputGenerationId == source.outputGenerationId
                && worldIdentity == source.worldIdentity
                && dimensionIdentity == source.dimensionIdentity
        }

        func sharesGeneration(with frame: MetallumRendererFrameStateSnapshot) -> Bool {
            sameGeneration(as: frame)
        }

        private func sameGeneration(as frame: MetallumRendererFrameStateSnapshot) -> Bool {
            return frame.rendererGenerationId == rendererGenerationId
                && frame.historyGeneration == historyGeneration
                && frame.renderContractGenerationId == renderContractGenerationId
                && frame.outputGenerationId == outputGenerationId
                && frame.worldIdentity == worldIdentity
                && frame.dimensionIdentity == dimensionIdentity
        }
    }
}
