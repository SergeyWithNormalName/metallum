package com.metallum.client.lighting.reflection.geometry;

/**
 * Geometry-only sharp-scene replacement budget. F0, metalness and diffuse are unchanged.
 * The remainder uses the existing analytic environment; this is not angular roughness filtering.
 * Values are conservative vanilla-family defaults, not measured material BRDF parameters.
 */
public final class GeometryReflectionMaterialPolicy {
    public enum Family {
        WATER(1.0), METAL(0.28), SMOOTH_DIELECTRIC(0.50), STONE(0.22),
        WOOD(0.08), DIELECTRIC(0.12), POROUS(0.0), GLASS(0.0);
        private final double sharpLimit;
        Family(final double sharpLimit) { this.sharpLimit = sharpLimit; }
    }

    private GeometryReflectionMaterialPolicy() { }

    /** CPU policy oracle and shared shader defaults; water bypasses roughness attenuation exactly. */
    public static double sharpSceneWeight(final Family family, final double roughness) {
        if (family == null || !Double.isFinite(roughness) || roughness < 0.0 || roughness > 1.0) {
            throw new IllegalArgumentException("Invalid geometry material policy input");
        }
        if (family == Family.WATER) { return 1.0; }
        double smoothness = 1.0 - roughness;
        double squared = smoothness * smoothness;
        return family.sharpLimit * squared * squared;
    }

    /** Added only to the GEOMETRY shader flavor, never the shared material/water defaults. */
    public static String shaderHelpers() {
        return """
                // METALLUM_GEOMETRY_NONWATER_SHARP_POLICY_V3: amplitude/fallback, not blur.
                float metallumGeometrySharpSceneWeightV3(MetallumSurfaceMaterialV1 material) {
                    if (material.kind == METALLUM_SURFACE_WATER_V1) return 1.0;
                    float familyLimit = material.kind == METALLUM_SURFACE_METAL_V1 ? %s
                            : material.kind == METALLUM_SURFACE_SMOOTH_DIELECTRIC_V1 ? %s
                            : material.kind == METALLUM_SURFACE_STONE_V1 ? %s
                            : material.kind == METALLUM_SURFACE_WOOD_V1 ? %s
                            : material.kind == METALLUM_SURFACE_POROUS_V1
                                    || material.kind == METALLUM_SURFACE_GLASS_V1 ? 0.0 : %s;
                    float smoothness = clamp(1.0 - material.roughness, 0.0, 1.0);
                    float squared = smoothness * smoothness;
                    return familyLimit * squared * squared;
                }
                """.formatted(Family.METAL.sharpLimit, Family.SMOOTH_DIELECTRIC.sharpLimit,
                        Family.STONE.sharpLimit, Family.WOOD.sharpLimit, Family.DIELECTRIC.sharpLimit);
    }
}
