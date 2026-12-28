package com.metallum.client.renderer;

import com.metallum.client.renderer.style.VisualStyleRuntime;

/** Heat distortion is an appearance parameter, independent of the graphics preset. */
public final class HeatHazeConfig {
    private HeatHazeConfig() {}

    public static float strength() {
        return VisualStyleRuntime.activeResolvedProfile().heatHazeStrength();
    }

    public static boolean enabled() {
        return strength() > 0.0f;
    }
}
