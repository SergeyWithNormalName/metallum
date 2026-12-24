import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

private func buildHdrPipelines(device: MTLDevice) -> MetallumHdrPipelines? {
    do {
        let library = try resolveBuiltinShaderLibrary(device: device, shaderSet: .hdrEffects)
        guard
            let vertexFunction = library.makeFunction(name: "metallum_hdr_vs"),
            let extractFunction = library.makeFunction(name: "metallum_hdr_extract_fs"),
            let histogramReduceFunction = library.makeFunction(name: "metallum_hdr_histogram_reduce"),
            let blurFunction = library.makeFunction(name: "metallum_hdr_blur"),
            let uiCompareFunction = library.makeFunction(name: "metallum_hdr_ui_compare_fs"),
            let uiDilateFunction = library.makeFunction(name: "metallum_hdr_ui_dilate_fs")
        else {
            recordBuiltinPipelineCreation(device: device, succeeded: false)
            NSLog("[metallum] Failed to create HDR effect shader functions")
            return nil
        }

        func makePipeline(
            _ fragmentFunction: MTLFunction,
            colorFormat: MTLPixelFormat
        ) throws -> MTLRenderPipelineState {
            let descriptor = MTLRenderPipelineDescriptor()
            descriptor.vertexFunction = vertexFunction
            descriptor.fragmentFunction = fragmentFunction
            descriptor.colorAttachments[0].pixelFormat = colorFormat
            descriptor.colorAttachments[0].isBlendingEnabled = false
            return try device.makeRenderPipelineState(descriptor: descriptor)
        }

        let pipelines = try MetallumHdrPipelines(
            extract: makePipeline(extractFunction, colorFormat: .rgba16Float),
            histogramReduce: device.makeComputePipelineState(function: histogramReduceFunction),
            blur: device.makeComputePipelineState(function: blurFunction),
            uiCompare: makePipeline(uiCompareFunction, colorFormat: .rg8Unorm),
            uiDilate: makePipeline(uiDilateFunction, colorFormat: .rg8Unorm)
        )
        recordBuiltinPipelineCreation(device: device, count: 5, succeeded: true)
        return pipelines
    } catch {
        recordBuiltinPipelineCreation(device: device, succeeded: false)
        NSLog("[metallum] Failed to create HDR effect pipelines: %@", String(describing: error))
        return nil
    }
}

private func buildActualHdrPipelines(device: MTLDevice) -> MetallumActualHdrPipelines? {
    do {
        let library = try resolveBuiltinShaderLibrary(device: device, shaderSet: .hdrEffects)
        guard
            let vertexFunction = library.makeFunction(name: "metallum_hdr_vs"),
            let extractFunction = library.makeFunction(name: "metallum_actual_hdr_extract_fs"),
            let exposureReduceFunction = library.makeFunction(name: "metallum_actual_hdr_exposure_reduce"),
            let blurFunction = library.makeFunction(name: "metallum_hdr_blur"),
            let uiCompareFunction = library.makeFunction(name: "metallum_hdr_ui_compare_fs"),
            let uiDilateFunction = library.makeFunction(name: "metallum_hdr_ui_dilate_fs")
        else {
            recordBuiltinPipelineCreation(device: device, succeeded: false)
            NSLog("[metallum] Failed to create actual-radiance HDR shader functions")
            return nil
        }

        func makePipeline(
            _ fragmentFunction: MTLFunction,
            colorFormat: MTLPixelFormat
        ) throws -> MTLRenderPipelineState {
            let descriptor = MTLRenderPipelineDescriptor()
            descriptor.vertexFunction = vertexFunction
            descriptor.fragmentFunction = fragmentFunction
            descriptor.colorAttachments[0].pixelFormat = colorFormat
            descriptor.colorAttachments[0].isBlendingEnabled = false
            return try device.makeRenderPipelineState(descriptor: descriptor)
        }

        let pipelines = try MetallumActualHdrPipelines(
            extract: makePipeline(extractFunction, colorFormat: .rgba16Float),
            exposureReduce: device.makeComputePipelineState(function: exposureReduceFunction),
            blur: device.makeComputePipelineState(function: blurFunction),
            uiCompare: makePipeline(uiCompareFunction, colorFormat: .rg8Unorm),
            uiDilate: makePipeline(uiDilateFunction, colorFormat: .rg8Unorm)
        )
        recordBuiltinPipelineCreation(device: device, count: 5, succeeded: true)
        return pipelines
    } catch {
        recordBuiltinPipelineCreation(device: device, succeeded: false)
        NSLog("[metallum] Failed to create actual-radiance HDR pipelines: %@", String(describing: error))
        return nil
    }
}

