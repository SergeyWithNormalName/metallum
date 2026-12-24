package com.metallum.client.lighting;

import com.metallum.Metallum;
import com.metallum.client.gi.source.GiDirectSourceLayout;
import com.metallum.client.gi.source.GiStaticSourceSnapshot;
import com.metallum.client.gi.source.GiStaticSourceState;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMaps;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2LongMaps;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMaps;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectIterator;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;
import java.util.RandomAccess;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongPredicate;

import org.jspecify.annotations.Nullable;

/** Bounded, race-safe CPU registry for extraction and retained frame admission; owns no GPU data. */
public final class AdvancedLightRegistry {
    public static final int CONTRACT_VERSION = 1;
    // A section contains at most 4096 emitting cells. Dense fluid compaction must observe the
    // complete set before any bound is applied, otherwise its occupancy, support and energy are
    // already irrecoverably lost. The cached effective list remains compact for dense fluids.
    public static final int MAX_LIGHTS_PER_SECTION = StaticLightSectionScanner.BLOCKS_PER_SECTION;
    public static final int MAX_RESIDENT_SECTIONS = 8192;
    private static final int SECTION_PREFILTER_MINIMUM_LIGHTS = 4;
    public static final int MAX_DYNAMIC_LIGHTS = 512;
    public static final int MAX_FRAME_LIGHTS = 4096;
    public static final int GI_REDUCTION_HISTORY_LIMIT = 32;
    static final double RETAINED_ADMISSION_CAMERA_CUT_DISTANCE = 32.0;

    private static final double RETAINED_ADMISSION_CAMERA_CUT_DISTANCE_SQUARED =
            RETAINED_ADMISSION_CAMERA_CUT_DISTANCE * RETAINED_ADMISSION_CAMERA_CUT_DISTANCE;

    public enum Hook {
        STATIC_TASK(1 << 0),
        ACCEPTED_UPLOAD(1 << 1),
        BLOCK_CHANGE(1 << 2),
        DYNAMIC_ENTITY(1 << 3),
        WORLD_LIFECYCLE(1 << 4),
        RESOURCE_RELOAD(1 << 5);

        private final int bit;

        Hook(final int bit) {
            this.bit = bit;
        }
    }

    private static final int REQUIRED_HOOK_MASK = Hook.STATIC_TASK.bit
            | Hook.ACCEPTED_UPLOAD.bit
            | Hook.BLOCK_CHANGE.bit
            | Hook.DYNAMIC_ENTITY.bit
            | Hook.WORLD_LIFECYCLE.bit
            | Hook.RESOURCE_RELOAD.bit;
    private static final AdvancedLightRegistry GLOBAL = new AdvancedLightRegistry();
    private static final SectionSnapshot[] EMPTY_SECTION_SNAPSHOTS = new SectionSnapshot[0];
    private static final ThreadLocal<FrameScratch> FRAME_SCRATCH =
            ThreadLocal.withInitial(FrameScratch::new);

    private final AtomicInteger observedHookMask = new AtomicInteger();
    private final int maxResidentSections;
    private long nextWorldGeneration;
    private long nextOwnerToken;
    private volatile WorldState activeWorld;
    private RetiredWorld retiredWorld;

    private long worldTransitions;
    private long resourceReloads;
    private long staticTasksStarted;
    private long staticSectionsScanned;
    private long staticStatesScanned;
    private long acceptedPublications;
    private long stalePublications;
    private long discardedCandidates;
    private long blockOverrides;
    private long sectionUnloads;
    private long dynamicFrames;
    private long dynamicCandidates;
    private long residentSectionCapacityDrops;
    private long sectionLightOverflows;
    private long frameLightOverflows;
    private long directVisibilityCulls;
    private long sodiumVisibilityFrames;
    private long distantMergeFrames;
    private long protectedFrameLightOverflows;
    private long registryFailures;
    private long admissionGeneration;
    private boolean healthy = true;
    private String failureReason = "";

    public AdvancedLightRegistry() {
        this(MAX_RESIDENT_SECTIONS);
    }

    AdvancedLightRegistry(final int maxResidentSections) {
        if (maxResidentSections <= 0 || maxResidentSections > MAX_RESIDENT_SECTIONS) {
            throw new IllegalArgumentException(
                    "Resident section capacity must be within 1.." + MAX_RESIDENT_SECTIONS
            );
        }
        this.maxResidentSections = maxResidentSections;
    }

    public static AdvancedLightRegistry global() {
        return GLOBAL;
    }

    public void observeHook(final Hook hook) {
        if (hook == null) {
            throw new NullPointerException("hook");
        }
        this.observedHookMask.getAndUpdate(mask -> mask | hook.bit);
    }

    public synchronized LightRegistryReadiness readiness() {
        int observed = this.observedHookMask.get();
        return new LightRegistryReadiness(
                CONTRACT_VERSION,
                true,
                this.healthy,
                (observed & REQUIRED_HOOK_MASK) == REQUIRED_HOOK_MASK,
                observed,
                REQUIRED_HOOK_MASK,
                this.registryFailures,
                this.failureReason
        );
    }

    /** Permanently rejects the current renderer instance after a systemic registry failure. */
    public void failClosed(final String reason, final Throwable failure) {
        String checked = reason == null ? "Advanced light registry failure" : reason.trim();
        if (checked.isEmpty()) {
            checked = "Advanced light registry failure";
        }
        if (failure != null) {
            checked += ": " + failure.getClass().getSimpleName();
        }
        final long failedGeneration;
        synchronized (this) {
            this.registryFailures++;
            this.healthy = false;
            this.failureReason = checked;
            this.retireActiveWorld();
            failedGeneration = this.admissionGeneration;
        }
        // Never enter the renderer admission monitor while holding the registry monitor.
        AdvancedLightingRuntime.reportRegistryFailure(failedGeneration, checked);
    }

    synchronized long resetAdmissionHealth() {
        this.admissionGeneration = Math.addExact(this.admissionGeneration, 1L);
        this.healthy = true;
        this.failureReason = "";
        this.registryFailures = 0L;
        this.observedHookMask.set(0);
        return this.admissionGeneration;
    }

    synchronized boolean matchesAdmissionFailure(final long expectedGeneration) {
        return !this.healthy && this.admissionGeneration == expectedGeneration;
    }

    synchronized boolean matchesHealthyAdmission(final long expectedGeneration) {
        return this.healthy && this.admissionGeneration == expectedGeneration;
    }

    /** Opens a new instance token when either world identity or dimension changes. */
    public synchronized LightWorldToken openWorld(
            final Object worldIdentity,
            final String dimensionId
    ) {
        requireWorldIdentity(worldIdentity);
        requireDimension(dimensionId);
        if (this.activeWorld != null
                && this.activeWorld.identity == worldIdentity
                && this.activeWorld.token.dimensionId().equals(dimensionId)) {
            return this.activeWorld.token;
        }
        WorldState next = new WorldState(
                worldIdentity,
                new LightWorldToken(++this.nextWorldGeneration, dimensionId)
        );
        this.restoreRetiredOwners(next);
        this.activeWorld = next;
        this.worldTransitions++;
        return this.activeWorld.token;
    }

    public synchronized void closeWorld(final Object worldIdentity) {
        if (worldIdentity != null
                && this.activeWorld != null
                && this.activeWorld.identity == worldIdentity) {
            this.activeWorld = null;
            this.worldTransitions++;
        }
        if (worldIdentity != null
                && this.retiredWorld != null
                && this.retiredWorld.identity == worldIdentity) {
            this.retiredWorld = null;
        }
    }

    /** Rotates the token so pre-reload worker candidates cannot repopulate stale sections. */
    public synchronized LightWorldToken reloadWorld(
            final Object worldIdentity,
            final String dimensionId
    ) {
        requireWorldIdentity(worldIdentity);
        requireDimension(dimensionId);
        WorldState previous = this.activeWorld;
        WorldState next = new WorldState(
                worldIdentity,
                new LightWorldToken(++this.nextWorldGeneration, dimensionId)
        );
        if (previous != null
                && previous.identity == worldIdentity
                && previous.token.dimensionId().equals(dimensionId)) {
            copyLifecycleOwners(previous, next);
        } else {
            this.restoreRetiredOwners(next);
        }
        this.retiredWorld = null;
        this.activeWorld = next;
        this.resourceReloads++;
        return this.activeWorld.token;
    }

    public synchronized void clear() {
        if (this.activeWorld != null) {
            this.retireActiveWorld();
            this.worldTransitions++;
        }
    }

    public synchronized LightSectionTask beginSectionTask(
            final Object worldIdentity,
            final String dimensionId,
            final long sectionKey
    ) {
        LightWorldToken token = this.openWorld(worldIdentity, dimensionId);
        WorldState world = requireActive(token);
        this.staticTasksStarted++;
        return new LightSectionTask(token, sectionKey, world.epoch, ++this.nextOwnerToken);
    }

    public synchronized void noteStaticScan(final LightSectionCandidate candidate) {
        if (candidate == null) {
            return;
        }
        this.staticSectionsScanned++;
        this.staticStatesScanned += candidate.scannedStateCount();
        this.sectionLightOverflows += candidate.droppedLightCount();
    }

