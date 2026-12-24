package com.metallum.client.metal.render;

/** Lab-only suffix of the EXISTING L6 allocation. Ordinary 3x256B payload ABI/offsets stay
 * intact. No additional MTLBuffer, ring, or per-frame allocation. The native BEFORE-write
 * range lease owns each160B payload through its command-buffer completion. */
final class SignedMetalLabPacketLayout {
    static final int ORDINARY_BYTES = 256 * 3;
    static final int STRIDE = 256, SLOTS = 3, PAYLOAD = 160, SUFFIX_BYTES = STRIDE * SLOTS;
    static long allocationBytes(long ordinaryBytes, boolean lab) {
        if (ordinaryBytes != ORDINARY_BYTES) throw new IllegalArgumentException("unexpected L6 packet allocation");
        return Math.addExact(ordinaryBytes, lab ? SUFFIX_BYTES : 0);
    }
    static long offset(long submit) {
        if (submit < 0) throw new IllegalArgumentException("negative submit");
        return ORDINARY_BYTES + (submit % SLOTS) * STRIDE;
    }
}
