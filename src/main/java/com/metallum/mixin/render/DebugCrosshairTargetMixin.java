package com.metallum.mixin.render;

import com.metallum.client.hdr.HdrUiRenderTarget;
import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.renderer.DebugCrosshairRenderer;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(DebugCrosshairRenderer.class)
abstract class DebugCrosshairTargetMixin {
    @Redirect(method = "render", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/GameRenderer;mainRenderTarget()Lcom/mojang/blaze3d/pipeline/RenderTarget;"))
    private RenderTarget metallum$crosshairTarget(GameRenderer renderer) {
        RenderTarget ui = HdrUiRenderTarget.activeTarget();
        return ui != null ? ui : renderer.mainRenderTarget();
    }
}
