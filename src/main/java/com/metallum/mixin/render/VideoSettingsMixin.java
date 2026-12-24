package com.metallum.mixin.render;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.metallum.client.gui.MetallumSettingsScreen;
import com.metallum.client.metal.render.MetalDevice;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Arrays;

@Mixin(VideoSettingsScreen.class)
abstract class VideoSettingsMixin extends OptionsSubScreen {
    protected VideoSettingsMixin(final Screen parent, final Options options, final Component title) {
        super(parent, options, title);
    }

    @ModifyReturnValue(method = "qualityOptions", at = @At("RETURN"))
    private static OptionInstance<?>[] metallum$hideVanillaQualityOptions(
            final OptionInstance<?>[] options, final Options source
    ) {
        if (MetalDevice.getInstance() == null) {
            return options;
        }
        return Arrays.stream(options)
                .filter(option -> option != source.improvedTransparency() && option != source.entityShadows())
                .toArray(OptionInstance<?>[]::new);
    }

    @Inject(method = "addOptions", at = @At("HEAD"))
    private void metallum$addSettingsButton(final CallbackInfo ci) {
        if (!FabricLoader.getInstance().isModLoaded("sodium")) {
            list.addBig(Button.builder(Component.translatable("metallum.options.page"), button ->
                    minecraft.gui.setScreen(new MetallumSettingsScreen(this))).build());
        }
    }
}
