package com.metallum.mixin.material.labpbr;

import com.metallum.client.material.labpbr.LabPbrAtlasRegistry;
import com.metallum.client.metal.render.MetalDevice;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.TextureAtlas;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(TextureAtlas.class)
abstract class LabPbrTextureAtlasMixin {
    @Inject(method = "upload", at = @At("TAIL"))
    private void metallum$publishLabPbrAtlases(SpriteLoader.Preparations preparations, CallbackInfo ci) {
        TextureAtlas atlas = (TextureAtlas) (Object) this;
        if (TextureAtlas.LOCATION_BLOCKS.equals(atlas.location())) {
            LabPbrAtlasRegistry.onBlockAtlasUploaded(atlas, preparations);
            MetalDevice device = MetalDevice.getInstance();
            if (device != null) {
                device.refreshTerrainMaterialShaders();
            }
        }
    }

    @Inject(method = "cycleAnimationFrames", at = @At("TAIL"))
    private void metallum$tickLabPbrAnimations(CallbackInfo ci) {
        TextureAtlas atlas = (TextureAtlas) (Object) this;
        if (TextureAtlas.LOCATION_BLOCKS.equals(atlas.location())) LabPbrAtlasRegistry.tickBlockAtlasAnimations();
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void metallum$closeLabPbrAtlases(CallbackInfo ci) {
        TextureAtlas atlas = (TextureAtlas) (Object) this;
        if (TextureAtlas.LOCATION_BLOCKS.equals(atlas.location())) LabPbrAtlasRegistry.onBlockAtlasClosed(atlas);
    }
}
