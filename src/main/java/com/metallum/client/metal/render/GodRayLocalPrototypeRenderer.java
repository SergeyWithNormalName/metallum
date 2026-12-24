package com.metallum.client.metal.render;

import com.metallum.Metallum;
import com.metallum.client.lighting.LightWorldToken;
import com.metallum.client.metal.render.bridge.MetalNativeBridge;
import com.metallum.client.metal.render.mtl.MTLBlendFactor;
import com.metallum.client.metal.render.mtl.MTLBlendOperation;
import com.metallum.client.metal.render.mtl.MTLColorWriteMask;
import com.metallum.client.metal.render.mtl.MTLPixelFormat;
import com.metallum.client.metal.render.mtl.MTLPrimitiveType;
import com.metallum.client.metal.render.mtl.MTLRenderCommandEncoder;
import com.metallum.client.metal.render.mtl.MTLRenderPipelineDescriptor;
import com.metallum.client.voxel.VoxelClipmapSnapshot;
import com.mojang.blaze3d.textures.GpuTexture;
import com.metallum.client.renderer.temporal.FrameState;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.pipeline.TextureTarget;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;
import com.metallum.client.renderer.style.VisualStyleProfile;
import com.metallum.client.renderer.style.VisualStyleRuntime;

import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;

/** Static local-source scattering using the current L5 voxel grid. */
final class GodRayLocalPrototypeRenderer implements AutoCloseable {
    static final int UNIFORMS_BYTES = 256;
    private static final int SOURCE_BATCH_STRIDE_BYTES = GodRayLocalPrototypeBatchAbi.STRIDE_BYTES;

    private static final int MAX_TARGET_WIDTH = 128;
    private static final int MAX_TARGET_HEIGHT = 80;
    private static final int VIEW_SAMPLE_COUNT = 12;
    private static final int MAX_DDA_STEPS = 64;
    private static final float MAX_TRACE_DISTANCE = 64.0f;
    private static final float EXTINCTION_COEFFICIENT = 0.10f;
    // Clamp the prior 10:1 scattering/extinction ratio to its energy-safe upper bound.
    // Registry intensity is game-relative; do not compensate with radianceScale.
    private static final float SCATTERING_ALBEDO = 1.0f;
    private static final float ANISOTROPY_G = 0.0f;
    private static final float RADIANCE_SCALE = 1.5f;
    private static final boolean EDGE_REFINEMENT_ENABLED = true;
    private static final boolean DEPTH_TILE_REDUCTION_ENABLED = true;
    private static final int VOXEL_PARAMS_BYTES = 256;
    private static final int TEMPORAL_REACTIVE_PARAMS_BYTES = 48;
    private static final int LOGICAL_BRICK_EDGE = 32;
    private static final int MAX_VOXEL_DDA_STEPS = 64;
    private static final int PARAMS_BUFFER_SLOT = 16;
    private static final int SOURCE_BATCH_BUFFER_SLOT = GodRayLocalPrototypeBatchAbi.BUFFER_SLOT;
    private static final int OCCUPANCY_BUFFER_SLOT_0 = 17;
    private static final int OPTICAL_BUFFER_SLOT_0 = 20;
    private static final int METADATA_BUFFER_SLOT_0 = 23;
    private static final float MINIMUM_TRANSMITTANCE = 1.0f / 32.0f;

    private final MetalDevice device;
    private final MetalGpuBuffer uniformsRing;
    private final MetalGpuBuffer voxelParamsRing;
    private final MetalGpuBuffer temporalReactiveParamsRing;
    private final GodRayLocalPrototypeSourceSelector sourceSelector =
            new GodRayLocalPrototypeSourceSelector();
    private final @Nullable GodRayLocalTileCensus tileCensus;
    private final float[] projectionElements = new float[16];
    private final float[] viewElements = new float[16];
    private final Matrix4f projectionScratch = new Matrix4f();
    private final Matrix4f boundsProjectionScratch = new Matrix4f();
    private final Matrix4f boundsViewScratch = new Matrix4f();
    private final Matrix4f depthProjectionScratch = new Matrix4f();
    private final Matrix4f inverseProjectionScratch = new Matrix4f();
    private final Matrix4f inversePostProjectionScratch = new Matrix4f();
    private final Matrix4f viewScratch = new Matrix4f();
    private final Matrix4f viewToWorldScratch = new Matrix4f();
    private final Vector4f cameraOriginViewH = new Vector4f();
    private final Vector3f cameraOriginView = new Vector3f();
    private final Vector3f cameraOriginWorld = new Vector3f();
    private final Vector3f boundsCenterView = new Vector3f();

    private MemorySegment integratePipeline = MemorySegment.NULL;
    private MemorySegment edgeIntegratePipeline = MemorySegment.NULL;
    private MemorySegment filterPipeline = MemorySegment.NULL;
    private MemorySegment compositePipeline = MemorySegment.NULL;
    private MemorySegment temporalReactivePipeline = MemorySegment.NULL;
    private MemorySegment temporalReactiveHistoryPipeline = MemorySegment.NULL;
    private MemorySegment multiIntegratePipeline = MemorySegment.NULL;
    private MemorySegment multiEdgeIntegratePipeline = MemorySegment.NULL;
    private MemorySegment depthReductionPipeline = MemorySegment.NULL;
    private @Nullable MetalGpuBuffer sourceBatchParamsRing;
    private @Nullable TextureTarget radianceTarget;
    private @Nullable MetalGpuTexture edgeRadianceTarget;
    private @Nullable MetalGpuTexture filteredRadianceTarget;
    private @Nullable MetalGpuTexture filteredEdgeRadianceTarget;
    private @Nullable MetalGpuTexture depthReductionTarget;
    private final MetalGpuTexture[] temporalRayHistory = new MetalGpuTexture[2];
    private int temporalRayHistoryReadIndex;
    private int temporalRayHistoryWidth;
    private int temporalRayHistoryHeight;
    private boolean temporalRayHistoryValid;
    private long temporalRayHistoryFrameId = Long.MIN_VALUE;
    private long temporalRayHistoryWorldIdentity;
    private long temporalRayHistoryDimensionIdentity;
    private long temporalRayHistoryRendererGeneration;
    private int temporalRayHistoryRenderWidth;
    private int temporalRayHistoryRenderHeight;
    private double temporalRayHistoryJitterX;
    private double temporalRayHistoryJitterY;
    private final long[] rayMaskSubmitBySlot = new long[MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT];
    private final long[] rayMaskFrameBySlot = new long[MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT];
    private final int[] rayMaskSourceWidthBySlot = new int[MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT];
    private final int[] rayMaskSourceHeightBySlot = new int[MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT];
    private int radianceWidth;
    private int radianceHeight;
    private boolean disabledAfterFailure;
    private boolean failureLogged;

    private static final boolean VALIDATION_RECEIPT =
            "1".equals(System.getenv("METALLUM_LOCAL_GOD_RAYS_VALIDATION"));
    /**
     * Diagnostic-only far-pass upper-bound ablation. Skips the far integrate
     * pass and zeroes its target; never enabled in shipping runs.
     */
    private static final boolean FAR_PASS_ABLATION =
            "1".equals(System.getenv("METALLUM_LOCAL_GOD_RAYS_FAR_ABLATION"));
    private static final Vector4f ZERO_CLEAR = new Vector4f(0.0f, 0.0f, 0.0f, 0.0f);
    private boolean farAblationReceiptEmitted;
    private boolean validationReceiptEmitted;
    private boolean temporalMaskReceiptEmitted;
    private boolean temporalProbeReceiptEmitted;
    private boolean fiProbeReceiptEmitted;
    private final long[] integratedSubmitBySlot = new long[MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT];
    private final long[] integratedFrameBySlot = new long[MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT];
    private final int[] integratedSourceWidthBySlot = new int[MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT];
    private final int[] integratedSourceHeightBySlot = new int[MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT];
    private final boolean[] integratedProjectedBoundsEnabledBySlot =
            new boolean[MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT];
    private final boolean[] integratedBatchBySlot = new boolean[MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT];
    private final GodRayLocalProjectedBounds.Rect[] integratedBoundsBySlot =
            new GodRayLocalProjectedBounds.Rect[MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT];
    private boolean closed;

    GodRayLocalPrototypeRenderer(final MetalDevice device) {
        this.device = Objects.requireNonNull(device, "device");
        this.uniformsRing = new MetalGpuBuffer(
                device,
                GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST,
                (long) UNIFORMS_BYTES * MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT
        );
        this.voxelParamsRing = new MetalGpuBuffer(
                device,
                GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST,
                (long) VOXEL_PARAMS_BYTES * MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT
        );
        this.temporalReactiveParamsRing = new MetalGpuBuffer(
                device,
                GpuBuffer.USAGE_MAP_WRITE | GpuBuffer.USAGE_COPY_DST,
                (long) TEMPORAL_REACTIVE_PARAMS_BYTES * MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT
        );
        this.sourceBatchParamsRing = GodRayLocalPrototypeConfig.batchSourcesEnabled()
                ? new MetalGpuBuffer(
                        device,
                        GpuBuffer.USAGE_MAP_WRITE | GpuBuffer.USAGE_COPY_DST,
                        (long) SOURCE_BATCH_STRIDE_BYTES * MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT
                )
                : null;
        this.tileCensus = GodRayLocalTileCensus.ENABLED
                ? new GodRayLocalTileCensus(device)
                : null;
        Arrays.fill(this.integratedSubmitBySlot, Long.MIN_VALUE);
        Arrays.fill(this.integratedFrameBySlot, Long.MIN_VALUE);
        Arrays.fill(this.rayMaskSubmitBySlot, Long.MIN_VALUE);
        Arrays.fill(this.rayMaskFrameBySlot, Long.MIN_VALUE);
    }

    GodRayLocalPrototypeSourceSelector.@Nullable SourceFrame selectSource(
            final LightWorldToken world,
            final FrameState frame
    ) {
        if (this.closed || this.disabledAfterFailure) {
            return null;
        }
        return this.sourceSelector.select(world, frame);
    }

    GodRayLocalPrototypeSourceSelector.@Nullable SourceBatchFrame selectSources(
            final LightWorldToken world,
            final FrameState frame
    ) {
        if (this.closed || this.disabledAfterFailure) return null;
        return this.sourceSelector.selectBatch(world, frame);
    }






    boolean integrate(
            final MetalGpuTexture source,
            final @Nullable MetalGpuTexture worldDepth,
            final @Nullable VoxelOccupancyGpuResources voxelResources,
            final @Nullable VoxelClipmapSnapshot voxelSnapshot,
            final @Nullable FrameState frameState,
            final int inFlightSlot,
            final GodRayLocalPrototypeSourceSelector.@Nullable SourceFrame sourceFrame
    ) {
        return this.integrateInternal(
                source, worldDepth, voxelResources, voxelSnapshot, frameState, inFlightSlot,
                sourceFrame, null
        );
    }

