import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

@_cdecl("metallum_MTLCommandBuffer_encodeHdrUiBackdrop")
public func metallum_MTLCommandBuffer_encodeHdrUiBackdrop(
    _ commandBuffer: MTLCommandBuffer,
    _ sourceTexture: MTLTexture,
    _ destinationTexture: MTLTexture,
    _ sceneDepthTexture: MTLTexture?,
    _ semanticTexture: MTLTexture?,
    _ globalFence: MTLFence?,
    _ sourceEncoding: Int32,
    _ materialGenerationActive: Int32,
    _ spatialScalingEnabled: Int32,
    _ hdrPrecomposeEnabled: Int32,
    _ perceptualScalingEnabled: Int32,
    _ deferHdrUiSeed: Int32,
    _ currentHeadroom: Float,
    _ hdrStrength: Float,
    _ bloomStrength: Float
) -> Int32 {
    return autoreleasepool {
        // Prepared spatial outputs are single-use and command-buffer scoped.
        // Any new backdrop request invalidates an unconsumed record before it
        // can be mistaken for this frame's MetalFX output.
        clearPreparedHdrUiSeed(device: commandBuffer.device)
        guard
            (0...2).contains(sourceEncoding),
            (0...1).contains(materialGenerationActive),
            sourceTexture.width > 0,
            sourceTexture.height > 0,
            (destinationTexture.pixelFormat == .rgba8Unorm || destinationTexture.pixelFormat == .bgra8Unorm || destinationTexture.pixelFormat == .rgba16Float),
            sourceTexture.textureType == .type2D,
            destinationTexture.textureType == .type2D,
            sourceTexture.sampleCount == 1,
            destinationTexture.sampleCount == 1,
            sourceTexture.usage.contains(.shaderRead),
            destinationTexture.usage.contains(.renderTarget),
            objectAddress(sourceTexture) != objectAddress(destinationTexture),
            objectAddress(sourceTexture.device) == objectAddress(commandBuffer.device),
            objectAddress(destinationTexture.device) == objectAddress(commandBuffer.device),
            globalFence == nil || objectAddress(globalFence!.device) == objectAddress(commandBuffer.device)
        else {
            return 0
        }

        let backdropSource: MTLTexture
        var backdropEncoding = sourceEncoding
        let effectiveHeadroom = min(
            max(1.0, currentHeadroom.isFinite ? currentHeadroom : 1.0),
            8.0
        )
        let effectiveHdrStrength = hdrStrength.isFinite
            ? min(max(hdrStrength, 0.0), 2.0)
            : 1.0
        let effectiveBloomStrength = bloomStrength.isFinite
            ? min(max(bloomStrength, 0.0), 1.0)
            : 0.22
        let compatibleDepth = sceneDepthTexture != nil
            && sceneDepthTexture!.textureType == .type2D
            && sceneDepthTexture!.sampleCount == 1
            && sceneDepthTexture!.usage.contains(.shaderRead)
            && objectAddress(sceneDepthTexture!.device) == objectAddress(commandBuffer.device)
            && sceneDepthTexture!.width == sourceTexture.width
            && sceneDepthTexture!.height == sourceTexture.height
            && (sceneDepthTexture!.pixelFormat == .depth32Float
                || sceneDepthTexture!.pixelFormat == .depth32Float_stencil8)
        let compatibleSemantic = semanticTexture == nil
            || (semanticTexture!.textureType == .type2D
                && semanticTexture!.sampleCount == 1
                && semanticTexture!.usage.contains(.shaderRead)
                && objectAddress(semanticTexture!.device) == objectAddress(commandBuffer.device)
                && semanticTexture!.width == sourceTexture.width
                && semanticTexture!.height == sourceTexture.height
                && semanticTexture!.pixelFormat == .rgba8Unorm)
        let materialContractActive = materialGenerationActive != 0
        let actualHdrGeneration = materialContractActive
            && sourceEncoding == 2
        let canPrecomposeActualHdr = hdrPrecomposeEnabled != 0
            && actualHdrGeneration
            && sourceTexture.pixelFormat == .rgba16Float
            && sourceEncoding == 2
        let canPrecomposeLegacyHdr = hdrPrecomposeEnabled != 0
            && !materialContractActive
            && sourceTexture.pixelFormat == .rgba16Float
            && compatibleDepth
            && compatibleSemantic
        let canPrecomposeHdr = canPrecomposeActualHdr || canPrecomposeLegacyHdr
        let temporalFrame: MetallumRendererFrameStateSnapshot?
        if #available(macOS 14.4, *) {
            temporalFrame = NativeState.rendererFrameState.snapshot()
        } else {
            temporalFrame = nil
        }
        let temporalScalingActive = temporalFrame.map {
            $0.featureMask & MetallumFrameStateAbiV4.temporalBit != 0
        } ?? false
        let temporalInputs = NativeState.temporalScalingInputs
        let temporalScalingEnabled = temporalScalingActive
            && sceneDepthTexture != nil
            && temporalInputs?.producer === commandBuffer
            && temporalFrame.map { temporalInputs?.identity.matches($0) == true } == true
        let scalerExtent = worldScalerExtent(
            sourceTexture: sourceTexture,
            fallbackWidth: destinationTexture.width,
            fallbackHeight: destinationTexture.height
        )
        let scalerWidth = scalerExtent.width
        let scalerHeight = scalerExtent.height
        let uiMatchesSource = destinationTexture.width == sourceTexture.width
            && destinationTexture.height == sourceTexture.height
        let uiMatchesScaler = destinationTexture.width == scalerWidth
            && destinationTexture.height == scalerHeight
        // A Temporal frame must precompose at render resolution and hand that
        // texture to MetalFX. The native-resolution path below only owns
        // non-Temporal frames (or menu/loading frames before world depth exists),
        // where the UI seed has the scene's dimensions.
        if spatialScalingEnabled == 0 && !temporalScalingEnabled {
            if canPrecomposeHdr && uiMatchesSource {
                let composite = canPrecomposeActualHdr
                    ? encodeActualNativeHdrWorldUiComposite(
                        commandBuffer: commandBuffer,
                        sceneTexture: sourceTexture,
                        uiSeedTexture: destinationTexture,
                        globalFence: globalFence,
                        currentHeadroom: effectiveHeadroom,
                        hdrStrength: effectiveHdrStrength,
                        bloomStrength: effectiveBloomStrength
                      )
                    : encodeNativeHdrWorldUiComposite(
                        commandBuffer: commandBuffer,
                        sceneTexture: sourceTexture,
                        sceneDepthTexture: sceneDepthTexture!,
                        semanticTexture: semanticTexture,
                        uiSeedTexture: destinationTexture,
                        globalFence: globalFence,
                        sourceEncoding: sourceEncoding,
                        currentHeadroom: effectiveHeadroom,
                        hdrStrength: effectiveHdrStrength,
                        bloomStrength: effectiveBloomStrength
                      )
                guard composite != nil else { return -3 }
                return 4
            }
        }
        var hdrPrecomposed = false
        var temporalOutput: MTLTexture?
        if #available(macOS 14.4, *),
           spatialScalingEnabled == 0,
           let frame = temporalFrame,
           let inputs = temporalInputs,
           temporalScalingEnabled {
            let sceneDepthTexture = sceneDepthTexture!
            let temporalInput: MTLTexture
            if canPrecomposeHdr {
                guard let composite = canPrecomposeActualHdr
                    ? encodeActualSpatialHdrWorldComposite(
                        commandBuffer: commandBuffer,
                        sceneTexture: sourceTexture,
                        globalFence: globalFence,
                        currentHeadroom: effectiveHeadroom,
                        hdrStrength: effectiveHdrStrength,
                        bloomStrength: effectiveBloomStrength,
                        displayWidth: Int(frame.renderWidth),
                        displayHeight: Int(frame.renderHeight)
                    )
                    : encodeSpatialHdrWorldComposite(
                        commandBuffer: commandBuffer,
                        sceneTexture: sourceTexture,
                        sceneDepthTexture: sceneDepthTexture,
                        semanticTexture: semanticTexture,
                        globalFence: globalFence,
                        sourceEncoding: sourceEncoding,
                        currentHeadroom: effectiveHeadroom,
                        hdrStrength: effectiveHdrStrength,
                        bloomStrength: effectiveBloomStrength,
                        displayWidth: Int(frame.renderWidth),
                        displayHeight: Int(frame.renderHeight)
                    ) else {
                    return -3
                }
                temporalInput = composite
                hdrPrecomposed = true
            } else {
                temporalInput = sourceTexture
            }
            guard let output = encodeTemporalScale(
                commandBuffer: commandBuffer,
                colorTexture: temporalInput,
                inputs: inputs,
                globalFence: globalFence,
                frame: frame
            ) else {
                return -2
            }
            temporalOutput = output
        }
        // Temporal owns a reduced-resolution frame once it has produced its
        // display-sized history-aware output.  Running Spatial afterwards
        // would discard that output, turn Temporal jitter into visible
        // camera shimmer, and add a second full-screen upscale. Without
        // Temporal inputs, the backdrop can sample the current world directly.
        if spatialScalingEnabled != 0 {
            let useDirectPerceptualOutput = uiMatchesScaler && perceptualScalingEnabled != 0 && !canPrecomposeHdr
            let scalerInput: MTLTexture
            let scalerInputPixelFormat: MTLPixelFormat
            let scalerOutputPixelFormat: MTLPixelFormat
            let scalerColorProcessingMode: MTLFXSpatialScalerColorProcessingMode
            if canPrecomposeHdr {
                let composite = canPrecomposeActualHdr
                    ? encodeActualSpatialHdrWorldComposite(
                        commandBuffer: commandBuffer,
                        sceneTexture: sourceTexture,
                        globalFence: globalFence,
                        currentHeadroom: effectiveHeadroom,
                        hdrStrength: effectiveHdrStrength,
                        bloomStrength: effectiveBloomStrength,
                        displayWidth: scalerWidth,
                        displayHeight: scalerHeight
                      )
                    : encodeSpatialHdrWorldComposite(
                        commandBuffer: commandBuffer,
                        sceneTexture: sourceTexture,
                        sceneDepthTexture: sceneDepthTexture!,
                        semanticTexture: semanticTexture,
                        globalFence: globalFence,
                        sourceEncoding: sourceEncoding,
                        currentHeadroom: effectiveHeadroom,
                        hdrStrength: effectiveHdrStrength,
                        bloomStrength: effectiveBloomStrength,
                        displayWidth: scalerWidth,
                        displayHeight: scalerHeight
                      )
                guard let composite else {
                    return -3
                }
                scalerInput = composite
                scalerInputPixelFormat = composite.pixelFormat
                scalerOutputPixelFormat = composite.pixelFormat
                scalerColorProcessingMode = .hdr
                hdrPrecomposed = true
            } else if useDirectPerceptualOutput && sourceTexture.pixelFormat == .rgba16Float {
                scalerInput = sourceTexture
                scalerInputPixelFormat = .rgba8Unorm
                scalerOutputPixelFormat = .rgba8Unorm
                scalerColorProcessingMode = .perceptual
            } else {
                scalerInput = sourceTexture
                scalerInputPixelFormat = sourceTexture.pixelFormat
                scalerOutputPixelFormat = sourceTexture.pixelFormat
                scalerColorProcessingMode = sourceTexture.pixelFormat == .rgba16Float ? .hdr : .perceptual
            }
            guard
                scalerWidth >= sourceTexture.width,
                scalerHeight >= sourceTexture.height,
                scalerInputPixelFormat == .rgba8Unorm || scalerInputPixelFormat == .rgba16Float,
                let workspace = ensureSpatialWorkspace(
                    device: commandBuffer.device,
                    sourcePixelFormat: sourceTexture.pixelFormat,
                    inputWidth: scalerInput.width,
                    inputHeight: scalerInput.height,
                    outputWidth: scalerWidth,
                    outputHeight: scalerHeight,
                    inputPixelFormat: scalerInputPixelFormat,
                    outputPixelFormat: scalerOutputPixelFormat,
                    colorProcessingMode: scalerColorProcessingMode,
                    convertsLinearToPerceptual: sourceEncoding == 2
                        && !canPrecomposeHdr
                        && scalerColorProcessingMode == .perceptual,
                    usesDirectOutput: useDirectPerceptualOutput
                )
            else {
                return -2
            }

            let preparedScalerInput: MTLTexture
            if let perceptualInput = workspace.perceptualInput {
                guard let pipelines = ensureUiBackdropPipelines(device: commandBuffer.device),
                      let encoder = makeHdrPassEncoder(
                        commandBuffer: commandBuffer,
                        target: perceptualInput,
                        pipeline: pipelines.standard,
                        stage: .metalFx
                      ) else {
                    return -1
                }
                if let globalFence {
                    encoder.waitForFence(globalFence, before: .fragment)
                }
                encoder.setFragmentTexture(sourceTexture, index: 0)
                var uniforms = MetallumHdrUiBackdropUniforms(
                    sourceEncoding: UInt32(sourceEncoding)
                )
                withUnsafeBytes(of: &uniforms) { bytes in
                    encoder.setFragmentBytes(bytes.baseAddress!, length: bytes.count, index: 0)
                }
                encoder.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
                if let globalFence {
                    encoder.updateFence(globalFence, after: .fragment)
                }
                trackedEndEncoding(encoder)
                preparedScalerInput = perceptualInput
            } else {
                preparedScalerInput = scalerInput
            }

            let output: MTLTexture
            if useDirectPerceptualOutput {
                guard destinationTexture.usage.isSuperset(of: workspace.scaler.outputTextureUsage) else {
                    return -2
                }
                output = destinationTexture
                workspace.output = destinationTexture
            } else if let allocatedOutput = workspace.output {
                output = allocatedOutput
            } else {
                return -2
            }
            guard preparedScalerInput.usage.isSuperset(of: workspace.scaler.colorTextureUsage) else {
                return -2
            }
            workspace.scaler.colorTexture = preparedScalerInput
            workspace.scaler.inputContentWidth = scalerInput.width
            workspace.scaler.inputContentHeight = scalerInput.height
            workspace.scaler.outputTexture = output
            workspace.scaler.fence = globalFence
            let metalFxTiming = beginExternalGpuTiming(
                commandBuffer: commandBuffer,
                stage: .metalFx,
                fence: globalFence
            )
            workspace.scaler.encode(commandBuffer: commandBuffer)
            workspace.outputCommandBuffer = commandBuffer
            endExternalGpuTiming(
                metalFxTiming,
                commandBuffer: commandBuffer,
                fence: globalFence
            )
            if useDirectPerceptualOutput {
                // The scaler writes the tone-mapped scene directly into the
                // full-resolution GUI target. GUI rendering follows in the
                // same command buffer, so no full-resolution seed copy or
                // intermediate output texture is required on SDR displays.
                // MetalFX defines this complete display-referred composite as
                // opaque; the SDR present path intentionally consumes RGB and
                // writes drawable alpha 1, while GUI source-over remains valid.
                return 3
            } else if hdrPrecomposed {
                // Seed the GUI from the same full-resolution MetalFX HDR
                // result used by final presentation. The final shader can
                // reconstruct this quantized SDR seed directly from that
                // texture, eliminating a second raw-scene sample per pixel.
                if deferHdrUiSeed != 0 && uiMatchesScaler {
                    guard ensureUiBackdropPipelines(device: commandBuffer.device) != nil else {
                        return -1
                    }
                    workspace.preparedUiSeed = MetallumPreparedHdrUiSeed(
                        commandBuffer: commandBuffer,
                        sourceTextureAddress: objectAddress(sourceTexture),
                        destinationTextureAddress: objectAddress(destinationTexture),
                        sourceWidth: sourceTexture.width,
                        sourceHeight: sourceTexture.height,
                        outputWidth: destinationTexture.width,
                        outputHeight: destinationTexture.height,
                        output: output
                    )
                    return 2
                }
                backdropSource = output
                backdropEncoding = 2
            } else {
                backdropSource = output
            }
        } else if let temporalOutput {
            if hdrPrecomposed && deferHdrUiSeed != 0 && uiMatchesScaler {
                guard ensureUiBackdropPipelines(device: commandBuffer.device) != nil else {
                    return -1
                }
                let prepared = MetallumPreparedHdrUiSeed(
                    commandBuffer: commandBuffer,
                    sourceTextureAddress: objectAddress(sourceTexture),
                    destinationTextureAddress: objectAddress(destinationTexture),
                    sourceWidth: sourceTexture.width,
                    sourceHeight: sourceTexture.height,
                    outputWidth: destinationTexture.width,
                    outputHeight: destinationTexture.height,
                    output: temporalOutput
                )
                let dynamicWorkspace = temporalWorkspace(
                    device: commandBuffer.device,
                    sourcePixelFormat: sourceTexture.pixelFormat,
                    inputWidth: destinationTexture.width,
                    inputHeight: destinationTexture.height,
                    outputWidth: destinationTexture.width,
                    outputHeight: destinationTexture.height,
                    usesDynamicInputContent: true
                )
                let fixedWorkspace = temporalWorkspace(
                    device: commandBuffer.device,
                    sourcePixelFormat: sourceTexture.pixelFormat,
                    inputWidth: sourceTexture.width,
                    inputHeight: sourceTexture.height,
                    outputWidth: destinationTexture.width,
                    outputHeight: destinationTexture.height,
                    usesDynamicInputContent: false
                )
                guard let workspace = [dynamicWorkspace, fixedWorkspace]
                    .compactMap({ $0 })
                    .first(where: { objectAddress($0.output) == objectAddress(temporalOutput) }) else {
                    return -1
                }
                workspace.preparedUiSeed = prepared
                return 2
            }
            backdropSource = temporalOutput
            if hdrPrecomposed {
                backdropEncoding = 2
            }
        } else if canPrecomposeHdr {
            // With MetalFX off, reconstruct HDR at the world extent and sample
            // it into the physical GUI target.
            guard let output = canPrecomposeActualHdr
                ? encodeActualSpatialHdrWorldComposite(
                    commandBuffer: commandBuffer,
                    sceneTexture: sourceTexture,
                    globalFence: globalFence,
                    currentHeadroom: effectiveHeadroom,
                    hdrStrength: effectiveHdrStrength,
                    bloomStrength: effectiveBloomStrength,
                    displayWidth: sourceTexture.width,
                    displayHeight: sourceTexture.height
                  )
                : encodeSpatialHdrWorldComposite(
                    commandBuffer: commandBuffer,
                    sceneTexture: sourceTexture,
                    sceneDepthTexture: sceneDepthTexture!,
                    semanticTexture: semanticTexture,
                    globalFence: globalFence,
                    sourceEncoding: sourceEncoding,
                    currentHeadroom: effectiveHeadroom,
                    hdrStrength: effectiveHdrStrength,
                    bloomStrength: effectiveBloomStrength,
                    displayWidth: sourceTexture.width,
                    displayHeight: sourceTexture.height
                  ) else {
                return -3
            }
            NativeState.hdrWorkspaces[objectAddress(commandBuffer.device)]?.worldCompositeCommandBuffer = commandBuffer
            hdrPrecomposed = true
            backdropEncoding = 2
            backdropSource = output
        } else {
            backdropSource = sourceTexture
        }

        guard
            let pipelines = ensureUiBackdropPipelines(device: commandBuffer.device),
            let encoder = makeHdrPassEncoder(
                commandBuffer: commandBuffer,
                target: destinationTexture,
                pipeline: pipelines.standard,
                stage: .uiSeed
            )
        else {
            return -1
        }

        if let globalFence {
            // The wait must belong to the encoder that consumes the previous
            // producer. A wait-only encoder does not carry the dependency into
            // this pass; updating the shared fence here would then let the GUI
            // overtake uploads made before the seed pass.
            encoder.waitForFence(globalFence, before: .fragment)
        }
        encoder.setFragmentTexture(backdropSource, index: 0)
        var uniforms = MetallumHdrUiBackdropUniforms(
            sourceEncoding: UInt32(backdropEncoding)
        )
        withUnsafeBytes(of: &uniforms) { bytes in
            encoder.setFragmentBytes(bytes.baseAddress!, length: bytes.count, index: 0)
        }
        encoder.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
        if let globalFence {
            encoder.updateFence(globalFence, after: .fragment)
        }
        trackedEndEncoding(encoder)
        return hdrPrecomposed ? 2 : 1
    }
}

