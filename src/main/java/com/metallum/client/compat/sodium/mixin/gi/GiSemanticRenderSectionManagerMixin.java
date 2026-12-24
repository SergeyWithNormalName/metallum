package com.metallum.client.compat.sodium.mixin.gi;

import com.metallum.client.gi.semantic.GiSemanticController;
import com.metallum.client.gi.semantic.GiSemanticDirectFieldView;
import com.metallum.client.gi.semantic.GiSemanticCoordinates;
import com.metallum.client.gi.semantic.GiSemanticNearRecaptureQueue;
import com.metallum.client.gi.live.GiLiveRuntime;
import com.metallum.client.gi.semantic.GiSemanticEmptyTaskSlot;
import com.metallum.client.gi.semantic.GiSemanticResidentSlot;
import com.metallum.client.gi.semantic.GiSemanticSectionTask;
import com.metallum.client.gi.semantic.GiSemanticTaskSlot;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionScene;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSection;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.tasks.ChunkBuilderMeshingTask;
import net.caffeinemc.mods.sodium.client.render.chunk.storage.SectionStorage;
import net.caffeinemc.mods.sodium.client.render.chunk.translucent_sorting.SortBehavior;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import net.minecraft.world.entity.Entity;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.joml.Vector3dc;

@Mixin(value = RenderSectionManager.class, remap = false)
abstract class GiSemanticRenderSectionManagerMixin {
    @Shadow @Final private ClientLevel level;
    @Shadow @Final private SectionStorage renderSections;
    @Shadow public abstract void scheduleRebuild(int x, int y, int z, boolean important);
    @Unique private final GiSemanticNearRecaptureQueue metallum$nearRecapture = new GiSemanticNearRecaptureQueue();
    @Unique private final long[] metallum$budgetRetryKey = new long[1];
    @Unique private long metallum$nearRecaptureFrame;
    @Unique private long metallum$nearRecaptureRequests;
    @Unique private long metallum$budgetCaptureRetryRequests;

    @Inject(method = "<init>(Lnet/minecraft/client/multiplayer/ClientLevel;ILnet/caffeinemc/mods/sodium/client/render/chunk/translucent_sorting/SortBehavior;)V", at = @At("RETURN"))
    private void metallum$openGiWorld(final ClientLevel level, final int distance,
                                      final SortBehavior sortBehavior, final CallbackInfo ci) {
        try {
            Entity camera = metallum$cameraFor(level);
            if (camera == null) {
                GiSemanticController.global().openWorld(level, metallum$dimension(level));
            } else {
                GiSemanticController.global().openWorld(
                        level, metallum$dimension(level),
                        (int) Math.floor(camera.getX()),
                        (int) Math.floor(camera.getY()),
                        (int) Math.floor(camera.getZ())
                );
            }
            com.metallum.Metallum.LOGGER.info(
                    "[GI_G2] accepted-output semantic capture active for {}",
                    metallum$dimension(level)
            );
        } catch (RuntimeException ignored) {
        }
    }

    @Inject(method = "createRebuildTask(Lnet/caffeinemc/mods/sodium/client/render/chunk/RenderSection;IZ)Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/tasks/ChunkBuilderMeshingTask;", at = @At("RETURN"))
    private void metallum$stampGiTask(final RenderSection section, final int submitTime,
                                     final boolean blocking, final CallbackInfoReturnable<ChunkBuilderMeshingTask> cir) {
        try {
            GiSemanticSectionTask stamp = GiSemanticController.global().beginSectionTask(
                    this.level, metallum$dimension(this.level), section.getPosition().asLong()
            );
            if (stamp == null) return;
            ((GiSemanticResidentSlot) section).metallum$bindGiSemanticSection(
                    this.level, section.getPosition().asLong()
            );
            ChunkBuilderMeshingTask task = cir.getReturnValue();
            if (task == null) {
                ((GiSemanticEmptyTaskSlot) section).metallum$setEmptyGiSemanticTask(stamp);
            } else {
                ((GiSemanticTaskSlot) task).metallum$setGiSemanticTask(stamp);
            }
        } catch (RuntimeException ignored) {
            // Sodium's task remains valid; this revision stays unknown to G2.
        }
    }

    @Inject(method = "onSectionRemoved(III)V", at = @At("HEAD"))
    private void metallum$removeGiSection(final int x, final int y, final int z, final CallbackInfo ci) {
        long key = SectionPos.asLong(x, y, z);
        RenderSection section = this.renderSections.getConsistent(key);
        long owner = section instanceof GiSemanticResidentSlot slot
                ? slot.metallum$getGiSemanticOwnerToken() : 0L;
        try {
            GiSemanticController.global().retireReflectionSource(this.level, key, section);
            GiSemanticController.global().removeSectionIfOwner(this.level, key, owner);
        } catch (RuntimeException ignored) {
        }
    }

