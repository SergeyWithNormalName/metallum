import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

// MARK: - G4 frozen one-bounce diffuse transport

let metallumGiTransportAbiVersionV1: Int32 = 1
private let metallumGiTransportLayoutBytesV1 = 160
let metallumGiTransportHeaderBytesV1 = 128
let metallumGiTransportCellBytesV1 = 16
private let metallumGiTransportStatsBytesV1 = 192
private let metallumGiTransportCaptureRgbaBytesV1 = 262_144
private let metallumGiTransportCaptureConfidenceBytesV1 = 32_768
let metallumGiTransportStatusOK: Int32 = 1
let metallumGiTransportStatusInvalid: Int32 = -1
let metallumGiTransportStatusBusy: Int32 = -2
let metallumGiTransportStatusStale: Int32 = -3
private let metallumGiTransportStatusCaptureConsumed: Int32 = -4
let metallumGiTransportStatusWrongThread: Int32 = -5
let metallumGiTransportStatusRejected: Int32 = -6

public struct MetallumGiTransportHeaderV1 {
    public var abiVersion: UInt32
    public var headerBytes: UInt32
    public var worldGeneration: UInt64
    public var clipmapGeneration: UInt64
    public var paletteGeneration: UInt64
    public var contentGeneration: UInt64
    public var staticSourceEpoch: UInt64
    public var environmentEpoch: UInt64
    public var originX: Int32
    public var originY: Int32
    public var originZ: Int32
    public var cellCount: UInt32
    public var iterationCount: UInt32
    public var maximumDistance: UInt32
    public var validSurfaceCount: UInt32
    public var unknownCellCount: UInt32
    public var formWeightNormalization: Float
    public var fp16AbsoluteTolerance: Float
    public var fp16RelativeTolerance: Float
    public var flags: UInt32
    public var sourceStamp: UInt64
    public var reserved0: UInt64
    public var reserved1: UInt64
}

public struct MetallumGiTransportStatsV1 {
    public var ready: Int32
    public var buildInFlight: Int32
    public var shaderLibraryMode: Int32
    public var padding0: Int32
    public var worldGeneration: UInt64
    public var clipmapGeneration: UInt64
    public var paletteGeneration: UInt64
    public var contentGeneration: UInt64
    public var staticSourceEpoch: UInt64
    public var environmentEpoch: UInt64
    public var persistentBytes: UInt64
    public var stagingBytes: UInt64
    public var readbackBytes: UInt64
    public var transportDispatches: UInt64
    public var validSurfaceCount: UInt64
    public var unknownCellCount: UInt64
    public var staleRejects: UInt64
    public var busyRejects: UInt64
    public var rejectedCount: UInt64
    public var sourceStamp: UInt64
    public var fullVolumeBuilds: UInt64
    public var accountedBytes: UInt64
    public var originX: Int32
    public var originY: Int32
    public var originZ: Int32
    public var cellCount: Int32
    public var iterationCount: Int32
    public var maximumDistance: Int32
    public var padding1: UInt64
}

private final class MetallumGiTransportAttachmentIdSourceV1: @unchecked Sendable {
    static let shared = MetallumGiTransportAttachmentIdSourceV1()

    private let lock = NSLock()
    private var nextId: UInt64 = 1

    func allocate() -> UInt64? {
        lock.lock()
        guard nextId != 0 else {
            lock.unlock()
            return nil
        }
        let result = nextId
        nextId &+= 1
        lock.unlock()
        return result
    }
}

final class MetallumGiTransportContextV1 {
    static let edge = 32
    static let cellCount = edge * edge * edge
    fileprivate static let iterationCount = 1
    fileprivate static let maximumDistance = 8
    private static let formWeightNormalization = Float(5.463719420620535)
    private static let fp16AbsoluteTolerance = Float(1.0 / 1024.0)
    private static let fp16RelativeTolerance = Float(1.0 / 512.0)

    private let device: MTLDevice
    private let commandQueue: MTLCommandQueue
    private let shRed: MTLTexture
    private let shGreen: MTLTexture
    private let shBlue: MTLTexture
    private let confidence: MTLTexture
    private let clearPipeline: MTLComputePipelineState
    private let transportPipeline: MTLComputePipelineState
    private let headerStaging: MTLBuffer
    private let cellStaging: MTLBuffer
    private let captureReadback: MTLBuffer
    private let shaderLibraryMode: Int32
    private let ownerThread: UInt64
    private let attachmentId: UInt64
    private let condition = NSCondition()

    private var directContext: MetallumGiDirectSourceContextV1?
    private var ready = false
    private var buildInFlight = false
    private var captureConsumed = false
    private var debugCaptureInFlight = false
    private var debugCaptureReady = false
    private var debugCaptureStamp: UInt64 = 0
    private var debugCaptureFailure: Int32 = 0
    private var worldGeneration: UInt64
    private var clipmapGeneration: UInt64 = 0
    private var paletteGeneration: UInt64 = 0
    private var contentGeneration: UInt64 = 0
    private var staticSourceEpoch: UInt64 = 0
    private var environmentEpoch: UInt64 = 0
    private var originX: Int32 = 0
    private var originY: Int32 = 0
    private var originZ: Int32 = 0
    private var sourceStamp: UInt64 = 0
    private var validSurfaceCount: UInt64 = 0
    private var unknownCellCount: UInt64 = 0
    private var transportDispatches: UInt64 = 0
    private var fullVolumeBuilds: UInt64 = 0
    private var staleRejects: UInt64 = 0
    private var busyRejects: UInt64 = 0
    private var rejectedCount: UInt64 = 0
    private var stale = false

