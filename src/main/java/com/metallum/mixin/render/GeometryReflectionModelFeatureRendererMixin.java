package com.metallum.mixin.render;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionModelCapture;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Observes the shared vanilla model-emission seam instead of renderer/entity subclasses. */
@Mixin(ModelFeatureRenderer.class)
abstract class GeometryReflectionModelFeatureRendererMixin {
    @Inject(method = "prepareModel", at = @At("HEAD"))
    private <S> void metallum$beginModelCapture(ModelFeatureRenderer.Submit<S> submit, CallbackInfo ci) {
        GeometryReflectionModelCapture.beginModel(submit);
    }

    @ModifyArg(
            method = "prepareModel",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/texture/TextureAtlasSprite;wrap(Lcom/mojang/blaze3d/vertex/VertexConsumer;)Lcom/mojang/blaze3d/vertex/VertexConsumer;"),
            index = 0,
            require = 1
    )
    private VertexConsumer metallum$captureBeforeSpriteMapping(VertexConsumer consumer) {
        return GeometryReflectionModelCapture.wrap(consumer);
    }

    @ModifyArg(
            method = "prepareModel",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/model/Model;renderToBuffer(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;III)V"),
            index = 1,
            require = 1
    )
    private VertexConsumer metallum$captureEmittedVertices(VertexConsumer consumer) {
        return GeometryReflectionModelCapture.wrap(consumer);
    }

    @Inject(method = "prepareModel", at = @At("RETURN"))
    private <S> void metallum$endModelCapture(ModelFeatureRenderer.Submit<S> submit, CallbackInfo ci) {
        GeometryReflectionModelCapture.endModel();
    }
}
