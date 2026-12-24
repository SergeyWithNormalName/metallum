package com.metallum.client.compat.vanilla.mixin;

import com.metallum.client.metal.render.HalfDiffuseRenderer;
import com.metallum.client.metal.render.SparseSolidMissCapture;
import com.metallum.client.metal.render.WaterReducedReflectionRenderer;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Supply the auxiliary attachment formats before the vanilla render pass validates them. */
@Mixin(ChunkSectionsToRender.class)
abstract class ChunkSectionsNativeReplayMixin {
    @ModifyArg(method = "renderGroup", at = @At(value = "INVOKE", target =
            "Lcom/mojang/blaze3d/systems/RenderPass;setPipeline(Lcom/mojang/blaze3d/pipeline/RenderPipeline;)V"))
    private RenderPipeline metallum$replayPipeline(RenderPipeline original) {
        var pipeline = HalfDiffuseRenderer.pipeline(WaterReducedReflectionRenderer.pipeline(original));
        return SparseSolidMissCapture.pipeline(pipeline);
    }
}
