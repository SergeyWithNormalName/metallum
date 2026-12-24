import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

func worldScalerExtent(
    sourceTexture: MTLTexture,
    fallbackWidth: Int,
    fallbackHeight: Int
) -> (width: Int, height: Int) {
    if let frame = NativeState.rendererFrameState.snapshot(),
       frame.featureMask & (MetallumFrameStateAbiV4.spatialBit | MetallumFrameStateAbiV4.temporalBit) != 0,
       Int(frame.renderWidth) == sourceTexture.width,
       Int(frame.renderHeight) == sourceTexture.height {
        return (Int(frame.displayWidth), Int(frame.displayHeight))
    }
    return (fallbackWidth, fallbackHeight)
}

func validatedPreparedHdrUiSeed(
    commandBuffer: MTLCommandBuffer,
    sourceTexture: MTLTexture,
    destinationTexture: MTLTexture
) -> MetallumPreparedHdrUiSeed? {
    let deviceAddress = objectAddress(commandBuffer.device)
    let dynamicTemporalWorkspace = temporalWorkspace(
        device: commandBuffer.device,
        sourcePixelFormat: sourceTexture.pixelFormat,
        inputWidth: destinationTexture.width,
        inputHeight: destinationTexture.height,
        outputWidth: destinationTexture.width,
        outputHeight: destinationTexture.height,
        usesDynamicInputContent: true
    )
    let fixedTemporalWorkspace = temporalWorkspace(
        device: commandBuffer.device,
        sourcePixelFormat: sourceTexture.pixelFormat,
        inputWidth: sourceTexture.width,
        inputHeight: sourceTexture.height,
        outputWidth: destinationTexture.width,
        outputHeight: destinationTexture.height,
        usesDynamicInputContent: false
    )
    let temporalWorkspace = [dynamicTemporalWorkspace, fixedTemporalWorkspace]
        .compactMap { $0 }
        .first { metallumOutputIsCurrent($0.preparedUiSeed?.commandBuffer, commandBuffer) }
    let prepared = NativeState.spatialWorkspaces[deviceAddress]?.preparedUiSeed
        ?? temporalWorkspace?.preparedUiSeed
    guard let prepared,
          ((NativeState.spatialWorkspaces[deviceAddress]?.output.map {
              objectAddress($0) == objectAddress(prepared.output)
          } ?? false)
              || ((temporalWorkspace?.output).map {
                  objectAddress($0) == objectAddress(prepared.output)
              } ?? false)),
          metallumOutputIsCurrent(prepared.commandBuffer, commandBuffer),
          prepared.sourceTextureAddress == objectAddress(sourceTexture),
          prepared.destinationTextureAddress == objectAddress(destinationTexture),
          prepared.sourceWidth == sourceTexture.width,
          prepared.sourceHeight == sourceTexture.height,
          prepared.outputWidth == destinationTexture.width,
          prepared.outputHeight == destinationTexture.height,
          prepared.outputWidth == prepared.output.width,
          prepared.outputHeight == prepared.output.height,
          prepared.output.pixelFormat == .rgba16Float,
          prepared.output.textureType == .type2D,
          prepared.output.sampleCount == 1,
          prepared.output.usage.contains(.shaderRead),
          objectAddress(prepared.output.device) == objectAddress(commandBuffer.device),
          destinationTexture.pixelFormat == .rgba8Unorm,
          destinationTexture.textureType == .type2D,
          destinationTexture.sampleCount == 1,
          destinationTexture.usage.contains(.renderTarget),
          objectAddress(sourceTexture.device) == objectAddress(commandBuffer.device),
          objectAddress(destinationTexture.device) == objectAddress(commandBuffer.device)
    else {
        NativeState.spatialWorkspaces[deviceAddress]?.preparedUiSeed = nil
        temporalWorkspace?.preparedUiSeed = nil
        return nil
    }
    return prepared
}

func clearPreparedHdrUiSeed(device: MTLDevice) {
    let deviceAddress = objectAddress(device)
    NativeState.spatialWorkspaces[deviceAddress]?.preparedUiSeed = nil
    for (key, workspace) in NativeState.temporalWorkspaces where key.deviceAddress == deviceAddress {
        workspace.preparedUiSeed = nil
    }
}

func encodePreparedSpatialUiSeedDraw(
    encoder: MTLRenderCommandEncoder,
    output: MTLTexture,
    destination: MTLTexture,
    pipeline: MTLRenderPipelineState
) {
    encoder.setViewport(MTLViewport(
        originX: 0.0,
        originY: 0.0,
        width: Double(destination.width),
        height: Double(destination.height),
        znear: 0.0,
        zfar: 1.0
    ))
    encoder.setScissorRect(MTLScissorRect(
        x: 0,
        y: 0,
        width: destination.width,
        height: destination.height
    ))
    encoder.setRenderPipelineState(pipeline)
    encoder.setCullMode(.none)
    encoder.setTriangleFillMode(.fill)
    encoder.setFragmentTexture(output, index: 0)
    var uniforms = MetallumHdrUiBackdropUniforms(sourceEncoding: 2)
    withUnsafeBytes(of: &uniforms) { bytes in
        encoder.setFragmentBytes(bytes.baseAddress!, length: bytes.count, index: 0)
    }
    encoder.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
}

func currentNativeHdrWorldComposite(
    commandBuffer: MTLCommandBuffer,
    inputTexture: MTLTexture,
    outputWidth: Int,
    outputHeight: Int
) -> MTLTexture? {
    guard let workspace = NativeState.hdrWorkspaces[objectAddress(commandBuffer.device)],
          metallumOutputIsCurrent(workspace.worldCompositeCommandBuffer, commandBuffer),
          workspace.sourceWidth == inputTexture.width,
          workspace.sourceHeight == inputTexture.height,
          outputWidth == inputTexture.width,
          outputHeight == inputTexture.height,
          let output = workspace.worldComposite,
          output.pixelFormat == .rgba16Float,
          output.width == outputWidth,
          output.height == outputHeight else {
        return nil
    }
    return output
}

