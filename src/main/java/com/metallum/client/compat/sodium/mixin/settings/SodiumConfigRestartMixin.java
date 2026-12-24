package com.metallum.client.compat.sodium.mixin.settings;

import com.metallum.client.restart.SettingsRestart;
import net.caffeinemc.mods.sodium.client.config.ConfigManager;
import net.caffeinemc.mods.sodium.client.config.structure.Config;
import net.caffeinemc.mods.sodium.client.gui.VideoSettingsScreen;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = Config.class, remap = false)
abstract class SodiumConfigRestartMixin {
    @Inject(method = "applyAllOptions", at = @At("HEAD"))
    private void metallum$beforeSodiumApply(final CallbackInfo ci) {
        if ((Object) this == ConfigManager.CONFIG) SettingsRestart.captureInitialSettings();
    }

    @Inject(method = "applyAllOptions", at = @At("RETURN"))
    private void metallum$afterSodiumApply(final CallbackInfo ci) {
        if ((Object) this != ConfigManager.CONFIG) return;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft != null && minecraft.gui.screen() instanceof VideoSettingsScreen screen) {
            SettingsRestart.offer(minecraft, screen, false);
        }
    }
}
