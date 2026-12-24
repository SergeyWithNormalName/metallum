package com.metallum.client.compat.sodium.mixin;

import com.metallum.client.lighting.reflection.geometry.GeometryReflectionScene;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.TextureAtlas;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Final atlas publication retires even tasks created during the reload transaction. */
@Mixin(TextureAtlas.class)
abstract class GeometryReflectionAtlasMixin {
    @Inject(method = "upload", at = @At("TAIL"))
    private void metallum$geometryAtlasPublished(SpriteLoader.Preparations preparations, CallbackInfo ci) {
        TextureAtlas atlas = (TextureAtlas)(Object)this;
        if (TextureAtlas.LOCATION_BLOCKS.equals(atlas.location())
                || net.minecraft.client.renderer.Sheets.CHEST_SHEET.equals(atlas.location())) GeometryReflectionScene.global().reload();
    }
}
