package com.metallum.client.gi.semantic;

import java.util.Arrays;
import java.util.List;

/**
 * Deterministic CPU-only oracle for G2 coverage after two unobserved camera updates.
 * This does not execute a coordinator, G6 atlas, receiver shader, GPU, or rendered pixel.
 */
public final class GiG6UnknownScrollOverlapCpuOracle {
    private static final int WORLD_X = 0;
    private static final int WORLD_Y = 0;
    private static final int WORLD_Z = 0;
    private static final int FORMER_RECEIVER_CASCADE = 0;
    private static final String STONE_KEY = "test:opaque_stone";

    private GiG6UnknownScrollOverlapCpuOracle() { }

    public static void run() {
        GiSemanticWorldToken world = new GiSemanticWorldToken(1L, 1L, 1L, "minecraft:overworld");
        GiSemanticPalette palette = GiSemanticPalette.build(1L, 1L, 1L, List.of(
                new GiSemanticPalette.Seed(STONE_KEY, GiSemanticMaterial.STONE, GiSemanticMedium.OPAQUE,
                        0.4F, 0.5F, 0.6F, 0.0F, 0.0F, 0.0F, 0.0F,
                        GiSemanticProvenance.MATERIAL_DERIVED | GiSemanticProvenance.RESOURCE_DERIVED)
        ));
        GiSemanticFieldAssembler g2 = new GiSemanticFieldAssembler(world, palette, 0, 0, 0);
        long section = GiSemanticCoordinates.sectionKey(0, 0, 0);
        GiSemanticSectionSnapshot knownEmpty = buildAcceptedEmpty(palette);
        GiSemanticSectionSnapshot firstContent = buildFirstContent(palette);

        long[] geometryBeforeWarm = geometryMutationGenerations(g2);
        apply(g2, world, palette, section, knownEmpty, 1L);
        GiSemanticFieldSnapshot warmed = g2.snapshot();
        int warmedCell = requireWorldCell(warmed, FORMER_RECEIVER_CASCADE);
        require(warmed.validity(warmedCell) == GiSemanticValidity.KNOWN_EMPTY,
                "warm section did not make target world cell known-empty");
        require(insideReceiverFootprint(warmed, FORMER_RECEIVER_CASCADE),
                "target world cell was outside the former C0 receiver-grid footprint");
        require(Arrays.equals(geometryBeforeWarm, geometryMutationGenerations(g2)),
                "first UNKNOWN-to-KNOWN coverage created global geometry debt while warming");

        long initialClipmapGeneration = warmed.clipmapGeneration();
        int[] initialOrigins = warmed.origins();

        // These are camera-to-G2 updates only. There is deliberately no coordinator observation.
        require(g2.updateCamera(512, 0, 0), "first camera move was not applied");
        GiSemanticFieldSnapshot at512 = g2.snapshot();
        require(at512.clipmapGeneration() > initialClipmapGeneration,
                "first camera move did not advance clipmap generation");
        require(!Arrays.equals(initialOrigins, at512.origins()), "first camera move left origins unchanged");

        long generationAt512 = at512.clipmapGeneration();
        int[] originsAt512 = at512.origins();
        require(g2.updateCamera(16, 0, 0), "return camera move was not applied");
        GiSemanticFieldSnapshot returned = g2.snapshot();
        require(returned.clipmapGeneration() > generationAt512,
                "return camera move did not advance clipmap generation");
        require(!Arrays.equals(originsAt512, returned.origins()), "return camera move left origins unchanged");

        int returnedCell = requireWorldCell(returned, FORMER_RECEIVER_CASCADE);
        require(insideReceiverFootprint(returned, FORMER_RECEIVER_CASCADE),
                "target world cell was outside the returned C0 receiver-grid footprint");
        require(returned.validity(returnedCell) == GiSemanticValidity.UNKNOWN,
                "world cell did not become UNKNOWN after 0->512->16 camera updates");

        long[] geometryBeforeRefinement = geometryMutationGenerations(g2);
        long returnGeneration = returned.clipmapGeneration();
        // Publish changed section truth at the current G2 generation. Every destination was
        // invalidated by the two scrolls, so KNOWN_EMPTY->KNOWN_CONTENT is a first-known
        // coverage mutation at this placement, not an edit to established cell geometry.
        apply(g2, world, palette, section, firstContent, 2L);
        GiSemanticFieldSnapshot refined = g2.snapshot();
        int refinedCell = requireWorldCell(refined, FORMER_RECEIVER_CASCADE);
        require(refined.validity(refinedCell) == GiSemanticValidity.KNOWN_CONTENT,
                "first-known semantic coverage mutation did not publish known-content validity");
        assertProductionReducedCoarseTruth(refined, palette);
        require(Arrays.equals(geometryBeforeRefinement, geometryMutationGenerations(g2)),
                "first UNKNOWN-to-KNOWN coverage refinement advanced semantic geometry debt");
        require(refined.clipmapGeneration() == returnGeneration,
                "coverage refinement unexpectedly changed clipmap generation");

        System.out.println("G2 unknown-scroll-overlap CPU oracle PASS"
                + " clipmap=" + initialClipmapGeneration + "->" + generationAt512 + "->"
                + returnGeneration + " target=" + WORLD_X + "," + WORLD_Y + "," + WORLD_Z
                + " validity=KNOWN_EMPTY->UNKNOWN->KNOWN_CONTENT"
                + " geometryMutationGenerations=" + Arrays.toString(geometryBeforeRefinement));
    }

