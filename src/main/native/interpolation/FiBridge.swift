import Foundation
import Metal
import MetalFX
import QuartzCore

func coordinatorFromRawPointer(
    _ rawContext: UnsafeMutableRawPointer?
) -> MetallumFrameInterpolationCoordinator? {
    guard let rawContext else { return nil }
    return Unmanaged<MetallumFrameInterpolationCoordinator>
        .fromOpaque(rawContext)
        .takeUnretainedValue()
}

@_cdecl("metallum_frame_interpolation_coordinator_create_stage4")
public func metallum_frame_interpolation_coordinator_create_stage4(
    _ device: MTLDevice,
    _ layer: CAMetalLayer,
    _ width: Int32,
    _ height: Int32,
    _ pixelFormatRaw: UInt64,
    _ rendererGeneration: UInt64
) -> UnsafeMutableRawPointer? {
    makeStage4Coordinator(
        device, layer, width, height, pixelFormatRaw, rendererGeneration,
        configureMetalFX: true
    )
}

/** Keeps non-encoding fixtures on the real-only coordinator without changing the public constructors. */
func makeStage4Coordinator(
    _ device: MTLDevice,
    _ layer: CAMetalLayer,
    _ width: Int32,
    _ height: Int32,
    _ pixelFormatRaw: UInt64,
    _ rendererGeneration: UInt64,
    configureMetalFX: Bool
) -> UnsafeMutableRawPointer? {
    autoreleasepool {
        guard width >= 0,
              height >= 0,
              let pixelFormat = MTLPixelFormat(rawValue: UInt(pixelFormatRaw)),
              let key = MetallumFrameInterpolationCoordinator.Key(
                  device: device,
                  layer: layer,
                  width: Int(width),
                  height: Int(height),
                  pixelFormat: pixelFormat,
                  rendererGeneration: rendererGeneration
              ),
              let coordinator = MetallumFrameInterpolationCoordinator(
                  key: key, device: device, layer: layer, configureMetalFX: configureMetalFX
              ) else {
            return nil
        }
        return Unmanaged.passRetained(coordinator).toOpaque()
    }
}

@_cdecl("metallum_frame_interpolation_coordinator_reset_stage4")
public func metallum_frame_interpolation_coordinator_reset_stage4(
    _ rawContext: UnsafeMutableRawPointer?,
    _ timeoutNanoseconds: UInt64
) -> Int32 {
    coordinatorFromRawPointer(rawContext)?.reset(after: timeoutNanoseconds).rawValue
        ?? MetallumFrameInterpolationCoordinator.LifecycleStatus.invalidContext.rawValue
}

@_cdecl("metallum_frame_interpolation_coordinator_drain_stage4")
public func metallum_frame_interpolation_coordinator_drain_stage4(
    _ rawContext: UnsafeMutableRawPointer?,
    _ timeoutNanoseconds: UInt64
) -> Int32 {
    coordinatorFromRawPointer(rawContext)?.drain(timeoutNanoseconds: timeoutNanoseconds).rawValue
        ?? MetallumFrameInterpolationCoordinator.LifecycleStatus.invalidContext.rawValue
}

@_cdecl("metallum_frame_interpolation_coordinator_release_stage4")
public func metallum_frame_interpolation_coordinator_release_stage4(
    _ rawContext: UnsafeMutableRawPointer?,
    _ timeoutNanoseconds: UInt64
) -> Int32 {
    guard let rawContext, let coordinator = coordinatorFromRawPointer(rawContext) else {
        return MetallumFrameInterpolationCoordinator.LifecycleStatus.invalidContext.rawValue
    }
    let status = coordinator.release(after: timeoutNanoseconds)
    if status == .ready {
        Unmanaged<MetallumFrameInterpolationCoordinator>.fromOpaque(rawContext).release()
    }
    return status.rawValue
}

// MARK: - Stage-5 typed Java ticket bridge

@_cdecl("metallum_frame_interpolation_create_v1")
public func metallum_frame_interpolation_create_v1(
    _ device: MTLDevice?,
    _ layer: CAMetalLayer?,
    _ width: Int32,
    _ height: Int32,
    _ pixelFormatRaw: UInt64,
    _ rendererGeneration: UInt64
) -> UnsafeMutableRawPointer? {
    guard let device, let layer else { return nil }
    return metallum_frame_interpolation_coordinator_create_stage4(
        device, layer, width, height, pixelFormatRaw, rendererGeneration
    )
}

/**
 * Production constructor with the exact fixed-Temporal input and display
 * extents.  V1 remains the validation/lifecycle ABI so its historical tests
 * do not accidentally become a user-facing presenter.
 */
