package com.metallum.mixin.render;

import com.metallum.client.lighting.reflection.geometry.GeometryWaterSpriteBounds;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.TextureAtlas;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(TextureAtlas.class)
abstract class WaterSpriteBoundsMixin {
    @Inject(method = "upload", at = @At("TAIL"))
    private void metallum$publishWaterSprites(final SpriteLoader.Preparations preparations, final CallbackInfo ci) {
        GeometryWaterSpriteBounds.publish((TextureAtlas) (Object) this, preparations);
    }
}
