package com.metallum.client.gi.semantic;

import com.metallum.client.gi.field.GiFieldCandidateBudget;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/** Dependency-light executable contract tests for the CPU-only G2 semantic truth. */
public final class GiSemanticCpuTests {
    private static final String DIMENSION = "minecraft:overworld";
    private static final String MATERIAL_A = "test:a";
    private static final String MATERIAL_B = "test:b";
    private static final String MATERIAL_CUTOUT = "test:cutout";
    private static final String MATERIAL_TRANSLUCENT = "test:translucent";

    private GiSemanticCpuTests() {
    }

    public static void main(final String[] arguments) throws InterruptedException {
        coordinatesAreFloorCorrect();
        paletteIsVersionedDeterministicAndBounded();
        reducerIsOrderIndependentAndUsesAggregateMaterialWeight();
        workerWorkspaceReuseDoesNotAliasPublishedSnapshots();
        builderRejectsUnboundedObservationRetention();
        blockScaleNearCellsDoNotMergeFloorAndAir();
        acceptedQuadOverridesSeedMediumAndMaterial();
        unknownQuadMaterialFailsClosed();
        controllerGatesReloadAndRetiresCandidateLeases();
        budgetMissesRecoverAcrossTenMinuteRenderSession();
        materialTagRefreshRetiresStaleKeysAndPreservesAtlasBarrier();
        resourceReloadRootsAdvanceMonotonicallyAcrossReopen();
        resourceCloseOpenSeedsCameraBeforeFirstPrepareFrame();
        activeFieldCacheTracksSoleWorldLifecycle();
        publicationOrderDoesNotChangeFieldTruth();
        cameraScrollPreservesNegativeCoordinateOverlap();
        liveCameraRetainsCenteredGrids();
        unchangedRigRebuildRestoresScrolledPlacement();
        unchangedCornerRebuildRestoresEachCascade();
        retryHashSurvivesChurn();
        nearRecaptureMetadataPreservesOverlapAndRetries();
        tenThousandPublicationsRemainBounded();
        assemblerIsRenderThreadConfined();
        ReflectionPhysicalSourceTests.main(new String[0]);
        GiSemanticPhysicalEqualityOracle.main(new String[0]);
        System.out.println("G2 semantic CPU contract tests passed");
    }

    private static void liveCameraRetainsCenteredGrids() {
        GiSemanticWorldToken world = new GiSemanticWorldToken(1, 1, 1, DIMENSION);
        GiSemanticPalette palette = GiSemanticPalette.build(1, 1, 1, List.of());
        GiSemanticFieldAssembler assembler = new GiSemanticFieldAssembler(world, palette, 0, 0, 0);
        int[] initial = assembler.origins();
        for (int x = -7; x <= 7; x++) {
            require(!assembler.updateCamera(x, 0, 0, true),
                    "small camera motion must leave pending live GI work on the same grid");
        }
        require(assembler.updateCamera(8, 0, 2, true), "C0 must recenter before leaving its middle half");
        int[] moved = assembler.origins();
        require(moved[0] == initial[0] + 8 && moved[2] == initial[2] + 2
                        && moved[3] == initial[3] && moved[6] == initial[6],
                "near recenter must align all C0 axes and preserve the coarser grids");
        require(!assembler.updateCamera(7, 0, 2, true),
                "crossing the previous threshold on the way back must not scroll again");
    }

    private static void activeFieldCacheTracksSoleWorldLifecycle() {
        GiSemanticController controller = new GiSemanticController();
        Object first = new Object();
        Object second = new Object();
        controller.openWorld(first, DIMENSION);
        controller.advanceMaterialAtlasEpoch(List.of());
        require(controller.activeDirectField() != null
                        && controller.activeTransportField() != null,
                "sole active G2 field cache was not published");
        controller.openWorld(second, DIMENSION);
        require(controller.activeDirectField() == null
                        && controller.activeTransportField() == null,
                "multi-world G2 state exposed an ambiguous active field");
        controller.closeWorld(second);
        require(controller.activeDirectField() != null
                        && controller.activeTransportField() != null,
                "sole active G2 field cache was not restored after close");
        controller.closeWorld(first);
        require(controller.activeDirectField() == null
                        && controller.activeTransportField() == null,
                "closed G2 world remained in the active field cache");
    }

    private static void coordinatesAreFloorCorrect() {
        require(GiSemanticCoordinates.blockToSection(-1) == -1, "-1 block did not floor to section -1");
        require(GiSemanticCoordinates.blockToSection(-16) == -1, "-16 block section changed");
        require(GiSemanticCoordinates.blockToSection(-17) == -2, "-17 block did not floor to section -2");
        long key = GiSemanticCoordinates.sectionKey(-2_000_000, -400_000, 2_000_000);
        require(GiSemanticCoordinates.sectionX(key) == -2_000_000
                        && GiSemanticCoordinates.sectionY(key) == -400_000
                        && GiSemanticCoordinates.sectionZ(key) == 2_000_000,
                "signed section key did not round-trip");
    }

    private static void paletteIsVersionedDeterministicAndBounded() {
        List<GiSemanticPalette.Seed> forward = List.of(seed(MATERIAL_B), seed(MATERIAL_A));
        List<GiSemanticPalette.Seed> reverse = List.of(seed(MATERIAL_A), seed(MATERIAL_B));
        GiSemanticPalette first = GiSemanticPalette.build(7L, 11L, 13L, forward);
        GiSemanticPalette second = GiSemanticPalette.build(7L, 11L, 13L, reverse);
        require(first.digest().equals(second.digest()), "palette digest depends on enumeration order");
        require(first.idFor(MATERIAL_A) == 3 && first.idFor(MATERIAL_B) == 4,
                "sorted palette IDs changed");
        require(first.idFor("mod:unseen") == GiSemanticPalette.FALLBACK_ID,
                "unknown palette key did not map to fallback");
        require(first.entry(GiSemanticPalette.UNKNOWN_ID).medium() == GiSemanticMedium.UNKNOWN_CONSERVATIVE
                        && first.entry(GiSemanticPalette.AIR_ID).medium() == GiSemanticMedium.AIR,
                "reserved palette entries changed");

        GiSemanticPalette overflowB = GiSemanticPalette.build(
                7L, 11L, 13L, 4, List.of(seed(MATERIAL_A), seed(MATERIAL_B))
        );
        GiSemanticPalette overflowC = GiSemanticPalette.build(
                7L, 11L, 13L, 4, List.of(seed(MATERIAL_A), seed("test:c"))
        );
        require(overflowB.idFor(MATERIAL_B) == GiSemanticPalette.FALLBACK_ID
                        && overflowB.overflowedKeys() == 1,
                "palette capacity did not deterministically overflow");
        require(!overflowB.digest().equals(overflowC.digest()),
                "palette digest aliases different overflow key sets");
        expectIllegalArgument(() -> GiSemanticPalette.build(
                1L, 1L, 1L, List.of(seed(MATERIAL_A), new GiSemanticPalette.Seed(
                        MATERIAL_A, GiSemanticMaterial.METAL, GiSemanticMedium.OPAQUE,
                        0.9F, 0.8F, 0.7F, 0.0F, 0.0F, 0.0F, 0.0F,
                        GiSemanticProvenance.MATERIAL_DERIVED
                ))
        ), "conflicting duplicate palette key was accepted");
    }

