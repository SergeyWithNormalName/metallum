import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

// MARK: - G6 live three-cascade transport and vertex receiver

private let metallumGiLiveAbiVersionV1: Int32 = 5
private let metallumGiLiveLayoutBytesV1 = 160
// This separate, benchmark-only ABI must never alter the live field ABI or its memory census.
// It is admitted only when METALLUM_GI_G6_DEBUG_PROBE=1 was present at process launch.
private let metallumGiLiveDebugProbeAbiVersionV1: Int32 = 2
private let metallumGiLiveDebugProbeLayoutBytesV1 = 64
private let metallumGiLiveDebugProbeMaxSamplesV1 = 7
private let metallumGiLiveDebugProbeRequestBytesV1 = 120
private let metallumGiLiveDebugProbeResultBytesV1 = 800
private let metallumGiLiveDebugProbeSampleBytesV1 = 16
private let metallumGiLiveDebugProbeResultSampleBytesV1 = 96
private let metallumGiLiveDebugProbeReadbackRowBytesV1 = 256
private let metallumGiLiveDebugProbeReadbackBytesV1 =
    metallumGiLiveDebugProbeMaxSamplesV1 * 4 * metallumGiLiveDebugProbeReadbackRowBytesV1
private let metallumGiLiveHeaderBytesV1 = 192
private let metallumGiLiveStatsBytesV1 = 232
private let metallumGiLiveErrorDomainNoneV1: UInt32 = 0
private let metallumGiLiveErrorDomainMetalV1: UInt32 = 1
private let metallumGiLiveErrorDomainOtherV1: UInt32 = 2
private let metallumGiLiveErrorDomainAdmissionV1: UInt32 = 3
private let metallumGiLiveErrorRecoveryNoneV1: UInt32 = 0
private let metallumGiLiveErrorRecoveryTimeoutV1: UInt32 = 1
private let metallumGiLiveErrorRecoveryOutOfMemoryV1: UInt32 = 2
private let metallumGiLiveErrorRecoveryAdmissionRebuildV1: UInt32 = 3
private let metallumGiLiveParamsBytesV1 = 208
private let metallumGiLiveCascadeCountV1 = 3
private let metallumGiLiveAtlasDepthV1 = 96
private let metallumGiLiveInFlightSlotsV1 = 3
private let metallumGiLiveLifetimeOverheadBytesV1: UInt64 = 65_536
private let metallumGiLiveFlagIncrementalV1: UInt32 = 1
private let metallumGiLiveFlagPreserveExactV1: UInt32 = 1 << 1
private let metallumGiLiveFlagScrollRemapV1: UInt32 = 1 << 2
private let metallumGiLiveFlagPrepareCascadeV1: UInt32 = 1 << 3
private let metallumGiLiveFlagRetainCapturedBasisV1: UInt32 = 1 << 4
private let metallumGiLiveFlagRetainPreparedCascadeV1: UInt32 = 1 << 5
private let metallumGiLiveFlagResetCascadeHistoryV1: UInt32 = 1 << 6
private let metallumGiLiveKnownFlagsV1: UInt32 = (1 << 7) - 1

/** Reasons for a refused admission before atlas commands; separate from NSError codes. */
private enum MetallumGiLiveAdmissionReasonV1: Int32 {
    case preparationState = 1, doubleRemap = 2, scrollAlignment = 3, scrollRange = 4
    case retainedOrigin = 5, computeEncoder = 6, remapLayout = 7, residentPlan = 8
    case capturedBasis = 9

    var canRebuild: Bool { self != .remapLayout }

    static func preparation(
        preparing: Bool, alreadyPrepared: Bool, scrolling: Bool,
        requiredMask: UInt64, admittedScroll: Bool
    ) -> MetallumGiLiveAdmissionReasonV1? {
        if preparing == alreadyPrepared || (!preparing && requiredMask != 0) {
            return .preparationState
        }
        if preparing && scrolling && admittedScroll { return .doubleRemap }
        return nil
    }
}

public struct MetallumGiLiveHeaderV1 {
    public var abiVersion: UInt32
    public var headerBytes: UInt32
    public var worldGeneration: UInt64
    public var clipmapGeneration: UInt64
    public var paletteGeneration: UInt64
    public var contentGeneration: UInt64
    public var staticSourceEpoch: UInt64
    public var dynamicSourceEpoch: UInt64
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
    public var cascadeIndex: UInt32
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
    public var fieldGeneration: UInt64
    public var sourceTick: UInt64
    public var resetKind: UInt32
    public var reserved32: UInt32
    public var reserved0: UInt64
    public var reserved1: UInt64
}

public struct MetallumGiLiveStatsV1 {
    public var readyMask: UInt32
    public var buildInFlight: Int32
    public var shaderLibraryMode: Int32
    /** bits 0...2: current receiver masks; bits 8...10: mask written by the last bind */
    public var receiverMaskState: UInt32
    public var worldGeneration: UInt64
    public var clipmapGeneration: UInt64
    public var contentGeneration: UInt64
    public var staticSourceEpoch: UInt64
    public var dynamicSourceEpoch: UInt64
    public var environmentEpoch: UInt64
    public var fieldGeneration: UInt64
    public var sourceTick: UInt64
    public var allocatedBytes: UInt64
    public var residentBytes: UInt64
    public var stagingBytes: UInt64
    public var transportDispatches: UInt64
    public var cascadeBuilds0: UInt64
    public var cascadeBuilds1: UInt64
    public var cascadeBuilds2: UInt64
    public var invalidations: UInt64
    public var staleRejects: UInt64
    public var busyRejects: UInt64
    public var rejectedCount: UInt64
    public var bindCount: UInt64
    public var zeroBindings: UInt64
    public var fieldBindings: UInt64
    public var resetWorld: UInt32
    public var resetTeleport: UInt32
    public var resetScroll: UInt32
    public var resetSource: UInt32
    public var resetExplicit: UInt32
    public var resetDevice: UInt32
    public var lastFailureStatus: Int32
    public var lastFailureDomainKind: UInt32
    public var lastFailureCode: Int32
    public var lastFailureRecoveryKind: UInt32
}

private struct MetallumGiLiveRemapParamsV1 {
    var cascadeIndex: UInt32
    var deltaX: Int32
    var deltaY: Int32
    var deltaZ: Int32
    var previousReceiverMask: UInt64
    var requiredMask: UInt64
}

private final class MetallumGiLiveSharedStagingV1 {
    let transportHeader: MTLBuffer
    let cells: MTLBuffer

    init?(device: MTLDevice) {
        guard let header = device.makeBuffer(
                length: metallumGiTransportHeaderBytesV1, options: .storageModeShared),
              let cells = device.makeBuffer(
                length: MetallumGiTransportContextV1.cellCount
                    * metallumGiTransportCellBytesV1, options: .storageModeShared)
        else { return nil }
        header.label = "Metallum G6 live transport header"
        cells.label = "Metallum G6 live semantic cells"
        self.transportHeader = header
        self.cells = cells
    }

    var allocatedBytes: UInt64 {
        UInt64(transportHeader.allocatedSize + cells.allocatedSize)
    }
}

private final class MetallumGiLiveParamsSlotV1 {
    let params: MTLBuffer
    var buildBusy = false

    init?(device: MTLDevice) {
        guard let params = device.makeBuffer(
            length: metallumGiLiveParamsBytesV1, options: .storageModeShared)
        else { return nil }
        params.label = "Metallum G6 live receiver params"
        memset(params.contents(), 0, params.length)
        self.params = params
    }
}

private struct MetallumGiLiveDebugProbeSampleV1 {
    let cascade: Int
    let worldX: Int32
    let worldY: Int32
    let worldZ: Int32
    let localX: Int
    let localY: Int
    let localZ: Int
}

/**
 * Deliberately excluded from G6 resident/staging accounting: it is an opt-in benchmark probe,
 * not a renderer resource. Its 28 256-byte rows are sized for Metal's blit alignment rule.
 */
private final class MetallumGiLiveDebugProbeV1 {
    let readback: MTLBuffer
    var inFlight = false
    var ready = false
    var failure: Int32 = 0
    var sampleCount = 0
    var samples: [MetallumGiLiveDebugProbeSampleV1] = []
    var header: MetallumGiLiveHeaderV1?
    var readyMask: UInt32 = 0
    var receiverMasks = [UInt64](repeating: 0, count: metallumGiLiveCascadeCountV1)
    var receiverOriginX = [Int32](repeating: 0, count: metallumGiLiveCascadeCountV1)
    var receiverOriginY = [Int32](repeating: 0, count: metallumGiLiveCascadeCountV1)
    var receiverOriginZ = [Int32](repeating: 0, count: metallumGiLiveCascadeCountV1)

    init?(device: MTLDevice) {
        guard let readback = device.makeBuffer(
            length: metallumGiLiveDebugProbeReadbackBytesV1, options: .storageModeShared)
        else { return nil }
        readback.label = "Metallum G6 benchmark debug probe readback"
        memset(readback.contents(), 0, readback.length)
        self.readback = readback
    }
}

private final class MetallumGiLiveContextV1 {
    private static let edge = MetallumGiTransportContextV1.edge
    private static let cellCount = MetallumGiTransportContextV1.cellCount
    private static let cellSizes = [Int32(1), Int32(4), Int32(8)]
    private static let formWeightNormalization = Float(5.463719420620535)
    private static let fp16AbsoluteTolerance = Float(1.0 / 1024.0)
    private static let fp16RelativeTolerance = Float(1.0 / 512.0)

    private let device: MTLDevice
    private let commandQueue: MTLCommandQueue
    private let direct: MetallumGiDirectSourceContextV1
    private let shRed: MTLTexture
    private let shGreen: MTLTexture
    private let shBlue: MTLTexture
    private let confidence: MTLTexture
    private let scratchRed: MTLTexture
    private let scratchGreen: MTLTexture
    private let scratchBlue: MTLTexture
    private let scratchConfidence: MTLTexture
    private let sampler: MTLSamplerState
    private let clearPipeline: MTLComputePipelineState
    private let clearBricksPipeline: MTLComputePipelineState
    private let remapPipeline: MTLComputePipelineState
    private let publishRemapPipeline: MTLComputePipelineState
    private let liveTransportPipeline: MTLComputePipelineState
    private let sharedStaging: MetallumGiLiveSharedStagingV1
    private let paramsSlots: [MetallumGiLiveParamsSlotV1]
    private let debugProbe: MetallumGiLiveDebugProbeV1?
    private let ownerThread: UInt64
    private let shaderLibraryMode: Int32
    private let condition = NSCondition()

