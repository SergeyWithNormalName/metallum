package com.metallum.client.lighting.reflection.geometry;

import net.minecraft.core.SectionPos;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Real asynchronous Scene snapshot/ACK checks for its CPU known-air certificate. No Metal or game runtime. */
public final class GeometryReflectionKnownAirCertificateTests {
    private GeometryReflectionKnownAirCertificateTests() {}

    public static void main(String[] args) throws Exception {
        check(GeometryReflectionRuntime.layoutEnabled(), "geometry opt-in JVM required");
        GeometryReflectionScene scene = GeometryReflectionScene.global();
        scene.suspend(); await(() -> scene.retainedTriangles() == 0, "prior source leases retired");
        Object world = new Object();
        scene.camera(world, 0, 0, 0);
        scene.enableChestSources();

        long airKey = SectionPos.asLong(-1, -2, -2);
        long solidKey = SectionPos.asLong(0, -2, -2);
        long chestKey = SectionPos.asLong(1, -2, -2);
        long unknownKey = SectionPos.asLong(-2, -1, -2);
        long cappedKey = SectionPos.asLong(-1, -1, -2);
        float[][] noChest = new float[0][];
        float[][] chestPayload = new float[][] { triangle() };

        // Exact chest classification is required for all cells; only the selected chest cell has payload.
        forEachSection((x, y, z) -> scene.chestSection(world, SectionPos.asLong(x, y, z),
                SectionPos.asLong(x, y, z) == chestKey ? chestPayload : noChest));

        forEachSection((x, y, z) -> {
            long key = SectionPos.asLong(x, y, z);
            if (key == unknownKey) {
                scene.unavailable(world, key);
                return;
            }
            GeometryReflectionScene.Stamp stamp = scene.begin(world, key);
            if (key == cappedKey) {
                // The candidate is rejected whole at the existing per-cell triangle cap.
                scene.publish(new GeometryReflectionScene.Candidate(stamp,
                        new float[GeometryReflectionBvh.MAX_TRIANGLES + 1][], true, null));
            } else {
                float[][] terrain = key == solidKey ? new float[][] { triangle() } : new float[0][];
                scene.publish(new GeometryReflectionScene.Candidate(stamp, terrain, true, null));
            }
        });

        GeometryReflectionScene.Snapshot first = awaitUploadable(scene);
        check(first.world() == world && first.generation() == scene.generation(), "snapshot carries exact world/current generation");
        check(originX(first) == -GeometryReflectionRangeConfig.HALF_XZ_SECTIONS
                        && originY(first) == -GeometryReflectionRangeConfig.HALF_Y_SECTIONS
                        && originZ(first) == -GeometryReflectionRangeConfig.HALF_XZ_SECTIONS,
                "first known-air mask is paired with the original packed origin");
        check(known(first, airKey) && air(first, airKey), "zero terrain plus zero chest certifies air bit");
        check(known(first, solidKey) && !air(first, solidKey), "solid terrain is known but never certified air");
        check(known(first, chestKey) && !air(first, chestKey), "chest payload is known but never certified air");
        check(!known(first, unknownKey) && !air(first, unknownKey), "unavailable UNKNOWN has neither known nor air bit");
        check(!known(first, cappedKey) && !air(first, cappedKey), "cap-rejected whole cell has neither known nor air bit");
        check(scene.acknowledgePresentation(first), "first immutable air certificate ACK accepted");

        // Scroll by one section; a physical overlap cell changes bit index with snapshot origin.
        long overlapAir = SectionPos.asLong(-1, -2, -2);
        scene.camera(world, 16, 0, 0);
        for (int z = -GeometryReflectionRangeConfig.HALF_XZ_SECTIONS; z < GeometryReflectionRangeConfig.HALF_XZ_SECTIONS; z++)
            for (int y = -GeometryReflectionRangeConfig.HALF_Y_SECTIONS; y < GeometryReflectionRangeConfig.HALF_Y_SECTIONS; y++) {
            long entering = SectionPos.asLong(GeometryReflectionRangeConfig.HALF_XZ_SECTIONS, y, z);
            scene.chestSection(world, entering, noChest);
            scene.knownEmpty(world, entering);
        }
        GeometryReflectionScene.Snapshot moved = awaitUploadable(scene);
        check(moved.world() == world && moved.generation() == scene.generation(), "scrolled snapshot carries its current generation");
        check(originX(moved) == 1 - GeometryReflectionRangeConfig.HALF_XZ_SECTIONS
                        && originY(moved) == -GeometryReflectionRangeConfig.HALF_Y_SECTIONS
                        && originZ(moved) == -GeometryReflectionRangeConfig.HALF_XZ_SECTIONS,
                "scrolled known-air mask is paired with new packed origin");
        check(known(moved, overlapAir) && air(moved, overlapAir), "physical overlapping air remains certified after recenter");
        check(bit(first, overlapAir) != bit(moved, overlapAir), "same physical air key maps to its new snapshot bit");
        check(scene.acknowledgePresentation(moved), "scrolled immutable air certificate ACK accepted");
        check(scene.presentationValid(moved.generation()), "acknowledged scrolled certificate is current");

        // Capture a current immutable snapshot, then mutate its UNKNOWN cell before ACK.
        GeometryReflectionScene.Stamp unknownRefresh = scene.begin(world, cappedKey);
        scene.publish(new GeometryReflectionScene.Candidate(unknownRefresh, new float[0][], false, null));
        GeometryReflectionScene.Snapshot preMutation = moved;
        check(!known(preMutation, cappedKey) && !air(preMutation, cappedKey), "rejected refresh keeps UNKNOWN cell out of air certificate");
        scene.invalidate(world, cappedKey);
        check(!scene.acknowledgePresentation(preMutation), "copy-race snapshot from before mutation is rejected");
        var unknownGuard = scene.regionalProtection(moved.generation());
        check(unknownGuard != null && !unknownGuard.supported()
                        && !scene.acknowledgeRegionalProtection(unknownGuard, moved.generation())
                        && !scene.presentationValid(moved.generation()),
                "unsupported UNKNOWN regional guard fails closed");

        // Independently seed a complete, current AIR packet for the stale-hold test.
        scene.suspend();
        scene.camera(world, 0, 0, 0);
        forEachSection((x, y, z) -> {
            long section = SectionPos.asLong(x, y, z);
            scene.chestSection(world, section, noChest);
            scene.knownEmpty(world, section);
        });
        moved = awaitUploadable(scene);
        check(scene.acknowledgePresentation(moved) && air(moved, overlapAir),
                "known-air retention fixture starts with a current ACK");
        scene.invalidate(world, overlapAir);
        check(!scene.acknowledgePresentation(moved), "pre-mutation immutable snapshot cannot be re-acknowledged");
        check(scene.presentationValid(moved.generation()), "real mutation retains the last-good known-air packet during recovery");
        var clock = scene.nanoTime;
        long staleAge = clock.getAsLong() + 5_000_000_000L;
        scene.nanoTime = () -> staleAge;
        check(scene.presentationValid(moved.generation()), "stalled known-air recovery retains the compatible last-ACK packet");
        scene.nanoTime = clock;

        // A synthetic AIR preparation scope is not a loaded-section observation receipt.
        scene.suspend(); await(() -> scene.retainedTriangles() == 0, "prior certificate leases retired before scope guard");
        scene.camera(world, 0, 0, 0);
        forEachSection((x, y, z) -> {
            long key = SectionPos.asLong(x, y, z);
            scene.chestSection(world, key, noChest);
            scene.knownEmpty(world, key);
        });
        GeometryReflectionScene.Snapshot allAir = awaitUploadable(scene);
        check(scene.acknowledgePresentation(allAir), "all-air baseline certificate ACK accepted");
        try (var syntheticAirScope = scene.prepareLoadedAir(world, airKey)) {
            check(scene.begin(world, airKey) == null, "unobserved AIR scope cannot authorize a generic task");
        }
        check(!scene.presentationValid(allAir.generation()), "unobserved AIR scope cannot retain or replace presented evidence");

        sourceContracts();

        scene.suspend(); await(() -> scene.retainedTriangles() == 0, "certificate fixture releases retained triangles");
        System.out.println("GEOMETRY_REFLECTION_KNOWN_AIR_CERTIFICATE PASS zero-terrain/chest/origin/generation/unknown/cap/stale-mutation/scope-guard/loaded-air-authority");
    }