private func encodeHdrWorldEffects(
    commandBuffer: MTLCommandBuffer,
    sceneTexture: MTLTexture,
    sceneDepthTexture: MTLTexture,
    semanticTexture: MTLTexture?,
    globalFence: MTLFence?,
    sourceEncoding: Int32,
    currentHeadroom: Float,
    displayWidth: Int,
    displayHeight: Int
) -> MetallumHdrWorldOutputs? {
    guard
        let pipelines = ensureHdrPipelines(device: commandBuffer.device),
        let workspace = ensureHdrWorkspace(
            device: commandBuffer.device,
            sourceWidth: sceneTexture.width,
            sourceHeight: sceneTexture.height,
            displayWidth: displayWidth,
            displayHeight: displayHeight
        )
    else {
        return nil
    }

    let now = ProcessInfo.processInfo.systemUptime
    let previousUptime = workspace.lastHistogramUptime
    let deltaTime = previousUptime.map { max(now - $0, 0.0) } ?? 0.0
    let forceReset = previousUptime == nil || deltaTime > 1.0
    workspace.lastHistogramUptime = now

    if workspace.histogramNeedsInitialization {
        let histogramClearPass = MTLBlitPassDescriptor()
        attachGpuTiming(
            histogramClearPass,
            commandBuffer: commandBuffer,
            stage: .histogramExposure
        )
        guard let histogramClear = trackedMakeBlitCommandEncoder(commandBuffer, descriptor: histogramClearPass) else {
            return nil
        }
        histogramClear.label = "Metallum HDR histogram initialization"
        histogramClear.fill(
            buffer: workspace.histogram,
            range: 0..<workspace.histogram.length,
            value: 0
        )
        trackedEndEncoding(histogramClear)
    }

    guard let extract = makeHdrPassEncoder(
        commandBuffer: commandBuffer,
        target: workspace.emission,
        pipeline: pipelines.extract,
        stage: .hdrExtract
    ) else {
        return nil
    }
    if let globalFence {
        extract.waitForFence(globalFence, before: .fragment)
    }
    extract.setFragmentTexture(sceneTexture, index: 0)
    extract.setFragmentTexture(semanticTexture ?? sceneTexture, index: 1)
    extract.setFragmentTexture(sceneDepthTexture, index: 2)
    extract.setFragmentBuffer(workspace.histogram, offset: 0, index: 1)
    var extractUniforms = MetallumHdrExtractUniforms(
        sourceEncoding: UInt32(clamping: min(max(sourceEncoding, 0), 2)),
        semanticAvailable: semanticTexture == nil ? 0 : 1,
        sourceSize: SIMD2<UInt32>(UInt32(sceneTexture.width), UInt32(sceneTexture.height)),
        histogramEnabled: 1,
        _padding0: 0
    )
    withUnsafeBytes(of: &extractUniforms) { bytes in
        extract.setFragmentBytes(bytes.baseAddress!, length: bytes.count, index: 0)
    }
    extract.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
    if let globalFence {
        extract.updateFence(globalFence, after: .fragment)
    }
    trackedEndEncoding(extract)

    let histogramReducePass = MTLComputePassDescriptor()
    attachGpuTiming(
        histogramReducePass,
        commandBuffer: commandBuffer,
        stage: .histogramExposure
    )
    let bloomThreadgroupMemoryLength = (24 * 24 + 16 * 24)
        * 4 * MemoryLayout<Float16>.stride
    // Detailed timing keeps distinct encoder boundaries so exposure and bloom
    // remain independently attributable. The production path can encode both
    // independent dispatches together and avoid one encoder boundary.
    let fuseBloomWithHistogram = semanticTexture != nil
        && !NativeState.gpuTimingDetailEnabled
        && pipelines.blur.maxTotalThreadsPerThreadgroup >= 16 * 16
        && commandBuffer.device.maxThreadgroupMemoryLength >= bloomThreadgroupMemoryLength
    guard let histogramReduce = trackedMakeComputeCommandEncoder(commandBuffer, descriptor: histogramReducePass) else {
        workspace.histogramNeedsInitialization = true
        return nil
    }
    histogramReduce.label = fuseBloomWithHistogram
        ? "Metallum HDR histogram reduction + bloom"
        : "Metallum HDR histogram reduction"
    histogramReduce.setComputePipelineState(pipelines.histogramReduce)
    histogramReduce.setBuffer(workspace.histogram, offset: 0, index: 0)
    histogramReduce.setBuffer(workspace.adaptiveState, offset: 0, index: 1)
    var reduceUniforms = MetallumHdrHistogramReduceUniforms(
        currentHeadroom: currentHeadroom,
        deltaTime: Float(min(deltaTime, 2.0)),
        forceReset: forceReset ? 1 : 0,
        _padding0: 0
    )
    withUnsafeBytes(of: &reduceUniforms) { bytes in
        histogramReduce.setBytes(bytes.baseAddress!, length: bytes.count, index: 2)
    }
    histogramReduce.dispatchThreads(
        MTLSize(width: 1, height: 1, depth: 1),
        threadsPerThreadgroup: MTLSize(width: 1, height: 1, depth: 1)
    )
    encodeColorGradingAutoExposureStep(
        encoder: histogramReduce,
        device: commandBuffer.device,
        hdrStateBuffer: workspace.adaptiveState,
        deltaTime: Float(min(deltaTime, 2.0)),
        forceReset: forceReset
    )
    if fuseBloomWithHistogram {
        histogramReduce.setComputePipelineState(pipelines.blur)
        histogramReduce.setTexture(workspace.emission, index: 0)
        histogramReduce.setTexture(workspace.bloom, index: 1)
        histogramReduce.setThreadgroupMemoryLength(
            24 * 24 * 4 * MemoryLayout<Float16>.stride,
            index: 0
        )
        histogramReduce.setThreadgroupMemoryLength(
            16 * 24 * 4 * MemoryLayout<Float16>.stride,
            index: 1
        )
        histogramReduce.dispatchThreadgroups(
            MTLSize(
                width: (workspace.bloom.width + 15) / 16,
                height: (workspace.bloom.height + 15) / 16,
                depth: 1
            ),
            threadsPerThreadgroup: MTLSize(width: 16, height: 16, depth: 1)
        )
    }
    trackedEndEncoding(histogramReduce)
    workspace.histogramNeedsInitialization = false

    if semanticTexture == nil {
        // Histogram construction is a separate compute pass. Extract RGB is
        // exactly zero without semantic emission, so reuse that zero texture
        // and skip both quarter-resolution blur passes.
        return MetallumHdrWorldOutputs(
            emission: workspace.emission,
            bloom: workspace.emission,
            adaptiveState: workspace.adaptiveState
        )
    }

    if fuseBloomWithHistogram {
        return MetallumHdrWorldOutputs(
            emission: workspace.emission,
            bloom: workspace.bloom,
            adaptiveState: workspace.adaptiveState
        )
    }

    let bloomPass = MTLComputePassDescriptor()
    attachGpuTiming(
        bloomPass,
        commandBuffer: commandBuffer,
        stage: .bloomHorizontal
    )
    guard pipelines.blur.maxTotalThreadsPerThreadgroup >= 16 * 16,
          commandBuffer.device.maxThreadgroupMemoryLength >= bloomThreadgroupMemoryLength,
          let bloom = trackedMakeComputeCommandEncoder(commandBuffer, descriptor: bloomPass) else {
        return nil
    }
    bloom.label = "Metallum combined HDR bloom"
    bloom.setComputePipelineState(pipelines.blur)
    bloom.setTexture(workspace.emission, index: 0)
    bloom.setTexture(workspace.bloom, index: 1)
    bloom.setThreadgroupMemoryLength(
        24 * 24 * 4 * MemoryLayout<Float16>.stride,
        index: 0
    )
    bloom.setThreadgroupMemoryLength(
        16 * 24 * 4 * MemoryLayout<Float16>.stride,
        index: 1
    )
    bloom.dispatchThreadgroups(
        MTLSize(
            width: (workspace.bloom.width + 15) / 16,
            height: (workspace.bloom.height + 15) / 16,
            depth: 1
        ),
        threadsPerThreadgroup: MTLSize(width: 16, height: 16, depth: 1)
    )
    trackedEndEncoding(bloom)

    return MetallumHdrWorldOutputs(
        emission: workspace.emission,
        bloom: workspace.bloom,
        adaptiveState: workspace.adaptiveState
    )
}

