package com.metallum.client.metal.render;

import com.metallum.Metallum;
import com.metallum.client.gi.semantic.GiSemanticDirectFieldView;
import com.metallum.client.gi.semantic.GiSemanticTransportFieldView;
import com.metallum.client.gi.source.GiDirectSourceCoordinator;
import com.metallum.client.gi.source.GiDynamicSourceSnapshot;
import com.metallum.client.gi.live.GiLiveCoordinator;
import com.metallum.client.gi.live.GiLiveLayout;
import com.metallum.client.gi.transport.GiTransportCoordinator;
import com.metallum.client.hdr.EdrCapabilities;
import com.metallum.client.hdr.HdrConfig;
import com.metallum.client.metalfx.MetalFxTemporalScaling;
import com.metallum.client.metalfx.MetalFxUpscaling;
import com.metallum.client.hdr.HdrOutputMode;
import com.metallum.client.hdr.HdrSceneState;
import com.metallum.client.hdr.MetallumMaterialPreflightGate;
import com.metallum.client.hdr.SceneLinearClearColor;
import com.metallum.client.lighting.AdvancedLightRegistry;
import com.metallum.client.lighting.EnvironmentDescriptor;
import com.metallum.client.lighting.shader.L6TemporalShadowExperiment;
import com.metallum.client.lighting.shader.L6TemporalShadowExperimentConfig;
import com.metallum.client.metal.render.bridge.MetalNativeBridge;
import com.metallum.client.metal.render.mtl.*;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.buffers.GpuFence;
import com.mojang.blaze3d.systems.*;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import org.joml.Vector4f;
import org.joml.Vector4fc;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.concurrent.atomic.AtomicBoolean;

@Environment(EnvType.CLIENT)
public final class MetalCommandEncoder implements CommandEncoderBackend {
    private static final boolean PRESENT_FRESHNESS_DIAGNOSTIC_ENABLED =
            "1".equals(System.getenv("METALLUM_PRESENT_FRESHNESS_DIAGNOSTIC"));
    private static final AtomicBoolean PRESENT_FRESHNESS_CONFIG_LOGGED = new AtomicBoolean();
    public static final int MAX_SUBMITS_IN_FLIGHT = 3;
    private static final int COLOR_LOAD = 0;
    private static final int COLOR_CLEAR = 1;
    private static final int COLOR_DONT_CARE = 2;
    private static final long MAX_DYNAMIC_BACKING_POOL_BYTES = 64L * 1024L * 1024L;
    private static final int MAX_DYNAMIC_BACKINGS_PER_SIZE = 64;
    private final MetalDevice device;
    @Nullable private SignedMetalLabFrame signedMetalLabFrame;
    private final java.util.HashSet<Long> signedMetalLabDrawnScenes = new java.util.HashSet<>();
    // Borrow these bindings only for the main depth attachment of this
    // submission. Never reuse the last surface frame in a cave or a menu.
    private long lodSubmit = Long.MIN_VALUE;
    @Nullable private GpuTexture lodDestination;
    @Nullable private MetalGpuTextureView lodDepth;
    @Nullable private MetalGpuBuffer lodProjection;
    private MemorySegment lodBacking = MemorySegment.NULL;
    private long lodOffset;

    private long currentSubmitIndex = MAX_SUBMITS_IN_FLIGHT;
    private long completedSubmitIndex = -1L;
    private final InFlight[] inFlight = new InFlight[MAX_SUBMITS_IN_FLIGHT];
    private static final boolean JOIN_TERRAIN = SparseSolidMissCapture.JOIN_TERRAIN;
    private boolean trackingSolid;
    private boolean solidDrawnOnEncoder;
    private boolean joiningCutout;
    // A blit between SOLID and CUTOUT would end the shared render pass.
    // These mapped snapshots are written once, never lent back to Sodium,
    // and retired by the same submit semaphore as private snapshots.
    private final SodiumIndexedIndirectSnapshotArena[] joinedSnapshots =
            new SodiumIndexedIndirectSnapshotArena[MAX_SUBMITS_IN_FLIGHT];
    // Sodium owns and can replace its shared indirect-command ring while a frame is being
    // assembled. Keep a Metallum-owned private arena per in-flight submit so AGX sees an
    // immutable command range that cannot be changed by a later ring write or resize.
    private final SodiumIndexedIndirectSnapshotArena[] sodiumIndexedIndirectSnapshots = {
            new SodiumIndexedIndirectSnapshotArena(),
            new SodiumIndexedIndirectSnapshotArena(),
            new SodiumIndexedIndirectSnapshotArena()
    };
    private final MemorySegment[] submitSemaphores = new MemorySegment[MAX_SUBMITS_IN_FLIGHT];
    private final MetalDestructionQueue destroyQueue = new MetalDestructionQueue(MAX_SUBMITS_IN_FLIGHT);
    private final MetalTransientMemory transientMemory;
    private final MetalResourceBindingPacket resourceBindingPacket;
    private final Arena sodiumLightPatchPacketArena;
    private final MemorySegment sodiumLightPatchPacket;
    private final Map<MetalGpuTexture, Vector4fc> pendingColorClears = new IdentityHashMap<>();
    private final Map<MetalGpuTexture, Double> pendingDepthClears = new IdentityHashMap<>();
    private final MemorySegment fence;
    @Nullable
    private final MetalJavaWorkloadTelemetry workloadTelemetry;
    @Nullable
    private MetalRenderPass currentRenderPass;
    @Nullable
    private MTLCommandBuffer commandBuffer;
    private FrameInterpolationCommitBoundary.Status lastInterpolationPublishStatus =
            FrameInterpolationCommitBoundary.Status.BYPASS_DISABLED;
    private FrameInterpolationCommitBoundary.Status lastInterpolationPreparationStatus =
            FrameInterpolationCommitBoundary.Status.BYPASS_DISABLED;
    private long commandBufferRendererGenerationId = Long.MIN_VALUE;
    private long commandBufferMaterialCoverageEpoch = Long.MIN_VALUE;
    private boolean rendererGenerationFrameInvalidated;
    private boolean rendererGenerationPresentationResolved;
    @Nullable
    private MTLCommandEncoder currentEncoder;
    private MemorySegment renderColorAttachment = MemorySegment.NULL;
    private SparseSolidMissCapture renderSparseMiss;
    private boolean renderSparseMissErase;
    private MemorySegment renderSemanticAttachment = MemorySegment.NULL;
    private MemorySegment renderDepthAttachment = MemorySegment.NULL;
    private final DynamicBackingPool<MemorySegment> dynamicBackingPool;
    private MetalGpuTimingStage gpuTimingStage = MetalGpuTimingStage.NONE;
    private long cpuRenderSubmissionStartNanos;
    private boolean signedMetalLabPreHandDepthClearTag;
    private final PendingUiSeedState<PendingUiSeed> pendingUiSeeds = new PendingUiSeedState<>();
    // The boundary is installed only after a generation owns a fully-created
    // native workspace.  It never lets a native presenter run before this
    // renderer command buffer has committed.
    private final FrameInterpolationCommitBoundary frameInterpolationCommitBoundary = new FrameInterpolationCommitBoundary();

    MetalCommandEncoder(final MetalDevice device) {
        this.device = device;
        this.dynamicBackingPool = new DynamicBackingPool<>(
                MAX_DYNAMIC_BACKING_POOL_BYTES,
                MAX_DYNAMIC_BACKINGS_PER_SIZE,
                MetalNativeBridge::metallum_release_object
        );
        this.workloadTelemetry = MetalGpuTiming.createJavaWorkloadTelemetry();
        this.transientMemory = new MetalTransientMemory(device, this, this.workloadTelemetry);
        MemorySegment pendingFence = MemorySegment.NULL;
        this.sodiumLightPatchPacketArena = Arena.ofShared();
        try {
            pendingFence = MetalNativeBridge.metallum_create_fence(device.metalDeviceHandle());
            if (MetalNativeBridge.isNullHandle(pendingFence)) {
                throw new IllegalStateException("Failed to allocate MTLFence");
            }
            for (int slot = 0; slot < MAX_SUBMITS_IN_FLIGHT; slot++) {
                submitSemaphores[slot] = MetalNativeBridge.metallum_create_semaphore();
                if (MetalNativeBridge.isNullHandle(submitSemaphores[slot])) {
                    throw new IllegalStateException("Failed to allocate submit semaphore");
                }
            }
            this.sodiumLightPatchPacket = this.sodiumLightPatchPacketArena.allocate(
                    SodiumLightLegacyPatchBatch.packetBytes(SodiumLightLegacyPatchBatch.MAX_PATCHES),
                    Long.BYTES
            );
            this.resourceBindingPacket = new MetalResourceBindingPacket();
        } catch (RuntimeException | Error failure) {
            // The device does not own this encoder yet. No GPU work can reference these handles.
            this.sodiumLightPatchPacketArena.close();
            this.transientMemory.close();
            releaseSubmitSemaphores();
            if (!MetalNativeBridge.isNullHandle(pendingFence)) {
                MetalNativeBridge.metallum_release_object(pendingFence);
            }
            throw failure;
        }
        this.fence = pendingFence;
    }

    private void releaseSubmitSemaphores() {
        for (int slot = 0; slot < submitSemaphores.length; slot++) {
            if (!MetalNativeBridge.isNullHandle(submitSemaphores[slot])) {
                MetalNativeBridge.metallum_release_object(submitSemaphores[slot]);
                submitSemaphores[slot] = MemorySegment.NULL;
            }
        }
    }

    MTLCommandBuffer commandBuffer() {
        if (commandBuffer != null) {
            return commandBuffer;
        }
        if (this.workloadTelemetry != null) {
            this.cpuRenderSubmissionStartNanos = System.nanoTime();
        }
        commandBuffer = device.commandQueue.makeCommandBuffer(
                device.useLabels() ? "Metallum frame " + currentSubmitIndex : null
        );
        this.commandBufferRendererGenerationId = this.device.rendererGenerationIdForPresentation();
        this.commandBufferMaterialCoverageEpoch = MetallumMaterialPreflightGate.epoch();
        return commandBuffer;
    }

    /** Generation owner starts the actual covering prefix before encoder selection. */
    boolean beginSignedMetalLabCoverage(SignedMetalLabFrame frame, MemorySegment scene, MemorySegment depth) {
        if (this.signedMetalLabFrame != null) return false;
        endEncoder();
        if (!frame.beginCoverage(commandBuffer().handle(), scene, depth)) return false;
        this.signedMetalLabFrame = frame;
        return true;
    }

    boolean sealSignedMetalLabBeforeNativeHdr(int sourceEncoding, int outputMode) {
        if (this.signedMetalLabFrame == null) return false;
        submitRenderPass();
        endEncoder();
        return this.signedMetalLabFrame.sealBeforeNativeHdr(sourceEncoding, outputMode);
    }

    void bindSignedMetalLabWriter(boolean writer) {
        if (this.signedMetalLabFrame != null) this.signedMetalLabFrame.bindWriter(writer);
    }

    void checkSignedMetalLabDrawInputs(MetalRenderPass pass, SignedMetalLabWriterKind kind) {
        if (this.signedMetalLabFrame != null) this.signedMetalLabFrame.checkDrawInputs(pass, kind);
    }

    boolean belongsTo(MetalDevice device) { return this.device == device; }

    void noteSignedMetalLabSceneDraw(MetalGpuTexture scene) {
        if (com.metallum.client.metal.render.bridge.SignedMetalLabNative.requested())
            this.signedMetalLabDrawnScenes.add(scene.nativeHandle().address());
    }
    boolean hasSignedMetalLabFrame() { return this.signedMetalLabFrame != null; }

    String signedMetalLabPrimaryPassContext() {
        return this.currentRenderPass == null ? "NO_CURRENT_PASS"
                : this.currentRenderPass.signedMetalLabPrimaryPassContext();
    }

    boolean hasSignedMetalLabSceneDraw(MetalGpuTexture scene) {
        return this.signedMetalLabDrawnScenes.contains(scene.nativeHandle().address());
    }
    void cancelSignedMetalLabFrame(SignedMetalLabFrame frame, String reason) {
        if (this.signedMetalLabFrame == frame) abandonSignedMetalLabFrame(reason);
    }

    /** Close the MRT encoder before ordinary PSO selection. Native completion still owns any
     * earlier encoded sidecars/lease; detaching never releases or reuses their storage. */
    private void abandonSignedMetalLabFrame(String reason) {
        if (this.signedMetalLabFrame == null) return;
        this.signedMetalLabFrame.cancel(reason);
        endEncoder();
        this.signedMetalLabFrame = null;
    }

    void detachRefusedSignedMetalLabFrame() {
        if (this.signedMetalLabFrame != null && this.signedMetalLabFrame.refused())
            abandonSignedMetalLabFrame("REFUSED_DETACH");
    }

    boolean hasOpenCommandBufferForResizeBoundary() {
        return this.commandBuffer != null;
    }

    void invalidateFrameForResizeBoundary() {
        this.rendererGenerationFrameInvalidated = true;
        // Treat this frame as presentation-resolved even if no drawable was
        // acquired, so submit clears this one-frame suppression bit.
        this.rendererGenerationPresentationResolved = true;
    }