func ensureActualHdrPipelines(device: MTLDevice) -> MetallumActualHdrPipelines? {
    let key = objectAddress(device)
    if let cached = NativeState.actualHdrPipelines[key] {
        return cached
    }
    let pipelines = buildActualHdrPipelines(device: device)
    if let pipelines {
        NativeState.actualHdrPipelines[key] = pipelines
    }
    return pipelines
}

func ensureUiBackdropPipelines(device: MTLDevice) -> MetallumUiBackdropPipelines? {
    let key = objectAddress(device)
    if let cached = NativeState.uiBackdropPipelines[key] {
        return cached
    }
    do {
        let library = try resolveBuiltinShaderLibrary(device: device, shaderSet: .hdrEffects)
        guard let vertex = library.makeFunction(name: "metallum_hdr_vs"),
              let fragment = library.makeFunction(name: "metallum_hdr_ui_backdrop_fs") else {
            recordBuiltinPipelineCreation(device: device, succeeded: false)
            return nil
        }
        let descriptor = MTLRenderPipelineDescriptor()
        descriptor.vertexFunction = vertex
        descriptor.fragmentFunction = fragment
        descriptor.colorAttachments[0].pixelFormat = .rgba8Unorm
        descriptor.colorAttachments[0].isBlendingEnabled = false
        let standard = try device.makeRenderPipelineState(descriptor: descriptor)
        recordBuiltinPipelineCreation(device: device, succeeded: true)
        let pipelines = MetallumUiBackdropPipelines(
            standard: standard,
            vertexFunction: vertex,
            fragmentFunction: fragment
        )
        NativeState.uiBackdropPipelines[key] = pipelines
        return pipelines
    } catch {
        recordBuiltinPipelineCreation(device: device, succeeded: false)
        NSLog("[metallum] Failed to create SDR UI backdrop pipeline: %@", String(describing: error))
        return nil
    }
}

func ensureMenuBlurPipelines(device: MTLDevice) -> MetallumMenuBlurPipelines? {
    let key = objectAddress(device)
    if let cached = NativeState.menuBlurPipelines[key] {
        return cached
    }
    do {
        let library = try resolveBuiltinShaderLibrary(device: device, shaderSet: .present)
        guard let vertex = library.makeFunction(name: "metallum_offscreen_vs"),
              let composeFragment = library.makeFunction(name: "metallum_menu_blur_compose_fs"),
              let blurFragment = library.makeFunction(name: "metallum_menu_blur_fs"),
              let resolveFragment = library.makeFunction(name: "metallum_menu_blur_resolve_fs") else {
            recordBuiltinPipelineCreation(device: device, succeeded: false)
            return nil
        }

        func makePipeline(
            fragment: MTLFunction,
            resolvesUiSeed: Bool = false
        ) throws -> MTLRenderPipelineState {
            let descriptor = MTLRenderPipelineDescriptor()
            descriptor.vertexFunction = vertex
            descriptor.fragmentFunction = fragment
            descriptor.colorAttachments[0].pixelFormat = .rgba16Float
            descriptor.colorAttachments[0].isBlendingEnabled = false
            if resolvesUiSeed {
                descriptor.colorAttachments[1].pixelFormat = .rgba8Unorm
                descriptor.colorAttachments[1].isBlendingEnabled = false
            }
            return try device.makeRenderPipelineState(descriptor: descriptor)
        }

        let pipelines = MetallumMenuBlurPipelines(
            compose: try makePipeline(fragment: composeFragment),
            blur: try makePipeline(fragment: blurFragment),
            resolve: try makePipeline(fragment: resolveFragment, resolvesUiSeed: true)
        )
        recordBuiltinPipelineCreation(device: device, count: 3, succeeded: true)
        NativeState.menuBlurPipelines[key] = pipelines
        return pipelines
    } catch {
        recordBuiltinPipelineCreation(device: device, succeeded: false)
        NSLog("[metallum] Failed to create coherent HDR menu-blur pipelines: %@", String(describing: error))
        return nil
    }
}

