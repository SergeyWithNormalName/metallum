import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

@_cdecl("metallum_MTLDevice_maxMemoryAllocationSize")
public func metallum_MTLDevice_maxMemoryAllocationSize(_ device: MTLDevice) -> UInt64 {
    min(UInt64(device.maxBufferLength), device.recommendedMaxWorkingSetSize)
}

@_cdecl("metallum_MTLDevice_supports32BitFloatFiltering")
public func metallum_MTLDevice_supports32BitFloatFiltering(_ device: MTLDevice) -> Int32 {
    device.supports32BitFloatFiltering ? 1 : 0
}

@_cdecl("metallum_MTLFXSpatialScaler_supportsDevice")
public func metallum_MTLFXSpatialScaler_supportsDevice(_ device: MTLDevice) -> Int32 {
    MTLFXSpatialScalerDescriptor.supportsDevice(device) ? 1 : 0
}

@_cdecl("metallum_MTLDevice_makeCommandQueue")
public func metallum_MTLDevice_makeCommandQueue(
    _ device: MTLDevice,
    _ layer: CAMetalLayer
) -> UnsafeMutableRawPointer? {
    return autoreleasepool {
        guard layer.device === device, let queue = device.makeCommandQueue() else {
            return nil
        }
        if #available(macOS 26.0, *),
           let residencySet = layer.residencySet as MTLResidencySet? {
            queue.addResidencySet(residencySet)
        }
        return retainedPointer(queue)
    }
}

@_cdecl("metallum_MTLCommandQueue_makeCommandBuffer")
public func metallum_MTLCommandQueue_makeCommandBuffer(
    _ queue: MTLCommandQueue,
    _ labelPtr: UnsafePointer<CChar>?
) -> UnsafeMutableRawPointer? {
    return autoreleasepool {
        guard let commandBuffer = queue.makeCommandBuffer() else {
            return nil
        }
        if NativeState.debugLabelsEnabled {
            commandBuffer.label = stringFromOptionalCString(labelPtr)
        }
        MetallumGpuTimingCoordinator.shared.register(commandBuffer)
        return retainedPointer(commandBuffer)
    }
}

@_cdecl("metallum_MTLCommandBuffer_commit")
public func metallum_MTLCommandBuffer_commit(_ commandBuffer: MTLCommandBuffer) {
    addGpuTimingCompletionHandler(to: commandBuffer)
    commandBuffer.commit()
}

@_cdecl("metallum_create_semaphore")
public func metallum_create_semaphore() -> UnsafeMutableRawPointer? {
    retainedPointer(DispatchSemaphore(value: 0))
}

@_cdecl("metallum_MTLCommandBuffer_commitWithSignal")
public func metallum_MTLCommandBuffer_commitWithSignal(_ commandBuffer: MTLCommandBuffer, _ semaphore: DispatchSemaphore) {
    while semaphore.wait(timeout: .now()) == .success {}
    addGpuTimingCompletionHandler(to: commandBuffer, signal: semaphore)
    commandBuffer.commit()
}

@_cdecl("metallum_semaphore_wait")
public func metallum_semaphore_wait(_ semaphore: DispatchSemaphore, _ timeoutMs: UInt64) -> Int32 {
    let timingStats = NativeState.gpuTimingStats
    let waitToken = timingStats?.beginWait()
    let waitStart = DispatchTime.now().uptimeNanoseconds
    let result: DispatchTimeoutResult
    if timeoutMs >= UInt64(Int.max) {
        result = semaphore.wait(timeout: .distantFuture)
    } else {
        result = semaphore.wait(timeout: .now() + .milliseconds(Int(timeoutMs)))
    }
    let waitEnd = DispatchTime.now().uptimeNanoseconds
    metallumRecordRenderWait(waitStart, waitEnd)
    if let waitToken {
        timingStats?.recordWait(
            .frameSemaphore,
            nanoseconds: waitEnd >= waitStart ? waitEnd - waitStart : 0,
            token: waitToken
        )
    }
    guard result == .success else {
        return 1
    }
    semaphore.signal()
    return 0
}

@_cdecl("metallum_MTLCommandBuffer_isCompleted")
public func metallum_MTLCommandBuffer_isCompleted(_ commandBuffer: MTLCommandBuffer) -> Int32 {
    commandBuffer.status == .completed || commandBuffer.status == .error ? 1 : 0
}

