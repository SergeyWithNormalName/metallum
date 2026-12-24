package com.metallum.client.lighting.reflection.geometry;

import com.metallum.client.gi.semantic.GiSemanticController.ReflectionRootAuthority;
import com.metallum.client.gi.semantic.GiSemanticController.ReflectionSourceAuthority;
import com.metallum.client.gi.semantic.GiSemanticWorldToken;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.core.SectionPos;

/** CPU invocation-receipt tests; does not exercise Mixin constructor redirection or Sodium runtime. */
public final class GeometryReflectionAirSubmissionTests {
    private static final Object manager = new Object(), otherManager = new Object();
    private static final Object world = new Object(), owner = new Object(), other = new Object();
    private static final long key = SectionPos.asLong(-2, 4, 3), atlas = 5L;
    private static final long sourceEpoch = 19L, hardFloor = 23L;
    private static final GiSemanticWorldToken token = new GiSemanticWorldToken(2, 3, 4, "minecraft:overworld");
    private static final ReflectionRootAuthority root = new ReflectionRootAuthority(token, 6L);
    private static final Object chunk = new Object(), chunkSection = new Object();

    private GeometryReflectionAirSubmissionTests() {}

    public static void main(String[] args) throws Exception {
        uniqueSequenceAndExactInvocation();
        onlyNullTaskAndExactAirStampBind();
        oneUseAndWrongConstructorConsumes();
        wrongThreadCannotCaptureOrClaim();
        closeRetiresUnclaimedStamp();
        System.out.println("GEOMETRY_REFLECTION_AIR_SUBMISSION PASS unique/null-only/typed-stamp/exact-context/one-use/thread/close");
    }

    private static void uniqueSequenceAndExactInvocation() {
        var first = new GeometryReflectionAirSubmission(manager, world, key, owner);
        var second = new GeometryReflectionAirSubmission(manager, world, key, owner);
        check(second.sequence() > first.sequence(), "submission sequence is globally monotonic");
        check(first.matches(manager, world, key, owner), "exact invocation matches on issuing thread");
        check(!first.matches(otherManager, world, key, owner), "manager identity exact");
        check(!first.matches(manager, new Object(), key, owner), "world identity exact");
        check(!first.matches(manager, world, key + 1, owner), "physical key exact");
        check(!first.matches(manager, world, key, other), "RenderSection identity exact");
        first.close();
        check(!first.matches(manager, world, key, owner), "closed invocation cannot match");
    }

    private static void onlyNullTaskAndExactAirStampBind() {
        var valid = airStamp();
        var submission = new GeometryReflectionAirSubmission(manager, world, key, owner);
        submission.actualTaskReturned(manager, valid, true);
        check(submission.claimConstructor(manager, world, key, owner) == valid, "actual null task carries exact AIR stamp once");
        var managerMismatch = new GeometryReflectionAirSubmission(manager, world, key, owner);
        managerMismatch.actualTaskReturned(otherManager, valid, true);
        check(managerMismatch.claimConstructor(manager, world, key, owner) == null, "foreign manager cannot issue null-task AIR");
        check(submission.claimConstructor(manager, world, key, owner) == null, "constructor claim is one-use");
        expectIllegalState(() -> submission.actualTaskReturned(manager, valid, true), "second task-return observation rejected");

        var nonnullTask = new GeometryReflectionAirSubmission(manager, world, key, owner);
        nonnullTask.actualTaskReturned(manager, valid, false);
        check(nonnullTask.claimConstructor(manager, world, key, owner) == null, "nonnull task never binds AIR stamp");

        var wrongWorld = new GeometryReflectionAirSubmission(manager, world, key, owner);
        wrongWorld.actualTaskReturned(manager, new GeometryReflectionScene.Stamp(new Object(), atlas, key, 7L, owner,
                airAuthority(), 4L, null, sourceEpoch), true);
        check(wrongWorld.claimConstructor(manager, world, key, owner) == null, "wrong-world stamp cannot bind");
        var wrongKey = new GeometryReflectionAirSubmission(manager, world, key, owner);
        wrongKey.actualTaskReturned(manager, new GeometryReflectionScene.Stamp(world, atlas, key + 1, 8L, owner,
                airAuthority(), 4L, null, sourceEpoch), true);
        check(wrongKey.claimConstructor(manager, world, key, owner) == null, "wrong-key stamp cannot bind");
        var wrongOwner = new GeometryReflectionAirSubmission(manager, world, key, owner);
        wrongOwner.actualTaskReturned(manager, new GeometryReflectionScene.Stamp(world, atlas, key, 9L, other,
                airAuthority(), 4L, null, sourceEpoch), true);
        check(wrongOwner.claimConstructor(manager, world, key, owner) == null, "wrong-owner stamp cannot bind");

        var nonAirStamp = new GeometryReflectionAirSubmission(manager, world, key, owner);
        nonAirStamp.actualTaskReturned(manager, new GeometryReflectionScene.Stamp(world, atlas, key, 10L, owner,
                new ReflectionSourceAuthority(token, root.palette(), key, 11L, 11L, 12L), 4L, null, sourceEpoch), true);
        check(nonAirStamp.claimConstructor(manager, world, key, owner) == null, "ordinary physical mesh proof cannot masquerade as AIR stamp");
    }

