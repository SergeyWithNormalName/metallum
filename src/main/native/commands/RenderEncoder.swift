import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

func ensureDepthStencilState(device: MTLDevice, compareOp: MTLCompareFunction, writeDepth: Bool) -> MTLDepthStencilState? {
    let key = DepthStencilKey(deviceAddress: objectAddress(device), compareOp: compareOp, writeDepth: writeDepth)
    if let cached = NativeState.depthStencilStates[key] {
        return cached
    }
    let descriptor = MTLDepthStencilDescriptor()
    descriptor.depthCompareFunction = compareOp
    descriptor.isDepthWriteEnabled = writeDepth
    let state = device.makeDepthStencilState(descriptor: descriptor)
    if let state {
        NativeState.depthStencilStates[key] = state
    }
    return state
}

private func triangleFanOutputIndexCount(sourceCount: Int, buffer: MTLBuffer, offset: Int) -> Int {
    guard sourceCount >= 3, offset >= 0, offset <= buffer.length else {
        return 0
    }
    let triangleCount = sourceCount - 2
    let bufferIndexCapacity = (buffer.length - offset) / MemoryLayout<UInt32>.stride
    guard triangleCount <= bufferIndexCapacity / 3 else {
        return 0
    }
    return triangleCount * 3
}

private func readIndex(_ indexBuffer: MTLBuffer, byteOffset: Int, index: Int, indexType: Int) -> UInt32 {
    let base = indexBuffer.contents().advanced(by: Int(byteOffset))
    if indexType == 0 {
        return UInt32(base.assumingMemoryBound(to: UInt16.self)[Int(index)])
    }
    return base.assumingMemoryBound(to: UInt32.self)[Int(index)]
}

private func writeIndexedTriangleFanIndices(
    sourceIndexBuffer: MTLBuffer,
    destinationIndexBuffer: MTLBuffer,
    destinationOffset: Int,
    indexType: Int,
    indexOffsetBytes: Int,
    indexCount: Int
) -> Int? {
    let generatedIndexCount = triangleFanOutputIndexCount(
        sourceCount: indexCount, buffer: destinationIndexBuffer, offset: destinationOffset
    )
    // Expansion runs on the CPU. Never access contents() of private geometry
    // or trust the output capacity alone to validate the source range.
    let stride = indexType == 0 ? 2 : 4
    guard generatedIndexCount > 0, indexType == 0 || indexType == 1,
          sourceIndexBuffer.storageMode == .shared, destinationIndexBuffer.storageMode == .shared,
          indexOffsetBytes.isMultiple(of: stride), destinationOffset.isMultiple(of: 4),
          indexBufferRangeIsValid(sourceIndexBuffer, offset: indexOffsetBytes, count: indexCount, stride: stride)
    else { return nil }
    if sourceIndexBuffer === destinationIndexBuffer,
       indexOffsetBytes < destinationOffset + generatedIndexCount * 4,
       destinationOffset < indexOffsetBytes + indexCount * stride { return nil }
    let triangleCount = indexCount - 2
    let center = readIndex(sourceIndexBuffer, byteOffset: indexOffsetBytes, index: 0, indexType: indexType)
    let indices = (destinationIndexBuffer.contents() + destinationOffset).assumingMemoryBound(to: UInt32.self)
    var writeIndex = 0
    for triangle in 0..<triangleCount {
        indices[writeIndex] = center
        indices[writeIndex + 1] = readIndex(sourceIndexBuffer, byteOffset: indexOffsetBytes, index: triangle + 1, indexType: indexType)
        indices[writeIndex + 2] = readIndex(sourceIndexBuffer, byteOffset: indexOffsetBytes, index: triangle + 2, indexType: indexType)
        writeIndex += 3
    }
    return generatedIndexCount
}

