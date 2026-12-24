import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

// MARK: - Dynamic L6 voxel-page ABI v1

private enum MetallumDynamicShadowAbiV1 {
    static let version: UInt32 = 1
    static let magic: UInt32 = 0x3153_564d // "MVS1" in little-endian memory.
    static let headerBytes = 48
    static let requestBytes = 64
    static let maxLights: UInt32 = 8
    static let pageAlignment: UInt64 = 256
    static let encoded: Int32 = 1
    static let rejected: Int32 = -10
    static let badPacket: Int32 = -2
    static let staleGeneration: Int32 = -9
    static let unavailable: Int32 = -13
}

private struct MetallumDynamicShadowRequestV1 {
    let stableId: UInt64
    let atlasOffset: UInt64
    let levelIndex: UInt32
    let edge: UInt32
    let maxSteps: UInt32
    let reserved0: UInt32
    let sourceBlockX: Int32
    let sourceBlockY: Int32
    let sourceBlockZ: Int32
    let sourceFractionX: Float
    let sourceFractionY: Float
    let sourceFractionZ: Float
    let radius: Float
}

private struct MetallumDynamicShadowLevelV1 {
    let logicalEdge: UInt32
    let subdivision: UInt32
    let brickDimension: UInt32
    let reserved0: UInt32
}

private struct MetallumDynamicShadowPipelines {
    let page: MTLComputePipelineState
}

// Uploads are sparse: the table and each ID volume may be reused by many
// commands. Keep each version read-only until its last GPU reader completes.
// All pool operations run under the owning shadow context's lock.
private final class DynamicShapeSlot: @unchecked Sendable {
    let buffer: MTLBuffer
    var readers = 0
    var validBytes: Int

    init(_ buffer: MTLBuffer) {
        self.buffer = buffer
        self.validBytes = buffer.length
    }
}

private final class DynamicShapePool {
    private let label: String
    private var slots: [DynamicShapeSlot] = []
    private(set) var current: DynamicShapeSlot

    init(label: String, fallback: MTLBuffer) {
        self.label = label
        self.current = DynamicShapeSlot(fallback)
        self.slots.reserveCapacity(MetallumVoxelAbiV1.ringSlots)
    }

    // Reserve all destinations before copying anything. A failed allocation or
    // a full ring must leave the previously published set completely intact.
    func reserve(_ device: MTLDevice, _ source: UnsafeRawPointer?, _ bytes: UInt64) -> DynamicShapeSlot? {
        guard source != nil else { return bytes == 0 ? current : nil }
        guard bytes > 0, bytes <= UInt64(device.maxBufferLength) else { return nil }
        if let idle = slots.first(where: { $0.readers == 0 && $0.buffer.length >= Int(bytes) }) {
            return idle
        }
        let replace = slots.firstIndex(where: { $0.readers == 0 })
        guard replace != nil || slots.count < MetallumVoxelAbiV1.ringSlots else { return nil }
        let previous = replace.map { slots[$0].buffer.length } ?? 0
        let capacity = max(Int(bytes), min(previous, device.maxBufferLength / 2) * 2)
        guard let buffer = device.makeBuffer(length: capacity, options: .storageModeShared) else { return nil }
        buffer.label = label
        let next = DynamicShapeSlot(buffer)
        if let replace { slots[replace] = next } else { slots.append(next) }
        return next
    }

    func publish(_ slot: DynamicShapeSlot, _ source: UnsafeRawPointer?, _ bytes: UInt64) {
        guard let source else { return }
        slot.buffer.contents().copyMemory(from: source, byteCount: Int(bytes))
        slot.validBytes = Int(bytes)
        current = slot
    }
}

private final class MetallumDynamicShadowContext: @unchecked Sendable {
    let device: MTLDevice
    let pipelines: MetallumDynamicShadowPipelines
    let atlasSuffixOffset: UInt64
    let atlasSuffixBytes: UInt64
    private let table: DynamicShapePool
    private let ids0: DynamicShapePool
    private let ids1: DynamicShapePool
    private let ids2: DynamicShapePool
    private let lock = NSLock()
    private var retired = false

