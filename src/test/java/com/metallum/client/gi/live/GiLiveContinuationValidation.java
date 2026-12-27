package com.metallum.client.gi.live;

import com.metallum.client.gi.semantic.GiSemanticTransportFieldView;
import com.metallum.client.gi.source.GiDirectSourceCoordinator;
import com.metallum.client.metal.render.mtl.MTLCommandBuffer;
import com.metallum.client.metal.render.mtl.MTLCommandQueue;

import java.lang.foreign.MemorySegment;
import java.util.Arrays;

/** Exercise admission before the GPU has had any opportunity to finish the first packet. */
public final class GiLiveContinuationValidation {
    private GiLiveContinuationValidation() {}

    public static void finishNear(MTLCommandQueue queue, GiLiveGpuResources live,
                                  GiLiveEpoch epoch, GiSemanticTransportFieldView field,
                                  GiDirectSourceCoordinator.LiveSource source, int timeoutMs) {
        // Deliberately send the positive control region in the middle packet.
        long[] masks = {0xffffL << 32, 0xffffL << 16, 0xffffL << 48};
        MTLCommandBuffer[] commands = new MTLCommandBuffer[masks.length];
        long dispatches = live.stats().transportDispatches();
        try {
            for (int i = 0; i < masks.length; ++i) {
                var cb = queue.makeCommandBuffer("G6 concurrent fixture " + i);
                commands[i] = cb;
                if (i == 1) {
                    require(encode(live, cb, 0, epoch, source, field, masks[i], true)
                            == GiLiveLayout.STATUS_BUSY, "reused an occupied slot");
                    require(encode(live, cb, i, epoch, source, field, masks[0], true)
                            == GiLiveLayout.STATUS_BUSY, "accepted conflicting bricks");
                }
                require(encode(live, cb, i, epoch, source, field, masks[i], i != 0)
                        == GiLiveLayout.STATUS_OK, "rejected disjoint write " + i);
                var pending = live.stats();
                require(pending.buildInFlight() && (pending.readyMask() & 1) == 0
                                && pending.transportDispatches() == dispatches,
                        "published uncommitted work");
            }
        } finally {
            try {
                for (var cb : commands) if (cb != null) cb.commit();
                for (var cb : commands) {
                    if (cb != null) require(cb.waitUntilCompleted(timeoutMs), "GPU timeout");
                }
            } finally {
                for (var cb : commands) if (cb != null) cb.close();
            }
        }
        var settled = live.stats();
        require(!settled.buildInFlight() && (settled.readyMask() & 1) != 0
                        && settled.transportDispatches() == dispatches + masks.length,
                "missing completion or exact coverage");
    }

    private static int encode(GiLiveGpuResources live, MTLCommandBuffer cb, int slot,
                              GiLiveEpoch epoch, GiDirectSourceCoordinator.LiveSource source,
                              GiSemanticTransportFieldView field, long mask, boolean continuation) {
        return live.encodeBricks(cb.handle(), MemorySegment.NULL, slot, epoch, source, field,
                mask, Long.bitCount(mask), 0L, false, false, false, continuation);
    }

    public static void compare(GiLiveGpuResources.DebugProbeCapture expected,
                               GiLiveGpuResources.DebugProbeCapture actual) {
        var sequential = expected.samples();
        var grouped = actual.samples();
        require(expected.sampleValidMask() == actual.sampleValidMask()
                        && expected.readyMask() == actual.readyMask()
                        && expected.receiverVisibleMask() == actual.receiverVisibleMask()
                        && Arrays.equals(expected.receiverOrigins(), actual.receiverOrigins())
                        && sequential.length == grouped.length,
                "receiver coverage changed");
        for (int i = 0; i < grouped.length; i++) {
            var a = sequential[i];
            var b = grouped[i];
            require(a.cascade() == b.cascade() && a.worldX() == b.worldX()
                            && a.worldY() == b.worldY() && a.worldZ() == b.worldZ()
                            && a.flags() == b.flags() && a.confidence() == b.confidence()
                            && a.surfaceCoverage() == b.surfaceCoverage()
                            && Arrays.equals(a.faceIrradiance(), b.faceIrradiance()),
                    "receiver differs from serial at " + i);
        }
        System.out.println("G6 concurrent writes match the serial receiver at " + grouped.length + " probes");
    }

    private static void require(boolean success, String reason) {
        if (!success) throw new AssertionError("G6 continuation: " + reason);
    }
}
