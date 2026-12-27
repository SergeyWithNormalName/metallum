package com.metallum.client.metal.render;

import com.metallum.client.metal.render.bridge.MetalNativeBridge;
import com.metallum.client.metal.render.mtl.MTLPixelFormat;
import com.metallum.client.metal.render.mtl.MTLStorageMode;
import com.metallum.client.metal.render.mtl.MTLTextureUsage;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.GpuOutOfMemoryException;
import com.mojang.blaze3d.textures.GpuTexture;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import org.joml.Vector4fc;
import org.jspecify.annotations.Nullable;

import java.lang.foreign.MemorySegment;

@Environment(EnvType.CLIENT)
final class MetalGpuTexture extends GpuTexture {
    private final MetalDevice device;
    private final MTLPixelFormat mtlPixelFormat;
    private boolean closed;
    @Nullable
    private Vector4fc materializedColorClear;
    private boolean materializedColorClearDecoded;
    @Nullable
    private Double materializedDepthClear;
    private boolean sceneColorClearRole;
    private final boolean signedMetalLabSceneWrite;
    private boolean displaySdrColorRole;
    private int views = 1;
    @Nullable
    private MemorySegment nativeHandle;

    MetalGpuTexture(
            final MetalDevice device,
            @GpuTexture.Usage final int usage,
            final String label,
            final GpuFormat format,
            final int width,
            final int height,
            final int depthOrLayers,
            final int mipLevels
    ) {
        this(device, usage, label, format, width, height, depthOrLayers, mipLevels, false);
    }

    MetalGpuTexture(
            final MetalDevice device,
            @GpuTexture.Usage final int usage,
            final String label,
            final GpuFormat format,
            final int width,
            final int height,
            final int depthOrLayers,
            final int mipLevels,
            final boolean trackedHazards
    ) {
        this(device, usage, label, format, width, height, depthOrLayers, mipLevels, trackedHazards, false);
    }

    /** Explicit source-only lab scene allocation; ordinary textures keep their existing usage. */
    MetalGpuTexture(
            final MetalDevice device, @GpuTexture.Usage final int usage, final String label,
            final GpuFormat format, final int width, final int height,
            final int depthOrLayers, final int mipLevels, final boolean trackedHazards,
            final boolean signedMetalLabSceneWrite
    ) {
        this(device, usage, label, format, width, height, depthOrLayers, mipLevels,
                trackedHazards, signedMetalLabSceneWrite, false);
    }

    /** Explicit shader-write allocation for the bounded local God-Ray reduction target. */
    MetalGpuTexture(
            final MetalDevice device, @GpuTexture.Usage final int usage, final String label,
            final GpuFormat format, final int width, final int height,
            final int depthOrLayers, final int mipLevels, final boolean trackedHazards,
            final boolean signedMetalLabSceneWrite, final boolean shaderWrite
    ) {
        super(usage, label, format, width, height, depthOrLayers, mipLevels);
        if (signedMetalLabSceneWrite && (!com.metallum.client.metal.render.bridge.SignedMetalLabNative.requested()
                || !trackedHazards || format != GpuFormat.RGBA16_FLOAT
                || (usage & GpuTexture.USAGE_RENDER_ATTACHMENT) == 0 || depthOrLayers != 1 || mipLevels != 1)) {
            throw new IllegalArgumentException("signed metal lab scene texture contract");
        }
        if (shaderWrite && (!trackedHazards || signedMetalLabSceneWrite
                || format != GpuFormat.RGBA32_UINT
                || (usage & GpuTexture.USAGE_TEXTURE_BINDING) == 0
                || depthOrLayers != 1 || mipLevels != 1)) {
            throw new IllegalArgumentException("shader-writable local God-Ray reduction texture contract");
        }
        this.device = device;
        this.signedMetalLabSceneWrite = signedMetalLabSceneWrite;
        this.mtlPixelFormat = MTLPixelFormat.from(format);

        MemorySegment createdTexture = MetalNativeBridge.metallum_create_texture_2d(
                device.metalDeviceHandle(),
                this.mtlPixelFormat,
                width,
                height,
                depthOrLayers,
                mipLevels,
                (usage & GpuTexture.USAGE_CUBEMAP_COMPATIBLE) != 0 ? 1L : 0L,
                toMtlTextureUsage(usage) | (signedMetalLabSceneWrite || shaderWrite
                        ? MTLTextureUsage.ShaderWrite.value : 0L),
                MTLStorageMode.Private,
                trackedHazards,
                label
        );
        this.nativeHandle = requireAllocation(createdTexture, label, width, height);
    }

    boolean belongsTo(MetalDevice device) { return this.device == device; }