    private static void forEachSection(SectionConsumer consumer) {
        for (int z = -GeometryReflectionRangeConfig.HALF_XZ_SECTIONS; z < GeometryReflectionRangeConfig.HALF_XZ_SECTIONS; z++)
            for (int y = -GeometryReflectionRangeConfig.HALF_Y_SECTIONS; y < GeometryReflectionRangeConfig.HALF_Y_SECTIONS; y++)
                for (int x = -GeometryReflectionRangeConfig.HALF_XZ_SECTIONS; x < GeometryReflectionRangeConfig.HALF_XZ_SECTIONS; x++)
                    consumer.accept(x, y, z);
    }

    private static GeometryReflectionScene.Snapshot awaitUploadable(GeometryReflectionScene scene) throws Exception {
        await(() -> scene.uploadable() != null && scene.uploadable().generation() == scene.generation(),
                "latest asynchronous snapshot becomes uploadable");
        return scene.uploadable();
    }

    private static int originX(GeometryReflectionScene.Snapshot snapshot) { return snapshot.targetOriginX(); }
    private static int originY(GeometryReflectionScene.Snapshot snapshot) { return snapshot.targetOriginY(); }
    private static int originZ(GeometryReflectionScene.Snapshot snapshot) { return snapshot.targetOriginZ(); }

