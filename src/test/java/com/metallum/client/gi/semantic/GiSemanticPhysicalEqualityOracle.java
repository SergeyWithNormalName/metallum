package com.metallum.client.gi.semantic;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Arrays;
import java.util.List;

/** Independent packet regression for identical redeposit, real mutations and ownership guards. */
public final class GiSemanticPhysicalEqualityOracle {
    private static final String DIM = "minecraft:overworld";
    private static final GiSemanticWorldToken WORLD = new GiSemanticWorldToken(1, 1, 1, DIM);
    private static final GiSemanticPalette PALETTE = GiSemanticPalette.build(1, 1, 1, List.of());
    private static final long S0 = GiSemanticCoordinates.sectionKey(0, 0, 0);
    private static final long S1 = GiSemanticCoordinates.sectionKey(1, 0, 0);

    public static void main(String[] ignored) {
        unchangedCascadeAndOverlapPacketsDoNotDirty();
        unknownCoverageRefinementDoesNotQuarantine();
        GiSemanticGeometryMutationRegression.run();
        GiG6UnknownScrollOverlapCpuOracle.run();
        physicalMutationsStillDirty();
        System.out.println("Semantic equality independent packet oracle PASS");
    }

    private static void unchangedCascadeAndOverlapPacketsDoNotDirty() {
        GiSemanticFieldAssembler a = new GiSemanticFieldAssembler(WORLD, PALETTE, 0, 0, 0);
        GiSemanticSectionSnapshot truth = truth(-1);
        apply(a, S0, truth, 1); apply(a, S1, truth, 2);
        GiSemanticSectionTask stale = task(a, S0, 3);
        require(a.updateCamera(2, 0, 0), "C0 scroll missing");
        require(Arrays.equals(Arrays.copyOfRange(a.origins(), 3, 9),
                new int[]{-64,-64,-64,-128,-128,-128}), "C1/C2 moved in control");
        byte[][] before = directPackets(a);
        byte[][] transportBefore = transportPackets(a);
        long[] stamps = stamps(a);
        long generation = a.contentGeneration();
        require(a.apply(stale, truth) == GiSemanticFieldAssembler.ApplyResult.STALE,
                "old-grid task must reject");
        apply(a, S0, truth, 4);
        byte[][] overlap = directPackets(a);
        byte[][] transportOverlap = transportPackets(a);
        for (int b = 0; b < stamps.length; b++) {
            require(Arrays.equals(before[b], overlap[b]), "unchanged S0 direct bytes changed");
            require(stamps[b] == a.directBrickContentStamp(b),
                    "identical retained overlap/outer truth dirtied brick " + b);
        }
        for (int c = 0; c < 3; c++) require(Arrays.equals(transportBefore[c], transportOverlap[c]),
                "unchanged S0 transport payload changed");
        require(a.contentGeneration() == generation + 1, "accepted revision lost metadata epoch");
        require(!a.removeIfOwner(S0, 1) && a.currentOwner(S0) == 4,
                "old owner removed current truth");
        apply(a, S1, truth, 5);
        byte[][] exposed = directPackets(a);
        int changedNear = 0;
        for (int b = 0; b < stamps.length; b++) {
            boolean bytesChanged = !Arrays.equals(overlap[b], exposed[b]);
            if (b >= 64) {
                require(!bytesChanged && stamps[b] == a.directBrickContentStamp(b),
                        "unchanged outer packet dirtied on exposed C0 redeposit " + b);
            } else if (bytesChanged) {
                changedNear++;
                require(stamps[b] < a.directBrickContentStamp(b),
                        "new UNKNOWN-to-known C0 packet did not advance stamp");
            } else {
                require(stamps[b] == a.directBrickContentStamp(b),
                        "byte-identical retained C0 overlap advanced stamp " + b);
            }
        }
        require(changedNear > 0, "newly exposed slab never became known");
        require(a.removeIfOwner(S1, 5), "current-owner removal rejected");
        require(!Arrays.equals(exposed[43], directPackets(a)[43]),
                "current removal failed to invalidate exposed known geometry");
    }

