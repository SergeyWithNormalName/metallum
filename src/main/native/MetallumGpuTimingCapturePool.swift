import Foundation
import Metal

/** Fixed timestamp slots; presentation probes are sampled once per four production tickets. */
final class MetallumGpuTimingCapturePool: @unchecked Sendable {
    struct Capture {
        let slot: Int
        fileprivate let sampleBuffer: MTLCounterSampleBuffer
        fileprivate let markerBuffer: MTLBuffer
        fileprivate let generation: UInt64
        fileprivate let startCpu: UInt64
        fileprivate let startGpu: UInt64
    }

    struct Resolved {
        private let timestamps: [UInt64]
        private let nanosecondsPerGpuTick: Double

        fileprivate init(timestamps: [UInt64], nanosecondsPerGpuTick: Double) {
            self.timestamps = timestamps
            self.nanosecondsPerGpuTick = nanosecondsPerGpuTick
        }

        struct PresenterBreakdown {
            let readyWaitNanoseconds: UInt64
            let executionNanoseconds: UInt64
            let midpointWaitNanoseconds: UInt64?
        }

        func durationNanoseconds(from startIndex: Int, to endIndex: Int) -> UInt64? {
            guard timestamps.indices.contains(startIndex),
                  timestamps.indices.contains(endIndex) else { return nil }
            let start = timestamps[startIndex]
            let end = timestamps[endIndex]
            guard start != 0, end != 0,
                  start != MTLCounterErrorValue, end != MTLCounterErrorValue,
                  end >= start,
                  nanosecondsPerGpuTick.isFinite,
                  nanosecondsPerGpuTick > 0 else { return nil }
            let nanoseconds = Double(end - start) * nanosecondsPerGpuTick
            guard nanoseconds.isFinite, nanoseconds >= 0,
                  nanoseconds < Double(UInt64.max) else { return nil }
            return UInt64(nanoseconds)
        }

        func presenterBreakdown(hasMidpointWait: Bool) -> PresenterBreakdown? {
            guard let readyWait = durationNanoseconds(from: 0, to: 1),
                  let execution = durationNanoseconds(from: 1, to: 2) else { return nil }
            if hasMidpointWait {
                guard let midpoint = durationNanoseconds(from: 2, to: 3) else { return nil }
                return PresenterBreakdown(
                    readyWaitNanoseconds: readyWait,
                    executionNanoseconds: execution,
                    midpointWaitNanoseconds: midpoint
                )
            }
            return PresenterBreakdown(
                readyWaitNanoseconds: readyWait,
                executionNanoseconds: execution,
                midpointWaitNanoseconds: nil
            )
        }
    }

    private struct Slot {
        let sampleBuffer: MTLCounterSampleBuffer
        let markerBuffer: MTLBuffer
        var inUse = false
        var generation: UInt64 = 0
    }

    private let device: MTLDevice
    private let lock = NSLock()
    private var slots: [Slot] = []
    static let slotCount = 8
    static let sampleCount = 8

    init(device: MTLDevice) {
        self.device = device
        guard device.supportsCounterSampling(.atStageBoundary),
              let counterSet = device.counterSets?.first(where: { set in
                  set.name == MTLCommonCounterSet.timestamp.rawValue
                      && set.counters.contains(where: {
                          $0.name == MTLCommonCounter.timestamp.rawValue
                      })
              }) else { return }

        for index in 0..<Self.slotCount {
            let descriptor = MTLCounterSampleBufferDescriptor()
            descriptor.counterSet = counterSet
            descriptor.label = "Metallum FI GPU timing slot \(index)"
            descriptor.storageMode = .shared
            descriptor.sampleCount = Self.sampleCount
            guard let sampleBuffer = try? device.makeCounterSampleBuffer(descriptor: descriptor),
                  let markerBuffer = device.makeBuffer(length: 4, options: .storageModePrivate) else {
                break
            }
            slots.append(Slot(sampleBuffer: sampleBuffer, markerBuffer: markerBuffer))
        }
    }

