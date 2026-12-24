import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

func ensureTemporalWorkspace(
    device: MTLDevice,
    sourcePixelFormat: MTLPixelFormat,
    inputWidth: Int,
    inputHeight: Int,
    outputWidth: Int,
    outputHeight: Int,
    usesDynamicInputContent: Bool
) -> MetallumTemporalWorkspace? {
    let key = TemporalWorkspaceKey(
        deviceAddress: objectAddress(device),
        sourcePixelFormat: sourcePixelFormat,
        inputWidth: inputWidth,
        inputHeight: inputHeight,
        outputWidth: outputWidth,
        outputHeight: outputHeight,
        usesDynamicInputContent: usesDynamicInputContent
    )
    if let cached = NativeState.temporalWorkspaces[key] {
        touchTemporalWorkspace(cached)
        return cached
    }
    guard #available(macOS 14.4, *),
          MTLFXTemporalScalerDescriptor.supportsDevice(device),
          sourcePixelFormat == .rgba8Unorm || sourcePixelFormat == .rgba16Float else {
        return nil
    }
    let descriptor = MTLFXTemporalScalerDescriptor()
    descriptor.colorTextureFormat = sourcePixelFormat
    descriptor.depthTextureFormat = .depth32Float
    descriptor.motionTextureFormat = .rg16Float
    descriptor.outputTextureFormat = sourcePixelFormat
    descriptor.inputWidth = inputWidth
    descriptor.inputHeight = inputHeight
    descriptor.outputWidth = outputWidth
    descriptor.outputHeight = outputHeight
    if usesDynamicInputContent {
        // MetalFX dynamic resolution keeps every assigned texture at the
        // descriptor extent and moves only the active content rectangle.  The
        // API expresses scale as output/input (1.0 at native resolution).
        guard inputWidth == outputWidth,
              inputHeight == outputHeight else {
            return nil
        }
        let supportedMinimum = MTLFXTemporalScalerDescriptor
            .supportedInputContentMinScale(device: device)
        let supportedMaximum = MTLFXTemporalScalerDescriptor
            .supportedInputContentMaxScale(device: device)
        guard supportedMinimum.isFinite,
              supportedMaximum.isFinite,
              supportedMinimum <= 1.0,
              // The public Dynamic preset bottoms out at 50% input scale.
              supportedMaximum >= 2.0,
              supportedMinimum <= supportedMaximum else {
            return nil
        }
        descriptor.isInputContentPropertiesEnabled = true
        descriptor.inputContentMinScale = supportedMinimum
        descriptor.inputContentMaxScale = supportedMaximum
    }
    descriptor.isReactiveMaskTextureEnabled = true
    descriptor.reactiveMaskTextureFormat = .r8Unorm
    descriptor.isAutoExposureEnabled = false
    // DRS changes the input extent during live gameplay. A synchronous
    // MetalFX initialization compiles the scaler on this render-thread call
    // and turns every scale step into a visible hitch. Let MetalFX bring up
    // its interim scaler asynchronously instead; Apple guarantees equivalent
    // output quality while the optimized scaler compiles in the background.
    descriptor.requiresSynchronousInitialization = false
    guard let scaler = descriptor.makeTemporalScaler(device: device) else {
        return nil
    }
    let dynamicColorInput: MTLTexture?
    if usesDynamicInputContent {
        let inputDescriptor = MTLTextureDescriptor.texture2DDescriptor(
            pixelFormat: sourcePixelFormat,
            width: inputWidth,
            height: inputHeight,
            mipmapped: false
        )
        inputDescriptor.storageMode = .private
        inputDescriptor.hazardTrackingMode = .tracked
        // The texture is populated by a GPU blit and then read by MetalFX.
        // MTLTextureUsage has no separate blit-destination flag.
        inputDescriptor.usage = scaler.colorTextureUsage.union([.shaderRead])
        guard let input = device.makeTexture(descriptor: inputDescriptor) else {
            return nil
        }
        input.label = "Metallum MetalFX temporal dynamic color input"
        dynamicColorInput = input
    } else {
        dynamicColorInput = nil
    }
    let outputDescriptor = MTLTextureDescriptor.texture2DDescriptor(
        pixelFormat: sourcePixelFormat,
        width: outputWidth,
        height: outputHeight,
        mipmapped: false
    )
    outputDescriptor.storageMode = .private
    outputDescriptor.hazardTrackingMode = .tracked
    outputDescriptor.usage = scaler.outputTextureUsage.union([.shaderRead, .renderTarget])
    guard let output = device.makeTexture(descriptor: outputDescriptor) else {
        return nil
    }
    output.label = "Metallum MetalFX temporal output"
    let workspace = MetallumTemporalWorkspace(
        sourcePixelFormat: sourcePixelFormat,
        inputWidth: inputWidth,
        inputHeight: inputHeight,
        outputWidth: outputWidth,
        outputHeight: outputHeight,
        scaler: scaler,
        dynamicColorInput: dynamicColorInput,
        output: output
    )
    NativeState.temporalWorkspaces[key] = workspace
    touchTemporalWorkspace(workspace)
    evictInactiveTemporalWorkspaceIfNeeded(deviceAddress: key.deviceAddress, retaining: key)
    NSLog(
        "[metallum] Apple MetalFX temporal scaler ready: %dx%d -> %dx%d, dynamic input %d, color %lu, color/depth/motion/reactive/output usage %lu/%lu/%lu/%lu/%lu",
        inputWidth,
        inputHeight,
        outputWidth,
        outputHeight,
        usesDynamicInputContent ? 1 : 0,
        sourcePixelFormat.rawValue,
        scaler.colorTextureUsage.rawValue,
        scaler.depthTextureUsage.rawValue,
        scaler.motionTextureUsage.rawValue,
        scaler.reactiveTextureUsage.rawValue,
        scaler.outputTextureUsage.rawValue
    )
    return workspace
}

