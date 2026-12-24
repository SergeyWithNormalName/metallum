package com.metallum.client.gi.semantic;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/** CPU metadata oracle only; does not prove a GPU hit, motion continuity or loaded air. */
public final class ReflectionPhysicalSourceTests {
    private static final String DIMENSION = "minecraft:overworld";
    private static final long KEY = GiSemanticCoordinates.sectionKey(0, 0, 0);

    public static void main(String[] args) {
        boundedTrackerHasNoQueryAdmission();
        controllerPhysicalSourceSurvivesOnlyPlacement();
        onlyThisAcceptedOutputMayAdvanceOwner();
        System.out.println("REFLECTION_PHYSICAL_SOURCE PASS query/placement/dirty-scroll/outside-dirty/identity/unload/owner/epochs/capacity");
    }

    private static void boundedTrackerHasNoQueryAdmission() {
        AtomicLong identifiers = new AtomicLong();
        var tracker = new ReflectionPhysicalSourceTracker(2, identifiers::incrementAndGet);
        Object first = new Object(), replacement = new Object(), other = new Object();
        check(tracker.current(KEY, first) == null && identifiers.get() == 0, "query cannot mint a source");
        tracker.dirty(KEY);
        check(tracker.size() == 0 && identifiers.get() == 0, "untracked dirty does not allocate");
        var initial = tracker.observe(KEY, first);
        check(tracker.observe(KEY, first).equals(initial), "same actual owner does not reseed source");
        tracker.dirty(KEY);
        var dirty = tracker.current(KEY, first);
        check(dirty.incarnation() == initial.incarnation() && dirty.revision() > initial.revision(), "dirty has independent monotonic revision");
        tracker.observe(1L, other);
        check(tracker.observe(2L, other) == null && tracker.size() == 2, "capacity fails closed without evicting a live proof");
        var newer = tracker.observe(KEY, replacement);
        check(newer.incarnation() > dirty.revision() && tracker.current(KEY, first) == null, "exact owner replacement creates a distinct incarnation");
        tracker.retire(KEY, first);
        check(tracker.current(KEY, replacement).equals(newer), "old section disposal cannot retire replacement");
        tracker.retire(KEY, replacement);
        check(tracker.current(KEY, replacement) == null, "actual owner retires even without accepted GI owner");
        var reopened = tracker.observe(KEY, replacement);
        check(reopened.incarnation() > newer.incarnation(), "unload never reuses source incarnation");
        tracker.clear();
        check(tracker.current(KEY, replacement) == null, "clear cannot reseed at query");
        check(tracker.observe(KEY, replacement).incarnation() > reopened.incarnation(), "epoch clear preserves monotonic IDs");
    }

