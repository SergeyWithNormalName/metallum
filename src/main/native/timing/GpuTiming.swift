import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

enum MetallumGpuTimingStage: Int, CaseIterable {
    case worldOpaque = 0
    case translucent = 1
    case entities = 2
    case hdrExtract = 3
    case histogramExposure = 4
    case bloomHorizontal = 5
    case bloomVertical = 6
    case hdrReconstruction = 7
    case metalFx = 8
    case uiSeed = 9
    case ui = 10
    case present = 11
    case actualHdrDisplay = 12
    case lightUploadClusterBuild = 13
    case sunShadow = 14
    // Append-only: Java's stable timing IDs 0...16 must never be renumbered.
    case voxelUploadUpdate = 15
    // Append-only: moving L6 page generation is separately attributable from L5 updates.
    case dynamicLocalShadow = 16
    // Append-only: Temporal input generation and optional entity replay are measured separately.
    case temporalInputs = 17
    case temporalEntityReplay = 18
    // Append-only: MetalFX Frame Interpolator encode (present stages arrive in stage 7).
    case frameInterpolation = 19
    // Append-only: bounded G3 geometry apply and direct-source injection.
    case giInject = 20
    // Append-only: the one-shot frozen G4 face-aware transport pass.
    case giTransport = 21
    // Append-only: the opt-in half-resolution Geometry water receiver/query capture.
    case waterReflectionCapture = 22
    case waterReflectionClassify = 23
    case waterReflectionHiZ = 24
    case waterReflectionTrace = 25
    case reflectionCompaction = 26
    case reflectionWorldFallback = 27
    case reflectionOpaqueResolve = 28
    case worldCutout = 29
    case godRayLocal = 30

    var reportName: String {
        switch self {
        case .worldOpaque: "world opaque"
        case .translucent: "translucent"
        case .entities: "entities/features"
        case .hdrExtract: "HDR extract + histogram"
        case .histogramExposure: "exposure reduction"
        case .bloomHorizontal: "bloom combined"
        case .bloomVertical: "bloom vertical (reserved)"
        case .hdrReconstruction: "HDR reconstruction"
        case .metalFx: "MetalFX"
        case .uiSeed: "UI seed"
        case .ui: "UI draw"
        case .present: "present"
        case .actualHdrDisplay: "actual-radiance HDR display mapping"
        case .lightUploadClusterBuild: "light upload + cluster build"
        case .sunShadow: "sun shadow"
        case .voxelUploadUpdate: "voxel upload + update"
        case .dynamicLocalShadow: "dynamic local shadow"
        case .temporalInputs: "temporal inputs"
        case .temporalEntityReplay: "temporal entity replay"
        case .frameInterpolation: "frame interpolation"
        case .giInject: "GI_INJECT"
        case .giTransport: "GI_TRANSPORT"
        case .waterReflectionCapture: "water reflection capture"
        case .waterReflectionClassify: "water reflection classify"
        case .waterReflectionHiZ: "water reflection Hi-Z"
        case .waterReflectionTrace: "water reflection trace"
        case .reflectionCompaction: "reflection compaction"
        case .reflectionWorldFallback: "reflection world fallback"
        case .reflectionOpaqueResolve: "reflection opaque resolve"
        case .worldCutout: "cutout terrain"
        case .godRayLocal: "local god rays"
        }
    }

    static func fromJavaId(_ value: Int32) -> MetallumGpuTimingStage? {
        value >= 0 ? MetallumGpuTimingStage(rawValue: Int(value)) : nil
    }
}

struct MetallumGpuTimingEvent {
    let stage: MetallumGpuTimingStage
    let startIndex: Int
    let endIndex: Int
}

struct MetallumGpuTimingSnapshot {
    let stageNanoseconds: [Double?]
    let droppedEvents: Int
}

