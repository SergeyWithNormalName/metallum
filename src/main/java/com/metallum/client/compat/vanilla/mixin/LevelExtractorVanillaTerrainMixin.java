package com.metallum.client.compat.vanilla.mixin;

import com.metallum.client.gi.live.GiLiveRuntime;
import com.metallum.client.gi.semantic.GiSemanticController;
import com.metallum.client.lighting.AdvancedLightingRuntime;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionRuntime;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionScene;
import com.metallum.client.voxel.VoxelClipmapController;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.util.Mth;
import net.minecraft.core.SectionPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelExtractor.class)
abstract class LevelExtractorVanillaTerrainMixin {
    @Shadow private ClientLevel level;

    @Inject(method = "setLevel", at = @At("HEAD"))
    private void metallum$closeVanillaGi(ClientLevel next, CallbackInfo ci) {
        if (level != null && level != next) GiSemanticController.global().closeWorld(level);
    }

    @Inject(method = "setLevel", at = @At("RETURN"))
    private void metallum$openVanillaGi(ClientLevel next, CallbackInfo ci) {
        if (next != null && GiLiveRuntime.isRequested()) {
            GiSemanticController.global().openWorld(next, next.dimension().identifier().toString());
        }
    }

    @Inject(method = "setSectionDirty(IIIZ)V", at = @At("HEAD"))
    private void metallum$invalidateReflectionInputs(int x, int y, int z, boolean important, CallbackInfo ci) {
        if (level != null && GeometryReflectionRuntime.computeSourcesActive()) {
            GeometryReflectionScene.global().invalidateMeshInputMutation(level, SectionPos.asLong(x, y, z));
        }
    }

    @Inject(method = "extractVisibleEntities", at = @At("HEAD"))
    private void metallum$positionVanillaTerrain(Camera camera, Frustum frustum, DeltaTracker delta,
                                            LevelRenderState state, CallbackInfo ci) {
        if (level == null) return;
        var p = camera.position();
        if (AdvancedLightingRuntime.shouldCollect()) {
            VoxelClipmapController.global().updateCamera(level, p.x(), p.y(), p.z());
        }
        if (GiLiveRuntime.isRequested()) {
            GiSemanticController.global().updateCamera(
                    level, Mth.floor(p.x), Mth.floor(p.y), Mth.floor(p.z), true);
        }
    }
}
