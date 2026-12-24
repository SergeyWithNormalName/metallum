package com.metallum.client.lighting.reflection.geometry;

import com.metallum.client.gi.semantic.GiSemanticController.ReflectionRootAuthority;
import com.metallum.client.gi.semantic.GiSemanticWorldToken;
import net.minecraft.core.SectionPos;
import java.util.concurrent.atomic.AtomicReference;

/** CPU authority-boundary checks; does not exercise Sodium constructor wiring or runtime acceptance. */
public final class GeometryReflectionAirSourcesTests {
    private static final Object manager = new Object(), otherManager = new Object();
    private static final Object world = new Object(), otherWorld = new Object();
    private static final Object owner = new Object(), otherOwner = new Object();
    private static final Object chunk = new Object(), section = new Object();
    private static final Object otherChunk = new Object(), otherSection = new Object();
    private static final long atlas = 7L, key = SectionPos.asLong(-2, 4, 3);
    private static final long sourceEpoch = 19L, hardFloor = 23L;
    private static final GiSemanticWorldToken token = token(2, 3, 5, "minecraft:overworld");
    private static final ReflectionRootAuthority root = new ReflectionRootAuthority(token, 11L);

    private GeometryReflectionAirSourcesTests() {}

    public static void main(String[] args) throws Exception {
        positiveAndNoncreatingQueries();
        exactFreshObservations();
        oneUseThreadAndOwner();
        dirtyReairAndNonreusedIds();
        retirementAndStaleDelete();
        pendingOnlyOwnerDisposal();
        capacityPruneAndClear();
        rangeAndColumnInvalidation();
        System.out.println("GEOMETRY_REFLECTION_AIR_SOURCES PASS manager/world/atlas/epoch/floor/root/identity/one-use/lifecycle/capacity");
    }

    private static void positiveAndNoncreatingQueries() {
        var tracker = new GeometryReflectionAirSources(8);
        check(!isCurrent(tracker, null, world, atlas, key, owner, root, observation()), "null proof never current");
        check(tracker.size() == 0, "query does not create source");
        check(observe(tracker, world, atlas, key, owner, null, observation()) == null, "missing root cannot mint");
        check(observe(tracker, world, atlas, key, owner, root, null) == null, "missing physical observation cannot mint");
        check(tracker.size() == 0, "failed observations leave no resident proof");
        var proof = observe(tracker);
        check(isCurrent(tracker, proof, world, atlas, key, owner, root, observation()), "fresh actual loaded-air proof current");
    }

