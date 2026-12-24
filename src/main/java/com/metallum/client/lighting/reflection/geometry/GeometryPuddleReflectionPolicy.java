package com.metallum.client.lighting.reflection.geometry;

/**
 * CPU oracle for the puddle-specific part of the wet-terrain reflection contract.
 *
 * <p>Geometry-only receiver coverage. The existing film wetness/diffuse and F0 remain unchanged.</p>
 */
public final class GeometryPuddleReflectionPolicy {
    // Existing moisture noise ranges over [0,1]. The upper band gives visible pools; lower values
    // remain wet film. Legacy scalar signal thresholds; artistic world pool shape has a separate spatial oracle. These are, not measurements or physical calibration.
    public static final double WETNESS_EPSILON = 0.02;
    public static final double POOL_NOISE_START = 0.58;
    public static final double POOL_NOISE_FULL = 0.82;
    public static final double POOL_ROUGHNESS = 0.06;

    private GeometryPuddleReflectionPolicy() { }

    /**
     * Returns separate pool coverage while leaving continuous film wetness untouched.
     * Caller eligibility is expected to require exposed opaque terrain with zero transmission;
     * water, glass, and porous surfaces should not route through this puddle lobe.
     */
    public static double coverage(
            final boolean eligibleTerrain,
            final double filmWetness,
            final double moistureNoise) {
        requireUnit(filmWetness, "filmWetness");
        requireUnit(moistureNoise, "moistureNoise");
        if (!eligibleTerrain) { return 0.0; }
        if (filmWetness <= WETNESS_EPSILON) { return 0.0; }
        // filmWetness already carries rain, sky visibility, and the smooth up-facing ramp.
        return filmWetness * smoothstep(POOL_NOISE_START, POOL_NOISE_FULL, moistureNoise);
    }

    /**
     * Effective lobe roughness for roughness-aware Geometry filtering. Coverage 0 preserves the
     * existing wet-film roughness; coverage 1 reaches the pool value. Do not use this to alter
     * dry material roughness or the shared analytic environment.
     */
    public static double effectiveRoughness(
            final boolean eligibleTerrain,
            final double filmWetness,
            final double moistureNoise,
            final double wetFilmRoughness) {
        requireUnit(wetFilmRoughness, "wetFilmRoughness");
        double pool = coverage(eligibleTerrain, filmWetness, moistureNoise);
        return mix(wetFilmRoughness, POOL_ROUGHNESS, pool);
    }

    /** World-fixed separated pools. Footprint is world blocks per source pixel, not time. */
    public static double worldCoverage(boolean eligibleTerrain, double filmWetness,
            double worldX, double worldZ, double footprint) {
        requireUnit(filmWetness, "filmWetness");
        if (!Double.isFinite(worldX) || !Double.isFinite(worldZ)
                || Math.abs(worldX) > 30_000_000 || Math.abs(worldZ) > 30_000_000
                || !Double.isFinite(footprint) || footprint < 0.0)
            throw new IllegalArgumentException("finite world coordinates and nonnegative footprint required");
        if (!eligibleTerrain || filmWetness <= WETNESS_EPSILON) return 0.0;
        int cx = (int)Math.floor(worldX / 4.0), cz = (int)Math.floor(worldZ / 4.0);
        int h = poolHash(cx, cz);
        if ((h & 3) == 0) return 0.0; // Three cells in four may hold a pool.
        double px = worldX - (cx * 4.0 + 2.0) - (((h >>> 2) & 15) / 15.0 - 0.5) * 0.48;
        double pz = worldZ - (cz * 4.0 + 2.0) - (((h >>> 6) & 15) / 15.0 - 0.5) * 0.48;
        double radius = 1.05 + ((h >>> 10) & 255) / 255.0 * 0.45;
        double aspect = 0.68 + ((h >>> 18) & 63) / 63.0 * 0.25;
        double turn = (h & (1 << 24)) == 0 ? 1.0 : -1.0;
        double u = px * 0.8 + pz * 0.6 * turn;
        double v = pz * 0.8 - px * 0.6 * turn;
        double distance = Math.hypot(u, v / aspect) / radius;
        double breakup = (fineNoise(worldX * 1.6 + 43.1, worldZ * 1.6 + 19.4) - 0.5) * 0.12;
        double width = clamp(footprint / radius, 0.035, 0.16);
        return filmWetness * (1.0 - smoothstep(0.84 - width, 0.84 + width, distance + breakup));
    }

