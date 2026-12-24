import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

struct DepthStencilKey: Hashable {
    let deviceAddress: UInt
    let compareOp: MTLCompareFunction
    let writeDepth: Bool
}

struct PipelineVariantKey: Hashable {
    let deviceAddress: UInt
    let colorFormat: MTLPixelFormat
    let depthFormat: MTLPixelFormat
    let writeColor: Bool
}

struct PresentPipelineKey: Hashable {
    let deviceAddress: UInt
    let colorFormat: MTLPixelFormat
}

/// A temporal workspace owns one immutable MetalFX descriptor contract.  The
/// dynamic path keeps that contract at the display extent and varies only the
/// active input-content rectangle; fixed presets retain their render extent.
struct TemporalWorkspaceKey: Hashable {
    let deviceAddress: UInt
    let sourcePixelFormat: MTLPixelFormat
    let inputWidth: Int
    let inputHeight: Int
    let outputWidth: Int
    let outputHeight: Int
    let usesDynamicInputContent: Bool
}

struct TemporalDepthResourceKey: Hashable {
    let deviceAddress: UInt
    let width: Int
    let height: Int
}

enum NativeState {
    static var debugLabelsEnabled = false
    static var depthStencilStates: [DepthStencilKey: MTLDepthStencilState] = [:]
    static var clearPipelines: [PipelineVariantKey: MTLRenderPipelineState] = [:]
    // The base present cache contains only the two-generation SDR shader.
    static var presentPipelines: [PresentPipelineKey: MTLRenderPipelineState] = [:]
    static var legacyHdrPresentPipelines: [PresentPipelineKey: MTLRenderPipelineState] = [:]
    static var actualHdrPresentPipelines: [PresentPipelineKey: MTLRenderPipelineState] = [:]
    static var actualHdrUiOnlyPipelines: [PresentPipelineKey: MTLRenderPipelineState] = [:]
    static var actualHdrLinearUiOnlyPipelines: [PresentPipelineKey: MTLRenderPipelineState] = [:]
    static var spatialPresentPipelines: [PresentPipelineKey: MTLRenderPipelineState] = [:]
    static var spatialScreenshotPipelines: [PresentPipelineKey: MTLRenderPipelineState] = [:]
    static var worldPresentPipelines: [PresentPipelineKey: MTLRenderPipelineState] = [:]
    static var nativeWorldUiPipelines: [UInt: MTLRenderPipelineState] = [:]
    static var actualWorldPresentPipelines: [PresentPipelineKey: MTLRenderPipelineState] = [:]
    static var actualNativeWorldUiPipelines: [UInt: MTLRenderPipelineState] = [:]
    static var gradedSdrPresentPipelines: [PresentPipelineKey: MTLRenderPipelineState] = [:]
    static var gradedLegacyHdrPresentPipelines: [PresentPipelineKey: MTLRenderPipelineState] = [:]
    static var gradedActualHdrPresentPipelines: [PresentPipelineKey: MTLRenderPipelineState] = [:]
    static var gradedWorldPresentPipelines: [PresentPipelineKey: MTLRenderPipelineState] = [:]
    static var gradedNativeWorldUiPipelines: [UInt: MTLRenderPipelineState] = [:]
    static var gradedActualWorldPresentPipelines: [PresentPipelineKey: MTLRenderPipelineState] = [:]
    static var gradedActualNativeWorldUiPipelines: [UInt: MTLRenderPipelineState] = [:]
    static var stylePreviewPipelines: [PresentPipelineKey: MTLRenderPipelineState] = [:]
    static var liveWorldCapturePipelines: [UInt: MTLRenderPipelineState] = [:]
    static var stylePreviewFallbackAtlases: [UInt: MTLTexture] = [:]
    static let postProcessLock = NSLock()
    static var postProcessStates: [UInt: MetallumPostProcessDeviceState] = [:]
    static var sodiumLightPatchPipelines: [UInt: MTLComputePipelineState] = [:]
    static var temporalLodPipelines: [UInt: MTLRenderPipelineState] = [:]
    static var temporalDiagnosticPipelines: [UInt: MTLRenderPipelineState] = [:]
    static var temporalFirstPersonPipelines: [UInt: MTLComputePipelineState] = [:]
    static var hdrPipelines: [UInt: MetallumHdrPipelines] = [:]
    static var actualHdrPipelines: [UInt: MetallumActualHdrPipelines] = [:]
    static var uiBackdropPipelines: [UInt: MetallumUiBackdropPipelines] = [:]
    static var menuBlurPipelines: [UInt: MetallumMenuBlurPipelines] = [:]
    static var menuBlurWorkspaces: [UInt: MetallumMenuBlurWorkspace] = [:]
    static var hdrWorkspaces: [UInt: MetallumHdrWorkspace] = [:]
    static var actualHdrAdaptiveHistories: [UInt: MetallumActualHdrAdaptiveHistory] = [:]
    static var uiOnlyWorldTextures: [UInt: MetallumUiOnlyWorldTexture] = [:]
    static var hdrFallbackAdaptiveStates: [UInt: MTLBuffer] = [:]
    static var hdrFallbackDepthTextures: [UInt: MTLTexture] = [:]
    static var spatialWorkspaces: [UInt: MetallumSpatialWorkspace] = [:]
    /// Fixed dynamic-resolution workspaces are display-sized, while fixed
    /// presets keep their render-sized descriptor.  Two entries cover an
    /// output-format transition without retaining obsolete generations.
    static let temporalWorkspaceCacheCapacityPerDevice = 2
    static var temporalWorkspaceUseToken: UInt64 = 0
    static var temporalWorkspaces: [TemporalWorkspaceKey: MetallumTemporalWorkspace] = [:]
    static let temporalDepthResourceCacheCapacityPerDevice = 2
    static var temporalDepthResourceUseToken: UInt64 = 0
    static var temporalDepthHistories: [TemporalDepthResourceKey: MetallumTemporalDepthHistory] = [:]
    static var temporalInputDepths: [TemporalDepthResourceKey: MetallumTemporalInputDepth] = [:]
    static var presentNearestSamplers: [UInt: MTLSamplerState] = [:]
    static var presentLinearSamplers: [UInt: MTLSamplerState] = [:]
    static var builtinShaderStates: [UInt: MetallumBuiltinShaderState] = [:]
    static var initializedDevices: [UInt: MTLDevice] = [:]
    static var preparedRendererGenerations: [UInt: UInt64] = [:]
    static let builtinShaderStatesLock = NSLock()
    static let benchmarkTelemetryState = MetallumBenchmarkTelemetryState()
    static let rendererFrameState = MetallumRendererFrameStateStore()
    static let staticGeometryHeapsEnabled = ProcessInfo.processInfo.environment[
        "METALLUM_STATIC_GEOMETRY_HEAPS"
    ] == "1"
    static let forceBuiltinShaderSource = ProcessInfo.processInfo.environment[
        "METALLUM_NATIVE_SHADER_FORCE_SOURCE"
    ] == "1"
    static var rendererCapabilitySnapshotV1: UInt64 = 0
    static var rendererDisplayMaximumFramesPerSecond = 0
    static var rendererDisplayCurrentHeadroom: Float = 1.0
    static var rendererDisplayPotentialHeadroom: Float = 1.0
    static let gpuTimingEnabled = ProcessInfo.processInfo.environment["METALLUM_GPU_TIMING"] == "1"
    static let gpuTimingDetailEnabled = gpuTimingEnabled
        && ProcessInfo.processInfo.environment["METALLUM_GPU_TIMING_DETAIL"] == "1"
    static let gpuTimingReportWriter = MetallumGpuTimingReportWriter(
        path: gpuTimingEnabled
            ? ProcessInfo.processInfo.environment["METALLUM_GPU_TIMING_REPORT"]
            : nil
    )
    static let gpuTimingStats: MetallumGpuTimingStats? = gpuTimingEnabled
        ? MetallumGpuTimingStats()
        : nil
    static var lastMotionTexture: MTLTexture?
    static var frameInterpolationInputPublication: MetallumFrameInterpolationInputPublication?
    static var temporalScalingInputs: MetallumTemporalScalingInputs?
    static var lastReactiveTexture: MTLTexture?
    static var lastClassificationTexture: MTLTexture?
    static var debugVisualizationPipelines: [PresentPipelineKey: MTLRenderPipelineState] = [:]
    static let debugVisualizationMode: Int = {
        if let env = ProcessInfo.processInfo.environment["METALLUM_DEBUG_VISUALIZATION"] {
            switch env {
            case "1", "motion_direction": return 1
            case "2", "motion_magnitude": return 2
            case "3", "reprojection_validity": return 3
            case "4", "reactive_mask": return 4
            case "5", "camera_motion": return 5
            default: return 0
            }
        }
        return 0
    }()
}

