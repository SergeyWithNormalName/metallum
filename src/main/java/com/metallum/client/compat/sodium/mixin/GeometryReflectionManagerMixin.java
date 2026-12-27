package com.metallum.client.compat.sodium.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.metallum.client.compat.sodium.GeometryReflectionDetachedTerrainSource;
import com.metallum.client.lighting.reflection.geometry.*;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSection;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager;
import net.caffeinemc.mods.sodium.client.render.chunk.ChunkUpdateTypes;
import net.caffeinemc.mods.sodium.client.render.viewport.Viewport;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.*;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.tasks.ChunkBuilderMeshingTask;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.*;
import net.caffeinemc.mods.sodium.client.render.chunk.map.ChunkTrackerHolder;
import net.caffeinemc.mods.sodium.client.render.chunk.storage.SectionStorage;
import net.caffeinemc.mods.sodium.client.render.chunk.translucent_sorting.SortBehavior;
import net.caffeinemc.mods.sodium.client.render.chunk.translucent_sorting.data.NoData;
import net.caffeinemc.mods.sodium.client.render.chunk.data.BuiltSectionInfo;
import net.caffeinemc.mods.sodium.client.render.chunk.data.BuiltSectionMeshParts;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import com.metallum.client.lighting.reflection.FrozenReflectionVerticalBounds;
import org.joml.Vector3dc;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;
import java.util.Collections;
import java.util.concurrent.ConcurrentLinkedDeque;

@Mixin(value = RenderSectionManager.class, remap = false)
abstract class GeometryReflectionManagerMixin implements GeometryReflectionAccess.Scheduler {
    @Override
    public Class<?> metallum$geometrySchedulerClass() {
        return RenderSectionManager.class;
    }

    @Shadow @Final private ClientLevel level;
    @Shadow @Final private int renderDistance;
    @Shadow @Final private SectionStorage renderSections;
    @Shadow @Final private ChunkBuilder builder;
    @Shadow @Final private ConcurrentLinkedDeque<ChunkJobResult<? extends BuilderTaskOutput>> buildResults;
    @Shadow @Final private SortBehavior sortBehavior;
    @Shadow private int frame;
    @Shadow private Vector3dc cameraPosition;
    @Unique private GeometryReflectionAirSubmission metallum$airSubmission;
    @Unique private GeometryReflectionDetachedTerrainSource metallum$detachedTerrain;
    @Unique private static final boolean metallum$adaptiveReadyJobs = GeometryReflectionRuntime.releasedOption("adaptiveReadyJobs");
    @Unique private static final boolean metallum$adaptiveUrgentReady =
            GeometryReflectionRuntime.releasedOption("adaptiveUrgentReady");
    @Unique private static final boolean metallum$adaptiveFringeReserve =
            GeometryReflectionRuntime.releasedOption("adaptiveFringeReserve");
    @Unique private static final boolean metallum$adaptiveFringeHeadroom =
            GeometryReflectionRuntime.releasedOption("adaptiveFringeHeadroom");
    @Unique private static final boolean metallum$adaptiveFringeHorizon =
            GeometryReflectionRuntime.releasedOption("adaptiveFringeHorizon");
    @Unique private double metallum$readyStepX, metallum$readyStepZ;
    @Unique private long metallum$lastReadyCameraNanos;
    @Unique private double metallum$lastReadyCameraX, metallum$lastReadyCameraZ;
    @Shadow public abstract void scheduleRebuild(int x, int y, int z, boolean changed);
    @Shadow public abstract ChunkBuilderMeshingTask createRebuildTask(RenderSection section, int submitTime, boolean blocking);

    @Inject(method = "onChunkAdded(II)V", at = @At("TAIL"))
    private void metallum$wakeTerrainPagesWhenSodiumColumnReady(int x, int z, CallbackInfo ci) {
        if (GeometryReflectionRuntime.sourceActive() && GeometryReflectionRuntime.pagedSourcesEnabled())
            GeometryReflectionScene.global().terrainPageSodiumColumnReady(this.level, x, z, this::metallum$unbuiltTerrainPageOwner);
    }

    @Unique
    private Object metallum$unbuiltTerrainPageOwner(long key) {
        RenderSection section = this.renderSections.getConsistent(key);
        if (section == null || section.isDisposed() || section.isBuilt() || section.getPendingUpdate() == 0) return null;
        ((GeometryReflectionAccess.Section)section).metallum$geometryBind(this.level, key);
        return section;
    }

