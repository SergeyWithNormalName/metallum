import Foundation
import Metal
import MetalFX
import QuartzCore

extension MetallumFrameInterpolationCoordinator {
    struct ProductionHistoryRouteDecision {
        let encodeHistory: Bool
        let resetInterpolator: Bool
        let pairQualified: Bool
        let presentGenerated: Bool
    }

    /** Keep MetalFX input history independent from the optional display quota. */
    static func productionHistoryRouteDecision(
        hasAdjacentPredecessor: Bool,
        historyEligible: Bool,
        capacityAvailable: Bool,
        nativeGateAvailable: Bool,
        resetPending: Bool,
        predecessorWasLastEncodedSource: Bool,
        schedulerRequestsGeneratedPresentation: Bool
    ) -> ProductionHistoryRouteDecision {
        let encodeHistory = hasAdjacentPredecessor
            && historyEligible
            && capacityAvailable
            && nativeGateAvailable
        let resetInterpolator = resetPending || !predecessorWasLastEncodedSource
        let pairQualified = encodeHistory && !resetInterpolator
        return ProductionHistoryRouteDecision(
            encodeHistory: encodeHistory,
            resetInterpolator: resetInterpolator,
            pairQualified: pairQualified,
            presentGenerated: pairQualified && schedulerRequestsGeneratedPresentation
        )
    }
}

extension MetallumFrameInterpolationCoordinator {
    /**
     * Reserves the render-history chain while Java is still at the commit
     * frontier.  It performs no presentation and no GPU wait.
     */
    func reserveProductionRouteAtPublishLocked(_ pending: Ticket) -> Int? {
        guard let production = pending.production else { return nil }
        if pending.slot == Self.realOnlySlotIndex {
            pending.productionEpoch = resetEpoch
            productionNeedsReprime = true
            MetallumFrameInterpolationTelemetry.shared.recordCoordinatorRealOnly()
            return nil
        }
        let mustReprime = production.frame.resetMask != 0 || productionNeedsReprime
        if mustReprime {
            resetInterpolationHistoryLocked()
            productionNeedsReprime = false
            reasonCounters.reset += 1
        }
        let predecessor = productionHistorySlot
        let currentSource = slots[pending.slot].productionSource
        let predecessorSource = predecessor.flatMap { index in
            slots.indices.contains(index) ? slots[index].productionSource : nil
        }
        let hasAdjacentPredecessor = !mustReprime
            && predecessor != nil
            && predecessor != pending.slot
            && currentSource?.matches(production.frame) == true
            && predecessorSource?.isImmediatePredecessor(of: production.frame) == true
        let predecessorWasLastEncodedSource = predecessorSource.flatMap { source in
            productionLastEncodedSource?.matches(source)
        } ?? false
        let historyEligibleForRoute = production.historyEligible
            && production.sourceDeltaSeconds.isFinite
            && production.sourceDeltaSeconds
                >= MetallumExtendedProMotionScheduler.minimumInterpolationSourceInterval
            && production.sourceDeltaSeconds
                <= MetallumExtendedProMotionScheduler.maximumInterpolationSourceSampleInterval
        // A second FI job on this serial producer queue delays the next
        // real frame even when its G would already miss the presentation window.
        let capacityAvailable = activeProductionFiJobs == 0
        if !capacityAvailable && production.allowsInterpolation {
            MetallumFrameInterpolationTelemetry.shared.recordBackpressureDrop()
            observeProductionPressureLocked(nowNanoseconds: production.sourceReadyTimestampNanoseconds)
        }
        let nativeGateAvailable = productionOnGlassHealth.allowsGeneratedPresentation
        let routeDecision = Self.productionHistoryRouteDecision(
            hasAdjacentPredecessor: hasAdjacentPredecessor,
            historyEligible: historyEligibleForRoute,
            capacityAvailable: capacityAvailable,
            nativeGateAvailable: nativeGateAvailable,
            resetPending: productionInterpolatorNeedsReset,
            predecessorWasLastEncodedSource: predecessorWasLastEncodedSource,
            schedulerRequestsGeneratedPresentation: production.allowsInterpolation
        )

        // A committed source can immediately become the predecessor for N+1;
        // its ticket lease still prevents reuse until mandatory real composite
        // completion, and an FI reader lease protects it after that point.
        productionHistorySlot = pending.slot
        pending.productionEpoch = resetEpoch
        slots[pending.slot].productionEpoch = resetEpoch

        guard routeDecision.encodeHistory, let predecessor else {
            productionInterpolatorNeedsReset = true
            MetallumFrameInterpolationTelemetry.shared.recordCoordinatorRealOnly()
            let routeCause: String
            let routeLimit: Int
            if !hasAdjacentPredecessor {
                routeCause = "no_adjacent_predecessor"
                routeLimit = 2
            } else if !historyEligibleForRoute {
                routeCause = "source_history_ineligible"
                routeLimit = 8
            } else if !capacityAvailable {
                routeCause = "active_fi_job_limit"
                routeLimit = 8
            } else if !nativeGateAvailable {
                routeCause = "native_gate_unavailable"
                routeLimit = 8
            } else {
                routeCause = "missing_predecessor_slot"
                routeLimit = 4
            }
            let productionTickets = productionAdmissionCountLocked()
            let ticketCount = tickets.count
            let freeSlots = slots.reduce(into: 0) { count, slot in
                if slot.state == .free && slot.ownerTicket == nil { count += 1 }
            }
            let readerLeases = fiReaderLeases.reduce(0, +)
            MetallumFrameInterpolationTelemetry.shared.recordBoundedDiagnostic(
                "route-\(routeCause)",
                message: "[metallum] FI_ROUTE_REAL_ONLY cause=\(routeCause) adjacent=\(hasAdjacentPredecessor) history_eligible=\(historyEligibleForRoute) source_history_window_samples=\(production.sourceHistoryWindowSampleCount) source_history_mean_ms=\(production.sourceHistoryWindowMeanIntervalSeconds * 1_000.0) source_history_cadence_armed=\(production.sourceHistoryCadenceArmed) adaptive_scheduling_active=\(production.sourceHistoryAdaptiveSchedulingActive) source_delta_ms=\(production.sourceDeltaSeconds * 1_000.0) fi_capacity=\(capacityAvailable) native_gate=\(nativeGateAvailable) reset_pending=\(productionInterpolatorNeedsReset) predecessor_last_encoded=\(predecessorWasLastEncodedSource) production_tickets=\(productionTickets) tickets=\(ticketCount) slots_free=\(freeSlots) fi_jobs=\(activeProductionFiJobs) reader_leases=\(readerLeases)",
                limit: routeLimit
            )
            if let predecessor {
                releaseHistoryLeaseIfPossibleLocked(predecessor)
            }
            return nil
        }
        guard fiReaderLeases.indices.contains(predecessor) else { return nil }
        fiReaderLeases[predecessor] += 1
        fiReaderLeases[pending.slot] += 1
        activeProductionFiJobs += 1
        pending.fiEnqueued = true
        pending.fiPredecessorSlot = predecessor
        // Final presentation eligibility also requires encode-time input checks.
        pending.generatedPresentationEncoded = routeDecision.presentGenerated
        productionInterpolatorNeedsReset = routeDecision.resetInterpolator
        if predecessor != pending.slot {
            releaseHistoryLeaseIfPossibleLocked(predecessor)
        }
        return predecessor
    }
}
