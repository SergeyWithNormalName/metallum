package com.metallum.client.gui.style;

import com.mojang.blaze3d.textures.GpuTexture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.data.AtlasIds;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Extracts and caches normalized UV rectangles for 24 canonical Minecraft block textures from the
 * active {@link AtlasIds#BLOCKS} {@link TextureAtlas}, automatically refreshing on resource pack reloads.
 */
final class BlockAtlasPreviewData implements AutoCloseable {
    static final int TILE_COUNT = 24;
    static final int RECT_TABLE_BYTES = TILE_COUNT * 16;

    private static final Identifier[] TILE_SPRITES = {
            Identifier.withDefaultNamespace("block/grass_block_top"),          // 0
            Identifier.withDefaultNamespace("block/grass_block_side"),         // 1
            Identifier.withDefaultNamespace("block/grass_block_side_overlay"), // 2
            Identifier.withDefaultNamespace("block/dirt"),                     // 3
            Identifier.withDefaultNamespace("block/sand"),                     // 4
            Identifier.withDefaultNamespace("block/stone"),                    // 5
            Identifier.withDefaultNamespace("block/cobblestone"),              // 6
            Identifier.withDefaultNamespace("block/oak_log"),                  // 7
            Identifier.withDefaultNamespace("block/oak_log_top"),              // 8
            Identifier.withDefaultNamespace("block/oak_leaves"),               // 9
            Identifier.withDefaultNamespace("block/oak_planks"),               // 10
            Identifier.withDefaultNamespace("block/red_terracotta"),           // 11
            Identifier.withDefaultNamespace("block/white_terracotta"),         // 12
            Identifier.withDefaultNamespace("block/torch"),                    // 13
            Identifier.withDefaultNamespace("block/lantern"),                  // 14
            Identifier.withDefaultNamespace("block/glowstone"),                // 15
            Identifier.withDefaultNamespace("block/netherrack"),               // 16
            Identifier.withDefaultNamespace("block/end_stone"),                // 17
            Identifier.withDefaultNamespace("block/obsidian"),                 // 18
            Identifier.withDefaultNamespace("block/deepslate"),                // 19
            Identifier.withDefaultNamespace("block/diamond_ore"),              // 20
            Identifier.withDefaultNamespace("block/lava_still"),               // 21
            Identifier.withDefaultNamespace("block/yellow_terracotta"),        // 22
            Identifier.withDefaultNamespace("block/cyan_terracotta")           // 23
    };

    private Arena rectsArena;
    private MemorySegment rectsSegment;
    private GpuTexture cachedAtlasTexture;

    @Nullable
    GpuTexture resolveAtlasTexture() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.getAtlasManager() == null) {
                return null;
            }
            TextureAtlas atlas = mc.getAtlasManager().getAtlasOrThrow(AtlasIds.BLOCKS);
            if (atlas == null) {
                return null;
            }
            GpuTexture texture = atlas.getTexture();
            if (texture == null || texture.isClosed()) {
                return null;
            }
            if (texture != cachedAtlasTexture || rectsSegment == null) {
                rebuildRectsTable(atlas, texture);
            }
            return texture;
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    @Nullable
    MemorySegment rectsSegment() {
        return rectsSegment;
    }

    private void rebuildRectsTable(final TextureAtlas atlas, final GpuTexture texture) {
        if (rectsArena == null || rectsSegment == null) {
            rectsArena = Arena.ofConfined();
            rectsSegment = rectsArena.allocate(RECT_TABLE_BYTES, 16);
        }
        ByteBuffer buf = rectsSegment.asByteBuffer().order(ByteOrder.nativeOrder());
        buf.clear();
        TextureAtlasSprite missing = atlas.missingSprite();
        for (int i = 0; i < TILE_COUNT; i++) {
            TextureAtlasSprite sprite = atlas.getSprite(TILE_SPRITES[i]);
            if (sprite == null) {
                sprite = missing;
            }
            float u0 = sprite != null ? sprite.getU0() : 0.0f;
            float v0 = sprite != null ? sprite.getV0() : 0.0f;
            float u1 = sprite != null ? sprite.getU1() : 1.0f;
            float v1 = sprite != null ? sprite.getV1() : 1.0f;
            int off = i * 16;
            buf.putFloat(off, u0);
            buf.putFloat(off + 4, v0);
            buf.putFloat(off + 8, u1);
            buf.putFloat(off + 12, v1);
        }
        cachedAtlasTexture = texture;
    }

    @Override
    public void close() {
        cachedAtlasTexture = null;
        if (rectsArena != null) {
            rectsArena.close();
            rectsArena = null;
            rectsSegment = null;
        }
    }
}
