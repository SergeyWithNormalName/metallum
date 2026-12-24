import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

private struct MetallumClearUniforms {
    var z: Float
    var _padding0: SIMD3<Float>
    var color: SIMD4<Float>
}


func encodeClearDraw(
    encoder: MTLRenderCommandEncoder,
    pipeline: MTLRenderPipelineState,
    textureWidth: Int,
    textureHeight: Int,
    clearColor: SIMD4<Float>,
    scissorRect: MTLScissorRect,
    depthState: MTLDepthStencilState? = nil,
    clearDepth: Double = 0.0
) {
    encoder.setViewport(MTLViewport(
        originX: 0.0,
        originY: 0.0,
        width: Double(textureWidth),
        height: Double(textureHeight),
        znear: 0.0,
        zfar: 1.0
    ))

    encoder.setScissorRect(scissorRect)
    encoder.setRenderPipelineState(pipeline)
    // A reused render encoder may carry arbitrary terrain cull/fill/depth-bias state.
    // Clear must rasterize every attachment pixel and write its exact requested depth.
    encoder.setCullMode(.none)
    encoder.setTriangleFillMode(.fill)
    encoder.setDepthBias(0.0, slopeScale: 0.0, clamp: 0.0)

    if let depthState {
        encoder.setDepthStencilState(depthState)
    }

    var uniforms = MetallumClearUniforms(
        z: depthState == nil ? 0.0 : Float(max(0.0, min(clearDepth, 1.0))),
        _padding0: SIMD3<Float>(0.0, 0.0, 0.0),
        color: clearColor
    )

    withUnsafeBytes(of: &uniforms) { bytes in
        encoder.setVertexBytes(bytes.baseAddress!, length: bytes.count, index: 1)
    }

    encoder.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
}

private func buildClearPipeline(
    device: MTLDevice,
    colorFormat: MTLPixelFormat,
    depthFormat: MTLPixelFormat = .invalid,
    writeColor: Bool = true
) -> MTLRenderPipelineState? {
    do {
        let library = try resolveBuiltinShaderLibrary(device: device, shaderSet: .clear)

        guard
            let vertexFunction = library.makeFunction(name: "metallum_clear_vs"),
            let fragmentFunction = library.makeFunction(name: "metallum_clear_fs")
        else {
            recordBuiltinPipelineCreation(device: device, succeeded: false)
            NSLog("[metallum] Failed to create clear shader functions")
            return nil
        }

        let descriptor = MTLRenderPipelineDescriptor()
        descriptor.vertexFunction = vertexFunction
        descriptor.fragmentFunction = fragmentFunction
        descriptor.colorAttachments[0].pixelFormat = colorFormat
        descriptor.depthAttachmentPixelFormat = depthFormat
        descriptor.colorAttachments[0].isBlendingEnabled = false
        descriptor.colorAttachments[0].writeMask = writeColor ? .all : []

        let pipeline = try device.makeRenderPipelineState(descriptor: descriptor)
        recordBuiltinPipelineCreation(device: device, succeeded: true)
        return pipeline
    } catch {
        recordBuiltinPipelineCreation(device: device, succeeded: false)
        NSLog("[metallum] Failed to create clear pipeline: %@", String(describing: error))
        return nil
    }
}

func buildPresentPipeline(
    device: MTLDevice,
    colorFormat: MTLPixelFormat,
    fragmentName: String = "metallum_sdr_present_fs",
    vertexName: String = "metallum_present_vs"
) -> MTLRenderPipelineState? {
    do {
        let library = try resolveBuiltinShaderLibrary(device: device, shaderSet: .present)

        guard
            let vertexFunction = library.makeFunction(name: vertexName),
            let fragmentFunction = library.makeFunction(name: fragmentName)
        else {
            recordBuiltinPipelineCreation(device: device, succeeded: false)
            NSLog("[metallum] Failed to create present shader functions")
            return nil
        }

        let descriptor = MTLRenderPipelineDescriptor()
        descriptor.vertexFunction = vertexFunction
        descriptor.fragmentFunction = fragmentFunction
        descriptor.colorAttachments[0].pixelFormat = colorFormat
        descriptor.colorAttachments[0].isBlendingEnabled = false

        let pipeline = try device.makeRenderPipelineState(descriptor: descriptor)
        recordBuiltinPipelineCreation(device: device, succeeded: true)
        return pipeline
    } catch {
        recordBuiltinPipelineCreation(device: device, succeeded: false)
        NSLog("[metallum] Failed to create present render pipeline: %@", String(describing: error))
        return nil
    }
}

