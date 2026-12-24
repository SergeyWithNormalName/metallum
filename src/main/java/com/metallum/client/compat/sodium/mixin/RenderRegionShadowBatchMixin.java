package com.metallum.client.compat.sodium.mixin;

import com.metallum.client.metal.render.HalfDiffuseRenderer;
import com.metallum.client.metal.render.PlanarReflectionRenderer;
import com.metallum.client.metal.render.SunShadowRenderer;
import com.metallum.client.compat.sodium.SodiumPlanarReflectionBatchAccess;
import com.metallum.client.compat.sodium.SodiumPlanarReflectionBatchCache;
import com.metallum.client.compat.sodium.SodiumShadowBatchAccess;
import com.metallum.client.compat.sodium.SodiumReflectionReceiverLists;
import com.metallum.client.compat.sodium.SodiumShadowBatchCache;
import net.caffeinemc.mods.sodium.client.gpu.device.batch.MultiDrawBatch;
import net.caffeinemc.mods.sodium.client.model.quad.properties.ModelQuadFacing;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderList;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Prevents shadow caster lists from invalidating Sodium's main-camera draw batches. */
@Mixin(value = RenderRegion.class, remap = false)
abstract class RenderRegionShadowBatchMixin implements SodiumShadowBatchAccess, SodiumPlanarReflectionBatchAccess, SodiumReflectionReceiverLists.Region {
    @Unique
    private SodiumShadowBatchCache metallum$shadowBatchCache;
    @Unique
    private SodiumPlanarReflectionBatchCache metallum$reflectionBatchCache;
    @Unique
    private ChunkRenderList metallum$reflectionList;

    @Unique private ChunkRenderList metallum$receiverList;
    @Unique private SodiumPlanarReflectionBatchCache metallum$receiverBatchCache;
    @Unique private MultiDrawBatch metallum$halfDiffuseBatch;
    @Unique private long metallum$halfDiffuseBatchToken = Long.MIN_VALUE;

    @Override
    public ChunkRenderList metallum$receiverList(long token) {
        if (this.metallum$receiverList == null) {
            this.metallum$receiverList = new ChunkRenderList((RenderRegion) (Object) this);
        }
        this.metallum$receiverList.reset((int) token);
        return this.metallum$receiverList;
    }

    @Override
    public void metallum$prepareReceiverBatch(long token, long a, long b, long c, long d) {
        if (this.metallum$receiverBatchCache == null) {
            this.metallum$receiverBatchCache = new SodiumPlanarReflectionBatchCache();
        }
        this.metallum$receiverBatchCache.prepare(token, a, b, c, d);
    }

    @Override
    public ChunkRenderList metallum$planarReflectionList() {
        if (this.metallum$reflectionList == null) {
            this.metallum$reflectionList = new ChunkRenderList((RenderRegion) (Object) this);
        }
        return this.metallum$reflectionList;
    }

    @Override
    public void metallum$preparePlanarReflectionBatch(
            final long reflectionToken,
            final long sections0,
            final long sections1,
            final long sections2,
            final long sections3
    ) {
        if (this.metallum$reflectionBatchCache == null) {
            this.metallum$reflectionBatchCache = new SodiumPlanarReflectionBatchCache();
        }
        this.metallum$reflectionBatchCache.prepare(
                reflectionToken, sections0, sections1, sections2, sections3
        );
    }

    @Override
    public void metallum$prepareShadowBatch(
            final long cascadeToken,
            final long sections0,
            final long sections1,
            final long sections2,
            final long sections3
    ) {
        if (this.metallum$shadowBatchCache == null) {
            this.metallum$shadowBatchCache = new SodiumShadowBatchCache();
        }
        this.metallum$shadowBatchCache.prepare(
                cascadeToken,
                sections0,
                sections1,
                sections2,
                sections3
        );
    }

    @Inject(method = "getCachedBatch", at = @At("HEAD"), cancellable = true)
    private void metallum$useShadowBatch(
            final TerrainRenderPass pass,
            final CallbackInfoReturnable<MultiDrawBatch> cir
    ) {
        long halfDiffuseToken = HalfDiffuseRenderer.activeCaptureToken();
        if (halfDiffuseToken != 0L && pass == DefaultTerrainRenderPasses.SOLID) {
            if (this.metallum$halfDiffuseBatch == null) {
                this.metallum$halfDiffuseBatch = MultiDrawBatch.newBatch(
                        ModelQuadFacing.COUNT * RenderRegion.REGION_SIZE + 1);
            }
            if (this.metallum$halfDiffuseBatchToken != halfDiffuseToken) {
                this.metallum$halfDiffuseBatch.clear();
                this.metallum$halfDiffuseBatchToken = halfDiffuseToken;
            }
            cir.setReturnValue(this.metallum$halfDiffuseBatch);
            return;
        }
        long receiverToken = SodiumReflectionReceiverLists.activeToken();
        if (receiverToken != 0L && this.metallum$receiverBatchCache != null) {
            cir.setReturnValue(this.metallum$receiverBatchCache.acquire(pass, receiverToken));
            return;
        }
        long reflectionToken = PlanarReflectionRenderer.activeTerrainToken();
        if (reflectionToken != 0L) {
            if (this.metallum$reflectionBatchCache == null) {
                this.metallum$reflectionBatchCache = new SodiumPlanarReflectionBatchCache();
            }
            cir.setReturnValue(this.metallum$reflectionBatchCache.acquire(pass, reflectionToken));
            return;
        }
        long token = SunShadowRenderer.activeCascadeToken();
        if (token == 0L) {
            return;
        }
        if (this.metallum$shadowBatchCache == null) {
            this.metallum$shadowBatchCache = new SodiumShadowBatchCache();
        }
        cir.setReturnValue(this.metallum$shadowBatchCache.acquire(pass, token));
    }

