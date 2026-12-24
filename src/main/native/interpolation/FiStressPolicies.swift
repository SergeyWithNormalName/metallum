import Foundation
import Metal
import MetalFX
import QuartzCore

extension MetallumFrameInterpolationCoordinator {
    /** Pure CPU contract: repeated access to the same reset frame remains
     * valid, while another frame, generation or extent does not. */
    static func productionTemporalInputIdentityStressForTests() -> Bool {
        let source = MetallumTemporalInputIdentity(
            frameId: 40,
            submitIndex: 80,
            rendererGenerationId: 2,
            historyGeneration: 3,
            renderContractGenerationId: 4,
            outputGenerationId: 5,
            worldIdentity: 6,
            dimensionIdentity: 7,
            resetMask: 1,
            renderWidth: 32,
            renderHeight: 24,
            displayWidth: 64,
            displayHeight: 48
        )
        let sameFrame = MetallumTemporalInputIdentity(
            frameId: 40,
            submitIndex: 80,
            rendererGenerationId: 2,
            historyGeneration: 3,
            renderContractGenerationId: 4,
            outputGenerationId: 5,
            worldIdentity: 6,
            dimensionIdentity: 7,
            resetMask: 1,
            renderWidth: 32,
            renderHeight: 24,
            displayWidth: 64,
            displayHeight: 48
        )
        let adjacentFrame = MetallumTemporalInputIdentity(
            frameId: 41,
            submitIndex: 81,
            rendererGenerationId: 2,
            historyGeneration: 3,
            renderContractGenerationId: 4,
            outputGenerationId: 5,
            worldIdentity: 6,
            dimensionIdentity: 7,
            resetMask: 1,
            renderWidth: 32,
            renderHeight: 24,
            displayWidth: 64,
            displayHeight: 48
        )
        let changedHistory = MetallumTemporalInputIdentity(
            frameId: 40,
            submitIndex: 80,
            rendererGenerationId: 2,
            historyGeneration: 9,
            renderContractGenerationId: 4,
            outputGenerationId: 5,
            worldIdentity: 6,
            dimensionIdentity: 7,
            resetMask: 1,
            renderWidth: 32,
            renderHeight: 24,
            displayWidth: 64,
            displayHeight: 48
        )
        let changedExtent = MetallumTemporalInputIdentity(
            frameId: 40,
            submitIndex: 80,
            rendererGenerationId: 2,
            historyGeneration: 3,
            renderContractGenerationId: 4,
            outputGenerationId: 5,
            worldIdentity: 6,
            dimensionIdentity: 7,
            resetMask: 1,
            renderWidth: 48,
            renderHeight: 24,
            displayWidth: 64,
            displayHeight: 48
        )
        return source == sameFrame
            && source != adjacentFrame
            && source != changedHistory
            && source != changedExtent
    }

    /**
     * Retains the UI and validation-only output targets until the last GPU
     * composite has completed.  This is deliberately distinct from a ticket:
     * tickets own renderer command buffers, while this work item owns
     * presentation-only consumers that may outlive renderer completion.
     */
    final class UiCompositeWork {
        let slot: Int
        let uiTexture: MTLTexture
        let generatedWorld: MTLTexture
        let realWorld: MTLTexture
        let generatedTarget: MTLTexture
        let realTarget: MTLTexture

        init(
            slot: Int,
            resources: Slot,
            generatedWorld: MTLTexture,
            generatedTarget: MTLTexture,
            realTarget: MTLTexture
        ) {
            self.slot = slot
            self.uiTexture = resources.sdrUi
            self.generatedWorld = generatedWorld
            self.realWorld = resources.realColor
            self.generatedTarget = generatedTarget
            self.realTarget = realTarget
        }
    }
}

extension MetallumFrameInterpolationCoordinator {
    static func reducedThirtyBackpressureGapStressForTests() -> Bool {
        func provesGap(frame: UInt64 = 102, submit: UInt64 = 202,
                       reset: UInt64 = 0, same: Bool = true, delta: Double = 2.0 / 30.0,
                       pending: Bool = true, cappedThirty: Bool = true) -> Bool {
            isSingleBackpressureSourceGap(
                backpressureGapPending: pending,
                previousFrameId: 100, previousSubmitIndex: 200, previousResetMask: 0,
                currentFrameId: frame, currentSubmitIndex: submit, currentResetMask: reset,
                sameGeneration: same, sourceDeltaSeconds: delta,
                preservesThirtySourceCadence: cappedThirty
            )
        }
        return provesGap() && provesGap(delta: 0.074)
            && !provesGap(frame: 103, submit: 203) && !provesGap(submit: 203)
            && !provesGap(reset: 1) && !provesGap(same: false) && !provesGap(delta: 0.080)
            && !provesGap(pending: false) && !provesGap(cappedThirty: false)
    }