    private static void controllerPhysicalSourceSurvivesOnlyPlacement() {
        var controller = new GiSemanticController();
        Object world = new Object(), owner = new Object(), replacement = new Object();
        controller.openWorld(world, DIMENSION);
        check(controller.reflectionSourceAuthority(world, KEY, owner) == null, "blocked palette has no authority");
        controller.advanceMaterialAtlasEpoch(List.of());
        accept(controller, world);
        check(controller.reflectionSourceAuthority(world, KEY, owner) == null, "accepted GI output cannot invent an unobserved physical source");
        controller.observeReflectionSource(world, KEY, owner);
        var proof = controller.reflectionSourceAuthority(world, KEY, owner);
        check(proof != null && proof.acceptedOwner() > 0 && !controller.needsNearRecapture(world, KEY), "fresh query independent of recapture need");
        var giProof = new GiSemanticController.RecaptureAuthority(proof.world(), proof.palette(),
                controller.directField(world).clipmapGeneration(), 1L, proof.acceptedOwner());
        controller.updateCamera(world, 2, 0, 0);
        check(proof.equals(controller.reflectionSourceAuthority(world, KEY, owner)), "placement scroll preserves physical metadata");
        check(controller.reflectionSourceCurrent(world, KEY, owner, proof), "same prior owner/source remains current across placement");
        check(!controller.recaptureSourceCurrent(world, KEY, giProof), "GI field source remains exact placement");
        check(!controller.reflectionSourceCurrent(new Object(), KEY, owner, proof)
                && !controller.reflectionSourceCurrent(world, KEY + 1, owner, proof), "world/key cannot drift");

        controller.markBlockDirty(world, DIMENSION, 0, 0, 0);
        controller.updateCamera(world, 4, 0, 0); // GI revision map resets to fallback1.
        var dirty = controller.reflectionSourceAuthority(world, KEY, owner);
        check(dirty.incarnation() == proof.incarnation() && dirty.revision() > proof.revision()
                && !controller.reflectionSourceCurrent(world, KEY, owner, proof), "dirty then scroll cannot alias physical revision");
        controller.updateCamera(world, 2048, 0, 0);
        check(controller.reflectionSourceAuthority(world, KEY, owner) == null, "outside all GI fields fails closed");
        controller.markBlockDirty(world, DIMENSION, 0, 0, 0); // Must bump before containsSection early return.
        controller.updateCamera(world, 4, 0, 0);
        var afterOutsideDirty = controller.reflectionSourceAuthority(world, KEY, owner);
        check(afterOutsideDirty.revision() > dirty.revision(), "tracked outside-field dirty still advances physical source");
        check(!controller.reflectionSourceCurrent(world, KEY, owner, afterOutsideDirty), "owner0 is not an accepted mesh proof");
        accept(controller, world);
        var beforeOwnerAdvance = controller.reflectionSourceAuthority(world, KEY, owner);
        accept(controller, world);
        check(!controller.reflectionSourceCurrent(world, KEY, owner, beforeOwnerAdvance), "fresh accepted owner does not self-authenticate earlier receipt");

        controller.observeReflectionSource(world, KEY, replacement);
        var newer = controller.reflectionSourceAuthority(world, KEY, replacement);
        controller.retireReflectionSource(world, KEY, owner);
        check(newer.equals(controller.reflectionSourceAuthority(world, KEY, replacement)), "stale disposal cannot retire actual replacement");
        controller.retireReflectionColumn(world, 0, 0);
        check(controller.reflectionSourceAuthority(world, KEY, replacement) == null, "actual column unload retires metadata independent of GI owner");
        controller.observeReflectionSource(world, KEY, replacement);
        var reloaded = controller.reflectionSourceAuthority(world, KEY, replacement);
        check(reloaded.incarnation() > newer.incarnation(), "same coordinates after unload have new incarnation");
        controller.beginResourceReload(world, DIMENSION);
        check(controller.reflectionSourceAuthority(world, KEY, replacement) == null, "resource reload retires source query");
        controller.advanceMaterialAtlasEpoch(List.of());
        check(controller.reflectionSourceAuthority(world, KEY, replacement) == null, "palette cannot reseed physical source");
        controller.observeReflectionSource(world, KEY, replacement);
        var resourceNew = controller.reflectionSourceAuthority(world, KEY, replacement);
        check(resourceNew.incarnation() > reloaded.incarnation() && !resourceNew.world().equals(reloaded.world()), "resource epochs and IDs never alias");
        controller.advanceMaterialAtlasEpoch(List.of());
        check(controller.reflectionSourceAuthority(world, KEY, replacement) == null, "material/palette reset retires source");
        controller.observeReflectionSource(world, KEY, replacement);
        var materialNew = controller.reflectionSourceAuthority(world, KEY, replacement);
        check(materialNew.incarnation() > resourceNew.incarnation(), "material reset does not reuse IDs");
        controller.closeWorld(world);
        controller.openWorld(world, DIMENSION);
        check(controller.reflectionSourceAuthority(world, KEY, replacement) == null, "world reopen query cannot reseed");
        controller.observeReflectionSource(world, KEY, replacement);
        check(controller.reflectionSourceAuthority(world, KEY, replacement).incarnation() > materialNew.incarnation(), "world reopen preserves monotonic physical identifiers");
    }

