package com.metallum.client.compat.vanilla.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.metallum.client.compat.vanilla.VanillaTerrainSectionData;
import com.metallum.client.compat.vanilla.VanillaReflectionMesh;
import com.metallum.client.gi.capture.GiSemanticCaptureScope;
import com.metallum.client.gi.semantic.GiSemanticController;
import com.metallum.client.gi.semantic.GiSemanticSectionCandidate;
import com.metallum.client.lighting.AdvancedLightRegistry;
import com.metallum.client.lighting.LightSectionCandidate;
import com.metallum.client.lighting.MinecraftLightPolicy;
import com.metallum.client.lighting.StaticLightSectionScanner;
import com.metallum.client.lighting.SurfaceMaterialPolicy;
import com.metallum.client.voxel.VoxelClipmapController;
import com.metallum.client.voxel.VoxelSectionExtractor;
import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import com.metallum.client.renderer.terrain.WaterVisibilityProof;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(SectionCompiler.class)
abstract class SectionCompilerDataMixin {
    @WrapMethod(method = "compile")
    private SectionCompiler.Results metallum$collectSection(
            SectionPos origin, RenderSectionRegion region, VertexSorting sorting, SectionBufferBuilderPack buffers,
            Operation<SectionCompiler.Results> original
    ) {
        if (!VanillaTerrainSectionData.COMPILING.isBound()) return original.call(origin, region, sorting, buffers);
        var tickets = VanillaTerrainSectionData.COMPILING.get();

        var world = VanillaTerrainSectionData.level(region);
        long key = origin.asLong();
        var lights = AdvancedLightRegistry.global();
        var voxels = VoxelClipmapController.global();
        var semantic = GiSemanticController.global();
        var lightTask = tickets.lights();
        var voxelTask = tickets.voxels();
        var giTask = tickets.gi();
        SectionCompiler.Results result;
        GiSemanticSectionCandidate gi = null;
        try (var reservation = giTask == null ? null : semantic.reserve(giTask);
             var scope = reservation == null ? null : GiSemanticCaptureScope.open(giTask)) {
            result = original.call(origin, region, sorting, buffers);
            if (scope != null) {
                var captured = scope.finish(region);
                if (captured != null) gi = reservation.complete(captured.seed(), captured.observations());
            }
        }
        LightSectionCandidate candidate = null;
        if (lightTask != null) {
            var cursor = new BlockPos.MutableBlockPos();
            candidate = StaticLightSectionScanner.scan(lightTask, origin.minBlockX(), origin.minBlockY(),
                    origin.minBlockZ(), AdvancedLightRegistry.MAX_LIGHTS_PER_SECTION, (index, x, y, z) -> {
                        cursor.set(origin.minBlockX() + x, origin.minBlockY() + y, origin.minBlockZ() + z);
                        return MinecraftLightPolicy.block(region.getBlockState(cursor), cursor.getX(), cursor.getY(), cursor.getZ());
                    });
            lights.noteStaticScan(candidate);
        }
        var voxelCandidate = voxelTask == null ? null : VoxelSectionExtractor.encode(voxelTask, region);
        voxels.noteSectionCandidateEncoded(voxelCandidate);
        ((VanillaTerrainSectionData.Slot) (Object) result).metallum$setTerrainData(
                new VanillaTerrainSectionData(world, key, candidate, voxelCandidate, gi, lightTask != null ? metallum$receiverFlags(result) : -1,
                        new VanillaTerrainSectionData.ReflectionUpload(tickets.reflectionSubmit(),
                                !result.renderedLayers.containsKey(ChunkSectionLayer.SOLID)
                                        && !result.renderedLayers.containsKey(ChunkSectionLayer.CUTOUT),
                                VanillaReflectionMesh.capture(tickets.reflection(), result))));
        return result;
    }
    private static int metallum$receiverFlags(final SectionCompiler.Results output) {
        final int stride = 28;
        final int materialOffset = 25;
        int flags = 0;
        for (var entry : output.renderedLayers.entrySet()) {
            boolean translucent = entry.getKey() == ChunkSectionLayer.TRANSLUCENT;
            var vertices = entry.getValue().vertexBuffer();
            if (vertices.remaining() % stride != 0) return -1;
            for (int base = vertices.position(); base < vertices.limit(); base += stride) {
                int tag = Byte.toUnsignedInt(vertices.get(base + materialOffset));
                if (translucent) {
                    if (tag == 0x83) flags |= WaterVisibilityProof.WATER;
                    else if (SurfaceMaterialPolicy.isIceMaterialCarrier(tag)) flags |= WaterVisibilityProof.TRANSLUCENT_ICE;
                    else flags |= WaterVisibilityProof.GLASS;
                } else {
                    if (tag == 0x82 || tag == 0x84 || SurfaceMaterialPolicy.isIceMaterialCarrier(tag)) {
                        flags |= WaterVisibilityProof.OPAQUE;
                    }
                    if ((tag & 0xf8) == 0x80 && (tag & 7) != 7) flags |= WaterVisibilityProof.WETTABLE;
                }
            }
        }
        return flags;
    }

}
