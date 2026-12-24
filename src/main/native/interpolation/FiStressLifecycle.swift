import Foundation
import Metal
import MetalFX
import QuartzCore

extension MetallumFrameInterpolationCoordinator {
    /**
     * Deterministic producer-signal regression: an unsignaled producer must
     * release its ring slot without involving an on-glass callback.
     */
    func nativeProducerWatchdogStressForTests() -> Bool {
        state.lock()
        guard !shuttingDown,
              let queue = presentationQueue,
              let commandBuffer = queue.makeCommandBuffer(),
              let slot = slots.prefix(Self.ringSize).firstIndex(where: { $0.state == .free }),
              nextTicket != 0 else {
            state.unlock()
            return false
        }
        let ticket = nextTicket
        nextTicket &+= 1
        slots[slot].state = .realFrameReserved
        pendingRealFrames += 1
        let pending = Ticket(slot: slot, commandBuffer: commandBuffer)
        pending.producerFailureWatchdogDeadline = MetallumMonotonicClock.nowNanoseconds() - 1
        tickets[ticket] = pending
        state.unlock()

        expirePresentationWatchdogs()

        state.lock()
        defer { state.unlock() }
        return tickets[ticket] == nil
            && slots.indices.contains(slot)
            && slots[slot].state == .free
            && pendingRealFrames == 0
    }

    /**
     * Deterministic production-fence regression.  It proves that R_N can
     * detach admission at commit, N+1 immediately reserves the old physical
     * slot with the exact fence wait, and a stale R_N completion cannot free
     * or otherwise mutate N+1's newer epoch.
     */
    func nativeSlotReuseFenceStressForTests() -> Bool {
        state.lock()
        guard !shuttingDown,
              tickets.isEmpty,
              slots.count == Self.ringSize + 1,
              let queue = presentationQueue,
              let oldCommandBuffer = queue.makeCommandBuffer(),
              let newCommandBuffer = queue.makeCommandBuffer(),
              nextTicket != 0 else {
            state.unlock()
            return false
        }
        let priorSlots = slots
        let priorTickets = tickets
        let priorPendingRealFrames = pendingRealFrames
        let priorNextTicket = nextTicket
        let priorHistory = productionHistorySlot
        defer {
            slots = priorSlots
            tickets = priorTickets
            pendingRealFrames = priorPendingRealFrames
            nextTicket = priorNextTicket
            productionHistorySlot = priorHistory
            state.unlock()
        }

        let oldTicketID = nextTicket
        nextTicket &+= 1
        let oldEpoch: UInt64 = max(slots[0].ownershipEpoch &+ 1, 1)
        let oldSignal: UInt64 = max(slots[0].nextFenceSignalValue, 1)
        slots[0].ownershipEpoch = oldEpoch
        slots[0].nextFenceSignalValue = oldSignal &+ 1
        slots[0].reusableFenceValue = max(oldSignal &- 1, 0)
        slots[0].state = .realFrameReserved
        slots[0].ownerTicket = oldTicketID
        pendingRealFrames += 1
        let old = Ticket(
            slot: 0,
            commandBuffer: oldCommandBuffer,
            slotEpoch: oldEpoch,
            reuseFence: slots[0].reuseFence,
            realPresentationFenceValue: oldSignal,
            isProductionTicket: true
        )
        old.realPresentationFencePublished = true
        tickets[oldTicketID] = old
        // This mirrors markProductionRealSubmitted after the signal encoder
        // was committed, without requiring a drawable in the native harness.
        slots[0].reusableFenceValue = oldSignal
        detachProductionAdmissionAfterRealCommitLocked(old, ticket: oldTicketID)
        guard old.admissionDetached,
              slots[0].state == .free,
              slots[0].ownerTicket == nil,
              productionAdmissionCountLocked() == 0 else {
            return false
        }

        let newTicketID = nextTicket
        nextTicket &+= 1
        guard let newReservation = reserveProductionSlotLocked(0, ticket: newTicketID),
              newReservation.waitValue == oldSignal,
              newReservation.epoch != oldEpoch else {
            return false
        }
        let newer = Ticket(
            slot: 0,
            commandBuffer: newCommandBuffer,
            slotEpoch: newReservation.epoch,
            reuseFence: newReservation.fence,
            reuseFenceWaitValue: newReservation.waitValue,
            realPresentationFenceValue: newReservation.signalValue,
            isProductionTicket: true
        )
        tickets[newTicketID] = newer
        guard productionAdmissionCountLocked() == 1,
              slots[0].state == .realFrameReserved,
              slots[0].ownerTicket == newTicketID else {
            return false
        }

        // An old CB completion retires only old accounting.  It cannot free
        // the same index now owned by the newer epoch.
        retireProductionTicketReservationLocked(old, ticket: oldTicketID)
        return pendingRealFrames == priorPendingRealFrames + 1
            && slots[0].state == .realFrameReserved
            && slots[0].ownerTicket == newTicketID
            && slots[0].ownershipEpoch == newReservation.epoch
    }

