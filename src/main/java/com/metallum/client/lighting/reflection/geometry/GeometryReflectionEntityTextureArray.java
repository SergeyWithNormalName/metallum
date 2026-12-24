package com.metallum.client.lighting.reflection.geometry;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Small, opt-in GPU representation for ordinary entity textures. */
public final class GeometryReflectionEntityTextureArray {
    public static final int TEXTURE_SLOT = 16;
    // Slot 4 belongs to LabPBR's specular sampler in the standard terrain MSL.
    // Use the low slot left unassigned by Metallum's current fragment ABI; MSL
    // validation still rejects it if a target pipeline claims that slot.
    public static final int SAMPLER_SLOT = 0;
    public static final int LEGACY_MAX_LAYERS = 2;
    public static final int MAX_LAYERS = 16;
    // Four in-flight array slots can hold at most 32 MiB of uncompressed texels.
    public static final long MAX_DYNAMIC_ARRAY_SLOT_BYTES = 8L * 1024 * 1024;
    public static final int MAX_DIMENSION = 512;
    public static final int ARRAY_SOURCE_FLAG = 512;
    public static final int LAYER_SHIFT = 10;
    static final int LOW_LAYER_MASK = 3;
    static final int HIGH_LAYER_SHIFT = 12;
    static final int HIGH_LAYER_MASK = 12;
    public static final String GLSL_SAMPLER = "metallumEntityTextureArrayV1";
    private static final String PADDED_SAMPLER =
            "REPEAT/REPEAT/NEAREST/NEAREST/1/0x0.0p0/Never/temporalMipBias=false";

    /** Immutable capture-side facts; textureIdentity is compared by identity, never dereferenced off-thread. */
    public record Material(String textureId, int width, int height, int mipLevels,
            String samplerKey, long resourceGeneration, Object textureIdentity) {
        public Material {
            Objects.requireNonNull(textureId, "textureId");
            Objects.requireNonNull(samplerKey, "samplerKey");
            Objects.requireNonNull(textureIdentity, "textureIdentity");
        }
        boolean compatibleArrayShape(Material other) {
            return other != null && width == other.width && height == other.height
                    && mipLevels == other.mipLevels && samplerKey.equals(other.samplerKey);
        }
    }

    private GeometryReflectionEntityTextureArray() { }

    /** Exact packet compatibility, including native texture identity and slot order. */
    public static boolean sameMaterials(List<Material> left, List<Material> right) {
        if (left.size() != right.size()) return false;
        for (int i = 0; i < left.size(); i++) {
            if (!sameMaterial(left.get(i), right.get(i))) return false;
        }
        return true;
    }

    public static boolean sameMaterial(Material a, Material b) {
        return a.textureId().equals(b.textureId()) && a.compatibleArrayShape(b)
                && a.resourceGeneration() == b.resourceGeneration() && a.textureIdentity() == b.textureIdentity();
    }

    /**
     * Select the compatible texture group that preserves the most owner records under the fixed
     * layer budget. Capture supplies one candidate per retained owner. Equal coverage prefers more
     * selected textures, then stable lexicographic texture IDs; render submission order is irrelevant.
     */
    public static List<Material> select(List<Material> candidates, int maxLayers) {
        return select(candidates, maxLayers, null);
    }

    /** Keep the local player's skin in slot zero whenever that skin can be represented. */
    static List<Material> select(List<Material> candidates, int maxLayers, String preferredTextureId) {
        if (maxLayers < 1 || maxLayers > LEGACY_MAX_LAYERS) return List.of();
        return select(candidates, maxLayers, preferredTextureId, false);
    }

    static List<Material> selectDynamic(List<Material> candidates, String preferredTextureId) {
        return select(candidates, MAX_LAYERS, preferredTextureId, true);
    }

    record OwnerBudget(List<Material> materials, int triangles) { }

    record OwnerSelection(List<Material> materials, int ownerMask) { }

    /** Keep complete owners in admission order (local player, distance, then UUID). */
    static OwnerSelection selectDynamicOwners(List<OwnerBudget> owners, String preferredTextureId) {
        int budget = GeometryReflectionModelCapture.MAX_TRIANGLES_PER_FRAME;
        int totalTriangles = owners.stream().mapToInt(OwnerBudget::triangles).sum();
        List<Material> all = owners.stream().flatMap(owner -> owner.materials().stream()).toList();
        if (totalTriangles <= budget) {
            List<Material> selected = selectDynamic(all, preferredTextureId);
            if (covers(all, selected)) return new OwnerSelection(selected, (1 << owners.size()) - 1);
        }

        List<Material> requested = new ArrayList<>();
        List<Material> selected = List.of();
        int ownerMask = 0;
        for (int i = 0; i < owners.size(); i++) {
            OwnerBudget owner = owners.get(i);
            if (owner.triangles() > budget) continue;
            int previousSize = requested.size();
            requested.addAll(owner.materials());
            var next = selectDynamic(requested, preferredTextureId);
            if (covers(requested, next)) {
                selected = next;
                budget -= owner.triangles();
                ownerMask |= 1 << i;
            } else requested.subList(previousSize, requested.size()).clear();
        }
        return new OwnerSelection(selected, ownerMask);
    }