    /** Bounded recovery proof: cadence may survive one lost source, never a longer gap. */
    static func productionBackpressureGapRecoveryStressForTests() -> Bool {
        isSingleBackpressureSourceGap(
            backpressureGapPending: true,
            previousFrameId: 100,
            previousSubmitIndex: 200,
            previousResetMask: 0,
            currentFrameId: 102,
            currentSubmitIndex: 202,
            currentResetMask: 0,
            sameGeneration: true,
            sourceDeltaSeconds: 1.0 / 30.0
        )
            && !isSingleBackpressureSourceGap(
                backpressureGapPending: false,
                previousFrameId: 100,
                previousSubmitIndex: 200,
                previousResetMask: 0,
                currentFrameId: 102,
                currentSubmitIndex: 202,
                currentResetMask: 0,
                sameGeneration: true,
                sourceDeltaSeconds: 1.0 / 30.0
            )
            && !isSingleBackpressureSourceGap(
                backpressureGapPending: true,
                previousFrameId: 100,
                previousSubmitIndex: 200,
                previousResetMask: 0,
                currentFrameId: 103,
                currentSubmitIndex: 203,
                currentResetMask: 0,
                sameGeneration: true,
                sourceDeltaSeconds: 0.050
            )
            && !isSingleBackpressureSourceGap(
                backpressureGapPending: true,
                previousFrameId: 100,
                previousSubmitIndex: 200,
                previousResetMask: 1,
                currentFrameId: 102,
                currentSubmitIndex: 202,
                currentResetMask: 0,
                sameGeneration: true,
                sourceDeltaSeconds: 1.0 / 30.0
            )
            && !isSingleBackpressureSourceGap(
                backpressureGapPending: true,
                previousFrameId: UInt64.max - 1,
                previousSubmitIndex: 200,
                previousResetMask: 0,
                currentFrameId: 0,
                currentSubmitIndex: 202,
                currentResetMask: 0,
                sameGeneration: true,
                sourceDeltaSeconds: 1.0 / 30.0
            )
            && !isSingleBackpressureSourceGap(
                backpressureGapPending: true,
                previousFrameId: 100,
                previousSubmitIndex: 200,
                previousResetMask: 0,
                currentFrameId: 102,
                currentSubmitIndex: 202,
                currentResetMask: 1,
                sameGeneration: true,
                sourceDeltaSeconds: 1.0 / 30.0
            )
            && !isSingleBackpressureSourceGap(
                backpressureGapPending: true,
                previousFrameId: 100,
                previousSubmitIndex: 200,
                previousResetMask: 0,
                currentFrameId: 102,
                currentSubmitIndex: 202,
                currentResetMask: 0,
                sameGeneration: true,
                sourceDeltaSeconds: 0.051
            )
    }

    /** Deterministic boundary proof for isolated-gap recovery. */
    static func productionTimingGapRecoveryStressForTests() -> Bool {
        isRecoverableProductionTimingGap(
            hasPrevious: true,
            isSequential: true,
            resetMask: 0,
            sourceDeltaSeconds: 0.075
        )
            && !isRecoverableProductionTimingGap(
                hasPrevious: true,
                isSequential: true,
                resetMask: 0,
                sourceDeltaSeconds: 0.040
            )
            && !isRecoverableProductionTimingGap(
                hasPrevious: true,
                isSequential: false,
                resetMask: 0,
                sourceDeltaSeconds: 0.075
            )
            && !isRecoverableProductionTimingGap(
                hasPrevious: true,
                isSequential: true,
                resetMask: 1,
                sourceDeltaSeconds: 0.075
            )
            && !isRecoverableProductionTimingGap(
                hasPrevious: true,
                isSequential: true,
                resetMask: 0,
                sourceDeltaSeconds: 0.101
            )
            && !shouldEscalateRecoverableTimingGap(
                recoverable: true,
                gapAlreadyPending: false
            )
            && shouldEscalateRecoverableTimingGap(
                recoverable: true,
                gapAlreadyPending: true
            )
            && !shouldEscalateRecoverableTimingGap(
                recoverable: false,
                gapAlreadyPending: true
            )
    }
}

extension MetallumFrameInterpolationCoordinator {
    /** Timing-only stale plans are generated drops, never typed GPU failures. */
    static func productionPresentationOutcomeStressForTests() -> Bool {
        generatedPlanDisposition(inputCurrent: true, validation: .current) == .proceed
            && generatedPlanDisposition(inputCurrent: true, validation: .staleDisplayPlan)
                == .dropOptionalGenerated
            && generatedPlanDisposition(inputCurrent: false, validation: .staleDisplayPlan)
                == .inputHistoryInvalid
            && generatedPlanDisposition(inputCurrent: true, validation: .displaySyncUnavailable)
                == .schedulerUnavailable
            && generatedPlanDisposition(inputCurrent: true, validation: .schedulerDisabled)
                == .schedulerUnavailable
            && !ProductionPresentationOutcome.presented.recordsGeneratedPresentationFailure
            && !ProductionPresentationOutcome.dropped.recordsGeneratedPresentationFailure
            && ProductionPresentationOutcome.failed.recordsGeneratedPresentationFailure
            && !ProductionPresentationOutcome.presented.dropsGeneratedMember
            && ProductionPresentationOutcome.dropped.dropsGeneratedMember
            && ProductionPresentationOutcome.failed.dropsGeneratedMember
    }
}

