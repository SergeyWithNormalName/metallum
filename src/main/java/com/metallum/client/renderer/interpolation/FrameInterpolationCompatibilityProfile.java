package com.metallum.client.renderer.interpolation;

import com.metallum.client.metalfx.TemporalScalingMode;
import com.metallum.client.renderer.MetalCapabilities;
import com.metallum.client.renderer.RendererConfig;

import java.util.Objects;

/** Pure admission for the legacy FI compatibility profile. */
public final class FrameInterpolationCompatibilityProfile {
    public static final TemporalScalingMode TEMPORAL_MODE = TemporalScalingMode.ULTRA_PERFORMANCE;
    /** Bounded probation profile; runtime presentedTime evidence decides whether it stays active. */
    public static final int SOURCE_FRAME_LIMIT = 0;

    public enum Reason {
        ACTIVE,
        USER_DISABLED,
        FRAME_INTERPOLATION_UNSUPPORTED,
        TEMPORAL_UNSUPPORTED,
        NATIVE_PROFILE_UNVALIDATED,
        DISPLAY_SYNC_DISABLED,
        DISPLAY_REFRESH_UNSUPPORTED
    }

    public record Decision(boolean active, Reason reason) {
        public Decision {
            Objects.requireNonNull(reason, "reason");
            if (active != (reason == Reason.ACTIVE)) {
                throw new IllegalArgumentException("FI compatibility decision and reason disagree");
            }
        }

        public TemporalScalingMode temporalMode() {
            return active ? TEMPORAL_MODE : TemporalScalingMode.OFF;
        }

        public int sourceFrameLimit() {
            return active ? SOURCE_FRAME_LIMIT : 0;
        }
    }

    private FrameInterpolationCompatibilityProfile() {
    }

    public static Decision evaluate(
            final RendererConfig config,
            final MetalCapabilities capabilities,
            final boolean displaySyncEnabled,
            final int displayRefreshHz
    ) {
        return evaluate(config, capabilities, displaySyncEnabled, displayRefreshHz, 70);
    }

    public static Decision evaluate(
            final RendererConfig config,
            final MetalCapabilities capabilities,
            final boolean displaySyncEnabled,
            final int displayRefreshHz,
            final int minimumDisplayRefreshHz
    ) {
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(capabilities, "capabilities");
        if (!config.frameInterpolation()) {
            return new Decision(false, Reason.USER_DISABLED);
        }
        if (!capabilities.supports(MetalCapabilities.Feature.METALFX_FRAME_INTERPOLATION)) {
            return new Decision(false, Reason.FRAME_INTERPOLATION_UNSUPPORTED);
        }
        if (!capabilities.canAttemptTemporalWorkspace()) {
            return new Decision(false, Reason.TEMPORAL_UNSUPPORTED);
        }
        if (!capabilities.canAttemptFixedTemporalFrameInterpolation()) {
            return new Decision(false, Reason.NATIVE_PROFILE_UNVALIDATED);
        }
        if (!displaySyncEnabled) {
            return new Decision(false, Reason.DISPLAY_SYNC_DISABLED);
        }
        if (displayRefreshHz < minimumDisplayRefreshHz) {
            return new Decision(false, Reason.DISPLAY_REFRESH_UNSUPPORTED);
        }
        return new Decision(true, Reason.ACTIVE);
    }

    public static int applySourceLimit(final int ordinaryLimit, final boolean adaptiveSourceLimitActive) {
        // This is a read-side override only. The Options value is never changed,
        // so disabling FI or failing its bounded probation restores the exact
        // limit selected by the user on the next tracker query.
        // Adaptive FI observes and follows the configured source cadence; it
        // must never change the user's source cap as a side effect.
        return ordinaryLimit;
    }

    /** Applies a temporary profile-owned source ceiling without changing the saved game option. */
    public static int applySourceLimit(final int ordinaryLimit, final int profileSourceLimitHz) {
        if (profileSourceLimitHz <= 0) return ordinaryLimit;
        return ordinaryLimit > 0 ? Math.min(ordinaryLimit, profileSourceLimitHz) : profileSourceLimitHz;
    }
}