@_cdecl("metallum_frame_interpolation_create_v2")
public func metallum_frame_interpolation_create_v2(
    _ device: MTLDevice?,
    _ layer: CAMetalLayer?,
    _ inputWidth: Int32,
    _ inputHeight: Int32,
    _ displayWidth: Int32,
    _ displayHeight: Int32,
    _ pixelFormatRaw: UInt64,
    _ rendererGeneration: UInt64
) -> UnsafeMutableRawPointer? {
    autoreleasepool {
        guard let device,
              let layer,
              inputWidth > 0,
              inputHeight > 0,
              displayWidth > 0,
              displayHeight > 0,
              let pixelFormat = MTLPixelFormat(rawValue: UInt(pixelFormatRaw)),
              let key = MetallumFrameInterpolationCoordinator.Key(
                device: device,
                layer: layer,
                inputWidth: Int(inputWidth),
                inputHeight: Int(inputHeight),
                width: Int(displayWidth),
                height: Int(displayHeight),
                pixelFormat: pixelFormat,
                rendererGeneration: rendererGeneration
              ),
              let coordinator = MetallumFrameInterpolationCoordinator(
                key: key,
                device: device,
                layer: layer
              ) else {
            return nil
        }
        return Unmanaged.passRetained(coordinator).toOpaque()
    }
}

func metallumDynamicTemporalFrameInterpolationContentAvailable() -> Bool {
#if compiler(>=6.4)
    if #available(macOS 27.0, *) { return true }
#endif
    return false
}

/** Input modes: fixed Temporal (0), Spatial (1), reserved (2), dynamic Temporal (3). */
@_cdecl("metallum_frame_interpolation_create_v3")
public func metallum_frame_interpolation_create_v3(
    _ device: MTLDevice?,
    _ layer: CAMetalLayer?,
    _ inputWidth: Int32,
    _ inputHeight: Int32,
    _ displayWidth: Int32,
    _ displayHeight: Int32,
    _ pixelFormatRaw: UInt64,
    _ rendererGeneration: UInt64,
    _ inputMode: Int32
) -> UnsafeMutableRawPointer? {
    autoreleasepool {
        guard inputMode != 3 || metallumDynamicTemporalFrameInterpolationContentAvailable(),
              let device, let layer,
              inputWidth > 0, inputHeight > 0,
              displayWidth > 0, displayHeight > 0,
              (inputMode == 0 || inputMode == 1 || inputMode == 3),
              let pixelFormat = MTLPixelFormat(rawValue: UInt(pixelFormatRaw)),
              let key = MetallumFrameInterpolationCoordinator.Key(
                device: device, layer: layer,
                inputWidth: Int(inputWidth), inputHeight: Int(inputHeight),
                width: Int(displayWidth), height: Int(displayHeight),
                pixelFormat: pixelFormat, rendererGeneration: rendererGeneration,
                usesSpatialInputs: inputMode == 1,
                usesDynamicTemporalInputs: inputMode == 3
              ),
              let coordinator = MetallumFrameInterpolationCoordinator(key: key, device: device, layer: layer)
        else { return nil }
        return Unmanaged.passRetained(coordinator).toOpaque()
    }
}

@_cdecl("metallum_frame_interpolation_prepare_v1")
public func metallum_frame_interpolation_prepare_v1(
    _ rawContext: UnsafeMutableRawPointer?,
    _ commandBuffer: MTLCommandBuffer?,
    _ rendererGeneration: UInt64,
    _ outTicket: UnsafeMutablePointer<UInt64>?
) -> Int32 {
    guard let coordinator = coordinatorFromRawPointer(rawContext), let commandBuffer else {
        return MetallumFrameInterpolationCoordinator.TicketStatus.bypassInputContract.rawValue
    }
    return coordinator.prepare(
        commandBuffer: commandBuffer,
        rendererGeneration: rendererGeneration,
        outTicket: outTicket
    ).rawValue
}

/**
 * Per-coordinator runtime status: low byte state, next byte reason.
 * This read-only ABI is allocation-free and safe to poll from the render
 * thread; a null/stale Java owner resolves to Disabled without dereferencing.
 */
@_cdecl("metallum_frame_interpolation_runtime_status_v1")
public func metallum_frame_interpolation_runtime_status_v1(
    _ rawContext: UnsafeMutableRawPointer?
) -> UInt64 {
    coordinatorFromRawPointer(rawContext)?.runtimeStatusPacked()
        ?? MetallumFrameInterpolationCoordinator.RuntimeState.disabled.rawValue
}

