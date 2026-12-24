package com.metallum.client.compat.sodium.mixin;

import com.metallum.client.lighting.reflection.geometry.GeometryReflectionRuntime;
import java.util.Deque;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Keeps page authority tied to the client column lifecycle. */
@Mixin(ClientLevel.class)
abstract class GeometryReflectionLevelMixin {
    @Unique private static final boolean metallum$accelerateLightQueue =
            GeometryReflectionRuntime.releasedOption("accelerateLightQueue");
    @Unique private static final int metallum$extraLightCallbacks = 24;
    @Unique private static final long metallum$extraLightBudgetNanos = 750_000L;
    @Unique private static final double metallum$movingBlocksPerSecond = 8.0;
    @Shadow @Final private Deque<Runnable> lightUpdateQueue;
    @Unique private Entity metallum$previousLightCamera;
    @Unique private Vec3 metallum$previousLightPosition;
    @Unique private long metallum$previousLightSample;

    @Inject(method = "update()V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/lighting/LevelLightEngine;runLightUpdates()I"), require = 1, allow = 1)
    private void metallum$advanceReflectionLightInputs(CallbackInfo ci) {
        if (!metallum$accelerateLightQueue || !GeometryReflectionRuntime.pagedTerrainEnabled()) return;
        Minecraft client = Minecraft.getInstance();
        if (client.level != (Object)this || !client.isSameThread()) return;

        long now = System.nanoTime();
        Entity camera = client.getCameraEntity();
        Vec3 position = camera == null ? null : camera.position();
        long elapsed = now - metallum$previousLightSample;
        boolean moving = position != null && camera == metallum$previousLightCamera
                && metallum$previousLightPosition != null && elapsed > 0 && elapsed < 500_000_000L
                && Math.sqrt(position.distanceToSqr(metallum$previousLightPosition))
                        >= metallum$movingBlocksPerSecond * (elapsed * 1.0e-9);
        metallum$previousLightCamera = camera;
        metallum$previousLightPosition = position;
        metallum$previousLightSample = now;
        if (!moving || !GeometryReflectionRuntime.active() || lightUpdateQueue.isEmpty()) return;

        // Preserve vanilla's callback order and its single subsequent propagation.
        long start = System.nanoTime();
        for (int count = 0; count < metallum$extraLightCallbacks
                && System.nanoTime() - start < metallum$extraLightBudgetNanos; count++) {
            Runnable callback = lightUpdateQueue.pollFirst();
            if (callback == null) break;
            callback.run();
        }
    }
}
