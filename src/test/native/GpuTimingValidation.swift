import Foundation
import Metal

private enum ValidationFailure: Error, CustomStringConvertible {
    case failed(String)

    var description: String {
        switch self {
        case .failed(let message): message
        }
    }
}

private func require(_ condition: @autoclosure () -> Bool, _ message: String) throws {
    if !condition() {
        throw ValidationFailure.failed(message)
    }
}

private func timestampSet(for device: MTLDevice) -> MTLCounterSet? {
    device.counterSets?.first(where: { set in
        set.name == MTLCommonCounterSet.timestamp.rawValue
            && set.counters.contains(where: { $0.name == MTLCommonCounter.timestamp.rawValue })
    })
}

private func attachRenderSamples(
    _ descriptor: MTLRenderPassDescriptor,
    buffer: MTLCounterSampleBuffer,
    start: Int,
    end: Int
) {
    let attachment = descriptor.sampleBufferAttachments[0]!
    attachment.sampleBuffer = buffer
    attachment.startOfVertexSampleIndex = start
    attachment.endOfVertexSampleIndex = MTLCounterDontSample
    attachment.startOfFragmentSampleIndex = MTLCounterDontSample
    attachment.endOfFragmentSampleIndex = end
}

private func attachComputeSamples(
    _ descriptor: MTLComputePassDescriptor,
    buffer: MTLCounterSampleBuffer,
    start: Int,
    end: Int
) {
    let attachment = descriptor.sampleBufferAttachments[0]!
    attachment.sampleBuffer = buffer
    attachment.startOfEncoderSampleIndex = start
    attachment.endOfEncoderSampleIndex = end
}

private func attachBlitSamples(
    _ descriptor: MTLBlitPassDescriptor,
    buffer: MTLCounterSampleBuffer,
    start: Int,
    end: Int
) {
    let attachment = descriptor.sampleBufferAttachments[0]!
    attachment.sampleBuffer = buffer
    attachment.startOfEncoderSampleIndex = start
    attachment.endOfEncoderSampleIndex = end
}

private func makeLibrary(device: MTLDevice) throws -> MTLLibrary {
    try device.makeLibrary(source: """
    #include <metal_stdlib>
    using namespace metal;

    vertex float4 timing_vs(uint vertexId [[vertex_id]]) {
      const float2 positions[3] = {
        float2(-1.0, -1.0), float2(3.0, -1.0), float2(-1.0, 3.0)
      };
      return float4(positions[vertexId], 0.0, 1.0);
    }

    fragment float4 timing_fs() {
      return float4(0.25, 0.5, 0.75, 1.0);
    }

    kernel void timing_cs(device uint* output [[buffer(0)]], uint index [[thread_position_in_grid]]) {
      output[index] = index * 1664525u + 1013904223u;
    }
    """, options: nil)
}

private func runPoolReuseAndReleaseValidation(
    device: MTLDevice,
    queue: MTLCommandQueue
) throws {
    let pool = MetallumGpuTimingCapturePool(device: device)
    var captures: [MetallumGpuTimingCapturePool.Capture] = []
    for _ in 0..<MetallumGpuTimingCapturePool.slotCount {
        guard let capture = pool.acquire() else {
            throw ValidationFailure.failed("production timing pool exhausted before all eight slots")
        }
        captures.append(capture)
    }
    try require(
        Set(captures.map(\.slot)).count == MetallumGpuTimingCapturePool.slotCount,
        "production timing pool leased one slot more than once"
    )
    try require(pool.acquire() == nil, "production timing pool exceeded its fixed capacity")

    let first = captures[0]
    let otherLeases = Array(captures.dropFirst())
    pool.release(first)
    guard let reused = pool.acquire() else {
        throw ValidationFailure.failed("released production timing slot was not reusable")
    }
    try require(reused.slot == first.slot, "production timing pool did not reuse the freed slot")
    pool.release(first)
    try require(pool.acquire() == nil, "stale completion released a newer production timing lease")
    pool.release(reused)
    for capture in otherLeases {
        pool.release(capture)
    }

    try validateRendererWaitSubtraction()
    try validateSampleBufferCanBeResolvedAndReused(pool: pool, device: device, queue: queue)
    try validateFailedCompletionReleasesSlot(pool: pool)
    try validateAbandonedEncodingReleasesSlot(pool: pool)
    try validateCommandBufferCompletionOwnsSlot(pool: pool, device: device, queue: queue)
    print("PASS production GPU timing pool: capacity, stale-release guard, sample reuse, failed completion, abandoned encoding, completion ownership")
}

