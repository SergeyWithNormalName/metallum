package com.metallum.client.lighting;

import com.metallum.Metallum;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import com.metallum.client.renderer.terrain.ChunkVisibilityProvider;
import net.minecraft.core.SectionPos;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;

/** Render-thread view of the completed, unfrustum-tested terrain visibility walk. */
public final class TerrainLightVisibility {
    static final double RECEIVER_GUARD = 2.0;
    private static final int MAX_MEMOIZED_SOURCES = 16384;
    private static final int MAX_MEMOIZED_SECTIONS = 8192;
    private static final byte SECTION_BOUNDS_KNOWN = 1 << 0;
    private static final byte SECTION_BOUNDS_MAY_RECEIVE = 1 << 1;
    private static final byte SECTION_ENCLOSED_KNOWN = 1 << 2;
    private static final byte SECTION_ENCLOSED_VALUE = 1 << 3;

    // Pre-size both caches above their entry caps so open-addressed tables never rehash.
    private static final Long2IntOpenHashMap RECEIVER_CACHE_SLOTS = new Long2IntOpenHashMap(MAX_MEMOIZED_SOURCES);
    private static final AdvancedLight[] RECEIVER_CACHE_LIGHTS = new AdvancedLight[MAX_MEMOIZED_SOURCES];
    private static final boolean[] RECEIVER_CACHE_VISIBLE = new boolean[MAX_MEMOIZED_SOURCES];
    private static final Long2IntOpenHashMap SECTION_CACHE_SLOTS = new Long2IntOpenHashMap(MAX_MEMOIZED_SECTIONS);
    private static final DirectLightFrustum.Bounds[] SECTION_CACHE_BOUNDS =
            new DirectLightFrustum.Bounds[MAX_MEMOIZED_SECTIONS];
    private static final byte[] SECTION_CACHE_STATES = new byte[MAX_MEMOIZED_SECTIONS];
    private static int sectionCacheSize;

    static {
        RECEIVER_CACHE_SLOTS.defaultReturnValue(-1);
        SECTION_CACHE_SLOTS.defaultReturnValue(-1);
    }

    private static @Nullable TerrainLightVisibility current;

    private final Object owner;
    private final Object world;
    private final long cameraSection;
    private final @Nullable ChunkVisibilityProvider provider;
    private final int treeFrame;
    private final int renderTreeFrame;
    private final float buildDistance;
    private final @Nullable BoxVisibilityQuery testQuery;
    private double cameraX;
    private double cameraY;
    private double cameraZ;
    private static long nextReceipt;

    @FunctionalInterface
    interface BoxVisibilityQuery {
        boolean isBoxVisible(
                double minX, double minY, double minZ,
                double maxX, double maxY, double maxZ
        );
    }

    private TerrainLightVisibility(
            final Object owner,
            final Object world,
            final long cameraSection,
            final @Nullable ChunkVisibilityProvider provider,
            final int treeFrame,
            final int renderTreeFrame,
            final float buildDistance,
            final @Nullable BoxVisibilityQuery testQuery
    ) {
        this.owner = owner;
        this.world = world;
        this.cameraSection = cameraSection;
        this.provider = provider;
        this.treeFrame = treeFrame;
        this.renderTreeFrame = renderTreeFrame;
        this.buildDistance = buildDistance;
        this.testQuery = testQuery;
    }

    public static boolean enabled() {
        return AdvancedLightingRuntime.isActive();
    }

    public static void publish(final Object owner, final Object world, final long cameraSection,
                               final ChunkVisibilityProvider provider,
                               final double cameraX, final double cameraY, final double cameraZ) {
        int treeFrame = provider.graphFrame();
        int renderFrame = provider.renderFrame();
        if (current == null || current.owner != owner || current.world != world
                || current.provider != provider || current.cameraSection != cameraSection
                || current.treeFrame != treeFrame || current.renderTreeFrame != renderFrame) {
            current = new TerrainLightVisibility(owner, world, cameraSection, provider,
                    treeFrame, renderFrame, provider.buildDistance(), null);
            clearCaches();
        }
        current.cameraX = cameraX;
        current.cameraY = cameraY;
        current.cameraZ = cameraZ;
    }

    static TerrainLightVisibility publishForTesting(
            final Object owner,
            final Object world,
            final long cameraSection,
            final int treeFrame,
            final float buildDistance,
            final BoxVisibilityQuery query,
            final double cameraX,
            final double cameraY,
            final double cameraZ
    ) {
        if (current == null || current.owner != owner || current.world != world
                || current.cameraSection != cameraSection || current.treeFrame != treeFrame
                || current.buildDistance != buildDistance || current.testQuery != query) {
            current = new TerrainLightVisibility(owner, world, cameraSection, null,
                    treeFrame, treeFrame, buildDistance, query);
            clearCaches();
        }
        current.cameraX = cameraX;
        current.cameraY = cameraY;
        current.cameraZ = cameraZ;
        return current;
    }

