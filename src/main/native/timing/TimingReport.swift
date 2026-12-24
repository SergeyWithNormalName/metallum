import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

private struct MetallumGpuTimingReportWindow {
    let context: MetallumBenchmarkTelemetryContext
    let sampleCount: Int
    let totalGpuSeconds: Double
    let maximumGpuSeconds: Double
    let gpuSecondSamples: [Double]
    let presentIntervalCount: Int
    let totalPresentIntervalSeconds: Double
    let presentIntervalSamples: [Double]
    let stageTotals: [Double]
    let stageMaximums: [Double]
    let stageCounts: [Int]
    let stageSamples: [[Double]]
    let waitNanoseconds: [Double]
    let maximumWaitNanoseconds: [Double]
    let waitCounts: [Int]
    let workload: MetallumWorkloadAccumulator
    let droppedEvents: Int
    let presentation: MetallumPresentationTelemetry?
}

// BEGIN benchmark report census predicate (CPU-only source contract)
/** Scalar ABI: 1 ready, 0 pending; negative values always fail the benchmark. */
func metallumBenchmarkReportCensusStatus(
    expectedFrames: Int64, closed: Bool, writerAvailable: Bool,
    presented: Int, completed: Int, reportsWritten: Int, partial: Int,
    pendingCallbacks: Int, error: Int32
) -> Int32 {
    guard expectedFrames > 0, expectedFrames <= Int64(Int32.max),
          expectedFrames % 300 == 0,
          presented >= 0, completed >= 0, reportsWritten >= 0,
          partial >= 0, partial < 300, pendingCallbacks >= 0 else { return -2 }
    guard writerAvailable else { return -1 }
    guard closed else { return -3 }
    guard error == 0 else { return error < 0 ? error : -4 }
    let expected = Int(expectedFrames)
    guard partial == completed % 300, reportsWritten <= completed / 300 else { return -2 }
    guard presented <= expected, completed <= expected, reportsWritten <= expected / 300 else { return -6 }
    if pendingCallbacks > 0 { return 0 }
    guard presented == expected, completed == expected,
          reportsWritten == expected / 300, partial == 0 else { return -6 }
    return 1
}
// END benchmark report census predicate

private final class MetallumGpuTimingWindow {
    let context: MetallumBenchmarkTelemetryContext
    var reportIndex = 0
    var validCompletedSamples = 0
    var reportsSuccessfullyWritten = 0
    var pendingCallbacks = 0
    var censusError: Int32 = 0
    var censusReported = false
    var sampleCount = 0
    var totalGpuSeconds = 0.0
    var maximumGpuSeconds = 0.0
    var gpuSecondSamples = Array(repeating: 0.0, count: 300)
    var presentIntervalCount = 0
    var totalPresentIntervalSeconds = 0.0
    var presentIntervalSamples = Array(repeating: 0.0, count: 300)
    var previousPresentSubmissionUptime: Double?
    var stageTotals = Array(repeating: 0.0, count: MetallumGpuTimingStage.allCases.count)
    var stageMaximums = Array(repeating: 0.0, count: MetallumGpuTimingStage.allCases.count)
    var stageCounts = Array(repeating: 0, count: MetallumGpuTimingStage.allCases.count)
    var stageSamples = Array(
        repeating: [Double](),
        count: MetallumGpuTimingStage.allCases.count
    )
    var droppedEvents = 0
    var presentation: MetallumPresentationTelemetry?

    init(context: MetallumBenchmarkTelemetryContext) {
        self.context = context
    }

    func takeReport(
        cpuWaits: MetallumCpuWaitAccumulator?,
        workload: MetallumWorkloadAccumulator
    ) -> MetallumGpuTimingReportWindow {
        let report = MetallumGpuTimingReportWindow(
            context: context,
            sampleCount: sampleCount,
            totalGpuSeconds: totalGpuSeconds,
            maximumGpuSeconds: maximumGpuSeconds,
            gpuSecondSamples: gpuSecondSamples,
            presentIntervalCount: presentIntervalCount,
            totalPresentIntervalSeconds: totalPresentIntervalSeconds,
            presentIntervalSamples: presentIntervalSamples,
            stageTotals: stageTotals,
            stageMaximums: stageMaximums,
            stageCounts: stageCounts,
            stageSamples: stageSamples,
            waitNanoseconds: cpuWaits?.nanoseconds
                ?? Array(repeating: 0.0, count: MetallumCpuWaitKind.allCases.count),
            maximumWaitNanoseconds: cpuWaits?.maximumNanoseconds
                ?? Array(repeating: 0.0, count: MetallumCpuWaitKind.allCases.count),
            waitCounts: cpuWaits?.counts
                ?? Array(repeating: 0, count: MetallumCpuWaitKind.allCases.count),
            workload: workload,
            droppedEvents: droppedEvents,
            presentation: presentation
        )
        sampleCount = 0
        totalGpuSeconds = 0.0
        maximumGpuSeconds = 0.0
        gpuSecondSamples = Array(repeating: 0.0, count: gpuSecondSamples.count)
        presentIntervalCount = 0
        totalPresentIntervalSeconds = 0.0
        presentIntervalSamples = Array(repeating: 0.0, count: presentIntervalSamples.count)
        stageTotals = Array(repeating: 0.0, count: stageTotals.count)
        stageMaximums = Array(repeating: 0.0, count: stageMaximums.count)
        stageCounts = Array(repeating: 0, count: stageCounts.count)
        stageSamples = Array(repeating: [Double](), count: stageSamples.count)
        droppedEvents = 0
        reportIndex += 1
        return report
    }
}

