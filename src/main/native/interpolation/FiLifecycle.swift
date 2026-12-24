import Foundation
import Metal
import MetalFX
import QuartzCore

extension MetallumFrameInterpolationCoordinator {
    func cancel(ticket: UInt64) -> TicketStatus {
        state.lock()
        guard let pending = tickets[ticket], pending.state == .prepared else {
            state.unlock()
            return .staleTicket
        }
        guard pending.commandBuffer.status == .notEnqueued else {
            state.unlock()
            return .staleTicket
        }
        tickets.removeValue(forKey: ticket)
        if pending.production != nil {
            retireProductionTicketReservationLocked(pending, ticket: ticket)
        } else {
            releaseSlotLocked(pending.slot)
        }
        state.unlock()
        return .prepared
    }

    func reset(after timeoutNanoseconds: UInt64) -> LifecycleStatus {
        let drainStatus = drain(timeoutNanoseconds: timeoutNanoseconds)
        guard drainStatus == .ready || drainStatus == .suspendedZeroSize else {
            return drainStatus
        }
        state.lock()
        defer { state.unlock() }
        guard !shuttingDown else { return .released }
        // Reset invalidates only coordinator-owned history/resources.  The
        // next admitted ticket or normal real-only fallback owns presentation.
        resetEpoch &+= 1
        resetInterpolationHistoryLocked()
        resetProductionCadenceLocked()
        acceptingFrames = key.isDrawableSized
        return key.isDrawableSized ? .ready : .suspendedZeroSize
    }

    func drain(timeoutNanoseconds: UInt64) -> LifecycleStatus {
        state.lock()
        guard !shuttingDown else {
            state.unlock()
            return .released
        }
        let wasAcceptingFrames = acceptingFrames
        let epochBeforeDrain = resetEpoch
        acceptingFrames = false
        guard hasOutstandingPresentationWorkLocked() else {
            state.unlock()
            return key.isDrawableSized ? .ready : .suspendedZeroSize
        }

        let timeoutSeconds = Double(timeoutNanoseconds) / 1_000_000_000.0
        let deadline = Date(timeIntervalSinceNow: max(timeoutSeconds, 0.0))
        while hasOutstandingPresentationWorkLocked() {
            if timeoutNanoseconds == 0 || !state.wait(until: deadline) {
                if !hasOutstandingPresentationWorkLocked() { break }
                // A timed-out lifecycle operation leaves the current owner
                // usable unless the layer was invalidated during the wait.
                if !shuttingDown && resetEpoch == epochBeforeDrain {
                    acceptingFrames = wasAcceptingFrames
                }
                state.unlock()
                return .drainTimedOut
            }
        }
        state.unlock()
        return key.isDrawableSized ? .ready : .suspendedZeroSize
    }

    /** Includes orphaned FI readers whose ticket was fail-open-abandoned. */
    func hasOutstandingPresentationWorkLocked() -> Bool {
        pendingRealFrames > 0
            || pendingPacingWorks > 0
            || productionPacingWork != nil
            || productionMidpointSignal != nil
            || activeProductionFiJobs > 0
            || activePresentationCommandBuffers > 0
    }

