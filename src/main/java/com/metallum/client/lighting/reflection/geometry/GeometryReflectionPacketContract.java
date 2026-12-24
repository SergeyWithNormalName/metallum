package com.metallum.client.lighting.reflection.geometry;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Predicate;

/** CPU-only spatial/sampler contract for a future multi-material, instanced entity packet. */
final class GeometryReflectionPacketContract {
    static final int ATLAS_SIZE = 1024;
    static final int ATLAS_GUTTER = 2;
    static final int MAX_MATERIALS = 8; // Includes the pinned chest atlas.
    static final int MAX_TEXTURE_DIMENSION = 512;
    static final long MAX_PADDED_SOURCE_TEXELS = (long) ATLAS_SIZE * ATLAS_SIZE;
    static final long ATLAS_MIP_CHAIN_BYTES = 5_592_404L; // 1024² RGBA8, complete mip chain to 1².
    static final long THREE_ATLAS_SLOTS_BYTES = ATLAS_MIP_CHAIN_BYTES * 3L;
    static final int MAX_OWNERS = 32;
    static final int MAX_TRIANGLES_PER_OWNER = 512;
    static final int MAX_TRIANGLES_TOTAL = MAX_OWNERS * MAX_TRIANGLES_PER_OWNER;
    static final long RAW_TRIANGLES_PER_SLOT_BYTES = (long) MAX_TRIANGLES_TOTAL * 36 * Float.BYTES;
    static final long THREE_TRIANGLE_SLOTS_BYTES = RAW_TRIANGLES_PER_SLOT_BYTES * 3L;
    static final long THREE_SLOT_BASE_BUDGET_BYTES = THREE_ATLAS_SLOTS_BYTES + THREE_TRIANGLE_SLOTS_BYTES;
    private static final String RGBA8_UNORM = "RGBA8_UNORM";

    private GeometryReflectionPacketContract() { }

    /** All sampler fields exposed by Minecraft's GpuSampler in this target. */
    record SamplerKey(String addressU, String addressV, String minFilter, String magFilter,
            int maxAnisotropy, OptionalDouble maxLod) {
        boolean valid() {
            return nonBlank(addressU) && nonBlank(addressV)
                    && supportedFilter(minFilter) && supportedFilter(magFilter)
                    && maxAnisotropy >= 1 && maxLod != null
                    && (maxLod.isEmpty() || Double.isFinite(maxLod.getAsDouble()));
        }
        boolean atlasAddressAndAnisotropySupported() {
            return "CLAMP_TO_EDGE".equals(addressU) && "CLAMP_TO_EDGE".equals(addressV)
                    && maxAnisotropy == 1;
        }
    }

    /** Required is true for the existing chest atlas; it is never displaced by entity materials. */
    record Material(String id, int width, int height, String format, SamplerKey sampler, boolean required) { }

    record Tile(int x, int y, int width, int height) {
        float mapU(float u) { return (x + u * width) / (float) ATLAS_SIZE; }
        float mapV(float v) { return (y + v * height) / (float) ATLAS_SIZE; }
    }

    record MaterialPlan(Map<String, Tile> tiles, List<String> rejectedIds,
            SamplerKey samplerKey, boolean requiredMaterialIncluded) {
        MaterialPlan {
            tiles = Collections.unmodifiableMap(new LinkedHashMap<>(tiles));
            rejectedIds = List.copyOf(rejectedIds);
        }
    }