    private static void reducerIsOrderIndependentAndUsesAggregateMaterialWeight() {
        GiSemanticPalette palette = palette(1L, 1L, 1L);
        GiSemanticSectionSeed section = GiSemanticSectionSeed.acceptedEmptyBuilder()
                .set(GiSemanticStateSeed.content(
                        0, MATERIAL_A, 1.0F / GiSemanticPacking.UNORM16_MAX,
                        GiSemanticPacking.FACE_NEG_X, GiSemanticProvenance.MATERIAL_DERIVED
                )).build();
        List<GiSemanticQuadObservation> observations = new ArrayList<>(List.of(
                observation(MATERIAL_A, GiSemanticPacking.FACE_NEG_X, 60, 1.0F, 0.0F, 0.0F),
                observation(MATERIAL_A, GiSemanticPacking.FACE_POS_Y, 60, 1.0F, 0.0F, 0.0F),
                observation(MATERIAL_B, GiSemanticPacking.FACE_POS_Z, 100, 0.0F, 0.0F, 1.0F)
        ));
        GiSemanticSectionSnapshot forward = build(palette, section, observations);
        Collections.reverse(observations);
        GiSemanticSectionSnapshot reverse = build(palette, section, observations);
        require(forward.digest().equals(reverse.digest()), "quad order changed reduced semantic truth");
        int cell = GiSemanticSectionSnapshot.cascadeCellIndex(0, 0, 0, 0);
        require(Short.toUnsignedInt(forward.dominantMaterialIds()[cell]) == palette.idFor(MATERIAL_A),
                "dominant material used a largest single quad instead of aggregate weight");
        byte[] faces = forward.faceWeights();
        require(Byte.toUnsignedInt(faces[cell * 6]) == 153
                        && Byte.toUnsignedInt(faces[cell * 6 + 3]) == 153
                        && Byte.toUnsignedInt(faces[cell * 6 + 5]) == 255,
                "six-direction quad weights changed");
        require(forward.validity()[cell] == (byte) GiSemanticValidity.KNOWN_CONTENT.abiId(),
                "complete cloned state did not produce known content");
    }

    private static void workerWorkspaceReuseDoesNotAliasPublishedSnapshots() {
        GiSemanticPalette palette = palette(1L, 1L, 1L);
        GiSemanticSectionSeed firstSeed = GiSemanticSectionSeed.acceptedEmptyBuilder()
                .set(GiSemanticStateSeed.content(
                        0, MATERIAL_A, 1.0F, GiSemanticPacking.FACE_POS_Y,
                        GiSemanticProvenance.MATERIAL_DERIVED
                )).build();
        GiSemanticSectionSnapshot first = build(palette, firstSeed, List.of(
                observation(MATERIAL_A, GiSemanticPacking.FACE_POS_Y, 100,
                        1.0F, 0.0F, 0.0F)
        ));
        String firstDigest = first.digest();
        int cell = GiSemanticSectionSnapshot.cascadeCellIndex(0, 0, 0, 0);
        int firstRed = Short.toUnsignedInt(first.albedoRgb()[cell * 3]);

        GiSemanticSectionSeed secondSeed = GiSemanticSectionSeed.acceptedEmptyBuilder()
                .set(GiSemanticStateSeed.content(
                        0, MATERIAL_B, 1.0F, GiSemanticPacking.FACE_POS_Y,
                        GiSemanticProvenance.MATERIAL_DERIVED
                )).build();
        GiSemanticSectionSnapshot second = build(palette, secondSeed, List.of(
                observation(MATERIAL_B, GiSemanticPacking.FACE_POS_Y, 100,
                        0.0F, 0.0F, 1.0F)
        ));

        require(first.digest().equals(firstDigest)
                        && Short.toUnsignedInt(first.dominantMaterialIds()[cell])
                        == palette.idFor(MATERIAL_A)
                        && Short.toUnsignedInt(first.albedoRgb()[cell * 3]) == firstRed,
                "reused G2 worker workspace mutated a published snapshot");
        require(Short.toUnsignedInt(second.dominantMaterialIds()[cell])
                        == palette.idFor(MATERIAL_B),
                "reused G2 worker workspace retained the preceding material reduction");
    }

    private static void builderRejectsUnboundedObservationRetention() {
        GiSemanticSectionBuilder builder = new GiSemanticSectionBuilder(
                palette(1L, 1L, 1L), GiSemanticSectionSeed.acceptedEmptyBuilder().build()
        );
        GiSemanticQuadObservation repeated = observation(
                MATERIAL_A, GiSemanticPacking.FACE_POS_Y, 1,
                1.0F, 0.0F, 0.0F
        );
        for (int index = 0; index < GiSemanticSectionBuilder.MAX_OBSERVATIONS; index++) {
            builder.observe(repeated);
        }
        try {
            builder.observe(repeated);
        } catch (IllegalStateException expected) {
            return;
        }
        throw new AssertionError("G2 builder retained observations beyond its fixed bound");
    }

