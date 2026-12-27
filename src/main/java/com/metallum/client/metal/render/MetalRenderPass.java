package com.metallum.client.metal.render;

import com.metallum.client.gi.receiver.CompactPositionCarrierSafety;
import com.metallum.client.gi.receiver.GiReceiverRuntime;
import com.metallum.client.hdr.SceneLinearClearColor;
import com.metallum.client.lighting.reflection.VertexReflectionExperiment;
import com.metallum.client.metal.render.bridge.MetalNativeBridge;
import com.metallum.client.metal.render.mtl.*;
import com.metallum.client.compat.sodium.SodiumLightSidecar;
import com.metallum.client.compat.sodium.SodiumLightSidecarPacking;
import com.metallum.client.renderer.terrain.TerrainIndirectDrawAccess;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.GpuQueryPool;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderPassBackend;
import com.mojang.blaze3d.systems.ScissorState;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTextureView;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.SharedConstants;
import org.joml.Vector4fc;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.lwjgl.PointerBuffer;
import org.lwjgl.vulkan.VkDrawIndexedIndirectCommand;
import org.lwjgl.vulkan.VkDrawIndirectCommand;

import java.lang.foreign.MemorySegment;
import java.nio.IntBuffer;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

@Environment(EnvType.CLIENT)
final class MetalRenderPass implements RenderPassBackend, TerrainIndirectDrawAccess {
    static final boolean VALIDATION = SharedConstants.IS_RUNNING_IN_IDE;
    static final int MAX_VERTEX_BUFFERS = RenderPass.MAX_VERTEX_BUFFERS;
    private final MetalDevice device;
    private final MetalCommandEncoder commandEncoder;
    private final GpuTextureView colorTexture;
    @Nullable
    private final GpuTextureView depthTexture;
    private final RenderPass.RenderArea renderArea;
    @Nullable
    private Vector4fc clearColor;
    private boolean clearDepthEnabled;
    private final double clearDepthValue;
    private final ScissorState scissorState = new ScissorState();
    private final GpuBufferSlice[] vertexBuffers = new GpuBufferSlice[MAX_VERTEX_BUFFERS];
    private final HashMap<String, GpuBufferSlice> uniforms = new HashMap<>();
    private final HashMap<String, TextureViewAndSampler> samplers = new HashMap<>();
    private final Object[] resourcesByBindingIndex = new Object[Long.SIZE];
    private long dirtyDescriptorMask;
    @Nullable
    private MetalCompiledRenderPipeline compiledPipeline;
    @Nullable private RenderPipeline signedMetalLabObservedPipeline;
    @Nullable
    private GpuBuffer indexBuffer;
    private MTLIndexType indexType = MTLIndexType.UInt16;
    private int pushedDebugGroups = 0;
    private boolean scissorDirty = true;
    private boolean vertexBuffersDirty = true;
    private boolean pipelineDirty = true;
    private boolean zeroSkyDrawRequested;
    private boolean waterOnlyDrawRequested;
    // Adjacent regions can share the water pipeline. A mixed or ordinary draw
    // must switch back even when the logical RenderPipeline did not change.
    private boolean boundWaterOnlyRequest;
    private boolean lastSidecarRuntimeActive;
    private int boundSidecarControlSlot = -1;
    private boolean boundSidecarControlEnabled;
    @Nullable
    private MTLRenderCommandEncoder boundRenderEncoder;
    @Nullable
    private MTLRenderCommandEncoder boundAdvancedRenderEncoder;
    @Nullable
    private MTLRenderCommandEncoder boundG5TerrainRenderEncoder;
    @Nullable
    private MTLRenderCommandEncoder boundTerrainWorldLightsRenderEncoder;
    private boolean advancedLightingPipeline;
    private boolean labPbrTerrainPipeline;
    private boolean thinShadowAtlas;
    private boolean g5TerrainPipeline;
    private boolean terrainLightingPipeline;
    private boolean compactPositionCarrierPipeline;
    private SignedMetalLabWriterKind signedMetalLabWriterKind = SignedMetalLabWriterKind.NONE;
    private boolean compactPositionDrawGateHeld;
    private boolean compactPositionDrawPrepared;
    private long boundCompactPositionRevision = Long.MIN_VALUE;

    MetalRenderPass(
            final MetalDevice device,
            final MetalCommandEncoder encoder,
            final GpuTextureView colorTexture,
            @Nullable final GpuTextureView depthTexture,
            final RenderPass.RenderArea renderArea,
            @Nullable final Vector4fc clearColor,
            final boolean clearDepthEnabled,
            final double clearDepthValue
    ) {
        this.device = device;
        this.commandEncoder = encoder;
        this.colorTexture = colorTexture;
        this.depthTexture = depthTexture;
        this.renderArea = renderArea;
        this.clearColor = clearColor;
        this.clearDepthEnabled = clearDepthEnabled;
        this.clearDepthValue = clearDepthValue;
    }

    @Override
    public void pushDebugGroup(final @NonNull Supplier<String> label) {
        pushedDebugGroups++;
        if (device.useLabels()) {
            commandEncoder.commandBuffer().pushDebugGroup(label.get());
        }
    }

    @Override
    public void popDebugGroup() {
        if (pushedDebugGroups == 0) {
            throw new IllegalStateException("Can't pop more debug groups than was pushed!");
        }
        pushedDebugGroups--;
        if (device.useLabels()) {
            commandEncoder.commandBuffer().popDebugGroup();
        }
    }

    private boolean waterHiZReceiverPass;

    @Override
    public void setPipeline(final @NonNull RenderPipeline pipeline) {
        RenderPipeline selectedPipeline = HalfDiffuseRenderer.pipeline(WaterReducedReflectionRenderer.pipeline(pipeline));
        MetalCompiledRenderPipeline compiled = device.getOrCompilePipeline(selectedPipeline);
        this.waterHiZReceiverPass = WaterReducedReflectionRenderer.isHiZReceiverPipeline(selectedPipeline);
        if (this.waterHiZReceiverPass) {
            var target = WaterReducedReflectionRenderer.activeTarget();
            if (!compiled.isValid() || target == null || target.getColorTexture() != this.colorTexture.texture()) {
                throw new IllegalStateException("Water Hi-Z receiver pass must use its own normal/depth target");
            }
        }
        if (HalfDiffuseRenderer.isCapture(selectedPipeline)) {
            var capture = HalfDiffuseRenderer.activeTarget();
            if (!compiled.isValid() || capture == null || capture.getColorTexture() != this.colorTexture.texture()) {
                throw new IllegalStateException("Half diffuse must use a valid capture pipeline and target");
            }
            HalfDiffuseRenderer.captureBound(selectedPipeline);
        }
        WaterReducedReflectionRenderer.capturePipelineBound(selectedPipeline);
        this.labPbrTerrainPipeline = NativeTerrainRaster.isNativeTerrainPipeline(selectedPipeline);
        if (MetalGpuTiming.isEnabled()) {
            commandEncoder.selectOpaqueTerrainTiming(labPbrTerrainPipeline
                    && "pipeline/cutout_terrain".equals(selectedPipeline.getLocation().getPath()));
        }
        this.signedMetalLabObservedPipeline = selectedPipeline;
        this.device.observeSignedMetalLabPipeline(selectedPipeline, (MetalGpuTexture)this.colorTexture.texture(), false);
        if (compiled.sceneColorRole() && !SunShadowRenderer.isRendering()) {
            ((MetalGpuTexture) this.colorTexture.texture()).markSceneColorClearRole();
        }
        if (this.compiledPipeline != compiled) {
            this.compiledPipeline = compiled;
            remapNamedBindings(
                    this.uniforms,
                    this.samplers,
                    compiled.resources(),
                    this.resourcesByBindingIndex
            );
            vertexBuffersDirty = true;
            pipelineDirty = true;
        }
        suppressUnsupportedMaterialDraw();
    }

