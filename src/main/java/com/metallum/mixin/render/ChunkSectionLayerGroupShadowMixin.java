package com.metallum.mixin.render;

import com.metallum.client.metal.render.HalfDiffuseRenderer;
import com.metallum.client.metal.render.SunShadowRenderer;
import com.metallum.client.metal.render.WaterReducedReflectionRenderer;
import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Redirects Minecraft's reusable terrain draw groups during auxiliary terrain passes. */
@Mixin(ChunkSectionLayerGroup.class)
abstract class ChunkSectionLayerGroupShadowMixin {
    @Inject(method = "outputTarget", at = @At("HEAD"), cancellable = true)
    private void metallum$useSunShadowTarget(final CallbackInfoReturnable<RenderTarget> cir) {
        RenderTarget target = SunShadowRenderer.activeTarget();
        if (target == null) target = WaterReducedReflectionRenderer.activeTarget();
        if (target == null) target = HalfDiffuseRenderer.activeTarget();
        if (target != null) {
            cir.setReturnValue(target);
        }
    }
}
