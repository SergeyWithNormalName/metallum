package com.metallum.client.compat.sodium.mixin;

import com.metallum.client.compat.sodium.SodiumZeroSkyRegionAccess;
import com.metallum.client.compat.sodium.SodiumWaterCensus;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSection;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = RenderRegion.class, remap = false)
abstract class RenderRegionZeroSkyMixin implements SodiumZeroSkyRegionAccess {
    @Shadow @Final private RenderSection[] sections;
    @Unique private final int[] metallum$zeroSkyMasks = new int[RenderRegion.REGION_SIZE];
    @Override public int metallum$reflectionReceivers(int sectionIndex) {
        if (sectionIndex < 0 || sectionIndex >= this.sections.length) return SodiumWaterCensus.UNKNOWN_PASSES;
        return SodiumWaterCensus.state(this.sections[sectionIndex]);
    }
    @Inject(method = "addSection", at = @At("RETURN"))
    private void metallum$trackWaterSection(RenderSection section, CallbackInfo ci) {
        SodiumWaterCensus.put(section, SodiumWaterCensus.UNKNOWN_PASSES);
    }
    @Inject(method = "delete", at = @At("HEAD"))
    private void metallum$forgetDeletedSections(CallbackInfo ci) {
        for (RenderSection section : this.sections) {
            if (section != null) SodiumWaterCensus.remove(section);
        }
    }

    @Override public void metallum$setZeroSkyPassMask(int sectionIndex, int passMask) {
        this.metallum$zeroSkyMasks[sectionIndex] = passMask;
    }
    @Override public int metallum$getZeroSkyPassMask(int sectionIndex) {
        return this.metallum$zeroSkyMasks[sectionIndex];
    }
    @Inject(method = "removeSection", at = @At("HEAD"))
    private void metallum$clearRemovedZeroSkySection(RenderSection section, CallbackInfo ci) {
        SodiumWaterCensus.remove(section);
        this.metallum$zeroSkyMasks[section.getSectionIndex()] = 0;
    }
}
