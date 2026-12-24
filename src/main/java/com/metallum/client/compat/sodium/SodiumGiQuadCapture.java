package com.metallum.client.compat.sodium;

import com.metallum.client.gi.capture.GiSemanticCaptureScope;
import com.metallum.client.gi.capture.GiSemanticPaletteFactory;
import com.metallum.client.gi.capture.GiSemanticQuadSample;
import com.metallum.client.gi.capture.GiSemanticSpriteColorAtlas;
import com.metallum.client.gi.semantic.GiSemanticMaterial;
import com.metallum.client.gi.semantic.GiSemanticMedium;
import com.metallum.client.gi.semantic.GiSemanticPacking;
import com.metallum.client.gi.semantic.GiSemanticProvenance;
import com.metallum.client.lighting.SurfaceMaterialPolicy;
import net.caffeinemc.mods.sodium.api.util.ColorARGB;
import net.caffeinemc.mods.sodium.client.model.quad.ModelQuadView;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.material.Material;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

public final class SodiumGiQuadCapture {
    private SodiumGiQuadCapture() {}

    public static GiSemanticQuadSample capture(
            final ModelQuadView quad,
            final BlockPos position,
            final @Nullable Identifier spriteId,
            final Material sodiumMaterial,
            final BlockState state,
            final GiSemanticMedium medium,
            final int @Nullable [] fluidColorsAbgr
    ) {
        int localIndex = GiSemanticCaptureScope.localIndex(position);
        if (localIndex < 0 || quad == null || sodiumMaterial == null || state == null) {
            return null;
        }
        float ax = quad.getX(1) - quad.getX(0);
        float ay = quad.getY(1) - quad.getY(0);
        float az = quad.getZ(1) - quad.getZ(0);
        float bx = quad.getX(2) - quad.getX(0);
        float by = quad.getY(2) - quad.getY(0);
        float bz = quad.getZ(2) - quad.getZ(0);
        float cx = quad.getX(3) - quad.getX(0);
        float cy = quad.getY(3) - quad.getY(0);
        float cz = quad.getZ(3) - quad.getZ(0);
        float n1x = ay * bz - az * by;
        float n1y = az * bx - ax * bz;
        float n1z = ax * by - ay * bx;
        float n2x = by * cz - bz * cy;
        float n2y = bz * cx - bx * cz;
        float n2z = bx * cy - by * cx;
        float length1 = length(n1x, n1y, n1z);
        float length2 = length(n2x, n2y, n2z);
        float nx = n1x + n2x;
        float ny = n1y + n2y;
        float nz = n1z + n2z;
        float normalLength = length(nx, ny, nz);
        if (!(normalLength > 1.0e-7F) || !Float.isFinite(normalLength)) {
            return null;
        }
        nx /= normalLength;
        ny /= normalLength;
        nz /= normalLength;
        float red = 0.0F;
        float green = 0.0F;
        float blue = 0.0F;
        for (int vertex = 0; vertex < 4; vertex++) {
            // Block quads carry ARGB after Fabric tinting. Sodium's fluid writer instead
            // supplies a separate, already converted ABGR array for its terrain vertices.
            int color = fluidColorsAbgr == null ? quad.getColor(vertex)
                    : ColorARGB.toABGR(fluidColorsAbgr[vertex]);
            red += GiSemanticPacking.srgbToLinear(ARGB.red(color));
            green += GiSemanticPacking.srgbToLinear(ARGB.green(color));
            blue += GiSemanticPacking.srgbToLinear(ARGB.blue(color));
        }
        red *= 0.25F;
        green *= 0.25F;
        blue *= 0.25F;
        GiSemanticSpriteColorAtlas.LinearRgb spriteColor = GiSemanticSpriteColorAtlas.color(spriteId);
        int provenance = GiSemanticProvenance.RESOURCE_DERIVED | GiSemanticProvenance.MATERIAL_DERIVED;
        if (spriteColor == null) {
            spriteColor = GiSemanticPaletteFactory.fallbackAlbedo(state);
            provenance |= GiSemanticProvenance.MODDED_FALLBACK;
        }
        red *= spriteColor.red();
        green *= spriteColor.green();
        blue *= spriteColor.blue();
        SurfaceMaterialPolicy.Descriptor descriptor = SurfaceMaterialPolicy.forTerrain(
                state, sodiumMaterial.isTranslucent()
        );
        String key = GiSemanticPaletteFactory.canonicalKey(state, descriptor, medium);
        if (fluidColorsAbgr != null || quad.getTintIndex() >= 0) {
            provenance |= GiSemanticProvenance.BIOME_TINTED;
        }
        return new GiSemanticQuadSample(
                localIndex, key, GiSemanticMaterial.from(descriptor), medium,
                nx, ny, nz, Math.clamp(0.5F * (length1 + length2), 1.0F / 65535.0F, 1.0F),
                red, green, blue, provenance
        );
    }

    private static float length(final float x, final float y, final float z) {
        return (float) Math.sqrt(x * x + y * y + z * z);
    }

}
