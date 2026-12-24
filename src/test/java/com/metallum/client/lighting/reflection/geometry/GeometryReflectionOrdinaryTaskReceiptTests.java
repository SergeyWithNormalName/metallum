package com.metallum.client.lighting.reflection.geometry;

import net.minecraft.core.SectionPos;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/** CPU-only tests for the exact ordinary Sodium task receipt and fail-closed barriers. */
public final class GeometryReflectionOrdinaryTaskReceiptTests {
    private record HardState(long floor, long revision, GeometryReflectionScene.HardInvalidationReason reason) {}
    private static final GeometryReflectionScene scene = GeometryReflectionScene.global();
    private static final AtomicLong clock = new AtomicLong(50_000_000L);
    private static final Object world = new Object();
    private static final Object owner = new Object();
    private static final long key = SectionPos.asLong(0, 0, 0);
    private static final long neighbor = SectionPos.asLong(1, 0, 0);
    private static final long unaffected = SectionPos.asLong(-2, -2, -2);

    public static void main(String[] args) throws Exception {
        check(GeometryReflectionRuntime.layoutEnabled(), "fresh geometry opt-in JVM required");
        scene.nanoTime = clock::get;
        receiptMismatchAndOneUseContracts();
        explicitUpdateChunksScopeIsReentrantAndInstanceBound();
        exactWorldDispatchTokenIsOneUseAndCellBound();
        exactOrdinaryReplacementIsLocal();
        unchangedOrdinaryRebuildRetainsAcceptedGeometry();
        lightingRefreshKeepsCurrentCoverage();
        delayedPreviousOwnerRetirementKeepsCurrentCoverage();
        preStartCancellationExpiresWithoutRevokingCoverage();
        budgetAdmissionKeepsActiveCells();
        primaryOrdinaryCaptureReceivesExactOwnerProof();
        exactPreloadTaskReceiptPreservesUnchangedOwnerSource();
        verifiedBudgetRecaptureAndDirtyMutationIntervals();
        unknownOrdinaryPayloadMasksPriorCoverage();
        outOfOrderOrdinaryCompletionCannotReplaceNewerTask();
        confirmedDeletionAndUnloadRevokeCoverage();
        ordinaryRebuildsSurviveSustainedMotion();
        nestedSubmitTasksKeepSeparateReceiptsAndCancelLocally();
        cancelledTaskLeavesOnlyLocalUnknownCoverage();
        invalidTaskPathsKeepHardBarrier();
        sourceContracts();
        scene.suspend();
        scene.nanoTime = System::nanoTime;
        System.out.println("GEOMETRY_REFLECTION_ORDINARY_TASK_RECEIPT PASS typed/world/atlas/key/owner/epoch/reuse/cancel/scope/primary/unknown/local-halo");
    }

    private static void receiptMismatchAndOneUseContracts() {
        Object receiptWorld = new Object(), owner = new Object(), task = new Object();
        long atlas = 7L, section = 123L, epoch = 11L, presentation = 21L, floor = 9L;
        var valid = issue(receiptWorld, atlas, section, owner, task, epoch, presentation, floor);
        var authority = valid.consume(receiptWorld, atlas, section, owner, task, epoch, presentation, floor);
        check(authority != null, "exact receipt consumes once");
        check(valid.consume(receiptWorld, atlas, section, owner, task, epoch, presentation, floor) == null,
                "a consumed receipt cannot be replayed");

        checkMismatch(receiptWorld, owner, task, atlas + 1, section, epoch, presentation, floor, "atlas");
        checkMismatch(receiptWorld, owner, task, atlas, section + 1, epoch, presentation, floor, "key");
        checkMismatch(receiptWorld, owner, task, atlas, section, epoch + 1, presentation, floor, "source epoch");
        checkMismatch(receiptWorld, owner, task, atlas, section, epoch, presentation + 1, floor, "presentation");
        checkMismatch(receiptWorld, owner, task, atlas, section, epoch, presentation, floor + 1, "hard floor");
        checkMismatch(receiptWorld, owner, task, atlas, section, epoch, presentation, floor, "world", new Object(), owner, task);
        checkMismatch(receiptWorld, owner, task, atlas, section, epoch, presentation, floor, "owner", receiptWorld, new Object(), task);
        checkMismatch(receiptWorld, owner, task, atlas, section, epoch, presentation, floor, "task", receiptWorld, owner, new Object());

        var cancelled = issue(receiptWorld, atlas, section, owner, task, epoch, presentation, floor);
        check(cancelled.cancel(), "unconsumed task receipt can be cancelled");
        check(cancelled.consume(receiptWorld, atlas, section, owner, task, epoch, presentation, floor) == null,
                "cancelled receipt cannot authorize a later task");
        check(!cancelled.cancel(), "cancellation is terminal and idempotently rejected");
    }

    private static GeometryReflectionOrdinaryTaskReceipt issue(Object receiptWorld, long atlas,
            long section, Object owner, Object task, long epoch, long presentation, long floor) {
        var receipt = GeometryReflectionOrdinaryTaskReceipt.issue(receiptWorld, atlas, section,
                owner, task, epoch, presentation, floor);
        check(receipt != null, "well-formed receipt issues");
        return receipt;
    }

    private static void checkMismatch(Object expectedWorld, Object expectedOwner, Object expectedTask,
            long atlas, long key, long epoch, long presentation, long floor, String name) {
        checkMismatch(expectedWorld, expectedOwner, expectedTask, atlas, key, epoch, presentation, floor,
                name, expectedWorld, expectedOwner, expectedTask);
    }

    private static void checkMismatch(Object expectedWorld, Object expectedOwner, Object expectedTask,
            long atlas, long key, long epoch, long presentation, long floor, String name,
            Object candidateWorld, Object candidateOwner, Object candidateTask) {
        var receipt = issue(expectedWorld, 7L, 123L, expectedOwner, expectedTask, 11L, 21L, 9L);
        var authority = receipt.consume(candidateWorld, atlas, key, candidateOwner, candidateTask,
                epoch, presentation, floor);
        check(authority == null, name + " mismatch rejects the receipt");
        check(receipt.consume(expectedWorld, 7L, 123L, expectedOwner, expectedTask,
                        11L, 21L, 9L) == null,
                name + " mismatch consumes the token and cannot be retried");
    }