    @Inject(method = "destroy()V", at = @At("HEAD"))
    private void metallum$closeGiWorld(final CallbackInfo ci) {
        try {
            GiSemanticController controller = GiSemanticController.global();
            GiSemanticController.Telemetry telemetry = controller.telemetry();
            com.metallum.Metallum.LOGGER.info(
                    "[GI_G2] accepted={} stale={} outside={} capacityRejected={} discarded={} "
                            + "residentTags={} activeCandidates={} peakCandidates={} peakCandidateBytes={} "
                            + "budgetCaptureMisses={} budgetCaptureRetryCompletions={} "
                            + "budgetCaptureRetryOverflows={} pendingBudgetCaptureRetries={}",
                    telemetry.accepted(), telemetry.stale(), telemetry.outside(),
                    telemetry.capacityRejected(), telemetry.discarded(), telemetry.residentSectionTags(),
                    telemetry.candidateBudget().activeCandidates(),
                    telemetry.candidateBudget().peakCandidates(),
                    telemetry.candidateBudget().peakBytes(),
                    telemetry.budgetCaptureMisses(), telemetry.budgetCaptureRetryCompletions(),
                    telemetry.budgetCaptureRetryOverflows(), telemetry.pendingBudgetCaptureRetries()
            );
            if (GiLiveRuntime.isRequested() && "1".equals(System.getenv("METALLUM_BENCHMARK"))) {
                com.metallum.Metallum.LOGGER.info(
                        "[GI_G2] nearRecaptureRequests={} nearSlots={} budgetCaptureRetryRequests={}",
                        this.metallum$nearRecaptureRequests, this.metallum$nearRecapture.size(),
                        this.metallum$budgetCaptureRetryRequests
                );
            }
            controller.closeWorld(this.level);
        } catch (RuntimeException ignored) {
        }
    }

