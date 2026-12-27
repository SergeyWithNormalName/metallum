import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

// MARK: - G3 bounded direct-source field

private let metallumGiDirectSourceAbiVersionV1: Int32 = 4
private let metallumGiDirectSourceLayoutBytesV1 = 160
private let metallumGiDirectSourceHeaderBytesV1 = 160
private let metallumGiDirectSourceBrickBytesV1 = 32
private let metallumGiDirectSourceCellBytesV1 = 80
private let metallumGiDirectSourceBytesV1 = 112
private let metallumGiDirectSourceStatsBytesV1 = 168
private let metallumGiDirectSourceCaptureDirectBytesV1 = 49_152
private let metallumGiDirectSourceCaptureGeometryBytesV1 = 1_024
private let metallumGiDirectSourceStatusOK: Int32 = 1
private let metallumGiDirectSourceStatusInvalid: Int32 = -1
private let metallumGiDirectSourceStatusBusy: Int32 = -2
private let metallumGiDirectSourceStatusStale: Int32 = -3
private let metallumGiDirectSourceStatusCaptureConsumed: Int32 = -4
private let metallumGiDirectSourceStatusWrongThread: Int32 = -5
private let metallumGiDirectSourceStatusRejected: Int32 = -6

// Benchmark-only asynchronous point capture of the private G3 textures.  This deliberately
// does not share the legacy slice capture: that path waits for the command buffer and is not
// safe to invoke while the renderer is presenting frames.
private let metallumGiDirectDebugProbeAbiVersionV1: Int32 = 2
private let metallumGiDirectDebugProbeLayoutBytesV1 = 64
private let metallumGiDirectDebugProbeMaxSamplesV1 = 7
private let metallumGiDirectDebugProbeRequestBytesV1 = 120
private let metallumGiDirectDebugProbeResultBytesV1 = 896
private let metallumGiDirectDebugProbeSampleBytesV1 = 104
private let metallumGiDirectDebugProbeReadbackRowBytesV1 = 256
private let metallumGiDirectDebugProbeReadbackBytesV1 =
    metallumGiDirectDebugProbeMaxSamplesV1 * 7 * metallumGiDirectDebugProbeReadbackRowBytesV1

private final class MetallumGiDirectDebugProbeV1 {
    let readback: MTLBuffer
    var sampleCount = 0
    var worldX = Array(repeating: Int32(0), count: metallumGiDirectDebugProbeMaxSamplesV1)
    var worldY = Array(repeating: Int32(0), count: metallumGiDirectDebugProbeMaxSamplesV1)
    var worldZ = Array(repeating: Int32(0), count: metallumGiDirectDebugProbeMaxSamplesV1)
    var localX = Array(repeating: Int32(0), count: metallumGiDirectDebugProbeMaxSamplesV1)
    var localY = Array(repeating: Int32(0), count: metallumGiDirectDebugProbeMaxSamplesV1)
    var localZ = Array(repeating: Int32(0), count: metallumGiDirectDebugProbeMaxSamplesV1)
    var worldGeneration: UInt64 = 0
    var clipmapGeneration: UInt64 = 0
    var paletteGeneration: UInt64 = 0
    var contentGeneration: UInt64 = 0
    var staticSourceEpoch: UInt64 = 0
    var environmentEpoch: UInt64 = 0
    var originX: Int32 = 0
    var originY: Int32 = 0
    var originZ: Int32 = 0
    var inFlight = false
    var completed = false
    var succeeded = false

    init?(device: MTLDevice) {
        guard let readback = device.makeBuffer(
            length: metallumGiDirectDebugProbeReadbackBytesV1,
            options: .storageModeShared
        ) else { return nil }
        readback.label = "Metallum G3 benchmark debug probe readback"
        self.readback = readback
    }
}

@inline(__always)
private func metallumGiDebugFloorDiv(_ value: Int64, _ divisor: Int64) -> Int64 {
    let quotient = value / divisor
    let remainder = value % divisor
    return remainder < 0 ? quotient - 1 : quotient
}

// This is an exact raw-byte FFM ABI.  All fields are naturally aligned and the
// layout export below refuses to run if Swift changes a stride unexpectedly.
public struct MetallumGiDirectSourceHeaderV1 {
    public var abiVersion: UInt32
    public var headerBytes: UInt32
    public var worldGeneration: UInt64
    public var clipmapGeneration: UInt64
    public var paletteGeneration: UInt64
    public var contentGeneration: UInt64
    public var staticSourceEpoch: UInt64
    public var environmentEpoch: UInt64
    public var origin0X: Int32
    public var origin0Y: Int32
    public var origin0Z: Int32
    public var origin1X: Int32
    public var origin1Y: Int32
    public var origin1Z: Int32
    public var origin2X: Int32
    public var origin2Y: Int32
    public var origin2Z: Int32
    public var sunDirectionAndEnabled: SIMD4<Float>
    public var sunRgbAndEnabled: SIMD4<Float>
    public var skyRgbAndEnabled: SIMD4<Float>
    public var dirtyBrickCount: UInt32
    public var sourceCount: UInt32
    public var flags: UInt32
    public var reserved0: UInt32
}

public struct MetallumGiDirectSourceBrickV1 {
    public var cascade: UInt32
    public var brickX: Int32
    public var brickY: Int32
    public var brickZ: Int32
    public var sourceOffset: UInt32
    public var sourceCount: UInt32
    public var stamp: UInt64
}

public struct MetallumGiDirectSourceStatsV1 {
    public var ready: Int32
    public var buildInFlight: Int32
    public var worldGeneration: UInt64
    public var clipmapGeneration: UInt64
    public var paletteGeneration: UInt64
    public var contentGeneration: UInt64
    public var staticSourceEpoch: UInt64
    public var environmentEpoch: UInt64
    public var persistentBytes: UInt64
    public var stagingBytes: UInt64
    public var readbackBytes: UInt64
    public var batches: UInt64
    public var dirtyBricks: UInt64
    public var geometryApplyDispatches: UInt64
    public var directInjectDispatches: UInt64
    public var staleRejects: UInt64
    public var busyRejects: UInt64
    public var rejectedCount: UInt64
    public var zeroSourceBatches: UInt64
    public var fullVolumeRebuilds: UInt64
    public var nearOriginX: Int32
    public var nearOriginY: Int32
    public var nearOriginZ: Int32
    public var padding0: Int32
}

private final class MetallumGiDirectSourceStagingSlotV1 {
    let header: MTLBuffer
    let bricks: MTLBuffer
    let cells: MTLBuffer
    let sources: MTLBuffer
    var busy = false

    init?(device: MTLDevice) {
        guard let header = device.makeBuffer(length: metallumGiDirectSourceHeaderBytesV1, options: .storageModeShared),
              let bricks = device.makeBuffer(length: MetallumGiDirectSourceContextV1.maxDirtyBricks * metallumGiDirectSourceBrickBytesV1, options: .storageModeShared),
              let cells = device.makeBuffer(length: MetallumGiDirectSourceContextV1.maxDirtyBricks * MetallumGiDirectSourceContextV1.cellsPerBrick * metallumGiDirectSourceCellBytesV1, options: .storageModeShared),
              let sources = device.makeBuffer(length: MetallumGiDirectSourceContextV1.maxSources * metallumGiDirectSourceBytesV1, options: .storageModeShared)
        else { return nil }
        header.label = "Metallum G3 direct header staging"
        bricks.label = "Metallum G3 direct brick staging"
        cells.label = "Metallum G3 direct cell staging"
        sources.label = "Metallum G3 direct source staging"
        self.header = header
        self.bricks = bricks
        self.cells = cells
        self.sources = sources
    }

    var allocatedBytes: UInt64 {
        UInt64(header.allocatedSize + bricks.allocatedSize + cells.allocatedSize + sources.allocatedSize)
    }
}

/// Strong, private hand-off used only by the frozen G4 context. No texture handle
/// crosses the FFM boundary and no CPU readback is involved in this dependency.
struct MetallumGiDirectTransportSnapshotV1 {
    let directFaceEnergy: MTLTexture
    let geometry: MTLTexture
    let worldGeneration: UInt64
    let clipmapGeneration: UInt64
    let paletteGeneration: UInt64
    let contentGeneration: UInt64
    let staticSourceEpoch: UInt64
    let environmentEpoch: UInt64
    let originX: Int32
    let originY: Int32
    let originZ: Int32
}

private struct MetallumGiDirectTopologyResetV1 {
    let originCellAndChildWords: SIMD4<Int32>
    let deltaCellsAndPreserve: SIMD4<Int32>
}

/// Exact native proof that all 192 G3 bricks were completed from one immutable
/// header tuple. Lifetime scheduler counters remain telemetry only: an older
/// completed generation must never satisfy a newer G4 admission by arithmetic.
private struct MetallumGiDirectPopulationEpochV1: Equatable {
    let worldGeneration: UInt64
    let clipmapGeneration: UInt64
    let paletteGeneration: UInt64
    let contentGeneration: UInt64
    let staticSourceEpoch: UInt64
    let environmentEpoch: UInt64
    let origin0X: Int32
    let origin0Y: Int32
    let origin0Z: Int32
    let origin1X: Int32
    let origin1Y: Int32
    let origin1Z: Int32
    let origin2X: Int32
    let origin2Y: Int32
    let origin2Z: Int32
    let sunDirectionAndEnabled: SIMD4<Float>
    let sunRgbAndEnabled: SIMD4<Float>
    let skyRgbAndEnabled: SIMD4<Float>

    init(_ header: MetallumGiDirectSourceHeaderV1) {
        worldGeneration = header.worldGeneration
        clipmapGeneration = header.clipmapGeneration
        paletteGeneration = header.paletteGeneration
        contentGeneration = header.contentGeneration
        staticSourceEpoch = header.staticSourceEpoch
        environmentEpoch = header.environmentEpoch
        origin0X = header.origin0X; origin0Y = header.origin0Y; origin0Z = header.origin0Z
        origin1X = header.origin1X; origin1Y = header.origin1Y; origin1Z = header.origin1Z
        origin2X = header.origin2X; origin2Y = header.origin2Y; origin2Z = header.origin2Z
        sunDirectionAndEnabled = header.sunDirectionAndEnabled
        sunRgbAndEnabled = header.sunRgbAndEnabled
        skyRgbAndEnabled = header.skyRgbAndEnabled
    }

