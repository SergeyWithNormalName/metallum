package com.metallum.client.compat.sodium;

import com.metallum.client.renderer.terrain.ChunkVisibilityProvider;
import net.caffeinemc.mods.sodium.client.render.chunk.occlusion.SectionTree;

/** Reuses the renderer's live trees without copying the section graph. */
public record SodiumChunkVisibilityProvider(SectionTree graph, SectionTree render,
                                            SectionTree.NotInTreePredicate unknown) implements ChunkVisibilityProvider {
    public boolean tracks(final SectionTree graph, final SectionTree render) {
        return this.graph == graph && this.render == render;
    }

    @Override
    public int graphFrame() {
        return graph.getFrame();
    }

    @Override
    public int renderFrame() {
        return render.getFrame();
    }

    @Override
    public float buildDistance() {
        return graph.buildDistance;
    }

    @Override
    public boolean isBoxVisible(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        return graph.isBoxVisible(minX, minY, minZ, maxX, maxY, maxZ, unknown)
                || (render != graph && render.isBoxVisible(minX, minY, minZ, maxX, maxY, maxZ, unknown));
    }
}