    boolean hasSignedMetalLabSceneWrite() { return this.signedMetalLabSceneWrite; }

    static MemorySegment requireAllocation(@Nullable MemorySegment handle, String label, int width, int height) {
        // MainTarget retries the color/depth pair at a fallback size only for this exception.
        if (handle == null || handle.address() == 0L) {
            throw new GpuOutOfMemoryException("Metal failed to allocate texture '" + label
                    + "' (" + width + "x" + height + ")");
        }
        return handle;
    }

    int pixelSize() {
        return this.getFormat().blockSize();
    }

    void recordMaterializedClear(
            @Nullable final Vector4fc color,
            @Nullable final Double depth,
            final boolean colorDecoded
    ) {
        if (color != null) {
            this.materializedColorClear = color;
            this.materializedColorClearDecoded = colorDecoded;
        }
        if (depth != null) {
            this.materializedDepthClear = depth;
        }
    }

    boolean clearIsRedundant(
            @Nullable final Vector4fc color,
            @Nullable final Double depth,
            final boolean colorDecoded
    ) {
        return (color == null || (color.equals(this.materializedColorClear)
                && colorDecoded == this.materializedColorClearDecoded))
                && (depth == null || depth.equals(this.materializedDepthClear));
    }

    void markContentsDirty() {
        this.materializedColorClear = null;
        this.materializedDepthClear = null;
    }

    void markSceneColorClearRole() {
        if (!this.displaySdrColorRole && !this.sceneColorClearRole) {
            // A cached logical clear is only redundant while its color-space
            // contract is unchanged. The declaration is attachment-owned and
            // intentionally sticky: an unknown pipeline must not turn a
            // scene-color target back into numerical/gamma data.
            this.materializedColorClear = null;
            this.sceneColorClearRole = true;
        }
    }

    boolean hasSceneColorClearRole() {
        return this.sceneColorClearRole;
    }

    void markDisplaySdrColorRole() {
        if (!this.displaySdrColorRole || this.sceneColorClearRole) {
            this.materializedColorClear = null;
            this.sceneColorClearRole = false;
            this.displaySdrColorRole = true;
        }
    }

    boolean hasDisplaySdrColorRole() {
        return this.displaySdrColorRole;
    }

    MemorySegment nativeHandle() {
        if (this.nativeHandle == null) {
            throw new IllegalStateException("Native Metal texture is closed");
        }
        return this.nativeHandle;
    }

    MetalDevice device() {
        return this.device;
    }

    void queueNativeRelease(final MemorySegment handle) {
        this.device.queueResourceRelease(handle);
    }

    static void checkMipRange(int available, int base, int count) {
        if (base < 0 || count <= 0 || base >= available || count > available - base) {
            throw new IllegalArgumentException("Invalid mip range " + base + "+" + count + " for " + available + " levels");
        }
    }

    void addView(int baseMipLevel, int mipLevels) {
        if (closed) throw new IllegalStateException("Cannot create a view of a closed Metal texture");
        checkMipRange(getMipLevels(), baseMipLevel, mipLevels);
        this.views++;
    }

    void removeView() {
        this.views--;
        if (this.views < 0) {
            throw new IllegalStateException("Too many views removed from texture");
        }
        if (this.closed && this.views == 0 && this.nativeHandle != null) {
            MemorySegment handle = this.nativeHandle;
            this.nativeHandle = null;
            this.device.queueResourceRelease(handle);
        }
    }

    MTLPixelFormat mtlPixelFormat() {
        return this.mtlPixelFormat;
    }

    MTLPixelFormat mtlStencilPixelFormat() {
        return this.mtlPixelFormat.hasStencil() ? this.mtlPixelFormat : MTLPixelFormat.Invalid;
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }
        this.device.resolvePendingUiSeedForTexture(this);
        this.closed = true;
        this.removeView();
    }

    @Override
    public boolean isClosed() {
        return this.closed;
    }

    private static long toMtlTextureUsage(@GpuTexture.Usage final int usage) {
        long result = 0L;
        if ((usage & GpuTexture.USAGE_TEXTURE_BINDING) != 0 || (usage & GpuTexture.USAGE_COPY_DST) != 0 || (usage & GpuTexture.USAGE_COPY_SRC) != 0) {
            result |= MTLTextureUsage.ShaderRead.value;
        }
        if ((usage & GpuTexture.USAGE_RENDER_ATTACHMENT) != 0) {
            result |= MTLTextureUsage.RenderTarget.value;
            result |= MTLTextureUsage.ShaderRead.value;
        }
        return result == 0L ? MTLTextureUsage.ShaderRead.value : result;
    }
}