    private static void oneUseAndWrongConstructorConsumes() {
        var wrongContext = new GeometryReflectionAirSubmission(manager, world, key, owner);
        var valid = airStamp();
        wrongContext.actualTaskReturned(manager, valid, true);
        check(wrongContext.claimConstructor(manager, world, key + 1, owner) == null, "wrong constructor key rejected");
        check(wrongContext.claimConstructor(manager, world, key, owner) == null, "wrong constructor consumes stale invocation fail-closed");

        var wrongOwner = new GeometryReflectionAirSubmission(manager, world, key, owner);
        wrongOwner.actualTaskReturned(manager, valid, true);
        check(wrongOwner.claimConstructor(manager, world, key, other) == null, "wrong constructor owner rejected");
        check(wrongOwner.claimConstructor(manager, world, key, owner) == null, "wrong owner consumes stale invocation fail-closed");
    }

    private static void wrongThreadCannotCaptureOrClaim() throws Exception {
        var unissued = new GeometryReflectionAirSubmission(manager, world, key, owner);
        AtomicReference<Throwable> captureFailure = new AtomicReference<>();
        Thread capture = new Thread(() -> {
            try { unissued.actualTaskReturned(manager, airStamp(), true); }
            catch (Throwable failure) { captureFailure.set(failure); }
        });
        capture.start(); capture.join();
        check(captureFailure.get() instanceof IllegalStateException, "wrong-thread task capture throws");
        check(unissued.claimConstructor(manager, world, key, owner) == null, "wrong-thread capture cannot issue a stamp");

        var issued = new GeometryReflectionAirSubmission(manager, world, key, owner);
        var valid = airStamp();
        issued.actualTaskReturned(manager, valid, true);
        AtomicReference<GeometryReflectionScene.Stamp> childClaim = new AtomicReference<>();
        Thread constructor = new Thread(() -> childClaim.set(issued.claimConstructor(manager, world, key, owner)));
        constructor.start(); constructor.join();
        check(childClaim.get() == null, "wrong-thread constructor claim rejected");
        check(issued.claimConstructor(manager, world, key, owner) == null, "wrong-thread claim consumes the invocation fail-closed");
    }

    private static void closeRetiresUnclaimedStamp() {
        var submission = new GeometryReflectionAirSubmission(manager, world, key, owner);
        var valid = airStamp();
        submission.actualTaskReturned(manager, valid, true);
        check(submission.close() == valid, "close returns retained stamp for retirement");
        check(submission.claimConstructor(manager, world, key, owner) == null, "closed invocation cannot authorize constructor");
    }

    private static GeometryReflectionScene.Stamp airStamp() {
        return new GeometryReflectionScene.Stamp(world, atlas, key, 3L, owner, airAuthority(), 4L, null, sourceEpoch);
    }

    private static GeometryReflectionAirSources.Authority airAuthority() {
        var tracker = new GeometryReflectionAirSources(1);
        var observation = new GeometryReflectionAirSources.Observation(chunk, chunkSection, true, true, true);
        var authority = tracker.observe(manager, world, atlas, key, owner, sourceEpoch, hardFloor, root, observation);
        if (authority == null) throw new AssertionError("test fixture must mint loaded-air authority");
        return authority;
    }

    private static void expectIllegalState(Runnable operation, String message) {
        try { operation.run(); }
        catch (IllegalStateException expected) { return; }
        throw new AssertionError(message);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
