package com.metallum.client.lighting.reflection.geometry;

import com.metallum.client.gi.semantic.GiSemanticController.ReflectionSourceAuthority;
import com.metallum.client.gi.semantic.GiSemanticWorldToken;
import net.minecraft.core.SectionPos;

/** CPU decision boundary only: actual RenderSection/Mixin/upload motion still needs runtime qualification. */
public final class GeometryReflectionReceiptCarryTests {
    private static final Object world = new Object(), owner = new Object();
    private static final long key = SectionPos.asLong(-12, 3, 17);
    private static final GiSemanticWorldToken token = new GiSemanticWorldToken(2, 2, 3, "minecraft:overworld");
    private static final ReflectionSourceAuthority proof = new ReflectionSourceAuthority(token, 1, key, 33, 33, 39);
    private static final java.util.BitSet mask = knownAt(-14, 2, 14, key);
    private static final GeometryReflectionReceiptCarry.Certificate previous = certificate(world, 5, 230, 228, true, -14, 2, 14, mask);
    private static final GeometryReflectionReceiptCarry.Certificate next = certificate(world, 5, 255, 228, true, -14, 2, 14, mask);
    private static final GeometryReflectionReceiptCarry.Receipt receipt = receipt(world, 5, 230, owner, proof, Thread.currentThread());
    private static final GeometryReflectionReceiptCarry.Resident resident = resident(owner, true, world, key, 39);

    public static void main(String[] args) {
        if (java.util.Arrays.asList(args).contains("--require-full-default")) {
            check(GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.FULL,
                    "receipt carry default is FULL");
            check(GeometryReflectionRangeConfig.HALF_XZ_SECTIONS == 4,
                    "receipt carry default field is half-4");
            check(!GeometryReflectionFarVoxelProxy.ENABLED, "receipt carry default disables far proxy");
        }
        check(eligible(previous, next, receipt, resident, proof), "actual seq1548->1549 known-to-known typed ACK boundary");
        // The same physical key moves to a new coverage index after a one-section origin scroll.
        var moved = certificate(world, 5, 256, 228, true, -13, 2, 14, knownAt(-13, 2, 14, key));
        check(eligible(previous, moved, receipt, resident, proof), "compare physical section key across mask origin movement");
        if (GeometryReflectionRangeConfig.COVERAGE_CELLS > 64) {
            int highX = SectionPos.x(key) - GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS + 1;
            int highY = SectionPos.y(key) - GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS + 1;
            int highZ = SectionPos.z(key) - GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS + 1;
            java.util.BitSet highMask = knownAt(highX, highY, highZ, key);
            highMask.set(64); // Exercise authority beyond the legacy long mask as well.
            var high = certificate(world, 5, 230, 228, true, highX, highY, highZ, highMask);
            check(high.known().get(64), "known-cell authority beyond the old 64-bit boundary is preserved");
            check(high.known().get(GeometryReflectionRangeConfig.COVERAGE_CELLS - 1), "highest configured known-cell authority bit is preserved");
            var revokedHigh = certificate(world, 5, 255, 228, true, highX, highY, highZ,
                    new java.util.BitSet(GeometryReflectionRangeConfig.COVERAGE_CELLS));
            check(!eligible(high, revokedHigh, receipt, resident, proof), "revoking only the highest configured cell blocks receipt carry");
            java.util.BitSet mutable = knownAt(highX, highY, highZ, key);
            var immutable = certificate(world, 5, 230, 228, true, highX, highY, highZ, mutable);
            mutable.clear(); immutable.known().clear();
            check(immutable.known().get(GeometryReflectionRangeConfig.COVERAGE_CELLS - 1), "certificate masks are immutable at construction and access");
        }
        for (var bad : new GeometryReflectionReceiptCarry.Certificate[] {
                certificate(world, 5, 230, 231, true, -14, 2, 14, mask),
                certificate(world, 5, 230, 228, false, -14, 2, 14, mask),
                certificate(new Object(), 5, 230, 228, true, -14, 2, 14, mask),
                certificate(world, 6, 230, 228, true, -14, 2, 14, mask),
                certificate(world, 5, 230, 228, true, -14, 2, 14, withoutKey(mask, -14, 2, 14, key)),
                certificate(world, 5, 230, 228, true, -6, 2, 14, mask)})
            check(!eligible(bad, next, receipt, resident, proof), "invalid/stale/unknown old certificate rejects");
        for (var bad : new GeometryReflectionReceiptCarry.Certificate[] {
                certificate(world, 5, 255, 228, false, -14, 2, 14, mask),
                certificate(world, 5, 230, 228, true, -14, 2, 14, mask),
                certificate(world, 5, 229, 228, true, -14, 2, 14, mask),
                certificate(world, 5, 255, 256, true, -14, 2, 14, mask),
                certificate(world, 5, 255, 229, true, -14, 2, 14, mask),
                certificate(world, 5, 255, 228, true, -14, 2, 14, withoutKey(mask, -14, 2, 14, key)),
                certificate(world, 5, 255, 228, true, -6, 2, 14, mask)})
            check(!eligible(previous, bad, receipt, resident, proof), "new certificate cannot waive generation/floor/known guards");
        for (var bad : new GeometryReflectionReceiptCarry.Receipt[] {
                receipt(new Object(), 5, 230, owner, proof, Thread.currentThread()),
                receipt(world, 6, 230, owner, proof, Thread.currentThread()),
                receipt(world, 5, 229, owner, proof, Thread.currentThread()),
                receipt(world, 5, 230, new Object(), proof, Thread.currentThread()),
                receipt(world, 5, 230, null, proof, Thread.currentThread()),
                receipt(world, 5, 230, owner, new Object(), Thread.currentThread()),
                receipt(world, 5, 230, owner, proof, new Thread()),
                receipt(world, 5, 230, owner, new ReflectionSourceAuthority(token, 1, key + 1, 33, 33, 39), Thread.currentThread()),
                receipt(world, 5, 230, owner, new ReflectionSourceAuthority(token, 1, key, 33, 33, 0), Thread.currentThread())})
            check(!eligible(previous, next, bad, resident, proof), "exact typed prior receipt identity required");
        for (var bad : new GeometryReflectionReceiptCarry.Resident[] {
                resident(new Object(), true, world, key, 39), resident(owner, false, world, key, 39),
                resident(owner, true, new Object(), key, 39), resident(owner, true, world, key + 1, 39),
                resident(owner, true, world, key, 40), resident(owner, true, world, key, 0)})
            check(!eligible(previous, next, receipt, bad, proof), "disposed/replaced/wrong-world/key/owner cannot carry");
        check(!eligible(previous, next, receipt, resident, null), "noncreating query absence is a normal barrier");
        for (var bad : new ReflectionSourceAuthority[] {
                new ReflectionSourceAuthority(new GiSemanticWorldToken(3, 2, 3, "minecraft:overworld"), 1, key, 33, 33, 39),
                new ReflectionSourceAuthority(new GiSemanticWorldToken(2, 3, 3, "minecraft:overworld"), 1, key, 33, 33, 39),
                new ReflectionSourceAuthority(new GiSemanticWorldToken(2, 2, 4, "minecraft:overworld"), 1, key, 33, 33, 39),
                new ReflectionSourceAuthority(new GiSemanticWorldToken(2, 2, 3, "minecraft:the_nether"), 1, key, 33, 33, 39),
                new ReflectionSourceAuthority(token, 2, key, 33, 33, 39),
                new ReflectionSourceAuthority(token, 1, key + 1, 33, 33, 39),
                new ReflectionSourceAuthority(token, 1, key, 34, 34, 39),
                new ReflectionSourceAuthority(token, 1, key, 33, 34, 39),
                new ReflectionSourceAuthority(token, 1, key, 33, 33, 40)})
            check(!eligible(previous, next, receipt, resident, bad), "full fresh metadata equality required, including real dirty/owner/epochs");
        System.out.println("GEOMETRY_REFLECTION_ACK_RECEIPT_CPU PASS known-old-new/physical-key/floor/typed/thread/resident/fresh-authority");
    }
    private static boolean eligible(GeometryReflectionReceiptCarry.Certificate a, GeometryReflectionReceiptCarry.Certificate b,
            GeometryReflectionReceiptCarry.Receipt r, GeometryReflectionReceiptCarry.Resident s, ReflectionSourceAuthority c) {
        return GeometryReflectionReceiptCarry.eligible(a, b, key, r, s, c);
    }
    private static GeometryReflectionReceiptCarry.Certificate certificate(Object w, long a, long g, long f, boolean v,
            int x, int y, int z, java.util.BitSet mask) {
        return new GeometryReflectionReceiptCarry.Certificate(w, a, g, f, v, x, y, z, mask);
    }

