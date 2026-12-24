import Foundation
import Metal
import MetalFX
import QuartzCore

extension MetallumFrameInterpolationCoordinator {
    /**
     * Advances source cadence only at the exact commit/publish frontier, using
     * the retained pre-admission time at which this already-rendered source
     * entered the coordinator. The game delta can include frames FI never
     * accepted; the post-admission publish time incorrectly includes FI's own
     * transport wait in the current source.
     */
    func configureProductionCadenceAtPublishLocked(
        _ pending: Ticket,
        acceptedTimestampNanoseconds: UInt64
    ) {
        guard var production = pending.production else { return }
        let frame = production.frame
        let previous = lastAcceptedProductionSource
        let isSequential = previous?.isImmediatePredecessor(of: frame) ?? false
        let sourceCadenceDeltaSeconds: Double?
        if frame.resetMask == 0,
           let previous,
           previous.sharesGeneration(with: frame) {
            sourceCadenceDeltaSeconds = Self.acceptedSourceDeltaSeconds(
                previousTimestampNanoseconds: previous.timestampNanoseconds,
                acceptedTimestampNanoseconds: acceptedTimestampNanoseconds
            )
        } else {
            sourceCadenceDeltaSeconds = nil
        }
        let sourceDeltaSeconds = isSequential ? sourceCadenceDeltaSeconds : nil
        let preservesSchedulerAfterSingleBackpressureSkip = Self.isSingleBackpressureSourceGap(
            backpressureGapPending: productionBackpressureGapPending,
            previousFrameId: previous?.frameId,
            previousSubmitIndex: previous?.submitIndex,
            previousResetMask: previous?.resetMask,
            currentFrameId: frame.frameId,
            currentSubmitIndex: frame.submitIndex,
            currentResetMask: frame.resetMask,
            sameGeneration: previous?.sharesGeneration(with: frame) ?? false,
            sourceDeltaSeconds: sourceCadenceDeltaSeconds
        )
        productionBackpressureGapPending = false
        let validSchedulerSourceDelta = sourceDeltaSeconds.map {
            $0.isFinite
                && $0 >= MetallumExtendedProMotionScheduler.minimumInterpolationSourceInterval
                && $0 <= MetallumExtendedProMotionScheduler.maximumInterpolationSourceSampleInterval
        } ?? false
        let recoverableTimingGap = !validSchedulerSourceDelta && Self.isRecoverableProductionTimingGap(
            hasPrevious: previous != nil,
            isSequential: isSequential,
            resetMask: frame.resetMask,
            sourceDeltaSeconds: sourceDeltaSeconds
        )
        let repeatedRecoverableTimingGap = Self.shouldEscalateRecoverableTimingGap(
            recoverable: recoverableTimingGap,
            gapAlreadyPending: productionTimingGapPending
        )
        let cadenceDiscontinuity = frame.resetMask != 0
            || (previous != nil
                && (!isSequential
                    || (!validSchedulerSourceDelta && !recoverableTimingGap)
                    || repeatedRecoverableTimingGap))
        let promotionScheduler = MetallumExtendedProMotionSchedulerRegistry.shared.scheduler(
            for: layer
        )
        if cadenceDiscontinuity {
            productionOnGlassHealth.invalidateFixedPanelProof()
            productionTimingGapPending = false
            productionNeedsReprime = true
            productionInterpolatorNeedsReset = true
            // The discontinuity is between the previous source and this new
            // one. Re-prime future history without cancelling a previously
            // accepted pair that is already waiting on the PresentThread. A
            // single source skipped by bounded backpressure breaks image
            // adjacency, but it does not invalidate the proven source cadence;
            // preserve that estimator to avoid another eight-sample warm-up.
            if !preservesSchedulerAfterSingleBackpressureSkip {
                promotionScheduler.resetFrameInterpolationCadence(
                    preservingAcceptedPlans: true
                )
            }
        } else if recoverableTimingGap {
            // One isolated long hand-off may be timer jitter. A second
            // consecutive gap is escalated above so a genuinely slow stream
            // cannot resume against a stale armed scheduler window.
            productionTimingGapPending = true
            productionInterpolatorNeedsReset = true
        } else {
            productionTimingGapPending = false
        }

        lastAcceptedProductionSource = AcceptedProductionSource(
            timestampNanoseconds: acceptedTimestampNanoseconds,
            frame: frame
        )
        MetallumFrameInterpolationTelemetry.shared.recordSourceAttempt(
            deltaSeconds: sourceCadenceDeltaSeconds
        )
        let pacingDecision: MetallumExtendedProMotionScheduler.InterpolationDecision
        if productionOnGlassHealth.runtimeState == .unavailable {
            pacingDecision = .init(plan: nil, rejection: .disabled)
        } else if validSchedulerSourceDelta, let sourceDeltaSeconds {
            let cadenceSample = production.uncappedSamplePacing
                ? sourceDeltaSeconds
                : MetallumExtendedProMotionScheduler.productionCadenceDeltaSeconds(
                    readyDeltaSeconds: sourceDeltaSeconds,
                    renderDeltaSeconds: frame.deltaSeconds,
                    cappedThirty: production.allowsSteadyThirtyFps
                )
            pacingDecision = promotionScheduler.frameInterpolationPlan(
                realDeltaSeconds: cadenceSample,
                displaySyncEnabled: layer.displaySyncEnabled,
                allowsSteadyThirtyFps: production.allowsSteadyThirtyFps,
                fixedPanelSourceRate: production.fixedPanelSourceRate,
                requestedTargetFps: production.uncappedSamplePacing
                    ? 0 : production.requestedTargetFps,
                uncappedSamplePacing: production.uncappedSamplePacing
            )
        } else {
            pacingDecision = .init(
                plan: nil,
                rejection: previous == nil || frame.resetMask != 0 || !isSequential
                    ? .warmingUp
                    : sourceDeltaSeconds.map {
                        $0 < MetallumExtendedProMotionScheduler.minimumInterpolationSourceInterval
                            ? .realCadenceTooFast : .realCadenceTooSlow
                    } ?? .warmingUp
            )
        }
        // Keep the existing source estimator alive during cooldown. Otherwise
        // a real-only gate would prevent the very fresh cadence proof needed
        // to reopen it. Only an armed scheduler window can qualify.
        // Reset, stale, and nonadjacent sources cannot advance this probe.
        let recoveryNow = productionOnGlassHealth.isCadenceRecovering
            ? MetallumMonotonicClock.nowNanoseconds() : 0
        let freshRecoverySource = acceptedTimestampNanoseconds > 0
            && recoveryNow >= acceptedTimestampNanoseconds
            && recoveryNow - acceptedTimestampNanoseconds <= 1_000_000_000
        let reopened = productionOnGlassHealth.observeProductionSource(
            nowNanoseconds: recoveryNow,
            sourceEligibleForReprobe: freshRecoverySource && !cadenceDiscontinuity
                && isSequential && frame.resetMask == 0 && validSchedulerSourceDelta
                && pacingDecision.plan != nil && pacingDecision.historyEligible
                && pacingDecision.sourceHistoryCadenceArmed
        )
        if reopened {
            MetallumFrameInterpolationTelemetry.shared.recordBoundedDiagnostic(
                "on-glass-reprobe",
                message: "[metallum] FI_ON_GLASS_REPROBE healthy_sources=\(ProductionOnGlassHealthGate.cadenceRecoverySourceCount) source_history_mean_ms=\(pacingDecision.sourceHistoryWindowMeanIntervalSeconds * 1_000.0) now_ns=\(recoveryNow) state=WARMING reason=MEASURING_ON_GLASS",
                limit: 8
            )
        }
        // Java keeps the live cadence estimator while native deliberately
        // presents only real frames awaiting a compatible source window.
        let intentionalWait: RuntimeReason? = switch pacingDecision.rejection {
        case .realCadenceTooFast where production.uncappedSamplePacing:
            .waitingForFixedDisplayCadence
        case .realCadenceTooSlow where production.uncappedSamplePacing:
            .waitingForSteadySourceCadence
        case .awaitingSteadyThirty:
            .waitingForSteadySourceCadence
        case .fixedCadenceMismatch where production.allowsSteadyThirtyFps
            || pacingDecision.sourceHistoryWindowMeanIntervalSeconds
                <= MetallumExtendedProMotionScheduler.maximumSustainableInterpolationSourceInterval:
            .waitingForFixedDisplayCadence
        default:
            nil
        }
        let baseRealPlan = pacingDecision.plan == nil || sourceDeltaSeconds == nil
                || !productionOnGlassHealth.allowsGeneratedPresentation
            ? promotionScheduler.frameInterpolationBaseRealPlan(
                displaySyncEnabled: layer.displaySyncEnabled,
                allowFixedSixtyHz: production.uncappedSamplePacing
                    || production.allowsSteadyThirtyFps && production.requestedTargetFps == 60
            )
            : nil
        let fixedPanelCadence: FixedPanelCadence?
        if intentionalWait == .waitingForFixedDisplayCadence, !cadenceDiscontinuity,
           production.fixedPanelSourceRate >= 35, let baseRealPlan, baseRealPlan.mode == .fixedRefresh {
            fixedPanelCadence = FixedPanelCadence(
                displayGeneration: baseRealPlan.displayGeneration,
                sourceRate: production.fixedPanelSourceRate
            )
        } else {
            fixedPanelCadence = nil
        }
        productionOnGlassHealth.observeIntentionalCadenceWait(
            intentionalWait,
            fixedPanelCadence: fixedPanelCadence,
            nowSeconds: fixedPanelCadence == nil ? 0
                : Double(MetallumMonotonicClock.nowNanoseconds()) / 1_000_000_000.0
        )
        if productionOnGlassHealth.allowsGeneratedPresentation,
           let acceptedPlan = pacingDecision.plan, let sourceDeltaSeconds {
            MetallumFrameInterpolationTelemetry.shared.recordSchedulerAccepted(
                fixedPanel: production.fixedPanelSourceRate > 0 && acceptedPlan.usesDisplayAlignedPairCadence
            )
            production.pacingPlan = acceptedPlan
            production.allowsInterpolation = pacingDecision.schedulesGeneratedFrame
            production.sourceDeltaSeconds = sourceDeltaSeconds
        } else {
            MetallumFrameInterpolationTelemetry.shared.recordSchedulerRejection(
                pacingDecision.rejection
            )
            if let baseRealPlan {
                production.pacingPlan = baseRealPlan
            }
            production.allowsInterpolation = false
            // Warmup and fractional presentation quotas suppress display but
            // do not necessarily invalidate sequential MetalFX input history.
            production.sourceDeltaSeconds = sourceDeltaSeconds ?? 0
        }
        production.historyEligible = pacingDecision.historyEligible
            && productionOnGlassHealth.allowsGeneratedPresentation
        production.sourceHistoryWindowSampleCount = pacingDecision.sourceHistoryWindowSampleCount
        production.sourceHistoryWindowMeanIntervalSeconds =
            pacingDecision.sourceHistoryWindowMeanIntervalSeconds
        production.sourceHistoryAdaptiveSchedulingActive = pacingDecision.adaptiveSchedulingActive
        production.sourceHistoryCadenceArmed = pacingDecision.sourceHistoryCadenceArmed
        pending.production = production
    }

