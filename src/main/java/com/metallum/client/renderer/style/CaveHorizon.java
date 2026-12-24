package com.metallum.client.renderer.style;

import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FogType;

/** A sky-light value of zero alone is also normal inside a building or a tunnel. */
public final class CaveHorizon {
    // Carry the result with the extracted frame. A global "underground" flag
    // could hide the next frame's sky after a teleport or world change.
    public interface State {
        void metallum$setEnclosed(boolean enclosed);
        boolean metallum$isEnclosed();
    }

    private final BlockPos.MutableBlockPos probe = new BlockPos.MutableBlockPos();

    public static boolean enclosed(FogData fog) {
        return fog instanceof State state && state.metallum$isEnclosed();
    }

    public void apply(FogData fog, Camera camera, ClientLevel level, int chunks, FogType medium, boolean blocked) {
        boolean closed = !blocked && medium == FogType.NONE && chunks > 0
                && level.dimensionType().skybox() == DimensionType.Skybox.OVERWORLD
                && level.dimensionType().hasSkyLight() && covered(level, camera.blockPosition(), chunks);
        applyVisibility(fog, chunks, closed);
    }

    private boolean covered(ClientLevel level, BlockPos eye, int chunks) {
        if (level.getBrightness(LightLayer.SKY, eye) != 0) return false;
        int x = eye.getX(), y = eye.getY(), z = eye.getZ();
        if (!roof(level, x, y, z)) return false;
        // Check for daylight around the camera, independently of yaw and
        // of local block emission. Never request missing chunks.
        int limit = Math.min(64, chunks * 16 - 8);
        for (int r = 8; r <= limit; r *= 2) {
            for (int dx = -r; dx <= r; dx += r) {
                for (int dz = -r; dz <= r; dz += r) {
                    if (dx == 0 && dz == 0) continue;
                    // Include rising entrances. Even a completely dark viewpoint
                    // can have a clear view out through the side of a mountain.
                    int px = x + dx, pz = z + dz;
                    if (!roof(level, px, y, pz)
                            || level.getBrightness(LightLayer.SKY, probe.set(px, y, pz)) > 0
                            || level.getBrightness(LightLayer.SKY, probe.set(px, y + r / 2, pz)) > 0) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static boolean roof(ClientLevel level, int x, int y, int z) {
        var chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
        return chunk != null && chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x & 15, z & 15) >= y + 12;
    }

    static void applyVisibility(FogData fog, int chunks, boolean closed) {
        if (!(fog instanceof State state)) return;
        state.metallum$setEnclosed(closed);
        if (!closed) return;

        // Match the clear color to the end of the full-detail chunks even
        // when DH disabled distance fog. Preserve environmental restrictions.
        float end = chunks * 16.0f;
        fog.renderDistanceStart = end * 0.78f;
        fog.renderDistanceEnd = end;
        fog.color.set(0.006f, 0.008f, 0.012f, fog.color.w);
    }
}