final class MetallumGpuTimingStats: @unchecked Sendable {
    static let reportFrameCount = 300
    private static let retainedBenchmarkGenerations = 8

    private let lock = NSLock()
    private let reportLock = NSLock()
    private var windows: [UInt64: MetallumGpuTimingWindow] = [:]
    private var presentedCounts: [UInt64: Int] = [:]
    private var cpuWaitWindows: [MetallumCpuWaitWindowKey: MetallumCpuWaitAccumulator] = [:]
    private var workloadWindows: [MetallumCpuWaitWindowKey: MetallumWorkloadAccumulator] = [:]
    private var commandBufferWindowKeys: [UInt: MetallumCpuWaitWindowKey] = [:]
    private var encoderWindowKeys: [UInt: MetallumCpuWaitWindowKey] = [:]
    private var generationOrder: [UInt64] = []
    private var closedMeasurement: MetallumBenchmarkTelemetryContext?

    private func ensureGenerationLocked(_ generation: UInt64) {
        guard presentedCounts[generation] == nil else { return }
        presentedCounts[generation] = 0
        generationOrder.append(generation)
        while generationOrder.count > Self.retainedBenchmarkGenerations {
            let staleGeneration = generationOrder.removeFirst()
            presentedCounts.removeValue(forKey: staleGeneration)
            windows.removeValue(forKey: staleGeneration)
            cpuWaitWindows = cpuWaitWindows.filter {
                $0.key.generation != staleGeneration
            }
            workloadWindows = workloadWindows.filter {
                $0.key.generation != staleGeneration
            }
            commandBufferWindowKeys = commandBufferWindowKeys.filter {
                $0.value.generation != staleGeneration
            }
            encoderWindowKeys = encoderWindowKeys.filter {
                $0.value.generation != staleGeneration
            }
        }
    }

    private func currentWindowKeyLocked(
        for context: MetallumBenchmarkTelemetryContext
    ) -> MetallumCpuWaitWindowKey {
        ensureGenerationLocked(context.generation)
        return MetallumCpuWaitWindowKey(
            generation: context.generation,
            reportIndex: presentedCounts[context.generation]! / Self.reportFrameCount
        )
    }

    private func workloadLocked(
        for key: MetallumCpuWaitWindowKey
    ) -> MetallumWorkloadAccumulator {
        if let existing = workloadWindows[key] {
            return existing
        }
        let created = MetallumWorkloadAccumulator()
        workloadWindows[key] = created
        return created
    }

    private func window(for context: MetallumBenchmarkTelemetryContext) -> MetallumGpuTimingWindow {
        if let existing = windows[context.generation] {
            return existing
        }
        let created = MetallumGpuTimingWindow(context: context)
        windows[context.generation] = created
        return created
    }

    func closeMeasurement(_ context: MetallumBenchmarkTelemetryContext) {
        lock.lock()
        defer { lock.unlock() }
        guard context.enabled, context.phase == .measure else { return }
        ensureGenerationLocked(context.generation)
        _ = window(for: context)
        closedMeasurement = context
    }

    func beginTimingCallback(_ context: MetallumBenchmarkTelemetryContext?) {
        guard let context, context.enabled, context.phase == .measure else { return }
        lock.lock()
        ensureGenerationLocked(context.generation)
        window(for: context).pendingCallbacks += 1
        lock.unlock()
    }

    func finishTimingCallback(_ context: MetallumBenchmarkTelemetryContext?) {
        guard let context, context.enabled, context.phase == .measure else { return }
        lock.lock()
        let window = window(for: context)
        if window.pendingCallbacks > 0 {
            window.pendingCallbacks -= 1
        } else {
            window.censusError = -4
        }
        lock.unlock()
    }

    private func recordCensusError(_ context: MetallumBenchmarkTelemetryContext?, _ error: Int32) {
        guard let context, context.enabled, context.phase == .measure else { return }
        lock.lock()
        window(for: context).censusError = error
        lock.unlock()
    }

    func closedMeasurementStatus(segmentIndex: Int32, expectedFrames: Int64,
                                 completeGeneration: UInt64, writerAvailable: Bool) -> Int32 {
        lock.lock()
        guard let context = closedMeasurement,
              context.segmentIndex == Int(segmentIndex),
              context.generation &+ 1 == completeGeneration,
              let window = windows[context.generation] else {
            lock.unlock()
            return -3
        }
        let presented = presentedCounts[context.generation] ?? -1
        let completed = window.validCompletedSamples
        let written = window.reportsSuccessfullyWritten
        let partial = window.sampleCount
        let pending = window.pendingCallbacks
        let error = window.censusError
        let status = metallumBenchmarkReportCensusStatus(
            expectedFrames: expectedFrames, closed: true, writerAvailable: writerAvailable,
            presented: presented, completed: completed, reportsWritten: written,
            partial: partial, pendingCallbacks: pending, error: error
        )
        let logCensus = status != 0 && !window.censusReported
        if logCensus { window.censusReported = true }
        lock.unlock()
        if logCensus {
            NSLog("[metallum] Benchmark report census: generation=%llu segment=%d expected=%lld presented=%d completed=%d written=%d partial=%d pending=%d status=%d",
                  context.generation, segmentIndex, expectedFrames, presented, completed,
                  written, partial, pending, status)
        }
        return status
    }

