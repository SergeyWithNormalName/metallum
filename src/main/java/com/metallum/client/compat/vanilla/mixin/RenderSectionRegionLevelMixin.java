package com.metallum.client.compat.vanilla.mixin;

import com.metallum.client.compat.vanilla.VanillaTerrainSectionData;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(RenderSectionRegion.class)
interface RenderSectionRegionLevelMixin extends VanillaTerrainSectionData.RegionLevel {
    @Override @Accessor("level")
    ClientLevel metallum$level();
}
