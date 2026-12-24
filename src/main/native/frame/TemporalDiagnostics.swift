import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

private struct MetallumTemporalDiagnosticUniforms {
    var currentView: simd_float4x4
    var currentProjection: simd_float4x4
    var inverseCurrentView: simd_float4x4
    var inverseCurrentProjection: simd_float4x4
    var previousView: simd_float4x4
    // The previous depth history was rasterized with the prior frame's jittered
    // projection.  It is intentionally separate from previousProjection,
    // which remains unjittered for MetalFX motion vectors.
    var previousProjection: simd_float4x4
    var inversePreviousJitteredProjection: simd_float4x4
    // Keep the camera origin out of the GPU packet.  World-relative geometry is
    // already expressed around the current camera, so the diagnostic shader
    // only needs this delta to express that point in the previous frame.  It
    // must be formed before narrowing to Float: at Minecraft's legal far-world
    // positions Float(current) - Float(previous) drops ordinary sub-block
    // camera motion entirely.
    var cameraDelta: SIMD4<Float>
    var renderExtent: SIMD2<Float>
    var jitter: SIMD2<Float>
    var previousJitter: SIMD2<Float>
    var previousRenderExtent: SIMD2<Float>
    var resetMask: UInt32
    var previousDepthValid: UInt32
    var reserved0: UInt32 = 0
    var reserved1: UInt32 = 0
}

@_cdecl("metallum_encode_temporal_diagnostics_v2")
public func metallum_encode_temporal_diagnostics_v2(
    _ commandBuffer: MTLCommandBuffer,
    _ depthTexture: MTLTexture,
    _ motionTexture: MTLTexture,
    _ reactiveTexture: MTLTexture?,
    _ classificationTexture: MTLTexture?,
    _ preserveMaterialReactive: Int32,
    _ globalFence: MTLFence
) -> Int32 {
    metallum_encode_temporal_diagnostics_v3(commandBuffer, depthTexture, motionTexture,
        reactiveTexture, classificationTexture, preserveMaterialReactive, globalFence, nil, nil, 0)
}

