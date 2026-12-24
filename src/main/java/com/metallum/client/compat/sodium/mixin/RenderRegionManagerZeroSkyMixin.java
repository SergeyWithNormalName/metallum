package com.metallum.client.compat.sodium.mixin;

import com.metallum.client.compat.sodium.SodiumLightSidecar;
import com.metallum.client.compat.sodium.SodiumWaterCensus;
import com.metallum.client.compat.sodium.SodiumZeroSkyOutputAccess;
import com.metallum.client.compat.sodium.SodiumZeroSkyRegionAccess;
import net.caffeinemc.mods.sodium.client.render.chunk.UniformBufferManager;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.BuilderTaskOutput;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildOutput;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegionManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import java.util.Collection;
import java.util.IdentityHashMap;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSection;

@Mixin(value = RenderRegionManager.class, remap = false)
abstract class RenderRegionManagerZeroSkyMixin {
    @Inject(method = "uploadResults", at = @At("HEAD"))
    private void metallum$invalidateZeroSkyBeforeUpload(Collection<BuilderTaskOutput> outputs,
            UniformBufferManager uniforms, CallbackInfo ci) {
        for (BuilderTaskOutput result : outputs) if (result instanceof ChunkBuildOutput output) {
            SodiumWaterCensus.put(output.section, SodiumWaterCensus.UNKNOWN_PASSES);
            ((SodiumZeroSkyRegionAccess) output.section.getRegion())
                    .metallum$setZeroSkyPassMask(output.section.getSectionIndex(), 0);
        }
    }
    @Inject(method = "uploadResults", at = @At("RETURN"))
    private void metallum$publishZeroSkyAfterUpload(Collection<BuilderTaskOutput> outputs,
            UniformBufferManager uniforms, CallbackInfo ci) {
        // Duplicate outputs for one section can enqueue multiple uploads before Sodium
        // installs resident allocations. Do not infer which allocation wins.
        IdentityHashMap<RenderSection, Boolean> seen = new IdentityHashMap<>();
        for (BuilderTaskOutput result : outputs) if (result instanceof ChunkBuildOutput output) {
            if (seen.putIfAbsent(output.section, Boolean.FALSE) != null) seen.put(output.section, Boolean.TRUE);
        }
        for (BuilderTaskOutput result : outputs) if (result instanceof ChunkBuildOutput output
                && !output.section.isDisposed()) {
            SodiumWaterCensus.put(output.section, seen.get(output.section)
                    ? SodiumWaterCensus.UNKNOWN_PASSES : ((SodiumZeroSkyOutputAccess) output).metallum$reflectionReceivers());
            int mask = SodiumLightSidecar.isRuntimeActive() || seen.get(output.section)
                    ? 0 : ((SodiumZeroSkyOutputAccess) output).metallum$zeroSkyPassMask();
            ((SodiumZeroSkyRegionAccess) output.section.getRegion())
                    .metallum$setZeroSkyPassMask(output.section.getSectionIndex(), mask);
        }
    }
}
