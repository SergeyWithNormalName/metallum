package com.metallum.mixin.render;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/** Leave the Overworld to CloudRenderer. Skip registration of DH's box groups altogether. */
@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.core.level.AbstractDhLevel", remap = false)
abstract class DistantCloudLayerMixin {
    @WrapOperation(method = "runRepoReliantSetup", require = 0,
            at = @At(value = "INVOKE", target = "Ljava/lang/String;contains(Ljava/lang/CharSequence;)Z"))
    private boolean metallum$customCloudDimension(String configured, CharSequence dimension,
                                                    Operation<Boolean> original) {
        return !"minecraft:overworld".contentEquals(dimension) && original.call(configured, dimension);
    }
}