@_cdecl("metallum_encode_temporal_diagnostics_v3")
public func metallum_encode_temporal_diagnostics_v3(
    _ commandBuffer: MTLCommandBuffer,
    _ depthTexture: MTLTexture,
    _ motionTexture: MTLTexture,
    _ reactiveTexture: MTLTexture?,
    _ classificationTexture: MTLTexture?,
    _ preserveMaterialReactive: Int32,
    _ globalFence: MTLFence,
    _ lodDepth: MTLTexture?,
    _ lodProjection: MTLBuffer?,
    _ lodOffset: Int64
) -> Int32 {
    let result = autoreleasepool { () -> Int32 in
        // A no-op/invalid-size pass must not leave the previous frame's
        // same-sized textures eligible for this source's FI hand-off.
        NativeState.frameInterpolationInputPublication = nil
        NativeState.temporalScalingInputs = nil
        // Renderer generation admission and the first valid camera publication
        // are separate events. A world hook may therefore arrive during the
        // short transition with no usable frame packet; skip that frame without
        // disabling the opt-in profile.
        guard let frame = NativeState.rendererFrameState.snapshot(),
              frame.diagnosticResourceBytes > 0
                || (frame.featureMask & MetallumFrameStateAbiV4.temporalBit != 0
                    && frame.upscaleResourceBytes > 0)
                // Spatial + FI reuses the pre-UI-safe depth/motion generator,
                // but does not attach a Temporal scaler or its history.
                || (frame.featureMask & MetallumFrameStateAbiV4.interpolationBit != 0
                    && frame.interpolationResourceBytes > 0) else { return 0 }
        let temporalOrDiagnostic = frame.diagnosticResourceBytes > 0
            || frame.featureMask & MetallumFrameStateAbiV4.temporalBit != 0
        guard depthTexture.pixelFormat == .depth32Float,
              motionTexture.pixelFormat == .rg16Float,
              objectAddress(depthTexture.device) == objectAddress(commandBuffer.device),
              objectAddress(motionTexture.device) == objectAddress(commandBuffer.device),
              !temporalOrDiagnostic || (reactiveTexture?.pixelFormat == .r8Unorm
                && reactiveTexture.map { objectAddress($0.device) == objectAddress(commandBuffer.device) } == true) else {
            return -2
        }
        let renderWidth = Int(frame.renderWidth)
        let renderHeight = Int(frame.renderHeight)
        let displayWidth = Int(frame.displayWidth)
        let displayHeight = Int(frame.displayHeight)
        let usesDynamicInputContent =
            frame.featureMask & MetallumFrameStateAbiV4.dynamicTemporalBit != 0
        if let classificationTexture = classificationTexture {
            guard classificationTexture.width == motionTexture.width,
                  classificationTexture.height == motionTexture.height,
                  classificationTexture.pixelFormat == .r8Unorm,
                  objectAddress(classificationTexture.device) == objectAddress(commandBuffer.device) else {
                return -2
            }
        }
        guard depthTexture.width == renderWidth,
              depthTexture.height == renderHeight,
              reactiveTexture.map({ motionTexture.width == $0.width && motionTexture.height == $0.height }) ?? true,
              motionTexture.width == (usesDynamicInputContent ? displayWidth : renderWidth),
              motionTexture.height == (usesDynamicInputContent ? displayHeight : renderHeight) else {
            return 0
        }
        // DH depth is only a motion input. Replacing the depth at partially
        // covered silhouettes makes the scaler reject stable history as
        // the jittered sample alternates between terrain and sky.
        let lodPipeline: MTLRenderPipelineState?
        if let lodDepth, let lodProjection, lodOffset >= 0, lodOffset % 16 == 0,
           lodOffset <= lodProjection.length - 88,
           frame.featureMask & MetallumFrameStateAbiV4.temporalBit != 0,
           lodDepth.width == renderWidth, lodDepth.height == renderHeight,
           lodDepth.pixelFormat == .depth32Float, lodDepth.textureType == .type2D,
           lodDepth.sampleCount == 1,
           objectAddress(lodDepth.device) == objectAddress(commandBuffer.device),
           objectAddress(lodProjection.device) == objectAddress(commandBuffer.device) {
            lodPipeline = ensureTemporalDiagnosticPipeline(device: commandBuffer.device, lod: true)
        } else {
            lodPipeline = nil
        }
        guard let pipeline = lodPipeline ?? ensureTemporalDiagnosticPipeline(device: commandBuffer.device) else { return -3 }

        let diagnosticDepth: MTLTexture
        let depthHistory: MetallumTemporalDepthHistory?
        if usesDynamicInputContent {
            guard let inputDepth = ensureTemporalInputDepth(
                    device: commandBuffer.device,
                    width: displayWidth,
                    height: displayHeight
                  ),
                  let depthCopy = trackedMakeBlitCommandEncoder(commandBuffer) else {
                return -4
            }
            depthCopy.label = "Metallum temporal dynamic depth pack"
            depthCopy.waitForFence(globalFence)
            depthCopy.copy(
                from: depthTexture,
                sourceSlice: 0,
                sourceLevel: 0,
                sourceOrigin: .init(),
                sourceSize: MTLSize(width: renderWidth, height: renderHeight, depth: 1),
                to: inputDepth.texture,
                destinationSlice: 0,
                destinationLevel: 0,
                destinationOrigin: .init()
            )
            depthCopy.updateFence(globalFence)
            trackedEndEncoding(depthCopy)
            diagnosticDepth = inputDepth.texture
            depthHistory = ensureTemporalDepthHistory(
                device: commandBuffer.device,
                width: displayWidth,
                height: displayHeight
            )
        } else {
            diagnosticDepth = depthTexture
            depthHistory = ensureTemporalDepthHistory(
                device: commandBuffer.device,
                width: renderWidth,
                height: renderHeight
            )
        }
        let previousPublishedFrame = NativeState.rendererFrameState.previousSnapshot()
        let hasPreviousDepth = depthHistory?.isValid == true && frame.resetMask == 0
            && depthHistory?.frameId == previousPublishedFrame?.frameId
            && previousPublishedFrame != nil

        let cameraDeltaX = frame.currentCameraPosition[0] - frame.previousCameraPosition[0]
        let cameraDeltaY = frame.currentCameraPosition[1] - frame.previousCameraPosition[1]
        let cameraDeltaZ = frame.currentCameraPosition[2] - frame.previousCameraPosition[2]
        let largestFloat = Double(Float.greatestFiniteMagnitude)
        guard cameraDeltaX.isFinite, cameraDeltaY.isFinite, cameraDeltaZ.isFinite,
              abs(cameraDeltaX) <= largestFloat,
              abs(cameraDeltaY) <= largestFloat,
              abs(cameraDeltaZ) <= largestFloat else {
            // Do not feed non-finite reprojection data to MetalFX.  This only
            // applies to invalid camera input outside the game's world bounds;
            // normal teleports are already covered by the FrameState reset.
            return -2
        }
        let currentView = frame.currentView
        let currentProjection = frame.currentProjection
        // The canonical unjittered packet projection intentionally omits
        // vanilla's post-projection B for lighting/FI camera parameters.
        // Temporal motion instead needs the complete previous raster P * B.
        // Use published-frame jitter, which follows previousProjection even
        // when a depth diagnostic was skipped; depthHistory.jitter still
        // describes the separate previous-depth lookup below.
        let previousRasterJitter = frame.resetMask != 0
            ? SIMD2(frame.jitterX, frame.jitterY)
            : SIMD2(previousPublishedFrame?.jitterX ?? 0, previousPublishedFrame?.jitterY ?? 0)
        let previousRasterExtent = frame.resetMask != 0 ? SIMD2(Float(frame.renderWidth), Float(frame.renderHeight))
            : SIMD2(Float(previousPublishedFrame?.renderWidth ?? frame.renderWidth),
                    Float(previousPublishedFrame?.renderHeight ?? frame.renderHeight))
        var uniforms = MetallumTemporalDiagnosticUniforms(
            currentView: currentView,
            currentProjection: currentProjection,
            inverseCurrentView: currentView.inverse,
            inverseCurrentProjection: currentProjection.inverse,
            previousView: frame.previousView,
            previousProjection: metallumTemporalUnjitteredRasterProjection(
                frame.previousProjection,
                jitter: previousRasterJitter,
                renderExtent: previousRasterExtent
            ),
            inversePreviousJitteredProjection: frame.previousProjection.inverse,
            cameraDelta: SIMD4(
                Float(cameraDeltaX), Float(cameraDeltaY), Float(cameraDeltaZ), 0
            ),
            renderExtent: SIMD2(Float(frame.renderWidth), Float(frame.renderHeight)),
            jitter: SIMD2(frame.jitterX, frame.jitterY),
            previousJitter: depthHistory?.jitter ?? .zero,
            previousRenderExtent: (hasPreviousDepth ? depthHistory?.activeExtent : nil) ?? previousRasterExtent,
            resetMask: UInt32(truncatingIfNeeded: frame.resetMask),
            previousDepthValid: hasPreviousDepth ? 1 : 0
        )
        let pass = MTLRenderPassDescriptor()
        pass.colorAttachments[0].texture = motionTexture
        pass.colorAttachments[0].loadAction = .dontCare
        pass.colorAttachments[0].storeAction = .store
        if let reactiveTexture {
            pass.colorAttachments[1].texture = reactiveTexture
            pass.colorAttachments[1].loadAction = preserveMaterialReactive != 0 ? .load : .clear
            pass.colorAttachments[1].clearColor = MTLClearColorMake(0, 0, 0, 0)
            pass.colorAttachments[1].storeAction = .store
        }
        if let classificationTexture = classificationTexture {
            pass.colorAttachments[2].texture = classificationTexture
            pass.colorAttachments[2].loadAction = .dontCare
            pass.colorAttachments[2].storeAction = .store
        }
        attachGpuTiming(pass, commandBuffer: commandBuffer, stage: .temporalInputs)
        guard let encoder = commandBuffer.makeRenderCommandEncoder(descriptor: pass) else { return -4 }
        encoder.label = "Metallum temporal camera-motion diagnostic"
        encoder.waitForFence(globalFence, before: .fragment)
        encoder.setViewport(MTLViewport(
            originX: 0,
            originY: 0,
            width: Double(frame.renderWidth),
            height: Double(frame.renderHeight),
            znear: 0,
            zfar: 1
        ))
        encoder.setScissorRect(MTLScissorRect(
            x: 0,
            y: 0,
            width: Int(frame.renderWidth),
            height: Int(frame.renderHeight)
        ))
        encoder.setRenderPipelineState(pipeline)
        encoder.setFragmentTexture(diagnosticDepth, index: 0)
        encoder.setFragmentTexture(depthHistory?.texture ?? diagnosticDepth, index: 1)
        if lodPipeline != nil {
            encoder.setFragmentTexture(lodDepth, index: 2)
            encoder.setFragmentBuffer(lodProjection, offset: Int(lodOffset), index: 1)
        }
        encoder.setFragmentBytes(
            &uniforms,
            length: MemoryLayout<MetallumTemporalDiagnosticUniforms>.stride,
            index: 0
        )
        encoder.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
        // Main depth and all renderer textures use untracked hazards. Carry the
        // read dependency through the shared fence before the following UI
        // depth clear; dynamic inputs were copied into their persistent
        // display-sized textures above.
        encoder.updateFence(globalFence, after: .fragment)
        encoder.endEncoding()
        if let depthHistory,
           let blit = trackedMakeBlitCommandEncoder(commandBuffer) {
            blit.label = "Metallum temporal depth history"
            blit.waitForFence(globalFence)
            blit.copy(
                from: diagnosticDepth,
                sourceSlice: 0,
                sourceLevel: 0,
                sourceOrigin: .init(),
                sourceSize: MTLSize(width: renderWidth, height: renderHeight, depth: 1),
                to: depthHistory.texture,
                destinationSlice: 0,
                destinationLevel: 0,
                destinationOrigin: .init()
            )
            // The main depth attachment is untracked. Its next encoder may
            // clear it for the first-person hand, so make that clear wait for
            // this blit's read as well as the preceding motion pass.
            blit.updateFence(globalFence)
            trackedEndEncoding(blit)
            depthHistory.jitter = SIMD2(frame.jitterX, frame.jitterY)
            depthHistory.activeExtent = SIMD2(Float(frame.renderWidth), Float(frame.renderHeight))
            depthHistory.frameId = frame.frameId
            depthHistory.isValid = true
        }
        let currentWorldDepth = usesDynamicInputContent ? diagnosticDepth
            : (depthHistory?.frameId == frame.frameId ? depthHistory?.texture : nil)
        if frame.featureMask & MetallumFrameStateAbiV4.temporalBit != 0,
           let currentWorldDepth, let reactiveTexture {
            NativeState.temporalScalingInputs = MetallumTemporalScalingInputs(
                producer: commandBuffer, identity: MetallumTemporalInputIdentity(frame: frame),
                worldDepth: currentWorldDepth, motion: motionTexture, reactive: reactiveTexture
            )
        }
        if frame.featureMask & MetallumFrameStateAbiV4.interpolationBit != 0,
           frame.interpolationResourceBytes > 0,
           let fiDepth = currentWorldDepth {
            // The dynamic coordinator consumes the packed depth and motion
            // immediately after this producer on the same serial queue.
            NativeState.frameInterpolationInputPublication = MetallumFrameInterpolationInputPublication(
                identity: MetallumTemporalInputIdentity(frame: frame),
                producerID: ObjectIdentifier(commandBuffer),
                depth: fiDepth,
                motion: motionTexture
            )
        }
        NativeState.lastMotionTexture = motionTexture
        NativeState.lastReactiveTexture = reactiveTexture
        NativeState.lastClassificationTexture = classificationTexture
        return 1
    }
    return result
}

/** Retained for older Java/native pairs; v1 never carries a material reactive seed. */
@_cdecl("metallum_encode_temporal_diagnostics_v1")
public func metallum_encode_temporal_diagnostics_v1(
    _ commandBuffer: MTLCommandBuffer,
    _ depthTexture: MTLTexture,
    _ motionTexture: MTLTexture,
    _ reactiveTexture: MTLTexture?,
    _ classificationTexture: MTLTexture?,
    _ globalFence: MTLFence
) -> Int32 {
    metallum_encode_temporal_diagnostics_v2(
        commandBuffer,
        depthTexture,
        motionTexture,
        reactiveTexture,
        classificationTexture,
        0,
        globalFence
    )
}