    private var currentHeader: MetallumGiLiveHeaderV1?
    private var retainedHeader: MetallumGiLiveHeaderV1?
    private var capturedBasisWorkAdmitted = false
    private var capturedBasisNonRemapWorkAdmitted = false
    private var admittedScrollRemapMask: UInt32 = 0
    private var readyMask: UInt32 = 0
    private var exactBrickMasks = [UInt64](repeating: 0, count: metallumGiLiveCascadeCountV1)
    // Receiver-visible coverage is intentionally separate from exact publication. During a
    // compatible incremental transition it may keep the last proven exact texels sampleable
    // until their replacement completes. Exact masks remain strict for readiness/SLA receipts.
    private var receiverBrickMasks = [UInt64](
        repeating: 0, count: metallumGiLiveCascadeCountV1)
    // Receiver coverage may intentionally remain on the preceding world grid until that
    // cascade's remap is encoded. Keeping its sampling origin separate prevents a visible
    // zero interval while near-to-far authoritative work catches up with player movement.
    private var receiverOriginX = [Int32](
        repeating: 0, count: metallumGiLiveCascadeCountV1)
    private var receiverOriginY = [Int32](
        repeating: 0, count: metallumGiLiveCascadeCountV1)
    private var receiverOriginZ = [Int32](
        repeating: 0, count: metallumGiLiveCascadeCountV1)
    private var retainedExactBrickMasks = [UInt64](
        repeating: 0, count: metallumGiLiveCascadeCountV1)
    private var retainedExactOriginX = [Int32](
        repeating: 0, count: metallumGiLiveCascadeCountV1)
    private var retainedExactOriginY = [Int32](
        repeating: 0, count: metallumGiLiveCascadeCountV1)
    private var retainedExactOriginZ = [Int32](
        repeating: 0, count: metallumGiLiveCascadeCountV1)
    private var retainedReceiverBrickMasks = [UInt64](
        repeating: 0, count: metallumGiLiveCascadeCountV1)
    private var retainedReceiverOriginX = [Int32](
        repeating: 0, count: metallumGiLiveCascadeCountV1)
    private var retainedReceiverOriginY = [Int32](
        repeating: 0, count: metallumGiLiveCascadeCountV1)
    private var retainedReceiverOriginZ = [Int32](
        repeating: 0, count: metallumGiLiveCascadeCountV1)
    private var requiredBrickMasks = [UInt64](
        repeating: 0, count: metallumGiLiveCascadeCountV1)
    private var preparedMask: UInt32 = 0
    private var inFlightMask: UInt32 = 0
    // Only disjoint, non-preparing writes to the same resident near grid may overlap.
    private var nearContinuationBricks: UInt64 = 0
    private var nearContinuationSource: UInt64 = 0
    private var transportDispatches: UInt64 = 0
    private var cascadeBuilds = [UInt64](repeating: 0, count: metallumGiLiveCascadeCountV1)
    private var invalidations: UInt64 = 0
    private var staleRejects: UInt64 = 0
    private var busyRejects: UInt64 = 0
    private var rejectedCount: UInt64 = 0
    private var lastFailureStatus: Int32 = 0
    private var lastFailureDomainKind: UInt32 = 0
    private var lastFailureCode: Int32 = 0
    private var lastFailureRecoveryKind: UInt32 = 0
    private var bindCount: UInt64 = 0
    private var zeroBindings: UInt64 = 0
    private var fieldBindings: UInt64 = 0
    private var lastBindVisibleMask: UInt32 = 0
    // Java owns one stable semantic packet per cascade, while Metal uses one shared staging
    // buffer to stay inside the G6 memory cap. Outer-cascade scheduling deliberately alternates
    // C1/C2 after their first batches, so a later non-preparing batch must re-stage its own
    // cascade after another cascade has borrowed this buffer.
    private var stagedSemanticCascade = -1
    private var stagedSemanticFieldGeneration: UInt64 = 0
    private var resetCounts = [UInt32](repeating: 0, count: 6)