    boolean integrateBatch(
            final MetalGpuTexture source,
            final @Nullable MetalGpuTexture worldDepth,
            final @Nullable VoxelOccupancyGpuResources voxelResources,
            final @Nullable VoxelClipmapSnapshot voxelSnapshot,
            final @Nullable FrameState frameState,
            final int inFlightSlot,
            final GodRayLocalPrototypeSourceSelector.@Nullable SourceBatchFrame sourceBatch
    ) {
        return this.integrateInternal(
                source, worldDepth, voxelResources, voxelSnapshot, frameState, inFlightSlot,
                null, sourceBatch
        );
    }

    private boolean integrateInternal(
            final MetalGpuTexture source,
            final @Nullable MetalGpuTexture worldDepth,
            final @Nullable VoxelOccupancyGpuResources voxelResources,
            final @Nullable VoxelClipmapSnapshot voxelSnapshot,
            final @Nullable FrameState frameState,
            final int inFlightSlot,
            final GodRayLocalPrototypeSourceSelector.@Nullable SourceFrame sourceFrame,
            final GodRayLocalPrototypeSourceSelector.@Nullable SourceBatchFrame sourceBatch
    ) {
        if (inFlightSlot >= 0 && inFlightSlot < MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT) {
            this.rayMaskSubmitBySlot[inFlightSlot] = Long.MIN_VALUE;
            this.rayMaskFrameBySlot[inFlightSlot] = Long.MIN_VALUE;
            this.rayMaskSourceWidthBySlot[inFlightSlot] = 0;
            this.rayMaskSourceHeightBySlot[inFlightSlot] = 0;
        }
        GodRayLocalPrototypeSourceSelector.@Nullable SourceFrame primarySource = sourceBatch != null
                ? sourceBatch.primary() : sourceFrame;
        if (this.closed || this.disabledAfterFailure || source.isClosed()
                || source.device() != this.device
                || source.getFormat() != GpuFormat.RGBA16_FLOAT
                || worldDepth == null || worldDepth.isClosed()
                || worldDepth.device() != this.device
                || worldDepth.getFormat() != GpuFormat.D32_FLOAT
                || worldDepth.getWidth(0) != source.getWidth(0)
                || worldDepth.getHeight(0) != source.getHeight(0)
                || voxelResources == null || voxelSnapshot == null || frameState == null
                || (sourceBatch == null
                    ? sourceFrame == null || !sourceFrame.matches(frameState)
                    : sourceFrame != null || !sourceBatch.matches(frameState))
                || primarySource == null
                || !voxelResources.matches(
                        frameState.lightingGenerationId(), voxelResources.budget(), voxelSnapshot
                )
                || voxelSnapshot.world().generation() != primarySource.lightWorldGeneration()
                || inFlightSlot < 0
                || inFlightSlot >= MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT) {
            return false;
        }

        int sourceWidth = source.getWidth(0);
        int sourceHeight = source.getHeight(0);
        double scale = Math.min(
                1.0,
                Math.min((double) MAX_TARGET_WIDTH / sourceWidth,
                        (double) MAX_TARGET_HEIGHT / sourceHeight)
        );
        int targetWidth = Math.max(1, (int) Math.floor(sourceWidth * scale + 0.5));
        int targetHeight = Math.max(1, (int) Math.floor(sourceHeight * scale + 0.5));
        boolean useProjectedBounds = true;
        GodRayLocalProjectedBounds.Rect lowBounds = sourceBatch == null
                ? this.projectedBounds(
                        frameState, primarySource, targetWidth, targetHeight, 1, useProjectedBounds
                )
                : this.projectedBounds(
                        frameState, sourceBatch, targetWidth, targetHeight, 1, useProjectedBounds
                );
        if (lowBounds.isEmpty()) {
            return false;
        }
        try {
            this.ensureRadianceTarget(targetWidth, targetHeight);
            this.ensureDepthReductionTarget(targetWidth, targetHeight);
            this.ensureEdgeRadianceTarget(targetWidth, targetHeight);
            this.ensureFilteredRadianceTargets(targetWidth, targetHeight);
            if (DEPTH_TILE_REDUCTION_ENABLED) {
                this.encodeDepthReduction(
                        worldDepth, sourceWidth, sourceHeight, targetWidth, targetHeight, lowBounds
                );
            }
            this.writeUniforms(frameState, primarySource, sourceWidth, sourceHeight,
                    targetWidth, targetHeight, inFlightSlot);
            if (sourceBatch != null) this.writeSourceBatch(sourceBatch, frameState, inFlightSlot);
            this.writeVoxelParams(frameState, voxelSnapshot, inFlightSlot);
            if (this.tileCensus != null) {
                this.tileCensus.capture(
                        this.device.commandEncoder,
                        Objects.requireNonNull(this.depthReductionTarget),
                        sourceWidth, sourceHeight, targetWidth, targetHeight, lowBounds,
                        this.inverseProjectionScratch, this.cameraOriginView,
                        (float) frameState.farPlane(),
                        sourceBatch == null ? 1 : sourceBatch.sources().size(),
                        frameState.frameId(), frameState.submitIndex()
                );
            }
            MemorySegment integrate = sourceBatch == null
                    ? this.ensureIntegratePipeline() : this.ensureMultiIntegratePipeline();
            MetalGpuTexture radiance = (MetalGpuTexture) Objects.requireNonNull(this.radianceTarget)
                    .getColorTexture();
            long uniformOffset = (long) inFlightSlot * UNIFORMS_BYTES;

            this.device.commandEncoder.prepareTextureForRead(worldDepth);
            this.device.commandEncoder.endEncoder();
            MTLRenderCommandEncoder integrateEncoder = this.device.commandEncoder.commandBuffer()
                    .makeRenderCommandEncoder(
                            radiance.nativeHandle(), null, null,
                            targetWidth, targetHeight,
                            useProjectedBounds ? 1 : 2, 0.0f, 0.0f, 0.0f, 0.0f,
                            0, 0, 1.0,
                            MetalGpuTimingStage.GOD_RAY_LOCAL.nativeId()
                    );
            try {
                this.device.commandEncoder.waitForExternalRenderEncoder(integrateEncoder);
                if (useProjectedBounds) {
                    integrateEncoder.setScissorRect(
                            lowBounds.x(), lowBounds.y(), lowBounds.width(), lowBounds.height()
                    );
                }
                integrateEncoder.setRenderPipelineState(integrate);
                integrateEncoder.setBuffer(this.uniformsRing.nativeHandle(), uniformOffset, 0,
                        MetalCompiledRenderPipeline.STAGE_FRAGMENT);
                integrateEncoder.setTexture(worldDepth.nativeHandle(), 0,
                        MetalCompiledRenderPipeline.STAGE_FRAGMENT);
                integrateEncoder.setTexture(
                        Objects.requireNonNull(this.depthReductionTarget).nativeHandle(), 1,
                        MetalCompiledRenderPipeline.STAGE_FRAGMENT
                );
                if (!this.bindL5VoxelTraversal(integrateEncoder, inFlightSlot, voxelResources)) {
                    return false;
                }
                if (sourceBatch != null) this.bindSourceBatch(integrateEncoder, inFlightSlot);
                integrateEncoder.drawPrimitives(MTLPrimitiveType.Triangle, 0, 3, 1, 0);
            } finally {
                this.device.commandEncoder.endExternalRenderEncoder(integrateEncoder);
            }

            if (FAR_PASS_ABLATION) {
                this.device.commandEncoder.clearColorTexture(
                        Objects.requireNonNull(this.edgeRadianceTarget), ZERO_CLEAR
                );
                if (!this.farAblationReceiptEmitted) {
                    this.farAblationReceiptEmitted = true;
                    Metallum.LOGGER.info(
                            "METALLUM_LOCAL_GOD_RAYS_FAR_ABLATION active submit={} frame={}",
                            frameState.submitIndex(), frameState.frameId()
                    );
                }
            } else {
                this.encodeEdgeRefinement(
                        worldDepth, voxelResources, inFlightSlot, targetWidth, targetHeight,
                        uniformOffset, lowBounds, useProjectedBounds, sourceBatch != null
                );
            }
            this.encodeRadianceFilter(radiance, targetWidth, targetHeight, lowBounds);
            this.integratedSubmitBySlot[inFlightSlot] = frameState.submitIndex();
            this.integratedFrameBySlot[inFlightSlot] = frameState.frameId();
            this.rayMaskSubmitBySlot[inFlightSlot] = frameState.submitIndex();
            this.rayMaskFrameBySlot[inFlightSlot] = frameState.frameId();
            this.rayMaskSourceWidthBySlot[inFlightSlot] = sourceWidth;
            this.rayMaskSourceHeightBySlot[inFlightSlot] = sourceHeight;
            this.integratedSourceWidthBySlot[inFlightSlot] = sourceWidth;
            this.integratedSourceHeightBySlot[inFlightSlot] = sourceHeight;
            this.integratedProjectedBoundsEnabledBySlot[inFlightSlot] = useProjectedBounds;
            this.integratedBatchBySlot[inFlightSlot] = sourceBatch != null;
            this.integratedBoundsBySlot[inFlightSlot] = lowBounds;
            return true;
        } catch (RuntimeException | LinkageError exception) {
            this.disabledAfterFailure = true;
            if (!this.failureLogged) {
                this.failureLogged = true;
                Metallum.LOGGER.warn(
                        "Local L5 God-Rays prototype failed closed and was disabled for this renderer instance",
                        exception
                );
            }
            this.device.commandEncoder.endEncoder();
            return false;
        }
    }