@_cdecl("metallum_MTLCommandBuffer_makeRenderCommandEncoder")
public func metallum_MTLCommandBuffer_makeRenderCommandEncoder(
    _ commandBuffer: MTLCommandBuffer,
    _ colorTexture: MTLTexture?,
    _ semanticTexture: MTLTexture?,
    _ depthTexture: MTLTexture?,
    _ viewportWidth: Double,
    _ viewportHeight: Double,
    _ colorLoadAction: Int32,
    _ clearColorRed: Float,
    _ clearColorGreen: Float,
    _ clearColorBlue: Float,
    _ clearColorAlpha: Float,
    _ clearSemanticEnabled: Int32,
    _ clearDepthEnabled: Int32,
    _ clearDepth: Double,
    _ gpuTimingStageId: Int32
) -> UnsafeMutableRawPointer? {
    return autoreleasepool {
        guard colorTexture != nil || depthTexture != nil else {
            return nil
        }
        let depthFormat = depthTexture?.pixelFormat ?? .invalid
        let stencilFormat = stencilPixelFormat(for: depthFormat)

        let renderPass = MTLRenderPassDescriptor()
        if let colorTexture {
            renderPass.colorAttachments[0].texture = colorTexture
            if colorLoadAction == 1 {
                renderPass.colorAttachments[0].loadAction = .clear
                renderPass.colorAttachments[0].clearColor = makeClearColor(red: clearColorRed, green: clearColorGreen, blue: clearColorBlue, alpha: clearColorAlpha)
            } else if colorLoadAction == 0 {
                renderPass.colorAttachments[0].loadAction = .load
            } else if colorLoadAction == 2 {
                renderPass.colorAttachments[0].loadAction = .dontCare
            } else {
                return nil
            }
            renderPass.colorAttachments[0].storeAction = .store
        }

        if let semanticTexture {
            renderPass.colorAttachments[1].texture = semanticTexture
            renderPass.colorAttachments[1].loadAction = clearSemanticEnabled != 0 ? .clear : .load
            renderPass.colorAttachments[1].clearColor = MTLClearColorMake(0.0, 0.0, 0.0, 0.0)
            renderPass.colorAttachments[1].storeAction = .store
        }

        if let depthTexture {
            renderPass.depthAttachment.texture = depthTexture
            renderPass.depthAttachment.loadAction = clearDepthEnabled != 0 ? .clear : .load
            renderPass.depthAttachment.clearDepth = clearDepth
            renderPass.depthAttachment.storeAction = .store
            if stencilFormat != .invalid {
                renderPass.stencilAttachment.texture = depthTexture
                renderPass.stencilAttachment.loadAction = .dontCare
                renderPass.stencilAttachment.storeAction = .dontCare
            }
        }

        attachGpuTiming(
            renderPass,
            commandBuffer: commandBuffer,
            stage: MetallumGpuTimingStage.fromJavaId(gpuTimingStageId)
        )

        guard let encoder = trackedMakeRenderCommandEncoder(commandBuffer, descriptor: renderPass) else {
            return nil
        }
        encoder.setViewport(MTLViewport(originX: 0.0, originY: 0.0, width: viewportWidth, height: viewportHeight, znear: 0.0, zfar: 1.0))
        return retainedPointer(encoder)
    }
}

@_cdecl("metallum_MTLRenderCommandEncoder_setRenderPipelineState")
public func metallum_MTLRenderCommandEncoder_setRenderPipelineState(_ encoder: MTLRenderCommandEncoder, _ pipeline: MTLRenderPipelineState) {
    encoder.setRenderPipelineState(pipeline)
}

@_cdecl("metallum_MTLRenderCommandEncoder_setDepthStencilState")
public func metallum_MTLRenderCommandEncoder_setDepthStencilState(_ encoder: MTLRenderCommandEncoder, _ state: MTLDepthStencilState?) {
    encoder.setDepthStencilState(state)
}

@_cdecl("metallum_MTLRenderCommandEncoder_setDepthBias")
public func metallum_MTLRenderCommandEncoder_setDepthBias(
    _ encoder: MTLRenderCommandEncoder,
    _ depthBias: Float,
    _ slopeScale: Float,
    _ clamp: Float
) {
    encoder.setDepthBias(depthBias, slopeScale: slopeScale, clamp: clamp)
}

@_cdecl("metallum_MTLRenderCommandEncoder_setFrontFacingWinding")
public func metallum_MTLRenderCommandEncoder_setFrontFacingWinding(_ encoder: MTLRenderCommandEncoder, _ winding: MTLWinding) {
    encoder.setFrontFacing(winding)
}

@_cdecl("metallum_MTLRenderCommandEncoder_setCullMode")
public func metallum_MTLRenderCommandEncoder_setCullMode(_ encoder: MTLRenderCommandEncoder, _ cullMode: MTLCullMode) {
    encoder.setCullMode(cullMode)
}

@_cdecl("metallum_MTLRenderCommandEncoder_setTriangleFillMode")
public func metallum_MTLRenderCommandEncoder_setTriangleFillMode(_ encoder: MTLRenderCommandEncoder, _ fillMode: MTLTriangleFillMode) {
    encoder.setTriangleFillMode(fillMode)
}

@_cdecl("metallum_MTLRenderCommandEncoder_setBuffer")
public func metallum_MTLRenderCommandEncoder_setBuffer(_ encoder: MTLRenderCommandEncoder, _ buffer: MTLBuffer?, _ offset: UInt64, _ index: UInt64, _ stageMask: Int32) {
    if (stageMask & 1) != 0 {
        encoder.setVertexBuffer(buffer, offset: Int(offset), index: Int(index))
    }
    if (stageMask & 2) != 0 {
        encoder.setFragmentBuffer(buffer, offset: Int(offset), index: Int(index))
    }
}