    private static GiSemanticSectionSnapshot buildAcceptedEmpty(GiSemanticPalette palette) {
        GiSemanticSectionSeed seed = GiSemanticSectionSeed.acceptedEmptyBuilder().build();
        return new GiSemanticSectionBuilder(palette, seed).build();
    }

    private static GiSemanticSectionSnapshot buildFirstContent(GiSemanticPalette palette) {
        GiSemanticSectionSeed seed = GiSemanticSectionSeed.acceptedEmptyBuilder()
                .set(GiSemanticStateSeed.content(0, STONE_KEY, 1.0F,
                        GiSemanticPacking.FACE_MASK, GiSemanticProvenance.MATERIAL_DERIVED))
                .build();
        return new GiSemanticSectionBuilder(palette, seed).build();
    }

    private static void assertProductionReducedCoarseTruth(
            GiSemanticFieldSnapshot field, GiSemanticPalette palette
    ) {
        int expectedMaterial = palette.idFor(STONE_KEY);
        require(expectedMaterial > GiSemanticPalette.FALLBACK_ID,
                "fixture stone unexpectedly resolved to palette fallback");
        int[] origins = field.origins();
        byte[] media = field.mediumMasks();
        byte[] faces = field.faceWeights();
        short[] materialIds = field.dominantMaterialIds();
        byte[] occupancy = field.occupancy();
        for (int cascade = 0; cascade < 3; cascade++) {
            int cell = requireWorldCell(field, cascade);
            require(field.validity(cell) == GiSemanticValidity.KNOWN_CONTENT,
                    "builder did not reduce known content at cascade " + cascade);
            require(Short.toUnsignedInt(materialIds[cell]) == expectedMaterial,
                    "coarse dominant material disagrees with palette at cascade " + cascade);
            require(Byte.toUnsignedInt(media[cell]) == GiSemanticMedium.OPAQUE.mask(),
                    "coarse medium disagrees with opaque palette at cascade " + cascade);
            require(Byte.toUnsignedInt(occupancy[cell]) > 0,
                    "coarse occupancy lost the seeded opaque block at cascade " + cascade);
            boolean hasFace = false;
            for (int face = 0; face < 6; face++) {
                hasFace |= Byte.toUnsignedInt(faces[cell * 6 + face]) > 0;
            }
            require(hasFace, "coarse face reduction lost the seeded block faces at cascade " + cascade);
            int originIndex = cascade * 3;
            require(WORLD_X >= origins[originIndex] && WORLD_Y >= origins[originIndex + 1]
                            && WORLD_Z >= origins[originIndex + 2],
                    "target coarse cell precedes its field origin at cascade " + cascade);
        }
    }

    private static int requireWorldCell(GiSemanticFieldSnapshot snapshot, int cascade) {
        int cell = snapshot.cellIndexForWorld(cascade, WORLD_X, WORLD_Y, WORLD_Z);
        require(cell >= 0, "target world coordinate left cascade " + cascade);
        return cell;
    }

    private static boolean insideReceiverFootprint(GiSemanticFieldSnapshot snapshot, int cascade) {
        int[] origins = snapshot.origins();
        int base = cascade * 3;
        int span = com.metallum.client.gi.field.GiFieldLayout.spanBlocks(cascade);
        return WORLD_X >= origins[base] && WORLD_X < origins[base] + span
                && WORLD_Y >= origins[base + 1] && WORLD_Y < origins[base + 1] + span
                && WORLD_Z >= origins[base + 2] && WORLD_Z < origins[base + 2] + span;
    }

    private static void apply(GiSemanticFieldAssembler g2, GiSemanticWorldToken world,
                              GiSemanticPalette palette, long section,
                              GiSemanticSectionSnapshot truth, long revision) {
        GiSemanticSectionTask task = new GiSemanticSectionTask(
                world, g2.clipmapGeneration(), palette.generation(), section, revision, revision);
        require(g2.apply(task, truth) == GiSemanticFieldAssembler.ApplyResult.ACCEPTED,
                "real G2 assembler rejected accepted section truth");
    }

    private static long[] geometryMutationGenerations(GiSemanticFieldAssembler g2) {
        return new long[]{g2.geometryMutationGeneration(0), g2.geometryMutationGeneration(1),
                g2.geometryMutationGeneration(2)};
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
