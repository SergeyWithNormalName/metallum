package com.metallum.mixin.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionModelCapture;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Records a bounded owner prepass while the shared level submit storage is populated. */
@Mixin(SubmitNodeStorage.class)
abstract class GeometryReflectionOwnerAdmissionMixin {
    @Inject(method = "submitModel", at = @At("HEAD"), require = 1)
    private <S> void metallum$collectReflectionOwner(Model<? super S> model, S state, PoseStack poseStack,
            RenderType renderType, int lightCoords, int overlayCoords, int tintedColor,
            TextureAtlasSprite sprite, int outlineColor, ModelFeatureRenderer.CrumblingOverlay crumblingOverlay,
            CallbackInfo ci) {
        GeometryReflectionModelCapture.collectAdmissionCandidate(
                (SubmitNodeStorage) (Object) this, state, renderType);
    }
}