    /** Transfers one accepted output into the registry. Returns false for stale/duplicate owners. */
    public boolean publishAccepted(final LightSectionCandidate candidate) {
        if (candidate == null || !candidate.claimForPublication()) {
            synchronized (this) {
                this.stalePublications++;
            }
            return false;
        }
        LightSectionTask task = candidate.task();
        List<LightSectionCandidate.Entry> entries = candidate.entries();
        final Int2ObjectMap<AdvancedLight> observedBase;
        final boolean skipPrecompact;
        synchronized (this) {
            if (this.activeWorld == null || !this.activeWorld.token.equals(task.world())) {
                this.stalePublications++;
                return false;
            }
            WorldState world = this.activeWorld;
            SectionState current = world.sections.get(task.sectionKey());
            if (current != null && task.ownerToken() <= current.ownerToken) {
                this.stalePublications++;
                return false;
            }
            if (current == null && entries.isEmpty()) {
                world.epoch++;
                this.acceptedPublications++;
                return true;
            }
            observedBase = current == null ? Int2ObjectMaps.emptyMap() : current.base;
            skipPrecompact = current != null && current.hasSurvivingOverrides(task.baseEpoch());
        }

        // Build nextBase and (when no surviving overrides exist) precompute clean compaction
        // outside the registry monitor so workers never stall frame snapshots.
        final Int2ObjectMap<AdvancedLight> nextBase;
        final List<AdvancedLight> precompactedLights;
        final DirectLightFrustum.Bounds precompactedBounds;
        if (entries.isEmpty()) {
            nextBase = Int2ObjectMaps.emptyMap();
            precompactedLights = List.of();
            precompactedBounds = null;
        } else {
            int entryCount = entries.size();
            Int2ObjectOpenHashMap<AdvancedLight> builtBase = new Int2ObjectOpenHashMap<>(entryCount);
            ArrayList<AdvancedLight> rawLights = skipPrecompact ? null : new ArrayList<>(entryCount);
            for (int i = 0; i < entryCount; i++) {
                LightSectionCandidate.Entry entry = entries.get(i);
                if (builtBase.put(entry.localIndex(), entry.light()) != null) {
                    throw new IllegalStateException("Static candidate contains duplicate local indices");
                }
                if (rawLights != null) {
                    rawLights.add(entry.light());
                }
            }
            nextBase = builtBase;
            if (rawLights != null) {
                long startCompaction = BENCHMARK_TELEMETRY_ENABLED ? System.nanoTime() : 0L;
                precompactedLights = DenseBlockLightCompactor.compact(
                        task.world().dimensionId(),
                        rawLights
                ).lights();
                precompactedBounds = precompactedLights.size() < SECTION_PREFILTER_MINIMUM_LIGHTS
                        ? null
                        : DirectLightFrustum.boundsOf(precompactedLights);
                if (BENCHMARK_TELEMETRY_ENABLED) {
                    AdvancedLightRegistry.global().recordCompactionTime(System.nanoTime() - startCompaction);
                }
            } else {
                precompactedLights = null;
                precompactedBounds = null;
            }
        }

        // Published base maps are replaced, never mutated. Reuse this comparison if
        // no newer base was installed while the candidate was being compacted.
        final boolean observedBaseChanged = !sameStaticBase(observedBase, nextBase);
        synchronized (this) {
            if (this.activeWorld == null || !this.activeWorld.token.equals(task.world())) {
                this.stalePublications++;
                return false;
            }
            WorldState world = this.activeWorld;
            SectionState current = world.sections.get(task.sectionKey());
            if (current != null && task.ownerToken() <= current.ownerToken) {
                this.stalePublications++;
                return false;
            }
            if (current == null) {
                if (nextBase.isEmpty()) {
                    world.epoch++;
                    this.acceptedPublications++;
                    return true;
                }
                if (world.sections.size() >= this.maxResidentSections) {
                    this.residentSectionCapacityDrops++;
                    this.sectionLightOverflows += nextBase.size();
                    return false;
                }
                current = new SectionState(task.sectionKey());
                world.sections.put(task.sectionKey(), current);
            }
            boolean staticContentChanged = (current.base == observedBase ? observedBaseChanged
                            : !sameStaticBase(current.base, nextBase))
                    || current.hasSourceOverrides();
            current.base = nextBase;
            current.baseEpoch = task.baseEpoch();
            current.ownerToken = task.ownerToken();
            current.pruneOverridesAtOrBefore(task.baseEpoch());
            if (current.base.isEmpty() && !current.hasOverrides()) {
                world.sections.remove(task.sectionKey());
                world.snapshotsDirty = true;
            } else if (!current.hasOverrides() && precompactedLights != null) {
                // Even when the physical inputs match, consumers of the frame and
                // static queries must see the generation of the newly accepted mesh.
                current.installCleanCompaction(precompactedLights, precompactedBounds);
                world.snapshotsDirty = true;
            } else {
                current.invalidateCompaction();
                current.compactedLights(world.token.dimensionId());
                world.snapshotsDirty = true;
            }
            world.epoch++;
            if (staticContentChanged) {
                world.staticEpoch++;
            }
            this.acceptedPublications++;
            return true;
        }
    }

    /** Generation is lifecycle metadata; G3 changes only when physical light inputs change. */
    private static boolean sameStaticBase(
            final Int2ObjectMap<AdvancedLight> first,
            final Int2ObjectMap<AdvancedLight> second
    ) {
        if (first.size() != second.size()) {
            return false;
        }
        for (Int2ObjectMap.Entry<AdvancedLight> entry : Int2ObjectMaps.fastIterable(first)) {
            AdvancedLight other = second.get(entry.getIntKey());
            if (other == null || !sameStaticLight(entry.getValue(), other)) {
                return false;
            }
        }
        return true;
    }

    private static boolean sameStaticLight(
            final AdvancedLight first,
            final AdvancedLight second
    ) {
        return first.stableId() == second.stableId()
                && first.kind() == second.kind()
                && Double.doubleToRawLongBits(first.x()) == Double.doubleToRawLongBits(second.x())
                && Double.doubleToRawLongBits(first.y()) == Double.doubleToRawLongBits(second.y())
                && Double.doubleToRawLongBits(first.z()) == Double.doubleToRawLongBits(second.z())
                && Float.floatToRawIntBits(first.radius()) == Float.floatToRawIntBits(second.radius())
                && Float.floatToRawIntBits(first.red()) == Float.floatToRawIntBits(second.red())
                && Float.floatToRawIntBits(first.green()) == Float.floatToRawIntBits(second.green())
                && Float.floatToRawIntBits(first.blue()) == Float.floatToRawIntBits(second.blue())
                && Float.floatToRawIntBits(first.intensity()) == Float.floatToRawIntBits(second.intensity())
                && first.priority() == second.priority()
                && first.denseCellEligible() == second.denseCellEligible()
                && first.shadowEmitterFootprint().equals(second.shadowEmitterFootprint())
                && first.shadowSourceClass() == second.shadowSourceClass();
    }

    public synchronized boolean discardCandidate(final LightSectionCandidate candidate) {
        if (candidate != null && candidate.discard()) {
            this.discardedCandidates++;
            return true;
        }
        return false;
    }

    /** Applies one registry-only block-light override without starting static extraction work. */
    public synchronized void recordBlockChange(
            final Object worldIdentity,
            final String dimensionId,
            final long sectionKey,
            final int localIndex,
            final long stableId,
            final LightTemplate replacement
    ) {
        // Without the previous emission profile a null replacement is a possible removal.
        applyBlockChange(worldIdentity, dimensionId, sectionKey, localIndex, stableId,
                replacement, false, false);
    }

    public synchronized void recordBlockChange(
            final Object worldIdentity,
            final String dimensionId,
            final long sectionKey,
            final int localIndex,
            final long stableId,
            final LightTemplate replacement,
            final boolean reducesEmission
    ) {
        // The committed-state hook uses MinecraftLightPolicy for BOTH block and fluid light.
        // No replacement and no reduction together prove both states were non-emitting.
        applyBlockChange(worldIdentity, dimensionId, sectionKey, localIndex, stableId,
                replacement, reducesEmission, replacement == null && !reducesEmission);
    }

    private void applyBlockChange(
            final Object worldIdentity,
            final String dimensionId,
            final long sectionKey,
            final int localIndex,
            final long stableId,
            final LightTemplate replacement,
            final boolean reducesEmission,
            final boolean unlitTransition
    ) {
        if (localIndex < 0 || localIndex >= StaticLightSectionScanner.BLOCKS_PER_SECTION) {
            throw new IllegalArgumentException("localIndex is outside a 16^3 section");
        }
        if (replacement != null && replacement.kind() != LightSourceKind.BLOCK) {
            throw new IllegalArgumentException("Block overrides require BLOCK templates");
        }
        LightWorldToken token = this.openWorld(worldIdentity, dimensionId);
        WorldState world = requireActive(token);
        long mutationEpoch = ++world.epoch;
        SectionState section = world.sections.get(sectionKey);
        // Always publish a tombstone so an earlier worker cannot resurrect an emitter.
        // An already dark slot has no light input to recompact or rehash across all G3
        // cascades. Geometry invalidation follows its own G2 and L5 paths.
        boolean sourceChange = !unlitTransition || (section != null && section.hasSourceAt(localIndex));
        if (sourceChange) world.staticEpoch++;
        if (reducesEmission) world.recordLightReduction(sectionKey);
        if (section == null) {
            if (world.sections.size() >= this.maxResidentSections) {
                this.residentSectionCapacityDrops++;
                this.blockOverrides++;
                if (replacement == null) {
                    throw new IllegalStateException(
                            "Resident section capacity could not retain a removal tombstone"
                    );
                } else {
                    this.sectionLightOverflows++;
                }
                return;
            }
            section = new SectionState(sectionKey);
            world.sections.put(sectionKey, section);
        }
        AdvancedLight light = replacement == null
                ? null
                : replacement.materialize(stableId, mutationEpoch);
        section.putOverride(localIndex, new BlockOverride(mutationEpoch, light, sourceChange));
        if (sourceChange) {
            section.invalidateCompaction();
            world.snapshotsDirty = true;
        }
        this.blockOverrides++;
    }

    /** Returns the lifecycle owner currently stored for one successfully published section. */
    public synchronized long currentOwnerToken(
            final LightWorldToken world,
            final long sectionKey
    ) {
        if (world == null || this.activeWorld == null || !this.activeWorld.token.equals(world)) {
            return 0L;
        }
        SectionState section = this.activeWorld.sections.get(sectionKey);
        return section == null ? 0L : section.ownerToken;
    }

    public synchronized boolean removeSectionIfOwner(
            final Object worldIdentity,
            final long sectionKey,
            final long ownerToken
    ) {
        if (this.activeWorld != null && this.activeWorld.identity == worldIdentity) {
            SectionState section = this.activeWorld.sections.get(sectionKey);
            if (section == null || section.ownerToken != ownerToken) {
                return false;
            }
            this.activeWorld.sections.remove(sectionKey);
            this.activeWorld.epoch++;
            this.activeWorld.staticEpoch++;
            this.activeWorld.snapshotsDirty = true;
            this.sectionUnloads++;
            return true;
        }
        if (this.retiredWorld != null && this.retiredWorld.identity == worldIdentity) {
            long currentOwner = this.retiredWorld.owners.get(sectionKey);
            if (currentOwner == 0L || currentOwner != ownerToken) {
                return false;
            }
            this.retiredWorld.owners.remove(sectionKey);
            this.sectionUnloads++;
            return true;
        }
        return false;
    }

    public synchronized void publishDynamicFrame(
            final LightWorldToken token,
            final List<AdvancedLight> lights,
            final int offeredCount
    ) {
        WorldState world = requireActive(token);
        if (lights.size() > MAX_DYNAMIC_LIGHTS || offeredCount < lights.size()) {
            throw new IllegalArgumentException("Dynamic frame exceeds its bounded collector contract");
        }
        for (AdvancedLight light : lights) {
            if (light.kind() != LightSourceKind.ENTITY) {
                throw new IllegalArgumentException("Dynamic frame contains a non-entity light");
            }
        }
        List<AdvancedLight> ordered = new ArrayList<>(lights);
        ordered.sort(FrameLightOrder.admissionComparator());
        world.dynamicLights = List.copyOf(ordered);
        world.epoch++;
        this.dynamicFrames++;
        this.dynamicCandidates += offeredCount;
        this.frameLightOverflows += offeredCount - lights.size();
    }