    /**
     * Composes a conservative local-ray reactive mask after the late scene
     * composite.  The source contribution is current-only; one previous
     * screen-space mask is reprojected by the established previous-minus-current
     * motion vector so removed or moved rays remain reactive for one frame.
     */
    boolean encodeTemporalReactiveMask(
            final MetalGpuTexture motion,
            final MetalGpuTexture reactive,
            final @Nullable MetalGpuTexture worldDepth,
            final @Nullable MetalGpuTexture foregroundDepth,
            final FrameState frameState,
            final int inFlightSlot,
            final boolean currentCompositeSucceeded
    ) {
        if (this.closed || this.disabledAfterFailure || frameState == null
                || inFlightSlot < 0 || inFlightSlot >= MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT
                || motion == null || reactive == null || motion.isClosed() || reactive.isClosed()
                || motion.device() != this.device || reactive.device() != this.device
                || motion.getFormat() != GpuFormat.RG16_FLOAT
                || reactive.getFormat() != GpuFormat.R8_UNORM
                || motion.getWidth(0) != reactive.getWidth(0)
                || motion.getHeight(0) != reactive.getHeight(0)
                || (worldDepth != null && (worldDepth.isClosed() || worldDepth.device() != this.device
                    || worldDepth.getFormat() != GpuFormat.D32_FLOAT
                    || worldDepth.getWidth(0) != frameState.renderExtent().width()
                    || worldDepth.getHeight(0) != frameState.renderExtent().height()))
                || (foregroundDepth != null && (foregroundDepth.isClosed() || foregroundDepth.device() != this.device
                    || foregroundDepth.getFormat() != GpuFormat.D32_FLOAT
                    || foregroundDepth.getWidth(0) != frameState.renderExtent().width()
                    || foregroundDepth.getHeight(0) != frameState.renderExtent().height()))) {
            return false;
        }

        int width = reactive.getWidth(0);
        int height = reactive.getHeight(0);
        if (width <= 0 || height <= 0 || motion.getWidth(0) != width || motion.getHeight(0) != height) {
            return false;
        }
        try {
            boolean hadHistoryBeforeExtentCheck = this.temporalRayHistoryValid;
            boolean extentChanged = this.temporalRayHistoryWidth != 0
                    && (this.temporalRayHistoryWidth != width || this.temporalRayHistoryHeight != height);
            this.ensureTemporalRayHistory(width, height);
            boolean integrationMatches = this.rayMaskSubmitBySlot[inFlightSlot] == frameState.submitIndex()
                    && this.rayMaskFrameBySlot[inFlightSlot] == frameState.frameId()
                    && this.rayMaskSourceWidthBySlot[inFlightSlot] == frameState.renderExtent().width()
                    && this.rayMaskSourceHeightBySlot[inFlightSlot] == frameState.renderExtent().height()
                    && this.filteredRadianceTarget != null && !this.filteredRadianceTarget.isClosed()
                    && this.filteredRadianceTarget.getWidth(0) == this.radianceWidth
                    && this.filteredRadianceTarget.getHeight(0) == this.radianceHeight;
            if (currentCompositeSucceeded && (!integrationMatches || worldDepth == null || foregroundDepth == null
                    || this.filteredEdgeRadianceTarget == null || this.filteredEdgeRadianceTarget.isClosed())) {
                return false;
            }
            boolean currentValid = currentCompositeSucceeded && integrationMatches
                    && worldDepth != null && foregroundDepth != null;
            this.rayMaskSubmitBySlot[inFlightSlot] = Long.MIN_VALUE;
            this.rayMaskFrameBySlot[inFlightSlot] = Long.MIN_VALUE;
            this.rayMaskSourceWidthBySlot[inFlightSlot] = 0;
            this.rayMaskSourceHeightBySlot[inFlightSlot] = 0;

            boolean frameContinuous = this.temporalRayHistoryFrameId + 1L == frameState.frameId();
            boolean historyValid = this.temporalRayHistoryValid
                    && frameContinuous
                    && this.temporalRayHistoryWorldIdentity == frameState.worldIdentity()
                    && this.temporalRayHistoryDimensionIdentity == frameState.dimensionIdentity()
                    && this.temporalRayHistoryRendererGeneration == frameState.rendererGenerationId()
                    && frameState.historyResetReasons().isEmpty();
            boolean forceReactive = (this.temporalRayHistoryValid && !historyValid || hadHistoryBeforeExtentCheck && extentChanged)
                    && frameState.historyResetReasons().isEmpty();
            MetalGpuTexture historyRead = this.temporalRayHistory[this.temporalRayHistoryReadIndex];
            int historyWriteIndex = 1 - this.temporalRayHistoryReadIndex;
            MetalGpuTexture historyWrite = this.temporalRayHistory[historyWriteIndex];
            if (historyRead == null || historyWrite == null) return false;

            MemorySegment pipeline = currentValid
                    ? this.ensureTemporalReactivePipeline()
                    : this.ensureTemporalReactiveHistoryPipeline();
            this.device.commandEncoder.prepareTextureForRead(motion);
            this.device.commandEncoder.prepareTextureForRead(historyRead);
            if (currentValid) {
                this.device.commandEncoder.prepareTextureForRead(this.filteredRadianceTarget);
                this.device.commandEncoder.prepareTextureForRead(this.filteredEdgeRadianceTarget);
            }
            if (currentValid && worldDepth != null) this.device.commandEncoder.prepareTextureForRead(worldDepth);
            if (currentValid && foregroundDepth != null) this.device.commandEncoder.prepareTextureForRead(foregroundDepth);
            this.device.commandEncoder.endEncoder();
            MTLRenderCommandEncoder encoder = this.device.commandEncoder.commandBuffer()
                    .makeRenderCommandEncoder(
                            reactive.nativeHandle(), historyWrite.nativeHandle(), null,
                            width, height, 0, 0.0f, 0.0f, 0.0f, 0.0f,
                            1, 0, 1.0, MetalGpuTimingStage.GOD_RAY_LOCAL.nativeId()
                    );
            try {
                this.device.commandEncoder.waitForExternalRenderEncoder(encoder);
                encoder.setRenderPipelineState(pipeline);
                encoder.setBuffer(this.uniformsRing.nativeHandle(),
                        (long) inFlightSlot * UNIFORMS_BYTES, 0,
                        MetalCompiledRenderPipeline.STAGE_FRAGMENT);
                encoder.setTexture(motion.nativeHandle(), 0, MetalCompiledRenderPipeline.STAGE_FRAGMENT);
                encoder.setTexture(historyRead.nativeHandle(), 1, MetalCompiledRenderPipeline.STAGE_FRAGMENT);
                if (currentValid) {
                    encoder.setTexture(this.filteredRadianceTarget.nativeHandle(), 2,
                            MetalCompiledRenderPipeline.STAGE_FRAGMENT);
                    encoder.setTexture(this.filteredEdgeRadianceTarget.nativeHandle(), 3,
                            MetalCompiledRenderPipeline.STAGE_FRAGMENT);
                    if (worldDepth != null) encoder.setTexture(worldDepth.nativeHandle(), 4,
                            MetalCompiledRenderPipeline.STAGE_FRAGMENT);
                    if (foregroundDepth != null) encoder.setTexture(foregroundDepth.nativeHandle(), 5,
                            MetalCompiledRenderPipeline.STAGE_FRAGMENT);
                }
                this.writeTemporalReactiveParams(
                        inFlightSlot, frameState, historyValid, currentValid, forceReactive
                );
                encoder.setBuffer(this.temporalReactiveParamsRing.nativeHandle(),
                        (long) inFlightSlot * TEMPORAL_REACTIVE_PARAMS_BYTES, 1,
                        MetalCompiledRenderPipeline.STAGE_FRAGMENT);
                encoder.drawPrimitives(MTLPrimitiveType.Triangle, 0, 3, 1, 0);
            } finally {
                this.device.commandEncoder.endExternalRenderEncoder(encoder);
            }
            reactive.markContentsDirty();
            historyWrite.markContentsDirty();
            this.temporalRayHistoryReadIndex = historyWriteIndex;
            this.temporalRayHistoryValid = true;
            this.temporalRayHistoryFrameId = frameState.frameId();
            this.temporalRayHistoryWorldIdentity = frameState.worldIdentity();
            this.temporalRayHistoryDimensionIdentity = frameState.dimensionIdentity();
            this.temporalRayHistoryRendererGeneration = frameState.rendererGenerationId();
            this.temporalRayHistoryRenderWidth = frameState.renderExtent().width();
            this.temporalRayHistoryRenderHeight = frameState.renderExtent().height();
            this.temporalRayHistoryJitterX = frameState.jitterOffset().x();
            this.temporalRayHistoryJitterY = frameState.jitterOffset().y();
            if (VALIDATION_RECEIPT && currentValid && !this.temporalMaskReceiptEmitted) {
                this.temporalMaskReceiptEmitted = true;
                Metallum.LOGGER.info("METALLUM_LOCAL_RAYS_REACTIVE_ENCODED submit={} frame={} history_valid={}",
                        frameState.submitIndex(), frameState.frameId(), historyValid);
            }
            return true;
        } catch (RuntimeException | LinkageError exception) {
            this.temporalRayHistoryValid = false;
            if (!this.failureLogged) {
                this.failureLogged = true;
                Metallum.LOGGER.warn("Local God-Ray temporal reactive mask failed closed", exception);
            }
            this.device.commandEncoder.endEncoder();
            return false;
        }
    }

    boolean compositeLate(
            final MetalGpuTexture source,
            final @Nullable MetalGpuTexture worldDepth,
            final @Nullable MetalGpuTexture foregroundDepth,
            final @Nullable FrameState frameState,
            final int inFlightSlot,
            final GodRayLocalPrototypeSourceSelector.@Nullable SourceFrame sourceFrame
    ) {
        return this.compositeLateInternal(
                source, worldDepth, foregroundDepth, frameState, inFlightSlot, sourceFrame, null
        );
    }

    boolean compositeLateBatch(
            final MetalGpuTexture source,
            final @Nullable MetalGpuTexture worldDepth,
            final @Nullable MetalGpuTexture foregroundDepth,
            final @Nullable FrameState frameState,
            final int inFlightSlot,
            final GodRayLocalPrototypeSourceSelector.@Nullable SourceBatchFrame sourceBatch
    ) {
        return this.compositeLateInternal(
                source, worldDepth, foregroundDepth, frameState, inFlightSlot, null, sourceBatch
        );
    }

