package com.metallum.client.metal.render;

import com.metallum.client.lighting.AdvancedLight;
import com.metallum.client.lighting.LightSourceKind;
import com.metallum.client.lighting.LocalShadowSourceClass;
import com.metallum.client.lighting.ShadowEmitterFootprint;
import com.metallum.client.renderer.AdvancedLightingLayout;
import com.metallum.client.renderer.LightingPreset;
import com.metallum.client.renderer.LocalVoxelShadowAtlasLayout;
import com.metallum.client.renderer.LocalVoxelShadowLayout;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Random;
import java.util.List;
import java.util.Set;

/** Standalone contracts for the future resident local-shadow atlas foundation. */
public final class LocalVoxelShadowAtlasResidencyTests {
    private LocalVoxelShadowAtlasResidencyTests() {
    }

    public static void main(final String[] args) {
        testLayoutAccounting();
        testDynamicSuffixLayout();
        testStaticOnlyPredicate();
        testStaticOnlyResetMatchesLegacyFrame();
        testDynamicMotionAndPromotion();
        testSubThresholdMotionAccumulates();
        testPresetAdmissionCaps();
        testHeldAdmissionAndHysteresis();
        testDuplicateStableIdCoalescesHeldProxy();
        testReusableCandidateCoalescerAgainstLegacy();
        testReusableCandidateCoalescerBoundAndLifetime();
        testReusableTrackedIndexAgainstLinearOracle();
        testReusableTrackedIndexDenseFramesAndLifetime();
        reportStaticAdmissionAllocation();
        testStableResidencyAndLease();
        testReplacementDefersOldPageRetirement();
        testSameEdgeReplacementNeverOverwritesInFlightPage();
        testAbandonedReplacementKeepsOldPageActive();
        testFullAtlasRejectsSameEdgeOverwrite();
        testFrameGeometryMemo();
        testRetainedLightScratch();
        testCapacityRecoveryWaitsForFence();
        testCapacityRecoveryPreparesBeforeRetirement();
        testCapacityRecoveryPreparationExclusions();
        testCapacityRecoveryNearTiePressure();
        testCapacityRecoveryContinuityExclusions();
        testAbsentPageRetiresBehindSubmitFence();
        testFragmentedAtlasRejectsStagingAdmission();
        testApproximateDirectOverflow();
        testExpiredLeaseAndExactRangeReuse();
        System.out.println("Resident local-shadow atlas contracts passed");
    }

    private static void testLayoutAccounting() {
        require(LocalVoxelShadowAtlasLayout.PAGE_EDGES.equals(java.util.List.of(8, 16, 32, 64)),
                "resident atlas page edges changed");
        require(LocalVoxelShadowAtlasLayout.pagePayloadBytes(8) == 12_288L
                        && LocalVoxelShadowAtlasLayout.pagePayloadBytes(16) == 49_152L
                        && LocalVoxelShadowAtlasLayout.pagePayloadBytes(32) == 196_608L
                        && LocalVoxelShadowAtlasLayout.pagePayloadBytes(64) == 786_432L,
                "resident atlas no longer preserves L6 four-layer hit sizing");
        for (int edge : LocalVoxelShadowAtlasLayout.PAGE_EDGES) {
            require(LocalVoxelShadowAtlasLayout.pageAllocationBytes(edge)
                            == LocalVoxelShadowAtlasLayout.pagePayloadBytes(edge),
                    "supported atlas page unexpectedly needs padding");
        }
        LocalVoxelShadowAtlasLayout.Budget balanced = LocalVoxelShadowAtlasLayout.balancedBudget();
        require(balanced.atlasBytes() == 64L * LocalVoxelShadowAtlasLayout.MEBIBYTE
                        && balanced.descriptorRingBytes()
                        == (long) AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS * 16L * 3L
                        && balanced.totalDedicatedBytes()
                        == balanced.atlasBytes() + balanced.descriptorRingBytes(),
                "balanced resident atlas accounting changed");
        require(LocalVoxelShadowAtlasLayout.forPreset(LightingPreset.PERFORMANCE).atlasBytes()
                        == 32L * LocalVoxelShadowAtlasLayout.MEBIBYTE
                        && LocalVoxelShadowAtlasLayout.forPreset(LightingPreset.ULTRA).atlasBytes()
                        == 128L * LocalVoxelShadowAtlasLayout.MEBIBYTE,
                "resident atlas preset budgets changed");
    }

    private static void testDynamicSuffixLayout() {
        long[] expectedDynamicBytes = {147_456L, 1_179_648L, 2_359_296L, 1_179_648L};
        int[] expectedSlots = {1, 2, 4, 2};
        int[] expectedEdges = {16, 32, 32, 32};
        LightingPreset[] presets = LightingPreset.values();
        for (int preset = 0; preset < presets.length; preset++) {
            LocalVoxelShadowLayout.Budget budget = LocalVoxelShadowLayout.forPreset(
                    presets[preset]
            );
            LocalVoxelShadowLayout.DynamicShadowBudget dynamic = budget.dynamicShadows();
            require(dynamic.heroSlots() == expectedSlots[preset]
                            && dynamic.pageEdge() == expectedEdges[preset]
                            && dynamic.atlasBytes() == expectedDynamicBytes[preset]
                            && budget.visibilityCacheBytes()
                            == LocalVoxelShadowAtlasLayout.forPreset(presets[preset]).atlasBytes(),
                    "Dynamic suffix changed static atlas residency or preset quality");
            long cursor = budget.visibilityCacheBytes();
            for (int inFlight = 0; inFlight < LocalVoxelShadowLayout.PARAMS_RING_SLOTS;
                    inFlight++) {
                for (int hero = 0; hero < dynamic.heroSlots(); hero++) {
                    require(dynamic.pageOffset(
                                    budget.visibilityCacheBytes(), hero, inFlight
                            ) == cursor,
                            "Dynamic suffix pages overlap or leave undeclared gaps");
                    cursor += dynamic.pageBytes();
                }
            }
            require(cursor == budget.totalVisibilityAtlasBytes(),
                    "Dynamic suffix exceeds its Metal atlas allocation");
        }
    }

    private static void testDynamicMotionAndPromotion() {
        DynamicShadowAdmission admission = new DynamicShadowAdmission();
        LocalVoxelShadowLayout.DynamicShadowBudget budget =
                LocalVoxelShadowLayout.forPreset(LightingPreset.BALANCED).dynamicShadows();
        AdvancedLight entity = light(11L, 0.0, 0, LocalShadowSourceClass.ENTITY_DYNAMIC);
        DynamicShadowAdmission.Result result = admission.select(
                List.of(candidate(entity, false)), budget, 0.0, 0.0, 0.0
        );
        require(result.tracked(11L).phase() == DynamicShadowAdmission.Phase.MOVING
                        && result.selected(11L) != null
                        && !result.tracked(11L).staticBuildAllowed(),
                "New moving entity did not enter the GPU path immediately");
        for (int frame = 0; frame < DynamicShadowAdmission.STOP_HOLD_FRAMES; frame++) {
            result = admission.select(
                    List.of(candidate(entity, false)), budget, 0.0, 0.0, 0.0
            );
            require(result.tracked(11L).phase() == DynamicShadowAdmission.Phase.MOVING,
                    "Moving entity left its 12-frame stop hold early");
        }
        result = admission.select(
                List.of(candidate(entity, false)), budget, 0.0, 0.0, 0.0
        );
        require(result.tracked(11L).phase() == DynamicShadowAdmission.Phase.PROMOTING
                        && result.tracked(11L).staticBuildAllowed()
                        && result.selected(11L) != null,
                "Stopped entity did not retain its dynamic page during CPU promotion");
        result = admission.select(
                List.of(candidate(entity, true)), budget, 0.0, 0.0, 0.0
        );
        require(result.tracked(11L).phase() == DynamicShadowAdmission.Phase.STATIC
                        && result.selected(11L) == null
                        && result.dynamicToStaticTransitions() == 1,
                "Dynamic page did not switch atomically to exact static READY");

        AdvancedLight subThreshold = light(
                11L, DynamicShadowAdmission.MOVEMENT_THRESHOLD, 0,
                LocalShadowSourceClass.ENTITY_DYNAMIC
        );
        result = admission.select(
                List.of(candidate(subThreshold, true)), budget, 0.0, 0.0, 0.0
        );
        require(result.tracked(11L).phase() == DynamicShadowAdmission.Phase.STATIC,
                "Exactly 1/64-block jitter incorrectly restarted dynamic shadows");
        AdvancedLight moved = light(
                11L, DynamicShadowAdmission.MOVEMENT_THRESHOLD * 2.0 + 0.001, 0,
                LocalShadowSourceClass.ENTITY_DYNAMIC
        );
        result = admission.select(
                List.of(candidate(moved, false)), budget, 0.0, 0.0, 0.0
        );
        require(result.tracked(11L).phase() == DynamicShadowAdmission.Phase.MOVING
                        && result.selected(11L) != null
                        && result.staticToDynamicTransitions() == 1,
                "Movement did not return to a GPU page in the same frame");
    }

    private static void testStaticOnlyPredicate() {
        require(DynamicShadowAdmission.isStaticOnly(List.of())
                        && DynamicShadowAdmission.isStaticOnly(List.of(light(
                        1L, 0.0, 0, LocalShadowSourceClass.STATIC_CACHE
                )))
                        && !DynamicShadowAdmission.isStaticOnly(List.of(light(
                        2L, 0.0, 0, LocalShadowSourceClass.ENTITY_DYNAMIC
                )))
                        && !DynamicShadowAdmission.isStaticOnly(List.of(light(
                        3L, 0.0, 0, LocalShadowSourceClass.CAMERA_HELD
                ))),
                "Static-only L6 guard accepted a dynamic source class");
    }

