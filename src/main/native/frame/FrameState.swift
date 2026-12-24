import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

enum MetallumFrameStateAbiV4 {
    static let version: UInt32 = 4
    static let packetBytes = 848
    static let spatialBit: UInt64 = 1
    static let temporalBit: UInt64 = 1 << 1
    static let interpolationBit: UInt64 = 1 << 2
    static let temporalWarmStandbyBit: UInt64 = 1 << 3
    static let dynamicTemporalBit: UInt64 = 1 << 5
    static let knownFeatureBits: UInt64 = spatialBit
        | temporalBit
        | interpolationBit
        | temporalWarmStandbyBit
        | dynamicTemporalBit
    static let knownResetBits: UInt64 = 0x3fff
}

struct MetallumRendererFrameStateSnapshot {
    let frameContractVersion: UInt32
    let frameGraphVersion: UInt32
    let frameId: UInt64
    let submitIndex: UInt64
    let rendererGenerationId: UInt64
    let historyGeneration: UInt64
    let renderContractGenerationId: UInt64
    let lightingGenerationId: UInt64
    let outputGenerationId: UInt64
    let worldIdentity: UInt64
    let dimensionIdentity: UInt64
    let resetMask: UInt64
    let renderContractMode: UInt32
    let lightingModel: UInt32
    let outputMode: UInt32
    let executorKind: UInt32
    let lightingPreset: UInt32
    let featureMask: UInt64
    let renderWidth: UInt32
    let renderHeight: UInt32
    let displayWidth: UInt32
    let displayHeight: UInt32
    let inFlightSlot: UInt32
    let deltaSeconds: Float
    let nearPlane: Float
    let farPlane: Float
    let jitterX: Float
    let jitterY: Float
    let exposure: Float
    let preExposure: Float
    let currentDisplayHeadroom: Float
    let potentialDisplayHeadroom: Float
    let baseResourceBytes: UInt64
    let materialResourceBytes: UInt64
    let hdrResourceBytes: UInt64
    let advancedLightingResourceBytes: UInt64
    let upscaleResourceBytes: UInt64
    let interpolationResourceBytes: UInt64
    let diagnosticResourceBytes: UInt64
    let lightCount: UInt32
    let advancedPassCount: UInt32
    let advancedEncoderCount: UInt32
    let advancedPsoCount: UInt32
    let advancedWorkQueueCount: UInt32
    let advancedDispatchCount: UInt32
    let advancedUploadBytes: UInt64
    let currentCameraPosition: SIMD3<Double>
    let previousCameraPosition: SIMD3<Double>
    let currentView: simd_float4x4
    let currentProjection: simd_float4x4
    let currentUnjitteredView: simd_float4x4
    let currentUnjitteredProjection: simd_float4x4
    let previousView: simd_float4x4
    let previousProjection: simd_float4x4
    let previousUnjitteredView: simd_float4x4
    let previousUnjitteredProjection: simd_float4x4

