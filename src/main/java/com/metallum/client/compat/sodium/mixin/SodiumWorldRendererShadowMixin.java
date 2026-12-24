package com.metallum.client.compat.sodium.mixin;

import com.metallum.client.metal.render.PlanarReflectionRenderer;
import com.metallum.client.metal.render.SunShadowRenderer;
import com.metallum.client.metal.render.WaterReducedReflectionRenderer;
import com.metallum.client.compat.sodium.SodiumReflectionReceiverLists;
import com.metallum.client.compat.sodium.SodiumVisibleWaterProof;
import com.metallum.client.compat.sodium.SodiumPlanarReflectionLists;
import com.metallum.client.compat.sodium.SodiumShadowCasterLists;
import net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.textures.GpuSampler;
import net.caffeinemc.mods.sodium.client.render.chunk.ChunkRenderMatrices;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import net.caffeinemc.mods.sodium.client.render.viewport.CameraTransform;
import net.caffeinemc.mods.sodium.client.util.FogParameters;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderListIterable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Replaces Sodium's main-camera list with the active light-frustum caster list. */
@Mixin(value = SodiumWorldRenderer.class, remap = false)
abstract class SodiumWorldRendererShadowMixin {
    @Shadow
    private RenderSectionManager renderSectionManager;

    @ModifyArg(
            method = "renderLayer",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/ChunkRenderer;render("
                            + "Lnet/caffeinemc/mods/sodium/client/render/chunk/ChunkRenderMatrices;"
                            + "Lnet/caffeinemc/mods/sodium/client/render/chunk/lists/ChunkRenderListIterable;"
                            + "Lnet/caffeinemc/mods/sodium/client/render/chunk/terrain/TerrainRenderPass;"
                            + "Lnet/caffeinemc/mods/sodium/client/render/viewport/CameraTransform;"
                            + "Lnet/caffeinemc/mods/sodium/client/util/FogParameters;Z"
                            + "Lcom/mojang/blaze3d/textures/GpuSampler;"
                            + "Lcom/mojang/blaze3d/buffers/GpuBufferSlice;"
                            + "Lcom/mojang/blaze3d/buffers/GpuBuffer;)V"
            ),
            index = 1,
            require = 1
    )
    private ChunkRenderListIterable metallum$useLightFrustumCasters(
            ChunkRenderMatrices matrices, ChunkRenderListIterable ordinaryLists, TerrainRenderPass pass,
            CameraTransform camera, FogParameters fog, boolean sorting, GpuSampler sampler,
            GpuBufferSlice globals, GpuBuffer sectionTimeInfo
    ) {
        int receivers = WaterReducedReflectionRenderer.computeReceiverFlags();
        if (receivers != 0) {
            return SodiumReflectionReceiverLists.select(ordinaryLists, pass, receivers);
        }
        if (!PlanarReflectionRenderer.isRendering() && PlanarReflectionRenderer.activeTerrainToken() == 0L
                && SunShadowRenderer.activeCascadeToken() == 0L) {
            SodiumVisibleWaterProof.observeMainCamera(this.renderSectionManager);
        }
        RenderSectionManagerShadowAccess access =
                (RenderSectionManagerShadowAccess) this.renderSectionManager;
        if (PlanarReflectionRenderer.activeTerrainToken() != 0L) {
            return SodiumPlanarReflectionLists.select(ordinaryLists, access.metallum$shadowRegions());
        }
        return SodiumShadowCasterLists.select(ordinaryLists, access.metallum$shadowRegions());
    }
}