    private static void blockScaleNearCellsDoNotMergeFloorAndAir() {
        GiSemanticPalette palette = palette(1L, 1L, 1L);
        GiSemanticSectionSeed section = GiSemanticSectionSeed.acceptedEmptyBuilder()
                .set(GiSemanticStateSeed.content(
                        0, MATERIAL_A, 1.0F, GiSemanticPacking.FACE_POS_Y,
                        GiSemanticProvenance.MATERIAL_DERIVED
                )).build();
        GiSemanticSectionSnapshot snapshot = build(palette, section, List.of());
        int floor = GiSemanticSectionSnapshot.cascadeCellIndex(0, 0, 0, 0);
        int airAbove = GiSemanticSectionSnapshot.cascadeCellIndex(0, 0, 1, 0);
        int adjacentAir = GiSemanticSectionSnapshot.cascadeCellIndex(0, 1, 0, 0);
        require(snapshot.validity()[floor]
                        == (byte) GiSemanticValidity.KNOWN_CONTENT.abiId()
                        && snapshot.validity()[airAbove]
                        == (byte) GiSemanticValidity.KNOWN_EMPTY.abiId()
                        && snapshot.validity()[adjacentAir]
                        == (byte) GiSemanticValidity.KNOWN_EMPTY.abiId(),
                "G2 C0 merged a one-block surface with adjacent air into a false solid volume");
        require(GiSemanticSectionSnapshot.CASCADE_CELL_EDGES[0] == 16
                        && GiSemanticSectionSnapshot.CELL_COUNT == 4_168
                        && GiSemanticSectionSnapshot.PAYLOAD_BYTES == 112_536L,
                "G2 block-scale section topology/accounting differs");
        require(GiFieldCandidateBudget.DEFAULT_MAX_BYTES >= Math.multiplyExact(
                        (long) GiFieldCandidateBudget.DEFAULT_MAX_CANDIDATES,
                        GiSemanticSectionSnapshot.PAYLOAD_BYTES
                ), "G2 default candidate byte cap cannot admit its declared concurrency");
    }

    private static void unknownQuadMaterialFailsClosed() {
        GiSemanticPalette palette = palette(1L, 1L, 1L);
        GiSemanticSectionSeed section = GiSemanticSectionSeed.acceptedEmptyBuilder()
                .set(GiSemanticStateSeed.content(
                        0, MATERIAL_A, 1.0F, GiSemanticPacking.FACE_POS_Y,
                        GiSemanticProvenance.MATERIAL_DERIVED
                )).build();
        GiSemanticSectionSnapshot snapshot = build(palette, section, List.of(
                observation("mod:missing", GiSemanticPacking.FACE_POS_Y, 100, 1.0F, 1.0F, 1.0F)
        ));
        int cell = GiSemanticSectionSnapshot.cascadeCellIndex(0, 0, 0, 0);
        require(snapshot.validity()[cell] == (byte) GiSemanticValidity.KNOWN_FALLBACK.abiId()
                        && Byte.toUnsignedInt(snapshot.occupancy()[cell]) == 255,
                "unknown observed material did not become conservative fallback");
        require((Byte.toUnsignedInt(snapshot.provenance()[cell])
                        & GiSemanticProvenance.PALETTE_FALLBACK) != 0,
                "palette fallback provenance was lost");
        require(Short.toUnsignedInt(snapshot.albedoRgb()[cell * 3]) == 0
                        && Short.toUnsignedInt(snapshot.emissionRgbIntensity()[cell * 4 + 3]) == 0,
                "fallback cell leaked guessed energy");
    }

    private static void acceptedQuadOverridesSeedMediumAndMaterial() {
        GiSemanticPalette palette = GiSemanticPalette.build(
                1L, 1L, 1L, List.of(
                        seed(MATERIAL_CUTOUT, GiSemanticMedium.CUTOUT),
                        seed(MATERIAL_TRANSLUCENT, GiSemanticMedium.TRANSLUCENT)
                )
        );
        GiSemanticSectionSeed section = GiSemanticSectionSeed.acceptedEmptyBuilder()
                .set(GiSemanticStateSeed.content(
                        0, MATERIAL_CUTOUT, 1.0F, GiSemanticPacking.FACE_POS_Y,
                        GiSemanticProvenance.MATERIAL_DERIVED
                )).build();
        GiSemanticSectionSnapshot snapshot = build(palette, section, List.of(
                observation(
                        MATERIAL_TRANSLUCENT, GiSemanticPacking.FACE_POS_Y,
                        100, 0.2F, 0.3F, 0.4F
                )
        ));
        int cell = GiSemanticSectionSnapshot.cascadeCellIndex(0, 0, 0, 0);
        require(Byte.toUnsignedInt(snapshot.mediumMasks()[cell]) == GiSemanticMedium.TRANSLUCENT.mask(),
                "accepted translucent quad retained cloned CUTOUT medium");
        require(Short.toUnsignedInt(snapshot.dominantMaterialIds()[cell])
                        == palette.idFor(MATERIAL_TRANSLUCENT),
                "accepted quad did not override cloned-state dominant palette ID");
    }

    private static void controllerGatesReloadAndRetiresCandidateLeases() {
        GiSemanticController controller = new GiSemanticController();
        Object world = new Object();
        long section = GiSemanticCoordinates.sectionKey(0, 0, 0);
        GiSemanticWorldToken opened = controller.openWorld(world, DIMENSION);
        require(controller.beginSectionTask(world, DIMENSION, section) == null,
                "tasks were admitted before a complete palette");
        controller.advanceMaterialAtlasEpoch(paletteSeeds());
        GiSemanticSectionTask task = requireNonNull(
                controller.beginSectionTask(world, DIMENSION, section), "palette publication did not admit task"
        );
        require(controller.paletteFor(task).idFor(MATERIAL_A) != GiSemanticPalette.FALLBACK_ID,
                "task did not capture the controller-owned complete palette");
        GiSemanticSectionCandidate candidate = requireNonNull(
                controller.createAuthoritativeEmptyCandidate(task), "candidate reservation failed"
        );
        require(controller.budgetSnapshot().activeCandidates() == 1, "candidate did not retain its lease");
        long materialBeforeReload = task.world().materialEpoch();
        GiSemanticWorldToken reloading = controller.beginResourceReload(world, DIMENSION);
        require(reloading.worldGeneration() > task.world().worldGeneration()
                        && reloading.resourceEpoch() > opened.resourceEpoch()
                        && reloading.materialEpoch() == materialBeforeReload,
                "reload HEAD changed the wrong epochs");
        require(controller.beginSectionTask(world, DIMENSION, section) == null,
                "reload window admitted a task against the old atlas");
        require(!controller.publishAccepted(candidate), "pre-reload candidate was accepted");
        require(controller.budgetSnapshot().activeCandidates() == 0
                        && controller.budgetSnapshot().activeBytes() == 0L,
                "stale publication did not retire its lease");
        long contentAtReload = requireNonNull(controller.fieldSnapshot(world), "missing reload snapshot")
                .contentGeneration();
        controller.advanceMaterialAtlasEpoch(paletteSeeds());
        GiSemanticSectionTask postReload = requireNonNull(
                controller.beginSectionTask(world, DIMENSION, section), "atlas TAIL did not readmit tasks"
        );
        GiSemanticPalette postReloadPalette = requireNonNull(
                controller.paletteFor(postReload), "post-reload task has no palette"
        );
        require(postReload.world().materialEpoch() > materialBeforeReload
                        && postReloadPalette.idFor(MATERIAL_B) != GiSemanticPalette.FALLBACK_ID,
                "atlas TAIL did not rotate and publish the complete palette");
        require(requireNonNull(controller.fieldSnapshot(world), "missing post-atlas snapshot")
                        .contentGeneration() > contentAtReload,
                "field content generation did not advance across palette reset");

        GiSemanticSectionCandidate clipmapStale = requireNonNull(
                controller.createAuthoritativeEmptyCandidate(postReload), "clipmap stale candidate missing"
        );
        require(controller.updateCamera(world, 2, 0, 0), "clipmap generation did not rotate");
        require(!controller.publishAccepted(clipmapStale), "old clipmap candidate was accepted");
        long[] recapture = new long[1];
        require(controller.pollBudgetCaptureRetry(world, 0, recapture) && recapture[0] == section,
                "an overlapping section must get another chance in the new grid");
        GiSemanticSectionTask beforeMaterialAdvance = requireNonNull(
                controller.beginSectionTask(world, DIMENSION, section), "current task missing before atlas advance"
        );
        GiSemanticSectionCandidate materialStale = requireNonNull(
                controller.createAuthoritativeEmptyCandidate(beforeMaterialAdvance),
                "material stale candidate missing"
        );
        controller.advanceMaterialAtlasEpoch(paletteSeeds());
        require(!controller.publishAccepted(materialStale), "old material/palette candidate was accepted");
        require(controller.budgetSnapshot().activeCandidates() == 0,
                "generation-stale candidates retained leases");
    }