    private static java.util.BitSet knownAt(int ox, int oy, int oz, long sectionKey) {
        java.util.BitSet bits = new java.util.BitSet(GeometryReflectionRangeConfig.COVERAGE_CELLS);
        int x = SectionPos.x(sectionKey) - ox, y = SectionPos.y(sectionKey) - oy, z = SectionPos.z(sectionKey) - oz;
        if (x >= 0 && x < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS
                && y >= 0 && y < GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS
                && z >= 0 && z < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS)
            bits.set(GeometryReflectionRangeConfig.cellIndex(x, y, z));
        return bits;
    }
    private static java.util.BitSet withoutKey(java.util.BitSet source, int ox, int oy, int oz, long sectionKey) {
        java.util.BitSet bits = (java.util.BitSet)source.clone();
        int x = SectionPos.x(sectionKey) - ox, y = SectionPos.y(sectionKey) - oy, z = SectionPos.z(sectionKey) - oz;
        bits.clear(GeometryReflectionRangeConfig.cellIndex(x, y, z));
        return bits;
    }
    private static GeometryReflectionReceiptCarry.Receipt receipt(Object w, long a, long g, Object o, Object s, Thread t) {
        return new GeometryReflectionReceiptCarry.Receipt(w, a, g, o, s, t);
    }
    private static GeometryReflectionReceiptCarry.Resident resident(Object o, boolean l, Object w, long k, long t) {
        return new GeometryReflectionReceiptCarry.Resident(o, l, w, k, t);
    }
    private static void check(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
