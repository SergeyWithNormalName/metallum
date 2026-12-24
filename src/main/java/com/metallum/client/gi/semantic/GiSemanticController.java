package com.metallum.client.gi.semantic;

import com.metallum.Metallum;
import com.metallum.client.gi.field.GiFieldCandidateBudget;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Accepted-output owner. It stores bounded field truth and never reads mutable live world state. */
public final class GiSemanticController {
    private static final boolean CAUSAL_RETRY_DIAGNOSTIC =
            "1".equals(System.getenv("METALLUM_REFLECTION_GI_CAUSAL_DIAGNOSTIC"));

    public record CausalRetryEvent(String kind, String phase, int phaseFrame, int measuredFrame,
            long eventNanos, long worldGeneration, long clipmapGeneration, long sectionKey, long revision) { }

    public record Telemetry(
            long accepted, long stale, long outside, long capacityRejected, long discarded,
            long resets, long palettePublications, int worlds, int residentSectionTags,
            long budgetCaptureMisses, long budgetCaptureRetryCompletions,
            long budgetCaptureRetryOverflows, int pendingBudgetCaptureRetries,
            GiFieldCandidateBudget.Snapshot candidateBudget
    ) {
    }

    private static final GiSemanticController GLOBAL = new GiSemanticController();

    private final IdentityHashMap<Object, WorldState> worlds = new IdentityHashMap<>();
    private final GiFieldCandidateBudget candidateBudget;
    @Nullable private WorldState soleWorldState;
    private long nextWorldGeneration;
    private long nextResourceEpoch;
    private long nextOwnerToken;
    // Never reset/reuse physical IDs on scroll, disposal, palette or world replacement.
    private long nextReflectionPhysicalIdentifier;
    private long materialEpoch = 1L;
    private List<GiSemanticPalette.Seed> atlasSeeds;
    private long accepted;
    private long stale;
    private long outside;
    private long capacityRejected;
    private long discarded;
    private long resets;
    private long palettePublications;
    private long budgetCaptureMisses;
    private long budgetCaptureRetryCompletions;
    private long budgetCaptureRetryOverflows;
    private String causalPhase = CAUSAL_RETRY_DIAGNOSTIC ? "ROUTE_SETUP" : "NOT_STARTED";
    private int causalPhaseFrame = CAUSAL_RETRY_DIAGNOSTIC ? 0 : -1;
    private int causalMeasuredFrame = -1;
    private int causalEventLogCount;
    private final Set<String> causalCaptureWindowKeys = new HashSet<>();
    private final ArrayDeque<CausalRetryEvent> causalCaptureEvents = new ArrayDeque<>(6);

    public GiSemanticController() {
        this(new GiFieldCandidateBudget());
    }

    public GiSemanticController(final GiFieldCandidateBudget candidateBudget) {
        this.candidateBudget = Objects.requireNonNull(candidateBudget, "candidateBudget");
    }

    public static GiSemanticController global() { return GLOBAL; }

    /** Diagnostic-only run-phase clock and bounded first-event-per-phase capture triggers. */
    public synchronized void setCausalFrame(
            final String phase, final int phaseFrame, final int measuredFrame
    ) {
        if (CAUSAL_RETRY_DIAGNOSTIC && phaseFrame >= 0) {
            this.causalPhase = Objects.requireNonNull(phase, "phase");
            this.causalPhaseFrame = phaseFrame;
            this.causalMeasuredFrame = measuredFrame;
        }
    }

    @Nullable
    public synchronized CausalRetryEvent pollCausalRetryCaptureEvent() {
        if (!CAUSAL_RETRY_DIAGNOSTIC) return null;
        return this.causalCaptureEvents.pollFirst();
    }