    init?(
        device: MTLDevice,
        pipelines: MetallumDynamicShadowPipelines,
        atlasSuffixOffset: UInt64,
        atlasSuffixBytes: UInt64
    ) {
        self.device = device
        self.pipelines = pipelines
        self.atlasSuffixOffset = atlasSuffixOffset
        self.atlasSuffixBytes = atlasSuffixBytes
        guard let emptyTable = device.makeBuffer(length: 1024, options: .storageModeShared),
              let emptyIDs = device.makeBuffer(length: 65_536, options: .storageModeShared) else { return nil }
        emptyTable.contents().initializeMemory(as: UInt8.self, repeating: 0, count: emptyTable.length)
        emptyIDs.contents().initializeMemory(as: UInt8.self, repeating: 0, count: emptyIDs.length)
        emptyTable.label = "Metallum dynamic shadow dummy shape table"
        emptyIDs.label = "Metallum dynamic shadow dummy shape buffer"
        table = DynamicShapePool(label: "Metallum dynamic shadow shape table", fallback: emptyTable)
        ids0 = DynamicShapePool(label: "Metallum dynamic shadow shapeProxyIds L0", fallback: emptyIDs)
        ids1 = DynamicShapePool(label: "Metallum dynamic shadow shapeProxyIds L1", fallback: emptyIDs)
        ids2 = DynamicShapePool(label: "Metallum dynamic shadow shapeProxyIds L2", fallback: emptyIDs)
    }

    func retire() {
        lock.lock()
        retired = true
        lock.unlock()
    }

    func bindShapes(
        _ encoder: MTLComputeCommandEncoder, _ command: MTLCommandBuffer, _ voxel: MetallumVoxelContext
    ) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        let t = table.current, a = ids0.current, b = ids1.current, c = ids2.current
        guard !retired, a.validBytes >= voxel.levels[0].opticalBytes * 2,
              voxel.levels.count < 2 || b.validBytes >= voxel.levels[1].opticalBytes * 2,
              voxel.levels.count < 3 || c.validBytes >= voxel.levels[2].opticalBytes * 2 else { return false }
        t.readers += 1
        a.readers += 1
        b.readers += 1
        c.readers += 1
        command.addCompletedHandler { [lock] _ in
            lock.lock()
            t.readers -= 1
            a.readers -= 1
            b.readers -= 1
            c.readers -= 1
            lock.unlock()
        }
        encoder.setBuffer(a.buffer, offset: 0, index: 15)
        encoder.setBuffer(b.buffer, offset: 0, index: 16)
        encoder.setBuffer(c.buffer, offset: 0, index: 17)
        encoder.setBuffer(t.buffer, offset: 0, index: 18)
        return true
    }

    // The shader uses byte offsets from the header and box ranges from the
    // entries. Check the actual upload, never the larger reusable allocation.
    private func validTable(_ pointer: UnsafeRawPointer?, _ size: UInt64) -> Bool {
        guard let pointer else { return size == 0 }
        guard size >= 24, size <= UInt64(device.maxBufferLength) else { return false }
        let reader = MetallumFrameGraphPacketReader(
            bytes: UnsafeRawBufferPointer(start: pointer, count: Int(size))
        )
        guard let proxies = reader.uint32(at: 0), proxies > 0, proxies <= UInt32(UInt16.max) + 1,
              let boxes = reader.uint32(at: 4),
              let tableBytes = reader.uint32(at: 8), tableBytes == proxies * 8,
              let boxBytes = reader.uint32(at: 12), UInt64(boxBytes) == UInt64(boxes) * 32,
              16 + UInt64(tableBytes) + UInt64(boxBytes) <= size else { return false }
        for index in 0..<Int(proxies) {
            let offset = 16 + index * 8
            guard let first = reader.uint32(at: offset), first <= boxes,
                  let count = reader.uint32(at: offset + 4), count <= boxes - first else { return false }
        }
        return true
    }

    func updateShapes(
        tablePointer: UnsafeRawPointer?,
        tableBytes: UInt64,
        level0Pointer: UnsafeRawPointer?,
        level0Bytes: UInt64,
        level1Pointer: UnsafeRawPointer?,
        level1Bytes: UInt64,
        level2Pointer: UnsafeRawPointer?,
        level2Bytes: UInt64
    ) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        guard !retired, validTable(tablePointer, tableBytes),
              let t = table.reserve(device, tablePointer, tableBytes),
              let a = ids0.reserve(device, level0Pointer, level0Bytes),
              let b = ids1.reserve(device, level1Pointer, level1Bytes),
              let c = ids2.reserve(device, level2Pointer, level2Bytes) else { return false }
        table.publish(t, tablePointer, tableBytes)
        ids0.publish(a, level0Pointer, level0Bytes)
        ids1.publish(b, level1Pointer, level1Bytes)
        ids2.publish(c, level2Pointer, level2Bytes)
        return true
    }
}

