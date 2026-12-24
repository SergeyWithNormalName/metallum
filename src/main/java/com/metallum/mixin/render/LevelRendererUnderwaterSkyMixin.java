package com.metallum.mixin.render;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.metallum.client.metal.render.MetalDevice;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.material.FogType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(LevelRenderer.class)
abstract class LevelRendererUnderwaterSkyMixin {
    @ModifyExpressionValue(
            method = "addSkyPass",
            at = @At(value = "FIELD",
                    target = "Lnet/minecraft/client/renderer/state/level/CameraEntityRenderState;doesMobEffectBlockSky:Z")
    )
    private boolean metallum$restoreUnderwaterSky(
            final boolean blocked,
            @Local(argsOnly = true) final CameraRenderState camera
    ) {
        if (blocked && camera.fogType == FogType.WATER && MetalDevice.getInstance() != null
                && Minecraft.getInstance().gameRenderer.mainCamera().entity() instanceof LivingEntity entity) {
            // Sodium marks a submerged camera as sky-blocked even without a mob effect.
            return entity.hasEffect(MobEffects.BLINDNESS) || entity.hasEffect(MobEffects.DARKNESS);
        }
        return blocked;
    }
}