    private boolean compositeLateInternal(
            final MetalGpuTexture source,
            final @Nullable MetalGpuTexture worldDepth,
            final @Nullable MetalGpuTexture foregroundDepth,
            final @Nullable FrameState frameState,
            final int inFlightSlot,
            final GodRayLocalPrototypeSourceSelector.@Nullable SourceFrame sourceFrame,
            final GodRayLocalPrototypeSourceSelector.@Nullable SourceBatchFrame sourceBatch
    ) {
        GodRayLocalPrototypeSourceSelector.@Nullable SourceFrame primarySource = sourceBatch != null
                ? sourceBatch.primary() : sourceFrame;
        if (this.closed || this.disabledAfterFailure || source.isClosed()
                || source.getFormat() != GpuFormat.RGBA16_FLOAT
                || worldDepth == null || worldDepth.isClosed()
                || foregroundDepth == null || foregroundDepth.isClosed()
                || source.device() != this.device
                || worldDepth.device() != this.device
                || foregroundDepth.device() != this.device
                || worldDepth.getWidth(0) != source.getWidth(0)
                || worldDepth.getHeight(0) != source.getHeight(0)
                || foregroundDepth.getWidth(0) != source.getWidth(0)
                || foregroundDepth.getHeight(0) != source.getHeight(0)
                || foregroundDepth.getFormat() != GpuFormat.D32_FLOAT
                || worldDepth.getFormat() != GpuFormat.D32_FLOAT
                || frameState == null
                || (sourceBatch == null
                    ? sourceFrame == null || !sourceFrame.matches(frameState)
                    : sourceFrame != null || !sourceBatch.matches(frameState))
                || primarySource == null
                || inFlightSlot < 0 || inFlightSlot >= MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT
                || this.integratedBatchBySlot[inFlightSlot] != (sourceBatch != null)
                || this.integratedSubmitBySlot[inFlightSlot] != frameState.submitIndex()
                || this.integratedFrameBySlot[inFlightSlot] != frameState.frameId()
                || primarySource.submitIndex() != frameState.submitIndex()
                || this.integratedSourceWidthBySlot[inFlightSlot] != source.getWidth(0)
                || this.integratedSourceHeightBySlot[inFlightSlot] != source.getHeight(0)) {
            return false;
        }

        // Consume the one-shot frame marker before encoding so duplicate late hooks cannot add twice.
        this.integratedSubmitBySlot[inFlightSlot] = Long.MIN_VALUE;
        this.integratedFrameBySlot[inFlightSlot] = Long.MIN_VALUE;
        this.integratedBatchBySlot[inFlightSlot] = false;
        this.integratedSourceWidthBySlot[inFlightSlot] = 0;
        this.integratedSourceHeightBySlot[inFlightSlot] = 0;
        boolean useProjectedBounds = this.integratedProjectedBoundsEnabledBySlot[inFlightSlot];
        this.integratedProjectedBoundsEnabledBySlot[inFlightSlot] = false;
        GodRayLocalProjectedBounds.Rect lowBounds = this.integratedBoundsBySlot[inFlightSlot];
        this.integratedBoundsBySlot[inFlightSlot] = null;
        try {
            int sourceWidth = source.getWidth(0);
            int sourceHeight = source.getHeight(0);
            MetalGpuTexture reducedDepth = this.depthReductionTarget;
            MetalGpuTexture radiance = this.filteredRadianceTarget;
            MetalGpuTexture edgeRadiance = this.filteredEdgeRadianceTarget;
            if (this.radianceWidth <= 0 || this.radianceHeight <= 0 || reducedDepth == null
                    || reducedDepth.isClosed() || radiance == null || edgeRadiance == null
                    || radiance.isClosed() || edgeRadiance.isClosed()) {
                return false;
            }
            this.writeUniforms(frameState, primarySource, sourceWidth, sourceHeight,
                    this.radianceWidth, this.radianceHeight, inFlightSlot);
            MemorySegment composite = this.ensureCompositePipeline();
            int compositePadding = Math.max(
                    (int) Math.ceil((double) sourceWidth / this.radianceWidth),
                    (int) Math.ceil((double) sourceHeight / this.radianceHeight)
            ) + 1;
            GodRayLocalProjectedBounds.Rect compositeBounds = sourceBatch == null
                    ? this.projectedBounds(
                            frameState, primarySource, sourceWidth, sourceHeight,
                            compositePadding, useProjectedBounds
                    )
                    : this.projectedBounds(
                            frameState, sourceBatch, sourceWidth, sourceHeight,
                            compositePadding, useProjectedBounds
                    );
            long uniformOffset = (long) inFlightSlot * UNIFORMS_BYTES;

            this.device.commandEncoder.prepareTextureForRead(worldDepth);
            this.device.commandEncoder.prepareTextureForRead(foregroundDepth);
            this.device.commandEncoder.prepareTextureForRead(radiance);
            this.device.commandEncoder.prepareTextureForRead(reducedDepth);
            this.device.commandEncoder.prepareTextureForRead(edgeRadiance);
            this.device.commandEncoder.endEncoder();
            MTLRenderCommandEncoder compositeEncoder = this.device.commandEncoder.commandBuffer()
                    .makeRenderCommandEncoder(
                            source.nativeHandle(), null, null,
                            sourceWidth, sourceHeight,
                            0, 0.0f, 0.0f, 0.0f, 0.0f,
                            0, 0, 1.0,
                            MetalGpuTimingStage.GOD_RAY_LOCAL.nativeId()
                    );
            try {
                this.device.commandEncoder.waitForExternalRenderEncoder(compositeEncoder);
                if (useProjectedBounds) {
                    compositeEncoder.setScissorRect(
                            compositeBounds.x(), compositeBounds.y(),
                            compositeBounds.width(), compositeBounds.height()
                    );
                }
                compositeEncoder.setRenderPipelineState(composite);
                compositeEncoder.setBuffer(this.uniformsRing.nativeHandle(), uniformOffset, 0,
                        MetalCompiledRenderPipeline.STAGE_FRAGMENT);
                compositeEncoder.setTexture(radiance.nativeHandle(), 0,
                        MetalCompiledRenderPipeline.STAGE_FRAGMENT);
                compositeEncoder.setTexture(worldDepth.nativeHandle(), 1,
                        MetalCompiledRenderPipeline.STAGE_FRAGMENT);
                compositeEncoder.setTexture(foregroundDepth.nativeHandle(), 2,
                        MetalCompiledRenderPipeline.STAGE_FRAGMENT);
                compositeEncoder.setTexture(edgeRadiance.nativeHandle(), 3,
                        MetalCompiledRenderPipeline.STAGE_FRAGMENT);
                compositeEncoder.setTexture(reducedDepth.nativeHandle(), 4,
                        MetalCompiledRenderPipeline.STAGE_FRAGMENT);
                compositeEncoder.drawPrimitives(MTLPrimitiveType.Triangle, 0, 3, 1, 0);
            } finally {
                this.device.commandEncoder.endExternalRenderEncoder(compositeEncoder);
            }
            if (VALIDATION_RECEIPT && !this.validationReceiptEmitted) {
                this.validationReceiptEmitted = true;
                Metallum.LOGGER.info(
                        "METALLUM_LOCAL_GOD_RAYS_ENCODED submit={} frame={} sources={} reduced_scissor={} composite_scissor={}",
                        frameState.submitIndex(), frameState.frameId(),
                        sourceBatch == null ? 1 : sourceBatch.sources().size(), lowBounds, compositeBounds
                );
            }
            if (VALIDATION_RECEIPT && !this.temporalProbeReceiptEmitted
                    && com.metallum.client.metalfx.MetalFxUpscaling.activeType()
                    == com.metallum.client.metalfx.MetalFxUpscaling.Type.TEMPORAL) {
                this.temporalProbeReceiptEmitted = true;
                Metallum.LOGGER.info("METALLUM_LOCAL_RAYS_TEMPORAL_PROBE submit={} frame={} sources={}",
                        frameState.submitIndex(), frameState.frameId(),
                        sourceBatch == null ? 1 : sourceBatch.sources().size());
            }
            if (VALIDATION_RECEIPT && !this.fiProbeReceiptEmitted) {
                var status = this.device.frameInterpolationRuntimeStatus();
                if (status.state() == com.metallum.client.renderer.interpolation.FrameInterpolationRuntimeStatus.State.ACTIVE
                        && status.presentedGeneratedCount() > 0) {
                    this.fiProbeReceiptEmitted = true;
                    Metallum.LOGGER.info("METALLUM_LOCAL_RAYS_FI_PROBE submit={} frame={} sources={} generated_presented={}",
                            frameState.submitIndex(), frameState.frameId(),
                            sourceBatch == null ? 1 : sourceBatch.sources().size(), status.presentedGeneratedCount());
                }
            }
            return true;
        } catch (RuntimeException | LinkageError exception) {
            this.disabledAfterFailure = true;
            if (!this.failureLogged) {
                this.failureLogged = true;
                Metallum.LOGGER.warn(
                        "Local L5 God-Rays late composite failed closed and was disabled for this renderer instance",
                        exception
                );
            }
            this.device.commandEncoder.endEncoder();
            return false;
        }
    }

    private void ensureRadianceTarget(final int width, final int height) {
        if (this.radianceTarget != null
                && this.radianceWidth == width && this.radianceHeight == height) {
            return;
        }
        if (this.radianceTarget != null) {
            this.radianceTarget.destroyBuffers();
            this.radianceTarget = null;
        }
        this.radianceTarget = this.device.createTrackedTextureTarget(
                "Metallum local L5 God-Rays prototype",
                width,
                height,
                false,
                GpuFormat.RGBA16_FLOAT
        );
        this.radianceWidth = width;
        this.radianceHeight = height;
    }

    private void ensureEdgeRadianceTarget(final int width, final int height) {
        if (this.edgeRadianceTarget != null
                && !this.edgeRadianceTarget.isClosed()
                && this.edgeRadianceTarget.getWidth(0) == width
                && this.edgeRadianceTarget.getHeight(0) == height) {
            return;
        }
        if (this.edgeRadianceTarget != null) {
            this.edgeRadianceTarget.close();
            this.edgeRadianceTarget = null;
        }
        this.edgeRadianceTarget = new MetalGpuTexture(
                this.device,
                GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING,
                "Metallum local God-Ray far-side refinement",
                GpuFormat.RGBA16_FLOAT,
                width,
                height,
                1,
                1,
                true
        );
    }

    private void encodeEdgeRefinement(
            final MetalGpuTexture worldDepth,
            final VoxelOccupancyGpuResources voxelResources,
            final int inFlightSlot,
            final int targetWidth,
            final int targetHeight,
            final long uniformOffset,
            final GodRayLocalProjectedBounds.Rect lowBounds,
            final boolean useProjectedBounds,
            final boolean multiSource
    ) {
        MetalGpuTexture edgeRadiance = Objects.requireNonNull(this.edgeRadianceTarget);
        MemorySegment edgeIntegrate = multiSource
                ? this.ensureMultiEdgeIntegratePipeline() : this.ensureEdgeIntegratePipeline();
        this.device.commandEncoder.prepareTextureForRead(worldDepth);
        this.device.commandEncoder.endEncoder();
        MTLRenderCommandEncoder edgeEncoder = this.device.commandEncoder.commandBuffer()
                .makeRenderCommandEncoder(
                        edgeRadiance.nativeHandle(), null, null,
                        targetWidth, targetHeight,
                        useProjectedBounds ? 1 : 2, 0.0f, 0.0f, 0.0f, 0.0f,
                        0, 0, 1.0,
                        MetalGpuTimingStage.GOD_RAY_LOCAL.nativeId()
                );
        try {
            this.device.commandEncoder.waitForExternalRenderEncoder(edgeEncoder);
            if (useProjectedBounds) {
                edgeEncoder.setScissorRect(lowBounds.x(), lowBounds.y(), lowBounds.width(), lowBounds.height());
            }
            edgeEncoder.setRenderPipelineState(edgeIntegrate);
            edgeEncoder.setBuffer(this.uniformsRing.nativeHandle(), uniformOffset, 0,
                    MetalCompiledRenderPipeline.STAGE_FRAGMENT);
            edgeEncoder.setTexture(worldDepth.nativeHandle(), 0,
                    MetalCompiledRenderPipeline.STAGE_FRAGMENT);
            edgeEncoder.setTexture(
                    Objects.requireNonNull(this.depthReductionTarget).nativeHandle(), 1,
                    MetalCompiledRenderPipeline.STAGE_FRAGMENT
            );
            if (!this.bindL5VoxelTraversal(edgeEncoder, inFlightSlot, voxelResources)) {
                throw new IllegalStateException("Local God-Ray edge refinement voxel bindings unavailable");
            }
            if (multiSource) this.bindSourceBatch(edgeEncoder, inFlightSlot);
            edgeEncoder.drawPrimitives(MTLPrimitiveType.Triangle, 0, 3, 1, 0);
        } finally {
            this.device.commandEncoder.endExternalRenderEncoder(edgeEncoder);
        }
    }