@_cdecl("metallum_MTLRenderCommandEncoder_setRegisteredBuffer")
public func metallum_MTLRenderCommandEncoder_setRegisteredBuffer(
    _ encoder: MTLRenderCommandEncoder,
    _ bufferHandle: UnsafeMutableRawPointer?,
    _ offset: UInt64,
    _ index: UInt64,
    _ stageMask: Int32
) {
    guard let buffer = MetallumBufferHandleRegistry.shared.resolveForEncoding(bufferHandle),
          offset <= UInt64(buffer.length) else {
        if (stageMask & 1) != 0 {
            encoder.setVertexBuffer(nil, offset: 0, index: Int(index))
        }
        if (stageMask & 2) != 0 {
            encoder.setFragmentBuffer(nil, offset: 0, index: Int(index))
        }
        return
    }
    if (stageMask & 1) != 0 {
        encoder.setVertexBuffer(buffer, offset: Int(offset), index: Int(index))
    }
    if (stageMask & 2) != 0 {
        encoder.setFragmentBuffer(buffer, offset: Int(offset), index: Int(index))
    }
}

@_cdecl("metallum_MTLRenderCommandEncoder_setBufferOffset")
public func metallum_MTLRenderCommandEncoder_setBufferOffset(_ encoder: MTLRenderCommandEncoder, _ offset: UInt64, _ index: UInt64, _ stageMask: Int32) {
    if (stageMask & 1) != 0 {
        encoder.setVertexBufferOffset(Int(offset), index: Int(index))
    }
    if (stageMask & 2) != 0 {
        encoder.setFragmentBufferOffset(Int(offset), index: Int(index))
    }
}

@_cdecl("metallum_MTLRenderCommandEncoder_setTexture")
public func metallum_MTLRenderCommandEncoder_setTexture(_ encoder: MTLRenderCommandEncoder, _ texture: MTLTexture?, _ index: UInt64, _ stageMask: Int32) {
    if (stageMask & 1) != 0 {
        encoder.setVertexTexture(texture, index: Int(index))
    }
    if (stageMask & 2) != 0 {
        encoder.setFragmentTexture(texture, index: Int(index))
    }
}

@_cdecl("metallum_MTLRenderCommandEncoder_setSampler")
public func metallum_MTLRenderCommandEncoder_setSampler(_ encoder: MTLRenderCommandEncoder, _ sampler: MTLSamplerState?, _ index: UInt64, _ stageMask: Int32) {
    if (stageMask & 1) != 0 {
        encoder.setVertexSamplerState(sampler, index: Int(index))
    }
    if (stageMask & 2) != 0 {
        encoder.setFragmentSamplerState(sampler, index: Int(index))
    }
}

@_cdecl("metallum_MTLRenderCommandEncoder_setTextureAndSampler")
public func metallum_MTLRenderCommandEncoder_setTextureAndSampler(_ encoder: MTLRenderCommandEncoder, _ texture: MTLTexture?, _ sampler: MTLSamplerState?, _ index: UInt64, _ stageMask: Int32) {
    if (stageMask & 1) != 0 {
        encoder.setVertexTexture(texture, index: Int(index))
        encoder.setVertexSamplerState(sampler, index: Int(index))
    }
    if (stageMask & 2) != 0 {
        encoder.setFragmentTexture(texture, index: Int(index))
        encoder.setFragmentSamplerState(sampler, index: Int(index))
    }
}

private enum MetallumResourceBindingAbi {
    static let version: UInt32 = 1
    static let headerBytes = 32
    static let recordBytes = 48
    static let maxRecords: UInt32 = 64

    static let capabilityUniformBuffer: UInt64 = 1
    static let capabilityTextureSampler: UInt64 = 1 << 1
    static let capabilityTexelTexture: UInt64 = 1 << 2
    static let supportedCapabilities = capabilityUniformBuffer
        | capabilityTextureSampler
        | capabilityTexelTexture

    static let typeUniformBuffer: UInt32 = 1
    static let typeTextureSampler: UInt32 = 2
    static let typeTexelTexture: UInt32 = 3

    static let stageVertex: UInt32 = 1
    static let stageFragment: UInt32 = 2
    static let stageAll = stageVertex | stageFragment

    static let maxBufferBindings: UInt32 = 31
    static let maxTextureBindings: UInt32 = 128
    static let maxSamplerBindings: UInt32 = 16

    static let ok: Int32 = 1
    static let errorNullArgument: Int32 = -1
    static let errorPacketCapacity: Int32 = -2
    static let errorVersion: Int32 = -3
    static let errorByteSize: Int32 = -4
    static let errorCapabilities: Int32 = -5
    static let errorCount: Int32 = -6
    static let errorLayout: Int32 = -7
    static let errorType: Int32 = -8
    static let errorStage: Int32 = -9
    static let errorIndex: Int32 = -10
    static let errorHandle: Int32 = -11
    static let errorRange: Int32 = -12
    static let errorDuplicateIndex: Int32 = -13
    static let errorObjectType: Int32 = -14
    static let errorNativeBufferRange: Int32 = -15
}

@inline(__always)
private func bindingPacketUInt32(_ packet: UnsafeRawPointer, _ offset: Int) -> UInt32 {
    UInt32(littleEndian: packet.loadUnaligned(fromByteOffset: offset, as: UInt32.self))
}