/**
 * Gives the frame-interpolation coordinator the exact Temporal scaler
 * owned by the renderer workspace cache, without exposing the cache's private
 * resource/lifetime implementation across native source files.
 */
func temporalScalerForFrameInterpolation(
    device: MTLDevice,
    sourcePixelFormat: MTLPixelFormat,
    inputWidth: Int,
    inputHeight: Int,
    outputWidth: Int,
    outputHeight: Int,
    usesDynamicInputContent: Bool = false
) -> AnyObject? {
    guard #available(macOS 14.4, *) else { return nil }
    return ensureTemporalWorkspace(
        device: device,
        sourcePixelFormat: sourcePixelFormat,
        inputWidth: inputWidth,
        inputHeight: inputHeight,
        outputWidth: outputWidth,
        outputHeight: outputHeight,
        usesDynamicInputContent: usesDynamicInputContent
    )?.scaler
}

private func touchTemporalWorkspace(_ workspace: MetallumTemporalWorkspace) {
    NativeState.temporalWorkspaceUseToken &+= 1
    workspace.lastUseToken = NativeState.temporalWorkspaceUseToken
}

private func evictInactiveTemporalWorkspaceIfNeeded(
    deviceAddress: UInt,
    retaining workspaceKey: TemporalWorkspaceKey
) {
    let deviceWorkspaces = NativeState.temporalWorkspaces.filter {
        $0.key.deviceAddress == deviceAddress
    }
    guard deviceWorkspaces.count > NativeState.temporalWorkspaceCacheCapacityPerDevice,
          let stale = deviceWorkspaces
            .filter({ $0.key != workspaceKey })
            .min(by: { $0.value.lastUseToken < $1.value.lastUseToken })
    else {
        return
    }
    NativeState.temporalWorkspaces.removeValue(forKey: stale.key)
}

