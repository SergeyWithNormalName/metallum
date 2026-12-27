package com.metallum.client.lighting.reflection.geometry;

import java.util.ArrayDeque;
import net.minecraft.core.SectionPos;

public final class GeometryReflectionTerrainPagePublisherTests {
    private static final float[][] EMPTY = new float[0][];
    private static final long KEY = SectionPos.asLong(1, 0, 0);

    public static void main(String[] args) { run(); }

    static void run() {
        GeometryReflectionAcceptedBoundsTests.main(new String[0]);
        GeometryReflectionAcceptedBoundsPublisherTests.main(new String[0]);
        acceptedSourceAndMotion();
        guardedColdSourceAndMutations();
        independentChestAndRelighting();
        canonicalCaptureOrderAndLighting();
        bufferedCaptureSignatures();
        sameRasterRevisionDuringEdits();
        acceptedOutputOrderingAndOwnerRetirement();
        timeoutAndIdentityChanges();
        sodiumOwnerWakeOnlyAffectsReadyColumn();
        detachedTaskAndRasterAuthorities();
        fairDetachedBudgetRetry();
        detachedBudgetNearTermDeadline();
        motionPrioritizesActualLeadingBand();
        peripheralAdmissionKeepsUsefulPages();
        denseIndexedFieldKeepsNearbyPages();
        displacedPageCanReclaimFartherBytes();
        captureAlreadyScheduledLeadingOrdinaryOutput();
        retainEarlyOrdinaryOutputWithinBudget();
        limitEarlyOrdinaryPendingSections();
        captureWideViewStockWithoutTakingNearCapacity();
        prepareReadyOwnersBeforeIndexAdmission();
        discoverOwnersReadyBeforeTheLeadingWindow();
        discoverOwnersAfterReversalWithinFrameBudget();
        discoverBothLeadingStripsOnADiagonal();
        discoverOuterUnbuiltOwnersWithoutChangingNearBudget();
        adaptiveReadyStartsUseOnlySpareWorkerCapacity();
        urgentReadyStartsProtectOnlyImminentBroadBounds();
        nextIndexReservePreservesCurrentSelectionAndExactOwnerCaps();
        retryOnlyDistinctNextIndexOwnersInRankOrder();
        spareFringeKeepsStockCapsAndSelectsSeparateDeadlines();
        projectTwoSectionTravelAcrossSignedBoundaries();
        projectedHorizonOnlySelectsEnteringAxes();
    }

    private static void acceptedSourceAndMotion() {
        Fixture f = new Fixture();
        f.publisher.chest(f.world, KEY, EMPTY);
        var first = f.publisher.frame();
        check(cell(first).chestKnown() && !cell(first).terrainKnown(), "Sodium task is not yet accepted");
        var work = f.begin(f.owner);
        check(!f.publisher.current(work, new Object(), KEY), "wrong owner cannot issue this output");
        var captured = GeometryReflectionScene.terrainPageCapture(work, triangle(3), true, null);
        check(captured.prepared() != null, "initial exact mesh already carries its bounded page at upload");
        f.publisher.accept(captured, f.owner);
        var source = f.publisher.frame();
        var page = cell(source).terrain();
        check(page == captured.prepared() && cell(source).terrainKnown() && f.work.isEmpty(),
                "Sodium accepts the forward mesh and exact reflection page together");
        check(cell(first).terrain() == null, "pinned frame remains immutable");
        f.center(1);
        check(cell(f.publisher.frame()).terrain() == page, "overlapping source page survives boundary crossing");
        f.center(24);
        check(cell(f.publisher.frame()) == null, "far page goes outside the active index");
        f.center(0);
        check(cell(f.publisher.frame()).terrain() == page, "same world-key page survives reentry");
        check(f.work.isEmpty() && f.publisher.frame() == f.publisher.frame(), "static view schedules no page builds");
    }

    private static void guardedColdSourceAndMutations() {
        Fixture f = new Fixture();
        f.publisher.chest(f.world, KEY, EMPTY);
        var work = f.begin(f.owner);
        f.publisher.accept(rawCapture(work, 3, "stone", "stone"), f.owner);
        var pending = cell(f.publisher.frame());
        check(!pending.terrainKnown() && pending.unknownBounds().getFirst().minX() > 18.9,
                "accepted cold geometry can bound unresolved content before its BVH is ready");
        f.publisher.invalidateTerrain(f.world, KEY);
        check(cell(f.publisher.frame()).unknownBounds().isEmpty(), "same-key mutation revokes narrowed uncertainty");
        f.complete();
        check(!cell(f.publisher.frame()).terrainKnown(), "revoked worker result cannot publish");
        var current = f.begin(f.owner);
        f.publisher.accept(rawCapture(current, 7, "glass", "glass"), f.owner);
        check(cell(f.publisher.frame()).unknownBounds().isEmpty(), "replacement uses unproven old-geometry envelope");
        f.complete();
        f.publisher.invalidateTerrainRange(f.world, 1, 0, 0, 1, 0, 0);
        check(cell(f.publisher.frame()).terrainKnown() && cell(f.publisher.frame()).chestKnown(),
                "range mutation preserves the still-drawn terrain until Sodium accepts its replacement");
    }

    private static void independentChestAndRelighting() {
        Fixture f = new Fixture();
        f.publisher.chest(f.world, KEY, EMPTY);
        f.publisher.accept(capture(f.begin(f.owner), 3, "dark", "stone"), f.owner);
        var terrain = cell(f.publisher.frame()).terrain();
        f.publisher.accept(capture(f.begin(f.owner), 3, "light", "stone"), f.owner);
        check(cell(f.publisher.frame()).terrain() == terrain, "relighting preserves geometric proof during preparation");
        f.complete();
        var relit = cell(f.publisher.frame()).terrain();
        check(relit != terrain, "fresh radiance eventually replaces old page");
        f.publisher.accept(capture(f.begin(f.owner), 3, "light", "stone"), f.owner);
        check(f.work.isEmpty() && cell(f.publisher.frame()).terrain() == relit, "byte-equivalent accepted source reused");
        f.publisher.chest(f.world, KEY, triangle(5));
        check(cell(f.publisher.frame()).terrain() == relit && cell(f.publisher.frame()).chest() != null
                        && f.work.isEmpty(),
                "chest appears inline as an independent resident page");
        f.publisher.invalidateChestMaterial();
        check(cell(f.publisher.frame()).terrain() == relit && !cell(f.publisher.frame()).chestKnown(),
                "chest atlas loss revokes only its material-dependent source");
        f.publisher.chest(f.world, KEY, EMPTY);
        f.publisher.invalidateChestMaterial();
        check(cell(f.publisher.frame()).chestKnown() && cell(f.publisher.frame()).chest() == null,
                "loaded chest-free cell needs no chest atlas");
    }

    private static void acceptedOutputOrderingAndOwnerRetirement() {
        Fixture f = new Fixture();
        var before = f.begin(f.owner);
        var after = f.begin(f.owner);
        f.publisher.accept(capture(before, 3, "first", "first"), f.owner);
        check(cell(f.publisher.frame()).terrainKnown(), "accepted older output is authoritative while newer task runs");
        var competing = capture(after, 9, "second", "second");
        check(competing.prepared() != null, "uncertain earlier upload forces exact replacement preparation");
        f.publisher.accept(competing, f.owner);
        check(f.work.isEmpty() && cell(f.publisher.frame()).terrain() == competing.prepared(),
                "overlapping cold outputs switch without a coverage hole");
        var newOwner = new Object();
        var newest = f.begin(newOwner);
        f.publisher.accept(capture(newest, 4, "third", "third"), newOwner);
        var replacement = cell(f.publisher.frame()).terrain();
        f.publisher.retire(f.world, KEY, f.owner);
        check(cell(f.publisher.frame()).terrain() == replacement, "late owner removal cannot retire replacement");
        f.publisher.column(f.world, SectionPos.x(KEY), SectionPos.z(KEY));
        check(cell(f.publisher.frame()) == null, "column unload revokes resident content");
    }

