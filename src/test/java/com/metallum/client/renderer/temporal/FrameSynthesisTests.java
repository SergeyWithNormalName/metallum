package com.metallum.client.renderer.temporal;

import com.metallum.client.renderer.DisplayOutputMode;
import com.metallum.client.renderer.LightingModel;
import com.metallum.client.renderer.RenderContractMode;
import com.metallum.client.renderer.MetalCapabilities;
import com.metallum.client.renderer.MetalExecutorKind;

import com.metallum.client.renderer.LightingPreset;
import com.metallum.client.renderer.RendererConfig;
import com.metallum.client.renderer.interpolation.FrameInterpolationPolicy;
import com.metallum.client.renderer.interpolation.FrameInterpolationCompatibilityProfile;
import com.metallum.client.renderer.interpolation.FrameInterpolationRuntimeStatus;
import com.metallum.client.renderer.interpolation.AdaptiveSpatialFrameInterpolationPolicy;
import com.metallum.client.renderer.interpolation.AdaptiveSpatialSourceRatePolicy;
import com.metallum.client.metalfx.GeneratedFrameRateTracker;

import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

public final class FrameSynthesisTests {
    private static final FrameState.Extent RENDER_EXTENT = new FrameState.Extent(1280, 720);
    private static final FrameState.Extent DISPLAY_EXTENT = new FrameState.Extent(2560, 1440);

    private FrameSynthesisTests() {
    }

    public static void main(final String[] args) {
        testValidExecutorNeutralContract();
        testMissingTemporalInputsFailClosed();
        testUiMustRemainSeparate();
        testDiscontinuitiesInvalidateHistory();
        testGenerationTransitionsFailClosed();
        testPresentationAndOwnershipFailures();
        testCadenceAndImmutableOwnership();
        testFrameInterpolationPolicyAndContractRules();
        testFrameInterpolationCompatibilityProfile();
        testAdaptiveSpatialFrameInterpolationPolicy();
        testManualFiRetainsCoordinatorWhileCadenceRewarms();
        testFixedDisplayCadenceWait();
        testAdaptiveSpatialSourceRatePolicy();
        testFrameInterpolationRuntimeStatus();
        testGeneratedFrameRateTracker();
        System.out.println("Frame synthesis P6 contract tests passed");
    }

    private static void testGeneratedFrameRateTracker() {
        GeneratedFrameRateTracker tracker = new GeneratedFrameRateTracker();
        require(tracker.shouldSample(1_000_000_000L),
                "generated-frame tracker did not request its initial sample");
        tracker.observe(1_000_000_000L, 7L, 100L);
        require(tracker.framesPerSecond() == 0 && tracker.presentedCount() == 100L,
                "initial cumulative count was mistaken for a generated-frame burst");
        require(!tracker.shouldSample(1_500_000_000L) && tracker.shouldSample(2_000_000_000L),
                "generated-frame tracker sampling interval drifted");

        tracker.observe(2_000_000_000L, 7L, 160L);
        require(tracker.framesPerSecond() == 60 && tracker.presentedCount() == 160L,
                "generated-frame rate did not use the on-screen cumulative delta");
        tracker.observe(3_000_000_000L, 7L, 160L);
        require(tracker.framesPerSecond() == 0,
                "stopped generated presentations retained a stale non-zero rate");

        tracker.observe(7_000_000_000L, 7L, 220L);
        require(tracker.framesPerSecond() == 0 && tracker.presentedCount() == 220L,
                "long HUD pause produced an averaged or synthetic generated-frame rate");
        tracker.observe(8_000_000_000L, 8L, 10L);
        require(tracker.framesPerSecond() == 0 && tracker.presentedCount() == 10L,
                "new FI session produced a negative or wrapped rate");
        tracker.observe(9_000_000_000L, 8L, 40L);
        require(tracker.framesPerSecond() == 30,
                "generated-frame tracker did not recover after a counter reset");
    }

    private static void testFrameInterpolationRuntimeStatus() {
        FrameInterpolationRuntimeStatus warming =
                FrameInterpolationRuntimeStatus.fromPackedNative(
                        (17L << 16) | (1L << 8) | 1L,
                        9L
                );
        require(warming.state() == FrameInterpolationRuntimeStatus.State.WARMING
                        && warming.reason()
                        == FrameInterpolationRuntimeStatus.Reason.MEASURING_ON_GLASS
                        && warming.sessionId() == 9L
                        && warming.presentedGeneratedCount() == 17L,
                "packed FI warm-up/session counter status was decoded incorrectly");
        FrameInterpolationRuntimeStatus active =
                FrameInterpolationRuntimeStatus.fromPackedNative(
                        (42L << 16) | 2L,
                        9L
                );
        require(active.state() == FrameInterpolationRuntimeStatus.State.ACTIVE
                        && active.reason() == FrameInterpolationRuntimeStatus.Reason.NONE
                        && active.presentedGeneratedCount() == 42L,
                "native FI Active was not tied to the shown-frame counter");
        FrameInterpolationRuntimeStatus failed =
                FrameInterpolationRuntimeStatus.fromPackedNative(
                        (43L << 16) | (2L << 8) | 3L,
                        9L
                );
        require(failed.state() == FrameInterpolationRuntimeStatus.State.UNAVAILABLE
                        && failed.reason()
                        == FrameInterpolationRuntimeStatus.Reason.ON_GLASS_CADENCE
                        && failed.presentedGeneratedCount() == 43L,
                "on-glass circuit-breaker status was not decoded fail-closed");
        require(FrameInterpolationRuntimeStatus.fromPackedNative(99L, 9L).state()
                        == FrameInterpolationRuntimeStatus.State.UNAVAILABLE,
                "unknown native FI state did not fail closed");
        FrameInterpolationRuntimeStatus awaiting =
                FrameInterpolationRuntimeStatus.fromPackedNative(
                        (5L << 8) | 1L,
                        10L
                );
        require(awaiting.state() == FrameInterpolationRuntimeStatus.State.WARMING
                        && awaiting.reason()
                        == FrameInterpolationRuntimeStatus.Reason.AWAITING_PRODUCTION_SOURCE,
                "FI workspace claimed to measure on-glass cadence before a world source");
        FrameInterpolationRuntimeStatus fixedWait = FrameInterpolationRuntimeStatus.fromPackedNative(
                (19L << 16) | (6L << 8) | 1L, 10L
        );
        require(fixedWait.state() == FrameInterpolationRuntimeStatus.State.WARMING
                        && fixedWait.reason() == FrameInterpolationRuntimeStatus.Reason.WAITING_FOR_FIXED_DISPLAY_CADENCE
                        && fixedWait.sessionId() == 10L && fixedWait.presentedGeneratedCount() == 19L,
                "fixed cadence waiting status overwrote the native state, session, or shown count");
        require(FrameInterpolationRuntimeStatus.fromPackedNative((6L << 8) | 3L, 10L).reason()
                        == FrameInterpolationRuntimeStatus.Reason.NATIVE_STATUS_INVALID,
                "fixed cadence waiting must not decode as a failed native coordinator");
        var sourceWait = FrameInterpolationRuntimeStatus.fromPackedNative((7L << 8) | 1L, 10L);
        require(sourceWait.state() == FrameInterpolationRuntimeStatus.State.WARMING
                        && sourceWait.reason()
                        == FrameInterpolationRuntimeStatus.Reason.WAITING_FOR_STEADY_SOURCE_CADENCE,
                "explicit source cadence waiting was reported as a native failure");
        FrameInterpolationRuntimeStatus adaptiveRealOnly =
                FrameInterpolationRuntimeStatus.unavailable(
                        FrameInterpolationRuntimeStatus.Reason.ADAPTIVE_POLICY_REAL_ONLY,
                        11L, 0L
                );
        require(adaptiveRealOnly.state() == FrameInterpolationRuntimeStatus.State.UNAVAILABLE
                        && adaptiveRealOnly.reason()
                        == FrameInterpolationRuntimeStatus.Reason.ADAPTIVE_POLICY_REAL_ONLY,
                "requested Spatial FI without a coordinator was mislabeled as user-disabled");
        require(!FrameInterpolationRuntimeStatus.warmupBudgetExhausted(
                        FrameInterpolationRuntimeStatus.State.WARMING,
                        FrameInterpolationRuntimeStatus.Reason.MEASURING_ON_GLASS,
                        7_999L,
                        8_000L
                ),
                "FI warm-up watchdog fired before its bounded probation ended");
        require(FrameInterpolationRuntimeStatus.warmupBudgetExhausted(
                        FrameInterpolationRuntimeStatus.State.WARMING,
                        FrameInterpolationRuntimeStatus.Reason.MEASURING_ON_GLASS,
                        8_000L,
                        8_000L
                ),
                "FI warm-up watchdog did not end an indefinitely unproven session");
        require(!FrameInterpolationRuntimeStatus.warmupBudgetExhausted(
                        FrameInterpolationRuntimeStatus.State.ACTIVE,
                        FrameInterpolationRuntimeStatus.Reason.NONE,
                        80_000L,
                        8_000L
                ),
                "FI warm-up watchdog quarantined an already proven session");
        require(FrameInterpolationRuntimeStatus.boundedWarmupSample(
                        1_000L, 51_000L, 50_000L
                ) == 50_000L
                        && FrameInterpolationRuntimeStatus.boundedWarmupSample(
                        1_000L, 51_001L, 50_000L
                ) == 50_000L
                        && FrameInterpolationRuntimeStatus.boundedWarmupSample(
                        2_000L, 1_000L, 50_000L
                ) == 0L,
                "FI warm-up failed to bound a slow active frame or counted a regressing clock");
    }

    private static void testValidExecutorNeutralContract() {
        FrameSynthesisContract.Request metal3 = validRequest(MetalExecutorKind.METAL3);
        FrameSynthesisContract.Request metal4 = validRequest(MetalExecutorKind.METAL4);
        FrameSynthesisContract.Admission metal3Admission = FrameSynthesisContract.evaluate(metal3);
        FrameSynthesisContract.Admission metal4Admission = FrameSynthesisContract.evaluate(metal4);
        require(metal3Admission.allowed() && metal4Admission.allowed(),
                "valid synthesis contract was rejected");
        require(metal3Admission.rejectionReasons().equals(metal4Admission.rejectionReasons()),
                "Metal 3 and Metal 4 changed the input semantics");
        require(!metal3.drawableOwnership().additionalAcquisitionAllowed(),
                "preparation contract allowed an additional drawable acquisition");
    }

    private static void testMissingTemporalInputsFailClosed() {
        FrameSynthesisContract.Request valid = validRequest(MetalExecutorKind.METAL3);
        FrameSynthesisContract.RenderedFrame current = frame(
                2L,
                FrameContract.temporalPreparationV1(),
                Optional.of(texture("current-depth", FrameSynthesisContract.TextureRole.DEPTH, RENDER_EXTENT)),
                Optional.empty(),
                Optional.empty(),
                Optional.of(texture("current-ui", FrameSynthesisContract.TextureRole.SDR_UI, DISPLAY_EXTENT)),
                false,
                Set.of()
        );
        FrameSynthesisContract.Request missing = copy(valid, current, valid.previous(),
                valid.generatedPresentation(), valid.drawableOwnership(), valid.inFlightOwnership());
        Set<FrameSynthesisContract.RejectionReason> reasons =
                FrameSynthesisContract.evaluate(missing).rejectionReasons();
        require(reasons.contains(FrameSynthesisContract.RejectionReason.MISSING_MOTION)
                        && reasons.contains(FrameSynthesisContract.RejectionReason.MISSING_REACTIVE_MASK)
                        && reasons.contains(FrameSynthesisContract.RejectionReason.TEMPORAL_CONTRACT_UNAVAILABLE),
                "missing motion/reactive inputs did not fail closed: " + reasons);

        MetalCapabilities noEffects = MetalCapabilities.of(MetalCapabilities.Feature.METAL3_BASE);
        FrameSynthesisContract.Request unavailable = new FrameSynthesisContract.Request(
                valid.current(), valid.previous(), valid.realPresentation(), valid.generatedPresentation(),
                valid.cadence(), valid.drawableOwnership(), valid.inFlightOwnership(), noEffects, valid.executor());
        Set<FrameSynthesisContract.RejectionReason> unavailableReasons =
                FrameSynthesisContract.evaluate(unavailable).rejectionReasons();
        require(unavailableReasons.contains(FrameSynthesisContract.RejectionReason.METALFX_TEMPORAL_UNAVAILABLE)
                        && unavailableReasons.contains(
                        FrameSynthesisContract.RejectionReason.FRAME_INTERPOLATION_UNAVAILABLE),
                "missing MetalFX support did not reject synthesis");
    }

    private static void testUiMustRemainSeparate() {
        FrameSynthesisContract.Request valid = validRequest(MetalExecutorKind.METAL3);
        FrameSynthesisContract.RenderedFrame composited = frame(
                2L,
                temporalContract(),
                valid.current().depth(),
                valid.current().motion(),
                valid.current().reactiveMask(),
                Optional.empty(),
                true,
                Set.of()
        );
        FrameSynthesisContract.Request invalid = copy(valid, composited, valid.previous(),
                valid.generatedPresentation(), valid.drawableOwnership(), valid.inFlightOwnership());
        require(FrameSynthesisContract.evaluate(invalid).rejectionReasons().contains(
                        FrameSynthesisContract.RejectionReason.UI_NOT_SEPARATED),
                "world-composited UI was admitted for interpolation");
    }

    private static void testDiscontinuitiesInvalidateHistory() {
        FrameSynthesisContract.Request valid = validRequest(MetalExecutorKind.METAL3);
        for (FrameSynthesisContract.Discontinuity discontinuity : Set.of(
                FrameSynthesisContract.Discontinuity.RESIZE,
                FrameSynthesisContract.Discontinuity.WORLD_RELOAD,
                FrameSynthesisContract.Discontinuity.GENERATION_SWITCH)) {
            FrameSynthesisContract.RenderedFrame reset = frame(
                    2L,
                    temporalContract(),
                    valid.current().depth(),
                    valid.current().motion(),
                    valid.current().reactiveMask(),
                    valid.current().sdrUi(),
                    false,
                    Set.of(discontinuity)
            );
            FrameSynthesisContract.Request invalid = copy(valid, reset, valid.previous(),
                    valid.generatedPresentation(), valid.drawableOwnership(), valid.inFlightOwnership());
            require(FrameSynthesisContract.evaluate(invalid).rejectionReasons().contains(
                            FrameSynthesisContract.RejectionReason.HISTORY_DISCONTINUITY),
                    discontinuity + " did not invalidate synthesis history");
        }

        FrameState styleResetState = new FrameState(
                valid.current().state().contract(),
                2L, 1L, 1L, 1L, 1L, 1L,
                RenderContractMode.LEGACY, LightingModel.VANILLA, DisplayOutputMode.HDR,
                LightingPreset.BALANCED, com.metallum.client.renderer.RendererFeatureMask.NONE,
                MetalExecutorKind.METAL3, 1, FrameState.ResourceBytes.NONE, FrameState.AdvancedLightingWork.NONE,
                FrameState.Transforms.identity(), FrameState.Transforms.identity(),
                RENDER_EXTENT, DISPLAY_EXTENT, 1.0, 1.0, FrameState.JitterOffset.ZERO,
                Set.of(FrameState.HistoryResetReason.VISUAL_STYLE_CHANGE)
        );
        FrameSynthesisContract.RenderedFrame styleResetFrame = new FrameSynthesisContract.RenderedFrame(
                styleResetState, 1L, valid.current().worldColor(),
                valid.current().depth(), valid.current().motion(),
                valid.current().reactiveMask(), valid.current().sdrUi(),
                false, Set.of()
        );
        FrameSynthesisContract.Request styleResetRequest = copy(
                valid, styleResetFrame, valid.previous(),
                valid.generatedPresentation(), valid.drawableOwnership(), valid.inFlightOwnership()
        );
        require(FrameSynthesisContract.evaluate(styleResetRequest).rejectionReasons().contains(
                        FrameSynthesisContract.RejectionReason.HISTORY_DISCONTINUITY),
                "VISUAL_STYLE_CHANGE history reset reason did not invalidate synthesis history");
    }