    var report: [String: Any] {
        let upscaleMode: String
        if featureMask & MetallumFrameStateAbiV4.spatialBit != 0 {
            upscaleMode = "spatial"
        } else if featureMask & MetallumFrameStateAbiV4.temporalBit != 0 {
            upscaleMode = "temporal"
        } else {
            upscaleMode = "native"
        }
        return [
            "frame_contract_version": frameContractVersion,
            "frame_graph_version": frameGraphVersion,
            "frame_id": frameId,
            "submit_index": submitIndex,
            "in_flight_slot": inFlightSlot,
            "renderer_generation_id": rendererGenerationId,
            "history_generation": historyGeneration,
            "render_contract_generation_id": renderContractGenerationId,
            "lighting_generation_id": lightingGenerationId,
            "output_generation_id": outputGenerationId,
            "world_identity": worldIdentity,
            "dimension_identity": dimensionIdentity,
            "history_reset_mask": resetMask,
            "resolved_render_contract": renderContractMode == 0 ? "legacy" : "metallum",
            "resolved_lighting_model": lightingModel == 0 ? "vanilla" : "advanced",
            "resolved_output_mode": outputMode == 0 ? "sdr" : "hdr",
            "resolved_upscale_mode": upscaleMode,
            "resolved_interpolation_mode": featureMask & MetallumFrameStateAbiV4.interpolationBit == 0
                ? "off" : "frame_interpolation",
            "lighting_preset": ["performance", "balanced", "ultra", "high"][Int(lightingPreset)],
            "executor": executorKind == 0 ? "metal3" : "metal4",
            "feature_mask": featureMask,
            "delta_seconds": deltaSeconds,
            "near_plane": nearPlane,
            "far_plane": farPlane,
            "jitter_pixels": [jitterX, jitterY],
            "exposure": exposure,
            "pre_exposure": preExposure,
            "display_headroom": [currentDisplayHeadroom, potentialDisplayHeadroom],
            "render_width": renderWidth,
            "render_height": renderHeight,
            "display_width": displayWidth,
            "display_height": displayHeight,
            "resource_bytes": [
                "base": baseResourceBytes,
                "material": materialResourceBytes,
                "hdr": hdrResourceBytes,
                "advanced_lighting": advancedLightingResourceBytes,
                "upscale": upscaleResourceBytes,
                "interpolation": interpolationResourceBytes,
                "diagnostic": diagnosticResourceBytes
            ],
            "temporal_diagnostics": [
                "resource_bytes": diagnosticResourceBytes,
                "motion_bytes": diagnosticResourceBytes == 0
                    ? UInt64(0) : UInt64(renderWidth) * UInt64(renderHeight) * 4 * 3,
                "reactive_bytes": diagnosticResourceBytes == 0
                    ? UInt64(0) : UInt64(renderWidth) * UInt64(renderHeight) * 3,
                "pass_count": diagnosticResourceBytes == 0 ? 0 : 1,
                "encoder_count": diagnosticResourceBytes == 0 ? 0 : 1,
                "pso_count": diagnosticResourceBytes == 0 || NativeState.temporalDiagnosticPipelines.isEmpty ? 0 : 1
            ],
            "advanced_lighting_work": [
                "light_count": lightCount,
                "pass_count": advancedPassCount,
                "encoder_count": advancedEncoderCount,
                "pso_count": advancedPsoCount,
                "work_queue_count": advancedWorkQueueCount,
                "dispatch_count": advancedDispatchCount,
                "upload_bytes": advancedUploadBytes
            ]
        ]
    }
}

struct MetallumFrameInterpolationInputs {
    let frame: MetallumRendererFrameStateSnapshot?
    let depth: MTLTexture?
    let motion: MTLTexture?
    let displayMaximumFramesPerSecond: Int
}

/** Provenance key for the motion/depth textures consumed by production FI. */
struct MetallumTemporalInputIdentity: Equatable {
    let frameId: UInt64
    let submitIndex: UInt64
    let rendererGenerationId: UInt64
    let historyGeneration: UInt64
    let renderContractGenerationId: UInt64
    let outputGenerationId: UInt64
    let worldIdentity: UInt64
    let dimensionIdentity: UInt64
    let resetMask: UInt64
    let renderWidth: UInt32
    let renderHeight: UInt32
    let displayWidth: UInt32
    let displayHeight: UInt32

