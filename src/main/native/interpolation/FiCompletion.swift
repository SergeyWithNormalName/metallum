import Foundation
import Metal
import MetalFX
import QuartzCore

extension MetallumFrameInterpolationCoordinator {
    /**
     * Publishes R_N's slot fence and releases producer admission at commit.
     * The serial PresentThread may now begin N+1: CAMetalLayer's three-drawable
     * pool is the sole authority for its nextDrawable availability.
     */
    func markProductionRealSubmittedLocked(_ ticket: UInt64) -> Bool {
        guard let pending = tickets[ticket] else {
            return false
        }
        pending.realPresentationSubmitted = true
        guard pending.production != nil,
              pending.realPresentationFenceValue != 0,
              pending.reuseFence != nil else {
            assertionFailure("FI real presentation committed without a slot reuse fence")
            return false
        }
        // The signal encoder has already been appended to this committed CB.
        // Publish only now: a pre-commit/encoder failure must leave the next
        // producer free of a wait value that can never be reached.
        pending.realPresentationFencePublished = true
        updateProductionAdmissionPhaseLocked(ticket, .realCommitted)
        if slotIsOwnedByTicketLocked(pending.slot, ticket: ticket, epoch: pending.slotEpoch) {
            slots[pending.slot].reusableFenceValue = max(
                slots[pending.slot].reusableFenceValue,
                pending.realPresentationFenceValue
            )
        }
        detachProductionAdmissionAfterRealCommitLocked(pending, ticket: ticket)
        if activePresentationTicket == ticket {
            activePresentationTicket = nil
        }
        state.broadcast()
        return true
    }

    /**
     * Completion can race `commit()` returning on another driver thread.  If
     * publication is still in progress, retain only the result; the commit
     * side claims and finalizes it after the slot fence becomes visible.
     */
    func completeProductionRealPresentationCommandBuffer(
        _ ticket: UInt64,
        succeeded: Bool
    ) {
        var outcome: (succeeded: Bool, abandoned: Bool)?
        state.lock()
        activePresentationCommandBuffers = max(activePresentationCommandBuffers - 1, 0)
        guard let pending = tickets[ticket] else {
            state.broadcast()
            state.unlock()
            return
        }
        if pending.realPresentationCommitInProgress {
            pending.deferredRealPresentationCompletionSucceeded = succeeded
            state.broadcast()
            state.unlock()
            return
        }
        let effectiveSuccess = succeeded
            && pending.realPresentationFencePublished
            && !pending.realPresentationPublicationFailed
        outcome = claimProductionRealPresentationCompletionLocked(
            pending,
            ticket: ticket,
            succeeded: effectiveSuccess
        )
        state.broadcast()
        state.unlock()
        if let outcome {
            finalizeProductionRealPresentationCompletion(
                ticket,
                succeeded: outcome.succeeded,
                abandoned: outcome.abandoned
            )
        }
    }

    /** Claims exactly one post-publication completion while coordinator state is locked. */
    func claimProductionRealPresentationCompletionLocked(
        _ pending: Ticket,
        ticket: UInt64,
        succeeded: Bool
    ) -> (succeeded: Bool, abandoned: Bool)? {
        guard !pending.realPresentationCompletionFinalized else { return nil }
        pending.realPresentationCompletionFinalized = true
        pending.realPresentationCompleted = true
        if !succeeded {
            let successorMayBePipelined = tickets.contains { candidate in
                let (successorTicket, successor) = candidate
                return successorTicket > ticket
                    && successor.production != nil
                    && (successor.productionScheduled
                        || successor.generatedPresentationSubmitted
                        || successor.realPresentationSubmitted)
            }
            // Completion is the earliest safe CPU fallback frontier; if the
            // command buffer faulted before its GPU signal, release only this
            // ticket's recorded event value.
            signalFailedRealPresentationFenceLocked(pending, ticket: ticket)
            if successorMayBePipelined {
                // Once successor G may already be committed on the serial
                // present queue, retrying this older R would violate G/R FIFO.
                // Fail open and invalidate FI history instead.
                pending.abandoned = true
            }
        }
        return (succeeded, pending.abandoned)
    }

    func finalizeProductionRealPresentationCompletion(
        _ ticket: UInt64,
        succeeded: Bool,
        abandoned: Bool
    ) {
        if abandoned {
            finishProductionTicket(ticket, realPresented: false)
        } else if succeeded {
            finishProductionTicket(ticket, realPresented: true)
        } else {
            retryOrAbandonMandatoryReal(ticket)
        }
    }

    func finishProductionPresentationCommandBuffer() {
        state.lock()
        activePresentationCommandBuffers = max(activePresentationCommandBuffers - 1, 0)
        state.broadcast()
        state.unlock()
    }

    /** Fails open if a committed producer never reaches its GPU-ready signal. */
    func expirePresentationWatchdogs() {
        let now = MetallumMonotonicClock.nowNanoseconds()
        var producerExpired: [UInt64] = []
        state.lock()
        for (ticket, pending) in tickets {
            if let deadline = pending.producerFailureWatchdogDeadline,
               deadline <= now,
               !pending.producerOutputSignaled {
                pending.producerFailureWatchdogDeadline = nil
                pending.producerFailed = true
                producerExpired.append(ticket)
            }
        }
        state.unlock()
        for ticket in producerExpired {
            abandonProductionTicket(ticket)
        }
    }

    func nextPresentationWatchdogDeadline() -> UInt64? {
        state.lock()
        defer { state.unlock() }
        let deadlines = tickets.values.compactMap { pending in
            [
                pending.producerFailureWatchdogDeadline
            ]
                .compactMap { $0 }
                .min()
        }
        return deadlines.min()
    }
}