private func buildDynamicShadowPipelines(device: MTLDevice) -> MetallumDynamicShadowPipelines? {
    do {
        let library: MTLLibrary
        if let precompiled = loadPrecompiledBuiltinShaderLibrary(device: device),
           MetallumBuiltinShaderSet.dynamicVoxelShadow.requiredFunctionNames.allSatisfy({
               precompiled.makeFunction(name: $0) != nil
           }) {
            library = precompiled
        } else {
            let sourceURL: URL
            if let override = ProcessInfo.processInfo.environment["METALLUM_DYNAMIC_SHADOW_SHADER_SOURCE"],
               !override.isEmpty {
                sourceURL = URL(fileURLWithPath: override)
            } else {
                guard let assetDirectory = nativeAssetDirectory() else { return nil }
                sourceURL = assetDirectory
                    .appendingPathComponent("shaders", isDirectory: true)
                    .appendingPathComponent(MetallumBuiltinShaderSet.dynamicVoxelShadow.sourceFileName)
            }
            library = try device.makeLibrary(source: String(contentsOf: sourceURL, encoding: .utf8), options: nil)
        }
        guard let function = library.makeFunction(name: "metallum_dynamic_voxel_shadow_v1") else {
            return nil
        }
        let pipeline = try device.makeComputePipelineState(function: function)
        guard pipeline.threadExecutionWidth > 0, pipeline.maxTotalThreadsPerThreadgroup >= 32 else {
            return nil
        }
        recordBuiltinPipelineCreation(device: device, count: 1, succeeded: true)
        return MetallumDynamicShadowPipelines(page: pipeline)
    } catch {
        NSLog("[metallum] Dynamic voxel-shadow pipeline unavailable: %@", String(describing: error))
        return nil
    }
}

