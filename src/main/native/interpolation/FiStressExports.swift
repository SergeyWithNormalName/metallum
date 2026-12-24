import Foundation
import Metal
import MetalFX
import QuartzCore

/**
 * Native lifecycle/deadlock regression test for stage 4.  It performs 10,000
 * synthetic real-only enqueue/complete/reset/drain cycles after a single
 * warm-up allocation, then verifies bounded backpressure and zero-size
 * suspension.  No drawable is acquired and no command buffer is presented.
 */
@_cdecl("metallum_frame_interpolation_coordinator_stress_stage4")
public func metallum_frame_interpolation_coordinator_stress_stage4(_ device: MTLDevice) -> Int32 {
    autoreleasepool {
        let layer = CAMetalLayer()
        layer.device = device
        guard let rawCoordinator = makeStage4Coordinator(
            device,
            layer,
            16,
            16,
            UInt64(MTLPixelFormat.rgba16Float.rawValue),
            41,
            configureMetalFX: false
        ), let coordinator = coordinatorFromRawPointer(rawCoordinator) else {
            return -1
        }

        let warmAllocationCount = coordinator.nativeTextureAllocationCount()
        // The production ring retains only the real/generated world colors
        // and SDR UI. Stage 8 allocates its two composite outputs lazily.
        guard warmAllocationCount == 11 else { return -2 }
        for _ in 0..<10_000 {
            guard let slot = coordinator.reserveRealFrameSlot(),
                  coordinator.completeRealFrameSlot(slot) == .ready,
                  metallum_frame_interpolation_coordinator_drain_stage4(rawCoordinator, 1_000_000) == MetallumFrameInterpolationCoordinator.LifecycleStatus.ready.rawValue,
                  metallum_frame_interpolation_coordinator_reset_stage4(rawCoordinator, 1_000_000) == MetallumFrameInterpolationCoordinator.LifecycleStatus.ready.rawValue,
                  coordinator.nativeTextureAllocationCount() == warmAllocationCount else {
                _ = metallum_frame_interpolation_coordinator_release_stage4(rawCoordinator, 1_000_000_000)
                return -3
            }
        }

        var reserved: [Int] = []
        for _ in 0..<3 {
            guard let slot = coordinator.reserveRealFrameSlot() else {
                _ = metallum_frame_interpolation_coordinator_release_stage4(rawCoordinator, 1_000_000_000)
                return -4
            }
            reserved.append(slot)
        }
        guard coordinator.reserveRealFrameSlot() == nil else {
            _ = metallum_frame_interpolation_coordinator_release_stage4(rawCoordinator, 1_000_000_000)
            return -5
        }
        for slot in reserved {
            guard coordinator.completeRealFrameSlot(slot) == .ready else {
                _ = metallum_frame_interpolation_coordinator_release_stage4(rawCoordinator, 1_000_000_000)
                return -6
            }
        }

        guard metallum_frame_interpolation_coordinator_reset_stage4(rawCoordinator, 1_000_000) == MetallumFrameInterpolationCoordinator.LifecycleStatus.ready.rawValue,
              coordinator.nativeResetEpoch() == 10_001,
              metallum_frame_interpolation_coordinator_release_stage4(rawCoordinator, 1_000_000_000) == MetallumFrameInterpolationCoordinator.LifecycleStatus.ready.rawValue else {
            return -7
        }

        guard let rawZeroCoordinator = metallum_frame_interpolation_coordinator_create_stage4(
            device,
            layer,
            0,
            0,
            UInt64(MTLPixelFormat.rgba16Float.rawValue),
            42
        ), let zeroCoordinator = coordinatorFromRawPointer(rawZeroCoordinator),
              zeroCoordinator.nativeTextureAllocationCount() == 0,
              metallum_frame_interpolation_coordinator_drain_stage4(rawZeroCoordinator, 1_000_000) == MetallumFrameInterpolationCoordinator.LifecycleStatus.suspendedZeroSize.rawValue,
              metallum_frame_interpolation_coordinator_reset_stage4(rawZeroCoordinator, 1_000_000) == MetallumFrameInterpolationCoordinator.LifecycleStatus.suspendedZeroSize.rawValue,
              metallum_frame_interpolation_coordinator_release_stage4(rawZeroCoordinator, 1_000_000_000) == MetallumFrameInterpolationCoordinator.LifecycleStatus.ready.rawValue else {
            return -8
        }
        return 1
    }
}

