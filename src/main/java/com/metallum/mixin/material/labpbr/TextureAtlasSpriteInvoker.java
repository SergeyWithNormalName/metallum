package com.metallum.mixin.material.labpbr;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(TextureAtlasSprite.class)
public interface TextureAtlasSpriteInvoker {
    @Invoker("<init>")
    static TextureAtlasSprite metallum$create(Identifier atlas, SpriteContents contents,
                                               int atlasWidth, int atlasHeight, int x, int y, int padding) {
        throw new AssertionError();
    }
}
