import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

@_cdecl("metallum_MTLCommandBuffer_encodeSpatialScreenshot")
public func metallum_MTLCommandBuffer_encodeSpatialScreenshot(
    _ commandBuffer: MTLCommandBuffer,
    _ rawSceneTexture: MTLTexture,
    _ uiTexture: MTLTexture,
    _ destinationTexture: MTLTexture,
    _ globalFence: MTLFence?,
    _ sourceEncoding: Int32,
    _ currentHeadroom: Float
) -> Int32 {
    return autoreleasepool {
        let scalerExtent = worldScalerExtent(
            sourceTexture: rawSceneTexture,
            fallbackWidth: uiTexture.width,
            fallbackHeight: uiTexture.height
        )
        guard
            (0...2).contains(sourceEncoding),
            rawSceneTexture.textureType == .type2D,
            rawSceneTexture.sampleCount == 1,
            rawSceneTexture.usage.contains(.shaderRead),
            uiTexture.pixelFormat == .rgba8Unorm,
            uiTexture.textureType == .type2D,
            uiTexture.sampleCount == 1,
            uiTexture.usage.contains(.shaderRead),
            destinationTexture.pixelFormat == .rgba8Unorm,
            destinationTexture.textureType == .type2D,
            destinationTexture.sampleCount == 1,
            destinationTexture.usage.contains(.renderTarget),
            destinationTexture.width == uiTexture.width,
            destinationTexture.height == uiTexture.height,
            objectAddress(destinationTexture) != objectAddress(uiTexture),
            objectAddress(rawSceneTexture.device) == objectAddress(commandBuffer.device),
            objectAddress(uiTexture.device) == objectAddress(commandBuffer.device),
            objectAddress(destinationTexture.device) == objectAddress(commandBuffer.device),
            globalFence == nil || objectAddress(globalFence!.device) == objectAddress(commandBuffer.device),
            let spatialHdrTexture = currentSpatialOutput(
                device: commandBuffer.device,
                inputTexture: rawSceneTexture,
                outputWidth: scalerExtent.width,
                outputHeight: scalerExtent.height
            ),
            spatialHdrTexture.pixelFormat == .rgba16Float,
            let pipeline = ensureSpatialScreenshotPipeline(
                device: commandBuffer.device,
                colorFormat: destinationTexture.pixelFormat
            )
        else {
            return 0
        }

        let renderPass = MTLRenderPassDescriptor()
        renderPass.colorAttachments[0].texture = destinationTexture
        renderPass.colorAttachments[0].loadAction = .dontCare
        renderPass.colorAttachments[0].storeAction = .store
        guard let encoder = trackedMakeRenderCommandEncoder(commandBuffer, descriptor: renderPass) else {
            return -1
        }
        if let globalFence {
            encoder.waitForFence(globalFence, before: .fragment)
        }
        encoder.setViewport(MTLViewport(
            originX: 0.0,
            originY: 0.0,
            width: Double(destinationTexture.width),
            height: Double(destinationTexture.height),
            znear: 0.0,
            zfar: 1.0
        ))
        encoder.setRenderPipelineState(pipeline)
        encoder.setFragmentTexture(uiTexture, index: 0)
        encoder.setFragmentTexture(spatialHdrTexture, index: 1)
        let effectiveHeadroom = min(
            max(1.0, currentHeadroom.isFinite ? currentHeadroom : 1.0),
            8.0
        )
        var uniforms = MetallumPresentUniforms(
            mode: 2,
            sourceEncoding: UInt32(clamping: sourceEncoding),
            diagnosticPattern: 1,
            currentHeadroom: effectiveHeadroom,
            hdrStrength: 0.0,
            bloomStrength: 0.0,
            sceneAvailable: 1,
            uiAvailable: 1,
            semanticAvailable: 0
        )
        withUnsafeBytes(of: &uniforms) { bytes in
            encoder.setFragmentBytes(bytes.baseAddress!, length: bytes.count, index: 0)
        }
        encoder.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
        if let globalFence {
            encoder.updateFence(globalFence, after: .fragment)
        }
        trackedEndEncoding(encoder)
        return 1
    }
}

