package com.metallum.client.metal.render;

import com.metallum.client.metal.render.bridge.MetalNativeBridge;
import com.metallum.client.metal.render.mtl.MTLCompareFunction;
import com.metallum.client.metal.render.mtl.MTLSamplerAddressMode;
import com.metallum.client.metal.render.mtl.MTLSamplerMinMagFilter;
import com.metallum.client.metal.render.mtl.MTLSamplerMipFilter;
import com.metallum.client.metalfx.TemporalScalingMode;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import org.jspecify.annotations.NonNull;

import java.lang.foreign.MemorySegment;
import java.util.OptionalDouble;

@Environment(EnvType.CLIENT)
final class MetalGpuSampler extends GpuSampler {
    private final MetalDevice device;
    private final MTLCompareFunction compareFunction;
    private final MemorySegment nativeHandle;
    private final MemorySegment temporalQualityHandle;
    private final MemorySegment temporalPerformanceHandle;
    private final MemorySegment temporalUltraPerformanceHandle;
    private final boolean temporalMipBiasEligible;
    private final MemorySegment[] dynamicTemporalHandles;
    private final AddressMode addressModeU;
    private final AddressMode addressModeV;
    private final FilterMode minFilter;
    private final FilterMode magFilter;
    private final int maxAnisotropy;
    private final OptionalDouble maxLod;
    private boolean closed;

    MetalGpuSampler(
            final MetalDevice device,
            final AddressMode addressModeU,
            final AddressMode addressModeV,
            final FilterMode minFilter,
            final FilterMode magFilter,
            final int maxAnisotropy,
            final OptionalDouble maxLod
    ) {
        this(
                device,
                addressModeU,
                addressModeV,
                minFilter,
                magFilter,
                maxAnisotropy,
                maxLod,
                MTLCompareFunction.Never
        );
    }

    MetalGpuSampler(
            final MetalDevice device,
            final AddressMode addressModeU,
            final AddressMode addressModeV,
            final FilterMode minFilter,
            final FilterMode magFilter,
            final int maxAnisotropy,
            final OptionalDouble maxLod,
            final MTLCompareFunction compareFunction
    ) {
        this.device = device;
        this.compareFunction = compareFunction;
        MTLSamplerAddressMode nativeAddressModeU = MTLSamplerAddressMode.from(addressModeU);
        MTLSamplerAddressMode nativeAddressModeV = MTLSamplerAddressMode.from(addressModeV);
        MTLSamplerMinMagFilter nativeMinFilter = MTLSamplerMinMagFilter.from(minFilter);
        MTLSamplerMinMagFilter nativeMagFilter = MTLSamplerMinMagFilter.from(magFilter);
        MTLSamplerMipFilter nativeMipFilter = toMtlMipFilter(maxLod);
        int nativeAnisotropy = Math.max(1, maxAnisotropy);
        double nativeMaxLod = toMtlMaxLodClamp(maxLod);
        this.nativeHandle = createNativeHandle(
                device,
                nativeAddressModeU,
                nativeAddressModeV,
                nativeMinFilter,
                nativeMagFilter,
                nativeMipFilter,
                compareFunction,
                nativeAnisotropy,
                nativeMaxLod,
                0.0
        );
        this.temporalMipBiasEligible = compareFunction == MTLCompareFunction.Never
                && nativeMipFilter == MTLSamplerMipFilter.Linear;
        this.dynamicTemporalHandles = this.temporalMipBiasEligible ? new MemorySegment[1025] : null;
        if (this.temporalMipBiasEligible) {
            this.temporalQualityHandle = tryCreateTemporalHandle(
                    device, nativeAddressModeU, nativeAddressModeV, nativeMinFilter, nativeMagFilter,
                    nativeMipFilter, compareFunction, nativeAnisotropy, nativeMaxLod,
                    TemporalScalingMode.QUALITY.textureMipBias()
            );
            this.temporalPerformanceHandle = tryCreateTemporalHandle(
                    device, nativeAddressModeU, nativeAddressModeV, nativeMinFilter, nativeMagFilter,
                    nativeMipFilter, compareFunction, nativeAnisotropy, nativeMaxLod,
                    TemporalScalingMode.PERFORMANCE.textureMipBias()
            );
            this.temporalUltraPerformanceHandle = tryCreateTemporalHandle(
                    device, nativeAddressModeU, nativeAddressModeV, nativeMinFilter, nativeMagFilter,
                    nativeMipFilter, compareFunction, nativeAnisotropy, nativeMaxLod,
                    TemporalScalingMode.ULTRA_PERFORMANCE.textureMipBias()
            );
        } else {
            this.temporalQualityHandle = MemorySegment.NULL;
            this.temporalPerformanceHandle = MemorySegment.NULL;
            this.temporalUltraPerformanceHandle = MemorySegment.NULL;
        }
        this.addressModeU = addressModeU;
        this.addressModeV = addressModeV;
        this.minFilter = minFilter;
        this.magFilter = magFilter;
        this.maxAnisotropy = maxAnisotropy;
        this.maxLod = maxLod;
    }

    @Override
    public @NonNull AddressMode getAddressModeU() {
        return this.addressModeU;
    }

    @Override
    public @NonNull AddressMode getAddressModeV() {
        return this.addressModeV;
    }

    @Override
    public @NonNull FilterMode getMinFilter() {
        return this.minFilter;
    }

    @Override
    public @NonNull FilterMode getMagFilter() {
        return this.magFilter;
    }