    @Override
    public void bindTexture(final @NonNull String name, @Nullable final GpuTextureView textureView, @Nullable final GpuSampler sampler) {
        if (textureView != null && sampler != null) {
            TextureViewAndSampler value = updateTextureBinding(this.samplers, name, textureView, sampler);
            if (commandEncoder.prepareTextureForRead((MetalGpuTexture) textureView.texture())) {
                invalidateEncoderState();
            }
            MetalCompiledRenderPipeline.ResourceBinding binding = currentBinding(name);
            if (binding != null
                    && binding.kind() == MetalCompiledRenderPipeline.ResourceKind.SAMPLED_IMAGE) {
                this.resourcesByBindingIndex[binding.bindingIndex()] = value;
            }
            markDescriptorDirty(binding);
        } else if (textureView == null && sampler == null) {
            samplers.remove(name);
            MetalCompiledRenderPipeline.ResourceBinding binding = currentBinding(name);
            if (binding != null
                    && binding.kind() == MetalCompiledRenderPipeline.ResourceKind.SAMPLED_IMAGE) {
                this.resourcesByBindingIndex[binding.bindingIndex()] = null;
            }
        } else {
            throw new IllegalArgumentException();
        }
    }

    @Override
    public void setUniform(final @NonNull String name, final GpuBuffer value) {
        setUniform(name, value.slice());
    }

    @Override
    public void setUniform(final @NonNull String name, final @NonNull GpuBufferSlice value) {
        uniforms.put(name, value);
        MetalCompiledRenderPipeline.ResourceBinding binding = currentBinding(name);
        if (binding != null
                && binding.kind() != MetalCompiledRenderPipeline.ResourceKind.SAMPLED_IMAGE) {
            this.resourcesByBindingIndex[binding.bindingIndex()] = value;
        }
        markDescriptorDirty(binding);
    }

    @Override
    public void enableScissor(final int x, final int y, final int width, final int height) {
        if (scissorState.enabled()
                && scissorState.x() == x
                && scissorState.y() == y
                && scissorState.width() == width
                && scissorState.height() == height) {
            return;
        }
        scissorState.enable(x, y, width, height);
        scissorDirty = true;
    }

    @Override
    public void disableScissor() {
        if (!scissorState.enabled()) {
            return;
        }
        scissorState.disable();
        scissorDirty = true;
    }

    @Override
    public void setVertexBuffer(final int slot, @Nullable final GpuBufferSlice vertexBuffer) {
        if (slot < 0 || slot >= MAX_VERTEX_BUFFERS) {
            throw new IllegalArgumentException("Unsupported Metal vertex buffer slot: " + slot);
        }

        if (!sameSlice(vertexBuffers[slot], vertexBuffer)) {
            vertexBuffers[slot] = vertexBuffer;
            vertexBuffersDirty = true;
        }
    }

    @Override
    public void setIndexBuffer(@Nullable final GpuBuffer indexBuffer, final @NonNull IndexType indexType) {
        setIndexBuffer(indexBuffer, MTLIndexType.from(indexType));
    }

    private void setIndexBuffer(@Nullable final GpuBuffer indexBuffer, final MTLIndexType indexType) {
        if (this.indexBuffer != indexBuffer || this.indexType != indexType) {
            this.indexBuffer = indexBuffer;
            this.indexType = indexType;
        }
    }

    @Override
    public void drawIndexed(final int indexCount, final int instanceCount, final int firstIndex, final int vertexOffset, final int firstInstance) {
        if (suppressUnsupportedMaterialDraw()) {
            return;
        }
        MetalGpuBuffer nativeIndexBuffer = (MetalGpuBuffer) indexBuffer;
        MTLRenderCommandEncoder enc = renderEncoder();

        bindDrawState(enc);
        rejectAlternateCompactPositionCarrierDraw("drawIndexed");
        drawIndexedNative(enc, nativeIndexBuffer, firstIndex, indexCount, vertexOffset, instanceCount, indexType, firstInstance);
    }

    @Override
    public void multiDrawIndexed(@NonNull IntBuffer drawParameters, int instanceCount, int firstInstance, int drawCount) {
        if (drawCount == 0 || suppressUnsupportedMaterialDraw()) {
            return;
        }
        int start = checkedDrawStart(drawParameters, drawCount, 3);
        MetalGpuBuffer nativeIndexBuffer = (MetalGpuBuffer) indexBuffer;
        MTLRenderCommandEncoder enc = renderEncoder();
        bindDrawState(enc);
        rejectAlternateCompactPositionCarrierDraw("multiDrawIndexed(IntBuffer)");

        for (int i = 0; i < drawCount; i++) {
            int firstIndex = drawParameters.get(start + i * 3);
            int indexCount = drawParameters.get(start + i * 3 + 1);
            int baseVertex = drawParameters.get(start + i * 3 + 2);
            if (indexCount > 0) {
                drawIndexedNative(enc, nativeIndexBuffer, firstIndex, indexCount, baseVertex, instanceCount, indexType, firstInstance);
            }
        }
    }

    @Override
    public void multiDrawIndexed(@NonNull PointerBuffer firstIndexOffsets, @NonNull IntBuffer indexCounts, @NonNull IntBuffer vertexOffsets, int drawCount) {
        if (drawCount == 0 || suppressUnsupportedMaterialDraw()) {
            return;
        }
        int countStart = checkedDrawStart(indexCounts, drawCount, 1);
        int vertexStart = checkedDrawStart(vertexOffsets, drawCount, 1);
        if (drawCount > firstIndexOffsets.remaining()) {
            throw new IllegalArgumentException("Missing offsets for indexed multi-draw");
        }
        MTLPrimitiveType primitiveType = primitiveTopology();

        MetalGpuBuffer nativeIndexBuffer = (MetalGpuBuffer) indexBuffer;
        MTLRenderCommandEncoder enc = renderEncoder();
        bindDrawState(enc);
        rejectAlternateCompactPositionCarrierDraw("multiDrawIndexed(PointerBuffer)");

        if (primitiveType == MTLPrimitiveType.TriangleFan || !nativeDrawParameters(indexCounts)
                || !nativeDrawParameters(vertexOffsets)) {
            // Heap and byte-swapped parameters cannot be passed to Swift as native Int32 arrays.
            int start = firstIndexOffsets.position();
            for (int i = 0; i < drawCount; i++) {
                long offset = firstIndexOffsets.get(start + i);
                if (offset < 0 || offset % indexType.bytes != 0) {
                    throw new IllegalArgumentException("Invalid first index byte offset " + offset);
                }
                drawIndexedNative(enc, nativeIndexBuffer, Math.toIntExact(offset / indexType.bytes),
                        indexCounts.get(countStart + i), vertexOffsets.get(vertexStart + i), 1, indexType, 0);
            }
            return;
        }
        MetalNativeBridge.MTLRenderCommandEncoder_multiDrawIndexed(
                enc.handle(),
                primitiveType.value,
                indexType.value,
                nativeIndexBuffer.nativeHandle(),
                MemorySegment.ofAddress(org.lwjgl.system.MemoryUtil.memAddress(firstIndexOffsets)),
                MemorySegment.ofBuffer(indexCounts),
                MemorySegment.ofBuffer(vertexOffsets),
                drawCount,
                1L,
                0L
        );
        java.lang.ref.Reference.reachabilityFence(firstIndexOffsets);
    }

    static boolean nativeDrawParameters(IntBuffer values) {
        return values.isDirect() && values.order() == java.nio.ByteOrder.nativeOrder();
    }

    static int checkedDrawStart(IntBuffer values, int count, int stride) {
        if (count < 0 || stride <= 0 || count > values.remaining() / stride) {
            throw new IllegalArgumentException("Invalid multi-draw parameter range");
        }
        return values.position();
    }

    @Override
    public void drawIndexedIndirect(final @NonNull GpuBufferSlice commands, final int drawCount) {
        if (suppressUnsupportedMaterialDraw()) {
            return;
        }
        MetalGpuBuffer nativeCommandBuffer = (MetalGpuBuffer) commands.buffer();
        long requiredCommandBytes = requiredIndexedIndirectCommandBytes(drawCount, commands.length());
        if (requiredCommandBytes == 0L) {
            return;
        }

        MetalGpuBuffer indirectBuffer = nativeCommandBuffer;
        long indirectBufferOffset = commands.offset();
        if (nativeCommandBuffer.hasCpuVisibleStorage()) {
            // Snapshot before ending the active render encoder for the upload. The next
            // render encoder is rebound below and reads only Metallum-owned private memory.
            GpuBufferSlice snapshot = commandEncoder.snapshotSodiumIndexedIndirectCommands(
                    nativeCommandBuffer,
                    indirectBufferOffset,
                    requiredCommandBytes
            );
            indirectBuffer = (MetalGpuBuffer) snapshot.buffer();
            indirectBufferOffset = snapshot.offset();
        }

        drawIndexedIndirectOwned(indirectBuffer, indirectBufferOffset, drawCount, 0L);
    }