    func release(after timeoutNanoseconds: UInt64) -> LifecycleStatus {
        state.lock()
        let resumingShutdown = shuttingDown
        state.unlock()

        if !resumingShutdown {
            let drainStatus = drain(timeoutNanoseconds: timeoutNanoseconds)
            guard drainStatus == .ready || drainStatus == .suspendedZeroSize else {
                return drainStatus
            }

            state.lock()
            shuttingDown = true
            acceptingFrames = false
            state.unlock()
        }

        // Both signals are idempotent and make a timed-out release resumable:
        // a later call retries only workers whose stop semaphore has not yet
        // been consumed.
        schedulerWake.signal()
        productionPacingWake.signal()

        state.lock()
        let needsSchedulerJoin = !schedulerExited
        let needsPacingJoin = !productionPacingExited
        state.unlock()
        let schedulerJoined = !needsSchedulerJoin
            || schedulerStopped.wait(timeout: .now() + .seconds(2)) == .success
        let pacingJoined = !needsPacingJoin
            || productionPacingStopped.wait(timeout: .now() + .seconds(2)) == .success

        state.lock()
        if schedulerJoined { schedulerExited = true }
        if pacingJoined { productionPacingExited = true }
        let workersExited = schedulerExited && productionPacingExited
        guard workersExited else {
            state.unlock()
            // Do not retire native resources while their owner thread could
            // still observe them.  A later release may retry the bounded join.
            return .drainTimedOut
        }

        slots.removeAll(keepingCapacity: false)
        textureAllocationCount = 0
        completionEvent = nil
        renderReadyEvent = nil
        interpolationReadyEvent = nil
        realPresentGate = nil
        presentationQueue = nil
        renderQueue = nil
        let restoredMaximumDrawableCount = priorMaximumDrawableCount
        let restoredFramebufferOnly = priorFramebufferOnly
        self.priorFramebufferOnly = nil
        state.unlock()

        // CAMetalLayer setters can synchronously flush CoreAnimation callbacks.
        // Release the coordinator lock first: a presented callback can need the
        // same lock while CoreAnimation is flushing the layer.
        layer.maximumDrawableCount = restoredMaximumDrawableCount
        if let restoredFramebufferOnly {
            layer.framebufferOnly = restoredFramebufferOnly
        }
        MetallumFrameInterpolationPresentationRegistry.shared.remove(self, layer: layer)
        return .ready
    }

    func markTicketCompleted(_ ticket: UInt64, commandBuffer: MTLCommandBuffer) {
        let succeeded = commandBuffer.status == .completed && commandBuffer.error == nil
        state.lock()
        guard let pending = tickets[ticket] else {
            state.unlock()
            return
        }
        pending.commandBufferCompleted = true
        guard pending.state == .published else {
            if !succeeded, pending.production != nil {
                pending.producerFailureWatchdogDeadline = MetallumMonotonicClock
                    .nowNanoseconds() &+ Self.producerSignalWatchdogMaximumNanoseconds
            }
            state.unlock()
            return
        }
        if pending.production != nil {
            if !succeeded {
                if pending.producerOutputSignaled {
                    // The producer event sits after all textures consumed by
                    // FI. A later CB error cannot reclaim those in-flight
                    // resources; retain them and let normal presentation
                    // completion own their lifetime.
                    state.unlock()
                    return
                }
                pending.producerFailureWatchdogDeadline = MetallumMonotonicClock
                    .nowNanoseconds() &+ Self.producerSignalWatchdogMaximumNanoseconds
                state.unlock()
                // Wait briefly for a signal that may have reached the GPU
                // before the completion callback. If it never arrives, the
                // existing worker watchdog abandons without an unsignaled wait.
                schedulerWake.signal()
                return
            }
            state.unlock()
            return
        }
        tickets.removeValue(forKey: ticket)
        releaseSlotLocked(pending.slot)
        state.unlock()
    }

    func producerOutputSignaled(ticket: UInt64, eventValue: UInt64) {
        let producerReadyTimestampNanoseconds = MetallumMonotonicClock.nowNanoseconds()
        state.lock()
        guard let pending = tickets[ticket],
              pending.production != nil,
              pending.state == .published,
              pending.renderReadyEventValue == eventValue,
              !pending.producerOutputSignaled,
              !pending.producerFailed else {
            state.unlock()
            return
        }
        pending.producerReadyTimestampNanoseconds = producerReadyTimestampNanoseconds
        pending.producerOutputSignaled = true
        pending.producerFailureWatchdogDeadline = nil
        updateProductionAdmissionPhaseLocked(ticket, .producerReady)
        state.unlock()
        tryScheduleProductionPresentation()
    }