private func encodeActualHdrWorldEffects(
    commandBuffer: MTLCommandBuffer,
    sceneTexture: MTLTexture,
    globalFence: MTLFence?,
    sourceEncoding: Int32,
    currentHeadroom: Float,
    displayWidth: Int,
    displayHeight: Int
) -> MetallumHdrWorldOutputs? {
    guard sceneTexture.pixelFormat == .rgba16Float,
          sourceEncoding == 2,
          let pipelines = ensureActualHdrPipelines(device: commandBuffer.device),
          let adaptiveHistory = ensureActualHdrAdaptiveHistory(device: commandBuffer.device),
          let workspace = ensureHdrWorkspace(
            device: commandBuffer.device,
            renderContractMode: 1,
            sourceWidth: sceneTexture.width,
            sourceHeight: sceneTexture.height,
            displayWidth: displayWidth,
            displayHeight: displayHeight
          ) else {
        return nil
    }

    // Opt-in registered lab frames are corrected once before bloom/histogram read scene.
    // No frame registration/certification means point shading; water is never admitted.
    encodeMetalDeltaLabBeforeHdr(commandBuffer, sceneTexture, globalFence)

    let now = ProcessInfo.processInfo.systemUptime
    let previousUptime = adaptiveHistory.lastHistogramUptime
    let deltaTime = previousUptime.map { max(now - $0, 0.0) } ?? 0.0
    let semanticFrameReset = NativeState.rendererFrameState.snapshot().map {
        metallumActualHdrExposureRequiresReset($0.resetMask)
    } ?? false
    let forceReset = previousUptime == nil || semanticFrameReset
    adaptiveHistory.lastHistogramUptime = now

    if workspace.histogramNeedsInitialization {
        let clearPass = MTLBlitPassDescriptor()
        attachGpuTiming(clearPass, commandBuffer: commandBuffer, stage: .histogramExposure)
        guard let clear = trackedMakeBlitCommandEncoder(commandBuffer, descriptor: clearPass) else {
            return nil
        }
        clear.label = "Metallum actual HDR histogram initialization"
        clear.fill(buffer: workspace.histogram, range: 0..<workspace.histogram.length, value: 0)
        trackedEndEncoding(clear)
    }

    guard let extract = makeHdrPassEncoder(
        commandBuffer: commandBuffer,
        target: workspace.emission,
        pipeline: pipelines.extract,
        stage: .hdrExtract
    ) else {
        return nil
    }
    extract.label = "Metallum actual-radiance bloom extract + exposure histogram"
    if let globalFence {
        extract.waitForFence(globalFence, before: .fragment)
    }
    extract.setFragmentTexture(sceneTexture, index: 0)
    extract.setFragmentBuffer(workspace.histogram, offset: 0, index: 1)
    var extractUniforms = MetallumHdrExtractUniforms(
        sourceEncoding: 2,
        semanticAvailable: 0,
        sourceSize: SIMD2<UInt32>(UInt32(sceneTexture.width), UInt32(sceneTexture.height)),
        histogramEnabled: 1,
        _padding0: 0
    )
    withUnsafeBytes(of: &extractUniforms) { bytes in
        extract.setFragmentBytes(bytes.baseAddress!, length: bytes.count, index: 0)
    }
    extract.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
    if let globalFence {
        extract.updateFence(globalFence, after: .fragment)
    }
    trackedEndEncoding(extract)

    let bloomThreadgroupMemoryLength = (24 * 24 + 16 * 24)
        * 4 * MemoryLayout<Float16>.stride
    guard pipelines.blur.maxTotalThreadsPerThreadgroup >= 16 * 16,
          commandBuffer.device.maxThreadgroupMemoryLength >= bloomThreadgroupMemoryLength else {
        workspace.histogramNeedsInitialization = true
        return nil
    }

    let reducePass = MTLComputePassDescriptor()
    attachGpuTiming(reducePass, commandBuffer: commandBuffer, stage: .histogramExposure)
    guard let reduce = trackedMakeComputeCommandEncoder(commandBuffer, descriptor: reducePass) else {
        workspace.histogramNeedsInitialization = true
        return nil
    }
    let fuseBloom = !NativeState.gpuTimingDetailEnabled
    reduce.label = fuseBloom
        ? "Metallum actual HDR exposure + bloom"
        : "Metallum actual HDR exposure"
    reduce.setComputePipelineState(pipelines.exposureReduce)
    reduce.setBuffer(workspace.histogram, offset: 0, index: 0)
    reduce.setBuffer(workspace.adaptiveState, offset: 0, index: 1)
    var reduceUniforms = MetallumHdrHistogramReduceUniforms(
        currentHeadroom: currentHeadroom,
        deltaTime: Float(min(deltaTime, 2.0)),
        forceReset: forceReset ? 1 : 0,
        _padding0: 0
    )
    withUnsafeBytes(of: &reduceUniforms) { bytes in
        reduce.setBytes(bytes.baseAddress!, length: bytes.count, index: 2)
    }
    reduce.dispatchThreads(
        MTLSize(width: 1, height: 1, depth: 1),
        threadsPerThreadgroup: MTLSize(width: 1, height: 1, depth: 1)
    )
    encodeColorGradingAutoExposureStep(
        encoder: reduce,
        device: commandBuffer.device,
        hdrStateBuffer: workspace.adaptiveState,
        deltaTime: Float(min(deltaTime, 2.0)),
        forceReset: forceReset
    )
    if fuseBloom {
        reduce.setComputePipelineState(pipelines.blur)
        reduce.setTexture(workspace.emission, index: 0)
        reduce.setTexture(workspace.bloom, index: 1)
        reduce.setThreadgroupMemoryLength(
            24 * 24 * 4 * MemoryLayout<Float16>.stride,
            index: 0
        )
        reduce.setThreadgroupMemoryLength(
            16 * 24 * 4 * MemoryLayout<Float16>.stride,
            index: 1
        )
        reduce.dispatchThreadgroups(
            MTLSize(
                width: (workspace.bloom.width + 15) / 16,
                height: (workspace.bloom.height + 15) / 16,
                depth: 1
            ),
            threadsPerThreadgroup: MTLSize(width: 16, height: 16, depth: 1)
        )
    }
    trackedEndEncoding(reduce)
    workspace.histogramNeedsInitialization = false

    if !fuseBloom {
        let bloomPass = MTLComputePassDescriptor()
        attachGpuTiming(bloomPass, commandBuffer: commandBuffer, stage: .bloomHorizontal)
        guard let bloom = trackedMakeComputeCommandEncoder(commandBuffer, descriptor: bloomPass) else {
            return nil
        }
        bloom.label = "Metallum actual-radiance bloom"
        bloom.setComputePipelineState(pipelines.blur)
        bloom.setTexture(workspace.emission, index: 0)
        bloom.setTexture(workspace.bloom, index: 1)
        bloom.setThreadgroupMemoryLength(
            24 * 24 * 4 * MemoryLayout<Float16>.stride,
            index: 0
        )
        bloom.setThreadgroupMemoryLength(
            16 * 24 * 4 * MemoryLayout<Float16>.stride,
            index: 1
        )
        bloom.dispatchThreadgroups(
            MTLSize(
                width: (workspace.bloom.width + 15) / 16,
                height: (workspace.bloom.height + 15) / 16,
                depth: 1
            ),
            threadsPerThreadgroup: MTLSize(width: 16, height: 16, depth: 1)
        )
        trackedEndEncoding(bloom)
    }

    return MetallumHdrWorldOutputs(
        emission: workspace.emission,
        bloom: workspace.bloom,
        adaptiveState: workspace.adaptiveState
    )
}