@_cdecl("metallum_MTLRenderCommandEncoder_encodePreparedHdrUiBackdrop")
public func metallum_MTLRenderCommandEncoder_encodePreparedHdrUiBackdrop(
    _ commandBuffer: MTLCommandBuffer,
    _ encoder: MTLRenderCommandEncoder,
    _ sourceTexture: MTLTexture,
    _ destinationTexture: MTLTexture,
    _ depthFormat: MTLPixelFormat,
    _ stencilFormat: MTLPixelFormat
) -> Int32 {
    return autoreleasepool {
        guard let prepared = validatedPreparedHdrUiSeed(
                  commandBuffer: commandBuffer,
                  sourceTexture: sourceTexture,
                  destinationTexture: destinationTexture
              ), let pipelines = ensureUiBackdropPipelines(device: commandBuffer.device),
              let pipeline = ensureHdrUiBackdropPipeline(
                device: commandBuffer.device,
                pipelines: pipelines,
                depthFormat: depthFormat,
                stencilFormat: stencilFormat
              ) else {
            return 0
        }

        // The Java render encoder has already waited on the shared frame
        // fence. Keep the seed and all following GUI draws in this one render
        // pass; its normal endEncoder update is the sole producer fence.
        encodePreparedSpatialUiSeedDraw(
            encoder: encoder,
            output: prepared.output,
            destination: destinationTexture,
            pipeline: pipeline
        )
        clearPreparedHdrUiSeed(device: commandBuffer.device)
        return 1
    }
}