    /** Starts the oldest producer-ready ticket; G readiness is bounded by its fixed R deadline. */
    func tryScheduleProductionPresentation() {
        state.lock()
        guard !shuttingDown,
              activePresentationTicket == nil,
              productionPacingWork == nil,
              productionMidpointSignal == nil,
              let ticket = oldestUnscheduledProductionTicketLocked(),
              let pending = tickets[ticket],
              pending.producerOutputSignaled,
              !pending.productionScheduled else {
            state.unlock()
            return
        }
        let includeGenerated = pending.generatedPresentationEncoded
            && !pending.generatedPresentationSuppressed
            && pending.productionEpoch == resetEpoch
        pending.productionScheduled = true
        updateProductionAdmissionPhaseLocked(ticket, .scheduled)
        activePresentationTicket = ticket
        productionPacingWork = ProductionPacingWork(
            ticket: ticket,
            includeGenerated: includeGenerated
        )
        state.unlock()
        schedulerWake.signal()
    }

    /** Already-committed R_N must not hide the queued N+1 successor. */
    private func oldestUnscheduledProductionTicketLocked() -> UInt64? {
        var oldest: UInt64?
        for (ticket, pending) in tickets
                where pending.production != nil && pending.state == .published && !pending.abandoned {
            if Self.shouldSelectUnscheduledPresentationTicket(
                ticket: ticket,
                scheduled: pending.productionScheduled,
                currentOldest: oldest
            ) {
                oldest = ticket
            }
        }
        return oldest
    }

    static func shouldSelectUnscheduledPresentationTicket(
        ticket: UInt64,
        scheduled: Bool,
        currentOldest: UInt64?
    ) -> Bool {
        guard !scheduled else { return false }
        guard let currentOldest else { return true }
        return ticket < currentOldest
    }

    /** Deterministic regression for release-at-commit successor selection. */
    static func presentationTurnPipeliningStressForTests() -> Bool {
        var oldest: UInt64?
        for (ticket, scheduled) in [(7 as UInt64, true), (9, false), (8, false)] {
            if shouldSelectUnscheduledPresentationTicket(
                ticket: ticket,
                scheduled: scheduled,
                currentOldest: oldest
            ) {
                oldest = ticket
            }
        }
        return oldest == 8
    }
}

extension MetallumFrameInterpolationCoordinator {
    /** Stops admission across a resize/display generation and drains existing work. */
    func invalidateForLayerMutation() {
        state.lock()
        guard !shuttingDown else {
            state.unlock()
            return
        }
        acceptingFrames = false
        productionNeedsReprime = true
        productionInterpolatorNeedsReset = true
        resetEpoch &+= 1
        // Slot leases keep active FI reads safe after this history reset.
        resetInterpolationHistoryLocked()
        resetProductionCadenceLocked()
        state.broadcast()
        state.unlock()
        schedulerWake.signal()
    }

    func layerMatchesGenerationSize() -> Bool {
        let size = layer.drawableSize
        // Fresh offscreen/native validation layers are intentionally created
        // before a drawable size is installed.  A non-zero size is a real
        // presentation contract and must match the immutable FI generation.
        guard size.width.isFinite, size.height.isFinite else { return false }
        if size.width < 0.5 || size.height < 0.5 { return true }
        return abs(size.width - CGFloat(key.drawableWidth)) < 0.5
            && abs(size.height - CGFloat(key.drawableHeight)) < 0.5
    }

    /**
     * The coordinator has already accepted this source, so a real composite
     * that fails before completing needs a bounded coordinator-owned retry.
     * GPU completion owns retry safety. Drawable acquisition remains bounded
     * by CAMetalLayer's existing nextDrawable timeout, rather than a separate
     * callback-driven pool credit.
     */
    func retryOrAbandonMandatoryReal(_ ticket: UInt64) {
        MetallumFrameInterpolationTelemetry.shared.recordMandatoryRealPresentationFailure()
        state.lock()
        guard let pending = tickets[ticket], !shuttingDown,
              !pending.abandoned,
              layerMatchesGenerationSize() else {
            state.unlock()
            abandonProductionTicket(ticket)
            return
        }
        guard pending.mandatoryRealRetries < Self.maximumMandatoryRealRetries,
              productionPacingWork == nil else {
            state.unlock()
            abandonProductionTicket(ticket)
            return
        }
        if pending.realPresentationFencePublished {
            // The previous real CB has retired (this method is called from its
            // completion). It may retry only before a newer reservation takes
            // this epoch; otherwise the mandatory-real contract fails open.
            guard reacquireProductionSlotForMandatoryRealRetryLocked(pending, ticket: ticket) else {
                state.unlock()
                abandonProductionTicket(ticket)
                return
            }
            activePresentationTicket = ticket
        } else {
            guard activePresentationTicket == ticket else {
                state.unlock()
                abandonProductionTicket(ticket)
                return
            }
        }
        pending.mandatoryRealRetries += 1
        productionPacingWork = ProductionPacingWork(
            ticket: ticket,
            includeGenerated: false
        )
        state.unlock()
        schedulerWake.signal()
    }

