package com.metallum.mixin.render;

import com.metallum.client.hdr.HdrSceneState;
import com.metallum.client.hdr.MetallumMaterialState;
import com.metallum.client.metal.render.MetalHdrFrame;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.pipeline.MainTarget;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.textures.GpuTexture;
import java.util.function.Supplier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MainTarget.class)
abstract class MainTargetMixin {
    @Redirect(
            method = "allocateColorAttachment(Lcom/mojang/blaze3d/pipeline/MainTarget$Dimension;)Lcom/mojang/blaze3d/textures/GpuTexture;",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/systems/GpuDevice;createTexture(Ljava/util/function/Supplier;ILcom/mojang/blaze3d/GpuFormat;IIII)Lcom/mojang/blaze3d/textures/GpuTexture;",
                    ordinal = 0
            ),
            require = 1
    )
    private GpuTexture metallum$allocateMainTargetColor(final GpuDevice device, final Supplier<String> label,
            final int usage, final GpuFormat original, final int width, final int height,
            final int layers, final int mips) {
        GpuFormat format = HdrSceneState.isRequested() || MetallumMaterialState.requiresFp16Scene()
                ? GpuFormat.RGBA16_FLOAT
                : original;
        return MetalHdrFrame.allocatePrimarySceneColor(device, label, usage, format, width, height, layers, mips);
    }

    @Inject(method = "<init>(II)V", at = @At("RETURN"))
    private void metallum$persistMainTargetFormat(final int width, final int height, final CallbackInfo ci) {
        if (HdrSceneState.isRequested() || MetallumMaterialState.isRequested()) {
            // MainTarget's private initial allocator is separate from the
            // inherited resize path. Keep RenderTarget.format in sync so a
            // resize/fullscreen transition cannot silently return to RGBA8.
            if (HdrSceneState.isRequested() || MetallumMaterialState.requiresFp16Scene()) {
                ((RenderTargetAccessor) this).metallum$setFormat(GpuFormat.RGBA16_FLOAT);
            }
            MetalHdrFrame.markSceneColor(((MainTarget) (Object) this).getColorTexture());
            com.metallum.Metallum.LOGGER.info(
                    "MainTarget scene contract: {}, format: {}",
                    MetallumMaterialState.isRequested()
                            ? MetallumMaterialState.requiresFp16Scene()
                                    ? "METALLUM_HDR_ACTUAL_RADIANCE"
                                    : "METALLUM_SDR_LINEAR"
                            : "LEGACY",
                    ((MainTarget) (Object) this).getColorTexture().getFormat()
            );
        }
    }
}
