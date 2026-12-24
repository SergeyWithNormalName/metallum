package com.metallum.client.renderer.terrain;

import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4fc;

/** Access to the raster projection cached by the active terrain renderer. */
public interface TerrainProjectionAccess {
    @Nullable Matrix4fc metallum$terrainRasterProjection();
}
