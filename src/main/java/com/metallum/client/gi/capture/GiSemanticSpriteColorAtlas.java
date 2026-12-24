package com.metallum.client.gi.capture;

import com.metallum.client.gi.semantic.GiSemanticPacking;
import com.metallum.mixin.gi.GiSemanticSpriteContentsAccessor;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;

/** Immutable atlas-epoch copy of alpha-weighted linear sprite averages. */
public final class GiSemanticSpriteColorAtlas {
    private static final LinearRgb BLACK = new LinearRgb(0.0F, 0.0F, 0.0F);

    public record LinearRgb(float red, float green, float blue) {
    }

    private static volatile Map<Identifier, LinearRgb> colors = Map.of();

    private GiSemanticSpriteColorAtlas() {
    }

    public static void publish(final SpriteLoader.Preparations preparations) {
        Map<Identifier, LinearRgb> next = new HashMap<>();
        for (Map.Entry<Identifier, TextureAtlasSprite> entry : preparations.regions().entrySet()) {
            if (MissingTextureAtlasSprite.getLocation().equals(entry.getKey())) continue;
            try {
                NativeImage image = ((GiSemanticSpriteContentsAccessor)
                        (Object) entry.getValue().contents()).metallum$getOriginalImage();
                LinearRgb color = average(image);
                if (color != null) next.put(entry.getKey(), color);
            } catch (RuntimeException ignored) {
                // The block's fallback albedo covers a malformed sprite.
            }
        }
        colors = Map.copyOf(next);
    }

    public static @Nullable LinearRgb color(final @Nullable Identifier spriteId) {
        return spriteId == null ? null : colors.get(spriteId);
    }

    static @Nullable LinearRgb average(final NativeImage image) {
        if (image == null || image.isClosed() || image.getWidth() <= 0 || image.getHeight() <= 0) {
            return null;
        }
        double red = 0.0;
        double green = 0.0;
        double blue = 0.0;
        double alphaWeight = 0.0;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int pixel = image.getPixel(x, y);
                double alpha = ARGB.alpha(pixel) / 255.0;
                if (alpha <= 0.0) continue;
                red += GiSemanticPacking.srgbToLinear(ARGB.red(pixel)) * alpha;
                green += GiSemanticPacking.srgbToLinear(ARGB.green(pixel)) * alpha;
                blue += GiSemanticPacking.srgbToLinear(ARGB.blue(pixel)) * alpha;
                alphaWeight += alpha;
            }
        }
        if (alphaWeight <= 0.0) {
            return BLACK;
        }
        return new LinearRgb(
                (float) (red / alphaWeight),
                (float) (green / alphaWeight),
                (float) (blue / alphaWeight)
        );
    }
}