    private void ensureFilteredRadianceTargets(final int width, final int height) {
        if (this.filteredRadianceTarget != null && this.filteredEdgeRadianceTarget != null
                && this.filteredRadianceTarget.getWidth(0) == width
                && this.filteredRadianceTarget.getHeight(0) == height) {
            return;
        }
        this.closeFilteredRadianceTargets();
        this.filteredRadianceTarget = this.createFilteredRadianceTarget("near", width, height);
        this.filteredEdgeRadianceTarget = this.createFilteredRadianceTarget("far", width, height);
    }

    private MetalGpuTexture createFilteredRadianceTarget(
            final String layer, final int width, final int height
    ) {
        return new MetalGpuTexture(
                this.device,
                GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING,
                "Metallum filtered local God-Ray " + layer + " radiance",
                GpuFormat.RGBA16_FLOAT,
                width, height, 1, 1, true
        );
    }

    private void closeFilteredRadianceTargets() {
        if (this.filteredRadianceTarget != null) {
            this.filteredRadianceTarget.close();
            this.filteredRadianceTarget = null;
        }
        if (this.filteredEdgeRadianceTarget != null) {
            this.filteredEdgeRadianceTarget.close();
            this.filteredEdgeRadianceTarget = null;
        }
    }

    private void encodeRadianceFilter(
            final MetalGpuTexture radiance,
            final int width,
            final int height,
            final GodRayLocalProjectedBounds.Rect bounds
    ) {
        MetalGpuTexture farRadiance = Objects.requireNonNull(this.edgeRadianceTarget);
        MetalGpuTexture reducedDepth = Objects.requireNonNull(this.depthReductionTarget);
        MemorySegment pipeline = this.ensureFilterPipeline();
        this.device.commandEncoder.prepareTextureForRead(radiance);
        this.device.commandEncoder.prepareTextureForRead(farRadiance);
        this.device.commandEncoder.prepareTextureForRead(reducedDepth);
        this.device.commandEncoder.endEncoder();
        MTLRenderCommandEncoder encoder = this.device.commandEncoder.commandBuffer()
                .makeRenderCommandEncoder(
                        Objects.requireNonNull(this.filteredRadianceTarget).nativeHandle(),
                        Objects.requireNonNull(this.filteredEdgeRadianceTarget).nativeHandle(),
                        null, width, height,
                        1, 0.0f, 0.0f, 0.0f, 0.0f,
                        1, 0, 1.0, MetalGpuTimingStage.GOD_RAY_LOCAL.nativeId()
                );
        try {
            this.device.commandEncoder.waitForExternalRenderEncoder(encoder);
            encoder.setScissorRect(bounds.x(), bounds.y(), bounds.width(), bounds.height());
            encoder.setRenderPipelineState(pipeline);
            encoder.setTexture(radiance.nativeHandle(), 0, MetalCompiledRenderPipeline.STAGE_FRAGMENT);
            encoder.setTexture(farRadiance.nativeHandle(), 1, MetalCompiledRenderPipeline.STAGE_FRAGMENT);
            encoder.setTexture(reducedDepth.nativeHandle(), 2, MetalCompiledRenderPipeline.STAGE_FRAGMENT);
            encoder.drawPrimitives(MTLPrimitiveType.Triangle, 0, 3, 1, 0);
        } finally {
            this.device.commandEncoder.endExternalRenderEncoder(encoder);
        }
    }

    private void ensureDepthReductionTarget(final int width, final int height) {
        if (this.depthReductionTarget != null
                && !this.depthReductionTarget.isClosed()
                && this.depthReductionTarget.getWidth(0) == width
                && this.depthReductionTarget.getHeight(0) == height) {
            return;
        }
        if (this.depthReductionTarget != null) {
            this.depthReductionTarget.close();
            this.depthReductionTarget = null;
        }
        this.depthReductionTarget = new MetalGpuTexture(
                this.device,
                GpuTexture.USAGE_TEXTURE_BINDING,
                "Metallum exact local God-Ray depth reduction",
                GpuFormat.RGBA32_UINT,
                width,
                height,
                1,
                1,
                true,
                false,
                true
        );
    }

    private MemorySegment ensureDepthReductionPipeline() {
        if (!MetalNativeBridge.isNullHandle(this.depthReductionPipeline)) {
            return this.depthReductionPipeline;
        }
        this.depthReductionPipeline = MetalNativeBridge.metallum_local_god_ray_depth_reduction_pipeline_create(
                this.device.metalDeviceHandle()
        );
        if (MetalNativeBridge.isNullHandle(this.depthReductionPipeline)) {
            throw new IllegalStateException("Failed to create local God-Ray exact depth reduction pipeline");
        }
        return this.depthReductionPipeline;
    }

    private void encodeDepthReduction(
            final MetalGpuTexture worldDepth,
            final int sourceWidth,
            final int sourceHeight,
            final int targetWidth,
            final int targetHeight,
            final GodRayLocalProjectedBounds.Rect bounds
    ) {
        if (bounds.isEmpty()) {
            return;
        }
        this.device.commandEncoder.prepareTextureForRead(worldDepth);
        this.device.commandEncoder.endEncoder();
        int encoded = MetalNativeBridge.metallum_local_god_ray_depth_reduction_encode(
                this.device.commandEncoder.commandBuffer().handle(),
                this.ensureDepthReductionPipeline(),
                worldDepth.nativeHandle(),
                Objects.requireNonNull(this.depthReductionTarget).nativeHandle(),
                sourceWidth,
                sourceHeight,
                targetWidth,
                targetHeight,
                bounds.x(), bounds.y(), bounds.width(), bounds.height()
        );
        if (encoded != 1) {
            throw new IllegalStateException("Local God-Ray exact depth reduction compute encode failed");
        }
    }

    private MemorySegment ensureIntegratePipeline() {
        if (!MetalNativeBridge.isNullHandle(this.integratePipeline)) {
            return this.integratePipeline;
        }
        MemorySegment vertex = this.device.getOrCompileFunction("", "metallum_hdr_vs");
        MemorySegment fragment = this.device.getOrCompileFunction("", "metallum_god_ray_local_integrate_fs");
        if (MetalNativeBridge.isNullHandle(vertex) || MetalNativeBridge.isNullHandle(fragment)) {
            throw new IllegalStateException("Local L5 God-Rays integrate shader functions are unavailable");
        }
        try (MTLRenderPipelineDescriptor descriptor = new MTLRenderPipelineDescriptor()) {
            descriptor.setCompiledFunctions(vertex, fragment);
            descriptor.setAttachmentFormats(
                    MTLPixelFormat.RGBA16Float,
                    MTLPixelFormat.Invalid,
                    MTLPixelFormat.Invalid,
                    MTLPixelFormat.Invalid
            );
            descriptor.disableBlending(0, MTLColorWriteMask.All.value);
            this.integratePipeline = MetalNativeBridge.metallum_MTLDevice_makeRenderPipelineState(
                    this.device.metalDeviceHandle(), descriptor.handle()
            );
            if (MetalNativeBridge.isNullHandle(this.integratePipeline)) {
                throw new IllegalStateException("Failed to create local L5 God-Rays integrate pipeline");
            }
            return this.integratePipeline;
        }
    }

    private MemorySegment ensureMultiIntegratePipeline() {
        if (!MetalNativeBridge.isNullHandle(this.multiIntegratePipeline)) {
            return this.multiIntegratePipeline;
        }
        MemorySegment vertex = this.device.getOrCompileFunction("", "metallum_hdr_vs");
        MemorySegment fragment = this.device.getOrCompileFunction("", "metallum_god_ray_local_multi_integrate_fs");
        if (MetalNativeBridge.isNullHandle(vertex) || MetalNativeBridge.isNullHandle(fragment)) {
            throw new IllegalStateException("Local multi-source L5 God-Rays shader functions are unavailable");
        }
        try (MTLRenderPipelineDescriptor descriptor = new MTLRenderPipelineDescriptor()) {
            descriptor.setCompiledFunctions(vertex, fragment);
            descriptor.setAttachmentFormats(
                    MTLPixelFormat.RGBA16Float,
                    MTLPixelFormat.Invalid,
                    MTLPixelFormat.Invalid,
                    MTLPixelFormat.Invalid
            );
            descriptor.disableBlending(0, MTLColorWriteMask.All.value);
            this.multiIntegratePipeline = MetalNativeBridge.metallum_MTLDevice_makeRenderPipelineState(
                    this.device.metalDeviceHandle(), descriptor.handle()
            );
            if (MetalNativeBridge.isNullHandle(this.multiIntegratePipeline)) {
                throw new IllegalStateException("Failed to create local multi-source L5 God-Rays pipeline");
            }
            return this.multiIntegratePipeline;
        }
    }

    private MemorySegment ensureEdgeIntegratePipeline() {
        if (!MetalNativeBridge.isNullHandle(this.edgeIntegratePipeline)) {
            return this.edgeIntegratePipeline;
        }
        MemorySegment vertex = this.device.getOrCompileFunction("", "metallum_hdr_vs");
        MemorySegment fragment = this.device.getOrCompileFunction("", "metallum_god_ray_local_edge_integrate_fs");
        if (MetalNativeBridge.isNullHandle(vertex) || MetalNativeBridge.isNullHandle(fragment)) {
            throw new IllegalStateException("Local God-Ray edge refinement shader functions are unavailable");
        }
        try (MTLRenderPipelineDescriptor descriptor = new MTLRenderPipelineDescriptor()) {
            descriptor.setCompiledFunctions(vertex, fragment);
            descriptor.setAttachmentFormats(
                    MTLPixelFormat.RGBA16Float,
                    MTLPixelFormat.Invalid,
                    MTLPixelFormat.Invalid,
                    MTLPixelFormat.Invalid
            );
            descriptor.disableBlending(0, MTLColorWriteMask.All.value);
            this.edgeIntegratePipeline = MetalNativeBridge.metallum_MTLDevice_makeRenderPipelineState(
                    this.device.metalDeviceHandle(), descriptor.handle()
            );
            if (MetalNativeBridge.isNullHandle(this.edgeIntegratePipeline)) {
                throw new IllegalStateException("Failed to create local God-Ray edge refinement pipeline");
            }
            return this.edgeIntegratePipeline;
        }
    }