    func matches(
        world: UInt64, clipmap: UInt64, palette: UInt64, content: UInt64,
        staticSources: UInt64, environment: UInt64,
        originX: Int32, originY: Int32, originZ: Int32
    ) -> Bool {
        worldGeneration == world && clipmapGeneration == clipmap
            && paletteGeneration == palette && contentGeneration == content
            && staticSourceEpoch == staticSources && environmentEpoch == environment
            && origin0X == originX && origin0Y == originY && origin0Z == originZ
    }

    func matchesCurrentContext(
        world: UInt64, clipmap: UInt64, palette: UInt64, content: UInt64,
        staticSources: UInt64, environment: UInt64, origins: [Int32]
    ) -> Bool {
        origins.count == 9 && matchesCurrentContext(
            world: world, clipmap: clipmap, palette: palette, content: content,
            staticSources: staticSources, environment: environment,
            origin0X: origins[0], origin0Y: origins[1], origin0Z: origins[2],
            origin1X: origins[3], origin1Y: origins[4], origin1Z: origins[5],
            origin2X: origins[6], origin2Y: origins[7], origin2Z: origins[8])
    }

    func matchesCurrentContext(
        world: UInt64, clipmap: UInt64, palette: UInt64, content: UInt64,
        staticSources: UInt64, environment: UInt64,
        origin0X: Int32, origin0Y: Int32, origin0Z: Int32,
        origin1X: Int32, origin1Y: Int32, origin1Z: Int32,
        origin2X: Int32, origin2Y: Int32, origin2Z: Int32
    ) -> Bool {
        worldGeneration == world && clipmapGeneration == clipmap
            && paletteGeneration == palette && contentGeneration == content
            && staticSourceEpoch == staticSources && environmentEpoch == environment
            && self.origin0X == origin0X && self.origin0Y == origin0Y
            && self.origin0Z == origin0Z
            && self.origin1X == origin1X && self.origin1Y == origin1Y
            && self.origin1Z == origin1Z
            && self.origin2X == origin2X && self.origin2Y == origin2Y
            && self.origin2Z == origin2Z
    }

    func hasSameStructuralPayload(as previous: MetallumGiDirectPopulationEpochV1) -> Bool {
        worldGeneration == previous.worldGeneration
            && clipmapGeneration == previous.clipmapGeneration
            && paletteGeneration == previous.paletteGeneration
            && environmentEpoch == previous.environmentEpoch
            && origin0X == previous.origin0X && origin0Y == previous.origin0Y
            && origin0Z == previous.origin0Z
            && origin1X == previous.origin1X && origin1Y == previous.origin1Y
            && origin1Z == previous.origin1Z
            && origin2X == previous.origin2X && origin2Y == previous.origin2Y
            && origin2Z == previous.origin2Z
            && sunDirectionAndEnabled == previous.sunDirectionAndEnabled
            && sunRgbAndEnabled == previous.sunRgbAndEnabled
            && skyRgbAndEnabled == previous.skyRgbAndEnabled
    }
}

struct MetallumGiTransportTelemetryAttachmentV1 {
    let attachmentId: UInt64
    let sourceStamp: UInt64
    let allocatedBytes: UInt64
    let residentBytes: UInt64
    let transportDispatches: UInt64
    let validSurfaceCount: UInt64
    let unknownCellCount: UInt64
    let fullVolumeBuilds: UInt64
    let staleRejects: UInt64
    let rejectedCount: UInt64
}

final class MetallumGiDirectSourceContextV1 {
    fileprivate static let cascadeCount = 3
    fileprivate static let edge = 32
    fileprivate static let brickEdge = 8
    fileprivate static let maxDirtyBricks = 16
    fileprivate static let maxSourcesPerBrick = 16
    fileprivate static let maxSources = maxDirtyBricks * maxSourcesPerBrick
    fileprivate static let cellsPerBrick = brickEdge * brickEdge * brickEdge
    private static let cellSizes = [1, 4, 8]

    private let device: MTLDevice
    private let commandQueue: MTLCommandQueue
    private let directTextures: [MTLTexture]
    private let geometryTextures: [MTLTexture]
    private let fineTopology: [MTLBuffer]
    private var fineTopologyOrigins = [Int32](repeating: Int32.min, count: 9)
    private var fineTopologyWorldGeneration: UInt64 = 0
    private var fineTopologyPaletteGeneration: UInt64 = 0
    private let clearPipeline: MTLComputePipelineState
    private let geometryPipeline: MTLComputePipelineState
    private let topologyResetPipeline: MTLComputePipelineState
    private let captureGeometryPipeline: MTLComputePipelineState
    private let injectPipeline: MTLComputePipelineState
    private let stagingSlots: [MetallumGiDirectSourceStagingSlotV1]
    private let captureReadback: MTLBuffer
    private let debugProbe: MetallumGiDirectDebugProbeV1?
    private let ownerThread: UInt64
    private let telemetryToken: UInt64
    private let condition = NSCondition()

    private var ready = false
    private var buildInFlight = false
    private var inFlightCommandBufferAddress: UInt = 0
    private var inFlightFenceAddress: UInt = 0
    private var inFlightPopulationEpoch: MetallumGiDirectPopulationEpochV1?
    private var inFlightPreservesNear = false
    private var inFlightNearBricks: UInt64 = 0
    private var admittedNearBricks: UInt64 = 0
    private var groupedNear = false
    private var groupFailed = false
    private var captureConsumed = false
    private var worldGeneration: UInt64
    private var clipmapGeneration: UInt64 = 0
    private var paletteGeneration: UInt64 = 0
    private var contentGeneration: UInt64 = 0
    private var staticSourceEpoch: UInt64 = 0
    private var environmentEpoch: UInt64 = 0
    private var origins = Array(repeating: Int32(0), count: cascadeCount * 3)
    private var batches: UInt64 = 0
    private var dirtyBricks: UInt64 = 0
    private var geometryApplyDispatches: UInt64 = 0
    private var directInjectDispatches: UInt64 = 0
    private var staleRejects: UInt64 = 0
    private var busyRejects: UInt64 = 0
    private var rejectedCount: UInt64 = 0
    private var zeroSourceBatches: UInt64 = 0
    private var dirtyQueued: UInt64 = 0
    private var dirtyCompleted: UInt64 = 0
    private var dirtyDiscarded: UInt64 = 0
    private var pendingDirty: UInt64 = 0
    private var fullVolumeRebuilds: UInt64 = 0
    private var schedulerOwned = false
    private var populationEpoch: MetallumGiDirectPopulationEpochV1?
    private var populationMasks = (UInt64(0), UInt64(0), UInt64(0))
    private var populationCompleted = 0
    private var transportTelemetry: MetallumGiTransportTelemetryAttachmentV1?

    init?(device: MTLDevice, commandQueue: MTLCommandQueue, worldGeneration: UInt64) {
        guard worldGeneration > 0, objectAddress(commandQueue.device) == objectAddress(device) else { return nil }
        self.device = device
        self.commandQueue = commandQueue
        self.worldGeneration = worldGeneration
        self.ownerThread = UInt64(pthread_mach_thread_np(pthread_self()))

        func makeTexture(_ format: MTLPixelFormat, _ label: String, depth: Int = Self.edge) -> MTLTexture? {
            let descriptor = MTLTextureDescriptor()
            descriptor.textureType = .type3D
            descriptor.pixelFormat = format
            descriptor.width = Self.edge
            descriptor.height = Self.edge
            descriptor.depth = depth
            descriptor.mipmapLevelCount = 1
            descriptor.usage = [.shaderRead, .shaderWrite]
            descriptor.storageMode = .private
            let texture = device.makeTexture(descriptor: descriptor)
            texture?.label = label
            return texture
        }

        var directs: [MTLTexture] = []
        var geometry: [MTLTexture] = []
        for cascade in 0..<Self.cascadeCount {
            guard let direct = makeTexture(.rgba16Float, "Metallum G3 six-face RGB atlas cascade \(cascade)",
                                           depth: Self.edge * 6),
                  let state = makeTexture(.r8Uint, "Metallum G3 geometry state cascade \(cascade)")
            else { return nil }
            directs.append(direct)
            geometry.append(state)
        }
        var fineBuffers: [MTLBuffer] = []
        for words in [1, 3 * 32768, 17 * 32768] {
            guard let buffer = device.makeBuffer(length: words * 4, options: .storageModePrivate)
            else { return nil }
            buffer.label = "Metallum G3 accepted fine occupancy proof"
            fineBuffers.append(buffer)
        }
        self.fineTopology = fineBuffers
        var slots: [MetallumGiDirectSourceStagingSlotV1] = []
        for _ in 0..<3 {
            guard let slot = MetallumGiDirectSourceStagingSlotV1(device: device) else { return nil }
            slots.append(slot)
        }
        guard let readback = device.makeBuffer(
            length: metallumGiDirectSourceCaptureDirectBytesV1 + metallumGiDirectSourceCaptureGeometryBytesV1,
            options: .storageModeShared
        ) else { return nil }
        readback.label = "Metallum G3 direct diagnostic readback"
        let debugProbeEnabled = ProcessInfo.processInfo.environment[
            "METALLUM_GI_G6_DEBUG_PROBE"] == "1"
        let precreatedDebugProbe = debugProbeEnabled
            ? MetallumGiDirectDebugProbeV1(device: device) : nil
        if debugProbeEnabled, precreatedDebugProbe == nil {
            return nil
        }

        do {
            let library = try resolveBuiltinShaderLibrary(device: device, shaderSet: .giField)
            guard let clear = library.makeFunction(name: "metallum_gi_direct_clear_v1"),
                  let captureGeometry = library.makeFunction(name: "metallum_gi_direct_capture_geometry_slice_v1"),
                  let apply = library.makeFunction(name: "metallum_gi_direct_geometry_apply_v1"),
                  let topologyReset = library.makeFunction(name: "metallum_gi_direct_topology_reset_v1"),
                  let inject = library.makeFunction(name: "metallum_gi_direct_inject_v1")
            else { return nil }
            self.clearPipeline = try device.makeComputePipelineState(function: clear)
            self.captureGeometryPipeline = try device.makeComputePipelineState(function: captureGeometry)
            self.geometryPipeline = try device.makeComputePipelineState(function: apply)
            self.topologyResetPipeline = try device.makeComputePipelineState(function: topologyReset)
            self.injectPipeline = try device.makeComputePipelineState(function: inject)
        } catch {
            NSLog("[metallum] G3 direct field pipeline creation failed: %@", String(describing: error))
            return nil
        }
        self.directTextures = directs
        self.geometryTextures = geometry
        self.stagingSlots = slots
        self.captureReadback = readback
        self.debugProbe = precreatedDebugProbe
        self.telemetryToken = MetallumGlobalIlluminationTelemetryV1.activate()

        // Private textures have no defined initial contents.  One create-time clear
        // establishes the required exact-zero unknown field; it is never repeated
        // during steady-state dirty-brick updates.
        guard let commandBuffer = commandQueue.makeCommandBuffer(),
              let encoder = commandBuffer.makeComputeCommandEncoder() else {
            MetallumGlobalIlluminationTelemetryV1.deactivate(token: telemetryToken)
            return nil
        }
        encoder.label = "G3 direct create-time zero"
        encoder.setComputePipelineState(clearPipeline)
        for cascade in 0..<Self.cascadeCount {
            encoder.setTexture(geometryTextures[cascade], index: 0)
            encoder.setTexture(directTextures[cascade], index: 1)
            encoder.dispatchThreads(
                MTLSize(width: Self.edge, height: Self.edge, depth: Self.edge * 6),
                threadsPerThreadgroup: MTLSize(width: 4, height: 4, depth: 4))
        }
        encoder.endEncoding()
        commandBuffer.commit()
        commandBuffer.waitUntilCompleted()
        guard commandBuffer.status == .completed else {
            MetallumGlobalIlluminationTelemetryV1.deactivate(token: telemetryToken)
            return nil
        }
        publishTelemetryLocked()
    }