    private void recordCausalRetryEvent(final String kind, final GiSemanticSectionTask task,
            final String outcome) {
        if (!CAUSAL_RETRY_DIAGNOSTIC || this.causalPhaseFrame < 0) return;
        long now = System.nanoTime();
        CausalRetryEvent event = new CausalRetryEvent(kind, this.causalPhase,
                this.causalPhaseFrame, this.causalMeasuredFrame, now,
                task.world().worldGeneration(), task.clipmapGeneration(), task.sectionKey(), task.revision());
        boolean firstWindow = this.causalCaptureWindowKeys.add(event.phase() + ":" + kind);
        if (firstWindow) {
            this.causalCaptureEvents.addLast(event);
        }
        if (this.causalEventLogCount < 128) {
            this.causalEventLogCount++;
            Metallum.LOGGER.info(
                    "METALLUM_REFLECTION_GI_CAUSAL_EVENT type={} phase={} phase_frame={} measured_frame={} event_nanos={} "
                            + "world_generation={} clipmap_generation={} section_key={} revision={} "
                            + "outcome={} first_capture_window={}",
                    kind, event.phase(), event.phaseFrame(), event.measuredFrame(),
                    event.eventNanos(), event.worldGeneration(),
                    event.clipmapGeneration(), event.sectionKey(), event.revision(), outcome, firstWindow);
        } else if (this.causalEventLogCount == 128) {
            this.causalEventLogCount++;
            Metallum.LOGGER.info("METALLUM_REFLECTION_GI_CAUSAL_EVENT_LIMIT max_events=128");
        }
    }

    public synchronized GiSemanticWorldToken openWorld(final Object world, final String dimensionId) {
        return openWorld(world, dimensionId, 0, 0, 0);
    }

    /** Opens a world with the render camera origin already established before any task is stamped. */
    public synchronized GiSemanticWorldToken openWorld(
            final Object world,
            final String dimensionId,
            final int cameraX,
            final int cameraY,
            final int cameraZ
    ) {
        Objects.requireNonNull(world, "world");
        requireDimension(dimensionId);
        WorldState current = this.worlds.get(world);
        if (current != null && current.token.dimensionId().equals(dimensionId)) return current.token;
        if (current != null) {
            this.worlds.remove(world);
            this.resets++;
        }
        GiSemanticWorldToken token = new GiSemanticWorldToken(
                ++this.nextWorldGeneration, Math.max(1L, ++this.nextResourceEpoch),
                this.materialEpoch, dimensionId
        );
        List<GiSemanticPalette.Seed> seeds = this.atlasSeeds == null ? List.of() : this.atlasSeeds;
        GiSemanticPalette palette = GiSemanticPalette.build(1L, token.resourceEpoch(), token.materialEpoch(), seeds);
        this.worlds.put(world, new WorldState(
                token, palette, this.atlasSeeds != null, cameraX, cameraY, cameraZ,
                this::nextReflectionPhysicalIdentifier
        ));
        refreshSoleWorldState();
        return token;
    }

    public synchronized GiSemanticWorldToken reloadWorld(final Object world, final String dimensionId) {
        return beginResourceReload(world, dimensionId);
    }

    /**
     * Starts a resource reload without advancing the material epoch. The replacement token rejects
     * every pre-reload task, and no new task is admitted before a complete atlas palette is published.
     */
    public synchronized GiSemanticWorldToken beginResourceReload(final Object world, final String dimensionId) {
        Objects.requireNonNull(world, "world");
        requireDimension(dimensionId);
        WorldState old = this.worlds.get(world);
        int cameraX = old == null ? 0 : old.cameraX;
        int cameraY = old == null ? 0 : old.cameraY;
        int cameraZ = old == null ? 0 : old.cameraZ;
        long paletteGeneration = old == null ? 1L : Math.incrementExact(old.palette.generation());
        this.nextWorldGeneration = Math.incrementExact(this.nextWorldGeneration);
        this.nextResourceEpoch = Math.max(
                1L, Math.incrementExact(this.nextResourceEpoch)
        );
        GiSemanticWorldToken token = new GiSemanticWorldToken(
                this.nextWorldGeneration,
                this.nextResourceEpoch,
                this.materialEpoch, dimensionId
        );
        GiSemanticPalette blockedPalette = GiSemanticPalette.build(
                paletteGeneration, token.resourceEpoch(), token.materialEpoch(), List.of()
        );
        this.atlasSeeds = null;
        if (old == null) {
            this.worlds.put(world, new WorldState(
                    token, blockedPalette, false, cameraX, cameraY, cameraZ,
                    this::nextReflectionPhysicalIdentifier
            ));
            refreshSoleWorldState();
        } else {
            old.token = token;
            old.palette = blockedPalette;
            old.paletteReady = false;
            old.captureRetries.clear();
            old.revisions.clear();
            old.newestOwners.clear();
            old.reflectionPhysicalSources.clear();
            old.assembler.reset(token, blockedPalette, cameraX, cameraY, cameraZ);
        }
        this.resets++;
        return token;
    }