    private static func percentile(_ sortedValues: [Double], fraction: Double) -> Double {
        guard !sortedValues.isEmpty else { return 0.0 }
        let index = min(
            max(Int(ceil(fraction * Double(sortedValues.count))) - 1, 0),
            sortedValues.count - 1
        )
        return sortedValues[index]
    }

    private static func lowFps(_ sortedIntervals: [Double], fraction: Double) -> Double {
        guard !sortedIntervals.isEmpty else { return 0.0 }
        let count = min(max(Int(ceil(Double(sortedIntervals.count) * fraction)), 1), sortedIntervals.count)
        let total = sortedIntervals.suffix(count).reduce(0.0, +)
        return total > 0.0 ? Double(count) / total : 0.0
    }

    func notePresented(_ context: MetallumBenchmarkTelemetryContext) -> Int {
        lock.lock()
        ensureGenerationLocked(context.generation)
        let presentedCount = presentedCounts[context.generation]! + 1
        presentedCounts[context.generation] = presentedCount
        lock.unlock()
        return presentedCount
    }

    func recordCommandBuffer(
        _ commandBuffer: MTLCommandBuffer,
        context: MetallumBenchmarkTelemetryContext
    ) {
        lock.lock()
        let key = currentWindowKeyLocked(for: context)
        commandBufferWindowKeys[objectAddress(commandBuffer)] = key
        workloadLocked(for: key).commandBuffers += 1
        lock.unlock()
    }

    func finishCommandBuffer(
        _ commandBuffer: MTLCommandBuffer
    ) -> MetallumCpuWaitWindowKey? {
        lock.lock()
        let key = commandBufferWindowKeys.removeValue(forKey: objectAddress(commandBuffer))
        lock.unlock()
        return key
    }

    func recordEncoder(
        _ encoder: MTLCommandEncoder,
        commandBuffer: MTLCommandBuffer,
        kind: MetallumWorkloadEncoderKind
    ) {
        lock.lock()
        if let key = commandBufferWindowKeys[objectAddress(commandBuffer)] {
            encoderWindowKeys[objectAddress(encoder)] = key
            workloadLocked(for: key).recordEncoder(kind)
        }
        lock.unlock()
    }

    func finishEncoder(_ encoder: MTLCommandEncoder) {
        lock.lock()
        encoderWindowKeys.removeValue(forKey: objectAddress(encoder))
        lock.unlock()
    }

    func recordCopy(
        _ encoder: MTLBlitCommandEncoder,
        sourceStorageMode: MTLStorageMode,
        destinationStorageMode: MTLStorageMode,
        bytes: Int?
    ) {
        let kind: MetallumWorkloadCopyKind
        let sourceIsCpuVisible = sourceStorageMode == .shared || sourceStorageMode == .managed
        let destinationIsCpuVisible = destinationStorageMode == .shared || destinationStorageMode == .managed
        if sourceIsCpuVisible && destinationStorageMode == .private {
            kind = .sharedToPrivate
        } else if sourceStorageMode == .private && destinationIsCpuVisible {
            kind = .gpuToCpu
        } else if sourceStorageMode == .private && destinationStorageMode == .private {
            kind = .gpuInternal
        } else {
            kind = .unclassified
        }

        lock.lock()
        if let key = encoderWindowKeys[objectAddress(encoder)] {
            workloadLocked(for: key).recordCopy(kind, bytes: bytes)
        }
        lock.unlock()
    }

    func recordJavaWorkload(
        _ commandBuffer: MTLCommandBuffer,
        cpuBytes: UInt64,
        cpuOperations: UInt64,
        cpuRequestedHighWater: UInt64,
        cpuReservedHighWater: UInt64,
        gpuRequestedHighWater: UInt64,
        gpuReservedHighWater: UInt64,
        cpuRenderSubmissionNanos: UInt64
    ) {
        guard cpuReservedHighWater >= cpuRequestedHighWater,
              gpuReservedHighWater >= gpuRequestedHighWater else {
            NSLog(
                "[metallum] Java workload telemetry invalid: reserved bytes are smaller than requested bytes"
            )
            return
        }
        guard let cpuByteCount = Int(exactly: cpuBytes),
              let cpuOperationCount = Int(exactly: cpuOperations),
              let cpuRequested = Int(exactly: cpuRequestedHighWater),
              let cpuReserved = Int(exactly: cpuReservedHighWater),
              let gpuRequested = Int(exactly: gpuRequestedHighWater),
              let gpuReserved = Int(exactly: gpuReservedHighWater) else {
            NSLog(
                "[metallum] Java workload telemetry invalid: UInt64 value exceeds the native counter range"
            )
            return
        }

        lock.lock()
        guard let key = commandBufferWindowKeys[objectAddress(commandBuffer)] else {
            lock.unlock()
            NSLog(
                "[metallum] Java workload telemetry invalid: command buffer window key is missing"
            )
            return
        }
        let accumulator = workloadLocked(for: key)
        let (nextCpuBytes, cpuBytesOverflow) = accumulator.cpuToSharedBytes
            .addingReportingOverflow(cpuByteCount)
        let (nextCpuOperations, cpuOperationsOverflow) = accumulator.cpuToSharedCommands
            .addingReportingOverflow(cpuOperationCount)
        guard !cpuBytesOverflow, !cpuOperationsOverflow else {
            lock.unlock()
            NSLog(
                "[metallum] Java workload telemetry invalid: accumulated CPU direct-write counter overflow"
            )
            return
        }

        accumulator.cpuToSharedBytes = nextCpuBytes
        accumulator.cpuToSharedCommands = nextCpuOperations
        // Reaching this hook means Java observed the submit even when its exact
        // count is zero; keep zero distinct from legacy/uninstrumented data.
        accumulator.directWriteObserved = true
        accumulator.cpuTransientRequestedHighWaterBytes = max(
            accumulator.cpuTransientRequestedHighWaterBytes,
            cpuRequested
        )
        accumulator.cpuTransientReservedHighWaterBytes = max(
            accumulator.cpuTransientReservedHighWaterBytes,
            cpuReserved
        )
        accumulator.gpuSharedTransientRequestedHighWaterBytes = max(
            accumulator.gpuSharedTransientRequestedHighWaterBytes,
            gpuRequested
        )
        accumulator.gpuSharedTransientReservedHighWaterBytes = max(
            accumulator.gpuSharedTransientReservedHighWaterBytes,
            gpuReserved
        )
        accumulator.cpuRenderSubmissionNanoseconds.append(cpuRenderSubmissionNanos)
        lock.unlock()
    }