    private static void exactOrdinaryReplacementIsLocal() throws Exception {
        var base = reset();
        var hard = hardState(base.generation());
        scene.invalidateSections(world, 0, 0, 0, 1, 0, 0);
        Object manager = new Object(), owner = new Object(), task = new Object();
        GeometryReflectionScene.Stamp stamp;
        try (var updateChunks = GeometryReflectionOrdinaryTaskScope.enter(manager, world)) {
            var permit = GeometryReflectionOrdinaryTaskScope.current(manager, world);
            var rawStamp = scene.beginOrdinarySodiumTask(world, manager, key, owner, task,
                    owner, key, permit, true, true);
            check(rawStamp != null && rawStamp.sourceIdentity() instanceof GeometryReflectionOrdinaryTaskReceipt.BoundTaskAuthority,
                    "exact task inside updateChunks scope receives a typed task binding");
            stamp = scene.bindOrdinaryTaskStamp(rawStamp, task, owner, key);
            check(stamp != null && !scene.hasOrdinaryTaskOutputAuthority(rawStamp)
                            && scene.hasOrdinaryTaskOutputAuthority(stamp),
                    "only the exact task setter detaches the task reference for output lifetime");
        }
        check(scene.ordinaryTaskOutputCurrent(stamp, owner), "owner/key/world/atlas/epoch proof stays current after scope closes");
        scene.publish(candidate(stamp), owner, scene.ordinaryTaskOutputCurrent(stamp, owner));
        check(scene.presentationValid(base.generation()), "local replacement retains the old ACKed packet until handoff completes");
        clock.addAndGet(GeometryReflectionScene.MIN_TRANSITION_PUBLISH_INTERVAL_NANOS);
        long waitForIncomplete = System.nanoTime() + 250_000_000L;
        while (System.nanoTime() < waitForIncomplete) {
            var partial = scene.uploadable();
            check(partial == null || partial.generation() != scene.generation(),
                    "the separately invalidated neighbor must not be hidden by an incomplete replacement");
            check(scene.presentationValid(base.generation()), "the last ACK remains visible until all old coverage is rebuilt");
            Thread.sleep(1L);
        }
        Object neighborOwner = new Object(), neighborTask = new Object();
        GeometryReflectionScene.Stamp neighborStamp;
        try (var updateChunks = GeometryReflectionOrdinaryTaskScope.enter(manager, world)) {
            var permit = GeometryReflectionOrdinaryTaskScope.current(manager, world);
            var raw = scene.beginOrdinarySodiumTask(world, manager, neighbor, neighborOwner, neighborTask,
                    neighborOwner, neighbor, permit, true, true);
            neighborStamp = scene.bindOrdinaryTaskStamp(raw, neighborTask, neighborOwner, neighbor);
        }
        check(neighborStamp != null && scene.ordinaryTaskOutputCurrent(neighborStamp, neighborOwner),
                "neighbor rebuild requires its own exact task and owner proof");
        scene.publish(new GeometryReflectionScene.Candidate(neighborStamp, new float[0][], true, null),
                neighborOwner, scene.ordinaryTaskOutputCurrent(neighborStamp, neighborOwner));
        var next = present();
        var after = hardState(next.generation());
        check(scene.presentationValid(next.generation()), "replacement ACK is valid after handoff completes");
        check(after.floor() == hard.floor() && after.revision() == hard.revision(),
                "verified ordinary task does not advance the global hard floor");
        check(known(next, key) && known(next, neighbor) && known(next, unaffected),
                "both exact rebuilt sources and distant coverage survive the atomic handoff"
                        + " key=" + known(next, key) + " neighbor=" + known(next, neighbor)
                        + " distant=" + known(next, unaffected)
                        + " origin=" + next.targetOriginX() + "," + next.targetOriginY()
                        + "," + next.targetOriginZ());
    }
    private static void cancelledTaskLeavesOnlyLocalUnknownCoverage() throws Exception {
        var base = reset();
        var hard = hardState(base.generation());
        scene.invalidateSections(world, 0, 0, 0, 1, 0, 0);
        Object manager = new Object(), owner = new Object(), task = new Object();
        GeometryReflectionScene.Stamp stamp;
        try (var updateChunks = GeometryReflectionOrdinaryTaskScope.enter(manager, world)) {
            var permit = GeometryReflectionOrdinaryTaskScope.current(manager, world);
            var rawStamp = scene.beginOrdinarySodiumTask(world, manager, key, owner, task,
                    owner, key, permit, true, true);
            stamp = scene.bindOrdinaryTaskStamp(rawStamp, task, owner, key);
            check(stamp != null, "exact task inside scope receives a bound stamp");
        }
        scene.discard(stamp);
        assertIncompleteRetained(base, "cancelled ordinary task");
        var after = hardState(base.generation());
        check(after.floor() == hard.floor() && after.revision() == hard.revision(),
                "cancelling a previously proven task does not create a global blackout");
        check(!scene.ordinaryTaskStampCurrent(stamp, owner, key),
                "a cancelled task cannot recertify its source");
    }

    private static void unchangedOrdinaryRebuildRetainsAcceptedGeometry() throws Exception {
        var base = resetOwnedSource();
        long generation = scene.generation();
        Object manager = new Object(), task = new Object();
        GeometryReflectionScene.Stamp output;
        try (var updateChunks = GeometryReflectionOrdinaryTaskScope.enter(manager, world)) {
            scene.scheduled(world, key, manager);
            var permit = GeometryReflectionOrdinaryTaskScope.current(manager, world);
            var raw = scene.beginOrdinarySodiumTask(world, manager, key, owner, task,
                    owner, key, permit, true, true);
            check(raw != null && raw.sourceIdentity() instanceof GeometryReflectionOrdinaryTaskReceipt.BoundTaskAuthority,
                    "exact scoped rebuild of the retained owner may prepare while the accepted source stays live");
            output = scene.bindOrdinaryTaskStamp(raw, task, owner, key);
        }
        check(scene.ordinaryTaskOutputCurrent(output, owner)
                        && scene.presentationValid(base.generation()) && known(base, key),
                "preparation leaves the old accepted geometry and coverage valid"
                        + " outputCurrent=" + scene.ordinaryTaskOutputCurrent(output, owner)
                        + " presentationValid=" + scene.presentationValid(base.generation())
                        + " baseKnown=" + known(base, key)
                        + " baseGeneration=" + base.generation() + " currentGeneration=" + scene.generation()
                        + " transition=" + scene.transitionTelemetry());
        scene.publish(candidate(output), owner, scene.ordinaryTaskOutputCurrent(output, owner));
        check(scene.generation() == generation && scene.presentationValid(base.generation()) && known(base, key),
                "same triangle/provenance payload is acknowledged as content-equivalent without source epoch or coverage reset");
        System.out.println("GEOMETRY_REFLECTION_TWO_PHASE PASS unchanged-rebuild=retained");
    }

    private static void lightingRefreshKeepsCurrentCoverage() throws Exception {
        var base = resetOwnedSource();
        long originalTask = cellTask(base, key), originalEpoch = cellEpoch(base, key);
        Object manager = new Object(), task = new Object();
        GeometryReflectionScene.Stamp output;
        try (var scope = GeometryReflectionOrdinaryTaskScope.enter(manager, world)) {
            var stamp = scene.beginOrdinarySodiumTask(world, manager, key, owner, task,
                    owner, key, GeometryReflectionOrdinaryTaskScope.current(manager, world), true, true);
            output = scene.bindOrdinaryTaskStamp(stamp, task, owner, key);
        }
        var refreshed = candidate(output);
        refreshed.triangles()[0][14] = 0.75f;
        refreshed.triangles()[0][24] = 0.5f;
        refreshed = new GeometryReflectionScene.Candidate(output, refreshed.triangles(), true, null);
        check(GeometryReflectionScene.sameTerrainIntersections(candidate(output), refreshed),
                "baked light and RGB tint leave the same intersection and alpha test");
        scene.publish(refreshed, owner, scene.ordinaryTaskOutputCurrent(output, owner));
        check(scene.sourceCellProofCurrent(key, originalTask, originalEpoch)
                        && scene.presentationValid(base.generation()),
                "lighting refresh keeps the existing geometry certified while new shading builds");
        var after = present();
        check(known(after, key) && cellEpoch(after, key) == originalEpoch
                        && !base.sourceGeometrySha256().equals(after.sourceGeometrySha256()),
                "refreshed shading reaches the GPU packet without a coverage or source epoch change");

        var changed = candidate(output);
        changed.triangles()[0][12] += 0.125f;
        check(!GeometryReflectionScene.sameTerrainIntersections(refreshed, changed),
                "UV changes can change cutout coverage and must revoke the previous proof");
        changed = candidate(output);
        changed.triangles()[0][35] = 16f;
        check(!GeometryReflectionScene.sameTerrainIntersections(refreshed, changed),
                "source flags can change visible faces and must revoke the previous proof");
    }