    public synchronized void closeWorld(final Object world) {
        if (this.worlds.remove(world) != null) {
            refreshSoleWorldState();
            this.resets++;
        }
    }

    /** Compatibility invalidation used before a full atlas palette is available; no task is admitted. */
    public synchronized void advanceMaterialAtlasEpoch() {
        long nextMaterialEpoch = Math.incrementExact(this.materialEpoch);
        IdentityHashMap<Object, GiSemanticPalette> nextPalettes = new IdentityHashMap<>();
        for (Map.Entry<Object, WorldState> entry : this.worlds.entrySet()) {
            WorldState old = entry.getValue();
            nextPalettes.put(entry.getKey(), GiSemanticPalette.build(
                    Math.incrementExact(old.palette.generation()), old.token.resourceEpoch(),
                    nextMaterialEpoch, List.of()
            ));
        }
        this.materialEpoch = nextMaterialEpoch;
        this.atlasSeeds = null;
        for (Map.Entry<Object, WorldState> entry : this.worlds.entrySet()) {
            WorldState old = entry.getValue();
            GiSemanticWorldToken token = new GiSemanticWorldToken(
                    old.token.worldGeneration(), old.token.resourceEpoch(), this.materialEpoch,
                    old.token.dimensionId()
            );
            GiSemanticPalette palette = nextPalettes.get(entry.getKey());
            old.token = token;
            old.palette = palette;
            old.paletteReady = false;
            old.captureRetries.clear();
            old.revisions.clear();
            old.newestOwners.clear();
            old.reflectionPhysicalSources.clear();
            old.assembler.reset(token, palette, old.cameraX, old.cameraY, old.cameraZ);
            this.resets++;
        }
    }

    /** Atomically rotates atlas/material epoch and publishes the complete sorted palette. */
    public synchronized void advanceMaterialAtlasEpoch(final Collection<GiSemanticPalette.Seed> seeds) {
        Objects.requireNonNull(seeds, "seeds");
        List<GiSemanticPalette.Seed> frozenSeeds = List.copyOf(seeds);
        long nextMaterialEpoch = Math.incrementExact(this.materialEpoch);
        IdentityHashMap<Object, GiSemanticPalette> nextPalettes = new IdentityHashMap<>();
        for (Map.Entry<Object, WorldState> entry : this.worlds.entrySet()) {
            WorldState old = entry.getValue();
            nextPalettes.put(entry.getKey(), GiSemanticPalette.build(
                    Math.incrementExact(old.palette.generation()), old.token.resourceEpoch(),
                    nextMaterialEpoch, frozenSeeds
            ));
        }
        this.materialEpoch = nextMaterialEpoch;
        this.atlasSeeds = frozenSeeds;
        for (Map.Entry<Object, WorldState> entry : this.worlds.entrySet()) {
            WorldState old = entry.getValue();
            GiSemanticWorldToken token = new GiSemanticWorldToken(
                    old.token.worldGeneration(), old.token.resourceEpoch(), this.materialEpoch,
                    old.token.dimensionId()
            );
            GiSemanticPalette palette = nextPalettes.get(entry.getKey());
            old.token = token;
            old.palette = palette;
            old.paletteReady = true;
            old.captureRetries.clear();
            old.revisions.clear();
            old.newestOwners.clear();
            old.reflectionPhysicalSources.clear();
            old.assembler.reset(token, palette, old.cameraX, old.cameraY, old.cameraZ);
            this.palettePublications++;
            this.resets++;
        }
    }

