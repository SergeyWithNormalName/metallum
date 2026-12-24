package com.metallum.mixin.render;

import com.llamalad7.mixinextras.expression.Definition;
import com.llamalad7.mixinextras.expression.Expression;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.metallum.client.metal.render.DistantHorizonsFade;
import com.metallum.client.metal.render.DistantWaterComposite;
import com.metallum.client.metal.render.MetalDevice;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Blaze inherits Minecraft's jittered projection. Suppress only its
 * additional eight-phase vertex offset. The separate LodRenderer read
 * still controls coverage, edge filtering and sharpening as configured.
 * The separate Bayer mask is redundant during the two-pass color fade.
 */
@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.common.render.blaze.BlazeDhTerrainRenderer", remap = false)
abstract class DistantTemporalMixin {
    // DH 3.4.1 updates the index twice before writing it into vertSharedUniformBlock.
    // Observe the actual value (including -1), never advance a second counter.
    @ModifyExpressionValue(method = "render", require = 0, at = @At(value = "FIELD",
            target = "Lcom/seibel/distanthorizons/common/render/blaze/BlazeDhTerrainRenderer;frameIndexMod8:I",
            opcode = Opcodes.GETFIELD, ordinal = 2))
    private int metallum$observeLodJitter(int phase) {
        MetalDevice device = MetalDevice.getInstance();
        if (device != null) DistantWaterComposite.recordJitter(device.currentSubmitIndex(), phase);
        return phase;
    }

    @Definition(id = "antiAlias", field = "Lcom/seibel/distanthorizons/core/config/Config$Client$Advanced$Graphics;enableAntiAliasing:Lcom/seibel/distanthorizons/core/config/types/ConfigEntry;", remap = false)
    @Definition(id = "get", method = "Lcom/seibel/distanthorizons/core/config/types/ConfigEntry;get()Ljava/lang/Object;", remap = false)
    @Expression("antiAlias.get()")
    @ModifyExpressionValue(method = "render", require = 0, at = @At("MIXINEXTRAS:EXPRESSION"))
    private Object metallum$sharedTemporalJitter(Object configured) {
        MetalDevice device = MetalDevice.getInstance();
        return device != null && device.temporalUpscalingActive() ? Boolean.FALSE : configured;
    }

    @Definition(id = "dither", field = "Lcom/seibel/distanthorizons/core/config/Config$Client$Advanced$Graphics$Quality;ditherDhFade:Lcom/seibel/distanthorizons/core/config/types/ConfigEntry;", remap = false)
    @Definition(id = "get", method = "Lcom/seibel/distanthorizons/core/config/types/ConfigEntry;get()Ljava/lang/Object;", remap = false)
    @Expression("dither.get()")
    @ModifyExpressionValue(method = "render", require = 0, at = @At("MIXINEXTRAS:EXPRESSION"))
    private Object metallum$smoothOverlap(Object configured) {
        return Boolean.TRUE.equals(configured) && DistantHorizonsFade.smoothOverlap()
                ? Boolean.FALSE : configured;
    }
}
