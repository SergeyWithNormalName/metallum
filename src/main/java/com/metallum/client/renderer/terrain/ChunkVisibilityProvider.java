package com.metallum.client.renderer.terrain;

/** A completed terrain visibility walk that can prove whether a box reaches a visible receiver. */
public interface ChunkVisibilityProvider {
    int graphFrame();

    int renderFrame();

    float buildDistance();

    boolean isBoxVisible(double minX, double minY, double minZ, double maxX, double maxY, double maxZ);
}