/**
 * Stage-5 ABI regression test.  It proves that a ticket cannot publish before
 * the renderer command buffer commits, that a failed/bypassed path can cancel
 * it, and that the completion-based drain releases every pending ticket.
 */
@_cdecl("metallum_frame_interpolation_ticket_stress_stage5")
public func metallum_frame_interpolation_ticket_stress_stage5(_ device: MTLDevice) -> Int32 {
    autoreleasepool {
        let layer = CAMetalLayer()
        layer.device = device
        guard let rawCoordinator = makeStage4Coordinator(
            device,
            layer,
            16,
            16,
            UInt64(MTLPixelFormat.rgba16Float.rawValue),
            73,
            configureMetalFX: false
        ), let queue = device.makeCommandQueue() else {
            return -1
        }

        guard let cancelledBuffer = queue.makeCommandBuffer() else {
            _ = metallum_frame_interpolation_release_v1(rawCoordinator, 1_000_000_000)
            return -2
        }
        var cancelledTicket: UInt64 = 0
        guard metallum_frame_interpolation_prepare_v1(rawCoordinator, cancelledBuffer, 73, &cancelledTicket)
                == MetallumFrameInterpolationCoordinator.TicketStatus.prepared.rawValue,
              cancelledTicket != 0,
              metallum_frame_interpolation_publish_committed_v1(rawCoordinator, cancelledTicket)
                == MetallumFrameInterpolationCoordinator.TicketStatus.staleTicket.rawValue,
              metallum_frame_interpolation_cancel_v1(rawCoordinator, cancelledTicket)
                == MetallumFrameInterpolationCoordinator.TicketStatus.prepared.rawValue else {
            _ = metallum_frame_interpolation_release_v1(rawCoordinator, 1_000_000_000)
            return -3
        }

        // Hold a live reservation during a zero-timeout drain, then prove a
        // second reservation can still be made on the same coordinator.
        guard let heldBuffer = queue.makeCommandBuffer(),
              let resumedBuffer = queue.makeCommandBuffer() else { return -8 }
        var heldTicket: UInt64 = 0
        var resumedTicket: UInt64 = 0
        let prepared = MetallumFrameInterpolationCoordinator.TicketStatus.prepared.rawValue
        guard metallum_frame_interpolation_prepare_v1(rawCoordinator, heldBuffer, 73, &heldTicket)
                == prepared else { return -9 }
        let drainStatus = metallum_frame_interpolation_drain_v1(rawCoordinator, 0)
        let resumedStatus = metallum_frame_interpolation_prepare_v1(
            rawCoordinator, resumedBuffer, 73, &resumedTicket
        )
        _ = metallum_frame_interpolation_cancel_v1(rawCoordinator, heldTicket)
        if resumedTicket != 0 {
            _ = metallum_frame_interpolation_cancel_v1(rawCoordinator, resumedTicket)
        }
        guard drainStatus == MetallumFrameInterpolationCoordinator.TicketStatus.transientFailure.rawValue,
              resumedStatus == prepared else {
            _ = metallum_frame_interpolation_release_v1(rawCoordinator, 1_000_000_000)
            return -10
        }

        guard let committedBuffer = queue.makeCommandBuffer() else {
            _ = metallum_frame_interpolation_release_v1(rawCoordinator, 1_000_000_000)
            return -4
        }
        var committedTicket: UInt64 = 0
        guard metallum_frame_interpolation_prepare_v1(rawCoordinator, committedBuffer, 73, &committedTicket)
                == MetallumFrameInterpolationCoordinator.TicketStatus.prepared.rawValue,
              committedTicket != 0 else {
            _ = metallum_frame_interpolation_release_v1(rawCoordinator, 1_000_000_000)
            return -5
        }
        committedBuffer.commit()
        guard metallum_frame_interpolation_publish_committed_v1(rawCoordinator, committedTicket)
                == MetallumFrameInterpolationCoordinator.TicketStatus.prepared.rawValue else {
            _ = metallum_frame_interpolation_release_v1(rawCoordinator, 1_000_000_000)
            return -6
        }
        committedBuffer.waitUntilCompleted()
        guard metallum_frame_interpolation_drain_v1(rawCoordinator, 1_000_000_000)
                == MetallumFrameInterpolationCoordinator.TicketStatus.prepared.rawValue,
              metallum_frame_interpolation_release_v1(rawCoordinator, 1_000_000_000)
                == MetallumFrameInterpolationCoordinator.TicketStatus.prepared.rawValue else {
            return -7
        }
        return 1
    }
}

