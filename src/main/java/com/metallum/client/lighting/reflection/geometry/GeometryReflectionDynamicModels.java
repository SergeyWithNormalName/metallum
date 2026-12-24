package com.metallum.client.lighting.reflection.geometry;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.SectionPos;

/** Small same-frame model packet, independent of accepted Sodium terrain sections. */
public final class GeometryReflectionDynamicModels {
    public static final int BUFFER_SLOT = 9;
    static final int LAYER_EXTENT_HEADER_VECTOR = 3;
    private static final int LAYER_MASK_HEADER_FLOAT = 8;
    public static final int MAX_FLOATS = (GeometryReflectionBvh.HEADER_VECTORS
            + GeometryReflectionModelCapture.MAX_TRIANGLES_PER_FRAME
                    * (2 * GeometryReflectionBvh.NODE_VECTORS + GeometryReflectionBvh.TRIANGLE_VECTORS)) * 4;
    private static final boolean[] UNUSED_COVERAGE = new boolean[GeometryReflectionRangeConfig.COVERAGE_CELLS];

    public record Packet(float[] packed, String modelTextureId,
            List<GeometryReflectionEntityTextureArray.Material> materials) { }

    private GeometryReflectionDynamicModels() { }

    public static boolean active() {
        return GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.FULL
                && GeometryReflectionModelCapture.entityTextureArrayEnabled();
    }

    /** The caller must pair this packet with the same origin and world as the terrain packet. */
    public static Packet build(GeometryReflectionModelCapture.Snapshot source,
            int originBlockX, int originBlockY, int originBlockZ) {
        var materials = materials(source);
        return build(source, originBlockX, originBlockY, originBlockZ, materials, (1 << materials.size()) - 1);
    }

    public static List<GeometryReflectionEntityTextureArray.Material> materials(
            GeometryReflectionModelCapture.Snapshot source) {
        return GeometryReflectionModelCapture.selectedMaterials(source);
    }

    /** A material upload miss must suppress every part of the same owner for this submit. */
    public static Packet build(GeometryReflectionModelCapture.Snapshot source, int originBlockX, int originBlockY,
            int originBlockZ, List<GeometryReflectionEntityTextureArray.Material> materials, int boundMask) {
        return buildForUpload(source, originBlockX, originBlockY, originBlockZ, materials, boundMask, null);
    }

    /** With scratch, copy only usedFloats() to a free GPU slot before the next call. Never publish this staging array. */
    public static Packet buildForUpload(GeometryReflectionModelCapture.Snapshot source, int originBlockX, int originBlockY,
            int originBlockZ, List<GeometryReflectionEntityTextureArray.Material> materials, int boundMask,
            GeometryReflectionBvh.ModelScratch scratch) {
        if (source == null || source.worldIdentity() == null || source.sources().isEmpty()) return null;

        Set<String> incomplete = incompleteOwners(source, materials, boundMask);
        List<GeometryReflectionBvh.SourceMesh> meshes = new ArrayList<>(source.sources().size());
        int triangleCount = 0;
        for (GeometryReflectionModelCapture.Source model : source.sources()) {
            if (incomplete.contains(model.owner())) continue;
            if (model.triangleCount() == 0
                    || model.triangleCount() > GeometryReflectionModelCapture.MAX_TRIANGLES_PER_FRAME - triangleCount)
                continue;
            // The resident slice can differ from the captured slot after uploads or removals.
            int layer = model.textureId() == null ? -1
                    : GeometryReflectionEntityTextureArray.materialLayer(materials, model.material());
            long key = model.sectionKey();
            var mesh = model.dynamicMesh(SectionPos.sectionToBlockCoord(SectionPos.x(key)) - originBlockX,
                    SectionPos.sectionToBlockCoord(SectionPos.y(key)) - originBlockY,
                    SectionPos.sectionToBlockCoord(SectionPos.z(key)) - originBlockZ, layer);
            if (mesh == null) continue;
            meshes.add(mesh);
            triangleCount += model.triangleCount();
        }
        if (triangleCount == 0) return null;

        float[] packed = GeometryReflectionBvh.build(meshes, triangleCount, originBlockX, originBlockY, originBlockZ,
                UNUSED_COVERAGE, source.revision(), scratch);
        String modelTextureId = materials.isEmpty() ? null : materials.getFirst().textureId();
        return new Packet(packed, modelTextureId, materials);
    }

    private static Set<String> incompleteOwners(GeometryReflectionModelCapture.Snapshot source,
            List<GeometryReflectionEntityTextureArray.Material> materials, int mask) {
        Set<String> incomplete = null;
        for (var model : source.sources()) {
            if (model.textureId() == null) continue;
            int layer = GeometryReflectionEntityTextureArray.materialLayer(materials, model.material());
            if (layer < 0 || (mask & (1 << layer)) == 0) {
                if (incomplete == null) incomplete = new HashSet<>();
                incomplete.add(model.owner());
            }
        }
        return incomplete == null ? Set.of() : incomplete;
    }

    /** The dynamic BVH does not use the terrain coverage flags following its two metadata vectors. */
    public static void writeLayerMetadata(Packet packet, int boundMask, int arrayWidth, int arrayHeight) {
        if (LAYER_EXTENT_HEADER_VECTOR + packet.materials().size() > GeometryReflectionBvh.HEADER_VECTORS)
            throw new IllegalArgumentException("texture extents exceed the active dynamic BVH header");
        float[] packed = packet.packed();
        packed[LAYER_MASK_HEADER_FLOAT] = boundMask;
        for (int layer = 0; layer < packet.materials().size(); layer++) {
            int offset = (LAYER_EXTENT_HEADER_VECTOR + layer) * 4;
            packed[offset] = 0;
            packed[offset + 1] = 0;
            if ((boundMask & (1 << layer)) == 0) continue;
            var material = packet.materials().get(layer);
            if (material.width() != arrayWidth || material.height() != arrayHeight) {
                if (!GeometryReflectionEntityTextureArray.supportsPaddedCopy(material)
                        || material.width() > arrayWidth || material.height() > arrayHeight) {
                    throw new IllegalArgumentException("texture-array layer extent cannot be sampled exactly");
                }
                packed[offset] = material.width();
                packed[offset + 1] = material.height();
            }
        }
    }
}
