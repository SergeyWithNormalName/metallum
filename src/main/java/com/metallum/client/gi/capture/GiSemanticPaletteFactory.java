package com.metallum.client.gi.capture;

import com.metallum.client.gi.semantic.GiSemanticMaterial;
import com.metallum.client.gi.semantic.GiSemanticMedium;
import com.metallum.client.gi.semantic.GiSemanticPacking;
import com.metallum.client.gi.semantic.GiSemanticPalette;
import com.metallum.client.gi.semantic.GiSemanticProvenance;
import com.metallum.client.lighting.MinecraftLightPolicy;
import com.metallum.client.lighting.SurfaceMaterialPolicy;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.util.ARGB;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.MapColor;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Deterministic global palette source; its key set is frozen before workers receive task stamps. */
public final class GiSemanticPaletteFactory {
    private static final GiSemanticSpriteColorAtlas.LinearRgb NEUTRAL_ALBEDO =
            new GiSemanticSpriteColorAtlas.LinearRgb(0.5F, 0.5F, 0.5F);

    private GiSemanticPaletteFactory() {
    }

    public static GiSemanticPalette build(
            final long generation,
            final long resourceEpoch,
            final long materialEpoch
    ) {
        return GiSemanticPalette.build(generation, resourceEpoch, materialEpoch, seeds());
    }

    public static List<GiSemanticPalette.Seed> seeds() {
        List<GiSemanticPalette.Seed> seeds = new ArrayList<>();
        for (Block block : BuiltInRegistries.BLOCK) {
            // Palette IDs group states by block and material family. Use one fallback
            // color per block so state-dependent map colors cannot conflict on that key.
            GiSemanticSpriteColorAtlas.LinearRgb albedo = fallbackAlbedo(block.defaultBlockState());
            for (BlockState state : block.getStateDefinition().getPossibleStates()) {
                SurfaceMaterialPolicy.Descriptor solid = SurfaceMaterialPolicy.forTerrain(state, false);
                addFamilies(seeds, state, solid, albedo);
                SurfaceMaterialPolicy.Descriptor translucent = SurfaceMaterialPolicy.forTerrain(state, true);
                if (translucent.kind() != solid.kind()) {
                    addFamilies(seeds, state, translucent, albedo);
                }
            }
        }
        return List.copyOf(seeds);
    }

    public static String canonicalKey(
            final BlockState state,
            final SurfaceMaterialPolicy.Descriptor descriptor,
            final GiSemanticMedium medium
    ) {
        return "block:" + BuiltInRegistries.BLOCK.getKey(state.getBlock())
                + "|family:" + descriptor.kind().name().toLowerCase(Locale.ROOT)
                + "|medium:" + medium.name().toLowerCase(Locale.ROOT)
                + "|emission:" + Math.clamp(state.getLightEmission(), 0, 15);
    }

    private static void addFamilies(
            final List<GiSemanticPalette.Seed> seeds,
            final BlockState state,
            final SurfaceMaterialPolicy.Descriptor descriptor,
            final GiSemanticSpriteColorAtlas.LinearRgb albedo
    ) {
        for (GiSemanticMedium medium : new GiSemanticMedium[]{
                GiSemanticMedium.OPAQUE,
                GiSemanticMedium.CUTOUT,
                GiSemanticMedium.TRANSLUCENT,
                GiSemanticMedium.WATER
        }) {
            seeds.add(seed(state, descriptor, medium, albedo));
        }
    }

    /** Seed-only cells retain the same vanilla source chromaticity as analytic L3 lights. */
    static GiSemanticPalette.Seed seed(
            final BlockState state,
            final SurfaceMaterialPolicy.Descriptor descriptor,
            final GiSemanticMedium medium
    ) {
        return seed(state, descriptor, medium, fallbackAlbedo(state));
    }

    private static GiSemanticPalette.Seed seed(
            final BlockState state,
            final SurfaceMaterialPolicy.Descriptor descriptor,
            final GiSemanticMedium medium,
            final GiSemanticSpriteColorAtlas.LinearRgb albedo
    ) {
        String key = canonicalKey(state, descriptor, medium);
        int emission = Math.clamp(state.getLightEmission(), 0, 15);
        float[] color = MinecraftLightPolicy.linearEmissionColor(state);
        return new GiSemanticPalette.Seed(
                key, GiSemanticMaterial.from(descriptor), medium,
                albedo.red(), albedo.green(), albedo.blue(),
                color[0], color[1], color[2], emission / 15.0F,
                GiSemanticProvenance.RESOURCE_DERIVED | GiSemanticProvenance.MATERIAL_DERIVED
        );
    }

    public static GiSemanticSpriteColorAtlas.LinearRgb fallbackAlbedo(final BlockState state) {
        // The actual rendered sprite always takes precedence. Use the standard block sprite
        // when available for an unobserved block, then its authored map color.
        var blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        if (blockId != null) {
            var standardSprite = GiSemanticSpriteColorAtlas.color(blockId.withPrefix("block/"));
            if (standardSprite != null) return standardSprite;
        }
        try {
            MapColor mapColor = state.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
            if (mapColor != null && mapColor != MapColor.NONE) {
                return new GiSemanticSpriteColorAtlas.LinearRgb(
                        GiSemanticPacking.srgbToLinear(ARGB.red(mapColor.col)),
                        GiSemanticPacking.srgbToLinear(ARGB.green(mapColor.col)),
                        GiSemanticPacking.srgbToLinear(ARGB.blue(mapColor.col))
                );
            }
        } catch (RuntimeException ignored) {
            // A mod may require world data to compute map color.
        }
        return NEUTRAL_ALBEDO;
    }
}