    func recordBufferAllocation(_ allocatedSize: Int) {
        let context = NativeState.benchmarkTelemetryState.snapshot()
        lock.lock()
        let accumulator = workloadLocked(for: currentWindowKeyLocked(for: context))
        accumulator.bufferAllocationCount += 1
        accumulator.bufferAllocationBytes += allocatedSize
        lock.unlock()
    }

    func recordTextureAllocation(_ allocatedSize: Int) {
        let context = NativeState.benchmarkTelemetryState.snapshot()
        lock.lock()
        let accumulator = workloadLocked(for: currentWindowKeyLocked(for: context))
        accumulator.textureAllocationCount += 1
        accumulator.textureAllocationBytes += allocatedSize
        lock.unlock()
    }

    private static func thermalStateName() -> String {
        switch ProcessInfo.processInfo.thermalState {
        case .nominal: "nominal"
        case .fair: "fair"
        case .serious: "serious"
        case .critical: "critical"
        @unknown default: "unknown"
        }
    }

    private func writeReport(
        _ window: MetallumGpuTimingReportWindow,
        fps: Double,
        gpuAverageMs: Double,
        gpuP50Ms: Double,
        gpuP95Ms: Double,
        gpuP99Ms: Double,
        gpuMaximumMs: Double,
        sortedPresentIntervals: [Double]
    ) -> Bool {
        guard let writer = NativeState.gpuTimingReportWriter else { return false }

        var stages: [String: Any] = [:]
        for stage in MetallumGpuTimingStage.allCases {
            let count = window.stageCounts[stage.rawValue]
            if count == 0 {
                stages[stage.reportName] = NSNull()
            } else {
                let samples = window.stageSamples[stage.rawValue].sorted()
                stages[stage.reportName] = [
                    "frames": count,
                    "average_ms": window.stageTotals[stage.rawValue]
                        / Double(count) / 1_000_000.0,
                    "p50_ms": Self.percentile(samples, fraction: 0.50) / 1_000_000.0,
                    "p95_ms": Self.percentile(samples, fraction: 0.95) / 1_000_000.0,
                    "p99_ms": Self.percentile(samples, fraction: 0.99) / 1_000_000.0,
                    "maximum_ms": window.stageMaximums[stage.rawValue] / 1_000_000.0
                ]
            }
        }

        var waits: [String: Any] = [:]
        for kind in MetallumCpuWaitKind.allCases {
            let count = window.waitCounts[kind.rawValue]
            waits[kind.reportName] = count == 0 ? NSNull() : [
                "waits": count,
                "average_ms_per_frame": window.waitNanoseconds[kind.rawValue]
                    / Double(window.sampleCount) / 1_000_000.0,
                "maximum_ms": window.maximumWaitNanoseconds[kind.rawValue] / 1_000_000.0
            ]
        }

        let presentIntervalReport: Any
        if sortedPresentIntervals.isEmpty {
            presentIntervalReport = NSNull()
        } else {
            presentIntervalReport = [
                "samples": sortedPresentIntervals.count,
                "average": window.totalPresentIntervalSeconds * 1_000.0
                    / Double(sortedPresentIntervals.count),
                "p50": Self.percentile(sortedPresentIntervals, fraction: 0.50) * 1_000.0,
                "p95": Self.percentile(sortedPresentIntervals, fraction: 0.95) * 1_000.0,
                "p99": Self.percentile(sortedPresentIntervals, fraction: 0.99) * 1_000.0,
                "maximum": (sortedPresentIntervals.last ?? 0.0) * 1_000.0
            ]
        }

        let sortedCpuRenderSubmission = window.workload.cpuRenderSubmissionNanoseconds.sorted()
        let sortedCpuRenderSubmissionDouble = sortedCpuRenderSubmission.map { Double($0) }
        let cpuRenderSubmissionReport: [String: Any] = [
            "samples": sortedCpuRenderSubmission.count,
            "average": sortedCpuRenderSubmission.isEmpty ? 0.0
                : Double(sortedCpuRenderSubmission.reduce(0, +))
                    / Double(sortedCpuRenderSubmission.count) / 1_000_000.0,
            "p50": Self.percentile(sortedCpuRenderSubmissionDouble, fraction: 0.50)
                / 1_000_000.0,
            "p95": Self.percentile(sortedCpuRenderSubmissionDouble, fraction: 0.95)
                / 1_000_000.0,
            "p99": Self.percentile(sortedCpuRenderSubmissionDouble, fraction: 0.99)
                / 1_000_000.0,
            "maximum": Double(sortedCpuRenderSubmission.last ?? 0) / 1_000_000.0
        ]

        let environment = ProcessInfo.processInfo.environment
        var metadata: [String: Any] = [
            "commit": environment["METALLUM_BENCHMARK_COMMIT"] ?? "unknown",
            "dirty_worktree": environment["METALLUM_BENCHMARK_DIRTY"] == "1",
            "source_sha256": environment["METALLUM_BENCHMARK_SOURCE_SHA256"] ?? "unknown",
            "artifact_sha256": environment["METALLUM_BENCHMARK_ARTIFACT_SHA256"] ?? "unknown",
            "settings_id": environment["METALLUM_BENCHMARK_SETTINGS_ID"] ?? "unknown",
            "settings_spec_sha256": environment["METALLUM_BENCHMARK_SETTINGS_SPEC_SHA256"] ?? "unknown",
            "settings_sha256": environment["METALLUM_BENCHMARK_SETTINGS_SHA256"] ?? "unknown",
            "render_distance": Int(environment["METALLUM_BENCHMARK_RENDER_DISTANCE"] ?? "") ?? -1,
            "simulation_distance": Int(environment["METALLUM_BENCHMARK_SIMULATION_DISTANCE"] ?? "") ?? -1,
            "graphics_preset": environment["METALLUM_BENCHMARK_GRAPHICS_PRESET"] ?? "unknown",
            "entity_distance_scaling": Double(environment["METALLUM_BENCHMARK_ENTITY_DISTANCE_SCALING"] ?? "") ?? -1.0,
            "particles": Int(environment["METALLUM_BENCHMARK_PARTICLES"] ?? "") ?? -1,
            "mipmap_levels": Int(environment["METALLUM_BENCHMARK_MIPMAP_LEVELS"] ?? "") ?? -1,
            "biome_blend_radius": Int(environment["METALLUM_BENCHMARK_BIOME_BLEND_RADIUS"] ?? "") ?? -1,
            "max_fps": Int(environment["METALLUM_BENCHMARK_MAX_FPS"] ?? "") ?? -1,
            "ambient_occlusion": environment["METALLUM_BENCHMARK_AO"] == "true",
            "clouds_mode": environment["METALLUM_BENCHMARK_CLOUDS_MODE"] ?? "unknown",
            "cloud_range": Int(environment["METALLUM_BENCHMARK_CLOUD_RANGE"] ?? "") ?? -1,
            "texture_filtering": Int(environment["METALLUM_BENCHMARK_TEXTURE_FILTERING"] ?? "") ?? -1,
            "max_anisotropy_bit": Int(environment["METALLUM_BENCHMARK_MAX_ANISOTROPY_BIT"] ?? "") ?? -1,
            "improved_transparency": environment["METALLUM_BENCHMARK_IMPROVED_TRANSPARENCY"] == "true",
            "resource_packs_sha256": environment["METALLUM_BENCHMARK_RESOURCE_PACKS_SHA256"] ?? "unknown",
            "sodium_settings_sha256": environment["METALLUM_BENCHMARK_SODIUM_SETTINGS_SHA256"] ?? "unknown",
            "configured_gui_scale": Int(environment["METALLUM_BENCHMARK_CONFIGURED_GUI_SCALE"] ?? "") ?? -1,
            "active_resource_pack_ids": environment["METALLUM_BENCHMARK_ACTIVE_RESOURCE_PACKS"] ?? "unknown",
            "sodium_chunk_builder_threads": Int(environment["METALLUM_BENCHMARK_SODIUM_WORKER_THREADS"] ?? "") ?? -1,
            "hdr_bloom_strength": Double(environment["METALLUM_BENCHMARK_HDR_BLOOM_STRENGTH"] ?? "") ?? -1.0,
            "hdr_strength": Double(environment["METALLUM_BENCHMARK_HDR_STRENGTH"] ?? "") ?? -1.0,
            "persistent_metalfx_mode": environment["METALLUM_BENCHMARK_PERSISTENT_METALFX_MODE"] ?? "unknown",
            "global_illumination_mode": environment["METALLUM_BENCHMARK_GI_MODE"] ?? "off",
            "world": environment["METALLUM_BENCHMARK_WORLD"] ?? "unknown",
            "fixture": environment["METALLUM_BENCHMARK_FIXTURE_ID"] ?? "unknown",
            "fixture_sha256": environment["METALLUM_BENCHMARK_FIXTURE_SHA256"] ?? "unknown",
            "route": environment["METALLUM_BENCHMARK_ROUTE_ID"] ?? "unknown",
            "route_sha256": environment["METALLUM_BENCHMARK_ROUTE_SHA256"] ?? "unknown",
            "benchmark_player_name": environment["METALLUM_BENCHMARK_PLAYER_NAME"] ?? "unknown",
            "benchmark_player_uuid": environment["METALLUM_BENCHMARK_PLAYER_UUID"] ?? "unknown",
            "benchmark_dimension": environment["METALLUM_BENCHMARK_DIMENSION"] ?? "unknown",
            "benchmark_simulation_frozen": environment["METALLUM_NIGHT_STABILITY"] != "1"
                && environment["METALLUM_BENCHMARK_SIMULATION_FROZEN"] == "1",
            "night_stability_diagnostic": environment["METALLUM_NIGHT_STABILITY"] == "1",
            "monitor": environment["METALLUM_BENCHMARK_MONITOR"] ?? "unknown",
            "refresh_hz": Int(environment["METALLUM_BENCHMARK_REFRESH_HZ"] ?? "") ?? -1,
            "os_version": ProcessInfo.processInfo.operatingSystemVersionString,
            "thermal_state": Self.thermalStateName(),
            "ablation_mode": environment["METALLUM_DIAGNOSTIC_ABLATION"] ?? "FULL_ADVANCED"
        ]
        if let presentation = window.presentation {
            for (key, value) in presentation.report {
                metadata[key] = value
            }
        }
        metadata["frame_interpolation_pacing"] = MetallumFrameInterpolationTelemetry.shared.snapshot().report
        metadata["extended_promotion_scheduler"] = MetallumExtendedProMotionSchedulerRegistry
            .shared.report()
        metadata["static_geometry_heaps_enabled"] = NativeState.staticGeometryHeapsEnabled
        metadata["renderer_capability_mask_v1"] = String(
            format: "0x%016llx",
            NativeState.rendererCapabilitySnapshotV1
        )
        metadata["renderer_capabilities_v1"] = rendererCapabilityReport(
            NativeState.rendererCapabilitySnapshotV1
        )
        metadata["display_maximum_fps"] = NativeState.rendererDisplayMaximumFramesPerSecond
        metadata["display_initial_current_headroom"] = NativeState.rendererDisplayCurrentHeadroom
        metadata["display_initial_potential_headroom"] = NativeState.rendererDisplayPotentialHeadroom
        var workloadReport = window.workload.report
        workloadReport["private_geometry_heap"] = MetallumStaticGeometryHeapRegistry.shared
            .snapshot().report

        let rendererGenerationReport: [String: Any]
        if let frameState = NativeState.rendererFrameState.snapshot() {
            rendererGenerationReport = frameState.report
        } else {
            let presentation = window.presentation
            let hdr = (presentation?.outputMode ?? 0) == 0 ? "sdr" : "hdr"
            let spatial = presentation.map {
                $0.renderWidth != $0.displayWidth || $0.renderHeight != $0.displayHeight
            } ?? false
            rendererGenerationReport = [
                "frame_contract_version": 1,
                "frame_graph_version": 2,
                "frame_id": 0,
                "renderer_generation_id": 0,
                "render_contract_generation_id": 0,
                "lighting_generation_id": 0,
                "output_generation_id": 0,
                "resolved_render_contract": "legacy",
                "resolved_lighting_model": "vanilla",
                "resolved_output_mode": hdr,
                "resolved_upscale_mode": spatial ? "spatial" : "native",
                "resolved_interpolation_mode": "off",
                "lighting_preset": "balanced",
                "executor": "metal3",
                "feature_mask": spatial ? 1 : 0,
                "render_width": presentation?.renderWidth ?? 1,
                "render_height": presentation?.renderHeight ?? 1,
                "display_width": presentation?.displayWidth ?? 1,
                "display_height": presentation?.displayHeight ?? 1,
                "resource_bytes": [
                    "base": 0, "material": 0, "hdr": 0, "advanced_lighting": 0,
                    "upscale": 0, "interpolation": 0, "diagnostic": 0
                ],
                "temporal_diagnostics": [
                    "resource_bytes": 0, "motion_bytes": 0, "reactive_bytes": 0,
                    "pass_count": 0, "encoder_count": 0, "pso_count": 0
                ],
                "advanced_lighting_work": [
                    "light_count": 0, "pass_count": 0,
                    "encoder_count": 0, "pso_count": 0, "work_queue_count": 0,
                    "dispatch_count": 0, "upload_bytes": 0
                ]
            ]
        }

        let clusteredLightingReport = MetallumLightingTelemetryStore.shared.snapshot().report
        let voxelClipmapsReport = MetallumVoxelTelemetryStore.shared.snapshot().report
        return writer.write([
            "schema_version": 6,
            "timestamp_unix_ms": Int64(Date().timeIntervalSince1970 * 1_000.0),
            "detail_enabled": NativeState.gpuTimingDetailEnabled,
            "presented_frames": window.sampleCount,
            "fps": fps,
            "fps_1_percent_low": Self.lowFps(sortedPresentIntervals, fraction: 0.01),
            "fps_0_1_percent_low": Self.lowFps(sortedPresentIntervals, fraction: 0.001),
            "present_interval_ms": presentIntervalReport,
            "cpu_render_submission_ms": cpuRenderSubmissionReport,
            "presenting_command_buffer_gpu_ms": [
                "average": gpuAverageMs,
                "p50": gpuP50Ms,
                "p95": gpuP95Ms,
                "p99": gpuP99Ms,
                "maximum": gpuMaximumMs
            ],
            "benchmark": window.context.report,
            "metadata": metadata,
            "renderer_generation": rendererGenerationReport,
            "clustered_lighting": clusteredLightingReport,
            "voxel_clipmaps": voxelClipmapsReport,
            "global_illumination": MetallumGlobalIlluminationTelemetryV1.report,
            "stages": stages,
            "cpu_waits": waits,
            "workload": workloadReport,
            "dropped_timing_events": window.droppedEvents
        ])
    }

