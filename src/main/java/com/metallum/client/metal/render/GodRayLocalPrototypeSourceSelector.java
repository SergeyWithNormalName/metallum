package com.metallum.client.metal.render;

import com.metallum.client.gi.source.GiDirectSourceLayout;
import com.metallum.client.gi.source.GiStaticSourceState;
import com.metallum.client.lighting.AdvancedLight;
import com.metallum.client.lighting.AdvancedLightRegistry;
import com.metallum.client.lighting.LightWorldToken;
import com.metallum.client.renderer.LightingModel;
import com.metallum.client.renderer.temporal.FrameState;
import org.jspecify.annotations.Nullable;

import java.util.List;

/** Copies a cached CPU-only static source grid into the local-ray frame contract. */
final class GodRayLocalPrototypeSourceSelector {
    static final int MAX_SELECTED_SOURCES = GodRayLocalStaticSourceSelection.MAX_SELECTED_SOURCES;
    static final float MAX_LOCAL_RADIUS = 8.0f;

    private final GodRayLocalStaticSourceSelection staticSelection =
            new GodRayLocalStaticSourceSelection();
    private final GodRayLocalStaticSourceSelection.SourceAccess sourceAccess =
            new RegistrySourceAccess(AdvancedLightRegistry.global());
    private GodRayLocalStaticSourceSelection.@Nullable Selection cachedSelection;
    private @Nullable SourceGrid cachedSourceGrid;

    @Nullable
    SourceFrame select(
            final LightWorldToken world,
            final FrameState frame
    ) {
        SourceBatchFrame batch = selectBatch(world, frame);
        return batch == null ? null : batch.primary();
    }

    @Nullable
    SourceBatchFrame selectBatch(
            final LightWorldToken world,
            final FrameState frame
    ) {
        if (world == null || frame == null
                || frame.lightingModel() != LightingModel.ADVANCED
                || frame.worldIdentity() == 0L) {
            return null;
        }

        FrameState.CameraPosition camera = frame.currentCameraPosition();
        GodRayLocalStaticSourceSelection.Selection selection = this.staticSelection.select(
                this.sourceAccess, world, camera.x(), camera.y(), camera.z());
        if (selection == null || selection.sources().isEmpty()) return null;
        SourceGrid grid = sourceGrid(selection);
        if (grid == null || grid.sources().isEmpty()) {
            return null;
        }
        return new SourceBatchFrame(
                grid, world, frame.worldIdentity(), frame.dimensionIdentity(),
                frame.submitIndex(), frame.frameId(), frame.lightingGenerationId()
        );
    }