@_cdecl("metallum_MTLCommandBuffer_materializePreparedHdrUiBackdrop")
public func metallum_MTLCommandBuffer_materializePreparedHdrUiBackdrop(
    _ commandBuffer: MTLCommandBuffer,
    _ sourceTexture: MTLTexture,
    _ destinationTexture: MTLTexture,
    _ globalFence: MTLFence?
) -> Int32 {
    return autoreleasepool {
        guard globalFence == nil
                || objectAddress(globalFence!.device) == objectAddress(commandBuffer.device),
              let prepared = validatedPreparedHdrUiSeed(
                commandBuffer: commandBuffer,
                sourceTexture: sourceTexture,
                destinationTexture: destinationTexture
              ), let pipelines = ensureUiBackdropPipelines(device: commandBuffer.device) else {
            return 0
        }

        guard let encoder = makeHdrPassEncoder(
            commandBuffer: commandBuffer,
            target: destinationTexture,
            pipeline: pipelines.standard,
            stage: .uiSeed
        ) else {
            return 0
        }
        if let globalFence {
            encoder.waitForFence(globalFence, before: .fragment)
        }
        encodePreparedSpatialUiSeedDraw(
            encoder: encoder,
            output: prepared.output,
            destination: destinationTexture,
            pipeline: pipelines.standard
        )
        if let globalFence {
            encoder.updateFence(globalFence, after: .fragment)
        }
        trackedEndEncoding(encoder)
        clearPreparedHdrUiSeed(device: commandBuffer.device)
        return 1
    }
}

