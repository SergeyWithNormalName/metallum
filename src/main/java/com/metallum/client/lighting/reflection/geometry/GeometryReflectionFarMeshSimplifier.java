package com.metallum.client.lighting.reflection.geometry;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Coarsens only provenance-paired, accepted opaque SOLID quads in the far field. */
public final class GeometryReflectionFarMeshSimplifier {
    public record Result(float[][] triangles, int sourceTriangles, int outputTriangles,
            int coarsenedQuads, int mergedQuads, GeometryReflectionFarVoxelProxy.Stats proxyStats) {}
    private record Group(int axis, int plane, int winding, int material,
            int minU, int minV, int maxU, int maxV) {}
    private record AtlasEpochIdentity(Object world, long atlasEpoch) {}
    private static final int[] APPEARANCE_LANES = {12, 13, 14, 15, 24, 25, 26};
    private static final int MAX_GROUP_TRIANGLES = 256;
    private static final Integer[] MATERIAL_IDENTITIES = new Integer[256];
    static { for (int i = 0; i < MATERIAL_IDENTITIES.length; i++) MATERIAL_IDENTITIES[i] = i; }

    private GeometryReflectionFarMeshSimplifier() {}

    public static Result simplify(Object receipt, long atlasEpoch, float[][] source,
            GeometryReflectionMesh.QuadSource[] provenance, int originX, int originY, int originZ) {
        return simplify(receipt, atlasEpoch, source, provenance, originX, originY, originZ, false);
    }

    public static Result simplify(Object receipt, long atlasEpoch, float[][] source,
            GeometryReflectionMesh.QuadSource[] provenance, int originX, int originY, int originZ,
            boolean sectionHasExternalGeometry) {
        if (source == null || provenance == null || receipt == null || atlasEpoch <= 0
                || source.length != provenance.length * 2) return unchanged(source);
        GeometryReflectionFarVoxelProxy.Result proxy = GeometryReflectionFarVoxelProxy.transform(
                receipt, source, provenance, originX, originY, originZ, sectionHasExternalGeometry);
        byte[] quadCellCodes = proxy.quadCellCodes();
        List<float[]> output = new ArrayList<>(source.length);
        Map<Group, List<GeometryReflectionFarSurfaceBuilder.Triangle>> mergeGroups = new HashMap<>();
        Map<Group, List<Integer>> mergeOutputIndices = new HashMap<>();
        int coarsened = 0;
        Object atlasIdentity = receipt instanceof GeometryReflectionScene.Stamp stamp
                ? new AtlasEpochIdentity(stamp.world(), atlasEpoch) : new AtlasEpochIdentity(receipt, atlasEpoch);
        Map<Group, Object> materialIdentities = new HashMap<>();
        for (int q = 0; q < provenance.length; q++) {
            if (quadCellCodes != null && quadCellCodes[q] >= 64 && quadCellCodes[q] < 128) continue;
            float[] a = source[q * 2], b = source[q * 2 + 1];
            GeometryReflectionMesh.QuadSource tag = provenance[q];
            if (a == null || b == null || a.length != 36 || b.length != 36) return unchanged(source);
            float minX = Float.POSITIVE_INFINITY, minY = minX, minZ = minX;
            float maxX = Float.NEGATIVE_INFINITY, maxY = maxX, maxZ = maxX;
            for (float[] triangle : new float[][] {a, b}) for (int c = 0; c < 3; c++) {
                minX = Math.min(minX, triangle[c * 4]);
                minY = Math.min(minY, triangle[c * 4 + 1]);
                minZ = Math.min(minZ, triangle[c * 4 + 2]);
                maxX = Math.max(maxX, triangle[c * 4]);
                maxY = Math.max(maxY, triangle[c * 4 + 1]);
                maxZ = Math.max(maxZ, triangle[c * 4 + 2]);
            }
            float weight = GeometryReflectionRangeConfig.appearanceCoarseningWeight(minX, minY, minZ, maxX, maxY, maxZ);
            boolean eligible = tag.solidPass() && ((tag.compactMaterial() >>> 1) & 3) == 0
                    && Float.isFinite(weight) && supportedFlags(a) && supportedFlags(b);
            float[] ca = a.clone(), cb = b.clone();
            if (eligible && weight > 0f) {
                collapseAppearance(ca, cb, weight);
                coarsened++;
                setTierFlag(ca, weight >= 1f ? 64 : 128);
                setTierFlag(cb, weight >= 1f ? 64 : 128);
            }
            output.add(ca); output.add(cb);
            if (eligible && weight >= 1f) {
                Group group = group(a, b, tag.compactMaterial());
                if (group != null) {
                    GeometryReflectionFarSurfaceBuilder.SourceTag sourceTag = new GeometryReflectionFarSurfaceBuilder.SourceTag(
                            receipt, materialIdentities.computeIfAbsent(group, ignored -> MATERIAL_IDENTITIES[tag.compactMaterial()]),
                            atlasIdentity, atlasEpoch,
                            GeometryReflectionFarSurfaceBuilder.Pass.SOLID, tag.compactMaterial());
                    List<GeometryReflectionFarSurfaceBuilder.Triangle> entries = mergeGroups.computeIfAbsent(group, ignored -> new ArrayList<>());
                    entries.add(new GeometryReflectionFarSurfaceBuilder.Triangle(builderInput(ca, originX, originY, originZ), sourceTag));
                    entries.add(new GeometryReflectionFarSurfaceBuilder.Triangle(builderInput(cb, originX, originY, originZ), sourceTag));
                    mergeOutputIndices.computeIfAbsent(group, ignored -> new ArrayList<>()).add(output.size() - 2);
                    mergeOutputIndices.get(group).add(output.size() - 1);
                }
            }
        }
        int merged = 0;
        // A group is one exact plane, orientation, pass and compact material identity. Unsupported
        // batches stay as their source triangles; the strict union builder fails closed. Large
        // planes are split only between authenticated quad pairs, so no source face is dropped.
        for (var groupEntry : mergeGroups.entrySet()) {
            List<GeometryReflectionFarSurfaceBuilder.Triangle> group = groupEntry.getValue();
            List<Integer> sourceIndices = mergeOutputIndices.get(groupEntry.getKey());
            for (int start = 0; start < group.size(); start += MAX_GROUP_TRIANGLES) {
                int end = Math.min(start + MAX_GROUP_TRIANGLES, group.size());
                if (end - start < 4) continue;
                var result = GeometryReflectionFarSurfaceBuilder.build(receipt,
                        group.subList(start, end), MAX_GROUP_TRIANGLES);
                if (!result.reduced()) continue;
                List<float[]> replacement = new ArrayList<>(result.triangles().size());
                for (var triangle : result.triangles()) {
                    float[] words = triangle.words();
                    restoreOffset(words, originX, originY, originZ);
                    setFullyCoarsened(words);
                    replacement.add(words);
                }
                for (int i = start; i < end; i++) output.set(sourceIndices.get(i), null);
                output.addAll(replacement);
                merged += result.mergedPairs();
            }
        }
        output.removeIf(value -> value == null);
        java.util.Collections.addAll(output, proxy.triangles());
        return new Result(output.toArray(float[][]::new), source.length, output.size(), coarsened, merged,
                proxy.stats());
    }