struct MetallumGpuTimingCompletion {
    let frame: MetallumGpuCounterFrame?
    let presentsDrawable: Bool
    let benchmarkContext: MetallumBenchmarkTelemetryContext?
    let workloadWindowKey: MetallumCpuWaitWindowKey?
    let presentation: MetallumPresentationTelemetry?
    let presentSubmissionUptime: Double?
}

enum MetallumBenchmarkPhase: Int32 {
    case startup = 0
    case warmup = 1
    case measure = 2
    case complete = 3

    var reportName: String {
        switch self {
        case .startup: "startup"
        case .warmup: "warmup"
        case .measure: "measure"
        case .complete: "complete"
        }
    }
}

struct MetallumBenchmarkTelemetryContext: Equatable {
    let generation: UInt64
    let enabled: Bool
    let segmentIndex: Int
    let phase: MetallumBenchmarkPhase
    let scalerMode: String

    var report: [String: Any] {
        [
            "enabled": enabled,
            "generation": generation,
            "segment_index": segmentIndex,
            "phase": phase.reportName,
            "scaler_mode": scalerMode
        ]
    }
}

final class MetallumBenchmarkTelemetryState: @unchecked Sendable {
    private let lock = NSLock()
    private var context = MetallumBenchmarkTelemetryContext(
        generation: 0,
        enabled: ProcessInfo.processInfo.environment["METALLUM_BENCHMARK"] == "1",
        segmentIndex: -1,
        phase: .startup,
        scalerMode: "UNKNOWN"
    )

    func update(segmentIndex: Int32, phaseValue: Int32, scalerMode: String) {
        guard let phase = MetallumBenchmarkPhase(rawValue: phaseValue) else { return }
        lock.lock()
        context = MetallumBenchmarkTelemetryContext(
            generation: context.generation &+ 1,
            enabled: true,
            segmentIndex: Int(segmentIndex),
            phase: phase,
            scalerMode: scalerMode
        )
        lock.unlock()
    }

    func snapshot() -> MetallumBenchmarkTelemetryContext {
        lock.lock()
        let value = context
        lock.unlock()
        return value
    }
}

struct MetallumPresentationTelemetry {
    let device: MTLDevice
    let deviceName: String
    let registryId: UInt64
    let renderWidth: Int
    let renderHeight: Int
    let displayWidth: Int
    let displayHeight: Int
    let outputMode: Int32
    let sourceEncoding: Int32
    let diagnosticPattern: Bool
    let hdrStrength: Float
    let bloomStrength: Float
    let currentHeadroom: Float
    let displaySyncEnabled: Bool

    var report: [String: Any] {
        let outputModeName = switch outputMode {
        case 0: "SDR"
        case 1: "EDR"
        case 2: "ENHANCED"
        default: "UNKNOWN"
        }
        let sourceEncodingName = switch sourceEncoding {
        case 0: "SRGB"
        case 1: "EXTENDED_SRGB"
        case 2: "LINEAR"
        default: "UNKNOWN"
        }
        var report: [String: Any] = [
            "device_name": deviceName,
            "registry_id": String(registryId),
            // Read dynamic memory gauges when the report is emitted so they
            // describe the same report-end state as the heap snapshot.
            "device_current_allocated_bytes": device.currentAllocatedSize,
            "device_recommended_max_working_set_bytes": device.recommendedMaxWorkingSetSize,
            "executor": "METAL3",
            "render_width": renderWidth,
            "render_height": renderHeight,
            "display_width": displayWidth,
            "display_height": displayHeight,
            "scaler_active": renderWidth != displayWidth || renderHeight != displayHeight,
            "hdr_output_mode": outputModeName,
            "source_encoding": sourceEncodingName,
            "diagnostic_pattern": diagnosticPattern,
            "hdr_strength": hdrStrength,
            "bloom_strength": bloomStrength,
            "current_edr_headroom": currentHeadroom,
            "display_sync_enabled": displaySyncEnabled
        ]
        if let shaderState = existingBuiltinShaderState(device: device)?.snapshot() {
            report["native_shader_library_mode"] = shaderState.mode.rawValue
            report["native_shader_source_compile_count"] = shaderState.sourceCompileCount
            report["native_shader_library_load_ms"] = shaderState.libraryLoadMilliseconds
            report["native_shader_source_compile_ms"] = shaderState.sourceCompileMilliseconds
            report["native_pipeline_warmup_ms"] = shaderState.pipelineWarmupMilliseconds
            report["native_pipeline_count"] = shaderState.pipelineCount
            report["native_pipeline_failure_count"] = shaderState.pipelineFailureCount
            report["native_pipeline_cache_hits"] = shaderState.pipelineCacheHitCount
            report["native_pipeline_cache_misses"] = shaderState.pipelineCacheMissCount
            report["native_pipeline_creations_after_warmup"] = shaderState.pipelineCreationsAfterWarmup
        }
        return report
    }
}

