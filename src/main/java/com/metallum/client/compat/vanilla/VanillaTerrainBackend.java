package com.metallum.client.compat.vanilla;

import com.metallum.Metallum;
import com.metallum.client.metal.render.MetalDevice;
import com.metallum.client.renderer.terrain.TerrainBackendBridge;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;

/** Uses the game's section meshes, visibility and sorted index buffers. */
public final class VanillaTerrainBackend implements TerrainBackendBridge {
    @Override
    public boolean usesVanillaVertexMetadata() {
        return true;
    }

    @Override
    public boolean usesNativeAdvancedTerrainSources() {
        return MetalDevice.canPrewarmNativeTerrain();
    }

    @Override
    public boolean preflight(final MetalDevice device) {
        VanillaVisibleTerrain.install();
        long started = System.nanoTime();
        int nativePasses = device.prewarmTerrain(pass -> switch (pass) {
            case SOLID -> ChunkSectionLayer.SOLID.pipeline();
            case CUTOUT -> ChunkSectionLayer.CUTOUT.pipeline();
            case TRANSLUCENT -> ChunkSectionLayer.TRANSLUCENT.pipeline();
        });
        Metallum.LOGGER.info("METALLUM_VANILLA_LOADING_PREFLIGHT complete terrain_passes=3 elapsed_ms={} native_terrain_passes={}",
                (System.nanoTime() - started) / 1_000_000.0, nativePasses);
        return nativePasses == 3;
    }
}
