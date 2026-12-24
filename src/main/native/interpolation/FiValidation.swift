import Foundation
import Metal
import MetalFX
import QuartzCore

extension MetallumFrameInterpolationCoordinator {
    /**
     * Stage-8 validates both composite outputs without adding their
     * display-sized targets to every production ring slot.  This path is
     * native-test-only, and UiCompositeWork retains the two targets through
     * command-buffer completion so they cannot be released early.
     */
    private func makeValidationUiCompositeWork(
        slot: Int,
        resources: Slot
    ) -> UiCompositeWork? {
        let descriptor = MTLTextureDescriptor.texture2DDescriptor(
            pixelFormat: key.pixelFormat,
            width: key.width,
            height: key.height,
            mipmapped: false
        )
        descriptor.storageMode = .private
        descriptor.usage = [.shaderRead, .renderTarget]
        guard let generatedWorld = resources.generatedColor,
              let generatedTarget = device.makeTexture(descriptor: descriptor),
              let realTarget = device.makeTexture(descriptor: descriptor) else {
            return nil
        }
        generatedTarget.label = "Metallum FI validation generated UI composite"
        realTarget.label = "Metallum FI validation real UI composite"
        return UiCompositeWork(
            slot: slot,
            resources: resources,
            generatedWorld: generatedWorld,
            generatedTarget: generatedTarget,
            realTarget: realTarget
        )
    }

    /**
     * Native-only stage-6 encoder used by the validation harness.  It exercises
     * the exact descriptor usages and per-frame MetalFX contract independently
     * of the Java production admission path.
     */
    func encodeValidationFrame(resetHistory: Bool, fieldOfView: Float) -> TicketStatus {
        state.lock()
        guard !shuttingDown, acceptingFrames else {
            state.unlock()
            return .bypassDisabled
        }
        guard #available(macOS 26.0, *),
              let interpolator = interpolator as? MTLFXFrameInterpolator,
              let queue = renderQueue else {
            reasonCounters.record(.bypassUnsupported)
            state.unlock()
            return .bypassUnsupported
        }
        guard fieldOfView.isFinite, fieldOfView > 0.0, fieldOfView < 180.0 else {
            reasonCounters.record(.bypassInputContract)
            state.unlock()
            return .bypassInputContract
        }
        if resetHistory {
            resetInterpolationHistoryLocked()
            reasonCounters.reset += 1
        }
        let current = nextHistorySlot
        nextHistorySlot = (nextHistorySlot + 1) % Self.ringSize
        switch historyState {
        case .primingFirst:
            primedPreviousSlot = current
            historyState = .primingSecond
            reasonCounters.record(.bypassPriming)
            state.unlock()
            return .bypassPriming
        case .primingSecond:
            primedPreviousSlot = current
            historyState = .active
            reasonCounters.record(.bypassPriming)
            state.unlock()
            return .bypassPriming
        case .active:
            guard let previous = previousEncodedSlot ?? primedPreviousSlot,
                  previous != current,
                  let depth = slots[current].depth,
                  let motion = slots[current].motion,
                  let output = slots[current].generatedColor else {
                reasonCounters.record(.bypassInputContract)
                state.unlock()
                return .bypassInputContract
            }
            let currentColor = slots[current].realColor
            let previousColor = slots[previous].realColor
            let resetForFirstEncode = previousEncodedSlot == nil
            state.unlock()

            guard let commandBuffer = queue.makeCommandBuffer() else {
                return .transientFailure
            }
            guard clearValidationInputs(
                commandBuffer: commandBuffer,
                color: currentColor,
                depth: depth,
                motion: motion
            ) else {
                return .transientFailure
            }
            interpolator.colorTexture = currentColor
            interpolator.prevColorTexture = previousColor
            interpolator.depthTexture = depth
            interpolator.motionTexture = motion
            interpolator.outputTexture = output
            // This deterministic value is confined to the native test path.
            // The production path will use coordinator acceptance timestamps.
            interpolator.deltaTime = 1.0 / 60.0
            interpolator.nearPlane = 0.05
            interpolator.farPlane = 1_000.0
            interpolator.fieldOfView = fieldOfView
            interpolator.aspectRatio = Float(key.width) / Float(key.height)
            interpolator.jitterOffsetX = 0.0
            interpolator.jitterOffsetY = 0.0
            interpolator.motionVectorScaleX = 1.0
            interpolator.motionVectorScaleY = 1.0
            interpolator.isDepthReversed = true
            interpolator.shouldResetHistory = resetForFirstEncode
            interpolator.encode(commandBuffer: commandBuffer)
            commandBuffer.commit()
            commandBuffer.waitUntilCompleted()
            guard commandBuffer.status == .completed, commandBuffer.error == nil else {
                return .transientFailure
            }

            state.lock()
            previousEncodedSlot = current
            reasonCounters.encoded += 1
            state.unlock()
            return .prepared
        }
    }