// An active frame occupies one pthread-local word: measured nanoseconds plus one.
private let metallumRenderWaitKey: pthread_key_t? = {
    var key = pthread_key_t()
    return pthread_key_create(&key, nil) == 0 ? key : nil
}()

@_cdecl("metallum_render_wait_begin_v1")
public func metallum_render_wait_begin_v1() {
    guard let key = metallumRenderWaitKey else { return }
    pthread_setspecific(key, UnsafeRawPointer(bitPattern: 1))
}

@_cdecl("metallum_render_wait_end_v1")
public func metallum_render_wait_end_v1() -> Int64 {
    guard let key = metallumRenderWaitKey, let value = pthread_getspecific(key) else { return -1 }
    pthread_setspecific(key, nil)
    return Int64(UInt(bitPattern: value) - 1)
}

func metallumRecordRenderWait(_ start: UInt64, _ end: UInt64) {
    guard end >= start, let key = metallumRenderWaitKey, let value = pthread_getspecific(key) else { return }
    let accumulated = UInt64(UInt(bitPattern: value))
    let added = min(end - start, UInt64(Int64.max) + 1 - accumulated)
    pthread_setspecific(key, UnsafeRawPointer(bitPattern: UInt(accumulated + added)))
}

enum MetallumCpuWaitKind: Int, CaseIterable {
    case nextDrawable = 0
    case frameSemaphore = 1
    case commandBufferCompletion = 2

    var reportName: String {
        switch self {
        case .nextDrawable: "nextDrawable wait (CPU)"
        case .frameSemaphore: "in-flight semaphore wait (CPU)"
        case .commandBufferCompletion: "command completion wait (CPU)"
        }
    }
}

final class MetallumGpuCounterFrame: @unchecked Sendable {
    static let sampleCapacity = 512

    let sampleBuffer: MTLCounterSampleBuffer
    let markerBuffer: MTLBuffer
    private let device: MTLDevice
    private let startCpuTimestamp: UInt64
    private let startGpuTimestamp: UInt64
    private var nextSampleIndex = 0
    private var events: [MetallumGpuTimingEvent] = []
    private(set) var droppedEvents = 0

    init?(device: MTLDevice, counterSet: MTLCounterSet, markerBuffer: MTLBuffer) {
        let descriptor = MTLCounterSampleBufferDescriptor()
        descriptor.counterSet = counterSet
        descriptor.label = "Metallum per-stage GPU timestamps"
        descriptor.storageMode = .shared
        descriptor.sampleCount = Self.sampleCapacity
        do {
            self.sampleBuffer = try device.makeCounterSampleBuffer(descriptor: descriptor)
        } catch {
            NSLog("[metallum] Failed to create GPU timestamp sample buffer: %@", String(describing: error))
            return nil
        }
        self.device = device
        self.markerBuffer = markerBuffer
        let start = device.sampleTimestamps()
        self.startCpuTimestamp = UInt64(start.cpu)
        self.startGpuTimestamp = UInt64(start.gpu)
    }

