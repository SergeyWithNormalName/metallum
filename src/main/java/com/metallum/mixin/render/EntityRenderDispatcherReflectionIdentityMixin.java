package com.metallum.mixin.render;

import com.metallum.client.lighting.reflection.geometry.GeometryReflectionModelCapture;
import com.metallum.client.renderer.temporal.EntityRenderStateAccessor;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Assigns owner identity after the concrete renderer has finished extracting its render state. */
@Mixin(EntityRenderDispatcher.class)
abstract class EntityRenderDispatcherReflectionIdentityMixin {
    @Inject(method = "extractEntity", at = @At("RETURN"), require = 1)
    private <E extends Entity> void metallum$setReflectionOwnerIdentity(E entity, float partialTick,
            CallbackInfoReturnable<EntityRenderState> cir) {
        if (!GeometryReflectionModelCapture.enabled() || entity == null) return;
        EntityRenderState state = cir.getReturnValue();
        if (state != null) {
            ((EntityRenderStateAccessor) (Object) state).metallum$setUuid(entity.getUUID());
        }
    }
}
