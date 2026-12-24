package com.metallum.client.metal.render;

import com.metallum.client.lighting.reflection.geometry.GeometryReflectionEntityTextureArray.Material;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionMesh;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionRangeConfig;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionTerrainPage;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** CPU-only lifecycle contract for immutable guard slots and renderer completion. */
public final class GeometryReflectionGuardSlotPoolTests {
    public static void main(String[] args) throws Exception {
        int depth = readProductionQueueDepth();
        check(legacyCallbackReuseStallsAtExtraSubmit(depth) == depth,
                "old destruction callback policy reproduces the avoidable post-completion stall");
        check(watermarkReuseSustainsUpdates(depth, depth) == -1,
                "last-use watermark reuses a three-slot pool before the following submit");
        check(watermarkReuseSustainsUpdates(depth, depth + 1) == -1,
                "one bounded staging slot sustains a further same-submit revision");
        sameSubmitRevisionAndUnusedSlotLifetimes(depth);
        smallUploadsDoNotSplitTheOnlyLargeGap();
        waterHandoffUsesOnlyTraversalMetadata();
        fragmentedCanopyRetainsEveryMaterial();
        copiedModelTextureSurvivesLayerCompaction();
        residentModelSlicesSurviveFullPool(depth);
        sourceLifecycleContracts();
        System.out.println("GEOMETRY_REFLECTION_GUARD_SLOT_POOL PASS queue_depth=" + depth
                + " fixed_slots=" + (depth + 1) + " exact_watermark=true same_submit_revisions=true");
    }

    private static void waterHandoffUsesOnlyTraversalMetadata() {
        float[] words = {1, 2, 3, 1, 0, 0, 1234, 0, 42};
        MemorySegment header = MemorySegment.ofArray(words);
        GeometryReflectionPagedTerrainGpu.writeDirectoryMetadata(header, 17, 0, false, 5);
        check(words[6] == 1234, "cell-grid reference base survives directory publication");
        GeometryReflectionPagedTerrainGpu.writeDirectoryMetadata(header, 17, 9, true, 0x1000006L);
        float radius = GeometryReflectionRangeConfig.HALF_XZ_SECTIONS * 16f;
        check(Arrays.equals(words, new float[] {1, 2, 3, 1, 17, 9, radius, 6, 42}),
                "directory[1].z is the field half-width in blocks, distinct from the ray range");
    }

    private static void smallUploadsDoNotSplitTheOnlyLargeGap() {
        long canopy = GeometryReflectionPagedTerrainGpu.slotBytes(3_612_144);
        check(canopy == GeometryReflectionPagedTerrainGpu.slotBytes(3_613_680)
                        && canopy >= 3_613_680 && canopy < 3_612_144 + 3_612_144 / 32,
                "near-identical canopy replacements use interchangeable, bounded slots");
        var free = new java.util.TreeMap<Long, Long>();
        free.put(0L, 4096L);
        free.put(8192L, 1152L);
        free.put(12288L, 512L);
        check(GeometryReflectionPagedTerrainGpu.reserve(free, 512L) == 12288L,
                "an exact free range should be reused first");
        check(GeometryReflectionPagedTerrainGpu.reserve(free, 1024L) == 8192L
                        && free.get(9216L) == 128L,
                "a small replacement leaves the largest gap intact");
        check(GeometryReflectionPagedTerrainGpu.reserve(free, 4096L) == 0L
                        && GeometryReflectionPagedTerrainGpu.reserve(free, 256L) == null
                        && free.size() == 1 && free.get(9216L) == 128L,
                "a large canopy fits and a failed allocation consumes no free range");
    }

