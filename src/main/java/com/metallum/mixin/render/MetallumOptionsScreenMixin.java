package com.metallum.mixin.render;

import com.metallum.client.gui.MetallumSettingsScreen;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A finite header button leaves the two Sodium option rows untouched. */
@Mixin(OptionsScreen.class)
abstract class MetallumOptionsScreenMixin extends Screen {
    protected MetallumOptionsScreenMixin(final Component title) { super(title); }
    @Inject(method = "init", at = @At("TAIL"))
    private void metallum$settingsButton(final CallbackInfo callback) {
        // setScreenAndShow forces renderFrame(false) synchronously, nesting a frame inside this click.
        addRenderableWidget(Button.builder(Component.translatable("metallum.options.page"), ignored ->
                minecraft.gui.setScreen(new MetallumSettingsScreen(this)))
                .bounds(width - 86, 4, 82, 20).build());
    }
}