    /** Produces a camera-relative top-K view without a retained native-admission prefix. */
    public LightFrameSnapshot snapshotForFrame(
            final double cameraX,
            final double cameraY,
            final double cameraZ,
            final int maxLights
    ) {
        return this.snapshotForFrame(cameraX, cameraY, cameraZ, maxLights, 0);
    }

    /**
     * Produces a bounded frame whose prefix is retained across ordinary camera motion. Native
     * whole-light admission consumes that camera-independent prefix before the remaining
     * camera-relative candidates.
     */
    public LightFrameSnapshot snapshotForFrame(
            final double cameraX,
            final double cameraY,
            final double cameraZ,
            final int maxLights,
            final int admissionLimit
    ) {
        validateFrameSnapshotRequest(
                cameraX,
                cameraY,
                cameraZ,
                maxLights,
                admissionLimit
        );
        return this.collectFrameSnapshot(
                cameraX,
                cameraY,
                cameraZ,
                maxLights,
                admissionLimit,
                null,
                null,
                false
        );
    }

    /** Produces a direct-light frame whose bounded membership is conservative-view aware. */
    public LightFrameSnapshot snapshotForFrame(
            final DirectLightFrustum frustum,
            final int maxLights,
            final int admissionLimit
    ) {
        if (frustum == null) {
            throw new NullPointerException("frustum");
        }
        validateFrameSnapshotRequest(
                frustum.cameraX(),
                frustum.cameraY(),
                frustum.cameraZ(),
                maxLights,
                admissionLimit
        );
        return this.collectFrameSnapshot(
                frustum.cameraX(),
                frustum.cameraY(),
                frustum.cameraZ(),
                maxLights,
                admissionLimit,
                frustum,
                null,
                false
        );
    }

    /**
     * Linearizes frame capture against {@link #failClosed(String, Throwable)}. A null result
     * means the caller must resolve a Vanilla generation instead of publishing an empty
     * Advanced-lighting frame.
     */
    public @Nullable LightFrameSnapshot snapshotForFrameIfHealthy(
            final double cameraX,
            final double cameraY,
            final double cameraZ,
            final int maxLights
    ) {
        return this.snapshotForFrameIfHealthy(cameraX, cameraY, cameraZ, maxLights, 0);
    }

    /**
     * Returns a bounded world-space view of static L3 emitters before any camera/frustum or
     * frame top-K admission. G3 is intentionally the sole consumer of this API.
     */
    public synchronized @Nullable GiStaticSourceState staticSourceStateForGi(
            final String expectedDimension
    ) {
        if (expectedDimension == null || expectedDimension.isBlank()) {
            throw new IllegalArgumentException("G3 expected dimension must not be blank");
        }
        if (!this.healthy || this.activeWorld == null
                || !this.activeWorld.token.dimensionId().equals(expectedDimension)) {
            return null;
        }
        return new GiStaticSourceState(this.activeWorld.token, this.activeWorld.staticEpoch);
    }

    /** Allocation-free identity sidecar used to pair the sole live G2 field with this L3 world. */
    public synchronized @Nullable Object activeWorldIdentityForGi() {
        return this.healthy && this.activeWorld != null ? this.activeWorld.identity : null;
    }

    /** Returns the resident token only while the exact ClientLevel identity and dimension agree. */
    public synchronized @Nullable LightWorldToken activeWorldTokenForGi(
            final Object expectedIdentity,
            final String expectedDimension
    ) {
        requireWorldIdentity(expectedIdentity);
        requireDimension(expectedDimension);
        return this.healthy && this.activeWorld != null
                && this.activeWorld.identity == expectedIdentity
                && this.activeWorld.token.dimensionId().equals(expectedDimension)
                ? this.activeWorld.token : null;
    }

    /** Allocation-free identity check used after G4 has latched its private G3 source. */
    public synchronized boolean staticSourceIdentityMatchesForGi(
            final LightWorldToken expectedWorld,
            final long expectedEpoch
    ) {
        if (expectedWorld == null || expectedEpoch <= 0L) {
            throw new IllegalArgumentException("G3 expected static-source identity is invalid");
        }
        return this.healthy && this.activeWorld != null
                && this.activeWorld.token.equals(expectedWorld)
                && this.activeWorld.staticEpoch == expectedEpoch;
    }

    /** Latest committed removal or reduction of a placed light in this exact world. */
    public synchronized long blockLightReductionEpochForGi(final LightWorldToken world) {
        return this.activeWorld != null && this.activeWorld.token.equals(world)
                ? this.activeWorld.blockLightReductionEpoch : 0L;
    }

    /**
     * Copies the sections of all reductions still unacknowledged by the GI receiver.
     * A lost journal prefix cannot prove which parts of old lighting are still valid.
     */
    public synchronized int copyBlockLightReductionSectionsForGi(
            final LightWorldToken world, final long afterEpoch, final long[] sections
    ) {
        if (this.activeWorld == null || !this.activeWorld.token.equals(world)
                || afterEpoch < this.activeWorld.overwrittenReductionEpoch) {
            return -1;
        }
        int count = 0;
        for (int index = 0; index < GI_REDUCTION_HISTORY_LIMIT; index++) {
            if (this.activeWorld.reductionEpochs[index] <= afterEpoch) continue;
            if (count == sections.length) return -1;
            sections[count++] = this.activeWorld.reductionSections[index];
        }
        return count;
    }

    public synchronized GiStaticSourceSnapshot queryStaticSourcesForGi(
            final LightWorldToken expectedWorld,
            final GiStaticSourceSnapshot.WorldAabb query,
            final int maxSources
    ) {
        if (expectedWorld == null || query == null) {
            throw new NullPointerException("G3 static-source query arguments");
        }
        if (!this.healthy) {
            throw new IllegalStateException("Advanced light registry is unhealthy for G3 static sources");
        }
        if (maxSources < 0 || maxSources > GiDirectSourceLayout.MAX_STATIC_SOURCES_PER_BRICK) {
            throw new IllegalArgumentException("G3 static-source cap is outside its fixed contract");
        }
        WorldState world = requireActive(expectedWorld);
        PriorityQueue<AdvancedLight> selected = new PriorityQueue<>(
                Math.max(1, maxSources), AdvancedLight.PRIORITY_ORDER.reversed()
        );
        int offered = 0;
        for (SectionState section : world.sections.values()) {
            for (AdvancedLight source : section.compactedLights(world.token.dimensionId())) {
                if (!GiStaticSourceSnapshot.isStaticSource(source) || !query.intersectsSphere(source)) {
                    continue;
                }
                offered++;
                offerTopK(selected, source, maxSources, AdvancedLight.PRIORITY_ORDER);
            }
        }
        List<AdvancedLight> ordered = new ArrayList<>(selected);
        ordered.sort(AdvancedLight.PRIORITY_ORDER);
        return new GiStaticSourceSnapshot(world.token, world.staticEpoch, query, ordered,
                offered - ordered.size());
    }

    /**
     * Allocation-free render-loop form of the G3 query. It writes the same canonical top-K
     * directly into caller-owned scratch storage and returns the selected count.
     */
    public synchronized int copyStaticSourcesForGi(
            final LightWorldToken expectedWorld,
            final double minX, final double minY, final double minZ,
            final double maxX, final double maxY, final double maxZ,
            final AdvancedLight[] destination,
            final int destinationOffset,
            final int maxSources
    ) {
        if (!this.healthy) {
            throw new IllegalStateException("Advanced light registry is unhealthy for G3 static sources");
        }
        if (!Double.isFinite(minX) || !Double.isFinite(minY) || !Double.isFinite(minZ)
                || !Double.isFinite(maxX) || !Double.isFinite(maxY) || !Double.isFinite(maxZ)
                || minX > maxX || minY > maxY || minZ > maxZ) {
            throw new IllegalArgumentException("G3 static-source bounds are invalid");
        }
        if (destination == null || destinationOffset < 0 || maxSources < 0
                || maxSources > GiDirectSourceLayout.MAX_STATIC_SOURCES_PER_BRICK
                || destinationOffset + maxSources > destination.length) {
            throw new IllegalArgumentException("G3 static-source destination is invalid");
        }
        WorldState world = requireActive(expectedWorld);
        if (maxSources == 0) return 0;
        int selected = 0;
        for (SectionState section : world.sections.values()) {
            List<AdvancedLight> lights = section.compactedLights(world.token.dimensionId());
            if (!sectionMayIntersectGiQuery(section.compactedBounds,
                    minX, minY, minZ, maxX, maxY, maxZ)) continue;
            for (AdvancedLight source : lights) {
                // Compaction orders this list by the same comparator as the output.
                // Once a source cannot enter a full result, neither can the rest of the section.
                if (selected == maxSources && AdvancedLight.PRIORITY_ORDER.compare(
                        destination[destinationOffset + selected - 1], source) <= 0) {
                    break;
                }
                if (!GiStaticSourceSnapshot.isStaticSource(source)
                        || !intersectsSphere(source, minX, minY, minZ, maxX, maxY, maxZ)) {
                    continue;
                }
                int insertion = 0;
                while (insertion < selected && AdvancedLight.PRIORITY_ORDER.compare(
                        destination[destinationOffset + insertion], source) <= 0) {
                    insertion++;
                }
                if (insertion >= maxSources) {
                    continue;
                }
                int copyCount = Math.min(selected, maxSources - 1) - insertion;
                if (copyCount > 0) {
                    System.arraycopy(
                            destination, destinationOffset + insertion,
                            destination, destinationOffset + insertion + 1,
                            copyCount
                    );
                }
                destination[destinationOffset + insertion] = source;
                selected = Math.min(maxSources, selected + 1);
            }
        }
        return selected;
    }