    @Override
    public void drawIndexedIndirectOwned(
            final @NonNull GpuBufferSlice commands,
            final int drawCount,
            final long drawnG5CarrierSlices,
            final boolean zeroSky,
            final boolean waterOnly
    ) {
        if (suppressUnsupportedMaterialDraw()) {
            return;
        }
        MetalGpuBuffer commandBuffer = (MetalGpuBuffer) commands.buffer();
        long requiredBytes = requiredIndexedIndirectCommandBytes(drawCount, commands.length());
        if (requiredBytes == 0L) {
            return;
        }
        if (commandBuffer.hasCpuVisibleStorage() && !commandEncoder.ownsJoinedSnapshot(commandBuffer)) {
            throw new IllegalArgumentException("Prepared Sodium commands require a private or current owned snapshot");
        }
        this.zeroSkyDrawRequested = zeroSky;
        this.waterOnlyDrawRequested = waterOnly && !zeroSky;
        if (zeroSky) this.pipelineDirty = true;
        try {
            drawIndexedIndirectOwned(commandBuffer, commands.offset(), drawCount, drawnG5CarrierSlices);
            commandEncoder.preparedSodiumDrawEncoded();
        } finally {
            if (zeroSky) this.pipelineDirty = true;
            this.zeroSkyDrawRequested = false;
            this.waterOnlyDrawRequested = false;
        }
    }

    private void drawIndexedIndirectOwned(
            final MetalGpuBuffer indirectBuffer,
            final long indirectBufferOffset,
            final int drawCount,
            final long drawnG5CarrierSlices
    ) {
        MTLPrimitiveType primitiveType = primitiveTopology();
        if (primitiveType == MTLPrimitiveType.TriangleFan) {
            throw new UnsupportedOperationException("Metal backend does not support triangle fan indirect draws");
        }
        MetalGpuBuffer nativeIndexBuffer = (MetalGpuBuffer) indexBuffer;
        boolean carrierGateRequired = GiReceiverRuntime.isRequested()
                || VertexReflectionExperiment.isLayoutEnabled();
        if (carrierGateRequired) {
            CompactPositionCarrierSafety.beginCarrierAwareDraw();
        }
        this.compactPositionDrawGateHeld = carrierGateRequired;
        try {
            MTLRenderCommandEncoder enc = renderEncoder();
            bindDrawState(enc);
            prepareCompactPositionCarrierDraw(enc);
            enc.drawIndexedPrimitivesIndirect(
                    primitiveType,
                    indexType,
                    nativeIndexBuffer.nativeHandle(),
                    indirectBuffer.nativeHandle(),
                    indirectBufferOffset,
                    drawCount,
                    VkDrawIndexedIndirectCommand.SIZEOF
            );
            if (this.g5TerrainPipeline) {
                this.device.reportG5TerrainDraw(enc, drawnG5CarrierSlices);
            }
        } finally {
            this.compactPositionDrawGateHeld = false;
            if (carrierGateRequired) {
                CompactPositionCarrierSafety.endCarrierAwareDraw();
            }
        }
    }

    /** Refreshes a terminal safety transition before any carrier-aware native draw is encoded. */
    private void prepareCompactPositionCarrierDraw(final MTLRenderCommandEncoder encoder) {
        if (!this.compactPositionCarrierPipeline) {
            return;
        }
        if (!this.compactPositionDrawGateHeld) {
            throw new IllegalStateException("Compact-position draw is outside its safety gate");
        }
        long currentRevision = CompactPositionCarrierSafety.revision();
        if (!this.compactPositionDrawPrepared
                || this.boundCompactPositionRevision != currentRevision) {
            this.boundCompactPositionRevision = this.device.refreshCompactPositionCarrierBindings(
                    encoder, this.g5TerrainPipeline
            );
            this.compactPositionDrawPrepared = true;
        }
    }

    static long requiredIndexedIndirectCommandBytes(final int drawCount, final long availableBytes) {
        return requiredIndirectCommandBytes(drawCount, availableBytes, VkDrawIndexedIndirectCommand.SIZEOF);
    }

    static long requiredIndirectCommandBytes(int drawCount, long availableBytes, int stride) {
        if (drawCount < 0 || stride <= 0) {
            throw new IllegalArgumentException("Invalid indirect draw count or stride");
        }
        long requiredBytes = (long) drawCount * stride;
        if (availableBytes < requiredBytes) {
            throw new IllegalArgumentException("Indirect command slice is too small");
        }
        return requiredBytes;
    }

    @Override
    public <T> void drawMultipleIndexed(
            final Collection<RenderPass.Draw<T>> draws,
            @Nullable final GpuBuffer defaultIndexBuffer,
            @Nullable final IndexType defaultIndexType,
            final @NonNull Collection<String> dynamicUniforms,
            final @NonNull T uniformArgument
    ) {
        if (suppressUnsupportedMaterialDraw()) {
            return;
        }
        IndexType fallbackIndexType = defaultIndexType == null ? IndexType.SHORT : defaultIndexType;
        MTLRenderCommandEncoder enc = renderEncoder();

        for (RenderPass.Draw<T> draw : draws) {
            MTLIndexType drawIndexType = MTLIndexType.from(draw.indexType() == null ? fallbackIndexType : draw.indexType());
            GpuBuffer currentIndexBuffer = draw.indexBuffer() == null ? defaultIndexBuffer : draw.indexBuffer();

            setIndexBuffer(currentIndexBuffer, drawIndexType);
            setVertexBuffer(draw.slot(), draw.vertexBuffer().slice());

            if (draw.uniformUploaderConsumer() != null) {
                draw.uniformUploaderConsumer().accept(uniformArgument, this::setUniform);
            }

            if (scissorDirty
                    || vertexBuffersDirty
                    || dirtyDescriptorMask != 0L
                    || pipelineDirty || boundWaterOnlyRequest
                    || (compiledPipeline != null
                    && compiledPipeline.usesSodiumLightSidecar()
                    && this.boundRenderEncoder != enc)) {
                bindDrawState(enc);
            }
            rejectAlternateCompactPositionCarrierDraw("drawMultipleIndexed");
            MetalGpuBuffer nativeIndexBuffer = (MetalGpuBuffer) indexBuffer;
            drawIndexedNative(enc, nativeIndexBuffer, draw.firstIndex(), draw.indexCount(), draw.baseVertex(), 1, drawIndexType, 0);
            if (this.g5TerrainPipeline) this.device.reportVanillaGiTerrainDraw(enc);
        }
    }

    @Override
    public void draw(final int vertexCount, final int instanceCount, final int firstVertex, final int firstInstance) {
        if (vertexCount <= 0 || instanceCount <= 0) {
            return;
        }
        if (suppressUnsupportedMaterialDraw()) {
            return;
        }
        MTLPrimitiveType primitiveType = primitiveTopology();
        MTLRenderCommandEncoder enc = renderEncoder();

        bindDrawState(enc);
        rejectAlternateCompactPositionCarrierDraw("draw");

        if (primitiveType == MTLPrimitiveType.TriangleFan) {
            drawTriangleFan(enc, firstVertex, vertexCount, instanceCount, firstInstance);
        } else {
            enc.drawPrimitives(primitiveType, firstVertex, vertexCount, Math.max(1, instanceCount), firstInstance);
        }
    }

    @Override
    public void multiDraw(@NonNull IntBuffer drawParameters, int instanceCount, int firstInstance, int drawCount) {
        int start = checkedDrawStart(drawParameters, drawCount, 2);
        for (int i = 0; i < drawCount; i++) {
            int firstVertex = drawParameters.get(start + i * 2);
            int vertexCount = drawParameters.get(start + i * 2 + 1);
            draw(vertexCount, instanceCount, firstVertex, firstInstance);
        }
    }

    @Override
    public void multiDraw(@NonNull IntBuffer firstVertices, @NonNull IntBuffer vertexCounts, int drawCount) {
        int firstVertexStart = checkedDrawStart(firstVertices, drawCount, 1);
        int vertexCountStart = checkedDrawStart(vertexCounts, drawCount, 1);
        for (int i = 0; i < drawCount; i++) {
            draw(vertexCounts.get(vertexCountStart + i), 1, firstVertices.get(firstVertexStart + i), 0);
        }
    }

