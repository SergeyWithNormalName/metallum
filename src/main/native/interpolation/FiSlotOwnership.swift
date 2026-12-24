import Foundation
import Metal
import MetalFX
import QuartzCore

extension MetallumFrameInterpolationCoordinator {
    func resetInterpolationHistoryLocked() {
        historyState = .primingFirst
        previousEncodedSlot = nil
        primedPreviousSlot = nil
        let retiredHistorySlot = productionHistorySlot
        productionHistorySlot = nil
        productionLastEncodedSource = nil
        if let retiredHistorySlot {
            releaseHistoryLeaseIfPossibleLocked(retiredHistorySlot)
        }
        productionInterpolatorNeedsReset = true
    }

    /** Clears the source timing chain; callers decide whether accepted plans survive. */
    func resetProductionCadenceLocked(preservingAcceptedPlans: Bool = false) {
        productionTimingGapPending = false
        productionBackpressureGapPending = false
        productionOnGlassHealth.invalidateFixedPanelProof()
        productionOnGlassHealth.observeIntentionalCadenceWait(nil)
        guard lastAcceptedProductionSource != nil else { return }
        lastAcceptedProductionSource = nil
        MetallumExtendedProMotionSchedulerRegistry.shared.scheduler(for: layer)
            .resetFrameInterpolationCadence(
                preservingAcceptedPlans: preservingAcceptedPlans
            )
    }

    /** A source remains resident while a later FI job samples it. */
    func releaseHistoryLeaseIfPossibleLocked(_ index: Int) {
        guard slots.indices.contains(index),
              slots[index].state == .history,
              slots[index].ownerTicket == nil,
              productionHistorySlot != index,
              fiReaderLeases.indices.contains(index),
              fiReaderLeases[index] == 0 else {
            return
        }
        slots[index].state = .free
    }

    /** Only a current reservation may change a slot's logical ownership. */
    func slotIsOwnedByTicketLocked(_ index: Int, ticket: UInt64, epoch: UInt64) -> Bool {
        slots.indices.contains(index)
            && epoch != 0
            && slots[index].ownerTicket == ticket
            && slots[index].ownershipEpoch == epoch
    }

    /** Bounded admission counts live source ownership, not retired callbacks. */
    func productionAdmissionCountLocked() -> Int {
        var count = 0
        for pending in tickets.values {
            if pending.isProductionTicket && !pending.admissionDetached && !pending.abandoned {
                count += 1
            }
        }
        return count
    }

    func productionHistoryAdmissionSlotLocked() -> Int? {
        guard productionAdmissionCountLocked() < Self.maximumProductionTickets else { return nil }
        return slots.indices.prefix(Self.ringSize).first {
            slots[$0].state == .free && slots[$0].ownerTicket == nil
        }
    }

    func productionOverflowSlotLocked() -> Int? {
        let slot = Self.realOnlySlotIndex
        guard slots.indices.contains(slot), slots[slot].state == .free, slots[slot].ownerTicket == nil
        else { return nil }
        return slot
    }

    func updateProductionAdmissionPhaseLocked(
        _ ticket: UInt64,
        _ phase: ProductionAdmissionPhase
    ) {
        guard Self.productionAdmissionPhaseDiagnosticsEnabled || Self.presentationTraceEnabled,
              let pending = tickets[ticket] else { return }
        let now = MetallumMonotonicClock.nowNanoseconds()
        if pending.admissionStartedAtNanoseconds == 0 {
            pending.admissionStartedAtNanoseconds = now
        }
        pending.admissionPhase = phase
        pending.admissionPhaseStartedAtNanoseconds = now
        if Self.presentationTraceEnabled {
            switch phase {
            case .producerReady:
                pending.presentationTrace.producerReadyNs = pending.producerReadyTimestampNanoseconds
            case .scheduled: pending.presentationTrace.scheduledNs = now
            case .generatedCommit: pending.presentationTrace.generatedCommitPendingNs = now
            case .waitingDrawable where !pending.presentationTrace.memberGenerated:
                pending.presentationTrace.realDrawablePendingNs = now
            case .encodingPresentation where !pending.presentationTrace.memberGenerated:
                pending.presentationTrace.realEncodeStartedNs = now
            case .realCommit: pending.presentationTrace.realCommitPendingNs = now
            default: break
            }
        }
    }