    /** A scheduled real-frame gate must be signaled and retired without GPU polling. */
    func nativeProductionMidpointGateStressForTests() -> Bool {
        let testTicket: UInt64 = 0
        state.lock()
        guard activePresentationTicket == nil, productionMidpointSignal == nil else {
            state.unlock()
            return false
        }
        activePresentationTicket = testTicket
        state.unlock()
        defer {
            state.lock()
            if activePresentationTicket == testTicket {
                activePresentationTicket = nil
            }
            state.unlock()
        }
        let deadline = MetallumMonotonicClock.nowNanoseconds() + 2_000_000
        guard let gate = scheduleProductionMidpoint(
            ticket: testTicket,
            deadlineNanoseconds: deadline
        ) else {
            return false
        }
        state.lock()
        let timeout = Date(timeIntervalSinceNow: 1.0)
        while productionMidpointSignal != nil && gate.event.signaledValue < gate.eventValue {
            if !state.wait(until: timeout) {
                state.unlock()
                return false
            }
        }
        let passed = productionMidpointSignal == nil
            && gate.event.signaledValue >= gate.eventValue
        state.unlock()
        return passed
    }

    /** Deterministic lease/FIFO regression for the synchronous publish path. */
    func nativeCommitFrontierStressForTests() -> Bool {
        state.lock()
        guard slots.count == Self.ringSize + 1, fiReaderLeases.count == Self.ringSize + 1,
              Self.maximumProductionTickets == 2,
              tickets.isEmpty, activeProductionFiJobs == 0 else {
            state.unlock()
            return false
        }
        let priorStates = slots.map(\.state)
        let priorLeases = fiReaderLeases
        let priorHistory = productionHistorySlot
        let priorActiveJobs = activeProductionFiJobs
        let priorInterpolatorReset = productionInterpolatorNeedsReset
        let priorEpoch = resetEpoch
        defer {
            for index in slots.indices { slots[index].state = priorStates[index] }
            fiReaderLeases = priorLeases
            productionHistorySlot = priorHistory
            activeProductionFiJobs = priorActiveJobs
            productionInterpolatorNeedsReset = priorInterpolatorReset
            resetEpoch = priorEpoch
            state.unlock()
        }

        // An abandoned ticket may have released its real slot while its FI CB
        // still owns an orphaned reader.  Drain/release must wait for it.
        activeProductionFiJobs = 1
        guard hasOutstandingPresentationWorkLocked() else { return false }
        activeProductionFiJobs = 0
        guard !hasOutstandingPresentationWorkLocked() else { return false }

        // A synchronous publish consumes exactly one reset bit; a stale
        // callback from an older epoch cannot consume a newer reset request.
        productionInterpolatorNeedsReset = true
        let firstPublishEpoch = resetEpoch
        guard productionInterpolatorNeedsReset else { return false }
        productionInterpolatorNeedsReset = false
        guard !productionInterpolatorNeedsReset else { return false }
        resetEpoch &+= 1
        productionInterpolatorNeedsReset = true
        guard firstPublishEpoch != resetEpoch, productionInterpolatorNeedsReset else { return false }

        // N-1 stays leased while FI(N) reads it; N remains leased while
        // FI(N+1) reads it.  Both become reusable only after their reader.
        slots[0].state = .history
        slots[1].state = .history
        slots[2].state = .realFrameReserved
        productionHistorySlot = 2
        fiReaderLeases = [1, 1, 0]
        releaseHistoryLeaseIfPossibleLocked(0)
        releaseHistoryLeaseIfPossibleLocked(1)
        guard slots[0].state == .history, slots[1].state == .history else { return false }
        fiReaderLeases[0] = 0
        releaseHistoryLeaseIfPossibleLocked(0)
        guard slots[0].state == .free, slots[1].state == .history else { return false }
        fiReaderLeases[1] = 0
        releaseHistoryLeaseIfPossibleLocked(1)
        return slots[1].state == .free && slots[2].state == .realFrameReserved
    }

    /** Immediate completion is deferred until post-commit fence publication, exactly once. */
    func nativeRealCommitCompletionRaceStressForTests() -> Bool {
        state.lock()
        guard tickets.isEmpty,
              activePresentationCommandBuffers == 0,
              let queue = presentationQueue,
              let commandBuffer = queue.makeCommandBuffer(),
              nextTicket != 0 else {
            state.unlock()
            return false
        }
        let ticket = nextTicket
        let pending = Ticket(slot: 0, commandBuffer: commandBuffer)
        pending.realPresentationCommitInProgress = true
        tickets[ticket] = pending
        activePresentationCommandBuffers = 1
        state.unlock()

        completeProductionRealPresentationCommandBuffer(ticket, succeeded: true)

        state.lock()
        guard activePresentationCommandBuffers == 0,
              pending.deferredRealPresentationCompletionSucceeded == true,
              !pending.realPresentationCompletionFinalized else {
            tickets.removeValue(forKey: ticket)
            state.unlock()
            return false
        }
        pending.realPresentationCommitInProgress = false
        pending.realPresentationFencePublished = true
        pending.deferredRealPresentationCompletionSucceeded = nil
        let claimed = claimProductionRealPresentationCompletionLocked(
            pending,
            ticket: ticket,
            succeeded: true
        )
        let duplicate = claimProductionRealPresentationCompletionLocked(
            pending,
            ticket: ticket,
            succeeded: true
        )
        tickets.removeValue(forKey: ticket)
        state.unlock()
        return claimed?.succeeded == true
            && claimed?.abandoned == false
            && duplicate == nil
            && pending.realPresentationCompleted
    }

