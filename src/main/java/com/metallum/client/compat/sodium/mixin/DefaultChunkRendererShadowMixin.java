package com.metallum.client.compat.sodium.mixin;

import com.metallum.client.metal.render.HalfDiffuseRenderer;
import com.metallum.client.metal.render.PlanarReflectionRenderer;
import com.metallum.client.compat.sodium.SodiumIndexedIndirectBatcher;
import com.metallum.client.metal.render.SunShadowRenderer;
import com.metallum.client.gi.receiver.GiReceiverRuntime;
import com.metallum.client.compat.sodium.SodiumG5CarrierMetadata;
import com.metallum.client.compat.sodium.SodiumIndexedIndirectBatchAccess;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.textures.GpuSampler;
import net.caffeinemc.mods.sodium.client.gpu.device.batch.MultiDrawBatch;
import net.caffeinemc.mods.sodium.client.gpu.device.context.DrawContext;
import net.caffeinemc.mods.sodium.client.render.chunk.ChunkRenderMatrices;
import net.caffeinemc.mods.sodium.client.render.chunk.DefaultChunkRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.LocalSectionIndex;
import net.caffeinemc.mods.sodium.client.render.chunk.data.SectionRenderDataStorage;
import net.caffeinemc.mods.sodium.client.render.chunk.data.SectionRenderDataUnsafe;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderList;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderListIterable;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import net.caffeinemc.mods.sodium.client.render.viewport.CameraTransform;
import net.caffeinemc.mods.sodium.client.util.FogParameters;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Keeps off-camera terrain faces available to shadow and reflection passes. */
@Mixin(value = DefaultChunkRenderer.class, remap = false)
abstract class DefaultChunkRendererShadowMixin {
    @Unique
    private static int metallum$currentVisibleFaces = SodiumG5CarrierMetadata.FACE_MASK;
    @Unique
    private static int metallum$halfDiffuseSection;

    @Inject(method = "fillCommandBuffer", at = @At("HEAD"), require = 1)
    private static void metallum$beginDrawnG5CarrierCensus(
            final MultiDrawBatch batch,
            final RenderRegion region,
            final SectionRenderDataStorage storage,
            final ChunkRenderList renderList,
            final CameraTransform camera,
            final TerrainRenderPass pass,
            final boolean useBlockFaceCulling,
            final boolean localIndex,
            final CallbackInfo ci
    ) {
        if (!GiReceiverRuntime.isRequested()) {
            return;
        }
        metallum$currentVisibleFaces = SodiumG5CarrierMetadata.FACE_MASK;
        if (batch instanceof SodiumIndexedIndirectBatchAccess access) {
            access.metallum$resetDrawnG5CarrierSlices();
        }
    }

    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private void metallum$skipNonSolidHalfDiffuse(
            final ChunkRenderMatrices matrices,
            final ChunkRenderListIterable renderLists,
            final TerrainRenderPass pass,
            final CameraTransform camera,
            final FogParameters fog,
            final boolean translucentSorting,
            final GpuSampler sampler,
            final GpuBufferSlice globals,
            final GpuBuffer sectionTimeInfo,
            final CallbackInfo ci
    ) {
        if (HalfDiffuseRenderer.capturing() && pass != DefaultTerrainRenderPasses.SOLID) {
            ci.cancel();
        }
    }