    private static void testGenerationTransitionsFailClosed() {
        FrameSynthesisContract.Request valid = validRequest(MetalExecutorKind.METAL3);
        FrameState source = valid.current().state();
        for (FrameState changed : Set.of(
                stateWithGenerationAndModes(
                        source,
                        source.lightingGenerationId() + 1L,
                        source.outputGenerationId(),
                        source.renderContractMode(),
                        source.outputMode()
                ),
                stateWithGenerationAndModes(
                        source,
                        source.lightingGenerationId(),
                        source.outputGenerationId() + 1L,
                        source.renderContractMode(),
                        source.outputMode()
                ),
                stateWithGenerationAndModes(
                        source,
                        source.lightingGenerationId(),
                        source.outputGenerationId(),
                        RenderContractMode.METALLUM,
                        source.outputMode()
                ),
                stateWithGenerationAndModes(
                        source,
                        source.lightingGenerationId(),
                        source.outputGenerationId(),
                        source.renderContractMode(),
                        DisplayOutputMode.SDR
                )
        )) {
            FrameSynthesisContract.RenderedFrame changedFrame = frameWithState(valid.current(), changed);
            FrameSynthesisContract.Request invalid = copy(
                    valid,
                    changedFrame,
                    valid.previous(),
                    valid.generatedPresentation(),
                    valid.drawableOwnership(),
                    valid.inFlightOwnership()
            );
            Set<FrameSynthesisContract.RejectionReason> reasons =
                    FrameSynthesisContract.evaluate(invalid).rejectionReasons();
            require(reasons.contains(FrameSynthesisContract.RejectionReason.GENERATION_MISMATCH)
                            && reasons.contains(FrameSynthesisContract.RejectionReason.HISTORY_DISCONTINUITY),
                    "lighting/output generation transition did not fail closed: " + reasons);
        }
    }

    private static void testPresentationAndOwnershipFailures() {
        FrameSynthesisContract.Request valid = validRequest(MetalExecutorKind.METAL3);
        FrameSynthesisContract.DrawableOwnership oneSlot =
                FrameSynthesisContract.DrawableOwnership.preparation("drawable-owner", 1);
        FrameSynthesisContract.InFlightGenerationOwnership shortLease =
                new FrameSynthesisContract.InFlightGenerationOwnership(7L, 9L, 10L, Set.of());
        FrameSynthesisContract.Request invalid = copy(
                valid,
                valid.current(),
                valid.previous(),
                Optional.empty(),
                oneSlot,
                shortLease
        );
        Set<FrameSynthesisContract.RejectionReason> reasons =
                FrameSynthesisContract.evaluate(invalid).rejectionReasons();
        require(reasons.contains(
                        FrameSynthesisContract.RejectionReason.GENERATED_PRESENTATION_NOT_DECLARED)
                        && reasons.contains(
                        FrameSynthesisContract.RejectionReason.IN_FLIGHT_OWNERSHIP_INSUFFICIENT),
                "missing generated presentation/lease did not fail closed");

        // Generated N-1/2 after or equal to real N is invalid (generated ID must be < real ID)
        FrameSynthesisContract.PresentationIntent outOfOrder = new FrameSynthesisContract.PresentationIntent(
                11L,
                FrameSynthesisContract.PresentationKind.GENERATED_FRAME,
                2L,
                110L,
                "drawable-owner"
        );
        FrameSynthesisContract.Request ordering = copy(valid, valid.current(), valid.previous(),
                Optional.of(outOfOrder), oneSlot, valid.inFlightOwnership());
        Set<FrameSynthesisContract.RejectionReason> orderingReasons =
                FrameSynthesisContract.evaluate(ordering).rejectionReasons();
        require(orderingReasons.contains(FrameSynthesisContract.RejectionReason.PRESENTATION_ORDER_INVALID)
                        && orderingReasons.contains(
                        FrameSynthesisContract.RejectionReason.DRAWABLE_OWNERSHIP_INSUFFICIENT),
                "presentation/drawable ownership violations were accepted");
    }

    private static void testCadenceAndImmutableOwnership() {
        FrameSynthesisContract.Request valid = validRequest(MetalExecutorKind.METAL3);
        require(valid.cadence().renderFps() == 60.0
                        && valid.cadence().generatedFps() == 60.0
                        && valid.cadence().displayFps() == 120.0
                        && valid.cadence().presentationFps() == 120.0,
                "real/generated/display cadence became coupled");

        Set<String> mutable = new HashSet<>(Set.of("world"));
        FrameSynthesisContract.InFlightGenerationOwnership ownership =
                new FrameSynthesisContract.InFlightGenerationOwnership(1L, 2L, 3L, mutable);
        mutable.add("late");
        require(!ownership.retainedResourceIds().contains("late"),
                "in-flight ownership retained mutable input storage");
        expectUnsupported(() -> ownership.retainedResourceIds().add("mutate"));
    }

    private static void testFrameInterpolationPolicyAndContractRules() {
        RendererConfig configOff = RendererConfig.defaults();
        RendererConfig configOn = configOff.withFrameInterpolation(true);
        long fiSnapshot = 1L | (1L << 10) | (1L << 14) | (120L << 48); // METAL3_BASE | METALFX_FRAME_INTERPOLATION | DISPLAY_REFRESH | 120 Hz
        MetalCapabilities capabilitiesWithFI = MetalCapabilities.fromNativeSnapshot(
                fiSnapshot, new com.metallum.client.hdr.EdrCapabilities(1.0f, 1.0f)
        );
        MetalCapabilities capabilitiesNoFI = MetalCapabilities.of(
                MetalCapabilities.Feature.METAL3_BASE
        );

        // 1. User request disabled
        FrameInterpolationPolicy.Evaluation evalDisabled = FrameInterpolationPolicy.evaluate(
                configOff, capabilitiesWithFI, FrameInterpolationPolicy.UpstreamMode.FIXED_TEMPORAL,
                true, 60.0, Set.of()
        );
        require(!evalDisabled.requested() && !evalDisabled.profileEligible() && !evalDisabled.effectiveAdmitted()
                        && evalDisabled.eligibilityReason() == FrameInterpolationPolicy.EligibilityReason.USER_REQUEST_DISABLED
                        && evalDisabled.effectiveReason() == FrameInterpolationPolicy.EffectiveReason.NOT_PROFILE_ELIGIBLE,
                "user request disabled policy test failed");

        // 2. Feature unsupported on device
        FrameInterpolationPolicy.Evaluation evalNoCap = FrameInterpolationPolicy.evaluate(
                configOn, capabilitiesNoFI, FrameInterpolationPolicy.UpstreamMode.FIXED_TEMPORAL,
                true, 60.0, Set.of()
        );
        require(evalNoCap.requested() && !evalNoCap.profileEligible() && !evalNoCap.effectiveAdmitted()
                        && evalNoCap.eligibilityReason() == FrameInterpolationPolicy.EligibilityReason.FEATURE_UNSUPPORTED,
                "unsupported capability policy test failed");

        // 3. Fixed Temporal stays fail-closed until the native fixed-profile probe succeeds.
        FrameInterpolationPolicy.Evaluation evalEligible = FrameInterpolationPolicy.evaluate(
                configOn, capabilitiesWithFI, FrameInterpolationPolicy.UpstreamMode.FIXED_TEMPORAL,
                true, 60.0, Set.of()
        );
        require(evalEligible.requested() && evalEligible.profileEligible() && !evalEligible.effectiveAdmitted()
                        && evalEligible.eligibilityReason() == FrameInterpolationPolicy.EligibilityReason.ELIGIBLE_FIXED_TEMPORAL
                        && evalEligible.effectiveReason() == FrameInterpolationPolicy.EffectiveReason.NATIVE_PROFILE_UNVALIDATED,
                "unvalidated Fixed Temporal profile was admitted");

        long eligibleFiSnapshot = fiSnapshot | (1L << 8) | (1L << 9) | (1L << 13)
                | (1L << 19) | (1L << 20) | (1L << 21);
        MetalCapabilities eligibleCapabilities = MetalCapabilities.fromNativeSnapshot(
                eligibleFiSnapshot, new com.metallum.client.hdr.EdrCapabilities(1.0f, 1.0f)
        );
        for (FrameInterpolationPolicy.UpstreamMode mode : Set.of(
                FrameInterpolationPolicy.UpstreamMode.SPATIAL,
                FrameInterpolationPolicy.UpstreamMode.FIXED_TEMPORAL)) {
            FrameInterpolationPolicy.Evaluation pending = FrameInterpolationPolicy.evaluate(
                    configOn, eligibleCapabilities, mode, true, 60.0, Set.of()
            );
            require(pending.profileEligible() && pending.canAttemptWorkspace() && !pending.effectiveAdmitted()
                            && pending.effectiveReason()
                               == FrameInterpolationPolicy.EffectiveReason.WORKSPACE_VALIDATION_REQUIRED,
                    mode + " discovery must not claim that the workspace has already been created");
        }

        long validatedFiSnapshot = fiSnapshot | (1L << 17);
        MetalCapabilities validatedCapabilitiesWithFI = MetalCapabilities.fromNativeSnapshot(
                validatedFiSnapshot, new com.metallum.client.hdr.EdrCapabilities(1.0f, 1.0f)
        );
        FrameInterpolationPolicy.Evaluation evalAdmitted = FrameInterpolationPolicy.evaluate(
                configOn, validatedCapabilitiesWithFI,
                FrameInterpolationPolicy.UpstreamMode.FIXED_TEMPORAL, true, 60.0, Set.of()
        );
        require(evalAdmitted.requested() && evalAdmitted.profileEligible()
                        && evalAdmitted.effectiveAdmitted()
                        && evalAdmitted.effectiveReason()
                        == FrameInterpolationPolicy.EffectiveReason.ADMITTED_FIXED_TEMPORAL,
                "validated Fixed Temporal profile was not admitted");

        FrameInterpolationPolicy.Evaluation evalVsyncOff = FrameInterpolationPolicy.evaluate(
                configOn, validatedCapabilitiesWithFI,
                FrameInterpolationPolicy.UpstreamMode.FIXED_TEMPORAL, false, 60.0, Set.of()
        );
        require(evalVsyncOff.requested() && !evalVsyncOff.profileEligible()
                        && !evalVsyncOff.effectiveAdmitted()
                        && evalVsyncOff.eligibilityReason()
                        == FrameInterpolationPolicy.EligibilityReason.DISPLAY_SYNC_DISABLED,
                "VSync-off presentation admitted Frame Interpolation");

        MetalCapabilities dynamicCapabilities = MetalCapabilities.fromNativeSnapshot(
                eligibleFiSnapshot | (1L << 17) | (1L << 22),
                new com.metallum.client.hdr.EdrCapabilities(1.0f, 1.0f)
        );
        FrameInterpolationPolicy.Evaluation dynamicTemporal = FrameInterpolationPolicy.evaluate(
                configOn, dynamicCapabilities,
                FrameInterpolationPolicy.UpstreamMode.DYNAMIC_TEMPORAL, true, 60.0, Set.of()
        );
        require(dynamicTemporal.profileEligible() && dynamicTemporal.effectiveAdmitted()
                        && dynamicTemporal.eligibilityReason()
                        == FrameInterpolationPolicy.EligibilityReason.ELIGIBLE_DYNAMIC_TEMPORAL,
                "Dynamic Temporal should use the linked MetalFX interpolation profile");
        FrameInterpolationPolicy.Evaluation missingContentExtentApi = FrameInterpolationPolicy.evaluate(
                configOn, validatedCapabilitiesWithFI,
                FrameInterpolationPolicy.UpstreamMode.DYNAMIC_TEMPORAL, true, 60.0, Set.of()
        );
        require(!missingContentExtentApi.profileEligible()
                        && missingContentExtentApi.eligibilityReason() == FrameInterpolationPolicy.EligibilityReason.FEATURE_UNSUPPORTED,
                "Dynamic Temporal FI needs the per-frame content extent API");
        FrameInterpolationPolicy.Evaluation nativeMode = FrameInterpolationPolicy.evaluate(
                configOn, capabilitiesWithFI, FrameInterpolationPolicy.UpstreamMode.NATIVE, true, 60.0, Set.of()
        );
        require(!nativeMode.profileEligible() && nativeMode.eligibilityReason()
                        == FrameInterpolationPolicy.EligibilityReason.UNSUPPORTED_UPSTREAM_MODE,
                "Native rendering should remain ineligible for interpolation");
        FrameInterpolationPolicy.Evaluation spatial = FrameInterpolationPolicy.evaluate(
                configOn, MetalCapabilities.fromNativeSnapshot(
                        fiSnapshot | (1L << 8) | (1L << 13) | (1L << 18),
                        new com.metallum.client.hdr.EdrCapabilities(1.0f, 1.0f)
                ),
                FrameInterpolationPolicy.UpstreamMode.SPATIAL, true, 60.0, Set.of()
        );
        require(spatial.profileEligible() && spatial.effectiveAdmitted()
                        && spatial.eligibilityReason()
                        == FrameInterpolationPolicy.EligibilityReason.ELIGIBLE_SPATIAL
                        && spatial.effectiveReason()
                        == FrameInterpolationPolicy.EffectiveReason.ADMITTED_SPATIAL,
                "Spatial profile probe did not admit without the Fixed Temporal profile bit");

        long spatialProfileBase = fiSnapshot | (1L << 8) | (1L << 13);
        FrameInterpolationPolicy.Evaluation noSpatialFactory = FrameInterpolationPolicy.evaluate(
                configOn, MetalCapabilities.fromNativeSnapshot(
                        spatialProfileBase,
                        new com.metallum.client.hdr.EdrCapabilities(1.0f, 1.0f)
                ), FrameInterpolationPolicy.UpstreamMode.SPATIAL, true, 60.0, Set.of()
        );
        require(!noSpatialFactory.effectiveAdmitted()
                        && noSpatialFactory.eligibilityReason()
                        == FrameInterpolationPolicy.EligibilityReason.SPATIAL_PROFILE_UNSUPPORTED,
                "Spatial FI admitted without the FI/Spatial factory and auxiliary texture probe");

        FrameInterpolationPolicy.Evaluation noSpatialScaler = FrameInterpolationPolicy.evaluate(
                configOn, MetalCapabilities.fromNativeSnapshot(
                        fiSnapshot | (1L << 13) | (1L << 18),
                        new com.metallum.client.hdr.EdrCapabilities(1.0f, 1.0f)
                ), FrameInterpolationPolicy.UpstreamMode.SPATIAL, true, 60.0, Set.of()
        );
        require(!noSpatialScaler.effectiveAdmitted()
                        && noSpatialScaler.eligibilityReason()
                        == FrameInterpolationPolicy.EligibilityReason.SPATIAL_PROFILE_UNSUPPORTED,
                "Spatial FI admitted when MetalFX Spatial is unavailable on the device");

        FrameInterpolationPolicy.Evaluation noRequiredFormats = FrameInterpolationPolicy.evaluate(
                configOn, MetalCapabilities.fromNativeSnapshot(
                        fiSnapshot | (1L << 8) | (1L << 18),
                        new com.metallum.client.hdr.EdrCapabilities(1.0f, 1.0f)
                ), FrameInterpolationPolicy.UpstreamMode.SPATIAL, true, 60.0, Set.of()
        );
        require(!noRequiredFormats.effectiveAdmitted()
                        && noRequiredFormats.eligibilityReason()
                        == FrameInterpolationPolicy.EligibilityReason.SPATIAL_PROFILE_UNSUPPORTED,
                "Spatial FI admitted without the required color/depth/motion texture formats");

        FrameInterpolationPolicy.Evaluation unsupportedOsOrDevice = FrameInterpolationPolicy.evaluate(
                configOn, MetalCapabilities.fromNativeSnapshot(
                        (1L << 0) | (1L << 8) | (1L << 13) | (120L << 48),
                        new com.metallum.client.hdr.EdrCapabilities(1.0f, 1.0f)
                ), FrameInterpolationPolicy.UpstreamMode.SPATIAL, true, 60.0, Set.of()
        );
        require(!unsupportedOsOrDevice.effectiveAdmitted()
                        && unsupportedOsOrDevice.eligibilityReason()
                        == FrameInterpolationPolicy.EligibilityReason.FEATURE_UNSUPPORTED,
                "Spatial FI admitted without the OS/device Frame Interpolator API capability");

        // 5. Adaptive FI requires an inclusive 35-FPS source floor and derives 2x output.
        FrameInterpolationPolicy.Evaluation evalLowCadence = FrameInterpolationPolicy.evaluate(
                configOn, capabilitiesWithFI, FrameInterpolationPolicy.UpstreamMode.FIXED_TEMPORAL,
                true, 29.0, Set.of()
        );
        require(!evalLowCadence.profileEligible()
                        && evalLowCadence.eligibilityReason() == FrameInterpolationPolicy.EligibilityReason.CADENCE_OUT_OF_BOUNDS,
                "low cadence was not rejected");

        FrameInterpolationPolicy.Evaluation evalAdaptiveCadence = FrameInterpolationPolicy.evaluate(
                configOn, validatedCapabilitiesWithFI,
                FrameInterpolationPolicy.UpstreamMode.FIXED_TEMPORAL,
                true, 40.0, Set.of()
        );
        require(evalAdaptiveCadence.profileEligible() && evalAdaptiveCadence.effectiveAdmitted(),
                "valid 40 -> 80 adaptive cadence was rejected at Java admission");

        FrameInterpolationPolicy.Evaluation evalHighCadence = FrameInterpolationPolicy.evaluate(
                configOn, capabilitiesWithFI, FrameInterpolationPolicy.UpstreamMode.FIXED_TEMPORAL,
                true, 75.0, Set.of()
        );
        require(!evalHighCadence.profileEligible()
                        && evalHighCadence.eligibilityReason() == FrameInterpolationPolicy.EligibilityReason.CADENCE_OUT_OF_BOUNDS,
                "high Fixed Temporal cadence was not rejected");

        FrameInterpolationPolicy.Evaluation spatialAboveHalfRefresh =
                FrameInterpolationPolicy.evaluate(
                        configOn, MetalCapabilities.fromNativeSnapshot(
                                fiSnapshot | (1L << 8) | (1L << 13) | (1L << 18),
                                new com.metallum.client.hdr.EdrCapabilities(1.0f, 1.0f)
                        ), FrameInterpolationPolicy.UpstreamMode.SPATIAL, true, 75.0, Set.of()
                );
        require(spatialAboveHalfRefresh.profileEligible()
                        && spatialAboveHalfRefresh.effectiveAdmitted(),
                "Spatial FI source above half refresh was rejected before adaptive target capping");

        // 6. History discontinuity invalidates eligibility
        FrameInterpolationPolicy.Evaluation evalDiscont = FrameInterpolationPolicy.evaluate(
                configOn, capabilitiesWithFI, FrameInterpolationPolicy.UpstreamMode.FIXED_TEMPORAL,
                true, 60.0, Set.of(FrameSynthesisContract.Discontinuity.RESIZE)
        );
        require(!evalDiscont.profileEligible()
                        && evalDiscont.eligibilityReason() == FrameInterpolationPolicy.EligibilityReason.HISTORY_DISCONTINUITY,
                "discontinuity was not rejected by policy");
    }