    public static void invalidate(final Object owner) {
        if (current != null && current.owner == owner) {
            current = null;
            clearCaches();
        }
    }

    static @Nullable TerrainLightVisibility forFrame(final Object world, final DirectLightFrustum view) {
        if (current == null || world != current.world || !matchesCameraSection(
                current.cameraSection, view.cameraX(), view.cameraY(), view.cameraZ())
                || Math.abs(view.cameraX() - current.cameraX) > 1.0
                || Math.abs(view.cameraY() - current.cameraY) > 1.0
                || Math.abs(view.cameraZ() - current.cameraZ) > 1.0) {
            return null;
        }
        return current;
    }

    static boolean matchesCameraSection(final long section, final double x, final double y, final double z) {
        return SectionPos.asLong(SectionPos.posToSectionCoord(x), SectionPos.posToSectionCoord(y),
                SectionPos.posToSectionCoord(z)) == section;
    }

    static int receiverCacheSize() {
        return RECEIVER_CACHE_SLOTS.size();
    }

    static int sectionCacheSize() {
        return sectionCacheSize;
    }

    boolean mayReceiveBounds(final DirectLightFrustum.@Nullable Bounds bounds, final DirectLightFrustum view) {
        if (!this.mayAttemptBoundsCull(bounds, view)) {
            return true;
        }
        return this.mayReceiveBoundsUncached(bounds);
    }

    boolean mayReceiveBounds(
            final long sectionKey,
            final DirectLightFrustum.@Nullable Bounds bounds,
            final DirectLightFrustum view
    ) {
        if (!this.mayAttemptBoundsCull(bounds, view)) {
            return true;
        }
        int slot = SECTION_CACHE_SLOTS.get(sectionKey);
        if (slot >= 0) {
            byte state = SECTION_CACHE_STATES[slot];
            DirectLightFrustum.Bounds cachedBounds = SECTION_CACHE_BOUNDS[slot];
            if ((state & SECTION_BOUNDS_KNOWN) != 0
                    && (cachedBounds == bounds || (cachedBounds != null && cachedBounds.equals(bounds)))) {
                return (state & SECTION_BOUNDS_MAY_RECEIVE) != 0;
            }
        }
        boolean mayReceive = this.mayReceiveBoundsUncached(bounds);
        if (slot < 0) {
            if (sectionCacheSize >= MAX_MEMOIZED_SECTIONS) {
                return mayReceive;
            }
            slot = sectionCacheSize++;
            SECTION_CACHE_SLOTS.put(sectionKey, slot);
        }
        SECTION_CACHE_BOUNDS[slot] = bounds;
        byte previousState = SECTION_CACHE_STATES[slot];
        SECTION_CACHE_STATES[slot] = (byte) ((previousState & ~(SECTION_BOUNDS_KNOWN | SECTION_BOUNDS_MAY_RECEIVE))
                | SECTION_BOUNDS_KNOWN
                | (mayReceive ? SECTION_BOUNDS_MAY_RECEIVE : 0));
        return mayReceive;
    }

    private boolean mayAttemptBoundsCull(
            final DirectLightFrustum.@Nullable Bounds bounds,
            final DirectLightFrustum view
    ) {
        if (view == null || bounds == null || !bounds.isValid()) {
            return false;
        }
        double radius = bounds.maximumRadius() + RECEIVER_GUARD;
        // Bound the farthest light center in [min, max] plus the maximum radius and receiver guard.
        double maxX = Math.max(Math.abs(bounds.minX() - view.cameraX()),
                Math.abs(bounds.maxX() - view.cameraX())) + radius + 32.0;
        double maxZ = Math.max(Math.abs(bounds.minZ() - view.cameraZ()),
                Math.abs(bounds.maxZ() - view.cameraZ())) + radius + 32.0;
        double buildDist = this.buildDistance;
        return Double.isFinite(maxX) && Double.isFinite(maxZ)
                && maxX * maxX + maxZ * maxZ < buildDist * buildDist;
    }

    private boolean mayReceiveBoundsUncached(final DirectLightFrustum.Bounds bounds) {
        double radius = bounds.maximumRadius() + RECEIVER_GUARD;
        double minX = bounds.minX() - radius;
        double minY = bounds.minY() - radius;
        double minZ = bounds.minZ() - radius;
        double maxX = bounds.maxX() + radius;
        double maxY = bounds.maxY() + radius;
        double maxZ = bounds.maxZ() + radius;
        if (!Double.isFinite(minX) || !Double.isFinite(minY) || !Double.isFinite(minZ)
                || !Double.isFinite(maxX) || !Double.isFinite(maxY) || !Double.isFinite(maxZ)) {
            return true;
        }
        return this.isBoxVisibleInGraphs(minX, minY, minZ, maxX, maxY, maxZ);
    }