    @Override
    public void drawIndirect(final @NonNull GpuBufferSlice commands, final int drawCount) {
        if (suppressUnsupportedMaterialDraw()) {
            return;
        }
        if (requiredIndirectCommandBytes(drawCount, commands.length(), VkDrawIndirectCommand.SIZEOF) == 0L) return;
        MTLPrimitiveType primitiveType = primitiveTopology();
        if (primitiveType == MTLPrimitiveType.TriangleFan) {
            throw new UnsupportedOperationException("Metal backend does not support triangle fan indirect draws");
        }

        MTLRenderCommandEncoder enc = renderEncoder();
        bindDrawState(enc);
        rejectAlternateCompactPositionCarrierDraw("drawIndirect");

        enc.drawPrimitivesIndirect(
                primitiveType,
                ((MetalGpuBuffer) commands.buffer()).nativeHandle(),
                commands.offset(),
                drawCount,
                VkDrawIndirectCommand.SIZEOF
        );
    }

    /**
     * The exact Sodium carrier contract is admitted only for the owned private indexed-indirect
     * seam above. Any future renderer route must add an equivalent gated binding proof before it
     * can execute the carrier-aware PSO.
     */
    private void rejectAlternateCompactPositionCarrierDraw(final String route) {
        if (!this.compactPositionCarrierPipeline) {
            return;
        }
        if (GiReceiverRuntime.isRequested()) {
            GiReceiverRuntime.admission().reportInvalid(
                    "G5 carrier-aware terrain reached unsupported draw route " + route
            );
        }
        throw new IllegalStateException(
                "Compact-position terrain cannot use unsupported draw route " + route
        );
    }

    @Override
    public void writeTimestamp(final @NonNull GpuQueryPool pool, final int index) {
        if (pool instanceof MetalGpuQueryPool metalPool && index >= 0 && index < pool.size()) {
            metalPool.setValue(index, device.getTimestampNow());
        }
    }

    private boolean suppressUnsupportedMaterialDraw() {
        MetalCompiledRenderPipeline pipeline = this.compiledPipeline;
        if (pipeline == null || this.waterHiZReceiverPass || HalfDiffuseRenderer.isCapture(this.signedMetalLabObservedPipeline)) {
            return false;
        }
        MetalGpuTexture colorAttachment = (MetalGpuTexture) this.colorTexture.texture();
        boolean suppress = pipeline.shouldSuppressUnsupportedMaterialDraw(
                this.device.isMaterialWorldPassActive(),
                colorAttachment.hasSceneColorClearRole(),
                colorAttachment.hasDisplaySdrColorRole()
        );
        if (suppress) {
            pipeline.rejectUnsupportedMaterialScenePipeline();
            this.commandEncoder.invalidateRendererGenerationFrame();
        }
        return suppress;
    }

    MTLPixelFormat colorAttachmentFormat() {
        return ((MetalGpuTexture) colorTexture.texture()).mtlPixelFormat();
    }

    MTLPixelFormat depthAttachmentFormat() {
        if (depthTexture == null) {
            return MTLPixelFormat.Invalid;
        }
        return ((MetalGpuTexture) depthTexture.texture()).mtlPixelFormat();
    }

    MTLPixelFormat stencilAttachmentFormat() {
        if (depthTexture == null) {
            return MTLPixelFormat.Invalid;
        }
        return ((MetalGpuTexture) depthTexture.texture()).mtlStencilPixelFormat();
    }

    SparseSolidMissCapture sparseMissAttachments() {
        return SparseSolidMissCapture.attachments(this.signedMetalLabObservedPipeline,
                (MetalGpuTexture) this.colorTexture.texture());
    }

    boolean sparseMissErase() {
        return SparseSolidMissCapture.erase(this.signedMetalLabObservedPipeline);
    }

    RenderPass.RenderArea renderArea() {
        return renderArea;
    }

    void materializePendingClear() {
        if (clearColor != null || clearDepthEnabled) {
            renderEncoder();
        }
    }

    private MTLRenderCommandEncoder renderEncoder() {
        MetalGpuTextureView colorTextureView = (MetalGpuTextureView) colorTexture;
        MetalGpuTexture colorAttachment = (MetalGpuTexture) colorTexture.texture();
        MetalGpuTextureView depthTextureView = depthTexture == null ? null : (MetalGpuTextureView) depthTexture;
        boolean clearColorNow = clearColor != null;
        boolean clearDepthNow = clearDepthEnabled;
        boolean decodeClearColor = clearColorNow && SceneLinearClearColor.shouldDecode(
                colorAttachment.getFormat() == GpuFormat.RGBA16_FLOAT,
                colorAttachment.hasSceneColorClearRole(),
                this.device.isMaterialWorldPassActive(),
                this.device.isLegacyHdrSceneLinearGenerationActive()
        );
        boolean materialSceneAttachment = colorAttachment.hasSceneColorClearRole()
                && !colorAttachment.hasDisplaySdrColorRole();
        boolean semanticOutput = this.device.isLegacyHdrSemanticGenerationActive()
                && compiledPipeline != null && compiledPipeline.semanticOutput(
                colorAttachment.mtlPixelFormat(), materialSceneAttachment
        );
        boolean reactiveOutput = compiledPipeline != null && compiledPipeline.reactiveOutput(
                colorAttachment.mtlPixelFormat(), materialSceneAttachment
        );
        boolean l6TemporalOutput = compiledPipeline != null && compiledPipeline.l6TemporalOutput(
                colorAttachment.mtlPixelFormat(), materialSceneAttachment
        );
        SceneLinearClearColor.Rgb linearClear = decodeClearColor
                ? SceneLinearClearColor.extendedSrgbToLinear(clearColor.x(), clearColor.y(), clearColor.z())
                : null;
        this.device.beforeSignedMetalLabPrimaryPass(colorAttachment,
                depthTextureView == null ? null : (MetalGpuTexture) depthTexture.texture(),
                signedMetalLabCoveringKind(materialSceneAttachment, clearColorNow || clearDepthNow));
        MTLRenderCommandEncoder encoder = commandEncoder.renderCommandEncoder(
                colorTextureView,
                depthTextureView,
                semanticOutput,
                reactiveOutput,
                l6TemporalOutput,
                colorTexture.getWidth(0),
                colorTexture.getHeight(0),
                clearColorNow,
                linearClear != null ? linearClear.red() : clearColorNow ? clearColor.x() : 0.0F,
                linearClear != null ? linearClear.green() : clearColorNow ? clearColor.y() : 0.0F,
                linearClear != null ? linearClear.blue() : clearColorNow ? clearColor.z() : 0.0F,
                clearColorNow ? clearColor.w() : 0.0F,
                clearDepthNow,
                clearDepthValue
        );
        clearColor = null;
        clearDepthEnabled = false;
        return encoder;
    }

    /** Failure-only context: no draw, encoder, PSO compilation or resource allocation. */
    String signedMetalLabPrimaryPassContext() {
        MetalGpuTexture color = (MetalGpuTexture) this.colorTexture.texture();
        boolean materialScene = color.hasSceneColorClearRole() && !color.hasDisplaySdrColorRole();
        boolean preflighted = this.compiledPipeline != null
                && !MetalNativeBridge.isNullHandle(this.compiledPipeline.getPreflightedSignedMetalLabPipeline(
                        colorAttachmentFormat(), depthAttachmentFormat(), stencilAttachmentFormat(), materialScene));
        return "pipeline=" + (this.signedMetalLabObservedPipeline == null ? "NONE"
                : this.signedMetalLabObservedPipeline.getLocation())
                + " compiled_pipeline=" + (this.compiledPipeline != null) + " preflighted=" + preflighted
                + " color_format=" + colorAttachmentFormat().value + " depth_format=" + depthAttachmentFormat().value
                + " stencil_format=" + stencilAttachmentFormat().value + " clear_color=" + (this.clearColor != null)
                + " clear_depth=" + this.clearDepthEnabled;
    }

