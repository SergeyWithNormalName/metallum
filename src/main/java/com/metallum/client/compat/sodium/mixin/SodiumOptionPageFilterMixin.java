package com.metallum.client.compat.sodium.mixin;

import com.metallum.client.metal.render.MetalDevice;
import net.caffeinemc.mods.sodium.api.config.structure.OptionGroupBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.OptionPageBuilder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(targets = "net.caffeinemc.mods.sodium.client.config.builder.OptionPageBuilderImpl", remap = false)
public abstract class SodiumOptionPageFilterMixin {
    @Inject(method = "addOptionGroup", at = @At("HEAD"), cancellable = true)
    private void metallum$skipEmptyMetalGroup(final OptionGroupBuilder group,
                                             final CallbackInfoReturnable<OptionPageBuilder> callback) {
        // Filtering Metal-incompatible controls can remove the last option in a group.
        if (MetalDevice.getInstance() != null && group instanceof SodiumOptionGroupAccessor accessor
                && accessor.metallum$getOptions().isEmpty()) {
            callback.setReturnValue((OptionPageBuilder) (Object) this);
        }
    }
}
