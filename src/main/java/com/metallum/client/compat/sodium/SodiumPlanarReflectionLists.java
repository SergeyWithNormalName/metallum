package com.metallum.client.compat.sodium;

import com.metallum.client.metal.render.PlanarReflectionRenderer;
import com.metallum.client.renderer.temporal.FrameState.CameraPosition;
import net.caffeinemc.mods.sodium.client.render.chunk.LocalSectionIndex;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionFlags;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderList;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderListIterable;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegionManager;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.Objects;

/** Exact Sodium 0.9.1 opaque-section list for the reflected camera's clipped frustum. */
public final class SodiumPlanarReflectionLists implements ChunkRenderListIterable {
    private static final float SECTION_BORDER = 1.0f;
    private static final Comparator<ChunkRenderList> REGION_ORDER = Comparator
            .comparingInt((ChunkRenderList list) -> list.getRegion().getX())
            .thenComparingInt(list -> list.getRegion().getY())
            .thenComparingInt(list -> list.getRegion().getZ());
    private static final SodiumPlanarReflectionLists MIRRORED_LISTS = new SodiumPlanarReflectionLists();
    private static long activeToken;

    private final ArrayList<ChunkRenderList> lists = new ArrayList<>();
    private final Matrix4f frustumProjection = new Matrix4f();
    private final FrustumIntersection frustum = new FrustumIntersection();

    private SodiumPlanarReflectionLists() {
    }

    public static ChunkRenderListIterable select(
            final ChunkRenderListIterable ordinaryLists,
            final RenderRegionManager regions
    ) {
        Objects.requireNonNull(ordinaryLists, "ordinaryLists");
        Objects.requireNonNull(regions, "regions");
        long token = PlanarReflectionRenderer.activeTerrainToken();
        if (token == 0L) {
            release();
            return ordinaryLists;
        }
        if (activeToken == token) {
            return MIRRORED_LISTS;
        }

        release();
        Matrix4fc clipFromWorldRelative = Objects.requireNonNull(
                PlanarReflectionRenderer.activeTerrainVisibilityProjection(),
                "active planar-reflection visibility projection"
        );
        CameraPosition camera = Objects.requireNonNull(
                PlanarReflectionRenderer.activeCameraPosition(),
                "active planar-reflection camera position"
        );
        activeToken = token;
        PlanarReflectionRenderer.registerTerrainCleanup(SodiumPlanarReflectionLists::release);
        MIRRORED_LISTS.build(regions, clipFromWorldRelative, camera, token);
        return MIRRORED_LISTS;
    }

    public static void release() {
        MIRRORED_LISTS.lists.clear();
        activeToken = 0L;
    }

    private void build(
            final RenderRegionManager manager,
            final Matrix4fc clipFromWorldRelative,
            final CameraPosition camera,
            final long token
    ) {
        updateFrustum(this.frustum, this.frustumProjection, clipFromWorldRelative);
        for (RenderRegion region : manager.getLoadedRegions()) {
            if (region.getResources() == null || !intersectsRegion(camera, region)) {
                continue;
            }
            SodiumPlanarReflectionBatchAccess reflectedRegion = (SodiumPlanarReflectionBatchAccess) region;
            ChunkRenderList list = reflectedRegion.metallum$planarReflectionList();
            list.reset((int) token);
            long sections0 = 0L;
            long sections1 = 0L;
            long sections2 = 0L;
            long sections3 = 0L;
            for (int index = 0; index < RenderRegion.REGION_SIZE; index++) {
                if ((region.getSectionFlags(index) & RenderSectionFlags.MASK_HAS_BLOCK_GEOMETRY) == 0) {
                    continue;
                }
                int sectionX = region.getChunkX() + LocalSectionIndex.unpackX(index);
                int sectionY = region.getChunkY() + LocalSectionIndex.unpackY(index);
                int sectionZ = region.getChunkZ() + LocalSectionIndex.unpackZ(index);
                double minimumX = (double) sectionX * 16.0;
                double minimumY = (double) sectionY * 16.0;
                double minimumZ = (double) sectionZ * 16.0;
                if (!intersectsAabb(
                        camera,
                        minimumX,
                        minimumY,
                        minimumZ,
                        minimumX + 16.0,
                        minimumY + 16.0,
                        minimumZ + 16.0
                )) {
                    continue;
                }
                list.add(index);
                long bit = 1L << (index & 63);
                switch (index >>> 6) {
                    case 0 -> sections0 |= bit;
                    case 1 -> sections1 |= bit;
                    case 2 -> sections2 |= bit;
                    case 3 -> sections3 |= bit;
                    default -> throw new IllegalStateException("Invalid region section " + index);
                }
            }
            if (list.getSectionsWithGeometryCount() > 0) {
                reflectedRegion.metallum$preparePlanarReflectionBatch(
                        token, sections0, sections1, sections2, sections3
                );
                this.lists.add(list);
            }
        }
        this.lists.sort(REGION_ORDER);
    }

    static void updateFrustum(
            final FrustumIntersection frustum,
            final Matrix4f projection,
            final Matrix4fc clipFromWorldRelative
    ) {
        // JOML extracts six homogeneous -w..w planes. Convert the Metal near/far
        // convention without changing x/y/w, so z=0..w is tested exactly.
        projection.set(clipFromWorldRelative)
                .m02(2.0f * clipFromWorldRelative.m02() - clipFromWorldRelative.m03())
                .m12(2.0f * clipFromWorldRelative.m12() - clipFromWorldRelative.m13())
                .m22(2.0f * clipFromWorldRelative.m22() - clipFromWorldRelative.m23())
                .m32(2.0f * clipFromWorldRelative.m32() - clipFromWorldRelative.m33());
        frustum.set(projection, false);
    }

    private boolean intersectsRegion(
            final CameraPosition camera,
            final RenderRegion region
    ) {
        double minimumX = (double) region.getChunkX() * 16.0;
        double minimumY = (double) region.getChunkY() * 16.0;
        double minimumZ = (double) region.getChunkZ() * 16.0;
        return intersectsAabb(
                camera,
                minimumX,
                minimumY,
                minimumZ,
                minimumX + RenderRegion.REGION_WIDTH * 16.0,
                minimumY + RenderRegion.REGION_HEIGHT * 16.0,
                minimumZ + RenderRegion.REGION_LENGTH * 16.0
        );
    }

    private boolean intersectsAabb(
            final CameraPosition camera,
            final double minimumX,
            final double minimumY,
            final double minimumZ,
            final double maximumX,
            final double maximumY,
            final double maximumZ
    ) {
        return this.frustum.testAab(
                (float) (minimumX - camera.x()) - SECTION_BORDER,
                (float) (minimumY - camera.y()) - SECTION_BORDER,
                (float) (minimumZ - camera.z()) - SECTION_BORDER,
                (float) (maximumX - camera.x()) + SECTION_BORDER,
                (float) (maximumY - camera.y()) + SECTION_BORDER,
                (float) (maximumZ - camera.z()) + SECTION_BORDER
        );
    }

    @Override
    public Iterator<ChunkRenderList> iterator(final boolean reverse) {
        if (!reverse) {
            return this.lists.iterator();
        }
        return new Iterator<>() {
            private int index = SodiumPlanarReflectionLists.this.lists.size();

            @Override
            public boolean hasNext() {
                return this.index > 0;
            }

            @Override
            public ChunkRenderList next() {
                if (!hasNext()) {
                    throw new NoSuchElementException();
                }
                return SodiumPlanarReflectionLists.this.lists.get(--this.index);
            }
        };
    }
}