    init(
        frameId: UInt64,
        submitIndex: UInt64,
        rendererGenerationId: UInt64,
        historyGeneration: UInt64,
        renderContractGenerationId: UInt64,
        outputGenerationId: UInt64,
        worldIdentity: UInt64,
        dimensionIdentity: UInt64,
        resetMask: UInt64,
        renderWidth: UInt32,
        renderHeight: UInt32,
        displayWidth: UInt32,
        displayHeight: UInt32
    ) {
        self.frameId = frameId
        self.submitIndex = submitIndex
        self.rendererGenerationId = rendererGenerationId
        self.historyGeneration = historyGeneration
        self.renderContractGenerationId = renderContractGenerationId
        self.outputGenerationId = outputGenerationId
        self.worldIdentity = worldIdentity
        self.dimensionIdentity = dimensionIdentity
        self.resetMask = resetMask
        self.renderWidth = renderWidth
        self.renderHeight = renderHeight
        self.displayWidth = displayWidth
        self.displayHeight = displayHeight
    }

    init(frame: MetallumRendererFrameStateSnapshot) {
        self.init(
            frameId: frame.frameId,
            submitIndex: frame.submitIndex,
            rendererGenerationId: frame.rendererGenerationId,
            historyGeneration: frame.historyGeneration,
            renderContractGenerationId: frame.renderContractGenerationId,
            outputGenerationId: frame.outputGenerationId,
            worldIdentity: frame.worldIdentity,
            dimensionIdentity: frame.dimensionIdentity,
            resetMask: frame.resetMask,
            renderWidth: frame.renderWidth,
            renderHeight: frame.renderHeight,
            displayWidth: frame.displayWidth,
            displayHeight: frame.displayHeight
        )
    }

    func matches(_ frame: MetallumRendererFrameStateSnapshot) -> Bool {
        self == MetallumTemporalInputIdentity(frame: frame)
    }
}

struct MetallumTemporalScalingInputs {
    weak var producer: MTLCommandBuffer?
    let identity: MetallumTemporalInputIdentity
    let worldDepth: MTLTexture
    let motion: MTLTexture
    let reactive: MTLTexture
    var firstPersonDepth: MTLTexture?
}

@_cdecl("metallum_publish_temporal_first_person_depth")
public func metallum_publish_temporal_first_person_depth(
    _ producer: MTLCommandBuffer, _ depth: MTLTexture
) {
    guard let frame = NativeState.rendererFrameState.snapshot(),
          let inputs = NativeState.temporalScalingInputs,
          inputs.producer === producer, inputs.identity.matches(frame),
          depth.device === producer.device, depth.textureType == .type2D,
          depth.sampleCount == 1, depth.usage.contains(.shaderRead),
          depth.pixelFormat == .depth32Float || depth.pixelFormat == .depth32Float_stencil8,
          depth.width == Int(frame.renderWidth), depth.height == Int(frame.renderHeight)
    else { return }
    NativeState.temporalScalingInputs?.firstPersonDepth = depth
}

struct MetallumFrameInterpolationInputPublication {
    let identity: MetallumTemporalInputIdentity
    let producerID: ObjectIdentifier
    let depth: MTLTexture
    let motion: MTLTexture
}

func metallumCurrentFrameInterpolationInputs(
    producer: MTLCommandBuffer
) -> MetallumFrameInterpolationInputs {
    let frame = NativeState.rendererFrameState.snapshot()
    let published: MetallumFrameInterpolationInputPublication?
    if let frame, let current = NativeState.frameInterpolationInputPublication,
       current.producerID == ObjectIdentifier(producer), current.identity.matches(frame) {
        published = current
    } else {
        published = nil
    }
    return MetallumFrameInterpolationInputs(
        frame: frame,
        depth: published?.depth,
        motion: published?.motion,
        displayMaximumFramesPerSecond: NativeState.rendererDisplayMaximumFramesPerSecond
    )
}

