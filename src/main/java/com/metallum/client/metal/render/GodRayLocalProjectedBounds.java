package com.metallum.client.metal.render;

import org.joml.Matrix4fc;

/** Conservative screen-space bounds for the finite support sphere of local God Rays. */
final class GodRayLocalProjectedBounds {
    private static final float MATRIX_EPSILON = 1.0e-6f;

    private GodRayLocalProjectedBounds() {
    }

    static Rect projectSphere(
            final Matrix4fc projection,
            final float centerX,
            final float centerY,
            final float centerZ,
            final float radius,
            final double nearPlane,
            final int width,
            final int height,
            final int padding
    ) {
        if (width <= 0 || height <= 0) {
            return new Rect(0, 0, 0, 0);
        }
        Rect full = Rect.full(width, height);
        if (projection == null || !finite(centerX, centerY, centerZ, radius)
                || !(radius > 0.0f) || !Double.isFinite(nearPlane) || nearPlane < 0.0) {
            return full;
        }

        // The helper below is exact for the perspective matrices used by the
        // renderer (including an off-axis frustum). Unrecognized projections
        // fail open to full screen so bounds can never remove valid radiance.
        float wFromZ = projection.get(2, 3);
        if (!Float.isFinite(wFromZ) || Math.abs(wFromZ) < MATRIX_EPSILON
                || Math.abs(projection.get(0, 0)) < MATRIX_EPSILON
                || Math.abs(projection.get(1, 1)) < MATRIX_EPSILON
                || !nearZero(projection.get(0, 3)) || !nearZero(projection.get(1, 3))
                || !nearZero(projection.get(3, 3))
                || !nearZero(projection.get(1, 0)) || !nearZero(projection.get(0, 1))
                || !nearZero(projection.get(3, 0)) || !nearZero(projection.get(3, 1))) {
            return full;
        }

        float forwardSign = Math.copySign(1.0f, wFromZ);
        float depth = forwardSign * centerZ;
        if (!Float.isFinite(depth)) {
            return full;
        }
        if (depth + radius <= 0.0f) {
            return new Rect(0, 0, 0, 0);
        }

        double centerDistanceSquared = (double) centerX * centerX
                + (double) centerY * centerY + (double) centerZ * centerZ;
        if (centerDistanceSquared <= (double) radius * radius
                || depth - radius <= nearPlane) {
            // A camera inside the sphere sees support in every direction. A
            // sphere touching the near plane can project without a stable
            // finite tangent bound, so keep every pixel in that case too.
            return full;
        }

        double[] horizontal = tangentSlopes(centerX, depth, radius);
        double[] vertical = tangentSlopes(centerY, depth, radius);
        if (horizontal == null || vertical == null) {
            return full;
        }

        float inverseWScale = 1.0f / Math.abs(wFromZ);
        float xScale = projection.get(0, 0) * inverseWScale;
        float yScale = projection.get(1, 1) * inverseWScale;
        float xOffset = projection.get(2, 0) * forwardSign * inverseWScale;
        float yOffset = projection.get(2, 1) * forwardSign * inverseWScale;
        if (!finite(xScale, yScale, xOffset, yOffset)) {
            return full;
        }

        double minNdcX = Math.min(xScale * horizontal[0] + xOffset,
                xScale * horizontal[1] + xOffset);
        double maxNdcX = Math.max(xScale * horizontal[0] + xOffset,
                xScale * horizontal[1] + xOffset);
        double minNdcY = Math.min(yScale * vertical[0] + yOffset,
                yScale * vertical[1] + yOffset);
        double maxNdcY = Math.max(yScale * vertical[0] + yOffset,
                yScale * vertical[1] + yOffset);
        if (!Double.isFinite(minNdcX) || !Double.isFinite(maxNdcX)
                || !Double.isFinite(minNdcY) || !Double.isFinite(maxNdcY)) {
            return full;
        }

        double left = (minNdcX * 0.5 + 0.5) * width;
        double right = (maxNdcX * 0.5 + 0.5) * width;
        // Terrain flips clip Y before Metal's top-origin viewport transform.
        double top = (minNdcY * 0.5 + 0.5) * height;
        double bottom = (maxNdcY * 0.5 + 0.5) * height;
        int guard = Math.max(0, padding);
        int x0 = clampFloor(left - guard, width);
        int x1 = clampCeil(right + guard, width);
        int y0 = clampFloor(top - guard, height);
        int y1 = clampCeil(bottom + guard, height);
        if (x1 <= x0 || y1 <= y0) {
            return new Rect(0, 0, 0, 0);
        }
        return new Rect(x0, y0, x1 - x0, y1 - y0);
    }

    private static double[] tangentSlopes(final double center, final double depth, final double radius) {
        double denominator = depth * depth - radius * radius;
        double radicand = depth * depth + center * center - radius * radius;
        if (!(denominator > 0.0) || !(radicand >= 0.0)
                || !Double.isFinite(denominator) || !Double.isFinite(radicand)) {
            return null;
        }
        double tangentOffset = radius * Math.sqrt(radicand);
        double base = center * depth;
        double first = (base - tangentOffset) / denominator;
        double second = (base + tangentOffset) / denominator;
        return Double.isFinite(first) && Double.isFinite(second)
                ? new double[]{first, second} : null;
    }

    private static int clampFloor(final double value, final int maximum) {
        if (value <= 0.0) return 0;
        if (value >= maximum) return maximum;
        return (int) Math.floor(value);
    }

    private static int clampCeil(final double value, final int maximum) {
        if (value <= 0.0) return 0;
        if (value >= maximum) return maximum;
        return (int) Math.ceil(value);
    }

    private static boolean nearZero(final float value) {
        return Float.isFinite(value) && Math.abs(value) <= MATRIX_EPSILON;
    }

    private static boolean finite(final float... values) {
        for (float value : values) {
            if (!Float.isFinite(value)) return false;
        }
        return true;
    }

    record Rect(int x, int y, int width, int height) {
        static Rect full(final int width, final int height) {
            return new Rect(0, 0, width, height);
        }

        Rect union(final Rect other) {
            if (this.isEmpty()) return other;
            if (other.isEmpty()) return this;
            int x0 = Math.min(this.x, other.x);
            int y0 = Math.min(this.y, other.y);
            int x1 = Math.max(this.x + this.width, other.x + other.width);
            int y1 = Math.max(this.y + this.height, other.y + other.height);
            return new Rect(x0, y0, x1 - x0, y1 - y0);
        }

        boolean isEmpty() {
            return this.width == 0 || this.height == 0;
        }
    }
}