    /** Event-before-FI-completion must transfer the job to orphaned leases. */
    func nativeOrphanFiCompletionStressForTests() -> Bool {
        state.lock()
        guard tickets.isEmpty, orphanedFiJobs.isEmpty, activeProductionFiJobs == 0,
              let queue = presentationQueue,
              let commandBuffer = queue.makeCommandBuffer(),
              nextTicket != 0 else {
            state.unlock()
            return false
        }
        let priorStates = slots.map(\.state)
        let priorLeases = fiReaderLeases
        let priorHistory = productionHistorySlot
        let priorPendingRealFrames = pendingRealFrames
        let priorNextTicket = nextTicket
        let ticket = nextTicket
        nextTicket &+= 1
        slots[0].state = .history
        slots[1].state = .realFrameReserved
        fiReaderLeases = [1, 1, 0]
        let pending = Ticket(slot: 1, commandBuffer: commandBuffer)
        pending.fiEnqueued = true
        pending.fiPredecessorSlot = 0
        tickets[ticket] = pending
        activeProductionFiJobs = 1
        pendingRealFrames = 1
        state.unlock()

        finishProductionTicket(ticket, realPresented: true)
        completeProductionFiJob(ticket)

        state.lock()
        let passed = tickets[ticket] == nil
            && orphanedFiJobs[ticket] == nil
            && activeProductionFiJobs == 0
            && fiReaderLeases == [0, 0, 0]
            && slots[0].state == .free
            && slots[1].state == .free
        for index in slots.indices { slots[index].state = priorStates[index] }
        fiReaderLeases = priorLeases
        productionHistorySlot = priorHistory
        pendingRealFrames = priorPendingRealFrames
        nextTicket = priorNextTicket
        state.unlock()
        return passed
    }
}

extension MetallumFrameInterpolationCoordinator {
    /** Saturated FI history still leaves an ordered, fenced presentation for R. */
    func nativeOverflowRealPresentationStressForTests() -> Bool {
        state.lock()
        defer { state.unlock() }
        guard tickets.isEmpty, let queue = presentationQueue,
              let command = queue.makeCommandBuffer(),
              let slot = productionOverflowSlotLocked() else { return false }

        let priorSlots = slots
        let priorLeases = fiReaderLeases
        let priorCount = pendingRealFrames
        defer {
            slots = priorSlots
            fiReaderLeases = priorLeases
            tickets.removeAll()
            pendingRealFrames = priorCount
        }
        for index in 0..<Self.ringSize {
            slots[index].state = .history
            fiReaderLeases[index] = index == 0 ? 2 : 1
        }
        guard productionHistoryAdmissionSlotLocked() == nil,
              slot == Self.realOnlySlotIndex,
              slots[slot].generatedColor == nil,
              let reservation = reserveProductionSlotLocked(slot, ticket: 7) else { return false }
        let pending = Ticket(
            slot: slot, commandBuffer: command, slotEpoch: reservation.epoch,
            reuseFence: reservation.fence, reuseFenceWaitValue: reservation.waitValue,
            realPresentationFenceValue: reservation.signalValue, isProductionTicket: true
        )
        tickets[7] = pending
        guard productionOverflowSlotLocked() == nil,
              !Self.shouldSelectUnscheduledPresentationTicket(
                ticket: 7, scheduled: false, currentOldest: 6
              ) else { return false }
        pending.realPresentationFencePublished = true
        slots[slot].reusableFenceValue = reservation.signalValue
        detachProductionAdmissionAfterRealCommitLocked(pending, ticket: 7)
        guard productionOverflowSlotLocked() == slot,
              let next = reserveProductionSlotLocked(slot, ticket: 8),
              next.waitValue == reservation.signalValue,
              next.epoch != reservation.epoch else { return false }
        retireProductionTicketReservationLocked(pending, ticket: 7)
        return slots[slot].ownerTicket == 8 && slots[slot].state == .realFrameReserved
    }

    /** Regression that unmanaged fallback declines immediately while FI owns a pair. */
    func nativeUnmanagedPresentationAdmissionStressForTests() -> Bool {
        state.lock()
        guard tickets.isEmpty, activeProductionFiJobs == 0,
              productionPacingWork == nil, activePresentationCommandBuffers == 0 else {
            state.unlock()
            return false
        }
        activePresentationCommandBuffers = 1
        state.unlock()
        let declinedWhileBusy = !canPresentUnmanagedFrame(recordBackpressureDrop: false)
        state.lock()
        activePresentationCommandBuffers = 0
        state.unlock()
        let admittedAfterDrain = canPresentUnmanagedFrame()
        return declinedWhileBusy && admittedAfterDrain
    }
}
