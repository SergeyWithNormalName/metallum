package com.metallum.client.metal.render;

import com.metallum.Metallum;
import com.metallum.client.renderer.temporal.FrameState;
import com.mojang.blaze3d.GpuFormat;
import org.jspecify.annotations.Nullable;
import com.mojang.blaze3d.textures.GpuTexture;

/** One depth snapshot per reusable command-buffer slot, with the frame that owns its contents. */
final class GodRayWorldDepthSlot {
    @Nullable
    private MetalGpuTexture texture;
    private long submitIndex = Long.MIN_VALUE;
    private long frameId = Long.MIN_VALUE;
    private long rendererGenerationId = Long.MIN_VALUE;
    private long renderContractGenerationId = Long.MIN_VALUE;
    private long worldIdentity = Long.MIN_VALUE;
    private long dimensionIdentity = Long.MIN_VALUE;
    private int width;
    private int height;
    private boolean allocationFailureLogged;

    void invalidate() {
        this.submitIndex = Long.MIN_VALUE;
        this.frameId = Long.MIN_VALUE;
        this.rendererGenerationId = Long.MIN_VALUE;
        this.renderContractGenerationId = Long.MIN_VALUE;
        this.worldIdentity = Long.MIN_VALUE;
        this.dimensionIdentity = Long.MIN_VALUE;
        this.width = 0;
        this.height = 0;
    }

    @Nullable
    MetalGpuTexture ensureTexture(
            final MetalDevice device,
            final int slotIndex,
            final MetalGpuTexture sourceDepth,
            final int width,
            final int height
    ) {
        if (this.texture != null
                && !this.texture.isClosed()
                && this.texture.getWidth(0) == width
                && this.texture.getHeight(0) == height
                && this.texture.getFormat() == sourceDepth.getFormat()) {
            return this.texture;
        }
        if (this.texture != null) {
            // Texture close queues native release through MetalCommandEncoder's
            // frame-delayed destruction queue; the slot is only resized on reuse.
            this.texture.close();
            this.texture = null;
        }
        try {
            this.texture = new MetalGpuTexture(
                    device,
                    GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                    "Metallum God-Ray world depth slot " + slotIndex,
                    sourceDepth.getFormat(),
                    width,
                    height,
                    1,
                    1,
                    // The local depth reduction reads this blit destination in a native compute pass.
                    true
            );
            this.allocationFailureLogged = false;
        } catch (RuntimeException exception) {
            if (!this.allocationFailureLogged) {
                Metallum.LOGGER.error(
                        "Failed to allocate a God-Ray world depth snapshot for in-flight slot {}",
                        slotIndex,
                        exception
                );
                this.allocationFailureLogged = true;
            }
            return null;
        }
        return this.texture;
    }

    void record(
            final long submitIndex,
            final int width,
            final int height,
            final FrameState frameState
    ) {
        this.submitIndex = submitIndex;
        this.frameId = frameState.frameId();
        this.rendererGenerationId = frameState.rendererGenerationId();
        this.renderContractGenerationId = frameState.renderContractGenerationId();
        this.worldIdentity = frameState.worldIdentity();
        this.dimensionIdentity = frameState.dimensionIdentity();
        this.width = width;
        this.height = height;
    }

    boolean matches(
            final long submitIndex,
            final int width,
            final int height,
            final GpuFormat depthFormat,
            final FrameState frameState
    ) {
        return this.texture != null
                && !this.texture.isClosed()
                && this.texture.getWidth(0) == width
                && this.texture.getHeight(0) == height
                && this.texture.getFormat() == depthFormat
                && this.submitIndex == submitIndex
                && this.frameId == frameState.frameId()
                && this.rendererGenerationId == frameState.rendererGenerationId()
                && this.renderContractGenerationId == frameState.renderContractGenerationId()
                && this.worldIdentity == frameState.worldIdentity()
                && this.dimensionIdentity == frameState.dimensionIdentity()
                && this.width == width
                && this.height == height;
    }

    @Nullable
    MetalGpuTexture texture() {
        return this.texture;
    }

    void close() {
        if (this.texture != null) {
            this.texture.close();
            this.texture = null;
        }
        this.invalidate();
    }
}