    deinit {
        MetallumGlobalIlluminationTelemetryV1.deactivate(token: telemetryToken)
    }

    private func isOwnerThread() -> Bool {
        UInt64(pthread_mach_thread_np(pthread_self())) == ownerThread
    }

    private func clearInFlightSourceIdentityLocked() {
        inFlightCommandBufferAddress = 0
        inFlightFenceAddress = 0
        inFlightPopulationEpoch = nil
        inFlightPreservesNear = false
        admittedNearBricks = 0
        groupedNear = false
    }

    private func persistentBytes() -> UInt64 {
        fineTopology.reduce(UInt64(0)) { $0 + UInt64($1.allocatedSize) }
            + zip(directTextures, geometryTextures).reduce(UInt64(0)) {
            $0 + UInt64($1.0.allocatedSize) + UInt64($1.1.allocatedSize)
        }
    }

    private func stagingBytes() -> UInt64 {
        stagingSlots.reduce(UInt64(0)) { $0 + $1.allocatedBytes }
    }

    private func publishTelemetryLocked() {
        let transport = transportTelemetry
        let fallbackFailure = rejectedCount > 0 || (transport?.rejectedCount ?? 0) > 0 ? 1 : 0
        let persistent = persistentBytes()
        let ownAllocated = persistent + stagingBytes() + UInt64(captureReadback.allocatedSize)
        let allocated = ownAllocated + (transport?.allocatedBytes ?? 0)
        let resident = persistent + (transport?.residentBytes ?? 0)
        MetallumGlobalIlluminationTelemetryV1.publish(token: telemetryToken, report: [
            "contract_version": transport == nil ? 2 : 3, "mode": "active",
            "resource_count": transport == nil ? 6 : 10, "pass_count": transport == nil ? 2 : 3,
            "binding_count": 0, "shader_symbol_count": 0,
            "allocated_bytes": allocated, "resident_bytes": resident,
            "valid_probes": transport?.validSurfaceCount ?? 0,
            "unknown_probes": transport?.unknownCellCount ?? 0,
            "dirty_queued_total": dirtyQueued, "dirty_completed_total": dirtyCompleted,
            "dirty_discarded_total": dirtyDiscarded, "dirty_pending": pendingDirty,
            "injection_dispatches": directInjectDispatches,
            "transport_dispatches": transport?.transportDispatches ?? 0,
            "full_volume_rebuilds": fullVolumeRebuilds,
            "source_epoch": staticSourceEpoch, "probe_epoch": contentGeneration,
            "field_epoch": transport?.fullVolumeBuilds ?? batches,
            "stale_cell_rejects": staleRejects + (transport?.staleRejects ?? 0),
            "reset_reasons": ["none": 0, "world_change": 0, "teleport": 0, "scroll": 0,
                              "source_epoch": 0, "explicit": 0, "device_reset": 0],
            "fallback_reasons": ["none": 0, "disabled": 0, "unavailable": 0, "invalid_input": 0,
                                 "stale_data": 0, "budget": 0, "native_failure": fallbackFailure]
        ])
    }

    func transportSnapshot(
        world: UInt64, clipmap: UInt64, palette: UInt64, content: UInt64,
        staticSources: UInt64, environment: UInt64,
        originX: Int32, originY: Int32, originZ: Int32
    ) -> MetallumGiDirectTransportSnapshotV1? {
        guard isOwnerThread() else { return nil }
        condition.lock()
        defer { condition.unlock() }
        let requiredPopulation = UInt64(Self.cascadeCount * 4 * 4 * 4)
        guard ready, !buildInFlight, schedulerOwned,
              pendingDirty == 0, dirtyCompleted >= requiredPopulation,
              dirtyCompleted <= dirtyQueued,
              dirtyDiscarded == dirtyQueued - dirtyCompleted,
              populationCompleted == Int(requiredPopulation),
              populationMasks.0 == UInt64.max,
              populationMasks.1 == UInt64.max,
              populationMasks.2 == UInt64.max,
              populationEpoch?.matches(
                world: world, clipmap: clipmap, palette: palette, content: content,
                staticSources: staticSources, environment: environment,
                originX: originX, originY: originY, originZ: originZ) == true,
              worldGeneration == world, clipmapGeneration == clipmap,
              paletteGeneration == palette, contentGeneration == content,
              staticSourceEpoch == staticSources, environmentEpoch == environment,
              origins[0] == originX, origins[1] == originY, origins[2] == originZ
        else { return nil }
        return MetallumGiDirectTransportSnapshotV1(
            directFaceEnergy: directTextures[0], geometry: geometryTextures[0],
            worldGeneration: worldGeneration, clipmapGeneration: clipmapGeneration,
            paletteGeneration: paletteGeneration, contentGeneration: contentGeneration,
            staticSourceEpoch: staticSourceEpoch, environmentEpoch: environmentEpoch,
            originX: origins[0], originY: origins[1], originZ: origins[2])
    }

    /// G6 hand-off for one scheduler-proven cascade. A settled source retains the strict
    /// no-writer gate. The only in-flight exception is an exact same-command-buffer hand-off:
    /// Java proves that the immutable accepted batch closes every selected-cascade gap, while
    /// native independently proves this command buffer, fence and complete admitted header.
    /// G3 updates that fence before G6 waits on it, and a failed shared command buffer publishes
    /// neither completion, so this path cannot expose a prior-submit or partially written field.
    func liveTransportSnapshot(
        commandBuffer: MTLCommandBuffer, fence: MTLFence?, cascade: Int,
        header: MetallumGiLiveHeaderV1
    ) -> MetallumGiDirectTransportSnapshotV1? {
        guard isOwnerThread(), cascade >= 0, cascade < Self.cascadeCount else { return nil }
        condition.lock()
        defer { condition.unlock() }
        guard origins.count == Self.cascadeCount * 3 else { return nil }
        let requestedOrigins = (
            header.origin0X, header.origin0Y, header.origin0Z,
            header.origin1X, header.origin1Y, header.origin1Z,
            header.origin2X, header.origin2Y, header.origin2Z)
        let populationMatches = populationEpoch?.matchesCurrentContext(
            world: header.worldGeneration, clipmap: header.clipmapGeneration,
            palette: header.paletteGeneration, content: header.contentGeneration,
            staticSources: header.staticSourceEpoch, environment: header.environmentEpoch,
            origin0X: requestedOrigins.0, origin0Y: requestedOrigins.1,
            origin0Z: requestedOrigins.2,
            origin1X: requestedOrigins.3, origin1Y: requestedOrigins.4,
            origin1Z: requestedOrigins.5,
            origin2X: requestedOrigins.6, origin2Y: requestedOrigins.7,
            origin2Z: requestedOrigins.8) == true
        let currentIdentityMatches = worldGeneration == header.worldGeneration
            && clipmapGeneration == header.clipmapGeneration
            && paletteGeneration == header.paletteGeneration
            && contentGeneration == header.contentGeneration
            && staticSourceEpoch == header.staticSourceEpoch
            && environmentEpoch == header.environmentEpoch
            && origins[0] == requestedOrigins.0 && origins[1] == requestedOrigins.1
            && origins[2] == requestedOrigins.2 && origins[3] == requestedOrigins.3
            && origins[4] == requestedOrigins.4 && origins[5] == requestedOrigins.5
            && origins[6] == requestedOrigins.6 && origins[7] == requestedOrigins.7
            && origins[8] == requestedOrigins.8
        let settled = ready && !buildInFlight
            && populationMatches && currentIdentityMatches
        let sameCommandProjected = buildInFlight && !groupedNear
            && commandBuffer.status == .notEnqueued
            && inFlightCommandBufferAddress == objectAddress(commandBuffer)
            && fence.map { inFlightFenceAddress == objectAddress($0) } == true
            && inFlightPopulationEpoch?.matchesCurrentContext(
                world: header.worldGeneration, clipmap: header.clipmapGeneration,
                palette: header.paletteGeneration, content: header.contentGeneration,
                staticSources: header.staticSourceEpoch, environment: header.environmentEpoch,
                origin0X: requestedOrigins.0, origin0Y: requestedOrigins.1,
                origin0Z: requestedOrigins.2,
                origin1X: requestedOrigins.3, origin1Y: requestedOrigins.4,
                origin1Z: requestedOrigins.5,
                origin2X: requestedOrigins.6, origin2Y: requestedOrigins.7,
                origin2Z: requestedOrigins.8) == true
        // An unrelated outer write must never grant access to a pending
        // direct texel. Only the already-complete C0 textures can be reused.
        let unchangedNear = cascade == 0 && buildInFlight && inFlightPreservesNear
            && populationMatches && currentIdentityMatches
            && inFlightPopulationEpoch == populationEpoch
        guard schedulerOwned, settled || sameCommandProjected || unchangedNear
        else { return nil }
        let selectedOrigin: (Int32, Int32, Int32) = switch cascade {
        case 0: (requestedOrigins.0, requestedOrigins.1, requestedOrigins.2)
        case 1: (requestedOrigins.3, requestedOrigins.4, requestedOrigins.5)
        default: (requestedOrigins.6, requestedOrigins.7, requestedOrigins.8)
        }
        return MetallumGiDirectTransportSnapshotV1(
            directFaceEnergy: directTextures[cascade], geometry: geometryTextures[cascade],
            worldGeneration: header.worldGeneration,
            clipmapGeneration: header.clipmapGeneration,
            paletteGeneration: header.paletteGeneration,
            contentGeneration: header.contentGeneration,
            staticSourceEpoch: header.staticSourceEpoch,
            environmentEpoch: header.environmentEpoch,
            originX: selectedOrigin.0, originY: selectedOrigin.1,
            originZ: selectedOrigin.2)
    }