private func parseDynamicShadowPacketV1(
    _ pointer: UnsafeRawPointer?,
    byteSize: UInt64,
    voxel: MetallumVoxelContext,
    atlas: MTLBuffer,
    atlasSuffixOffset: UInt64,
    atlasSuffixBytes: UInt64
) -> (Int32, [MetallumDynamicShadowRequestV1]?) {
    guard let pointer, byteSize >= UInt64(MetallumDynamicShadowAbiV1.headerBytes),
          byteSize <= UInt64(Int.max) else {
        return (MetallumDynamicShadowAbiV1.badPacket, nil)
    }
    let reader = MetallumFrameGraphPacketReader(
        bytes: UnsafeRawBufferPointer(start: pointer, count: Int(byteSize))
    )
    guard let magic = reader.uint32(at: 0), let version = reader.uint32(at: 4),
          let declaredBytes = reader.uint32(at: 8), let count = reader.uint32(at: 12),
          let lightingGeneration = reader.uint64(at: 16), let clipmapGeneration = reader.uint64(at: 24),
          let worldGeneration = reader.uint64(at: 32), let frameId = reader.uint64(at: 40),
          magic == MetallumDynamicShadowAbiV1.magic, version == MetallumDynamicShadowAbiV1.version,
          count > 0, count <= MetallumDynamicShadowAbiV1.maxLights,
          UInt64(declaredBytes) == byteSize,
          byteSize == UInt64(MetallumDynamicShadowAbiV1.headerBytes)
              + UInt64(count) * UInt64(MetallumDynamicShadowAbiV1.requestBytes) else {
        return (MetallumDynamicShadowAbiV1.badPacket, nil)
    }
    guard lightingGeneration == voxel.lightingGeneration,
          clipmapGeneration == voxel.clipmapGeneration,
          worldGeneration == voxel.worldGeneration, frameId > 0 else {
        return (MetallumDynamicShadowAbiV1.staleGeneration, nil)
    }
    let (atlasSuffixEnd, atlasSuffixOverflow) = atlasSuffixOffset.addingReportingOverflow(
        atlasSuffixBytes
    )
    guard !atlasSuffixOverflow,
          atlasSuffixOffset > 0,
          atlasSuffixOffset.isMultiple(of: MetallumDynamicShadowAbiV1.pageAlignment),
          atlasSuffixBytes > 0,
          atlasSuffixBytes.isMultiple(of: MetallumDynamicShadowAbiV1.pageAlignment),
          atlasSuffixEnd == UInt64(atlas.length) else {
        return (MetallumDynamicShadowAbiV1.badPacket, nil)
    }
    var requests: [MetallumDynamicShadowRequestV1] = []
    requests.reserveCapacity(Int(count))
    for index in 0..<Int(count) {
        let offset = MetallumDynamicShadowAbiV1.headerBytes + index * MetallumDynamicShadowAbiV1.requestBytes
        guard let stableId = reader.uint64(at: offset), stableId != 0,
              let atlasOffset = reader.uint64(at: offset + 8),
              let levelIndex = reader.uint32(at: offset + 16),
              let edge = reader.uint32(at: offset + 20),
              let maxSteps = reader.uint32(at: offset + 24),
              let reserved0 = reader.uint32(at: offset + 28), reserved0 == 0,
              let sourceBlockX = reader.int32(at: offset + 32),
              let sourceBlockY = reader.int32(at: offset + 36),
              let sourceBlockZ = reader.int32(at: offset + 40),
              let sourceFractionX = reader.float32(at: offset + 44),
              let sourceFractionY = reader.float32(at: offset + 48),
              let sourceFractionZ = reader.float32(at: offset + 52),
              let radius = reader.float32(at: offset + 56),
              edge == 16 || edge == 32, maxSteps == 32 || maxSteps == 96,
              levelIndex < UInt32(voxel.levels.count),
              sourceFractionX.isFinite, sourceFractionY.isFinite, sourceFractionZ.isFinite,
              sourceFractionX >= 0, sourceFractionX < 1,
              sourceFractionY >= 0, sourceFractionY < 1,
              sourceFractionZ >= 0, sourceFractionZ < 1,
              radius.isFinite, radius > 0,
              atlasOffset.isMultiple(of: MetallumDynamicShadowAbiV1.pageAlignment) else {
            return (MetallumDynamicShadowAbiV1.badPacket, nil)
        }
        let pageBytes = UInt64(edge) * UInt64(edge) * 6 * 4 * 8
        let (pageEnd, pageOverflow) = atlasOffset.addingReportingOverflow(pageBytes)
        guard !pageOverflow,
              atlasOffset >= atlasSuffixOffset,
              pageEnd <= atlasSuffixEnd else {
            return (MetallumDynamicShadowAbiV1.badPacket, nil)
        }
        for previous in requests {
            let previousBytes = UInt64(previous.edge) * UInt64(previous.edge) * 6 * 4 * 8
            let previousEnd = previous.atlasOffset + previousBytes
            guard previous.stableId != stableId,
                  pageEnd <= previous.atlasOffset || previousEnd <= atlasOffset else {
                return (MetallumDynamicShadowAbiV1.badPacket, nil)
            }
        }
        requests.append(MetallumDynamicShadowRequestV1(
            stableId: stableId, atlasOffset: atlasOffset, levelIndex: levelIndex,
            edge: edge, maxSteps: maxSteps, reserved0: reserved0,
            sourceBlockX: sourceBlockX, sourceBlockY: sourceBlockY, sourceBlockZ: sourceBlockZ,
            sourceFractionX: sourceFractionX, sourceFractionY: sourceFractionY,
            sourceFractionZ: sourceFractionZ, radius: radius
        ))
    }
    return (MetallumDynamicShadowAbiV1.encoded, requests)
}

@_cdecl("metallum_dynamic_shadow_abi_version_v1")
public func metallum_dynamic_shadow_abi_version_v1() -> UInt32 {
    MetallumDynamicShadowAbiV1.version
}

/** Layout words: version, header bytes, request bytes, max lights, page alignment, magic. */
@_cdecl("metallum_dynamic_shadow_layout_v1")
public func metallum_dynamic_shadow_layout_v1(
    _ output: UnsafeMutableRawPointer?,
    _ byteSize: UInt64
) -> Int32 {
    guard let output, byteSize == 32 else { return -1 }
    output.initializeMemory(as: UInt8.self, repeating: 0, count: 32)
    let values: [UInt32] = [
        MetallumDynamicShadowAbiV1.version,
        UInt32(MetallumDynamicShadowAbiV1.headerBytes),
        UInt32(MetallumDynamicShadowAbiV1.requestBytes),
        MetallumDynamicShadowAbiV1.maxLights,
        UInt32(MetallumDynamicShadowAbiV1.pageAlignment),
        MetallumDynamicShadowAbiV1.magic,
        0, 0
    ]
    for (index, value) in values.enumerated() {
        writeVoxelValue(value, to: output, offset: index * 4)
    }
    return 1
}

