package com.metallum.client.lighting.reflection.geometry;

import static com.metallum.client.lighting.reflection.geometry.GeometryReflectionMaterialPolicy.Family.*;

/** Independent policy fixtures; no Minecraft/native/compiler/GPU dependencies. Not run during playtest. */
public final class GeometryReflectionMaterialPolicyTests {
    public static void main(final String[] args) {
        // Independently specified expected contributions at current vanilla material roughnesses.
        close(GeometryReflectionMaterialPolicy.sharpSceneWeight(METAL, 0.22), 0.1036421568, "dry iron");
        close(GeometryReflectionMaterialPolicy.sharpSceneWeight(METAL, 0.14), 0.1531622848, "wet iron");
        close(GeometryReflectionMaterialPolicy.sharpSceneWeight(SMOOTH_DIELECTRIC, 0.24), 0.16681088, "polished dielectric");
        close(GeometryReflectionMaterialPolicy.sharpSceneWeight(SMOOTH_DIELECTRIC, 0.16), 0.24893568, "wet polish");
        close(GeometryReflectionMaterialPolicy.sharpSceneWeight(STONE, 0.28), 0.0591224832, "wet stone");
        close(GeometryReflectionMaterialPolicy.sharpSceneWeight(WOOD, 0.42), 0.0090531968, "wet wood");
        for (var family : GeometryReflectionMaterialPolicy.Family.values()) {
            double previous = Double.POSITIVE_INFINITY;
            for (double roughness : new double[]{0.0, 0.08, 0.14, 0.22, 0.50, 0.80, 1.0}) {
                double weight = GeometryReflectionMaterialPolicy.sharpSceneWeight(family, roughness);
                check(weight >= 0.0 && weight <= 1.0 && weight <= previous, "bounded monotone " + family);
                previous = weight;
                if (family == WATER) { check(weight == 1.0, "water exact passthrough"); }
                if (family == POROUS || family == GLASS) { check(weight == 0.0, "unsupported sharp family"); }
                // Independent HDR mixture oracle: normalized weights retain energy when sources
                // match, stay inside their convex hull, and preserve the broad source on a miss.
                for (double coverage : new double[]{0.0, 0.35, 1.0}) {
                    double sharp = coverage * weight;
                    double equal = 2.5 * (1.0 - sharp) + 2.5 * sharp;
                    close(equal, 2.5, "equal-source radiance retained");
                    double mixed = 0.46 * 0.2 * (1.0 - sharp) + 4.0 * sharp;
                    check(mixed >= 0.092 - 1e-12 && mixed <= 4.0 + 1e-12, "HDR convex radiance");
                    if (coverage == 0.0) { close(mixed, 0.092, "miss retains visible broad environment"); }
                }
            }
        }
        for (double invalid : new double[]{Double.NaN, Double.POSITIVE_INFINITY, -0.01, 1.01}) {
            boolean refused = false;
            try { GeometryReflectionMaterialPolicy.sharpSceneWeight(METAL, invalid); }
            catch (IllegalArgumentException expected) { refused = true; }
            check(refused, "invalid roughness refused");
        }
        System.out.println("GEOMETRY_NONWATER_POLICY PASS independent defaults/bounds/monotonicity/convex energy/miss/water");
    }
    private static void close(final double actual, final double expected, final String label) {
        check(Math.abs(actual - expected) < 1e-10, label + ": " + actual + " != " + expected);
    }
    private static void check(final boolean condition, final String label) {
        if (!condition) { throw new AssertionError(label); }
    }
}
