package com.metallum.client.metal.render;

import com.metallum.client.gi.field.GiFieldLayout;
import com.metallum.client.gi.source.GiDirectSourceLayout;
import com.metallum.client.gi.source.GiStaticSourceState;
import com.metallum.client.lighting.AdvancedLight;
import com.metallum.client.lighting.LightWorldToken;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Cached CPU-only source grid for local rays; it performs no GI field or GPU work. */
final class GodRayLocalStaticSourceSelection {
    private final AdvancedLight[] planeSources =
            new AdvancedLight[GiDirectSourceLayout.STATIC_QUERY_BATCH_SOURCE_COUNT];
    private final int[] planeCounts =
            new int[GiDirectSourceLayout.STATIC_QUERY_BATCH_BRICKS];
    private final int[] originScratch = new int[GiDirectSourceLayout.CASCADE_COUNT * 3];

    private Selection cached;
    private long revisionCounter;

    Selection select(
            final SourceAccess access,
            final LightWorldToken expectedWorld,
            final double cameraX,
            final double cameraY,
            final double cameraZ
    ) {
        Objects.requireNonNull(access, "access");
        if (expectedWorld == null || !Double.isFinite(cameraX)
                || !Double.isFinite(cameraY) || !Double.isFinite(cameraZ)) {
            return null;
        }
        try {
            fillOrigins(cameraX, cameraY, cameraZ, this.originScratch);
        } catch (ArithmeticException | IllegalArgumentException exception) {
            return null;
        }

        GiStaticSourceState before = access.staticSourceStateForGi(expectedWorld.dimensionId());
        if (before == null || !before.world().equals(expectedWorld)
                || !access.staticSourceIdentityMatchesForGi(before.world(), before.registryEpoch())) {
            return null;
        }
        Selection current = this.cached;
        if (current != null && current.world().equals(expectedWorld)
                && current.registryEpoch() == before.registryEpoch()
                && current.matchesOrigins(this.originScratch)) {
            return access.staticSourceIdentityMatchesForGi(before.world(), before.registryEpoch())
                    ? current : null;
        }

        try {
            Selection rebuilt;
            try {
                rebuilt = build(access, before, this.originScratch);
            } finally {
                Arrays.fill(this.planeSources, null);
                Arrays.fill(this.planeCounts, 0);
            }
            if (rebuilt == null || !access.staticSourceIdentityMatchesForGi(
                    before.world(), before.registryEpoch())) {
                this.cached = null;
                return null;
            }
            this.cached = rebuilt;
            return rebuilt;
        } catch (RuntimeException exception) {
            // A stale registry owner, malformed bucket, or concurrent lifecycle change is
            // recoverable. Never expose a partially rebuilt or prior-world grid.
            this.cached = null;
            return null;
        }
    }

    private Selection build(
            final SourceAccess access,
            final GiStaticSourceState state,
            final int[] origins
    ) {
        Map<SourceIdentity, Integer> sourceIndices = new HashMap<>();
        List<AdvancedLight> sources = new ArrayList<>();
        int[][] brickSourceIndices = new int[GiDirectSourceLayout.TOTAL_BRICKS][];
        for (int cascade = 0; cascade < GiDirectSourceLayout.CASCADE_COUNT; cascade++) {
            for (int z = 0; z < GiDirectSourceLayout.BRICKS_PER_AXIS; z++) {
                Arrays.fill(this.planeSources, null);
                Arrays.fill(this.planeCounts, 0);
                access.copyStaticSourcesForGiPlane(
                        state.world(), origins, cascade, z, this.planeSources, this.planeCounts);
                for (int row = 0; row < GiDirectSourceLayout.STATIC_QUERY_BATCH_BRICKS; row++) {
                    int count = this.planeCounts[row];
                    if (count < 0 || count > GiDirectSourceLayout.MAX_STATIC_SOURCES_PER_BRICK) {
                        return null;
                    }
                    int brick = cascade * GiDirectSourceLayout.BRICKS_PER_CASCADE
                            + z * GiDirectSourceLayout.STATIC_QUERY_BATCH_BRICKS + row;
                    int[] indices = new int[count];
                    int sourceOffset = row * GiDirectSourceLayout.MAX_STATIC_SOURCES_PER_BRICK;
                    for (int slot = 0; slot < count; slot++) {
                        AdvancedLight light = this.planeSources[sourceOffset + slot];
                        if (light == null || light.kind()
                                != com.metallum.client.lighting.LightSourceKind.BLOCK
                                || light.shadowSourceClass()
                                != com.metallum.client.lighting.LocalShadowSourceClass.STATIC_CACHE) {
                            return null;
                        }
                        SourceIdentity identity = new SourceIdentity(light.stableId(), light.generation());
                        Integer sourceIndex = sourceIndices.get(identity);
                        if (sourceIndex == null) {
                            if (sources.size() >= MAX_SELECTED_SOURCES) return null;
                            sourceIndex = sources.size();
                            sourceIndices.put(identity, sourceIndex);
                            sources.add(light);
                        } else if (!samePayload(sources.get(sourceIndex), light)) {
                            return null;
                        }
                        indices[slot] = sourceIndex;
                    }
                    brickSourceIndices[brick] = indices;
                }
            }
        }
        if (!access.staticSourceIdentityMatchesForGi(state.world(), state.registryEpoch())) return null;
        long nextRevision = Math.incrementExact(this.revisionCounter);
        Selection selection = new Selection(
                state.world(), state.registryEpoch(), nextRevision, origins, sources, brickSourceIndices);
        this.revisionCounter = nextRevision;
        return selection;
    }

