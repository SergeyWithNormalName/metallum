package com.metallum.client.lighting.reflection.geometry;

/** Disposable-world image causality ledger. No ordinary shader or renderer state uses it. */
public final class GeometryReflectionTraceDiagnostic {
    public static final int BUFFER_SLOT = 12;
    public static final boolean ENABLED = "1".equals(System.getenv("METALLUM_BENCHMARK"))
            && "1".equals(System.getenv("METALLUM_REFLECTION_IMAGE_DIAGNOSTIC"));
    public static volatile String phase = "ROUTE_SETUP";
    public static volatile int frame;
    public static volatile double cameraX, cameraY, cameraZ;
    public static volatile float yaw, pitch;
    public static final int HEADER_BYTES = 320;
    public static final int PLAYER_RAY_WORDS = 15;
    public static final int MAX_PLAYER_RAYS = 32_768;
    public static final int PLAYER_RAY_INDEX = 32;
    public static final int FIRST_BAD_PIXEL_INDEX = 31;
    public static final int PLAYER_PROBE = 3;
    public static final int FIRST_FAILURE_REASON_INDEX = 34;
    public static final int PAGED_GUARD_WITNESS_WORD = 55;
    public static final int PAGED_SURFACE_WITNESS_WORD = 64;
    public record Probe(int mode, float minX, float minY, float minZ, float maxX, float maxY, float maxZ) { }
    private static final Probe NO_PROBE = new Probe(0, 0, 0, 0, 0, 0, 0);
    private static volatile Probe probe = NO_PROBE;
    public static final String[] COUNTERS = {
            "mirror_samples", "tagged", "metal", "other_material", "rays", "hit", "red_hit",
            "range_miss", "unknown_origin", "unknown_prefix", "regional_guard", "guard_failure",
            "unknown_record", "footprint_failure", "dda_budget", "bvh_budget", "disabled_header",
            "alpha_rejected_ray", "geometry_rejected_ray", "radiance_sum_q4096", "coefficient_positive",
            "coefficient_sum_q4096", "red_radiance_sum_q4096", "red_object_samples",
            "no_guard_rays", "no_guard_hit", "no_guard_red_hit", "no_guard_unknown",
            "expected_pixels", "wrong_hit_pixels", "zero_reflection_pixels", "first_bad_pixel",
            "player_rays", "player_overflow",
            "first_wrong_surface", "first_zero_contribution", "first_disabled", "first_unknown_origin",
            "first_unknown_prefix", "first_regional_guard", "first_invalid_guard", "first_unknown_geometry",
            "first_traversal_failure", "first_range_miss"
    };
    private GeometryReflectionTraceDiagnostic() {}

    public static void setFrame(String nextPhase, int nextFrame, double x, double y, double z,
            float nextYaw, float nextPitch) {
        if (!ENABLED) return;
        phase = nextPhase; frame = nextFrame;
        cameraX = x; cameraY = y; cameraZ = z; yaw = nextYaw; pitch = nextPitch;
        probe = NO_PROBE;
    }

    public static Probe probe() { return probe; }

    /** Call after setFrame and before the first terrain or water pass of the diagnostic frame. */
    public static void armWallProbe(boolean blocked) {
        if (ENABLED) probe = new Probe(blocked ? 2 : 1, 244f, 66f, 148f, 246f, 71f, 150f);
    }

    public static void armWaterProbe(boolean blocked, float minX, float minY, float minZ,
            float maxX, float maxY, float maxZ) {
        if (ENABLED) probe = new Probe(blocked ? 5 : 4, minX, minY, minZ, maxX, maxY, maxZ);
    }

