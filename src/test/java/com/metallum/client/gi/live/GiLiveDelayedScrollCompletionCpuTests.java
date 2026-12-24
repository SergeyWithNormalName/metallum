package com.metallum.client.gi.live;

import com.metallum.client.gi.semantic.GiSemanticController;
import com.metallum.client.gi.semantic.GiSemanticCoordinates;
import com.metallum.client.gi.semantic.GiSemanticTransportFieldView;
import java.lang.foreign.Arena;
import java.lang.foreign.ValueLayout;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** Completion ownership and real semantic packet freshness after several observed scrolls. */
public final class GiLiveDelayedScrollCompletionCpuTests {
    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static GiLiveEpoch epoch(long version, GiSemanticTransportFieldView field) {
        return new GiLiveEpoch(version, field.world().dimensionId(), field.worldGeneration(),
                field.resourceEpoch(), field.materialEpoch(), field.clipmapGeneration(),
                field.paletteGeneration(), field.contentGeneration(), 1, 1, 1,
                new GiLiveEpoch.Origin(field.originComponent(0),field.originComponent(1),field.originComponent(2)),
                new GiLiveEpoch.Origin(field.originComponent(3),field.originComponent(4),field.originComponent(5)),
                new GiLiveEpoch.Origin(field.originComponent(6),field.originComponent(7),field.originComponent(8)));
    }

    private static void publishEmpty(GiSemanticController controller, Object world, int section) {
        var task = controller.beginSectionTask(world, "minecraft:overworld",
                GiSemanticCoordinates.sectionKey(section,-1,-1));
        require(task != null, "missing semantic task");
        var candidate = controller.createAuthoritativeEmptyCandidate(task);
        require(candidate != null && controller.publishAccepted(candidate), "semantic candidate rejected");
    }

    private static void delayedCompletionAndLatestPacket() {
        var controller = new GiSemanticController();
        Object world = new Object();
        controller.openWorld(world,"minecraft:overworld");
        controller.advanceMaterialAtlasEpoch(java.util.List.of());
        publishEmpty(controller,world,-1);
        var field = controller.transportField(world);
        require(field != null, "missing current semantic field");
        var admitted = epoch(101,field);
        var completion = new GiLiveCompletionTracker();
        var scheduler = new GiLiveDirtyScheduler(16,2);
        scheduler.rotateEpoch(admitted);
        scheduler.enqueue(admitted,21,GiLiveUpdateClass.STATIC_SOURCE,1);
        int[] ids = new int[16]; var classes = new GiLiveUpdateClass[16];
        int count = scheduler.drainTo(admitted,1,ids,classes);
        completion.admit(count,0,true,1L<<21,admitted.version(),10,0);
        var packetState = new GiLiveGpuResources.SemanticPacketState();
        try (Arena arena = Arena.ofConfined()) {
            var packet=arena.allocate(GiSemanticTransportFieldView.PAYLOAD_BYTES,8);
            GiLiveGpuResources.requireMatchingField(admitted,field);
            packetState.refreshForTransport(admitted.version(),true,field,0,packet);
            byte[] oldPacket = packet.toArray(ValueLayout.JAVA_BYTE);
            for (int step=1; step<=3; step++) {
                require(controller.updateCamera(world,step*2,0,0),"camera did not scroll");
                publishEmpty(controller,world,step);
                require(completion.classify(admitted,true,admitted.version(),10,0)
                                == GiLiveCompletionTracker.State.IN_FLIGHT,
                        "late writer retired before command completion");
                require(scheduler.activeEpoch().equals(admitted) && scheduler.inFlightCount()==count,
                        "observed scroll retargeted an accepted old-origin writer");
                try {
                    GiLiveGpuResources.requireMatchingField(admitted,field);
                    throw new AssertionError("old epoch accepted latest-grid occupancy/face packet");
                } catch (IllegalArgumentException expected) { }
                require(Arrays.equals(oldPacket,packet.toArray(ValueLayout.JAVA_BYTE)),
                        "stale epoch changed accepted packet bytes");
            }
            require(completion.classify(admitted,false,admitted.version(),11,0)
                            == GiLiveCompletionTracker.State.COMPLETED_CURRENT,
                    "exact admitted completion was lost while observing later scrolls");
            scheduler.completeBatch(admitted,ids,count);
            completion.clearAccepted();
            var latest=epoch(105,field);
            scheduler.rotateEpoch(latest);
            scheduler.enqueue(latest,20,GiLiveUpdateClass.SCROLL,5);
            require(scheduler.completeBatch(admitted,ids,count)
                            == GiLiveDirtyScheduler.CompletionResult.STALE_EPOCH,
                    "late previous completion consumed latest-grid queue ownership");
            packetState.beginScrollRemap(latest.version());
            require(packetState.semanticPacketGeneration()==0 && packetState.preparedCellGeneration()==105,
                    "remap claimed stale semantic bytes as current");
            GiLiveGpuResources.requireMatchingField(latest,field);
            require(packetState.refreshForTransport(105,false,field,0,packet),
                    "first post-remap transport did not refresh occupancy/face validity");
            require(packetState.semanticPacketGeneration()==105
                            && !Arrays.equals(oldPacket,packet.toArray(ValueLayout.JAVA_BYTE)),
                    "latest-grid transport reused the accepted old semantic packet");
            var expected=arena.allocate(GiSemanticTransportFieldView.PAYLOAD_BYTES,8);
            field.copyCascade(0,expected);
            require(Arrays.equals(expected.toArray(ValueLayout.JAVA_BYTE),packet.toArray(ValueLayout.JAVA_BYTE)),
                    "post-scroll occupancy/face/coverage packet differs from current G2 truth");
            completion.admit(1,0,false,1L<<21,101,11,0);
            require(completion.classify(latest,false,105,12,0)==GiLiveCompletionTracker.State.STALE_COMPLETION,
                    "old field receipt accepted at latest origin");
            completion.clearAccepted();
            Object nextWorld=new Object();
            controller.openWorld(nextWorld,"minecraft:overworld");
            controller.advanceMaterialAtlasEpoch(java.util.List.of());
            var reopened=epoch(106,controller.transportField(nextWorld));
            completion.admit(1,0,false,1L<<20,105,12,0);
            require(completion.classify(reopened,false,106,13,0)==GiLiveCompletionTracker.State.STALE_COMPLETION,
                    "previous-world completion accepted after child generations restarted");
        }
    }