    private SignedMetalLabWriterKind signedMetalLabCoveringKind(boolean materialScene, boolean pendingClear) {
        if (!this.device.hasSignedMetalLabGeneration()) return SignedMetalLabWriterKind.NONE;
        if (compiledPipeline == null) return pendingClear ? SignedMetalLabWriterKind.ZERO_ONLY : SignedMetalLabWriterKind.NONE;
        if (MetalNativeBridge.isNullHandle(compiledPipeline.getPreflightedSignedMetalLabPipeline(
                colorAttachmentFormat(), depthAttachmentFormat(), stencilAttachmentFormat(), materialScene)))
            return SignedMetalLabWriterKind.NONE;
        return compiledPipeline.signedMetalLabWriterKind(colorAttachmentFormat(), materialScene);
    }

    GpuBufferSlice.MappedView allocateTransient(final long size, final long alignment, @GpuBuffer.Usage final int usage) {
        return commandEncoder.transientMemory().allocateGpuMapped(size, alignment, usage);
    }

    private void pushVertexBuffers(final MTLRenderCommandEncoder enc) {
        int firstSlot = compiledPipeline.firstAvailableVertexBufferSlot();
        int count = compiledPipeline.vertexBufferCount();
        for (int slot = 0; slot < count; slot++) {
            GpuBufferSlice vertexBuffer = vertexBuffers[slot];
            if (vertexBuffer == null) {
                continue;
            }
            if (VALIDATION && vertexBuffer.buffer().isClosed()) {
                throw new IllegalStateException("Vertex buffer at slot " + slot + " has been closed");
            }

            MetalGpuBuffer nativeVertexBuffer = (MetalGpuBuffer) vertexBuffer.buffer();
            int metalSlot = firstSlot + slot;
            enc.setRegisteredBuffer(
                    nativeVertexBuffer.nativeHandle(),
                    vertexBuffer.offset(),
                    metalSlot,
                    MetalCompiledRenderPipeline.STAGE_VERTEX
            );
        }
        if (compiledPipeline.usesSodiumLightSidecar()) {
            pushSodiumLightSidecar(enc);
        }
    }

    private void pushSodiumLightSidecar(final MTLRenderCommandEncoder enc) {
        MetalDevice.SodiumLightSidecarBindings bindings = this.device.sodiumLightSidecarBindings();
        MetalGpuBuffer dataBuffer = bindings.dummyData();
        long dataOffset = 0L;
        boolean enabled = false;
        GpuBufferSlice geometry = this.vertexBuffers[0];

        if (SodiumLightSidecar.isRuntimeActive() && geometry != null) {
            try {
                long geometryOffset = geometry.offset();
                long geometryLength = geometry.length();
                long geometryEnd = Math.addExact(geometryOffset, geometryLength);
                if (geometryOffset < 0L
                        || geometryLength < SodiumLightSidecarPacking.GEOMETRY_VERTEX_STRIDE
                        || geometryEnd > geometry.buffer().size()
                        || geometryOffset % SodiumLightSidecarPacking.GEOMETRY_VERTEX_STRIDE != 0L) {
                    throw new IllegalStateException(
                            "terrain geometry slice has an invalid compact-vertex offset or bounds"
                    );
                }

                GpuBuffer sidecar = SodiumLightSidecar.find(geometry.buffer());
                if (!(sidecar instanceof MetalGpuBuffer nativeSidecar) || sidecar.isClosed()) {
                    throw new IllegalStateException("terrain geometry buffer has no live Metal light sidecar");
                }
                long sidecarOffset = Math.multiplyExact(
                        geometryOffset / SodiumLightSidecarPacking.GEOMETRY_VERTEX_STRIDE,
                        SodiumLightSidecarPacking.SIDECAR_VERTEX_STRIDE
                );
                long sidecarLength = Math.multiplyExact(
                        geometryLength / SodiumLightSidecarPacking.GEOMETRY_VERTEX_STRIDE,
                        SodiumLightSidecarPacking.SIDECAR_VERTEX_STRIDE
                );
                if (sidecarOffset >= sidecar.size()
                        || Math.addExact(sidecarOffset, sidecarLength) > sidecar.size()) {
                    throw new IllegalStateException("terrain light sidecar slice exceeds its companion buffer");
                }
                if (SodiumLightSidecar.isRuntimeActive()) {
                    dataBuffer = nativeSidecar;
                    dataOffset = sidecarOffset;
                    enabled = true;
                }
            } catch (RuntimeException exception) {
                SodiumLightSidecar.fail("could not bind a terrain light sidecar", exception);
            }
        }

        int dataSlot = this.compiledPipeline.sodiumLightSidecarBufferSlot();
        enc.setRegisteredBuffer(
                dataBuffer.nativeHandle(),
                dataOffset,
                dataSlot,
                MetalCompiledRenderPipeline.STAGE_VERTEX
        );
        int controlSlot = dataSlot + 1;
        if (this.boundSidecarControlSlot != controlSlot
                || this.boundSidecarControlEnabled != enabled) {
            enc.setRegisteredBuffer(
                    bindings.control().nativeHandle(),
                    enabled ? Integer.BYTES : 0L,
                    controlSlot,
                    MetalCompiledRenderPipeline.STAGE_VERTEX
            );
            this.boundSidecarControlSlot = controlSlot;
            this.boundSidecarControlEnabled = enabled;
        }
        this.lastSidecarRuntimeActive = SodiumLightSidecar.isRuntimeActive();
    }

    private void drawTriangleFan(MTLRenderCommandEncoder encoder, final int firstVertex, final int vertexCount, final int instanceCount, final int baseInstance) {
        if (vertexCount < 3) return;
        int triangleCount = vertexCount - 2;
        int indexCount = Math.multiplyExact(triangleCount, 3);
        MTLIndexType fanIndexType = vertexCount - 1 <= 0xFFFF ? MTLIndexType.UInt16 : MTLIndexType.UInt32;

        try (GpuBufferSlice.MappedView mapped = commandEncoder.transientMemory().allocateGpuMapped((long) indexCount * fanIndexType.bytes, fanIndexType.bytes, GpuBuffer.USAGE_INDEX)) {
            if (fanIndexType == MTLIndexType.UInt16) {
                java.nio.ShortBuffer indices = mapped.data().asShortBuffer();
                for (int i = 0; i < triangleCount; i++) {
                    indices.put((short) 0);
                    indices.put((short) (i + 1));
                    indices.put((short) (i + 2));
                }
            } else {
                java.nio.IntBuffer indices = mapped.data().asIntBuffer();
                for (int i = 0; i < triangleCount; i++) {
                    indices.put(0);
                    indices.put(i + 1);
                    indices.put(i + 2);
                }
            }
            GpuBufferSlice slice = mapped.slice();
            encoder.drawIndexedPrimitives(MTLPrimitiveType.Triangle, indexCount, fanIndexType, ((MetalGpuBuffer) slice.buffer()).nativeHandle(), slice.offset(), Math.max(1, instanceCount), firstVertex, baseInstance);
        }
    }

    private void drawIndexedNative(
            final MTLRenderCommandEncoder enc,
            final MetalGpuBuffer nativeIndexBuffer,
            final int firstIndex,
            final int indexCount,
            final int baseVertex,
            final int instanceCount,
            final MTLIndexType indexType,
            final int baseInstance
    ) {
        if (indexCount <= 0 || instanceCount <= 0) {
            return;
        }
        MTLPrimitiveType primitiveType = primitiveTopology();
        if (primitiveType == MTLPrimitiveType.TriangleFan && indexCount < 3) {
            return;
        }

        long indexOffsetBytes = (long) firstIndex * indexType.bytes;
        if (primitiveType == MTLPrimitiveType.TriangleFan) {
            if (firstIndex < 0 || indexOffsetBytes + (long) indexCount * indexType.bytes > nativeIndexBuffer.size()) {
                throw new IllegalArgumentException("Indexed triangle fan exceeds the source buffer");
            }
            if (!nativeIndexBuffer.hasCpuVisibleStorage()) {
                throw new UnsupportedOperationException("Indexed triangle fans require CPU-visible indices");
            }
            long fanSize = Math.multiplyExact(Math.multiplyExact((long) indexCount - 2L, 3L), Integer.BYTES);
            try (GpuBufferSlice.MappedView mapped = commandEncoder.transientMemory().allocateGpuMapped(fanSize, Integer.BYTES, GpuBuffer.USAGE_INDEX)) {
                GpuBufferSlice slice = mapped.slice();
                enc.drawIndexedPrimitivesTriangleFan(
                        nativeIndexBuffer.nativeHandle(),
                        ((MetalGpuBuffer) slice.buffer()).nativeHandle(),
                        slice.offset(),
                        indexType.value,
                        indexOffsetBytes,
                        indexCount,
                        baseVertex,
                        instanceCount,
                        baseInstance
                );
            }
        } else {
            enc.drawIndexedPrimitives(primitiveType, indexCount, indexType, nativeIndexBuffer.nativeHandle(), indexOffsetBytes, instanceCount, baseVertex, baseInstance);
        }
    }