    /** Capture under state, emit after unlock. Never retains a ticket or Metal resource. */
    func presentationTraceReceiptLocked(
        event: String,
        cause: String,
        rejectedFrame: UInt64 = 0,
        rejectedSubmit: UInt64 = 0,
        ticketID: UInt64? = nil
    ) -> PresentationTraceReceipt? {
        guard Self.presentationTraceEnabled else { return nil }
        let now = MetallumMonotonicClock.nowNanoseconds()
        if presentationTraceWindowStartNs == 0
                || now &- presentationTraceWindowStartNs >= 1_000_000_000 {
            presentationTraceWindowStartNs = now
            presentationTraceWindowCount = 0
        }
        let limited = presentationTraceReceiptCount >= 128 || presentationTraceWindowCount >= 16
        if limited {
            guard !presentationTraceLimitReported else { return nil }
            presentationTraceLimitReported = true
        } else {
            presentationTraceReceiptCount += 1
            presentationTraceWindowCount += 1
        }
        var selectedID = ticketID
        if selectedID == nil {
            for (id, pending) in tickets where pending.isProductionTicket
                    && !pending.admissionDetached && !pending.abandoned {
                if let currentID = selectedID {
                    if id < currentID { selectedID = id }
                } else {
                    selectedID = id
                }
            }
        }
        let id = selectedID ?? 0
        let pending = tickets[id]
        if !limited && event == "reject" { pending?.presentationTraceRejectionObserved = true }
        let frame = pending?.production?.frame
        return PresentationTraceReceipt(
            event: limited ? "limit" : event, cause: cause,
            contextNs: presentationTraceContextNs, receiptIndex: presentationTraceReceiptCount,
            windowStartNs: presentationTraceWindowStartNs, nowNs: now,
            rejectedFrame: rejectedFrame, rejectedSubmit: rejectedSubmit,
            ticket: id, frame: frame?.frameId ?? 0, submit: frame?.submitIndex ?? 0,
            generation: frame?.rendererGenerationId ?? 0,
            productionEpoch: pending?.productionEpoch ?? 0, slot: pending?.slot ?? -1,
            slotEpoch: pending?.slotEpoch ?? 0, phase: pending?.admissionPhase ?? .admitted,
            phaseStartedNs: pending?.admissionPhaseStartedAtNanoseconds ?? 0,
            trace: pending?.presentationTrace ?? PresentationTrace(),
            admissionCount: productionAdmissionCountLocked(), realRetries: pending?.mandatoryRealRetries ?? 0,
            generatedSubmitIntent: pending?.generatedPresentationSubmitted ?? false,
            realCommitInProgress: pending?.realPresentationCommitInProgress ?? false,
            realSubmitted: pending?.realPresentationSubmitted ?? false,
            gateValue: pending?.realPresentGateValue ?? 0, gateSignaledValue: realPresentGate?.signaledValue ?? 0,
            fenceValue: pending?.realPresentationFenceValue ?? 0,
            fencePublished: pending?.realPresentationFencePublished ?? false
        )
    }

    func emitPresentationTrace(_ receipt: PresentationTraceReceipt?) {
        guard let receipt else { return }
        // A bounded value snapshot crosses to a CPU logging queue. Neither
        // Metal resources nor the presentation worker are retained by it.
        Self.presentationTraceLogQueue.async {
            Self.logPresentationTrace(receipt)
        }
    }

