package com.metallum.client.lighting.reflection.geometry;

import java.lang.reflect.Field;

/** Run in three fresh JVMs: profile off, full, and simplified. */
public final class GeometryReflectionRangeShaderContractTests {
    private GeometryReflectionRangeShaderContractTests() {}

    public static void main(String[] args) throws Exception {
        var profile = GeometryReflectionRuntime.profileMode();
        if (java.util.Arrays.asList(args).contains("--require-full-default")) {
            check(profile == GeometryReflectionRuntime.ProfileMode.FULL, "integrated geometry profile defaults to FULL");
            check(GeometryReflectionRangeConfig.HALF_XZ_SECTIONS == 4, "integrated field defaults to half-4");
            check(!GeometryReflectionFarVoxelProxy.ENABLED, "far voxel proxy is disabled by default");
        }
        boolean lab = profile != GeometryReflectionRuntime.ProfileMode.OFF;
        int expandedHalf = GeometryReflectionRangeConfig.parseFarFieldHalfSections(
                System.getProperty("metallum.geometryReflection.farFieldHalfSections", "4"));
        for (String invalid : new String[]{"", "1", "5", "9", "4.0", "bad"}) {
            try { GeometryReflectionRangeConfig.parseFarFieldHalfSections(invalid);
                throw new AssertionError("accepted invalid far-field size " + invalid);
            } catch (IllegalArgumentException expected) {}
        }
        check(GeometryReflectionRangeConfig.parseFarFieldHalfSections("2")==2
                && GeometryReflectionRangeConfig.parseFarFieldHalfSections("4")==4
                && GeometryReflectionRangeConfig.parseFarFieldHalfSections("6")==6
                && GeometryReflectionRangeConfig.parseFarFieldHalfSections("8")==8,
                "valid expanded far-field sizes");
        boolean compact = GeometryReflectionRangeConfig.COMPACT_FULL;
        if (java.util.Arrays.asList(args).contains("--require-compact-full")) {
            check(compact && profile == GeometryReflectionRuntime.ProfileMode.FULL, "compact FULL admitted");
            check(GeometryReflectionDynamicModels.active(), "dynamic models remain active");
            try (var startup = GeometryReflectionRuntime.beginMetalStartup()) {
                check(GeometryReflectionRuntime.pagedTerrainEnabled(), "paged terrain remains active");
                check(GeometryReflectionRuntime.cellLookupEnabled(), "paged cell index remains active");
            }
            check(!GeometryReflectionFarVoxelProxy.ENABLED, "compact field retains exact detail");
            check(GeometryReflectionRangeConfig.MAX_COVERAGE_STEPS >= 4 + 4 + 4,
                    "DDA covers all distinct axis crossings");
        }
        int widthXZ = lab && !compact ? expandedHalf * 2 : 4;
        int cells = widthXZ * 4 * widthXZ;
        int distance = lab ? 256 : 64;
        int header = 2 + (cells + 3) / 4;
        int triangles = lab ? 1048576 : 32768;
        check(GeometryReflectionRangeConfig.HALF_XZ_SECTIONS == (lab && !compact ? expandedHalf : 2), "profile horizontal half-width");
        check(GeometryReflectionRangeConfig.COVERAGE_CELLS == cells, "profile coverage count");
        check(GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS == widthXZ, "profile horizontal width");
        check(GeometryReflectionRangeConfig.MAX_DISTANCE_BLOCKS == distance, "profile ray limit");
        check(GeometryReflectionBvh.HEADER_VECTORS == header, "profile packet header");
        check(GeometryReflectionBvh.MAX_TRIANGLES == triangles, "profile full/simplified shared cap");
        check(GeometryReflectionRangeConfig.cellIndex(widthXZ - 1, 3, widthXZ - 1) == cells - 1,
                "last coverage cell mapping");

        // The section-center anchor can be up to sqrt(3)*8 blocks from the player. Preserve full
        // appearance for any source surface within 32 blocks of the player in that section.
        float worstNear = 32.0f + (float)Math.sqrt(3.0 * 8.0 * 8.0);
        check(GeometryReflectionRangeConfig.appearanceCoarseningWeight(
                GeometryReflectionRangeConfig.ANCHOR_X + worstNear - 0.001f,
                GeometryReflectionRangeConfig.ANCHOR_Y,
                GeometryReflectionRangeConfig.ANCHOR_Z,
                GeometryReflectionRangeConfig.ANCHOR_X + worstNear - 0.001f,
                GeometryReflectionRangeConfig.ANCHOR_Y,
                GeometryReflectionRangeConfig.ANCHOR_Z) == 0f, "near 32-block appearance guarantee");
        float mid = (GeometryReflectionRangeConfig.FAR_SIMPLIFICATION_START_FROM_ANCHOR
                + GeometryReflectionRangeConfig.FAR_SIMPLIFICATION_FULL_FROM_ANCHOR) * 0.5f;
        float midWeight = GeometryReflectionRangeConfig.appearanceCoarseningWeight(
                GeometryReflectionRangeConfig.ANCHOR_X + mid, GeometryReflectionRangeConfig.ANCHOR_Y,
                GeometryReflectionRangeConfig.ANCHOR_Z, GeometryReflectionRangeConfig.ANCHOR_X + mid,
                GeometryReflectionRangeConfig.ANCHOR_Y, GeometryReflectionRangeConfig.ANCHOR_Z);
        check(Math.abs(midWeight - 0.5f) < 1.0e-5f, "smooth transition midpoint");
        check(GeometryReflectionRangeConfig.appearanceCoarseningWeight(
                GeometryReflectionRangeConfig.ANCHOR_X + GeometryReflectionRangeConfig.FAR_SIMPLIFICATION_FULL_FROM_ANCHOR + 1,
                GeometryReflectionRangeConfig.ANCHOR_Y, GeometryReflectionRangeConfig.ANCHOR_Z,
                GeometryReflectionRangeConfig.ANCHOR_X + GeometryReflectionRangeConfig.FAR_SIMPLIFICATION_FULL_FROM_ANCHOR + 1,
                GeometryReflectionRangeConfig.ANCHOR_Y, GeometryReflectionRangeConfig.ANCHOR_Z) == 1f,
                "fully coarse beyond transition");

        boolean[] known = new boolean[cells];
        known[0] = true;
        if (lab && cells > 64) known[64] = true;
        known[cells - 1] = true;
        float[] triangle = new float[36];
        triangle[0] = 0; triangle[1] = 0; triangle[2] = 0;
        triangle[4] = 1; triangle[5] = 0; triangle[6] = 0;
        triangle[8] = 0; triangle[9] = 1; triangle[10] = 0;
        float[] packet = GeometryReflectionBvh.build(new float[][] {triangle}, 0, 0, 0, known, 7);
        check(packet[8] == 1f && packet[8 + cells - 1] == 1f, "packed coverage endpoints");
        if (lab && cells > 64) check(packet[8 + 64] == 1f, "mask crosses old 64-cell boundary");
        check((int)packet[4] == 1 && (int)packet[5] == header + 3, "node and triangle offsets follow variable header");

        String shader = query();
        check(!shader.contains("METALLUM_GEOMETRY_WIDTH_XZ") && !shader.contains("METALLUM_GEOMETRY_WIDTH_Y")
                && !shader.contains("METALLUM_GEOMETRY_MAX_DISTANCE")
                && !shader.contains("METALLUM_GEOMETRY_MAX_COVERAGE_STEPS"), "all shader config markers are expanded");
        check(shader.contains("cell.x >= " + widthXZ) && shader.contains("cell.y >= 4"), "shader DDA uses profile dimensions");
        check(shader.contains("int key = cell.x + " + widthXZ + " * (cell.y + 4 * cell.z)"), "shader DDA key matches CPU packet");
        check(shader.contains("edge > " + distance + ".0") || shader.contains("edge > " + distance + ".0f"), "shader DDA uses profile distance");
        check(shader.contains("i < " + GeometryReflectionRangeConfig.MAX_COVERAGE_STEPS), "shader DDA step ceiling matches field");
        check(shader.contains("visits < nodeCount && node < nodeCount") && !shader.contains("visits < 4096")
                        && shader.contains("escape <= node || escape > nodeCount"),
                "triangle traversal completes a monotonic walk bounded by the actual packed tree");
        check(shader.contains("visits < count && node < count")
                        && shader.contains("escape <= node || escape > count")
                        && shader.contains("if (node >= count) return found;"),
                "guard traversal completes a monotonic walk bounded by the actual packed tree");
        check(shader.contains("bvec3 parallel = equal(d, vec3(0.0));")
                        && shader.contains("if (stepCell[axis] < 0 && o[axis] == float(cell[axis]) * 16.0)")
                        && shader.contains("bvec3 crossAxis = equal(next, vec3(edge));"),
                "axis-aligned rays and corner crossings do not consult cells behind their origin or path");
        check(shader.contains("if ((int(flags) & 8) != 0)"), "chest atlas path remains distinct");
        check(shader.contains("if ((flags & (64 | 256)) != 0) return uv"), "coarse representative UV bypasses Sodium shrink correction");
        check(shader.contains("if ((int(flags) & (64 | 256)) != 0)")
                && shader.contains("textureLod(u_BlockTex,uv,0.0)"), "fully coarse surfaces use one representative texture tap");
        check(shader.contains("return metallumGeometrySampleV2(uv,du,dv)"), "near and transition keep original filtered sampler");
        check(shader.contains("int n = " + header + " + node * 3"), "point shader node offset matches packet header");
        check(shader.contains("sourceFlags & 128") && shader.contains("sourceFlags & 64")
                && shader.contains("sourceFlags & 256") && shader.contains("hitTier = 257.0"),
                "shader assigns a distinct hit tier to deliberate far voxel proxies");
        check(shader.contains("METALLUM_GEOMETRY_ANCHOR_") == false, "shader anchor markers are expanded");
        String filtered = GeometryReflectionRoughnessFilter.shaderHelpers(false);
        check(filtered.contains("int n=" + header + "+node*3"), "roughness shader node offset matches packet header");
        check(filtered.contains("metallumGeometrySourceSampleV3(uvLight.xy,du,dv,metallumGeometry.words[t+8].w)"),
                "roughness winners share one-tap far sampler branch");
        check(filtered.contains("metallumGeometrySourceSampleV3(uv,du,dv,metallumGeometry.words[t+8].w)"),
                "roughness alpha and overlay checks use source sampler branch");
        check(!filtered.contains("METALLUM_GEOMETRY_HEADER_VECTORS"), "roughness header marker is expanded");

        System.out.println("GeometryReflectionRangeShaderContractTests PASS profile=" + profile
                + " cells=" + cells + " header_vectors=" + header + " triangles_cap=" + triangles
                + " max_distance=" + distance);
    }

    private static String query() throws Exception {
        Field field = GeometryReflectionShader.class.getDeclaredField("QUERY");
        field.setAccessible(true);
        return (String)field.get(null);
    }
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