    @Override
    public int getMaxAnisotropy() {
        return this.maxAnisotropy;
    }

    @Override
    public @NonNull OptionalDouble getMaxLod() {
        return this.maxLod;
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }
        this.closed = true;
        this.device.queueResourceRelease(this.nativeHandle);
        if (this.dynamicTemporalHandles != null) {
            for (MemorySegment handle : this.dynamicTemporalHandles) {
                if (handle != null) queueResourceRelease(handle);
            }
        }
        queueResourceRelease(this.temporalQualityHandle);
        queueResourceRelease(this.temporalPerformanceHandle);
        queueResourceRelease(this.temporalUltraPerformanceHandle);
    }

    boolean isClosed() {
        return this.closed;
    }

    boolean belongsTo(MetalDevice device) { return this.device == device; }

    String geometryReflectionDescriptorKey() {
        return this.addressModeU + "/" + this.addressModeV + "/" + this.minFilter + "/" + this.magFilter
                + "/" + this.maxAnisotropy + "/" + (this.maxLod.isPresent()
                        ? Double.toHexString(this.maxLod.getAsDouble()) : "unbounded")
                + "/" + this.compareFunction + "/temporalMipBias=" + this.temporalMipBiasEligible;
    }

    MemorySegment nativeHandle() {
        if (!this.temporalMipBiasEligible) {
            return this.nativeHandle;
        }
        MemorySegment selected = switch (this.device.temporalMipBiasMode()) {
            case QUALITY -> this.temporalQualityHandle;
            case PERFORMANCE -> this.temporalPerformanceHandle;
            case ULTRA_PERFORMANCE -> this.temporalUltraPerformanceHandle;
            case TEMPORAL -> dynamicTemporalHandle(this.device.temporalMipBiasUnits());
            case OFF -> this.nativeHandle;
        };
        return MetalNativeBridge.isNullHandle(selected) ? this.nativeHandle : selected;
    }

    private MemorySegment dynamicTemporalHandle(final int biasUnits) {
        if (biasUnits == 0) return this.nativeHandle;
        int index = -biasUnits;
        MemorySegment handle = this.dynamicTemporalHandles[index];
        if (handle == null) {
            handle = tryCreateTemporalHandle(this.device, MTLSamplerAddressMode.from(this.addressModeU),
                    MTLSamplerAddressMode.from(this.addressModeV), MTLSamplerMinMagFilter.from(this.minFilter),
                    MTLSamplerMinMagFilter.from(this.magFilter), toMtlMipFilter(this.maxLod),
                    this.compareFunction, Math.max(1, this.maxAnisotropy), toMtlMaxLodClamp(this.maxLod),
                    biasUnits / 64.0);
            this.dynamicTemporalHandles[index] = handle;
        }
        return handle;
    }

    /** Encoded material maps select their integer mip explicitly; temporal color bias must
     * not blend a LabPBR material ID or the 255 no-emission sentinel between mip levels. */
    MemorySegment unbiasedNativeHandle() {
        return this.nativeHandle;
    }

    private static MemorySegment createNativeHandle(
            final MetalDevice device,
            final MTLSamplerAddressMode addressModeU,
            final MTLSamplerAddressMode addressModeV,
            final MTLSamplerMinMagFilter minFilter,
            final MTLSamplerMinMagFilter magFilter,
            final MTLSamplerMipFilter mipFilter,
            final MTLCompareFunction compareFunction,
            final int maxAnisotropy,
            final double maxLod,
            final double lodBias
    ) {
        MemorySegment handle = MetalNativeBridge.metallum_create_sampler(
                device.metalDeviceHandle(),
                addressModeU,
                addressModeV,
                minFilter,
                magFilter,
                mipFilter,
                compareFunction,
                maxAnisotropy,
                maxLod,
                lodBias
        );
        if (MetalNativeBridge.isNullHandle(handle)) {
            throw new IllegalStateException("Metal failed to create a sampler");
        }
        return handle;
    }

    private static MemorySegment tryCreateTemporalHandle(
            final MetalDevice device,
            final MTLSamplerAddressMode addressModeU,
            final MTLSamplerAddressMode addressModeV,
            final MTLSamplerMinMagFilter minFilter,
            final MTLSamplerMinMagFilter magFilter,
            final MTLSamplerMipFilter mipFilter,
            final MTLCompareFunction compareFunction,
            final int maxAnisotropy,
            final double maxLod,
            final double lodBias
    ) {
        try {
            return createNativeHandle(
                    device, addressModeU, addressModeV, minFilter, magFilter, mipFilter,
                    compareFunction, maxAnisotropy, maxLod, lodBias
            );
        } catch (RuntimeException ignored) {
            // This is an optional visual-quality variant. The unbiased sampler
            // remains valid and is selected if a device cannot allocate it.
            return MemorySegment.NULL;
        }
    }

    private void queueResourceRelease(final MemorySegment handle) {
        if (!MetalNativeBridge.isNullHandle(handle)) {
            this.device.queueResourceRelease(handle);
        }
    }

    private static MTLSamplerMipFilter toMtlMipFilter(final OptionalDouble maxLod) {
        return maxLod.orElse(1000.0) > 0.25 ? MTLSamplerMipFilter.Linear : MTLSamplerMipFilter.Nearest;
    }

    private static double toMtlMaxLodClamp(final OptionalDouble maxLod) {
        return Math.max(0.25, maxLod.orElse(1000.0));
    }
}