private func validateRendererWaitSubtraction() throws {
    let corrected = MetallumGpuTimingCapturePool.rendererDurationExcludingReuseWait(
        rawDurationSeconds: 0.020,
        reuseWaitNanoseconds: 12_000_000
    )
    try require(corrected != nil && abs(corrected! - 0.008) < 0.000_001,
                "source ring wait was not subtracted from renderer execution")
    let clamped = MetallumGpuTimingCapturePool.rendererDurationExcludingReuseWait(
        rawDurationSeconds: 0.002,
        reuseWaitNanoseconds: 4_000_000
    )
    try require(clamped == 0.0, "source wait subtraction did not clamp an overrun to zero")
    try require(
        MetallumGpuTimingCapturePool.rendererDurationExcludingReuseWait(
            rawDurationSeconds: .nan,
            reuseWaitNanoseconds: 1
        ) == nil,
        "invalid source command-buffer time was accepted"
    )
    print("PASS production source ring-wait subtraction: 20.000 - 12.000 = 8.000 ms; overrun clamps to zero")
}

private func validateSampleBufferCanBeResolvedAndReused(
    pool: MetallumGpuTimingCapturePool,
    device: MTLDevice,
    queue: MTLCommandQueue
) throws {
    var reusedSlot: Int?
    for cycle in 0..<2 {
        guard let capture = pool.acquire(),
              let commandBuffer = queue.makeCommandBuffer(),
              let workBuffer = device.makeBuffer(length: 4096, options: .storageModePrivate) else {
            throw ValidationFailure.failed("failed to allocate production sample-buffer reuse validation resources")
        }
        if let reusedSlot {
            try require(capture.slot == reusedSlot, "sample-buffer reuse moved to an unexpected pool slot")
        } else {
            reusedSlot = capture.slot
        }
        defer { pool.releaseAfterAbandonedEncoding(capture) }
        commandBuffer.label = "Metallum production timing pool reuse cycle \(cycle)"
        try require(pool.encodeMarker(capture, commandBuffer: commandBuffer, sampleIndex: 0, atStart: false),
                    "failed to encode production start marker")
        guard let work = commandBuffer.makeBlitCommandEncoder() else {
            throw ValidationFailure.failed("failed to encode production timing reuse work")
        }
        work.fill(buffer: workBuffer, range: 0..<workBuffer.length, value: UInt8(cycle))
        work.endEncoding()
        try require(pool.encodeMarker(capture, commandBuffer: commandBuffer, sampleIndex: 1, atStart: true),
                    "failed to encode production end marker")
        commandBuffer.commit()
        commandBuffer.waitUntilCompleted()
        try require(commandBuffer.status == .completed,
                    "production sample-buffer reuse command failed: \(String(describing: commandBuffer.error))")
        guard let resolved = pool.resolve(capture),
              let executionNanoseconds = resolved.durationNanoseconds(from: 0, to: 1) else {
            throw ValidationFailure.failed("production sample buffer did not resolve after use")
        }
        try require(executionNanoseconds > 0, "resolved production sample-buffer work duration was zero")
        pool.release(capture)
        print("PASS production sample-buffer resolve/reuse cycle \(cycle + 1): slot \(capture.slot), \(executionNanoseconds) ns")
    }
}

private func validateFailedCompletionReleasesSlot(pool: MetallumGpuTimingCapturePool) throws {
    guard let capture = pool.acquire() else {
        throw ValidationFailure.failed("failed to lease timing slot for failed-completion validation")
    }
    let slot = capture.slot
    pool.releaseAfterCommandBufferCompletion(capture, succeeded: false)
    guard let next = pool.acquire() else {
        throw ValidationFailure.failed("failed command-buffer completion leaked a timing slot")
    }
    try require(next.slot == slot, "failed command-buffer completion did not release its slot")
    pool.release(next)
}