func ensureNativeWorldUiPipeline(device: MTLDevice) -> MTLRenderPipelineState? {
    let key = objectAddress(device)
    if let cached = NativeState.nativeWorldUiPipelines[key] {
        return cached
    }
    do {
        let library = try resolveBuiltinShaderLibrary(device: device, shaderSet: .present)
        guard
            let vertexFunction = library.makeFunction(name: "metallum_offscreen_vs"),
            let fragmentFunction = library.makeFunction(name: "metallum_native_world_ui_fs")
        else {
            recordBuiltinPipelineCreation(device: device, succeeded: false)
            NSLog("[metallum] Failed to create fused native HDR/UI shader functions")
            return nil
        }
        let descriptor = MTLRenderPipelineDescriptor()
        descriptor.vertexFunction = vertexFunction
        descriptor.fragmentFunction = fragmentFunction
        descriptor.colorAttachments[0].pixelFormat = .rgba16Float
        descriptor.colorAttachments[0].isBlendingEnabled = false
        descriptor.colorAttachments[1].pixelFormat = .rgba8Unorm
        descriptor.colorAttachments[1].isBlendingEnabled = false
        let pipeline = try device.makeRenderPipelineState(descriptor: descriptor)
        recordBuiltinPipelineCreation(device: device, succeeded: true)
        NativeState.nativeWorldUiPipelines[key] = pipeline
        return pipeline
    } catch {
        recordBuiltinPipelineCreation(device: device, succeeded: false)
        NSLog("[metallum] Failed to create fused native HDR/UI pipeline: %@", String(describing: error))
        return nil
    }
}

func ensureActualNativeWorldUiPipeline(device: MTLDevice) -> MTLRenderPipelineState? {
    let key = objectAddress(device)
    if let cached = NativeState.actualNativeWorldUiPipelines[key] {
        return cached
    }
    do {
        let library = try resolveBuiltinShaderLibrary(device: device, shaderSet: .present)
        guard let vertex = library.makeFunction(name: "metallum_offscreen_vs"),
              let fragment = library.makeFunction(name: "metallum_actual_native_world_ui_fs") else {
            recordBuiltinPipelineCreation(device: device, succeeded: false)
            return nil
        }
        let descriptor = MTLRenderPipelineDescriptor()
        descriptor.vertexFunction = vertex
        descriptor.fragmentFunction = fragment
        descriptor.colorAttachments[0].pixelFormat = .rgba16Float
        descriptor.colorAttachments[0].isBlendingEnabled = false
        descriptor.colorAttachments[1].pixelFormat = .rgba8Unorm
        descriptor.colorAttachments[1].isBlendingEnabled = false
        let pipeline = try device.makeRenderPipelineState(descriptor: descriptor)
        recordBuiltinPipelineCreation(device: device, succeeded: true)
        NativeState.actualNativeWorldUiPipelines[key] = pipeline
        return pipeline
    } catch {
        recordBuiltinPipelineCreation(device: device, succeeded: false)
        NSLog("[metallum] Failed to create actual HDR/UI pipeline: %@", String(describing: error))
        return nil
    }
}

func ensureWorldPresentPipeline(
    device: MTLDevice,
    colorFormat: MTLPixelFormat
) -> MTLRenderPipelineState? {
    let key = PresentPipelineKey(
        deviceAddress: objectAddress(device),
        colorFormat: colorFormat
    )
    if let cached = NativeState.worldPresentPipelines[key] {
        return cached
    }
    let pipeline = buildPresentPipeline(
        device: device,
        colorFormat: colorFormat,
        fragmentName: "metallum_spatial_world_fs",
        vertexName: "metallum_offscreen_vs"
    )
    if let pipeline {
        NativeState.worldPresentPipelines[key] = pipeline
    }
    return pipeline
}

func ensureActualWorldPresentPipeline(
    device: MTLDevice,
    colorFormat: MTLPixelFormat
) -> MTLRenderPipelineState? {
    let key = PresentPipelineKey(deviceAddress: objectAddress(device), colorFormat: colorFormat)
    if let cached = NativeState.actualWorldPresentPipelines[key] {
        return cached
    }
    let pipeline = buildPresentPipeline(
        device: device,
        colorFormat: colorFormat,
        fragmentName: "metallum_actual_spatial_world_fs",
        vertexName: "metallum_offscreen_vs"
    )
    if let pipeline {
        NativeState.actualWorldPresentPipelines[key] = pipeline
    }
    return pipeline
}

