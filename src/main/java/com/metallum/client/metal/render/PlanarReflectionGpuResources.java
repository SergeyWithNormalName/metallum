package com.metallum.client.metal.render;

import com.metallum.client.hdr.HdrSceneState;
import com.metallum.client.hdr.MetallumMaterialState;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionRuntime;
import com.metallum.client.lighting.shader.PlanarReflectionBindingAbi;
import com.metallum.client.metal.render.mtl.MTLRenderCommandEncoder;
import com.metallum.client.renderer.PlanarReflectionLayout;
import com.metallum.client.renderer.temporal.FrameState;
import com.metallum.client.renderer.temporal.FrameStatePacketRing;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Objects;
import java.util.OptionalDouble;

/**
 * GPU resources for the Planar Reflection pass.
 * Manages the offscreen render target (Color + Depth), projection buffer, and linear sampler.
 */
public final class PlanarReflectionGpuResources implements AutoCloseable {
    private static final int GEOMETRY_SLOT_STRIDE = PlanarReflectionLayout.GEOMETRY_BASE_SLOT_STRIDE_BYTES;

    private final MetalDevice device;
    private final @Nullable MetalGpuBuffer geometryBaseParams;
    private final @Nullable ByteBuffer geometryBaseBytes;
    private long geometryParamsSubmit = Long.MIN_VALUE;
    private float geometryParamsPlane;
    private float geometryParamsScaleX;
    private float geometryParamsScaleY;
    private GpuFormat targetFormat;
    private TextureTarget target;
    private ProjectionMatrixBuffer projectionBuffer;
    private final MetalGpuSampler sampler;
    private MetalGpuTexture fallbackTexture;
    private int width;
    private int height;
    private float geometryUvScaleX = 1.0f;
    private float geometryUvScaleY = 1.0f;
    private boolean closed;

