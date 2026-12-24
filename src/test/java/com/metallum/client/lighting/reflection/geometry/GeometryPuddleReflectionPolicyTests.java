package com.metallum.client.lighting.reflection.geometry;

/** Standalone CPU oracle. Compile/run only when a source-validation slot is authorized. */
public final class GeometryPuddleReflectionPolicyTests {
    public static void main(final String[] args) {
        close(GeometryPuddleReflectionPolicy.coverage(false, 1.0, 1.0), 0.0,
                "ineligible material has no puddle lobe");
        close(GeometryPuddleReflectionPolicy.coverage(true, 0.0, 1.0), 0.0,
                "dry surface has no puddle lobe");
        close(GeometryPuddleReflectionPolicy.coverage(true, 1.0, 0.0), 0.0,
                "low moisture noise remains film");
        close(GeometryPuddleReflectionPolicy.coverage(true, 1.0, 1.0), 1.0,
                "wet high-noise pool reaches full coverage");

        double previous = -1.0;
        for (int i = 0; i <= 100; i++) {
            double noise = i / 100.0;
            double coverage = GeometryPuddleReflectionPolicy.coverage(true, 0.8, noise);
            check(coverage >= previous && coverage >= 0.0 && coverage <= 1.0,
                    "coverage bounded and monotone in pool signal");
            previous = coverage;
        }
        double filmRoughness = 0.42;
        close(GeometryPuddleReflectionPolicy.effectiveRoughness(true, 0.0, 1.0, filmRoughness),
                filmRoughness, "dry roughness unchanged");
        close(GeometryPuddleReflectionPolicy.effectiveRoughness(false, 1.0, 1.0, filmRoughness),
                filmRoughness, "ineligible roughness unchanged");
        close(GeometryPuddleReflectionPolicy.effectiveRoughness(true, 1.0, 1.0, filmRoughness),
                GeometryPuddleReflectionPolicy.POOL_ROUGHNESS, "pool roughness reached");

        for (double invalid : new double[]{Double.NaN, Double.POSITIVE_INFINITY, -0.01, 1.01}) {
            refused(() -> GeometryPuddleReflectionPolicy.coverage(true, invalid, 0.5),
                    "invalid film wetness refused");
            refused(() -> GeometryPuddleReflectionPolicy.coverage(true, 0.5, invalid),
                    "invalid moisture signal refused");
        }
        spatialPools();
        System.out.println("GEOMETRY_PUDDLE_POLICY PASS eligibility/dry gate/coverage bounds and monotonicity/roughness");
    }

    private static void spatialPools() {
        double sum = 0, solid = 0, edges = 0; int samples = 0;
        double maximumStep = 0;
        for (int iz = -320; iz <= 320; iz++) for (int ix = -320; ix <= 320; ix++) {
            double x = ix / 10.0, z = iz / 10.0;
            double pool = GeometryPuddleReflectionPolicy.worldCoverage(true, 1, x, z, 0);
            check(pool >= 0 && pool <= 1, "world pool bounded");
            close(GeometryPuddleReflectionPolicy.worldCoverage(true, 0, x, z, 0), 0, "dry world");
            close(GeometryPuddleReflectionPolicy.worldCoverage(false, 1, x, z, 0), 0, "excluded world");
            close(GeometryPuddleReflectionPolicy.worldCoverage(true, 0.5, x, z, 0), pool * 0.5, "rain continuity");
            close(GeometryPuddleReflectionPolicy.worldCoverage(true, 1, x, z, 0), pool, "deterministic world anchor");
            maximumStep = Math.max(maximumStep, Math.abs(pool -
                    GeometryPuddleReflectionPolicy.worldCoverage(true, 1, x + 0.001, z, 0)));
            sum += pool; solid += pool > 0.99 ? 1 : 0; edges += pool > 0 && pool < 1 ? 1 : 0; samples++;
            // Every cell perimeter is dry. Proves no discontinuity despite per-cell random shape.
            if (ix % 40 == 0 || iz % 40 == 0) close(pool, 0, "cell edge dry");
        }
        double fraction = sum / samples;
        check(fraction > 0.10 && fraction < 0.30, "deliberate pools occupy bounded minority: " + fraction);
        check(solid / samples > 0.08 && edges / samples < 0.06, "readable pool interiors and restrained edges");
        check(maximumStep < 0.04, "small world translation has continuous coverage: " + maximumStep);
        String shader = GeometryPuddleReflectionPolicy.shaderHelpers();
        check(shader.indexOf("dFdx(worldXZ)") < shader.indexOf("if (!eligible"), "all-lane footprint before branch");
        check(!shader.contains("materialWeatherAndTime") && !shader.contains("gl_FragCoord"), "shape has no time/screen anchor");
        check(!shader.contains("material.wetness =") && !shader.contains("texture("), "no wetness rewrite/new texture query");
        System.out.println("SPATIAL_POOL coverage=" + fraction + " max_0.001_block_step=" + maximumStep);
    }

    private static void close(final double actual, final double expected, final String label) {
        check(Math.abs(actual - expected) < 1.0e-12, label + ": " + actual + " != " + expected);
    }

    private static void refused(final Runnable action, final String label) {
        try { action.run(); }
        catch (IllegalArgumentException expected) { return; }
        throw new AssertionError(label);
    }

    private static void check(final boolean condition, final String label) {
        if (!condition) { throw new AssertionError(label); }
    }
}