private func removePipelines(
    _ pipelines: inout [PresentPipelineKey: MTLRenderPipelineState],
    deviceAddress: UInt
) {
    pipelines = pipelines.filter { $0.key.deviceAddress != deviceAddress }
}

private func purgeLegacyHdrGeneration(deviceAddress: UInt) {
    NativeState.hdrPipelines.removeValue(forKey: deviceAddress)
    removePipelines(&NativeState.legacyHdrPresentPipelines, deviceAddress: deviceAddress)
    removePipelines(&NativeState.worldPresentPipelines, deviceAddress: deviceAddress)
    NativeState.nativeWorldUiPipelines.removeValue(forKey: deviceAddress)
    removePipelines(&NativeState.gradedLegacyHdrPresentPipelines, deviceAddress: deviceAddress)
    removePipelines(&NativeState.gradedWorldPresentPipelines, deviceAddress: deviceAddress)
    NativeState.gradedNativeWorldUiPipelines.removeValue(forKey: deviceAddress)
    NativeState.hdrFallbackAdaptiveStates.removeValue(forKey: deviceAddress)
    NativeState.hdrFallbackDepthTextures.removeValue(forKey: deviceAddress)
}

private func purgeActualHdrGeneration(deviceAddress: UInt) {
    NativeState.actualHdrPipelines.removeValue(forKey: deviceAddress)
    removePipelines(&NativeState.actualHdrPresentPipelines, deviceAddress: deviceAddress)
    removePipelines(&NativeState.actualHdrUiOnlyPipelines, deviceAddress: deviceAddress)
    removePipelines(&NativeState.actualHdrLinearUiOnlyPipelines, deviceAddress: deviceAddress)
    removePipelines(&NativeState.actualWorldPresentPipelines, deviceAddress: deviceAddress)
    NativeState.actualNativeWorldUiPipelines.removeValue(forKey: deviceAddress)
    removePipelines(&NativeState.gradedActualHdrPresentPipelines, deviceAddress: deviceAddress)
    removePipelines(&NativeState.gradedActualWorldPresentPipelines, deviceAddress: deviceAddress)
    NativeState.gradedActualNativeWorldUiPipelines.removeValue(forKey: deviceAddress)
    NativeState.actualHdrAdaptiveHistories.removeValue(forKey: deviceAddress)
}