    /**
     * One current-owner traversal for a fixed G3 sixteen-brick XY plane. Caller-owned flat
     * scratch is temporary: it confers no source/publication authority and retains no cache.
     * Every selected source still passes the original exact sphere predicate and top-K order.
     */
    public synchronized void copyStaticSourcesForGiPlane(
            final LightWorldToken expectedWorld,
            final int[] origins,
            final int cascade,
            final int brickZ,
            final AdvancedLight[] destination,
            final int[] counts
    ) {
        if (!this.healthy) {
            throw new IllegalStateException("Advanced light registry is unhealthy for G3 static sources");
        }
        if (origins == null || origins.length < GiDirectSourceLayout.CASCADE_COUNT * 3
                || brickZ < 0 || brickZ >= GiDirectSourceLayout.BRICKS_PER_AXIS
                || destination == null
                || destination.length < GiDirectSourceLayout.STATIC_QUERY_BATCH_SOURCE_COUNT
                || counts == null || counts.length < GiDirectSourceLayout.STATIC_QUERY_BATCH_BRICKS) {
            throw new IllegalArgumentException("G3 static-source plane scratch is invalid");
        }
        int span = GiDirectSourceLayout.BRICK_EDGE_CELLS
                * GiDirectSourceLayout.cellSizeBlocks(cascade);
        int originX = origins[cascade * 3];
        int originY = origins[cascade * 3 + 1];
        int minZ = Math.addExact(origins[cascade * 3 + 2], Math.multiplyExact(brickZ, span));
        // Match brickMinWorldBlock's checked integer origin, including extreme-world rejection.
        Math.addExact(originX, (GiDirectSourceLayout.BRICKS_PER_AXIS - 1) * span);
        Math.addExact(originY, (GiDirectSourceLayout.BRICKS_PER_AXIS - 1) * span);
        WorldState world = requireActive(expectedWorld);
        Arrays.fill(destination, 0, GiDirectSourceLayout.STATIC_QUERY_BATCH_SOURCE_COUNT, null);
        Arrays.fill(counts, 0, GiDirectSourceLayout.STATIC_QUERY_BATCH_BRICKS, 0);
        double maxZ = (double) minZ + span;
        double planeMaxX = (double) originX + GiDirectSourceLayout.BRICKS_PER_AXIS * span;
        double planeMaxY = (double) originY + GiDirectSourceLayout.BRICKS_PER_AXIS * span;
        for (SectionState section : world.sections.values()) {
            List<AdvancedLight> lights = section.compactedLights(world.token.dimensionId());
            if (!sectionMayIntersectGiQuery(section.compactedBounds,
                    originX, originY, minZ, planeMaxX, planeMaxY, maxZ)) continue;
            for (AdvancedLight source : lights) {
                if (!GiStaticSourceSnapshot.isStaticSource(source)) continue;
                double radiusSquared = (double) source.radius() * source.radius();
                // A necessary component of the unchanged exact predicate. Checking the four
                // finite brick intervals avoids outward floor/saturation/tangency shortcuts.
                if (!sphereAxisIntersects(source.z(), radiusSquared, minZ, maxZ)) continue;
                int xMask = 0;
                int yMask = 0;
                for (int axisBrick = 0; axisBrick < GiDirectSourceLayout.BRICKS_PER_AXIS; axisBrick++) {
                    double minX = (double) originX + axisBrick * span;
                    double minY = (double) originY + axisBrick * span;
                    if (sphereAxisIntersects(source.x(), radiusSquared, minX, minX + span)) {
                        xMask |= 1 << axisBrick;
                    }
                    if (sphereAxisIntersects(source.y(), radiusSquared, minY, minY + span)) {
                        yMask |= 1 << axisBrick;
                    }
                }
                for (int y = 0; y < GiDirectSourceLayout.BRICKS_PER_AXIS; y++) {
                    if ((yMask & (1 << y)) == 0) continue;
                    double minY = (double) originY + y * span;
                    for (int x = 0; x < GiDirectSourceLayout.BRICKS_PER_AXIS; x++) {
                        if ((xMask & (1 << x)) == 0) continue;
                        int row = y * GiDirectSourceLayout.BRICKS_PER_AXIS + x;
                        int offset = row * GiDirectSourceLayout.MAX_STATIC_SOURCES_PER_BRICK;
                        int selected = counts[row];
                        // Sorted top-K cannot accept an equal-or-lower ranked source;
                        // skip the unchanged sphere predicate only for that proven case.
                        if (selected == GiDirectSourceLayout.MAX_STATIC_SOURCES_PER_BRICK
                                && AdvancedLight.PRIORITY_ORDER.compare(
                                destination[offset + selected - 1], source) <= 0) continue;
                        double minX = (double) originX + x * span;
                        if (!intersectsSphere(source, minX, minY, minZ,
                                minX + span, minY + span, maxZ)) continue;
                        int insertion = 0;
                        while (insertion < selected && AdvancedLight.PRIORITY_ORDER.compare(
                                destination[offset + insertion], source) <= 0) {
                            insertion++;
                        }
                        if (insertion >= GiDirectSourceLayout.MAX_STATIC_SOURCES_PER_BRICK) continue;
                        int copyCount = Math.min(selected,
                                GiDirectSourceLayout.MAX_STATIC_SOURCES_PER_BRICK - 1) - insertion;
                        if (copyCount > 0) {
                            System.arraycopy(destination, offset + insertion,
                                    destination, offset + insertion + 1, copyCount);
                        }
                        destination[offset + insertion] = source;
                        counts[row] = Math.min(GiDirectSourceLayout.MAX_STATIC_SOURCES_PER_BRICK,
                                selected + 1);
                    }
                }
            }
        }
    }

    private static boolean sectionMayIntersectGiQuery(
            final DirectLightFrustum.@Nullable Bounds bounds,
            final double minX, final double minY, final double minZ,
            final double maxX, final double maxY, final double maxZ
    ) {
        if (bounds == null) return true;
        // The distance between the two boxes is a lower bound on the distance
        // from each source center to the query. The cached radius is the maximum
        // of all radii in the same immutable list. Keep tangencies for the exact filter.
        double dx = Math.max(0.0, Math.max(bounds.minX() - maxX, minX - bounds.maxX()));
        double dy = Math.max(0.0, Math.max(bounds.minY() - maxY, minY - bounds.maxY()));
        double dz = Math.max(0.0, Math.max(bounds.minZ() - maxZ, minZ - bounds.maxZ()));
        return dx * dx + dy * dy + dz * dz
                <= bounds.maximumRadius() * bounds.maximumRadius();
    }

    private static boolean sphereAxisIntersects(
            final double center, final double radiusSquared,
            final double minimum, final double maximum
    ) {
        double delta = Math.max(minimum, Math.min(maximum, center)) - center;
        return delta * delta <= radiusSquared;
    }

    private static boolean intersectsSphere(
            final AdvancedLight source,
            final double minX, final double minY, final double minZ,
            final double maxX, final double maxY, final double maxZ
    ) {
        double dx = Math.max(minX, Math.min(maxX, source.x())) - source.x();
        double dy = Math.max(minY, Math.min(maxY, source.y())) - source.y();
        double dz = Math.max(minZ, Math.min(maxZ, source.z())) - source.z();
        return dx * dx + dy * dy + dz * dz <= (double) source.radius() * source.radius();
    }

    public @Nullable LightFrameSnapshot snapshotForFrameIfHealthy(
            final double cameraX,
            final double cameraY,
            final double cameraZ,
            final int maxLights,
            final int admissionLimit
    ) {
        validateFrameSnapshotRequest(
                cameraX,
                cameraY,
                cameraZ,
                maxLights,
                admissionLimit
        );
        return this.collectFrameSnapshot(
                cameraX,
                cameraY,
                cameraZ,
                maxLights,
                admissionLimit,
                null,
                null,
                true
        );
    }

    public @Nullable LightFrameSnapshot snapshotForFrameIfHealthy(
            final DirectLightFrustum frustum,
            final int maxLights,
            final int admissionLimit
    ) {
        return this.snapshotForFrameIfHealthy(frustum, maxLights, admissionLimit, null);
    }

    public @Nullable LightFrameSnapshot snapshotForFrameIfHealthy(
            final DirectLightFrustum frustum,
            final int maxLights,
            final int admissionLimit,
            final @Nullable DenseStaticShadowGroups distantGroups
    ) {
        if (frustum == null) {
            throw new NullPointerException("frustum");
        }
        validateFrameSnapshotRequest(
                frustum.cameraX(),
                frustum.cameraY(),
                frustum.cameraZ(),
                maxLights,
                admissionLimit
        );
        return this.collectFrameSnapshot(
                frustum.cameraX(),
                frustum.cameraY(),
                frustum.cameraZ(),
                maxLights,
                admissionLimit,
                frustum,
                distantGroups,
                true
        );
    }

