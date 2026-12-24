package com.metallum.client.compat.vanilla.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.metallum.client.compat.vanilla.VanillaTerrainVertexMetadata;
import com.metallum.client.lighting.AdvancedLightingRuntime;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(SectionCompiler.class)
abstract class SectionCompilerTerrainMetadataMixin {
    @WrapOperation(method = "compile", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/block/ModelBlockRenderer;tesselateBlock("
                    + "Lnet/minecraft/client/renderer/block/BlockQuadOutput;FFF"
                    + "Lnet/minecraft/client/renderer/block/BlockAndTintGetter;"
                    + "Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;"
                    + "Lnet/minecraft/client/renderer/block/dispatch/BlockStateModel;J)V"))
    private void metallum$block(ModelBlockRenderer renderer, BlockQuadOutput output, float x, float y, float z,
                                 BlockAndTintGetter region, BlockPos position, BlockState state,
                                 BlockStateModel model, long seed, Operation<Void> original) {
        if (!AdvancedLightingRuntime.shouldCollect()) {
            original.call(renderer, output, x, y, z, region, position, state, model, seed);
            return;
        }
        var metadata = VanillaTerrainVertexMetadata.worker();
        metadata.beginBlock(output, state, region, position);
        try {
            original.call(renderer, metadata, x, y, z, region, position, state, model, seed);
        } finally {
            metadata.endBlock();
        }
    }

    @WrapOperation(method = "compile", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/block/FluidRenderer;tesselate("
                    + "Lnet/minecraft/client/renderer/block/BlockAndTintGetter;Lnet/minecraft/core/BlockPos;"
                    + "Lnet/minecraft/client/renderer/block/FluidRenderer$Output;"
                    + "Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/material/FluidState;)V"))
    private void metallum$fluid(FluidRenderer renderer, BlockAndTintGetter region, BlockPos position,
                                 FluidRenderer.Output output, BlockState block, FluidState fluid,
                                 Operation<Void> original) {
        if (!AdvancedLightingRuntime.shouldCollect()) {
            original.call(renderer, region, position, output, block, fluid);
            return;
        }
        var metadata = VanillaTerrainVertexMetadata.worker();
        int previous = metadata.setFluid(fluid);
        try {
            original.call(renderer, region, position, output, block, fluid);
        } finally {
            metadata.restore(previous);
        }
    }
}