func temporalWorkspace(
    device: MTLDevice,
    sourcePixelFormat: MTLPixelFormat,
    inputWidth: Int,
    inputHeight: Int,
    outputWidth: Int,
    outputHeight: Int,
    usesDynamicInputContent: Bool
) -> MetallumTemporalWorkspace? {
    NativeState.temporalWorkspaces[TemporalWorkspaceKey(
        deviceAddress: objectAddress(device),
        sourcePixelFormat: sourcePixelFormat,
        inputWidth: inputWidth,
        inputHeight: inputHeight,
        outputWidth: outputWidth,
        outputHeight: outputHeight,
        usesDynamicInputContent: usesDynamicInputContent
    )]
}

@available(macOS 14.4, *)
private func encodeTemporalFirstPersonInputs(
    commandBuffer: MTLCommandBuffer,
    workspace: MetallumTemporalWorkspace,
    inputs: MetallumTemporalScalingInputs,
    renderWidth: Int,
    renderHeight: Int,
    fence: MTLFence?
) -> (motion: MTLTexture, reactive: MTLTexture)? {
    guard let handDepth = inputs.firstPersonDepth else {
        return (inputs.motion, inputs.reactive)
    }
    let device = commandBuffer.device
    let key = objectAddress(device)
    let pipeline: MTLComputePipelineState
    if let cached = NativeState.temporalFirstPersonPipelines[key] {
        pipeline = cached
    } else {
        guard let library = try? resolveBuiltinShaderLibrary(device: device, shaderSet: .temporalDiagnostics),
              let function = library.makeFunction(name: "metallum_temporal_mask_first_person"),
              let created = try? device.makeComputePipelineState(function: function) else {
            return nil
        }
        NativeState.temporalFirstPersonPipelines[key] = created
        pipeline = created
    }
    if workspace.firstPersonInputs == nil {
        func makeInput(_ source: MTLTexture, usage: MTLTextureUsage, label: String) -> MTLTexture? {
            let descriptor = MTLTextureDescriptor.texture2DDescriptor(
                pixelFormat: source.pixelFormat, width: workspace.inputWidth,
                height: workspace.inputHeight, mipmapped: false
            )
            descriptor.storageMode = .private
            descriptor.hazardTrackingMode = .tracked
            descriptor.usage = usage.union([.shaderWrite, .shaderRead])
            let texture = device.makeTexture(descriptor: descriptor)
            texture?.label = label
            return texture
        }
        guard let motion = makeInput(inputs.motion, usage: workspace.scaler.motionTextureUsage,
                                     label: "Metallum temporal first-person motion"),
              let reactive = makeInput(inputs.reactive, usage: workspace.scaler.reactiveTextureUsage,
                                        label: "Metallum temporal first-person reactive mask") else {
            return nil
        }
        workspace.firstPersonInputs = (motion, reactive)
    }
    guard let masked = workspace.firstPersonInputs,
          let encoder = trackedMakeComputeCommandEncoder(commandBuffer, descriptor: MTLComputePassDescriptor()) else {
        return nil
    }
    encoder.label = "Metallum temporal first-person inputs"
    if let fence { encoder.waitForFence(fence) }
    encoder.setComputePipelineState(pipeline)
    encoder.setTexture(handDepth, index: 0)
    encoder.setTexture(inputs.motion, index: 1)
    encoder.setTexture(inputs.reactive, index: 2)
    encoder.setTexture(masked.motion, index: 3)
    encoder.setTexture(masked.reactive, index: 4)
    encoder.dispatchThreads(
        MTLSize(width: renderWidth, height: renderHeight, depth: 1),
        threadsPerThreadgroup: MTLSize(width: pipeline.threadExecutionWidth, height: 4, depth: 1)
    )
    if let fence { encoder.updateFence(fence) }
    trackedEndEncoding(encoder)
    return masked
}