extension MetallumFrameInterpolationCoordinator {
    /** CPU contract for ready, timeout, reservation failure, and failed-G cleanup. */
    static func productionMidpointGateLifecycleStressForTests() -> Bool {
        let deadlineNanoseconds: UInt64 = 200
        let readyNanoseconds: UInt64 = 150
        let timelyGpuReady = generatedOutputIsOnTime(
            generatedAllowed: true,
            outputSignaled: true,
            readyNanoseconds: readyNanoseconds,
            deadlineNanoseconds: deadlineNanoseconds
        )
        let lateWorkerRejected = !productionGeneratedDispatchIsOnTime(
            readyNanoseconds: readyNanoseconds,
            nowNanoseconds: 201,
            deadlineNanoseconds: deadlineNanoseconds
        )
        let timelyWorkerAccepted = productionGeneratedDispatchIsOnTime(
            readyNanoseconds: readyNanoseconds,
            nowNanoseconds: 199,
            deadlineNanoseconds: deadlineNanoseconds
        )
        let timelyGeneratedDrawable = productionDrawableDeadlineAllowsWork(
            generated: true,
            readyNanoseconds: readyNanoseconds,
            nowNanoseconds: 199,
            deadlineNanoseconds: deadlineNanoseconds
        )
        let lateGeneratedDrawable = !productionDrawableDeadlineAllowsWork(
            generated: true,
            readyNanoseconds: readyNanoseconds,
            nowNanoseconds: 200,
            deadlineNanoseconds: deadlineNanoseconds
        )
        let mandatoryRealAfterGeneratedDeadline = productionDrawableDeadlineAllowsWork(
            generated: false,
            readyNanoseconds: 0,
            nowNanoseconds: 201,
            deadlineNanoseconds: nil
        )
        var deadlineMissCounts = MetallumFrameInterpolationTelemetry.GeneratedDeadlineMissCounts()
        deadlineMissCounts.record(.outputReadiness)
        deadlineMissCounts.record(.beforeDrawable)
        deadlineMissCounts.record(.drawableAcquisition)
        deadlineMissCounts.record(.drawableAcquisition)
        deadlineMissCounts.record(.encodeOrCommit)
        deadlineMissCounts.record(.syntheticPacing)
        // The same source rate can arrive alternating early and late. An
        // early hand-off must not expire a ready G prematurely; a late one
        // must not lengthen the mandatory R hold beyond the latched cadence.
        let producerReady: UInt64 = 10_000_000
        let pacingDeadline = productionRealPresentationDeadline(
            producerReadyNanoseconds: producerReady,
            sourceCadenceIntervalSeconds: 1.0 / 60.0
        )
        return timelyGpuReady
            && lateWorkerRejected
            && timelyWorkerAccepted
            && timelyGeneratedDrawable
            && lateGeneratedDrawable
            && mandatoryRealAfterGeneratedDeadline
            && deadlineMissCounts.total == 6
            && deadlineMissCounts.outputReadiness == 1
            && deadlineMissCounts.beforeDrawable == 1
            && deadlineMissCounts.drawableAcquisition == 2
            && deadlineMissCounts.encodeOrCommit == 1
            && deadlineMissCounts.syntheticPacing == 1
            && pacingDeadline == 18_072_916
            && productionRealPresentationDeadline(
                producerReadyNanoseconds: producerReady,
                sourceCadenceIntervalSeconds: 0
            ) == nil
            && productionMidpointGateRequiresReservation(
                readiness: .ready(readyNanoseconds: readyNanoseconds)
            )
            && !productionMidpointGateRequiresReservation(readiness: .late)
            && !productionMidpointGateRequiresReservation(readiness: .unavailable)
            && !productionMidpointGateRequiresFlush(
                reservationSucceeded: false,
                generatedSubmitted: false
            )
            && productionMidpointGateRequiresFlush(
                reservationSucceeded: true,
                generatedSubmitted: false
            )
            && !productionMidpointGateRequiresFlush(
                reservationSucceeded: true,
                generatedSubmitted: true
            )
    }
}