@inline(__always)
private func bindingPacketUInt64(_ packet: UnsafeRawPointer, _ offset: Int) -> UInt64 {
    UInt64(littleEndian: packet.loadUnaligned(fromByteOffset: offset, as: UInt64.self))
}

// Metal can intern samplers. Track each exported reference, without treating
// an arbitrary packet value as an Objective-C pointer even for a type check.
final class BindingResourceRegistry: @unchecked Sendable {
    static let shared = BindingResourceRegistry()
    private let lock = NSLock()
    private var exports: [UInt64: (object: AnyObject, owners: Int)] = [:]

    func export(_ object: AnyObject?) -> UnsafeMutableRawPointer? {
        guard let object, let pointer = retainedPointer(object) else { return nil }
        let key = UInt64(UInt(bitPattern: pointer))
        lock.lock()
        let owners = exports[key]?.owners ?? 0
        exports[key] = (object, owners + 1)
        lock.unlock()
        return pointer
    }

    func resolve(_ key: UInt64) -> AnyObject? {
        lock.lock()
        let object = exports[key]?.object
        lock.unlock()
        return object
    }

    func unregister(_ pointer: UnsafeMutableRawPointer) {
        let key = UInt64(UInt(bitPattern: pointer))
        lock.lock()
        if let entry = exports[key] {
            if entry.owners == 1 {
                exports.removeValue(forKey: key)
            } else {
                exports[key] = (entry.object, entry.owners - 1)
            }
        }
        lock.unlock()
    }
}

private enum ResolvedBinding {
    case uniform(MTLBuffer, Int)
    case texture(MTLTexture, MTLSamplerState?)
}

private struct BindingCommand {
    let stage: UInt32
    let index: Int
    let resource: ResolvedBinding
}

@_cdecl("metallum_MTLRenderCommandEncoder_applyResourceBindings_v1")
public func metallum_MTLRenderCommandEncoder_applyResourceBindings_v1(
    _ encoder: MTLRenderCommandEncoder?,
    _ packetPointer: UnsafeRawPointer?,
    _ packetCapacityBytes: UInt64
) -> Int32 {
    guard let encoder, let packet = packetPointer else {
        return MetallumResourceBindingAbi.errorNullArgument
    }
    guard packetCapacityBytes >= UInt64(MetallumResourceBindingAbi.headerBytes),
          packetCapacityBytes <= UInt64(Int.max) else {
        return MetallumResourceBindingAbi.errorPacketCapacity
    }

    let version = bindingPacketUInt32(packet, 0)
    guard version == MetallumResourceBindingAbi.version else {
        return MetallumResourceBindingAbi.errorVersion
    }
    let byteSize = UInt64(bindingPacketUInt32(packet, 4))
    let capabilities = bindingPacketUInt64(packet, 8)
    let count = bindingPacketUInt32(packet, 16)
    let recordBytes = bindingPacketUInt32(packet, 20)
    let recordCapacity = bindingPacketUInt32(packet, 24)
    let reserved = bindingPacketUInt32(packet, 28)

    guard capabilities & ~MetallumResourceBindingAbi.supportedCapabilities == 0 else {
        return MetallumResourceBindingAbi.errorCapabilities
    }
    guard count <= MetallumResourceBindingAbi.maxRecords,
          count <= recordCapacity else {
        return MetallumResourceBindingAbi.errorCount
    }
    guard recordBytes == UInt32(MetallumResourceBindingAbi.recordBytes),
          recordCapacity == MetallumResourceBindingAbi.maxRecords,
          reserved == 0 else {
        return MetallumResourceBindingAbi.errorLayout
    }
    let expectedByteSize = UInt64(MetallumResourceBindingAbi.headerBytes)
        + UInt64(count) * UInt64(MetallumResourceBindingAbi.recordBytes)
    guard byteSize == expectedByteSize,
          byteSize <= packetCapacityBytes else {
        return MetallumResourceBindingAbi.errorByteSize
    }

    // At most 64 records. Keep strong references until encoding finishes and
    // release the initialized prefix on every error, before touching the encoder.
    return withUnsafeTemporaryAllocation(of: BindingCommand.self, capacity: Int(count)) { commands in
        applyBindingCommands(encoder, packet, capabilities, commands)
    }
}