    private boolean geometryArrayUploadDiagnostic;

    void noteGeometryArrayUploadDiagnostic() {
        geometryArrayUploadDiagnostic = true;
        Metallum.LOGGER.info("METALLUM_BENCHMARK EVENT=ENTITY_ARRAY_ENCODER phase=BEFORE_UPLOAD submit={} encoder={} pass_present={}",
                currentSubmitIndex(), currentEncoder == null ? "none" : currentEncoder.getClass().getSimpleName(), currentRenderPass != null);
    }

    MTLBlitCommandEncoder blitCommandEncoder() {
        if (currentEncoder instanceof MTLBlitCommandEncoder blitEncoder) {
            return blitEncoder;
        }
        endEncoder();
        // Cached sun cascades can consist entirely of color/depth copies.
        // Stage changes already close this encoder, so the samples stay scoped.
        MTLBlitCommandEncoder encoder = MetalGpuTiming.isEnabled() && gpuTimingStage == MetalGpuTimingStage.SUN_SHADOW
                ? commandBuffer().makeTimedBlitCommandEncoder(gpuTimingStage.nativeId())
                : commandBuffer().makeBlitCommandEncoder();
        encoder.waitForFence(fence);
        currentEncoder = encoder;
        return encoder;
    }

    void endEncoder() {
        if (currentEncoder != null) {
            if (currentEncoder instanceof MTLRenderCommandEncoder renderEncoder) {
                if (SparseSolidMissCapture.TILED && renderSparseMiss != null) {
                    // Memoryless receivers must be consumed before any encoder boundary.
                    renderSparseMiss.resolveTile(renderEncoder, currentSubmitIndex);
                }
                renderEncoder.updateFence(fence, MTLRenderStages.VertexAndFragment);
                if (currentRenderPass != null) {
                    currentRenderPass.invalidateEncoderState();
                }
            } else if (currentEncoder instanceof MTLBlitCommandEncoder blitEncoder) {
                blitEncoder.updateFence(fence);
            }
            currentEncoder.endEncoding();
            currentEncoder = null;
        }
        renderColorAttachment = MemorySegment.NULL;
        solidDrawnOnEncoder = false;
        joiningCutout = false;
        renderSparseMiss = null;
        renderSparseMissErase = false;
        renderSemanticAttachment = MemorySegment.NULL;
        renderDepthAttachment = MemorySegment.NULL;
    }

    /** Synchronizes raw render encoders with the shared fence used by ordinary passes. */
    void waitForExternalRenderEncoder(final MTLRenderCommandEncoder encoder) {
        encoder.waitForFence(this.fence, MTLRenderStages.VertexAndFragment);
    }

    /** Publishes writes made by a raw render encoder and ends it before later passes use them. */
    void endExternalRenderEncoder(final MTLRenderCommandEncoder encoder) {
        try {
            encoder.updateFence(this.fence, MTLRenderStages.VertexAndFragment);
        } finally {
            encoder.endEncoding();
        }
    }

    void encodeSparseSolidMiss(SparseSolidMissCapture renderer) {
        submitRenderPass();
        endEncoder();
        renderer.encode(commandBuffer().handle(), this.fence, currentSubmitIndex());
    }

    /** Closes any open encoder and renders the Style Editor's 3D voxel diorama directly into {@code targetTexture}. */
    boolean encodeStylePreview(
            final MetalGpuTexture targetTexture,
            final MemorySegment uniforms,
            final int uniformsLength,
            final long baseLutKey,
            final long draftLutKey,
            @Nullable final MetalGpuTexture blockAtlas,
            @Nullable final MemorySegment atlasRects,
            final int atlasRectsLength
    ) {
        if (targetTexture == null || targetTexture.isClosed() || uniforms == null) {
            return false;
        }
        this.pendingColorClears.remove(targetTexture);
        this.pendingDepthClears.remove(targetTexture);
        endEncoder();
        MemorySegment cmdHandle = commandBuffer().handle();
        if (MetalNativeBridge.isNullHandle(cmdHandle)) {
            return false;
        }
        MemorySegment atlasHandle = (blockAtlas != null && !blockAtlas.isClosed() && blockAtlas.device() == this.device)
                ? blockAtlas.nativeHandle()
                : MemorySegment.NULL;
        MemorySegment rectsHandle = atlasRects != null ? atlasRects : MemorySegment.NULL;
        int status = MetalNativeBridge.metallum_render_style_preview_v1(
                this.device.metalDeviceHandle(),
                cmdHandle,
                this.fence,
                targetTexture.nativeHandle(),
                uniforms,
                uniformsLength,
                baseLutKey,
                draftLutKey,
                atlasHandle,
                rectsHandle,
                atlasHandle.address() != 0L ? atlasRectsLength : 0
        );
        if (status == 1) {
            targetTexture.markContentsDirty();
            return true;
        }
        return false;
    }

    /** Captures a cropped 16:9 clean world frame directly into {@code destination} before menu blur / GUI. */
    boolean encodeLiveWorldPreviewCapture(
            final MetalGpuTexture source,
            final MetalGpuTexture destination,
            final boolean applyColorGrading,
            final int sourceEncoding,
            final float currentHeadroom
    ) {
        if (source == null || destination == null || source == destination
                || source.isClosed() || destination.isClosed()) {
            return false;
        }
        prepareTextureForRead(source);
        this.pendingColorClears.remove(destination);
        this.pendingDepthClears.remove(destination);
        endEncoder();
        MemorySegment cmdHandle = commandBuffer().handle();
        if (MetalNativeBridge.isNullHandle(cmdHandle)) {
            return false;
        }
        int status = MetalNativeBridge.metallum_capture_live_world_preview_v1(
                this.device.metalDeviceHandle(),
                cmdHandle,
                this.fence,
                source.nativeHandle(),
                destination.nativeHandle(),
                applyColorGrading,
                sourceEncoding,
                currentHeadroom
        );
        if (status == 1) {
            destination.markContentsDirty();
            return true;
        }
        return false;
    }

    @Override
    public @NonNull TransientMemory transientMemory() {
        return transientMemory;
    }

    MetalResourceBindingPacket resourceBindingPacket() {
        return this.resourceBindingPacket;
    }

    @Override
    public void submit() {
        if (commandBuffer == null) {
            resetCommandBufferGenerationState();
            return;
        }

        submitRenderPass();
        materializePendingUiSeed();
        this.device.syncColorGradingOnRenderThread();
        endEncoder();
        recordJavaWorkload();

        int slot = (int) (currentSubmitIndex % MAX_SUBMITS_IN_FLIGHT);
        MemorySegment completedSemaphore = submitSemaphores[slot];
        this.lastInterpolationPublishStatus = commandBuffer.commitWithSignalAndPublishFrameInterpolation(
                completedSemaphore,
                this.frameInterpolationCommitBoundary
        );

        InFlight toClose = inFlight[slot];
        inFlight[slot] = new InFlight(currentSubmitIndex, commandBuffer, completedSemaphore);
        commandBuffer = null;
        this.signedMetalLabFrame = null;
        resetCommandBufferGenerationState();
        gpuTimingStage = MetalGpuTimingStage.NONE;
        currentSubmitIndex++;

        if (!awaitSubmitCompletion(currentSubmitIndex - MAX_SUBMITS_IN_FLIGHT, 5000L)) {
            throw new IllegalStateException("5s timeout reached when waiting for Metal submit completion");
        }

        if (toClose != null) {
            toClose.buffer.close();
        }

        transientMemory.rotate();
        destroyQueue.rotate();
        this.device.afterSignedMetalLabSubmit();
    }

    boolean hasPreparedSourcePresentation() {
        return this.frameInterpolationCommitBoundary.hasPendingTicket();
    }

    FrameInterpolationCommitBoundary.Status lastInterpolationPublishStatus() {
        return this.lastInterpolationPublishStatus;
    }

    FrameInterpolationCommitBoundary.Status lastInterpolationPreparationStatus() {
        return this.lastInterpolationPreparationStatus;
    }

    void invalidateRendererGenerationFrame() {
        this.rendererGenerationFrameInvalidated = true;
    }

    private void resetCommandBufferGenerationState() {
        this.signedMetalLabDrawnScenes.clear();
        clearLodDepth();
        this.commandBufferRendererGenerationId = Long.MIN_VALUE;
        this.commandBufferMaterialCoverageEpoch = Long.MIN_VALUE;
        if (this.rendererGenerationPresentationResolved) {
            this.rendererGenerationFrameInvalidated = false;
            this.rendererGenerationPresentationResolved = false;
        }
    }

    private void recordJavaWorkload() {
        if (this.workloadTelemetry == null) {
            return;
        }
        MetalJavaWorkloadTelemetry.Snapshot snapshot = this.workloadTelemetry.snapshot();
        long cpuRenderSubmissionNanos = this.cpuRenderSubmissionStartNanos == 0L
                ? 0L
                : Math.max(System.nanoTime() - this.cpuRenderSubmissionStartNanos, 0L);
        this.commandBuffer.recordJavaWorkload(
                snapshot.cpuToSharedBytes(),
                snapshot.cpuToSharedOperations(),
                snapshot.cpuTransientRequestedBytes(),
                snapshot.cpuTransientReservedBytes(),
                snapshot.gpuTransientRequestedBytes(),
                snapshot.gpuTransientReservedBytes(),
                cpuRenderSubmissionNanos
        );
        this.cpuRenderSubmissionStartNanos = 0L;
        this.workloadTelemetry.reset();
    }