    private static void testStaticOnlyResetMatchesLegacyFrame() {
        LocalVoxelShadowLayout.DynamicShadowBudget budget =
                LocalVoxelShadowLayout.forPreset(LightingPreset.BALANCED).dynamicShadows();
        DynamicShadowAdmission legacy = new DynamicShadowAdmission();
        DynamicShadowAdmission fast = new DynamicShadowAdmission();
        List<DynamicShadowAdmission.Candidate> initial = List.of(
                candidate(light(501L, 2.0, 100,
                        LocalShadowSourceClass.ENTITY_DYNAMIC), false),
                candidate(light(502L, 2.05, 100,
                        LocalShadowSourceClass.ENTITY_DYNAMIC), false)
        );
        DynamicShadowAdmission.Result legacyInitial = legacy.select(
                initial, budget, 0.0, 0.0, 0.0
        );
        DynamicShadowAdmission.Result fastInitial = fast.select(
                initial, budget, 0.0, 0.0, 0.0
        );
        require(legacyInitial.equals(fastInitial)
                        && legacyInitial.selected(501L).heroSlot() == 0
                        && legacyInitial.selected(502L).heroSlot() == 1,
                "Dynamic setup did not establish matching retained hero slots");

        AdvancedLight staticA = light(
                501L, 2.0, 100, LocalShadowSourceClass.STATIC_CACHE
        );
        DynamicShadowAdmission.Result legacyStatic = legacy.select(
                List.of(
                        candidate(staticA, true),
                        candidate(staticA, true),
                        candidate(light(502L, 2.05, 100,
                                LocalShadowSourceClass.STATIC_CACHE), true)
                ),
                budget, 0.0, 0.0, 0.0
        );
        DynamicShadowAdmission.Result fastStatic = fast.resetForStaticOnlyFrame();
        require(legacyStatic.candidates() == 0
                        && legacyStatic.selected().isEmpty()
                        && fastStatic.candidates() == 0
                        && fastStatic.selected().isEmpty(),
                "Static-only reset changed legacy all-static telemetry");

        List<DynamicShadowAdmission.Candidate> next = List.of(
                candidate(light(503L, 1.99, 100,
                        LocalShadowSourceClass.ENTITY_DYNAMIC), false),
                candidate(light(501L, 2.0, 100,
                        LocalShadowSourceClass.ENTITY_DYNAMIC), false),
                candidate(light(502L, 2.05, 100,
                        LocalShadowSourceClass.ENTITY_DYNAMIC), false)
        );
        DynamicShadowAdmission.Result legacyNext = legacy.select(
                next, budget, 0.0, 0.0, 0.0
        );
        DynamicShadowAdmission.Result fastNext = fast.select(
                next, budget, 0.0, 0.0, 0.0
        );
        require(legacyNext.equals(fastNext)
                        && fastNext.staticToDynamicTransitions() == next.size()
                        && fastNext.selected(503L).heroSlot() == 0
                        && fastNext.selected(501L).heroSlot() == 1
                        && fastNext.selected(502L) == null,
                "Static-only reset retained stale motion or hero-slot state");
    }

    private static void testHeldAdmissionAndHysteresis() {
        DynamicShadowAdmission admission = new DynamicShadowAdmission();
        LocalVoxelShadowLayout.DynamicShadowBudget budget =
                LocalVoxelShadowLayout.forPreset(LightingPreset.BALANCED).dynamicShadows();
        AdvancedLight held = light(91L, 10.0, -100, LocalShadowSourceClass.CAMERA_HELD);
        AdvancedLight near = light(92L, 2.0, 100, LocalShadowSourceClass.ENTITY_DYNAMIC);
        AdvancedLight nearlyEqual = light(93L, 2.05, 100,
                LocalShadowSourceClass.ENTITY_DYNAMIC);
        DynamicShadowAdmission.Result first = admission.select(
                List.of(candidate(held, true), candidate(near, true),
                        candidate(nearlyEqual, true)),
                budget, 0.0, 0.0, 0.0
        );
        require(first.heldAdmitted()
                        && first.selected(91L) != null
                        && first.selected(91L).heroSlot() == 0
                        && first.selected(92L) != null
                        && first.dropped() == 1,
                "Held light did not reserve slot zero ahead of more significant entities");
        AdvancedLight tinyAdvantage = light(93L, 1.99, 100,
                LocalShadowSourceClass.ENTITY_DYNAMIC);
        DynamicShadowAdmission.Result second = admission.select(
                List.of(candidate(held, true), candidate(near, true),
                        candidate(tinyAdvantage, true)),
                budget, 0.0, 0.0, 0.0
        );
        require(second.selected(92L) != null && second.selected(93L) == null,
                "Sub-material candidate difference churned the retained hero slot");
    }

    private static void testDuplicateStableIdCoalescesHeldProxy() {
        LocalVoxelShadowLayout.DynamicShadowBudget budget =
                LocalVoxelShadowLayout.forPreset(LightingPreset.BALANCED).dynamicShadows();
        AdvancedLight held = light(211L, 12.0, -100, LocalShadowSourceClass.CAMERA_HELD);
        AdvancedLight body = light(211L, 1.0, 100, LocalShadowSourceClass.ENTITY_DYNAMIC);
        AdvancedLight remote = light(212L, 3.0, 10, LocalShadowSourceClass.ENTITY_DYNAMIC);

        DynamicShadowAdmission.Result forward = new DynamicShadowAdmission().select(
                List.of(
                        new DynamicShadowAdmission.Candidate(held, false, false),
                        new DynamicShadowAdmission.Candidate(body, true, true),
                        candidate(remote, false)
                ),
                budget, 0.0, 0.0, 0.0
        );
        DynamicShadowAdmission.Result reverse = new DynamicShadowAdmission().select(
                List.of(
                        candidate(remote, false),
                        new DynamicShadowAdmission.Candidate(body, true, true),
                        new DynamicShadowAdmission.Candidate(held, false, false)
                ),
                budget, 0.0, 0.0, 0.0
        );

        require(forward.tracked().size() == 2
                        && forward.candidates() == 2
                        && forward.selected().size() == 2
                        && forward.dropped() == 0
                        && forward.heldAdmitted()
                        && forward.selected(211L) != null
                        && forward.selected(211L).heroSlot() == 0
                        && forward.tracked(211L).candidate().light().shadowSourceClass()
                        == LocalShadowSourceClass.CAMERA_HELD
                        && !forward.tracked(211L).candidate().cacheCovered()
                        && !forward.tracked(211L).candidate().exactStaticReady(),
                "held/body duplicate transferred body cache state to the camera anchor");
        require(new HashSet<>(forward.tracked().stream()
                        .map(value -> value.candidate().light().stableId()).toList())
                        .equals(new HashSet<>(reverse.tracked().stream()
                                .map(value -> value.candidate().light().stableId()).toList()))
                        && forward.selected().stream().map(value -> value.candidate().candidate().light().stableId()
                                + ":" + value.heroSlot()).toList().equals(reverse.selected().stream()
                                .map(value -> value.candidate().candidate().light().stableId()
                                        + ":" + value.heroSlot()).toList())
                        && reverse.selected(211L) != null
                        && reverse.selected(211L).heroSlot() == 0
                        && !reverse.tracked(211L).candidate().cacheCovered()
                        && !reverse.tracked(211L).candidate().exactStaticReady(),
                "duplicate coalescing changed with input insertion order");

        DynamicShadowAdmission.Selected selected = forward.selected(211L);
        Set<Long> claimed = new HashSet<>();
        require(LocalVoxelShadowGpuResources.claimDynamicHeroSlot(body, selected, claimed) == -1
                        && LocalVoxelShadowGpuResources.claimDynamicHeroSlot(
                                held, selected, claimed
                        ) == 0
                        && LocalVoxelShadowGpuResources.claimDynamicHeroSlot(
                                held, selected, claimed
                        ) == -1,
                "duplicate representations published the same dynamic atlas hero slot");
        claimed.clear();
        require(LocalVoxelShadowGpuResources.claimDynamicHeroSlot(held, selected, claimed) == 0
                        && LocalVoxelShadowGpuResources.claimDynamicHeroSlot(
                                body, selected, claimed
                        ) == -1,
                "dynamic atlas hero-slot ownership changed with duplicate insertion order");
    }