func ensureSpatialPresentPipeline(
    device: MTLDevice,
    colorFormat: MTLPixelFormat
) -> MTLRenderPipelineState? {
    let key = PresentPipelineKey(
        deviceAddress: objectAddress(device),
        colorFormat: colorFormat
    )
    if let cached = NativeState.spatialPresentPipelines[key] {
        return cached
    }
    let pipeline = buildPresentPipeline(
        device: device,
        colorFormat: colorFormat,
        fragmentName: "metallum_spatial_present_fs"
    )
    if let pipeline {
        NativeState.spatialPresentPipelines[key] = pipeline
    }
    return pipeline
}

func ensureSpatialScreenshotPipeline(
    device: MTLDevice,
    colorFormat: MTLPixelFormat
) -> MTLRenderPipelineState? {
    let key = PresentPipelineKey(
        deviceAddress: objectAddress(device),
        colorFormat: colorFormat
    )
    if let cached = NativeState.spatialScreenshotPipelines[key] {
        return cached
    }
    let pipeline = buildPresentPipeline(
        device: device,
        colorFormat: colorFormat,
        fragmentName: "metallum_spatial_screenshot_fs",
        vertexName: "metallum_offscreen_vs"
    )
    if let pipeline {
        NativeState.spatialScreenshotPipelines[key] = pipeline
    }
    return pipeline
}

func ensurePresentPipeline(
    device: MTLDevice,
    colorFormat: MTLPixelFormat
) -> MTLRenderPipelineState? {
    let key = PresentPipelineKey(
        deviceAddress: objectAddress(device),
        colorFormat: colorFormat
    )
    if let cached = NativeState.presentPipelines[key] {
        return cached
    }

    let pipeline = buildPresentPipeline(device: device, colorFormat: colorFormat)
    if let pipeline {
        NativeState.presentPipelines[key] = pipeline
    }
    return pipeline
}

func ensureDebugPostPassPipeline(
    device: MTLDevice,
    colorFormat: MTLPixelFormat
) -> MTLRenderPipelineState? {
    let key = PresentPipelineKey(deviceAddress: objectAddress(device), colorFormat: colorFormat)
    if let cached = NativeState.debugVisualizationPipelines[key] {
        return cached
    }
    let pipeline = buildPresentPipeline(
        device: device,
        colorFormat: colorFormat,
        fragmentName: "metallum_debug_postpass_fs"
    )
    if let pipeline = pipeline {
        NativeState.debugVisualizationPipelines[key] = pipeline
    }
    return pipeline
}

func ensureLegacyHdrPresentPipeline(
    device: MTLDevice,
    colorFormat: MTLPixelFormat
) -> MTLRenderPipelineState? {
    let key = PresentPipelineKey(deviceAddress: objectAddress(device), colorFormat: colorFormat)
    if let cached = NativeState.legacyHdrPresentPipelines[key] {
        return cached
    }
    let pipeline = buildPresentPipeline(
        device: device,
        colorFormat: colorFormat,
        fragmentName: "metallum_present_fs"
    )
    if let pipeline {
        NativeState.legacyHdrPresentPipelines[key] = pipeline
    }
    return pipeline
}

func ensureActualHdrPresentPipeline(
    device: MTLDevice,
    colorFormat: MTLPixelFormat
) -> MTLRenderPipelineState? {
    let key = PresentPipelineKey(deviceAddress: objectAddress(device), colorFormat: colorFormat)
    if let cached = NativeState.actualHdrPresentPipelines[key] {
        return cached
    }
    let pipeline = buildPresentPipeline(
        device: device,
        colorFormat: colorFormat,
        fragmentName: "metallum_actual_hdr_present_fs"
    )
    if let pipeline {
        NativeState.actualHdrPresentPipelines[key] = pipeline
    }
    return pipeline
}

private func buildDualPresentPipeline(
    device: MTLDevice,
    fragmentName: String,
    vertexName: String = "metallum_offscreen_vs"
) -> MTLRenderPipelineState? {
    do {
        let library = try resolveBuiltinShaderLibrary(device: device, shaderSet: .present)
        guard let vertex = library.makeFunction(name: vertexName),
              let fragment = library.makeFunction(name: fragmentName) else {
            recordBuiltinPipelineCreation(device: device, succeeded: false)
            return nil
        }
        let descriptor = MTLRenderPipelineDescriptor()
        descriptor.vertexFunction = vertex
        descriptor.fragmentFunction = fragment
        descriptor.colorAttachments[0].pixelFormat = .rgba16Float
        descriptor.colorAttachments[0].isBlendingEnabled = false
        descriptor.colorAttachments[1].pixelFormat = .rgba8Unorm
        descriptor.colorAttachments[1].isBlendingEnabled = false
        let pipeline = try device.makeRenderPipelineState(descriptor: descriptor)
        recordBuiltinPipelineCreation(device: device, succeeded: true)
        return pipeline
    } catch {
        recordBuiltinPipelineCreation(device: device, succeeded: false)
        NSLog("[metallum] Failed to create graded dual present pipeline %@: %@", fragmentName, String(describing: error))
        return nil
    }
}

