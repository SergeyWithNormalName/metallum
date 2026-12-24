import Foundation
import Metal
import MetalFX
import QuartzCore

extension MetallumFrameInterpolationCoordinator {
    func encodeProductionInterpolation(ticket: UInt64, previousSlot: Int) -> Bool {
        guard #available(macOS 26.0, *) else {
            return false
        }
        state.lock()
        guard !shuttingDown,
              let pending = tickets[ticket],
              let production = pending.production,
              slots.indices.contains(previousSlot),
              slots[previousSlot].state != .free,
              fiReaderLeases.indices.contains(previousSlot),
              fiReaderLeases[previousSlot] > 0,
              pending.fiEnqueued,
              hasConfiguredInterpolation,
              let interpolationReadyEvent = interpolationReadyEvent else {
            state.unlock()
            return false
        }
        let currentSlot = pending.slot
        let currentColor = slots[currentSlot].realColor
        let previousColor = slots[previousSlot].realColor
        guard let generatedColor = slots[currentSlot].generatedColor else {
            state.unlock()
            return false
        }
        let currentSource = slots[currentSlot].productionSource
        let previousSource = slots[previousSlot].productionSource
        let lastEncodedSource = productionLastEncodedSource
        let currentSlotEpoch = slots[currentSlot].ownershipEpoch
        let previousSlotEpoch = slots[previousSlot].ownershipEpoch
        let currentProductionEpoch = slots[currentSlot].productionEpoch
        let previousProductionEpoch = slots[previousSlot].productionEpoch
        let depth: MTLTexture
        let motion: MTLTexture
        if key.borrowsProducerInputs {
            depth = production.inputDepth
            motion = production.inputMotion
        } else {
            guard let slotDepth = slots[currentSlot].depth,
                  let slotMotion = slots[currentSlot].motion else {
                state.unlock()
                return false
            }
            depth = slotDepth
            motion = slotMotion
        }
        let interpolationReadyEventValue = pending.interpolationReadyEventValue
        let previousWasLastEncodedSource = previousSource.flatMap { source in
            lastEncodedSource?.matches(source)
        } ?? false
        let resetsInterpolator = productionInterpolatorNeedsReset
            || !previousWasLastEncodedSource
        let ticketProductionEpoch = pending.productionEpoch
        let coordinatorResetEpoch = resetEpoch
        let frame = production.frame
        let pairIdentityValid = currentSource?.matches(frame) == true
            && previousSource?.isImmediatePredecessor(of: frame) == true
            && currentSlot != previousSlot
            && currentProductionEpoch == ticketProductionEpoch
            && previousProductionEpoch == ticketProductionEpoch
            && ticketProductionEpoch == coordinatorResetEpoch
        let pairCadenceValid = production.sourceDeltaSeconds.isFinite
            && production.sourceDeltaSeconds
                >= MetallumExtendedProMotionScheduler.minimumInterpolationSourceInterval
            && production.sourceDeltaSeconds
                <= MetallumExtendedProMotionScheduler.maximumInterpolationSourceSampleInterval
        let pairTextureContractValid = currentColor.width == key.worldWidth
            && currentColor.height == key.worldHeight
            && previousColor.width == key.worldWidth
            && previousColor.height == key.worldHeight
            && generatedColor.width == key.worldWidth
            && generatedColor.height == key.worldHeight
            && currentColor.pixelFormat == previousColor.pixelFormat
            && currentColor.pixelFormat == generatedColor.pixelFormat
            && depth.width == key.inputWidth
            && depth.height == key.inputHeight
            && depth.pixelFormat == .depth32Float
            && motion.width == key.inputWidth
            && motion.height == key.inputHeight
            && motion.pixelFormat == .rg16Float
        let pairInputsValid = pairIdentityValid && pairCadenceValid && pairTextureContractValid
        guard pairInputsValid else {
            state.unlock()
            return false
        }
        let pairQualified = pairInputsValid
            && frame.resetMask == 0
            && !resetsInterpolator
            && previousWasLastEncodedSource
        pending.fiPairQualified = pairQualified
        pending.generatedPresentationEncoded = production.allowsInterpolation && pairQualified
        let verticalProjectionScale = abs(frame.currentUnjitteredProjection.columns.1.y)
        guard verticalProjectionScale.isFinite, verticalProjectionScale > 0.0001 else {
            state.unlock()
            return false
        }
        let fieldOfView = Float(2.0 * atan(1.0 / Double(verticalProjectionScale)) * 180.0 / Double.pi)
        // Apple requires FI to follow rendering on the *same* command queue.
        // This method runs synchronously from publish after producer commit,
        // before Java can submit N+1, so this is its queue-ordered continuation.
        // `renderQueue` remains validation-only; a second production queue
        // would race a linked Temporal scaler's mutable input state.
        let producerQueue = pending.commandBuffer.commandQueue
        guard fieldOfView.isFinite, fieldOfView > 1.0, fieldOfView < 179.0,
              let commandBuffer = producerQueue.makeCommandBuffer() else {
            state.unlock()
            return false
        }
        pending.resetsInterpolator = resetsInterpolator
        let deltaSeconds = production.sourceDeltaSeconds
        state.unlock()