    /**
     * Tag-dependent surface families can change after the block atlas was uploaded.
     * Refresh their keys using the current client tags without opening an atlas reload barrier.
     * Existing task/material generations are retired by the ordinary publication path.
     */
    public synchronized boolean refreshMaterialTags(final Collection<GiSemanticPalette.Seed> seeds) {
        Objects.requireNonNull(seeds, "seeds");
        if (this.atlasSeeds == null) return false;
        advanceMaterialAtlasEpoch(seeds);
        return true;
    }

    /** Publishes one complete deterministic atlas palette before any task may resolve its keys. */
    public synchronized boolean publishPalette(final Object world, final GiSemanticPalette palette) {
        WorldState state = this.worlds.get(world);
        if (state == null || palette == null
                || palette.resourceEpoch() != state.token.resourceEpoch()
                || palette.materialEpoch() != state.token.materialEpoch()
                || palette.generation() <= state.palette.generation()) return false;
        state.palette = palette;
        state.paletteReady = true;
        state.captureRetries.clear();
        state.assembler.reset(state.token, palette, state.cameraX, state.cameraY, state.cameraZ);
        state.revisions.clear();
        state.newestOwners.clear();
        state.reflectionPhysicalSources.clear();
        this.palettePublications++;
        this.resets++;
        return true;
    }

    @Nullable
    public synchronized GiSemanticPalette paletteFor(final GiSemanticSectionTask task) {
        WorldState state = findWorld(task.world());
        return state != null && state.paletteReady && state.palette.generation() == task.paletteGeneration()
                ? state.palette : null;
    }

    @Nullable
    public synchronized GiSemanticSectionTask beginSectionTask(
            final Object world, final String dimensionId, final long sectionKey
    ) {
        WorldState state = this.worlds.get(world);
        if (state == null || !state.paletteReady || !state.token.dimensionId().equals(dimensionId)) return null;
        if (!state.assembler.containsSection(sectionKey)) return null;
        long revision = state.revisions.computeIfAbsent(sectionKey, ignored -> 1L);
        long owner = this.nextOwnerToken = Math.incrementExact(this.nextOwnerToken);
        state.newestOwners.put(sectionKey, owner);
        return new GiSemanticSectionTask(
                state.token, state.assembler.clipmapGeneration(), state.palette.generation(),
                sectionKey, revision, owner
        );
    }

    public synchronized void markBlockDirty(
            final Object world, final String dimensionId,
            final int blockX, final int blockY, final int blockZ
    ) {
        WorldState state = this.worlds.get(world);
        if (state == null || !state.token.dimensionId().equals(dimensionId)) return;
        long key = GiSemanticCoordinates.sectionKey(
                GiSemanticCoordinates.blockToSection(blockX),
                GiSemanticCoordinates.blockToSection(blockY),
                GiSemanticCoordinates.blockToSection(blockZ)
        );
        markMeshInputDirty(world, dimensionId, key);
    }

    /** Records any forwarded mesh-input change, including neighbor, model-data, and light dirties. */
    public synchronized void markMeshInputDirty(
            final Object world, final String dimensionId, final long sectionKey
    ) {
        WorldState state = this.worlds.get(world);
        if (state == null || !state.token.dimensionId().equals(dimensionId)) return;
        // Tracked physical sources can remain relevant outside the current GI grid.
        // Arbitrary untracked dirty coordinates do not allocate metadata.
        state.reflectionPhysicalSources.dirty(sectionKey);
        if (!state.assembler.containsSection(sectionKey)) return;
        state.revisions.merge(sectionKey, 1L, Math::addExact);
    }

    public synchronized boolean updateCamera(
            final Object world, final int blockX, final int blockY, final int blockZ
    ) {
        return updateCamera(world, blockX, blockY, blockZ, false);
    }