    private func clearValidationInputs(
        commandBuffer: MTLCommandBuffer,
        color: MTLTexture,
        depth: MTLTexture,
        motion: MTLTexture
    ) -> Bool {
        let descriptor = MTLRenderPassDescriptor()
        descriptor.colorAttachments[0].texture = color
        descriptor.colorAttachments[0].loadAction = .clear
        descriptor.colorAttachments[0].storeAction = .store
        descriptor.colorAttachments[0].clearColor = MTLClearColorMake(0.25, 0.5, 0.75, 1.0)
        descriptor.colorAttachments[1].texture = motion
        descriptor.colorAttachments[1].loadAction = .clear
        descriptor.colorAttachments[1].storeAction = .store
        descriptor.colorAttachments[1].clearColor = MTLClearColorMake(0.0, 0.0, 0.0, 0.0)
        descriptor.depthAttachment.texture = depth
        descriptor.depthAttachment.loadAction = .clear
        descriptor.depthAttachment.storeAction = .store
        descriptor.depthAttachment.clearDepth = 0.0
        guard let encoder = commandBuffer.makeRenderCommandEncoder(descriptor: descriptor) else {
            return false
        }
        encoder.endEncoding()
        return true
    }
}

extension MetallumFrameInterpolationCoordinator {
    func nativeTextureAllocationCount() -> Int {
        state.lock()
        defer { state.unlock() }
        return textureAllocationCount
    }

    func nativeResetEpoch() -> UInt64 {
        state.lock()
        defer { state.unlock() }
        return resetEpoch
    }

    func nativeStage6Counter(_ kind: Int) -> Int {
        state.lock()
        defer { state.unlock() }
        switch kind {
        case 0: return reasonCounters.priming
        case 1: return reasonCounters.unsupported
        case 2: return reasonCounters.inputContract
        case 3: return reasonCounters.reset
        case 4: return reasonCounters.encoded
        default: return 0
        }
    }