    private static void physicalMutationsStillDirty() {
        // Nine independent full-semantic mutations. Emission and validity affect G3 bytes;
        // material/geometry fields must still fence G6 even when direct packet bytes match.
        for (int mutation = 0; mutation < 9; mutation++) {
            GiSemanticFieldAssembler a = new GiSemanticFieldAssembler(WORLD, PALETTE, 0, 0, 0);
            apply(a, S0, truth(-1), 1);
            long[] before = stamps(a);
            long[] geometryBefore = geometryStamps(a);
            long[] mutationBefore = mutationGenerations(a);
            byte[][] packetBefore = directPackets(a);
            apply(a, S0, truth(mutation), 2);
            int b = 42; // world(0,0,0), local(16,16,16): x-fast brick2+2*4+2*16
            require(a.directBrickContentStamp(b) > before[b], "physical field mutation missed stamp " + mutation);
            long[] geometryAfter = geometryStamps(a);
            if (mutation == 5) {
                require(!Arrays.equals(geometryBefore, geometryAfter),
                        "validity topology mutation did not advance raw geometry stamps");
            } else {
                require(Arrays.equals(geometryBefore, geometryAfter),
                        "non-validity content mutation unnecessarily advanced raw geometry stamps " + mutation);
            }
            long[] mutationAfter = mutationGenerations(a);
            if (mutation == 5) {
                require(!Arrays.equals(mutationBefore, mutationAfter),
                        "validity/fine-topology mutation did not advance semantic geometry debt");
            } else {
                require(Arrays.equals(mutationBefore, mutationAfter),
                        "same-validity material/occupancy content must remain local dirt " + mutation);
            }
            if (mutation == 5) {
                require(mutationAfter[1] > mutationBefore[1] && mutationAfter[2] > mutationBefore[2],
                        "fine topology change did not fence both coarser cascade geometries");
            }
            if (mutation == 1 || mutation == 5) require(!Arrays.equals(packetBefore[b], directPackets(a)[b]),
                    "emission/validity mutation did not change direct bytes");
            require(a.currentOwner(S0) == 2 && !a.removeIfOwner(S0, 1), "ownership guard regressed");
        }
    }

    private static void unknownCoverageRefinementDoesNotQuarantine() {
        GiSemanticFieldAssembler a = new GiSemanticFieldAssembler(WORLD, PALETTE, 0, 0, 0);
        long[] initial = mutationGenerations(a);
        apply(a, S0, truth(-1), 1);
        require(Arrays.equals(initial, mutationGenerations(a)),
                "first UNKNOWN-to-KNOWN coverage refinement globally quarantined cascades");

        long[] beforeScroll = mutationGenerations(a);
        require(a.updateCamera(4, 0, 0), "pure near scroll missing");
        require(Arrays.equals(beforeScroll, mutationGenerations(a)),
                "pure scroll changed semantic geometry mutation generations");
        // Rebuild the newly exposed cells using an unchanged section snapshot. This is still a
        // conservative UNKNOWN-to-KNOWN coverage refinement, not an obstacle edit.
        apply(a, S1, truth(-1), 2);
        require(Arrays.equals(beforeScroll, mutationGenerations(a)),
                "first-time section coverage after scroll globally quarantined cascades");

        long[] beforeEdit = mutationGenerations(a);
        long[] beforeEditContent = contentStamps(a);
        long[] beforeEditGeometry = geometryStamps(a);
        apply(a, S1, truth(3), 3);
        require(Arrays.equals(beforeEdit, mutationGenerations(a))
                        && Arrays.equals(beforeEditGeometry, geometryStamps(a))
                        && !Arrays.equals(beforeEditContent, contentStamps(a)),
                "same-validity occupancy edit must dirty local G6 content without cascade geometry debt");

        long[] beforeRemove = mutationGenerations(a);
        require(a.removeIfOwner(S1, 3), "current owner removal rejected");
        require(!Arrays.equals(beforeRemove, mutationGenerations(a)),
                "known geometry removal failed to create geometry debt");

        long[] beforeReset = mutationGenerations(a);
        a.reset(new GiSemanticWorldToken(1, 1, 1, DIM), PALETTE, 0, 0, 0);
        // Reset advances every cascade's geometry generation and invalidates all local semantic
        // packets; the coordinator's full-reset path must retain that fail-closed behavior.
        require(!Arrays.equals(contentStamps(a), new long[192]),
                "world reset did not invalidate semantic content stamps");
        long[] afterReset = mutationGenerations(a);
        for (int cascade = 0; cascade < afterReset.length; cascade++) {
            require(afterReset[cascade] > beforeReset[cascade],
                    "world reset failed to create full-reset geometry debt for cascade " + cascade);
        }
    }

