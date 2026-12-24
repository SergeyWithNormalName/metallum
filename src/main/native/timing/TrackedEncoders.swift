import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

@inline(__always)
func trackedMakeRenderCommandEncoder(
    _ commandBuffer: MTLCommandBuffer,
    descriptor: MTLRenderPassDescriptor
) -> MTLRenderCommandEncoder? {
    guard let stats = NativeState.gpuTimingStats else {
        return commandBuffer.makeRenderCommandEncoder(descriptor: descriptor)
    }
    guard let encoder = commandBuffer.makeRenderCommandEncoder(descriptor: descriptor) else {
        return nil
    }
    stats.recordEncoder(encoder, commandBuffer: commandBuffer, kind: .render)
    return encoder
}

@inline(__always)
func trackedMakeComputeCommandEncoder(
    _ commandBuffer: MTLCommandBuffer,
    descriptor: MTLComputePassDescriptor
) -> MTLComputeCommandEncoder? {
    guard let stats = NativeState.gpuTimingStats else {
        return commandBuffer.makeComputeCommandEncoder(descriptor: descriptor)
    }
    guard let encoder = commandBuffer.makeComputeCommandEncoder(descriptor: descriptor) else {
        return nil
    }
    stats.recordEncoder(encoder, commandBuffer: commandBuffer, kind: .compute)
    return encoder
}

@inline(__always)
func trackedMakeBlitCommandEncoder(
    _ commandBuffer: MTLCommandBuffer,
    descriptor: MTLBlitPassDescriptor
) -> MTLBlitCommandEncoder? {
    guard let stats = NativeState.gpuTimingStats else {
        return commandBuffer.makeBlitCommandEncoder(descriptor: descriptor)
    }
    guard let encoder = commandBuffer.makeBlitCommandEncoder(descriptor: descriptor) else {
        return nil
    }
    stats.recordEncoder(encoder, commandBuffer: commandBuffer, kind: .blit)
    return encoder
}

@inline(__always)
func trackedMakeBlitCommandEncoder(
    _ commandBuffer: MTLCommandBuffer
) -> MTLBlitCommandEncoder? {
    guard let stats = NativeState.gpuTimingStats else {
        return commandBuffer.makeBlitCommandEncoder()
    }
    guard let encoder = commandBuffer.makeBlitCommandEncoder() else {
        return nil
    }
    stats.recordEncoder(encoder, commandBuffer: commandBuffer, kind: .blit)
    return encoder
}

@inline(__always)
func trackedEndEncoding(_ encoder: MTLCommandEncoder) {
    guard let stats = NativeState.gpuTimingStats else {
        encoder.endEncoding()
        return
    }
    stats.finishEncoder(encoder)
    encoder.endEncoding()
}

@inline(__always)
func trackWorkloadCopy(
    _ encoder: MTLBlitCommandEncoder,
    source: MTLResource,
    destination: MTLResource,
    bytes: UInt64?
) {
    guard let stats = NativeState.gpuTimingStats else { return }
    stats.recordCopy(
        encoder,
        sourceStorageMode: source.storageMode,
        destinationStorageMode: destination.storageMode,
        bytes: bytes.map { Int($0) }
    )
}

@inline(__always)
func trackBufferAllocation(_ buffer: MTLBuffer) {
    guard let stats = NativeState.gpuTimingStats else { return }
    stats.recordBufferAllocation(buffer.allocatedSize)
}

@inline(__always)
func trackTextureAllocation(_ texture: MTLTexture) {
    guard let stats = NativeState.gpuTimingStats else { return }
    stats.recordTextureAllocation(texture.allocatedSize)
}

func attachGpuTiming(
    _ descriptor: MTLRenderPassDescriptor,
    commandBuffer: MTLCommandBuffer,
    stage: MetallumGpuTimingStage?
) {
    guard let stage,
          let frame = MetallumGpuTimingCoordinator.shared.frame(for: commandBuffer) else {
        return
    }
    frame.attachRender(descriptor, stage: stage)
}

func attachGpuTiming(
    _ descriptor: MTLComputePassDescriptor,
    commandBuffer: MTLCommandBuffer,
    stage: MetallumGpuTimingStage
) {
    MetallumGpuTimingCoordinator.shared.frame(for: commandBuffer)?.attachCompute(descriptor, stage: stage)
}

func attachGpuTiming(
    _ descriptor: MTLBlitPassDescriptor,
    commandBuffer: MTLCommandBuffer,
    stage: MetallumGpuTimingStage
) {
    MetallumGpuTimingCoordinator.shared.frame(for: commandBuffer)?.attachBlit(descriptor, stage: stage)
}

struct MetallumGpuExternalTimingToken {
    let frame: MetallumGpuCounterFrame
    let event: MetallumGpuTimingEvent
}

func beginExternalGpuTiming(
    commandBuffer: MTLCommandBuffer,
    stage: MetallumGpuTimingStage,
    fence: MTLFence?
) -> MetallumGpuExternalTimingToken? {
    guard let frame = MetallumGpuTimingCoordinator.shared.frame(for: commandBuffer),
          let event = frame.allocateExternalEvent(stage) else {
        return nil
    }
    let descriptor = MTLBlitPassDescriptor()
    frame.attachExternalStart(descriptor, event: event)
    guard let encoder = trackedMakeBlitCommandEncoder(commandBuffer, descriptor: descriptor) else {
        return nil
    }
    encoder.label = "Metallum \(stage.reportName) timing start"
    if let fence {
        encoder.waitForFence(fence)
    }
    encoder.fill(buffer: frame.markerBuffer, range: 0..<MemoryLayout<UInt32>.stride, value: 0)
    if let fence {
        encoder.updateFence(fence)
    }
    trackedEndEncoding(encoder)
    return MetallumGpuExternalTimingToken(frame: frame, event: event)
}

func endExternalGpuTiming(
    _ token: MetallumGpuExternalTimingToken?,
    commandBuffer: MTLCommandBuffer,
    fence: MTLFence?
) {
    guard let token else { return }
    let descriptor = MTLBlitPassDescriptor()
    token.frame.attachExternalEnd(descriptor, event: token.event)
    guard let encoder = trackedMakeBlitCommandEncoder(commandBuffer, descriptor: descriptor) else {
        return
    }
    encoder.label = "Metallum \(token.event.stage.reportName) timing end"
    if let fence {
        encoder.waitForFence(fence)
    }
    encoder.fill(buffer: token.frame.markerBuffer, range: 0..<MemoryLayout<UInt32>.stride, value: 1)
    if let fence {
        encoder.updateFence(fence)
    }
    trackedEndEncoding(encoder)
}

func completeGpuTiming(
    commandBuffer: MTLCommandBuffer,
    completion: MetallumGpuTimingCompletion,
    stats: MetallumGpuTimingStats
) {
    stats.record(
        commandBuffer,
        completion: completion,
        snapshot: completion.frame?.resolve()
    )
}