private func applyBindingCommands(
    _ encoder: MTLRenderCommandEncoder, _ packet: UnsafeRawPointer, _ capabilities: UInt64,
    _ commands: UnsafeMutableBufferPointer<BindingCommand>
) -> Int32 {
    var initialized = 0
    defer { commands.baseAddress?.deinitialize(count: initialized) }
    // Validate the entire packet before making the first encoder state change.
    var occupiedBindingMask: UInt64 = 0
    for recordIndex in commands.indices {
        let record = MetallumResourceBindingAbi.headerBytes
            + recordIndex * MetallumResourceBindingAbi.recordBytes
        let type = bindingPacketUInt32(packet, record)
        let stage = bindingPacketUInt32(packet, record + 4)
        let bindingIndex = bindingPacketUInt32(packet, record + 8)
        let recordReserved = bindingPacketUInt32(packet, record + 12)
        let primaryAddress = bindingPacketUInt64(packet, record + 16)
        let secondaryAddress = bindingPacketUInt64(packet, record + 24)
        let offset = bindingPacketUInt64(packet, record + 32)
        let length = bindingPacketUInt64(packet, record + 40)

        guard recordReserved == 0 else {
            return MetallumResourceBindingAbi.errorLayout
        }
        guard stage != 0, stage & ~MetallumResourceBindingAbi.stageAll == 0 else {
            return MetallumResourceBindingAbi.errorStage
        }
        guard bindingIndex < MetallumResourceBindingAbi.maxRecords else {
            return MetallumResourceBindingAbi.errorIndex
        }
        let bindingBit = UInt64(1) << bindingIndex
        guard occupiedBindingMask & bindingBit == 0 else {
            return MetallumResourceBindingAbi.errorDuplicateIndex
        }
        occupiedBindingMask |= bindingBit
        guard primaryAddress != 0 else {
            return MetallumResourceBindingAbi.errorHandle
        }

        let resource: ResolvedBinding
        switch type {
        case MetallumResourceBindingAbi.typeUniformBuffer:
            guard capabilities & MetallumResourceBindingAbi.capabilityUniformBuffer != 0 else {
                return MetallumResourceBindingAbi.errorCapabilities
            }
            guard bindingIndex < MetallumResourceBindingAbi.maxBufferBindings else {
                return MetallumResourceBindingAbi.errorIndex
            }
            guard secondaryAddress == 0, length > 0 else {
                return MetallumResourceBindingAbi.errorRange
            }
            guard offset <= UInt64(Int.max) else {
                return MetallumResourceBindingAbi.errorRange
            }
            guard let pointer = UnsafeMutableRawPointer(bitPattern: UInt(primaryAddress)),
                  let buffer = MetallumBufferHandleRegistry.shared.resolveForEncoding(pointer) else {
                return MetallumResourceBindingAbi.errorHandle
            }
            let nativeLength = UInt64(buffer.length)
            guard offset <= nativeLength, length <= nativeLength - offset else {
                return MetallumResourceBindingAbi.errorNativeBufferRange
            }
            resource = .uniform(buffer, Int(offset))
        case MetallumResourceBindingAbi.typeTextureSampler:
            guard capabilities & MetallumResourceBindingAbi.capabilityTextureSampler != 0 else {
                return MetallumResourceBindingAbi.errorCapabilities
            }
            guard bindingIndex < MetallumResourceBindingAbi.maxSamplerBindings else {
                return MetallumResourceBindingAbi.errorIndex
            }
            guard offset == 0, length == 0 else {
                return MetallumResourceBindingAbi.errorRange
            }
            guard secondaryAddress != 0,
                  let primary = BindingResourceRegistry.shared.resolve(primaryAddress),
                  let secondary = BindingResourceRegistry.shared.resolve(secondaryAddress) else {
                return MetallumResourceBindingAbi.errorHandle
            }
            guard let texture = primary as? MTLTexture, let sampler = secondary as? MTLSamplerState else {
                return MetallumResourceBindingAbi.errorObjectType
            }
            resource = .texture(texture, sampler)
        case MetallumResourceBindingAbi.typeTexelTexture:
            guard capabilities & MetallumResourceBindingAbi.capabilityTexelTexture != 0 else {
                return MetallumResourceBindingAbi.errorCapabilities
            }
            guard bindingIndex < MetallumResourceBindingAbi.maxTextureBindings else {
                return MetallumResourceBindingAbi.errorIndex
            }
            guard secondaryAddress == 0, offset == 0, length == 0 else {
                return MetallumResourceBindingAbi.errorRange
            }
            guard let primary = BindingResourceRegistry.shared.resolve(primaryAddress) else {
                return MetallumResourceBindingAbi.errorHandle
            }
            guard let texture = primary as? MTLTexture else {
                return MetallumResourceBindingAbi.errorObjectType
            }
            resource = .texture(texture, nil)
        default:
            return MetallumResourceBindingAbi.errorType
        }
        commands.initializeElement(at: recordIndex, to: BindingCommand(
            stage: stage, index: Int(bindingIndex), resource: resource))
        initialized += 1
    }

    for command in commands {
        let vertex = command.stage & MetallumResourceBindingAbi.stageVertex != 0
        let fragment = command.stage & MetallumResourceBindingAbi.stageFragment != 0
        switch command.resource {
        case let .uniform(buffer, offset):
            if vertex { encoder.setVertexBuffer(buffer, offset: offset, index: command.index) }
            if fragment { encoder.setFragmentBuffer(buffer, offset: offset, index: command.index) }
        case let .texture(texture, sampler):
            if vertex {
                encoder.setVertexTexture(texture, index: command.index)
                if let sampler { encoder.setVertexSamplerState(sampler, index: command.index) }
            }
            if fragment {
                encoder.setFragmentTexture(texture, index: command.index)
                if let sampler { encoder.setFragmentSamplerState(sampler, index: command.index) }
            }
        }
    }
    return MetallumResourceBindingAbi.ok
}

