package com.metallum.client.gi.source;

import com.metallum.client.lighting.AdvancedLight;
import com.metallum.client.lighting.AdvancedLightRegistry;
import com.metallum.client.lighting.LightSectionCandidate;
import com.metallum.client.lighting.LightSectionTask;
import com.metallum.client.lighting.LightSourceKind;
import com.metallum.client.lighting.LightTemplate;
import com.metallum.client.lighting.LightWorldToken;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/** Differential oracle against the exhaustive static query on a separate dirty registry. */
final class GiStaticQueryBatchTests {
    private static final String DIMENSION = "minecraft:nether";
    private static int assertions;

    private GiStaticQueryBatchTests() {}

    static void run() {
        boundedScratchCharge();
        tangentAndExtremeCoordinates();
        sectionBoundsFollowCompaction();
        dirtyFirstRandomTopKAndDynamicMerge();
        lifecycleAndInvalidInputs();
        System.out.println("G3 bounded static query batch oracle passed " + assertions + " assertions");
    }

    private static void boundedScratchCharge() {
        require(GiDirectSourceLayout.STATIC_QUERY_BATCH_BRICKS == 16
                        && GiDirectSourceLayout.STATIC_QUERY_BATCH_SOURCE_COUNT == 256,
                "source batch expanded beyond one fixed XY plane");
        long conservativeBytes = 2L * 32 + 256L * 8 + 16L * Integer.BYTES + 32;
        require(conservativeBytes <= GiDirectSourceLayout.STATIC_QUERY_BATCH_ACCOUNTED_BYTES
                        && GiDirectSourceLayout.STATIC_QUERY_BATCH_ACCOUNTED_BYTES == 2304L,
                "two-flat-array charge missed wide references, headers or owner growth");
    }

    private static void tangentAndExtremeCoordinates() {
        int[] origins = {-32, -32, -32, -128, -128, -128, -256, -256, -256};
        List<AdvancedLight> lights = List.of(
                light(1, -23, -28, -28, 1, 8), // x=-24 tangency includes preceding brick.
                light(2, -28, -23, -28, 1, 8),
                light(3, -28, -28, -23, 1, 8),
                light(4, -24, -24, -24, Float.MIN_VALUE, 8),
                light(5, Math.nextUp(-23.0), -28, -28, 1, 8),
                light(6, Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE, Float.MAX_VALUE, 8),
                light(7, -Double.MAX_VALUE, 0, 0, Float.MAX_VALUE, 8),
                light(8, 1.0e20, 1.0e20, 1.0e20, Float.MAX_VALUE, 8));
        Twin twin = new Twin(); twin.publish(7, lights);
        compareAllPlanes(twin, origins, null);
        AdvancedLight[] rows = new AdvancedLight[256]; int[] counts = new int[16];
        twin.actual.copyStaticSourcesForGiPlane(twin.actualWorld, origins, 0, 0, rows, counts);
        require(Arrays.asList(Arrays.copyOf(rows, counts[0])).contains(lights.getFirst()),
                "closed sphere/AABB tangency dropped the preceding brick");

        int maximumSafe = Integer.MAX_VALUE - 3 * 64;
        int[] extreme = {Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE,
                maximumSafe, maximumSafe, maximumSafe, maximumSafe, maximumSafe, maximumSafe};
        Twin ends = new Twin();
        ends.publish(8, List.of(light(11, maximumSafe + 96.0, maximumSafe + 96.0,
                maximumSafe + 96.0, 128, 1), light(12, Integer.MIN_VALUE + 1.0,
                Integer.MIN_VALUE + 1.0, Integer.MIN_VALUE + 1.0, 2, 1)));
        compareAllPlanes(ends, extreme, null);
    }

    private static void sectionBoundsFollowCompaction() {
        Twin twin = new Twin();
        int[] origins = new int[9];
        twin.publish(9, List.of(
                light(20, -20, 4, 4, 1, 7), light(21, -19, 4, 4, 1, 7),
                light(22, -18, 4, 4, 1, 7), light(23, -17, 4, 4, 1, 7)));
        compareAllPlanes(twin, origins, null);
        // An override in the same section crosses the query edge. The new
        // effective list must refresh the cached bounds and include tangency.
        twin.change(9, 0, 20, new LightTemplate(LightSourceKind.BLOCK, -1, 4, 4,
                1, 1, 0.5f, 0.25f, 2, 7));
        compareAllPlanes(twin, origins, null);
        twin.change(9, 0, 20, null);
        compareAllPlanes(twin, origins, null);
    }