    private @Nullable LightFrameSnapshot collectFrameSnapshot(
            final double cameraX,
            final double cameraY,
            final double cameraZ,
            final int maxLights,
            final int admissionLimit,
            final @Nullable DirectLightFrustum frustum,
            final @Nullable DenseStaticShadowGroups distantGroups,
            final boolean requireHealthy
    ) {
        final FrameScratch scratch = FRAME_SCRATCH.get();
        final boolean directVisibility = frustum != null;
        final WorldState capturedWorld;
        final Object worldIdentity;
        final LightWorldToken token;
        final long capturedEpoch;
        final long capturedAdmissionGeneration;
        final SectionSnapshot[] sectionSnapshots;
        final List<AdvancedLight> dynamicLights;
        final boolean resetAdmission;
        final int previousRetainedCount;
        final long capturedSodiumFrame;
        final long capturedDistantMergeFrame;

        synchronized (this) {
            if (requireHealthy && !this.healthy) {
                return null;
            }
            if (this.activeWorld == null) {
                return LightFrameSnapshot.empty();
            }
            capturedWorld = this.activeWorld;
            worldIdentity = capturedWorld.identity;
            token = capturedWorld.token;
            capturedEpoch = capturedWorld.epoch;
            capturedAdmissionGeneration = this.admissionGeneration;
            sectionSnapshots = capturedWorld.ensureSnapshots();
            dynamicLights = capturedWorld.dynamicLights;
            capturedSodiumFrame = this.sodiumVisibilityFrames;
            capturedDistantMergeFrame = this.distantMergeFrames;
            if (directVisibility) {
                resetAdmission = true;
                previousRetainedCount = 0;
            } else {
                RetainedAdmissionState admission = capturedWorld.retainedAdmission;
                resetAdmission = admission.requiresReset(
                        maxLights,
                        admissionLimit,
                        cameraX,
                        cameraY,
                        cameraZ
                );
                if (!resetAdmission && admission.lightCount > 0) {
                    previousRetainedCount = admission.lightCount;
                    System.arraycopy(
                            admission.lightIds,
                            0,
                            scratch.previousRetainedOrder,
                            0,
                            previousRetainedCount
                    );
                } else {
                    previousRetainedCount = 0;
                }
            }
        }

        try {
            if (!directVisibility && previousRetainedCount > 0) {
                for (int i = 0; i < previousRetainedCount; i++) {
                    scratch.previousRetainedIds.add(scratch.previousRetainedOrder[i]);
                }
            }

            boolean productionFullPool = maxLights == MAX_FRAME_LIGHTS
                    && admissionLimit == maxLights;
            // Direct snapshots preserve camera relevance all the way through upload: the cluster
            // builder resolves its local cap by ascending upload index. A camera-independent re-sort
            // here would therefore undo visibility-aware selection inside dense overlapping clusters.
            Comparator<AdvancedLight> materialOrder = scratch.resolveMaterialOrder(
                    directVisibility,
                    productionFullPool,
                    cameraX,
                    cameraY,
                    cameraZ
            );
            scratch.candidateComparator.materialOrder = materialOrder;

            int eligibleTotal = 0;
            int visibilityCulled = 0;
            int protectedCandidates = 0;
            TerrainLightVisibility receiverVisibility = directVisibility
                    ? TerrainLightVisibility.forFrame(worldIdentity, frustum)
                    : null;
            int sodiumChecked = 0;
            int sodiumExcluded = 0;

            for (int sectionIndex = 0; sectionIndex < sectionSnapshots.length; sectionIndex++) {
                SectionSnapshot section = sectionSnapshots[sectionIndex];
                List<AdvancedLight> staticLights = section.compactedLights();
                int sectionLightCount = staticLights.size();
                if (directVisibility && sectionLightCount >= SECTION_PREFILTER_MINIMUM_LIGHTS) {
                    DirectLightFrustum.Bounds sectionBounds = section.compactedBounds();
                    if (!frustum.mayIntersect(sectionBounds)) {
                        // Every light in the cached section bound is provably background, including its
                        // one-block guard band. Preserve the exact culled-source count while skipping
                        // the per-light iterator body and frustum classification.
                        visibilityCulled += sectionLightCount;
                        continue;
                    }
                    if (receiverVisibility != null
                            && !receiverVisibility.mayReceiveBounds(
                                    section.sectionKey(),
                                    sectionBounds,
                                    frustum
                            )) {
                        visibilityCulled += sectionLightCount;
                        sodiumChecked += sectionLightCount;
                        sodiumExcluded += sectionLightCount;
                        continue;
                    }
                }
                for (int i = 0; i < sectionLightCount; i++) {
                    AdvancedLight light = staticLights.get(i);
                    DirectLightFrustum.Tier tier = directVisibility
                            ? frustum.classify(light)
                            : DirectLightFrustum.Tier.INTERSECTING;
                    if (directVisibility && tier == DirectLightFrustum.Tier.BACKGROUND) {
                        visibilityCulled++;
                        continue;
                    }
                    if (receiverVisibility != null
                            && mayEnterFrame(scratch, light, tier, maxLights, materialOrder)) {
                        sodiumChecked++;
                        if (!receiverVisibility.mayReceive(light, frustum)) {
                            sodiumExcluded++;
                            visibilityCulled++;
                            continue;
                        }
                    }
                    eligibleTotal++;
                    if (directVisibility && tier == DirectLightFrustum.Tier.INTERSECTING) {
                        protectedCandidates++;
                    }
                    offerFrameCandidate(scratch, light, tier, maxLights, materialOrder);
                    if (!directVisibility) {
                        captureRetainedLight(scratch, light);
                    }
                }
            }

            int dynamicCount = dynamicLights.size();
            for (int i = 0; i < dynamicCount; i++) {
                AdvancedLight light = dynamicLights.get(i);
                DirectLightFrustum.Tier tier = directVisibility
                        ? frustum.classify(light)
                        : DirectLightFrustum.Tier.INTERSECTING;
                if (directVisibility && tier == DirectLightFrustum.Tier.BACKGROUND) {
                    visibilityCulled++;
                    continue;
                }
                eligibleTotal++;
                if (directVisibility && tier == DirectLightFrustum.Tier.INTERSECTING) {
                    protectedCandidates++;
                }
                offerFrameCandidate(scratch, light, tier, maxLights, materialOrder);
                if (!directVisibility) {
                    captureRetainedLight(scratch, light);
                }
            }

            int heapSize = scratch.heapSize;
            if (heapSize > 24) {
                scratch.sortTempUsed = (heapSize >>> 1) + 1;
            }
            int actualSortTempUsed = sortWithScratch(
                    scratch.heap,
                    scratch.sortTemp,
                    heapSize,
                    scratch.candidateComparator
            );
            scratch.sortTempUsed = Math.max(scratch.sortTempUsed, actualSortTempUsed);

            int selectedProtected = 0;
            for (int i = 0; i < heapSize; i++) {
                FrameCandidate candidate = scratch.heap[i];
                scratch.sortedLights[i] = candidate.light;
                if (directVisibility && candidate.tier == DirectLightFrustum.Tier.INTERSECTING) {
                    selectedProtected++;
                }
                candidate.light = null;
                candidate.tier = null;
            }
            scratch.heapSize = 0;
            scratch.sortedCount = heapSize;

            boolean recordedSodiumTelemetry = false;
            if (receiverVisibility != null && BENCHMARK_TELEMETRY_ENABLED) {
                receiverVisibility.record(sodiumChecked, sodiumExcluded, heapSize, capturedSodiumFrame);
                recordedSodiumTelemetry = true;
            }

            final LightFrameSnapshot finalSnapshot;
            final int dropped;
            final int protectedDropped;
            final int finalVisibilityCulled;
            final int retainedCount;
            boolean recordedDistantMergeTelemetry = false;

            if (directVisibility) {
                dropped = eligibleTotal - heapSize;
                protectedDropped = protectedCandidates - selectedProtected;
                finalVisibilityCulled = visibilityCulled;
                retainedCount = 0;
                LightFrameSnapshot snapshot = buildFrameSnapshot(
                        token,
                        capturedEpoch,
                        scratch,
                        scratch.sortedLights,
                        heapSize,
                        dropped
                );
                if (distantGroups == null) {
                    finalSnapshot = snapshot;
                } else {
                    LongPredicate sectionEnclosed = receiverVisibility == null ? null
                            : section -> receiverVisibility.sourceSectionEnclosed(section, frustum);
                    LightFrameSnapshot merged = distantGroups.mergeBroadDistant(
                            snapshot,
                            frustum,
                            sectionEnclosed
                    );
                    if (BENCHMARK_TELEMETRY_ENABLED && distantGroups.distantGroups() > 0) {
                        recordedDistantMergeTelemetry = true;
                        if (capturedDistantMergeFrame % 120L == 0L) {
                            Metallum.LOGGER.info(
                                    "METALLUM_DISTANT_LIGHT_MERGE source={} upload={} distant_groups={} enclosure_weighted_groups={} parallel_groups={} widened_groups={}",
                                    snapshot.lights().size(), merged.lights().size(),
                                    distantGroups.distantGroups(), distantGroups.enclosedGroups(),
                                    distantGroups.parallelGroups(), distantGroups.widenedGroups());
                        }
                    }
                    finalSnapshot = merged;
                }
            } else {
                retainedCount = retainAdmissionPrefix(
                        scratch,
                        resetAdmission,
                        previousRetainedCount,
                        heapSize,
                        admissionLimit,
                        cameraX,
                        cameraY,
                        cameraZ,
                        materialOrder
                );
                if (!scratch.retainedIds.isEmpty()) {
                    scratch.retainedIds.clear();
                }
                int orderedCount = 0;
                for (int i = 0; i < retainedCount; i++) {
                    AdvancedLight retained = scratch.retainedLights[i];
                    long stableId = retained.stableId();
                    if (scratch.retainedIds.add(stableId)) {
                        scratch.orderedLights[orderedCount++] = retained;
                    }
                    scratch.retainedOrderOut[i] = stableId;
                }
                for (int i = 0; i < heapSize && orderedCount < maxLights; i++) {
                    AdvancedLight candidate = scratch.sortedLights[i];
                    if (scratch.retainedIds.add(candidate.stableId())) {
                        scratch.orderedLights[orderedCount++] = candidate;
                    }
                }
                scratch.orderedCount = orderedCount;
                dropped = eligibleTotal - orderedCount;
                protectedDropped = 0;
                finalVisibilityCulled = 0;
                finalSnapshot = buildFrameSnapshot(
                        token,
                        capturedEpoch,
                        scratch,
                        scratch.orderedLights,
                        orderedCount,
                        dropped
                );
            }

            synchronized (this) {
                if (requireHealthy
                        && (!this.healthy || this.admissionGeneration != capturedAdmissionGeneration)) {
                    return null;
                }
                this.frameLightOverflows += dropped;
                this.directVisibilityCulls += finalVisibilityCulled;
                this.protectedFrameLightOverflows += protectedDropped;
                if (recordedSodiumTelemetry) {
                    this.sodiumVisibilityFrames++;
                }
                if (recordedDistantMergeTelemetry) {
                    this.distantMergeFrames++;
                }
                if (this.activeWorld == capturedWorld) {
                    RetainedAdmissionState admission = capturedWorld.retainedAdmission;
                    if (directVisibility) {
                        // Retention must never let an off-frustum incumbent displace a currently intersecting
                        // source after a camera rotation. Keep both the visibility-selected set and its
                        // deterministic camera-relevance order through upload so local cluster overflow does
                        // not reverse that decision.
                        admission.clearIds(maxLights, admissionLimit, cameraX, cameraY, cameraZ);
                    } else {
                        admission.updateFromScratch(
                                maxLights,
                                admissionLimit,
                                cameraX,
                                cameraY,
                                cameraZ,
                                scratch.retainedOrderOut,
                                retainedCount
                        );
                    }
                }
                return finalSnapshot;
            }
        } finally {
            scratch.reset();
        }
    }

    private static LightFrameSnapshot buildFrameSnapshot(
            final LightWorldToken token,
            final long epoch,
            final FrameScratch scratch,
            final AdvancedLight[] lightsArray,
            final int count,
            final int dropped
    ) {
        int staticCount = 0;
        for (int i = 0; i < count; i++) {
            if (lightsArray[i].kind() == LightSourceKind.BLOCK) {
                staticCount++;
            }
        }
        List<AdvancedLight> ordered = count == 0
                ? List.of()
                : scratch.resultView.wrap(lightsArray, count);
        return new LightFrameSnapshot(
                LightFrameSnapshot.CURRENT_VERSION,
                token,
                epoch,
                ordered,
                staticCount,
                count - staticCount,
                dropped
        );
    }

    private static void validateFrameSnapshotRequest(
            final double cameraX,
            final double cameraY,
            final double cameraZ,
            final int maxLights,
            final int admissionLimit
    ) {
        requireFinite(cameraX, "cameraX");
        requireFinite(cameraY, "cameraY");
        requireFinite(cameraZ, "cameraZ");
        if (maxLights < 0 || maxLights > MAX_FRAME_LIGHTS) {
            throw new IllegalArgumentException("maxLights is outside 0.." + MAX_FRAME_LIGHTS);
        }
        if (admissionLimit < 0 || admissionLimit > maxLights) {
            throw new IllegalArgumentException("admissionLimit is outside 0..maxLights");
        }
    }

    private static void captureRetainedLight(
            final FrameScratch scratch,
            final AdvancedLight light
    ) {
        long stableId = light.stableId();
        if (!scratch.previousRetainedIds.contains(stableId)) {
            return;
        }
        AdvancedLight existing = scratch.currentRetained.get(stableId);
        if (existing == null || FrameLightOrder.admissionComparator().compare(light, existing) < 0) {
            scratch.currentRetained.put(stableId, light);
        }
    }