@_cdecl("metallum_MTLRenderCommandEncoder_setScissorRect")
public func metallum_MTLRenderCommandEncoder_setScissorRect(
    _ encoder: MTLRenderCommandEncoder,
    _ x: UInt64,
    _ y: UInt64,
    _ width: UInt64,
    _ height: UInt64
) {
    encoder.setScissorRect(MTLScissorRect(x: Int(x), y: Int(y), width: Int(width), height: Int(height)))
}

@_cdecl("metallum_MTLRenderCommandEncoder_drawPrimitives")
public func metallum_MTLRenderCommandEncoder_drawPrimitives(
    _ encoder: MTLRenderCommandEncoder,
    _ primitiveType: MTLPrimitiveType,
    _ firstVertex: Int,
    _ vertexCount: Int,
    _ instanceCount: Int,
    _ baseInstance: Int
) {
    guard firstVertex >= 0, vertexCount > 0, instanceCount > 0, baseInstance >= 0 else { return }
    encoder.drawPrimitives(
        type: primitiveType,
        vertexStart: firstVertex,
        vertexCount: vertexCount,
        instanceCount: instanceCount,
        baseInstance: baseInstance
    )
}

@_cdecl("metallum_MTLRenderCommandEncoder_drawIndexedPrimitives")
public func metallum_MTLRenderCommandEncoder_drawIndexedPrimitives(
    _ encoder: MTLRenderCommandEncoder,
    _ primitiveType: MTLPrimitiveType,
    _ indexCount: Int,
    _ indexType: MTLIndexType,
    _ indexBufferHandle: UnsafeMutableRawPointer?,
    _ indexBufferOffset: Int,
    _ instanceCount: Int,
    _ baseVertex: Int,
    _ baseInstance: Int
) {
    let indexStride = indexType == .uint16 ? 2 : 4
    guard indexCount > 0, instanceCount > 0, baseInstance >= 0, indexBufferOffset.isMultiple(of: indexStride),
          let indexBuffer = MetallumBufferHandleRegistry.shared.resolveForEncoding(indexBufferHandle),
          indexBufferRangeIsValid(
              indexBuffer,
              offset: indexBufferOffset,
              count: indexCount,
              stride: indexStride
          ) else {
        return
    }
    encoder.drawIndexedPrimitives(
        type: primitiveType,
        indexCount: indexCount,
        indexType: indexType,
        indexBuffer: indexBuffer,
        indexBufferOffset: indexBufferOffset,
        instanceCount: instanceCount,
        baseVertex: baseVertex,
        baseInstance: baseInstance
    )
}

@_cdecl("metallum_MTLRenderCommandEncoder_multiDrawIndexed")
public func metallum_MTLRenderCommandEncoder_multiDrawIndexed(
    _ encoder: MTLRenderCommandEncoder,
    _ primitiveType: MTLPrimitiveType,
    _ indexType: MTLIndexType,
    _ indexBufferHandle: UnsafeMutableRawPointer?,
    _ firstIndexOffsets: UnsafePointer<Int>,
    _ indexCounts: UnsafePointer<Int32>,
    _ vertexOffsets: UnsafePointer<Int32>,
    _ drawCount: Int,
    _ instanceCount: Int,
    _ baseInstance: Int
) {
    guard drawCount > 0, instanceCount > 0, baseInstance >= 0,
          let indexBuffer = MetallumBufferHandleRegistry.shared.resolveForEncoding(indexBufferHandle) else {
        return
    }
    let indexStride = indexType == .uint16 ? 2 : 4
    for i in 0..<drawCount {
        let indexCount = Int(indexCounts[i])
        if indexCount > 0 {
            let offset = firstIndexOffsets[i]
            guard offset.isMultiple(of: indexStride), indexBufferRangeIsValid(
                indexBuffer,
                offset: offset,
                count: indexCount,
                stride: indexStride
            ) else {
                continue
            }
            encoder.drawIndexedPrimitives(
                type: primitiveType,
                indexCount: indexCount,
                indexType: indexType,
                indexBuffer: indexBuffer,
                indexBufferOffset: offset,
                instanceCount: instanceCount,
                baseVertex: Int(vertexOffsets[i]),
                baseInstance: baseInstance
            )
        }
    }
}

// Check the last complete command before encoding the first one. Raw Java longs
// can arrive as large unsigned offsets. Narrow only after validating the range.
private func validIndirectRange(
    length: Int, offset: UInt64, drawCount: Int, stride: UInt64, commandBytes: UInt64
) -> Bool {
    guard drawCount > 0, offset.isMultiple(of: 4), stride.isMultiple(of: 4),
          stride >= commandBytes, stride <= UInt64(Int.max), offset <= UInt64(length),
          commandBytes <= UInt64(length) - offset else { return false }
    let (span, overflow) = UInt64(drawCount - 1).multipliedReportingOverflow(by: stride)
    return !overflow && span <= UInt64(length) - offset - commandBytes
}

