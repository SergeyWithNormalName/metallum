package com.metallum.client.lighting.reflection.geometry;

import net.minecraft.core.SectionPos;
import com.metallum.client.gi.semantic.GiSemanticController.RecaptureAuthority;
import com.metallum.client.gi.semantic.GiSemanticController.ReflectionSourceAuthority;
import com.metallum.client.gi.semantic.GiSemanticWorldToken;
import java.nio.file.Files;
import java.nio.file.Path;

/** Source-only retained cases for GI's delayed placement recapture, not arbitrary camera admission. */
public final class GeometryReflectionQueuedPreparationTests {
    private static final GeometryReflectionScene scene = GeometryReflectionScene.global();
    private static final boolean fullProfile = GeometryReflectionRuntime.profileMode()
            == GeometryReflectionRuntime.ProfileMode.FULL;
    private static final Object world = new Object(), owner = new Object();
    private static final long key = SectionPos.asLong(0, 0, 0);
    private record Source(long revision, long acceptedOwner, long placement) {}
    private static final Source proof = new Source(1, 7, 2);

    public static void main(String[] args) throws Exception {
        var presented = reset(); queue(key, owner, proof);
        check(!scene.readOnlyDispatch(world, key), "queued receipt cannot exempt a later unknown dispatch");
        var admitted = scene.begin(world, key, owner, proof);
        check(admitted != null && admitted.sectionOwner() == owner && admitted.sourceIdentity().equals(proof), "matched actual task carries immutable owner/source proof");
        check(scene.presentationValid(presented.generation()), "delayed placement-only task preserves exact unchanged GPU field");
        scene.publish(empty(admitted, true), owner, true);
        check(scene.presentationValid(presented.generation()) == fullProfile,
                fullProfile ? "matched accepted output preserves old field until coherent handoff"
                        : "OFF profile revokes the prior packet when accepted output cannot use overlap retention");
        check(!scene.queuedPreparation(world, key, owner), "queued receipt is consumed on admission");
        var secondUnknown = scene.begin(world, key, owner, proof);
        check(secondUnknown == null || secondUnknown.sourceIdentity() == null,
                "a second task cannot reuse the consumed owner/source proof");
        check(scene.presentationValid(presented.generation()) == fullProfile,
                "unproven output follows the profile-specific retained-packet policy");

        presented = reset(); queue(key, owner, proof);
        scene.invalidateSections(world, 0, 0, 0, 0, 0, 0);
        check(!scene.queuedPreparation(world, key, owner), "late dirty dispatch cancels queued receipt before task creation");
        var dirtyAdmission = scene.begin(world, key, owner, proof);
        check(dirtyAdmission == null || dirtyAdmission.sourceIdentity() == null,
                "late dirty cannot borrow an earlier recapture receipt");
        check(scene.presentationValid(presented.generation()) == fullProfile,
                "a real mutation retains the last-good packet only in FULL");

        presented = reset(); queue(key, owner, proof);
        admitted = scene.begin(world, key, owner, proof); scene.invalidate(world, key);
        float[] triangle = new float[36]; triangle[4] = 1; triangle[9] = 1;
        scene.publish(new GeometryReflectionScene.Candidate(admitted, new float[][] {triangle}, true, scene.reserve(1)), owner, true);
        check(scene.retainedTriangles() == 0 && scene.presentationValid(presented.generation()) == fullProfile,
                "late dirty rejects admitted stale output, reclaims its lease, and applies the profile-specific recovery policy");

        presented = reset(); queue(key, owner, proof);
        scene.begin(world, key, new Object(), proof);
        check(!scene.presentationValid(presented.generation()), "replacement RenderSection owner cannot consume queued proof");
        presented = reset(); queue(key, owner, proof);
        scene.begin(world, key, owner, new Source(2, 7, 2));
        check(!scene.presentationValid(presented.generation()), "changed source revision cannot consume queued proof");
        presented = reset(); queue(key, owner, proof);
        scene.begin(world, key, owner, new Source(1, 8, 2));
        check(!scene.presentationValid(presented.generation()), "different accepted owner/output placement requires conservative admission");
        presented = reset(); queue(key, owner, proof);
        admitted = scene.begin(world, key, owner, proof);
        scene.publish(empty(admitted, true), new Object(), true);
        check(scene.presentationValid(presented.generation()) == fullProfile,
                "replaced owner at accepted upload follows the profile-specific recovery policy");
        presented = reset(); queue(key, owner, proof);
        admitted = scene.begin(world, key, owner, proof);
        scene.publish(empty(admitted, true), owner, false);
        check(scene.presentationValid(presented.generation()) == fullProfile,
                "changed revision/epoch before acceptance cannot publish and follows the profile-specific recovery policy");

        presented = reset(); queue(key, owner, proof);
        var synthetic = scene.emptyStamp(world, key);
        scene.publish(empty(synthetic, false));
        check(!scene.presentationValid(presented.generation()) && !known(present(), key), "synthetic null-context EMPTY remains UNKNOWN and consumes no read-only authority");

        presented = reset();
        long leaving = SectionPos.asLong(presented.targetOriginX(), presented.targetOriginY(), presented.targetOriginZ());
        if (!known(presented, leaving)) {
            scene.knownEmpty(world, leaving);
            presented = presentKnown(leaving);
        }
        if (fullProfile) presented = presentOwnedBoundarySource(leaving);
        check(known(presented, key), "a separate unchanged overlap source starts known");
        queue(leaving, owner, proof);
        scene.camera(world, 16, 0, 0);
        if (fullProfile) {
            int expectedOriginX = 1 - GeometryReflectionRangeConfig.HALF_XZ_SECTIONS;
            var scrolled = awaitCurrentOriginX(expectedOriginX);
            check(!known(scrolled, leaving) && known(scrolled, key),
                    "FULL queued fixture uses a seeded configured-edge source that really leaves while overlap remains known"
                            + " origin=" + scrolled.targetOriginX() + "," + scrolled.targetOriginY() + "," + scrolled.targetOriginZ()
                            + " leavingKnown=" + known(scrolled, leaving) + " overlapKnown=" + known(scrolled, key));
        }
        admitted = scene.begin(world, leaving, owner, proof);
        if (fullProfile) {
            check(admitted != null && scene.presentationValid(presented.generation()),
                    "queued owner proof survives preparation eviction without enrolling outside jobs");
            scene.publish(boundaryCandidate(admitted), owner, true);
            check(scene.presentationValid(presented.generation()),
                    "accepted outside-preparation read-only output cannot invalidate its unchanged GPU source");
            scene.invalidateSections(world, SectionPos.x(leaving), SectionPos.y(leaving), SectionPos.z(leaving),
                    SectionPos.x(leaving), SectionPos.y(leaving), SectionPos.z(leaving));
            check(scene.presentationValid(presented.generation()),
                    "ownerless/outside-prepared mutation retains the last-good packet during recovery");
        } else {
            boolean retained = scene.presentationValid(presented.generation());
            check(admitted != null && admitted.sectionOwner() == owner
                            && proof.equals(admitted.sourceIdentity()) && retained,
                    "compact profile carries queued owner proof while the immutable same-world packet remains visible during reanchor"
                            + " admitted=" + (admitted != null) + " retained=" + retained
                            + " leaving=" + SectionPos.x(leaving) + "," + SectionPos.y(leaving) + "," + SectionPos.z(leaving)
                            + " transition=" + scene.transitionTelemetry());
        }

        presented = reset(); queue(key, owner, proof); scene.scheduled(world, key);
        check(scene.presentationValid(presented.generation()) == fullProfile,
                "new unknown/direct schedule cancels queued authority under the profile-specific recovery policy");
        presented = reset(); queue(key, owner, proof); scene.unloadColumn(world, 0, 0);
        check(!scene.queuedPreparation(world, key, owner)
                        && scene.presentationValid(presented.generation()) == fullProfile,
                "unload cancels queued source authority under the profile-specific recovery policy");
        presented = reset(); queue(key, owner, proof); scene.reload();
        check(!scene.queuedPreparation(world, key, owner) && !scene.presentationValid(presented.generation()), "atlas hard epoch clears queued authority");
        placementOnlyRecaptureTests(); sourceContracts();
        com.metallum.client.compat.sodium.mixin.gi.GiSemanticIssuedTaskTests.main(new String[0]);
        GeometryReflectionReceiptCarryTests.main(new String[0]);
        if (fullProfile) GeometryReflectionKnownAirCertificateTests.main(new String[0]);
        GeometryReflectionAirSourcesTests.main(new String[0]);
        GeometryReflectionAirSubmissionTests.main(new String[0]); scene.suspend();
        System.out.println("GEOMETRY_REFLECTION_QUEUED_PREPARATION PASS queue/one-use/owner/revision/late-dirty/acceptance/EMPTY/outside/direct/unload/atlas/physical-placement-scroll");
    }
    private static void placementOnlyRecaptureTests() throws Exception {
        var token = new GiSemanticWorldToken(2, 2, 3, "minecraft:overworld");
        var previous = new ReflectionSourceAuthority(token, 1, key, 11, 12, 1674);
        var actual = new ReflectionSourceAuthority(token, 1, key, 11, 12, 1674);
        var presented = reset(); queue(key, owner, previous);
        var admitted = scene.begin(world, key, owner, actual);
        check(admitted != null && admitted.presentationProof() == presented.generation()
                && admitted.sourceIdentity().equals(actual), "identical physical authority can survive independent GI placement");
        check(scene.presentationValid(presented.generation()), "physical source admission retains certified reflection mesh");
        var issued = new com.metallum.client.gi.semantic.GiSemanticSectionTask(token, 12, 1, key, 1, 1675);
        var bound = admitted.withIssuedGiTask(issued);
        check(bound.issuedGiTask() == issued && bound.sourceIdentity().equals(actual)
                && bound.sectionOwner() == owner && bound.task() == admitted.task(), "actual issued task receipt travels without changing physical/section/task authority");
        var otherKey = new com.metallum.client.gi.semantic.GiSemanticSectionTask(token, 12, 1, key + 1, 1, 1675);
        check(admitted.withIssuedGiTask(otherKey).issuedGiTask() == null, "different source key cannot attach issued task evidence");
        scene.publish(empty(admitted, true), owner, true);
        check(scene.presentationValid(presented.generation()) == fullProfile,
                "current physical source preserves or revokes the certificate according to profile policy");
        var duplicate = scene.begin(world, key, owner, actual);
        check(duplicate == null || duplicate.sourceIdentity() == null,
                "physical authority never duplicates a consumed receipt");
        check(scene.presentationValid(presented.generation()) == fullProfile,
                "consumed physical receipt follows the retained-packet policy");

        for (var changed : new ReflectionSourceAuthority[] {
                new ReflectionSourceAuthority(new GiSemanticWorldToken(3, 2, 3, "minecraft:overworld"), 1, key, 11, 12, 1674),
                new ReflectionSourceAuthority(new GiSemanticWorldToken(2, 3, 3, "minecraft:overworld"), 1, key, 11, 12, 1674),
                new ReflectionSourceAuthority(new GiSemanticWorldToken(2, 2, 4, "minecraft:overworld"), 1, key, 11, 12, 1674),
                new ReflectionSourceAuthority(new GiSemanticWorldToken(2, 2, 3, "minecraft:the_nether"), 1, key, 11, 12, 1674),
                new ReflectionSourceAuthority(token, 2, key, 11, 12, 1674),
                new ReflectionSourceAuthority(token, 1, key + 1, 11, 12, 1674),
                new ReflectionSourceAuthority(token, 1, key, 13, 14, 1674),
                new ReflectionSourceAuthority(token, 1, key, 11, 13, 1674),
                new ReflectionSourceAuthority(token, 1, key, 11, 12, 1675)}) {
            presented = reset(); queue(key, owner, previous); scene.begin(world, key, owner, changed);
            check(!scene.presentationValid(presented.generation()), "physical authority cannot waive epoch/key/incarnation/revision/accepted-owner changes");
        }
        presented = reset(); queue(key, owner, previous);
        admitted = scene.begin(world, key, owner, actual); scene.publish(empty(admitted, true), owner, false);
        check(scene.presentationValid(presented.generation()) == fullProfile,
                "later physical source rejection follows the profile-specific recovery policy");
        presented = reset(); queue(key, owner, previous); scene.invalidate(world, key);
        var afterEdit = scene.begin(world, key, owner, actual);
        check(afterEdit == null || afterEdit.sourceIdentity() == null,
                "late real edit cancels physical authority");
        check(scene.presentationValid(presented.generation()) == fullProfile,
                "late real edit follows the profile-specific retention policy");
        presented = reset(); queue(key, owner, previous); scene.begin(world, key, new Object(), actual);
        check(!scene.presentationValid(presented.generation()), "physical authority preserves exact RenderSection identity");
        presented = reset(); queue(key, owner, proof); scene.begin(world, key, owner, new Source(1, 7, 3));
        check(!scene.presentationValid(presented.generation()), "arbitrary source objects retain full equality including placement");
        presented = reset(); queue(key, owner, new RecaptureAuthority(token, 1, 11, 1, 1674));
        scene.begin(world, key, owner, new RecaptureAuthority(token, 1, 12, 1, 1674));
        check(!scene.presentationValid(presented.generation()), "legacy GI placement proof cannot substitute for independent physical authority");
    }
    private static void queue(long key, Object owner, Object source) {
        try (var preparation = scene.prepareReadOnly(world, key)) {
            check(scene.readOnlyDispatch(world, key), "shared dispatch predicate exists only in exact live scope");
            scene.scheduled(world, key); preparation.queued(owner, source);
        }
        check(scene.queuedPreparation(world, key, owner), "exact presented-known receipt queued");
    }
    private static GeometryReflectionScene.Snapshot presentOwnedBoundarySource(long sectionKey) throws Exception {
        scene.invalidate(world, sectionKey);
        Object manager = new Object(), task = new Object();
        GeometryReflectionScene.Stamp output;
        try (var updateChunks = GeometryReflectionOrdinaryTaskScope.enter(manager, world)) {
            var permit = GeometryReflectionOrdinaryTaskScope.current(manager, world);
            var raw = scene.beginOrdinarySodiumTask(world, manager, sectionKey, owner, task,
                    owner, sectionKey, permit, true, true);
            check(raw != null && raw.sourceIdentity() instanceof GeometryReflectionOrdinaryTaskReceipt.BoundTaskAuthority,
                    "FULL outgoing fixture has a nonempty owner-bound Sodium source");
            output = scene.bindOrdinaryTaskStamp(raw, task, owner, sectionKey);
        }
        check(output != null && scene.ordinaryTaskOutputCurrent(output, owner),
                "FULL outgoing source retains exact owner/task authority");
        scene.publish(boundaryCandidate(output), owner, scene.ordinaryTaskOutputCurrent(output, owner));
        return presentKnown(sectionKey);
    }
    private static GeometryReflectionScene.Snapshot awaitCurrentOriginX(int expectedOriginX) throws Exception {
        long end = System.nanoTime() + 2_000_000_000L;
        do {
            var snapshot = scene.uploadable();
            if (snapshot != null && snapshot.targetOriginX() == expectedOriginX) return snapshot;
            Thread.sleep(1L);
        } while (System.nanoTime() < end);
        throw new AssertionError("current-origin FULL packet did not appear expectedOriginX=" + expectedOriginX
                + " ready=" + (scene.ready() == null ? "null" : scene.ready().targetOriginX()));
    }
    private static GeometryReflectionScene.Candidate boundaryCandidate(GeometryReflectionScene.Stamp stamp) {
        // The source section spans local X=[0,16); this payload actually crosses into +X.
        float[] triangle = new float[36];
        triangle[0] = 15f; triangle[1] = 1f; triangle[2] = 1f;
        triangle[4] = 17f; triangle[5] = 1f; triangle[6] = 1f;
        triangle[8] = 15f; triangle[9] = 2f; triangle[10] = 1f;
        return new GeometryReflectionScene.Candidate(stamp, new float[][] {triangle}, true, scene.reserve(1));
    }
    private static GeometryReflectionScene.Candidate empty(GeometryReflectionScene.Stamp stamp, boolean valid) {
        return new GeometryReflectionScene.Candidate(stamp, new float[0][], valid, null);
    }
    private static GeometryReflectionScene.Snapshot reset() throws Exception {
        scene.suspend(); scene.camera(world, 0, 0, 0);
        for (int z = -2; z < 2; z++) for (int y = -2; y < 2; y++) for (int x = -2; x < 2; x++)
            scene.knownEmpty(world, SectionPos.asLong(x, y, z));
        return presentKnown(key);
    }
    private static GeometryReflectionScene.Snapshot present() throws Exception {
        long end = System.nanoTime() + 2_000_000_000L;
        do {
            var snapshot = scene.uploadable();
            if (snapshot != null && scene.acknowledgePresentation(snapshot)) return snapshot;
            Thread.sleep(1);
        } while (System.nanoTime() < end);
        throw new AssertionError("CPU snapshot did not complete");
    }
    private static boolean known(GeometryReflectionScene.Snapshot snapshot, long key) {
        int x = SectionPos.x(key) - snapshot.targetOriginX(), y = SectionPos.y(key) - snapshot.targetOriginY(), z = SectionPos.z(key) - snapshot.targetOriginZ();
        return x >= 0 && x < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS
                && y >= 0 && y < GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS
                && z >= 0 && z < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS
                && snapshot.targetKnownAt(GeometryReflectionRangeConfig.cellIndex(x, y, z));
    }
    private static GeometryReflectionScene.Snapshot presentKnown(long key) throws Exception {
        long end = System.nanoTime() + 2_000_000_000L;
        do {
            var snapshot = scene.uploadable();
            if (snapshot != null && known(snapshot, key) && scene.acknowledgePresentation(snapshot)) return snapshot;
            Thread.sleep(1);
        } while (System.nanoTime() < end);
        throw new AssertionError("CPU snapshot did not classify required source key=" + key
                + " generation=" + scene.generation() + " ready="
                + (scene.ready() == null ? "null" : scene.ready().generation()));
    }
    private static void sourceContracts() throws Exception {
        String gi = Files.readString(Path.of("src/main/java/com/metallum/client/compat/sodium/mixin/gi/GiSemanticRenderSectionManagerMixin.java"));
        check(gi.contains("preparation.queued(section, physical)") && gi.contains("metallum$getGiSemanticOwnerToken() == authority.acceptedOwner()"), "only named GI recapture with matching accepted owner queues authority");
        String output = Files.readString(Path.of("src/main/java/com/metallum/client/compat/sodium/mixin/GeometryReflectionOutputMixin.java"));
        check(output.contains("claimSyntheticEmptyOutput(synthetic, section)")
                        && output.contains("new GeometryReflectionScene.Candidate(\n                        synthetic, new float[0][], false, null)"),
                "only the exact null-task lifecycle scope labels synthetic EMPTY as UNKNOWN");
        String upload = Files.readString(Path.of("src/main/java/com/metallum/client/compat/sodium/mixin/GeometryReflectionUploadMixin.java"));
        check(upload.contains("reflectionSourceCurrent") && upload.contains("publish(candidate, output.section, current)")
                        && upload.contains("completeSyntheticEmptyOutput"),
                "accepted outputs recheck current source and synthetic EMPTY stays lifecycle-only");
    }
    private static void check(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