    public synchronized boolean updateCamera(
            final Object world, final int blockX, final int blockY, final int blockZ,
            final boolean retainCenteredGrids
    ) {
        WorldState state = this.worlds.get(world);
        if (state == null) return false;
        state.cameraX = blockX;
        state.cameraY = blockY;
        state.cameraZ = blockZ;
        boolean changed = state.assembler.updateCamera(blockX, blockY, blockZ, retainCenteredGrids);
        if (changed) {
            state.captureRetries.retainCurrentField(state.assembler);
            state.revisions.keySet().removeIf(key -> !state.assembler.containsSection(key));
            state.newestOwners.keySet().retainAll(state.revisions.keySet());
            this.resets++;
        }
        return changed;
    }

    @Nullable
    public synchronized GiSemanticSectionReservation reserve(final GiSemanticSectionTask task) {
        WorldState state = currentState(task);
        if (state == null) return null;
        GiFieldCandidateBudget.Lease lease = this.candidateBudget.tryAcquire(
                GiSemanticSectionSnapshot.PAYLOAD_BYTES
        );
        if (lease == null) {
            this.budgetCaptureMisses = Math.incrementExact(this.budgetCaptureMisses);
            GiSemanticCaptureRetryQueue.OfferResult retryOffer =
                    state.captureRetries.offer(task.sectionKey(), 0L);
            this.recordCausalRetryEvent("budget_miss", task, "retry_offer=" + retryOffer);
            if (retryOffer == GiSemanticCaptureRetryQueue.OfferResult.CAPACITY) {
                this.budgetCaptureRetryOverflows = Math.incrementExact(
                        this.budgetCaptureRetryOverflows
                );
            }
            return null;
        }
        return new GiSemanticSectionReservation(task, state.palette, lease);
    }

    @Nullable
    public GiSemanticSectionCandidate createCandidate(
            final GiSemanticSectionTask task,
            final GiSemanticSectionSeed seed,
            final List<GiSemanticQuadObservation> observations
    ) {
        GiSemanticSectionReservation reservation = reserve(task);
        if (reservation == null) return null;
        try (reservation) {
            return reservation.complete(seed, observations);
        }
    }

    @Nullable
    public GiSemanticSectionCandidate createAuthoritativeEmptyCandidate(final GiSemanticSectionTask task) {
        GiSemanticSectionReservation reservation = reserve(task);
        if (reservation == null) return null;
        try (reservation) {
            return reservation.authoritativeEmpty();
        }
    }

    public synchronized boolean publishAccepted(final GiSemanticSectionCandidate candidate) {
        if (candidate == null || !candidate.claimForPublication()) return false;
        try (candidate) {
            GiSemanticSectionTask task = candidate.task();
            WorldState state = currentState(task);
            if (state == null) {
                this.stale++;
                return false;
            }
            // A scroll may leave the source in bounds while changing the target
            // generation. Request a fresh capture, never relabel an old snapshot.
            if (state.assembler.clipmapGeneration() != task.clipmapGeneration()) {
                state.captureRetries.offer(task.sectionKey(), 0L);
                this.stale++;
                return false;
            }
            GiSemanticFieldAssembler.ApplyResult result = state.assembler.apply(task, candidate.snapshot());
            switch (result) {
                case ACCEPTED -> {
                    this.accepted++;
                    if (state.captureRetries.cancel(task.sectionKey())) {
                        this.budgetCaptureRetryCompletions = Math.incrementExact(
                                this.budgetCaptureRetryCompletions
                        );
                        this.recordCausalRetryEvent("retry_completion", task,
                                "accepted_total=" + this.accepted);
                    }
                    return true;
                }
                case STALE -> this.stale++;
                case OUTSIDE -> this.outside++;
                case CAPACITY -> this.capacityRejected++;
            }
            return false;
        }
    }

    public void discardCandidate(@Nullable final GiSemanticSectionCandidate candidate) {
        if (candidate != null && candidate.discard()) {
            synchronized (this) { this.discarded++; }
        }
    }