        // This FI command buffer is committed synchronously immediately after
        // its producer on the exact same queue. Queue order is the producer
        // dependency; an additional shared-event wait would be redundant and
        // could leave an uncancellable FI job behind a producer that faults
        // before signaling.
        // Reserve image-probe tickets only for qualified generated pairs;
        // priming output is not useful image-quality evidence and must not
        // consume the bounded capture set.
        let probeSelected = pairQualified
            && production.allowsInterpolation
            && runtimeImageProbe.begin(ticket: ticket, frameID: frame.frameId)
        let pairMetadata: [String: Any]?
        if probeSelected {
            func columns(_ matrix: simd_float4x4) -> [[Double]] {
                (0..<4).map { column in (0..<4).map { row in Double(matrix[column][row]) } }
            }
            func point(_ position: SIMD3<Double>) -> [Double] {
                [position.x, position.y, position.z]
            }
            let motionScale = Self.spatialMotionScale(
                displayWidth: key.worldWidth, displayHeight: key.worldHeight,
                renderWidth: key.inputWidth, renderHeight: key.inputHeight
            )
            pairMetadata = [
                "pair_input_identity_valid": pairIdentityValid,
                "pair_cadence_valid": pairCadenceValid,
                "pair_texture_contract_valid": pairTextureContractValid,
                "pair_inputs_valid": pairInputsValid,
                "pair_qualified": pairQualified,
                "priming": !pairQualified,
                "should_present_generated": production.allowsInterpolation && pairQualified,
                "should_reset_history": resetsInterpolator,
                "previous_was_last_encoded_source": previousWasLastEncodedSource,
                "last_encoded_frame_id": lastEncodedSource.map { String($0.frameId) } ?? "missing",
                "current_frame_id": String(frame.frameId),
                "previous_frame_id": previousSource.map { String($0.frameId) } ?? "missing",
                "current_submit_index": String(frame.submitIndex),
                "previous_submit_index": previousSource.map { String($0.submitIndex) } ?? "missing",
                "current_reset_mask": String(frame.resetMask),
                "previous_reset_mask": previousSource.map { String($0.resetMask) } ?? "missing",
                "diagnostic_pattern": production.diagnosticPattern,
                "current_slot": currentSlot,
                "previous_slot": previousSlot,
                "current_slot_ownership_epoch": String(currentSlotEpoch),
                "previous_slot_ownership_epoch": String(previousSlotEpoch),
                "current_production_epoch": String(currentProductionEpoch),
                "previous_production_epoch": String(previousProductionEpoch),
                "ticket_production_epoch": String(ticketProductionEpoch),
                "coordinator_reset_epoch": String(coordinatorResetEpoch),
                "current_renderer_generation": String(frame.rendererGenerationId),
                "previous_renderer_generation": previousSource.map { String($0.rendererGenerationId) } ?? "missing",
                "current_history_generation": String(frame.historyGeneration),
                "previous_history_generation": previousSource.map { String($0.historyGeneration) } ?? "missing",
                "current_render_contract_generation": String(frame.renderContractGenerationId),
                "previous_render_contract_generation": previousSource.map { String($0.renderContractGenerationId) } ?? "missing",
                "current_output_generation": String(frame.outputGenerationId),
                "previous_output_generation": previousSource.map { String($0.outputGenerationId) } ?? "missing",
                "output_width": key.width,
                "output_height": key.height,
                "input_width": key.inputWidth,
                "input_height": key.inputHeight,
                "current_color_texture_id": String(describing: ObjectIdentifier(currentColor)),
                "previous_color_texture_id": String(describing: ObjectIdentifier(previousColor)),
                "generated_color_texture_id": String(describing: ObjectIdentifier(generatedColor)),
                "current_color_texture_label": currentColor.label ?? "",
                "previous_color_texture_label": previousColor.label ?? "",
                "generated_color_texture_label": generatedColor.label ?? "",
                "depth_texture_id": String(describing: ObjectIdentifier(depth)),
                "depth_texture_width": depth.width,
                "depth_texture_height": depth.height,
                "depth_texture_format": String(describing: depth.pixelFormat),
                "depth_texture_label": depth.label ?? "",
                "motion_texture_id": String(describing: ObjectIdentifier(motion)),
                "motion_texture_width": motion.width,
                "motion_texture_height": motion.height,
                "motion_texture_format": String(describing: motion.pixelFormat),
                "motion_texture_label": motion.label ?? "",
                "interpolator_motion_scale_xy": [Double(motionScale.x), Double(motionScale.y)],
                "interpolator_depth_reversed": true,
                "interpolator_near_plane": Double(frame.nearPlane),
                "interpolator_far_plane": Double(frame.farPlane),
                "interpolator_vertical_fov": Double(fieldOfView),
                "interpolator_render_aspect": Double(key.worldWidth) / Double(key.worldHeight),
                "interpolator_jitter_xy": key.usesStandaloneInterpolation ? [0.0, 0.0] : [Double(frame.jitterX), Double(frame.jitterY)],
                "source_temporal_jitter_xy": [Double(frame.jitterX), Double(frame.jitterY)],
                "current_camera_position": point(frame.currentCameraPosition),
                "previous_camera_position": point(frame.previousCameraPosition),
                "current_view_columns": columns(frame.currentView),
                "previous_view_columns": columns(frame.previousView),
                "current_projection_columns": columns(frame.currentProjection),
                "previous_projection_columns": columns(frame.previousProjection),
                "current_unjittered_projection_columns": columns(frame.currentUnjitteredProjection)
            ]
        } else {
            pairMetadata = nil
        }
        if probeSelected {
            runtimeImageProbe.capture(
                texture: previousColor,
                commandBuffer: commandBuffer,
                ticket: ticket,
                frameID: previousSource?.frameId ?? frame.frameId,
                stage: "source-world-lowres-previous",
                kind: "previous-source",
                sourceEncoding: production.sourceEncoding,
                outputMode: production.outputMode,
                headroom: production.currentHeadroom,
                sourceDeltaSeconds: production.sourceDeltaSeconds,
                pairMetadata: pairMetadata
            )
            runtimeImageProbe.capture(
                texture: currentColor,
                commandBuffer: commandBuffer,
                ticket: ticket,
                frameID: frame.frameId,
                stage: "source-world-lowres",
                kind: "real-source",
                sourceEncoding: production.sourceEncoding,
                outputMode: production.outputMode,
                headroom: production.currentHeadroom,
                sourceDeltaSeconds: production.sourceDeltaSeconds,
                pairMetadata: pairMetadata
            )
        }
        if probeSelected && Self.probeOpticalInputs {
            if let previousFrame = previousSource?.frameId {
                runtimeImageProbe.notePreviousFrame(ticket: ticket, frame: previousFrame)
            }
            for (texture, stage) in [(depth, "fi-input-depth"), (motion, "fi-input-motion")] {
                runtimeImageProbe.capture(
                    texture: texture, commandBuffer: commandBuffer, ticket: ticket, frameID: frame.frameId,
                    stage: stage, kind: stage == "fi-input-depth" ? "depth" : "motion", sourceEncoding: production.sourceEncoding,
                    outputMode: production.outputMode, headroom: production.currentHeadroom,
                    sourceDeltaSeconds: production.sourceDeltaSeconds, pairMetadata: pairMetadata
                )
            }
        }
        guard let interpolator = interpolator as? MTLFXFrameInterpolator else { return false }
        interpolator.colorTexture = currentColor
        interpolator.prevColorTexture = previousColor
        interpolator.depthTexture = depth
        interpolator.motionTexture = motion
        interpolator.outputTexture = generatedColor
        interpolator.deltaTime = Float(deltaSeconds)
        interpolator.nearPlane = max(frame.nearPlane, 0.0001)
        interpolator.farPlane = max(frame.farPlane, interpolator.nearPlane + 0.001)
        interpolator.fieldOfView = fieldOfView
        interpolator.aspectRatio = Float(key.worldWidth) / Float(key.worldHeight)
        // Spatial resolve is not jittered. Do not leak a stale Temporal Halton
        // offset into a standalone FI profile.
        interpolator.jitterOffsetX = key.usesStandaloneInterpolation ? 0.0 : frame.jitterX
        interpolator.jitterOffsetY = key.usesStandaloneInterpolation ? 0.0 : frame.jitterY
        if key.usesStandaloneInterpolation {
            let motionScale = Self.spatialMotionScale(
                displayWidth: key.worldWidth, displayHeight: key.worldHeight,
                renderWidth: key.inputWidth, renderHeight: key.inputHeight
            )
            interpolator.motionVectorScaleX = motionScale.x
            interpolator.motionVectorScaleY = motionScale.y
        } else {
            // Linked Fixed Temporal inputs use the scaler's native motion
            // convention; their calibrated MetalFX scale is identity.
            interpolator.motionVectorScaleX = 1.0
            interpolator.motionVectorScaleY = 1.0
        }
#if compiler(>=6.4)
        if key.usesDynamicTemporalInputs, #available(macOS 27.0, *) {
            interpolator.contentWidth = Int(frame.renderWidth)
            interpolator.contentHeight = Int(frame.renderHeight)
        }