    private static void delayedPreviousOwnerRetirementKeepsCurrentCoverage() throws Exception {
        var base = resetOwnedSource();
        scene.remove(world, key, new Object());
        check(scene.sourceCellProofCurrent(key, cellTask(base, key), cellEpoch(base, key)),
                "a late removal from a prior section owner cannot retire the current source");
        scene.remove(world, key, owner);
        check(!scene.sourceCellProofCurrent(key, cellTask(base, key), cellEpoch(base, key)),
                "the current owner's retirement revokes its geometry");
    }

    private static void preStartCancellationExpiresWithoutRevokingCoverage() throws Exception {
        var base = resetOwnedSource();
        Object manager = new Object(), task = new Object();
        GeometryReflectionScene.Stamp output;
        try (var scope = GeometryReflectionOrdinaryTaskScope.enter(manager, world)) {
            var stamp = scene.beginOrdinarySodiumTask(world, manager, key, owner, task,
                    owner, key, GeometryReflectionOrdinaryTaskScope.current(manager, world), true, true);
            output = scene.bindOrdinaryTaskStamp(stamp, task, owner, key);
        }
        check(scene.ordinaryTaskStampCurrent(output, owner, key), "queued source job initially owns its task");
        clock.addAndGet(GeometryReflectionScene.SOURCE_TIMEOUT_NANOS);
        scene.preloadKeys(4);
        check(!scene.ordinaryTaskStampCurrent(output, owner, key)
                        && scene.sourceCellProofCurrent(key, cellTask(base, key), cellEpoch(base, key)),
                "cancellation before execute relinquishes the queue entry without losing resident geometry");
    }

    private static void budgetAdmissionKeepsActiveCells() {
        long distant = SectionPos.asLong(7, 0, 0);
        long recyclable = SectionPos.asLong(6, 0, 0);
        var residents = List.of(new GeometryReflectionScene.BudgetCell(distant, 10, true),
                new GeometryReflectionScene.BudgetCell(recyclable, 5, false));
        check(GeometryReflectionScene.planNearPriorityEvictions(residents, key, 6, 15, -4, -2, -4) == null,
                "failed admission does not evict any accepted active cell");
        check(GeometryReflectionScene.planNearPriorityEvictions(residents, key, 5, 15, -4, -2, -4)
                        .equals(List.of(recyclable)),
                "admission may recycle an unprotected retained cell");
    }

    private static void primaryOrdinaryCaptureReceivesExactOwnerProof() throws Exception {
        var base = reset();
        var hard = hardState(base.generation());
        Object manager = new Object(), firstTask = new Object();
        GeometryReflectionScene.Stamp first;
        try (var updateChunks = GeometryReflectionOrdinaryTaskScope.enter(manager, world)) {
            var permit = GeometryReflectionOrdinaryTaskScope.current(manager, world);
            var raw = scene.beginOrdinarySodiumTask(world, manager, key, owner, firstTask,
                    owner, key, permit, true, true);
            check(raw != null && raw.sourceIdentity() instanceof GeometryReflectionOrdinaryTaskReceipt.BoundTaskAuthority,
                    "primary ordinary capture receives an exact task/world/atlas/key/owner/epoch receipt");
            first = scene.bindOrdinaryTaskStamp(raw, firstTask, owner, key);
        }
        check(first != null && scene.ordinaryTaskOutputCurrent(first, owner)
                        && scene.presentationValid(base.generation()) && known(base, key),
                "owner proof survives scope exit without revoking the acknowledged primary packet");
        scene.publish(candidate(first), owner, scene.ordinaryTaskOutputCurrent(first, owner));
        var captured = present();
        var afterCapture = hardState(captured.generation());
        check(afterCapture.floor() == hard.floor() && afterCapture.revision() == hard.revision(),
                "initial source capture does not advance the world/epoch hard barrier");
        check(scene.presentationValid(captured.generation()) && known(captured, key)
                        && captured.outputTriangles() == 1,
                "primary source geometry replaces the safe prior packet and becomes known");

        long generation = scene.generation();
        Object repeatTask = new Object();
        GeometryReflectionScene.Stamp repeated;
        try (var updateChunks = GeometryReflectionOrdinaryTaskScope.enter(manager, world)) {
            scene.scheduled(world, key, manager);
            var permit = GeometryReflectionOrdinaryTaskScope.current(manager, world);
            var raw = scene.beginOrdinarySodiumTask(world, manager, key, owner, repeatTask,
                    owner, key, permit, true, true);
            check(raw != null && raw.sourceIdentity() instanceof GeometryReflectionOrdinaryTaskReceipt.BoundTaskAuthority,
                    "repeated task receives a fresh one-use receipt for its exact owner and task");
            repeated = scene.bindOrdinaryTaskStamp(raw, repeatTask, owner, key);
        }
        check(scene.ordinaryTaskOutputCurrent(repeated, owner)
                        && scene.presentationValid(captured.generation()) && known(captured, key),
                "rebuild preparation retains the previously accepted owner-bound geometry");
        scene.publish(candidate(repeated), owner, scene.ordinaryTaskOutputCurrent(repeated, owner));
        check(scene.generation() == generation && scene.presentationValid(captured.generation())
                        && known(captured, key),
                "same-owner same-signature rebuild keeps coverage and generation stable");
        System.out.println("GEOMETRY_REFLECTION_TWO_PHASE PASS primary-capture=owner-bound repeat=content-stable");
    }

    private static void exactPreloadTaskReceiptPreservesUnchangedOwnerSource() throws Exception {
        var base = resetOwnedSource();
        long originalEpoch = cellEpoch(base, key);
        long originalGeneration = scene.generation();
        Object manager = new Object(), task = new Object();
        GeometryReflectionScene.Stamp output;
        try (var preparation = scene.prepareReadOnly(world, key, manager)) {
            var raw = scene.beginOrdinarySodiumTask(world, manager, key, owner, task, owner, key,
                    null, true, true);
            check(raw != null && raw.sourceIdentity() instanceof GeometryReflectionOrdinaryTaskReceipt.BoundTaskAuthority,
                    "exact non-null preload task receives a receipt outside updateChunks");
            output = scene.bindOrdinaryTaskStamp(raw, task, owner, key);
            check(output != null && output.sourceEpoch() == originalEpoch,
                    "read-only preparation does not advance the source epoch");
            check(scene.presentationValid(base.generation()) && known(base, key),
                    "pending preloader task leaves its old acknowledged source eligible");
        }
        check(scene.ordinaryTaskOutputCurrent(output, owner), "preload receipt survives scope close for its exact live task");
        scene.publish(candidate(output), owner, scene.ordinaryTaskOutputCurrent(output, owner));
        check(scene.generation() == originalGeneration && scene.presentationValid(base.generation()) && known(base, key),
                "same-owner same-signature preload confirms current content without epoch or coverage reset");
    }