    private static void exactFreshObservations() {
        var tracker = new GeometryReflectionAirSources(16);
        var proof = observe(tracker);
        check(!isCurrent(tracker, proof, otherWorld, atlas, key, owner, root, observation()), "world identity exact");
        check(!isCurrent(tracker, proof, world, atlas + 1, key, owner, root, observation()), "atlas exact");
        check(!tracker.current(proof, otherManager, world, atlas, key, owner, sourceEpoch, hardFloor, root, observation()), "manager identity exact");
        check(!tracker.current(proof, manager, world, atlas, key, owner, sourceEpoch + 1, hardFloor, root, observation()), "source epoch exact");
        check(!tracker.current(proof, manager, world, atlas, key, owner, sourceEpoch, hardFloor + 1, root, observation()), "hard floor exact");
        check(!isCurrent(tracker, proof, world, atlas, key + 1, owner, root, observation()), "physical key exact");
        check(!isCurrent(tracker, proof, world, atlas, key, otherOwner, root, observation()), "RenderSection owner exact");
        check(!isCurrent(tracker, proof, world, atlas, key, owner, root(3, 3, 5, "minecraft:overworld", 11), observation()), "world generation exact");
        check(!isCurrent(tracker, proof, world, atlas, key, owner, root(2, 4, 5, "minecraft:overworld", 11), observation()), "resource epoch exact");
        check(!isCurrent(tracker, proof, world, atlas, key, owner, root(2, 3, 6, "minecraft:overworld", 11), observation()), "material epoch exact");
        check(!isCurrent(tracker, proof, world, atlas, key, owner, root(2, 3, 5, "minecraft:the_nether", 11), observation()), "dimension exact");
        check(!isCurrent(tracker, proof, world, atlas, key, owner, root(2, 3, 5, "minecraft:overworld", 12), observation()), "palette exact");
        check(!isCurrent(tracker, proof, world, atlas, key, owner, root, observation(otherChunk, section, true, true, true)), "chunk identity exact");
        check(!isCurrent(tracker, proof, world, atlas, key, owner, root, observation(chunk, otherSection, true, true, true)), "actual chunk-section identity exact");
        check(!isCurrent(tracker, proof, world, atlas, key, owner, root, observation(chunk, section, false, true, true)), "unloaded is not air proof");
        check(!isCurrent(tracker, proof, world, atlas, key, owner, root, observation(chunk, section, true, false, true)), "out-of-height is not air proof");
        check(!isCurrent(tracker, proof, world, atlas, key, owner, root, observation(chunk, section, true, true, false)), "non-air is not air proof");

        check(observe(tracker, world, atlas, key, owner, root, observation(chunk, section, false, true, true)) == null,
                "unloaded source cannot mint");
        check(observe(tracker, world, atlas, key, owner, root, observation(chunk, section, true, false, true)) == null,
                "out-of-height source cannot mint");
        check(observe(tracker, world, atlas, key, owner, root, observation(chunk, section, true, true, false)) == null,
                "non-air source cannot mint");
    }

    private static void oneUseThreadAndOwner() throws Exception {
        var tracker = new GeometryReflectionAirSources(8);
        var proof = observe(tracker);
        check(tracker.queue(proof), "current air authority may queue named request");
        check(claim(tracker, key, otherManager, owner) == null, "wrong manager rejected and request consumed");
        check(claim(tracker, key, owner) == null, "wrong-manager attempt consumes request");

        check(claim(tracker, key, otherOwner) == null, "wrong owner rejected");
        check(claim(tracker, key, owner) == null, "wrong-owner attempt consumes request");

        check(tracker.queue(proof), "request can be explicitly requeued from current authority");
        AtomicReference<GeometryReflectionAirSources.Authority> childClaim = new AtomicReference<>();
        Thread child = new Thread(() -> childClaim.set(claim(tracker, key, owner)));
        child.start(); child.join();
        check(childClaim.get() == null, "wrong thread rejected");
        check(claim(tracker, key, owner) == null, "wrong-thread attempt consumes request");

        check(tracker.queue(proof), "current authority may queue again");
        check(claim(tracker, key, owner) == proof, "exact same-thread owner claims request");
        check(claim(tracker, key, owner) == null, "claim is one-use");
    }

    private static void dirtyReairAndNonreusedIds() {
        var tracker = new GeometryReflectionAirSources(8);
        var before = observe(tracker);
        check(tracker.queue(before), "queue before dirty");
        tracker.invalidate(world, key);
        check(!isCurrent(tracker, before, world, atlas, key, owner, root, observation()), "dirty retires proof");
        check(claim(tracker, key, owner) == null, "dirty retires pending request");
        var after = observe(tracker); // Same chunk/section is air again, but gets new authority.
        check(after.incarnation() > before.incarnation() && after.revision() > before.revision(), "dirty then air again never reuses IDs");
        check(!isCurrent(tracker, before, world, atlas, key, owner, root, observation()), "old air proof stays stale");
        check(isCurrent(tracker, after, world, atlas, key, owner, root, observation()), "fresh air proof current");
    }