/** Encodes one depth texel for the standalone Temporal regression harness. */
@_cdecl("metallum_frame_interpolation_input_depth_validation_v1")
public func metallum_frame_interpolation_input_depth_validation_v1(
    _ producer: MTLCommandBuffer,
    _ expectedMotion: MTLTexture,
    _ readback: MTLBuffer?,
    _ fence: MTLFence
) -> Int32 {
    let inputs = metallumCurrentFrameInterpolationInputs(producer: producer)
    guard let depth = inputs.depth, inputs.motion === expectedMotion else { return 0 }
    guard let readback else { return 1 }
    guard producer.status == .notEnqueued, readback.device === producer.device,
          readback.length >= 256, let blit = producer.makeBlitCommandEncoder() else { return -1 }
    blit.waitForFence(fence)
    blit.copy(from: depth, sourceSlice: 0, sourceLevel: 0, sourceOrigin: .init(),
              sourceSize: MTLSize(width: 1, height: 1, depth: 1), to: readback,
              destinationOffset: 0, destinationBytesPerRow: 256, destinationBytesPerImage: 256)
    blit.endEncoding()
    return 1
}

final class MetallumRendererFrameStateStore: @unchecked Sendable {
    private let lock = NSLock()
    private var current: MetallumRendererFrameStateSnapshot?
    private var previous: MetallumRendererFrameStateSnapshot?
    private var stableGeometryPresentation = false
    private var geometryPresentationGeneration: UInt64 = 0

    func update(_ snapshot: MetallumRendererFrameStateSnapshot, stableGeometry: Bool) {
        let presenter = MetallumCompletedDrawablePresenter.shared
        presenter.beginEpochWrite()
        defer { presenter.endEpochWrite() }
        lock.lock()
        if let currentVal = current, currentVal.frameId != snapshot.frameId {
            previous = currentVal
        }
        current = snapshot
        if stableGeometryPresentation != stableGeometry {
            stableGeometryPresentation = stableGeometry
            geometryPresentationGeneration &+= 1
        }
        lock.unlock()
    }

    func presentationSnapshot() -> (frame: MetallumRendererFrameStateSnapshot?, stableGeometry: Bool, generation: UInt64) {
        lock.lock()
        defer { lock.unlock() }
        return (current, stableGeometryPresentation, geometryPresentationGeneration)
    }

    func snapshot() -> MetallumRendererFrameStateSnapshot? {
        lock.lock()
        let value = current
        lock.unlock()
        return value
    }

    func previousSnapshot() -> MetallumRendererFrameStateSnapshot? {
        lock.lock()
        let value = previous
        lock.unlock()
        return value
    }
}

// BEGIN temporal raster projection math (also compiled by the CPU-only validator)
/** Removes pixel jitter while preserving vanilla's view-bob and portal transforms. */
func metallumTemporalUnjitteredRasterProjection(
    _ jitteredProjection: simd_float4x4,
    jitter: SIMD2<Float>,
    renderExtent: SIMD2<Float>
) -> simd_float4x4 {
    // GameRenderer builds P_jittered * B. Its right-handed perspective
    // m20/m21 adjustment shifts raster NDC by (-2*jx/W, +2*jy/H).
    // Undo that clip-space shift by adding the inverse offset times row W
    // to rows X/Y. Changing only m20/m21 here would lose correctness after B.
    let inverseOffset = SIMD2(2 * jitter.x / renderExtent.x, -2 * jitter.y / renderExtent.y)
    var projection = jitteredProjection
    for column in 0..<4 {
        projection[column].x += inverseOffset.x * jitteredProjection[column].w
        projection[column].y += inverseOffset.y * jitteredProjection[column].w
    }
    return projection
}
// END temporal raster projection math