    private static void verifiedBudgetRecaptureAndDirtyMutationIntervals() throws Exception {
        var base = resetOwnedSource();
        long originalTask = cellTask(base, key), originalEpoch = cellEpoch(base, key);
        Object manager = new Object(), physicalSource = new Object();
        GeometryReflectionScene.Stamp pending;
        try (var preparation = scene.prepareReadOnly(world, key, manager, owner, physicalSource)) {
            scene.scheduled(world, key, manager);
            preparation.queued(owner, physicalSource);
        }
        check(scene.queuedPreparation(world, key, owner),
                "only the verified current section and physical source queue a delayed budget recapture");
        pending = scene.begin(world, key, owner, physicalSource);
        check(pending != null && pending.sectionOwner() == owner
                        && scene.sourceCellProofCurrent(key, originalTask, originalEpoch)
                        && scene.presentationValid(base.generation()) && known(base, key),
                "old solid remains visible and source-current from recapture begin until completion");
        scene.publish(candidate(pending), owner, true);
        check(scene.presentationValid(base.generation()) && known(base, key)
                        && scene.sourceCellProofCurrent(key, originalTask, originalEpoch),
                "same owner/content completion keeps the old solid certificate current");

        base = resetOwnedSource();
        originalTask = cellTask(base, key);
        originalEpoch = cellEpoch(base, key);
        manager = new Object(); physicalSource = new Object();
        try (var preparation = scene.prepareReadOnly(world, key, manager, owner, physicalSource)) {
            scene.scheduled(world, key, manager);
            preparation.queued(owner, physicalSource);
        }
        pending = scene.begin(world, key, owner, physicalSource);
        check(pending != null && scene.sourceCellProofCurrent(key, originalTask, originalEpoch),
                "mutation race starts from an exact pending recapture");
        scene.invalidateBlockMutation(world, key);
        var guard = scene.regionalProtection(base.generation());
        check(!scene.sourceCellProofCurrent(key, originalTask, originalEpoch)
                        && !scene.queuedPreparation(world, key, owner)
                        && guard != null && guard.displayOnlyStale(),
                "real block edit revokes the queued proof and marks the retained packet display-only");
        scene.publish(candidate(pending), owner, true);
        check(!scene.sourceCellProofCurrent(key, originalTask, originalEpoch),
                "stale pre-edit completion cannot restore the previous solid proof");

        base = resetOwnedSource();
        var adjacentOwner = new Object();
        base = seedOwnedSourceAt(neighbor, adjacentOwner, false);
        long centerTask = cellTask(base, key), centerEpoch = cellEpoch(base, key);
        long adjacentTask = cellTask(base, neighbor), adjacentEpoch = cellEpoch(base, neighbor);
        scene.invalidateMeshInputMutation(world, neighbor);
        check(scene.sourceCellProofCurrent(key, centerTask, centerEpoch)
                        && !scene.sourceCellProofCurrent(neighbor, adjacentTask, adjacentEpoch),
                "forwarded adjacent-section mesh dirty guards that neighbor while preserving the center");

        base = resetOwnedSource();
        originalTask = cellTask(base, key);
        originalEpoch = cellEpoch(base, key);
        scene.invalidateMeshInputMutation(world, key); // shared LevelExtractor route for light/model payload dirties
        check(!scene.sourceCellProofCurrent(key, originalTask, originalEpoch),
                "forwarded light/model payload dirties revoke the same mesh-input proof immediately");

        base = resetOwnedSource();
        originalTask = cellTask(base, key);
        originalEpoch = cellEpoch(base, key);
        manager = new Object();
        scene.invalidateMeshInputMutation(world, key);
        try (var dispatch = GeometryReflectionWorldDispatchScope.enter(manager, world, key)) {
            scene.scheduled(world, key, manager);
        }
        check(!scene.sourceCellProofCurrent(key, originalTask, originalEpoch),
                "the one-use world-forwarder token suppresses only a duplicate after dirty invalidation");

        base = resetOwnedSource();
        originalTask = cellTask(base, key);
        originalEpoch = cellEpoch(base, key);
        Object staleOwner = new Object(); manager = new Object(); physicalSource = new Object();
        try (var preparation = scene.prepareReadOnly(world, key, manager, staleOwner, physicalSource)) {
            scene.scheduled(world, key, manager);
            preparation.queued(staleOwner, physicalSource);
        }
        check(!scene.queuedPreparation(world, key, staleOwner)
                        && !scene.sourceCellProofCurrent(key, originalTask, originalEpoch),
                "a replaced section owner cannot receive read-only recapture authority");

        base = resetOwnedSource();
        Object task = new Object(), actualTaskOwner = new Object();
        long staleTask = cellTask(base, key), staleEpoch = cellEpoch(base, key);
        manager = new Object();
        try (var updateChunks = GeometryReflectionOrdinaryTaskScope.enter(manager, world)) {
            var permit = GeometryReflectionOrdinaryTaskScope.current(manager, world);
            var rejected = scene.beginOrdinarySodiumTask(world, manager, key, owner, task,
                    actualTaskOwner, key, permit, true, true);
            check(rejected == null || !(rejected.sourceIdentity()
                            instanceof GeometryReflectionOrdinaryTaskReceipt.BoundTaskAuthority),
                    "a task whose live owner differs from the source section never receives a retention receipt");
        }
        check(!scene.sourceCellProofCurrent(key, staleTask, staleEpoch),
                "stale-owner task admission remains fail-closed");
    }

    private static void unknownOrdinaryPayloadMasksPriorCoverage() throws Exception {
        var base = resetOwnedBoundarySource();
        var hard = hardState(base.generation());
        Object manager = new Object(), task = new Object();
        GeometryReflectionScene.Stamp output;
        try (var updateChunks = GeometryReflectionOrdinaryTaskScope.enter(manager, world)) {
            var permit = GeometryReflectionOrdinaryTaskScope.current(manager, world);
            var raw = scene.beginOrdinarySodiumTask(world, manager, key, owner, task,
                    owner, key, permit, true, true);
            output = scene.bindOrdinaryTaskStamp(raw, task, owner, key);
        }
        check(output != null && scene.ordinaryTaskOutputCurrent(output, owner),
                "UNKNOWN payload fixture retains the exact current task/owner/source proof");
        scene.publish(new GeometryReflectionScene.Candidate(output, new float[0][], false, null), owner,
                scene.ordinaryTaskOutputCurrent(output, owner));
        assertIncompleteRetained(base, "UNKNOWN ordinary output");
        var after = hardState(base.generation());
        check(after.floor() == hard.floor() && after.revision() == hard.revision(),
                "UNKNOWN ordinary output is localized without advancing the global hard floor");
        check(!scene.sourceCellProofCurrent(key, cellTask(base, key), cellEpoch(base, key)),
                "UNKNOWN output cannot retain current authority for the old source");
        System.out.println("GEOMETRY_REFLECTION_TWO_PHASE PASS unknown-output=display-only");
    }