    private MemorySegment ensureMultiEdgeIntegratePipeline() {
        if (!MetalNativeBridge.isNullHandle(this.multiEdgeIntegratePipeline)) {
            return this.multiEdgeIntegratePipeline;
        }
        MemorySegment vertex = this.device.getOrCompileFunction("", "metallum_hdr_vs");
        MemorySegment fragment = this.device.getOrCompileFunction(
                "", "metallum_god_ray_local_multi_edge_integrate_fs"
        );
        if (MetalNativeBridge.isNullHandle(vertex) || MetalNativeBridge.isNullHandle(fragment)) {
            throw new IllegalStateException("Local multi-source God-Ray edge shader functions are unavailable");
        }
        try (MTLRenderPipelineDescriptor descriptor = new MTLRenderPipelineDescriptor()) {
            descriptor.setCompiledFunctions(vertex, fragment);
            descriptor.setAttachmentFormats(
                    MTLPixelFormat.RGBA16Float,
                    MTLPixelFormat.Invalid,
                    MTLPixelFormat.Invalid,
                    MTLPixelFormat.Invalid
            );
            descriptor.disableBlending(0, MTLColorWriteMask.All.value);
            this.multiEdgeIntegratePipeline = MetalNativeBridge.metallum_MTLDevice_makeRenderPipelineState(
                    this.device.metalDeviceHandle(), descriptor.handle()
            );
            if (MetalNativeBridge.isNullHandle(this.multiEdgeIntegratePipeline)) {
                throw new IllegalStateException("Failed to create local multi-source edge pipeline");
            }
            return this.multiEdgeIntegratePipeline;
        }
    }

    private MetalGpuBuffer ensureSourceBatchParamsRing() {
        MetalGpuBuffer ring = this.sourceBatchParamsRing;
        if (ring == null || ring.isClosed()) {
            throw new IllegalStateException(
                    "Local God-Ray batch buffer was not initialized for this renderer instance"
            );
        }
        return ring;
    }

    private MemorySegment ensureFilterPipeline() {
        if (!MetalNativeBridge.isNullHandle(this.filterPipeline)) {
            return this.filterPipeline;
        }
        MemorySegment vertex = this.device.getOrCompileFunction("", "metallum_hdr_vs");
        MemorySegment fragment = this.device.getOrCompileFunction("", "metallum_god_ray_local_filter_fs");
        if (MetalNativeBridge.isNullHandle(vertex) || MetalNativeBridge.isNullHandle(fragment)) {
            throw new IllegalStateException("Local God-Ray filter shader functions are unavailable");
        }
        try (MTLRenderPipelineDescriptor descriptor = new MTLRenderPipelineDescriptor()) {
            descriptor.setCompiledFunctions(vertex, fragment);
            descriptor.setAttachmentFormats(
                    MTLPixelFormat.RGBA16Float,
                    MTLPixelFormat.RGBA16Float,
                    MTLPixelFormat.Invalid,
                    MTLPixelFormat.Invalid
            );
            descriptor.disableBlending(0, MTLColorWriteMask.All.value);
            descriptor.disableBlending(1, MTLColorWriteMask.All.value);
            this.filterPipeline = MetalNativeBridge.metallum_MTLDevice_makeRenderPipelineState(
                    this.device.metalDeviceHandle(), descriptor.handle()
            );
            if (MetalNativeBridge.isNullHandle(this.filterPipeline)) {
                throw new IllegalStateException("Failed to create local God-Ray filter pipeline");
            }
            return this.filterPipeline;
        }
    }

    private MemorySegment ensureCompositePipeline() {
        if (!MetalNativeBridge.isNullHandle(this.compositePipeline)) {
            return this.compositePipeline;
        }
        MemorySegment vertex = this.device.getOrCompileFunction("", "metallum_hdr_vs");
        MemorySegment fragment = this.device.getOrCompileFunction("", "metallum_god_ray_local_composite_fs");
        if (MetalNativeBridge.isNullHandle(vertex) || MetalNativeBridge.isNullHandle(fragment)) {
            throw new IllegalStateException("Local God-Rays composite shader functions are unavailable");
        }
        try (MTLRenderPipelineDescriptor descriptor = new MTLRenderPipelineDescriptor()) {
            descriptor.setCompiledFunctions(vertex, fragment);
            descriptor.setAttachmentFormats(
                    MTLPixelFormat.RGBA16Float,
                    MTLPixelFormat.Invalid,
                    MTLPixelFormat.Invalid,
                    MTLPixelFormat.Invalid
            );
            descriptor.setBlendState(
                    0,
                    MTLBlendFactor.One,
                    MTLBlendFactor.One,
                    MTLBlendOperation.Add,
                    MTLBlendFactor.One,
                    MTLBlendFactor.One,
                    MTLBlendOperation.Add,
                    MTLColorWriteMask.All.value
            );
            this.compositePipeline = MetalNativeBridge.metallum_MTLDevice_makeRenderPipelineState(
                    this.device.metalDeviceHandle(), descriptor.handle()
            );
            if (MetalNativeBridge.isNullHandle(this.compositePipeline)) {
                throw new IllegalStateException("Failed to create local God-Rays composite pipeline");
            }
            return this.compositePipeline;
        }
    }

    private MemorySegment ensureTemporalReactivePipeline() {
        if (!MetalNativeBridge.isNullHandle(this.temporalReactivePipeline)) {
            return this.temporalReactivePipeline;
        }
        MemorySegment vertex = this.device.getOrCompileFunction("", "metallum_hdr_vs");
        MemorySegment fragment = this.device.getOrCompileFunction(
                "", "metallum_god_ray_local_temporal_reactive_current_fs"
        );
        if (MetalNativeBridge.isNullHandle(vertex) || MetalNativeBridge.isNullHandle(fragment)) {
            throw new IllegalStateException("Local God-Ray temporal reactive shader functions are unavailable");
        }
        try (MTLRenderPipelineDescriptor descriptor = new MTLRenderPipelineDescriptor()) {
            descriptor.setCompiledFunctions(vertex, fragment);
            descriptor.setAttachmentFormats(
                    MTLPixelFormat.R8Unorm,
                    MTLPixelFormat.R8Unorm,
                    MTLPixelFormat.Invalid,
                    MTLPixelFormat.Invalid
            );
            descriptor.setBlendState(
                    0,
                    MTLBlendFactor.One,
                    MTLBlendFactor.One,
                    MTLBlendOperation.Max,
                    MTLBlendFactor.One,
                    MTLBlendFactor.One,
                    MTLBlendOperation.Max,
                    MTLColorWriteMask.All.value
            );
            descriptor.disableBlending(1, MTLColorWriteMask.All.value);
            this.temporalReactivePipeline = MetalNativeBridge.metallum_MTLDevice_makeRenderPipelineState(
                    this.device.metalDeviceHandle(), descriptor.handle()
            );
            if (MetalNativeBridge.isNullHandle(this.temporalReactivePipeline)) {
                throw new IllegalStateException("Failed to create local God-Ray temporal reactive pipeline");
            }
            return this.temporalReactivePipeline;
        }
    }

    private MemorySegment ensureTemporalReactiveHistoryPipeline() {
        if (!MetalNativeBridge.isNullHandle(this.temporalReactiveHistoryPipeline)) {
            return this.temporalReactiveHistoryPipeline;
        }
        MemorySegment vertex = this.device.getOrCompileFunction("", "metallum_hdr_vs");
        MemorySegment fragment = this.device.getOrCompileFunction(
                "", "metallum_god_ray_local_temporal_reactive_history_fs"
        );
        if (MetalNativeBridge.isNullHandle(vertex) || MetalNativeBridge.isNullHandle(fragment)) {
            throw new IllegalStateException("Local God-Ray temporal history shader functions are unavailable");
        }
        try (MTLRenderPipelineDescriptor descriptor = new MTLRenderPipelineDescriptor()) {
            descriptor.setCompiledFunctions(vertex, fragment);
            descriptor.setAttachmentFormats(
                    MTLPixelFormat.R8Unorm,
                    MTLPixelFormat.R8Unorm,
                    MTLPixelFormat.Invalid,
                    MTLPixelFormat.Invalid
            );
            descriptor.setBlendState(
                    0,
                    MTLBlendFactor.One,
                    MTLBlendFactor.One,
                    MTLBlendOperation.Max,
                    MTLBlendFactor.One,
                    MTLBlendFactor.One,
                    MTLBlendOperation.Max,
                    MTLColorWriteMask.All.value
            );
            descriptor.disableBlending(1, MTLColorWriteMask.All.value);
            this.temporalReactiveHistoryPipeline = MetalNativeBridge.metallum_MTLDevice_makeRenderPipelineState(
                    this.device.metalDeviceHandle(), descriptor.handle()
            );
            if (MetalNativeBridge.isNullHandle(this.temporalReactiveHistoryPipeline)) {
                throw new IllegalStateException("Failed to create local God-Ray temporal history pipeline");
            }
            return this.temporalReactiveHistoryPipeline;
        }
    }

    private void ensureTemporalRayHistory(final int width, final int height) {
        if (this.temporalRayHistoryWidth == width && this.temporalRayHistoryHeight == height
                && this.temporalRayHistory[0] != null && this.temporalRayHistory[1] != null
                && !this.temporalRayHistory[0].isClosed() && !this.temporalRayHistory[1].isClosed()) {
            return;
        }
        this.closeTemporalRayHistory();
        int usage = GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING;
        this.temporalRayHistory[0] = new MetalGpuTexture(
                this.device, usage, "Metallum local God-Ray temporal history 0",
                GpuFormat.R8_UNORM, width, height, 1, 1, true
        );
        try {
            this.temporalRayHistory[1] = new MetalGpuTexture(
                    this.device, usage, "Metallum local God-Ray temporal history 1",
                    GpuFormat.R8_UNORM, width, height, 1, 1, true
            );
        } catch (RuntimeException exception) {
            this.temporalRayHistory[0].close();
            this.temporalRayHistory[0] = null;
            throw exception;
        }
        this.temporalRayHistoryWidth = width;
        this.temporalRayHistoryHeight = height;
        this.temporalRayHistoryReadIndex = 0;
        this.temporalRayHistoryValid = false;
        this.temporalRayHistoryFrameId = Long.MIN_VALUE;
        this.temporalRayHistoryRenderWidth = 0;
        this.temporalRayHistoryRenderHeight = 0;
    }