    private static void dirtyFirstRandomTopKAndDynamicMerge() {
        Random random = new Random(0x163192L);
        for (int trial = 0; trial < 32; trial++) {
            Twin twin = new Twin();
            int ox = random.nextInt(1024) - 512;
            int oy = random.nextInt(256) - 128;
            int oz = random.nextInt(1024) - 512;
            int[] origins = {ox, oy, oz, ox - 48, oy - 48, oz - 48,
                    ox - 112, oy - 112, oz - 112};
            List<AdvancedLight> lights = new ArrayList<>();
            for (int i = 0; i < 96; i++) {
                double x = ox + random.nextInt(320) - 96 + random.nextDouble();
                double y = oy + random.nextInt(320) - 96 + random.nextDouble();
                double z = oz + random.nextInt(320) - 96 + random.nextDouble();
                lights.add(light(1000L + i, x, y, z, 1 + random.nextInt(256), i % 3));
            }
            // More than sixteen exact ties in priority exercise unsigned stable-ID top-K.
            for (int i = 0; i < 32; i++) {
                lights.add(light(Long.MIN_VALUE + i, ox + 4, oy + 4, oz + 4, 512, 20));
            }
            twin.publish(91, lights);
            List<AdvancedLight> dynamic = new ArrayList<>(List.of(
                    new AdvancedLight(500, 1, LightSourceKind.ENTITY, ox + 8, oy + 8, oz + 8,
                            96, 0.25f, 1, 0.5f, 2, 99),
                    new AdvancedLight(501, 1, LightSourceKind.ENTITY, ox + 9, oy + 9, oz + 9,
                            96, 1, 0.5f, 0.25f, 1, 4)));
            dynamic.sort(GiDynamicSourceSnapshot.SOURCE_ORDER);
            GiDynamicSourceSnapshot snapshot = new GiDynamicSourceSnapshot(
                    1, new GiDynamicSourceEpoch(twin.actualWorld, 1), 0, 16, 2,
                    dynamic, GiDynamicSourceSnapshot.computeSourceHash(twin.actualWorld, dynamic));
            twin.actual.publishDynamicFrame(twin.actualWorld, dynamic, dynamic.size());
            twin.oracle.publishDynamicFrame(twin.oracleWorld, dynamic, dynamic.size());
            compareAllPlanes(twin, origins, snapshot);
        }
    }