    private static int bit(GeometryReflectionScene.Snapshot snapshot, long key) {
        int x = SectionPos.x(key) - originX(snapshot), y = SectionPos.y(key) - originY(snapshot),
                z = SectionPos.z(key) - originZ(snapshot);
        if (x < 0 || x >= GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS
                || y < 0 || y >= GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS
                || z < 0 || z >= GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS) return -1;
        return GeometryReflectionRangeConfig.cellIndex(x, y, z);
    }

    private static boolean known(GeometryReflectionScene.Snapshot snapshot, long key) {
        int cell = bit(snapshot, key);
        return cell >= 0 && snapshot.targetKnownAt(cell);
    }

    private static boolean air(GeometryReflectionScene.Snapshot snapshot, long key) {
        int cell = bit(snapshot, key);
        return cell >= 0 && snapshot.knownAir().get(cell);
    }

    private static float[] triangle() {
        float[] triangle = new float[36];
        triangle[4] = 1f;
        triangle[9] = 1f;
        return triangle;
    }

    private static void sourceContracts() throws Exception {
        String scene = Files.readString(Path.of("src/main/java/com/metallum/client/lighting/reflection/geometry/GeometryReflectionScene.java"));
        String airSources = Files.readString(Path.of("src/main/java/com/metallum/client/lighting/reflection/geometry/GeometryReflectionAirSources.java"));
        String airSubmission = Files.readString(Path.of("src/main/java/com/metallum/client/lighting/reflection/geometry/GeometryReflectionAirSubmission.java"));
        String manager = Files.readString(Path.of("src/main/java/com/metallum/client/compat/sodium/mixin/GeometryReflectionManagerMixin.java"));
        String giManager = Files.readString(Path.of("src/main/java/com/metallum/client/compat/sodium/mixin/gi/GiSemanticRenderSectionManagerMixin.java"));
        check(scene.contains("knownEmptyLoaded(Object identity, long key, Object managerIdentity")
                        && scene.contains("samePresentedAir") && scene.contains("sameAcceptedAir")
                        && scene.contains("sourceEpochs.getOrDefault(key, 0L) != epochAtObservation"),
                "loaded AIR requires exact manager/world/atlas/epoch and preserves unchanged AIR epoch");
        check(manager.contains("physicalSection.hasOnlyAir()") && manager.contains("knownEmptyLoaded(this.level, key")
                        && !manager.contains("scene.knownEmpty(this.level, key)"),
                "preload AIR comes from the already loaded physical section, never generic knownEmpty");
        check(scene.contains("claimLoadedAirTask(Object managerIdentity") && scene.contains("ownerLive")
                        && scene.contains("ownerBound") && scene.contains("airSources.claim(key, managerIdentity, owner)")
                        && scene.contains("observeLoadedAir(identity, key, managerIdentity, owner)"),
                "null-task AIR is issued only by the exact live manager/key/owner path, with a fresh physical recheck");
        check(airSources.contains("record Authority(Object manager, Object world")
                        && airSources.contains("long sourceEpoch, long hardFloor")
                        && airSources.contains("source.manager() == manager")
                        && airSources.contains("source.sourceEpoch() == sourceEpoch")
                        && airSources.contains("source.hardFloor() == hardFloor"),
                "loaded-air authority binds manager, epoch and hard floor in addition to physical source identity");
        check(airSubmission.contains("private final Object manager, world, owner")
                        && airSubmission.contains("this.manager == manager")
                        && airSubmission.contains("air.manager() == manager")
                        && manager.contains("actualTaskReturned((Object)this, stamp, true)")
                        && manager.contains("claimConstructor((Object)this, this.level")
                        && manager.contains("this.renderSections.getConsistent(key) == section"),
                "one-use named null-task receipt cannot cross a manager, exact constructor or live owner");
        check(manager.contains("scene.claimLoadedAirTask((Object)this")
                        && giManager.contains("prepareLoadedAir(\n                            this.level, key, (Object)this)"),
                "queued and direct named AIR requests bind their originating Sodium manager");
        int handoff = scene.indexOf("boolean stableAirContentHandoff =");
        int conservativeTransition = scene.indexOf("// Keep the last ACK only when this exact owner/epoch produced the same known payload.", handoff);
        check(handoff >= 0 && conservativeTransition > handoff
                        && scene.substring(handoff, conservativeTransition).contains("knownAirPresented(world, stamp.key())")
                        && scene.substring(handoff, conservativeTransition).contains("!sourceEpochChangedSincePresented(world, stamp.key())")
                        && scene.substring(handoff, conservativeTransition).contains("previous.contentSignature(), candidate.contentSignature()"),
                "owner replacement preserves only identical, physically current, ACKed AIR at an unchanged source epoch");
        check(scene.contains("SourceMutationCause.BLOCK_MUTATION")
                        && scene.contains("sourceEpochChangedSincePresented(identity, key)"),
                "AIR handoff leaves confirmed block-mutation barriers intact");
    }

    private static void await(BooleanSupplier condition, String message) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(1L);
        check(condition.getAsBoolean(), message);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    @FunctionalInterface private interface SectionConsumer { void accept(int x, int y, int z); }
}
