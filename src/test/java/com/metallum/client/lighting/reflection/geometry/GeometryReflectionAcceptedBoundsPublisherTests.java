package com.metallum.client.lighting.reflection.geometry;

import java.util.List;
import net.minecraft.core.SectionPos;

public final class GeometryReflectionAcceptedBoundsPublisherTests {
    public static void main(String[] args) {
        var publisher = new GeometryReflectionTerrainPagePublisher(Runnable::run);
        Object world = new Object(), owner = new Object(), other = new Object();
        long generation = 6;
        long key = SectionPos.asLong(2, 1, 2);
        publisher.center(world, generation, 0, 0, 0, 4, 4, 16);
        var bounds = new GeometryReflectionTerrainPagePublisher.UnknownBounds(31.9, 16, 32, 37, 21, 38);
        var ticket = publisher.beginBounds(world, generation, key, owner, 10);
        check(ticket != null, "exact live owner was not admitted");
        var receipt = new GeometryReflectionTerrainPagePublisher.BoundsReceipt(ticket, bounds);
        check(!publisher.visibleBoundsCurrent(ticket, world, key, other, 10), "other owner acquired authority");
        check(!publisher.visibleBoundsCurrent(ticket, world, key, owner, 11), "other submit acquired authority");

        publisher.chest(world, key, new float[0][]);
        publisher.uncaptured(world, key, owner, false, 10, receipt);
        var cell = published(publisher, key);
        check(cell.chestKnown() && !cell.terrainKnown() && cell.unknownBounds().equals(List.of(bounds)),
                "the exact envelope was not visible while the rest of the source was unresolved");

        publisher.invalidateTerrain(world, key);
        check(!publisher.air(world, generation, key), "raw world air superseded a still-drawn nonempty mesh");
        check(published(publisher, key).unknownBounds().equals(List.of(bounds)),
                "the bounds of the still-drawn ordinary output were lost before stock replacement");
        publisher.uncaptured(world, key, owner, false, 9, null);
        check(published(publisher, key).unknownBounds().equals(List.of(bounds)),
                "older stock output superseded the exact envelope");
        publisher.uncaptured(world, key, owner, false, 11, null);
        check(published(publisher, key).unknownBounds().isEmpty(),
                "new untrusted stock output inherited earlier position evidence");
        check(!publisher.air(world, generation, key), "raw world air certified an untracked nonempty stock output");

        var newTicket = publisher.beginBounds(world, generation, key, owner, 12);
        publisher.uncaptured(world, key, owner, false, 12,
                new GeometryReflectionTerrainPagePublisher.BoundsReceipt(newTicket, bounds));
        publisher.retire(world, key, owner);
        check(published(publisher, key).unknownBounds().isEmpty(), "retired owner retained an envelope");
        publisher.center(world, generation + 1, 0, 0, 0, 4, 4, 16);
        publisher.chest(world, key, new float[0][]);
        publisher.uncaptured(world, key, owner, false, 12,
                new GeometryReflectionTerrainPagePublisher.BoundsReceipt(newTicket, bounds));
        check(published(publisher, key).unknownBounds().isEmpty(), "old atlas geometry survived reload");

        var emptyTicket = publisher.beginBounds(world, generation + 1, key, owner, 13);
        publisher.uncaptured(world, key, owner, false, 13,
                new GeometryReflectionTerrainPagePublisher.BoundsReceipt(emptyTicket, null));
        cell = published(publisher, key);
        check(cell.terrainKnown() && cell.terrain() == null, "exact accepted empty compact stream remained unknown");
        restoresEvictedPageBounds();
        System.out.println("Accepted mesh bounds publisher tests passed");
    }

    private static void restoresEvictedPageBounds() {
        float[] triangle = new float[36];
        triangle[0] = triangle[1] = triangle[5] = triangle[8] = 2f;
        triangle[4] = triangle[9] = 3f;
        float[][] mesh = {triangle};
        long bytes = GeometryReflectionTerrainPage.buildFastCanonical(0, 0, 0, mesh).byteLength();
        var pages = new GeometryReflectionTerrainPagePublisher(Runnable::run, System::nanoTime, bytes);
        Object world = new Object(), owner = new Object(), other = new Object();
        long key = SectionPos.asLong(2, 1, 2), distant = SectionPos.asLong(142, 1, 2);
        pages.center(world, 1, 0, 0, 0, 4, 4, 16);
        var first = pages.begin(world, 1, key, owner, 1, System.nanoTime());
        var accepted = pages.accept(GeometryReflectionScene.terrainPageCapture(first, mesh, true, null), owner);
        check(accepted != null && accepted.bounds() != null && published(pages, key).terrainKnown(),
                "stock acceptance did not publish a full page and its bounds");
        pages.restoreIndexedBounds(world, find -> null);

        pages.center(world, 1, 140, 0, 0, 144, 4, 16);
        var replacement = pages.begin(world, 1, distant, other, 2, System.nanoTime());
        pages.accept(GeometryReflectionScene.terrainPageCapture(replacement, mesh, true, null), other);
        check(published(pages, distant).terrainKnown(), "new index did not evict a cold page under pressure");
        pages.restoreIndexedBounds(world, find -> null);

        pages.center(world, 1, 0, 0, 0, 4, 4, 16);
        pages.chest(world, key, new float[0][]);
        check(!published(pages, key).terrainKnown(), "reflection page was not actually evicted");
        pages.restoreAcceptedBounds(world, key, other, accepted);
        check(published(pages, key).unknownBounds().isEmpty(), "another Sodium owner inherited evicted bounds");
        pages.restoreIndexedBounds(world, find -> find == key ? accepted : null);
        check(published(pages, key).unknownBounds().equals(List.of(accepted.bounds())),
                "same still-live Sodium owner could not restore exact bounds after eviction");
        pages.restoreIndexedBounds(world, find -> {
            throw new AssertionError("stable field re-scanned its owner inventory");
        });
    }

    private static GeometryReflectionTerrainPagePublisher.Cell published(GeometryReflectionTerrainPagePublisher pages,
            long key) {
        return pages.frame().cells().stream().filter(cell -> cell.key() == key).findFirst().orElseThrow();
    }

    private static void check(boolean condition, String failure) {
        if (!condition) throw new AssertionError(failure);
    }
}
