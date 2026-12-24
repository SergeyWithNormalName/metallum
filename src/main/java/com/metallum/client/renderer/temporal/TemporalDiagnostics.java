package com.metallum.client.renderer.temporal;

/** Process-level opt-in for diagnostic views and the unconnected entity replay probe. */
public final class TemporalDiagnostics {
    public static final String ENVIRONMENT_VARIABLE = "METALLUM_TEMPORAL_DIAGNOSTICS";
    private static final boolean CONFIGURED = "1".equals(System.getenv(ENVIRONMENT_VARIABLE))
            || System.getenv("METALLUM_DEBUG_VISUALIZATION") != null;

    private TemporalDiagnostics() {
    }

    // The live draw path supplies camera/depth motion but does not publish entity draw packets.
    public static boolean trackEntityMotion() {
        return CONFIGURED;
    }

    public static boolean configured() {
        return CONFIGURED;
    }
}