#endif
        interpolator.isDepthReversed = true
        interpolator.shouldResetHistory = resetsInterpolator
        interpolator.encode(commandBuffer: commandBuffer)
        runtimeImageProbe.capture(
            texture: generatedColor,
            commandBuffer: commandBuffer,
            ticket: ticket,
            frameID: frame.frameId,
            stage: "fi-generated-world-lowres",
            kind: "generated",
            sourceEncoding: production.sourceEncoding,
            outputMode: production.outputMode,
            headroom: production.currentHeadroom,
            sourceDeltaSeconds: production.sourceDeltaSeconds,
            pairMetadata: pairMetadata
        )
        // Signal only after MetalFX has written the generated world.  The
        // listener starts presentation at this GPU point rather than waiting
        // for the interpolation command buffer completion callback.
        commandBuffer.encodeSignalEvent(
            interpolationReadyEvent,
            value: interpolationReadyEventValue
        )
        interpolationReadyEvent.notify(
            eventListener,
            atValue: interpolationReadyEventValue
        ) { [weak self] _, _ in
            self?.interpolationOutputSignaled(
                ticket: ticket,
                eventValue: interpolationReadyEventValue
            )
        }
        commandBuffer.addCompletedHandler { [weak self] buffer in
            if buffer.status == .completed, buffer.error == nil {
                MetallumFrameInterpolationTelemetry.shared.recordGpuDuration(
                    stage: 1,
                    seconds: buffer.gpuEndTime - buffer.gpuStartTime
                )
            }
            self?.completeProductionFiJob(ticket)
            guard buffer.status == .completed, buffer.error == nil else {
                self?.interpolationFailed(ticket)
                return
            }
        }
        commandBuffer.commit()
        consumeInterpolatorResetAtPublish(ticket)
        state.lock()
        if let pending = tickets[ticket],
           pending.productionEpoch == resetEpoch,
           let encodedSource = slots[currentSlot].productionSource,
           encodedSource.matches(frame) {
            productionLastEncodedSource = encodedSource
        }
        state.unlock()
        MetallumFrameInterpolationTelemetry.shared.recordAcceptedPair()
        if !pairQualified {
            MetallumFrameInterpolationTelemetry.shared.recordPrimingPair()
        }
        return true
    }

    /** The reset bit belongs to the synchronous queue submission, not its callback. */
    private func consumeInterpolatorResetAtPublish(_ ticket: UInt64) {
        state.lock()
        guard let pending = tickets[ticket], pending.resetsInterpolator,
              pending.productionEpoch == resetEpoch else {
            state.unlock()
            return
        }
        productionInterpolatorNeedsReset = false
        state.unlock()
    }

    func completeProductionFiJob(_ ticket: UInt64) {
        state.lock()
        let lease: (predecessor: Int, current: Int)?
        if let pending = tickets[ticket], !pending.fiCompleted {
            pending.fiCompleted = true
            lease = (pending.fiPredecessorSlot ?? pending.slot, pending.slot)
        } else {
            lease = orphanedFiJobs.removeValue(forKey: ticket)
        }
        guard let lease else {
            state.unlock()
            return
        }
        activeProductionFiJobs = max(activeProductionFiJobs - 1, 0)
        for index in Set([lease.predecessor, lease.current]) where fiReaderLeases.indices.contains(index) {
            fiReaderLeases[index] = max(fiReaderLeases[index] - 1, 0)
            releaseHistoryLeaseIfPossibleLocked(index)
        }
        state.broadcast()
        state.unlock()
    }

    func interpolationOutputSignaled(ticket: UInt64, eventValue: UInt64) {
        // Measure callback entry, independently of contention on the coordinator.
        let interpolationReadyTimestampNanoseconds = MetallumMonotonicClock.nowNanoseconds()
        state.lock()
        guard let pending = tickets[ticket],
              pending.production != nil,
              pending.state == .published,
              pending.interpolationReadyEventValue == eventValue,
              !pending.interpolationFailed else {
            state.unlock()
            return
        }
        let completedQualifiedPair = pending.fiPairQualified
        pending.interpolationOutputSignaled = true
        pending.interpolationReadyTimestampNanoseconds = interpolationReadyTimestampNanoseconds
        if Self.presentationTraceEnabled {
            pending.presentationTrace.interpolationReadyNs = interpolationReadyTimestampNanoseconds
        }
        if pending.productionEpoch != resetEpoch {
            pending.generatedPresentationSuppressed = true
        }
        state.broadcast()
        state.unlock()
        if completedQualifiedPair {
            MetallumFrameInterpolationTelemetry.shared.recordQualifiedPairOutputCompleted()
        }
        tryScheduleProductionPresentation()
    }

    func interpolationFailed(_ ticket: UInt64) {
        state.lock()
        guard let pending = tickets[ticket], pending.production != nil else {
            state.unlock()
            return
        }
        // A signal is placed after the final MetalFX write; if it was reached,
        // the generated surface is valid even if later completion bookkeeping
        // reports an unrelated command-buffer error.
        guard !pending.interpolationOutputSignaled else {
            state.unlock()
            return
        }
        pending.interpolationFailed = true
        MetallumFrameInterpolationTelemetry.shared.recordInterpolationFailure()
        pending.generatedPresentationEncoded = false
        pending.generatedPresentationSuppressed = true
        if !pending.fiCompleted {
            pending.fiCompleted = true
            activeProductionFiJobs = max(activeProductionFiJobs - 1, 0)
            for index in Set([pending.fiPredecessorSlot ?? pending.slot, pending.slot])
                    where fiReaderLeases.indices.contains(index) {
                fiReaderLeases[index] = max(fiReaderLeases[index] - 1, 0)
                releaseHistoryLeaseIfPossibleLocked(index)
            }
        }
        // A completion for an older pair may arrive after a resize/reset and
        // after its physical slot has been reused. Its own leases were retired
        // above, but it must not reset the newer generation's cadence/history.
        guard pending.productionEpoch == resetEpoch else {
            state.broadcast()
            state.unlock()
            return
        }
        // A publish-time encode failure still owns the Java source ticket.
        // Its mandatory real is scheduled once the producer signal arrives.
        // The failed FI may have been followed by a pre-encoded successor.
        // Its generated output is unsafe across this history discontinuity.
        resetEpoch &+= 1
        productionNeedsReprime = true
        resetInterpolationHistoryLocked()
        resetProductionCadenceLocked()
        for candidate in tickets.values where candidate.production != nil && candidate !== pending {
            candidate.generatedPresentationEncoded = false
            candidate.generatedPresentationSuppressed = true
        }
        let needsRealOnlyWake = pending.productionScheduled
        if needsRealOnlyWake, productionPacingWork == nil {
            productionPacingWork = ProductionPacingWork(ticket: ticket, includeGenerated: false)
        }
        state.broadcast()
        state.unlock()
        if needsRealOnlyWake {
            schedulerWake.signal()
        }
    }

    static func spatialMotionScale(
        displayWidth: Int,
        displayHeight: Int,
        renderWidth: Int,
        renderHeight: Int
    ) -> SIMD2<Float> {
        precondition(displayWidth > 0 && displayHeight > 0 && renderWidth > 0 && renderHeight > 0)
        return SIMD2(
            Float(displayWidth) / Float(renderWidth),
            Float(displayHeight) / Float(renderHeight)
        )
    }

    func hasStandaloneSpatialInterpolatorForTests() -> Bool {
        key.usesSpatialInputs && temporalScaler == nil && interpolator != nil
    }

    func hasLowResolutionSpatialOutputStagesForTests() -> Bool {
        guard hasStandaloneSpatialInterpolatorForTests() else { return false }
        let needsFinalScale = key.inputWidth != key.width || key.inputHeight != key.height
        guard needsFinalScale == (finalSpatialScaler != nil) else { return false }
        return slots.count == Self.ringSize + 1 && slots.prefix(Self.ringSize).allSatisfy { slot in
            slot.realColor.width == key.inputWidth
                && slot.realColor.height == key.inputHeight
                && slot.generatedColor?.width == key.worldWidth
                && slot.generatedColor?.height == key.worldHeight
                && (needsFinalScale
                    ? slot.finalSpatialOutput?.width == key.width
                        && slot.finalSpatialOutput?.height == key.height
                    : slot.finalSpatialOutput == nil)
        }
    }

    var hasConfiguredInterpolation: Bool {
        return interpolator != nil
    }
}