@_cdecl("metallum_MTLCommandBuffer_waitUntilCompleted")
public func metallum_MTLCommandBuffer_waitUntilCompleted(_ commandBuffer: MTLCommandBuffer, _ timeoutMs: UInt64) -> Int32 {
    if commandBuffer.status == .completed || commandBuffer.status == .error {
        return 0
    }
    if timeoutMs == 0 {
        return 1
    }
    let timingStats = NativeState.gpuTimingStats
    let waitToken = timingStats?.beginWait()
    let waitStart = DispatchTime.now().uptimeNanoseconds
    // Metal completion handlers can only be installed before commit. This
    // explicit wait API also accepts already submitted command buffers.
    while metallum_MTLCommandBuffer_isCompleted(commandBuffer) == 0 {
        let elapsedMs = (DispatchTime.now().uptimeNanoseconds - waitStart) / 1_000_000
        if elapsedMs >= timeoutMs { break }
        Thread.sleep(forTimeInterval: 0.001)
    }
    let waitEnd = DispatchTime.now().uptimeNanoseconds
    metallumRecordRenderWait(waitStart, waitEnd)
    if let waitToken {
        timingStats?.recordWait(
            .commandBufferCompletion,
            nanoseconds: waitEnd >= waitStart ? waitEnd - waitStart : 0,
            token: waitToken
        )
    }
    return commandBuffer.status == .completed || commandBuffer.status == .error ? 0 : 1
}

@_cdecl("metallum_MTLCommandBuffer_pushDebugGroup")
public func metallum_MTLCommandBuffer_pushDebugGroup(
    _ commandBuffer: MTLCommandBuffer,
    _ labelPtr: UnsafePointer<CChar>?
) {
    autoreleasepool {
        commandBuffer.pushDebugGroup(stringFromOptionalCString(labelPtr) ?? "")
    }
}

@_cdecl("metallum_MTLCommandBuffer_popDebugGroup")
public func metallum_MTLCommandBuffer_popDebugGroup(_ commandBuffer: MTLCommandBuffer) {
    commandBuffer.popDebugGroup()
}

private enum MetallumSodiumLightPatchAbiV1 {
    static let recordBytes: UInt64 = 32
    static let maxRecords: UInt64 = 4_096

    static let encoded: Int32 = 1
    static let empty: Int32 = 0
    static let errorNullArgument: Int32 = -1
    static let errorPacket: Int32 = -2
    static let errorHandle: Int32 = -3
    static let errorObjectType: Int32 = -4
    static let errorDevice: Int32 = -5
    static let errorRange: Int32 = -6
    static let errorOverlap: Int32 = -7
    static let errorPipeline: Int32 = -8
    static let errorEncoder: Int32 = -9
}

private struct MetallumSodiumLightPatchRange {
    let start: UInt64
    let end: UInt64
}

private struct MetallumPreparedSodiumLightPatch {
    let geometry: MTLBuffer
    let sidecar: MTLBuffer
    let vertexOffset: UInt32
    let vertexCount: UInt32
}

@inline(__always)
private func sodiumLightPatchUInt64(_ packet: UnsafeRawPointer, _ offset: Int) -> UInt64 {
    UInt64(littleEndian: packet.loadUnaligned(fromByteOffset: offset, as: UInt64.self))
}

private func sodiumLightPatchRangesOverlap(
    _ rangesByBuffer: [UInt: [MetallumSodiumLightPatchRange]]
) -> Bool {
    for ranges in rangesByBuffer.values where ranges.count > 1 {
        let sorted = ranges.sorted {
            $0.start == $1.start ? $0.end < $1.end : $0.start < $1.start
        }
        for index in 1..<sorted.count where sorted[index].start < sorted[index - 1].end {
            return true
        }
    }
    return false
}