/**
 * Stage-6 native proof for the fixed-Temporal Metal 3 encoder.  The return
 * value is intentionally tri-state: 1 pass, 2 clean unsupported skip, or a
 * negative deterministic contract failure.  It never acquires a drawable.
 */
@_cdecl("metallum_frame_interpolation_encode_stress_stage6")
public func metallum_frame_interpolation_encode_stress_stage6(_ device: MTLDevice) -> Int32 {
    guard #available(macOS 26.0, *),
          MTLFXFrameInterpolatorDescriptor.supportsDevice(device) else {
        return 2
    }
    return autoreleasepool {
        let layer = CAMetalLayer()
        layer.device = device
        guard let rawCoordinator = metallum_frame_interpolation_create_v1(
            device,
            layer,
            64,
            64,
            UInt64(MTLPixelFormat.rgba16Float.rawValue),
            106
        ), let coordinator = coordinatorFromRawPointer(rawCoordinator) else {
            return -1
        }
        defer {
            _ = metallum_frame_interpolation_release_v1(rawCoordinator, 1_000_000_000)
        }

        let priming = MetallumFrameInterpolationCoordinator.TicketStatus.bypassPriming
        let prepared = MetallumFrameInterpolationCoordinator.TicketStatus.prepared
        guard coordinator.encodeValidationFrame(resetHistory: false, fieldOfView: 70.0) == priming,
              coordinator.encodeValidationFrame(resetHistory: false, fieldOfView: 70.0) == priming,
              coordinator.encodeValidationFrame(resetHistory: false, fieldOfView: 70.0) == prepared,
              coordinator.encodeValidationFrame(resetHistory: false, fieldOfView: 70.0) == prepared else {
            return -2
        }

        // A teleport/FOV-like discontinuity must re-prime and must not encode
        // a pair that crosses the old history generation.
        guard coordinator.encodeValidationFrame(resetHistory: true, fieldOfView: 90.0) == priming,
              coordinator.encodeValidationFrame(resetHistory: false, fieldOfView: 90.0) == priming,
              coordinator.encodeValidationFrame(resetHistory: false, fieldOfView: 90.0) == prepared,
              coordinator.encodeValidationFrame(resetHistory: false, fieldOfView: .nan)
                == .bypassInputContract,
              coordinator.nativeStage6Counter(0) == 4,
              coordinator.nativeStage6Counter(2) == 1,
              coordinator.nativeStage6Counter(3) == 1,
              coordinator.nativeStage6Counter(4) == 3 else {
            return -3
        }

        // Apple requires current-pixel -> previous-pixel displacement.  This
        // known-pixel calibration rejects an accidental sign flip before live
        // camera/entity motion calibration in a later stage.
        let motion = MetallumFrameInterpolationCoordinator.currentToPreviousMotion(
            currentPixel: SIMD2<Float>(10.0, 10.0),
            previousPixel: SIMD2<Float>(0.0, 0.0)
        )
        guard motion == SIMD2<Float>(-10.0, -10.0) else { return -4 }
        return 1
    }
}