    func allocateEvent(_ stage: MetallumGpuTimingStage) -> MetallumGpuTimingEvent? {
        guard nextSampleIndex + 2 <= Self.sampleCapacity else {
            droppedEvents += 1
            return nil
        }
        let event = MetallumGpuTimingEvent(
            stage: stage,
            startIndex: nextSampleIndex,
            endIndex: nextSampleIndex + 1
        )
        nextSampleIndex += 2
        events.append(event)
        return event
    }

    func attachRender(_ descriptor: MTLRenderPassDescriptor, stage: MetallumGpuTimingStage) {
        guard let event = allocateEvent(stage) else { return }
        let attachment = descriptor.sampleBufferAttachments[0]!
        attachment.sampleBuffer = sampleBuffer
        attachment.startOfVertexSampleIndex = event.startIndex
        attachment.endOfVertexSampleIndex = MTLCounterDontSample
        attachment.startOfFragmentSampleIndex = MTLCounterDontSample
        attachment.endOfFragmentSampleIndex = event.endIndex
    }

    func attachCompute(_ descriptor: MTLComputePassDescriptor, stage: MetallumGpuTimingStage) {
        guard let event = allocateEvent(stage) else { return }
        let attachment = descriptor.sampleBufferAttachments[0]!
        attachment.sampleBuffer = sampleBuffer
        attachment.startOfEncoderSampleIndex = event.startIndex
        attachment.endOfEncoderSampleIndex = event.endIndex
    }

    func attachBlit(_ descriptor: MTLBlitPassDescriptor, stage: MetallumGpuTimingStage) {
        guard let event = allocateEvent(stage) else { return }
        let attachment = descriptor.sampleBufferAttachments[0]!
        attachment.sampleBuffer = sampleBuffer
        attachment.startOfEncoderSampleIndex = event.startIndex
        attachment.endOfEncoderSampleIndex = event.endIndex
    }

    func allocateExternalEvent(_ stage: MetallumGpuTimingStage) -> MetallumGpuTimingEvent? {
        allocateEvent(stage)
    }

    func attachExternalStart(_ descriptor: MTLBlitPassDescriptor, event: MetallumGpuTimingEvent) {
        let attachment = descriptor.sampleBufferAttachments[0]!
        attachment.sampleBuffer = sampleBuffer
        attachment.startOfEncoderSampleIndex = MTLCounterDontSample
        attachment.endOfEncoderSampleIndex = event.startIndex
    }

    func attachExternalEnd(_ descriptor: MTLBlitPassDescriptor, event: MetallumGpuTimingEvent) {
        let attachment = descriptor.sampleBufferAttachments[0]!
        attachment.sampleBuffer = sampleBuffer
        attachment.startOfEncoderSampleIndex = event.endIndex
        attachment.endOfEncoderSampleIndex = MTLCounterDontSample
    }