@_cdecl("metallum_MTLCommandBuffer_encodeSodiumLightLegacyPatchBatch_v1")
public func metallum_MTLCommandBuffer_encodeSodiumLightLegacyPatchBatch_v1(
    _ commandBuffer: MTLCommandBuffer?,
    _ globalFence: MTLFence?,
    _ packetPointer: UnsafeRawPointer?,
    _ packetCapacityBytes: UInt64,
    _ commandCount: UInt64
) -> Int32 {
    if commandCount == 0 {
        return MetallumSodiumLightPatchAbiV1.empty
    }
    guard let commandBuffer, let globalFence, let packet = packetPointer else {
        return MetallumSodiumLightPatchAbiV1.errorNullArgument
    }
    let (expectedBytes, byteCountOverflow) = commandCount.multipliedReportingOverflow(
        by: MetallumSodiumLightPatchAbiV1.recordBytes
    )
    guard !byteCountOverflow,
          commandCount <= MetallumSodiumLightPatchAbiV1.maxRecords,
          expectedBytes <= packetCapacityBytes,
          expectedBytes <= UInt64(Int.max) else {
        return MetallumSodiumLightPatchAbiV1.errorPacket
    }

    let deviceAddress = objectAddress(commandBuffer.device)
    guard objectAddress(globalFence.device) == deviceAddress else {
        return MetallumSodiumLightPatchAbiV1.errorDevice
    }

    // Validate and retain Swift references for every record before creating an
    // encoder. Every error status therefore leaves both buffers untouched.
    var prepared: [MetallumPreparedSodiumLightPatch] = []
    prepared.reserveCapacity(Int(commandCount))
    var geometryRanges: [UInt: [MetallumSodiumLightPatchRange]] = [:]
    var sidecarRanges: [UInt: [MetallumSodiumLightPatchRange]] = [:]
    var geometryAddresses = Set<UInt>()
    var sidecarAddresses = Set<UInt>()

    for commandIndex in 0..<Int(commandCount) {
        let record = commandIndex * Int(MetallumSodiumLightPatchAbiV1.recordBytes)
        let geometryAddress = sodiumLightPatchUInt64(packet, record)
        let sidecarAddress = sodiumLightPatchUInt64(packet, record + 8)
        let vertexOffset = sodiumLightPatchUInt64(packet, record + 16)
        let vertexCount = sodiumLightPatchUInt64(packet, record + 24)

        guard geometryAddress != 0, sidecarAddress != 0,
              let geometryPointer = UnsafeMutableRawPointer(bitPattern: UInt(geometryAddress)),
              let sidecarPointer = UnsafeMutableRawPointer(bitPattern: UInt(sidecarAddress)),
              let geometry = MetallumBufferHandleRegistry.shared.resolveForEncoding(geometryPointer),
              let sidecar = MetallumBufferHandleRegistry.shared.resolveForEncoding(sidecarPointer) else {
            return MetallumSodiumLightPatchAbiV1.errorHandle
        }
        guard objectAddress(geometry.device) == deviceAddress,
              objectAddress(sidecar.device) == deviceAddress else {
            return MetallumSodiumLightPatchAbiV1.errorDevice
        }

        let (vertexEnd, vertexOverflow) = vertexOffset.addingReportingOverflow(vertexCount)
        let (geometryByteEnd, geometryOverflow) = vertexEnd.multipliedReportingOverflow(by: 20)
        let (sidecarByteEnd, sidecarOverflow) = vertexEnd.multipliedReportingOverflow(by: 2)
        guard vertexCount > 0,
              !vertexOverflow, !geometryOverflow, !sidecarOverflow,
              vertexEnd <= UInt64(UInt32.max),
              geometryByteEnd <= UInt64(geometry.length),
              sidecarByteEnd <= UInt64(sidecar.length) else {
            return MetallumSodiumLightPatchAbiV1.errorRange
        }

        let geometryKey = objectAddress(geometry)
        let sidecarKey = objectAddress(sidecar)
        geometryAddresses.insert(geometryKey)
        sidecarAddresses.insert(sidecarKey)
        let range = MetallumSodiumLightPatchRange(start: vertexOffset, end: vertexEnd)
        geometryRanges[geometryKey, default: []].append(range)
        sidecarRanges[sidecarKey, default: []].append(range)
        prepared.append(
            MetallumPreparedSodiumLightPatch(
                geometry: geometry,
                sidecar: sidecar,
                vertexOffset: UInt32(vertexOffset),
                vertexCount: UInt32(vertexCount)
            )
        )
    }

    guard geometryAddresses.isDisjoint(with: sidecarAddresses),
          !sodiumLightPatchRangesOverlap(geometryRanges),
          !sodiumLightPatchRangesOverlap(sidecarRanges) else {
        return MetallumSodiumLightPatchAbiV1.errorOverlap
    }
    guard let pipeline = ensureSodiumLightPatchPipeline(device: commandBuffer.device),
          pipeline.threadExecutionWidth > 0,
          pipeline.maxTotalThreadsPerThreadgroup > 0 else {
        return MetallumSodiumLightPatchAbiV1.errorPipeline
    }

    let pass = MTLComputePassDescriptor()
    guard let encoder = trackedMakeComputeCommandEncoder(commandBuffer, descriptor: pass) else {
        return MetallumSodiumLightPatchAbiV1.errorEncoder
    }
    encoder.label = "Metallum Sodium legacy-light patch batch"
    encoder.waitForFence(globalFence)
    encoder.setComputePipelineState(pipeline)
    let threadgroupWidth = min(
        pipeline.threadExecutionWidth,
        pipeline.maxTotalThreadsPerThreadgroup
    )
    for command in prepared {
        encoder.setBuffer(command.geometry, offset: 0, index: 0)
        encoder.setBuffer(command.sidecar, offset: 0, index: 1)
        var range = SIMD2<UInt32>(command.vertexOffset, command.vertexCount)
        withUnsafeBytes(of: &range) { bytes in
            encoder.setBytes(bytes.baseAddress!, length: bytes.count, index: 2)
        }
        encoder.dispatchThreads(
            MTLSize(width: Int(command.vertexCount), height: 1, depth: 1),
            threadsPerThreadgroup: MTLSize(width: threadgroupWidth, height: 1, depth: 1)
        )
    }
    encoder.updateFence(globalFence)
    trackedEndEncoding(encoder)
    return MetallumSodiumLightPatchAbiV1.encoded
}