    private void bindDrawState(final MTLRenderCommandEncoder enc) {
        this.commandEncoder.noteSignedMetalLabSceneDraw((MetalGpuTexture) this.colorTexture.texture());
        if (compiledPipeline == null) {
            throw new IllegalStateException("Pipeline is missing");
        }

        this.device.observeSignedMetalLabPipeline(this.signedMetalLabObservedPipeline,
                (MetalGpuTexture)this.colorTexture.texture(), true);

        boolean sidecarPipeline = compiledPipeline.usesSodiumLightSidecar();
        if (sidecarPipeline && this.boundRenderEncoder != enc) {
            this.invalidateEncoderState();
            this.boundRenderEncoder = enc;
        }

        if (sidecarPipeline
                && this.lastSidecarRuntimeActive != SodiumLightSidecar.isRuntimeActive()) {
            this.vertexBuffersDirty = true;
        }

        if (pipelineDirty || waterOnlyDrawRequested != boundWaterOnlyRequest) {
            MTLPixelFormat colorFormat = colorAttachmentFormat();
            MTLPixelFormat depthFormat = depthAttachmentFormat();
            MTLPixelFormat stencilFormat = stencilAttachmentFormat();
            boolean useDepth = depthFormat.value != MTLPixelFormat.Invalid.value;
            MetalGpuTexture colorAttachment = (MetalGpuTexture) this.colorTexture.texture();
            boolean materialSceneAttachment = colorAttachment.hasSceneColorClearRole()
                    && !colorAttachment.hasDisplaySdrColorRole();
            boolean signedMetalLab = enc.hasSignedMetalLabAttachments();
            this.signedMetalLabWriterKind = signedMetalLab
                    ? compiledPipeline.signedMetalLabWriterKind(colorFormat,materialSceneAttachment)
                    : SignedMetalLabWriterKind.NONE;
            if (signedMetalLab) {
                this.commandEncoder.bindSignedMetalLabWriter(
                        compiledPipeline.hasSignedMetalLabWriter(colorFormat,materialSceneAttachment));
            }
            MemorySegment pipelineHandle = MemorySegment.NULL;
            if (signedMetalLab) {
                pipelineHandle = compiledPipeline.getPreflightedSignedMetalLabPipeline(
                        colorFormat, depthFormat, stencilFormat, materialSceneAttachment);
            } else {
                if (zeroSkyDrawRequested) {
                    pipelineHandle = compiledPipeline.getPrewarmedZeroSkyPipeline(
                            colorFormat, depthFormat, stencilFormat, materialSceneAttachment);
                } else if (waterOnlyDrawRequested) {
                    pipelineHandle = compiledPipeline.getPrewarmedWaterPipeline(
                            colorFormat, depthFormat, stencilFormat, materialSceneAttachment);
                }
                if (MetalNativeBridge.isNullHandle(pipelineHandle)) {
                    pipelineHandle = compiledPipeline.getNativePipeline(
                            colorFormat, depthFormat, stencilFormat, materialSceneAttachment);
                }
            }
            if (MetalNativeBridge.isNullHandle(pipelineHandle)) {
                throw new IllegalStateException("Native pipeline is unavailable");
            }
            enc.setRenderPipelineState(pipelineHandle);
            HalfDiffuseRenderer.bind(enc, this.signedMetalLabObservedPipeline);
            if (this.labPbrTerrainPipeline && this.signedMetalLabObservedPipeline != null
                    && NativeTerrainRaster.pass(this.signedMetalLabObservedPipeline) == 1) {
                this.device.bindPlantWind(enc);
            }
            if (compiledPipeline.selectsStyledClouds(colorFormat, materialSceneAttachment)) {
                boolean fallback = compiledPipeline.lodCloudDepth && (this.depthTexture == null
                        || PlanarReflectionRenderer.isRendering()
                        || !this.commandEncoder.bindCloudLod(enc, this.depthTexture.texture()));
                this.device.bindCloudAppearance(enc, colorAttachment, compiledPipeline.steppedCloudMesh(), fallback);
            }
            this.advancedLightingPipeline = compiledPipeline.selectsAdvancedLighting(
                    colorFormat,
                    materialSceneAttachment
            );
            this.g5TerrainPipeline = compiledPipeline.selectsG5TerrainReceiver(
                    colorFormat,
                    materialSceneAttachment
            );
            this.terrainLightingPipeline = compiledPipeline.selectsTerrainLightingPipeline();
            this.thinShadowAtlas = compiledPipeline.usesThinShadowAtlas();
            this.compactPositionCarrierPipeline =
                    compiledPipeline.selectsCompactPositionCarrierConsumer(
                            colorFormat,
                            materialSceneAttachment
                    );
            this.compactPositionDrawPrepared = false;
            this.boundTerrainWorldLightsRenderEncoder = null;
            boundWaterOnlyRequest = waterOnlyDrawRequested;
            pipelineDirty = false;

            if (useDepth) {
                MemorySegment depthState = compiledPipeline.getDepthStencilState();
                if (MetalNativeBridge.isNullHandle(depthState)) {
                    throw new IllegalStateException("Native depth state is unavailable");
                }
                enc.setDepthStencilState(depthState);
                enc.setDepthBias(
                        compiledPipeline.depthBiasConstant(),
                        compiledPipeline.depthBiasScaleFactor(),
                        0.0f
                );
                if (SunShadowRenderer.isRendering()) {
                    enc.setDepthBias(
                            SunShadowRenderer.activeRasterDepthBias(),
                            SunShadowRenderer.activeRasterSlopeBias(),
                            0.0f
                    );
                }
            }

            enc.setFrontFacingWinding(PlanarReflectionRenderer.isRenderingGeometryBase()
                    ? MTLWinding.CounterClockwise : MTLWinding.Clockwise);
            // Terrain cascades also need the exit faces of solids that cross the
            // light near plane. Sodium's shadow batch includes those faces.
            enc.setCullMode(SunShadowRenderer.activeCascadeToken() != 0L
                    ? MTLCullMode.None : compiledPipeline.cullMode());
            if (compiledPipeline.lodFogApply) {
                var fog = this.samplers.get("uSourceColorTexture");
                this.device.captureDistantFog(fog == null ? null : fog.textureView());
            }
            if (compiledPipeline.lodComposite && this.depthTexture != null) {
                TextureViewAndSampler lod = this.samplers.get("uDhDepthTexture");
                this.commandEncoder.captureLodDepth(this.depthTexture.texture(),
                        lod == null ? null : lod.textureView(), this.uniforms.get("compositeFragUniformBlock"));
            }
            if (compiledPipeline.lodLightingSlot >= 0 || compiledPipeline.lodWater) {
                this.device.bindLodLighting(enc, compiledPipeline.lodLightingSlot);
            }
            enc.setTriangleFillMode(compiledPipeline.fillMode());

            // A pipeline switch can leave dirty bits from the previous numeric layout.
            // Rebinding the complete current layout supersedes that stale state.
            dirtyDescriptorMask = compiledPipeline.allResourceMask();
        }

        boolean g5TerrainBindingMissing = this.g5TerrainPipeline
                && this.boundG5TerrainRenderEncoder != enc;
        if (this.advancedLightingPipeline
                && (this.boundAdvancedRenderEncoder != enc || g5TerrainBindingMissing)) {
            this.boundCompactPositionRevision =
                    this.device.bindAdvancedLighting(enc, this.g5TerrainPipeline);
            this.boundAdvancedRenderEncoder = enc;
            this.compactPositionDrawPrepared = this.compactPositionDrawGateHeld
                    && this.compactPositionCarrierPipeline;
            if (this.g5TerrainPipeline) {
                this.boundG5TerrainRenderEncoder = enc;
            }
        }
        if (scissorDirty) {
            pushEffectiveScissor(enc);
            scissorDirty = false;
        }

        if (vertexBuffersDirty) {
            pushVertexBuffers(enc);
            vertexBuffersDirty = false;
        }

        if (dirtyDescriptorMask != 0) {
            if (!shouldBatchResourceBindings(dirtyDescriptorMask)) {
                int bindingIndex = Long.numberOfTrailingZeros(dirtyDescriptorMask);
                MetalCompiledRenderPipeline.ResourceBinding binding = requireBinding(bindingIndex);
                pushDescriptorDirect(enc, binding);
            } else {
                MetalResourceBindingPacket packet = this.commandEncoder.resourceBindingPacket();
                packet.reset();
                long remaining = dirtyDescriptorMask;
                while (remaining != 0L) {
                    int bindingIndex = Long.numberOfTrailingZeros(remaining);
                    appendDescriptor(packet, requireBinding(bindingIndex));
                    remaining &= ~(1L << bindingIndex);
                }
                int status = enc.applyResourceBindings(packet.finish(), packet.capacityBytes());
                if (status != MetalResourceBindingPacket.STATUS_OK) {
                    throw new IllegalStateException("Native Metal resource binding batch failed: "
                            + MetalResourceBindingPacket.statusName(status));
                }
            }
        }

        dirtyDescriptorMask = 0L;
        if (this.advancedLightingPipeline
                && this.terrainLightingPipeline
                && this.boundTerrainWorldLightsRenderEncoder != enc) {
            this.device.bindTerrainWorldLights(enc);
            this.boundTerrainWorldLightsRenderEncoder = enc;
        }
        // External slots can be overwritten by intervening entity/UI pipelines. Bind after
        // named descriptors on every terrain draw, including clean and indirect draws.
        if ((this.advancedLightingPipeline && this.labPbrTerrainPipeline) || this.thinShadowAtlas) {
            bindLabPbrTextures(enc);
        }
        // Intentionally outside all dirty branches: clean-state and indirect producer draws must
        // recheck their actual Globals/block bindings immediately before the native draw callbacks.
        if (enc.hasSignedMetalLabAttachments())
            this.commandEncoder.checkSignedMetalLabDrawInputs(this, this.signedMetalLabWriterKind);
    }

