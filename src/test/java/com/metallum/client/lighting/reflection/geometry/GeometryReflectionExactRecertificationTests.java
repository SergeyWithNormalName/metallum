package com.metallum.client.lighting.reflection.geometry;

import net.minecraft.core.SectionPos;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** Exact whole-payload re-certification, with the full BVH worker deliberately blocked. No Metal. */
public final class GeometryReflectionExactRecertificationTests {
    private static final GeometryReflectionScene SCENE = GeometryReflectionScene.global();
    private static final AtomicLong CLOCK = new AtomicLong(1_000_000_000L);
    private static final long KEY = SectionPos.asLong(0, 0, 0);
    public static void main(String[] args) throws Exception {
        positive(false, false);
        positive(true, false);
        positive(false, true);
        for (int index : new int[]{0, 3, 12, 14, 24, 35}) rejectChangedPayload(index);
        rejectOwner(); rejectUntrusted(); rejectUnavailable(); rejectInterveningMutation();
        SCENE.suspend(); SCENE.worker.submit(() -> {}).get(3, TimeUnit.SECONDS);
        System.out.println("REFLECTION_EXACT_RECERTIFICATION PASS identical mesh/block / pre-capture guard / atomic ACK / all payload fields / owner / untrusted / unavailable / raced mutation");
    }
    private record Fixture(Object world, Object owner, GeometryReflectionScene.Snapshot base) {}
    private static Fixture fixture() throws Exception {
        SCENE.suspend(); SCENE.worker.submit(() -> {}).get(3, TimeUnit.SECONDS);
        SCENE.nanoTime = CLOCK::get; CLOCK.addAndGet(1_000_000_000L);
        Object world = new Object(), owner = new Object();
        SCENE.camera(world, 0, 0, 0);
        var initial = SCENE.begin(world, KEY);
        SCENE.publish(candidate(initial, triangle(), true));
        present(); SCENE.worker.submit(() -> {}).get(3, TimeUnit.SECONDS);
        var owned = typed(world, owner); publish(owned, owner, triangle(), true);
        CLOCK.addAndGet(1_000_000_000L);
        var base = present(); SCENE.worker.submit(() -> {}).get(3, TimeUnit.SECONDS);
        return new Fixture(world, owner, base);
    }
    private static CountDownLatch holdWorker() throws Exception {
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        SCENE.worker.execute(() -> { entered.countDown(); try { release.await(3, TimeUnit.SECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); } });
        check(entered.await(3, TimeUnit.SECONDS), "worker hold entered"); return release;
    }
    private static void positive(boolean block, boolean race) throws Exception {
        Fixture f = fixture(); CountDownLatch release = holdWorker();
        try {
            if (block) SCENE.invalidateBlockMutation(f.world, KEY); else SCENE.invalidateMeshInputMutation(f.world, KEY);
            var protection = SCENE.regionalProtection(f.base.generation());
            check(protection != null && protection.supported()
                            && (protection.displayOnlyStale() ? protection.guardCount()==0 : protection.covers(KEY)),
                    "dirty keeps the exact old ACK display-only during grace, then current guard proof applies");
            var fresh = typed(f.world, f.owner); publish(fresh, f.owner, triangle(), true);
            CLOCK.addAndGet(1_000_000_000L);
            var next = SCENE.uploadable();
            check(next != null && next.geometryIdentity() == f.base.geometryIdentity(),
                    "fresh exact payload must expose a metadata ACK while BVH worker is held");
            check(next.cellSourceTasks()[cell(next)] == fresh.task() && next.cellSourceEpochs()[cell(next)] == fresh.sourceEpoch(),
                    "metadata contains fresh actual task and source epoch");
            if (race) {
                SCENE.invalidateMeshInputMutation(f.world, KEY);
                check(!SCENE.acknowledgePresentation(next), "mutation during copy must reject selected metadata ACK");
            } else {
                check(SCENE.acknowledgePresentation(next), "fresh exact payload ACK succeeds");
                check(!SCENE.regionalProtection(next.generation()).covers(KEY), "only fresh exact ACK removes the guard");
                check(!SCENE.sourceCellProofCurrent(KEY, f.base.cellSourceTasks()[cell(f.base)], f.base.cellSourceEpochs()[cell(f.base)]),
                        "old epoch/task never regain source authority");
            }
        } finally { release.countDown(); SCENE.worker.submit(() -> {}).get(3, TimeUnit.SECONDS); }
    }
    private static void rejectChangedPayload(int index) throws Exception {
        Fixture f = fixture(); CountDownLatch release = holdWorker();
        try {
            SCENE.invalidateMeshInputMutation(f.world, KEY); float[] changed = triangle(); changed[index] += .25f;
            var fresh = typed(f.world, f.owner); publish(fresh, f.owner, changed, true);
            check(SCENE.uploadable() == null, "changed payload field " + index + " cannot reuse old BVH authority");
            var protection=SCENE.regionalProtection(f.base.generation());
            check(protection!=null&&protection.displayOnlyStale()&&protection.guardCount()==0
                            &&SCENE.presentationValid(f.base.generation()),
                    "changed payload cannot promote the old display-only ACK during bounded grace");
        } finally { release.countDown(); SCENE.worker.submit(() -> {}).get(3, TimeUnit.SECONDS); }
    }
    private static void rejectOwner() throws Exception {
        Fixture f = fixture(); CountDownLatch release = holdWorker();
        try {
            SCENE.invalidateMeshInputMutation(f.world, KEY); Object changedOwner = new Object();
            publish(typed(f.world, changedOwner), changedOwner, triangle(), true);
            check(SCENE.uploadable() == null, "same bytes from changed owner keep ordinary replacement path");
        } finally { release.countDown(); SCENE.worker.submit(() -> {}).get(3, TimeUnit.SECONDS); }
    }
    private static void rejectUntrusted() throws Exception {
        Fixture f = fixture(); CountDownLatch release = holdWorker();
        try {
            SCENE.invalidateMeshInputMutation(f.world, KEY);
            var raw = SCENE.begin(f.world, KEY); SCENE.publish(candidate(raw, triangle(), true));
            check(SCENE.uploadable() == null, "unscoped output cannot recertify old geometry");
        } finally { release.countDown(); SCENE.worker.submit(() -> {}).get(3, TimeUnit.SECONDS); }
    }
    private static void rejectUnavailable() throws Exception {
        Fixture f = fixture(); CountDownLatch release = holdWorker();
        try {
            SCENE.invalidateMeshInputMutation(f.world, KEY);
            publish(typed(f.world, f.owner), f.owner, triangle(), false);
            check(SCENE.uploadable() == null, "invalid output keeps UNKNOWN");
        } finally { release.countDown(); SCENE.worker.submit(() -> {}).get(3, TimeUnit.SECONDS); }
    }
    private static void rejectInterveningMutation() throws Exception {
        Fixture f = fixture(); CountDownLatch release = holdWorker();
        try {
            SCENE.invalidateMeshInputMutation(f.world, KEY); var stale = typed(f.world, f.owner);
            SCENE.invalidateMeshInputMutation(f.world, KEY); publish(stale, f.owner, triangle(), true);
            check(SCENE.uploadable() == null, "stale task from before a later mutation cannot recertify");
        } finally { release.countDown(); SCENE.worker.submit(() -> {}).get(3, TimeUnit.SECONDS); }
    }
    private static int cell(GeometryReflectionScene.Snapshot s) {
        return GeometryReflectionRangeConfig.cellIndex(-s.targetOriginX(), -s.targetOriginY(), -s.targetOriginZ());
    }
    private static GeometryReflectionScene.Stamp typed(Object world, Object owner) {
        Object manager = new Object(), task = new Object();
        try (var ignored = GeometryReflectionOrdinaryTaskScope.enter(manager, world)) {
            var raw = SCENE.beginOrdinarySodiumTask(world, manager, KEY, owner, task, owner, KEY,
                    GeometryReflectionOrdinaryTaskScope.current(manager, world), true, true);
            check(raw != null, "exact ordinary task receipt is issued");
            var bound = SCENE.bindOrdinaryTaskStamp(raw, task, owner, KEY);
            check(bound != null && SCENE.ordinaryTaskOutputCurrent(bound, owner), "actual output receipt is current"); return bound;
        }
    }
    private static void publish(GeometryReflectionScene.Stamp stamp, Object owner, float[] triangle, boolean valid) {
        SCENE.publish(candidate(stamp, triangle, valid), owner, SCENE.ordinaryTaskOutputCurrent(stamp, owner));
    }
    private static GeometryReflectionScene.Candidate candidate(GeometryReflectionScene.Stamp stamp, float[] tri, boolean valid) {
        return new GeometryReflectionScene.Candidate(stamp, new float[][]{tri}, valid, null,
                new GeometryReflectionMesh.QuadSource[]{new GeometryReflectionMesh.QuadSource(true, 0)});
    }
    private static float[] triangle() {
        float[] tri = new float[36]; tri[0] = tri[1] = tri[2] = 1;
        tri[4] = 2; tri[5] = tri[6] = 1; tri[8] = 1; tri[9] = 2; tri[10] = 1; return tri;
    }
    private static GeometryReflectionScene.Snapshot present() throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        GeometryReflectionScene.Snapshot next;
        while ((next = SCENE.uploadable()) == null && System.nanoTime() < end) Thread.sleep(2);
        check(next != null && SCENE.acknowledgePresentation(next), "fixture source ACK"); return next;
    }
    private static void check(boolean valid, String why) { if (!valid) throw new AssertionError(why); }
}