    func bindFineTopology(encoder: MTLRenderCommandEncoder, params: UnsafeMutableRawPointer) {
        encoder.setVertexBuffer(fineTopology[1], offset: 0, index: 28)
        encoder.setVertexBuffer(fineTopology[2], offset: 0, index: 29)
        condition.lock()
        let published = fineTopologyWorldGeneration != 0
        condition.unlock()
        for cascade in 0..<3 {
            let input = cascade * 3
            let output = 160 + cascade * 16
            params.storeBytes(of: fineTopologyOrigins[input], toByteOffset: output, as: Int32.self)
            params.storeBytes(of: fineTopologyOrigins[input + 1], toByteOffset: output + 4, as: Int32.self)
            params.storeBytes(of: fineTopologyOrigins[input + 2], toByteOffset: output + 8, as: Int32.self)
            let words: Int32 = published ? (cascade == 1 ? 3 : 17) : 0
            params.storeBytes(of: words, toByteOffset: output + 12, as: Int32.self)
        }
    }

    func isTransportAttachmentOwnerThread() -> Bool {
        isOwnerThread()
    }

    func isTransportAttachmentCompatible(
        device: MTLDevice, commandQueue: MTLCommandQueue
    ) -> Bool {
        objectAddress(self.device) == objectAddress(device)
            && objectAddress(self.commandQueue) == objectAddress(commandQueue)
    }

    @discardableResult
    func attachTransportTelemetry(_ attachment: MetallumGiTransportTelemetryAttachmentV1) -> Bool {
        guard attachment.attachmentId != 0 else { return false }
        condition.lock()
        if let current = transportTelemetry,
           current.attachmentId != attachment.attachmentId {
            condition.unlock()
            return false
        }
        transportTelemetry = attachment
        publishTelemetryLocked()
        condition.unlock()
        return true
    }

    func detachTransportTelemetry(attachmentId: UInt64) {
        guard attachmentId != 0 else { return }
        condition.lock()
        if transportTelemetry?.attachmentId == attachmentId {
            transportTelemetry = nil
            publishTelemetryLocked()
        }
        condition.unlock()
    }

    private func rejectLocked(_ status: Int32, dirty: UInt64 = 0) -> Int32 {
        if status == metallumGiDirectSourceStatusStale { staleRejects &+= 1 }
        if status == metallumGiDirectSourceStatusBusy { busyRejects &+= 1 }
        if status == metallumGiDirectSourceStatusRejected || status == metallumGiDirectSourceStatusInvalid {
            rejectedCount &+= 1
        }
        if dirty > 0 && !schedulerOwned { dirtyDiscarded &+= dirty }
        publishTelemetryLocked()
        return status
    }

    private func headerIsNewerOrEqual(_ header: MetallumGiDirectSourceHeaderV1) -> Bool {
        if header.worldGeneration != worldGeneration {
            return header.worldGeneration > worldGeneration
        }
        return header.clipmapGeneration >= clipmapGeneration
            && header.paletteGeneration >= paletteGeneration && header.contentGeneration >= contentGeneration
            && header.staticSourceEpoch >= staticSourceEpoch && header.environmentEpoch >= environmentEpoch
    }