    func acquire() -> Capture? {
        lock.lock()
        guard let index = slots.firstIndex(where: { !$0.inUse }) else {
            lock.unlock()
            return nil
        }
        slots[index].inUse = true
        slots[index].generation &+= 1
        let generation = slots[index].generation
        let sampleBuffer = slots[index].sampleBuffer
        let markerBuffer = slots[index].markerBuffer
        lock.unlock()
        let timestamps = device.sampleTimestamps()
        return Capture(
            slot: index,
            sampleBuffer: sampleBuffer,
            markerBuffer: markerBuffer,
            generation: generation,
            startCpu: UInt64(timestamps.cpu),
            startGpu: UInt64(timestamps.gpu)
        )
    }

    func release(_ capture: Capture) {
        lock.lock()
        if slots.indices.contains(capture.slot),
           slots[capture.slot].inUse,
           slots[capture.slot].generation == capture.generation {
            slots[capture.slot].inUse = false
        }
        lock.unlock()
    }

    func releaseAfterAbandonedEncoding(_ capture: Capture) {
        release(capture)
    }

    func releaseAfterCommandBufferCompletion(_ capture: Capture, succeeded: Bool) {
        // A counter slot is a GPU resource, so both success and error completions
        // release it once the command buffer can no longer write its samples.
        _ = succeeded
        release(capture)
    }

    func releaseWhenCompleted(_ capture: Capture, on commandBuffer: MTLCommandBuffer) {
        commandBuffer.addCompletedHandler { [self] completed in
            releaseAfterCommandBufferCompletion(
                capture,
                succeeded: completed.status == .completed && completed.error == nil
            )
        }
    }

    static func rendererDurationExcludingReuseWait(
        rawDurationSeconds: Double,
        reuseWaitNanoseconds: UInt64
    ) -> Double? {
        guard rawDurationSeconds.isFinite, rawDurationSeconds > 0 else { return nil }
        let waitSeconds = Double(reuseWaitNanoseconds) / 1_000_000_000.0
        guard waitSeconds.isFinite else { return nil }
        return max(rawDurationSeconds - waitSeconds, 0.0)
    }

    /** Samples at the start or end of a tiny preallocated blit marker pass. */
    func encodeMarker(
        _ capture: Capture,
        commandBuffer: MTLCommandBuffer,
        sampleIndex: Int,
        atStart: Bool
    ) -> Bool {
        guard (0..<Self.sampleCount).contains(sampleIndex) else { return false }
        let descriptor = MTLBlitPassDescriptor()
        guard let attachment = descriptor.sampleBufferAttachments[0] else { return false }
        attachment.sampleBuffer = capture.sampleBuffer
        attachment.startOfEncoderSampleIndex = atStart ? sampleIndex : MTLCounterDontSample
        attachment.endOfEncoderSampleIndex = atStart ? MTLCounterDontSample : sampleIndex
        guard let encoder = commandBuffer.makeBlitCommandEncoder(descriptor: descriptor) else {
            return false
        }
        encoder.fill(
            buffer: capture.markerBuffer,
            range: 0..<capture.markerBuffer.length,
            value: UInt8(truncatingIfNeeded: sampleIndex)
        )
        encoder.endEncoding()
        return true
    }

    func resolve(_ capture: Capture) -> Resolved? {
        let completion = device.sampleTimestamps()
        let cpuSpan = UInt64(completion.cpu) &- capture.startCpu
        let gpuSpan = UInt64(completion.gpu) &- capture.startGpu
        guard cpuSpan > 0, gpuSpan > 0,
              let data = try? capture.sampleBuffer.resolveCounterRange(0..<Self.sampleCount) else {
            return nil
        }
        let timestamps = data.withUnsafeBytes { rawBytes in
            Array(rawBytes.bindMemory(to: MTLCounterResultTimestamp.self)
                .prefix(Self.sampleCount)
                .map(\.timestamp))
        }
        guard timestamps.count == Self.sampleCount else { return nil }
        return Resolved(
            timestamps: timestamps,
            nanosecondsPerGpuTick: Double(cpuSpan) / Double(gpuSpan)
        )
    }
}

