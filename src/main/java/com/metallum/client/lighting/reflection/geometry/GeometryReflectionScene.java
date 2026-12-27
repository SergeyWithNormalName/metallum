package com.metallum.client.lighting.reflection.geometry;

import com.metallum.Metallum;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.SectionPos;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.BitSet;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.LongSupplier;

/** Bounded source-only producer; render thread never constructs a BVH or waits for it. */
public final class GeometryReflectionScene {
    /** Stable, low-volume caller label retained independently of later scene transition telemetry. */
    public enum HardInvalidationReason {
        NONE("none"),
        CAMERA_WORLD_IDENTITY("camera_world_identity"),
        SIMPLIFIED_NEAR_GUARD("simplified_near_guard"),
        OPEN_WORLD_IDENTITY("open_world_identity"),
        ATLAS_RELOAD("atlas_reload"),
        UNTRUSTED_CANCELLED_PREPARATION("untrusted_cancelled_preparation"),
        UNSCOPED_KNOWN_SOURCE_BEGIN("unscoped_known_source_begin"),
        SUSPEND("suspend"),
        WORLD_CLOSE("world_close"),
        CHEST_KNOWN_SOURCE_INVALIDATION("chest_known_source_invalidation"),
        MODEL_SOURCE_LIFECYCLE("model_source_lifecycle"),
        CHEST_ATLAS_AVAILABILITY("chest_atlas_availability"),
        CHEST_BARRIER("chest_barrier"),
        ENABLE_CHEST_SOURCES("enable_chest_sources"),
        CHEST_SOURCE_CHANGE("chest_source_change"),
        OVERLAP_REBASE_NO_SAFE_COVERAGE("overlap_rebase_no_safe_coverage"),
        OVERLAP_REBASE_UNAVAILABLE("overlap_rebase_unavailable");

