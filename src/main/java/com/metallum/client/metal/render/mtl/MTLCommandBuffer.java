package com.metallum.client.metal.render.mtl;

import com.metallum.client.metal.render.bridge.MetalNativeBridge;
import com.metallum.client.metal.render.FrameInterpolationCommitBoundary;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;

import java.lang.foreign.MemorySegment;

@Environment(EnvType.CLIENT)
public final class MTLCommandBuffer {
    public enum PresentResult {
        FAILED,
        NO_DRAWABLE,
        STALE_GENERATION,
        PRESENTED,
        INTERPOLATION_QUEUE_BUSY,
        INCOMPATIBLE_UI;

        private static PresentResult fromNative(final int value) {
            return switch (value) {
                case 1 -> PRESENTED;
                case 0 -> NO_DRAWABLE;
                case 2 -> INTERPOLATION_QUEUE_BUSY;
                case 3 -> INCOMPATIBLE_UI;
                default -> FAILED;
            };
        }
    }

    private MemorySegment handle;

    MTLCommandBuffer(final MemorySegment handle) {
        this.handle = handle;
    }

    public MTLBlitCommandEncoder makeBlitCommandEncoder() {
        return wrapBlitEncoder(MetalNativeBridge.MTLCommandBuffer_makeBlitCommandEncoder(handle()));
    }

    public MTLBlitCommandEncoder makeTimedBlitCommandEncoder(final int gpuTimingStage) {
        return wrapBlitEncoder(MetalNativeBridge.MTLCommandBuffer_makeTimedBlitCommandEncoder_v1(
                handle(), gpuTimingStage
        ));
    }

    private static MTLBlitCommandEncoder wrapBlitEncoder(final MemorySegment encoder) {
        if (MetalNativeBridge.isNullHandle(encoder)) {
            throw new IllegalStateException("Failed to create MTLBlitCommandEncoder");
        }
        return new MTLBlitCommandEncoder(encoder);
    }

    public MTLRenderCommandEncoder makeRenderCommandEncoder(
            final MemorySegment colorTexture,
            final MemorySegment semanticTexture,
            final MemorySegment depthTexture,
            final double viewportWidth,
            final double viewportHeight,
            final int colorLoadAction,
            final float clearColorRed,
            final float clearColorGreen,
            final float clearColorBlue,
            final float clearColorAlpha,
            final int clearSemanticEnabled,
            final int clearDepthEnabled,
            final double clearDepth,
            final int gpuTimingStage
    ) {
        MemorySegment encoder = MetalNativeBridge.MTLCommandBuffer_makeRenderCommandEncoder(
                handle(),
                colorTexture,
                semanticTexture,
                depthTexture,
                viewportWidth,
                viewportHeight,
                colorLoadAction,
                clearColorRed,
                clearColorGreen,
                clearColorBlue,
                clearColorAlpha,
                clearSemanticEnabled,
                clearDepthEnabled,
                clearDepth,
                gpuTimingStage
        );
        if (MetalNativeBridge.isNullHandle(encoder)) {
            throw new IllegalStateException("Failed to create MTLRenderCommandEncoder");
        }
        return new MTLRenderCommandEncoder(encoder);
    }

    public void clearColorDepthTexturesRegion(
            final MemorySegment colorTexture,
            final float clearColorRed,
            final float clearColorGreen,
            final float clearColorBlue,
            final float clearColorAlpha,
            final MemorySegment depthTexture,
            final double clearDepth,
            final int regionX,
            final int regionY,
            final int regionWidth,
            final int regionHeight,
            final MemorySegment globalFence
    ) {
        MetalNativeBridge.MTLCommandBuffer_clearColorDepthTexturesRegion(
                handle(),
                colorTexture,
                clearColorRed,
                clearColorGreen,
                clearColorBlue,
                clearColorAlpha,
                depthTexture,
                clearDepth,
                regionX,
                regionY,
                regionWidth,
                regionHeight,
                globalFence
        );
    }

    public PresentResult encodePresentTextureToDrawable(
            final MemorySegment layer,
            final MemorySegment sourceTexture,
            final MemorySegment sceneTexture,
            final MemorySegment sceneDepthTexture,
            final MemorySegment semanticTexture,
            final MemorySegment uiTexture,
            final MemorySegment globalFence,
            final boolean spatialHdrPrecomposed,
            final int outputMode,
            final int sourceEncoding,
            final boolean materialGenerationActive,
            final boolean diagnosticPattern,
            final float currentHeadroom,
            final float hdrStrength,
            final float bloomStrength
    ) {
        return PresentResult.fromNative(MetalNativeBridge.MTLCommandBuffer_encodePresentTextureToDrawable(
                handle(),
                layer,
                sourceTexture,
                sceneTexture,
                sceneDepthTexture,
                semanticTexture,
                uiTexture,
                globalFence,
                spatialHdrPrecomposed ? 1 : 0,
                outputMode,
                sourceEncoding,
                materialGenerationActive ? 1 : 0,
                diagnosticPattern ? 1 : 0,
                currentHeadroom,
                hdrStrength,
                bloomStrength
        ));
    }

