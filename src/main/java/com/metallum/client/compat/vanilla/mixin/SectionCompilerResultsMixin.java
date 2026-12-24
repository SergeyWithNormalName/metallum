package com.metallum.client.compat.vanilla.mixin;

import com.metallum.client.compat.vanilla.VanillaTerrainSectionData;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(SectionCompiler.Results.class)
abstract class SectionCompilerResultsMixin implements VanillaTerrainSectionData.Slot {
    @Unique private VanillaTerrainSectionData metallum$terrainData;

    @Override
    public VanillaTerrainSectionData metallum$takeTerrainData() {
        var data = metallum$terrainData;
        metallum$terrainData = null;
        return data;
    }

    @Override
    public void metallum$setTerrainData(VanillaTerrainSectionData data) {
        metallum$terrainData = data;
    }
}