func ensureHdrPipelines(device: MTLDevice) -> MetallumHdrPipelines? {
    let key = objectAddress(device)
    if let cached = NativeState.hdrPipelines[key] {
        return cached
    }
    let pipelines = buildHdrPipelines(device: device)
    if let pipelines {
        NativeState.hdrPipelines[key] = pipelines
    }
    return pipelines
}

func ensureHdrUiBackdropPipeline(
    device: MTLDevice,
    pipelines: MetallumUiBackdropPipelines,
    depthFormat: MTLPixelFormat,
    stencilFormat: MTLPixelFormat
) -> MTLRenderPipelineState? {
    if depthFormat == .invalid && stencilFormat == .invalid {
        return pipelines.standard
    }
    let key = MetallumHdrUiBackdropPipelineKey(
        depthFormat: depthFormat.rawValue,
        stencilFormat: stencilFormat.rawValue
    )
    if let cached = pipelines.attachmentVariants[key] {
        return cached
    }

    let descriptor = MTLRenderPipelineDescriptor()
    descriptor.label = "Metallum fused HDR UI backdrop"
    descriptor.vertexFunction = pipelines.vertexFunction
    descriptor.fragmentFunction = pipelines.fragmentFunction
    descriptor.colorAttachments[0].pixelFormat = .rgba8Unorm
    descriptor.colorAttachments[0].isBlendingEnabled = false
    descriptor.depthAttachmentPixelFormat = depthFormat
    descriptor.stencilAttachmentPixelFormat = stencilFormat
    do {
        let pipeline = try device.makeRenderPipelineState(descriptor: descriptor)
        recordBuiltinPipelineCreation(device: device, succeeded: true)
        pipelines.attachmentVariants[key] = pipeline
        return pipeline
    } catch {
        recordBuiltinPipelineCreation(device: device, succeeded: false)
        NSLog(
            "[metallum] Failed to create fused HDR UI backdrop pipeline for depth %lu / stencil %lu: %@",
            depthFormat.rawValue,
            stencilFormat.rawValue,
            String(describing: error)
        )
        return nil
    }
}

private func makeHdrAdaptiveStateBuffer(
    device: MTLDevice,
    label: String,
    actualRadiance: Bool = false
) -> MTLBuffer? {
    var initialState = MetallumHdrAdaptiveState(
        // The first two fields are exposure/measured peak in the actual path.
        breakpoint: actualRadiance ? 1.0 : 0.70,
        inferredPeak: 1.0,
        medianLog2: -12.0,
        p90Log2: -12.0,
        p99Log2: -12.0,
        brightCoverage: 0.0,
        currentHeadroom: 1.0,
        valid: 0
    )
    let buffer = withUnsafeBytes(of: &initialState) { bytes in
        device.makeBuffer(
            bytes: bytes.baseAddress!,
            length: bytes.count,
            options: .storageModeShared
        )
    }
    buffer?.label = label
    return buffer
}

private let metallumActualHdrSemanticResetMask: UInt64 =
    (1 << 0)   // FIRST_FRAME
    | (1 << 2) // WORLD_LOAD_UNLOAD
    | (1 << 3) // DIMENSION_CHANGE
    | (1 << 4) // TELEPORT
    | (1 << 5) // CAMERA_CUT
    | (1 << 8) // RENDER_CONTRACT_CHANGE
    | (1 << 9) // LIGHTING_MODEL_CHANGE
    | (1 << 10) // OUTPUT_MODE_CHANGE
    | (1 << 12) // RESOURCE_PACK_SHADER_RELOAD
    | (1 << 13) // VISUAL_STYLE_CHANGE

func metallumActualHdrExposureRequiresReset(_ resetMask: UInt64) -> Bool {
    // Resize, internal render-scale/DRS, dynamic/sprint FOV and generic
    // resource-generation changes are continuous presentation changes, not
    // color-semantic scene cuts. Every real color-semantic generation change
    // has its own explicit reset bit above.
    return resetMask & metallumActualHdrSemanticResetMask != 0
}

@_cdecl("metallum_actual_hdr_exposure_reset_mask_v1")
public func metallumActualHdrExposureResetMaskV1(_ resetMask: UInt64) -> Int32 {
    return metallumActualHdrExposureRequiresReset(resetMask) ? 1 : 0
}

