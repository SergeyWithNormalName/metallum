package com.metallum.client.lighting.reflection.geometry;

/** Immutable source-cell bounds in block coordinates relative to that section's lower corner. */
public record GeometryReflectionCellBounds(
        float minX, float minY, float minZ,
        float maxX, float maxY, float maxZ,
        boolean known, boolean empty) {
    private static final GeometryReflectionCellBounds UNKNOWN =
            new GeometryReflectionCellBounds(0f, 0f, 0f, 0f, 0f, 0f, false, false);
    private static final GeometryReflectionCellBounds EMPTY =
            new GeometryReflectionCellBounds(0f, 0f, 0f, 0f, 0f, 0f, true, true);

    public static GeometryReflectionCellBounds unknown() { return UNKNOWN; }
    public static GeometryReflectionCellBounds emptyBounds() { return EMPTY; }

    /** A conservative open-cell intersection; boundary-only contact does not spill into a neighbor. */
    public boolean intersectsRelativeSection(int sectionX, int sectionY, int sectionZ) {
        if (!known) return true;
        if (empty) return false;
        double loX = sectionX * 16.0, loY = sectionY * 16.0, loZ = sectionZ * 16.0;
        return maxX > loX && minX < loX + 16.0
                && maxY > loY && minY < loY + 16.0
                && maxZ > loZ && minZ < loZ + 16.0;
    }

    public static final class Builder {
        private float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY, minZ = Float.POSITIVE_INFINITY;
        private float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
        private boolean invalid;
        private boolean any;

        /** Include xyz lanes of the three vertices, translated back to the owning section's local frame. */
        public void include(float[] triangle, float subtractX, float subtractY, float subtractZ) {
            if (triangle == null || triangle.length < GeometryReflectionMesh.TRIANGLE_FLOATS) {
                invalid = true;
                return;
            }
            for (int vertex = 0; vertex < 3; vertex++) {
                int offset = vertex * 4;
                float x = triangle[offset] - subtractX;
                float y = triangle[offset + 1] - subtractY;
                float z = triangle[offset + 2] - subtractZ;
                if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) {
                    invalid = true;
                    return;
                }
                minX = Math.min(minX, x); minY = Math.min(minY, y); minZ = Math.min(minZ, z);
                maxX = Math.max(maxX, x); maxY = Math.max(maxY, y); maxZ = Math.max(maxZ, z);
                any = true;
            }
        }

        public GeometryReflectionCellBounds build() {
            if (invalid) return UNKNOWN;
            if (!any) return EMPTY;
            return new GeometryReflectionCellBounds(minX, minY, minZ, maxX, maxY, maxZ, true, false);
        }
    }
}