    MTLRenderCommandEncoder renderCommandEncoder(
            final MetalGpuTextureView colorTextureView,
            @Nullable final MetalGpuTextureView depthTextureView,
            final boolean semanticOutput,
            final boolean reactiveOutput,
            final boolean l6TemporalOutput,
            final int viewportWidth,
            final int viewportHeight,
            final boolean clearColorEnabled,
            final float clearColorRed,
            final float clearColorGreen,
            final float clearColorBlue,
            final float clearColorAlpha,
            final boolean clearDepthEnabled,
            final double clearDepthValue
    ) {
        if ((semanticOutput && reactiveOutput)
                || (l6TemporalOutput && (semanticOutput || reactiveOutput))) {
            throw new IllegalStateException(
                    "Auxiliary fragment-output roles are inconsistent for one draw"
            );
        }
        SparseSolidMissCapture sparseMiss = currentRenderPass == null ? null : currentRenderPass.sparseMissAttachments();
        boolean sparseErase = sparseMiss != null && currentRenderPass.sparseMissErase();
        boolean auxiliaryOutput = semanticOutput || reactiveOutput || l6TemporalOutput || sparseMiss != null;
        MemorySegment colorAttachment = colorTextureView.nativeHandle();
        RenderPass.RenderArea area = currentRenderPass.renderArea();
        boolean hasClear = clearColorEnabled || clearDepthEnabled;
        boolean regionalClear = hasClear && (area.x() != 0 || area.y() != 0
                || area.width() != viewportWidth || area.height() != viewportHeight);
        PendingUiSeed seed = this.pendingUiSeeds.peek();
        boolean fusePendingSeed = seed != null
                && !regionalClear
                && currentEncoder == null
                && seed.canFuse(
                        colorTextureView,
                        viewportWidth,
                        viewportHeight,
                        clearColorEnabled,
                        auxiliaryOutput,
                        currentSubmitIndex
                );
        if (seed != null && !fusePendingSeed) {
            materializePendingUiSeed();
            seed = null;
        }
        MetalDevice.SemanticAttachment semanticAttachment = l6TemporalOutput
                ? this.device.prepareL6TemporalHistoryAttachment(
                        (MetalGpuTexture) colorTextureView.texture()
                )
                : semanticOutput
                ? this.device.prepareHdrSemanticAttachment((MetalGpuTexture) colorTextureView.texture())
                : reactiveOutput
                        ? this.device.prepareL8ReactiveAttachment(
                                (MetalGpuTexture) colorTextureView.texture()
                        )
                        : null;
        MemorySegment semanticHandle = semanticAttachment == null ? MemorySegment.NULL : semanticAttachment.texture();
        MemorySegment depthAttachment = depthTextureView == null ? MemorySegment.NULL : depthTextureView.nativeHandle();
        MetalGpuTexture depthTexture = depthTextureView == null
                ? null
                : (MetalGpuTexture) depthTextureView.texture();
        MTLPixelFormat depthFormat = depthTexture == null
                ? MTLPixelFormat.Invalid
                : depthTexture.mtlPixelFormat();
        MTLPixelFormat stencilFormat = depthTexture == null
                ? MTLPixelFormat.Invalid
                : depthTexture.mtlStencilPixelFormat();
        // The auxiliary mask accumulates contributions from every scene target
        // in the current submitted frame. An offscreen color/depth clear (for
        // example Fabulous translucent terrain) must not erase opaque markers
        // already written by the main target.
        boolean clearSemantic = semanticAttachment != null && semanticAttachment.clear();
        if (regionalClear && this.signedMetalLabFrame != null) {
            if (clearColorEnabled) this.signedMetalLabFrame.outsideWrite(colorAttachment, "RENDER_AREA_COLOR_CLEAR");
            if (clearDepthEnabled) this.signedMetalLabFrame.outsideWrite(depthAttachment, "RENDER_AREA_DEPTH_CLEAR");
            detachRefusedSignedMetalLabFrame();
        }
        boolean tiled = SparseSolidMissCapture.TILED && sparseMiss != null;
        if (currentEncoder instanceof MTLRenderCommandEncoder enc
                && renderSparseMiss == sparseMiss
                && (tiled ? !hasClear : renderSparseMissErase == sparseErase)
                && MetalPipelineSupport.sameHandle(renderColorAttachment, colorAttachment)
                && MetalPipelineSupport.sameHandle(renderSemanticAttachment, semanticHandle)
                && MetalPipelineSupport.sameHandle(renderDepthAttachment, depthAttachment)
                && !clearSemantic
                && !this.device.geometryReflectionModelsPending()
                && !(enc.hasSignedMetalLabAttachments() && hasClear)
                && !(regionalClear && auxiliaryOutput)) {
            if (hasClear) {
                enc.clearDraw(
                        colorAttachment,
                        depthAttachment,
                        viewportWidth,
                        viewportHeight,
                        clearColorEnabled,
                        clearColorRed,
                        clearColorGreen,
                        clearColorBlue,
                        clearColorAlpha,
                        clearDepthEnabled,
                        clearDepthValue,
                        area.x(), area.y(), area.width(), area.height()
                );
                // The native clear helper changes raster state on this reused
                // encoder. Force the owning pass to rebind its cached state
                // before its next draw (including scissor and raster modes).
                currentRenderPass.invalidateEncoderState();
            }
            if (tiled && sparseErase && !renderSparseMissErase) {
                sparseMiss.noteJoinedCutout();
                renderSparseMissErase = true;
            }
            return enc;
        }

        endEncoder();
        // Texture-array uploads use a blit encoder. Run them only after the previous
        // render encoder has ended and before this pass creates its render encoder.
        this.device.prepareGeometryReflectionEntityTextureArrayUploads(this);
        if (geometryArrayUploadDiagnostic) Metallum.LOGGER.info("METALLUM_BENCHMARK EVENT=ENTITY_ARRAY_ENCODER phase=AFTER_UPLOAD submit={} encoder={}",
                currentSubmitIndex(), currentEncoder == null ? "none" : currentEncoder.getClass().getSimpleName());
        // Array preparation may have opened a blit encoder on this command buffer.
        // End it before the render encoder is created below.
        endEncoder();
        MTLCommandBuffer activeCommandBuffer = commandBuffer();
        boolean regionalClearEncoded = regionalClear && (auxiliaryOutput || this.signedMetalLabFrame != null);
        if (regionalClearEncoded) {
            // The clear pipeline writes only the game attachments.
            MTLRenderCommandEncoder clearEncoder = activeCommandBuffer.makeRenderCommandEncoder(
                    colorAttachment, MemorySegment.NULL, depthAttachment, viewportWidth, viewportHeight,
                    COLOR_LOAD, 0.0F, 0.0F, 0.0F, 0.0F, 0, 0, 0.0, this.gpuTimingStage.nativeId());
            clearEncoder.waitForFence(fence, MTLRenderStages.VertexAndFragment);
            currentEncoder = clearEncoder;
            clearEncoder.clearDraw(colorAttachment, depthAttachment, viewportWidth, viewportHeight,
                    clearColorEnabled, clearColorRed, clearColorGreen, clearColorBlue, clearColorAlpha,
                    clearDepthEnabled, clearDepthValue, area.x(), area.y(), area.width(), area.height());
            endEncoder();
        }
        MTLRenderCommandEncoder encoder = null;
        boolean loadClearColor = clearColorEnabled && !regionalClear;
        boolean loadClearDepth = clearDepthEnabled && !regionalClear;
        if (sparseMiss != null) {
            encoder = sparseMiss.encoder(activeCommandBuffer.handle(), colorAttachment, semanticHandle, depthAttachment,
                    viewportWidth, viewportHeight, loadClearColor ? COLOR_CLEAR : COLOR_LOAD,
                    clearColorRed, clearColorGreen, clearColorBlue, clearColorAlpha,
                    clearSemantic, loadClearDepth, clearDepthValue, sparseErase, gpuTimingStage.nativeId());
        }
        if (encoder == null && this.signedMetalLabFrame != null && this.signedMetalLabFrame.activeFor(activeCommandBuffer.handle())) {
            if (this.signedMetalLabFrame.targets(colorAttachment)) {
                if (fusePendingSeed) abandonSignedMetalLabFrame("UI_SEED_FUSION");
                if (this.signedMetalLabFrame != null) encoder = this.signedMetalLabFrame.makeEncoder(activeCommandBuffer.handle(), colorAttachment,
                        semanticHandle, depthAttachment, viewportWidth, viewportHeight,
                        loadClearColor ? COLOR_CLEAR : COLOR_LOAD,
                        clearColorRed,clearColorGreen,clearColorBlue,clearColorAlpha,
                        clearSemantic ? 1 : 0,loadClearDepth ? 1 : 0,clearDepthValue,this.gpuTimingStage.nativeId());
            } else if (!this.signedMetalLabFrame.sealed() && !SunShadowRenderer.isRendering()) {
                // Offscreen/composite world targets have no destination provenance in this lab.
                abandonSignedMetalLabFrame("OFFSCREEN_TARGET");
            }
        }
        if (encoder == null) detachRefusedSignedMetalLabFrame();
        if (encoder == null) encoder = activeCommandBuffer.makeRenderCommandEncoder(
                colorAttachment,
                semanticHandle,
                depthAttachment,
                viewportWidth,
                viewportHeight,
                fusePendingSeed ? COLOR_DONT_CARE : loadClearColor ? COLOR_CLEAR : COLOR_LOAD,
                clearColorRed,
                clearColorGreen,
                clearColorBlue,
                clearColorAlpha,
                clearSemantic ? 1 : 0,
                loadClearDepth ? 1 : 0,
                clearDepthValue,
                this.gpuTimingStage.nativeId()
        );
        encoder.waitForFence(fence, MTLRenderStages.VertexAndFragment);
        currentEncoder = encoder;
        if (geometryArrayUploadDiagnostic) {
            Metallum.LOGGER.info("METALLUM_BENCHMARK EVENT=ENTITY_ARRAY_ENCODER phase=RENDER_RESUME pid={} submit={} encoder={} color={} depth={}",
                    ProcessHandle.current().pid(), currentSubmitIndex(), encoder.getClass().getSimpleName(), colorAttachment.address(), depthAttachment.address());
            geometryArrayUploadDiagnostic = false;
        }
        renderColorAttachment = colorAttachment;
        renderSparseMiss = sparseMiss;
        renderSparseMissErase = sparseErase;
        renderSemanticAttachment = semanticHandle;
        renderDepthAttachment = depthAttachment;
        if (fusePendingSeed && seed != null) {
            if (encoder.encodePreparedHdrUiBackdrop(
                    activeCommandBuffer,
                    seed.source.nativeHandle(),
                    seed.destination.nativeHandle(),
                    depthFormat,
                    stencilFormat
            )) {
                this.pendingUiSeeds.consume(seed);
                return encoder;
            }

            // A failed prepared-state validation must never expose the
            // dontCare attachment. Close the empty pass, materialize through
            // the standalone safety path, then reopen the GUI pass with LOAD.
            endEncoder();
            materializePendingUiSeed();
            encoder = activeCommandBuffer.makeRenderCommandEncoder(
                    colorAttachment,
                    semanticHandle,
                    depthAttachment,
                    viewportWidth,
                    viewportHeight,
                    loadClearColor ? COLOR_CLEAR : COLOR_LOAD,
                    clearColorRed,
                    clearColorGreen,
                    clearColorBlue,
                    clearColorAlpha,
                    clearSemantic ? 1 : 0,
                    loadClearDepth ? 1 : 0,
                    clearDepthValue,
                    this.gpuTimingStage.nativeId()
            );
            encoder.waitForFence(fence, MTLRenderStages.VertexAndFragment);
            currentEncoder = encoder;
            renderColorAttachment = colorAttachment;
            renderSemanticAttachment = semanticHandle;
            renderDepthAttachment = depthAttachment;
        }
        if (regionalClear && !regionalClearEncoded) {
            encoder.clearDraw(colorAttachment, depthAttachment, viewportWidth, viewportHeight,
                    clearColorEnabled, clearColorRed, clearColorGreen, clearColorBlue, clearColorAlpha,
                    clearDepthEnabled, clearDepthValue, area.x(), area.y(), area.width(), area.height());
            currentRenderPass.invalidateEncoderState();
        }
        return encoder;
    }

    @Override
    public @NonNull RenderPassBackend createRenderPass(final RenderPassDescriptor descriptor) {
        RenderPass.RenderArea renderArea = descriptor.renderArea;
        RenderPassDescriptor.Attachment<Optional<Vector4fc>> colorAttachment = descriptor.colorAttachments().getFirst();
        GpuTextureView colorTexture = colorAttachment.textureView();
        Optional<Vector4fc> colorClear = colorAttachment.clearValue();
        MetalGpuTexture colorTex = (MetalGpuTexture) colorTexture.texture();
        Vector4fc pendingColor = pendingColorClears.get(colorTex);
        if (pendingColor != null && isFullTextureView(colorTexture) && renderArea.fillsTexture(colorTexture) && colorClear.isEmpty()) {
            pendingColorClears.remove(colorTex);
            colorClear = Optional.of(pendingColor);
        } else if (pendingColor != null && (colorClear.isEmpty() || !renderArea.fillsTexture(colorTexture))) {
            flushPendingClear(colorTex);
        } else {
            pendingColorClears.remove(colorTex);
        }
        colorTex.markContentsDirty();

        RenderPassDescriptor.Attachment<OptionalDouble> depthAttachment = descriptor.depthAttachment();
        GpuTextureView depthTexture = depthAttachment == null ? null : depthAttachment.textureView();
        OptionalDouble depthClear = depthAttachment == null ? OptionalDouble.empty() : depthAttachment.clearValue();
        if (depthAttachment != null) {
            MetalGpuTexture metalDepth = (MetalGpuTexture) depthTexture.texture();
            Double pendingDepth = pendingDepthClears.get(metalDepth);
            if (pendingDepth != null && isFullTextureView(depthTexture) && renderArea.fillsTexture(depthTexture) && depthClear.isEmpty()) {
                pendingDepthClears.remove(metalDepth);
                depthClear = OptionalDouble.of(pendingDepth);
            } else if (pendingDepth != null && (depthClear.isEmpty() || !renderArea.fillsTexture(depthTexture))) {
                flushPendingClear(metalDepth);
            } else {
                pendingDepthClears.remove(metalDepth);
            }
            metalDepth.markContentsDirty();
        }

        MetalRenderPass renderPass = new MetalRenderPass(
                device,
                this,
                colorTexture,
                depthTexture,
                renderArea,
                colorClear.orElse(null),
                depthClear.isPresent(),
                depthClear.orElse(0.0)
        );
        currentRenderPass = renderPass;
        renderPass.pushDebugGroup(descriptor.label());
        return renderPass;
    }

    @Override
    public void submitRenderPass() {
        if (currentRenderPass != null) {
            currentRenderPass.materializePendingClear();
            currentRenderPass.popDebugGroup();
            currentRenderPass = null;
        }
    }