    init?(
        device: MTLDevice,
        commandQueue: MTLCommandQueue,
        direct: MetallumGiDirectSourceContextV1,
        worldGeneration: UInt64
    ) {
        guard worldGeneration > 0,
              objectAddress(commandQueue.device) == objectAddress(device),
              direct.isTransportAttachmentOwnerThread(),
              direct.isTransportAttachmentCompatible(device: device, commandQueue: commandQueue)
        else { return nil }
        self.device = device
        self.commandQueue = commandQueue
        self.direct = direct
        self.ownerThread = UInt64(pthread_mach_thread_np(pthread_self()))

        func makeTexture(
            _ format: MTLPixelFormat, depth: Int, _ label: String
        ) -> MTLTexture? {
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
        guard let red = makeTexture(.rgba16Unorm, depth: metallumGiLiveAtlasDepthV1,
                    "Metallum G6 live receiver X-face atlas"),
              let green = makeTexture(.rgba16Unorm, depth: metallumGiLiveAtlasDepthV1,
                    "Metallum G6 live receiver Y-face atlas"),
              let blue = makeTexture(.rgba16Unorm, depth: metallumGiLiveAtlasDepthV1,
                    "Metallum G6 live receiver Z-face atlas"),
              // R keeps the transport confidence. G is an independently filtered
              // valid-surface coverage term used to undo AIR-zero dilution at
              // block/cascade boundaries in the vertex receiver.
              let confidence = makeTexture(.rg8Unorm, depth: metallumGiLiveAtlasDepthV1,
                    "Metallum G6 live confidence and surface coverage atlas"),
              let scratchRed = makeTexture(.rgba16Unorm, depth: Self.edge,
                    "Metallum G6 live scroll red scratch"),
              let scratchGreen = makeTexture(.rgba16Unorm, depth: Self.edge,
                    "Metallum G6 live scroll green scratch"),
              let scratchBlue = makeTexture(.rgba16Unorm, depth: Self.edge,
                    "Metallum G6 live scroll blue scratch"),
              let scratchConfidence = makeTexture(.rg8Unorm, depth: Self.edge,
                    "Metallum G6 live scroll confidence and coverage scratch"),
              let sharedStaging = MetallumGiLiveSharedStagingV1(device: device)
        else { return nil }

        let debugProbeEnabled = ProcessInfo.processInfo.environment[
            "METALLUM_GI_G6_DEBUG_PROBE"] == "1"
        let debugProbe = debugProbeEnabled ? MetallumGiLiveDebugProbeV1(device: device) : nil
        guard !debugProbeEnabled || debugProbe != nil else { return nil }

        var slots: [MetallumGiLiveParamsSlotV1] = []
        for _ in 0..<metallumGiLiveInFlightSlotsV1 {
            guard let slot = MetallumGiLiveParamsSlotV1(device: device) else { return nil }
            slots.append(slot)
        }
        let samplerDescriptor = MTLSamplerDescriptor()
        samplerDescriptor.minFilter = .linear
        samplerDescriptor.magFilter = .linear
        samplerDescriptor.mipFilter = .notMipmapped
        samplerDescriptor.sAddressMode = .clampToZero
        samplerDescriptor.tAddressMode = .clampToZero
        samplerDescriptor.rAddressMode = .clampToZero
        samplerDescriptor.normalizedCoordinates = true
        samplerDescriptor.label = "Metallum G6 live SH sampler"
        guard let sampler = device.makeSamplerState(descriptor: samplerDescriptor) else { return nil }

        do {
            let library = try resolveBuiltinShaderLibrary(device: device, shaderSet: .giTransport)
            guard let clear = library.makeFunction(name: "metallum_gi_live_clear_v1"),
                  let clearBricks = library.makeFunction(
                    name: "metallum_gi_live_clear_bricks_v1"),
                  let remap = library.makeFunction(name: "metallum_gi_live_remap_v1"),
                  let publishRemap = library.makeFunction(
                    name: "metallum_gi_live_publish_remap_v1"),
                  let liveTransport = library.makeFunction(name: "metallum_gi_live_jacobi_sh_v1")
            else { return nil }
            self.clearPipeline = try device.makeComputePipelineState(function: clear)
            self.clearBricksPipeline = try device.makeComputePipelineState(function: clearBricks)
            self.remapPipeline = try device.makeComputePipelineState(function: remap)
            self.publishRemapPipeline = try device.makeComputePipelineState(
                function: publishRemap)
            self.liveTransportPipeline = try device.makeComputePipelineState(function: liveTransport)
        } catch {
            NSLog("[metallum] G6 live transport pipeline creation failed: %@", String(describing: error))
            return nil
        }
        switch existingBuiltinShaderState(device: device)?.snapshot().mode {
        case .precompiled: self.shaderLibraryMode = 1
        case .sourceFallback: self.shaderLibraryMode = 2
        default: return nil
        }
        self.shRed = red
        self.shGreen = green
        self.shBlue = blue
        self.confidence = confidence
        self.scratchRed = scratchRed
        self.scratchGreen = scratchGreen
        self.scratchBlue = scratchBlue
        self.scratchConfidence = scratchConfidence
        self.sampler = sampler
        self.sharedStaging = sharedStaging
        self.paramsSlots = slots
        self.debugProbe = debugProbe

        // Private atlas contents are undefined. Establish one admission-time
        // exact zero; all later reset events publish readyMask=0 without a GPU
        // clear, so incompatible texels can never be sampled.
        guard let commandBuffer = commandQueue.makeCommandBuffer(),
              let encoder = commandBuffer.makeComputeCommandEncoder() else { return nil }
        encoder.label = "G6 live atlas create-time zero"
        encoder.setComputePipelineState(clearPipeline)
        encoder.setTexture(red, index: 0)
        encoder.setTexture(green, index: 1)
        encoder.setTexture(blue, index: 2)
        encoder.setTexture(confidence, index: 3)
        encoder.dispatchThreads(
            MTLSize(width: Self.edge, height: Self.edge, depth: metallumGiLiveAtlasDepthV1),
            threadsPerThreadgroup: MTLSize(width: 4, height: 4, depth: 4))
        encoder.endEncoding()
        commandBuffer.commit()
        commandBuffer.waitUntilCompleted()
        guard commandBuffer.status == .completed else { return nil }
    }

    fileprivate func isOwnerThread() -> Bool {
        UInt64(pthread_mach_thread_np(pthread_self())) == ownerThread
    }

    private func headerValid(_ header: MetallumGiLiveHeaderV1) -> Bool {
        header.abiVersion == UInt32(metallumGiLiveAbiVersionV1)
            && header.headerBytes == UInt32(metallumGiLiveHeaderBytesV1)
            && header.worldGeneration > 0 && header.clipmapGeneration > 0
            && header.paletteGeneration > 0 && header.contentGeneration > 0
            && header.staticSourceEpoch > 0 && header.dynamicSourceEpoch > 0
            && header.environmentEpoch > 0
            && header.cascadeIndex < UInt32(metallumGiLiveCascadeCountV1)
            && header.cellCount == UInt32(Self.cellCount)
            && header.iterationCount == 1 && header.maximumDistance == 8
            && header.formWeightNormalization == Self.formWeightNormalization
            && header.fp16AbsoluteTolerance == Self.fp16AbsoluteTolerance
            && header.fp16RelativeTolerance == Self.fp16RelativeTolerance
            && header.flags & ~metallumGiLiveKnownFlagsV1 == 0
            && header.sourceStamp > 0
            && header.fieldGeneration > 0
            && header.resetKind < UInt32(resetCounts.count)
            && header.reserved32 <= 16
            && header.reserved0.nonzeroBitCount == Int(header.reserved32)
            && ((header.flags & metallumGiLiveFlagIncrementalV1) != 0
                || (header.reserved32 == 0 && header.reserved0 == 0 && header.reserved1 == 0))
            && ((header.flags & metallumGiLiveFlagPrepareCascadeV1) != 0
                || header.reserved1 == 0)
            && ((header.flags & metallumGiLiveFlagScrollRemapV1) == 0
                || (header.flags & (metallumGiLiveFlagPrepareCascadeV1
                    | metallumGiLiveFlagPreserveExactV1))
                    == (metallumGiLiveFlagPrepareCascadeV1
                        | metallumGiLiveFlagPreserveExactV1))
            && ((header.flags & metallumGiLiveFlagRetainCapturedBasisV1) == 0
                || ((header.flags & (metallumGiLiveFlagIncrementalV1
                    | metallumGiLiveFlagPreserveExactV1
                    | metallumGiLiveFlagPrepareCascadeV1))
                    == (metallumGiLiveFlagIncrementalV1
                        | metallumGiLiveFlagPreserveExactV1
                        | metallumGiLiveFlagPrepareCascadeV1)
                    && header.reserved32 == 0 && header.reserved0 == 0))
            && ((header.flags & metallumGiLiveFlagRetainPreparedCascadeV1) == 0
                || ((header.flags & (metallumGiLiveFlagIncrementalV1
                    | metallumGiLiveFlagPreserveExactV1 | metallumGiLiveFlagPrepareCascadeV1))
                    == (metallumGiLiveFlagIncrementalV1
                        | metallumGiLiveFlagPreserveExactV1 | metallumGiLiveFlagPrepareCascadeV1)
                    && header.flags & (metallumGiLiveFlagScrollRemapV1
                        | metallumGiLiveFlagRetainCapturedBasisV1) == 0
                    && header.reserved32 == 0 && header.reserved0 == 0))
            && ((header.flags & metallumGiLiveFlagResetCascadeHistoryV1) == 0
                || (header.flags & (metallumGiLiveFlagIncrementalV1
                    | metallumGiLiveFlagPreserveExactV1 | metallumGiLiveFlagPrepareCascadeV1))
                    == (metallumGiLiveFlagIncrementalV1
                        | metallumGiLiveFlagPreserveExactV1 | metallumGiLiveFlagPrepareCascadeV1)
                    && header.flags & (metallumGiLiveFlagScrollRemapV1
                        | metallumGiLiveFlagRetainPreparedCascadeV1) == 0
                    && header.reserved32 == 0 && header.reserved0 == 0
                    && header.reserved1 == UInt64.max)
    }

    private func sameEpoch(
        _ left: MetallumGiLiveHeaderV1, _ right: MetallumGiLiveHeaderV1
    ) -> Bool {
        left.worldGeneration == right.worldGeneration
            && left.clipmapGeneration == right.clipmapGeneration
            && left.paletteGeneration == right.paletteGeneration
            && left.contentGeneration == right.contentGeneration
            && left.staticSourceEpoch == right.staticSourceEpoch
            && left.dynamicSourceEpoch == right.dynamicSourceEpoch
            && left.environmentEpoch == right.environmentEpoch
            && left.origin0X == right.origin0X && left.origin0Y == right.origin0Y
            && left.origin0Z == right.origin0Z && left.origin1X == right.origin1X
            && left.origin1Y == right.origin1Y && left.origin1Z == right.origin1Z
            && left.origin2X == right.origin2X && left.origin2Y == right.origin2Y
            && left.origin2Z == right.origin2Z
            && left.fieldGeneration == right.fieldGeneration
    }

    private func cascadeOrigin(
        _ header: MetallumGiLiveHeaderV1, cascade: Int
    ) -> (Int32, Int32, Int32) {
        switch cascade {
        case 0: return (header.origin0X, header.origin0Y, header.origin0Z)
        case 1: return (header.origin1X, header.origin1Y, header.origin1Z)
        default: return (header.origin2X, header.origin2Y, header.origin2Z)
        }
    }

    private func retainedReceiverOrigin(cascade: Int) -> (Int32, Int32, Int32) {
        (retainedReceiverOriginX[cascade], retainedReceiverOriginY[cascade],
         retainedReceiverOriginZ[cascade])
    }

    private func retainedExactOrigin(cascade: Int) -> (Int32, Int32, Int32) {
        (retainedExactOriginX[cascade], retainedExactOriginY[cascade],
         retainedExactOriginZ[cascade])
    }

    private func setRetainedExactOrigin(
        _ origin: (Int32, Int32, Int32), cascade: Int
    ) {
        retainedExactOriginX[cascade] = origin.0
        retainedExactOriginY[cascade] = origin.1
        retainedExactOriginZ[cascade] = origin.2
    }

    private func setRetainedReceiverOrigin(
        _ origin: (Int32, Int32, Int32), cascade: Int
    ) {
        retainedReceiverOriginX[cascade] = origin.0
        retainedReceiverOriginY[cascade] = origin.1
        retainedReceiverOriginZ[cascade] = origin.2
    }

    private func setReceiverOrigin(
        _ origin: (Int32, Int32, Int32), cascade: Int
    ) {
        receiverOriginX[cascade] = origin.0
        receiverOriginY[cascade] = origin.1
        receiverOriginZ[cascade] = origin.2
    }

    /** Caller holds condition. No atlas commands have been encoded for these failures. */
    private func recordAdmissionFailure(_ reason: MetallumGiLiveAdmissionReasonV1) {
        lastFailureStatus = metallumGiTransportStatusRejected
        lastFailureDomainKind = metallumGiLiveErrorDomainAdmissionV1
        lastFailureCode = reason.rawValue
        lastFailureRecoveryKind = reason.canRebuild
            ? metallumGiLiveErrorRecoveryAdmissionRebuildV1 : metallumGiLiveErrorRecoveryNoneV1
    }

    /** Applies one cascade-local invalidation plan without admitting rebuilt work. */
    private func applyCascadePlan(_ header: MetallumGiLiveHeaderV1) -> Int32 {
        let cascade = Int(header.cascadeIndex)
        let bit = UInt32(1) << UInt32(cascade)
        if header.flags & metallumGiLiveFlagResetCascadeHistoryV1 != 0 {
            // This cascade has no overlap with its destination grid. Rebase the retained
            // tuple as well as the receiver so a later preserving handoff cannot revive it.
            let target = cascadeOrigin(header, cascade: cascade)
            retainedExactBrickMasks[cascade] = 0
            retainedReceiverBrickMasks[cascade] = 0
            setRetainedExactOrigin(target, cascade: cascade)
            setRetainedReceiverOrigin(target, cascade: cascade)
            exactBrickMasks[cascade] = 0
            receiverBrickMasks[cascade] = 0
            setReceiverOrigin(target, cascade: cascade)
            requiredBrickMasks[cascade] = header.reserved1
            readyMask &= ~bit
            preparedMask &= ~bit
            return metallumGiTransportStatusOK
        }
        let preserving = header.flags & metallumGiLiveFlagPreserveExactV1 != 0
        let scrolling = header.flags & metallumGiLiveFlagScrollRemapV1 != 0
        let resident = header.flags & metallumGiLiveFlagRetainPreparedCascadeV1 != 0
        if resident {
            let target = cascadeOrigin(header, cascade: cascade)
            guard preserving && !scrolling && preparedMask & bit != 0,
                  receiverOriginX[cascade] == target.0,
                  receiverOriginY[cascade] == target.1,
                  receiverOriginZ[cascade] == target.2 else {
                recordAdmissionFailure(.residentPlan)
                rejectedCount &+= 1
                return metallumGiTransportStatusRejected
            }
        }
        requiredBrickMasks[cascade] = header.reserved1
        if resident {
            // Refine current source dirt on the resident destination grid. Returning to the
            // retained pre-remap tuple here would move history backwards and remap it twice.
            exactBrickMasks[cascade] &= ~header.reserved1
        } else if preserving && !scrolling {
            exactBrickMasks[cascade] = retainedExactBrickMasks[cascade]
                & ~header.reserved1
        } else {
            exactBrickMasks[cascade] = 0
        }
        if resident {
            // Receiver coverage, physical origin and preparedMask already belong to this grid.
        } else if preserving {
            receiverBrickMasks[cascade] = retainedReceiverBrickMasks[cascade]
            setReceiverOrigin(retainedReceiverOrigin(cascade: cascade), cascade: cascade)
        } else {
            receiverBrickMasks[cascade] = 0
            setReceiverOrigin(cascadeOrigin(header, cascade: cascade), cascade: cascade)
        }
        if exactBrickMasks[cascade] == UInt64.max {
            readyMask |= bit
        } else {
            readyMask &= ~bit
        }
        if !resident { preparedMask &= ~bit }
        return metallumGiTransportStatusOK
    }

    // Hide stale lighting in both views before the successor takes ownership of the atlas.
    // The render thread has retired the old writer, so only successor writes can reopen it.
    func discardReceiverHistory(cascade: Int, mask: UInt64) -> Int32 {
        guard isOwnerThread() else { return metallumGiTransportStatusWrongThread }
        guard (0..<metallumGiLiveCascadeCountV1).contains(cascade) else {
            return metallumGiTransportStatusInvalid
        }
        condition.lock()
        defer { condition.unlock() }
        guard inFlightMask == 0 else { return metallumGiTransportStatusBusy }

        receiverBrickMasks[cascade] &= ~mask
        // A completed remap's retained basis is refreshed from the physical atlas at
        // invalidate(). A same-grid basis, on the other hand, can be reused as-is.
        if retainedReceiverOrigin(cascade: cascade)
                == (receiverOriginX[cascade], receiverOriginY[cascade], receiverOriginZ[cascade]) {
            retainedReceiverBrickMasks[cascade] &= ~mask
        }
        return metallumGiTransportStatusOK
    }

    func invalidate(rawHeader: UnsafeRawPointer, headerBytes: UInt64) -> Int32 {
        guard isOwnerThread() else { return metallumGiTransportStatusWrongThread }
        guard headerBytes == UInt64(metallumGiLiveHeaderBytesV1),
              MemoryLayout<MetallumGiLiveHeaderV1>.size == metallumGiLiveHeaderBytesV1
        else { return metallumGiTransportStatusInvalid }
        let header = rawHeader.loadUnaligned(as: MetallumGiLiveHeaderV1.self)
        guard headerValid(header) else { return metallumGiTransportStatusInvalid }
        condition.lock()
        defer { condition.unlock() }
        // Invalidation mutates the shared atlas ownership tuple and may snapshot exact coverage.
        // It is never safe while an older command buffer can still publish into that atlas.
        if inFlightMask != 0 {
            busyRejects &+= 1
            return metallumGiTransportStatusBusy
        }
        let retainCapturedBasis =
            (header.flags & metallumGiLiveFlagRetainCapturedBasisV1) != 0
        // A completed provisional scroll remap is the one safe admitted mutation that can
        // advance part of the captured basis: its exact and receiver masks are already on the
        // new per-cascade grid. Refresh only those cascades, leaving pending outer cascades on
        // their original origins. Arbitrary provisional transport work remains ineligible.
        if retainCapturedBasis && (retainedHeader == nil
                || (capturedBasisWorkAdmitted
                    && (capturedBasisNonRemapWorkAdmitted
                        || admittedScrollRemapMask == 0))) {
            recordAdmissionFailure(.capturedBasis)
            rejectedCount &+= 1
            return metallumGiTransportStatusRejected
        }
        if let current = currentHeader {
            if sameEpoch(current, header) {
                guard header.sourceTick == current.sourceTick else {
                    staleRejects &+= 1
                    return metallumGiTransportStatusStale
                }
                return applyCascadePlan(header)
            }
            guard header.fieldGeneration > current.fieldGeneration,
                  header.worldGeneration >= current.worldGeneration,
                  header.worldGeneration != current.worldGeneration
                    || header.sourceTick >= current.sourceTick
            else {
                staleRejects &+= 1
                return metallumGiTransportStatusStale
            }
        }
        // A resident refinement is only legal inside its exact current epoch, never across
        // world/resource/source ownership rotation.
        if header.flags & metallumGiLiveFlagRetainPreparedCascadeV1 != 0 {
            recordAdmissionFailure(.residentPlan)
            rejectedCount &+= 1
            return metallumGiTransportStatusRejected
        }
        let preserve = (header.flags & metallumGiLiveFlagPreserveExactV1) != 0
        if preserve, let current = currentHeader {
            if !retainCapturedBasis {
                retainedHeader = current
                for cascade in 0..<metallumGiLiveCascadeCountV1 {
                    retainedExactBrickMasks[cascade] = exactBrickMasks[cascade]
                    setRetainedExactOrigin(
                        (receiverOriginX[cascade], receiverOriginY[cascade],
                         receiverOriginZ[cascade]), cascade: cascade)
                    retainedReceiverBrickMasks[cascade] = receiverBrickMasks[cascade]
                    setRetainedReceiverOrigin(
                        (receiverOriginX[cascade], receiverOriginY[cascade],
                         receiverOriginZ[cascade]), cascade: cascade)
                }
            } else if admittedScrollRemapMask != 0 {
                for cascade in 0..<metallumGiLiveCascadeCountV1 {
                    let bit = UInt32(1) << UInt32(cascade)
                    if admittedScrollRemapMask & bit == 0 { continue }
                    let remappedOrigin = cascadeOrigin(current, cascade: cascade)
                    let previousOrigin = retainedExactOrigin(cascade: cascade)
                    let cellSize = Int64(Self.cellSizes[cascade])
                    let dx = Int64(remappedOrigin.0) - Int64(previousOrigin.0)
                    let dy = Int64(remappedOrigin.1) - Int64(previousOrigin.1)
                    let dz = Int64(remappedOrigin.2) - Int64(previousOrigin.2)
                    // Keep the original strict latent basis across source-independent remaps.
                    // Current exact masks may be zero only because source dirt is not known yet.
                    // The later authoritative plan must still subtract proven cumulative dirt.
                    if dx % cellSize == 0 && dy % cellSize == 0 && dz % cellSize == 0
                            && abs(dx / cellSize) < 32 && abs(dy / cellSize) < 32
                            && abs(dz / cellSize) < 32 {
                        retainedExactBrickMasks[cascade] = scrollRetainedMask(
                            previousMask: retainedExactBrickMasks[cascade],
                            deltaX: Int32(dx / cellSize), deltaY: Int32(dy / cellSize),
                            deltaZ: Int32(dz / cellSize))
                    } else {
                        retainedExactBrickMasks[cascade] = 0
                    }
                    setRetainedExactOrigin(remappedOrigin, cascade: cascade)
                    retainedReceiverBrickMasks[cascade] = receiverBrickMasks[cascade]
                    setRetainedReceiverOrigin(
                        (receiverOriginX[cascade], receiverOriginY[cascade],
                         receiverOriginZ[cascade]), cascade: cascade)
                }
                // Every completed remap above was consumed once. No transport write is
                // eligible for this branch, and pending outer cascade bases stay untouched.
                admittedScrollRemapMask = 0
                capturedBasisWorkAdmitted = false
            }
            // A compatible provisional/source handoff intentionally keeps the
            // per-cascade tuple captured before the first provisional invalidation.
        } else {
            retainedHeader = nil
            for cascade in 0..<metallumGiLiveCascadeCountV1 {
                retainedExactBrickMasks[cascade] = 0
                retainedExactOriginX[cascade] = 0
                retainedExactOriginY[cascade] = 0
                retainedExactOriginZ[cascade] = 0
                retainedReceiverBrickMasks[cascade] = 0
                retainedReceiverOriginX[cascade] = 0
                retainedReceiverOriginY[cascade] = 0
                retainedReceiverOriginZ[cascade] = 0
            }
        }
        if !retainCapturedBasis {
            capturedBasisWorkAdmitted = false
            capturedBasisNonRemapWorkAdmitted = false
            admittedScrollRemapMask = 0
        }
        currentHeader = header
        readyMask = 0
        for cascade in 0..<metallumGiLiveCascadeCountV1 {
            exactBrickMasks[cascade] = 0
            receiverBrickMasks[cascade] = 0
            requiredBrickMasks[cascade] = 0
        }
        preparedMask = 0
        let planStatus = applyCascadePlan(header)
        guard planStatus == metallumGiTransportStatusOK else { return planStatus }
        invalidations &+= 1
        resetCounts[Int(header.resetKind)] &+= 1
        return metallumGiTransportStatusOK
    }

    private func scrollRetainedMask(
        previousMask: UInt64, deltaX: Int32, deltaY: Int32, deltaZ: Int32
    ) -> UInt64 {
        var result: UInt64 = 0
        for destinationBrick in 0..<64 {
            let brickX = destinationBrick & 3
            let brickY = (destinationBrick >> 2) & 3
            let brickZ = destinationBrick >> 4
            var compatible = true
            for cornerZ in [0, 7] {
                for cornerY in [0, 7] {
                    for cornerX in [0, 7] {
                        let sourceX = Int32(brickX * 8 + cornerX) + deltaX
                        let sourceY = Int32(brickY * 8 + cornerY) + deltaY
                        let sourceZ = Int32(brickZ * 8 + cornerZ) + deltaZ
                        if sourceX < 0 || sourceX >= 32 || sourceY < 0 || sourceY >= 32
                                || sourceZ < 0 || sourceZ >= 32 {
                            compatible = false
                            continue
                        }
                        let sourceBrick = (Int(sourceZ) >> 3) << 4
                            | (Int(sourceY) >> 3) << 2 | (Int(sourceX) >> 3)
                        if previousMask & (UInt64(1) << UInt64(sourceBrick)) == 0 {
                            compatible = false
                        }
                    }
                }
            }
            if compatible { result |= UInt64(1) << UInt64(destinationBrick) }
        }
        return result
    }

    // Receiver bits prove read safety, not current exact publication. The remap kernel copies
    // every proven old texel and explicitly zeroes all other texels. A destination brick with
    // any spatial overlap is therefore safe to sample; RG confidence/coverage still rejects
    // its unknown/zero texels. Keep the stricter all-corner mask for exact/SLA publication.
    private func scrollRetainedReceiverMask(
        previousMask: UInt64, deltaX: Int32, deltaY: Int32, deltaZ: Int32
    ) -> UInt64 {
        var result: UInt64 = 0
        for destinationBrick in 0..<64 {
            let brickX = destinationBrick & 3
            let brickY = (destinationBrick >> 2) & 3
            let brickZ = destinationBrick >> 4
            // An eight-cell interval intersects at most two source bricks on each axis.
            // Its endpoint combinations enumerate every potentially intersecting source brick.
            corners: for cornerZ in 0..<2 {
                for cornerY in 0..<2 {
                    for cornerX in 0..<2 {
                        let sourceX = Int32(brickX * 8 + cornerX * 7) + deltaX
                        let sourceY = Int32(brickY * 8 + cornerY * 7) + deltaY
                        let sourceZ = Int32(brickZ * 8 + cornerZ * 7) + deltaZ
                        if sourceX < 0 || sourceX >= 32 || sourceY < 0 || sourceY >= 32
                                || sourceZ < 0 || sourceZ >= 32 { continue }
                        let sourceBrick = (Int(sourceZ) >> 3) << 4
                            | (Int(sourceY) >> 3) << 2 | (Int(sourceX) >> 3)
                        if previousMask & (UInt64(1) << UInt64(sourceBrick)) != 0 {
                            result |= UInt64(1) << UInt64(destinationBrick)
                            break corners
                        }
                    }
                }
            }
        }
        return result
    }

    private func retireWriteLocked(cascadeBit: UInt32, batch: UInt64) {
        nearContinuationBricks &= ~batch
        if nearContinuationBricks == 0 {
            nearContinuationSource = 0
            inFlightMask &= ~cascadeBit
        }
    }

    private func rollbackAdmission(
        cascade: Int, cascadeBit: UInt32, prepared: Bool,
        batch: UInt64,
        slot: MetallumGiLiveParamsSlotV1, reason: MetallumGiLiveAdmissionReasonV1
    ) {
        condition.lock()
        retireWriteLocked(cascadeBit: cascadeBit, batch: batch)
        slot.buildBusy = false
        recordAdmissionFailure(reason)
        if prepared {
            preparedMask &= ~cascadeBit
            exactBrickMasks[cascade] = 0
            receiverBrickMasks[cascade] = 0
            requiredBrickMasks[cascade] = 0
            readyMask &= ~cascadeBit
        }
        rejectedCount &+= 1
        condition.broadcast()
        condition.unlock()
    }

    func encodeCascade(
        commandBuffer: MTLCommandBuffer, fence: MTLFence?, inFlightSlot: Int,
        rawHeader: UnsafeRawPointer, headerBytes: UInt64,
        rawCells: UnsafeRawPointer, cellsBytes: UInt64
    ) -> Int32 {
        guard isOwnerThread() else { return metallumGiTransportStatusWrongThread }
        let fenceCompatible = fence.map {
            objectAddress($0.device) == objectAddress(device)
        } ?? true
        guard objectAddress(commandBuffer.device) == objectAddress(device),
              objectAddress(commandBuffer.commandQueue) == objectAddress(commandQueue),
              fenceCompatible, commandBuffer.status == .notEnqueued,
              inFlightSlot >= 0 && inFlightSlot < paramsSlots.count,
              headerBytes == UInt64(metallumGiLiveHeaderBytesV1),
              cellsBytes == UInt64(Self.cellCount * metallumGiTransportCellBytesV1)
        else { return metallumGiTransportStatusInvalid }
        let header = rawHeader.loadUnaligned(as: MetallumGiLiveHeaderV1.self)
        guard headerValid(header),
              header.flags & metallumGiLiveFlagIncrementalV1 != 0,
              header.flags & metallumGiLiveFlagResetCascadeHistoryV1 == 0
        else { return metallumGiTransportStatusInvalid }
        let cascade = Int(header.cascadeIndex)
        let cascadeBit = UInt32(1) << UInt32(cascade)
        let preparing = header.flags & metallumGiLiveFlagPrepareCascadeV1 != 0
        let preserving = header.flags & metallumGiLiveFlagPreserveExactV1 != 0
        let scrolling = header.flags & metallumGiLiveFlagScrollRemapV1 != 0
        let remapOnly = preparing && preserving && scrolling
            && header.reserved32 == 0 && header.reserved0 == 0
        let stageSemanticCells = !remapOnly && (preparing
            || stagedSemanticCascade != cascade
            || stagedSemanticFieldGeneration != header.fieldGeneration)
        guard remapOnly || (header.reserved32 > 0 && header.reserved0 != 0) else {
            return metallumGiTransportStatusInvalid
        }
        let origin = cascadeOrigin(header, cascade: cascade)
        let source = remapOnly ? nil : direct.liveTransportSnapshot(
            commandBuffer: commandBuffer, fence: fence, cascade: cascade, header: header)
        if !remapOnly && source == nil {
            condition.lock(); staleRejects &+= 1; condition.unlock()
            return metallumGiTransportStatusStale
        }

        if preparing && !remapOnly {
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
                    fromByteOffset: 8 + face, as: UInt8.self) != 0 { hasFace = true }
                if validity == 2, occupancy != 0, coverage != 0, hasFace {
                    actualValid &+= 1
                }
            }
            guard actualValid == header.validSurfaceCount,
                  actualUnknown == header.unknownCellCount
            else { return metallumGiTransportStatusInvalid }
        }

