package com.metallum.mixin.material.labpbr;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(TextureAtlasSprite.class)
public interface TextureAtlasSpritePaddingAccessor {
    @Accessor("padding") int metallum$getPadding();
}
