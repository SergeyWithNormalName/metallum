package com.metallum.client.lighting.reflection.geometry;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** CPU-only contract tests for proposed atlas and offscreen-instance data. */
public final class GeometryReflectionPacketContractTests {
    private GeometryReflectionPacketContractTests() { }

    public static void main(String[] args) throws Exception {
        verifyDeterministicMultiMaterialAtlas();
        verifyMaterialRejectionAndBounds();
        verifyOffscreenInstanceLifecycle();
        verifyGenericCaptureSeamRemainsTypeAgnostic();
        System.out.println("GEOMETRY_REFLECTION_PACKET_CONTRACT PASS atlas-packing-sampler-budget entity-lifecycle generic-seam");
    }

    private static void verifyDeterministicMultiMaterialAtlas() {
        var chest = material("minecraft:chest-atlas", 256, 256, "linear", true);
        var input = List.of(
                material("mod:entity/fox", 64, 128, "linear", false),
                material("minecraft:textures/entity/cow/cow", 64, 32, "linear", false),
                material("mod:entity/fox", 64, 128, "linear", false));
        var plan = GeometryReflectionPacketContract.planMaterials(chest, input);
        require(plan.requiredMaterialIncluded() && plan.tiles().size() == 3 && plan.rejectedIds().isEmpty(),
                "identical duplicate texture IDs share one tile alongside the reserved chest atlas");
        require(new ArrayList<>(plan.tiles().keySet()).equals(List.of(
                        "minecraft:chest-atlas", "minecraft:textures/entity/cow/cow", "mod:entity/fox")),
                "material indices use deterministic texture-ID order");
        var reverse = GeometryReflectionPacketContract.planMaterials(chest, new ArrayList<>(input.reversed()));
        require(plan.equals(reverse), "source submission order does not change the accepted layout");
        for (var tile : plan.tiles().values()) {
            require(tile.x() >= GeometryReflectionPacketContract.ATLAS_GUTTER
                            && tile.y() >= GeometryReflectionPacketContract.ATLAS_GUTTER
                            && tile.x() + tile.width() + GeometryReflectionPacketContract.ATLAS_GUTTER
                                    <= GeometryReflectionPacketContract.ATLAS_SIZE
                            && tile.y() + tile.height() + GeometryReflectionPacketContract.ATLAS_GUTTER
                                    <= GeometryReflectionPacketContract.ATLAS_SIZE,
                    "material tile leaves bounded edge-clamped gutters");
            require(tile.mapU(0f) < tile.mapU(1f) && tile.mapV(0f) < tile.mapV(1f),
                    "UV endpoints remain inside the assigned material tile");
        }
        var tiles = new ArrayList<>(plan.tiles().values());
        for (int i = 0; i < tiles.size(); i++) for (int j = i + 1; j < tiles.size(); j++)
            require(!overlaps(tiles.get(i), tiles.get(j)), "padded atlas rectangles do not overlap");
    }

