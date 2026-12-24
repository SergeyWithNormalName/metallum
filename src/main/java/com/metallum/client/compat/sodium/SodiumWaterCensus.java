package com.metallum.client.compat.sodium;

import com.metallum.client.lighting.SurfaceMaterialPolicy;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;

import java.nio.ByteBuffer;
import java.util.IdentityHashMap;

/** Receiver flags from owned mesh bytes. Only accepted uploads reach the render-thread cache. */
public final class SodiumWaterCensus {
    public static final int WATER = 1;
    public static final int OPAQUE = 2;
    public static final int WETTABLE = 4;
    public static final int GLASS = 8;
    public static final int TRANSLUCENT_ICE = 16;
    public static final int TRANSLUCENT = WATER | GLASS | TRANSLUCENT_ICE;
    public static final int UNKNOWN = TRANSLUCENT | OPAQUE | WETTABLE;
    public static final int BITS_PER_PASS = 5;
    // Six packed receiver masks occupy bits 0..29. The proof is independent
    // of those masks: a non-reflective translucent material sets no receiver bit.
    private static final int WATER_ONLY = 1 << 30;
    private static final IdentityHashMap<Object, Integer> SECTIONS = new IdentityHashMap<>();
    public static final int UNKNOWN_PASSES = -1;
    private static final int MATERIAL_OFFSET = 18;
    private SodiumWaterCensus() {}
    public static int classify(ByteBuffer geometry, boolean translucent) {
        return classifyPass(geometry, translucent, 0) & UNKNOWN;
    }

    /** Produce the packed pass state in the existing worker scan of the owned vertices. */
    public static int classifyPass(ByteBuffer geometry, boolean translucent, int passIndex) {
        if (passIndex < 0 || passIndex >= Integer.SIZE / BITS_PER_PASS) return UNKNOWN_PASSES;
        int shift = passIndex * BITS_PER_PASS;
        int possible = translucent ? TRANSLUCENT : OPAQUE | WETTABLE;
        if (geometry == null || !geometry.hasRemaining()) return possible << shift;
        int stride = SodiumLightSidecarPacking.GEOMETRY_VERTEX_STRIDE;
        if (geometry.remaining() % stride != 0) return possible << shift;
        boolean waterOnly = translucent && geometry.remaining() % (4 * stride) == 0;
        int flags = 0;
        for (int p = geometry.position(); p < geometry.limit(); p += stride) {
            int material = Byte.toUnsignedInt(geometry.get(p + MATERIAL_OFFSET));
            if (translucent) {
                if (material == 0x83) flags |= WATER;
                else waterOnly = false;
                if (SurfaceMaterialPolicy.isIceMaterialCarrier(material)) flags |= TRANSLUCENT_ICE;
                else if (SodiumHdrSemantic.glassKindFromPackedMaterial(material) != SodiumHdrSemantic.GLASS_KIND_NONE) {
                    flags |= GLASS;
                }
            } else {
                if (material == 0x82 || material == 0x84 || SurfaceMaterialPolicy.isIceMaterialCarrier(material)) {
                    flags |= OPAQUE;
                }
                if ((material & 0xf8) == 0x80 && (material & 7) != 7
                        && Byte.toUnsignedInt(geometry.get(p + SodiumLightSidecarPacking.SKY_LIGHT_OFFSET)) > 8) {
                    flags |= WETTABLE;
                }
            }
            if (!waterOnly && flags == possible) break;
        }
        return (flags << shift) | (waterOnly ? WATER_ONLY : 0);
    }

    static boolean isWaterOnly(int packedPasses) {
        return packedPasses != UNKNOWN_PASSES && (packedPasses & WATER_ONLY) != 0;
    }

    static int flagsForPass(int flags, TerrainRenderPass pass) {
        TerrainRenderPass[] passes = DefaultTerrainRenderPasses.ALL;
        for (int index = 0; index < passes.length; index++) {
            if (pass == passes[index]) return (flags >>> (index * BITS_PER_PASS)) & UNKNOWN;
        }
        return UNKNOWN;
    }

    public static void put(Object section, int state) {
        SECTIONS.put(section, state);
    }

    public static void remove(Object section) {
        SECTIONS.remove(section);
    }

    public static int state(Object section) {
        return SECTIONS.getOrDefault(section, UNKNOWN_PASSES);
    }
}
