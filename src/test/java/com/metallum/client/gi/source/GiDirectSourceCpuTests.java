package com.metallum.client.gi.source;

import com.metallum.client.lighting.AdvancedLight;
import com.metallum.client.lighting.AdvancedLightRegistry;
import com.metallum.client.lighting.EnvironmentDescriptor;
import com.metallum.client.gi.semantic.GiSemanticController;
import com.metallum.client.gi.semantic.GiSemanticDirectFieldView;
import com.metallum.client.lighting.LightSourceKind;
import com.metallum.client.lighting.LightSectionCandidate;
import com.metallum.client.lighting.LightSectionTask;
import com.metallum.client.lighting.LightTemplate;
import com.metallum.client.lighting.LightWorldToken;
import com.metallum.client.lighting.StaticLightSectionScanner;

import java.lang.foreign.Arena;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;

/** Lightweight CPU contract checks; deliberately executable without a live renderer. */
public final class GiDirectSourceCpuTests {
    private GiDirectSourceCpuTests() {
    }

    public static void main(final String[] args) {
        if (args.length == 1 && args[0].equals("--local-only-policy")) {
            check(GiEnvironmentSource.localEmittersOnlyRequested(), "startup local-only opt-in absent");
            optionalLocalEmittersOnlyExcludesOnlyGiEnvironmentPacket();
            return;
        }
        negativeCoordinateMath();
        staticOrderingAndExclusion();
        GiStaticQueryBatchTests.run();
        dynamicFramesDoNotRotateStaticEpoch();
        idempotentStaticPublicationsDoNotRotateStaticEpoch();
        frozenTransportUsesActualStaticRegistryIdentity();
        provisionalLiveMasksRejectDesiredStaticAndEnvironmentDrift();
        cumulativeLiveMasksRequireCurrentExactCascadeAcknowledgement();
        transferredLiveMasksHaveDistinctDurableOwnership();
        interactiveFrozenPreparationUsesWallTime();
        environmentQuantization();
        optionalLocalEmittersOnlyExcludesOnlyGiEnvironmentPacket();
        coherentEnvironmentObservationRejectsWeatherHybrid();
        staleEpochIsRejected();
        productionRootRelationOnlyAuthorizesMonotonicLifecycleAdvance();
        worldRootRotationAllowsChildEpochResetOnly();
        originOnlyScrollDoesNotBecomePhysicalSourceDirt();
        metadataOnlyRolloverRequiresByteIdenticalInputs();
        liveInputSuccessorRequiresAnExactStableGrid();
        liveInputRebasePreservesQueuedBacklog();
        queueBoundsCoalescingAndStarvation();
        geometryReplayIsCascadeScopedAndSurvivesEpochRollover();
        liveGeometryReplayUsesOnlyCompletedPacketProofs();
        liveInjectionsFollowTheLatestGeometryPerCascade();
        nearOcclusionUsesConservativeRayBounds();
        nearBlockerUpdatesPrecedeLightOnlyWork();
        groupedNearWritesRetainExactOwnership();
        groupedReceiptsMustBeCompleteAndCurrent();
        frozenTransportSettlementSurvivesIncrementalReplay();
        try {
            GiScrollAffectedOwnershipCpuTests.main(new String[0]);
        } catch (Exception failure) {
            throw new AssertionError("G3 geometry replay affected-mask contract failed", failure);
        }
        nearCascadePreemptsOuterBacklogWithoutStarvingIt();
        nearReplaySharesAgedOuterBatches();
        acceptedFailureRetriesAndStaleCompletionCannotPublish();
        sameCommandProjectedSourceSurvivesExactIdentityChurn();
        liveNearReadsRequireCompletedDisjointTextures();
        rotatedLifetimeCountersCanProveASettledCurrentField();
    }

    private static void negativeCoordinateMath() {
        // C0 spans 32 one-block cells: with origin -64 its final in-bounds block is -33.
        int near = GiDirectSourceLayout.brickIdForWorld(0, -64, -64, -64, -33, -33, -33);
        check(near == GiDirectSourceLayout.brickId(0, 3, 3, 3), "negative world coordinate mapping");
        check(GiDirectSourceLayout.brickIdForWorld(0, -64, -64, -64, -65, -1, -1) == -1,
                "negative outside mapping");
        check(GiDirectSourceLayout.brickMinWorldBlock(0, -64, 0) == -64, "negative brick origin");
    }

    private static void staticOrderingAndExclusion() {
        LightWorldToken world = new LightWorldToken(1L, "minecraft:overworld");
        AdvancedLight low = block(9L, 1, 1.0, 1.0, 1.0);
        AdvancedLight high = block(4L, 8, 2.0, 2.0, 2.0);
        AdvancedLight entity = new AdvancedLight(7L, 1L, LightSourceKind.ENTITY,
                2.0, 2.0, 2.0, 4.0F, 1.0F, 1.0F, 1.0F, 1.0F, 99);
        GiStaticSourceSnapshot.WorldAabb bounds = new GiStaticSourceSnapshot.WorldAabb(
                0.0, 0.0, 0.0, 8.0, 8.0, 8.0
        );
        GiStaticSourceSnapshot first = GiStaticSourceSnapshot.select(world, 1L, bounds,
                List.of(low, entity, high), 16);
        GiStaticSourceSnapshot second = GiStaticSourceSnapshot.select(world, 1L, bounds,
                List.of(high, low, entity), 16);
        check(first.sources().size() == 2, "dynamic source exclusion");
        check(first.sources().getFirst().stableId() == high.stableId(), "priority ordering");
        check(first.sources().equals(second.sources()), "view-independent ordering");
    }

    private static void environmentQuantization() {
        GiEnvironmentSource a = new GiEnvironmentSource(7L, 1.0F, 0.0F, 0.0F,
                2.0F, 1.0F, 0.5F, 0.4F, 0.3F, 0.2F);
        GiEnvironmentSource b = new GiEnvironmentSource(8L, 1.0F, 0.000001F, 0.0F,
                2.0F, 1.0F, 0.5F, 0.4F, 0.3F, 0.2F);
        check(Math.abs(a.toLightX() - 1.0F) < 0.00001F, "source direction normalization");
        check(a.quantizedDigest() == b.quantizedDigest(), "quantized environment digest");
        check(GiEnvironmentSource.nextEpoch(a, b) == a.epoch(), "stable environment epoch");
    }

    private static void optionalLocalEmittersOnlyExcludesOnlyGiEnvironmentPacket() {
        EnvironmentDescriptor day = environment(1.0F, 1.0F, 0.0F);
        EnvironmentDescriptor night = EnvironmentDescriptor.celestial(
                EnvironmentDescriptor.Medium.AIR, 3.3F,
                0.15F, 0.2F, 0.3F, 0.2F,
                0.07F, 0.08F, 0.1F, 0.0F, 0.0F, 0.7F);
        EnvironmentDescriptor rain = environment(0.7F, 0.76F, 1.0F);
        GiEnvironmentSource physical = GiEnvironmentSource.fromDescriptor(5L, day, false);
        check(physical.directionalRed() == day.directionalRed()
                        && physical.skyRed() == day.skyRed()
                        && physical.quantizedDigest() == GiEnvironmentSource.quantizedDigest(day, false),
                "explicit physical GI environment override changed");
        check(!day.moon() && night.moon(), "fixture must include actual sun and moon descriptors");
        long zeroDigest = GiEnvironmentSource.quantizedDigest(day, true);
        for (EnvironmentDescriptor descriptor : List.of(day, night, rain)) {
            GiEnvironmentSource packet = GiEnvironmentSource.fromDescriptor(5L, descriptor, true);
            check(packet.directionalRed() == 0.0F && packet.directionalGreen() == 0.0F
                            && packet.directionalBlue() == 0.0F && packet.skyRed() == 0.0F
                            && packet.skyGreen() == 0.0F && packet.skyBlue() == 0.0F
                            && packet.toLightX() == 0.0F && packet.toLightY() == 0.0F
                            && packet.toLightZ() == 0.0F,
                    "local-only packet retained celestial or sky injection");
            check(packet.quantizedDigest() == zeroDigest
                            && GiEnvironmentSource.quantizedDigest(descriptor, true) == zeroDigest,
                    "excluded environment motion/weather still rotates GI identity");
            check(GiEnvironmentSource.nextEpoch(packet,
                            GiEnvironmentSource.fromDescriptor(6L, rain, true)) == packet.epoch(),
                    "local-only environment caused unnecessary field rebuild");
            check(descriptor.directionalRed() + descriptor.skyRed() > 0.0F
                            && descriptor.ambientRed() > 0.0F,
                    "ordinary direct/sky/ambient descriptor must remain intact");
        }
        check(day.equals(environment(1.0F, 1.0F, 0.0F)),
                "optional GI mapping mutated the ordinary immutable environment descriptor");
        GiEnvironmentSource actual = GiEnvironmentSource.fromDescriptor(5L, day);
        check(actual.quantizedDigest() == GiEnvironmentSource.quantizedDigest(day)
                        && actual.quantizedDigest() == (GiEnvironmentSource.localEmittersOnlyRequested()
                        ? zeroDigest : physical.quantizedDigest()),
                "startup mode does not control both actual packet and observer identity coherently");
    }

    private static void coherentEnvironmentObservationRejectsWeatherHybrid() {
        EnvironmentDescriptor clear = environment(1.0F, 1.0F, 0.0F);
        EnvironmentDescriptor hybrid = environment(1.0F, 1.0F, 1.0F);
        EnvironmentDescriptor coherentRain = environment(0.72F, 0.76F, 1.0F);
        GiEnvironmentObservationLatch latch = new GiEnvironmentObservationLatch();
        Object firstWorld = new Object();
        Object secondWorld = new Object();

        check(latch.observe(firstWorld, clear, false) == null,
                "initial G3 environment escaped before a coherent producer boundary");
        check(latch.observe(firstWorld, clear, true) == clear,
                "initial coherent producer boundary did not establish G3 authority");
        check(latch.observe(firstWorld, hybrid, false) == clear,
                "mixed-boundary weather observation replaced the coherent G3 source");
        check(latch.observe(firstWorld, coherentRain, true) == coherentRain,
                "producer boundary did not admit the final coherent weather source");
        check(latch.observe(secondWorld, clear, false) == null,
                "ClientLevel identity change reused a prior world's environment authority");
        check(latch.observe(secondWorld, clear, true) == clear,
                "fresh ClientLevel boundary did not restore environment authority");
    }

    private static EnvironmentDescriptor environment(
            final float skyTint,
            final float skyFactor,
            final float rain
    ) {
        return EnvironmentDescriptor.celestial(
                EnvironmentDescriptor.Medium.AIR,
                0.45F,
                skyTint, skyTint, skyTint,
                skyFactor,
                0.2F, 0.2F, 0.2F,
                rain, 0.0F, 1.0F
        );
    }

