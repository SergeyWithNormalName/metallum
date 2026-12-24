package com.metallum.mixin.render;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** DH's setup otherwise saves OFF to options.txt, also disabling the cloud shadow field. */
@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.common.wrappers.minecraft.MinecraftClientWrapper", remap = false)
abstract class DistantCloudOptionsMixin {
    @Inject(method = "disableVanillaClouds", at = @At("HEAD"), cancellable = true, require = 0)
    private void metallum$keepCloudChoice(CallbackInfo ci) {
        ci.cancel();
    }
}