/**
 * Stage-7 pacing regression.  This intentionally exercises scheduler policy,
 * not a user-visible drawable path: Stage 8 owns the shared HDR/UI composite
 * required before a generated surface can be shown.  It proves generated ->
 * real order, one-pair backpressure, a three-drawable layer pool, and that a
 * late generated slot drops without losing its following real frame.
 */
@_cdecl("metallum_frame_interpolation_pacing_stress_stage7")
public func metallum_frame_interpolation_pacing_stress_stage7(_ device: MTLDevice) -> Int32 {
    autoreleasepool {
        // Production pacing is absolute from the completed real input.  A
        // generated composite that itself costs time must not shift the real
        // member by another half interval.
        let productionReady: UInt64 = 10_000_000
        guard MetallumFrameInterpolationCoordinator.productionMidpointDeadline(
            readyNanoseconds: productionReady,
            deltaSeconds: 1.0 / 60.0
        ) == 18_072_916 else {
            return -10
        }
        guard MetallumFrameInterpolationCoordinator.productionMidpointDeadline(
            readyNanoseconds: productionReady,
            deltaSeconds: 1.0 / 40.0,
            submissionCompensationSeconds: 1.0 / 960.0
        ) == 23_151_041 else {
            return -14
        }
        let layer = CAMetalLayer()
        layer.device = device
        layer.maximumDrawableCount = 2
        guard let rawCoordinator = makeStage4Coordinator(
            device,
            layer,
            16,
            16,
            UInt64(MTLPixelFormat.rgba16Float.rawValue),
            107,
            configureMetalFX: false
        ), let coordinator = coordinatorFromRawPointer(rawCoordinator) else {
            return -1
        }
        var released = false
        defer {
            if !released {
                _ = metallum_frame_interpolation_release_v1(rawCoordinator, 1_000_000_000)
            }
        }
        guard layer.maximumDrawableCount == 3 else { return -2 }
        guard coordinator.nativeUnmanagedPresentationAdmissionStressForTests() else { return -11 }
        guard coordinator.nativeProducerWatchdogStressForTests() else { return -12 }
        guard coordinator.nativeOverflowRealPresentationStressForTests() else { return -15 }
        guard coordinator.nativeProductionMidpointGateStressForTests() else { return -13 }

        let now = MetallumMonotonicClock.nowNanoseconds()
        guard coordinator.enqueueSyntheticPresentationPair(
            generatedDeadlineNanoseconds: now + 2_000_000,
            realDeadlineNanoseconds: now + 4_000_000
        ) == .prepared,
              coordinator.enqueueSyntheticPresentationPair(
                generatedDeadlineNanoseconds: now + 6_000_000,
                realDeadlineNanoseconds: now + 8_000_000
              ) == .bypassBackpressure,
              coordinator.drain(timeoutNanoseconds: 1_000_000_000) == .ready,
              coordinator.nativeStage7Counter(0) == 2,
              coordinator.nativeStage7Counter(1) == 0,
              coordinator.nativeStage7Counter(3) == 2,
              coordinator.nativeStage7InvariantsHold() else {
            return -3
        }

        guard coordinator.reset(after: 1_000_000_000) == .ready else { return -4 }
        let lateNow = MetallumMonotonicClock.nowNanoseconds()
        guard coordinator.enqueueSyntheticPresentationPair(
            generatedDeadlineNanoseconds: lateNow - 10_000_000,
            realDeadlineNanoseconds: lateNow + 2_000_000
        ) == .prepared,
              coordinator.drain(timeoutNanoseconds: 1_000_000_000) == .ready,
              coordinator.nativeStage7Counter(0) == 4,
              coordinator.nativeStage7Counter(1) == 1,
              coordinator.nativeStage7Counter(3) == 4,
              coordinator.nativeStage7Counter(2) <= 2,
              coordinator.nativeStage7InvariantsHold() else {
            return -5
        }

        guard metallum_frame_interpolation_release_v1(rawCoordinator, 1_000_000_000)
                == MetallumFrameInterpolationCoordinator.TicketStatus.prepared.rawValue,
              layer.maximumDrawableCount == 2 else {
            return -6
        }
        released = true
        return 1
    }
}

