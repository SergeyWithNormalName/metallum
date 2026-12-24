package com.metallum.client.lighting.reflection.geometry;

import com.metallum.client.gi.semantic.GiSemanticController.ReflectionSourceAuthority;
import net.minecraft.core.SectionPos;
import org.jspecify.annotations.Nullable;
import java.util.BitSet;

/** ACK may advance a receipt's presentation only; physical/task authority is never invented. */
final class GeometryReflectionReceiptCarry {
    record Certificate(Object world, long atlas, long generation, long hardFloor, boolean valid,
            int originX, int originY, int originZ, BitSet known) {
        Certificate { known = (BitSet) known.clone(); }
        @Override public BitSet known() { return (BitSet) known.clone(); }
    }
    record Receipt(Object world, long atlas, long presentation, Object owner,
            Object sourceIdentity, Thread thread) {}
    record Resident(Object sectionOwner, boolean live, Object world, long key, long acceptedOwner) {}

    static boolean eligible(Certificate previous, Certificate next, long key, Receipt receipt,
            Resident resident, @Nullable ReflectionSourceAuthority current) {
        if (!previous.valid() || !next.valid() || previous.world() != next.world()
                || previous.atlas() != next.atlas() || previous.generation() < previous.hardFloor()
                || next.generation() < next.hardFloor() || next.hardFloor() != previous.hardFloor()
                || next.generation() <= previous.generation()
                || receipt.world() != previous.world() || receipt.atlas() != previous.atlas()
                || receipt.presentation() != previous.generation()
                || receipt.thread() != Thread.currentThread()
                || !known(previous, key) || !known(next, key)
                || !(receipt.sourceIdentity() instanceof ReflectionSourceAuthority source)
                || source.sectionKey() != key || source.acceptedOwner() <= 0L
                || receipt.owner() == null || resident.sectionOwner() != receipt.owner()
                || !resident.live() || resident.world() != receipt.world() || resident.key() != key
                || resident.acceptedOwner() != source.acceptedOwner()) return false;
        return source.equals(current);
    }

    private static boolean known(Certificate certificate, long key) {
        int x = SectionPos.x(key) - certificate.originX(), y = SectionPos.y(key) - certificate.originY(),
                z = SectionPos.z(key) - certificate.originZ();
        return x >= 0 && x < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS
                && y >= 0 && y < GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS
                && z >= 0 && z < GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS
                && certificate.known().get(GeometryReflectionRangeConfig.cellIndex(x, y, z));
    }
}
