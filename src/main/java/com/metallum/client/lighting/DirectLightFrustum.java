package com.metallum.client.lighting;

import com.metallum.client.renderer.temporal.FrameCapture;
import com.metallum.client.renderer.temporal.FrameState;
import com.metallum.client.renderer.temporal.Matrix4;

import java.util.List;
import java.util.Objects;

/**
 * Conservative L3 direct-light view used only to bound the per-frame GPU candidate list.
 * The persistent registry remains camera-independent for future shadow, GI and volume consumers.
 */
public final class DirectLightFrustum {
    /** Keeps a one-block halo without allowing it to displace an actually intersecting sphere. */
    public static final double GUARD_BAND_BLOCKS = 1.0;
    private static final double MINIMUM_NORMAL_LENGTH_SQUARED = 1.0e-12;
    private static final double MINIMUM_VIEW_DETERMINANT = 1.0e-9;
    private static final double ORTHONORMAL_TOLERANCE = 1.0e-3;

    enum Tier {
        INTERSECTING,
        GUARD_BAND,
        BACKGROUND
    }

    private final double cameraX;
    private final double cameraY;
    private final double cameraZ;
    private final double nearPlane;
    private final double farPlane;
    private final double[] view;
    private final Plane[] sidePlanes;
    private final boolean valid;

    /**
     * A world-space bound around the compacted source centers. The largest source radius is kept
     * separately so a section-level reject can conservatively cover every influence sphere.
     */
    record Bounds(
            double minX,
            double minY,
            double minZ,
            double maxX,
            double maxY,
            double maxZ,
            double maximumRadius
    ) {
        boolean isValid() {
            return Double.isFinite(this.minX)
                    && Double.isFinite(this.minY)
                    && Double.isFinite(this.minZ)
                    && Double.isFinite(this.maxX)
                    && Double.isFinite(this.maxY)
                    && Double.isFinite(this.maxZ)
                    && Double.isFinite(this.maximumRadius)
                    && this.maximumRadius >= 0.0
                    && this.minX <= this.maxX
                    && this.minY <= this.maxY
                    && this.minZ <= this.maxZ;
        }
    }

    private DirectLightFrustum(
            final FrameState.CameraPosition camera,
            final Matrix4 view,
            final Matrix4 projection,
            final double nearPlane,
            final double farPlane
    ) {
        this.cameraX = camera.x();
        this.cameraY = camera.y();
        this.cameraZ = camera.z();
        this.nearPlane = nearPlane;
        this.farPlane = farPlane;
        this.view = view.elements();
        double[] projectionElements = projection.elements();
        this.sidePlanes = sidePlanes(projectionElements);
        this.valid = validViewRotation(this.view) && validPlanes(this.sidePlanes);
    }

    public static DirectLightFrustum from(final FrameCapture capture) {
        Objects.requireNonNull(capture, "capture");
        FrameState.Transforms transforms = capture.transforms();
        return new DirectLightFrustum(
                capture.cameraPosition(),
                transforms.unjitteredView(),
                transforms.unjitteredProjection(),
                capture.nearPlane(),
                capture.farPlane()
        );
    }

    double cameraX() {
        return this.cameraX;
    }

    double cameraY() {
        return this.cameraY;
    }

    double cameraZ() {
        return this.cameraZ;
    }

    /** Signed clearance of a world position from the nearest frustum plane, in blocks. */
    double interiorMargin(final double x, final double y, final double z) {
        if (!this.valid) {
            return Double.NEGATIVE_INFINITY;
        }
        double relativeX = x - this.cameraX;
        double relativeY = y - this.cameraY;
        double relativeZ = z - this.cameraZ;
        double viewX = this.view[0] * relativeX + this.view[4] * relativeY + this.view[8] * relativeZ;
        double viewY = this.view[1] * relativeX + this.view[5] * relativeY + this.view[9] * relativeZ;
        double viewZ = this.view[2] * relativeX + this.view[6] * relativeY + this.view[10] * relativeZ;
        // The capture already validates an orthonormal view rotation.
        double margin = Math.min(-viewZ - this.nearPlane, this.farPlane + viewZ);
        for (Plane plane : this.sidePlanes) {
            double distance = (plane.x * viewX + plane.y * viewY + plane.z * viewZ + plane.w)
                    / plane.normalLength;
            margin = Math.min(margin, distance);
        }
        return margin;
    }

