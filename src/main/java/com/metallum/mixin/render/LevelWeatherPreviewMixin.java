package com.metallum.mixin.render;

import com.metallum.client.renderer.style.StyleWorldPreviewOverride;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Level.class)
abstract class LevelWeatherPreviewMixin {
    @Inject(method = "getRainLevel", at = @At("RETURN"), cancellable = true)
    private void metallum$overridePreviewRainLevel(final float delta, final CallbackInfoReturnable<Float> cir) {
        if (!StyleWorldPreviewOverride.hasWeatherOverride()) {
            return;
        }
        if ((Object) this instanceof ClientLevel && RenderSystem.isOnRenderThread()) {
            cir.setReturnValue(StyleWorldPreviewOverride.overrideRainLevel(cir.getReturnValueF()));
        }
    }

    @Inject(method = "getThunderLevel", at = @At("RETURN"), cancellable = true)
    private void metallum$overridePreviewThunderLevel(final float delta, final CallbackInfoReturnable<Float> cir) {
        if (!StyleWorldPreviewOverride.hasWeatherOverride()) {
            return;
        }
        if ((Object) this instanceof ClientLevel && RenderSystem.isOnRenderThread()) {
            cir.setReturnValue(StyleWorldPreviewOverride.overrideThunderLevel(cir.getReturnValueF()));
        }
    }
}