    private static void fragmentedCanopyRetainsEveryMaterial() {
        float[][] triangles = new float[2051][GeometryReflectionMesh.TRIANGLE_FLOATS];
        for (int i = 0; i < triangles.length; i++) {
            float[] triangle = triangles[i];
            triangle[0] = triangle[4] = triangle[8] = i / 256f;
            triangle[5] = triangle[10] = 1f;
            triangle[12] = i + 0.5f;
            triangle[13] = -0.0f;
        }
        var page = GeometryReflectionTerrainPage.build(0, 0, 0, triangles);
        long recordBytes = 27L * Float.BYTES;
        long chunk = 2048L * recordBytes;
        long head = (page.traversalPartBytes(0) + 15) & -16L;
        long tail = (3 * recordBytes + 15) & -16L;
        var free = new java.util.TreeMap<Long, Long>();
        free.put(0L, chunk);
        free.put(chunk + 16, head);
        var before = new java.util.TreeMap<>(free);
        check(GeometryReflectionPagedTerrainGpu.reserveParts(free, page) == null && free.equals(before),
                "a failed final chunk must roll back both earlier reservations");
        free.put(chunk + head + 32, tail);
        before.putAll(free);
        check(GeometryReflectionPagedTerrainGpu.reserve(free, page.byteLength()) == null,
                "no gap can hold this page intact");
        long[] parts = GeometryReflectionPagedTerrainGpu.reserveParts(free, page);
        check(parts != null && parts.length == 3 && free.isEmpty(), "split across all three gaps");
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment contiguous = arena.allocate(page.byteLength(), 16);
            MemorySegment scattered = arena.allocate(chunk + head + tail + 32, 16);
            scattered.fill((byte) 0x55);
            page.copyTraversalStreamsTo(contiguous, 0);
            page.copyTraversalStreamsTo(scattered, parts[0], parts);
            long header = parts[0] / Float.BYTES;
            int shift = -(int) scattered.getAtIndex(ValueLayout.JAVA_FLOAT, header + 6);
            check(shift == 11, "2,048 material records per chunk");
            long hot = page.traversalPartBytes(0);
            check(contiguous.asSlice(48, hot - 48).mismatch(scattered.asSlice(parts[0] + 48, hot - 48)) == -1,
                    "nodes and all positions stay bit-identical");
            for (int i = 0; i < triangles.length; i++) {
                long delta = (long) scattered.getAtIndex(ValueLayout.JAVA_FLOAT, header + 8 + (i >> shift));
                long offset = parts[0] + 16 * delta + (i & ((1 << shift) - 1)) * recordBytes;
                check(contiguous.asSlice(hot + i * recordBytes, recordBytes)
                                .mismatch(scattered.asSlice(offset, recordBytes)) == -1,
                        "the GPU address must resolve the original material bits across both gaps");
            }
            check(scattered.get(ValueLayout.JAVA_BYTE, chunk) == 0x55
                    && scattered.get(ValueLayout.JAVA_BYTE, parts[0] + head) == 0x55, "keep neighbouring data intact");
        }
        GeometryReflectionPagedTerrainGpu.releaseParts(free, page, parts);
        check(free.equals(before), "a retired page returns all parts exactly once");