    MTLCommandBuffer.PresentResult presentTextureToDrawable(
            final MemorySegment drawable,
            final GpuTextureView textureView,
            final HdrOutputMode outputMode,
            final HdrConfig hdrConfig,
            final EdrCapabilities edrCapabilities
    ) {
        MetalGpuTexture source = (MetalGpuTexture) textureView.texture();
        prepareTextureForRead(source);
        submitRenderPass();
        materializePendingUiSeed();
        this.device.syncColorGradingOnRenderThread();
        endEncoder();
        MTLCommandBuffer commandBuffer = commandBuffer();
        this.rendererGenerationPresentationResolved = true;
        if (!shouldPresentRendererGeneration(
                this.rendererGenerationFrameInvalidated,
                this.commandBufferRendererGenerationId,
                this.device.rendererGenerationIdForPresentation(),
                this.commandBufferMaterialCoverageEpoch,
                MetallumMaterialPreflightGate.epoch()
        )) {
            this.lastInterpolationPreparationStatus =
                    FrameInterpolationCommitBoundary.Status.BYPASS_GENERATION;
            return MTLCommandBuffer.PresentResult.STALE_GENERATION;
        }
        MetalDevice.HdrSceneInputs sceneInputs = this.device.consumeHdrSceneInputs(source);
        // Title, loading and other UI-only frames have no world scene. Keep
        // them on the proven single-present path: the FI owner must never
        // replace the offscreen-world -> UI -> drawable compositor with an
        // interpolation ticket that has no world history.
        FrameInterpolationCommitBoundary.Status interpolation =
                MetalNativeBridge.isNullHandle(sceneInputs.scene())
                        ? FrameInterpolationCommitBoundary.Status.BYPASS_INPUT_CONTRACT
                        : commandBuffer.prepareFrameInterpolation(
                                this.frameInterpolationCommitBoundary,
                                new FrameInterpolationCommitBoundary.PreparationInput(
                                        commandBuffer.handle(),
                                        this.commandBufferRendererGenerationId,
                                        source.nativeHandle(),
                                        sceneInputs.scene(),
                                        sceneInputs.depth(),
                                        sceneInputs.semantic(),
                                        sceneInputs.ui(),
                                        fence,
                                        sceneInputs.spatialHdrPrecomposed(),
                                        outputMode.nativeValue(),
                                        this.device.capturedFrameSourceEncoding(source),
                                        this.device.isMaterialGenerationActive(),
                                        hdrConfig.diagnosticPattern(),
                                        Math.min(edrCapabilities.currentHeadroom(), HdrConfig.OUTPUT_HEADROOM),
                                        hdrConfig.hdrStrength(),
                                        hdrConfig.bloomStrength()
                                )
                        );
        this.lastInterpolationPreparationStatus = interpolation;
        if (PRESENT_FRESHNESS_DIAGNOSTIC_ENABLED
                && PRESENT_FRESHNESS_CONFIG_LOGGED.compareAndSet(false, true)) {
            String l6Property = System.getProperty(L6TemporalShadowExperiment.PROPERTY);
            String l6Environment = System.getenv(L6TemporalShadowExperiment.ENVIRONMENT);
            String l6Source = l6Property != null && !l6Property.isBlank()
                    ? "jvm-property"
                    : (l6Environment != null && !l6Environment.isBlank() ? "environment" : "saved-setting");
            Metallum.LOGGER.info(
                    "PRESENT_FRESHNESS_CONFIG cb={} submit={} mode={} spatial={} temporal={} fi_status={} fi_prepared={} source={}x{} source_encoding={} material_hdr={} scene_present={} ui_present={} l6_enabled={} l6_saved={} l6_source={} l6_property={} l6_environment={}",
                    commandBuffer.handle().address(),
                    this.currentSubmitIndex,
                    outputMode,
                    MetalFxUpscaling.isSpatialPathActive(),
                    MetalFxTemporalScaling.isActive(),
                    interpolation.name(),
                    interpolation.prepared(),
                    source.getWidth(0),
                    source.getHeight(0),
                    this.device.capturedFrameSourceEncoding(source),
                    this.device.isMaterialGenerationActive(),
                    !MetalNativeBridge.isNullHandle(sceneInputs.scene()),
                    !MetalNativeBridge.isNullHandle(sceneInputs.ui()),
                    L6TemporalShadowExperiment.enabled(),
                    L6TemporalShadowExperimentConfig.isEnabled(),
                    l6Source,
                    l6Property == null ? "unset" : l6Property,
                    l6Environment == null ? "unset" : l6Environment
            );
        }
        // A prepared ticket owns both generated and real presentation.  Do
        // not acquire a Java-side drawable here: that would create a second
        // presenter and break the coordinator's ordered fail-open schedule.
        if (interpolation.prepared()) {
            return MTLCommandBuffer.PresentResult.PRESENTED;
        }
        return commandBuffer.encodePresentTextureToDrawable(
                drawable,
                source.nativeHandle(),
                sceneInputs.scene(),
                sceneInputs.depth(),
                sceneInputs.semantic(),
                sceneInputs.ui(),
                fence,
                sceneInputs.spatialHdrPrecomposed(),
                outputMode.nativeValue(),
                this.device.capturedFrameSourceEncoding(source),
                this.device.isMaterialGenerationActive(),
                hdrConfig.diagnosticPattern(),
                Math.min(edrCapabilities.currentHeadroom(), HdrConfig.OUTPUT_HEADROOM),
                hdrConfig.hdrStrength(),
                hdrConfig.bloomStrength()
        );
    }

    /** Installs or removes a fully preflighted generation-local native bridge. */
    void installFrameInterpolationBridge(@Nullable final NativeFrameInterpolationCoordinator coordinator) {
        this.frameInterpolationCommitBoundary.replaceBridge(
                coordinator == null ? FrameInterpolationCommitBoundary.disabledBridge() : coordinator
        );
    }

    static boolean shouldPresentRendererGeneration(
            final boolean explicitlyInvalidated,
            final long encodedRendererGenerationId,
            final long currentRendererGenerationId,
            final long encodedMaterialCoverageEpoch,
            final long currentMaterialCoverageEpoch
    ) {
        return !explicitlyInvalidated
                && encodedRendererGenerationId >= 0L
                && encodedRendererGenerationId == currentRendererGenerationId
                && encodedMaterialCoverageEpoch >= 0L
                && encodedMaterialCoverageEpoch == currentMaterialCoverageEpoch;
    }

    int encodeHdrUiBackdrop(
            final MetalGpuTexture source,
            final MetalGpuTexture destination,
            final int sourceEncoding,
            final MemorySegment sceneDepthTexture,
            final MetalGpuTexture firstPersonDepth,
            final MemorySegment semanticTexture,
            final boolean hdrPrecomposeEnabled,
            final boolean perceptualScalingEnabled,
            final float currentHeadroom,
            final HdrConfig hdrConfig
    ) {
        materializePendingUiSeed();
        if (source == destination || source.isClosed() || destination.isClosed()) {
            return 0;
        }

        submitRenderPass();
        flushPendingClear(source);
        pendingColorClears.remove(destination);
        pendingDepthClears.remove(destination);
        destination.markContentsDirty();
        endEncoder();
        var worldOutput = this.device.admittedOutputExtent();
        boolean deferHdrUiSeed = (MetalFxUpscaling.isSpatialPathActive() || MetalFxTemporalScaling.isActive())
                && hdrPrecomposeEnabled
                && (worldOutput == null || (destination.getWidth(0) == worldOutput.width()
                        && destination.getHeight(0) == worldOutput.height()));
        boolean materialGenerationActive = this.device.isMaterialGenerationActive();
        if (this.signedMetalLabFrame != null && this.signedMetalLabFrame.targets(source.nativeHandle())
                && !this.signedMetalLabFrame.sealed()) {
            // The finite r3 controller admits only the direct native actual-HDR precompose seam.
            // Scaling, deferred UI seed and other readers need separate order proofs.
            if (materialGenerationActive && sourceEncoding == 2 && hdrPrecomposeEnabled
                    && !MetalFxUpscaling.isSpatialPathActive() && !MetalFxTemporalScaling.isActive()) {
                this.signedMetalLabFrame.sealBeforeNativeHdr(sourceEncoding,this.device.hdrOutputMode().nativeValue());
            } else {
                this.signedMetalLabFrame.cancel("UNSUPPORTED_HDR_ROUTE");
            }
        }
        MTLCommandBuffer activeCommandBuffer = commandBuffer();
        if (firstPersonDepth != null && !firstPersonDepth.isClosed()) {
            MetalNativeBridge.metallum_publish_temporal_first_person_depth(
                    activeCommandBuffer.handle(), firstPersonDepth.nativeHandle()
            );
        }
        int result = activeCommandBuffer.encodeHdrUiBackdrop(
                source.nativeHandle(),
                destination.nativeHandle(),
                sceneDepthTexture,
                semanticTexture,
                fence,
                sourceEncoding,
                materialGenerationActive,
                MetalFxUpscaling.isSpatialPathActive(),
                hdrPrecomposeEnabled,
                perceptualScalingEnabled,
                deferHdrUiSeed,
                currentHeadroom,
                hdrConfig.hdrStrength(),
                hdrConfig.bloomStrength()
        );
        this.device.observeSignedMetalLabHdr(source, result > 0 && materialGenerationActive
                && sourceEncoding == 2 && hdrPrecomposeEnabled && !MetalFxUpscaling.isSpatialPathActive()
                && !MetalFxTemporalScaling.isActive()
                && (this.device.hdrOutputMode().nativeValue() == 1 || this.device.hdrOutputMode().nativeValue() == 2));
        if (result == 2 && deferHdrUiSeed) {
            this.pendingUiSeeds.arm(new PendingUiSeed(
                    source,
                    destination,
                    sceneDepthTexture,
                    semanticTexture,
                    sourceEncoding,
                    materialGenerationActive,
                    perceptualScalingEnabled,
                    currentHeadroom,
                    hdrConfig.hdrStrength(),
                    hdrConfig.bloomStrength(),
                    currentSubmitIndex
            ));
        }
        return result;
    }

    boolean materializePendingUiSeedForRead(final MetalGpuTexture texture) {
        PendingUiSeed seed = this.pendingUiSeeds.peek();
        if (seed != null && seed.destination == texture) {
            materializePendingUiSeed();
            return true;
        }
        return false;
    }

    void discardPendingUiSeedForTexture(final MetalGpuTexture texture) {
        PendingUiSeed seed = this.pendingUiSeeds.peek();
        if (seed != null && (seed.source == texture || seed.destination == texture)) {
            // Re-run the ordinary backdrop before a live destination can be
            // destroyed or replaced. This also invalidates the native record.
            materializePendingUiSeed();
        }
    }

    void materializePendingUiSeed() {
        PendingUiSeed seed = this.pendingUiSeeds.peek();
        if (seed == null) {
            return;
        }
        if (seed.submitIndex != currentSubmitIndex
                || seed.source.isClosed()
                || seed.destination.isClosed()) {
            this.pendingUiSeeds.consume(seed);
            throw new IllegalStateException("Deferred HDR UI seed escaped its source submit or texture lifetime");
        }

        endEncoder();
        MTLCommandBuffer activeCommandBuffer = commandBuffer();
        int result = activeCommandBuffer.materializePreparedHdrUiBackdrop(
                seed.source.nativeHandle(),
                seed.destination.nativeHandle(),
                fence
        );
        if (result != 1) {
            // Prepared-state loss is recoverable: rebuild the existing,
            // proven standalone result=2 path with deferral disabled.
            result = activeCommandBuffer.encodeHdrUiBackdrop(
                    seed.source.nativeHandle(),
                    seed.destination.nativeHandle(),
                    seed.sceneDepthTexture,
                    seed.semanticTexture,
                    fence,
                    seed.sourceEncoding,
                    seed.materialGenerationActive,
                    true,
                    true,
                    seed.perceptualScalingEnabled,
                    false,
                    seed.currentHeadroom,
                    seed.hdrStrength,
                    seed.bloomStrength
            );
        }
        if (result <= 0) {
            throw new IllegalStateException("Failed to materialize deferred HDR UI seed: " + result);
        }
        this.pendingUiSeeds.consume(seed);
    }

    boolean encodeCoherentMenuBlur(
            final MetalGpuTexture rawScene,
            final MetalGpuTexture ui,
            final float radius,
            final float currentHeadroom
    ) {
        materializePendingUiSeed();
        if (rawScene == ui
                || rawScene.isClosed()
                || ui.isClosed()
                || !Float.isFinite(radius)
                || radius < 1.0f) {
            return false;
        }
        submitRenderPass();
        prepareTextureForRead(rawScene);
        prepareTextureForRead(ui);
        pendingColorClears.remove(ui);
        pendingDepthClears.remove(ui);
        ui.markContentsDirty();
        endEncoder();
        return commandBuffer().encodeCoherentMenuBlur(
                rawScene.nativeHandle(),
                ui.nativeHandle(),
                fence,
                radius,
                currentHeadroom
        ) == 1;
    }

    boolean encodeSpatialScreenshot(
            final MetalGpuTexture rawScene,
            final MetalGpuTexture ui,
            final MetalGpuTexture destination,
            final float currentHeadroom
    ) {
        if (rawScene == ui
                || rawScene == destination
                || ui == destination
                || rawScene.isClosed()
                || ui.isClosed()
                || destination.isClosed()) {
            return false;
        }
        submitRenderPass();
        prepareTextureForRead(rawScene);
        prepareTextureForRead(ui);
        pendingColorClears.remove(destination);
        pendingDepthClears.remove(destination);
        destination.markContentsDirty();
        endEncoder();
        int sourceEncoding = HdrSceneState.sourceEncoding().nativeValue(
                rawScene.getFormat() == GpuFormat.RGBA16_FLOAT
        );
        return commandBuffer().encodeSpatialScreenshot(
                rawScene.nativeHandle(),
                ui.nativeHandle(),
                destination.nativeHandle(),
                fence,
                sourceEncoding,
                currentHeadroom
        ) == 1;
    }

    @Override
    public void clearColorTexture(final @NonNull GpuTexture colorTexture, final @NonNull Vector4fc clearColor) {
        MetalGpuTexture color = (MetalGpuTexture) colorTexture;
        signedMetalLabOutsideWrite(color, "CLEAR_COLOR_TEXTURE");
        materializePendingUiSeedForRead(color);
        pendingColorClears.put(color, new Vector4f(clearColor));
    }

    @Override
    public void clearColorAndDepthTextures(final @NonNull GpuTexture colorTexture, final @NonNull Vector4fc clearColor, final @NonNull GpuTexture depthTexture, final double clearDepth) {
        MetalGpuTexture color = (MetalGpuTexture) colorTexture;
        MetalGpuTexture depth = (MetalGpuTexture) depthTexture;
        signedMetalLabOutsideWrite(color, "CLEAR_COLOR_AND_DEPTH_COLOR");
        signedMetalLabOutsideWrite(depth, "CLEAR_COLOR_AND_DEPTH_DEPTH");
        materializePendingUiSeedForRead(color);
        pendingColorClears.put(color, new Vector4f(clearColor));
        pendingDepthClears.put(depth, clearDepth);
    }

