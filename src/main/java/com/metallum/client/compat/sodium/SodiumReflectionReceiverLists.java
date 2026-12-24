package com.metallum.client.compat.sodium;

import net.caffeinemc.mods.sodium.client.render.chunk.data.SectionRenderDataUnsafe;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderList;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderListIterable;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;

import java.util.ArrayList;
import java.util.Iterator;

/** Reuses the main view's visibility and ordering, with private batches for receiver export. */
public final class SodiumReflectionReceiverLists implements ChunkRenderListIterable {
    public interface Region {
        ChunkRenderList metallum$receiverList(long token);
        void metallum$prepareReceiverBatch(long token, long a, long b, long c, long d);
    }

    private static final SodiumReflectionReceiverLists REPLAY = new SodiumReflectionReceiverLists();
    private static long nextToken;
    private static long activeToken;
    private final ArrayList<ChunkRenderList> lists = new ArrayList<>();

    private SodiumReflectionReceiverLists() {}

    public static ChunkRenderListIterable select(ChunkRenderListIterable ordinary, TerrainRenderPass pass, int flags) {
        release();
        int eligible = flags & (pass.isTranslucent() ? SodiumWaterCensus.TRANSLUCENT
                : SodiumWaterCensus.OPAQUE | SodiumWaterCensus.WETTABLE);
        activeToken = ++nextToken;
        if (activeToken == 0) activeToken = ++nextToken;
        Iterator<ChunkRenderList> regions = ordinary.iterator(false);
        while (eligible != 0 && regions.hasNext()) {
            ChunkRenderList original = regions.next();
            var region = original.getRegion();
            var storage = region.getStorage(pass);
            if (storage == null || region.getResources() == null) continue;
            var sections = original.sectionsWithGeometryIterator(false);
            if (sections == null) continue;
            var state = (SodiumZeroSkyRegionAccess) region;
            var replay = (Region) region;
            ChunkRenderList selected = null;
            long a = 0, b = 0, c = 0, d = 0;
            while (sections.hasNext()) {
                int index = sections.nextByteAsInt();
                int mask = SodiumWaterCensus.flagsForPass(state.metallum$reflectionReceivers(index), pass);
                if ((mask & eligible) == 0 || SectionRenderDataUnsafe.getSliceMask(storage.getDataPointer(index)) == 0)
                    continue;
                if (selected == null) selected = replay.metallum$receiverList(activeToken);
                selected.add(index);
                long bit = 1L << (index & 63);
                switch (index >>> 6) {
                    case 0 -> a |= bit;
                    case 1 -> b |= bit;
                    case 2 -> c |= bit;
                    case 3 -> d |= bit;
                    default -> throw new IllegalStateException("Invalid Sodium section index " + index);
                }
            }
            if (selected != null) {
                replay.metallum$prepareReceiverBatch(activeToken, a, b, c, d);
                REPLAY.lists.add(selected);
            }
        }
        return REPLAY;
    }

    public static long activeToken() {
        return activeToken;
    }

    public static void release() {
        activeToken = 0L;
        REPLAY.lists.clear();
    }

    @Override
    public Iterator<ChunkRenderList> iterator(boolean reverse) {
        return (reverse ? lists.reversed() : lists).iterator();
    }
}