    private static void retirementAndStaleDelete() {
        var tracker = new GeometryReflectionAirSources(8);
        var old = observe(tracker);
        var replacementOwner = new Object();
        var replacement = observe(tracker, world, atlas, key, replacementOwner, root, observation());
        check(replacement != null && replacement.incarnation() > old.incarnation(), "new owner gets new source identity");
        tracker.retire(world, key, owner);
        check(isCurrent(tracker, replacement, world, atlas, key, replacementOwner, root, observation()),
                "stale old-owner deletion cannot retire replacement");
        tracker.retire(world, key, replacementOwner);
        check(!isCurrent(tracker, replacement, world, atlas, key, replacementOwner, root, observation()), "exact owner removal retires proof");

        var column = observe(tracker, world, atlas, key, owner, root, observation());
        check(column != null, "reobserve after owner retirement");
        tracker.column(otherWorld, SectionPos.x(key), SectionPos.z(key));
        check(isCurrent(tracker, column, world, atlas, key, owner, root, observation()), "other-world column unload cannot retire proof");
        tracker.column(world, SectionPos.x(key), SectionPos.z(key));
        check(!isCurrent(tracker, column, world, atlas, key, owner, root, observation()), "actual column unload retires proof");
    }

    private static void capacityPruneAndClear() {
        var tracker = new GeometryReflectionAirSources(2);
        var first = observe(tracker);
        long secondKey = SectionPos.asLong(-1, 4, 3);
        var second = observe(tracker, world, atlas, secondKey, owner, root, observation());
        check(second != null && tracker.size() == 2, "capacity tracks bounded actual observations");
        long thirdKey = SectionPos.asLong(0, 4, 3);
        check(observe(tracker, world, atlas, thirdKey, owner, root, observation()) == null, "capacity exhaustion fails closed");
        tracker.invalidate(world, key);
        var third = observe(tracker, world, atlas, thirdKey, owner, root, observation());
        check(third != null && third.incarnation() > second.incarnation(), "retired capacity can be reused with fresh ID");

        check(tracker.queue(third), "queue before pruning");
        tracker.prune(candidate -> candidate != thirdKey);
        check(!isCurrent(tracker, third, world, atlas, thirdKey, owner, root, observation()), "obsolete pending proof becomes unverifiable outside both prepared and presented coverage");
        check(claim(tracker, thirdKey, owner) == null, "obsolete pending request cannot pin bounded metadata capacity");
        var recaptured = observe(tracker, world, atlas, thirdKey, owner, root, observation());
        check(recaptured != null && recaptured.incarnation() > third.incarnation(), "later actual capture after eviction gets a fresh incarnation");
        check(tracker.queue(recaptured), "relevant recapture queued");
        tracker.prune(candidate -> candidate == thirdKey);
        check(claim(tracker, thirdKey, owner) == recaptured, "relevant named request survives bounded pruning");
        tracker.prune(candidate -> false);
        check(tracker.size() == 0, "unrequested irrelevant sources pruned");
        tracker.clear();
        var afterClear = observe(tracker);
        check(afterClear.incarnation() > recaptured.incarnation(), "clear does not reset identifier sequence");
        check(!isCurrent(tracker, first, world, atlas, key, owner, root, observation()), "clear prevents old proof reuse");
    }

    private static void pendingOnlyOwnerDisposal() {
        var tracker = new GeometryReflectionAirSources(8);
        var pending = observe(tracker);
        check(tracker.queue(pending), "AIR may be queued before RenderSection geometry bind");
        tracker.retireOwner(otherOwner);
        check(isCurrent(tracker, pending, world, atlas, key, owner, root, observation()), "unrelated disposal cannot retire pending AIR");
        tracker.retireOwner(owner);
        check(!isCurrent(tracker, pending, world, atlas, key, owner, root, observation())
                && claim(tracker, key, owner) == null, "actual owner disposal retires pending-only AIR without bound world/key");
        var replacement = observe(tracker, world, atlas, key, otherOwner, root, observation());
        tracker.retireOwner(owner);
        check(replacement != null && isCurrent(tracker, replacement, world, atlas, key, otherOwner, root, observation()),
                "old owner disposal cannot authenticate or retire replacement owner");
    }