@_cdecl("metallum_MTLCommandBuffer_makeBlitCommandEncoder")
public func metallum_MTLCommandBuffer_makeBlitCommandEncoder(
    _ commandBuffer: MTLCommandBuffer
) -> UnsafeMutableRawPointer? {
    return autoreleasepool {
        retainedPointer(trackedMakeBlitCommandEncoder(commandBuffer))
    }
}

@_cdecl("metallum_MTLCommandBuffer_makeTimedBlitCommandEncoder_v1")
public func metallum_MTLCommandBuffer_makeTimedBlitCommandEncoder_v1(
    _ commandBuffer: MTLCommandBuffer,
    _ gpuTimingStageId: Int32
) -> UnsafeMutableRawPointer? {
    guard let stage = MetallumGpuTimingStage.fromJavaId(gpuTimingStageId) else { return nil }
    return autoreleasepool {
        let pass = MTLBlitPassDescriptor()
        attachGpuTiming(pass, commandBuffer: commandBuffer, stage: stage)
        return retainedPointer(trackedMakeBlitCommandEncoder(commandBuffer, descriptor: pass))
    }
}

@_cdecl("metallum_MTLCommandEncoder_endEncoding")
public func metallum_MTLCommandEncoder_endEncoding(_ encoder: MTLCommandEncoder) {
    trackedEndEncoding(encoder)
}

@_cdecl("metallum_MTLBlitCommandEncoder_copyFromBufferToBuffer")
public func metallum_MTLBlitCommandEncoder_copyFromBufferToBuffer(
    _ blit: MTLBlitCommandEncoder,
    _ sourceBuffer: MTLBuffer,
    _ sourceOffset: UInt64,
    _ destinationBuffer: MTLBuffer,
    _ destinationOffset: UInt64,
    _ length: UInt64
) {
    // Metal rejects empty copies, which have no buffer dependencies.
    guard length > 0 else { return }
    trackWorkloadCopy(
        blit,
        source: sourceBuffer,
        destination: destinationBuffer,
        bytes: length
    )
    blit.copy(from: sourceBuffer, sourceOffset: Int(sourceOffset), to: destinationBuffer, destinationOffset: Int(destinationOffset), size: Int(length))
}