@_cdecl("metallum_MTLRenderCommandEncoder_drawIndexedPrimitivesIndirect")
public func metallum_MTLRenderCommandEncoder_drawIndexedPrimitivesIndirect(
    _ encoder: MTLRenderCommandEncoder,
    _ primitiveType: MTLPrimitiveType,
    _ indexType: MTLIndexType,
    _ indexBufferHandle: UnsafeMutableRawPointer?,
    _ indirectBufferHandle: UnsafeMutableRawPointer?,
    _ indirectBufferOffset: UInt64,
    _ drawCount: Int,
    _ stride: UInt64
) {
    guard let indexBuffer = MetallumBufferHandleRegistry.shared.resolveForEncoding(indexBufferHandle),
          let indirectBuffer = MetallumBufferHandleRegistry.shared.resolveForEncoding(indirectBufferHandle),
          validIndirectRange(length: indirectBuffer.length, offset: indirectBufferOffset,
                             drawCount: drawCount, stride: stride, commandBytes: 20) else {
        return
    }
    for i in 0..<drawCount {
        encoder.drawIndexedPrimitives(
            type: primitiveType,
            indexType: indexType,
            indexBuffer: indexBuffer,
            indexBufferOffset: 0,
            indirectBuffer: indirectBuffer,
            indirectBufferOffset: Int(indirectBufferOffset) + i * Int(stride)
        )
    }
}

@_cdecl("metallum_MTLRenderCommandEncoder_drawPrimitivesIndirect")
public func metallum_MTLRenderCommandEncoder_drawPrimitivesIndirect(
    _ encoder: MTLRenderCommandEncoder,
    _ primitiveType: MTLPrimitiveType,
    _ indirectBufferHandle: UnsafeMutableRawPointer?,
    _ indirectBufferOffset: UInt64,
    _ drawCount: Int,
    _ stride: UInt64
) {
    guard let indirectBuffer = MetallumBufferHandleRegistry.shared.resolveForEncoding(indirectBufferHandle),
          validIndirectRange(length: indirectBuffer.length, offset: indirectBufferOffset,
                             drawCount: drawCount, stride: stride, commandBytes: 16) else {
        return
    }
    for i in 0..<drawCount {
        encoder.drawPrimitives(
            type: primitiveType,
            indirectBuffer: indirectBuffer,
            indirectBufferOffset: Int(indirectBufferOffset) + i * Int(stride)
        )
    }
}

@_cdecl("metallum_MTLRenderCommandEncoder_drawIndexedPrimitivesTriangleFan")
public func metallum_MTLRenderCommandEncoder_drawIndexedPrimitivesTriangleFan(
    _ encoder: MTLRenderCommandEncoder,
    _ indexBufferHandle: UnsafeMutableRawPointer?,
    _ fanIndexBufferHandle: UnsafeMutableRawPointer?,
    _ fanIndexBufferOffset: Int,
    _ indexType: Int,
    _ indexOffsetBytes: Int,
    _ indexCount: Int,
    _ baseVertex: Int,
    _ instanceCount: Int,
    _ baseInstance: Int
) {
    guard instanceCount > 0, baseInstance >= 0,
          let indexBuffer = MetallumBufferHandleRegistry.shared.resolveForEncoding(indexBufferHandle),
          let fanIndexBuffer = MetallumBufferHandleRegistry.shared.resolveForEncoding(fanIndexBufferHandle),
          encoder.device === indexBuffer.device, encoder.device === fanIndexBuffer.device else {
        return
    }
    guard let generatedIndexCount = writeIndexedTriangleFanIndices(
        sourceIndexBuffer: indexBuffer,
        destinationIndexBuffer: fanIndexBuffer,
        destinationOffset: fanIndexBufferOffset,
        indexType: indexType,
        indexOffsetBytes: indexOffsetBytes,
        indexCount: indexCount
    ) else {
        return
    }
    encoder.drawIndexedPrimitives(
        type: .triangle,
        indexCount: generatedIndexCount,
        indexType: .uint32,
        indexBuffer: fanIndexBuffer,
        indexBufferOffset: fanIndexBufferOffset,
        instanceCount: instanceCount,
        baseVertex: baseVertex,
        baseInstance: baseInstance
    )
}