    private static void testReusableTrackedIndexAgainstLinearOracle() {
        LocalVoxelShadowLayout.DynamicShadowBudget budget =
                LocalVoxelShadowLayout.forPreset(LightingPreset.BALANCED).dynamicShadows();
        AdvancedLight held = light(211L, 12.0, -100, LocalShadowSourceClass.CAMERA_HELD);
        AdvancedLight body = light(211L, 1.0, 100, LocalShadowSourceClass.ENTITY_DYNAMIC);
        AdvancedLight remote = light(212L, 3.0, 10, LocalShadowSourceClass.ENTITY_DYNAMIC);
        DynamicShadowAdmission admission = new DynamicShadowAdmission();
        DynamicShadowAdmission.Result coalesced = admission.select(
                List.of(
                        new DynamicShadowAdmission.Candidate(held, false, false),
                        new DynamicShadowAdmission.Candidate(body, true, true),
                        candidate(remote, false)
                ),
                budget, 0.0, 0.0, 0.0
        );
        DynamicShadowAdmission.TrackedIndex index = new DynamicShadowAdmission.TrackedIndex();
        index.rebuild(coalesced.tracked());
        for (DynamicShadowAdmission.TrackedCandidate value : coalesced.tracked()) {
            require(index.get(value.candidate().light().stableId())
                            == trackedLinearOracle(coalesced.tracked(),
                                    value.candidate().light().stableId()),
                    "reusable index disagreed with the linear oracle for held/body coalescing");
        }
        require(index.get(211L).candidate().light().shadowSourceClass()
                        == LocalShadowSourceClass.CAMERA_HELD
                        && index.get(211L).phase() == DynamicShadowAdmission.Phase.CAMERA_HELD
                        && !index.get(211L).staticBuildAllowed()
                        && coalesced.selected(211L).heroSlot() == 0
                        && coalesced.selected(212L).heroSlot() == 1
                        && coalesced.selected().size() == 2
                        && coalesced.candidates() == 2
                        && coalesced.dropped() == 0
                        && coalesced.heldAdmitted()
                        && coalesced.staticToDynamicTransitions() == 2
                        && coalesced.dynamicToStaticTransitions() == 0,
                "indexed lookup changed held phase, static-build permission, slot, or accounting");

        DynamicShadowAdmission.TrackedCandidate duplicateFirst = new DynamicShadowAdmission.TrackedCandidate(
                candidate(light(701L, 1.0, 1, LocalShadowSourceClass.ENTITY_DYNAMIC), false),
                DynamicShadowAdmission.Phase.MOVING,
                false
        );
        DynamicShadowAdmission.TrackedCandidate duplicateSecond = new DynamicShadowAdmission.TrackedCandidate(
                candidate(light(701L, 2.0, 2, LocalShadowSourceClass.CAMERA_HELD), false),
                DynamicShadowAdmission.Phase.CAMERA_HELD,
                false
        );
        DynamicShadowAdmission.Result handBuilt = new DynamicShadowAdmission.Result(
                List.of(duplicateFirst, duplicateSecond), List.of(), 0, 0,
                false, 0, 0
        );
        index.rebuild(handBuilt.tracked());
        require(index.get(701L) == trackedLinearOracle(handBuilt.tracked(), 701L)
                        && index.get(701L) == duplicateFirst,
                "index did not preserve linear first-match behavior for duplicate IDs");

        List<DynamicShadowAdmission.TrackedCandidate> extremeIds = List.of(
                tracked(Long.MIN_VALUE), tracked(-1L), tracked(1L), tracked(Long.MAX_VALUE)
        );
        index.rebuild(extremeIds);
        for (DynamicShadowAdmission.TrackedCandidate value : extremeIds) {
            long stableId = value.candidate().light().stableId();
            require(index.get(stableId) == trackedLinearOracle(extremeIds, stableId),
                    "index mishandled an allowed stable-ID extreme");
        }
        require(index.get(0L) == trackedLinearOracle(extremeIds, 0L)
                        && index.get(7_777L) == trackedLinearOracle(extremeIds, 7_777L),
                "index disagreed with the oracle for absent or reserved IDs");

        index.rebuild(coalesced.tracked());
        require(index.get(Long.MIN_VALUE) == null && index.get(211L) != null,
                "frame replacement retained a prior frame's tracked ID");
        index.clear();
        DynamicShadowAdmission.Result staticReset = admission.resetForStaticOnlyFrame();
        require(index.get(211L) == null && index.get(212L) == null
                        && staticReset == DynamicShadowAdmission.emptyResult()
                        && staticReset.tracked().isEmpty(),
                "static-only reset left indexed IDs or tracked values reachable");
        index.rebuild(extremeIds);
        index.clear();
        require(index.get(Long.MIN_VALUE) == null && index.get(Long.MAX_VALUE) == null,
                "close-style clear left indexed IDs or tracked values reachable");
    }

    private static void testReusableTrackedIndexDenseFramesAndLifetime() {
        DynamicShadowAdmission.TrackedIndex index = new DynamicShadowAdmission.TrackedIndex();
        Random random = new Random(0x61D4_2026L);
        List<DynamicShadowAdmission.TrackedCandidate> dense = new ArrayList<>();
        for (int ordinal = 0; ordinal < AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS;
                ordinal++) {
            long stableId;
            do {
                stableId = random.nextLong();
            } while (stableId == 0L);
            // Keep both objects: the oracle must resolve duplicates to the first object.
            if (ordinal > 0 && ordinal % 7 == 0) {
                stableId = dense.get(ordinal - 1).candidate().light().stableId();
            }
            dense.add(tracked(stableId));
        }
        index.rebuild(dense);
        assertTrackedIndexMatchesOracle(index, dense);
        long[] highWaterIds = indexStableIds(index);
        DynamicShadowAdmission.TrackedCandidate[] highWaterValues = indexValues(index);
        require(highWaterIds.length == 8_192 && highWaterValues.length == 8_192,
                "bounded maximum tracked population changed the declared index memory census");

        List<DynamicShadowAdmission.TrackedCandidate> replacements = new ArrayList<>();
        for (int ordinal = 0; ordinal < 512; ordinal++) {
            long stableId = dense.get(ordinal).candidate().light().stableId();
            replacements.add(new DynamicShadowAdmission.TrackedCandidate(
                    candidate(light(stableId, ordinal, ordinal,
                            LocalShadowSourceClass.ENTITY_DYNAMIC), true),
                    DynamicShadowAdmission.Phase.PROMOTING,
                    true
            ));
        }
        Set<DynamicShadowAdmission.TrackedCandidate> replacementObjects =
                java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        replacementObjects.addAll(replacements);
        for (int frame = 0; frame < 8; frame++) {
            index.rebuild(replacements);
            assertTrackedIndexMatchesOracle(index, replacements);
            require(indexStableIds(index) == highWaterIds && indexValues(index) == highWaterValues,
                    "same or smaller frames allocated new index backing arrays");
            for (DynamicShadowAdmission.TrackedCandidate value : highWaterValues) {
                require(value == null || replacementObjects.contains(value),
                        "rebuild retained a prior frame's tracked object");
            }
        }
        long removedId = dense.get(dense.size() - 1).candidate().light().stableId();
        require(index.get(removedId) == trackedLinearOracle(replacements, removedId),
                "smaller replacement frame retained an absent ID");
        index.rebuild(List.of());
        require(index.get(dense.get(0).candidate().light().stableId()) == null,
                "empty rebuild left an indexed candidate reachable");
        assertIndexCleared(highWaterIds, highWaterValues);
        index.rebuild(dense);
        index.clear();
        assertIndexCleared(highWaterIds, highWaterValues);
        require(indexStableIds(index) == highWaterIds && indexValues(index) == highWaterValues,
                "clear discarded the high-water backing arrays");
    }

    private static void assertTrackedIndexMatchesOracle(
            final DynamicShadowAdmission.TrackedIndex index,
            final List<DynamicShadowAdmission.TrackedCandidate> tracked
    ) {
        for (DynamicShadowAdmission.TrackedCandidate value : tracked) {
            long stableId = value.candidate().light().stableId();
            require(index.get(stableId) == trackedLinearOracle(tracked, stableId),
                    "dense/replacement index changed linear first-match object identity");
        }
        require(index.get(0L) == trackedLinearOracle(tracked, 0L)
                        && index.get(Long.MIN_VALUE) == trackedLinearOracle(tracked, Long.MIN_VALUE)
                        && index.get(Long.MAX_VALUE) == trackedLinearOracle(tracked, Long.MAX_VALUE),
                "dense/replacement index changed absent or reserved ID lookup");
    }

    private static void assertIndexCleared(
            final long[] stableIds,
            final DynamicShadowAdmission.TrackedCandidate[] values
    ) {
        for (int slot = 0; slot < stableIds.length; slot++) {
            require(stableIds[slot] == 0L && values[slot] == null,
                    "clear retained a stable ID or strong candidate reference");
        }
    }

    private static long[] indexStableIds(final DynamicShadowAdmission.TrackedIndex index) {
        return (long[]) indexField(index, "stableIds");
    }

    private static DynamicShadowAdmission.TrackedCandidate[] indexValues(
            final DynamicShadowAdmission.TrackedIndex index
    ) {
        return (DynamicShadowAdmission.TrackedCandidate[]) indexField(index, "values");
    }

    private static Object indexField(
            final DynamicShadowAdmission.TrackedIndex index,
            final String name
    ) {
        try {
            java.lang.reflect.Field field = DynamicShadowAdmission.TrackedIndex.class
                    .getDeclaredField(name);
            field.setAccessible(true);
            return field.get(index);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError("Cannot inspect index backing lifetime", failure);
        }
    }

    /** Independent pre-change map oracle: preserves insertion order and exact duplicate rules. */
    private static List<DynamicShadowAdmission.Candidate> legacyCandidateCoalescing(
            final List<DynamicShadowAdmission.Candidate> input,
            final double x, final double y, final double z
    ) {
        var relevance = com.metallum.client.lighting.FrameLightOrder.directComparator(x, y, z);
        var byId = new java.util.LinkedHashMap<Long, DynamicShadowAdmission.Candidate>();
        for (var next : input) {
            java.util.Objects.requireNonNull(next, "input contains null");
            long id = next.light().stableId();
            var prior = byId.get(id);
            if (prior == null) {
                byId.put(id, next);
            } else {
                var preferred = relevance.compare(prior.light(), next.light()) <= 0 ? prior : next;
                byId.put(id, !prior.light().equals(next.light()) ? preferred
                        : new DynamicShadowAdmission.Candidate(preferred.light(),
                                prior.cacheCovered() || next.cacheCovered(),
                                prior.exactStaticReady() || next.exactStaticReady()));
            }
        }
        return new ArrayList<>(byId.values());
    }

    private static void requireCoalescingParity(
            final DynamicShadowAdmission.CandidateCoalescer owner,
            final List<DynamicShadowAdmission.Candidate> input,
            final double x, final double y, final double z
    ) {
        var expected = legacyCandidateCoalescing(input, x, y, z);
        var actual = owner.coalesce(input, x, y, z);
        require(actual.equals(expected), "primitive coalescing changed ordering/readiness/photometry");
        for (int index = 0; index < expected.size(); index++) {
            require(actual.get(index).light() == expected.get(index).light(),
                    "primitive coalescing changed the exact winning source object/payload");
            require(java.util.Arrays.equals(coalescingSourceBytes(actual.get(index)),
                            coalescingSourceBytes(expected.get(index))),
                    "coalescing source identity/photometry bytes differ");
        }
        requireCoalescerCleared(owner);
    }

    private static byte[] coalescingSourceBytes(final DynamicShadowAdmission.Candidate candidate) {
        var light = candidate.light();
        var bytes = java.nio.ByteBuffer.allocate(80).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        bytes.putLong(light.stableId()).putLong(light.generation());
        bytes.putDouble(light.x()).putDouble(light.y()).putDouble(light.z());
        bytes.putFloat(light.radius()).putFloat(light.red()).putFloat(light.green())
                .putFloat(light.blue()).putFloat(light.intensity());
        bytes.putInt(light.priority()).putInt(light.kind().ordinal())
                .putInt(light.shadowSourceClass().ordinal());
        bytes.put((byte) (candidate.cacheCovered() ? 1 : 0))
                .put((byte) (candidate.exactStaticReady() ? 1 : 0))
                .put((byte) (light.denseCellEligible() ? 1 : 0));
        return bytes.array();
    }

