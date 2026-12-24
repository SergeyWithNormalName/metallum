import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

struct MetallumEntityMotionUniforms {
    var previousFromCurrentView: simd_float4x4
    var currentUnjitteredProjection: simd_float4x4
    var previousUnjitteredProjection: simd_float4x4
    var currentJitteredProjection: simd_float4x4
    var renderExtent: SIMD2<Float>
    var alphaCutoff: Float
    var isDiscontinuous: UInt32
}

public struct MetallumEntityVelocityPacket {
    public var vertexBufferHandle: UInt64
    public var vertexBufferOffset: UInt64
    public var vertexLayoutId: Int32
    public var vertexStride: Int32
    public var indexBufferHandle: UInt64
    public var indexType: Int32
    public var indexByteOffset: UInt64
    public var primitiveType: Int32
    public var indexCount: Int32
    public var baseVertex: Int32
    public var instanceCount: Int32
    public var baseInstance: Int32
    public var winding: Int32
    public var cullMode: Int32
    public var depthBias: Float
    public var slopeScale: Float
    public var clamp: Float
    public var textureHandle: UInt64
    public var samplerHandle: UInt64
    public var alphaCutoff: Float
    public var useAlphaTest: Int32
    public var uuidMost: UInt64
    public var uuidLeast: UInt64
    public var entityId: Int32
    public var isDiscontinuous: Int32
    public var previousFromCurrentView: simd_float4x4
    public var currentUnjitteredProjection: simd_float4x4
    public var previousUnjitteredProjection: simd_float4x4
    public var frameId: UInt64
    public var rendererGeneration: UInt64
    public var inFlightSlot: Int32
}