    Tier classify(final AdvancedLight light) {
        Objects.requireNonNull(light, "light");
        if (!this.valid) {
            // Invalid view data must never create a dark frame.
            return Tier.INTERSECTING;
        }
        double relativeX = light.x() - this.cameraX;
        double relativeY = light.y() - this.cameraY;
        double relativeZ = light.z() - this.cameraZ;
        double viewX = this.view[0] * relativeX
                + this.view[4] * relativeY
                + this.view[8] * relativeZ;
        double viewY = this.view[1] * relativeX
                + this.view[5] * relativeY
                + this.view[9] * relativeZ;
        double viewZ = this.view[2] * relativeX
                + this.view[6] * relativeY
                + this.view[10] * relativeZ;
        if (!Double.isFinite(viewX) || !Double.isFinite(viewY) || !Double.isFinite(viewZ)) {
            return Tier.INTERSECTING;
        }
        if (this.intersects(viewX, viewY, viewZ, light.radius())) {
            return Tier.INTERSECTING;
        }
        if (this.intersects(
                viewX,
                viewY,
                viewZ,
                light.radius() + GUARD_BAND_BLOCKS
        )) {
            return Tier.GUARD_BAND;
        }
        return Tier.BACKGROUND;
    }

    /**
     * Builds the cached broadphase bounds from the already-compacted frame sources. Invalid
     * source data returns null, which deliberately disables the section reject.
     */
    static Bounds boundsOf(final List<AdvancedLight> lights) {
        Objects.requireNonNull(lights, "lights");
        if (lights.isEmpty()) {
            return null;
        }

        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        double maxZ = Double.NEGATIVE_INFINITY;
        double maximumRadius = 0.0;
        for (AdvancedLight light : lights) {
            if (light == null
                    || !Double.isFinite(light.x())
                    || !Double.isFinite(light.y())
                    || !Double.isFinite(light.z())
                    || !Float.isFinite(light.radius())
                    || light.radius() < 0.0F) {
                return null;
            }
            minX = Math.min(minX, light.x());
            minY = Math.min(minY, light.y());
            minZ = Math.min(minZ, light.z());
            maxX = Math.max(maxX, light.x());
            maxY = Math.max(maxY, light.y());
            maxZ = Math.max(maxZ, light.z());
            maximumRadius = Math.max(maximumRadius, light.radius());
        }
        return new Bounds(minX, minY, minZ, maxX, maxY, maxZ, maximumRadius);
    }