private func validateAbandonedEncodingReleasesSlot(pool: MetallumGpuTimingCapturePool) throws {
    guard let capture = pool.acquire() else {
        throw ValidationFailure.failed("failed to lease timing slot for abandoned-encoding validation")
    }
    let slot = capture.slot
    pool.releaseAfterAbandonedEncoding(capture)
    guard let next = pool.acquire() else {
        throw ValidationFailure.failed("uncommitted encoding failure leaked a timing slot")
    }
    try require(next.slot == slot, "abandoned encoding did not release its timing slot")
    pool.release(next)
}

private func validateCommandBufferCompletionOwnsSlot(
    pool: MetallumGpuTimingCapturePool,
    device: MTLDevice,
    queue: MTLCommandQueue
) throws {
    guard let capture = pool.acquire(),
          let event = device.makeSharedEvent(),
          let commandBuffer = queue.makeCommandBuffer() else {
        throw ValidationFailure.failed("failed to allocate completion-ownership validation resources")
    }
    event.signaledValue = 0
    commandBuffer.encodeWaitForEvent(event, value: 1)
    pool.releaseWhenCompleted(capture, on: commandBuffer)
    DispatchQueue.global(qos: .userInitiated).asyncAfter(deadline: .now() + .milliseconds(100)) {
        event.signaledValue = 1
    }
    commandBuffer.commit()
    var otherLeases: [MetallumGpuTimingCapturePool.Capture] = []
    for _ in 0..<(MetallumGpuTimingCapturePool.slotCount - 1) {
        guard let other = pool.acquire() else {
            throw ValidationFailure.failed("completion-owned timing slot was released before GPU completion")
        }
        otherLeases.append(other)
    }
    try require(pool.acquire() == nil, "completion-owned timing slot was available while its command buffer waited")
    commandBuffer.waitUntilCompleted()
    try require(commandBuffer.status == .completed,
                "completion ownership command failed: \(String(describing: commandBuffer.error))")
    guard let released = pool.acquire() else {
        throw ValidationFailure.failed("GPU completion handler did not release its timing slot")
    }
    try require(released.slot == capture.slot, "completion callback released a different timing slot")
    pool.release(released)
    for other in otherLeases {
        pool.releaseAfterAbandonedEncoding(other)
    }
}

