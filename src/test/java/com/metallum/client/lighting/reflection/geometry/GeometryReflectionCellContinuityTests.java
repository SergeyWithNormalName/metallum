package com.metallum.client.lighting.reflection.geometry;

import net.minecraft.core.SectionPos;

import java.util.Arrays;
import java.util.BitSet;

/** CPU-only proof that motion census pairs cells by world key, not by local mask index. */
public final class GeometryReflectionCellContinuityTests {
    private static final Object WORLD = new Object();

    public static void main(String[] args) {
        int width = GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS;
        int height = GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS;
        boolean[] oldKnown = new boolean[GeometryReflectionRangeConfig.COVERAGE_CELLS];
        boolean[] nextKnown = new boolean[GeometryReflectionRangeConfig.COVERAGE_CELLS];
        Arrays.fill(oldKnown, true);
        Arrays.fill(nextKnown, true);
        String[] oldSignatures = new String[oldKnown.length];
        String[] nextSignatures = new String[oldKnown.length];
        int[] oldOwners = new int[oldKnown.length], nextOwners = new int[oldKnown.length];
        Arrays.fill(oldSignatures, "a".repeat(64));
        Arrays.fill(nextSignatures, "a".repeat(64));
        Arrays.fill(oldOwners, 11); Arrays.fill(nextOwners, 11);

        // Shift the target origin by one X section. One old known key leaves the field;
        // a different key remains in the overlap but loses its current source proof.
        nextKnown[GeometryReflectionRangeConfig.cellIndex(0, 0, 0)] = false;
        nextKnown[GeometryReflectionRangeConfig.cellIndex(width - 1, 0, 0)] = false;
        nextSignatures[GeometryReflectionRangeConfig.cellIndex(1, 0, 0)] = "b".repeat(64);
        nextOwners[GeometryReflectionRangeConfig.cellIndex(3, 0, 0)] = 12;

        var previous = snapshot(0, 0, 0, oldKnown, oldSignatures, oldOwners, width, height);
        var next = snapshot(1, 0, 0, nextKnown, nextSignatures, nextOwners, width, height);

        check(GeometryReflectionScene.cellContinuityTransition(previous, next,
                        SectionPos.asLong(0, 0, 0)) == GeometryReflectionScene.CellContinuityTransition.OUTGOING_FIELD,
                "a swept-out known section is counted as outgoing, not overlap loss");
        check(GeometryReflectionScene.cellContinuityTransition(previous, next,
                        SectionPos.asLong(1, 0, 0)) == GeometryReflectionScene.CellContinuityTransition.LOST_OVERLAP,
                "a masked section still inside the world-key intersection is an overlap loss");
        check(GeometryReflectionScene.cellContinuityTransition(previous, next,
                        SectionPos.asLong(2, 0, 0)) == GeometryReflectionScene.CellContinuityTransition.REPLACED_CONTENT_OVERLAP,
                "content changes are separated from coverage loss");
        check(GeometryReflectionScene.cellContinuityTransition(previous, next,
                        SectionPos.asLong(3, 0, 0)) == GeometryReflectionScene.CellContinuityTransition.SAME_CONTENT_OVERLAP,
                "unchanged world-cell content remains identifiable across local-index shifts");
        check(GeometryReflectionScene.cellContinuityTransition(previous, next,
                        SectionPos.asLong(4, 0, 0)) == GeometryReflectionScene.CellContinuityTransition.OWNER_CHANGED_SAME_CONTENT_OVERLAP,
                "owner replacement remains visible even when the cell content signature is unchanged");
        check(GeometryReflectionScene.cellContinuityTransition(previous, next,
                        SectionPos.asLong(width, 0, 0)) == GeometryReflectionScene.CellContinuityTransition.ENTERING_UNKNOWN,
                "a newly entering unknown cell is reported separately from overlap loss");
        boundsChecks();
        System.out.println("PASS per-world-section-key continuity census");
    }

    private static GeometryReflectionScene.Snapshot snapshot(int ox, int oy, int oz,
            boolean[] known, String[] signatures, int[] owners, int width, int height) {
        int cells = GeometryReflectionRangeConfig.COVERAGE_CELLS;
        long[] tasks = new long[cells], epochs = new long[cells];
        Arrays.fill(tasks, 1L);
        Arrays.fill(epochs, 1L);
        int knownCount = 0;
        for (boolean cell : known) if (cell) knownCount++;
        var view = new GeometryReflectionPacketView(new Object(), ox, oy, oz, ox, oy, oz,
                width, height, known);
        return new GeometryReflectionScene.Snapshot(1L, WORLD, 1L,
                new float[GeometryReflectionBvh.HEADER_VECTORS * 4], 0L, new BitSet(),
                0, 0, 0, 0, knownCount, "mask", "geometry",
                GeometryReflectionFarVoxelProxy.Stats.zero(), tasks, epochs, false, 0, 0,
                ox, oy, oz, view, signatures, new GeometryReflectionCellBounds[cells], owners);
    }

    private static void boundsChecks() {
        int width = GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS;
        int height = GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS;
        long source = SectionPos.asLong(0, 0, 0);
        boolean[] known = new boolean[GeometryReflectionRangeConfig.COVERAGE_CELLS];
        Arrays.fill(known, true);
        long[] tasks = new long[known.length]; Arrays.fill(tasks, 7L);
        BitSet air = new BitSet(known.length);
        var contained = new GeometryReflectionCellBounds(1f, 1f, 1f, 15f, 15f, 15f, true, false);
        GeometryReflectionScene.maskUnknownHalo(known, air, tasks, source, -1, -1, -1, contained);
        check(!known[GeometryReflectionRangeConfig.cellIndex(1, 1, 1)]
                        && known[GeometryReflectionRangeConfig.cellIndex(2, 1, 1)]
                        && known[GeometryReflectionRangeConfig.cellIndex(1, 2, 1)],
                "contained old geometry revokes its source cell but retains non-intersecting neighbors");

        Arrays.fill(known, true); Arrays.fill(tasks, 7L);
        var boundaryOnly = new GeometryReflectionCellBounds(1f, 1f, 1f, 16f, 15f, 15f, true, false);
        GeometryReflectionScene.maskUnknownHalo(known, air, tasks, source, -1, -1, -1, boundaryOnly);
        check(known[GeometryReflectionRangeConfig.cellIndex(2, 1, 1)],
                "contact at the shared section face alone does not expand the halo");

        Arrays.fill(known, true); Arrays.fill(tasks, 7L);
        var overhang = new GeometryReflectionCellBounds(1f, 1f, 1f, 16.25f, 15f, 15f, true, false);
        GeometryReflectionScene.maskUnknownHalo(known, air, tasks, source, -1, -1, -1, overhang);
        check(!known[GeometryReflectionRangeConfig.cellIndex(2, 1, 1)]
                        && known[GeometryReflectionRangeConfig.cellIndex(1, 2, 1)],
                "measured geometry overhang masks only intersected section interiors");

        Arrays.fill(known, true); Arrays.fill(tasks, 7L);
        GeometryReflectionScene.maskUnknownHalo(known, air, tasks, source, -1, -1, -1,
                GeometryReflectionCellBounds.unknown());
        check(!known[GeometryReflectionRangeConfig.cellIndex(2, 2, 2)],
                "unknown bounds preserve the conservative full halo");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