    private void closeTemporalRayHistory() {
        for (int index = 0; index < this.temporalRayHistory.length; index++) {
            if (this.temporalRayHistory[index] != null) {
                this.temporalRayHistory[index].close();
                this.temporalRayHistory[index] = null;
            }
        }
        this.temporalRayHistoryWidth = 0;
        this.temporalRayHistoryHeight = 0;
        this.temporalRayHistoryValid = false;
        this.temporalRayHistoryFrameId = Long.MIN_VALUE;
        this.temporalRayHistoryRenderWidth = 0;
        this.temporalRayHistoryRenderHeight = 0;
        this.temporalRayHistoryJitterX = 0.0;
        this.temporalRayHistoryJitterY = 0.0;
    }

    private void writeTemporalReactiveParams(
            final int inFlightSlot,
            final FrameState frameState,
            final boolean historyValid,
            final boolean currentValid,
            final boolean forceReactive
    ) {
        int offset = inFlightSlot * TEMPORAL_REACTIVE_PARAMS_BYTES;
        ByteBuffer packet = this.temporalReactiveParamsRing.sliceStorage(offset, TEMPORAL_REACTIVE_PARAMS_BYTES);
        packet.putInt(frameState.renderExtent().width())
                .putInt(frameState.renderExtent().height())
                .putInt(this.temporalRayHistoryRenderWidth)
                .putInt(this.temporalRayHistoryRenderHeight)
                .putInt(this.temporalRayHistoryWidth)
                .putInt(this.temporalRayHistoryHeight)
                .putInt(historyValid ? 1 : 0)
                .putInt((currentValid ? 1 : 0) | (forceReactive ? 2 : 0))
                .putFloat((float) frameState.jitterOffset().x())
                .putFloat((float) frameState.jitterOffset().y())
                .putFloat((float) this.temporalRayHistoryJitterX)
                .putFloat((float) this.temporalRayHistoryJitterY);
    }

    private void writeUniforms(
            final FrameState frameState,
            final GodRayLocalPrototypeSourceSelector.SourceFrame source,
            final int sourceWidth,
            final int sourceHeight,
            final int targetWidth,
            final int targetHeight,
            final int inFlightSlot
    ) {
        copyElements(frameState.currentTransforms().unjitteredProjection(), this.projectionElements);
        copyElements(frameState.currentTransforms().projection(), this.depthProjectionScratch);
        copyElements(frameState.currentTransforms().view(), this.viewElements);
        this.projectionScratch.set(this.projectionElements);
        this.inverseProjectionScratch.set(this.depthProjectionScratch).invert();
        this.inversePostProjectionScratch.set(this.projectionScratch).invert()
                .mul(this.depthProjectionScratch).invert();
        this.viewToWorldScratch.set(this.viewElements).invert();
        if (!this.inverseProjectionScratch.isFinite() || !this.inversePostProjectionScratch.isFinite()
                || !this.viewToWorldScratch.isFinite()) {
            throw new IllegalStateException("Local God-Rays frame matrices are not finite");
        }
        this.inversePostProjectionScratch.transform(this.cameraOriginViewH.set(0, 0, 0, 1));
        if (!finite(this.cameraOriginViewH.x, this.cameraOriginViewH.y,
                this.cameraOriginViewH.z, this.cameraOriginViewH.w)
                || Math.abs(this.cameraOriginViewH.w) < 1.0e-7f) {
            throw new IllegalStateException("Local God-Rays camera origin is not finite");
        }
        this.cameraOriginView.set(
                this.cameraOriginViewH.x / this.cameraOriginViewH.w,
                this.cameraOriginViewH.y / this.cameraOriginViewH.w,
                this.cameraOriginViewH.z / this.cameraOriginViewH.w
        );
        this.viewToWorldScratch.transformDirection(this.cameraOriginWorld.set(this.cameraOriginView));
        if (!finite(this.cameraOriginWorld.x, this.cameraOriginWorld.y, this.cameraOriginWorld.z)) {
            throw new IllegalStateException("Local God-Rays camera transform is not finite");
        }

        FrameState.CameraPosition camera = frameState.currentCameraPosition();
        double cameraBlockX = Math.floor(camera.x());
        double cameraBlockY = Math.floor(camera.y());
        double cameraBlockZ = Math.floor(camera.z());
        float sourceX = relativeFloat(source.x() - cameraBlockX, "local source x");
        float sourceY = relativeFloat(source.y() - cameraBlockY, "local source y");
        float sourceZ = relativeFloat(source.z() - cameraBlockZ, "local source z");
        long uniformOffset = (long) inFlightSlot * UNIFORMS_BYTES;
        ByteBuffer packet = this.uniformsRing.sliceStorage(uniformOffset, UNIFORMS_BYTES)
                .order(ByteOrder.nativeOrder());
        packet.clear();
        putMatrix(packet, this.inverseProjectionScratch);
        putMatrix(packet, this.viewToWorldScratch);
        packet.putFloat(this.cameraOriginView.x).putFloat(this.cameraOriginView.y)
                .putFloat(this.cameraOriginView.z).putFloat(0.0f);
        packet.putFloat(sourceX).putFloat(sourceY).putFloat(sourceZ)
                .putFloat(source.radius());
        packet.putFloat(source.red()).putFloat(source.green()).putFloat(source.blue())
                .putFloat(source.intensity());
        packet.putInt(sourceWidth).putInt(sourceHeight).putInt(targetWidth).putInt(targetHeight);
        packet.putFloat((float) frameState.nearPlane()).putFloat((float) frameState.farPlane())
                .putFloat(MAX_TRACE_DISTANCE).putFloat((float) VIEW_SAMPLE_COUNT);
        packet.putFloat(EXTINCTION_COEFFICIENT).putFloat(SCATTERING_ALBEDO)
                .putFloat(ANISOTROPY_G).putFloat(effectiveRadianceScale());
        packet.putInt((int) source.frameId()).putInt((int) (source.frameId() >>> 32))
                .putInt((int) source.lightingGenerationId())
                .putInt((int) (source.lightingGenerationId() >>> 32));
        packet.putInt((int) source.lightWorldGeneration())
                .putInt((int) (source.lightWorldGeneration() >>> 32))
                .putInt(MAX_DDA_STEPS).putInt(source.source().emitsFromCenterBlock() ? 1 : 0);
        if (packet.position() != UNIFORMS_BYTES) {
            throw new IllegalStateException("Local God-Rays uniform packet size mismatch");
        }
    }

    private void writeSourceBatch(
            final GodRayLocalPrototypeSourceSelector.SourceBatchFrame sourceBatch,
            final FrameState frame,
            final int inFlightSlot
    ) {
        if (!sourceBatch.matches(frame) || sourceBatch.sources().size() > GodRayLocalPrototypeBatchAbi.MAX_SOURCES
                || inFlightSlot < 0 || inFlightSlot >= MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT) {
            throw new IllegalArgumentException("Local God-Ray source batch does not match the frame");
        }
        MetalGpuBuffer ring = this.ensureSourceBatchParamsRing();
        long offset = (long) inFlightSlot * SOURCE_BATCH_STRIDE_BYTES;
        ByteBuffer packet = ring.sliceStorage(offset, SOURCE_BATCH_STRIDE_BYTES).order(ByteOrder.nativeOrder());
        FrameState.CameraPosition camera = frame.currentCameraPosition();
        GodRayLocalPrototypeBatchAbi.write(
                packet, sourceBatch, Math.floor(camera.x()),
                Math.floor(camera.y()), Math.floor(camera.z())
        );
    }

    private void bindSourceBatch(final MTLRenderCommandEncoder encoder, final int inFlightSlot) {
        MetalGpuBuffer ring = this.sourceBatchParamsRing;
        if (ring == null || ring.isClosed()) {
            throw new IllegalStateException("Local God-Ray source batch buffer is unavailable");
        }
        encoder.setBuffer(
                ring.nativeHandle(), (long) inFlightSlot * SOURCE_BATCH_STRIDE_BYTES,
                SOURCE_BATCH_BUFFER_SLOT, MetalCompiledRenderPipeline.STAGE_FRAGMENT
        );
    }

    private void writeVoxelParams(
            final FrameState frame,
            final VoxelClipmapSnapshot snapshot,
            final int inFlightSlot
    ) {
        if (snapshot.levels().isEmpty() || snapshot.levels().size() > 3
                || snapshot.world().generation() <= 0L
                || frame.lightingGenerationId() <= 0L) {
            throw new IllegalArgumentException("Local God-Ray L5 frame contract is invalid");
        }
        FrameState.CameraPosition camera = frame.currentCameraPosition();
        int cameraBlockX = checkedBlock(camera.x());
        int cameraBlockY = checkedBlock(camera.y());
        int cameraBlockZ = checkedBlock(camera.z());
        ByteBuffer packet = this.voxelParamsRing.sliceStorage(
                        (long) inFlightSlot * VOXEL_PARAMS_BYTES, VOXEL_PARAMS_BYTES
                ).order(ByteOrder.nativeOrder());
        packet.clear();
        putMatrix(packet, 0, frame.currentTransforms().unjitteredCamera());
        putInt4(packet, 64, cameraBlockX, cameraBlockY, cameraBlockZ, 0);
        putFloat4(packet, 80,
                checkedFraction(camera.x() - cameraBlockX),
                checkedFraction(camera.y() - cameraBlockY),
                checkedFraction(camera.z() - cameraBlockZ),
                MINIMUM_TRANSMITTANCE);
        putInt4(packet, 96, 5, snapshot.levels().size(), MAX_VOXEL_DDA_STEPS, 0);
        putInt4(packet, 112, 0, 0, (int) frame.frameId(), (int) (frame.frameId() >>> 32));
        for (int index = 0; index < snapshot.levels().size(); index++) {
            VoxelClipmapSnapshot.Level level = snapshot.levels().get(index);
            int brickBlockEdge = LOGICAL_BRICK_EDGE / level.subdivision();
            int levelOffset = 128 + index * 32;
            putInt4(packet, levelOffset,
                    Math.toIntExact(Math.multiplyExact(level.originBrickX(), (long) brickBlockEdge)),
                    Math.toIntExact(Math.multiplyExact(level.originBrickY(), (long) brickBlockEdge)),
                    Math.toIntExact(Math.multiplyExact(level.originBrickZ(), (long) brickBlockEdge)),
                    level.logicalEdge() / level.subdivision());
            putInt4(packet, levelOffset + 16,
                    level.subdivision(), level.logicalEdge(), level.brickDimension(), brickBlockEdge);
        }
        putLongParts(packet, 224, frame.lightingGenerationId());
        putLongParts(packet, 232, snapshot.clipmapGeneration());
        putLongParts(packet, 240, snapshot.world().generation());
        packet.putInt(248, 1);
    }