private func encodeHdrUiMask(
    commandBuffer: MTLCommandBuffer,
    finalTexture: MTLTexture,
    sceneTexture: MTLTexture,
    uiTexture: MTLTexture?,
    globalFence: MTLFence?,
    sourceEncoding: Int32,
    displayWidth: Int,
    displayHeight: Int
) -> MTLTexture? {
    guard
        let pipelines = ensureHdrPipelines(device: commandBuffer.device),
        let workspace = ensureHdrWorkspace(
            device: commandBuffer.device,
            sourceWidth: sceneTexture.width,
            sourceHeight: sceneTexture.height,
            displayWidth: displayWidth,
            displayHeight: displayHeight
        )
    else {
        return nil
    }

    let maskWidth = max((displayWidth + 1) / 2, 1)
    let maskHeight = max((displayHeight + 1) / 2, 1)
    if workspace.uiMaskA?.width != maskWidth
        || workspace.uiMaskA?.height != maskHeight
        || workspace.uiMaskB?.width != maskWidth
        || workspace.uiMaskB?.height != maskHeight {
        let descriptor = MTLTextureDescriptor.texture2DDescriptor(
            pixelFormat: .rg8Unorm,
            width: maskWidth,
            height: maskHeight,
            mipmapped: false
        )
        descriptor.storageMode = .private
        descriptor.usage = [.renderTarget, .shaderRead]
        descriptor.hazardTrackingMode = .tracked
        guard
            let maskA = commandBuffer.device.makeTexture(descriptor: descriptor),
            let maskB = commandBuffer.device.makeTexture(descriptor: descriptor)
        else {
            return nil
        }
        maskA.label = "Metallum HDR UI control A"
        maskB.label = "Metallum HDR UI control B"
        workspace.uiMaskA = maskA
        workspace.uiMaskB = maskB
    }
    guard let uiMaskA = workspace.uiMaskA, let uiMaskB = workspace.uiMaskB else {
        return nil
    }

    guard let uiCompare = makeHdrPassEncoder(
        commandBuffer: commandBuffer,
        target: uiMaskA,
        pipeline: pipelines.uiCompare,
        stage: .hdrReconstruction
    ) else {
        return nil
    }
    if let globalFence {
        uiCompare.waitForFence(globalFence, before: .fragment)
    }
    uiCompare.setFragmentTexture(uiTexture ?? finalTexture, index: 0)
    uiCompare.setFragmentTexture(sceneTexture, index: 1)
    var uiCompareUniforms = MetallumHdrUiCompareUniforms(
        sourceEncoding: UInt32(clamping: min(max(sourceEncoding, 0), 2)),
        seededUiAvailable: uiTexture == nil ? 0 : 1,
        scaleScene: sceneTexture.width == finalTexture.width
            && sceneTexture.height == finalTexture.height ? 0 : 1,
        _padding0: 0
    )
    withUnsafeBytes(of: &uiCompareUniforms) { bytes in
        uiCompare.setFragmentBytes(bytes.baseAddress!, length: bytes.count, index: 0)
    }
    uiCompare.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
    if let globalFence {
        uiCompare.updateFence(globalFence, after: .fragment)
    }
    trackedEndEncoding(uiCompare)

    guard let uiDilate = makeHdrPassEncoder(
        commandBuffer: commandBuffer,
        target: uiMaskB,
        pipeline: pipelines.uiDilate,
        stage: .hdrReconstruction
    ) else {
        return nil
    }
    uiDilate.setFragmentTexture(uiMaskA, index: 0)
    uiDilate.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
    trackedEndEncoding(uiDilate)

    return uiMaskB
}