    private static void outOfOrderOrdinaryCompletionCannotReplaceNewerTask() throws Exception {
        var base = resetOwnedSource();
        long generation = scene.generation();
        Object manager = new Object(), firstTask = new Object(), secondTask = new Object();
        GeometryReflectionScene.Stamp first, second;
        try (var updateChunks = GeometryReflectionOrdinaryTaskScope.enter(manager, world)) {
            var permit = GeometryReflectionOrdinaryTaskScope.current(manager, world);
            var firstRaw = scene.beginOrdinarySodiumTask(world, manager, key, owner, firstTask,
                    owner, key, permit, true, true);
            first = scene.bindOrdinaryTaskStamp(firstRaw, firstTask, owner, key);
            var secondRaw = scene.beginOrdinarySodiumTask(world, manager, key, owner, secondTask,
                    owner, key, permit, true, true);
            second = scene.bindOrdinaryTaskStamp(secondRaw, secondTask, owner, key);
        }
        check(!scene.ordinaryTaskOutputCurrent(first, owner)
                        && scene.ordinaryTaskOutputCurrent(second, owner),
                "only the newest exact task retains output authority");
        scene.publish(candidate(first), owner, false);
        check(scene.generation() == generation && scene.presentationValid(base.generation()) && known(base, key),
                "out-of-order result is released without evicting the retained source");
        scene.publish(candidate(second), owner, true);
        check(scene.generation() == generation && scene.presentationValid(base.generation()) && known(base, key),
                "newest matching result confirms the unchanged source without a coverage handoff");
        System.out.println("GEOMETRY_REFLECTION_TWO_PHASE PASS out-of-order=contained");
    }

    private static void confirmedDeletionAndUnloadRevokeCoverage() throws Exception {
        var base = resetOwnedBoundarySource();
        scene.invalidate(world, key);
        assertIncompleteRetained(base, "confirmed deletion");
        check(!scene.sourceCellProofCurrent(key, cellTask(base, key), cellEpoch(base, key)),
                "deletion revokes old source authority");

        base = resetOwnedBoundarySource();
        scene.unloadColumn(world, SectionPos.x(key), SectionPos.z(key));
        assertIncompleteRetained(base, "chunk unload");
        check(!scene.sourceCellProofCurrent(key, cellTask(base, key), cellEpoch(base, key)),
                "unload revokes old source authority");
        System.out.println("GEOMETRY_REFLECTION_TWO_PHASE PASS deletion=display-only unload=display-only");
    }

    private static void assertIncompleteRetained(GeometryReflectionScene.Snapshot base, String label) throws Exception {
        clock.addAndGet(GeometryReflectionScene.MIN_TRANSITION_PUBLISH_INTERVAL_NANOS);
        long end = System.nanoTime() + 250_000_000L;
        do {
            var packet = scene.uploadable();
            check(packet == null || packet.generation() != scene.generation(), label + " cannot ACK incomplete current coverage");
            var protection = scene.regionalProtection(base.generation());
            check(scene.presentationValid(base.generation()) && protection != null && protection.displayOnlyStale(),
                    label + " keeps the old packet display-only");
            Thread.sleep(1L);
        } while (System.nanoTime() < end);
    }

    private static void ordinaryRebuildsSurviveSustainedMotion() throws Exception {
        var base = resetOwnedSource();
        for (int step = 0; step < 12; step++) {
            clock.addAndGet(300_000_000L);
            scene.camera(world, (step & 1) == 0 ? 16.0 : 0.0, 0.0, 0.0);
            base = present();
            check(scene.presentationValid(base.generation()) && known(base, key),
                    "same-epoch retained source remains known during sustained overlapping motion " + step);
        }
        check(clock.get() >= 5_000_000_000L,
                "motion scenario exceeds the former source-presentation timeout");
        System.out.println("GEOMETRY_REFLECTION_TWO_PHASE PASS sustained-overlap-motion=12");
    }
    private static void explicitUpdateChunksScopeIsReentrantAndInstanceBound() {
        Object manager = new Object(), otherManager = new Object();
        Object world = new Object(), otherWorld = new Object();
        GeometryReflectionOrdinaryTaskScope.Scope outerPermit;
        GeometryReflectionOrdinaryTaskScope.Scope nestedPermit;
        try (var outer = GeometryReflectionOrdinaryTaskScope.enter(manager, world)) {
            outerPermit = GeometryReflectionOrdinaryTaskScope.current(manager, world);
            check(outerPermit != null && outerPermit.isCurrentFor(manager, world),
                    "explicit Sodium dispatcher scope yields only its manager/world permit");
            check(GeometryReflectionOrdinaryTaskScope.current(otherManager, world) == null
                            && GeometryReflectionOrdinaryTaskScope.current(manager, otherWorld) == null,
                    "permit lookup rejects another manager or world");
            try (var nested = GeometryReflectionOrdinaryTaskScope.enter(manager, world)) {
                nestedPermit = GeometryReflectionOrdinaryTaskScope.current(manager, world);
                check(nestedPermit != null && nestedPermit != outerPermit
                                && nestedPermit.isCurrentFor(manager, world),
                        "nested updateChunks invocation pushes a distinct top permit");
                check(!outerPermit.isCurrentFor(manager, world),
                        "outer receipt scope cannot be borrowed while a nested invocation is active");
            }
            check(outerPermit.isCurrentFor(manager, world)
                            && !nestedPermit.isCurrentFor(manager, world),
                    "closing nested invocation restores only the outer scope");
        }
        check(GeometryReflectionOrdinaryTaskScope.current(manager, world) == null
                        && !outerPermit.isCurrentFor(manager, world)
                        && !nestedPermit.isCurrentFor(manager, world),
                "closed scopes cannot authorize later task creation");
        boolean threw = false;
        try (var exceptional = GeometryReflectionOrdinaryTaskScope.enter(manager, world)) {
            throw new IllegalStateException("simulated dispatcher exception");
        } catch (IllegalStateException expected) {
            threw = expected.getMessage().equals("simulated dispatcher exception");
        }
        check(threw && GeometryReflectionOrdinaryTaskScope.current(manager, world) == null,
                "try-with-resources clears the scope when the wrapped dispatcher throws");
    }

    private static void exactWorldDispatchTokenIsOneUseAndCellBound() {
        Object manager = new Object(), otherManager = new Object(), dispatchWorld = new Object();
        long dispatchKey = SectionPos.asLong(-3, 2, 4);
        try (var dispatch = GeometryReflectionWorldDispatchScope.enter(manager, dispatchWorld, dispatchKey)) {
            check(!GeometryReflectionWorldDispatchScope.consume(otherManager, dispatchWorld, dispatchKey),
                    "another manager cannot consume the forwarding token");
            check(!GeometryReflectionWorldDispatchScope.consume(manager, new Object(), dispatchKey),
                    "another world cannot consume the forwarding token");
            check(!GeometryReflectionWorldDispatchScope.consume(manager, dispatchWorld, dispatchKey + 1),
                    "another key cannot consume the forwarding token");
            check(GeometryReflectionWorldDispatchScope.consume(manager, dispatchWorld, dispatchKey),
                    "exact manager/world/key consumes the forwarding token");
            check(!GeometryReflectionWorldDispatchScope.consume(manager, dispatchWorld, dispatchKey),
                    "forwarding token cannot authorize a second manager dispatch");
        }
    }

