package com.metallum.client.lighting.reflection.geometry;

import net.minecraft.core.SectionPos;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicLong;

/** Small CPU lifecycle regressions for exact preload authority and actual Sodium dispatch bounds. */
public final class GeometryReflectionPreparationTests {
    private static final GeometryReflectionScene scene = GeometryReflectionScene.global();
    private static final Object world = new Object();
    private static final long key = SectionPos.asLong(0, 0, 0);
    private static final AtomicLong clock = new AtomicLong(10_000_000L);

    public static void main(String[] args) throws Exception {
        scene.nanoTime = clock::get;
        var presented = reset();
        GeometryReflectionScene.Stamp old;
        Object manager = new Object();
        try (var preparation = scene.prepareReadOnly(world, key, manager)) {
            scene.scheduled(world, key, manager);
            check(scene.presentationValid(presented.generation()) && known(presented, key),
                    "exact manager/world/key read-only dispatch preserves old GPU authority");
        }
        scene.begin(world, key);
        check(!scene.presentationValid(presented.generation()), "unscoped task admission retains its hard source-authority barrier");

        presented = reset();
        manager = new Object(); Object sectionOwner = new Object(), task = new Object();
        try (var preparation = scene.prepareReadOnly(world, key, manager)) {
            var raw = scene.beginOrdinarySodiumTask(world, manager, key, sectionOwner, task,
                    sectionOwner, key, null, true, true);
            old = scene.bindOrdinaryTaskStamp(raw, task, sectionOwner, key);
            scene.invalidateSections(world, 0, 0, 0, 0, 0, 0);
            boolean fullProfile = retainsLastGoodDuringLocalTransition();
            check(scene.presentationValid(presented.generation()) == fullProfile,
                    fullProfile ? "real range dispatch retains the last-good packet during replacement: "
                            + scene.transitionTelemetry()
                            : "unsupported profile retires old authority on local source edit");
            check(scene.beginOrdinarySodiumTask(world, manager, key, sectionOwner, new Object(),
                            sectionOwner, key, null, true, true) == null,
                    "revoked lookup cannot admit a newer task");
            check(scene.presentationValid(presented.generation()) == fullProfile,
                    "revoked lookup cannot change the profile's bounded transition decision");
            scene.knownEmpty(world, key);
            scene.publish(empty(old), sectionOwner, false);
        }
        if (retainsLastGoodDuringLocalTransition()) {
            assertIncompleteRetained(presented, "later preload or stale output cannot recertify a mutation");
        } else {
            var rangeReplacement = present();
            check(!scene.presentationValid(presented.generation()) && !known(rangeReplacement, key),
                    "later preload or stale output cannot recertify a mutation");
        }

        presented = reset();
        manager = new Object(); sectionOwner = new Object(); task = new Object();
        try (var preparation = scene.prepareReadOnly(world, key, manager)) {
            var raw = scene.beginOrdinarySodiumTask(world, manager, key, sectionOwner, task,
                    sectionOwner, key, null, true, true);
            old = scene.bindOrdinaryTaskStamp(raw, task, sectionOwner, key);
            float[] triangle = new float[36]; triangle[4] = 1; triangle[9] = 1;
            var lease = scene.reserve(1);
            scene.invalidate(world, key);
            scene.publish(new GeometryReflectionScene.Candidate(old, new float[][] {triangle}, true, lease),
                    sectionOwner, false);
            check(scene.retainedTriangles() == 0, "mutation-stale publication releases its finite payload lease");
            check(scene.presentationValid(presented.generation()) == retainsLastGoodDuringLocalTransition(),
                    "local mutation follows the active profile's safe replacement policy");
        }
        if (retainsLastGoodDuringLocalTransition()) {
            assertIncompleteRetained(presented, "stale geometry cannot resurrect changed GPU authority");
        } else {
            var staleReplacement = present();
            check(!scene.presentationValid(presented.generation()) && !known(staleReplacement, key),
                    "stale geometry cannot resurrect changed GPU authority");
        }

        presented = reset();
        manager = new Object(); sectionOwner = new Object(); task = new Object();
        try (var preparation = scene.prepareReadOnly(world, key, manager)) {
            var raw = scene.beginOrdinarySodiumTask(world, manager, key, sectionOwner, task,
                    sectionOwner, key, null, true, true);
            old = scene.bindOrdinaryTaskStamp(raw, task, sectionOwner, key);
            scene.publish(new GeometryReflectionScene.Candidate(old, new float[0][], false, scene.reserve(0)),
                    sectionOwner, true);
            check(scene.presentationValid(presented.generation()) == retainsLastGoodDuringLocalTransition(),
                    "UNKNOWN preload result follows the active profile's safe replacement policy");
        }

        presented = reset();
        try (var preparation = scene.prepareReadOnly(world, key)) {
            Thread mutation = new Thread(() -> scene.invalidate(world, key));
            mutation.start(); mutation.join();
            check(scene.presentationValid(presented.generation()) == retainsLastGoodDuringLocalTransition(),
                    "cross-thread source mutation follows the active profile's safe replacement policy");
        }
        if (retainsLastGoodDuringLocalTransition()) {
            assertIncompleteRetained(presented, "cross-thread mutation cannot publish stale geometry");
        } else {
            var crossThreadReplacement = present();
            check(!scene.presentationValid(presented.generation()) && !known(crossThreadReplacement, key),
                    "cross-thread mutation cannot publish stale geometry");
        }
        presented = reset();
        try (var preparation = scene.prepareReadOnly(world, key)) {
            AtomicReference<GeometryReflectionScene.Stamp> stamp = new AtomicReference<>();
            Thread unknownAdmission = new Thread(() -> stamp.set(scene.begin(world, key)));
            unknownAdmission.start(); unknownAdmission.join();
            check(!scene.presentationValid(presented.generation()), "untrusted cross-thread admission keeps its hard source-authority barrier");
            scene.discard(stamp.get());
        }

        // Actual Sodium's expanded block bounds use signed >>4, including section edges.
        presented = reset();
        scene.invalidateSections(world, 15 >> 4, -1 >> 4, -1 >> 4, 17 >> 4, 1 >> 4, 1 >> 4);
        check(scene.presentationValid(presented.generation()) == retainsLastGoodDuringLocalTransition(),
                "edge edit follows the active profile's safe replacement policy");
        if (retainsLastGoodDuringLocalTransition()) {
            assertIncompleteRetained(presented, "edge edit retains incomplete coverage");
        } else {
            var edge = present();
            check(!scene.presentationValid(presented.generation()), "edge replacement retires pre-edit packet");
            check(!known(edge, key) && !known(edge, SectionPos.asLong(1, 0, 0))
                            && !known(edge, SectionPos.asLong(-1, 0, 0)),
                    "compact profile masks affected cells without retaining unrelated source coverage");
        }

        presented = reset();
        scene.invalidateSections(world, -1, -1, -1, 1, 1, 1);
        if (retainsLastGoodDuringLocalTransition()) {
            assertIncompleteRetained(presented, "light update holds the ACK until its halo is rebuilt");
        } else {
            var light = present();
            for (int z = -2; z < 2; z++) for (int y = -2; y < 2; y++) for (int x = -2; x < 2; x++)
                check(!known(light, SectionPos.asLong(x, y, z)),
                        "compact profile rejects retained coverage after light update");
        }

        presented = reset();
        scene.camera(world, 16, 0, 0);
        scene.invalidateSections(world, -2, 0, 0, -2, 0, 0);
        boolean fullRangeProfile = retainsLastGoodDuringLocalTransition();
        check(scene.presentationValid(presented.generation()) == fullRangeProfile,
                fullRangeProfile ? "range mutation retains the prior packet for a bounded transition"
                        : "unsupported profile retires old-origin authority before range mutation");
        if (fullRangeProfile) assertIncompleteRetained(presented, "range mutation waits for ownerless coverage");
        else {
            present();
            check(!scene.presentationValid(presented.generation()), "range replacement retires ownerless stale coverage");
        }

        presented = reset();
        try (var preparation = scene.prepareReadOnly(world, key)) {
            long neighbor = SectionPos.asLong(1, 0, 0);
            scene.scheduled(world, neighbor);
            check(scene.presentationValid(presented.generation()) == retainsLastGoodDuringLocalTransition(),
                    "scope cannot exempt a different key or unknown direct caller");
        }
        if (retainsLastGoodDuringLocalTransition()) {
            assertIncompleteRetained(presented, "different-key mutation publishes conservative UNKNOWN coverage");
        } else {
            var differentKeyReplacement = present();
            check(!scene.presentationValid(presented.generation()) && !known(differentKeyReplacement, SectionPos.asLong(1, 0, 0)),
                    "different-key mutation publishes conservative UNKNOWN coverage");
        }

        presented = reset();
        try (var preparation = scene.prepareReadOnly(world, key)) {
            old = scene.emptyStamp(world, key);
            scene.unavailable(world, key); // Geometry's null-task path must remain explicit UNKNOWN.
            scene.publish(empty(old));
            check(scene.presentationValid(presented.generation()) == retainsLastGoodDuringLocalTransition(),
                    "null task follows the active profile's safe replacement policy");
        }
        if (retainsLastGoodDuringLocalTransition()) {
            assertIncompleteRetained(presented, "stale synthetic EMPTY never becomes known-air");
        } else {
            var nullReplacement = present();
            check(!scene.presentationValid(presented.generation()) && !known(nullReplacement, key),
                    "stale synthetic EMPTY never becomes known-air");
        }

        presented = reset();
        try (var preparation = scene.prepareReadOnly(world, key)) {
            old = scene.begin(world, key); scene.reload(); scene.publish(empty(old));
            check(!scene.presentationValid(presented.generation()), "atlas epoch revokes scope and stale publication");
        }
        presented = reset();
        try (var preparation = scene.prepareReadOnly(world, key)) {
            old = scene.begin(world, key); scene.unloadColumn(world, 0, 0); scene.publish(empty(old));
            check(scene.presentationValid(presented.generation()) == retainsLastGoodDuringLocalTransition(),
                    "column unload follows the active profile's safe replacement policy");
        }
        if (retainsLastGoodDuringLocalTransition()) {
            assertIncompleteRetained(presented, "column unload and stale task cannot restore the old cell");
        } else {
            var unloadedReplacement = present();
            check(!scene.presentationValid(presented.generation()) && !known(unloadedReplacement, key),
                    "column unload and stale task cannot restore the old cell");
        }
        presented = reset();
        try (var preparation = scene.prepareReadOnly(world, key)) {
            scene.camera(new Object(), 0, 0, 0);
            check(!scene.presentationValid(presented.generation()), "world epoch revokes scope");
        }
        sourceContracts(); scene.suspend(); scene.nanoTime = System::nanoTime;
        System.out.println("GEOMETRY_REFLECTION_PREPARATION PASS read-only/direct/barrier/cross-thread/edge/light/outside-owner/EMPTY/stale/atlas/unload/world");
    }
    private static GeometryReflectionScene.Candidate empty(GeometryReflectionScene.Stamp stamp) {
        return new GeometryReflectionScene.Candidate(stamp, new float[0][], true, null);
    }
    private static GeometryReflectionScene.Snapshot reset() throws Exception {
        scene.suspend(); scene.camera(world, 0, 0, 0);
        for (int z = -2; z < 2; z++) for (int y = -2; y < 2; y++) for (int x = -2; x < 2; x++)
            scene.knownEmpty(world, SectionPos.asLong(x, y, z));
        return presentKnown(key);
    }
    private static void assertIncompleteRetained(GeometryReflectionScene.Snapshot base, String message) throws Exception {
        clock.addAndGet(GeometryReflectionScene.MIN_TRANSITION_PUBLISH_INTERVAL_NANOS);
        long end = System.nanoTime() + 250_000_000L;
        do {
            var current = scene.uploadable();
            check(current == null || current.generation() != scene.generation(), message + ": incomplete packet was uploadable");
            var protection = scene.regionalProtection(base.generation());
            check(scene.presentationValid(base.generation()) && protection != null && protection.displayOnlyStale(),
                    message + ": old packet was not display-only");
            Thread.sleep(1L);
        } while (System.nanoTime() < end);
    }
    private static GeometryReflectionScene.Snapshot present() throws Exception {
        clock.addAndGet(GeometryReflectionScene.MIN_TRANSITION_PUBLISH_INTERVAL_NANOS);
        long end = System.nanoTime() + 2_000_000_000L;
        GeometryReflectionScene.Snapshot snapshot;
        do {
            snapshot = scene.uploadable();
            if (snapshot != null && scene.acknowledgePresentation(snapshot)) return snapshot;
            Thread.sleep(1);
        } while (System.nanoTime() < end);
        throw new AssertionError("current partial CPU snapshot did not complete");
    }
    private static GeometryReflectionScene.Snapshot presentKnown(long key) throws Exception {
        clock.addAndGet(GeometryReflectionScene.MIN_TRANSITION_PUBLISH_INTERVAL_NANOS);
        long end = System.nanoTime() + 2_000_000_000L;
        do {
            var snapshot = scene.uploadable();
            if (snapshot != null && known(snapshot, key) && scene.acknowledgePresentation(snapshot)) return snapshot;
            Thread.sleep(1);
        } while (System.nanoTime() < end);
        throw new AssertionError("current CPU snapshot did not classify required source key=" + key
                + " generation=" + scene.generation() + " ready="
                + (scene.ready() == null ? "null" : scene.ready().generation()));
    }
    private static boolean known(GeometryReflectionScene.Snapshot snapshot, long key) {
        int x = SectionPos.x(key) - snapshot.targetOriginX(),
                y = SectionPos.y(key) - snapshot.targetOriginY(),
                z = SectionPos.z(key) - snapshot.targetOriginZ();
        return x >= 0 && x < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS
                && y >= 0 && y < GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS
                && z >= 0 && z < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS
                && snapshot.targetKnownAt(GeometryReflectionRangeConfig.cellIndex(x, y, z));
    }
    private static boolean retainsLastGoodDuringLocalTransition() {
        return GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.FULL;
    }
    private static void sourceContracts() throws Exception {
        String base = "src/main/java/com/metallum/client/compat/sodium/mixin/";
        String dirty = Files.readString(Path.of(base + "GeometryReflectionDirtyMixin.java"));
        check(dirty.contains("@WrapMethod") && dirty.contains("scheduleRebuildForChunk(IIIZ)V")
                        && dirty.contains("GeometryReflectionWorldDispatchScope.enter"),
                "exact world-renderer single-cell forwarder has a one-use scoped dispatch token");
        String manager = Files.readString(Path.of(base + "GeometryReflectionManagerMixin.java"));
        check(manager.contains("scheduleRebuild(IIIZ)V") && manager.contains("try (var preparation = scene.prepareReadOnly"), "unknown manager dispatch has a barrier and owned preparation closes on failure");
        check(manager.contains("int budget = 2;") && manager.contains("scene.preloadKeys(4)"), "source job budgets retained");
        check(manager.contains("knownEmptyLoaded(this.level, key") && manager.contains("syntheticEmptyOutputScope")
                        && !manager.contains("scene.knownEmpty(this.level, key)"),
                "loaded AIR and null-task EMPTY use separate scoped lifecycle paths");
        check(manager.indexOf("scene.prepareReadOnly(this.level, key, (Object)this)")
                        < manager.indexOf("getChunk(x, z, ChunkStatus.FULL, false)"),
                "manager/world/key scope covers the non-loading source lookup");
        String gpu = Files.readString(Path.of("src/main/java/com/metallum/client/metal/render/GeometryReflectionGpuResources.java"));
        check(gpu.contains("new MemorySegment[3]") && gpu.contains("geometrySlots.retire(retired)")
                        && gpu.contains("geometrySlots.advanceCompleted(commands.completedSubmitIndex())"),
                "three slots use deferred GPU reclamation tied to reader completion");
    }
    private static void check(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