    @Inject(method = "prepareFrame(Lorg/joml/Vector3dc;)V", at = @At("TAIL"))
    private void metallum$scrollGiField(final Vector3dc camera, final CallbackInfo ci) {
        try {
            GiSemanticController controller = GiSemanticController.global();
            controller.updateCamera(
                    this.level,
                    (int) Math.floor(camera.x()),
                    (int) Math.floor(camera.y()),
                    (int) Math.floor(camera.z()),
                    GiLiveRuntime.isRequested()
            );
            // Off does not poll or schedule additional Sodium work. Dynamic repairs only missing
            // accepted-output placement; the cloned-state task and upload owner remain authoritative.
            if (!GiLiveRuntime.isRequested()) return;
            GiSemanticDirectFieldView field = controller.directField(this.level);
            if (field == null) return;
            this.metallum$nearRecapture.refresh(field.originComponent(0), field.originComponent(1),
                    field.originComponent(2), field.world().worldGeneration(), field.paletteGeneration());
            long frame = ++this.metallum$nearRecaptureFrame;
            int requested = 0;
            for (int slot = 0; slot < this.metallum$nearRecapture.size()
                    && requested < GiSemanticNearRecaptureQueue.MAX_REQUESTS_PER_FRAME; slot++) {
                if (!this.metallum$nearRecapture.canAttempt(slot, frame)) continue;
                long key = this.metallum$nearRecapture.sectionKey(slot);
                if (!controller.needsNearRecapture(this.level, key)) continue;
                RenderSection section = this.renderSections.getConsistent(key);
                if (section == null || section.isDisposed() || !section.isBuilt()) continue;
                this.metallum$nearRecapture.attempted(slot, frame);
                if (net.caffeinemc.mods.sodium.client.render.chunk.ChunkUpdateTypes.isRebuild(
                        section.getPendingUpdate())) continue;
                var authority = controller.recaptureAuthority(this.level, key);
                var physical = controller.reflectionSourceAuthority(this.level, key, section);
                GiSemanticResidentSlot owner = (GiSemanticResidentSlot) section;
                if (authority != null && owner.metallum$getGiSemanticWorldIdentity() == this.level
                        && owner.metallum$getGiSemanticSectionKey() == key
                        && owner.metallum$getGiSemanticOwnerToken() == authority.acceptedOwner()
                        && physical != null && physical.acceptedOwner() > 0L
                        && physical.world().equals(authority.world()) && physical.palette() == authority.palette()
                        && physical.acceptedOwner() == authority.acceptedOwner()) {
                    // Placement-only camera recapture, never an inferred LIGHT_ONLY/world edit.
                    // The exact owner/source receipt survives the queue until actual task creation.
                    var scene = GeometryReflectionScene.global();
                    try (var preparation = scene.prepareReadOnly(
                            this.level, key, (Object)this, section, physical)) {
                        scheduleRebuild(GiSemanticCoordinates.sectionX(key), GiSemanticCoordinates.sectionY(key),
                                GiSemanticCoordinates.sectionZ(key), true);
                        preparation.queued(section, physical);
                    }
                } else {
                    boolean airRequested = false;
                    try (var preparation = GeometryReflectionScene.global().prepareLoadedAir(
                            this.level, key, (Object)this)) {
                        airRequested = preparation.dispatchLoadedAir(section, () -> scheduleRebuild(
                                GiSemanticCoordinates.sectionX(key), GiSemanticCoordinates.sectionY(key),
                                GiSemanticCoordinates.sectionZ(key), true));
                    } catch (RuntimeException unavailableAir) {
                        // AIR observation cannot suppress the required ordinary G2 rebuild.
                        airRequested = false;
                    }
                    if (!airRequested) scheduleRebuild(GiSemanticCoordinates.sectionX(key), GiSemanticCoordinates.sectionY(key),
                            GiSemanticCoordinates.sectionZ(key), true);
                }
                this.metallum$nearRecaptureRequests++;
                requested++;
            }
            // A budget miss has already returned a valid Sodium mesh output, so it cannot be
            // repaired by waiting for another chunk rebuild. Retain its section key and request
            // a bounded full rebuild when candidate memory becomes available again.
            if (!GiLiveRuntime.isOperational()) return;
            int retryRequests = 0;
            while (retryRequests < GiSemanticNearRecaptureQueue.MAX_REQUESTS_PER_FRAME
                    && controller.pollBudgetCaptureRetry(
                            this.level, frame, this.metallum$budgetRetryKey
                    )) {
                long key = this.metallum$budgetRetryKey[0];
                RenderSection section = this.renderSections.getConsistent(key);
                if (section == null || section.isDisposed()) {
                    controller.cancelBudgetCaptureRetry(this.level, key);
                    continue;
                }
                controller.deferBudgetCaptureRetry(
                        this.level, key,
                        Math.addExact(frame, GiSemanticNearRecaptureQueue.RETRY_FRAMES)
                );
                retryRequests++;
                if (!section.isBuilt() || net.caffeinemc.mods.sodium.client.render.chunk.ChunkUpdateTypes
                        .isRebuild(section.getPendingUpdate())) {
                    continue;
                }
                var scene = GeometryReflectionScene.global();
                var physical = controller.reflectionSourceAuthority(this.level, key, section);
                boolean exactSource = section instanceof GiSemanticResidentSlot owner
                        && physical != null && physical.acceptedOwner() > 0L
                        && owner.metallum$getGiSemanticWorldIdentity() == this.level
                        && owner.metallum$getGiSemanticSectionKey() == key
                        && owner.metallum$getGiSemanticOwnerToken() == physical.acceptedOwner()
                        && controller.reflectionSourceCurrent(this.level, key, section, physical);
                if (exactSource) {
                    try (var preparation = scene.prepareReadOnly(
                            this.level, key, (Object)this, section, physical)) {
                        scheduleRebuild(
                                GiSemanticCoordinates.sectionX(key),
                                GiSemanticCoordinates.sectionY(key),
                                GiSemanticCoordinates.sectionZ(key), true
                        );
                        preparation.queued(section, physical);
                    }
                } else {
                    // No current physical+accepted-source proof: preserve the normal UNKNOWN barrier.
                    scheduleRebuild(
                            GiSemanticCoordinates.sectionX(key),
                            GiSemanticCoordinates.sectionY(key),
                            GiSemanticCoordinates.sectionZ(key), true
                    );
                }
                this.metallum$budgetCaptureRetryRequests++;
            }
        } catch (RuntimeException ignored) {
        }
    }

    private static String metallum$dimension(final ClientLevel level) {
        return level.dimension().identifier().toString();
    }

    @Nullable
    private static Entity metallum$cameraFor(final ClientLevel level) {
        Minecraft minecraft = Minecraft.getInstance();
        Entity camera = minecraft.getCameraEntity();
        if (!metallum$isCurrentFiniteCamera(camera, level)) {
            camera = minecraft.player;
        }
        return metallum$isCurrentFiniteCamera(camera, level) ? camera : null;
    }

    private static boolean metallum$isCurrentFiniteCamera(
            @Nullable final Entity camera,
            final ClientLevel level
    ) {
        return camera != null
                && camera.level() == level
                && Double.isFinite(camera.getX())
                && Double.isFinite(camera.getY())
                && Double.isFinite(camera.getZ());
    }
}