    private static int retainAdmissionPrefix(
            final FrameScratch scratch,
            final boolean resetAdmission,
            final int previousRetainedCount,
            final int candidateCount,
            final int admissionLimit,
            final double cameraX,
            final double cameraY,
            final double cameraZ,
            final Comparator<AdvancedLight> frameOrder
    ) {
        if (admissionLimit == 0 || (candidateCount == 0 && scratch.currentRetained.isEmpty())) {
            return 0;
        }

        if (!scratch.retainedIds.isEmpty()) {
            scratch.retainedIds.clear();
        }
        int retainedCount = 0;
        if (!resetAdmission) {
            for (int i = 0; i < previousRetainedCount; i++) {
                long stableId = scratch.previousRetainedOrder[i];
                AdvancedLight current = scratch.currentRetained.get(stableId);
                if (current != null && retainedCount < admissionLimit
                        && scratch.retainedIds.add(current.stableId())) {
                    scratch.retainedLights[retainedCount++] = current;
                }
            }
        }
        scratch.retainedCount = retainedCount;

        int challengerCount = 0;
        for (int i = 0; i < candidateCount; i++) {
            AdvancedLight candidate = scratch.sortedLights[i];
            if (!scratch.retainedIds.contains(candidate.stableId())) {
                scratch.challengers[challengerCount++] = candidate;
            }
        }
        scratch.challengerCount = challengerCount;

        int challengerIndex = 0;
        while (retainedCount < admissionLimit && challengerIndex < challengerCount) {
            AdvancedLight challenger = scratch.challengers[challengerIndex++];
            if (scratch.retainedIds.add(challenger.stableId())) {
                scratch.retainedLights[retainedCount++] = challenger;
                scratch.retainedCount = retainedCount;
            }
        }
        while (challengerIndex < challengerCount) {
            AdvancedLight challenger = scratch.challengers[challengerIndex++];
            int replacement = replacementIndex(
                    challenger,
                    scratch.retainedLights,
                    retainedCount,
                    cameraX,
                    cameraY,
                    cameraZ,
                    frameOrder
            );
            if (replacement < 0) {
                continue;
            }
            AdvancedLight displaced = scratch.retainedLights[replacement];
            scratch.retainedLights[replacement] = challenger;
            scratch.retainedIds.remove(displaced.stableId());
            scratch.retainedIds.add(challenger.stableId());
        }

        if (retainedCount > 24) {
            scratch.sortLightsTempUsed = (retainedCount >>> 1) + 1;
        }
        int actualLightsScratch = sortWithScratch(
                scratch.retainedLights,
                scratch.sortLightsTemp,
                retainedCount,
                FrameLightOrder.admissionComparator()
        );
        scratch.sortLightsTempUsed = Math.max(scratch.sortLightsTempUsed, actualLightsScratch);
        return retainedCount;
    }

    private static int replacementIndex(
            final AdvancedLight challenger,
            final AdvancedLight[] retained,
            final int retainedCount,
            final double cameraX,
            final double cameraY,
            final double cameraZ,
            final Comparator<AdvancedLight> frameOrder
    ) {
        int replacement = -1;
        for (int index = 0; index < retainedCount; index++) {
            AdvancedLight incumbent = retained[index];
            if (!FrameLightOrder.materiallyOutranks(
                    challenger,
                    incumbent,
                    cameraX,
                    cameraY,
                    cameraZ
            )) {
                continue;
            }
            if (replacement < 0
                    || frameOrder.compare(incumbent, retained[replacement]) > 0) {
                replacement = index;
            }
        }
        return replacement;
    }

    public synchronized LightRegistryTelemetry telemetry() {
        int sections = this.activeWorld == null ? 0 : this.activeWorld.sections.size();
        int dynamic = this.activeWorld == null ? 0 : this.activeWorld.dynamicLights.size();
        return new LightRegistryTelemetry(
                this.worldTransitions,
                this.resourceReloads,
                this.staticTasksStarted,
                this.staticSectionsScanned,
                this.staticStatesScanned,
                this.acceptedPublications,
                this.stalePublications,
                this.discardedCandidates,
                this.blockOverrides,
                this.sectionUnloads,
                this.dynamicFrames,
                this.dynamicCandidates,
                this.residentSectionCapacityDrops,
                this.sectionLightOverflows,
                this.frameLightOverflows,
                this.directVisibilityCulls,
                this.protectedFrameLightOverflows,
                this.registryFailures,
                sections,
                dynamic
        );
    }

    private static <T> void offerTopK(
            final PriorityQueue<T> selected,
            final T candidate,
            final int maxLights,
            final Comparator<T> frameOrder
    ) {
        if (maxLights == 0) {
            return;
        }
        if (selected.size() < maxLights) {
            selected.add(candidate);
            return;
        }
        T worst = selected.peek();
        if (frameOrder.compare(candidate, worst) < 0) {
            selected.remove();
            selected.add(candidate);
        }
    }

    private static int compareFrameCandidates(
            final AdvancedLight leftLight,
            final DirectLightFrustum.Tier leftTier,
            final AdvancedLight rightLight,
            final DirectLightFrustum.Tier rightTier,
            final Comparator<AdvancedLight> materialOrder
    ) {
        boolean leftHeld = leftLight.shadowSourceClass() == LocalShadowSourceClass.CAMERA_HELD;
        boolean rightHeld = rightLight.shadowSourceClass() == LocalShadowSourceClass.CAMERA_HELD;
        if (leftHeld != rightHeld) {
            return leftHeld ? -1 : 1;
        }
        int visibilityOrder = leftTier.compareTo(rightTier);
        return visibilityOrder != 0
                ? visibilityOrder
                : materialOrder.compare(leftLight, rightLight);
    }

    private static boolean mayEnterFrame(
            final FrameScratch scratch,
            final AdvancedLight light,
            final DirectLightFrustum.Tier tier,
            final int maxLights,
            final Comparator<AdvancedLight> materialOrder
    ) {
        if (maxLights == 0) {
            return false;
        }
        if (scratch.heapSize < maxLights) {
            return true;
        }
        FrameCandidate worst = scratch.heap[0];
        return compareFrameCandidates(light, tier, worst.light, worst.tier, materialOrder) < 0;
    }

    private static void offerFrameCandidate(
            final FrameScratch scratch,
            final AdvancedLight light,
            final DirectLightFrustum.Tier tier,
            final int maxLights,
            final Comparator<AdvancedLight> materialOrder
    ) {
        if (maxLights == 0) {
            return;
        }
        FrameCandidate[] heap = scratch.heap;
        int size = scratch.heapSize;
        if (size < maxLights) {
            FrameCandidate candidate = heap[size];
            candidate.light = light;
            candidate.tier = tier;
            siftUpCandidate(heap, size, candidate, materialOrder);
            scratch.heapSize = size + 1;
            return;
        }
        FrameCandidate worst = heap[0];
        if (compareFrameCandidates(light, tier, worst.light, worst.tier, materialOrder) < 0) {
            worst.light = light;
            worst.tier = tier;
            siftDownCandidate(heap, 0, size, worst, materialOrder);
        }
    }

    private static void siftUpCandidate(
            final FrameCandidate[] heap,
            int index,
            final FrameCandidate target,
            final Comparator<AdvancedLight> materialOrder
    ) {
        while (index > 0) {
            int parent = (index - 1) >>> 1;
            FrameCandidate parentCandidate = heap[parent];
            // Max-heap by selectionOrder: parent stays >= child (worse or equal).
            if (compareFrameCandidates(
                    target.light, target.tier,
                    parentCandidate.light, parentCandidate.tier,
                    materialOrder
            ) <= 0) {
                break;
            }
            heap[index] = parentCandidate;
            index = parent;
        }
        heap[index] = target;
    }

    private static void siftDownCandidate(
            final FrameCandidate[] heap,
            int index,
            final int heapSize,
            final FrameCandidate target,
            final Comparator<AdvancedLight> materialOrder
    ) {
        int half = heapSize >>> 1;
        while (index < half) {
            int child = (index << 1) + 1;
            FrameCandidate worstChild = heap[child];
            int right = child + 1;
            if (right < heapSize && compareFrameCandidates(
                    heap[right].light, heap[right].tier,
                    worstChild.light, worstChild.tier,
                    materialOrder
            ) > 0) {
                child = right;
                worstChild = heap[right];
            }
            if (compareFrameCandidates(
                    target.light, target.tier,
                    worstChild.light, worstChild.tier,
                    materialOrder
            ) >= 0) {
                break;
            }
            heap[index] = worstChild;
            index = child;
        }
        heap[index] = target;
    }

    private static <T> int sortWithScratch(
            final T[] array,
            final T[] scratch,
            final int count,
            final Comparator<? super T> comparator
    ) {
        if (count <= 1) {
            return 0;
        }
        return mergeSortWithScratch(array, scratch, 0, count, comparator);
    }

    private static <T> int mergeSortWithScratch(
            final T[] array,
            final T[] scratch,
            final int from,
            final int to,
            final Comparator<? super T> comparator
    ) {
        int len = to - from;
        if (len <= 24) {
            for (int i = from + 1; i < to; i++) {
                T key = array[i];
                int j = i - 1;
                while (j >= from && comparator.compare(array[j], key) > 0) {
                    array[j + 1] = array[j];
                    j--;
                }
                array[j + 1] = key;
            }
            return 0;
        }
        int mid = (from + to) >>> 1;
        int maxScratch = mergeSortWithScratch(array, scratch, from, mid, comparator);
        maxScratch = Math.max(maxScratch, mergeSortWithScratch(array, scratch, mid, to, comparator));
        if (comparator.compare(array[mid - 1], array[mid]) <= 0) {
            return maxScratch;
        }
        int leftLen = mid - from;
        System.arraycopy(array, from, scratch, 0, leftLen);
        int left = 0;
        int right = mid;
        int out = from;
        while (left < leftLen && right < to) {
            if (comparator.compare(scratch[left], array[right]) <= 0) {
                array[out++] = scratch[left++];
            } else {
                array[out++] = array[right++];
            }
        }
        if (left < leftLen) {
            System.arraycopy(scratch, left, array, out, leftLen - left);
        }
        return Math.max(maxScratch, leftLen);
    }

    private static final class FrameCandidate {
        private AdvancedLight light;
        private DirectLightFrustum.Tier tier;
    }

    private static final class CandidateComparator implements Comparator<FrameCandidate> {
        private Comparator<AdvancedLight> materialOrder;

        @Override
        public int compare(final FrameCandidate left, final FrameCandidate right) {
            return compareFrameCandidates(
                    left.light, left.tier,
                    right.light, right.tier,
                    this.materialOrder
            );
        }
    }

    private static final class ScratchListView extends AbstractList<AdvancedLight> implements RandomAccess {
        private AdvancedLight[] elements;
        private int size;

        private ScratchListView wrap(final AdvancedLight[] elements, final int size) {
            this.elements = elements;
            this.size = size;
            return this;
        }

        private void reset() {
            this.elements = null;
            this.size = 0;
        }

        @Override
        public AdvancedLight get(final int index) {
            if (index < 0 || index >= this.size) {
                throw new IndexOutOfBoundsException(index);
            }
            return this.elements[index];
        }

