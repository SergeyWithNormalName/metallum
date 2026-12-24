package com.metallum.client.compat.sodium;

import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderList;

/** Exact-version bridge used while constructing one region's planar-reflection list. */
public interface SodiumPlanarReflectionBatchAccess {
    ChunkRenderList metallum$planarReflectionList();
    void metallum$preparePlanarReflectionBatch(
            long reflectionToken,
            long sections0,
            long sections1,
            long sections2,
            long sections3
    );
}