    private static void budgetMissesRecoverAcrossTenMinuteRenderSession() {
        GiFieldCandidateBudget budget = new GiFieldCandidateBudget(
                1, GiSemanticSectionSnapshot.PAYLOAD_BYTES
        );
        GiSemanticController controller = new GiSemanticController(budget);
        Object world = new Object();
        controller.openWorld(world, DIMENSION);
        controller.advanceMaterialAtlasEpoch(paletteSeeds());
        long[] retryKey = new long[1];
        int completedRetries = 0;
        boolean forceOneRetryMiss = false;

        // Ten minutes at 60 rendered submits. Every five seconds a second worker temporarily
        // owns the sole candidate lease, forcing G2 to skip but queue its stamped section.
        for (long frame = 0; frame < 10L * 60L * 60L; frame++) {
            if (frame % 300L == 0L) {
                int cameraX = Math.toIntExact(frame / 300L * 16L);
                controller.updateCamera(world, cameraX, 0, 0);
                long section = GiSemanticCoordinates.sectionKey(
                        Math.floorDiv(cameraX, 16), 0, 0
                );
                GiFieldCandidateBudget.Lease competing = requireNonNull(
                        budget.tryAcquire(GiSemanticSectionSnapshot.PAYLOAD_BYTES),
                        "temporary candidate-pressure lease was not acquired"
                );
                GiSemanticSectionTask missed = requireNonNull(
                        controller.beginSectionTask(world, DIMENSION, section),
                        "budget-pressure source task was not admitted"
                );
                require(controller.reserve(missed) == null,
                        "G2 capture ignored a full candidate budget");
                competing.close();
                forceOneRetryMiss = true;
            }

            if (!controller.pollBudgetCaptureRetry(world, frame, retryKey)) continue;
            long key = retryKey[0];
            controller.deferBudgetCaptureRetry(
                    world, key, frame + GiSemanticNearRecaptureQueue.RETRY_FRAMES
            );
            GiSemanticSectionTask retry = requireNonNull(
                    controller.beginSectionTask(world, DIMENSION, key),
                    "deferred section was not restamped for recapture"
            );
            if (forceOneRetryMiss) {
                GiFieldCandidateBudget.Lease competing = requireNonNull(
                        budget.tryAcquire(GiSemanticSectionSnapshot.PAYLOAD_BYTES),
                        "retry-pressure lease was not acquired"
                );
                require(controller.reserve(retry) == null,
                        "retry ignored a second temporary budget miss");
                competing.close();
                forceOneRetryMiss = false;
                continue;
            }

            GiSemanticSectionCandidate recovered;
            try (var reservation = requireNonNull(
                    controller.reserve(retry), "deferred G2 retry did not recover its lease"
            )) {
                recovered = reservation.authoritativeEmpty();
            }
            require(controller.publishAccepted(recovered),
                    "recovered G2 candidate was not accepted");
            completedRetries++;
        }

        GiSemanticController.Telemetry telemetry = controller.telemetry();
        require(completedRetries == 120 && telemetry.budgetCaptureMisses() == 240L,
                "ten-minute pressure/recovery cadence lost budget-miss retries");
        require(telemetry.budgetCaptureRetryCompletions() == 120L
                        && telemetry.budgetCaptureRetryOverflows() == 0L
                        && telemetry.pendingBudgetCaptureRetries() == 0,
                "G2 retry queue did not fully drain within its long-session budget");
        require(budget.snapshot().activeCandidates() == 0,
                "long-session G2 retry leaked its candidate lease");
    }

    private static void materialTagRefreshRetiresStaleKeysAndPreservesAtlasBarrier() {
        String before = "block:minecraft:red_wool|family:dielectric|medium:opaque|emission:0";
        String after = "block:minecraft:red_wool|family:porous|medium:opaque|emission:0";
        GiSemanticController controller = new GiSemanticController();
        Object world = new Object();
        long section = GiSemanticCoordinates.sectionKey(0, 0, 0);
        controller.openWorld(world, DIMENSION);
        require(!controller.refreshMaterialTags(List.of(seed(after)))
                        && controller.beginSectionTask(world, DIMENSION, section) == null,
                "tag refresh admitted work before the first atlas upload");
        controller.advanceMaterialAtlasEpoch(List.of(seed(before)));
        GiSemanticSectionTask old = requireNonNull(
                controller.beginSectionTask(world, DIMENSION, section), "missing pre-tag task");
        GiSemanticSectionCandidate stale = requireNonNull(
                controller.createAuthoritativeEmptyCandidate(old), "missing pre-tag candidate");
        GiSemanticPalette oldPalette = requireNonNull(controller.paletteFor(old), "missing old palette");
        require(oldPalette.idFor(after) == GiSemanticPalette.FALLBACK_ID,
                "fixture no longer represents the absent post-sync material key");
        require(controller.refreshMaterialTags(List.of(seed(after))), "ready atlas tag refresh rejected");
        GiSemanticSectionTask current = requireNonNull(
                controller.beginSectionTask(world, DIMENSION, section), "missing post-tag task");
        GiSemanticPalette currentPalette = requireNonNull(controller.paletteFor(current), "missing current palette");
        require(current.world().materialEpoch() > old.world().materialEpoch()
                        && current.paletteGeneration() > old.paletteGeneration()
                        && current.world().worldGeneration() == old.world().worldGeneration()
                        && current.world().resourceEpoch() == old.world().resourceEpoch(),
                "tag refresh rotated the wrong identity or retained a material generation");
        require(currentPalette.idFor(after) != GiSemanticPalette.FALLBACK_ID
                        && currentPalette.idFor(before) == GiSemanticPalette.FALLBACK_ID
                        && controller.paletteFor(old) == null
                        && !controller.publishAccepted(stale)
                        && controller.budgetSnapshot().activeCandidates() == 0,
                "tag refresh retained stale material authority or a candidate lease");
        require(oldPalette.idFor(before) != GiSemanticPalette.FALLBACK_ID,
                "tag refresh mutated a worker's immutable old palette");
        controller.closeWorld(world);
        Object reopened = new Object();
        controller.openWorld(reopened, DIMENSION);
        GiSemanticSectionTask rejoin = requireNonNull(
                controller.beginSectionTask(reopened, DIMENSION, section), "rejoin lost the refreshed atlas keys");
        require(controller.paletteFor(rejoin).idFor(after) != GiSemanticPalette.FALLBACK_ID,
                "rejoin restored stale pre-sync keys");
        controller.beginResourceReload(reopened, DIMENSION);
        require(!controller.refreshMaterialTags(List.of(seed(after)))
                        && controller.beginSectionTask(reopened, DIMENSION, section) == null,
                "tag refresh bypassed a resource reload's missing-atlas barrier");
        controller.advanceMaterialAtlasEpoch(List.of(seed(after)));
        require(controller.beginSectionTask(reopened, DIMENSION, section) != null,
                "actual replacement atlas failed to readmit tasks after tag refresh");
    }