@_cdecl("metallum_MTLBlitCommandEncoder_copyFromBufferToTexture")
public func metallum_MTLBlitCommandEncoder_copyFromBufferToTexture(
    _ blit: MTLBlitCommandEncoder,
    _ sourceBuffer: MTLBuffer,
    _ sourceOffset: UInt64,
    _ texture: MTLTexture,
    _ mipLevel: UInt64,
    _ slice: UInt64,
    _ x: UInt64,
    _ y: UInt64,
    _ width: UInt64,
    _ height: UInt64,
    _ bytesPerRow: UInt64,
    _ bytesPerImage: UInt64
) {
    trackWorkloadCopy(
        blit,
        source: sourceBuffer,
        destination: texture,
        bytes: bytesPerImage
    )
    blit.copy(
        from: sourceBuffer,
        sourceOffset: Int(sourceOffset),
        sourceBytesPerRow: Int(bytesPerRow),
        sourceBytesPerImage: Int(bytesPerImage),
        sourceSize: MTLSize(width: Int(width), height: Int(height), depth: 1),
        to: texture,
        destinationSlice: Int(slice),
        destinationLevel: Int(mipLevel),
        destinationOrigin: MTLOrigin(x: Int(x), y: Int(y), z: 0)
    )
}

@_cdecl("metallum_MTLBlitCommandEncoder_copyFromTextureToTexture")
public func metallum_MTLBlitCommandEncoder_copyFromTextureToTexture(
    _ blit: MTLBlitCommandEncoder,
    _ sourceTexture: MTLTexture,
    _ destinationTexture: MTLTexture,
    _ mipLevel: UInt64,
    _ sourceSlice: UInt64,
    _ sourceX: UInt64,
    _ sourceY: UInt64,
    _ destinationSlice: UInt64,
    _ destX: UInt64,
    _ destY: UInt64,
    _ width: UInt64,
    _ height: UInt64
) {
    trackWorkloadCopy(
        blit,
        source: sourceTexture,
        destination: destinationTexture,
        bytes: nil
    )
    blit.copy(
        from: sourceTexture,
        sourceSlice: Int(sourceSlice),
        sourceLevel: Int(mipLevel),
        sourceOrigin: MTLOrigin(x: Int(sourceX), y: Int(sourceY), z: 0),
        sourceSize: MTLSize(width: Int(width), height: Int(height), depth: 1),
        to: destinationTexture,
        destinationSlice: Int(destinationSlice),
        destinationLevel: Int(mipLevel),
        destinationOrigin: MTLOrigin(x: Int(destX), y: Int(destY), z: 0)
    )
}

@_cdecl("metallum_MTLBlitCommandEncoder_copyFromTextureToBuffer")
public func metallum_MTLBlitCommandEncoder_copyFromTextureToBuffer(
    _ blit: MTLBlitCommandEncoder,
    _ sourceTexture: MTLTexture,
    _ destinationBuffer: MTLBuffer,
    _ destinationOffset: UInt64,
    _ mipLevel: UInt64,
    _ slice: UInt64,
    _ x: UInt64,
    _ y: UInt64,
    _ width: UInt64,
    _ height: UInt64,
    _ bytesPerRow: UInt64,
    _ bytesPerImage: UInt64
) {
    trackWorkloadCopy(
        blit,
        source: sourceTexture,
        destination: destinationBuffer,
        bytes: bytesPerImage
    )
    blit.copy(
        from: sourceTexture,
        sourceSlice: Int(slice),
        sourceLevel: Int(mipLevel),
        sourceOrigin: MTLOrigin(x: Int(x), y: Int(y), z: 0),
        sourceSize: MTLSize(width: Int(width), height: Int(height), depth: 1),
        to: destinationBuffer,
        destinationOffset: Int(destinationOffset),
        destinationBytesPerRow: Int(bytesPerRow),
        destinationBytesPerImage: Int(bytesPerImage)
    )
}

