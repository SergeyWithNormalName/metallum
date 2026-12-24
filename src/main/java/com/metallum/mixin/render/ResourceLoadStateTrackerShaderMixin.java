package com.metallum.mixin.render;

import com.metallum.client.lighting.shader.AdvancedLightingPreflightGate;
import com.metallum.client.metal.render.MetalDevice;
import com.metallum.client.renderer.terrain.TerrainBackendBridge;
import net.minecraft.client.ResourceLoadStateTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ResourceLoadStateTracker.class)
abstract class ResourceLoadStateTrackerShaderMixin {
    @Inject(method = "finishReload", at = @At("HEAD"))
    private void metallum$finishShaderReload(CallbackInfo ci) {
        MetalDevice device = MetalDevice.getInstance();
        if (device == null || !AdvancedLightingPreflightGate.hasPendingCandidate()) return;
        boolean nativeTerrainReady = AdvancedLightingPreflightGate.shouldCompileAdvancedVariants()
                && TerrainBackendBridge.installed().map(backend -> backend.preflight(device)).orElse(false);
        AdvancedLightingPreflightGate.commitCandidate(nativeTerrainReady);
    }
}