    private static void resourceCloseOpenSeedsCameraBeforeFirstPrepareFrame() {
        GiSemanticController controller = new GiSemanticController();
        Object world = new Object();
        int cameraX = 512;
        int cameraY = 96;
        int cameraZ = -640;
        long cameraSection = GiSemanticCoordinates.sectionKey(
                GiSemanticCoordinates.blockToSection(cameraX),
                GiSemanticCoordinates.blockToSection(cameraY),
                GiSemanticCoordinates.blockToSection(cameraZ)
        );

        controller.openWorld(world, DIMENSION, cameraX, cameraY, cameraZ);
        controller.advanceMaterialAtlasEpoch(paletteSeeds());
        GiSemanticWorldToken reloadRoot = controller.beginResourceReload(world, DIMENSION);
        require(controller.beginSectionTask(world, DIMENSION, cameraSection) == null,
                "resource reload admitted pre-atlas work");
        controller.advanceMaterialAtlasEpoch(paletteSeeds());
        require(controller.beginSectionTask(world, DIMENSION, cameraSection) != null,
                "resource reload lost the established camera before frame preparation");

        controller.closeWorld(world);
        GiSemanticWorldToken reopened = controller.openWorld(
                world, DIMENSION, cameraX, cameraY, cameraZ
        );
        require(reopened.worldGeneration() > reloadRoot.worldGeneration()
                        && reopened.resourceEpoch() > reloadRoot.resourceEpoch(),
                "reload close/open reused its already-issued G2 root token");
        require(controller.beginSectionTask(world, DIMENSION, cameraSection) != null,
                "resource close/open stamped a camera-local section outside the initial clipmap");
        require(controller.beginSectionTask(
                        world, DIMENSION, GiSemanticCoordinates.sectionKey(0, 0, 0)
                ) == null,
                "resource close/open silently rebuilt the clipmap around the zero origin");
    }

    private static void resourceReloadRootsAdvanceMonotonicallyAcrossReopen() {
        GiSemanticController controller = new GiSemanticController();
        Object world = new Object();
        GiSemanticWorldToken opened = controller.openWorld(world, DIMENSION);
        GiSemanticWorldToken firstReload = controller.beginResourceReload(world, DIMENSION);
        GiSemanticWorldToken secondReload = controller.beginResourceReload(world, DIMENSION);

        require(firstReload.worldGeneration() > opened.worldGeneration()
                        && firstReload.resourceEpoch() > opened.resourceEpoch(),
                "first resource reload reused the opened G2 root");
        require(secondReload.worldGeneration() > firstReload.worldGeneration()
                        && secondReload.resourceEpoch() > firstReload.resourceEpoch(),
                "consecutive resource reloads did not advance the G2 root monotonically");
        require(firstReload.materialEpoch() == opened.materialEpoch()
                        && secondReload.materialEpoch() == opened.materialEpoch(),
                "resource reload unexpectedly advanced the material epoch");

        controller.closeWorld(world);
        GiSemanticWorldToken reopened = controller.openWorld(world, DIMENSION);
        require(reopened.worldGeneration() > secondReload.worldGeneration()
                        && reopened.resourceEpoch() > secondReload.resourceEpoch(),
                "reload close/open reused an already-issued G2 root token");
    }

    private static void publicationOrderDoesNotChangeFieldTruth() {
        GiSemanticController first = readyController();
        GiSemanticController second = readyController();
        Object firstWorld = WORLD_BY_CONTROLLER.remove(first);
        Object secondWorld = WORLD_BY_CONTROLLER.remove(second);
        long sectionA = GiSemanticCoordinates.sectionKey(-1, 0, 0);
        long sectionB = GiSemanticCoordinates.sectionKey(0, 0, 0);
        publishEmpty(first, firstWorld, sectionA);
        publishEmpty(first, firstWorld, sectionB);
        publishEmpty(second, secondWorld, sectionB);
        publishEmpty(second, secondWorld, sectionA);
        GiSemanticFieldSnapshot a = requireNonNull(first.fieldSnapshot(firstWorld), "first field missing");
        GiSemanticFieldSnapshot b = requireNonNull(second.fieldSnapshot(secondWorld), "second field missing");
        require(a.digest().equals(b.digest()), "accepted section order changed complete field truth");
    }

    private static final java.util.IdentityHashMap<GiSemanticController, Object> WORLD_BY_CONTROLLER =
            new java.util.IdentityHashMap<>();

    private static GiSemanticController readyController() {
        GiSemanticController controller = new GiSemanticController();
        Object world = new Object();
        controller.openWorld(world, DIMENSION);
        controller.advanceMaterialAtlasEpoch(paletteSeeds());
        WORLD_BY_CONTROLLER.put(controller, world);
        return controller;
    }