        var remapParams: MetallumGiLiveRemapParamsV1? = nil
        condition.lock()
        guard let current = currentHeader, sameEpoch(current, header),
              current.sourceTick == header.sourceTick else {
            staleRejects &+= 1; condition.unlock()
            return metallumGiTransportStatusStale
        }
        let alreadyPrepared = preparedMask & cascadeBit != 0
        if let reason = MetallumGiLiveAdmissionReasonV1.preparation(
                preparing: preparing, alreadyPrepared: alreadyPrepared, scrolling: scrolling,
                requiredMask: header.reserved1,
                admittedScroll: admittedScrollRemapMask & cascadeBit != 0) {
            NSLog("[metallum] G6 live reject preparation topology: cascade=\(cascade) "
                + "preparing=\(preparing) alreadyPrepared=\(alreadyPrepared) "
                + "scrolling=\(scrolling) admittedScrollMask=\(admittedScrollRemapMask) "
                + "required=\(header.reserved1)")
            recordAdmissionFailure(reason)
            rejectedCount &+= 1; condition.unlock()
            return metallumGiTransportStatusRejected
        }
        let slot = paramsSlots[inFlightSlot]
        let overlapping = inFlightMask != 0
        let admittedBatchMask = header.reserved0
        let mayContinue = cascade == 0 && !preparing && !scrolling && !stageSemanticCells
        if slot.buildBusy || (overlapping && (!mayContinue || inFlightMask != cascadeBit
                || nearContinuationBricks == 0 || nearContinuationSource != header.sourceStamp
                || nearContinuationBricks & admittedBatchMask != 0)) {
            busyRejects &+= 1; condition.unlock()
            return metallumGiTransportStatusBusy
        }
        if preparing {
            requiredBrickMasks[cascade] = header.reserved1
            var retainedExact: UInt64 = 0
            var retainedReceiver: UInt64 = 0
            if preserving, retainedHeader != nil {
                let previousOrigin = retainedExactOrigin(cascade: cascade)
                let previousReceiverOrigin = retainedReceiverOrigin(cascade: cascade)
                let cellSize = Self.cellSizes[cascade]
                let dxBlocks = origin.0 - previousOrigin.0
                let dyBlocks = origin.1 - previousOrigin.1
                let dzBlocks = origin.2 - previousOrigin.2
                let receiverDxBlocks = origin.0 - previousReceiverOrigin.0
                let receiverDyBlocks = origin.1 - previousReceiverOrigin.1
                let receiverDzBlocks = origin.2 - previousReceiverOrigin.2
                if scrolling {
                    guard dxBlocks % cellSize == 0, dyBlocks % cellSize == 0,
                          dzBlocks % cellSize == 0,
                          receiverDxBlocks % cellSize == 0,
                          receiverDyBlocks % cellSize == 0,
                          receiverDzBlocks % cellSize == 0 else {
                        NSLog("[metallum] G6 live reject scroll alignment: cascade=\(cascade) "
                            + "cell=\(cellSize) exactDelta=[\(dxBlocks),\(dyBlocks),\(dzBlocks)] "
                            + "receiverDelta=[\(receiverDxBlocks),\(receiverDyBlocks),"
                            + "\(receiverDzBlocks)] current=[\(origin.0),\(origin.1),\(origin.2)] "
                            + "exactPrevious=[\(previousOrigin.0),\(previousOrigin.1),"
                            + "\(previousOrigin.2)] receiverPrevious=[\(previousReceiverOrigin.0),"
                            + "\(previousReceiverOrigin.1),\(previousReceiverOrigin.2)]")
                        recordAdmissionFailure(.scrollAlignment)
                        rejectedCount &+= 1; condition.unlock()
                        return metallumGiTransportStatusRejected
                    }
                    let dx = dxBlocks / cellSize
                    let dy = dyBlocks / cellSize
                    let dz = dzBlocks / cellSize
                    let receiverDx = receiverDxBlocks / cellSize
                    let receiverDy = receiverDyBlocks / cellSize
                    let receiverDz = receiverDzBlocks / cellSize
                    guard abs(dx) < 32, abs(dy) < 32, abs(dz) < 32,
                          abs(receiverDx) < 32, abs(receiverDy) < 32,
                          abs(receiverDz) < 32 else {
                        NSLog("[metallum] G6 live reject scroll range: cascade=\(cascade) "
                            + "exactDelta=[\(dx),\(dy),\(dz)] "
                            + "receiverDelta=[\(receiverDx),\(receiverDy),\(receiverDz)]")
                        recordAdmissionFailure(.scrollRange)
                        rejectedCount &+= 1; condition.unlock()
                        return metallumGiTransportStatusRejected
                    }
                    retainedExact = scrollRetainedMask(
                        previousMask: retainedExactBrickMasks[cascade],
                        deltaX: dx, deltaY: dy, deltaZ: dz)
                    retainedReceiver = scrollRetainedReceiverMask(
                        previousMask: retainedReceiverBrickMasks[cascade],
                        deltaX: receiverDx, deltaY: receiverDy, deltaZ: receiverDz)
                    remapParams = MetallumGiLiveRemapParamsV1(
                        cascadeIndex: UInt32(cascade), deltaX: receiverDx,
                        deltaY: receiverDy, deltaZ: receiverDz,
                        previousReceiverMask: retainedReceiverBrickMasks[cascade],
                        requiredMask: header.reserved1)
                } else {
                    guard dxBlocks == 0, dyBlocks == 0, dzBlocks == 0,
                          retainedReceiverBrickMasks[cascade] == 0
                            || (receiverDxBlocks == 0 && receiverDyBlocks == 0
                                && receiverDzBlocks == 0) else {
                        NSLog("[metallum] G6 live reject retained origin mismatch: "
                            + "cascade=\(cascade) exactDelta=[\(dxBlocks),\(dyBlocks),"
                            + "\(dzBlocks)] receiverDelta=[\(receiverDxBlocks),"
                            + "\(receiverDyBlocks),\(receiverDzBlocks)] "
                            + "receiverMask=\(retainedReceiverBrickMasks[cascade])")
                        recordAdmissionFailure(.retainedOrigin)
                        rejectedCount &+= 1; condition.unlock()
                        return metallumGiTransportStatusRejected
                    }
                    retainedExact = retainedExactBrickMasks[cascade]
                    retainedReceiver = retainedReceiverBrickMasks[cascade]
                }
            }
            exactBrickMasks[cascade] = retainedExact & ~header.reserved1
            // The remap encoder precedes every terrain draw in this command buffer. For a
            // same-origin update the retained texels are already resident; for scroll they
            // become valid at the new origin before the draw. Never carry history through a
            // non-preserving world/teleport/device reset.
            receiverBrickMasks[cascade] = preserving ? retainedReceiver : 0
            setReceiverOrigin(origin, cascade: cascade)
            preparedMask |= cascadeBit
            readyMask &= ~cascadeBit
        }
        inFlightMask = cascadeBit
        if mayContinue {
            nearContinuationBricks |= admittedBatchMask
            nearContinuationSource = header.sourceStamp
        }
        slot.buildBusy = true
        let admittedGeneration = header.fieldGeneration
        let admittedSourceTick = header.sourceTick
        condition.unlock()

