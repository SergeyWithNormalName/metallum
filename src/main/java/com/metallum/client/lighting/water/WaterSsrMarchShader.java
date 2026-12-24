package com.metallum.client.lighting.water;

/** Projected-depth march shared by standalone SSR and the Geometry continuation. */
public final class WaterSsrMarchShader {
    public static final String PROPERTY = "metallum.reflection.water.fastSsrMarch";

    private WaterSsrMarchShader() { }

    public static String prefix() {
        return Boolean.parseBoolean(System.getProperty(PROPERTY, "true")) ? HELPERS : "";
    }

    private static final String HELPERS = """
            #ifndef METALLUM_WATER_FAST_SSR_MARCH
            #define METALLUM_WATER_FAST_SSR_MARCH
            bool metallumSsrProjectedDepthEligibleV1(mat4 projection, float firstInvW, float lastInvW) {
                // For this Minecraft projection clip.w = -view.z. Orthographic and unusual
                // projections use the original perspective-correct positions and linear depth.
                return projection[0][3] == 0.0 && projection[1][3] == 0.0
                        && projection[2][3] == -1.0 && projection[3][3] == 0.0
                        && projection[2][2] >= 0.0 && projection[3][2] > 1.0e-7
                        && min(firstInvW, lastInvW) >= 1.0e-6;
            }
            int metallumSsrProjectedDepthSideV1(float rayInvW, float rawDepth, float p22, float p32) {
                float scene = rawDepth + p22;
                if (!(rawDepth > 1.0e-5 && scene > 1.0e-7)) return -2;
                // Compare D32 depths before any view-space reconstruction. The equality band
                // covers rounding in both the homogeneous interpolation and the original decode.
                float ray = p32 * rayInvW;
                float margin = max(ray, scene) * 4.0e-6;
                if (scene < ray - margin) return -1;
                if (scene > ray + margin) return 1;
                return 0;
            }
            #endif

            """;
}