func ensureGradedSdrPresentPipeline(
    device: MTLDevice,
    colorFormat: MTLPixelFormat
) -> MTLRenderPipelineState? {
    let key = PresentPipelineKey(deviceAddress: objectAddress(device), colorFormat: colorFormat)
    if let cached = NativeState.gradedSdrPresentPipelines[key] {
        return cached
    }
    let pipeline = buildPresentPipeline(
        device: device,
        colorFormat: colorFormat,
        fragmentName: "metallum_sdr_graded_present_fs"
    )
    if let pipeline {
        NativeState.gradedSdrPresentPipelines[key] = pipeline
    }
    return pipeline
}

func ensureGradedLegacyHdrPresentPipeline(
    device: MTLDevice,
    colorFormat: MTLPixelFormat
) -> MTLRenderPipelineState? {
    let key = PresentPipelineKey(deviceAddress: objectAddress(device), colorFormat: colorFormat)
    if let cached = NativeState.gradedLegacyHdrPresentPipelines[key] {
        return cached
    }
    let pipeline = buildPresentPipeline(
        device: device,
        colorFormat: colorFormat,
        fragmentName: "metallum_graded_present_fs"
    )
    if let pipeline {
        NativeState.gradedLegacyHdrPresentPipelines[key] = pipeline
    }
    return pipeline
}

func ensureGradedActualHdrPresentPipeline(
    device: MTLDevice,
    colorFormat: MTLPixelFormat
) -> MTLRenderPipelineState? {
    let key = PresentPipelineKey(deviceAddress: objectAddress(device), colorFormat: colorFormat)
    if let cached = NativeState.gradedActualHdrPresentPipelines[key] {
        return cached
    }
    let pipeline = buildPresentPipeline(
        device: device,
        colorFormat: colorFormat,
        fragmentName: "metallum_actual_graded_present_fs"
    )
    if let pipeline {
        NativeState.gradedActualHdrPresentPipelines[key] = pipeline
    }
    return pipeline
}

func ensureGradedWorldPresentPipeline(
    device: MTLDevice,
    colorFormat: MTLPixelFormat
) -> MTLRenderPipelineState? {
    let key = PresentPipelineKey(deviceAddress: objectAddress(device), colorFormat: colorFormat)
    if let cached = NativeState.gradedWorldPresentPipelines[key] {
        return cached
    }
    let pipeline = buildPresentPipeline(
        device: device,
        colorFormat: colorFormat,
        fragmentName: "metallum_spatial_graded_world_fs",
        vertexName: "metallum_offscreen_vs"
    )
    if let pipeline {
        NativeState.gradedWorldPresentPipelines[key] = pipeline
    }
    return pipeline
}

func ensureGradedActualWorldPresentPipeline(
    device: MTLDevice,
    colorFormat: MTLPixelFormat
) -> MTLRenderPipelineState? {
    let key = PresentPipelineKey(deviceAddress: objectAddress(device), colorFormat: colorFormat)
    if let cached = NativeState.gradedActualWorldPresentPipelines[key] {
        return cached
    }
    let pipeline = buildPresentPipeline(
        device: device,
        colorFormat: colorFormat,
        fragmentName: "metallum_actual_spatial_graded_world_fs",
        vertexName: "metallum_offscreen_vs"
    )
    if let pipeline {
        NativeState.gradedActualWorldPresentPipelines[key] = pipeline
    }
    return pipeline
}

func ensureGradedNativeWorldUiPipeline(device: MTLDevice) -> MTLRenderPipelineState? {
    let key = objectAddress(device)
    if let cached = NativeState.gradedNativeWorldUiPipelines[key] {
        return cached
    }
    let pipeline = buildDualPresentPipeline(
        device: device,
        fragmentName: "metallum_native_graded_world_ui_fs"
    )
    if let pipeline {
        NativeState.gradedNativeWorldUiPipelines[key] = pipeline
    }
    return pipeline
}