    private static void nestedSubmitTasksKeepSeparateReceiptsAndCancelLocally() throws Exception {
        var base = reset();
        var hard = hardState(base.generation());
        scene.invalidateSections(world, 0, 0, 0, 1, 0, 0);
        Object manager = new Object(), ownerA = new Object(), ownerB = new Object();
        Object taskA = new Object(), taskB = new Object();
        GeometryReflectionScene.Stamp outputA;
        try (var updateChunks = GeometryReflectionOrdinaryTaskScope.enter(manager, world)) {
            var updateScope = GeometryReflectionOrdinaryTaskScope.current(manager, world);
            var rawA = scene.beginOrdinarySodiumTask(world, manager, key, ownerA, taskA,
                    ownerA, key, updateScope, true, true);
            outputA = scene.bindOrdinaryTaskStamp(rawA, taskA, ownerA, key);
            check(outputA != null && scene.ordinaryTaskOutputCurrent(outputA, ownerA),
                    "first nested submit binds only to its returned task and owner");

            // Sodium's inner and outer submitSectionTask calls share updateChunks, but each
            // createRebuildTask return must still mint a receipt for its own task and section.
            check(GeometryReflectionOrdinaryTaskScope.current(manager, world) == updateScope,
                    "nested submitSectionTask does not replace its updateChunks parent scope");
            var rawB = scene.beginOrdinarySodiumTask(world, manager, neighbor, ownerB, taskB,
                    ownerB, neighbor, updateScope, true, true);
            var outputB = scene.bindOrdinaryTaskStamp(rawB, taskB, ownerB, neighbor);
            check(outputB != null && scene.ordinaryTaskOutputCurrent(outputB, ownerB),
                    "second nested submit consumes its own task/section receipt");
            check(!scene.ordinaryTaskStampCurrent(outputB, ownerA, neighbor)
                            && !scene.ordinaryTaskStampCurrent(outputB, ownerB, key),
                    "second receipt rejects the sibling owner and section key");
            scene.discard(outputB);
            check(scene.ordinaryTaskStampCurrent(outputA, ownerA, key),
                    "canceling the second task cannot replace the first task's detached proof");
        }
        check(scene.ordinaryTaskStampCurrent(outputA, ownerA, key),
                "exact output receipt remains valid after updateChunks exits");
        assertIncompleteRetained(base, "nested pending and canceled tasks");
        var after = hardState(base.generation());
        check(after.floor() == hard.floor() && after.revision() == hard.revision(),
                "nested task cancellation preserves global world/atlas/epoch barriers");
        check(scene.ordinaryTaskStampCurrent(outputA, ownerA, key),
                "holding the old frame does not consume the remaining exact task receipt");
    }