    init?(device: MTLDevice, commandQueue: MTLCommandQueue, worldGeneration: UInt64) {
        guard worldGeneration > 0, objectAddress(commandQueue.device) == objectAddress(device),
              let attachmentId = MetallumGiTransportAttachmentIdSourceV1.shared.allocate()
        else {
            return nil
        }
        self.device = device
        self.commandQueue = commandQueue
        self.worldGeneration = worldGeneration
        self.ownerThread = UInt64(pthread_mach_thread_np(pthread_self()))
        self.attachmentId = attachmentId

        func makeTexture(_ format: MTLPixelFormat, _ label: String) -> MTLTexture? {
            let descriptor = MTLTextureDescriptor()
            descriptor.textureType = .type3D
            descriptor.pixelFormat = format
            descriptor.width = Self.edge
            descriptor.height = Self.edge
            descriptor.depth = Self.edge
            descriptor.mipmapLevelCount = 1
            descriptor.usage = [.shaderRead, .shaderWrite]
            descriptor.storageMode = .private
            let texture = device.makeTexture(descriptor: descriptor)
            texture?.label = label
            return texture
        }
        guard let shRed = makeTexture(.rgba16Float, "Metallum G4 frozen SH red"),
              let shGreen = makeTexture(.rgba16Float, "Metallum G4 frozen SH green"),
              let shBlue = makeTexture(.rgba16Float, "Metallum G4 frozen SH blue"),
              let confidence = makeTexture(.r8Unorm, "Metallum G4 frozen path confidence"),
              let header = device.makeBuffer(length: metallumGiTransportHeaderBytesV1, options: .storageModeShared),
              let cells = device.makeBuffer(length: Self.cellCount * metallumGiTransportCellBytesV1, options: .storageModeShared),
              let readback = device.makeBuffer(
                length: 4 * metallumGiTransportCaptureRgbaBytesV1 + 8 * metallumGiTransportCaptureConfidenceBytesV1,
                options: .storageModeShared)
        else { return nil }
        shRed.label = "Metallum G4 SH red"
        shGreen.label = "Metallum G4 SH green"
        shBlue.label = "Metallum G4 SH blue"
        confidence.label = "Metallum G4 confidence"
        header.label = "Metallum G4 frozen header staging"
        cells.label = "Metallum G4 accepted G2 cell staging"
        readback.label = "Metallum G4 one-shot diagnostic readback"

        do {
            let library = try resolveBuiltinShaderLibrary(device: device, shaderSet: .giTransport)
            guard let clear = library.makeFunction(name: "metallum_gi_transport_clear_v1"),
                  let transport = library.makeFunction(name: "metallum_gi_transport_jacobi_sh_v1")
            else { return nil }
            self.clearPipeline = try device.makeComputePipelineState(function: clear)
            self.transportPipeline = try device.makeComputePipelineState(function: transport)
        } catch {
            NSLog("[metallum] G4 frozen transport pipeline creation failed: %@", String(describing: error))
            return nil
        }
        switch existingBuiltinShaderState(device: device)?.snapshot().mode {
        case .precompiled: self.shaderLibraryMode = 1
        case .sourceFallback: self.shaderLibraryMode = 2
        default: return nil
        }
        self.shRed = shRed
        self.shGreen = shGreen
        self.shBlue = shBlue
        self.confidence = confidence
        self.headerStaging = header
        self.cellStaging = cells
        self.captureReadback = readback

        // Establish exact-zero contents once. The frame loop never reallocates or clears
        // these resources; each context accepts at most one immutable source epoch.
        guard let commandBuffer = commandQueue.makeCommandBuffer(),
              let encoder = commandBuffer.makeComputeCommandEncoder() else { return nil }
        encoder.label = "G4 frozen transport create-time zero"
        encoder.setComputePipelineState(clearPipeline)
        encoder.setTexture(shRed, index: 0)
        encoder.setTexture(shGreen, index: 1)
        encoder.setTexture(shBlue, index: 2)
        encoder.setTexture(confidence, index: 3)
        encoder.dispatchThreads(
            MTLSize(width: Self.edge, height: Self.edge, depth: Self.edge),
            threadsPerThreadgroup: MTLSize(width: 4, height: 4, depth: 4))
        encoder.endEncoding()
        commandBuffer.commit()
        commandBuffer.waitUntilCompleted()
        guard commandBuffer.status == .completed else { return nil }
    }

    deinit {
        directContext?.detachTransportTelemetry(attachmentId: attachmentId)
    }

    private func isOwnerThread() -> Bool {
        UInt64(pthread_mach_thread_np(pthread_self())) == ownerThread
    }

    func receiverOwnerThreadMatches() -> Bool {
        isOwnerThread()
    }

    func receiverFieldSnapshot() -> MetallumGiReceiverFieldSnapshotV1? {
        guard isOwnerThread() else { return nil }
        condition.lock()
        defer { condition.unlock() }
        return MetallumGiReceiverFieldSnapshotV1(
            device: device,
            shRed: shRed,
            shGreen: shGreen,
            shBlue: shBlue,
            confidence: confidence,
            originX: originX,
            originY: originY,
            originZ: originZ,
            ready: ready && !stale)
    }

    private func persistentBytes() -> UInt64 {
        UInt64(shRed.allocatedSize + shGreen.allocatedSize
            + shBlue.allocatedSize + confidence.allocatedSize)
    }

    private func stagingBytes() -> UInt64 {
        UInt64(headerStaging.allocatedSize + cellStaging.allocatedSize)
    }

    private func accountedBytes() -> UInt64 {
        persistentBytes() + stagingBytes() + UInt64(captureReadback.allocatedSize)
    }