@_cdecl("metallum_dynamic_shadow_create_context_v1")
public func metallum_dynamic_shadow_create_context_v1(
    _ device: MTLDevice?,
    _ atlasSuffixOffset: UInt64,
    _ atlasSuffixBytes: UInt64
) -> UnsafeMutableRawPointer? {
    autoreleasepool {
        let (atlasEnd, overflow) = atlasSuffixOffset.addingReportingOverflow(atlasSuffixBytes)
        guard let device,
              !overflow, atlasEnd > atlasSuffixOffset,
              atlasSuffixOffset > 0,
              atlasSuffixOffset.isMultiple(of: MetallumDynamicShadowAbiV1.pageAlignment),
              atlasSuffixBytes.isMultiple(of: MetallumDynamicShadowAbiV1.pageAlignment),
              let pipelines = buildDynamicShadowPipelines(device: device) else {
            return nil
        }
        guard let context = MetallumDynamicShadowContext(
            device: device,
            pipelines: pipelines,
            atlasSuffixOffset: atlasSuffixOffset,
            atlasSuffixBytes: atlasSuffixBytes
        ) else { return nil }
        return Unmanaged.passRetained(context).toOpaque()
    }
}

@_cdecl("metallum_dynamic_shadow_release_context_v1")
public func metallum_dynamic_shadow_release_context_v1(_ pointer: UnsafeMutableRawPointer?) {
    guard let pointer else { return }
    let context = Unmanaged<MetallumDynamicShadowContext>.fromOpaque(pointer).takeUnretainedValue()
    context.retire()
    Unmanaged<MetallumDynamicShadowContext>.fromOpaque(pointer).release()
}