extension MetallumFrameInterpolationCoordinator {
    /** Deterministic proof for the session-local on-glass circuit breaker. */
    static func productionOnGlassHealthStressForTests() -> Bool {
        var pressure = ProductionOnGlassHealthGate()
        guard !pressure.observeTransportPressure(nowNanoseconds: 1),
              !pressure.observeTransportPressure(nowNanoseconds: 250_000_001),
              !pressure.observeTransportPressure(nowNanoseconds: 300_000_001),
              pressure.observeTransportPressure(nowNanoseconds: 350_000_001),
              pressure.runtimeReason == .queuePressure,
              !pressure.allowsGeneratedPresentation else { return false }
        func feedback(
            missed: Bool = false,
            severe: Bool = false,
            valid: Bool = true,
            outOfOrder: Bool = false,
            retarget: Bool = false,
            unexpected: Bool = false,
            tracked: Bool = true,
            presentedTime: Double = 1.0
        ) -> MetallumExtendedProMotionScheduler.OnGlassPresentationFeedback {
            .init(
                presentedTimeSeconds: presentedTime,
                currentGeneration: true,
                validTimestamp: valid,
                trackedPresentation: tracked,
                comparableFiInterval: !retarget && !unexpected && valid,
                unexpectedFiTransition: unexpected,
                targetMissed: missed,
                severeLate: severe,
                outOfOrder: outOfOrder,
                retargetBoundary: retarget
            )
        }
        func sample(
            _ gate: inout ProductionOnGlassHealthGate,
            _ observation: MetallumExtendedProMotionScheduler.OnGlassPresentationFeedback,
            generated: Bool = true,
            now: UInt64 = 1_000_000_000
        ) -> Bool {
            gate.observe(observation, generatedPresentation: generated, nowNanoseconds: now)
        }

        var healthy = ProductionOnGlassHealthGate()
        guard healthy.runtimeState == .warming,
              healthy.runtimeReason == .awaitingProductionSource else { return false }
        healthy.observeProductionSource()
        guard healthy.runtimeReason == .measuringOnGlass else { return false }
        for _ in 0..<(ProductionOnGlassHealthGate.evaluationIntervalCount - 1) {
            guard !sample(&healthy, feedback()) else { return false }
        }
        guard healthy.runtimeState == .warming,
              !sample(&healthy, feedback()),
              healthy.runtimeState == .active,
              healthy.runtimeReason == .none else {
            return false
        }
        guard !sample(&healthy, feedback(retarget: true)),
              healthy.runtimeState == .active,
              healthy.runtimeReason == .none else {
            return false
        }

        for reason in [RuntimeReason.waitingForFixedDisplayCadence, .waitingForSteadySourceCadence] {
            var cadenceWait = healthy
            cadenceWait.observeIntentionalCadenceWait(reason)
            for _ in 0..<ProductionOnGlassHealthGate.evaluationIntervalCount {
                guard !sample(&cadenceWait, feedback()) else { return false }
            }
            guard cadenceWait.runtimeState == .warming,
                  cadenceWait.runtimeReason == reason else { return false }
            cadenceWait.observeIntentionalCadenceWait(nil)
            guard cadenceWait.runtimeReason == .measuringOnGlass else { return false }
            for _ in 0..<ProductionOnGlassHealthGate.evaluationIntervalCount {
                guard !sample(&cadenceWait, feedback()) else { return false }
            }
            guard cadenceWait.runtimeState == .active else { return false }
            cadenceWait.observeIntentionalCadenceWait(reason)
            guard !sample(&cadenceWait, feedback(valid: false, presentedTime: .nan)),
                  sample(&cadenceWait, feedback(valid: false, presentedTime: .nan)) else { return false }
            cadenceWait.observeIntentionalCadenceWait(reason)
            guard cadenceWait.runtimeState == .unavailable,
                  cadenceWait.runtimeReason == .onGlassTimestamp else { return false }
        }

        let fixedPanel = FixedPanelCadence(displayGeneration: 4, sourceRate: 60)
        let panelInterval = fixedPanel.outputIntervalSeconds
        let windowCount = ProductionOnGlassHealthGate.evaluationIntervalCount
        let windowEnd = 1.0 + Double(windowCount - 1) * panelInterval
        let fixedMiss = RuntimeReason.waitingForFixedDisplayCadence
        func observeFixedBlock(
            _ gate: inout ProductionOnGlassHealthGate,
            start: Double,
            step: Double,
            severeCount: Int = 0
        ) -> Bool {
            for index in 0..<windowCount {
                let observation = feedback(
                    severe: index < severeCount,
                    presentedTime: start + Double(index) * step
                )
                guard !gate.observe(
                    observation, generatedPresentation: index % 2 == 0, fixedPanelCadence: fixedPanel
                ) else { return false }
            }
            return true
        }

        var fixedAligned = ProductionOnGlassHealthGate()
        guard observeFixedBlock(&fixedAligned, start: 1.0, step: panelInterval),
              fixedAligned.runtimeState == .active else { return false }
        var intermittentWait = fixedAligned
        intermittentWait.observeIntentionalCadenceWait(
            fixedMiss, fixedPanelCadence: fixedPanel, nowSeconds: windowEnd + 2 * panelInterval
        )
        guard intermittentWait.runtimeState == .active,
              intermittentWait.runtimeReason == .none else { return false }
        intermittentWait.observeIntentionalCadenceWait(
            fixedMiss, fixedPanelCadence: fixedPanel, nowSeconds: windowEnd + 0.20
        )
        guard intermittentWait.runtimeState == .warming,
              intermittentWait.runtimeReason == fixedMiss else { return false }

        var staleProof = fixedAligned
        let lateSample = windowEnd + 1.5
        guard !staleProof.observe(
            feedback(presentedTime: lateSample), generatedPresentation: true, fixedPanelCadence: fixedPanel
        ) else { return false }
        staleProof.observeIntentionalCadenceWait(
            fixedMiss, fixedPanelCadence: fixedPanel, nowSeconds: lateSample + panelInterval
        )
        guard staleProof.runtimeReason == fixedMiss else { return false }

        var sparse = ProductionOnGlassHealthGate()
        guard observeFixedBlock(&sparse, start: 1.0, step: 2 * panelInterval),
              sparse.runtimeState == .active else { return false }
        sparse.observeIntentionalCadenceWait(
            fixedMiss, fixedPanelCadence: fixedPanel, nowSeconds: 2 * windowEnd - 1.0 + panelInterval
        )
        guard sparse.runtimeReason == fixedMiss else { return false }

        var differentDisplay = fixedAligned
        differentDisplay.observeIntentionalCadenceWait(
            fixedMiss,
            fixedPanelCadence: FixedPanelCadence(displayGeneration: 5, sourceRate: 60),
            nowSeconds: windowEnd + panelInterval
        )
        guard differentDisplay.runtimeReason == fixedMiss else { return false }

        var resetSource = fixedAligned
        resetSource.invalidateFixedPanelProof()
        resetSource.observeIntentionalCadenceWait(
            fixedMiss, fixedPanelCadence: fixedPanel, nowSeconds: windowEnd + panelInterval
        )
        guard resetSource.runtimeReason == fixedMiss else { return false }

        var degraded = fixedAligned
        guard observeFixedBlock(
            &degraded, start: windowEnd + panelInterval, step: panelInterval,
            severeCount: ProductionOnGlassHealthGate.maximumSevereIntervals + 1
        ) else { return false }
        degraded.observeIntentionalCadenceWait(
            fixedMiss, fixedPanelCadence: fixedPanel, nowSeconds: windowEnd + Double(windowCount + 1) * panelInterval
        )
        guard degraded.runtimeReason == fixedMiss else { return false }

        var retargetedCadence = ProductionOnGlassHealthGate()
        for index in 0..<ProductionOnGlassHealthGate.evaluationIntervalCount {
            if index > 0 && index % 10 == 0 {
                guard !sample(&retargetedCadence, feedback(retarget: true)),
                      retargetedCadence.runtimeState == .warming else {
                    return false
                }
            }
            guard !sample(&retargetedCadence, feedback()) else { return false }
        }
        guard retargetedCadence.runtimeState == .active,
              retargetedCadence.runtimeReason == .none else { return false }

        var startupTransient = ProductionOnGlassHealthGate()
        for index in 0..<ProductionOnGlassHealthGate.evaluationIntervalCount {
            guard !sample(&startupTransient, feedback(
                missed: index < 52,
                severe: index < 9
            )) else { return false }
        }
        guard startupTransient.runtimeState == .warming else { return false }
        for _ in 0..<ProductionOnGlassHealthGate.evaluationIntervalCount {
            guard !sample(&startupTransient, feedback()) else { return false }
        }
        guard startupTransient.runtimeState == .active,
              startupTransient.runtimeReason == .none else { return false }

        // Reproduce the observed 40-50 FPS route: around a quarter of target
        // intervals miss by a panel step, with at most two severe stalls per
        // 120 intervals. It must remain available across successive windows.
        var softCadence = ProductionOnGlassHealthGate()
        for _ in 0..<2 {
            for index in 0..<ProductionOnGlassHealthGate.evaluationIntervalCount {
                guard !sample(&softCadence, feedback(
                    missed: index < 30,
                    severe: index < 2
                )) else { return false }
            }
        }
        guard softCadence.runtimeState == .active,
              softCadence.runtimeReason == .none else { return false }

        var cadenceFailure = ProductionOnGlassHealthGate()
        // Exact linked Y90 failure windows: target misses are within 48,
        // but 9 and 13 severe intervals exceed 8 in consecutive blocks.
        for block in 0..<ProductionOnGlassHealthGate.maximumConsecutiveUnhealthyBlocks {
            for index in 0..<ProductionOnGlassHealthGate.evaluationIntervalCount {
                let tripped = sample(&cadenceFailure, feedback(
                    missed: index < (block == 0 ? 43 : 47),
                    severe: index < (block == 0 ? 9 : 13)
                ))
                let shouldTrip = block == ProductionOnGlassHealthGate.maximumConsecutiveUnhealthyBlocks - 1
                    && index == ProductionOnGlassHealthGate.evaluationIntervalCount - 1
                if tripped != shouldTrip { return false }
            }
            if block == 0, cadenceFailure.runtimeState != .warming {
                return false
            }
        }
        guard cadenceFailure.runtimeState == .warming,
              cadenceFailure.runtimeReason == .onGlassCadence,
              !cadenceFailure.allowsGeneratedPresentation,
              !sample(&cadenceFailure, feedback()) else {
            return false
        }
        // Healthy callbacks alone cannot reopen a real-only cooldown or
        // claim proof after the epoch was reset. Even eligible sources must
        // wait one second; an ineligible source restarts the eight-source probe.
        for _ in 0..<ProductionOnGlassHealthGate.evaluationIntervalCount {
            guard !sample(&cadenceFailure, feedback()),
                  cadenceFailure.isCadenceRecovering else { return false }
        }
        for _ in 0..<ProductionOnGlassHealthGate.cadenceRecoverySourceCount {
            guard !cadenceFailure.observeProductionSource(
                nowNanoseconds: 1_999_999_999, sourceEligibleForReprobe: true
            ) else { return false }
        }
        for _ in 0..<(ProductionOnGlassHealthGate.cadenceRecoverySourceCount - 1) {
            guard !cadenceFailure.observeProductionSource(
                nowNanoseconds: 2_000_000_000, sourceEligibleForReprobe: true
            ) else { return false }
        }
        guard !cadenceFailure.observeProductionSource(
            nowNanoseconds: 2_000_000_001, sourceEligibleForReprobe: false
        ) else { return false }
        for _ in 0..<(ProductionOnGlassHealthGate.cadenceRecoverySourceCount - 1) {
            guard !cadenceFailure.observeProductionSource(
                nowNanoseconds: 2_000_000_002, sourceEligibleForReprobe: true
            ), !cadenceFailure.allowsGeneratedPresentation else { return false }
        }
        guard cadenceFailure.observeProductionSource(
            nowNanoseconds: 2_000_000_003, sourceEligibleForReprobe: true
        ), cadenceFailure.runtimeState == .warming,
        cadenceFailure.runtimeReason == .measuringOnGlass,
        cadenceFailure.allowsGeneratedPresentation else { return false }
        for _ in 0..<(ProductionOnGlassHealthGate.evaluationIntervalCount - 1) {
            guard !sample(&cadenceFailure, feedback()),
                  cadenceFailure.runtimeState == .warming else { return false }
        }
        guard !sample(&cadenceFailure, feedback()),
              cadenceFailure.runtimeState == .active else { return false }

        // An already proven session gets the same bounded reprobe when a
        // later sustained cadence-only degradation repeats.
        for block in 0..<ProductionOnGlassHealthGate.maximumConsecutiveUnhealthyBlocks {
            for index in 0..<ProductionOnGlassHealthGate.evaluationIntervalCount {
                let tripped = sample(&cadenceFailure, feedback(severe: index < 9), now: 3_000_000_000)
                let shouldTrip = block == ProductionOnGlassHealthGate.maximumConsecutiveUnhealthyBlocks - 1
                    && index == ProductionOnGlassHealthGate.evaluationIntervalCount - 1
                guard tripped == shouldTrip else { return false }
            }
        }
        guard cadenceFailure.isCadenceRecovering,
              !cadenceFailure.allowsGeneratedPresentation else { return false }

        var variableCadence = ProductionOnGlassHealthGate()
        for index in 0..<ProductionOnGlassHealthGate.evaluationIntervalCount {
            guard !sample(&variableCadence, feedback(
                missed: index < 10,
                severe: index < 1
            )) else { return false }
        }
        guard variableCadence.runtimeState == .active,
              variableCadence.runtimeReason == .none else { return false }

        var compositorDrops = ProductionOnGlassHealthGate()
        let droppedDrawable = feedback(valid: false, presentedTime: 0)
        guard !sample(&compositorDrops, droppedDrawable),
              !sample(&compositorDrops, feedback()),
              !sample(&compositorDrops, droppedDrawable),
              sample(&compositorDrops, droppedDrawable),
              compositorDrops.isCadenceRecovering,
              !compositorDrops.allowsGeneratedPresentation else { return false }
        for index in 0..<ProductionOnGlassHealthGate.cadenceRecoverySourceCount {
            let reopened = compositorDrops.observeProductionSource(
                nowNanoseconds: 2_000_000_000, sourceEligibleForReprobe: true
            )
            guard reopened == (index == ProductionOnGlassHealthGate.cadenceRecoverySourceCount - 1)
                else { return false }
        }
        var nextBurstAt: UInt64 = 3_000_000_000
        for expectedDelay in [UInt64(2_000_000_000), 4_000_000_000, 4_000_000_000] {
            guard !sample(&compositorDrops, droppedDrawable, now: nextBurstAt),
                  sample(&compositorDrops, droppedDrawable, now: nextBurstAt),
                  compositorDrops.currentRecoveryCooldownNanoseconds == expectedDelay else { return false }
            let retryAt = nextBurstAt + expectedDelay
            guard !compositorDrops.observeProductionSource(
                nowNanoseconds: retryAt - 1, sourceEligibleForReprobe: true
            ) else { return false }
            for index in 0..<ProductionOnGlassHealthGate.cadenceRecoverySourceCount {
                let reopened = compositorDrops.observeProductionSource(
                    nowNanoseconds: retryAt, sourceEligibleForReprobe: true
                )
                guard reopened == (index == ProductionOnGlassHealthGate.cadenceRecoverySourceCount - 1)
                    else { return false }
            }
            nextBurstAt = retryAt + 1_000_000_000
        }
        for _ in 0..<ProductionOnGlassHealthGate.evaluationIntervalCount {
            guard !sample(&compositorDrops, feedback(), now: nextBurstAt) else { return false }
        }
        guard compositorDrops.runtimeState == .active,
              !sample(&compositorDrops, droppedDrawable, now: nextBurstAt),
              sample(&compositorDrops, droppedDrawable, now: nextBurstAt),
              compositorDrops.currentRecoveryCooldownNanoseconds
                == ProductionOnGlassHealthGate.cadenceRecoveryCooldownNanoseconds else { return false }

        var timestampFailure = ProductionOnGlassHealthGate()
        guard !sample(&timestampFailure, feedback(valid: false)),
              sample(&timestampFailure, feedback(valid: false)),
              timestampFailure.runtimeState == .unavailable,
              timestampFailure.runtimeReason == .onGlassTimestamp else {
            return false
        }
        for _ in 0..<ProductionOnGlassHealthGate.cadenceRecoverySourceCount {
            guard !timestampFailure.observeProductionSource(
                nowNanoseconds: 100_000_000_000, sourceEligibleForReprobe: true
            ), timestampFailure.runtimeState == .unavailable else { return false }
        }
        var orderingFailure = ProductionOnGlassHealthGate()
        guard !sample(&orderingFailure, feedback(outOfOrder: true)),
              sample(&orderingFailure, feedback(outOfOrder: true)),
              orderingFailure.runtimeState == .unavailable else {
            return false
        }
        var untrackedRealOnly = ProductionOnGlassHealthGate()
        guard !sample(
                &untrackedRealOnly,
                feedback(valid: false, tracked: false),
                generated: false
              ),
              untrackedRealOnly.runtimeState == .warming else {
            return false
        }
        var missingMember = ProductionOnGlassHealthGate()
        for block in 0..<ProductionOnGlassHealthGate.maximumConsecutiveUnhealthyBlocks {
            for index in 0..<ProductionOnGlassHealthGate.evaluationIntervalCount {
                let tripped = sample(
                    &missingMember,
                    feedback(unexpected: index < 9),
                    generated: index % 2 == 0
                )
                let shouldTrip = block == ProductionOnGlassHealthGate.maximumConsecutiveUnhealthyBlocks - 1
                    && index == ProductionOnGlassHealthGate.evaluationIntervalCount - 1
                if tripped != shouldTrip { return false }
            }
        }
        guard missingMember.runtimeState == .warming,
              missingMember.runtimeReason == .onGlassCadence else {
            return false
        }
        guard !missingMember.observeProductionSource(
            nowNanoseconds: 100_000_000_000, sourceEligibleForReprobe: true
        ), !missingMember.allowsGeneratedPresentation else { return false }
        // Missing members and late intervals are both recoverable cadence faults.
        var mixedMemberFailure = ProductionOnGlassHealthGate()
        for block in 0..<ProductionOnGlassHealthGate.maximumConsecutiveUnhealthyBlocks {
            for index in 0..<ProductionOnGlassHealthGate.evaluationIntervalCount {
                _ = sample(&mixedMemberFailure, feedback(
                    severe: index < 9, unexpected: block == 0 && index == 0
                ))
            }
        }
        guard mixedMemberFailure.runtimeState == .warming,
              mixedMemberFailure.isCadenceRecovering else { return false }
        var lateOldEpoch = ProductionOnGlassHealthGate()
        lateOldEpoch.observeProductionSource()
        guard lateOldEpoch.observe(
            feedback(),
            generatedPresentation: true,
            submissionEpoch: 10,
            currentEpoch: 11
        ) == .staleEpoch else { return false }
        for _ in 0..<(ProductionOnGlassHealthGate.evaluationIntervalCount - 1) {
            guard lateOldEpoch.observe(
                feedback(),
                generatedPresentation: true,
                submissionEpoch: 11,
                currentEpoch: 11
            ) == .accepted,
            lateOldEpoch.runtimeState == .warming else {
                return false
            }
        }
        guard lateOldEpoch.observe(
            feedback(),
            generatedPresentation: true,
            submissionEpoch: 11,
            currentEpoch: 11
        ) == .accepted,
        lateOldEpoch.runtimeState == .active,
        lateOldEpoch.runtimeReason == .none else {
            return false
        }

        // A newer source submitted within the same history epoch does not
        // make an already-ordered presented callback stale.
        var sameEpochCallbacks = ProductionOnGlassHealthGate()
        var newestSourceSequence: UInt64 = 40
        for _ in 0..<ProductionOnGlassHealthGate.evaluationIntervalCount {
            newestSourceSequence &+= 1
            guard sameEpochCallbacks.observe(
                feedback(),
                generatedPresentation: true,
                submissionEpoch: 12,
                currentEpoch: 12
            ) == .accepted else { return false }
        }
        guard newestSourceSequence == 160,
              sameEpochCallbacks.runtimeState == .active,
              sameEpochCallbacks.runtimeReason == .none else {
            return false
        }

        var epochTimestampFailure = ProductionOnGlassHealthGate()
        guard epochTimestampFailure.observe(
            feedback(valid: false),
            generatedPresentation: true,
            submissionEpoch: 13,
            currentEpoch: 13
        ) == .accepted,
        epochTimestampFailure.observe(
            feedback(valid: false),
            generatedPresentation: true,
            submissionEpoch: 13,
            currentEpoch: 13
        ) == .tripped,
        epochTimestampFailure.runtimeState == .unavailable,
        epochTimestampFailure.runtimeReason == .onGlassTimestamp else {
            return false
        }
        return true
    }