    private func attachmentLocked() -> MetallumGiTransportTelemetryAttachmentV1 {
        MetallumGiTransportTelemetryAttachmentV1(
            attachmentId: attachmentId, sourceStamp: sourceStamp,
            allocatedBytes: accountedBytes(),
            residentBytes: persistentBytes(), transportDispatches: transportDispatches,
            validSurfaceCount: validSurfaceCount, unknownCellCount: unknownCellCount,
            fullVolumeBuilds: fullVolumeBuilds, staleRejects: staleRejects,
            rejectedCount: rejectedCount)
    }

    private func rejectLocked(_ status: Int32) -> Int32 {
        if status == metallumGiTransportStatusStale { staleRejects &+= 1 }
        if status == metallumGiTransportStatusBusy { busyRejects &+= 1 }
        if status == metallumGiTransportStatusRejected || status == metallumGiTransportStatusInvalid {
            rejectedCount &+= 1
        }
        return status
    }

    private func frozenHeaderMatches(_ header: MetallumGiTransportHeaderV1) -> Bool {
        header.worldGeneration == worldGeneration
            && header.clipmapGeneration == clipmapGeneration
            && header.paletteGeneration == paletteGeneration
            && header.contentGeneration == contentGeneration
            && header.staticSourceEpoch == staticSourceEpoch
            && header.environmentEpoch == environmentEpoch
            && header.originX == originX && header.originY == originY && header.originZ == originZ
            && header.sourceStamp == sourceStamp
    }

    func attachTelemetry(to direct: MetallumGiDirectSourceContextV1) -> Int32 {
        guard isOwnerThread() else { return metallumGiTransportStatusWrongThread }
        guard direct.isTransportAttachmentOwnerThread() else {
            return metallumGiTransportStatusWrongThread
        }
        guard direct.isTransportAttachmentCompatible(device: device, commandQueue: commandQueue) else {
            return metallumGiTransportStatusInvalid
        }

        condition.lock()
        let newlyBound: Bool
        if let current = directContext {
            guard current === direct else {
                condition.unlock()
                return metallumGiTransportStatusInvalid
            }
            newlyBound = false
        } else {
            directContext = direct
            newlyBound = true
        }
        let attachment = attachmentLocked()
        condition.unlock()

        guard direct.attachTransportTelemetry(attachment) else {
            if newlyBound {
                condition.lock()
                if directContext === direct { directContext = nil }
                condition.unlock()
            }
            return metallumGiTransportStatusBusy
        }
        return metallumGiTransportStatusOK
    }