    private static long[] mutationGenerations(final GiSemanticFieldAssembler a) {
        return new long[]{a.geometryMutationGeneration(0), a.geometryMutationGeneration(1),
                a.geometryMutationGeneration(2)};
    }

    private static long[] contentStamps(final GiSemanticFieldAssembler a) {
        long[] result = new long[GiSemanticDirectFieldView.BRICK_COUNT];
        for (int brick = 0; brick < result.length; brick++) {
            result[brick] = a.directBrickContentStamp(brick);
        }
        return result;
    }

    private static GiSemanticSectionSnapshot truth(int mutation) {
        int n = GiSemanticSectionSnapshot.CELL_COUNT;
        short[] rgb = new short[n*3], emission = new short[n*4], ids = new short[n];
        byte[] occupancy = new byte[n], medium = new byte[n], validity = new byte[n],
                provenance = new byte[n], faces = new byte[n*6], coverage = new byte[n];
        Arrays.fill(rgb, (short) 10000); Arrays.fill(occupancy, (byte)255);
        Arrays.fill(medium, (byte)GiSemanticMedium.OPAQUE.mask());
        Arrays.fill(validity, (byte)GiSemanticValidity.KNOWN_CONTENT.abiId());
        Arrays.fill(faces, (byte)255); Arrays.fill(coverage, (byte)255); Arrays.fill(ids, (short)2);
        switch(mutation) {
            case 0 -> rgb[0]++;
            case 1 -> emission[0] = (short) 65535;
            case 2 -> faces[0]--;
            case 3 -> occupancy[0]--;
            case 4 -> medium[0] = (byte)GiSemanticMedium.AIR.mask();
            case 5 -> validity[0] = (byte)GiSemanticValidity.KNOWN_EMPTY.abiId();
            case 6 -> provenance[0] = 1;
            case 7 -> coverage[0]--;
            case 8 -> ids[0]++;
            default -> { }
        }
        return new GiSemanticSectionSnapshot(rgb,emission,occupancy,medium,validity,provenance,
                faces,coverage,ids,0,0);
    }
    private static GiSemanticSectionTask task(GiSemanticFieldAssembler a,long section,long owner) {
        return new GiSemanticSectionTask(WORLD,a.clipmapGeneration(),PALETTE.generation(),section,owner,owner);
    }
    private static void apply(GiSemanticFieldAssembler a,long section,GiSemanticSectionSnapshot truth,long owner) {
        require(a.apply(task(a,section,owner),truth)==GiSemanticFieldAssembler.ApplyResult.ACCEPTED,"apply failed");
    }
    private static long[] stamps(GiSemanticFieldAssembler a) {
        long[] v=new long[192];for(int b=0;b<v.length;b++)v[b]=a.directBrickContentStamp(b);return v;
    }
    private static long[] geometryStamps(GiSemanticFieldAssembler a) {
        long[] v=new long[192];for(int b=0;b<v.length;b++)v[b]=a.directBrickGeometryStamp(b);return v;
    }
    private static byte[][] directPackets(GiSemanticFieldAssembler a) {
        byte[][] v=new byte[192][];
        try(Arena arena=Arena.ofConfined()) {
            MemorySegment scratch=arena.allocate(512L * GiSemanticDirectFieldView.CELL_BYTES,8);
            for(int b=0;b<v.length;b++){
                a.copyDirectBrick(b,scratch,0,GiSemanticDirectFieldView.CELL_BYTES);
                v[b]=scratch.toArray(ValueLayout.JAVA_BYTE);
            }
        }return v;
    }
    private static byte[][] transportPackets(GiSemanticFieldAssembler a) {
        byte[][] v=new byte[3][];
        try(Arena arena=Arena.ofConfined()) {
            MemorySegment scratch=arena.allocate(GiSemanticTransportFieldView.PAYLOAD_BYTES,8);
            for(int c=0;c<3;c++){a.copyTransportCascade(c,scratch);v[c]=scratch.toArray(ValueLayout.JAVA_BYTE);}
        }return v;
    }
    private static void require(boolean condition,String message){if(!condition)throw new AssertionError(message);}
}
