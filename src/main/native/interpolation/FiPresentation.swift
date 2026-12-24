import Foundation
import Metal
import MetalFX
import QuartzCore

extension MetallumFrameInterpolationCoordinator {
    private func requestOptionalDrawable(for ticket: UInt64) {
        state.lock()
        defer { state.unlock() }
        guard !optionalDrawableAcquisitionInFlight, !shuttingDown, layer.maximumDrawableCount >= 3,
              let pending = tickets[ticket], !pending.generatedPresentationSuppressed else { return }
        optionalDrawableAcquisitionInFlight = true
        optionalDrawableTicket = ticket
        optionalDrawableQueue.async { [weak self, layer] in
            autoreleasepool {
                let drawable = layer.nextDrawable()
                guard let self else { return }
                self.state.lock()
                if self.optionalDrawableTicket == ticket && !self.shuttingDown {
                    self.optionalDrawable = drawable
                }
                self.optionalDrawableAcquisitionInFlight = false
                self.state.broadcast()
                self.state.unlock()
            }
        }
    }

    private func takeOptionalDrawable(for ticket: UInt64) -> CAMetalDrawable? {
        state.lock()
        defer { state.unlock() }
        guard optionalDrawableTicket == ticket else { return nil }
        let drawable = optionalDrawable
        optionalDrawable = nil
        optionalDrawableTicket = nil
        return drawable
    }