/**
 * Stage-8 HDR/UI regression.  It keeps SDR UI separate from both world
 * textures, composites that UI through the common path for generated and real
 * output, and verifies a headroom transition drains/resets before reuse.  It
 * intentionally uses offscreen targets: live drawable and fullscreen proof
 * belong to the production-admission phase, not this disabled validation path.
 */
@_cdecl("metallum_frame_interpolation_hdr_ui_stress_stage8")
public func metallum_frame_interpolation_hdr_ui_stress_stage8(_ device: MTLDevice) -> Int32 {
    func validateProfile(
        pixelFormat: MTLPixelFormat,
        outputMode: Int32,
        initialHeadroom: Float,
        changedHeadroom: Float,
        generation: UInt64
    ) -> Int32 {
        let layer = CAMetalLayer()
        layer.device = device
        guard let rawCoordinator = makeStage4Coordinator(
            device,
            layer,
            64,
            64,
            UInt64(pixelFormat.rawValue),
            generation,
            configureMetalFX: false
        ), let coordinator = coordinatorFromRawPointer(rawCoordinator) else {
            return -1
        }
        var released = false
        defer {
            if !released {
                _ = metallum_frame_interpolation_release_v1(rawCoordinator, 1_000_000_000)
            }
        }

        guard coordinator.nativeTextureAllocationCount() == 11,
              coordinator.encodeSharedUiCompositeValidation(
                outputMode: outputMode,
                currentHeadroom: initialHeadroom
              ) == .prepared,
              coordinator.nativeStage8Counter(1) == 1,
              coordinator.drain(timeoutNanoseconds: 1_000_000_000) == .ready,
              coordinator.nativeStage8Counter(0) == 2,
              coordinator.nativeStage8Counter(1) == 0,
              coordinator.nativeTextureAllocationCount() == 11 else {
            return -2
        }

        guard coordinator.updatePresentationHeadroom(
            changedHeadroom,
            timeoutNanoseconds: 1_000_000_000
        ) == .ready else { return -3 }
        let headroomChanged = abs(changedHeadroom - initialHeadroom) > 0.0001
        guard headroomChanged
                ? coordinator.nativeStage8Counter(2) >= 1
                : coordinator.nativeStage8Counter(2) == 0 else { return -4 }
        guard coordinator.encodeSharedUiCompositeValidation(
            outputMode: outputMode,
            currentHeadroom: changedHeadroom
        ) == .prepared else { return -5 }
        guard coordinator.drain(timeoutNanoseconds: 1_000_000_000) == .ready else { return -6 }
        guard coordinator.nativeStage8Counter(0) == 4 else { return -7 }

        guard metallum_frame_interpolation_release_v1(rawCoordinator, 1_000_000_000)
                == MetallumFrameInterpolationCoordinator.TicketStatus.prepared.rawValue else {
            return -8
        }
        released = true
        return 1
    }

    return autoreleasepool {
        // SDR uses the ordinary layer format.  EDR and Enhanced/HDR share the
        // fp16 layer format but retain distinct present modes and headroom.
        for profile in [
            (MTLPixelFormat.bgra8Unorm, Int32(0), Float(1.0), Float(1.25)),
            (MTLPixelFormat.rgba16Float, Int32(1), Float(1.25), Float(1.75)),
            (MTLPixelFormat.rgba16Float, Int32(2), Float(1.50), Float(2.25))
        ].enumerated() {
            let (pixelFormat, outputMode, initialHeadroom, changedHeadroom) = profile.element
            let status = validateProfile(
                pixelFormat: pixelFormat,
                outputMode: outputMode,
                initialHeadroom: initialHeadroom,
                changedHeadroom: changedHeadroom,
                generation: UInt64(108 + profile.offset)
            )
            guard status == 1 else { return status - Int32(profile.offset * 10) }
        }
        return 1
    }
}