    private func emitReport(_ window: MetallumGpuTimingReportWindow) -> Bool {
        let sortedGpuSeconds = window.gpuSecondSamples.sorted()
        let sortedPresentIntervals = Array(
            window.presentIntervalSamples.prefix(window.presentIntervalCount)
        ).sorted()
        let completedFps = window.totalPresentIntervalSeconds > 0.0
            ? Double(window.presentIntervalCount) / window.totalPresentIntervalSeconds
            : 0.0
        let gpuAverageMs = window.totalGpuSeconds * 1_000.0 / Double(window.sampleCount)
        let gpuP50Ms = Self.percentile(sortedGpuSeconds, fraction: 0.50) * 1_000.0
        let gpuP95Ms = Self.percentile(sortedGpuSeconds, fraction: 0.95) * 1_000.0
        let gpuP99Ms = Self.percentile(sortedGpuSeconds, fraction: 0.99) * 1_000.0
        let gpuMaximumMs = window.maximumGpuSeconds * 1_000.0
        var lines = [String(format:
            "[metallum] GPU timing (%@ segment %d, %d presented frames, %.1f FPS): presenting command buffer %.3f ms avg / %.3f p50 / %.3f p95 / %.3f p99 / %.3f max",
            window.context.phase.reportName,
            window.context.segmentIndex,
            window.sampleCount,
            completedFps,
            gpuAverageMs,
            gpuP50Ms,
            gpuP95Ms,
            gpuP99Ms,
            gpuMaximumMs
        )]
        if !sortedPresentIntervals.isEmpty {
            lines.append(String(format:
                "  present pacing: %.3f ms p95 / %.3f ms p99, %.1f FPS 1%% low / %.1f FPS 0.1%% low",
                Self.percentile(sortedPresentIntervals, fraction: 0.95) * 1_000.0,
                Self.percentile(sortedPresentIntervals, fraction: 0.99) * 1_000.0,
                Self.lowFps(sortedPresentIntervals, fraction: 0.01),
                Self.lowFps(sortedPresentIntervals, fraction: 0.001)
            ))
        }
        if NativeState.gpuTimingDetailEnabled {
            for stage in MetallumGpuTimingStage.allCases {
                let count = window.stageCounts[stage.rawValue]
                if count == 0 {
                    lines.append("  \(stage.reportName): n/a")
                } else {
                    let samples = window.stageSamples[stage.rawValue].sorted()
                    lines.append(String(format:
                        "  %@: %.3f ms avg / %.3f ms p95 / %.3f ms max (%d frames)",
                        stage.reportName,
                        window.stageTotals[stage.rawValue] / Double(count) / 1_000_000.0,
                        Self.percentile(samples, fraction: 0.95) / 1_000_000.0,
                        window.stageMaximums[stage.rawValue] / 1_000_000.0,
                        count
                    ))
                }
            }
        } else {
            lines.append("  per-stage counters: disabled (set METALLUM_GPU_TIMING_DETAIL=1 to enable intrusive detail)")
        }
        for kind in MetallumCpuWaitKind.allCases {
            let count = window.waitCounts[kind.rawValue]
            if count == 0 {
                lines.append("  \(kind.reportName): n/a")
            } else {
                lines.append(String(format:
                    "  %@: %.3f ms/frame avg, %.3f ms max interval (%d waits)",
                    kind.reportName,
                    window.waitNanoseconds[kind.rawValue] / Double(window.sampleCount) / 1_000_000.0,
                    window.maximumWaitNanoseconds[kind.rawValue] / 1_000_000.0,
                    count
                ))
            }
        }
        if window.droppedEvents > 0 {
            lines.append("  dropped timing events: \(window.droppedEvents)")
        }
        NSLog("%@", lines.joined(separator: "\n"))
        return writeReport(
            window,
            fps: completedFps,
            gpuAverageMs: gpuAverageMs,
            gpuP50Ms: gpuP50Ms,
            gpuP95Ms: gpuP95Ms,
            gpuP99Ms: gpuP99Ms,
            gpuMaximumMs: gpuMaximumMs,
            sortedPresentIntervals: sortedPresentIntervals
        )
    }