    /** Runs only on the dedicated user-interactive presentation worker. */
    func runProductionPresentation(_ work: ProductionPacingWork) {
        let workerStartedNs = Self.presentationTraceEnabled
            ? MetallumMonotonicClock.nowNanoseconds() : 0
        state.lock()
        let pending = tickets[work.ticket]
        if Self.presentationTraceEnabled, let pending,
           pending.presentationTrace.workerStartedNs == 0 {
            pending.presentationTrace.workerStartedNs = workerStartedNs
            pending.presentationTrace.workerStateAcquiredNs = MetallumMonotonicClock.nowNanoseconds()
        }
        let production = pending?.production
        let productionInputCurrent = pending.map {
            $0.productionEpoch == resetEpoch && !$0.generatedPresentationSuppressed
        } ?? false
        let producerReadyNanoseconds = pending?.producerReadyTimestampNanoseconds ?? 0
        let healthAllowsGenerated = productionOnGlassHealth.allowsGeneratedPresentation
        let onGlassActive = productionOnGlassHealth.runtimeState == .active
        state.unlock()
        guard let production else {
            abandonProductionTicket(work.ticket)
            return
        }
        let pacingPlan = production.pacingPlan
        guard work.includeGenerated, healthAllowsGenerated else {
            presentProductionReal(work.ticket)
            return
        }
        // MetalFX gets the exact pair delta. The presentation worker uses
        // the accepted source cadence window for the generated deadline in
        // both timed transport paths.
        let realDeadlineNanoseconds = Self.productionRealPresentationDeadline(
            producerReadyNanoseconds: producerReadyNanoseconds,
            sourceCadenceIntervalSeconds: production.sourceHistoryWindowMeanIntervalSeconds,
            allowsSteadyThirtyFps: production.allowsSteadyThirtyFps
        )

        let promotionScheduler = MetallumExtendedProMotionSchedulerRegistry.shared.scheduler(
            for: layer
        )
        switch Self.generatedPlanDisposition(
            inputCurrent: productionInputCurrent,
            validation: promotionScheduler.validationStatus(for: pacingPlan)
        ) {
        case .proceed:
            break
        case .dropOptionalGenerated:
            // A pure cadence/display-plan race invalidates only this optional
            // output. The source epoch and generated-image history are intact.
            MetallumFrameInterpolationTelemetry.shared.recordProductionStalePacingPlanDrop()
            recordDroppedProductionGenerated()
            presentProductionReal(work.ticket)
            return
        case .inputHistoryInvalid:
            MetallumFrameInterpolationTelemetry.shared.recordGeneratedPresentationFailure()
            recordDroppedProductionGenerated()
            presentProductionReal(work.ticket)
            return
        case .schedulerUnavailable:
            markProductionDiscontinuity()
            MetallumFrameInterpolationTelemetry.shared.recordGeneratedPresentationFailure()
            recordDroppedProductionGenerated()
            presentProductionReal(work.ticket)
            return
        }
        guard let realDeadlineNanoseconds,
              realDeadlineNanoseconds > Self.generatedPresentationReserveNanoseconds,
              MetallumMonotonicClock.nowNanoseconds() <
                realDeadlineNanoseconds - Self.generatedPresentationReserveNanoseconds else {
            recordDroppedProductionGenerated()
            presentProductionReal(work.ticket)
            return
        }
        // R owns the first surface. Only the speculative worker calls
        // nextDrawable for G, so a depleted pool cannot block R indefinitely.
        guard let realDrawable = autoreleasepool(invoking: { layer.nextDrawable() }) else {
            recordDroppedProductionGenerated()
            retryOrAbandonMandatoryReal(work.ticket)
            return
        }
        guard MetallumMonotonicClock.nowNanoseconds() <
                realDeadlineNanoseconds - Self.generatedPresentationReserveNanoseconds else {
            recordDroppedProductionGenerated()
            presentProductionReal(work.ticket, drawable: realDrawable)
            return
        }
        requestOptionalDrawable(for: work.ticket)
        defer { _ = takeOptionalDrawable(for: work.ticket) }
        if Self.presentationTraceEnabled {
            state.lock()
            tickets[work.ticket]?.presentationTrace.generatedDeadlineNs = realDeadlineNanoseconds
            state.unlock()
        }
        let generatedReadiness = waitForProductionGeneratedOutput(
            ticket: work.ticket,
            deadlineNanoseconds: realDeadlineNanoseconds - Self.generatedPresentationReserveNanoseconds
        )
        let generatedReadyNanoseconds: UInt64
        switch generatedReadiness {
        case .ready(let readyNanoseconds):
            generatedReadyNanoseconds = readyNanoseconds
        case .late:
            recordProductionGeneratedDeadlineMiss(ticket: work.ticket, stage: .outputReadiness)
            recordDroppedProductionGenerated()
            presentProductionReal(work.ticket, drawable: realDrawable)
            return
        case .unavailable:
            recordDroppedProductionGenerated()
            presentProductionReal(work.ticket, drawable: realDrawable)
            return
        }
        let reservationNowNanoseconds = MetallumMonotonicClock.nowNanoseconds()
        guard Self.productionGeneratedDispatchIsOnTime(
            readyNanoseconds: generatedReadyNanoseconds,
            nowNanoseconds: reservationNowNanoseconds,
            deadlineNanoseconds: realDeadlineNanoseconds
        ) else {
            recordProductionGeneratedDeadlineMiss(ticket: work.ticket, stage: .beforeDrawable)
            recordDroppedProductionGenerated()
            presentProductionReal(work.ticket, drawable: realDrawable)
            return
        }
        guard let generatedDrawable = takeOptionalDrawable(for: work.ticket) else {
            recordDroppedProductionGenerated()
            presentProductionReal(work.ticket, drawable: realDrawable)
            return
        }
        // Spatial FI at the proven adaptive panel floor keeps the same timed
        // G/R requests and source deadline without an extra producer-relative hold.
        let bypassesMidpointGate = key.usesSpatialInputs
            && promotionScheduler.canPresentAdaptivePanelFloorPairWithoutMidpoint(
                pacingPlan,
                sourceIntervalSeconds: production.sourceHistoryWindowMeanIntervalSeconds,
                onGlassActive: onGlassActive
            )
        let usesMidpointGate = pacingPlan.requiresProductionMidpointGate && !bypassesMidpointGate
        if usesMidpointGate {
            guard Self.productionMidpointGateRequiresReservation(readiness: generatedReadiness),
                  scheduleProductionMidpoint(
                      ticket: work.ticket,
                      deadlineNanoseconds: realDeadlineNanoseconds
                  ) != nil else {
                recordDroppedProductionGenerated()
                presentProductionReal(work.ticket, drawable: realDrawable)
                return
            }
        }
        let generatedSubmitted = presentProductionWorld(
            ticket: work.ticket,
            generated: true,
            reservedDrawable: generatedDrawable,
            generatedDeadlineNanoseconds: realDeadlineNanoseconds
        ) { [weak self] outcome in
            if outcome.recordsGeneratedPresentationFailure {
                MetallumFrameInterpolationTelemetry.shared.recordGeneratedPresentationFailure()
            }
            if outcome.dropsGeneratedMember {
                self?.recordDroppedProductionGenerated()
            }
        }
        if Self.productionMidpointGateRequiresFlush(
            reservationSucceeded: usesMidpointGate,
            generatedSubmitted: generatedSubmitted
        ) {
            flushProductionMidpoint(ticket: work.ticket, clearTicketGate: true)
        }
        guard generatedSubmitted else {
            presentProductionReal(work.ticket, drawable: realDrawable)
            return
        }

        state.lock()
        let stillCurrent = !shuttingDown && tickets[work.ticket] != nil
        state.unlock()
        guard stillCurrent else {
            abandonProductionTicket(work.ticket)
            return
        }
        presentProductionReal(work.ticket, drawable: realDrawable)
    }

    private func waitForProductionGeneratedOutput(
        ticket: UInt64,
        deadlineNanoseconds: UInt64
    ) -> ProductionGeneratedReadiness {
        state.lock()
        defer { state.unlock() }
        while !shuttingDown,
              let pending = tickets[ticket],
              pending.production != nil,
              pending.productionEpoch == resetEpoch,
              !pending.generatedPresentationSuppressed,
              !pending.interpolationFailed,
              (!pending.interpolationOutputSignaled
                || (optionalDrawableTicket == ticket && optionalDrawableAcquisitionInFlight)) {
            // The output signal and the second surface can arrive in either
            // order. Share one absolute cutoff, including the encode reserve.
            // This condition is only waited on by the presentation worker.
            let now = MetallumMonotonicClock.nowNanoseconds()
            guard now < deadlineNanoseconds else { break }
            let waitSeconds = Double(deadlineNanoseconds - now) / 1_000_000_000.0
            guard state.wait(until: Date(timeIntervalSinceNow: waitSeconds)) else { break }
        }
        guard !shuttingDown,
              let pending = tickets[ticket],
              pending.productionEpoch == resetEpoch,
              !pending.generatedPresentationSuppressed,
              !pending.interpolationFailed else {
            return .unavailable
        }
        guard Self.generatedOutputIsOnTime(
            generatedAllowed: pending.generatedPresentationEncoded,
            outputSignaled: pending.interpolationOutputSignaled,
            readyNanoseconds: pending.interpolationReadyTimestampNanoseconds,
            deadlineNanoseconds: deadlineNanoseconds
        ) else {
            return .late
        }
        return .ready(readyNanoseconds: pending.interpolationReadyTimestampNanoseconds)
    }

