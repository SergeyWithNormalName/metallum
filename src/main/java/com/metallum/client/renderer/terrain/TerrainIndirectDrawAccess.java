package com.metallum.client.renderer.terrain;

import com.mojang.blaze3d.buffers.GpuBufferSlice;

/** Render-pass operations for renderer-owned, immutable indirect command ranges. */
public interface TerrainIndirectDrawAccess {
    void setUniform(String name, GpuBufferSlice slice);

    void drawIndexedIndirectOwned(GpuBufferSlice commands, int drawCount, long carrierCount,
                                  boolean zeroSky, boolean waterOnly);
}
