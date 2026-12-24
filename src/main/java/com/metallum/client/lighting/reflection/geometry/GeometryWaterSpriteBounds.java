package com.metallum.client.lighting.reflection.geometry;

import com.metallum.Metallum;

import java.util.Map;
import java.util.Objects;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.Identifier;

/** Immutable, reload-published block-atlas bounds for the two vanilla water sprites. */
public final class GeometryWaterSpriteBounds {
    private static final Identifier STILL = Identifier.withDefaultNamespace("block/water_still");
    private static final Identifier FLOW = Identifier.withDefaultNamespace("block/water_flow");
    private static final Rect ZERO = new Rect(0, 0, 0, 0);
    private static volatile Snapshot current = new Snapshot(ZERO, ZERO);

    public record Rect(float u0, float v0, float u1, float v1) {
        public Rect {
            if (!Float.isFinite(u0) || !Float.isFinite(v0) || !Float.isFinite(u1) || !Float.isFinite(v1)
                    || u0 < 0.0f || v0 < 0.0f || u1 > 1.0f || v1 > 1.0f
                    || u1 < u0 || v1 < v0) {
                throw new IllegalArgumentException("Invalid water sprite UV rectangle");
            }
        }

        public boolean present() { return u1 > u0 && v1 > v0; }
    }

    public record Snapshot(Rect waterStillSpriteUv, Rect waterFlowSpriteUv) {
        public Snapshot {
            Objects.requireNonNull(waterStillSpriteUv, "waterStillSpriteUv");
            Objects.requireNonNull(waterFlowSpriteUv, "waterFlowSpriteUv");
        }
    }

    private GeometryWaterSpriteBounds() { }

    /** Called from TextureAtlas.upload's render-thread tail; allocates only on atlas reload. */
    public static void publish(TextureAtlas atlas, SpriteLoader.Preparations preparations) {
        Objects.requireNonNull(atlas, "atlas");
        Objects.requireNonNull(preparations, "preparations");
        if (!TextureAtlas.LOCATION_BLOCKS.equals(atlas.location())) return;
        Map<Identifier, TextureAtlasSprite> regions = preparations.regions();
        Rect still = bounds(regions.get(STILL), preparations.width(), preparations.height());
        Rect flow = bounds(regions.get(FLOW), preparations.width(), preparations.height());
        current = new Snapshot(still, flow);
        Metallum.LOGGER.info("Geometry water texture atlas: still={} flow={}",
                still.present(), flow.present());
    }

    /** Lock-free immutable snapshot read by the render thread while encoding environment packets. */
    public static Snapshot current() { return current; }

    private static Rect bounds(TextureAtlasSprite sprite, int atlasWidth, int atlasHeight) {
        if (sprite == null || atlasWidth <= 0 || atlasHeight <= 0) return ZERO;
        // Sprite coordinates include Minecraft's atlas padding. getX()/getY() point
        // at the padded allocation, not at the first texel of the actual sprite.
        float u0 = sprite.getU0(), v0 = sprite.getV0();
        float u1 = sprite.getU1(), v1 = sprite.getV1();
        if (!Float.isFinite(u0) || !Float.isFinite(v0) || !Float.isFinite(u1) || !Float.isFinite(v1)
                || u0 < 0.0f || v0 < 0.0f || u1 > 1.0f || v1 > 1.0f
                || u1 <= u0 || v1 <= v0) return ZERO;
        return new Rect(u0, v0, u1, v1);
    }
}