        @Override
        public int size() {
            return this.size;
        }

        @Override
        public Object[] toArray() {
            return Arrays.copyOf(this.elements, this.size, Object[].class);
        }
    }

    private static final class FrameScratch {
        private final FrameCandidate[] heap = new FrameCandidate[MAX_FRAME_LIGHTS];
        private final FrameCandidate[] sortTemp = new FrameCandidate[MAX_FRAME_LIGHTS];
        private final AdvancedLight[] sortedLights = new AdvancedLight[MAX_FRAME_LIGHTS];
        private final AdvancedLight[] retainedLights = new AdvancedLight[MAX_FRAME_LIGHTS];
        private final AdvancedLight[] challengers = new AdvancedLight[MAX_FRAME_LIGHTS];
        private final AdvancedLight[] orderedLights = new AdvancedLight[MAX_FRAME_LIGHTS];
        private final AdvancedLight[] sortLightsTemp = new AdvancedLight[MAX_FRAME_LIGHTS];
        private final long[] previousRetainedOrder = new long[MAX_FRAME_LIGHTS];
        private final long[] retainedOrderOut = new long[MAX_FRAME_LIGHTS];
        private final LongOpenHashSet previousRetainedIds = new LongOpenHashSet(MAX_FRAME_LIGHTS);
        private final LongOpenHashSet retainedIds = new LongOpenHashSet(MAX_FRAME_LIGHTS);
        private final Long2ObjectOpenHashMap<AdvancedLight> currentRetained =
                new Long2ObjectOpenHashMap<>(MAX_FRAME_LIGHTS);
        private final CandidateComparator candidateComparator = new CandidateComparator();
        private final ScratchListView resultView = new ScratchListView();

        private int heapSize;
        private int sortedCount;
        private int retainedCount;
        private int challengerCount;
        private int orderedCount;
        private int sortTempUsed;
        private int sortLightsTempUsed;

        private int cachedOrderMode = -1;
        private double cachedCameraX = Double.NaN;
        private double cachedCameraY = Double.NaN;
        private double cachedCameraZ = Double.NaN;
        private Comparator<AdvancedLight> cachedMaterialOrder;

        private FrameScratch() {
            for (int i = 0; i < MAX_FRAME_LIGHTS; i++) {
                this.heap[i] = new FrameCandidate();
            }
        }

        private Comparator<AdvancedLight> resolveMaterialOrder(
                final boolean directVisibility,
                final boolean productionFullPool,
                final double cameraX,
                final double cameraY,
                final double cameraZ
        ) {
            int mode = directVisibility ? 0 : (!productionFullPool ? 1 : 2);
            if (mode == 2) {
                return FrameLightOrder.admissionComparator();
            }
            if (this.cachedOrderMode == mode
                    && Double.compare(this.cachedCameraX, cameraX) == 0
                    && Double.compare(this.cachedCameraY, cameraY) == 0
                    && Double.compare(this.cachedCameraZ, cameraZ) == 0) {
                return this.cachedMaterialOrder;
            }
            Comparator<AdvancedLight> order = mode == 0
                    ? FrameLightOrder.directComparator(cameraX, cameraY, cameraZ)
                    : FrameLightOrder.comparator(cameraX, cameraY, cameraZ);
            this.cachedOrderMode = mode;
            this.cachedCameraX = cameraX;
            this.cachedCameraY = cameraY;
            this.cachedCameraZ = cameraZ;
            this.cachedMaterialOrder = order;
            return order;
        }

        private void reset() {
            if (this.heapSize > 0) {
                for (int i = 0; i < this.heapSize; i++) {
                    this.heap[i].light = null;
                    this.heap[i].tier = null;
                }
                this.heapSize = 0;
            }
            if (this.sortTempUsed > 0) {
                Arrays.fill(this.sortTemp, 0, Math.min(this.sortTempUsed, this.sortTemp.length), null);
                this.sortTempUsed = 0;
            }
            if (this.sortedCount > 0) {
                Arrays.fill(this.sortedLights, 0, this.sortedCount, null);
                this.sortedCount = 0;
            }
            if (this.retainedCount > 0) {
                Arrays.fill(this.retainedLights, 0, this.retainedCount, null);
                this.retainedCount = 0;
            }
            if (this.challengerCount > 0) {
                Arrays.fill(this.challengers, 0, this.challengerCount, null);
                this.challengerCount = 0;
            }
            if (this.orderedCount > 0) {
                Arrays.fill(this.orderedLights, 0, this.orderedCount, null);
                this.orderedCount = 0;
            }
            if (this.sortLightsTempUsed > 0) {
                Arrays.fill(
                        this.sortLightsTemp,
                        0,
                        Math.min(this.sortLightsTempUsed, this.sortLightsTemp.length),
                        null
                );
                this.sortLightsTempUsed = 0;
            }
            this.resultView.reset();
            this.candidateComparator.materialOrder = null;
            if (!this.previousRetainedIds.isEmpty()) {
                this.previousRetainedIds.clear();
            }
            if (!this.retainedIds.isEmpty()) {
                this.retainedIds.clear();
            }
            if (!this.currentRetained.isEmpty()) {
                this.currentRetained.clear();
            }
        }
    }

    private void retireActiveWorld() {
        WorldState world = this.activeWorld;
        if (world == null) {
            return;
        }
        Long2LongOpenHashMap owners = new Long2LongOpenHashMap();
        owners.defaultReturnValue(0L);
        for (Long2ObjectMap.Entry<SectionState> entry : Long2ObjectMaps.fastIterable(world.sections)) {
            if (entry.getValue().ownerToken != 0L) {
                owners.put(entry.getLongKey(), entry.getValue().ownerToken);
            }
        }
        this.retiredWorld = owners.isEmpty()
                ? null
                : new RetiredWorld(world.identity, world.token.dimensionId(), owners);
        this.activeWorld = null;
    }

    private void restoreRetiredOwners(final WorldState target) {
        RetiredWorld retired = this.retiredWorld;
        this.retiredWorld = null;
        if (retired == null
                || retired.identity != target.identity
                || !retired.dimensionId.equals(target.token.dimensionId())) {
            return;
        }
        for (Long2LongMap.Entry entry : Long2LongMaps.fastIterable(retired.owners)) {
            SectionState section = new SectionState(entry.getLongKey());
            section.ownerToken = entry.getLongValue();
            target.sections.put(entry.getLongKey(), section);
        }
    }

    private static void copyLifecycleOwners(
            final WorldState source,
            final WorldState target
    ) {
        for (Long2ObjectMap.Entry<SectionState> entry : Long2ObjectMaps.fastIterable(source.sections)) {
            long ownerToken = entry.getValue().ownerToken;
            if (ownerToken != 0L) {
                SectionState section = new SectionState(entry.getLongKey());
                section.ownerToken = ownerToken;
                target.sections.put(entry.getLongKey(), section);
            }
        }
    }

    private WorldState requireActive(final LightWorldToken token) {
        if (this.activeWorld == null || !this.activeWorld.token.equals(token)) {
            throw new IllegalStateException("Light world token is no longer active");
        }
        return this.activeWorld;
    }

    private static void requireWorldIdentity(final Object worldIdentity) {
        if (worldIdentity == null) {
            throw new NullPointerException("worldIdentity");
        }
    }

    private static void requireDimension(final String dimensionId) {
        if (dimensionId == null || dimensionId.isBlank()) {
            throw new IllegalArgumentException("dimensionId must not be blank");
        }
    }