/// Explicit benchmark-only raw FP16 crop. Uses the caller's preallocated shared staging and
/// current blit/fence/deferred-completion infrastructure; no allocation or CPU wait here.
@_cdecl("metallum_gi_visual_image_copy_v1")
public func metallum_gi_visual_image_copy_v1(
    _ rawCommandBuffer: UnsafeMutableRawPointer?,
    _ rawBlit: UnsafeMutableRawPointer?,
    _ rawSource: UnsafeMutableRawPointer?,
    _ rawDestination: UnsafeMutableRawPointer?,
    _ x: UInt64, _ y: UInt64, _ width: UInt64, _ height: UInt64, _ rowBytes: UInt64
) -> Int32 {
    guard ProcessInfo.processInfo.environment["METALLUM_BENCHMARK"] == "1",
          ProcessInfo.processInfo.environment["METALLUM_GI_VISUAL_IMAGE_PROBE"] == "1",
          let rawCommandBuffer, let rawBlit, let rawSource, let rawDestination,
          let commandBuffer = Unmanaged<AnyObject>.fromOpaque(rawCommandBuffer).takeUnretainedValue()
            as? MTLCommandBuffer,
          let blit = Unmanaged<AnyObject>.fromOpaque(rawBlit).takeUnretainedValue()
            as? MTLBlitCommandEncoder,
          let source = Unmanaged<AnyObject>.fromOpaque(rawSource).takeUnretainedValue()
            as? MTLTexture,
          let destination = Unmanaged<AnyObject>.fromOpaque(rawDestination).takeUnretainedValue()
            as? MTLBuffer,
          source.pixelFormat == .rgba16Float, source.textureType == .type2D,
          source.sampleCount == 1, destination.storageMode == .shared,
          objectAddress(commandBuffer.device) == objectAddress(blit.device),
          objectAddress(blit.device) == objectAddress(source.device),
          objectAddress(source.device) == objectAddress(destination.device),
          width > 0, width <= 128, height > 0, height <= 128,
          x <= UInt64(source.width), y <= UInt64(source.height),
          width <= UInt64(source.width) - x, height <= UInt64(source.height) - y,
          rowBytes >= width * 8, rowBytes <= 1024, rowBytes % 256 == 0,
          rowBytes * height <= 131_072, destination.length >= 131_328
    else { return -1 }
    let imageBytes = rowBytes * height
    // The tail word is CPU-written only from the owning asynchronous completion. Java's
    // existing retirement callback consumes it after its submit semaphore has completed.
    destination.contents().storeBytes(of: Int32(0), toByteOffset: 131_072, as: Int32.self)
    commandBuffer.addCompletedHandler { completed in
        destination.contents().storeBytes(of: completed.status == .completed ? Int32(1) : Int32(-1),
                                          toByteOffset: 131_072, as: Int32.self)
    }
    trackWorkloadCopy(blit, source: source, destination: destination, bytes: imageBytes)
    blit.copy(from: source, sourceSlice: 0, sourceLevel: 0,
              sourceOrigin: MTLOrigin(x: Int(x), y: Int(y), z: 0),
              sourceSize: MTLSize(width: Int(width), height: Int(height), depth: 1),
              to: destination, destinationOffset: 0,
              destinationBytesPerRow: Int(rowBytes), destinationBytesPerImage: Int(imageBytes))
    return 1
}

@_cdecl("metallum_create_buffer")
public func metallum_create_buffer(
    _ device: MTLDevice,
    _ length: Int,
    _ options: MTLResourceOptions
) -> UnsafeMutableRawPointer? {
    return autoreleasepool {
        guard length > 0, length <= device.maxBufferLength,
              let buffer = device.makeBuffer(length: length, options: options) else {
            return nil
        }
        trackBufferAllocation(buffer)
        MetallumBufferHandleRegistry.shared.register(buffer)
        return retainedPointer(buffer)
    }
}

@_cdecl("metallum_create_static_geometry_buffer")
public func metallum_create_static_geometry_buffer(
    _ device: MTLDevice,
    _ length: Int
) -> UnsafeMutableRawPointer? {
    return autoreleasepool {
        guard length > 0, length <= device.maxBufferLength else { return nil }
        guard let buffer = MetallumStaticGeometryHeapRegistry.shared.makeBuffer(
            device: device,
            length: length
        ) else {
            return nil
        }
        trackBufferAllocation(buffer)
        MetallumBufferHandleRegistry.shared.register(buffer)
        return retainedPointer(buffer)
    }
}