    /**
     * Reserves the current chest atlas first, then places entity materials using
     * a deterministic best-short-side-fit rectangle packer. Every accepted tile
     * is checked against the real 1024-square extent and padded texel budget.
     * The required chest tile and sampler are immutable constraints; a failure
     * in them disables this packet rather than changing existing chest output.
     */
    static MaterialPlan planMaterials(Material chestAtlas, Collection<Material> requestedEntities) {
        Objects.requireNonNull(requestedEntities, "requestedEntities");
        if (!validChest(chestAtlas)) {
            String id = chestAtlas == null || chestAtlas.id() == null ? "<required-chest-atlas>" : chestAtlas.id();
            return new MaterialPlan(Map.of(), List.of(id), null, false);
        }

        TreeMap<String, Material> candidates = new TreeMap<>();
        Set<String> rejected = new TreeSet<>();
        boolean chestConflict = false;
        for (Material material : requestedEntities) {
            if (material == null || material.id() == null || material.id().isBlank()) {
                rejected.add("<invalid-id>");
                continue;
            }
            if (material.required()) {
                rejected.add(material.id());
                continue;
            }
            if (material.id().equals(chestAtlas.id())) {
                if (!sameTextureDescription(chestAtlas, material)) chestConflict = true;
                continue;
            }
            if (rejected.contains(material.id())) continue;
            Material prior = candidates.putIfAbsent(material.id(), material);
            if (prior != null && !sameTextureDescription(prior, material)) {
                candidates.remove(material.id());
                rejected.add(material.id());
            }
        }
        if (chestConflict) return new MaterialPlan(Map.of(), List.of(chestAtlas.id()), null, false);

        Map<String, Tile> tiles = new LinkedHashMap<>();
        List<Rect> free = new ArrayList<>(List.of(new Rect(0, 0, ATLAS_SIZE, ATLAS_SIZE)));
        long paddedTexels = 0;
        Placement chest = chestAtlas.width() > MAX_TEXTURE_DIMENSION || chestAtlas.height() > MAX_TEXTURE_DIMENSION
                ? placeLargeChest(chestAtlas, free, paddedTexels)
                : place(chestAtlas, free, paddedTexels);
        if (chest == null) return new MaterialPlan(Map.of(), List.of(chestAtlas.id()), null, false);
        tiles.put(chestAtlas.id(), chest.tile());
        free = chest.freeRects();
        paddedTexels = chest.paddedTexels();

        List<Material> ordered = new ArrayList<>(candidates.values());
        ordered.sort(Comparator.<Material>comparingLong(GeometryReflectionPacketContract::paddedArea)
                .reversed().thenComparing(Material::id));
        for (Material material : ordered) {
            if (!valid(material) || !chestAtlas.sampler().equals(material.sampler())) {
                rejected.add(material.id());
                continue;
            }
            if (tiles.size() >= MAX_MATERIALS) {
                rejected.add(material.id());
                continue;
            }
            Placement placement = place(material, free, paddedTexels);
            if (placement == null) {
                rejected.add(material.id());
                continue;
            }
            tiles.put(material.id(), placement.tile());
            free = placement.freeRects();
            paddedTexels = placement.paddedTexels();
        }
        List<String> stableIds = new ArrayList<>(tiles.keySet());
        stableIds.remove(chestAtlas.id());
        Collections.sort(stableIds);
        Map<String, Tile> materialOrder = new LinkedHashMap<>();
        materialOrder.put(chestAtlas.id(), tiles.get(chestAtlas.id()));
        for (String id : stableIds) materialOrder.put(id, tiles.get(id));
        return new MaterialPlan(materialOrder, new ArrayList<>(rejected), chestAtlas.sampler(), true);
    }

    private static Placement place(Material material, List<Rect> freeRects, long alreadyPaddedTexels) {
        if (!valid(material)) return null;
        int outerWidth = material.width() + ATLAS_GUTTER * 2;
        int outerHeight = material.height() + ATLAS_GUTTER * 2;
        long totalPaddedTexels = alreadyPaddedTexels + (long) outerWidth * outerHeight;
        if (totalPaddedTexels > MAX_PADDED_SOURCE_TEXELS) return null;

        Rect best = null;
        int bestShortSide = Integer.MAX_VALUE, bestLongSide = Integer.MAX_VALUE;
        for (Rect free : freeRects) {
            if (outerWidth > free.width() || outerHeight > free.height()) continue;
            int shortSide = Math.min(free.width() - outerWidth, free.height() - outerHeight);
            int longSide = Math.max(free.width() - outerWidth, free.height() - outerHeight);
            if (shortSide < bestShortSide || shortSide == bestShortSide && longSide < bestLongSide
                    || shortSide == bestShortSide && longSide == bestLongSide
                    && (best == null || free.y() < best.y() || free.y() == best.y() && free.x() < best.x())) {
                best = free;
                bestShortSide = shortSide;
                bestLongSide = longSide;
            }
        }
        if (best == null) return null;

        Rect used = new Rect(best.x(), best.y(), outerWidth, outerHeight);
        List<Rect> split = new ArrayList<>();
        for (Rect free : freeRects) {
            if (!intersects(free, used)) {
                split.add(free);
                continue;
            }
            if (used.x() > free.x()) split.add(new Rect(free.x(), free.y(), used.x() - free.x(), free.height()));
            if (used.right() < free.right()) split.add(new Rect(used.right(), free.y(), free.right() - used.right(), free.height()));
            if (used.y() > free.y()) split.add(new Rect(free.x(), free.y(), free.width(), used.y() - free.y()));
            if (used.bottom() < free.bottom()) split.add(new Rect(free.x(), used.bottom(), free.width(), free.bottom() - used.bottom()));
        }
        List<Rect> pruned = prune(split);
        Tile tile = new Tile(used.x() + ATLAS_GUTTER, used.y() + ATLAS_GUTTER,
                material.width(), material.height());
        return new Placement(tile, pruned, totalPaddedTexels);
    }

