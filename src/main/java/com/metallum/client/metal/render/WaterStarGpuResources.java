package com.metallum.client.metal.render;

import com.metallum.client.lighting.water.WaterStarReflection;
import com.metallum.client.metal.render.mtl.MTLRenderCommandEncoder;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTexture;

import java.util.OptionalDouble;

/** The star field is uploaded once and remains immutable for the lifetime of the device. */
final class WaterStarGpuResources implements AutoCloseable {
    private final MetalGpuTexture texture;
    private final MetalGpuSampler sampler;

    WaterStarGpuResources(MetalDevice device) {
        this.texture = (MetalGpuTexture) device.createTexture("Metallum reflected sky stars",
                GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                GpuFormat.R8_UNORM, WaterStarReflection.WIDTH, WaterStarReflection.HEIGHT, 1, 1);
        try {
            device.commandEncoder.writeToTexture(this.texture, WaterStarReflection.createCoverage(),
                    0, 0, 0, 0, WaterStarReflection.WIDTH, WaterStarReflection.HEIGHT);
            this.sampler = new MetalGpuSampler(device, AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE,
                    FilterMode.LINEAR, FilterMode.LINEAR, 1, OptionalDouble.empty());
        } catch (RuntimeException failure) {
            this.texture.close();
            throw failure;
        }
    }

    void bind(MTLRenderCommandEncoder encoder) {
        encoder.setTextureAndSampler(this.texture.nativeHandle(), this.sampler.nativeHandle(),
                WaterStarReflection.SLOT, MetalCompiledRenderPipeline.STAGE_FRAGMENT);
    }

    @Override
    public void close() {
        this.sampler.close();
        this.texture.close();
    }
}
