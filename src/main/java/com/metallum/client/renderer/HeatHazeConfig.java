package com.metallum.client.renderer;

/** Live heat distortion above fire and lava. Shares the cached renderer settings. */
public final class HeatHazeConfig {
    private HeatHazeConfig() {}

    public static boolean enabled() {
        return RendererConfig.load().heatHaze();
    }

    public static void setEnabled(final boolean enabled) {
        RendererConfig.load().withHeatHaze(enabled).save();
    }

    static boolean defaultFor(final LightingPreset preset) {
        return preset != LightingPreset.PERFORMANCE;
    }
}
