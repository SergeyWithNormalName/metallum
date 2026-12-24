package com.metallum.client.lighting.reflection.geometry;

import net.minecraft.core.SectionPos;
import java.lang.management.ManagementFactory;

/** CPU allocation regression probe for the production accepted-source proof lookup. */
public final class GeometryReflectionLongKeyCpuTests {
    private static final int WARMUP_ITERATIONS = 250_000;
    private static final int MEASURE_ITERATIONS = 500_000;
    private static volatile long proofSink;

    private GeometryReflectionLongKeyCpuTests() {}

    public static void main(String[] args) {
        if (!GeometryReflectionRuntime.layoutEnabled()
                || GeometryReflectionRuntime.profileMode() != GeometryReflectionRuntime.ProfileMode.FULL)
            throw new AssertionError("primitive-key probe requires the FULL reflection profile");

        java.lang.management.ThreadMXBean platformBean = ManagementFactory.getThreadMXBean();
        if (!(platformBean instanceof com.sun.management.ThreadMXBean allocationBean)
                || !allocationBean.isThreadAllocatedMemorySupported())
            throw new AssertionError("Thread allocation telemetry is unavailable");
        allocationBean.setThreadAllocatedMemoryEnabled(true);

        GeometryReflectionScene scene = GeometryReflectionScene.global();
        scene.suspend();
        try {
            Object world = new Object();
            scene.camera(world, 48.0, 0.0, 48.0);

            long zeroKey = SectionPos.asLong(0, 0, 0);
            GeometryReflectionScene.Stamp zeroStamp = scene.begin(world, zeroKey);
            scene.publish(new GeometryReflectionScene.Candidate(zeroStamp, new float[0][], true, null));

            long key = SectionPos.asLong(3, 0, 3); // Deliberately outside Long.valueOf's cache.
            GeometryReflectionScene.Stamp stamp = scene.begin(world, key);
            scene.publish(new GeometryReflectionScene.Candidate(stamp, new float[0][], true, null));

            synchronized (scene) {
                if (zeroKey != 0L || !scene.sourceCellProofCurrent(zeroKey, zeroStamp.task(), zeroStamp.sourceEpoch()))
                    throw new AssertionError("zero long-key proof setup failed");
                if (!scene.sourceCellProofCurrent(key, stamp.task(), stamp.sourceEpoch()))
                    throw new AssertionError("accepted source proof setup failed");

                runProofLookups(scene, key, stamp.task(), stamp.sourceEpoch(), WARMUP_ITERATIONS);
                long threadId = Thread.currentThread().threadId();
                long beforeBytes = allocationBean.getThreadAllocatedBytes(threadId);
                long beforeNanos = System.nanoTime();
                long accepted = runProofLookups(scene, key, stamp.task(), stamp.sourceEpoch(), MEASURE_ITERATIONS);
                long elapsedNanos = System.nanoTime() - beforeNanos;
                long allocatedBytes = allocationBean.getThreadAllocatedBytes(threadId) - beforeBytes;
                double nsPerLookup = elapsedNanos / (double) MEASURE_ITERATIONS;
                double bytesPerLookup = allocatedBytes / (double) MEASURE_ITERATIONS;
                if (accepted != MEASURE_ITERATIONS || allocatedBytes > 1024L)
                    throw new AssertionError("source proof lookup regressed: accepted=" + accepted
                            + " allocatedBytes=" + allocatedBytes + " ns/lookup=" + nsPerLookup);
                System.out.printf("REFLECTION_LONG_KEY_CPU_PROBE iterations=%d accepted=%d allocated_bytes=%d "
                                + "bytes_per_lookup=%.6f ns_per_lookup=%.2f%n",
                        MEASURE_ITERATIONS, accepted, allocatedBytes, bytesPerLookup, nsPerLookup);
            }
        } finally {
            scene.suspend();
        }
    }

    private static long runProofLookups(GeometryReflectionScene scene, long key, long task, long epoch,
            int iterations) {
        long accepted = 0L;
        for (int i = 0; i < iterations; i++)
            if (scene.sourceCellProofCurrent(key, task, epoch)) accepted++;
        proofSink = accepted;
        return proofSink;
    }
}