    private static void requireFinite(final double value, final String name) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException(name + " must be finite");
        }
    }

    private static final class RetainedAdmissionState {
        private static final long[] EMPTY_IDS = new long[0];

        private boolean initialized;
        private int maxLights;
        private int admissionLimit;
        private double cameraX;
        private double cameraY;
        private double cameraZ;
        private long[] lightIds = EMPTY_IDS;
        private int lightCount;

        private boolean requiresReset(
                final int nextMaxLights,
                final int nextAdmissionLimit,
                final double nextCameraX,
                final double nextCameraY,
                final double nextCameraZ
        ) {
            if (!this.initialized
                    || this.maxLights != nextMaxLights
                    || this.admissionLimit != nextAdmissionLimit) {
                return true;
            }
            double dx = nextCameraX - this.cameraX;
            double dy = nextCameraY - this.cameraY;
            double dz = nextCameraZ - this.cameraZ;
            return dx * dx + dy * dy + dz * dz
                    > RETAINED_ADMISSION_CAMERA_CUT_DISTANCE_SQUARED;
        }

        private void clearIds(
                final int nextMaxLights,
                final int nextAdmissionLimit,
                final double nextCameraX,
                final double nextCameraY,
                final double nextCameraZ
        ) {
            this.initialized = true;
            this.maxLights = nextMaxLights;
            this.admissionLimit = nextAdmissionLimit;
            this.cameraX = nextCameraX;
            this.cameraY = nextCameraY;
            this.cameraZ = nextCameraZ;
            this.lightCount = 0;
        }

        private void updateFromScratch(
                final int nextMaxLights,
                final int nextAdmissionLimit,
                final double nextCameraX,
                final double nextCameraY,
                final double nextCameraZ,
                final long[] ids,
                final int count
        ) {
            this.initialized = true;
            this.maxLights = nextMaxLights;
            this.admissionLimit = nextAdmissionLimit;
            this.cameraX = nextCameraX;
            this.cameraY = nextCameraY;
            this.cameraZ = nextCameraZ;
            if (count > 0) {
                if (this.lightIds.length < count) {
                    int nextCapacity = Math.min(
                            MAX_FRAME_LIGHTS,
                            Math.max(count, Math.max(64, this.lightIds.length << 1))
                    );
                    this.lightIds = new long[nextCapacity];
                }
                System.arraycopy(ids, 0, this.lightIds, 0, count);
            }
            this.lightCount = count;
        }
    }

    private record SectionSnapshot(
            long sectionKey,
            List<AdvancedLight> compactedLights,
            DirectLightFrustum.@Nullable Bounds compactedBounds
    ) {
    }

    private static final class WorldState {
        private final Object identity;
        private final LightWorldToken token;
        private final Long2ObjectLinkedOpenHashMap<SectionState> sections =
                new Long2ObjectLinkedOpenHashMap<>();
        private final RetainedAdmissionState retainedAdmission = new RetainedAdmissionState();
        private long epoch = 1L;
        /** Camera-independent BLOCK/STATIC_CACHE mutation epoch; dynamic frames cannot advance it. */
        private long staticEpoch = 1L;
        private long blockLightReductionEpoch;
        private final long[] reductionEpochs = new long[GI_REDUCTION_HISTORY_LIMIT];
        private final long[] reductionSections = new long[GI_REDUCTION_HISTORY_LIMIT];
        private int nextReduction;
        private long overwrittenReductionEpoch;
        private List<AdvancedLight> dynamicLights = List.of();
        private SectionSnapshot[] cachedSnapshots = EMPTY_SECTION_SNAPSHOTS;
        private boolean snapshotsDirty;

        private WorldState(final Object identity, final LightWorldToken token) {
            this.identity = identity;
            this.token = token;
        }

        private void recordLightReduction(final long sectionKey) {
            this.overwrittenReductionEpoch = this.reductionEpochs[this.nextReduction];
            this.reductionEpochs[this.nextReduction] = this.staticEpoch;
            this.reductionSections[this.nextReduction] = sectionKey;
            this.blockLightReductionEpoch = this.staticEpoch;
            this.nextReduction = (this.nextReduction + 1) % GI_REDUCTION_HISTORY_LIMIT;
        }

        private SectionSnapshot[] ensureSnapshots() {
            if (!this.snapshotsDirty) {
                return this.cachedSnapshots;
            }
            if (this.sections.isEmpty()) {
                this.cachedSnapshots = EMPTY_SECTION_SNAPSHOTS;
                this.snapshotsDirty = false;
                return this.cachedSnapshots;
            }
            String dimensionId = this.token.dimensionId();
            SectionSnapshot[] built = new SectionSnapshot[this.sections.size()];
            int count = 0;
            for (SectionState section : this.sections.values()) {
                SectionSnapshot snapshot = section.snapshot(dimensionId);
                if (!snapshot.compactedLights().isEmpty()) {
                    built[count++] = snapshot;
                }
            }
            this.cachedSnapshots = count == built.length ? built : Arrays.copyOf(built, count);
            this.snapshotsDirty = false;
            return this.cachedSnapshots;
        }
    }

    private static final class SectionState {
        private final long sectionKey;
        private Int2ObjectMap<AdvancedLight> base = Int2ObjectMaps.emptyMap();
        private @Nullable Int2ObjectOpenHashMap<BlockOverride> overrides;
        private List<AdvancedLight> compactedLights = List.of();
        private DirectLightFrustum.@Nullable Bounds compactedBounds;
        private @Nullable SectionSnapshot snapshot;
        private boolean compactionDirty = true;
        private long baseEpoch;
        private long ownerToken;

        private SectionState(final long sectionKey) {
            this.sectionKey = sectionKey;
        }

        private boolean hasSourceAt(int localIndex) {
            BlockOverride override = this.overrides == null ? null : this.overrides.get(localIndex);
            return override == null ? this.base.containsKey(localIndex) : override.light != null;
        }

        private boolean hasSourceOverrides() {
            if (!hasOverrides()) return false;
            // A late base may contain a source under a previously dark tombstone.
            // Pruning it on a subsequent publication can expose that source.
            for (Int2ObjectMap.Entry<BlockOverride> entry : Int2ObjectMaps.fastIterable(this.overrides)) {
                if (entry.getValue().sourceChange || this.base.containsKey(entry.getIntKey())) return true;
            }
            return false;
        }

        private boolean hasOverrides() {
            return this.overrides != null && !this.overrides.isEmpty();
        }

        private boolean hasSurvivingOverrides(final long taskBaseEpoch) {
            if (this.overrides == null || this.overrides.isEmpty()) {
                return false;
            }
            for (BlockOverride override : this.overrides.values()) {
                if (override.epoch > taskBaseEpoch) {
                    return true;
                }
            }
            return false;
        }

        private void pruneOverridesAtOrBefore(final long taskBaseEpoch) {
            if (this.overrides == null || this.overrides.isEmpty()) {
                return;
            }
            ObjectIterator<Int2ObjectMap.Entry<BlockOverride>> iterator =
                    this.overrides.int2ObjectEntrySet().fastIterator();
            while (iterator.hasNext()) {
                if (iterator.next().getValue().epoch <= taskBaseEpoch) {
                    iterator.remove();
                }
            }
        }

        private void putOverride(final int localIndex, final BlockOverride override) {
            if (this.overrides == null) {
                this.overrides = new Int2ObjectOpenHashMap<>(4);
            }
            this.overrides.put(localIndex, override);
        }

        private SectionSnapshot snapshot(final String dimensionId) {
            if (this.compactionDirty || this.snapshot == null) {
                this.compactedLights(dimensionId);
            }
            return this.snapshot;
        }

        private List<AdvancedLight> compactedLights(final String dimensionId) {
            if (!this.compactionDirty && this.snapshot != null) {
                return this.compactedLights;
            }
            int overrideSize = this.overrides == null ? 0 : this.overrides.size();
            List<AdvancedLight> effective = new ArrayList<>(this.base.size() + overrideSize);
            if (!this.base.isEmpty()) {
                for (Int2ObjectMap.Entry<AdvancedLight> entry : Int2ObjectMaps.fastIterable(this.base)) {
                    BlockOverride override = this.overrides == null ? null : this.overrides.get(entry.getIntKey());
                    AdvancedLight light = override == null ? entry.getValue() : override.light;
                    if (light != null) {
                        effective.add(light);
                    }
                }
            }
            if (overrideSize > 0) {
                for (Int2ObjectMap.Entry<BlockOverride> entry : Int2ObjectMaps.fastIterable(this.overrides)) {
                    if (!this.base.containsKey(entry.getIntKey()) && entry.getValue().light != null) {
                        effective.add(entry.getValue().light);
                    }
                }
            }
            long startCompaction = BENCHMARK_TELEMETRY_ENABLED ? System.nanoTime() : 0L;
            List<AdvancedLight> compacted = effective.isEmpty()
                    ? List.of()
                    : DenseBlockLightCompactor.compact(dimensionId, effective).lights();
            DirectLightFrustum.Bounds bounds = compacted.size() < SECTION_PREFILTER_MINIMUM_LIGHTS
                    ? null
                    : DirectLightFrustum.boundsOf(compacted);
            if (BENCHMARK_TELEMETRY_ENABLED) {
                AdvancedLightRegistry.global().recordCompactionTime(System.nanoTime() - startCompaction);
            }
            this.installCleanCompaction(compacted, bounds);
            return this.compactedLights;
        }

        private void installCleanCompaction(
                final List<AdvancedLight> lights,
                final DirectLightFrustum.@Nullable Bounds bounds
        ) {
            this.compactedLights = lights;
            this.compactedBounds = bounds;
            this.snapshot = new SectionSnapshot(this.sectionKey, lights, bounds);
            this.compactionDirty = false;
        }

        private void invalidateCompaction() {
            this.compactedLights = List.of();
            this.compactedBounds = null;
            this.snapshot = null;
            this.compactionDirty = true;
        }
    }

    private static final class RetiredWorld {
        private final Object identity;
        private final String dimensionId;
        private final Long2LongOpenHashMap owners;

        private RetiredWorld(
                final Object identity,
                final String dimensionId,
                final Long2LongOpenHashMap owners
        ) {
            this.identity = identity;
            this.dimensionId = dimensionId;
            this.owners = owners;
        }
    }

    private record BlockOverride(long epoch, AdvancedLight light, boolean sourceChange) {
    }

    private static final Object telemetryLock = new Object();
    private static final boolean BENCHMARK_TELEMETRY_ENABLED = System.getenv("METALLUM_BENCHMARK") != null;
    private static double accumLightExtractionNanos = 0;
    private static double accumSnapshotBuildNanos = 0;
    private static long accumRawLights = 0;
    private static long accumCompactedLights = 0;
    private static long accumUploadedLights = 0;
    private static long telemetryFrameCount = 0;
    private static double maxLightExtractionNanos = 0;
    private static double maxSnapshotBuildNanos = 0;

    public static boolean benchmarkTelemetryEnabled() {
        return BENCHMARK_TELEMETRY_ENABLED;
    }

    public void recordCompactionTime(final long durationNanos) {
        if (!BENCHMARK_TELEMETRY_ENABLED) {
            return;
        }
        synchronized (telemetryLock) {
            accumLightExtractionNanos += durationNanos;
            if (durationNanos > maxLightExtractionNanos) {
                maxLightExtractionNanos = durationNanos;
            }
        }
    }

    public void recordBenchmarkFrameTelemetry(final LightFrameSnapshot snapshot, final long buildDurationNanos) {
        if (!BENCHMARK_TELEMETRY_ENABLED) {
            return;
        }
        long rawCount = 0;
        long compactedCount = 0;
        synchronized (this) {
            if (this.activeWorld != null) {
                for (SectionState section : this.activeWorld.sections.values()) {
                    rawCount += section.base.size() + (section.overrides == null ? 0 : section.overrides.size());
                    compactedCount += section.compactedLights.size();
                }
                rawCount += this.activeWorld.dynamicLights.size();
                compactedCount += this.activeWorld.dynamicLights.size();
            }
        }
        synchronized (telemetryLock) {
            accumSnapshotBuildNanos += buildDurationNanos;
            if (buildDurationNanos > maxSnapshotBuildNanos) {
                maxSnapshotBuildNanos = buildDurationNanos;
            }
            telemetryFrameCount++;
            accumRawLights += rawCount;
            accumCompactedLights += compactedCount;
            accumUploadedLights += snapshot.lights().size();
        }
    }

    public void resetBenchmarkTelemetry() {
        if (!BENCHMARK_TELEMETRY_ENABLED) {
            return;
        }
        synchronized (telemetryLock) {
            accumLightExtractionNanos = 0;
            accumSnapshotBuildNanos = 0;
            accumRawLights = 0;
            accumCompactedLights = 0;
            accumUploadedLights = 0;
            telemetryFrameCount = 0;
            maxLightExtractionNanos = 0;
            maxSnapshotBuildNanos = 0;
        }
    }

    public static String getTelemetryString() {
        if (!BENCHMARK_TELEMETRY_ENABLED) {
            return "disabled";
        }
        synchronized (telemetryLock) {
            if (telemetryFrameCount == 0) {
                return "frames=0";
            }
            double avgExtractionMs = (accumLightExtractionNanos / telemetryFrameCount) / 1_000_000.0;
            double maxExtractionMs = maxLightExtractionNanos / 1_000_000.0;
            double avgBuildMs = (accumSnapshotBuildNanos / telemetryFrameCount) / 1_000_000.0;
            double maxBuildMs = maxSnapshotBuildNanos / 1_000_000.0;
            double avgRaw = (double) accumRawLights / telemetryFrameCount;
            double avgCompacted = (double) accumCompactedLights / telemetryFrameCount;
            double avgUploaded = (double) accumUploadedLights / telemetryFrameCount;
            return String.format(
                "frames=%d light_extraction_avg_ms=%.6f light_extraction_max_ms=%.6f snapshot_build_avg_ms=%.6f snapshot_build_max_ms=%.6f raw_lights_avg=%.2f compacted_lights_avg=%.2f uploaded_lights_avg=%.2f",
                telemetryFrameCount, avgExtractionMs, maxExtractionMs, avgBuildMs, maxBuildMs, avgRaw, avgCompacted, avgUploaded
            );
        }
    }
}