    static func acceptedSourceDeltaSeconds(
        previousTimestampNanoseconds: UInt64,
        acceptedTimestampNanoseconds: UInt64
    ) -> Double? {
        guard acceptedTimestampNanoseconds > previousTimestampNanoseconds else { return nil }
        return Double(acceptedTimestampNanoseconds - previousTimestampNanoseconds)
            / 1_000_000_000.0
    }

    static func isRecoverableProductionTimingGap(
        hasPrevious: Bool,
        isSequential: Bool,
        resetMask: UInt64,
        sourceDeltaSeconds: Double?
    ) -> Bool {
        guard hasPrevious,
              isSequential,
              resetMask == 0,
              let sourceDeltaSeconds,
              sourceDeltaSeconds.isFinite else {
            return false
        }
        return sourceDeltaSeconds
                > MetallumExtendedProMotionScheduler.maximumInterpolationSourceSampleInterval
            && sourceDeltaSeconds <= Self.maximumRecoverableProductionTimingGapSeconds
    }

    static func isSingleBackpressureSourceGap(
        backpressureGapPending: Bool,
        previousFrameId: UInt64?,
        previousSubmitIndex: UInt64?,
        previousResetMask: UInt64?,
        currentFrameId: UInt64,
        currentSubmitIndex: UInt64,
        currentResetMask: UInt64,
        sameGeneration: Bool,
        sourceDeltaSeconds: Double?,
        preservesThirtySourceCadence: Bool = false
    ) -> Bool {
        guard backpressureGapPending,
              let previousFrameId,
              let previousSubmitIndex,
              let previousResetMask,
              let sourceDeltaSeconds,
              previousFrameId <= UInt64.max - 2,
              previousSubmitIndex <= UInt64.max - 2,
              currentFrameId == previousFrameId + 2,
              currentSubmitIndex == previousSubmitIndex + 2,
              previousResetMask == 0,
              currentResetMask == 0,
              sameGeneration,
              sourceDeltaSeconds.isFinite,
              sourceDeltaSeconds > 0 else { return false }
        if preservesThirtySourceCadence {
            // Exactly one lost source spans two render intervals. This only
            // preserves the cadence estimator; image adjacency still fails
            // and its MetalFX history must re-prime from the retained frames.
            return abs(sourceDeltaSeconds / 2.0 - 1.0 / 30.0) <= 0.006
        }
        return sourceDeltaSeconds
            <= MetallumExtendedProMotionScheduler.maximumInterpolationSourceSampleInterval
    }
}

extension MetallumFrameInterpolationCoordinator {
    static func shouldEscalateRecoverableTimingGap(
        recoverable: Bool,
        gapAlreadyPending: Bool
    ) -> Bool {
        recoverable && gapAlreadyPending
    }
}

extension MetallumFrameInterpolationCoordinator {
    static func productionMidpointGateRequiresReservation(
        readiness: ProductionGeneratedReadiness
    ) -> Bool {
        if case .ready(_) = readiness { return true }
        return false
    }

    static func productionMidpointGateRequiresFlush(
        reservationSucceeded: Bool,
        generatedSubmitted: Bool
    ) -> Bool {
        reservationSucceeded && !generatedSubmitted
    }
}

extension MetallumFrameInterpolationCoordinator {
    static func generatedPlanDisposition(
        inputCurrent: Bool,
        validation: MetallumExtendedProMotionScheduler.PlanValidation
    ) -> ProductionPlanDisposition {
        guard inputCurrent else { return .inputHistoryInvalid }
        switch validation {
        case .current: return .proceed
        case .staleDisplayPlan: return .dropOptionalGenerated
        case .displaySyncUnavailable, .schedulerDisabled: return .schedulerUnavailable
        }
    }
}