    private static void lifecycleAndInvalidInputs() {
        Twin twin = new Twin(); int[] origins = new int[9];
        twin.publish(7, List.of(light(1, 4, 4, 4, 4, 1), light(2, 12, 12, 4, 4, 2)));
        compareAllPlanes(twin, origins, null);
        twin.change(7, 0, 1, new LightTemplate(LightSourceKind.BLOCK, 28, 28, 28,
                40, 1, 0.25f, 0.125f, 2, 9));
        compareAllPlanes(twin, origins, null);
        twin.change(7, 0, 1, null);
        compareAllPlanes(twin, origins, null);
        twin.publish(7, List.of(light(3, 20, 20, 20, 2, 1)));
        compareAllPlanes(twin, origins, null);
        long oldOwner = twin.actual.currentOwnerToken(twin.actualWorld, 7);
        require(!twin.actual.removeSectionIfOwner(twin.identity, 7, oldOwner - 1),
                "stale section owner deleted current query sources");
        require(twin.actual.removeSectionIfOwner(twin.identity, 7, oldOwner), "actual owner unload");
        require(twin.oracle.removeSectionIfOwner(twin.identity, 7,
                twin.oracle.currentOwnerToken(twin.oracleWorld, 7)), "oracle owner unload");
        compareAllPlanes(twin, origins, null);
        twin.change(7, 0, 1, null); // An empty override tombstone is a valid empty plane.
        compareAllPlanes(twin, origins, null);
        LightWorldToken stale = twin.actualWorld;
        twin.actualWorld = twin.actual.reloadWorld(twin.identity, DIMENSION);
        twin.oracleWorld = twin.oracle.reloadWorld(twin.identity, DIMENSION);
        compareAllPlanes(twin, origins, null);
        AdvancedLight[] rows = new AdvancedLight[256]; int[] counts = new int[16];
        reject(() -> twin.actual.copyStaticSourcesForGiPlane(stale, origins, 0, 0, rows, counts));
        reject(() -> twin.actual.copyStaticSourcesForGiPlane(twin.actualWorld, new int[8], 0, 0, rows, counts));
        reject(() -> twin.actual.copyStaticSourcesForGiPlane(twin.actualWorld, null, 0, 0, rows, counts));
        reject(() -> twin.actual.copyStaticSourcesForGiPlane(twin.actualWorld, origins, 0, 0, null, counts));
        reject(() -> twin.actual.copyStaticSourcesForGiPlane(twin.actualWorld, origins, 0, 0, rows, null));
        reject(() -> twin.actual.copyStaticSourcesForGiPlane(twin.actualWorld, origins, -1, 0, rows, counts));
        reject(() -> twin.actual.copyStaticSourcesForGiPlane(twin.actualWorld, origins, 0, 4, rows, counts));
        reject(() -> twin.actual.copyStaticSourcesForGiPlane(twin.actualWorld, origins, 0, 0,
                new AdvancedLight[255], counts));
        reject(() -> twin.actual.copyStaticSourcesForGiPlane(twin.actualWorld, origins, 0, 0,
                rows, new int[15]));
        reject(() -> twin.actual.copyStaticSourcesForGiPlane(twin.actualWorld,
                new int[] {Integer.MAX_VALUE, 0, 0, 0, 0, 0, 0, 0, 0}, 0, 0, rows, counts));
        twin.actual.closeWorld(twin.identity);
        reject(() -> twin.actual.copyStaticSourcesForGiPlane(twin.actualWorld, origins, 0, 0, rows, counts));
    }

    private static void compareAllPlanes(Twin twin, int[] origins, GiDynamicSourceSnapshot dynamic) {
        AdvancedLight sentinel = light(999999, 0, 0, 0, 1, 1);
        AdvancedLight[] rows = new AdvancedLight[260]; int[] counts = new int[20];
        AdvancedLight[] actual = new AdvancedLight[16]; AdvancedLight[] expected = new AdvancedLight[16];
        for (int cascade = 0; cascade < 3; cascade++) {
            for (int z = 0; z < 4; z++) {
                Arrays.fill(rows, sentinel); Arrays.fill(counts, 999);
                GiStaticSourceState identity = twin.actual.staticSourceStateForGi(DIMENSION);
                // The implementation under test receives its first query while still dirty.
                twin.actual.copyStaticSourcesForGiPlane(twin.actualWorld, origins, cascade, z, rows, counts);
                require(identity.equals(twin.actual.staticSourceStateForGi(DIMENSION)),
                        "batch query rotated source identity");
                int span = 8 * GiDirectSourceLayout.cellSizeBlocks(cascade);
                for (int row = 0; row < 16; row++) {
                    int minX = GiDirectSourceLayout.brickMinWorldBlock(cascade, origins[cascade * 3], row & 3);
                    int minY = GiDirectSourceLayout.brickMinWorldBlock(cascade, origins[cascade * 3 + 1], row >> 2);
                    int minZ = GiDirectSourceLayout.brickMinWorldBlock(cascade, origins[cascade * 3 + 2], z);
                    Arrays.fill(expected, null); Arrays.fill(actual, null);
                    int selected = twin.oracle.copyStaticSourcesForGi(twin.oracleWorld,
                            minX, minY, minZ, (double) minX + span, (double) minY + span,
                            (double) minZ + span, expected, 0, 16);
                    GiStaticSourceSnapshot.WorldAabb box = new GiStaticSourceSnapshot.WorldAabb(
                            minX, minY, minZ, (double) minX + span, (double) minY + span,
                            (double) minZ + span);
                    List<AdvancedLight> exhaustive = twin.oracle.queryStaticSourcesForGi(
                            twin.oracleWorld, box, 16).sources();
                    require(exhaustive.equals(Arrays.asList(expected).subList(0, selected)),
                            "section bounds changed the exhaustive static source selection");
                    require(counts[row] == selected, "single-brick/batch selected-count disagreement");
                    System.arraycopy(rows, row * 16, actual, 0, selected);
                    require(Arrays.equals(actual, expected), "old API/batch canonical source disagreement");
                    for (int index = selected; index < 16; index++) {
                        require(rows[row * 16 + index] == null, "unselected row tail retained old sources");
                    }
                    int mergedActual = GiDirectSourceGpuResources.mergeDynamicSourcesForBrick(dynamic,
                            minX, minY, minZ, (double) minX + span, (double) minY + span,
                            (double) minZ + span, actual, selected);
                    int mergedExpected = GiDirectSourceGpuResources.mergeDynamicSourcesForBrick(dynamic,
                            minX, minY, minZ, (double) minX + span, (double) minY + span,
                            (double) minZ + span, expected, selected);
                    require(mergedActual == mergedExpected, "dynamic merge changed batch source count");
                    for (int index = 0; index < mergedActual; index++) {
                        require(Arrays.equals(nativePayload(actual[index], origins, cascade),
                                        nativePayload(expected[index], origins, cascade)),
                                "batch changed an eight-float G3 source payload");
                    }
                }
                for (int index = 256; index < rows.length; index++) require(rows[index] == sentinel, "outside source tail touched");
                for (int index = 16; index < counts.length; index++) require(counts[index] == 999, "outside count tail touched");
            }
        }
    }