    /** A mandatory real that never reached the display cannot advance history. */
    func abandonProductionTicket(_ ticket: UInt64) {
        // A committed mandatory-real retry may still be waiting on this gate.
        // Signaling is monotonic and the active-CB counter keeps its resources
        // alive until the command buffer actually retires.
        flushProductionMidpoint(ticket: ticket, clearTicketGate: true)
        state.lock()
        guard let pending = tickets[ticket] else {
            let wasActive = activePresentationTicket == ticket
            if activePresentationTicket == ticket {
                activePresentationTicket = nil
            }
            state.broadcast()
            state.unlock()
            if wasActive {
                tryScheduleProductionPresentation()
            }
            return
        }
        // Once real commit begins, keep this ticket/resource identity until
        // that CB retires. Publication may still be between commit() and the
        // coordinator lock; retiring the slot in that window would expose it
        // to reuse before the committed R read/fence becomes visible.
        if pending.realPresentationCommitInProgress
                || (pending.realPresentationFencePublished && !pending.realPresentationCompleted) {
            pending.abandoned = true
            pending.generatedPresentationEncoded = false
            pending.generatedPresentationSuppressed = true
            if activePresentationTicket == ticket {
                activePresentationTicket = nil
            }
            state.broadcast()
            state.unlock()
            return
        }
        _ = tickets.removeValue(forKey: ticket)
        if pending.fiEnqueued && !pending.fiCompleted,
           let predecessor = pending.fiPredecessorSlot {
            orphanedFiJobs[ticket] = (predecessor, pending.slot)
        }
        if pending.isProductionTicket {
            retireProductionTicketReservationLocked(pending, ticket: ticket)
        } else {
            releaseSlotLocked(pending.slot)
        }
        resetEpoch &+= 1
        productionNeedsReprime = true
        resetInterpolationHistoryLocked()
        resetProductionCadenceLocked()
        for candidate in tickets.values where candidate.production != nil {
            candidate.generatedPresentationEncoded = false
            candidate.generatedPresentationSuppressed = true
        }
        if activePresentationTicket == ticket {
            activePresentationTicket = nil
        }
        state.broadcast()
        state.unlock()
        tryScheduleProductionPresentation()
    }

    func finishProductionTicket(_ ticket: UInt64, realPresented: Bool) {
        guard realPresented else {
            abandonProductionTicket(ticket)
            return
        }
        state.lock()
        guard let pending = tickets.removeValue(forKey: ticket) else {
            state.broadcast()
            state.unlock()
            return
        }
        // The GPU event can make G/R presentation complete before the FI CB's
        // CPU completion handler.  Preserve its leases until that handler.
        if pending.fiEnqueued && !pending.fiCompleted,
           let predecessor = pending.fiPredecessorSlot {
            orphanedFiJobs[ticket] = (predecessor, pending.slot)
        }
        if pending.isProductionTicket {
            retireProductionTicketReservationLocked(pending, ticket: ticket)
        } else {
            releaseSlotLocked(pending.slot)
        }
        if activePresentationTicket == ticket {
            activePresentationTicket = nil
        }
        state.broadcast()
        state.unlock()
        tryScheduleProductionPresentation()
    }

    func releaseSlotLocked(_ index: Int) {
        guard slots.indices.contains(index), slots[index].state == .realFrameReserved else {
            assertionFailure("FI ticket attempted to release an invalid slot")
            return
        }
        if fiReaderLeases.indices.contains(index), fiReaderLeases[index] > 0
            || productionHistorySlot == index {
            slots[index].state = .history
        } else {
            slots[index].state = .free
        }
        pendingRealFrames -= 1
        state.broadcast()
    }
}
