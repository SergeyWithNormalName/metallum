package com.metallum.client.renderer.interpolation;

import com.metallum.client.renderer.MetalCapabilities;
import com.metallum.client.renderer.RendererConfig;
import com.metallum.client.renderer.temporal.FrameSynthesisContract;

import java.util.Objects;
import java.util.Set;

/** Pure, executor-neutral policy evaluator for Apple MetalFX Frame Interpolation. */
public final class FrameInterpolationPolicy {
    public enum UpstreamMode {
        FIXED_TEMPORAL,
        SPATIAL,
        NATIVE,
        DYNAMIC_TEMPORAL
    }

    public enum EligibilityReason {
        ELIGIBLE_FIXED_TEMPORAL,
        ELIGIBLE_DYNAMIC_TEMPORAL,
        ELIGIBLE_SPATIAL,
        USER_REQUEST_DISABLED,
        FEATURE_UNSUPPORTED,
        DISPLAY_SYNC_DISABLED,
        REFRESH_RATE_UNSATISFIED,
        CADENCE_OUT_OF_BOUNDS,
        UNSUPPORTED_UPSTREAM_MODE,
        SPATIAL_PROFILE_UNSUPPORTED,
        HISTORY_DISCONTINUITY
    }

    public enum EffectiveReason {
        ADMITTED_FIXED_TEMPORAL,
        ADMITTED_DYNAMIC_TEMPORAL,
        ADMITTED_SPATIAL,
        NATIVE_PROFILE_UNVALIDATED,
        WORKSPACE_VALIDATION_REQUIRED,
        NOT_PROFILE_ELIGIBLE
    }

    public record Evaluation(
            boolean requested,
            boolean profileEligible,
            boolean effectiveAdmitted,
            EligibilityReason eligibilityReason,
            EffectiveReason effectiveReason
    ) {
        public Evaluation {
            Objects.requireNonNull(eligibilityReason, "eligibilityReason");
            Objects.requireNonNull(effectiveReason, "effectiveReason");
        }

        public boolean canAttemptWorkspace() {
            return effectiveAdmitted || effectiveReason == EffectiveReason.WORKSPACE_VALIDATION_REQUIRED;
        }
    }

    private FrameInterpolationPolicy() {
    }

    public static Evaluation evaluate(
            final RendererConfig config,
            final MetalCapabilities capabilities,
            final UpstreamMode upstreamMode,
            final boolean displaySyncEnabled,
            final double renderFps,
            final Set<FrameSynthesisContract.Discontinuity> discontinuities
    ) {
        return evaluate(
                config, capabilities, upstreamMode, displaySyncEnabled,
                capabilities.displayCapabilities().maximumFramesPerSecond(), renderFps, discontinuities
        );
    }

    public static Evaluation evaluate(
            final RendererConfig config,
            final MetalCapabilities capabilities,
            final UpstreamMode upstreamMode,
            final boolean displaySyncEnabled,
            final int actualDisplayRefreshHz,
            final double renderFps,
            final Set<FrameSynthesisContract.Discontinuity> discontinuities
    ) {
        return evaluate(config, capabilities, upstreamMode, displaySyncEnabled, actualDisplayRefreshHz,
                renderFps, discontinuities, false);
    }

    /** Gameplay gets its cadence from the presenter's live stream, including fixed 60 Hz. */
    public static Evaluation evaluateGameplayWorkspace(
            final RendererConfig config, final MetalCapabilities capabilities, final UpstreamMode upstreamMode,
            final boolean displaySyncEnabled, final int displayRefreshHz
    ) {
        return evaluate(config, capabilities, upstreamMode, displaySyncEnabled, displayRefreshHz,
                0.0, Set.of(), true);
    }