    public static void armPlayerProbe(float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {
        if (ENABLED) probe = new Probe(PLAYER_PROBE, minX, minY, minZ, maxX, maxY, maxZ);
    }

    public static void armFlightProbe(float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {
        if (ENABLED) probe = new Probe(6, minX, minY, minZ, maxX, maxY, maxZ);
    }

    static String shaderHelpers() {
        return """
            layout(std430, binding = 12) buffer MetallumReflectionImageLedgerV1 { uint words[]; } metallumImageLedger;
            bool metallumImageSampleV1() {
                return metallumImageLedger.words[0] == 1u
                        && (int(gl_FragCoord.x) & 3) == 0 && (int(gl_FragCoord.y) & 3) == 0;
            }
            bool metallumImageWallReceiverV1(vec3 p, vec3 normal) {
                return p.x >= 231.9 && p.x <= 249.1 && p.y >= 65.9 && p.y <= 74.1
                        && abs(p.z - 156.0) < 0.10 && normal.z < -0.9;
            }
            bool metallumImageFlightReceiverV1(vec3 p, vec3 normal) {
                return p.x >= 207.9 && p.x <= 784.1 && p.y >= 65.9 && p.y <= 79.1
                        && abs(p.z - 156.0) < 0.10 && normal.z < -0.9;
            }
            bool metallumImageMirrorV1(MetallumGeometryRayV2 ray) {
                vec3 p = ray.origin + metallumGeometry.words[0].xyz;
                return metallumImageSampleV1() && metallumImageWallReceiverV1(p, ray.receiverNormal);
            }
            void metallumImageCountV1(int index) { atomicAdd(metallumImageLedger.words[4 + index], 1u); }
            void metallumImageAdmissionV1(MetallumGeometryRayV2 ray, float kind, bool tagged) {
                if (!metallumImageSampleV1()) return;
                vec3 p = ray.origin + metallumGeometry.words[0].xyz;
                if (p.x >= 243.9 && p.x <= 246.1 && p.y >= 65.9 && p.y <= 71.1
                        && p.z >= 147.9 && p.z <= 150.1) metallumImageCountV1(23);
                if (!metallumImageMirrorV1(ray)) return;
                metallumImageCountV1(0);
                if (tagged) metallumImageCountV1(1);
                metallumImageCountV1(kind == METALLUM_SURFACE_METAL_V1 ? 2 : 3);
            }
            void metallumImageEnergyV1(MetallumGeometryRayV2 ray, vec3 coefficient) {
                if (!metallumImageMirrorV1(ray)) return;
                float energy = max(coefficient.r, max(coefficient.g, coefficient.b));
                if (energy > 0.00001) metallumImageCountV1(20);
                atomicAdd(metallumImageLedger.words[4 + 21], uint(clamp(energy, 0.0, 10.0) * 4096.0));
            }
            // Independent slab test for the fixture's known solid geometry. No BVH or coverage reads.
            bool metallumImageFixtureBoxV1(vec3 origin, vec3 direction, vec3 lo, vec3 hi) {
                float entry = 0.0, exit = 128.0;
                for (int axis = 0; axis < 3; axis++) {
                    if (abs(direction[axis]) <= 1.0e-8) {
                        if (origin[axis] < lo[axis] || origin[axis] > hi[axis]) return false;
                    } else {
                        float a = (lo[axis] - origin[axis]) / direction[axis];
                        float b = (hi[axis] - origin[axis]) / direction[axis];
                        entry = max(entry, min(a, b)); exit = min(exit, max(a, b));
                    }
                }
                return exit > entry && exit > 0.001;
            }
            void metallumImageProofV1(MetallumGeometryRayV2 ray, vec4 hit, vec4 rawHit,
                    vec3 hitWorld, uint hitFlags, vec3 coefficient) {
                uint mode = metallumImageLedger.words[1];
                if (mode == 0u) return;
                vec3 origin = ray.origin + metallumGeometry.words[0].xyz;
                bool water = mode == 4u || mode == 5u;
                bool mirrorReceiver = mode == 6u ? metallumImageFlightReceiverV1(origin, ray.receiverNormal)
                        : metallumImageWallReceiverV1(origin, ray.receiverNormal);
                if (water ? (ray.waterReceiver < 0.5 || ray.waterSurfaceUp < 0.90
                        || any(lessThan(origin, vec3(218.5, 64.8, 128.5)))
                        || any(greaterThan(origin, vec3(264.5, 65.04, 149.5))))
                        : !mirrorReceiver) return;
                vec3 lo = vec3(uintBitsToFloat(metallumImageLedger.words[48]),
                        uintBitsToFloat(metallumImageLedger.words[49]), uintBitsToFloat(metallumImageLedger.words[50]));
                vec3 hi = vec3(uintBitsToFloat(metallumImageLedger.words[52]),
                        uintBitsToFloat(metallumImageLedger.words[53]), uintBitsToFloat(metallumImageLedger.words[54]));
                vec3 inset = mode == 3u ? vec3(0.0) : vec3(0.08);
                if (!metallumImageFixtureBoxV1(origin, ray.direction, lo + inset, hi - inset)) return;
                bool blocked = mode == 2u || mode == 5u;
                vec3 blockerLo = water ? vec3(217.0, 64.0, 151.0) : vec3(243.0, 66.0, 150.0);
                vec3 blockerHi = water ? vec3(266.0, 81.0, 152.0) : vec3(247.0, 73.0, 151.0);
                if (blocked && !metallumImageFixtureBoxV1(origin, ray.direction,
                        blockerLo + vec3(0.03), blockerHi - vec3(0.03))) return;
                uint x = uint(gl_FragCoord.x), y = uint(gl_FragCoord.y);
                vec3 contribution = coefficient * hit.rgb;
                float energy = max(contribution.r, max(contribution.g, contribution.b));
                if (mode == 3u) {
                    uint index = atomicAdd(metallumImageLedger.words[4 + 32], 1u);
                    if (index >= PLAYER_RAY_CAPACITY) { metallumImageCountV1(33); return; }
                    uint p = PLAYER_HEADER_WORDS + index * PLAYER_RAY_STRIDE;
                    metallumImageLedger.words[p] = x;
                    metallumImageLedger.words[p + 1u] = y;
                    for (uint a = 0u; a < 3u; a++) {
                        // Retain the actual tracer input: converting it to world float loses
                        // enough precision near a model seam to change the reference hit.
                        metallumImageLedger.words[p + 2u + a] = floatBitsToUint(ray.origin[a]);
                        metallumImageLedger.words[p + 5u + a] = floatBitsToUint(ray.direction[a]);
                        metallumImageLedger.words[p + 8u + a] = floatBitsToUint(hitWorld[a]);
                    }
                    metallumImageLedger.words[p + 11u] = hit.a > 0.0 ? hitFlags : 0u;
                    metallumImageLedger.words[p + 12u] = floatBitsToUint(rawHit.w);
                    metallumImageLedger.words[p + 13u] = floatBitsToUint(energy);
                    metallumImageLedger.words[p + 14u] = floatBitsToUint(hit.a > 0.0 ? dot(hitWorld - origin, ray.direction) : -1.0);
                    return;
                }
                metallumImageCountV1(28);
                bool reachedTarget = hit.a > 0.0 && all(greaterThanEqual(hitWorld, lo - 0.01))
                        && all(lessThanEqual(hitWorld, hi + 0.01));
                bool reachedBlocker = hit.a > 0.0 && all(greaterThanEqual(hitWorld, blockerLo - 0.01))
                        && all(lessThanEqual(hitWorld, blockerHi + 0.01));
                bool wrong = blocked ? (!reachedBlocker || reachedTarget) : !reachedTarget;
                bool dark = !(energy > 0.0);
                if (wrong) metallumImageCountV1(29);
                if (dark) metallumImageCountV1(30);
                if (wrong || dark) {
                    uint pixel = (y << 16u) | x;
                    atomicMin(metallumImageLedger.words[4 + 31], pixel);
                    // Independent minima keep each cause tied to a pixel even when lanes race.
                    uint reason = hit.a > 0.0 ? (wrong ? 0u : 1u)
                            : rawHit.w == -1.0 ? 2u : rawHit.w == -6.0 ? 3u
                            : rawHit.w == 2.0 ? 4u : rawHit.w == -7.0 ? 5u
                            : rawHit.w == -8.0 ? 6u : rawHit.w == -3.0 ? 7u
                            : rawHit.w == 3.0 ? 9u : 8u;
                    atomicMin(metallumImageLedger.words[4 + FIRST_FAILURE_REASON + reason], pixel);
                    if (PAGED_GUARD_WITNESS_ENABLED && rawHit.w == -7.0
                            && atomicAdd(metallumImageLedger.words[PAGED_WITNESS], 1u) == 0u) {
                        // Keep the section key and sample together even when pixels race.
                        metallumImageLedger.words[PAGED_WITNESS + 1u] = pixel;
                        metallumImageLedger.words[PAGED_WITNESS + 2u] = uint(int(rawHit.x));
                        metallumImageLedger.words[PAGED_WITNESS + 3u] = uint(int(rawHit.y));
                        metallumImageLedger.words[PAGED_WITNESS + 4u] = uint(int(rawHit.z));
                        metallumImageLedger.words[PAGED_WITNESS + 5u] = uint(metallumGeometry.words[1].w);
                    }
                    if (PAGED_GUARD_WITNESS_ENABLED && wrong && hit.a > 0.0
                            && atomicAdd(metallumImageLedger.words[SURFACE_WITNESS], 1u) == 0u) {
                        uint witness = SURFACE_WITNESS;
                        metallumImageLedger.words[witness + 1u] = pixel;
                        for (uint axis = 0u; axis < 3u; axis++) {
                            metallumImageLedger.words[witness + 2u + axis] = floatBitsToUint(hitWorld[axis]);
                            metallumImageLedger.words[witness + 7u + axis] = floatBitsToUint(origin[axis]);
                            metallumImageLedger.words[witness + 10u + axis] = floatBitsToUint(ray.direction[axis]);
                        }
                        metallumImageLedger.words[witness + 5u] = hitFlags;
                        metallumImageLedger.words[witness + 6u] = uint(metallumGeometry.words[1].w);
                    }
                }
            }
            """.replace("PLAYER_RAY_CAPACITY", MAX_PLAYER_RAYS + "u")
                .replace("FIRST_FAILURE_REASON", FIRST_FAILURE_REASON_INDEX + "u")
                .replace("PAGED_GUARD_WITNESS_ENABLED", Boolean.toString(GeometryReflectionRuntime.pagedTerrainEnabled()))
                .replace("PAGED_WITNESS", PAGED_GUARD_WITNESS_WORD + "u")
                .replace("SURFACE_WITNESS", PAGED_SURFACE_WITNESS_WORD + "u")
                .replace("PLAYER_HEADER_WORDS", (HEADER_BYTES / Integer.BYTES) + "u")
                .replace("PLAYER_RAY_STRIDE", PLAYER_RAY_WORDS + "u");
    }
}
