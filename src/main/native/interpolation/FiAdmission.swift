import Foundation
import Metal
import MetalFX
import QuartzCore

extension MetallumFrameInterpolationCoordinator {
    /**
     * Reserves a stage-5 ticket only while the renderer command buffer is
     * uncommitted.  The ticket strongly retains the command buffer until its
     * completion handler releases the ring slot after publish.
     */
    func prepare(
        commandBuffer: MTLCommandBuffer,
        rendererGeneration: UInt64,
        outTicket: UnsafeMutablePointer<UInt64>?
    ) -> TicketStatus {
        guard let outTicket else { return .bypassInputContract }
        outTicket.pointee = 0
        state.lock()
        defer { state.unlock() }
        guard !shuttingDown else { return .bypassDisabled }
        guard acceptingFrames else { return .bypassDisabled }
        guard rendererGeneration == key.rendererGeneration else { return .bypassGeneration }
        guard commandBuffer.device === device else { return .bypassInputContract }
        guard commandBuffer.status == .notEnqueued else { return .staleTicket }
        // Stage 5 has no MetalFX work yet, but its ticket reservation already
        // obeys the final in-flight bound rather than growing the ring.
        guard tickets.count < 2 else {
            MetallumFrameInterpolationTelemetry.shared.recordBackpressureDrop()
            return .bypassBackpressure
        }
        guard let slot = slots.prefix(Self.ringSize).firstIndex(where: { $0.state == .free }) else {
            MetallumFrameInterpolationTelemetry.shared.recordBackpressureDrop()
            return .bypassBackpressure
        }
        guard nextTicket != 0 else { return .fatalForGeneration }
        let ticket = nextTicket
        nextTicket &+= 1
        slots[slot].state = .realFrameReserved
        pendingRealFrames += 1
        tickets[ticket] = Ticket(slot: slot, commandBuffer: commandBuffer)
        // Metal requires completion handlers to be registered before commit.
        // The handler only records completion; publish still remains a strict
        // post-commit transition performed by Java.
        commandBuffer.addCompletedHandler { [weak self] completed in
            guard let self else { return }
            MetallumExtendedProMotionSchedulerRegistry.shared.scheduler(for: self.layer)
                .recordRenderCompletion(completed)
            if completed.status == .completed, completed.error == nil {
                MetallumFrameInterpolationTelemetry.shared.recordGpuDuration(
                    stage: 0,
                    seconds: completed.gpuEndTime - completed.gpuStartTime
                )
            }
            self.markTicketCompleted(ticket, commandBuffer: completed)
        }
        outTicket.pointee = ticket
        return .prepared
    }