        var transportHeader = MetallumGiTransportHeaderV1(
            abiVersion: UInt32(metallumGiTransportAbiVersionV1),
            headerBytes: UInt32(metallumGiTransportHeaderBytesV1),
            worldGeneration: header.worldGeneration,
            clipmapGeneration: header.clipmapGeneration,
            paletteGeneration: header.paletteGeneration,
            contentGeneration: header.contentGeneration,
            staticSourceEpoch: header.staticSourceEpoch,
            environmentEpoch: header.environmentEpoch,
            originX: origin.0, originY: origin.1, originZ: origin.2,
            cellCount: UInt32(Self.cellCount), iterationCount: 1, maximumDistance: 8,
            validSurfaceCount: header.validSurfaceCount,
            unknownCellCount: header.unknownCellCount,
            formWeightNormalization: Self.formWeightNormalization,
            fp16AbsoluteTolerance: Self.fp16AbsoluteTolerance,
            fp16RelativeTolerance: Self.fp16RelativeTolerance,
            flags: header.flags, sourceStamp: header.sourceStamp,
            reserved0: header.reserved0, reserved1: header.reserved1)
        if !overlapping {
            withUnsafeBytes(of: &transportHeader) {
                sharedStaging.transportHeader.contents().copyMemory(
                    from: $0.baseAddress!, byteCount: metallumGiTransportHeaderBytesV1)
            }
        }
        if stageSemanticCells {
            sharedStaging.cells.contents().copyMemory(
                from: rawCells, byteCount: Int(cellsBytes))
            stagedSemanticCascade = cascade
            stagedSemanticFieldGeneration = header.fieldGeneration
        }

        let pass = MTLComputePassDescriptor()
        attachGpuTiming(pass, commandBuffer: commandBuffer, stage: .giTransport)
        guard let encoder = trackedMakeComputeCommandEncoder(commandBuffer, descriptor: pass) else {
            rollbackAdmission(cascade: cascade, cascadeBit: cascadeBit,
                              prepared: preparing, batch: admittedBatchMask, slot: slot, reason: .computeEncoder)
            return metallumGiTransportStatusRejected
        }
        encoder.label = remapOnly
            ? "G6 immediate compatible scroll remap cascade \(cascade)"
            : "G6 bounded live bricks cascade \(cascade)"
        if let fence { encoder.waitForFence(fence) }
        let group = MTLSize(width: 4, height: 4, depth: 4)
        if var remapParams {
            guard MemoryLayout<MetallumGiLiveRemapParamsV1>.size == 32 else {
                trackedEndEncoding(encoder)
                rollbackAdmission(cascade: cascade, cascadeBit: cascadeBit,
                                  prepared: preparing, batch: admittedBatchMask, slot: slot, reason: .remapLayout)
                return metallumGiTransportStatusRejected
            }
            encoder.setComputePipelineState(remapPipeline)
            encoder.setBytes(&remapParams, length: 32, index: 0)
            encoder.setTexture(shRed, index: 0)
            encoder.setTexture(shGreen, index: 1)
            encoder.setTexture(shBlue, index: 2)
            encoder.setTexture(confidence, index: 3)
            encoder.setTexture(scratchRed, index: 4)
            encoder.setTexture(scratchGreen, index: 5)
            encoder.setTexture(scratchBlue, index: 6)
            encoder.setTexture(scratchConfidence, index: 7)
            encoder.dispatchThreads(
                MTLSize(width: Self.edge, height: Self.edge, depth: Self.edge),
                threadsPerThreadgroup: group)
            encoder.memoryBarrier(scope: .textures)

            // Publish from the disjoint scratch in the same encoder. Once the
            // encoder exists, no later admission failure can leave an accepted
            // scroll half-encoded or cause a retry to shift the atlas twice.
            encoder.setComputePipelineState(publishRemapPipeline)
            encoder.setBytes(&remapParams, length: 32, index: 0)
            encoder.setTexture(scratchRed, index: 0)
            encoder.setTexture(scratchGreen, index: 1)
            encoder.setTexture(scratchBlue, index: 2)
            encoder.setTexture(scratchConfidence, index: 3)
            encoder.setTexture(shRed, index: 4)
            encoder.setTexture(shGreen, index: 5)
            encoder.setTexture(shBlue, index: 6)
            encoder.setTexture(confidence, index: 7)
            encoder.dispatchThreads(
                MTLSize(width: Self.edge, height: Self.edge, depth: Self.edge),
                threadsPerThreadgroup: group)
            encoder.memoryBarrier(scope: .textures)
        }
        var cascadeWord = UInt32(cascade)
        if preparing && !preserving && !scrolling && header.reserved1 != 0 {
            encoder.setComputePipelineState(clearBricksPipeline)
            encoder.setBuffer(sharedStaging.transportHeader, offset: 0, index: 0)
            encoder.setBytes(&cascadeWord, length: MemoryLayout<UInt32>.size, index: 1)
            encoder.setTexture(shRed, index: 0)
            encoder.setTexture(shGreen, index: 1)
            encoder.setTexture(shBlue, index: 2)
            encoder.setTexture(confidence, index: 3)
            encoder.dispatchThreads(
                MTLSize(width: 8, height: 8,
                        depth: 8 * Int(header.reserved1.nonzeroBitCount)),
                threadsPerThreadgroup: group)
            encoder.memoryBarrier(scope: .textures)
        }
        if let source {
            encoder.setComputePipelineState(liveTransportPipeline)
            if overlapping {
                // Metal copies this packet into the command encoder. The earlier
                // submission still owns the shared header and the cells stay immutable.
                encoder.setBytes(&transportHeader, length: metallumGiTransportHeaderBytesV1, index: 0)
            } else {
                encoder.setBuffer(sharedStaging.transportHeader, offset: 0, index: 0)
            }
            encoder.setBuffer(sharedStaging.cells, offset: 0, index: 1)
            encoder.setBytes(&cascadeWord, length: MemoryLayout<UInt32>.size, index: 2)
            encoder.setTexture(source.directFaceEnergy, index: 0)
            encoder.setTexture(source.geometry, index: 1)
            encoder.setTexture(shRed, index: 2)
            encoder.setTexture(shGreen, index: 3)
            encoder.setTexture(shBlue, index: 4)
            encoder.setTexture(confidence, index: 5)
            encoder.dispatchThreads(
                MTLSize(width: 8, height: 8, depth: 8 * Int(header.reserved32)),
                threadsPerThreadgroup: group)
        }
        if let fence { encoder.updateFence(fence) }
        trackedEndEncoding(encoder)