    private static void rangeAndColumnInvalidation() {
        var tracker = new GeometryReflectionAirSources(8);
        var inside = observe(tracker);
        long adjacentKey = SectionPos.asLong(-1, 4, 3);
        var adjacent = observe(tracker, world, atlas, adjacentKey, owner, root, observation());
        long otherWorldKey = SectionPos.asLong(5, 4, 3);
        var other = observe(tracker, otherWorld, atlas, otherWorldKey, owner, root, observation());
        tracker.queue(inside);
        tracker.invalidateRange(world, SectionPos.x(key), SectionPos.y(key), SectionPos.z(key),
                SectionPos.x(key), SectionPos.y(key), SectionPos.z(key));
        check(!isCurrent(tracker, inside, world, atlas, key, owner, root, observation()), "inclusive dirty range retires matching air source");
        check(claim(tracker, key, owner) == null, "range dirty retires named request");
        check(isCurrent(tracker, adjacent, world, atlas, adjacentKey, owner, root, observation()), "outside dirty key retained");
        check(isCurrent(tracker, other, otherWorld, atlas, otherWorldKey, owner, root, observation()), "other world proof retained");
    }

    private static boolean isCurrent(GeometryReflectionAirSources tracker,
            GeometryReflectionAirSources.Authority proof, Object candidateWorld, long candidateAtlas,
            long candidateKey, Object candidateOwner, ReflectionRootAuthority candidateRoot,
            GeometryReflectionAirSources.Observation candidateObservation) {
        return tracker.current(proof, manager, candidateWorld, candidateAtlas, candidateKey, candidateOwner,
                sourceEpoch, hardFloor, candidateRoot, candidateObservation);
    }

    private static GeometryReflectionAirSources.Authority observe(GeometryReflectionAirSources tracker,
            Object candidateWorld, long candidateAtlas, long candidateKey, Object candidateOwner,
            ReflectionRootAuthority candidateRoot, GeometryReflectionAirSources.Observation candidateObservation) {
        return tracker.observe(manager, candidateWorld, candidateAtlas, candidateKey, candidateOwner,
                sourceEpoch, hardFloor, candidateRoot, candidateObservation);
    }

    private static GeometryReflectionAirSources.Authority claim(GeometryReflectionAirSources tracker,
            long candidateKey, Object candidateOwner) {
        return tracker.claim(candidateKey, manager, candidateOwner);
    }

    private static GeometryReflectionAirSources.Authority claim(GeometryReflectionAirSources tracker,
            long candidateKey, Object candidateManager, Object candidateOwner) {
        return tracker.claim(candidateKey, candidateManager, candidateOwner);
    }

    private static GeometryReflectionAirSources.Authority observe(GeometryReflectionAirSources tracker) {
        var proof = observe(tracker, world, atlas, key, owner, root, observation());
        if (proof == null) throw new AssertionError("expected fresh loaded-air authority");
        return proof;
    }

    private static GeometryReflectionAirSources.Observation observation() {
        return observation(chunk, section, true, true, true);
    }

    private static GeometryReflectionAirSources.Observation observation(Object c, Object s,
            boolean loaded, boolean inHeight, boolean onlyAir) {
        return new GeometryReflectionAirSources.Observation(c, s, loaded, inHeight, onlyAir);
    }

    private static ReflectionRootAuthority root(long worldGeneration, long resourceEpoch,
            long materialEpoch, String dimension, long palette) {
        return new ReflectionRootAuthority(token(worldGeneration, resourceEpoch, materialEpoch, dimension), palette);
    }

    private static GiSemanticWorldToken token(long worldGeneration, long resourceEpoch,
            long materialEpoch, String dimension) {
        return new GiSemanticWorldToken(worldGeneration, resourceEpoch, materialEpoch, dimension);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