    private void bindLabPbrTextures(final MTLRenderCommandEncoder enc) {
        MetalCompiledRenderPipeline.ResourceBinding block = currentBinding("u_BlockTex");
        if (block == null) block = currentBinding("Sampler0");
        GpuTextureView base = block != null
                && this.resourcesByBindingIndex[block.bindingIndex()] instanceof TextureViewAndSampler actual
                ? actual.textureView() : null;
        var atlases = com.metallum.client.material.labpbr.LabPbrAtlasRegistry.bindingsFor(base);
        var specular = atlases.specular();
        if (this.thinShadowAtlas) {
            // The cutout caster reads only raw blue. Keep the solid caster texture-free.
            enc.setTexture(((MetalGpuTextureView) specular.getTextureView()).nativeHandle(),
                    com.metallum.client.material.labpbr.LabPbrBindingAbi.SPECULAR_SLOT,
                    MetalCompiledRenderPipeline.STAGE_FRAGMENT);
            return;
        }
        var normal = atlases.normal();
        enc.setTextureAndSampler(((MetalGpuTextureView) normal.getTextureView()).nativeHandle(),
                ((MetalGpuSampler) normal.getSampler()).unbiasedNativeHandle(),
                com.metallum.client.material.labpbr.LabPbrBindingAbi.NORMAL_SLOT,
                MetalCompiledRenderPipeline.STAGE_FRAGMENT);
        enc.setTextureAndSampler(((MetalGpuTextureView) specular.getTextureView()).nativeHandle(),
                ((MetalGpuSampler) specular.getSampler()).unbiasedNativeHandle(),
                com.metallum.client.material.labpbr.LabPbrBindingAbi.SPECULAR_SLOT,
                MetalCompiledRenderPipeline.STAGE_FRAGMENT);
    }

    /** Reads the ACTUAL remapped descriptors that bindDrawState pushes, including its clean-state
     * path. The lab frame invokes this only for the compile-module-associated Geometry producer;
     * zero-only covering variants have no u_Globals requirement. The installed generation owner
     * captures these descriptors on the first Geometry draw, after any sky/clear prefix.
     */
    boolean isSignedMetalLabGeometryProducer() {
        if (this.compiledPipeline == null) return false;
        var color = (MetalGpuTexture) this.colorTexture.texture();
        return this.compiledPipeline.signedMetalLabWriterKind(colorAttachmentFormat(),
                color.hasSceneColorClearRole() && !color.hasDisplaySdrColorRole())
                == SignedMetalLabWriterKind.GEOMETRY_NEUTRAL_METAL;
    }

    boolean checkSignedMetalBoundInputs(SignedMetalLabBoundInputs inputs, boolean capture) {
        if (this.compiledPipeline == null) return false;
        var globals = this.compiledPipeline.resource("u_Globals");
        var block = this.compiledPipeline.resource("u_BlockTex");
        if (globals == null || block == null
                || globals.kind() != MetalCompiledRenderPipeline.ResourceKind.UNIFORM_BUFFER
                || (globals.stageMask() & MetalCompiledRenderPipeline.STAGE_VERTEX) == 0
                || block.kind() != MetalCompiledRenderPipeline.ResourceKind.SAMPLED_IMAGE
                || (block.stageMask() & MetalCompiledRenderPipeline.STAGE_FRAGMENT) == 0
                || !(this.resourcesByBindingIndex[globals.bindingIndex()] instanceof GpuBufferSlice actualGlobals)
                || !(this.resourcesByBindingIndex[block.bindingIndex()] instanceof TextureViewAndSampler actualBlock)
                || !(actualBlock.textureView() instanceof MetalGpuTextureView actualView)
                || !(actualBlock.sampler() instanceof MetalGpuSampler actualSampler)) return false;
        return inputs.accept(actualGlobals, actualView, actualSampler, capture);
    }

    private MTLPrimitiveType primitiveTopology() {
        if (compiledPipeline == null) {
            throw new IllegalStateException("Pipeline is missing");
        }
        return compiledPipeline.topology();
    }

    private void pushEffectiveScissor(final MTLRenderCommandEncoder enc) {
        int areaLeft = renderArea.x();
        int areaTop = renderArea.y();
        if (!scissorState.enabled()) {
            if (renderArea.fillsTexture(colorTexture)) {
                enc.setScissorRect(0L, 0L, colorTexture.getWidth(0), colorTexture.getHeight(0));
                return;
            }
            enc.setScissorRect(areaLeft, areaTop, renderArea.width(), renderArea.height());
            return;
        }

        int areaRight = areaLeft + renderArea.width();
        int areaBottom = areaTop + renderArea.height();
        int left = Math.max(areaLeft, scissorState.x());
        int top = Math.max(areaTop, scissorState.y());
        int right = Math.min(areaRight, scissorState.x() + scissorState.width());
        int bottom = Math.min(areaBottom, scissorState.y() + scissorState.height());
        if (right <= left || bottom <= top) {
            enc.setScissorRect(0, 0, 0, 0);
        } else {
            enc.setScissorRect(left, top, right - left, bottom - top);
        }
    }

    private MetalCompiledRenderPipeline.@Nullable ResourceBinding currentBinding(final String name) {
        return this.compiledPipeline == null ? null : this.compiledPipeline.resource(name);
    }

    private void markDescriptorDirty(
            final MetalCompiledRenderPipeline.@Nullable ResourceBinding binding
    ) {
        if (binding != null) {
            dirtyDescriptorMask |= 1L << binding.bindingIndex();
        }
    }

    static boolean shouldBatchResourceBindings(final long dirtyDescriptorMask) {
        return Long.bitCount(dirtyDescriptorMask) >= 2;
    }

    void invalidateEncoderState() {
        this.pipelineDirty = true;
        this.scissorDirty = true;
        this.vertexBuffersDirty = true;
        this.boundSidecarControlSlot = -1;
        this.boundAdvancedRenderEncoder = null;
        this.boundG5TerrainRenderEncoder = null;
        this.boundTerrainWorldLightsRenderEncoder = null;
        this.compactPositionDrawPrepared = false;
        this.boundCompactPositionRevision = Long.MIN_VALUE;
        if (this.compiledPipeline != null) {
            this.dirtyDescriptorMask |= this.compiledPipeline.allResourceMask();
        }
    }