        private final String diagnosticName;
        HardInvalidationReason(String diagnosticName) { this.diagnosticName = diagnosticName; }
        public String diagnosticName() { return diagnosticName; }
    }
    public record Stamp(Object world, long atlas, long key, long task, Object sectionOwner,
            Object sourceIdentity, long presentationProof,
            com.metallum.client.gi.semantic.GiSemanticSectionTask issuedGiTask, long sourceEpoch) {
        public Stamp(Object world, long atlas, long key, long task, Object sectionOwner,
                Object sourceIdentity, long presentationProof,
                com.metallum.client.gi.semantic.GiSemanticSectionTask issuedGiTask) {
            this(world, atlas, key, task, sectionOwner, sourceIdentity, presentationProof, issuedGiTask, -1L);
        }
        public Stamp(Object world, long atlas, long key, long task, Object sectionOwner,
                Object sourceIdentity, long presentationProof) {
            this(world, atlas, key, task, sectionOwner, sourceIdentity, presentationProof, null, -1L);
        }
        /** Bound from this actual worker task, never from a later section/controller query. */
        public Stamp withIssuedGiTask(com.metallum.client.gi.semantic.GiSemanticSectionTask issued) {
            if (!(sourceIdentity instanceof com.metallum.client.gi.semantic.GiSemanticController.ReflectionSourceAuthority source)
                    || issued == null || issued.sectionKey() != key || !issued.world().equals(source.world())
                    || issued.paletteGeneration() != source.palette()) return this;
            return new Stamp(world, atlas, key, task, sectionOwner, sourceIdentity, presentationProof, issued, sourceEpoch);
        }
        Stamp withSourceIdentity(Object source) {
            return new Stamp(world, atlas, key, task, sectionOwner, source, presentationProof, issuedGiTask, sourceEpoch);
        }
        Stamp withSourceEpoch(long epoch) {
            return new Stamp(world, atlas, key, task, sectionOwner, sourceIdentity, presentationProof, issuedGiTask, epoch);
        }
    }
    public record Candidate(Stamp stamp, float[][] triangles, boolean valid, Lease lease,
            GeometryReflectionMesh.QuadSource[] provenance, String contentSignature) {
        public Candidate {
            if (contentSignature == null)
                contentSignature = GeometryReflectionScene.contentSignature(triangles, valid, provenance);
        }
        public Candidate(Stamp stamp, float[][] triangles, boolean valid, Lease lease,
                GeometryReflectionMesh.QuadSource[] provenance) {
            this(stamp, triangles, valid, lease, provenance, null);
        }
        public Candidate(Stamp stamp, float[][] triangles, boolean valid, Lease lease) {
            this(stamp, triangles, valid, lease, null, null);
        }
    }
    private record AcceptedSource(Object world, long atlas, long task, long epoch, Object sectionOwner,
            String contentSignature) {}
    /** A comparison recipe for one immutable ACK; it grants no authority while dirty. */
    private record BackingRecapture(Snapshot backing, AcceptedSource source, boolean chests, float[][] chest) {}
    private static final class SyntheticEmptyAuthority {
        final Object world, manager, owner;
        final long atlas, key, sourceEpoch, hardFloor;
        boolean outputClaimed, completed;
        SyntheticEmptyAuthority(Object world, long atlas, long key, Object manager, Object owner,
                long sourceEpoch, long hardFloor) {
            this.world = world; this.atlas = atlas; this.key = key; this.manager = manager; this.owner = owner;
            this.sourceEpoch = sourceEpoch; this.hardFloor = hardFloor;
        }
    }
    private final java.util.Set<String> reflectionImageMutationSites = new java.util.HashSet<>();
    private enum SourceMutationCause {
        UNCLASSIFIED, BLOCK_MUTATION, MESH_INPUT_MUTATION, TASK_ONLY_EPOCH_DRIFT, SECTION_REMOVED, COLUMN_UNLOAD,
        SOURCE_UNAVAILABLE, TASK_OUTPUT_DISCARDED, OUTPUT_AUTHORITY_MISMATCH,
        CONTENT_CHANGED_WITHOUT_BLOCK_MUTATION, BVH_BUDGET_EVICTION, SOURCE_TASK_TIMEOUT
    }
    /** Counts distinct retained payload arrays across outputs, current scene and worker snapshots. */
    public static final class Lease {
        private final int triangles;
        private int references = 1;
        private Lease(int triangles) { this.triangles = triangles; }
        synchronized void retain() { if (references <= 0) throw new IllegalStateException("retired reflection payload"); references++; }
        void release() {
            boolean last;
            synchronized (this) { if (references <= 0) throw new IllegalStateException("duplicate reflection payload release"); last = --references == 0; }
            if (last) synchronized (INSTANCE) { INSTANCE.retainedTriangles -= triangles; }
        }
    }
    public record Snapshot(long generation, Object world, long atlas, float[] packed, long queuedNanos, BitSet knownAir,
            int sourceTriangles, int outputTriangles, int coarsenedQuads, int mergedQuads,
            int knownCellCount, String knownMaskSha256, String sourceGeometrySha256,
            GeometryReflectionFarVoxelProxy.Stats farVoxelProxyStats, long[] cellSourceTasks,
            long[] cellSourceEpochs, boolean overlapRebase, int rebaseOverlapCells,
            int rebaseMaskedOverlapCells, int rebasedFromX, int rebasedFromY, int rebasedFromZ,
            GeometryReflectionPacketView packetView, String[] cellContentSignatures,
            GeometryReflectionCellBounds[] cellGeometryBounds, int[] cellOwnerIdentityHashes,
            String modelTextureId, List<GeometryReflectionEntityTextureArray.Material> modelMaterials) {
        public Snapshot(long generation, Object world, long atlas, float[] packed, long queuedNanos, BitSet knownAir,
                int sourceTriangles, int outputTriangles, int coarsenedQuads, int mergedQuads,
                int knownCellCount, String knownMaskSha256, String sourceGeometrySha256,
                GeometryReflectionFarVoxelProxy.Stats farVoxelProxyStats, long[] cellSourceTasks,
                long[] cellSourceEpochs, boolean overlapRebase, int rebaseOverlapCells,
                int rebaseMaskedOverlapCells, int rebasedFromX, int rebasedFromY, int rebasedFromZ,
                GeometryReflectionPacketView packetView, String[] cellContentSignatures,
                GeometryReflectionCellBounds[] cellGeometryBounds, int[] cellOwnerIdentityHashes, String modelTextureId) {
            this(generation, world, atlas, packed, queuedNanos, knownAir, sourceTriangles, outputTriangles,
                    coarsenedQuads, mergedQuads, knownCellCount, knownMaskSha256, sourceGeometrySha256,
                    farVoxelProxyStats, cellSourceTasks, cellSourceEpochs, overlapRebase, rebaseOverlapCells,
                    rebaseMaskedOverlapCells, rebasedFromX, rebasedFromY, rebasedFromZ, packetView,
                    cellContentSignatures, cellGeometryBounds, cellOwnerIdentityHashes, modelTextureId, List.of());
        }
        public Snapshot(long generation, Object world, long atlas, float[] packed, long queuedNanos, BitSet knownAir,
                int sourceTriangles, int outputTriangles, int coarsenedQuads, int mergedQuads,
                int knownCellCount, String knownMaskSha256, String sourceGeometrySha256,
                GeometryReflectionFarVoxelProxy.Stats farVoxelProxyStats, long[] cellSourceTasks,
                long[] cellSourceEpochs, boolean overlapRebase, int rebaseOverlapCells,
                int rebaseMaskedOverlapCells, int rebasedFromX, int rebasedFromY, int rebasedFromZ,
                GeometryReflectionPacketView packetView, String[] cellContentSignatures,
                GeometryReflectionCellBounds[] cellGeometryBounds, int[] cellOwnerIdentityHashes) {
            this(generation, world, atlas, packed, queuedNanos, knownAir, sourceTriangles, outputTriangles,
                    coarsenedQuads, mergedQuads, knownCellCount, knownMaskSha256, sourceGeometrySha256,
                    farVoxelProxyStats, cellSourceTasks, cellSourceEpochs, overlapRebase, rebaseOverlapCells,
                    rebaseMaskedOverlapCells, rebasedFromX, rebasedFromY, rebasedFromZ, packetView,
                    cellContentSignatures, cellGeometryBounds, cellOwnerIdentityHashes, null);
        }
        public Snapshot {
            // The fresh packed array's ownership transfers into the immutable snapshot;
            // copying it here would briefly double a worst-case 240 MiB packet.
            knownAir = knownAir == null ? new BitSet() : (BitSet)knownAir.clone();
            cellSourceTasks = cellSourceTasks == null ? new long[GeometryReflectionRangeConfig.COVERAGE_CELLS] : cellSourceTasks.clone();
            cellSourceEpochs = cellSourceEpochs == null ? new long[GeometryReflectionRangeConfig.COVERAGE_CELLS] : cellSourceEpochs.clone();
            cellContentSignatures = cellContentSignatures == null ? null : cellContentSignatures.clone();
            if (cellContentSignatures != null
                    && cellContentSignatures.length != GeometryReflectionRangeConfig.COVERAGE_CELLS)
                throw new IllegalArgumentException("per-cell source signature dimensions differ from reflection field");
            cellGeometryBounds = cellGeometryBounds == null ? null : cellGeometryBounds.clone();
            if (cellGeometryBounds != null
                    && cellGeometryBounds.length != GeometryReflectionRangeConfig.COVERAGE_CELLS)
                throw new IllegalArgumentException("per-cell geometry bounds dimensions differ from reflection field");
            cellOwnerIdentityHashes = cellOwnerIdentityHashes == null ? null : cellOwnerIdentityHashes.clone();
            modelMaterials = modelMaterials == null ? List.of() : List.copyOf(modelMaterials);
            if (cellOwnerIdentityHashes != null
                    && cellOwnerIdentityHashes.length != GeometryReflectionRangeConfig.COVERAGE_CELLS)
                throw new IllegalArgumentException("per-cell owner identity dimensions differ from reflection field");
            if (packetView == null) {
                boolean[] known = new boolean[GeometryReflectionRangeConfig.COVERAGE_CELLS];
                if (packed != null) for (int cell = 0; cell < known.length && 8 + cell < packed.length; cell++)
                    known[cell] = packed[8 + cell] >= .5f;
                int ox = packed == null || packed.length < 3 ? 0 : (int)packed[0] >> 4;
                int oy = packed == null || packed.length < 3 ? 0 : (int)packed[1] >> 4;
                int oz = packed == null || packed.length < 3 ? 0 : (int)packed[2] >> 4;
                packetView = new GeometryReflectionPacketView(new Object(), ox, oy, oz, ox, oy, oz,
                        GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS,
                        GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS, known);
            }
        }
        /** A serialized copy uses the unchanged backing origin and current storage-frame metadata. */
        @Override public float[] packed() {
            float[] copy = packed.clone();
            copy[7] = (float)(generation & 0xffffffL);
            for (int cell = 0; cell < GeometryReflectionRangeConfig.COVERAGE_CELLS; cell++)
                copy[8 + cell] = packetView.storageKnownAt(cell) ? 1f : 0f;
            return copy;
        }
        float[] packedForScene() { return packed; }
        public float packedValue(int index) {
            if (index == 7) return (float)(generation & 0xffffffL);
            if (index >= 8 && index < 8 + GeometryReflectionRangeConfig.COVERAGE_CELLS)
                return packetView.storageKnownAt(index - 8) ? 1f : 0f;
            return packed[index];
        }
        public int packedFloatCount() { return packed.length; }
        public long packedByteLength() { return packed.length * 4L; }
        public void copyPackedTo(MemorySegment target) {
            if (target.byteSize() < packed.length * 4L) throw new IllegalArgumentException("reflection upload target too small");
            MemorySegment.copy(MemorySegment.ofArray(packed), 0, target, 0, packed.length * 4L);
            copyMetadataTo(target);
        }
        /** Caller must have independently proved this GPU slot is retired and writable. */
        public void copyMetadataTo(MemorySegment target) {
            packetView.writeMetadata(target, generation);
        }
        public Object geometryIdentity() { return packetView.geometryIdentity(); }
        public int storageOriginX() { return packetView.storageOriginX(); }
        public int storageOriginY() { return packetView.storageOriginY(); }
        public int storageOriginZ() { return packetView.storageOriginZ(); }
        public int targetOriginX() { return packetView.targetOriginX(); }
        public int targetOriginY() { return packetView.targetOriginY(); }
        public int targetOriginZ() { return packetView.targetOriginZ(); }
        public boolean targetKnownAt(int cell) { return packetView.targetKnownAt(cell); }
        public boolean storageKnownAt(int cell) { return packetView.storageKnownAt(cell); }
        @Override public BitSet knownAir() { return (BitSet)knownAir.clone(); }
        @Override public long[] cellSourceTasks() { return cellSourceTasks.clone(); }
        @Override public long[] cellSourceEpochs() { return cellSourceEpochs.clone(); }
        @Override public String[] cellContentSignatures() {
            return cellContentSignatures == null ? null : cellContentSignatures.clone();
        }
        @Override public GeometryReflectionCellBounds[] cellGeometryBounds() {
            return cellGeometryBounds == null ? null : cellGeometryBounds.clone();
        }
        @Override public int[] cellOwnerIdentityHashes() {
            return cellOwnerIdentityHashes == null ? null : cellOwnerIdentityHashes.clone();
        }
        long[] cellSourceTasksUnsafe() { return cellSourceTasks; }
        long[] cellSourceEpochsUnsafe() { return cellSourceEpochs; }
        String[] cellContentSignaturesUnsafe() { return cellContentSignatures; }
        GeometryReflectionCellBounds[] cellGeometryBoundsUnsafe() { return cellGeometryBounds; }
        int[] cellOwnerIdentityHashesUnsafe() { return cellOwnerIdentityHashes; }
        String cellContentSignatureAt(int cell) {
            return cellContentSignatures == null ? null : cellContentSignatures[cell];
        }
        GeometryReflectionCellBounds cellGeometryBoundsAt(int cell) {
            return cellGeometryBounds == null ? null : cellGeometryBounds[cell];
        }
        int cellOwnerIdentityHashAt(int cell) {
            return cellOwnerIdentityHashes == null ? 0 : cellOwnerIdentityHashes[cell];
        }
        public Snapshot(long generation, Object world, long atlas, float[] packed, long queuedNanos, BitSet knownAir,
                int sourceTriangles, int outputTriangles, int coarsenedQuads, int mergedQuads,
                int knownCellCount, String knownMaskSha256, String sourceGeometrySha256,
                GeometryReflectionFarVoxelProxy.Stats farVoxelProxyStats, long[] cellSourceTasks,
                long[] cellSourceEpochs, boolean overlapRebase, int rebaseOverlapCells,
                int rebaseMaskedOverlapCells, int rebasedFromX, int rebasedFromY, int rebasedFromZ,
                GeometryReflectionPacketView packetView) {
            this(generation, world, atlas, packed, queuedNanos, knownAir, sourceTriangles, outputTriangles,
                    coarsenedQuads, mergedQuads, knownCellCount, knownMaskSha256, sourceGeometrySha256,
                    farVoxelProxyStats, cellSourceTasks, cellSourceEpochs, overlapRebase, rebaseOverlapCells,
                    rebaseMaskedOverlapCells, rebasedFromX, rebasedFromY, rebasedFromZ, packetView, null, null, null);
        }
        public Snapshot(long generation, Object world, long atlas, float[] packed, long queuedNanos, BitSet knownAir,
                int sourceTriangles, int outputTriangles, int coarsenedQuads, int mergedQuads,
                int knownCellCount, String knownMaskSha256, String sourceGeometrySha256,
                GeometryReflectionFarVoxelProxy.Stats farVoxelProxyStats, long[] cellSourceTasks,
                long[] cellSourceEpochs, boolean overlapRebase, int rebaseOverlapCells,
                int rebaseMaskedOverlapCells, int rebasedFromX, int rebasedFromY, int rebasedFromZ,
                GeometryReflectionPacketView packetView, String[] cellContentSignatures) {
            this(generation, world, atlas, packed, queuedNanos, knownAir, sourceTriangles, outputTriangles,
                    coarsenedQuads, mergedQuads, knownCellCount, knownMaskSha256, sourceGeometrySha256,
                    farVoxelProxyStats, cellSourceTasks, cellSourceEpochs, overlapRebase, rebaseOverlapCells,
                    rebaseMaskedOverlapCells, rebasedFromX, rebasedFromY, rebasedFromZ, packetView,
                    cellContentSignatures, null, null);
        }
        public Snapshot(long generation, Object world, long atlas, float[] packed, long queuedNanos, BitSet knownAir,
                int sourceTriangles, int outputTriangles, int coarsenedQuads, int mergedQuads,
                int knownCellCount, String knownMaskSha256, String sourceGeometrySha256,
                GeometryReflectionFarVoxelProxy.Stats farVoxelProxyStats, long[] cellSourceTasks,
                long[] cellSourceEpochs, boolean overlapRebase, int rebaseOverlapCells,
                int rebaseMaskedOverlapCells, int rebasedFromX, int rebasedFromY, int rebasedFromZ) {
            this(generation, world, atlas, packed, queuedNanos, knownAir, sourceTriangles, outputTriangles,
                    coarsenedQuads, mergedQuads, knownCellCount, knownMaskSha256, sourceGeometrySha256,
                    farVoxelProxyStats, cellSourceTasks, cellSourceEpochs, overlapRebase, rebaseOverlapCells,
                    rebaseMaskedOverlapCells, rebasedFromX, rebasedFromY, rebasedFromZ, null, null, null, null);
        }
        public Snapshot(long generation, Object world, long atlas, float[] packed, long queuedNanos) {
            this(generation, world, atlas, packed, queuedNanos, new BitSet(), 0, 0, 0, 0, 0, "", "",
                    GeometryReflectionFarVoxelProxy.Stats.zero(), null, null, false, 0, 0, 0, 0, 0);
        }
    }
    /** Reused render-thread holder for an exact scene-side bind predicate snapshot. */
    public static final class PresentationValidity {
        private boolean valid, certified, sourceAuthorityCurrent, staleVisualAllowed;
        private String reason = "", transitionReason = "";
        private HardInvalidationReason hardInvalidationReason = HardInvalidationReason.NONE;
        private long hardInvalidationRevision = -1L;
        private long requestedGeneration, packetGeneration, presentedGeneration, hardFloor;
        private int targetOriginX, targetOriginY, targetOriginZ, presentedOriginX, presentedOriginY, presentedOriginZ;
        private long acknowledgedAgeNanos, staleAgeNanos, transitionRevision;
        public boolean valid() { return valid; }
        public String reason() { return reason; }
        public long requestedGeneration() { return requestedGeneration; }
        public long packetGeneration() { return packetGeneration; }
        public long presentedGeneration() { return presentedGeneration; }
        public long hardFloor() { return hardFloor; }
        public int targetOriginX() { return targetOriginX; }
        public int targetOriginY() { return targetOriginY; }
        public int targetOriginZ() { return targetOriginZ; }
        public int presentedOriginX() { return presentedOriginX; }
        public int presentedOriginY() { return presentedOriginY; }
        public int presentedOriginZ() { return presentedOriginZ; }
        public long acknowledgedAgeNanos() { return acknowledgedAgeNanos; }
        public long staleAgeNanos() { return staleAgeNanos; }
        public boolean certified() { return certified; }
        public boolean sourceAuthorityCurrent() { return sourceAuthorityCurrent; }
        public boolean staleVisualAllowed() { return staleVisualAllowed; }
        public long transitionRevision() { return transitionRevision; }
        public String transitionReason() { return transitionReason; }
        public HardInvalidationReason hardInvalidationReason() { return hardInvalidationReason; }
        public long hardInvalidationRevision() { return hardInvalidationRevision; }
        private void set(boolean valid, String reason, long requestedGeneration, long packetGeneration,
                long presentedGeneration, long hardFloor, int targetOriginX, int targetOriginY, int targetOriginZ,
                int presentedOriginX, int presentedOriginY, int presentedOriginZ,
                long acknowledgedAgeNanos, long staleAgeNanos, boolean certified,
                boolean sourceAuthorityCurrent, boolean staleVisualAllowed,
                long transitionRevision, String transitionReason,
                HardInvalidationReason hardInvalidationReason, long hardInvalidationRevision) {
            this.valid = valid; this.reason = reason; this.requestedGeneration = requestedGeneration;
            this.packetGeneration = packetGeneration; this.presentedGeneration = presentedGeneration;
            this.hardFloor = hardFloor; this.targetOriginX = targetOriginX; this.targetOriginY = targetOriginY;
            this.targetOriginZ = targetOriginZ; this.presentedOriginX = presentedOriginX;
            this.presentedOriginY = presentedOriginY; this.presentedOriginZ = presentedOriginZ;
            this.acknowledgedAgeNanos = acknowledgedAgeNanos; this.staleAgeNanos = staleAgeNanos;
            this.certified = certified; this.sourceAuthorityCurrent = sourceAuthorityCurrent;
            this.staleVisualAllowed = staleVisualAllowed; this.transitionRevision = transitionRevision;
            this.transitionReason = transitionReason; this.hardInvalidationReason = hardInvalidationReason;
            this.hardInvalidationRevision = hardInvalidationRevision;
        }
    }
    public static final ThreadLocal<Stamp> BUILD_STAMP = new ThreadLocal<>();
    public static final ThreadLocal<GeometryReflectionTerrainPagePublisher.Ticket> PAGE_BUILD_TICKET = new ThreadLocal<>();
    public static final ThreadLocal<GeometryReflectionTerrainPagePublisher.BoundsTicket> PAGE_BOUNDS_TICKET =
            new ThreadLocal<>();
    /** Set only around the exact constructor issued by a named, actual null task. */
    public static final ThreadLocal<Stamp> EMPTY_AIR_STAMP = new ThreadLocal<>();
    /** Set only around our explicit one-shot null-task lifecycle output constructor. */
    public static final ThreadLocal<Stamp> SYNTHETIC_EMPTY_STAMP = new ThreadLocal<>();
    public static final class SyntheticEmptyOutputScope implements AutoCloseable {
        private final Stamp previous;
        private final Stamp stamp;
        private final Thread thread = Thread.currentThread();
        private boolean closed;
        private SyntheticEmptyOutputScope(Stamp stamp) {
            this.previous = SYNTHETIC_EMPTY_STAMP.get(); this.stamp = stamp;
            SYNTHETIC_EMPTY_STAMP.set(stamp);
        }
        public Stamp stamp() { return stamp; }
        @Override public void close() {
            if (closed || thread != Thread.currentThread() || SYNTHETIC_EMPTY_STAMP.get() != stamp)
                throw new IllegalStateException("synthetic reflection output scope mismatch");
            if (previous == null) SYNTHETIC_EMPTY_STAMP.remove(); else SYNTHETIC_EMPTY_STAMP.set(previous);
            closed = true;
        }
    }
    private final GeometryReflectionAirSources airSources = new GeometryReflectionAirSources(128);
    // Only named Geometry preload/GI placement-recapture sites establish this scope.
    // Other Sodium admission/EMPTY and unknown direct scheduling remain barriers.
    private Preparation preparation;
    private record QueuedPreparation(Object world, long atlas, long presentation, Object owner,
            Object sourceIdentity, long sourceEpoch, long hardFloor, Thread thread) {}
    // Receipts exist only for exact known cells of one presented field.
    // They survive CPU eviction and a freshly verified known-to-known ACK, never a source/owner epoch change.
    private final Map<Long, QueuedPreparation> queuedPreparations = new HashMap<>();
    public final class Preparation implements AutoCloseable {
        private final Object identity;
        private final long atlasVersion, key;
        private final Thread owner = Thread.currentThread();
        private boolean revoked, closed;
        private final boolean airObservation;
        private final Object managerIdentity;
        private Object expectedSectionOwner, expectedSourceIdentity;
        private GeometryReflectionAirSources.Authority airSource;
        private boolean airDispatchActive, airDispatchUsed, airTaskClaimed;
        private Preparation(Object identity, long key, Object managerIdentity) {
            this(identity, key, false, managerIdentity);
        }
        private Preparation(Object identity, long key, boolean airObservation, Object managerIdentity) {
            this.identity = identity; this.key = key; this.atlasVersion = atlas;
            this.airObservation = airObservation; this.managerIdentity = managerIdentity;
        }
        public boolean dispatchLoadedAir(Object section, Runnable dispatch) {
            synchronized (GeometryReflectionScene.this) {
                if (!airObservation || airDispatchUsed || !basePreparation(identity, key)) return false;
                if (knownPresented(identity, key) && !knownAirPresented(identity, key)
                        && !sourceEpochChangedSincePresented(identity, key)) return false;
                airSource = observeLoadedAir(identity, key, managerIdentity, section);
                if (airSource == null || !basePreparation(identity, key)) return false;
                airDispatchUsed = true; airDispatchActive = true;
                try { dispatch.run(); } finally { airDispatchActive = false; }
                if (!basePreparation(identity, key) || !airSourceCurrent(airSource, section)) return false;
                if (airTaskClaimed) return true;
                boolean queued = airSources.queue(airSource);
                return queued;
            }
        }
        /** The named GI placement-only request was queued; actual task creation occurs later. */
        public void queued(Object sectionOwner, Object sourceIdentity) {
            synchronized (GeometryReflectionScene.this) {
                if (sectionOwner != null && sourceIdentity != null
                        && (expectedSectionOwner == null || (expectedSectionOwner == sectionOwner
                        && java.util.Objects.equals(expectedSourceIdentity, sourceIdentity)))
                        && readOnlyPreparation(identity, key) && knownPresented(identity, key))
                    queuedPreparations.put(key, new QueuedPreparation(identity, atlas, presentedGeneration,
                            sectionOwner, sourceIdentity, sourceEpochs.getOrDefault(key, 0L), hardFloor, owner));
            }
        }
        @Override public void close() {
            synchronized (GeometryReflectionScene.this) {
                if (closed || preparation != this || owner != Thread.currentThread()) throw new IllegalStateException("reflection preparation scope mismatch");
                closed = true; preparation = null;
            }
        }
    }
    public synchronized Preparation prepareReadOnly(Object identity, long key) {
        return prepareReadOnly(identity, key, null);
    }
    public synchronized Preparation prepareReadOnly(Object identity, long key, Object managerIdentity) {
        if (preparation != null) throw new IllegalStateException("nested reflection preparation");
        Preparation scope = new Preparation(identity, key, managerIdentity);
        if (!GeometryReflectionRuntime.sourceActive() || identity != world
                || (!contains(key) && !knownPresented(identity, key))) scope.revoked = true;
        preparation = scope; return scope;
    }
    /**
     * Exact recapture admission for a named producer that already proved the live section/source.
     * Requires the same currently presented owner-bound geometry and an unchanged source epoch;
     * dirty notifications revoke the scope before its scheduling call can bypass the barrier.
     */
    public synchronized Preparation prepareReadOnly(Object identity, long key,
            Object managerIdentity, Object sectionOwner, Object sourceIdentity) {
        if (preparation != null) throw new IllegalStateException("nested reflection preparation");
        Preparation scope = new Preparation(identity, key, managerIdentity);
        if (!GeometryReflectionRuntime.sourceActive() || identity != world || managerIdentity == null
                || sectionOwner == null || sourceIdentity == null || !knownPresented(identity, key)
                || sourceEpochChangedSincePresented(identity, key)
                || !acceptedSourceCurrent(identity, key, sectionOwner)) {
            scope.revoked = true;
        } else {
            scope.expectedSectionOwner = sectionOwner;
            scope.expectedSourceIdentity = sourceIdentity;
        }
        preparation = scope;
        return scope;
    }
    public synchronized Preparation prepareLoadedAir(Object identity, long key) {
        return prepareLoadedAir(identity, key, null);
    }
    public synchronized Preparation prepareLoadedAir(Object identity, long key, Object managerIdentity) {
        if (preparation != null) throw new IllegalStateException("nested reflection preparation");
        Preparation scope = new Preparation(identity, key, true, managerIdentity);
        if (!GeometryReflectionRuntime.sourceActive() || identity != world
                || (!contains(key) && !knownPresented(identity, key))) scope.revoked = true;
        preparation = scope; return scope;
    }
    private boolean basePreparation(Object identity, long key) {
        Preparation scope = preparation;
        return scope != null && !scope.closed && !scope.revoked && scope.identity == identity
                && scope.owner == Thread.currentThread() && identity == world && scope.atlasVersion == atlas && scope.key == key;
    }
    private boolean basePreparation(Object identity, long key, Object managerIdentity) {
        return basePreparation(identity, key) && preparation.managerIdentity == managerIdentity;
    }
    private boolean readOnlyPreparation(Object identity, long key) {
        Preparation scope = preparation;
        // AIR authorizes only its exact dispatch and later consumed null-task receipt,
        // never a generic task/knownEmpty operation borrowing the observation scope.
        return basePreparation(identity, key) && !scope.airObservation;
    }
    private boolean readOnlyPreparation(Object identity, long key, Object managerIdentity) {
        return basePreparation(identity, key, managerIdentity) && !preparation.airObservation;
    }
    private void revokePreparation(Object identity, long key) {
        QueuedPreparation queued = queuedPreparations.get(key);
        if (queued != null && queued.world() == identity) queuedPreparations.remove(key);
        Preparation scope = preparation;
        if (scope != null && scope.identity == identity && scope.key == key) scope.revoked = true;
    }
    private boolean cancelledPreparation(Object identity, long key) {
        return preparation != null && preparation.owner == Thread.currentThread()
                && preparation.identity == identity && preparation.key == key && !readOnlyPreparation(identity, key);
    }
    private static final GeometryReflectionScene INSTANCE = new GeometryReflectionScene();
    private final GeometryReflectionTerrainPagePublisher terrainPages = new GeometryReflectionTerrainPagePublisher();
    private volatile GeometryReflectionTerrainPagePublisher.Frame terrainPageFrame;
    // Package-local access lets the CPU lifecycle oracle pause this existing queue deterministically.
    final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "Metallum geometry reflection BVH"); thread.setDaemon(true); return thread;
    });
    private final Long2ObjectOpenHashMap<Candidate> sections = new Long2ObjectOpenHashMap<>();
    /** Compact content proof survives candidate eviction while the last ACK still covers a cell. */
    private final Long2ObjectOpenHashMap<AcceptedSource> acceptedSources = new Long2ObjectOpenHashMap<>();
    private final Map<Long, Long> latest = new HashMap<>();
    private final Map<Long, Long> pendingSince = new HashMap<>();
    // Expected replacements are distinct from jobs actually admitted to the bounded preload queue.
    private final Map<Long, Long> dirtySince = new HashMap<>();
    private final Map<Long, Long> unavailableSince = new HashMap<>();
    private long terrainAttributesGeneration;
    // Renderer-equivalent chest sources are classified separately from accepted Sodium meshes.
    // containsKey + null means explicitly UNKNOWN, never empty terrain or a guessed chest box.
    private final Long2ObjectOpenHashMap<float[][]> chestSections = new Long2ObjectOpenHashMap<>();
    private boolean chestSourcesEnabled, chestAtlasAvailable=true;
    private GeometryReflectionModelCapture.Snapshot modelSourceSnapshot =
            new GeometryReflectionModelCapture.Snapshot(0, null, List.of(), 0, 0, 0, 0);
    private boolean directModelTextureMode;
    // Metadata belongs to immutable geometry backing, and follows derived packet views.
    private record ModelStamp(long revision, long ownershipEpoch, long localPlayerEpoch) {}
    private final java.util.WeakHashMap<Object, ModelStamp> modelBackingStamps = new java.util.WeakHashMap<>();
    private long modelOwnershipEpoch;
    private long localPlayerEpoch;
    // Prepared once. The render-thread census walks nearest section offsets and stops at
    // the existing pending budget, without a full-field sort or a per-frame scratch allocation.
    private static final int[][] FULL_PRELOAD_OFFSETS = createFullPreloadOffsets();
    // Keep only the bounded source frame being built, the ready frame and the ACK frame.
    // Camera recentering is preparation metadata, not a revocation of their source proof.
    private Object sourceBuildWorld;
    private long sourceBuildAtlas;
    private int sourceBuildX, sourceBuildY, sourceBuildZ;
    private double cameraX, cameraY, cameraZ;
    private double cameraMotionX, cameraMotionZ;
    private int preloadLeadX, preloadLeadZ;

    static final long SOURCE_TIMEOUT_NANOS = 2_000_000_000L;
    /** Bound full-field packet replacement copies while a changing scene is streaming. */
    static final long MIN_TRANSITION_PUBLISH_INTERVAL_NANOS = 100_000_000L;
    LongSupplier nanoTime = System::nanoTime; // Package-local deterministic clock for lifecycle tests.
    private int retainedTriangles;
    private Object world;
    private long atlas = 1, task, generation = 1;
    private int originX, originY, originZ;
    private boolean originValid, building;
    private boolean rebaseRequested, rebaseInFlight;
    // Deterministic lifecycle seam for CPU tests of source changes during a running rebase.
    // Null in production; invoked only on the single background overlap worker.
    volatile Runnable beforeOverlapRebaseTransformForTests;
    volatile Runnable afterOverlapRebaseTransformForTests;
    volatile Runnable beforeSourceBuildCompletionForTests;
    private long attemptedGeneration = -1;
    private Snapshot ready;
    // The CPU source packet is retained only for the last GPU-ACKed immutable packet.
    // A derived packet never becomes a rebase base until its own ACK succeeds.
    private Snapshot presentedSnapshot;
    // Raw GPU backing census outlives logical mask changes; guards never lose old source provenance.
    private Snapshot presentedBackingSnapshot, readyBackingSnapshot;
    private Snapshot exactRecertificationReady;
    private final Long2ObjectOpenHashMap<BackingRecapture> backingRecaptures = new Long2ObjectOpenHashMap<>();
    private final java.util.LinkedHashSet<Long> regionalGuards = new java.util.LinkedHashSet<>();
    private final java.util.HashSet<Long> regionalUnsupported = new java.util.HashSet<>();
    /** Unbounded noncompact source keys that lie beyond the fixed compact guard rim. */
    private final java.util.HashSet<Long> regionalUnsupportedOutsideRim = new java.util.HashSet<>();
    private long regionalRevision;
    private GeometryReflectionRegionalProtection regionalPlan;
    private long regionalAcknowledgedRevision = -1L;
    /** Read-only, fixed-field coverage count for the renderer's coalesced guard receipt. */
    public synchronized int regionalPresentedKnownCount() { return presentedKnown.cardinality(); }

    private Object presentedWorld;
    private long presentedGeneration = -1, presentedAtlas;
    private final Long2LongOpenHashMap sourceEpochs = new Long2LongOpenHashMap();
    private final Map<Long, SourceMutationCause> sourceMutationCauses = new HashMap<>();
    private final java.util.Set<String> taskOnlyDiagnosticCallsites = new java.util.LinkedHashSet<>();
    private boolean taskOnlyDiagnosticLimitLogged;
    private String terrainSchedulerClass;
    private long sourceEpochClock;
    private long transitionRevision;
    private String transitionReason = "initial";
    private HardInvalidationReason hardInvalidationReason = HardInvalidationReason.NONE;
    private long hardInvalidationRevision = -1L;
    private record RebasePlan(Snapshot base, long generation, Object world, long atlas,
            int targetX, int targetY, int targetZ, boolean[] known, BitSet knownAir,
            long[] cellTasks, long[] cellEpochs,
            int overlapCells, int mappedKnownCells, long queuedNanos) {}
    // Records source-local stale presentation age for diagnostics. The old packet remains bounded
    // by the single immutable ACK packet and GPU-slot lifetime, not by elapsed time.
    private long presentationStaleSince = -1L;
    private long lastPresentationAckNanos = -1L;
    // Keep partial publication enabled after the first safe handoff until the current
    // field settles, so arriving cells do not wait for unrelated far-field census.
    private boolean partialTransitionActive;
    // CPU identity proof for the immutable GPU header; no packed-array retention or new ABI.
    private int presentedOriginX, presentedOriginY, presentedOriginZ;
    private BitSet presentedKnown = new BitSet(GeometryReflectionRangeConfig.COVERAGE_CELLS);
    private BitSet presentedAir = new BitSet(GeometryReflectionRangeConfig.COVERAGE_CELLS);
    private boolean presentationCertified;
    /** True only while the exact ACKed packet still matches all source epochs it certifies. */
    private boolean presentedSourceAuthorityCurrent;
    private long hardFloor = generation;
    // Optional, bounded census that compares ACKed world cells and content signatures.
    // It is off in normal play and does not change source admission or coverage masks.
    private static final boolean CELL_CONTINUITY_CENSUS_DIAGNOSTIC =
            Boolean.getBoolean("metallum.geometry_reflection_cell_census");
    private static final long CELL_CENSUS_MIN_INTERVAL_NANOS = 250_000_000L;
    private static final int CELL_CENSUS_MAX_ROWS = 64;
    private static final boolean TASK_ONLY_CALLSITE_DIAGNOSTIC =
            Boolean.getBoolean("metallum.geometry_reflection_task_callsite_debug");
    private static final int TASK_ONLY_CALLSITE_DIAGNOSTIC_MAX = 32;
    private long lastCellCensusReceiptNanos = -1L;
    private long suppressedCellCensusReceipts;
    private static final boolean SOURCE_PROGRESS_DIAGNOSTIC = "1".equals(System.getenv("METALLUM_GEOMETRY_DIAGNOSTIC"))
            && ("receipts".equals(System.getProperty("metallum.geometry_reflection_debug", "off"))
                    || "status-reasons".equals(System.getProperty("metallum.geometry_reflection_debug", "off")));
    private long sourceBuildCompletions, sourceBuildAccepted, sourceBuildGenerationDiscards;
    private long lastSourceProgressReceipt = -1L;
    private String status = "UNKNOWN";
    private GeometryReflectionScene() {}
    public static GeometryReflectionScene global() { return INSTANCE; }

    public synchronized void camera(Object identity, double x, double y, double z) {
        camera(identity, x, y, z, 0);
    }

    public synchronized void camera(Object identity, double x, double y, double z, int terrainViewDistance) {
        if (!GeometryReflectionRuntime.sourceActive()) return;
        if (world != identity) { world = identity; clearSections(); latest.clear(); pendingSince.clear(); dirtySince.clear(); unavailableSince.clear(); originValid = false; hardInvalidate(HardInvalidationReason.CAMERA_WORLD_IDENTITY); }
        if (GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.FULL)
            updatePreloadLead(x, z);
        cameraX = x; cameraY = y; cameraZ = z;
        if (GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.SIMPLIFIED
                && presentationCertified && outsideSimplifiedNearGuard(x, y, z)) {
            // The old packet's fade anchor can no longer guarantee sharp appearance within32
            // blocks of the moving camera. Revoke it until a packet for the new anchor is ACKed.
            hardInvalidate(HardInvalidationReason.SIMPLIFIED_NEAR_GUARD);
        }
        int ox = ((int)Math.floor(x) >> 4) - GeometryReflectionRangeConfig.HALF_XZ_SECTIONS;
        int oy = originYForCamera(y);
        int oz = ((int)Math.floor(z) >> 4) - GeometryReflectionRangeConfig.HALF_XZ_SECTIONS;
        if (GeometryReflectionRuntime.pagedSourcesEnabled()) {
            originX = ox; originY = oy; originZ = oz; originValid = true;
            terrainPages.center(identity, atlas, ox, oy, oz, preloadLeadX, preloadLeadZ, terrainViewDistance);
            return;
        }
        if (!originValid || ox != originX || oy != originY || oz != originZ) {
            if (originValid) {
                retainPresentationForCameraTransition();
                // While an edited source is held, keep the last complete ACK intact. A
                // derivative rebase would mask the changed cell before its replacement is ready.
                rebaseRequested = GeometryReflectionRuntime.profileMode()!=GeometryReflectionRuntime.ProfileMode.FULL
                        && presentationStaleSince < 0L && presentedSnapshot != null && presentationCertified;
                noteTransition("camera-origin");
            }
            originX = ox; originY = oy; originZ = oz; originValid = true;
            for (long key : new ArrayList<>(sections.keySet()))
                if (!retainedSourceCell(key)) release(sections.remove(key));
            latest.keySet().removeIf(key -> !contains(key));
            pendingSince.keySet().removeIf(key -> !contains(key));
            dirtySince.keySet().removeIf(key -> !contains(key));
            unavailableSince.keySet().removeIf(key -> !contains(key));
            chestSections.keySet().removeIf((java.util.function.LongPredicate) key -> !retainedSourceCell(key));
            pruneSourceEpochs();
            dirty();
        }
        validateMode(); schedule();
    }

    private void updatePreloadLead(double x, double z) {
        double dx = x - cameraX, dz = z - cameraZ;
        if (!originValid || dx * dx + dz * dz >= 16.0) {
            // A camera cut should prepare around the new view, not along the jump.
            cameraMotionX = 0.0;
            cameraMotionZ = 0.0;
        } else {
            cameraMotionX = cameraMotionX * 0.75 + dx * 0.25;
            cameraMotionZ = cameraMotionZ * 0.75 + dz * 0.25;
        }
        double speed = Math.hypot(cameraMotionX, cameraMotionZ);
        preloadLeadX = (int) Math.floor(x + (speed >= 0.04 ? 16.0 * cameraMotionX / speed : 0.0)) >> 4;
        preloadLeadZ = (int) Math.floor(z + (speed >= 0.04 ? 16.0 * cameraMotionZ / speed : 0.0)) >> 4;
    }
    private int originYForCamera(double y) {
        int snapped = ((int)Math.floor(y) >> 4) - GeometryReflectionRangeConfig.HALF_Y_SECTIONS;
        if (GeometryReflectionRuntime.profileMode() != GeometryReflectionRuntime.ProfileMode.FULL || !originValid)
            return snapped;
        int currentCameraSection = originY + GeometryReflectionRangeConfig.HALF_Y_SECTIONS;
        double nextUpperBoundary = (currentCameraSection + 1) * 16.0 + 1.5;
        double nextLowerBoundary = currentCameraSection * 16.0 - 1.5;
        return y >= nextUpperBoundary || y < nextLowerBoundary ? snapped : originY;
    }
    /** Chest census must classify the same vertical band selected by the scene. */
    synchronized int originYForChestSources(double cameraY) {
        return originValid ? originY : ((int)Math.floor(cameraY) >> 4) - GeometryReflectionRangeConfig.HALF_Y_SECTIONS;
    }
    private boolean outsideSimplifiedNearGuard(double x, double y, double z) {
        double anchorX = presentedOriginX * 16.0 + GeometryReflectionRangeConfig.ANCHOR_X;
        double anchorY = presentedOriginY * 16.0 + GeometryReflectionRangeConfig.ANCHOR_Y;
        double anchorZ = presentedOriginZ * 16.0 + GeometryReflectionRangeConfig.ANCHOR_Z;
        double dx = x - anchorX, dy = y - anchorY, dz = z - anchorZ;
        return dx * dx + dy * dy + dz * dz
                > GeometryReflectionRangeConfig.MAX_RETAINED_SIMPLIFIED_CAMERA_DRIFT
                        * GeometryReflectionRangeConfig.MAX_RETAINED_SIMPLIFIED_CAMERA_DRIFT;
    }
    public synchronized void open(Object identity) {
        if (world != identity) { world = identity; clearSections(); latest.clear(); pendingSince.clear(); dirtySince.clear(); unavailableSince.clear(); originValid = false; hardInvalidate(HardInvalidationReason.OPEN_WORLD_IDENTITY); }
    }

    /** Pinned after the owning Sodium world frame has selected its camera and source inventory. */
    public GeometryReflectionTerrainPagePublisher.Frame terrainPageFrame() {
        return GeometryReflectionRuntime.sourceActive() ? terrainPageFrame : null;
    }

    public synchronized void latchTerrainPageFrame(Object identity,
            java.util.function.LongFunction<GeometryReflectionTerrainPagePublisher.BoundsReceipt> currentBounds) {
        if (identity == world && GeometryReflectionRuntime.pagedSourcesEnabled()) {
            terrainPages.restoreIndexedBounds(identity, currentBounds);
            terrainPageFrame = terrainPages.frame();
            terrainPages.sourceReceipt(terrainPageFrame, nanoTime.getAsLong());
        }
    }

    public synchronized GeometryReflectionTerrainPagePublisher.Ticket beginTerrainPageTask(Object identity, long key,
            Object owner, int submitTime) {
        if (!GeometryReflectionRuntime.sourceActive() || !GeometryReflectionRuntime.pagedSourcesEnabled()) return null;
        open(identity);
        return terrainPages.begin(identity, atlas, key, owner, submitTime, nanoTime.getAsLong());
    }

    public boolean terrainPageTaskCurrent(GeometryReflectionTerrainPagePublisher.Ticket ticket, Object owner, long key) {
        return terrainPages.visibleCaptureCurrent(ticket, owner, key);
    }

    public synchronized GeometryReflectionTerrainPagePublisher.BoundsTicket beginTerrainBoundsTask(Object identity,
            long key, Object owner, int submitTime) {
        return terrainPages.beginBounds(identity, atlas, key, owner, submitTime);
    }

    public boolean terrainBoundsTaskCurrent(GeometryReflectionTerrainPagePublisher.BoundsTicket ticket, Object identity,
            long key, Object owner, int submitTime) {
        return terrainPages.visibleBoundsCurrent(ticket, identity, key, owner, submitTime);
    }

    public synchronized GeometryReflectionTerrainPagePublisher.Ticket beginDetachedTerrainPageTask(Object identity,
            long key, Object owner, int submitTime) {
        if (!GeometryReflectionRuntime.sourceActive() || !GeometryReflectionRuntime.detachedTerrainEnabled()
                || world != identity) return null;
        return terrainPages.beginDetached(identity, atlas, key, owner, submitTime, nanoTime.getAsLong());
    }

    public boolean publishDetachedTerrainPageCapture(GeometryReflectionTerrainPagePublisher.Capture capture, Object owner) {
        return terrainPages.acceptDetached(capture, owner);
    }

    public boolean detachedTerrainResident(Object identity, long key, Object owner) {
        return terrainPages.detachedResident(identity, key, owner);
    }

    public void retireDetachedTerrainPage(Object identity, long key, Object owner) {
        terrainPages.revokeDetached(identity, key, owner);
    }

    public void invalidateDetachedTerrainMeshInputs(Object identity, long key) {
        if (GeometryReflectionRuntime.detachedTerrainEnabled()) terrainPages.invalidateDetachedHalo(identity, key);
    }

    public void invalidateDetachedTerrainLighting(Object identity, long key) {
        if (GeometryReflectionRuntime.detachedTerrainEnabled())
            terrainPages.invalidateDetachedHalo(identity, key, "lighting_input");
    }

    public void discardTerrainPageTask(GeometryReflectionTerrainPagePublisher.Ticket ticket) {
        terrainPages.discard(ticket);
    }

    public GeometryReflectionTerrainPagePublisher.BoundsReceipt publishTerrainPageCapture(
            GeometryReflectionTerrainPagePublisher.Capture capture, Object owner, int submitTime) {
        try {
            if (capture.ticket().submitTime() == submitTime) return terrainPages.accept(capture, owner);
            terrainPages.discard(capture.ticket());
            return null;
        }
        finally { capture.release(); }
    }

    public GeometryReflectionTerrainPagePublisher.BoundsReceipt uncapturedTerrainPage(
            Object identity, long key, Object owner, boolean empty, int submitTime,
            GeometryReflectionTerrainPagePublisher.BoundsReceipt bounds) {
        return terrainPages.uncaptured(identity, key, owner, empty, submitTime, bounds);
    }

    public List<GeometryReflectionTerrainPagePublisher.Preload> terrainPagePreloads(int budget, int maxPending) {
        return terrainPages.preload(budget, maxPending, nanoTime.getAsLong());
    }

    public List<GeometryReflectionTerrainPagePublisher.Preload> extraReadyTerrainPagePreloads(int budget, int maxPending) {
        return terrainPages.extraReadyPreloads(budget, maxPending, nanoTime.getAsLong());
    }

    public List<GeometryReflectionTerrainPagePublisher.Preload> urgentReadyTerrainPagePreload(int maxPending,
            java.util.function.LongFunction<GeometryReflectionTerrainPagePublisher.BoundsReceipt> currentBounds) {
        return terrainPages.urgentReadyPreload(maxPending, nanoTime.getAsLong(), currentBounds);
    }

    public List<GeometryReflectionTerrainPagePublisher.Preload> extraReadyTerrainPagePreloads(int budget, int maxPending,
            java.util.function.LongPredicate alreadyTried) {
        return terrainPages.extraReadyPreloads(budget, maxPending, nanoTime.getAsLong(), alreadyTried);
    }

    public List<GeometryReflectionTerrainPagePublisher.Preload> nextIndexReadyTerrainPagePreloads(int maxPending,
            java.util.function.LongFunction<GeometryReflectionTerrainPagePublisher.BoundsReceipt> currentBounds,
            java.util.function.LongPredicate alreadyTried) {
        return terrainPages.nextIndexReadyPreloads(maxPending, nanoTime.getAsLong(), currentBounds, alreadyTried);
    }

    public GeometryReflectionTerrainPagePublisher.IndexAdvance projectTerrainIndexAdvance(int x, int z) {
        return terrainPages.projectIndexAdvance(x, z);
    }

    public GeometryReflectionTerrainPagePublisher.IndexReadyLane spareIndexReadyTerrainPagePreloads(
            int deadline, int maxStarts, int maxPending,
            java.util.function.LongFunction<GeometryReflectionTerrainPagePublisher.BoundsReceipt> currentBounds,
            java.util.function.LongPredicate alreadyTried, GeometryReflectionTerrainPagePublisher.IndexAdvance projected) {
        return terrainPages.spareIndexReadyPreloads(deadline, maxStarts, maxPending, nanoTime.getAsLong(), currentBounds,
                alreadyTried, projected);
    }

    public void terrainPageUnavailable(Object identity, long key, GeometryReflectionTerrainPagePublisher.UnavailableSource reason) {
        terrainPages.unavailable(identity, key, nanoTime.getAsLong(), reason);
    }

    public void deferTerrainPageDetachedBudget(Object identity, long key) {
        terrainPages.deferDetachedBudget(identity, key);
    }

    public void terrainPageSodiumColumnReady(Object identity, int x, int z,
            java.util.function.LongFunction<Object> currentUnbuiltOwner) {
        terrainPages.sodiumColumnReady(identity, x, z, currentUnbuiltOwner);
    }

    public void discoverTerrainPageLeadingOwners(Object identity, java.util.function.LongFunction<Object> currentReadyOwner,
            java.util.function.LongFunction<Object> currentUnbuiltReadyOwner) {
        terrainPages.discoverLeadingOwners(identity, currentReadyOwner, currentUnbuiltReadyOwner);
    }

    public void retireTerrainPageLeadingOwner(Object identity, long key, Object owner) {
        terrainPages.retireLeadingOwner(identity, key, owner);
    }

    public synchronized boolean terrainPageAir(Object identity, long key,
            net.minecraft.world.level.chunk.LevelChunk loaded,
            net.minecraft.world.level.chunk.LevelChunkSection observed) {
        if (identity != world || !(identity instanceof net.minecraft.client.multiplayer.ClientLevel level)) return false;
        if (loaded == null || level.getChunkSource().getChunk(SectionPos.x(key), SectionPos.z(key),
                net.minecraft.world.level.chunk.status.ChunkStatus.FULL, false) != loaded) return false;
        int y = SectionPos.y(key);
        if (!com.metallum.client.lighting.reflection.FrozenReflectionVerticalBounds.isOutsideBuildHeight(level, y)) {
            int index = level.getSectionIndexFromSectionY(y);
            if (observed == null || index < 0 || index >= loaded.getSections().length
                    || loaded.getSections()[index] != observed || !observed.hasOnlyAir()) return false;
        }
        return terrainPages.air(identity, atlas, key);
    }

    private static final ThreadLocal<PageSignatures> PAGE_SIGNATURES = ThreadLocal.withInitial(PageSignatures::new);

    // Sodium workers own the scratch space. Keep both canonical byte streams identical,
    // but feed the digest provider in blocks instead of one call per byte of every vertex.
    private static final class PageSignatures {
        private static final int BATCH = 32;
        private static final int CONTENT = GeometryReflectionMesh.TRIANGLE_FLOATS - 1;
        private static final int[] HIT_LANES = java.util.stream.IntStream.range(0, GeometryReflectionMesh.TRIANGLE_FLOATS)
                .filter(GeometryReflectionTerrainPage::intersectionLane).toArray();
        private static final int HIT_OFFSET = BATCH * CONTENT;
        private final MessageDigest content = sha256();
        private final MessageDigest intersections = sha256();
        private final float[] words = new float[HIT_OFFSET + BATCH * HIT_LANES.length];
        private final byte[] bytes = new byte[words.length * Float.BYTES];
        private final FloatBuffer littleEndian = ByteBuffer.wrap(bytes)
                .order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();

        void capture(float[][] ordered, GeometryReflectionCellBounds.Builder bounds) {
            content.reset();
            intersections.reset();
            updateInt(content, ordered.length);
            updateInt(intersections, ordered.length);
            for (int base = 0; base < ordered.length;) {
                int count = Math.min(BATCH, ordered.length - base);
                int full = 0, hit = HIT_OFFSET;
                for (int i = 0; i < count; i++) {
                    float[] triangle = ordered[base + i];
                    bounds.include(triangle, 0, 0, 0);
                    // The BVH assigns lane 11 (triangle ID). Neither signature includes it.
                    System.arraycopy(triangle, 0, words, full, 11);
                    System.arraycopy(triangle, 12, words, full + 11, CONTENT - 11);
                    full += CONTENT;
                    for (int lane : HIT_LANES) words[hit++] = triangle[lane];
                }
                littleEndian.clear().put(words, 0, full).put(words, HIT_OFFSET, hit - HIT_OFFSET);
                content.update(bytes, 0, full * Float.BYTES);
                intersections.update(bytes, full * Float.BYTES, (hit - HIT_OFFSET) * Float.BYTES);
                base += count;
            }
        }
    }

    public static GeometryReflectionTerrainPagePublisher.Capture terrainPageCapture(
            GeometryReflectionTerrainPagePublisher.Ticket ticket, float[][] triangles, boolean valid,
            Lease lease) {
        if (!valid || !GeometryReflectionRegionalProtection.compactTriangles(triangles))
            return new GeometryReflectionTerrainPagePublisher.Capture(ticket, new float[0][], false, null, null, null, null, lease);
        float[][] ordered;
        try { ordered = GeometryReflectionTerrainPage.canonicalOrder(triangles); }
        catch (IllegalArgumentException invalidMesh) {
            return new GeometryReflectionTerrainPagePublisher.Capture(ticket, new float[0][], false, null, null, null, null, lease);
        }
        GeometryReflectionCellBounds.Builder builder = new GeometryReflectionCellBounds.Builder();
        PageSignatures signatures = PAGE_SIGNATURES.get();
        signatures.capture(ordered, builder);
        GeometryReflectionCellBounds b = builder.build();
        long key = ticket.key();
        double x = SectionPos.x(key) * 16.0, y = SectionPos.y(key) * 16.0, z = SectionPos.z(key) * 16.0;
        double padding = 0.0001;
        var bounds = b.empty() ? null : new GeometryReflectionTerrainPagePublisher.UnknownBounds(
                x + b.minX() - padding, y + b.minY() - padding, z + b.minZ() - padding,
                x + b.maxX() + padding, y + b.maxY() + padding, z + b.maxZ() + padding);
        String intersectionSignature = HexFormat.of().formatHex(signatures.intersections.digest());
        GeometryReflectionTerrainPage replacement = null;
        if (ordered.length != 0 && ticket.needsPreparedPage(intersectionSignature)) {
            // The existing Sodium capture prepares a bounded linear-time page for new geometry.
            // Its accepted output can publish the forward mesh and reflection page together.
            try {
                replacement = GeometryReflectionTerrainPage.buildFastCanonical(
                        SectionPos.x(key), SectionPos.y(key), SectionPos.z(key), ordered);
            } catch (IllegalArgumentException malformed) {
                return new GeometryReflectionTerrainPagePublisher.Capture(ticket, new float[0][], false, null, null, null, null, lease);
            }
        }
        return new GeometryReflectionTerrainPagePublisher.Capture(ticket, replacement == null ? ordered : new float[0][], true,
                HexFormat.of().formatHex(signatures.content.digest()), intersectionSignature, bounds, replacement, lease);
    }

    public synchronized void reload() { atlas++; clearSections(); latest.clear(); pendingSince.clear(); dirtySince.clear(); unavailableSince.clear(); hardInvalidate(HardInvalidationReason.ATLAS_RELOAD); }
    public synchronized Stamp begin(Object identity, long key) {
        return begin(identity, key, null, null, false);
    }
    /** Only matched actual Sodium creation may consume a queued GI recapture receipt once. */
    public synchronized Stamp begin(Object identity, long key, Object sectionOwner, Object sourceIdentity) {
        return begin(identity, key, sectionOwner, sourceIdentity, false);
    }
    /**
     * Narrow admission for a non-null task returned by Sodium's exact updateChunks scope.
     * Primary captures and rebuilds both require live owner/task binding; unscoped callers
     * continue through the ordinary hard-barrier path.
     */
    public synchronized Stamp beginOrdinarySodiumTask(Object identity, Object managerIdentity, long key,
            Object sectionOwner, Object taskIdentity, Object taskOwner, long taskContextKey,
            GeometryReflectionOrdinaryTaskScope.Scope updateChunksScope,
            boolean ownerLive, boolean ownerBound) {
        if (!GeometryReflectionRuntime.sourceActive()) return null;
        open(identity);
        long sourceEpoch = sourceEpochs.getOrDefault(key, 0L);
        boolean scopedUpdate = preparation == null && updateChunksScope != null
                && updateChunksScope.isCurrentFor(managerIdentity, identity);
        boolean scopedPreload = readOnlyPreparation(identity, key, managerIdentity);
        boolean eligible = (scopedUpdate || scopedPreload)
                && ownerLive && ownerBound
                && queuedPreparations.get(key) == null && sectionOwner != null && taskIdentity != null
                && taskOwner == sectionOwner && taskContextKey == key && identity == world;
        GeometryReflectionOrdinaryTaskReceipt receipt = eligible
                ? GeometryReflectionOrdinaryTaskReceipt.issue(identity, atlas, key, sectionOwner,
                        taskIdentity, sourceEpoch, presentedGeneration, hardFloor)
                : null;
        GeometryReflectionOrdinaryTaskReceipt.Authority authority = receipt == null ? null
                : receipt.consume(identity, atlas, key, sectionOwner, taskIdentity,
                        sourceEpochs.getOrDefault(key, 0L), presentedGeneration, hardFloor);
        if (authority == null) return begin(identity, key, sectionOwner, null, false);
        return begin(identity, key, sectionOwner, null, false, authority, managerIdentity);
    }

    private Stamp begin(Object identity, long key, Object sectionOwner, Object sourceIdentity,
            boolean verifiedAir) {
        return begin(identity, key, sectionOwner, sourceIdentity, verifiedAir, null, null, null);
    }

    private Stamp begin(Object identity, long key, Object sectionOwner, Object sourceIdentity,
            boolean verifiedAir,
            GeometryReflectionOrdinaryTaskReceipt.Authority ordinaryAuthority) {
        return begin(identity, key, sectionOwner, sourceIdentity, verifiedAir, ordinaryAuthority, null, null);
    }

    private Stamp begin(Object identity, long key, Object sectionOwner, Object sourceIdentity,
            boolean verifiedAir, GeometryReflectionOrdinaryTaskReceipt.Authority ordinaryAuthority,
            Object ordinaryManagerIdentity) {
        return begin(identity, key, sectionOwner, sourceIdentity, verifiedAir, ordinaryAuthority,
                ordinaryManagerIdentity, null);
    }

    private Stamp begin(Object identity, long key, Object sectionOwner, Object sourceIdentity,
            boolean verifiedAir, GeometryReflectionOrdinaryTaskReceipt.Authority ordinaryAuthority,
            Object ordinaryManagerIdentity, Object verifiedAirManagerIdentity) {
        if (!GeometryReflectionRuntime.sourceActive()) return null;
        open(identity);
        long sourceEpoch = sourceEpochs.getOrDefault(key, 0L);
        boolean exactAirDispatch = verifiedAir && sourceIdentity instanceof GeometryReflectionAirSources.Authority air
                && air.manager() == verifiedAirManagerIdentity && air.world() == identity && air.key() == key
                && air.owner() == sectionOwner && air.atlas() == atlas && air.sourceEpoch() == sourceEpoch
                && air.hardFloor() == hardFloor && airSourceCurrent(air, sectionOwner)
                && preparation != null && preparation.airObservation && preparation.airDispatchActive
                && preparation.managerIdentity == verifiedAirManagerIdentity && preparation.airSource == air
                && basePreparation(identity, key);
        if (verifiedAir && (!(sourceIdentity instanceof GeometryReflectionAirSources.Authority air)
                || air.manager() != verifiedAirManagerIdentity || air.world() != identity || air.key() != key
                || air.owner() != sectionOwner || air.atlas() != atlas || air.sourceEpoch() != sourceEpoch
                || air.hardFloor() != hardFloor || !airSourceCurrent(air, sectionOwner))) return null;
        boolean preparationMatchesTask = preparation == null
                || readOnlyPreparation(identity, key, ordinaryManagerIdentity);
        boolean ordinaryTaskScoped = ordinaryAuthority != null && preparationMatchesTask
                && ordinaryAuthority.matches(identity, atlas, key, sectionOwner, ordinaryAuthority.task(),
                        sourceEpoch, presentedGeneration, hardFloor);
        if (!ordinaryTaskScoped) ordinaryAuthority = null;
        // A world lookup performed in a revoked scope is no longer a source proof.
        // Do not mint a later task/known-air stamp that could overwrite that mutation.
        if (cancelledPreparation(identity, key) && !exactAirDispatch) {
            // A revoked scope was revoked by an already-recorded local source mutation;
            // do not turn that bounded transition into a global blackout. A synthetic
            // or otherwise untrusted scope has no such dirty event and stays a hard bar.
            if (!preparation.revoked) hardInvalidate(HardInvalidationReason.UNTRUSTED_CANCELLED_PREPARATION);
            return null;
        }
        QueuedPreparation queued = queuedPreparations.remove(key);
        boolean queuedReadOnly = queued != null && queued.world() == identity && queued.atlas() == atlas
                && queued.presentation() == presentedGeneration && queued.owner() == sectionOwner
                && queued.sourceEpoch() == sourceEpoch && queued.hardFloor() == hardFloor
                && queued.thread() == Thread.currentThread() && sourceIdentity != null
                && java.util.Objects.equals(queued.sourceIdentity(), sourceIdentity) && knownPresented(identity, key);
        // An unscoped admission has no source proof at all. Keep the existing hard
        // authority barrier here; bounded retention applies to identified source
        // mutations and camera transitions, not arbitrary callers.
        if (!readOnlyPreparation(identity, key) && !queuedReadOnly && !verifiedAir && !ordinaryTaskScoped) {
            if (knownPresented(identity, key)) hardInvalidate(HardInvalidationReason.UNSCOPED_KNOWN_SOURCE_BEGIN);
        }
        if (!contains(key)) {
            // A queued read-only Sodium task may outlive CPU preparation eviction.
            // Carry proof to its accepted output without enrolling an outside cell/job.
            return queuedReadOnly || (verifiedAir && knownPresented(identity, key)) ? new Stamp(identity, atlas, key, ++task, sectionOwner, sourceIdentity,
                    queuedReadOnly ? queued.presentation() : presentedGeneration, null, sourceEpoch)
                    : ordinaryTaskScoped ? beginOutsideRangeOrdinaryTask(identity, key, sectionOwner, ordinaryAuthority)
                    : null;
        }
        long id = ++task;
        boolean readOnlyTaskLifecycle = ordinaryTaskScoped || queuedReadOnly || verifiedAir;
        if (readOnlyTaskLifecycle) {
            unavailableSince.remove(key);
            latest.put(key, id);
            pendingSince.put(key, nanoTime.getAsLong());
            // These typed task/observation paths capture current source content; admission
            // itself is not evidence that the accepted world geometry changed.
        } else if (contains(key)) {
            if (knownPresented(identity, key)) {
                retainPresentationForTransition("task-only-epoch-drift", key);
                noteTransition("source-task-replacement");
            }
            recordSourceMutation(identity, key, SourceMutationCause.TASK_ONLY_EPOCH_DRIFT);
            unavailableSince.remove(key); latest.put(key, id); pendingSince.put(key, nanoTime.getAsLong());
            dirtySince.putIfAbsent(key, nanoTime.getAsLong()); release(sections.remove(key)); dirty();
        }
        Object capturedSource = ordinaryTaskScoped
                ? ordinaryAuthority.boundTaskAuthority(sourceEpochs.getOrDefault(key, 0L), hardFloor, id)
                : queuedReadOnly || verifiedAir ? sourceIdentity : null;
        Object capturedOwner = ordinaryTaskScoped || queuedReadOnly || verifiedAir ? sectionOwner : null;
        long proof = ordinaryTaskScoped ? presentedGeneration : queuedReadOnly ? queued.presentation()
                : verifiedAir && knownPresented(identity, key) ? presentedGeneration : -1;
        return new Stamp(identity, atlas, key, id, capturedOwner, capturedSource, proof, null,
                sourceEpochs.getOrDefault(key, 0L));
    }

    private Stamp beginOutsideRangeOrdinaryTask(Object identity, long key, Object sectionOwner,
            GeometryReflectionOrdinaryTaskReceipt.Authority authority) {
        long id = ++task;
        return new Stamp(identity, atlas, key, id, sectionOwner,
                authority.boundTaskAuthority(sourceEpochs.getOrDefault(key, 0L), hardFloor, id), presentedGeneration,
                null, sourceEpochs.getOrDefault(key, 0L));
    }

    /** Called by the task mixin setter before it retains the stamp on that exact task. */
    public synchronized Stamp bindOrdinaryTaskStamp(Stamp stamp, Object taskIdentity,
            Object taskOwner, long taskContextKey) {
        if (stamp == null || !(stamp.sourceIdentity() instanceof GeometryReflectionOrdinaryTaskReceipt.BoundTaskAuthority authority))
            return stamp;
        long sourceEpoch = sourceEpochs.getOrDefault(stamp.key(), 0L);
        if (authority.world() != stamp.world() || authority.atlas() != stamp.atlas()
                || authority.key() != stamp.key() || authority.owner() != stamp.sectionOwner()
                || authority.task() != taskIdentity || authority.sourceEpoch() != sourceEpoch
                || authority.hardFloor() != hardFloor || authority.sceneTask() != stamp.task()
                || taskOwner != stamp.sectionOwner() || taskContextKey != stamp.key()
                || stamp.world() != world || stamp.atlas() != atlas
                || (contains(stamp.key()) && latest.getOrDefault(stamp.key(), -1L) != stamp.task())) {
            hardInvalidate(HardInvalidationReason.UNSCOPED_KNOWN_SOURCE_BEGIN);
            return null;
        }
        return stamp.withSourceIdentity(authority.outputAuthority());
    }

    /** Exact task-key/owner and live epoch check on the worker immediately before capture. */
    public synchronized boolean ordinaryTaskStampCurrent(Stamp stamp, Object taskOwner, long taskContextKey) {
        if (stamp == null || !(stamp.sourceIdentity() instanceof GeometryReflectionOrdinaryTaskReceipt.OutputAuthority authority))
            return stamp != null;
        return ordinaryTaskAuthorityCurrent(stamp, authority, taskOwner, taskContextKey);
    }

    /** Upload admission accepts only the detached authority created from that task's thread-local stamp. */
    public synchronized boolean ordinaryTaskOutputCurrent(Stamp stamp, Object outputOwner) {
        if (stamp == null || !(stamp.sourceIdentity() instanceof GeometryReflectionOrdinaryTaskReceipt.OutputAuthority authority))
            return false;
        return ordinaryTaskAuthorityCurrent(stamp, authority, outputOwner, stamp.key());
    }

    public synchronized boolean hasOrdinaryTaskOutputAuthority(Stamp stamp) {
        return stamp != null
                && stamp.sourceIdentity() instanceof GeometryReflectionOrdinaryTaskReceipt.OutputAuthority;
    }

    private boolean ordinaryTaskAuthorityCurrent(Stamp stamp,
            GeometryReflectionOrdinaryTaskReceipt.OutputAuthority authority, Object taskOwner, long taskContextKey) {
        return stamp.world() == world && stamp.atlas() == atlas && stamp.key() == taskContextKey
                && stamp.sectionOwner() == taskOwner && authority.world() == stamp.world()
                && authority.atlas() == stamp.atlas() && authority.key() == stamp.key()
                && authority.owner() == taskOwner && authority.sourceEpoch() == sourceEpochs.getOrDefault(stamp.key(), 0L)
                && authority.hardFloor() == hardFloor
                && authority.sceneTask() == stamp.task()
                && (!contains(stamp.key()) || latest.getOrDefault(stamp.key(), -1L) == stamp.task());
    }
    /**
     * Actual null result from the exact named Sodium task may carry AIR only after a
     * fresh, non-loading FULL-chunk/section check. A queued observation is consumed first;
     * if no request exists, the exact manager/world/key/owner null-task call can recertify it.
     */
    public synchronized Stamp claimLoadedAirTask(Object managerIdentity, Object identity, long key,
            Object owner,
            boolean ownerLive, boolean ownerBound) {
        if (!GeometryReflectionRuntime.sourceActive() || managerIdentity == null || identity != world || owner == null
                || !ownerLive || !ownerBound || (!contains(key) && !knownPresented(identity, key))) return null;
        if (knownPresented(identity, key) && !knownAirPresented(identity, key)
                && !sourceEpochChangedSincePresented(identity, key)) return null;
        Preparation scope = preparation;
        GeometryReflectionAirSources.Authority source;
        if (scope != null) {
            if (!scope.airObservation || !scope.airDispatchActive || scope.managerIdentity != managerIdentity
                    || !basePreparation(identity, key) || scope.airSource == null) return null;
            source = scope.airSource;
        } else {
            source = airSources.claim(key, managerIdentity, owner);
            if (source == null || source.world() != identity || source.owner() != owner
                    || !airSourceCurrent(source, owner))
                source = observeLoadedAir(identity, key, managerIdentity, owner);
        }
        if (source == null || source.manager() != managerIdentity || source.world() != identity
                || source.atlas() != atlas || source.key() != key || source.owner() != owner
                || source.sourceEpoch() != sourceEpochs.getOrDefault(key, 0L) || source.hardFloor() != hardFloor
                || !airSourceCurrent(source, owner)) return null;
        Stamp stamp = begin(identity, key, owner, source, true, null, null, managerIdentity);
        if (stamp != null && scope != null) scope.airTaskClaimed = true;
        return stamp;
    }
    public synchronized void cancelLoadedAirTask(Object managerIdentity, long key, Object owner) {
        airSources.claim(key, managerIdentity, owner);
    }
    public synchronized void retireLoadedAirOwner(Object owner) { airSources.retireOwner(owner); }
    public synchronized boolean loadedAirOutputCurrent(Stamp stamp, Object owner) {
        boolean current = stamp != null && stamp.world() == world && stamp.atlas() == atlas && stamp.sectionOwner() == owner
                && stamp.sourceIdentity() instanceof GeometryReflectionAirSources.Authority air
                && air.key() == stamp.key() && air.world() == stamp.world() && air.atlas() == stamp.atlas()
                && air.sourceEpoch() == stamp.sourceEpoch()
                && air.sourceEpoch() == sourceEpochs.getOrDefault(stamp.key(), 0L)
                && air.hardFloor() == hardFloor && air.manager() != null
                && airSourceCurrent(air, owner);
        return current;
    }
    private GeometryReflectionAirSources.Authority observeLoadedAir(Object identity, long key,
            Object managerIdentity, Object owner) {
        if (identity != world || managerIdentity == null || (!contains(key) && !knownPresented(identity, key))) return null;
        long observedAtlas = atlas, observedEpoch = sourceEpochs.getOrDefault(key, 0L), observedFloor = hardFloor;
        try {
            var controller = com.metallum.client.gi.semantic.GiSemanticController.global();
            var root = controller.reflectionRootAuthority(identity);
            var observation = loadedAirObservation(identity, key, owner);
            if (!java.util.Objects.equals(root, controller.reflectionRootAuthority(identity))
                    || identity != world || atlas != observedAtlas || hardFloor != observedFloor
                    || sourceEpochs.getOrDefault(key, 0L) != observedEpoch) return null;
            airSources.prune(k -> contains(k) || knownPresented(identity, k));
            return airSources.observe(managerIdentity, identity, observedAtlas, key, owner,
                    observedEpoch, observedFloor, root, observation);
        } catch (RuntimeException unavailableAir) { return null; }
    }
    private boolean airSourceCurrent(GeometryReflectionAirSources.Authority source, Object owner) {
        if (source.world() != world) return false;
        try {
            var controller = com.metallum.client.gi.semantic.GiSemanticController.global();
            var root = controller.reflectionRootAuthority(source.world());
            var observation = loadedAirObservation(source.world(), source.key(), owner);
            return source.atlas() == atlas && source.sourceEpoch() == sourceEpochs.getOrDefault(source.key(), 0L)
                    && source.hardFloor() == hardFloor
                    && java.util.Objects.equals(root, controller.reflectionRootAuthority(source.world()))
                    && airSources.current(source, source.manager(), source.world(), atlas, source.key(), owner,
                            source.sourceEpoch(), source.hardFloor(), root, observation);
        } catch (RuntimeException unavailableAir) { return false; }
    }
    private GeometryReflectionAirSources.Observation loadedAirObservation(Object identity, long key, Object owner) {
        if (!(identity instanceof net.minecraft.client.multiplayer.ClientLevel level)
                || !(owner instanceof GeometryReflectionAccess.Section section)
                || section.metallum$geometryDisposed() || section.metallum$geometryPositionKey() != key
                || com.metallum.client.lighting.reflection.FrozenReflectionVerticalBounds.isOutsideBuildHeight(level, SectionPos.y(key))) return null;
        var chunk = level.getChunkSource().getChunk(SectionPos.x(key), SectionPos.z(key),
                net.minecraft.world.level.chunk.status.ChunkStatus.FULL, false);
        if (chunk == null) return null;
        int index = level.getSectionIndexFromSectionY(SectionPos.y(key));
        if (index < 0 || index >= chunk.getSections().length) return null;
        var physicalSection = chunk.getSections()[index];
        return new GeometryReflectionAirSources.Observation(chunk, physicalSection, true, true, physicalSection.hasOnlyAir());
    }
    public synchronized Stamp emptyStamp(Object identity, long key) {
        // Legacy unscoped probe retained for CPU fail-closed checks. Runtime synthetic
        // outputs use syntheticEmptyOutputScope and never call this admission path.
        queuedPreparations.remove(key);
        return begin(identity, key);
    }
    public synchronized SyntheticEmptyOutputScope syntheticEmptyOutputScope(Object identity, long key,
            Object managerIdentity, Object sectionOwner, boolean ownerLive, boolean ownerBound) {
        if (!GeometryReflectionRuntime.sourceActive() || managerIdentity == null || sectionOwner == null
                || !ownerLive || !ownerBound || !basePreparation(identity, key, managerIdentity)
                || preparation.airObservation) return null;
        long sourceEpoch = sourceEpochs.getOrDefault(key, 0L);
        SyntheticEmptyAuthority authority = new SyntheticEmptyAuthority(identity, atlas, key, managerIdentity,
                sectionOwner, sourceEpoch, hardFloor);
        Stamp stamp = new Stamp(identity, atlas, key, ++task, sectionOwner, authority,
                knownPresented(identity, key) ? presentedGeneration : -1L, null, sourceEpoch);
        return new SyntheticEmptyOutputScope(stamp);
    }
    /** Claims the output constructor once while the exact named null-task scope is active. */
    public synchronized boolean claimSyntheticEmptyOutput(Stamp stamp, Object outputOwner) {
        if (stamp == null || SYNTHETIC_EMPTY_STAMP.get() != stamp
                || !(stamp.sourceIdentity() instanceof SyntheticEmptyAuthority authority)
                || authority.outputClaimed || authority.completed || authority.owner != outputOwner
                || authority.world != stamp.world() || authority.atlas != stamp.atlas()
                || authority.key != stamp.key() || authority.sourceEpoch != stamp.sourceEpoch()
                || !basePreparation(stamp.world(), stamp.key(), authority.manager)
                || stamp.world() != world || stamp.atlas() != atlas
                || sourceEpochs.getOrDefault(stamp.key(), 0L) != authority.sourceEpoch
                || hardFloor != authority.hardFloor) return false;
        authority.outputClaimed = true;
        return true;
    }
    public synchronized boolean hasSyntheticEmptyOutputAuthority(Stamp stamp) {
        return stamp != null && stamp.sourceIdentity() instanceof SyntheticEmptyAuthority authority
                && authority.outputClaimed && !authority.completed;
    }
    /** A null task carries no geometry; this only preserves an exact current accepted source. */
    public synchronized void completeSyntheticEmptyOutput(Stamp stamp, Object outputOwner,
            Object outputWorld, long outputKey, boolean ownerLive) {
        if (stamp == null || !(stamp.sourceIdentity() instanceof SyntheticEmptyAuthority authority)
                || !authority.outputClaimed || authority.completed) return;
        authority.completed = true;
        if (!GeometryReflectionRuntime.sourceActive() || stamp.world() != world || stamp.atlas() != atlas
                || outputWorld != stamp.world() || outputKey != stamp.key() || !ownerLive
                || outputOwner != authority.owner || stamp.sectionOwner() != outputOwner
                || authority.world != stamp.world() || authority.atlas != stamp.atlas()
                || authority.key != stamp.key() || authority.manager == null
                || authority.sourceEpoch != stamp.sourceEpoch() || authority.hardFloor != hardFloor
                || sourceEpochs.getOrDefault(stamp.key(), 0L) != authority.sourceEpoch) return;
        AcceptedSource accepted = acceptedSources.get(stamp.key());
        boolean acceptedCurrent = acceptedSourceCurrent(stamp.world(), stamp.key(), outputOwner)
                && accepted != null && accepted.epoch() == authority.sourceEpoch;
        Candidate resident = sections.get(stamp.key());
        if (acceptedCurrent && (resident == null || resident.valid()
                && resident.stamp().sectionOwner() == outputOwner
                && resident.stamp().sourceEpoch() == authority.sourceEpoch)) return;
        if (knownPresented(stamp.world(), stamp.key())) {
            if (!sourceEpochChangedSincePresented(stamp.world(), stamp.key()))
                recordSourceMutation(stamp.world(), stamp.key(), SourceMutationCause.SOURCE_UNAVAILABLE);
            invalidatePresented(stamp.world(), stamp.key());
        }
        if (contains(stamp.key())) {
            release(sections.remove(stamp.key())); acceptedSources.remove(stamp.key()); latest.remove(stamp.key());
            pendingSince.remove(stamp.key()); unavailableSince.put(stamp.key(), nanoTime.getAsLong());
            dirtySince.putIfAbsent(stamp.key(), nanoTime.getAsLong()); dirty(); schedule();
        }
    }
    public synchronized boolean queuedPreparation(Object identity, long key, Object sectionOwner) {
        QueuedPreparation queued = queuedPreparations.get(key);
        return queued != null && queued.world() == identity && queued.owner() == sectionOwner
                && queued.atlas() == atlas && queued.presentation() == presentedGeneration
                && queued.sourceEpoch() == sourceEpochs.getOrDefault(key, 0L)
                && queued.hardFloor() == hardFloor;
    }
    /** Shared immediate manager-dispatch predicate; receipt does not exempt a later unknown call. */
    public synchronized boolean readOnlyDispatch(Object identity, long key) {
        if (!basePreparation(identity, key)) return false;
        if (!preparation.airObservation) return true;
        return preparation.airSource != null && preparation.airDispatchActive && isDirectRebuildDispatch();
    }
    private synchronized boolean readOnlyDispatch(Object identity, long key, Object managerIdentity) {
        if (!basePreparation(identity, key, managerIdentity)) return false;
        if (!preparation.airObservation) return true;
        return preparation.airSource != null && preparation.airDispatchActive && isDirectRebuildDispatch();
    }
    private boolean isDirectRebuildDispatch() {
        if (!(preparation.managerIdentity instanceof GeometryReflectionAccess.Scheduler scheduler)) return false;
        String schedulerClass = scheduler.metallum$geometrySchedulerClass().getName();
        return StackWalker.getInstance().walk(frames -> frames
                .filter(f -> f.getClassName().equals(schedulerClass) && f.getMethodName().equals("scheduleRebuild"))
                .limit(2).count()) == 1L;
    }

    public synchronized void finishLoadedAirDispatch(Object identity, long key) {
        if (basePreparation(identity, key) && preparation.airObservation) preparation.airDispatchActive = false;
    }
    public synchronized void publish(Candidate candidate) {
        publish(candidate, null, false);
    }
    /** Accepted Sodium output must still match the queued owner and physical source proof. */
    public synchronized void publish(Candidate candidate, Object sectionOwner, boolean sourceCurrent) {
        if (candidate == null) return;
        if (!GeometryReflectionRuntime.sourceActive()) { release(candidate); return; }
        Stamp stamp = candidate.stamp();
        if (stamp.world() != world || stamp.atlas() != atlas) { release(candidate); return; }
        if (!contains(stamp.key())) {
            // Outside output cannot classify/enroll new geometry. It may only preserve the
            // exact old certificate, or revoke it if that owner/source proof no longer holds.
            if (stamp.sourceIdentity() != null && stamp.presentationProof() == presentedGeneration
                    && (stamp.sectionOwner() != sectionOwner || !sourceCurrent)) {
                recordSourceMutation(stamp.world(), stamp.key(), SourceMutationCause.OUTPUT_AUTHORITY_MISMATCH);
                invalidatePresented(stamp.world(), stamp.key());
            }
            release(candidate); return;
        }
        if (latest.getOrDefault(stamp.key(), -1L) != stamp.task()) { release(candidate); return; }
        if (stamp.sourceIdentity() != null && (stamp.sectionOwner() != sectionOwner || !sourceCurrent)) {
            invalidate(stamp.world(), stamp.key(), SourceMutationCause.OUTPUT_AUTHORITY_MISMATCH);
            release(candidate); return;
        }
        if (GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.FULL) {
            long key = stamp.key();
            // A rejected/older output cannot remove a wider uncertainty certificate. Only a
            // fresh whole-backing ACK with current compact bounds can retire this refusal.
            if (!GeometryReflectionRegionalProtection.compactTriangles(candidate.triangles())
                    && regionalUnsupported.add(key)) {
                regionalRevision++; regionalPlan=null; presentedSourceAuthorityCurrent=false;
            }
            if (presentedBackingSnapshot != null && candidate.triangles().length > 0) {
                int c=snapshotCellForWorld(presentedBackingSnapshot,key);
                if(c<0||!presentedBackingSnapshot.targetKnownAt(c))addRegionalGuard(key);
            }
        }
        Candidate previous = sections.get(stamp.key());
        long currentEpoch = sourceEpochs.getOrDefault(stamp.key(), 0L);
        AcceptedSource priorSource = acceptedSources.get(stamp.key());
        // Non-null source identities reach here only after one of the typed ordinary,
        // queued-GI, or loaded-AIR admission paths produced a current source receipt.
        boolean contentProvenTaskOutput = stamp.sourceIdentity() != null;
        boolean retainedSameEpoch = contentProvenTaskOutput && stamp.sourceEpoch() == currentEpoch
                && priorSource != null && priorSource.world() == world && priorSource.atlas() == atlas
                && priorSource.sectionOwner() == stamp.sectionOwner()
                && priorSource.epoch() == currentEpoch && priorSource.contentSignature() != null;
        boolean retainedSamePayload = retainedSameEpoch && candidate.valid()
                && priorSource.contentSignature().equals(candidate.contentSignature());
        if (retainedSamePayload) {
            pendingSince.remove(stamp.key()); dirtySince.remove(stamp.key());
            if (previous != null && previous.valid()) {
                latest.put(stamp.key(), previous.stamp().task());
                release(candidate);
            } else {
                int resident = sections.values().stream().mapToInt(c -> c.triangles().length).sum();
                if (resident + candidate.triangles().length <= GeometryReflectionBvh.MAX_TRIANGLES) {
                    sections.put(stamp.key(), candidate);
                    acceptedSources.put(stamp.key(), new AcceptedSource(world, atlas, stamp.task(), currentEpoch,
                            stamp.sectionOwner(),
                            candidate.contentSignature()));
                    latest.put(stamp.key(), stamp.task());
                } else {
                    deferSourceCapture(stamp.key());
                    release(candidate);
                }
            }
            GeometryReflectionMeshInputDiagnostics.accepted(world, stamp.key(), sections.get(stamp.key()));
            recertifyExactBacking();
            return;
        }
        if (retainedSameEpoch && previous != null && previous.valid() && candidate.valid()
                && previous.stamp().task() == priorSource.task()
                && sameTerrainIntersections(previous, candidate)) {
            // A lighting/tint upload can refresh shading without revoking the surface
            // certificate. Old and new packets agree about visibility and alpha coverage.
            Candidate refreshed = new Candidate(previous.stamp(), candidate.triangles(), true,
                    candidate.lease(), candidate.provenance(), candidate.contentSignature());
            release(sections.put(stamp.key(), refreshed));
            acceptedSources.put(stamp.key(), new AcceptedSource(world, atlas, priorSource.task(), currentEpoch,
                    stamp.sectionOwner(), refreshed.contentSignature()));
            latest.put(stamp.key(), priorSource.task());
            pendingSince.remove(stamp.key()); dirtySince.remove(stamp.key()); unavailableSince.remove(stamp.key());
            GeometryReflectionMeshInputDiagnostics.accepted(world, stamp.key(), refreshed);
            dirty();
            terrainAttributesGeneration = generation;
            schedule();
            return;
        }
        // A named null task can recertify an unchanged, already-ACKed AIR cell after
        // Sodium replaces its RenderSection owner. The physical AIR receipt is current,
        // and the prior CPU source and presented coverage both prove empty content at
        // this exact epoch, so switch the source owner while retaining the old ACK.
        boolean stableAirContentHandoff = sourceCurrent && candidate.valid() && candidate.triangles().length == 0
                && stamp.sourceIdentity() instanceof GeometryReflectionAirSources.Authority
                && loadedAirOutputCurrent(stamp, sectionOwner)
                && knownPresented(world, stamp.key()) && knownAirPresented(world, stamp.key())
                && !sourceEpochChangedSincePresented(world, stamp.key()) && stamp.sourceEpoch() == currentEpoch
                && previous != null && previous.valid() && previous.triangles().length == 0
                && previous.stamp().sourceEpoch() == currentEpoch
                && priorSource != null && priorSource.world() == world && priorSource.atlas() == atlas
                && priorSource.epoch() == currentEpoch && priorSource.task() == previous.stamp().task()
                && priorSource.sectionOwner() == previous.stamp().sectionOwner()
                && java.util.Objects.equals(priorSource.contentSignature(), previous.contentSignature())
                && java.util.Objects.equals(previous.contentSignature(), candidate.contentSignature())
                && priorSource.sectionOwner() != stamp.sectionOwner();
        if (stableAirContentHandoff) {
            release(sections.put(stamp.key(), candidate));
            acceptedSources.put(stamp.key(), new AcceptedSource(world, atlas, stamp.task(), currentEpoch,
                    stamp.sectionOwner(), candidate.contentSignature()));
            latest.put(stamp.key(), stamp.task());
            pendingSince.remove(stamp.key()); dirtySince.remove(stamp.key()); unavailableSince.remove(stamp.key());
            dirty(); schedule();
            return;
        }
        // Keep the last ACK only when this exact owner/epoch produced the same known payload.
        // Changed, UNKNOWN, or prior-ownerless output masks the old cell before replacement.
        if (contentProvenTaskOutput && (retainedSameEpoch || knownPresented(world, stamp.key()))) {

            if (!sourceEpochChangedSincePresented(world, stamp.key())) {
                SourceMutationCause cause = !candidate.valid() ? SourceMutationCause.SOURCE_UNAVAILABLE
                        : retainedSameEpoch ? SourceMutationCause.CONTENT_CHANGED_WITHOUT_BLOCK_MUTATION
                        : SourceMutationCause.OUTPUT_AUTHORITY_MISMATCH;
                recordSourceMutation(world, stamp.key(), cause);
                currentEpoch = sourceEpochs.getOrDefault(stamp.key(), 0L);
            }
            invalidatePresented(world, stamp.key());
        }
        pendingSince.remove(stamp.key()); dirtySince.remove(stamp.key());
        int resident = sections.values().stream().mapToInt(c -> c.triangles().length).sum();
        if (previous != null) resident -= previous.triangles().length;
        if (candidate.valid() && GeometryReflectionRuntime.profileMode() != GeometryReflectionRuntime.ProfileMode.OFF) {
            boolean full = GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.FULL;
            var evictions = planNearPriorityEvictions(sections.entrySet().stream()
                            .filter(entry -> entry.getKey() != stamp.key())
                            .map(entry -> new BudgetCell(entry.getKey(), entry.getValue().triangles().length,
                                    full && (contains(entry.getKey()) || knownPresented(world, entry.getKey()))))
                            .toList(),
                    stamp.key(), candidate.triangles().length, GeometryReflectionBvh.MAX_TRIANGLES,
                    originX, originY, originZ);
            if (evictions == null) {
                release(sections.remove(stamp.key()));
                acceptedSources.remove(stamp.key());
                deferSourceCapture(stamp.key());
                release(candidate);
            }
            else {
                for (long key : evictions) {
                    revokePreparation(world, key);
                    recordSourceMutation(world, key, SourceMutationCause.BVH_BUDGET_EVICTION);
                    invalidatePresented(world, key);
                    release(sections.remove(key));
                }
                Candidate accepted = candidate.stamp().sourceEpoch() == currentEpoch ? candidate
                        : new Candidate(candidate.stamp().withSourceEpoch(currentEpoch), candidate.triangles(),
                                candidate.valid(), candidate.lease(), candidate.provenance(), candidate.contentSignature());
                release(sections.put(stamp.key(), accepted));
                acceptedSources.put(stamp.key(), new AcceptedSource(world, atlas, stamp.task(), currentEpoch,
                        accepted.stamp().sectionOwner(),
                        accepted.contentSignature()));
            }
        } else if (candidate.valid() && resident + candidate.triangles().length <= GeometryReflectionBvh.MAX_TRIANGLES) {
            Candidate accepted = candidate.stamp().sourceEpoch() == currentEpoch ? candidate
                    : new Candidate(candidate.stamp().withSourceEpoch(currentEpoch), candidate.triangles(),
                            candidate.valid(), candidate.lease(), candidate.provenance(), candidate.contentSignature());
            release(sections.put(stamp.key(), accepted));
            acceptedSources.put(stamp.key(), new AcceptedSource(world, atlas, stamp.task(), currentEpoch,
                    accepted.stamp().sectionOwner(),
                    accepted.contentSignature()));
        } else {
            release(sections.remove(stamp.key())); acceptedSources.remove(stamp.key()); release(candidate); // Rejected section stays UNKNOWN.
        }
        GeometryReflectionMeshInputDiagnostics.accepted(world, stamp.key(), sections.get(stamp.key()));
        dirty(); recertifyExactBacking(); schedule();
    }

    private void deferSourceCapture(long key) {
        latest.remove(key);
        pendingSince.remove(key);
        unavailableSince.put(key, nanoTime.getAsLong());
    }

    static boolean sameTerrainIntersections(Candidate old, Candidate next) {
        if (old.triangles().length != next.triangles().length
                || !java.util.Arrays.equals(old.provenance(), next.provenance())) return false;
        for (int i = 0; i < old.triangles().length; i++) {
            float[] a = old.triangles()[i], b = next.triangles()[i];
            if (a.length != GeometryReflectionMesh.TRIANGLE_FLOATS || a.length != b.length) return false;
            for (int lane = 0; lane < a.length; lane++) {
                // Per vertex: UV.xy and color flags affect alpha/shader rules.
                // Baked block/sky light and RGB tint only affect outgoing radiance.
                if ((lane >= 12 && lane < 24 && lane % 4 >= 2)
                        || (lane >= 24 && lane % 4 < 3)) continue;
                if (Float.floatToRawIntBits(a[lane]) != Float.floatToRawIntBits(b[lane])) return false;
            }
        }
        return true;
    }

    /** Raw whole-cell admission. Protected cells count against the cap and cannot be evicted. */
    static List<Long> planNearPriorityEvictions(List<BudgetCell> residents, long incomingKey,
            int incomingTriangles, int cap, int ox, int oy, int oz) {
        if (incomingTriangles < 0 || incomingTriangles > cap) return null;
        int total = 0;
        for (BudgetCell cell : residents) total = Math.addExact(total, cell.triangles());
        if (total + incomingTriangles <= cap) return List.of();
        List<BudgetCell> farthestFirst = new ArrayList<>(residents);
        farthestFirst.sort((a, b) -> compareCellPriority(b.key(), a.key(), ox, oy, oz));
        List<Long> victims = new ArrayList<>();
        for (BudgetCell cell : farthestFirst) {
            if (compareCellPriority(incomingKey, cell.key(), ox, oy, oz) >= 0) return null;
            if (cell.protectedResident()) continue;
            victims.add(cell.key());
            total -= cell.triangles();
            if (total + incomingTriangles <= cap) return List.copyOf(victims);
        }
        return null;
    }
    record BudgetCell(long key, int triangles, boolean protectedResident) {
        BudgetCell { if (triangles < 0) throw new IllegalArgumentException("negative section budget"); }
    }
    private static int compareCellPriority(long a, long b, int ox, int oy, int oz) {
        int distance = Double.compare(cellDistanceSquared(a, ox, oy, oz), cellDistanceSquared(b, ox, oy, oz));
        return distance != 0 ? distance : Long.compare(a, b);
    }
    private static double cellDistanceSquared(long key, int ox, int oy, int oz) {
        double minX = (SectionPos.x(key) - ox) * 16.0, minY = (SectionPos.y(key) - oy) * 16.0,
                minZ = (SectionPos.z(key) - oz) * 16.0;
        double dx = Math.max(Math.max(minX - GeometryReflectionRangeConfig.ANCHOR_X, 0.0),
                GeometryReflectionRangeConfig.ANCHOR_X - (minX + 16.0));
        double dy = Math.max(Math.max(minY - GeometryReflectionRangeConfig.ANCHOR_Y, 0.0),
                GeometryReflectionRangeConfig.ANCHOR_Y - (minY + 16.0));
        double dz = Math.max(Math.max(minZ - GeometryReflectionRangeConfig.ANCHOR_Z, 0.0),
                GeometryReflectionRangeConfig.ANCHOR_Z - (minZ + 16.0));
        return dx * dx + dy * dy + dz * dz;
    }
    public synchronized void remove(Object identity, long key) {
        remove(identity, key, null);
    }
    public synchronized void remove(Object identity, long key, Object retiringOwner) {
        if (identity != world) return;
        if (GeometryReflectionRuntime.pagedSourcesEnabled()) {
            terrainPages.retire(identity, key, retiringOwner);
            return;
        }
        AcceptedSource active = acceptedSources.get(key);
        if (retiringOwner != null && acceptedSourceCurrent(identity, key)
                && active.sectionOwner() != null && active.sectionOwner() != retiringOwner) return;
        airSources.invalidate(identity, key);
        revokePreparation(identity, key);
        recordSourceMutation(identity, key, SourceMutationCause.SECTION_REMOVED);
        invalidatePresented(identity, key);
        if (identity == world && contains(key)) { release(sections.remove(key)); latest.remove(key); pendingSince.remove(key); dirtySince.remove(key); unavailableSince.put(key, nanoTime.getAsLong()); dirty(); schedule(); }
    }
    public synchronized Lease reserve(int count) {
        if (!GeometryReflectionRuntime.sourceActive() || count < 0 || count > GeometryReflectionBvh.MAX_TRIANGLES
                || retainedTriangles + count > GeometryReflectionBvh.MAX_TRIANGLES * 2) return null;
        retainedTriangles += count;
        return new Lease(count);
    }
    public static void release(Candidate candidate) { if (candidate != null && candidate.lease() != null) candidate.lease().release(); }
    private void clearSections() {
        terrainPageFrame = null;
        terrainPages.reset(world, atlas);
        for (Candidate candidate : sections.values()) release(candidate);
        sections.clear(); acceptedSources.clear(); sourceMutationCauses.clear(); chestSections.clear();
        chestSourcesEnabled = false;
        ChestReflectionSources.clearIfInitialized();
    }
    public synchronized void discard(Stamp stamp) {
        if (stamp != null && stamp.world() == world && stamp.atlas() == atlas
                && latest.getOrDefault(stamp.key(), -1L) == stamp.task()) {
            Candidate accepted = sections.get(stamp.key());
            if (stamp.sourceIdentity() != null && acceptedSourceCurrent(world, stamp.key())
                    && accepted != null && accepted.valid()
                    && accepted.stamp().sectionOwner() == stamp.sectionOwner()) {
                pendingSince.remove(stamp.key());
                latest.put(stamp.key(), accepted.stamp().task());
                return;
            }
            if (stamp.sourceIdentity() != null) {
                deferSourceCapture(stamp.key());
                return;
            }
            recordSourceMutation(world, stamp.key(), SourceMutationCause.TASK_OUTPUT_DISCARDED);
            latest.remove(stamp.key()); pendingSince.remove(stamp.key()); dirtySince.remove(stamp.key()); unavailableSince.put(stamp.key(), nanoTime.getAsLong()); release(sections.remove(stamp.key())); dirty(); schedule();
        }
    }
    public synchronized void invalidate(Object identity, long key) {
        invalidate(identity, key, SourceMutationCause.UNCLASSIFIED);
    }
    public synchronized void invalidateBlockMutation(Object identity, long key) {
        invalidate(identity, key, SourceMutationCause.BLOCK_MUTATION);
    }
    /** Dirty forwarding proves this section's mesh inputs changed (block neighbor, light, or model data). */
    public synchronized void invalidateMeshInputMutation(Object identity, long key) {
        GeometryReflectionMeshInputDiagnostics.dirty(identity, key, sections.get(key));
        invalidate(identity, key, SourceMutationCause.MESH_INPUT_MUTATION);
    }
    private void invalidate(Object identity, long key, SourceMutationCause cause) {
        if (GeometryReflectionRuntime.pagedSourcesEnabled()) {
            if (cause != SourceMutationCause.TASK_ONLY_EPOCH_DRIFT) invalidateDetachedTerrainMeshInputs(identity, key);
            if (cause != SourceMutationCause.TASK_ONLY_EPOCH_DRIFT) terrainPages.invalidateTerrain(identity, key);
            return;
        }
        airSources.invalidate(identity, key);
        revokePreparation(identity, key);
        if (!GeometryReflectionRuntime.sourceActive() || identity != world) return;
        recordSourceMutation(identity, key, cause);
        invalidatePresented(identity, key);
        if (!contains(key)) { schedule(); return; }
        // Partial snapshots stop at this cell until its accepted replacement arrives.
        // Its missing classification is UNKNOWN, never known-empty.
        dirtySince.putIfAbsent(key, nanoTime.getAsLong());
        unavailableSince.remove(key);
        release(sections.remove(key)); latest.remove(key); pendingSince.remove(key);
        dirty(); schedule();
    }
    /** Before Sodium owner lookup: direct/unknown callers are mutations, not camera proof. */
    public synchronized void scheduled(Object identity, long key) {
        if (!readOnlyDispatch(identity, key)) invalidate(identity, key, SourceMutationCause.TASK_ONLY_EPOCH_DRIFT);
    }
    /** Ordinary updateChunks scheduling is task preparation; world mesh-input dirties are guarded upstream. */
    public synchronized void scheduled(Object identity, long key, Object managerIdentity) {
        if (terrainSchedulerClass == null && managerIdentity instanceof GeometryReflectionAccess.Scheduler scheduler) {
            terrainSchedulerClass = scheduler.metallum$geometrySchedulerClass().getName();
        }
        // The outer Sodium world-forwarder records this exact section's mesh mutation before
        // installing its one-use token; the token suppresses only this duplicate invalidation.
        if (GeometryReflectionWorldDispatchScope.consume(managerIdentity, identity, key)) return;
        if (readOnlyDispatch(identity, key, managerIdentity)) return;
        if (GeometryReflectionOrdinaryTaskScope.current(managerIdentity, identity) != null) return;
        invalidate(identity, key, SourceMutationCause.TASK_ONLY_EPOCH_DRIFT);
    }
    /** Inclusive Sodium section bounds. Work is bounded by the active configured field. */
    public synchronized void invalidateSections(Object identity, int minX, int minY, int minZ,
            int maxX, int maxY, int maxZ) {
        if (GeometryReflectionRuntime.pagedSourcesEnabled()) {
            terrainPages.invalidateTerrainRange(identity, minX, minY, minZ, maxX, maxY, maxZ);
            return;
        }
        airSources.invalidateRange(identity, minX, minY, minZ, maxX, maxY, maxZ);
        Preparation scope = preparation;
        if (scope != null && scope.identity == identity && inBounds(scope.key, minX, minY, minZ, maxX, maxY, maxZ))
            scope.revoked = true;
        queuedPreparations.entrySet().removeIf(entry -> entry.getValue().world() == identity
                && inBounds(entry.getKey(), minX, minY, minZ, maxX, maxY, maxZ));
        if (!GeometryReflectionRuntime.sourceActive() || identity != world) return;
        // Revoke old GPU authority even outside current preparation or without a Sodium owner.
        java.util.Set<Long> mutated = new java.util.HashSet<>();
        if (presentedBackingSnapshot != null) {
            Snapshot b = presentedBackingSnapshot;
            // Previously UNKNOWN cells outside preparation can protrude into retained known cells.
            for(int z=Math.max(minZ,b.storageOriginZ()-1);z<=Math.min(maxZ,b.storageOriginZ()+GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS);z++)
                for(int y=Math.max(minY,b.storageOriginY()-1);y<=Math.min(maxY,b.storageOriginY()+GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS);y++)
                    for(int x=Math.max(minX,b.storageOriginX()-1);x<=Math.min(maxX,b.storageOriginX()+GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS);x++) {
                        long key=SectionPos.asLong(x,y,z);recordSourceMutation(identity,key,SourceMutationCause.BLOCK_MUTATION);mutated.add(key);
                    }
        }
        if (presentationCertified) {
            for (int cell = presentedKnown.nextSetBit(0); cell >= 0; cell = presentedKnown.nextSetBit(cell + 1)) {
                long key = SectionPos.asLong(presentedOriginX + cell % GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS,
                        presentedOriginY + (cell / GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS) % GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS,
                        presentedOriginZ + cell / (GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS * GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS));
                if (inBounds(key, minX, minY, minZ, maxX, maxY, maxZ)) {
                    if(mutated.add(key))recordSourceMutation(identity, key, SourceMutationCause.BLOCK_MUTATION); invalidatePresented(identity, key);
                }
            }
        }
        if (!originValid) return;
        boolean changed = false;
        for (int z = 0; z < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; z++)
            for (int y = 0; y < GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS; y++)
                for (int x = 0; x < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; x++) {
            long key = SectionPos.asLong(originX + x, originY + y, originZ + z);
            if (!inBounds(key, minX, minY, minZ, maxX, maxY, maxZ)) continue;
            if (mutated.add(key)) recordSourceMutation(identity, key, SourceMutationCause.BLOCK_MUTATION);
            dirtySince.putIfAbsent(key, nanoTime.getAsLong()); unavailableSince.remove(key);
            release(sections.remove(key)); latest.remove(key); pendingSince.remove(key); changed = true;
        }
        if (changed) dirty();
        schedule();
    }
    private static boolean inBounds(long key, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        return SectionPos.x(key) >= minX && SectionPos.x(key) <= maxX
                && SectionPos.y(key) >= minY && SectionPos.y(key) <= maxY
                && SectionPos.z(key) >= minZ && SectionPos.z(key) <= maxZ;
    }
    /** A non-loading lookup has explicitly classified this cell as unavailable, never known-empty. */
    public synchronized void unavailable(Object identity, long key) {
        airSources.invalidate(identity, key);
        revokePreparation(identity, key);
        if (!GeometryReflectionRuntime.sourceActive() || identity != world) return;
        boolean oldKnown = knownPresented(identity, key);
        boolean inTarget = contains(key);
        boolean changed = inTarget && (!unavailableSince.containsKey(key)
                || latest.containsKey(key) || dirtySince.containsKey(key));
        // The first in-field unavailable observation already revoked this source epoch.
        // Repeated census misses must not invalidate an otherwise current UNKNOWN packet.
        if (changed || (!inTarget && oldKnown)) recordSourceMutation(identity, key, SourceMutationCause.SOURCE_UNAVAILABLE);
        invalidatePresented(identity, key);
        if (!inTarget) return;
        unavailableSince.put(key, nanoTime.getAsLong());
        release(sections.remove(key)); latest.remove(key); pendingSince.remove(key); dirtySince.remove(key);
        if (changed) { dirty(); schedule(); }
    }
    public synchronized void knownEmpty(Object identity, long key) {
        Stamp stamp = begin(identity, key);
        if (stamp != null) publish(new Candidate(stamp, new float[0][], true, null));
    }
    /** Verified loaded-AIR classification from the exact non-loading preload lookup. */
    public synchronized boolean knownEmptyLoaded(Object identity, long key, Object managerIdentity,
            net.minecraft.world.level.chunk.LevelChunk loadedChunk,
            net.minecraft.world.level.chunk.LevelChunkSection observedSection, boolean outsideBuildHeight) {
        if (!GeometryReflectionRuntime.sourceActive() || identity != world || loadedChunk == null
                || !basePreparation(identity, key, managerIdentity) || preparation.airObservation) return false;
        if (!(identity instanceof net.minecraft.client.multiplayer.ClientLevel level)) return false;
        long atlasAtObservation = atlas, epochAtObservation = sourceEpochs.getOrDefault(key, 0L);
        long floorAtObservation = hardFloor;
        boolean outsideNow = com.metallum.client.lighting.reflection.FrozenReflectionVerticalBounds
                .isOutsideBuildHeight(level, SectionPos.y(key));
        if (outsideNow != outsideBuildHeight) return false;
        var currentChunk = level.getChunkSource().getChunk(SectionPos.x(key), SectionPos.z(key),
                net.minecraft.world.level.chunk.status.ChunkStatus.FULL, false);
        if (currentChunk != loadedChunk) return false;
        if (!outsideBuildHeight) {
            int index = level.getSectionIndexFromSectionY(SectionPos.y(key));
            if (observedSection == null || index < 0 || index >= loadedChunk.getSections().length
                    || loadedChunk.getSections()[index] != observedSection || !observedSection.hasOnlyAir()) return false;
        } else if (observedSection != null) return false;
        if (!basePreparation(identity, key, managerIdentity) || atlas != atlasAtObservation
                || hardFloor != floorAtObservation || sourceEpochs.getOrDefault(key, 0L) != epochAtObservation)
            return false;

        Candidate previous = sections.get(key);
        String emptySignature = contentSignature(new float[0][], true, null);
        boolean samePresentedAir = knownPresented(identity, key) && knownAirPresented(identity, key)
                && !sourceEpochChangedSincePresented(identity, key);
        boolean sameAcceptedAir = previous != null && previous.valid()
                && previous.contentSignature().equals(emptySignature)
                && previous.stamp().sourceEpoch() == epochAtObservation;
        boolean priorGeometry = knownPresented(identity, key) && !knownAirPresented(identity, key)
                || previous != null && previous.valid() && previous.triangles().length != 0;
        if (priorGeometry && !samePresentedAir && !sourceEpochChangedSincePresented(identity, key)) {
            retainPresentationForTransition("content-changed-without-block-mutation", key);
            recordSourceMutation(identity, key, SourceMutationCause.CONTENT_CHANGED_WITHOUT_BLOCK_MUTATION);
            invalidatePresented(identity, key);
        }
        long currentEpoch = sourceEpochs.getOrDefault(key, 0L);
        if (samePresentedAir || sameAcceptedAir) {
            if (previous != null && previous.valid() && previous.contentSignature().equals(emptySignature)) return true;
        }
        long id = ++task;
        Stamp stamp = new Stamp(identity, atlas, key, id, null, null,
                knownPresented(identity, key) ? presentedGeneration : -1L, null, currentEpoch);
        Candidate empty = new Candidate(stamp, new float[0][], true, null);
        release(sections.put(key, empty));
        acceptedSources.put(key, new AcceptedSource(identity, atlas, id, currentEpoch, null,
                empty.contentSignature()));
        latest.put(key, id); pendingSince.remove(key); dirtySince.remove(key); unavailableSince.remove(key);
        dirty(); schedule();
        return true;
    }
    public synchronized void suspend() {
        clearSections(); latest.clear(); pendingSince.clear(); dirtySince.clear(); unavailableSince.clear(); originValid = false; hardInvalidate(HardInvalidationReason.SUSPEND);
    }
    public synchronized void unloadColumn(Object identity, int x, int z) {
        airSources.column(identity, x, z);
        com.metallum.client.gi.semantic.GiSemanticController.global().retireReflectionColumn(identity, x, z);
        if (GeometryReflectionRuntime.pagedSourcesEnabled()) {
            terrainPages.column(identity, x, z);
            return;
        }
        queuedPreparations.entrySet().removeIf(entry -> entry.getValue().world() == identity
                && SectionPos.x(entry.getKey()) == x && SectionPos.z(entry.getKey()) == z);
        if (preparation != null && preparation.identity == identity
                && SectionPos.x(preparation.key) == x && SectionPos.z(preparation.key) == z) preparation.revoked = true;
        if (identity != world) return;
        // At most four bounded vertical bands, never a census of world columns.
        // In-flight and ready-only sources must lose proof even outside preparation/ACK.
        java.util.Set<Long> retired = new java.util.HashSet<>();
        if (originValid) collectFrameColumn(retired, x, z, originX, originY, originZ);
        if (presentationCertified) collectFrameColumn(retired, x, z, presentedOriginX, presentedOriginY, presentedOriginZ);
        if (presentedBackingSnapshot != null) {
            Snapshot b=presentedBackingSnapshot;
            if(x>=b.storageOriginX()-1&&x<=b.storageOriginX()+GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS
                    &&z>=b.storageOriginZ()-1&&z<=b.storageOriginZ()+GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS)
                for(int y=b.storageOriginY()-1;y<=b.storageOriginY()+GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS;y++)retired.add(SectionPos.asLong(x,y,z));
        }
        if (compatible(ready)) collectFrameColumn(retired, x, z,
                ready.targetOriginX(), ready.targetOriginY(), ready.targetOriginZ());
        if (originValid && sourceBuildWorld == world && sourceBuildAtlas == atlas)
            collectFrameColumn(retired, x, z, sourceBuildX, sourceBuildY, sourceBuildZ);
        if (retired.isEmpty()) return;
        for (long key : retired) {
            recordSourceMutation(identity, key, SourceMutationCause.COLUMN_UNLOAD);
            invalidatePresented(identity, key);
            chestSections.remove(key);
            release(sections.remove(key)); latest.remove(key); pendingSince.remove(key); dirtySince.remove(key);
            if (contains(key)) unavailableSince.put(key, nanoTime.getAsLong());
        }
        // Unload is not AIR. Only a full current replacement can end a visual hold;
        // otherwise the last compatible ACK stays visible without advancing the hard floor.
        dirty();
        schedule();
    }
    /** A load event revokes old ownership just like unload, then permits an immediate
     * non-loading source lookup. It does not itself certify AIR or any geometry. */
    public synchronized void loadedColumn(Object identity, int x, int z) {
        unloadColumn(identity, x, z);
        if (identity != world || !originValid
                || GeometryReflectionRuntime.profileMode() != GeometryReflectionRuntime.ProfileMode.FULL) return;
        for (int y = originY; y < originY + GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS; y++)
            unavailableSince.remove(SectionPos.asLong(x, y, z));
    }
    private static void collectFrameColumn(java.util.Set<Long> cells, int x, int z, int ox, int oy, int oz) {
        if (x < ox || x >= ox + GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS
                || z < oz || z >= oz + GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS) return;
        for (int y = oy; y < oy + GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS; y++)
            cells.add(SectionPos.asLong(x, y, z));
    }
    public synchronized int retainedTriangles() { return retainedTriangles; }
    /** A rejected/unfinished empty Sodium output is not an AIR certificate. Permit a fresh
     * non-loading world observation to recover only cells with no accepted source or job. */
    public synchronized boolean needsLoadedAirRecovery(Object identity, long key) {
        return GeometryReflectionRuntime.sourceActive() && identity == world && contains(key)
                && !sections.containsKey(key) && !pendingSince.containsKey(key);
    }
    /** Accepted packed arrays only; worker scratch/result and Java object overhead are separate. */
    public synchronized long retainedPackedBytes() {
        validateMode();
        long bytes = ready == null ? 0L : ready.packedByteLength();
        if (presentedSnapshot != null && presentedSnapshot != ready)
            bytes += presentedSnapshot.packedByteLength();
        return bytes;
    }
    public synchronized void close(Object identity) {
        if (world == identity) { world = null; clearSections(); latest.clear(); pendingSince.clear(); dirtySince.clear(); unavailableSince.clear(); originValid = false; hardInvalidate(HardInvalidationReason.WORLD_CLOSE); }
    }
    public synchronized List<Long> preloadKeys(int maxPending) {
        if (!originValid) return List.of();
        long now = nanoTime.getAsLong();
        validateMode();
        // A canceled Sodium job can disappear before execute() provides its discard callback.
        // Expire pending jobs even when their read-only capture never dirtied the section.
        List<Long> expired = new ArrayList<>();
        pendingSince.forEach((key, since) -> {
            if (now - since >= SOURCE_TIMEOUT_NANOS) expired.add(key);
        });
        dirtySince.forEach((key, since) -> {
            if (!pendingSince.containsKey(key) && now - since >= SOURCE_TIMEOUT_NANOS) expired.add(key);
        });
        boolean changed = false;
        for (long key : expired) {
            boolean dirtySource = dirtySince.remove(key) != null;
            Candidate resident = sections.get(key);
            if (!dirtySource && resident != null && resident.valid() && acceptedSourceCurrent(world, key)) {
                pendingSince.remove(key);
                latest.put(key, resident.stamp().task());
                continue;
            }
            deferSourceCapture(key);
            if (!dirtySource) continue;
            release(sections.remove(key));
            recordSourceMutation(world, key, SourceMutationCause.SOURCE_TASK_TIMEOUT);
            changed = true;
        }
        if (changed) { dirty(); schedule(); }
        long pending = pendingSince.size();
        if (pending >= maxPending) return List.of();
        int limit = (int)Math.min(GeometryReflectionRangeConfig.COVERAGE_CELLS, Math.max(0L, maxPending - pending));
        if (limit == 0) return List.of();
        List<Long> keys = new ArrayList<>(limit);
        if (GeometryReflectionRuntime.profileMode() != GeometryReflectionRuntime.ProfileMode.FULL) {
            // Retain the original selection policy for the other profiles.
            for (int pass = 0; pass < 2; pass++)
                for (int z = 0; z < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; z++)
                    for (int y = 0; y < GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS; y++)
                        for (int x = 0; x < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; x++) {
                            long key = SectionPos.asLong(originX + x, originY + y, originZ + z);
                            Long unavailable = unavailableSince.get(key);
                            if (!latest.containsKey(key) && (pass == 0 ? unavailable == null
                                    : unavailable != null && now - unavailable >= SOURCE_TIMEOUT_NANOS)) {
                                keys.add(key);
                                if (keys.size() == limit) return keys;
                            }
                        }
            return keys;
        }
        // A moving receiver must be able to certify its own cell before distant edge
        // slabs. Previously unavailable cells remain subject to the same retry delay.
        int cameraSectionX = (int)Math.floor(cameraX) >> 4;
        int cameraSectionY = (int)Math.floor(cameraY) >> 4;
        int cameraSectionZ = (int)Math.floor(cameraZ) >> 4;
        offerPreloadKey(keys, SectionPos.asLong(cameraSectionX, cameraSectionY, cameraSectionZ), now);
        if (keys.size() == limit) return keys;
        boolean moving = preloadLeadX != cameraSectionX || preloadLeadZ != cameraSectionZ;
        // Current view gets the first slot. Reserve the next opportunity for the
        // approaching receiver column, including water immediately below it.
        if (moving) {
            int receiverY = (int) Math.floor(cameraY - 4.0) >> 4;
            for (int[] offset : FULL_PRELOAD_OFFSETS) {
                if (offset[0] * offset[0] + offset[1] * offset[1] + offset[2] * offset[2] > 4) break;
                long key = SectionPos.asLong(preloadLeadX + offset[0], receiverY + offset[1],
                        preloadLeadZ + offset[2]);
                if (offerPreloadKey(keys, key, now)) break;
            }
            if (keys.size() == limit) return keys;
        }
        for (int[] offset : FULL_PRELOAD_OFFSETS) {
            long key = SectionPos.asLong(cameraSectionX + offset[0], cameraSectionY + offset[1],
                    cameraSectionZ + offset[2]);
            if (offerPreloadKey(keys, key, now) && keys.size() == limit) break;
        }
        return keys;
    }

    private boolean offerPreloadKey(List<Long> keys, long key, long now) {
        if (!contains(key) || pendingSince.containsKey(key) || sections.containsKey(key) || keys.contains(key))
            return false;
        Long unavailable = unavailableSince.get(key);
        if (unavailable != null && now - unavailable < SOURCE_TIMEOUT_NANOS) return false;
        keys.add(key);
        return true;
    }
    private static int[][] createFullPreloadOffsets() {
        int horizontal = GeometryReflectionRangeConfig.HALF_XZ_SECTIONS;
        // The FULL vertical hysteresis can put the camera one section above/below
        // the nominal band center; leave enough offsets for either side.
        int vertical = GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS + 1;
        int[][] offsets = new int[(horizontal * 2 + 1) * (horizontal * 2 + 1) * (vertical * 2 + 1)][];
        int n = 0;
        for (int z = -horizontal; z <= horizontal; z++)
            for (int y = -vertical; y <= vertical; y++)
                for (int x = -horizontal; x <= horizontal; x++) offsets[n++] = new int[]{x, y, z};
        java.util.Arrays.sort(offsets, java.util.Comparator
                .comparingInt((int[] p) -> p[0] * p[0] + p[1] * p[1] + p[2] * p[2])
                .thenComparingInt(p -> p[1]).thenComparingInt(p -> p[2]).thenComparingInt(p -> p[0]));
        return offsets;
    }
    /** Legacy profiles publish model captures in the same packet as section sources. */
    public synchronized void modelSources(GeometryReflectionModelCapture.Snapshot next) {
        if (GeometryReflectionDynamicModels.active() || next == null
                || (modelSourceSnapshot.worldIdentity() == next.worldIdentity()
                && modelSourceSnapshot.revision() == next.revision())) return;
        var previous = modelSourceSnapshot;
        boolean removedOwner = removedModelOwner(previous.sources(), next.sources());
        boolean nextDirectMode = next.worldIdentity() != null
                && next.sources().stream().anyMatch(source -> source.textureId() != null);
        boolean modeChanged = directModelTextureMode != nextDirectMode;
        modelSourceSnapshot = next;
        directModelTextureMode = nextDirectMode;
        // Model-only changes cannot revoke terrain in FULL with independent texture arrays.
        // An ownership/material change suppresses the previous model layer at bind time.
        boolean independentModels = GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.FULL
                && GeometryReflectionModelCapture.entityTextureArrayEnabled()
                && previous.worldIdentity() == next.worldIdentity();
        if (independentModels && (removedOwner || !GeometryReflectionEntityTextureArray.sameMaterials(
                GeometryReflectionModelCapture.selectedMaterials(previous),
                GeometryReflectionModelCapture.selectedMaterials(next)))) modelOwnershipEpoch++;
        if (independentModels && !sameLocalPlayerMaterial(previous.sources(), next.sources())) localPlayerEpoch++;
        // A FULL array packet owns terrain independently of model revisions. Keep
        // its ready/recoverable backing; ownership epochs still suppress old models.
        if (!independentModels) setReady(null);
        attemptedGeneration = -1L;
        if (nextDirectMode && !GeometryReflectionModelCapture.entityTextureArrayEnabled()) {
            chestSourcesEnabled = false;
            chestSections.clear();
            ChestReflectionSources.clearIfInitialized();
        }
        if (!independentModels && (modeChanged || removedOwner)) hardInvalidate(HardInvalidationReason.MODEL_SOURCE_LIFECYCLE);
        else dirty();
        schedule();
    }

    public synchronized int presentedModelSuppressionMask(long uploadedGeneration) {
        if (presentedGeneration != uploadedGeneration || presentedBackingSnapshot == null) {
            return GeometryReflectionRegionalProtection.SUPPRESS_ALL_MODELS;
        }
        return modelSuppressionMask(presentedBackingSnapshot);
    }

    private int modelSuppressionMask(Snapshot backing) {
        ModelStamp stamp = modelBackingStamps.get(backing.geometryIdentity());
        if (stamp == null) return GeometryReflectionRegionalProtection.SUPPRESS_ALL_MODELS;
        int mask = stamp.ownershipEpoch() == modelOwnershipEpoch
                ? 0 : GeometryReflectionRegionalProtection.SUPPRESS_OTHER_MODELS;
        if (stamp.localPlayerEpoch() != localPlayerEpoch) {
            mask |= GeometryReflectionRegionalProtection.SUPPRESS_LOCAL_PLAYER;
        }
        return mask;
    }

    static boolean sameLocalPlayerMaterial(List<GeometryReflectionModelCapture.Source> previous,
            List<GeometryReflectionModelCapture.Source> next) {
        var oldPlayer = localPlayerSource(previous);
        var newPlayer = localPlayerSource(next);
        if (oldPlayer == newPlayer) return true;
        if (oldPlayer == null || newPlayer == null
                || !oldPlayer.owner().equals(newPlayer.owner())
                || !oldPlayer.atlas().equals(newPlayer.atlas())
                || oldPlayer.materialSlot() != newPlayer.materialSlot()) return false;
        return oldPlayer.textureId() == null ? newPlayer.textureId() == null
                : newPlayer.textureId() != null && GeometryReflectionEntityTextureArray.sameMaterials(
                        List.of(oldPlayer.material()), List.of(newPlayer.material()));
    }

    private static GeometryReflectionModelCapture.Source localPlayerSource(
            List<GeometryReflectionModelCapture.Source> sources) {
        for (var source : sources) if (source.localPlayer()) return source;
        return null;
    }
    private boolean readyModelsCurrent(Snapshot snapshot) {
        ModelStamp stamp = modelBackingStamps.get(snapshot.geometryIdentity());
        return stamp == null || stamp.revision() == modelSourceSnapshot.revision();
    }

    static boolean removedModelOwner(List<GeometryReflectionModelCapture.Source> previous,
            List<GeometryReflectionModelCapture.Source> next) {
        java.util.Set<String> currentOwners = new java.util.HashSet<>();
        for (var source : next) currentOwners.add(source.kind() + "/" + source.owner());
        for (var source : previous)
            if (!currentOwners.contains(source.kind() + "/" + source.owner())) return true;
        return false;
    }

    /** An actual chest owner event cannot leave a previously-empty receipt authoritative. */
    public synchronized void invalidateChest(Object identity,long key) {
        if (GeometryReflectionRuntime.pagedSourcesEnabled()) {
            terrainPages.invalidateChest(identity, key);
            return;
        }
        revokePreparation(identity, key);
        if(identity!=world||!chestSourcesEnabled)return;
        recordSourceMutation(identity, key);
        if(!contains(key)){schedule();return;}
        chestSections.remove(key);
        queueTerrainRecaptureAfterChestMutation(key);
        dirty();schedule();
    }
    public synchronized boolean chestAtlasAvailable() { return chestAtlasAvailable; }
    /** A fallback sampler is legal only while all chest source cells remain UNKNOWN. */
    public synchronized void chestAtlasAvailable(boolean available) {
        if(chestAtlasAvailable==available)return;
        chestAtlasAvailable=available;chestSections.clear();ChestReflectionSources.clearIfInitialized();
        if (GeometryReflectionRuntime.pagedSourcesEnabled()) {
            terrainPages.invalidateChestMaterial();
            if (terrainPageFrame != null) terrainPageFrame = terrainPages.frame();
            return;
        }
        hardInvalidate(HardInvalidationReason.CHEST_ATLAS_AVAILABILITY);schedule();
    }
    public synchronized boolean chestClassified(long key) {
        return GeometryReflectionRuntime.pagedSourcesEnabled() ? terrainPages.chestClassified(key)
                : chestSections.containsKey(key);
    }
    /** Monitoring obligation only; never authorizes a new mesh, empty source or output. */
    public synchronized boolean needsPresentedChestMonitoring(Object identity, long key) {
        if (GeometryReflectionRuntime.pagedSourcesEnabled()) return terrainPages.monitorChest(identity, key);
        validateMode();
        return chestSourcesEnabled && knownPresented(identity, key);
    }
    public synchronized void chestBarrier() { hardInvalidate(HardInvalidationReason.CHEST_BARRIER);schedule(); }
    public synchronized long atlasEpoch() { return atlas; }
    public synchronized void enableChestSources() {
        if (GeometryReflectionRuntime.pagedSourcesEnabled()) return;
        if (!chestSourcesEnabled) { chestSourcesEnabled=true; hardInvalidate(HardInvalidationReason.ENABLE_CHEST_SOURCES); }
    }
    public synchronized void chestSection(Object identity,long key,float[][] triangles) {
        if (GeometryReflectionRuntime.pagedSourcesEnabled()) {
            terrainPages.chest(identity, key, triangles);
            return;
        }
        if(identity!=world||!contains(key)||!chestSourcesEnabled)return;
        boolean alreadyClassified = chestSections.containsKey(key);
        if (!alreadyClassified && triangles != null && triangles.length == 0
                && GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.FULL) {
            // The first empty census adds chest knowledge to the current epoch. Block/chest
            // mutations already revoke that epoch, so this receipt cannot revive stale terrain.
            chestSections.put(key, triangles);
            Candidate source = sections.get(key);
            if (source != null && retainedSourceProofCurrent(key, source.stamp().task(), source.stamp().sourceEpoch())) {
                dirty();
                schedule();
            }
            return;
        }
        if(alreadyClassified) {
            float[][] old=chestSections.get(key);
            if(old==triangles)return;
            if(old!=null&&triangles!=null&&old.length==triangles.length) {
                boolean same=true;for(int i=0;i<old.length;i++)if(old[i]!=triangles[i]){same=false;break;}
                if(same)return; // Immutable triangle identity, no rebuild for repeated static inventories.
            }
        }
        chestSections.put(key,triangles);
        if (GeometryReflectionRuntime.profileMode()==GeometryReflectionRuntime.ProfileMode.FULL
                && triangles!=null && !GeometryReflectionRegionalProtection.compactTriangles(triangles)
                && regionalUnsupported.add(key)) { regionalRevision++;regionalPlan=null;presentedSourceAuthorityCurrent=false; }
        recordSourceMutation(identity, key);
        revokePreparation(identity, key);
        // A local chest-state change also retains only the last complete ACK for a fixed
        // grace period. Its source authority is revoked immediately; fresh source proof
        // atomically replaces it, and world/atlas/device barriers still clear it at once.
        queueTerrainRecaptureAfterChestMutation(key);
        dirty();schedule();
    }
    /** Chest and terrain share a source epoch. The old terrain task cannot certify that epoch. */
    private void queueTerrainRecaptureAfterChestMutation(long key) {
        if (!contains(key)) return;
        release(sections.remove(key));
        latest.remove(key);
        pendingSince.remove(key);
        unavailableSince.remove(key);
        dirtySince.putIfAbsent(key, nanoTime.getAsLong());
    }
    public synchronized long generation() { return generation; }
    public synchronized Snapshot ready() { validateMode(); return ready; }
    public synchronized String status() { validateMode(); return status; }
    /** Private benchmark readiness: classify the configured field and ACK its current packet
     * before any timed warmup starts. No world access or source authority is created here. */
    public synchronized boolean readyForFarBenchmark() {
        validateMode();
        return !building && !rebaseInFlight && settled() && ready != null && compatible(ready)
                && ready.sourceTriangles() > 0 && ready.knownCellCount() > 0
                && ready.generation() == generation && presentationCertified
                && presentedGeneration == ready.generation()
                && !ready.packetView().needsStorageRefresh(originX, originY, originZ);
    }
    /** Return the exact acknowledged packet only when each requested world section is known non-AIR. */
    public synchronized Snapshot readyForFarBenchmark(long... requiredNonAirSectionKeys) {
        if (requiredNonAirSectionKeys == null || requiredNonAirSectionKeys.length == 0
                || !readyForFarBenchmark()) return null;
        Snapshot snapshot = ready;
        int ox = snapshot.targetOriginX();
        int oy = snapshot.targetOriginY();
        int oz = snapshot.targetOriginZ();
        java.util.BitSet knownAir = snapshot.knownAir();
        for (long key : requiredNonAirSectionKeys) {
            int x = SectionPos.x(key) - ox;
            int y = SectionPos.y(key) - oy;
            int z = SectionPos.z(key) - oz;
            if (x < 0 || x >= GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS
                    || y < 0 || y >= GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS
                    || z < 0 || z >= GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS) return null;
            int cell = GeometryReflectionRangeConfig.cellIndex(x, y, z);
            if (!snapshot.targetKnownAt(cell) || knownAir.get(cell)) return null;
        }
        return snapshot;
    }
    /** A saved source frame can publish while the camera moves; an incomplete edit cannot end a hold. */
    public synchronized Snapshot uploadable() {
        validateMode();
        schedule();
        return compatible(ready) && snapshotFrameUsable(ready)
                && (ready.generation() == generation || GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.FULL)
                && snapshotSourceProofCurrent(ready) && canPublishReady(ready) ? ready : null;
    }
    /** Prepared immutable candidate and its guard, copied before either is made visible. */
    public record GuardedPublication(Snapshot snapshot, Snapshot backing,
            GeometryReflectionRegionalProtection guard, int modelSuppressionMask) { }
    private GuardedPublication cachedGuardedPublication;
    private Snapshot recoverableGuardedBacking;
    private long recoveryAttemptGeneration = Long.MIN_VALUE;
    private long lastGuardedVetoReceiptNanos;

    /** Drop the staged immutable backing whenever the ready identity changes. */
    private void setReady(Snapshot snapshot) {
        if (ready != snapshot) cachedGuardedPublication = null;
        recoverableGuardedBacking = null;
        ready = snapshot;
    }

    /** Revalidate after the CPU copy: invalidation can race the copy, but never the atomic handoff. */
    public synchronized boolean acknowledgePresentation(Snapshot snapshot) {
        return acknowledgePresentation(snapshot, null);
    }
    private boolean acknowledgePresentation(Snapshot snapshot, GuardedPublication guarded) {
        validateMode();
        schedule();
        if (snapshot == null || snapshot != ready || !compatible(snapshot)
                || (snapshot.generation() != generation
                        && GeometryReflectionRuntime.profileMode() != GeometryReflectionRuntime.ProfileMode.FULL)
                || !(guarded == null ? snapshotFrameUsable(snapshot) : guardedFrameUsable(snapshot))
                || !snapshotSourceProofCurrent(snapshot)
                || !(guarded == null ? canPublishReady(snapshot) : guardedPublicationCurrent(guarded))) return false;
        // A current, owner-bound mesh can replace a last-ACKed AIR classification without
        // first ACKing a derivative that masks the very cell whose fresh geometry is ready.
        // Keep the old same-world packet authoritative while the full packet is built, then
        // switch atomically. This bridge is safe only when every omitted current source was
        // previously known AIR; changed/foreign old geometry still takes the UNKNOWN mask.
        if (snapshot.overlapRebase() && hasOnlyCurrentAirUpgradesOmitted(snapshot)) {
            setReady(null);
            attemptedGeneration = -1L;
            rebaseRequested = false;
            noteTransition("overlap-rebase-deferred-for-air-upgrade");
            schedule();
            return false;
        }
        // Rebinding cannot certify a later mutation: hard floor, origin and every known source task/epoch were checked above.
        boolean refreshAcceptedSources = false;
        // Generation is scheduling metadata and may be shared by a safe overlap
        // derivative and its later full-source replacement. The GPU has accepted
        // this exact immutable packet, so advance the CPU ACK base by snapshot identity
        // even when the legacy shader generation word is unchanged.
        if (presentedSnapshot != snapshot) {
            Snapshot previousPresented = presentedSnapshot;
            long staleAgeAtAck = presentationStaleSince < 0L ? -1L
                    : Math.max(0L, nanoTime.getAsLong() - presentationStaleSince);
            long previousPresentedGeneration = presentedGeneration;
            int queuedBeforeAck = queuedPreparations.size();
            int carriedReceipts = carryQueuedPreparations(snapshot);
            presentedWorld = snapshot.world(); presentedAtlas = snapshot.atlas();
            presentedGeneration = snapshot.generation();
            presentedOriginX = snapshot.targetOriginX();
            presentedOriginY = snapshot.targetOriginY();
            presentedOriginZ = snapshot.targetOriginZ();
            presentedKnown.clear();
            for (int cell = 0; cell < GeometryReflectionRangeConfig.COVERAGE_CELLS; cell++)
                if (snapshot.targetKnownAt(cell)) presentedKnown.set(cell);
            presentedAir = (BitSet) snapshot.knownAir().clone();
            presentedAir.and(presentedKnown);
            presentationCertified = true;
            presentedSourceAuthorityCurrent = true;
            presentedSnapshot = snapshot;
            presentedBackingSnapshot = GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.FULL
                    ? (readyBackingSnapshot == null ? snapshot : readyBackingSnapshot) : null;
            backingRecaptures.clear(); exactRecertificationReady = null;
            regionalGuards.clear(); regionalPlan=null; regionalRevision++; regionalAcknowledgedRevision=-1L;
            if (presentedBackingSnapshot != null) for (int c=0;c<GeometryReflectionRangeConfig.COVERAGE_CELLS;c++) {
                if (!snapshot.targetKnownAt(c) || !GeometryReflectionRegionalProtection.compactBounds(snapshot.cellGeometryBoundsAt(c))) continue;
                regionalUnsupported.remove(SectionPos.asLong(snapshot.targetOriginX()+c%GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS,
                        snapshot.targetOriginY()+(c/GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS)%GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS,
                        snapshot.targetOriginZ()+c/(GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS*GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS)));
            }
            if (!snapshot.overlapRebase()) regionalUnsupportedOutsideRim.removeIf(key -> {
                int cell=snapshotCellForWorld(snapshot,key);
                return cell>=0&&snapshot.targetKnownAt(cell);
            });
            if (guarded != null) {
                // Commit exactly the already validated, staged GPU plan in canonical order.
                // guardedSourceKeys has proved every key lies inside this backing's rim.
                for (long key : guarded.guard().guardKeys()) addRegionalGuard(key);
                regionalPlan = guarded.guard();
                regionalAcknowledgedRevision = regionalRevision;
                presentedSourceAuthorityCurrent = true;
            } else {
                seedRegionalGuards();
                presentedSourceAuthorityCurrent = regionalGuards.isEmpty()&&regionalUnsupportedOutsideRim.isEmpty();
            }
            retainSnapshotEpochs(snapshot);
            presentationStaleSince = -1L;
            lastPresentationAckNanos = nanoTime.getAsLong();
            partialTransitionActive = !settled() || snapshot.generation() != generation;
            rebaseRequested = false;
            noteTransition(guarded != null ? "guarded-packet-ack" : snapshot.overlapRebase() ? "overlap-rebase-ack" : "packet-ack");
            if (guarded != null && SOURCE_PROGRESS_DIAGNOSTIC) Metallum.LOGGER.info("GEOMETRY_REFLECTION_GUARDED_ACK generation={} guards={} origin={},{},{}",
                    snapshot.generation(), guarded.guard().guardCount(), snapshot.targetOriginX(), snapshot.targetOriginY(), snapshot.targetOriginZ());
            if (staleAgeAtAck >= 0L) {
                Metallum.LOGGER.info("GEOMETRY_REFLECTION_STALE_HOLD state=ack stale_age_ms={} previous_generation={} generation={} world_identity={} atlas={} replacement={}",
                        staleAgeAtAck / 1_000_000L, previousPresentedGeneration, presentedGeneration,
                        System.identityHashCode(snapshot.world()), snapshot.atlas(),
                        snapshot.overlapRebase() ? "overlap_rebase" : "source_packet");
            }
            refreshAcceptedSources = hasCurrentAcceptedSourceOmitted(snapshot);
            cellContinuityCensus(previousPresented, snapshot);
        }
        cachedGuardedPublication = null;
        recoverableGuardedBacking = null;
        status = "READY";
        // An overlap derivative can only carry its ACK base's BVH. If current accepted
        // sources were masked by the per-cell epoch proof, queue one full source build now;
        // the derivative remains the visible, safe packet until that packet is ACKed.
        if (refreshAcceptedSources) {
            attemptedGeneration = -1L;
            schedule();
        }
        return true;
    }
    /** At most64 noncreating metadata observations under the existing presentation lock. */
    private int carryQueuedPreparations(Snapshot snapshot) {
        BitSet nextKnown = new BitSet(GeometryReflectionRangeConfig.COVERAGE_CELLS);
            for (int cell = 0; cell < GeometryReflectionRangeConfig.COVERAGE_CELLS; cell++)
                if (snapshot.targetKnownAt(cell)) nextKnown.set(cell);
        var previous = new GeometryReflectionReceiptCarry.Certificate(presentedWorld, presentedAtlas,
                presentedGeneration, hardFloor, presentationCertified && presentedWorld == world
                        && presentedAtlas == atlas, presentedOriginX, presentedOriginY, presentedOriginZ, presentedKnown);
        var next = new GeometryReflectionReceiptCarry.Certificate(snapshot.world(), snapshot.atlas(),
                snapshot.generation(), hardFloor, true, snapshot.targetOriginX(),
                snapshot.targetOriginY(), snapshot.targetOriginZ(), nextKnown);
        int examined = 0, carried = 0;
        for (var iterator = queuedPreparations.entrySet().iterator(); iterator.hasNext();) {
            var entry = iterator.next();
            var queued = entry.getValue();
            boolean keep = false;
            if (++examined <= 64 && queued.sourceIdentity() instanceof com.metallum.client.gi.semantic.GiSemanticController.ReflectionSourceAuthority
                    && queued.owner() instanceof GeometryReflectionAccess.Section section
                    && section instanceof com.metallum.client.gi.semantic.GiSemanticResidentSlot resident) {
                try {
                    var current = com.metallum.client.gi.semantic.GiSemanticController.global()
                            .reflectionSourceAuthority(queued.world(), entry.getKey(), section);
                    keep = queued.sourceEpoch() == sourceEpochs.getOrDefault(entry.getKey().longValue(), 0L)
                            && queued.hardFloor() == hardFloor
                            && GeometryReflectionReceiptCarry.eligible(previous, next, entry.getKey(),
                            new GeometryReflectionReceiptCarry.Receipt(queued.world(), queued.atlas(), queued.presentation(),
                                    queued.owner(), queued.sourceIdentity(), queued.thread()),
                            new GeometryReflectionReceiptCarry.Resident(section, !section.metallum$geometryDisposed(),
                                    resident.metallum$getGiSemanticWorldIdentity(), resident.metallum$getGiSemanticSectionKey(),
                                    resident.metallum$getGiSemanticOwnerToken()), current);
                } catch (RuntimeException unavailable) {
                    keep = false;
                }
            }
            if (keep) {
                entry.setValue(new QueuedPreparation(queued.world(), queued.atlas(), snapshot.generation(),
                        queued.owner(), queued.sourceIdentity(), queued.sourceEpoch(), queued.hardFloor(), queued.thread()));
                carried++;
            } else iterator.remove();
        }
        return carried;
    }
    public synchronized void presentationValidity(long uploadedGeneration, PresentationValidity output) {
        validateMode();
        schedule();
        presentationValidityState(uploadedGeneration, null, output);
    }
    /** Read-only context when bind selects disabled before evaluating the scene predicate. */
    public synchronized void presentationContext(long packetGeneration, String unavailableReason,
                                                 PresentationValidity output) {
        presentationValidityState(packetGeneration, unavailableReason, output);
    }
    private void presentationValidityState(long uploadedGeneration, String forcedReason, PresentationValidity output) {
        long now = nanoTime.getAsLong();
        boolean packetIdentityValid = GeometryReflectionRuntime.sourceActive() && presentedWorld == world
                && presentedAtlas == atlas && presentedGeneration >= hardFloor
                && presentedGeneration == uploadedGeneration && presentationCertified;
        boolean sourceAuthorityCurrent = packetIdentityValid && presentedSourceAuthorityCurrent;
        boolean staleVisualAllowed = packetIdentityValid && staleVisualAllowedAt(now);
        boolean visuallyValid = forcedReason == null && (sourceAuthorityCurrent || staleVisualAllowed);
        String reason = forcedReason == null ? "valid" : forcedReason;
        if (forcedReason == null && !GeometryReflectionRuntime.sourceActive()) reason = "runtime-inactive";
        else if (forcedReason == null && presentedWorld != world) reason = "world-identity-mismatch";
        else if (forcedReason == null && presentedAtlas != atlas) reason = "atlas-epoch-mismatch";
        else if (forcedReason == null && presentedGeneration < hardFloor) reason = "below-hard-floor";
        else if (forcedReason == null && presentedGeneration != uploadedGeneration) reason = "packet-generation-mismatch";
        else if (forcedReason == null && !presentationCertified) reason = "uncertified-packet";
        else if (forcedReason == null && staleVisualAllowed) reason = "stale-source-retained";
        else if (forcedReason == null && !sourceAuthorityCurrent) reason = "source-authority-stale";
        long acknowledgedAge = lastPresentationAckNanos < 0L ? -1L
                : Math.max(0L, now - lastPresentationAckNanos);
        long staleAge = presentationStaleSince >= 0L ? Math.max(0L, now - presentationStaleSince) : -1L;
        output.set(visuallyValid, reason, generation, uploadedGeneration,
                presentedGeneration, hardFloor, originX, originY, originZ,
                presentedOriginX, presentedOriginY, presentedOriginZ,
                acknowledgedAge, staleAge, presentationCertified, sourceAuthorityCurrent, staleVisualAllowed,
                transitionRevision, transitionReason,
                hardInvalidationReason, hardInvalidationRevision);
    }
    public synchronized boolean presentationValid(long uploadedGeneration) {
        validateMode();
        schedule();
        return presentationVisualAllowed(uploadedGeneration, nanoTime.getAsLong());
    }
    private boolean presentationVisualAllowed(long uploadedGeneration, long now) {
        return GeometryReflectionRuntime.sourceActive() && presentedWorld == world && presentedAtlas == atlas
                && presentedGeneration >= hardFloor && presentedGeneration == uploadedGeneration
                && presentationCertified && (presentedSourceAuthorityCurrent || staleVisualAllowedAt(now));
    }
    private boolean staleVisualAllowedAt(long now) {
        return GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.FULL
                && presentedBackingSnapshot != null && !presentedSourceAuthorityCurrent
                && presentationStaleSince >= 0L;
    }
    /** Device teardown is a hard barrier; the next device cannot inherit an old presentation. */
    public synchronized void deviceClosed() { suspend(); }
    /** Construct a non-visible guarded replacement only when it advances receiver coverage. */
    public synchronized GuardedPublication guardedUploadable() {
        validateMode(); schedule();
        // One bounded remask per generation, only for a raw backing dropped by dirty()
        // because a source proof changed. Hard barriers clear the retained reference.
        if (ready == null && recoverableGuardedBacking != null && recoveryAttemptGeneration != generation) {
            recoveryAttemptGeneration = generation;
            Snapshot raw = recoverableGuardedBacking;
            if (raw == readyBackingSnapshot && compatible(raw) && !raw.overlapRebase()) {
                Snapshot view = regionalSourceView(raw);
                if (view != null && guardedFrameUsable(view) && snapshotSourceProofCurrent(view)) {
                    setReady(view);
                    readyBackingSnapshot = raw;
                }
            }
        }
        if (cachedGuardedPublication != null && guardedPublicationCurrent(cachedGuardedPublication))
            return cachedGuardedPublication;
        cachedGuardedPublication = null;
        Snapshot next = ready, backing = readyBackingSnapshot;
        if (!guardedBaseCurrent(next, backing)) { guardedVetoReceipt(next, backing, "base"); return null; }
        List<Long> keys = guardedSourceKeys(backing);
        if (keys == null) { guardedVetoReceipt(next, backing, "source-guards"); return null; }
        int suppress = modelSuppressionMask(backing);
        var guard = buildRegionalProtection(backing, regionalRevision + 1L + keys.size(), keys, true);
        cachedGuardedPublication = guard.supported() ? new GuardedPublication(next, backing, guard, suppress) : null;
        return cachedGuardedPublication;
    }
    public synchronized boolean acknowledgeGuardedPublication(GuardedPublication publication) {
        return publication != null && acknowledgePresentation(publication.snapshot(), publication);
    }
    private boolean guardedPublicationCurrent(GuardedPublication publication) {
        Snapshot next=publication.snapshot(), backing=publication.backing();
        if (!guardedBaseCurrent(next, backing)) return false;
        List<Long> keys=guardedSourceKeys(backing);
        return keys!=null && modelSuppressionMask(backing)==publication.modelSuppressionMask()
                && publication.guard().backing()==backing
                && publication.guard().revision()==regionalRevision+1L+keys.size()
                && publication.guard().matchesKeys(keys) && exactGuardsCurrent(publication.guard());
    }
    private void guardedVetoReceipt(Snapshot next, Snapshot backing, String phase) {
        if (!SOURCE_PROGRESS_DIAGNOSTIC || !presentationCertified || presentationStaleSince < 0L) return;
        long now = nanoTime.getAsLong();
        if (now - lastGuardedVetoReceiptNanos < 250_000_000L) return;
        lastGuardedVetoReceiptNanos = now;
        Metallum.LOGGER.info("GEOMETRY_REFLECTION_GUARDED_VETO phase={} guard_reason={} ready={} backing={} ready_identity={} compatible={} distinct={} frame={} source_proof={} outside_rim={} receiver_gain={} receiver_water_3x3_old_new={} old_origin={},{},{} next_origin={},{},{} camera={},{},{}",
                phase, "source-guards".equals(phase) ? guardedSourceVetoReason(backing) : "not-checked", next != null, backing != null, next != null && next == ready && backing == readyBackingSnapshot,
                next != null && backing != null && compatible(next) && compatible(backing),
                next != null && presentedSnapshot != null && next.geometryIdentity() != presentedSnapshot.geometryIdentity(),
                next != null && guardedFrameUsable(next), next != null && snapshotSourceProofCurrent(next),
                regionalUnsupportedOutsideRim.size(), next != null && presentedSnapshot != null && receiverCoverageImproves(presentedSnapshot,next),
                next == null || presentedSnapshot == null ? "n/a" : receiverWaterCoverage(presentedSnapshot,next),
                presentedSnapshot == null ? 0 : presentedSnapshot.targetOriginX(), presentedSnapshot == null ? 0 : presentedSnapshot.targetOriginY(),
                presentedSnapshot == null ? 0 : presentedSnapshot.targetOriginZ(), next == null ? 0 : next.targetOriginX(),
                next == null ? 0 : next.targetOriginY(), next == null ? 0 : next.targetOriginZ(),
                (int)Math.floor(cameraX)>>4, (int)Math.floor(cameraY)>>4, (int)Math.floor(cameraZ)>>4);
    }
    private String receiverWaterCoverage(Snapshot old, Snapshot next) {
        int cx=(int)Math.floor(cameraX)>>4, cz=(int)Math.floor(cameraZ)>>4;
        int cy=(int)Math.floor(cameraY-4.0)>>4, before=0, after=0, lost=0;
        for(int z=cz-1;z<=cz+1;z++)for(int x=cx-1;x<=cx+1;x++) {
            long key=SectionPos.asLong(x,cy,z);
            int a=snapshotCellForWorld(old,key), b=snapshotCellForWorld(next,key);
            boolean ak=a>=0&&old.targetKnownAt(a)&&old.packetView().targetCellFitsStorage(x,cy,z);
            boolean bk=b>=0&&next.targetKnownAt(b)&&next.packetView().targetCellFitsStorage(x,cy,z);
            if(ak)before++; if(bk)after++; if(ak&&!bk)lost++;
        }
        return before+"/"+after+"/lost:"+lost;
    }
    private String guardedSourceVetoReason(Snapshot backing) {
        if (!regionalUnsupportedOutsideRim.isEmpty()) return "unsupported-outside-rim";
        for (int c=0;c<GeometryReflectionRangeConfig.COVERAGE_CELLS;c++) {
            long key=SectionPos.asLong(backing.targetOriginX()+c%GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS,
                    backing.targetOriginY()+(c/GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS)%GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS,
                    backing.targetOriginZ()+c/(GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS*GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS));
            boolean known=backing.targetKnownAt(c); Candidate now=sections.get(key); float[][] chest=chestSections.get(key);
            boolean guard=known ? !retainedSourceProofCurrent(key,backing.cellSourceTasksUnsafe()[c],backing.cellSourceEpochsUnsafe()[c])
                    : now!=null&&now.valid()&&now.triangles().length>0 || chest!=null&&chest.length>0;
            if (guard && (regionalUnsupported.contains(key) || known&&!GeometryReflectionRegionalProtection.compactBounds(backing.cellGeometryBoundsAt(c))
                    || now!=null&&now.valid()&&!GeometryReflectionRegionalProtection.compactTriangles(now.triangles())
                    || chest!=null&&!GeometryReflectionRegionalProtection.compactTriangles(chest)))
                return "unsupported-cell:" + SectionPos.x(key) + "/" + SectionPos.y(key) + "/" + SectionPos.z(key);
        }
        return "guard-limit";
    }
    private boolean guardedBaseCurrent(Snapshot next, Snapshot backing) {
        return GeometryReflectionRuntime.profileMode()==GeometryReflectionRuntime.ProfileMode.FULL
                && presentationCertified && presentationStaleSince>=0L && presentedSnapshot!=null
                && next!=null && next==ready && next.generation()>=presentedGeneration
                && backing!=null && backing==readyBackingSnapshot
                && !next.overlapRebase() && compatible(next) && compatible(backing)
                && next.geometryIdentity()==backing.geometryIdentity()
                && next.targetOriginX()==backing.targetOriginX() && next.targetOriginY()==backing.targetOriginY()
                && next.targetOriginZ()==backing.targetOriginZ()
                && next.geometryIdentity()!=presentedSnapshot.geometryIdentity()
                && guardedFrameUsable(next) && snapshotSourceProofCurrent(next)
                && regionalUnsupportedOutsideRim.isEmpty() && receiverCoverageImproves(presentedSnapshot,next);
    }
    private boolean guardedFrameUsable(Snapshot snapshot) {
        if (snapshot==null || GeometryReflectionRuntime.profileMode()!=GeometryReflectionRuntime.ProfileMode.FULL
                || snapshot.overlapRebase() || !snapshotHasKnownCurrentOverlap(snapshot)) return false;
        int cx=(int)Math.floor(cameraX)>>4, cz=(int)Math.floor(cameraZ)>>4;
        // Keep the camera inside the finite new field with at least one horizontal section margin.
        return cx>=snapshot.targetOriginX()+1 && cx<snapshot.targetOriginX()+GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS-1
                && cz>=snapshot.targetOriginZ()+1 && cz<snapshot.targetOriginZ()+GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS-1;
    }
    private boolean receiverCoverageImproves(Snapshot old,Snapshot next) {
        int cx=(int)Math.floor(cameraX)>>4,cz=(int)Math.floor(cameraZ)>>4;
        int before=0,after=0;
        for(int z=cz-2;z<=cz+2;z++)for(int x=cx-2;x<=cx+2;x++)
            for(int y=originY;y<originY+GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS;y++) {
                long key=SectionPos.asLong(x,y,z);
                int a=snapshotCellForWorld(old,key),b=snapshotCellForWorld(next,key);
                boolean oldKnown=a>=0&&old.targetKnownAt(a)&&old.packetView().targetCellFitsStorage(x,y,z);
                boolean newKnown=b>=0&&next.targetKnownAt(b)&&next.packetView().targetCellFitsStorage(x,y,z);
                if(oldKnown)before++;if(newKnown)after++;
                // Never trade an already-known cell immediately below/at the camera for UNKNOWN.
                if(x==cx&&z==cz&&oldKnown&&!newKnown)return false;
            }
        return after>before;
    }
    /** Exact prospective counterpart of seedRegionalGuards; null refuses unsupported sources. */
    private List<Long> guardedSourceKeys(Snapshot backing) {
        if(!regionalUnsupportedOutsideRim.isEmpty())return null;
        List<Long> keys=new ArrayList<>();
        for(int c=0;c<GeometryReflectionRangeConfig.COVERAGE_CELLS;c++) {
            long key=SectionPos.asLong(backing.targetOriginX()+c%GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS,
                    backing.targetOriginY()+(c/GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS)%GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS,
                    backing.targetOriginZ()+c/(GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS*GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS));
            boolean known=backing.targetKnownAt(c);
            Candidate now=sections.get(key);float[][] chest=chestSections.get(key);
            boolean guard=known ? !retainedSourceProofCurrent(key,backing.cellSourceTasksUnsafe()[c],backing.cellSourceEpochsUnsafe()[c])
                    : now!=null&&now.valid()&&now.triangles().length>0 || chest!=null&&chest.length>0;
            if(!guard)continue;
            if(!GeometryReflectionRegionalProtection.intersectsBacking(backing,key))return null;
            if(regionalUnsupported.contains(key) || known&&!GeometryReflectionRegionalProtection.compactBounds(backing.cellGeometryBoundsAt(c))
                    || now!=null&&now.valid()&&!GeometryReflectionRegionalProtection.compactTriangles(now.triangles())
                    || chest!=null&&!GeometryReflectionRegionalProtection.compactTriangles(chest))return null;
            keys.add(key);
            if(keys.size()>GeometryReflectionRegionalProtection.MAX_GUARDS)return null;
        }
        // Carry existing outside-field guards into the staged plan; compact source bounds
        // are mandatory because the fixed 32-block boxes are the only GPU protection.
        for (long key : regionalGuards) {
            if (snapshotCellForWorld(backing,key)>=0 || !GeometryReflectionRegionalProtection.intersectsBacking(backing,key)) continue;
            int oldCell=presentedBackingSnapshot == null ? -1 : snapshotCellForWorld(presentedBackingSnapshot,key);
            Candidate now=sections.get(key); float[][] chest=chestSections.get(key);
            if (regionalUnsupported.contains(key)
                    || oldCell>=0 && presentedBackingSnapshot.targetKnownAt(oldCell)
                        && !GeometryReflectionRegionalProtection.compactBounds(presentedBackingSnapshot.cellGeometryBoundsAt(oldCell))
                    || now!=null && now.valid() && !GeometryReflectionRegionalProtection.compactTriangles(now.triangles())
                    || chest!=null && !GeometryReflectionRegionalProtection.compactTriangles(chest)) return null;
            keys.add(key);
            if(keys.size()>GeometryReflectionRegionalProtection.MAX_GUARDS)return null;
        }
        return keys;
    }
    private boolean canPublishReady(Snapshot snapshot) {
        // Camera-only rebases can also punch an internal UNKNOWN halo around an
        // outgoing source. Keep the ACK until a source rebuild certifies that overlap.
        if (presentationCertified && GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.FULL
                && !preservesPresentedKnownCoverage(snapshot)) return false;
        // This is a gate, not merely a throttle bypass. UNKNOWN is safe to trace but
        // cannot certify that a retained edited source has actually been replaced.
        if (presentationStaleSince >= 0L) return completeRetainedReplacement(snapshot);
        if (!presentationCertified) return true;
        if (partialTransitionActive)
            return lastPresentationAckNanos < 0L
                    || nanoTime.getAsLong() - lastPresentationAckNanos >= MIN_TRANSITION_PUBLISH_INTERVAL_NANOS;
        return settled();
    }
    private String replacementBlocker(Snapshot snapshot) {
        if (snapshot == null) return "no-packet";
        if (presentationCertified && GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.FULL
                && !preservesPresentedKnownCoverage(snapshot)) return "current-known-coverage-hole";
        if (presentationStaleSince < 0L) return "none";
        if (snapshot.overlapRebase()) return "overlap-rebase";
        if (presentedSnapshot == null) return "missing-ack-base";
        if (snapshot.geometryIdentity() == presentedSnapshot.geometryIdentity()
                && snapshot != exactRecertificationReady) return "same-geometry-recertification-required";
        if (!preservesPresentedSnapshotCoverage(snapshot)) return "retained-cell-coverage-hole";
        return "none";
    }
    /** Up to eight world-section keys that explain why a packet cannot replace the retained ACK. */
    private String replacementBlockerSections(Snapshot snapshot) {
        if (snapshot == null || presentedSnapshot == null) return "[]";
        Snapshot base = presentedSnapshot;
        StringBuilder keys = new StringBuilder("[");
        int emitted = 0;
        for (int cell = 0; cell < GeometryReflectionRangeConfig.COVERAGE_CELLS && emitted < 8; cell++) {
            if (!base.targetKnownAt(cell)) continue;
            long key = SectionPos.asLong(base.targetOriginX() + cell % GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS,
                    base.targetOriginY() + (cell / GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS)
                            % GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS,
                    base.targetOriginZ() + cell / (GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS
                            * GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS));
            int nextCell = snapshotCellForWorld(snapshot, key);
            if (nextCell < 0 || snapshot.targetKnownAt(nextCell)
                    && snapshot.packetView().targetCellFitsStorage(SectionPos.x(key), SectionPos.y(key), SectionPos.z(key))) continue;
            if (emitted++ > 0) keys.append(';');
            keys.append(SectionPos.x(key)).append('/').append(SectionPos.y(key)).append('/').append(SectionPos.z(key));
        }
        if (emitted == 0) return "[]";
        return keys.append(']').toString();
    }
    private boolean completeRetainedReplacement(Snapshot snapshot) {
        if (snapshot == null || snapshot.overlapRebase() || presentedSnapshot == null
                || snapshot.geometryIdentity() == presentedSnapshot.geometryIdentity()
                        && snapshot != exactRecertificationReady) return false;
        // The current GPU binding is still the last whole ACK with an empty display-only
        // guard plan. Do not switch it to a partial packet while any previously known
        // in-frame cell is absent: that would replace useful old hits with an unguarded hole.
        // Regional guards remain available after a safe current packet is ACKed.
        return preservesPresentedSnapshotCoverage(snapshot);
    }
    /** Without FULL regional guards, a dirty old cell stays a replacement obligation. */
    private boolean preservesPresentedSnapshotCoverage(Snapshot snapshot) {
        Snapshot base = presentedSnapshot;
        if (base == null) return false;
        for (int cell = 0; cell < GeometryReflectionRangeConfig.COVERAGE_CELLS; cell++) {
            if (!base.targetKnownAt(cell)) continue;
            long key = SectionPos.asLong(base.targetOriginX() + cell % GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS,
                    base.targetOriginY() + (cell / GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS)
                            % GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS,
                    base.targetOriginZ() + cell / (GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS
                            * GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS));
            int nextCell = snapshotCellForWorld(snapshot, key);
            if (nextCell >= 0 && (!snapshot.targetKnownAt(nextCell)
                    || !snapshot.packetView().targetCellFitsStorage(SectionPos.x(key), SectionPos.y(key), SectionPos.z(key))))
                return false;
        }
        return true;
    }
    /** Preserve every previously certified receiver/traversal cell inside the replacement domain. */
    private boolean preservesPresentedKnownCoverage(Snapshot snapshot) {
        for (int cell = presentedKnown.nextSetBit(0); cell >= 0; cell = presentedKnown.nextSetBit(cell + 1)) {
            long key = SectionPos.asLong(presentedOriginX + cell % GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS,
                    presentedOriginY + (cell / GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS)
                            % GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS,
                    presentedOriginZ + cell / (GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS
                            * GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS));
            int nextCell = snapshotCellForWorld(snapshot, key);
            // Sources outside the replacement frame cannot contribute a hit to it.
            if (nextCell >= 0 && (!snapshot.targetKnownAt(nextCell)
                    || !snapshot.packetView().targetCellFitsStorage(SectionPos.x(key), SectionPos.y(key), SectionPos.z(key)))) return false;
        }
        return true; // All known cells' current tasks/epochs are checked by the publication predicate.
    }
    /** A safe overlap ACK may mask a changed cell, but must then rebuild accepted current sources. */
    private boolean hasCurrentAcceptedSourceOmitted(Snapshot snapshot) {
        if (snapshot == null) return false;
        long[] packetTasks = snapshot.cellSourceTasksUnsafe();
        long[] packetEpochs = snapshot.cellSourceEpochsUnsafe();
        for (var entry : sections.entrySet()) {
            long key = entry.getKey();
            Candidate candidate = entry.getValue();
            if (!contains(key) || candidate == null || !candidate.valid()) continue;
            long taskId = candidate.stamp().task();
            long epoch = sourceEpochs.getOrDefault(key, 0L);
            if (!sourceCellProofCurrent(key, taskId, epoch)) continue;
            int cell = snapshotCellForWorld(snapshot, key);
            if (cell < 0) continue;
            if (cell >= packetTasks.length || cell >= packetEpochs.length
                    || !snapshot.targetKnownAt(cell)
                    || packetTasks[cell] != taskId || packetEpochs[cell] != epoch) return true;
        }
        return false;
    }
    /** True only when each omitted live source safely upgrades old known-AIR coverage. */
    private boolean hasOnlyCurrentAirUpgradesOmitted(Snapshot snapshot) {
        if (snapshot == null || !snapshotTargetsCurrentOrigin(snapshot)) return false;
        long[] packetTasks = snapshot.cellSourceTasksUnsafe();
        long[] packetEpochs = snapshot.cellSourceEpochsUnsafe();
        boolean omittedUpgrade = false;
        for (var entry : sections.long2ObjectEntrySet()) {
            long key = entry.getLongKey();
            Candidate candidate = entry.getValue();
            if (!contains(key) || candidate == null || !candidate.valid() || candidate.triangles().length == 0
                    || candidate.stamp().sourceIdentity() == null) continue;
            long taskId = candidate.stamp().task();
            long epoch = sourceEpochs.getOrDefault(key, 0L);
            if (!sourceCellProofCurrent(key, taskId, epoch)) continue;
            int cell = GeometryReflectionRangeConfig.cellIndex(SectionPos.x(key) - originX,
                    SectionPos.y(key) - originY, SectionPos.z(key) - originZ);
            boolean packetHasCurrentSource = cell < packetTasks.length && cell < packetEpochs.length
                    && snapshot.targetKnownAt(cell) && packetTasks[cell] == taskId && packetEpochs[cell] == epoch;
            if (packetHasCurrentSource) continue;
            if (!knownPresented(world, key) || !knownAirPresented(world, key)) return false;
            omittedUpgrade = true;
        }
        return omittedUpgrade;
    }
    private boolean settled() {
        if (!originValid || !pendingSince.isEmpty() || !dirtySince.isEmpty()) return false;
        for (int z = 0; z < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; z++)
            for (int y = 0; y < GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS; y++)
                for (int x = 0; x < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; x++) {
            long key = SectionPos.asLong(originX + x, originY + y, originZ + z);
            if (!latest.containsKey(key) && !unavailableSince.containsKey(key)) return false;
            if (chestSourcesEnabled && !chestSections.containsKey(key)) return false;
        }
        return true; // Complete classification, not a promise that every field cell is known geometry.
    }
    private boolean compatible(Snapshot snapshot) {
        return snapshot != null && GeometryReflectionRuntime.sourceActive() && snapshot.world() == world
                && snapshot.atlas() == atlas && snapshot.generation() >= hardFloor;
    }
    private boolean snapshotTargetsCurrentOrigin(Snapshot snapshot) {
        return snapshot != null && snapshot.targetOriginX() == originX
                && snapshot.targetOriginY() == originY && snapshot.targetOriginZ() == originZ;
    }
    // Package-local so the CPU coverage oracle exercises the exact publication predicate.
    boolean snapshotFrameUsable(Snapshot snapshot) {
        if (snapshot == null) return false;
        if (GeometryReflectionRuntime.profileMode() != GeometryReflectionRuntime.ProfileMode.FULL
                || snapshot.overlapRebase())
            return snapshotTargetsCurrentOrigin(snapshot)
                    && !snapshot.packetView().needsStorageRefresh(originX, originY, originZ);
        // Startup and current-frame additive census may still have UNKNOWN cells.
        if (snapshotTargetsCurrentOrigin(snapshot)
                && snapshot.storageOriginX() == snapshot.targetOriginX()
                && snapshot.storageOriginY() == snapshot.targetOriginY()
                && snapshot.storageOriginZ() == snapshot.targetOriginZ()) return true;
        // Rays begin at receivers, not at the camera. A camera in UNKNOWN air or
        // outside the saved storage does not revoke a known receiver inside it.
        // Require useful known overlap with the current field, without expanding
        // coverage, and preserve every prior known cell in the replacement domain.
        return snapshotHasKnownCurrentOverlap(snapshot) && preservesPresentedKnownCoverage(snapshot);
    }
    private boolean snapshotHasKnownCurrentOverlap(Snapshot snapshot) {
        int width = GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS;
        int height = GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS;
        for (int cell = 0; cell < GeometryReflectionRangeConfig.COVERAGE_CELLS; cell++) {
            if (!snapshot.targetKnownAt(cell)) continue;
            long x = (long)snapshot.targetOriginX() + cell % width;
            long y = (long)snapshot.targetOriginY() + (cell / width) % height;
            long z = (long)snapshot.targetOriginZ() + cell / (width * height);
            if (x >= originX && x < (long)originX + width
                    && y >= originY && y < (long)originY + height
                    && z >= originZ && z < (long)originZ + width
                    && snapshot.packetView().targetCellFitsStorage((int)x, (int)y, (int)z)) return true;
        }
        return false;
    }
    private boolean snapshotSourceProofCurrent(Snapshot snapshot) {
        long[] tasks = snapshot.cellSourceTasksUnsafe(), epochs = snapshot.cellSourceEpochsUnsafe();
        int sx = snapshot.targetOriginX(), sy = snapshot.targetOriginY(), sz = snapshot.targetOriginZ();
        for (int cell = 0; cell < GeometryReflectionRangeConfig.COVERAGE_CELLS; cell++) {
            int x = cell % GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS;
            int y = (cell / GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS) % GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS;
            int z = cell / (GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS * GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS);
            long key = SectionPos.asLong(sx + x, sy + y, sz + z);
            // UNKNOWN carries no hit authority. A new source for that cell cannot invalidate
            // this immutable tree's already-proven known cells; stale tree sources had their
            // entire protrusion halo masked when the packet was reconciled.
            if (!snapshot.targetKnownAt(cell)) continue;
            long sourceTask = tasks[cell];
            if (!retainedSourceProofCurrent(key, sourceTask, epochs[cell])
                    || (chestSourcesEnabled && (!chestSections.containsKey(key) || chestSections.get(key) == null))) return false;
        }
        return true;
    }
    private void retainSnapshotEpochs(Snapshot snapshot) {
        // An ACK may follow additive UNKNOWN-cell admissions. Never roll their epochs back
        // to the worker's older census. The current field plus the new ACK base are bounded.
        pruneSourceEpochs();
    }
    private void validateMode() {
        if (!GeometryReflectionRuntime.sourceActive()) {
            if (originValid || ready != null || presentedGeneration >= 0) suspend();
            return;
        }
    }
    private boolean contains(long key) {
        return originValid && SectionPos.x(key) >= originX && SectionPos.x(key) < originX + GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS
                && SectionPos.y(key) >= originY && SectionPos.y(key) < originY + GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS
                && SectionPos.z(key) >= originZ && SectionPos.z(key) < originZ + GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS;
    }
    private void dirty() {
        cachedGuardedPublication = null;
        generation++;
        if (ready != null && ready.generation() != generation
                && (GeometryReflectionRuntime.profileMode() != GeometryReflectionRuntime.ProfileMode.FULL
                        || !compatible(ready) || !(snapshotFrameUsable(ready) || guardedFrameUsable(ready))
                        || !snapshotSourceProofCurrent(ready))) {
            Snapshot raw = readyBackingSnapshot;
            boolean recover = GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.FULL
                    && compatible(ready) && raw != null && compatible(raw) && !ready.overlapRebase()
                    && ready.geometryIdentity() == raw.geometryIdentity()
                    && (snapshotFrameUsable(ready) || guardedFrameUsable(ready))
                    && !snapshotSourceProofCurrent(ready);
            setReady(null);
            if (recover) { recoverableGuardedBacking = raw; recoveryAttemptGeneration = Long.MIN_VALUE; }
        }
        if (presentationCertified) partialTransitionActive = true;
        validateMode();
        status = presentationStaleSince >= 0L ? "TRANSITION_RETAINED_PRESENTATION"
                : presentationCertified ? "RETAINED_CERTIFIED_COVERAGE" : "PENDING";
    }
    /** Keep the submitted immutable packet through a local transition until its replacement is ACKed. */
    private void retainPresentationForTransition(String trigger, long key) {
        partialTransitionActive = true;
        if (presentationCertified) {
            presentedSourceAuthorityCurrent = false;
            if (presentationStaleSince < 0L) {
                presentationStaleSince = nanoTime.getAsLong();
                Metallum.LOGGER.info("GEOMETRY_REFLECTION_STALE_HOLD state=start stale_age_ms=0 trigger={} section={},{},{} generation={} presented_generation={} world_identity={} atlas={}",
                        trigger, SectionPos.x(key), SectionPos.y(key), SectionPos.z(key), generation, presentedGeneration,
                        System.identityHashCode(presentedWorld), presentedAtlas);
            }
            // Keep the last whole ACKed packet visible while the source builder prepares a
            // replacement. Per-cell rebase would publish a partial UNKNOWN hole too early.
            rebaseRequested = false;
            attemptedGeneration = -1L;
        }
    }
    /** Camera-only scroll preserves the immutable ACK base without starting the source-staleness TTL. */
    private void retainPresentationForCameraTransition() {
        partialTransitionActive = true;
        if(GeometryReflectionRuntime.profileMode()==GeometryReflectionRuntime.ProfileMode.FULL&&presentedBackingSnapshot!=null) {
            rebaseRequested=false;attemptedGeneration=-1L;return; // Reanchor with real sources; no lossy metadata rebase.
        }
        if (presentationStaleSince < 0L && presentationCertified && presentedSnapshot != null) {
            rebaseRequested = true;
            attemptedGeneration = -1L;
        }
    }
    private void addRegionalGuard(long key) {
        if (GeometryReflectionRuntime.profileMode()!=GeometryReflectionRuntime.ProfileMode.FULL
                || !presentationCertified || presentedSnapshot==null || presentedBackingSnapshot==null) return;
        if (!GeometryReflectionRegionalProtection.intersectsBacking(presentedBackingSnapshot,key)) {
            // The compact-cell BVH cannot bound a noncompact source beyond its fixed rim.
            // Keep an independent veto until a current whole-source packet knows this key.
            if (regionalUnsupported.contains(key)&&regionalUnsupportedOutsideRim.add(key)) {
                cachedGuardedPublication = null; regionalRevision++;regionalPlan=null;presentedSourceAuthorityCurrent=false;
            }
            return;
        }
        if(regionalGuards.add(key)){cachedGuardedPublication=null;regionalRevision++;regionalPlan=null;presentedSourceAuthorityCurrent=false;}
        int c=snapshotCellForWorld(presentedSnapshot,key);
        if(c>=0){presentedKnown.clear(c);presentedAir.clear(c);}
    }
    private void seedRegionalGuards() {
        Snapshot b=presentedBackingSnapshot;if(b==null)return;
        for(int c=0;c<GeometryReflectionRangeConfig.COVERAGE_CELLS;c++) {
            long key=SectionPos.asLong(b.targetOriginX()+c%GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS,
                    b.targetOriginY()+(c/GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS)%GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS,
                    b.targetOriginZ()+c/(GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS*GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS));
            if(b.targetKnownAt(c) && !retainedSourceProofCurrent(key,b.cellSourceTasksUnsafe()[c],b.cellSourceEpochsUnsafe()[c])) addRegionalGuard(key);
            else if(!b.targetKnownAt(c)) {
                Candidate now=sections.get(key);
                float[][] chest=chestSections.get(key);
                if(now!=null&&now.valid()&&now.triangles().length>0 || chest!=null&&chest.length>0) addRegionalGuard(key);
            }
        }
    }
    private GeometryReflectionRegionalProtection buildRegionalProtection(Snapshot backing, long revision,
            List<Long> keys, boolean supported) {
        Map<Long, GeometryReflectionRegionalProtection.ExactGuard> exact = new HashMap<>();
        if (supported) for (long key : keys) {
            int cell = snapshotCellForWorld(backing, key);
            // A known backing may contain old triangles. Its guard must still enclose them.
            if (cell < 0 || backing.targetKnownAt(cell)) continue;
            Candidate source = sections.get(key);
            float[][] chests = chestSections.get(key);
            if (!exactGuardSourceCurrent(key, source, chests)) continue;
            var bounds = new GeometryReflectionCellBounds.Builder();
            for (float[] triangle : source.triangles()) bounds.include(triangle, 0f, 0f, 0f);
            for (float[] triangle : chests) bounds.include(triangle, 0f, 0f, 0f);
            GeometryReflectionCellBounds occupied = bounds.build();
            if (GeometryReflectionRegionalProtection.compactBounds(occupied) && !occupied.empty())
                exact.put(key, new GeometryReflectionRegionalProtection.ExactGuard(source, chests, occupied));
        }
        return new GeometryReflectionRegionalProtection(backing, revision, keys, supported, false, exact);
    }
    private boolean exactGuardSourceCurrent(long key, Candidate source, float[][] chests) {
        // The ordinary FULL path binds model geometry independently of the terrain and chest sources.
        return GeometryReflectionDynamicModels.active()
                && source != null && source.valid() && sections.get(key) == source && source.stamp().key() == key
                && chestSourcesEnabled && chestAtlasAvailable && chests != null && chestSections.get(key) == chests
                && contains(key) && !dirtySince.containsKey(key) && !unavailableSince.containsKey(key)
                && retainedSourceProofCurrent(key, source.stamp().task(), source.stamp().sourceEpoch());
    }
    private boolean exactGuardsCurrent(GeometryReflectionRegionalProtection plan) {
        for (var entry : plan.exactGuards().entrySet()) {
            var guard = entry.getValue();
            if (!exactGuardSourceCurrent(entry.getKey(), guard.source(), guard.chests())) return false;
        }
        return true;
    }
    public synchronized GeometryReflectionRegionalProtection regionalProtection(long uploadedGeneration) {
        validateMode();
        if(!presentationCertified||presentedGeneration!=uploadedGeneration||presentedBackingSnapshot==null
                ||!compatible(presentedBackingSnapshot))return null;
        if (staleVisualAllowedAt(nanoTime.getAsLong())) {
            if (regionalPlan == null || !regionalPlan.displayOnlyStale()
                    || regionalPlan.revision() != regionalRevision) {
                regionalPlan = new GeometryReflectionRegionalProtection(presentedBackingSnapshot,
                        regionalRevision, List.of(), true, true);
            }
            return regionalPlan;
        }
        if (regionalPlan != null && !exactGuardsCurrent(regionalPlan)) {
            // The keys can stay identical while a new owner, epoch or mesh changes an extent.
            cachedGuardedPublication = null;
            regionalPlan = null;
            regionalRevision++;
        }
        if(regionalPlan==null) {
            seedRegionalGuards();
            boolean supported=regionalUnsupportedOutsideRim.isEmpty();
            for(long key:regionalGuards) {
                if(regionalUnsupported.contains(key)){supported=false;break;}
                int c=snapshotCellForWorld(presentedBackingSnapshot,key);
                if(c>=0&&presentedBackingSnapshot.targetKnownAt(c)
                        &&!GeometryReflectionRegionalProtection.compactBounds(presentedBackingSnapshot.cellGeometryBoundsAt(c))) {
                    supported=false;break;
                }
            }
            regionalPlan=buildRegionalProtection(presentedBackingSnapshot,regionalRevision,
                    new ArrayList<>(regionalGuards),supported);
        }
        return regionalPlan;
    }
    /** Co-validate the immutable guard plan and the model-layer decision under the scene lock. */
    public synchronized boolean regionalModelDecisionCurrent(GeometryReflectionRegionalProtection plan,
            long uploadedGeneration, int modelSuppressionMask) {
        return plan != null && plan == regionalPlan && plan.supported()
                && plan.revision() == regionalRevision && presentedGeneration == uploadedGeneration
                && presentationCertified && compatible(presentedBackingSnapshot)
                && exactGuardsCurrent(plan)
                && presentedModelSuppressionMask(uploadedGeneration) == modelSuppressionMask;
    }
    public synchronized boolean acknowledgeRegionalProtection(GeometryReflectionRegionalProtection plan,
            long uploadedGeneration, int modelSuppressionMask) {
        return regionalModelDecisionCurrent(plan, uploadedGeneration, modelSuppressionMask)
                && acknowledgeRegionalProtection(plan, uploadedGeneration);
    }
    /** Post-copy regional ACK. Masked owners may churn only inside their fixed conservative volume. */
    public synchronized boolean acknowledgeRegionalProtection(GeometryReflectionRegionalProtection plan,long uploadedGeneration) {
        if(plan==null||plan!=regionalPlan||!plan.supported()||plan.revision()!=regionalRevision
                ||plan.backing()!=presentedBackingSnapshot||presentedGeneration!=uploadedGeneration
                ||!presentationCertified||!compatible(presentedBackingSnapshot)||!exactGuardsCurrent(plan))return false;
        if (plan.displayOnlyStale()) {
            // This ACK only confirms the empty mask needed to show the immutable old GPU
            // packet. It cannot restore freshness or change the source proof.
            return !presentedSourceAuthorityCurrent && staleVisualAllowedAt(nanoTime.getAsLong());
        }
        seedRegionalGuards();
        if(plan.revision()!=regionalRevision||presentedKnown.isEmpty())return false;
        for(int c=presentedKnown.nextSetBit(0);c>=0;c=presentedKnown.nextSetBit(c+1)) {
            long key=SectionPos.asLong(presentedOriginX+c%GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS,
                    presentedOriginY+(c/GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS)%GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS,
                    presentedOriginZ+c/(GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS*GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS));
            int root=snapshotCellForWorld(presentedBackingSnapshot,key);
            if(root<0||!retainedSourceProofCurrent(key,presentedBackingSnapshot.cellSourceTasksUnsafe()[root],
                    presentedBackingSnapshot.cellSourceEpochsUnsafe()[root]))return false;
        }
        regionalAcknowledgedRevision=regionalRevision;presentedSourceAuthorityCurrent=true;
        presentationStaleSince=-1L;
        return true;
    }
    private Snapshot regionalSourceView(Snapshot b) {
        boolean[] known=b.packetView().targetKnownCopy();BitSet air=b.knownAir();
        long[] tasks=b.cellSourceTasks(),epochs=b.cellSourceEpochs();int count=0;
        for(int c=0;c<known.length;c++)if(known[c]) {
            long key=SectionPos.asLong(b.targetOriginX()+c%GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS,
                    b.targetOriginY()+(c/GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS)%GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS,
                    b.targetOriginZ()+c/(GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS*GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS));
            if(!retainedSourceProofCurrent(key,tasks[c],epochs[c])) {known[c]=false;air.clear(c);tasks[c]=0;}
            else count++;
        }
        if(count==0)return null;
        var view=new GeometryReflectionPacketView(b.geometryIdentity(),b.storageOriginX(),b.storageOriginY(),b.storageOriginZ(),
                b.targetOriginX(),b.targetOriginY(),b.targetOriginZ(),GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS,
                GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS,known);
        return new Snapshot(b.generation(),b.world(),b.atlas(),b.packedForScene(),b.queuedNanos(),air,
                b.sourceTriangles(),b.outputTriangles(),b.coarsenedQuads(),b.mergedQuads(),count,
                knownMaskDigest(known,b.targetOriginX(),b.targetOriginY(),b.targetOriginZ()),b.sourceGeometrySha256(),
                b.farVoxelProxyStats(),tasks,epochs,false,0,0,b.targetOriginX(),b.targetOriginY(),b.targetOriginZ(),view,
                b.cellContentSignaturesUnsafe(),b.cellGeometryBoundsUnsafe(),b.cellOwnerIdentityHashesUnsafe(),
                b.modelTextureId(), b.modelMaterials());
    }
    /** Retain the last compatible ACK packet until a current replacement is ACKed. */
    private boolean invalidatePresented(Object identity, long key) {
        if (!knownPresented(identity, key)) return false;
        retainPresentationForTransition("source-invalidation", key);
        noteTransition("source-invalidation");
        return true;
    }
    private void rememberBackingRecapture(long key, SourceMutationCause cause) {
        if (cause != SourceMutationCause.BLOCK_MUTATION && cause != SourceMutationCause.MESH_INPUT_MUTATION) {
            backingRecaptures.remove(key);
            return;
        }
        Snapshot backing = presentedBackingSnapshot;
        if (backing == null || !compatible(backing)) return;
        int cell = snapshotCellForWorld(backing, key);
        if (cell < 0 || !backing.targetKnownAt(cell)) return;
        AcceptedSource source = acceptedSources.get(key);
        if (source != null && source.task() == backing.cellSourceTasksUnsafe()[cell]
                && source.epoch() == backing.cellSourceEpochsUnsafe()[cell]
                && retainedSourceProofCurrent(key, source.task(), source.epoch()))
            backingRecaptures.put(key, new BackingRecapture(backing, source, chestSourcesEnabled, chestSections.get(key)));
        // Repeated neighborhood forwards may precede one capture; keep only this same ACK recipe.
        BackingRecapture recipe = backingRecaptures.get(key);
        if (recipe != null && recipe.backing() != backing) backingRecaptures.remove(key);
    }
    /** Fresh complete output may certify identical ACK bytes at a new epoch, without rebuilding its BVH.
     * Every known backing cell must be current. Changed positions, UV/alpha, light, tint, provenance,
     * owner, chest source, unavailable output or a hard barrier keeps the ordinary guard/rebuild path.
     */
    private void recertifyExactBacking() {
        Snapshot backing = presentedBackingSnapshot;
        if (GeometryReflectionRuntime.profileMode() != GeometryReflectionRuntime.ProfileMode.FULL
                || backing == null || !compatible(backing) || backingRecaptures.isEmpty()) return;
        boolean changed = false;
        for (int cell = 0; cell < GeometryReflectionRangeConfig.COVERAGE_CELLS; cell++) {
            if (!backing.targetKnownAt(cell)) continue;
            long key = SectionPos.asLong(backing.targetOriginX() + cell % GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS,
                    backing.targetOriginY() + cell / GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS % GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS,
                    backing.targetOriginZ() + cell / (GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS * GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS));
            if (retainedSourceProofCurrent(key, backing.cellSourceTasksUnsafe()[cell], backing.cellSourceEpochsUnsafe()[cell])) continue;
            BackingRecapture recipe = backingRecaptures.get(key);
            Candidate candidate = sections.get(key);
            if (recipe == null || recipe.backing() != backing || candidate == null
                    || candidate.stamp().sourceIdentity() == null
                    || !sourceCellProofCurrent(key, candidate.stamp().task(), candidate.stamp().sourceEpoch())
                    || recipe.source().sectionOwner() != candidate.stamp().sectionOwner()
                    || !recipe.source().contentSignature().equals(candidate.contentSignature())
                    || recipe.chests() != chestSourcesEnabled
                    || chestSourcesEnabled && (recipe.chest() == null || !chestAtlasAvailable
                            || recipe.chest() != chestSections.get(key))
                    || regionalUnsupported.contains(key)) return;
            changed = true;
        }
        if (!changed) return;
        long[] tasks = backing.cellSourceTasks(), epochs = backing.cellSourceEpochs();
        for (int cell = 0; cell < GeometryReflectionRangeConfig.COVERAGE_CELLS; cell++) if (backing.targetKnownAt(cell)) {
            long key = SectionPos.asLong(backing.targetOriginX() + cell % GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS,
                    backing.targetOriginY() + cell / GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS % GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS,
                    backing.targetOriginZ() + cell / (GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS * GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS));
            AcceptedSource source = acceptedSources.get(key);
            tasks[cell] = source.task(); epochs[cell] = source.epoch();
        }
        Snapshot recertified = new Snapshot(generation, world, atlas, backing.packedForScene(), nanoTime.getAsLong(),
                backing.knownAir(), backing.sourceTriangles(), backing.outputTriangles(), backing.coarsenedQuads(), backing.mergedQuads(),
                backing.knownCellCount(), backing.knownMaskSha256(), backing.sourceGeometrySha256(), backing.farVoxelProxyStats(),
                tasks, epochs, false, 0, 0, backing.targetOriginX(), backing.targetOriginY(), backing.targetOriginZ(),
                new GeometryReflectionPacketView(backing.geometryIdentity(), backing.storageOriginX(), backing.storageOriginY(),
                        backing.storageOriginZ(), backing.targetOriginX(), backing.targetOriginY(), backing.targetOriginZ(),
                        GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS, GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS,
                        backing.packetView().targetKnownCopy()),
                backing.cellContentSignaturesUnsafe(), backing.cellGeometryBoundsUnsafe(), backing.cellOwnerIdentityHashesUnsafe(),
                backing.modelTextureId(), backing.modelMaterials());
        if (!snapshotSourceProofCurrent(recertified) || !snapshotFrameUsable(recertified)) return;
        setReady(recertified); readyBackingSnapshot = recertified; exactRecertificationReady = recertified;
        noteTransition("exact-payload-recertification");
        if (GeometryReflectionTraceDiagnostic.ENABLED) Metallum.LOGGER.info(
                "REFLECTION_IMAGE_EXACT_RECERTIFICATION phase={} frame={} generation={} backing_generation={} same_geometry=true",
                GeometryReflectionTraceDiagnostic.phase, GeometryReflectionTraceDiagnostic.frame, generation, backing.generation());
    }
    /** Track mutations only for the bounded active field and last ACK packet. */
    private void recordSourceMutation(Object identity, long key) {
        recordSourceMutation(identity, key, SourceMutationCause.UNCLASSIFIED);
    }
    private void recordSourceMutation(Object identity, long key, SourceMutationCause cause) {
        if (identity != world || !retainedSourceCell(key)) return;
        if (GeometryReflectionTraceDiagnostic.ENABLED && SectionPos.x(key) >= 13 && SectionPos.x(key) <= 16
                && SectionPos.y(key) >= 3 && SectionPos.y(key) <= 5 && SectionPos.z(key) >= 8 && SectionPos.z(key) <= 10
                && reflectionImageMutationSites.size() < 32) {
            String site = StackWalker.getInstance().walk(frames -> frames
                    .filter(f -> !f.getClassName().equals(GeometryReflectionScene.class.getName()))
                    .limit(8).map(f -> f.getClassName() + "." + f.getMethodName()).collect(java.util.stream.Collectors.joining("<-")));
            if (reflectionImageMutationSites.add(GeometryReflectionTraceDiagnostic.phase + ":" + cause + ":" + site)) Metallum.LOGGER.info(
                    "REFLECTION_IMAGE_SOURCE_MUTATION phase={} frame={} section={},{},{} cause={} site={}",
                    GeometryReflectionTraceDiagnostic.phase, GeometryReflectionTraceDiagnostic.frame,
                    SectionPos.x(key), SectionPos.y(key), SectionPos.z(key), cause, site);
        }
        if (knownPresented(identity, key)) {
            // Source authority is revoked immediately; the immutable last-ACKed bytes
            // remain display-only until a current packet replaces them.
            retainPresentationForTransition("source-mutation-" + cause, key);
        }
        rememberBackingRecapture(key, cause);
        addRegionalGuard(key);
        sourceEpochs.put(key, ++sourceEpochClock);
        sourceMutationCauses.put(key, cause == null ? SourceMutationCause.UNCLASSIFIED : cause);
        acceptedSources.remove(key);
        if (cause == SourceMutationCause.TASK_ONLY_EPOCH_DRIFT) logTaskOnlySchedulerCallsite(identity, key);
    }
    /** Stack attribution is opt-in, deduplicated, and never participates in source authority. */
    private void logTaskOnlySchedulerCallsite(Object identity, long key) {
        if (!TASK_ONLY_CALLSITE_DIAGNOSTIC) return;
        String site = taskOnlySchedulerCallsite();
        if (taskOnlyDiagnosticCallsites.contains(site)) return;
        if (taskOnlyDiagnosticCallsites.size() >= TASK_ONLY_CALLSITE_DIAGNOSTIC_MAX) {
            if (!taskOnlyDiagnosticLimitLogged) {
                taskOnlyDiagnosticLimitLogged = true;
                Metallum.LOGGER.info("GEOMETRY_REFLECTION_TASK_ONLY_CALLSITE_LIMIT max_sites={}",
                        TASK_ONLY_CALLSITE_DIAGNOSTIC_MAX);
            }
            return;
        }
        taskOnlyDiagnosticCallsites.add(site);
        Metallum.LOGGER.info("GEOMETRY_REFLECTION_TASK_ONLY_CALLSITE cause={} world_identity={} key={} source_epoch={} site={}",
                SourceMutationCause.TASK_ONLY_EPOCH_DRIFT, System.identityHashCode(identity), key,
                sourceEpochs.getOrDefault(key, 0L), site);
    }
    private String taskOnlySchedulerCallsite() {
        return StackWalker.getInstance().walk(frames -> {
            List<StackWalker.StackFrame> trace = frames.toList();
            for (int index = 0; index < trace.size(); index++) {
                StackWalker.StackFrame frame = trace.get(index);
                if (!frame.getClassName().equals(terrainSchedulerClass)
                        || !(frame.getMethodName().equals("scheduleRebuild")
                                || frame.getMethodName().equals("createRebuildTask"))) continue;
                String caller = index + 1 < trace.size()
                        ? formatSchedulerFrame(trace.get(index + 1)) : "unknown";
                return formatSchedulerFrame(frame) + "<-" + caller;
            }
            return trace.stream()
                    .filter(frame -> !frame.getClassName().equals(GeometryReflectionScene.class.getName()))
                    .limit(4).map(GeometryReflectionScene::formatSchedulerFrame)
                    .collect(java.util.stream.Collectors.joining("<-"));
        });
    }
    private static String formatSchedulerFrame(StackWalker.StackFrame frame) {
        return frame.getClassName() + "#" + frame.getMethodName() + ":" + frame.getLineNumber();
    }
    private void pruneSourceEpochs() {
        sourceEpochs.keySet().removeIf((java.util.function.LongPredicate) key -> !retainedSourceCell(key));
        acceptedSources.keySet().removeIf((java.util.function.LongPredicate) key -> !retainedSourceCell(key));
        for (long key : new ArrayList<>(sections.keySet()))
            if (!retainedSourceCell(key)) release(sections.remove(key));
        chestSections.keySet().removeIf((java.util.function.LongPredicate) key -> !retainedSourceCell(key));
        sourceMutationCauses.keySet().removeIf(key -> !sourceEpochs.containsKey(key));
    }
    private boolean retainedSourceCell(long key) {
        return contains(key) || knownPresented(world, key)
                || (presentedBackingSnapshot != null && compatible(presentedBackingSnapshot)
                        && GeometryReflectionRegionalProtection.intersectsBacking(presentedBackingSnapshot,key))
                || (compatible(ready) && snapshotCellForWorld(ready, key) >= 0)
                || (sourceBuildWorld != null && sourceBuildWorld == world && sourceBuildAtlas == atlas
                        && insideSourceFrame(key, sourceBuildX, sourceBuildY, sourceBuildZ));
    }
    private static boolean insideSourceFrame(long key, int x, int y, int z) {
        return SectionPos.x(key) >= x && SectionPos.x(key) < x + GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS
                && SectionPos.y(key) >= y && SectionPos.y(key) < y + GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS
                && SectionPos.z(key) >= z && SectionPos.z(key) < z + GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS;
    }
    private void noteTransition(String reason) {
        transitionRevision++;
        transitionReason = reason;
    }
    /** Cheap per-bind revision check; the formatted diagnostic is built only on transitions. */
    public synchronized long transitionRevision() { return transitionRevision; }
    public synchronized String transitionTelemetry() {
        long staleNanos = presentationStaleSince >= 0L
                ? Math.max(0L, nanoTime.getAsLong() - presentationStaleSince) : -1L;
        long staleMs = staleNanos < 0L ? 0L : staleNanos / 1_000_000L;
        boolean sameAuthority = GeometryReflectionRuntime.sourceActive() && presentationCertified
                && presentedWorld == world && presentedAtlas == atlas && presentedGeneration >= hardFloor;
        boolean sourceAuthorityCurrent = sameAuthority && presentedSourceAuthorityCurrent;
        boolean staleVisualAllowed = sameAuthority && !presentedSourceAuthorityCurrent
                && staleVisualAllowedAt(nanoTime.getAsLong());
        return "reason=" + transitionReason + " target_origin=" + originX + "," + originY + "," + originZ
                + " presented_origin=" + presentedOriginX + "," + presentedOriginY + "," + presentedOriginZ
                + " generation=" + generation + " presented_generation=" + presentedGeneration
                + " hard_reason=" + hardInvalidationReason.diagnosticName() + " hard_reason_revision=" + hardInvalidationRevision
                + " stale_ms=" + staleMs + " source_authority_current=" + sourceAuthorityCurrent
                + " stale_visual_allowed=" + staleVisualAllowed + " rebase_requested=" + rebaseRequested
                + " rebase_in_flight=" + rebaseInFlight + " certified=" + presentationCertified;
    }
    private boolean knownPresented(Object identity, long key) {
        if (!presentationCertified || identity != presentedWorld || identity != world || presentedAtlas != atlas) return false;
        int x = SectionPos.x(key) - presentedOriginX, y = SectionPos.y(key) - presentedOriginY,
                z = SectionPos.z(key) - presentedOriginZ;
        if (x < 0 || x >= GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS
                || y < 0 || y >= GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS
                || z < 0 || z >= GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS
                || !presentedKnown.get(GeometryReflectionRangeConfig.cellIndex(x, y, z))) return false;
        return true;
    }
    /** A real source mutation must have advanced the current section beyond its exact ACK epoch. */
    private boolean sourceEpochChangedSincePresented(Object identity, long key) {
        if (!knownPresented(identity, key) || presentedSnapshot == null) return false;
        int x = SectionPos.x(key) - presentedOriginX, y = SectionPos.y(key) - presentedOriginY,
                z = SectionPos.z(key) - presentedOriginZ;
        int cell = GeometryReflectionRangeConfig.cellIndex(x, y, z);
        long[] acknowledgedEpochs = presentedSnapshot.cellSourceEpochsUnsafe();
        return cell < acknowledgedEpochs.length
                && sourceEpochs.getOrDefault(key, 0L) != acknowledgedEpochs[cell];
    }
    /** Retention may preserve only an old zero-geometry cell, never replace old solid/chest truth with a fresh AIR guess. */
    private boolean knownAirPresented(Object identity, long key) {
        if (!knownPresented(identity, key)) return false;
        int cell = GeometryReflectionRangeConfig.cellIndex(SectionPos.x(key) - presentedOriginX,
                SectionPos.y(key) - presentedOriginY, SectionPos.z(key) - presentedOriginZ);
        return presentedAir.get(cell);
    }
    private void clearPresentation() {
        clearPresentation(false);
    }
    private void clearPresentation(boolean preserveTerrainProvenance) {
        presentedWorld = null; presentedAtlas = 0; presentedGeneration = -1;
        presentedSnapshot = null; presentedBackingSnapshot=null; readyBackingSnapshot=null; cachedGuardedPublication=null; recoverableGuardedBacking=null;
        backingRecaptures.clear(); exactRecertificationReady = null;
        regionalGuards.clear(); regionalUnsupported.clear(); regionalUnsupportedOutsideRim.clear(); regionalPlan=null; regionalRevision++;
        regionalAcknowledgedRevision=-1L;
        if (!preserveTerrainProvenance) {
            sourceEpochs.clear(); sourceMutationCauses.clear();
        }
        rebaseRequested = false;
        presentedKnown.clear(); presentedAir.clear(); presentationCertified = false;
        presentedSourceAuthorityCurrent = false;
        presentationStaleSince = -1L; lastPresentationAckNanos = -1L;
        partialTransitionActive = false;
    }
    private void hardInvalidate(HardInvalidationReason reason) {
        airSources.clear();
        queuedPreparations.clear();
        if (preparation != null) preparation.revoked = true;
        generation++; hardFloor = generation; setReady(null);
        // Model-owner churn revokes its GPU packet, but does not edit retained terrain.
        // Its accepted source records must keep the epochs they are certified against.
        clearPresentation(reason == HardInvalidationReason.MODEL_SOURCE_LIFECYCLE);
        hardInvalidationReason = reason;
        noteTransition("hard-invalidation");
        hardInvalidationRevision = transitionRevision;
        status = "UNKNOWN_HARD_INVALIDATION";
    }
    private RebasePlan planOverlapRebase() {
        Snapshot base = presentedSnapshot;
        if (!presentationCertified || base == null || base.generation() != presentedGeneration) return null;
        return planSnapshotRebase(base, true);
    }

    private RebasePlan planSnapshotRebase(Snapshot base, boolean allowSameOrigin) {
        if (!originValid || GeometryReflectionRuntime.profileMode() != GeometryReflectionRuntime.ProfileMode.FULL
                || !compatible(base) || !packedLayoutValid(base.packedForScene())
                || (!allowSameOrigin && base.targetOriginX() == originX
                        && base.targetOriginY() == originY && base.targetOriginZ() == originZ)
                || base.packetView().needsStorageRefresh(originX, originY, originZ)) return null;
        int bx = base.targetOriginX(), by = base.targetOriginY(), bz = base.targetOriginZ();
        int overlapCells = overlapCellCount(bx, by, bz, originX, originY, originZ,
                GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS, GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS);
        if (overlapCells == 0) return null;

        boolean[] known = new boolean[GeometryReflectionRangeConfig.COVERAGE_CELLS];
        BitSet air = new BitSet(GeometryReflectionRangeConfig.COVERAGE_CELLS);
        long[] tasks = new long[GeometryReflectionRangeConfig.COVERAGE_CELLS];
        long[] epochs = new long[GeometryReflectionRangeConfig.COVERAGE_CELLS];
        long[] oldTasks = base.cellSourceTasksUnsafe(), oldEpochs = base.cellSourceEpochsUnsafe();
        BitSet baseAir = base.knownAir();
        long[] staleSources = new long[GeometryReflectionRangeConfig.COVERAGE_CELLS];
        GeometryReflectionCellBounds[] staleBounds = new GeometryReflectionCellBounds[staleSources.length];
        int staleSourceCount = 0;
        for (int z = 0; z < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; z++)
            for (int y = 0; y < GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS; y++)
                for (int x = 0; x < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; x++) {
                    int oldCell = GeometryReflectionRangeConfig.cellIndex(x, y, z);
                    long key = SectionPos.asLong(bx + x, by + y, bz + z);
                    long currentEpoch = sourceEpochs.getOrDefault(key, 0L);
                    boolean oldKnown = base.targetKnownAt(oldCell);
                    boolean epochChanged = currentEpoch != oldEpochs[oldCell];
                    // A known-AIR source that simply left the sliding field still has its
                    // immutable ACK proof and contains no triangles to protrude into the
                    // overlap. Do not UNKNOWN-mask its neighbors. Mutations and outgoing
                    // geometry revoke their source cell; immutable bounds constrain spill.
                    boolean unchangedAirLeavingField = oldKnown && baseAir.get(oldCell)
                            && !epochChanged && !contains(key);
                    // Old BVH triangles remain in the ACKed packet after a CPU source leaves
                    // this tree. Revoke that source cell and only neighbors its bounds reach.
                    if (oldKnown && (epochChanged
                            || (!sourceCellProofCurrent(key, oldTasks[oldCell], currentEpoch)
                                    && !unchangedAirLeavingField))) {
                        staleSources[staleSourceCount++] = key;
                        staleBounds[staleSourceCount - 1] = base.cellGeometryBoundsAt(oldCell);
                    }
                }

        int mappedKnown = 0;
        for (int z = 0; z < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; z++)
            for (int y = 0; y < GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS; y++)
                for (int x = 0; x < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; x++) {
                    int cell = GeometryReflectionRangeConfig.cellIndex(x, y, z);
                    int sx = originX + x, sy = originY + y, sz = originZ + z;
                    long key = SectionPos.asLong(sx, sy, sz);
                    epochs[cell] = sourceEpochs.getOrDefault(key, 0L);
                    if (sx < bx || sx >= bx + GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS
                            || sy < by || sy >= by + GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS
                            || sz < bz || sz >= bz + GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS
                            || !base.packetView().targetCellFitsStorage(sx, sy, sz)) continue;
                    int oldCell = GeometryReflectionRangeConfig.cellIndex(sx - bx, sy - by, sz - bz);
                    if (!base.targetKnownAt(oldCell) || oldEpochs[oldCell] != epochs[cell]
                            || !sourceCellProofCurrent(key, oldTasks[oldCell], epochs[cell])) continue;
                    known[cell] = true;
                    tasks[cell] = oldTasks[oldCell];
                    if (baseAir.get(oldCell)) air.set(cell);
                    mappedKnown++;
                }

        // Every known old cell that left the target field fails sourceCellProofCurrent
        // above; its 3D halo masks only target cells those old triangles can reach.
        // Newly entering target cells stay UNKNOWN because they have no old-cell mapping.
        // Do not blanket-mask the six field faces: a one-section X shift should retain
        // the other 7x4x8 overlap except for the one swept face and its proven halo.
        for (int i = 0; i < staleSourceCount; i++)
            maskUnknownHalo(known, air, tasks, staleSources[i], originX, originY, originZ, staleBounds[i]);
        int knownCount = 0;
        for (boolean cellKnown : known) if (cellKnown) knownCount++;
        if (mappedKnown == 0 || knownCount == 0) return null;
        return new RebasePlan(base, generation, world, atlas, originX, originY, originZ,
                known, air, tasks, epochs, overlapCells, mappedKnown, nanoTime.getAsLong());
    }

    private static void maskCell(boolean[] known, BitSet air, long[] tasks, int cell) {
        known[cell] = false; air.clear(cell); tasks[cell] = 0L;
    }

    static void maskUnknownHalo(boolean[] known, BitSet air, long[] tasks, long sourceKey, int ox, int oy, int oz) {
        maskUnknownHalo(known, air, tasks, sourceKey, ox, oy, oz, null);
    }

    static void maskUnknownHalo(boolean[] known, BitSet air, long[] tasks, long sourceKey, int ox, int oy, int oz,
            GeometryReflectionCellBounds sourceBounds) {
        if (known == null || known.length != GeometryReflectionRangeConfig.COVERAGE_CELLS
                || tasks == null || tasks.length != GeometryReflectionRangeConfig.COVERAGE_CELLS) return;
        if (air == null) air = new BitSet(GeometryReflectionRangeConfig.COVERAGE_CELLS);
        int width = GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS, height = GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS;
        for (int dz = -1; dz <= 1; dz++) for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
            int x = SectionPos.x(sourceKey) + dx - ox;
            int y = SectionPos.y(sourceKey) + dy - oy;
            int z = SectionPos.z(sourceKey) + dz - oz;
            boolean sourceCell = dx == 0 && dy == 0 && dz == 0;
            boolean unknownBounds = sourceBounds == null || !sourceBounds.known();
            boolean intersectsGeometry = sourceBounds != null && sourceBounds.intersectsRelativeSection(dx, dy, dz);
            if (x >= 0 && x < width && y >= 0 && y < height && z >= 0 && z < width
                    && (sourceCell || unknownBounds || intersectsGeometry))
                maskCell(known, air, tasks, GeometryReflectionRangeConfig.cellIndex(x, y, z));
        }
    }

    static int overlapCellCount(int fromX, int fromY, int fromZ, int toX, int toY, int toZ,
            int widthXZ, int widthY) {
        long x = Math.max(0L, Math.min((long)fromX + widthXZ, (long)toX + widthXZ) - Math.max((long)fromX, toX));
        long y = Math.max(0L, Math.min((long)fromY + widthY, (long)toY + widthY) - Math.max((long)fromY, toY));
        long z = Math.max(0L, Math.min((long)fromZ + widthXZ, (long)toZ + widthXZ) - Math.max((long)fromZ, toZ));
        return (int)(x * y * z);
    }

    // Package-local so the CPU allocation regression probe exercises the production lookup path.
    boolean sourceCellProofCurrent(long key, long sourceTask, long sourceEpoch) {
        return contains(key) && retainedSourceProofCurrent(key, sourceTask, sourceEpoch);
    }
    private boolean retainedSourceProofCurrent(long key, long sourceTask, long sourceEpoch) {
        if (sourceTask <= 0 || sourceEpochs.getOrDefault(key, 0L) != sourceEpoch)
            return false;
        AcceptedSource accepted = acceptedSources.get(key);
        Candidate source = sections.get(key);
        return accepted != null && accepted.world() == world && accepted.atlas() == atlas
                && accepted.epoch() == sourceEpoch && accepted.task() == sourceTask
                && accepted.contentSignature() != null && source != null && source.valid()
                && source.stamp().task() == sourceTask && source.stamp().sourceEpoch() == sourceEpoch
                && accepted.sectionOwner() == source.stamp().sectionOwner()
                && java.util.Objects.equals(accepted.contentSignature(), source.contentSignature())
                && (!chestSourcesEnabled || (chestAtlasAvailable && chestSections.containsKey(key)
                        && chestSections.get(key) != null));
    }

    private boolean acceptedSourceCurrent(Object identity, long key) {
        return acceptedSourceCurrent(identity, key, null, false);
    }
    private boolean acceptedSourceCurrent(Object identity, long key, Object expectedOwner) {
        return acceptedSourceCurrent(identity, key, expectedOwner, true);
    }
    private boolean acceptedSourceCurrent(Object identity, long key, Object expectedOwner, boolean checkOwner) {
        AcceptedSource accepted = acceptedSources.get(key);
        return accepted != null && accepted.world() == identity && accepted.world() == world
                && accepted.atlas() == atlas && accepted.epoch() == sourceEpochs.getOrDefault(key, 0L)
                && accepted.task() > 0 && accepted.contentSignature() != null
                && (!checkOwner || accepted.sectionOwner() == expectedOwner)
                && (contains(key) || knownPresented(identity, key));
    }

    private static boolean packedLayoutValid(float[] packed) {
        if (packed == null || packed.length < GeometryReflectionBvh.HEADER_VECTORS * 4) return false;
        int nodes = (int)packed[4], triBase = (int)packed[5], triangles = (int)packed[6];
        if (!Float.isFinite(packed[4]) || !Float.isFinite(packed[5]) || !Float.isFinite(packed[6])
                || nodes < 0 || nodes > GeometryReflectionBvh.MAX_TRIANGLES * 2
                || triangles < 0 || triangles > GeometryReflectionBvh.MAX_TRIANGLES
                || packed[4] != nodes || packed[5] != triBase || packed[6] != triangles
                || triBase != GeometryReflectionBvh.HEADER_VECTORS + (long)nodes * GeometryReflectionBvh.NODE_VECTORS
                || !Float.isFinite(packed[0]) || !Float.isFinite(packed[1]) || !Float.isFinite(packed[2])
                || packed[0] % 16f != 0f || packed[1] % 16f != 0f || packed[2] % 16f != 0f)
            return false;
        long expected = ((long)triBase + (long)triangles * GeometryReflectionBvh.TRIANGLE_VECTORS) * 4L;
        return expected == packed.length;
    }

    /** One allocation/copy plus a linear in-place translation of the already-packed tree. */
    static float[] transformPackedPacket(float[] base, int fromX, int fromY, int fromZ,
            int toX, int toY, int toZ, boolean[] known, long version) {
        if (!packedLayoutValid(base) || known == null || known.length != GeometryReflectionRangeConfig.COVERAGE_CELLS)
            return null;
        float[] transformed = java.util.Arrays.copyOf(base, base.length);
        float dx = (float)(((long)fromX - toX) * 16L), dy = (float)(((long)fromY - toY) * 16L),
                dz = (float)(((long)fromZ - toZ) * 16L);
        transformed[0] = toX * 16f; transformed[1] = toY * 16f; transformed[2] = toZ * 16f;
        transformed[7] = version & 0xffffff;
        for (int cell = 0; cell < known.length; cell++) transformed[8 + cell] = known[cell] ? 1f : 0f;
        int nodeCount = (int)transformed[4], triBase = (int)transformed[5], triangleCount = (int)transformed[6];
        int nodeStart = GeometryReflectionBvh.HEADER_VECTORS * 4;
        for (int node = 0; node < nodeCount; node++) {
            int at = nodeStart + node * GeometryReflectionBvh.NODE_VECTORS * 4;
            transformed[at] += dx; transformed[at + 1] += dy; transformed[at + 2] += dz;
            transformed[at + 4] += dx; transformed[at + 5] += dy; transformed[at + 6] += dz;
        }
        int triangleStart = triBase * 4;
        for (int triangle = 0; triangle < triangleCount; triangle++) {
            int at = triangleStart + triangle * GeometryReflectionBvh.TRIANGLE_VECTORS * 4;
            for (int vertex = 0; vertex < 3; vertex++) {
                int position = at + vertex * 4;
                transformed[position] += dx; transformed[position + 1] += dy; transformed[position + 2] += dz;
            }
        }
        return transformed;
    }

    private void buildOverlapRebase(RebasePlan plan) {
        float[] packed = null;
        try {
            Runnable beforeHook = beforeOverlapRebaseTransformForTests;
            if (beforeHook != null) beforeHook.run();
            // A packet view reuses the ACKed geometry bytes as-is. Only the bounded target
            // coverage projection is prepared below; storage origin and shader ABI stay fixed.
            packed = plan.base().packedForScene();
            Runnable afterHook = afterOverlapRebaseTransformForTests;
            if (afterHook != null) afterHook.run();
        } catch (RuntimeException invalidPacket) { packed = null; }
        synchronized (this) {
            building = false;
            rebaseInFlight = false;
            // A local generation or source-epoch change does not invalidate the immutable
            // ACK base. Reconcile it cell-by-cell after the O(packet-size) transform; the
            // target origin and every hard authority identity still have to match exactly.
            boolean targetCurrent = rebasePlanTargetCurrent(plan);
            Snapshot snapshot = targetCurrent && packed != null ? finishOverlapRebase(plan, packed) : null;
            boolean currentFullReady = ready != null && !ready.overlapRebase() && compatible(ready)
                    && snapshotTargetsCurrentOrigin(ready) && snapshotSourceProofCurrent(ready);
            if (currentFullReady) {
                // Preserve a richer current full packet if it was already prepared for upload.
                attemptedGeneration = generation;
                rebaseRequested = false;
            } else if (presentationStaleSince >= 0L) {
                // A camera rebase already in flight when a source edit arrived must not
                // publish its per-cell UNKNOWN mask ahead of the full edited-source packet.
                setReady(null); attemptedGeneration = -1L; rebaseRequested = false;
                noteTransition("overlap-rebase-deferred-for-stale-source");
            } else if (snapshot != null && !preservesPresentedKnownCoverage(snapshot)) {
                // A conservative outgoing-source halo is safe but visibly loses known
                // overlap. Rebuild source geometry instead of ACKing that derivative.
                setReady(null); attemptedGeneration = -1L; rebaseRequested = false;
                noteTransition("overlap-rebase-deferred-for-coverage-loss");
            } else if (snapshot != null) {
                setReady(snapshot); attemptedGeneration = generation;
                status = "READY_PENDING_OVERLAP_REBASE_ACK";
                noteTransition("overlap-rebase-ready");
            } else if (!presentationCertified) {
                // TTL or a hard identity/mode/device/chest barrier already revoked authority.
                setReady(null); attemptedGeneration = -1L;
            } else if (!targetCurrent) {
                setReady(null); attemptedGeneration = -1L;
                noteTransition("overlap-rebase-stale-discard");
            } else if (plan.base().packetView().needsStorageRefresh(plan.targetX(), plan.targetY(), plan.targetZ())) {
                // Camera crossed the backing-frame guard while this plan was queued. Keep
                // the last ACK as the visible fallback and immediately schedule a reanchor.
                setReady(null); attemptedGeneration = -1L; rebaseRequested = false;
            } else {
                // A plan that has no known safe coverage still takes the existing hard
                // fallback; an all-UNKNOWN derivative cannot carry authority forward.
                hardInvalidate(HardInvalidationReason.OVERLAP_REBASE_NO_SAFE_COVERAGE); attemptedGeneration = -1L;
            }
            schedule();
        }
    }

    /** Recheck current source epochs/tasks and mask changed base sources plus their proven halo. */
    private Snapshot finishOverlapRebase(RebasePlan plan, float[] packed) {
        return finishSnapshotRebase(plan, packed, true);
    }
    private Snapshot finishSnapshotRebase(RebasePlan plan, float[] packed, boolean overlapRebase) {
        Snapshot base = plan.base();
        if (packed != base.packedForScene()
                || base.packetView().needsStorageRefresh(plan.targetX(), plan.targetY(), plan.targetZ())) return null;
        int bx = base.targetOriginX(), by = base.targetOriginY(), bz = base.targetOriginZ();
        long[] baseTasks = base.cellSourceTasksUnsafe(), baseEpochs = base.cellSourceEpochsUnsafe();
        BitSet baseAir = base.knownAir();

        // Include updates that landed after the plan was captured. The packed BVH still
        // contains the ACK base's triangles, so
        // changed source sections can only be made UNKNOWN, never promoted to the new task.
        for (int z = 0; z < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; z++)
            for (int y = 0; y < GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS; y++)
                for (int x = 0; x < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; x++) {
                    int oldCell = GeometryReflectionRangeConfig.cellIndex(x, y, z);
                    if (!base.targetKnownAt(oldCell)) continue;
                    long key = SectionPos.asLong(bx + x, by + y, bz + z);
                    long epoch = sourceEpochs.getOrDefault(key, 0L);
                    boolean epochChanged = epoch != baseEpochs[oldCell];
                    boolean unchangedAirLeavingField = baseAir.get(oldCell)
                            && !epochChanged && !contains(key);
                    if (epochChanged
                            || (!sourceCellProofCurrent(key, baseTasks[oldCell], epoch)
                                    && !unchangedAirLeavingField))
                        maskUnknownHalo(plan.known(), plan.knownAir(), plan.cellTasks(), key,
                                plan.targetX(), plan.targetY(), plan.targetZ(), base.cellGeometryBoundsAt(oldCell));
                }

        // First apply every per-cell rejection and its halo. Count/update packet metadata
        // only afterward because a later halo can mask a cell visited earlier in the loop.
        for (int z = 0; z < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; z++)
            for (int y = 0; y < GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS; y++)
                for (int x = 0; x < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; x++) {
                    int cell = GeometryReflectionRangeConfig.cellIndex(x, y, z);
                    if (!plan.known()[cell]) continue;
                    long key = SectionPos.asLong(plan.targetX() + x, plan.targetY() + y, plan.targetZ() + z);
                    long epoch = sourceEpochs.getOrDefault(key, 0L);
                    int sx = SectionPos.x(key) - bx, sy = SectionPos.y(key) - by, sz = SectionPos.z(key) - bz;
                    int oldCell = sx < 0 || sx >= GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS
                            || sy < 0 || sy >= GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS
                            || sz < 0 || sz >= GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS
                                    ? -1 : GeometryReflectionRangeConfig.cellIndex(sx, sy, sz);
                    GeometryReflectionCellBounds sourceBounds = oldCell < 0 ? null : base.cellGeometryBoundsAt(oldCell);
                    if (sx < 0 || sx >= GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS
                            || sy < 0 || sy >= GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS
                            || sz < 0 || sz >= GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS
                            || !base.packetView().targetCellFitsStorage(SectionPos.x(key), SectionPos.y(key), SectionPos.z(key))) {
                        maskUnknownHalo(plan.known(), plan.knownAir(), plan.cellTasks(), key,
                                plan.targetX(), plan.targetY(), plan.targetZ(), sourceBounds);
                    } else {
                        if (!base.targetKnownAt(oldCell)
                                || plan.cellTasks()[cell] != baseTasks[oldCell]
                                || baseEpochs[oldCell] != epoch
                                || !sourceCellProofCurrent(key, baseTasks[oldCell], epoch))
                            maskUnknownHalo(plan.known(), plan.knownAir(), plan.cellTasks(), key,
                                    plan.targetX(), plan.targetY(), plan.targetZ(), sourceBounds);
                    }
                }
        String[] cellContentSignatures = CELL_CONTINUITY_CENSUS_DIAGNOSTIC
                ? new String[GeometryReflectionRangeConfig.COVERAGE_CELLS] : null;
        String[] baseCellSignatures = base.cellContentSignaturesUnsafe();
        GeometryReflectionCellBounds[] baseCellBounds = base.cellGeometryBoundsUnsafe();
        GeometryReflectionCellBounds[] cellGeometryBounds = baseCellBounds == null
                ? null : new GeometryReflectionCellBounds[GeometryReflectionRangeConfig.COVERAGE_CELLS];
        int[] baseOwnerHashes = base.cellOwnerIdentityHashesUnsafe();
        int[] cellOwnerHashes = CELL_CONTINUITY_CENSUS_DIAGNOSTIC && baseOwnerHashes != null
                ? new int[GeometryReflectionRangeConfig.COVERAGE_CELLS] : null;
        int knownCount = 0;
        for (int z = 0; z < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; z++)
            for (int y = 0; y < GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS; y++)
                for (int x = 0; x < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; x++) {
                    int cell = GeometryReflectionRangeConfig.cellIndex(x, y, z);
                    long key = SectionPos.asLong(plan.targetX() + x, plan.targetY() + y, plan.targetZ() + z);
                    plan.cellEpochs()[cell] = sourceEpochs.getOrDefault(key, 0L);
                    if (!plan.known()[cell]) {
                        plan.cellTasks()[cell] = 0L;
                        plan.knownAir().clear(cell);
                    } else {
                        knownCount++;
                        if (cellContentSignatures != null && baseCellSignatures != null) {
                            int oldCell = snapshotCellForWorld(base, key);
                            if (oldCell >= 0) cellContentSignatures[cell] = baseCellSignatures[oldCell];
                        }
                        int oldCell = snapshotCellForWorld(base, key);
                        if (oldCell >= 0 && cellGeometryBounds != null)
                            cellGeometryBounds[cell] = baseCellBounds[oldCell];
                        if (oldCell >= 0 && cellOwnerHashes != null)
                            cellOwnerHashes[cell] = baseOwnerHashes[oldCell];
                    }
                }
        if (knownCount == 0) return null;
        long packetGeneration = overlapRebase ? generation : base.generation();
        int fromX = bx, fromY = by, fromZ = bz;
        var view = new GeometryReflectionPacketView(base.geometryIdentity(),
                base.storageOriginX(), base.storageOriginY(), base.storageOriginZ(),
                plan.targetX(), plan.targetY(), plan.targetZ(),
                GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS, GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS,
                plan.known());
        return new Snapshot(packetGeneration, plan.world(), plan.atlas(), packed, plan.queuedNanos(),
                plan.knownAir(), base.sourceTriangles(), base.outputTriangles(), base.coarsenedQuads(),
                base.mergedQuads(), knownCount,
                knownMaskDigest(plan.known(), plan.targetX(), plan.targetY(), plan.targetZ()),
                base.sourceGeometrySha256(), base.farVoxelProxyStats(), plan.cellTasks(),
                plan.cellEpochs(), overlapRebase, plan.overlapCells(), plan.mappedKnownCells() - knownCount,
                fromX, fromY, fromZ, view, cellContentSignatures, cellGeometryBounds, cellOwnerHashes,
                base.modelTextureId(), base.modelMaterials());
    }

    private boolean rebasePlanTargetCurrent(RebasePlan plan) {
        return GeometryReflectionRuntime.sourceActive()
                && GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.FULL
                && plan.world() == world && plan.atlas() == atlas
                && plan.targetX() == originX && plan.targetY() == originY && plan.targetZ() == originZ
                && plan.base() == presentedSnapshot && presentationCertified
                && plan.base().world() == world && plan.base().atlas() == atlas
                && plan.base().generation() == presentedGeneration && plan.base().generation() >= hardFloor;
    }

    private static String knownMaskDigest(boolean[] known, int ox, int oy, int oz) {
        MessageDigest digest = sha256();
        updateInt(digest, GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS);
        updateInt(digest, GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS);
        updateInt(digest, GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS);
        updateInt(digest, ox); updateInt(digest, oy); updateInt(digest, oz);
        int count = 0;
        for (int z = 0; z < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; z++)
            for (int y = 0; y < GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS; y++)
                for (int x = 0; x < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; x++) {
                    int cell = GeometryReflectionRangeConfig.cellIndex(x, y, z);
                    if (known[cell]) { updateInt(digest, ox + x); updateInt(digest, oy + y); updateInt(digest, oz + z); count++; }
                }
        updateInt(digest, count);
        return HexFormat.of().formatHex(digest.digest());
    }

    private void schedule() {
        if (!originValid || !GeometryReflectionRuntime.sourceActive()) return;
        // OFF-profile uploads require the exact current generation. A stale ready packet
        // can remain source-proof-current after an additive census change, but uploadable()
        // will reject it; never mark that generation attempted and strand the scene.
        if (ready != null && ready.generation() != generation
                && GeometryReflectionRuntime.profileMode() != GeometryReflectionRuntime.ProfileMode.FULL) {
            setReady(null);
            attemptedGeneration = -1L;
        }
        if (attemptedGeneration == generation) return;
        if (ready != null && !ready.overlapRebase() && compatible(ready) && readyModelsCurrent(ready)
                && ready.generation() >= terrainAttributesGeneration
                && snapshotTargetsCurrentOrigin(ready) && snapshotSourceProofCurrent(ready)
                && !hasCurrentAcceptedSourceOmitted(ready)
                && !ready.packetView().needsStorageRefresh(originX, originY, originZ)) {
            rebaseRequested = false;
            attemptedGeneration = generation;
            return;
        }
        if (rebaseRequested && presentationCertified && presentedSnapshot != null) {
            // Do not carry one backing frame toward its bounds indefinitely. A full source
            // build reanchors while the last ACK remains visible during the transition.
            boolean storageRefresh = presentedSnapshot.packetView()
                    .needsStorageRefresh(originX, originY, originZ);
            // Rebase and BVH construction share one worker; metadata projection stays bounded.
            if (building || rebaseInFlight) return;
            RebasePlan plan = storageRefresh ? null : planOverlapRebase();
            if (plan != null) {
                attemptedGeneration = generation;
                building = true;
                rebaseInFlight = true;
                noteTransition("overlap-rebase-start");
                worker.execute(() -> buildOverlapRebase(plan));
                return;
            }
            rebaseRequested = false;
            if (!storageRefresh) {
                // No geometrically safe overlap, no proven known coverage, an unsupported
                // source profile, or malformed packed data: preserve the existing fallback.
                hardInvalidate(HardInvalidationReason.OVERLAP_REBASE_UNAVAILABLE);
            }
        }
        if (building || attemptedGeneration == generation) return;
        attemptedGeneration = generation;
        building = true;
        long version = generation, atlasVersion = atlas, queued = nanoTime.getAsLong();
        Object identity = world;
        Object geometryIdentity = new Object();
        var sourceProfile = GeometryReflectionRuntime.profileMode();
        int ox = originX, oy = originY, oz = originZ;
        sourceBuildWorld = identity; sourceBuildAtlas = atlasVersion;
        sourceBuildX = ox; sourceBuildY = oy; sourceBuildZ = oz;
        java.util.Comparator<Candidate> sourceOrder;
        if (GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.OFF) {
            sourceOrder = java.util.Comparator.comparingLong(candidate -> candidate.stamp().key());
        } else {
            sourceOrder = (a, b) -> compareCellPriority(a.stamp().key(), b.stamp().key(), ox, oy, oz);
        }
        List<Candidate> immutable = sections.values().stream()
                .filter(candidate -> sourceCellProofCurrent(candidate.stamp().key(), candidate.stamp().task(),
                        sourceEpochs.getOrDefault(candidate.stamp().key(), 0L)))
                .sorted(sourceOrder).toList();
        Long2ObjectOpenHashMap<float[][]> chestImmutable = new Long2ObjectOpenHashMap<>(chestSections);
        GeometryReflectionModelCapture.Snapshot modelSnapshot = modelSourceSnapshot;
        List<GeometryReflectionModelCapture.Source> modelImmutable = modelSnapshot.worldIdentity() == identity
                ? modelSnapshot.sources() : List.of();
        List<GeometryReflectionEntityTextureArray.Material> modelMaterials = modelSnapshot.worldIdentity() == identity
                ? GeometryReflectionModelCapture.selectedMaterials(modelSnapshot) : List.of();
        String modelTextureId = modelMaterials.isEmpty() ? null : modelMaterials.get(0).textureId();
        boolean entityTextureArray = GeometryReflectionModelCapture.entityTextureArrayEnabled();
        long modelRevision = modelSnapshot.revision();
        long capturedModelOwnershipEpoch = modelOwnershipEpoch;
        long capturedLocalPlayerEpoch = localPlayerEpoch;
        Long2LongOpenHashMap epochImmutable = new Long2LongOpenHashMap(sourceEpochs);
        boolean requireChests = chestSourcesEnabled;
        for (Candidate candidate : immutable) if (candidate.lease() != null) candidate.lease().retain();
        worker.execute(() -> {
            Snapshot snapshot = null;
            String result = "READY";
            int sourceTriangleCount = 0, coarsenedQuadCount = 0, mergedQuadCount = 0;
            GeometryReflectionFarVoxelProxy.Stats farVoxelProxyStats = GeometryReflectionFarVoxelProxy.Stats.zero();
            try {
                boolean[] known = new boolean[GeometryReflectionRangeConfig.COVERAGE_CELLS];
                BitSet knownAir = new BitSet(GeometryReflectionRangeConfig.COVERAGE_CELLS);
                long[] cellSourceTasks = new long[GeometryReflectionRangeConfig.COVERAGE_CELLS];
                long[] cellSourceEpochs = new long[GeometryReflectionRangeConfig.COVERAGE_CELLS];
                String[] cellContentSignatures = CELL_CONTINUITY_CENSUS_DIAGNOSTIC
                        ? new String[GeometryReflectionRangeConfig.COVERAGE_CELLS] : null;
                int[] cellOwnerIdentityHashes = CELL_CONTINUITY_CENSUS_DIAGNOSTIC
                        ? new int[GeometryReflectionRangeConfig.COVERAGE_CELLS] : null;
                GeometryReflectionCellBounds[] cellGeometryBounds =
                        new GeometryReflectionCellBounds[GeometryReflectionRangeConfig.COVERAGE_CELLS];
                for (int z = 0; z < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; z++)
                    for (int y = 0; y < GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS; y++)
                        for (int x = 0; x < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; x++) {
                            int cell = GeometryReflectionRangeConfig.cellIndex(x, y, z);
                            long key = SectionPos.asLong(ox + x, oy + y, oz + z);
                            cellSourceEpochs[cell] = epochImmutable.getOrDefault(key, 0L);
                        }
                boolean simplifiedProfile = sourceProfile == GeometryReflectionRuntime.ProfileMode.SIMPLIFIED;
                List<float[]> simplifiedTriangles = simplifiedProfile ? new ArrayList<>() : null;
                List<GeometryReflectionBvh.SourceMesh> sourceMeshes = simplifiedProfile ? null : new ArrayList<>();
                GeometryReflectionSourceDigest sourceDigest = new GeometryReflectionSourceDigest();
                MessageDigest knownDigest = sha256();
                sourceDigest.updateInt(1); // canonical accepted-source digest version
                updateInt(knownDigest, GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS);
                updateInt(knownDigest, GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS);
                updateInt(knownDigest, GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS);
                updateInt(knownDigest, ox); updateInt(knownDigest, oy); updateInt(knownDigest, oz);
                int knownCellCount = 0;
                for (Candidate candidate : immutable) {
                    long key = candidate.stamp().key();
                    int cell = GeometryReflectionRangeConfig.cellIndex(SectionPos.x(key) - ox,
                            SectionPos.y(key) - oy, SectionPos.z(key) - oz);
                    float[][] chest = chestImmutable.get(key);
                    if (requireChests && chest == null) continue; // Unscanned/open/unsupported/overflow sources UNKNOWN.
                    float[][] model = entityTextureArray
                            ? GeometryReflectionModelSourceCompiler.forSection(modelImmutable, key,
                                    SectionPos.x(key), SectionPos.y(key), SectionPos.z(key), modelMaterials,
                                    true, GeometryReflectionModelCapture.MAX_TRIANGLES_PER_FRAME)
                            : GeometryReflectionModelSourceCompiler.forSection(modelImmutable, key,
                                    SectionPos.x(key), SectionPos.y(key), SectionPos.z(key), modelTextureId,
                                    GeometryReflectionModelCapture.MAX_TRIANGLES_PER_FRAME);
                    int chestCount = chest == null ? 0 : chest.length;
                    int modelCount = model.length;
                    int sourceCount = candidate.triangles().length + chestCount + modelCount;
                    if (sourceTriangleCount + sourceCount > GeometryReflectionBvh.MAX_TRIANGLES)
                        continue; // Whole source cell UNKNOWN in both profiles; no quality-dependent census.
                    known[cell] = true;
                    cellSourceTasks[cell] = candidate.stamp().task();
                    if (cellOwnerIdentityHashes != null)
                        cellOwnerIdentityHashes[cell] = candidate.stamp().sectionOwner() == null
                                ? 0 : System.identityHashCode(candidate.stamp().sectionOwner());
                    knownCellCount++;
                    sourceTriangleCount += sourceCount;
                    GeometryReflectionCellBounds.Builder cellBounds = new GeometryReflectionCellBounds.Builder();
                    if (cellContentSignatures != null)
                        cellContentSignatures[cell] = censusCellContentSignature(candidate.contentSignature(), chest, model);
                    if (candidate.triangles().length == 0 && chestCount == 0 && modelCount == 0) knownAir.set(cell);
                    sourceDigest.updateLong(key);
                    sourceDigest.updateInt(candidate.triangles().length);
                    for (float[] triangle : candidate.triangles()) {
                        sourceDigest.updateInt(triangle.length);
                        for (float value : triangle) sourceDigest.updateInt(Float.floatToRawIntBits(value));
                        cellBounds.include(triangle, 0f, 0f, 0f);
                    }
                    GeometryReflectionMesh.QuadSource[] tags = candidate.provenance();
                    sourceDigest.updateInt(tags == null ? -1 : tags.length);
                    if (tags != null) for (var tag : tags) {
                        sourceDigest.updateInt(tag.solidPass() ? 1 : 0);
                        sourceDigest.updateInt(tag.compactMaterial());
                    }
                    sourceDigest.updateInt(chestCount);
                    if (chest != null) for (float[] triangle : chest) {
                        sourceDigest.updateInt(triangle.length);
                        for (float value : triangle) sourceDigest.updateInt(Float.floatToRawIntBits(value));
                        cellBounds.include(triangle, 0f, 0f, 0f);
                    }
                    sourceDigest.updateInt(modelCount);
                    for (float[] triangle : model) {
                        sourceDigest.updateInt(triangle.length);
                        for (float value : triangle) sourceDigest.updateInt(Float.floatToRawIntBits(value));
                        cellBounds.include(triangle, 0f, 0f, 0f);
                    }
                    int dx = (SectionPos.x(key) - ox) * 16;
                    int dy = (SectionPos.y(key) - oy) * 16;
                    int dz = (SectionPos.z(key) - oz) * 16;
                    if (simplifiedProfile) {
                        if (chest != null) for (float[] triangle : chest)
                            simplifiedTriangles.add(translatedTriangle(triangle, dx, dy, dz));
                        float[][] localTerrain = new float[candidate.triangles().length][];
                        for (int i = 0; i < localTerrain.length; i++)
                            localTerrain[i] = translatedTriangle(candidate.triangles()[i], dx, dy, dz);
                        if (candidate.provenance() != null) {
                            var simplified = GeometryReflectionFarMeshSimplifier.simplify(candidate.stamp(),
                                    atlasVersion, localTerrain, candidate.provenance(), dx, dy, dz, chestCount > 0);
                            for (float[] triangle : simplified.triangles()) {
                                simplifiedTriangles.add(triangle);
                                // Preserve conservative bounds when the experimental simplifier moves vertices.
                                cellBounds.include(triangle, dx, dy, dz);
                            }
                            coarsenedQuadCount += simplified.coarsenedQuads();
                            mergedQuadCount += simplified.mergedQuads();
                            farVoxelProxyStats = farVoxelProxyStats.plus(simplified.proxyStats());
                        } else {
                            java.util.Collections.addAll(simplifiedTriangles, localTerrain);
                        }
                        for (float[] triangle : model)
                            simplifiedTriangles.add(translatedTriangle(triangle, dx, dy, dz));
                    } else {
                        // Stable input order preserves ties between chest, terrain and model hits.
                        if (chestCount > 0) sourceMeshes.add(new GeometryReflectionBvh.SourceMesh(chest, dx, dy, dz));
                        if (candidate.triangles().length > 0)
                            sourceMeshes.add(new GeometryReflectionBvh.SourceMesh(candidate.triangles(), dx, dy, dz));
                        if (modelCount > 0) sourceMeshes.add(new GeometryReflectionBvh.SourceMesh(model, dx, dy, dz));
                    }
                    cellGeometryBounds[cell] = cellBounds.build();
                }
                for (int z = 0; z < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; z++)
                    for (int y = 0; y < GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS; y++)
                        for (int x = 0; x < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; x++) {
                            int cell = GeometryReflectionRangeConfig.cellIndex(x, y, z);
                            if (known[cell]) {
                                updateInt(knownDigest, ox + x); updateInt(knownDigest, oy + y); updateInt(knownDigest, oz + z);
                            }
                        }
                updateInt(knownDigest, knownCellCount);
                int outputTriangles = simplifiedProfile ? simplifiedTriangles.size() : sourceTriangleCount;
                float[] packed = simplifiedProfile
                        ? GeometryReflectionBvh.build(simplifiedTriangles.toArray(float[][]::new),
                                ox * 16, oy * 16, oz * 16, known, version)
                        : GeometryReflectionBvh.build(sourceMeshes, outputTriangles,
                                ox * 16, oy * 16, oz * 16, known, version);
                var packetView = new GeometryReflectionPacketView(geometryIdentity, ox, oy, oz, ox, oy, oz,
                        GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS,
                        GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS, known);
                snapshot = new Snapshot(version, identity, atlasVersion, packed, queued, knownAir,
                        sourceTriangleCount, outputTriangles, coarsenedQuadCount, mergedQuadCount, knownCellCount,
                        HexFormat.of().formatHex(knownDigest.digest()), HexFormat.of().formatHex(sourceDigest.digest()),
                        farVoxelProxyStats, cellSourceTasks, cellSourceEpochs, false, 0, 0, ox, oy, oz, packetView,
                        cellContentSignatures, cellGeometryBounds, cellOwnerIdentityHashes, modelTextureId,
                        entityTextureArray ? modelMaterials : List.of());
            } catch (RuntimeException failure) { result = "UNKNOWN_BUDGET_OR_GEOMETRY"; }
            finally { for (Candidate candidate : immutable) release(candidate); }
            Runnable sourceHook = beforeSourceBuildCompletionForTests;
            if (sourceHook != null) sourceHook.run();
            Snapshot capturedSnapshot = snapshot;
            synchronized (this) {
                building = false;
                boolean authorityCurrent = identity == world && atlasVersion == atlas
                        && version >= hardFloor && sourceProfile == GeometryReflectionRuntime.profileMode()
                        && GeometryReflectionRuntime.sourceActive()
                        && (sourceProfile == GeometryReflectionRuntime.ProfileMode.FULL
                            && entityTextureArray || modelRevision == modelSourceSnapshot.revision());
                Snapshot rawBacking = snapshot;
                if (authorityCurrent && snapshot != null && sourceProfile == GeometryReflectionRuntime.ProfileMode.FULL
                        && !snapshotSourceProofCurrent(snapshot)) snapshot = regionalSourceView(snapshot);
                String completionVeto = !authorityCurrent ? "hard-barrier"
                        : snapshot == null ? "build-failed"
                        : !snapshotSourceProofCurrent(snapshot) ? "source-proof-changed"
                        : !snapshotFrameUsable(snapshot) && !guardedFrameUsable(snapshot) ? "frame-unusable"
                        : version != generation && sourceProfile != GeometryReflectionRuntime.ProfileMode.FULL
                                ? "generation-changed" : "none";
                if (!"none".equals(completionVeto)) {
                    // A source packet keeps its captured coverage and storage origin.
                    // Camera movement is allowed within that coverage; a changed source
                    // proof rejects the whole packet instead of publishing an UNKNOWN hole.
                    snapshot = null;
                }
                boolean retainExactRecertification = ready != null && ready == exactRecertificationReady
                        && ready.generation() > version && compatible(ready) && snapshotSourceProofCurrent(ready);
                if (snapshot != null && !retainExactRecertification) {
                    modelBackingStamps.put(snapshot.geometryIdentity(), new ModelStamp(
                            modelRevision, capturedModelOwnershipEpoch, capturedLocalPlayerEpoch));
                    setReady(snapshot); readyBackingSnapshot=rawBacking;
                    rebaseRequested = false;
                    status = "READY_PENDING_UPLOAD";
                }
                sourceBuildWorld = null;
                pruneSourceEpochs();
                sourceProgressReceipt(capturedSnapshot, snapshot, version,
                        snapshot != null ? "accepted" : authorityCurrent ? "superseded" : "hard-barrier", completionVeto);
                // Arrivals after capture are coalesced into exactly one next source build.
                // The completed packet stays uploadable while that build runs.
                if (version != generation) schedule();
                else if (snapshot == null) status = result;
            }
        });
    }

    /** Diagnostic-only source census: disjoint per-cell reason counters, at most four receipts/second. */
    private static float[] translatedTriangle(float[] source, int dx, int dy, int dz) {
        float[] triangle = source.clone();
        for (int corner = 0; corner < 12; corner += 4) {
            triangle[corner] += dx;
            triangle[corner + 1] += dy;
            triangle[corner + 2] += dz;
        }
        return triangle;
    }

    private void sourceProgressReceipt(Snapshot captured, Snapshot published, long version, String result, String completionVeto) {
        if (!SOURCE_PROGRESS_DIAGNOSTIC) return;
        sourceBuildCompletions++;
        if (published != null) sourceBuildAccepted++;
        else if (version != generation) sourceBuildGenerationDiscards++;
        long now = nanoTime.getAsLong();
        if (lastSourceProgressReceipt >= 0L && now - lastSourceProgressReceipt < 250_000_000L) return;
        lastSourceProgressReceipt = now;
        int residentKnown = 0, pending = 0, dirty = 0, unavailable = 0, missing = 0, chestUnknown = 0, rejected = 0;
        StringBuilder pendingKeys = new StringBuilder("["), dirtyKeys = new StringBuilder("["), unavailableKeys = new StringBuilder("["),
                missingKeys = new StringBuilder("["), chestUnknownKeys = new StringBuilder("["), rejectedKeys = new StringBuilder("[");
        int pendingSamples = 0, dirtySamples = 0, unavailableSamples = 0, missingSamples = 0,
                chestUnknownSamples = 0, rejectedSamples = 0;
        for (int z = 0; z < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; z++)
            for (int y = 0; y < GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS; y++)
                for (int x = 0; x < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; x++) {
                    long key = SectionPos.asLong(originX + x, originY + y, originZ + z);
                    Candidate source = sections.get(key);
                    if (pendingSince.containsKey(key)) { pending++; pendingSamples = appendDiagnosticSection(pendingKeys, pendingSamples, key); }
                    else if (dirtySince.containsKey(key)) { dirty++; dirtySamples = appendDiagnosticSection(dirtyKeys, dirtySamples, key); }
                    else if (source == null) {
                        if (unavailableSince.containsKey(key)) { unavailable++; unavailableSamples = appendDiagnosticSection(unavailableKeys, unavailableSamples, key); }
                        else { missing++; missingSamples = appendDiagnosticSection(missingKeys, missingSamples, key); }
                    }
                    else if (!source.valid()) { rejected++; rejectedSamples = appendDiagnosticSection(rejectedKeys, rejectedSamples, key); }
                    else if (chestSourcesEnabled && (!chestSections.containsKey(key) || chestSections.get(key) == null)) {
                        chestUnknown++; chestUnknownSamples = appendDiagnosticSection(chestUnknownKeys, chestUnknownSamples, key);
                    }
                    else residentKnown++;
                }
        closeDiagnosticSections(pendingKeys, dirtyKeys, unavailableKeys, missingKeys, chestUnknownKeys, rejectedKeys);
        long cameraKey = SectionPos.asLong((int)Math.floor(cameraX) >> 4,
                (int)Math.floor(cameraY) >> 4, (int)Math.floor(cameraZ) >> 4);
        int cameraCell = captured == null ? -1 : snapshotCellForWorld(captured, cameraKey);
        boolean cameraKnown = cameraCell >= 0 && captured.targetKnownAt(cameraCell);
        Metallum.LOGGER.info("GEOMETRY_REFLECTION_SOURCE_PROGRESS result={} captured_generation={} requested_generation={} captured_known={} published_known={} presented_known={} current_origin={},{},{} build_age_ms={} completed_total={} accepted_total={} generation_discard_total={} cell_known={} cell_pending={} cell_dirty={} cell_unavailable={} cell_missing={} cell_chest_unknown={} cell_rejected={} pending_sections={} dirty_sections={} unavailable_sections={} missing_sections={} chest_unknown_sections={} rejected_sections={} completion_veto={} known_current_overlap={} camera_cell_known={} retained_overlap_preserved={} replacement_blocker={} replacement_blocker_sections={} ack_eligible={}",
                result, version, generation, captured == null ? -1 : captured.knownCellCount(),
                published == null ? -1 : published.knownCellCount(), presentedKnown.cardinality(), originX, originY, originZ,
                captured == null ? -1 : Math.max(0L, now - captured.queuedNanos()) / 1_000_000L,
                sourceBuildCompletions, sourceBuildAccepted, sourceBuildGenerationDiscards,
                residentKnown, pending, dirty, unavailable, missing, chestUnknown, rejected,
                pendingKeys, dirtyKeys, unavailableKeys, missingKeys, chestUnknownKeys, rejectedKeys,
                completionVeto, captured != null && snapshotHasKnownCurrentOverlap(captured), cameraKnown,
                captured != null && preservesPresentedKnownCoverage(captured), replacementBlocker(published),
                replacementBlockerSections(published), published != null && canPublishReady(published));
    }
    private static int appendDiagnosticSection(StringBuilder keys, int count, long key) {
        if (count >= 8) return count;
        if (count > 0) keys.append(';');
        keys.append(SectionPos.x(key)).append('/').append(SectionPos.y(key)).append('/').append(SectionPos.z(key));
        return count + 1;
    }
    private static void closeDiagnosticSections(StringBuilder... keys) {
        for (StringBuilder keyList : keys) keyList.append(']');
    }

    enum CellContinuityTransition {
        OUTSIDE_BOTH, OUTGOING_FIELD, ENTERING_UNKNOWN, ENTERING_KNOWN,
        LOST_OVERLAP, GAINED_OVERLAP, SAME_CONTENT_OVERLAP,
        REPLACED_CONTENT_OVERLAP, OWNER_CHANGED_SAME_CONTENT_OVERLAP,
        OVERLAP_SIGNATURE_UNAVAILABLE, UNKNOWN_OVERLAP
    }

    static CellContinuityTransition cellContinuityTransition(Snapshot previous, Snapshot next, long key) {
        int oldCell = snapshotCellForWorld(previous, key);
        int nextCell = snapshotCellForWorld(next, key);
        boolean oldKnown = oldCell >= 0 && previous.targetKnownAt(oldCell);
        boolean nextKnown = nextCell >= 0 && next.targetKnownAt(nextCell);
        if (oldKnown) {
            if (nextCell < 0) return CellContinuityTransition.OUTGOING_FIELD;
            if (!nextKnown) return CellContinuityTransition.LOST_OVERLAP;
            String oldSignature = previous.cellContentSignatureAt(oldCell);
            String nextSignature = next.cellContentSignatureAt(nextCell);
            if (oldSignature == null || nextSignature == null)
                return CellContinuityTransition.OVERLAP_SIGNATURE_UNAVAILABLE;
            boolean ownerChanged = previous.cellOwnerIdentityHashesUnsafe() != null
                    && next.cellOwnerIdentityHashesUnsafe() != null
                    && previous.cellOwnerIdentityHashAt(oldCell) != next.cellOwnerIdentityHashAt(nextCell);
            if (oldSignature.equals(nextSignature)) return ownerChanged
                    ? CellContinuityTransition.OWNER_CHANGED_SAME_CONTENT_OVERLAP
                    : CellContinuityTransition.SAME_CONTENT_OVERLAP;
            return CellContinuityTransition.REPLACED_CONTENT_OVERLAP;
        }
        if (nextCell < 0) return oldCell < 0
                ? CellContinuityTransition.OUTSIDE_BOTH : CellContinuityTransition.UNKNOWN_OVERLAP;
        if (nextKnown) return oldCell < 0 ? CellContinuityTransition.ENTERING_KNOWN
                : CellContinuityTransition.GAINED_OVERLAP;
        return oldCell < 0 ? CellContinuityTransition.ENTERING_UNKNOWN
                : CellContinuityTransition.UNKNOWN_OVERLAP;
    }

    static int snapshotCellForWorld(Snapshot snapshot, long key) {
        int x = SectionPos.x(key) - snapshot.targetOriginX();
        int y = SectionPos.y(key) - snapshot.targetOriginY();
        int z = SectionPos.z(key) - snapshot.targetOriginZ();
        if (x < 0 || x >= GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS
                || y < 0 || y >= GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS
                || z < 0 || z >= GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS) return -1;
        return GeometryReflectionRangeConfig.cellIndex(x, y, z);
    }

    /** Reuse the mesh's signature and hash optional chest and model payloads. */
    private static String censusCellContentSignature(String meshSignature, float[][] chest, float[][] model) {
        MessageDigest digest = sha256();
        updateInt(digest, 1);
        byte[] mesh = meshSignature == null ? new byte[0]
                : meshSignature.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        updateInt(digest, mesh.length);
        digest.update(mesh);
        updateInt(digest, chest == null ? -1 : chest.length);
        if (chest != null) for (float[] triangle : chest) {
            updateInt(digest, triangle == null ? -1 : triangle.length);
            if (triangle != null) for (float value : triangle)
                updateInt(digest, Float.floatToRawIntBits(value));
        }
        updateInt(digest, model == null ? -1 : model.length);
        if (model != null) for (float[] triangle : model) {
            updateInt(digest, triangle == null ? -1 : triangle.length);
            if (triangle != null) for (float value : triangle)
                updateInt(digest, Float.floatToRawIntBits(value));
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /** Compare acknowledged world cells, separating swept faces from actual overlap losses. */
    private void cellContinuityCensus(Snapshot previous, Snapshot next) {
        if (!CELL_CONTINUITY_CENSUS_DIAGNOSTIC || previous == null || next == null || previous == next
                || previous.world() != next.world() || previous.atlas() != next.atlas()) return;
        long now = nanoTime.getAsLong();
        if (lastCellCensusReceiptNanos >= 0L && now - lastCellCensusReceiptNanos < CELL_CENSUS_MIN_INTERVAL_NANOS) {
            suppressedCellCensusReceipts++;
            return;
        }
        long skipped = suppressedCellCensusReceipts;
        suppressedCellCensusReceipts = 0L;
        lastCellCensusReceiptNanos = now;

        int oldKnown = 0, outgoingKnown = 0, overlapOldKnown = 0;
        int overlapSameSignature = 0, overlapReplaced = 0, overlapSignatureUnavailable = 0;
        int overlapOwnerChanged = 0;
        int overlapLost = 0, overlapGained = 0, enteringKnown = 0, enteringUnknown = 0;
        int omittedRows = 0;
        java.util.List<String> rows = new java.util.ArrayList<>(CELL_CENSUS_MAX_ROWS);
        long[] oldTasks = previous.cellSourceTasksUnsafe(), oldEpochs = previous.cellSourceEpochsUnsafe();
        long[] nextTasks = next.cellSourceTasksUnsafe(), nextEpochs = next.cellSourceEpochsUnsafe();

        for (int z = 0; z < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; z++)
            for (int y = 0; y < GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS; y++)
                for (int x = 0; x < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; x++) {
                    int oldCell = GeometryReflectionRangeConfig.cellIndex(x, y, z);
                    if (!previous.targetKnownAt(oldCell)) continue;
                    oldKnown++;
                    long key = SectionPos.asLong(previous.targetOriginX() + x,
                            previous.targetOriginY() + y, previous.targetOriginZ() + z);
                    int nextCell = snapshotCellForWorld(next, key);
                    String oldSignature = previous.cellContentSignatureAt(oldCell);
                    CellContinuityTransition transition = cellContinuityTransition(previous, next, key);
                    if (transition == CellContinuityTransition.OUTGOING_FIELD) {
                        outgoingKnown++;
                        omittedRows = addCellCensusRow(rows, omittedRows, key, "OUTGOING_FIELD",
                                oldSignature, null, previous.cellOwnerIdentityHashAt(oldCell), 0,
                                oldTasks[oldCell], 0L, oldEpochs[oldCell], 0L,
                                "outside-new-target");
                        continue;
                    }
                    overlapOldKnown++;
                    if (transition == CellContinuityTransition.LOST_OVERLAP) {
                        overlapLost++;
                        omittedRows = addCellCensusRow(rows, omittedRows, key, "LOST_OVERLAP",
                                oldSignature, null, previous.cellOwnerIdentityHashAt(oldCell),
                                next.cellOwnerIdentityHashAt(nextCell), oldTasks[oldCell], nextTasks[nextCell], oldEpochs[oldCell],
                                nextEpochs[nextCell], censusUnknownCause(previous, oldCell, next, nextCell, key));
                        continue;
                    }
                    String nextSignature = next.cellContentSignatureAt(nextCell);
                    if (transition == CellContinuityTransition.SAME_CONTENT_OVERLAP) overlapSameSignature++;
                    else if (transition == CellContinuityTransition.OWNER_CHANGED_SAME_CONTENT_OVERLAP) {
                        overlapSameSignature++; overlapOwnerChanged++;
                        omittedRows = addCellCensusRow(rows, omittedRows, key, "OWNER_CHANGED_SAME_CONTENT",
                                oldSignature, nextSignature, previous.cellOwnerIdentityHashAt(oldCell),
                                next.cellOwnerIdentityHashAt(nextCell), oldTasks[oldCell], nextTasks[nextCell],
                                oldEpochs[oldCell], nextEpochs[nextCell], "owner-changed-with-same-content");
                    }
                    else if (transition == CellContinuityTransition.REPLACED_CONTENT_OVERLAP) {
                        overlapReplaced++;
                        if (previous.cellOwnerIdentityHashesUnsafe() != null
                                && next.cellOwnerIdentityHashesUnsafe() != null
                                && previous.cellOwnerIdentityHashAt(oldCell) != next.cellOwnerIdentityHashAt(nextCell))
                            overlapOwnerChanged++;
                        omittedRows = addCellCensusRow(rows, omittedRows, key, "REPLACED_OVERLAP",
                                oldSignature, nextSignature, previous.cellOwnerIdentityHashAt(oldCell),
                                next.cellOwnerIdentityHashAt(nextCell), oldTasks[oldCell], nextTasks[nextCell],
                                oldEpochs[oldCell], nextEpochs[nextCell], "known-with-new-content");
                    } else {
                        overlapSignatureUnavailable++;
                        if (previous.cellOwnerIdentityHashesUnsafe() != null
                                && next.cellOwnerIdentityHashesUnsafe() != null
                                && previous.cellOwnerIdentityHashAt(oldCell) != next.cellOwnerIdentityHashAt(nextCell)) {
                            overlapOwnerChanged++;
                            omittedRows = addCellCensusRow(rows, omittedRows, key, "OWNER_CHANGED_SIGNATURE_UNKNOWN",
                                    oldSignature, nextSignature, previous.cellOwnerIdentityHashAt(oldCell),
                                    next.cellOwnerIdentityHashAt(nextCell), oldTasks[oldCell], nextTasks[nextCell],
                                    oldEpochs[oldCell], nextEpochs[nextCell], "owner-changed-signature-unavailable");
                        }
                    }
                }

        for (int z = 0; z < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; z++)
            for (int y = 0; y < GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS; y++)
                for (int x = 0; x < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; x++) {
                    int nextCell = GeometryReflectionRangeConfig.cellIndex(x, y, z);
                    long key = SectionPos.asLong(next.targetOriginX() + x,
                            next.targetOriginY() + y, next.targetOriginZ() + z);
                    CellContinuityTransition transition = cellContinuityTransition(previous, next, key);
                    if (transition == CellContinuityTransition.GAINED_OVERLAP) overlapGained++;
                    else if (transition == CellContinuityTransition.ENTERING_KNOWN) enteringKnown++;
                    else if (transition == CellContinuityTransition.ENTERING_UNKNOWN) {
                        enteringUnknown++;
                        omittedRows = addCellCensusRow(rows, omittedRows, key, "ENTERING_UNKNOWN",
                                null, null, 0, next.cellOwnerIdentityHashAt(nextCell),
                                0L, nextTasks[nextCell], 0L, nextEpochs[nextCell],
                                censusCurrentSourceCause(key));
                    }
                }

        boolean sameGeometry = java.util.Objects.equals(previous.sourceGeometrySha256(), next.sourceGeometrySha256());
        int mappedBeforeHalo = next.overlapRebase()
                ? next.knownCellCount() + next.rebaseMaskedOverlapCells() : -1;
        Metallum.LOGGER.info("GEOMETRY_REFLECTION_CELL_CENSUS from_generation={} to_generation={} from_origin={},{},{} to_origin={},{},{} target_overlap_cells={} old_known={} outgoing_known={} overlap_old_known={} overlap_same_signature={} overlap_replaced={} overlap_owner_changed={} overlap_signature_unavailable={} overlap_lost={} overlap_gained={} entering_known={} entering_unknown={} rebase_mapped_before_halo={} rebase_masked_overlap={} same_geometry={} old_source_geometry_sha256={} new_source_geometry_sha256={} rows={} rows_omitted={} rate_suppressed={} cells={}",
                previous.generation(), next.generation(), previous.targetOriginX(), previous.targetOriginY(),
                previous.targetOriginZ(), next.targetOriginX(), next.targetOriginY(), next.targetOriginZ(),
                overlapCellCount(previous.targetOriginX(), previous.targetOriginY(), previous.targetOriginZ(),
                        next.targetOriginX(), next.targetOriginY(), next.targetOriginZ(),
                        GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS, GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS),
                oldKnown, outgoingKnown, overlapOldKnown, overlapSameSignature, overlapReplaced, overlapOwnerChanged,
                overlapSignatureUnavailable, overlapLost, overlapGained, enteringKnown, enteringUnknown,
                mappedBeforeHalo, next.rebaseMaskedOverlapCells(), sameGeometry,
                previous.sourceGeometrySha256(), next.sourceGeometrySha256(), rows.size(), omittedRows, skipped,
                rows.isEmpty() ? "-" : String.join("|", rows));
    }

    private static int addCellCensusRow(java.util.List<String> rows, int omitted, long key,
            String transition, String oldSignature, String newSignature, int oldOwnerHash, int newOwnerHash,
            long oldTask, long newTask, long oldEpoch, long newEpoch, String cause) {
        if (rows.size() >= CELL_CENSUS_MAX_ROWS) return omitted + 1;
        rows.add("key=" + key + "[" + SectionPos.x(key) + "," + SectionPos.y(key) + "," + SectionPos.z(key)
                + "]:" + transition + ":old_sig=" + (oldSignature == null ? "-" : oldSignature)
                + ":new_sig=" + (newSignature == null ? "-" : newSignature)
                + ":owner_hash=" + oldOwnerHash + "->" + newOwnerHash
                + ":task=" + oldTask + "->" + newTask + ":epoch=" + oldEpoch + "->" + newEpoch
                + ":cause=" + cause);
        return omitted;
    }

    private String censusUnknownCause(Snapshot previous, int oldCell, Snapshot next, int nextCell, long key) {
        if (!next.packetView().targetCellFitsStorage(SectionPos.x(key), SectionPos.y(key), SectionPos.z(key)))
            return "STORAGE_FRAME_EDGE";
        long oldTask = previous.cellSourceTasksUnsafe()[oldCell];
        long oldEpoch = previous.cellSourceEpochsUnsafe()[oldCell];
        String direct = censusSourceFailureReason(key, oldTask, oldEpoch);
        if (!"CURRENT_PROOF".equals(direct)) return "DIRECT_" + direct;
        Long causeKey = censusStaleHaloSource(previous, key);
        if (causeKey != null) {
            int causeCell = snapshotCellForWorld(previous, causeKey);
            long causeTask = causeCell < 0 ? 0L : previous.cellSourceTasksUnsafe()[causeCell];
            long causeEpoch = causeCell < 0 ? 0L : previous.cellSourceEpochsUnsafe()[causeCell];
            GeometryReflectionCellBounds bounds = causeCell < 0 ? null : previous.cellGeometryBoundsAt(causeCell);
            String maskKind = causeKey == key ? "STALE_SOURCE_CELL"
                    : bounds == null || !bounds.known() ? "UNKNOWN_BOUNDS_FULL_HALO" : "GEOMETRY_OVERHANG_HALO";
            return "MASKED_BY_" + maskKind + "_FROM_" + causeKey + "_"
                    + censusSourceFailureReason(causeKey, causeTask, causeEpoch);
        }
        if (censusTriangleBudgetExcludes(key)) return "BVH_TRIANGLE_BUDGET";
        return next.overlapRebase() ? "REBASE_MASK_UNATTRIBUTED" : "SOURCE_PACKET_UNKNOWN_UNATTRIBUTED";
    }

    private String censusCurrentSourceCause(long key) {
        long epoch = sourceEpochs.getOrDefault(key, 0L);
        Candidate source = sections.get(key);
        String direct = censusSourceFailureReason(key, source == null ? 0L : source.stamp().task(), epoch);
        if (!"CURRENT_PROOF".equals(direct)) return direct;
        return censusTriangleBudgetExcludes(key) ? "BVH_TRIANGLE_BUDGET" : "NO_PRIOR_CELL_PROOF";
    }

    /** Capture current producer/guard proof for the fixed receiver-to-red-source segment. */
    public synchronized String reflectionImageGuardTelemetry() {
        if (!GeometryReflectionTraceDiagnostic.ENABLED || presentedBackingSnapshot == null) return "none";
        Snapshot b = presentedBackingSnapshot;
        StringBuilder result = new StringBuilder();
        for (long key : regionalGuards) {
            int x = SectionPos.x(key), y = SectionPos.y(key), z = SectionPos.z(key);
            if (x * 16 - 8 > 244.5 || x * 16 + 24 < 242.0 || y * 16 - 8 > 68.0
                    || y * 16 + 24 < 68.0 || z * 16 - 8 > 156.0 || z * 16 + 24 < 148.0) continue;
            int c = snapshotCellForWorld(b, key);
            long task = c < 0 ? 0 : b.cellSourceTasksUnsafe()[c], epoch = c < 0 ? 0 : b.cellSourceEpochsUnsafe()[c];
            if (!result.isEmpty()) result.append('|');
            result.append(x).append(',').append(y).append(',').append(z).append(':')
                    .append(c < 0 ? "OUTSIDE_BACKING" : b.targetKnownAt(c) ? "KNOWN_BACKING" : "UNKNOWN_BACKING")
                    .append(':').append(censusSourceFailureReason(key, task, epoch))
                    .append(":now_").append(censusCurrentSourceCause(key))
                    .append(":last_").append(sourceMutationCauses.getOrDefault(key, SourceMutationCause.UNCLASSIFIED));
        }
        return result.isEmpty() ? "none" : result.toString();
    }

    private String censusSourceFailureReason(long key, long expectedTask, long expectedEpoch) {
        long currentEpoch = sourceEpochs.getOrDefault(key, 0L);
        if (currentEpoch != expectedEpoch) return "SOURCE_EPOCH_CHANGED_"
                + sourceMutationCauses.getOrDefault(key, SourceMutationCause.UNCLASSIFIED).name();
        if (pendingSince.containsKey(key)) return "TASK_PENDING";
        if (dirtySince.containsKey(key)) return "SOURCE_DIRTY";
        if (unavailableSince.containsKey(key)) return "SOURCE_UNAVAILABLE";
        if (!contains(key)) return "OUTSIDE_RESIDENT_FIELD";
        Candidate source = sections.get(key);
        if (source == null) return "SOURCE_MISSING";
        if (!source.valid()) return "SOURCE_REJECTED";
        if (source.stamp().task() != expectedTask) return "SOURCE_TASK_REPLACED";
        AcceptedSource accepted = acceptedSources.get(key);
        if (accepted == null) return "ACCEPTED_SOURCE_PROOF_MISSING";
        if (accepted.world() != world || accepted.atlas() != atlas) return "WORLD_OR_ATLAS_PROOF_CHANGED";
        if (accepted.epoch() != currentEpoch) return "ACCEPTED_EPOCH_MISMATCH";
        if (accepted.task() != source.stamp().task()) return "ACCEPTED_TASK_MISMATCH";
        if (accepted.sectionOwner() != source.stamp().sectionOwner()) return "SECTION_OWNER_MISMATCH";
        if (!java.util.Objects.equals(accepted.contentSignature(), source.contentSignature()))
            return "SOURCE_CONTENT_OR_PROVENANCE_MISMATCH";
        if (chestSourcesEnabled && !chestAtlasAvailable) return "CHEST_ATLAS_UNAVAILABLE";
        if (chestSourcesEnabled && !chestSections.containsKey(key)) return "CHEST_UNSCANNED";
        if (chestSourcesEnabled && chestSections.get(key) == null) return "CHEST_UNKNOWN";
        return sourceCellProofCurrent(key, source.stamp().task(), currentEpoch)
                ? "CURRENT_PROOF" : "SOURCE_PROOF_REVOKED";
    }

    /** Attribute the bounded geometry spill or the conservative unknown-bounds fallback. */
    private Long censusStaleHaloSource(Snapshot previous, long targetKey) {
        long[] oldTasks = previous.cellSourceTasksUnsafe(), oldEpochs = previous.cellSourceEpochsUnsafe();
        BitSet oldAir = previous.knownAir();
        for (int z = 0; z < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; z++)
            for (int y = 0; y < GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS; y++)
                for (int x = 0; x < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; x++) {
                    int cell = GeometryReflectionRangeConfig.cellIndex(x, y, z);
                    if (!previous.targetKnownAt(cell)) continue;
                    long sourceKey = SectionPos.asLong(previous.targetOriginX() + x,
                            previous.targetOriginY() + y, previous.targetOriginZ() + z);
                    long epoch = sourceEpochs.getOrDefault(sourceKey, 0L);
                    boolean unchangedAirLeavingField = oldAir.get(cell) && epoch == oldEpochs[cell]
                            && !contains(sourceKey);
                    boolean stale = epoch != oldEpochs[cell]
                            || (!sourceCellProofCurrent(sourceKey, oldTasks[cell], epoch)
                                    && !unchangedAirLeavingField);
                    if (!stale) continue;
                    long dx = (long)SectionPos.x(targetKey) - SectionPos.x(sourceKey);
                    long dy = (long)SectionPos.y(targetKey) - SectionPos.y(sourceKey);
                    long dz = (long)SectionPos.z(targetKey) - SectionPos.z(sourceKey);
                    GeometryReflectionCellBounds bounds = previous.cellGeometryBoundsAt(cell);
                    if (Math.abs(dx) <= 1L && Math.abs(dy) <= 1L && Math.abs(dz) <= 1L
                            && (dx == 0L && dy == 0L && dz == 0L || bounds == null || !bounds.known()
                                    || bounds.intersectsRelativeSection((int)dx, (int)dy, (int)dz)))
                        return sourceKey;
                }
        return null;
    }

    private boolean censusTriangleBudgetExcludes(long key) {
        int ox = originX, oy = originY, oz = originZ;
        java.util.Comparator<Candidate> order = GeometryReflectionRuntime.profileMode()
                == GeometryReflectionRuntime.ProfileMode.OFF
                ? java.util.Comparator.comparingLong(candidate -> candidate.stamp().key())
                : (a, b) -> compareCellPriority(a.stamp().key(), b.stamp().key(), ox, oy, oz);
        java.util.List<Candidate> candidates = sections.values().stream()
                .filter(candidate -> sourceCellProofCurrent(candidate.stamp().key(), candidate.stamp().task(),
                        sourceEpochs.getOrDefault(candidate.stamp().key(), 0L)))
                .sorted(order).toList();
        int triangleCount = 0;
        for (Candidate candidate : candidates) {
            long candidateKey = candidate.stamp().key();
            float[][] chest = chestSections.get(candidateKey);
            if (chestSourcesEnabled && chest == null) continue;
            int sourceCount = candidate.triangles().length + (chest == null ? 0 : chest.length);
            if (triangleCount + sourceCount > GeometryReflectionBvh.MAX_TRIANGLES) {
                if (candidateKey == key) return true;
                continue;
            }
            triangleCount += sourceCount;
        }
        return false;
    }

    private static String contentSignature(float[][] triangles, boolean valid,
            GeometryReflectionMesh.QuadSource[] provenance) {
        MessageDigest digest = sha256();
        updateInt(digest, 1); // candidate content signature version
        updateInt(digest, valid ? 1 : 0);
        updateInt(digest, triangles == null ? -1 : triangles.length);
        if (triangles != null) for (float[] triangle : triangles) {
            updateInt(digest, triangle == null ? -1 : triangle.length);
            if (triangle != null) for (float value : triangle)
                updateInt(digest, Float.floatToRawIntBits(value));
        }
        updateInt(digest, provenance == null ? -1 : provenance.length);
        if (provenance != null) for (var tag : provenance) {
            updateInt(digest, tag == null ? -1 : tag.solidPass() ? 1 : 0);
            updateInt(digest, tag == null ? -1 : tag.compactMaterial());
        }
        return HexFormat.of().formatHex(digest.digest());
    }
    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
    private static void updateInt(MessageDigest digest, int value) {
        digest.update((byte)value); digest.update((byte)(value >>> 8));
        digest.update((byte)(value >>> 16)); digest.update((byte)(value >>> 24));
    }
    private static void updateLong(MessageDigest digest, long value) {
        updateInt(digest, (int)value); updateInt(digest, (int)(value >>> 32));
    }
}
