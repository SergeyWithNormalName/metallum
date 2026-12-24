package com.metallum.client.material.labpbr;

import net.minecraft.client.renderer.texture.atlas.SpriteSource;
import net.minecraft.resources.Identifier;
import java.util.List;
import java.util.Map;

/** Data sidecars must not enter the albedo atlas or reduce its global mip level. */
public final class LabPbrSpriteSourceFilter {
    private LabPbrSpriteSourceFilter() {}

    public static void removeSidecars(Map<Identifier, SpriteSource.DiscardableLoader> sprites) {
        for (Identifier base : List.copyOf(sprites.keySet())) {
            if (!sprites.containsKey(base)) continue;
            remove(sprites, base.withPath(base.getPath() + "_n"));
            remove(sprites, base.withPath(base.getPath() + "_s"));
        }
    }

    private static void remove(Map<Identifier, SpriteSource.DiscardableLoader> sprites, Identifier id) {
        SpriteSource.DiscardableLoader loader = sprites.remove(id);
        if (loader != null) loader.discard();
    }
}