func prepareRendererGeneration(
    device: MTLDevice,
    snapshot: MetallumRendererFrameStateSnapshot
) -> Bool {
    let key = objectAddress(device)
    if NativeState.preparedRendererGenerations[key] == snapshot.rendererGenerationId {
        return true
    }

    let shaderState = builtinShaderState(device: device)
    shaderState.withLock { shaderState.generationWarmupInProgress = true }
    defer { shaderState.withLock { shaderState.generationWarmupInProgress = false } }

    let spatialEnabled = snapshot.featureMask & MetallumFrameStateAbiV4.spatialBit != 0
    let temporalEnabled = snapshot.featureMask & MetallumFrameStateAbiV4.temporalBit != 0
    let temporalWarmStandby = snapshot.featureMask & MetallumFrameStateAbiV4.temporalWarmStandbyBit != 0
    let upscaleEnabled = spatialEnabled || temporalEnabled
    // A Dynamic-Temporal Native fallback has no upscaler pass, but its
    // presentation PSOs and fixed temporal resources must stay resident so
    // policy admission cannot compile or allocate them on the render thread.
    let upscalePresentationPrepared = upscaleEnabled || temporalWarmStandby

    // HDR and Spatial intermediates are generation-owned. Temporal resources
    // are display/extent cached. A Dynamic-Temporal standby deliberately
    // retains them while rendering Native, so the next policy admission never
    // allocates a scaler or depth history on the render thread.
    NativeState.hdrWorkspaces.removeValue(forKey: key)
    NativeState.uiOnlyWorldTextures.removeValue(forKey: key)
    NativeState.menuBlurWorkspaces.removeValue(forKey: key)
    NativeState.spatialWorkspaces.removeValue(forKey: key)
    if !temporalEnabled && !temporalWarmStandby {
        NativeState.temporalWorkspaces = NativeState.temporalWorkspaces.filter {
            $0.key.deviceAddress != key
        }
        NativeState.temporalDepthHistories = NativeState.temporalDepthHistories.filter {
            $0.key.deviceAddress != key
        }
        NativeState.temporalInputDepths = NativeState.temporalInputDepths.filter {
            $0.key.deviceAddress != key
        }
    }
    if !upscaleEnabled && !temporalWarmStandby {
        removePipelines(&NativeState.spatialPresentPipelines, deviceAddress: key)
        removePipelines(&NativeState.spatialScreenshotPipelines, deviceAddress: key)
        NativeState.menuBlurPipelines.removeValue(forKey: key)
    }
    let prepared: Bool
    if snapshot.outputMode == 0 {
        // Both SDR generations retain only the compact SDR present contract.
        purgeLegacyHdrGeneration(deviceAddress: key)
        purgeActualHdrGeneration(deviceAddress: key)
        if !temporalWarmStandby {
            removePipelines(&NativeState.spatialPresentPipelines, deviceAddress: key)
            removePipelines(&NativeState.spatialScreenshotPipelines, deviceAddress: key)
        }
        if snapshot.renderContractMode == 0 {
            NativeState.uiBackdropPipelines.removeValue(forKey: key)
        }
        prepared = ensurePresentPipeline(device: device, colorFormat: .bgra8Unorm) != nil
            && ensureGradedSdrPresentPipeline(device: device, colorFormat: .bgra8Unorm) != nil
            && ensurePostProcessDeviceState(device: device) != nil
            && (snapshot.renderContractMode == 0 || ensureUiBackdropPipelines(device: device) != nil)
    } else if snapshot.renderContractMode != 0 {
        // A METALLUM generation owns no semantic/inferred-reconstruction PSO.
        purgeLegacyHdrGeneration(deviceAddress: key)
        prepared = ensureActualHdrPipelines(device: device) != nil
            && ensureActualHdrPresentPipeline(device: device, colorFormat: .rgba16Float) != nil
            && ensureGradedActualHdrPresentPipeline(device: device, colorFormat: .rgba16Float) != nil
            && ensureActualHdrUiOnlyPipeline(device: device, colorFormat: .rgba16Float) != nil
            && ensureActualHdrLinearUiOnlyPipeline(device: device, colorFormat: .rgba16Float) != nil
            && ensureActualNativeWorldUiPipeline(device: device) != nil
            && ensureGradedActualNativeWorldUiPipeline(device: device) != nil
            && ensurePostProcessDeviceState(device: device) != nil
            && ensureUiBackdropPipelines(device: device) != nil
            && ensureMenuBlurPipelines(device: device) != nil
            && (!upscalePresentationPrepared || (
                ensureActualWorldPresentPipeline(device: device, colorFormat: .rgba16Float) != nil
                && ensureGradedActualWorldPresentPipeline(device: device, colorFormat: .rgba16Float) != nil
                && ensureSpatialPresentPipeline(device: device, colorFormat: .rgba16Float) != nil
                && ensureSpatialScreenshotPipeline(device: device, colorFormat: .rgba8Unorm) != nil
            ))
    } else {
        purgeActualHdrGeneration(deviceAddress: key)
        prepared = ensureHdrPipelines(device: device) != nil
            && ensureLegacyHdrPresentPipeline(device: device, colorFormat: .rgba16Float) != nil
            && ensureGradedLegacyHdrPresentPipeline(device: device, colorFormat: .rgba16Float) != nil
            && ensureNativeWorldUiPipeline(device: device) != nil
            && ensureGradedNativeWorldUiPipeline(device: device) != nil
            && ensurePostProcessDeviceState(device: device) != nil
            && ensureUiBackdropPipelines(device: device) != nil
            && ensureMenuBlurPipelines(device: device) != nil
            && ensureHdrFallbackAdaptiveState(device: device) != nil
            && ensureHdrFallbackDepthTexture(device: device) != nil
            && (!upscalePresentationPrepared || (
                ensureWorldPresentPipeline(device: device, colorFormat: .rgba16Float) != nil
                && ensureGradedWorldPresentPipeline(device: device, colorFormat: .rgba16Float) != nil
                && ensureSpatialPresentPipeline(device: device, colorFormat: .rgba16Float) != nil
                && ensureSpatialScreenshotPipeline(device: device, colorFormat: .rgba8Unorm) != nil
            ))
    }
    if prepared {
        NativeState.preparedRendererGenerations[key] = snapshot.rendererGenerationId
    }
    return prepared
}