private func parseFrameStateV4(
    _ packet: UnsafeRawPointer?,
    _ byteSize: UInt64
) -> (Int32, MetallumRendererFrameStateSnapshot?) {
    guard let packet,
          byteSize == UInt64(MetallumFrameStateAbiV4.packetBytes) else {
        return (-1, nil)
    }
    let reader = MetallumFrameGraphPacketReader(
        bytes: UnsafeRawBufferPointer(start: packet, count: MetallumFrameStateAbiV4.packetBytes)
    )
    guard let version = reader.uint32(at: 0),
          let declaredBytes = reader.uint32(at: 4),
          let frameContractVersion = reader.uint32(at: 8),
          let frameGraphVersion = reader.uint32(at: 12) else {
        return (-1, nil)
    }
    guard version == MetallumFrameStateAbiV4.version else { return (-2, nil) }
    guard declaredBytes == UInt32(MetallumFrameStateAbiV4.packetBytes),
          frameContractVersion > 0, frameGraphVersion > 0 else {
        return (-3, nil)
    }
    guard let frameId = reader.uint64(at: 16),
          let submitIndex = reader.uint64(at: 24),
          let rendererGenerationId = reader.uint64(at: 32),
          let historyGeneration = reader.uint64(at: 40),
          let renderContractGenerationId = reader.uint64(at: 48),
          let lightingGenerationId = reader.uint64(at: 56),
          let outputGenerationId = reader.uint64(at: 64),
          let worldIdentity = reader.uint64(at: 72),
          let dimensionIdentity = reader.uint64(at: 80),
          let resetMask = reader.uint64(at: 88),
          let featureMask = reader.uint64(at: 96),
          let renderContractMode = reader.uint32(at: 104),
          let lightingModel = reader.uint32(at: 108),
          let outputMode = reader.uint32(at: 112),
          let executorKind = reader.uint32(at: 116),
          let lightingPreset = reader.uint32(at: 120),
          let renderWidth = reader.uint32(at: 124),
          let renderHeight = reader.uint32(at: 128),
          let displayWidth = reader.uint32(at: 132),
          let displayHeight = reader.uint32(at: 136),
          let inFlightSlot = reader.uint32(at: 140),
          let reservedFlags = reader.uint32(at: 144),
          let deltaSeconds = reader.float32(at: 148),
          let nearPlane = reader.float32(at: 152),
          let farPlane = reader.float32(at: 156),
          let jitterX = reader.float32(at: 160),
          let jitterY = reader.float32(at: 164),
          let exposure = reader.float32(at: 168),
          let preExposure = reader.float32(at: 172),
          let currentDisplayHeadroom = reader.float32(at: 176),
          let potentialDisplayHeadroom = reader.float32(at: 180),
          let reservedFloat = reader.float32(at: 184),
          let baseResourceBytes = reader.uint64(at: 192),
          let materialResourceBytes = reader.uint64(at: 200),
          let hdrResourceBytes = reader.uint64(at: 208),
          let advancedLightingResourceBytes = reader.uint64(at: 216),
          let upscaleResourceBytes = reader.uint64(at: 224),
          let interpolationResourceBytes = reader.uint64(at: 232),
          let diagnosticResourceBytes = reader.uint64(at: 240),
          let lightCount = reader.uint32(at: 248),
          let advancedPassCount = reader.uint32(at: 252),
          let advancedEncoderCount = reader.uint32(at: 256),
          let advancedPsoCount = reader.uint32(at: 260),
          let advancedWorkQueueCount = reader.uint32(at: 264),
          let advancedDispatchCount = reader.uint32(at: 268),
          let advancedUploadBytes = reader.uint64(at: 272) else {
        return (-1, nil)
    }
    guard renderContractMode <= 1, lightingModel <= 1, outputMode <= 1, executorKind <= 1,
          lightingPreset <= 3, reservedFlags == 0, reservedFloat == 0,
          featureMask & ~MetallumFrameStateAbiV4.knownFeatureBits == 0,
          resetMask & ~MetallumFrameStateAbiV4.knownResetBits == 0,
          (featureMask & MetallumFrameStateAbiV4.spatialBit) == 0
            || (featureMask & MetallumFrameStateAbiV4.temporalBit) == 0,
          (featureMask & MetallumFrameStateAbiV4.dynamicTemporalBit) == 0
            || (featureMask & MetallumFrameStateAbiV4.temporalBit) != 0,
          renderWidth > 0, renderHeight > 0, displayWidth > 0, displayHeight > 0 else {
        return (-4, nil)
    }
    guard inFlightSlot < 3, submitIndex % 3 == UInt64(inFlightSlot),
          deltaSeconds.isFinite, nearPlane.isFinite, farPlane.isFinite,
          jitterX.isFinite, jitterY.isFinite, exposure.isFinite, preExposure.isFinite,
          currentDisplayHeadroom.isFinite, potentialDisplayHeadroom.isFinite,
          deltaSeconds >= 0,
          nearPlane > 0, farPlane > nearPlane, abs(jitterX) <= 0.5, abs(jitterY) <= 0.5,
          exposure > 0, preExposure > 0, currentDisplayHeadroom >= 1,
          potentialDisplayHeadroom >= currentDisplayHeadroom else { return (-4, nil) }
    let signedLongMax = UInt64(Int64.max)
    let signedIntMax = UInt32(Int32.max)
    guard frameId <= signedLongMax, submitIndex <= signedLongMax,
          rendererGenerationId <= signedLongMax, historyGeneration <= signedLongMax,
          renderContractGenerationId <= signedLongMax, lightingGenerationId <= signedLongMax,
          outputGenerationId <= signedLongMax, worldIdentity <= signedLongMax,
          dimensionIdentity <= signedLongMax, baseResourceBytes <= signedLongMax,
          materialResourceBytes <= signedLongMax, hdrResourceBytes <= signedLongMax,
          advancedLightingResourceBytes <= signedLongMax, upscaleResourceBytes <= signedLongMax,
          interpolationResourceBytes <= signedLongMax, diagnosticResourceBytes <= signedLongMax,
          advancedUploadBytes <= signedLongMax, lightCount <= signedIntMax,
          advancedPassCount <= signedIntMax, advancedEncoderCount <= signedIntMax,
          advancedPsoCount <= signedIntMax, advancedWorkQueueCount <= signedIntMax,
          advancedDispatchCount <= signedIntMax else { return (-4, nil) }

    guard let currentCameraPosition = reader.float64x3(at: 280),
          let previousCameraPosition = reader.float64x3(at: 304),
          let currentView = reader.floatMatrix4x4(at: 328),
          let currentProjection = reader.floatMatrix4x4(at: 392),
          let currentUnjitteredView = reader.floatMatrix4x4(at: 456),
          let currentUnjitteredProjection = reader.floatMatrix4x4(at: 520),
          let previousView = reader.floatMatrix4x4(at: 584),
          let previousProjection = reader.floatMatrix4x4(at: 648),
          let previousUnjitteredView = reader.floatMatrix4x4(at: 712),
          let previousUnjitteredProjection = reader.floatMatrix4x4(at: 776) else {
        return (-4, nil)
    }
    if renderContractMode == 0 && lightingModel == 1 { return (-5, nil) }
    if renderContractMode == 0 && materialResourceBytes != 0 { return (-5, nil) }
    if lightingModel == 0 && (advancedLightingResourceBytes != 0 || lightCount != 0
        || advancedPassCount != 0 || advancedEncoderCount != 0 || advancedPsoCount != 0
        || advancedWorkQueueCount != 0 || advancedDispatchCount != 0
        || advancedUploadBytes != 0) {
        return (-5, nil)
    }
    if outputMode == 0 && hdrResourceBytes != 0 { return (-6, nil) }
    if featureMask & (MetallumFrameStateAbiV4.spatialBit | MetallumFrameStateAbiV4.temporalBit) == 0
        && upscaleResourceBytes != 0 {
        return (-7, nil)
    }
    if featureMask & MetallumFrameStateAbiV4.interpolationBit == 0
        && interpolationResourceBytes != 0 {
        return (-8, nil)
    }
    return (1, MetallumRendererFrameStateSnapshot(
        frameContractVersion: frameContractVersion,
        frameGraphVersion: frameGraphVersion,
        frameId: frameId,
        submitIndex: submitIndex,
        rendererGenerationId: rendererGenerationId,
        historyGeneration: historyGeneration,
        renderContractGenerationId: renderContractGenerationId,
        lightingGenerationId: lightingGenerationId,
        outputGenerationId: outputGenerationId,
        worldIdentity: worldIdentity,
        dimensionIdentity: dimensionIdentity,
        resetMask: resetMask,
        renderContractMode: renderContractMode,
        lightingModel: lightingModel,
        outputMode: outputMode,
        executorKind: executorKind,
        lightingPreset: lightingPreset,
        featureMask: featureMask,
        renderWidth: renderWidth,
        renderHeight: renderHeight,
        displayWidth: displayWidth,
        displayHeight: displayHeight,
        inFlightSlot: inFlightSlot,
        deltaSeconds: deltaSeconds,
        nearPlane: nearPlane,
        farPlane: farPlane,
        jitterX: jitterX,
        jitterY: jitterY,
        exposure: exposure,
        preExposure: preExposure,
        currentDisplayHeadroom: currentDisplayHeadroom,
        potentialDisplayHeadroom: potentialDisplayHeadroom,
        baseResourceBytes: baseResourceBytes,
        materialResourceBytes: materialResourceBytes,
        hdrResourceBytes: hdrResourceBytes,
        advancedLightingResourceBytes: advancedLightingResourceBytes,
        upscaleResourceBytes: upscaleResourceBytes,
        interpolationResourceBytes: interpolationResourceBytes,
        diagnosticResourceBytes: diagnosticResourceBytes,
        lightCount: lightCount,
        advancedPassCount: advancedPassCount,
        advancedEncoderCount: advancedEncoderCount,
        advancedPsoCount: advancedPsoCount,
        advancedWorkQueueCount: advancedWorkQueueCount,
        advancedDispatchCount: advancedDispatchCount,
        advancedUploadBytes: advancedUploadBytes,
        currentCameraPosition: currentCameraPosition,
        previousCameraPosition: previousCameraPosition,
        currentView: currentView,
        currentProjection: currentProjection,
        currentUnjitteredView: currentUnjitteredView,
        currentUnjitteredProjection: currentUnjitteredProjection,
        previousView: previousView,
        previousProjection: previousProjection,
        previousUnjitteredView: previousUnjitteredView,
        previousUnjitteredProjection: previousUnjitteredProjection
    ))
}