    /**
     * Stage-8 native validation path.  It encodes the exact same SDR-UI
     * composite twice: once for generated world color and once for real world
     * color.  The work item holds the UI until the completion handler releases
     * both outputs, rather than releasing it at renderer-command completion.
     *
     * This does not acquire a drawable.  Production drawable ownership and
     * admission remain deliberately deferred to stage 9.
     */
    func encodeSharedUiCompositeValidation(
        outputMode: Int32,
        currentHeadroom: Float
    ) -> TicketStatus {
        guard (0...2).contains(outputMode),
              currentHeadroom.isFinite,
              currentHeadroom >= 1.0,
              currentHeadroom <= 8.0 else {
            return .bypassInputContract
        }

        state.lock()
        guard acceptingFrames, !shuttingDown,
              pendingUiCompositeWork == nil,
              let queue = presentationQueue,
              let slot = slots.prefix(Self.ringSize).firstIndex(where: { $0.state == .free }) else {
            state.unlock()
            return .bypassBackpressure
        }
        guard let work = makeValidationUiCompositeWork(
            slot: slot,
            resources: slots[slot]
        ) else {
            state.unlock()
            return .transientFailure
        }
        slots[slot].state = .realFrameReserved
        pendingRealFrames += 1
        pendingUiCompositeWork = work
        state.unlock()

        guard let commandBuffer = queue.makeCommandBuffer(),
              clearUiCompositeInputs(commandBuffer: commandBuffer, work: work),
              metallum_encodeUIComposite(
                commandBuffer,
                work.generatedTarget,
                work.generatedWorld,
                work.uiTexture,
                nil,
                outputMode,
                2,
                currentHeadroom,
                1.0,
                0.22,
                0
              ) == 1,
              metallum_encodeUIComposite(
                commandBuffer,
                work.realTarget,
                work.realWorld,
                work.uiTexture,
                nil,
                outputMode,
                2,
                currentHeadroom,
                1.0,
                0.22,
                0
              ) == 1 else {
            discardUiCompositeWork(work)
            return .transientFailure
        }
        commandBuffer.addCompletedHandler { [weak self, work] _ in
            self?.completeUiCompositeWork(work)
        }
        commandBuffer.commit()
        return .prepared
    }

    /**
     * EDR headroom is a present uniform, not a history-compatible value.  A
     * change therefore drains current presentation work and resets history
     * before the next pair can be admitted.  Pixel-format changes still need
     * a new immutable coordinator key (and thus a full recreate).
     */
    func updatePresentationHeadroom(
        _ newHeadroom: Float,
        timeoutNanoseconds: UInt64
    ) -> LifecycleStatus {
        guard newHeadroom.isFinite, newHeadroom >= 1.0, newHeadroom <= 8.0 else {
            return .invalidContext
        }
        state.lock()
        let changed = abs(presentationHeadroom - newHeadroom) > 0.0001
        state.unlock()
        guard changed else {
            return key.isDrawableSized ? .ready : .suspendedZeroSize
        }
        let resetStatus = reset(after: timeoutNanoseconds)
        guard resetStatus == .ready || resetStatus == .suspendedZeroSize else {
            return resetStatus
        }
        state.lock()
        presentationHeadroom = newHeadroom
        reasonCounters.reset += 1
        state.unlock()
        return resetStatus
    }

    func nativeStage8Counter(_ kind: Int) -> Int {
        state.lock()
        defer { state.unlock() }
        switch kind {
        case 0: return sharedUiCompositeEncodes
        case 1: return pendingUiCompositeWork == nil ? 0 : 1
        case 2: return reasonCounters.reset
        default: return 0
        }
    }

    private func clearUiCompositeInputs(
        commandBuffer: MTLCommandBuffer,
        work: UiCompositeWork
    ) -> Bool {
        let clearTargets: [(MTLTexture, MTLClearColor)] = [
            (work.generatedWorld, MTLClearColorMake(0.20, 0.45, 1.25, 1.0)),
            (work.realWorld, MTLClearColorMake(0.30, 0.55, 1.50, 1.0)),
            // Transparent UI proves that both paths preserve world color;
            // live proof covers text and overlays once admission is enabled.
            (work.uiTexture, MTLClearColorMake(0.0, 0.0, 0.0, 0.0))
        ]
        for (texture, color) in clearTargets {
            let descriptor = MTLRenderPassDescriptor()
            descriptor.colorAttachments[0].texture = texture
            descriptor.colorAttachments[0].loadAction = .clear
            descriptor.colorAttachments[0].storeAction = .store
            descriptor.colorAttachments[0].clearColor = color
            guard let encoder = commandBuffer.makeRenderCommandEncoder(descriptor: descriptor) else {
                return false
            }
            encoder.endEncoding()
        }
        return true
    }

    private func completeUiCompositeWork(_ work: UiCompositeWork) {
        state.lock()
        defer { state.unlock() }
        guard pendingUiCompositeWork === work else { return }
        pendingUiCompositeWork = nil
        sharedUiCompositeEncodes += 2
        releaseSlotLocked(work.slot)
    }

