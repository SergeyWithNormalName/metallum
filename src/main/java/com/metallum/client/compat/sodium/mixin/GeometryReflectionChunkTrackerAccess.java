package com.metallum.client.compat.sodium.mixin;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.caffeinemc.mods.sodium.client.render.chunk.map.ChunkTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Raw block/light flags view for the pinned Sodium owner-readiness diagnostic. */
@Mixin(value = ChunkTracker.class, remap = false)
public interface GeometryReflectionChunkTrackerAccess {
    @Accessor("chunkStatus")
    Long2IntOpenHashMap metallum$geometryChunkStatus();
}