    private static void testFrameInterpolationCompatibilityProfile() {
        RendererConfig configOn = RendererConfig.defaults().withFrameInterpolation(true);
        long compatibleSnapshot = 1L
                | (1L << 9)   // METALFX_TEMPORAL
                | (1L << 10)  // METALFX_FRAME_INTERPOLATION
                | (1L << 13)  // REQUIRED_TEXTURE_FORMATS_USAGES
                | (1L << 14)  // DISPLAY_REFRESH
                | (1L << 16)  // TEMPORAL_PROFILE
                | (1L << 17)  // FRAME_INTERPOLATION_PROFILE
                | (120L << 48);
        MetalCapabilities compatible = MetalCapabilities.fromNativeSnapshot(
                compatibleSnapshot,
                new com.metallum.client.hdr.EdrCapabilities(1.0f, 1.0f)
        );
        FrameInterpolationCompatibilityProfile.Decision admitted =
                FrameInterpolationCompatibilityProfile.evaluate(configOn, compatible, true, 120);
        require(admitted.active()
                        && admitted.temporalMode()
                        == com.metallum.client.metalfx.TemporalScalingMode.ULTRA_PERFORMANCE
                        && admitted.sourceFrameLimit() == 0,
                "FI Auto changed the source cadence or reported a fixed cap");
        require(FrameInterpolationCompatibilityProfile.applySourceLimit(144, true) == 144
                        && FrameInterpolationCompatibilityProfile.applySourceLimit(60, true) == 60
                        && FrameInterpolationCompatibilityProfile.applySourceLimit(20, true) == 20
                        && FrameInterpolationCompatibilityProfile.applySourceLimit(144, false) == 144,
                "adaptive FI changed the user's FPS limit");

        FrameInterpolationCompatibilityProfile.Decision noSync =
                FrameInterpolationCompatibilityProfile.evaluate(configOn, compatible, false, 120);
        require(!noSync.active()
                        && noSync.reason()
                        == FrameInterpolationCompatibilityProfile.Reason.DISPLAY_SYNC_DISABLED,
                "FI Auto activated without VSync");
        require(FrameInterpolationCompatibilityProfile.evaluate(configOn, compatible, true, 60).reason()
                        == FrameInterpolationCompatibilityProfile.Reason.DISPLAY_REFRESH_UNSUPPORTED,
                "Moving to a 60 Hz display must use its active refresh rate");
        FrameInterpolationCompatibilityProfile.Decision disabled =
                FrameInterpolationCompatibilityProfile.evaluate(
                        RendererConfig.defaults(), compatible, true, 120
                );
        require(!disabled.active()
                        && disabled.reason()
                        == FrameInterpolationCompatibilityProfile.Reason.USER_DISABLED,
                "FI Auto changed the upstream profile while disabled");
    }

    private static void testAdaptiveSpatialFrameInterpolationPolicy() {
        require(AdaptiveSpatialFrameInterpolationPolicy.isAdaptiveGpuSampleFresh(0)
                        && AdaptiveSpatialFrameInterpolationPolicy.isAdaptiveGpuSampleFresh(12)
                        && AdaptiveSpatialFrameInterpolationPolicy.isAdaptiveGpuSampleFresh(13)
                        && AdaptiveSpatialFrameInterpolationPolicy.isAdaptiveGpuSampleFresh(24)
                        && !AdaptiveSpatialFrameInterpolationPolicy.isAdaptiveGpuSampleFresh(25)
                        && !AdaptiveSpatialFrameInterpolationPolicy.isAdaptiveGpuSampleFresh(-1)
                        && !AdaptiveSpatialFrameInterpolationPolicy.isAdaptiveGpuSampleFresh(Integer.MAX_VALUE),
                "adaptive GPU timing freshness did not tolerate one missed sampling window with a strict upper bound");
        long now = 2_000_000_000L;
        AdaptiveSpatialFrameInterpolationPolicy controller =
                new AdaptiveSpatialFrameInterpolationPolicy();
        AdaptiveSpatialFrameInterpolationPolicy.Decision decision = null;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = controller.update(adaptiveObservation(), now);
            now += 16_666_667L;
        }
        require(decision != null && decision.mode()
                        == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "stable 60-to-120 cadence with conservative GPU headroom did not admit Spatial FI");