    private @Nullable SourceGrid sourceGrid(
            final GodRayLocalStaticSourceSelection.Selection selection
    ) {
        if (selection == this.cachedSelection) return this.cachedSourceGrid;
        this.cachedSelection = selection;
        this.cachedSourceGrid = null;
        try {
            List<SourceRecord> sources = selection.sources().stream()
                    .map(SourceRecord::from).toList();
            this.cachedSourceGrid = new SourceGrid(selection.world(), selection.revision(), selection.origins(),
                    sources, selection.brickSourceIndices());
            return this.cachedSourceGrid;
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private record RegistrySourceAccess(AdvancedLightRegistry registry)
            implements GodRayLocalStaticSourceSelection.SourceAccess {
        @Override
        public GiStaticSourceState staticSourceStateForGi(final String expectedDimension) {
            return this.registry.staticSourceStateForGi(expectedDimension);
        }

        @Override
        public boolean staticSourceIdentityMatchesForGi(
                final LightWorldToken world, final long expectedEpoch
        ) {
            return this.registry.staticSourceIdentityMatchesForGi(world, expectedEpoch);
        }

        @Override
        public void copyStaticSourcesForGiPlane(
                final LightWorldToken world, final int[] origins, final int cascade, final int brickZ,
                final AdvancedLight[] destination, final int[] counts
        ) {
            this.registry.copyStaticSourcesForGiPlane(
                    world, origins, cascade, brickZ, destination, counts);
        }
    }

    record SourceRecord(
            long stableId,
            long generation,
            double x,
            double y,
            double z,
            float radius,
            float red,
            float green,
            float blue,
            float intensity,
            boolean emitsFromCenterBlock
    ) {
        SourceRecord {
            if (stableId == 0L || generation <= 0L
                    || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                    || !Float.isFinite(radius) || radius <= 0.0f
                    || !Float.isFinite(intensity) || intensity <= 0.0f) {
                throw new IllegalArgumentException("Local God-Ray static source payload is invalid");
            }
        }

        private static SourceRecord from(final AdvancedLight light) {
            return new SourceRecord(
                    light.stableId(), light.generation(), light.x(), light.y(), light.z(),
                    Math.min(light.radius(), MAX_LOCAL_RADIUS), light.red(), light.green(),
                    light.blue(), light.intensity(), emitsFromCenterBlock(light)
            );
        }

        private static boolean emitsFromCenterBlock(final AdvancedLight light) {
            final int x = (int) Math.floor(light.x());
            final int y = (int) Math.floor(light.y());
            final int z = (int) Math.floor(light.z());
            // Half-block positions survive camera-relative float packing exactly.
            // A compacted source still needs its real emitter footprint to own that cell.
            return light.x() == x + 0.5 && light.y() == y + 0.5 && light.z() == z + 0.5
                    && light.emitsFromBlock(x, y, z);
        }
    }

    record SourceGrid(
            LightWorldToken world,
            long revision,
            int[] origins,
            List<SourceRecord> sources,
            int[][] brickSourceIndices
    ) {
        SourceGrid {
            if (world == null || revision <= 0L || origins == null || origins.length != 9
                    || sources == null || sources.size() > MAX_SELECTED_SOURCES
                    || brickSourceIndices == null
                    || brickSourceIndices.length != GiDirectSourceLayout.TOTAL_BRICKS) {
                throw new IllegalArgumentException("Local God-Ray static source grid is invalid");
            }
            origins = origins.clone();
            sources = List.copyOf(sources);
            int[][] copied = new int[brickSourceIndices.length][];
            for (int brick = 0; brick < copied.length; brick++) {
                int[] row = brickSourceIndices[brick];
                if (row == null || row.length > GiDirectSourceLayout.MAX_STATIC_SOURCES_PER_BRICK) {
                    throw new IllegalArgumentException("Local God-Ray static bucket exceeds the per-brick cap");
                }
                copied[brick] = row.clone();
                for (int index : copied[brick]) {
                    if (index < 0 || index >= sources.size()) {
                        throw new IllegalArgumentException("Local God-Ray static bucket index is invalid");
                    }
                }
            }
            brickSourceIndices = copied;
        }

        @Override public int[] origins() { return this.origins.clone(); }
        @Override public int[][] brickSourceIndices() {
            int[][] copy = new int[this.brickSourceIndices.length][];
            for (int index = 0; index < copy.length; index++) {
                copy[index] = this.brickSourceIndices[index].clone();
            }
            return copy;
        }

        int originBlock(final int cascade, final int axis) {
            return this.origins[cascade * 3 + axis];
        }

        int sourceCountForBrick(final int brick) {
            return this.brickSourceIndices[brick].length;
        }

        int sourceIndexForBrickSlot(final int brick, final int slot) {
            return this.brickSourceIndices[brick][slot];
        }
    }

    record SourceFrame(
            SourceRecord source,
            LightWorldToken world,
            String dimensionId,
            long submitIndex,
            long frameId,
            long lightingGenerationId,
            long worldIdentity,
            long dimensionIdentity
    ) {
        boolean matches(final FrameState frame) {
            return frame != null && this.source.stableId() != 0L
                    && this.submitIndex == frame.submitIndex()
                    && this.frameId == frame.frameId()
                    && this.lightingGenerationId == frame.lightingGenerationId()
                    && this.worldIdentity == frame.worldIdentity()
                    && this.dimensionIdentity == frame.dimensionIdentity()
                    && this.world != null && this.world.generation() > 0L
                    && !this.dimensionId.isBlank() && this.source.generation() > 0L
                    && Float.isFinite(this.source.radius()) && this.source.radius() > 0.0f
                    && Float.isFinite(this.source.intensity()) && this.source.intensity() > 0.0f;
        }

        double x() { return this.source.x(); }
        double y() { return this.source.y(); }
        double z() { return this.source.z(); }
        float radius() { return this.source.radius(); }
        float red() { return this.source.red(); }
        float green() { return this.source.green(); }
        float blue() { return this.source.blue(); }
        float intensity() { return this.source.intensity(); }
        long stableId() { return this.source.stableId(); }
        long sourceGeneration() { return this.source.generation(); }
        long lightWorldGeneration() { return this.world.generation(); }
    }

    record SourceBatchFrame(
            SourceGrid grid,
            LightWorldToken world,
            long worldIdentity,
            long dimensionIdentity,
            long submitIndex,
            long frameId,
            long lightingGenerationId
    ) {
        SourceBatchFrame {
            if (grid == null || world == null || !grid.world().equals(world)
                    || worldIdentity == 0L || lightingGenerationId <= 0L) {
                throw new IllegalArgumentException("Local God-Ray source grid frame identity is invalid");
            }
        }

        List<SourceRecord> sources() { return this.grid.sources(); }

        SourceFrame primary() {
            SourceRecord source = this.grid.sources().getFirst();
            return new SourceFrame(
                    source, this.world, this.world.dimensionId(), this.submitIndex, this.frameId,
                    this.lightingGenerationId, this.worldIdentity, this.dimensionIdentity
            );
        }

        boolean matches(final FrameState frame) {
            return frame != null && this.submitIndex == frame.submitIndex()
                    && this.frameId == frame.frameId()
                    && this.lightingGenerationId == frame.lightingGenerationId()
                    && this.worldIdentity == frame.worldIdentity()
                    && this.dimensionIdentity == frame.dimensionIdentity()
                    && this.world.generation() > 0L
                    && !this.world.dimensionId().isBlank()
                    && !this.grid.sources().isEmpty()
                    && this.grid.sources().size() <= MAX_SELECTED_SOURCES;
        }
    }
}
