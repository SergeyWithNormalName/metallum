package com.metallum.client.gi.semantic;

import java.util.List;

/** Focused CPU regressions for semantic geometry mutation generations. */
public final class GiSemanticGeometryMutationRegression {
    private static final String DIMENSION = "minecraft:overworld";
    private static final String MATERIAL_A = "test:a";

    private GiSemanticGeometryMutationRegression() { }

    public static void run() {
        semanticGeometryMutationGenerationSurvivesPureScrollAndLocalOccupancy();
        System.out.println("Semantic geometry mutation regression PASS");
    }

    private static void semanticGeometryMutationGenerationSurvivesPureScrollAndLocalOccupancy() {
        GiSemanticWorldToken world = new GiSemanticWorldToken(1L, 1L, 1L, DIMENSION);
        GiSemanticPalette palette = palette(1L, 1L, 1L);
        GiSemanticFieldAssembler assembler = new GiSemanticFieldAssembler(
                world, palette, 0, 0, 0
        );
        GiSemanticSectionSeed seed = GiSemanticSectionSeed.acceptedEmptyBuilder()
                .set(GiSemanticStateSeed.content(
                        0, MATERIAL_A, 1.0F, GiSemanticPacking.FACE_POS_Y,
                        GiSemanticProvenance.MATERIAL_DERIVED
                )).build();
        GiSemanticSectionSnapshot known = build(palette, seed, List.of());
        long section = GiSemanticCoordinates.sectionKey(0, 0, 0);
        require(assembler.apply(new GiSemanticSectionTask(world, assembler.clipmapGeneration(),
                        palette.generation(), section, 1L, 1L), known)
                        == GiSemanticFieldAssembler.ApplyResult.ACCEPTED,
                "initial geometry section was not accepted");

        long[] initialGeometry = geometryGenerations(assembler);
        long[] rawGeometry = rawGeometryStamps(assembler);
        require(assembler.updateCamera(2, 0, 0), "small G2 scroll was not applied");
        require(java.util.Arrays.equals(initialGeometry, geometryGenerations(assembler)),
                "pure +2 scroll advanced semantic geometry mutation generations");
        require(assembler.apply(new GiSemanticSectionTask(world, assembler.clipmapGeneration(),
                        palette.generation(), section, 2L, 1L), known)
                        == GiSemanticFieldAssembler.ApplyResult.ACCEPTED,
                "unchanged resident section was not redeposited after scroll");
        require(java.util.Arrays.equals(initialGeometry, geometryGenerations(assembler)),
                "same-digest resident redeposit into a scroll-opened slab created semantic debt");
        require(!java.util.Arrays.equals(rawGeometry, rawGeometryStamps(assembler)),
                "scroll/deposit must retain existing local G3 geometry revision behavior");

        byte[] occupancy = known.occupancy();
        int cell = GiSemanticSectionSnapshot.cascadeCellIndex(0, 0, 0, 0);
        require(Byte.toUnsignedInt(known.validity()[cell])
                        == GiSemanticValidity.KNOWN_CONTENT.abiId(),
                "occupancy regression fixture is not known content");
        occupancy[cell] = (byte) 128;
        GiSemanticSectionSnapshot occupancyOnly = new GiSemanticSectionSnapshot(
                known.albedoRgb(), known.emissionRgbIntensity(), occupancy,
                known.mediumMasks(), known.validity(), known.provenance(),
                known.faceWeights(), known.knownCoverage(), known.dominantMaterialIds(),
                known.observedQuads(), known.fallbackCells());
        long[] beforeOccupancyGeometry = geometryGenerations(assembler);
        long[] beforeOccupancyRawGeometry = rawGeometryStamps(assembler);
        long[] beforeOccupancyContent = contentStamps(assembler);
        require(assembler.apply(new GiSemanticSectionTask(world, assembler.clipmapGeneration(),
                        palette.generation(), section, 3L, 1L), occupancyOnly)
                        == GiSemanticFieldAssembler.ApplyResult.ACCEPTED,
                "same-validity occupancy edit was not accepted");
        require(java.util.Arrays.equals(beforeOccupancyGeometry, geometryGenerations(assembler))
                        && java.util.Arrays.equals(beforeOccupancyRawGeometry,
                                rawGeometryStamps(assembler))
                        && !java.util.Arrays.equals(beforeOccupancyContent, contentStamps(assembler)),
                "same-validity occupancy change must remain local G6 content dirt, not G3 geometry debt");

        byte[] validity = occupancyOnly.validity();
        byte[] emptyOccupancy = occupancyOnly.occupancy();
        validity[cell] = (byte) GiSemanticValidity.KNOWN_EMPTY.abiId();
        emptyOccupancy[cell] = 0;
        GiSemanticSectionSnapshot occlusionChange = new GiSemanticSectionSnapshot(
                occupancyOnly.albedoRgb(), occupancyOnly.emissionRgbIntensity(), emptyOccupancy,
                occupancyOnly.mediumMasks(), validity, occupancyOnly.provenance(),
                occupancyOnly.faceWeights(), occupancyOnly.knownCoverage(),
                occupancyOnly.dominantMaterialIds(), occupancyOnly.observedQuads(),
                occupancyOnly.fallbackCells());
        require(assembler.apply(new GiSemanticSectionTask(world, assembler.clipmapGeneration(),
                        palette.generation(), section, 4L, 1L), occlusionChange)
                        == GiSemanticFieldAssembler.ApplyResult.ACCEPTED
                        && !java.util.Arrays.equals(beforeOccupancyGeometry,
                                geometryGenerations(assembler)),
                "UNKNOWN/KNOWN validity topology transition did not advance semantic geometry debt");
    }

    private static GiSemanticSectionSnapshot build(
            final GiSemanticPalette palette, final GiSemanticSectionSeed section,
            final List<GiSemanticQuadObservation> observations
    ) {
        GiSemanticSectionBuilder builder = new GiSemanticSectionBuilder(palette, section);
        observations.forEach(builder::observe);
        return builder.build();
    }

    private static GiSemanticPalette palette(
            final long generation, final long resourceEpoch, final long materialEpoch
    ) {
        GiSemanticPalette.Seed seed = new GiSemanticPalette.Seed(
                MATERIAL_A, GiSemanticMaterial.STONE, GiSemanticMedium.OPAQUE,
                0.4F, 0.5F, 0.6F, 0.0F, 0.0F, 0.0F, 0.0F,
                GiSemanticProvenance.MATERIAL_DERIVED | GiSemanticProvenance.RESOURCE_DERIVED
        );
        return GiSemanticPalette.build(generation, resourceEpoch, materialEpoch, List.of(seed));
    }

    private static long[] geometryGenerations(final GiSemanticFieldAssembler assembler) {
        long[] result = new long[3];
        for (int cascade = 0; cascade < result.length; cascade++) {
            result[cascade] = assembler.geometryMutationGeneration(cascade);
        }
        return result;
    }

    private static long[] rawGeometryStamps(final GiSemanticFieldAssembler assembler) {
        long[] result = new long[GiSemanticDirectFieldView.BRICK_COUNT];
        for (int brick = 0; brick < result.length; brick++) {
            result[brick] = assembler.directBrickGeometryStamp(brick);
        }
        return result;
    }

    private static long[] contentStamps(final GiSemanticFieldAssembler assembler) {
        long[] result = new long[GiSemanticDirectFieldView.BRICK_COUNT];
        for (int brick = 0; brick < result.length; brick++) {
            result[brick] = assembler.directBrickContentStamp(brick);
        }
        return result;
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) throw new AssertionError(message);
    }
}