        // The 120-Hz target tolerates small stable source-rate deviations. The
        // presentation cadence is derived from source timing; a 58/59-FPS
        // software limiter must not by itself force REAL_ONLY. Physical scanout
        // remains display-quantized and is validated separately by on-glass data.
        for (double stableSourceFps : new double[]{58.0, 59.0}) {
            AdaptiveSpatialFrameInterpolationPolicy stableDip =
                    new AdaptiveSpatialFrameInterpolationPolicy();
            now = 2_500_000_000L;
            for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
                decision = stableDip.update(adaptiveObservation(
                        stableSourceFps, 0.02, 5.0, 3.0,
                        0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true
                ), now);
                now += (long) (1_000_000_000.0 / stableSourceFps);
            }
            require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI
                            && decision.reason() == AdaptiveSpatialFrameInterpolationPolicy.Reason.SPATIAL_FI_ADMITTED,
                    "stable " + stableSourceFps
                            + "-FPS source cadence alone prevented its measured 2x FI target");
        }

        // Ordinary limiter/camera variation above the source floor must keep
        // probation intact, including source cadence above display/2.
        AdaptiveSpatialFrameInterpolationPolicy variableCadence =
                new AdaptiveSpatialFrameInterpolationPolicy();
        double[] sourceRates = {35.0, 40.0, 45.0, 55.0, 58.0, 65.0};
        double[] sourceJitter = {0.16, 0.08, 0.18, 0.12, 0.20, 0.17};
        now = 2_700_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            int sample = frame % sourceRates.length;
            double sourceFps = sourceRates[sample];
            decision = variableCadence.update(adaptiveObservation(
                    sourceFps, sourceJitter[sample], 5.0, 3.0,
                    0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true
            ), now);
            now += (long) (1_000_000_000.0 / sourceFps);
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI
                        && decision.reason() == AdaptiveSpatialFrameInterpolationPolicy.Reason.SPATIAL_FI_ADMITTED,
                "normal 35–65 FPS variation reset Spatial FI probation");
        require(AdaptiveSpatialSourceRatePolicy.derivedOutputTarget(65.0, 120) == 120,
                "Spatial FI target above half refresh was not capped at the display maximum");

        require(AdaptiveSpatialFrameInterpolationPolicy.statusLabel(
                        AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY,
                        AdaptiveSpatialFrameInterpolationPolicy.Reason.PACING_UNPROVEN, 110)
                        .contains("measuring on-glass pacing")
                        && AdaptiveSpatialFrameInterpolationPolicy.statusLabel(
                                AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY,
                                AdaptiveSpatialFrameInterpolationPolicy.Reason.PACING_UNHEALTHY, 110)
                                .contains("pacing unhealthy")
                        && AdaptiveSpatialFrameInterpolationPolicy.statusLabel(
                                AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY,
                                AdaptiveSpatialFrameInterpolationPolicy.Reason.QUEUE_PRESSURE, 110)
                                .contains("queue pressure")
                        && AdaptiveSpatialFrameInterpolationPolicy.statusLabel(
                                AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY,
                                AdaptiveSpatialFrameInterpolationPolicy.Reason.HISTORY_INVALID, 110)
                                .contains("history invalid"),
                "Spatial FI HUD status hid active pacing, queue, or history fallback reasons");
        require(AdaptiveSpatialFrameInterpolationPolicy.statusLabel(
                        AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                        AdaptiveSpatialFrameInterpolationPolicy.Reason.SPATIAL_FI_ADMITTED, 110)
                        .contains("adaptive 110 Hz"),
                "active Spatial FI HUD did not report the adaptive output target");
        require(AdaptiveSpatialFrameInterpolationPolicy.statusLabel(
                        AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY,
                        AdaptiveSpatialFrameInterpolationPolicy.Reason.SOURCE_BELOW_MINIMUM, 70)
                        .contains("source rate outside supported cadence")
                        && AdaptiveSpatialFrameInterpolationPolicy.statusLabel(
                                AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY,
                                AdaptiveSpatialFrameInterpolationPolicy.Reason.SOURCE_CADENCE_UNSTABLE, 70)
                                .contains("cadence samples")
                        && AdaptiveSpatialFrameInterpolationPolicy.statusLabel(
                                AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY,
                                AdaptiveSpatialFrameInterpolationPolicy.Reason.SOURCE_RECOVERY_STABILIZING, 70)
                                .contains("stabilizing source"),
                "Spatial FI HUD conflated the 35-FPS floor with invalid cadence telemetry");

        AdaptiveSpatialFrameInterpolationPolicy unmeasuredProbation =
                new AdaptiveSpatialFrameInterpolationPolicy();
        now = 2_000_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = unmeasuredProbation.update(adaptiveObservation(), now);
            now += 16_666_667L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "bounded FI probation did not start from conservative render-only headroom");
        decision = unmeasuredProbation.update(adaptiveObservation(), now);
        now += 16_666_667L;
        now += AdaptiveSpatialFrameInterpolationPolicy.GPU_COST_UNPROVEN_FALLBACK_GRACE_NANOSECONDS + 1L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.DISABLE_CONFIRMATION_FRAMES; frame++) {
            decision = unmeasuredProbation.update(adaptiveObservation(), now);
            now += 16_666_667L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY
                        && decision.reason()
                        == AdaptiveSpatialFrameInterpolationPolicy.Reason.GPU_COST_UNPROVEN,
                "FI stayed admitted after the bounded window without fresh FI/output GPU costs");

        AdaptiveSpatialFrameInterpolationPolicy delayedInputs =
                new AdaptiveSpatialFrameInterpolationPolicy();
        now = 4_000_000_000L;
        AdaptiveSpatialFrameInterpolationPolicy.Observation waitingForTicket =
                withSourceTicketReady(adaptiveObservation(), false);
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = delayedInputs.update(waitingForTicket, now);
            now += 16_666_667L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "FI candidate was not retained while waiting for its first source ticket");
        now += 10_000_000_000L;
        for (int frame = 0; frame < 60; frame++) {
            decision = delayedInputs.update(waitingForTicket, now);
            now += 16_666_667L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "world startup delay without source tickets incorrectly failed probation");
        AdaptiveSpatialFrameInterpolationPolicy.Observation firstTicketWithProgress =
                withSourceTicketReady(adaptiveObservation(
                        45.0, 0.02, 14.0, 3.0,
                        8, 2.6, 12, 0.14, 48, 0.08, 0.5, 0, 0, true, true, true
                ), true);
        for (int frame = 0; frame < 80; frame++) {
            decision = delayedInputs.update(firstTicketWithProgress, now);
            now += 16_666_667L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "first source ticket after a long startup delay did not begin a fresh probation");

        AdaptiveSpatialFrameInterpolationPolicy stalledAfterInput =
                new AdaptiveSpatialFrameInterpolationPolicy();
        now = 5_000_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = stalledAfterInput.update(waitingForTicket, now);
            now += 16_666_667L;
        }
        now += 10_000_000_000L;
        for (int frame = 0; frame < 60; frame++) {
            decision = stalledAfterInput.update(waitingForTicket, now);
            now += 16_666_667L;
        }
        AdaptiveSpatialFrameInterpolationPolicy.Observation firstTicketWithoutProgress =
                withSourceTicketReady(adaptiveObservation(), true);
        decision = stalledAfterInput.update(firstTicketWithoutProgress, now);
        now += AdaptiveSpatialFrameInterpolationPolicy.GPU_COST_UNPROVEN_FALLBACK_GRACE_NANOSECONDS + 1L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.DISABLE_CONFIRMATION_FRAMES; frame++) {
            decision = stalledAfterInput.update(firstTicketWithoutProgress, now);
            now += 16_666_667L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY
                        && decision.reason()
                        == AdaptiveSpatialFrameInterpolationPolicy.Reason.GPU_COST_UNPROVEN,
                "FI with a valid source ticket but no GPU progress bypassed bounded probation");
        now += AdaptiveSpatialFrameInterpolationPolicy.MODE_HOLDOFF_NANOSECONDS + 1L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = stalledAfterInput.update(firstTicketWithProgress, now);
            now += 16_666_667L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "fresh FI timing samples did not recover after the normal mode holdoff");

        AdaptiveSpatialFrameInterpolationPolicy measuredM1Budget =
                new AdaptiveSpatialFrameInterpolationPolicy();
        AdaptiveSpatialFrameInterpolationPolicy.Observation measuredM1Frame = adaptiveObservation(
                55.77, 0.21, 14.42, 14.82,
                52, 2.59, 30, 0.06, 46, 0.07, 1.91, 0, 0, true, true, true
        );
        now = 3_000_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = measuredM1Budget.update(measuredM1Frame, now);
            now += 16_666_667L;
        }
        for (int frame = 0; frame < 120; frame++) {
            decision = measuredM1Budget.update(measuredM1Frame, now);
            now += 16_666_667L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI
                        && decision.reason()
                        == AdaptiveSpatialFrameInterpolationPolicy.Reason.SPATIAL_FI_ADMITTED,
                "measured 55.77-FPS render+FI workload was rejected despite useful on-glass progress");

        AdaptiveSpatialFrameInterpolationPolicy measuredVariableHeadroom =
                new AdaptiveSpatialFrameInterpolationPolicy();
        AdaptiveSpatialFrameInterpolationPolicy.Observation highStageCost = withGpuSampleAges(adaptiveObservation(
                54.38, 0.15, 16.70, 3.5,
                52, 2.57, 30, 0.14, 48, 0.10, 0.5, 0, 0, true, true, true
        ), 0, 1, 1);
        now = 3_500_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = measuredVariableHeadroom.update(highStageCost, now);
            now += 16_666_667L;
        }
        for (int frame = 0; frame < 180; frame++) {
            decision = measuredVariableHeadroom.update(highStageCost, now);
            now += 16_666_667L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "unaligned render/FI stage averages vetoed useful generated output above 35 FPS");

        AdaptiveSpatialFrameInterpolationPolicy belowFloor = new AdaptiveSpatialFrameInterpolationPolicy();
        AdaptiveSpatialFrameInterpolationPolicy.Observation thirtyFiveDisplayLimited =
                new AdaptiveSpatialFrameInterpolationPolicy.Observation(
                        true, true, true, 60,
                        35.0, 0.02, 20,
                        5.0, 1, 0.0, 0, 0.0, 0,
                        3.0, 0.2, 0.0, 0, 0, 0,
                        0, 0, 0, 0, 0, 0, 0, 0, true, true, true, 0, 0, 0
                );
        decision = belowFloor.update(thirtyFiveDisplayLimited, now);
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY
                        && decision.reason()
                        == AdaptiveSpatialFrameInterpolationPolicy.Reason.UNSUPPORTED,
                "60-Hz panel incorrectly admitted a 35-FPS pair requiring 70-Hz output");

        for (double sourceFps : new double[]{60.0, 55.0, 45.0, 35.0}) {
            AdaptiveSpatialFrameInterpolationPolicy ratePolicy =
                    new AdaptiveSpatialFrameInterpolationPolicy();
            now = 8_000_000_000L;
            for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
                decision = ratePolicy.update(adaptiveObservation(sourceFps, 0.02, 5.0, 3.0,
                        0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true), now);
                now += (long) (1_000_000_000.0 / sourceFps);
            }
            require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                    "stable source cadence " + sourceFps + " did not admit dynamic 2x FI");
            require(AdaptiveSpatialSourceRatePolicy.derivedOutputTarget(sourceFps, 120)
                            == Math.round(sourceFps * 2.0),
                    "dynamic output target did not track twice the actual source rate");
        }
        AdaptiveSpatialFrameInterpolationPolicy steadyThirty =
                new AdaptiveSpatialFrameInterpolationPolicy();
        now = 8_500_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = steadyThirty.update(adaptiveObservation(29.8, 0.03, 5.0, 3.0,
                    0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true), true, true, now);
            now += 33_333_333L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI
                        && AdaptiveSpatialSourceRatePolicy.derivedOutputTarget(29.8, 120) == 60,
                "steady thirty-FPS Spatial input did not qualify for 60 FPS presentation");
        AdaptiveSpatialFrameInterpolationPolicy unstableThirty =
                new AdaptiveSpatialFrameInterpolationPolicy();
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = unstableThirty.update(adaptiveObservation(30.0, 0.18, 5.0, 3.0,
                    0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true), true, true, now);
            now += 33_333_333L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY,
                "a jittered thirty-FPS mean bypassed the Spatial cadence gate");
        AdaptiveSpatialFrameInterpolationPolicy underFloor = new AdaptiveSpatialFrameInterpolationPolicy();
        now = 9_000_000_000L;
        for (int frame = 0; frame < 75; frame++) {
            decision = underFloor.update(adaptiveObservation(34.99, 0.02, 5.0, 3.0,
                    0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true), now);
            now += 16_666_667L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY
                        && decision.reason()
                        == AdaptiveSpatialFrameInterpolationPolicy.Reason.SOURCE_BELOW_MINIMUM,
                "sustained source below the inclusive 35-FPS floor was admitted or mislabeled");
        for (int frame = 0; frame < 120; frame++) {
            decision = underFloor.update(adaptiveObservation(45.0, 0.02, 5.0, 3.0,
                    0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true), now);
            now += 22_222_222L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "Spatial FI did not recover after source cadence returned above 35 FPS");

        AdaptiveSpatialFrameInterpolationPolicy transientFloorDip =
                new AdaptiveSpatialFrameInterpolationPolicy();
        now = 10_000_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = transientFloorDip.update(adaptiveObservation(), now);
            now += 16_666_667L;
        }
        decision = transientFloorDip.update(adaptiveObservation(34.0, 0.02, 5.0, 3.0,
                0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true), now);
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "one below-floor source sample disabled active FI");
        now += 16_666_667L;
        decision = transientFloorDip.update(adaptiveObservation(45.0, 0.02, 5.0, 3.0,
                0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true), now);
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "a one-sample floor dip remained latched after source cadence recovered");

        AdaptiveSpatialFrameInterpolationPolicy boundaryJitter =
                new AdaptiveSpatialFrameInterpolationPolicy();
        now = 11_000_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = boundaryJitter.update(adaptiveObservation(), now);
            now += 16_666_667L;
        }
        for (int frame = 0; frame < 300; frame++) {
            double sourceFps = (frame & 1) == 0 ? 34.9 : 35.8;
            decision = boundaryJitter.update(adaptiveObservation(sourceFps, 0.03, 5.0, 3.0,
                    0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true), now);
            now += 16_666_667L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "brief source-rate jitter around 35 FPS forced FI into real-only fallback");

        AdaptiveSpatialFrameInterpolationPolicy activeBelowFloor =
                new AdaptiveSpatialFrameInterpolationPolicy();
        now = 12_000_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = activeBelowFloor.update(adaptiveObservation(), now);
            now += 16_666_667L;
        }
        for (int frame = 0; frame < 90; frame++) {
            decision = activeBelowFloor.update(adaptiveObservation(34.0, 0.02, 5.0, 3.0,
                    0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true), now);
            now += 16_666_667L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY
                        && decision.reason()
                        == AdaptiveSpatialFrameInterpolationPolicy.Reason.SOURCE_BELOW_MINIMUM,
                "sustained source FPS below 35 did not force real-only fallback");
        final long floorRecoveryStepNanos = (long) (1_000_000_000.0 / 35.2);
        for (int frame = 0; frame < 45; frame++) {
            decision = activeBelowFloor.update(adaptiveObservation(35.2, 0.02, 5.0, 3.0,
                    0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true), now);
            now += floorRecoveryStepNanos;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY
                        && decision.reason()
                        == AdaptiveSpatialFrameInterpolationPolicy.Reason.SOURCE_RECOVERY_STABILIZING,
                "brief above-floor recovery re-enabled FI before its stability dwell");
        require(!activeBelowFloor.recoveryDwellElapsed(now),
                "starting a manual cap during source-floor recovery would consume its probe budget");
        now += floorRecoveryStepNanos * 8L;
        decision = activeBelowFloor.update(adaptiveObservation(34.0, 0.02, 5.0, 3.0,
                0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true), now);
        now += floorRecoveryStepNanos;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES + 16; frame++) {
            decision = activeBelowFloor.update(adaptiveObservation(35.2, 0.02, 5.0, 3.0,
                    0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true), now);
            now += floorRecoveryStepNanos;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "one noisy below-floor sample restarted recovery after the dwell had elapsed");

        AdaptiveSpatialFrameInterpolationPolicy floorOverridesOldProbation =
                new AdaptiveSpatialFrameInterpolationPolicy();
        now = 17_000_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = floorOverridesOldProbation.update(adaptiveObservation(), now);
            now += 16_666_667L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "probation-cooldown recovery case did not enter FI");
        decision = floorOverridesOldProbation.update(adaptiveObservation(), now);
        now += 16_666_667L;
        now += AdaptiveSpatialFrameInterpolationPolicy.STARTUP_GRACE_NANOSECONDS + 1L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.DISABLE_CONFIRMATION_FRAMES; frame++) {
            decision = floorOverridesOldProbation.update(adaptiveObservation(60.0, 0.02, 5.0, 3.0,
                    4, 2.0, 8, 5.0,
                    120, Double.NaN, 0.2, 0, 0, true, true, true), now);
            now += 16_666_667L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY
                        && decision.reason() == AdaptiveSpatialFrameInterpolationPolicy.Reason.PACING_UNHEALTHY,
                "test setup did not create a recent FI probation cooldown: "
                        + decision.mode() + "/" + decision.reason()
                        + " confirmations=" + decision.confirmationFrames());
        for (int frame = 0; frame < 90; frame++) {
            decision = floorOverridesOldProbation.update(adaptiveObservation(34.0, 0.02, 5.0, 3.0,
                    0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true), now);
            now += 29_411_765L;
        }
        int floorRecoveryMask = floorOverridesOldProbation.recoveryGateMask(now);
        require((floorRecoveryMask & 4) == 0 && (floorRecoveryMask & 8) != 0,
                "sustained source-floor fallback did not replace an older probation cooldown");
        for (int frame = 0; frame < 120; frame++) {
            decision = floorOverridesOldProbation.update(adaptiveObservation(35.2, 0.02, 5.0, 3.0,
                    0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true), now);
            now += floorRecoveryStepNanos;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "source-floor recovery remained blocked by the prior FI probation cooldown");

        AdaptiveSpatialFrameInterpolationPolicy prolongedFloor =
                new AdaptiveSpatialFrameInterpolationPolicy();
        now = 15_000_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = prolongedFloor.update(adaptiveObservation(), now);
            now += 16_666_667L;
        }
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.DISABLE_CONFIRMATION_FRAMES; frame++) {
            decision = prolongedFloor.update(adaptiveObservation(34.0, 0.02, 5.0, 3.0,
                    0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true), now);
            now += 22_222_222L;
        }
        for (int frame = 0; frame < 300; frame++) {
            decision = prolongedFloor.update(adaptiveObservation(34.0, 0.02, 5.0, 3.0,
                    0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true), now);
            now += 29_411_765L;
        }
        for (int frame = 0; frame < 120; frame++) {
            decision = prolongedFloor.update(adaptiveObservation(45.0, 0.02, 5.0, 3.0,
                    0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true), now);
            now += 22_222_222L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "FI did not recover promptly after a prolonged below-floor fallback");

        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES + 16; frame++) {
            decision = activeBelowFloor.update(adaptiveObservation(35.2, 0.02, 5.0, 3.0,
                    0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true), now);
            now += floorRecoveryStepNanos;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "stable source cadence above 35 FPS did not restore FI after its recovery dwell");

        AdaptiveSpatialFrameInterpolationPolicy repeatedFloor =
                new AdaptiveSpatialFrameInterpolationPolicy();
        now = 16_000_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = repeatedFloor.update(adaptiveObservation(), now);
            now += 16_666_667L;
        }
        for (int frame = 0; frame < 60; frame++) {
            decision = repeatedFloor.update(adaptiveObservation(34.0, 0.02, 5.0, 3.0,
                    0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true), now);
            now += 22_222_222L;
        }
        now += AdaptiveSpatialFrameInterpolationPolicy.SOURCE_FLOOR_RECOVERY_HOLDOFF_NANOSECONDS + 1L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = repeatedFloor.update(adaptiveObservation(45.0, 0.02, 5.0, 3.0,
                    0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true), now);
            now += 22_222_222L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "first source-floor recovery did not return to FI after stable confirmation");
        for (int frame = 0; frame < 60; frame++) {
            decision = repeatedFloor.update(adaptiveObservation(34.0, 0.02, 5.0, 3.0,
                    0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true), now);
            now += 22_222_222L;
        }
        for (int frame = 0; frame < 120; frame++) {
            decision = repeatedFloor.update(adaptiveObservation(35.2, 0.02, 5.0, 3.0,
                    0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true), now);
            now += floorRecoveryStepNanos;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "a repeated floor miss extended the source recovery dwell beyond its fixed bound");
        for (int frame = 0; frame < 50; frame++) {
            decision = repeatedFloor.update(adaptiveObservation(35.2, 0.02, 5.0, 3.0,
                    4, 2.5, 8, 2.0, 32, 0.1, 0.2, 0, 0, true, true, true), now);
            now += floorRecoveryStepNanos;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "source did not remain active after bounded repeated-floor recovery");

        AdaptiveSpatialFrameInterpolationPolicy cadenceGap =
                new AdaptiveSpatialFrameInterpolationPolicy();
        now = 14_000_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = cadenceGap.update(adaptiveObservation(), now);
            now += 16_666_667L;
        }
        AdaptiveSpatialFrameInterpolationPolicy.Observation missingCadence =
                withCadenceSamples(adaptiveObservation(45.0, 0.02, 5.0, 3.0,
                        0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true), 0);
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.DISABLE_CONFIRMATION_FRAMES; frame++) {
            decision = cadenceGap.update(missingCadence, now);
            now += 22_222_222L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY
                        && decision.reason()
                        == AdaptiveSpatialFrameInterpolationPolicy.Reason.SOURCE_CADENCE_UNSTABLE,
                "missing source cadence did not fail open to real-only");
        now += AdaptiveSpatialFrameInterpolationPolicy.MODE_HOLDOFF_NANOSECONDS + 1L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = cadenceGap.update(adaptiveObservation(45.0, 0.02, 5.0, 3.0,
                    0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true), now);
            now += 22_222_222L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "healthy source did not recover after a cadence-sample gap");

        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.DISABLE_CONFIRMATION_FRAMES; frame++) {
            decision = controller.update(adaptiveObservation(120.0, 0.02, 5.0, 3.0,
                    0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true), now);
            now += 16_666_667L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY
                        && decision.reason()
                        == AdaptiveSpatialFrameInterpolationPolicy.Reason.REAL_CADENCE_HEALTHY,
                "sustainable real 120 FPS did not take priority over generated frames");

        AdaptiveSpatialFrameInterpolationPolicy measuredCosts =
                new AdaptiveSpatialFrameInterpolationPolicy();
        AdaptiveSpatialFrameInterpolationPolicy.Observation measured = adaptiveObservation(
                60.0, 0.02, 5.0, 3.0,
                4, 3.0, 8, 2.0, 24, 0.0, 0.3, 0, 0, true, true, true
        );
        now = 2_000_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = measuredCosts.update(measured, now);
            now += 16_666_667L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "FI did not use the measured complete GPU workload when available");

        AdaptiveSpatialFrameInterpolationPolicy movingCloneProbation =
                new AdaptiveSpatialFrameInterpolationPolicy();
        AdaptiveSpatialFrameInterpolationPolicy.Observation measuredMovingSource = adaptiveObservation(
                59.5, 0.09, 9.2, 2.0,
                0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true
        );
        now = 5_000_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = movingCloneProbation.update(measuredMovingSource, now);
            now += 16_666_667L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI
                        && decision.reason()
                        == AdaptiveSpatialFrameInterpolationPolicy.Reason.SPATIAL_FI_ADMITTED,
                "measured 60-FPS Spatial workload did not enter bounded FI probation");

        AdaptiveSpatialFrameInterpolationPolicy measuredProbe =
                new AdaptiveSpatialFrameInterpolationPolicy();
        AdaptiveSpatialFrameInterpolationPolicy.Observation rendererProbe = adaptiveObservation(
                59.5, 0.09, 12.42, 2.0,
                0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true
        );
        now = 6_000_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = measuredProbe.update(rendererProbe, now);
            now += 16_666_667L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI
                        && decision.reason()
                        == AdaptiveSpatialFrameInterpolationPolicy.Reason.SPATIAL_FI_ADMITTED,
                "source-render timing prevented entry to the one-second FI measurement probation");

        AdaptiveSpatialFrameInterpolationPolicy unpairedRendererSummary =
                new AdaptiveSpatialFrameInterpolationPolicy();
        AdaptiveSpatialFrameInterpolationPolicy.Observation unpairedHighCost = adaptiveObservation(
                47.5, 0.22, 38.0, 3.0,
                0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true
        );
        now = 6_500_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = unpairedRendererSummary.update(unpairedHighCost, now);
            now += 21_052_632L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "an unpaired 38 ms renderer average vetoed a 47.5-FPS source before FI probation could measure the path");

        AdaptiveSpatialFrameInterpolationPolicy rendererProbeBoundary =
                new AdaptiveSpatialFrameInterpolationPolicy();
        AdaptiveSpatialFrameInterpolationPolicy.Observation sourceOnlyBoundary = adaptiveObservation(
                60.42, 0.09, 13.27, 2.0,
                0, 0.0, 0, 0.0, 32, 0.0, 0.2, 0, 0, true, true, true
        );
        now = 7_000_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = rendererProbeBoundary.update(sourceOnlyBoundary, now);
            now += 16_551_474L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "13.27 ms source stage at 60.42 real FPS was rejected before FI stage measurement");
        long probationStart = now - 16_551_474L;
        for (int frame = 0; frame < 60; frame++) {
            decision = rendererProbeBoundary.update(
                    sourceOnlyBoundary, probationStart + frame * 16_551_474L
            );
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "source-only measurement probation ended before its bounded cost-evidence window");
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.DISABLE_CONFIRMATION_FRAMES; frame++) {
            decision = rendererProbeBoundary.update(
                    sourceOnlyBoundary,
                    probationStart
                            + AdaptiveSpatialFrameInterpolationPolicy.GPU_COST_UNPROVEN_FALLBACK_GRACE_NANOSECONDS
                            + 1L + frame * 16_551_474L
            );
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY
                        && decision.reason() == AdaptiveSpatialFrameInterpolationPolicy.Reason.GPU_COST_UNPROVEN,
                "initial FI probation did not fail open after the bounded GPU-cost grace without a sample");

        for (double sourceFps : new double[]{40.0, 50.0, 60.0}) {
            AdaptiveSpatialFrameInterpolationPolicy timestampBoundary =
                    new AdaptiveSpatialFrameInterpolationPolicy();
            AdaptiveSpatialFrameInterpolationPolicy.Observation measuredCost = adaptiveObservation(
                    sourceFps, 0.02, 5.0, 3.0,
                    4, 3.0, 8, 0.2, 32, 0.0, 0.2, 0, 0, true, true, true
            );
            now = 8_000_000_000L;
            for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
                decision = timestampBoundary.update(measuredCost, now);
                now += (long) (1_000_000_000.0 / sourceFps);
            }
            require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                    "measured FI did not become active at source " + sourceFps);
            AdaptiveSpatialFrameInterpolationPolicy.Observation age24 = withGpuSampleAges(
                    measuredCost, 0, AdaptiveSpatialFrameInterpolationPolicy.MAX_ADAPTIVE_GPU_SAMPLE_AGE_FRAMES,
                    AdaptiveSpatialFrameInterpolationPolicy.MAX_ADAPTIVE_GPU_SAMPLE_AGE_FRAMES
            );
            decision = timestampBoundary.update(age24, now);
            require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                    "age-24 FI GPU timing was not accepted at source " + sourceFps);
            now += (long) (1_000_000_000.0 / sourceFps);
            AdaptiveSpatialFrameInterpolationPolicy.Observation age25 = withGpuSampleAges(
                    adaptiveObservation(sourceFps, 0.02, 5.0, 3.0,
                            0, 0.0, 0, 0.0, 32, 0.0, 0.2, 0, 0, true, true, true),
                    0, AdaptiveSpatialFrameInterpolationPolicy.MAX_ADAPTIVE_GPU_SAMPLE_AGE_FRAMES + 1,
                    AdaptiveSpatialFrameInterpolationPolicy.MAX_ADAPTIVE_GPU_SAMPLE_AGE_FRAMES + 1
            );
            decision = timestampBoundary.update(age25, now);
            require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                    "age-25 telemetry gap disabled previously measured FI at source " + sourceFps);
            now += (long) (1_000_000_000.0 / sourceFps);
            decision = timestampBoundary.update(measuredCost, now);
            require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                    "fresh FI timestamp did not clear the short stale interval at source " + sourceFps);
        }

        AdaptiveSpatialFrameInterpolationPolicy staleTimingRecovery =
                new AdaptiveSpatialFrameInterpolationPolicy();
        AdaptiveSpatialFrameInterpolationPolicy.Observation freshFiCost = adaptiveObservation(
                60.0, 0.02, 5.0, 3.0,
                4, 3.0, 8, 0.2, 32, 0.0, 0.2, 0, 0, true, true, true
        );
        now = 9_000_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = staleTimingRecovery.update(freshFiCost, now);
            now += 16_666_667L;
        }
        decision = staleTimingRecovery.update(freshFiCost, now);
        now += 16_666_667L;
        AdaptiveSpatialFrameInterpolationPolicy.Observation staleFiCost = withGpuSampleAges(
                adaptiveObservation(60.0, 0.02, 5.0, 3.0,
                        0, 0.0, 0, 0.0, 32, 0.0, 0.2, 0, 0, true, true, true),
                0, AdaptiveSpatialFrameInterpolationPolicy.MAX_ADAPTIVE_GPU_SAMPLE_AGE_FRAMES + 1,
                AdaptiveSpatialFrameInterpolationPolicy.MAX_ADAPTIVE_GPU_SAMPLE_AGE_FRAMES + 1
        );
        for (int frame = 0; frame < 90; frame++) {
            decision = staleTimingRecovery.update(staleFiCost, now);
            now += 16_666_667L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "brief stale FI timestamps disabled the active interpolation path");
        decision = staleTimingRecovery.update(freshFiCost, now);
        now += 16_666_667L;
        for (int frame = 0; frame < 120; frame++) {
            decision = staleTimingRecovery.update(staleFiCost, now);
            now += 16_666_667L;
        }
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.DISABLE_CONFIRMATION_FRAMES; frame++) {
            decision = staleTimingRecovery.update(staleFiCost, now);
            now += 16_666_667L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY
                        && decision.reason() == AdaptiveSpatialFrameInterpolationPolicy.Reason.GPU_COST_UNPROVEN,
                "continuously stale FI timestamps did not trigger the bounded fail-open");
        now += AdaptiveSpatialFrameInterpolationPolicy.MODE_HOLDOFF_NANOSECONDS + 1L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = staleTimingRecovery.update(freshFiCost, now);
            now += 16_666_667L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "fresh FI timestamps remained blocked by the long failure quarantine");

        AdaptiveSpatialFrameInterpolationPolicy firstTimestampPending =
                new AdaptiveSpatialFrameInterpolationPolicy();
        AdaptiveSpatialFrameInterpolationPolicy.Observation cap60WithoutFiSamples =
                adaptiveObservation(36.36, 0.08, 12.72, 3.0,
                        0, 0.0, 0, 0.0, 24, 0.25, 0.7, 0, 0, true, true, true);
        AdaptiveSpatialFrameInterpolationPolicy.Observation cap60StaleFiTimestamps = withGpuSampleAges(
                cap60WithoutFiSamples, 1,
                AdaptiveSpatialFrameInterpolationPolicy.MAX_ADAPTIVE_GPU_SAMPLE_AGE_FRAMES + 1,
                AdaptiveSpatialFrameInterpolationPolicy.MAX_ADAPTIVE_GPU_SAMPLE_AGE_FRAMES + 1
        );
        now = 10_000_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = firstTimestampPending.update(cap60WithoutFiSamples, now);
            now += 27_500_000L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "36.36-FPS renderer-only telemetry did not enter bounded FI probation");
        for (int frame = 0; frame < 54; frame++) {
            decision = firstTimestampPending.update(cap60StaleFiTimestamps, now);
            now += 27_500_000L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "a pending first FI timestamp disabled active FI before the two-second bound");
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.DISABLE_CONFIRMATION_FRAMES + 24;
                frame++) {
            decision = firstTimestampPending.update(cap60StaleFiTimestamps, now);
            now += 27_500_000L;
            if (decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY) break;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY
                        && decision.reason() == AdaptiveSpatialFrameInterpolationPolicy.Reason.GPU_COST_UNPROVEN,
                "a continuously missing first FI timestamp did not trigger its bounded fallback");
        now += AdaptiveSpatialFrameInterpolationPolicy.MODE_HOLDOFF_NANOSECONDS + 1L;
        AdaptiveSpatialFrameInterpolationPolicy.Observation cap60MeasuredFiCost = adaptiveObservation(
                36.36, 0.08, 12.72, 3.0,
                4, 3.0, 8, 0.2, 24, 0.25, 0.7, 0, 0, true, true, true
        );
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = firstTimestampPending.update(cap60MeasuredFiCost, now);
            now += 27_500_000L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "missing first FI timestamps incorrectly imposed the long failed-probation quarantine");

        AdaptiveSpatialFrameInterpolationPolicy noPacingProgress =
                new AdaptiveSpatialFrameInterpolationPolicy();
        now = 12_000_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = noPacingProgress.update(freshFiCost, now);
            now += 16_666_667L;
        }
        decision = noPacingProgress.update(freshFiCost, now);
        now += 16_666_667L;
        AdaptiveSpatialFrameInterpolationPolicy.Observation noProgressStale = withGpuSampleAges(
                adaptiveObservation(60.0, 0.02, 5.0, 3.0,
                        0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true),
                0, AdaptiveSpatialFrameInterpolationPolicy.MAX_ADAPTIVE_GPU_SAMPLE_AGE_FRAMES + 1,
                AdaptiveSpatialFrameInterpolationPolicy.MAX_ADAPTIVE_GPU_SAMPLE_AGE_FRAMES + 1
        );
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.DISABLE_CONFIRMATION_FRAMES; frame++) {
            decision = noPacingProgress.update(noProgressStale, now);
            now += 16_666_667L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY
                        && decision.reason() == AdaptiveSpatialFrameInterpolationPolicy.Reason.GPU_COST_UNPROVEN,
                "stale FI timing without on-glass progress did not fail open: " + decision);

        // The 60-FPS source may take slightly longer than its interval before
        // FI work is enabled. Admit one bounded probe if the source stage still
        // fits within 80% of the 35-FPS floor budget, then judge actual FI cost
        // against the source cadence it achieves rather than its old 60-FPS cap.
        AdaptiveSpatialFrameInterpolationPolicy boundedProbe =
                new AdaptiveSpatialFrameInterpolationPolicy();
        AdaptiveSpatialFrameInterpolationPolicy.Observation sourceAbove60Budget = adaptiveObservation(
                60.0, 0.04, 17.0, 3.0,
                0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true
        );
        now = 7_500_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = boundedProbe.update(sourceAbove60Budget, now);
            now += 16_666_667L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "17 ms source render was rejected before bounded FI cost measurement");
        long boundedProbeStartedAt = now - 16_666_667L;
        for (int frame = 0; frame < 59; frame++) {
            decision = boundedProbe.update(
                    sourceAbove60Budget, boundedProbeStartedAt + (frame + 1L) * 16_666_667L
            );
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "bounded probation fell back before its one-second measurement window");
        AdaptiveSpatialFrameInterpolationPolicy.Observation sustainableAt475 = adaptiveObservation(
                47.5, 0.02, 15.49, 3.0,
                6, 5.48, 8, 0.71, 96, 1.0 / 96.0, 0.03, 0, 0, true, true, true
        );
        long measuredAt = boundedProbeStartedAt
                + AdaptiveSpatialFrameInterpolationPolicy.STARTUP_GRACE_NANOSECONDS + 1L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.DISABLE_CONFIRMATION_FRAMES; frame++) {
            decision = boundedProbe.update(sustainableAt475, measuredAt);
            measuredAt += 21_052_632L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI
                        && decision.reason()
                        == AdaptiveSpatialFrameInterpolationPolicy.Reason.SPATIAL_FI_ADMITTED
                        && AdaptiveSpatialSourceRatePolicy.derivedOutputTarget(47.5, 120) == 95,
                "measured 47.5-FPS real + 47.5-FPS generated throughput was rejected despite clean pacing");

        AdaptiveSpatialFrameInterpolationPolicy.Observation rendererProbeMeasured = adaptiveObservation(
                59.5, 0.09, 12.42, 2.0,
                4, 3.0, 8, 2.0, 96, 0.0, 0.2, 0, 0, true, true, true
        );
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.DISABLE_CONFIRMATION_FRAMES; frame++) {
            decision = measuredProbe.update(rendererProbeMeasured, now);
            now += 16_666_667L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI
                        && decision.reason()
                        == AdaptiveSpatialFrameInterpolationPolicy.Reason.SPATIAL_FI_ADMITTED,
                "measured source and FI costs that fit the same-queue deadline were rejected");

        AdaptiveSpatialFrameInterpolationPolicy sourceQueueOverBudget =
                new AdaptiveSpatialFrameInterpolationPolicy();
        AdaptiveSpatialFrameInterpolationPolicy.Observation sourceQueueCost = adaptiveObservation(
                59.5, 0.09, 13.0, 2.0,
                4, 4.0, 8, 2.0, 32, 0.0, 0.2, 0, 0, true, true, true
        );
        decision = sourceQueueOverBudget.update(sourceQueueCost, now);
        require(decision.reason()
                        == AdaptiveSpatialFrameInterpolationPolicy.Reason.INSUFFICIENT_GPU_HEADROOM,
                "same-queue renderer plus FI cost exceeded the source deadline but was admitted");

        AdaptiveSpatialFrameInterpolationPolicy combinedMarginProbe =
                new AdaptiveSpatialFrameInterpolationPolicy();
        decision = combinedMarginProbe.update(adaptiveObservation(
                60.0, 0.02, 12.5, 2.0,
                4, 3.5, 8, 2.0, 32, 0.0, 0.2, 0, 0, true, true, true
        ), now);
        require(decision.reason() == AdaptiveSpatialFrameInterpolationPolicy.Reason.INSUFFICIENT_GPU_HEADROOM,
                "combined source and FI work must leave at least 5% of the source interval available");

        // Renderer and FI command buffers run in source queue order and share
        // the source deadline. The separate presenter queue has its own budget.
        AdaptiveSpatialFrameInterpolationPolicy rendererOverBudget =
                new AdaptiveSpatialFrameInterpolationPolicy();
        AdaptiveSpatialFrameInterpolationPolicy.Observation rendererCost = adaptiveObservation(
                60.0, 0.02, 14.0, 3.0,
                4, 3.0, 8, 2.0, 24, 0.0, 0.2, 0, 0, true, true, true
        );
        decision = rendererOverBudget.update(rendererCost, now);
        require(decision.reason()
                        == AdaptiveSpatialFrameInterpolationPolicy.Reason.INSUFFICIENT_GPU_HEADROOM,
                "renderer stage over budget was hidden by other stage timings");
        AdaptiveSpatialFrameInterpolationPolicy interpolationOverBudget =
                new AdaptiveSpatialFrameInterpolationPolicy();
        decision = interpolationOverBudget.update(adaptiveObservation(
                60.0, 0.02, 5.0, 3.0,
                4, 6.0, 8, 2.0, 24, 0.0, 0.2, 0, 0, true, true, true
        ), now);
        require(decision.reason()
                        == AdaptiveSpatialFrameInterpolationPolicy.Reason.INSUFFICIENT_GPU_HEADROOM,
                "interpolation stage over budget was admitted");
        AdaptiveSpatialFrameInterpolationPolicy outputOverBudget =
                new AdaptiveSpatialFrameInterpolationPolicy();
        decision = outputOverBudget.update(adaptiveObservation(
                60.0, 0.02, 5.0, 3.0,
                4, 3.0, 8, 3.0, 24, 0.0, 0.2, 0, 0, true, true, true
        ), now);
        require(decision.reason()
                        == AdaptiveSpatialFrameInterpolationPolicy.Reason.INSUFFICIENT_GPU_HEADROOM,
                "final output stage over budget was admitted");

        AdaptiveSpatialFrameInterpolationPolicy staleGpu =
                new AdaptiveSpatialFrameInterpolationPolicy();
        decision = staleGpu.update(adaptiveObservation(60.0, 0.02, Double.NaN, 3.0,
                0, Double.NaN, 0, Double.NaN, 0, 0.0, 0.2, 0, 0, true, true, true), now);
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY
                        && decision.reason()
                        == AdaptiveSpatialFrameInterpolationPolicy.Reason.PACING_UNPROVEN,
                "missing or stale GPU timings were treated as free headroom");

        AdaptiveSpatialFrameInterpolationPolicy invalidMissRate =
                new AdaptiveSpatialFrameInterpolationPolicy();
        decision = invalidMissRate.update(adaptiveObservation(
                60.0, 0.02, 5.0, 3.0,
                4, 3.0, 8, 2.0, 32, Double.NaN, 0.2, 0, 0, true, true, true
        ), now);
        require(decision.reason()
                        == AdaptiveSpatialFrameInterpolationPolicy.Reason.PACING_UNHEALTHY,
                "non-finite presentation pacing feedback was accepted");

        AdaptiveSpatialFrameInterpolationPolicy gpuBound =
                new AdaptiveSpatialFrameInterpolationPolicy();
        AdaptiveSpatialFrameInterpolationPolicy.Observation highGpu = adaptiveObservation(
                60.0, 0.02, 14.0, 3.0, 0, 0.0, 0, 0.0,
                0, 0.0, 0.2, 0, 0, true, true, true
        );
        boolean gpuBoundEnteredSpatial = false;
        for (int frame = 0; frame < 180; frame++) {
            decision = gpuBound.update(highGpu, now + frame * 16_666_667L);
            gpuBoundEnteredSpatial |= decision.mode()
                    == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI;
            if (gpuBoundEnteredSpatial
                    && decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY) {
                break;
            }
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY
                        && decision.reason()
                        == AdaptiveSpatialFrameInterpolationPolicy.Reason.GPU_COST_UNPROVEN,
                "FI remained admitted after the bounded window without measured GPU costs: " + decision);

        AdaptiveSpatialFrameInterpolationPolicy variableCpuAndPacing =
                new AdaptiveSpatialFrameInterpolationPolicy();
        AdaptiveSpatialFrameInterpolationPolicy.Observation aboveFloorWithOrdinaryMisses =
                adaptiveObservation(
                        52.77, 0.37, 8.15, 37.52,
                        13, 2.95, 10, 0.15, 96, 0.10, 2.51, 0, 0, true, true, true
                );
        now = 4_000_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = variableCpuAndPacing.update(aboveFloorWithOrdinaryMisses, now);
            now += 18_950_000L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI
                        && decision.reason()
                        == AdaptiveSpatialFrameInterpolationPolicy.Reason.SPATIAL_FI_ADMITTED,
                "above-floor variable source was rejected for ordinary CPU load, misses, or drawable waits");
        for (int frame = 0; frame < 60; frame++) {
            decision = variableCpuAndPacing.update(aboveFloorWithOrdinaryMisses, now);
            now += 18_950_000L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI
                        && decision.reason()
                        == AdaptiveSpatialFrameInterpolationPolicy.Reason.SPATIAL_FI_ADMITTED,
                "measured above-floor variability repeatedly switched FI off");

        AdaptiveSpatialFrameInterpolationPolicy pacingEvidenceHysteresis =
                new AdaptiveSpatialFrameInterpolationPolicy();
        AdaptiveSpatialFrameInterpolationPolicy.Observation healthyPacing = adaptiveObservation(
                54.73, 0.21, 12.62, 14.02,
                4, 2.26, 8, 0.15, 96, 0.10, 2.15,
                0, 0, true, true, true
        );
        long hysteresisNow = 5_000_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = pacingEvidenceHysteresis.update(healthyPacing, hysteresisNow);
            hysteresisNow += 18_267_000L;
        }
        for (int frame = 0; frame < 60; frame++) {
            decision = pacingEvidenceHysteresis.update(healthyPacing, hysteresisNow);
            hysteresisNow += 18_267_000L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "healthy variable-cadence FI did not remain active before the pacing-window edge");

        AdaptiveSpatialFrameInterpolationPolicy.Observation nearPacingWindowEdge = adaptiveObservation(
                54.73, 0.21, 12.62, 14.02,
                4, 2.26, 8, 0.15, 31, 0.10, 2.15,
                0, 0, true, true, true
        );
        for (int frame = 0; frame < 10; frame++) {
            decision = pacingEvidenceHysteresis.update(nearPacingWindowEdge, hysteresisNow);
            hysteresisNow += 18_267_000L;
            require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI
                            && decision.reason()
                            == AdaptiveSpatialFrameInterpolationPolicy.Reason.SPATIAL_FI_ADMITTED,
                    "one-sample rolling pacing dip disabled healthy 54-FPS FI");
        }

        AdaptiveSpatialFrameInterpolationPolicy.Observation insufficientPacing = adaptiveObservation(
                54.73, 0.21, 12.62, 14.02,
                4, 2.26, 8, 0.15, 0, 0.10, 2.15,
                0, 0, true, true, true
        );
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.DISABLE_CONFIRMATION_FRAMES; frame++) {
            decision = pacingEvidenceHysteresis.update(insufficientPacing, hysteresisNow);
            hysteresisNow += 18_267_000L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY
                        && decision.reason()
                        == AdaptiveSpatialFrameInterpolationPolicy.Reason.PACING_UNPROVEN,
                "sustained pacing evidence below the retention floor did not fail open");

        AdaptiveSpatialFrameInterpolationPolicy jittery =
                new AdaptiveSpatialFrameInterpolationPolicy();
        now = 3_500_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = jittery.update(adaptiveObservation(60.0, 0.16, 5.0, 3.0,
                    0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true), now);
            now += 16_666_667L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "16% source jitter alone prevented Spatial FI probation");
        for (int frame = 0; frame < 3; frame++) {
            decision = jittery.update(adaptiveObservation(60.0, 0.16, 5.0, 3.0,
                    0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true), now);
            now += 16_666_667L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "16% source jitter alone disabled active Spatial FI");

        AdaptiveSpatialFrameInterpolationPolicy invalidCadence =
                new AdaptiveSpatialFrameInterpolationPolicy();
        decision = invalidCadence.update(adaptiveObservation(60.0, Double.NaN, 5.0, 3.0,
                0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true), now);
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY
                        && decision.reason()
                        == AdaptiveSpatialFrameInterpolationPolicy.Reason.SOURCE_CADENCE_UNSTABLE,
                "invalid source cadence telemetry bypassed the fail-open gate");

        AdaptiveSpatialFrameInterpolationPolicy resize =
                new AdaptiveSpatialFrameInterpolationPolicy();
        now = 2_000_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = resize.update(adaptiveObservation(), now);
            now += 16_666_667L;
        }
        decision = resize.update(adaptiveObservation(60.0, 0.02, 5.0, 3.0,
                0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, false, true, true), now);
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY
                        && decision.reason()
                        == AdaptiveSpatialFrameInterpolationPolicy.Reason.HISTORY_INVALID,
                "renderer extent change did not invalidate FI history");

        AdaptiveSpatialFrameInterpolationPolicy history =
                new AdaptiveSpatialFrameInterpolationPolicy();
        now = 2_000_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = history.update(adaptiveObservation(), now);
            now += 16_666_667L;
        }
        decision = history.update(adaptiveObservation(60.0, 0.02, 5.0, 3.0,
                0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, false, true), now);
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY
                        && decision.reason() == AdaptiveSpatialFrameInterpolationPolicy.Reason.HISTORY_INVALID,
                "invalid history did not fall back to real frames");

        AdaptiveSpatialFrameInterpolationPolicy pacing =
                new AdaptiveSpatialFrameInterpolationPolicy();
        now = 2_000_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = pacing.update(adaptiveObservation(), now);
            now += 16_666_667L;
        }
        AdaptiveSpatialFrameInterpolationPolicy.Observation missed = adaptiveObservation(
                60.0, 0.02, 5.0, 3.0, 4, 3.0, 8, 2.0,
                96, 0.10, 0.2, 0, 0, true, true, true
        );
        now += AdaptiveSpatialFrameInterpolationPolicy.STARTUP_GRACE_NANOSECONDS + 1L;
        for (int frame = 0; frame < 12; frame++) {
            decision = pacing.update(missed, now);
            now += 16_666_667L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI
                        && decision.reason()
                        == AdaptiveSpatialFrameInterpolationPolicy.Reason.SPATIAL_FI_ADMITTED,
                "ordinary 10% target misses repeatedly toggled FI instead of remaining diagnostic feedback");

        AdaptiveSpatialFrameInterpolationPolicy backpressure =
                new AdaptiveSpatialFrameInterpolationPolicy();
        now = 2_000_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = backpressure.update(adaptiveObservation(), now);
            now += 16_666_667L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "queue pressure test did not enter the FI mode");
        AdaptiveSpatialFrameInterpolationPolicy.Observation pressured = adaptiveObservation(
                60.0, 0.02, 5.0, 3.0,
                0, 0.0, 0, 0.0, 0, 0.0, 0.2, 1, 0, true, true, true
        );
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.DISABLE_CONFIRMATION_FRAMES; frame++) {
            decision = backpressure.update(pressured, now);
            now += 16_666_667L;
            if (frame < AdaptiveSpatialFrameInterpolationPolicy.DISABLE_CONFIRMATION_FRAMES - 1) {
                require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                        "one or two queue drops reset FI history before hysteresis confirmation");
            }
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI
                        && decision.reason()
                        == AdaptiveSpatialFrameInterpolationPolicy.Reason.QUEUE_PRESSURE,
                "bounded queue pressure must skip the optional pair without latching the FI mode");

        AdaptiveSpatialFrameInterpolationPolicy lateGenerated =
                new AdaptiveSpatialFrameInterpolationPolicy();
        now = 2_000_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = lateGenerated.update(adaptiveObservation(), now);
            now += 16_666_667L;
        }
        AdaptiveSpatialFrameInterpolationPolicy.Observation late = adaptiveObservationWithSignals(
                adaptiveObservation(60.0, 0.02, 5.0, 3.0,
                        0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 1, true, true, true),
                1, 0, 0, 0, 0, 0, 0, 0, 0
        );
        for (int frame = 0; frame < 6; frame++) {
            decision = lateGenerated.update(late, now);
            now += 16_666_667L;
            require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                    "soft generated deadline misses disabled FI instead of dropping only the optional member");
        }

        AdaptiveSpatialFrameInterpolationPolicy.Observation healthySignalBase = adaptiveObservation();
        AdaptiveSpatialFrameInterpolationPolicy.Observation[] hardSignals = {
                adaptiveObservationWithSignals(healthySignalBase, 0, 1, 0, 0, 0, 0, 0, 0, 0),
                adaptiveObservationWithSignals(healthySignalBase, 0, 0, 0, 0, 0, 0, 0, 0, 1),
                adaptiveObservationWithSignals(healthySignalBase, 0, 0, 0, 1, 0, 0, 0, 0, 0),
                adaptiveObservationWithSignals(healthySignalBase, 0, 0, 0, 0, 1, 0, 0, 0, 0),
                adaptiveObservationWithSignals(healthySignalBase, 0, 0, 0, 0, 0, 1, 0, 0, 0),
                adaptiveObservationWithSignals(healthySignalBase, 0, 0, 0, 0, 0, 0, 1, 0, 0),
                adaptiveObservationWithSignals(healthySignalBase, 0, 0, 0, 0, 0, 0, 0, 1, 0)
        };
        AdaptiveSpatialFrameInterpolationPolicy.Reason[] hardReasons = {
                AdaptiveSpatialFrameInterpolationPolicy.Reason.PRESENTATION_FAILURE,
                AdaptiveSpatialFrameInterpolationPolicy.Reason.PRESENTATION_FAILURE,
                AdaptiveSpatialFrameInterpolationPolicy.Reason.ADMISSION_FAILURE,
                AdaptiveSpatialFrameInterpolationPolicy.Reason.GPU_FAILURE,
                AdaptiveSpatialFrameInterpolationPolicy.Reason.GPU_FAILURE,
                AdaptiveSpatialFrameInterpolationPolicy.Reason.SUBMISSION_FAILURE,
                AdaptiveSpatialFrameInterpolationPolicy.Reason.GPU_FAILURE
        };
        for (int signal = 0; signal < hardSignals.length; signal++) {
            AdaptiveSpatialFrameInterpolationPolicy failOpen = new AdaptiveSpatialFrameInterpolationPolicy();
            now = 20_000_000_000L;
            for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
                decision = failOpen.update(healthySignalBase, now);
                now += 16_666_667L;
            }
            decision = failOpen.update(hardSignals[signal], now);
            require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY
                            && decision.reason() == hardReasons[signal],
                    "typed native fault " + hardReasons[signal] + " did not fail open immediately");
            now += 2_000_000_000L;
            for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
                decision = failOpen.update(healthySignalBase, now);
                now += 16_666_667L;
            }
            require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                    "a consumed native fault delta remained latched and blocked healthy recovery");
        }

        AdaptiveSpatialFrameInterpolationPolicy recovered =
                new AdaptiveSpatialFrameInterpolationPolicy();
        now = 2_000_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = recovered.update(adaptiveObservation(), now);
            now += 16_666_667L;
        }
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.DISABLE_CONFIRMATION_FRAMES; frame++) {
            decision = recovered.update(pressured, now);
            now += 16_666_667L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI
                        && decision.reason() == AdaptiveSpatialFrameInterpolationPolicy.Reason.QUEUE_PRESSURE,
                "optional-pair queue pressure must not trigger global quarantine");
        decision = recovered.update(adaptiveObservation(), now);
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI
                        && decision.reason() == AdaptiveSpatialFrameInterpolationPolicy.Reason.SPATIAL_FI_ADMITTED,
                "healthy FI did not resume on the next source frame");

        AdaptiveSpatialFrameInterpolationPolicy thresholdOscillation =
                new AdaptiveSpatialFrameInterpolationPolicy();
        now = 2_000_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = thresholdOscillation.update(adaptiveObservation(), now);
            now += 16_666_667L;
        }
        now += AdaptiveSpatialFrameInterpolationPolicy.STARTUP_GRACE_NANOSECONDS + 1L;
        AdaptiveSpatialFrameInterpolationPolicy.Observation overThreshold = adaptiveObservation(
                60.0, 0.02, 14.0, 3.0,
                4, 3.0, 8, 2.0, 96, 0.0, 0.2, 0, 0, true, true, true
        );
        AdaptiveSpatialFrameInterpolationPolicy.Observation healthyMeasured = adaptiveObservation(
                60.0, 0.02, 5.0, 3.0,
                4, 3.0, 8, 2.0, 96, 0.0, 0.2, 0, 0, true, true, true
        );
        decision = thresholdOscillation.update(overThreshold, now);
        now += 16_666_667L;
        decision = thresholdOscillation.update(healthyMeasured, now);
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "one GPU threshold spike caused an unnecessary scaler/history reset");
        now += 16_666_667L;
        decision = thresholdOscillation.update(overThreshold, now);
        now += 16_666_667L;
        decision = thresholdOscillation.update(overThreshold, now);
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "ordinary stage-cost variation disabled active FI without pacing or queue failure");

        AdaptiveSpatialFrameInterpolationPolicy activePacingWindow =
                new AdaptiveSpatialFrameInterpolationPolicy();
        AdaptiveSpatialFrameInterpolationPolicy.Observation healthyPacingSamples = adaptiveObservation(
                60.0, 0.02, 5.0, 3.0,
                4, 3.0, 8, 2.0, 96, 0.02, 0.2, 0, 0, true, true, true
        );
        now = 23_000_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = activePacingWindow.update(healthyPacingSamples, now);
            now += 16_666_667L;
        }
        decision = activePacingWindow.update(healthyPacingSamples, now);
        now += AdaptiveSpatialFrameInterpolationPolicy.STARTUP_GRACE_NANOSECONDS + 1L;
        AdaptiveSpatialFrameInterpolationPolicy.Observation sparsePacingWindow = adaptiveObservation(
                60.0, 0.02, 5.0, 3.0,
                4, 3.0, 8, 2.0, 1, 0.02, 0.2, 0, 0, true, true, true
        );
        for (int frame = 0; frame < 8; frame++) {
            decision = activePacingWindow.update(sparsePacingWindow, now);
            now += 16_666_667L;
            require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                    "a short Java rolling-window sample dip toggled an already-active native FI session off");
        }
        AdaptiveSpatialFrameInterpolationPolicy.Observation emptyPacingWindow = adaptiveObservation(
                60.0, 0.02, 5.0, 3.0,
                4, 3.0, 8, 2.0, 0, 0.02, 0.2, 0, 0, true, true, true
        );
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.DISABLE_CONFIRMATION_FRAMES; frame++) {
            decision = activePacingWindow.update(emptyPacingWindow, now);
            now += 16_666_667L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY
                        && decision.reason() == AdaptiveSpatialFrameInterpolationPolicy.Reason.PACING_UNPROVEN,
                "sustained pacing evidence below the active floor did not fail open");

        AdaptiveSpatialFrameInterpolationPolicy stalePacingPlan =
                new AdaptiveSpatialFrameInterpolationPolicy();
        now = 2_000_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            decision = stalePacingPlan.update(adaptiveObservation(), now);
            now += 16_666_667L;
        }
        AdaptiveSpatialFrameInterpolationPolicy.Observation stalePlan =
                adaptiveObservationWithSignals(firstTicketWithProgress, 0, 0, 1, 0, 0, 0, 0, 0, 0);
        for (int frame = 0; frame < 6; frame++) {
            decision = stalePacingPlan.update(stalePlan, now);
            now += 16_666_667L;
        }
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "a stale optional presentation plan disabled FI instead of local cadence re-prime");
        decision = stalePacingPlan.update(
                adaptiveObservationWithSignals(firstTicketWithProgress, 0, 0, 1, 0, 0, 1, 0, 0, 0),
                now
        );
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY
                        && decision.reason() == AdaptiveSpatialFrameInterpolationPolicy.Reason.GPU_FAILURE,
                "soft stale-plan telemetry masked a genuine FI GPU failure");

        AdaptiveSpatialFrameInterpolationPolicy modeChange =
                new AdaptiveSpatialFrameInterpolationPolicy();
        decision = modeChange.update(adaptiveObservation(60.0, 0.02, 5.0, 3.0,
                0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, false), now);
        require(decision.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY
                        && decision.reason()
                        == AdaptiveSpatialFrameInterpolationPolicy.Reason.USER_DISABLED,
                "mode change did not reset the adaptive FI decision");
    }

    private static void testFixedDisplayCadenceWait() {
        testIntentionalCadenceWait(
                FrameInterpolationRuntimeStatus.Reason.WAITING_FOR_FIXED_DISPLAY_CADENCE,
                AdaptiveSpatialFrameInterpolationPolicy.Reason.WAITING_FOR_FIXED_DISPLAY_CADENCE,
                false
        );
        testIntentionalCadenceWait(
                FrameInterpolationRuntimeStatus.Reason.WAITING_FOR_STEADY_SOURCE_CADENCE,
                AdaptiveSpatialFrameInterpolationPolicy.Reason.WAITING_FOR_STEADY_SOURCE_CADENCE,
                true
        );
    }

    private static void testIntentionalCadenceWait(
            final FrameInterpolationRuntimeStatus.Reason nativeWaitReason,
            final AdaptiveSpatialFrameInterpolationPolicy.Reason waitReason,
            final boolean allowSteadyThirty
    ) {
        var policy = new AdaptiveSpatialFrameInterpolationPolicy();
        long now = 2_000_000_000L;
        double sourceFps = allowSteadyThirty ? 30.0 : 60.0;
        var ordinary = adaptiveObservation(sourceFps, 0.02, 10.0, 5.0, 4, 2.0,
                8, 0.14, 32, 0.0, 0.03, 0L, 0L, true, true, true);
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            policy.update(ordinary, true, allowSteadyThirty, now);
            now += 16_666_667L;
        }
        policy.update(ordinary, true, allowSteadyThirty, now);
        now += 600_000_000L;
        var waiting = new FrameInterpolationRuntimeStatus(
                FrameInterpolationRuntimeStatus.State.WARMING, nativeWaitReason, 1L, 0L
        );
        policy.observeNativeCadenceStatus(waiting, now);
        var unmatched = adaptiveObservation(allowSteadyThirty ? 30.0 : 56.75,
                0.10, 13.83, 5.88, 0, Double.NaN,
                8, 0.14, 0, 0.0, 0.03, 0L, 0L, true, true, true);
        for (int second = 0; second < 10; second++) {
            var result = policy.update(unmatched, true, allowSteadyThirty, now);
            require(result.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI
                            && result.reason() == waitReason,
                    "expected absent FI timings recycled the coordinator");
            now += 1_000_000_000L;
        }
        var measuring = new FrameInterpolationRuntimeStatus(
                FrameInterpolationRuntimeStatus.State.WARMING,
                FrameInterpolationRuntimeStatus.Reason.MEASURING_ON_GLASS, 1L, 0L
        );
        policy.observeNativeCadenceStatus(measuring, now);
        require(policy.update(ordinary, true, allowSteadyThirty, now).reason()
                        == AdaptiveSpatialFrameInterpolationPolicy.Reason.SPATIAL_FI_ADMITTED,
                "a newly matched cadence could not resume FI in the same coordinator");

        // After a second mismatch, the originally elapsed 600 ms still
        // counts. Intermittent legality must not reset a failed probe.
        policy.observeNativeCadenceStatus(waiting, now);
        now += 2_000_000_000L;
        policy.observeNativeCadenceStatus(measuring, now);
        var noShownPacing = adaptiveObservation(sourceFps, 0.02, 10.0, 5.0, 4, 2.0,
                8, 0.14, 0, 0.0, 0.03, 0L, 0L, true, true, true);
        now += 450_000_000L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.DISABLE_CONFIRMATION_FRAMES; frame++) {
            policy.update(noShownPacing, true, allowSteadyThirty, now);
            now += 16_666_667L;
        }
        require(policy.currentDecision().mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY
                        && policy.currentDecision().reason() == AdaptiveSpatialFrameInterpolationPolicy.Reason.PACING_UNPROVEN,
                "repeated cadence waits reset the physical-pacing probation budget");

        now += AdaptiveSpatialFrameInterpolationPolicy.MODE_HOLDOFF_NANOSECONDS;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            policy.update(ordinary, true, allowSteadyThirty, now);
            now += 16_666_667L;
        }
        require(policy.currentMode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "a genuine failed probe prevented later admission with a healthy source");
        policy.observeNativeCadenceStatus(waiting, now);
        var gpuFault = adaptiveObservationWithSignals(ordinary, 0, 0, 0, 0, 0, 1, 0, 0, 0);
        var result = policy.update(gpuFault, true, allowSteadyThirty, now);
        require(result.mode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY
                        && result.reason() == AdaptiveSpatialFrameInterpolationPolicy.Reason.GPU_FAILURE,
                "a cadence wait masked a typed GPU failure");

        var admitted = AdaptiveSpatialFrameInterpolationPolicy.Reason.SPATIAL_FI_ADMITTED;
        require(waitReason.reportsImmediateAdmissionChangeFrom(null)
                        && !waitReason.reportsImmediateAdmissionChangeFrom(admitted)
                        && !admitted.reportsImmediateAdmissionChangeFrom(waitReason)
                        && AdaptiveSpatialFrameInterpolationPolicy.Reason.PACING_UNPROVEN
                                .reportsImmediateAdmissionChangeFrom(waitReason)
                        && AdaptiveSpatialFrameInterpolationPolicy.Reason.GPU_FAILURE
                                .reportsImmediateAdmissionChangeFrom(waitReason),
                "FI admission logging suppressed a failure or flooded on expected cadence changes");
    }

    private static void testAdaptiveSpatialSourceRatePolicy() {
        for (double sourceFps : new double[]{60.0, 55.0, 45.0, 35.0}) {
            AdaptiveSpatialSourceRatePolicy policy = new AdaptiveSpatialSourceRatePolicy();
            int userCap = (int) sourceFps;
            AdaptiveSpatialSourceRatePolicy.Decision decision = policy.update(
                    sourceRateObservation(sourceFps, userCap, true, true, false),
                    1_000_000_000L);
            require(decision.targetOutputHz() == Math.round(sourceFps * 2.0)
                            && decision.allowFrameInterpolation()
                            && !decision.sourceLimitActive()
                            && decision.phase() == AdaptiveSpatialSourceRatePolicy.Phase.REAL_ONLY,
                    "stable " + sourceFps + "-FPS source did not map to uncapped 2x output");
            require(FrameInterpolationCompatibilityProfile.applySourceLimit(userCap, true) == userCap,
                    "adaptive FI changed the user's " + userCap + "-FPS source cap");
        }
        AdaptiveSpatialSourceRatePolicy policy = new AdaptiveSpatialSourceRatePolicy();
        AdaptiveSpatialSourceRatePolicy.Decision below = policy.update(
                sourceRateObservation(34.99, 40, true, true, false), 2_000_000_000L);
        require(!below.allowFrameInterpolation()
                        && below.reason() == AdaptiveSpatialSourceRatePolicy.Reason.SOURCE_BELOW_MINIMUM
                        && !below.sourceLimitActive(),
                "source cadence below 35 FPS did not fail open without modifying the user cap");
        AdaptiveSpatialSourceRatePolicy.Decision recovered = policy.update(
                sourceRateObservation(45.0, 45, true, true, false), 2_100_000_000L);
        require(recovered.allowFrameInterpolation() && recovered.targetOutputHz() == 90,
                "stable cadence recovery did not rederive 2x target");
        AdaptiveSpatialSourceRatePolicy.Decision jittered = policy.update(
                new AdaptiveSpatialSourceRatePolicy.Observation(
                        true, true, true, 120, 120, 45,
                        45.0, 0.16, 32, 5.5, 8, 1, 5.0,
                        true, true, true, false),
                2_200_000_000L);
        require(jittered.allowFrameInterpolation()
                        && jittered.reason() == AdaptiveSpatialSourceRatePolicy.Reason.FI_SERVICE,
                "16% source jitter alone blocked Spatial FI admission");
        AdaptiveSpatialSourceRatePolicy.Decision invalidJitter = policy.update(
                new AdaptiveSpatialSourceRatePolicy.Observation(
                        true, true, true, 120, 120, 45,
                        45.0, Double.NaN, 32, 5.5, 8, 1, 5.0,
                        true, true, true, false),
                2_300_000_000L);
        require(!invalidJitter.allowFrameInterpolation()
                        && invalidJitter.reason() == AdaptiveSpatialSourceRatePolicy.Reason.SOURCE_CADENCE_UNSTABLE,
                "invalid source cadence telemetry bypassed the fail-open gate");
    }

    private static AdaptiveSpatialSourceRatePolicy.Decision beginAutomaticPreparation(
            final AdaptiveSpatialSourceRatePolicy policy,
            final long firstFrameNanos,
            final double sourceFps
    ) {
        return beginAutomaticPreparation(policy, firstFrameNanos, sourceFps, 144);
    }

    private static AdaptiveSpatialSourceRatePolicy.Decision beginAutomaticPreparation(
            final AdaptiveSpatialSourceRatePolicy policy,
            final long firstFrameNanos,
            final double sourceFps,
            final int userFrameLimit
    ) {
        AdaptiveSpatialSourceRatePolicy.Decision decision = null;
        long now = firstFrameNanos;
        for (int frame = 0; frame < AdaptiveSpatialSourceRatePolicy.QUALIFYING_CADENCE_FRAMES; frame++) {
            decision = policy.update(sourceRateObservation(sourceFps, userFrameLimit, true, true, false), now);
            now += 16_666_667L;
        }
        return decision;
    }

    private static AdaptiveSpatialSourceRatePolicy.Observation sourceRateObservation(
            final double sourceFps,
            final int userFrameLimit,
            final boolean drsAtFloor,
            final boolean historyValid,
            final boolean fiCandidateActive
    ) {
        return sourceRateObservation(sourceFps, userFrameLimit, drsAtFloor, historyValid,
                fiCandidateActive, 5.5, 5.0, true, true);
    }

    private static AdaptiveSpatialSourceRatePolicy.Observation sourceRateObservation(
            final double sourceFps,
            final int userFrameLimit,
            final boolean drsAtFloor,
            final boolean historyValid,
            final boolean fiCandidateActive,
            final double rendererGpuMs,
            final double cpuFrameMs,
            final boolean requested,
            final boolean supported
    ) {
        return new AdaptiveSpatialSourceRatePolicy.Observation(
                requested,
                supported,
                true,
                120,
                120,
                userFrameLimit,
                sourceFps,
                0.02,
                32,
                rendererGpuMs,
                8,
                1,
                cpuFrameMs,
                drsAtFloor,
                true,
                historyValid,
                fiCandidateActive
        );
    }

    private static AdaptiveSpatialSourceRatePolicy.Observation sourceRateObservationAtTarget(
            final double sourceFps,
            final int userFrameLimit,
            final boolean drsAtFloor,
            final boolean historyValid,
            final boolean fiCandidateActive,
            final int displayRefreshHz,
            final int requestedOutputHz
    ) {
        return new AdaptiveSpatialSourceRatePolicy.Observation(
                true, true, true, displayRefreshHz, requestedOutputHz, userFrameLimit,
                sourceFps, 0.02, 32, 5.5, 8, 1, 5.0, drsAtFloor,
                true, historyValid, fiCandidateActive
        );
    }

    private static void testManualFiRetainsCoordinatorWhileCadenceRewarms() {
        var manual = new AdaptiveSpatialFrameInterpolationPolicy();
        var unleased = new AdaptiveSpatialFrameInterpolationPolicy();
        var valid = adaptiveObservation();
        var noCadence = withCadenceSamples(adaptiveObservation(Double.NaN, Double.NaN, 5.0, 3.0,
                4, 1.5, 8, 0.2, 45, 0.18, 2.0, 0, 0, true, true, true), 0);
        long now = 2_000_000_000L;
        long frameInterval = 16_666_667L;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES;
                frame++, now += frameInterval) {
            manual.update(valid, true, false, true, now);
            unleased.update(valid, true, false, false, now);
        }
        require(manual.currentMode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI
                        && unleased.currentMode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.SPATIAL_FI,
                "both controls must start with an admitted coordinator");
        now += 350_000_000L;
        var gap = manual.update(noCadence, true, false, true, now);
        unleased.update(noCadence, true, false, false, now);
        require(gap.frameInterpolationEnabled()
                        && gap.reason() == AdaptiveSpatialFrameInterpolationPolicy.Reason.SOURCE_CADENCE_UNSTABLE,
                "manual FI must retain its presenter when Java has no cadence target after a stall");
        for (int samples = 1; samples < 8; samples++) {
            now += frameInterval;
            var rewarming = withCadenceSamples(valid, samples);
            require(manual.update(rewarming, true, false, true, now).frameInterpolationEnabled(),
                    "filling the manual cadence estimator tore down the coordinator");
            unleased.update(rewarming, true, false, false, now);
        }
        require(unleased.currentMode() == AdaptiveSpatialFrameInterpolationPolicy.Mode.REAL_ONLY,
                "automatic or expired leases must retain the existing failure debounce");
        var recovered = manual.update(valid, true, false, true, now + frameInterval);
        require(recovered.reason() == AdaptiveSpatialFrameInterpolationPolicy.Reason.SPATIAL_FI_ADMITTED,
                "manual pacing did not resume when Java cadence became valid");

        var failedReal = adaptiveObservationWithSignals(noCadence, 0, 0, 0, 0, 0, 0, 0, 0, 1);
        var presentationFailure = manual.update(failedReal, true, false, true, now + 2 * frameInterval);
        require(!presentationFailure.frameInterpolationEnabled()
                        && presentationFailure.reason() == AdaptiveSpatialFrameInterpolationPolicy.Reason.PRESENTATION_FAILURE,
                "manual cadence recovery bypassed a mandatory real presentation failure");
    }

    private static AdaptiveSpatialFrameInterpolationPolicy.Observation adaptiveObservation() {
        return adaptiveObservation(60.0, 0.02, 5.0, 3.0,
                0, 0.0, 0, 0.0, 0, 0.0, 0.2, 0, 0, true, true, true);
    }

    private static AdaptiveSpatialFrameInterpolationPolicy.Observation adaptiveObservation(
            final double sourceFps,
            final double sourceJitter,
            final double rendererGpuMs,
            final double cpuFrameMs,
            final int interpolationGpuSamples,
            final double interpolationGpuMs,
            final int presentationGpuSamples,
            final double presentationGpuMs,
            final int onGlassSamples,
            final double missRatio,
            final double drawableWaitMs,
            final long backpressureDrops,
            final long lateGeneratedDrops,
            final boolean generationStable,
            final boolean historyValid,
            final boolean requested
    ) {
        return new AdaptiveSpatialFrameInterpolationPolicy.Observation(
                requested, true, true, 120,
                sourceFps, sourceJitter, 20,
                rendererGpuMs, 1,
                interpolationGpuMs, interpolationGpuSamples,
                presentationGpuMs, presentationGpuSamples,
                cpuFrameMs, drawableWaitMs, missRatio, onGlassSamples,
                backpressureDrops,
                0, 0, 0, 0, 0, 0, 0, 0, 0,
                generationStable, historyValid, true, 0, 0, 0
        );
    }

    private static AdaptiveSpatialFrameInterpolationPolicy.Observation adaptiveObservationWithSignals(
            final AdaptiveSpatialFrameInterpolationPolicy.Observation base,
            final long generatedDeadlineMisses,
            final long generatedPresentationFailures,
            final long productionStalePlanFailures,
            final long productionAdmissionFailures,
            final long generatedPresenterGpuFailures,
            final long interpolationGpuFailures,
            final long productionSetupFailures,
            final long sourceProducerGpuFailures,
            final long mandatoryRealPresentationFailures
    ) {
        return new AdaptiveSpatialFrameInterpolationPolicy.Observation(
                base.requested(), base.supported(), base.displaySyncEnabled(), base.displayRefreshHz(),
                base.sourceFramesPerSecond(), base.sourceJitterRatio(), base.sourceCadenceSamples(),
                base.rendererGpuMilliseconds(), base.rendererGpuSamples(),
                base.interpolationGpuMilliseconds(), base.interpolationGpuSamples(),
                base.presentationGpuMilliseconds(), base.presentationGpuSamples(),
                base.cpuFrameMilliseconds(), base.meanDrawableWaitMilliseconds(),
                base.presentationMissRatio(), base.onGlassIntervalSamples(), base.backpressureDrops(),
                generatedDeadlineMisses, generatedPresentationFailures, productionStalePlanFailures,
                productionAdmissionFailures, generatedPresenterGpuFailures, interpolationGpuFailures,
                productionSetupFailures, sourceProducerGpuFailures, mandatoryRealPresentationFailures,
                base.rendererGenerationStable(), base.historyValid(), base.sourceTicketReady(),
                base.rendererGpuSampleAgeFrames(), base.interpolationGpuSampleAgeFrames(),
                base.presentationGpuSampleAgeFrames()
        );
    }

    private static AdaptiveSpatialFrameInterpolationPolicy.Observation withCadenceSamples(
            final AdaptiveSpatialFrameInterpolationPolicy.Observation base,
            final int cadenceSamples
    ) {
        return new AdaptiveSpatialFrameInterpolationPolicy.Observation(
                base.requested(), base.supported(), base.displaySyncEnabled(), base.displayRefreshHz(),
                base.sourceFramesPerSecond(), base.sourceJitterRatio(), cadenceSamples,
                base.rendererGpuMilliseconds(), base.rendererGpuSamples(),
                base.interpolationGpuMilliseconds(), base.interpolationGpuSamples(),
                base.presentationGpuMilliseconds(), base.presentationGpuSamples(),
                base.cpuFrameMilliseconds(), base.meanDrawableWaitMilliseconds(),
                base.presentationMissRatio(), base.onGlassIntervalSamples(), base.backpressureDrops(),
                base.generatedDeadlineMisses(), base.generatedPresentationFailures(),
                base.productionStalePlanFailures(), base.productionAdmissionFailures(),
                base.generatedPresenterGpuFailures(), base.interpolationGpuFailures(),
                base.productionSetupFailures(), base.sourceProducerGpuFailures(),
                base.mandatoryRealPresentationFailures(), base.rendererGenerationStable(),
                base.historyValid(), base.sourceTicketReady(), base.rendererGpuSampleAgeFrames(),
                base.interpolationGpuSampleAgeFrames(), base.presentationGpuSampleAgeFrames()
        );
    }

    private static AdaptiveSpatialFrameInterpolationPolicy.Observation withSourceTicketReady(
            final AdaptiveSpatialFrameInterpolationPolicy.Observation base,
            final boolean sourceTicketReady
    ) {
        return new AdaptiveSpatialFrameInterpolationPolicy.Observation(
                base.requested(), base.supported(), base.displaySyncEnabled(), base.displayRefreshHz(),
                base.sourceFramesPerSecond(), base.sourceJitterRatio(), base.sourceCadenceSamples(),
                base.rendererGpuMilliseconds(), base.rendererGpuSamples(),
                base.interpolationGpuMilliseconds(), base.interpolationGpuSamples(),
                base.presentationGpuMilliseconds(), base.presentationGpuSamples(),
                base.cpuFrameMilliseconds(), base.meanDrawableWaitMilliseconds(),
                base.presentationMissRatio(), base.onGlassIntervalSamples(), base.backpressureDrops(),
                base.generatedDeadlineMisses(), base.generatedPresentationFailures(),
                base.productionStalePlanFailures(), base.productionAdmissionFailures(),
                base.generatedPresenterGpuFailures(), base.interpolationGpuFailures(),
                base.productionSetupFailures(), base.sourceProducerGpuFailures(),
                base.mandatoryRealPresentationFailures(), base.rendererGenerationStable(),
                base.historyValid(), sourceTicketReady,
                base.rendererGpuSampleAgeFrames(), base.interpolationGpuSampleAgeFrames(),
                base.presentationGpuSampleAgeFrames()
        );
    }

    private static AdaptiveSpatialFrameInterpolationPolicy.Observation withGpuSampleAges(
            final AdaptiveSpatialFrameInterpolationPolicy.Observation base,
            final int rendererAgeFrames,
            final int interpolationAgeFrames,
            final int presentationAgeFrames
    ) {
        return new AdaptiveSpatialFrameInterpolationPolicy.Observation(
                base.requested(), base.supported(), base.displaySyncEnabled(), base.displayRefreshHz(),
                base.sourceFramesPerSecond(), base.sourceJitterRatio(), base.sourceCadenceSamples(),
                base.rendererGpuMilliseconds(), base.rendererGpuSamples(),
                base.interpolationGpuMilliseconds(), base.interpolationGpuSamples(),
                base.presentationGpuMilliseconds(), base.presentationGpuSamples(),
                base.cpuFrameMilliseconds(), base.meanDrawableWaitMilliseconds(),
                base.presentationMissRatio(), base.onGlassIntervalSamples(), base.backpressureDrops(),
                base.generatedDeadlineMisses(), base.generatedPresentationFailures(),
                base.productionStalePlanFailures(), base.productionAdmissionFailures(),
                base.generatedPresenterGpuFailures(), base.interpolationGpuFailures(),
                base.productionSetupFailures(), base.sourceProducerGpuFailures(),
                base.mandatoryRealPresentationFailures(), base.rendererGenerationStable(),
                base.historyValid(), base.sourceTicketReady(), rendererAgeFrames,
                interpolationAgeFrames, presentationAgeFrames
        );
    }

    private static FrameSynthesisContract.Request validRequest(final MetalExecutorKind executor) {
        FrameSynthesisContract.RenderedFrame previous = frame(
                1L, temporalContract(),
                Optional.of(texture("previous-depth", FrameSynthesisContract.TextureRole.DEPTH, RENDER_EXTENT)),
                Optional.of(texture("previous-motion", FrameSynthesisContract.TextureRole.MOTION, RENDER_EXTENT)),
                Optional.of(texture("previous-reactive", FrameSynthesisContract.TextureRole.REACTIVE_MASK,
                        RENDER_EXTENT)),
                Optional.of(texture("previous-ui", FrameSynthesisContract.TextureRole.SDR_UI, DISPLAY_EXTENT)),
                false, Set.of());
        FrameSynthesisContract.RenderedFrame current = frame(
                2L, temporalContract(),
                Optional.of(texture("current-depth", FrameSynthesisContract.TextureRole.DEPTH, RENDER_EXTENT)),
                Optional.of(texture("current-motion", FrameSynthesisContract.TextureRole.MOTION, RENDER_EXTENT)),
                Optional.of(texture("current-reactive", FrameSynthesisContract.TextureRole.REACTIVE_MASK,
                        RENDER_EXTENT)),
                Optional.of(texture("current-ui", FrameSynthesisContract.TextureRole.SDR_UI, DISPLAY_EXTENT)),
                false, Set.of());
        // Generated N-1/2 presentation ID (9L) precedes real N presentation ID (10L)
        FrameSynthesisContract.PresentationIntent generated = new FrameSynthesisContract.PresentationIntent(
                9L, FrameSynthesisContract.PresentationKind.GENERATED_FRAME, 2L, 90L, "drawable-owner");
        FrameSynthesisContract.PresentationIntent real = new FrameSynthesisContract.PresentationIntent(
                10L, FrameSynthesisContract.PresentationKind.REAL_FRAME, 2L, 100L, "drawable-owner");
        Set<String> retained = new HashSet<>(current.resourceIds());
        retained.addAll(previous.resourceIds());
        MetalCapabilities capabilities = MetalCapabilities.of(
                MetalCapabilities.Feature.METAL3_BASE,
                MetalCapabilities.Feature.METAL4_CORE,
                MetalCapabilities.Feature.METALFX_TEMPORAL,
                MetalCapabilities.Feature.METALFX_FRAME_INTERPOLATION
        );
        return new FrameSynthesisContract.Request(
                current,
                Optional.of(previous),
                real,
                Optional.of(generated),
                new FrameSynthesisContract.DisplayCadence(60.0, 60.0, 120.0),
                FrameSynthesisContract.DrawableOwnership.preparation("drawable-owner", 2),
                new FrameSynthesisContract.InFlightGenerationOwnership(7L, 9L, 10L, retained),
                capabilities,
                executor
        );
    }

    private static FrameSynthesisContract.Request copy(
            final FrameSynthesisContract.Request source,
            final FrameSynthesisContract.RenderedFrame current,
            final Optional<FrameSynthesisContract.RenderedFrame> previous,
            final Optional<FrameSynthesisContract.PresentationIntent> generated,
            final FrameSynthesisContract.DrawableOwnership drawable,
            final FrameSynthesisContract.InFlightGenerationOwnership ownership
    ) {
        return new FrameSynthesisContract.Request(
                current, previous, source.realPresentation(), generated, source.cadence(), drawable,
                ownership, source.capabilities(), source.executor());
    }

    private static FrameSynthesisContract.RenderedFrame frame(
            final long frameId,
            final FrameContract contract,
            final Optional<FrameSynthesisContract.TextureInput> depth,
            final Optional<FrameSynthesisContract.TextureInput> motion,
            final Optional<FrameSynthesisContract.TextureInput> reactive,
            final Optional<FrameSynthesisContract.TextureInput> ui,
            final boolean worldContainsUi,
            final Set<FrameSynthesisContract.Discontinuity> discontinuities
    ) {
        FrameState.Transforms transforms = FrameState.Transforms.identity();
        FrameState state = new FrameState(
                contract,
                frameId,
                7L,
                8L,
                2L,
                3L,
                4L,
                RenderContractMode.LEGACY,
                LightingModel.VANILLA,
                DisplayOutputMode.HDR,
                transforms,
                transforms,
                RENDER_EXTENT,
                DISPLAY_EXTENT,
                1.0,
                1.0,
                FrameState.JitterOffset.ZERO,
                Set.of()
        );
        return new FrameSynthesisContract.RenderedFrame(
                state,
                9L,
                texture("frame-" + frameId + "-world", FrameSynthesisContract.TextureRole.WORLD_COLOR,
                        DISPLAY_EXTENT),
                depth,
                motion,
                reactive,
                ui,
                worldContainsUi,
                discontinuities
        );
    }

    private static FrameState stateWithGenerationAndModes(
            final FrameState source,
            final long lightingGeneration,
            final long outputGeneration,
            final RenderContractMode lightingMode,
            final DisplayOutputMode outputMode
    ) {
        return new FrameState(
                source.contract(),
                source.frameId(),
                source.rendererGenerationId(),
                source.historyGeneration(),
                source.renderContractGenerationId(),
                lightingGeneration,
                outputGeneration,
                lightingMode,
                source.lightingModel(),
                outputMode,
                source.currentTransforms(),
                source.previousTransforms(),
                source.renderExtent(),
                source.displayExtent(),
                source.exposure(),
                source.preExposure(),
                source.jitterOffset(),
                Set.of()
        );
    }

    private static FrameSynthesisContract.RenderedFrame frameWithState(
            final FrameSynthesisContract.RenderedFrame source,
            final FrameState state
    ) {
        return new FrameSynthesisContract.RenderedFrame(
                state,
                source.inFlightGeneration(),
                source.worldColor(),
                source.depth(),
                source.motion(),
                source.reactiveMask(),
                source.sdrUi(),
                source.worldColorContainsUi(),
                source.discontinuities()
        );
    }

    private static FrameSynthesisContract.TextureInput texture(
            final String id,
            final FrameSynthesisContract.TextureRole role,
            final FrameState.Extent extent
    ) {
        String format = switch (role) {
            case WORLD_COLOR -> "rgba16_float";
            case DEPTH -> "depth32_float";
            case MOTION -> "rg16_float";
            case REACTIVE_MASK, SDR_UI -> "r8_unorm";
        };
        return new FrameSynthesisContract.TextureInput(id, role, format, extent, 7L);
    }

    private static FrameContract temporalContract() {
        return new FrameContract(
                FrameContract.CURRENT_VERSION,
                new FrameContract.MotionVectorContract(
                        FrameContract.MotionVectorAvailability.AVAILABLE,
                        FrameContract.MotionVectorDelta.PREVIOUS_NDC_MINUS_CURRENT_NDC,
                        FrameContract.MotionVectorUnits.RENDER_PIXELS,
                        FrameContract.HorizontalAxis.POSITIVE_RIGHT,
                        FrameContract.VerticalAxis.POSITIVE_DOWN
                ),
                new FrameContract.DepthContract(FrameContract.DepthRange.ZERO_TO_ONE, true),
                FrameContract.ReactiveMaskAvailability.AVAILABLE,
                FrameContract.UiComposition.SEPARATE_SDR_TEXTURE
        );
    }

    private static void expectUnsupported(final Runnable action) {
        try {
            action.run();
            throw new AssertionError("Expected UnsupportedOperationException");
        } catch (UnsupportedOperationException expected) {
            // Expected.
        }
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
