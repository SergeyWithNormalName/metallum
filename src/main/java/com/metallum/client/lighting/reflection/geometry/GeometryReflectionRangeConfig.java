package com.metallum.client.lighting.reflection.geometry;

/** Shared CPU, packet, and shader bounds for the selected reflection field. */
public final class GeometryReflectionRangeConfig {
    public static final int SECTION_BLOCKS = 16;
    private static final int EXPANDED_HALF_XZ_SECTIONS = parseFarFieldHalfSections(
            System.getProperty("metallum.geometryReflection.farFieldHalfSections",
                    Integer.toString(com.metallum.client.lighting.reflection.WaterReflectionConfig.getFieldWidth() / 32)));
    /** Experimental smaller field; FULL source detail and dynamic/paged admission are unchanged. */
    public static final boolean COMPACT_FULL = Boolean.getBoolean("metallum.geometryReflection.compactFull")
            && GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.FULL;
    /** OFF retains its compact 64-cell layout; expanded profiles may choose 64/128/192/256-block width. */
    public static final int HALF_XZ_SECTIONS = GeometryReflectionRuntime.profileMode()
            == GeometryReflectionRuntime.ProfileMode.OFF || COMPACT_FULL ? 2 : EXPANDED_HALF_XZ_SECTIONS;
    public static final int HALF_Y_SECTIONS = 2;
    public static final int WIDTH_XZ_SECTIONS = HALF_XZ_SECTIONS * 2;
    public static final int WIDTH_Y_SECTIONS = HALF_Y_SECTIONS * 2;
    public static final int COVERAGE_CELLS = WIDTH_XZ_SECTIONS * WIDTH_Y_SECTIONS * WIDTH_XZ_SECTIONS;
    public static final float ANCHOR_X = HALF_XZ_SECTIONS * SECTION_BLOCKS + SECTION_BLOCKS * 0.5f;
    public static final float ANCHOR_Y = HALF_Y_SECTIONS * SECTION_BLOCKS + SECTION_BLOCKS * 0.5f;
    public static final float ANCHOR_Z = ANCHOR_X;
    public static final float NEAR_SHARP_BLOCKS = 32.0f;
    /** Snapped to the center of the camera section; all geometry within 32 blocks of any camera
     * point in that section remains exact because the anchor offset is at most sqrt(3)*8 blocks. */
    public static final float FAR_SIMPLIFICATION_START_FROM_ANCHOR = 46.0f;
    public static final float FAR_SIMPLIFICATION_FULL_FROM_ANCHOR = 62.0f;
    public static final float MAX_RETAINED_SIMPLIFIED_CAMERA_DRIFT =
            FAR_SIMPLIFICATION_START_FROM_ANCHOR - NEAR_SHARP_BLOCKS;
    public static final float MAX_DISTANCE_BLOCKS = GeometryReflectionRuntime.profileMode()
            == GeometryReflectionRuntime.ProfileMode.OFF ? 64.0f : 256.0f;
    public static final int MAX_COVERAGE_STEPS = GeometryReflectionRuntime.profileMode()
            == GeometryReflectionRuntime.ProfileMode.OFF ? 16 : WIDTH_XZ_SECTIONS * 2 + WIDTH_Y_SECTIONS + 4;

    private GeometryReflectionRangeConfig() {}

    static int parseFarFieldHalfSections(String value) {
        final int parsed;
        try { parsed = Integer.parseInt(value); }
        catch (RuntimeException failure) {
            throw new IllegalArgumentException("metallum.geometryReflection.farFieldHalfSections must be 2, 4, 6, or 8", failure);
        }
        if (parsed != 2 && parsed != 4 && parsed != 6 && parsed != 8)
            throw new IllegalArgumentException("metallum.geometryReflection.farFieldHalfSections must be 2, 4, 6, or 8");
        return parsed;
    }

    public static int cellIndex(int x, int y, int z) {
        if (x < 0 || x >= WIDTH_XZ_SECTIONS || y < 0 || y >= WIDTH_Y_SECTIONS
                || z < 0 || z >= WIDTH_XZ_SECTIONS) throw new IndexOutOfBoundsException("reflection coverage cell");
        return x + WIDTH_XZ_SECTIONS * (y + WIDTH_Y_SECTIONS * z);
    }

    /** Closest-AABB distance from the snapped camera-section center, not centroid or nearest vertex. */
    public static float appearanceCoarseningWeight(float minX, float minY, float minZ,
            float maxX, float maxY, float maxZ) {
        float ax = ANCHOR_X, ay = ANCHOR_Y, az = ANCHOR_Z;
        float dx = Math.max(Math.max(minX - ax, 0.0f), ax - maxX);
        float dy = Math.max(Math.max(minY - ay, 0.0f), ay - maxY);
        float dz = Math.max(Math.max(minZ - az, 0.0f), az - maxZ);
        float distance = (float)Math.sqrt(dx * dx + dy * dy + dz * dz);
        float t = Math.max(0.0f, Math.min(1.0f,
                (distance - FAR_SIMPLIFICATION_START_FROM_ANCHOR)
                        / (FAR_SIMPLIFICATION_FULL_FROM_ANCHOR - FAR_SIMPLIFICATION_START_FROM_ANCHOR)));
        return t * t * (3.0f - 2.0f * t);
    }
}