    /**
     * Returns false only when the whole source-bound box, expanded by every source radius and
     * the existing direct-light guard band, is outside one frustum plane. This is a reject-only
     * broadphase; exact per-light tier classification remains authoritative for every kept box.
     */
    boolean mayIntersect(final Bounds bounds) {
        if (!this.valid || bounds == null || !bounds.isValid()) {
            // Bad or unknown metadata must never darken the frame.
            return true;
        }

        double halfX = (bounds.maxX() - bounds.minX()) * 0.5;
        double halfY = (bounds.maxY() - bounds.minY()) * 0.5;
        double halfZ = (bounds.maxZ() - bounds.minZ()) * 0.5;
        if (!Double.isFinite(halfX) || !Double.isFinite(halfY) || !Double.isFinite(halfZ)) {
            return true;
        }
        // Round box extents outward. The small coordinate-scale pad covers finite subtraction
        // and view-transform rounding at large world coordinates; it can only retain extra work.
        halfX = Math.nextUp(halfX);
        halfY = Math.nextUp(halfY);
        halfZ = Math.nextUp(halfZ);
        double centerX = bounds.minX() + halfX;
        double centerY = bounds.minY() + halfY;
        double centerZ = bounds.minZ() + halfZ;
        double relativeX = centerX - this.cameraX;
        double relativeY = centerY - this.cameraY;
        double relativeZ = centerZ - this.cameraZ;
        double viewX = this.view[0] * relativeX
                + this.view[4] * relativeY
                + this.view[8] * relativeZ;
        double viewY = this.view[1] * relativeX
                + this.view[5] * relativeY
                + this.view[9] * relativeZ;
        double viewZ = this.view[2] * relativeX
                + this.view[6] * relativeY
                + this.view[10] * relativeZ;
        double viewHalfX = Math.abs(this.view[0]) * halfX
                + Math.abs(this.view[4]) * halfY
                + Math.abs(this.view[8]) * halfZ;
        double viewHalfY = Math.abs(this.view[1]) * halfX
                + Math.abs(this.view[5]) * halfY
                + Math.abs(this.view[9]) * halfZ;
        double viewHalfZ = Math.abs(this.view[2]) * halfX
                + Math.abs(this.view[6]) * halfY
                + Math.abs(this.view[10]) * halfZ;
        if (!Double.isFinite(viewX) || !Double.isFinite(viewY) || !Double.isFinite(viewZ)
                || !Double.isFinite(viewHalfX)
                || !Double.isFinite(viewHalfY)
                || !Double.isFinite(viewHalfZ)) {
            return true;
        }

        double coordinateScale = Math.max(
                Math.max(Math.max(Math.abs(bounds.minX()), Math.abs(bounds.minY())),
                        Math.abs(bounds.minZ())),
                Math.max(Math.max(Math.abs(bounds.maxX()), Math.abs(bounds.maxY())),
                        Math.max(Math.abs(bounds.maxZ()),
                                Math.max(Math.abs(this.cameraX),
                                        Math.max(Math.abs(this.cameraY), Math.abs(this.cameraZ)))))
        );
        double roundingPad = Math.ulp(coordinateScale) * 64.0;
        double expandedRadius = bounds.maximumRadius()
                + GUARD_BAND_BLOCKS
                + roundingPad;
        if (!Double.isFinite(roundingPad) || !Double.isFinite(expandedRadius)) {
            return true;
        }

        double centerDepth = -viewZ;
        double farthestDepth = centerDepth + viewHalfZ;
        double nearestDepth = centerDepth - viewHalfZ;
        if (!Double.isFinite(farthestDepth) || !Double.isFinite(nearestDepth)) {
            return true;
        }
        if (farthestDepth + expandedRadius < this.nearPlane - roundingPad
                || nearestDepth - expandedRadius > this.farPlane + roundingPad) {
            return false;
        }

        for (Plane plane : this.sidePlanes) {
            double centerDistance = plane.x * viewX
                    + plane.y * viewY
                    + plane.z * viewZ
                    + plane.w;
            double boundSupport = Math.abs(plane.x) * viewHalfX
                    + Math.abs(plane.y) * viewHalfY
                    + Math.abs(plane.z) * viewHalfZ;
            double maximumDistance = centerDistance + boundSupport;
            double outsideLimit = -expandedRadius * plane.normalLength;
            if (!Double.isFinite(maximumDistance) || !Double.isFinite(outsideLimit)) {
                return true;
            }
            double planePad = Math.max(
                    roundingPad * plane.normalLength,
                    Math.ulp(Math.max(Math.abs(maximumDistance), Math.abs(outsideLimit))) * 64.0
            );
            if (!Double.isFinite(planePad)) {
                return true;
            }
            if (maximumDistance < outsideLimit - planePad) {
                return false;
            }
        }
        return true;
    }

    private boolean intersects(
            final double viewX,
            final double viewY,
            final double viewZ,
            final double radius
    ) {
        double centerDepth = -viewZ;
        if (centerDepth + radius <= this.nearPlane
                || centerDepth - radius > this.farPlane) {
            return false;
        }
        for (Plane plane : this.sidePlanes) {
            double distance = plane.x * viewX + plane.y * viewY + plane.z * viewZ + plane.w;
            if (!Double.isFinite(distance)) {
                return true;
            }
            if (distance < -radius * plane.normalLength) {
                return false;
            }
        }
        return true;
    }

