package com.metallum.mixin.render;

import com.metallum.client.lighting.reflection.geometry.GeometryReflectionModelCapture;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionRangeConfig;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/** Captures world features once; later hand/screen dispatcher passes must not publish model packets. */
@Mixin(LevelRenderer.class)
abstract class GeometryReflectionFeatureDispatcherMixin {
    @WrapOperation(method = "render", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher;prepareFrame(Lnet/minecraft/client/renderer/SubmitNodeStorage;)Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;"),
            require = 1, allow = 1)
    private FeatureRenderDispatcher.PreparedFrame metallum$captureWorldModelFeatures(
            FeatureRenderDispatcher dispatcher, SubmitNodeStorage submits,
            Operation<FeatureRenderDispatcher.PreparedFrame> original,
            @Local(argsOnly = true) CameraRenderState camera) {
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        var entities = ((LevelRenderer) (Object) this).entityRenderDispatcher();
        if (GeometryReflectionModelCapture.enabled() && level != null && camera.pos != null) {
            metallum$offerNearbyOwners(submits, minecraft, level, entities, camera.pos);
        }
        GeometryReflectionModelCapture.beginFrame(submits, camera.pos);
        try {
            var prepared = original.call(dispatcher, submits);
            GeometryReflectionModelCapture.captureIsolatedPoses(
                    () -> metallum$captureMissingPoses(minecraft, level, entities, camera));
            return prepared;
        } finally {
            GeometryReflectionModelCapture.endFrame();
        }
    }

    @Unique
    private static void metallum$offerNearbyOwners(SubmitNodeStorage submits, Minecraft minecraft,
            ClientLevel level, EntityRenderDispatcher dispatcher, Vec3 camera) {
        double width = (GeometryReflectionRangeConfig.HALF_XZ_SECTIONS + 1) * 16.0;
        double height = (GeometryReflectionRangeConfig.HALF_Y_SECTIONS + 2) * 16.0;
        AABB field = new AABB(camera.x - width, camera.y - height, camera.z - width,
                camera.x + width, camera.y + height, camera.z + width);
        for (Entity entity : level.getEntities(minecraft.player, field,
                candidate -> candidate instanceof LivingEntity && metallum$visibleInReflection(candidate, level))) {
            if (dispatcher.getRenderer(entity) instanceof LivingEntityRenderer<?, ?, ?>) {
                metallum$offerOwner(submits, minecraft, level, camera, entity);
            }
        }
        if (metallum$visibleInReflection(minecraft.player, level)) {
            metallum$offerOwner(submits, minecraft, level, camera, minecraft.player);
        }
    }

    @Unique
    private static void metallum$offerOwner(SubmitNodeStorage submits, Minecraft minecraft,
            ClientLevel level, Vec3 camera, Entity entity) {
        float partialTick = minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(
                !level.tickRateManager().isEntityFrozen(entity));
        double x = entity.getX(), y = entity.getY(), z = entity.getZ();
        if (entity.tickCount != 0) {
            x = Mth.lerp((double) partialTick, entity.xOld, x);
            y = Mth.lerp((double) partialTick, entity.yOld, y);
            z = Mth.lerp((double) partialTick, entity.zOld, z);
        }
        GeometryReflectionModelCapture.offerWorldCandidate(submits, entity.getUUID(), camera.distanceToSqr(x, y, z));
    }

    @Unique
    private static void metallum$captureMissingPoses(Minecraft minecraft, ClientLevel level,
            EntityRenderDispatcher dispatcher, CameraRenderState camera) {
        if (level == null || camera.pos == null) return;
        SubmitNodeStorage isolated = null;
        PoseStack pose = null;
        Vec3 position = camera.pos;
        for (var candidate : GeometryReflectionModelCapture.missingCurrentPoses()) {
            Entity entity = level.getEntity(candidate.owner());
            if (minecraft.player != null && minecraft.player.getUUID().equals(candidate.owner())) {
                entity = minecraft.player;
            }
            if (!metallum$visibleInReflection(entity, level)
                    || !(dispatcher.getRenderer(entity) instanceof LivingEntityRenderer<?, ?, ?>)) continue;
            if (isolated == null) {
                isolated = new SubmitNodeStorage();
                pose = new PoseStack();
            }
            // Vanilla initializes these fields before extracting the first visible pose.
            if (entity.tickCount == 0) {
                entity.xOld = entity.getX();
                entity.yOld = entity.getY();
                entity.zOld = entity.getZ();
            }
            float tick = minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(
                    !level.tickRateManager().isEntityFrozen(entity));
            EntityRenderState state = dispatcher.extractEntity(entity, tick);
            dispatcher.submit(state, camera, state.x - position.x, state.y - position.y,
                    state.z - position.z, pose, isolated);
        }
        GeometryReflectionModelCapture.captureIsolatedModels(isolated);
    }

    @Unique
    private static boolean metallum$visibleInReflection(Entity entity, ClientLevel level) {
        return entity != null && entity.level() == level && !entity.isRemoved()
                && !entity.isInvisible() && !entity.isSpectator();
    }
}
