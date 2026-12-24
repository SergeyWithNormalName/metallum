package com.metallum.client.compat.sodium.mixin;

import java.util.List;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "net.caffeinemc.mods.sodium.client.config.builder.OptionGroupBuilderImpl", remap = false)
public interface SodiumOptionGroupAccessor {
    @Accessor("options")
    List<?> metallum$getOptions();
}