    /** Deterministic no-sleep proof for the accepted-source clock. */
    static func acceptedSourceClockStressForTests() -> Bool {
        var baseline: UInt64?
        func accept(_ timestamp: UInt64) -> Double? {
            defer { baseline = timestamp }
            guard let baseline else { return nil }
            return acceptedSourceDeltaSeconds(
                previousTimestampNanoseconds: baseline,
                acceptedTimestampNanoseconds: timestamp
            )
        }

        guard accept(1_000_000_000) == nil else { return false }
        // A rejected/non-published attempt at 1_008_333_333 deliberately does
        // not call accept and therefore cannot advance the source clock.
        guard let first = accept(1_016_666_667),
              abs(first - 0.016_666_667) < 0.000_000_001,
              let second = accept(1_033_333_334),
              abs(second - 0.016_666_667) < 0.000_000_001,
              accept(1_033_333_334) == nil else {
            return false
        }
        baseline = nil
        guard accept(9_000_000_000) == nil,
              let afterReset = accept(9_016_666_667),
              abs(afterReset - 0.016_666_667) < 0.000_000_001 else {
            return false
        }

        // Alternating 0/13-ms transport waits wildly distort publish deltas
        // (38 then 12 ms), but these already-rendered sources remain exactly
        // 25 ms apart. A real overrun still appears in the following ready
        // timestamp rather than being hidden.
        baseline = nil
        let readyTimes: [UInt64] = [20_000_000_000, 20_025_000_000, 20_050_000_000]
        let publishTimes: [UInt64] = [20_000_000_000, 20_038_000_000, 20_050_000_000]
        guard publishTimes[1] - publishTimes[0] == 38_000_000,
              publishTimes[2] - publishTimes[1] == 12_000_000,
              accept(readyTimes[0]) == nil,
              let stableOne = accept(readyTimes[1]),
              abs(stableOne - 0.025) < 0.000_000_001,
              let stableTwo = accept(readyTimes[2]),
              abs(stableTwo - 0.025) < 0.000_000_001,
              let trueOverrun = accept(20_090_000_000),
              abs(trueOverrun - 0.040) < 0.000_000_001 else {
            return false
        }
        return true
    }
}