    static func generatedOutputIsOnTime(
        generatedAllowed: Bool,
        outputSignaled: Bool,
        readyNanoseconds: UInt64,
        deadlineNanoseconds: UInt64
    ) -> Bool {
        generatedAllowed
            && outputSignaled
            && readyNanoseconds > 0
            && readyNanoseconds <= deadlineNanoseconds
    }

    /** A timely GPU signal is insufficient once the presentation worker misses its deadline. */
    static func productionGeneratedDispatchIsOnTime(
        readyNanoseconds: UInt64,
        nowNanoseconds: UInt64,
        deadlineNanoseconds: UInt64
    ) -> Bool {
        readyNanoseconds > 0
            && readyNanoseconds <= deadlineNanoseconds
            && nowNanoseconds > 0
            && nowNanoseconds < deadlineNanoseconds
    }

    private func recordProductionGeneratedDeadlineMiss(
        ticket: UInt64,
        stage: MetallumFrameInterpolationTelemetry.GeneratedDeadlineStage
    ) {
        MetallumFrameInterpolationTelemetry.shared.recordGeneratedDeadlineMiss(stage)
        if Self.presentationTraceEnabled {
            state.lock()
            let traceReceipt = presentationTraceReceiptLocked(
                event: "drop_optional_generated",
                cause: stage.rawValue,
                ticketID: ticket
            )
            state.unlock()
            emitPresentationTrace(traceReceipt)
        }
    }

    /** Mandatory real has no generated deadline. */
    static func productionDrawableDeadlineAllowsWork(
        generated: Bool,
        readyNanoseconds: UInt64,
        nowNanoseconds: UInt64,
        deadlineNanoseconds: UInt64?
    ) -> Bool {
        guard generated else { return true }
        guard let deadlineNanoseconds else { return false }
        return productionGeneratedDispatchIsOnTime(
            readyNanoseconds: readyNanoseconds,
            nowNanoseconds: nowNanoseconds,
            deadlineNanoseconds: deadlineNanoseconds
        )
    }

    func scheduleProductionMidpoint(
        ticket: UInt64,
        deadlineNanoseconds: UInt64
    ) -> ProductionPresentationGate? {
        state.lock()
        guard !shuttingDown,
              activePresentationTicket == ticket,
              productionMidpointSignal == nil,
              let event = realPresentGate,
              nextRealPresentGateValue != 0 else {
            state.unlock()
            return nil
        }
        let value = nextRealPresentGateValue
        nextRealPresentGateValue &+= 1
        productionMidpointSignal = ProductionMidpointSignal(
            ticket: ticket,
            deadlineNanoseconds: deadlineNanoseconds,
            eventValue: value
        )
        if Self.presentationTraceEnabled {
            tickets[ticket]?.presentationTrace.midpointDeadlineNs = deadlineNanoseconds
        }
        tickets[ticket]?.realPresentGateValue = value
        state.unlock()
        productionPacingWake.signal()
        return ProductionPresentationGate(event: event, eventValue: value)
    }

    /** Idempotently releases only the gate reserved by this production pair. */
    func flushProductionMidpoint(ticket: UInt64, clearTicketGate: Bool) {
        state.lock()
        guard let signal = productionMidpointSignal,
              signal.ticket == ticket,
              let event = realPresentGate else {
            if clearTicketGate {
                tickets[ticket]?.realPresentGateValue = 0
            }
            state.unlock()
            return
        }
        event.signaledValue = max(event.signaledValue, signal.eventValue)
        productionMidpointSignal = nil
        if clearTicketGate {
            tickets[ticket]?.realPresentGateValue = 0
        }
        state.broadcast()
        state.unlock()
        schedulerWake.signal()
        productionPacingWake.signal()
    }

    private func presentProductionReal(
        _ ticket: UInt64,
        drawable: CAMetalDrawable? = nil,
        phase: MetallumExtendedProMotionScheduler.PairPhase? = nil
    ) {
        state.lock()
        let gate: ProductionPresentationGate?
        if let pending = tickets[ticket],
           pending.realPresentGateValue > 0,
           let event = realPresentGate {
            gate = ProductionPresentationGate(
                event: event,
                eventValue: pending.realPresentGateValue
            )
        } else {
            gate = nil
        }
        state.unlock()
        let submitted = presentProductionWorld(
            ticket: ticket,
            generated: false,
            reservedDrawable: drawable,
            gate: gate,
            phase: phase
        ) { _ in }
        if !submitted {
            retryOrAbandonMandatoryReal(ticket)
        }
    }

    private func productionInputIsCurrent(_ ticket: UInt64) -> Bool {
        state.lock()
        defer { state.unlock() }
        guard !shuttingDown, let pending = tickets[ticket] else { return false }
        return pending.production != nil
            && pending.productionEpoch == resetEpoch
            && !pending.generatedPresentationSuppressed
    }