    private static void fillOrigins(
            final double cameraX, final double cameraY, final double cameraZ, final int[] result
    ) {
        if (result == null || result.length != GiDirectSourceLayout.CASCADE_COUNT * 3) {
            throw new IllegalArgumentException("Local God-Ray origin scratch has an invalid size");
        }
        int x = floorToInt(cameraX);
        int y = floorToInt(cameraY);
        int z = floorToInt(cameraZ);
        for (int cascade = 0; cascade < GiDirectSourceLayout.CASCADE_COUNT; cascade++) {
            result[cascade * 3] = checkedCenteredOrigin(x, cascade);
            result[cascade * 3 + 1] = checkedCenteredOrigin(y, cascade);
            result[cascade * 3 + 2] = checkedCenteredOrigin(z, cascade);
        }
    }

    /** Mirrors GiFieldLayout's snapping while rejecting overflow before its int subtraction. */
    private static int checkedCenteredOrigin(final int cameraBlock, final int cascade) {
        long span = GiFieldLayout.spanBlocks(cascade);
        long unsnapped = (long) cameraBlock - span / 2L;
        if (unsnapped < Integer.MIN_VALUE || unsnapped > Integer.MAX_VALUE) {
            throw new ArithmeticException("Local God-Ray centered origin subtraction overflowed");
        }
        long snap = GiFieldLayout.originSnapBlocks(cascade);
        long origin = Math.floorDiv(unsnapped, snap) * snap;
        long maximum = origin + span;
        if (origin < Integer.MIN_VALUE || origin > Integer.MAX_VALUE
                || maximum < Integer.MIN_VALUE || maximum > Integer.MAX_VALUE) {
            throw new ArithmeticException("Local God-Ray cascade span left integer world range");
        }
        // Keep this path tied to the canonical layout arithmetic while ensuring it cannot wrap.
        int canonical = GiFieldLayout.centeredOriginBlock(cameraBlock, cascade);
        if (canonical != (int) origin) {
            throw new IllegalStateException("Local God-Ray origin disagrees with GiFieldLayout");
        }
        return canonical;
    }

    private static int floorToInt(final double value) {
        double floored = Math.floor(value);
        if (floored < Integer.MIN_VALUE || floored > Integer.MAX_VALUE) {
            throw new ArithmeticException("Local God-Ray camera left integer world range");
        }
        return (int) floored;
    }

    private static boolean samePayload(final AdvancedLight left, final AdvancedLight right) {
        return left.stableId() == right.stableId() && left.generation() == right.generation()
                && left.kind() == right.kind() && left.x() == right.x() && left.y() == right.y()
                && left.z() == right.z() && left.radius() == right.radius()
                && left.red() == right.red() && left.green() == right.green()
                && left.blue() == right.blue() && left.intensity() == right.intensity()
                && left.priority() == right.priority()
                && left.denseCellEligible() == right.denseCellEligible()
                && left.shadowSourceClass() == right.shadowSourceClass()
                && left.shadowEmitterFootprint().equals(right.shadowEmitterFootprint());
    }

    private record SourceIdentity(long stableId, long generation) { }

    interface SourceAccess {
        GiStaticSourceState staticSourceStateForGi(String expectedDimension);
        boolean staticSourceIdentityMatchesForGi(LightWorldToken world, long expectedEpoch);
        void copyStaticSourcesForGiPlane(
                LightWorldToken world, int[] origins, int cascade, int brickZ,
                AdvancedLight[] destination, int[] counts);
    }

    record Selection(
            LightWorldToken world,
            long registryEpoch,
            long revision,
            int[] origins,
            List<AdvancedLight> sources,
            int[][] brickSourceIndices
    ) {
        Selection {
            if (world == null || registryEpoch <= 0L || revision <= 0L || origins == null
                    || origins.length != GiDirectSourceLayout.CASCADE_COUNT * 3
                    || sources == null || sources.size() > MAX_SELECTED_SOURCES
                    || brickSourceIndices == null
                    || brickSourceIndices.length != GiDirectSourceLayout.TOTAL_BRICKS) {
                throw new IllegalArgumentException("Local God-Ray static source grid is invalid");
            }
            origins = origins.clone();
            sources = List.copyOf(sources);
            int[][] copy = new int[brickSourceIndices.length][];
            for (int brick = 0; brick < copy.length; brick++) {
                int[] row = brickSourceIndices[brick];
                if (row == null || row.length > GiDirectSourceLayout.MAX_STATIC_SOURCES_PER_BRICK) {
                    throw new IllegalArgumentException("Local God-Ray bucket count is invalid");
                }
                copy[brick] = row.clone();
                for (int index : copy[brick]) {
                    if (index < 0 || index >= sources.size()) {
                        throw new IllegalArgumentException("Local God-Ray bucket index is invalid");
                    }
                }
            }
            brickSourceIndices = copy;
        }

        boolean matchesOrigins(final int[] candidate) {
            return candidate != null && Arrays.equals(this.origins, candidate);
        }

        @Override public int[] origins() { return this.origins.clone(); }
        @Override public int[][] brickSourceIndices() {
            int[][] copy = new int[this.brickSourceIndices.length][];
            for (int index = 0; index < copy.length; index++) {
                copy[index] = this.brickSourceIndices[index].clone();
            }
            return copy;
        }
    }

    static final int MAX_SELECTED_SOURCES =
            GiDirectSourceLayout.TOTAL_BRICKS * GiDirectSourceLayout.MAX_STATIC_SOURCES_PER_BRICK;
}