    func encodeFrozen(
        direct: MetallumGiDirectSourceContextV1,
        commandBuffer: MTLCommandBuffer, fence: MTLFence?,
        rawHeader: UnsafeRawPointer, headerBytes: UInt64,
        rawCells: UnsafeRawPointer, cellsBytes: UInt64
    ) -> Int32 {
        guard isOwnerThread() else { return metallumGiTransportStatusWrongThread }
        guard objectAddress(commandBuffer.device) == objectAddress(device),
              commandBuffer.status == .notEnqueued,
              headerBytes == UInt64(metallumGiTransportHeaderBytesV1),
              cellsBytes == UInt64(Self.cellCount * metallumGiTransportCellBytesV1),
              MemoryLayout<MetallumGiTransportHeaderV1>.size == metallumGiTransportHeaderBytesV1,
              Int(bitPattern: rawHeader) % MemoryLayout<MetallumGiTransportHeaderV1>.alignment == 0,
              Int(bitPattern: rawCells) % MemoryLayout<UInt16>.alignment == 0
        else { return metallumGiTransportStatusInvalid }
        condition.lock()
        let attachedDirect = directContext
        condition.unlock()
        guard let attachedDirect, attachedDirect === direct else {
            return metallumGiTransportStatusInvalid
        }
        let header = rawHeader.loadUnaligned(
            fromByteOffset: 0, as: MetallumGiTransportHeaderV1.self)
        guard header.abiVersion == UInt32(metallumGiTransportAbiVersionV1),
              header.headerBytes == UInt32(metallumGiTransportHeaderBytesV1),
              header.worldGeneration > 0, header.clipmapGeneration > 0,
              header.paletteGeneration > 0, header.contentGeneration > 0,
              header.staticSourceEpoch > 0, header.environmentEpoch > 0,
              header.cellCount == UInt32(Self.cellCount),
              header.iterationCount == UInt32(Self.iterationCount),
              header.maximumDistance == UInt32(Self.maximumDistance),
              header.formWeightNormalization == Self.formWeightNormalization,
              header.fp16AbsoluteTolerance == Self.fp16AbsoluteTolerance,
              header.fp16RelativeTolerance == Self.fp16RelativeTolerance,
              header.flags == 0, header.sourceStamp > 0,
              header.reserved0 == 0, header.reserved1 == 0
        else { return metallumGiTransportStatusInvalid }

        var actualValid: UInt32 = 0
        var actualUnknown: UInt32 = 0
        for index in 0..<Self.cellCount {
            let cell = rawCells.advanced(by: index * metallumGiTransportCellBytesV1)
            let validity = cell.loadUnaligned(fromByteOffset: 14, as: UInt8.self)
            guard validity <= 3 else { return metallumGiTransportStatusInvalid }
            if validity == 0 || validity == 3 { actualUnknown &+= 1 }
            let occupancy = UInt16(littleEndian:
                cell.loadUnaligned(fromByteOffset: 6, as: UInt16.self))
            let coverage = cell.loadUnaligned(fromByteOffset: 15, as: UInt8.self)
            var hasFace = false
            for face in 0..<6 where cell.loadUnaligned(
                fromByteOffset: 8 + face, as: UInt8.self) != 0 {
                hasFace = true
            }
            if validity == 2, occupancy != 0, coverage != 0, hasFace { actualValid &+= 1 }
        }
        guard actualValid == header.validSurfaceCount, actualUnknown == header.unknownCellCount else {
            return metallumGiTransportStatusInvalid
        }
        guard let source = direct.transportSnapshot(
            world: header.worldGeneration, clipmap: header.clipmapGeneration,
            palette: header.paletteGeneration, content: header.contentGeneration,
            staticSources: header.staticSourceEpoch, environment: header.environmentEpoch,
            originX: header.originX, originY: header.originY, originZ: header.originZ)
        else {
            condition.lock()
            let result = rejectLocked(metallumGiTransportStatusStale)
            let attachment = attachmentLocked()
            condition.unlock()
            direct.attachTransportTelemetry(attachment)
            return result
        }

        condition.lock()
        if buildInFlight {
            let result = rejectLocked(metallumGiTransportStatusBusy)
            let attachment = attachmentLocked()
            condition.unlock()
            direct.attachTransportTelemetry(attachment)
            return result
        }
        if fullVolumeBuilds > 0 || ready {
            guard frozenHeaderMatches(header) else {
                let result = rejectLocked(metallumGiTransportStatusStale)
                let attachment = attachmentLocked()
                condition.unlock()
                direct.attachTransportTelemetry(attachment)
                return result
            }
            let attachment = attachmentLocked()
            condition.unlock()
            direct.attachTransportTelemetry(attachment)
            return metallumGiTransportStatusOK
        }
        buildInFlight = true
        captureConsumed = false
        worldGeneration = header.worldGeneration
        clipmapGeneration = header.clipmapGeneration
        paletteGeneration = header.paletteGeneration
        contentGeneration = header.contentGeneration
        staticSourceEpoch = header.staticSourceEpoch
        environmentEpoch = header.environmentEpoch
        originX = header.originX; originY = header.originY; originZ = header.originZ
        sourceStamp = header.sourceStamp
        validSurfaceCount = UInt64(header.validSurfaceCount)
        unknownCellCount = UInt64(header.unknownCellCount)
        directContext = direct
        let admittedAttachment = attachmentLocked()
        condition.unlock()
        direct.attachTransportTelemetry(admittedAttachment)

        headerStaging.contents().copyMemory(from: rawHeader, byteCount: metallumGiTransportHeaderBytesV1)
        cellStaging.contents().copyMemory(from: rawCells, byteCount: Int(cellsBytes))
        let pass = MTLComputePassDescriptor()
        attachGpuTiming(pass, commandBuffer: commandBuffer, stage: .giTransport)
        guard let encoder = trackedMakeComputeCommandEncoder(commandBuffer, descriptor: pass) else {
            condition.lock()
            buildInFlight = false
            let result = rejectLocked(metallumGiTransportStatusRejected)
            let attachment = attachmentLocked()
            condition.broadcast()
            condition.unlock()
            direct.attachTransportTelemetry(attachment)
            return result
        }
        encoder.label = "G4 frozen one-bounce diffuse transport"
        if let fence { encoder.waitForFence(fence) }
        let extent = MTLSize(width: Self.edge, height: Self.edge, depth: Self.edge)
        let group = MTLSize(width: 4, height: 4, depth: 4)
        encoder.setComputePipelineState(transportPipeline)
        encoder.setBuffer(headerStaging, offset: 0, index: 0)
        encoder.setBuffer(cellStaging, offset: 0, index: 1)
        encoder.setTexture(source.directFaceEnergy, index: 0)
        encoder.setTexture(source.geometry, index: 1)
        encoder.setTexture(shRed, index: 2)
        encoder.setTexture(shGreen, index: 3)
        encoder.setTexture(shBlue, index: 4)
        encoder.setTexture(confidence, index: 5)
        encoder.dispatchThreads(extent, threadsPerThreadgroup: group)
        if let fence { encoder.updateFence(fence) }
        trackedEndEncoding(encoder)
        commandBuffer.addCompletedHandler { [self, direct] completed in
            condition.lock()
            buildInFlight = false
            if completed.status == .completed {
                ready = true
                transportDispatches &+= 1
                fullVolumeBuilds &+= 1
            } else {
                rejectedCount &+= 1
                NSLog("[metallum] G4 frozen transport encode failed: %@", String(describing: completed.error))
            }
            let attachment = attachmentLocked()
            condition.broadcast()
            condition.unlock()
            direct.attachTransportTelemetry(attachment)
        }
        return metallumGiTransportStatusOK
    }

    func awaitReady(timeoutMilliseconds: UInt64) -> Int32 {
        guard isOwnerThread() else { return metallumGiTransportStatusWrongThread }
        guard timeoutMilliseconds > 0 else { return metallumGiTransportStatusInvalid }
        let deadline = Date(timeIntervalSinceNow: Double(timeoutMilliseconds) / 1_000.0)
        condition.lock()
        defer { condition.unlock() }
        while buildInFlight {
            if !condition.wait(until: deadline) { return metallumGiTransportStatusBusy }
        }
        return ready ? metallumGiTransportStatusOK : metallumGiTransportStatusInvalid
    }