private func runEventWaitSeparationValidation(
    device: MTLDevice,
    queue: MTLCommandQueue,
    counterSet: MTLCounterSet
) throws {
    _ = counterSet
    let pool = MetallumGpuTimingCapturePool(device: device)
    guard let capture = pool.acquire(),
          let workBuffer = device.makeBuffer(length: 4096, options: .storageModePrivate),
          let readyEvent = device.makeSharedEvent(),
          let midpointEvent = device.makeSharedEvent(),
          let commandBuffer = queue.makeCommandBuffer() else {
        throw ValidationFailure.failed("failed to allocate production presenter timing resources")
    }
    defer { pool.releaseAfterAbandonedEncoding(capture) }
    commandBuffer.label = "Metallum production presenter wait/execution split validation"
    readyEvent.signaledValue = 0
    midpointEvent.signaledValue = 0

    try require(pool.encodeMarker(capture, commandBuffer: commandBuffer, sampleIndex: 0, atStart: false),
                "failed to encode producer-ready wait start marker")
    commandBuffer.encodeWaitForEvent(readyEvent, value: 1)
    try require(pool.encodeMarker(capture, commandBuffer: commandBuffer, sampleIndex: 1, atStart: true),
                "failed to encode producer-ready wait end marker")
    guard let composite = commandBuffer.makeBlitCommandEncoder() else {
        throw ValidationFailure.failed("failed to encode presenter composite work")
    }
    composite.fill(buffer: workBuffer, range: 0..<workBuffer.length, value: 0x5a)
    composite.endEncoding()
    try require(pool.encodeMarker(capture, commandBuffer: commandBuffer, sampleIndex: 2, atStart: true),
                "failed to encode presenter execution end marker")
    commandBuffer.encodeWaitForEvent(midpointEvent, value: 1)
    try require(pool.encodeMarker(capture, commandBuffer: commandBuffer, sampleIndex: 3, atStart: true),
                "failed to encode midpoint wait end marker")
    guard let postGate = commandBuffer.makeBlitCommandEncoder() else {
        throw ValidationFailure.failed("failed to encode post-midpoint presenter work")
    }
    postGate.fill(buffer: workBuffer, range: 0..<workBuffer.length, value: 0xa5)
    postGate.endEncoding()

    DispatchQueue.global(qos: .userInitiated).asyncAfter(deadline: .now() + .milliseconds(35)) {
        readyEvent.signaledValue = 1
        DispatchQueue.global(qos: .userInitiated).asyncAfter(deadline: .now() + .milliseconds(35)) {
            midpointEvent.signaledValue = 1
        }
    }
    let startTimes = device.sampleTimestamps()
    commandBuffer.commit()
    commandBuffer.waitUntilCompleted()
    try require(commandBuffer.status == .completed,
                "presenter wait-split command failed: \(String(describing: commandBuffer.error))")
    let finalTimes = device.sampleTimestamps()
    guard let resolved = pool.resolve(capture),
          let breakdown = resolved.presenterBreakdown(hasMidpointWait: true) else {
        throw ValidationFailure.failed("production presenter timing markers could not be resolved")
    }
    let cpuSpan = UInt64(finalTimes.cpu) &- UInt64(startTimes.cpu)
    let gpuSpan = UInt64(finalTimes.gpu) &- UInt64(startTimes.gpu)
    try require(cpuSpan > 0 && gpuSpan > 0, "presenter timing calibration span is invalid")
    let scale = Double(cpuSpan) / Double(gpuSpan)
    let waitMilliseconds = Double(breakdown.readyWaitNanoseconds) / 1_000_000.0
    let executionMilliseconds = Double(breakdown.executionNanoseconds) / 1_000_000.0
    let midpointMilliseconds = Double(breakdown.midpointWaitNanoseconds ?? 0) / 1_000_000.0
    let fullSpanMilliseconds = (commandBuffer.gpuEndTime - commandBuffer.gpuStartTime) * 1_000.0
    try require(waitMilliseconds >= 20.0, "production marker did not capture the producer-ready event wait")
    try require(midpointMilliseconds >= 20.0, "production marker did not capture the midpoint gate wait")
    try require(executionMilliseconds > 0.0 && executionMilliseconds < 10.0,
                "production presenter execution sample is outside the expected short range")
    try require(fullSpanMilliseconds >= 40.0,
                "full command-buffer duration did not include both delayed event waits")
    let gpuCounterSpanMilliseconds = Double(gpuSpan) * scale / 1_000_000.0
    print(String(
        format: "PASS production presenter split: ready wait %.3f ms, execution %.3f ms, midpoint wait %.3f ms, full span %.3f ms (calibration %.3f ms)",
        waitMilliseconds,
        executionMilliseconds,
        midpointMilliseconds,
        fullSpanMilliseconds,
        gpuCounterSpanMilliseconds
    ))
}