/** Typed Stage-9 production ticket preparation; no CPU readback or wait. */
@_cdecl("metallum_frame_interpolation_prepare_v2")
public func metallum_frame_interpolation_prepare_v2(
    _ rawContext: UnsafeMutableRawPointer?,
    _ commandBuffer: MTLCommandBuffer?,
    _ rendererGeneration: UInt64,
    _ sourceTexture: MTLTexture?,
    _ sceneTexture: MTLTexture?,
    _ sceneDepthTexture: MTLTexture?,
    _ semanticTexture: MTLTexture?,
    _ uiTexture: MTLTexture?,
    _ globalFence: MTLFence?,
    _ sourceFlags: Int32,
    _ outputMode: Int32,
    _ sourceEncoding: Int32,
    _ materialGenerationActive: Int32,
    _ diagnosticPattern: Int32,
    _ currentHeadroom: Float,
    _ hdrStrength: Float,
    _ bloomStrength: Float,
    _ outTicket: UnsafeMutablePointer<UInt64>?
) -> Int32 {
    guard let coordinator = coordinatorFromRawPointer(rawContext),
          let commandBuffer,
          let sourceTexture else {
        return MetallumFrameInterpolationCoordinator.TicketStatus.bypassInputContract.rawValue
    }
    let status = coordinator.prepareProduction(
        commandBuffer: commandBuffer,
        rendererGeneration: rendererGeneration,
        sourceTexture: sourceTexture,
        sceneTexture: sceneTexture,
        sceneDepthTexture: sceneDepthTexture,
        semanticTexture: semanticTexture,
        uiTexture: uiTexture,
        globalFence: globalFence,
        sourceFlags: sourceFlags,
        outputMode: outputMode,
        sourceEncoding: sourceEncoding,
        materialGenerationActive: materialGenerationActive,
        diagnosticPattern: diagnosticPattern,
        currentHeadroom: currentHeadroom,
        hdrStrength: hdrStrength,
        bloomStrength: bloomStrength,
        outTicket: outTicket
    )
    // Any non-prepared result is presented by Java's normal real-frame path.
    // Tell the coordinator that this visible frame is not part of its retained
    // history, so a later accepted pair cannot interpolate across the gap.
    if status != .prepared {
        coordinator.noteUnmanagedProductionFrame(
            preservingCadenceForSingleBackpressureSkip: status == .bypassBackpressure
        )
    }
    return status.rawValue
}

@_cdecl("metallum_frame_interpolation_publish_committed_v1")
public func metallum_frame_interpolation_publish_committed_v1(
    _ rawContext: UnsafeMutableRawPointer?,
    _ ticket: UInt64
) -> Int32 {
    coordinatorFromRawPointer(rawContext)?.publishCommitted(ticket: ticket).rawValue
        ?? MetallumFrameInterpolationCoordinator.TicketStatus.staleTicket.rawValue
}

@_cdecl("metallum_frame_interpolation_cancel_v1")
public func metallum_frame_interpolation_cancel_v1(
    _ rawContext: UnsafeMutableRawPointer?,
    _ ticket: UInt64
) -> Int32 {
    coordinatorFromRawPointer(rawContext)?.cancel(ticket: ticket).rawValue
        ?? MetallumFrameInterpolationCoordinator.TicketStatus.staleTicket.rawValue
}

@_cdecl("metallum_frame_interpolation_drain_v1")
public func metallum_frame_interpolation_drain_v1(
    _ rawContext: UnsafeMutableRawPointer?,
    _ timeoutNanoseconds: UInt64
) -> Int32 {
    guard let coordinator = coordinatorFromRawPointer(rawContext) else {
        return MetallumFrameInterpolationCoordinator.TicketStatus.staleTicket.rawValue
    }
    switch coordinator.drain(timeoutNanoseconds: timeoutNanoseconds) {
    case .ready, .suspendedZeroSize:
        return MetallumFrameInterpolationCoordinator.TicketStatus.prepared.rawValue
    case .drainTimedOut:
        return MetallumFrameInterpolationCoordinator.TicketStatus.transientFailure.rawValue
    case .backpressure:
        return MetallumFrameInterpolationCoordinator.TicketStatus.bypassBackpressure.rawValue
    case .released:
        // A timed-out release may still be joining its workers. Java can
        // retry release; native admission is already disabled.
        return MetallumFrameInterpolationCoordinator.TicketStatus.bypassDisabled.rawValue
    case .invalidContext:
        return MetallumFrameInterpolationCoordinator.TicketStatus.staleTicket.rawValue
    }
}

@_cdecl("metallum_frame_interpolation_release_v1")
public func metallum_frame_interpolation_release_v1(
    _ rawContext: UnsafeMutableRawPointer?,
    _ timeoutNanoseconds: UInt64
) -> Int32 {
    guard let rawContext, let coordinator = coordinatorFromRawPointer(rawContext) else {
        return MetallumFrameInterpolationCoordinator.TicketStatus.staleTicket.rawValue
    }
    switch coordinator.release(after: timeoutNanoseconds) {
    case .ready:
        Unmanaged<MetallumFrameInterpolationCoordinator>.fromOpaque(rawContext).release()
        return MetallumFrameInterpolationCoordinator.TicketStatus.prepared.rawValue
    case .suspendedZeroSize:
        return MetallumFrameInterpolationCoordinator.TicketStatus.prepared.rawValue
    case .drainTimedOut:
        return MetallumFrameInterpolationCoordinator.TicketStatus.transientFailure.rawValue
    case .backpressure:
        return MetallumFrameInterpolationCoordinator.TicketStatus.bypassBackpressure.rawValue
    case .invalidContext, .released:
        return MetallumFrameInterpolationCoordinator.TicketStatus.staleTicket.rawValue
    }
}