    private static void accept(GiSemanticController controller, Object world) {
        var task = controller.beginSectionTask(world, DIMENSION, KEY);
        check(task != null && controller.publishAccepted(controller.createAuthoritativeEmptyCandidate(task)), "test accepted GI output");
    }

    private static void onlyThisAcceptedOutputMayAdvanceOwner() {
        var controller = new GiSemanticController();
        Object world = new Object(), section = new Object();
        controller.openWorld(world, DIMENSION);
        controller.advanceMaterialAtlasEpoch(List.of());
        accept(controller, world);
        controller.observeReflectionSource(world, KEY, section);
        var receipt = controller.reflectionSourceAuthority(world, KEY, section);
        var issued = controller.beginSectionTask(world, DIMENSION, KEY);
        check(controller.reflectionSourceCurrent(world, KEY, section, receipt, issued, receipt.acceptedOwner()),
                "geometry-before-GI upload may verify unchanged prior owner");
        check(!controller.reflectionSourceCurrent(world, KEY, section, receipt, issued, issued.ownerToken()),
                "pending/newest owner is not accepted ownership");
        check(controller.publishAccepted(controller.createAuthoritativeEmptyCandidate(issued)), "this issued output accepted");
        check(controller.reflectionSourceCurrent(world, KEY, section, receipt, issued, issued.ownerToken()),
                "GI-before-geometry upload verifies this exact issued accepted owner");
        check(!controller.reflectionSourceCurrent(world, KEY, section, receipt, null, issued.ownerToken())
                && !controller.reflectionSourceCurrent(world, KEY, section, receipt, issued, receipt.acceptedOwner()),
                "fresh owner cannot invent expected token and resident owner must agree");
        check(!controller.reflectionSourceCurrent(world, KEY, new Object(), receipt, issued, issued.ownerToken()),
                "this task cannot authenticate a different RenderSection");
        var wrongKey = new GiSemanticSectionTask(issued.world(), issued.clipmapGeneration(), issued.paletteGeneration(),
                KEY + 1, issued.revision(), issued.ownerToken());
        var wrongPalette = new GiSemanticSectionTask(issued.world(), issued.clipmapGeneration(), issued.paletteGeneration() + 1,
                KEY, issued.revision(), issued.ownerToken());
        var wrongWorld = new GiSemanticSectionTask(new GiSemanticWorldToken(99, 99, 99, DIMENSION),
                issued.clipmapGeneration(), issued.paletteGeneration(), KEY, issued.revision(), issued.ownerToken());
        for (var wrong : new GiSemanticSectionTask[] { wrongKey, wrongPalette, wrongWorld })
            check(!controller.reflectionSourceCurrent(world, KEY, section, receipt, wrong, issued.ownerToken()),
                    "issued token cannot waive source root/palette/key");
        accept(controller, world); // Different task overtakes this previously accepted output.
        long currentOwner = controller.currentOwnerToken(world, KEY);
        check(!controller.reflectionSourceCurrent(world, KEY, section, receipt, issued, currentOwner),
                "an overtaken issued task cannot authenticate a later accepted owner");
        var laterReceipt = controller.reflectionSourceAuthority(world, KEY, section);
        var laterTask = controller.beginSectionTask(world, DIMENSION, KEY);
        check(controller.publishAccepted(controller.createAuthoritativeEmptyCandidate(laterTask)), "later task accepted");
        controller.markBlockDirty(world, DIMENSION, 0, 0, 0);
        controller.updateCamera(world, 2, 0, 0);
        check(!controller.reflectionSourceCurrent(world, KEY, section, laterReceipt, laterTask, laterTask.ownerToken()),
                "even exact accepted task ownership cannot waive dirty-then-scroll physical revision");
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
