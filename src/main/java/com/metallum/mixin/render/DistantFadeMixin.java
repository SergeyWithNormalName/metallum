package com.metallum.mixin.render;

import com.metallum.client.renderer.style.CaveHorizon;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// The separate fade pass must not blend the last outdoor texture
// back into full-detail terrain while the LOD draw is suppressed.
@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.core.api.internal.ClientApi", remap = false)
abstract class DistantFadeMixin {
    @Inject(method = {"renderFadePass"}, at = @At("HEAD"), cancellable = true, require = 0)
    private void metallum$skipEnclosedFade(CallbackInfo ci) {
        var frame = Minecraft.getInstance().gameRenderer.gameRenderState();
        if (CaveHorizon.enclosed(frame.levelRenderState.cameraRenderState.fogData)) ci.cancel();
    }
}