@_cdecl("metallum_encodePresentationWorld")
public func metallum_encodePresentationWorld(
    _ commandBuffer: MTLCommandBuffer,
    _ targetTexture: MTLTexture,
    _ sourceTexture: MTLTexture,
    _ sceneTexture: MTLTexture?,
    _ sceneDepthTexture: MTLTexture?,
    _ semanticTexture: MTLTexture?,
    _ globalFence: MTLFence?,
    _ spatialHdrPrecomposed: Int32,
    _ outputMode: Int32,
    _ sourceEncoding: Int32,
    _ materialGenerationActive: Int32,
    _ diagnosticPattern: Int32,
    _ currentHeadroom: Float,
    _ hdrStrength: Float,
    _ bloomStrength: Float
) -> Int32 {
    return autoreleasepool {
        guard (0...2).contains(outputMode),
              (0...1).contains(materialGenerationActive) else {
            return -1
        }
        let effectiveHeadroom = min(
            max(1.0, currentHeadroom.isFinite ? currentHeadroom : 1.0),
            8.0
        )
        let materialContractActive = materialGenerationActive != 0
        let actualHdrGeneration = materialContractActive && outputMode != 0
        let canEnhance = outputMode == 2 && effectiveHeadroom > 1.001
        let hasCompatibleDepth = sceneTexture != nil
            && sceneDepthTexture != nil
            && sceneDepthTexture!.width == sceneTexture!.width
            && sceneDepthTexture!.height == sceneTexture!.height
            && {
                switch sceneDepthTexture!.pixelFormat {
                case .depth32Float, .depth32Float_stencil8:
                    return true
                default:
                    return false
                }
            }()
        let hasCompatibleLegacyScene = canEnhance
            && sceneTexture != nil
            && hasCompatibleDepth
        let hasCompatibleActualScene = actualHdrGeneration
            && sceneTexture != nil
            && sceneTexture!.pixelFormat == .rgba16Float
            && sceneTexture!.textureType == .type2D
            && sceneTexture!.sampleCount == 1
            && sceneTexture!.usage.contains(.shaderRead)
            && objectAddress(sceneTexture!.device) == objectAddress(commandBuffer.device)
            && sourceEncoding == 2
        let hasCompatibleScene = materialContractActive
            ? hasCompatibleActualScene
            : hasCompatibleLegacyScene

        // Frame Interpolation must never consume the Spatial workspace's last
        // completed output merely because it matches the extent.  That output
        // can belong to N-1 while this renderer command buffer is building N,
        // which manifests as a held/stale generated frame.  The command-buffer
        // overload proves the Spatial resolve was encoded for this exact frame.
        let candidateSpatialOutput = currentSpatialOutput(
            commandBuffer: commandBuffer,
            inputTexture: sourceTexture,
            outputWidth: targetTexture.width,
            outputHeight: targetTexture.height
        )
        let candidateTemporalOutput = currentTemporalOutput(
            commandBuffer: commandBuffer,
            inputTexture: sourceTexture,
            outputWidth: targetTexture.width,
            outputHeight: targetTexture.height
        )
        let candidateNativeOutput = spatialHdrPrecomposed != 0
            ? currentNativeHdrWorldComposite(
                commandBuffer: commandBuffer,
                inputTexture: sourceTexture,
                outputWidth: targetTexture.width,
                outputHeight: targetTexture.height
            )
            : nil
        let candidatePrecomposedOutput = candidateNativeOutput
            ?? candidateTemporalOutput
            ?? candidateSpatialOutput

        guard let samplers = presentSamplers(device: commandBuffer.device) else {
            return -1
        }

        // Case 1: Precomposed output available
        if let precomposed = candidatePrecomposedOutput {
            if objectAddress(precomposed) == objectAddress(targetTexture) {
                return 1
            }
            let renderPass = MTLRenderPassDescriptor()
            renderPass.colorAttachments[0].texture = targetTexture
            renderPass.colorAttachments[0].loadAction = .dontCare
            renderPass.colorAttachments[0].storeAction = .store
            guard let presentPipeline = ensurePresentPipeline(device: commandBuffer.device, colorFormat: targetTexture.pixelFormat),
                  let encoder = trackedMakeRenderCommandEncoder(commandBuffer, descriptor: renderPass) else {
                return -1
            }
            if let globalFence {
                encoder.waitForFence(globalFence, before: .fragment)
            }
            encoder.setViewport(MTLViewport(originX: 0.0, originY: 0.0, width: Double(targetTexture.width), height: Double(targetTexture.height), znear: 0.0, zfar: 1.0))
            encoder.setRenderPipelineState(presentPipeline)
            encoder.setFragmentTexture(precomposed, index: 0)
            encoder.setFragmentTexture(precomposed, index: 1)
            let requiresScaling = precomposed.width != targetTexture.width || precomposed.height != targetTexture.height
            encoder.setFragmentSamplerState(requiresScaling ? samplers.linear : samplers.nearest, index: 0)
            var uniforms = MetallumPresentUniforms(
                mode: 0,
                sourceEncoding: UInt32(clamping: max(sourceEncoding, 0)),
                diagnosticPattern: 0,
                currentHeadroom: 1.0,
                hdrStrength: 0.0,
                bloomStrength: 0.0,
                sceneAvailable: 0,
                uiAvailable: 0,
                semanticAvailable: 0
            )
            withUnsafeBytes(of: &uniforms) { bytes in
                encoder.setFragmentBytes(bytes.baseAddress!, length: bytes.count, index: 0)
            }
            encoder.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
            if let globalFence {
                encoder.updateFence(globalFence, after: .fragment)
            }
            trackedEndEncoding(encoder)
            return 1
        }

        // Case 2: Output mode 0 (SDR)
        if outputMode == 0 {
            let renderPass = MTLRenderPassDescriptor()
            renderPass.colorAttachments[0].texture = targetTexture
            renderPass.colorAttachments[0].loadAction = .dontCare
            renderPass.colorAttachments[0].storeAction = .store
            let useGradedSdr = hasCompatibleScene || sceneTexture != nil
            let presentPipeline = useGradedSdr
                ? ensureGradedSdrPresentPipeline(device: commandBuffer.device, colorFormat: targetTexture.pixelFormat)
                : ensurePresentPipeline(device: commandBuffer.device, colorFormat: targetTexture.pixelFormat)
            guard let presentPipeline,
                  let encoder = trackedMakeRenderCommandEncoder(commandBuffer, descriptor: renderPass) else {
                return -1
            }
            if let globalFence {
                encoder.waitForFence(globalFence, before: .fragment)
            }
            encoder.setViewport(MTLViewport(originX: 0.0, originY: 0.0, width: Double(targetTexture.width), height: Double(targetTexture.height), znear: 0.0, zfar: 1.0))
            encoder.setRenderPipelineState(presentPipeline)
            encoder.setFragmentTexture(sourceTexture, index: 0)
            encoder.setFragmentTexture(sourceTexture, index: 1)
            let requiresScaling = sourceTexture.width != targetTexture.width || sourceTexture.height != targetTexture.height
            encoder.setFragmentSamplerState(requiresScaling ? samplers.linear : samplers.nearest, index: 0)
            var uniforms = MetallumPresentUniforms(
                mode: 0,
                sourceEncoding: UInt32(clamping: max(sourceEncoding, 0)),
                diagnosticPattern: diagnosticPattern == 0 ? 0 : 1,
                currentHeadroom: 1.0,
                hdrStrength: 0.0,
                bloomStrength: 0.0,
                sceneAvailable: 0,
                uiAvailable: 0,
                semanticAvailable: 0
            )
            withUnsafeBytes(of: &uniforms) { bytes in
                encoder.setFragmentBytes(bytes.baseAddress!, length: bytes.count, index: 0)
            }
            if useGradedSdr {
                bindColorGradingResources(encoder: encoder, device: commandBuffer.device)
            }
            encoder.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
            if let globalFence {
                encoder.updateFence(globalFence, after: .fragment)
            }
            trackedEndEncoding(encoder)
            emitStaleSpatialFallbackReceipt(
                commandBuffer: commandBuffer, targetTexture: targetTexture,
                sourceTexture: sourceTexture, sceneTexture: sceneTexture,
                outputMode: outputMode, sourceEncoding: sourceEncoding,
                materialGenerationActive: materialGenerationActive,
                branch: "sdr-current-source"
            )
            return 1
        }

        // Case 3: HDR scene processing
        if hasCompatibleScene, let sceneTexture {
            let displaySceneTexture = candidatePrecomposedOutput ?? sceneTexture
            let workspace = ensureHdrWorkspace(
                device: commandBuffer.device,
                renderContractMode: materialContractActive ? 1 : 0,
                sourceWidth: sceneTexture.width,
                sourceHeight: sceneTexture.height,
                displayWidth: displaySceneTexture.width,
                displayHeight: displaySceneTexture.height
            )
            let pipelinesReady = materialContractActive
                ? ensureActualHdrPipelines(device: commandBuffer.device) != nil
                : ensureHdrPipelines(device: commandBuffer.device) != nil
            guard pipelinesReady, workspace != nil else {
                return -1
            }

            let worldPipeline = materialContractActive
                ? ensureGradedActualWorldPresentPipeline(device: commandBuffer.device, colorFormat: targetTexture.pixelFormat)
                : ensureGradedWorldPresentPipeline(device: commandBuffer.device, colorFormat: targetTexture.pixelFormat)
            guard let worldPipeline else {
                return -1
            }

            var hdrOutputs: MetallumHdrOutputs?
            let hasCompatibleSemantic = !materialContractActive
                && hasCompatibleLegacyScene
                && semanticTexture != nil
                && semanticTexture!.width == sceneTexture.width
                && semanticTexture!.height == sceneTexture.height
                && semanticTexture!.pixelFormat == .rgba8Unorm

            if materialContractActive {
                hdrOutputs = encodeActualHdrEffects(
                    commandBuffer: commandBuffer,
                    finalTexture: sourceTexture,
                    sceneTexture: sceneTexture,
                    displaySceneTexture: displaySceneTexture,
                    uiTexture: nil,
                    globalFence: globalFence,
                    currentHeadroom: effectiveHeadroom
                )
            } else if let sceneDepthTexture {
                hdrOutputs = encodeHdrEffects(
                    commandBuffer: commandBuffer,
                    finalTexture: sourceTexture,
                    sceneTexture: sceneTexture,
                    displaySceneTexture: displaySceneTexture,
                    sceneDepthTexture: sceneDepthTexture,
                    semanticTexture: hasCompatibleSemantic ? semanticTexture : nil,
                    uiTexture: nil,
                    globalFence: globalFence,
                    sourceEncoding: sourceEncoding,
                    currentHeadroom: effectiveHeadroom
                )
            }
            guard let hdrOutputs else {
                return -1
            }

            let presentDepthTexture: MTLTexture?
            if materialContractActive {
                presentDepthTexture = nil
            } else if let sceneDepthTexture {
                presentDepthTexture = sceneDepthTexture
            } else {
                presentDepthTexture = ensureHdrFallbackDepthTexture(device: commandBuffer.device)
                if presentDepthTexture == nil { return -1 }
            }

            let renderPass = MTLRenderPassDescriptor()
            renderPass.colorAttachments[0].texture = targetTexture
            renderPass.colorAttachments[0].loadAction = .dontCare
            renderPass.colorAttachments[0].storeAction = .store

            guard let encoder = trackedMakeRenderCommandEncoder(commandBuffer, descriptor: renderPass) else {
                return -1
            }
            if let globalFence {
                encoder.waitForFence(globalFence, before: .fragment)
            }
            encoder.setViewport(MTLViewport(originX: 0.0, originY: 0.0, width: Double(targetTexture.width), height: Double(targetTexture.height), znear: 0.0, zfar: 1.0))
            encoder.setRenderPipelineState(worldPipeline)

            if materialContractActive {
                encoder.setFragmentTexture(sceneTexture, index: 0)
                encoder.setFragmentTexture(hdrOutputs.bloom, index: 1)
            } else {
                encoder.setFragmentTexture(sceneTexture, index: 0)
                encoder.setFragmentTexture(hdrOutputs.emission, index: 1)
                encoder.setFragmentTexture(hdrOutputs.bloom, index: 2)
                encoder.setFragmentTexture(hasCompatibleSemantic ? semanticTexture : sceneTexture, index: 3)
                encoder.setFragmentTexture(presentDepthTexture!, index: 4)
            }

            var uniforms = MetallumPresentUniforms(
                mode: UInt32(clamping: max(outputMode, 0)),
                sourceEncoding: materialContractActive ? 2 : UInt32(clamping: max(sourceEncoding, 0)),
                diagnosticPattern: diagnosticPattern == 0 ? 0 : 1,
                currentHeadroom: effectiveHeadroom,
                hdrStrength: materialContractActive ? 0.0 : (hdrStrength.isFinite ? min(max(hdrStrength, 0.0), 2.0) : 1.0),
                bloomStrength: bloomStrength.isFinite ? min(max(bloomStrength, 0.0), 1.0) : 0.22,
                sceneAvailable: 1,
                uiAvailable: 0,
                semanticAvailable: materialContractActive ? 0 : (hasCompatibleSemantic ? 1 : 0)
            )
            withUnsafeBytes(of: &uniforms) { bytes in
                encoder.setFragmentBytes(bytes.baseAddress!, length: bytes.count, index: 0)
            }
            encoder.setFragmentBuffer(hdrOutputs.adaptiveState, offset: 0, index: 1)
            bindColorGradingResources(encoder: encoder, device: commandBuffer.device)

            let requiresScaling = sceneTexture.width != targetTexture.width || sceneTexture.height != targetTexture.height
            encoder.setFragmentSamplerState(requiresScaling ? samplers.linear : samplers.nearest, index: 0)
            encoder.setFragmentSamplerState(samplers.linear, index: 1)

            encoder.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
            if let globalFence {
                encoder.updateFence(globalFence, after: .fragment)
            }
            trackedEndEncoding(encoder)
            emitStaleSpatialFallbackReceipt(
                commandBuffer: commandBuffer, targetTexture: targetTexture,
                sourceTexture: sourceTexture, sceneTexture: sceneTexture,
                outputMode: outputMode, sourceEncoding: sourceEncoding,
                materialGenerationActive: materialGenerationActive,
                branch: "hdr-current-scene"
            )
            return 1
        }

        // Fallback: render sourceTexture to targetTexture
        let renderPass = MTLRenderPassDescriptor()
        renderPass.colorAttachments[0].texture = targetTexture
        renderPass.colorAttachments[0].loadAction = .dontCare
        renderPass.colorAttachments[0].storeAction = .store
        let fallbackPipeline: MTLRenderPipelineState?
        if materialContractActive {
            fallbackPipeline = ensureActualHdrUiOnlyPipeline(device: commandBuffer.device, colorFormat: targetTexture.pixelFormat)
                ?? ensurePresentPipeline(device: commandBuffer.device, colorFormat: targetTexture.pixelFormat)
        } else {
            fallbackPipeline = ensurePresentPipeline(device: commandBuffer.device, colorFormat: targetTexture.pixelFormat)
        }
        guard let presentPipeline = fallbackPipeline,
              let encoder = trackedMakeRenderCommandEncoder(commandBuffer, descriptor: renderPass) else {
            return -1
        }
        if let globalFence {
            encoder.waitForFence(globalFence, before: .fragment)
        }
        encoder.setViewport(MTLViewport(originX: 0.0, originY: 0.0, width: Double(targetTexture.width), height: Double(targetTexture.height), znear: 0.0, zfar: 1.0))
        encoder.setRenderPipelineState(presentPipeline)
        encoder.setFragmentTexture(sourceTexture, index: 0)
        encoder.setFragmentTexture(sourceTexture, index: 1)
        let requiresScaling = sourceTexture.width != targetTexture.width || sourceTexture.height != targetTexture.height
        encoder.setFragmentSamplerState(requiresScaling ? samplers.linear : samplers.nearest, index: 0)
        var uniforms = MetallumPresentUniforms(
            mode: UInt32(clamping: max(outputMode, 0)),
            sourceEncoding: UInt32(clamping: max(sourceEncoding, 0)),
            diagnosticPattern: diagnosticPattern == 0 ? 0 : 1,
            currentHeadroom: effectiveHeadroom,
            hdrStrength: 0.0,
            bloomStrength: 0.0,
            sceneAvailable: 0,
            uiAvailable: 0,
            semanticAvailable: 0
        )
        withUnsafeBytes(of: &uniforms) { bytes in
            encoder.setFragmentBytes(bytes.baseAddress!, length: bytes.count, index: 0)
        }
        encoder.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
        if let globalFence {
            encoder.updateFence(globalFence, after: .fragment)
        }
        trackedEndEncoding(encoder)
        emitStaleSpatialFallbackReceipt(
            commandBuffer: commandBuffer, targetTexture: targetTexture,
            sourceTexture: sourceTexture, sceneTexture: sceneTexture,
            outputMode: outputMode, sourceEncoding: sourceEncoding,
            materialGenerationActive: materialGenerationActive,
            branch: "current-source-fallback"
        )
        return 1
    }
}