@_cdecl("metallum_MTLCommandBuffer_encodeCoherentMenuBlur")
public func metallum_MTLCommandBuffer_encodeCoherentMenuBlur(
    _ commandBuffer: MTLCommandBuffer,
    _ sourceTexture: MTLTexture,
    _ uiTexture: MTLTexture,
    _ globalFence: MTLFence?,
    _ radius: Float,
    _ currentHeadroom: Float
) -> Int32 {
    return autoreleasepool {
        let scalerExtent = worldScalerExtent(
            sourceTexture: sourceTexture,
            fallbackWidth: uiTexture.width,
            fallbackHeight: uiTexture.height
        )
        guard radius.isFinite,
              radius >= 1.0,
              sourceTexture.textureType == .type2D,
              sourceTexture.sampleCount == 1,
              sourceTexture.usage.contains(.shaderRead),
              uiTexture.pixelFormat == .rgba8Unorm,
              uiTexture.textureType == .type2D,
              uiTexture.sampleCount == 1,
              uiTexture.usage.contains(.shaderRead),
              uiTexture.usage.contains(.renderTarget),
              objectAddress(sourceTexture.device) == objectAddress(commandBuffer.device),
              objectAddress(uiTexture.device) == objectAddress(commandBuffer.device),
              globalFence == nil || objectAddress(globalFence!.device) == objectAddress(commandBuffer.device),
              let hdrTexture = currentNativeHdrWorldComposite(
                commandBuffer: commandBuffer,
                inputTexture: sourceTexture,
                outputWidth: sourceTexture.width,
                outputHeight: sourceTexture.height
              ) ?? currentTemporalOutput(
                commandBuffer: commandBuffer,
                inputTexture: sourceTexture,
                outputWidth: scalerExtent.width,
                outputHeight: scalerExtent.height
              ) ?? currentSpatialOutput(
                commandBuffer: commandBuffer,
                inputTexture: sourceTexture,
                outputWidth: scalerExtent.width,
                outputHeight: scalerExtent.height
              ),
              hdrTexture.pixelFormat == .rgba16Float,
              hdrTexture.usage.contains(.shaderRead),
              hdrTexture.usage.contains(.renderTarget),
              let blurTextures = ensureMenuBlurTextures(
                device: commandBuffer.device,
                width: uiTexture.width,
                height: uiTexture.height
              ),
              let pipelines = ensureMenuBlurPipelines(device: commandBuffer.device),
              let samplers = presentSamplers(device: commandBuffer.device) else {
            return 0
        }

        let effectiveRadius = min(max(round(radius), 1.0), 64.0)
        let effectiveHeadroom = min(
            max(1.0, currentHeadroom.isFinite ? currentHeadroom : 1.0),
            8.0
        )
        var uniforms = MetallumMenuBlurUniforms(
            blurDirection: SIMD2<Float>(0.0, 0.0),
            radius: effectiveRadius,
            currentHeadroom: effectiveHeadroom
        )

        guard let compose = makeHdrPassEncoder(
            commandBuffer: commandBuffer,
            target: blurTextures.0,
            pipeline: pipelines.compose,
            stage: .uiSeed
        ) else {
            return -1
        }
        compose.label = "Metallum coherent menu blur compose"
        if let globalFence {
            compose.waitForFence(globalFence, before: .fragment)
        }
        compose.setFragmentTexture(uiTexture, index: 0)
        compose.setFragmentTexture(hdrTexture, index: 1)
        compose.setFragmentSamplerState(samplers.linear, index: 0)
        withUnsafeBytes(of: &uniforms) { bytes in
            compose.setFragmentBytes(bytes.baseAddress!, length: bytes.count, index: 0)
        }
        compose.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
        trackedEndEncoding(compose)

        let directions = [
            SIMD2<Float>(1.0, 0.0),
            SIMD2<Float>(0.0, 1.0)
        ]
        var readTexture = blurTextures.0
        var writeTexture = blurTextures.1
        for (index, direction) in directions.enumerated() {
            guard let encoder = makeHdrPassEncoder(
                commandBuffer: commandBuffer,
                target: writeTexture,
                pipeline: pipelines.blur,
                stage: .uiSeed
            ) else {
                return -1
            }
            encoder.label = "Metallum coherent menu blur pass \(index + 1)"
            uniforms.blurDirection = direction
            encoder.setFragmentTexture(readTexture, index: 0)
            encoder.setFragmentSamplerState(samplers.linear, index: 0)
            withUnsafeBytes(of: &uniforms) { bytes in
                encoder.setFragmentBytes(bytes.baseAddress!, length: bytes.count, index: 0)
            }
            encoder.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
            trackedEndEncoding(encoder)
            swap(&readTexture, &writeTexture)
        }

        let needsDisplaySizedWorld = hdrTexture.width != uiTexture.width || hdrTexture.height != uiTexture.height
        guard let resolvedWorld = needsDisplaySizedWorld
            ? ensureUiOnlyWorldTexture(device: commandBuffer.device, width: uiTexture.width, height: uiTexture.height)
            : hdrTexture else {
            return -1
        }
        let resolvePass = MTLRenderPassDescriptor()
        resolvePass.colorAttachments[0].texture = resolvedWorld
        resolvePass.colorAttachments[0].loadAction = .dontCare
        resolvePass.colorAttachments[0].storeAction = .store
        resolvePass.colorAttachments[1].texture = uiTexture
        resolvePass.colorAttachments[1].loadAction = .dontCare
        resolvePass.colorAttachments[1].storeAction = .store
        attachGpuTiming(resolvePass, commandBuffer: commandBuffer, stage: .uiSeed)
        guard let resolve = trackedMakeRenderCommandEncoder(commandBuffer, descriptor: resolvePass) else {
            return -1
        }
        resolve.label = "Metallum coherent menu blur resolve"
        resolve.setViewport(MTLViewport(
            originX: 0.0,
            originY: 0.0,
            width: Double(uiTexture.width),
            height: Double(uiTexture.height),
            znear: 0.0,
            zfar: 1.0
        ))
        resolve.setRenderPipelineState(pipelines.resolve)
        uniforms.blurDirection = SIMD2<Float>(0.0, 1.0)
        resolve.setFragmentTexture(readTexture, index: 0)
        resolve.setFragmentSamplerState(samplers.linear, index: 0)
        withUnsafeBytes(of: &uniforms) { bytes in
            resolve.setFragmentBytes(bytes.baseAddress!, length: bytes.count, index: 0)
        }
        resolve.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
        if let globalFence {
            resolve.updateFence(globalFence, after: .fragment)
        }
        trackedEndEncoding(resolve)
        if needsDisplaySizedWorld,
           let workspace = NativeState.menuBlurWorkspaces[objectAddress(commandBuffer.device)] {
            workspace.resolvedCommandBuffer = commandBuffer
            workspace.resolvedWorld = resolvedWorld
            workspace.resolvedSourceAddress = objectAddress(sourceTexture)
        }
        return 1
    }
}