    private static int[] nativePayload(AdvancedLight source, int[] origins, int cascade) {
        return new int[] {Float.floatToRawIntBits((float) (source.x() - origins[cascade * 3])),
                Float.floatToRawIntBits((float) (source.y() - origins[cascade * 3 + 1])),
                Float.floatToRawIntBits((float) (source.z() - origins[cascade * 3 + 2])),
                Float.floatToRawIntBits(source.radius()), Float.floatToRawIntBits(source.red()),
                Float.floatToRawIntBits(source.green()), Float.floatToRawIntBits(source.blue()),
                Float.floatToRawIntBits(source.intensity())};
    }

    private static AdvancedLight light(long id, double x, double y, double z, float radius, int priority) {
        return new AdvancedLight(id, 1, LightSourceKind.BLOCK, x, y, z, radius, 1, 0.5f, 0.25f, 2, priority);
    }

    private static final class Twin {
        final Object identity = new Object();
        final AdvancedLightRegistry actual = new AdvancedLightRegistry();
        final AdvancedLightRegistry oracle = new AdvancedLightRegistry();
        LightWorldToken actualWorld = actual.openWorld(identity, DIMENSION);
        LightWorldToken oracleWorld = oracle.openWorld(identity, DIMENSION);
        void publish(long sectionKey, List<AdvancedLight> lights) {
            List<LightSectionCandidate.Entry> entries = new ArrayList<>();
            for (int i = 0; i < lights.size(); i++) entries.add(new LightSectionCandidate.Entry(i, lights.get(i)));
            LightSectionTask a = actual.beginSectionTask(identity, DIMENSION, sectionKey);
            LightSectionTask b = oracle.beginSectionTask(identity, DIMENSION, sectionKey);
            require(actual.publishAccepted(new LightSectionCandidate(a, entries, 4096, entries.size())), "actual publish");
            require(oracle.publishAccepted(new LightSectionCandidate(b, entries, 4096, entries.size())), "oracle publish");
        }
        void change(long section, int local, long stableId, LightTemplate replacement) {
            actual.recordBlockChange(identity, DIMENSION, section, local, stableId, replacement);
            oracle.recordBlockChange(identity, DIMENSION, section, local, stableId, replacement);
        }
    }

    private static void require(boolean condition, String message) {
        assertions++;
        if (!condition) throw new AssertionError(message);
    }

    private static void reject(Runnable operation) {
        try { operation.run(); } catch (IllegalArgumentException | IllegalStateException
                | ArithmeticException | IndexOutOfBoundsException expected) {
            assertions++; return;
        }
        throw new AssertionError("Invalid/stale plane query was admitted");
    }
}