    private static Object coalescerField(
            final DynamicShadowAdmission.CandidateCoalescer owner, final String name
    ) {
        try {
            var field = DynamicShadowAdmission.CandidateCoalescer.class.getDeclaredField(name);
            field.setAccessible(true);
            return field.get(owner);
        } catch (ReflectiveOperationException failure) { throw new AssertionError(failure); }
    }

    private static void requireCoalescerCleared(final DynamicShadowAdmission.CandidateCoalescer owner) {
        for (Object value : (Object[]) coalescerField(owner, "values"))
            require(value == null, "candidate owner retained a previous frame source reference");
        for (long id : (long[]) coalescerField(owner, "stableIds"))
            require(id == 0L, "candidate owner retained a previous frame identity");
    }

    private static void testReusableCandidateCoalescerAgainstLegacy() {
        var owner = new DynamicShadowAdmission.CandidateCoalescer();
        AdvancedLight held = light(211L, 0.25, 3, LocalShadowSourceClass.CAMERA_HELD);
        AdvancedLight body = light(211L, 0.0, 99, LocalShadowSourceClass.ENTITY_DYNAMIC);
        var sameLightA = new DynamicShadowAdmission.Candidate(held, false, false);
        var sameLightB = new DynamicShadowAdmission.Candidate(held, true, true);
        for (var input : List.of(List.of(sameLightA, candidate(body, true), sameLightB),
                List.of(candidate(body, true), sameLightB, sameLightA))) {
            requireCoalescingParity(owner, input, 0.0, 0.0, 0.0);
            requireCoalescingParity(owner, input, 128.0, -16.0, 64.0);
        }
        requireCoalescingParity(owner, List.of(candidate(light(Long.MIN_VALUE, 1.0, 0,
                        LocalShadowSourceClass.ENTITY_DYNAMIC), false),
                candidate(light(Long.MAX_VALUE, 2.0, 0, LocalShadowSourceClass.STATIC_CACHE), true),
                sameLightA, sameLightB), 0.0, 0.0, 0.0);
        List<DynamicShadowAdmission.Candidate> collisions = new ArrayList<>();
        for (long id = 1L; collisions.size() < 24; id++) {
            long mixed = id; mixed ^= mixed >>> 33; mixed *= 0xff51afd7ed558ccdL;
            mixed ^= mixed >>> 33; mixed *= 0xc4ceb9fe1a85ec53L; mixed ^= mixed >>> 33;
            if (((int) mixed & 63) == 0) collisions.add(candidate(light(id, id % 8, 0,
                    LocalShadowSourceClass.ENTITY_DYNAMIC), false));
        }
        requireCoalescingParity(new DynamicShadowAdmission.CandidateCoalescer(), collisions, 0.0, 0.0, 0.0);
        var random = new Random(0xC0A1E5CE);
        for (int frame = 0; frame < 32; frame++) {
            List<DynamicShadowAdmission.Candidate> input = new ArrayList<>();
            for (int index = 0; index < 128; index++) {
                long id = 1L + random.nextInt(48);
                var kind = LocalShadowSourceClass.values()[random.nextInt(3)];
                var light = light(id, random.nextInt(64) / 8.0, random.nextInt(16), kind);
                input.add(new DynamicShadowAdmission.Candidate(light, random.nextBoolean(), random.nextBoolean()));
            }
            requireCoalescingParity(owner, input, frame - 16.0, 5.0, -3.0);
        }
        boolean zeroRejected = false;
        try { light(0L, 0.0, 0, LocalShadowSourceClass.ENTITY_DYNAMIC); }
        catch (IllegalArgumentException expected) { zeroRejected = true; }
        require(zeroRejected, "coalescer lost the original reserved-zero source contract");
    }

    private static void testReusableCandidateCoalescerBoundAndLifetime() {
        var owner = new DynamicShadowAdmission.CandidateCoalescer();
        List<DynamicShadowAdmission.Candidate> dense = new ArrayList<>();
        int maximum = com.metallum.client.lighting.AdvancedLightRegistry.MAX_FRAME_LIGHTS;
        for (int index = 0; index < maximum; index++)
            dense.add(candidate(light(index + 1L, index / 8.0, index % 16,
                    LocalShadowSourceClass.ENTITY_DYNAMIC), false));
        requireCoalescingParity(owner, dense, 0.0, 0.0, 0.0);
        Object keys = coalescerField(owner, "stableIds"), values = coalescerField(owner, "values");
        Object order = coalescerField(owner, "insertionSlots");
        require(((long[]) keys).length == maximum * 2 && ((int[]) order).length == maximum,
                "candidate coalescer exceeded the actual input high-water bound");
        var retainedFrame = owner.coalesce(dense, 0.0, 0.0, 0.0);
        var retainedCopy = List.copyOf(retainedFrame);
        for (var next : List.of(dense.subList(0, 1), dense.subList(0, maximum / 2),
                List.<DynamicShadowAdmission.Candidate>of())) {
            requireCoalescingParity(owner, next, 0.0, 0.0, 0.0);
            require(coalescerField(owner, "stableIds") == keys
                            && coalescerField(owner, "values") == values
                            && coalescerField(owner, "insertionSlots") == order,
                    "candidate coalescer reallocated its backing below high-water capacity");
            require(retainedFrame.equals(retainedCopy), "new coalescing aliased a retained frame result");
        }
        List<DynamicShadowAdmission.Candidate> oversized = new ArrayList<>(dense);
        oversized.add(dense.get(0));
        requireCoalescingParity(owner, oversized, 0.0, 0.0, 0.0);
        require(coalescerField(owner, "stableIds") == keys,
                "out-of-caller-bound compatibility fallback enlarged production owner storage");
        boolean rejected = false;
        try { owner.coalesce(java.util.Arrays.asList(dense.get(0), null), 0.0, 0.0, 0.0); }
        catch (NullPointerException expected) { rejected = true; }
        require(rejected, "candidate coalescer accepted a null frame candidate");
        requireCoalescerCleared(owner);
        requireCoalescingParity(owner, dense.subList(1, 4), 0.0, 0.0, 0.0);
        owner.clear(); requireCoalescerCleared(owner);
    }

    private static DynamicShadowAdmission.TrackedCandidate tracked(final long stableId) {
        return new DynamicShadowAdmission.TrackedCandidate(
                candidate(light(stableId, 0.0, 0, LocalShadowSourceClass.ENTITY_DYNAMIC), false),
                DynamicShadowAdmission.Phase.MOVING,
                false
        );
    }

    /** Independent retained implementation of the pre-index lookup contract. */
    private static DynamicShadowAdmission.TrackedCandidate trackedLinearOracle(
            final List<DynamicShadowAdmission.TrackedCandidate> tracked,
            final long stableId
    ) {
        for (DynamicShadowAdmission.TrackedCandidate value : tracked) {
            if (value.candidate().light().stableId() == stableId) {
                return value;
            }
        }
        return null;
    }

    private static void testSubThresholdMotionAccumulates() {
        DynamicShadowAdmission admission = new DynamicShadowAdmission();
        LocalVoxelShadowLayout.DynamicShadowBudget budget =
                LocalVoxelShadowLayout.forPreset(LightingPreset.BALANCED).dynamicShadows();
        DynamicShadowAdmission.Result result = admission.select(
                List.of(candidate(light(301L, 0.0, 1,
                        LocalShadowSourceClass.ENTITY_DYNAMIC), false)),
                budget, 0.0, 0.0, 0.0
        );
        for (int frame = 1; frame <= 8; frame++) {
            result = admission.select(
                    List.of(candidate(light(
                            301L,
                            frame * (DynamicShadowAdmission.MOVEMENT_THRESHOLD / 4.0),
                            1,
                            LocalShadowSourceClass.ENTITY_DYNAMIC
                    ), false)),
                    budget, 0.0, 0.0, 0.0
            );
        }
        require(result.tracked(301L).phase() == DynamicShadowAdmission.Phase.MOVING
                        && !result.tracked(301L).staticBuildAllowed(),
                "Sub-threshold per-frame drift did not accumulate into dynamic motion");
    }

    private static void testPresetAdmissionCaps() {
        for (LightingPreset preset : LightingPreset.values()) {
            DynamicShadowAdmission admission = new DynamicShadowAdmission();
            LocalVoxelShadowLayout.DynamicShadowBudget budget =
                    LocalVoxelShadowLayout.forPreset(preset).dynamicShadows();
            List<DynamicShadowAdmission.Candidate> candidates = new java.util.ArrayList<>();
            candidates.add(candidate(light(401L, 0.0, -100,
                    LocalShadowSourceClass.CAMERA_HELD), false));
            for (int index = 0; index < 8; index++) {
                candidates.add(candidate(light(
                        410L + index,
                        1.0 + index,
                        100 - index,
                        LocalShadowSourceClass.ENTITY_DYNAMIC
                ), false));
            }
            DynamicShadowAdmission.Result result = admission.select(
                    candidates, budget, 0.0, 0.0, 0.0
            );
            require(result.selected().size() == budget.heroSlots()
                            && result.selected(401L) != null
                            && result.selected(401L).heroSlot() == 0
                            && result.dropped() == candidates.size() - budget.heroSlots(),
                    "Dynamic admission no longer obeys the 1/2/4 preset budget");
        }
    }