private func encodeActualHdrUiMask(
    commandBuffer: MTLCommandBuffer,
    finalTexture: MTLTexture,
    sceneTexture: MTLTexture,
    uiTexture: MTLTexture?,
    globalFence: MTLFence?,
    displayWidth: Int,
    displayHeight: Int
) -> MTLTexture? {
    guard let pipelines = ensureActualHdrPipelines(device: commandBuffer.device),
          let workspace = ensureHdrWorkspace(
            device: commandBuffer.device,
            renderContractMode: 1,
            sourceWidth: sceneTexture.width,
            sourceHeight: sceneTexture.height,
            displayWidth: displayWidth,
            displayHeight: displayHeight
          ) else {
        return nil
    }

    let maskWidth = max((displayWidth + 1) / 2, 1)
    let maskHeight = max((displayHeight + 1) / 2, 1)
    if workspace.uiMaskA?.width != maskWidth
        || workspace.uiMaskA?.height != maskHeight
        || workspace.uiMaskB?.width != maskWidth
        || workspace.uiMaskB?.height != maskHeight {
        let descriptor = MTLTextureDescriptor.texture2DDescriptor(
            pixelFormat: .rg8Unorm,
            width: maskWidth,
            height: maskHeight,
            mipmapped: false
        )
        descriptor.storageMode = .private
        descriptor.usage = [.renderTarget, .shaderRead]
        descriptor.hazardTrackingMode = .tracked
        guard let maskA = commandBuffer.device.makeTexture(descriptor: descriptor),
              let maskB = commandBuffer.device.makeTexture(descriptor: descriptor) else {
            return nil
        }
        maskA.label = "Metallum actual HDR UI control A"
        maskB.label = "Metallum actual HDR UI control B"
        workspace.uiMaskA = maskA
        workspace.uiMaskB = maskB
    }
    guard let uiMaskA = workspace.uiMaskA, let uiMaskB = workspace.uiMaskB else {
        return nil
    }

    guard let compare = makeHdrPassEncoder(
        commandBuffer: commandBuffer,
        target: uiMaskA,
        pipeline: pipelines.uiCompare,
        stage: .actualHdrDisplay
    ) else {
        return nil
    }
    if let globalFence {
        compare.waitForFence(globalFence, before: .fragment)
    }
    compare.setFragmentTexture(uiTexture ?? finalTexture, index: 0)
    compare.setFragmentTexture(sceneTexture, index: 1)
    var uniforms = MetallumHdrUiCompareUniforms(
        sourceEncoding: 2,
        seededUiAvailable: uiTexture == nil ? 0 : 1,
        scaleScene: sceneTexture.width == finalTexture.width
            && sceneTexture.height == finalTexture.height ? 0 : 1,
        _padding0: 0
    )
    withUnsafeBytes(of: &uniforms) { bytes in
        compare.setFragmentBytes(bytes.baseAddress!, length: bytes.count, index: 0)
    }
    compare.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
    if let globalFence {
        compare.updateFence(globalFence, after: .fragment)
    }
    trackedEndEncoding(compare)

    guard let dilate = makeHdrPassEncoder(
        commandBuffer: commandBuffer,
        target: uiMaskB,
        pipeline: pipelines.uiDilate,
        stage: .actualHdrDisplay
    ) else {
        return nil
    }
    dilate.setFragmentTexture(uiMaskA, index: 0)
    dilate.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
    trackedEndEncoding(dilate)
    return uiMaskB
}

func encodeHdrEffects(
    commandBuffer: MTLCommandBuffer,
    finalTexture: MTLTexture,
    sceneTexture: MTLTexture,
    displaySceneTexture: MTLTexture,
    sceneDepthTexture: MTLTexture,
    semanticTexture: MTLTexture?,
    uiTexture: MTLTexture?,
    globalFence: MTLFence?,
    sourceEncoding: Int32,
    currentHeadroom: Float
) -> MetallumHdrOutputs? {
    guard let world = encodeHdrWorldEffects(
        commandBuffer: commandBuffer,
        sceneTexture: sceneTexture,
        sceneDepthTexture: sceneDepthTexture,
        semanticTexture: semanticTexture,
        globalFence: globalFence,
        sourceEncoding: sourceEncoding,
        currentHeadroom: currentHeadroom,
        displayWidth: displaySceneTexture.width,
        displayHeight: displaySceneTexture.height
    ), let uiMask = encodeHdrUiMask(
        commandBuffer: commandBuffer,
        finalTexture: finalTexture,
        sceneTexture: displaySceneTexture,
        uiTexture: uiTexture,
        globalFence: globalFence,
        sourceEncoding: sourceEncoding,
        displayWidth: displaySceneTexture.width,
        displayHeight: displaySceneTexture.height
    ) else {
        return nil
    }
    return MetallumHdrOutputs(
        emission: world.emission,
        bloom: world.bloom,
        uiMask: uiMask,
        adaptiveState: world.adaptiveState
    )
}