    /** A larger required atlas may occupy a flush world-edge tile; reserve its interior gutters. */
    private static Placement placeLargeChest(Material chest, List<Rect> freeRects, long alreadyPaddedTexels) {
        if (freeRects.size() != 1 || chest.width() > ATLAS_SIZE || chest.height() > ATLAS_SIZE) return null;
        int outerWidth = chest.width() + (chest.width() < ATLAS_SIZE ? ATLAS_GUTTER : 0);
        int outerHeight = chest.height() + (chest.height() < ATLAS_SIZE ? ATLAS_GUTTER : 0);
        long totalPaddedTexels = alreadyPaddedTexels + (long) outerWidth * outerHeight;
        if (totalPaddedTexels > MAX_PADDED_SOURCE_TEXELS) return null;
        Rect used = new Rect(0, 0, outerWidth, outerHeight);
        List<Rect> split = new ArrayList<>();
        if (used.right() < ATLAS_SIZE)
            split.add(new Rect(used.right(), 0, ATLAS_SIZE - used.right(), ATLAS_SIZE));
        if (used.bottom() < ATLAS_SIZE)
            split.add(new Rect(0, used.bottom(), ATLAS_SIZE, ATLAS_SIZE - used.bottom()));
        return new Placement(new Tile(0, 0, chest.width(), chest.height()), prune(split), totalPaddedTexels);
    }

    private static List<Rect> prune(List<Rect> input) {
        List<Rect> result = new ArrayList<>();
        for (int i = 0; i < input.size(); i++) {
            Rect candidate = input.get(i);
            if (candidate.width() <= 0 || candidate.height() <= 0) continue;
            boolean contained = false;
            for (int j = 0; j < input.size(); j++) {
                if (i != j && contains(input.get(j), candidate)) { contained = true; break; }
            }
            if (!contained && !result.contains(candidate)) result.add(candidate);
        }
        result.sort(Comparator.comparingInt(Rect::y).thenComparingInt(Rect::x)
                .thenComparingInt(Rect::width).thenComparingInt(Rect::height));
        return result;
    }

    private static boolean contains(Rect outer, Rect inner) {
        return inner.x() >= outer.x() && inner.y() >= outer.y()
                && inner.right() <= outer.right() && inner.bottom() <= outer.bottom();
    }

    private static boolean intersects(Rect a, Rect b) {
        return a.x() < b.right() && a.right() > b.x() && a.y() < b.bottom() && a.bottom() > b.y();
    }

    private static long paddedArea(Material material) {
        if (material == null) return Long.MAX_VALUE;
        return (long) (material.width() + ATLAS_GUTTER * 2) * (material.height() + ATLAS_GUTTER * 2);
    }

    private static boolean valid(Material material) {
        return material != null && nonBlank(material.id())
                && material.width() > 0 && material.height() > 0
                && material.width() <= MAX_TEXTURE_DIMENSION
                && material.height() <= MAX_TEXTURE_DIMENSION
                && RGBA8_UNORM.equals(material.format())
                && material.sampler() != null && material.sampler().valid()
                && material.sampler().atlasAddressAndAnisotropySupported();
    }

    private static boolean validChest(Material material) {
        return material != null && material.required() && nonBlank(material.id())
                && material.width() > 0 && material.height() > 0
                && material.width() <= ATLAS_SIZE && material.height() <= ATLAS_SIZE
                && RGBA8_UNORM.equals(material.format())
                && material.sampler() != null && material.sampler().valid()
                && material.sampler().atlasAddressAndAnisotropySupported();
    }

    private static boolean sameTextureDescription(Material a, Material b) {
        return Objects.equals(a.id(), b.id()) && a.width() == b.width() && a.height() == b.height()
                && Objects.equals(a.format(), b.format()) && Objects.equals(a.sampler(), b.sampler());
    }

    private static boolean nonBlank(String value) { return value != null && !value.isBlank(); }

    private record Rect(int x, int y, int width, int height) {
        int right() { return x + width; }
        int bottom() { return y + height; }
    }
    private record Placement(Tile tile, List<Rect> freeRects, long paddedTexels) { }

    /** Immutable owner-local model mesh. Root movement never clones these triangles. */
    static final class Mesh {
        private final String materialId;
        private final float[][] localTriangles;

        Mesh(String materialId, float[][] localTriangles) {
            if (!nonBlank(materialId)) throw new IllegalArgumentException("materialId");
            Objects.requireNonNull(localTriangles, "localTriangles");
            if (localTriangles.length == 0 || localTriangles.length > MAX_TRIANGLES_PER_OWNER)
                throw new IllegalArgumentException("triangle count");
            this.materialId = materialId;
            this.localTriangles = new float[localTriangles.length][];
            for (int i = 0; i < localTriangles.length; i++) {
                float[] triangle = Objects.requireNonNull(localTriangles[i], "triangle");
                if (triangle.length != 36) throw new IllegalArgumentException("triangle stride");
                for (float value : triangle) if (!Float.isFinite(value))
                    throw new IllegalArgumentException("non-finite triangle");
                this.localTriangles[i] = triangle.clone();
            }
        }