    public synchronized void removeSectionIfOwner(
            final Object world, final long sectionKey, final long ownerToken
    ) {
        WorldState state = this.worlds.get(world);
        if (state != null && state.assembler.removeIfOwner(sectionKey, ownerToken)) {
            state.captureRetries.cancel(sectionKey);
            state.revisions.remove(sectionKey);
            state.newestOwners.remove(sectionKey);
        }
    }

    public synchronized boolean needsNearRecapture(final Object world, final long sectionKey) {
        WorldState state = this.worlds.get(world);
        return state != null && state.paletteReady && state.assembler.needsNearRecapture(sectionKey);
    }

    /** Allocation-free render-thread polling for a section whose G2 capture missed its lease. */
    public synchronized boolean pollBudgetCaptureRetry(
            final Object world, final long frame, final long[] destination
    ) {
        WorldState state = this.worlds.get(world);
        return state != null && state.paletteReady
                && state.captureRetries.poll(frame, destination);
    }

    /** Retains an unaccepted retry with a frame cooldown instead of spinning on one section. */
    public synchronized void deferBudgetCaptureRetry(
            final Object world, final long sectionKey, final long nextAttemptFrame
    ) {
        WorldState state = this.worlds.get(world);
        if (state != null) state.captureRetries.defer(sectionKey, nextAttemptFrame);
    }

    public synchronized void cancelBudgetCaptureRetry(final Object world, final long sectionKey) {
        WorldState state = this.worlds.get(world);
        if (state != null) state.captureRetries.cancel(sectionKey);
    }

    /** Immutable source/accepted-owner/placement proof for the named read-only recapture request. */
    public record RecaptureAuthority(GiSemanticWorldToken world, long palette, long placement,
            long sourceRevision, long acceptedOwner) {}
    @Nullable
    public synchronized RecaptureAuthority recaptureAuthority(final Object world, final long sectionKey) {
        WorldState state = this.worlds.get(world);
        if (state == null || !state.paletteReady || !state.assembler.needsNearRecapture(sectionKey)) return null;
        return new RecaptureAuthority(state.token, state.palette.generation(), state.assembler.clipmapGeneration(),
                state.revisions.getOrDefault(sectionKey, 1L), state.assembler.currentOwner(sectionKey));
    }
    /** Sodium has accepted this exact RenderSection output; GI publication may already advance its owner. */
    public synchronized boolean recaptureSourceCurrent(final Object world, final long sectionKey,
            final RecaptureAuthority proof) {
        WorldState state = this.worlds.get(world);
        return proof != null && state != null && state.paletteReady && state.token.equals(proof.world())
                && state.palette.generation() == proof.palette()
                && state.assembler.clipmapGeneration() == proof.placement()
                && state.revisions.getOrDefault(sectionKey, 1L) == proof.sourceRevision();
    }

    /** No placement field: these observations must never admit GI field coordinates. */
    public record ReflectionRootAuthority(GiSemanticWorldToken world, long palette) {}
    /** Read-only root observation for separate loaded-air proof; never creates a source/task/owner. */
    @Nullable
    public synchronized ReflectionRootAuthority reflectionRootAuthority(final Object world) {
        WorldState state = this.worlds.get(world);
        return state == null || !state.paletteReady ? null
                : new ReflectionRootAuthority(state.token, state.palette.generation());
    }

    /** No placement field: these observations must never admit GI field coordinates. */
    public record ReflectionSourceAuthority(GiSemanticWorldToken world, long palette, long sectionKey,
            long incarnation, long revision, long acceptedOwner) {}

    /** Called only for the actual non-null Sodium mesh task/source, never at query or upload. */
    public synchronized void observeReflectionSource(final Object world, final long sectionKey,
            final Object sectionOwner) {
        WorldState state = this.worlds.get(world);
        if (state == null || !state.paletteReady || sectionOwner == null
                || !state.assembler.containsSection(sectionKey)) return;
        state.reflectionPhysicalSources.observe(sectionKey, sectionOwner);
    }

