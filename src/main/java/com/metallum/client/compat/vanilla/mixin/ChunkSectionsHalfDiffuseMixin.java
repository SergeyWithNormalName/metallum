package com.metallum.client.compat.vanilla.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.metallum.client.metal.render.HalfDiffuseRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/** HalfDiffuse stores only SOLID samples. CUTOUT draws once in the scene pass. */
@Mixin(ChunkSectionsToRender.class)
abstract class ChunkSectionsHalfDiffuseMixin {
    @Unique private static final ChunkSectionLayer[] METALLUM_SOLID_ONLY = {ChunkSectionLayer.SOLID};

    @ModifyExpressionValue(method = "renderGroup", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/chunk/ChunkSectionLayerGroup;layers()"
                    + "[Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;"))
    private ChunkSectionLayer[] metallum$halfDiffuseLayers(ChunkSectionLayer[] original) {
        return HalfDiffuseRenderer.activeTarget() != null ? METALLUM_SOLID_ONLY : original;
    }
}