    private static func logPresentationTrace(_ r: PresentationTraceReceipt) {
        if r.event == "limit" {
            NSLog("[metallum] FI_PRESENT_TRACE_LIMIT context_ns=\(r.contextNs) total_limit=128 rate_limit=16_per_second now_ns=\(r.nowNs)")
            return
        }
        let t = r.trace
        NSLog("[metallum] FI_PRESENT_TRACE event=\(r.event) cause=\(r.cause) context_ns=\(r.contextNs) receipt=\(r.receiptIndex) rate_window_ns=\(r.windowStartNs) now_ns=\(r.nowNs) rejected_frame=\(r.rejectedFrame) rejected_submit=\(r.rejectedSubmit) ticket=\(r.ticket) frame=\(r.frame) submit=\(r.submit) generation=\(r.generation) production_epoch=\(r.productionEpoch) slot=\(r.slot) slot_epoch=\(r.slotEpoch) phase=\(r.phase.label) phase_started_ns=\(r.phaseStartedNs) member=\(t.memberGenerated ? "generated" : "real") producer_ready_ns=\(t.producerReadyNs) scheduled_ns=\(t.scheduledNs) worker_started_ns=\(t.workerStartedNs) worker_state_acquired_ns=\(t.workerStateAcquiredNs) g_ready_ns=\(t.interpolationReadyNs) g_deadline_ns=\(t.generatedDeadlineNs) g_drawable_enter_ns=\(t.generatedDrawableEnterNs) g_drawable_return_ns=\(t.generatedDrawableReturnNs) g_commit_pending_ns=\(t.generatedCommitPendingNs) g_commit_enter_ns=\(t.generatedCommitEnterNs) g_commit_return_ns=\(t.generatedCommitReturnNs) midpoint_deadline_ns=\(t.midpointDeadlineNs) r_drawable_pending_ns=\(t.realDrawablePendingNs) r_drawable_enter_ns=\(t.realDrawableEnterNs) r_drawable_return_ns=\(t.realDrawableReturnNs) r_encode_enter_ns=\(t.realEncodeStartedNs) r_commit_pending_ns=\(t.realCommitPendingNs) r_commit_enter_ns=\(t.realCommitEnterNs) r_commit_return_ns=\(t.realCommitReturnNs) r_fence_published_ns=\(t.realFencePublishedNs) production_tickets=\(r.admissionCount) real_retries=\(r.realRetries) g_submit_intent=\(r.generatedSubmitIntent) r_commit_in_progress=\(r.realCommitInProgress) r_submitted=\(r.realSubmitted) gate_value=\(r.gateValue) gate_signaled_value=\(r.gateSignaledValue) fence_value=\(r.fenceValue) fence_published=\(r.fencePublished)")
    }

    /**
     * Claims a free physical slot for a production source and snapshots the
     * previous real reader's fence value.  The producer encodes that wait
     * before writing the slot, while this ticket's distinct signal is encoded
     * by its mandatory real presentation.
     */
    func reserveProductionSlotLocked(
        _ index: Int,
        ticket: UInt64
    ) -> (epoch: UInt64, fence: MTLSharedEvent, waitValue: UInt64, signalValue: UInt64)? {
        guard slots.indices.contains(index),
              slots[index].state == .free,
              slots[index].ownerTicket == nil,
              slots[index].nextFenceSignalValue != 0 else {
            return nil
        }
        slots[index].ownershipEpoch &+= 1
        guard slots[index].ownershipEpoch != 0 else { return nil }
        let epoch = slots[index].ownershipEpoch
        let waitValue = slots[index].reusableFenceValue
        let signalValue = slots[index].nextFenceSignalValue
        slots[index].nextFenceSignalValue &+= 1
        guard slots[index].nextFenceSignalValue != 0 else { return nil }
        slots[index].state = .realFrameReserved
        slots[index].ownerTicket = ticket
        pendingRealFrames += 1
        return (epoch, slots[index].reuseFence, waitValue, signalValue)
    }

    /**
     * R has committed with its per-slot fence in the command stream.  The
     * ticket remains retained, but it must no longer block admission.  Its
     * slot becomes history/free based solely on active FI readers and the
     * current exact predecessor.
     */
    func detachProductionAdmissionAfterRealCommitLocked(
        _ pending: Ticket,
        ticket: UInt64
    ) {
        guard pending.isProductionTicket,
              pending.realPresentationFencePublished,
              !pending.admissionDetached else {
            return
        }
        pending.admissionDetached = true
        guard slotIsOwnedByTicketLocked(pending.slot, ticket: ticket, epoch: pending.slotEpoch) else {
            // A late path can retire its bookkeeping, but never take ownership
            // back from a newer epoch.
            state.broadcast()
            return
        }
        slots[pending.slot].ownerTicket = nil
        if productionHistorySlot == pending.slot
            || (fiReaderLeases.indices.contains(pending.slot) && fiReaderLeases[pending.slot] > 0) {
            slots[pending.slot].state = .history
        } else {
            slots[pending.slot].state = .free
        }
        state.broadcast()
    }

