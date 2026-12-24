package com.metallum.client.compat.vanilla.mixin;

import com.metallum.client.compat.vanilla.VanillaTerrainSectionData;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.TranslucencyPointOfView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(CompiledSectionMesh.class)
abstract class CompiledSectionMeshMixin implements VanillaTerrainSectionData.Slot {
    @Unique private VanillaTerrainSectionData metallum$terrainData;

    @Inject(method = "<init>(Lnet/minecraft/client/renderer/chunk/TranslucencyPointOfView;"
            + "Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;)V", at = @At("RETURN"))
    private void metallum$takeCompiledTerrain(TranslucencyPointOfView viewpoint, SectionCompiler.Results results,
                                               CallbackInfo ci) {
        metallum$terrainData = ((VanillaTerrainSectionData.Slot) (Object) results).metallum$takeTerrainData();
    }

    @Override
    public synchronized VanillaTerrainSectionData metallum$takeTerrainData() {
        var data = metallum$terrainData;
        metallum$terrainData = null;
        return data;
    }

    @Override
    public void metallum$setTerrainData(VanillaTerrainSectionData data) {
        metallum$terrainData = data;
    }
}