    @Override
    public void clearColorAndDepthTextures(
            final @NonNull GpuTexture colorTexture,
            final @NonNull Vector4fc clearColor,
            final @NonNull GpuTexture depthTexture,
            final double clearDepth,
            final int regionX,
            final int regionY,
            final int regionWidth,
            final int regionHeight
    ) {
        MetalGpuTexture color = (MetalGpuTexture) colorTexture;
        MetalGpuTexture depth = (MetalGpuTexture) depthTexture;
        signedMetalLabOutsideWrite(color, "CLEAR_COLOR_AND_DEPTH_REGION_COLOR");
        signedMetalLabOutsideWrite(depth, "CLEAR_COLOR_AND_DEPTH_REGION_DEPTH");
        materializePendingUiSeedForRead(color);
        Vector4fc clearColorCopy = new Vector4f(clearColor);
        if (isFullTextureRegion(color, depth, regionX, regionY, regionWidth, regionHeight)) {
            pendingColorClears.put(color, clearColorCopy);
            pendingDepthClears.put(depth, clearDepth);
            return;
        }
        color.markContentsDirty();
        depth.markContentsDirty();
        submitRenderPass();
        endEncoder();
        SceneLinearClearColor.Rgb linearClear = decodeClearRgbIfNeeded(color, clearColorCopy);
        commandBuffer().clearColorDepthTexturesRegion(
                color.nativeHandle(),
                linearClear != null ? linearClear.red() : clearColorCopy.x(),
                linearClear != null ? linearClear.green() : clearColorCopy.y(),
                linearClear != null ? linearClear.blue() : clearColorCopy.z(),
                clearColorCopy.w(),
                depth.nativeHandle(),
                clearDepth,
                regionX,
                regionY,
                regionWidth,
                regionHeight,
                fence
        );
    }

    @Override
    public void clearDepthTexture(final @NonNull GpuTexture depthTexture, final double clearDepth) {
        clearDepthTextureAtSite(depthTexture, clearDepth, this.signedMetalLabPreHandDepthClearTag
                ? "GAME_RENDERER_RENDERLEVEL_PRE_HAND" : "CLEAR_DEPTH_TEXTURE");
    }

    /** Caller metadata only. The original Minecraft CommandEncoder wrapper still issues the
     * ordinary clear; its validation/profiler/backend forwarding remain in place. */
    public void tagSignedMetalLabPreHandDepthClear(boolean active) {
        this.signedMetalLabPreHandDepthClearTag = active;
    }

    private void clearDepthTextureAtSite(final GpuTexture depthTexture, final double clearDepth, String writeSite) {
        if (this.signedMetalLabPreHandDepthClearTag && this.signedMetalLabFrame != null) {
            resolveSignedMetalLabBeforeHand((MetalGpuTexture) depthTexture);
        }
        signedMetalLabOutsideWrite((MetalGpuTexture) depthTexture, writeSite);
        pendingDepthClears.put((MetalGpuTexture) depthTexture, clearDepth);
    }

    /** Only the existing GameRenderer pre-hand hook may finish world coverage. Raster stores
     * and fence update precede resolve; the original wrapper clear/hand/UI order then continues.
     * No new scene/depth/packet resource, commit, wait or in-flight release. */
    private void resolveSignedMetalLabBeforeHand(MetalGpuTexture actualDepth) {
        SignedMetalLabFrame frame = this.signedMetalLabFrame;
        if (frame == null) return;
        if (this.commandBuffer == null || !frame.activeFor(this.commandBuffer.handle())
                || !frame.matchesDepth(actualDepth.nativeHandle()) || !this.device.isMaterialWorldPassActive()
                || !this.device.isMaterialHdrGenerationActive() || HdrSceneState.sourceEncoding().nativeValue() != 2
                || MetalFxUpscaling.isSpatialPathActive() || MetalFxTemporalScaling.isActive()) {
            abandonSignedMetalLabFrame("PRE_HAND_BOUNDARY_CONTRACT"); return;
        }
        submitRenderPass();
        endEncoder();
        if (this.commandBuffer == null || !frame.activeFor(this.commandBuffer.handle())) {
            abandonSignedMetalLabFrame("PRE_HAND_COMMAND_BUFFER_CHANGED"); return;
        }
        try {
            if (frame.sealBeforeNativeHdr(2, this.device.hdrOutputMode().nativeValue())
                    && frame.resolveBeforeHand(this.fence)) {
                // Success MUST detach without cancel: native frame/lease stay encoded and pinned
                // to ordinary completion. Generation owner's attemptedSubmit prevents a restart.
                this.signedMetalLabFrame = null;
                return;
            }
        } catch (RuntimeException revokedSource) {
            frame.cancel("PRE_HAND_RESOLVE_EXCEPTION");
        }
        abandonSignedMetalLabFrame("PRE_HAND_RESOLVE_REFUSED");
    }

    int encodeSodiumLightLegacyPatchBatch(final List<SodiumLightLegacyPatchBatch.Patch> patches) {
        for (int index = 0; index < patches.size(); index++) {
            SodiumLightLegacyPatchBatch.Patch patch = patches.get(index);
            SodiumLightLegacyPatchBatch.writeRecord(
                    this.sodiumLightPatchPacket,
                    index,
                    ((MetalGpuBuffer) patch.geometry()).nativeHandle(),
                    ((MetalGpuBuffer) patch.sidecar()).nativeHandle(),
                    patch.vertexOffset(),
                    patch.vertexCount()
            );
        }
        submitRenderPass();
        // The sidecar upload is normally the active blit encoder. Closing it
        // publishes its fence before the native batch opens one compute encoder.
        endEncoder();
        MemorySegment packet = this.sodiumLightPatchPacket.asSlice(
                0L,
                SodiumLightLegacyPatchBatch.packetBytes(patches.size())
        );
        return commandBuffer().encodeSodiumLightLegacyPatchBatch(packet, patches.size(), fence);
    }

    @Override
    public void writeToBuffer(final GpuBufferSlice destination, final ByteBuffer data) {
        MetalGpuBuffer buffer = (MetalGpuBuffer) destination.buffer();
        int length = data.remaining();
        checkBufferSlice(destination, length);
        if (length == 0) return;

        if (buffer.isDynamic()) {
            orphanWrite(buffer, destination.offset(), data);
            return;
        }

        GpuBufferSlice staging = transientMemory.uploadStaging(data, 4L, GpuBuffer.USAGE_COPY_SRC);
        MetalGpuBuffer stagingBuffer = (MetalGpuBuffer) staging.buffer();

        MTLBlitCommandEncoder blit = blitCommandEncoder();
        blit.copyFromBufferToBuffer(
                stagingBuffer.nativeHandle(),
                staging.offset(),
                buffer.nativeHandle(),
                destination.offset(),
                length
        );
    }

    private void orphanWrite(final MetalGpuBuffer buffer, final long offset, final ByteBuffer data) {
        long size = buffer.allocationSize();
        int dataLength = data.remaining();
        long writeEnd = Math.addExact(offset, dataLength);
        if (offset < 0L || writeEnd > buffer.size()) {
            throw new IndexOutOfBoundsException(
                    "Dynamic buffer write is outside the logical buffer: offset=" + offset
                            + ", length=" + dataLength + ", size=" + buffer.size()
            );
        }
        MemorySegment old = buffer.nativeHandle();
        ByteBuffer previous = buffer.currentStorage();
        MemorySegment fresh = acquireDynamicBacking(size, buffer.resourceOptions());
        try {
            ByteBuffer freshStorage = MetalNativeBridge.nativeByteBufferView(
                    MetalNativeBridge.metallum_get_buffer_contents(fresh), size).order(ByteOrder.nativeOrder());
            copyPreservedDynamicRanges(previous, freshStorage, offset, dataLength, buffer.size());
            freshStorage.put(Math.toIntExact(offset), data, data.position(), dataLength);
            buffer.swapBacking(fresh, freshStorage);
        } catch (RuntimeException | Error failure) {
            // This candidate never reached the buffer or any command encoder.
            // Do not return an unmappable allocation to the pool.
            MetalNativeBridge.metallum_release_object(fresh);
            throw failure;
        }
        recycleDynamicBacking(old, size);
        if (this.workloadTelemetry != null) {
            // Prefix preservation + payload + suffix preservation write every
            // logical byte exactly once; backing alignment padding is untouched.
            this.workloadTelemetry.recordCpuToShared(buffer.size());
        }
    }

    private MemorySegment acquireDynamicBacking(final long size, final long resourceOptions) {
        MemorySegment pooled = this.dynamicBackingPool.take(size);
        if (pooled != null) {
            return pooled;
        }
        MemorySegment handle = MetalNativeBridge.metallum_create_buffer(device.metalDeviceHandle(), size, resourceOptions);
        if (MetalNativeBridge.isNullHandle(handle)) {
            throw new IllegalStateException("Failed to create dynamic backing buffer");
        }
        return handle;
    }

    private void recycleDynamicBacking(final MemorySegment handle, final long size) {
        queueForDestroy(() -> this.dynamicBackingPool.offer(handle, size));
    }

    static void copyPreservedDynamicRanges(
            final ByteBuffer previous,
            final ByteBuffer fresh,
            final long writeOffset,
            final int writeLength,
            final long logicalSize
    ) {
        long writeEnd = Math.addExact(writeOffset, writeLength);
        if (writeOffset < 0L || writeLength < 0 || writeEnd > logicalSize
                || logicalSize > previous.capacity() || logicalSize > fresh.capacity()) {
            throw new IndexOutOfBoundsException("Invalid dynamic buffer preservation range");
        }
        copyDynamicRange(previous, fresh, 0L, writeOffset);
        copyDynamicRange(previous, fresh, writeEnd, logicalSize);
    }

    private static void copyDynamicRange(
            final ByteBuffer source,
            final ByteBuffer destination,
            final long start,
            final long end
    ) {
        if (end <= start) {
            return;
        }
        int intStart = Math.toIntExact(start);
        int intEnd = Math.toIntExact(end);
        ByteBuffer sourceRange = source.duplicate();
        sourceRange.position(intStart);
        sourceRange.limit(intEnd);
        ByteBuffer destinationRange = destination.duplicate();
        destinationRange.position(intStart);
        destinationRange.put(sourceRange);
    }

    @Override
    public void copyToBuffer(final GpuBufferSlice source, final GpuBufferSlice target) {
        checkBufferSlice(source, source.length());
        checkBufferSlice(target, source.length());
        if (source.length() == 0L) return;
        MetalGpuBuffer sourceBuffer = (MetalGpuBuffer) source.buffer();
        MetalGpuBuffer targetBuffer = (MetalGpuBuffer) target.buffer();
        MTLBlitCommandEncoder blit = blitCommandEncoder();
        blit.copyFromBufferToBuffer(
                sourceBuffer.nativeHandle(),
                source.offset(),
                targetBuffer.nativeHandle(),
                target.offset(),
                source.length()
        );
    }

    @Override
    public void writeToTexture(
            final @NonNull GpuTexture destination,
            final @NonNull ByteBuffer source,
            final int mipLevel,
            final int depthOrLayer,
            final int destX,
            final int destY,
            final int width,
            final int height
    ) {
        checkTextureRegion(destination, mipLevel, depthOrLayer, destX, destY, width, height);
        if (width == 0 || height == 0) return;
        MetalGpuTexture metalDst = (MetalGpuTexture) destination;
        int pixelSize = metalDst.pixelSize();
        int rowBytes = Math.multiplyExact(width, pixelSize);
        int bytesPerImage = Math.multiplyExact(rowBytes, height);
        ByteBuffer pixels = textureUploadSource(source, bytesPerImage);
        flushPendingClearForWrite(metalDst);
        GpuBufferSlice slice = transientMemory.uploadStaging(pixels, pixelSize, GpuBuffer.USAGE_COPY_SRC);

        MTLBlitCommandEncoder blit = blitCommandEncoder();
        blit.copyFromBufferToTexture(
                ((MetalGpuBuffer) slice.buffer()).nativeHandle(),
                slice.offset(),
                metalDst.nativeHandle(),
                mipLevel,
                depthOrLayer,
                destX,
                destY,
                width,
                height,
                rowBytes,
                bytesPerImage
        );
    }

    static ByteBuffer textureUploadSource(ByteBuffer source, int byteCount) {
        // The upload starts at position(), and limit() may exclude trailing storage.
        if (byteCount < 0 || byteCount > source.remaining()) {
            throw new IllegalArgumentException("Texture upload needs " + byteCount
                    + " bytes, but only " + source.remaining() + " remain");
        }
        return source.slice(source.position(), byteCount);
    }