    /** Completion failure proves GPU execution has stopped, so this exact
     * pre-present fence can be CPU-signaled to release a waiting future writer. */
    func signalFailedRealPresentationFenceLocked(_ pending: Ticket, ticket: UInt64) {
        guard pending.isProductionTicket,
              pending.realPresentationFencePublished,
              !pending.realPresentationFenceCpuSignaled,
              pending.realPresentationFenceValue != 0,
              let fence = pending.reuseFence else {
            return
        }
        // A later reservation may already have claimed the physical slot. The
        // old value remains strictly lower than that reservation's signal and
        // is therefore the only safe value this stale completion can release.
        fence.signaledValue = max(fence.signaledValue, pending.realPresentationFenceValue)
        pending.realPresentationFenceCpuSignaled = true
    }

    /** Retires one ticket's accounting without allowing a stale epoch to free
     * a newer physical reservation. */
    func retireProductionTicketReservationLocked(_ pending: Ticket, ticket: UInt64) {
        guard pendingRealFrames > 0 else {
            assertionFailure("FI production pending-real accounting underflow")
            return
        }
        defer {
            pendingRealFrames -= 1
            state.broadcast()
        }
        guard !pending.admissionDetached,
              slotIsOwnedByTicketLocked(pending.slot, ticket: ticket, epoch: pending.slotEpoch) else {
            return
        }
        slots[pending.slot].ownerTicket = nil
        if productionHistorySlot == pending.slot
            || (fiReaderLeases.indices.contains(pending.slot) && fiReaderLeases[pending.slot] > 0) {
            slots[pending.slot].state = .history
        } else {
            slots[pending.slot].state = .free
        }
    }

    /**
     * A failed committed real CB can retry only if no newer producer has
     * claimed this exact epoch.  Re-attach the old ticket and allocate a new
     * fence value for the retry; otherwise fail-open rather than replaying
     * data that a newer source may overwrite.
     */
    func reacquireProductionSlotForMandatoryRealRetryLocked(
        _ pending: Ticket,
        ticket: UInt64
    ) -> Bool {
        guard pending.isProductionTicket,
              pending.admissionDetached,
              slots.indices.contains(pending.slot),
              slots[pending.slot].ownerTicket == nil,
              slots[pending.slot].ownershipEpoch == pending.slotEpoch,
              slots[pending.slot].nextFenceSignalValue != 0 else {
            return false
        }
        // A history state is safe for the same ticket to retry; it already
        // prevents a new producer from selecting the slot.  A free state is
        // temporarily re-reserved so no producer can race this retry.
        if slots[pending.slot].state == .free {
            slots[pending.slot].state = .realFrameReserved
        } else if slots[pending.slot].state != .history {
            return false
        }
        slots[pending.slot].ownerTicket = ticket
        pending.admissionDetached = false
        pending.realPresentationFenceValue = slots[pending.slot].nextFenceSignalValue
        slots[pending.slot].nextFenceSignalValue &+= 1
        guard slots[pending.slot].nextFenceSignalValue != 0 else { return false }
        pending.realPresentationFencePublished = false
        pending.realPresentationFenceCpuSignaled = false
        pending.realPresentationCompleted = false
        pending.realPresentationCommitInProgress = false
        pending.deferredRealPresentationCompletionSucceeded = nil
        pending.realPresentationCompletionFinalized = false
        pending.realPresentationPublicationFailed = false
        return true
    }

    /**
     * Reserves a reusable real-color slot.  This is intentionally internal to
     * the stage-4 synthetic test: production frames still use the old single
     * present path until a committed ticket can own this reservation.
     */
    func reserveRealFrameSlot() -> Int? {
        state.lock()
        defer { state.unlock() }
        guard acceptingFrames, !shuttingDown else {
            return nil
        }
        guard let index = slots.prefix(Self.ringSize).firstIndex(where: { $0.state == .free }) else {
            return nil
        }
        slots[index].state = .realFrameReserved
        pendingRealFrames += 1
        return index
    }

    /** Completes a synthetic real-only frame without performing a presentation. */
    func completeRealFrameSlot(_ index: Int) -> LifecycleStatus {
        state.lock()
        defer { state.unlock() }
        guard !shuttingDown else { return .released }
        guard slots.indices.contains(index), slots[index].state == .realFrameReserved else {
            return .invalidContext
        }
        slots[index].state = .free
        pendingRealFrames -= 1
        state.broadcast()
        return .ready
    }
}