    public PlanarReflectionGpuResources(final MetalDevice device) {
        this.device = Objects.requireNonNull(device, "device");
        if (GeometryReflectionRuntime.layoutEnabled()) {
            // Offset zero is the immutable invalid packet. The others retire with command submits.
            int bytes = (FrameStatePacketRing.SLOT_COUNT + 1) * GEOMETRY_SLOT_STRIDE;
            this.geometryBaseParams = new MetalGpuBuffer(
                    device, GpuBuffer.USAGE_MAP_WRITE | GpuBuffer.USAGE_UNIFORM, bytes
            );
            this.geometryBaseBytes = this.geometryBaseParams.sliceStorage(0, bytes);
            for (int slot = 0; slot <= FrameStatePacketRing.SLOT_COUNT; slot++) {
                int offset = slot * GEOMETRY_SLOT_STRIDE;
                this.geometryBaseBytes.putLong(offset, 0L);
                this.geometryBaseBytes.putLong(offset + Long.BYTES, 0L);
            }
        } else {
            this.geometryBaseParams = null;
            this.geometryBaseBytes = null;
        }
        this.sampler = new MetalGpuSampler(
                device,
                AddressMode.CLAMP_TO_EDGE,
                AddressMode.CLAMP_TO_EDGE,
                FilterMode.LINEAR,
                FilterMode.LINEAR,
                1,
                OptionalDouble.empty()
        );
        this.fallbackTexture = (MetalGpuTexture) device.createTexture(
                "Metallum planar reflection fallback",
                com.mojang.blaze3d.textures.GpuTexture.USAGE_COPY_DST | com.mojang.blaze3d.textures.GpuTexture.USAGE_TEXTURE_BINDING,
                GpuFormat.RGBA8_UNORM,
                1,
                1,
                1,
                1
        );
        ByteBuffer staging = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder());
        staging.putInt(0);
        staging.flip();
        this.device.commandEncoder.writeToTexture(
                this.fallbackTexture,
                staging,
                0, 0, 0, 0,
                1, 1
        );
    }

    public TextureTarget getOrCreateTarget(
            final int renderWidth,
            final int renderHeight,
            final float resolutionScale,
            final boolean geometryBase
    ) {
        ensureOpen();
        int innerWidth = Math.max((int) (renderWidth * resolutionScale), 16);
        int innerHeight = Math.max((int) (renderHeight * resolutionScale), 16);
        int targetWidth = innerWidth;
        int targetHeight = innerHeight;
        if (geometryBase) {
            targetWidth += 2 * PlanarReflectionLayout.geometryGuardPixels(innerWidth);
            targetHeight += 2 * PlanarReflectionLayout.geometryGuardPixels(innerHeight);
        }

        GpuFormat format = (HdrSceneState.isRequested() || MetallumMaterialState.requiresFp16Scene())
                ? GpuFormat.RGBA16_FLOAT
                : GpuFormat.RGBA8_UNORM;
        if (this.target == null || this.width != targetWidth || this.height != targetHeight
                || this.targetFormat != format) {
            TextureTarget previous = this.target;
            this.target = this.device.createTrackedTextureTarget(
                    "Metallum planar reflection target",
                    targetWidth,
                    targetHeight,
                    true,
                    format
            );
            this.width = targetWidth;
            this.height = targetHeight;
            this.targetFormat = format;
            if (previous != null) {
                previous.destroyBuffers();
            }
        }
        this.geometryUvScaleX = (float) innerWidth / targetWidth;
        this.geometryUvScaleY = (float) innerHeight / targetHeight;
        return this.target;
    }

    float geometryUvScaleX() {
        return this.geometryUvScaleX;
    }

    float geometryUvScaleY() {
        return this.geometryUvScaleY;
    }

    @Nullable
    FrameState frameState() {
        return this.device.frameStateTracker().previous();
    }

    public TextureTarget target() {
        return this.target;
    }

    public ProjectionMatrixBuffer projectionBuffer() {
        if (this.projectionBuffer == null) {
            this.projectionBuffer = new ProjectionMatrixBuffer("Metallum planar reflection projection");
        }
        return this.projectionBuffer;
    }

    public MetalGpuSampler sampler() {
        return this.sampler;
    }

    public int width() {
        return this.width;
    }

    public int height() {
        return this.height;
    }

    /**
     * Binds the reflection texture to Advanced terrain shaders.  The reflection pass itself must
     * bind the transparent fallback: sampling a color attachment while it is being written is a
     * Metal feedback loop and is invalid even though opaque terrain does not use the sample.
     */
    public void bind(
            final MTLRenderCommandEncoder encoder,
            final boolean forceFallback,
            final float geometryPlaneY
    ) {
        if (this.closed) {
            return;
        }
        bindGeometryBaseParams(encoder, forceFallback ? Float.NaN : geometryPlaneY);
        MetalGpuTexture textureToBind = !forceFallback && this.target != null && this.target.getColorTexture() != null
                ? (MetalGpuTexture) this.target.getColorTexture()
                : this.fallbackTexture;

        if (textureToBind != null && !textureToBind.isClosed()) {
            encoder.setTextureAndSampler(
                    textureToBind.nativeHandle(),
                    this.sampler.nativeHandle(),
                    PlanarReflectionLayout.TEXTURE_SLOT,
                    MetalCompiledRenderPipeline.STAGE_FRAGMENT
            );
        }
    }

    /** Binds the cloud-only capture without consuming an additional Metal sampler index. */
    public void bindCloudCapture(final MTLRenderCommandEncoder encoder, final boolean usable) {
        if (this.closed) {
            return;
        }
        MetalGpuTexture textureToBind = usable && this.target != null
                && this.target.getColorTexture() != null
                ? (MetalGpuTexture) this.target.getColorTexture()
                : this.fallbackTexture;
        if (textureToBind != null && !textureToBind.isClosed()) {
            encoder.setTexture(
                    textureToBind.nativeHandle(),
                    PlanarReflectionBindingAbi.CLOUD_CAPTURE_TEXTURE_SLOT,
                    MetalCompiledRenderPipeline.STAGE_FRAGMENT
            );
        }
    }

    private void bindGeometryBaseParams(final MTLRenderCommandEncoder encoder, final float planeY) {
        if (this.geometryBaseParams == null || this.geometryBaseBytes == null) {
            return;
        }
        int offset = 0;
        if (Float.isFinite(planeY)) {
            long submit = this.device.currentSubmitIndex();
            int slot = (int) (submit % FrameStatePacketRing.SLOT_COUNT) + 1;
            if (this.geometryParamsSubmit != submit) {
                int writeOffset = slot * GEOMETRY_SLOT_STRIDE;
                this.geometryBaseBytes.putFloat(writeOffset, planeY);
                this.geometryBaseBytes.putFloat(writeOffset + Float.BYTES, 1.0f);
                this.geometryBaseBytes.putFloat(writeOffset + 2 * Float.BYTES, this.geometryUvScaleX);
                this.geometryBaseBytes.putFloat(writeOffset + 3 * Float.BYTES, this.geometryUvScaleY);
                this.geometryParamsPlane = planeY;
                this.geometryParamsScaleX = this.geometryUvScaleX;
                this.geometryParamsScaleY = this.geometryUvScaleY;
                this.geometryParamsSubmit = submit;
            }
            if (this.geometryParamsPlane == planeY
                    && this.geometryParamsScaleX == this.geometryUvScaleX
                    && this.geometryParamsScaleY == this.geometryUvScaleY) {
                offset = slot * GEOMETRY_SLOT_STRIDE;
            }
        }
        encoder.setBuffer(
                this.geometryBaseParams.nativeHandle(), offset, PlanarReflectionLayout.GEOMETRY_BASE_BUFFER_SLOT,
                MetalCompiledRenderPipeline.STAGE_FRAGMENT
        );
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }
        this.closed = true;
        if (this.projectionBuffer != null) {
            this.projectionBuffer.close();
            this.projectionBuffer = null;
        }
        this.sampler.close();
        if (this.geometryBaseParams != null) {
            this.geometryBaseParams.close();
        }
        if (this.target != null) {
            this.target.destroyBuffers();
            this.target = null;
        }
        if (this.fallbackTexture != null) {
            this.fallbackTexture.close();
            this.fallbackTexture = null;
        }
    }

    private void ensureOpen() {
        if (this.closed) {
            throw new IllegalStateException("PlanarReflectionGpuResources is closed");
        }
    }
}