@available(macOS 14.4, *)
func encodeTemporalScale(
    commandBuffer: MTLCommandBuffer,
    colorTexture: MTLTexture,
    inputs: MetallumTemporalScalingInputs,
    globalFence: MTLFence?,
    frame: MetallumRendererFrameStateSnapshot
) -> MTLTexture? {
    // MetalFX expects displacement in raster pixels. The right-handed
    // world projection moves X opposite to the packet jitter. SPIRV-Cross
    // flips the world vertex Y, so raster Y already matches the packet.
    let renderWidth = Int(frame.renderWidth)
    let renderHeight = Int(frame.renderHeight)
    let displayWidth = Int(frame.displayWidth)
    let displayHeight = Int(frame.displayHeight)
    let dynamic = frame.featureMask & MetallumFrameStateAbiV4.dynamicTemporalBit != 0
    let inputWidth = dynamic ? displayWidth : renderWidth
    let inputHeight = dynamic ? displayHeight : renderHeight
    guard frame.featureMask & MetallumFrameStateAbiV4.temporalBit != 0,
          colorTexture.width == renderWidth, colorTexture.height == renderHeight,
          inputs.worldDepth.width == inputWidth, inputs.worldDepth.height == inputHeight,
          inputs.worldDepth.pixelFormat == .depth32Float,
          inputs.motion.width == inputWidth, inputs.motion.height == inputHeight,
          inputs.motion.pixelFormat == .rg16Float,
          inputs.reactive.width == inputWidth, inputs.reactive.height == inputHeight,
          inputs.reactive.pixelFormat == .r8Unorm,
          colorTexture.device === commandBuffer.device,
          let workspace = ensureTemporalWorkspace(
            device: commandBuffer.device,
            sourcePixelFormat: colorTexture.pixelFormat,
            inputWidth: inputWidth, inputHeight: inputHeight,
            outputWidth: displayWidth, outputHeight: displayHeight,
            usesDynamicInputContent: dynamic
          ),
          inputs.worldDepth.usage.isSuperset(of: workspace.scaler.depthTextureUsage),
          workspace.output.usage.isSuperset(of: workspace.scaler.outputTextureUsage) else {
        return nil
    }
    let colorInput: MTLTexture
    if dynamic {
        let contentScaleX = Float(displayWidth) / Float(renderWidth)
        let contentScaleY = Float(displayHeight) / Float(renderHeight)
        guard contentScaleX >= workspace.scaler.inputContentMinScale - 1.0e-3,
              contentScaleY >= workspace.scaler.inputContentMinScale - 1.0e-3,
              contentScaleX <= workspace.scaler.inputContentMaxScale + 1.0e-3,
              contentScaleY <= workspace.scaler.inputContentMaxScale + 1.0e-3,
              let dynamicColorInput = workspace.dynamicColorInput,
              let blit = trackedMakeBlitCommandEncoder(commandBuffer) else {
            return nil
        }
        blit.label = "Metallum temporal dynamic color pack"
        if let globalFence { blit.waitForFence(globalFence) }
        blit.copy(
            from: colorTexture,
            sourceSlice: 0,
            sourceLevel: 0,
            sourceOrigin: .init(),
            sourceSize: MTLSize(width: renderWidth, height: renderHeight, depth: 1),
            to: dynamicColorInput,
            destinationSlice: 0,
            destinationLevel: 0,
            destinationOrigin: .init()
        )
        if let globalFence { blit.updateFence(globalFence) }
        trackedEndEncoding(blit)
        colorInput = dynamicColorInput
    } else {
        colorInput = colorTexture
    }

    // Preserve the original world motion for FI and use first-person coverage
    // only for the scaler that sees the already-composited hand color.
    guard colorInput.usage.isSuperset(of: workspace.scaler.colorTextureUsage),
          let mask = encodeTemporalFirstPersonInputs(
            commandBuffer: commandBuffer, workspace: workspace, inputs: inputs,
            renderWidth: renderWidth, renderHeight: renderHeight, fence: globalFence
          ),
          mask.motion.usage.isSuperset(of: workspace.scaler.motionTextureUsage),
          mask.reactive.usage.isSuperset(of: workspace.scaler.reactiveTextureUsage) else {
        return nil
    }
    workspace.preparedUiSeed = nil
    workspace.scaler.colorTexture = colorInput
    workspace.scaler.depthTexture = inputs.worldDepth
    workspace.scaler.motionTexture = mask.motion
    workspace.scaler.reactiveMaskTexture = mask.reactive
    workspace.scaler.inputContentWidth = renderWidth
    workspace.scaler.inputContentHeight = renderHeight
    workspace.scaler.outputTexture = workspace.output
    workspace.scaler.preExposure = frame.preExposure > 0 && frame.preExposure.isFinite
        ? frame.preExposure
        : 1.0
    workspace.scaler.jitterOffsetX = -frame.jitterX
    workspace.scaler.jitterOffsetY = frame.jitterY
    workspace.scaler.motionVectorScaleX = 1.0
    workspace.scaler.motionVectorScaleY = 1.0
    workspace.scaler.isDepthReversed = true
    workspace.scaler.reset = frame.resetMask != 0
    workspace.scaler.fence = globalFence
    let timing = beginExternalGpuTiming(commandBuffer: commandBuffer, stage: .metalFx, fence: globalFence)
    workspace.scaler.encode(commandBuffer: commandBuffer)
    workspace.outputCommandBuffer = commandBuffer
    endExternalGpuTiming(timing, commandBuffer: commandBuffer, fence: globalFence)
    return workspace.output
}