    private static void nativeOwnershipAndAtlasTupleContract() throws Exception {
        String nativeSource=Files.readString(Path.of("src/main/native/gi/GiLive.swift"));
        int start=nativeSource.indexOf("final class MetallumGiLiveContextV1");
        require(start>=0,"native live owner missing");
        String live=nativeSource.substring(start,nativeSource.indexOf("public func metallum_gi_live_abi_version_v1",start));
        String invalidate=live.substring(live.indexOf("func invalidate("),live.indexOf("private func scrollRetainedMask("));
        require(invalidate.indexOf("if inFlightMask != 0") < invalidate.indexOf("currentHeader = header"),
                "native rotated shared atlas before accepted writer completion");
        require(live.contains("current.fieldGeneration == admittedGeneration")
                        && live.contains("current.sourceTick == admittedSourceTick")
                        && live.contains("sameEpoch(current, header)"), "native completion tuple is not exact");
        String metal=Files.readString(Path.of("src/main/metal/MetallumGiTransport.metal"));
        String remap=metal.substring(metal.indexOf("kernel void metallum_gi_live_remap_v1("),
                metal.indexOf("kernel void metallum_gi_live_publish_remap_v1("));
        for (String channel : new String[]{"Red","Green","Blue","Confidence"}) {
            require(remap.contains("scratch"+channel+".write(old"+channel+".read(atlasSource), destination)"),
                    "SH/confidence/face-support remap channel is not on the same source texel");
        }
        require(live.contains("encoder.memoryBarrier(scope: .textures)"),"remap publish barrier missing");
        System.out.println("G6_NATIVE_SOURCE_CONTRACT single_writer=true exact_completion_tuple=true SH_confidence_face_support_remap=true status=PASS");
    }

    public static void main(String[] args) throws Exception {
        delayedCompletionAndLatestPacket();
        nativeOwnershipAndAtlasTupleContract();
        System.out.println("G6_DELAYED_SCROLL_COMPLETION actual_G2_packet=true scrolls=3 late_and_previous_world_receipts_rejected=true status=PASS");
    }
}
