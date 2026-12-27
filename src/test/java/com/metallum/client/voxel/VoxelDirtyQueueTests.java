package com.metallum.client.voxel;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.Random;

/** Standalone CPU oracle for exact-key pruning; requires only VoxelDirtyQueue and the JDK. */
public final class VoxelDirtyQueueTests {
    private VoxelDirtyQueueTests() {
    }

    public static void main(final String[] args) {
        boundedPacking();
        editsDuringAgedRefill();
        exactLifecycleKey();
        randomizedEquivalence();
        scrollBacklogReproduction(256, 128);
        scrollBacklogReproduction(1_984, 448);
        scrollBacklogReproduction(3_072, 1_536);
        scrollBacklogReproduction(6_192, 1_008);
        System.out.println("VoxelDirtyQueue exact-discard CPU tests passed");
    }

    private static void editsDuringAgedRefill() {
        VoxelDirtyQueue queue = new VoxelDirtyQueue(1024, 8, OptionalLong.empty(), 240);
        for (int i = 0; i < 768; i++) queue.offer(key(1, 1, i), VoxelDirtyQueue.Priority.NORMAL, 1);
        queue.advanceTo(300);
        // Include both a new edit and promotion of an existing refill entry.
        queue.offer(key(1, 1, 767), VoxelDirtyQueue.Priority.CRITICAL, 1);
        queue.offer(key(1, 1, 768), VoxelDirtyQueue.Priority.CRITICAL, 1);
        List<VoxelDirtyQueue.DirtyBrick> processed = new ArrayList<>();
        queue.packAvailable(64, 0, processed::add);
        for (int turn = 0; turn < 4; turn++) {
            queue.packAvailable(64, 1, processed::add);
        }
        require(processed.stream().map(VoxelDirtyQueue.DirtyBrick::key).toList().equals(List.of(
                        key(1, 1, 767), key(1, 1, 0), key(1, 1, 768), key(1, 1, 1))),
                "a saturated refill must progress alongside edits even with one worker slot");
        require(queue.size() == 765 && queue.telemetry().processed() == 4,
                "edit admission must not expand the drain budget or drop work");
    }

    private static void boundedPacking() {
        VoxelDirtyQueue queue = queue(128);
        for (int i = 0; i < 128; i++) queue.offer(key(1, 1, i), VoxelDirtyQueue.Priority.NORMAL, 1);
        int[] inspected = {0};
        queue.packAvailable(64, 2, brick -> {
            if (++inspected[0] > 3) return true;
            queue.defer(brick);
            return false;
        });
        require(inspected[0] == 5 && queue.telemetry().processed() == 5,
                "lookahead consumed slots or counted untouched work");
        require(queue.drainActualCount(1).bricks().getFirst().key().equals(key(1, 1, 5)),
                "unvisited queue lost FIFO order");
        queue.packAvailable(64, 2, brick -> { queue.defer(brick); inspected[0]++; return false; });
        require(inspected[0] == 69 && queue.drainForAsyncPacking(128).actualCount() == 125,
                "blocked sources must honor scan limit without losing work");
    }

    private static VoxelDirtyQueue queue(final int capacity) {
        return new VoxelDirtyQueue(capacity, 8, OptionalLong.empty(), 180);
    }

    private static VoxelDirtyQueue.BrickKey key(final long world, final long clipmap, final int x) {
        return new VoxelDirtyQueue.BrickKey(world, clipmap, 0, x, 0, 0);
    }

    private static void exactLifecycleKey() {
        VoxelDirtyQueue queue = queue(8);
        VoxelDirtyQueue.BrickKey old = key(1, 1, 0);
        VoxelDirtyQueue.BrickKey replacement = key(1, 2, 0);
        VoxelDirtyQueue.BrickKey nextWorld = key(2, 1, 0);
        queue.offer(old, VoxelDirtyQueue.Priority.NORMAL, 1);
        queue.offer(replacement, VoxelDirtyQueue.Priority.HIGH, 2);
        queue.offer(nextWorld, VoxelDirtyQueue.Priority.CRITICAL, 3);
        require(queue.discard(key(1, 1, 0)) == 1, "equal key object must remove old work");
        VoxelDirtyQueue.Telemetry after = queue.telemetry();
        require(queue.discard(old) == 0 && after.equals(queue.telemetry()),
                "missing key must be a complete no-op");
        require(queue.size() == 2 && after.discardedStale() == 1,
                "exact discard changed another generation or its counter");
        require(queue.drainActualCount().bricks().stream().map(VoxelDirtyQueue.DirtyBrick::key)
                        .toList().equals(List.of(nextWorld, replacement)),
                "surviving generations/order changed");
        try {
            queue.discard(null);
            throw new AssertionError("null key was accepted");
        } catch (NullPointerException expected) {
            // Match discardIf's non-null contract.
        }
    }