    func encodeDirty(
        commandBuffer: MTLCommandBuffer, fence: MTLFence?,
        rawHeader: UnsafeRawPointer, headerBytes: UInt64,
        rawBricks: UnsafeRawPointer, bricksBytes: UInt64,
        rawCells: UnsafeRawPointer, cellsBytes: UInt64,
        rawSources: UnsafeRawPointer?, sourcesBytes: UInt64
    ) -> Int32 {
        guard isOwnerThread() else { return metallumGiDirectSourceStatusWrongThread }
        guard objectAddress(commandBuffer.device) == objectAddress(device), commandBuffer.status == .notEnqueued,
              headerBytes == UInt64(metallumGiDirectSourceHeaderBytesV1),
              MemoryLayout<MetallumGiDirectSourceHeaderV1>.size == metallumGiDirectSourceHeaderBytesV1,
              MemoryLayout<MetallumGiDirectSourceBrickV1>.size == metallumGiDirectSourceBrickBytesV1
        else { return metallumGiDirectSourceStatusInvalid }
        let header = rawHeader.load(as: MetallumGiDirectSourceHeaderV1.self)
        guard header.abiVersion == UInt32(metallumGiDirectSourceAbiVersionV1),
              header.headerBytes == UInt32(metallumGiDirectSourceHeaderBytesV1),
              header.flags == 0, header.reserved0 == 0,
              header.worldGeneration > 0, header.clipmapGeneration > 0, header.paletteGeneration > 0,
              header.contentGeneration > 0, header.staticSourceEpoch > 0, header.environmentEpoch > 0,
              header.dirtyBrickCount > 0 && header.dirtyBrickCount <= UInt32(Self.maxDirtyBricks),
              header.sourceCount <= UInt32(Self.maxSources),
              bricksBytes == UInt64(Int(header.dirtyBrickCount) * metallumGiDirectSourceBrickBytesV1),
              cellsBytes == UInt64(Int(header.dirtyBrickCount) * Self.cellsPerBrick * metallumGiDirectSourceCellBytesV1),
              sourcesBytes == UInt64(Int(header.sourceCount) * metallumGiDirectSourceBytesV1),
              header.sourceCount == 0 || rawSources != nil
        else { return metallumGiDirectSourceStatusInvalid }
        for index in 0..<Int(header.dirtyBrickCount) {
            let brick = rawBricks.advanced(by: index * metallumGiDirectSourceBrickBytesV1)
                .load(as: MetallumGiDirectSourceBrickV1.self)
            guard brick.cascade < UInt32(Self.cascadeCount), brick.brickX >= 0, brick.brickX < 4,
                  brick.brickY >= 0, brick.brickY < 4, brick.brickZ >= 0, brick.brickZ < 4,
                  brick.stamp > 0, brick.sourceCount <= UInt32(Self.maxSourcesPerBrick),
                  brick.sourceOffset <= header.sourceCount,
                  brick.sourceCount <= header.sourceCount - brick.sourceOffset
            else { return metallumGiDirectSourceStatusInvalid }
        }
        if let sources = rawSources {
            for index in 0..<Int(header.sourceCount) {
                let source = sources.advanced(by: index * metallumGiDirectSourceBytesV1)
                guard source.advanced(by: 96).load(as: UInt32.self) <= 3,
                      source.advanced(by: 100).load(as: UInt32.self) == 0,
                      source.advanced(by: 104).load(as: UInt32.self) == 0,
                      source.advanced(by: 108).load(as: UInt32.self) == 0
                else { return metallumGiDirectSourceStatusInvalid }
            }
        }
        let admittedPopulationEpoch = MetallumGiDirectPopulationEpochV1(header)
        var admittedPopulationMasks = (UInt64(0), UInt64(0), UInt64(0))
        for index in 0..<Int(header.dirtyBrickCount) {
            let brick = rawBricks.advanced(by: index * metallumGiDirectSourceBrickBytesV1)
                .load(as: MetallumGiDirectSourceBrickV1.self)
            let bit = Int(brick.brickX) + 4 * (Int(brick.brickY) + 4 * Int(brick.brickZ))
            switch Int(brick.cascade) {
            case 0: admittedPopulationMasks.0 |= UInt64(1) << bit
            case 1: admittedPopulationMasks.1 |= UInt64(1) << bit
            default: admittedPopulationMasks.2 |= UInt64(1) << bit
            }
        }
        let admittedPopulationMask0 = admittedPopulationMasks.0
        let admittedPopulationMask1 = admittedPopulationMasks.1
        let admittedPopulationMask2 = admittedPopulationMasks.2
        for index in 0..<(Int(header.dirtyBrickCount) * Self.cellsPerBrick) {
            let state = rawCells.advanced(by: index * metallumGiDirectSourceCellBytesV1 + 8).load(as: UInt8.self)
            guard state <= 3,
                  rawCells.advanced(by: index * metallumGiDirectSourceCellBytesV1 + 15).load(as: UInt8.self) <= 63
            else { return metallumGiDirectSourceStatusInvalid }
        }

        let nearOnly = admittedPopulationMask0 != 0 && admittedPopulationMask1 == 0
            && admittedPopulationMask2 == 0 && admittedPopulationMask0.nonzeroBitCount == Int(header.dirtyBrickCount)
            && objectAddress(commandBuffer.commandQueue) == objectAddress(commandQueue)
            && fence.map { objectAddress($0.device) == objectAddress(device) } == true
        condition.lock()
        let canAppend = schedulerOwned && nearOnly && !groupFailed && inFlightNearBricks != 0
            && inFlightPopulationEpoch == admittedPopulationEpoch
            && admittedNearBricks & admittedPopulationMask0 == 0
            && inFlightCommandBufferAddress != objectAddress(commandBuffer)
            && fence.map { objectAddress($0) == inFlightFenceAddress } == true
        guard !buildInFlight || canAppend else {
            let result = rejectLocked(metallumGiDirectSourceStatusBusy)
            condition.unlock()
            return result
        }
        guard headerIsNewerOrEqual(header) else {
            // The stale batch was rejected before admission, so it never entered the native
            // dirty queue. Account the stale epoch, but keep queued/drained algebra exact.
            let result = rejectLocked(metallumGiDirectSourceStatusStale)
            condition.unlock()
            return result
        }
        guard let slot = stagingSlots.first(where: { !$0.busy }) else {
            let result = rejectLocked(metallumGiDirectSourceStatusBusy)
            condition.unlock()
            return result
        }
        let compatibleTopology = fineTopologyWorldGeneration == header.worldGeneration
            && fineTopologyPaletteGeneration == header.paletteGeneration
        inFlightPreservesNear = ready && schedulerOwned && admittedPopulationMask0 == 0
            && populationEpoch == admittedPopulationEpoch
        if populationEpoch != admittedPopulationEpoch {
            populationEpoch = admittedPopulationEpoch
            populationMasks = (0, 0, 0)
            populationCompleted = 0
        }
        if buildInFlight {
            groupedNear = true
        } else {
            groupFailed = false
        }
        if nearOnly && schedulerOwned {
            inFlightNearBricks |= admittedPopulationMask0
            admittedNearBricks |= admittedPopulationMask0
        }
        slot.busy = true
        buildInFlight = true
        inFlightCommandBufferAddress = objectAddress(commandBuffer)
        inFlightFenceAddress = fence.map(objectAddress) ?? 0
        inFlightPopulationEpoch = admittedPopulationEpoch
        ready = false
        captureConsumed = false
        if !schedulerOwned {
            pendingDirty = UInt64(header.dirtyBrickCount)
            dirtyQueued &+= pendingDirty
        }
        condition.unlock()

        slot.header.contents().copyMemory(from: rawHeader, byteCount: metallumGiDirectSourceHeaderBytesV1)
        slot.bricks.contents().copyMemory(from: rawBricks, byteCount: Int(bricksBytes))
        slot.cells.contents().copyMemory(from: rawCells, byteCount: Int(cellsBytes))
        if let rawSources, sourcesBytes > 0 {
            slot.sources.contents().copyMemory(from: rawSources, byteCount: Int(sourcesBytes))
        }
        let pass = MTLComputePassDescriptor()
        attachGpuTiming(pass, commandBuffer: commandBuffer, stage: .giInject)
        guard let encoder = trackedMakeComputeCommandEncoder(commandBuffer, descriptor: pass) else {
            condition.lock()
            slot.busy = false
            inFlightNearBricks &= ~admittedPopulationMask0
            if inFlightNearBricks == 0 {
                buildInFlight = false
                clearInFlightSourceIdentityLocked()
            }
            if !schedulerOwned { pendingDirty = 0 }
            let result = rejectLocked(metallumGiDirectSourceStatusRejected, dirty: UInt64(header.dirtyBrickCount))
            condition.broadcast(); condition.unlock()
            return result
        }
        encoder.label = "G3 bounded direct-source dirty bricks"
        if let fence { encoder.waitForFence(fence) }
        for cascade in 1..<3 {
            let offset = cascade * 3
            let requested = cascade == 1
                ? SIMD3(header.origin1X, header.origin1Y, header.origin1Z)
                : SIMD3(header.origin2X, header.origin2Y, header.origin2Z)
            let previous = SIMD3(fineTopologyOrigins[offset], fineTopologyOrigins[offset + 1],
                                 fineTopologyOrigins[offset + 2])
            if !compatibleTopology || requested != previous {
                let cellSize: Int32 = cascade == 1 ? 4 : 8
                let origin = requested / cellSize
                // Dividing both block origins by at least four bounds their difference in Int32.
                let delta = origin &- (previous / cellSize)
                let preserve = compatibleTopology && (0..<3).allSatisfy { axis in
                    requested[axis] % cellSize == 0 && previous[axis] % cellSize == 0
                        && abs(delta[axis]) < Int32(Self.edge)
                }
                var reset = MetallumGiDirectTopologyResetV1(
                    originCellAndChildWords: SIMD4(origin.x, origin.y, origin.z, cascade == 1 ? 2 : 16),
                    deltaCellsAndPreserve: SIMD4(delta.x, delta.y, delta.z, preserve ? 1 : 0))
                // Ring slots represent world cells, so only newly exposed cells need a clear.
                encoder.setComputePipelineState(topologyResetPipeline)
                encoder.setBuffer(fineTopology[cascade], offset: 0, index: 0)
                encoder.setBytes(&reset, length: MemoryLayout<MetallumGiDirectTopologyResetV1>.stride, index: 1)
                encoder.dispatchThreads(MTLSize(width: 32768, height: 1, depth: 1),
                    threadsPerThreadgroup: MTLSize(width: 256, height: 1, depth: 1))
                fineTopologyOrigins[offset] = requested.x
                fineTopologyOrigins[offset + 1] = requested.y
                fineTopologyOrigins[offset + 2] = requested.z
            }
        }
        condition.lock()
        fineTopologyWorldGeneration = header.worldGeneration
        fineTopologyPaletteGeneration = header.paletteGeneration
        condition.unlock()
        encoder.memoryBarrier(scope: .buffers)
        for index in 0..<Int(header.dirtyBrickCount) {
            let brick = rawBricks.advanced(by: index * metallumGiDirectSourceBrickBytesV1)
                .load(as: MetallumGiDirectSourceBrickV1.self)
            let brickOffset = index * metallumGiDirectSourceBrickBytesV1
            let cellOffset = index * Self.cellsPerBrick * metallumGiDirectSourceCellBytesV1
            let size = MTLSize(width: Self.brickEdge, height: Self.brickEdge, depth: Self.brickEdge)
            let group = MTLSize(width: 4, height: 4, depth: 4)
            encoder.setComputePipelineState(geometryPipeline)
            encoder.setBuffer(slot.header, offset: 0, index: 0)
            encoder.setBuffer(slot.bricks, offset: brickOffset, index: 1)
            encoder.setBuffer(slot.cells, offset: cellOffset, index: 2)
            encoder.setTexture(geometryTextures[Int(brick.cascade)], index: 0)
            encoder.setBuffer(fineTopology[Int(brick.cascade)], offset: 0, index: 3)
            encoder.dispatchThreads(size, threadsPerThreadgroup: group)
        }
        encoder.memoryBarrier(scope: [.textures, .buffers])
        for index in 0..<Int(header.dirtyBrickCount) {
            let brick = rawBricks.advanced(by: index * metallumGiDirectSourceBrickBytesV1)
                .load(as: MetallumGiDirectSourceBrickV1.self)
            let brickOffset = index * metallumGiDirectSourceBrickBytesV1
            let cellOffset = index * Self.cellsPerBrick * metallumGiDirectSourceCellBytesV1
            let size = MTLSize(width: Self.brickEdge, height: Self.brickEdge, depth: Self.brickEdge)
            let group = MTLSize(width: 4, height: 4, depth: 4)
            encoder.setComputePipelineState(injectPipeline)
            encoder.setBuffer(slot.header, offset: 0, index: 0)
            encoder.setBuffer(slot.bricks, offset: brickOffset, index: 1)
            encoder.setBuffer(slot.cells, offset: cellOffset, index: 2)
            encoder.setBuffer(slot.sources, offset: 0, index: 3)
            encoder.setTexture(geometryTextures[Int(brick.cascade)], index: 0)
            encoder.setTexture(directTextures[Int(brick.cascade)], index: 1)
            encoder.dispatchThreads(size, threadsPerThreadgroup: group)
        }
        if let fence { encoder.updateFence(fence) }
        trackedEndEncoding(encoder)
        commandBuffer.addCompletedHandler { [self, slot] completed in
            condition.lock()
            slot.busy = false
            inFlightNearBricks &= ~admittedPopulationMask0
            if inFlightNearBricks == 0 {
                buildInFlight = false
                clearInFlightSourceIdentityLocked()
            }
            if !schedulerOwned { pendingDirty = 0 }
            if completed.status == .completed {
                if !buildInFlight && !groupFailed { ready = true }
                worldGeneration = header.worldGeneration
                clipmapGeneration = header.clipmapGeneration
                paletteGeneration = header.paletteGeneration
                contentGeneration = header.contentGeneration
                staticSourceEpoch = header.staticSourceEpoch
                environmentEpoch = header.environmentEpoch
                origins = [header.origin0X, header.origin0Y, header.origin0Z,
                           header.origin1X, header.origin1Y, header.origin1Z,
                           header.origin2X, header.origin2Y, header.origin2Z]
                batches &+= 1
                dirtyBricks &+= UInt64(header.dirtyBrickCount)
                if !schedulerOwned { dirtyCompleted &+= UInt64(header.dirtyBrickCount) }
                geometryApplyDispatches &+= UInt64(header.dirtyBrickCount)
                directInjectDispatches &+= UInt64(header.dirtyBrickCount)
                if header.sourceCount == 0 { zeroSourceBatches &+= 1 }
                if populationEpoch == admittedPopulationEpoch {
                    let new0 = admittedPopulationMask0 & ~populationMasks.0
                    let new1 = admittedPopulationMask1 & ~populationMasks.1
                    let new2 = admittedPopulationMask2 & ~populationMasks.2
                    populationMasks.0 |= admittedPopulationMask0
                    populationMasks.1 |= admittedPopulationMask1
                    populationMasks.2 |= admittedPopulationMask2
                    populationCompleted += new0.nonzeroBitCount
                        + new1.nonzeroBitCount + new2.nonzeroBitCount
                }
            } else {
                groupFailed = true
                ready = false
                // A failed write cannot prove the ring contents. The next batch must clear
                // both coarse grids before they can authorize retained receiver lighting.
                fineTopologyWorldGeneration = 0
                rejectedCount &+= 1
                if !schedulerOwned { dirtyDiscarded &+= UInt64(header.dirtyBrickCount) }
                NSLog("[metallum] G3 direct dirty encode failed: %@", String(describing: completed.error))
            }
            publishTelemetryLocked()
            condition.broadcast()
            condition.unlock()
        }
        return metallumGiDirectSourceStatusOK
    }

    func awaitReady(timeoutMilliseconds: UInt64) -> Int32 {
        guard isOwnerThread() else { return metallumGiDirectSourceStatusWrongThread }
        guard timeoutMilliseconds > 0 else { return metallumGiDirectSourceStatusInvalid }
        let deadline = Date(timeIntervalSinceNow: Double(timeoutMilliseconds) / 1_000.0)
        condition.lock()
        defer { condition.unlock() }
        while buildInFlight {
            if !condition.wait(until: deadline) { return metallumGiDirectSourceStatusBusy }
        }
        return ready ? metallumGiDirectSourceStatusOK : metallumGiDirectSourceStatusInvalid
    }

