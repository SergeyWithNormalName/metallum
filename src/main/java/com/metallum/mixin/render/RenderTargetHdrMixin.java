package com.metallum.mixin.render;

import com.metallum.client.hdr.HdrSceneState;
import com.metallum.client.hdr.MetallumMaterialState;
import com.metallum.client.metal.render.MetalHdrFrame;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.pipeline.MainTarget;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.textures.GpuTexture;
import java.util.function.Supplier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Gives every FP16 scene RenderTarget an attachment-owned clear contract. */
@Mixin(RenderTarget.class)
abstract class RenderTargetHdrMixin {
    @Shadow
    protected GpuTexture colorTexture;

    @Shadow @Final
    protected GpuFormat format;

    @Redirect(method = "createBuffers", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/systems/GpuDevice;createTexture(Ljava/util/function/Supplier;ILcom/mojang/blaze3d/GpuFormat;IIII)Lcom/mojang/blaze3d/textures/GpuTexture;",
            ordinal = 1), require = 1)
    private GpuTexture metallum$allocateResizedPrimaryColor(final GpuDevice device, final Supplier<String> label,
            final int usage, final GpuFormat format, final int width, final int height,
            final int layers, final int mips) {
        if (((Object) this) instanceof MainTarget) {
            return MetalHdrFrame.allocatePrimarySceneColor(device, label, usage, format, width, height, layers, mips);
        }
        return device.createTexture(label, usage, format, width, height, layers, mips);
    }

    @Inject(method = "createBuffers", at = @At("RETURN"))
    private void metallum$markFp16SceneColorAfterAllocation(
            final int width,
            final int height,
            final CallbackInfo ci
    ) {
        boolean legacyFp16Scene = HdrSceneState.isRequested()
                && this.format == GpuFormat.RGBA16_FLOAT;
        boolean materialMainScene = MetallumMaterialState.isRequested()
                && ((Object) this) instanceof MainTarget;
        if ((legacyFp16Scene || materialMainScene)
                && this.colorTexture != null) {
            MetalHdrFrame.markSceneColor(this.colorTexture);
        }
    }
}