    func stats() -> MetallumGiTransportStatsV1? {
        guard isOwnerThread() else { return nil }
        condition.lock()
        defer { condition.unlock() }
        let accounted = accountedBytes()
        return MetallumGiTransportStatsV1(
            ready: ready ? 1 : 0, buildInFlight: buildInFlight ? 1 : 0,
            shaderLibraryMode: shaderLibraryMode, padding0: 0,
            worldGeneration: worldGeneration, clipmapGeneration: clipmapGeneration,
            paletteGeneration: paletteGeneration, contentGeneration: contentGeneration,
            staticSourceEpoch: staticSourceEpoch, environmentEpoch: environmentEpoch,
            persistentBytes: persistentBytes(), stagingBytes: stagingBytes(),
            readbackBytes: UInt64(captureReadback.allocatedSize),
            transportDispatches: transportDispatches,
            validSurfaceCount: validSurfaceCount, unknownCellCount: unknownCellCount,
            staleRejects: staleRejects, busyRejects: busyRejects,
            rejectedCount: rejectedCount, sourceStamp: sourceStamp,
            fullVolumeBuilds: fullVolumeBuilds, accountedBytes: accounted,
            originX: originX, originY: originY, originZ: originZ,
            cellCount: Int32(Self.cellCount), iterationCount: Int32(Self.iterationCount),
            maximumDistance: Int32(Self.maximumDistance), padding1: 0)
    }

    /// Records a changed post-submission tuple without dispatching or rebuilding the field.
    func reportStale() -> Int32 {
        guard isOwnerThread() else { return metallumGiTransportStatusWrongThread }
        condition.lock()
        guard sourceStamp != 0 else {
            condition.unlock()
            return metallumGiTransportStatusInvalid
        }
        stale = true
        let result = rejectLocked(metallumGiTransportStatusStale)
        let attachment = attachmentLocked()
        let direct = directContext
        condition.unlock()
        direct?.attachTransportTelemetry(attachment)
        return result
    }

    func captureVolumeOnce(
        outBounce: UnsafeMutableRawPointer, bounceBytes: UInt64,
        outShRed: UnsafeMutableRawPointer, shRedBytes: UInt64,
        outShGreen: UnsafeMutableRawPointer, shGreenBytes: UInt64,
        outShBlue: UnsafeMutableRawPointer, shBlueBytes: UInt64,
        outConfidence: UnsafeMutableRawPointer, confidenceBytes: UInt64
    ) -> Int32 {
        guard isOwnerThread() else { return metallumGiTransportStatusWrongThread }
        guard bounceBytes == UInt64(metallumGiTransportCaptureRgbaBytesV1),
              shRedBytes == UInt64(metallumGiTransportCaptureRgbaBytesV1),
              shGreenBytes == UInt64(metallumGiTransportCaptureRgbaBytesV1),
              shBlueBytes == UInt64(metallumGiTransportCaptureRgbaBytesV1),
              confidenceBytes == UInt64(metallumGiTransportCaptureConfidenceBytesV1)
        else { return metallumGiTransportStatusInvalid }
        guard awaitReady(timeoutMilliseconds: 10_000) == metallumGiTransportStatusOK else {
            return metallumGiTransportStatusBusy
        }
        condition.lock()
        guard !captureConsumed else {
            condition.unlock()
            return metallumGiTransportStatusCaptureConsumed
        }
        let expectedStamp = sourceStamp
        condition.unlock()

        guard let commandBuffer = commandQueue.makeCommandBuffer(),
              let blit = commandBuffer.makeBlitCommandEncoder() else {
            return metallumGiTransportStatusRejected
        }
        let rgbaBytes = metallumGiTransportCaptureRgbaBytesV1
        // The legacy G4 capture packet retains a zeroed bounce slot for ABI
        // stability; production transport reads the six-face G3 atlas directly.
        captureReadback.contents().initializeMemory(as: UInt8.self, repeating: 0, count: rgbaBytes)
        for (index, texture) in [shRed, shGreen, shBlue].enumerated() {
            blit.copy(from: texture, sourceSlice: 0, sourceLevel: 0,
                      sourceOrigin: MTLOrigin(x: 0, y: 0, z: 0),
                      sourceSize: MTLSize(width: Self.edge, height: Self.edge, depth: Self.edge),
                      to: captureReadback, destinationOffset: (index + 1) * rgbaBytes,
                      destinationBytesPerRow: 256, destinationBytesPerImage: 8_192)
        }
        let confidenceOffset = 4 * rgbaBytes
        blit.copy(from: confidence, sourceSlice: 0, sourceLevel: 0,
                  sourceOrigin: MTLOrigin(x: 0, y: 0, z: 0),
                  sourceSize: MTLSize(width: Self.edge, height: Self.edge, depth: Self.edge),
                  to: captureReadback, destinationOffset: confidenceOffset,
                  destinationBytesPerRow: 256, destinationBytesPerImage: 8_192)
        blit.endEncoding()
        commandBuffer.commit()
        commandBuffer.waitUntilCompleted()
        guard commandBuffer.status == .completed else { return metallumGiTransportStatusRejected }

        condition.lock()
        guard ready, !captureConsumed, sourceStamp == expectedStamp else {
            condition.unlock()
            return metallumGiTransportStatusStale
        }
        captureConsumed = true
        condition.unlock()
        memcpy(outBounce, captureReadback.contents(), rgbaBytes)
        memcpy(outShRed, captureReadback.contents().advanced(by: rgbaBytes), rgbaBytes)
        memcpy(outShGreen, captureReadback.contents().advanced(by: 2 * rgbaBytes), rgbaBytes)
        memcpy(outShBlue, captureReadback.contents().advanced(by: 3 * rgbaBytes), rgbaBytes)
        for z in 0..<Self.edge {
            for y in 0..<Self.edge {
                let sourceOffset = confidenceOffset + z * 8_192 + y * 256
                let destinationOffset = (z * Self.edge + y) * Self.edge
                memcpy(outConfidence.advanced(by: destinationOffset),
                       captureReadback.contents().advanced(by: sourceOffset), Self.edge)
            }
        }
        return metallumGiTransportStatusOK
    }

