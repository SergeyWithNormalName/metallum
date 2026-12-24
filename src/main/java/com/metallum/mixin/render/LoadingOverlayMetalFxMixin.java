package com.metallum.mixin.render;

import com.llamalad7.mixinextras.sugar.Local;
import com.metallum.client.metal.render.MetalDevice;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.LoadingOverlay;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LoadingOverlay.class)
abstract class LoadingOverlayMetalFxMixin {
    @Shadow private long fadeOutStart;

    // By the start of the fade the font and the material generation are available.
    // Present this message before the potentially long first MetalFX factory call.
    @Inject(method = "extractRenderState", at = @At("TAIL"))
    private void metallum$announceTemporalWarmup(CallbackInfo ci, @Local(argsOnly = true) GuiGraphicsExtractor graphics) {
        if (fadeOutStart < 0L) return;
        MetalDevice device = MetalDevice.getInstance();
        if (device == null || !device.requestLoadingWarmup()) return;
        var font = Minecraft.getInstance().font;
        int x = graphics.guiWidth() / 2;
        int y = graphics.guiHeight() - 32;
        graphics.centeredText(font, Component.translatable("metallum.loading.temporal"), x, y, 0xffffffff);
        graphics.centeredText(font, Component.translatable("metallum.loading.first_use"), x, y + 11, 0xffffffff);
    }
}
