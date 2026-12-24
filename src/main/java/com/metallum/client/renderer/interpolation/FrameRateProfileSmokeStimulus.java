package com.metallum.client.renderer.interpolation;

/** Test-only bounded stimuli used by the guarded profile smoke runner. */
public final class FrameRateProfileSmokeStimulus {
    private static final boolean ENABLED = "1".equals(
            System.getenv("METALLUM_BENCHMARK_PROFILE_SMOKE")
    );

    private static volatile boolean ordinaryJitter;

    private FrameRateProfileSmokeStimulus() {
    }

    public static boolean enabled() {
        return ENABLED;
    }

    public static boolean ordinaryJitter() {
        return ENABLED && ordinaryJitter;
    }

    public static void setOrdinaryJitter(final boolean active) {
        ordinaryJitter = ENABLED && active;
    }

    public static void clear() {
        ordinaryJitter = false;
    }
}
