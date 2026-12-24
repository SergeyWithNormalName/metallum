package com.metallum.client.compat.vanilla.mixin;

import com.metallum.client.compat.vanilla.VanillaTerrainVertexMetadata;
import com.mojang.blaze3d.vertex.BufferBuilder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(BufferBuilder.class)
abstract class BufferBuilderTerrainMetadataMixin {
    @ModifyVariable(method = "addVertex(FFFIFFIIFFF)V", at = @At("HEAD"), argsOnly = true, index = 8)
    private int metallum$terrainMetadata(int light, float x, float y) {
        return VanillaTerrainVertexMetadata.worker().packVertex(light, y);
    }
}