        condition.lock()
        capturedBasisWorkAdmitted = true
        if !remapOnly { capturedBasisNonRemapWorkAdmitted = true }
        if preparing && scrolling {
            admittedScrollRemapMask |= cascadeBit
        }
        condition.unlock()

        commandBuffer.addCompletedHandler { [self] completed in
            condition.lock()
            retireWriteLocked(cascadeBit: cascadeBit, batch: admittedBatchMask)
            slot.buildBusy = false
            if completed.status == .completed {
                transportDispatches &+= 1
                cascadeBuilds[cascade] &+= 1
                if let current = currentHeader,
                   current.fieldGeneration == admittedGeneration,
                   current.sourceTick == admittedSourceTick,
                   sameEpoch(current, header) {
                    exactBrickMasks[cascade] |= admittedBatchMask
                    receiverBrickMasks[cascade] |= admittedBatchMask
                    if exactBrickMasks[cascade] == UInt64.max {
                        readyMask |= cascadeBit
                    }
                }
            } else {
                if preparing {
                    preparedMask &= ~cascadeBit
                    exactBrickMasks[cascade] = 0
                    receiverBrickMasks[cascade] = 0
                    requiredBrickMasks[cascade] = 0
                }
                readyMask &= ~cascadeBit
                rejectedCount &+= 1
                let error = completed.error.map { $0 as NSError }
                lastFailureStatus = Int32(truncatingIfNeeded: completed.status.rawValue)
                lastFailureDomainKind = metallumGiLiveErrorDomainNoneV1
                if let error {
                    lastFailureDomainKind = error.domain == MTLCommandBufferErrorDomain
                        ? metallumGiLiveErrorDomainMetalV1
                        : metallumGiLiveErrorDomainOtherV1
                }
                lastFailureCode = error.map { Int32(truncatingIfNeeded: $0.code) } ?? 0
                lastFailureRecoveryKind = metallumGiLiveErrorRecoveryNoneV1
                if let error, error.domain == MTLCommandBufferErrorDomain {
                    if error.code == Int(MTLCommandBufferError.Code.timeout.rawValue) {
                        lastFailureRecoveryKind = metallumGiLiveErrorRecoveryTimeoutV1
                    } else if error.code == Int(MTLCommandBufferError.Code.outOfMemory.rawValue) {
                        lastFailureRecoveryKind = metallumGiLiveErrorRecoveryOutOfMemoryV1
                    }
                    NSLog("[metallum] G6 live brick encode failed: domain=%@ code=%ld status=%ld description=%@",
                          error.domain, error.code, completed.status.rawValue,
                          error.localizedDescription)
                } else {
                    NSLog("[metallum] G6 live brick encode failed: domain=%@ code=%ld status=%ld description=%@",
                          error?.domain ?? "none", error?.code ?? 0,
                          completed.status.rawValue,
                          error?.localizedDescription ?? "missing NSError")
                }
            }
            condition.broadcast()
            condition.unlock()
        }
        return metallumGiTransportStatusOK
    }

    private func writeParams(
        _ buffer: MTLBuffer, carrierSafe: Bool, suppressed: SIMD3<UInt64>
    ) -> UInt32 {
        let raw = buffer.contents()
        memset(raw, 0, buffer.length)
        condition.lock()
        defer { condition.unlock() }
        lastBindVisibleMask = 0
        guard let header = currentHeader else { return 0 }
        var visibleMask: UInt32 = 0
        for cascade in 0..<metallumGiLiveCascadeCountV1 {
            let origin = (receiverOriginX[cascade], receiverOriginY[cascade],
                          receiverOriginZ[cascade])
            let base = cascade * 16
            raw.storeBytes(of: origin.0, toByteOffset: base, as: Int32.self)
            raw.storeBytes(of: origin.1, toByteOffset: base + 4, as: Int32.self)
            raw.storeBytes(of: origin.2, toByteOffset: base + 8, as: Int32.self)
            raw.storeBytes(of: Int32(Self.edge), toByteOffset: base + 12, as: Int32.self)
            let cellSize = Self.cellSizes[cascade]
            let inverseSpan = Float(1.0 / Float(Self.edge * Int(cellSize)))
            let scaleBase = 48 + cascade * 16
            raw.storeBytes(of: inverseSpan, toByteOffset: scaleBase, as: Float.self)
            raw.storeBytes(of: inverseSpan, toByteOffset: scaleBase + 4, as: Float.self)
            raw.storeBytes(of: inverseSpan, toByteOffset: scaleBase + 8, as: Float.self)
            raw.storeBytes(of: Float(cellSize), toByteOffset: scaleBase + 12, as: Float.self)
            let sampleable = carrierSafe ? receiverBrickMasks[cascade] & ~suppressed[cascade] : 0
            raw.storeBytes(of: sampleable, toByteOffset: 128 + cascade * 8, as: UInt64.self)
            if sampleable != 0 { visibleMask |= UInt32(1) << UInt32(cascade) }
        }
        raw.storeBytes(of: visibleMask, toByteOffset: 96, as: UInt32.self)
        raw.storeBytes(of: carrierSafe ? UInt32(1) : UInt32(0),
                       toByteOffset: 100, as: UInt32.self)
        raw.storeBytes(of: UInt32(metallumGiLiveAbiVersionV1),
                       toByteOffset: 104, as: UInt32.self)
        raw.storeBytes(of: UInt32(truncatingIfNeeded: header.fieldGeneration),
                       toByteOffset: 108, as: UInt32.self)
        raw.storeBytes(of: UInt32(metallumGiLiveAtlasDepthV1),
                       toByteOffset: 112, as: UInt32.self)
        raw.storeBytes(of: UInt32(4), toByteOffset: 116, as: UInt32.self)
        raw.storeBytes(of: UInt32(truncatingIfNeeded: header.worldGeneration),
                       toByteOffset: 120, as: UInt32.self)
        raw.storeBytes(of: UInt32(truncatingIfNeeded: header.sourceTick),
                       toByteOffset: 124, as: UInt32.self)
        lastBindVisibleMask = visibleMask
        return visibleMask
    }

    func bindVertex(
        encoder: MTLRenderCommandEncoder, inFlightSlot: Int, carrierSafe: Int32, suppressed: SIMD3<UInt64>
    ) -> Int32 {
        guard isOwnerThread() else { return metallumGiTransportStatusWrongThread }
        guard inFlightSlot >= 0 && inFlightSlot < paramsSlots.count,
              carrierSafe == 0 || carrierSafe == 1,
              objectAddress(encoder.device) == objectAddress(device)
        else { return metallumGiTransportStatusInvalid }
        encoder.setVertexTexture(shRed, index: 6)
        encoder.setVertexTexture(shGreen, index: 7)
        encoder.setVertexTexture(shBlue, index: 8)
        encoder.setVertexTexture(confidence, index: 9)
        encoder.setVertexSamplerState(sampler, index: 6)
        encoder.setVertexSamplerState(sampler, index: 7)
        encoder.setVertexSamplerState(sampler, index: 8)
        encoder.setVertexSamplerState(sampler, index: 9)
        let slot = paramsSlots[inFlightSlot]
        let mask = writeParams(slot.params, carrierSafe: carrierSafe == 1, suppressed: suppressed)
        direct.bindFineTopology(encoder: encoder, params: slot.params.contents())
        encoder.setVertexBuffer(slot.params, offset: 0, index: 25)
        condition.lock()
        bindCount &+= 1
        if mask == 0 { zeroBindings &+= 1 } else { fieldBindings &+= 1 }
        condition.unlock()
        return mask == 0 ? 0 : metallumGiTransportStatusOK
    }

    private func residentBytes() -> UInt64 {
        UInt64(shRed.allocatedSize + shGreen.allocatedSize + shBlue.allocatedSize
            + confidence.allocatedSize + scratchRed.allocatedSize
            + scratchGreen.allocatedSize + scratchBlue.allocatedSize
            + scratchConfidence.allocatedSize)
    }

    private func stagingBytes() -> UInt64 {
        var bytes = sharedStaging.allocatedBytes
        for slot in paramsSlots { bytes += UInt64(slot.params.allocatedSize) }
        return bytes
    }

    private func debugProbeSnapshotStillMatches(_ probe: MetallumGiLiveDebugProbeV1) -> Bool {
        guard let snapshot = probe.header, let current = currentHeader,
              sameEpoch(snapshot, current), snapshot.sourceTick == current.sourceTick,
              probe.readyMask == readyMask
        else { return false }
        for cascade in 0..<metallumGiLiveCascadeCountV1 {
            guard probe.receiverMasks[cascade] == receiverBrickMasks[cascade],
                  probe.receiverOriginX[cascade] == receiverOriginX[cascade],
                  probe.receiverOriginY[cascade] == receiverOriginY[cascade],
                  probe.receiverOriginZ[cascade] == receiverOriginZ[cascade]
            else { return false }
        }
        return true
    }

    /** Maps an arbitrary world block coordinate to the containing coarse-cascade cell. */
    private func debugProbeLocalCoordinate(_ delta: Int32, cellSize: Int32) -> Int {
        let truncated = delta / cellSize
        let remainder = delta % cellSize
        return Int(remainder < 0 ? truncated - 1 : truncated)
    }

    func beginDebugProbe(
        rawRequest: UnsafeRawPointer, requestBytes: UInt64
    ) -> Int32 {
        guard isOwnerThread() else { return metallumGiTransportStatusWrongThread }
        guard requestBytes == UInt64(metallumGiLiveDebugProbeRequestBytesV1),
              rawRequest.loadUnaligned(as: Int32.self) == metallumGiLiveDebugProbeAbiVersionV1,
              let probe = debugProbe
        else { return metallumGiTransportStatusInvalid }
        let sampleCount = Int(rawRequest.loadUnaligned(fromByteOffset: 4, as: Int32.self))
        guard sampleCount > 0 && sampleCount <= metallumGiLiveDebugProbeMaxSamplesV1 else {
            return metallumGiTransportStatusInvalid
        }

        condition.lock()
        guard inFlightMask == 0, !probe.inFlight, !probe.ready,
              let header = currentHeader
        else {
            condition.unlock()
            return metallumGiTransportStatusBusy
        }
        var samples: [MetallumGiLiveDebugProbeSampleV1] = []
        samples.reserveCapacity(sampleCount)
        for sampleIndex in 0..<sampleCount {
            let base = 8 + sampleIndex * metallumGiLiveDebugProbeSampleBytesV1
            let cascade = Int(rawRequest.loadUnaligned(fromByteOffset: base, as: Int32.self))
            let worldX = rawRequest.loadUnaligned(fromByteOffset: base + 4, as: Int32.self)
            let worldY = rawRequest.loadUnaligned(fromByteOffset: base + 8, as: Int32.self)
            let worldZ = rawRequest.loadUnaligned(fromByteOffset: base + 12, as: Int32.self)
            guard cascade >= 0 && cascade < metallumGiLiveCascadeCountV1 else {
                condition.unlock()
                return metallumGiTransportStatusInvalid
            }
            let cellSize = Self.cellSizes[cascade]
            let dx = worldX - receiverOriginX[cascade]
            let dy = worldY - receiverOriginY[cascade]
            let dz = worldZ - receiverOriginZ[cascade]
            let localX = debugProbeLocalCoordinate(dx, cellSize: cellSize)
            let localY = debugProbeLocalCoordinate(dy, cellSize: cellSize)
            let localZ = debugProbeLocalCoordinate(dz, cellSize: cellSize)
            guard localX >= 0 && localX < Self.edge,
                  localY >= 0 && localY < Self.edge,
                  localZ >= 0 && localZ < Self.edge
            else {
                condition.unlock()
                return metallumGiTransportStatusInvalid
            }
            samples.append(MetallumGiLiveDebugProbeSampleV1(
                cascade: cascade, worldX: worldX, worldY: worldY, worldZ: worldZ,
                localX: localX, localY: localY, localZ: localZ))
        }
        probe.sampleCount = sampleCount
        probe.samples = samples
        probe.header = header
        probe.readyMask = readyMask
        probe.receiverMasks = receiverBrickMasks
        probe.receiverOriginX = receiverOriginX
        probe.receiverOriginY = receiverOriginY
        probe.receiverOriginZ = receiverOriginZ
        probe.failure = 0
        probe.inFlight = true
        condition.unlock()

        guard let commandBuffer = commandQueue.makeCommandBuffer(),
              let blit = commandBuffer.makeBlitCommandEncoder()
        else {
            condition.lock()
            probe.inFlight = false
            probe.failure = metallumGiTransportStatusRejected
            condition.broadcast()
            condition.unlock()
            return metallumGiTransportStatusRejected
        }
        commandBuffer.label = "Metallum G6 benchmark debug probe"
        blit.label = "G6 targeted field texel probe"
        let textures = [shRed, shGreen, shBlue, confidence]
        for sampleIndex in 0..<sampleCount {
            let sample = samples[sampleIndex]
            let sourceOrigin = MTLOrigin(
                x: sample.localX, y: sample.localY,
                z: sample.localZ + sample.cascade * Self.edge)
            for channel in 0..<textures.count {
                let destinationOffset = (sampleIndex * textures.count + channel)
                    * metallumGiLiveDebugProbeReadbackRowBytesV1
                blit.copy(from: textures[channel], sourceSlice: 0, sourceLevel: 0,
                          sourceOrigin: sourceOrigin,
                          sourceSize: MTLSize(width: 1, height: 1, depth: 1),
                          to: probe.readback, destinationOffset: destinationOffset,
                          destinationBytesPerRow: metallumGiLiveDebugProbeReadbackRowBytesV1,
                          destinationBytesPerImage: metallumGiLiveDebugProbeReadbackRowBytesV1)
            }
        }
        blit.endEncoding()
        commandBuffer.addCompletedHandler { [weak self] completed in
            guard let self else { return }
            self.condition.lock()
            probe.inFlight = false
            probe.ready = completed.status == .completed
            probe.failure = probe.ready ? 0 : metallumGiTransportStatusRejected
            self.condition.broadcast()
            self.condition.unlock()
        }
        commandBuffer.commit()
        return metallumGiTransportStatusOK
    }

    func pollDebugProbe(
        destination: UnsafeMutableRawPointer, destinationBytes: UInt64
    ) -> Int32 {
        guard isOwnerThread() else { return metallumGiTransportStatusWrongThread }
        guard destinationBytes == UInt64(metallumGiLiveDebugProbeResultBytesV1),
              let probe = debugProbe
        else { return metallumGiTransportStatusInvalid }
        condition.lock()
        if probe.failure != 0 {
            let result = probe.failure
            probe.failure = 0
            condition.unlock()
            return result
        }
        guard !probe.inFlight else {
            condition.unlock()
            return metallumGiTransportStatusBusy
        }
        guard probe.ready else {
            condition.unlock()
            return metallumGiTransportStatusBusy
        }
        guard debugProbeSnapshotStillMatches(probe), let header = probe.header else {
            probe.ready = false
            condition.unlock()
            return metallumGiTransportStatusStale
        }

        memset(destination, 0, Int(destinationBytes))
        destination.storeBytes(of: metallumGiLiveDebugProbeAbiVersionV1,
                               toByteOffset: 0, as: Int32.self)
        destination.storeBytes(of: Int32(probe.sampleCount), toByteOffset: 4, as: Int32.self)
        destination.storeBytes(of: header.worldGeneration, toByteOffset: 8, as: UInt64.self)
        destination.storeBytes(of: header.clipmapGeneration, toByteOffset: 16, as: UInt64.self)
        destination.storeBytes(of: header.paletteGeneration, toByteOffset: 24, as: UInt64.self)
        destination.storeBytes(of: header.contentGeneration, toByteOffset: 32, as: UInt64.self)
        destination.storeBytes(of: header.staticSourceEpoch, toByteOffset: 40, as: UInt64.self)
        destination.storeBytes(of: header.dynamicSourceEpoch, toByteOffset: 48, as: UInt64.self)
        destination.storeBytes(of: header.environmentEpoch, toByteOffset: 56, as: UInt64.self)
        destination.storeBytes(of: header.fieldGeneration, toByteOffset: 64, as: UInt64.self)
        destination.storeBytes(of: header.sourceTick, toByteOffset: 72, as: UInt64.self)
        for cascade in 0..<metallumGiLiveCascadeCountV1 {
            let originOffset = 80 + cascade * 12
            destination.storeBytes(of: probe.receiverOriginX[cascade],
                                   toByteOffset: originOffset, as: Int32.self)
            destination.storeBytes(of: probe.receiverOriginY[cascade],
                                   toByteOffset: originOffset + 4, as: Int32.self)
            destination.storeBytes(of: probe.receiverOriginZ[cascade],
                                   toByteOffset: originOffset + 8, as: Int32.self)
        }
        var receiverMask: UInt32 = 0
        for cascade in 0..<metallumGiLiveCascadeCountV1
                where probe.receiverMasks[cascade] != 0 {
            receiverMask |= UInt32(1) << UInt32(cascade)
        }
        destination.storeBytes(of: probe.readyMask, toByteOffset: 116, as: UInt32.self)
        destination.storeBytes(of: receiverMask, toByteOffset: 120, as: UInt32.self)
        destination.storeBytes(of: (UInt32(1) << UInt32(probe.sampleCount)) - 1,
                               toByteOffset: 124, as: UInt32.self)

        let rawReadback = probe.readback.contents()
        for sampleIndex in 0..<probe.sampleCount {
            let sample = probe.samples[sampleIndex]
            let sampleOffset = 128 + sampleIndex * metallumGiLiveDebugProbeResultSampleBytesV1
            destination.storeBytes(of: Int32(sample.cascade), toByteOffset: sampleOffset, as: Int32.self)
            destination.storeBytes(of: sample.worldX, toByteOffset: sampleOffset + 4, as: Int32.self)
            destination.storeBytes(of: sample.worldY, toByteOffset: sampleOffset + 8, as: Int32.self)
            destination.storeBytes(of: sample.worldZ, toByteOffset: sampleOffset + 12, as: Int32.self)
            destination.storeBytes(of: Int32(sample.localX), toByteOffset: sampleOffset + 16, as: Int32.self)
            destination.storeBytes(of: Int32(sample.localY), toByteOffset: sampleOffset + 20, as: Int32.self)
            destination.storeBytes(of: Int32(sample.localZ), toByteOffset: sampleOffset + 24, as: Int32.self)
            destination.storeBytes(of: Int32(1), toByteOffset: sampleOffset + 28, as: Int32.self)
            for axis in 0..<3 {
                let channelOffset = (sampleIndex * 4 + axis)
                    * metallumGiLiveDebugProbeReadbackRowBytesV1
                for side in 0..<2 {
                    let low = UInt32(UInt16(littleEndian: rawReadback.loadUnaligned(
                        fromByteOffset: channelOffset + side * 4, as: UInt16.self)))
                    let high = UInt32(UInt16(littleEndian: rawReadback.loadUnaligned(
                        fromByteOffset: channelOffset + side * 4 + 2, as: UInt16.self)))
                    destination.storeBytes(of: low | (high << 16),
                        toByteOffset: sampleOffset + 32 + (axis * 2 + side) * 4, as: UInt32.self)
                }
            }
            let confidenceOffset = (sampleIndex * 4 + 3)
                * metallumGiLiveDebugProbeReadbackRowBytesV1
            destination.storeBytes(of: rawReadback.loadUnaligned(
                fromByteOffset: confidenceOffset, as: UInt8.self),
                                   toByteOffset: sampleOffset + 80, as: UInt8.self)
            destination.storeBytes(of: rawReadback.loadUnaligned(
                fromByteOffset: confidenceOffset + 1, as: UInt8.self),
                                   toByteOffset: sampleOffset + 81, as: UInt8.self)
        }
        probe.ready = false
        probe.samples.removeAll(keepingCapacity: true)
        condition.unlock()
        return metallumGiTransportStatusOK
    }

    func stats() -> MetallumGiLiveStatsV1? {
        guard isOwnerThread() else { return nil }
        condition.lock()
        defer { condition.unlock() }
        let header = currentHeader
        let resident = residentBytes()
        let staging = stagingBytes()
        var receiverVisibleMask: UInt32 = 0
        for cascade in 0..<metallumGiLiveCascadeCountV1
                where receiverBrickMasks[cascade] != 0 {
            receiverVisibleMask |= UInt32(1) << UInt32(cascade)
        }
        let receiverMaskState = receiverVisibleMask | (lastBindVisibleMask << 8)
        return MetallumGiLiveStatsV1(
            readyMask: readyMask, buildInFlight: inFlightMask == 0 ? 0 : 1,
            shaderLibraryMode: shaderLibraryMode,
            receiverMaskState: receiverMaskState,
            worldGeneration: header?.worldGeneration ?? 0,
            clipmapGeneration: header?.clipmapGeneration ?? 0,
            contentGeneration: header?.contentGeneration ?? 0,
            staticSourceEpoch: header?.staticSourceEpoch ?? 0,
            dynamicSourceEpoch: header?.dynamicSourceEpoch ?? 0,
            environmentEpoch: header?.environmentEpoch ?? 0,
            fieldGeneration: header?.fieldGeneration ?? 0,
            sourceTick: header?.sourceTick ?? 0,
            allocatedBytes: resident + staging + metallumGiLiveLifetimeOverheadBytesV1,
            residentBytes: resident, stagingBytes: staging,
            transportDispatches: transportDispatches,
            cascadeBuilds0: cascadeBuilds[0], cascadeBuilds1: cascadeBuilds[1],
            cascadeBuilds2: cascadeBuilds[2], invalidations: invalidations,
            staleRejects: staleRejects, busyRejects: busyRejects,
            rejectedCount: rejectedCount, bindCount: bindCount,
            zeroBindings: zeroBindings, fieldBindings: fieldBindings,
            resetWorld: resetCounts[0], resetTeleport: resetCounts[1],
            resetScroll: resetCounts[2], resetSource: resetCounts[3],
            resetExplicit: resetCounts[4], resetDevice: resetCounts[5],
            lastFailureStatus: lastFailureStatus,
            lastFailureDomainKind: lastFailureDomainKind,
            lastFailureCode: lastFailureCode,
            lastFailureRecoveryKind: lastFailureRecoveryKind)
    }
}