        float[][] more = Arrays.copyOf(triangles, 3000);
        Arrays.fill(more, triangles.length, more.length, triangles[0]);
        var larger = GeometryReflectionTerrainPage.build(0, 0, 0, more);
        long combined = larger.traversalPartBytes(0) + larger.traversalPartBytes(2);
        free.clear();
        free.put(0L, chunk);
        free.put(chunk + 16, combined);
        parts = GeometryReflectionPagedTerrainGpu.reserveParts(free, larger);
        check(parts != null && parts[1] == 0L && free.isEmpty(),
                "reserve the full chunk before placing two smaller parts in the same gap");
    }

    private static void copiedModelTextureSurvivesLayerCompaction() {
        Object identity = new Object();
        Material removedOwner = new Material("test:removed", 64, 64, 1, "skin", 2, new Object());
        Material retainedSkin = new Material("test:player", 64, 64, 1, "skin", 2, identity);
        List<Material> previousArray = List.of(removedOwner, retainedSkin);
        check(GeometryReflectionDynamicModelGpu.copiedModelLayer(retainedSkin, previousArray, 0b11) == 1,
                "an immutable skin can move from layer one to layer zero without its original texture");
        check(GeometryReflectionDynamicModelGpu.copiedModelLayer(retainedSkin, previousArray, 0b01) == -1,
                "a layer whose upload failed cannot be reused");
        Material reloadedSkin = new Material("test:player", 64, 64, 1, "skin", 3, identity);
        check(GeometryReflectionDynamicModelGpu.copiedModelLayer(reloadedSkin, previousArray, 0b11) == -1,
                "array copies cannot cross a texture reload");
    }

    private static void residentModelSlicesSurviveFullPool(int depth) {
        var pool = new GeometryReflectionGuardSlotPool(depth + 1);
        int current = depth;
        for (int slot = 0; slot <= depth; slot++) {
            pool.publish(slot);
            pool.noteUse(slot, 42);
            if (slot != current) pool.retire(slot);
        }
        check(pool.findWritableSlot(current) == -1, "the active submit pins every physical slot");
        var removed = new Material("test:removed", 64, 64, 1, "skin", 1, new Object());
        var sheep = new Material("test:sheep", 64, 32, 1, "skin", 1, new Object());
        var wool = new Material("test:wool", 64, 32, 1, "skin", 1, new Object());
        var player = new Material("test:player", 64, 64, 1, "skin", 1, new Object());
        var arriving = new Material("test:pig", 32, 32, 1, "skin", 1, new Object());
        var resident = List.of(removed, sheep, wool, player);
        check(GeometryReflectionDynamicModelGpu.residentModelArraySlices(
                        List.of(player, arriving, wool, sheep), resident, 0b1111) == 0b1110,
                "physical layers for all still-present owners survive request reordering with nowhere to write");
        check(GeometryReflectionDynamicModelGpu.residentModelArraySlices(
                        List.of(player, sheep, wool), resident, 0b1111) == 0b1110,
                "removing an owner needs no texture-array replacement");
        check(GeometryReflectionDynamicModelGpu.residentModelArraySlices(
                        List.of(player, sheep, wool), resident, 0b1011) == 0b1010,
                "an inactive resident physical slice cannot certify its wanted texture");
    }

    private static int readProductionQueueDepth() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/com/metallum/client/metal/render/MetalCommandEncoder.java"));
        Matcher matcher = Pattern.compile("MAX_SUBMITS_IN_FLIGHT\\s*=\\s*(\\d+)").matcher(source);
        check(matcher.find(), "read the production Metal queue depth");
        int wait = source.indexOf("awaitSubmitCompletion(currentSubmitIndex - MAX_SUBMITS_IN_FLIGHT");
        int rotate = source.indexOf("destroyQueue.rotate()", wait);
        check(wait >= 0 && rotate > wait, "renderer advances destruction only after waiting for the oldest submit");
        return Integer.parseInt(matcher.group(1));
    }

    private static int legacyCallbackReuseStallsAtExtraSubmit(int depth) {
        boolean[] reusable = new boolean[depth];
        Arrays.fill(reusable, true);
        int[] callbackReleaseSubmit = new int[depth];
        Arrays.fill(callbackReleaseSubmit, Integer.MAX_VALUE);
        int current = 0;
        reusable[current] = false;
        for (int submit = 1; submit < 200; submit++) {
            int replacement = findReusable(reusable, current);
            if (replacement < 0) return submit;
            reusable[replacement] = false;
            int retired = current;
            current = replacement;
            // The generic three-bucket callback is queued by the replacement submit and
            // is drained only after another full ring rotation, despite completion earlier.
            callbackReleaseSubmit[retired] = submit + depth - 1;
            for (int slot = 0; slot < depth; slot++) {
                if (callbackReleaseSubmit[slot] <= submit) {
                    reusable[slot] = true;
                    callbackReleaseSubmit[slot] = Integer.MAX_VALUE;
                }
            }
        }
        return -1;
    }

    private static int watermarkReuseSustainsUpdates(int queueDepth, int slotCount) {
        GeometryReflectionGuardSlotPool pool = new GeometryReflectionGuardSlotPool(slotCount);
        int current = pool.findWritableSlot(-1);
        pool.publish(current);
        long completedThrough = -1L;
        for (long submit = 0; submit < 240; submit++) {
            pool.advanceCompleted(completedThrough);
            if (submit > 0) {
                int replacement = pool.findWritableSlot(current);
                if (replacement < 0) return (int) submit;
                pool.publish(replacement);
                int retired = current;
                current = replacement;
                pool.retire(retired);
            }
            pool.noteUse(current, submit);
            // Matches the existing post-commit await target: currentSubmitIndex - depth.
            completedThrough = Math.max(completedThrough, submit - queueDepth + 1L);
            pool.advanceCompleted(completedThrough);
        }
        return -1;
    }

    private static void sameSubmitRevisionAndUnusedSlotLifetimes(int queueDepth) {
        GeometryReflectionGuardSlotPool pool = new GeometryReflectionGuardSlotPool(queueDepth + 1);

        int neverBound = pool.findWritableSlot(-1);
        pool.publish(neverBound);
        pool.retire(neverBound);
        check(pool.isReusable(neverBound), "a retired plan with no native reader needs no completion wait");

        int current = pool.findWritableSlot(-1);
        pool.publish(current);
        long submit = 27L;
        for (int revision = 0; revision < 3; revision++) {
            pool.noteUse(current, submit);
            int next = pool.findWritableSlot(current);
            check(next >= 0, "four fixed slots cover three changed plans in this submit");
            pool.publish(next);
            int retired = current;
            current = next;
            pool.retire(retired);
            check(!pool.isReusable(retired), "a current-submit reader pins its immutable slot");
        }
        check(pool.findWritableSlot(current) == -1,
                "a fourth changed plan fails closed while all prior versions have current-submit readers");
        pool.advanceCompleted(submit - 1L);
        check(pool.findWritableSlot(current) == -1, "completion before the last reader cannot release slots");
        pool.advanceCompleted(submit);
        check(pool.findWritableSlot(current) >= 0, "successful completion releases all retired epochs");

        int repeatedPlanSlot = current;
        pool.noteUse(repeatedPlanSlot, submit + 1L);
        int firstWritable = pool.findWritableSlot(repeatedPlanSlot);
        for (int bind = 0; bind < 100; bind++) pool.noteUse(repeatedPlanSlot, submit + 1L);
        check(pool.findWritableSlot(repeatedPlanSlot) == firstWritable,
                "repeated binds of the same plan do not consume another slot");
    }

    private static void sourceLifecycleContracts() throws Exception {
        String encoder = Files.readString(Path.of(
                "src/main/java/com/metallum/client/metal/render/MetalCommandEncoder.java"));
        check(encoder.contains("if (completed) this.completedSubmitIndex = Math.max(this.completedSubmitIndex, submitIndex)"),
                "failed completion waits cannot advance the watermark");
        check(encoder.contains("long completedSubmitIndex()"), "guard owner exposes the successful completion watermark");

        String resources = Files.readString(Path.of(
                "src/main/java/com/metallum/client/metal/render/GeometryReflectionGpuResources.java"));
        check(resources.contains("new GeometryReflectionGuardSlotPool(MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT + 1)"),
                "production pool has one bounded staging slot beyond the queue depth");
        check(resources.contains("geometrySlots.advanceCompleted(commands.completedSubmitIndex())")
                        && resources.contains("geometrySlots.findWritableSlot(current)")
                        && resources.contains("geometrySlots.retire(retired)")
                        && resources.contains("geometrySlots.noteUse(current, submit)"),
                "the three full geometry slots retire by the watermark of their actual readers");
        String models = Files.readString(Path.of(
                "src/main/java/com/metallum/client/metal/render/GeometryReflectionDynamicModelGpu.java"));
        check(models.contains("modelArraySlots.noteUse(free, submit)")
                        && models.contains("modelArraySlots.noteUse(currentModelArray, submit)")
                        && models.contains("modelSlots.noteUse(currentModel, submit)"),
                "staged model texture copies and covering draws both pin their native resources");
        check(encoder.contains("&& !this.device.geometryReflectionModelsPending()"),
                "a new model capture must pass through preparation even when attachments are reused");
        int samePlan = resources.indexOf("if(plan==currentGuardPlan && modelSuppressionMask==currentModelSuppressionMask");
        int decision = resources.indexOf("scene.regionalModelDecisionCurrent(plan,currentGeneration,modelSuppressionMask)", samePlan);
        int allocate = resources.indexOf("guardSlots.findWritableSlot(currentGuard)", decision);
        check(samePlan >= 0 && decision > samePlan && allocate > decision,
                "unchanged repeated binds bypass allocation before checking slot pressure");
        int stage = resources.indexOf("if (guarded != null && guarded.guard().guardCount() > 0)");
        int exhausted = resources.indexOf("if (stagedGuard < 0) return", stage);
        int ack = resources.indexOf("scene.acknowledgeGuardedPublication(guarded)", stage);
        int swap = resources.indexOf("currentGuard = stagedGuard", ack);
        check(stage >= 0 && exhausted > stage && ack > exhausted && swap > ack,
                "guard slot exhaustion retains the old pair; validated ACK precedes pair swap");
        check(!resources.contains("queueForDestroy(()->guardSlots."),
                "guard reuse has no delayed generic callback that can cause an ABA release");
        check(resources.contains("source.regionalProtection()!=currentGuardPlan"),
                "captured Signed Metal plans are rejected after the plan identity changes");
        check(resources.contains("guardSlots.noteUse(currentGuard, commands.currentSubmitIndex())"),
                "ordinary and Signed Metal covering paths pin the renderer submit that reads the slot");
        check(!resources.contains("awaitSubmitCompletion"),
                "slot availability never polls or consumes a semaphore wait");
        String pool = Files.readString(Path.of(
                "src/main/java/com/metallum/client/metal/render/GeometryReflectionGuardSlotPool.java"));
        check(pool.contains("retiredEpoch[slot] == this.slotEpoch[slot]"),
                "a retired slot is releasable only for its current epoch");
        check(resources.contains("if (currentReflectionFrameValid == 0)")
                        && resources.contains("reflectionConsecutiveAllDisabledFrames++")
                        && resources.contains("reflectionLongestAllDisabledFrames = Math.max")
                        && resources.contains("all_disabled_run_max={}"),
                "longest blackout counts consecutive renderer frames with every bind disabled");
    }

    private static int findReusable(boolean[] reusable, int current) {
        for (int slot = 0; slot < reusable.length; slot++) {
            if (reusable[slot] && slot != current) return slot;
        }
        return -1;
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