    private static boolean covers(List<Material> requested, List<Material> selected) {
        return requested.stream().allMatch(material -> materialLayer(selected, material) >= 0);
    }

    static int materialLayer(List<Material> materials, Material wanted) {
        for (int layer = 0; layer < materials.size(); layer++) {
            if (sameMaterial(materials.get(layer), wanted)) return layer;
        }
        return -1;
    }

    private static List<Material> select(List<Material> candidates, int maxLayers, String preferredTextureId,
            boolean dynamic) {
        if (candidates == null || candidates.isEmpty()) return List.of();
        Map<String, Material> unique = new LinkedHashMap<>();
        Map<String, Integer> ownersByTexture = new LinkedHashMap<>();
        candidates.stream().filter(GeometryReflectionEntityTextureArray::bounded)
                .sorted(Comparator.comparing(Material::textureId))
                .forEach(material -> {
                    unique.putIfAbsent(material.textureId(), material);
                    ownersByTexture.merge(material.textureId(), 1, Integer::sum);
                });
        if (unique.isEmpty()) return List.of();
        Material preferred = unique.get(preferredTextureId);
        Comparator<Material> priority = Comparator.comparing((Material material) -> material != preferred)
                .thenComparing(Comparator.comparingInt(
                        (Material material) -> ownersByTexture.get(material.textureId())).reversed())
                .thenComparing(Material::textureId);
        List<List<Material>> groups = new ArrayList<>();
        for (Material candidate : unique.values()) {
            List<Material> matching = null;
            for (List<Material> group : groups) {
                if (compatible(group.getFirst(), candidate, dynamic)) {
                    matching = group;
                    break;
                }
            }
            if (matching == null) {
                matching = new ArrayList<>();
                groups.add(matching);
            }
            matching.add(candidate);
        }
        List<Material> selected = List.of();
        int selectedOwnerCoverage = -1;
        String selectedTieId = null;
        for (List<Material> group : groups) {
            if (preferred != null && !compatible(group.getFirst(), preferred, dynamic)) continue;
            List<Material> ordered = group.stream().sorted(priority).toList();
            List<Material> choices = dynamic ? withinDynamicCapacity(ordered, maxLayers)
                    : ordered.subList(0, Math.min(maxLayers, ordered.size()));
            int ownerCoverage = choices.stream().mapToInt(material -> ownersByTexture.get(material.textureId())).sum();
            String firstTextureId = group.getFirst().textureId();
            if (selected.isEmpty() || ownerCoverage > selectedOwnerCoverage
                    || (ownerCoverage == selectedOwnerCoverage && choices.size() > selected.size())
                    || (ownerCoverage == selectedOwnerCoverage && choices.size() == selected.size()
                            && firstTextureId.compareTo(selectedTieId) < 0)) {
                selected = choices;
                selectedOwnerCoverage = ownerCoverage;
                selectedTieId = firstTextureId;
            }
        }
        return selected;
    }

    private static List<Material> withinDynamicCapacity(List<Material> candidates, int limit) {
        List<Material> selected = new ArrayList<>();
        int width = 0, height = 0;
        for (Material candidate : candidates) {
            int nextWidth = Math.max(width, candidate.width());
            int nextHeight = Math.max(height, candidate.height());
            int slices = dynamicArraySlices(selected.size() + 1);
            if (dynamicArrayBytes(nextWidth, nextHeight, slices, candidate.mipLevels()) > MAX_DYNAMIC_ARRAY_SLOT_BYTES)
                continue;
            selected.add(candidate);
            width = nextWidth;
            height = nextHeight;
            if (selected.size() == limit) break;
        }
        return List.copyOf(selected);
    }

    /** A depth of one is a 2D texture, not a Metal texture2d_array. */
    public static int dynamicArraySlices(int layers) {
        if (layers < 1 || layers > MAX_LAYERS) throw new IllegalArgumentException("invalid dynamic entity layer count");
        return Math.max(2, Integer.highestOneBit(layers - 1) << 1);
    }

    public static long dynamicArrayBytes(int width, int height, int slices, int mipLevels) {
        long texels = 0;
        for (int mip = 0; mip < mipLevels; mip++) {
            texels += (long)Math.max(1, width >> mip) * Math.max(1, height >> mip);
        }
        return texels * slices * 4;
    }