func encodeActualHdrEffects(
    commandBuffer: MTLCommandBuffer,
    finalTexture: MTLTexture,
    sceneTexture: MTLTexture,
    displaySceneTexture: MTLTexture,
    uiTexture: MTLTexture?,
    globalFence: MTLFence?,
    currentHeadroom: Float
) -> MetallumHdrOutputs? {
    guard let world = encodeActualHdrWorldEffects(
        commandBuffer: commandBuffer,
        sceneTexture: sceneTexture,
        globalFence: globalFence,
        sourceEncoding: 2,
        currentHeadroom: currentHeadroom,
        displayWidth: displaySceneTexture.width,
        displayHeight: displaySceneTexture.height
    ), let uiMask = encodeActualHdrUiMask(
        commandBuffer: commandBuffer,
        finalTexture: finalTexture,
        sceneTexture: displaySceneTexture,
        uiTexture: uiTexture,
        globalFence: globalFence,
        displayWidth: displaySceneTexture.width,
        displayHeight: displaySceneTexture.height
    ) else {
        return nil
    }
    return MetallumHdrOutputs(
        emission: world.emission,
        bloom: world.bloom,
        uiMask: uiMask,
        adaptiveState: world.adaptiveState
    )
}

func encodeNativeHdrWorldUiComposite(
    commandBuffer: MTLCommandBuffer,
    sceneTexture: MTLTexture,
    sceneDepthTexture: MTLTexture,
    semanticTexture: MTLTexture?,
    uiSeedTexture: MTLTexture,
    globalFence: MTLFence?,
    sourceEncoding: Int32,
    currentHeadroom: Float,
    hdrStrength: Float,
    bloomStrength: Float
) -> MTLTexture? {
    guard sceneTexture.width == uiSeedTexture.width,
          sceneTexture.height == uiSeedTexture.height,
          let world = encodeHdrWorldEffects(
            commandBuffer: commandBuffer,
            sceneTexture: sceneTexture,
            sceneDepthTexture: sceneDepthTexture,
            semanticTexture: semanticTexture,
            globalFence: globalFence,
            sourceEncoding: sourceEncoding,
            currentHeadroom: currentHeadroom,
            displayWidth: sceneTexture.width,
            displayHeight: sceneTexture.height
          ), let workspace = ensureHdrWorkspace(
            device: commandBuffer.device,
            sourceWidth: sceneTexture.width,
            sourceHeight: sceneTexture.height,
            displayWidth: sceneTexture.width,
            displayHeight: sceneTexture.height
          ), let pipeline = ensureGradedNativeWorldUiPipeline(device: commandBuffer.device),
          let samplers = presentSamplers(device: commandBuffer.device) else {
        return nil
    }

    let worldComposite: MTLTexture
    if let existing = workspace.worldComposite {
        worldComposite = existing
    } else {
        let descriptor = MTLTextureDescriptor.texture2DDescriptor(
            pixelFormat: .rgba16Float,
            width: sceneTexture.width,
            height: sceneTexture.height,
            mipmapped: false
        )
        descriptor.storageMode = .private
        descriptor.usage = [.renderTarget, .shaderRead]
        descriptor.hazardTrackingMode = .tracked
        guard let allocated = commandBuffer.device.makeTexture(descriptor: descriptor) else {
            return nil
        }
        allocated.label = "Metallum native HDR world"
        workspace.worldComposite = allocated
        worldComposite = allocated
    }

    let renderPass = MTLRenderPassDescriptor()
    renderPass.colorAttachments[0].texture = worldComposite
    renderPass.colorAttachments[0].loadAction = .dontCare
    renderPass.colorAttachments[0].storeAction = .store
    renderPass.colorAttachments[1].texture = uiSeedTexture
    renderPass.colorAttachments[1].loadAction = .dontCare
    renderPass.colorAttachments[1].storeAction = .store
    attachGpuTiming(renderPass, commandBuffer: commandBuffer, stage: .hdrReconstruction)
    guard let encoder = trackedMakeRenderCommandEncoder(commandBuffer, descriptor: renderPass) else {
        return nil
    }
    encoder.label = "Metallum fused native HDR world and SDR UI seed"
    if let globalFence {
        encoder.waitForFence(globalFence, before: .fragment)
    }
    encoder.setViewport(MTLViewport(
        originX: 0.0,
        originY: 0.0,
        width: Double(sceneTexture.width),
        height: Double(sceneTexture.height),
        znear: 0.0,
        zfar: 1.0
    ))
    encoder.setRenderPipelineState(pipeline)
    encoder.setFragmentTexture(sceneTexture, index: 0)
    encoder.setFragmentTexture(world.emission, index: 1)
    encoder.setFragmentTexture(world.bloom, index: 2)
    encoder.setFragmentTexture(semanticTexture ?? sceneTexture, index: 3)
    encoder.setFragmentTexture(sceneDepthTexture, index: 4)
    encoder.setFragmentSamplerState(samplers.nearest, index: 0)
    encoder.setFragmentSamplerState(samplers.linear, index: 1)
    var uniforms = MetallumPresentUniforms(
        mode: 2,
        sourceEncoding: UInt32(clamping: min(max(sourceEncoding, 0), 2)),
        diagnosticPattern: 0,
        currentHeadroom: currentHeadroom,
        hdrStrength: hdrStrength,
        bloomStrength: bloomStrength,
        sceneAvailable: 1,
        uiAvailable: 0,
        semanticAvailable: semanticTexture == nil ? 0 : 1
    )
    withUnsafeBytes(of: &uniforms) { bytes in
        encoder.setFragmentBytes(bytes.baseAddress!, length: bytes.count, index: 0)
    }
    encoder.setFragmentBuffer(world.adaptiveState, offset: 0, index: 1)
    bindColorGradingResources(encoder: encoder, device: commandBuffer.device)
    encoder.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
    if let globalFence {
        encoder.updateFence(globalFence, after: .fragment)
    }
    trackedEndEncoding(encoder)
    workspace.worldCompositeCommandBuffer = commandBuffer
    return worldComposite
}