    /// Adopts a zero-dirty logical epoch without touching any field resource or population proof.
    /// This is intentionally separate from reset: only metadata that cannot change field bytes may
    /// advance, and an in-flight writer must retire before the owner thread retries the adoption.
    func relabelMetadataOnly(rawHeader: UnsafeRawPointer, headerBytes: UInt64) -> Int32 {
        guard isOwnerThread() else { return metallumGiDirectSourceStatusWrongThread }
        guard headerBytes == UInt64(metallumGiDirectSourceHeaderBytesV1),
              MemoryLayout<MetallumGiDirectSourceHeaderV1>.size == metallumGiDirectSourceHeaderBytesV1
        else { return metallumGiDirectSourceStatusInvalid }
        let header = rawHeader.load(as: MetallumGiDirectSourceHeaderV1.self)
        guard header.abiVersion == UInt32(metallumGiDirectSourceAbiVersionV1),
              header.headerBytes == UInt32(metallumGiDirectSourceHeaderBytesV1),
              header.flags == 0, header.reserved0 == 0,
              header.worldGeneration > 0, header.clipmapGeneration > 0,
              header.paletteGeneration > 0, header.contentGeneration > 0,
              header.staticSourceEpoch > 0, header.environmentEpoch > 0,
              header.dirtyBrickCount == 0, header.sourceCount == 0
        else { return metallumGiDirectSourceStatusInvalid }
        let adoptedEpoch = MetallumGiDirectPopulationEpochV1(header)

        condition.lock()
        defer { condition.unlock() }
        guard !buildInFlight else { return rejectLocked(metallumGiDirectSourceStatusBusy) }
        guard ready, let currentEpoch = populationEpoch else {
            return rejectLocked(metallumGiDirectSourceStatusInvalid)
        }
        guard currentEpoch.matchesCurrentContext(
                  world: worldGeneration, clipmap: clipmapGeneration,
                  palette: paletteGeneration, content: contentGeneration,
                  staticSources: staticSourceEpoch, environment: environmentEpoch,
                  origins: origins),
              adoptedEpoch.hasSameStructuralPayload(as: currentEpoch),
              adoptedEpoch.contentGeneration >= contentGeneration,
              adoptedEpoch.staticSourceEpoch >= staticSourceEpoch
        else { return rejectLocked(metallumGiDirectSourceStatusStale) }

        contentGeneration = adoptedEpoch.contentGeneration
        staticSourceEpoch = adoptedEpoch.staticSourceEpoch
        populationEpoch = adoptedEpoch
        publishTelemetryLocked()
        return metallumGiDirectSourceStatusOK
    }

    func reset(world: UInt64, clipmap: UInt64, palette: UInt64, content: UInt64, staticSources: UInt64, environment: UInt64) -> Int32 {
        guard isOwnerThread() else { return metallumGiDirectSourceStatusWrongThread }
        guard world > 0, clipmap > 0, palette > 0, content > 0, staticSources > 0, environment > 0 else {
            return metallumGiDirectSourceStatusInvalid
        }
        condition.lock()
        defer { condition.unlock() }
        guard !buildInFlight else { return rejectLocked(metallumGiDirectSourceStatusBusy) }
        // This explicit owner-only reset is the trusted lifecycle boundary used before Java
        // enqueues all 192 bricks again. Resource reload may recreate G2/L3 child owners while
        // preserving the outer semantic world generation, so their counters may restart here.
        // Ordinary dirty headers still pass headerIsNewerOrEqual and cannot roll anything back.
        guard world >= worldGeneration
        else { return rejectLocked(metallumGiDirectSourceStatusStale) }
        worldGeneration = world; clipmapGeneration = clipmap; paletteGeneration = palette
        contentGeneration = content; staticSourceEpoch = staticSources; environmentEpoch = environment
        origins = Array(repeating: 0, count: Self.cascadeCount * 3)
        populationEpoch = nil
        populationMasks = (0, 0, 0)
        populationCompleted = 0
        fineTopologyWorldGeneration = 0
        ready = false; captureConsumed = false
        publishTelemetryLocked()
        return metallumGiDirectSourceStatusOK
    }

    func captureSliceOnce(cascade: Int32, slice: Int32, outDirect: UnsafeMutableRawPointer, directBytes: UInt64, outGeometry: UnsafeMutableRawPointer, geometryBytes: UInt64) -> Int32 {
        guard isOwnerThread() else { return metallumGiDirectSourceStatusWrongThread }
        guard cascade >= 0, cascade < Int32(Self.cascadeCount), slice >= 0, slice < Int32(Self.edge),
              directBytes == UInt64(metallumGiDirectSourceCaptureDirectBytesV1),
              geometryBytes == UInt64(metallumGiDirectSourceCaptureGeometryBytesV1)
        else { return metallumGiDirectSourceStatusInvalid }
        guard awaitReady(timeoutMilliseconds: 10_000) == metallumGiDirectSourceStatusOK else { return metallumGiDirectSourceStatusBusy }
        condition.lock()
        guard !captureConsumed else { condition.unlock(); return metallumGiDirectSourceStatusCaptureConsumed }
        let expectedWorld = worldGeneration
        condition.unlock()
        guard let commandBuffer = commandQueue.makeCommandBuffer(), let blit = commandBuffer.makeBlitCommandEncoder() else {
            return metallumGiDirectSourceStatusRejected
        }
        let c = Int(cascade)
        let facePlaneBytes = 8_192
        for face in 0..<6 {
            blit.copy(from: directTextures[c], sourceSlice: 0, sourceLevel: 0,
                      sourceOrigin: MTLOrigin(x: 0, y: 0, z: Int(slice) + face * Self.edge),
                      sourceSize: MTLSize(width: Self.edge, height: Self.edge, depth: 1), to: captureReadback,
                      destinationOffset: face * facePlaneBytes, destinationBytesPerRow: 256,
                      destinationBytesPerImage: facePlaneBytes)
        }
        blit.endEncoding()
        guard let compute = commandBuffer.makeComputeCommandEncoder() else { return metallumGiDirectSourceStatusRejected }
        var captureSlice = UInt32(slice)
        compute.setComputePipelineState(captureGeometryPipeline)
        compute.setBytes(&captureSlice, length: MemoryLayout<UInt32>.size, index: 0)
        compute.setTexture(geometryTextures[c], index: 0)
        compute.setBuffer(captureReadback, offset: Int(metallumGiDirectSourceCaptureDirectBytesV1), index: 1)
        compute.dispatchThreads(MTLSize(width: Self.edge, height: Self.edge, depth: 1),
                                threadsPerThreadgroup: MTLSize(width: 8, height: 8, depth: 1))
        compute.endEncoding(); commandBuffer.commit(); commandBuffer.waitUntilCompleted()
        guard commandBuffer.status == .completed else { return metallumGiDirectSourceStatusRejected }
        condition.lock()
        guard ready, !captureConsumed, worldGeneration == expectedWorld else { condition.unlock(); return metallumGiDirectSourceStatusStale }
        captureConsumed = true
        condition.unlock()
        memcpy(outDirect, captureReadback.contents(), Int(metallumGiDirectSourceCaptureDirectBytesV1))
        memcpy(outGeometry, captureReadback.contents().advanced(
            by: Int(metallumGiDirectSourceCaptureDirectBytesV1)), metallumGiDirectSourceCaptureGeometryBytesV1)
        return metallumGiDirectSourceStatusOK
    }

    private func debugProbeSnapshotStillMatches(_ probe: MetallumGiDirectDebugProbeV1) -> Bool {
        ready && !buildInFlight
            && worldGeneration == probe.worldGeneration
            && clipmapGeneration == probe.clipmapGeneration
            && paletteGeneration == probe.paletteGeneration
            && contentGeneration == probe.contentGeneration
            && staticSourceEpoch == probe.staticSourceEpoch
            && environmentEpoch == probe.environmentEpoch
            && origins.count >= 3
            && origins[0] == probe.originX && origins[1] == probe.originY
            && origins[2] == probe.originZ
    }

    /// Enqueues one 1x1 blit per direct/geometry pair.  Completion only marks the preallocated
    /// shared buffer readable; the render thread never waits for this benchmark diagnostic.
    func beginDebugProbe(rawRequest: UnsafeRawPointer, requestBytes: UInt64) -> Int32 {
        guard isOwnerThread(), requestBytes == UInt64(metallumGiDirectDebugProbeRequestBytesV1),
              rawRequest.loadUnaligned(as: Int32.self) == metallumGiDirectDebugProbeAbiVersionV1,
              let probe = debugProbe
        else { return metallumGiDirectSourceStatusRejected }
        let requestedCount = Int(rawRequest.loadUnaligned(fromByteOffset: 4, as: Int32.self))
        guard requestedCount > 0 && requestedCount <= metallumGiDirectDebugProbeMaxSamplesV1
        else { return metallumGiDirectSourceStatusInvalid }
        condition.lock()
        guard !probe.inFlight, ready, !buildInFlight, origins.count >= 3 else {
            condition.unlock(); return metallumGiDirectSourceStatusBusy
        }
        probe.sampleCount = requestedCount
        probe.worldGeneration = worldGeneration
        probe.clipmapGeneration = clipmapGeneration
        probe.paletteGeneration = paletteGeneration
        probe.contentGeneration = contentGeneration
        probe.staticSourceEpoch = staticSourceEpoch
        probe.environmentEpoch = environmentEpoch
        probe.originX = origins[0]; probe.originY = origins[1]; probe.originZ = origins[2]
        for index in 0..<requestedCount {
            let requestOffset = 8 + index * 16
            let x = rawRequest.loadUnaligned(fromByteOffset: requestOffset, as: Int32.self)
            let y = rawRequest.loadUnaligned(fromByteOffset: requestOffset + 4, as: Int32.self)
            let z = rawRequest.loadUnaligned(fromByteOffset: requestOffset + 8, as: Int32.self)
            let localX = metallumGiDebugFloorDiv(Int64(x) - Int64(probe.originX), 1)
            let localY = metallumGiDebugFloorDiv(Int64(y) - Int64(probe.originY), 1)
            let localZ = metallumGiDebugFloorDiv(Int64(z) - Int64(probe.originZ), 1)
            guard localX >= 0 && localX < Int64(Self.edge),
                  localY >= 0 && localY < Int64(Self.edge),
                  localZ >= 0 && localZ < Int64(Self.edge)
            else { condition.unlock(); return metallumGiDirectSourceStatusInvalid }
            probe.worldX[index] = x; probe.worldY[index] = y; probe.worldZ[index] = z
            probe.localX[index] = Int32(localX); probe.localY[index] = Int32(localY)
            probe.localZ[index] = Int32(localZ)
        }
        probe.inFlight = true; probe.completed = false; probe.succeeded = false
        condition.unlock()
        guard let commandBuffer = commandQueue.makeCommandBuffer(),
              let blit = commandBuffer.makeBlitCommandEncoder()
        else {
            condition.lock(); probe.inFlight = false; condition.unlock()
            return metallumGiDirectSourceStatusRejected
        }
        commandBuffer.label = "Metallum G3 benchmark debug probe"
        for index in 0..<requestedCount {
            let origin = MTLOrigin(x: Int(probe.localX[index]), y: Int(probe.localY[index]),
                                   z: Int(probe.localZ[index]))
            let sampleOffset = index * 7 * metallumGiDirectDebugProbeReadbackRowBytesV1
            for face in 0..<6 {
                let faceOrigin = MTLOrigin(x: origin.x, y: origin.y,
                    z: origin.z + face * Self.edge)
                blit.copy(from: directTextures[0], sourceSlice: 0, sourceLevel: 0,
                          sourceOrigin: faceOrigin, sourceSize: MTLSize(width: 1, height: 1, depth: 1),
                          to: probe.readback,
                          destinationOffset: sampleOffset + face * metallumGiDirectDebugProbeReadbackRowBytesV1,
                          destinationBytesPerRow: metallumGiDirectDebugProbeReadbackRowBytesV1,
                          destinationBytesPerImage: metallumGiDirectDebugProbeReadbackRowBytesV1)
            }
            blit.copy(from: geometryTextures[0], sourceSlice: 0, sourceLevel: 0,
                      sourceOrigin: origin, sourceSize: MTLSize(width: 1, height: 1, depth: 1),
                      to: probe.readback, destinationOffset: sampleOffset + 6 * metallumGiDirectDebugProbeReadbackRowBytesV1,
                      destinationBytesPerRow: metallumGiDirectDebugProbeReadbackRowBytesV1,
                      destinationBytesPerImage: metallumGiDirectDebugProbeReadbackRowBytesV1)
        }
        blit.endEncoding()
        commandBuffer.addCompletedHandler { [weak self, weak probe] completed in
            guard let self, let probe else { return }
            self.condition.lock()
            probe.inFlight = false
            probe.completed = true
            probe.succeeded = completed.status == .completed
            self.condition.unlock()
        }
        commandBuffer.commit()
        return metallumGiDirectSourceStatusOK
    }

