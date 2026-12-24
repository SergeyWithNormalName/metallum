package com.metallum.client.metalfx;

/** Resolves a DRS source-frame budget from actual cadence without fixed 60/120 gates. */
public final class AdaptiveDrsTargetPolicy {
    public static final int STABLE_120_CONFIRMATION_FRAMES = 24;
    public static final int UNSTABLE_120_CONFIRMATION_FRAMES = 3;
    private static final int MIN_CADENCE_SAMPLES = 8;

    /** The display maximum is only an upper bound; the user's cap remains the source cap. */
    public static int resolveRequestedTargetHz(
            final int displayRefreshHz,
            final int userFrameLimit,
            final boolean spatialFiRequested,
            final boolean displaySyncEnabled,
            final int selectedSpatialTargetHz
    ) {
        if (!spatialFiRequested || !displaySyncEnabled) return userFrameLimit;
        return Math.max(0, displayRefreshHz);
    }

    /** DRS budgets the real source render interval, not the synthesized output interval. */
    public synchronized float update(
            final int displayRefreshHz,
            final int requestedFps,
            final double sourceFps,
            final double sourceJitterRatio,
            final int sourceCadenceSamples
    ) {
        if (sourceCadenceSamples >= MIN_CADENCE_SAMPLES
                && Double.isFinite(sourceFps) && sourceFps > 0.0
                && Double.isFinite(sourceJitterRatio) && sourceJitterRatio >= 0.0) {
            return (float) Math.max(1.0, Math.min(sourceFps,
                    displayRefreshHz > 0 ? displayRefreshHz : sourceFps));
        }
        return requestedFps > 0 ? requestedFps : 60.0f;
    }

    public synchronized void reset() {
    }
}
