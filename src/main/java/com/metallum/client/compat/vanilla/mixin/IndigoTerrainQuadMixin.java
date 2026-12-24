package com.metallum.client.compat.vanilla.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.metallum.client.compat.vanilla.VanillaTerrainVertexMetadata;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadView;
import org.spongepowered.asm.mixin.Mixin;

/** Attaches material metadata to the quads Fabric's renderer sends into Minecraft's section buffers. */
@Mixin(targets = "net.fabricmc.fabric.impl.client.indigo.renderer.mesh.QuadViewImpl", remap = false)
abstract class IndigoTerrainQuadMixin {
    @WrapMethod(method = "buffer(ILcom/mojang/blaze3d/vertex/VertexConsumer;)V")
    private void metallum$bufferTerrainQuad(int overlay, VertexConsumer consumer, Operation<Void> original) {
        var metadata = VanillaTerrainVertexMetadata.worker();
        if (consumer instanceof BufferBuilder && metadata.collectingBlock()) {
            metadata.bufferFabricQuad((QuadView) this, overlay, consumer, original);
        } else {
            original.call(overlay, consumer);
        }
    }
}