    private static void dynamicFramesDoNotRotateStaticEpoch() {
        AdvancedLightRegistry registry = new AdvancedLightRegistry();
        LightWorldToken world = registry.openWorld(new Object(), "minecraft:overworld");
        GiStaticSourceState before = registry.staticSourceStateForGi(world.dimensionId());
        registry.publishDynamicFrame(world, List.of(), 0);
        GiStaticSourceState after = registry.staticSourceStateForGi(world.dimensionId());
        check(before != null && before.equals(after),
                "dynamic L3 frame rotated the camera-independent G3 source epoch");
    }

    private static void idempotentStaticPublicationsDoNotRotateStaticEpoch() {
        AdvancedLightRegistry registry = new AdvancedLightRegistry();
        Object worldIdentity = new Object();
        LightWorldToken world = registry.openWorld(worldIdentity, "minecraft:overworld");
        GiStaticSourceState initial = registry.staticSourceStateForGi(world.dimensionId());
        LightSectionTask empty = registry.beginSectionTask(
                worldIdentity, world.dimensionId(), 17L
        );
        check(registry.publishAccepted(scan(empty, null)), "empty static section was rejected");
        GiStaticSourceState afterEmpty = registry.staticSourceStateForGi(world.dimensionId());
        check(initial != null && initial.equals(afterEmpty),
                "empty static publication rotated the physical G3 source epoch");

        LightTemplate emitter = new LightTemplate(
                LightSourceKind.BLOCK, 1.5, 2.5, 3.5,
                8.0F, 1.0F, 0.5F, 0.25F, 1.0F, 15
        );
        LightSectionTask first = registry.beginSectionTask(
                worldIdentity, world.dimensionId(), 17L
        );
        check(registry.publishAccepted(scan(first, emitter)),
                "initial static emitter section was rejected");
        GiStaticSourceState afterFirst = registry.staticSourceStateForGi(world.dimensionId());
        LightSectionTask duplicate = registry.beginSectionTask(
                worldIdentity, world.dimensionId(), 17L
        );
        check(registry.publishAccepted(scan(duplicate, emitter)),
                "idempotent static emitter section was rejected");
        check(afterFirst != null && afterFirst.equals(
                        registry.staticSourceStateForGi(world.dimensionId())),
                "idempotent static publication rotated the physical G3 source epoch");
    }

    private static LightSectionCandidate scan(
            final LightSectionTask task,
            final LightTemplate emitter
    ) {
        return StaticLightSectionScanner.scan(
                task, 0, 0, 0, AdvancedLightRegistry.MAX_LIGHTS_PER_SECTION,
                (localIndex, x, y, z) -> localIndex == 0 ? emitter : null
        );
    }

    private static void frozenTransportUsesActualStaticRegistryIdentity() {
        AdvancedLightRegistry registry = new AdvancedLightRegistry();
        Object worldIdentity = new Object();
        LightWorldToken world = registry.openWorld(worldIdentity, "minecraft:overworld");
        registry.recordBlockChange(
                worldIdentity, world.dimensionId(), 7L, 3, 101L, null
        );
        registry.recordBlockChange(
                worldIdentity, world.dimensionId(), 7L, 4, 102L, null
        );
        GiStaticSourceState frozen = registry.staticSourceStateForGi(world.dimensionId());
        check(frozen != null && frozen.registryEpoch() > 1L,
                "test registry did not separate its actual epoch from G3's logical epoch");
        GiDirectSourceEpoch logical = new GiDirectSourceEpoch(
                1L, 1L, 1L, 1L, 1L, 1L, world, 1L, 1L
        );
        check(GiDirectSourceCoordinator.frozenStaticSourceIdentityStillCurrent(
                        logical, frozen, registry),
                "frozen G4 source confused G3's logical epoch with the registry epoch");
        registry.recordBlockChange(
                worldIdentity, world.dimensionId(), 7L, 5, 103L, null
        );
        check(!GiDirectSourceCoordinator.frozenStaticSourceIdentityStillCurrent(
                        logical, frozen, registry),
                "real post-freeze registry drift was not rejected");
    }

    private static void provisionalLiveMasksRejectDesiredStaticAndEnvironmentDrift() {
        long admittedStatic = 17L;
        long admittedEnvironment = 0x6a11ce5L;
        check(GiDirectSourceCoordinator.liveAffectedMaskIdentityMatches(
                        admittedStatic, admittedEnvironment,
                        admittedStatic, admittedEnvironment),
                "matching G3 static/environment identity rejected a local affected mask");
        check(!GiDirectSourceCoordinator.liveAffectedMaskIdentityMatches(
                        admittedStatic, admittedEnvironment,
                        admittedStatic + 1L, admittedEnvironment),
                "desired static registry drift reused a stale G3 affected mask");
        check(!GiDirectSourceCoordinator.liveAffectedMaskIdentityMatches(
                        admittedStatic, admittedEnvironment,
                        admittedStatic, admittedEnvironment + 1L),
                "desired environment drift reused a stale G3 affected mask");
        check(!GiDirectSourceCoordinator.liveAffectedMaskIdentityMatches(
                        0L, admittedEnvironment,
                        admittedStatic, admittedEnvironment),
                "an unadmitted G3 identity exposed a provisional affected mask");
    }

    private static void cumulativeLiveMasksRequireCurrentExactCascadeAcknowledgement() {
        long brickX = 1L << 7;
        long brickY = 1L << 19;

        // G6 retains basis A. G3 publishes B for x, then rotates to C and publishes y before G6
        // can copy B's per-epoch mask. The cumulative C handoff must still contain x.
        long afterB = GiDirectSourceCoordinator.cumulativeAffectedMaskAfterMark(0L, brickX);
        long afterC = GiDirectSourceCoordinator.cumulativeAffectedMaskAfterMark(afterB, brickY);
        check(afterC == (brickX | brickY),
                "G3 B -> C rotation forgot a brick still stale relative to G6 basis A");

        // A late completion for B cannot acknowledge C: either the identity changed or the
        // snapshot no longer equals the complete cumulative mask.
        check(GiDirectSourceCoordinator.cumulativeAffectedMaskAfterAcknowledgement(
                        afterC, afterB, false, true) == afterC,
                "stale G6 B completion cleared the newer C cumulative mask");
        check(GiDirectSourceCoordinator.cumulativeAffectedMaskAfterAcknowledgement(
                        afterC, afterB, true, true) == afterC,
                "partial cumulative snapshot acknowledged intervening G3 dirt");
        check(GiDirectSourceCoordinator.cumulativeAffectedMaskAfterAcknowledgement(
                        afterC, afterC, true, false) == afterC,
                "non-exact G6 cascade acknowledged cumulative G3 dirt");
        check(GiDirectSourceCoordinator.cumulativeAffectedMaskAfterAcknowledgement(
                        afterC, afterC, true, true) == 0L,
                "current fully-exact G6 C cascade did not acknowledge its cumulative mask");

        long[] cascades = {afterC, brickX, 0L};
        cascades[1] = GiDirectSourceCoordinator.cumulativeAffectedMaskAfterAcknowledgement(
                cascades[1], brickX, true, true
        );
        check(cascades[0] == afterC && cascades[1] == 0L && cascades[2] == 0L,
                "per-cascade G6 acknowledgement changed another cascade's cumulative truth");
        check(GiDirectSourceCoordinator.cumulativeAffectedMaskAfterMark(afterC, -1L) == -1L,
                "structural G3 reset did not conservatively affect the full cascade");

        GiDirectSourceEpoch epoch = epoch(7L, 11L);
        int[] origins = {-64, -32, -64, -128, -64, -128, -256, -128, -256};
        long current = GiDirectSourceCoordinator.liveTransportSourceStamp(
                epoch, 13L, 17L, 0, origins
        );
        int[] movedOrigins = origins.clone();
        movedOrigins[0]++;
        check(current != GiDirectSourceCoordinator.liveTransportSourceStamp(
                        epoch(8L, 11L), 13L, 17L, 0, origins)
                        && current != GiDirectSourceCoordinator.liveTransportSourceStamp(
                        epoch, 14L, 17L, 0, origins)
                        && current != GiDirectSourceCoordinator.liveTransportSourceStamp(
                        epoch, 13L, 18L, 0, origins)
                        && current != GiDirectSourceCoordinator.liveTransportSourceStamp(
                        epoch, 13L, 17L, 0, movedOrigins),
                "G3 live identity did not reject epoch/dynamic/hash/origin acknowledgement races");
    }

    private static void transferredLiveMasksHaveDistinctDurableOwnership() {
        long brickX = 1L << 7;
        long brickY = 1L << 19;
        long audit = GiDirectSourceCoordinator.cumulativeAffectedMaskAfterMark(0L, brickX);
        long transfer = GiDirectSourceCoordinator.cumulativeAffectedMaskAfterMark(0L, brickX);

        transfer = GiDirectSourceCoordinator.untransferredAffectedMaskAfterPlan(
                transfer, brickX, true, true
        );
        check(transfer == 0L && audit == brickX,
                "accepted G6 plan did not transfer work independently of cumulative audit");

        // A later change to the same bit is new work even though the historical audit bit was
        // already set; B -> C on another bit must likewise survive stale/failed transfer races.
        transfer = GiDirectSourceCoordinator.cumulativeAffectedMaskAfterMark(transfer, brickX);
        transfer = GiDirectSourceCoordinator.cumulativeAffectedMaskAfterMark(transfer, brickY);
        check(GiDirectSourceCoordinator.untransferredAffectedMaskAfterPlan(
                        transfer, brickX, true, true) == (brickX | brickY)
                        && GiDirectSourceCoordinator.untransferredAffectedMaskAfterPlan(
                        transfer, transfer, false, true) == (brickX | brickY)
                        && GiDirectSourceCoordinator.untransferredAffectedMaskAfterPlan(
                        transfer, transfer, true, false) == (brickX | brickY),
                "stale, partial, or failed G6 plan cleared untransferred A/B/C dirt");
        check(GiDirectSourceCoordinator.untransferredAffectedMaskAfterPlan(
                        transfer, brickX | brickY, true, true) == 0L,
                "current accepted G6 plan did not transfer the complete A/B/C union");
        check(audit == brickX,
                "plan ownership transfer unexpectedly acknowledged cumulative audit truth");
    }

