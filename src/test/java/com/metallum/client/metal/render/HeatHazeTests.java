package com.metallum.client.metal.render;

import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

public final class HeatHazeTests {
    private HeatHazeTests() {}

    public static void checkMaterials() {
        for (var block : new net.minecraft.world.level.block.Block[]{Blocks.CAMPFIRE, Blocks.SOUL_CAMPFIRE}) {
            var state = block.defaultBlockState();
            if (HeatHazeSources.kind(state.setValue(BlockStateProperties.LIT, false)) != 0
                    || HeatHazeSources.kind(state.setValue(BlockStateProperties.LIT, true)) != HeatHazeSources.CAMPFIRE) {
                throw new AssertionError("Campfire heat must follow LIT");
            }
        }
        if (HeatHazeSources.kind(Blocks.FIRE.defaultBlockState()) != HeatHazeSources.FIRE
                || HeatHazeSources.kind(Blocks.SOUL_FIRE.defaultBlockState()) != HeatHazeSources.FIRE
                || HeatHazeSources.kind(Blocks.LAVA.defaultBlockState()) != HeatHazeSources.LAVA
                || HeatHazeSources.kind(Blocks.WATER.defaultBlockState()) != 0
                || HeatHazeSources.kind(Blocks.TORCH.defaultBlockState()) != 0
                || HeatHazeSources.kind(Blocks.MAGMA_BLOCK.defaultBlockState()) != 0
                || HeatHazeSources.kind(Blocks.GLOWSTONE.defaultBlockState()) != 0) {
            throw new AssertionError("Unexpected heat source selection");
        }
    }

    public static void checkFalloff() {
        for (boolean lava : new boolean[]{true, false}) {
            float previous = HeatHazeRenderer.distanceFade(2f, lava);
            if (previous != 1f || HeatHazeRenderer.distanceFade(0f, lava) != 0f) {
                throw new AssertionError("Heat distortion should fade out near the camera");
            }
            for (int i = 3; i <= 196; i++) {
                float strength = HeatHazeRenderer.distanceFade(i, lava);
                if (!(strength >= 0f && strength <= previous && previous - strength <= (lava ? 0.056f : 0.01f))) {
                    throw new AssertionError("Abrupt or invalid heat fade at " + i);
                }
                previous = strength;
            }
            if (HeatHazeRenderer.distanceFade(lava ? 36f : 196f, lava) != 0f) throw new AssertionError("Distant heat plume was not culled");
        }
    }
}