    private boolean bindL5VoxelTraversal(
            final MTLRenderCommandEncoder encoder,
            final int inFlightSlot,
            final VoxelOccupancyGpuResources resources
    ) {
        if (resources.levels().isEmpty() || resources.levels().size() > 3
                || inFlightSlot < 0 || inFlightSlot >= MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT) {
            return false;
        }
        encoder.setBuffer(
                this.voxelParamsRing.nativeHandle(), (long) inFlightSlot * VOXEL_PARAMS_BYTES,
                PARAMS_BUFFER_SLOT, MetalCompiledRenderPipeline.STAGE_FRAGMENT
        );
        for (int index = 0; index < 3; index++) {
            VoxelOccupancyGpuResources.FragmentLevelBindings level = resources.fragmentLevelBindings(
                    Math.min(index, resources.levels().size() - 1)
            );
            encoder.setBuffer(level.occupancy(), 0L, OCCUPANCY_BUFFER_SLOT_0 + index,
                    MetalCompiledRenderPipeline.STAGE_FRAGMENT);
            encoder.setBuffer(level.optical(), 0L, OPTICAL_BUFFER_SLOT_0 + index,
                    MetalCompiledRenderPipeline.STAGE_FRAGMENT);
            encoder.setBuffer(level.metadata(), 0L, METADATA_BUFFER_SLOT_0 + index,
                    MetalCompiledRenderPipeline.STAGE_FRAGMENT);
        }
        return true;
    }

    static float effectiveRadianceScale() {
        return effectiveRadianceScale(VisualStyleRuntime.activeResolvedProfile().localGodRayStrength());
    }

    static float effectiveRadianceScale(final float styleStrength) {
        float safeStrength = Float.isFinite(styleStrength)
                ? Math.clamp(styleStrength, 0.0f, VisualStyleProfile.MAX_LOCAL_GOD_RAY_STRENGTH)
                : VisualStyleProfile.DEFAULT_LOCAL_GOD_RAY_STRENGTH;
        return RADIANCE_SCALE * safeStrength;
    }

    private static int checkedBlock(final double world) {
        double floored = Math.floor(world);
        if (!Double.isFinite(world) || floored < -500_000_000.0 || floored > 500_000_000.0) {
            throw new IllegalArgumentException("Local God-Ray camera block is outside the L5 domain");
        }
        return (int) floored;
    }

    private static float checkedFraction(final double value) {
        if (!Double.isFinite(value) || value < 0.0 || value >= 1.0) {
            throw new IllegalArgumentException("Local God-Ray camera fraction is outside [0, 1)");
        }
        return Math.min((float) value, Math.nextDown(1.0f));
    }

    private static void putMatrix(
            final ByteBuffer packet,
            final int offset,
            final com.metallum.client.renderer.temporal.Matrix4 matrix
    ) {
        for (int index = 0; index < 16; index++) {
            packet.putFloat(offset + index * Float.BYTES, (float) matrix.element(index));
        }
    }

    private static void putInt4(
            final ByteBuffer packet, final int offset,
            final int x, final int y, final int z, final int w
    ) {
        packet.putInt(offset, x).putInt(offset + 4, y).putInt(offset + 8, z).putInt(offset + 12, w);
    }

    private static void putFloat4(
            final ByteBuffer packet, final int offset,
            final float x, final float y, final float z, final float w
    ) {
        packet.putFloat(offset, x).putFloat(offset + 4, y).putFloat(offset + 8, z).putFloat(offset + 12, w);
    }

    private static void putLongParts(final ByteBuffer packet, final int offset, final long value) {
        packet.putInt(offset, (int) value).putInt(offset + 4, (int) (value >>> 32));
    }

    private GodRayLocalProjectedBounds.Rect projectedBounds(
            final FrameState frameState,
            final GodRayLocalPrototypeSourceSelector.SourceFrame source,
            final int width,
            final int height,
            final int padding,
            final boolean useProjectedBounds
    ) {
        if (!useProjectedBounds) {
            return GodRayLocalProjectedBounds.Rect.full(width, height);
        }
        copyElements(frameState.currentTransforms().projection(), this.boundsProjectionScratch);
        copyElements(frameState.currentTransforms().view(), this.boundsViewScratch);
        FrameState.CameraPosition camera = frameState.currentCameraPosition();
        this.boundsCenterView.set(
                (float) (source.x() - camera.x()),
                (float) (source.y() - camera.y()),
                (float) (source.z() - camera.z())
        );
        this.boundsViewScratch.transformDirection(this.boundsCenterView);
        return GodRayLocalProjectedBounds.projectSphere(
                this.boundsProjectionScratch,
                this.boundsCenterView.x, this.boundsCenterView.y, this.boundsCenterView.z,
                source.radius(), frameState.nearPlane(), width, height, padding
        );
    }

    private GodRayLocalProjectedBounds.Rect projectedBounds(
            final FrameState frameState,
            final GodRayLocalPrototypeSourceSelector.SourceRecord source,
            final int width,
            final int height,
            final int padding,
            final boolean useProjectedBounds
    ) {
        if (!useProjectedBounds) {
            return GodRayLocalProjectedBounds.Rect.full(width, height);
        }
        copyElements(frameState.currentTransforms().projection(), this.boundsProjectionScratch);
        copyElements(frameState.currentTransforms().view(), this.boundsViewScratch);
        FrameState.CameraPosition camera = frameState.currentCameraPosition();
        this.boundsCenterView.set(
                (float) (source.x() - camera.x()),
                (float) (source.y() - camera.y()),
                (float) (source.z() - camera.z())
        );
        this.boundsViewScratch.transformDirection(this.boundsCenterView);
        return GodRayLocalProjectedBounds.projectSphere(
                this.boundsProjectionScratch,
                this.boundsCenterView.x, this.boundsCenterView.y, this.boundsCenterView.z,
                source.radius(), frameState.nearPlane(), width, height, padding
        );
    }

    private GodRayLocalProjectedBounds.Rect projectedBounds(
            final FrameState frameState,
            final GodRayLocalPrototypeSourceSelector.SourceBatchFrame sourceBatch,
            final int width,
            final int height,
            final int padding,
            final boolean useProjectedBounds
    ) {
        GodRayLocalProjectedBounds.Rect union = new GodRayLocalProjectedBounds.Rect(0, 0, 0, 0);
        for (GodRayLocalPrototypeSourceSelector.SourceRecord source : sourceBatch.sources()) {
            union = union.union(this.projectedBounds(
                    frameState, source, width, height, padding, useProjectedBounds
            ));
        }
        return union;
    }




    private static void copyElements(
            final com.metallum.client.renderer.temporal.Matrix4 matrix,
            final float[] destination
    ) {
        for (int index = 0; index < 16; index++) {
            destination[index] = (float) matrix.element(index);
        }
    }

    private static void copyElements(
            final com.metallum.client.renderer.temporal.Matrix4 matrix,
            final Matrix4f destination
    ) {
        float[] values = new float[16];
        copyElements(matrix, values);
        destination.set(values);
    }

    private static boolean finite(final float x, final float y, final float z, final float w) {
        return Float.isFinite(x) && Float.isFinite(y) && Float.isFinite(z) && Float.isFinite(w);
    }

    private static boolean finite(final float x, final float y, final float z) {
        return Float.isFinite(x) && Float.isFinite(y) && Float.isFinite(z);
    }

    private static float relativeFloat(final double value, final String label) {
        if (!Double.isFinite(value) || value < -Float.MAX_VALUE || value > Float.MAX_VALUE) {
            throw new IllegalArgumentException(label + " is not float-representable");
        }
        return (float) value;
    }

    private static void putMatrix(final ByteBuffer packet, final Matrix4f matrix) {
        for (int column = 0; column < 4; column++) {
            for (int row = 0; row < 4; row++) {
                packet.putFloat(matrix.get(column, row));
            }
        }
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }
        this.closed = true;
        if (this.tileCensus != null) {
            this.tileCensus.close();
        }
        this.uniformsRing.close();
        this.voxelParamsRing.close();
        this.temporalReactiveParamsRing.close();
        if (this.sourceBatchParamsRing != null) {
            this.sourceBatchParamsRing.close();
            this.sourceBatchParamsRing = null;
        }
        if (!MetalNativeBridge.isNullHandle(this.integratePipeline)) {
            MetalNativeBridge.metallum_release_object(this.integratePipeline);
            this.integratePipeline = MemorySegment.NULL;
        }
        if (!MetalNativeBridge.isNullHandle(this.edgeIntegratePipeline)) {
            MetalNativeBridge.metallum_release_object(this.edgeIntegratePipeline);
            this.edgeIntegratePipeline = MemorySegment.NULL;
        }
        if (!MetalNativeBridge.isNullHandle(this.filterPipeline)) {
            this.device.queueResourceRelease(this.filterPipeline);
            this.filterPipeline = MemorySegment.NULL;
        }
        if (!MetalNativeBridge.isNullHandle(this.compositePipeline)) {
            MetalNativeBridge.metallum_release_object(this.compositePipeline);
            this.compositePipeline = MemorySegment.NULL;
        }
        if (!MetalNativeBridge.isNullHandle(this.temporalReactivePipeline)) {
            this.device.queueResourceRelease(this.temporalReactivePipeline);
            this.temporalReactivePipeline = MemorySegment.NULL;
        }
        if (!MetalNativeBridge.isNullHandle(this.temporalReactiveHistoryPipeline)) {
            this.device.queueResourceRelease(this.temporalReactiveHistoryPipeline);
            this.temporalReactiveHistoryPipeline = MemorySegment.NULL;
        }
        if (!MetalNativeBridge.isNullHandle(this.multiIntegratePipeline)) {
            MetalNativeBridge.metallum_release_object(this.multiIntegratePipeline);
            this.multiIntegratePipeline = MemorySegment.NULL;
        }
        if (!MetalNativeBridge.isNullHandle(this.multiEdgeIntegratePipeline)) {
            MetalNativeBridge.metallum_release_object(this.multiEdgeIntegratePipeline);
            this.multiEdgeIntegratePipeline = MemorySegment.NULL;
        }
        if (!MetalNativeBridge.isNullHandle(this.depthReductionPipeline)) {
            this.device.queueResourceRelease(this.depthReductionPipeline);
            this.depthReductionPipeline = MemorySegment.NULL;
        }
        if (this.depthReductionTarget != null) {
            this.depthReductionTarget.close();
            this.depthReductionTarget = null;
        }
        if (this.edgeRadianceTarget != null) {
            this.edgeRadianceTarget.close();
            this.edgeRadianceTarget = null;
        }
        this.closeFilteredRadianceTargets();
        if (this.radianceTarget != null) {
            this.radianceTarget.destroyBuffers();
            this.radianceTarget = null;
        }
        this.closeTemporalRayHistory();
    }
}
