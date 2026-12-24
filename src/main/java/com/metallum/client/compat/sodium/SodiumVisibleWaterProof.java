package com.metallum.client.compat.sodium;

import com.metallum.client.metal.render.WaterHiZReflectionRenderer;
import com.metallum.client.renderer.terrain.WaterVisibilityProof;
import net.caffeinemc.mods.sodium.client.util.iterator.ByteIterator;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager;
import net.caffeinemc.mods.sodium.client.render.chunk.data.SectionRenderDataStorage;
import net.caffeinemc.mods.sodium.client.render.chunk.data.SectionRenderDataUnsafe;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderList;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderListIterable;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import java.util.Iterator;

/** Main-camera translucent candidates, evaluated immediately before the water snapshot. */
public final class SodiumVisibleWaterProof implements WaterVisibilityProof {
    private static final SodiumVisibleWaterProof INSTANCE = new SodiumVisibleWaterProof();
    private RenderSectionManager mainCameraManager;

    private SodiumVisibleWaterProof() {}

    @Override
    public void beginFrame() {
        mainCameraManager = null;
    }

    @Override
    public void onLevelClosed() {
        mainCameraManager = null;
    }

    public static void observeMainCamera(final RenderSectionManager manager) {
        INSTANCE.mainCameraManager = manager;
        WaterHiZReflectionRenderer.setWaterVisibilityProof(INSTANCE);
    }

    public static void onManagerDestroyed(final RenderSectionManager manager) {
        if (INSTANCE.mainCameraManager == manager) INSTANCE.mainCameraManager = null;
    }

    @Override
    public int receivers(final int possible) {
        if (mainCameraManager == null) return possible;
        try {
            ChunkRenderListIterable lists = mainCameraManager.getRenderLists();
            if (lists == null) return possible;
            Iterator<ChunkRenderList> regions = lists.iterator(true);
            if (regions == null) return possible;
            int receivers = 0;
            while (regions.hasNext()) {
                ChunkRenderList list = regions.next();
                if (list == null || list.getRegion() == null) return possible;
                RenderRegion region = list.getRegion();
                if (region.getResources() == null) continue;
                SodiumZeroSkyRegionAccess state = (SodiumZeroSkyRegionAccess) region;
                for (TerrainRenderPass pass : DefaultTerrainRenderPasses.ALL) {
                    int eligible = possible & (pass == DefaultTerrainRenderPasses.TRANSLUCENT
                            ? SodiumWaterCensus.TRANSLUCENT : SodiumWaterCensus.OPAQUE | SodiumWaterCensus.WETTABLE);
                    if ((receivers & eligible) == eligible) continue;
                    SectionRenderDataStorage storage = region.getStorage(pass);
                    if (storage == null) continue;
                    ByteIterator sections = list.sectionsWithGeometryIterator(true);
                    // All three pinned Sodium builds return null for a list with zero geometry.
                    if (sections == null) break;
                    while (sections.hasNext()) {
                        int index = sections.nextByteAsInt();
                        if (SectionRenderDataUnsafe.getSliceMask(storage.getDataPointer(index)) == 0) continue;
                        receivers |= SodiumWaterCensus.flagsForPass(state.metallum$reflectionReceivers(index), pass) & eligible;
                        if ((receivers & eligible) == eligible) break;
                    }
                    if ((receivers & possible) == possible) return receivers;
                }
            }
            return receivers;
        } catch (RuntimeException | LinkageError ignored) { return possible; }
    }
}