    public int encodeHdrUiBackdrop(
            final MemorySegment sourceTexture,
            final MemorySegment destinationTexture,
            final MemorySegment sceneDepthTexture,
            final MemorySegment semanticTexture,
            final MemorySegment globalFence,
            final int sourceEncoding,
            final boolean materialGenerationActive,
            final boolean spatialScalingEnabled,
            final boolean hdrPrecomposeEnabled,
            final boolean perceptualScalingEnabled,
            final boolean deferSpatialHdrUiSeed,
            final float currentHeadroom,
            final float hdrStrength,
            final float bloomStrength
    ) {
        return MetalNativeBridge.MTLCommandBuffer_encodeHdrUiBackdrop(
                handle(),
                sourceTexture,
                destinationTexture,
                sceneDepthTexture,
                semanticTexture,
                globalFence,
                sourceEncoding,
                materialGenerationActive,
                spatialScalingEnabled,
                hdrPrecomposeEnabled,
                perceptualScalingEnabled,
                deferSpatialHdrUiSeed,
                currentHeadroom,
                hdrStrength,
                bloomStrength
        );
    }

    public int materializePreparedHdrUiBackdrop(
            final MemorySegment sourceTexture,
            final MemorySegment destinationTexture,
            final MemorySegment globalFence
    ) {
        return MetalNativeBridge.MTLCommandBuffer_materializePreparedHdrUiBackdrop(
                handle(),
                sourceTexture,
                destinationTexture,
                globalFence
        );
    }

    public int encodeCoherentMenuBlur(
            final MemorySegment sourceTexture,
            final MemorySegment uiTexture,
            final MemorySegment globalFence,
            final float radius,
            final float currentHeadroom
    ) {
        return MetalNativeBridge.MTLCommandBuffer_encodeCoherentMenuBlur(
                handle(),
                sourceTexture,
                uiTexture,
                globalFence,
                radius,
                currentHeadroom
        );
    }

    public int encodeSpatialScreenshot(
            final MemorySegment rawSceneTexture,
            final MemorySegment uiTexture,
            final MemorySegment destinationTexture,
            final MemorySegment globalFence,
            final int sourceEncoding,
            final float currentHeadroom
    ) {
        return MetalNativeBridge.MTLCommandBuffer_encodeSpatialScreenshot(
                handle(),
                rawSceneTexture,
                uiTexture,
                destinationTexture,
                globalFence,
                sourceEncoding,
                currentHeadroom
        );
    }

    public void recordJavaWorkload(
            final long cpuToSharedBytes,
            final long cpuToSharedOperations,
            final long cpuTransientRequestedBytes,
            final long cpuTransientReservedBytes,
            final long gpuTransientRequestedBytes,
            final long gpuTransientReservedBytes,
            final long cpuRenderSubmissionNanos
    ) {
        if (cpuToSharedBytes < 0L
                || cpuToSharedOperations < 0L
                || cpuTransientRequestedBytes < 0L
                || cpuTransientReservedBytes < 0L
                || gpuTransientRequestedBytes < 0L
                || gpuTransientReservedBytes < 0L
                || cpuRenderSubmissionNanos < 0L) {
            throw new IllegalArgumentException("Java workload counters must be non-negative");
        }
        if (cpuTransientReservedBytes < cpuTransientRequestedBytes
                || gpuTransientReservedBytes < gpuTransientRequestedBytes) {
            throw new IllegalArgumentException("Transient reserved bytes must cover requested bytes");
        }
        MetalNativeBridge.metallum_gpu_timing_record_java_workload(
                handle(),
                cpuToSharedBytes,
                cpuToSharedOperations,
                cpuTransientRequestedBytes,
                cpuTransientReservedBytes,
                gpuTransientRequestedBytes,
                gpuTransientReservedBytes,
                cpuRenderSubmissionNanos
        );
    }

    public void commit() {
        MetalNativeBridge.MTLCommandBuffer_commit(handle());
    }

    public void commitWithSignal(final MemorySegment semaphore) {
        MetalNativeBridge.MTLCommandBuffer_commitWithSignal(handle(), semaphore);
    }

    /** Prepares a native interpolation ticket while this command buffer is still uncommitted. */
    public FrameInterpolationCommitBoundary.Status prepareFrameInterpolation(
            final FrameInterpolationCommitBoundary boundary,
            final long rendererGeneration
    ) {
        return boundary.prepare(handle(), rendererGeneration);
    }

    /** Prepares a production ticket with the full world/UI hand-off. */
    public FrameInterpolationCommitBoundary.Status prepareFrameInterpolation(
            final FrameInterpolationCommitBoundary boundary,
            final FrameInterpolationCommitBoundary.PreparationInput input
    ) {
        if (!handle().equals(input.commandBuffer())) {
            throw new IllegalArgumentException(
                    "Frame-interpolation input belongs to a different command buffer"
            );
        }
        return boundary.prepare(input);
    }