    private func discardUiCompositeWork(_ work: UiCompositeWork) {
        state.lock()
        defer { state.unlock() }
        guard pendingUiCompositeWork === work else { return }
        pendingUiCompositeWork = nil
        releaseSlotLocked(work.slot)
    }

    /**
     * Stage-7-only scheduler input.  It is deliberately internal: no Java
     * render path can call it until the Stage-8 drawable/UI composite is ready.
     * The caller supplies absolute monotonic deadlines for generated N-1/2 and
     * real N.  There can be at most one queued pair, which bounds latency and
     * ensures a late generated frame never holds a following real frame.
     */
    func enqueueSyntheticPresentationPair(
        generatedDeadlineNanoseconds: UInt64,
        realDeadlineNanoseconds: UInt64
    ) -> TicketStatus {
        guard generatedDeadlineNanoseconds < realDeadlineNanoseconds else {
            return .bypassInputContract
        }
        state.lock()
        guard !shuttingDown, acceptingFrames else {
            state.unlock()
            return .bypassDisabled
        }
        guard pacingWork == nil, pendingPacingWorks == 0 else {
            MetallumFrameInterpolationTelemetry.shared.recordBackpressureDrop()
            state.unlock()
            return .bypassBackpressure
        }
        guard nextPresentationID <= UInt64.max - 1 else {
            state.unlock()
            return .fatalForGeneration
        }
        let work = PacingWork(
            epoch: resetEpoch,
            generatedPresentationID: nextPresentationID,
            realPresentationID: nextPresentationID + 1,
            generatedDeadlineNanoseconds: generatedDeadlineNanoseconds,
            realDeadlineNanoseconds: realDeadlineNanoseconds
        )
        nextPresentationID += 2
        pacingWork = work
        pendingPacingWorks = 1
        MetallumFrameInterpolationTelemetry.shared.recordAcceptedPair()
        state.unlock()
        schedulerWake.signal()
        return .prepared
    }

    func nativeStage7Counter(_ kind: Int) -> Int {
        state.lock()
        defer { state.unlock() }
        switch kind {
        case 0: return pacingRecords.count
        case 1: return droppedGeneratedLate
        case 2: return maximumPacingHistogramBuckets
        case 3: return lastPresentationID > Int.max ? Int.max : Int(lastPresentationID)
        default: return 0
        }
    }

    func nativeStage7InvariantsHold() -> Bool {
        state.lock()
        defer { state.unlock() }
        var priorRecordID: UInt64?
        var priorVisibleID: UInt64 = 0
        var expectingRealAfter: UInt64?
        for record in pacingRecords {
            if let priorRecordID, record.presentationID != priorRecordID + 1 {
                return false
            }
            priorRecordID = record.presentationID
            if let expected = expectingRealAfter {
                guard record.kind == .real, record.presentationID == expected else { return false }
                expectingRealAfter = nil
            } else {
                guard record.kind == .generated || record.kind == .droppedGeneratedLate else { return false }
                expectingRealAfter = record.presentationID + 1
            }
            if record.kind != .droppedGeneratedLate {
                guard record.presentationID > priorVisibleID else { return false }
                priorVisibleID = record.presentationID
            }
        }
        return expectingRealAfter == nil && priorVisibleID == lastPresentationID
    }

    private func recordPacingLocked(
        _ kind: PacingRecordKind,
        presentationID: UInt64,
        timestampNanoseconds: UInt64
    ) {
        // A dropped generated frame is an accounting event rather than a
        // presentation, so it must not advance the visible ID sequence.
        if kind != .droppedGeneratedLate {
            precondition(presentationID > lastPresentationID,
                         "Frame-interpolation presentation IDs must be strictly increasing")
            lastPresentationID = presentationID
            // The pacing worker publishes a monotonically increasing shared
            // event value.  Stage 8 will move this signal behind the actual
            // drawable composite command buffer; keeping the event contract
            // here prevents a second unsynchronised presenter from appearing.
            completionEvent?.signaledValue = presentationID
            if kind == .generated {
                MetallumFrameInterpolationTelemetry.shared.recordGeneratedPresentation()
            } else {
                MetallumFrameInterpolationTelemetry.shared.recordRealPresentation()
            }
        } else {
            MetallumFrameInterpolationTelemetry.shared.recordLateGeneratedDrop()
        }
        pacingRecords.append(PacingRecord(
            presentationID: presentationID,
            kind: kind,
            timestampNanoseconds: timestampNanoseconds
        ))
        if pacingRecords.count > 128 {
            pacingRecords.removeFirst(pacingRecords.count - 128)
        }
        updatePacingHistogramLocked()
    }