    private static void verifyMaterialRejectionAndBounds() {
        var chest = material("minecraft:chest-atlas", 32, 32, "linear", true);
        var conflict = GeometryReflectionPacketContract.planMaterials(chest, List.of(
                material("mod:skin", 64, 64, "linear", false),
                material("mod:skin", 128, 64, "linear", false),
                material("other:skin", 64, 64, "nearest", false),
                material("wrap:skin", 64, 64, "repeat", false),
                material("aniso:skin", 64, 64, "anisotropic", false),
                material("wrap-u:skin", 64, 64, samplerVariant(
                        "REPEAT", "CLAMP_TO_EDGE", "LINEAR", "LINEAR", 1, java.util.OptionalDouble.empty()), false),
                material("wrap-v:skin", 64, 64, samplerVariant(
                        "CLAMP_TO_EDGE", "REPEAT", "LINEAR", "LINEAR", 1, java.util.OptionalDouble.empty()), false),
                material("min-filter:skin", 64, 64, samplerVariant(
                        "CLAMP_TO_EDGE", "CLAMP_TO_EDGE", "NEAREST", "LINEAR", 1, java.util.OptionalDouble.empty()), false),
                material("mag-filter:skin", 64, 64, samplerVariant(
                        "CLAMP_TO_EDGE", "CLAMP_TO_EDGE", "LINEAR", "NEAREST", 1, java.util.OptionalDouble.empty()), false),
                material("unknown-filter:skin", 64, 64, samplerVariant(
                        "CLAMP_TO_EDGE", "CLAMP_TO_EDGE", "CUBIC", "LINEAR", 1, java.util.OptionalDouble.empty()), false),
                material("max-lod:skin", 64, 64, samplerVariant(
                        "CLAMP_TO_EDGE", "CLAMP_TO_EDGE", "LINEAR", "LINEAR", 1, java.util.OptionalDouble.of(0)), false),
                new GeometryReflectionPacketContract.Material("bad:format", 64, 64,
                        "BGRA8", sampler("linear"), false),
                material("bad:large", 513, 64, "linear", false)));
        require(conflict.tiles().keySet().equals(java.util.Set.of("minecraft:chest-atlas"))
                        && conflict.rejectedIds().containsAll(List.of(
                        "mod:skin", "other:skin", "wrap:skin", "aniso:skin", "wrap-u:skin", "wrap-v:skin",
                        "min-filter:skin", "mag-filter:skin", "unknown-filter:skin", "max-lod:skin",
                        "bad:format", "bad:large")),
                "conflicting IDs, U/V address, min/mag filter, anisotropy, max-LOD, formats and sizes fail closed");

        List<GeometryReflectionPacketContract.Material> many = new ArrayList<>();
        for (int i = 0; i < GeometryReflectionPacketContract.MAX_MATERIALS; i++)
            many.add(material("m:" + i, 32, 32, "linear", false));
        var capped = GeometryReflectionPacketContract.planMaterials(chest, many);
        require(capped.tiles().size() == GeometryReflectionPacketContract.MAX_MATERIALS
                        && capped.rejectedIds().size() == 1,
                "eight-material cap includes the pinned chest atlas");

        var fullChest = material("minecraft:chest-atlas", 512, 512, "linear", true);
        List<GeometryReflectionPacketContract.Material> oversizedSet = List.of(
                material("a:one", 512, 512, "linear", false),
                material("b:two", 512, 512, "linear", false),
                material("c:three", 512, 512, "linear", false));
        var packed = GeometryReflectionPacketContract.planMaterials(fullChest, oversizedSet);
        require(packed.requiredMaterialIncluded() && packed.tiles().size() == 1
                        && packed.tiles().containsKey("minecraft:chest-atlas")
                        && packed.rejectedIds().containsAll(List.of("a:one", "b:two", "c:three")),
                "actual padded packing preserves chest and rejects only entity materials that do not fit");
        var fullSizeChest = GeometryReflectionPacketContract.planMaterials(
                material("minecraft:chest-atlas", 1024, 1024, "linear", true), oversizedSet);
        require(fullSizeChest.requiredMaterialIncluded() && fullSizeChest.tiles().size() == 1
                        && fullSizeChest.tiles().get("minecraft:chest-atlas").width() == 1024
                        && fullSizeChest.rejectedIds().containsAll(List.of("a:one", "b:two", "c:three")),
                "a full-size required chest atlas remains present and leaves no packed entity rectangles");
        var partialWidthChest = GeometryReflectionPacketContract.planMaterials(
                material("minecraft:chest-atlas", 1024, 256, "linear", true), oversizedSet);
        require(partialWidthChest.requiredMaterialIncluded()
                        && partialWidthChest.tiles().keySet().equals(java.util.Set.of(
                                "minecraft:chest-atlas", "a:one"))
                        && partialWidthChest.rejectedIds().containsAll(List.of("b:two", "c:three")),
                "the packer accepts the one 512-square entity that fits below a partial-height 1024-wide chest atlas");
        var invalidChest = GeometryReflectionPacketContract.planMaterials(
                new GeometryReflectionPacketContract.Material("minecraft:chest-atlas", 1025, 512,
                        "RGBA8_UNORM", sampler("linear"), true), oversizedSet);
        require(!invalidChest.requiredMaterialIncluded() && invalidChest.tiles().isEmpty(),
                "an atlas larger than the packet extent disables this experimental plan");
        var unsupportedWrapChest = GeometryReflectionPacketContract.planMaterials(
                material("minecraft:chest-atlas", 256, 256, "repeat", true),
                List.of(material("same-wrap:skin", 64, 64, "repeat", false)));
        require(!unsupportedWrapChest.requiredMaterialIncluded() && unsupportedWrapChest.tiles().isEmpty(),
                "a shared repeat sampler is rejected because atlas-edge wrapping would cross material boundaries");
        var unsupportedAnisotropyChest = GeometryReflectionPacketContract.planMaterials(
                material("minecraft:chest-atlas", 256, 256, "anisotropic", true),
                List.of(material("same-aniso:skin", 64, 64, "anisotropic", false)));
        require(!unsupportedAnisotropyChest.requiredMaterialIncluded() && unsupportedAnisotropyChest.tiles().isEmpty(),
                "an anisotropic chest sampler is rejected until the packet can preserve its filtering");

        require(GeometryReflectionPacketContract.ATLAS_MIP_CHAIN_BYTES == 5_592_404L
                        && GeometryReflectionPacketContract.THREE_ATLAS_SLOTS_BYTES == 16_777_212L
                        && GeometryReflectionPacketContract.THREE_SLOT_BASE_BUDGET_BYTES == 23_855_100L,
                "three immutable atlas and raw triangle slots stay within the explicit byte budget");
        boolean tooManyTriangles = false;
        try {
            new GeometryReflectionPacketContract.Mesh("m:too-large",
                    new float[GeometryReflectionPacketContract.MAX_TRIANGLES_PER_OWNER + 1][36]);
        } catch (IllegalArgumentException expected) {
            tooManyTriangles = true;
        }
        require(tooManyTriangles && GeometryReflectionPacketContract.MAX_TRIANGLES_TOTAL == 16_384,
                "per-owner and aggregate triangle budgets are fixed");
    }

