package com.metallum.client.compat.sodium.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.metallum.client.gi.semantic.GiSemanticController;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionRuntime;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionWorldDispatchScope;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionScene;
import com.metallum.client.compat.sodium.SodiumRelightCauseTracker;
import com.metallum.client.compat.sodium.SodiumRelightRebuildCause;
import net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/** Classifies forwarded mesh-input changes before Sodium schedules a replacement. */
@Mixin(value = SodiumWorldRenderer.class, remap = false)
abstract class GeometryReflectionDirtyMixin {
    @Shadow private ClientLevel level;
    @Shadow private RenderSectionManager renderSectionManager;

    @WrapMethod(method = "scheduleRebuildForChunk(IIIZ)V", remap = false, require = 1, allow = 1)
    private void metallum$recordMeshInputBeforeDispatch(int x, int y, int z, boolean changed,
            Operation<Void> original) {
        ClientLevel world = this.level;
        RenderSectionManager manager = this.renderSectionManager;
        if (world == null) {
            original.call(x, y, z, changed);
            return;
        }
        long key = SectionPos.asLong(x, y, z);
        boolean lightingOnly = GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.FULL
                && SodiumRelightCauseTracker.classify(x, y, z) == SodiumRelightRebuildCause.LIGHT_ONLY;
        if (!lightingOnly) GeometryReflectionScene.global().invalidateMeshInputMutation(world, key);
        else GeometryReflectionScene.global().invalidateDetachedTerrainLighting(world, key);
        try {
            GiSemanticController.global().markMeshInputDirty(
                    world, world.dimension().identifier().toString(), key);
        } catch (RuntimeException ignored) {
            // Reflection source invalidation above remains authoritative if the optional GI ledger fails.
        }
        if (manager == null) {
            original.call(x, y, z, changed);
            return;
        }
        try (var scope = GeometryReflectionWorldDispatchScope.enter(manager, world, key)) {
            original.call(x, y, z, changed);
        }
    }
}