    private static void reportStaticAdmissionAllocation() {
        if (!"1".equals(System.getenv("METALLUM_L6_STATIC_ADMISSION_PROBE"))) {
            return;
        }
        java.lang.management.ThreadMXBean platformBean =
                java.lang.management.ManagementFactory.getThreadMXBean();
        if (!(platformBean instanceof com.sun.management.ThreadMXBean allocationBean)
                || !allocationBean.isThreadAllocatedMemorySupported()) {
            throw new AssertionError("Thread allocation telemetry is unavailable");
        }
        allocationBean.setThreadAllocatedMemoryEnabled(true);
        int lightCount = 2_048;
        List<AdvancedLight> lights =
                new java.util.ArrayList<>(lightCount);
        for (int index = 0; index < lightCount; index++) {
            lights.add(light(
                    10_000L + index,
                    index % 64,
                    index,
                    LocalShadowSourceClass.STATIC_CACHE
            ));
        }
        DynamicShadowAdmission admission = new DynamicShadowAdmission();
        for (int warmup = 0; warmup < 20; warmup++) {
            require(DynamicShadowAdmission.isStaticOnly(lights),
                    "Static admission allocation probe contains a dynamic source");
            admission.resetForStaticOnlyFrame();
        }
        long threadId = Thread.currentThread().threadId();
        long allocationBefore = allocationBean.getThreadAllocatedBytes(threadId);
        long timeBefore = System.nanoTime();
        int checksum = 0;
        int iterations = 100;
        for (int iteration = 0; iteration < iterations; iteration++) {
            boolean staticOnly = DynamicShadowAdmission.isStaticOnly(lights);
            DynamicShadowAdmission.Result result = admission.resetForStaticOnlyFrame();
            checksum += result.tracked().size() + result.selected().size()
                    + result.candidates() + result.dropped() + (staticOnly ? 0 : 1);
        }
        long elapsedNanos = System.nanoTime() - timeBefore;
        long allocatedBytes = allocationBean.getThreadAllocatedBytes(threadId)
                - allocationBefore;
        System.out.printf(
                "L6_STATIC_ADMISSION_PROBE path=fast iterations=%d lights=%d "
                        + "allocated_bytes=%d bytes_per_frame=%.1f elapsed_ms=%.3f "
                        + "ms_per_frame=%.3f checksum=%d%n",
                iterations,
                lights.size(),
                allocatedBytes,
                allocatedBytes / (double) iterations,
                elapsedNanos / 1_000_000.0,
                elapsedNanos / 1_000_000.0 / iterations,
                checksum
        );
    }

    private static DynamicShadowAdmission.Candidate candidate(
            final AdvancedLight light,
            final boolean staticReady
    ) {
        return new DynamicShadowAdmission.Candidate(light, true, staticReady);
    }

    private static AdvancedLight light(
            final long stableId,
            final double x,
            final int priority,
            final LocalShadowSourceClass sourceClass
    ) {
        return new AdvancedLight(
                stableId,
                1L,
                LightSourceKind.ENTITY,
                x,
                0.0,
                0.0,
                8.0f,
                1.0f,
                0.8f,
                0.6f,
                1.0f,
                priority,
                false,
                ShadowEmitterFootprint.empty(),
                sourceClass
        );
    }

    private static void testStableResidencyAndLease() {
        long page8 = LocalVoxelShadowAtlasLayout.pageAllocationBytes(8);
        LocalVoxelShadowAtlasResidency residency = new LocalVoxelShadowAtlasResidency(page8 * 2L);
        LocalVoxelShadowAtlasResidency.Decision first = residency.acquire(7L, 8, 10L, 4L, 10L);
        LocalVoxelShadowAtlasResidency.Decision touched = residency.acquire(7L, 8, 12L, 8L, 12L);
        require(first.path() == LocalVoxelShadowAtlasResidency.VisibilityPath.CACHED
                        && touched.path() == LocalVoxelShadowAtlasResidency.VisibilityPath.CACHED
                        && first.page().allocationId() == touched.page().allocationId()
                        && first.page().offsetBytes() == touched.page().offsetBytes()
                        && residency.leased(7L, 20L)
                        && !residency.leased(7L, 21L),
                "stable-id residency did not preserve or extend its lease");
    }

    private static void testReplacementDefersOldPageRetirement() {
        long page8 = LocalVoxelShadowAtlasLayout.pageAllocationBytes(8);
        long page64 = LocalVoxelShadowAtlasLayout.pageAllocationBytes(64);
        LocalVoxelShadowAtlasResidency residency = new LocalVoxelShadowAtlasResidency(
                page8 * 2L + page64
        );
        LocalVoxelShadowAtlasResidency.Page old = residency.acquire(1L, 8, 1L, 8L, 1L).page();
        residency.acquire(2L, 8, 1L, 8L, 1L);
        LocalVoxelShadowAtlasResidency.ReplacementReservation replacement =
                residency.reserveReplacement(
                1L, 64, 2L, 8L, 9L
        );
        require(replacement != null
                        && replacement.page().allocationId() != old.allocationId()
                        && residency.activePage(1L).allocationId() == old.allocationId()
                        && residency.retiredPageCount() == 0
                        && residency.usedBytes() == page8 * 2L + page64,
                "replacement did not allocate before retiring the active page");
        LocalVoxelShadowAtlasResidency.Page committed =
                residency.commitReplacement(replacement);
        require(residency.activePage(1L).allocationId() == committed.allocationId()
                        && residency.retiredPageCount() == 1,
                "size-changing replacement did not commit atomically");
        require(residency.releaseCompleted(8L) == 0 && residency.usedBytes() == page8 * 2L + page64,
                "resident page became reusable before its submit fence");
        require(residency.releaseCompleted(9L) == 1 && residency.usedBytes() == page8 + page64,
                "retired resident page was not released exactly at its submit fence");
    }

    private static void testApproximateDirectOverflow() {
        long page8 = LocalVoxelShadowAtlasLayout.pageAllocationBytes(8);
        LocalVoxelShadowAtlasResidency residency = new LocalVoxelShadowAtlasResidency(page8, 1);
        require(residency.acquire(11L, 8, 1L, 1L, 1L).path()
                        == LocalVoxelShadowAtlasResidency.VisibilityPath.CACHED,
                "single-page resident atlas could not allocate its first page");
        LocalVoxelShadowAtlasResidency.Decision overflow = residency.acquire(12L, 8, 1L, 1L, 1L);
        require(overflow.path()
                        == LocalVoxelShadowAtlasResidency.VisibilityPath.APPROXIMATE_DIRECT
                        && overflow.page() == null,
                "full resident atlas did not choose approximate direct visibility");
        require(LocalVoxelShadowAtlasLayout.DESCRIPTOR_STATE_APPROXIMATE_DIRECT == 0
                        && LocalVoxelShadowAtlasLayout.DESCRIPTOR_STATE_READY == 1
                        && LocalVoxelShadowAtlasLayout.DESCRIPTOR_STATE_FAIL_CLOSED == 4,
                "atlas descriptor states no longer express explicit shadow fallback");
    }

    private static void testSameEdgeReplacementNeverOverwritesInFlightPage() {
        long page8 = LocalVoxelShadowAtlasLayout.pageAllocationBytes(8);
        LocalVoxelShadowAtlasResidency residency = new LocalVoxelShadowAtlasResidency(page8 * 2L);
        LocalVoxelShadowAtlasResidency.Page old = residency.acquire(
                21L, 8, 3L, 8L, 3L
        ).page();
        LocalVoxelShadowAtlasResidency.ReplacementReservation replacement =
                residency.reserveReplacement(
                21L, 8, 4L, 8L, 7L
        );
        require(replacement != null
                        && replacement.page().allocationId() != old.allocationId()
                        && replacement.page().offsetBytes() != old.offsetBytes()
                        && residency.activePage(21L).allocationId() == old.allocationId()
                        && residency.retiredPageCount() == 0
                        && residency.usedBytes() == page8 * 2L,
                "uncommitted same-edge rebuild replaced the active atlas page");
        LocalVoxelShadowAtlasResidency.Page committed =
                residency.commitReplacement(replacement);
        require(residency.activePage(21L).allocationId() == committed.allocationId()
                        && residency.retiredPageCount() == 1,
                "encoded same-edge replacement did not commit atomically");
        require(residency.releaseCompleted(6L) == 0
                        && residency.releaseCompleted(7L) == 1
                        && residency.usedBytes() == page8,
                "same-edge retired page ignored its reuse fence");
    }

    private static void testAbandonedReplacementKeepsOldPageActive() {
        long page8 = LocalVoxelShadowAtlasLayout.pageAllocationBytes(8);
        LocalVoxelShadowAtlasResidency residency = new LocalVoxelShadowAtlasResidency(page8 * 2L);
        LocalVoxelShadowAtlasResidency.Page old = residency.acquire(
                23L, 8, 3L, 8L, 3L
        ).page();
        LocalVoxelShadowAtlasResidency.ReplacementReservation replacement =
                residency.reserveReplacement(23L, 8, 4L, 8L, 7L);
        require(replacement != null, "same-edge replacement could not reserve failure test page");
        residency.abandonReplacement(replacement);
        require(residency.activePage(23L).allocationId() == old.allocationId()
                        && residency.retiredPageCount() == 1
                        && residency.usedBytes() == page8 * 2L
                        && residency.releaseCompleted(6L) == 0
                        && residency.releaseCompleted(7L) == 1
                        && residency.usedBytes() == page8,
                "failed replacement discarded the old page or reused its range early");
    }

    private static void testFullAtlasRejectsSameEdgeOverwrite() {
        long page8 = LocalVoxelShadowAtlasLayout.pageAllocationBytes(8);
        LocalVoxelShadowAtlasResidency residency = new LocalVoxelShadowAtlasResidency(page8);
        LocalVoxelShadowAtlasResidency.Page old = residency.acquire(
                22L, 8, 1L, 8L, 1L
        ).page();
        LocalVoxelShadowAtlasResidency.ReplacementReservation blocked =
                residency.reserveReplacement(
                22L, 8, 2L, 8L, 5L
        );
        require(blocked == null
                        && residency.activePage(22L).allocationId() == old.allocationId()
                        && residency.activePage(22L).offsetBytes() == old.offsetBytes()
                        && residency.retiredPageCount() == 0,
                "full atlas exposed an unsafe same-edge replacement destination");
    }