    /** Nullable read-only metadata; need-for-recapture and grid scroll do not mint authority. */
    @Nullable
    public synchronized ReflectionSourceAuthority reflectionSourceAuthority(final Object world,
            final long sectionKey, final Object sectionOwner) {
        WorldState state = this.worlds.get(world);
        if (state == null || !state.paletteReady || !state.assembler.containsSection(sectionKey)) return null;
        var source = state.reflectionPhysicalSources.current(sectionKey, sectionOwner);
        return source == null ? null : new ReflectionSourceAuthority(state.token, state.palette.generation(),
                sectionKey, source.incarnation(), source.revision(), state.assembler.currentOwner(sectionKey));
    }

    /** Conservative owner equality until the exact issued GI task/output token is carried. */
    public synchronized boolean reflectionSourceCurrent(final Object world, final long sectionKey,
            final Object sectionOwner, final ReflectionSourceAuthority proof) {
        return proof != null && proof.acceptedOwner() > 0L
                && proof.equals(reflectionSourceAuthority(world, sectionKey, sectionOwner));
    }

    /** Only this actual issued output's accepted ownership may advance the prior mesh owner. */
    public synchronized boolean reflectionSourceCurrent(final Object world, final long sectionKey,
            final Object sectionOwner, final ReflectionSourceAuthority proof,
            final GiSemanticSectionTask issuedOutputTask, final long residentOwner) {
        ReflectionSourceAuthority current = reflectionSourceAuthority(world, sectionKey, sectionOwner);
        if (proof == null || current == null || proof.acceptedOwner() <= 0L
                || current.acceptedOwner() <= 0L || current.acceptedOwner() != residentOwner
                || !proof.world().equals(current.world()) || proof.palette() != current.palette()
                || proof.sectionKey() != current.sectionKey() || proof.incarnation() != current.incarnation()
                || proof.revision() != current.revision()) return false;
        if (current.acceptedOwner() == proof.acceptedOwner()) return true;
        // Accepted-owner equality is exact evidence of GI accepting this issued token.
        // A merely newest/pending token and an arbitrary fresh owner cannot pass.
        return issuedOutputTask != null && issuedOutputTask.world().equals(proof.world())
                && issuedOutputTask.paletteGeneration() == proof.palette()
                && issuedOutputTask.sectionKey() == sectionKey
                && issuedOutputTask.ownerToken() == current.acceptedOwner();
    }

    public synchronized void retireReflectionSource(final Object world, final long sectionKey,
            final Object sectionOwner) {
        WorldState state = this.worlds.get(world);
        if (state != null) state.reflectionPhysicalSources.retire(sectionKey, sectionOwner);
    }

    /** Actual client column unload/replacement is independent of a GI resident owner. */
    public synchronized void retireReflectionColumn(final Object world, final int x, final int z) {
        WorldState state = this.worlds.get(world);
        if (state != null) state.reflectionPhysicalSources.retireColumn(x, z);
    }

    private long nextReflectionPhysicalIdentifier() {
        return this.nextReflectionPhysicalIdentifier = Math.incrementExact(this.nextReflectionPhysicalIdentifier);
    }

    public synchronized long currentOwnerToken(final Object world, final long sectionKey) {
        WorldState state = this.worlds.get(world);
        return state == null ? 0L : state.assembler.currentOwner(sectionKey);
    }

    @Nullable
    public synchronized GiSemanticFieldSnapshot fieldSnapshot(final Object world) {
        WorldState state = this.worlds.get(world);
        return state == null ? null : state.assembler.snapshot();
    }

    /** Returns the sole active render-thread field without cloning its 3x32^3 payload. */
    @Nullable
    public synchronized GiSemanticDirectFieldView activeDirectField() {
        WorldState state = this.soleWorldState;
        if (state == null) return null;
        return state.paletteReady ? state.directField : null;
    }

    @Nullable
    public synchronized GiSemanticDirectFieldView directField(final Object world) {
        WorldState state = this.worlds.get(world);
        return state == null || !state.paletteReady ? null : state.directField;
    }