    func resolve() -> MetallumGpuTimingSnapshot? {
        guard nextSampleIndex > 0 else {
            return MetallumGpuTimingSnapshot(
                stageNanoseconds: Array(repeating: nil, count: MetallumGpuTimingStage.allCases.count),
                droppedEvents: droppedEvents
            )
        }
        let final = device.sampleTimestamps()
        let finalCpu = UInt64(final.cpu)
        let finalGpu = UInt64(final.gpu)
        guard finalCpu > startCpuTimestamp, finalGpu > startGpuTimestamp else {
            return nil
        }
        guard let data = try? sampleBuffer.resolveCounterRange(0..<nextSampleIndex),
              data.count >= nextSampleIndex * MemoryLayout<MTLCounterResultTimestamp>.stride else {
            return nil
        }
        let cpuSpan = Double(finalCpu - startCpuTimestamp)
        let gpuSpan = Double(finalGpu - startGpuTimestamp)
        guard cpuSpan.isFinite, gpuSpan.isFinite, cpuSpan > 0.0, gpuSpan > 0.0 else {
            return nil
        }

        var totals = Array<Double?>(repeating: nil, count: MetallumGpuTimingStage.allCases.count)
        data.withUnsafeBytes { rawBytes in
            let timestamps = rawBytes.bindMemory(to: MTLCounterResultTimestamp.self)
            for event in events where event.startIndex < timestamps.count && event.endIndex < timestamps.count {
                let start = timestamps[event.startIndex].timestamp
                let end = timestamps[event.endIndex].timestamp
                guard start != 0,
                      end != 0,
                      start != MTLCounterErrorValue,
                      end != MTLCounterErrorValue,
                      end >= start else {
                    continue
                }
                let nanoseconds = Double(end - start) / gpuSpan * cpuSpan
                guard nanoseconds.isFinite, nanoseconds >= 0.0 else { continue }
                totals[event.stage.rawValue] = (totals[event.stage.rawValue] ?? 0.0) + nanoseconds
            }
        }
        return MetallumGpuTimingSnapshot(stageNanoseconds: totals, droppedEvents: droppedEvents)
    }
}

final class MetallumGpuTimingCoordinator: @unchecked Sendable {
    static let shared = MetallumGpuTimingCoordinator()
    private static let retainedPresentationGenerations = 8

    private let lock = NSLock()
    private var frames: [UInt: MetallumGpuCounterFrame] = [:]
    private var presentFlags: [UInt: Bool] = [:]
    private var benchmarkContexts: [UInt: MetallumBenchmarkTelemetryContext] = [:]
    private var presentationsByGeneration: [UInt64: MetallumPresentationTelemetry] = [:]
    private var presentationGenerationOrder: [UInt64] = []
    private var presentSubmissionUptimes: [UInt: Double] = [:]
    private var counterSets: [UInt: MTLCounterSet] = [:]
    private var unsupportedDevices: Set<UInt> = []

    func register(_ commandBuffer: MTLCommandBuffer, collectDetailedStages: Bool = true) {
        guard let stats = NativeState.gpuTimingStats else { return }
        let device = commandBuffer.device
        let deviceKey = objectAddress(device)
        let commandBufferKey = objectAddress(commandBuffer)
        let benchmarkContext = NativeState.benchmarkTelemetryState.snapshot()
        stats.recordCommandBuffer(commandBuffer, context: benchmarkContext)

        lock.lock()
        presentFlags[commandBufferKey] = false
        benchmarkContexts[commandBufferKey] = benchmarkContext
        lock.unlock()

        // The default timing mode records only command-buffer GPU time and
        // presented throughput. Counter attachments and the marker encoders
        // required to bracket opaque MetalFX work are explicitly opt-in so
        // METALLUM_GPU_TIMING=1 preserves the production frame graph.
        guard collectDetailedStages && NativeState.gpuTimingDetailEnabled else { return }

        lock.lock()
        if unsupportedDevices.contains(deviceKey) {
            lock.unlock()
            return
        }
        var counterSet = counterSets[deviceKey]
        lock.unlock()

        let discoveredNow = counterSet == nil
        if counterSet == nil {
            guard device.supportsCounterSampling(.atStageBoundary),
                  let discovered = device.counterSets?.first(where: { set in
                      set.name == MTLCommonCounterSet.timestamp.rawValue
                          && set.counters.contains(where: { $0.name == MTLCommonCounter.timestamp.rawValue })
                  }) else {
                markUnsupported(deviceKey, reason: "timestamp counter set or stage-boundary sampling is unavailable")
                return
            }
            counterSet = discovered
        }
        guard let markerBuffer = device.makeBuffer(
                  length: MemoryLayout<UInt32>.stride,
                  options: .storageModePrivate
              ), let counterSet,
              let frame = MetallumGpuCounterFrame(
                device: device,
                counterSet: counterSet,
                markerBuffer: markerBuffer
              ) else {
            markUnsupported(deviceKey, reason: "failed to allocate counter resources")
            return
        }
        markerBuffer.label = "Metallum per-frame GPU timing marker"

        lock.lock()
        counterSets[deviceKey] = counterSet
        frames[commandBufferKey] = frame
        lock.unlock()
        if discoveredNow {
            NSLog(
                "[metallum] Per-stage GPU timing enabled: timestamp counter set, %d samples per command buffer",
                MetallumGpuCounterFrame.sampleCapacity
            )
        }
    }