    /**
     * Stage-9 production hand-off.  It builds the finished, UI-free world
     * image and copies depth, motion and SDR UI into the coordinator's fixed
     * ring while the renderer command buffer is still open.  The only
     * presentation owner after a successful return is this coordinator.
     */
    func prepareProduction(
        commandBuffer: MTLCommandBuffer,
        rendererGeneration: UInt64,
        sourceTexture: MTLTexture,
        sceneTexture: MTLTexture?,
        sceneDepthTexture: MTLTexture?,
        semanticTexture: MTLTexture?,
        uiTexture: MTLTexture?,
        globalFence: MTLFence?,
        sourceFlags: Int32,
        outputMode: Int32,
        sourceEncoding: Int32,
        materialGenerationActive: Int32,
        diagnosticPattern: Int32,
        currentHeadroom: Float,
        hdrStrength: Float,
        bloomStrength: Float,
        outTicket: UnsafeMutablePointer<UInt64>?
    ) -> TicketStatus {
        guard let outTicket else { return .bypassInputContract }
        outTicket.pointee = 0
        // This source already exists in the renderer's offscreen textures.
        // Capture its cadence before bounded FI admission can inject transport
        // queue time into the current frame's temporal delta.
        let sourceReadyTimestampNanoseconds = MetallumMonotonicClock.nowNanoseconds()
        // A resize/output-generation transition must never interpolate a
        // fixed-size ring into a newly sized drawable.  Stop admission here;
        // the normal real-only path remains fail-open until Java installs the
        // matching generation.
        guard layerMatchesGenerationSize() else {
            invalidateForLayerMutation()
            return .bypassGeneration
        }
        let temporalInputs = metallumCurrentFrameInterpolationInputs(producer: commandBuffer)
        MetallumFiRealAudit.record("attempt", frame: temporalInputs.frame)
        let fixedPanelSourceRate = Int((sourceFlags & ProductionSourceFlags.panelSourceRateMask)
            >> ProductionSourceFlags.panelSourceRateShift)
        let requestedTargetFps = Int((sourceFlags & ProductionSourceFlags.targetFpsMask)
            >> ProductionSourceFlags.targetFpsShift)
        let targetLimited = (sourceFlags & ProductionSourceFlags.targetFpsLimited) != 0
        let uncappedSamplePacing = (sourceFlags & ProductionSourceFlags.uncappedSamplePacing) != 0
        let steadyThirtyRequested = (sourceFlags & ProductionSourceFlags.steadyThirtyFps) != 0
        guard (0...2).contains(outputMode),
              (0...2).contains(sourceEncoding),
              (sourceFlags & ~(ProductionSourceFlags.spatialHdrPrecomposed
                | ProductionSourceFlags.steadyThirtyFps | ProductionSourceFlags.panelSourceRateMask
                | ProductionSourceFlags.targetFpsLimited | ProductionSourceFlags.uncappedSamplePacing
                | ProductionSourceFlags.targetFpsMask)) == 0,
              fixedPanelSourceRate == 0 || fixedPanelSourceRate >= 35,
              targetLimited == (requestedTargetFps > 0),
              requestedTargetFps <= 1_000,
              !(targetLimited && uncappedSamplePacing),
              (0...1).contains(materialGenerationActive),
              currentHeadroom.isFinite,
              hdrStrength.isFinite,
              bloomStrength.isFinite,
              commandBuffer.device === device,
              sourceTexture.device === device,
              sourceTexture.textureType == .type2D,
              sourceTexture.sampleCount == 1,
              sourceTexture.usage.contains(.shaderRead),
              let uiTexture,
              uiTexture.device === device,
              uiTexture.pixelFormat == .rgba8Unorm,
              uiTexture.textureType == .type2D,
              uiTexture.sampleCount == 1,
              uiTexture.width == key.drawableWidth,
              uiTexture.height == key.drawableHeight,
              let inputDepth = temporalInputs.depth,
              let inputMotion = temporalInputs.motion,
              inputDepth.device === device,
              inputMotion.device === device,
              inputDepth.pixelFormat == .depth32Float,
              inputMotion.pixelFormat == .rg16Float,
              inputDepth.width == key.inputWidth,
              inputDepth.height == key.inputHeight,
              inputMotion.width == key.inputWidth,
              inputMotion.height == key.inputHeight,
              let frame = temporalInputs.frame else {
            return uiTexture == nil ? .bypassNoUi : .bypassInputContract
        }
        // The workspace is keyed by the physical input extent. For Dynamic
        // Temporal each frame also carries its active rectangle.
        let temporalBit: UInt64 = 1 << 1
        let interpolationBit: UInt64 = 1 << 2
        let spatialBit: UInt64 = 1
        let dynamicTemporalBit: UInt64 = 1 << 5
        guard rendererGeneration == key.rendererGeneration,
              frame.rendererGenerationId == key.rendererGeneration,
              (key.usesSpatialInputs
                    ? frame.featureMask & spatialBit != 0 && frame.featureMask & temporalBit == 0
                    : frame.featureMask & temporalBit != 0 && frame.featureMask & spatialBit == 0),
              frame.featureMask & interpolationBit != 0,
              frame.interpolationResourceBytes > 0,
              (frame.featureMask & dynamicTemporalBit != 0) == key.usesDynamicTemporalInputs,
              key.usesDynamicTemporalInputs
                  ? Int(frame.renderWidth) <= key.inputWidth && Int(frame.renderHeight) <= key.inputHeight
                  : Int(frame.renderWidth) == key.inputWidth && Int(frame.renderHeight) == key.inputHeight,
              Int(frame.displayWidth) == key.width,
              Int(frame.displayHeight) == key.height,
              commandBuffer.status == .notEnqueued else {
            return rendererGeneration == key.rendererGeneration
                ? .bypassGeneration : .staleTicket
        }
        if key.borrowsProducerInputs {
            guard #available(macOS 26.0, *),
                  let frameInterpolator = self.interpolator as? MTLFXFrameInterpolator,
                  inputDepth.usage.isSuperset(of: frameInterpolator.depthTextureUsage),
                  inputMotion.usage.isSuperset(of: frameInterpolator.motionTextureUsage) else {
                return .bypassInputContract
            }
        }

        // Cadence is sampled only after the renderer command buffer commits.
        // This early plan merely proves that the current display/VSync
        // contract can keep mandatory real frames coordinator-owned while the
        // accepted-source clock warms up.
        let promotionScheduler = MetallumExtendedProMotionSchedulerRegistry.shared.scheduler(
            for: layer
        )
        guard let pacingPlan = promotionScheduler.frameInterpolationBaseRealPlan(
            displaySyncEnabled: layer.displaySyncEnabled,
            allowFixedSixtyHz: uncappedSamplePacing || steadyThirtyRequested && requestedTargetFps == 60
        ) else {
            return .bypassUnsupported
        }

        let ticket: UInt64
        let slot: Int
        let renderReadyEventValue: UInt64
        let interpolationReadyEventValue: UInt64
        let presentation = ProductionPresentation(
            frame: frame,
            inputDepth: inputDepth,
            inputMotion: inputMotion,
            sourceReadyTimestampNanoseconds: sourceReadyTimestampNanoseconds,
            allowsSteadyThirtyFps: steadyThirtyRequested,
            fixedPanelSourceRate: fixedPanelSourceRate,
            requestedTargetFps: requestedTargetFps,
            uncappedSamplePacing: uncappedSamplePacing,
            pacingPlan: pacingPlan,
            allowsInterpolation: false,
            historyEligible: false,
            sourceDeltaSeconds: 0,
            sourceHistoryWindowSampleCount: 0,
            sourceHistoryWindowMeanIntervalSeconds: 0,
            sourceHistoryAdaptiveSchedulingActive: false,
            sourceHistoryCadenceArmed: false,
            outputMode: outputMode,
            sourceEncoding: sourceEncoding,
            materialGenerationActive: materialGenerationActive,
            diagnosticPattern: diagnosticPattern,
            currentHeadroom: currentHeadroom,
            hdrStrength: hdrStrength,
            bloomStrength: bloomStrength
        )
        state.lock()
        guard !shuttingDown, acceptingFrames else {
            state.unlock()
            return .bypassDisabled
        }
        // Optional history has a smaller budget than the mandatory real stream.
        // Overflow shares the ordered presenter and never reads or extends FI history.
        let historySlot = productionHistoryAdmissionSlotLocked()
        if historySlot == nil {
            // Wake an older pair that's still waiting for its optional member.
            // A submitted G keeps its R and its original presentation order.
            for pending in tickets.values where pending.production != nil
                    && !pending.generatedPresentationSubmitted {
                pending.generatedPresentationSuppressed = true
            }
            state.broadcast()
            MetallumFrameInterpolationTelemetry.shared.recordBackpressureDrop()
            observeProductionPressureLocked(nowNanoseconds: sourceReadyTimestampNanoseconds)
        }
        guard let reservedSlot = historySlot ?? productionOverflowSlotLocked() else {
            // An already admitted G/R pair keeps its presentation order. The
            // caller may use unmanaged presentation once that ownership ends.
            let receipt = presentationTraceReceiptLocked(
                event: "reject", cause: "real_slot_unavailable",
                rejectedFrame: frame.frameId, rejectedSubmit: frame.submitIndex
            )
            state.unlock()
            emitPresentationTrace(receipt)
            return .bypassBackpressure
        }
        let realOnly = reservedSlot == Self.realOnlySlotIndex
        guard nextTicket != 0,
              nextRenderReadyEventValue != 0,
              nextInterpolationReadyEventValue != 0 else {
            state.unlock()
            MetallumFrameInterpolationTelemetry.shared.recordProductionAdmissionFailure()
            return .fatalForGeneration
        }
        ticket = nextTicket
        nextTicket &+= 1
        renderReadyEventValue = nextRenderReadyEventValue
        nextRenderReadyEventValue &+= 1
        interpolationReadyEventValue = nextInterpolationReadyEventValue
        nextInterpolationReadyEventValue &+= 1
        slot = reservedSlot
        guard let reservation = reserveProductionSlotLocked(slot, ticket: ticket) else {
            state.unlock()
            MetallumFrameInterpolationTelemetry.shared.recordProductionAdmissionFailure()
            return .fatalForGeneration
        }
        slots[slot].productionSource = AcceptedProductionSource(
            timestampNanoseconds: sourceReadyTimestampNanoseconds,
            frame: frame
        )
        slots[slot].productionEpoch = 0
        tickets[ticket] = Ticket(
            slot: slot,
            commandBuffer: commandBuffer,
            production: presentation,
            slotEpoch: reservation.epoch,
            reuseFence: reservation.fence,
            reuseFenceWaitValue: reservation.waitValue,
            realPresentationFenceValue: reservation.signalValue,
            isProductionTicket: true
        )
        tickets[ticket]?.renderReadyEventValue = renderReadyEventValue
        tickets[ticket]?.interpolationReadyEventValue = interpolationReadyEventValue
        updateProductionAdmissionPhaseLocked(ticket, .admitted)
        let admissionReceipt = presentationTraceReceiptLocked(
            event: "admit", cause: realOnly ? "history_pressure_real_only" : "history_slot",
            rejectedFrame: frame.frameId, rejectedSubmit: frame.submitIndex
        )
        state.unlock()
        emitPresentationTrace(admissionReceipt)

        // `metallum_encodePresentationWorld` sees the current Temporal output
        // recorded on this exact renderer command buffer.  It performs world
        // tone mapping/reconstruction before UI, preserving the required
        // world-only interpolation input.
        // The only producer-side dependency for this reused ring slot is
        // inserted before *any* coordinator texture write.  A previous real
        // CB will signal this value after it consumes the old UI/world images.
        let timingPool = gpuTimingCapturePool
        var producerTimingCapture: MetallumGpuTimingCapturePool.Capture?
        var producerTimingMarkersValid = false
        var producerTimingCaptureTransferred = false
        defer {
            if !producerTimingCaptureTransferred, let producerTimingCapture {
                // The renderer still owns and may commit this command buffer
                // after an FI hand-off failure, so retain the counter slot
                // until that command buffer completes instead of recycling a
                // sample buffer that is already attached to it.
                timingPool?.releaseWhenCompleted(producerTimingCapture, on: commandBuffer)
                producerTimingCaptureTransferred = true
            }
        }
        if reservation.waitValue > 0 {
            if let timingPool, let capture = timingPool.acquire() {
                producerTimingCapture = capture
                let beforeWaitMarked = timingPool.encodeMarker(
                    capture,
                    commandBuffer: commandBuffer,
                    sampleIndex: 0,
                    atStart: false
                )
                commandBuffer.encodeWaitForEvent(reservation.fence, value: reservation.waitValue)
                let afterWaitMarked = timingPool.encodeMarker(
                    capture,
                    commandBuffer: commandBuffer,
                    sampleIndex: 1,
                    atStart: true
                )
                producerTimingMarkersValid = beforeWaitMarked && afterWaitMarked
            } else {
                MetallumFrameInterpolationTelemetry.shared.recordGpuTimingProbeMiss()
                commandBuffer.encodeWaitForEvent(reservation.fence, value: reservation.waitValue)
            }
        }
        let worldEncoded = metallum_encodePresentationWorld(
            commandBuffer,
            slots[slot].realColor,
            sourceTexture,
            sceneTexture,
            sceneDepthTexture,
            semanticTexture,
            globalFence,
            sourceFlags & ProductionSourceFlags.spatialHdrPrecomposed,
            outputMode,
            sourceEncoding,
            materialGenerationActive,
            diagnosticPattern,
            currentHeadroom,
            hdrStrength,
            bloomStrength
        )
        guard worldEncoded == 1 else {
            MetallumFrameInterpolationTelemetry.shared.recordProductionSetupFailure()
            discardPreparedProductionTicket(ticket)
            return .transientFailure
        }
        guard let blit = commandBuffer.makeBlitCommandEncoder() else {
            MetallumFrameInterpolationTelemetry.shared.recordProductionSetupFailure()
            discardPreparedProductionTicket(ticket)
            return .transientFailure
        }
        if let globalFence {
            blit.waitForFence(globalFence)
        }
        // The borrowed inputs stay live through the immediately following FI
        // command buffer on this serial queue. Fixed Temporal retains copies.
        if !realOnly && !key.borrowsProducerInputs {
            guard let slotDepth = slots[slot].depth,
                  let slotMotion = slots[slot].motion else {
                blit.endEncoding()
                MetallumFrameInterpolationTelemetry.shared.recordProductionSetupFailure()
                discardPreparedProductionTicket(ticket)
                return .transientFailure
            }
            blit.copy(
                from: inputDepth,
                sourceSlice: 0,
                sourceLevel: 0,
                sourceOrigin: .init(),
                sourceSize: MTLSize(width: key.inputWidth, height: key.inputHeight, depth: 1),
                to: slotDepth,
                destinationSlice: 0,
                destinationLevel: 0,
                destinationOrigin: .init()
            )
            blit.copy(
                from: inputMotion,
                sourceSlice: 0,
                sourceLevel: 0,
                sourceOrigin: .init(),
                sourceSize: MTLSize(width: key.inputWidth, height: key.inputHeight, depth: 1),
                to: slotMotion,
                destinationSlice: 0,
                destinationLevel: 0,
                destinationOrigin: .init()
            )
        }
        blit.copy(
            from: uiTexture,
            sourceSlice: 0,
            sourceLevel: 0,
            sourceOrigin: .init(),
            sourceSize: MTLSize(width: key.drawableWidth, height: key.drawableHeight, depth: 1),
            to: slots[slot].sdrUi,
            destinationSlice: 0,
            destinationLevel: 0,
            destinationOrigin: .init()
        )
        if let globalFence {
            blit.updateFence(globalFence)
        }
        blit.endEncoding()
        // All producer writes precede this signal.  A later FI command buffer
        // is made from this exact renderer queue after the signal: that keeps
        // a linked Temporal scaler and interpolation serial without assigning
        // drawable ownership to the renderer queue.
        if let renderReadyEvent = renderReadyEvent {
            commandBuffer.encodeSignalEvent(
                renderReadyEvent,
                value: renderReadyEventValue
            )
        }
        commandBuffer.addCompletedHandler { [weak self, timingPool, producerTimingCapture, producerTimingMarkersValid] completed in
            defer {
                if let producerTimingCapture {
                    timingPool?.releaseAfterCommandBufferCompletion(
                        producerTimingCapture,
                        succeeded: completed.status == .completed && completed.error == nil
                    )
                }
            }
            let succeeded = completed.status == .completed && completed.error == nil
            if !succeeded {
                MetallumFrameInterpolationTelemetry.shared.recordSourceProducerGpuFailure()
            }
            var correctedGpuDuration: Double?
            if let producerTimingCapture {
                if producerTimingMarkersValid,
                   let resolved = timingPool?.resolve(producerTimingCapture),
                   let reuseWaitNanoseconds = resolved.durationNanoseconds(from: 0, to: 1) {
                    MetallumFrameInterpolationTelemetry.shared.recordRendererReuseWait(
                        nanoseconds: reuseWaitNanoseconds
                    )
                    correctedGpuDuration = MetallumGpuTimingCapturePool
                        .rendererDurationExcludingReuseWait(
                            rawDurationSeconds: completed.gpuEndTime - completed.gpuStartTime,
                            reuseWaitNanoseconds: reuseWaitNanoseconds
                        )
                } else {
                    MetallumFrameInterpolationTelemetry.shared.recordGpuTimingProbeMiss()
                }
            }
            if succeeded {
                let duration = correctedGpuDuration
                    ?? (completed.gpuEndTime - completed.gpuStartTime)
                if let self {
                    metallumRecordManagedSourceGpuTime(duration)
                    MetallumExtendedProMotionSchedulerRegistry.shared.scheduler(for: self.layer)
                        .recordRenderCompletion(
                            completed,
                            gpuDurationOverrideSeconds: correctedGpuDuration
                        )
                }
                MetallumFrameInterpolationTelemetry.shared.recordGpuDuration(
                    stage: 0,
                    seconds: duration
                )
            }
            guard let self else { return }
            self.markTicketCompleted(ticket, commandBuffer: completed)
        }
        producerTimingCaptureTransferred = producerTimingCapture != nil
        MetallumCompletedDrawablePresenter.shared.invalidate(layer: layer)
        outTicket.pointee = ticket
        return .prepared
    }

