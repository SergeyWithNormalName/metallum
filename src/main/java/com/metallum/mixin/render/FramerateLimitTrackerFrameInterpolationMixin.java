package com.metallum.mixin.render;

import com.metallum.client.metal.render.MetalDevice;
import com.metallum.client.metalfx.MetalFxRenderSettings;
import com.metallum.client.metalfx.MetalFxUpscaling;
import com.mojang.blaze3d.platform.FramerateLimitTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Applies the MetalFX output target or FI source ceiling during gameplay. */
@Mixin(FramerateLimitTracker.class)
abstract class FramerateLimitTrackerFrameInterpolationMixin {
    @Inject(method = "getFramerateLimit", at = @At("RETURN"), cancellable = true)
    private void metallum$applyFrameInterpolationSourceLimit(
            final CallbackInfoReturnable<Integer> cir
    ) {
        if (!MetalFxUpscaling.isFpsLimitActive()) return;
        FramerateLimitTracker tracker = (FramerateLimitTracker) (Object) this;
        if (tracker.getThrottleReason() != FramerateLimitTracker.FramerateThrottleReason.NONE) return;

        int sourceLimit = MetalDevice.getInstance().frameInterpolationSourceLimitHz();
        cir.setReturnValue(sourceLimit > 0 ? sourceLimit : MetalFxRenderSettings.getTargetFps());
    }
}