    private static void cameraScrollPreservesNegativeCoordinateOverlap() {
        GiSemanticController controller = new GiSemanticController();
        Object world = new Object();
        controller.openWorld(world, DIMENSION);
        controller.advanceMaterialAtlasEpoch(paletteSeeds());
        controller.updateCamera(world, -5, -5, -5);
        long section = GiSemanticCoordinates.sectionKey(-1, -1, -1);
        publishEmpty(controller, world, section);
        GiSemanticFieldSnapshot before = requireNonNull(controller.fieldSnapshot(world), "field missing before scroll");
        int beforeCell = before.cellIndexForWorld(0, -2, -2, -2);
        require(beforeCell >= 0 && before.validity(beforeCell) == GiSemanticValidity.KNOWN_EMPTY,
                "negative-coordinate section was not deposited");
        long generationBefore = before.contentGeneration();

        require(controller.updateCamera(world, -3, -3, -3), "first camera +2 did not advance snapped origin");
        GiSemanticFieldSnapshot middle = requireNonNull(controller.fieldSnapshot(world), "field missing mid-scroll");
        int middleCell = middle.cellIndexForWorld(0, -2, -2, -2);
        require(middleCell >= 0 && middle.validity(middleCell) == GiSemanticValidity.KNOWN_EMPTY,
                "first camera +2 discarded overlapping negative-coordinate truth");
        require(controller.updateCamera(world, -1, -1, -1), "second camera +2 did not advance snapped origin");
        GiSemanticFieldSnapshot after = requireNonNull(controller.fieldSnapshot(world), "field missing after scroll");
        int retained = after.cellIndexForWorld(0, -2, -2, -2);
        // C0 is 32 one-block cells and its 2-block origin snap scrolls two cells at once.
        // After the second +2 m snap the newly exposed positive-x slab is [12, 14).
        int exposed = after.cellIndexForWorld(0, 12, -2, -2);
        require(retained >= 0 && after.validity(retained) == GiSemanticValidity.KNOWN_EMPTY,
                "camera scroll discarded overlapping negative-coordinate truth");
        require(exposed >= 0 && after.validity(exposed) == GiSemanticValidity.UNKNOWN,
                "newly exposed scroll slab was not invalidated");
        require(after.residentSections() == 1 && after.contentGeneration() > generationBefore,
                "scroll lost intersecting residency or failed to advance content generation");
    }

    private static void unchangedRigRebuildRestoresScrolledPlacement() {
        GiSemanticController controller = new GiSemanticController();
        Object world = new Object();
        controller.openWorld(world, DIMENSION, 104, 76, -110);
        controller.advanceMaterialAtlasEpoch(paletteSeeds());
        long section = GiSemanticCoordinates.sectionKey(5, 4, -7);
        int[][] points = {{80, 75, -112}, {84, 77, -110}, {82, 77, -110},
                {83, 77, -110}, {81, 76, -111}};
        GiSemanticSectionSeed.Builder builder = GiSemanticSectionSeed.acceptedEmptyBuilder();
        for (int index : new int[]{1, 2, 4}) {
            int[] point = points[index];
            builder.set(GiSemanticStateSeed.content(
                    (point[0] - 80) + (point[2] + 112) * 16 + (point[1] - 64) * 256,
                    MATERIAL_A, 1.0F, GiSemanticPacking.FACE_MASK,
                    GiSemanticProvenance.MATERIAL_DERIVED));
        }
        GiSemanticSectionSeed seed = builder.build();
        publishSeed(controller, world, section, seed);
        require(!controller.needsNearRecapture(world, section), "accepted initial near placement requested a rebuild");
        long oldOwner = controller.currentOwnerToken(world, section);
        GiSemanticSectionTask oldTask = controller.beginSectionTask(world, DIMENSION, section);
        GiSemanticSectionCandidate staleCandidate = controller.createCandidate(oldTask, seed, List.of());
        require(controller.updateCamera(world, 82, 76, -110), "rig camera did not scroll");
        GiSemanticFieldSnapshot scrolled = controller.fieldSnapshot(world);
        require(java.util.Arrays.equals(java.util.Arrays.copyOf(scrolled.origins(), 3),
                        new int[]{66, 60, -126}), "rig C0 reproduction origin differs");
        for (int[] point : points) {
            require(scrolled.validity(scrolled.cellIndexForWorld(0, point[0], point[1], point[2]))
                            == GiSemanticValidity.UNKNOWN,
                    "rig point was not newly exposed UNKNOWN before unchanged rebuild");
        }
        require(controller.needsNearRecapture(world, section), "newly exposed rig section was not queued for recapture");
        require(!controller.publishAccepted(staleCandidate), "old-grid candidate published after scroll");
        GiSemanticDirectFieldView direct = controller.directField(world);
        long[] stamps = new long[GiSemanticDirectFieldView.BRICK_COUNT];
        for (int brick = 0; brick < stamps.length; brick++) stamps[brick] = direct.brickContentStamp(brick);
        publishSeed(controller, world, section, seed);
        GiSemanticFieldSnapshot restored = controller.fieldSnapshot(world);
        require(!controller.needsNearRecapture(world, section), "accepted rig redeposit did not settle recapture");
        for (int index = 0; index < points.length; index++) {
            int[] point = points[index];
            GiSemanticValidity expected = index == 0 || index == 3
                    ? GiSemanticValidity.KNOWN_EMPTY : GiSemanticValidity.KNOWN_CONTENT;
            int cell = restored.cellIndexForWorld(0, point[0], point[1], point[2]);
            require(restored.validity(cell) == expected,
                    "unchanged accepted rig rebuild left its visible semantic point UNKNOWN: " + index);
        }
        require(restored.contentGeneration() == scrolled.contentGeneration() + 1L
                        && restored.clipmapGeneration() == scrolled.clipmapGeneration(),
                "redeposit did not publish exactly one content generation in the current grid");
        int changed = 0;
        int[] origins = restored.origins();
        for (int brick = 0; brick < stamps.length; brick++) {
            if (stamps[brick] == direct.brickContentStamp(brick)) continue;
            changed++;
            int cascade = GiSemanticDirectFieldView.cascade(brick);
            int span = GiSemanticDirectFieldView.BRICK_EDGE
                    * com.metallum.client.gi.field.GiFieldLayout.cellSizeBlocks(cascade);
            int minX = origins[cascade * 3] + GiSemanticDirectFieldView.brickX(brick) * span;
            int minY = origins[cascade * 3 + 1] + GiSemanticDirectFieldView.brickY(brick) * span;
            int minZ = origins[cascade * 3 + 2] + GiSemanticDirectFieldView.brickZ(brick) * span;
            require(minX < 96 && minX + span > 80 && minY < 80 && minY + span > 64
                            && minZ < -96 && minZ + span > -112,
                    "same-digest redeposit dirtied a G3 brick outside its section intersection");
        }
        require(changed > 0, "same-digest redeposit failed to invalidate G3 brick content stamps");
        require(restored.validity(restored.cellIndexForWorld(0, 79, 77, -110))
                        == GiSemanticValidity.UNKNOWN, "redeposit invented neighboring section truth");
        long currentOwner = controller.currentOwnerToken(world, section);
        require(currentOwner != oldOwner, "accepted rebuild did not hand off semantic ownership");
        controller.removeSectionIfOwner(world, section, oldOwner);
        require(controller.currentOwnerToken(world, section) == currentOwner,
                "retired pre-scroll owner removed the current semantic placement");
        publishSeed(controller, world, section, seed);
        require(controller.fieldSnapshot(world).contentGeneration() == restored.contentGeneration(),
                "same-grid identical rebuild lost idempotent publication");
        controller.removeSectionIfOwner(world, section, controller.currentOwnerToken(world, section));
        require(controller.fieldSnapshot(world).validity(
                        restored.cellIndexForWorld(0, 82, 77, -110)) == GiSemanticValidity.UNKNOWN,
                "current owner removal failed to invalidate redeposited truth");
    }