    private static Evaluation evaluate(
            final RendererConfig config, final MetalCapabilities capabilities, final UpstreamMode upstreamMode,
            final boolean displaySyncEnabled, final int actualDisplayRefreshHz, final double renderFps,
            final Set<FrameSynthesisContract.Discontinuity> discontinuities, final boolean liveCadence
    ) {
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(capabilities, "capabilities");
        Objects.requireNonNull(upstreamMode, "upstreamMode");
        Objects.requireNonNull(discontinuities, "discontinuities");

        boolean requested = config.frameInterpolation();
        if (!requested) {
            return new Evaluation(
                    false, false, false,
                    EligibilityReason.USER_REQUEST_DISABLED,
                    EffectiveReason.NOT_PROFILE_ELIGIBLE
            );
        }

        if (!capabilities.supports(MetalCapabilities.Feature.METALFX_FRAME_INTERPOLATION)) {
            return new Evaluation(
                    true, false, false,
                    EligibilityReason.FEATURE_UNSUPPORTED,
                    EffectiveReason.NOT_PROFILE_ELIGIBLE
            );
        }

        if (!displaySyncEnabled) {
            return new Evaluation(
                    true, false, false,
                    EligibilityReason.DISPLAY_SYNC_DISABLED,
                    EffectiveReason.NOT_PROFILE_ELIGIBLE
            );
        }

        MetalCapabilities.DisplayCapabilities display = capabilities.displayCapabilities();
        int effectiveRefreshHz = actualDisplayRefreshHz > 0
                ? actualDisplayRefreshHz : display.maximumFramesPerSecond();
        if (effectiveRefreshHz < (liveCadence ? 60 : 70)) {
            return new Evaluation(
                    true, false, false,
                    EligibilityReason.REFRESH_RATE_UNSATISFIED,
                    EffectiveReason.NOT_PROFILE_ELIGIBLE
            );
        }

        double targetHz = effectiveRefreshHz;
        double desiredRealHz = targetHz / 2.0;
        // Both profiles retain the real-source floor. Fixed Temporal keeps
        // its established half-refresh ceiling; adaptive Spatial may exceed
        // half refresh and caps its generated target at the panel maximum.
        double lowerBound = AdaptiveSpatialSourceRatePolicy.MIN_SOURCE_FPS;
        double upperBound = desiredRealHz * 1.05;
        boolean fixedTemporalAboveCeiling = upstreamMode != UpstreamMode.SPATIAL
                && renderFps > upperBound;

        if (!liveCadence && (!Double.isFinite(renderFps) || renderFps < lowerBound || fixedTemporalAboveCeiling)) {
            return new Evaluation(
                    true, false, false,
                    EligibilityReason.CADENCE_OUT_OF_BOUNDS,
                    EffectiveReason.NOT_PROFILE_ELIGIBLE
            );
        }

        if (upstreamMode == UpstreamMode.NATIVE) {
            return new Evaluation(
                    true, false, false,
                    EligibilityReason.UNSUPPORTED_UPSTREAM_MODE,
                    EffectiveReason.NOT_PROFILE_ELIGIBLE
            );
        }

        if (!discontinuities.isEmpty()) {
            return new Evaluation(
                    true, false, false,
                    EligibilityReason.HISTORY_DISCONTINUITY,
                    EffectiveReason.NOT_PROFILE_ELIGIBLE
            );
        }

        if (upstreamMode == UpstreamMode.SPATIAL && !capabilities.canAttemptSpatialFrameInterpolation()) {
            return new Evaluation(
                    true, false, false,
                    EligibilityReason.SPATIAL_PROFILE_UNSUPPORTED,
                    EffectiveReason.NOT_PROFILE_ELIGIBLE
            );
        }

        if (upstreamMode == UpstreamMode.SPATIAL
                && !capabilities.supports(MetalCapabilities.Feature.METALFX_SPATIAL_FRAME_INTERPOLATION)) {
            return new Evaluation(
                    true, true, false, EligibilityReason.ELIGIBLE_SPATIAL,
                    EffectiveReason.WORKSPACE_VALIDATION_REQUIRED
            );
        }

        EligibilityReason temporalEligibility = upstreamMode == UpstreamMode.DYNAMIC_TEMPORAL
                ? EligibilityReason.ELIGIBLE_DYNAMIC_TEMPORAL : EligibilityReason.ELIGIBLE_FIXED_TEMPORAL;
        if (upstreamMode == UpstreamMode.DYNAMIC_TEMPORAL
                && !capabilities.canAttemptDynamicTemporalFrameInterpolation()) {
            return new Evaluation(
                    true, false, false,
                    EligibilityReason.FEATURE_UNSUPPORTED,
                    EffectiveReason.NOT_PROFILE_ELIGIBLE
            );
        }
        if (upstreamMode != UpstreamMode.SPATIAL
                && !capabilities.frameInterpolationProfile().nativeProfileValidated()) {
            return new Evaluation(
                    true, true, false,
                    EligibilityReason.ELIGIBLE_FIXED_TEMPORAL,
                    capabilities.canAttemptFixedTemporalFrameInterpolation()
                            ? EffectiveReason.WORKSPACE_VALIDATION_REQUIRED
                            : EffectiveReason.NATIVE_PROFILE_UNVALIDATED
            );
        }

        return new Evaluation(
                true, true, true,
                upstreamMode == UpstreamMode.SPATIAL
                        ? EligibilityReason.ELIGIBLE_SPATIAL
                        : temporalEligibility,
                upstreamMode == UpstreamMode.SPATIAL
                        ? EffectiveReason.ADMITTED_SPATIAL
                        : upstreamMode == UpstreamMode.DYNAMIC_TEMPORAL
                                ? EffectiveReason.ADMITTED_DYNAMIC_TEMPORAL : EffectiveReason.ADMITTED_FIXED_TEMPORAL
        );
    }
}