    private static void testCapacityRecoveryWaitsForFence() {
        long page64 = LocalVoxelShadowAtlasLayout.pageAllocationBytes(64);
        LocalVoxelShadowAtlasResidency residency = new LocalVoxelShadowAtlasResidency(
                page64 * 2L
        );
        LocalVoxelShadowAtlasResidency.Page oldTarget = residency.acquire(
                51L, 64, 1L, 8L, 1L
        ).page();
        residency.acquire(52L, 64, 1L, 8L, 1L);
        require(!residency.canAcquireReplacement(51L, 64)
                        && residency.retire(52L, 5L)
                        && residency.retiredPageCount() == 1
                        && residency.releaseCompleted(4L) == 0
                        && !residency.canAcquireReplacement(51L, 64),
                "capacity recovery reused a visible page before its submit fence");
        require(residency.releaseCompleted(5L) == 1
                        && residency.canAcquireReplacement(51L, 64),
                "capacity recovery did not expose its retired page at the exact fence");
        LocalVoxelShadowAtlasResidency.ReplacementReservation replacement =
                residency.reserveReplacement(51L, 64, 6L, 8L, 9L);
        require(replacement != null
                        && residency.activePage(51L).allocationId()
                        == oldTarget.allocationId(),
                "capacity recovery replaced the target before its page was encoded");
        LocalVoxelShadowAtlasResidency.Page committed =
                residency.commitReplacement(replacement);
        require(committed.allocationId() != oldTarget.allocationId()
                        && residency.activePage(51L).allocationId()
                        == committed.allocationId()
                        && residency.activePage(52L) == null
                        && residency.retiredPageCount() == 1,
                "capacity recovery did not atomically publish and fence-retire the target");
    }

    /** Exercise the actual scheduler admission and victim-selection methods without a GPU. */
    private static void testCapacityRecoveryPreparesBeforeRetirement() {
        try (RecoveryCpuFixture fixture = new RecoveryCpuFixture()) {
            long beforeBytes = fixture.residency.usedBytes();
            int beforePages = fixture.residency.activePageCount();
            Object budget = fixture.schedule(0L, fixture.pageBytes);
            require(fixture.admit(budget).equals("PREPARE_PAYLOAD")
                            && fixture.residency.usedBytes() == beforeBytes
                            && fixture.residency.activePageCount() == beforePages
                            && fixture.residency.retiredPageCount() == 0,
                    "foreground CPU preparation retired a visible page before a payload existed");
            // An insufficient existing CPU byte budget must fail without touching residency.
            require(!(boolean) fixture.call("tryScheduleBuild", fixture.target, fixture.mirror,
                            64, true, 2L, fixture.schedule(0L, fixture.pageBytes - 1L), true)
                            && fixture.residency.activePageCount() == beforePages
                            && fixture.residency.retiredPageCount() == 0,
                    "CPU preparation bypassed the byte cap or evicted on byte-budget rejection");
            // Drive the real executor rejection branch, not a model of its outcome.
            fixture.refreshWorkers.shutdownNow();
            require(!(boolean) fixture.call("tryScheduleBuild", fixture.target, fixture.mirror,
                            64, true, 2L, budget, true)
                            && fixture.map("builds").isEmpty()
                            && fixture.residency.activePageCount() == beforePages
                            && fixture.residency.usedBytes() == beforeBytes
                            && fixture.residency.retiredPageCount() == 0,
                    "rejected foreground task removed its predecessor or retained a build ticket");
            // A complete payload exercises the existing upload-time capacity-recovery path.
            fixture.putCompleteUpload();
            fixture.call("scheduleCapacityRecoveryEviction", fixture.target, fixture.lights,
                    fixture.mirror, fixture.pageBytes, 2L);
            require(fixture.residency.activePageCount() == beforePages - 1
                            && fixture.residency.activePage(fixture.victimId) == null
                            && fixture.residency.retiredPageCount() == 1
                            && fixture.residency.usedBytes() == beforeBytes
                            && fixture.residency.releaseCompleted(4L) == 0
                            && !LocalVoxelShadowGpuResources.atlasCapacityAllows(
                            fixture.residency.freeBytes(), 0L, fixture.pageBytes, true),
                    "completed-payload recovery skipped victim selection or the in-flight range fence");
            require(fixture.residency.releaseCompleted(5L) == 1
                            && fixture.residency.canAcquireReplacement(fixture.targetId, 64)
                            && LocalVoxelShadowGpuResources.atlasCapacityAllows(
                            fixture.residency.freeBytes(), 0L, fixture.pageBytes, true),
                    "prepared payload did not regain real capacity at the exact submit fence");
            var replacement = fixture.residency.reserveReplacement(
                    fixture.targetId, 64, 6L, 120L, 9L);
            require(replacement != null && fixture.residency.activePage(fixture.targetId) == null,
                    "prepared payload became resident before encoded replacement commit");
            fixture.residency.commitReplacement(replacement);
            require(fixture.residency.activePageCount() == beforePages
                            && fixture.residency.usedBytes() == beforeBytes,
                    "prepared-payload handoff changed the atlas capacity or lost atomic publication");
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError("CPU-only recovery fixture API changed", failure);
        }
    }

    private static void testCapacityRecoveryPreparationExclusions() {
        for (LocalShadowSourceClass sourceClass : LocalShadowSourceClass.values()) {
            require(LocalVoxelShadowGpuResources.capacityRecoveryPreparationAllowed(
                            0L, 0, true, sourceClass, true)
                            == (sourceClass == LocalShadowSourceClass.STATIC_CACHE),
                    "CPU-only recovery preparation changed held/dynamic source admission");
        }
        require(!LocalVoxelShadowGpuResources.capacityRecoveryPreparationAllowed(
                        1L, 0, true, LocalShadowSourceClass.STATIC_CACHE, true)
                        && !LocalVoxelShadowGpuResources.capacityRecoveryPreparationAllowed(
                        0L, 1, true, LocalShadowSourceClass.STATIC_CACHE, true)
                        && !LocalVoxelShadowGpuResources.capacityRecoveryPreparationAllowed(
                        0L, 0, false, LocalShadowSourceClass.STATIC_CACHE, true)
                        && !LocalVoxelShadowGpuResources.capacityRecoveryPreparationAllowed(
                        0L, 0, true, LocalShadowSourceClass.STATIC_CACHE, false),
                "CPU recovery preparation admitted multiple payloads, a retired range, background or own refresh");
        try (RecoveryCpuFixture fixture = new RecoveryCpuFixture()) {
            long before = fixture.residency.usedBytes();
            require(fixture.admit(fixture.schedule(fixture.pageBytes, fixture.pageBytes * 2L))
                            .equals("BLOCKED") && fixture.residency.usedBytes() == before
                            && fixture.residency.retiredPageCount() == 0,
                    "an existing pending payload did not block speculative capacity preparation");
            // A current equal-quality victim less than one cell farther remains protected.
            Object tied = fixture.frame(light(fixture.targetId, 0.0, 0,
                    LocalShadowSourceClass.STATIC_CACHE), fixture.victimDistance - 0.5);
            require(fixture.admit(tied, List.of(tied, fixture.victim), fixture.schedule(0L, fixture.pageBytes))
                            .equals("BLOCKED") && fixture.residency.retiredPageCount() == 0,
                    "CPU preparation bypassed the current resident's one-cell continuity margin");
            // Obsolete ready CPU data is discarded while its predecessor remains resident.
            fixture.putCompleteUpload();
            Object moved = fixture.frame(light(fixture.targetId, 1.0, 0,
                    LocalShadowSourceClass.STATIC_CACHE), 1.0);
            fixture.call("discardObsoletePending", List.of(moved, fixture.victim), fixture.mirror);
            require(fixture.map("uploads").isEmpty()
                            && fixture.residency.activePage(fixture.victimId) != null
                            && fixture.residency.retiredPageCount() == 0
                            && fixture.residency.usedBytes() == before,
                    "obsolete prepared source data evicted a resident or survived identity invalidation");
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError("CPU-only recovery fixture API changed", failure);
        }
    }