    func frame(for commandBuffer: MTLCommandBuffer) -> MetallumGpuCounterFrame? {
        guard NativeState.gpuTimingDetailEnabled else { return nil }
        lock.lock()
        let frame = frames[objectAddress(commandBuffer)]
        lock.unlock()
        return frame
    }

    func markPresented(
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
        let key = objectAddress(commandBuffer)
        var presentedContext: MetallumBenchmarkTelemetryContext?
        lock.lock()
        if presentFlags[key] == false {
            presentFlags[key] = true
            presentSubmissionUptimes[key] = ProcessInfo.processInfo.systemUptime
            presentedContext = benchmarkContexts[key]
        }
        lock.unlock()
        if let presentedContext,
           let stats = NativeState.gpuTimingStats {
            let presentedCount = stats.notePresented(presentedContext)
            if (presentedCount - 1) % MetallumGpuTimingStats.reportFrameCount == 0 {
                let presentation = MetallumPresentationTelemetry(
                    device: commandBuffer.device,
                    deviceName: commandBuffer.device.name,
                    registryId: commandBuffer.device.registryID,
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
                lock.lock()
                if presentationsByGeneration[presentedContext.generation] == nil {
                    presentationGenerationOrder.append(presentedContext.generation)
                }
                presentationsByGeneration[presentedContext.generation] = presentation
                while presentationGenerationOrder.count > Self.retainedPresentationGenerations {
                    let staleGeneration = presentationGenerationOrder.removeFirst()
                    presentationsByGeneration.removeValue(forKey: staleGeneration)
                }
                lock.unlock()
            }
        }
    }

    func take(_ commandBuffer: MTLCommandBuffer) -> MetallumGpuTimingCompletion {
        guard let stats = NativeState.gpuTimingStats else {
            return MetallumGpuTimingCompletion(
                frame: nil,
                presentsDrawable: false,
                benchmarkContext: nil,
                workloadWindowKey: nil,
                presentation: nil,
                presentSubmissionUptime: nil
            )
        }
        let key = objectAddress(commandBuffer)
        lock.lock()
        let frame = frames.removeValue(forKey: key)
        let presentsDrawable = presentFlags.removeValue(forKey: key) ?? false
        let benchmarkContext = benchmarkContexts.removeValue(forKey: key)
        let presentation = benchmarkContext.flatMap {
            presentationsByGeneration[$0.generation]
        }
        let presentSubmissionUptime = presentSubmissionUptimes.removeValue(forKey: key)
        lock.unlock()
        let workloadWindowKey = stats.finishCommandBuffer(commandBuffer)
        return MetallumGpuTimingCompletion(
            frame: frame,
            presentsDrawable: presentsDrawable,
            benchmarkContext: benchmarkContext,
            workloadWindowKey: workloadWindowKey,
            presentation: presentation,
            presentSubmissionUptime: presentSubmissionUptime
        )
    }

    func abandon(_ commandBuffer: MTLCommandBuffer) {
        _ = take(commandBuffer)
    }

    private func markUnsupported(_ deviceKey: UInt, reason: String) {
        lock.lock()
        let inserted = unsupportedDevices.insert(deviceKey).inserted
        lock.unlock()
        if inserted {
            NSLog("[metallum] Per-stage GPU timing disabled: %@", reason)
        }
    }
}