// Read-only native validation surface for the four renderer-generation
// contracts. Bits: 0 SDR present, 1 SDR UI seed, 2 Legacy HDR effects,
// 3 Legacy reconstruction display, 4 actual HDR effects, 5 actual HDR display,
// 6 HDR workspace, 7 Legacy fallback resources, 8 spatial HDR display,
// 9 actual-HDR RGBA8 UI-only display, 10 actual-HDR linear-FP16 UI-only display.
@_cdecl("metallum_renderer_generation_native_contract_v1")
public func metallum_renderer_generation_native_contract_v1(_ device: MTLDevice) -> UInt64 {
    let key = objectAddress(device)
    func hasPipeline(_ values: [PresentPipelineKey: MTLRenderPipelineState]) -> Bool {
        values.keys.contains { $0.deviceAddress == key }
    }
    var result: UInt64 = 0
    if hasPipeline(NativeState.presentPipelines) { result |= 1 << 0 }
    if NativeState.uiBackdropPipelines[key] != nil { result |= 1 << 1 }
    if NativeState.hdrPipelines[key] != nil { result |= 1 << 2 }
    if hasPipeline(NativeState.legacyHdrPresentPipelines)
        || hasPipeline(NativeState.worldPresentPipelines)
        || NativeState.nativeWorldUiPipelines[key] != nil {
        result |= 1 << 3
    }
    if NativeState.actualHdrPipelines[key] != nil { result |= 1 << 4 }
    if hasPipeline(NativeState.actualHdrPresentPipelines)
        || hasPipeline(NativeState.actualWorldPresentPipelines)
        || NativeState.actualNativeWorldUiPipelines[key] != nil {
        result |= 1 << 5
    }
    if NativeState.hdrWorkspaces[key] != nil { result |= 1 << 6 }
    if NativeState.hdrFallbackAdaptiveStates[key] != nil
        || NativeState.hdrFallbackDepthTextures[key] != nil {
        result |= 1 << 7
    }
    if hasPipeline(NativeState.spatialPresentPipelines)
        || hasPipeline(NativeState.spatialScreenshotPipelines) {
        result |= 1 << 8
    }
    if hasPipeline(NativeState.actualHdrUiOnlyPipelines) { result |= 1 << 9 }
    if hasPipeline(NativeState.actualHdrLinearUiOnlyPipelines) { result |= 1 << 10 }
    return result
}