    /// Starts the optional UI debug capture without waiting for GPU completion.
    func beginDebugCapture() -> Int32 {
        guard isOwnerThread() else { return metallumGiTransportStatusWrongThread }
        condition.lock()
        guard ready, !buildInFlight else {
            condition.unlock()
            return metallumGiTransportStatusBusy
        }
        guard !captureConsumed, !debugCaptureInFlight, !debugCaptureReady else {
            let result = debugCaptureInFlight || debugCaptureReady
                ? metallumGiTransportStatusBusy : metallumGiTransportStatusCaptureConsumed
            condition.unlock()
            return result
        }
        debugCaptureInFlight = true
        debugCaptureStamp = sourceStamp
        debugCaptureFailure = 0
        condition.unlock()

        guard let commandBuffer = commandQueue.makeCommandBuffer(),
              let blit = commandBuffer.makeBlitCommandEncoder() else {
            condition.lock()
            debugCaptureInFlight = false
            condition.unlock()
            return metallumGiTransportStatusRejected
        }
        let rgbaBytes = metallumGiTransportCaptureRgbaBytesV1
        captureReadback.contents().initializeMemory(as: UInt8.self, repeating: 0, count: rgbaBytes)
        for (index, texture) in [shRed, shGreen, shBlue].enumerated() {
            blit.copy(from: texture, sourceSlice: 0, sourceLevel: 0,
                      sourceOrigin: MTLOrigin(x: 0, y: 0, z: 0),
                      sourceSize: MTLSize(width: Self.edge, height: Self.edge, depth: Self.edge),
                      to: captureReadback, destinationOffset: (index + 1) * rgbaBytes,
                      destinationBytesPerRow: 256, destinationBytesPerImage: 8_192)
        }
        let confidenceOffset = 4 * rgbaBytes
        blit.copy(from: confidence, sourceSlice: 0, sourceLevel: 0,
                  sourceOrigin: MTLOrigin(x: 0, y: 0, z: 0),
                  sourceSize: MTLSize(width: Self.edge, height: Self.edge, depth: Self.edge),
                  to: captureReadback, destinationOffset: confidenceOffset,
                  destinationBytesPerRow: 256, destinationBytesPerImage: 8_192)
        blit.endEncoding()
        commandBuffer.addCompletedHandler { [weak self] completed in
            guard let self else { return }
            self.condition.lock()
            self.debugCaptureInFlight = false
            self.debugCaptureReady = completed.status == .completed
                && self.ready && self.sourceStamp == self.debugCaptureStamp
            if !self.debugCaptureReady {
                self.debugCaptureFailure = self.sourceStamp == self.debugCaptureStamp
                    ? metallumGiTransportStatusRejected : metallumGiTransportStatusStale
            }
            self.condition.broadcast()
            self.condition.unlock()
        }
        commandBuffer.commit()
        return metallumGiTransportStatusOK
    }

    /// Copies a completed debug capture only after the asynchronous blit has retired.
    func pollDebugCapture(
        outBounce: UnsafeMutableRawPointer, bounceBytes: UInt64,
        outShRed: UnsafeMutableRawPointer, shRedBytes: UInt64,
        outShGreen: UnsafeMutableRawPointer, shGreenBytes: UInt64,
        outShBlue: UnsafeMutableRawPointer, shBlueBytes: UInt64,
        outConfidence: UnsafeMutableRawPointer, confidenceBytes: UInt64
    ) -> Int32 {
        guard isOwnerThread() else { return metallumGiTransportStatusWrongThread }
        guard bounceBytes == UInt64(metallumGiTransportCaptureRgbaBytesV1),
              shRedBytes == UInt64(metallumGiTransportCaptureRgbaBytesV1),
              shGreenBytes == UInt64(metallumGiTransportCaptureRgbaBytesV1),
              shBlueBytes == UInt64(metallumGiTransportCaptureRgbaBytesV1),
              confidenceBytes == UInt64(metallumGiTransportCaptureConfidenceBytesV1)
        else { return metallumGiTransportStatusInvalid }
        condition.lock()
        guard !captureConsumed else {
            condition.unlock()
            return metallumGiTransportStatusCaptureConsumed
        }
        if debugCaptureFailure != 0 {
            let result = debugCaptureFailure
            condition.unlock()
            return result
        }
        guard debugCaptureReady, !debugCaptureInFlight else {
            condition.unlock()
            return metallumGiTransportStatusBusy
        }
        guard ready, sourceStamp == debugCaptureStamp else {
            condition.unlock()
            return metallumGiTransportStatusStale
        }
        captureConsumed = true
        debugCaptureReady = false
        condition.unlock()

        let rgbaBytes = metallumGiTransportCaptureRgbaBytesV1
        memcpy(outBounce, captureReadback.contents(), rgbaBytes)
        memcpy(outShRed, captureReadback.contents().advanced(by: rgbaBytes), rgbaBytes)
        memcpy(outShGreen, captureReadback.contents().advanced(by: 2 * rgbaBytes), rgbaBytes)
        memcpy(outShBlue, captureReadback.contents().advanced(by: 3 * rgbaBytes), rgbaBytes)
        let confidenceOffset = 4 * rgbaBytes
        for z in 0..<Self.edge {
            for y in 0..<Self.edge {
                let sourceOffset = confidenceOffset + z * 8_192 + y * 256
                let destinationOffset = (z * Self.edge + y) * Self.edge
                memcpy(outConfidence.advanced(by: destinationOffset),
                       captureReadback.contents().advanced(by: sourceOffset), Self.edge)
            }
        }
        return metallumGiTransportStatusOK
    }
}