    private func updatePacingHistogramLocked() {
        var buckets = Set<UInt64>()
        var previous: UInt64?
        for record in pacingRecords where record.kind != .droppedGeneratedLate {
            if let previous, record.timestampNanoseconds > previous {
                // 0.5 ms quantization makes this a cadence diagnostic rather
                // than a measurement of scheduler wake-up jitter.
                let interval = record.timestampNanoseconds - previous
                buckets.insert((interval + 250_000) / 500_000)
            }
            previous = record.timestampNanoseconds
        }
        maximumPacingHistogramBuckets = max(maximumPacingHistogramBuckets, buckets.count)
        MetallumFrameInterpolationTelemetry.shared.recordHistogramBuckets(buckets.count)
    }

    private func waitForPacingDeadline(_ deadlineNanoseconds: UInt64, epoch: UInt64) -> Bool {
        while true {
            let now = MetallumMonotonicClock.nowNanoseconds()
            if now >= deadlineNanoseconds {
                return true
            }
            _ = precisionDeadlineTimer.wait(untilNanoseconds: deadlineNanoseconds)
            state.lock()
            let shouldStop = shuttingDown || resetEpoch != epoch || pacingWork == nil
            state.unlock()
            if shouldStop {
                return false
            }
        }
    }

    private func finishPacingWorkLocked() {
        pacingWork = nil
        pendingPacingWorks = 0
        state.broadcast()
    }

    static func currentToPreviousMotion(
        currentPixel: SIMD2<Float>,
        previousPixel: SIMD2<Float>
    ) -> SIMD2<Float> {
        previousPixel - currentPixel
    }

    /**
     * Timer-only companion to the drawable-owning PresentThread.
     *
     * It performs no Metal encoding and allocates no per-frame timer.  Its one
     * bounded work slot is safe because the following production turn cannot
     * reserve a gate until the current one has been signaled and cleared.
     */
    func runProductionPacingScheduler() {
        Thread.current.threadPriority = 1.0
        productionPacingStarted.signal()
        while true {
            productionPacingWake.wait()
            while true {
                state.lock()
                if shuttingDown {
                    let pending = productionMidpointSignal
                    productionMidpointSignal = nil
                    let event = realPresentGate
                    if let pending, let event {
                        event.signaledValue = max(event.signaledValue, pending.eventValue)
                    }
                    state.broadcast()
                    state.unlock()
                    // Never strand a committed mandatory-real CB behind an
                    // unsignaled event during teardown.
                    productionPacingStopped.signal()
                    return
                }
                guard let signal = productionMidpointSignal,
                      let event = realPresentGate else {
                    state.unlock()
                    break
                }
                state.unlock()

                _ = productionDeadlineTimer.wait(
                    untilNanoseconds: signal.deadlineNanoseconds
                )
                var releasedGateLatenessNanoseconds: UInt64?
                state.lock()
                if let current = productionMidpointSignal,
                   current.ticket == signal.ticket,
                   current.eventValue == signal.eventValue {
                    event.signaledValue = max(event.signaledValue, signal.eventValue)
                    // Measure the actual CPU signal frontier, including any
                    // contention while reacquiring coordinator state after the
                    // timer fired. Sampling before `state.lock()` hid exactly
                    // the commit/publication contention this diagnostic is
                    // intended to expose.
                    let releasedAtNanoseconds = MetallumMonotonicClock.nowNanoseconds()
                    productionMidpointSignal = nil
                    releasedGateLatenessNanoseconds = releasedAtNanoseconds
                        > signal.deadlineNanoseconds
                        ? releasedAtNanoseconds - signal.deadlineNanoseconds : 0
                }
                state.broadcast()
                state.unlock()
                if let releasedGateLatenessNanoseconds {
                    MetallumFrameInterpolationTelemetry.shared.recordProductionGateRelease(
                        latenessNanoseconds: releasedGateLatenessNanoseconds
                    )
                }
                // Real submission may have released the presentation turn
                // before this gate cleared. Reconsider an already-ready N+1
                // directly; merely waking the worker would not create work.
                tryScheduleProductionPresentation()
            }
        }
    }

