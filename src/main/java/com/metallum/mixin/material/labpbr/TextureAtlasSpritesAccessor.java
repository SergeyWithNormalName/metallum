package com.metallum.mixin.material.labpbr;

import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.jspecify.annotations.Nullable;

import java.util.List;

@Mixin(TextureAtlas.class)
public interface TextureAtlasSpritesAccessor {
    @Accessor("sprites") @Nullable List<TextureAtlasSprite> metallum$getSprites();
}
