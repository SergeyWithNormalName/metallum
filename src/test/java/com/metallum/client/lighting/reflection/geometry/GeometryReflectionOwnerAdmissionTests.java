package com.metallum.client.lighting.reflection.geometry;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/** CPU regression for deterministic bounded owner admission and stale-source revocation. */
public final class GeometryReflectionOwnerAdmissionTests {
    private static final UUID COW = UUID.fromString("58f302e8-eb07-49ee-b754-eb923bd1d01e");
    private static final UUID PIG = UUID.fromString("e3a9f91e-7c76-4e01-a008-66eeecc43915");

    private GeometryReflectionOwnerAdmissionTests() { }

    public static void main(String[] args) throws Exception {
        equalPriorityCowPigSurviveSubmitOrder();
        higherPriorityOwnerEvictsAndRevokes();
        localPlayerSurvivesFullAdmission();
        eightDynamicOwnersRemainStableAcrossSubmitOrder();
        activePacketAndTextureArrayFailClosedAfterEviction();
        System.out.println("GEOMETRY_REFLECTION_OWNER_ADMISSION PASS legacy_cap=4 dynamic_cap=8 deterministic-ties replacement-revokes-stale-source-and-texture");
    }

    private static void equalPriorityCowPigSurviveSubmitOrder() {
        List<GeometryReflectionOwnerAdmission.Candidate> crowd = new ArrayList<>(List.of(
                candidate(COW, 1.0), candidate(PIG, 1.0),
                candidate("02a5cc50-d162-45c0-aba1-144102c2fac4", 4.0),
                candidate("bf27d9e7-85bb-4dae-ae6b-59eab3d3f59b", 4.0),
                candidate("88c8a064-77ab-4d01-9364-390c0814b096", 4.0),
                candidate("f379e111-3f69-4156-a7b2-269b88d19e0b", 4.0)));
        crowd.sort(java.util.Comparator.comparing(GeometryReflectionOwnerAdmission.Candidate::owner));
        List<UUID> expected = null;
        do {
            for (int frameId : new int[] {199, 208}) {
                GeometryReflectionOwnerAdmission.Frame selection = new GeometryReflectionOwnerAdmission.Frame();
                for (var owner : crowd) selection.offer(owner.owner(), owner.distanceSquared());
                List<UUID> actual = selection.selected().stream()
                        .map(GeometryReflectionOwnerAdmission.Candidate::owner).toList();
                require(actual.size() == 4 && actual.contains(COW) && actual.contains(PIG),
                        "Cow and Pig at equal top priority must survive frame " + frameId + " under the 4-owner cap");
                if (expected == null) expected = actual;
                else require(expected.equals(actual), "admission must be identical for every submit permutation");
            }
        } while (nextPermutation(crowd));

        GeometryReflectionOwnerAdmission.Selection duplicateSafe = new GeometryReflectionOwnerAdmission.Selection();
        duplicateSafe.offer(candidate(COW, 2.0));
        duplicateSafe.offer(candidate(COW, 1.0)); // Multiple model submits for one entity count once.
        duplicateSafe.offer(candidate(PIG, 1.0));
        var cowRecord = duplicateSafe.snapshot().stream()
                .filter(candidate -> candidate.owner().equals(COW)).findFirst().orElseThrow();
        require(duplicateSafe.snapshot().size() == 2
                        && cowRecord.distanceSquared() == 1.0,
                "duplicate model parts must update one owner record, not consume extra budget");
    }

    private static void higherPriorityOwnerEvictsAndRevokes() {
        UUID a = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID b = UUID.fromString("00000000-0000-0000-0000-000000000002");
        UUID c = UUID.fromString("00000000-0000-0000-0000-000000000003");
        UUID d = UUID.fromString("00000000-0000-0000-0000-000000000004");
        UUID closer = UUID.fromString("00000000-0000-0000-0000-000000000005");
        GeometryReflectionOwnerAdmission.Frame frame = new GeometryReflectionOwnerAdmission.Frame(List.of(a, b, c, d));
        frame.offer(a, 1.0);
        frame.offer(b, 2.0);
        frame.offer(c, 3.0);
        frame.offer(d, 4.0);
        frame.offer(closer, 0.5);
        require(frame.selected().size() == GeometryReflectionOwnerAdmission.MAX_OWNERS
                        && frame.admits(closer) && !frame.admits(d),
                "a nearer owner must replace the worst owner without raising the cap");
        require(frame.shouldRevokeRetained(d) && !frame.shouldRevokeRetained(a)
                        && !frame.shouldRevokeRetained(UUID.fromString("00000000-0000-0000-0000-000000000006")),
                "a submitted retained loser is revoked while an offscreen owner stays under normal expiry");
        require(GeometryReflectionOwnerAdmission.MAX_OWNERS == 4
                        && GeometryReflectionOwnerAdmission.MAX_RETAINED_OWNERS == 32,
                "admission bounds remain fixed");
    }