    func pollDebugProbe(destination: UnsafeMutableRawPointer, destinationBytes: UInt64) -> Int32 {
        guard isOwnerThread(), destinationBytes == UInt64(metallumGiDirectDebugProbeResultBytesV1),
              let probe = debugProbe
        else { return metallumGiDirectSourceStatusRejected }
        condition.lock()
        guard !probe.inFlight else { condition.unlock(); return metallumGiDirectSourceStatusBusy }
        guard probe.completed else { condition.unlock(); return metallumGiDirectSourceStatusBusy }
        guard probe.succeeded else { probe.completed = false; condition.unlock(); return metallumGiDirectSourceStatusRejected }
        guard debugProbeSnapshotStillMatches(probe) else {
            probe.completed = false; condition.unlock(); return metallumGiDirectSourceStatusStale
        }
        destination.initializeMemory(as: UInt8.self, repeating: 0,
                                     count: metallumGiDirectDebugProbeResultBytesV1)
        destination.storeBytes(of: metallumGiDirectDebugProbeAbiVersionV1, toByteOffset: 0, as: Int32.self)
        destination.storeBytes(of: Int32(probe.sampleCount), toByteOffset: 4, as: Int32.self)
        destination.storeBytes(of: probe.worldGeneration, toByteOffset: 8, as: UInt64.self)
        destination.storeBytes(of: probe.clipmapGeneration, toByteOffset: 16, as: UInt64.self)
        destination.storeBytes(of: probe.paletteGeneration, toByteOffset: 24, as: UInt64.self)
        destination.storeBytes(of: probe.contentGeneration, toByteOffset: 32, as: UInt64.self)
        destination.storeBytes(of: probe.staticSourceEpoch, toByteOffset: 40, as: UInt64.self)
        destination.storeBytes(of: probe.environmentEpoch, toByteOffset: 48, as: UInt64.self)
        destination.storeBytes(of: probe.originX, toByteOffset: 56, as: Int32.self)
        destination.storeBytes(of: probe.originY, toByteOffset: 60, as: Int32.self)
        destination.storeBytes(of: probe.originZ, toByteOffset: 64, as: Int32.self)
        destination.storeBytes(of: (UInt32(1) << UInt32(probe.sampleCount)) - 1,
                               toByteOffset: 68, as: UInt32.self)
        let rawReadback = probe.readback.contents()
        for index in 0..<probe.sampleCount {
            let sampleOffset = 128 + index * metallumGiDirectDebugProbeSampleBytesV1
            destination.storeBytes(of: probe.worldX[index], toByteOffset: sampleOffset, as: Int32.self)
            destination.storeBytes(of: probe.worldY[index], toByteOffset: sampleOffset + 4, as: Int32.self)
            destination.storeBytes(of: probe.worldZ[index], toByteOffset: sampleOffset + 8, as: Int32.self)
            destination.storeBytes(of: probe.localX[index], toByteOffset: sampleOffset + 12, as: Int32.self)
            destination.storeBytes(of: probe.localY[index], toByteOffset: sampleOffset + 16, as: Int32.self)
            destination.storeBytes(of: probe.localZ[index], toByteOffset: sampleOffset + 20, as: Int32.self)
            let directOffset = index * 7 * metallumGiDirectDebugProbeReadbackRowBytesV1
            for face in 0..<6 {
                for channel in 0..<3 {
                    let bits = UInt16(littleEndian: rawReadback.loadUnaligned(
                        fromByteOffset: directOffset + face * metallumGiDirectDebugProbeReadbackRowBytesV1
                            + channel * 2, as: UInt16.self))
                    destination.storeBytes(of: Float(Float16(bitPattern: bits)),
                        toByteOffset: sampleOffset + 24 + (face * 3 + channel) * 4, as: Float.self)
                }
            }
            destination.storeBytes(of: rawReadback.loadUnaligned(
                fromByteOffset: directOffset + 6 * metallumGiDirectDebugProbeReadbackRowBytesV1,
                as: UInt8.self), toByteOffset: sampleOffset + 96, as: UInt8.self)
            destination.storeBytes(of: Int32(1), toByteOffset: sampleOffset + 100, as: Int32.self)
        }
        probe.completed = false
        condition.unlock()
        return metallumGiDirectSourceStatusOK
    }

    func stats() -> MetallumGiDirectSourceStatsV1? {
        guard isOwnerThread() else { return nil }
        condition.lock(); defer { condition.unlock() }
        return MetallumGiDirectSourceStatsV1(
            ready: ready ? 1 : 0, buildInFlight: buildInFlight ? 1 : 0,
            worldGeneration: worldGeneration, clipmapGeneration: clipmapGeneration,
            paletteGeneration: paletteGeneration, contentGeneration: contentGeneration,
            staticSourceEpoch: staticSourceEpoch, environmentEpoch: environmentEpoch,
            persistentBytes: persistentBytes(), stagingBytes: stagingBytes(), readbackBytes: UInt64(captureReadback.allocatedSize),
            batches: batches, dirtyBricks: dirtyBricks, geometryApplyDispatches: geometryApplyDispatches,
            directInjectDispatches: directInjectDispatches, staleRejects: staleRejects, busyRejects: busyRejects,
            rejectedCount: rejectedCount, zeroSourceBatches: zeroSourceBatches,
            fullVolumeRebuilds: fullVolumeRebuilds,
            nearOriginX: origins[0], nearOriginY: origins[1], nearOriginZ: origins[2], padding0: 0)
    }

    func publishScheduler(
        queued: UInt64, completed: UInt64, discarded: UInt64, pending: UInt64,
        fullVolumeRebuilds: UInt64
    ) -> Int32 {
        guard isOwnerThread(), completed <= queued, discarded <= queued - completed,
              pending == queued - completed - discarded
        else { return metallumGiDirectSourceStatusInvalid }
        condition.lock()
        schedulerOwned = true
        dirtyQueued = queued
        dirtyCompleted = completed
        dirtyDiscarded = discarded
        pendingDirty = pending
        self.fullVolumeRebuilds = fullVolumeRebuilds
        publishTelemetryLocked()
        condition.unlock()
        return metallumGiDirectSourceStatusOK
    }

    func releaseTelemetry() {
        MetallumGlobalIlluminationTelemetryV1.deactivate(token: telemetryToken)
    }
}

/// Validates opaque G3 capabilities before any Unmanaged cast. The registry retains a
/// strong reference for the full lookup, so deferred release cannot race a G4 encode.
enum MetallumGiDirectSourceContextRegistryV1 {
    private static let lock = NSLock()
    nonisolated(unsafe) private static var contexts: [UInt: MetallumGiDirectSourceContextV1] = [:]

    static func register(_ context: MetallumGiDirectSourceContextV1) -> UnsafeMutableRawPointer {
        let raw = Unmanaged.passRetained(context).toOpaque()
        lock.lock()
        contexts[UInt(bitPattern: raw)] = context
        lock.unlock()
        return raw
    }

    static func resolve(_ raw: UnsafeMutableRawPointer) -> MetallumGiDirectSourceContextV1? {
        lock.lock()
        let context = contexts[UInt(bitPattern: raw)]
        lock.unlock()
        return context
    }

    static func unregister(_ raw: UnsafeMutableRawPointer) -> MetallumGiDirectSourceContextV1? {
        lock.lock()
        let context = contexts.removeValue(forKey: UInt(bitPattern: raw))
        lock.unlock()
        guard context != nil else { return nil }
        _ = Unmanaged<MetallumGiDirectSourceContextV1>.fromOpaque(raw).takeRetainedValue()
        return context
    }
}

@_cdecl("metallum_gi_direct_source_abi_version_v1")
public func metallum_gi_direct_source_abi_version_v1() -> Int32 { metallumGiDirectSourceAbiVersionV1 }

@_cdecl("metallum_gi_direct_debug_probe_abi_version_v1")
public func metallum_gi_direct_debug_probe_abi_version_v1() -> Int32 {
    metallumGiDirectDebugProbeAbiVersionV1
}

@_cdecl("metallum_gi_direct_debug_probe_layout_v1")
public func metallum_gi_direct_debug_probe_layout_v1(
    _ destination: UnsafeMutableRawPointer?, _ destinationBytes: UInt64
) -> Int32 {
    guard let destination,
          destinationBytes >= UInt64(metallumGiDirectDebugProbeLayoutBytesV1)
    else { return metallumGiDirectSourceStatusInvalid }
    let words: [Int32] = [
        metallumGiDirectDebugProbeAbiVersionV1,
        Int32(metallumGiDirectDebugProbeLayoutBytesV1),
        Int32(metallumGiDirectDebugProbeRequestBytesV1),
        Int32(metallumGiDirectDebugProbeResultBytesV1),
        Int32(metallumGiDirectDebugProbeMaxSamplesV1),
        metallumGiDirectSourceStatusOK,
        metallumGiDirectSourceStatusInvalid,
        metallumGiDirectSourceStatusBusy,
        metallumGiDirectSourceStatusStale,
        metallumGiDirectSourceStatusWrongThread,
        metallumGiDirectSourceStatusRejected,
        Int32(metallumGiDirectDebugProbeReadbackBytesV1),
        0, 0, 0, 0
    ]
    words.withUnsafeBytes {
        destination.copyMemory(from: $0.baseAddress!,
                               byteCount: metallumGiDirectDebugProbeLayoutBytesV1)
    }
    return metallumGiDirectSourceStatusOK
}

