import Foundation
import Metal
import MetalFX
import QuartzCore

extension MetallumFrameInterpolationCoordinator {
    /** Allocation-free per-context status consumed by the Java render thread/HUD. */
    func runtimeStatusPacked() -> UInt64 {
        state.lock()
        defer { state.unlock() }
        let count = min(productionPresentedGeneratedCount, 0x0000_FFFF_FFFF_FFFF)
        if shuttingDown {
            return RuntimeState.disabled.rawValue | (count << 16)
        }
        guard hasConfiguredInterpolation else {
            return RuntimeState.unavailable.rawValue
                | (RuntimeReason.nativeInterpolatorUnavailable.rawValue << 8)
                | (count << 16)
        }
        return productionOnGlassHealth.runtimeState.rawValue
            | (productionOnGlassHealth.runtimeReason.rawValue << 8)
            | (count << 16)
    }

    /**
     * Opens the fail-closed generation gate without cancelling any mandatory
     * real presentation already committed. Future tickets stay real-only;
     * in-flight optional generated members are suppressed where still legal.
     */
    func observeProductionOnGlass(
        _ feedback: MetallumExtendedProMotionScheduler.OnGlassPresentationFeedback,
        ticket: UInt64,
        generated: Bool,
        sourceReadyTimestampNanoseconds: UInt64,
        submissionEpoch: UInt64,
        midpointDeadlineNanoseconds: UInt64,
        fixedPanelCadence: FixedPanelCadence?
    ) {
        if Self.presentationTraceEnabled, feedback.currentGeneration, feedback.trackedPresentation {
            if feedback.presentedTimeSeconds == 0 {
                let member = generated ? "generated" : "real"
                MetallumFrameInterpolationTelemetry.shared.recordBoundedDiagnostic(
                    "timed-drawable-dropped-\(member)",
                    message: "[metallum] FI_TIMED_DRAWABLE_DROPPED ticket=\(ticket) epoch=\(submissionEpoch) member=\(member) midpoint_ns=\(midpointDeadlineNanoseconds)",
                    limit: 8
                )
            } else if !generated, feedback.validTimestamp, midpointDeadlineNanoseconds > 0 {
                let beforeMidpoint = feedback.presentedTimeSeconds
                    < Double(midpointDeadlineNanoseconds) / 1_000_000_000.0
                MetallumFrameInterpolationTelemetry.shared.recordBoundedDiagnostic(
                    beforeMidpoint ? "timed-real-before-midpoint" : "first-timed-real",
                    message: "[metallum] FI_TIMED_REAL_PRESENTED ticket=\(ticket) epoch=\(submissionEpoch) presented_time_seconds=\(feedback.presentedTimeSeconds) midpoint_ns=\(midpointDeadlineNanoseconds) before_midpoint=\(beforeMidpoint)",
                    limit: 1
                )
            }
        }
        if !generated, feedback.validTimestamp, sourceReadyTimestampNanoseconds > 0 {
            let presentedNanoseconds = feedback.presentedTimeSeconds * 1_000_000_000.0
            if presentedNanoseconds.isFinite, presentedNanoseconds > 0,
               presentedNanoseconds < Double(UInt64.max) {
                let presentedAt = UInt64(presentedNanoseconds)
                if presentedAt >= sourceReadyTimestampNanoseconds {
                    MetallumFrameInterpolationTelemetry.shared
                        .recordSourceToRealPresentationLatency(
                            nanoseconds: presentedAt - sourceReadyTimestampNanoseconds
                        )
                }
            }
        }
        state.lock()
        if generated, feedback.validTimestamp, feedback.currentGeneration,
           submissionEpoch == resetEpoch, productionPresentedGeneratedCount != UInt64.max {
            productionPresentedGeneratedCount &+= 1
        }
        guard !shuttingDown else {
            state.unlock()
            return
        }
        switch productionOnGlassHealth.observe(
            feedback,
            generatedPresentation: generated,
            submissionEpoch: submissionEpoch,
            currentEpoch: resetEpoch,
            fixedPanelCadence: fixedPanelCadence
        ) {
        case .staleEpoch:
            if staleProductionOnGlassEpochCount != UInt64.max {
                staleProductionOnGlassEpochCount &+= 1
            }
            let observationCount = staleProductionOnGlassEpochCount
            let currentEpoch = resetEpoch
            state.unlock()
            if observationCount == 1 || observationCount % 120 == 0 {
                NSLog(
                    "[metallum] FI_ON_GLASS_STALE_EPOCH submission_epoch=%llu current_epoch=%llu stale_observations=%llu generated=%d display_current=%d",
                    submissionEpoch as CUnsignedLongLong,
                    currentEpoch as CUnsignedLongLong,
                    observationCount as CUnsignedLongLong,
                    generated ? 1 : 0,
                    feedback.currentGeneration ? 1 : 0
                )
            }
            return
        case .accepted:
            state.unlock()
            return
        case .tripped:
            break
        }
        let cadenceRecovery = productionOnGlassHealth.isCadenceRecovering
        let recoveryCooldownNanoseconds = productionOnGlassHealth.currentRecoveryCooldownNanoseconds
        suspendProductionGenerationLocked()
        state.unlock()
        if cadenceRecovery {
            let cause = feedback.presentedTimeSeconds == 0 ? "drawable_dropped" : "cadence"
            MetallumFrameInterpolationTelemetry.shared.recordBoundedDiagnostic(
                "on-glass-cadence-cooldown",
                message: "[metallum] FI_ON_GLASS_RECOVERY cause=\(cause) generated=\(generated) cooldown_ns=\(recoveryCooldownNanoseconds) required_healthy_sources=\(ProductionOnGlassHealthGate.cadenceRecoverySourceCount) state=WARMING reason=ON_GLASS_CADENCE",
                limit: 8
            )
        } else if !feedback.validTimestamp || feedback.outOfOrder {
            MetallumFrameInterpolationTelemetry.shared.recordBoundedDiagnostic(
                "on-glass-timestamp-fault",
                message: "[metallum] FI_ON_GLASS_TIMESTAMP_FAULT presented_time=\(feedback.presentedTimeSeconds) out_of_order=\(feedback.outOfOrder) generated=\(generated) tracked=\(feedback.trackedPresentation)",
                limit: 4
            )
        }
        schedulerWake.signal()
        productionPacingWake.signal()
    }

    func observeProductionPressureLocked(nowNanoseconds: UInt64) {
        if productionOnGlassHealth.observeTransportPressure(nowNanoseconds: nowNanoseconds) {
            suspendProductionGenerationLocked()
        }
    }

    private func suspendProductionGenerationLocked() {
        resetEpoch &+= 1
        productionNeedsReprime = true
        productionInterpolatorNeedsReset = true
        resetInterpolationHistoryLocked()
        resetProductionCadenceLocked()
        for candidate in tickets.values where candidate.production != nil {
            candidate.generatedPresentationSuppressed = true
        }
        state.broadcast()
    }
}
