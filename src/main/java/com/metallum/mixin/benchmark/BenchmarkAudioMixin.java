package com.metallum.mixin.benchmark;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.Options;
import net.minecraft.sounds.SoundSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Benchmark clients only. Leave the saved volume sliders untouched, even on a crash. */
@Mixin(Options.class)
abstract class BenchmarkAudioMixin {
    @ModifyReturnValue(method = "getSoundSourceVolume", at = @At("RETURN"))
    private float metallum$muteBenchmarkMaster(float volume, SoundSource source) {
        return source == SoundSource.MASTER ? 0.0f : volume;
    }
}