    boolean mayReceive(final AdvancedLight light, final DirectLightFrustum view) {
        double radius = light.radius() + RECEIVER_GUARD;
        // Never treat the finite extent of Sodium's graph as occlusion. Bound the full
        // receiver sphere, including section corners, by the graph's horizontal reach.
        double maxX = Math.abs(light.x() - view.cameraX()) + radius + 32.0;
        double maxZ = Math.abs(light.z() - view.cameraZ()) + radius + 32.0;
        double buildDist = this.buildDistance;
        if (!Double.isFinite(maxX) || !Double.isFinite(maxZ)
                || !(maxX * maxX + maxZ * maxZ < buildDist * buildDist)) {
            return true;
        }
        long stableId = light.stableId();
        int slot = RECEIVER_CACHE_SLOTS.get(stableId);
        if (slot >= 0) {
            AdvancedLight cached = RECEIVER_CACHE_LIGHTS[slot];
            if (cached == light || (cached.radius() == light.radius()
                    && cached.x() == light.x() && cached.y() == light.y() && cached.z() == light.z())) {
                return RECEIVER_CACHE_VISIBLE[slot];
            }
        }
        boolean mayReceive = this.isBoxVisibleInGraphs(
                light.x() - radius, light.y() - radius, light.z() - radius,
                light.x() + radius, light.y() + radius, light.z() + radius
        );
        if (slot < 0) {
            slot = RECEIVER_CACHE_SLOTS.size();
            if (slot >= MAX_MEMOIZED_SOURCES) {
                return mayReceive;
            }
            RECEIVER_CACHE_SLOTS.put(stableId, slot);
        }
        RECEIVER_CACHE_LIGHTS[slot] = light;
        RECEIVER_CACHE_VISIBLE[slot] = mayReceive;
        return mayReceive;
    }

    /** The whole source section must be built and enclosed in both valid terrain graphs. */
    boolean sourceSectionEnclosed(final long section, final DirectLightFrustum view) {
        int x = SectionPos.sectionToBlockCoord(SectionPos.x(section));
        int y = SectionPos.sectionToBlockCoord(SectionPos.y(section));
        int z = SectionPos.sectionToBlockCoord(SectionPos.z(section));
        double reachX = Math.abs(x + 8.0 - view.cameraX()) + 40.0;
        double reachZ = Math.abs(z + 8.0 - view.cameraZ()) + 40.0;
        double buildDist = this.buildDistance;
        if (!(reachX * reachX + reachZ * reachZ < buildDist * buildDist)) {
            return false;
        }
        int slot = SECTION_CACHE_SLOTS.get(section);
        if (slot >= 0 && (SECTION_CACHE_STATES[slot] & SECTION_ENCLOSED_KNOWN) != 0) {
            return (SECTION_CACHE_STATES[slot] & SECTION_ENCLOSED_VALUE) != 0;
        }
        boolean enclosed = !this.isBoxVisibleInGraphs(
                x + 0.5, y + 0.5, z + 0.5,
                x + 15.5, y + 15.5, z + 15.5
        );
        if (slot < 0) {
            if (sectionCacheSize >= MAX_MEMOIZED_SECTIONS) {
                return enclosed;
            }
            slot = sectionCacheSize++;
            SECTION_CACHE_SLOTS.put(section, slot);
        }
        byte previousState = SECTION_CACHE_STATES[slot];
        SECTION_CACHE_STATES[slot] = (byte) ((previousState & ~(SECTION_ENCLOSED_KNOWN | SECTION_ENCLOSED_VALUE))
                | SECTION_ENCLOSED_KNOWN
                | (enclosed ? SECTION_ENCLOSED_VALUE : 0));
        return enclosed;
    }

    private boolean isBoxVisibleInGraphs(
            final double minX, final double minY, final double minZ,
            final double maxX, final double maxY, final double maxZ
    ) {
        if (this.testQuery != null) {
            return this.testQuery.isBoxVisible(minX, minY, minZ, maxX, maxY, maxZ);
        }
        return this.provider.isBoxVisible(minX, minY, minZ, maxX, maxY, maxZ);
    }

    private static void clearCaches() {
        if (!RECEIVER_CACHE_SLOTS.isEmpty()) {
            Arrays.fill(RECEIVER_CACHE_LIGHTS, 0, RECEIVER_CACHE_SLOTS.size(), null);
            RECEIVER_CACHE_SLOTS.clear();
        }
        if (sectionCacheSize > 0) {
            Arrays.fill(SECTION_CACHE_BOUNDS, 0, sectionCacheSize, null);
            Arrays.fill(SECTION_CACHE_STATES, 0, sectionCacheSize, (byte) 0);
            SECTION_CACHE_SLOTS.clear();
            sectionCacheSize = 0;
        }
    }

    void record(final int checked, final int excluded, final int upload, final long registryFrame) {
        if (checked == 0 || registryFrame < nextReceipt) {
            return;
        }
        nextReceipt = registryFrame + 120;
        int graphFrame = this.provider != null ? this.provider.graphFrame() : this.treeFrame;
        Metallum.LOGGER.info(
                "METALLUM_SODIUM_LIGHT_VISIBILITY mode=1 graph_frame={} checked={} enclosed={} upload={}",
                graphFrame, checked, excluded, upload);
    }
}
