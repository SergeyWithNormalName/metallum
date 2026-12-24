package com.metallum.client.compat.vanilla;

import com.metallum.client.lighting.TerrainLightVisibility;
import com.metallum.client.lighting.reflection.FrozenReflectionVerticalBounds;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionTerrainPagePublisher.UnavailableSource;
import com.metallum.client.lighting.reflection.geometry.ChestReflectionSources;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionRuntime;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionScene;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionTerrainPagePublisher;
import net.minecraft.core.BlockPos;
import org.jspecify.annotations.Nullable;
import com.metallum.client.metal.render.WaterHiZReflectionRenderer;
import com.metallum.client.renderer.terrain.ChunkVisibilityProvider;
import com.metallum.client.renderer.terrain.WaterVisibilityProof;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.core.SectionPos;

import static net.minecraft.core.SectionPos.posToSectionCoord;

/** Reuses Minecraft's completed visible-section list. Unknown meshes keep all possible receiver types. */
public final class VanillaVisibleTerrain implements WaterVisibilityProof, ChunkVisibilityProvider {
    private static final long REFLECTION_PRELOAD_INTERVAL = 200_000_000L;
    public interface VisibleMesh {
        int metallum$visibleReceiverFlags();
        GeometryReflectionTerrainPagePublisher.@Nullable BoundsReceipt metallum$reflectionBounds();
    }

    private final LongOpenHashSet visible = new LongOpenHashSet(8192);
    private final BlockPos.MutableBlockPos reflectionLookup = new BlockPos.MutableBlockPos();
    private long nextReflectionPreload;
    private int frame;
    private int flags;
    private float distance;
    private boolean receiverSetKnown;

    static void install() {
        WaterHiZReflectionRenderer.setWaterVisibilityProof(new VanillaVisibleTerrain());
    }

    @Override
    public void onLevelClosed() {
        TerrainLightVisibility.invalidate(this);
        visible.clear();
        receiverSetKnown = false;
        flags = 0;
        nextReflectionPreload = 0;
    }

    @Override
    public void beginFrame() {
        frame++;
        flags = 0;
        receiverSetKnown = true;
        visible.clear();
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel world = minecraft.level;
        if (world == null) {
            TerrainLightVisibility.invalidate(this);
            receiverSetKnown = false;
            return;
        }
        var sections = minecraft.levelRenderer.visibleSections();
        for (int index = 0; index < sections.size(); index++) {
            var section = sections.get(index);
            visible.add(section.getSectionNode());
            if (section instanceof VisibleMesh mesh) {
                int sectionFlags = mesh.metallum$visibleReceiverFlags();
                if (sectionFlags < 0) receiverSetKnown = false;
                else flags |= sectionFlags;
            } else {
                receiverSetKnown = false;
            }
        }
        var position = minecraft.gameRenderer.mainCamera().position();
        int renderDistance = minecraft.options.getEffectiveRenderDistance();
        distance = renderDistance * 16.0f;
        if (GeometryReflectionRuntime.computeSourcesActive()) {
            var scene = GeometryReflectionScene.global();
            scene.camera(world, position.x, position.y, position.z, renderDistance);
            ChestReflectionSources.global().frame(world, position.x, position.y, position.z);
            var area = minecraft.levelRenderer.viewArea();
            if (area != null) {
                long now = System.nanoTime();
                if (nextReflectionPreload == 0 || now - nextReflectionPreload >= 0) {
                    nextReflectionPreload = now + REFLECTION_PRELOAD_INTERVAL;
                    prepareReflectionSections(world, minecraft.levelRenderer, area, scene);
                }
                scene.latchTerrainPageFrame(world, key -> {
                    var owner = reflectionOwner(area, key);
                    return owner instanceof VisibleMesh mesh ? mesh.metallum$reflectionBounds() : null;
                });
            }
        }
        TerrainLightVisibility.publish(this, world,
                SectionPos.asLong(posToSectionCoord(position.x), posToSectionCoord(position.y), posToSectionCoord(position.z)),
                this, position.x, position.y, position.z);
    }

    private SectionRenderDispatcher.@Nullable RenderSection reflectionOwner(final ViewArea area, final long key) {
        reflectionLookup.set(SectionPos.x(key) << 4, SectionPos.y(key) << 4, SectionPos.z(key) << 4);
        var owner = area.getRenderSectionAt(reflectionLookup);
        return owner != null && owner.getSectionNode() == key ? owner : null;
    }

    private void prepareReflectionSections(final ClientLevel world, final LevelRenderer renderer,
                                           final ViewArea area, final GeometryReflectionScene scene) {
        var dispatcher = renderer.sectionRenderDispatcher();
        boolean workerAvailable = dispatcher != null && dispatcher.getCompileQueueSize() == 0
                && dispatcher.getFreeBufferCount() > 0;
        for (var preload : scene.terrainPagePreloads(8, 4)) {
            long key = preload.key();
            int x = SectionPos.x(key), y = SectionPos.y(key), z = SectionPos.z(key);
            var chunk = world.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false);
            if (chunk == null) {
                scene.terrainPageUnavailable(world, key, UnavailableSource.VANILLA_OWNER);
                continue;
            }
            boolean outside = FrozenReflectionVerticalBounds.isOutsideBuildHeight(world, y);
            int index = world.getSectionIndexFromSectionY(y);
            var sections = chunk.getSections();
            var physical = !outside && index >= 0 && index < sections.length ? sections[index] : null;
            if ((outside || physical != null && physical.hasOnlyAir()) && scene.terrainPageAir(world, key, chunk, physical)) {
                continue;
            }
            if (physical == null) {
                scene.terrainPageUnavailable(world, key, UnavailableSource.VANILLA_OWNER);
                continue;
            }
            var owner = reflectionOwner(area, key);
            if (owner == null || !readyNeighbors(world, x, z)) {
                scene.terrainPageUnavailable(world, key, UnavailableSource.VANILLA_OWNER);
                continue;
            }
            if (workerAvailable) {
                // Use Minecraft's ordinary worker and section owner. Never schedule a load or a detached mesh.
                owner.compileAsync(new RenderRegionCache().createRegion(world, key));
                workerAvailable = false;
            }
        }
    }

    private static boolean readyNeighbors(final ClientLevel world, final int x, final int z) {
        var chunks = world.getChunkSource();
        var light = chunks.getLightEngine();
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                int neighborX = x + dx;
                int neighborZ = z + dz;
                if (chunks.getChunk(neighborX, neighborZ, ChunkStatus.FULL, false) == null
                        || !light.lightOnInColumn(SectionPos.getZeroNode(neighborX, neighborZ))) return false;
            }
        }
        return true;
    }

    @Override
    public int receivers(final int possible) {
        return receiverSetKnown ? flags & possible : possible;
    }

    @Override public int graphFrame() { return frame; }
    @Override public int renderFrame() { return frame; }
    @Override public float buildDistance() { return distance; }

    @Override
    public boolean isBoxVisible(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        if (!receiverSetKnown || visible.isEmpty()) return true;
        for (int y = posToSectionCoord(minY); y <= posToSectionCoord(maxY); y++) {
            for (int z = posToSectionCoord(minZ); z <= posToSectionCoord(maxZ); z++) {
                for (int x = posToSectionCoord(minX); x <= posToSectionCoord(maxX); x++) {
                    if (visible.contains(SectionPos.asLong(x, y, z))) return true;
                }
            }
        }
        return false;
    }
}