    /** Returns the sole active frozen-near-cascade transport view without cloning G2 truth. */
    @Nullable
    public synchronized GiSemanticTransportFieldView activeTransportField() {
        WorldState state = this.soleWorldState;
        if (state == null) return null;
        return state.paletteReady ? state.transportField : null;
    }

    @Nullable
    public synchronized GiSemanticTransportFieldView transportField(final Object world) {
        WorldState state = this.worlds.get(world);
        return state == null || !state.paletteReady ? null : state.transportField;
    }

    public synchronized Telemetry telemetry() {
        int residentTags = this.worlds.values().stream()
                .mapToInt(state -> state.assembler.residentSections()).sum();
        int pendingRetries = this.worlds.values().stream()
                .mapToInt(state -> state.captureRetries.size()).sum();
        return new Telemetry(
                this.accepted, this.stale, this.outside, this.capacityRejected, this.discarded,
                this.resets, this.palettePublications, this.worlds.size(), residentTags,
                this.budgetCaptureMisses, this.budgetCaptureRetryCompletions,
                this.budgetCaptureRetryOverflows, pendingRetries,
                this.candidateBudget.snapshot()
        );
    }

    public GiFieldCandidateBudget.Snapshot budgetSnapshot() { return this.candidateBudget.snapshot(); }

    public boolean hasActiveCandidates() { return this.candidateBudget.hasActiveCandidates(); }

    /** Rare world-lifecycle refresh; hot active-field access remains allocation-free. */
    private void refreshSoleWorldState() {
        this.soleWorldState = null;
        if (this.worlds.size() == 1) {
            for (WorldState state : this.worlds.values()) {
                this.soleWorldState = state;
                break;
            }
        }
    }

    @Nullable
    private WorldState currentState(final GiSemanticSectionTask task) {
        WorldState state = findWorld(task.world());
        return state != null && state.paletteReady
                && state.palette.generation() == task.paletteGeneration()
                && state.revisions.getOrDefault(task.sectionKey(), 0L) == task.revision()
                && state.newestOwners.getOrDefault(task.sectionKey(), 0L) == task.ownerToken()
                ? state : null;
    }

    @Nullable
    private WorldState findWorld(final GiSemanticWorldToken token) {
        for (WorldState state : this.worlds.values()) {
            if (state.token.equals(token)) return state;
        }
        return null;
    }

    private static void requireDimension(final String dimensionId) {
        if (dimensionId == null || dimensionId.isBlank()) {
            throw new IllegalArgumentException("G2 dimension must not be blank");
        }
    }

    private static final class WorldState {
        private GiSemanticWorldToken token;
        private GiSemanticPalette palette;
        private boolean paletteReady;
        private final GiSemanticFieldAssembler assembler;
        private final GiSemanticDirectFieldView directField;
        private final GiSemanticTransportFieldView transportField;
        private final Map<Long, Long> revisions = new HashMap<>();
        private final Map<Long, Long> newestOwners = new HashMap<>();
        private final GiSemanticCaptureRetryQueue captureRetries =
                new GiSemanticCaptureRetryQueue();
        private final ReflectionPhysicalSourceTracker reflectionPhysicalSources;
        private int cameraX;
        private int cameraY;
        private int cameraZ;

        private WorldState(
                final GiSemanticWorldToken token, final GiSemanticPalette palette,
                final boolean paletteReady,
                final int cameraX, final int cameraY, final int cameraZ,
                final java.util.function.LongSupplier nextPhysicalIdentifier
        ) {
            this.token = token;
            this.palette = palette;
            this.paletteReady = paletteReady;
            this.cameraX = cameraX;
            this.cameraY = cameraY;
            this.cameraZ = cameraZ;
            this.assembler = new GiSemanticFieldAssembler(token, palette, cameraX, cameraY, cameraZ);
            this.directField = new GiSemanticDirectFieldView(this.assembler);
            this.transportField = new GiSemanticTransportFieldView(this.assembler);
            this.reflectionPhysicalSources = new ReflectionPhysicalSourceTracker(
                    GiSemanticFieldAssembler.MAX_RESIDENT_SECTION_TAGS, nextPhysicalIdentifier);
        }
    }
}