@_cdecl("metallum_commit_entity_velocity_replay")
public func metallum_commit_entity_velocity_replay(
    _ commandBuffer: MTLCommandBuffer,
    _ depthTexture: MTLTexture,
    _ motionTexture: MTLTexture,
    _ reactiveTexture: MTLTexture,
    _ classificationTexture: MTLTexture?,
    _ packetsPointer: UnsafeRawPointer?,
    _ packetCount: Int32
) -> Int32 {
    guard let packetsPointer, packetCount > 0 else { return 0 }
    guard let frame = NativeState.rendererFrameState.snapshot() else { return 0 }
    let renderWidth = Int(frame.renderWidth)
    let renderHeight = Int(frame.renderHeight)
    let displayWidth = Int(frame.displayWidth)
    let displayHeight = Int(frame.displayHeight)
    let replayDepth: MTLTexture
    if depthTexture.width == motionTexture.width && depthTexture.height == motionTexture.height {
        replayDepth = depthTexture
    } else {
        let key = TemporalDepthResourceKey(
            deviceAddress: objectAddress(commandBuffer.device),
            width: displayWidth,
            height: displayHeight
        )
        guard let dynamicDepth = NativeState.temporalInputDepths[key],
              dynamicDepth.texture.width == motionTexture.width,
              dynamicDepth.texture.height == motionTexture.height else {
            return -2
        }
        replayDepth = dynamicDepth.texture
    }
    guard renderWidth <= motionTexture.width,
          renderHeight <= motionTexture.height,
          motionTexture.width == reactiveTexture.width,
          motionTexture.height == reactiveTexture.height,
          replayDepth.width == motionTexture.width,
          replayDepth.height == motionTexture.height,
          replayDepth.pixelFormat == .depth32Float,
          objectAddress(replayDepth.device) == objectAddress(commandBuffer.device),
          objectAddress(motionTexture.device) == objectAddress(commandBuffer.device),
          objectAddress(reactiveTexture.device) == objectAddress(commandBuffer.device),
          classificationTexture == nil
            || (classificationTexture!.width == motionTexture.width
                && classificationTexture!.height == motionTexture.height
                && objectAddress(classificationTexture!.device) == objectAddress(commandBuffer.device)) else {
        return -2
    }

    let device = replayDepth.device

    let pass = MTLRenderPassDescriptor()
    pass.colorAttachments[0].texture = motionTexture
    pass.colorAttachments[0].loadAction = .load
    pass.colorAttachments[0].storeAction = .store

    pass.colorAttachments[1].texture = reactiveTexture
    pass.colorAttachments[1].loadAction = .load
    pass.colorAttachments[1].storeAction = .store

    if let classificationTexture {
        pass.colorAttachments[2].texture = classificationTexture
        pass.colorAttachments[2].loadAction = .load
        pass.colorAttachments[2].storeAction = .store
    }

    pass.depthAttachment.texture = replayDepth
    pass.depthAttachment.loadAction = .load
    pass.depthAttachment.storeAction = .store

    attachGpuTiming(pass, commandBuffer: commandBuffer, stage: .temporalEntityReplay)
    guard let encoder = commandBuffer.makeRenderCommandEncoder(descriptor: pass) else { return -4 }
    encoder.label = "Metallum T1B.3 entity velocity replay pass"

    encoder.setViewport(MTLViewport(
        originX: 0, originY: 0,
        width: Double(renderWidth),
        height: Double(renderHeight),
        znear: 0, zfar: 1
    ))
    encoder.setScissorRect(MTLScissorRect(
        x: 0, y: 0,
        width: renderWidth,
        height: renderHeight
    ))

    guard let depthState = ensureDepthStencilState(
        device: device,
        compareOp: .equal,
        writeDepth: false
    ) else { return -5 }
    encoder.setDepthStencilState(depthState)

    let boundPackets = packetsPointer.bindMemory(to: MetallumEntityVelocityPacket.self, capacity: Int(packetCount))
    let packets = UnsafeBufferPointer(start: boundPackets, count: Int(packetCount))
    for packet in packets {
        guard packet.vertexBufferHandle != 0, packet.indexBufferHandle != 0, packet.indexCount > 0 else { continue }

        let mtlWinding: MTLWinding = (packet.winding == 1) ? .counterClockwise : .clockwise
        let mtlCullMode: MTLCullMode = (packet.cullMode == 1) ? .front : ((packet.cullMode == 2) ? .back : .none)
        encoder.setFrontFacing(mtlWinding)
        encoder.setCullMode(mtlCullMode)
        encoder.setDepthBias(packet.depthBias, slopeScale: packet.slopeScale, clamp: packet.clamp)

        guard let vertexBufferPointer = UnsafeMutableRawPointer(
                  bitPattern: UInt(packet.vertexBufferHandle)
              ),
              let indexBufferPointer = UnsafeMutableRawPointer(
                  bitPattern: UInt(packet.indexBufferHandle)
              ),
              let vertexBuffer = MetallumBufferHandleRegistry.shared.resolveForEncoding(
                  vertexBufferPointer
              ),
              let indexBuffer = MetallumBufferHandleRegistry.shared.resolveForEncoding(
                  indexBufferPointer
              ) else {
            encoder.endEncoding()
            return -6
        }
        encoder.setVertexBuffer(vertexBuffer, offset: Int(packet.vertexBufferOffset), index: 0)

        var uniforms = MetallumEntityMotionUniforms(
            previousFromCurrentView: packet.previousFromCurrentView,
            currentUnjitteredProjection: packet.currentUnjitteredProjection,
            previousUnjitteredProjection: packet.previousUnjitteredProjection,
            currentJitteredProjection: packet.currentUnjitteredProjection,
            renderExtent: SIMD2<Float>(Float(renderWidth), Float(renderHeight)),
            alphaCutoff: packet.alphaCutoff,
            isDiscontinuous: UInt32(packet.isDiscontinuous)
        )
        encoder.setVertexBytes(&uniforms, length: MemoryLayout<MetallumEntityMotionUniforms>.stride, index: 1)
        encoder.setFragmentBytes(&uniforms, length: MemoryLayout<MetallumEntityMotionUniforms>.stride, index: 1)

        let mtlIndexType: MTLIndexType = (packet.indexType == 1) ? .uint32 : .uint16
        let mtlPrimitiveType: MTLPrimitiveType = (packet.primitiveType == 1) ? .triangleStrip : .triangle

        encoder.drawIndexedPrimitives(
            type: mtlPrimitiveType,
            indexCount: Int(packet.indexCount),
            indexType: mtlIndexType,
            indexBuffer: indexBuffer,
            indexBufferOffset: Int(packet.indexByteOffset),
            instanceCount: max(1, Int(packet.instanceCount)),
            baseVertex: Int(packet.baseVertex),
            baseInstance: Int(packet.baseInstance)
        )
    }

    encoder.endEncoding()
    return 1
}