    /** Acquires a fresh drawable only when a production world frame is ready. */
    @discardableResult
    private func presentProductionWorld(
        ticket: UInt64,
        generated: Bool,
        reservedDrawable: CAMetalDrawable? = nil,
        gate: ProductionPresentationGate? = nil,
        generatedDeadlineNanoseconds: UInt64? = nil,
        phase: MetallumExtendedProMotionScheduler.PairPhase? = nil,
        completion: @escaping (ProductionPresentationOutcome) -> Void
    ) -> Bool {
        // The worker's outer pool spans G and R. Drain this member's ObjC
        // temporaries before the next member can block in nextDrawable().
        // Committed Metal/CA work retains its own execution dependencies;
        // this releases only the CPU-side autorelease ownership.
        return autoreleasepool {
            presentProductionWorldWithinPool(
                ticket: ticket,
                generated: generated,
                reservedDrawable: reservedDrawable,
                gate: gate,
                generatedDeadlineNanoseconds: generatedDeadlineNanoseconds,
                phase: phase,
                completion: completion
            )
        }
    }

    private func presentProductionWorldWithinPool(
        ticket: UInt64,
        generated: Bool,
        reservedDrawable: CAMetalDrawable? = nil,
        gate: ProductionPresentationGate? = nil,
        generatedDeadlineNanoseconds: UInt64? = nil,
        phase: MetallumExtendedProMotionScheduler.PairPhase? = nil,
        completion: @escaping (ProductionPresentationOutcome) -> Void
    ) -> Bool {
        state.lock()
        guard !shuttingDown,
              let pending = tickets[ticket],
              let production = pending.production,
              let queue = presentationQueue,
              let renderReadyEvent = renderReadyEvent,
              let interpolationReadyEvent = interpolationReadyEvent,
              slots.indices.contains(pending.slot) else {
            state.unlock()
            completion(.failed)
            return false
        }
        let slot = pending.slot
        let submittedProductionEpoch = pending.productionEpoch
        let sourceReadyTimestampNanoseconds = production.sourceReadyTimestampNanoseconds
        let midpointDeadlineNanoseconds = pending.presentationTrace.midpointDeadlineNs
        let renderReadyEventValue = pending.renderReadyEventValue
        let interpolationReadyEventValue = pending.interpolationReadyEventValue
        let interpolationReadyTimestampNanoseconds = pending.interpolationReadyTimestampNanoseconds
        let realPresentationFence = pending.reuseFence
        let realPresentationFenceValue = pending.realPresentationFenceValue
        let realBelongsToSubmittedPair = !generated
            && pending.generatedPresentationSubmitted
        guard let world = generated ? slots[slot].generatedColor
            : slots[slot].realColor else {
            state.unlock()
            completion(.failed)
            return false
        }
        let finalSpatialOutput = slots[slot].finalSpatialOutput
        let ui = slots[slot].sdrUi
        if Self.presentationTraceEnabled {
            pending.presentationTrace.memberGenerated = generated
            if !generated {
                // Each mandatory-real attempt has its own drawable/commit
                // span; the receipt includes the existing retry count.
                pending.presentationTrace.realDrawablePendingNs = 0
                pending.presentationTrace.realDrawableEnterNs = 0
                pending.presentationTrace.realDrawableReturnNs = 0
                pending.presentationTrace.realEncodeStartedNs = 0
                pending.presentationTrace.realCommitPendingNs = 0
                pending.presentationTrace.realCommitEnterNs = 0
                pending.presentationTrace.realCommitReturnNs = 0
                pending.presentationTrace.realFencePublishedNs = 0
            }
        }
        updateProductionAdmissionPhaseLocked(ticket, .preparingDrawable)
        state.unlock()

        guard layerMatchesGenerationSize(),
              let commandBuffer = queue.makeCommandBuffer() else {
            completion(.failed)
            return false
        }
        let drawableWaitStartedAt = MetallumMonotonicClock.nowNanoseconds()
        state.lock()
        updateProductionAdmissionPhaseLocked(ticket, .waitingDrawable)
        state.unlock()
        let drawableCallStartedNs = generated || Self.presentationTraceEnabled
            ? MetallumMonotonicClock.nowNanoseconds() : 0
        guard Self.productionDrawableDeadlineAllowsWork(
            generated: generated,
            readyNanoseconds: interpolationReadyTimestampNanoseconds,
            nowNanoseconds: drawableCallStartedNs,
            deadlineNanoseconds: generatedDeadlineNanoseconds
        ) else {
            recordProductionGeneratedDeadlineMiss(ticket: ticket, stage: .beforeDrawable)
            completion(.dropped)
            return false
        }
        let candidateDrawable = reservedDrawable ?? (generated ? nil : layer.nextDrawable())
        let drawableCallReturnedNs = generated || Self.presentationTraceEnabled
            ? MetallumMonotonicClock.nowNanoseconds() : 0
        let drawableAllowsEncoding = candidateDrawable != nil && Self.productionDrawableDeadlineAllowsWork(
            generated: generated,
            readyNanoseconds: interpolationReadyTimestampNanoseconds,
            nowNanoseconds: drawableCallReturnedNs,
            deadlineNanoseconds: generatedDeadlineNanoseconds
        )
        if drawableAllowsEncoding || Self.presentationTraceEnabled {
            state.lock()
            if Self.presentationTraceEnabled {
                if generated {
                    tickets[ticket]?.presentationTrace.generatedDrawableEnterNs = drawableCallStartedNs
                    tickets[ticket]?.presentationTrace.generatedDrawableReturnNs = drawableCallReturnedNs
                } else {
                    tickets[ticket]?.presentationTrace.realDrawableEnterNs = drawableCallStartedNs
                    tickets[ticket]?.presentationTrace.realDrawableReturnNs = drawableCallReturnedNs
                }
            }
            if drawableAllowsEncoding {
                updateProductionAdmissionPhaseLocked(ticket, .encodingPresentation)
            }
            state.unlock()
        }
        guard let drawable = candidateDrawable else {
            completion(.failed)
            return false
        }
        MetallumFrameInterpolationTelemetry.shared.recordDrawableWait(
            generated: generated,
            nanoseconds: MetallumMonotonicClock.nowNanoseconds() &- drawableWaitStartedAt
        )
        guard drawableAllowsEncoding else {
            // The member pool releases this unsubmitted drawable before R acquires its own.
            recordProductionGeneratedDeadlineMiss(ticket: ticket, stage: .drawableAcquisition)
            completion(.dropped)
            return false
        }
        let timingCaptureRequested = ticket & 0x3 == 0
        let timingPool = gpuTimingCapturePool
        let presentationTimingCapture = timingCaptureRequested ? timingPool?.acquire() : nil
        var presentationTimingMarkersValid = false
        var presentationTimingHasMidpointWait = false
        var presentationTimingCaptureTransferred = false
        defer {
            if !presentationTimingCaptureTransferred,
               let presentationTimingCapture {
                timingPool?.releaseAfterAbandonedEncoding(presentationTimingCapture)
            }
        }
        if timingCaptureRequested, presentationTimingCapture == nil {
            MetallumFrameInterpolationTelemetry.shared.recordGpuTimingProbeMiss()
        }
        let readyMarkerStarted: Bool
        if let presentationTimingCapture, let timingPool {
            readyMarkerStarted = timingPool.encodeMarker(
                presentationTimingCapture,
                commandBuffer: commandBuffer,
                sampleIndex: 0,
                atStart: false
            )
        } else {
            readyMarkerStarted = false
        }
        if generated {
            // Generated color is valid only after the standalone MetalFX CB
            // signals its own event.  Real color/UI still wait directly on the
            // producer event.
            commandBuffer.encodeWaitForEvent(
                interpolationReadyEvent,
                value: interpolationReadyEventValue
            )
        } else {
            commandBuffer.encodeWaitForEvent(renderReadyEvent, value: renderReadyEventValue)
        }
        let readyMarkerFinished: Bool
        if let presentationTimingCapture, let timingPool {
            readyMarkerFinished = timingPool.encodeMarker(
                presentationTimingCapture,
                commandBuffer: commandBuffer,
                sampleIndex: 1,
                atStart: true
            )
        } else {
            readyMarkerFinished = false
        }
        if presentationTimingCapture != nil {
            presentationTimingMarkersValid = readyMarkerStarted && readyMarkerFinished
        }
        let presentationWorld: MTLTexture
        if key.usesStandaloneInterpolation,
           let finalSpatialScaler,
           let finalSpatialOutput,
           world.width == key.inputWidth,
           world.height == key.inputHeight,
           finalSpatialOutput.width == key.width,
           finalSpatialOutput.height == key.height,
           world.usage.isSuperset(of: finalSpatialScaler.colorTextureUsage),
           finalSpatialOutput.usage.isSuperset(of: finalSpatialScaler.outputTextureUsage) {
            finalSpatialScaler.colorTexture = world
            finalSpatialScaler.inputContentWidth = world.width
            finalSpatialScaler.inputContentHeight = world.height
            finalSpatialScaler.outputTexture = finalSpatialOutput
            finalSpatialScaler.encode(commandBuffer: commandBuffer)
            runtimeImageProbe.capture(
                texture: finalSpatialOutput,
                commandBuffer: commandBuffer,
                ticket: ticket,
                frameID: production.frame.frameId,
                stage: "spatial-scaled-world",
                kind: generated ? "generated" : "real",
                sourceEncoding: production.sourceEncoding,
                outputMode: production.outputMode,
                headroom: production.currentHeadroom,
                sourceDeltaSeconds: production.sourceDeltaSeconds
            )
            presentationWorld = finalSpatialOutput
        } else if !key.usesSpatialInputs
                    || (world.width == key.width && world.height == key.height) {
            presentationWorld = world
        } else {
            completion(.failed)
            return false
        }
        let composed = metallum_encodeUIComposite(
            commandBuffer,
            drawable.texture,
            presentationWorld,
            ui,
            nil,
            production.outputMode,
            production.sourceEncoding,
            production.currentHeadroom,
            production.hdrStrength,
            production.bloomStrength,
            production.diagnosticPattern
        ) == 1
        guard composed else {
            completion(.failed)
            return false
        }
        runtimeImageProbe.capture(
            texture: drawable.texture,
            commandBuffer: commandBuffer,
            ticket: ticket,
            frameID: production.frame.frameId,
            stage: "final-drawable-after-ui-hdr",
            kind: generated ? "generated" : "real",
            sourceEncoding: production.sourceEncoding,
            outputMode: production.outputMode,
            headroom: production.currentHeadroom,
            sourceDeltaSeconds: production.sourceDeltaSeconds
        )
        if let presentationTimingCapture, let timingPool {
            presentationTimingMarkersValid = presentationTimingMarkersValid
                && timingPool.encodeMarker(
                    presentationTimingCapture,
                    commandBuffer: commandBuffer,
                    sampleIndex: 2,
                    atStart: true
                )
        }
        let promotionScheduler = MetallumExtendedProMotionSchedulerRegistry.shared.scheduler(
            for: layer
        )
        // A screen/fullscreen/VSync transition invalidates an accepted pair.
        // Generated output is optional, so re-check after drawable acquisition
        // and composite encoding instead of presenting it with a stale cadence.
        if generated {
            switch Self.generatedPlanDisposition(
                inputCurrent: productionInputIsCurrent(ticket),
                validation: promotionScheduler.validationStatus(for: production.pacingPlan)
            ) {
            case .proceed:
                break
            case .dropOptionalGenerated:
                MetallumFrameInterpolationTelemetry.shared.recordProductionStalePacingPlanDrop()
                completion(.dropped)
                return false
            case .inputHistoryInvalid:
                completion(.failed)
                return false
            case .schedulerUnavailable:
                markProductionDiscontinuity()
                completion(.failed)
                return false
            }
        }
        let effectivePlan: MetallumExtendedProMotionScheduler.Plan
        if generated || (realBelongsToSubmittedPair
                && promotionScheduler.isCurrent(production.pacingPlan)) {
            effectivePlan = production.pacingPlan
        } else {
            effectivePlan = promotionScheduler.realOnlyPlan(
                renderDeltaSeconds: Double(production.frame.deltaSeconds),
                displaySyncEnabled: layer.displaySyncEnabled
            )
        }
        let fixedPanelCadence: FixedPanelCadence? = production.fixedPanelSourceRate >= 35
            && effectivePlan.mode == .fixedRefresh && effectivePlan.usesDisplayAlignedPairCadence
            ? FixedPanelCadence(
                displayGeneration: effectivePlan.displayGeneration,
                sourceRate: production.fixedPanelSourceRate
            ) : nil
        if realBelongsToSubmittedPair, effectivePlan.useTimedPresentation, let gate {
            // Prepare the composite early and hold the command buffer's
            // completion at the real member's midpoint deadline.
            commandBuffer.encodeWaitForEvent(gate.event, value: gate.eventValue)
            if let presentationTimingCapture, let timingPool {
                presentationTimingMarkersValid = presentationTimingMarkersValid
                    && timingPool.encodeMarker(
                        presentationTimingCapture,
                        commandBuffer: commandBuffer,
                        sampleIndex: 3,
                        atStart: true
                    )
                presentationTimingHasMidpointWait = true
            }
        }
        if !generated,
           let realPresentationFence,
           realPresentationFenceValue > 0 {
            // The fence follows both the UI composite and the midpoint wait.
            // It is deliberately before present so the next producer can be
            // queued without waiting for a CPU completion callback, while the
            // GPU still preserves the exact last read of this slot.
            commandBuffer.encodeSignalEvent(
                realPresentationFence,
                value: realPresentationFenceValue
            )
        }
        // Presentation registration is irreversible for drawable ownership.
        // Finish every fallible check before registering it, then commit
        // exactly once; abandoned encodings must never own a present.
        func registerPresentationForCommit() {
            promotionScheduler.present(
                commandBuffer: commandBuffer,
                drawable: drawable,
                kind: generated ? .generated
                    : (realBelongsToSubmittedPair ? .interpolatedReal : .realOnly),
                plan: effectivePlan,
                phase: phase,
                onPresented: { [weak self] feedback in
                    if !generated {
                        MetallumFiRealAudit.record("callback", frame: production.frame, time: feedback.presentedTimeSeconds)
                    }
                    if !generated, let self, Self.probeOpticalInputs {
                        self.runtimeImageProbe.noteRealFeedback(
                            frame: production.frame.frameId, epoch: submittedProductionEpoch,
                            time: feedback.presentedTimeSeconds,
                            valid: feedback.currentGeneration && feedback.validTimestamp
                        )
                    }
                    if let self, Self.probeOpticalInputs, self.runtimeImageProbe.contains(ticket: ticket) {
                        NSLog("[metallum] FI_IMAGE_PROBE_PRESENTED ticket=%llu frame_id=%llu epoch=%llu kind=%@ presented_time_seconds=%.9f observed_monotonic_ns=%llu current_display_generation=%@ tracked_presentation=%@",
                              ticket, production.frame.frameId, submittedProductionEpoch, generated ? "generated" : "real",
                              feedback.presentedTimeSeconds, MetallumMonotonicClock.nowNanoseconds(),
                              feedback.currentGeneration ? "true" : "false", feedback.trackedPresentation ? "true" : "false")
                    }
                    if let phase {
                        let target = generated ? phase.generated : phase.real
                        MetallumFrameInterpolationTelemetry.shared.recordBoundedDiagnostic(
                            "phase-feedback-probe",
                            message: "FI_PHASE_FEEDBACK ticket=\(ticket) generated=\(generated) target=\(target) actual=\(feedback.presentedTimeSeconds)", limit: 48
                        )
                    }
                    self?.observeProductionOnGlass(
                        feedback,
                        ticket: ticket,
                        generated: generated,
                        sourceReadyTimestampNanoseconds: sourceReadyTimestampNanoseconds,
                        submissionEpoch: submittedProductionEpoch,
                        midpointDeadlineNanoseconds: midpointDeadlineNanoseconds,
                        fixedPanelCadence: fixedPanelCadence
                    )
                }
            )
            commandBuffer.addCompletedHandler { [weak self, timingPool, presentationTimingCapture, presentationTimingMarkersValid, presentationTimingHasMidpointWait] buffer in
                defer {
                    if let presentationTimingCapture {
                        timingPool?.releaseAfterCommandBufferCompletion(
                            presentationTimingCapture,
                            succeeded: buffer.status == .completed && buffer.error == nil
                        )
                    }
                }
                // This completion is the resource/commit frontier: after it, this
                // composite no longer reads a slot, so the next source may advance
                // history. CAMetalLayer alone owns drawable-pool availability;
                // on-glass callbacks are telemetry, never coordinator admission.
                let succeeded = buffer.status == .completed && buffer.error == nil
                if generated && !succeeded
                        && (buffer.status == .error || buffer.error != nil) {
                    MetallumFrameInterpolationTelemetry.shared.recordGeneratedPresenterGpuFailure()
                }
                if succeeded, let presentationTimingCapture {
                    if presentationTimingMarkersValid,
                       let resolved = timingPool?.resolve(presentationTimingCapture),
                       let breakdown = resolved.presenterBreakdown(
                           hasMidpointWait: presentationTimingHasMidpointWait
                       ) {
                        MetallumFrameInterpolationTelemetry.shared.recordPresenterGpuTiming(
                            executionNanoseconds: breakdown.executionNanoseconds,
                            readyWaitNanoseconds: breakdown.readyWaitNanoseconds,
                            midpointWaitNanoseconds: breakdown.midpointWaitNanoseconds,
                            fullSpanSeconds: buffer.gpuEndTime - buffer.gpuStartTime
                        )
                    } else {
                        MetallumFrameInterpolationTelemetry.shared.recordGpuTimingProbeMiss()
                    }
                }
                if generated {
                    self?.finishProductionPresentationCommandBuffer()
                    completion(succeeded ? .presented : .failed)
                } else {
                    self?.completeProductionRealPresentationCommandBuffer(
                        ticket,
                        succeeded: succeeded
                    )
                }
            }
            if !generated {
                // Attach reporting after the mandatory member's resource completion handler.
                metallum_recordManagedRealPresentationTiming(
                    commandBuffer,
                    renderWidth: key.inputWidth,
                    renderHeight: key.inputHeight,
                    displayWidth: key.drawableWidth,
                    displayHeight: key.drawableHeight,
                    outputMode: production.outputMode,
                    sourceEncoding: production.sourceEncoding,
                    diagnosticPattern: production.diagnosticPattern != 0,
                    hdrStrength: production.hdrStrength,
                    bloomStrength: production.bloomStrength,
                    currentHeadroom: production.currentHeadroom,
                    displaySyncEnabled: layer.displaySyncEnabled
                )
            }
        }
        if generated {
            state.lock()
            guard productionOnGlassHealth.allowsGeneratedPresentation,
                  let pending = tickets[ticket] else {
                state.unlock()
                completion(.failed)
                return false
            }
            let inputCurrent = pending.productionEpoch == resetEpoch
                && !pending.generatedPresentationSuppressed
            updateProductionAdmissionPhaseLocked(ticket, .generatedCommit)
            state.unlock()
            switch Self.generatedPlanDisposition(
                inputCurrent: inputCurrent,
                validation: promotionScheduler.validationStatus(for: production.pacingPlan)
            ) {
            case .proceed:
                break
            case .dropOptionalGenerated:
                MetallumFrameInterpolationTelemetry.shared.recordProductionStalePacingPlanDrop()
                completion(.dropped)
                return false
            case .inputHistoryInvalid:
                completion(.failed)
                return false
            case .schedulerUnavailable:
                markProductionDiscontinuity()
                completion(.failed)
                return false
            }
            state.lock()
            guard productionOnGlassHealth.allowsGeneratedPresentation,
                  let pending = tickets[ticket],
                  pending.productionEpoch == resetEpoch,
                  !pending.generatedPresentationSuppressed else {
                state.unlock()
                completion(.failed)
                return false
            }
            let generatedLockedCheckNowNanoseconds = MetallumMonotonicClock.nowNanoseconds()
            guard let generatedDeadlineNanoseconds,
                  Self.productionGeneratedDispatchIsOnTime(
                      readyNanoseconds: interpolationReadyTimestampNanoseconds,
                      nowNanoseconds: generatedLockedCheckNowNanoseconds,
                      deadlineNanoseconds: generatedDeadlineNanoseconds
                  ) else {
                state.unlock()
                recordProductionGeneratedDeadlineMiss(ticket: ticket, stage: .encodeOrCommit)
                completion(.dropped)
                return false
            }
            activePresentationCommandBuffers += 1
            pending.generatedPresentationSubmitted = true
            if Self.presentationTraceEnabled {
                // Refresh the pending marker after plan validation. Exact
                // API brackets are published together only after return.
                pending.presentationTrace.generatedCommitPendingNs = MetallumMonotonicClock.nowNanoseconds()
            }
            state.unlock()
            let generatedCommitNowNanoseconds = MetallumMonotonicClock.nowNanoseconds()
            guard phase.map({ $0.generated > CACurrentMediaTime() + 0.001 }) ?? true,
                  Self.productionGeneratedDispatchIsOnTime(
                      readyNanoseconds: interpolationReadyTimestampNanoseconds,
                      nowNanoseconds: generatedCommitNowNanoseconds,
                      deadlineNanoseconds: generatedDeadlineNanoseconds
                  ) else {
                state.lock()
                activePresentationCommandBuffers = max(activePresentationCommandBuffers - 1, 0)
                tickets[ticket]?.generatedPresentationSubmitted = false
                state.broadcast()
                state.unlock()
                recordProductionGeneratedDeadlineMiss(ticket: ticket, stage: .encodeOrCommit)
                completion(.dropped)
                return false
            }
            presentationTimingCaptureTransferred = presentationTimingCapture != nil
            registerPresentationForCommit()
            let commitCallStartedNs = Self.presentationTraceEnabled
                ? MetallumMonotonicClock.nowNanoseconds() : 0
            commandBuffer.commit()
            let commitCallReturnedNs = Self.presentationTraceEnabled
                ? MetallumMonotonicClock.nowNanoseconds() : 0
            state.lock()
            if Self.presentationTraceEnabled {
                tickets[ticket]?.presentationTrace.generatedCommitEnterNs = commitCallStartedNs
                tickets[ticket]?.presentationTrace.generatedCommitReturnNs = commitCallReturnedNs
            }
            updateProductionAdmissionPhaseLocked(ticket, .generatedSubmitted)
            state.unlock()
        } else {
            state.lock()
            guard let pending = tickets[ticket],
                  !pending.realPresentationCommitInProgress,
                  !pending.realPresentationCompletionFinalized else {
                state.unlock()
                completion(.failed)
                return false
            }
            activePresentationCommandBuffers += 1
            pending.realPresentationCommitInProgress = true
            updateProductionAdmissionPhaseLocked(ticket, .realCommit)
            pending.deferredRealPresentationCompletionSucceeded = nil
            pending.realPresentationPublicationFailed = false
            state.unlock()

            // Never call into Metal while holding the midpoint scheduler's
            // state lock. A driver-side commit stall otherwise delays the
            // high-priority timer signal and turns a sub-millisecond gate into
            // a missed display interval. Immediate completion is serialized
            // by the per-ticket two-phase state below.
            presentationTimingCaptureTransferred = presentationTimingCapture != nil
            registerPresentationForCommit()
            let commitCallStartedNs = Self.presentationTraceEnabled
                ? MetallumMonotonicClock.nowNanoseconds() : 0
            commandBuffer.commit()
            let commitCallReturnedNs = Self.presentationTraceEnabled
                ? MetallumMonotonicClock.nowNanoseconds() : 0

            var deferredOutcome: (succeeded: Bool, abandoned: Bool)?
            var traceReceipt: PresentationTraceReceipt?
            state.lock()
            if let current = tickets[ticket] {
                if Self.presentationTraceEnabled {
                    current.presentationTrace.realCommitEnterNs = commitCallStartedNs
                    current.presentationTrace.realCommitReturnNs = commitCallReturnedNs
                }
                current.realPresentationCommitInProgress = false
                let published = markProductionRealSubmittedLocked(ticket)
                current.realPresentationPublicationFailed = !published
                if Self.presentationTraceEnabled {
                    if published {
                        current.presentationTrace.realFencePublishedNs = MetallumMonotonicClock.nowNanoseconds()
                    }
                    let firstPairedSample = published && current.generatedPresentationSubmitted
                        && !presentationTracePairedSampleReported
                    if current.presentationTraceRejectionObserved || firstPairedSample {
                        traceReceipt = presentationTraceReceiptLocked(
                            event: current.presentationTraceRejectionObserved
                                ? "real_commit_resolved" : "paired_sample",
                            cause: published ? "fence_published" : "fence_publication_failed",
                            ticketID: ticket
                        )
                        current.presentationTraceRejectionObserved = false
                        if firstPairedSample { presentationTracePairedSampleReported = true }
                    }
                }
                if let deferredSucceeded = current.deferredRealPresentationCompletionSucceeded {
                    current.deferredRealPresentationCompletionSucceeded = nil
                    deferredOutcome = claimProductionRealPresentationCompletionLocked(
                        current,
                        ticket: ticket,
                        succeeded: deferredSucceeded && published
                    )
                }
            }
            state.unlock()
            // Replay scheduling after the post-commit fence publication. The
            // next pair is serialized by this worker and CAMetalLayer's pool.
            schedulerWake.signal()
            tryScheduleProductionPresentation()
            if let deferredOutcome {
                finalizeProductionRealPresentationCompletion(
                    ticket,
                    succeeded: deferredOutcome.succeeded,
                    abandoned: deferredOutcome.abandoned
                )
            }
            emitPresentationTrace(traceReceipt)
        }
        return true
    }
}