@_cdecl("metallum_MTLCommandBuffer_clearColorDepthTexturesRegion")
public func metallum_MTLCommandBuffer_clearColorDepthTexturesRegion(
    _ commandBuffer: MTLCommandBuffer,
    _ colorTexture: MTLTexture,
    _ clearColorRed: Float,
    _ clearColorGreen: Float,
    _ clearColorBlue: Float,
    _ clearColorAlpha: Float,
    _ depthTexture: MTLTexture,
    _ clearDepth: Double,
    _ x: Int32,
    _ y: Int32,
    _ width: Int32,
    _ height: Int32,
    _ globalFence: MTLFence?
) {
    return autoreleasepool {
        guard width > 0, height > 0 else {
            return
        }

        let textureWidth = min(colorTexture.width, depthTexture.width)
        let textureHeight = min(colorTexture.height, depthTexture.height)
        let clampedX = max(Int(x), 0)
        let clampedY = max(Int(y), 0)
        let clampedMaxX = min(Int(x) + Int(width), textureWidth)
        let clampedMaxY = min(Int(y) + Int(height), textureHeight)
        if clampedX >= clampedMaxX || clampedY >= clampedMaxY {
            return
        }
        let scissorRect = MTLScissorRect(x: clampedX, y: clampedY, width: clampedMaxX - clampedX, height: clampedMaxY - clampedY)
        let fullRegion = clampedX == 0 && clampedY == 0 && clampedMaxX == textureWidth && clampedMaxY == textureHeight

        let renderPass = MTLRenderPassDescriptor()
        renderPass.colorAttachments[0].texture = colorTexture
        renderPass.colorAttachments[0].loadAction = fullRegion ? .clear : .load
        renderPass.colorAttachments[0].clearColor = makeClearColor(red: clearColorRed, green: clearColorGreen, blue: clearColorBlue, alpha: clearColorAlpha)
        renderPass.colorAttachments[0].storeAction = .store

        renderPass.depthAttachment.texture = depthTexture
        renderPass.depthAttachment.loadAction = fullRegion ? .clear : .load
        renderPass.depthAttachment.clearDepth = clearDepth
        renderPass.depthAttachment.storeAction = .store

        let depthFormat = depthTexture.pixelFormat
        if depthFormat == .depth24Unorm_stencil8 || depthFormat == .depth32Float_stencil8 {
            renderPass.stencilAttachment.texture = depthTexture
            renderPass.stencilAttachment.loadAction = .dontCare
            renderPass.stencilAttachment.storeAction = .dontCare
        }

        guard let encoder = trackedMakeRenderCommandEncoder(commandBuffer, descriptor: renderPass) else {
            return
        }

        if let globalFence {
            encoder.waitForFence(globalFence, before: .fragment)
        }

        if !fullRegion {
            guard
                let pipeline = ensureClearColorDepthPipeline(commandBuffer.device, colorTexture.pixelFormat, depthTexture.pixelFormat),
                let depthState = ensureDepthStencilState(device: commandBuffer.device, compareOp: MTLCompareFunction.always, writeDepth: true)
            else {
                trackedEndEncoding(encoder)
                return
            }
            encodeClearDraw(
                encoder: encoder,
                pipeline: pipeline,
                textureWidth: textureWidth,
                textureHeight: textureHeight,
                clearColor: SIMD4<Float>(clearColorRed, clearColorGreen, clearColorBlue, clearColorAlpha),
                scissorRect: scissorRect,
                depthState: depthState,
                clearDepth: clearDepth
            )
        }

        if let globalFence {
            encoder.updateFence(globalFence, after: .fragment)
        }

        trackedEndEncoding(encoder)
    }
}

@_cdecl("metallum_MTLRenderCommandEncoder_clearDraw")
public func metallum_MTLRenderCommandEncoder_clearDraw(
    _ encoder: MTLRenderCommandEncoder,
    _ colorTexture: MTLTexture?,
    _ depthTexture: MTLTexture?,
    _ viewportWidth: Double,
    _ viewportHeight: Double,
    _ clearColorEnabled: Int32,
    _ clearColorRed: Float,
    _ clearColorGreen: Float,
    _ clearColorBlue: Float,
    _ clearColorAlpha: Float,
    _ clearDepthEnabled: Int32,
    _ clearDepth: Double,
    _ x: Int32,
    _ y: Int32,
    _ width: Int32,
    _ height: Int32
) {
    autoreleasepool {
        guard let device = colorTexture?.device ?? depthTexture?.device else {
            return
        }
        let colorFormat = colorTexture?.pixelFormat ?? .invalid
        let depthFormat = depthTexture?.pixelFormat ?? .invalid
        let writeColor = clearColorEnabled != 0

        guard let pipeline = ensureClearColorDepthPipeline(device, colorFormat, depthFormat, writeColor) else {
            return
        }

        let depthState: MTLDepthStencilState?
        if depthFormat != .invalid {
            depthState = ensureDepthStencilState(device: device, compareOp: .always, writeDepth: clearDepthEnabled != 0)
        } else {
            depthState = nil
        }

        guard width > 0, height > 0 else {
            return
        }

        encodeClearDraw(
            encoder: encoder,
            pipeline: pipeline,
            textureWidth: Int(viewportWidth),
            textureHeight: Int(viewportHeight),
            clearColor: SIMD4<Float>(clearColorRed, clearColorGreen, clearColorBlue, clearColorAlpha),
            scissorRect: MTLScissorRect(x: Int(x), y: Int(y), width: Int(width), height: Int(height)),
            depthState: depthState,
            clearDepth: clearDepth
        )
    }
}
