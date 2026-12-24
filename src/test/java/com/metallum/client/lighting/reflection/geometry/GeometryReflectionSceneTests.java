package com.metallum.client.lighting.reflection.geometry;

import net.minecraft.core.SectionPos;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/** Deterministic covered-source proofs and real asynchronous partial publication/lease lifecycle. No Metal. */
public final class GeometryReflectionSceneTests {
    private static final long FORMER_STALE_TTL_NANOS = 5_000_000_000L;
    private static final AtomicLong clock = new AtomicLong(10_000_000L);
    private static void guardedPublicationReplay(int mode) throws Exception {
        check(GeometryReflectionRuntime.profileMode()==GeometryReflectionRuntime.ProfileMode.FULL,"FULL required");
        GeometryReflectionScene scene=GeometryReflectionScene.global(); scene.suspend(); scene.nanoTime=clock::get;
        Object world=new Object(); long near=SectionPos.asLong(1,0,0), far=SectionPos.asLong(-3,0,0), middle=SectionPos.asLong(-2,0,0), gain=SectionPos.asLong(2,0,0);
        CountDownLatch first=new CountDownLatch(1),releaseFirst=new CountDownLatch(1);
        CountDownLatch second=new CountDownLatch(1),releaseSecond=new CountDownLatch(1);
        var count=new java.util.concurrent.atomic.AtomicInteger();
        try {
            scene.camera(world,0,0,0);
            scene.modelSources(new GeometryReflectionModelCapture.Snapshot(900,world,java.util.List.of(),0,0,0,900));
            scene.knownEmpty(world,near);scene.knownEmpty(world,middle);
            var stamp=scene.begin(world,far);scene.publish(candidate(stamp,scene.reserve(1)));
            await(()->scene.uploadable()!=null&&known(scene.uploadable(),near)&&known(scene.uploadable(),far),"guard fixture base is ready");
            var base=scene.uploadable();check(scene.acknowledgePresentation(base),"guard fixture base ACK");
            scene.worker.submit(()->{}).get(5,TimeUnit.SECONDS);
            scene.beforeSourceBuildCompletionForTests=()->{
                int n=count.incrementAndGet();
                if(n==1){first.countDown();latch(releaseFirst);}
                else if(n==2){second.countDown();latch(releaseSecond);}
            };
            scene.knownEmpty(world,gain);
            check(first.await(5,TimeUnit.SECONDS),"source backing held before completion");
            scene.invalidate(world,far);scene.camera(world,16,0,0);
            clock.addAndGet(200_000_000L);releaseFirst.countDown();
            check(second.await(5,TimeUnit.SECONDS),"newer build runs behind guarded candidate");
            // Existing compact rim mutation must survive a switch to the new backing.
            long rim=SectionPos.asLong(4,0,0);
            var addGuard=GeometryReflectionScene.class.getDeclaredMethod("addRegionalGuard",long.class);
            addGuard.setAccessible(true); addGuard.invoke(scene,rim);
            var generationField=GeometryReflectionScene.class.getDeclaredField("presentedGeneration");
            generationField.setAccessible(true);
            long savedGeneration=generationField.getLong(scene);
            generationField.setLong(scene,Long.MAX_VALUE);
            check(scene.guardedUploadable()==null,"guarded handoff never moves presentation generation backwards");
            generationField.setLong(scene,savedGeneration);
            var staged=scene.guardedUploadable();
            check(staged!=null&&staged.guard().guardCount()==2&&staged.guard().guardSections().contains("-3,0,0")
                    &&staged.guard().guardSections().contains("4,0,0"),
                    "stale geometry and compact outside-rim source receive prospective guards");
            check(known(staged.snapshot(),near)&&known(staged.snapshot(),gain)&&!known(staged.snapshot(),far),
                    "candidate keeps near receiver and marks edited section UNKNOWN");
            var cache=GeometryReflectionScene.class.getDeclaredField("cachedGuardedPublication");
            cache.setAccessible(true);
            check(cache.get(scene)==staged,"prepared publication is cached while current");
            if(mode!=0) {
                scene.invalidate(world,mode==1 ? near : middle);
                check(cache.get(scene)==null,"source invalidation releases obsolete staged backing");
                check(!scene.acknowledgeGuardedPublication(staged),"source mutation during copies rejects whole pair");
                check(scene.presentationValid(base.generation()),"copy race leaves old ACK visible");
                if (GeometryReflectionModelCapture.entityTextureArrayEnabled()) {
                    var retainedRaw=GeometryReflectionScene.class.getDeclaredField("recoverableGuardedBacking");
                    retainedRaw.setAccessible(true);
                    Object savedRaw=retainedRaw.get(scene);
                    check(savedRaw!=null,"source change retains a raw backing for remasking");
                    scene.modelSources(new GeometryReflectionModelCapture.Snapshot(901,world,java.util.List.of(),0,0,0,901));
                    check(retainedRaw.get(scene)==savedRaw,"independent model revision retains recoverable terrain backing");
                }
                var recovered=scene.guardedUploadable();
                check(mode==1 ? recovered==null : recovered!=null,"camera-column proof gates remasked publication");
                var remasked=scene.ready();
                check(remasked!=null && !known(remasked,mode==1 ? near : middle) && known(remasked,gain),
                        "ordinary source churn reconstructs a current view of the immutable raw backing");
                if(mode==2) check(scene.acknowledgeGuardedPublication(recovered),"remasked distant mutation publishes with spatial guard");
                scene.reload();
                check(scene.guardedUploadable()==null && scene.ready()==null,
                        "hard atlas barrier cannot resurrect retained raw backing");
            } else {
                check(scene.acknowledgeGuardedPublication(staged),"guarded candidate ACK after exact validation");
                check(cache.get(scene)==null,"ACK releases staged publication cache");
                check(scene.presentationValid(staged.snapshot().generation()),"guarded packet remains valid");
                check(scene.regionalProtection(staged.snapshot().generation())==staged.guard(),
                        "ACK retains exact pre-staged guard identity");
                scene.reload();
                check(!scene.presentationValid(staged.snapshot().generation()),"atlas reload still revokes guarded packet");
            }
            System.out.println("GEOMETRY_REFLECTION_GUARDED_PUBLICATION PASS mode="+mode);
        } finally {
            scene.beforeSourceBuildCompletionForTests=null;releaseFirst.countDown();releaseSecond.countDown();
            scene.suspend();try{scene.worker.submit(()->{}).get(5,TimeUnit.SECONDS);}finally{scene.nanoTime=System::nanoTime;}
        }
    }
    private static void flightPreloadPriority() throws Exception {
        check(GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.FULL,
                "flight priority test uses FULL field");
        String levelMixin = Files.readString(Path.of("src/main/java/com/metallum/mixin/lighting/GeometryReflectionColumnMixin.java"));
        check(levelMixin.contains("loadedColumn(this, pos.x(), pos.z())")
                        && levelMixin.contains("unloadColumn(this, chunk.getPos().x(), chunk.getPos().z())"),
                "load and unload notifications use distinct lifecycle paths");
        GeometryReflectionScene scene = GeometryReflectionScene.global();
        scene.suspend();
        AtomicLong now = new AtomicLong(10_000_000L);
        scene.nanoTime = now::get;
        Object world = new Object();
        try {
            // A bounded source queue sees forward and reverse flight over section boundaries,
            // including negative coordinates and varying altitude.
            for (int step = 0; step < 48; step++) {
                int sectionX = step < 24 ? step : 47 - step;
                int sectionY = 4 + step / 16;
                int sectionZ = -step;
                double x = sectionX * 16.0 + 8, y = sectionY * 16.0 + 8, z = sectionZ * 16.0 + 8;
                scene.camera(world, x, y, z);
                long cameraKey = SectionPos.asLong(sectionX, sectionY, sectionZ);
                var picks = scene.preloadKeys(4);
                check(!picks.isEmpty() && picks.get(0) == cameraKey,
                        "flight prioritizes the current receiver cell at step " + step);
                check(picks.size() <= 4, "preload pending limit remains bounded");
                if (step == 12) {
                    long otherColumn = SectionPos.asLong(sectionX + 1, sectionY, sectionZ);
                    scene.unavailable(world, cameraKey);
                    scene.unavailable(world, otherColumn);
                    check(!scene.preloadKeys(4).contains(cameraKey), "unloaded section observes retry cooldown");
                    scene.loadedColumn(world, sectionX, sectionZ);
                    check(!scene.preloadKeys(GeometryReflectionRangeConfig.COVERAGE_CELLS).contains(otherColumn),
                            "loading one column does not cancel another column's cooldown");
                    check(scene.preloadKeys(4).get(0) == cameraKey,
                            "load notification immediately retries the receiver without waiting for the cooldown");
                    check(scene.needsLoadedAirRecovery(world, cameraKey),
                            "a load notification alone does not certify air or a current owner");
                }
                scene.knownEmpty(world, cameraKey);
                now.addAndGet(20_000_000L);
            }
            scene.close(world);
            scene.camera(world, 8.0, 65.0, -8.0);
            scene.camera(world, 8.5, 65.0, -8.0);
            var moving = scene.preloadKeys(4);
            check(moving.get(0) == SectionPos.asLong(0, 4, -1), "movement keeps the current receiver first");
            check(moving.get(1) == SectionPos.asLong(1, 3, -1), "the next slot prepares water ahead");
            scene.camera(world, -80.0, 65.0, -8.0);
            var cut = scene.preloadKeys(4);
            check(cut.get(0) == SectionPos.asLong(-5, 4, -1), "camera cuts clear the old direction");
            System.out.println("GEOMETRY_REFLECTION_FLIGHT_PRELOAD PASS current-cell/retry/negative-coordinates");
        } finally {
            scene.suspend();
            try { scene.worker.submit(() -> {}).get(5, TimeUnit.SECONDS); }
            finally { scene.nanoTime = System::nanoTime; }
        }
    }
    public static void main(String[] args) throws Exception {
        GeometryReflectionSourceDigestTests.run();
        check(GeometryReflectionRuntime.layoutEnabled(), "fresh geometry opt-in JVM required");
        if (args.length == 1 && args[0].equals("--guarded-publication-only")) {
            guardedPublicationReplay(0); guardedPublicationReplay(1); guardedPublicationReplay(2); return;
        }
        if (args.length == 1 && args[0].equals("--flight-preload-only")) {
            flightPreloadPriority();
            return;
        }
        if(args.length==1&&args[0].equals("--regional-integration-only")) {
            regionalIntegratedChurn();
            regionalCompletedSourceHandoff();
            regionalHardBarrierReplay("world"); regionalHardBarrierReplay("device");
            regionalGuardGeometryReplay();
            exactAdditiveGuardReplay();
            regionalUnboundedRefusalReplay();
            regionalOutsideRimUnboundedRefusalReplay();
            regionalChestHardFenceReplay();
            partialCameraMotionStream(false,true); partialCameraMotionStream(true,true);
            savedFrameReceiverCoverageReplay();
            return;
        }

        if (args.length == 1 && args[0].equals("--partial-camera-stall-oracle")) {
            partialCameraMotionStream(false, false);
            partialCameraMotionStream(true, false);
            return;
        }
        if (args.length == 1 && args[0].equals("--partial-camera-progress-only")) {
            partialCameraMotionStream(false, true);
            partialCameraMotionStream(true, true);
            partialCameraSourceBarrierReplay("block");
            partialCameraSourceBarrierReplay("column");
            partialCameraSourceBarrierReplay("world");
            partialCameraSourceBarrierReplay("atlas");
            partialCameraSourceBarrierReplay("device");
            partialCameraNoKnownOverlapReplay();
            savedFrameReceiverCoverageReplay();
            System.out.println("GEOMETRY_REFLECTION_PARTIAL_CAMERA PASS sparse-receiver/motion/proofs/hard-fences/UNKNOWN");
            return;
        }
        if (args.length == 1 && args[0].equals("--continuous-saved-frame-only")) {
            continuousSavedFrameMovementReplay();
            return;
        }
        if (args.length == 1 && args[0].equals("--publication-only")) {
            incompleteReplacementAckReplay(false);
            incompleteReplacementAckReplay(true);
            savedFrameMovementReplay(false);
            savedFrameMovementReplay(true);
            continuousSavedFrameMovementReplay();
            sourceInvalidationSameOriginRebaseInvariants(GeometryReflectionScene.global());
            retainedFrameColumnUnloadReplay(false);
            retainedFrameColumnUnloadReplay(true);
            savedFrameReceiverCoverageReplay();
            sourceCompletionProgressReplay();
            sourceBuildMovementAndMutationReplay();
            continuousMutationScrollFreshAckReplay();
            sourceBuildAuthorityBarrierReplay();
            System.out.println("GEOMETRY_REFLECTION_PUBLICATION PASS incomplete-ACK/saved-X/saved-Y/progress/epochs/hard-fences");
            return;
        }
        if (args.length == 1 && args[0].equals("--continuous-stale-hold-only")) {
            continuousMutationScrollFreshAckReplay();
            return;
        }
        if (args.length == 1 && args[0].equals("--stale-display-only")) {
            staleDisplayFullMutationReplay();
            return;
        }
        if (args.length == 1 && args[0].equals("--source-progress-only")) {
            sourceCompletionProgressReplay();
            sourceBuildMovementAndMutationReplay();
            continuousMutationScrollFreshAckReplay();
            sourceBuildAuthorityBarrierReplay();
            return;
        }
        if (args.length == 1 && args[0].equals("--off-local-hard-barrier-only")) {
            offProfileLocalHardBarrierReplay();
            return;
        }
        hardInvalidationReasonInvariants();
        if (args.length == 1 && args[0].equals("--overlap-rebase-only")) {
            check(GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.FULL,
                    "overlap rebase proof runs with the FULL profile");
            overlapPacketInvariants();
            GeometryReflectionScene scene = GeometryReflectionScene.global();
            scene.nanoTime = clock::get;
            singleAxisOverlapRebaseCoverage(scene);
            knownAirOutgoingHaloPrecisionInvariant(scene);
            nonAirOutgoingHaloWaitsForSourceRebuild(scene);
            coalescedOverlapRebaseInvariants(scene);
            sourceChangesDuringInFlightRebaseInvariants(scene);
            sourceWorkerSerializedRebaseInvariant(scene);
            repeatedMovingOriginCoverageInvariant(scene);
            noOverlapAndExactTtlInvariants(scene);
            sourceInvalidationSameOriginRebaseInvariants(scene);
            chestAwareOverlapRebaseInvariants(scene);
            sourceContracts();
            scene.suspend();
            System.out.println("GEOMETRY_REFLECTION_OVERLAP_REBASE PASS single-axis/coalesced/late-ACK/chest-source-proof");
            return;
        }
        overlapPacketInvariants();
        if (args.length == 1 && args[0].equals("--full-default-source-count")) {
            check(GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.FULL,
                    "default output proof runs with FULL profile");
            check(GeometryReflectionRangeConfig.HALF_XZ_SECTIONS == 4,
                    "default output proof runs on half-4 field");
            check(!GeometryReflectionFarVoxelProxy.ENABLED,
                    "default output proof has far voxel proxy disabled");
            GeometryReflectionScene scene = GeometryReflectionScene.global();
            Object world = new Object();
            scene.camera(world, 0, 0, 0);
            long farKey = SectionPos.asLong(3, 0, 3);
            float[][] farQuad = farQuad();
            var stamp = scene.begin(world, farKey);
            scene.publish(new GeometryReflectionScene.Candidate(stamp, farQuad, true, scene.reserve(2),
                    new GeometryReflectionMesh.QuadSource[] {new GeometryReflectionMesh.QuadSource(true, 0)}));
            var snapshot = present(scene);
            check(snapshot.sourceTriangles() == 2 && snapshot.outputTriangles() == 2,
                    "FULL default publishes the same source and output triangle counts for eligible far SOLID geometry");
            check(snapshot.coarsenedQuads() == 0 && snapshot.mergedQuads() == 0
                            && snapshot.farVoxelProxyStats().proxiedCells() == 0,
                    "FULL default does not invoke appearance simplification, merging, or voxel proxies");
            scene.suspend();
            regionalCompletedSourceHandoff();
            regionalHardBarrierReplay("world");
            regionalHardBarrierReplay("device");
            regionalGuardGeometryReplay();
            exactAdditiveGuardReplay();
            regionalUnboundedRefusalReplay();
            regionalOutsideRimUnboundedRefusalReplay();
            regionalChestHardFenceReplay();
            regionalIntegratedChurn();
            flightPreloadPriority();
            ChestReflectionFlightTests.run();
            System.out.println("GEOMETRY_REFLECTION_FULL_DEFAULT_OUTPUT PASS source=2 output=2 simplified=0 proxy=0");
            return;
        }
        GeometryReflectionScene scene = GeometryReflectionScene.global();
        scene.nanoTime = clock::get;
        Object world = new Object(), otherWorld = new Object();
        long key = SectionPos.asLong(0,0,0), neighbor = SectionPos.asLong(1,0,0);
        if(args.length>0) {
            scene.camera(world,0,0,0);
            long leaving=SectionPos.asLong(-2,0,0);
            if(args.length>1&&args[1].equals("chest-event")) {
                scene.enableChestSources();
                for(int z=-2;z<2;z++)for(int y=-2;y<2;y++)for(int x=-2;x<2;x++)
                    scene.chestSection(world,SectionPos.asLong(x,y,z),new float[0][]);
            }
            scene.knownEmpty(world,leaving);classifyRest(scene,world,leaving);
            var certified=present(scene);scene.camera(world,16,0,0);
            if(args[0].equals("camera-only")) {
                clock.addAndGet(30_000_000_000L);
                check(scene.presentationValid(certified.generation()),
                        "camera-only scrolling does not expire a same-world compatible ACK packet");
                await(() -> scene.uploadable() != null,"camera transition produces a current-origin overlap packet");
                var recovery = scene.uploadable();
                check(recovery.generation() == scene.generation() && scene.acknowledgePresentation(recovery)
                                && scene.presentationValid(recovery.generation()),
                        "current-origin overlap packet is ACKed without a timeout blackout");
                clock.addAndGet(30_000_000_000L);
                check(scene.presentationValid(recovery.generation()),
                        "ACKed compatible coverage stays valid beyond the former two-second camera TTL");
            } else if(args[0].equals("outside-mutation")) {
                String event=args.length>1?args[1]:"dirty";
                switch(event) {
                    case "dirty" -> scene.invalidate(world,leaving);
                    case "rebuild-begin" -> scene.begin(world,leaving);
                    case "delete" -> scene.remove(world,leaving);
                    case "column-unload" -> scene.unloadColumn(world,-2,0);
                    case "chest-event" -> scene.invalidateChest(world,leaving);
                    default -> throw new IllegalArgumentException(event);
                }
                var stale = new GeometryReflectionScene.PresentationValidity();
                scene.presentationValidity(certified.generation(), stale);
                check(stale.valid() && !stale.sourceAuthorityCurrent() && stale.staleVisualAllowed(),
                        "local mutation retains only the last-good presentation during replacement: "+event);
                clock.addAndGet(FORMER_STALE_TTL_NANOS);
                check(scene.presentationValid(certified.generation()),
                        "local mutation retains the single last-ACK packet while rebuilding: "+event);
            } else throw new IllegalArgumentException(args[0]);
            scene.suspend();System.out.println("GEOMETRY_REFLECTION_ISOLATED_ORACLE PASS "+args[0]);return;
        }
        scene.camera(world,0,0,0);
        check(scene.preloadKeys(4).size()==4,"preload capacity");
        var old=scene.begin(world,key);var oldLease=scene.reserve(1);
        var newer=scene.begin(world,key);scene.publish(candidate(old,oldLease));
        await(()->scene.retainedTriangles()==0,"superseded source releases its lease");
        scene.publish(candidate(newer,scene.reserve(1)));
        var partial=present(scene);
        check(known(partial,key)&&!known(partial,neighbor),"unclassified startup cells remain UNKNOWN in partial field");
        classifyRest(scene,world,key);var first=present(scene);

        // Keep the last immutable ACK for a short visual grace while a whole current
        // source packet is built; do not publish an edit-derived UNKNOWN hole first.
        scene.knownEmpty(world,neighbor);var beforeEdit=present(scene);
        var editValidity = new GeometryReflectionScene.PresentationValidity();
        scene.presentationValidity(beforeEdit.generation(), editValidity);
        check(editValidity.valid() && editValidity.certified() && editValidity.sourceAuthorityCurrent()
                        && !editValidity.staleVisualAllowed(),
                "ACKed scene starts source-authoritative, with no stale visual exception");
        scene.invalidate(world,key);
        scene.presentationValidity(beforeEdit.generation(), editValidity);
        boolean retainEditedAck = GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.FULL;
        check(editValidity.certified() && !editValidity.sourceAuthorityCurrent()
                        && editValidity.valid() == retainEditedAck
                        && editValidity.staleVisualAllowed() == retainEditedAck,
                "source edit must revoke authority and retain the ACK only for FULL profile");
        publishAuthorizedEmpty(scene, world, key);
        await(() -> scene.uploadable()!=null && scene.uploadable().generation()==scene.generation(),
                "current source build produces a replacement packet");
        var restored=scene.uploadable();
        check(restored!=null&&known(restored,key)&&restored.outputTriangles()==0,
                "fresh known-air packet removes the old triangles and restores current coverage");
        check(scene.acknowledgePresentation(restored),"replacement packet is atomically ACKed when ready");
        scene.presentationValidity(restored.generation(), editValidity);
        check(editValidity.valid() && editValidity.certified() && editValidity.sourceAuthorityCurrent()
                        && !editValidity.staleVisualAllowed() && editValidity.staleAgeNanos() == -1L,
                "only a fresh packet ACK restores source authority and clears the stale age");
        check(!scene.presentationValid(beforeEdit.generation()),"replacement ACK retires the previous GPU packet");
        check(scene.preloadKeys(64).isEmpty(),"ordinary edit preserves other classifications");
        check(!scene.acknowledgePresentation(beforeEdit),"copy-race pre-edit candidate cannot be acknowledged");

        // A camera recenter keeps the immutable same-world ACK visible during a full-source
        // rebuild. FULL can rebase proven overlap to the new origin; other profiles wait
        // for their own current-origin packet instead of publishing a transformed derivative.
        int priorPresentedOriginX = restored.targetOriginX();
        scene.camera(world,16,0,0);
        scene.presentationValidity(restored.generation(), editValidity);
        check(editValidity.valid() && editValidity.sourceAuthorityCurrent() && !editValidity.staleVisualAllowed()
                        && editValidity.presentedOriginX() == priorPresentedOriginX
                        && editValidity.targetOriginX() != priorPresentedOriginX,
                "camera scroll retains current source authority and the saved packet origin during reanchor");
        clock.addAndGet(GeometryReflectionScene.MIN_TRANSITION_PUBLISH_INTERVAL_NANOS);
        var shifted=present(scene);
        check(!scene.presentationValid(restored.generation()),
                "current-origin ACK retires the old-frame packet after camera recenter");
        check(shifted.targetOriginX() * 16 == -16,"recentered replacement swaps logical target origin atomically");
        check(!known(shifted,SectionPos.asLong(2,-2,-2)),"unclassified entering cells remain UNKNOWN in a prompt partial publication");
        long entering=SectionPos.asLong(2,-2,-2);
        var enteringStamp=scene.begin(world,entering);
        scene.publish(candidate(enteringStamp,scene.reserve(1)));
        clock.addAndGet(GeometryReflectionScene.MIN_TRANSITION_PUBLISH_INTERVAL_NANOS);
        var arriving=present(scene);
        check(known(arriving,entering)&&!known(arriving,SectionPos.asLong(2,1,1)),
                "newly arriving cells publish incrementally while unrelated field cells remain UNKNOWN");

        boolean fullProfile = GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.FULL;
        if (fullProfile) {
            // Edits to previously covered cells outside the new preparation grid retain the
            // old packet until a coherent replacement is ACKed. UNKNOWN old
            // cells cannot support a hit and do not invalidate unaffected known coverage.
            scene.suspend();scene.camera(world,0,0,0);
            long leaving=SectionPos.asLong(-2,0,0);scene.knownEmpty(world,leaving);
            scene.knownEmpty(world,key);classifyRest(scene,world,leaving);scene.knownEmpty(world,key);
            var beforeLeaving=present(scene);scene.camera(world,16,0,0);
            scene.invalidate(otherWorld,leaving);
            check(scene.presentationValid(beforeLeaving.generation()),"unrelated world cannot revoke current proof");
            scene.invalidate(world,leaving);
            check(scene.presentationValid(beforeLeaving.generation()),"edit outside preparation retains prior packet during replacement");
            clock.addAndGet(GeometryReflectionScene.MIN_TRANSITION_PUBLISH_INTERVAL_NANOS);
            var leavingMasked=present(scene);check(known(leavingMasked,key),"partial recentered field keeps supported overlap");
            scene.invalidate(world,SectionPos.asLong(2,1,1));
            check(scene.presentationValid(leavingMasked.generation()),"mutation to previously UNKNOWN cell preserves safe old hits");
            // Column lifecycle also covers known-empty cells outside the new preparation grid.
            scene.suspend();scene.camera(world,0,0,0);scene.knownEmpty(world,leaving);
            classifyRest(scene,world,leaving);var beforeUnload=present(scene);scene.camera(world,16,0,0);
            scene.unloadColumn(world,-2,0);
            check(scene.presentationValid(beforeUnload.generation()),"known-air unload keeps prior packet during replacement");
            clock.addAndGet(FORMER_STALE_TTL_NANOS);
            check(scene.presentationValid(beforeUnload.generation()),"unloaded source retains the compatible last-ACK packet during recovery");
        }

        // Pause the worker: stale completion cannot resurrect a changed source; immutable
        // leases live until that queued worker actually completes.
        scene.suspend();scene.camera(world,0,0,0);classifyRest(scene,world,key);
        CountDownLatch held=new CountDownLatch(1),release=new CountDownLatch(1);
        scene.worker.execute(()->{held.countDown();try{release.await(2,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}});
        check(held.await(2,TimeUnit.SECONDS),"worker pause admitted");
        var leaseStamp=scene.begin(world,key);scene.publish(candidate(leaseStamp,scene.reserve(1)));
        scene.invalidate(world,key);release.countDown();
        await(()->scene.retainedTriangles()==0,"stale worker releases source payload");
        scene.unavailable(world,key);
        clock.addAndGet(GeometryReflectionScene.MIN_TRANSITION_PUBLISH_INTERVAL_NANOS);
        var staleMasked=present(scene);check(!known(staleMasked,key),"late worker cannot publish old geometry");
        var synthetic=scene.emptyStamp(world,key);scene.unavailable(world,key);
        scene.publish(new GeometryReflectionScene.Candidate(synthetic,new float[0][],true,null));
        // The safe UNKNOWN presentation remains eligible even when reclassification waits.
        check(scene.presentationValid(staleMasked.generation()),"UNKNOWN source work preserves already-safe presentation");
        scene.knownEmpty(world,key);var available=present(scene);check(known(available,key),"fresh known-air receipt recovers");
        var timeout=scene.begin(world,key);var timedLease=scene.reserve(1);
        clock.addAndGet(GeometryReflectionScene.SOURCE_TIMEOUT_NANOS-1);scene.begin(world,key);
        clock.incrementAndGet();scene.preloadKeys(64);
        check(!scene.preloadKeys(64).contains(key),"latest source job keeps full timeout budget");
        clock.addAndGet(GeometryReflectionScene.SOURCE_TIMEOUT_NANOS);scene.preloadKeys(64);
        scene.publish(candidate(timeout,timedLease));await(()->scene.retainedTriangles()==0,"timed-out task releases payload");
        check(!known(present(scene),key),"timed-out source remains UNKNOWN");

        // Hard identity boundaries remain unconditional.
        scene.knownEmpty(world,key);var preAtlas=present(scene);scene.reload();
        scene.presentationValidity(preAtlas.generation(), editValidity);
        check(!scene.presentationValid(preAtlas.generation())&&scene.retainedPackedBytes()==0
                        && !editValidity.certified() && !editValidity.sourceAuthorityCurrent()
                        && !editValidity.staleVisualAllowed(),"atlas hard barrier revokes both authority and visual permission");
        scene.knownEmpty(world,key);classifyRest(scene,world,key);var preWorld=present(scene);
        scene.camera(otherWorld,0,0,0);
        scene.presentationValidity(preWorld.generation(), editValidity);
        check(!scene.presentationValid(preWorld.generation()) && !editValidity.certified()
                        && !editValidity.sourceAuthorityCurrent() && !editValidity.staleVisualAllowed(),
                "world hard barrier revokes both authority and visual permission");
        scene.knownEmpty(otherWorld,key);classifyRest(scene,otherWorld,key);var preDevice=present(scene);
        scene.deviceClosed();check(!scene.presentationValid(preDevice.generation()),"device hard barrier");
        scene.camera(otherWorld,0,0,0);scene.knownEmpty(otherWorld,key);classifyRest(scene,otherWorld,key);var preOff=present(scene);
        System.setProperty("metallum.water_reflection_mode","off");
        check(!scene.presentationValid(preOff.generation())&&scene.reserve(1)==null,"OFF hard barrier");
        System.setProperty("metallum.water_reflection_mode","geometry");
        check(!scene.presentationValid(preOff.generation()),"ON cannot resurrect old field");

        // Count actual payload admission and retain the existing finite source/worker cap.
        scene.suspend();scene.camera(world,0,0,0);classifyRest(scene,world,key);
        var atCap=scene.begin(world,key);var overCap=scene.begin(world,neighbor);
        float[] tri=new float[36];tri[4]=1;tri[9]=1;
        float[][] payload=new float[GeometryReflectionBvh.MAX_TRIANGLES][];java.util.Arrays.fill(payload,tri);
        scene.publish(new GeometryReflectionScene.Candidate(atCap,payload,true,scene.reserve(payload.length)));
        scene.publish(candidate(overCap,scene.reserve(1)));var capped=present(scene);
        check(capped.packedValue(6)==GeometryReflectionBvh.MAX_TRIANGLES&&!known(capped,neighbor),"cap-rejected whole cell stays UNKNOWN");
        scene.suspend();await(()->scene.retainedTriangles()==0,"cap payload retired");
        var budgetA=scene.reserve(32768);var budgetB=scene.reserve(32768);
        check(budgetA!=null&&budgetB!=null&&scene.reserve(1)==null,"unchanged two-scene lease cap");
        GeometryReflectionScene.release(new GeometryReflectionScene.Candidate(null,new float[0][],false,budgetA));
        GeometryReflectionScene.release(new GeometryReflectionScene.Candidate(null,new float[0][],false,budgetB));
        scene.close(world);
        if (GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.FULL)
            {
                singleAxisOverlapRebaseCoverage(scene);
                coalescedOverlapRebaseInvariants(scene);
                sourceChangesDuringInFlightRebaseInvariants(scene);
                noOverlapAndExactTtlInvariants(scene);
                sourceInvalidationSameOriginRebaseInvariants(scene);
                chestAwareOverlapRebaseInvariants(scene);
            }
        sourceContracts();
        System.out.println("GEOMETRY_REFLECTION_CONTINUITY PASS partial/edit/bounded-retention/camera-recenter/outside-volume/unknown/worker/timeout/identity/caps");
    }

    private static void hardInvalidationReasonInvariants() {
        GeometryReflectionScene scene = GeometryReflectionScene.global();
        Object world = new Object();
        GeometryReflectionScene.PresentationValidity context = new GeometryReflectionScene.PresentationValidity();
        scene.open(world);
        scene.presentationContext(-1, "no-current-packet", context);
        check(context.hardInvalidationReason() == GeometryReflectionScene.HardInvalidationReason.OPEN_WORLD_IDENTITY
                        && context.hardInvalidationReason().diagnosticName().equals("open_world_identity")
                        && context.hardInvalidationRevision() > 0
                        && context.transitionReason().equals("hard-invalidation"),
                "no-current bind context carries open caller reason separately from transition reason");
        long openRevision = context.hardInvalidationRevision();
        scene.close(world);
        scene.presentationContext(-1, "no-current-packet", context);
        check(context.hardInvalidationReason() == GeometryReflectionScene.HardInvalidationReason.WORLD_CLOSE
                        && context.hardInvalidationReason().diagnosticName().equals("world_close")
                        && context.hardInvalidationRevision() > openRevision,
                "world-close caller reason/revision reaches the reusable bind context");
    }
    private static void overlapPacketInvariants() throws Exception {
        check(GeometryReflectionScene.overlapCellCount(-4, -2, -4, -5, -2, -4, 8, 4) == 224,
                "negative section origins retain the exact 7x4x8 overlap");
        check(GeometryReflectionScene.overlapCellCount(-4, -2, -4, 4, 2, 4, 8, 4) == 0,
                "disjoint packets have no safe rebase overlap");
        int halfX = GeometryReflectionRangeConfig.HALF_XZ_SECTIONS;
        int halfY = GeometryReflectionRangeConfig.HALF_Y_SECTIONS;
        int width = GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS;
        int height = GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS;
        int originX = -halfX, originY = -halfY, originZ = -halfX;
        check(GeometryReflectionScene.overlapCellCount(
                        originX, originY, originZ, originX - 1, originY, originZ, width, height)
                        == (width - 1) * height * width,
                "one negative-X crossing retains exact layout-dependent overlap");
        boolean[] baseCoverage = new boolean[GeometryReflectionRangeConfig.COVERAGE_CELLS];
        int centerX = width / 2, centerY = height / 2, centerZ = width / 2;
        baseCoverage[GeometryReflectionRangeConfig.cellIndex(centerX, centerY, centerZ)] = true;
        float[] triangle = new float[36]; triangle[4] = 1f; triangle[9] = 1f;
        float[] base = GeometryReflectionBvh.build(new float[][] {triangle},
                originX * 16, originY * 16, originZ * 16, baseCoverage, 7);
        boolean[] targetCoverage = new boolean[GeometryReflectionRangeConfig.COVERAGE_CELLS];
        targetCoverage[GeometryReflectionRangeConfig.cellIndex(centerX + 1, centerY, centerZ)] = true;
        float[] moved = GeometryReflectionScene.transformPackedPacket(base,
                originX, originY, originZ, originX - 1, originY, originZ,
                targetCoverage, 8);
        check(moved != null && moved[0] == (originX - 1) * 16f
                        && moved[1] == originY * 16f && moved[2] == originZ * 16f,
                "packed header remaps negative world origins without sign loss");
        int nodeStart = GeometryReflectionBvh.HEADER_VECTORS * 4;
        check(moved[nodeStart] == base[nodeStart] + 16f
                        && moved[nodeStart + 4] == base[nodeStart + 4] + 16f,
                "packed BVH node bounds follow the section origin");
        int triangleStart = (int)moved[5] * 4;
        check(moved[triangleStart] == base[(int)base[5] * 4] + 16f
                        && moved[triangleStart + 5] == base[(int)base[5] * 4 + 5],
                "packed triangle positions translate while non-position lanes remain byte-identical");
        for (int i = 0; i < targetCoverage.length; i++)
            check(moved[8 + i] == (targetCoverage[i] ? 1f : 0f), "rebased coverage mask is exact");
        boolean[] known = new boolean[GeometryReflectionRangeConfig.COVERAGE_CELLS];
        java.util.Arrays.fill(known, true);
        long[] tasks = new long[known.length]; java.util.Arrays.fill(tasks, 9L);
        java.util.BitSet air = new java.util.BitSet(known.length); air.set(0, known.length);
        long changedSection = SectionPos.asLong(originX + width - 1, 0, originZ + centerZ);
        GeometryReflectionScene.maskUnknownHalo(known, air, tasks,
                changedSection, originX, originY, originZ);
        int haloCell = GeometryReflectionRangeConfig.cellIndex(width - 2, centerY, centerZ - 1);
        int distantCell = GeometryReflectionRangeConfig.cellIndex(0, centerY, centerZ - 1);
        check(!known[haloCell] && known[distantCell]
                        && tasks[haloCell] == 0 && !air.get(haloCell),
                "source invalidation halo remaps negative section keys and clears task/AIR proof");
        String mesh = Files.readString(Path.of("src/main/java/com/metallum/client/lighting/reflection/geometry/GeometryReflectionMesh.java"));
        String shader = Files.readString(Path.of("src/main/java/com/metallum/client/lighting/reflection/geometry/GeometryReflectionShader.java"));
        check(mesh.contains("packed * (32f / 1048576f) - 8f")
                        && shader.contains("status = 2.0; return travelled;")
                        && shader.contains("distance > nearest + 0.002"),
                "UNKNOWN DDA entry precedes accepted terrain's at-most-eight-block section protrusion by more than hit epsilon");
    }

    private static void coalescedOverlapRebaseInvariants(GeometryReflectionScene scene) throws Exception {
        scene.suspend();
        Object world = new Object();
        scene.camera(world, 0, 0, 0);
        long changed = SectionPos.asLong(0, 0, 0), stable = SectionPos.asLong(0, 0, 2);
        var changedStamp = scene.begin(world, changed);
        scene.publish(candidate(changedStamp, scene.reserve(1)));
        var stableStamp = scene.begin(world, stable);
        scene.publish(candidate(stableStamp, scene.reserve(1)));
        var acknowledged = present(scene);
        check(known(acknowledged, changed) && known(acknowledged, stable), "rebase fixture has two ACKed sources");

        CountDownLatch held = new CountDownLatch(1), release = new CountDownLatch(1);
        scene.worker.execute(() -> {
            held.countDown();
            try { release.await(2, TimeUnit.SECONDS); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        });
        check(held.await(2, TimeUnit.SECONDS), "rebase coalescing worker pause admitted");
        try {
            scene.camera(world, 16, 0, 0);
            scene.invalidate(world, changed);
            scene.camera(world, -16, 0, 0);
        } finally { release.countDown(); }

        publishAuthorizedEmpty(scene, world, changed);
        clock.addAndGet(GeometryReflectionScene.MIN_TRANSITION_PUBLISH_INTERVAL_NANOS * 2);
        try {
            await(() -> scene.uploadable() != null && !scene.uploadable().overlapRebase()
                            && known(scene.uploadable(), changed),
                    "coalesced current source publishes without an intermediate UNKNOWN ACK");
        } catch (AssertionError failure) {
            var current = scene.ready();
            String readyState = current == null ? "null" : "generation=" + current.generation()
                    + ",target=" + current.targetOriginX() + "," + current.targetOriginY() + "," + current.targetOriginZ()
                    + ",storage=" + current.storageOriginX() + "," + current.storageOriginY() + "," + current.storageOriginZ()
                    + ",refresh=" + current.packetView().needsStorageRefresh(-5, -2, -4)
                    + ",overlap=" + current.overlapRebase() + ",known=" + current.knownCellCount();
            throw new AssertionError("replacement state status=" + scene.status() + " generation="
                    + scene.generation() + " transition=" + scene.transitionTelemetry() + " ready=" + readyState,
                    failure);
        }
        var rebased = scene.uploadable();
        check(!rebased.overlapRebase() && rebased.generation() == scene.generation()
                        && rebased.targetOriginX() * 16 == -80,
                "the current source build publishes only at the latest negative-coordinate origin");
        check(known(rebased, stable) && known(rebased, changed),
                "the fresh packet carries the accepted replacement and stable overlap source");
        check(!scene.acknowledgePresentation(acknowledged), "late ACK from the pre-crossing packet is rejected");
        check(scene.acknowledgePresentation(rebased), "current target and source epochs permit the rebase ACK");
        scene.suspend();
    }

    private static void sourceChangesDuringInFlightRebaseInvariants(GeometryReflectionScene scene) throws Exception {
        scene.suspend();
        Object world = new Object();
        scene.camera(world, 0, 0, 0);
        int ox = -GeometryReflectionRangeConfig.HALF_XZ_SECTIONS;
        int oy = -GeometryReflectionRangeConfig.HALF_Y_SECTIONS;
        for (int z = 0; z < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; z++)
            for (int y = 0; y < GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS; y++)
                for (int x = 0; x < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; x++)
                    scene.knownEmpty(world, SectionPos.asLong(ox + x, oy + y, ox + z));
        long changed = SectionPos.asLong(0, 0, 0);
        var boundaryStamp = scene.begin(world, changed);
        scene.publish(boundaryCrossingCandidate(boundaryStamp, scene.reserve(1)));
        var base = present(scene);
        check(base.knownCellCount() == GeometryReflectionRangeConfig.COVERAGE_CELLS,
                "in-flight source mutation fixture begins with full known coverage");

        CountDownLatch captured = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicBoolean first = new AtomicBoolean(true);
        scene.beforeSourceBuildCompletionForTests = () -> {
            if (first.compareAndSet(true, false)) { captured.countDown(); latch(release); }
        };
        try {
            scene.camera(world, 16, 0, 0);
            check(captured.await(3, TimeUnit.SECONDS), "full source reanchor reaches its completion gate");
            scene.invalidate(world, changed);
            var stale = new GeometryReflectionScene.PresentationValidity();
            scene.presentationValidity(base.generation(), stale);
            check(stale.valid() && !stale.sourceAuthorityCurrent() && stale.staleVisualAllowed(),
                    "local mutation keeps the last ACK visible while the source reanchor is in flight");
        } finally {
            release.countDown();
            scene.beforeSourceBuildCompletionForTests = null;
        }

        publishAuthorizedEmpty(scene, world, changed);
        clock.addAndGet(GeometryReflectionScene.MIN_TRANSITION_PUBLISH_INTERVAL_NANOS);
        await(() -> scene.uploadable() != null && scene.uploadable().generation() == scene.generation()
                        && !scene.uploadable().overlapRebase() && known(scene.uploadable(), changed),
                "current source build replaces the stale captured reanchor without publishing old geometry");
        var rebased = scene.uploadable();
        check(!rebased.overlapRebase() && rebased.generation() == scene.generation()
                        && rebased.targetOriginX() == base.targetOriginX() + 1
                        && rebased.knownCellCount() == GeometryReflectionRangeConfig.COVERAGE_CELLS - 32,
                "current source build publishes the current replacement and fresh overlap census together");
        check(known(rebased, changed) && known(rebased, SectionPos.asLong(1, 0, 0))
                        && known(rebased, SectionPos.asLong(3, 0, 3)),
                "accepted replacement and unchanged overlap cells share one current BVH packet");
        check(!scene.acknowledgePresentation(base), "late pre-transition ACK cannot restore older origin/source authority");
        check(scene.acknowledgePresentation(rebased) && scene.presentationValid(rebased.generation()),
                "current target and per-cell proofs permit the reconciled packet ACK");
        check(scene.retainedPackedBytes() == rebased.packedByteLength(),
                "after the atomic ACK only the current packet remains retained");
        scene.suspend();
    }

    private static void noOverlapAndExactTtlInvariants(GeometryReflectionScene scene) throws Exception {
        var editValidity = new GeometryReflectionScene.PresentationValidity();
        scene.suspend();
        Object world = new Object();
        scene.camera(world, 0, 0, 0);
        int ox = -GeometryReflectionRangeConfig.HALF_XZ_SECTIONS;
        int oy = -GeometryReflectionRangeConfig.HALF_Y_SECTIONS;
        for (int z = 0; z < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; z++)
            for (int y = 0; y < GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS; y++)
                for (int x = 0; x < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; x++)
                    scene.knownEmpty(world, SectionPos.asLong(ox + x, oy + y, ox + z));
        var base = present(scene);
        scene.camera(world, (GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS + 1) * 16.0, 0, 0);
        clock.addAndGet(GeometryReflectionScene.MIN_TRANSITION_PUBLISH_INTERVAL_NANOS);
        check(scene.presentationValid(base.generation()),
                "zero-overlap keeps only the prior same-world ACK while a new backing is built");
        await(() -> scene.uploadable() != null, "zero-overlap starts a fresh source build");
        var fresh = scene.uploadable();
        check(fresh != null && !fresh.overlapRebase()
                        && fresh.targetOriginX() == (GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS + 1)
                                - GeometryReflectionRangeConfig.HALF_XZ_SECTIONS
                        && scene.acknowledgePresentation(fresh),
                "no-overlap fallback ACKs only a newly built current-origin packet");

        scene.suspend();
        scene.camera(world, 0, 0, 0);
        for (int z = 0; z < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; z++)
            for (int y = 0; y < GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS; y++)
                for (int x = 0; x < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; x++)
                    scene.knownEmpty(world, SectionPos.asLong(ox + x, oy + y, ox + z));
        base = present(scene);
        long changedKey = SectionPos.asLong(0, 0, 0);
        scene.invalidate(world, changedKey);
        clock.addAndGet(FORMER_STALE_TTL_NANOS / 2);
        scene.invalidate(world, changedKey);
        scene.presentationValidity(base.generation(), editValidity);
        long firstEventAge = FORMER_STALE_TTL_NANOS / 2;
        long sourceHardFloor = editValidity.hardFloor();
        check(editValidity.valid() && !editValidity.sourceAuthorityCurrent() && editValidity.staleVisualAllowed()
                        && editValidity.staleAgeNanos() == firstEventAge,
                "repeat mutation does not restart the first-event stale timer");
        scene.presentationValidity(base.generation(), editValidity);
        check(editValidity.staleAgeNanos() == firstEventAge,
                "repeated bind validity reads do not restart the stale timer");
        scene.camera(world, 16, 0, 0);
        scene.presentationValidity(base.generation(), editValidity);
        check(editValidity.valid() && editValidity.staleAgeNanos() == firstEventAge
                        && editValidity.presentedOriginX() == base.targetOriginX()
                        && editValidity.targetOriginX() != editValidity.presentedOriginX(),
                "camera movement retains the ACK packet origin and does not reset edit age");
        clock.addAndGet(FORMER_STALE_TTL_NANOS - firstEventAge);
        check(scene.presentationValid(base.generation()), "stale visual remains available beyond the former fixed TTL");
        scene.presentationValidity(base.generation(), editValidity);
        check(editValidity.valid() && editValidity.certified() && !editValidity.sourceAuthorityCurrent()
                        && editValidity.staleVisualAllowed()
                        && editValidity.reason().equals("stale-source-retained")
                        && editValidity.hardFloor() == sourceHardFloor
                        && editValidity.staleAgeNanos() == FORMER_STALE_TTL_NANOS,
                "elapsed time does not revoke display-only permission or change the hard floor");
        scene.suspend();
    }

    /** Repeated FULL source reanchors must stay current when camera movement lasts > one stale TTL. */
    private static void repeatedMovingOriginCoverageInvariant(GeometryReflectionScene scene) throws Exception {
        scene.suspend();
        Object world = new Object();
        scene.camera(world, 0, 0, 0);
        int ox = -GeometryReflectionRangeConfig.HALF_XZ_SECTIONS;
        int oy = -GeometryReflectionRangeConfig.HALF_Y_SECTIONS;
        for (int z = 0; z < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; z++)
            for (int y = 0; y < GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS; y++)
                for (int x = 0; x < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; x++)
                    scene.knownEmpty(world, SectionPos.asLong(ox + x, oy + y, ox + z));
        var base = present(scene);
        check(base.knownCellCount() == GeometryReflectionRangeConfig.COVERAGE_CELLS,
                "long movement fixture starts with fully certified known-air coverage");

        long start = clock.get();
        long lastGeneration = base.generation();
        for (int step = 0; step < 32; step++) {
            clock.addAndGet(200_000_000L);
            double cameraX = (step & 1) == 0 ? 16.0 : 0.0;
            int expectedOriginX = (step & 1) == 0 ? -3 : -4;
            scene.camera(world, cameraX, 0, 0);
            await(() -> scene.uploadable() != null && scene.uploadable().generation() == scene.generation()
                            && scene.uploadable().targetOriginX() == expectedOriginX,
                    "moving origin produces the next current-source packet");
            var scroll = scene.uploadable();
            check(!scroll.overlapRebase() && scroll.knownCellCount() > 0
                            && known(scroll, SectionPos.asLong(cameraX == 0.0 ? 0 : 1, 0, 0)),
                    "each source reanchor keeps the current camera region covered by current source proofs");
            check(scene.acknowledgePresentation(scroll), "each movement packet is atomically acknowledged");
            lastGeneration = scroll.generation();
        }
        var finalValidity = new GeometryReflectionScene.PresentationValidity();
        scene.presentationValidity(lastGeneration, finalValidity);
        check(clock.get() - start > FORMER_STALE_TTL_NANOS
                        && finalValidity.valid() && finalValidity.sourceAuthorityCurrent(),
                "repeated camera-only source reanchors remain current beyond the former stale TTL age="
                        + finalValidity.staleAgeNanos() + " presented=" + finalValidity.presentedGeneration()
                        + " requested=" + lastGeneration + " source_current=" + finalValidity.sourceAuthorityCurrent()
                        + " reason=" + finalValidity.reason() + " transition=" + scene.transitionTelemetry());
        scene.suspend();
    }

    /** Source builds stay serialized while the complete saved frame bridges a moving reanchor. */
    private static void sourceWorkerSerializedRebaseInvariant(GeometryReflectionScene scene) throws Exception {
        savedFrameMovementReplay(false);
    }

    private static void sourceInvalidationSameOriginRebaseInvariants(GeometryReflectionScene scene) throws Exception {
        scene.suspend(); Object world = new Object(); scene.camera(world, 0, 0, 0);
        classifyFieldAir(scene, world, -4, -2, -4);
        long changed = SectionPos.asLong(0, 0, 0), second = SectionPos.asLong(2, 0, 2);
        var stamp = scene.begin(world, changed);
        scene.publish(boundaryCrossingCandidate(stamp, scene.reserve(1)));
        stamp = scene.begin(world, second);
        scene.publish(boundaryCrossingCandidate(stamp, scene.reserve(1)));
        var base = present(scene);
        CountDownLatch captured = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicBoolean first = new AtomicBoolean(true);
        scene.beforeSourceBuildCompletionForTests = () -> {
            if (first.compareAndSet(true, false)) { captured.countDown(); latch(release); }
        };
        try {
            scene.remove(world, changed);
            check(captured.await(3, TimeUnit.SECONDS), "first incomplete removal capture is serialized");
            scene.remove(world, second);
            publishAuthorizedEmpty(scene, world, changed);
            release.countDown();
            await(() -> scene.ready() != null && known(scene.ready(), changed) && !known(scene.ready(), second),
                    "replacement capture contains one fresh source and one unresolved removal");
            clock.addAndGet(200_000_000L);
            var incomplete = scene.ready();
            var incompleteUpload = scene.uploadable();
            boolean incompleteAck = scene.acknowledgePresentation(incomplete);
            check(scene.presentationValid(base.generation()) && incompleteUpload == null && !incompleteAck,
                    "replacing one source cannot clear another source's stale hold or publish its UNKNOWN hole"
                            + " incomplete_generation=" + (incomplete == null ? -1 : incomplete.generation())
                            + " current_generation=" + scene.generation()
                            + " uploadable=" + (incompleteUpload == null ? "null" : incompleteUpload.generation())
                            + " incomplete_ACK=" + incompleteAck + " transition=" + scene.transitionTelemetry());
            publishAuthorizedEmpty(scene, world, second);
            var fresh = awaitUpload(scene);
            check(fresh.outputTriangles() == 0 && known(fresh, changed) && known(fresh, second)
                            && fresh.knownCellCount() == GeometryReflectionRangeConfig.COVERAGE_CELLS,
                    "both exact replacement AIR sources and all former halo cells share one fresh packet");
            check(scene.acknowledgePresentation(fresh) && !scene.acknowledgePresentation(base),
                    "complete replacement ACK retires the old geometry atomically");
            System.out.println("GEOMETRY_REFLECTION_MULTIPLE_REPLACEMENT PASS incomplete_ACK=false fresh_known=" + fresh.knownCellCount());
        } finally {
            scene.beforeSourceBuildCompletionForTests = null; release.countDown();
            scene.worker.submit(() -> {}).get(3, TimeUnit.SECONDS); scene.suspend();
        }
    }

    private static void chestAwareOverlapRebaseInvariants(GeometryReflectionScene scene) throws Exception {
        Object world = new Object();
        long chestKey = SectionPos.asLong(0, 0, 0);
        long distantKey = SectionPos.asLong(2, 0, 2);

        // An enabled but empty chest census is complete data, not an overlap blocker.
        classifyChestField(scene, world, chestKey, new float[0][]);
        var emptyBase = present(scene);
        check(emptyBase.knownCellCount() == GeometryReflectionRangeConfig.COVERAGE_CELLS,
                "enabled empty chest census certifies the whole source field");
        scene.camera(world, 16, 0, 0);
        clock.addAndGet(GeometryReflectionScene.MIN_TRANSITION_PUBLISH_INTERVAL_NANOS);
        await(() -> scene.uploadable() != null && scene.uploadable().generation() == scene.generation()
                        && scene.uploadable().targetOriginX() == emptyBase.targetOriginX() + 1,
                "empty-chest one-section transition publishes a current-source reanchor");
        var emptyRebase = scene.uploadable();
        check(!emptyRebase.overlapRebase() && emptyRebase.rebaseOverlapCells() == 0
                        && emptyRebase.knownCellCount() == 224 && emptyRebase.rebaseMaskedOverlapCells() == 0,
                "empty-chest source census rebuilds the exact 224-cell overlap without a metadata rebase");
        check(scene.acknowledgePresentation(emptyRebase), "empty-chest current source packet ACKs");

        // Closed chest triangles are renderer-captured inside their source section. Carry
        // the source cell only while its task, census, atlas and epoch remain current; the
        // camera is deliberately in that same section to catch a halo that would make
        // geometry tracing fail closed at its starting cell.
        float[][] closedChest = {boundedChestTriangle()};
        classifyChestField(scene, world, chestKey, closedChest);
        var chestBase = present(scene);
        check(chestBase.outputTriangles() == 1 && known(chestBase, chestKey),
                "bounded closed chest is present in the acknowledged packet");
        scene.camera(world, 16, 0, 0);
        clock.addAndGet(GeometryReflectionScene.MIN_TRANSITION_PUBLISH_INTERVAL_NANOS);
        await(() -> scene.uploadable() != null && scene.uploadable().generation() == scene.generation()
                        && scene.uploadable().targetOriginX() == chestBase.targetOriginX() + 1,
                "closed-chest transition publishes a current-source reanchor");
        var chestRebase = scene.uploadable();
        check(!chestRebase.overlapRebase() && chestRebase.rebaseOverlapCells() == 0
                        && chestRebase.knownCellCount() == 224 && chestRebase.outputTriangles() == 1,
                "current closed chest source survives a real-source reanchor with no metadata remap");
        check(known(chestRebase, chestKey) && known(chestRebase, SectionPos.asLong(1, 0, 0))
                        && known(chestRebase, distantKey),
                "chest camera cell, adjacent terrain and distant overlap remain known");
        check(scene.retainedPackedBytes() == chestBase.packedByteLength() + chestRebase.packedByteLength(),
                "retained-packet accounting includes base and derivative snapshots once each");
        check(scene.acknowledgePresentation(chestRebase), "current closed-chest reanchor ACKs");

        // At the backing edge a full source reanchor replaces overlap remapping. A
        // lid/owner change keeps the last complete ACK display-only until a current packet replaces it.
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicBoolean firstBuild = new AtomicBoolean(true);
        scene.beforeSourceBuildCompletionForTests = () -> {
            if (!firstBuild.getAndSet(false)) return;
            entered.countDown();
            try { release.await(2, TimeUnit.SECONDS); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        };
        try {
            scene.camera(world, 32, 0, 0);
            check(entered.await(2, TimeUnit.SECONDS), "backing-edge source reanchor enters background worker");
            scene.invalidateChest(world, chestKey);
            scene.chestSection(world, chestKey, null);
        } finally { release.countDown(); }
        var chestStale = new GeometryReflectionScene.PresentationValidity();
        scene.presentationValidity(chestRebase.generation(), chestStale);
        check(!scene.acknowledgePresentation(chestRebase) && chestStale.valid()
                        && !chestStale.sourceAuthorityCurrent() && chestStale.staleVisualAllowed(),
                "late closed-pose ACK is rejected while the exact old packet remains display-only");
        clock.addAndGet(FORMER_STALE_TTL_NANOS);
        check(scene.presentationValid(chestRebase.generation()), "unclassified chest source retains the last ACK beyond the former timeout");
        // The null chest source is still UNKNOWN. Supply a fresh empty chest recipe and
        // terrain task so the current packet can replace the held ACK.
        scene.chestSection(world, chestKey, new float[0][]);
        var terrainRefresh = scene.begin(world, chestKey);
        scene.publish(new GeometryReflectionScene.Candidate(terrainRefresh, new float[0][], true,
                scene.reserve(0)));
        try {
            await(() -> scene.uploadable() != null && scene.uploadable().generation() == scene.generation()
                            && !scene.uploadable().overlapRebase()
                            && scene.uploadable().targetOriginX() == chestRebase.targetOriginX() + 1,
                    "changed chest rebuild publishes a current packet while stale ACK remains held");
        } catch (AssertionError failure) {
            var ready = scene.ready();
            throw new AssertionError("changed chest replacement blocked while stale ACK is held status=" + scene.status()
                    + " gen=" + scene.generation() + " transition=" + scene.transitionTelemetry()
                    + " ready=" + (ready == null ? "null" : "generation=" + ready.generation()
                            + ",origin=" + ready.targetOriginX() + ",known=" + ready.knownCellCount()
                            + ",chestKnown=" + known(ready, chestKey))
                    + " upload=" + (scene.uploadable() == null ? "null" : scene.uploadable().generation()), failure);
        }
        scene.beforeSourceBuildCompletionForTests = null;
        var changedChest = scene.uploadable();
        check(!changedChest.overlapRebase() && changedChest.outputTriangles() == 0
                        && known(changedChest, chestKey),
                "fresh full packet uses the current empty chest/terrain receipts without reintroducing old triangles"
                        + " overlap=" + changedChest.overlapRebase()
                        + " triangles=" + changedChest.outputTriangles()
                        + " chestKnown=" + known(changedChest, chestKey)
                        + " distantKnown=" + known(changedChest, distantKey)
                        + " status=" + scene.status() + " transition=" + scene.transitionTelemetry());
        check(scene.acknowledgePresentation(changedChest), "fresh chest packet ACK retires the stale display");
        scene.suspend();
    }

    private static void classifyChestField(GeometryReflectionScene scene, Object world,
            long chestKey, float[][] chestTriangles) throws Exception {
        scene.suspend();
        scene.camera(world, 0, 0, 0);
        scene.enableChestSources();
        int ox = -GeometryReflectionRangeConfig.HALF_XZ_SECTIONS;
        int oy = -GeometryReflectionRangeConfig.HALF_Y_SECTIONS;
        for (int z = 0; z < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; z++)
            for (int y = 0; y < GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS; y++)
                for (int x = 0; x < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; x++) {
                    long key = SectionPos.asLong(ox + x, oy + y, ox + z);
                    scene.chestSection(world, key, key == chestKey ? chestTriangles : new float[0][]);
                }
        for (int z = 0; z < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; z++)
            for (int y = 0; y < GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS; y++)
                for (int x = 0; x < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; x++)
                    scene.knownEmpty(world, SectionPos.asLong(ox + x, oy + y, ox + z));
        var packet = present(scene);
        check(packet.knownCellCount() == GeometryReflectionRangeConfig.COVERAGE_CELLS,
                "complete chest fixture classifies every terrain and chest source cell");
    }

    private static float[] boundedChestTriangle() {
        float[] triangle = new float[36];
        triangle[0] = 1f; triangle[1] = 1f; triangle[2] = 1f; triangle[3] = 1f;
        triangle[12] = 2f; triangle[13] = 1f; triangle[14] = 1f; triangle[15] = 1f;
        triangle[24] = 1f; triangle[25] = 2f; triangle[26] = 1f; triangle[27] = 1f;
        return triangle;
    }
    private static void singleAxisOverlapRebaseCoverage(GeometryReflectionScene scene) throws Exception {
        scene.suspend();
        Object world = new Object();
        scene.camera(world, 0, 0, 0);
        for (int z = 0; z < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; z++)
            for (int y = 0; y < GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS; y++)
                for (int x = 0; x < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; x++) {
                    long key = SectionPos.asLong(-GeometryReflectionRangeConfig.HALF_XZ_SECTIONS + x,
                            -GeometryReflectionRangeConfig.HALF_Y_SECTIONS + y,
                            -GeometryReflectionRangeConfig.HALF_XZ_SECTIONS + z);
                    var stamp = scene.begin(world, key);
                    scene.publish(new GeometryReflectionScene.Candidate(stamp, new float[0][], true,
                            scene.reserve(0)));
                }
        var base = present(scene);
        check(base.knownCellCount() == GeometryReflectionRangeConfig.COVERAGE_CELLS,
                "one-axis coverage fixture starts fully classified");
        check(scene.retainedPackedBytes() == base.packedByteLength(),
                "one immutable ACK packet is counted once while ready and presented share it");
        scene.camera(world, 16, 0, 0);
        clock.addAndGet(GeometryReflectionScene.MIN_TRANSITION_PUBLISH_INTERVAL_NANOS);
        await(() -> scene.uploadable() != null && scene.uploadable().generation() == scene.generation()
                        && scene.uploadable().targetOriginX() == base.targetOriginX() + 1,
                "one-axis FULL source reanchor becomes uploadable");
        var rebased = scene.uploadable();
        int expectedKnownOverlap = (GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS - 1)
                * GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS * GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS;
        check(!rebased.overlapRebase() && rebased.targetOriginX() == base.targetOriginX() + 1
                        && rebased.knownCellCount() == expectedKnownOverlap
                        && rebased.rebaseOverlapCells() == 0 && known(rebased, SectionPos.asLong(-3, -2, -4)),
                "FULL one-section X crossing rebuilds exact current-source overlap and leaves the entering column UNKNOWN"
                        + " overlapRebase=" + rebased.overlapRebase()
                        + " overlap=" + rebased.rebaseOverlapCells()
                        + " known=" + rebased.knownCellCount()
                        + " baseX=" + base.targetOriginX() + " freshX=" + rebased.targetOriginX()
                        + " coverage=" + GeometryReflectionRangeConfig.COVERAGE_CELLS
                        + " masked=" + rebased.rebaseMaskedOverlapCells()
                        + " status=" + scene.status() + " transition=" + scene.transitionTelemetry());
        check(scene.retainedPackedBytes() == base.packedByteLength() + rebased.packedByteLength(),
                "a pending rebase retains exactly the ACK base plus one derivative packet");
        check(scene.acknowledgePresentation(rebased), "bounded one-axis coverage rebase can be ACKed");
        scene.suspend();
    }
    /** Proves an unchanged known-AIR source leaving the field cannot contaminate its overlap. */
    private static void knownAirOutgoingHaloPrecisionInvariant(GeometryReflectionScene scene) throws Exception {
        scene.suspend();
        Object world = new Object();
        // Origins match the fresh receipt: (-3,2,-9) -> (-3,0,-8), overlap=112.
        scene.camera(world, 16.0, 64.0, -80.0);
        int knownCount = 0;
        for (int x = -3; x < 5; x++) {
            scene.knownEmpty(world, SectionPos.asLong(x, 2, -6)); // 8 retained cells, outside the halo.
            scene.knownEmpty(world, SectionPos.asLong(x, 3, -7)); // 8 overlap cells adjacent to exiting AIR.
            knownCount += 2;
        }
        for (int z : new int[] {-7, -4}) for (int x = -3; x < 5; x++) {
            scene.knownEmpty(world, SectionPos.asLong(x, 4, z)); // 16 unchanged known-AIR cells leaving the Y field.
            knownCount++;
        }
        check(knownCount == 32, "collapse repro begins with the observed 32 known cells");
        var base = present(scene);
        check(base.knownCellCount() == 32 && base.outputTriangles() == 0,
                "collapse repro uses a same-world, immutable empty-geometry packet with 32 known cells");

        check(base.packetView().needsStorageRefresh(-3, 0, -8),
                "large vertical camera scroll selects a fresh backing before leaving the old storage frame");
        scene.camera(world, 16.0, 32.0, -64.0);
        clock.addAndGet(GeometryReflectionScene.MIN_TRANSITION_PUBLISH_INTERVAL_NANOS);
        await(() -> scene.uploadable() != null
                        && scene.uploadable().targetOriginX() == -3
                        && scene.uploadable().targetOriginY() == 0
                        && scene.uploadable().targetOriginZ() == -8,
                "low-coverage current-origin derivative becomes uploadable");
        var derivative = scene.uploadable();
        System.out.println("GEOMETRY_REFLECTION_LOW_COVERAGE_FIX_VALUES overlap="
                + derivative.rebaseOverlapCells() + " mapped="
                + (derivative.knownCellCount() + derivative.rebaseMaskedOverlapCells())
                + " masked=" + derivative.rebaseMaskedOverlapCells()
                + " known=" + derivative.knownCellCount()
                + " triangles=" + derivative.outputTriangles());
        check(!derivative.overlapRebase() && derivative.rebaseOverlapCells() == 0
                        && derivative.knownCellCount() == 16 && derivative.outputTriangles() == 0
                        && java.util.stream.IntStream.range(-3, 5).allMatch(x -> known(derivative,
                                SectionPos.asLong(x, 2, -6)) && known(derivative, SectionPos.asLong(x, 3, -7))),
                "storage guard publishes a fresh source packet with all 16 current known-AIR overlap cells");
        check(scene.acknowledgePresentation(derivative), "low-coverage derivative is ACK-eligible under current policy");
        System.out.println("GEOMETRY_REFLECTION_LOW_COVERAGE_FIX base=32 overlap=112 mapped=16 masked=0 published=16 triangles=0 reason=known-air-outgoing");
        scene.suspend();
    }

    private static void nonAirOutgoingHaloWaitsForSourceRebuild(GeometryReflectionScene scene) throws Exception {
        scene.suspend();
        Object world = new Object();
        scene.camera(world, 0, 0, 0);
        for (int z = 0; z < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; z++)
            for (int y = 0; y < GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS; y++)
                for (int x = 0; x < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; x++)
                    scene.knownEmpty(world, SectionPos.asLong(-4 + x, -2 + y, -4 + z));
        long outgoingGeometry = SectionPos.asLong(-4, 0, 0);
        var stamp = scene.begin(world, outgoingGeometry);
        scene.publish(boundaryCrossingCandidate(stamp, scene.reserve(1)));
        var base = present(scene);
        check(base.knownCellCount() == GeometryReflectionRangeConfig.COVERAGE_CELLS
                        && base.outputTriangles() == 1,
                "boundary-crossing outgoing source fixture starts fully classified with one triangle");

        CountDownLatch built = new CountDownLatch(1), release = new CountDownLatch(1);
        scene.beforeSourceBuildCompletionForTests = () -> { built.countDown(); latch(release); };
        try {
            scene.camera(world, 16.0, 0.0, 0.0);
            clock.addAndGet(GeometryReflectionScene.MIN_TRANSITION_PUBLISH_INTERVAL_NANOS);
            check(built.await(3, TimeUnit.SECONDS), "lossy outgoing halo schedules a full source rebuild");
            var heldPacket = scene.uploadable();
            check((heldPacket == null || heldPacket.geometryIdentity() == base.geometryIdentity())
                            && scene.presentationValid(base.generation())
                            && scene.sourceCellProofCurrent(SectionPos.asLong(-3, 0, 0),
                                    base.cellSourceTasks()[GeometryReflectionScene.snapshotCellForWorld(base, SectionPos.asLong(-3, 0, 0))],
                                    base.cellSourceEpochs()[GeometryReflectionScene.snapshotCellForWorld(base, SectionPos.asLong(-3, 0, 0))]),
                    "no derivative replaces the current neighbor or immutable old GPU packet before source completion");
            release.countDown();
            await(() -> scene.uploadable() != null && scene.uploadable().generation() == scene.generation()
                            && scene.uploadable().targetOriginX() == base.targetOriginX() + 1,
                    "source rebuild restores publication progress");
            var rebuilt = scene.uploadable();
            check(!rebuilt.overlapRebase() && rebuilt.knownCellCount() == 224 && rebuilt.outputTriangles() == 0
                            && known(rebuilt, SectionPos.asLong(-3, 0, 0)),
                    "fresh source backing preserves every overlap cell without an intermediate UNKNOWN halo");
            check(scene.acknowledgePresentation(rebuilt), "fresh outgoing-source rebuild ACKs safely");
        } finally {
            release.countDown(); scene.beforeSourceBuildCompletionForTests = null;
            scene.worker.submit(() -> {}).get(3, TimeUnit.SECONDS); scene.suspend();
        }
        System.out.println("GEOMETRY_REFLECTION_CAMERA_HALO_REBUILD PASS masked_overlap_ACK=false source_known=224");
    }

    private static GeometryReflectionScene.Candidate boundaryCrossingCandidate(
            GeometryReflectionScene.Stamp stamp, GeometryReflectionScene.Lease lease) {
        // The source cell spans local X=[0,16); this triangle spans X=[15,17),
        // so it really crosses into the +X neighbor and should mask that neighbor only.
        float[] triangle = new float[36];
        triangle[0] = 15f; triangle[1] = 1f; triangle[2] = 1f;
        triangle[4] = 17f; triangle[5] = 1f; triangle[6] = 1f;
        triangle[8] = 15f; triangle[9] = 2f; triangle[10] = 1f;
        return new GeometryReflectionScene.Candidate(stamp, new float[][] {triangle}, true, lease);
    }

    private static GeometryReflectionScene.Candidate negativeBoundaryCrossingCandidate(
            GeometryReflectionScene.Stamp stamp, GeometryReflectionScene.Lease lease) {
        // This source crosses its -X face into the previous section, which remains inside
        // the next packet after a one-section camera move.
        float[] triangle = new float[36];
        triangle[0] = -1f; triangle[1] = 1f; triangle[2] = 1f;
        triangle[4] = 1f; triangle[5] = 1f; triangle[6] = 1f;
        triangle[8] = -1f; triangle[9] = 2f; triangle[10] = 1f;
        return new GeometryReflectionScene.Candidate(stamp, new float[][] {triangle}, true, lease);
    }

    private static boolean known(GeometryReflectionScene.Snapshot snapshot,long key) {
        int x=SectionPos.x(key)-snapshot.targetOriginX(),y=SectionPos.y(key)-snapshot.targetOriginY(),z=SectionPos.z(key)-snapshot.targetOriginZ();
        return x>=0&&x<GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS
                &&y>=0&&y<GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS
                &&z>=0&&z<GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS
                &&snapshot.targetKnownAt(GeometryReflectionRangeConfig.cellIndex(x,y,z));
    }
    private static void classifyFieldAir(GeometryReflectionScene scene, Object world, int ox, int oy, int oz) {
        for (int z = 0; z < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; z++)
            for (int y = 0; y < GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS; y++)
                for (int x = 0; x < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; x++)
                    scene.knownEmpty(world, SectionPos.asLong(ox + x, oy + y, oz + z));
    }
    /** A real completed source build lacking the edited source must not consume the visual hold. */
    private static void incompleteReplacementAckReplay(boolean move) throws Exception {
        GeometryReflectionScene scene = GeometryReflectionScene.global();
        scene.nanoTime = clock::get;
        scene.suspend(); Object world = new Object(); scene.camera(world, 0, 0, 0);
        classifyFieldAir(scene, world, -4, -2, -4);
        long changed = SectionPos.asLong(0, 0, 0);
        var solid = scene.begin(world, changed);
        scene.publish(candidate(solid, scene.reserve(1)));
        var base = present(scene);
        CountDownLatch captured = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicBoolean first = new AtomicBoolean(true);
        scene.beforeSourceBuildCompletionForTests = () -> {
            if (first.compareAndSet(true, false)) { captured.countDown(); latch(release); }
        };
        try {
            scene.invalidate(world, changed);
            check(captured.await(3, TimeUnit.SECONDS), "incomplete source packet reaches completion gate");
            if (move) scene.camera(world, 16, 0, 0);
            clock.addAndGet(200_000_000L); release.countDown();
            await(() -> scene.ready() != null && !known(scene.ready(), changed),
                    "coalesced current-frame capture completes the staged UNKNOWN replacement");
            var incomplete = scene.ready();
            check(incomplete != null && !known(incomplete, changed), "fixture has a completed UNKNOWN replacement");
            check(scene.uploadable() == null && !scene.acknowledgePresentation(incomplete),
                    "incomplete replacement is rejected before throttle and cannot reset hold");
            var state = new GeometryReflectionScene.PresentationValidity();
            scene.presentationValidity(base.generation(), state);
            long floor = state.hardFloor();
            check(state.valid() && state.staleAgeNanos() == 200_000_000L && !state.sourceAuthorityCurrent(),
                    "rejected source ACK preserves the old geometry and first stale age");
            scene.invalidate(world, changed); clock.addAndGet(200_000_000L);
            scene.presentationValidity(base.generation(), state);
            check(state.staleAgeNanos() == 400_000_000L, "repeat mutation and bind do not restart age");
            var lateOutput = beginAuthorizedEmpty(scene, world, changed);
            clock.addAndGet(FORMER_STALE_TTL_NANOS - 400_000_000L);
            scene.presentationValidity(base.generation(), state);
            check(state.valid() && state.staleVisualAllowed() && state.staleAgeNanos() == FORMER_STALE_TTL_NANOS
                            && state.hardFloor() == floor,
                    "elapsed time preserves display-only presentation and source hard floor");
            check(scene.ordinaryTaskOutputCurrent(lateOutput, lateOutput.sectionOwner()),
                    "stale retention preserves the exact pending task's source epoch and hard floor");
            scene.publish(new GeometryReflectionScene.Candidate(lateOutput, new float[0][], true, null),
                    lateOutput.sectionOwner(), scene.ordinaryTaskOutputCurrent(lateOutput, lateOutput.sectionOwner()));
            var fresh = awaitUpload(scene);
            check(known(fresh, changed) && scene.acknowledgePresentation(fresh), "fresh replacement atomically retires the stale packet");
            scene.presentationValidity(fresh.generation(), state);
            check(state.sourceAuthorityCurrent() && state.staleAgeNanos() == -1L && state.hardFloor() == floor,
                    "fresh ACK alone clears stale age without a hard-fence reset");
            System.out.println("GEOMETRY_REFLECTION_INCOMPLETE_ACK PASS move=" + move + " prior_ttl_ms=5000 ack_lifetime=true");
        } finally {
            scene.beforeSourceBuildCompletionForTests = null; release.countDown();
            scene.worker.submit(() -> {}).get(3, TimeUnit.SECONDS); scene.suspend();
        }
    }
    /** The real source completion and post-copy ACK both accept a proof-current saved frame past the early guard. */
    private static void savedFrameMovementReplay(boolean vertical) throws Exception {
        GeometryReflectionScene scene = GeometryReflectionScene.global();
        scene.nanoTime = clock::get;
        scene.suspend(); Object world = new Object(); scene.camera(world, 0, 0, 0);
        classifyFieldAir(scene, world, -4, -2, -4);
        long changed = SectionPos.asLong(0, 0, 0);
        var base = present(scene);
        CountDownLatch incompleteBuilt = new CountDownLatch(1), releaseIncomplete = new CountDownLatch(1);
        CountDownLatch freshBuilt = new CountDownLatch(1), releaseFresh = new CountDownLatch(1);
        CountDownLatch nextBuilt = new CountDownLatch(1), releaseNext = new CountDownLatch(1);
        var builds = new java.util.concurrent.atomic.AtomicInteger();
        scene.beforeSourceBuildCompletionForTests = () -> {
            int n = builds.incrementAndGet();
            if (n == 1) { incompleteBuilt.countDown(); latch(releaseIncomplete); }
            else if (n == 2) { freshBuilt.countDown(); latch(releaseFresh); }
            else { nextBuilt.countDown(); latch(releaseNext); }
        };
        try {
            scene.invalidate(world, changed);
            check(incompleteBuilt.await(3, TimeUnit.SECONDS), "incomplete capture is held before fresh source arrives");
            publishAuthorizedEmpty(scene, world, changed); releaseIncomplete.countDown();
            check(freshBuilt.await(3, TimeUnit.SECONDS), "complete replacement is built in saved frame");
            scene.camera(world, vertical ? 0 : 32, vertical ? 18 : 0, 0);
            clock.addAndGet(600_000_000L); releaseFresh.countDown();
            check(nextBuilt.await(3, TimeUnit.SECONDS), "new anchor capture starts without discarding completed saved frame");
            var saved = scene.uploadable();
            check(saved != null && saved.targetOriginX() == base.targetOriginX()
                            && saved.targetOriginY() == base.targetOriginY()
                            && saved.knownCellCount() == GeometryReflectionRangeConfig.COVERAGE_CELLS
                            && saved.generation() < scene.generation(),
                    "complete saved frame remains uploadable during guard-crossing movement");
            int targetX = vertical ? -4 : -2, targetY = vertical ? -1 : -2;
            check(saved.packetView().needsStorageRefresh(targetX, targetY, -4), "movement crosses the old early reanchor guard");
            // Move again inside actual storage after selection, simulating movement during the CPU copy.
            scene.camera(world, vertical ? 16 : 48, vertical ? 24 : 0, 0);
            check(scene.acknowledgePresentation(saved), "saved-frame packet survives movement between selection and ACK");
            var state = new GeometryReflectionScene.PresentationValidity();
            scene.presentationValidity(saved.generation(), state);
            check(state.valid() && state.sourceAuthorityCurrent() && state.staleAgeNanos() == -1L,
                    "complete source ACK ends hold using current epochs, independent of target-origin equality");
            long outgoing = SectionPos.asLong(vertical ? 0 : -4, vertical ? -2 : 0, 0);
            scene.invalidate(world, outgoing);
            check(!scene.acknowledgePresentation(saved), "mutation outside preparation field still revokes saved-frame source proof");
            System.out.println("GEOMETRY_REFLECTION_SAVED_FRAME PASS axis=" + (vertical ? "Y" : "X")
                    + " known=" + saved.knownCellCount() + " age_ms=600 old_origin_ACK=true outside_epoch_rejected=true");
        } finally {
            scene.beforeSourceBuildCompletionForTests = null;
            releaseIncomplete.countDown(); releaseFresh.countDown(); releaseNext.countDown();
            scene.worker.submit(() -> {}).get(3, TimeUnit.SECONDS); scene.suspend();
        }
    }
    /** A source seen only by a pending/ready frame must be revoked when its column leaves preparation. */
    private static void retainedFrameColumnUnloadReplay(boolean readyOnly) throws Exception {
        GeometryReflectionScene scene = GeometryReflectionScene.global();
        scene.nanoTime = clock::get;
        scene.suspend(); Object world = new Object(); scene.camera(world, 0, 0, 0);
        scene.knownEmpty(world, SectionPos.asLong(0, 0, 0));
        scene.knownEmpty(world, SectionPos.asLong(2, 0, 0));
        var base = present(scene);
        long outgoing = SectionPos.asLong(-3, 0, 0);
        check(!known(base, outgoing), "unload fixture source has never been certified by the ACK");
        CountDownLatch captured = new CountDownLatch(1), release = new CountDownLatch(1);
        CountDownLatch nextCaptured = new CountDownLatch(1), releaseNext = new CountDownLatch(1);
        var ordinal = new java.util.concurrent.atomic.AtomicInteger();
        scene.beforeSourceBuildCompletionForTests = () -> {
            if (ordinal.incrementAndGet() == 1) { captured.countDown(); latch(release); }
            else { nextCaptured.countDown(); latch(releaseNext); }
        };
        try {
            scene.knownEmpty(world, outgoing);
            check(captured.await(3, TimeUnit.SECONDS), "outgoing non-ACK source is captured by the pending frame");
            scene.camera(world, 32, 0, 0); // preparation now starts at section -2, outside column -3
            clock.addAndGet(200_000_000L);
            GeometryReflectionScene.Snapshot saved = null;
            if (readyOnly) {
                release.countDown();
                check(nextCaptured.await(3, TimeUnit.SECONDS), "ready frame is pinned while the new anchor capture waits");
                saved = scene.uploadable();
                check(saved != null && known(saved, outgoing), "ready-only source is present in the still-usable saved frame");
            }
            var before = new GeometryReflectionScene.PresentationValidity();
            scene.presentationValidity(base.generation(), before);
            long generationBefore = scene.generation();
            scene.unloadColumn(world, -3, 0);
            check(scene.generation() > generationBefore, "retained-only column unload advances source scheduling");
            if (readyOnly) check(!scene.acknowledgePresentation(saved), "ready-only unloaded source cannot pass the post-copy ACK");
            else {
                release.countDown();
                check(nextCaptured.await(3, TimeUnit.SECONDS), "pending unload rejection starts one coalesced anchor capture");
            }
            var result = scene.ready();
            check(result == null || !known(result, outgoing), "unloaded pending/ready-only source cannot remain authoritative");
            var after = new GeometryReflectionScene.PresentationValidity();
            scene.presentationValidity(base.generation(), after);
            check(after.valid() && after.sourceAuthorityCurrent() && after.hardFloor() == before.hardFloor(),
                    "retiring a source absent from the ACK does not revoke its unrelated proven coverage");
            long boundedGeneration = scene.generation();
            scene.unloadColumn(world, 5000, 5000);
            check(scene.generation() == boundedGeneration, "column outside all four frames does not enroll world-scale work");
            System.out.println("GEOMETRY_REFLECTION_RETAINED_COLUMN_UNLOAD PASS state="
                    + (readyOnly ? "ready_only" : "pending_only") + " outside_preparation=true old_ACK_valid=true");
        } finally {
            scene.beforeSourceBuildCompletionForTests = null; release.countDown(); releaseNext.countDown();
            scene.worker.submit(() -> {}).get(3, TimeUnit.SECONDS); scene.suspend();
        }
    }
    /** A known camera cell cannot certify a visible receiver or traversal cell which became UNKNOWN. */
    private static void savedFrameReceiverCoverageReplay() throws Exception {
        GeometryReflectionScene scene = GeometryReflectionScene.global();
        scene.nanoTime = clock::get;
        scene.suspend(); Object world = new Object(); scene.camera(world, 0, 0, 0);
        classifyFieldAir(scene, world, -4, -2, -4);
        var base = present(scene);
        scene.camera(world, 32, 0, 0);
        boolean[] coverage = base.packetView().targetKnownCopy();
        long cameraKey = SectionPos.asLong(2, 0, 0), receiverKey = SectionPos.asLong(3, 0, 0);
        int receiverCell = GeometryReflectionScene.snapshotCellForWorld(base, receiverKey);
        coverage[receiverCell] = false;
        var view = new GeometryReflectionPacketView(new Object(), base.storageOriginX(), base.storageOriginY(), base.storageOriginZ(),
                base.targetOriginX(), base.targetOriginY(), base.targetOriginZ(),
                GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS, GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS, coverage);
        var hole = new GeometryReflectionScene.Snapshot(base.generation(), world, base.atlas(), base.packedForScene(),
                base.queuedNanos(), base.knownAir(), base.sourceTriangles(), base.outputTriangles(), base.coarsenedQuads(),
                base.mergedQuads(), base.knownCellCount() - 1, "receiver-hole", base.sourceGeometrySha256(),
                base.farVoxelProxyStats(), base.cellSourceTasks(), base.cellSourceEpochs(), false, 0, 0, 0, 0, 0, view);
        check(known(hole, cameraKey) && !known(hole, receiverKey),
                "camera remains known while a receiver 16 blocks ahead begins its shader ray in UNKNOWN");
        check(scene.snapshotFrameUsable(base) && !scene.snapshotFrameUsable(hole),
                "saved-frame publication preserves all previously certified in-domain receiver/ray cells, not only camera");
        scene.worker.submit(() -> {}).get(3, TimeUnit.SECONDS); scene.suspend();
        System.out.println("GEOMETRY_REFLECTION_SAVED_RECEIVER_COVERAGE PASS camera_known=true receiver_hole_rejected=true");
    }
    private static void regionalCompletedSourceHandoff() throws Exception {
        var scene=GeometryReflectionScene.global();scene.nanoTime=clock::get;scene.suspend();Object world=new Object();scene.camera(world,0,0,0);
        long a=SectionPos.asLong(-1,0,0),b=SectionPos.asLong(1,0,0);
        var sa=scene.begin(world,a);scene.publish(candidate(sa,scene.reserve(1)));
        scene.publish(candidate(scene.begin(world,b),scene.reserve(1)));var base=present(scene);
        var gates=new java.util.concurrent.LinkedBlockingQueue<CountDownLatch>();
        scene.beforeSourceBuildCompletionForTests=()->{var release=new CountDownLatch(1);gates.add(release);latch(release);};
        CountDownLatch held=null;
        try {
            scene.invalidate(world,b);held=nextPartialBuildGate(gates);
            var stamp=scene.begin(world,b);scene.publish(candidate(stamp,scene.reserve(1)));
            held.countDown();held=nextPartialBuildGate(gates);
            // The current build contains B, then an actual newer B payload invalidates its proof.
            scene.invalidate(world,b);var newer=scene.begin(world,b);scene.publish(candidate(newer,scene.reserve(1)));
            clock.addAndGet(400_000_000L);held.countDown();held=nextPartialBuildGate(gates);
            var incomplete=scene.uploadable();
            var oldDisplay=scene.regionalProtection(base.generation());
            check(incomplete==null&&oldDisplay!=null&&oldDisplay.displayOnlyStale()&&oldDisplay.guardCount()==0
                            &&scene.acknowledgeRegionalProtection(oldDisplay,base.generation())
                            &&scene.presentationValid(base.generation()),
                    "one current source cannot replace the stale whole ACK while a second known source is unresolved");
            scene.beforeSourceBuildCompletionForTests=null;held.countDown();held=null;clock.addAndGet(200_000_000L);
            var full=awaitUpload(scene);
            check(known(full,a)&&known(full,b)&&scene.acknowledgePresentation(full),
                    "both exact replacement sources publish together before the old ACK is retired");
            for(int cell=0;cell<GeometryReflectionRangeConfig.COVERAGE_CELLS;cell++) if(base.targetKnownAt(cell)) {
                long key=SectionPos.asLong(base.targetOriginX()+cell%GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS,
                        base.targetOriginY()+(cell/GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS)%GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS,
                        base.targetOriginZ()+cell/(GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS*GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS));
                check(known(full,key),"fresh packet preserves every previously known cell without an unguarded hole");
            }
            var currentPlan=scene.regionalProtection(full.generation());
            check(currentPlan!=null&&scene.acknowledgeRegionalProtection(currentPlan,full.generation()),
                    "fresh complete source packet obtains its own current regional certificate");
            long d=SectionPos.asLong(0,0,0); // New compact source in an UNKNOWN backing cell is guarded, not classified AIR.
            scene.publish(candidate(scene.begin(world,d),scene.reserve(1)));
            var dGuard=scene.regionalProtection(full.generation());
            check(dGuard!=null&&!dGuard.displayOnlyStale()&&dGuard.guardCount()==1&&dGuard.covers(d)
                            &&scene.acknowledgeRegionalProtection(dGuard,full.generation()),
                    "a current unknown-cell source gets a real, bounded guard after the complete ACK");
            long e=SectionPos.asLong(0,0,1);
            scene.invalidate(world,e);
            check(!scene.acknowledgeRegionalProtection(dGuard,full.generation()),
                    "a late second UNKNOWN region invalidates the selected guard proof");
            var expanded=scene.regionalProtection(full.generation());
            check(expanded.guardCount()==2&&expanded.covers(d)&&expanded.covers(e)
                            &&scene.acknowledgeRegionalProtection(expanded,full.generation()),
                    "each UNKNOWN source receives its own finite blocker, never empty coverage");
            scene.camera(world,32,0,0);
            check(scene.regionalProtection(full.generation())==expanded,
                    "camera origin does not rewrite the stored guard transform");
            scene.invalidateSections(world,-5,0,0,-5,0,0);
            var rim=scene.regionalProtection(full.generation());
            check(rim!=expanded&&rim.guardCount()==3&&scene.acknowledgeRegionalProtection(rim,full.generation()),
                    "UNKNOWN backing rim outside the current preparation gets a guard");
            scene.unloadColumn(world,-5,0);var unloadedRim=scene.regionalProtection(full.generation());
            check(unloadedRim!=rim&&unloadedRim.guardCount()==8
                            &&scene.acknowledgeRegionalProtection(unloadedRim,full.generation()),
                    "rim column unload remains UNKNOWN");
            System.out.println("REGIONAL_SOURCE_HANDOFF PASS stale_whole_ACK_preserved=true incomplete_ACK=false all_old_known_current=true unknown_regions_guarded=true");
        }finally{scene.beforeSourceBuildCompletionForTests=null;if(held!=null)held.countDown();for(var l:gates)l.countDown();scene.suspend();scene.worker.submit(()->{}).get(3,TimeUnit.SECONDS);}
    }
    private static float regionalGuardEntry(float[] packed,float[] origin,float[] direction) {
        int count=(int)packed[4],triBase=(int)packed[5],node=0;
        float nearest=256f;
        for(int visits=0;visits<1200;visits++) {
            if(node>=count)return nearest;
            int n=(GeometryReflectionBvh.HEADER_VECTORS+node*3)*4;
            if(!Float.isFinite(regionalBoxEntry(packed,n,n+4,origin,direction,nearest+.002f))) {node=(int)packed[n+3];continue;}
            int first=(int)packed[n+7],leaves=(int)packed[n+8];
            if(first>=0)for(int leaf=0;leaf<leaves;leaf++) {
                int t=(triBase+(first+leaf)*9)*4;
                check(packed[t+35]==32f,"guard uses the flags32 uncertainty ABI");
                float hit=regionalBoxEntry(packed,t,t+4,origin,direction,nearest+.002f);
                if(Float.isFinite(hit)){nearest=Math.min(nearest,hit);if(nearest<=0)return 0;}
            }
            node++;
        }
        return 0; // Same conservative budget fallback as the shader.
    }
    private static float regionalBoxEntry(float[] packed,int lo,int hi,float[] o,float[] d,float limit) {
        float near=0,far=limit;
        for(int a=0;a<3;a++) {
            if(Math.abs(d[a])<1e-8f){if(o[a]<packed[lo+a]||o[a]>packed[hi+a])return Float.POSITIVE_INFINITY;}
            else {float x=(packed[lo+a]-o[a])/d[a],y=(packed[hi+a]-o[a])/d[a];near=Math.max(near,Math.min(x,y));far=Math.min(far,Math.max(x,y));}
        }
        return far>=near?near:Float.POSITIVE_INFINITY;
    }
    private static void regionalGuardGeometryReplay()throws Exception {
        var scene=GeometryReflectionScene.global();scene.nanoTime=clock::get;scene.suspend();Object world=new Object();scene.camera(world,0,0,0);
        long a=SectionPos.asLong(-2,0,0),b=SectionPos.asLong(1,0,0);
        scene.publish(candidate(scene.begin(world,a),scene.reserve(1)));scene.publish(candidate(scene.begin(world,b),scene.reserve(1)));var backing=present(scene);
        var guard=new GeometryReflectionRegionalProtection(backing,1,java.util.List.of(b),true);
        float[] packed=guard.packedCopy();
        float x=(1-backing.storageOriginX())*16f,y=-backing.storageOriginY()*16f,z=-backing.storageOriginZ()*16f;
        float entry=regionalGuardEntry(packed,new float[]{x+30,y,z},new float[]{-1,0,0});
        check(entry==6f,"guard catches B protrusion into C: boundary24, old triangle17 is hidden");
        check(4f<entry-.002f,"nearer C hit outside B guard remains admissible");
        check(!(13f<entry-.002f),"old B protruding triangle cannot remain a source hit");
        check(regionalGuardEntry(packed,new float[]{x+17,y,z},new float[]{1,0,0})==0,"origin in guard immediately UNKNOWN");
        check(regionalGuardEntry(packed,new float[]{x-40,y,z},new float[]{-1,0,0})==256f,"unrelated A ray retains its full finite interval");
        float[] copied=new float[packed.length];guard.copyTo(java.lang.foreign.MemorySegment.ofArray(copied));
        check(java.util.Arrays.equals(packed,copied),"actual immutable guard copy retains backing transform/flags");
        var all=new java.util.ArrayList<Long>();
        for(int gz=backing.storageOriginZ()-1;gz<=backing.storageOriginZ()+GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS;gz++)
            for(int gy=backing.storageOriginY()-1;gy<=backing.storageOriginY()+GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS;gy++)
                for(int gx=backing.storageOriginX()-1;gx<=backing.storageOriginX()+GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS;gx++)all.add(SectionPos.asLong(gx,gy,gz));
        var max=new GeometryReflectionRegionalProtection(backing,2,all,true);
        check(max.supported()&&max.guardCount()==GeometryReflectionRegionalProtection.MAX_GUARDS
                &&max.byteLength()<=GeometryReflectionRegionalProtection.MAX_FLOATS*4L&&max.packedCopy()[4]<1200,"entire bounded rim fits fixed upload/traversal budget");
        var shaderField=GeometryReflectionShader.class.getDeclaredField("QUERY_TEMPLATE");shaderField.setAccessible(true);String shader=(String)shaderField.get(null);
        int query=shader.indexOf("bool regionalUnknown ="),main=shader.indexOf("for (int visits = 0; visits < nodeCount && node < nodeCount;");
        check(GeometryReflectionRegionalProtection.BUFFER_SLOT==10&&shader.contains("binding = 10")&&query>0&&query<main
                &&shader.contains("if(nearest<=0.0)return vec4(0.0)")&&shader.contains("distance >= nearest"),"source guard ABI/traversal order/UNKNOWN tie refusal");
        scene.suspend();scene.worker.submit(()->{}).get(3,TimeUnit.SECONDS);
        System.out.println("REGIONAL_GUARD_GEOMETRY PASS protrusion_blocked=true C_nearer_hit=true A_unaffected=true inside_UNKNOWN=true copy=true slot10_flag32=true max_guards="+max.guardCount()+" max_nodes="+(int)max.packedCopy()[4]);
    }
    private static void exactAdditiveGuardReplay() throws Exception {
        var scene = GeometryReflectionScene.global();
        scene.nanoTime = clock::get;
        scene.suspend();
        Object world = new Object();
        long anchor = SectionPos.asLong(-1, 0, 0);
        long addition = SectionPos.asLong(0, 0, 0);
        try {
            scene.camera(world, 0, 0, 0);
            scene.enableChestSources();
            scene.chestSection(world, anchor, new float[0][]);
            scene.chestSection(world, addition, new float[0][]);
            scene.publish(candidate(scene.begin(world, anchor), scene.reserve(1)));
            var backing = present(scene);
            check(known(backing, anchor) && !known(backing, addition),
                    "additive guard starts with an absent cell in the packed scene");
            float[] triangle = new float[36];
            triangle[0] = 7f; triangle[1] = 8f; triangle[2] = 12f;
            triangle[4] = 9f; triangle[5] = 8f; triangle[6] = 12f;
            triangle[8] = 7f; triangle[9] = 9f; triangle[10] = 12f;
            scene.publish(new GeometryReflectionScene.Candidate(scene.begin(world, addition),
                    new float[][] {triangle}, true, scene.reserve(1)));
            var precise = scene.regionalProtection(backing.generation());
            check(precise != null && precise.guardCount() == 1 && precise.exactGuards().containsKey(addition)
                            && scene.acknowledgeRegionalProtection(precise, backing.generation()),
                    "complete current candidate and chest census qualify the additive envelope");
            float x = -backing.storageOriginX() * 16f;
            float y = -backing.storageOriginY() * 16f;
            float z = -backing.storageOriginZ() * 16f;
            float[] forward = {0f, 0f, 1f}, unrelated = {x + 1f, y + 8.5f, z};
            check(regionalGuardEntry(precise.packedCopy(), unrelated, forward) == 256f,
                    "a ray outside the new source bounds avoids its guard");
            float entry = regionalGuardEntry(precise.packedCopy(), new float[] {x + 7.5f, y + 8.5f, z}, forward);
            check(entry > 11.99f && entry <= 12f, "a ray through the source is still blocked at its envelope");

            scene.invalidateBlockMutation(world, addition);
            check(!scene.acknowledgeRegionalProtection(precise, backing.generation()),
                    "a same-key mutation invalidates the exact guard before it can be bound again");
            var widened = scene.regionalProtection(backing.generation());
            check(widened != null && widened != precise && widened.revision() > precise.revision()
                            && widened.guardCount() == 1 && widened.covers(addition)
                            && widened.exactGuards().isEmpty(),
                    "uncertified replacement keeps this same key with conservative bounds");
            check(regionalGuardEntry(widened.packedCopy(), unrelated, forward) == 0f,
                    "a still-unknown replacement cannot be speculatively missed");
        } finally {
            scene.suspend();
            scene.worker.submit(() -> {}).get(3, TimeUnit.SECONDS);
        }
    }
    private static void regionalUnboundedRefusalReplay()throws Exception {
        var scene=GeometryReflectionScene.global();scene.nanoTime=clock::get;scene.suspend();Object world=new Object();scene.camera(world,0,0,0);
        long a=SectionPos.asLong(-2,0,0),b=SectionPos.asLong(1,0,0);
        scene.publish(candidate(scene.begin(world,a),scene.reserve(1)));scene.publish(candidate(scene.begin(world,b),scene.reserve(1)));var base=present(scene);
        var gates=new java.util.concurrent.LinkedBlockingQueue<CountDownLatch>();
        scene.beforeSourceBuildCompletionForTests=()->{var release=new CountDownLatch(1);gates.add(release);latch(release);};CountDownLatch held=null;
        try {
            scene.invalidate(world,b);held=nextPartialBuildGate(gates);
            var obsolete=scene.begin(world,b);var wide=scene.begin(world,b);float[] triangle=new float[36];triangle[0]=26;triangle[4]=27;triangle[8]=26;triangle[9]=1;
            scene.publish(new GeometryReflectionScene.Candidate(wide,new float[][]{triangle},true,scene.reserve(1)));
            var oldDisplay=scene.regionalProtection(base.generation());
            check(oldDisplay.supported()&&oldDisplay.displayOnlyStale()&&oldDisplay.guardCount()==0,
                    "known source edit retains only the old ACK while the noncompact replacement builds");
            scene.publish(candidate(obsolete,scene.reserve(1)));
            var currentDisplay=scene.regionalProtection(base.generation());
            check(currentDisplay.supported()&&currentDisplay.displayOnlyStale()&&currentDisplay.guardCount()==0,
                    "rejected older candidate cannot reset the stale display plan or deadline");
            scene.publish(candidate(scene.begin(world,b),scene.reserve(1)));
            check(scene.regionalProtection(base.generation())==currentDisplay,
                    "a new bounded candidate still needs a fresh ACK to replace the retained packet");
            scene.beforeSourceBuildCompletionForTests=null;held.countDown();held=null;clock.addAndGet(200_000_000L);
            GeometryReflectionScene.Snapshot fresh=null;
            for(int i=0;i<12;i++){var next=awaitUpload(scene);if(scene.acknowledgePresentation(next)&&known(next,b)){fresh=next;break;}clock.addAndGet(200_000_000L);}
            check(fresh!=null&&scene.regionalProtection(fresh.generation()).supported(),"fresh current compact backing retires old wider refusal");
            System.out.println("REGIONAL_UNBOUNDED PASS refusal=true rejected_candidate_cannot_reset=true bounded_waits_fresh_ACK=true recovery=true");
        }finally{scene.beforeSourceBuildCompletionForTests=null;if(held!=null)held.countDown();for(var l:gates)l.countDown();scene.suspend();scene.worker.submit(()->{}).get(3,TimeUnit.SECONDS);}
    }
    private static void regionalOutsideRimUnboundedRefusalReplay()throws Exception {
        var scene=GeometryReflectionScene.global();scene.nanoTime=clock::get;scene.suspend();
        Object world=new Object();scene.camera(world,0,0,0);
        long receiver=SectionPos.asLong(2,0,0),entering=SectionPos.asLong(5,0,0);
        scene.publish(candidate(scene.begin(world,receiver),scene.reserve(1)));
        var base=present(scene);var initial=scene.regionalProtection(base.generation());
        check(initial!=null&&initial.supported()&&scene.acknowledgeRegionalProtection(initial,base.generation()),
                "old backing starts with a regional source ACK");
        check(base.targetOriginX()==-4&&known(base,receiver),"witness A starts inside the old acknowledged backing");

        CountDownLatch held=new CountDownLatch(1),release=new CountDownLatch(1);
        AtomicBoolean first=new AtomicBoolean(true);
        scene.beforeSourceBuildCompletionForTests=()->{if(first.compareAndSet(true,false)){held.countDown();latch(release);}};
        try {
            scene.camera(world,32,0,0);
            check(held.await(3,TimeUnit.SECONDS),"two-section replacement build reaches the held completion gate");
            var stamp=scene.begin(world,entering);
            check(stamp!=null,"two-section shift makes B part of the live preparation field");
            float[] triangle=new float[36];
            triangle[0]=-48f;triangle[1]=1f;triangle[2]=1f;triangle[3]=1f;
            triangle[4]=-47f;triangle[5]=1f;triangle[6]=1f;triangle[7]=1f;
            triangle[8]=-48f;triangle[9]=2f;triangle[10]=1f;triangle[11]=1f;
            var noncompact=new GeometryReflectionScene.Candidate(stamp,new float[][]{triangle},true,scene.reserve(1));
            check(!GeometryReflectionRegionalProtection.compactTriangles(noncompact.triangles()),
                    "B carries actual noncompact geometry whose local x=-48 reaches world section A at x=2");
            scene.publish(noncompact);

            var stale=scene.regionalProtection(base.generation());
            check(stale!=null&&!stale.supported(),
                    "noncompact B beyond the old compact rim independently blocks old-backing regional authority");
            check(!scene.acknowledgeRegionalProtection(stale,base.generation()),
                    "a post-copy regional ACK cannot restore authority while B is unbounded and replacement is held");
            check(!scene.presentationValid(base.generation()),
                    "unbounded protrusion uncertainty cannot keep the old source packet bindable");
            System.out.println("REGIONAL_OUTSIDE_RIM PASS held_replacement=true noncompact_B_outside_old_rim=true old_ack_rejected=true old_packet_unbindable=true");
        } finally {
            scene.beforeSourceBuildCompletionForTests=null;release.countDown();scene.suspend();
            scene.worker.submit(()->{}).get(3,TimeUnit.SECONDS);
        }
    }
    private static void regionalChestHardFenceReplay()throws Exception {
        var scene=GeometryReflectionScene.global();scene.nanoTime=clock::get;long key=SectionPos.asLong(0,0,0);
        for(boolean event:new boolean[]{false,true}) {
            Object world=new Object();classifyChestField(scene,world,key,new float[0][]);var base=present(scene);var plan=scene.regionalProtection(base.generation());
            check(scene.acknowledgeRegionalProtection(plan,base.generation()),"current chest fixture regional certificate");
            if(event)scene.invalidateChest(world,key);else scene.chestSection(world,key,null);
            var stale=scene.regionalProtection(base.generation());
            check(stale!=null&&stale.displayOnlyStale()&&stale.guardCount()==0
                            &&scene.acknowledgeRegionalProtection(stale,base.generation())
                            &&scene.presentationValid(base.generation()),
                    "local chest owner/source change uses bounded display-only retention");
            scene.suspend();scene.worker.submit(()->{}).get(3,TimeUnit.SECONDS);
        }
        System.out.println("REGIONAL_CHEST_STALE PASS source_change=true owner_event=true display_only=true");
    }
    private static void regionalHardBarrierReplay(String barrier)throws Exception {
        var scene=GeometryReflectionScene.global();scene.nanoTime=clock::get;scene.suspend();Object world=new Object();scene.camera(world,0,0,0);
        long key=SectionPos.asLong(0,0,0);scene.publish(candidate(scene.begin(world,key),scene.reserve(1)));var base=present(scene);
        var plan=scene.regionalProtection(base.generation());check(scene.acknowledgeRegionalProtection(plan,base.generation()),"current full source protection");
        if(barrier.equals("world"))scene.close(world);else scene.deviceClosed();
        check(!scene.acknowledgeRegionalProtection(plan,base.generation())&&!scene.presentationValid(base.generation()),"hard fence rejects cached guard/big-buffer pair");
        scene.suspend();scene.worker.submit(()->{}).get(3,TimeUnit.SECONDS);System.out.println("REGIONAL_HARD_FENCE PASS barrier="+barrier);
    }
    private static void regionalIntegratedChurn() throws Exception {
        var scene=GeometryReflectionScene.global();scene.nanoTime=clock::get;scene.suspend();
        Object world=new Object();scene.camera(world,0,0,0);
        long a=SectionPos.asLong(-2,0,0),b=SectionPos.asLong(1,0,0),c=SectionPos.asLong(2,0,0);
        var astamp=scene.begin(world,a);scene.publish(candidate(astamp,scene.reserve(1)));
        var bs=scene.begin(world,b);float[] protrude=new float[36];protrude[0]=17;protrude[4]=18;protrude[8]=17;protrude[9]=1;
        scene.publish(new GeometryReflectionScene.Candidate(bs,new float[][]{protrude},true,scene.reserve(1)));
        scene.publish(candidate(scene.begin(world,c),scene.reserve(1)));var base=present(scene);
        var gates=new java.util.concurrent.LinkedBlockingQueue<CountDownLatch>();
        scene.beforeSourceBuildCompletionForTests=()->{var release=new CountDownLatch(1);gates.add(release);latch(release);};
        CountDownLatch held=null;
        try {
            scene.invalidate(world,b);held=nextPartialBuildGate(gates);
            check(scene.presentationValid(base.generation()),"last ACK remains visible while local B replacement is held");
            var plan=scene.regionalProtection(base.generation());
            check(plan!=null&&plan.supported()&&plan.displayOnlyStale()&&plan.guardCount()==0,
                "display-only stale packet uses the last immutable ACK without per-cell masking");
            check(scene.acknowledgeRegionalProtection(plan,base.generation()),"display-only plan ACK does not claim current sources");
            var staleValidity=new GeometryReflectionScene.PresentationValidity();
            scene.presentationValidity(base.generation(),staleValidity);
            check(staleValidity.valid()&&!staleValidity.sourceAuthorityCurrent()&&staleValidity.staleVisualAllowed(),
                    "FULL stale display exposes its state separately from source authority");
            for(int step=0;step<20;step++) {
                var stamp=scene.begin(world,b);float[] triangle=new float[36];triangle[0]=1+step*.1f;triangle[4]=2+step*.1f;triangle[8]=1+step*.1f;triangle[9]=1;
                scene.publish(new GeometryReflectionScene.Candidate(stamp,new float[][]{triangle},true,scene.reserve(1)));
                clock.addAndGet(200_000_000L);
                scene.invalidate(world,b);
                check(scene.sourceCellProofCurrent(a,astamp.task(),astamp.sourceEpoch()),"unchanged A proof stays exact");
                var repeatedPlan=scene.regionalProtection(base.generation());
                check(repeatedPlan==plan&&repeatedPlan.displayOnlyStale(),"repeated B edits do not reset or widen the stale display plan");
                check(scene.presentationValid(base.generation()),"last ACK stays visible while B rebuilds");
            }
            var validity=new GeometryReflectionScene.PresentationValidity();scene.presentationValidity(base.generation(),validity);
            check(!validity.sourceAuthorityCurrent()&&validity.staleVisualAllowed(),"repeated edits do not promote stale visuals to current authority");
            scene.invalidate(world,a);
            check(!scene.acknowledgeRegionalProtection(plan,base.generation()),"new source mutation rejects an old display-only plan revision");
            var expanded=scene.regionalProtection(base.generation());
            check(expanded!=plan&&expanded.displayOnlyStale()&&expanded.guardCount()==0
                            &&scene.acknowledgeRegionalProtection(expanded,base.generation()),
                    "new local mutation updates the display-only plan without allocating another packet");
            scene.unloadColumn(world,2,0);
            check(scene.presentationValid(base.generation()),"local unload keeps the same last-ACK packet visible");
            clock.addAndGet(FORMER_STALE_TTL_NANOS);
            check(scene.presentationValid(base.generation())
                            && scene.regionalProtection(base.generation()).displayOnlyStale(),
                    "FULL stale display remains until replacement ACK beyond the former timeout");
            scene.reload();check(scene.regionalProtection(base.generation())==null,"atlas fence revokes every regional packet");
            System.out.println("REGIONAL_INTEGRATED PASS churn=20 elapsed_ms=4000 stale_display=true ack_lifetime=true unload=true atlas_hard=true");
        }finally{
            scene.beforeSourceBuildCompletionForTests=null;if(held!=null)held.countDown();for(var release:gates)release.countDown();
            scene.suspend();scene.worker.submit(()->{}).get(3,TimeUnit.SECONDS);
        }
    }
    /** Every completed source frame trails a camera in UNKNOWN. No globally quiet origin is required. */
    private static void partialCameraMotionStream(boolean vertical, boolean expectProgress) throws Exception {
        GeometryReflectionScene scene = GeometryReflectionScene.global();
        scene.nanoTime = clock::get;
        scene.suspend(); Object world = new Object(); scene.camera(world, 0, 0, 0);
        long receiver = SectionPos.asLong(vertical ? 0 : -1, vertical ? 1 : 0, 0);
        var original = scene.begin(world, receiver);
        scene.publish(candidate(original, scene.reserve(1)));
        var base = present(scene);
        check(base.knownCellCount() == 1 && known(base, receiver) && base.outputTriangles() == 1,
                "sparse non-AIR receiver starts known; every camera cell remains UNKNOWN");
        var gates = new java.util.concurrent.LinkedBlockingQueue<CountDownLatch>();
        scene.beforeSourceBuildCompletionForTests = () -> {
            var release = new CountDownLatch(1); gates.add(release); latch(release);
        };
        CountDownLatch held = null;
        int acks = 0;
        try {
            scene.invalidate(world, receiver);
            held = nextPartialBuildGate(gates);
            var source = publishAuthorizedTriangle(scene, world, receiver, 0.5f);
            held.countDown(); held = nextPartialBuildGate(gates);
            long start = clock.get();
            String lastSourceDigest = base.sourceGeometrySha256();
            for (int step = 0; step < 40; step++) {
                if (expectProgress && step > 0) {
                    // Reject the already captured old voxel before admitting its replacement.
                    // The delivered stall oracle keeps content stable to isolate the camera fence;
                    // the candidate also has to progress with real source changes at every step.
                    scene.invalidate(world, receiver);
                    source = publishAuthorizedTriangle(scene, world, receiver, 0.5f + step * 0.25f);
                    held.countDown(); held = nextPartialBuildGate(gates);
                }
                double offset = (step & 1) == 0 ? (vertical ? 40.0 : 32.0) : 0.0;
                scene.camera(world, vertical ? 0 : offset, vertical ? offset : 0, 0);
                long cameraKey = SectionPos.asLong(vertical ? 0 : (int)offset >> 4,
                        vertical ? (int)offset >> 4 : 0, 0);
                check(scene.sourceCellProofCurrent(receiver, source.task(), source.sourceEpoch()),
                        "camera movement cannot revoke the exact fresh receiver task/epoch");
                clock.addAndGet(600_000_000L);
                held.countDown(); held = nextPartialBuildGate(gates);
                var saved = scene.uploadable();
                if (expectProgress) {
                    check(saved != null && !saved.overlapRebase() && saved.generation() < scene.generation()
                                    && saved.knownCellCount() == 1 && saved.outputTriangles() == 1
                                    && known(saved, receiver) && !known(saved, cameraKey),
                            "completed sparse source frame publishes a known receiver despite UNKNOWN camera"
                                    + " axis=" + (vertical ? "Y" : "X") + " step=" + step
                                    + " status=" + scene.status() + " transition=" + scene.transitionTelemetry());
                    int cameraCell = GeometryReflectionScene.snapshotCellForWorld(saved, cameraKey);
                    check(cameraCell < 0 || !saved.knownAir().get(cameraCell),
                            "UNKNOWN camera is never converted to known AIR");
                    check(saved.packetView().targetCellFitsStorage(SectionPos.x(receiver), SectionPos.y(receiver), SectionPos.z(receiver)),
                            "the receiver keeps physical storage authority");
                    if (vertical && offset > 0) check(!saved.packetView().targetCellFitsStorage(0, (int)offset >> 4, 0),
                            "flight camera can lie outside storage while its known receiver remains inside");
                    checkReceiverStorageMapping(saved, receiver, vertical ? 0 : offset, vertical ? offset : 0);
                    check(!lastSourceDigest.equals(saved.sourceGeometrySha256()),
                            "every moving ACK contains the changed voxel's fresh payload, not an old metadata-only packet");
                    check(scene.acknowledgePresentation(saved), "exact proof-current partial frame ACK succeeds");
                    lastSourceDigest = saved.sourceGeometrySha256();
                    var validity = new GeometryReflectionScene.PresentationValidity();
                    scene.presentationValidity(saved.generation(), validity);
                    check(validity.valid() && validity.sourceAuthorityCurrent() && validity.staleAgeNanos() == -1L,
                            "fresh source ACK, not camera movement, restores current authority");
                    acks++;
                } else check(saved == null, "delivered camera-known fence rejects every otherwise fresh saved source frame");
            }
            check(clock.get() - start == 24_000_000_000L, "stream reproduces the 24-second publication stall domain");
            if (expectProgress) check(acks == 40, "partial walking/flying keeps ACK progress beyond the fixed hold timeout");
            else check(scene.presentationValid(base.generation()), "old visual ACK stays display-only while moving captures are rejected");
            scene.beforeSourceBuildCompletionForTests = null;
            held.countDown(); held = null;
            clock.addAndGet(GeometryReflectionScene.MIN_TRANSITION_PUBLISH_INTERVAL_NANOS);
            var current = awaitUpload(scene);
            check(known(current, receiver) && scene.acknowledgePresentation(current),
                    "a quiet current-origin capture recovers even with the delivered fence");
            System.out.println("GEOMETRY_REFLECTION_PARTIAL_CAMERA_STREAM PASS axis=" + (vertical ? "Y" : "X")
                    + " moving_ACKs=" + acks + " stream_ms=24000 camera_known=false receiver_known=true"
                    + " expected_progress=" + expectProgress);
        } finally {
            scene.beforeSourceBuildCompletionForTests = null;
            if (held != null) held.countDown();
            for (var release : gates) release.countDown();
            scene.suspend(); scene.worker.submit(() -> {}).get(3, TimeUnit.SECONDS);
        }
    }
    private static CountDownLatch nextPartialBuildGate(
            java.util.concurrent.LinkedBlockingQueue<CountDownLatch> gates) throws Exception {
        var held = gates.poll(3, TimeUnit.SECONDS);
        check(held != null, "coalesced source build completes before the next controlled origin movement");
        return held;
    }
    /** Direct algebraic oracle for the unchanged shader camera/view-to-storage formula. */
    private static void checkReceiverStorageMapping(GeometryReflectionScene.Snapshot snapshot,
            long receiver, double cameraX, double cameraY) {
        double worldX = SectionPos.x(receiver) * 16.0 + 1.0;
        double worldY = SectionPos.y(receiver) * 16.0 + 1.0;
        double worldZ = SectionPos.z(receiver) * 16.0 + 1.0;
        double localX = cameraX - snapshot.storageOriginX() * 16.0 + (worldX - cameraX);
        double localY = cameraY - snapshot.storageOriginY() * 16.0 + (worldY - cameraY);
        double localZ = worldZ - snapshot.storageOriginZ() * 16.0;
        int cell = GeometryReflectionRangeConfig.cellIndex((int)Math.floor(localX / 16.0),
                (int)Math.floor(localY / 16.0), (int)Math.floor(localZ / 16.0));
        check(snapshot.packetView().storageKnownAt(cell),
                "receiver world position resolves to the same known storage cell regardless of camera location");
        check(snapshot.packedForScene()[8 + cell] == 1f,
                "the actual immutable packed coverage word agrees with the receiver mapping");
    }
    private static GeometryReflectionScene.Stamp publishAuthorizedTriangle(
            GeometryReflectionScene scene, Object world, long key, float offset) {
        var output = beginAuthorizedEmpty(scene, world, key);
        float[] triangle = new float[36];
        triangle[0] = offset; triangle[4] = 1f + offset; triangle[8] = offset; triangle[9] = 1f;
        scene.publish(new GeometryReflectionScene.Candidate(output, new float[][] {triangle}, true, scene.reserve(1)),
                output.sectionOwner(), scene.ordinaryTaskOutputCurrent(output, output.sectionOwner()));
        return output;
    }
    private static void partialCameraSourceBarrierReplay(String barrier) throws Exception {
        GeometryReflectionScene scene = GeometryReflectionScene.global();
        scene.nanoTime = clock::get;
        scene.suspend(); Object world = new Object(); scene.camera(world, 0, 0, 0);
        long receiver = SectionPos.asLong(-1, 0, 0);
        scene.publish(candidate(scene.begin(world, receiver), scene.reserve(1))); present(scene);
        var gates = new java.util.concurrent.LinkedBlockingQueue<CountDownLatch>();
        scene.beforeSourceBuildCompletionForTests = () -> {
            var release = new CountDownLatch(1); gates.add(release); latch(release);
        };
        CountDownLatch held = null;
        try {
            scene.invalidate(world, receiver); held = nextPartialBuildGate(gates);
            publishAuthorizedTriangle(scene, world, receiver, 0.5f);
            held.countDown(); held = nextPartialBuildGate(gates);
            scene.camera(world, 32, 0, 0); clock.addAndGet(600_000_000L);
            held.countDown(); held = nextPartialBuildGate(gates);
            var selected = scene.uploadable(); check(selected != null && known(selected, receiver), "partial saved frame selected before barrier");
            var before = new GeometryReflectionScene.PresentationValidity();
            scene.presentationValidity(selected.generation(), before);
            switch (barrier) {
                case "block" -> scene.invalidate(world, receiver);
                case "column" -> scene.unloadColumn(world, -1, 0);
                case "world" -> scene.close(world);
                case "atlas" -> scene.reload();
                case "device" -> scene.deviceClosed();
                default -> throw new AssertionError(barrier);
            }
            check(!scene.acknowledgePresentation(selected), "copy/ACK revalidation rejects stale selected receiver after " + barrier);
            check(scene.uploadable() == null, "old partial source packet cannot certify changed/unloaded geometry as AIR");
            if (barrier.equals("block") || barrier.equals("column")) {
                clock.addAndGet(FORMER_STALE_TTL_NANOS);
                check(scene.presentationValid(before.presentedGeneration()), "changed/unloaded voxel keeps the last ACK while compatible replacement work stalls");
            } else check(!scene.presentationValid(before.presentedGeneration()), "world/atlas/device fence is immediate");
            System.out.println("GEOMETRY_REFLECTION_PARTIAL_CAMERA_BARRIER PASS barrier=" + barrier + " stale_ACK=false");
        } finally {
            scene.beforeSourceBuildCompletionForTests = null;
            if (held != null) held.countDown();
            for (var release : gates) release.countDown();
            scene.suspend(); scene.worker.submit(() -> {}).get(3, TimeUnit.SECONDS);
        }
    }
    private static void partialCameraNoKnownOverlapReplay() throws Exception {
        GeometryReflectionScene scene = GeometryReflectionScene.global();
        scene.nanoTime = clock::get; scene.suspend(); Object world = new Object();
        scene.camera(world, 0, 0, 0);
        long receiver = SectionPos.asLong(-1, 0, 0);
        scene.publish(candidate(scene.begin(world, receiver), scene.reserve(1)));
        var base = present(scene);
        scene.camera(world, 64, 0, 0); // Fields geometrically overlap, but their only known cell does not.
        check(!scene.snapshotFrameUsable(base), "geometric overlap without a known current receiver is not useful publication");
        scene.suspend(); scene.worker.submit(() -> {}).get(3, TimeUnit.SECONDS);
        System.out.println("GEOMETRY_REFLECTION_PARTIAL_CAMERA_NO_OVERLAP PASS old_known_outside_current=true");
    }
    /** Every source build finishes behind the camera across four consecutive guard crossings. */
    private static void continuousSavedFrameMovementReplay() throws Exception {
        GeometryReflectionScene scene = GeometryReflectionScene.global();
        scene.nanoTime = clock::get;
        scene.suspend(); Object world = new Object(); scene.camera(world, 0, 0, 0);
        classifyFieldAir(scene, world, -4, -2, -4);
        var base = present(scene);
        long start = clock.get();
        int savedAcks = 0;
        try {
            for (int step = 0; step < 4; step++) {
                CountDownLatch incomplete = new CountDownLatch(1), releaseIncomplete = new CountDownLatch(1);
                CountDownLatch fresh = new CountDownLatch(1), releaseFresh = new CountDownLatch(1);
                CountDownLatch anchor = new CountDownLatch(1), releaseAnchor = new CountDownLatch(1);
                var ordinal = new java.util.concurrent.atomic.AtomicInteger();
                scene.beforeSourceBuildCompletionForTests = () -> {
                    int n = ordinal.incrementAndGet();
                    if (n == 1) { incomplete.countDown(); latch(releaseIncomplete); }
                    else if (n == 2) { fresh.countDown(); latch(releaseFresh); }
                    else { anchor.countDown(); latch(releaseAnchor); }
                };
                try {
                    long changed = SectionPos.asLong(step * 2, 0, 0);
                    scene.invalidate(world, changed);
                    check(incomplete.await(3, TimeUnit.SECONDS), "stream incomplete capture is held");
                    publishAuthorizedEmpty(scene, world, changed); releaseIncomplete.countDown();
                    check(fresh.await(3, TimeUnit.SECONDS), "stream full replacement is captured before movement");
                    scene.camera(world, (step + 1) * 32.0, 0, 0);
                    clock.addAndGet(600_000_000L); releaseFresh.countDown();
                    check(anchor.await(3, TimeUnit.SECONDS), "stream reanchor starts after saved-frame completion");
                    var saved = scene.uploadable();
                    check(saved != null && saved.generation() < scene.generation()
                                    && saved.targetOriginX() == base.targetOriginX()
                                    && saved.knownCellCount() == GeometryReflectionRangeConfig.COVERAGE_CELLS,
                            "each guard crossing publishes the complete prior storage frame without waiting for a quiet camera");
                    check(scene.acknowledgePresentation(saved), "each continuous guard crossing obtains a fresh saved-frame ACK");
                    savedAcks++;
                    // Fill only newly entering cells. The already captured frame and its proofs stay unchanged.
                    int targetX = (step + 1) * 2 - 4;
                    for (int z = -4; z < 4; z++) for (int y = -2; y < 2; y++)
                        for (int x = targetX; x < targetX + 8; x++) {
                            long key = SectionPos.asLong(x, y, z);
                            if (!known(saved, key)) publishAuthorizedEmpty(scene, world, key);
                        }
                    releaseAnchor.countDown();
                    // The mock clock must also advance past the intentional publish throttle
                    // after the saved-frame ACK; wall-clock waiting cannot advance this clock.
                    clock.addAndGet(GeometryReflectionScene.MIN_TRANSITION_PUBLISH_INTERVAL_NANOS);
                    try {
                        await(() -> scene.uploadable() != null && scene.uploadable().generation() == scene.generation()
                                        && scene.uploadable().knownCellCount() == GeometryReflectionRangeConfig.COVERAGE_CELLS,
                                "coalesced reanchor incorporates entering sources after saved ACK");
                    } catch (AssertionError failure) {
                        var stalled = scene.ready();
                        throw new AssertionError("stream step=" + step + " builds=" + ordinal.get()
                                + " generation=" + scene.generation() + " status=" + scene.status()
                                + " transition=" + scene.transitionTelemetry()
                                + " ready=" + (stalled == null ? "null" : "gen=" + stalled.generation()
                                        + ",known=" + stalled.knownCellCount() + ",origin=" + stalled.targetOriginX()), failure);
                    }
                    base = scene.uploadable();
                    check(scene.acknowledgePresentation(base), "complete current reanchor ACK prepares the next stream step");
                } finally {
                    releaseIncomplete.countDown(); releaseFresh.countDown(); releaseAnchor.countDown();
                    scene.beforeSourceBuildCompletionForTests = null;
                    scene.worker.submit(() -> {}).get(3, TimeUnit.SECONDS);
                }
            }
            check(savedAcks == 4 && clock.get() - start > FORMER_STALE_TTL_NANOS,
                    "continuous saved-frame progress spans the unchanged hold timeout");
            System.out.println("GEOMETRY_REFLECTION_CONTINUOUS_SAVED_FRAME PASS saved_ACKs=" + savedAcks
                    + " stream_ms=" + (clock.get() - start) / 1_000_000L + " shift_blocks=32");
        } finally {
            scene.beforeSourceBuildCompletionForTests = null;
            scene.worker.submit(() -> {}).get(3, TimeUnit.SECONDS); scene.suspend();
        }
    }
    /** Arrival during a BVH build must not require a global quiet frame to publish captured cells. */
    private static void sourceCompletionProgressReplay() throws Exception {
        GeometryReflectionScene scene = GeometryReflectionScene.global();
        scene.nanoTime = clock::get;
        scene.suspend();
        Object world = new Object();
        scene.camera(world, 16, 64, -80); // fresh-session origin (-3,2,-9)
        for (int x = -3; x < 5; x++) {
            scene.knownEmpty(world, SectionPos.asLong(x, 2, -6));
            scene.knownEmpty(world, SectionPos.asLong(x, 3, -7));
            scene.knownEmpty(world, SectionPos.asLong(x, 4, -7));
            scene.knownEmpty(world, SectionPos.asLong(x, 4, -4));
        }
        var base = present(scene);
        check(base.knownCellCount() == 32, "fresh-session replay starts with 32 known cells");
        scene.camera(world, 16, 32, -64); // (-3,0,-8), overlap 112
        clock.addAndGet(GeometryReflectionScene.MIN_TRANSITION_PUBLISH_INTERVAL_NANOS);
        await(() -> scene.uploadable() != null, "fresh origin rebase ready");
        var derivative = scene.uploadable();
        check(scene.acknowledgePresentation(derivative), "positive partial ACK becomes the new base");
        scene.worker.submit(() -> {}).get(3, TimeUnit.SECONDS);
        System.out.println("GEOMETRY_REFLECTION_PROGRESS_REPLAY base=32 overlap=112 ack_known=" + derivative.knownCellCount());
        CountDownLatch firstBuilt = new CountDownLatch(1), finishFirst = new CountDownLatch(1);
        CountDownLatch secondBuilt = new CountDownLatch(1), finishSecond = new CountDownLatch(1);
        var builds = new java.util.concurrent.atomic.AtomicInteger();
        scene.beforeSourceBuildCompletionForTests = () -> {
            int n = builds.incrementAndGet();
            if (n == 1) { firstBuilt.countDown(); latch(finishFirst); }
            else if (n == 2) { secondBuilt.countDown(); latch(finishSecond); }
        };
        try {
            long first = SectionPos.asLong(0, 1, -5), second = SectionPos.asLong(1, 1, -5);
            scene.knownEmpty(world, first);
            check(firstBuilt.await(3, TimeUnit.SECONDS), "first refill BVH complete but not published");
            scene.knownEmpty(world, second); // second completion advances generation during the first build
            clock.addAndGet(GeometryReflectionScene.MIN_TRANSITION_PUBLISH_INTERVAL_NANOS);
            finishFirst.countDown();
            check(secondBuilt.await(3, TimeUnit.SECONDS), "coalesced second refill build entered");
            var progress = scene.uploadable();
            System.out.println("GEOMETRY_REFLECTION_PROGRESS_REPLAY source_completions=2 first_completed_known="
                    + (derivative.knownCellCount() + 1) + " publish_known="
                    + (progress == null ? -1 : progress.knownCellCount()) + " status=" + scene.status());
            check(progress != null && !progress.overlapRebase() && known(progress, first),
                    "completed source builder publishes its valid captured refill despite a concurrent UNKNOWN-cell arrival");
            scene.knownEmpty(world, SectionPos.asLong(2, 1, -5));
            check(scene.uploadable() == progress && scene.acknowledgePresentation(progress),
                    "incremental refill survives an additive completion between CPU copy and ACK");
            check(scene.presentationValid(progress.generation()), "new UNKNOWN-cell admission does not revoke captured progress");
        } finally {
            scene.beforeSourceBuildCompletionForTests = null;
            finishFirst.countDown(); finishSecond.countDown();
            scene.worker.submit(() -> {}).get(3, TimeUnit.SECONDS);
            scene.suspend();
        }
        System.out.println("GEOMETRY_REFLECTION_SOURCE_PROGRESS_REPLAY PASS");
    }
    private static void sourceBuildMovementAndMutationReplay() throws Exception {
        GeometryReflectionScene scene = GeometryReflectionScene.global();
        scene.suspend(); Object world = new Object();
        scene.camera(world, 0, 0, 0);
        long changed = SectionPos.asLong(-1, 0, 0), halo = SectionPos.asLong(0, 0, 0);
        long distant = SectionPos.asLong(3, 0, 3), arrival = SectionPos.asLong(3, 1, 1);
        var stamp = scene.begin(world, changed);
        scene.publish(candidate(stamp, scene.reserve(1)));
        scene.knownEmpty(world, halo); scene.knownEmpty(world, distant); var base = present(scene);
        CountDownLatch built = new CountDownLatch(1), finish = new CountDownLatch(1);
        CountDownLatch nextBuilt = new CountDownLatch(1), finishNext = new CountDownLatch(1);
        var count = new java.util.concurrent.atomic.AtomicInteger();
        scene.beforeSourceBuildCompletionForTests = () -> {
            if (count.incrementAndGet() == 1) { built.countDown(); latch(finish); }
            else { nextBuilt.countDown(); latch(finishNext); }
        };
        try {
            scene.knownEmpty(world, arrival);
            check(built.await(3, TimeUnit.SECONDS), "source movement capture completed");
            scene.camera(world, 16, 0, 0);
            scene.invalidate(world, changed);
            scene.knownEmpty(world, SectionPos.asLong(4, 1, 1));
            clock.addAndGet(GeometryReflectionScene.MIN_TRANSITION_PUBLISH_INTERVAL_NANOS);
            var staleState = new GeometryReflectionScene.PresentationValidity();
            scene.presentationValidity(base.generation(), staleState);
            check(staleState.valid() && !staleState.sourceAuthorityCurrent()
                            && staleState.staleVisualAllowed(),
                    "last whole ACK remains visually available while the moved source is rebuilt");
            finish.countDown();
            check(nextBuilt.await(3, TimeUnit.SECONDS), "next source capture is coalesced after movement");
            publishAuthorizedEmpty(scene, world, changed);
            finishNext.countDown();
            clock.addAndGet(GeometryReflectionScene.MIN_TRANSITION_PUBLISH_INTERVAL_NANOS);
            try {
                await(() -> scene.uploadable() != null && scene.uploadable().generation() == scene.generation()
                                && !scene.uploadable().overlapRebase() && known(scene.uploadable(), changed),
                        "a fresh current-source packet replaces the retained ACK before publication");
            } catch (AssertionError failure) {
                var current = scene.ready();
                throw new AssertionError("retained-source replacement state generation=" + scene.generation()
                        + " status=" + scene.status() + " transition=" + scene.transitionTelemetry()
                        + " builds=" + count.get()
                        + " ready=" + (current == null ? "null" : "gen=" + current.generation()
                                + ",origin=" + current.targetOriginX() + "," + current.targetOriginY() + "," + current.targetOriginZ()
                                + ",known=" + current.knownCellCount() + ",changed=" + known(current, changed)
                                + ",arrival=" + known(current, arrival) + ",distant=" + known(current, distant)), failure);
            }
            var progress = scene.uploadable();
            check(progress != null && progress != base && !progress.overlapRebase()
                            && progress.geometryIdentity() != base.geometryIdentity()
                            && progress.targetOriginX() * 16 == -48
                            && known(progress, arrival) && known(progress, distant)
                            && known(progress, changed) && known(progress, halo),
                    "fresh source result maps to the moved camera and replaces the held packet atomically");
            check(scene.acknowledgePresentation(progress), "fresh moving source packet ACKs atomically");
            scene.presentationValidity(progress.generation(), staleState);
            check(staleState.valid() && staleState.sourceAuthorityCurrent() && !staleState.staleVisualAllowed()
                            && staleState.staleAgeNanos() == -1L,
                    "fresh source ACK restores authority and ends the visual hold");
            scene.invalidate(world, distant);
            check(!scene.acknowledgePresentation(progress), "known-cell mutation during copy rejects old source packet");
            System.out.println("GEOMETRY_REFLECTION_SOURCE_MOVEMENT_REPLAY PASS origin=-3,-2,-4 changed_source=CURRENT halo=CURRENT arrivals=KNOWN");
        } finally {
            scene.beforeSourceBuildCompletionForTests = null;
            finish.countDown(); finishNext.countDown();
            scene.worker.submit(() -> {}).get(3, TimeUnit.SECONDS); scene.suspend();
        }
    }
    /** Ordinary edits and one-section scrolls continue to obtain fresh source ACKs past the hold TTL. */
    private static void continuousMutationScrollFreshAckReplay() throws Exception {
        check(GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.FULL,
                "continuous mutation/scroll source replay runs with the FULL profile");
        GeometryReflectionScene scene = GeometryReflectionScene.global();
        scene.nanoTime = clock::get;
        scene.suspend();
        Object world = new Object();
        scene.camera(world, 0, 0, 0);
        long changed = SectionPos.asLong(0, 0, 0);
        scene.knownEmpty(world, changed);
        var previous = present(scene);
        check(known(previous, changed), "stream fixture starts with a current known source cell");

        var builds = new java.util.concurrent.atomic.AtomicInteger();
        int acknowledgedCycles = 0;
        long streamStart = clock.get();
        try {
            for (int step = 0; step < 4; step++) {
                var base = previous;
                CountDownLatch captured = new CountDownLatch(1), release = new CountDownLatch(1);
                var firstCapture = new AtomicBoolean(true);
                int priorBuilds = builds.get();
                scene.beforeSourceBuildCompletionForTests = () -> {
                    builds.incrementAndGet();
                    if (firstCapture.compareAndSet(true, false)) {
                        captured.countDown();
                        latch(release);
                    }
                };
                try {
                    check(scene.presentationValid(base.generation()),
                            "each stream cycle starts from a currently presented ACK");
                    scene.invalidate(world, changed);
                    check(captured.await(3, TimeUnit.SECONDS), "mutated source snapshot reaches the completion gate");
                    publishAuthorizedEmpty(scene, world, changed);
                    scene.camera(world, (step + 1) * 16.0, 0, 0);
                    clock.addAndGet(1_300_000_000L);

                    var held = new GeometryReflectionScene.PresentationValidity();
                    scene.presentationValidity(base.generation(), held);
                    check(held.valid() && held.certified() && !held.sourceAuthorityCurrent()
                                    && held.staleVisualAllowed() && held.staleAgeNanos() == 1_300_000_000L
                                    && held.presentedOriginX() == base.targetOriginX()
                                    && held.targetOriginX() != held.presentedOriginX(),
                            "the old immutable ACK is only visually retained while current source rebuilds");

                    release.countDown();
                    await(() -> scene.uploadable() != null
                                    && scene.uploadable().generation() == scene.generation()
                                    && !scene.uploadable().overlapRebase()
                                    && scene.uploadable().geometryIdentity() != base.geometryIdentity()
                                    && known(scene.uploadable(), changed)
                                    && scene.uploadable().targetOriginX() == base.targetOriginX() + 1,
                            "current-source packet completes for the scrolled target before ACK");
                    var fresh = scene.uploadable();
                    check(builds.get() >= priorBuilds + 2,
                            "a source capture that raced the mutation is followed by an independent current capture");
                    check(scene.acknowledgePresentation(fresh), "fresh current-origin packet ACKs each stream cycle");
                    var current = new GeometryReflectionScene.PresentationValidity();
                    scene.presentationValidity(fresh.generation(), current);
                    check(current.valid() && current.certified() && current.sourceAuthorityCurrent()
                                    && !current.staleVisualAllowed() && current.staleAgeNanos() == -1L,
                            "fresh ACK restores source authority and clears the per-cycle stale hold");
                    check(fresh.targetOriginX() * 16 == (step + 1) * 16 - 64,
                            "fresh ACK storage origin follows the one-section camera scroll");
                    previous = fresh;
                    acknowledgedCycles++;
                    scene.worker.submit(() -> {}).get(3, TimeUnit.SECONDS);
                } finally {
                    release.countDown();
                    scene.beforeSourceBuildCompletionForTests = null;
                    scene.worker.submit(() -> {}).get(3, TimeUnit.SECONDS);
                }
            }
            long streamNanos = clock.get() - streamStart;
            check(acknowledgedCycles == 4 && streamNanos > FORMER_STALE_TTL_NANOS,
                    "four current-source ACKs span beyond the former stale-visual timeout");
            System.out.println("GEOMETRY_REFLECTION_STALE_HOLD_STREAM_REPLAY PASS cycles=" + acknowledgedCycles
                    + " source_completions=" + builds.get() + " stream_ms=" + streamNanos / 1_000_000L);
        } finally {
            scene.beforeSourceBuildCompletionForTests = null;
            scene.worker.submit(() -> {}).get(3, TimeUnit.SECONDS);
            scene.suspend();
        }
    }

    /** FULL keeps a fixed last-ACK visual through a local edit, then atomically swaps fresh geometry. */
    private static void staleDisplayFullMutationReplay() throws Exception {
        check(GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.FULL,
                "bounded last-ACK display runs with the FULL profile");
        GeometryReflectionScene scene = GeometryReflectionScene.global();
        scene.nanoTime = clock::get;
        scene.suspend();
        Object world = new Object();
        long key = SectionPos.asLong(0, 0, 0);
        scene.camera(world, 0, 0, 0);
        scene.publish(candidate(scene.begin(world, key), scene.reserve(1)));
        var base = present(scene);
        var baseRegion = scene.regionalProtection(base.generation());
        check(baseRegion != null && !baseRegion.displayOnlyStale()
                        && scene.acknowledgeRegionalProtection(baseRegion, base.generation())
                        && scene.presentationValid(base.generation()),
                "fixture starts from an ACKed, current, supported geometry packet");

        CountDownLatch captured = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicBoolean first = new AtomicBoolean(true);
        scene.beforeSourceBuildCompletionForTests = () -> {
            if (first.compareAndSet(true, false)) { captured.countDown(); latch(release); }
        };
        try {
            scene.invalidateBlockMutation(world, key);
            check(captured.await(3, TimeUnit.SECONDS), "real source edit reaches the held worker completion gate");
            var stalePlan = scene.regionalProtection(base.generation());
            check(stalePlan != null && stalePlan.supported() && stalePlan.displayOnlyStale()
                            && stalePlan.guardCount() == 0
                            && scene.acknowledgeRegionalProtection(stalePlan, base.generation()),
                    "FULL uses an empty display-only guard plan for the exact immutable old ACK");
            var validity = new GeometryReflectionScene.PresentationValidity();
            scene.presentationValidity(base.generation(), validity);
            check(validity.valid() && !validity.sourceAuthorityCurrent() && validity.staleVisualAllowed(),
                    "display-only ACK preserves visual continuity without source freshness");

            long firstDirtyAge = validity.staleAgeNanos();
            clock.addAndGet(FORMER_STALE_TTL_NANOS / 3);
            scene.invalidateBlockMutation(world, key);
            scene.camera(world, 16, 0, 0);
            scene.presentationValidity(base.generation(), validity);
            check(validity.valid() && !validity.sourceAuthorityCurrent() && validity.staleVisualAllowed()
                            && validity.staleAgeNanos() == firstDirtyAge
                                    + FORMER_STALE_TTL_NANOS / 3,
                    "repeated edits and camera movement preserve the original stale-age start");

            var freshStamp = scene.begin(world, key);
            float[] changed = new float[36];
            changed[0] = 2; changed[4] = 3; changed[8] = 2; changed[9] = 1;
            scene.publish(new GeometryReflectionScene.Candidate(freshStamp,
                    new float[][] {changed}, true, scene.reserve(1)));
            release.countDown();
            await(() -> scene.uploadable() != null && scene.uploadable().generation() == scene.generation()
                            && scene.uploadable().geometryIdentity() != base.geometryIdentity()
                            && known(scene.uploadable(), key),
                    "current source rebuild produces a complete replacement packet");
            var replacement = scene.uploadable();
            check(scene.acknowledgePresentation(replacement), "fresh changed geometry ACK is accepted");
            var replacementRegion = scene.regionalProtection(replacement.generation());
            check(replacementRegion != null && scene.acknowledgeRegionalProtection(replacementRegion,
                            replacement.generation()),
                    "fresh regional certificate replaces the display-only plan");
            scene.presentationValidity(replacement.generation(), validity);
            check(validity.valid() && validity.sourceAuthorityCurrent() && !validity.staleVisualAllowed()
                            && validity.staleAgeNanos() == -1L
                            && !scene.presentationValid(base.generation()),
                    "fresh ACK atomically retires old geometry and restores current source authority");
        } finally {
            release.countDown();
            scene.beforeSourceBuildCompletionForTests = null;
            scene.worker.submit(() -> {}).get(3, TimeUnit.SECONDS);
        }

        scene.suspend();
        Object expiryWorld = new Object();
        scene.camera(expiryWorld, 0, 0, 0);
        long expiryKey = SectionPos.asLong(0, 0, 0);
        scene.publish(candidate(scene.begin(expiryWorld, expiryKey), scene.reserve(1)));
        var expiring = present(scene);
        var expiringRegion = scene.regionalProtection(expiring.generation());
        check(scene.acknowledgeRegionalProtection(expiringRegion, expiring.generation()),
                "stale-hold fixture has a regional source ACK");
        scene.invalidateBlockMutation(expiryWorld, expiryKey);
        clock.addAndGet(FORMER_STALE_TTL_NANOS * 2);
        var heldValidity = new GeometryReflectionScene.PresentationValidity();
        scene.presentationValidity(expiring.generation(), heldValidity);
        var heldRegion = scene.regionalProtection(expiring.generation());
        check(heldValidity.valid() && !heldValidity.sourceAuthorityCurrent() && heldValidity.staleVisualAllowed()
                        && heldValidity.staleAgeNanos() == FORMER_STALE_TTL_NANOS * 2
                        && heldRegion != null && heldRegion.displayOnlyStale(),
                "same-world source edit remains display-only after the former TTL while its replacement is pending");

        scene.suspend();
        Object atlasWorld = new Object();
        scene.camera(atlasWorld, 0, 0, 0);
        scene.publish(candidate(scene.begin(atlasWorld, key), scene.reserve(1)));
        var atlasBase = present(scene);
        scene.invalidateBlockMutation(atlasWorld, key);
        check(scene.presentationValid(atlasBase.generation()), "atlas fixture enters display-only stale retention");
        scene.reload();
        check(!scene.presentationValid(atlasBase.generation()), "atlas identity change remains an immediate hard fence");

        scene.suspend();
        Object oldWorld = new Object(), newWorld = new Object();
        scene.camera(oldWorld, 0, 0, 0);
        scene.publish(candidate(scene.begin(oldWorld, key), scene.reserve(1)));
        var worldBase = present(scene);
        scene.invalidateBlockMutation(oldWorld, key);
        check(scene.presentationValid(worldBase.generation()), "world fixture enters display-only stale retention");
        scene.camera(newWorld, 0, 0, 0);
        check(!scene.presentationValid(worldBase.generation()), "world identity change remains an immediate hard fence");
        scene.suspend();
        System.out.println("GEOMETRY_REFLECTION_STALE_DISPLAY_FULL PASS real_edit=true display_only=true ack_lifetime=true fresh_ack_atomic=true world_atlas_hard=true");
    }
    private static void sourceBuildAuthorityBarrierReplay() throws Exception {
        GeometryReflectionScene scene = GeometryReflectionScene.global();
        for (String barrier : new String[] {"atlas", "world", "device"}) {
            scene.suspend(); Object world = new Object(); scene.camera(world, 0, 0, 0);
            scene.knownEmpty(world, SectionPos.asLong(0, 0, 0)); present(scene);
            CountDownLatch built = new CountDownLatch(1), finish = new CountDownLatch(1);
            var count = new java.util.concurrent.atomic.AtomicInteger();
            scene.beforeSourceBuildCompletionForTests = () -> {
                if (count.incrementAndGet() == 1) { built.countDown(); latch(finish); }
            };
            try {
                scene.knownEmpty(world, SectionPos.asLong(3, 1, 1));
                check(built.await(3, TimeUnit.SECONDS), "source candidate waits before barrier");
                if (barrier.equals("atlas")) scene.reload();
                else if (barrier.equals("world")) scene.camera(new Object(), 0, 0, 0);
                else if (barrier.equals("device")) {
                    scene.deviceClosed();
                    var closedValidity = new GeometryReflectionScene.PresentationValidity();
                    scene.presentationValidity(-1L, closedValidity);
                    check(!closedValidity.valid() && !closedValidity.certified()
                                    && !closedValidity.sourceAuthorityCurrent() && !closedValidity.staleVisualAllowed(),
                            "device close remains a hard authority and visual fence");
                }
                long floor = scene.generation();
                finish.countDown();
                scene.worker.submit(() -> {}).get(3, TimeUnit.SECONDS);
                var ready = scene.ready();
                check(ready == null || ready.generation() >= floor,
                        "old source result cannot cross " + barrier + " authority boundary");
                System.out.println("GEOMETRY_REFLECTION_SOURCE_BARRIER_REPLAY PASS barrier=" + barrier);
            } finally {
                scene.beforeSourceBuildCompletionForTests = null; finish.countDown();
                scene.worker.submit(() -> {}).get(3, TimeUnit.SECONDS); scene.suspend();
            }
        }
    }

    private static void offProfileLocalHardBarrierReplay() throws Exception {
        check(GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.OFF,
                "OFF-profile source barrier proof runs with the OFF profile");
        GeometryReflectionScene scene = GeometryReflectionScene.global();
        scene.nanoTime = clock::get;
        scene.suspend();
        Object world = new Object();
        long key = SectionPos.asLong(0, 0, 0);
        scene.camera(world, 0, 0, 0);
        scene.knownEmpty(world, key);
        var acknowledged = present(scene);
        check(scene.presentationValid(acknowledged.generation()), "OFF profile starts from an ACKed known source");
        scene.invalidate(world, key);
        check(!scene.presentationValid(acknowledged.generation()),
                "OFF profile hard fallback revokes prior source authority when local overlap cannot be rebased");
        scene.suspend();
        System.out.println("GEOMETRY_REFLECTION_OFF_HARD_BARRIER PASS source-local-invalidation");
    }

    private static void latch(CountDownLatch gate) {
        try { check(gate.await(5, TimeUnit.SECONDS), "deterministic source completion gate released"); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new AssertionError(e); }
    }

    private static void sourceContracts() throws Exception {
        String gpu = Files.readString(Path.of("src/main/java/com/metallum/client/metal/render/GeometryReflectionGpuResources.java"));
        check(gpu.contains("scene.uploadable()") && gpu.contains("scene.acknowledgePresentation(next)")
                && gpu.contains("GeometryReflectionScene.global().presentationValid(currentGeneration)"),
                "GPU uses coherent presentation protocol");
        check(gpu.indexOf("scene.acknowledgePresentation(next)") < gpu.indexOf("geometrySlots.publish(free)"),
                "copy must validate before slot swap");
        check(gpu.contains("geometrySlots.retire(retired)") && gpu.contains("geometrySlots.findWritableSlot(current)"),
                "retired slot writable only after its actual readers complete");
        check(gpu.contains("new MemorySegment[3]") && !gpu.contains("currentGeneration == scene.generation()"), "same three slots and no dirty-generation blackout");
        check(gpu.contains("next.copyPackedTo(contents[free])") && !gpu.contains("MemorySegment.ofArray(next.packed())"),
                "render-thread packet handoff has no second heap packet copy");
        check(gpu.contains("backingIdentities[free] == next.geometryIdentity()")
                        && gpu.contains("next.copyMetadataTo(contents[free])")
                        && gpu.contains("geometrySlots.findWritableSlot(current)"),
                "matching immutable backing can update metadata only after slot retirement");
        check(gpu.contains("GeometryReflectionPacketView currentPacketView")
                        && !gpu.contains("Snapshot currentSnapshot"),
                "GPU slot tracking does not pin a retired full CPU packet");
        check(gpu.contains("METALLUM_GEOMETRY_DIAGNOSTIC")
                        && gpu.contains("metallum.geometry_reflection_debug")
                        && gpu.contains("status-reasons")
                        && gpu.contains("BIND_RECEIPT_INTERVAL_NANOS = 250_000_000L")
                        && gpu.contains("GEOMETRY_REFLECTION_BIND_RECEIPT")
                        && gpu.contains("valid=") && gpu.contains("selected_slot=") && gpu.contains("packet_generation=")
                        && gpu.contains("packet_origin=") && gpu.contains("ack_age_ms=")
                        && gpu.contains("predicate_reason=") && gpu.contains("transition_reason=")
                        && gpu.contains("scene.presentationValidity(currentGeneration, bindValidity)")
                        && gpu.contains("scene.presentationContext(current < 0 ? -1 : currentGeneration")
                        && gpu.contains("closed ? \"device-closed\" : \"no-current-packet\", bindValidity)"),
                "opt-in bind receipt is transition-only, rate-bounded, non-null, and reports predicate and transition reasons separately");
        int bindReceiptMethod = gpu.indexOf("private void recordBindReceipt(boolean valid)");
        int bindReceiptEnd = gpu.indexOf("\n    @Override public void close()", bindReceiptMethod);
        check(bindReceiptMethod >= 0 && bindReceiptEnd > bindReceiptMethod
                        && !gpu.substring(bindReceiptMethod, bindReceiptEnd).contains("new BindReceipt")
                        && gpu.substring(bindReceiptMethod, bindReceiptEnd).contains("observedBindReceipt.sameTransition"),
                "per-bind transition comparison reuses primitive holder state without allocating receipts");
        int bindMethod = gpu.indexOf("void bind(MTLRenderCommandEncoder encoder, MetalCommandEncoder commands)");
        int bindMethodEnd = gpu.indexOf("\n    /** Transition-only receipt", bindMethod);
        check(bindMethod >= 0 && bindMethodEnd > bindMethod
                        && !gpu.substring(bindMethod, bindMethodEnd).contains("new PresentationValidity")
                        && gpu.substring(bindMethod, bindMethodEnd).contains("presentationContext(current < 0 ? -1 : currentGeneration"),
                "first-bind and closed-device diagnostics fill a reusable non-null context holder");
        String sceneSource = Files.readString(Path.of("src/main/java/com/metallum/client/lighting/reflection/geometry/GeometryReflectionScene.java"));
        String[] hardReasons = {"CAMERA_WORLD_IDENTITY", "SIMPLIFIED_NEAR_GUARD", "OPEN_WORLD_IDENTITY",
                "ATLAS_RELOAD", "UNTRUSTED_CANCELLED_PREPARATION", "UNSCOPED_KNOWN_SOURCE_BEGIN", "SUSPEND",
                "WORLD_CLOSE", "CHEST_ATLAS_AVAILABILITY", "CHEST_BARRIER",
                "ENABLE_CHEST_SOURCES",
                "OVERLAP_REBASE_NO_SAFE_COVERAGE", "OVERLAP_REBASE_UNAVAILABLE"};
        boolean allCallersEnumLabeled = sceneSource.contains("private void hardInvalidate(HardInvalidationReason reason)")
                && !sceneSource.contains("hardInvalidate(\"");
        for (String hardReason : hardReasons)
            allCallersEnumLabeled &= sceneSource.contains("hardInvalidate(HardInvalidationReason." + hardReason + ")");
        int clearPresentationStart = sceneSource.indexOf("private void clearPresentation() {");
        int clearPresentationEnd = sceneSource.indexOf("private void hardInvalidate(", clearPresentationStart);
        boolean hardReasonSurvivesClear = clearPresentationStart >= 0 && clearPresentationEnd > clearPresentationStart
                && !sceneSource.substring(clearPresentationStart, clearPresentationEnd).contains("hardInvalidationReason =")
                && !sceneSource.substring(clearPresentationStart, clearPresentationEnd).contains("hardInvalidationRevision =");
        check(allCallersEnumLabeled && hardReasonSurvivesClear
                        && sceneSource.contains("hardInvalidationReason, hardInvalidationRevision)")
                        && gpu.contains("hard_invalidation_reason=") && gpu.contains("hard_invalidation_revision=")
                        && gpu.contains("bindValidity.hardInvalidationReason().diagnosticName()")
                        && gpu.contains("transition_reason="),
                "every hard caller has a stable enum reason/revision delivered separately through the bounded bind receipt");
        check(sceneSource.contains("public static final class PresentationValidity")
                        && sceneSource.contains("void presentationValidity(long uploadedGeneration, PresentationValidity output)")
                        && sceneSource.contains("void presentationContext(long packetGeneration, String unavailableReason,")
                        && sceneSource.contains("private boolean presentationVisualAllowed(long uploadedGeneration, long now)")
                        && sceneSource.contains("presentedSourceAuthorityCurrent || staleVisualAllowedAt(now)")
                        && sceneSource.contains("stale-source-retained")
                        && sceneSource.contains("sourceAuthorityCurrent()")
                        && sceneSource.contains("staleVisualAllowed()"),
                "visual validity separates current source authority from ACK-lifetime stale display");
        check(sceneSource.contains("if (overlapCells == 0) return null")
                        && sceneSource.contains("if (plan != null)") && sceneSource.contains("sourceCellProofCurrent")
                        && sceneSource.contains("rebasePlanTargetCurrent")
                        && !sceneSource.contains("plan.generation() != generation")
                        && !sceneSource.contains("MAX_RETAINED_PRESENTATION_NANOS")
                        && sceneSource.contains("presentedSourceAuthorityCurrent")
                        && sceneSource.contains("GEOMETRY_REFLECTION_STALE_HOLD state=start")
                        && !sceneSource.contains("state=expired stale_age_ms=")
                        && sceneSource.contains("completeRetainedReplacement")
                        && sceneSource.contains("stale-source-retained")
                        && sceneSource.contains("chestSections.get(key) != null")
                        && !sceneSource.contains("hardInvalidate(HardInvalidationReason.CHEST_SOURCE_CHANGE)")
                        && gpu.contains("display_only_stale={}")
                        && gpu.contains("guardSlots.retire(retired)"),
                "zero-overlap fails closed; chest edits keep one ACK until replacement and guard retirement stays fenced");
        int viewRebaseStart = sceneSource.indexOf("private void buildOverlapRebase(RebasePlan plan)");
        int viewRebaseEnd = sceneSource.indexOf("private Snapshot finishOverlapRebase", viewRebaseStart);
        check(viewRebaseStart >= 0 && viewRebaseEnd > viewRebaseStart
                        && !sceneSource.substring(viewRebaseStart, viewRebaseEnd).contains("transformPackedPacket")
                        && sceneSource.contains("base.packetView().needsStorageRefresh(originX, originY, originZ)")
                        && sceneSource.contains("base.targetKnownAt(oldCell)")
                        && sceneSource.contains("new GeometryReflectionPacketView(base.geometryIdentity()"),
                "overlap reuse retains exact geometry backing and requests a source reanchor before field bounds");
        String manager = Files.readString(Path.of("src/main/java/com/metallum/client/compat/sodium/mixin/GeometryReflectionManagerMixin.java"));
        check(manager.contains("int budget = 2;") && manager.contains("scene.preloadKeys(4)"), "unchanged source inspection/job budgets");
        check(manager.contains("if (loaded == null) { scene.unavailable(this.level, key); budget--; continue; }")
                && manager.contains("if (!this.renderSections.hasSectionConsistent(key)) { scene.unavailable(this.level, key); budget--; continue; }")
                && manager.contains("if (section == null || section.isDisposed()) { scene.unavailable(this.level, key); budget--; continue; }"),
                "all unavailable branches classify UNKNOWN inside inspection budget");
        int nullTask = manager.indexOf("if (task == null) {");
        check(nullTask >= 0 && manager.indexOf("scene.unavailable(this.level, key);", nullTask)
                < manager.indexOf("this.buildResults.add(ChunkJobResult.successfully(empty))", nullTask),
                "synthetic empty task classified UNKNOWN before enqueue");
        check(manager.contains("getChunk(x, z, ChunkStatus.FULL, false)"), "no chunk force-load introduced");
        String reload = Files.readString(Path.of("src/main/java/com/metallum/mixin/lighting/GeometryReflectionReloadMixin.java"));
        check(reload.contains("method = \"allChanged\"") && reload.contains("metallum$geometryMaterialsChanged"), "material-wide reload has hard epoch barrier");
    }
    private static void classifyRest(GeometryReflectionScene scene, Object world, long keep) {
        for (int z = -2; z < 2; z++) for (int y = -2; y < 2; y++) for (int x = -2; x < 2; x++) {
            long key = SectionPos.asLong(x, y, z);
            if (key != keep) scene.unavailable(world, key);
        }
    }
    private static GeometryReflectionScene.Snapshot awaitUpload(GeometryReflectionScene scene) throws Exception {
        try {
            await(() -> scene.uploadable() != null && scene.uploadable().generation() == scene.generation(),
                    "current settled worker publication");
        } catch (AssertionError failure) {
            throw new AssertionError("current settled worker publication: status=" + scene.status()
                    + " transition=" + scene.transitionTelemetry() + " generation=" + scene.generation()
                    + " ready=" + (scene.ready() == null ? "null" : scene.ready().generation())
                    + " uploadable=" + (scene.uploadable() == null ? "null" : scene.uploadable().generation()), failure);
        }
        return scene.uploadable();
    }
    private static GeometryReflectionScene.Snapshot present(GeometryReflectionScene scene) throws Exception {
        clock.addAndGet(GeometryReflectionScene.MIN_TRANSITION_PUBLISH_INTERVAL_NANOS);
        var snapshot = awaitUpload(scene); check(scene.acknowledgePresentation(snapshot), "coherent GPU acknowledgment"); return snapshot;
    }
    private static GeometryReflectionScene.Candidate candidate(GeometryReflectionScene.Stamp stamp, GeometryReflectionScene.Lease lease) {
        float[] tri = new float[36]; tri[4] = 1; tri[9] = 1;
        return new GeometryReflectionScene.Candidate(stamp, new float[][] {tri}, true, lease);
    }
    private static void publishAuthorizedEmpty(GeometryReflectionScene scene, Object world, long key) {
        var output = beginAuthorizedEmpty(scene, world, key);
        scene.publish(new GeometryReflectionScene.Candidate(output, new float[0][], true, null), output.sectionOwner(),
                scene.ordinaryTaskOutputCurrent(output, output.sectionOwner()));
    }
    private static GeometryReflectionScene.Stamp beginAuthorizedEmpty(GeometryReflectionScene scene, Object world, long key) {
        Object manager = new Object(), owner = new Object(), task = new Object();
        GeometryReflectionScene.Stamp output;
        try (var scope = GeometryReflectionOrdinaryTaskScope.enter(manager, world)) {
            var raw = scene.beginOrdinarySodiumTask(world, manager, key, owner, task, owner, key,
                    GeometryReflectionOrdinaryTaskScope.current(manager, world), true, true);
            check(raw != null && raw.sourceIdentity() instanceof GeometryReflectionOrdinaryTaskReceipt.BoundTaskAuthority,
                    "mutated known source obtains an exact ordinary task receipt in the overlapping transition"
                            + " raw=" + (raw == null ? "null" : raw.sourceIdentity())
                            + " sourceEpoch=" + (raw == null ? -1 : raw.sourceEpoch())
                            + " transition=" + scene.transitionTelemetry());
            output = scene.bindOrdinaryTaskStamp(raw, task, owner, key);
        }
        check(output != null && scene.ordinaryTaskOutputCurrent(output, owner),
                "ordinary empty-source result retains exact owner/key/world/epoch authority after task completion");
        return output;
    }
    private static float[][] farQuad() {
        float[][] triangles = {new float[36], new float[36]};
        float[][] points = {{8,4,8},{8,4,10},{8,6,10},{8,6,8}};
        int[][] corners = {{0,1,2},{0,2,3}};
        for (int t=0;t<2;t++) for (int c=0;c<3;c++) {
            int point=corners[t][c], at=c*12;
            triangles[t][at]=points[point][0]; triangles[t][at+1]=points[point][1];
            triangles[t][at+2]=points[point][2]; triangles[t][at+3]=1;
        }
        return triangles;
    }
    private static void await(BooleanSupplier condition, String message) throws Exception {
        long end = System.nanoTime() + 10_000_000_000L;
        while (!condition.getAsBoolean() && System.nanoTime() - end < 0) Thread.sleep(1);
        check(condition.getAsBoolean(), message);
    }
    private static void check(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