@_cdecl("metallum_gi_direct_source_layout_v1")
public func metallum_gi_direct_source_layout_v1(_ destination: UnsafeMutableRawPointer?, _ destinationBytes: UInt64) -> Int32 {
    guard MemoryLayout<MetallumGiDirectSourceHeaderV1>.size == metallumGiDirectSourceHeaderBytesV1,
          MemoryLayout<MetallumGiDirectSourceBrickV1>.size == metallumGiDirectSourceBrickBytesV1,
          MemoryLayout<MetallumGiDirectSourceStatsV1>.size == metallumGiDirectSourceStatsBytesV1,
          let destination, destinationBytes >= UInt64(metallumGiDirectSourceLayoutBytesV1)
    else { return metallumGiDirectSourceStatusInvalid }
    let words: [Int32] = [
        metallumGiDirectSourceAbiVersionV1, Int32(metallumGiDirectSourceLayoutBytesV1),
        Int32(metallumGiDirectSourceHeaderBytesV1), Int32(metallumGiDirectSourceBrickBytesV1),
        Int32(metallumGiDirectSourceCellBytesV1), Int32(metallumGiDirectSourceBytesV1), Int32(metallumGiDirectSourceStatsBytesV1),
        Int32(MetallumGiDirectSourceContextV1.cascadeCount), Int32(MetallumGiDirectSourceContextV1.edge),
        Int32(MetallumGiDirectSourceContextV1.brickEdge), Int32(MetallumGiDirectSourceContextV1.maxDirtyBricks),
        Int32(MetallumGiDirectSourceContextV1.maxSourcesPerBrick), 3, 1, 4, 8,
        Int32(MTLPixelFormat.rgba16Float.rawValue), Int32(MTLPixelFormat.r8Uint.rawValue),
        metallumGiDirectSourceStatusStale, metallumGiDirectSourceStatusBusy,
        metallumGiDirectSourceStatusCaptureConsumed, metallumGiDirectSourceStatusWrongThread,
        metallumGiDirectSourceStatusRejected, Int32(metallumGiDirectSourceCaptureDirectBytesV1),
        Int32(metallumGiDirectSourceCaptureGeometryBytesV1),
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0
    ]
    words.withUnsafeBytes { destination.copyMemory(from: $0.baseAddress!, byteCount: metallumGiDirectSourceLayoutBytesV1) }
    return metallumGiDirectSourceStatusOK
}

@_cdecl("metallum_gi_direct_source_create_context_v1")
public func metallum_gi_direct_source_create_context_v1(_ rawDevice: UnsafeMutableRawPointer?, _ rawQueue: UnsafeMutableRawPointer?, _ worldGeneration: UInt64) -> UnsafeMutableRawPointer? {
    autoreleasepool {
        guard let rawDevice, let rawQueue,
              let device = Unmanaged<AnyObject>.fromOpaque(rawDevice).takeUnretainedValue() as? MTLDevice,
              let queue = Unmanaged<AnyObject>.fromOpaque(rawQueue).takeUnretainedValue() as? MTLCommandQueue,
              let context = MetallumGiDirectSourceContextV1(device: device, commandQueue: queue, worldGeneration: worldGeneration)
        else { return nil }
        return MetallumGiDirectSourceContextRegistryV1.register(context)
    }
}

@_cdecl("metallum_gi_direct_source_encode_dirty_v1")
public func metallum_gi_direct_source_encode_dirty_v1(
    _ rawContext: UnsafeMutableRawPointer?, _ rawCommandBuffer: UnsafeMutableRawPointer?, _ rawFence: UnsafeMutableRawPointer?,
    _ header: UnsafeRawPointer?, _ headerBytes: UInt64, _ bricks: UnsafeRawPointer?, _ bricksBytes: UInt64,
    _ cells: UnsafeRawPointer?, _ cellsBytes: UInt64, _ sources: UnsafeRawPointer?, _ sourcesBytes: UInt64
) -> Int32 {
    autoreleasepool {
        guard let rawContext, let rawCommandBuffer, let header, let bricks, let cells,
              let context = MetallumGiDirectSourceContextRegistryV1.resolve(rawContext),
              let commandBuffer = Unmanaged<AnyObject>.fromOpaque(rawCommandBuffer).takeUnretainedValue() as? MTLCommandBuffer
        else { return metallumGiDirectSourceStatusInvalid }
        let fence = rawFence.flatMap { Unmanaged<AnyObject>.fromOpaque($0).takeUnretainedValue() as? MTLFence }
        return context.encodeDirty(
            commandBuffer: commandBuffer, fence: fence, rawHeader: header, headerBytes: headerBytes,
            rawBricks: bricks, bricksBytes: bricksBytes, rawCells: cells, cellsBytes: cellsBytes,
            rawSources: sources, sourcesBytes: sourcesBytes)
    }
}

@_cdecl("metallum_gi_direct_source_await_ready_v1")
public func metallum_gi_direct_source_await_ready_v1(_ rawContext: UnsafeMutableRawPointer?, _ timeoutMilliseconds: UInt64) -> Int32 {
    guard let rawContext,
          let context = MetallumGiDirectSourceContextRegistryV1.resolve(rawContext)
    else { return metallumGiDirectSourceStatusInvalid }
    return context.awaitReady(timeoutMilliseconds: timeoutMilliseconds)
}

@_cdecl("metallum_gi_direct_source_relabel_v1")
public func metallum_gi_direct_source_relabel_v1(
    _ rawContext: UnsafeMutableRawPointer?, _ header: UnsafeRawPointer?, _ headerBytes: UInt64
) -> Int32 {
    guard let rawContext, let header,
          let context = MetallumGiDirectSourceContextRegistryV1.resolve(rawContext)
    else { return metallumGiDirectSourceStatusInvalid }
    return context.relabelMetadataOnly(rawHeader: header, headerBytes: headerBytes)
}

@_cdecl("metallum_gi_direct_source_reset_v1")
public func metallum_gi_direct_source_reset_v1(_ rawContext: UnsafeMutableRawPointer?, _ world: UInt64, _ clipmap: UInt64, _ palette: UInt64, _ content: UInt64, _ staticSources: UInt64, _ environment: UInt64) -> Int32 {
    guard let rawContext,
          let context = MetallumGiDirectSourceContextRegistryV1.resolve(rawContext)
    else { return metallumGiDirectSourceStatusInvalid }
    return context.reset(
        world: world, clipmap: clipmap, palette: palette, content: content, staticSources: staticSources, environment: environment)
}

@_cdecl("metallum_gi_direct_source_capture_slice_once_v1")
public func metallum_gi_direct_source_capture_slice_once_v1(_ rawContext: UnsafeMutableRawPointer?, _ cascade: Int32, _ slice: Int32, _ outDirect: UnsafeMutableRawPointer?, _ directBytes: UInt64, _ outGeometry: UnsafeMutableRawPointer?, _ geometryBytes: UInt64) -> Int32 {
    guard let rawContext, let outDirect, let outGeometry,
          let context = MetallumGiDirectSourceContextRegistryV1.resolve(rawContext)
    else { return metallumGiDirectSourceStatusInvalid }
    return context.captureSliceOnce(
        cascade: cascade, slice: slice, outDirect: outDirect, directBytes: directBytes, outGeometry: outGeometry, geometryBytes: geometryBytes)
}

@_cdecl("metallum_gi_direct_begin_debug_probe_v1")
public func metallum_gi_direct_begin_debug_probe_v1(
    _ rawContext: UnsafeMutableRawPointer?, _ request: UnsafeRawPointer?, _ requestBytes: UInt64
) -> Int32 {
    guard let rawContext, let request,
          let context = MetallumGiDirectSourceContextRegistryV1.resolve(rawContext)
    else { return metallumGiDirectSourceStatusInvalid }
    return context.beginDebugProbe(rawRequest: request, requestBytes: requestBytes)
}

@_cdecl("metallum_gi_direct_poll_debug_probe_v1")
public func metallum_gi_direct_poll_debug_probe_v1(
    _ rawContext: UnsafeMutableRawPointer?, _ destination: UnsafeMutableRawPointer?,
    _ destinationBytes: UInt64
) -> Int32 {
    guard let rawContext, let destination,
          let context = MetallumGiDirectSourceContextRegistryV1.resolve(rawContext)
    else { return metallumGiDirectSourceStatusInvalid }
    return context.pollDebugProbe(destination: destination, destinationBytes: destinationBytes)
}

@_cdecl("metallum_gi_direct_source_get_stats_v1")
public func metallum_gi_direct_source_get_stats_v1(_ rawContext: UnsafeMutableRawPointer?, _ destination: UnsafeMutableRawPointer?, _ destinationBytes: UInt64) -> Int32 {
    guard let rawContext, let destination, destinationBytes >= UInt64(metallumGiDirectSourceStatsBytesV1),
          let context = MetallumGiDirectSourceContextRegistryV1.resolve(rawContext),
          var stats = context.stats()
    else { return metallumGiDirectSourceStatusInvalid }
    destination.copyMemory(from: &stats, byteCount: metallumGiDirectSourceStatsBytesV1)
    return metallumGiDirectSourceStatusOK
}

@_cdecl("metallum_gi_direct_source_publish_scheduler_v1")
public func metallum_gi_direct_source_publish_scheduler_v1(
    _ rawContext: UnsafeMutableRawPointer?, _ queued: UInt64, _ completed: UInt64,
    _ discarded: UInt64, _ pending: UInt64, _ fullVolumeRebuilds: UInt64
) -> Int32 {
    guard let rawContext,
          let context = MetallumGiDirectSourceContextRegistryV1.resolve(rawContext)
    else { return metallumGiDirectSourceStatusInvalid }
    return context.publishScheduler(
            queued: queued, completed: completed, discarded: discarded, pending: pending,
            fullVolumeRebuilds: fullVolumeRebuilds)
}

@_cdecl("metallum_gi_direct_source_release_context_v1")
public func metallum_gi_direct_source_release_context_v1(_ rawContext: UnsafeMutableRawPointer?) {
    guard let rawContext,
          let context = MetallumGiDirectSourceContextRegistryV1.unregister(rawContext)
    else { return }
    context.releaseTelemetry()
}