func ensureGradedActualNativeWorldUiPipeline(device: MTLDevice) -> MTLRenderPipelineState? {
    let key = objectAddress(device)
    if let cached = NativeState.gradedActualNativeWorldUiPipelines[key] {
        return cached
    }
    let pipeline = buildDualPresentPipeline(
        device: device,
        fragmentName: "metallum_actual_native_graded_world_ui_fs"
    )
    if let pipeline {
        NativeState.gradedActualNativeWorldUiPipelines[key] = pipeline
    }
    return pipeline
}

func ensureActualHdrUiOnlyPipeline(
    device: MTLDevice,
    colorFormat: MTLPixelFormat
) -> MTLRenderPipelineState? {
    let key = PresentPipelineKey(deviceAddress: objectAddress(device), colorFormat: colorFormat)
    if let cached = NativeState.actualHdrUiOnlyPipelines[key] {
        return cached
    }
    let pipeline = buildPresentPipeline(
        device: device,
        colorFormat: colorFormat,
        fragmentName: "metallum_actual_hdr_ui_only_fs"
    )
    if let pipeline {
        NativeState.actualHdrUiOnlyPipelines[key] = pipeline
    }
    return pipeline
}

func ensureActualHdrLinearUiOnlyPipeline(
    device: MTLDevice,
    colorFormat: MTLPixelFormat
) -> MTLRenderPipelineState? {
    let key = PresentPipelineKey(deviceAddress: objectAddress(device), colorFormat: colorFormat)
    if let cached = NativeState.actualHdrLinearUiOnlyPipelines[key] {
        return cached
    }
    let pipeline = buildPresentPipeline(
        device: device,
        colorFormat: colorFormat,
        fragmentName: "metallum_actual_hdr_linear_ui_only_fs"
    )
    if let pipeline {
        NativeState.actualHdrLinearUiOnlyPipelines[key] = pipeline
    }
    return pipeline
}

func buildPresentSampler(device: MTLDevice, filter: MTLSamplerMinMagFilter) -> MTLSamplerState? {
    let descriptor = MTLSamplerDescriptor()
    descriptor.minFilter = filter
    descriptor.magFilter = filter
    descriptor.mipFilter = .notMipmapped
    descriptor.sAddressMode = .clampToEdge
    descriptor.tAddressMode = .clampToEdge
    return device.makeSamplerState(descriptor: descriptor)
}

func presentSamplers(device: MTLDevice) -> (nearest: MTLSamplerState, linear: MTLSamplerState)? {
    let key = objectAddress(device)
    if let nearest = NativeState.presentNearestSamplers[key],
       let linear = NativeState.presentLinearSamplers[key] {
        return (nearest, linear)
    }
    guard let nearest = buildPresentSampler(device: device, filter: .nearest),
          let linear = buildPresentSampler(device: device, filter: .linear) else {
        return nil
    }
    NativeState.presentNearestSamplers[key] = nearest
    NativeState.presentLinearSamplers[key] = linear
    return (nearest, linear)
}

func ensureClearColorDepthPipeline(_ device: MTLDevice, _ colorFormat: MTLPixelFormat, _ depthFormat: MTLPixelFormat, _ writeColor: Bool = true) -> MTLRenderPipelineState? {
    let key = PipelineVariantKey(deviceAddress: objectAddress(device), colorFormat: colorFormat, depthFormat: depthFormat, writeColor: writeColor)
    if let cached = NativeState.clearPipelines[key] {
        return cached
    }
    let pipeline = buildClearPipeline(device: device, colorFormat: colorFormat, depthFormat: depthFormat, writeColor: writeColor)
    if let pipeline {
        NativeState.clearPipelines[key] = pipeline
    }
    return pipeline
}

func probeBuiltinPipelineCacheHits(device: MTLDevice) -> Int {
    var hits = 0
    hits += ensureSodiumLightPatchPipeline(device: device) == nil ? 0 : 1
    hits += ensurePresentPipeline(device: device, colorFormat: .bgra8Unorm) == nil ? 0 : 1
    hits += ensureClearColorDepthPipeline(device, .bgra8Unorm, .depth32Float) == nil ? 0 : 1
    hits += ensureClearColorDepthPipeline(device, .rgba8Unorm, .depth32Float) == nil ? 0 : 1
    hits += ensureClearColorDepthPipeline(device, .bgra8Unorm, .invalid) == nil ? 0 : 1
    return hits
}