extension MetallumFrameInterpolationCoordinator {
    /** Regression for A-encoded -> B-accepted-only -> C-reset-prime -> D-qualified. */
    static func productionHistoryRoutingStressForTests() -> Bool {
        let frameA = productionHistoryRouteDecision(
            hasAdjacentPredecessor: true,
            historyEligible: true,
            capacityAvailable: true,
            nativeGateAvailable: true,
            resetPending: false,
            predecessorWasLastEncodedSource: true,
            schedulerRequestsGeneratedPresentation: false
        )
        guard frameA.encodeHistory,
              frameA.pairQualified,
              !frameA.presentGenerated else { return false }

        // B remains an accepted real source, but it is below the history floor.
        // The coordinator must prime again instead of pairing C against A.
        let acceptedOnlyB = productionHistoryRouteDecision(
            hasAdjacentPredecessor: true,
            historyEligible: false,
            capacityAvailable: true,
            nativeGateAvailable: true,
            resetPending: false,
            predecessorWasLastEncodedSource: true,
            schedulerRequestsGeneratedPresentation: false
        )
        guard !acceptedOnlyB.encodeHistory else { return false }

        let resetPrimeC = productionHistoryRouteDecision(
            hasAdjacentPredecessor: true,
            historyEligible: true,
            capacityAvailable: true,
            nativeGateAvailable: true,
            resetPending: !acceptedOnlyB.encodeHistory,
            predecessorWasLastEncodedSource: acceptedOnlyB.encodeHistory,
            schedulerRequestsGeneratedPresentation: true
        )
        guard resetPrimeC.encodeHistory,
              resetPrimeC.resetInterpolator,
              !resetPrimeC.pairQualified,
              !resetPrimeC.presentGenerated else { return false }

        let qualifiedD = productionHistoryRouteDecision(
            hasAdjacentPredecessor: true,
            historyEligible: true,
            capacityAvailable: true,
            nativeGateAvailable: true,
            resetPending: !resetPrimeC.encodeHistory,
            predecessorWasLastEncodedSource: resetPrimeC.encodeHistory,
            schedulerRequestsGeneratedPresentation: true
        )
        guard qualifiedD.encodeHistory,
              qualifiedD.pairQualified,
              qualifiedD.presentGenerated else { return false }

        let belowSourceFloor = productionHistoryRouteDecision(
            hasAdjacentPredecessor: true,
            historyEligible: false,
            capacityAvailable: true,
            nativeGateAvailable: true,
            resetPending: false,
            predecessorWasLastEncodedSource: true,
            schedulerRequestsGeneratedPresentation: false
        )
        let boundedQueue = productionHistoryRouteDecision(
            hasAdjacentPredecessor: true,
            historyEligible: true,
            capacityAvailable: false,
            nativeGateAvailable: true,
            resetPending: false,
            predecessorWasLastEncodedSource: true,
            schedulerRequestsGeneratedPresentation: true
        )
        let nativeFault = productionHistoryRouteDecision(
            hasAdjacentPredecessor: true,
            historyEligible: true,
            capacityAvailable: true,
            nativeGateAvailable: false,
            resetPending: false,
            predecessorWasLastEncodedSource: true,
            schedulerRequestsGeneratedPresentation: true
        )
        return !belowSourceFloor.encodeHistory
            && !boundedQueue.encodeHistory
            && !nativeFault.encodeHistory
    }
}