private enum MetallumGiLiveContextRegistryV1 {
    private static let lock = NSLock()
    nonisolated(unsafe) private static var contexts: [UInt: MetallumGiLiveContextV1] = [:]

    static func register(_ context: MetallumGiLiveContextV1) -> UnsafeMutableRawPointer {
        let raw = Unmanaged.passRetained(context).toOpaque()
        lock.lock(); contexts[UInt(bitPattern: raw)] = context; lock.unlock()
        return raw
    }

    static func resolve(_ raw: UnsafeMutableRawPointer) -> MetallumGiLiveContextV1? {
        lock.lock(); let context = contexts[UInt(bitPattern: raw)]; lock.unlock()
        return context
    }

    static func unregister(_ raw: UnsafeMutableRawPointer) -> MetallumGiLiveContextV1? {
        lock.lock(); let context = contexts.removeValue(forKey: UInt(bitPattern: raw)); lock.unlock()
        guard context != nil else { return nil }
        _ = Unmanaged<MetallumGiLiveContextV1>.fromOpaque(raw).takeRetainedValue()
        return context
    }
}

@_cdecl("metallum_gi_live_abi_version_v1")
public func metallum_gi_live_abi_version_v1() -> Int32 { metallumGiLiveAbiVersionV1 }

@_cdecl("metallum_gi_live_debug_probe_abi_version_v1")
public func metallum_gi_live_debug_probe_abi_version_v1() -> Int32 {
    metallumGiLiveDebugProbeAbiVersionV1
}