    func runPresentationScheduler() {
        Thread.current.threadPriority = 1.0
        schedulerStarted.signal()
        while true {
            if let deadline = nextPresentationWatchdogDeadline() {
                let now = MetallumMonotonicClock.nowNanoseconds()
                if deadline > now {
                    let waitNanoseconds = min(deadline - now, UInt64(Int.max))
                    _ = schedulerWake.wait(timeout: .now() + .nanoseconds(Int(waitNanoseconds)))
                }
            } else {
                schedulerWake.wait()
            }
            expirePresentationWatchdogs()
            while true {
                state.lock()
                let shouldStop = shuttingDown
                let productionWork = productionPacingWork
                if productionWork != nil {
                    productionPacingWork = nil
                }
                let work = productionWork == nil ? pacingWork : nil
                state.unlock()
                if shouldStop {
                    schedulerStopped.signal()
                    return
                }
                if let productionWork {
                    autoreleasepool {
                        runProductionPresentation(productionWork)
                    }
                    continue
                }
                guard let work else { break }

                let generatedOnTime = waitForPacingDeadline(
                    work.generatedDeadlineNanoseconds,
                    epoch: work.epoch
                )
                state.lock()
                guard !shuttingDown, resetEpoch == work.epoch, pacingWork?.generatedPresentationID
                        == work.generatedPresentationID else {
                    if pacingWork != nil { finishPacingWorkLocked() }
                    state.unlock()
                    continue
                }
                let generatedLate = !generatedOnTime
                    || MetallumMonotonicClock.nowNanoseconds()
                        > work.generatedDeadlineNanoseconds + Self.generatedLatenessToleranceNanoseconds
                if generatedLate {
                    droppedGeneratedLate += 1
                    MetallumFrameInterpolationTelemetry.shared.recordGeneratedDeadlineMiss(.syntheticPacing)
                    recordPacingLocked(
                        .droppedGeneratedLate,
                        presentationID: work.generatedPresentationID,
                        timestampNanoseconds: MetallumMonotonicClock.nowNanoseconds()
                    )
                } else {
                    recordPacingLocked(
                        .generated,
                        presentationID: work.generatedPresentationID,
                        timestampNanoseconds: MetallumMonotonicClock.nowNanoseconds()
                    )
                }
                state.unlock()

                guard waitForPacingDeadline(work.realDeadlineNanoseconds, epoch: work.epoch) else {
                    state.lock()
                    if pacingWork != nil { finishPacingWorkLocked() }
                    state.unlock()
                    continue
                }
                state.lock()
                guard !shuttingDown, resetEpoch == work.epoch, pacingWork?.realPresentationID
                        == work.realPresentationID else {
                    if pacingWork != nil { finishPacingWorkLocked() }
                    state.unlock()
                    continue
                }
                // A real frame is never dropped here.  It is the fail-open
                // member of every accepted pair, even after a late generated.
                recordPacingLocked(
                    .real,
                    presentationID: work.realPresentationID,
                    timestampNanoseconds: MetallumMonotonicClock.nowNanoseconds()
                )
                finishPacingWorkLocked()
                state.unlock()
            }
        }
    }
}
