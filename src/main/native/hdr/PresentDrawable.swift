import Foundation
import AppKit
import Darwin
import Metal
import MetalFX
import QuartzCore
import simd

@_cdecl("metallum_MTLCommandBuffer_encodePresentTextureToDrawable")
public func metallum_MTLCommandBuffer_encodePresentTextureToDrawable(
    _ commandBuffer: MTLCommandBuffer,
    _ layer: CAMetalLayer,
    _ sourceTexture: MTLTexture,
    _ sceneTexture: MTLTexture?,
    _ sceneDepthTexture: MTLTexture?,
    _ semanticTexture: MTLTexture?,
    _ uiTexture: MTLTexture?,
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
        let auditFrame = MetallumFiRealAudit.enabled ? NativeState.rendererFrameState.presentationSnapshot().frame : nil
        MetallumFiRealAudit.record("attempt", frame: auditFrame)
        // FI owns generated+mandatory-real pairs on its private serial queue.
        // Never block the renderer thread or let unmanaged N+1 overtake a live
        // pair. Drop this presentation immediately when the queue is busy.
        guard metallumCanPresentUnmanagedFrame(layer) else {
            return 2
        }

        let effectiveHeadroom = min(
            max(1.0, currentHeadroom.isFinite ? currentHeadroom : 1.0),
            8.0
        )
        guard let samplers = presentSamplers(device: commandBuffer.device) else {
            NSLog("[metallum] No present samplers for Metal device")
            return -1
        }

        if NativeState.debugVisualizationMode != 0,
           let motion = NativeState.lastMotionTexture,
           let reactive = NativeState.lastReactiveTexture {
            let classification = NativeState.lastClassificationTexture
            if let debugPipeline = ensureDebugPostPassPipeline(device: commandBuffer.device, colorFormat: sourceTexture.pixelFormat) {
                let renderPass = MTLRenderPassDescriptor()
                renderPass.colorAttachments[0].texture = sourceTexture
                renderPass.colorAttachments[0].loadAction = .dontCare
                renderPass.colorAttachments[0].storeAction = .store

                if let encoder = trackedMakeRenderCommandEncoder(commandBuffer, descriptor: renderPass) {
                    if let globalFence {
                        encoder.waitForFence(globalFence, before: .fragment)
                    }
                    encoder.setViewport(MTLViewport(
                        originX: 0.0,
                        originY: 0.0,
                        width: Double(sourceTexture.width),
                        height: Double(sourceTexture.height),
                        znear: 0.0,
                        zfar: 1.0
                    ))
                    encoder.setRenderPipelineState(debugPipeline)
                    encoder.setFragmentTexture(motion, index: 0)
                    encoder.setFragmentTexture(reactive, index: 1)
                    encoder.setFragmentTexture(classification ?? motion, index: 2)

                    struct DebugVisualizationUniforms {
                        var mode: UInt32
                        var width: Float
                        var height: Float
                        var padding: UInt32 = 0
                    }
                    var uniforms = DebugVisualizationUniforms(
                        mode: UInt32(NativeState.debugVisualizationMode),
                        width: Float(sourceTexture.width),
                        height: Float(sourceTexture.height)
                    )
                    withUnsafeBytes(of: &uniforms) { bytes in
                        encoder.setFragmentBytes(bytes.baseAddress!, length: bytes.count, index: 0)
                    }
                    encoder.setFragmentSamplerState(samplers.nearest, index: 0)
                    encoder.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
                    if let globalFence {
                        encoder.updateFence(globalFence, after: .fragment)
                    }
                    trackedEndEncoding(encoder)
                }
            }
        }

        let timingStats = NativeState.gpuTimingStats
        let waitToken = timingStats?.beginWait()
        let drawableWaitStart = DispatchTime.now().uptimeNanoseconds
        let nextDrawable: CAMetalDrawable? = layer.nextDrawable()
        let drawableWaitEnd = DispatchTime.now().uptimeNanoseconds
        metallumRecordRenderWait(drawableWaitStart, drawableWaitEnd)
        if let waitToken {
            timingStats?.recordWait(
                .nextDrawable,
                nanoseconds: drawableWaitEnd >= drawableWaitStart
                    ? drawableWaitEnd - drawableWaitStart
                    : 0,
                token: waitToken
            )
        }
        guard let drawable = nextDrawable else {
            return 0
        }

        let hasCompatibleUi = uiTexture != nil
            && uiTexture!.pixelFormat == .rgba8Unorm
            && uiTexture!.textureType == .type2D
            && uiTexture!.sampleCount == 1
            && objectAddress(uiTexture!.device) == objectAddress(commandBuffer.device)
            && uiTexture!.width == drawable.texture.width
            && uiTexture!.height == drawable.texture.height
        // A fullscreen/backing transition may briefly expose a new drawable
        // before Java has rebuilt its display-sized UI target. Presenting the
        // world-only fallback here produces a convincing all-black title
        // frame. Drop this transient frame and let the settled surface
        // configuration rebuild both resources atomically.
        if uiTexture != nil && !hasCompatibleUi {
            return 3
        }

        let spatialDiagnosticEnabled = MetallumPresentDiagnosticBudget.enabled
        let presentCommandBufferAddress = spatialDiagnosticEnabled ? objectAddress(commandBuffer) : 0
        var cachedSpatialEncodeCommandBufferAddress: UInt?
        var cachedSpatialOutputHandle: UInt?
        var spatialCandidateHandle: UInt?
        var selectionBranch: String? = nil
        var usesCurrentSpatialOutput = false
        let blur = NativeState.menuBlurWorkspaces[objectAddress(commandBuffer.device)]
        let menuBlurOutput = hasCompatibleUi
            && metallumOutputIsCurrent(blur?.resolvedCommandBuffer, commandBuffer)
            && blur?.resolvedSourceAddress == objectAddress(sourceTexture)
            ? blur?.resolvedWorld : nil
        let targetWorldTexture: MTLTexture
        var worldAlreadyEncoded = false
        if let menuBlurOutput {
            targetWorldTexture = menuBlurOutput
            worldAlreadyEncoded = true
        } else if hasCompatibleUi, uiTexture != nil {
            // Allocate or retrieve cached display-sized offscreen world texture
            if spatialDiagnosticEnabled {
                let spatialWorkspace = NativeState.spatialWorkspaces[objectAddress(commandBuffer.device)]
                cachedSpatialEncodeCommandBufferAddress = spatialWorkspace?.outputCommandBuffer.map { objectAddress($0) }
                if let output = spatialWorkspace?.output {
                    cachedSpatialOutputHandle = objectAddress(output)
                }
            }
            let scalerExtent = worldScalerExtent(
                sourceTexture: sourceTexture,
                fallbackWidth: drawable.texture.width,
                fallbackHeight: drawable.texture.height
            )
            let candidateSpatialOutput = currentSpatialOutput(
                commandBuffer: commandBuffer,
                inputTexture: sourceTexture,
                outputWidth: scalerExtent.width,
                outputHeight: scalerExtent.height
            )
            if spatialDiagnosticEnabled, let candidateSpatialOutput {
                spatialCandidateHandle = objectAddress(candidateSpatialOutput)
            }
            let candidateTemporalOutput = currentTemporalOutput(
                commandBuffer: commandBuffer,
                inputTexture: sourceTexture,
                outputWidth: scalerExtent.width,
                outputHeight: scalerExtent.height
            )
            let candidateNativeOutput = spatialHdrPrecomposed != 0
                ? currentNativeHdrWorldComposite(
                    commandBuffer: commandBuffer,
                    inputTexture: sourceTexture,
                    outputWidth: sourceTexture.width,
                    outputHeight: sourceTexture.height
                )
                : nil
            let precomposed = candidateNativeOutput ?? candidateTemporalOutput ?? candidateSpatialOutput

            if let precomposed {
                targetWorldTexture = precomposed
                worldAlreadyEncoded = true
                usesCurrentSpatialOutput = candidateNativeOutput == nil && candidateTemporalOutput == nil
                if spatialDiagnosticEnabled {
                    selectionBranch = candidateNativeOutput != nil
                        ? "native-hdr-current"
                        : (candidateTemporalOutput != nil ? "temporal-current" : "spatial-cache")
                }
            } else if let sceneTexture, let workspace = ensureHdrWorkspace(
                device: commandBuffer.device,
                renderContractMode: materialGenerationActive != 0 ? 1 : 0,
                sourceWidth: sceneTexture.width,
                sourceHeight: sceneTexture.height,
                displayWidth: drawable.texture.width,
                displayHeight: drawable.texture.height
            ) {
                let worldComposite: MTLTexture
                if let existing = workspace.displayWorldComposite,
                   existing.width == drawable.texture.width,
                   existing.height == drawable.texture.height {
                    worldComposite = existing
                } else {
                    let descriptor = MTLTextureDescriptor.texture2DDescriptor(
                        pixelFormat: .rgba16Float,
                        width: drawable.texture.width,
                        height: drawable.texture.height,
                        mipmapped: false
                    )
                    descriptor.storageMode = .private
                    descriptor.usage = [.renderTarget, .shaderRead]
                    guard let allocated = commandBuffer.device.makeTexture(descriptor: descriptor) else {
                        return -1
                    }
                    allocated.label = "Metallum HDR display world"
                    workspace.displayWorldComposite = allocated
                    if spatialDiagnosticEnabled {
                        MetallumPresentDiagnosticBudget.shared.emit(
                            "hdr-display-world-allocation",
                            fields: "scene=\(sceneTexture.width)x\(sceneTexture.height) drawable=\(drawable.texture.width)x\(drawable.texture.height)"
                        )
                    }
                    worldComposite = allocated
                }
                targetWorldTexture = worldComposite
                if spatialDiagnosticEnabled { selectionBranch = "hdr-workspace" }
            } else if let uiOnlyWorld = ensureUiOnlyWorldTexture(
                device: commandBuffer.device,
                width: drawable.texture.width,
                height: drawable.texture.height
            ) {
                targetWorldTexture = uiOnlyWorld
                if spatialDiagnosticEnabled { selectionBranch = "ui-only-world" }
            } else {
                targetWorldTexture = drawable.texture
                if spatialDiagnosticEnabled { selectionBranch = "drawable-fallback" }
            }
        } else {
            targetWorldTexture = drawable.texture
            if spatialDiagnosticEnabled { selectionBranch = "drawable-no-ui" }
        }

        var uiCompositeStatus: Int32 = 0
        // Precomposed candidates above already require this command buffer
        // and their exact output extent. Rechecking them would be a no-op.
        let worldStatus = worldAlreadyEncoded ? 1 : metallum_encodePresentationWorld(
            commandBuffer,
            targetWorldTexture,
            sourceTexture,
            sceneTexture,
            sceneDepthTexture,
            semanticTexture,
            globalFence,
            spatialHdrPrecomposed,
            outputMode,
            sourceEncoding,
            materialGenerationActive,
            diagnosticPattern,
            currentHeadroom,
            hdrStrength,
            bloomStrength
        )
        guard worldStatus == 1 else {
            return -1
        }

        if hasCompatibleUi, objectAddress(targetWorldTexture) != objectAddress(drawable.texture) {
            uiCompositeStatus = metallum_encodeUIComposite(
                commandBuffer,
                drawable.texture,
                targetWorldTexture,
                uiTexture,
                globalFence,
                outputMode,
                sourceEncoding,
                currentHeadroom,
                hdrStrength,
                bloomStrength
            )
            guard uiCompositeStatus == 1 else {
                return -1
            }
        }

        if spatialDiagnosticEnabled,
           selectionBranch == "spatial-cache",
           cachedSpatialEncodeCommandBufferAddress != nil,
           cachedSpatialEncodeCommandBufferAddress != Optional(presentCommandBufferAddress),
           let uiTexture {
            let sceneExtent = sceneTexture.map { "\($0.width)x\($0.height)" } ?? "none"
            let encodedCommandBuffer = cachedSpatialEncodeCommandBufferAddress.map { String($0) } ?? "nil"
            let cachedOutput = cachedSpatialOutputHandle.map { String($0) } ?? "nil"
            let candidateOutput = spatialCandidateHandle.map { String($0) } ?? "nil"
            let fields = "cb=\(presentCommandBufferAddress) encode_cb=\(encodedCommandBuffer) cached_output=\(cachedOutput) candidate=\(candidateOutput) selected=\(objectAddress(targetWorldTexture)) selection=\(selectionBranch) world_status=\(worldStatus) ui_status=\(uiCompositeStatus) ui_alias=\(objectAddress(targetWorldTexture) == objectAddress(uiTexture)) mode=\(outputMode) source_encoding=\(sourceEncoding) spatial_hdr_precomposed=\(spatialHdrPrecomposed) material_hdr=\(materialGenerationActive) source=\(sourceTexture.width)x\(sourceTexture.height) scene=\(sceneExtent) ui=\(uiTexture.width)x\(uiTexture.height) world=\(targetWorldTexture.width)x\(targetWorldTexture.height) drawable=\(drawable.texture.width)x\(drawable.texture.height)"
            MetallumPresentDiagnosticBudget.shared.emit("stale-spatial-selection", fields: fields)
        }

        let promotionScheduler = MetallumExtendedProMotionSchedulerRegistry.shared.scheduler(
            for: layer
        )
        let presentation = NativeState.rendererFrameState.presentationSnapshot()
        let frame = presentation.frame
        let promotionPlan = promotionScheduler.realOnlyPlan(
            renderDeltaSeconds: frame.map { Double($0.deltaSeconds) } ?? 0,
            displaySyncEnabled: layer.displaySyncEnabled
        )
        let completedPresenter = MetallumCompletedDrawablePresenter.shared
        let enqueueCompletedDrawable: (() -> Void)?
        let automatic = completedPresenter.followsGeometryMode
        let stableGeometry = presentation.stableGeometry && outputMode != 0
        if completedPresenter.admits(stableGeometry: stableGeometry),
           usesCurrentSpatialOutput, uiCompositeStatus == 1,
           sceneTexture != nil, layer.framebufferOnly, layer.displaySyncEnabled,
           !promotionPlan.useTimedPresentation, promotionScheduler.isCurrent(promotionPlan),
           promotionPlan.presentationIntervalSeconds.isFinite, promotionPlan.presentationIntervalSeconds > 0,
           let frame, frame.worldIdentity != 0,
           sourceTexture.width == Int(frame.renderWidth), sourceTexture.height == Int(frame.renderHeight),
           drawable.texture.width == Int(frame.displayWidth), drawable.texture.height == Int(frame.displayHeight) {
            let epoch = MetallumCompletedDrawablePresenter.Epoch(world: frame.worldIdentity,
                renderer: frame.rendererGenerationId, output: frame.outputGenerationId,
                display: promotionPlan.displayGeneration,
                geometryPolicy: automatic ? presentation.generation : 0)
            let submit = frame.submitIndex
            let displayWidth = frame.displayWidth, displayHeight = frame.displayHeight
            enqueueCompletedDrawable = {
                completedPresenter.enqueue(
                    layer: layer, commandBuffer: commandBuffer, drawable: drawable,
                    submit: submit, epoch: epoch, scheduler: promotionScheduler, plan: promotionPlan,
                    sourceStillCurrent: {
                        let currentPresentation = NativeState.rendererFrameState.presentationSnapshot()
                        guard let current = currentPresentation.frame,
                              !automatic || (currentPresentation.stableGeometry
                                  && currentPresentation.generation == epoch.geometryPolicy)
                        else { return false }
                        return current.worldIdentity == epoch.world
                            && current.rendererGenerationId == epoch.renderer
                            && current.outputGenerationId == epoch.output
                            && current.displayWidth == displayWidth && current.displayHeight == displayHeight
                            && current.submitIndex >= submit
                    }
                )
            }
        } else {
            completedPresenter.invalidate(layer: layer)
            enqueueCompletedDrawable = nil
        }
        promotionScheduler.present(
            commandBuffer: commandBuffer,
            drawable: drawable,
            kind: .realOnly,
            plan: promotionPlan,
            onPresented: auditFrame.map { frame in
                { feedback in
                    MetallumFiRealAudit.record("callback", frame: frame, time: feedback.presentedTimeSeconds)
                }
            },
            enqueueCompletedDrawable: enqueueCompletedDrawable
        )
        MetallumDrsFrameTiming.shared.markPresented(commandBuffer)
        if NativeState.gpuTimingStats != nil {
            MetallumGpuTimingCoordinator.shared.markPresented(
                commandBuffer,
                renderWidth: sourceTexture.width,
                renderHeight: sourceTexture.height,
                displayWidth: drawable.texture.width,
                displayHeight: drawable.texture.height,
                outputMode: outputMode,
                sourceEncoding: sourceEncoding,
                diagnosticPattern: diagnosticPattern != 0,
                hdrStrength: hdrStrength.isFinite
                    ? min(max(hdrStrength, 0.0), 2.0) : 1.0,
                bloomStrength: bloomStrength.isFinite
                    ? min(max(bloomStrength, 0.0), 1.0) : 0.22,
                currentHeadroom: effectiveHeadroom,
                displaySyncEnabled: layer.displaySyncEnabled
            )
        }
        return 1
    }
}