    private static void randomizedEquivalence() {
        Random random = new Random(0x5ca1ab1eL);
        VoxelDirtyQueue scanned = queue(96);
        VoxelDirtyQueue exact = queue(96);
        long tick = 0;
        for (int operation = 0; operation < 20_000; operation++) {
            VoxelDirtyQueue.BrickKey key = key(random.nextInt(3), random.nextInt(4), random.nextInt(32));
            switch (random.nextInt(7)) {
                case 0, 1 -> {
                    VoxelDirtyQueue.Priority priority = VoxelDirtyQueue.Priority.values()[random.nextInt(4)];
                    long estimate = 1 + random.nextInt(100);
                    require(scanned.offer(key, priority, estimate).equals(exact.offer(key, priority, estimate)),
                            "offer/coalesce/capacity differs");
                }
                case 2 -> require(scanned.discardIf(key::equals) == exact.discard(key),
                        "exact discard differs from predicate oracle");
                case 3 -> {
                    tick += random.nextInt(80);
                    scanned.advanceTo(tick);
                    exact.advanceTo(tick);
                }
                case 4, 5, 6 -> {
                    int requested = random.nextInt(17);
                    VoxelDirtyQueue.Drain before = scanned.drainForAsyncPacking(requested);
                    VoxelDirtyQueue.Drain after = exact.drainForAsyncPacking(requested);
                    require(before.equals(after), "priority/FIFO/starvation/lease differs");
                    for (VoxelDirtyQueue.DirtyBrick brick : before.bricks()) {
                        if (operation % 3 == 0) {
                            require(scanned.requeue(brick).equals(exact.requeue(brick)), "retry differs");
                        } else if (operation % 3 == 1) {
                            require(scanned.defer(brick).equals(exact.defer(brick)), "defer differs");
                        }
                    }
                }
                default -> throw new AssertionError();
            }
            require(scanned.telemetry().equals(exact.telemetry()),
                    "telemetry differs at operation " + operation);
        }
        require(scanned.drainForAsyncPacking(96).equals(exact.drainForAsyncPacking(96)),
                "final survivors differ");
    }

    private static void scrollBacklogReproduction(final int pending, final int stale) {
        VoxelDirtyQueue scanned = queue(pending);
        VoxelDirtyQueue exact = queue(pending);
        List<VoxelDirtyQueue.BrickKey> keys = new ArrayList<>(pending);
        for (int i = 0; i < pending; i++) {
            VoxelDirtyQueue.BrickKey key = key(1, 1, i);
            keys.add(key);
            VoxelDirtyQueue.Priority priority = VoxelDirtyQueue.Priority.values()[i % 4];
            scanned.offer(key, priority, i + 1L);
            exact.offer(key, priority, i + 1L);
        }
        scanned.advanceTo(200);
        exact.advanceTo(200);
        long[] visits = {0};
        for (int i = 0; i < stale; i++) {
            VoxelDirtyQueue.BrickKey key = keys.get(i);
            require(scanned.discardIf(candidate -> {
                visits[0]++;
                return key.equals(candidate);
            }) == exact.discard(key), "scroll pruning differs");
        }
        long expected = (long) stale * pending - (long) stale * (stale - 1) / 2;
        require(visits[0] == expected, "predicate scan count differs");
        require(scanned.telemetry().equals(exact.telemetry()), "scroll telemetry differs");
        require(scanned.drainForAsyncPacking(pending).equals(exact.drainForAsyncPacking(pending)),
                "scroll survivors/lease metadata differ");
        System.out.printf("pending=%d stale=%d baseline_predicate_visits=%d candidate_exact_removals=%d%n",
                pending, stale, visits[0], stale);
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) throw new AssertionError(message);
    }
}