@_cdecl("metallum_gi_live_debug_probe_layout_v1")
public func metallum_gi_live_debug_probe_layout_v1(
    _ destination: UnsafeMutableRawPointer?, _ destinationBytes: UInt64
) -> Int32 {
    guard let destination,
          destinationBytes >= UInt64(metallumGiLiveDebugProbeLayoutBytesV1)
    else { return metallumGiTransportStatusInvalid }
    let words: [Int32] = [
        metallumGiLiveDebugProbeAbiVersionV1,
        Int32(metallumGiLiveDebugProbeLayoutBytesV1),
        Int32(metallumGiLiveDebugProbeRequestBytesV1),
        Int32(metallumGiLiveDebugProbeResultBytesV1),
        Int32(metallumGiLiveDebugProbeMaxSamplesV1),
        metallumGiTransportStatusOK,
        metallumGiTransportStatusInvalid,
        metallumGiTransportStatusBusy,
        metallumGiTransportStatusStale,
        metallumGiTransportStatusWrongThread,
        metallumGiTransportStatusRejected,
        Int32(metallumGiLiveDebugProbeReadbackBytesV1),
        0, 0, 0, 0
    ]
    words.withUnsafeBytes {
        destination.copyMemory(from: $0.baseAddress!,
                               byteCount: metallumGiLiveDebugProbeLayoutBytesV1)
    }
    return metallumGiTransportStatusOK
}

@_cdecl("metallum_gi_live_layout_v1")
public func metallum_gi_live_layout_v1(
    _ destination: UnsafeMutableRawPointer?, _ destinationBytes: UInt64
) -> Int32 {
    guard MemoryLayout<MetallumGiLiveHeaderV1>.size == metallumGiLiveHeaderBytesV1,
          MemoryLayout<MetallumGiLiveStatsV1>.size == metallumGiLiveStatsBytesV1,
          let destination, destinationBytes >= UInt64(metallumGiLiveLayoutBytesV1)
    else { return metallumGiTransportStatusInvalid }
    let words: [Int32] = [
        metallumGiLiveAbiVersionV1, Int32(metallumGiLiveLayoutBytesV1),
        Int32(metallumGiLiveHeaderBytesV1), Int32(metallumGiTransportCellBytesV1),
        Int32(metallumGiLiveStatsBytesV1), Int32(metallumGiLiveParamsBytesV1),
        Int32(MetallumGiTransportContextV1.edge),
        Int32(MetallumGiTransportContextV1.cellCount),
        Int32(metallumGiLiveCascadeCountV1), Int32(metallumGiLiveAtlasDepthV1),
        Int32(metallumGiLiveInFlightSlotsV1), 6, 7, 8, 9, 25,
        metallumGiTransportStatusOK, 0, metallumGiTransportStatusInvalid,
        metallumGiTransportStatusBusy, metallumGiTransportStatusStale,
        metallumGiTransportStatusWrongThread, metallumGiTransportStatusRejected,
        Int32(metallumGiLiveLifetimeOverheadBytesV1),
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0
    ]
    words.withUnsafeBytes {
        destination.copyMemory(from: $0.baseAddress!, byteCount: metallumGiLiveLayoutBytesV1)
    }
    return metallumGiTransportStatusOK
}

@_cdecl("metallum_gi_live_create_context_v1")
public func metallum_gi_live_create_context_v1(
    _ rawDevice: UnsafeMutableRawPointer?,
    _ rawQueue: UnsafeMutableRawPointer?,
    _ rawDirect: UnsafeMutableRawPointer?,
    _ worldGeneration: UInt64
) -> UnsafeMutableRawPointer? {
    autoreleasepool {
        guard let rawDevice, let rawQueue, let rawDirect,
              let device = Unmanaged<AnyObject>.fromOpaque(rawDevice)
                .takeUnretainedValue() as? MTLDevice,
              let queue = Unmanaged<AnyObject>.fromOpaque(rawQueue)
                .takeUnretainedValue() as? MTLCommandQueue,
              let direct = MetallumGiDirectSourceContextRegistryV1.resolve(rawDirect),
              let context = MetallumGiLiveContextV1(
                device: device, commandQueue: queue, direct: direct,
                worldGeneration: worldGeneration)
        else { return nil }
        return MetallumGiLiveContextRegistryV1.register(context)
    }
}

@_cdecl("metallum_gi_live_invalidate_v1")
public func metallum_gi_live_invalidate_v1(
    _ rawContext: UnsafeMutableRawPointer?,
    _ rawHeader: UnsafeRawPointer?, _ headerBytes: UInt64
) -> Int32 {
    guard let rawContext, let rawHeader,
          let context = MetallumGiLiveContextRegistryV1.resolve(rawContext)
    else { return metallumGiTransportStatusInvalid }
    return context.invalidate(rawHeader: rawHeader, headerBytes: headerBytes)
}

@_cdecl("metallum_gi_live_discard_receiver_history_v1")
public func metallum_gi_live_discard_receiver_history_v1(
    _ rawContext: UnsafeMutableRawPointer?, _ cascade: Int32, _ mask: UInt64
) -> Int32 {
    guard let rawContext,
          let context = MetallumGiLiveContextRegistryV1.resolve(rawContext)
    else { return metallumGiTransportStatusInvalid }
    return context.discardReceiverHistory(cascade: Int(cascade), mask: mask)
}

@_cdecl("metallum_gi_live_encode_cascade_v1")
public func metallum_gi_live_encode_cascade_v1(
    _ rawContext: UnsafeMutableRawPointer?,
    _ rawCommandBuffer: UnsafeMutableRawPointer?,
    _ rawFence: UnsafeMutableRawPointer?,
    _ inFlightSlot: Int32,
    _ rawHeader: UnsafeRawPointer?, _ headerBytes: UInt64,
    _ rawCells: UnsafeRawPointer?, _ cellsBytes: UInt64
) -> Int32 {
    autoreleasepool {
        guard let rawContext, let rawCommandBuffer, let rawHeader, let rawCells,
              let context = MetallumGiLiveContextRegistryV1.resolve(rawContext),
              let commandBuffer = Unmanaged<AnyObject>.fromOpaque(rawCommandBuffer)
                .takeUnretainedValue() as? MTLCommandBuffer
        else { return metallumGiTransportStatusInvalid }
        let fence: MTLFence? = rawFence.flatMap {
            Unmanaged<AnyObject>.fromOpaque($0).takeUnretainedValue() as? MTLFence
        }
        return context.encodeCascade(
            commandBuffer: commandBuffer, fence: fence,
            inFlightSlot: Int(inFlightSlot), rawHeader: rawHeader,
            headerBytes: headerBytes, rawCells: rawCells, cellsBytes: cellsBytes)
    }
}

@_cdecl("metallum_gi_live_begin_debug_probe_v1")
public func metallum_gi_live_begin_debug_probe_v1(
    _ rawContext: UnsafeMutableRawPointer?,
    _ rawRequest: UnsafeRawPointer?, _ requestBytes: UInt64
) -> Int32 {
    guard let rawContext, let rawRequest,
          let context = MetallumGiLiveContextRegistryV1.resolve(rawContext)
    else { return metallumGiTransportStatusInvalid }
    return context.beginDebugProbe(rawRequest: rawRequest, requestBytes: requestBytes)
}

@_cdecl("metallum_gi_live_poll_debug_probe_v1")
public func metallum_gi_live_poll_debug_probe_v1(
    _ rawContext: UnsafeMutableRawPointer?,
    _ destination: UnsafeMutableRawPointer?, _ destinationBytes: UInt64
) -> Int32 {
    guard let rawContext, let destination,
          let context = MetallumGiLiveContextRegistryV1.resolve(rawContext)
    else { return metallumGiTransportStatusInvalid }
    return context.pollDebugProbe(destination: destination, destinationBytes: destinationBytes)
}

@_cdecl("metallum_gi_live_bind_vertex_v1")
public func metallum_gi_live_bind_vertex_v1(
    _ rawContext: UnsafeMutableRawPointer?,
    _ rawEncoder: UnsafeMutableRawPointer?,
    _ inFlightSlot: Int32, _ carrierSafe: Int32,
    _ suppressedNear: UInt64, _ suppressedMiddle: UInt64, _ suppressedFar: UInt64
) -> Int32 {
    autoreleasepool {
        guard let rawContext, let rawEncoder,
              let context = MetallumGiLiveContextRegistryV1.resolve(rawContext),
              let encoder = Unmanaged<AnyObject>.fromOpaque(rawEncoder)
                .takeUnretainedValue() as? MTLRenderCommandEncoder
        else { return metallumGiTransportStatusInvalid }
        return context.bindVertex(
            encoder: encoder, inFlightSlot: Int(inFlightSlot), carrierSafe: carrierSafe,
            suppressed: SIMD3(suppressedNear, suppressedMiddle, suppressedFar))
    }
}

@_cdecl("metallum_gi_live_get_stats_v1")
public func metallum_gi_live_get_stats_v1(
    _ rawContext: UnsafeMutableRawPointer?,
    _ destination: UnsafeMutableRawPointer?, _ destinationBytes: UInt64
) -> Int32 {
    guard let rawContext, let destination,
          destinationBytes >= UInt64(metallumGiLiveStatsBytesV1),
          let context = MetallumGiLiveContextRegistryV1.resolve(rawContext)
    else { return metallumGiTransportStatusInvalid }
    guard context.isOwnerThread() else { return metallumGiTransportStatusWrongThread }
    guard var stats = context.stats() else { return metallumGiTransportStatusInvalid }
    destination.copyMemory(from: &stats, byteCount: metallumGiLiveStatsBytesV1)
    return metallumGiTransportStatusOK
}

@_cdecl("metallum_gi_live_release_context_v1")
public func metallum_gi_live_release_context_v1(_ rawContext: UnsafeMutableRawPointer?) {
    guard let rawContext else { return }
    _ = MetallumGiLiveContextRegistryV1.unregister(rawContext)
}