    private void appendDescriptor(
            final MetalResourceBindingPacket packet,
            final MetalCompiledRenderPipeline.ResourceBinding binding
    ) {
        if (binding.kind() == MetalCompiledRenderPipeline.ResourceKind.SAMPLED_IMAGE) {
            TextureViewAndSampler textureBinding =
                    (TextureViewAndSampler) this.resourcesByBindingIndex[binding.bindingIndex()];
            if (textureBinding == null) {
                throw new IllegalStateException("Missing sampler " + binding.name());
            }

            if (VALIDATION && textureBinding.textureView().isClosed()) {
                throw new IllegalStateException("Sampler " + binding.name() + " texture view has been closed");
            }

            MetalGpuTextureView textureView = (MetalGpuTextureView) textureBinding.textureView();
            MetalGpuSampler sampler = (MetalGpuSampler) textureBinding.sampler();
            packet.addTextureSampler(
                    textureView.nativeHandle(),
                    sampler.nativeHandle(),
                    binding.bindingIndex(),
                    binding.stageMask()
            );
            return;
        }

        if (binding.kind() == MetalCompiledRenderPipeline.ResourceKind.TEXEL_BUFFER) {
            appendTexelBufferDescriptor(packet, binding);
            return;
        }

        GpuBufferSlice uniformSlice = (GpuBufferSlice) this.resourcesByBindingIndex[binding.bindingIndex()];
        if (uniformSlice == null) {
            throw new IllegalStateException("Missing uniform " + binding.name());
        }
        if (VALIDATION && uniformSlice.buffer().isClosed()) {
            throw new IllegalStateException("Uniform " + binding.name() + " buffer has been closed");
        }

        MetalGpuBuffer uniformBuffer = (MetalGpuBuffer) uniformSlice.buffer();
        packet.addUniformBuffer(
                uniformBuffer.nativeHandle(),
                uniformSlice.offset(),
                uniformSlice.length(),
                uniformBuffer.size(),
                binding.bindingIndex(),
                binding.stageMask()
        );
    }

    private void pushDescriptorDirect(
            final MTLRenderCommandEncoder enc,
            final MetalCompiledRenderPipeline.ResourceBinding binding
    ) {
        if (binding.kind() == MetalCompiledRenderPipeline.ResourceKind.SAMPLED_IMAGE) {
            TextureViewAndSampler textureBinding =
                    (TextureViewAndSampler) this.resourcesByBindingIndex[binding.bindingIndex()];
            if (textureBinding == null) {
                throw new IllegalStateException("Missing sampler " + binding.name());
            }
            if (VALIDATION && textureBinding.textureView().isClosed()) {
                throw new IllegalStateException("Sampler " + binding.name() + " texture view has been closed");
            }
            MetalGpuTextureView textureView = (MetalGpuTextureView) textureBinding.textureView();
            MetalGpuSampler sampler = (MetalGpuSampler) textureBinding.sampler();
            enc.setTextureAndSampler(
                    textureView.nativeHandle(),
                    sampler.nativeHandle(),
                    binding.bindingIndex(),
                    binding.stageMask()
            );
            return;
        }
        if (binding.kind() == MetalCompiledRenderPipeline.ResourceKind.TEXEL_BUFFER) {
            enc.setTexture(
                    resolveTexelTexture(binding),
                    binding.bindingIndex(),
                    binding.stageMask()
            );
            return;
        }

        GpuBufferSlice uniformSlice = requireBufferSlice(binding, "Uniform");
        MetalGpuBuffer uniformBuffer = (MetalGpuBuffer) uniformSlice.buffer();
        enc.setRegisteredBuffer(
                uniformBuffer.nativeHandle(),
                uniformSlice.offset(),
                binding.bindingIndex(),
                binding.stageMask()
        );
    }

    private void appendTexelBufferDescriptor(
            final MetalResourceBindingPacket packet,
            final MetalCompiledRenderPipeline.ResourceBinding binding
    ) {
        packet.addTexelTexture(resolveTexelTexture(binding), binding.bindingIndex(), binding.stageMask());
    }

    private MetalCompiledRenderPipeline.ResourceBinding requireBinding(final int bindingIndex) {
        MetalCompiledRenderPipeline.ResourceBinding binding = this.compiledPipeline.resource(bindingIndex);
        if (binding == null) {
            throw new IllegalStateException("Pipeline resource mask references missing binding " + bindingIndex);
        }
        return binding;
    }

    private GpuBufferSlice requireBufferSlice(
            final MetalCompiledRenderPipeline.ResourceBinding binding,
            final String label
    ) {
        GpuBufferSlice slice = (GpuBufferSlice) this.resourcesByBindingIndex[binding.bindingIndex()];
        if (slice == null) {
            throw new IllegalStateException("Missing " + label.toLowerCase(java.util.Locale.ROOT)
                    + " " + binding.name());
        }
        if (VALIDATION && slice.buffer().isClosed()) {
            throw new IllegalStateException(label + " " + binding.name() + " buffer has been closed");
        }
        return slice;
    }

    private MemorySegment resolveTexelTexture(
            final MetalCompiledRenderPipeline.ResourceBinding binding
    ) {
        GpuBufferSlice texelSlice = requireBufferSlice(binding, "Texel");
        GpuFormat texelFormat = binding.texelBufferFormat();
        if (texelFormat == null) {
            throw new IllegalStateException("Texel buffer " + binding.name() + " is missing a format");
        }

        MetalGpuBuffer texelBuffer = (MetalGpuBuffer) texelSlice.buffer();
        long pixelFormat = MTLPixelFormat.from(texelFormat).value;
        int pixelSize = texelFormat.blockSize();
        long texelByteLength = texelSlice.length();
        if (texelByteLength <= 0L || texelByteLength % pixelSize != 0L) {
            throw new IllegalStateException("Texel buffer " + binding.name() + " length "
                    + texelByteLength + " is not a valid " + texelFormat + " range");
        }
        long texelCount = texelByteLength / pixelSize;
        try {
            return texelBuffer.texelTextureView(
                    pixelFormat,
                    texelSlice.offset(),
                    texelCount,
                    texelByteLength
            );
        } catch (IllegalStateException exception) {
            throw new IllegalStateException("Failed to create Metal texel buffer texture for "
                    + binding.name(), exception);
        }
    }

    static void remapNamedBindings(
            final Map<String, ?> uniformBindings,
            final Map<String, ?> samplerBindings,
            final List<MetalCompiledRenderPipeline.ResourceBinding> pipelineBindings,
            final Object[] bindingsByIndex
    ) {
        for (MetalCompiledRenderPipeline.ResourceBinding binding : pipelineBindings) {
            Map<String, ?> source = binding.kind() == MetalCompiledRenderPipeline.ResourceKind.SAMPLED_IMAGE
                    ? samplerBindings
                    : uniformBindings;
            bindingsByIndex[binding.bindingIndex()] = source.get(binding.name());
        }
    }

    static TextureViewAndSampler updateTextureBinding(
            final Map<String, TextureViewAndSampler> bindings,
            final String name,
            final GpuTextureView textureView,
            final GpuSampler sampler
    ) {
        TextureViewAndSampler binding = bindings.get(name);
        if (binding == null) {
            binding = new TextureViewAndSampler(textureView, sampler);
            bindings.put(name, binding);
        } else {
            binding.update(textureView, sampler);
        }
        return binding;
    }

    static final class TextureViewAndSampler {
        private GpuTextureView textureView;
        private GpuSampler sampler;

        TextureViewAndSampler(final GpuTextureView textureView, final GpuSampler sampler) {
            this.update(textureView, sampler);
        }

        void update(final GpuTextureView textureView, final GpuSampler sampler) {
            this.textureView = textureView;
            this.sampler = sampler;
        }

        GpuTextureView textureView() {
            return this.textureView;
        }

        GpuSampler sampler() {
            return this.sampler;
        }
    }

    private static boolean sameSlice(@Nullable final GpuBufferSlice left, @Nullable final GpuBufferSlice right) {
        if (left == null || right == null) {
            return left == right;
        }
        return left.buffer() == right.buffer()
                && left.offset() == right.offset()
                && left.length() == right.length();
    }
}
