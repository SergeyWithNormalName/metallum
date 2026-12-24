package com.metallum.client.lighting.reflection.geometry;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.SectionPos;

/** Converts captured standard-model triangles to the existing BVH coordinate and material ABI. */
final class GeometryReflectionModelSourceCompiler {
    static final int MODEL_SOURCE_FLAG = 4096;
    static final int LOCAL_PLAYER_SOURCE_FLAG = 8192;
    private GeometryReflectionModelSourceCompiler() { }

    static boolean validTriangle(float[] triangle) {
        if (triangle.length != 36) return false;
        for (float value : triangle) if (!Float.isFinite(value)) return false;
        for (int corner = 0; corner < 3; corner++) {
            float u = triangle[12 + corner * 4], v = triangle[13 + corner * 4];
            if (u < 0f || u > 1f || v < 0f || v > 1f) return false;
        }
        return true;
    }

    static int modelFlags(GeometryReflectionModelCapture.Source source) {
        return MODEL_SOURCE_FLAG | (source.localPlayer() ? LOCAL_PLAYER_SOURCE_FLAG : 0);
    }

    /** Existing one-texture fallback retained for the previous opt-in experiment. */
    static float[][] forSection(List<GeometryReflectionModelCapture.Source> sources, long sectionKey,
            int originX, int originY, int originZ, String selectedDirectTextureId, int triangleBudget) {
        return compile(sources, sectionKey, originX, originY, originZ, selectedDirectTextureId,
                List.of(), false, triangleBudget);
    }

    static float[][] forSection(List<GeometryReflectionModelCapture.Source> sources, long sectionKey,
            int originX, int originY, int originZ, List<GeometryReflectionEntityTextureArray.Material> materials,
            boolean textureArray, int triangleBudget) {
        String firstId = materials == null || materials.isEmpty() ? null : materials.get(0).textureId();
        return compile(sources, sectionKey, originX, originY, originZ, firstId,
                materials == null ? List.of() : materials, textureArray, triangleBudget);
    }

    private static float[][] compile(List<GeometryReflectionModelCapture.Source> sources, long sectionKey,
            int originX, int originY, int originZ, String selectedDirectTextureId,
            List<GeometryReflectionEntityTextureArray.Material> materials, boolean textureArray, int triangleBudget) {
        if (triangleBudget <= 0 || sources.isEmpty()) return new float[0][];
        List<float[]> result = new ArrayList<>();
        int dx = (SectionPos.x(sectionKey) - originX) * 16;
        int dy = (SectionPos.y(sectionKey) - originY) * 16;
        int dz = (SectionPos.z(sectionKey) - originZ) * 16;
        for (GeometryReflectionModelCapture.Source source : sources) {
            if (source.sectionKey() != sectionKey) continue;
            boolean blockAtlas = TextureAtlas.LOCATION_BLOCKS.toString().equals(source.atlas());
            boolean directTexture = "entity".equals(source.atlas());
            if (!blockAtlas && !directTexture) continue;
            int layer = -1;
            if (directTexture && textureArray) {
                int slot = source.materialSlot();
                if (slot >= 0 && slot < materials.size()
                        && materials.get(slot).textureId().equals(source.textureId())) layer = slot;
                if (layer < 0) continue;
            } else if (directTexture && !java.util.Objects.equals(selectedDirectTextureId, source.textureId())) {
                continue;
            }
            if (result.size() + source.triangleCount() > triangleBudget) return new float[0][];
            // Source.triangleData() already owns a deep copy. Transform and tag
            // that one copy without changing the retained pose used next frame.
            for (float[] triangle : source.triangleData()) {
                if (!validTriangle(triangle)) return new float[0][];
                for (int corner = 0; corner < 3; corner++) {
                    triangle[corner * 4] += dx;
                    triangle[corner * 4 + 1] += dy;
                    triangle[corner * 4 + 2] += dz;
                }
                // Distinguish every captured model (including block-atlas models) from
                // terrain/chests, so an obsolete owner can be hidden independently.
                int modelFlags = modelFlags(source);
                for (int corner = 0; corner < 3; corner++) {
                    int flags = (int) triangle[27 + corner * 4];
                    triangle[27 + corner * 4] = flags | modelFlags;
                }
                if (directTexture && textureArray) GeometryReflectionEntityTextureArray.markOwnedTriangle(triangle, layer);
                result.add(triangle);
            }
        }
        return result.toArray(float[][]::new);
    }
}
