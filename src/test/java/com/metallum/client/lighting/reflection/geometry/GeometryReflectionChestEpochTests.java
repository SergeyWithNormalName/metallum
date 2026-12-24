package com.metallum.client.lighting.reflection.geometry;

import net.minecraft.core.SectionPos;
import java.util.concurrent.TimeUnit;

/** Terrain may arrive before chest census; every combined-source epoch needs a fresh capture. */
public final class GeometryReflectionChestEpochTests {
    public static void main(String[] args) throws Exception {
        GeometryReflectionScene scene = GeometryReflectionScene.global();
        for (int event = 0; event < 3; event++) {
            scene.suspend(); scene.worker.submit(() -> {}).get(3, TimeUnit.SECONDS);
            Object world = new Object();
            scene.camera(world, 0, 0, 0); scene.chestAtlasAvailable(true); scene.enableChestSources();
            long key = SectionPos.asLong(-GeometryReflectionRangeConfig.HALF_XZ_SECTIONS,
                    -GeometryReflectionRangeConfig.HALF_Y_SECTIONS, -GeometryReflectionRangeConfig.HALF_XZ_SECTIONS);
            if (event != 0) scene.chestSection(world, key, new float[0][]);
            var old = capture(scene, world, key);
            if (event != 0 && !scene.sourceCellProofCurrent(key, old.task(), old.sourceEpoch()))
                throw new AssertionError("Initial combined source proof must be current");
            if (event == 0) scene.chestSection(world, key, new float[0][]);
            else if (event == 1) scene.chestSection(world, key, null);
            else scene.invalidateChest(world, key);
            if (scene.sourceCellProofCurrent(key, old.task(), old.sourceEpoch()))
                throw new AssertionError("Chest epoch change must revoke old terrain authority");
            if (!scene.preloadKeys(4).contains(key))
                throw new AssertionError("Chest epoch change stranded valid terrain behind latest task: event=" + event);
            if (event != 0) scene.chestSection(world, key, new float[0][]);
            var fresh = capture(scene, world, key);
            if (!scene.sourceCellProofCurrent(key, fresh.task(), fresh.sourceEpoch()))
                throw new AssertionError("Only fresh actual terrain capture restores combined source proof");
        }
        scene.suspend();
        System.out.println("REFLECTION_CHEST_EPOCH PASS initial census / changed census / owner event / revoked-before-fresh-capture");
    }
    private static GeometryReflectionScene.Stamp capture(GeometryReflectionScene scene, Object world, long key) {
        float[] triangle = new float[36];
        triangle[0] = triangle[1] = triangle[2] = 1;
        triangle[4] = 2; triangle[5] = triangle[6] = 1;
        triangle[8] = 1; triangle[9] = 2; triangle[10] = 1;
        var stamp = scene.begin(world, key);
        scene.publish(new GeometryReflectionScene.Candidate(stamp, new float[][] {triangle}, true, null));
        return stamp;
    }
}