    @Inject(method = "onBufferResized", at = @At("TAIL"))
    private void metallum$invalidateResizedShadowBatches(final CallbackInfo ci) {
        if (this.metallum$shadowBatchCache != null) {
            this.metallum$shadowBatchCache.clearAll();
        }
        if (this.metallum$reflectionBatchCache != null) {
            this.metallum$reflectionBatchCache.clearAll();
        }
        if (this.metallum$receiverBatchCache != null) this.metallum$receiverBatchCache.clearAll();
        if (this.metallum$halfDiffuseBatch != null) {
            this.metallum$halfDiffuseBatch.clear();
            this.metallum$halfDiffuseBatchToken = Long.MIN_VALUE;
        }
        com.metallum.client.metal.render.MetalDevice device = com.metallum.client.metal.render.MetalDevice.getInstance();
        if (device != null) {
            device.invalidateSunShadowCache();
        }
    }

    @Inject(method = "removeSection", at = @At("TAIL"))
    private void metallum$invalidateRemovedShadowSection(final CallbackInfo ci) {
        if (this.metallum$shadowBatchCache != null) {
            this.metallum$shadowBatchCache.clearAll();
        }
        if (this.metallum$reflectionBatchCache != null) {
            this.metallum$reflectionBatchCache.clearAll();
        }
        if (this.metallum$receiverBatchCache != null) this.metallum$receiverBatchCache.clearAll();
        if (this.metallum$halfDiffuseBatch != null) {
            this.metallum$halfDiffuseBatch.clear();
            this.metallum$halfDiffuseBatchToken = Long.MIN_VALUE;
        }
        com.metallum.client.metal.render.MetalDevice device = com.metallum.client.metal.render.MetalDevice.getInstance();
        if (device != null) {
            device.invalidateSunShadowCache();
        }
    }

    @Inject(
            method = "update",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/region/"
                            + "RenderRegion$DeviceResources;delete()V",
                    shift = At.Shift.AFTER
            ),
            require = 1
    )
    private void metallum$invalidateDeletedShadowResources(final CallbackInfo ci) {
        if (this.metallum$shadowBatchCache != null) {
            this.metallum$shadowBatchCache.clearAll();
        }
        if (this.metallum$reflectionBatchCache != null) {
            this.metallum$reflectionBatchCache.clearAll();
        }
        if (this.metallum$receiverBatchCache != null) this.metallum$receiverBatchCache.clearAll();
        if (this.metallum$halfDiffuseBatch != null) {
            this.metallum$halfDiffuseBatch.clear();
            this.metallum$halfDiffuseBatchToken = Long.MIN_VALUE;
        }
        com.metallum.client.metal.render.MetalDevice device = com.metallum.client.metal.render.MetalDevice.getInstance();
        if (device != null) {
            device.invalidateSunShadowCache();
        }
    }

    @Inject(method = "clearCachedBatchFor", at = @At("TAIL"))
    private void metallum$clearShadowBatch(
            final TerrainRenderPass pass,
            final CallbackInfo ci
    ) {
        if (this.metallum$shadowBatchCache != null) {
            this.metallum$shadowBatchCache.clear(pass);
        }
        if (this.metallum$reflectionBatchCache != null) {
            this.metallum$reflectionBatchCache.clear(pass);
        }
        if (this.metallum$receiverBatchCache != null) this.metallum$receiverBatchCache.clear(pass);
        if (pass == DefaultTerrainRenderPasses.SOLID && this.metallum$halfDiffuseBatch != null) {
            this.metallum$halfDiffuseBatch.clear();
            this.metallum$halfDiffuseBatchToken = Long.MIN_VALUE;
        }
    }

    @Inject(method = "delete", at = @At("HEAD"))
    private void metallum$deleteShadowBatches(final CallbackInfo ci) {
        if (this.metallum$shadowBatchCache != null) {
            this.metallum$shadowBatchCache.delete();
            this.metallum$shadowBatchCache = null;
        }
        if (this.metallum$reflectionBatchCache != null) {
            this.metallum$reflectionBatchCache.delete();
            this.metallum$reflectionBatchCache = null;
        }
        if (this.metallum$receiverBatchCache != null) {
            this.metallum$receiverBatchCache.delete();
            this.metallum$receiverBatchCache = null;
        }
        if (this.metallum$halfDiffuseBatch != null) {
            this.metallum$halfDiffuseBatch.delete();
            this.metallum$halfDiffuseBatch = null;
            this.metallum$halfDiffuseBatchToken = Long.MIN_VALUE;
        }
    }
}