    private func discardPreparedProductionTicket(_ ticket: UInt64) {
        state.lock()
        defer { state.unlock() }
        guard let pending = tickets.removeValue(forKey: ticket) else { return }
        if pending.isProductionTicket {
            retireProductionTicketReservationLocked(pending, ticket: ticket)
        } else {
            releaseSlotLocked(pending.slot)
        }
    }

    /** Publishes only an already-committed renderer command buffer. */
    func publishCommitted(ticket: UInt64) -> TicketStatus {
        var producerNotification: (MTLSharedEvent, UInt64)?
        var producerAlreadyFailed = false
        var fiPredecessorSlot: Int?
        state.lock()
        guard let pending = tickets[ticket], pending.state == .prepared else {
            state.unlock()
            return .staleTicket
        }
        guard pending.commandBuffer.status != .notEnqueued else {
            state.unlock()
            return .staleTicket
        }
        if pending.production != nil, pending.producerFailed {
            producerAlreadyFailed = true
        } else if let production = pending.production,
           let renderReadyEvent = renderReadyEvent {
            configureProductionCadenceAtPublishLocked(
                pending,
                acceptedTimestampNanoseconds: production.sourceReadyTimestampNanoseconds
            )
            pending.state = .published
            // A committed producer can otherwise neither signal nor complete
            // (for example after a driver fault).  This deadline is armed at
            // publish, never from a presentation callback.
            pending.producerFailureWatchdogDeadline = MetallumMonotonicClock
                .nowNanoseconds() &+ Self.producerSignalWatchdogMaximumNanoseconds
            producerNotification = (renderReadyEvent, pending.renderReadyEventValue)
            fiPredecessorSlot = reserveProductionRouteAtPublishLocked(pending)
        } else {
            pending.state = .published
        }
        if pending.commandBufferCompleted && pending.production == nil {
            tickets.removeValue(forKey: ticket)
            releaseSlotLocked(pending.slot)
        }
        state.unlock()
        if producerAlreadyFailed {
            abandonProductionTicket(ticket)
            return .transientFailure
        }
        // This call is deliberately synchronous with Java's submit boundary:
        // `publishCommitted` runs after producer commit but before Java can
        // create/commit N+1, so this FI CB is queue-ordered as N -> FI -> N+1.
        if let fiPredecessorSlot,
           !encodeProductionInterpolation(ticket: ticket, previousSlot: fiPredecessorSlot) {
            interpolationFailed(ticket)
        }
        if producerNotification != nil {
            // If completion raced ahead of publish with an error, this wake
            // installs its bounded producer-failure watchdog even though the
            // GPU signal will never arrive.
            schedulerWake.signal()
        }
        if let (event, value) = producerNotification {
            // The callback fires as soon as the GPU executes the signal after
            // our last producer write, rather than after the whole Java command
            // buffer reaches its completion handler.
            event.notify(eventListener, atValue: value) { [weak self] _, _ in
                self?.producerOutputSignaled(ticket: ticket, eventValue: value)
            }
        }
        return .prepared
    }
}