/** Pure CPU policy regression entry; no device, drawable or command buffer. */
@_cdecl("metallum_frame_interpolation_on_glass_policy_stress_v1")
public func metallum_frame_interpolation_on_glass_policy_stress_v1() -> Int32 {
    MetallumFrameInterpolationCoordinator.productionOnGlassHealthStressForTests() ? 1 : -1
}

/** CPU-only contract for production midpoint-gate reservation and cleanup. */
@_cdecl("metallum_frame_interpolation_midpoint_gate_lifecycle_stress_v1")
public func metallum_frame_interpolation_midpoint_gate_lifecycle_stress_v1() -> Int32 {
    MetallumFrameInterpolationCoordinator.productionMidpointGateLifecycleStressForTests() ? 1 : -1
}

/** CPU-only identity contract; no Metal device, command buffer or drawable. */
@_cdecl("metallum_frame_interpolation_temporal_input_identity_contract_v1")
public func metallum_frame_interpolation_temporal_input_identity_contract_v1() -> Int32 {
    MetallumFrameInterpolationCoordinator.productionTemporalInputIdentityStressForTests() ? 1 : -1
}

/**
 * Stage-9 bridge regression: verifies the production v2 descriptor preserves
 * its fixed input extent and that an incomplete world/UI hand-off is a clean
 * real-frame bypass with no ticket or drawable acquisition.  Full visual
 * cadence remains a live-game acceptance gate because CAMetalDrawable cannot
 * be deterministically supplied by a headless validation layer.
 */
@_cdecl("metallum_frame_interpolation_contract_stress_stage9")
public func metallum_frame_interpolation_contract_stress_stage9(_ device: MTLDevice) -> Int32 {
    guard #available(macOS 26.0, *),
          MTLFXFrameInterpolatorDescriptor.supportsDevice(device) else {
        return 2
    }
    return autoreleasepool {
        let layer = CAMetalLayer()
        layer.device = device
        guard let rawCoordinator = metallum_frame_interpolation_create_v2(
            device,
            layer,
            32,
            24,
            64,
            48,
            UInt64(MTLPixelFormat.rgba16Float.rawValue),
            211
        ), let coordinator = coordinatorFromRawPointer(rawCoordinator),
              coordinator.key.inputWidth == 32,
              coordinator.key.inputHeight == 24,
              coordinator.key.width == 64,
              coordinator.key.height == 48,
              MetallumFrameInterpolationCoordinator.acceptedSourceClockStressForTests(),
              MetallumFrameInterpolationCoordinator.productionTimingGapRecoveryStressForTests(),
              MetallumFrameInterpolationCoordinator.productionBackpressureGapRecoveryStressForTests(),
              MetallumFrameInterpolationCoordinator.productionHistoryRoutingStressForTests(),
              MetallumFrameInterpolationCoordinator.productionPresentationOutcomeStressForTests(),
              MetallumFrameInterpolationCoordinator.productionOnGlassHealthStressForTests(),
              MetallumFrameInterpolationCoordinator.presentationTurnPipeliningStressForTests(),
              coordinator.nativeProducerWatchdogStressForTests(),
              coordinator.nativeCommitFrontierStressForTests(),
              coordinator.nativeRealCommitCompletionRaceStressForTests(),
              coordinator.nativeOrphanFiCompletionStressForTests(),
              let queue = device.makeCommandQueue(),
              let commandBuffer = queue.makeCommandBuffer(),
              let source = device.makeTexture(descriptor: MTLTextureDescriptor.texture2DDescriptor(
                pixelFormat: .rgba16Float,
                width: 32,
                height: 24,
                mipmapped: false
              )) else {
            return -1
        }
        guard coordinator.nativeSlotReuseFenceStressForTests() else {
            return -9
        }
        defer {
            _ = metallum_frame_interpolation_release_v1(rawCoordinator, 1_000_000_000)
        }
        var ticket: UInt64 = 9
        let status = metallum_frame_interpolation_prepare_v2(
            rawCoordinator,
            commandBuffer,
            211,
            source,
            nil,
            nil,
            nil,
            nil,
            nil,
            0,
            0,
            0,
            0,
            0,
            1.0,
            1.0,
            0.22,
            &ticket
        )
        guard status == MetallumFrameInterpolationCoordinator.TicketStatus.bypassNoUi.rawValue,
              ticket == 0 else {
            return -2
        }
        return 1
    }
}