/**
 * Allocates the display-sized resources for Dynamic Temporal at generation
 * admission. Render-scale steps reuse them for their smaller input rectangle.
 */
@_cdecl("metallum_preheat_temporal_dynamic_workspace")
public func metallum_preheat_temporal_dynamic_workspace(
    _ device: MTLDevice, _ sourcePixelFormatRaw: Int32,
    _ displayWidth: Int32, _ displayHeight: Int32
) -> Int32 {
    metallum_preheat_temporal_dynamic_workspace_v2(
        device, sourcePixelFormatRaw, displayWidth, displayHeight, nil
    )
}

@_cdecl("metallum_preheat_temporal_dynamic_workspace_v2")
public func metallum_preheat_temporal_dynamic_workspace_v2(
    _ device: MTLDevice,
    _ sourcePixelFormatRaw: Int32,
    _ displayWidth: Int32,
    _ displayHeight: Int32,
    _ reservedLayer: CAMetalLayer?
) -> Int32 {
    autoreleasepool {
        guard sourcePixelFormatRaw >= 0, displayWidth > 0, displayHeight > 0 else {
            return -1
        }
        guard let sourcePixelFormat = MTLPixelFormat(rawValue: UInt(sourcePixelFormatRaw)),
              sourcePixelFormat == .rgba8Unorm || sourcePixelFormat == .rgba16Float,
              ensureTemporalDiagnosticPipeline(device: device) != nil,
              ensureTemporalInputDepth(
                device: device,
                width: Int(displayWidth),
                height: Int(displayHeight)
              ) != nil,
              ensureTemporalDepthHistory(
                device: device,
                width: Int(displayWidth),
                height: Int(displayHeight)
              ) != nil,
              ensureTemporalWorkspace(
                device: device,
                sourcePixelFormat: sourcePixelFormat,
                inputWidth: Int(displayWidth),
                inputHeight: Int(displayHeight),
                outputWidth: Int(displayWidth),
                outputHeight: Int(displayHeight),
                usesDynamicInputContent: true
              ) != nil else {
            return 0
        }
        return 1
    }
}