    private static void bufferedCaptureSignatures() {
        // Exercise partial, full and repeated batches, then reuse the same worker on a small page.
        // Use the original byte layout independently of the production serializer.
        for (int count : new int[]{0, 1, 31, 32, 33, 63, 64, 65, 1024, 1, 0}) {
            var f = new Fixture();
            var values = new float[count][];
            for (int i = 0; i < count; i++) {
                float[] t = triangle((count - i) % 15)[0];
                t[3] = -0.0f;
                t[11] = i;
                for (int lane = 12; lane < t.length; lane++) t[lane] = (lane + i) / 4096.0f;
                values[i] = t;
            }
            var capture = GeometryReflectionScene.terrainPageCapture(f.begin(f.owner), values, true, null);
            var full = java.nio.ByteBuffer.allocate(4 + count * 35 * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            var hits = java.nio.ByteBuffer.allocate(4 + count * 20 * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            full.putInt(count);
            hits.putInt(count);
            for (float[] tri : GeometryReflectionTerrainPage.canonicalOrder(values)) {
                for (int lane = 0; lane < tri.length; lane++) {
                    if (lane != 11) full.putInt(Float.floatToRawIntBits(tri[lane]));
                    if (lane < 11 || lane == 12 || lane == 13 || lane == 16 || lane == 17 || lane == 20
                            || lane == 21 || lane == 27 || lane == 31 || lane == 35) {
                        hits.putInt(Float.floatToRawIntBits(tri[lane]));
                    }
                }
            }
            try {
                var sha = java.security.MessageDigest.getInstance("SHA-256");
                var hex = java.util.HexFormat.of();
                check(capture.valid() && !full.hasRemaining() && !hits.hasRemaining()
                                && capture.contentSignature().equals(hex.formatHex(sha.digest(full.array())))
                                && capture.intersectionSignature().equals(hex.formatHex(sha.digest(hits.array()))),
                        "terrain page byte layout changed for " + count + " triangles");
            } catch (java.security.NoSuchAlgorithmException impossible) {
                throw new AssertionError(impossible);
            }
        }
    }

    private static void canonicalCaptureOrderAndLighting() {
        Fixture f = new Fixture();
        var first = triangle(5)[0];
        var second = triangle(2)[0];
        var overlap = second.clone();
        second[14] = .2f; overlap[14] = .4f;
        var captured = GeometryReflectionScene.terrainPageCapture(f.begin(f.owner),
                new float[][]{first, overlap, second}, true, null);
        f.publisher.accept(captured, f.owner);
        var original = cell(f.publisher.frame()).terrain();

        var reordered = GeometryReflectionScene.terrainPageCapture(f.begin(f.owner),
                new float[][]{second, first, overlap}, true, null);
        check(captured.contentSignature().equals(reordered.contentSignature()), "mesh order is not terrain content");
        f.publisher.accept(reordered, f.owner);
        check(f.work.isEmpty() && cell(f.publisher.frame()).terrain() == original,
                "reordered accepted mesh keeps its page and does not rebuild");

        var bright = second.clone();
        bright[14] = .7f;
        bright[24] = .8f;
        var relight = GeometryReflectionScene.terrainPageCapture(f.begin(f.owner),
                new float[][]{first, bright, overlap}, true, null);
        check(!captured.contentSignature().equals(relight.contentSignature())
                        && captured.intersectionSignature().equals(relight.intersectionSignature()),
                "relighting changes appearance while coincident triangles keep equal geometry authority");
        f.publisher.accept(relight, f.owner);
        check(cell(f.publisher.frame()).terrain() == original, "relighting has no intermediate coverage hole");
        f.complete();
        check(cell(f.publisher.frame()).terrain() != original, "new radiance is eventually visible");
    }

    private static void sameRasterRevisionDuringEdits() {
        Fixture f = new Fixture();
        var old = GeometryReflectionScene.terrainPageCapture(f.begin(f.owner), triangle(3), true, null);
        f.publisher.accept(old, f.owner);
        var previousFrame = f.publisher.frame();
        var previousPage = cell(previousFrame).terrain();
        f.publisher.invalidateTerrain(f.world, KEY);
        var firstEdit = f.begin(f.owner);
        f.publisher.invalidateTerrain(f.world, KEY);
        var secondEdit = f.begin(f.owner);
        check(!f.publisher.current(firstEdit, f.owner, KEY) && f.publisher.current(secondEdit, f.owner, KEY),
                "a later edit cancels the previous task's fresh-source authority");
        check(f.publisher.frame() == previousFrame && cell(previousFrame).terrain() == previousPage,
                "old exact raster page remains visible before upload");

        var intermediate = GeometryReflectionScene.terrainPageCapture(firstEdit, triangle(4), true, null);
        check(intermediate.prepared() != null, "mutating output carries a prebuilt immutable page");
        f.publisher.accept(intermediate, f.owner);
        check(cell(f.publisher.frame()).terrain() == intermediate.prepared() && f.work.isEmpty(),
                "if Sodium accepts that earlier output, it displays its exact page immediately");
        var finalEdit = GeometryReflectionScene.terrainPageCapture(secondEdit, triangle(7), true, null);
        f.publisher.accept(finalEdit, f.owner);
        check(cell(f.publisher.frame()).terrain() == finalEdit.prepared() && f.work.isEmpty(),
                "latest accepted geometry replaces it without an intermediate guard");
        f.publisher.invalidateTerrain(f.world, KEY);
        check(!f.publisher.air(f.world, 1, KEY) && cell(f.publisher.frame()).terrain() == finalEdit.prepared(),
                "physical AIR alone cannot remove the still-drawn mesh");
        var acceptedRemoval = GeometryReflectionScene.terrainPageCapture(f.begin(f.owner), EMPTY, true, null);
        f.publisher.accept(acceptedRemoval, f.owner);
        check(cell(f.publisher.frame()).terrainKnown() && cell(f.publisher.frame()).terrain() == null,
                "accepted empty swaps removal directly into the index");
    }

    private static void timeoutAndIdentityChanges() {
        Fixture f = new Fixture();
        var stale = f.begin(f.owner);
        check(preloadKeys(f.publisher, 1000, 1000, 900_000_000L).contains(KEY), "cancelled pre-execute job can recover");
        f.publisher.accept(rawCapture(stale, 3, "old", "old"), f.owner);
        f.publisher.reset(f.world, 2);
        f.publisher.center(f.world, 2, 0, -2, -2, 0, 0);
        f.complete();
        check(cell(f.publisher.frame()) == null, "atlas epoch rejects queued work");
        f.publisher.air(f.world, 2, KEY);
        check(cell(f.publisher.frame()).terrainKnown() && cell(f.publisher.frame()).terrain() == null,
                "verified empty is distinct from unavailable");
        f.publisher.reset(new Object(), 2);
        check(f.publisher.frame() == null, "world switch clears selectable frame");
    }

    private static void sodiumOwnerWakeOnlyAffectsReadyColumn() {
        Fixture f = new Fixture();
        long column = SectionPos.asLong(1, 1, 0);
        long neighbor = SectionPos.asLong(0, 0, 0);
        f.publisher.unavailable(f.world, KEY, 0, GeometryReflectionTerrainPagePublisher.UnavailableSource.SODIUM_OWNER);
        f.publisher.unavailable(f.world, column, 0, GeometryReflectionTerrainPagePublisher.UnavailableSource.CLIENT_COLUMN);
        f.publisher.unavailable(f.world, neighbor, 0, GeometryReflectionTerrainPagePublisher.UnavailableSource.SODIUM_OWNER);
        f.publisher.sodiumColumnReady(new Object(), 1, 0, key -> null);
        check(!preloadKeys(f.publisher, 1000, 1000, 0).contains(KEY), "different worlds cannot clear owner retry");
        f.publisher.sodiumColumnReady(f.world, 1, 0, key -> null);
        var eligible = preloadKeys(f.publisher, 1000, 1000, 0);
        check(eligible.contains(KEY) && !eligible.contains(column) && !eligible.contains(neighbor),
                "readiness wakes the exact owner retry while preserving unrelated fences");
    }

    private static void detachedTaskAndRasterAuthorities() {
        Fixture f = new Fixture();
        f.publisher.chest(f.world, KEY, EMPTY);
        Object detached = new Object();
        var detachedTicket = f.publisher.beginDetached(f.world, 1, KEY, detached, 2, 0);
        var cold = GeometryReflectionScene.terrainPageCapture(detachedTicket, triangle(3), true, null);
        f.publisher.invalidateDetachedHalo(f.world, SectionPos.asLong(2, 1, 1));
        check(!f.publisher.acceptDetached(cold, detached) && !cell(f.publisher.frame()).terrainKnown(),
                "a changed halo rejects a pending detached capture");

        detachedTicket = f.publisher.beginDetached(f.world, 1, KEY, detached, 3, 0);
        cold = GeometryReflectionScene.terrainPageCapture(detachedTicket, triangle(3), true, null);
        check(f.publisher.acceptDetached(cold, detached)
                        && f.publisher.detachedResident(f.world, KEY, detached),
                "exact detached capture has separate provenance");
        var raster = f.begin(f.owner);
        check(cell(f.publisher.frame()).terrain() == cold.prepared(),
                "ordinary owner creation retains the current detached page until actual upload");
        f.publisher.accept(GeometryReflectionScene.terrainPageCapture(raster, triangle(3), true, null), f.owner);
        check(!f.publisher.detachedResident(f.world, KEY, detached)
                        && cell(f.publisher.frame()).terrain() == cold.prepared()
                        && f.publisher.beginDetached(f.world, 1, KEY, detached, 4, 0) == null,
                "raster assumes authority over byte-equivalent page without rebuilding it");
        f.publisher.invalidateDetachedHalo(f.world, SectionPos.asLong(2, 1, 1));
        check(cell(f.publisher.frame()).terrainKnown(), "detached halo fence cannot clear accepted raster geometry");
        f.publisher.column(f.world, 1, 0);
        var empty = f.publisher.beginDetached(f.world, 1, KEY, new Object(), 5, 0);
        f.publisher.discard(empty);
        f.publisher.chest(f.world, KEY, EMPTY);
        detachedTicket = f.publisher.beginDetached(f.world, 1, KEY, detached, 6, 0);
        check(f.publisher.acceptDetached(GeometryReflectionScene.terrainPageCapture(detachedTicket, EMPTY, true, null), detached)
                        && cell(f.publisher.frame()).terrainKnown() && cell(f.publisher.frame()).terrain() == null,
                "a valid empty detached result is explicit known empty");
        f.publisher.column(f.world, 2, 1);
        check(!cell(f.publisher.frame()).terrainKnown(), "any physical halo column turnover revokes known detached coverage");
    }

    private static void fairDetachedBudgetRetry() {
        var f = new PrefetchFixture(1L << 20);
        f.center(0);
        long older = horizontalKey(0), newer = horizontalKey(1), absent = horizontalKey(2);
        f.publisher.unavailable(f.world, absent, f.now, GeometryReflectionTerrainPagePublisher.UnavailableSource.SODIUM_OWNER);
        f.publisher.deferDetachedBudget(new Object(), absent);
        f.publisher.deferDetachedBudget(f.world, older);
        f.publisher.deferDetachedBudget(f.world, newer);
        f.publisher.deferDetachedBudget(f.world, older);
        check(preloadKeys(f.publisher, 2, 2, f.now).equals(java.util.List.of(older, newer)),
                "budget-deferred exact inputs get the next two slots without a retry timer or rank displacement");
        var ticket = f.publisher.beginDetached(f.world, 1, older, f.owner, 2, f.now);
        check(ticket != null && preloadKeys(f.publisher, 1, 2, f.now).equals(java.util.List.of(newer)),
                "the oldest request consumes its deferral before the next eligible candidate");
        f.publisher.unavailable(f.world, newer, f.now, GeometryReflectionTerrainPagePublisher.UnavailableSource.SODIUM_OWNER);
        var next = f.preloads();
        check(!next.contains(absent) && !next.contains(newer),
                "an actual unavailable observation can still set normal source backoff");
        f.center(100);
        check(!f.preloads().contains(older), "a deferral cannot schedule a section outside capture");
    }

    private static void detachedBudgetNearTermDeadline() {
        var f = new PrefetchFixture(1L << 20);
        f.center(0, -1);
        int width = GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS;
        int margin = GeometryReflectionTerrainPagePublisher.INDEX_MARGIN;
        long trailing = horizontalKey(width + margin), inbound = horizontalKey(-margin - 1);
        long alreadyIndexed = horizontalKey(0);
        f.publisher.deferDetachedBudget(f.world, trailing);
        f.publisher.deferDetachedBudget(f.world, inbound);
        f.publisher.deferDetachedBudget(f.world, alreadyIndexed);
        var priorities = f.preloads();
        check(priorities.getFirst() == alreadyIndexed && priorities.indexOf(inbound) < priorities.indexOf(trailing),
                "current query cells precede the incoming fringe, which precedes trailing deferrals");
        f.center(-1, -1);
        check(f.preloads().getFirst() == inbound,
                "the incoming cell joins the current-index tier and resumes FIFO age there");
    }

    private static void motionPrioritizesActualLeadingBand() {
        var f = new PrefetchFixture(1L << 20);
        int width = GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS;
        f.center(0);
        check(f.preloads().getFirst() == horizontalKey(width / 2), "stationary camera prioritizes its own section");

        f.center(1);
        long forward = horizontalKey(1 + width + GeometryReflectionTerrainPagePublisher.INDEX_MARGIN);
        long behind = horizontalKey(1 - GeometryReflectionTerrainPagePublisher.INDEX_MARGIN - 1);
        check(f.preloads().indexOf(forward) < f.preloads().indexOf(behind),
                "forward crossing promotes genuinely off-index terrain even with a zero lead hint");

        f.center(0, 1);
        forward = horizontalKey(width + GeometryReflectionTerrainPagePublisher.INDEX_MARGIN);
        behind = horizontalKey(-GeometryReflectionTerrainPagePublisher.INDEX_MARGIN - 1);
        check(f.preloads().indexOf(behind) < f.preloads().indexOf(forward),
                "reverse crossing overrides a still-forward camera hint");
        long revision = f.publisher.frame().revision();
        f.now += 1_000_000_000L;
        f.center(0);
        check(f.preloads().getFirst() == horizontalKey(width / 2) && f.publisher.frame().revision() == revision,
                "stopping expires the movement priority without advancing published source identity");

        f.center(48, 1);
        check(f.preloads().getFirst() == horizontalKey(48 + width / 2),
                "a camera cut clears prior lead and prioritizes the newly placed camera");
    }

    private static void denseIndexedFieldKeepsNearbyPages() {
        int center = GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS / 2;
        long bytes = GeometryReflectionTerrainPage.buildFastCanonical(0, 0, 0, triangle(3)).byteLength();
        var f = new PrefetchFixture(2 * bytes);
        f.center(0);
        long near = horizontalKey(center), far = horizontalKey(0), adjacent = horizontalKey(center - 1);
        f.publisher.chest(f.world, far, EMPTY);
        check(f.prepare(far) && f.prepare(adjacent), "fill all bytes with indexed terrain");
        var retained = cell(f.publisher.frame(), adjacent).terrain();
        check(f.prepare(near) && cell(f.publisher.frame(), near).terrainKnown(),
                "an indexed canopy cannot lock out a new camera page");
        var displaced = cell(f.publisher.frame(), far);
        check(!displaced.terrainKnown() && displaced.terrain() == null && displaced.chestKnown(),
                "pressure leaves the distant terrain unknown without erasing chest evidence");
        check(!f.prepare(far) && !f.preloads().contains(far),
                "stationary pressure must not schedule the same rejected geometry every frame");
        check(f.prepare(horizontalKey(center + 1)) && cell(f.publisher.frame(), adjacent).terrain() == retained,
                "equal-distance pages cannot evict one another");
        f.center(-center);
        check(f.prepare(far) && cell(f.publisher.frame(), far).terrainKnown(),
                "walking towards the evicted page admits a new exact capture");
        check(cell(f.publisher.frame(), adjacent).terrain() == retained,
                "reacquisition keeps the closer of the two old pages");
    }

    private static void displacedPageCanReclaimFartherBytes() {
        int center = GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS / 2;
        long small = GeometryReflectionTerrainPage.buildFastCanonical(0, 0, 0, triangle(3)).byteLength();
        var f = new PrefetchFixture(2 * small);
        f.center(0);
        long near = horizontalKey(center), middle = horizontalKey(center - 1), far = horizontalKey(0);
        float[][] large = {triangle(3)[0], triangle(4)[0]};
        f.publisher.chest(f.world, middle, EMPTY);
        check(f.prepare(near) && f.prepare(middle, large) && !cell(f.publisher.frame(), middle).terrainKnown(),
                "the larger page cannot displace the camera page");
        check(f.prepare(far) && cell(f.publisher.frame(), far).terrainKnown(),
                "a smaller, more distant page fills the remaining gap");
        f.now += 200_000_000L;
        check(!f.preloads().contains(middle), "no retry while protected bytes prevent admission");
        f.publisher.retire(f.world, near, f.owner);
        check(f.preloads().contains(middle) && f.prepare(middle, large)
                        && cell(f.publisher.frame(), middle).terrainKnown(),
                "a stationary camera can reuse free and reclaimable bytes together");
    }

    private static void peripheralAdmissionKeepsUsefulPages() {
        int width = GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS;
        int index = GeometryReflectionTerrainPagePublisher.INDEX_MARGIN;
        long bytes = GeometryReflectionTerrainPage.buildFastCanonical(0, 0, 0, triangle(3)).byteLength();
        var f = new PrefetchFixture(2 * bytes);
        f.center(0, 1);
        long active = horizontalKey(width / 2);
        long stale = horizontalKey(-index - 1);
        long lead = horizontalKey(width + index);
        check(f.prepare(active) && f.prepare(stale) && f.prepare(lead), "warm active and peripheral pages");
        var activePage = cell(f.publisher.frame(), active).terrain();
        long weaker = horizontalKey(-index - 2);
        check(f.prepare(weaker), "initial weak admission is measured");
        f.now += 200_000_000L;
        check(!f.preloads().contains(weaker) && !f.prepare(weaker),
                "static pressure does not re-request a known unsuccessful peripheral allocation");
        check(cell(f.publisher.frame(), active).terrain() == activePage,
                "cache churn cannot evict a currently indexed page");

        f.center(1, 1);
        check(cell(f.publisher.frame(), lead).terrain() != null,
                "lead rank replaces low-value cached bytes and preserves exact page into the next field");
        f.center(-1, -1);
        check(cell(f.publisher.frame(), stale) == null, "worse trailing bytes supplied the leading page allocation");
        check(cell(f.publisher.frame(), active).terrain() == activePage,
                "the pinned overlapping page keeps its instance across a reversal");
        f.publisher.retire(f.world, active, f.owner);
        f.center(0, 1);
        check(f.preloads().contains(weaker) && f.prepare(weaker),
                "viewport changes and available bytes allow real recapture rather than asserting stale coverage");
    }

    private static void captureAlreadyScheduledLeadingOrdinaryOutput() {
        var f = new PrefetchFixture(1L << 20);
        int width = GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS;
        long early = horizontalKey(width + 5);
        f.center(0);
        check(f.publisher.begin(f.world, 1, early, f.owner, 1, f.now) == null,
                "a stationary camera keeps the ordinary admission range");
        f.center(1, 1);
        check(!f.preloads().contains(early)
                        && f.publisher.beginDetached(f.world, 1, early, f.owner, 2, f.now) == null,
                "early ordinary authority introduces no standalone or detached preloads");
        check(f.publisher.begin(f.world, 1, SectionPos.asLong(width + 5, 0, 6), f.owner, 2, f.now) == null
                        && f.publisher.begin(f.world, 1, SectionPos.asLong(width + 5, 6, 0), f.owner, 2, f.now) == null
                        && f.publisher.begin(f.world, 1, horizontalKey(-6), f.owner, 2, f.now) == null,
                "early capture excludes sideways, vertical and trailing work");

        var ticket = f.publisher.begin(f.world, 1, early, f.owner, 3, f.now);
        check(ticket != null && f.publisher.preload(1, 1, f.now).size() == 1,
                "a far stock capture keeps normal preload capacity available");
        var output = GeometryReflectionScene.terrainPageCapture(ticket, triangle(4), true, null);
        f.publisher.accept(output, f.owner);
        check(cell(f.publisher.frame(), early) == null, "future accepted geometry stays outside the current query field");
        for (int x = 2; x <= 5; x++) f.center(x, 1);
        check(cell(f.publisher.frame(), early).terrain() == output.prepared(),
                "the exact stock page is present on first directory admission");
        f.center(32, 1);
        check(f.publisher.begin(f.world, 1, horizontalKey(32 + width + 5), f.owner, 4, f.now) == null,
                "a camera cut clears early capture eligibility until actual movement resumes");
        f.center(5);
        check(cell(f.publisher.frame(), early).terrain() == output.prepared(),
                "a same-world cut can revisit still-valid accepted geometry");
        f.publisher.column(f.world, SectionPos.x(early), SectionPos.z(early));
        check(cell(f.publisher.frame(), early) == null, "column turnover revokes an early accepted page");

        f.center(6, -1);
        long another = horizontalKey(6 + width + 5);
        var oldAtlas = f.publisher.begin(f.world, 1, another, f.owner, 5, f.now);
        check(oldAtlas != null, "actual continuing movement can issue another early capture");
        var oldOutput = GeometryReflectionScene.terrainPageCapture(oldAtlas, triangle(6), true, null);
        f.publisher.center(f.world, 2, 11, -2, -4, 15, 0);
        f.publisher.accept(oldOutput, f.owner);
        check(cell(f.publisher.frame(), another) == null, "an atlas cut never reuses an early output from the old epoch");
    }

    private static void retainEarlyOrdinaryOutputWithinBudget() {
        long bytes = GeometryReflectionTerrainPage.buildFastCanonical(0, 0, 0, triangle(3)).byteLength();
        var f = new PrefetchFixture(2 * bytes);
        int width = GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS;
        long active = horizontalKey(0), weaker = SectionPos.asLong(width / 2, 0, width / 2 + 2);
        long first = horizontalKey(width + 5);
        f.center(0, 1);
        check(f.prepare(active) && f.prepare(weaker), "warm an indexed page and a lower-priority peripheral page");
        var current = cell(f.publisher.frame(), active).terrain();
        check(f.prepare(first) && cell(f.publisher.frame(), active).terrain() == current,
                "early stock capture can replace weaker peripheral bytes without affecting current queries");
        for (int x = 1; x <= 5; x++) f.center(x, 1);
        check(cell(f.publisher.frame(), first).terrainKnown(), "future page survives the same shared memory budget");
        long nearby = horizontalKey(6);
        check(f.prepare(nearby), "fill the remaining budget with indexed geometry");
        long ahead = horizontalKey(5 + width + 5);
        check(f.prepare(ahead) && cell(f.publisher.frame(), first).terrainKnown()
                        && cell(f.publisher.frame(), nearby).terrainKnown(),
                "when all resident bytes are indexed, distant early admission cannot evict them");
        f.center(10, 1);
        check(cell(f.publisher.frame(), ahead) == null, "a rejected early page does not become known on directory admission");
    }

    private static void limitEarlyOrdinaryPendingSections() {
        var f = new PrefetchFixture(1L << 20);
        int x = GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS + 5;
        f.center(0, 1);
        var held = new java.util.ArrayList<GeometryReflectionTerrainPagePublisher.Ticket>();
        for (int i = 0; i < 12; i++) {
            var ticket = f.publisher.begin(f.world, 1, SectionPos.asLong(x, i / 4 - 2, i % 4 - 2), f.owner, 10 + i, f.now);
            check(ticket != null, "a distinct early pending section has capacity");
            held.add(ticket);
        }
        long extra = SectionPos.asLong(x, 1, 1);
        check(f.publisher.begin(f.world, 1, extra, f.owner, 23, f.now) == null,
                "outside the preload window, scheduled captures respect their separate pending bound");
        check(f.publisher.preload(1, 1, f.now).size() == 1, "early pending bound leaves normal preload independent");
        f.publisher.discard(held.removeFirst());
        check(f.publisher.begin(f.world, 1, extra, f.owner, 24, f.now) != null,
                "finishing an early capture releases its distinct pending slot");
    }

    private static void prepareReadyOwnersBeforeIndexAdmission() {
        var f = new PrefetchFixture(1L << 20);
        int width = GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS;
        f.center(0, 1);
        long far = horizontalKey(width + 5), near = horizontalKey(width + 3);
        check(!f.preloads().contains(far), "unowned distant cells do not create work");
        f.publisher.sodiumColumnReady(f.world, SectionPos.x(far), 0, key -> key == far ? f.owner : null);
        f.publisher.sodiumColumnReady(f.world, SectionPos.x(near), 0, key -> key == near ? f.owner : null);
        var plan = f.publisher.preload(4, 10, f.now);
        check(plan.size() == 4 && plan.get(0).key() == near && plan.get(1).key() == far
                        && plan.get(0).expectedOwner() == f.owner && plan.get(2).expectedOwner() == null,
                "the first reserved job follows the nearest actual leading deadline within the same cap");
        f.publisher.retire(f.world, far, new Object());
        check(f.preloads().contains(far), "retiring another owner cannot clear a ready candidate");
        var ticket = f.publisher.begin(f.world, 1, near, f.owner, 10, f.now);
        check(ticket != null && !f.preloads().contains(near), "an outstanding capture prevents duplicate prefetch");
        f.publisher.discard(ticket);
        f.publisher.retire(f.world, near, f.owner);
        check(!f.preloads().contains(near), "owner disposal clears its readiness");
        f.publisher.column(f.world, SectionPos.x(far), 0);
        check(!f.preloads().contains(far), "a physical column change clears the future candidate");

        int half = width / 2;
        f.publisher.center(f.world, 1, 0, -2, -half, half, 1);
        long northSouth = SectionPos.asLong(half, 0, half + 4);
        f.publisher.sodiumColumnReady(f.world, half, SectionPos.z(northSouth), key -> key == northSouth ? f.owner : null);
        check(f.publisher.preload(1, 1, f.now).getFirst().key() == northSouth,
                "the forward candidate policy is symmetric along world Z");
        f.publisher.center(f.world, 2, 0, -2, -half, half, 1);
        check(!f.preloads().contains(northSouth), "atlas replacement clears exact event-backed readiness");
    }

    private static void captureWideViewStockWithoutTakingNearCapacity() {
        var f = new PrefetchFixture(1L << 20);
        int half = GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS / 2;
        long wide = horizontalKey(half + 15), outside = horizontalKey(half + 17);
        f.center(0, 1, 10);
        check(f.publisher.begin(f.world, 1, wide, f.owner, 1, f.now) == null,
                "an owner at +15 is outside the effective ten-section stock capture reach");
        f.center(0, 1, 16);
        check(!f.preloads().contains(wide) && f.publisher.beginDetached(f.world, 1, wide, f.owner, 2, f.now) == null,
                "the wider effective renderer view passively captures only existing ordinary output");
        check(f.publisher.begin(f.world, 1, outside, f.owner, 3, f.now) == null,
                "stock capture is bounded by effective distance");
        long sideways = SectionPos.asLong(half + 15, 0, half + 1);
        check(f.publisher.begin(f.world, 1, sideways, f.owner, 4, f.now) == null,
                "the wide renderer view leaves the perpendicular admission strip unchanged");
        var accepted = f.publisher.begin(f.world, 1, wide, f.owner, 5, f.now);
        check(accepted != null, "stock output from the +15 observed owner has an exact capture ticket");
        for (int i = 0; i < 11; i++) {
            long key = SectionPos.asLong(half + 16, i / 5 - 1, i % 5 - 2);
            var other = f.publisher.begin(f.world, 1, key, f.owner, 6, f.now);
            check(other != null, "a distinct outer stock task has its own pending reserve");
        }
        long extraOuter = SectionPos.asLong(half + 16, 2, 1);
        check(f.publisher.begin(f.world, 1, extraOuter, f.owner, 7, f.now) == null,
                "the thirteenth outer stock ticket is denied");
        check(f.publisher.preload(1, 1, f.now).size() == 1,
                "outer ticket occupancy is independent of the ordinary candidate capacity");
        int nearX = GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS + 5;
        for (int i = 0; i < 12; i++) {
            long key = SectionPos.asLong(nearX, i / 4 - 2, i % 4 - 2);
            check(f.publisher.begin(f.world, 1, key, f.owner, 8, f.now) != null,
                    "outer pending tickets leave the original near capture reservation intact");
        }
        var output = GeometryReflectionScene.terrainPageCapture(accepted, triangle(5), true, null);
        f.publisher.accept(output, f.owner);
        check(f.publisher.begin(f.world, 1, extraOuter, f.owner, 9, f.now) != null,
                "accepting an outer stock output releases its original ticket slot");
        check(cell(f.publisher.frame(), wide) == null, "early accepted pages do not change terrain range");
        for (int x = 1; x <= 15 - half; x++) f.center(x, 1, 16);
        check(cell(f.publisher.frame(), wide).terrain() == output.prepared(),
                "the +15 accepted output is present when the directory reaches the source");
    }

    private static void discoverOwnersReadyBeforeTheLeadingWindow() {
        var f = new PrefetchFixture(1L << 20);
        int half = GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS / 2;
        long built = horizontalKey(half + 15), unbuilt = horizontalKey(half + 16);
        Object pendingOwner = new Object();
        f.center(0, 1, 16);
        f.publisher.sodiumColumnReady(f.world, SectionPos.x(built), 0, key -> f.owner);
        f.publisher.sodiumColumnReady(f.world, SectionPos.x(unbuilt), 0, key -> pendingOwner);
        check(!f.preloads().contains(built) && !f.preloads().contains(unbuilt),
                "stock owners may become live before the v15 event window");

        int firstEntry = 15 - (half + 3);
        for (int x = 1; x <= firstEntry + 1; x++) {
            f.center(x, 1, 16);
            for (int frame = 0; frame < 2; frame++)
                f.publisher.discoverLeadingOwners(f.world, key -> key == built ? f.owner : key == unbuilt ? pendingOwner : null);
            if (x < firstEntry) check(!f.preloads().contains(built), "lookups stay within the near deadline strip");
        }
        var first = f.publisher.preload(3, 48, f.now);
        check(first.get(0).key() == built && first.get(0).expectedOwner() == f.owner && first.get(0).allowBuiltOwner()
                        && first.get(1).key() == unbuilt && first.get(1).expectedOwner() == pendingOwner,
                "the earlier deadline leads, with both preexisting owners ahead of ordinary candidates");
        check(cell(f.publisher.frame(), built) == null, "finding a live built owner cannot publish unseen geometry");
        var ticket = f.publisher.begin(f.world, 1, built, f.owner, 1, f.now);
        check(ticket != null && f.publisher.preload(1, 48, f.now).getFirst().key() == unbuilt,
                "a captured owner stops consuming the reserved slot while its ordinary result is pending");
        f.publisher.accept(GeometryReflectionScene.terrainPageCapture(ticket, triangle(5), true, null), f.owner);
        for (int x = firstEntry + 2; x <= 15 - half; x++) f.center(x, 1, 16);
        check(cell(f.publisher.frame(), built).terrainKnown(), "the exact built source reaches the index before its query");
    }

    private static void discoverOwnersAfterReversalWithinFrameBudget() {
        var f = new PrefetchFixture(1L << 20);
        int half = GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS / 2;
        long outgoing = horizontalKey(2 * half + 4), returning = horizontalKey(-3);
        var checked = new java.util.HashSet<Long>();
        f.center(1, 1, 16);
        for (int frame = 0; frame < 10; frame++) {
            int previous = checked.size();
            f.publisher.discoverLeadingOwners(f.world, key -> {
                check(checked.add(key), "a stable discovery band does not repeat earlier lookups");
                return key == outgoing ? f.owner : null;
            });
            check(checked.size() - previous <= GeometryReflectionTerrainPagePublisher.OWNER_DISCOVERY_LOOKUPS,
                    "initial discovery respects its per-frame pointer lookup budget");
        }
        check(f.publisher.preload(1, 48, f.now).getFirst().expectedOwner() == f.owner,
                "forward discovery finds the exact owner before the turn");
        f.center(0, -1, 16);
        var returningOwner = new Object();
        for (int frame = 0; frame < 10; frame++)
            f.publisher.discoverLeadingOwners(f.world, key -> key == returning ? returningOwner : null);
        var plan = f.publisher.preload(1, 48, f.now);
        check(plan.getFirst().key() == returning && plan.getFirst().expectedOwner() == returningOwner,
                "a reversal reseeds the new leading strip and drops the old speculative intent");
        f.publisher.center(f.world, 2, 0, -2, -half, half - 1, 0, 16);
        check(f.publisher.preload(1, 48, f.now).getFirst().expectedOwner() == null,
                "atlas replacement erases discovered owner intent without carrying forward stale identity");
    }

    private static void discoverBothLeadingStripsOnADiagonal() {
        var f = new PrefetchFixture(1L << 20);
        int half = GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS / 2;
        long shared = SectionPos.asLong(2 * half, 0, half);
        long onlyZ = SectionPos.asLong(2 * half, 0, half + 1);
        f.publisher.center(f.world, 1, 0, -2, -half, half + 1, 1, 16);
        var visited = new java.util.HashSet<Long>();
        for (int frame = 0; frame < 20; frame++)
            f.publisher.discoverLeadingOwners(f.world, key -> {
                check(visited.add(key), "a key in both leading strips is looked up only once");
                return key == shared || key == onlyZ ? f.owner : null;
            });
        check(f.publisher.preload(3, 48, f.now).stream().filter(p -> p.expectedOwner() == f.owner).count() == 2,
                "the diagonal corner and the continuation of the Z strip both retain their exact owner");
    }

    private static void discoverOuterUnbuiltOwnersWithoutChangingNearBudget() {
        var f = new PrefetchFixture(1L << 20);
        int width = GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS;
        int outer = width + 6;
        long earlierBuilt = horizontalKey(outer), earlierUnbuilt = SectionPos.asLong(outer, 0, -1);
        long outside = horizontalKey(width + 8);
        Object builtOwner = new Object(), unbuiltOwner = new Object();
        f.center(0, 1, 16);
        // Both exact owner events happened earlier, outside the normal capture window.
        check(!f.preloads().contains(earlierBuilt) && !f.preloads().contains(earlierUnbuilt),
                "future stock owners are not guessed or scheduled before discovery");
        var outerScanned = new java.util.HashSet<Long>();
        var nearScanned = new java.util.HashSet<Long>();
        for (int frame = 0; frame < 30; frame++) {
            int oldNear = nearScanned.size(), oldFar = outerScanned.size();
            f.publisher.discoverLeadingOwners(f.world, key -> {
                check(nearScanned.add(key), "an unchanged near band is never scanned twice");
                return key == earlierBuilt ? builtOwner : null;
            }, key -> {
                check(outerScanned.add(key), "an unchanged outer band is never scanned twice");
                return key == earlierUnbuilt ? unbuiltOwner : null;
            });
            int near = nearScanned.size() - oldNear, far = outerScanned.size() - oldFar;
            check(near <= GeometryReflectionTerrainPagePublisher.OWNER_DISCOVERY_LOOKUPS && near + far <= 72,
                    "the wider side cannot starve the original near checks or exceed the total budget");
        }
        var first = f.publisher.preload(32, 48, f.now);
        check(outerScanned.containsAll(java.util.List.of(earlierBuilt, earlierUnbuilt))
                        && !outerScanned.contains(outside) && !nearScanned.contains(earlierBuilt),
                "outer stock uses only the extended directional band");
        check(first.getFirst().key() == earlierUnbuilt && first.getFirst().expectedOwner() == unbuiltOwner
                        && !first.getFirst().allowBuiltOwner() && first.get(1).expectedOwner() == null,
                "an exact unbuilt owner receives the original reserve while the already built owner waits");
        for (int x = 1; x <= 3; x++) {
            f.center(x, 1, 16);
            for (int frame = 0; frame < 6; frame++)
                f.publisher.discoverLeadingOwners(f.world, key -> key == earlierBuilt ? builtOwner : null, key -> null);
        }
        check(f.publisher.preload(32, 48, f.now).stream().anyMatch(candidate -> candidate.key() == earlierBuilt
                        && candidate.expectedOwner() == builtOwner && candidate.allowBuiltOwner()),
                "outer checks do not suppress the original built-owner admission on entering the near strip");
        f.center(2, -1, 16);
        check(f.publisher.preload(32, 48, f.now).stream().noneMatch(candidate -> candidate.expectedOwner() == builtOwner
                        || candidate.expectedOwner() == unbuiltOwner),
                "a reversal clears outer and near owners whose deadlines now depart");
    }

    private static void adaptiveReadyStartsUseOnlySpareWorkerCapacity() {
        check(GeometryReflectionTerrainPagePublisher.permitsAdaptiveReadyStarts(6.5, 200_000_000L),
                "measured fast progress per frame admits supplemental work");
        check(!GeometryReflectionTerrainPagePublisher.permitsAdaptiveReadyStarts(1, 16_000_000L)
                        && !GeometryReflectionTerrainPagePublisher.permitsAdaptiveReadyStarts(7, 400_000_000L)
                        && !GeometryReflectionTerrainPagePublisher.permitsAdaptiveReadyStarts(42, 100_000_000L),
                "short source steps, slow travel and jumps do not request extra builders");
        check(GeometryReflectionTerrainPagePublisher.adaptiveReadyHeadroom(8, 3, 4) == 4
                        && GeometryReflectionTerrainPagePublisher.adaptiveReadyHeadroom(13, 2, 4) == 1
                        && GeometryReflectionTerrainPagePublisher.adaptiveReadyHeadroom(13, 3, 4) == 0
                        && GeometryReflectionTerrainPagePublisher.adaptiveReadyHeadroom(0, 0, 1) == 0,
                "extra drafts respect real scheduled plus running worker backlog and the four-start cap");
        var f = new PrefetchFixture(1L << 20);
        int width = GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS;
        f.center(0, 1, 16);
        for (int z = -2; z <= 2; z++) {
            long key = SectionPos.asLong(width + 1, 0, z);
            f.publisher.sodiumColumnReady(f.world, width + 1, z, value -> value == key ? f.owner : null);
        }
        long unrelated = horizontalKey(width + 7);
        f.publisher.sodiumColumnReady(f.world, width + 7, 0, value -> value == unrelated ? f.owner : null);
        var ordinary = f.publisher.preload(32, 48, f.now);
        var supplemental = f.publisher.extraReadyPreloads(4, 48, f.now);
        check(supplemental.size() == 4 && supplemental.stream().allMatch(p -> p.expectedOwner() == f.owner
                        && SectionPos.x(p.key()) == width + 1)
                        && f.publisher.preload(32, 48, f.now).equals(ordinary),
                "readiness planner leaves the ordinary ordering unchanged and starts only the deadline band");
        var queued = f.publisher.begin(f.world, 1, supplemental.getFirst().key(), f.owner, 1, f.now);
        check(queued != null && f.publisher.extraReadyPreloads(4, 1, f.now).isEmpty()
                        && f.publisher.extraReadyPreloads(4, 48, f.now).stream().noneMatch(p -> p.key() == queued.key()),
                "pending quota and existing exact ticket prevent extra work from duplicating the ordinary start");
    }

    private static void urgentReadyStartsProtectOnlyImminentBroadBounds() {
        check(!GeometryReflectionTerrainPagePublisher.permitsUrgentReadyStart(9, 4, 4)
                        && GeometryReflectionTerrainPagePublisher.permitsUrgentReadyStart(28, 4, 4)
                        && GeometryReflectionTerrainPagePublisher.permitsUrgentReadyStart(31, 4, 4)
                        && !GeometryReflectionTerrainPagePublisher.permitsUrgentReadyStart(32, 4, 4)
                        && !GeometryReflectionTerrainPagePublisher.permitsUrgentReadyStart(22, 2, 2)
                        && !GeometryReflectionTerrainPagePublisher.permitsUrgentReadyStart(6, 1, 1),
                "urgent work requires normal exhaustion, stays below the measured absolute queue cap, and scales down");
        var f = new PrefetchFixture(1L << 20);
        int width = GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS;
        long narrowed = horizontalKey(width), due = SectionPos.asLong(width, 0, 1), next = horizontalKey(width + 1);
        long further = horizontalKey(width + 2), above = SectionPos.asLong(width,
                GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS / 2 + 1, 0);
        f.center(0, 1, 16);
        for (long key : new long[]{narrowed, due, next, further, above})
            f.publisher.sodiumColumnReady(f.world, SectionPos.x(key), SectionPos.z(key), value -> value == key ? f.owner : null);
        var evidence = f.publisher.beginBounds(f.world, 1, narrowed, f.owner, 1);
        check(evidence != null, "near bounds can be accepted from exact drawn output");
        var receipt = new GeometryReflectionTerrainPagePublisher.BoundsReceipt(evidence,
                new GeometryReflectionTerrainPagePublisher.UnknownBounds(width * 16, 0, 0, width * 16 + 1, 1, 1));
        check(f.publisher.urgentReadyPreload(48, f.now, key -> key == narrowed ? receipt : null).getFirst().key() == due,
                "a live owner's retained exact bounds preserve the urgent slot before rebuilding its resident entry");
        f.publisher.restoreAcceptedBounds(f.world, narrowed, f.owner, receipt);
        var ordinary = f.publisher.preload(32, 48, f.now);
        check(f.publisher.urgentReadyPreload(48, f.now, key -> null).equals(java.util.List.of(
                        new GeometryReflectionTerrainPagePublisher.Preload(due, f.owner, false)))
                        && f.publisher.preload(32, 48, f.now).equals(ordinary),
                "one exact owner closest to its index deadline gets priority over existing narrow, vertical, and farther sources");
        var ticket = f.publisher.begin(f.world, 1, due, f.owner, 2, f.now);
        check(ticket != null && f.publisher.urgentReadyPreload(1, f.now, key -> null).isEmpty()
                        && f.publisher.urgentReadyPreload(48, f.now, key -> null).getFirst().key() == next,
                "pending job cap and per-owner ticket fence still apply to urgent work");
        f.publisher.retire(f.world, next, f.owner);
        check(f.publisher.urgentReadyPreload(48, f.now, key -> null).isEmpty(), "retired owners and sources farther than one step are excluded");
        f.center(-1, -1, 16);
        check(f.publisher.urgentReadyPreload(48, f.now, key -> null).isEmpty(), "reversal does not prioritize abandoned leading markers");
    }

    private static void nextIndexReservePreservesCurrentSelectionAndExactOwnerCaps() {
        var f = new PrefetchFixture(1L << 20);
        int width = GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS;
        long current = horizontalKey(width), next = horizontalKey(width + 1), further = horizontalKey(width + 2);
        long across = SectionPos.asLong(width + 1, 0, 1);
        var otherOwner = new Object();
        f.center(0, 1, 16);
        for (long key : new long[]{current, next, further, across})
            f.publisher.sodiumColumnReady(f.world, SectionPos.x(key), SectionPos.z(key), value -> value == key ? f.owner : null);
        var normal = f.publisher.extraReadyPreloads(4, 48, f.now);
        check(normal.getFirst().key() == current
                        && f.publisher.nextIndexReadyPreloads(48, f.now, key -> null, key -> false).getFirst().key() == next
                        && f.publisher.urgentReadyPreload(48, f.now, key -> null).getFirst().key() == current,
                "only a next-strip key can reserve one existing slot, and current deadline remains first in the normal lane");
        var stale = f.publisher.beginBounds(f.world, 1, next, otherOwner, 1);
        var exact = f.publisher.beginBounds(f.world, 1, next, f.owner, 1);
        var accepted = new GeometryReflectionTerrainPagePublisher.UnknownBounds((width + 1) * 16, 0, 0,
                (width + 1) * 16 + 1, 1, 1);
        check(f.publisher.nextIndexReadyPreloads(48, f.now,
                        key -> key == next ? new GeometryReflectionTerrainPagePublisher.BoundsReceipt(stale, accepted) : null, key -> false).getFirst().key() == next
                        && f.publisher.nextIndexReadyPreloads(48, f.now,
                        key -> key == next ? new GeometryReflectionTerrainPagePublisher.BoundsReceipt(exact, accepted) : null, key -> false).getFirst().key() == across,
                "only accepted bounds of the same exact stock owner skip the reserved slot");
        var failed = f.publisher.begin(new Object(), 1, next, f.owner, 2, f.now);
        check(failed == null && f.publisher.extraReadyPreloads(4, 48, f.now).equals(normal),
                "a rejected reservation does not reorder or reduce the entire normal headroom");
        var ticket = f.publisher.begin(f.world, 1, next, f.owner, 2, f.now);
        var remaining = f.publisher.extraReadyPreloads(3, 48, f.now);
        check(ticket != null && remaining.size() == 3 && remaining.getFirst().key() == current
                        && remaining.stream().noneMatch(item -> item.key() == next)
                        && f.publisher.nextIndexReadyPreloads(1, f.now, key -> null, key -> false).isEmpty(),
                "an accepted reserve is counted against the same pending and total start caps with no duplicate work");
        int halfHeight = GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS / 2;
        f.publisher.center(f.world, 2, 0, -halfHeight, -width / 2, width / 2 + 1, 0, 16);
        check(f.publisher.nextIndexReadyPreloads(48, f.now, key -> null, key -> false).isEmpty(),
                "an atlas change retires markers; changed world and owner remain subject to ordinary ticket checks");
    }

    private static void retryOnlyDistinctNextIndexOwnersInRankOrder() {
        var f = new PrefetchFixture(1L << 20);
        int width = GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS;
        long current = horizontalKey(width), first = horizontalKey(width + 1), further = horizontalKey(width + 2);
        long right = SectionPos.asLong(width + 1, 0, 1), left = SectionPos.asLong(width + 1, 0, -1);
        long fourth = SectionPos.asLong(width + 1, 0, 2);
        f.center(0, 1, 16);
        for (long key : new long[]{current, first, further, right, left, fourth})
            f.publisher.sodiumColumnReady(f.world, SectionPos.x(key), SectionPos.z(key), value -> value == key ? f.owner : null);
        var ranked = f.publisher.nextIndexReadyPreloads(48, f.now, key -> null, key -> false);
        check(ranked.size() == 3 && ranked.getFirst().key() == first
                        && ranked.stream().map(GeometryReflectionTerrainPagePublisher.Preload::key).collect(java.util.stream.Collectors.toSet())
                                .equals(java.util.Set.of(first, right, left)),
                "keep the original winner and only two distinct alternatives from the exact next index strip");
        var tried = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        tried.add(first);
        tried.add(ranked.get(1).key());
        var remaining = f.publisher.extraReadyPreloads(4, 48, f.now, tried::contains);
        check(remaining.size() == 4 && remaining.getFirst().key() == current
                        && remaining.stream().noneMatch(candidate -> tried.contains(candidate.key())),
                "the ordinary extras get the full unconsumed budget without another attempt on a rejected key");
        var continued = f.publisher.nextIndexReadyPreloads(48, f.now, key -> null, tried::contains);
        check(continued.size() == 2 && continued.getFirst().key() == ranked.getLast().key()
                        && continued.getLast().key() == fourth,
                "a source already attempted this frame never appears in the next-strip shortlist");
        check(f.publisher.urgentReadyPreload(48, f.now, key -> null).getFirst().key() == current,
                "the independent low-headroom lane still chooses the original earliest broad source");
    }

    private static void spareFringeKeepsStockCapsAndSelectsSeparateDeadlines() {
        check(GeometryReflectionTerrainPagePublisher.rawAdaptiveReadyHeadroom(4, 4, 4) == 8
                        && GeometryReflectionTerrainPagePublisher.adaptiveReadyHeadroom(4, 4, 4) == 4
                        && GeometryReflectionTerrainPagePublisher.spareAdaptiveReadyHeadroom(4, 4, 4) == 4
                        && GeometryReflectionTerrainPagePublisher.spareAdaptiveReadyHeadroom(9, 2, 4) == 1
                        && GeometryReflectionTerrainPagePublisher.spareAdaptiveReadyHeadroom(10, 2, 4) == 0
                        && GeometryReflectionTerrainPagePublisher.spareAdaptiveReadyHeadroom(0, 0, 1) == 0,
                "only unused worker headroom beyond original adaptive work can start novel builds");
        var f = new PrefetchFixture(1L << 20);
        int width = GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS;
        long current=horizontalKey(width), next=horizontalKey(width+1), early=horizontalKey(width+2);
        long alternate=SectionPos.asLong(width+2,0,1);
        f.center(0, 1, 16);
        for (long key : new long[]{current,next,early,alternate})
            f.publisher.sodiumColumnReady(f.world, SectionPos.x(key), SectionPos.z(key), value -> value == key ? f.owner : null);
        var earlyLane=f.publisher.spareIndexReadyPreloads(2, 1, 48, f.now, key -> null, key -> false);
        check(earlyLane.budget()==1 && earlyLane.candidates().getFirst().key()==early
                        && earlyLane.candidates().stream().allMatch(c -> SectionPos.x(c.key())==width+2),
                "deadline two has at most one actual reservation, with same-strip retries only");
        var first=f.publisher.begin(f.world, 1, early, f.owner, 1, f.now);
        var beforeFence=f.publisher.spareIndexReadyPreloads(1, 3, 2, f.now, key -> null, key -> false);
        check(first!=null && beforeFence.budget()==1 && beforeFence.candidates().getFirst().key()==next
                        && f.publisher.spareIndexReadyPreloads(1, 3, 1, f.now, key -> null, key -> false).candidates().isEmpty(),
                "previous accepted attempts count towards the unchanged pending quota across both lanes");
        check(f.publisher.spareIndexReadyPreloads(2,1,48,f.now,key -> null,key -> key==alternate).candidates().isEmpty(),
                "attempted keys and issued tickets cannot reenter the early lane");
    }

    private static void projectTwoSectionTravelAcrossSignedBoundaries() {
        double step = 575.530151456 - 558.758511956;
        check(GeometryReflectionTerrainPagePublisher.projectedSectionAdvance(575.530151456, step) == 2
                        && GeometryReflectionTerrainPagePublisher.projectedSectionAdvance(-575.530151456, -step) == -2,
                "a measured skip crosses two exact section boundaries in either signed direction");
        check(GeometryReflectionTerrainPagePublisher.projectedSectionAdvance(560, step) == 1
                        && GeometryReflectionTerrainPagePublisher.projectedSectionAdvance(-560.01, -step) == -1
                        && GeometryReflectionTerrainPagePublisher.projectedSectionAdvance(-.01, .02) == 1
                        && GeometryReflectionTerrainPagePublisher.projectedSectionAdvance(0, -.01) == -1,
                "flooring uses the current position within a section and also works across the origin");
        check(GeometryReflectionTerrainPagePublisher.projectedSectionAdvance(575, 32) == 0
                        && GeometryReflectionTerrainPagePublisher.projectedSectionAdvance(-575, -32) == 0
                        && GeometryReflectionTerrainPagePublisher.projectedSectionAdvance(575, Double.NaN) == 0
                        && !GeometryReflectionTerrainPagePublisher.permitsAdaptiveReadyStarts(Math.hypot(23,23), 1_000_000L),
                "axis cuts, invalid coordinates and diagonal cuts cannot widen the horizon");
        var skip = new GeometryReflectionTerrainPagePublisher.IndexAdvance(0, 2);
        check(GeometryReflectionTerrainPagePublisher.earlySpareFringeLimit(4, skip)==3
                        && GeometryReflectionTerrainPagePublisher.earlySpareFringeLimit(3,skip)==2
                        && GeometryReflectionTerrainPagePublisher.earlySpareFringeLimit(2,skip)==1
                        && GeometryReflectionTerrainPagePublisher.earlySpareFringeLimit(1,skip)==0
                        && GeometryReflectionTerrainPagePublisher.earlySpareFringeLimit(4,
                                new GeometryReflectionTerrainPagePublisher.IndexAdvance(-1,1))==1,
                "two-section forecast leaves a normal imminent spare slot, and normal advances retain the prior lane");
    }

    private static void projectedHorizonOnlySelectsEnteringAxes() {
        var f = new PrefetchFixture(1L << 20);
        int width = GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS, mid = width / 2;
        int halfHeight = GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS / 2;
        f.publisher.center(f.world, 1, 0, -halfHeight, 0, mid + 1, mid + 1, 16);
        long aheadX = SectionPos.asLong(width + 2, 0, mid), aheadZ = SectionPos.asLong(mid, 0, width + 2);
        for (long key : new long[]{aheadX, aheadZ})
            f.publisher.sodiumColumnReady(f.world, SectionPos.x(key), SectionPos.z(key), value -> value == key ? f.owner : null);
        var actual = f.publisher.frame();
        var xTwo = f.publisher.projectIndexAdvance(2,1);
        var zTwo = f.publisher.projectIndexAdvance(1,2);
        var diagonal = f.publisher.projectIndexAdvance(2,2);
        check(f.publisher.spareIndexReadyPreloads(2,3,48,f.now,key -> null,key -> false,xTwo).candidates().stream()
                            .map(GeometryReflectionTerrainPagePublisher.Preload::key).toList().equals(java.util.List.of(aheadX))
                        && f.publisher.spareIndexReadyPreloads(2,3,48,f.now,key -> null,key -> false,zTwo).candidates().stream()
                            .map(GeometryReflectionTerrainPagePublisher.Preload::key).toList().equals(java.util.List.of(aheadZ))
                        && f.publisher.spareIndexReadyPreloads(2,3,48,f.now,key -> null,key -> false,diagonal).candidates().size()==2
                        && f.publisher.frame()==actual,
                "the projected index affects which axis receives deadline-two work without moving the latched index");
        f.publisher.center(f.world, 2, 0, -halfHeight, 0, mid - 1, mid - 1, 16);
        long backX = SectionPos.asLong(-3, 0, mid), backZ = SectionPos.asLong(mid, 0, -3);
        for (long key : new long[]{backX, backZ})
            f.publisher.sodiumColumnReady(f.world, SectionPos.x(key), SectionPos.z(key), value -> value == key ? f.owner : null);
        check(f.publisher.spareIndexReadyPreloads(2,3,48,f.now,key -> null,key -> false,
                        f.publisher.projectIndexAdvance(-2,-1)).candidates().getFirst().key()==backX
                        && f.publisher.spareIndexReadyPreloads(2,3,48,f.now,key -> null,key -> false,
                        f.publisher.projectIndexAdvance(-1,-2)).candidates().getFirst().key()==backZ
                        && !f.publisher.projectIndexAdvance(2,2).skipsStrip(),
                "reversed axes admit the new entering edge and ignore a forecast inconsistent with current direction");
    }

    private static java.util.List<Long> preloadKeys(GeometryReflectionTerrainPagePublisher publisher,
            int limit, int maxPending, long now) {
        return publisher.preload(limit, maxPending, now).stream()
                .map(GeometryReflectionTerrainPagePublisher.Preload::key).toList();
    }

    private static long horizontalKey(int x) { return SectionPos.asLong(x, 0, 0); }

    private static final class PrefetchFixture {
        final Object world = new Object(), owner = new Object();
        final ArrayDeque<Runnable> work = new ArrayDeque<>();
        final GeometryReflectionTerrainPagePublisher publisher;
        long now = 1;
        int submitTime;

        PrefetchFixture(long pageBudget) {
            publisher = new GeometryReflectionTerrainPagePublisher(work::add, () -> now, pageBudget);
        }

        void center(int x) { center(x, 0); }

        void center(int x, int hint) { center(x, hint, 0); }

        void center(int x, int hint, int viewDistance) {
            int halfWidth = GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS / 2;
            int halfHeight = GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS / 2;
            publisher.center(world, 1, x, -halfHeight, -halfWidth, x + halfWidth + hint, 0, viewDistance);
        }

        java.util.List<Long> preloads() { return preloadKeys(publisher, 10_000, 10_000, now); }

        boolean prepare(long key) {
            return prepare(key, triangle(3));
        }

        boolean prepare(long key, float[][] triangles) {
            var ticket = publisher.begin(world, 1, key, owner, ++submitTime, now);
            if (ticket == null) return false;
            var capture = GeometryReflectionScene.terrainPageCapture(ticket, triangles, true, null);
            publisher.accept(capture, owner);
            while (!work.isEmpty()) work.removeFirst().run();
            return true;
        }
    }

    private static GeometryReflectionTerrainPagePublisher.Capture capture(GeometryReflectionTerrainPagePublisher.Ticket ticket,
            float x, String content, String intersections) {
        var prepared = ticket.needsPreparedPage(intersections)
                ? GeometryReflectionTerrainPage.build(SectionPos.x(KEY), SectionPos.y(KEY), SectionPos.z(KEY), triangle(x)) : null;
        return capture(ticket, x, content, intersections, prepared);
    }

    private static GeometryReflectionTerrainPagePublisher.Capture rawCapture(GeometryReflectionTerrainPagePublisher.Ticket ticket,
            float x, String content, String intersections) {
        return capture(ticket, x, content, intersections, null);
    }

    private static GeometryReflectionTerrainPagePublisher.Capture capture(GeometryReflectionTerrainPagePublisher.Ticket ticket,
            float x, String content, String intersections, GeometryReflectionTerrainPage prepared) {
        var bounds = new GeometryReflectionTerrainPagePublisher.UnknownBounds(16 + x - .01, 0, 0, 16 + x + .01, 1, 1);
        return new GeometryReflectionTerrainPagePublisher.Capture(ticket, triangle(x), true, content, intersections, bounds,
                prepared, null);
    }

    private static float[][] triangle(float x) {
        float[] tri = new float[GeometryReflectionMesh.TRIANGLE_FLOATS];
        tri[0] = tri[4] = tri[8] = x;
        tri[5] = tri[10] = 1;
        return new float[][]{tri};
    }

    private static GeometryReflectionTerrainPagePublisher.Cell cell(GeometryReflectionTerrainPagePublisher.Frame frame) {
        return cell(frame, KEY);
    }

    private static GeometryReflectionTerrainPagePublisher.Cell cell(GeometryReflectionTerrainPagePublisher.Frame frame, long key) {
        for (var cell : frame.cells()) if (cell.key() == key) return cell;
        return null;
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class Fixture {
        final Object world = new Object(), owner = new Object();
        final ArrayDeque<Runnable> work = new ArrayDeque<>();
        final GeometryReflectionTerrainPagePublisher publisher = new GeometryReflectionTerrainPagePublisher(work::add);
        int submitTime;
        Fixture() { center(0); }
        void center(int x) { publisher.center(world, 1, x, -2, -2, x + 2, 0); }
        GeometryReflectionTerrainPagePublisher.Ticket begin(Object owner) { return publisher.begin(world, 1, KEY, owner, ++submitTime, 1); }
        void complete() { work.removeFirst().run(); }
    }
}