/** Reads the two pixels bound to MetalFX for the standalone GPU regression. */
@_cdecl("metallum_temporal_scaler_input_validation_v1")
public func metallum_temporal_scaler_input_validation_v1(
    _ producer: MTLCommandBuffer, _ source: MTLTexture, _ buffer: MTLBuffer, _ fence: MTLFence
) -> Int32 {
    guard #available(macOS 14.4, *),
          let frame = NativeState.rendererFrameState.snapshot(),
          let workspace = NativeState.temporalWorkspaces.values.first(where: {
              $0.outputCommandBuffer === producer && $0.sourcePixelFormat == source.pixelFormat
          }),
          let depth = workspace.scaler.depthTexture,
          let motion = workspace.scaler.motionTexture,
          let reactive = workspace.scaler.reactiveMaskTexture,
          buffer.device === producer.device, buffer.length >= 768,
          let blit = producer.makeBlitCommandEncoder() else { return 0 }
    blit.waitForFence(fence)
    let origin = MTLOrigin(x: Int(frame.renderWidth) / 2, y: Int(frame.renderHeight) / 2, z: 0)
    for (index, texture) in [depth, motion, reactive].enumerated() {
        blit.copy(
            from: texture, sourceSlice: 0, sourceLevel: 0, sourceOrigin: origin,
            sourceSize: MTLSize(width: 2, height: 1, depth: 1), to: buffer,
            destinationOffset: index * 256, destinationBytesPerRow: 256, destinationBytesPerImage: 256
        )
    }
    blit.endEncoding()
    return 1
}

func currentTemporalOutput(
    commandBuffer: MTLCommandBuffer,
    inputTexture: MTLTexture,
    outputWidth: Int,
    outputHeight: Int
) -> MTLTexture? {
    let dynamicWorkspace = temporalWorkspace(
        device: commandBuffer.device,
        sourcePixelFormat: inputTexture.pixelFormat,
        inputWidth: outputWidth,
        inputHeight: outputHeight,
        outputWidth: outputWidth,
        outputHeight: outputHeight,
        usesDynamicInputContent: true
    )
    let fixedWorkspace = temporalWorkspace(
        device: commandBuffer.device,
        sourcePixelFormat: inputTexture.pixelFormat,
        inputWidth: inputTexture.width,
        inputHeight: inputTexture.height,
        outputWidth: outputWidth,
        outputHeight: outputHeight,
        usesDynamicInputContent: false
    )
    for workspace in [dynamicWorkspace, fixedWorkspace].compactMap({ $0 }) {
        if metallumOutputIsCurrent(workspace.outputCommandBuffer, commandBuffer),
           workspace.sourcePixelFormat == inputTexture.pixelFormat {
            return workspace.output
        }
    }
    return nil
}