        String materialId() { return materialId; }
        int triangleCount() { return localTriangles.length; }
        float[][] trianglesCopy() {
            float[][] copy = new float[localTriangles.length][];
            for (int i = 0; i < localTriangles.length; i++) copy[i] = localTriangles[i].clone();
            return copy;
        }
    }

    /** Root transform changes replace this record and retain its immutable local mesh. */
    static final class Instance {
        private final Object worldIdentity;
        private final UUID ownerUuid;
        private final Mesh mesh;
        private final float[] rootTransform;
        private final long lastRootUpdateTick;

        private Instance(Object worldIdentity, UUID ownerUuid, Mesh mesh,
                float[] rootTransform, long lastRootUpdateTick) {
            this.worldIdentity = worldIdentity;
            this.ownerUuid = ownerUuid;
            this.mesh = mesh;
            this.rootTransform = rootTransform.clone();
            this.lastRootUpdateTick = lastRootUpdateTick;
        }

        Object worldIdentity() { return worldIdentity; }
        UUID ownerUuid() { return ownerUuid; }
        Mesh mesh() { return mesh; }
        float[] rootTransform() { return rootTransform.clone(); }
        long lastRootUpdateTick() { return lastRootUpdateTick; }
        private Instance withRoot(float[] transform, long tick) {
            return new Instance(worldIdentity, ownerUuid, mesh, transform, tick);
        }
    }

    /**
     * Owner lifetime follows loaded world/entity lifecycle, not visible submissions
     * or a guessed timeout. Callers reconcile retained UUIDs against the same live
     * client world and retire on unload/remove. Root updates do not recapture mesh.
     */
    static final class InstanceTable {
        private Object worldIdentity;
        private final LinkedHashMap<UUID, Instance> instances = new LinkedHashMap<>();

        boolean recordVisible(Object world, UUID owner, Mesh mesh, MaterialPlan materialPlan,
                float[] rootTransform, long tick) {
            if (world == null) {
                clearForReload();
                return false;
            }
            if (owner == null) return false;
            switchWorld(world);
            Instance previous = instances.get(owner);
            if (mesh == null || materialPlan == null || !materialPlan.tiles().containsKey(mesh.materialId())
                    || !validTransform(rootTransform)) {
                instances.remove(owner);
                return false;
            }
            int nextCount = triangleCount() - (previous == null ? 0 : previous.mesh().triangleCount())
                    + mesh.triangleCount();
            if ((previous == null && instances.size() >= MAX_OWNERS) || nextCount > MAX_TRIANGLES_TOTAL) {
                instances.remove(owner);
                return false;
            }
            instances.put(owner, new Instance(world, owner, mesh, rootTransform, tick));
            return true;
        }

        boolean updateLiveRoot(Object world, UUID owner, float[] rootTransform, long tick) {
            if (world == null || world != worldIdentity || !validTransform(rootTransform)) return false;
            Instance previous = instances.get(owner);
            if (previous == null) return false;
            instances.put(owner, previous.withRoot(rootTransform, tick));
            return true;
        }

        void reconcileLoadedOwners(Object world, Predicate<UUID> isLoaded) {
            if (world != worldIdentity) {
                switchWorld(world);
                return;
            }
            if (isLoaded == null) return;
            instances.keySet().removeIf(uuid -> !isLoaded.test(uuid));
        }

        void retire(Object world, UUID owner) {
            if (world == worldIdentity && owner != null) instances.remove(owner);
        }

        void clearForReload() {
            instances.clear();
            worldIdentity = null;
        }

        List<Instance> snapshot(MaterialPlan materialPlan) {
            if (materialPlan == null || !materialPlan.requiredMaterialIncluded()) return List.of();
            List<Instance> result = new ArrayList<>();
            for (Instance instance : instances.values())
                if (materialPlan.tiles().containsKey(instance.mesh().materialId())) result.add(instance);
            return List.copyOf(result);
        }
        int size() { return instances.size(); }
        Object worldIdentity() { return worldIdentity; }
        private int triangleCount() {
            int total = 0;
            for (Instance instance : instances.values()) total += instance.mesh().triangleCount();
            return total;
        }
        private void switchWorld(Object nextWorld) {
            if (worldIdentity != nextWorld) {
                instances.clear();
                worldIdentity = nextWorld;
            }
        }
    }

    private static boolean validTransform(float[] transform) {
        if (transform == null || transform.length != 16) return false;
        for (float value : transform) if (!Float.isFinite(value)) return false;
        return true;
    }

    private static boolean supportedFilter(String filter) {
        return "LINEAR".equals(filter) || "NEAREST".equals(filter);
    }
}
