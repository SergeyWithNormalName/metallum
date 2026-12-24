package com.metallum.client.metal.render;

import com.metallum.client.lighting.EnvironmentDescriptor;
import com.metallum.client.lighting.cloud.CloudShadowFrameState;

/** Common incident sky for terrain and Distant Horizons water, before Fresnel and night gain. */
record WaterSkyRadiance(float red, float green, float blue) {
    static WaterSkyRadiance resolve(CloudShadowFrameState sky, EnvironmentDescriptor light) {
        float floor = sky.waterSkyFloor(light);
        return new WaterSkyRadiance(
                channel(sky.skyRed(), light.skyRed(), floor),
                channel(sky.skyGreen(), light.skyGreen(), floor),
                channel(sky.skyBlue(), light.skyBlue(), floor));
    }

    private static float channel(float sky, float irradiance, float floor) {
        // The sky disc alone overestimates the broad environment visible at
        // grazing angles. Roll bright channels toward the diffuse surroundings
        // (E / pi), retaining a share of the open sky and its biome color.
        float diffuse = irradiance / (float) Math.PI;
        float excess = sky / Math.max(sky + diffuse, 1.0e-6f);
        return Math.max(floor * irradiance, sky * (1.0f - 0.80f * excess));
    }
}