    @Inject(
            method = "render",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/systems/RenderSystem;getDevice()"
                            + "Lcom/mojang/blaze3d/systems/GpuDevice;",
                    shift = At.Shift.BEFORE
            ),
            require = 1
    )
    private void metallum$prepareIndexedIndirectBatches(
            final ChunkRenderMatrices matrices,
            final ChunkRenderListIterable renderLists,
            final TerrainRenderPass pass,
            final CameraTransform camera,
            final FogParameters fog,
            final boolean translucentSorting,
            final GpuSampler sampler,
            final GpuBufferSlice globals,
            final GpuBuffer sectionTimeInfo,
            final CallbackInfo ci
    ) {
        SodiumIndexedIndirectBatcher.prepare(renderLists, pass);
    }

    @org.spongepowered.asm.mixin.injection.ModifyArg(
            method = "render",
            at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/RenderPass;setPipeline("
                    + "Lcom/mojang/blaze3d/pipeline/RenderPipeline;)V"),
            index = 0,
            require = 1
    )
    private com.mojang.blaze3d.pipeline.RenderPipeline metallum$selectReducedWaterCapturePipeline(
            final com.mojang.blaze3d.pipeline.RenderPipeline pipeline
    ) {
        var selected = HalfDiffuseRenderer.pipeline(
                com.metallum.client.metal.render.WaterReducedReflectionRenderer.pipeline(pipeline));
        return com.metallum.client.metal.render.SparseSolidMissCapture.pipeline(selected);
    }

    @Redirect(
            method = "render",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/caffeinemc/mods/sodium/client/gpu/device/batch/"
                            + "MultiDrawBatch;draw(Lnet/caffeinemc/mods/sodium/client/gpu/device/context/"
                            + "DrawContext;)V"
            ),
            require = 1
    )
    private void metallum$drawPreparedIndexedIndirectBatch(
            final MultiDrawBatch batch,
            final DrawContext context
    ) {
        if (!SodiumIndexedIndirectBatcher.drawPrepared(batch, context)) {
            batch.draw(context);
        }
    }

    @Redirect(
            method = "fillCommandBuffer",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/"
                            + "DefaultChunkRenderer;getVisibleFaces(IIIIII)I"
            ),
            require = 1
    )
    private static int metallum$selectTerrainFaceSlices(
            final int originX,
            final int originY,
            final int originZ,
            final int chunkX,
            final int chunkY,
            final int chunkZ
    ) {
        if (PlanarReflectionRenderer.isRenderingGeometryBase()) {
            // The main camera's face masks do not apply to its mirror. GPU culling uses
            // reversed winding, and the independent cached batch remains position agnostic.
            metallum$currentVisibleFaces = SodiumG5CarrierMetadata.FACE_MASK;
            return metallum$currentVisibleFaces;
        }
        if (SunShadowRenderer.activeCascadeToken() != 0L) {
            // A cascade can start inside solid terrain. In that case the only
            // surface between the light and the air sample faces away from the light.
            metallum$currentVisibleFaces = SodiumG5CarrierMetadata.FACE_MASK;
            return metallum$currentVisibleFaces;
        }
        metallum$currentVisibleFaces = DefaultChunkRenderer.getVisibleFaces(
                originX,
                originY,
                originZ,
                chunkX,
                chunkY,
                chunkZ
        );
        return metallum$currentVisibleFaces;
    }

    @Unique
    private static boolean metallum$withinHalfDiffuseCaptureRange(
            final int originX,
            final int originY,
            final int originZ,
            final int chunkX,
            final int chunkY,
            final int chunkZ
    ) {
        int dx = metallum$axisDistanceToSection(originX, chunkX << 4);
        int dy = metallum$axisDistanceToSection(originY, chunkY << 4);
        int dz = metallum$axisDistanceToSection(originZ, chunkZ << 4);
        return (long) dx * dx + (long) dy * dy + (long) dz * dz <= 26L * 26L;
    }

    @Unique
    private static int metallum$axisDistanceToSection(final int origin, final int min) {
        int max = min + 16;
        if (origin + 1 < min) {
            return min - (origin + 1);
        }
        if (origin > max) {
            return origin - max;
        }
        return 0;
    }

    @Redirect(
            method = "fillCommandBuffer",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/data/"
                            + "SectionRenderDataStorage;getDataPointer(I)J"
            ),
            require = 1
    )
    private static long metallum$trackHalfDiffuseSection(
            final SectionRenderDataStorage storage,
            final int section
    ) {
        if (HalfDiffuseRenderer.capturing()) {
            metallum$halfDiffuseSection = section;
        }
        return storage.getDataPointer(section);
    }

    @Redirect(
            method = "fillCommandBuffer",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/data/"
                            + "SectionRenderDataUnsafe;getSliceMask(J)I"
            ),
            require = 1
    )
    private static int metallum$captureDrawnG5CarrierSlices(
            final long dataPointer,
            final MultiDrawBatch batch,
            final RenderRegion region,
            final SectionRenderDataStorage storage,
            final ChunkRenderList renderList,
            final CameraTransform camera,
            final TerrainRenderPass pass,
            final boolean useBlockFaceCulling,
            final boolean localIndex
    ) {
        // Both Sodium face-culling modes intersect their face mask with this slice mask.
        if (HalfDiffuseRenderer.capturing() && pass == DefaultTerrainRenderPasses.SOLID) {
            int section = metallum$halfDiffuseSection;
            if (!metallum$withinHalfDiffuseCaptureRange(
                    camera.intX, camera.intY, camera.intZ,
                    region.getChunkX() + LocalSectionIndex.unpackX(section),
                    region.getChunkY() + LocalSectionIndex.unpackY(section),
                    region.getChunkZ() + LocalSectionIndex.unpackZ(section))) {
                return 0;
            }
        }
        int residentMask = SectionRenderDataUnsafe.getSliceMask(dataPointer);
        if (!GiReceiverRuntime.isRequested()) {
            return residentMask;
        }
        int stockSlices = SodiumG5CarrierMetadata.stockResidentFaceMask(residentMask);
        int carrierSlices = SodiumG5CarrierMetadata.residentCarrierFaceMask(residentMask);
        int drawnCarrierSlices = Integer.bitCount(
                stockSlices & carrierSlices & metallum$currentVisibleFaces
        );
        if (drawnCarrierSlices > 0
                && batch instanceof SodiumIndexedIndirectBatchAccess access) {
            access.metallum$addDrawnG5CarrierSlices(drawnCarrierSlices);
        }
        return stockSlices;
    }
}