@_cdecl("metallum_create_texture_2d")
public func metallum_create_texture_2d(
    _ device: MTLDevice,
    _ pixelFormat: MTLPixelFormat,
    _ width: UInt64,
    _ height: UInt64,
    _ depthOrLayers: UInt64,
    _ mipLevels: UInt64,
    _ cubeCompatible: UInt64,
    _ usage: MTLTextureUsage,
    _ storageMode: MTLStorageMode,
    _ trackedHazards: Int32,
    _ labelPtr: UnsafePointer<CChar>?
) -> UnsafeMutableRawPointer? {
    return autoreleasepool {
        // Negative FFM arguments arrive as large UInt64 values. Check the device
        // limits advertised by MetalDevice before narrowing or building a descriptor.
        guard pixelFormat != .invalid, width > 0, height > 0, width <= 16_384, height <= 16_384,
              depthOrLayers > 0, depthOrLayers <= 2_048,
              cubeCompatible == 0 || (width == height && depthOrLayers.isMultiple(of: 6)),
              mipLevels > 0, mipLevels <= UInt64(UInt64.bitWidth - max(width, height).leadingZeroBitCount)
        else { return nil }
        let descriptor = MTLTextureDescriptor.texture2DDescriptor(
            pixelFormat: pixelFormat,
            width: Int(width),
            height: Int(height),
            mipmapped: mipLevels > 1
        )

        if cubeCompatible != 0 {
            if depthOrLayers > 6 {
                descriptor.textureType = MTLTextureType.typeCubeArray
                descriptor.arrayLength = Int(depthOrLayers) / 6
            } else {
                descriptor.textureType = MTLTextureType.typeCube
                descriptor.arrayLength = 1
            }
        } else if depthOrLayers > 1 {
            descriptor.textureType = MTLTextureType.type2DArray
            descriptor.arrayLength = Int(depthOrLayers)
        }

        descriptor.mipmapLevelCount = Int(mipLevels)
        descriptor.usage = usage
        descriptor.storageMode = storageMode
        descriptor.hazardTrackingMode = trackedHazards != 0 ? .tracked : .untracked
        guard let texture = device.makeTexture(descriptor: descriptor) else {
            return nil
        }
        texture.label = stringFromOptionalCString(labelPtr)
        trackTextureAllocation(texture)
        return BindingResourceRegistry.shared.export(texture)
    }
}

@_cdecl("metallum_create_texture_view")
public func metallum_create_texture_view(_ texture: MTLTexture, _ baseMipLevel: UInt64, _ mipLevelCount: UInt64) -> UnsafeMutableRawPointer? {
    return autoreleasepool {
        let levels = UInt64(texture.mipmapLevelCount)
        guard mipLevelCount > 0, baseMipLevel < levels, mipLevelCount <= levels - baseMipLevel else {
            return nil
        }

        let view = texture.__newTextureView(
            with: texture.pixelFormat,
            textureType: texture.textureType,
            levels: NSRange(location: Int(baseMipLevel), length: Int(mipLevelCount)),
            slices: NSRange(location: 0, length: textureSliceCount(texture))
        )

        return BindingResourceRegistry.shared.export(view)
    }
}

@_cdecl("metallum_create_buffer_texture_view")
public func metallum_create_buffer_texture_view(
    _ buffer: MTLBuffer,
    _ pixelFormat: MTLPixelFormat,
    _ offset: UInt64,
    _ width: UInt64,
    _ height: UInt64,
    _ bytesPerRow: UInt64
) -> UnsafeMutableRawPointer? {
    return autoreleasepool {
        guard
            pixelFormat != .invalid,
            height == 1, width > 0, width <= bytesPerRow,
            offset <= UInt64(buffer.length),
            bytesPerRow <= UInt64(buffer.length) - offset
        else {
            return nil
        }

        let nativeOffset = Int(offset)
        let nativeWidth = Int(width)
        let nativeBytesPerRow = Int(bytesPerRow)
        let alignment = buffer.device.minimumLinearTextureAlignment(for: pixelFormat)
        guard alignment > 0, nativeOffset % alignment == 0 else {
            return nil
        }

        let alignedBytesPerRow = roundUp(nativeBytesPerRow, alignment: alignment)
        let descriptor = MTLTextureDescriptor.textureBufferDescriptor(
            with: pixelFormat,
            width: nativeWidth,
            resourceOptions: [],
            usage: MTLTextureUsage.shaderRead
        )
        descriptor.storageMode = buffer.storageMode
        descriptor.hazardTrackingMode = .untracked

        return BindingResourceRegistry.shared.export(buffer.makeTexture(descriptor: descriptor, offset: nativeOffset, bytesPerRow: alignedBytesPerRow))
    }
}

