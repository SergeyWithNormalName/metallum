package com.metallum.mixin.render;

import com.metallum.client.renderer.style.AtmosphereStylePolicy;
import com.metallum.client.renderer.style.CaveHorizon;
import net.minecraft.client.renderer.fog.FogData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(FogData.class)
abstract class CaveFogDataMixin implements CaveHorizon.State, AtmosphereStylePolicy.MistState {
    @Unique private boolean metallum$mist;

    @Override public boolean metallum$hasMist() { return metallum$mist; }
    @Override public void metallum$setMist(boolean enabled) { metallum$mist = enabled; }

    @Unique private boolean metallum$enclosed;

    @Override public boolean metallum$isEnclosed() { return metallum$enclosed; }
    @Override public void metallum$setEnclosed(boolean enclosed) { metallum$enclosed = enclosed; }
}