func ensureActualHdrAdaptiveHistory(
    device: MTLDevice
) -> MetallumActualHdrAdaptiveHistory? {
    let key = objectAddress(device)
    if let cached = NativeState.actualHdrAdaptiveHistories[key] {
        return cached
    }
    guard let adaptiveState = makeHdrAdaptiveStateBuffer(
        device: device,
        label: "Metallum actual HDR exposure state",
        actualRadiance: true
    ) else {
        return nil
    }
    let history = MetallumActualHdrAdaptiveHistory(adaptiveState: adaptiveState)
    NativeState.actualHdrAdaptiveHistories[key] = history
    return history
}

func ensureHdrFallbackAdaptiveState(device: MTLDevice) -> MTLBuffer? {
    let key = objectAddress(device)
    if let cached = NativeState.hdrFallbackAdaptiveStates[key] {
        return cached
    }
    let buffer = makeHdrAdaptiveStateBuffer(
        device: device,
        label: "Metallum HDR fallback adaptive state"
    )
    if let buffer {
        NativeState.hdrFallbackAdaptiveStates[key] = buffer
    }
    return buffer
}

func ensureHdrFallbackDepthTexture(device: MTLDevice) -> MTLTexture? {
    let key = objectAddress(device)
    if let cached = NativeState.hdrFallbackDepthTextures[key] {
        return cached
    }
    let descriptor = MTLTextureDescriptor.texture2DDescriptor(
        pixelFormat: .depth32Float,
        width: 1,
        height: 1,
        mipmapped: false
    )
    descriptor.storageMode = .private
    descriptor.usage = [.shaderRead]
    let texture = device.makeTexture(descriptor: descriptor)
    texture?.label = "Metallum HDR fallback depth"
    if let texture {
        NativeState.hdrFallbackDepthTextures[key] = texture
    }
    return texture
}

func ensureHdrWorkspace(
    device: MTLDevice,
    renderContractMode: UInt32 = 0,
    sourceWidth: Int,
    sourceHeight: Int,
    displayWidth: Int,
    displayHeight: Int
) -> MetallumHdrWorkspace? {
    let key = objectAddress(device)
    if let cached = NativeState.hdrWorkspaces[key],
       cached.renderContractMode == renderContractMode,
       cached.sourceWidth == sourceWidth,
       cached.sourceHeight == sourceHeight {
        if cached.displayWidth != displayWidth || cached.displayHeight != displayHeight {
            // The large quarter-resolution world textures depend only on the
            // scene resolution. A display-only resize (for example a MetalFX
            // mode transition) needs new UI masks, not a second allocation of
            // the entire HDR workspace.
            cached.displayWidth = displayWidth
            cached.displayHeight = displayHeight
            cached.uiMaskA = nil
            cached.uiMaskB = nil
        }
        return cached
    }

    let bloomWidth = max((sourceWidth + 3) / 4, 1)
    let bloomHeight = max((sourceHeight + 3) / 4, 1)
    func makeTexture(
        format: MTLPixelFormat,
        width: Int,
        height: Int,
        label: String,
        usage: MTLTextureUsage = [.renderTarget, .shaderRead]
    ) -> MTLTexture? {
        let descriptor = MTLTextureDescriptor.texture2DDescriptor(
            pixelFormat: format,
            width: width,
            height: height,
            mipmapped: false
        )
        descriptor.storageMode = .private
        descriptor.usage = usage
        descriptor.hazardTrackingMode = .tracked
        guard let texture = device.makeTexture(descriptor: descriptor) else {
            return nil
        }
        texture.label = label
        return texture
    }

    guard
        let emission = makeTexture(format: .rgba16Float, width: bloomWidth, height: bloomHeight, label: "Metallum HDR emission"),
        let bloom = makeTexture(
            format: .rgba16Float,
            width: bloomWidth,
            height: bloomHeight,
            label: "Metallum HDR bloom",
            usage: [.shaderRead, .shaderWrite]
        ),
        let histogram = device.makeBuffer(
            length: 64 * MemoryLayout<UInt32>.stride,
            options: .storageModePrivate
        ),
        let adaptiveState = renderContractMode == 0
            ? makeHdrAdaptiveStateBuffer(
                device: device,
                label: "Metallum legacy HDR adaptive state"
            )
            : ensureActualHdrAdaptiveHistory(device: device)?.adaptiveState
    else {
        NSLog("[metallum] Failed to allocate HDR workspace for %dx%d", sourceWidth, sourceHeight)
        return nil
    }

    let workspace = MetallumHdrWorkspace(
        renderContractMode: renderContractMode,
        sourceWidth: sourceWidth,
        sourceHeight: sourceHeight,
        displayWidth: displayWidth,
        displayHeight: displayHeight,
        emission: emission,
        bloom: bloom,
        histogram: histogram,
        adaptiveState: adaptiveState
    )
    histogram.label = renderContractMode == 0
        ? "Metallum legacy HDR luminance histogram"
        : "Metallum actual HDR exposure histogram"
    NativeState.hdrWorkspaces[key] = workspace
    if MetallumPresentDiagnosticBudget.enabled {
        MetallumPresentDiagnosticBudget.shared.emit(
            "hdr-workspace-allocation",
            fields: "contract=\(renderContractMode) source=\(sourceWidth)x\(sourceHeight) display=\(displayWidth)x\(displayHeight)"
        )
    }
    return workspace
}