@_cdecl("metallum_init_pipelines")
public func metallum_init_pipelines(_ device: MTLDevice) -> Int32 {
    autoreleasepool {
        let deviceAddress = objectAddress(device)
        let shaderState = builtinShaderState(device: device)
        shaderState.initializationLock.lock()
        defer { shaderState.initializationLock.unlock() }
        guard !shaderState.snapshot().warmupComplete else {
            return builtinShaderInitializationStatus(shaderState)
        }
        NativeState.initializedDevices[deviceAddress] = device
        _ = loadPrecompiledBuiltinShaderLibrary(device: device)
        for shaderSet in MetallumBuiltinShaderSet.startupMandatory {
            do {
                let library = try resolveBuiltinShaderLibrary(device: device, shaderSet: shaderSet)
                if shaderSet.requiredFunctionNames.contains(where: { library.makeFunction(name: $0) == nil }) {
                    recordBuiltinPipelineCreation(device: device, succeeded: false)
                }
            } catch {
                recordBuiltinPipelineCreation(device: device, succeeded: false)
            }
        }
        let warmupStart = ProcessInfo.processInfo.systemUptime
        _ = ensureSodiumLightPatchPipeline(device: device)
        _ = ensurePresentPipeline(device: device, colorFormat: .bgra8Unorm)
        NativeState.presentLinearSamplers[deviceAddress] = buildPresentSampler(device: device, filter: .linear)
        NativeState.presentNearestSamplers[deviceAddress] = buildPresentSampler(device: device, filter: .nearest)
        _ = ensureClearColorDepthPipeline(device, .bgra8Unorm, .depth32Float)
        _ = ensureClearColorDepthPipeline(device, .rgba8Unorm, .depth32Float)
        _ = ensureClearColorDepthPipeline(device, .bgra8Unorm, .invalid)
        let pipelineWarmupMilliseconds = (
            ProcessInfo.processInfo.systemUptime - warmupStart
        ) * 1_000.0
        let cacheHitCount = probeBuiltinPipelineCacheHits(device: device)
        shaderState.withLock {
            shaderState.pipelineWarmupMilliseconds = pipelineWarmupMilliseconds
            shaderState.pipelineCacheHitCount = cacheHitCount
            shaderState.warmupComplete = true
        }
        let snapshot = shaderState.snapshot()
        NSLog(
            "[metallum] Built-in Metal pipeline warmup: mode %@, library %.3f ms, pipelines %.3f ms, PSOs %d, cache %d hit / %d miss, source compiles %d (%.3f ms), failures %d",
            snapshot.mode.rawValue,
            snapshot.libraryLoadMilliseconds,
            snapshot.pipelineWarmupMilliseconds,
            snapshot.pipelineCount,
            snapshot.pipelineCacheHitCount,
            snapshot.pipelineCacheMissCount,
            snapshot.sourceCompileCount,
            snapshot.sourceCompileMilliseconds,
            snapshot.pipelineFailureCount
        )
        return builtinShaderInitializationStatus(shaderState)
    }
}