    private static void eightDynamicOwnersRemainStableAcrossSubmitOrder() {
        var local = new UUID(0L, 199L);
        var crowd = new ArrayList<GeometryReflectionOwnerAdmission.Candidate>();
        for (int rank = 1; rank <= 9; rank++) crowd.add(candidate(new UUID(0L, rank), rank));
        crowd.add(candidate(local, 400.0));
        var frame = new GeometryReflectionOwnerAdmission.Frame(List.of(new UUID(0L, 8L)), local,
                GeometryReflectionOwnerAdmission.MAX_DYNAMIC_OWNERS);
        var reverse = new GeometryReflectionOwnerAdmission.Frame(List.of(), local,
                GeometryReflectionOwnerAdmission.MAX_DYNAMIC_OWNERS);
        for (var c : crowd) {
            frame.offer(c.owner(), c.distanceSquared());
            frame.offer(c.owner(), c.distanceSquared()); // Repeated material parts are one owner.
        }
        for (var c : crowd.reversed()) reverse.offer(c.owner(), c.distanceSquared());
        require(frame.selected().equals(reverse.selected()) && frame.selected().size() == 8
                        && frame.selected().getFirst().owner().equals(local)
                        && frame.selected().getLast().owner().equals(new UUID(0L, 7L))
                        && frame.shouldRevokeRetained(new UUID(0L, 8L)),
                "the eight-owner path keeps the local player, nearest seven and exact retained revocation");
    }

    private static void activePacketAndTextureArrayFailClosedAfterEviction() throws Exception {
        String capture = Files.readString(Path.of(
                "src/main/java/com/metallum/client/lighting/reflection/geometry/GeometryReflectionModelCapture.java"));
        String resources = Files.readString(Path.of(
                "src/main/java/com/metallum/client/metal/render/GeometryReflectionGpuResources.java"));
        String mixin = Files.readString(Path.of(
                "src/main/java/com/metallum/mixin/render/GeometryReflectionOwnerAdmissionMixin.java"));
        String mixinConfig = Files.readString(Path.of("src/main/resources/metallum.mixins.json"));
        String identityMixin = Files.readString(Path.of(
                "src/main/java/com/metallum/mixin/render/EntityRenderDispatcherReflectionIdentityMixin.java"));
        require(mixin.contains("@Mixin(SubmitNodeStorage.class)")
                        && mixin.contains("method = \"submitModel\"")
                        && mixinConfig.contains("render.GeometryReflectionOwnerAdmissionMixin")
                        && capture.contains("PENDING_ADMISSION.remove(submits)")
                        && capture.contains("current.admission.admits((UUID) owner.token)"),
                "selection is collected before prepareFrame and only admitted entities reach vertex capture");
        require(identityMixin.contains("@Mixin(EntityRenderDispatcher.class)")
                        && identityMixin.contains("method = \"extractEntity\"")
                        && identityMixin.contains("metallum$setUuid(entity.getUUID())")
                        && mixinConfig.contains("render.EntityRenderDispatcherReflectionIdentityMixin"),
                "entity owner identity is assigned after concrete renderer extraction, including bridge overrides");
        require(capture.contains("current.admission.shouldRevokeRetained(uuid)")
                        && capture.contains("filter(owner -> owner.lastSeenFrame == current.frame)")
                        && capture.contains("assignMaterialSlots(visibleOwners, current)"),
                "displaced submitted owners leave retained state and the current BVH/material packet");
        require(capture.contains("PENDING_ADMISSION.clear()")
                        && capture.contains("textureResourceGeneration++"),
                "reload clears pending admission together with retained sources and texture identities");
        require(resources.contains("if (wanted == null || wanted.isEmpty())")
                        && resources.contains("ensureTransparentEntityArray(commands, true)")
                        && resources.contains("GeometryReflectionEntityTextureArray.sameMaterials(wanted, uploadedArrayMaterials)"),
                "an empty or replaced layer selection cannot keep sampling the previous entity textures");
    }

    private static void localPlayerSurvivesFullAdmission() {
        UUID player = new UUID(0, 5);
        var frame = new GeometryReflectionOwnerAdmission.Frame(List.of(), player);
        for (int i = 1; i <= 4; i++) frame.offer(new UUID(0, i), i);
        frame.offer(player, 64.0);
        frame.offer(new UUID(0, 6), 0.0);
        require(frame.selected().size() == 4 && frame.selected().getFirst().owner().equals(player)
                        && frame.admits(new UUID(0, 6)) && !frame.admits(new UUID(0, 4)),
                "the local player keeps a slot even when a third-person camera is nearer to other owners");
    }

    private static GeometryReflectionOwnerAdmission.Candidate candidate(UUID owner, double distanceSquared) {
        return new GeometryReflectionOwnerAdmission.Candidate(owner, distanceSquared);
    }

    private static GeometryReflectionOwnerAdmission.Candidate candidate(String owner, double distanceSquared) {
        return candidate(UUID.fromString(owner), distanceSquared);
    }

    private static boolean nextPermutation(List<GeometryReflectionOwnerAdmission.Candidate> values) {
        int i = values.size() - 2;
        while (i >= 0 && values.get(i).owner().compareTo(values.get(i + 1).owner()) >= 0) i--;
        if (i < 0) return false;
        int j = values.size() - 1;
        while (values.get(j).owner().compareTo(values.get(i).owner()) <= 0) j--;
        Collections.swap(values, i, j);
        for (int left = i + 1, right = values.size() - 1; left < right; left++, right--) {
            Collections.swap(values, left, right);
        }
        return true;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
