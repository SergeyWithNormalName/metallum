package com.metallum.client.lighting.reflection.geometry;

/** CPU boundary checks for Scene and chest census sharing the selected vertical anchor. */
public final class GeometryReflectionVerticalHysteresisTests {
    private GeometryReflectionVerticalHysteresisTests() { }

    public static void main(String[] args) {
        check(GeometryReflectionRuntime.layoutEnabled(), "geometry startup layout is required");
        GeometryReflectionScene scene = GeometryReflectionScene.global();
        Object world = new Object();
        scene.suspend();
        scene.camera(world, 0, 15.0, 0);

        if (GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.FULL) {
            fullThresholds(scene, world);
        } else {
            snappedProfilesRemainUnchanged(scene, world);
        }

        scene.suspend();
        System.out.println("GEOMETRY_REFLECTION_VERTICAL_HYSTERESIS PASS profile="
                + GeometryReflectionRuntime.profileMode());
    }

    private static void fullThresholds(GeometryReflectionScene scene, Object world) {
        int lowerBand = scene.originYForChestSources(15.0);
        check(lowerBand == -GeometryReflectionRangeConfig.HALF_Y_SECTIONS, "initial Scene and chest census anchor matches the snapped section");

        scene.camera(world, 0, 17.499, 0);
        check(scene.originYForChestSources(17.499) == lowerBand,
                "FULL holds immediately below the upper recenter threshold");
        scene.camera(world, 0, 17.5, 0);
        int upperBand = lowerBand + 1;
        check(scene.originYForChestSources(17.5) == upperBand,
                "FULL recenters at the inclusive upper 1.5-block threshold");
        scene.camera(world, 0, 17.501, 0);
        check(scene.originYForChestSources(17.501) == upperBand,
                "FULL keeps the recentered band above the upper threshold");

        scene.camera(world, 0, 16.0, 0);
        check(scene.originYForChestSources(16.0) == upperBand,
                "FULL retains the upper band while bobbing across the old section boundary");
        scene.camera(world, 0, 14.501, 0);
        check(scene.originYForChestSources(14.501) == upperBand,
                "FULL holds immediately above the lower recenter threshold");
        scene.camera(world, 0, 14.5, 0);
        check(scene.originYForChestSources(14.5) == upperBand,
                "FULL lower threshold is exclusive for downward movement");
        scene.camera(world, 0, 14.499, 0);
        check(scene.originYForChestSources(14.499) == lowerBand,
                "FULL recenters immediately below the lower 1.5-block threshold");
    }

    private static void snappedProfilesRemainUnchanged(GeometryReflectionScene scene, Object world) {
        check(GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.OFF
                        || GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.SIMPLIFIED,
                "non-FULL invocation must use OFF or SIMPLIFIED profile");
        int halfY = GeometryReflectionRangeConfig.HALF_Y_SECTIONS;
        scene.camera(world, 0, 15.999, 0);
        int belowBoundary = ((int) Math.floor(15.999) >> 4) - halfY;
        check(scene.originYForChestSources(15.999) == belowBoundary,
                "non-FULL chest census follows the snapped Scene anchor below section boundary");
        scene.camera(world, 0, 16.0, 0);
        int atBoundary = ((int) Math.floor(16.0) >> 4) - halfY;
        check(atBoundary == belowBoundary + 1
                        && scene.originYForChestSources(16.0) == atBoundary,
                "non-FULL profiles preserve immediate section-boundary recentering");
        scene.camera(world, 0, 16.001, 0);
        check(scene.originYForChestSources(16.001) == atBoundary,
                "non-FULL chest census stays aligned after the snapped recenter");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
