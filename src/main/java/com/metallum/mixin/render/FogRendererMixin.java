package com.metallum.mixin.render;

import com.metallum.client.renderer.style.AtmosphereStylePolicy;
import com.metallum.client.renderer.style.WaterFogTransition;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.effect.MobEffects;
import com.metallum.client.metal.render.MetalDevice;
import com.metallum.client.renderer.style.CaveHorizon;
import org.spongepowered.asm.mixin.Unique;
import com.metallum.client.renderer.style.VisualStyleRuntime;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.fog.FogRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(FogRenderer.class)
abstract class FogRendererMixin {
    @Unique private final WaterFogTransition metallum$waterFogTransition = new WaterFogTransition();
    @Unique private final CaveHorizon metallum$cave = new CaveHorizon();

    // Sodium snapshots environmentalEnd at RETURN (default order 1000)
    // to cull chunks. Publish the styled distance before that snapshot.
    @Inject(
            method = "setupFog",
            at = @At("RETURN"),
            order = 900
    )
    private void metallum$applyStyleAtmosphere(
            final Camera camera,
            final int renderDistanceChunks,
            final DeltaTracker deltaTracker,
            final float bossOverlayDarkening,
            final ClientLevel clientLevel,
            final CallbackInfoReturnable<FogData> cir
    ) {
        FogData fogData = cir.getReturnValue();
        if (fogData != null && camera != null && clientLevel != null) {
            AtmosphereStylePolicy.restoreDistantFogRange(fogData);
            AtmosphereStylePolicy.applyResolved(
                    fogData,
                    camera,
                    renderDistanceChunks,
                    deltaTracker,
                    bossOverlayDarkening,
                    clientLevel,
                    VisualStyleRuntime.activeResolvedFrame()
            );
            boolean blocked = WaterFogTransition.isBuiltInVanillaStyle(VisualStyleRuntime.activeStyleId())
                    || !Float.isFinite(bossOverlayDarkening) || bossOverlayDarkening > 0.0f
                    || Minecraft.getInstance().gui.hud.getBossOverlay().shouldCreateWorldFog()
                    || (camera.entity() instanceof LivingEntity living
                    && (living.hasEffect(MobEffects.BLINDNESS) || living.hasEffect(MobEffects.DARKNESS)));
            metallum$cave.apply(fogData, camera, clientLevel, renderDistanceChunks, camera.getFluidInCamera(),
                    blocked || MetalDevice.getInstance() == null);
            metallum$waterFogTransition.apply(fogData, camera.getFluidInCamera(), clientLevel, blocked, System.nanoTime());
        } else {
            metallum$waterFogTransition.reset();
        }
    }
}
