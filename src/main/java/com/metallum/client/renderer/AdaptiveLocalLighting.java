package com.metallum.client.renderer;

/** Selects the shader variant and near-light quality policy at renderer startup. */
public final class AdaptiveLocalLighting {
    private static final RendererConfig STARTUP_CONFIG = RendererConfig.loadForStartupGate();
    private static final boolean ELIGIBLE = eligible(STARTUP_CONFIG);
    private static final boolean SHADOWS = requested("METALLUM_ADAPTIVE_LOCAL_SHADOWS");
    private static final boolean GROUPS = requested("METALLUM_ADAPTIVE_LIGHT_GROUPS");

    private AdaptiveLocalLighting() {
    }

    public static boolean shadowsRequested() {
        return SHADOWS;
    }

    public static boolean groupsRequested() {
        return GROUPS;
    }

    public static boolean eligible(final RendererConfig config) {
        return config.improvedLighting()
                && config.lightingPreset() != LightingPreset.ULTRA;
    }

    /** Startup shader selection. A diagnostic override still cannot bypass the safety gate. */
    public static boolean distantStaticReceiverRequested() {
        return distantStaticReceiverRequested(STARTUP_CONFIG,
                System.getProperty("metallum.experimental.receiverOcclusion"));
    }

    static boolean distantStaticReceiverRequested(final RendererConfig config, final String override) {
        return eligible(config) && (override == null || Boolean.parseBoolean(override));
    }

    private static boolean requested(final String benchmarkOverride) {
        String value = System.getenv(benchmarkOverride);
        return value == null ? ELIGIBLE : "1".equals(value);
    }
}