    @Unique
    private Object metallum$readyTerrainPageOwner(long key, boolean allowBuilt) {
        RenderSection section = this.renderSections.getConsistent(key);
        if (section == null || section.isDisposed() || section.isBuilt() && !allowBuilt
                || !metallum$terrainPageOwnerCanStart(section)) return null;
        ((GeometryReflectionAccess.Section)section).metallum$geometryBind(this.level, key);
        return section;
    }

    @Unique
    private GeometryReflectionTerrainPagePublisher.BoundsReceipt metallum$currentTerrainBounds(long key) {
        RenderSection section = this.renderSections.getConsistent(key);
        if (section == null || section.isDisposed()) return null;
        var bounds = ((GeometryReflectionAccess.Section)section).metallum$acceptedTerrainBounds();
        return bounds != null && bounds.ticket().owner() == section ? bounds : null;
    }

    @Unique
    private static boolean metallum$terrainPageOwnerCanStart(RenderSection section) {
        int update = section.getPendingUpdate();
        return (section.isBuilt() ? update == 0 : update != 0 && !ChunkUpdateTypes.isSort(update))
                && !((GeometryReflectionAccess.Section)section).metallum$geometryHasPendingMesh();
    }

    @WrapMethod(method = "updateChunks(Lnet/caffeinemc/mods/sodium/client/render/viewport/Viewport;Z)V",
            remap = false, require = 1, allow = 1)
    private void metallum$scopeOrdinaryReflectionTasks(Viewport viewport, boolean blocking,
            Operation<Void> original) {
        if (!GeometryReflectionRuntime.sourceActive() || GeometryReflectionRuntime.pagedSourcesEnabled()) {
            original.call(viewport, blocking);
            return;
        }
        try (var scope = GeometryReflectionOrdinaryTaskScope.enter((Object)this, this.level)) {
            original.call(viewport, blocking);
        }
    }
    @Inject(method = "scheduleRebuild(IIIZ)V", at = @At("HEAD"))
    private void metallum$geometryScheduled(int x, int y, int z, boolean changed, CallbackInfo ci) {
        // Before Sodium clone-cache/owner lookup, including unowned known-empty cells.
        GeometryReflectionScene.global().scheduled(this.level, SectionPos.asLong(x, y, z), (Object)this);
    }
    @Inject(method = "scheduleRebuild(IIIZ)V", at = @At("RETURN"))
    private void metallum$finishAirDispatch(int x, int y, int z, boolean changed, CallbackInfo ci) {
        GeometryReflectionScene.global().finishLoadedAirDispatch(this.level, SectionPos.asLong(x, y, z));
    }
    @Inject(method = "submitSectionTask(Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/executor/ChunkJobCollector;Lnet/caffeinemc/mods/sodium/client/render/chunk/RenderSection;ILnet/caffeinemc/mods/sodium/client/render/chunk/compile/estimation/UploadResourceBudget;Z)V", at = @At("HEAD"))
    private void metallum$beginAirSubmission(ChunkJobCollector collector, RenderSection section, int update,
            net.caffeinemc.mods.sodium.client.render.chunk.compile.estimation.UploadResourceBudget budget, boolean blocking, CallbackInfo ci) {
        if (GeometryReflectionRuntime.pagedSourcesEnabled()) return;
        if (metallum$airSubmission != null) GeometryReflectionScene.global().discard(metallum$airSubmission.close());
        metallum$airSubmission = null;
        if (!GeometryReflectionRuntime.sourceActive() || !metallum$singleAirSubmission()) return;
        metallum$airSubmission = new GeometryReflectionAirSubmission((Object)this, this.level,
                section.getPosition().asLong(), section);
    }
    @Unique
    private static boolean metallum$singleAirSubmission() {
        return StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).walk(frames -> frames.filter(f ->
                f.getClassName().equals("net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager")
                        && f.getMethodName().equals("submitSectionTask")
                        && f.getDescriptor().equals("(Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/executor/ChunkJobCollector;Lnet/caffeinemc/mods/sodium/client/render/chunk/RenderSection;ILnet/caffeinemc/mods/sodium/client/render/chunk/compile/estimation/UploadResourceBudget;Z)V"))
                .limit(2).count()) == 1L;
    }
    @Inject(method = "submitSectionTask(Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/executor/ChunkJobCollector;Lnet/caffeinemc/mods/sodium/client/render/chunk/RenderSection;ILnet/caffeinemc/mods/sodium/client/render/chunk/compile/estimation/UploadResourceBudget;Z)V", at = @At("RETURN"))
    private void metallum$endAirSubmission(ChunkJobCollector collector, RenderSection section, int update,
            net.caffeinemc.mods.sodium.client.render.chunk.compile.estimation.UploadResourceBudget budget, boolean blocking, CallbackInfo ci) {
        if (metallum$airSubmission != null) GeometryReflectionScene.global().discard(metallum$airSubmission.close());
        metallum$airSubmission = null;
    }
    @Redirect(method = "submitSectionTask(Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/executor/ChunkJobCollector;Lnet/caffeinemc/mods/sodium/client/render/chunk/RenderSection;ILnet/caffeinemc/mods/sodium/client/render/chunk/compile/estimation/UploadResourceBudget;Z)V",
            at = @At(value = "NEW", target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/ChunkBuildOutput;"))
    private ChunkBuildOutput metallum$constructNamedAirOutput(RenderSection section, int time,
            net.caffeinemc.mods.sodium.client.render.chunk.translucent_sorting.data.TranslucentData translucent,
            BuiltSectionInfo info, java.util.Map<net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass,
                    BuiltSectionMeshParts> meshes, boolean blocking) {
        if (GeometryReflectionRuntime.pagedSourcesEnabled() && info == BuiltSectionInfo.EMPTY && meshes.isEmpty())
            return metallum$constructTerrainPageEmpty(section, time, translucent, blocking);
        var scene = GeometryReflectionScene.global();
        var issued = metallum$airSubmission == null ? null
                : metallum$airSubmission.claimConstructor((Object)this, this.level,
                        section.getPosition().asLong(), section);
        boolean exactAir = info == BuiltSectionInfo.EMPTY && meshes.isEmpty() && issued != null
                && GeometryReflectionScene.EMPTY_AIR_STAMP.get() == null && scene.loadedAirOutputCurrent(issued, section);
        if (exactAir) GeometryReflectionScene.EMPTY_AIR_STAMP.set(issued);
        else scene.discard(issued);
        boolean completed = false;
        try {
            ChunkBuildOutput output = new ChunkBuildOutput(section, time, translucent, info, meshes, blocking);
            completed = true; return output;
        } finally {
            if (exactAir) GeometryReflectionScene.EMPTY_AIR_STAMP.remove();
            if (!completed) scene.discard(issued);
        }
    }

    @Unique
    private ChunkBuildOutput metallum$constructTerrainPageEmpty(RenderSection section, int time,
            net.caffeinemc.mods.sodium.client.render.chunk.translucent_sorting.data.TranslucentData translucent,
            boolean blocking) {
        long key = section.getPosition().asLong();
        var owner = (GeometryReflectionAccess.Section)section;
        var previous = GeometryReflectionScene.PAGE_BUILD_TICKET.get();
        var ticket = !section.isDisposed() && this.renderSections.hasSectionConsistent(key)
                && this.renderSections.getConsistent(key) == section && owner.metallum$geometryWorld() == this.level
                && owner.metallum$geometryKey() == key
                ? GeometryReflectionScene.global().beginTerrainPageTask(this.level, key, section, time) : null;
        if (ticket == null) GeometryReflectionScene.PAGE_BUILD_TICKET.remove();
        else GeometryReflectionScene.PAGE_BUILD_TICKET.set(ticket);
        try {
            return new ChunkBuildOutput(section, time, translucent, BuiltSectionInfo.EMPTY, Collections.emptyMap(), blocking);
        } finally {
            if (previous == null) GeometryReflectionScene.PAGE_BUILD_TICKET.remove();
            else GeometryReflectionScene.PAGE_BUILD_TICKET.set(previous);
        }
    }
    @Inject(method = "createRebuildTask", at = @At("HEAD"))
    private void metallum$bindGeometry(RenderSection section, int time, boolean blocking, CallbackInfoReturnable<ChunkBuilderMeshingTask> cir) {
        if (GeometryReflectionRuntime.pagedSourcesEnabled()) {
            if (GeometryReflectionRuntime.sourceActive()) ((GeometryReflectionAccess.Section)section)
                    .metallum$geometryBind(this.level, section.getPosition().asLong());
            return;
        }
        if (metallum$airSubmission != null && (!metallum$singleAirSubmission() || !metallum$singleAirTask())) {
            GeometryReflectionScene.global().discard(metallum$airSubmission.close());
            metallum$airSubmission = null;
        }
        if (metallum$airSubmission == null || !metallum$airSubmission.matches((Object)this,
                this.level, section.getPosition().asLong(), section))
            GeometryReflectionScene.global().cancelLoadedAirTask((Object)this, section.getPosition().asLong(), section);
        if (GeometryReflectionRuntime.sourceActive()) ((GeometryReflectionAccess.Section)section).metallum$geometryBind(this.level, section.getPosition().asLong());
    }
    @Unique
    private static boolean metallum$singleAirTask() {
        return StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).walk(frames -> frames.filter(f ->
                f.getClassName().equals("net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager")
                        && f.getMethodName().equals("createRebuildTask")
                        && f.getDescriptor().equals("(Lnet/caffeinemc/mods/sodium/client/render/chunk/RenderSection;IZ)Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/tasks/ChunkBuilderMeshingTask;"))
                .limit(2).count()) == 1L;
    }
    @Inject(method = "createRebuildTask", at = @At("RETURN"))
    private void metallum$stampGeometry(RenderSection section, int time, boolean blocking, CallbackInfoReturnable<ChunkBuilderMeshingTask> cir) {
        if (GeometryReflectionRuntime.pagedSourcesEnabled()) {
            ChunkBuilderMeshingTask task = cir.getReturnValue();
            if (GeometryReflectionRuntime.sourceActive() && task != null && task.getRenderSection() == section) {
                long key = section.getPosition().asLong();
                var owner = (GeometryReflectionAccess.Section)section;
                owner.metallum$noteTerrainMeshTask(time);
                var access = (GeometryReflectionAccess.Task)task;
                if (!section.isDisposed() && this.renderSections.hasSectionConsistent(key)
                        && this.renderSections.getConsistent(key) == section && owner.metallum$geometryWorld() == this.level
                        && owner.metallum$geometryKey() == key && access.metallum$geometryContextOriginKey() == key) {
                    var scene = GeometryReflectionScene.global();
                    var ticket = scene.beginTerrainPageTask(this.level, key, section, time);
                    access.metallum$terrainPageTicket(ticket);
                    if (ticket == null) access.metallum$terrainBoundsTicket(
                            scene.beginTerrainBoundsTask(this.level, key, section, time));
                }
            }
            return;
        }
        if (GeometryReflectionRuntime.sourceActive() && metallum$airSubmission != null
                && metallum$airSubmission.matches((Object)this, this.level, section.getPosition().asLong(), section)) {
            var scene = GeometryReflectionScene.global();
            if (cir.getReturnValue() == null) {
                long key = section.getPosition().asLong();
                GeometryReflectionAccess.Section owner = (GeometryReflectionAccess.Section)section;
                boolean ownerLive = !section.isDisposed() && this.renderSections.hasSectionConsistent(key)
                        && this.renderSections.getConsistent(key) == section;
                boolean ownerBound = owner.metallum$geometryWorld() == this.level
                        && owner.metallum$geometryKey() == key;
                GeometryReflectionScene.Stamp stamp = scene.claimLoadedAirTask((Object)this,
                        this.level, key, section, ownerLive, ownerBound);
                metallum$airSubmission.actualTaskReturned((Object)this, stamp, true);
            } else {
                scene.cancelLoadedAirTask((Object)this, section.getPosition().asLong(), section);
                metallum$airSubmission.actualTaskReturned((Object)this, null, false);
            }
        }
        if (GeometryReflectionRuntime.sourceActive() && cir.getReturnValue() != null) {
            GeometryReflectionScene scene = GeometryReflectionScene.global();
            long key = section.getPosition().asLong();
            var controller = com.metallum.client.gi.semantic.GiSemanticController.global();
            controller.observeReflectionSource(this.level, key, section);
            Object source = scene.queuedPreparation(this.level, key, section)
                    ? controller.reflectionSourceAuthority(this.level, key, section) : null;
            ChunkBuilderMeshingTask task = cir.getReturnValue();
            GeometryReflectionScene.Stamp stamp;
            if (source != null) stamp = scene.begin(this.level, key, section, source);
            else {
                GeometryReflectionOrdinaryTaskScope.Scope updateChunksScope =
                        GeometryReflectionOrdinaryTaskScope.current((Object)this, this.level);
                GeometryReflectionAccess.Section owner = (GeometryReflectionAccess.Section)section;
                GeometryReflectionAccess.Task taskAccess = (GeometryReflectionAccess.Task)task;
                boolean ownerLive = !section.isDisposed() && this.renderSections.hasSectionConsistent(key)
                        && this.renderSections.getConsistent(key) == section;
                boolean ownerBound = owner.metallum$geometryWorld() == this.level
                        && owner.metallum$geometryKey() == key;
                stamp = scene.beginOrdinarySodiumTask(this.level, (Object)this, key, section, task,
                        task.getRenderSection(), taskAccess.metallum$geometryContextOriginKey(),
                        updateChunksScope, ownerLive, ownerBound);
            }
            ((GeometryReflectionAccess.Task)task).metallum$geometryStamp(stamp);
        }
    }
    @Inject(method = "prepareFrame", at = @At("TAIL"))
    private void metallum$geometryFrame(Vector3dc camera, CallbackInfo ci) {
        if (!GeometryReflectionRuntime.sourceActive()) {
            metallum$closeDetachedTerrain();
            return;
        }
        GeometryReflectionScene scene = GeometryReflectionScene.global();
        scene.camera(this.level, camera.x(), camera.y(), camera.z(), this.renderDistance);
        ChestReflectionSources.global().frame(this.level,camera.x(),camera.y(),camera.z());
        if (GeometryReflectionRuntime.pagedSourcesEnabled()) {
            scene.discoverTerrainPageLeadingOwners(this.level,
                    key -> metallum$readyTerrainPageOwner(key, true), key -> metallum$readyTerrainPageOwner(key, false));
            metallum$preloadTerrainPages(scene, metallum$adaptiveReadyTravel(camera));
            return;
        }
        // Two off-screen source rebuilds per frame, at most four source jobs pending.
        int budget = 2;
        for (long key : scene.preloadKeys(4)) {
            if (budget == 0) break;
            // Begin before the world lookup: a dirty event during lookup cancels admission.
            try (var preparation = scene.prepareReadOnly(this.level, key, (Object)this)) {
                int x = SectionPos.x(key), y = SectionPos.y(key), z = SectionPos.z(key);
                net.minecraft.world.level.chunk.LevelChunk loaded = this.level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false);
                if (loaded == null) { scene.unavailable(this.level, key); budget--; continue; } // Explicit UNKNOWN; never force a load.
                boolean outsideBuildHeight = FrozenReflectionVerticalBounds.isOutsideBuildHeight(this.level, y);
                net.minecraft.world.level.chunk.LevelChunkSection physicalSection = null;
                if (!outsideBuildHeight) {
                    int sectionIndex = this.level.getSectionIndexFromSectionY(y);
                    if (sectionIndex >= 0 && sectionIndex < loaded.getSections().length)
                        physicalSection = loaded.getSections()[sectionIndex];
                }
                if (outsideBuildHeight || physicalSection != null && physicalSection.hasOnlyAir()) {
                    if (!scene.knownEmptyLoaded(this.level, key, (Object)this, loaded,
                            physicalSection, outsideBuildHeight)) scene.unavailable(this.level, key);
                    budget--; continue;
                }
                if (physicalSection == null) { scene.unavailable(this.level, key); budget--; continue; }
                if (!this.renderSections.hasSectionConsistent(key)) { scene.unavailable(this.level, key); budget--; continue; }
                RenderSection section = this.renderSections.getConsistent(key);
                if (section == null || section.isDisposed()) { scene.unavailable(this.level, key); budget--; continue; }
                this.scheduleRebuild(SectionPos.x(key), SectionPos.y(key), SectionPos.z(key), true);
                ChunkBuilderMeshingTask task = this.createRebuildTask(section, this.frame, true);
                if (task == null) {
                    GeometryReflectionAccess.Section owner = (GeometryReflectionAccess.Section)section;
                    boolean ownerLive = !section.isDisposed() && this.renderSections.hasSectionConsistent(key)
                            && this.renderSections.getConsistent(key) == section;
                    boolean ownerBound = owner.metallum$geometryWorld() == this.level
                            && owner.metallum$geometryKey() == key;
                    try (var synthetic = scene.syntheticEmptyOutputScope(this.level, key, (Object)this,
                            section, ownerLive, ownerBound)) {
                        ChunkBuildOutput empty = new ChunkBuildOutput(section, this.frame,
                                this.sortBehavior == SortBehavior.OFF ? null : NoData.forEmptySection(section.getPosition()),
                                BuiltSectionInfo.EMPTY, Collections.emptyMap(), false);
                        this.buildResults.add(ChunkJobResult.successfully(empty));
                    }
                }
                else section.addRunningJob(((ChunkBuilderFrozenReflectionAccess)this.builder).metallum$scheduleFrozenReflectionTask(task, true, this.buildResults::add));
                section.clearPendingUpdate(); budget--;
            }
        }
    }

    @Inject(method = "finalizeRenderLists(Lnet/minecraft/client/Camera;Lnet/caffeinemc/mods/sodium/client/render/viewport/Viewport;Lnet/caffeinemc/mods/sodium/client/util/FogParameters;Z)V",
            at = @At("TAIL"))
    private void metallum$latchTerrainPageFrame(CallbackInfo ci) {
        if (GeometryReflectionRuntime.sourceActive() && GeometryReflectionRuntime.pagedSourcesEnabled()) {
            if (metallum$detachedTerrain != null) metallum$detachedTerrain.finishFrame();
            GeometryReflectionScene.global().latchTerrainPageFrame(this.level, this::metallum$currentTerrainBounds);
        }
    }

    @Unique
    private boolean metallum$adaptiveReadyTravel(Vector3dc camera) {
        if (!metallum$adaptiveReadyJobs) return false;
        long now = System.nanoTime(), previous = metallum$lastReadyCameraNanos;
        metallum$readyStepX = camera.x() - metallum$lastReadyCameraX;
        metallum$readyStepZ = camera.z() - metallum$lastReadyCameraZ;
        double travel = Math.hypot(metallum$readyStepX, metallum$readyStepZ);
        metallum$lastReadyCameraX = camera.x();
        metallum$lastReadyCameraZ = camera.z();
        metallum$lastReadyCameraNanos = now;
        return previous != 0 && GeometryReflectionTerrainPagePublisher.permitsAdaptiveReadyStarts(travel, now - previous);
    }

    @Unique
    private void metallum$preloadTerrainPages(GeometryReflectionScene scene, boolean adaptiveReadyTravel) {
        if (GeometryReflectionDetachedTerrainSource.observesMissingOwner()) {
            if (metallum$detachedTerrain == null)
                metallum$detachedTerrain = new GeometryReflectionDetachedTerrainSource(this.level, scene);
            metallum$detachedTerrain.beginFrame();
        }
        var ordinaryAttempts = (metallum$adaptiveFringeReserve || metallum$adaptiveFringeHeadroom) && adaptiveReadyTravel
                ? new it.unimi.dsi.fastutil.longs.LongOpenHashSet() : null;
        int ordinaryLeft = metallum$submitTerrainPreloads(scene, scene.terrainPagePreloads(32, 48), 8, false, ordinaryAttempts);
        if (!adaptiveReadyTravel || ordinaryLeft != 0) return;
        int queued = this.builder.getScheduledJobCount(), busy = this.builder.getBusyThreadCount(),
                workers = this.builder.getTotalThreadCount();
        int extra = GeometryReflectionTerrainPagePublisher.adaptiveReadyHeadroom(queued, busy, workers);
        int spareFringe = metallum$adaptiveFringeHeadroom
                ? GeometryReflectionTerrainPagePublisher.spareAdaptiveReadyHeadroom(queued, busy, workers) : 0;
        if (extra > 0) {
            boolean attemptedReserve = false;
            if (metallum$adaptiveFringeReserve && ordinaryAttempts != null && extra >= 3) {
                var fringe = scene.nextIndexReadyTerrainPagePreloads(48, this::metallum$currentTerrainBounds, ordinaryAttempts::contains);
                if (!fringe.isEmpty()) {
                    for (var candidate : fringe) {
                        long key = candidate.key();
                        if (metallum$submitTerrainPreloads(scene, java.util.List.of(candidate), 1, false, null) == 0) {
                            ordinaryAttempts.add(key);
                            extra--;
                            break;
                        }
                        ordinaryAttempts.add(key);
                    }
                    attemptedReserve = true;
                }
            }
            var selected = attemptedReserve ? scene.extraReadyTerrainPagePreloads(extra, 48, ordinaryAttempts::contains)
                    : scene.extraReadyTerrainPagePreloads(extra, 48);
            metallum$submitTerrainPreloads(scene, selected, extra, false, null);
            if (spareFringe > 0) {
                for (var candidate : selected) ordinaryAttempts.add(candidate.key());
                metallum$preloadSpareFringe(scene, ordinaryAttempts, spareFringe);
            }
        } else if (metallum$adaptiveUrgentReady && GeometryReflectionTerrainPagePublisher.permitsUrgentReadyStart(queued, busy, workers)) {
            var urgent = scene.urgentReadyTerrainPagePreload(48, this::metallum$currentTerrainBounds);
            if (!urgent.isEmpty()) metallum$submitTerrainPreloads(scene, urgent, 1, true, null);
        }
    }

    @Unique
    private void metallum$preloadSpareFringe(GeometryReflectionScene scene, it.unimi.dsi.fastutil.longs.LongSet attempted, int initialSurplus) {
        int queued = this.builder.getScheduledJobCount(), busy = this.builder.getBusyThreadCount(),
                workers = this.builder.getTotalThreadCount();
        int budget = Math.min(initialSurplus, GeometryReflectionTerrainPagePublisher.rawAdaptiveReadyHeadroom(queued, busy, workers));
        if (budget == 0) return;
        var projected = metallum$adaptiveFringeHorizon ? scene.projectTerrainIndexAdvance(
                GeometryReflectionTerrainPagePublisher.projectedSectionAdvance(metallum$lastReadyCameraX, metallum$readyStepX),
                GeometryReflectionTerrainPagePublisher.projectedSectionAdvance(metallum$lastReadyCameraZ, metallum$readyStepZ)) : null;
        int earlyLimit = GeometryReflectionTerrainPagePublisher.earlySpareFringeLimit(budget, projected);
        int early = metallum$submitSpareFringe(scene, attempted, 2, earlyLimit,
                projected != null && projected.skipsStrip() ? projected : null);
        metallum$submitSpareFringe(scene, attempted, 1, budget - early, null);
    }

    @Unique
    private int metallum$submitSpareFringe(GeometryReflectionScene scene, it.unimi.dsi.fastutil.longs.LongSet attempted,
            int deadline, int limit, GeometryReflectionTerrainPagePublisher.IndexAdvance projected) {
        if (limit <= 0) return 0;
        var lane = scene.spareIndexReadyTerrainPagePreloads(deadline, limit, 48,
                this::metallum$currentTerrainBounds, attempted::contains, projected);
        int started = 0, failed = 0;
        for (var candidate : lane.candidates()) {
            int queued = this.builder.getScheduledJobCount(), busy = this.builder.getBusyThreadCount(),
                    workers = this.builder.getTotalThreadCount();
            if (GeometryReflectionTerrainPagePublisher.rawAdaptiveReadyHeadroom(queued, busy, workers) == 0) break;
            long key = candidate.key();
            if (!attempted.add(key)) continue;
            boolean success = metallum$submitTerrainPreloads(scene, java.util.List.of(candidate), 1, false, null) == 0;
            if (success) {
                if (++started == lane.budget()) break;
                failed = 0;
            } else if (++failed == 3) break;
        }
        return started;
    }

    @Unique
    private int metallum$submitTerrainPreloads(GeometryReflectionScene scene,
            java.util.List<GeometryReflectionTerrainPagePublisher.Preload> selected, int meshBudget, boolean prepend,
            it.unimi.dsi.fastutil.longs.LongSet ordinaryAttempts) {
        for (var preload : selected) {
            long key = preload.key();
            int x = SectionPos.x(key), y = SectionPos.y(key), z = SectionPos.z(key);
            var loaded = this.level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false);
            if (loaded == null) {
                scene.terrainPageUnavailable(this.level, key, GeometryReflectionTerrainPagePublisher.UnavailableSource.CLIENT_COLUMN);
                continue;
            }
            boolean outside = FrozenReflectionVerticalBounds.isOutsideBuildHeight(this.level, y);
            int index = this.level.getSectionIndexFromSectionY(y);
            var sections = loaded.getSections();
            var physical = !outside && index >= 0 && index < sections.length ? sections[index] : null;
            boolean air = outside || physical != null && physical.hasOnlyAir();
            if (air && scene.terrainPageAir(this.level, key, loaded, physical)) continue;
            if (physical == null) {
                scene.terrainPageUnavailable(this.level, key, GeometryReflectionTerrainPagePublisher.UnavailableSource.PHYSICAL_SECTION);
                continue;
            }
            RenderSection section = this.renderSections.getConsistent(key);
            boolean early = preload.expectedOwner() != null;
            if (early) {
                if (section != preload.expectedOwner() || section.isDisposed()
                        || section.isBuilt() && !preload.allowBuiltOwner() || air) {
                    scene.retireTerrainPageLeadingOwner(this.level, key, preload.expectedOwner());
                    continue;
                }
                if (!metallum$terrainPageOwnerCanStart(section)) continue;
            }
            if (section == null || section.isDisposed()) {
                switch (metallum$startDetachedTerrain(key)) {
                    case STARTED -> { }
                    case DEFERRED_BUDGET -> scene.deferTerrainPageDetachedBudget(this.level, key);
                    case UNAVAILABLE -> scene.terrainPageUnavailable(this.level, key,
                            GeometryReflectionTerrainPagePublisher.UnavailableSource.SODIUM_OWNER);
                }
                continue;
            }
            // Sodium accepts at most one mesh per section and submit time. A
            // second task would take ownership of lighting data even if Sodium
            // discarded its geometry. Leave the page eligible for the next frame.
            if (((GeometryReflectionAccess.Section)section).metallum$hasTerrainMeshTaskAt(this.frame)) continue;
            if (meshBudget == 0) continue;
            if (ChunkUpdateTypes.isSort(section.getPendingUpdate())) continue;
            if (ordinaryAttempts != null) ordinaryAttempts.add(key);
            ChunkBuilderMeshingTask task = this.createRebuildTask(section, this.frame, false);
            if (early && (task == null || !((GeometryReflectionAccess.Task)task).metallum$hasTerrainPageTicket())) continue;
            if (task == null) {
                if (!air || !physical.hasOnlyAir()) continue;
                // Keep the old drawn mesh until Sodium accepts this exact empty result.
                ChunkBuildOutput empty = metallum$constructTerrainPageEmpty(section, this.frame,
                        this.sortBehavior == SortBehavior.OFF ? null : NoData.forEmptySection(section.getPosition()),
                        false);
                this.buildResults.add(ChunkJobResult.successfully(empty));
            } else {
                section.addRunningJob(((ChunkBuilderFrozenReflectionAccess)this.builder)
                        .metallum$scheduleFrozenReflectionTask(task, prepend, this.buildResults::add));
            }
            section.clearPendingUpdate();
            meshBudget--;
        }
        return meshBudget;
    }

    @Unique
    private GeometryReflectionDetachedTerrainSource.Attempt metallum$startDetachedTerrain(long key) {
        if (metallum$detachedTerrain == null) return GeometryReflectionDetachedTerrainSource.Attempt.UNAVAILABLE;
        var tracker = (GeometryReflectionChunkTrackerAccess)ChunkTrackerHolder.get(this.level);
        var flags = tracker.metallum$geometryChunkStatus();
        return metallum$detachedTerrain.noRenderOwner(key, (x, z) -> flags.get(ChunkPos.pack(x, z)), this.frame,
                this.cameraPosition, this.sortBehavior, (task, callback) -> ((ChunkBuilderFrozenReflectionAccess)this.builder)
                        .metallum$scheduleFrozenReflectionTask(task, false, callback));
    }

    @Unique
    private void metallum$closeDetachedTerrain() {
        if (metallum$detachedTerrain == null) return;
        metallum$detachedTerrain.close();
        metallum$detachedTerrain = null;
    }

    @Inject(method = "destroy()V", at = @At("HEAD"))
    private void metallum$closeGeometry(CallbackInfo ci) {
        com.metallum.client.compat.sodium.SodiumVisibleWaterProof.onManagerDestroyed(
                (RenderSectionManager) (Object) this);
        metallum$closeDetachedTerrain();
        GeometryReflectionScene.global().close(this.level);
    }
}