/// Validates G4 owners before Unmanaged access and holds them strongly across each call.
enum MetallumGiTransportContextRegistryV1 {
    private static let lock = NSLock()
    nonisolated(unsafe) private static var contexts: [UInt: MetallumGiTransportContextV1] = [:]

    static func register(_ context: MetallumGiTransportContextV1) -> UnsafeMutableRawPointer {
        let raw = Unmanaged.passRetained(context).toOpaque()
        lock.lock()
        contexts[UInt(bitPattern: raw)] = context
        lock.unlock()
        return raw
    }

    static func resolve(_ raw: UnsafeMutableRawPointer) -> MetallumGiTransportContextV1? {
        lock.lock()
        let context = contexts[UInt(bitPattern: raw)]
        lock.unlock()
        return context
    }

    static func unregister(_ raw: UnsafeMutableRawPointer) -> MetallumGiTransportContextV1? {
        lock.lock()
        let context = contexts.removeValue(forKey: UInt(bitPattern: raw))
        lock.unlock()
        guard context != nil else { return nil }
        _ = Unmanaged<MetallumGiTransportContextV1>.fromOpaque(raw).takeRetainedValue()
        return context
    }
}

@_cdecl("metallum_gi_transport_abi_version_v1")
public func metallum_gi_transport_abi_version_v1() -> Int32 { metallumGiTransportAbiVersionV1 }

@_cdecl("metallum_gi_transport_layout_v1")
public func metallum_gi_transport_layout_v1(
    _ destination: UnsafeMutableRawPointer?, _ destinationBytes: UInt64
) -> Int32 {
    guard MemoryLayout<MetallumGiTransportHeaderV1>.size == metallumGiTransportHeaderBytesV1,
          MemoryLayout<MetallumGiTransportStatsV1>.size == metallumGiTransportStatsBytesV1,
          let destination, destinationBytes >= UInt64(metallumGiTransportLayoutBytesV1)
    else { return metallumGiTransportStatusInvalid }
    let words: [Int32] = [
        metallumGiTransportAbiVersionV1, Int32(metallumGiTransportLayoutBytesV1),
        Int32(metallumGiTransportHeaderBytesV1), Int32(metallumGiTransportCellBytesV1),
        Int32(metallumGiTransportStatsBytesV1), Int32(MetallumGiTransportContextV1.edge),
        Int32(MetallumGiTransportContextV1.cellCount), Int32(MetallumGiTransportContextV1.iterationCount),
        Int32(MetallumGiTransportContextV1.maximumDistance), Int32(MTLPixelFormat.rgba16Float.rawValue),
        Int32(MTLPixelFormat.r8Unorm.rawValue), metallumGiTransportStatusStale,
        metallumGiTransportStatusBusy, metallumGiTransportStatusCaptureConsumed,
        metallumGiTransportStatusWrongThread, metallumGiTransportStatusRejected,
        Int32(metallumGiTransportCaptureRgbaBytesV1), Int32(metallumGiTransportCaptureConfidenceBytesV1),
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0
    ]
    words.withUnsafeBytes {
        destination.copyMemory(from: $0.baseAddress!, byteCount: metallumGiTransportLayoutBytesV1)
    }
    return metallumGiTransportStatusOK
}

@_cdecl("metallum_gi_transport_create_context_v1")
public func metallum_gi_transport_create_context_v1(
    _ rawDevice: UnsafeMutableRawPointer?, _ rawQueue: UnsafeMutableRawPointer?,
    _ worldGeneration: UInt64
) -> UnsafeMutableRawPointer? {
    autoreleasepool {
        guard let rawDevice, let rawQueue,
              let device = Unmanaged<AnyObject>.fromOpaque(rawDevice).takeUnretainedValue() as? MTLDevice,
              let queue = Unmanaged<AnyObject>.fromOpaque(rawQueue).takeUnretainedValue() as? MTLCommandQueue,
              let context = MetallumGiTransportContextV1(
                device: device, commandQueue: queue, worldGeneration: worldGeneration)
        else { return nil }
        return MetallumGiTransportContextRegistryV1.register(context)
    }
}

@_cdecl("metallum_gi_transport_attach_telemetry_v1")
public func metallum_gi_transport_attach_telemetry_v1(
    _ rawContext: UnsafeMutableRawPointer?,
    _ rawDirectContext: UnsafeMutableRawPointer?
) -> Int32 {
    autoreleasepool {
        guard let rawContext, let rawDirectContext,
              let context = MetallumGiTransportContextRegistryV1.resolve(rawContext),
              let direct = MetallumGiDirectSourceContextRegistryV1.resolve(rawDirectContext)
        else { return metallumGiTransportStatusInvalid }
        return context.attachTelemetry(to: direct)
    }
}

@_cdecl("metallum_gi_transport_encode_frozen_v1")
public func metallum_gi_transport_encode_frozen_v1(
    _ rawContext: UnsafeMutableRawPointer?, _ rawDirectContext: UnsafeMutableRawPointer?,
    _ rawCommandBuffer: UnsafeMutableRawPointer?, _ rawFence: UnsafeMutableRawPointer?,
    _ header: UnsafeRawPointer?, _ headerBytes: UInt64,
    _ cells: UnsafeRawPointer?, _ cellsBytes: UInt64
) -> Int32 {
    autoreleasepool {
        guard let rawContext, let rawDirectContext, let rawCommandBuffer, let header, let cells,
              let context = MetallumGiTransportContextRegistryV1.resolve(rawContext),
              let direct = MetallumGiDirectSourceContextRegistryV1.resolve(rawDirectContext),
              let commandBuffer = Unmanaged<AnyObject>.fromOpaque(rawCommandBuffer)
                .takeUnretainedValue() as? MTLCommandBuffer
        else { return metallumGiTransportStatusInvalid }
        let fence = rawFence.flatMap {
            Unmanaged<AnyObject>.fromOpaque($0).takeUnretainedValue() as? MTLFence
        }
        return context.encodeFrozen(
            direct: direct, commandBuffer: commandBuffer, fence: fence,
            rawHeader: header, headerBytes: headerBytes,
            rawCells: cells, cellsBytes: cellsBytes)
    }
}