@_cdecl("metallum_release_device_caches")
public func metallum_release_device_caches(_ device: MTLDevice) {
    autoreleasepool {
        let deviceAddress = objectAddress(device)
        MetallumStaticGeometryHeapRegistry.shared.releaseDevice(device)
        NativeState.depthStencilStates = NativeState.depthStencilStates.filter {
            $0.key.deviceAddress != deviceAddress
        }
        NativeState.clearPipelines = NativeState.clearPipelines.filter {
            $0.key.deviceAddress != deviceAddress
        }
        NativeState.presentPipelines = NativeState.presentPipelines.filter {
            $0.key.deviceAddress != deviceAddress
        }
        removePipelines(&NativeState.legacyHdrPresentPipelines, deviceAddress: deviceAddress)
        removePipelines(&NativeState.actualHdrPresentPipelines, deviceAddress: deviceAddress)
        removePipelines(&NativeState.actualHdrUiOnlyPipelines, deviceAddress: deviceAddress)
        removePipelines(&NativeState.actualHdrLinearUiOnlyPipelines, deviceAddress: deviceAddress)
        NativeState.spatialPresentPipelines = NativeState.spatialPresentPipelines.filter {
            $0.key.deviceAddress != deviceAddress
        }
        NativeState.spatialScreenshotPipelines = NativeState.spatialScreenshotPipelines.filter {
            $0.key.deviceAddress != deviceAddress
        }
        NativeState.worldPresentPipelines = NativeState.worldPresentPipelines.filter {
            $0.key.deviceAddress != deviceAddress
        }
        removePipelines(&NativeState.actualWorldPresentPipelines, deviceAddress: deviceAddress)
        NativeState.nativeWorldUiPipelines.removeValue(forKey: deviceAddress)
        NativeState.actualNativeWorldUiPipelines.removeValue(forKey: deviceAddress)
        removePipelines(&NativeState.gradedSdrPresentPipelines, deviceAddress: deviceAddress)
        removePipelines(&NativeState.gradedLegacyHdrPresentPipelines, deviceAddress: deviceAddress)
        removePipelines(&NativeState.gradedActualHdrPresentPipelines, deviceAddress: deviceAddress)
        removePipelines(&NativeState.gradedWorldPresentPipelines, deviceAddress: deviceAddress)
        removePipelines(&NativeState.gradedActualWorldPresentPipelines, deviceAddress: deviceAddress)
        NativeState.gradedNativeWorldUiPipelines.removeValue(forKey: deviceAddress)
        NativeState.gradedActualNativeWorldUiPipelines.removeValue(forKey: deviceAddress)
        removePipelines(&NativeState.stylePreviewPipelines, deviceAddress: deviceAddress)
        NativeState.liveWorldCapturePipelines.removeValue(forKey: deviceAddress)
        NativeState.stylePreviewFallbackAtlases.removeValue(forKey: deviceAddress)
        NativeState.postProcessLock.lock()
        NativeState.postProcessStates.removeValue(forKey: deviceAddress)
        NativeState.postProcessLock.unlock()
        NativeState.sodiumLightPatchPipelines.removeValue(forKey: deviceAddress)
        NativeState.temporalLodPipelines.removeValue(forKey: deviceAddress)
        NativeState.temporalDiagnosticPipelines.removeValue(forKey: deviceAddress)
        NativeState.temporalFirstPersonPipelines.removeValue(forKey: deviceAddress)
        if NativeState.temporalScalingInputs?.worldDepth.device === device {
            NativeState.temporalScalingInputs = nil
        }
        NativeState.hdrPipelines.removeValue(forKey: deviceAddress)
        NativeState.actualHdrPipelines.removeValue(forKey: deviceAddress)
        NativeState.uiBackdropPipelines.removeValue(forKey: deviceAddress)
        NativeState.menuBlurPipelines.removeValue(forKey: deviceAddress)
        NativeState.menuBlurWorkspaces.removeValue(forKey: deviceAddress)
        NativeState.temporalWorkspaces = NativeState.temporalWorkspaces.filter {
            $0.key.deviceAddress != deviceAddress
        }
        NativeState.temporalDepthHistories = NativeState.temporalDepthHistories.filter {
            $0.key.deviceAddress != deviceAddress
        }
        NativeState.temporalInputDepths = NativeState.temporalInputDepths.filter {
            $0.key.deviceAddress != deviceAddress
        }
        NativeState.hdrWorkspaces.removeValue(forKey: deviceAddress)
        NativeState.actualHdrAdaptiveHistories.removeValue(forKey: deviceAddress)
        NativeState.uiOnlyWorldTextures.removeValue(forKey: deviceAddress)
        NativeState.hdrFallbackAdaptiveStates.removeValue(forKey: deviceAddress)
        NativeState.hdrFallbackDepthTextures.removeValue(forKey: deviceAddress)
        NativeState.spatialWorkspaces.removeValue(forKey: deviceAddress)
        NativeState.presentNearestSamplers.removeValue(forKey: deviceAddress)
        NativeState.presentLinearSamplers.removeValue(forKey: deviceAddress)
        NativeState.initializedDevices.removeValue(forKey: deviceAddress)
        NativeState.preparedRendererGenerations.removeValue(forKey: deviceAddress)
        removeBuiltinShaderState(device: device)
    }
}

@_cdecl("metallum_set_debug_labels_enabled")
public func metallum_set_debug_labels_enabled(_ enabled: Int32) {
    NativeState.debugLabelsEnabled = enabled != 0
}