private func roundUp(_ value: Int, alignment: Int) -> Int {
    let remainder = value % alignment
    return remainder == 0 ? value : value + alignment - remainder
}

@_cdecl("metallum_create_sampler")
public func metallum_create_sampler(
    _ device: MTLDevice,
    _ addressModeU: MTLSamplerAddressMode,
    _ addressModeV: MTLSamplerAddressMode,
    _ minFilter: MTLSamplerMinMagFilter,
    _ magFilter: MTLSamplerMinMagFilter,
    _ mipFilter: MTLSamplerMipFilter,
    _ compareFunction: MTLCompareFunction,
    _ maxAnisotropy: Int32,
    _ lodMaxClamp: Double,
    _ lodBias: Double
) -> UnsafeMutableRawPointer? {
    return autoreleasepool {
        let descriptor = MTLSamplerDescriptor()
        descriptor.minFilter = minFilter
        descriptor.magFilter = magFilter
        descriptor.mipFilter = mipFilter
        descriptor.compareFunction = compareFunction
        descriptor.sAddressMode = addressModeU
        descriptor.tAddressMode = addressModeV
        descriptor.maxAnisotropy = max(Int(maxAnisotropy), 1)
        descriptor.lodMinClamp = 0.0
        descriptor.lodMaxClamp = lodMaxClamp >= 0.0 && lodMaxClamp.isFinite ? Float(lodMaxClamp) : Float.greatestFiniteMagnitude
        // Sampler-level LOD bias is available from macOS 26. It restores the
        // texture detail that the lower-resolution Temporal input would
        // otherwise discard. Returning nil makes Java retain the normal
        // sampler on older systems instead of allocating unused variants.
        guard lodBias.isFinite else {
            return nil
        }
        if lodBias != 0.0 {
            guard #available(macOS 26.0, *) else {
                return nil
            }
            descriptor.lodBias = Float(min(max(lodBias, -16.0), 15.999))
        }
        return BindingResourceRegistry.shared.export(device.makeSamplerState(descriptor: descriptor))
    }
}

@_cdecl("metallum_MTLDevice_makeDepthStencilState")
public func metallum_MTLDevice_makeDepthStencilState(
    _ device: MTLDevice,
    _ depthCompareOp: MTLCompareFunction,
    _ writeDepth: Int32
) -> UnsafeMutableRawPointer? {
    return autoreleasepool {
        unretainedPointer(ensureDepthStencilState(device: device, compareOp: depthCompareOp, writeDepth: writeDepth != 0))
    }
}

@_cdecl("metallum_create_fence")
public func metallum_create_fence(_ device: MTLDevice) -> UnsafeMutableRawPointer? {
    return autoreleasepool {
        retainedPointer(device.makeFence())
    }
}

@_cdecl("MTLRenderCommandEncoder_updateFence")
public func MTLRenderCommandEncoder_updateFence(
    _ encoder: MTLRenderCommandEncoder,
    _ fence: MTLFence,
    _ stages: MTLRenderStages
) {
    encoder.updateFence(fence, after: stages)
}

@_cdecl("MTLRenderCommandEncoder_waitForFence")
public func MTLRenderCommandEncoder_waitForFence(
    _ encoder: MTLRenderCommandEncoder,
    _ fence: MTLFence,
    _ stages: MTLRenderStages
) {
    encoder.waitForFence(fence, before: stages)
}

@_cdecl("MTLBlitCommandEncoder_updateFence")
public func MTLBlitCommandEncoder_updateFence(
    _ encoder: MTLBlitCommandEncoder,
    _ fence: MTLFence
) {
    encoder.updateFence(fence)
}

@_cdecl("MTLBlitCommandEncoder_waitForFence")
public func MTLBlitCommandEncoder_waitForFence(
    _ encoder: MTLBlitCommandEncoder,
    _ fence: MTLFence
) {
    encoder.waitForFence(fence)
}