    // The frontend can accept negative origins and overflowing end coordinates.
    // Reject them before consuming a pending clear or sending unsigned offsets to Swift.
    static void checkBlitRegion(int columns, int rows, int x, int y, int width, int height) {
        if (x < 0 || y < 0 || width < 0 || height < 0
                || x > columns || y > rows || width > columns - x || height > rows - y) {
            throw new IllegalArgumentException("Copy region outside " + columns + "x" + rows
                    + ": " + x + "," + y + " + " + width + "x" + height);
        }
    }

    private static void checkTextureRegion(GpuTexture texture, int mip, int layer, int x, int y, int width, int height) {
        MetalGpuTexture.checkMipRange(texture.getMipLevels(), mip, 1);
        if (layer < 0 || layer >= texture.getDepthOrLayers()) {
            throw new IllegalArgumentException("Invalid texture layer " + layer);
        }
        checkBlitRegion(Math.max(1, texture.getWidth(mip)), Math.max(1, texture.getHeight(mip)), x, y, width, height);
    }

    static void checkBufferRange(long capacity, long offset, long length) {
        if (offset < 0 || length < 0 || offset > capacity || length > capacity - offset) {
            throw new IllegalArgumentException("Buffer copy range " + offset + "+" + length + " exceeds " + capacity);
        }
    }

    private static void checkBufferSlice(GpuBufferSlice slice, long length) {
        checkBufferRange(slice.buffer().size(), slice.offset(), slice.length());
        checkBufferRange(slice.length(), 0, length);
    }

    @Override
    public void copyBufferToTexture(
            final @NonNull GpuBufferSlice source,
            final int sourceX,
            final int sourceY,
            final int sourceWidth,
            final int sourceHeight,
            final @NonNull GpuTexture destination,
            final int destinationX,
            final int destinationY,
            final int copyWidth,
            final int copyHeight,
            final int mipLevel,
            final int arrayLayer
    ) {
        checkBlitRegion(sourceWidth, sourceHeight, sourceX, sourceY, copyWidth, copyHeight);
        checkTextureRegion(destination, mipLevel, arrayLayer, destinationX, destinationY, copyWidth, copyHeight);
        if (copyWidth == 0 || copyHeight == 0) return;
        int texelSize = destination.getFormat().blockSize();
        long rowBytes = (long) sourceWidth * texelSize;
        long imageBytes = Math.multiplyExact(rowBytes, sourceHeight);
        // Padding after the last copied pixel is not part of the required source slice.
        long skipBytes = (long) sourceY * rowBytes + (long) sourceX * texelSize;
        checkBufferSlice(source, skipBytes + (copyHeight - 1L) * rowBytes + (long) copyWidth * texelSize);

        MetalGpuTexture metalDst = (MetalGpuTexture) destination;
        flushPendingClearForWrite(metalDst);
        MTLBlitCommandEncoder blit = blitCommandEncoder();
        blit.copyFromBufferToTexture(
                ((MetalGpuBuffer) source.buffer()).nativeHandle(),
                source.offset() + skipBytes,
                metalDst.nativeHandle(),
                mipLevel,
                arrayLayer,
                destinationX,
                destinationY,
                copyWidth,
                copyHeight,
                rowBytes,
                imageBytes
        );
    }

    @Override
    public void copyTextureToBuffer(final @NonNull GpuTexture source, final @NonNull GpuBuffer destination, final long offset, final @NonNull Runnable callback, final int mipLevel) {
        copyTextureToBuffer(source, destination, offset, callback, mipLevel, 0, 0, source.getWidth(mipLevel), source.getHeight(mipLevel));
    }

    /** Bounded explicit benchmark diagnostic; preserves actual native FP16 bits, without a wait. */
    public static long copyGiVisualImageProbe(
            final GpuTexture source, final GpuBuffer destination,
            final int x, final int y, final int width, final int height,
            final int rowBytes, final Runnable completion
    ) {
        if (!"1".equals(System.getenv("METALLUM_BENCHMARK"))
                || !"1".equals(System.getenv("METALLUM_GI_VISUAL_IMAGE_PROBE"))) {
            throw new IllegalStateException("GI image readback requires explicit benchmark isolation");
        }
        com.mojang.blaze3d.systems.RenderSystem.assertOnRenderThread();
        if (!(source instanceof MetalGpuTexture texture)
                || !(destination instanceof MetalGpuBuffer buffer)
                || texture.isClosed() || buffer.isClosed()
                || !buffer.hasCpuVisibleStorage()
                || width <= 0 || width > 128 || height <= 0 || height > 128
                || x < 0 || y < 0 || (long) x + width > source.getWidth(0)
                || (long) y + height > source.getHeight(0)
                || rowBytes < width * 8 || rowBytes > 1024 || rowBytes % 256 != 0
                || (long) rowBytes * height > buffer.size()) {
            throw new IllegalArgumentException("Invalid bounded GI FP16 image probe");
        }
        java.util.Objects.requireNonNull(completion, "completion");
        MetalCommandEncoder encoder = MetalDevice.getInstance().createCommandEncoder();
        encoder.submitRenderPass();
        encoder.prepareTextureForRead(texture);
        MTLBlitCommandEncoder blit = encoder.blitCommandEncoder();
        int status = MetalNativeBridge.metallum_gi_visual_image_copy_v1(
                encoder.commandBuffer().handle(), blit.handle(), texture.nativeHandle(), buffer.nativeHandle(),
                x, y, width, height, rowBytes
        );
        if (status != 1) throw new IllegalStateException("Native GI image probe rejected: " + status);
        encoder.queueForDestroy(completion);
        return encoder.currentSubmitIndex;
    }

    @Override
    public void copyTextureToBuffer(
            final @NonNull GpuTexture source,
            final @NonNull GpuBuffer destination,
            final long offset,
            final @NonNull Runnable callback,
            final int mipLevel,
            final int x,
            final int y,
            final int width,
            final int height
    ) {
        checkTextureRegion(source, mipLevel, 0, x, y, width, height);
        int rowBytes = Math.multiplyExact(width, source.getFormat().blockSize());
        int bytesPerImage = Math.multiplyExact(rowBytes, height);
        checkBufferRange(destination.size(), offset, bytesPerImage);
        if (bytesPerImage == 0) {
            if (callback != null) queueForDestroy(callback);
            return;
        }
        MetalGpuTexture texture = (MetalGpuTexture) source;
        prepareTextureForRead(texture);
        MetalGpuBuffer buffer = (MetalGpuBuffer) destination;

        MTLBlitCommandEncoder blit = blitCommandEncoder();
        blit.copyFromTextureToBuffer(
                texture.nativeHandle(),
                buffer.nativeHandle(),
                offset,
                mipLevel,
                0,
                x,
                y,
                width,
                height,
                rowBytes,
                bytesPerImage
        );
        queueForDestroy(callback);
    }

    @Override
    public void copyTextureToTexture(
            final @NonNull GpuTexture source,
            final @NonNull GpuTexture destination,
            final int mipLevel,
            final int destX,
            final int destY,
            final int sourceX,
            final int sourceY,
            final int width,
            final int height
    ) {
        checkTextureRegion(source, mipLevel, 0, sourceX, sourceY, width, height);
        checkTextureRegion(destination, mipLevel, 0, destX, destY, width, height);
        if (width == 0 || height == 0) return;
        MetalGpuTexture srcTexture = (MetalGpuTexture) source;
        MetalGpuTexture dstTexture = (MetalGpuTexture) destination;
        prepareTextureForRead(srcTexture);
        flushPendingClearForWrite(dstTexture);
        MTLBlitCommandEncoder blit = blitCommandEncoder();
        blit.copyFromTextureToTexture(
                srcTexture.nativeHandle(),
                dstTexture.nativeHandle(),
                mipLevel,
                0L,
                sourceX,
                sourceY,
                0L,
                destX,
                destY,
                width,
                height
        );
    }

    /** Slice-aware texture copy used only for immutable entity texture-array generation uploads. */
    void copyTextureToTextureSlice(final GpuTexture source, final GpuTexture destination,
            final int mipLevel, final int sourceSlice, final int destinationSlice) {
        if (mipLevel < 0 || mipLevel >= source.getMipLevels() || mipLevel >= destination.getMipLevels()
                || source.getWidth(mipLevel) != destination.getWidth(mipLevel)
                || source.getHeight(mipLevel) != destination.getHeight(mipLevel)) {
            throw new IllegalArgumentException("texture-array copy source/destination shape mismatch");
        }
        copyTextureToTextureSlice(source, destination, mipLevel, sourceSlice, destinationSlice,
                source.getWidth(mipLevel), source.getHeight(mipLevel));
    }

    /** Copies a logical layer from the top-left of either a native image or an older padded array. */
    void copyTextureToTextureSlice(final GpuTexture source, final GpuTexture destination,
            final int mipLevel, final int sourceSlice, final int destinationSlice, final int width, final int height) {
        if (mipLevel < 0 || mipLevel >= source.getMipLevels() || mipLevel >= destination.getMipLevels()
                || sourceSlice < 0 || sourceSlice >= source.getDepthOrLayers()
                || destinationSlice < 0 || destinationSlice >= destination.getDepthOrLayers()
                || source.getFormat() != destination.getFormat() || width <= 0 || height <= 0
                || width > source.getWidth(mipLevel) || width > destination.getWidth(mipLevel)
                || height > source.getHeight(mipLevel) || height > destination.getHeight(mipLevel)) {
            throw new IllegalArgumentException("texture-array copy extent or slice is outside the texture");
        }
        MetalGpuTexture srcTexture = (MetalGpuTexture) source;
        MetalGpuTexture dstTexture = (MetalGpuTexture) destination;
        prepareTextureForRead(srcTexture);
        flushPendingClearForWrite(dstTexture);
        MTLBlitCommandEncoder blit = blitCommandEncoder();
        blit.copyFromTextureToTexture(srcTexture.nativeHandle(), dstTexture.nativeHandle(), mipLevel,
                sourceSlice, 0L, 0L, destinationSlice, 0L, 0L, width, height);
    }

    @Override
    public @NonNull GpuFence createFence() {
        return new MetalFence(this, currentSubmitIndex);
    }

    void queueForDestroy(final Runnable destroyAction) {
        destroyQueue.add(destroyAction);
    }

    GpuBufferSlice snapshotSodiumIndexedIndirectCommands(
            final MetalGpuBuffer source,
            final long sourceOffset,
            final long byteLength
    ) {
        long sourceEnd = Math.addExact(sourceOffset, byteLength);
        if (!source.hasCpuVisibleStorage()
                || sourceOffset < 0L
                || byteLength <= 0L
                || sourceEnd > source.size()) {
            throw new IllegalArgumentException("Invalid CPU-visible Sodium indexed-indirect command range");
        }

        return snapshotSodiumIndexedIndirectCommands(source.sliceStorage(sourceOffset, byteLength));
    }

    GpuBufferSlice snapshotSodiumIndexedIndirectCommands(final ByteBuffer commands) {
        int byteLength = commands.remaining();
        if (byteLength <= 0) {
            throw new IllegalArgumentException("Sodium indexed-indirect snapshot cannot be empty");
        }
        SodiumIndexedIndirectSnapshotArena arena = sodiumIndexedIndirectSnapshots[
                (int) (currentSubmitIndex % MAX_SUBMITS_IN_FLIGHT)
        ];
        GpuBufferSlice snapshot = arena.allocate(device, currentSubmitIndex, byteLength);
        writeToBuffer(snapshot, commands);
        return snapshot;
    }

    /** Called once before Sodium snapshots each complete layer, including offscreen passes. */
    public void prepareSodiumTerrainLayer(boolean solid, boolean cutout) {
        if (!JOIN_TERRAIN) return;
        // Tile lighting manages its own shared encoder. Ordinary terrain can
        // still join when this group is ineligible for the tile path.
        boolean scene = (solid || cutout) && !SparseSolidMissCapture.active()
                && device.isAdvancedLightingWorldPassActive()
                && !HalfDiffuseRenderer.capturing() && !SunShadowRenderer.isRendering()
                && !PlanarReflectionRenderer.isRendering() && WaterReducedReflectionRenderer.activeTarget() == null
                && !com.metallum.client.metal.render.bridge.SignedMetalLabNative.requested();
        joiningCutout = scene && cutout && solidDrawnOnEncoder && currentEncoder instanceof MTLRenderCommandEncoder;
        trackingSolid = scene && solid;
        solidDrawnOnEncoder = false;
    }

    void preparedSodiumDrawEncoded() {
        if (!JOIN_TERRAIN) return;
        if (trackingSolid) solidDrawnOnEncoder = true;
        if (joiningCutout) {
            // endEncoder clears this flag on every intervening pass boundary.
            com.metallum.client.benchmark.TerrainBatchVolume.recordTerrainJoin();
            joiningCutout = false;
        }
    }

    boolean ownsJoinedSnapshot(MetalGpuBuffer buffer) {
        if (!JOIN_TERRAIN) return false;
        var ring = joinedSnapshots[(int) (currentSubmitIndex % MAX_SUBMITS_IN_FLIGHT)];
        return ring != null && ring.submitIndex == currentSubmitIndex && ring.buffers.contains(buffer);
    }