    private static void interactiveFrozenPreparationUsesWallTime() {
        long tenSeconds = GiDirectSourceCoordinator.INTERACTIVE_FROZEN_INPUT_SETTLE_NANOS;
        check(!GiDirectSourceCoordinator.frozenInputSettled(
                        true, 0L, 10_000L, 7L, 7L + tenSeconds - 1L),
                "interactive G3 froze before ten real seconds elapsed");
        check(GiDirectSourceCoordinator.frozenInputSettled(
                        true, 0L, 10_000L, 7L, 7L + tenSeconds),
                "interactive G3 did not freeze after ten real seconds");
        check(!GiDirectSourceCoordinator.frozenInputSettled(
                        false, 10L, 609L, 0L, Long.MAX_VALUE),
                "benchmark G3 ignored the exact 600-frame settle gate");
        check(GiDirectSourceCoordinator.frozenInputSettled(
                        false, 10L, 610L, 0L, 0L),
                "benchmark G3 did not retain the exact 600-frame settle gate");
        check(!GiDirectSourceCoordinator.isStructuralDrift("content")
                        && !GiDirectSourceCoordinator.isStructuralDrift("static_sources"),
                "late Sodium content incorrectly restarted the camera-stability timer");
        check(GiDirectSourceCoordinator.isStructuralDrift("origin")
                        && GiDirectSourceCoordinator.isStructuralDrift("clipmap"),
                "camera/clipmap drift did not restart the camera-stability timer");
    }

    private static void staleEpochIsRejected() {
        GiDirectSourceEpoch first = epoch(1L, 1L);
        GiDirectSourceEpoch next = epoch(2L, 2L);
        GiDirectDirtyQueue queue = new GiDirectDirtyQueue();
        queue.rotateEpoch(first);
        check(queue.enqueue(first, 0, 1L) == GiDirectDirtyQueue.OfferResult.ENQUEUED, "first enqueue");
        queue.rotateEpoch(next);
        check(queue.enqueue(first, 0, 2L) == GiDirectDirtyQueue.OfferResult.STALE, "stale epoch rejection");
        check(queue.telemetry().discarded() == 2L && queue.telemetry().algebraIsExact(),
                "rotation and stale discard accounting");
    }

    private static void productionRootRelationOnlyAuthorizesMonotonicLifecycleAdvance() {
        String dimension = "minecraft:overworld";
        LightWorldToken staticRoot = new LightWorldToken(13L, dimension);
        GiDirectSourceEpoch previous = new GiDirectSourceEpoch(
                5L, 7L, 11L, 17L, 19L, 23L,
                staticRoot, 29L, 31L
        );
        com.metallum.client.gi.semantic.GiSemanticWorldToken same =
                new com.metallum.client.gi.semantic.GiSemanticWorldToken(
                        5L, 7L, 11L, dimension
                );
        check(GiDirectSourceCoordinator.productionRootRelation(
                        previous, same, staticRoot
                ) == GiDirectSourceCoordinator.ProductionRootRelation.SAME,
                "unchanged G3 production root was not stable");
        check(GiDirectSourceCoordinator.productionRootRelation(
                        previous,
                        new com.metallum.client.gi.semantic.GiSemanticWorldToken(
                                6L, 1L, 1L, dimension
                        ),
                        new LightWorldToken(1L, dimension)
                ) == GiDirectSourceCoordinator.ProductionRootRelation.ADVANCE
                        && GiDirectSourceCoordinator.productionRootRelation(
                        previous,
                        new com.metallum.client.gi.semantic.GiSemanticWorldToken(
                                5L, 8L, 11L, dimension
                        ), staticRoot
                ) == GiDirectSourceCoordinator.ProductionRootRelation.ADVANCE
                        && GiDirectSourceCoordinator.productionRootRelation(
                        previous, same, new LightWorldToken(14L, dimension)
                ) == GiDirectSourceCoordinator.ProductionRootRelation.ADVANCE,
                "new world/resource/L3 root did not authorize a full child reset");
        check(GiDirectSourceCoordinator.productionRootRelation(
                        previous,
                        new com.metallum.client.gi.semantic.GiSemanticWorldToken(
                                4L, 99L, 99L, dimension
                        ), staticRoot
                ) == GiDirectSourceCoordinator.ProductionRootRelation.STALE
                        && GiDirectSourceCoordinator.productionRootRelation(
                        previous,
                        new com.metallum.client.gi.semantic.GiSemanticWorldToken(
                                5L, 6L, 11L, dimension
                        ), staticRoot
                ) == GiDirectSourceCoordinator.ProductionRootRelation.STALE
                        && GiDirectSourceCoordinator.productionRootRelation(
                        previous,
                        new com.metallum.client.gi.semantic.GiSemanticWorldToken(
                                5L, 7L, 10L, dimension
                        ), staticRoot
                ) == GiDirectSourceCoordinator.ProductionRootRelation.STALE
                        && GiDirectSourceCoordinator.productionRootRelation(
                        previous, same, new LightWorldToken(12L, dimension)
                ) == GiDirectSourceCoordinator.ProductionRootRelation.STALE
                        && GiDirectSourceCoordinator.productionRootRelation(
                        previous,
                        new com.metallum.client.gi.semantic.GiSemanticWorldToken(
                                5L, 7L, 11L, "minecraft:the_nether"
                        ), new LightWorldToken(13L, "minecraft:the_nether")
                ) == GiDirectSourceCoordinator.ProductionRootRelation.STALE,
                "regressed or mismatched G3 production root was authorized as a reset");
    }