    private static boolean compatible(Material first, Material other, boolean dynamic) {
        return dynamic ? compatibleDynamicArray(first, other) : first.compatibleArrayShape(other);
    }

    public static boolean compatibleDynamicArray(Material first, Material other) {
        return first.compatibleArrayShape(other) || (supportsPaddedCopy(first) && supportsPaddedCopy(other));
    }

    /** One mip and the exact vanilla nearest-repeat state can sample the logical layer by texel index. */
    public static boolean supportsPaddedCopy(Material material) {
        return material.mipLevels() == 1 && PADDED_SAMPLER.equals(material.samplerKey());
    }

    private static boolean bounded(Material material) {
        return material != null && material.width() > 0 && material.height() > 0
                && material.width() <= MAX_DIMENSION && material.height() <= MAX_DIMENSION
                && material.mipLevels() > 0 && material.mipLevels() <= 10
                && material.textureIdentity() != null && material.samplerKey() != null;
    }

    /** Adds an array-layer marker to all three vertices without changing existing entity/cull flags. */
    public static float[] markTriangle(float[] triangle, int layer) {
        return markTriangle(triangle, layer, false);
    }

    /** The caller has an exclusive copy of the captured triangle. */
    static void markOwnedTriangle(float[] triangle, int layer) {
        markTriangle(triangle, layer, true);
    }

    private static float[] markTriangle(float[] triangle, int layer, boolean owned) {
        if (triangle == null || triangle.length != 36 || layer < 0 || layer >= MAX_LAYERS)
            throw new IllegalArgumentException("invalid entity array triangle");
        float[] marked = owned ? triangle : triangle.clone();
        for (int corner = 0; corner < 3; corner++) {
            int index = 27 + corner * 4;
            float encoded = marked[index];
            int flags = (int) encoded;
            if (!Float.isFinite(encoded) || encoded != flags)
                throw new IllegalArgumentException("invalid entity source flags");
            marked[index] = flagsWithLayer(flags, layer);
        }
        return marked;
    }

    static int flagsWithLayer(int flags, int layer) {
        int low = LOW_LAYER_MASK << LAYER_SHIFT;
        // MODEL and LOCAL_PLAYER occupy bits 12 and 13. Put bits 2–3 of the layer above them.
        int high = HIGH_LAYER_MASK << HIGH_LAYER_SHIFT;
        return (flags & ~(low | high)) | ARRAY_SOURCE_FLAG
                | ((layer & LOW_LAYER_MASK) << LAYER_SHIFT) | ((layer & HIGH_LAYER_MASK) << HIGH_LAYER_SHIFT);
    }

    static int triangleLayer(int flags) {
        return ((flags >> LAYER_SHIFT) & LOW_LAYER_MASK) | ((flags >> HIGH_LAYER_SHIFT) & HIGH_LAYER_MASK);
    }

    /** Rebind only the external array sampler; the sampled texture stays at independent slot 16. */
    public static String rebindExternalSampler(String msl) {
        Objects.requireNonNull(msl, "msl");
        String texture = GLSL_SAMPLER + " [[texture(" + TEXTURE_SLOT + ")]]";
        String samplerName = GLSL_SAMPLER + "Smplr";
        String sampler = samplerName + " [[sampler(" + TEXTURE_SLOT + ")]]";
        if (!msl.contains(texture) || count(msl, texture) != 1 || count(msl, sampler) != 1)
            throw new IllegalStateException("entity array MSL resource is missing or repeated");
        String targetSampler = "[[sampler(" + SAMPLER_SLOT + ")]]";
        if (msl.contains(targetSampler))
            throw new IllegalStateException("reserved entity array sampler slot is occupied: " + SAMPLER_SLOT);
        String patched = msl.replace(sampler, samplerName + " " + targetSampler);
        validateMsl(patched);
        return patched;
    }

    public static void validateMsl(String msl) {
        String texture = GLSL_SAMPLER + " [[texture(" + TEXTURE_SLOT + ")]]";
        String sampler = GLSL_SAMPLER + "Smplr [[sampler(" + SAMPLER_SLOT + ")]]";
        if (count(msl, texture) != 1 || count(msl, sampler) != 1
                || count(msl, "[[texture(" + TEXTURE_SLOT + ")]]") != 1
                || count(msl, "[[sampler(" + SAMPLER_SLOT + ")]]") != 1)
            throw new IllegalStateException("entity array MSL slots are not unique and canonical");
    }

    private static int count(String source, String value) {
        int count = 0, from = 0;
        while ((from = source.indexOf(value, from)) >= 0) { count++; from += value.length(); }
        return count;
    }
}