func encodeActualNativeHdrWorldUiComposite(
    commandBuffer: MTLCommandBuffer,
    sceneTexture: MTLTexture,
    uiSeedTexture: MTLTexture,
    globalFence: MTLFence?,
    currentHeadroom: Float,
    hdrStrength: Float,
    bloomStrength: Float
) -> MTLTexture? {
    guard sceneTexture.pixelFormat == .rgba16Float,
          sceneTexture.width == uiSeedTexture.width,
          sceneTexture.height == uiSeedTexture.height,
          let world = encodeActualHdrWorldEffects(
            commandBuffer: commandBuffer,
            sceneTexture: sceneTexture,
            globalFence: globalFence,
            sourceEncoding: 2,
            currentHeadroom: currentHeadroom,
            displayWidth: sceneTexture.width,
            displayHeight: sceneTexture.height
          ), let workspace = ensureHdrWorkspace(
            device: commandBuffer.device,
            renderContractMode: 1,
            sourceWidth: sceneTexture.width,
            sourceHeight: sceneTexture.height,
            displayWidth: sceneTexture.width,
            displayHeight: sceneTexture.height
          ), let pipeline = ensureGradedActualNativeWorldUiPipeline(device: commandBuffer.device),
          let samplers = presentSamplers(device: commandBuffer.device) else {
        return nil
    }

    let worldComposite: MTLTexture
    if let existing = workspace.worldComposite {
        worldComposite = existing
    } else {
        let descriptor = MTLTextureDescriptor.texture2DDescriptor(
            pixelFormat: .rgba16Float,
            width: sceneTexture.width,
            height: sceneTexture.height,
            mipmapped: false
        )
        descriptor.storageMode = .private
        descriptor.usage = [.renderTarget, .shaderRead]
        descriptor.hazardTrackingMode = .tracked
        guard let allocated = commandBuffer.device.makeTexture(descriptor: descriptor) else {
            return nil
        }
        allocated.label = "Metallum actual native HDR world"
        workspace.worldComposite = allocated
        worldComposite = allocated
    }

    let renderPass = MTLRenderPassDescriptor()
    renderPass.colorAttachments[0].texture = worldComposite
    renderPass.colorAttachments[0].loadAction = .dontCare
    renderPass.colorAttachments[0].storeAction = .store
    renderPass.colorAttachments[1].texture = uiSeedTexture
    renderPass.colorAttachments[1].loadAction = .dontCare
    renderPass.colorAttachments[1].storeAction = .store
    attachGpuTiming(renderPass, commandBuffer: commandBuffer, stage: .actualHdrDisplay)
    guard let encoder = trackedMakeRenderCommandEncoder(commandBuffer, descriptor: renderPass) else {
        return nil
    }
    encoder.label = "Metallum actual HDR world + SDR UI seed"
    if let globalFence {
        encoder.waitForFence(globalFence, before: .fragment)
    }
    encoder.setViewport(MTLViewport(
        originX: 0.0,
        originY: 0.0,
        width: Double(sceneTexture.width),
        height: Double(sceneTexture.height),
        znear: 0.0,
        zfar: 1.0
    ))
    encoder.setRenderPipelineState(pipeline)
    encoder.setFragmentTexture(sceneTexture, index: 0)
    encoder.setFragmentTexture(world.bloom, index: 1)
    encoder.setFragmentSamplerState(samplers.nearest, index: 0)
    encoder.setFragmentSamplerState(samplers.linear, index: 1)
    var uniforms = MetallumPresentUniforms(
        mode: 2,
        sourceEncoding: 2,
        diagnosticPattern: 0,
        currentHeadroom: currentHeadroom,
        hdrStrength: hdrStrength,
        bloomStrength: bloomStrength,
        sceneAvailable: 1,
        uiAvailable: 0,
        semanticAvailable: 0
    )
    withUnsafeBytes(of: &uniforms) { bytes in
        encoder.setFragmentBytes(bytes.baseAddress!, length: bytes.count, index: 0)
    }
    encoder.setFragmentBuffer(world.adaptiveState, offset: 0, index: 1)
    bindColorGradingResources(encoder: encoder, device: commandBuffer.device)
    encoder.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
    if let globalFence {
        encoder.updateFence(globalFence, after: .fragment)
    }
    trackedEndEncoding(encoder)
    workspace.worldCompositeCommandBuffer = commandBuffer
    return worldComposite
}