    private static Plane[] sidePlanes(final double[] projection) {
        double rowX0 = projection[0];
        double rowX1 = projection[4];
        double rowX2 = projection[8];
        double rowX3 = projection[12];
        double rowY0 = projection[1];
        double rowY1 = projection[5];
        double rowY2 = projection[9];
        double rowY3 = projection[13];
        double rowW0 = projection[3];
        double rowW1 = projection[7];
        double rowW2 = projection[11];
        double rowW3 = projection[15];
        return new Plane[] {
                new Plane(rowW0 + rowX0, rowW1 + rowX1, rowW2 + rowX2, rowW3 + rowX3),
                new Plane(rowW0 - rowX0, rowW1 - rowX1, rowW2 - rowX2, rowW3 - rowX3),
                new Plane(rowW0 + rowY0, rowW1 + rowY1, rowW2 + rowY2, rowW3 + rowY3),
                new Plane(rowW0 - rowY0, rowW1 - rowY1, rowW2 - rowY2, rowW3 - rowY3)
        };
    }

    private static boolean validPlanes(final Plane[] planes) {
        for (Plane plane : planes) {
            if (!Double.isFinite(plane.normalLength)
                    || plane.normalLength * plane.normalLength
                    <= MINIMUM_NORMAL_LENGTH_SQUARED) {
                return false;
            }
        }
        return true;
    }

    private static boolean validViewRotation(final double[] matrix) {
        double determinant = matrix[0] * (matrix[5] * matrix[10] - matrix[9] * matrix[6])
                - matrix[4] * (matrix[1] * matrix[10] - matrix[9] * matrix[2])
                + matrix[8] * (matrix[1] * matrix[6] - matrix[5] * matrix[2]);
        if (!Double.isFinite(determinant)
                || Math.abs(determinant) <= MINIMUM_VIEW_DETERMINANT
                || Math.abs(Math.abs(determinant) - 1.0) > ORTHONORMAL_TOLERANCE) {
            return false;
        }
        double firstLengthSquared = squaredLength(matrix[0], matrix[1], matrix[2]);
        double secondLengthSquared = squaredLength(matrix[4], matrix[5], matrix[6]);
        double thirdLengthSquared = squaredLength(matrix[8], matrix[9], matrix[10]);
        return Math.abs(firstLengthSquared - 1.0) <= ORTHONORMAL_TOLERANCE
                && Math.abs(secondLengthSquared - 1.0) <= ORTHONORMAL_TOLERANCE
                && Math.abs(thirdLengthSquared - 1.0) <= ORTHONORMAL_TOLERANCE
                && Math.abs(dot(
                        matrix[0], matrix[1], matrix[2],
                        matrix[4], matrix[5], matrix[6]
                )) <= ORTHONORMAL_TOLERANCE
                && Math.abs(dot(
                        matrix[0], matrix[1], matrix[2],
                        matrix[8], matrix[9], matrix[10]
                )) <= ORTHONORMAL_TOLERANCE
                && Math.abs(dot(
                        matrix[4], matrix[5], matrix[6],
                        matrix[8], matrix[9], matrix[10]
                )) <= ORTHONORMAL_TOLERANCE;
    }

    private static double squaredLength(final double x, final double y, final double z) {
        return x * x + y * y + z * z;
    }

    private static double dot(
            final double leftX,
            final double leftY,
            final double leftZ,
            final double rightX,
            final double rightY,
            final double rightZ
    ) {
        return leftX * rightX + leftY * rightY + leftZ * rightZ;
    }

    private static final class Plane {
        private final double x;
        private final double y;
        private final double z;
        private final double w;
        private final double normalLength;

        private Plane(final double x, final double y, final double z, final double w) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.w = w;
            this.normalLength = Math.sqrt(x * x + y * y + z * z);
        }
    }
}