    private static int poolHash(int x, int z) {
        int h = x * 0x9e3779b9 + z * 0x85ebca6b;
        h = (h ^ (h >>> 16)) * 0x7feb352d;
        h = (h ^ (h >>> 15)) * 0x846ca68b;
        return h ^ (h >>> 16);
    }

    private static double fineNoise(double x, double z) {
        int ix = (int)Math.floor(x), iz = (int)Math.floor(z);
        double fx = x - ix, fz = z - iz;
        fx = fx * fx * (3.0 - 2.0 * fx); fz = fz * fz * (3.0 - 2.0 * fz);
        double a = (poolHash(ix & 255, iz & 255) & 0xffffff) / 16777216.0;
        double b = (poolHash((ix + 1) & 255, iz & 255) & 0xffffff) / 16777216.0;
        double c = (poolHash(ix & 255, (iz + 1) & 255) & 0xffffff) / 16777216.0;
        double d = (poolHash((ix + 1) & 255, (iz + 1) & 255) & 0xffffff) / 16777216.0;
        return mix(mix(a, b, fx), mix(c, d, fx), fz);
    }

    /** Generated only for GEOMETRY. No textures, packet fields, time or extra world queries. */
    public static String shaderHelpers() {
        return """
                float metallumGeometryPuddleCoverageV5(MetallumSurfaceMaterialV1 material, vec2 worldXZ) {
                    // Called in all-lane ray preparation: derivatives precede material divergence.
                    float footprint = 0.5 * (length(dFdx(worldXZ)) + length(dFdy(worldXZ)));
                    bool eligible = material.transmission <= 0.0
                            && material.kind != METALLUM_SURFACE_WATER_V1
                            && material.kind != METALLUM_SURFACE_GLASS_V1
                            && material.kind != METALLUM_SURFACE_POROUS_V1;
                    if (!eligible || material.wetness <= 0.02) return 0.0;
                    // Existing wetness owns terrain, rain-biome/exposure, sky and upward-face gates.
                    ivec2 cell = ivec2(floor(worldXZ * 0.25));
                    uint h = uint(cell.x) * 0x9e3779b9u + uint(cell.y) * 0x85ebca6bu;
                    h = (h ^ (h >> 16u)) * 0x7feb352du;
                    h = (h ^ (h >> 15u)) * 0x846ca68bu;
                    h ^= h >> 16u;
                    if ((h & 3u) == 0u) return 0.0;
                    vec2 jitter = (vec2(float((h >> 2u) & 15u), float((h >> 6u) & 15u)) / 15.0 - 0.5) * 0.48;
                    vec2 p = worldXZ - (vec2(cell) * 4.0 + 2.0) - jitter;
                    float radius = 1.05 + float((h >> 10u) & 255u) / 255.0 * 0.45;
                    float aspect = 0.68 + float((h >> 18u) & 63u) / 63.0 * 0.25;
                    float turn = (h & (1u << 24u)) == 0u ? 1.0 : -1.0;
                    vec2 q = vec2(p.x * 0.8 + p.y * 0.6 * turn,
                            (p.y * 0.8 - p.x * 0.6 * turn) / aspect);
                    float breakup = (metallumWaterValueNoiseV1(worldXZ * 1.6 + vec2(43.1,19.4),255) - 0.5) * 0.12;
                    float width = clamp(footprint / radius, 0.035, 0.16);
                    float pool = 1.0 - smoothstep(0.84-width,0.84+width,length(q)/radius+breakup);
                    return clamp(material.wetness, 0.0, 1.0) * pool;
                }
                float metallumGeometryPuddleRoughnessV5(float filmRoughness, float coverage) {
                    return mix(filmRoughness, 0.06, coverage);
                }
                """;
    }

    private static double smoothstep(final double edge0, final double edge1, final double value) {
        double x = clamp((value - edge0) / (edge1 - edge0), 0.0, 1.0);
        return x * x * (3.0 - 2.0 * x);
    }

    private static double mix(final double a, final double b, final double t) {
        return a + (b - a) * t;
    }

    private static double clamp(final double value, final double low, final double high) {
        return Math.max(low, Math.min(high, value));
    }

    private static void requireUnit(final double value, final String name) {
        if (!Double.isFinite(value) || value < 0.0 || value > 1.0) {
            throw new IllegalArgumentException(name + " must be finite and within [0,1]");
        }
    }
}