extension MetallumFrameInterpolationCoordinator {
    /** Defers reset until no interpolator command can still read its history. */
    func recordDroppedProductionGenerated() {
        // Generated output is optional.  Its matching mandatory real remains
        // coordinator-owned and becomes exact history, so a late drawable does
        // not itself break MetalFX adjacency or force a two-real re-prime.
        MetallumFrameInterpolationTelemetry.shared.recordLateGeneratedDrop()
    }

    /** Display/sync contract changes are real discontinuities, unlike a late optional drawable. */
    func markProductionDiscontinuity() {
        state.lock()
        resetEpoch &+= 1
        productionNeedsReprime = true
        productionInterpolatorNeedsReset = true
        // The scheduler has already invalidated this stale optional plan.
        // Re-prime future cadence without invalidating other accepted pairs.
        resetProductionCadenceLocked(preservingAcceptedPlans: true)
        for candidate in tickets.values where candidate.production != nil {
            candidate.generatedPresentationSuppressed = true
        }
        state.unlock()
    }

    static func productionMidpointDeadline(
        readyNanoseconds: UInt64,
        deltaSeconds: Double,
        submissionCompensationSeconds: Double = 0,
        allowsSteadyThirtyFps: Bool = false
    ) -> UInt64 {
        let bounded = min(
            max(deltaSeconds, 1.0 / 240.0),
            allowsSteadyThirtyFps
                ? MetallumExtendedProMotionScheduler.steadyThirtySourceInterval
                : MetallumExtendedProMotionScheduler.nominalMaximumInterpolationSourceInterval
        )
        let compensation = submissionCompensationSeconds.isFinite
            ? min(max(submissionCompensationSeconds, 0), bounded * 0.25) : 0
        // Match Apple's PresentThread helper: 31/64 (~48%) of the measured
        // source interval leaves scheduling margin before midpoint. Adaptive
        // presentation adds only a sub-step phase correction for the
        // generated drawable's post-callback submission cost.
        return readyNanoseconds &+ UInt64(
            (bounded * (31.0 / 64.0) + compensation) * 1_000_000_000.0
        )
    }

    static func productionRealPresentationDeadline(
        producerReadyNanoseconds: UInt64,
        sourceCadenceIntervalSeconds: Double,
        allowsSteadyThirtyFps: Bool = false
    ) -> UInt64? {
        let maximumSampleInterval = MetallumExtendedProMotionScheduler.maximumInterpolationSourceSampleInterval
        guard producerReadyNanoseconds > 0,
              sourceCadenceIntervalSeconds.isFinite,
              sourceCadenceIntervalSeconds >= MetallumExtendedProMotionScheduler.minimumInterpolationSourceInterval,
              sourceCadenceIntervalSeconds <= maximumSampleInterval else {
            return nil
        }
        return productionMidpointDeadline(
            readyNanoseconds: producerReadyNanoseconds,
            deltaSeconds: sourceCadenceIntervalSeconds,
            allowsSteadyThirtyFps: allowsSteadyThirtyFps
        )
    }

    /** Called when Java falls back to a normal real-frame presentation. */
    func noteUnmanagedProductionFrame(preservingCadenceForSingleBackpressureSkip: Bool = false) {
        state.lock()
        guard !shuttingDown else {
            state.unlock()
            return
        }
        productionNeedsReprime = true
        productionInterpolatorNeedsReset = true
        // This source is outside the retained history chain, but an older
        // accepted pair is still valid and must keep its original display plan.
        // A single backpressure rejection gets one chance to preserve the
        // scheduler estimator; the next admitted frame must prove the exact
        // one-source gap or the normal reset path runs there.
        if preservingCadenceForSingleBackpressureSkip {
            productionBackpressureGapPending = true
        } else {
            productionBackpressureGapPending = false
            resetProductionCadenceLocked(preservingAcceptedPlans: true)
        }
        state.unlock()
    }

    /**
     * Called by the legacy presenter before it acquires a drawable. A busy FI
     * pipeline drops this optional real presentation immediately; the render
     * thread never waits for an older generated/mandatory-real pair to drain.
     */
    func canPresentUnmanagedFrame(recordBackpressureDrop: Bool = true) -> Bool {
        state.lock()
        guard !shuttingDown else {
            state.unlock()
            return true
        }
        guard tickets.isEmpty
                && activeProductionFiJobs == 0
                && productionPacingWork == nil
                && activePresentationCommandBuffers == 0 else {
            let productionTickets = productionAdmissionCountLocked()
            let totalTickets = tickets.count
            let activeFiJobs = activeProductionFiJobs
            let presentationBuffers = activePresentationCommandBuffers
            let pacingWorkActive = productionPacingWork != nil
            let freeSlots = slots.reduce(into: 0) { count, slot in
                if slot.state == .free && slot.ownerTicket == nil { count += 1 }
            }
            state.unlock()
            if recordBackpressureDrop {
                MetallumFrameInterpolationTelemetry.shared.recordBackpressureDrop()
                MetallumFrameInterpolationTelemetry.shared.recordBoundedDiagnostic(
                    "unmanaged-presentation-busy",
                    message: "[metallum] FI_UNMANAGED_REAL_BLOCKED cause=active_fi_work production_tickets=\(productionTickets) tickets=\(totalTickets) slots_free=\(freeSlots) fi_jobs=\(activeFiJobs) presentation_buffers=\(presentationBuffers) pacing_work=\(pacingWorkActive)"
                )
            }
            return false
        }
        productionNeedsReprime = true
        productionInterpolatorNeedsReset = true
        resetProductionCadenceLocked()
        state.unlock()
        return true
    }
}