    private static void invalidTaskPathsKeepHardBarrier() throws Exception {
        var base = reset();
        Object manager = new Object(), owner = new Object();
        scene.invalidateSections(world, 0, 0, 0, 0, 0, 0);
        var rejected = scene.beginOrdinarySodiumTask(world, manager, key, owner, new Object(), owner, key,
                null, true, true);
        check(rejected == null || !scene.hasOrdinaryTaskOutputAuthority(rejected),
                "missing explicit Sodium scope cannot mint output authority");
        assertIncompleteRetained(base, "missing Sodium scope after mutation");

        base = reset();
        scene.invalidateSections(world, 0, 0, 0, 0, 0, 0);
        try (var updateChunks = GeometryReflectionOrdinaryTaskScope.enter(manager, world)) {
            rejected = scene.beginOrdinarySodiumTask(world, manager, key, owner, new Object(), new Object(), key,
                    GeometryReflectionOrdinaryTaskScope.current(manager, world), true, true);
        }
        check(rejected == null || !scene.hasOrdinaryTaskOutputAuthority(rejected), "different owner cannot mint output authority");
        assertIncompleteRetained(base, "different task owner after mutation");

        base = reset();
        scene.invalidateSections(world, 0, 0, 0, 0, 0, 0);
        try (var updateChunks = GeometryReflectionOrdinaryTaskScope.enter(manager, world)) {
            rejected = scene.beginOrdinarySodiumTask(world, manager, key, owner, new Object(), owner, neighbor,
                    GeometryReflectionOrdinaryTaskScope.current(manager, world), true, true);
        }
        check(rejected == null || !scene.hasOrdinaryTaskOutputAuthority(rejected), "wrong context cannot mint output authority");
        assertIncompleteRetained(base, "wrong task context after mutation");

        base = reset();
        scene.invalidateSections(world, 0, 0, 0, 0, 0, 0);
        try (var updateChunks = GeometryReflectionOrdinaryTaskScope.enter(manager, world)) {
            rejected = scene.beginOrdinarySodiumTask(world, manager, key, owner, new Object(), owner, key,
                    GeometryReflectionOrdinaryTaskScope.current(manager, world), false, true);
        }
        check(rejected == null || !scene.hasOrdinaryTaskOutputAuthority(rejected), "non-live owner cannot mint output authority");
        assertIncompleteRetained(base, "non-live owner after mutation");

        base = reset();
        scene.begin(world, key, new Object(), null);
        check(!scene.presentationValid(base.generation()), "ordinary API without a typed receipt keeps the hard barrier");

        base = reset();
        scene.emptyStamp(world, key);
        check(!scene.presentationValid(base.generation()), "synthetic EMPTY remains fail-closed");

        base = reset();
        Object otherWorld = new Object();
        try (var updateChunks = GeometryReflectionOrdinaryTaskScope.enter(manager, world)) {
            scene.beginOrdinarySodiumTask(otherWorld, manager, key, owner, new Object(), owner, key,
                    GeometryReflectionOrdinaryTaskScope.current(manager, world), true, true);
        }
        check(!scene.presentationValid(base.generation()), "a permit from another world cannot authorize the task");
    }
    private static void sourceContracts() throws Exception {
        String manager = Files.readString(Path.of("src/main/java/com/metallum/client/compat/sodium/mixin/GeometryReflectionManagerMixin.java"));
        check(manager.contains("@WrapMethod") && manager.contains("updateChunks(Lnet/caffeinemc/mods/sodium/client/render/viewport/Viewport;Z)V")
                        && manager.contains("try (var scope = GeometryReflectionOrdinaryTaskScope.enter")
                        && manager.contains("original.call(viewport, blocking)")
                        && manager.contains("GeometryReflectionOrdinaryTaskScope.enter")
                        && manager.contains("GeometryReflectionOrdinaryTaskScope.current")
                        && manager.contains("scene.beginOrdinarySodiumTask")
                        && !manager.contains("isOrdinarySodiumTaskCallsite"),
                "task authority is scoped by the exact wrapped Sodium dispatcher, not StackWalker shape");
        check(manager.contains("task.getRenderSection()")
                        && manager.contains("metallum$geometryContextOriginKey()"),
                "the exact returned task transfers its owner and section identity into the receipt");
        check(manager.contains("GeometryReflectionScene.global().scheduled(this.level, SectionPos.asLong(x, y, z), (Object)this)"),
                "ordinary rebuild scheduling is classified with its exact manager scope");
        String dirty = Files.readString(Path.of("src/main/java/com/metallum/client/compat/sodium/mixin/GeometryReflectionDirtyMixin.java"));
        check(dirty.contains("invalidateMeshInputMutation") && dirty.contains("markMeshInputDirty")
                        && dirty.contains("SodiumRelightCauseTracker.classify(x, y, z) == SodiumRelightRebuildCause.LIGHT_ONLY")
                        && dirty.contains("if (!lightingOnly) GeometryReflectionScene.global().invalidateMeshInputMutation")
                        && dirty.indexOf("invalidateMeshInputMutation")
                        < dirty.indexOf("GeometryReflectionWorldDispatchScope.enter"),
                "forwarded section dirties keep the source proof only in the explicit light-update scope");
        String plugin = Files.readString(Path.of("src/main/java/com/metallum/mixin/MetallumMixinConfigPlugin.java"));
        int lightScopes = plugin.indexOf("SODIUM_LIGHT_DIRTY_SCOPE_MIXINS = Set.of(");
        int relightOracle = plugin.indexOf("SODIUM_RELIGHT_ORACLE_MIXINS = Set.of(");
        check(lightScopes >= 0 && relightOracle > lightScopes, "light scope producers have their own gate");
        String scopeMixins = plugin.substring(lightScopes, relightOracle);
        check(scopeMixins.contains("ClientChunkCacheRelightCauseMixin")
                        && scopeMixins.contains("ClientPacketListenerRelightCauseMixin")
                        && plugin.contains("if (SODIUM_LIGHT_DIRTY_SCOPE_MIXINS.contains(mixinClassName)) {")
                        && plugin.contains("return this.isDefaultGraphicsApi && FabricLoader.getInstance().isModLoaded(SODIUM_MOD_ID);"),
                "native Sodium uses the light update scopes without enabling the relight oracle");
        String giRecapture = Files.readString(Path.of("src/main/java/com/metallum/client/compat/sodium/mixin/gi/GiSemanticRenderSectionManagerMixin.java"));
        check(giRecapture.contains("controller.reflectionSourceCurrent(this.level, key, section, physical)")
                        && giRecapture.contains("scene.prepareReadOnly(")
                        && giRecapture.contains("this.level, key, (Object)this, section, physical")
                        && giRecapture.contains("preparation.queued(section, physical)")
                        && giRecapture.contains("No current physical+accepted-source proof"),
                "only current owner-bound GI budget recaptures use verified read-only admission");
        String reload = Files.readString(Path.of("src/main/java/com/metallum/mixin/lighting/GeometryReflectionReloadMixin.java"));
        check(!reload.contains("setSectionDirty") && reload.contains("onResourceManagerReload")
                        && reload.contains("allChanged"),
                "section scheduling is separated from strict material and atlas reload barriers");
        String blockChange = Files.readString(Path.of("src/main/java/com/metallum/mixin/lighting/ClientLevelAdvancedLightMixin.java"));
        check(blockChange.contains("if (!oldState.equals(newState))")
                        && blockChange.contains("GeometryReflectionScene.global().invalidateBlockMutation(level,"),
                "exact old/new block-state changes revoke source coverage even when advanced lights are disabled");
        String sceneSource = Files.readString(Path.of("src/main/java/com/metallum/client/lighting/reflection/geometry/GeometryReflectionScene.java"));
        check(sceneSource.contains("updateChunksScope.isCurrentFor(managerIdentity, identity)")
                        && sceneSource.contains("readOnlyPreparation(identity, key, managerIdentity)")
                        && sceneSource.contains("queued.sourceEpoch() == sourceEpoch")
                        && sceneSource.contains("queued.hardFloor() == hardFloor")
                        && !sceneSource.contains("isOrdinarySodiumTaskCallsite"),
                "ordinary/queued task admission checks exact dispatcher, source epoch, and hard floor");
        check(sceneSource.contains("metallum.geometry_reflection_task_callsite_debug")
                        && sceneSource.contains("if (!TASK_ONLY_CALLSITE_DIAGNOSTIC) return;")
                        && sceneSource.contains("GEOMETRY_REFLECTION_TASK_ONLY_CALLSITE")
                        && sceneSource.contains("terrainSchedulerClass")
                        && manager.contains("return RenderSectionManager.class;")
                        && sceneSource.contains("scheduleRebuild")
                        && sceneSource.contains("createRebuildTask"),
                "task-only epoch diagnosis is opt-in and identifies Sodium scheduler/caller frames");
        check(sceneSource.contains("boolean retainedSamePayload = retainedSameEpoch && candidate.valid()")
                        && sceneSource.contains("sourceEpochChangedSincePresented(world, stamp.key())")
                        && sceneSource.contains("SourceMutationCause.SOURCE_UNAVAILABLE"),
                "only exact same-owner known payload is retained; unknown output masks prior coverage locally");
        String task = Files.readString(Path.of("src/main/java/com/metallum/client/compat/sodium/mixin/GeometryReflectionTaskMixin.java"));
        check(task.contains("bindOrdinaryTaskStamp") && task.contains("ordinaryTaskStampCurrent"),
                "receipt binds on the exact returned task and is rechecked before worker capture");
        String output = Files.readString(Path.of("src/main/java/com/metallum/client/compat/sodium/mixin/GeometryReflectionOutputMixin.java"));
        check(output.contains("ordinaryTaskOutputCurrent") && output.contains("claimSyntheticEmptyOutput"),
                "output checks detached task proof and claims only the named synthetic null-task result");
        String upload = Files.readString(Path.of("src/main/java/com/metallum/client/compat/sodium/mixin/GeometryReflectionUploadMixin.java"));
        check(upload.contains("completeSyntheticEmptyOutput"), "synthetic EMPTY upload does not use generic invalidation");
    }
    private static GeometryReflectionScene.Snapshot reset() throws Exception {
        scene.suspend();
        scene.camera(world, 0, 0, 0);
        for (int z = -2; z < 2; z++) for (int y = -2; y < 2; y++) for (int x = -2; x < 2; x++)
            scene.knownEmpty(world, SectionPos.asLong(x, y, z));
        return present();
    }

    private static GeometryReflectionScene.Snapshot resetOwnedSource() throws Exception {
        return resetOwnedSource(false);
    }

    private static GeometryReflectionScene.Snapshot resetOwnedBoundarySource() throws Exception {
        return resetOwnedSource(true);
    }