/** Stage-10 low-resolution FI then final Spatial output profile regression. */
@_cdecl("metallum_frame_interpolation_spatial_stress_stage10")
public func metallum_frame_interpolation_spatial_stress_stage10(_ device: MTLDevice) -> Int32 {
    guard #available(macOS 26.0, *),
          MTLFXFrameInterpolatorDescriptor.supportsDevice(device) else {
        return 2
    }
    return autoreleasepool {
        // A retired command buffer must not match a later object, even if
        // the allocator reuses its address after the world-to-menu transition.
        weak var retired: NSObject?
        autoreleasepool {
            let first = NSObject()
            retired = first
            precondition(metallumOutputIsCurrent(retired, first))
        }
        let next = NSObject()
        guard retired == nil, !metallumOutputIsCurrent(retired, next),
              metallumOutputIsCurrent(next, next),
              !metallumOutputIsCurrent(NSObject(), next),
              let queue = device.makeCommandQueue(),
              let world = queue.makeCommandBuffer(),
              let menu = queue.makeCommandBuffer() else { return -3 }
        weak var outputOwner: MTLCommandBuffer? = world
        guard metallumOutputIsCurrent(outputOwner, world),
              !metallumOutputIsCurrent(outputOwner, menu) else { return -3 }
        outputOwner = nil
        guard !metallumOutputIsCurrent(outputOwner, menu) else { return -3 }
        let scale = MetallumFrameInterpolationCoordinator.spatialMotionScale(
            displayWidth: 48, displayHeight: 30, renderWidth: 48, renderHeight: 30
        )
        guard abs(scale.x - 1.0) < 0.0001, abs(scale.y - 1.0) < 0.0001 else { return -1 }
        let layer = CAMetalLayer()
        layer.device = device
        // Neither retired custom input mode may reach a coordinator, even
        // through a stale native caller that bypasses the Java enum.
        for retired: Int32 in [2, 4] {
            if let raw = metallum_frame_interpolation_create_v3(
                device, layer, 48, 30, 96, 90,
                UInt64(MTLPixelFormat.rgba16Float.rawValue), 312, retired
            ) {
                _ = metallum_frame_interpolation_release_v1(raw, 1_000_000_000)
                return -4
            }
        }
        guard let raw = metallum_frame_interpolation_create_v3(
            device, layer, 48, 30, 96, 90,
            UInt64(MTLPixelFormat.rgba16Float.rawValue), 312, 1
        ), let coordinator = coordinatorFromRawPointer(raw),
              coordinator.hasLowResolutionSpatialOutputStagesForTests() else { return -2 }
        defer { _ = metallum_frame_interpolation_release_v1(raw, 1_000_000_000) }
        return 1
    }
}


@_cdecl("metallum_phase_feedback_steady_thirty_single_gap_stress_v1")
public func metallum_phase_feedback_steady_thirty_single_gap_stress_v1() -> Int32 {
    MetallumFrameInterpolationCoordinator.reducedThirtyBackpressureGapStressForTests() ? 1 : -1
}