private func runValidation() throws {
    guard let device = MTLCreateSystemDefaultDevice() else {
        print("SKIP GPU timing validation: no Metal device")
        return
    }
    guard device.supportsCounterSampling(.atStageBoundary),
          let counterSet = timestampSet(for: device) else {
        print("SKIP GPU timing validation: timestamp stage sampling is unsupported")
        return
    }
    let sampleDescriptor = MTLCounterSampleBufferDescriptor()
    sampleDescriptor.counterSet = counterSet
    sampleDescriptor.label = "Metallum GPU timing validation"
    sampleDescriptor.storageMode = .shared
    sampleDescriptor.sampleCount = 8
    let sampleBuffer = try device.makeCounterSampleBuffer(descriptor: sampleDescriptor)

    guard let queue = device.makeCommandQueue(), let commandBuffer = queue.makeCommandBuffer() else {
        throw ValidationFailure.failed("failed to create Metal command queue/buffer")
    }
    commandBuffer.label = "Metallum GPU timing validation"
    let startTimes = device.sampleTimestamps()

    let library = try makeLibrary(device: device)
    guard let vertex = library.makeFunction(name: "timing_vs"),
          let fragment = library.makeFunction(name: "timing_fs"),
          let compute = library.makeFunction(name: "timing_cs") else {
        throw ValidationFailure.failed("failed to load timing validation functions")
    }
    let renderPipelineDescriptor = MTLRenderPipelineDescriptor()
    renderPipelineDescriptor.vertexFunction = vertex
    renderPipelineDescriptor.fragmentFunction = fragment
    renderPipelineDescriptor.colorAttachments[0].pixelFormat = .rgba8Unorm
    let renderPipeline = try device.makeRenderPipelineState(descriptor: renderPipelineDescriptor)
    let computePipeline = try device.makeComputePipelineState(function: compute)

    let textureDescriptor = MTLTextureDescriptor.texture2DDescriptor(
        pixelFormat: .rgba8Unorm,
        width: 1024,
        height: 1024,
        mipmapped: false
    )
    textureDescriptor.storageMode = .private
    textureDescriptor.usage = [.renderTarget]
    guard let target = device.makeTexture(descriptor: textureDescriptor) else {
        throw ValidationFailure.failed("failed to allocate timing render target")
    }
    let renderPass = MTLRenderPassDescriptor()
    renderPass.colorAttachments[0].texture = target
    renderPass.colorAttachments[0].loadAction = .dontCare
    renderPass.colorAttachments[0].storeAction = .store
    attachRenderSamples(renderPass, buffer: sampleBuffer, start: 0, end: 1)
    guard let render = commandBuffer.makeRenderCommandEncoder(descriptor: renderPass) else {
        throw ValidationFailure.failed("failed to create timestamped render pass")
    }
    render.setRenderPipelineState(renderPipeline)
    render.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
    render.endEncoding()

    let elementCount = 1_048_576
    guard let workBuffer = device.makeBuffer(
        length: elementCount * MemoryLayout<UInt32>.stride,
        options: .storageModePrivate
    ) else {
        throw ValidationFailure.failed("failed to allocate timing work buffer")
    }
    let computePass = MTLComputePassDescriptor()
    attachComputeSamples(computePass, buffer: sampleBuffer, start: 2, end: 3)
    guard let computeEncoder = commandBuffer.makeComputeCommandEncoder(descriptor: computePass) else {
        throw ValidationFailure.failed("failed to create timestamped compute pass")
    }
    computeEncoder.setComputePipelineState(computePipeline)
    computeEncoder.setBuffer(workBuffer, offset: 0, index: 0)
    computeEncoder.dispatchThreads(
        MTLSize(width: elementCount, height: 1, depth: 1),
        threadsPerThreadgroup: MTLSize(width: computePipeline.threadExecutionWidth, height: 1, depth: 1)
    )
    computeEncoder.endEncoding()

    let blitPass = MTLBlitPassDescriptor()
    attachBlitSamples(blitPass, buffer: sampleBuffer, start: 4, end: 5)
    guard let blit = commandBuffer.makeBlitCommandEncoder(descriptor: blitPass) else {
        throw ValidationFailure.failed("failed to create timestamped blit pass")
    }
    blit.fill(buffer: workBuffer, range: 0..<workBuffer.length, value: 0x5a)
    blit.endEncoding()

    let markerStartPass = MTLBlitPassDescriptor()
    let markerStartAttachment = markerStartPass.sampleBufferAttachments[0]!
    markerStartAttachment.sampleBuffer = sampleBuffer
    markerStartAttachment.startOfEncoderSampleIndex = MTLCounterDontSample
    markerStartAttachment.endOfEncoderSampleIndex = 6
    guard let markerStart = commandBuffer.makeBlitCommandEncoder(descriptor: markerStartPass) else {
        throw ValidationFailure.failed("failed to create MetalFX-style start marker")
    }
    markerStart.fill(buffer: workBuffer, range: 0..<4, value: 0)
    markerStart.endEncoding()

    guard let externalWork = commandBuffer.makeBlitCommandEncoder() else {
        throw ValidationFailure.failed("failed to create external marker work pass")
    }
    externalWork.fill(buffer: workBuffer, range: 0..<workBuffer.length, value: 0xa5)
    externalWork.endEncoding()

    let markerEndPass = MTLBlitPassDescriptor()
    let markerEndAttachment = markerEndPass.sampleBufferAttachments[0]!
    markerEndAttachment.sampleBuffer = sampleBuffer
    markerEndAttachment.startOfEncoderSampleIndex = 7
    markerEndAttachment.endOfEncoderSampleIndex = MTLCounterDontSample
    guard let markerEnd = commandBuffer.makeBlitCommandEncoder(descriptor: markerEndPass) else {
        throw ValidationFailure.failed("failed to create MetalFX-style end marker")
    }
    markerEnd.fill(buffer: workBuffer, range: 0..<4, value: 1)
    markerEnd.endEncoding()

    commandBuffer.commit()
    commandBuffer.waitUntilCompleted()
    try require(commandBuffer.status == .completed, "timing validation command buffer failed: \(String(describing: commandBuffer.error))")
    let finalTimes = device.sampleTimestamps()
    guard let resolved = try sampleBuffer.resolveCounterRange(0..<8) else {
        throw ValidationFailure.failed("failed to resolve timestamp samples")
    }
    try require(resolved.count >= 8 * MemoryLayout<MTLCounterResultTimestamp>.stride, "resolved timestamp data is too short")

    let timestamps = resolved.withUnsafeBytes { rawBytes in
        Array(rawBytes.bindMemory(to: MTLCounterResultTimestamp.self).prefix(8).map(\.timestamp))
    }
    for (index, timestamp) in timestamps.enumerated() {
        try require(timestamp != 0, "timestamp \(index) is zero")
        try require(timestamp != MTLCounterErrorValue, "timestamp \(index) contains MTLCounterErrorValue")
    }
    for pairStart in stride(from: 0, to: 6, by: 2) {
        try require(timestamps[pairStart + 1] > timestamps[pairStart], "timestamp pair \(pairStart / 2) is not positive")
    }
    try require(timestamps[7] > timestamps[6], "cross-pass external interval is not positive")

    let cpuSpan = Double(UInt64(finalTimes.cpu) - UInt64(startTimes.cpu))
    let gpuSpan = Double(UInt64(finalTimes.gpu) - UInt64(startTimes.gpu))
    try require(cpuSpan > 0.0 && gpuSpan > 0.0, "timestamp calibration span is invalid")
    let durations = stride(from: 0, to: 6, by: 2).map { index in
        Double(timestamps[index + 1] - timestamps[index]) / gpuSpan * cpuSpan
    }
    let externalDuration = Double(timestamps[7] - timestamps[6]) / gpuSpan * cpuSpan
    try require(durations.allSatisfy { $0.isFinite && $0 > 0.0 }, "calibrated GPU durations are invalid")
    try require(externalDuration.isFinite && externalDuration > 0.0, "calibrated external GPU duration is invalid")
    print(String(
        format: "PASS GPU counter samples: render %.3f ms, compute %.3f ms, blit %.3f ms, external %.3f ms",
        durations[0] / 1_000_000.0,
        durations[1] / 1_000_000.0,
        durations[2] / 1_000_000.0,
        externalDuration / 1_000_000.0
    ))
    try runPoolReuseAndReleaseValidation(device: device, queue: queue)
    try runEventWaitSeparationValidation(device: device, queue: queue, counterSet: counterSet)
}

@main
private enum GpuTimingValidation {
    static func main() {
        do {
            try runValidation()
        } catch {
            fputs("FAIL GPU timing validation: \(error)\n", stderr)
            exit(1)
        }
    }
}