    public GpuBufferSlice snapshotSodiumIndexedIndirectCommands(
            final long sourceAddress,
            final int byteLength
    ) {
        if (sourceAddress == org.lwjgl.system.MemoryUtil.NULL || byteLength <= 0) {
            throw new IllegalArgumentException("Sodium indexed-indirect snapshot cannot be empty");
        }
        if (joiningCutout
                || (SparseSolidMissCapture.TILED && renderSparseMiss != null && SparseSolidMissCapture.active())) {
            int slot = (int) (currentSubmitIndex % MAX_SUBMITS_IN_FLIGHT);
            if (joinedSnapshots[slot] == null) joinedSnapshots[slot] = new SodiumIndexedIndirectSnapshotArena(true);
            var arena = joinedSnapshots[slot];
            var snapshot = arena.allocate(device, currentSubmitIndex, byteLength);
            var target = ((MetalGpuBuffer) snapshot.buffer()).sliceStorage(snapshot.offset(), byteLength);
            org.lwjgl.system.MemoryUtil.memCopy(sourceAddress, org.lwjgl.system.MemoryUtil.memAddress(target), byteLength);
            if (this.workloadTelemetry != null) {
                com.metallum.client.benchmark.TerrainBatchVolume.recordJoinedSnapshot(sourceAddress, byteLength,
                        snapshot.offset() + byteLength, snapshot.buffer().size(), arena.currentBufferIndex != 0);
                this.workloadTelemetry.recordCpuToShared(byteLength);
            }
            return snapshot;
        }
        SodiumIndexedIndirectSnapshotArena arena = sodiumIndexedIndirectSnapshots[
                (int) (currentSubmitIndex % MAX_SUBMITS_IN_FLIGHT)
        ];
        GpuBufferSlice snapshot = arena.allocate(device, currentSubmitIndex, byteLength);
        if (this.workloadTelemetry != null) {
            com.metallum.client.benchmark.TerrainBatchVolume.record(sourceAddress, byteLength, SunShadowRenderer.isRendering());
        }
        GpuBufferSlice staging = transientMemory.uploadStagingFromAddress(
                sourceAddress,
                byteLength,
                Integer.BYTES,
                GpuBuffer.USAGE_COPY_SRC
        );
        MetalGpuBuffer stagingBuffer = (MetalGpuBuffer) staging.buffer();
        MTLBlitCommandEncoder blit = blitCommandEncoder();
        blit.copyFromBufferToBuffer(
                stagingBuffer.nativeHandle(),
                staging.offset(),
                ((MetalGpuBuffer) snapshot.buffer()).nativeHandle(),
                snapshot.offset(),
                byteLength
        );
        return snapshot;
    }

    boolean awaitSubmitCompletion(final long submitIndex, final long timeoutMs) {
        if (submitIndex == currentSubmitIndex) {
            throw new IllegalStateException("Cannot wait on a fence for the current submit");
        }
        for (InFlight f : inFlight) {
            if (f != null && f.index == submitIndex) {
                boolean completed = MetalNativeBridge.metallum_semaphore_wait(
                        f.completedSemaphore, Math.max(timeoutMs, 0L)) == 0;
                if (completed) this.completedSubmitIndex = Math.max(this.completedSubmitIndex, submitIndex);
                return completed;
            }
        }
        this.completedSubmitIndex = Math.max(this.completedSubmitIndex, submitIndex);
        return true;
    }

    long completedSubmitIndex() {
        return this.completedSubmitIndex;
    }

    void close() {
        submitRenderPass();
        materializePendingUiSeed();
        this.device.syncColorGradingOnRenderThread();
        endEncoder();
        this.frameInterpolationCommitBoundary.close();
        for (int slot = 0; slot < inFlight.length; slot++) {
            InFlight f = inFlight[slot];
            if (f != null) {
                f.buffer.close();
                inFlight[slot] = null;
            }
        }
        releaseSubmitSemaphores();
        if (commandBuffer != null) {
            commandBuffer.close();
            commandBuffer = null;
        }
        for (var snapshots : joinedSnapshots) {
            if (snapshots != null) snapshots.close();
        }
        for (SodiumIndexedIndirectSnapshotArena arena : sodiumIndexedIndirectSnapshots) {
            arena.close();
        }
        transientMemory.close();
        resourceBindingPacket.close();
        sodiumLightPatchPacketArena.close();
        device.queueResourceRelease(fence);
        destroyQueue.close();
        dynamicBackingPool.drain();
    }

    void waitForSubmittedGpuWork() {
        waitForSubmittedGpuWork(Long.MAX_VALUE);
    }

    boolean waitForSubmittedGpuWork(final long timeoutMs) {
        if (commandBuffer != null || currentRenderPass != null || currentEncoder != null) {
            submit();
        } else {
            endEncoder();
        }
        long latestSubmit = currentSubmitIndex - 1L;
        return latestSubmit < MAX_SUBMITS_IN_FLIGHT
                || awaitSubmitCompletion(latestSubmit, timeoutMs);
    }

    void waitForPreviouslySubmittedGpuWork() {
        long latestSubmit = currentSubmitIndex - 1L;
        if (latestSubmit >= MAX_SUBMITS_IN_FLIGHT) {
            awaitSubmitCompletion(latestSubmit, Long.MAX_VALUE);
        }
    }

    boolean hasActiveRenderPass() {
        return this.currentRenderPass != null;
    }

    long currentSubmitIndex() {
        return this.currentSubmitIndex;
    }

    void captureLodDepth(GpuTexture destination, @Nullable GpuTextureView view, @Nullable GpuBufferSlice slice) {
        clearLodDepth();
        if (!(view instanceof MetalGpuTextureView depth) || depth.isClosed() || depth.texture() == destination
                || depth.texture().getFormat() != GpuFormat.D32_FLOAT
                || slice == null || slice.length() != 88 || !(slice.buffer() instanceof MetalGpuBuffer buffer)
                || buffer.isClosed()) return;
        lodDestination = destination;
        lodDepth = depth;
        lodProjection = buffer;
        lodBacking = buffer.nativeHandle();
        lodOffset = slice.offset();
        lodSubmit = currentSubmitIndex();
    }

    private void clearLodDepth() {
        lodSubmit = Long.MIN_VALUE;
        lodDestination = null;
        lodDepth = null;
        lodProjection = null;
        lodBacking = MemorySegment.NULL;
    }

    private boolean hasLodDepth(GpuTexture depth) {
        return lodSubmit == currentSubmitIndex() && lodDestination == depth
                && lodDepth != null && lodProjection != null
                && !lodDepth.isClosed() && !lodDepth.texture().isClosed() && !lodProjection.isClosed()
                && lodProjection.nativeHandle().address() == lodBacking.address();
    }

    private boolean matchesLodDepth(GpuTexture depth) {
        return hasLodDepth(depth) && lodDepth.baseMipLevel() == 0
                && lodDepth.texture().getWidth(0) == depth.getWidth(0)
                && lodDepth.texture().getHeight(0) == depth.getHeight(0);
    }

    boolean bindCloudLod(MTLRenderCommandEncoder encoder, GpuTexture depth) {
        if (!matchesLodDepth(depth)) return false;
        encoder.setTexture(lodDepth.nativeHandle(), DistantCloudDepth.TEXTURE, MetalCompiledRenderPipeline.STAGE_FRAGMENT);
        encoder.setBuffer(lodBacking, lodOffset, DistantCloudDepth.BUFFER, MetalCompiledRenderPipeline.STAGE_FRAGMENT);
        return true;
    }

    int encodeTemporalDiagnostics(
            final MetalGpuTexture depth,
            final TemporalDiagnosticResources.Pair outputs
    ) {
        submitRenderPass();
        endEncoder();
        java.lang.foreign.MemorySegment classificationHandle = outputs.classification() != null
                ? outputs.classification().nativeHandle()
                : java.lang.foreign.MemorySegment.NULL;
        java.lang.foreign.MemorySegment reactiveHandle = outputs.reactive() != null
                ? outputs.reactive().nativeHandle()
                : java.lang.foreign.MemorySegment.NULL;
        boolean useLod = hasLodDepth(depth);
        int status = commandBuffer().encodeTemporalDiagnostics(
                depth.nativeHandle(),
                outputs.motion().nativeHandle(),
                reactiveHandle,
                classificationHandle,
                this.device.materialReactiveAvailableForCurrentSubmit(),
                this.fence,
                useLod ? lodDepth.nativeHandle() : MemorySegment.NULL,
                useLod ? lodBacking : MemorySegment.NULL,
                useLod ? lodOffset : 0L
        );
        clearLodDepth();
        if (status == 1) {
            outputs.motion().markContentsDirty();
            if (outputs.reactive() != null) {
                outputs.reactive().markContentsDirty();
            }
            if (outputs.classification() != null) {
                outputs.classification().markContentsDirty();
            }
        }
        return status;
    }

    int encodeEntityVelocityReplay(
            final MetalGpuTexture depth,
            final TemporalDiagnosticResources.Pair outputs,
            final java.lang.foreign.MemorySegment packetsBuffer,
            final int packetCount
    ) {
        if (packetCount <= 0 || packetsBuffer == null || outputs.reactive() == null) {
            return 0;
        }
        submitRenderPass();
        endEncoder();
        java.lang.foreign.MemorySegment classificationHandle = outputs.classification() != null
                ? outputs.classification().nativeHandle()
                : java.lang.foreign.MemorySegment.NULL;
        return commandBuffer().encodeEntityVelocityReplay(
                depth.nativeHandle(),
                outputs.motion().nativeHandle(),
                outputs.reactive().nativeHandle(),
                classificationHandle,
                packetsBuffer,
                packetCount
        );
    }

    int encodeAdvancedLighting(
            final AdvancedLightingGpuResources resources,
            final AdvancedLightingGpuResources.FrameUpload upload
    ) {
        submitRenderPass();
        endEncoder();
        return resources.uploadAndBuild(commandBuffer(), upload);
    }

    int encodeVoxelOccupancy(
            final VoxelOccupancyGpuResources resources,
            final VoxelOccupancyGpuResources.FrameUpload upload
    ) {
        submitRenderPass();
        endEncoder();
        return resources.upload(commandBuffer(), upload);
    }

    int encodeGiDirectSource(
            final GiDirectSourceCoordinator coordinator,
            final GiSemanticDirectFieldView field,
            final EnvironmentDescriptor environment,
            final long tick
    ) {
        submitRenderPass();
        endEncoder();
        return coordinator.encodeFrame(
                commandBuffer().handle(),
                this.fence,
                field,
                environment,
                AdvancedLightRegistry.global(),
                tick
        );
    }

    int encodeGiDirectSource(
            final GiDirectSourceCoordinator coordinator,
            final GiSemanticDirectFieldView field,
            final EnvironmentDescriptor environment,
            final GiDynamicSourceSnapshot dynamicSources,
            final long sourceTick
    ) {
        submitRenderPass();
        endEncoder();
        return coordinator.encodeFrame(
                commandBuffer().handle(),
                this.fence,
                field,
                environment,
                AdvancedLightRegistry.global(),
                dynamicSources,
                sourceTick
        );
    }

    int encodeGiLive(
            final GiLiveCoordinator coordinator,
            final GiSemanticTransportFieldView field,
            final GiDynamicSourceSnapshot dynamicSources,
            final EnvironmentDescriptor environment,
            final long sourceTick,
            final long submitIndex
    ) {
        submitRenderPass();
        endEncoder();
        int inFlightSlot = (int) (submitIndex % GiLiveLayout.IN_FLIGHT_SLOTS);
        return coordinator.observeAndEncode(
                commandBuffer().handle(), this.fence, inFlightSlot,
                field, dynamicSources, environment, AdvancedLightRegistry.global(),
                sourceTick, submitIndex
        );
    }

    int encodeGiTransport(
            final GiTransportCoordinator coordinator,
            final GiSemanticTransportFieldView field,
            final GiDirectSourceCoordinator.TransportSource source,
            final long frameIndex
    ) {
        submitRenderPass();
        endEncoder();
        return coordinator.encodeFrame(
                commandBuffer().handle(),
                this.fence,
                field,
                source,
                frameIndex
        );
    }

    int encodeVoxelDebugChecksum(
            final VoxelOccupancyGpuResources resources,
            final int level,
            final int slot
    ) {
        submitRenderPass();
        endEncoder();
        return resources.encodeDebugChecksum(commandBuffer(), level, slot);
    }

    int encodeDynamicVoxelShadow(
            final DynamicVoxelShadowGpuResources resources,
            final VoxelOccupancyGpuResources voxels,
            final MetalGpuBuffer atlas,
            final DynamicVoxelShadowGpuResources.FrameUpload upload
    ) {
        submitRenderPass();
        endEncoder();
        return resources.encode(commandBuffer(), voxels, atlas, this.fence, upload);
    }

