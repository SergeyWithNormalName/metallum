package com.metallum.client.gi.source;

import com.metallum.client.lighting.LightWorldToken;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;

/** Async ownership plus world-addressed dirt through several scrolls; never opens native Metal. */
public final class GiScrollAffectedOwnershipCpuTests {
    private static final String DIMENSION = "minecraft:overworld";
    private static final Method REPROJECT = findReprojection();

    private static Method findReprojection() {
        try {
            var method = GiDirectSourceCoordinator.class.getDeclaredMethod("reprojectAffectedBrickMask",
                    long.class, int.class, int.class, int.class, int.class,
                    int.class, int.class, int.class);
            method.setAccessible(true);
            return method;
        } catch (NoSuchMethodException baseline) {
            return null;
        }
    }

    private static long move(long mask, int cascade, int[] before, int[] after) throws Exception {
        // The delivered baseline keeps the accumulator unchanged at origin rollover.
        if (REPROJECT == null) return GiDirectSourceCoordinator.cumulativeAffectedMaskAfterMark(mask, 0L);
        return (long) REPROJECT.invoke(null, mask, cascade,
                before[0], before[1], before[2], after[0], after[1], after[2]);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static GiDirectSourceEpoch epoch(long generation, long world) {
        return new GiDirectSourceEpoch(world, 1, 1, generation, 1, generation,
                new LightWorldToken(world, DIMENSION), 2, 1);
    }

    private static void delayedAcceptedBatchRetiresBeforeLatestGrid() {
        var original = epoch(1, 1);
        var latest = epoch(4, 1);
        var queue = new GiDirectDirtyQueue();
        queue.rotateEpoch(original);
        queue.enqueue(original, 21, 1);
        int[] ids = new int[16];
        int count = queue.drainTo(original, 1, ids);
        long[] desiredStamps = new long[192], desiredGeometry = new long[192], desiredKeys = new long[192];
        long[] submittedStamps = new long[192], submittedGeometry = new long[192], submittedKeys = new long[192];
        desiredStamps[21] = 101; desiredKeys[21] = 201;
        var accepted = new GiDirectSourceCoordinator.AcceptedBatch();
        accepted.admit(original, ids, count, desiredStamps, desiredGeometry, desiredKeys, 1, 101, 103, 0, 0);
        long[] successorStamps = new long[192], successorGeometry = new long[192], successorKeys = new long[192];
        successorStamps[20] = 301; successorKeys[20] = 401;
        // Three observed camera scrolls are coalesced while the accepted physical writer owns A.
        for (int observed = 2; observed <= 4; observed++) {
            require(accepted.classify(original, GiDirectSourceGpuResources.STATUS_BUSY)
                            == GiDirectSourceCoordinator.AcceptedBatchState.IN_FLIGHT,
                    "accepted old-grid writer retired while still busy");
            require(queue.activeEpoch().equals(original) && queue.telemetry().inFlight() == 1,
                    "observation changed accepted queue ownership before completion");
            require(!accepted.closesEveryGapInCascade(0, submittedStamps, submittedGeometry, submittedKeys,
                            successorStamps, successorGeometry, successorKeys), "old projected inputs matched successor");
        }
        require(accepted.classify(original, GiDirectSourceGpuResources.STATUS_OK)
                        == GiDirectSourceCoordinator.AcceptedBatchState.COMPLETED_CURRENT,
                "old-grid completion did not retire against its own admitted identity");
        require(queue.completeBatch(accepted.epoch(), accepted.brickIds(), accepted.count())
                        == GiDirectDirtyQueue.CompletionResult.COMPLETED, "old completion lost ownership");
        accepted.publishTo(submittedStamps, submittedGeometry, submittedKeys);
        accepted.clear();
        queue.rotateEpoch(latest);
        queue.enqueue(latest, 20, 5);
        require(queue.completeBatch(original, ids, count) == GiDirectDirtyQueue.CompletionResult.STALE_EPOCH,
                "old completion wrote a latest-origin brick");
        require(queue.telemetry().pending() == 1 && queue.telemetry().inFlight() == 0
                        && queue.telemetry().algebraIsExact(), "stale receipt changed latest ownership");
        var stale = new GiDirectSourceCoordinator.AcceptedBatch();
        stale.admit(original, ids, count, desiredStamps, desiredGeometry, desiredKeys, 1, 107, 109, 0, 0);
        require(stale.classify(latest, GiDirectSourceGpuResources.STATUS_OK)
                        == GiDirectSourceCoordinator.AcceptedBatchState.STALE_COMPLETION,
                "cross-generation completion published current inputs");
        require(stale.classify(epoch(1, 2), GiDirectSourceGpuResources.STATUS_OK)
                        == GiDirectSourceCoordinator.AcceptedBatchState.STALE_COMPLETION,
                "new world with restarted child counters accepted old completion");
    }

    private static void severalScrollsKeepUntransferredWorldDirt() throws Exception {
        for (int cascade = 0; cascade < 3; cascade++) {
            int cell = GiDirectSourceLayout.cellSizeBlocks(cascade);
            int[] origin = {-16 * cell, -16 * cell, -16 * cell};
            int[] sourceWorld = {-6 * cell, -6 * cell, -6 * cell};
            long audit = 1L << 21, transfer = audit;
            for (int step = 1; step <= 3; step++) {
                int[] next = {origin[0] + 2 * cell, origin[1], origin[2]};
                audit = move(audit, cascade, origin, next);
                transfer = move(transfer, cascade, origin, next);
                origin = next;
                int worldBrick = GiDirectSourceLayout.brickIdForWorld(cascade,
                        origin[0], origin[1], origin[2], sourceWorld[0], sourceWorld[1], sourceWorld[2])
                        - cascade * 64;
                require((transfer & (1L << worldBrick)) != 0 && (audit & (1L << worldBrick)) != 0,
                        "UNTRANSFERRED_WORLD_DIRT_LOST cascade=" + cascade + " scroll=" + step
                                + " expected_local_brick=" + worldBrick + " retained_mask="
                                + Long.toHexString(transfer));
                transfer = GiDirectSourceCoordinator.untransferredAffectedMaskAfterPlan(
                        transfer, 1L << 21, false, true);
                audit = GiDirectSourceCoordinator.cumulativeAffectedMaskAfterAcknowledgement(
                        audit, 1L << 21, false, true);
                require((transfer & (1L << worldBrick)) != 0 && (audit & (1L << worldBrick)) != 0,
                        "stale acknowledgement erased current-world dirt");
            }
            long currentPlan = transfer;
            transfer = GiDirectSourceCoordinator.untransferredAffectedMaskAfterPlan(
                    transfer, currentPlan, true, true);
            require(transfer == 0 && audit != 0, "transfer and completion ownership were conflated");
            audit = GiDirectSourceCoordinator.cumulativeAffectedMaskAfterAcknowledgement(
                    audit, audit, true, false);
            require(audit != 0, "partial current completion cleared audit dirt");
            audit = GiDirectSourceCoordinator.cumulativeAffectedMaskAfterAcknowledgement(audit, audit, true, true);
            require(audit == 0, "fully exact current acknowledgement did not clear audit dirt");
        }
    }

    private static void geometryReplayAllCascadeDirtSurvivesOriginOnlyScroll() throws Exception {
        for (int cascade = 0; cascade < 3; cascade++) {
            int cell = GiDirectSourceLayout.cellSizeBlocks(cascade);
            int[] before = {-16 * cell, -16 * cell, -16 * cell};
            int[] after = {before[0] + 8 * cell, before[1], before[2]};
            long replayDirt = -1L;
            long reprojected = move(replayDirt, cascade, before, after)
                    | GiDirectSourceCoordinator.newlyExposedBrickMask(cascade,
                    before[0], before[1], before[2], after[0], after[1], after[2]);
            require(reprojected == -1L,
                    "full G3 replay dirt did not survive origin-only scroll cascade=" + cascade);
            long afterPartialG6Plan = GiDirectSourceCoordinator.untransferredAffectedMaskAfterPlan(
                    reprojected, 1L, true, true);
            require(afterPartialG6Plan == reprojected,
                    "partial G6 admission consumed replay dirt cascade=" + cascade);
            long afterIncompleteAck = GiDirectSourceCoordinator.cumulativeAffectedMaskAfterAcknowledgement(
                    reprojected, reprojected, true, false);
            require(afterIncompleteAck == reprojected,
                    "incomplete G6 exactness cleared replay dirt cascade=" + cascade);
            long afterExactAck = GiDirectSourceCoordinator.cumulativeAffectedMaskAfterAcknowledgement(
                    reprojected, reprojected, true, true);
            require(afterExactAck == 0L,
                    "fully exact G6 acknowledgement did not retire replay dirt cascade=" + cascade);
        }
    }

    private static void exhaustiveWorldCellContainment() throws Exception {
        long checks = 0;
        for (int cascade = 0; cascade < 3; cascade++) {
            int cell = GiDirectSourceLayout.cellSizeBlocks(cascade);
            int[] old = {-32 * cell, -16 * cell, 0};
            for (int[] delta : new int[][] {{2,0,0},{-2,0,0},{2,-2,2},{-8,8,-8},{32,0,0}}) {
                int[] next = {old[0]+delta[0]*cell, old[1]+delta[1]*cell, old[2]+delta[2]*cell};
                for (int brick = 0; brick < 64; brick++) {
                    long result = move(1L << brick, cascade, old, next);
                    long expected = 0;
                    for (int z=0; z<8; z++) for (int y=0; y<8; y++) for (int x=0; x<8; x++) {
                        int wx = old[0] + ((brick&3)*8+x)*cell;
                        int wy = old[1] + (((brick>>2)&3)*8+y)*cell;
                        int wz = old[2] + ((brick>>4)*8+z)*cell;
                        int mapped = GiDirectSourceLayout.brickIdForWorld(cascade,
                                next[0],next[1],next[2],wx,wy,wz);
                        if (mapped >= 0) expected |= 1L << (mapped - cascade * 64);
                        checks++;
                    }
                    require(result == expected, "world-cell intersection differs cascade="+cascade+" brick="+brick);
                }
                require(move(0,cascade,old,next)==0, "empty dirt manufactured an invalidation");
            }
            require(move(Long.MIN_VALUE,cascade,old,old)==Long.MIN_VALUE,
                    "same-grid sign-bit mask changed");
            require(move(1,cascade,new int[]{Integer.MIN_VALUE,0,0},
                            new int[]{Integer.MAX_VALUE,0,0})==0
                            || cascade != 0, "extreme origin difference wrapped into overlap");
            if (cell > 1) {
                require(move(1,cascade,old,new int[]{old[0]+1,old[1],old[2]})==-1L,
                        "unaligned nonempty dirt was published as exact");
            }
        }
        System.out.println("G3_SCROLL_WORLD_CELLS checks="+checks+" status=PASS");
    }

    private static void productionRetirementAndReprojectionAreWired() throws Exception {
        String source = Files.readString(Path.of("src/main/java/com/metallum/client/gi/source/GiDirectSourceCoordinator.java"));
        int retire = source.indexOf("int retirementStatus = retireAcceptedBatch();");
        int rotate = source.indexOf("boolean epochChanged = !nextEpoch.equals(this.activeEpoch);");
        require(retire >= 0 && retire < rotate, "production observes new grid before accepted writer retirement");
        String branch = source.substring(source.indexOf("if (structuralReset) {", rotate),
                source.indexOf("this.metadataRelabelPending = metadataOnlyRollover", rotate));
        require(branch.contains("reprojectLiveAffectedMasks(this.activeOrigins, this.nextOrigins)")
                        && branch.indexOf("reprojectLiveAffectedMasks") < branch.indexOf("enqueueRotatedBricks"),
                "production remap is not applied before newly marked current-grid dirt");
    }

    public static void main(String[] args) throws Exception {
        delayedAcceptedBatchRetiresBeforeLatestGrid();
        severalScrollsKeepUntransferredWorldDirt();
        geometryReplayAllCascadeDirtSurvivesOriginOnlyScroll();
        exhaustiveWorldCellContainment();
        productionRetirementAndReprojectionAreWired();
        System.out.println("G3_SCROLL_AFFECTED_OWNERSHIP delayed_completion=true scrolls=3 cascades=3 stale_world_rejected=true status=PASS");
    }
}
