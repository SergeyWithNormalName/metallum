import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

func ensureSpatialWorkspace(
    device: MTLDevice,
    sourcePixelFormat: MTLPixelFormat,
    inputWidth: Int,
    inputHeight: Int,
    outputWidth: Int,
    outputHeight: Int,
    inputPixelFormat: MTLPixelFormat,
    outputPixelFormat: MTLPixelFormat,
    colorProcessingMode: MTLFXSpatialScalerColorProcessingMode,
    convertsLinearToPerceptual: Bool,
    usesDirectOutput: Bool
) -> MetallumSpatialWorkspace? {
    let key = objectAddress(device)
    if let cached = NativeState.spatialWorkspaces[key],
       cached.sourcePixelFormat == sourcePixelFormat,
       cached.inputWidth == inputWidth,
       cached.inputHeight == inputHeight,
       cached.outputWidth == outputWidth,
       cached.outputHeight == outputHeight,
       cached.inputPixelFormat == inputPixelFormat,
       cached.outputPixelFormat == outputPixelFormat,
       cached.colorProcessingMode == colorProcessingMode,
       cached.convertsLinearToPerceptual == convertsLinearToPerceptual,
       cached.usesDirectOutput == usesDirectOutput {
        return cached
    }

    guard MTLFXSpatialScalerDescriptor.supportsDevice(device) else {
        return nil
    }
    let descriptor = MTLFXSpatialScalerDescriptor()
    descriptor.inputWidth = inputWidth
    descriptor.inputHeight = inputHeight
    descriptor.outputWidth = outputWidth
    descriptor.outputHeight = outputHeight
    descriptor.colorTextureFormat = inputPixelFormat
    descriptor.outputTextureFormat = outputPixelFormat
    descriptor.colorProcessingMode = colorProcessingMode
    guard let scaler = descriptor.makeSpatialScaler(device: device) else {
        NSLog(
            "[metallum] Failed to create MetalFX spatial scaler for %dx%d -> %dx%d, format %lu",
            inputWidth,
            inputHeight,
            outputWidth,
            outputHeight,
            inputPixelFormat.rawValue
        )
        return nil
    }

    var perceptualInput: MTLTexture?
    if sourcePixelFormat != inputPixelFormat || convertsLinearToPerceptual {
        let inputDescriptor = MTLTextureDescriptor.texture2DDescriptor(
            pixelFormat: inputPixelFormat,
            width: inputWidth,
            height: inputHeight,
            mipmapped: false
        )
        inputDescriptor.storageMode = .private
        inputDescriptor.hazardTrackingMode = .tracked
        inputDescriptor.usage = scaler.colorTextureUsage.union([.renderTarget, .shaderRead])
        guard let allocated = device.makeTexture(descriptor: inputDescriptor) else {
            NSLog("[metallum] Failed to allocate MetalFX perceptual input")
            return nil
        }
        allocated.label = "Metallum MetalFX perceptual input"
        perceptualInput = allocated
    }

    var output: MTLTexture?
    if !usesDirectOutput {
        let textureDescriptor = MTLTextureDescriptor.texture2DDescriptor(
            pixelFormat: outputPixelFormat,
            width: outputWidth,
            height: outputHeight,
            mipmapped: false
        )
        textureDescriptor.storageMode = .private
        textureDescriptor.hazardTrackingMode = .tracked
        textureDescriptor.usage = scaler.outputTextureUsage.union([.shaderRead, .renderTarget])
        guard let allocated = device.makeTexture(descriptor: textureDescriptor) else {
            NSLog("[metallum] Failed to allocate MetalFX spatial output")
            return nil
        }
        allocated.label = "Metallum MetalFX spatial output"
        output = allocated
    }

    let workspace = MetallumSpatialWorkspace(
        sourcePixelFormat: sourcePixelFormat,
        inputWidth: inputWidth,
        inputHeight: inputHeight,
        outputWidth: outputWidth,
        outputHeight: outputHeight,
        inputPixelFormat: inputPixelFormat,
        outputPixelFormat: outputPixelFormat,
        colorProcessingMode: colorProcessingMode,
        convertsLinearToPerceptual: convertsLinearToPerceptual,
        scaler: scaler,
        perceptualInput: perceptualInput,
        output: output,
        usesDirectOutput: usesDirectOutput
    )
    NativeState.spatialWorkspaces[key] = workspace
    NSLog(
        "[metallum] MetalFX spatial scaler ready: %dx%d -> %dx%d, input format %lu, output format %lu, direct output %d, input usage %lu, output usage %lu",
        inputWidth,
        inputHeight,
        outputWidth,
        outputHeight,
        inputPixelFormat.rawValue,
        outputPixelFormat.rawValue,
        usesDirectOutput ? 1 : 0,
        scaler.colorTextureUsage.rawValue,
        scaler.outputTextureUsage.rawValue
    )
    return workspace
}

func currentSpatialOutput(
    device: MTLDevice,
    inputTexture: MTLTexture,
    outputWidth: Int,
    outputHeight: Int
) -> MTLTexture? {
    guard let workspace = NativeState.spatialWorkspaces[objectAddress(device)],
          workspace.inputWidth == inputTexture.width,
          workspace.inputHeight == inputTexture.height,
          workspace.outputWidth == outputWidth,
          workspace.outputHeight == outputHeight,
          workspace.sourcePixelFormat == inputTexture.pixelFormat,
          let output = workspace.output,
          output.width == outputWidth,
          output.height == outputHeight else {
        return nil
    }
    return output
}

func currentSpatialOutput(
    commandBuffer: MTLCommandBuffer,
    inputTexture: MTLTexture,
    outputWidth: Int,
    outputHeight: Int
) -> MTLTexture? {
    guard let workspace = NativeState.spatialWorkspaces[objectAddress(commandBuffer.device)],
          metallumOutputIsCurrent(workspace.outputCommandBuffer, commandBuffer) else {
        return nil
    }
    return currentSpatialOutput(
        device: commandBuffer.device,
        inputTexture: inputTexture,
        outputWidth: outputWidth,
        outputHeight: outputHeight
    )
}

/** Weak object identity rejects a recycled Metal command-buffer address. */
func metallumOutputIsCurrent(_ owner: AnyObject?, _ commandBuffer: AnyObject) -> Bool {
    owner === commandBuffer
}