func ensureUiOnlyWorldTexture(
    device: MTLDevice,
    width: Int,
    height: Int
) -> MTLTexture? {
    let key = objectAddress(device)
    if let cached = NativeState.uiOnlyWorldTextures[key],
       cached.width == width,
       cached.height == height {
        return cached.texture
    }

    let descriptor = MTLTextureDescriptor.texture2DDescriptor(
        pixelFormat: .rgba16Float,
        width: width,
        height: height,
        mipmapped: false
    )
    descriptor.storageMode = .private
    descriptor.hazardTrackingMode = .tracked
    descriptor.usage = [.renderTarget, .shaderRead]
    guard let texture = device.makeTexture(descriptor: descriptor) else {
        NSLog("[metallum] Failed to allocate UI-only presentation world for %dx%d", width, height)
        return nil
    }
    texture.label = "Metallum UI-only presentation world"
    NativeState.uiOnlyWorldTextures[key] = MetallumUiOnlyWorldTexture(
        width: width,
        height: height,
        texture: texture
    )
    return texture
}

func ensureMenuBlurTextures(
    device: MTLDevice,
    width: Int,
    height: Int
) -> (MTLTexture, MTLTexture)? {
    let downscaledWidth = max(width / 2, 1)
    let downscaledHeight = max(height / 2, 1)
    let key = objectAddress(device)
    let workspace = NativeState.menuBlurWorkspaces[key] ?? MetallumMenuBlurWorkspace()
    NativeState.menuBlurWorkspaces[key] = workspace

    func valid(_ texture: MTLTexture?) -> Bool {
        texture != nil
            && texture!.width == downscaledWidth
            && texture!.height == downscaledHeight
            && texture!.pixelFormat == .rgba16Float
    }
    if valid(workspace.first), valid(workspace.second) {
        return (workspace.first!, workspace.second!)
    }

    func makeTexture(label: String) -> MTLTexture? {
        let descriptor = MTLTextureDescriptor.texture2DDescriptor(
            pixelFormat: .rgba16Float,
            width: downscaledWidth,
            height: downscaledHeight,
            mipmapped: false
        )
        descriptor.storageMode = .private
        descriptor.hazardTrackingMode = .tracked
        descriptor.usage = [.renderTarget, .shaderRead]
        let texture = device.makeTexture(descriptor: descriptor)
        texture?.label = label
        return texture
    }

    guard let first = makeTexture(label: "Metallum coherent menu blur A"),
          let second = makeTexture(label: "Metallum coherent menu blur B") else {
        return nil
    }
    workspace.first = first
    workspace.second = second
    return (first, second)
}

func makeHdrPassEncoder(
    commandBuffer: MTLCommandBuffer,
    target: MTLTexture,
    pipeline: MTLRenderPipelineState,
    stage: MetallumGpuTimingStage
) -> MTLRenderCommandEncoder? {
    let descriptor = MTLRenderPassDescriptor()
    descriptor.colorAttachments[0].texture = target
    descriptor.colorAttachments[0].loadAction = .dontCare
    descriptor.colorAttachments[0].storeAction = .store
    attachGpuTiming(descriptor, commandBuffer: commandBuffer, stage: stage)
    guard let encoder = trackedMakeRenderCommandEncoder(commandBuffer, descriptor: descriptor) else {
        return nil
    }
    encoder.setViewport(MTLViewport(
        originX: 0.0,
        originY: 0.0,
        width: Double(target.width),
        height: Double(target.height),
        znear: 0.0,
        zfar: 1.0
    ))
    encoder.setRenderPipelineState(pipeline)
    return encoder
}
