import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

/**
 * Minimal production feedback channel for Dynamic Resolution Scaling.
 *
 * This deliberately does not reuse the optional benchmark timing collector:
 * DRS and the HUD need the completion time of a real frame in ordinary
 * gameplay. When FI owns the drawable, its real producer supplies the time.
 */
final class MetallumDrsFrameTiming: @unchecked Sendable {
    static let shared = MetallumDrsFrameTiming()

    private let lock = NSLock()
    private var presentedCommandBuffers: Set<UInt> = []
    private var latestCompletedFrameSeconds = 0.0

    func markPresented(_ commandBuffer: MTLCommandBuffer) {
        lock.lock()
        presentedCommandBuffers.insert(objectAddress(commandBuffer))
        lock.unlock()
    }

    func complete(_ commandBuffer: MTLCommandBuffer) {
        let commandBufferKey = objectAddress(commandBuffer)
        lock.lock()
        let wasPresented = presentedCommandBuffers.remove(commandBufferKey) != nil
        lock.unlock()
        guard wasPresented, commandBuffer.status == .completed else { return }

        recordSourceDuration(commandBuffer.gpuEndTime - commandBuffer.gpuStartTime)
    }

    func recordSourceDuration(_ duration: Double) {
        guard duration.isFinite, duration > 0.0 else { return }
        lock.lock()
        latestCompletedFrameSeconds = duration
        lock.unlock()
    }

    func consumeCompletedFrameTimeSeconds() -> Double {
        lock.lock()
        let sample = latestCompletedFrameSeconds
        latestCompletedFrameSeconds = 0.0
        lock.unlock()
        return sample
    }
}

/** Supplies the real renderer cost when FI owns presentation in a separate command buffer. */
func metallumRecordManagedSourceGpuTime(_ duration: Double) {
    MetallumDrsFrameTiming.shared.recordSourceDuration(duration)
}

func addGpuTimingCompletionHandler(
    to commandBuffer: MTLCommandBuffer,
    signal semaphore: DispatchSemaphore? = nil
) {
    if let stats = NativeState.gpuTimingStats {
        let completion = MetallumGpuTimingCoordinator.shared.take(commandBuffer)
        stats.beginTimingCallback(completion.benchmarkContext)
        commandBuffer.addCompletedHandler { [stats] completed in
            defer { stats.finishTimingCallback(completion.benchmarkContext) }
            semaphore?.signal()
            MetallumDrsFrameTiming.shared.complete(completed)
            completeGpuTiming(commandBuffer: completed, completion: completion, stats: stats)
        }
    } else {
        commandBuffer.addCompletedHandler { completed in
            MetallumDrsFrameTiming.shared.complete(completed)
            if completed.status == .error {
                NSLog(
                    "[metallum] Metal command buffer failed (%@): %@",
                    completed.label ?? "unlabeled",
                    String(describing: completed.error)
                )
            }
            semaphore?.signal()
        }
    }
}

/**
 * FI owns its presenting command buffer and bypasses the Java surface hook.
 * Keep the timing report at one sample per real source. Generated drawable
 * cadence is recorded independently by the scheduler's presented callback.
 */
func metallum_recordManagedRealPresentationTiming(
    _ commandBuffer: MTLCommandBuffer,
    renderWidth: Int,
    renderHeight: Int,
    displayWidth: Int,
    displayHeight: Int,
    outputMode: Int32,
    sourceEncoding: Int32,
    diagnosticPattern: Bool,
    hdrStrength: Float,
    bloomStrength: Float,
    currentHeadroom: Float,
    displaySyncEnabled: Bool
) {
    guard NativeState.gpuTimingStats != nil else { return }
    let timing = MetallumGpuTimingCoordinator.shared
    // The separate FI presenter has already encoded its own timing markers.
    timing.register(commandBuffer, collectDetailedStages: false)
    timing.markPresented(
        commandBuffer,
        renderWidth: renderWidth,
        renderHeight: renderHeight,
        displayWidth: displayWidth,
        displayHeight: displayHeight,
        outputMode: outputMode,
        sourceEncoding: sourceEncoding,
        diagnosticPattern: diagnosticPattern,
        hdrStrength: hdrStrength,
        bloomStrength: bloomStrength,
        currentHeadroom: currentHeadroom,
        displaySyncEnabled: displaySyncEnabled
    )
    addGpuTimingCompletionHandler(to: commandBuffer)
}

@_cdecl("metallum_drs_consume_completed_frame_time_seconds")
public func metallum_drs_consume_completed_frame_time_seconds() -> Double {
    MetallumDrsFrameTiming.shared.consumeCompletedFrameTimeSeconds()
}

@_cdecl("metallum_gpu_timing_set_benchmark_state")
public func metallum_gpu_timing_set_benchmark_state(
    _ segmentIndex: Int32,
    _ phase: Int32,
    _ scalerModePtr: UnsafePointer<CChar>?
) {
    let previous = NativeState.benchmarkTelemetryState.snapshot()
    if phase == MetallumBenchmarkPhase.complete.rawValue,
       previous.phase == .measure, previous.segmentIndex == Int(segmentIndex) {
        NativeState.gpuTimingStats?.closeMeasurement(previous)
    }
    NativeState.benchmarkTelemetryState.update(
        segmentIndex: segmentIndex,
        phaseValue: phase,
        scalerMode: stringFromOptionalCString(scalerModePtr) ?? "UNKNOWN"
    )
}

/** CPU-only scalar census for a closed MEASURE generation. Never waits on GPU or callbacks. */
@_cdecl("metallum_gpu_timing_closed_measurement_status_v1")
public func metallum_gpu_timing_closed_measurement_status_v1(
    _ segmentIndex: Int32, _ expectedFrames: Int64
) -> Int32 {
    guard segmentIndex >= 0, expectedFrames > 0,
          expectedFrames <= Int64(Int32.max), expectedFrames % 300 == 0 else { return -2 }
    guard let stats = NativeState.gpuTimingStats,
          NativeState.gpuTimingReportWriter != nil else { return -1 }
    let current = NativeState.benchmarkTelemetryState.snapshot()
    guard current.enabled, current.phase == .complete,
          current.segmentIndex == Int(segmentIndex) else { return -3 }
    return stats.closedMeasurementStatus(segmentIndex: segmentIndex,
                                        expectedFrames: expectedFrames,
                                        completeGeneration: current.generation, writerAvailable: true)
}

@_cdecl("metallum_gpu_timing_record_java_workload")
public func metallum_gpu_timing_record_java_workload(
    _ commandBuffer: MTLCommandBuffer,
    _ cpuBytes: UInt64,
    _ cpuOperations: UInt64,
    _ cpuRequestedHighWater: UInt64,
    _ cpuReservedHighWater: UInt64,
    _ gpuRequestedHighWater: UInt64,
    _ gpuReservedHighWater: UInt64,
    _ cpuRenderSubmissionNanos: UInt64
) {
    guard let stats = NativeState.gpuTimingStats else { return }
    stats.recordJavaWorkload(
        commandBuffer,
        cpuBytes: cpuBytes,
        cpuOperations: cpuOperations,
        cpuRequestedHighWater: cpuRequestedHighWater,
        cpuReservedHighWater: cpuReservedHighWater,
        gpuRequestedHighWater: gpuRequestedHighWater,
        gpuReservedHighWater: gpuReservedHighWater,
        cpuRenderSubmissionNanos: cpuRenderSubmissionNanos
    )
}
