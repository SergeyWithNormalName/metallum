package com.metallum.mixin.render;

import com.metallum.client.renderer.style.CaveHorizon;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Leave ClientApi.renderLodLayer running. It drains upload, cleanup and
// other render-thread tasks even while no LODs can be seen.
@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.core.render.renderer.LodRenderer", remap = false)
abstract class DistantTerrainMixin {
    @Inject(method = {"render", "renderDeferred"}, at = @At("HEAD"), cancellable = true, require = 0)
    private void metallum$skipEnclosedTerrain(CallbackInfo ci) {
        var frame = Minecraft.getInstance().gameRenderer.gameRenderState();
        if (CaveHorizon.enclosed(frame.levelRenderState.cameraRenderState.fogData)) ci.cancel();
    }
}