    private static void unchangedCornerRebuildRestoresEachCascade() {
        int[] oldCameras = {104, 4, 8};
        int[] nextCameras = {82, 8, 16};
        int[] sections = {5, 4, 8};
        int[] exposedPoints = {82, 70, 140};
        for (int cascade = 0; cascade < 3; cascade++) {
            GiSemanticController controller = new GiSemanticController();
            Object world = new Object();
            int oldCamera = oldCameras[cascade];
            controller.openWorld(world, DIMENSION, oldCamera, oldCamera, oldCamera);
            controller.advanceMaterialAtlasEpoch(paletteSeeds());
            int sectionPosition = sections[cascade];
            long section = GiSemanticCoordinates.sectionKey(sectionPosition, sectionPosition, sectionPosition);
            int local = exposedPoints[cascade] - sectionPosition * 16;
            GiSemanticSectionSeed.Builder builder = GiSemanticSectionSeed.acceptedEmptyBuilder();
            // A floor/wall corner survives reduction independently at 1/4/8-block cell scales.
            for (int z = 0; z < 16; z++) for (int y = 0; y < 16; y++) for (int x = 0; x < 16; x++) {
                if (x == local || y == local) builder.set(GiSemanticStateSeed.content(
                        x + z * 16 + y * 256, MATERIAL_A, 1.0F,
                        GiSemanticPacking.FACE_POS_X | GiSemanticPacking.FACE_POS_Y,
                        GiSemanticProvenance.MATERIAL_DERIVED));
            }
            GiSemanticSectionSeed seed = builder.build();
            publishSeed(controller, world, section, seed);
            int nextCamera = nextCameras[cascade];
            controller.updateCamera(world, nextCamera, nextCamera, nextCamera);
            GiSemanticFieldSnapshot scrolled = controller.fieldSnapshot(world);
            int point = exposedPoints[cascade];
            require(scrolled.validity(scrolled.cellIndexForWorld(cascade, point, point, point))
                            == GiSemanticValidity.UNKNOWN, "corner repro did not expose cascade " + cascade);
            publishSeed(controller, world, section, seed);
            GiSemanticFieldSnapshot restored = controller.fieldSnapshot(world);
            require(restored.validity(restored.cellIndexForWorld(cascade, point, point, point))
                            == GiSemanticValidity.KNOWN_CONTENT, "corner was not restored in cascade " + cascade);
            int size = com.metallum.client.gi.field.GiFieldLayout.cellSizeBlocks(cascade);
            int anchor = Math.floorDiv(point, size) * size;
            for (int z = 0; z < 2; z++) for (int y = 0; y < 2; y++) for (int x = 0; x < 2; x++) {
                int cell = restored.cellIndexForWorld(cascade,
                        anchor - x * size, anchor - y * size, anchor - z * size);
                require(cell >= 0 && restored.validity(cell) != GiSemanticValidity.UNKNOWN,
                        "restored corner omitted an eight-anchor neighbor in cascade " + cascade);
            }
        }
    }

    private static void retryHashSurvivesChurn() {
        var queue = new GiSemanticCaptureRetryQueue();
        // Keep other entries resident throughout deletion, including wraparound collisions.
        for (int i = 0; i < 128; i++) queue.offer(GiSemanticCoordinates.sectionKey(i, 0, 0), 0);
        for (int i = 1; i <= 100_000; i++) {
            long key = GiSemanticCoordinates.sectionKey(i & 15, 4, i / 16);
            require(queue.offer(key, 0) == GiSemanticCaptureRetryQueue.OfferResult.ENQUEUED
                            && queue.cancel(key) && queue.size() == 128,
                    "G2 retry queue exhausted after cancellation");
        }
        long[] result = new long[1];
        for (int i = 0; i < 128; i++) {
            long key = GiSemanticCoordinates.sectionKey(i, 0, 0);
            require(queue.poll(0, result) && result[0] == key && queue.cancel(key),
                    "G2 deletion damaged a live collision chain or changed FIFO order");
        }
        require(!queue.poll(0, result), "cancelled retries remained reachable");
    }

    private static void nearRecaptureMetadataPreservesOverlapAndRetries() {
        GiSemanticController controller = readyController();
        Object world = WORLD_BY_CONTROLLER.remove(controller);
        long central = GiSemanticCoordinates.sectionKey(0, 0, 0);
        publishEmpty(controller, world, central);
        controller.updateCamera(world, 2, 0, 0);
        require(!controller.needsNearRecapture(world, central),
                "fully retained central C0 section was unnecessarily recaptured");
        require(controller.needsNearRecapture(world, GiSemanticCoordinates.sectionKey(1, 0, 0)),
                "camera-local cached mesh without accepted semantic owner was omitted");
        require(!controller.needsNearRecapture(world, GiSemanticCoordinates.sectionKey(6, 0, 0)),
                "near repair requested an outer-only section");

        GiSemanticNearRecaptureQueue queue = new GiSemanticNearRecaptureQueue();
        queue.refresh(66, 60, -126, 1L, 2L);
        require(queue.size() == 27, "unaligned 32-block C0 exceeded or omitted its 27 sections");
        long nearest = queue.sectionKey(0);
        require(nearest == GiSemanticCoordinates.sectionKey(5, 4, -7),
                "near repair did not prioritize the current rig camera section");
        queue.attempted(0, 100L);
        require(!queue.canAttempt(0, 131L) && queue.canAttempt(0, 132L),
                "near retry lost its bounded cooldown");
        queue.refresh(68, 60, -126, 1L, 2L);
        int retainedSlot = -1;
        for (int slot = 0; slot < queue.size(); slot++) if (queue.sectionKey(slot) == nearest) retainedSlot = slot;
        require(retainedSlot >= 0 && !queue.canAttempt(retainedSlot, 101L),
                "compatible camera scroll discarded an in-flight near retry guard");
        queue.refresh(68, 60, -126, 2L, 2L);
        for (int slot = 0; slot < queue.size(); slot++) require(queue.canAttempt(slot, 101L),
                "new world inherited stale near retry guards");
        queue.refresh(-32, -32, -32, 2L, 3L);
        require(queue.size() == 8, "aligned negative C0 section floor mapping changed");
        for (int slot = 0; slot < queue.size(); slot++) {
            long key = queue.sectionKey(slot);
            require(GiSemanticCoordinates.sectionX(key) >= -2 && GiSemanticCoordinates.sectionX(key) <= -1
                            && GiSemanticCoordinates.sectionY(key) >= -2 && GiSemanticCoordinates.sectionY(key) <= -1
                            && GiSemanticCoordinates.sectionZ(key) >= -2 && GiSemanticCoordinates.sectionZ(key) <= -1,
                    "negative near section queue did not use floor division");
        }
        require(GiSemanticNearRecaptureQueue.MAX_REQUESTS_PER_FRAME == 2,
                "near recapture request budget changed");
    }

