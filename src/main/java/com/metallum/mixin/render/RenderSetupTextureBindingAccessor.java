package com.metallum.mixin.render;

import net.minecraft.resources.Identifier;
import com.mojang.blaze3d.textures.GpuSampler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import java.util.function.Supplier;

@Mixin(targets = "net.minecraft.client.renderer.rendertype.RenderSetup$TextureBinding")
public interface RenderSetupTextureBindingAccessor {
    @Accessor("location") Identifier metallum$getLocation();
    @Accessor("sampler") Supplier<GpuSampler> metallum$getSampler();
}