    boolean encodeWaterHiZ(MemorySegment workspace, MetalGpuTexture receiver, MetalGpuTexture color,
                            MetalGpuTexture depth, MemorySegment view, int viewBytes,
                            boolean resolveOpaque, boolean waterVisible, boolean glassVisible,
                            MemorySegment directory, MemorySegment arena,
                            MetalGpuTextureView blocks, MetalGpuTextureView chests, MemorySegment models,
                            MetalGpuTexture modelTextures, MetalGpuSampler modelSampler,
                            @Nullable SunShadowGpuResources environment) {
        submitRenderPass();
        prepareTextureForRead(receiver);
        prepareTextureForRead(color);
        prepareTextureForRead(depth);
        if (blocks != null && blocks.texture() instanceof MetalGpuTexture texture) prepareTextureForRead(texture);
        if (chests != null && chests != blocks && chests.texture() instanceof MetalGpuTexture texture) prepareTextureForRead(texture);
        if (modelTextures != null) prepareTextureForRead(modelTextures);
        endEncoder();
        boolean useLod = matchesLodDepth(depth);
        return MetalNativeBridge.metallum_reflection_hiz_encode_v7(workspace, commandBuffer().handle(),
                receiver.nativeHandle(), color.nativeHandle(), depth.nativeHandle(), this.fence,
                view, viewBytes, MetalGpuTiming.isEnabled() ? 1 : 0,
                (resolveOpaque ? 1 : 0) | (waterVisible ? 2 : 0) | (glassVisible ? 4 : 0), directory, arena,
                blocks == null ? MemorySegment.NULL : blocks.nativeHandle(),
                chests == null ? MemorySegment.NULL : chests.nativeHandle(), models,
                modelTextures == null ? MemorySegment.NULL : modelTextures.nativeHandle(),
                modelSampler == null ? MemorySegment.NULL : modelSampler.nativeHandle(),
                environment == null ? MemorySegment.NULL : environment.environmentBuffer().nativeHandle(),
                environment == null ? 0 : environment.environmentOffset(currentSubmitIndex()),
                environment == null ? MemorySegment.NULL : environment.cascadeDepth(0).nativeHandle(),
                environment == null ? MemorySegment.NULL : environment.cascadeDepth(1).nativeHandle(),
                environment == null ? MemorySegment.NULL : environment.cascadeDepth(2).nativeHandle(),
                environment == null ? MemorySegment.NULL : environment.comparisonSampler().nativeHandle(),
                useLod ? lodDepth.nativeHandle() : MemorySegment.NULL,
                useLod ? lodBacking : MemorySegment.NULL,
                useLod ? lodOffset : 0L,
                (useLod ? device.reflectionFog() : device.inactiveColorSample()).nativeHandle()) == 1;
    }

    void setGpuTimingStage(final MetalGpuTimingStage stage) {
        MetalGpuTimingStage next = stage == null ? MetalGpuTimingStage.NONE : stage;
        if (this.gpuTimingStage == next) {
            return;
        }
        submitRenderPass();
        endEncoder();
        this.gpuTimingStage = next;
    }

    void selectOpaqueTerrainTiming(boolean cutout) {
        if (!MetalGpuTiming.isEnabled()
                || (this.gpuTimingStage != MetalGpuTimingStage.WORLD_OPAQUE
                && this.gpuTimingStage != MetalGpuTimingStage.WORLD_CUTOUT)) return;
        MetalGpuTimingStage next = cutout ? MetalGpuTimingStage.WORLD_CUTOUT : MetalGpuTimingStage.WORLD_OPAQUE;
        if (this.gpuTimingStage == next) return;
        endEncoder();
        if (currentRenderPass != null) currentRenderPass.invalidateEncoderState();
        this.gpuTimingStage = next;
    }

    MetalGpuTimingStage gpuTimingStage() {
        return this.gpuTimingStage;
    }

    @Override
    public void writeTimestamp(final @NonNull GpuQueryPool pool, final int index) {
        if (pool instanceof MetalGpuQueryPool metalPool && index >= 0 && index < pool.size()) {
            metalPool.setValue(index, device.getTimestampNow());
        }
    }

    private void signedMetalLabOutsideWrite(final MetalGpuTexture texture, String writeSite) {
        if (this.signedMetalLabFrame != null) this.signedMetalLabFrame.outsideWrite(texture.nativeHandle(), writeSite);
    }

    private void flushPendingClearForWrite(final MetalGpuTexture texture) {
        signedMetalLabOutsideWrite(texture, "FLUSH_PENDING_CLEAR_FOR_WRITE");
        materializePendingUiSeedForRead(texture);
        flushPendingClear(texture);
        texture.markContentsDirty();
    }

    boolean prepareTextureForRead(final MetalGpuTexture texture) {
        if (this.signedMetalLabFrame != null && this.signedMetalLabFrame.targets(texture.nativeHandle())) {
            // Generic raster/copy/read paths are outside the native HDR correction seam.
            this.signedMetalLabFrame.cancel("SCENE_READ_BEFORE_HDR");
        }
        boolean restartedEncoder = materializePendingUiSeedForRead(texture);
        flushPendingClear(texture);
        return restartedEncoder;
    }

    void flushPendingClear(final MetalGpuTexture texture) {
        materializePendingUiSeedForRead(texture);
        Vector4fc colorClear = pendingColorClears.remove(texture);
        Double depthClear = pendingDepthClears.remove(texture);
        if (colorClear == null && depthClear == null) {
            return;
        }

        SceneLinearClearColor.Rgb linearClear = decodeClearRgbIfNeeded(texture, colorClear);
        if (texture.clearIsRedundant(colorClear, depthClear, linearClear != null)) {
            return;
        }

        endEncoder();
        MTLRenderCommandEncoder encoder = commandBuffer().makeRenderCommandEncoder(
                colorClear != null ? texture.nativeHandle() : null,
                null,
                depthClear != null ? texture.nativeHandle() : null,
                1.0, 1.0,
                colorClear != null ? 1 : 0,
                linearClear != null ? linearClear.red() : colorClear != null ? colorClear.x() : 0.0F,
                linearClear != null ? linearClear.green() : colorClear != null ? colorClear.y() : 0.0F,
                linearClear != null ? linearClear.blue() : colorClear != null ? colorClear.z() : 0.0F,
                colorClear != null ? colorClear.w() : 0.0F,
                0,
                depthClear != null ? 1 : 0,
                depthClear != null ? depthClear : 1.0,
                this.gpuTimingStage.nativeId()
        );
        encoder.waitForFence(fence, MTLRenderStages.VertexAndFragment);
        currentEncoder = encoder;
        texture.recordMaterializedClear(colorClear, depthClear, linearClear != null);
    }

    private SceneLinearClearColor.Rgb decodeClearRgbIfNeeded(
            final MetalGpuTexture texture,
            @Nullable final Vector4fc clearColor
    ) {
        if (clearColor == null || !SceneLinearClearColor.shouldDecode(
                texture.getFormat() == GpuFormat.RGBA16_FLOAT,
                texture.hasSceneColorClearRole(),
                this.device.isMaterialWorldPassActive(),
                this.device.isLegacyHdrSceneLinearGenerationActive()
        )) {
            return null;
        }
        return SceneLinearClearColor.extendedSrgbToLinear(
                clearColor.x(),
                clearColor.y(),
                clearColor.z()
        );
    }

    private static boolean isFullTextureView(final GpuTextureView textureView) {
        return textureView.baseMipLevel() == 0
                && textureView.mipLevels() >= textureView.texture().getMipLevels()
                && textureView.texture().getDepthOrLayers() == 1;
    }

    private static boolean isFullTextureRegion(
            final MetalGpuTexture color,
            final MetalGpuTexture depth,
            final int x,
            final int y,
            final int width,
            final int height
    ) {
        return x == 0
                && y == 0
                && width == color.getWidth(0)
                && height == color.getHeight(0)
                && width == depth.getWidth(0)
                && height == depth.getHeight(0);
    }

    static boolean canFusePendingUiSeed(
            final boolean exactDestination,
            final boolean fullTextureView,
            final int viewportWidth,
            final int viewportHeight,
            final int destinationWidth,
            final int destinationHeight,
            final boolean clearColorEnabled,
            final boolean semanticOutput,
            final long pendingSubmitIndex,
            final long activeSubmitIndex
    ) {
        return pendingSubmitIndex == activeSubmitIndex
                && exactDestination
                && fullTextureView
                && viewportWidth == destinationWidth
                && viewportHeight == destinationHeight
                && !clearColorEnabled
                && !semanticOutput;
    }

    static final class PendingUiSeedState<T> {
        @Nullable
        private T value;

        void arm(final T next) {
            if (next == null || this.value != null) {
                throw new IllegalStateException("Pending UI seed must be resolved before re-arming");
            }
            this.value = next;
        }

        @Nullable
        T peek() {
            return this.value;
        }

        boolean consume(final T expected) {
            if (expected == null || this.value != expected) {
                return false;
            }
            this.value = null;
            return true;
        }

        boolean isPending() {
            return this.value != null;
        }
    }

    private record PendingUiSeed(
            MetalGpuTexture source,
            MetalGpuTexture destination,
            MemorySegment sceneDepthTexture,
            MemorySegment semanticTexture,
            int sourceEncoding,
            boolean materialGenerationActive,
            boolean perceptualScalingEnabled,
            float currentHeadroom,
            float hdrStrength,
            float bloomStrength,
            long submitIndex
    ) {
        boolean canFuse(
                final MetalGpuTextureView colorTextureView,
                final int viewportWidth,
                final int viewportHeight,
                final boolean clearColorEnabled,
                final boolean semanticOutput,
                final long activeSubmitIndex
        ) {
            return canFusePendingUiSeed(
                    colorTextureView.texture() == destination,
                    isFullTextureView(colorTextureView),
                    viewportWidth,
                    viewportHeight,
                    destination.getWidth(0),
                    destination.getHeight(0),
                    clearColorEnabled,
                    semanticOutput,
                    submitIndex,
                    activeSubmitIndex
            );
        }
    }

    private record InFlight(long index, MTLCommandBuffer buffer, MemorySegment completedSemaphore) {
    }

    /**
     * Command bytes are immutable from the point of view of an encoded indirect draw. A
     * single frame can therefore not reuse offset zero: later writes would otherwise change
     * every earlier GPU indirect draw before the command buffer executes. The arena allocates
     * monotonically within one submit and resets only after the matching in-flight slot has
     * been waited before reuse by {@link MetalCommandEncoder#submit()}.
     */
    private static final class SodiumIndexedIndirectSnapshotArena {
        // One mapped arena covers only joined snapshots. Keep the original
        // 1 MiB first allocation for the private all-layer arena.
        private static final long MAPPED_INITIAL_BYTES = 64L * 1024L;
        private static final long PRIVATE_INITIAL_BYTES = 1024L * 1024L;
        private final List<MetalGpuBuffer> buffers = new ArrayList<>();
        private final boolean mapped;
        private long submitIndex = Long.MIN_VALUE;
        private int currentBufferIndex;
        private long cursor;

        SodiumIndexedIndirectSnapshotArena() {
            this(false);
        }

        SodiumIndexedIndirectSnapshotArena(boolean mapped) {
            this.mapped = mapped;
        }

        GpuBufferSlice allocate(
                final MetalDevice device,
                final long requestedSubmitIndex,
                final long byteLength
        ) {
            if (submitIndex != requestedSubmitIndex) {
                resetForCompletedSubmit();
                submitIndex = requestedSubmitIndex;
            }

            while (true) {
                MetalGpuBuffer current = currentBuffer(device, byteLength);
                long offset = align(cursor, Integer.BYTES);
                if (offset <= current.size() && byteLength <= current.size() - offset) {
                    cursor = offset + byteLength;
                    return new GpuBufferSlice(current, offset, byteLength);
                }
                currentBufferIndex++;
                cursor = 0L;
            }
        }

        private MetalGpuBuffer currentBuffer(final MetalDevice device, final long minimumSize) {
            if (currentBufferIndex < buffers.size()) {
                return buffers.get(currentBufferIndex);
            }
            long capacity = Math.max(mapped ? MAPPED_INITIAL_BYTES : PRIVATE_INITIAL_BYTES, minimumSize);
            if (!buffers.isEmpty()) {
                long previous = buffers.getLast().size();
                if (previous <= Long.MAX_VALUE / 2L) capacity = Math.max(capacity, previous * 2L);
            }
            MetalGpuBuffer created = new MetalGpuBuffer(
                    device,
                    GpuBuffer.USAGE_COPY_DST | GpuBuffer.USAGE_INDEX | (mapped ? GpuBuffer.USAGE_MAP_WRITE : 0),
                    capacity
            );
            buffers.add(created);
            return created;
        }

        private void resetForCompletedSubmit() {
            if (buffers.size() > 1) {
                MetalGpuBuffer largest = buffers.getFirst();
                for (MetalGpuBuffer buffer : buffers) {
                    if (buffer.size() > largest.size()) {
                        largest = buffer;
                    }
                }
                for (MetalGpuBuffer buffer : buffers) {
                    if (buffer != largest) {
                        buffer.close();
                    }
                }
                buffers.clear();
                buffers.add(largest);
            }
            currentBufferIndex = 0;
            cursor = 0L;
        }

        private static long align(final long value, final long alignment) {
            return Math.addExact(value, alignment - 1L) & -alignment;
        }

        void close() {
            for (MetalGpuBuffer buffer : buffers) {
                buffer.close();
            }
            buffers.clear();
            submitIndex = Long.MIN_VALUE;
            currentBufferIndex = 0;
            cursor = 0L;
        }
    }
}