@_cdecl("metallum_dynamic_shadow_encode_v1")
public func metallum_dynamic_shadow_encode_v1(
    _ dynamicPointer: UnsafeMutableRawPointer?,
    _ voxelPointer: UnsafeMutableRawPointer?,
    _ commandBuffer: MTLCommandBuffer?,
    _ atlas: MTLBuffer?,
    _ globalFence: MTLFence?,
    _ packet: UnsafeRawPointer?,
    _ byteSize: UInt64
) -> Int32 {
    autoreleasepool {
        guard let dynamicPointer, let voxelPointer, let commandBuffer, let atlas, let globalFence else {
            return -1
        }
        let dynamic = Unmanaged<MetallumDynamicShadowContext>.fromOpaque(dynamicPointer)
            .takeUnretainedValue()
        let voxel = Unmanaged<MetallumVoxelContext>.fromOpaque(voxelPointer).takeUnretainedValue()
        guard objectAddress(commandBuffer.device) == objectAddress(dynamic.device),
              objectAddress(commandBuffer.device) == objectAddress(voxel.device),
              objectAddress(atlas.device) == objectAddress(dynamic.device),
              commandBuffer.status == .notEnqueued else {
            return MetallumDynamicShadowAbiV1.rejected
        }
        let (parseStatus, parsedRequests) = parseDynamicShadowPacketV1(
            packet,
            byteSize: byteSize,
            voxel: voxel,
            atlas: atlas,
            atlasSuffixOffset: dynamic.atlasSuffixOffset,
            atlasSuffixBytes: dynamic.atlasSuffixBytes
        )
        guard parseStatus == MetallumDynamicShadowAbiV1.encoded, let requests = parsedRequests else {
            return parseStatus
        }
        guard !voxel.levels.isEmpty, voxel.levels.count <= 3 else {
            return MetallumDynamicShadowAbiV1.rejected
        }
        guard MemoryLayout<MetallumDynamicShadowRequestV1>.stride
                == MetallumDynamicShadowAbiV1.requestBytes,
              MemoryLayout<MetallumDynamicShadowLevelV1>.stride == 16 else {
            return MetallumDynamicShadowAbiV1.unavailable
        }
        let pass = MTLComputePassDescriptor()
        attachGpuTiming(pass, commandBuffer: commandBuffer, stage: .dynamicLocalShadow)
        guard let encoder = trackedMakeComputeCommandEncoder(commandBuffer, descriptor: pass) else {
            return MetallumDynamicShadowAbiV1.unavailable
        }
        encoder.label = "Metallum L6 dynamic voxel shadow v1"
        encoder.waitForFence(globalFence)
        let pipeline = dynamic.pipelines.page
        let threads = min(max(32, pipeline.threadExecutionWidth), pipeline.maxTotalThreadsPerThreadgroup)
        let lastLevel = voxel.levels.count - 1
        let boundLevels = (0..<3).map { voxel.levels[min($0, lastLevel)] }
        let levelBytes = boundLevels.map {
            MetallumDynamicShadowLevelV1(
                logicalEdge: $0.layout.logicalEdge,
                subdivision: $0.layout.subdivision,
                brickDimension: $0.brickDimension,
                reserved0: 0
            )
        }
        let maxRayCount = requests.map { Int($0.edge) * Int($0.edge) * 6 }.max() ?? 0
        encoder.setComputePipelineState(pipeline)
        encoder.setBuffer(boundLevels[0].occupancy, offset: 0, index: 0)
        encoder.setBuffer(boundLevels[1].occupancy, offset: 0, index: 1)
        encoder.setBuffer(boundLevels[2].occupancy, offset: 0, index: 2)
        encoder.setBuffer(boundLevels[0].optical, offset: 0, index: 3)
        encoder.setBuffer(boundLevels[1].optical, offset: 0, index: 4)
        encoder.setBuffer(boundLevels[2].optical, offset: 0, index: 5)
        encoder.setBuffer(boundLevels[0].chromatic, offset: 0, index: 6)
        encoder.setBuffer(boundLevels[1].chromatic, offset: 0, index: 7)
        encoder.setBuffer(boundLevels[2].chromatic, offset: 0, index: 8)
        encoder.setBuffer(boundLevels[0].metadata, offset: 0, index: 9)
        encoder.setBuffer(boundLevels[1].metadata, offset: 0, index: 10)
        encoder.setBuffer(boundLevels[2].metadata, offset: 0, index: 11)
        encoder.setBuffer(atlas, offset: 0, index: 12)
        requests.withUnsafeBytes { bytes in
            encoder.setBytes(bytes.baseAddress!, length: bytes.count, index: 13)
        }
        levelBytes.withUnsafeBytes { bytes in
            encoder.setBytes(bytes.baseAddress!, length: bytes.count, index: 14)
        }
        guard dynamic.bindShapes(encoder, commandBuffer, voxel) else {
            trackedEndEncoding(encoder)
            return MetallumDynamicShadowAbiV1.rejected
        }
        encoder.dispatchThreads(
            MTLSize(width: maxRayCount, height: requests.count, depth: 1),
            threadsPerThreadgroup: MTLSize(width: threads, height: 1, depth: 1)
        )
        // The L6 atlas is deliberately untracked. Publish native compute writes to the
        // renderer-wide fence so Java blits and the following fragment pass cannot race them.
        encoder.updateFence(globalFence)
        trackedEndEncoding(encoder)
        return MetallumDynamicShadowAbiV1.encoded
    }
}

@_cdecl("metallum_dynamic_shadow_upload_shapes_v1")
public func metallum_dynamic_shadow_upload_shapes_v1(
    _ pointer: UnsafeMutableRawPointer?,
    _ tablePointer: UnsafeRawPointer?,
    _ tableBytes: UInt64,
    _ level0Pointer: UnsafeRawPointer?,
    _ level0Bytes: UInt64,
    _ level1Pointer: UnsafeRawPointer?,
    _ level1Bytes: UInt64,
    _ level2Pointer: UnsafeRawPointer?,
    _ level2Bytes: UInt64
) -> Int32 {
    guard let pointer else { return -1 }
    let context = Unmanaged<MetallumDynamicShadowContext>.fromOpaque(pointer).takeUnretainedValue()
    return context.updateShapes(
        tablePointer: tablePointer,
        tableBytes: tableBytes,
        level0Pointer: level0Pointer,
        level0Bytes: level0Bytes,
        level1Pointer: level1Pointer,
        level1Bytes: level1Bytes,
        level2Pointer: level2Pointer,
        level2Bytes: level2Bytes
    ) ? 1 : 0
}