    /**
     * Commits renderer work before publishing its native interpolation ticket.
     * A commit exception cancels the ticket inside the boundary.
     */
    public FrameInterpolationCommitBoundary.Status commitWithSignalAndPublishFrameInterpolation(
            final MemorySegment semaphore,
            final FrameInterpolationCommitBoundary boundary
    ) {
        return boundary.commit(() -> MetalNativeBridge.MTLCommandBuffer_commitWithSignal(handle(), semaphore));
    }

    public boolean isCompleted() {
        if (MetalNativeBridge.isNullHandle(handle)) {
            return true;
        }
        return MetalNativeBridge.MTLCommandBuffer_isCompleted(handle()) == 1;
    }

    /**
     * Waits up to the requested duration for terminal GPU status. Both Metal
     * completion and Metal error mean that the buffer has finished executing.
     * A nonpositive timeout only checks its current status.
     */
    public boolean waitUntilCompleted(final long timeoutMs) {
        if (MetalNativeBridge.isNullHandle(handle)) {
            return true;
        }
        return MetalNativeBridge.MTLCommandBuffer_waitUntilCompleted(handle(), Math.max(timeoutMs, 0L)) == 0;
    }

    public void pushDebugGroup(final String label) {
        MetalNativeBridge.MTLCommandBuffer_pushDebugGroup(handle(), label);
    }

    public void popDebugGroup() {
        MetalNativeBridge.MTLCommandBuffer_popDebugGroup(handle());
    }

    public int encodeSodiumLightLegacyPatchBatch(
            final MemorySegment packet,
            final long commandCount,
            final MemorySegment globalFence
    ) {
        return MetalNativeBridge.MTLCommandBuffer_encodeSodiumLightLegacyPatchBatch(
                handle(),
                globalFence,
                packet,
                commandCount
        );
    }

    public int encodeTemporalDiagnostics(
            final MemorySegment depthTexture,
            final MemorySegment motionTexture,
            final MemorySegment reactiveTexture,
            final MemorySegment classificationTexture,
            final boolean preserveMaterialReactive,
            final MemorySegment globalFence,
            final MemorySegment lodDepth,
            final MemorySegment lodProjection,
            final long lodOffset
    ) {
        return MetalNativeBridge.metallum_encode_temporal_diagnostics_v3(
                handle(), depthTexture, motionTexture, reactiveTexture, classificationTexture,
                preserveMaterialReactive ? 1 : 0, globalFence, lodDepth, lodProjection, lodOffset
        );
    }

    public int encodeEntityVelocityReplay(
            final MemorySegment depthTexture,
            final MemorySegment motionTexture,
            final MemorySegment reactiveTexture,
            final MemorySegment classificationTexture,
            final MemorySegment packetsBuffer,
            final int packetCount
    ) {
        return MetalNativeBridge.metallum_commit_entity_velocity_replay(
                handle(), depthTexture, motionTexture, reactiveTexture, classificationTexture, packetsBuffer, packetCount
        );
    }

    public int encodeAdvancedLighting(
            final MemorySegment context,
            final MemorySegment packet
    ) {
        return MetalNativeBridge.metallum_lighting_upload_and_build_v1(
                context,
                handle(),
                packet
        );
    }

    public int encodeVoxelOccupancy(
            final MemorySegment context,
            final MemorySegment packet
    ) {
        return MetalNativeBridge.metallum_voxel_upload_apply_v1(
                context,
                handle(),
                packet
        );
    }

    public int encodeVoxelDebugChecksum(
            final MemorySegment context,
            final int level,
            final int slot
    ) {
        return MetalNativeBridge.metallum_voxel_debug_checksum_v1(
                context,
                handle(),
                level,
                slot
        );
    }

    /** Encodes one bounded batch of moving L6 pages and publishes its atlas write fence. */
    public int encodeDynamicVoxelShadow(
            final MemorySegment dynamicContext,
            final MemorySegment voxelContext,
            final MemorySegment atlas,
            final MemorySegment globalFence,
            final MemorySegment packet
    ) {
        return MetalNativeBridge.metallum_dynamic_shadow_encode_v1(
                dynamicContext, voxelContext, handle(), atlas, globalFence, packet
        );
    }

    public void close() {
        if (MetalNativeBridge.isNullHandle(handle)) {
            return;
        }
        MetalNativeBridge.metallum_release_object(handle);
        handle = MemorySegment.NULL;
    }

    /** Raw native command-buffer handle for typed bridge inputs. */
    public MemorySegment handle() {
        if (MetalNativeBridge.isNullHandle(handle)) {
            throw new IllegalStateException("MTLCommandBuffer is closed");
        }
        return handle;
    }
}