    private static void publishSeed(final GiSemanticController controller, final Object world,
                                    final long section, final GiSemanticSectionSeed seed) {
        GiSemanticSectionTask task = requireNonNull(controller.beginSectionTask(world, DIMENSION, section),
                "seed section task was not admitted");
        GiSemanticSectionCandidate candidate = requireNonNull(controller.createCandidate(task, seed, List.of()),
                "seed candidate was not created");
        require(controller.publishAccepted(candidate), "seed candidate was rejected");
    }

    private static void tenThousandPublicationsRemainBounded() {
        GiFieldCandidateBudget budget = new GiFieldCandidateBudget(2, GiSemanticSectionSnapshot.PAYLOAD_BYTES * 2L);
        GiSemanticController controller = new GiSemanticController(budget);
        Object world = new Object();
        long section = GiSemanticCoordinates.sectionKey(0, 0, 0);
        controller.openWorld(world, DIMENSION);
        controller.advanceMaterialAtlasEpoch(paletteSeeds());
        long initialGeneration = requireNonNull(controller.fieldSnapshot(world), "initial field missing")
                .contentGeneration();
        for (int publication = 0; publication < 10_000; publication++) {
            publishEmpty(controller, world, section);
        }
        GiSemanticController.Telemetry telemetry = controller.telemetry();
        require(telemetry.accepted() == 10_000L && telemetry.residentSectionTags() == 1,
                "10k real publications were not retired into one resident tag");
        require(telemetry.candidateBudget().activeCandidates() == 0
                        && telemetry.candidateBudget().activeBytes() == 0L
                        && telemetry.candidateBudget().peakCandidates() == 1
                        && telemetry.candidateBudget().peakBytes() == GiSemanticSectionSnapshot.PAYLOAD_BYTES,
                "10k publications leaked candidate leases or exceeded one-candidate steady state");
        require(requireNonNull(controller.fieldSnapshot(world), "final field missing").contentGeneration()
                        == initialGeneration + 1L,
                "idempotent accepted publications changed semantic field content");
    }

    private static void assemblerIsRenderThreadConfined() throws InterruptedException {
        GiSemanticWorldToken world = new GiSemanticWorldToken(1L, 1L, 1L, DIMENSION);
        GiSemanticFieldAssembler assembler = new GiSemanticFieldAssembler(
                world, palette(1L, 1L, 1L), 0, 0, 0
        );
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread wrongThread = new Thread(() -> {
            try {
                assembler.snapshot();
            } catch (Throwable throwable) {
                failure.set(throwable);
            }
        }, "g2-wrong-render-thread");
        wrongThread.start();
        wrongThread.join();
        require(failure.get() instanceof IllegalStateException
                        && failure.get().getMessage().contains("render thread"),
                "field assembler did not fail closed off its owner thread");
    }

    private static void publishEmpty(
            final GiSemanticController controller, final Object world, final long section
    ) {
        GiSemanticSectionTask task = requireNonNull(
                controller.beginSectionTask(world, DIMENSION, section), "section task was not admitted"
        );
        GiSemanticSectionCandidate candidate = requireNonNull(
                controller.createAuthoritativeEmptyCandidate(task), "empty candidate was not created"
        );
        require(controller.publishAccepted(candidate), "empty candidate was rejected");
    }

    private static GiSemanticSectionSnapshot build(
            final GiSemanticPalette palette,
            final GiSemanticSectionSeed section,
            final List<GiSemanticQuadObservation> observations
    ) {
        GiSemanticSectionBuilder builder = new GiSemanticSectionBuilder(palette, section);
        observations.forEach(builder::observe);
        return builder.build();
    }

    private static GiSemanticQuadObservation observation(
            final String key, final int face, final int area,
            final float red, final float green, final float blue
    ) {
        return new GiSemanticQuadObservation(
                0, face, key,
                GiSemanticPacking.unorm16(red), GiSemanticPacking.unorm16(green), GiSemanticPacking.unorm16(blue),
                (short) 0, (short) 0, (short) 0, (short) 0,
                area, GiSemanticProvenance.RESOURCE_DERIVED
        );
    }

    private static GiSemanticPalette palette(
            final long generation, final long resourceEpoch, final long materialEpoch
    ) {
        return GiSemanticPalette.build(generation, resourceEpoch, materialEpoch, paletteSeeds());
    }

    private static List<GiSemanticPalette.Seed> paletteSeeds() {
        return List.of(seed(MATERIAL_B), seed(MATERIAL_A));
    }

    private static GiSemanticPalette.Seed seed(final String key) {
        return seed(key, GiSemanticMedium.OPAQUE);
    }

    private static GiSemanticPalette.Seed seed(final String key, final GiSemanticMedium medium) {
        return new GiSemanticPalette.Seed(
                key, GiSemanticMaterial.STONE, medium,
                0.4F, 0.5F, 0.6F, 0.0F, 0.0F, 0.0F, 0.0F,
                GiSemanticProvenance.MATERIAL_DERIVED | GiSemanticProvenance.RESOURCE_DERIVED
        );
    }

    private static void expectIllegalArgument(final Runnable action, final String message) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError(message);
    }

    private static <T> T requireNonNull(final T value, final String message) {
        if (value == null) throw new AssertionError(message);
        return value;
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) throw new AssertionError(message);
    }
}