    /** Null GPU handles are never used: only CPU scheduling/residency methods are invoked. */
    private static void testFrameGeometryMemo() {
        try (RecoveryCpuFixture fixture = new RecoveryCpuFixture()) {
            Object resident = fixture.map("residents").get(fixture.victimId);
            var memoMirror = LocalVoxelShadowGpuResources.class.getDeclaredField("frameGeometryMirror");
            memoMirror.setAccessible(true);
            boolean oracle = (boolean) fixture.call("residentGeometryCurrent", resident, fixture.victim, fixture.mirror);
            memoMirror.set(fixture.owner, fixture.mirror);
            require((boolean) fixture.call("residentGeometryCurrent", resident, fixture.victim, fixture.mirror) == oracle,
                    "frame geometry memo disagrees with uncached oracle");
            require((boolean) fixture.call("residentGeometryCurrent", resident, fixture.victim, fixture.mirror) == oracle,
                    "frame geometry memo hit changed result");
            var stale = new com.metallum.client.voxel.VoxelShadowCacheMirror.Snapshot(
                    fixture.mirror.clipmap(), 2L, fixture.mirror.bricks(), false);
            require(!(boolean) fixture.call("residentGeometryCurrent", resident, fixture.victim, stale),
                    "stale mirror reused memo");
            var missing = new com.metallum.client.voxel.VoxelShadowCacheMirror.Snapshot(
                    fixture.mirror.clipmap(), 3L, java.util.Map.of(), true);
            require(!(boolean) fixture.call("residentGeometryCurrent", resident, fixture.victim, missing),
                    "missing geometry reused memo");
            var otherWorldClipmap = new com.metallum.client.voxel.VoxelClipmapSnapshot(
                    new com.metallum.client.voxel.VoxelWorldToken(2L, "test:other"), 1L,
                    fixture.mirror.clipmap().levels());
            var otherWorld = new com.metallum.client.voxel.VoxelShadowCacheMirror.Snapshot(
                    otherWorldClipmap, 4L, fixture.mirror.bricks(), true);
            require(!(boolean) fixture.call("residentGeometryCurrent", resident, fixture.victim, otherWorld),
                    "changed world reused memo");
            var changedTags = new java.util.HashMap<>(fixture.mirror.bricks());
            var tagKey = changedTags.keySet().iterator().next();
            var brickConstructor = com.metallum.client.voxel.VoxelShadowCacheMirror.Brick.class
                    .getDeclaredConstructors()[0];
            brickConstructor.setAccessible(true);
            int cells = 32 * 32 * 32;
            var wrongTag = (com.metallum.client.voxel.VoxelShadowCacheMirror.Brick)
                    brickConstructor.newInstance(100, 100, 100, 1, new int[32 * 32],
                            new byte[cells], new byte[cells / 2], new short[cells]);
            changedTags.put(tagKey, wrongTag);
            var changed = new com.metallum.client.voxel.VoxelShadowCacheMirror.Snapshot(
                    fixture.mirror.clipmap(), 5L, changedTags, true);
            boolean changedOracle = (boolean) fixture.call("residentGeometryCurrent", resident, fixture.victim, changed);
            require(!changedOracle, "changed toroidal tag must fail closed");
            var residentConstructor = fixture.nested("ResidentPage").getDeclaredConstructors()[0];
            residentConstructor.setAccessible(true);
            var page = fixture.residency.activePage(fixture.victimId);
            var differentResident = residentConstructor.newInstance(
                    LocalVoxelShadowGpuResources.CacheLightKey.of(light(fixture.victimId, 0.0, 0,
                            LocalShadowSourceClass.STATIC_CACHE)), changed, page, 0);
            require(!(boolean) fixture.call("residentGeometryCurrent", differentResident, fixture.victim, fixture.mirror),
                    "different resident identity reused memo");
            require(!(boolean) fixture.call("residentGeometryCurrent", resident, fixture.target, fixture.mirror),
                    "changed light key reused memo");
            require(fixture.call("resident", -123L) == null, "missing resident must fail closed");
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    private static void testRetainedLightScratch() {
        try (RecoveryCpuFixture fixture = new RecoveryCpuFixture()) {
            AdvancedLight retained = light(fixture.victimId, 0.0, 0, LocalShadowSourceClass.STATIC_CACHE);
            fixture.call("cancelBuildsOutsideSnapshot", List.of(retained, retained), 2L);
            require(fixture.residency.activePage(fixture.victimId) != null,
                    "duplicate retained stable ID must keep its page");
            var scratch = (it.unimi.dsi.fastutil.longs.LongOpenHashSet) fixture.field("retainedLightIds");
            require(scratch.isEmpty(), "retained scratch must not survive a frame");
            fixture.call("cancelBuildsOutsideSnapshot", List.of(), 3L);
            require(fixture.residency.activePage(fixture.victimId) == null,
                    "subsequent empty snapshot must retire its old page");
            require(scratch.isEmpty(), "empty snapshot must clear retained scratch");
            try {
                fixture.call("cancelBuildsOutsideSnapshot", java.util.Arrays.asList(retained, null), 4L);
                throw new AssertionError("invalid light should fail");
            } catch (java.lang.reflect.InvocationTargetException expected) {
                require(expected.getCause() instanceof NullPointerException, "unexpected failure");
                require(scratch.isEmpty(), "exception must clear retained scratch");
            }
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    private static final class RecoveryCpuFixture implements AutoCloseable {
        private final LocalVoxelShadowGpuResources owner;
        private final LocalVoxelShadowAtlasResidency residency;
        private final java.util.concurrent.ThreadPoolExecutor refreshWorkers;
        private final com.metallum.client.voxel.VoxelShadowCacheMirror.Snapshot mirror;
        private final Object target;
        private final Object victim;
        private final List<Object> lights;
        private final long targetId = 11L;
        private final long victimId = 51L;
        private final double victimDistance = 20.0;
        private final long pageBytes = LocalVoxelShadowAtlasLayout.pageAllocationBytes(64);

        private RecoveryCpuFixture() throws ReflectiveOperationException {
            var constructor = LocalVoxelShadowGpuResources.class.getDeclaredConstructors()[0];
            constructor.setAccessible(true);
            owner = (LocalVoxelShadowGpuResources) constructor.newInstance(
                    1L, LocalVoxelShadowLayout.forPreset(LightingPreset.PERFORMANCE),
                    null, null, null, null, null);
            residency = (LocalVoxelShadowAtlasResidency) field("residency");
            refreshWorkers = (java.util.concurrent.ThreadPoolExecutor) field("cacheRefreshWorkers");
            var clipmap = new com.metallum.client.voxel.VoxelClipmapSnapshot(
                    new com.metallum.client.voxel.VoxelWorldToken(1L, "test:recovery"), 1L,
                    List.of(new com.metallum.client.voxel.VoxelClipmapSnapshot.Level(
                            0, 1, 256, -4L, -4L, -4L, 8)));
            // Known AIR bricks provide real current-geometry proof; missing data is not READY.
            var bricks = new java.util.HashMap<com.metallum.client.voxel.VoxelShadowCacheMirror.Key,
                    com.metallum.client.voxel.VoxelShadowCacheMirror.Brick>();
            var brickConstructor = com.metallum.client.voxel.VoxelShadowCacheMirror.Brick.class
                    .getDeclaredConstructors()[0];
            brickConstructor.setAccessible(true);
            int cells = 32 * 32 * 32;
            for (int x : new int[] {-1, 0}) for (int y : new int[] {-1, 0}) {
                for (int z : new int[] {-1, 0}) {
                    var brick = (com.metallum.client.voxel.VoxelShadowCacheMirror.Brick)
                            brickConstructor.newInstance(x, y, z, 1, new int[32 * 32],
                            new byte[cells], new byte[cells / 2], new short[cells]);
                    bricks.put(new com.metallum.client.voxel.VoxelShadowCacheMirror.Key(
                            0, Math.floorMod(x, 8), Math.floorMod(y, 8), Math.floorMod(z, 8)), brick);
                }
            }
            mirror = new com.metallum.client.voxel.VoxelShadowCacheMirror.Snapshot(
                    clipmap, 1L, bricks, true);
            AdvancedLight victimLight = light(victimId, 0.0, 0, LocalShadowSourceClass.STATIC_CACHE);
            target = frame(light(targetId, 0.0, 0, LocalShadowSourceClass.STATIC_CACHE), 1.0);
            victim = frame(victimLight, victimDistance);
            lights = List.of(target, victim);
            // Pressure includes the actual replacement reserve, not invented free GPU bytes.
            for (long id = victimId; residency.freeBytes() >= pageBytes * 2L; id++) {
                var page = residency.acquire(id, 64, 1L, 120L, 1L).page();
                require(page != null, "CPU recovery pressure fixture could not fill its atlas");
                if (id == victimId) {
                    var residentConstructor = nested("ResidentPage").getDeclaredConstructors()[0];
                    residentConstructor.setAccessible(true);
                    map("residents").put(id, residentConstructor.newInstance(
                            LocalVoxelShadowGpuResources.CacheLightKey.of(victimLight), mirror, page, 0));
                }
            }
        }

        private Object frame(AdvancedLight light, double distance) throws ReflectiveOperationException {
            var constructor = nested("FrameLight").getDeclaredConstructors()[0];
            constructor.setAccessible(true);
            return constructor.newInstance(0, light, LocalVoxelShadowGpuResources.CacheLightKey.of(light),
                    64, distance, 64, 0, true, mirror.clipmap(), true,
                    DynamicShadowAdmission.Phase.STATIC, -1, false, true);
        }

        private Object schedule(long pending, long cap) throws ReflectiveOperationException {
            var constructor = nested("BuildScheduleBudget").getDeclaredConstructors()[0];
            constructor.setAccessible(true);
            return constructor.newInstance(pending == 0L ? 0 : 1, pending == 0L ? 0 : 1,
                    0, pending, cap, 1, 1);
        }

        private String admit(Object schedule) throws ReflectiveOperationException {
            return admit(target, lights, schedule);
        }

        private String admit(Object source, List<Object> frameLights, Object schedule)
                throws ReflectiveOperationException {
            return call("foregroundCapacityAdmission", source, frameLights, mirror, 64,
                    2L, schedule, null, true).toString();
        }

        private void putCompleteUpload() throws ReflectiveOperationException {
            var request = new LocalVoxelShadowGpuResources.BuildRequest(
                    LocalVoxelShadowGpuResources.CacheLightKey.of(light(targetId, 0.0, 0,
                            LocalShadowSourceClass.STATIC_CACHE)), 1L, 1L, 1L,
                    64, 64, 0, true, List.of(new LocalVoxelShadowGpuResources.CacheLevelKey(
                            0, 1, 256, 8)));
            var result = new com.metallum.client.voxel.VoxelShadowCacheBuilder.PageResult(
                    new byte[Math.toIntExact(pageBytes)], 64, 0, 6 * 64 * 64, 0, true);
            var constructor = nested("AtlasUpload").getDeclaredConstructors()[0];
            constructor.setAccessible(true);
            map("uploads").put(targetId, constructor.newInstance(request, mirror, result, 0L));
        }

        private Class<?> nested(String name) throws ClassNotFoundException {
            return Class.forName(LocalVoxelShadowGpuResources.class.getName() + "$" + name);
        }

        private Object call(String name, Object... arguments) throws ReflectiveOperationException {
            for (var method : LocalVoxelShadowGpuResources.class.getDeclaredMethods()) {
                if (method.getName().equals(name) && method.getParameterCount() == arguments.length) {
                    method.setAccessible(true);
                    return method.invoke(owner, arguments);
                }
            }
            throw new NoSuchMethodException(name);
        }

        private Object field(String name) throws ReflectiveOperationException {
            var field = LocalVoxelShadowGpuResources.class.getDeclaredField(name);
            field.setAccessible(true);
            return field.get(owner);
        }

        @SuppressWarnings("unchecked")
        private java.util.Map<Long, Object> map(String name) throws ReflectiveOperationException {
            return (java.util.Map<Long, Object>) field(name);
        }

        @Override public void close() {
            // No GPU close or worker execution; release the two unused CPU executors only.
            refreshWorkers.shutdownNow();
            try {
                ((java.util.concurrent.ThreadPoolExecutor) field("cacheWorkers")).shutdownNow();
            } catch (ReflectiveOperationException failure) {
                throw new AssertionError(failure);
            }
        }
    }

    private static void testCapacityRecoveryNearTiePressure() {
        long bytes = LocalVoxelShadowAtlasLayout.pageAllocationBytes(8);
        for (int subdivision : new int[] {1, 2, 4}) {
            LocalVoxelShadowAtlasResidency residency = new LocalVoxelShadowAtlasResidency(bytes * 2L);
            LocalVoxelShadowAtlasResidency.Page old = residency.acquire(51L, 8, 1L, 120L, 1L).page();
            residency.acquire(52L, 8, 1L, 120L, 1L);
            double cell = 1.0 / subdivision;
            for (double gap : new double[] {0.0, cell / 2.0, cell - 0.000001}) {
                require(!LocalVoxelShadowGpuResources.retireCapacityRecoveryVictim(
                                residency, 11L, 51L, bytes, 5L,
                                LocalShadowSourceClass.STATIC_CACHE, LocalShadowSourceClass.STATIC_CACHE,
                                true, true, false, subdivision, 10.0, 10.0 + gap)
                                && residency.activePage(51L).allocationId() == old.allocationId()
                                && residency.activePageCount() == 2 && residency.retiredPageCount() == 0
                                && residency.usedBytes() == bytes * 2L
                                && !residency.canAcquireReplacement(11L, 8),
                        "full atlas swapped a current equal-quality shadow at a distance/unsigned-ID tie");
            }
            require(LocalVoxelShadowGpuResources.retireCapacityRecoveryVictim(
                            residency, 11L, 51L, bytes, 5L,
                            LocalShadowSourceClass.STATIC_CACHE, LocalShadowSourceClass.STATIC_CACHE,
                            true, true, false, subdivision, 10.0, 10.0 + cell)
                            && residency.activePage(51L) == null
                            && residency.releaseCompleted(4L) == 0
                            && !residency.canAcquireReplacement(11L, 8),
                    "materially nearer hero recovery skipped continuity bound or GPU fence");
            require(residency.releaseCompleted(5L) == 1 && residency.canAcquireReplacement(11L, 8),
                    "materially nearer source did not regain capacity at the exact fence");
            var replacement = residency.reserveReplacement(11L, 8, 6L, 120L, 9L);
            require(replacement != null && residency.activePage(11L) == null,
                    "nearer source became resident before its encoded replacement committed");
            residency.commitReplacement(replacement);
            require(residency.activePage(11L) != null && residency.activePage(52L) != null
                            && residency.usedBytes() == bytes * 2L,
                    "nearer source lost atomic admission or changed the atlas capacity");
        }
    }

    private static void testCapacityRecoveryContinuityExclusions() {
        long bytes = LocalVoxelShadowAtlasLayout.pageAllocationBytes(8);
        // Dirty/incompatible proof, stronger quality/priority and dynamic/held classes bypass
        // the near-tie policy. These exercise the same real retirement boundary as production.
        for (int scenario = 0; scenario < 6; scenario++) {
            LocalVoxelShadowAtlasResidency residency = new LocalVoxelShadowAtlasResidency(bytes);
            residency.acquire(51L, 8, 1L, 120L, 1L);
            LocalShadowSourceClass targetClass = scenario == 2 ? LocalShadowSourceClass.CAMERA_HELD
                    : scenario == 3 ? LocalShadowSourceClass.ENTITY_DYNAMIC : LocalShadowSourceClass.STATIC_CACHE;
            LocalShadowSourceClass victimClass = scenario == 4 ? LocalShadowSourceClass.CAMERA_HELD
                    : scenario == 5 ? LocalShadowSourceClass.ENTITY_DYNAMIC : LocalShadowSourceClass.STATIC_CACHE;
            require(LocalVoxelShadowGpuResources.retireCapacityRecoveryVictim(
                            residency, 11L, 51L, bytes, 5L, targetClass, victimClass,
                            scenario != 0, scenario != 1, false, 4, 10.0, 10.0)
                            && residency.retiredPageCount() == 1 && residency.releaseCompleted(4L) == 0,
                    "continuity margin blocked dirty/incompatible/stronger/dynamic coverage recovery");
        }
        LocalVoxelShadowAtlasResidency farther = new LocalVoxelShadowAtlasResidency(bytes);
        farther.acquire(51L, 8, 1L, 120L, 1L);
        require(LocalVoxelShadowGpuResources.retireCapacityRecoveryVictim(
                        farther, 11L, 51L, bytes, 5L,
                        LocalShadowSourceClass.STATIC_CACHE, LocalShadowSourceClass.STATIC_CACHE,
                        true, true, false, 4, 10.0, 10.250001),
                "strictly beyond-cell hero admission was suppressed");
        LocalVoxelShadowAtlasResidency own = new LocalVoxelShadowAtlasResidency(bytes);
        own.acquire(51L, 8, 1L, 120L, 1L);
        require(LocalVoxelShadowGpuResources.retireCapacityRecoveryVictim(
                        own, 51L, 51L, bytes, 5L,
                        LocalShadowSourceClass.STATIC_CACHE, LocalShadowSourceClass.STATIC_CACHE,
                        true, true, true, 4, 10.0, 10.0),
                "own predecessor refresh was blocked by new-source hysteresis or its own pending upload");
        LocalVoxelShadowAtlasResidency pending = new LocalVoxelShadowAtlasResidency(bytes);
        var old = pending.acquire(51L, 8, 1L, 120L, 1L).page();
        require(!LocalVoxelShadowGpuResources.retireCapacityRecoveryVictim(
                        pending, 11L, 51L, bytes, 5L,
                        LocalShadowSourceClass.STATIC_CACHE, LocalShadowSourceClass.STATIC_CACHE,
                        false, false, true, 4, 10.0, 11.0)
                        && pending.activePage(51L).allocationId() == old.allocationId(),
                "foreground recovery retired another source with unfinished build/upload work");
        // Nonvisible retirement remains independent and cannot be delayed by the new margin.
        require(pending.retire(51L, 5L) && pending.releaseCompleted(4L) == 0,
                "nonvisible retirement lost its existing GPU fence");
        require(!LocalVoxelShadowGpuResources.retireCapacityRecoveryVictim(
                        pending, 11L, 51L, bytes, 5L,
                        LocalShadowSourceClass.STATIC_CACHE, LocalShadowSourceClass.STATIC_CACHE,
                        false, false, false, 4, 10.0, 11.0)
                        && pending.releaseCompleted(5L) == 1,
                "recovery bypassed an outstanding retirement fence");
    }

    private static void testAbsentPageRetiresBehindSubmitFence() {
        long page8 = LocalVoxelShadowAtlasLayout.pageAllocationBytes(8);
        LocalVoxelShadowAtlasResidency residency = new LocalVoxelShadowAtlasResidency(page8);
        LocalVoxelShadowAtlasResidency.Page page = residency.acquire(
                41L, 8, 6L, 120L, 6L
        ).page();
        require(residency.activeStableIds().equals(java.util.List.of(41L))
                        && residency.retire(41L, 9L)
                        && residency.activeStableIds().isEmpty()
                        && residency.releaseCompleted(8L) == 0
                        && residency.releaseCompleted(9L) == 1,
                "light leaving the direct snapshot retained its atlas lease or reused it early");
        LocalVoxelShadowAtlasResidency.Page reused = residency.acquire(
                42L, 8, 10L, 1L, 10L
        ).page();
        require(reused.offsetBytes() == page.offsetBytes(),
                "retired invisible-light page was not deterministically reused");
    }

    private static void testFragmentedAtlasRejectsStagingAdmission() {
        long page8 = LocalVoxelShadowAtlasLayout.pageAllocationBytes(8);
        LocalVoxelShadowAtlasResidency residency = new LocalVoxelShadowAtlasResidency(page8 * 8L);
        for (long stableId = 1L; stableId <= 8L; stableId++) {
            residency.acquire(stableId, 8, 1L, 8L, 1L);
        }
        for (long stableId : new long[]{1L, 3L, 5L, 7L}) {
            residency.retire(stableId, 2L);
        }
        require(residency.releaseCompleted(2L) == 4
                        && residency.freeBytes()
                        == LocalVoxelShadowAtlasLayout.pageAllocationBytes(16)
                        && !residency.canAcquireReplacement(9L, 16),
                "fragmented atlas admitted staging without one contiguous destination");
        residency.retire(2L, 3L);
        residency.retire(4L, 3L);
        residency.releaseCompleted(3L);
        require(residency.canAcquireReplacement(9L, 16),
                "coalesced atlas range stayed unavailable after adjacent retirements");
    }

    private static void testExpiredLeaseAndExactRangeReuse() {
        long page8 = LocalVoxelShadowAtlasLayout.pageAllocationBytes(8);
        LocalVoxelShadowAtlasResidency residency = new LocalVoxelShadowAtlasResidency(page8);
        LocalVoxelShadowAtlasResidency.Page page = residency.acquire(31L, 8, 2L, 2L, 2L).page();
        require(residency.retireExpiredLeases(4L, 7L) == 0
                        && residency.retireExpiredLeases(5L, 7L) == 1
                        && residency.activePageCount() == 0
                        && residency.retiredPageCount() == 1,
                "lease hysteresis did not defer retirement through its final submit");
        require(residency.acquire(32L, 8, 5L, 2L, 5L).path()
                        == LocalVoxelShadowAtlasResidency.VisibilityPath.APPROXIMATE_DIRECT,
                "deferred page became reusable before GPU completion");
        require(residency.releaseCompleted(7L) == 1,
                "completed deferred page did not return to atlas free list");
        LocalVoxelShadowAtlasResidency.Page reused = residency.acquire(32L, 8, 8L, 2L, 8L).page();
        require(reused.offsetBytes() == page.offsetBytes()
                        && residency.usedBytes() == page8
                        && residency.freeBytes() == 0L,
                "coalesced free range did not deterministically reuse the old page");
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