    private static void setFullyCoarsened(float[] triangle) {
        setTierFlag(triangle, 64);
    }
    private static void setTierFlag(float[] triangle, int flag) {
        for (int corner = 0; corner < 3; corner++) {
            int flags = (int)triangle[27 + corner * 4];
            if (flag == 64) flags &= ~6; // Representative UVs no longer use per-vertex Sodium shrink signs.
            triangle[27 + corner * 4] = flags | flag;
        }
    }
    private static float[] builderInput(float[] triangle, int offsetX, int offsetY, int offsetZ) {
        float[] copy = triangle.clone();
        int[] offsets = {offsetX, offsetY, offsetZ};
        for (int corner = 0; corner < 3; corner++) {
            for (int axis = 0; axis < 3; axis++) copy[corner * 4 + axis] -= offsets[axis];
            copy[27 + corner * 4] = (int)copy[27 + corner * 4] & ~198;
        }
        return copy;
    }
    private static void restoreOffset(float[] triangle, int offsetX, int offsetY, int offsetZ) {
        int[] offsets = {offsetX, offsetY, offsetZ};
        for (int corner = 0; corner < 3; corner++) for (int axis = 0; axis < 3; axis++)
            triangle[corner * 4 + axis] += offsets[axis];
    }

    private static Result unchanged(float[][] source) {
        float[][] copy = source == null ? new float[0][] : new float[source.length][];
        if (source != null) for (int i = 0; i < source.length; i++) copy[i] = source[i].clone();
        return new Result(copy, copy.length, copy.length, 0, 0, GeometryReflectionFarVoxelProxy.Stats.zero());
    }

    private static void collapseAppearance(float[] a, float[] b, float weight) {
        float[] mean = new float[APPEARANCE_LANES.length];
        for (int lane = 0; lane < APPEARANCE_LANES.length; lane++) {
            int base = APPEARANCE_LANES[lane];
            for (int corner = 0; corner < 3; corner++) mean[lane] += a[base + corner * 4] / 6f + b[base + corner * 4] / 6f;
        }
        for (float[] triangle : new float[][] {a, b}) for (int corner = 0; corner < 3; corner++)
            for (int lane = 0; lane < APPEARANCE_LANES.length; lane++) {
                int index = APPEARANCE_LANES[lane] + corner * 4;
                triangle[index] += (mean[lane] - triangle[index]) * weight;
            }
    }

    private static boolean supportedFlags(float[] triangle) {
        for (int corner = 0; corner < 3; corner++) {
            float encoded = triangle[27 + corner * 4];
            int flags = (int)encoded;
            if (!Float.isFinite(encoded) || encoded != flags || (flags & ~6) != 0) return false;
        }
        return true;
    }

    private static Group group(float[] a, float[] b, int material) {
        for (int axis = 0; axis < 3; axis++) {
            int coordinate = Float.floatToIntBits(a[axis]);
            boolean plane = true;
            for (float[] triangle : new float[][] {a, b}) for (int c = 0; c < 3; c++)
                plane &= Float.floatToIntBits(triangle[c * 4 + axis]) == coordinate;
            if (!plane) continue;
            int u = (axis + 1) % 3, v = (axis + 2) % 3;
            float cross = (a[4 + u] - a[u]) * (a[8 + v] - a[v])
                    - (a[4 + v] - a[v]) * (a[8 + u] - a[u]);
            if (cross == 0f || !Float.isFinite(cross)) return null;
            float minU = Float.POSITIVE_INFINITY, minV = minU, maxU = Float.NEGATIVE_INFINITY, maxV = maxU;
            for (float[] triangle : new float[][] {a, b}) for (int c = 0; c < 3; c++) {
                minU = Math.min(minU, triangle[12 + c * 4]); maxU = Math.max(maxU, triangle[12 + c * 4]);
                minV = Math.min(minV, triangle[13 + c * 4]); maxV = Math.max(maxV, triangle[13 + c * 4]);
            }
            return new Group(axis, coordinate, cross > 0f ? 1 : -1, material,
                    Float.floatToIntBits(minU), Float.floatToIntBits(minV),
                    Float.floatToIntBits(maxU), Float.floatToIntBits(maxV));
        }
        return null;
    }
}