@_cdecl("metallum_validate_frame_state_v4")
public func metallum_validate_frame_state_v4(
    _ packet: UnsafeRawPointer?,
    _ byteSize: UInt64
) -> Int32 {
    parseFrameStateV4(packet, byteSize).0
}

@_cdecl("metallum_set_frame_state_v4")
public func metallum_set_frame_state_v4(
    _ packet: UnsafeRawPointer?,
    _ byteSize: UInt64
) -> Int32 {
    setFrameStateV4(packet, byteSize, stableGeometry: false)
}

@_cdecl("metallum_set_geometry_present_frame_state_v1")
public func metallum_set_geometry_present_frame_state_v1(
    _ packet: UnsafeRawPointer?,
    _ byteSize: UInt64
) -> Int32 {
    setFrameStateV4(packet, byteSize, stableGeometry: true)
}

private func setFrameStateV4(
    _ packet: UnsafeRawPointer?,
    _ byteSize: UInt64,
    stableGeometry: Bool
) -> Int32 {
    let (status, snapshot) = parseFrameStateV4(packet, byteSize)
    if status == 1, let snapshot {
        for device in NativeState.initializedDevices.values {
            guard prepareRendererGeneration(device: device, snapshot: snapshot) else {
                return -7
            }
        }
        NativeState.rendererFrameState.update(snapshot, stableGeometry: stableGeometry)
    }
    return status
}