func encodeSpatialHdrWorldComposite(
    commandBuffer: MTLCommandBuffer,
    sceneTexture: MTLTexture,
    sceneDepthTexture: MTLTexture,
    semanticTexture: MTLTexture?,
    globalFence: MTLFence?,
    sourceEncoding: Int32,
    currentHeadroom: Float,
    hdrStrength: Float,
    bloomStrength: Float,
    displayWidth: Int,
    displayHeight: Int
) -> MTLTexture? {
    let worldComposite: MTLTexture
    guard let world = encodeHdrWorldEffects(
        commandBuffer: commandBuffer,
        sceneTexture: sceneTexture,
        sceneDepthTexture: sceneDepthTexture,
        semanticTexture: semanticTexture,
        globalFence: globalFence,
        sourceEncoding: sourceEncoding,
        currentHeadroom: currentHeadroom,
        displayWidth: displayWidth,
        displayHeight: displayHeight
    ), let workspace = ensureHdrWorkspace(
        device: commandBuffer.device,
        sourceWidth: sceneTexture.width,
        sourceHeight: sceneTexture.height,
        displayWidth: displayWidth,
        displayHeight: displayHeight
    ) else {
        return nil
    }
    if let existing = workspace.worldComposite {
        worldComposite = existing
    } else {
        let descriptor = MTLTextureDescriptor.texture2DDescriptor(
            pixelFormat: .rgba16Float,
            width: sceneTexture.width,
            height: sceneTexture.height,
            mipmapped: false
        )
        descriptor.storageMode = .private
        descriptor.usage = [.renderTarget, .shaderRead]
        descriptor.hazardTrackingMode = .tracked
        guard let allocated = commandBuffer.device.makeTexture(descriptor: descriptor) else {
            return nil
        }
        allocated.label = "Metallum HDR spatial world"
        workspace.worldComposite = allocated
        worldComposite = allocated
    }
    guard let pipeline = ensureGradedWorldPresentPipeline(
        device: commandBuffer.device,
        colorFormat: .rgba16Float
    ), let samplers = presentSamplers(device: commandBuffer.device),
       let encoder = makeHdrPassEncoder(
        commandBuffer: commandBuffer,
        target: worldComposite,
        pipeline: pipeline,
        stage: .hdrReconstruction
    ) else {
        return nil
    }

    if let globalFence {
        encoder.waitForFence(globalFence, before: .fragment)
    }
    encoder.setFragmentTexture(sceneTexture, index: 0)
    encoder.setFragmentTexture(world.emission, index: 1)
    encoder.setFragmentTexture(world.bloom, index: 2)
    encoder.setFragmentTexture(semanticTexture ?? sceneTexture, index: 3)
    encoder.setFragmentTexture(sceneDepthTexture, index: 4)
    encoder.setFragmentSamplerState(samplers.nearest, index: 0)
    encoder.setFragmentSamplerState(samplers.linear, index: 1)
    var uniforms = MetallumPresentUniforms(
        mode: 2,
        sourceEncoding: UInt32(clamping: min(max(sourceEncoding, 0), 2)),
        diagnosticPattern: 0,
        currentHeadroom: currentHeadroom,
        hdrStrength: hdrStrength,
        bloomStrength: bloomStrength,
        sceneAvailable: 1,
        uiAvailable: 0,
        semanticAvailable: semanticTexture == nil ? 0 : 1
    )
    withUnsafeBytes(of: &uniforms) { bytes in
        encoder.setFragmentBytes(bytes.baseAddress!, length: bytes.count, index: 0)
    }
    encoder.setFragmentBuffer(world.adaptiveState, offset: 0, index: 1)
    bindColorGradingResources(encoder: encoder, device: commandBuffer.device)
    encoder.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
    if let globalFence {
        encoder.updateFence(globalFence, after: .fragment)
    }
    trackedEndEncoding(encoder)
    return worldComposite
}

func encodeActualSpatialHdrWorldComposite(
    commandBuffer: MTLCommandBuffer,
    sceneTexture: MTLTexture,
    globalFence: MTLFence?,
    currentHeadroom: Float,
    hdrStrength: Float,
    bloomStrength: Float,
    displayWidth: Int,
    displayHeight: Int
) -> MTLTexture? {
    guard sceneTexture.pixelFormat == .rgba16Float,
          let world = encodeActualHdrWorldEffects(
            commandBuffer: commandBuffer,
            sceneTexture: sceneTexture,
            globalFence: globalFence,
            sourceEncoding: 2,
            currentHeadroom: currentHeadroom,
            displayWidth: displayWidth,
            displayHeight: displayHeight
          ), let workspace = ensureHdrWorkspace(
            device: commandBuffer.device,
            renderContractMode: 1,
            sourceWidth: sceneTexture.width,
            sourceHeight: sceneTexture.height,
            displayWidth: displayWidth,
            displayHeight: displayHeight
          ) else {
        return nil
    }
    let worldComposite: MTLTexture
    if let existing = workspace.worldComposite {
        worldComposite = existing
    } else {
        let descriptor = MTLTextureDescriptor.texture2DDescriptor(
            pixelFormat: .rgba16Float,
            width: sceneTexture.width,
            height: sceneTexture.height,
            mipmapped: false
        )
        descriptor.storageMode = .private
        descriptor.usage = [.renderTarget, .shaderRead]
        descriptor.hazardTrackingMode = .tracked
        guard let allocated = commandBuffer.device.makeTexture(descriptor: descriptor) else {
            return nil
        }
        allocated.label = "Metallum actual HDR spatial world"
        workspace.worldComposite = allocated
        worldComposite = allocated
    }
    guard let pipeline = ensureGradedActualWorldPresentPipeline(
        device: commandBuffer.device,
        colorFormat: .rgba16Float
    ), let samplers = presentSamplers(device: commandBuffer.device),
       let encoder = makeHdrPassEncoder(
        commandBuffer: commandBuffer,
        target: worldComposite,
        pipeline: pipeline,
        stage: .actualHdrDisplay
       ) else {
        return nil
    }
    if let globalFence {
        encoder.waitForFence(globalFence, before: .fragment)
    }
    encoder.setFragmentTexture(sceneTexture, index: 0)
    encoder.setFragmentTexture(world.bloom, index: 1)
    encoder.setFragmentSamplerState(samplers.nearest, index: 0)
    encoder.setFragmentSamplerState(samplers.linear, index: 1)
    var uniforms = MetallumPresentUniforms(
        mode: 2,
        sourceEncoding: 2,
        diagnosticPattern: 0,
        currentHeadroom: currentHeadroom,
        hdrStrength: hdrStrength,
        bloomStrength: bloomStrength,
        sceneAvailable: 1,
        uiAvailable: 0,
        semanticAvailable: 0
    )
    withUnsafeBytes(of: &uniforms) { bytes in
        encoder.setFragmentBytes(bytes.baseAddress!, length: bytes.count, index: 0)
    }
    encoder.setFragmentBuffer(world.adaptiveState, offset: 0, index: 1)
    bindColorGradingResources(encoder: encoder, device: commandBuffer.device)
    encoder.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
    if let globalFence {
        encoder.updateFence(globalFence, after: .fragment)
    }
    trackedEndEncoding(encoder)
    return worldComposite
}