    private static void verifyOffscreenInstanceLifecycle() {
        GeometryReflectionPacketContract.InstanceTable table = new GeometryReflectionPacketContract.InstanceTable();
        Object world = new Object();
        UUID owner = UUID.randomUUID();
        var mesh = new GeometryReflectionPacketContract.Mesh("mod:entity/fox", new float[][]{triangle()});
        var chest = material("minecraft:chest-atlas", 32, 32, "linear", true);
        var materialPlan = GeometryReflectionPacketContract.planMaterials(chest, List.of(
                material("mod:entity/fox", 64, 128, "linear", false)));
        require(table.recordVisible(world, owner, mesh, materialPlan, transform(1f), 20),
                "visible standard submission registers owner");
        var chestOnly = GeometryReflectionPacketContract.planMaterials(chest, List.of());
        require(table.snapshot(chestOnly).isEmpty(),
                "an owner whose material did not fit is omitted without invalidating chest material");
        var original = table.snapshot(materialPlan).get(0);
        require(table.updateLiveRoot(world, owner, transform(7f), 21), "live offscreen owner can update root transform");
        var moved = table.snapshot(materialPlan).get(0);
        require(moved.mesh() == original.mesh() && moved.rootTransform()[12] == 7f,
                "root-only movement reuses owner-local pose geometry");
        require(original.rootTransform()[12] == 1f, "published instance snapshots remain immutable");

        table.reconcileLoadedOwners(world, uuid -> true);
        require(table.snapshot(materialPlan).size() == 1,
                "live offscreen owner stays retained regardless of render submissions or tick age");
        table.reconcileLoadedOwners(world, uuid -> false);
        require(table.snapshot(materialPlan).isEmpty(), "entity unload removes owner through lifecycle reconciliation");

        require(table.recordVisible(world, owner, mesh, materialPlan, transform(0f), 30),
                "owner can be recaptured when visible");
        table.retire(world, owner);
        require(table.snapshot(materialPlan).isEmpty(), "despawn hook removes the owner immediately");
        require(table.recordVisible(world, owner, mesh, materialPlan, transform(0f), 40),
                "owner can be recaptured after retirement");
        Object nextWorld = new Object();
        require(table.recordVisible(nextWorld, owner, mesh, materialPlan, transform(0f), 1),
                "new world accepts its independent owner");
        require(table.worldIdentity() == nextWorld && table.snapshot(materialPlan).size() == 1,
                "world transition clears old owner state before publishing new-world data");
        table.clearForReload();
        require(table.worldIdentity() == null && table.snapshot(materialPlan).isEmpty() && table.size() == 0,
                "resource reload clears all instance authority");

        boolean rejected = false;
        try {
            new GeometryReflectionPacketContract.Mesh("mod:bad", new float[][]{new float[35]});
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        require(rejected, "invalid local geometry cannot enter the packet contract");
        require(table.recordVisible(nextWorld, owner, mesh, materialPlan, transform(0f), 2),
                "visible owner is present before an unsupported source replaces it");
        var noFoxMaterial = GeometryReflectionPacketContract.planMaterials(chest, List.of(
                material("mod:entity/cow", 64, 64, "linear", false)));
        require(!table.recordVisible(nextWorld, owner, mesh, noFoxMaterial, transform(0f), 3)
                        && table.snapshot(materialPlan).isEmpty(),
                "unsupported replacement revokes prior owner geometry instead of retaining stale data");

        table.clearForReload();
        int accepted = 0;
        for (int i = 0; i <= GeometryReflectionPacketContract.MAX_OWNERS; i++) {
            boolean recorded = table.recordVisible(nextWorld, UUID.randomUUID(), mesh,
                    materialPlan, transform(i), 4);
            if (recorded) accepted++;
        }
        require(accepted == GeometryReflectionPacketContract.MAX_OWNERS
                        && table.size() == GeometryReflectionPacketContract.MAX_OWNERS,
                "owner table rejects entries above the bounded owner count");
    }

    private static void verifyGenericCaptureSeamRemainsTypeAgnostic() throws Exception {
        String mixin = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/java/com/metallum/mixin/render/GeometryReflectionModelFeatureRendererMixin.java"));
        require(mixin.contains("@Mixin(ModelFeatureRenderer.class)")
                        && mixin.contains("method = \"prepareModel\"")
                        && !mixin.contains("EntityType"),
                "the packet uses the generic standard model seam without an entity-type allowlist");
    }

    private static GeometryReflectionPacketContract.Material material(
            String id, int width, int height, String sampler, boolean required) {
        return material(id, width, height, sampler(sampler), required);
    }

    private static GeometryReflectionPacketContract.Material material(
            String id, int width, int height, GeometryReflectionPacketContract.SamplerKey sampler, boolean required) {
        return new GeometryReflectionPacketContract.Material(id, width, height, "RGBA8_UNORM", sampler, required);
    }

    private static GeometryReflectionPacketContract.SamplerKey samplerVariant(
            String addressU, String addressV,
            String minFilter, String magFilter, int maxAnisotropy, java.util.OptionalDouble maxLod) {
        return new GeometryReflectionPacketContract.SamplerKey(addressU, addressV,
                minFilter, magFilter, maxAnisotropy, maxLod);
    }

    private static GeometryReflectionPacketContract.SamplerKey sampler(String name) {
        return switch (name) {
            case "linear" -> new GeometryReflectionPacketContract.SamplerKey(
                    "CLAMP_TO_EDGE", "CLAMP_TO_EDGE", "LINEAR", "LINEAR", 1, java.util.OptionalDouble.empty());
            case "nearest" -> new GeometryReflectionPacketContract.SamplerKey(
                    "CLAMP_TO_EDGE", "CLAMP_TO_EDGE", "NEAREST", "NEAREST", 1, java.util.OptionalDouble.empty());
            case "repeat" -> new GeometryReflectionPacketContract.SamplerKey(
                    "REPEAT", "REPEAT", "LINEAR", "LINEAR", 1, java.util.OptionalDouble.empty());
            case "anisotropic" -> new GeometryReflectionPacketContract.SamplerKey(
                    "CLAMP_TO_EDGE", "CLAMP_TO_EDGE", "LINEAR", "LINEAR", 8, java.util.OptionalDouble.empty());
            default -> throw new IllegalArgumentException(name);
        };
    }

    private static boolean overlaps(GeometryReflectionPacketContract.Tile a, GeometryReflectionPacketContract.Tile b) {
        int gutter = GeometryReflectionPacketContract.ATLAS_GUTTER;
        return a.x() - gutter < b.x() + b.width() + gutter
                && a.x() + a.width() + gutter > b.x() - gutter
                && a.y() - gutter < b.y() + b.height() + gutter
                && a.y() + a.height() + gutter > b.y() - gutter;
    }

    private static float[] triangle() {
        float[] values = new float[36];
        for (int i = 0; i < values.length; i++) values[i] = i / 10f;
        return values;
    }

    private static float[] transform(float x) {
        return new float[]{1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, x, 0, 0, 1};
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