    private static GeometryReflectionScene.Snapshot resetOwnedSource(boolean crossesBoundary) throws Exception {
        reset();
        // Seed the retained solid cell through the same exact owner-bound ordinary task
        // proof used by Sodium. A generic begin() has no section-owner authority and is
        // intentionally insufficient for the later unchanged-owner receipt test.
        scene.invalidate(world, key);
        Object manager = new Object(), task = new Object();
        GeometryReflectionScene.Stamp output;
        try (var updateChunks = GeometryReflectionOrdinaryTaskScope.enter(manager, world)) {
            var permit = GeometryReflectionOrdinaryTaskScope.current(manager, world);
            var raw = scene.beginOrdinarySodiumTask(world, manager, key, owner, task,
                    owner, key, permit, true, true);
            check(raw != null && raw.sourceIdentity() instanceof GeometryReflectionOrdinaryTaskReceipt.BoundTaskAuthority,
                    "changed source receives an exact owner-bound seed receipt");
            output = scene.bindOrdinaryTaskStamp(raw, task, owner, key);
        }
        check(output != null && scene.ordinaryTaskOutputCurrent(output, owner),
                "seed output retains its exact task/world/atlas/key/owner/epoch proof");
        scene.publish(crossesBoundary ? boundaryCandidate(output) : candidate(output), owner,
                scene.ordinaryTaskOutputCurrent(output, owner));
        var bridge = present();
        if (!bridge.overlapRebase() && bridge.outputTriangles() == 1 && known(bridge, key)) return bridge;
        // The first ACK may be a safe mask of the pre-edit AIR packet. Its accepted
        // source omission starts a full builder; wait for that current geometry before
        // using this fixture as the baseline for an unchanged-owner rebuild.
        clock.addAndGet(GeometryReflectionScene.MIN_TRANSITION_PUBLISH_INTERVAL_NANOS);
        long end = System.nanoTime() + 2_000_000_000L;
        while (System.nanoTime() < end) {
            var snapshot = scene.uploadable();
            if (snapshot != null && snapshot.generation() == scene.generation()
                    && !snapshot.overlapRebase() && snapshot.outputTriangles() == 1 && known(snapshot, key)
                    && scene.acknowledgePresentation(snapshot)) return snapshot;
            Thread.sleep(1L);
        }
        throw new AssertionError("owner-bound seed geometry did not replace its safe AIR bridge");
    }

    private static GeometryReflectionScene.Snapshot seedOwnedSourceAt(long sectionKey,
            Object sectionOwner, boolean crossesBoundary) throws Exception {
        scene.invalidate(world, sectionKey);
        Object manager = new Object(), task = new Object();
        GeometryReflectionScene.Stamp output;
        try (var updateChunks = GeometryReflectionOrdinaryTaskScope.enter(manager, world)) {
            var permit = GeometryReflectionOrdinaryTaskScope.current(manager, world);
            var raw = scene.beginOrdinarySodiumTask(world, manager, sectionKey, sectionOwner, task,
                    sectionOwner, sectionKey, permit, true, true);
            check(raw != null && raw.sourceIdentity() instanceof GeometryReflectionOrdinaryTaskReceipt.BoundTaskAuthority,
                    "adjacent seed geometry receives the exact owner-bound task receipt");
            output = scene.bindOrdinaryTaskStamp(raw, task, sectionOwner, sectionKey);
        }
        check(output != null && scene.ordinaryTaskOutputCurrent(output, sectionOwner),
                "adjacent source retains its owner-bound output proof");
        scene.publish(crossesBoundary ? boundaryCandidate(output) : candidate(output), sectionOwner,
                scene.ordinaryTaskOutputCurrent(output, sectionOwner));
        var bridge = present();
        if (!bridge.overlapRebase() && bridge.outputTriangles() >= 1 && known(bridge, sectionKey)) return bridge;
        clock.addAndGet(GeometryReflectionScene.MIN_TRANSITION_PUBLISH_INTERVAL_NANOS);
        long end = System.nanoTime() + 2_000_000_000L;
        while (System.nanoTime() < end) {
            var snapshot = scene.uploadable();
            if (snapshot != null && snapshot.generation() == scene.generation()
                    && !snapshot.overlapRebase() && snapshot.outputTriangles() >= 1 && known(snapshot, sectionKey)
                    && scene.acknowledgePresentation(snapshot)) return snapshot;
            Thread.sleep(1L);
        }
        throw new AssertionError("owner-bound adjacent source did not replace its safe AIR bridge");
    }

    private static GeometryReflectionScene.Snapshot present() throws Exception {
        clock.addAndGet(GeometryReflectionScene.MIN_TRANSITION_PUBLISH_INTERVAL_NANOS);
        long end = System.nanoTime() + 2_000_000_000L;
        while (System.nanoTime() < end) {
            var snapshot = scene.uploadable();
            if (snapshot != null && snapshot.generation() == scene.generation()
                    && scene.acknowledgePresentation(snapshot)) return snapshot;
            Thread.sleep(1L);
        }
        throw new AssertionError("current ordinary-task CPU snapshot did not complete");
    }

    private static HardState hardState(long generation) {
        var state = new GeometryReflectionScene.PresentationValidity();
        scene.presentationContext(generation, "ordinary-task-test", state);
        return new HardState(state.hardFloor(), state.hardInvalidationRevision(), state.hardInvalidationReason());
    }

    private static boolean known(GeometryReflectionScene.Snapshot snapshot, long sectionKey) {
        int x = SectionPos.x(sectionKey) - snapshot.targetOriginX();
        int y = SectionPos.y(sectionKey) - snapshot.targetOriginY();
        int z = SectionPos.z(sectionKey) - snapshot.targetOriginZ();
        if (x < 0 || x >= GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS
                || y < 0 || y >= GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS
                || z < 0 || z >= GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS) return false;
        return snapshot.targetKnownAt(GeometryReflectionRangeConfig.cellIndex(x, y, z));
    }

    private static long cellEpoch(GeometryReflectionScene.Snapshot snapshot, long sectionKey) {
        int x = SectionPos.x(sectionKey) - snapshot.targetOriginX();
        int y = SectionPos.y(sectionKey) - snapshot.targetOriginY();
        int z = SectionPos.z(sectionKey) - snapshot.targetOriginZ();
        return snapshot.cellSourceEpochsUnsafe()[GeometryReflectionRangeConfig.cellIndex(x, y, z)];
    }

    private static long cellTask(GeometryReflectionScene.Snapshot snapshot, long sectionKey) {
        int x = SectionPos.x(sectionKey) - snapshot.targetOriginX();
        int y = SectionPos.y(sectionKey) - snapshot.targetOriginY();
        int z = SectionPos.z(sectionKey) - snapshot.targetOriginZ();
        return snapshot.cellSourceTasksUnsafe()[GeometryReflectionRangeConfig.cellIndex(x, y, z)];
    }

    private static GeometryReflectionScene.Candidate candidate(GeometryReflectionScene.Stamp stamp) {
        float[] triangle = new float[36];
        triangle[4] = 1f;
        triangle[9] = 1f;
        return new GeometryReflectionScene.Candidate(stamp, new float[][] {triangle}, true, scene.reserve(1));
    }

    private static GeometryReflectionScene.Candidate boundaryCandidate(GeometryReflectionScene.Stamp stamp) {
        // The source section spans local X=[0,16); this payload actually crosses into +X.
        float[] triangle = new float[36];
        triangle[0] = 15f; triangle[1] = 1f; triangle[2] = 1f;
        triangle[4] = 17f; triangle[5] = 1f; triangle[6] = 1f;
        triangle[8] = 15f; triangle[9] = 2f; triangle[10] = 1f;
        return new GeometryReflectionScene.Candidate(stamp, new float[][] {triangle}, true, scene.reserve(1));
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