    func record(
        _ commandBuffer: MTLCommandBuffer,
        completion: MetallumGpuTimingCompletion,
        snapshot: MetallumGpuTimingSnapshot?
    ) {
        if commandBuffer.status == .error {
            recordCensusError(completion.benchmarkContext, -4)
            NSLog(
                "[metallum] Metal command buffer failed (%@): %@",
                commandBuffer.label ?? "unlabeled",
                String(describing: commandBuffer.error)
            )
            return
        }
        guard completion.presentsDrawable,
              let context = completion.benchmarkContext else {
            return
        }
        let duration = commandBuffer.gpuEndTime - commandBuffer.gpuStartTime
        guard duration.isFinite, duration > 0.0 else {
            recordCensusError(context, -4)
            NSLog(
                "[metallum] GPU timing sample invalid (%@): start %.9f, end %.9f",
                commandBuffer.label ?? "unlabeled",
                commandBuffer.gpuStartTime,
                commandBuffer.gpuEndTime
            )
            return
        }

        lock.lock()
        let window = window(for: context)
        guard let workloadWindowKey = completion.workloadWindowKey,
              workloadWindowKey.generation == context.generation,
              workloadWindowKey.reportIndex == window.reportIndex else {
            window.censusError = -4
            let actualGeneration = completion.workloadWindowKey?.generation ?? UInt64.max
            let actualReportIndex = completion.workloadWindowKey?.reportIndex ?? -1
            lock.unlock()
            NSLog(
                "[metallum] GPU timing workload window mismatch (%@): expected %llu/%d, got %llu/%d",
                commandBuffer.label ?? "unlabeled",
                context.generation,
                window.reportIndex,
                actualGeneration,
                actualReportIndex
            )
            return
        }
        if window.sampleCount < Self.reportFrameCount {
            window.gpuSecondSamples[window.sampleCount] = duration
        }
        window.sampleCount += 1
        window.validCompletedSamples += 1
        window.totalGpuSeconds += duration
        window.maximumGpuSeconds = max(window.maximumGpuSeconds, duration)
        if let presentSubmissionUptime = completion.presentSubmissionUptime {
            if let previous = window.previousPresentSubmissionUptime,
               presentSubmissionUptime >= previous,
               window.presentIntervalCount < Self.reportFrameCount {
                let interval = presentSubmissionUptime - previous
                window.presentIntervalSamples[window.presentIntervalCount] = interval
                window.presentIntervalCount += 1
                window.totalPresentIntervalSeconds += interval
            }
            window.previousPresentSubmissionUptime = presentSubmissionUptime
        }
        if let presentation = completion.presentation {
            window.presentation = presentation
        }
        if let snapshot {
            window.droppedEvents += snapshot.droppedEvents
            if snapshot.droppedEvents > 0 { window.censusError = -4 }
            for stage in MetallumGpuTimingStage.allCases {
                guard let nanoseconds = snapshot.stageNanoseconds[stage.rawValue] else { continue }
                window.stageTotals[stage.rawValue] += nanoseconds
                window.stageMaximums[stage.rawValue] = max(window.stageMaximums[stage.rawValue], nanoseconds)
                window.stageCounts[stage.rawValue] += 1
                window.stageSamples[stage.rawValue].append(nanoseconds)
            }
        }

        let completedWindow: MetallumGpuTimingReportWindow?
        if window.sampleCount == Self.reportFrameCount {
            let waitKey = MetallumCpuWaitWindowKey(
                generation: context.generation,
                reportIndex: window.reportIndex
            )
            completedWindow = window.takeReport(
                cpuWaits: cpuWaitWindows.removeValue(forKey: waitKey),
                workload: workloadWindows.removeValue(forKey: waitKey)
                    ?? MetallumWorkloadAccumulator()
            )
        } else {
            completedWindow = nil
        }
        lock.unlock()
        if let completedWindow {
            reportLock.lock()
            let written = emitReport(completedWindow)
            reportLock.unlock()
            lock.lock()
            let writtenWindow = self.window(for: completedWindow.context)
            if written {
                writtenWindow.reportsSuccessfullyWritten += 1
            } else {
                writtenWindow.censusError = -5
            }
            lock.unlock()
        }
    }