@_cdecl("metallum_gi_transport_await_ready_v1")
public func metallum_gi_transport_await_ready_v1(
    _ rawContext: UnsafeMutableRawPointer?, _ timeoutMilliseconds: UInt64
) -> Int32 {
    guard let rawContext,
          let context = MetallumGiTransportContextRegistryV1.resolve(rawContext)
    else { return metallumGiTransportStatusInvalid }
    return context.awaitReady(timeoutMilliseconds: timeoutMilliseconds)
}

@_cdecl("metallum_gi_transport_get_stats_v1")
public func metallum_gi_transport_get_stats_v1(
    _ rawContext: UnsafeMutableRawPointer?, _ destination: UnsafeMutableRawPointer?,
    _ destinationBytes: UInt64
) -> Int32 {
    guard let rawContext, let destination,
          destinationBytes >= UInt64(metallumGiTransportStatsBytesV1),
          let context = MetallumGiTransportContextRegistryV1.resolve(rawContext),
          var stats = context.stats()
    else { return metallumGiTransportStatusInvalid }
    destination.copyMemory(from: &stats, byteCount: metallumGiTransportStatsBytesV1)
    return metallumGiTransportStatusOK
}

@_cdecl("metallum_gi_transport_report_stale_v1")
public func metallum_gi_transport_report_stale_v1(
    _ rawContext: UnsafeMutableRawPointer?
) -> Int32 {
    guard let rawContext,
          let context = MetallumGiTransportContextRegistryV1.resolve(rawContext)
    else { return metallumGiTransportStatusInvalid }
    return context.reportStale()
}

@_cdecl("metallum_gi_transport_capture_volume_once_v1")
public func metallum_gi_transport_capture_volume_once_v1(
    _ rawContext: UnsafeMutableRawPointer?,
    _ outBounce: UnsafeMutableRawPointer?, _ bounceBytes: UInt64,
    _ outShRed: UnsafeMutableRawPointer?, _ shRedBytes: UInt64,
    _ outShGreen: UnsafeMutableRawPointer?, _ shGreenBytes: UInt64,
    _ outShBlue: UnsafeMutableRawPointer?, _ shBlueBytes: UInt64,
    _ outConfidence: UnsafeMutableRawPointer?, _ confidenceBytes: UInt64
) -> Int32 {
    guard let rawContext, let outBounce, let outShRed, let outShGreen, let outShBlue,
          let outConfidence,
          let context = MetallumGiTransportContextRegistryV1.resolve(rawContext)
    else { return metallumGiTransportStatusInvalid }
    return context.captureVolumeOnce(
            outBounce: outBounce, bounceBytes: bounceBytes,
            outShRed: outShRed, shRedBytes: shRedBytes,
            outShGreen: outShGreen, shGreenBytes: shGreenBytes,
            outShBlue: outShBlue, shBlueBytes: shBlueBytes,
            outConfidence: outConfidence, confidenceBytes: confidenceBytes)
}

@_cdecl("metallum_gi_transport_begin_debug_capture_v1")
public func metallum_gi_transport_begin_debug_capture_v1(
    _ rawContext: UnsafeMutableRawPointer?
) -> Int32 {
    guard let rawContext,
          let context = MetallumGiTransportContextRegistryV1.resolve(rawContext)
    else { return metallumGiTransportStatusInvalid }
    return context.beginDebugCapture()
}

@_cdecl("metallum_gi_transport_poll_debug_capture_v1")
public func metallum_gi_transport_poll_debug_capture_v1(
    _ rawContext: UnsafeMutableRawPointer?,
    _ outBounce: UnsafeMutableRawPointer?, _ bounceBytes: UInt64,
    _ outShRed: UnsafeMutableRawPointer?, _ shRedBytes: UInt64,
    _ outShGreen: UnsafeMutableRawPointer?, _ shGreenBytes: UInt64,
    _ outShBlue: UnsafeMutableRawPointer?, _ shBlueBytes: UInt64,
    _ outConfidence: UnsafeMutableRawPointer?, _ confidenceBytes: UInt64
) -> Int32 {
    guard let rawContext, let outBounce, let outShRed, let outShGreen, let outShBlue,
          let outConfidence,
          let context = MetallumGiTransportContextRegistryV1.resolve(rawContext)
    else { return metallumGiTransportStatusInvalid }
    return context.pollDebugCapture(
            outBounce: outBounce, bounceBytes: bounceBytes,
            outShRed: outShRed, shRedBytes: shRedBytes,
            outShGreen: outShGreen, shGreenBytes: shGreenBytes,
            outShBlue: outShBlue, shBlueBytes: shBlueBytes,
            outConfidence: outConfidence, confidenceBytes: confidenceBytes)
}

@_cdecl("metallum_gi_transport_release_context_v1")
public func metallum_gi_transport_release_context_v1(_ rawContext: UnsafeMutableRawPointer?) {
    guard let rawContext else { return }
    _ = MetallumGiTransportContextRegistryV1.unregister(rawContext)
}