@_cdecl("metallum_encodeUIComposite")
public func metallum_encodeUIComposite(
    _ commandBuffer: MTLCommandBuffer,
    _ targetTexture: MTLTexture,
    _ worldTexture: MTLTexture,
    _ uiTexture: MTLTexture?,
    _ globalFence: MTLFence?,
    _ outputMode: Int32,
    _ sourceEncoding: Int32,
    _ currentHeadroom: Float,
    _ hdrStrength: Float,
    _ bloomStrength: Float,
    _ diagnosticPattern: Int32 = 0
) -> Int32 {
    return autoreleasepool {
        let effectiveHeadroom = min(
            max(1.0, currentHeadroom.isFinite ? currentHeadroom : 1.0),
            8.0
        )
        let hasCompatibleUi = uiTexture != nil
            && uiTexture!.pixelFormat == .rgba8Unorm
            && uiTexture!.textureType == .type2D
            && uiTexture!.sampleCount == 1
            && objectAddress(uiTexture!.device) == objectAddress(commandBuffer.device)
            && uiTexture!.width == targetTexture.width
            && uiTexture!.height == targetTexture.height

        guard let samplers = presentSamplers(device: commandBuffer.device) else {
            return -1
        }

        let renderPass = MTLRenderPassDescriptor()
        renderPass.colorAttachments[0].texture = targetTexture
        renderPass.colorAttachments[0].loadAction = .dontCare
        renderPass.colorAttachments[0].storeAction = .store

        guard let encoder = trackedMakeRenderCommandEncoder(commandBuffer, descriptor: renderPass) else {
            return -1
        }
        defer { trackedEndEncoding(encoder) }
        if let globalFence {
            encoder.waitForFence(globalFence, before: .fragment)
        }
        encoder.setViewport(MTLViewport(
            originX: 0.0,
            originY: 0.0,
            width: Double(targetTexture.width),
            height: Double(targetTexture.height),
            znear: 0.0,
            zfar: 1.0
        ))

        if hasCompatibleUi, let uiTexture {
            guard let spatialPipeline = ensureSpatialPresentPipeline(device: commandBuffer.device, colorFormat: targetTexture.pixelFormat) else {
                return -1
            }
            encoder.setRenderPipelineState(spatialPipeline)
            encoder.setFragmentTexture(uiTexture, index: 0)
            encoder.setFragmentTexture(worldTexture, index: 1)
            var uniforms = MetallumPresentUniforms(
                mode: UInt32(clamping: max(outputMode, 0)),
                sourceEncoding: UInt32(clamping: max(sourceEncoding, 0)),
                diagnosticPattern: diagnosticPattern == 0 ? 0 : 1,
                currentHeadroom: effectiveHeadroom,
                hdrStrength: hdrStrength.isFinite ? min(max(hdrStrength, 0.0), 2.0) : 1.0,
                bloomStrength: bloomStrength.isFinite ? min(max(bloomStrength, 0.0), 1.0) : 0.22,
                sceneAvailable: 1,
                uiAvailable: 1,
                semanticAvailable: 0
            )
            withUnsafeBytes(of: &uniforms) { bytes in
                encoder.setFragmentBytes(bytes.baseAddress!, length: bytes.count, index: 0)
            }
        } else {
            guard let presentPipeline = ensurePresentPipeline(device: commandBuffer.device, colorFormat: targetTexture.pixelFormat) else {
                return -1
            }
            encoder.setRenderPipelineState(presentPipeline)
            encoder.setFragmentTexture(worldTexture, index: 0)
            encoder.setFragmentTexture(worldTexture, index: 1)
            let requiresScaling = worldTexture.width != targetTexture.width || worldTexture.height != targetTexture.height
            encoder.setFragmentSamplerState(requiresScaling ? samplers.linear : samplers.nearest, index: 0)
            var uniforms = MetallumPresentUniforms(
                mode: 0,
                sourceEncoding: UInt32(clamping: max(sourceEncoding, 0)),
                diagnosticPattern: diagnosticPattern == 0 ? 0 : 1,
                currentHeadroom: 1.0,
                hdrStrength: 0.0,
                bloomStrength: 0.0,
                sceneAvailable: 0,
                uiAvailable: 0,
                semanticAvailable: 0
            )
            withUnsafeBytes(of: &uniforms) { bytes in
                encoder.setFragmentBytes(bytes.baseAddress!, length: bytes.count, index: 0)
            }
        }

        encoder.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
        if let globalFence {
            encoder.updateFence(globalFence, after: .fragment)
        }
        return 1
    }
}
