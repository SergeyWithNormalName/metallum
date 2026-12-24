package com.metallum.mixin.render;

import com.metallum.client.renderer.style.StyleWorldPreviewOverride;
import net.minecraft.client.ClientClockManager;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Holder;
import net.minecraft.world.clock.WorldClock;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ClientClockManager.class)
abstract class ClientClockManagerMixin {
    @Inject(method = "getTotalTicks", at = @At("RETURN"), cancellable = true)
    private void metallum$applyStylePreviewTimeOverride(
            final Holder<WorldClock> definition,
            final CallbackInfoReturnable<Long> cir
    ) {
        if (!StyleWorldPreviewOverride.hasTimeOverride()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.isSameThread()) {
            cir.setReturnValue(StyleWorldPreviewOverride.applyTimeTickOverride(cir.getReturnValueJ()));
        }
    }
}