    private static void worldRootRotationAllowsChildEpochResetOnly() {
        GiSemanticController semantic = new GiSemanticController();
        Object worldIdentity = new Object();
        semantic.openWorld(worldIdentity, "minecraft:overworld", 0, 64, 0);
        semantic.advanceMaterialAtlasEpoch(List.of());
        check(semantic.updateCamera(worldIdentity, 128, 64, 0),
                "G2 pre-reload field did not advance its clipmap child epoch");
        GiSemanticDirectFieldView firstField = semantic.directField(worldIdentity);
        check(firstField != null, "G2 pre-reload direct field is unavailable");
        LightWorldToken firstLightWorld = new LightWorldToken(7L, "minecraft:overworld");
        GiDirectSourceEpoch first = new GiDirectSourceEpoch(
                firstField.world().worldGeneration(), firstField.world().resourceEpoch(),
                firstField.world().materialEpoch(), firstField.clipmapGeneration(),
                firstField.paletteGeneration(), firstField.contentGeneration(),
                firstLightWorld, 31L, 37L
        );

        // Sodium destroys and recreates RenderSectionManager during resource reload. Its G2
        // lifecycle mixin therefore closes and reopens the same ClientLevel identity, creating a
        // fresh field assembler whose child generations restart below the prior field's values.
        semantic.closeWorld(worldIdentity);
        semantic.openWorld(worldIdentity, "minecraft:overworld", 0, 64, 0);
        GiSemanticDirectFieldView reloadedField = semantic.directField(worldIdentity);
        check(reloadedField != null, "G2 post-reload direct field is unavailable");
        GiDirectSourceEpoch reloaded = new GiDirectSourceEpoch(
                reloadedField.world().worldGeneration(), reloadedField.world().resourceEpoch(),
                reloadedField.world().materialEpoch(), reloadedField.clipmapGeneration(),
                reloadedField.paletteGeneration(), reloadedField.contentGeneration(),
                new LightWorldToken(8L, "minecraft:overworld"), 1L, 1L
        );
        check(reloaded.g2WorldGeneration() > first.g2WorldGeneration()
                        && reloaded.g2ClipmapGeneration() < first.g2ClipmapGeneration()
                        && reloaded.g2PaletteGeneration() < first.g2PaletteGeneration()
                        && reloaded.g2ContentGeneration() < first.g2ContentGeneration(),
                "G2 close/open did not reproduce the root-advance child-reset tuple");
        GiDirectDirtyQueue queue = new GiDirectDirtyQueue();
        queue.rotateEpoch(first);
        check(queue.enqueue(first, 0, 1L) == GiDirectDirtyQueue.OfferResult.ENQUEUED,
                "pre-reload G3 enqueue failed");
        int[] batch = new int[GiDirectSourceLayout.MAX_DRAIN_PER_FRAME];
        check(queue.drainTo(first, 1L, batch) == 1,
                "pre-reload G3 batch was not owned in flight");

        // Native G3 treats worldGeneration as the root identity: when it advances, every
        // subordinate counter may restart. Queue rotation must discard the old ownership with
        // the same rule instead of rejecting the resource-reload tuple before native admission.
        queue.rotateEpoch(reloaded);
        check(queue.completeBatch(first, batch, 1)
                        == GiDirectDirtyQueue.CompletionResult.STALE_EPOCH,
                "pre-reload G3 completion survived a world-root rotation");
        check(queue.telemetry().discarded() == 1L
                        && queue.telemetry().pending() == 0
                        && queue.telemetry().inFlight() == 0
                        && queue.telemetry().algebraIsExact(),
                "world-root G3 rotation lost in-flight discard algebra");
        check(queue.enqueue(reloaded, 1, 2L) == GiDirectDirtyQueue.OfferResult.ENQUEUED,
                "post-reload G3 epoch was not admitted");

        GiDirectSourceEpoch sameRootRegression = new GiDirectSourceEpoch(
                reloaded.g2WorldGeneration(), reloaded.g2ResourceEpoch(),
                reloaded.g2MaterialEpoch(), reloaded.g2ClipmapGeneration(),
                reloaded.g2PaletteGeneration(), reloaded.g2ContentGeneration(),
                reloaded.staticLightWorld(), reloaded.staticLightRegistryEpoch(),
                reloaded.environmentEpoch() + 1L
        );
        GiDirectSourceEpoch sameRootNewer = new GiDirectSourceEpoch(
                reloaded.g2WorldGeneration(), reloaded.g2ResourceEpoch(),
                reloaded.g2MaterialEpoch(), reloaded.g2ClipmapGeneration(),
                reloaded.g2PaletteGeneration(), reloaded.g2ContentGeneration() + 1L,
                reloaded.staticLightWorld(), reloaded.staticLightRegistryEpoch(),
                reloaded.environmentEpoch()
        );
        queue.rotateEpoch(sameRootNewer);
        try {
            queue.rotateEpoch(sameRootRegression);
            throw new AssertionError("same-root G3 child regression was accepted");
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage().contains("previous=")
                            && expected.getMessage().contains("next="),
                    "G3 epoch failure omitted the diagnostic tuples");
        }
        check(queue.telemetry().algebraIsExact(),
                "rejected same-root G3 regression changed queue ownership");
    }

    private static void metadataOnlyRolloverRequiresByteIdenticalInputs() {
        LightWorldToken world = new LightWorldToken(3L, "minecraft:overworld");
        GiDirectSourceEpoch previous = new GiDirectSourceEpoch(
                5L, 7L, 11L, 13L, 17L, 19L, world, 23L, 29L
        );
        GiDirectSourceEpoch outsideClipmapRollover = new GiDirectSourceEpoch(
                5L, 7L, 11L, 13L, 17L, 20L, world, 24L, 29L
        );
        int[] origins = {-64, -32, -64, -128, -64, -128, -256, -128, -256};
        long[] submittedStamps = new long[GiDirectSourceLayout.TOTAL_BRICKS];
        long[] desiredStamps = new long[GiDirectSourceLayout.TOTAL_BRICKS];
        long[] submittedSources = new long[GiDirectSourceLayout.TOTAL_BRICKS];
        long[] desiredSources = new long[GiDirectSourceLayout.TOTAL_BRICKS];
        Arrays.fill(submittedStamps, 31L);
        Arrays.fill(desiredStamps, 31L);
        Arrays.fill(submittedSources, 37L);
        Arrays.fill(desiredSources, 37L);
        check(GiDirectSourceCoordinator.metadataOnlyRolloverCompatible(
                        previous, outsideClipmapRollover,
                        origins, origins, 41L, 41L,
                        submittedStamps, desiredStamps, submittedSources, desiredSources),
                "outside-clipmap raw static/G2 rollover did not become metadata-usable");

        desiredStamps[GiDirectSourceLayout.TOTAL_BRICKS - 1]++;
        check(!GiDirectSourceCoordinator.metadataOnlyRolloverCompatible(
                        previous, outsideClipmapRollover,
                        origins, origins, 41L, 41L,
                        submittedStamps, desiredStamps, submittedSources, desiredSources),
                "changed G2 brick was relabelled without a dispatch");
        desiredStamps[GiDirectSourceLayout.TOTAL_BRICKS - 1]--;
        desiredSources[0]++;
        check(!GiDirectSourceCoordinator.metadataOnlyRolloverCompatible(
                        previous, outsideClipmapRollover,
                        origins, origins, 41L, 41L,
                        submittedStamps, desiredStamps, submittedSources, desiredSources),
                "changed source payload was relabelled without a dispatch");
        desiredSources[0]--;

        int[] movedOrigins = origins.clone();
        movedOrigins[0]++;
        check(!GiDirectSourceCoordinator.metadataOnlyRolloverCompatible(
                        previous, outsideClipmapRollover,
                        origins, movedOrigins, 41L, 41L,
                        submittedStamps, desiredStamps, submittedSources, desiredSources),
                "origin drift was admitted as metadata-only");
        check(!GiDirectSourceCoordinator.metadataOnlyRolloverCompatible(
                        previous, outsideClipmapRollover,
                        origins, origins, 41L, 42L,
                        submittedStamps, desiredStamps, submittedSources, desiredSources),
                "environment payload drift was admitted as metadata-only");

        GiDirectSourceEpoch changedClipmap = new GiDirectSourceEpoch(
                5L, 7L, 11L, 14L, 17L, 20L, world, 24L, 29L
        );
        check(!GiDirectSourceCoordinator.metadataOnlyRolloverCompatible(
                        previous, changedClipmap,
                        origins, origins, 41L, 41L,
                        submittedStamps, desiredStamps, submittedSources, desiredSources),
                "clipmap drift was admitted as metadata-only");
        GiDirectSourceEpoch regressedContent = new GiDirectSourceEpoch(
                5L, 7L, 11L, 13L, 17L, 18L, world, 24L, 29L
        );
        check(!GiDirectSourceCoordinator.metadataOnlyRolloverCompatible(
                        previous, regressedContent,
                        origins, origins, 41L, 41L,
                        submittedStamps, desiredStamps, submittedSources, desiredSources),
                "regressed content identity was admitted as metadata-only");
    }

    private static void originOnlyScrollDoesNotBecomePhysicalSourceDirt() {
        LightWorldToken world = new LightWorldToken(3L, "minecraft:overworld");
        GiDirectSourceEpoch previous = new GiDirectSourceEpoch(
                5L, 7L, 11L, 13L, 17L, 19L, world, 23L, 29L
        );
        GiDirectSourceEpoch oneScroll = new GiDirectSourceEpoch(
                5L, 7L, 11L, 14L, 17L, 20L, world, 23L, 29L
        );
        GiDirectSourceEpoch twoCoalescedScrolls = new GiDirectSourceEpoch(
                5L, 7L, 11L, 15L, 17L, 21L, world, 23L, 29L
        );
        check(GiDirectSourceCoordinator.originOnlyFieldRelocation(
                        previous, oneScroll, true, false, false, false)
                        && GiDirectSourceCoordinator.originOnlyFieldRelocation(
                        previous, twoCoalescedScrolls, true, false, false, false),
                "pure clipmap relocation was reported as physical G3 source dirt");

        GiDirectSourceEpoch scrollPlusBlock = new GiDirectSourceEpoch(
                5L, 7L, 11L, 14L, 17L, 21L, world, 23L, 29L
        );
        check(!GiDirectSourceCoordinator.originOnlyFieldRelocation(
                        previous, scrollPlusBlock, true, false, false, false)
                        && !GiDirectSourceCoordinator.originOnlyFieldRelocation(
                        previous, oneScroll, true, true, false, false)
                        && !GiDirectSourceCoordinator.originOnlyFieldRelocation(
                        previous, oneScroll, true, false, true, false)
                        && !GiDirectSourceCoordinator.originOnlyFieldRelocation(
                        previous, oneScroll, true, false, false, true)
                        && !GiDirectSourceCoordinator.originOnlyFieldRelocation(
                        previous, oneScroll, false, false, false, false),
                "scroll suppressed coalesced semantic/source/environment dirt");
    }

    private static void liveInputSuccessorRequiresAnExactStableGrid() {
        LightWorldToken world = new LightWorldToken(3L, "minecraft:overworld");
        GiDirectSourceEpoch previous = new GiDirectSourceEpoch(
                5L, 7L, 11L, 13L, 17L, 19L, world, 23L, 29L
        );
        GiDirectSourceEpoch content = new GiDirectSourceEpoch(
                5L, 7L, 11L, 13L, 17L, 20L, world, 23L, 29L
        );
        GiDirectSourceEpoch staticSource = new GiDirectSourceEpoch(
                5L, 7L, 11L, 13L, 17L, 19L, world, 24L, 29L
        );
        check(content.isLiveInputSuccessorOf(previous)
                        && staticSource.isLiveInputSuccessorOf(previous),
                "strict G2 content successor was not rebase-compatible");
        check(!previous.isLiveInputSuccessorOf(previous)
                        && !new GiDirectSourceEpoch(
                        5L, 7L, 11L, 14L, 17L, 20L, world, 23L, 29L
                ).isLiveInputSuccessorOf(previous)
                        && !new GiDirectSourceEpoch(
                        5L, 7L, 11L, 13L, 17L, 20L, world, 23L, 30L
                ).isLiveInputSuccessorOf(previous)
                        && !new GiDirectSourceEpoch(
                        5L, 8L, 11L, 13L, 17L, 20L, world, 23L, 29L
                ).isLiveInputSuccessorOf(previous)
                        && !new GiDirectSourceEpoch(
                        5L, 7L, 12L, 13L, 17L, 20L, world, 23L, 29L
                ).isLiveInputSuccessorOf(previous)
                        && !new GiDirectSourceEpoch(
                        5L, 7L, 11L, 13L, 17L, 20L,
                        new LightWorldToken(4L, "minecraft:overworld"), 23L, 29L
                ).isLiveInputSuccessorOf(previous),
                "G3 content-only predicate accepted structural/source drift");
    }

    private static void liveInputRebasePreservesQueuedBacklog() {
        GiDirectSourceEpoch first = epoch(1L, 1L);
        GiDirectSourceEpoch second = epoch(2L, 1L);
        GiDirectDirtyQueue queue = new GiDirectDirtyQueue();
        queue.rotateEpoch(first);
        queue.enqueue(first, 3, 2L);
        queue.enqueue(first, 7, 3L);
        queue.enqueue(first, 11, 4L);

        queue.rebaseLiveInputEpoch(second);
        check(queue.activeEpoch().equals(second)
                        && queue.telemetry().pending() == 3
                        && queue.telemetry().discarded() == 0L
                        && queue.telemetry().algebraIsExact(),
                "content rebase discarded or detached pending G3 work");
        check(queue.enqueue(second, 7, 5L) == GiDirectDirtyQueue.OfferResult.COALESCED,
                "content rebase lost pending-brick coalescing");
        int[] batch = new int[GiDirectSourceLayout.MAX_DRAIN_PER_FRAME];
        int count = queue.drainTo(second, 5L, batch);
        check(count == 3 && batch[0] == 3 && batch[1] == 7 && batch[2] == 11,
                "content rebase changed pending age/sequence order");
        check(!queue.epochTelemetry().fullVolumeEnqueued(),
                "live content rebase retained a frozen full-population proof");

        GiDirectDirtyQueue inFlight = new GiDirectDirtyQueue();
        inFlight.rotateEpoch(first);
        inFlight.enqueue(first, 1, 1L);
        check(inFlight.drainTo(first, 1L, batch) == 1,
                "content rebase in-flight fixture did not drain");
        try {
            inFlight.rebaseLiveInputEpoch(second);
            throw new AssertionError("content rebase accepted in-flight G3 ownership");
        } catch (IllegalStateException expected) {
            check(inFlight.activeEpoch().equals(first)
                            && inFlight.telemetry().inFlight() == 1
                            && inFlight.telemetry().discarded() == 0L,
                    "rejected content rebase mutated in-flight ownership");
        }
        try {
            queue.rebaseLiveInputEpoch(first);
            throw new AssertionError("content rebase accepted a regressed epoch");
        } catch (IllegalArgumentException expected) {
            check(queue.activeEpoch().equals(second),
                    "rejected content regression changed the queue epoch");
        }
    }

    private static void liveGeometryReplayUsesOnlyCompletedPacketProofs() {
        var first = epoch(1L, 1L);
        var next = epoch(2L, 1L);
        var replay = new GiDirectGeometryReplay();
        replay.reset(first);
        replay.requireCascade(first, 0, true);
        try (var arena = Arena.ofConfined()) {
            var header = arena.allocate(GiDirectSourceGpuResources.HEADER_BYTES, 8);
            var bricks = arena.allocate(4L * GiDirectSourceGpuResources.BRICK_BYTES, 8);
            int stride = GiSemanticDirectFieldView.CELLS_PER_BRICK * GiDirectSourceGpuResources.CELL_BYTES;
            var cells = arena.allocate(4L * stride, 8);
            var sources = arena.allocate(3L * GiDirectSourceGpuResources.SOURCE_BYTES, 8);
            var packet = new GiDirectSourceGpuResources.PreparedBatch(header, bricks, cells, sources, 4, 3);
            for (int i = 1; i < 4; i++) {
                bricks.set(ValueLayout.JAVA_INT.withOrder(ByteOrder.LITTLE_ENDIAN),
                        (long) i * GiDirectSourceGpuResources.BRICK_BYTES + 20, 1);
            }
            // An emitter without external lights, an empty brick, a content brick
            // whose last cell traces rays, and a conservative UNKNOWN brick.
            cells.set(ValueLayout.JAVA_BYTE, 8L, (byte) GiDirectSourceGpuResources.GEOMETRY_CONTENT);
            cells.set(ValueLayout.JAVA_BYTE, stride + 8L, (byte) GiDirectSourceGpuResources.GEOMETRY_EMPTY);
            cells.set(ValueLayout.JAVA_BYTE, 3L * stride - GiDirectSourceGpuResources.CELL_BYTES + 8L,
                    (byte) GiDirectSourceGpuResources.GEOMETRY_CONTENT);
            check(packet.geometryIndependentMask() == 0b1011, "external ray dependencies lost");
            for (int flag : new int[]{108, 140}) {
                header.set(ValueLayout.JAVA_FLOAT.withOrder(ByteOrder.LITTLE_ENDIAN), flag, 1.0f);
                check(packet.geometryIndependentMask() == 0b1010, "sky or sun ray skipped");
                header.set(ValueLayout.JAVA_FLOAT.withOrder(ByteOrder.LITTLE_ENDIAN), flag, 0.0f);
            }
            replay.completeBatch(first, new int[]{0, 1, 2, 63}, 4, packet.geometryIndependentMask());
        }
        // Replacing the emitter-only packet with one that traces rays revokes its proof.
        replay.completeBatch(first, new int[]{0}, 1, 0);
        replay.completeBatch(first, new int[]{4, 65, 5}, 3, 0);
        replay.completeBatch(first, new int[]{66}, 1, 0);
        replay.completeBatch(next, new int[]{2}, 1, 1);
        check(!replay.canBegin(first, 0, false) && replay.canBegin(first, 0, true)
                        && replay.begin(first, 0, true),
                "live replay must wait for settled stamps and preserve G6 dirt");
        check(replay.pendingBrickMask(0) == ~((1L << 63) | 0x32L)
                        && replay.replayQueuedBricks() == 60 && replay.blocksPublication(0),
                "expected only slots 1, 4, 5 and 63 exempt from the second sweep");
        replay.rotate(next, 0b111L);
        check(replay.pendingBrickMask(0) == ~((1L << 63) | 0x32L),
                "unchanged geometry dropped unfinished live replay");
        replay.reset(next);
        replay.requireCascade(next, 0, true);
        check(replay.begin(next, 0, true) && replay.pendingBrickMask(0) == -1L,
                "structural reset inherited old completion proofs");

        for (boolean live : new boolean[]{false, true}) {
            replay.reset(first);
            replay.requireCascade(first, 2, true);
            int[] ids = new int[16];
            for (int offset = 128; offset < 192; offset += 16) {
                for (int i = 0; i < ids.length; i++) ids[i] = offset + i;
                replay.completeBatch(first, ids, ids.length, 0xffff);
            }
            check(replay.begin(first, 2, live)
                            && replay.pendingBrickMask(2) == (live ? 0L : -1L)
                            && replay.replayQueuedBricks() == (live ? 0L : 64L)
                            && replay.blocksPublication(2) != live
                            && replay.g6AffectedCascadeMask() == (live ? 0L : 4L),
                    "ray-free live completion or frozen full-sweep contract regressed");
        }
    }

    private static void geometryReplayIsCascadeScopedAndSurvivesEpochRollover() {
        long[] before = new long[GiDirectSourceLayout.TOTAL_BRICKS];
        long[] after = before.clone();
        check(GiDirectGeometryReplay.changedCascadeMask(before, after) == 0L,
                "source-only dynamic epoch invented geometry dirt");
        after[GiDirectSourceLayout.brickId(1, 2, 1, 3)] = 9L;
        after[GiDirectSourceLayout.brickId(2, 0, 0, 0)] = 4L;
        long changed = GiDirectGeometryReplay.changedCascadeMask(before, after);
        check(changed == ((1L << 1) | (1L << 2)),
                "geometry stamp change did not select only touched cascades");

        GiDirectSourceEpoch first = epoch(1L, 1L);
        GiDirectSourceEpoch successor = epoch(2L, 1L);
        GiDirectSourceEpoch sourceOnly = epoch(2L, 2L);
        GiDirectGeometryReplay replay = new GiDirectGeometryReplay();
        replay.reset(first);
        replay.requireCascade(first, 0, true);
        replay.requireCascade(first, 2, false);
        check(replay.requiredCascadeMask() == ((1L << 0) | (1L << 2))
                        && replay.blocksPublication(0) && !replay.blocksPublication(1),
                "C0/C2 geometry dirt leaked to a clean C1 cascade");
        check(!replay.canBegin(first, 0, false),
                "geometry replay began before primary geometry/source inputs settled");
        check(replay.canBegin(first, 0, true) && replay.begin(first, 0),
                "C0 geometry replay did not begin with G6 invalidation ownership");
        check(replay.pendingBrickMask(0) == GiDirectGeometryReplay.ALL_BRICKS
                        && replay.replayQueuedBricks() == 64L,
                "C0 replay did not cover all fixed receiver bricks");
        replay.requireCascade(first, 0, true);
        check(replay.requiredCascadeMask() == (1L << 2),
                "same-epoch pending sweep re-armed indefinitely");

        int[] firstSixteen = new int[16];
        for (int index = 0; index < firstSixteen.length; index++) {
            firstSixteen[index] = GiDirectSourceLayout.brickId(0, index & 3,
                    (index >> 2) & 3, index >> 4);
        }
        replay.completeBatch(first, firstSixteen, firstSixteen.length);

        // Content/source-only identity rotation preserves completed geometry work and leaves
        // unfinished (including old in-flight) bits set for requeue under the new epoch.
        int[] origins = new int[GiDirectSourceLayout.CASCADE_COUNT * 3];
        long[] geometry = new long[GiDirectSourceLayout.TOTAL_BRICKS];
        long preservable = GiDirectGeometryReplay.preservableCascadeMask(
                first, successor, origins, origins, geometry, geometry);
        check(preservable == ((1L << GiDirectSourceLayout.CASCADE_COUNT) - 1L),
                "content-only epoch did not prove unchanged geometry and placement");
        replay.rotate(successor, preservable);
        long remaining = GiDirectGeometryReplay.ALL_BRICKS & ~((1L << 16) - 1L);
        check(replay.blocksPublication(0) && replay.pendingBrickMask(0) == remaining
                        && replay.requiredCascadeMask() == (1L << 2),
                "source-only epoch discarded completed geometry replay progress");
        GiDirectDirtyQueue replayQueue = new GiDirectDirtyQueue();
        replayQueue.rotateEpoch(successor);
        GiDirectSourceCoordinator.enqueueGeometryReplayMask(
                replayQueue, successor, 0, replay.pendingBrickMask(0), 10L
        );
        check(replayQueue.pendingCount() == 48,
                "source-only epoch did not requeue exactly the unfinished replay bricks");
        int[] stale = {GiDirectSourceLayout.brickId(0, 0, 0, 0)};
        replay.completeBatch(first, stale, stale.length);
        check(replay.pendingBrickMask(0) == remaining && replay.blocksPublication(0),
                "stale old-epoch completion cleared preserved current replay work");

        int[] remainder = new int[48];
        int destination = 0;
        for (int local = 16; local < 64; local++) {
            remainder[destination++] = GiDirectSourceLayout.brickId(0, local & 3,
                    (local >> 2) & 3, local >> 4);
        }
        replay.completeBatch(successor, remainder, 32);
        int[] lastSixteen = java.util.Arrays.copyOfRange(remainder, 32, remainder.length);
        check(!replay.finishesInBatch(0, lastSixteen, lastSixteen.length - 1)
                        && replay.finishesInBatch(0, lastSixteen, lastSixteen.length)
                        && !replay.finishesInBatch(2, lastSixteen, lastSixteen.length),
                "only the accepted final replay batch may expose the cascade in the same submit");
        replay.completeBatch(successor, lastSixteen, lastSixteen.length);
        check(!replay.blocksPublication(0) && replay.blocksPublication(2),
                "completed C0 replay did not release only C0 publication");

        // Dynamic/source-only rollover leaves no geometry debt and must not trigger another sweep.
        replay.rotate(sourceOnly, preservable);
        check(!replay.blocksPublication(0) && replay.blocksPublication(2)
                        && replay.replayQueuedBricks() == 0L,
                "source-only rollover spuriously replayed converged C0 geometry");
        check(replay.canBegin(sourceOnly, 2, true) && !replay.begin(sourceOnly, 2),
                "clean geometry replay incorrectly marked C2 as physical G6 dirt");

        GiDirectGeometryReplay changedGeometryReplay = new GiDirectGeometryReplay();
        changedGeometryReplay.reset(first);
        changedGeometryReplay.requireCascade(first, 1, true);
        check(changedGeometryReplay.begin(first, 1), "C1 geometry replay did not begin");
        changedGeometryReplay.completeBatch(first, new int[]{
                GiDirectSourceLayout.brickId(1, 0, 0, 0),
                GiDirectSourceLayout.brickId(1, 1, 0, 0)
        }, 2);
        long[] changedGeometry = geometry.clone();
        changedGeometry[GiDirectSourceLayout.brickId(1, 2, 0, 0)]++;
        long changedPreservable = GiDirectGeometryReplay.preservableCascadeMask(
                first, successor, origins, origins, geometry, changedGeometry);
        check((changedPreservable & (1L << 1)) == 0L
                        && (changedPreservable & (1L << 0)) != 0L,
                "geometry stamp delta did not invalidate only its own cascade progress");
        changedGeometryReplay.rotate(successor, changedPreservable);
        check(changedGeometryReplay.pendingBrickMask(1) == 0L
                        && changedGeometryReplay.requiredCascadeMask() == (1L << 1)
                        && changedGeometryReplay.blocksPublication(1),
                "changed geometry did not restart the entire affected cascade");
        check(changedGeometryReplay.canBegin(successor, 1, true)
                        && changedGeometryReplay.begin(successor, 1)
                        && changedGeometryReplay.pendingBrickMask(1) == GiDirectGeometryReplay.ALL_BRICKS,
                "changed geometry replay did not requeue all 64 C1 bricks");
        replay.requireCascade(sourceOnly, 0, true);
        replay.begin(sourceOnly, 0);
        replay.completeBatch(sourceOnly, firstSixteen, firstSixteen.length);
        replay.completeBatch(sourceOnly, new int[]{
                GiDirectSourceLayout.brickId(2, 0, 0, 0),
                GiDirectSourceLayout.brickId(2, 1, 0, 0)
        }, 2);
        int[] scrolledOrigins = origins.clone();
        scrolledOrigins[0] += 2;
        GiDirectSourceEpoch scrolled = new GiDirectSourceEpoch(1L, 1L, 1L, 2L, 1L, 3L,
                sourceOnly.staticLightWorld(), 1L, 2L);
        long scrollPreservable = GiDirectGeometryReplay.preservableCascadeMask(
                sourceOnly, scrolled, origins, scrolledOrigins, geometry, geometry);
        check(scrollPreservable == ((1L << 1) | (1L << 2)),
                "near scroll did not preserve the exact unmoved coarse grids");
        replay.rotate(scrolled, scrollPreservable);
        check(replay.requiredCascadeMask() == 1L && replay.pendingBrickMask(0) == 0L
                        && replay.pendingBrickMask(2) == (GiDirectGeometryReplay.ALL_BRICKS & ~3L)
                        && replay.replayQueuedBricks() == 62L,
                "near scroll failed to restart moved C0 or lost completed C2 replay progress");
        check(GiDirectGeometryReplay.preservableCascadeMask(
                        scrolled, sourceOnly, origins, origins, geometry, geometry) == 0L,
                "a regressed clipmap generation preserved replay progress");
        GiDirectSourceEpoch structural = new GiDirectSourceEpoch(1L, 1L, 2L, 2L, 1L, 3L,
                sourceOnly.staticLightWorld(), 1L, 2L);
        check(GiDirectGeometryReplay.preservableCascadeMask(
                        sourceOnly, structural, origins, origins, geometry, geometry) == 0L,
                "a changed material epoch preserved stale replay progress");
    }

    private static void liveInjectionsFollowTheLatestGeometryPerCascade() {
        var first = epoch(1L, 1L);
        var next = epoch(2L, 1L);
        var replay = new GiDirectGeometryReplay();
        replay.reset(first);
        replay.requireCascade(first, 0, true);
        replay.requireCascade(first, 1, true);
        replay.completeBatch(first, new int[]{0, 1, 64}, 3, 0b010, 0b011);
        replay.completeBatch(first, new int[]{2, 65}, 2, 0, 0);
        // A new C0 blocker revokes C0 ray results. The ray-free brick and C1 survive.
        replay.completeBatch(first, new int[]{3, 4, 66}, 3, 0, 0b001);
        replay.completeBatch(first, new int[]{63, 67}, 2, 0, 0);
        replay.completeBatch(next, new int[]{5}, 1, 0, 0b001);
        replay.rotate(next, 0b111);
        check(replay.begin(next, 0, true) && replay.begin(next, 1, true)
                        && replay.pendingBrickMask(0) == ~(Long.MIN_VALUE | 0b11010L)
                        && replay.pendingBrickMask(1) == ~0b1111L,
                "G3 reused stale occlusion or lost injections made after the last geometry update");
        replay.reset(first);
        replay.requireCascade(first, 0, true);
        replay.completeBatch(first, new int[]{0, 1}, 2, 0, 1);
        replay.rotate(next, 0b110);
        check(replay.begin(next, 0, true) && replay.pendingBrickMask(0) == -1L,
                "G3 carried injections across a different physical grid");
    }

    private static void nearOcclusionUsesConservativeRayBounds() {
        for (int a = 0; a < 64; a++) for (int b = 0; b < 64; b++) {
            int x0 = Math.min(a & 3, b & 3), x1 = Math.max(a & 3, b & 3);
            int y0 = Math.min((a >> 2) & 3, (b >> 2) & 3), y1 = Math.max((a >> 2) & 3, (b >> 2) & 3);
            int z0 = Math.min(a >> 4, b >> 4), z1 = Math.max(a >> 4, b >> 4);
            long expected = 0L;
            for (int z = z0; z <= z1; z++) for (int y = y0; y <= y1; y++) {
                for (int x = x0; x <= x1; x++) expected |= 1L << GiDirectSourceLayout.brickId(0, x, y, z);
            }
            check(GiDirectSourceGpuResources.PreparedBatch.box(x0, x1, y0, y1, z0, z1) == expected,
                    "conservative near footprint lost a brick");
        }
        try (var arena = Arena.ofConfined()) {
            var header = arena.allocate(GiDirectSourceGpuResources.HEADER_BYTES, 8);
            var bricks = arena.allocate(GiDirectSourceGpuResources.BRICK_BYTES, 8);
            var cells = arena.allocate((long) GiSemanticDirectFieldView.CELLS_PER_BRICK
                    * GiDirectSourceGpuResources.CELL_BYTES, 8);
            var sources = arena.allocate(2L * GiDirectSourceGpuResources.SOURCE_BYTES, 8);
            var packet = new GiDirectSourceGpuResources.PreparedBatch(header, bricks, cells, sources, 1, 2);
            var f32 = ValueLayout.JAVA_FLOAT.withOrder(ByteOrder.LITTLE_ENDIAN);
            var i32 = ValueLayout.JAVA_INT.withOrder(ByteOrder.LITTLE_ENDIAN);
            header.set(f32, 140, 1);
            check(packet.nearGeometryReads(0, 21) == ((1L << 21) | (1L << 25) | (1L << 29)),
                    "sky column escaped its near grid");
            header.set(f32, 108, 1);
            header.set(f32, 96, -1);
            header.set(f32, 104, 1);
            long diagonal = packet.nearGeometryReads(0, 21);
            check((diagonal & (1L << 52)) != 0 && (diagonal & (1L << 22)) == 0,
                    "directional signs or sky union lost");
            header.fill((byte) 0);
            bricks.set(i32, 16, 1);
            bricks.set(i32, 20, 1);
            for (int axis = 0; axis < 3; axis++) {
                sources.set(f32, GiDirectSourceGpuResources.SOURCE_BYTES + 4L * axis, 8.0f);
            }
            check(packet.nearGeometryReads(0, 63) == -1L,
                    "point-source supercover dropped boundary neighbours");
            bricks.set(i32, 16, 2);
            check(packet.nearGeometryReads(0, 0) == -1L, "malformed source span narrowed replay");
        }
        var replay = new GiDirectGeometryReplay();
        var first = epoch(1L, 1L);
        var next = epoch(2L, 1L);
        replay.reset(first);
        replay.completeBatch(first, new int[]{1, 2}, 2, 0, 1, 6L, new long[]{2L, 4L | Long.MIN_VALUE});
        replay.rotate(next, 0b110, true);
        replay.requireCascade(next, 0, true);
        replay.completeBatch(next, new int[]{63}, 1, 0, 1, Long.MIN_VALUE, new long[]{-1L});
        check(replay.begin(next, 0, true) && replay.pendingBrickMask(0) == ~(2L | Long.MIN_VALUE),
                "unchanged injection was discarded or the distant blocker did not invalidate its ray");
        replay.restartNearAfterFailure(next);
        check(replay.begin(next, 0, true) && replay.pendingBrickMask(0) == -1L,
                "partial native failure retained unproven occlusion");
        long[] content = new long[GiDirectSourceLayout.TOTAL_BRICKS];
        long[] geometry = new long[GiDirectSourceLayout.TOTAL_BRICKS];
        Arrays.fill(content, 4L);
        Arrays.fill(geometry, 5L);
        var accepted = new GiDirectSourceCoordinator.AcceptedBatch();
        accepted.admit(next, new int[]{1, 66}, 2, content, geometry, content, 10L, 11L, 12L, 0L, 0L);
        check(accepted.invalidateFailedWrites(content, geometry)
                        && content[1] == 0 && content[66] == 0 && geometry[1] == 0 && geometry[66] == 0
                        && content[2] == 4 && geometry[2] == 5,
                "G3 failed write did not revoke exactly the uncertain stamps");
    }

    private static void groupedReceiptsMustBeCompleteAndCurrent() {
        for (int count = 0; count <= 4; count++) {
            for (int ok = -1; ok <= 4; ok++) for (int errors = -1; errors <= 4; errors++) {
                for (boolean current : new boolean[]{true, false}) {
                    int expected = GiDirectSourceGpuResources.STATUS_INVALID;
                    if (count > 0 && count <= 3 && ok >= 0 && ok + errors == count) {
                        if (errors == 1) expected = GiDirectSourceGpuResources.STATUS_REJECTED;
                        if (errors == 0 && current) expected = GiDirectSourceGpuResources.STATUS_OK;
                    }
                    int result = GiDirectSourceGpuResources.completedGroupStatus(
                            count, 12, 34, 12 + ok, 34 + errors, current);
                    check(expected == result, "G3 group accepted a partial, mixed, stale or regressed receipt");
                }
            }
        }
    }

    private static void groupedNearWritesRetainExactOwnership() {
        var epoch = epoch(1L, 1L);
        var queue = new GiDirectDirtyQueue();
        queue.rotateEpoch(epoch);
        for (int i = 0; i < 43; i++) queue.enqueue(epoch, i, 1L);
        queue.enqueue(epoch, 64, 1L);
        int[][] packets = new int[GiDirectSourceGpuResources.MAX_PENDING_BATCHES][16];
        int[] sizes = {16, 16, 11};
        long seen = 0L;
        for (int i = 0; i < packets.length; i++) {
            int count = queue.drainTo(epoch, i + 1, packets[i], true, 0L, i > 0);
            check(count == sizes[i], "G3 continuation consumed outer work");
            for (int j = 0; j < count; j++) {
                long bit = 1L << packets[i][j];
                check((seen & bit) == 0L, "G3 continuation repeated a write");
                seen |= bit;
            }
        }
        check(queue.inFlightCount() == 43 && queue.pendingCount() == 1, "G3 group ownership drift");
        for (int i = 0; i < packets.length; i++) queue.retryBatch(epoch, packets[i], sizes[i], 3L);
        check(queue.pendingCount() == 44 && queue.inFlightCount() == 0, "G3 failed group lost writes");
        var replay = new GiDirectGeometryReplay();
        replay.reset(epoch);
        replay.requireCascade(epoch, 0, true);
        replay.completeBatch(epoch, new int[]{1}, 1, 0, 1, 2L, new long[]{2L | Long.MIN_VALUE});
        int[] second = {2, 63};
        replay.completeBatch(epoch, second, 2, 0, 1, Long.MIN_VALUE, new long[]{4L, 2L | Long.MIN_VALUE});
        replay.revokeCrossPacketReads(second, 2, 2L);
        check(replay.begin(epoch, 0, true) && replay.pendingBrickMask(0) == ~4L,
                "G3 cross-packet reads retained a dependency in either direction");
    }

    private static void nearBlockerUpdatesPrecedeLightOnlyWork() {
        var epoch = epoch(1L, 1L);
        var queue = new GiDirectDirtyQueue();
        queue.rotateEpoch(epoch);
        for (int i = 64; i < 80; i++) queue.enqueue(epoch, i, 0L);
        long tick = GiDirectDirtyQueue.STARVATION_TICKS;
        for (int i = 0; i < 16; i++) queue.enqueue(epoch, i, tick);
        queue.enqueue(epoch, 63, tick);
        int[] batch = new int[16];
        check(queue.drainTo(epoch, tick, batch, true, Long.MIN_VALUE | 1L << 14) == 16
                        && batch[0] == 64 && batch[3] == 67 && batch[4] == 14 && batch[5] == 63
                        && batch[6] == 0 && batch[15] == 9,
                "G3 must preserve aged work and prefer queued near geometry during live replay");
        queue.completeBatch(epoch, batch, 16);
        check(queue.drainTo(epoch, tick + 1, batch, true, Long.MIN_VALUE) == 16
                        && batch[0] == 68 && batch[4] == 10 && batch[8] == 15 && batch[9] == 72
                        && queue.telemetry().algebraIsExact(),
                "G3 re-admitted a retired blocker or withheld spare slots from older work");
    }

    private static void frozenTransportSettlementSurvivesIncrementalReplay() {
        int count = GiDirectSourceLayout.TOTAL_BRICKS;
        long[] content = new long[count], geometry = new long[count], sources = new long[count];
        long[] desiredContent = new long[count], desiredGeometry = new long[count], desiredSources = new long[count];
        desiredContent[21] = 12L;
        desiredGeometry[37] = 7L;
        desiredSources[21] = 19L;
        System.arraycopy(desiredContent, 0, content, 0, count);
        System.arraycopy(desiredGeometry, 0, geometry, 0, count);
        System.arraycopy(desiredSources, 0, sources, 0, count);
        // Simulate a post-scroll epoch where only changed bricks and the replay were queued;
        // historical full-volume validity remains latched, while this epoch's counter is not.
        var incremental = new GiDirectDirtyQueue.EpochTelemetry(67L, 67L, 0L, 0, 0, false);
        check(GiDirectSourceCoordinator.isFrozenTransportPopulationSettled(
                        true, incremental, false, content, geometry, sources,
                        desiredContent, desiredGeometry, desiredSources),
                "incrementally converged frozen source demanded a new 192-brick enqueue");
        check(!GiDirectSourceCoordinator.isFrozenTransportPopulationSettled(
                        true, new GiDirectDirtyQueue.EpochTelemetry(19L, 18L, 0L, 1, 0, false),
                        false, content, geometry, sources, desiredContent, desiredGeometry, desiredSources),
                "partial incremental queue exposed frozen transport");
        check(!GiDirectSourceCoordinator.isFrozenTransportPopulationSettled(
                        true, incremental, true, content, geometry, sources,
                        desiredContent, desiredGeometry, desiredSources),
                "pending replay exposed frozen transport");
        desiredGeometry[37]++;
        check(!GiDirectSourceCoordinator.isFrozenTransportPopulationSettled(
                        true, incremental, false, content, geometry, sources,
                        desiredContent, desiredGeometry, desiredSources),
                "stale geometry stamp exposed frozen transport");
        check(!GiDirectSourceCoordinator.isFrozenTransportPopulationSettled(
                        false, incremental, false, content, geometry, sources,
                        content, geometry, sources),
                "never-established full volume exposed frozen transport");
    }

    private static void queueBoundsCoalescingAndStarvation() {
        GiDirectSourceEpoch epoch = epoch(1L, 1L);
        GiDirectDirtyQueue queue = new GiDirectDirtyQueue();
        queue.rotateEpoch(epoch);
        queue.enqueueAll(epoch, 0L);
        check(queue.enqueue(epoch, 0, 1L) == GiDirectDirtyQueue.OfferResult.COALESCED, "coalescing");
        int[] batch = new int[GiDirectSourceLayout.TOTAL_BRICKS];
        int drained = queue.drainTo(epoch, GiDirectDirtyQueue.STARVATION_TICKS, batch);
        check(drained == GiDirectSourceLayout.MAX_DRAIN_PER_FRAME, "bounded drain");
        check(queue.telemetry().pending() == GiDirectSourceLayout.TOTAL_BRICKS - drained, "pending count");
        check(queue.telemetry().inFlight() == drained
                        && queue.telemetry().algebraIsExact(),
                "drained G3 work lost fixed in-flight ownership");
        check(queue.telemetry().starvationPromotions() == drained, "starvation promotion");
        check(queue.telemetry().fullVolumeRebuilds() == 1L,
                "initial full-field invalidation was not counted exactly once");
    }

    private static void nearReplaySharesAgedOuterBatches() {
        GiDirectSourceEpoch epoch = epoch(1L, 1L);
        for (boolean recovering : new boolean[] {false, true}) {
            GiDirectDirtyQueue queue = new GiDirectDirtyQueue();
            queue.rotateEpoch(epoch);
            int outer = GiDirectSourceLayout.BRICKS_PER_CASCADE;
            int[] batch = new int[GiDirectSourceLayout.MAX_DRAIN_PER_FRAME];
            for (int i = 0; i < 32; i++) queue.enqueue(epoch, outer + i, 0);
            long tick = GiDirectDirtyQueue.STARVATION_TICKS;
            for (int i = 0; i < 14; i++) queue.enqueue(epoch, i, tick);
            check(queue.drainTo(epoch, tick, batch, recovering) == 16, "short G3 recovery batch");
            for (int i = 0; i < 16; i++) {
                check(batch[i] == (recovering && i >= 4 ? i - 4 : outer + i),
                        "G3 near recovery lost age order or blocked all near work");
            }
            queue.completeBatch(epoch, batch, 16);
            check(queue.drainTo(epoch, tick + 1, batch, recovering) == 16,
                    "unused near slots must drain outer work");
            check(!recovering || (batch[0] == outer + 4 && batch[4] == 12 && batch[5] == 13
                            && batch[6] == outer + 8 && batch[15] == outer + 17),
                    "G3 recovery failed to hand spare slots back in age order");
            queue.completeBatch(epoch, batch, 16);
            check(queue.telemetry().algebraIsExact() && queue.pendingCount() == 14,
                    "G3 recovery changed queue accounting");
        }
    }

    private static void nearCascadePreemptsOuterBacklogWithoutStarvingIt() {
        GiDirectSourceEpoch epoch = epoch(1L, 1L);
        GiDirectDirtyQueue queue = new GiDirectDirtyQueue();
        queue.rotateEpoch(epoch);
        int outer = GiDirectSourceLayout.brickId(1, 0, 0, 0);
        queue.enqueue(epoch, outer, 1L);
        queue.enqueue(epoch, GiDirectSourceLayout.brickId(0, 0, 0, 0), 2L);
        int[] one = new int[1];
        check(queue.drainTo(epoch, 2L, one) == 1 && one[0] == 0,
                "fresh C0 did not preempt stale outer-cascade backlog");
        check(queue.completeBatch(epoch, one, 1) == GiDirectDirtyQueue.CompletionResult.COMPLETED,
                "near-cascade priority fixture did not retire C0 ownership");

        queue.enqueue(epoch, GiDirectSourceLayout.brickId(0, 1, 0, 0), 17L);
        check(queue.drainTo(epoch, 17L, one) == 1 && one[0] == outer,
                "starved outer-cascade work lost its bounded promotion to fresh C0");
    }

    private static void acceptedFailureRetriesAndStaleCompletionCannotPublish() {
        GiDirectSourceEpoch current = epoch(1L, 1L);
        GiDirectDirtyQueue priorityQueue = new GiDirectDirtyQueue();
        priorityQueue.rotateEpoch(current);
        for (int brick = 0; brick < GiDirectSourceLayout.MAX_DRAIN_PER_FRAME + 1; brick++) {
            priorityQueue.enqueue(current, brick, 1L);
        }
        int[] priorityBatch = new int[GiDirectSourceLayout.MAX_DRAIN_PER_FRAME];
        int priorityCount = priorityQueue.drainTo(current, 1L, priorityBatch);
        int[] acceptedPriority = Arrays.copyOf(priorityBatch, priorityCount);
        priorityQueue.retryBatch(current, priorityBatch, priorityCount, 2L);
        int repeatedCount = priorityQueue.drainTo(current, 2L, priorityBatch);
        check(repeatedCount == priorityCount
                        && Arrays.equals(acceptedPriority, priorityBatch),
                "failed G3 batch was delayed behind younger backlog");

        GiDirectDirtyQueue queue = new GiDirectDirtyQueue();
        queue.rotateEpoch(current);
        queue.enqueue(current, 3, 1L);
        queue.enqueue(current, 7, 1L);
        int[] drained = new int[GiDirectSourceLayout.MAX_DRAIN_PER_FRAME];
        int count = queue.drainTo(current, 1L, drained);
        check(count == 2 && queue.telemetry().pending() == 0
                        && queue.telemetry().inFlight() == 2,
                "accepted G3 batch was not retained in flight");

        long[] desiredStamps = new long[GiDirectSourceLayout.TOTAL_BRICKS];
        long[] desiredGeometryStamps = new long[GiDirectSourceLayout.TOTAL_BRICKS];
        long[] desiredKeys = new long[GiDirectSourceLayout.TOTAL_BRICKS];
        long[] submittedStamps = new long[GiDirectSourceLayout.TOTAL_BRICKS];
        long[] submittedGeometryStamps = new long[GiDirectSourceLayout.TOTAL_BRICKS];
        long[] submittedKeys = new long[GiDirectSourceLayout.TOTAL_BRICKS];
        desiredStamps[3] = 31L;
        desiredStamps[7] = 37L;
        desiredGeometryStamps[7] = 29L;
        desiredKeys[3] = 41L;
        desiredKeys[7] = 43L;
        GiDirectSourceCoordinator.AcceptedBatch accepted =
                new GiDirectSourceCoordinator.AcceptedBatch();
        accepted.admit(
                current, drained, count, desiredStamps, desiredGeometryStamps, desiredKeys,
                1L, 101L, 103L, 10L, 2L
        );
        check(accepted.classify(current, GiDirectSourceGpuResources.STATUS_BUSY)
                        == GiDirectSourceCoordinator.AcceptedBatchState.IN_FLIGHT,
                "in-flight G3 completion was retired early");
        check(accepted.classify(current, GiDirectSourceGpuResources.STATUS_REJECTED)
                        == GiDirectSourceCoordinator.AcceptedBatchState.FAILED_CURRENT,
                "failed accepted G3 completion was not classified for retry");
        check(queue.retryBatch(
                        accepted.epoch(), accepted.brickIds(), accepted.count(),
                        accepted.sourceTick()) == GiDirectDirtyQueue.CompletionResult.COMPLETED,
                "failed accepted G3 batch was not requeued");
        accepted.clear();
        check(queue.telemetry().pending() == 2 && queue.telemetry().inFlight() == 0
                        && submittedStamps[3] == 0L && submittedKeys[7] == 0L,
                "failed G3 completion published or lost its unchanged inputs");

        int retried = queue.drainTo(current, 2L, drained);
        check(retried == count && drained[0] == 3 && drained[1] == 7,
                "unchanged G3 inputs did not repeat the same accepted batch");
        accepted.admit(
                current, drained, retried, desiredStamps, desiredGeometryStamps, desiredKeys,
                2L, 107L, 109L, 10L, 3L
        );
        check(accepted.classify(current, GiDirectSourceGpuResources.STATUS_OK)
                        == GiDirectSourceCoordinator.AcceptedBatchState.COMPLETED_CURRENT,
                "successful retry did not restore current native readiness");
        check(queue.completeBatch(
                        accepted.epoch(), accepted.brickIds(), accepted.count())
                        == GiDirectDirtyQueue.CompletionResult.COMPLETED,
                "successful G3 retry did not retire current ownership");
        check(accepted.publishTo(submittedStamps, submittedGeometryStamps, submittedKeys) == 1
                        && submittedGeometryStamps[7] == 29L,
                "retry lost the cascade whose geometry changed");
        accepted.clear();
        check(submittedStamps[3] == 31L && submittedStamps[7] == 37L
                        && submittedKeys[3] == 41L && submittedKeys[7] == 43L
                        && queue.telemetry().pending() == 0
                        && queue.telemetry().inFlight() == 0
                        && queue.telemetry().algebraIsExact(),
                "successful G3 retry did not publish the current field exactly once");

        queue.enqueue(current, 11, 3L);
        count = queue.drainTo(current, 3L, drained);
        desiredStamps[11] = 47L;
        desiredKeys[11] = 53L;
        accepted.admit(
                current, drained, count, desiredStamps, desiredGeometryStamps, desiredKeys,
                3L, 113L, 127L, 11L, 3L
        );
        GiDirectSourceEpoch next = epoch(2L, 2L);
        queue.rotateEpoch(next);
        check(accepted.classify(next, GiDirectSourceGpuResources.STATUS_OK)
                        == GiDirectSourceCoordinator.AcceptedBatchState.STALE_COMPLETION,
                "superseded G3 completion was treated as current");
        check(accepted.classify(next, GiDirectSourceGpuResources.STATUS_INVALID)
                        == GiDirectSourceCoordinator.AcceptedBatchState.INVALID_COMPLETION,
                "invalid completion receipt was hidden as a stale success");
        accepted.clear();
        check(submittedStamps[11] == 0L && submittedKeys[11] == 0L
                        && queue.telemetry().discarded() == 1L,
                "stale G3 completion published submitted identity");
    }

    private static void rotatedLifetimeCountersCanProveASettledCurrentField() {
        GiDirectSourceEpoch first = epoch(1L, 1L);
        GiDirectSourceEpoch second = epoch(2L, 2L);
        GiDirectDirtyQueue queue = new GiDirectDirtyQueue();
        queue.rotateEpoch(first);
        queue.enqueueAll(first, 0L);
        int[] batch = new int[GiDirectSourceLayout.MAX_DRAIN_PER_FRAME];
        for (int iteration = 0; iteration < 2; iteration++) {
            int count = queue.drainTo(first, iteration, batch);
            queue.completeBatch(first, batch, count);
        }
        queue.rotateEpoch(second);
        queue.enqueueAll(second, 4L);
        for (int iteration = 0; iteration < 12; iteration++) {
            int count = queue.drainTo(second, 4L + iteration, batch);
            queue.completeBatch(second, batch, count);
        }
        GiDirectDirtyQueue.Telemetry telemetry = queue.telemetry();
        check(telemetry.queued() == 384L && telemetry.completed() == 224L
                        && telemetry.discarded() == 160L && telemetry.pending() == 0,
                "rotated G3 lifetime counters changed");
        check(GiDirectSourceCoordinator.isSettledTransportSource(queue.epochTelemetry()),
                "settled current G3 epoch was confused with lifetime discard history");
        queue.enqueue(second, 0, 40L);
        check(!GiDirectSourceCoordinator.isSettledTransportSource(queue.epochTelemetry()),
                "pending current G3 work was admitted to G4");
    }

    private static void liveNearReadsRequireCompletedDisjointTextures() {
        var accepted = new GiDirectSourceCoordinator.AcceptedBatch();
        long[] stamps = new long[GiDirectSourceLayout.TOTAL_BRICKS];
        var current = epoch(1L, 1L);
        for (int id : new int[]{0, 63, 64, 191}) {
            accepted.admit(current, new int[]{90, id}, 2, stamps, stamps, stamps, 11, 12, 13, 0, 0);
            accepted.recordUnchangedNear(false);
            check(!accepted.preservesNear(current), "unready field authorized a near read");
            accepted.recordUnchangedNear(true);
            check(accepted.preservesNear(current) == (id >= 64), "near write misclassified");
            check(!accepted.preservesNear(epoch(2L, 1L)), "near read crossed field identity");
            accepted.clear();
            check(!accepted.preservesNear(current), "retired near proof survived");
        }
    }

    private static void sameCommandProjectedSourceSurvivesExactIdentityChurn() {
        long[] desiredStamps = new long[GiDirectSourceLayout.TOTAL_BRICKS];
        long[] desiredGeometryStamps = new long[GiDirectSourceLayout.TOTAL_BRICKS];
        long[] desiredKeys = new long[GiDirectSourceLayout.TOTAL_BRICKS];
        long[] submittedStamps = new long[GiDirectSourceLayout.TOTAL_BRICKS];
        long[] submittedGeometryStamps = new long[GiDirectSourceLayout.TOTAL_BRICKS];
        long[] submittedKeys = new long[GiDirectSourceLayout.TOTAL_BRICKS];
        int[] acceptedBricks = new int[GiDirectSourceLayout.MAX_DRAIN_PER_FRAME];
        GiDirectSourceCoordinator.AcceptedBatch accepted =
                new GiDirectSourceCoordinator.AcceptedBatch();

        // TELEPORT_OUT keeps publishing one or two exact G3 changes per renderer submit. There
        // is deliberately no quiet frame here: every current batch must authorize only its own
        // command buffer and must close the complete selected-cascade gap set.
        for (long submit = 1L; submit <= 190L; submit++) {
            int first = (int) (submit % GiDirectSourceLayout.BRICKS_PER_CASCADE);
            int second = (int) ((submit * 17L + 5L)
                    % GiDirectSourceLayout.BRICKS_PER_CASCADE);
            if (second == first) {
                second = (second + 1) % GiDirectSourceLayout.BRICKS_PER_CASCADE;
            }
            acceptedBricks[0] = first;
            acceptedBricks[1] = second;
            desiredStamps[first] = 1_000L + submit;
            desiredStamps[second] = 2_000L + submit;
            desiredGeometryStamps[first] = 3_000L + submit;
            desiredGeometryStamps[second] = 4_000L + submit;
            desiredKeys[first] = 3_000L + submit;
            desiredKeys[second] = 4_000L + submit;
            long commandBufferAddress = 10_000L + submit * 2L;
            long fenceAddress = 20_000L + submit * 2L;
            accepted.admit(
                    epoch(submit, 1L), acceptedBricks, 2,
                    desiredStamps, desiredGeometryStamps, desiredKeys, submit,
                    commandBufferAddress, fenceAddress, submit - 1L, 0L
            );
            check(accepted.closesEveryGapInCascade(
                            0, submittedStamps, submittedGeometryStamps, submittedKeys,
                            desiredStamps, desiredGeometryStamps, desiredKeys),
                    "same-command G3 batch did not close current exact cascade gaps at submit "
                            + submit);
            check(accepted.matchesSubmission(
                            commandBufferAddress, fenceAddress, submit),
                    "same-command G3 batch rejected its exact submit identity");
            check(!accepted.matchesSubmission(
                            commandBufferAddress + 1L, fenceAddress, submit)
                            && !accepted.matchesSubmission(
                            commandBufferAddress, fenceAddress + 1L, submit)
                            && !accepted.matchesSubmission(
                            commandBufferAddress, fenceAddress, submit + 1L),
                    "G3 projected completion escaped to a different CB/fence/tick");

            if (submit == 1L) {
                int uncovered = (second + 1) % GiDirectSourceLayout.BRICKS_PER_CASCADE;
                while (uncovered == first || uncovered == second) {
                    uncovered = (uncovered + 1)
                            % GiDirectSourceLayout.BRICKS_PER_CASCADE;
                }
                desiredStamps[uncovered] = 9_999L;
                desiredGeometryStamps[uncovered] = 9_998L;
                desiredKeys[uncovered] = 8_888L;
                check(!accepted.closesEveryGapInCascade(
                                0, submittedStamps, submittedGeometryStamps, submittedKeys,
                                desiredStamps, desiredGeometryStamps, desiredKeys),
                        "G3 projected completion hid an uncovered cascade gap");
                desiredStamps[uncovered] = submittedStamps[uncovered];
                desiredGeometryStamps[uncovered] = submittedGeometryStamps[uncovered];
                desiredKeys[uncovered] = submittedKeys[uncovered];
            }

            accepted.publishTo(submittedStamps, submittedGeometryStamps, submittedKeys);
            accepted.clear();
            check(Arrays.equals(submittedStamps, desiredStamps)
                            && Arrays.equals(submittedGeometryStamps, desiredGeometryStamps)
                            && Arrays.equals(submittedKeys, desiredKeys),
                    "same-command exact identity did not converge after submit " + submit);
        }
    }

    private static AdvancedLight block(final long stableId, final int priority, final double x, final double y, final double z) {
        return new AdvancedLight(stableId, 1L, LightSourceKind.BLOCK,
                x, y, z, 1.0F, 1.0F, 0.5F, 0.25F, 1.0F, priority);
    }

    private static GiDirectSourceEpoch epoch(final long contentEpoch, final long environmentEpoch) {
        return new GiDirectSourceEpoch(1L, 1L, 1L, 1L, 1L, contentEpoch,
                new LightWorldToken(1L, "minecraft:overworld"), 1L, environmentEpoch);
    }

    private static void check(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