    func beginWait() -> MetallumCpuWaitToken {
        let context = NativeState.benchmarkTelemetryState.snapshot()
        lock.lock()
        ensureGenerationLocked(context.generation)
        let reportIndex = presentedCounts[context.generation]! / Self.reportFrameCount
        lock.unlock()
        return MetallumCpuWaitToken(windowKey: MetallumCpuWaitWindowKey(
            generation: context.generation,
            reportIndex: reportIndex
        ))
    }

    func recordWait(
        _ kind: MetallumCpuWaitKind,
        nanoseconds: UInt64,
        token: MetallumCpuWaitToken
    ) {
        lock.lock()
        let accumulator: MetallumCpuWaitAccumulator
        if let existing = cpuWaitWindows[token.windowKey] {
            accumulator = existing
        } else {
            let created = MetallumCpuWaitAccumulator()
            cpuWaitWindows[token.windowKey] = created
            accumulator = created
        }
        accumulator.record(kind, nanoseconds: nanoseconds)
        lock.unlock()
    }
}

final class MetallumGpuTimingReportWriter: @unchecked Sendable {
    private let handle: FileHandle
    private let lock = NSLock()
    private var reportedFailure = false

    init?(path: String?) {
        guard let path, !path.isEmpty else { return nil }
        let url = URL(fileURLWithPath: path)
        do {
            try FileManager.default.createDirectory(
                at: url.deletingLastPathComponent(),
                withIntermediateDirectories: true
            )
            if !FileManager.default.fileExists(atPath: url.path) {
                FileManager.default.createFile(atPath: url.path, contents: nil)
            }
            let handle = try FileHandle(forWritingTo: url)
            try handle.seekToEnd()
            self.handle = handle
        } catch {
            NSLog("[metallum] GPU timing report disabled: %@", String(describing: error))
            return nil
        }
    }

    deinit {
        try? handle.close()
    }

    func write(_ report: [String: Any]) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        do {
            var data = try JSONSerialization.data(withJSONObject: report, options: [.sortedKeys])
            data.append(0x0A)
            try handle.write(contentsOf: data)
            return true
        } catch {
            if !reportedFailure {
                reportedFailure = true
                NSLog("[metallum] GPU timing report write failed: %@", String(describing: error))
            }
            return false
        }
    }
}
