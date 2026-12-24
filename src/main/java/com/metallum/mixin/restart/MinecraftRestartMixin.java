package com.metallum.mixin.restart;

import com.metallum.client.restart.SettingsRestart;
import net.minecraft.client.GameLoadCookie;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
abstract class MinecraftRestartMixin {
    @ModifyVariable(method = "onGameLoadFinished", at = @At("HEAD"), argsOnly = true)
    private GameLoadCookie metallum$resumeAfterRestart(final GameLoadCookie cookie) {
        return SettingsRestart.resume((Minecraft) (Object) this, cookie);
    }

    @Inject(method = "exitWorldAndClose", at = @At("RETURN"))
    private void metallum$finishSettingsRestart(final CallbackInfo ci) {
        SettingsRestart.onCleanShutdown();
    }
}
