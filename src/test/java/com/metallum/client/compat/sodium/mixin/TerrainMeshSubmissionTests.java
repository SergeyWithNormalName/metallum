package com.metallum.client.compat.sodium.mixin;

import com.metallum.client.voxel.VoxelClipmapController;
import com.metallum.client.voxel.VoxelSectionCandidate;
import net.minecraft.core.SectionPos;

/** A same-frame reflection preload must not supersede the mesh Sodium will accept. */
public final class TerrainMeshSubmissionTests {
    private static final class Owner extends GeometryReflectionSectionMixin {}

    private TerrainMeshSubmissionTests() {}

    public static void run() {
        Object world = new Object();
        long key = SectionPos.asLong(4, 0, -11);
        Owner section = new Owner();
        section.metallum$geometryBind(world, key);
        require(!section.metallum$hasTerrainMeshTaskAt(0), "first frame already occupied");
        VoxelClipmapController voxels = new VoxelClipmapController();
        try {
            var first = voxels.beginSectionTask(world, "minecraft:overworld", key);
            section.metallum$noteTerrainMeshTask(3);
            section.metallum$geometryBind(world, key);
            if (!section.metallum$hasTerrainMeshTaskAt(3)) {
                voxels.beginSectionTask(world, "minecraft:overworld", key);
            }
            require(voxels.publishAccepted(VoxelSectionCandidate.empty(first)),
                    "preload consumed ownership of the accepted terrain output");
            require(!section.metallum$hasTerrainMeshTaskAt(4), "preload cannot retry on the next frame");
            var later = voxels.beginSectionTask(world, "minecraft:overworld", key);
            section.metallum$noteTerrainMeshTask(4);
            require(voxels.publishAccepted(VoxelSectionCandidate.empty(later)), "later mesh rejected");
            require(section.metallum$hasTerrainMeshTaskAt(4), "later task missing");
            section.metallum$geometryBind(world, key + 1);
            require(!section.metallum$hasTerrainMeshTaskAt(4), "different section inherited a task");
            section.metallum$noteTerrainMeshTask(Integer.MIN_VALUE);
            require(section.metallum$hasTerrainMeshTaskAt(Integer.MIN_VALUE), "wrapped frame missing");
            section.metallum$geometryBind(new Object(), key + 1);
            require(!section.metallum$hasTerrainMeshTaskAt(Integer.MIN_VALUE), "different world inherited a task");
        } finally {
            voxels.closeWorld(world);
        }
    }

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
