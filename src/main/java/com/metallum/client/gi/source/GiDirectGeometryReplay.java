package com.metallum.client.gi.source;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Bounded second-pass gate for G3 direct texels whose rays depend on an occluder in another brick.
 * It is CPU scheduling metadata only: no GPU readback and no packet/ABI fields are added.
 */
final class GiDirectGeometryReplay {
    static final long ALL_BRICKS = -1L;

    static long changedCascadeMask(final long[] previous, final long[] next) {
        Objects.requireNonNull(previous, "previous");
        Objects.requireNonNull(next, "next");
        if (previous.length != GiDirectSourceLayout.TOTAL_BRICKS
                || next.length != GiDirectSourceLayout.TOTAL_BRICKS) {
            throw new IllegalArgumentException("G3 geometry stamp arrays do not match fixed topology");
        }
        long changed = 0L;
        for (int cascade = 0; cascade < GiDirectSourceLayout.CASCADE_COUNT; cascade++) {
            int start = cascade * GiDirectSourceLayout.BRICKS_PER_CASCADE;
            int end = start + GiDirectSourceLayout.BRICKS_PER_CASCADE;
            for (int brick = start; brick < end; brick++) {
                if (previous[brick] != next[brick]) {
                    changed |= 1L << cascade;
                    break;
                }
            }
        }
        return changed;
    }

    /**
     * Returns cascades whose replay progress remains valid across this source epoch transition.
     * Content and source identities may change. A camera scroll may also advance the shared
     * clipmap generation while leaving a cascade's exact geometry and placement unchanged.
     * Structural changes require a fresh replay.
     */
    static long preservableCascadeMask(
            final GiDirectSourceEpoch previousEpoch,
            final GiDirectSourceEpoch nextEpoch,
            final int[] previousOrigins,
            final int[] nextOrigins,
            final long[] previousGeometry,
            final long[] nextGeometry
    ) {
        Objects.requireNonNull(previousEpoch, "previousEpoch");
        Objects.requireNonNull(nextEpoch, "nextEpoch");
        Objects.requireNonNull(previousOrigins, "previousOrigins");
        Objects.requireNonNull(nextOrigins, "nextOrigins");
        Objects.requireNonNull(previousGeometry, "previousGeometry");
        Objects.requireNonNull(nextGeometry, "nextGeometry");
        if (previousOrigins.length != GiDirectSourceLayout.CASCADE_COUNT * 3
                || nextOrigins.length != GiDirectSourceLayout.CASCADE_COUNT * 3
                || previousGeometry.length != GiDirectSourceLayout.TOTAL_BRICKS
                || nextGeometry.length != GiDirectSourceLayout.TOTAL_BRICKS) {
            throw new IllegalArgumentException("G3 geometry replay identity does not match fixed topology");
        }
        if (previousEpoch.g2WorldGeneration() != nextEpoch.g2WorldGeneration()
                || previousEpoch.g2ResourceEpoch() != nextEpoch.g2ResourceEpoch()
                || previousEpoch.g2MaterialEpoch() != nextEpoch.g2MaterialEpoch()
                || previousEpoch.g2ClipmapGeneration() > nextEpoch.g2ClipmapGeneration()
                || previousEpoch.g2PaletteGeneration() != nextEpoch.g2PaletteGeneration()
                || !previousEpoch.staticLightWorld().equals(nextEpoch.staticLightWorld())) {
            return 0L;
        }
        long preservable = 0L;
        for (int cascade = 0; cascade < GiDirectSourceLayout.CASCADE_COUNT; cascade++) {
            int origin = cascade * 3;
            if (previousOrigins[origin] != nextOrigins[origin]
                    || previousOrigins[origin + 1] != nextOrigins[origin + 1]
                    || previousOrigins[origin + 2] != nextOrigins[origin + 2]) {
                continue;
            }
            int start = cascade * GiDirectSourceLayout.BRICKS_PER_CASCADE;
            int end = start + GiDirectSourceLayout.BRICKS_PER_CASCADE;
            boolean unchanged = true;
            for (int brick = start; brick < end; brick++) {
                if (previousGeometry[brick] != nextGeometry[brick]) {
                    unchanged = false;
                    break;
                }
            }
            if (unchanged) preservable |= 1L << cascade;
        }
        return preservable;
    }

    private final long[] pendingBrickMasks = new long[GiDirectSourceLayout.CASCADE_COUNT];
    private final long[] geometryIndependent = new long[GiDirectSourceLayout.CASCADE_COUNT];
    private final long[] currentGeometryInjections = new long[GiDirectSourceLayout.CASCADE_COUNT];
    private final long[] nearGeometryReads = new long[GiDirectSourceLayout.BRICKS_PER_CASCADE];
    private long requiredCascadeMask;
    private long affectG6CascadeMask;
    private long pendingAffectG6CascadeMask;
    private long replayQueuedBricks;
    private GiDirectSourceEpoch epoch;

    void reset(final GiDirectSourceEpoch next) {
        Objects.requireNonNull(next, "next");
        this.epoch = next;
        this.requiredCascadeMask = 0L;
        this.affectG6CascadeMask = 0L;
        this.pendingAffectG6CascadeMask = 0L;
        this.replayQueuedBricks = 0L;
        for (int cascade = 0; cascade < this.pendingBrickMasks.length; cascade++) {
            this.pendingBrickMasks[cascade] = 0L;
            this.geometryIndependent[cascade] = 0L;
            this.currentGeometryInjections[cascade] = 0L;
        }
    }

    void rotate(final GiDirectSourceEpoch next, final long preservableCascadeMask) {
        rotate(next, preservableCascadeMask, false);
    }

    void rotate(final GiDirectSourceEpoch next, final long preservableCascadeMask, boolean sameNearGrid) {
        Objects.requireNonNull(next, "next");
        if (next.equals(this.epoch)) return;
        long validMask = (1L << GiDirectSourceLayout.CASCADE_COUNT) - 1L;
        if ((preservableCascadeMask & ~validMask) != 0L) {
            throw new IllegalArgumentException("G3 geometry replay preserve mask is outside fixed topology");
        }
        long previousRequiredCascadeMask = this.requiredCascadeMask;
        long debt = previousRequiredCascadeMask;
        long affectedDebt = this.affectG6CascadeMask | this.pendingAffectG6CascadeMask;
        for (int cascade = 0; cascade < this.pendingBrickMasks.length; cascade++) {
            if (this.pendingBrickMasks[cascade] != 0L) {
                long bit = 1L << cascade;
                debt |= bit;
            }
        }
        this.epoch = next;
        this.requiredCascadeMask = 0L;
        this.affectG6CascadeMask = 0L;
        this.pendingAffectG6CascadeMask &= preservableCascadeMask;
        this.replayQueuedBricks = 0L;
        for (int cascade = 0; cascade < this.pendingBrickMasks.length; cascade++) {
            long bit = 1L << cascade;
            // On the same physical near grid, individual writes revoke all
            // earlier injections that could read them before publication.
            if ((preservableCascadeMask & bit) == 0L && !(sameNearGrid && cascade == 0)) {
                this.currentGeometryInjections[cascade] = 0L;
            }
            if ((debt & bit) == 0L) {
                this.pendingBrickMasks[cascade] = 0L;
                continue;
            }
            if ((preservableCascadeMask & bit) != 0L) {
                // Completed bricks remain valid because their geometry and placement are exact.
                // Uncompleted/in-flight old-epoch bricks remain set and must finish again.
                if ((previousRequiredCascadeMask & bit) != 0L) {
                    this.requiredCascadeMask |= bit;
                }
                this.affectG6CascadeMask |= affectedDebt & bit;
                this.replayQueuedBricks = Math.addExact(
                        this.replayQueuedBricks, Long.bitCount(this.pendingBrickMasks[cascade])
                );
            } else {
                // Geometry or grid identity changed: restart this cascade after primary inputs settle.
                this.requiredCascadeMask |= bit;
                this.affectG6CascadeMask |= affectedDebt & bit;
                this.pendingAffectG6CascadeMask &= ~bit;
                this.pendingBrickMasks[cascade] = 0L;
            }
        }
    }

    void requireCascade(
            final GiDirectSourceEpoch expected,
            final int cascade,
            final boolean affectsG6
    ) {
        requireEpoch(expected);
        validateCascade(cascade);
        long bit = 1L << cascade;
        if (this.pendingBrickMasks[cascade] != 0L) {
            // The active sweep already covers this geometry identity. A genuinely new geometry
            // generation rotates the epoch, which converts this in-flight mask back to debt.
            if (affectsG6) this.pendingAffectG6CascadeMask |= bit;
            return;
        }
        this.requiredCascadeMask |= bit;
        if (affectsG6) this.affectG6CascadeMask |= bit;
    }

    void restartNearAfterFailure(GiDirectSourceEpoch expected) {
        requireEpoch(expected);
        // Retry keeps the original queue ages. Discard the partially proven
        // sweep so a second edit cannot turn an uncertain write into a hit.
        this.pendingBrickMasks[0] = 0L;
        this.pendingAffectG6CascadeMask &= ~1L;
        this.geometryIndependent[0] = 0L;
        this.currentGeometryInjections[0] = 0L;
        requireCascade(expected, 0, true);
    }

    boolean canBegin(
            final GiDirectSourceEpoch expected,
            final int cascade,
            final boolean sourceInputsSettled
    ) {
        requireEpoch(expected);
        validateCascade(cascade);
        long bit = 1L << cascade;
        return sourceInputsSettled
                && (this.requiredCascadeMask & bit) != 0L
                && this.pendingBrickMasks[cascade] == 0L;
    }

    boolean begin(final GiDirectSourceEpoch expected, final int cascade) {
        return begin(expected, cascade, false);
    }

    boolean begin(final GiDirectSourceEpoch expected, final int cascade, final boolean live) {
        requireEpoch(expected);
        validateCascade(cascade);
        long bit = 1L << cascade;
        if ((this.requiredCascadeMask & bit) == 0L || this.pendingBrickMasks[cascade] != 0L) {
            throw new IllegalStateException("G3 geometry replay was not ready to begin");
        }
        this.requiredCascadeMask &= ~bit;
        boolean affectsG6 = (this.affectG6CascadeMask & bit) != 0L;
        this.affectG6CascadeMask &= ~bit;
        // canBegin requires all primary stamps to match and no queued or in-flight
        // writes. Swift applies the entire batch's geometry, fences textures and
        // buffers, then injects. Retained successful injections saw every geometry
        // write in their footprint. Frozen validation still replays all 64 bricks.
        long replay = live ? ~(this.geometryIndependent[cascade] | this.currentGeometryInjections[cascade]) : ALL_BRICKS;
        this.pendingBrickMasks[cascade] = replay;
        if (affectsG6 && replay != 0L) this.pendingAffectG6CascadeMask |= bit;
        this.replayQueuedBricks = Math.addExact(this.replayQueuedBricks, Long.bitCount(replay));
        return affectsG6;
    }

    void completeBatch(
            final GiDirectSourceEpoch completedEpoch,
            final int[] brickIds,
            final int count
    ) {
        completeBatch(completedEpoch, brickIds, count, 0);
    }

    void completeBatch(
            final GiDirectSourceEpoch completedEpoch,
            final int[] brickIds,
            final int count,
            final int independentMask
    ) {
        // Without a stamp comparison only the most recent batch can be proven current.
        completeBatch(completedEpoch, brickIds, count, independentMask, -1);
    }

    void completeBatch(
            final GiDirectSourceEpoch completedEpoch,
            final int[] brickIds,
            final int count,
            final int independentMask,
            final int changedGeometryCascades
    ) {
        completeBatch(completedEpoch, brickIds, count, independentMask, changedGeometryCascades, -1L, null);
    }

    void completeBatch(
            GiDirectSourceEpoch completedEpoch, int[] brickIds, int count, int independentMask,
            int changedGeometryCascades, long changedNearGeometry, long @Nullable [] nearReads
    ) {
        Objects.requireNonNull(completedEpoch, "completedEpoch");
        Objects.requireNonNull(brickIds, "brickIds");
        if (count < 0 || count > brickIds.length) {
            throw new IllegalArgumentException("G3 replay completion count is outside its batch");
        }
        if (!completedEpoch.equals(this.epoch)) return;
        int touched = 0;
        for (int index = 0; index < count; index++) {
            int brick = brickIds[index];
            GiDirectSourceLayout.validateBrickId(brick);
            int cascade = GiDirectSourceLayout.cascadeForBrickId(brick);
            int local = brick - cascade * GiDirectSourceLayout.BRICKS_PER_CASCADE;
            if ((changedGeometryCascades & ~touched & (1 << cascade)) != 0) {
                if (cascade == 0 && nearReads != null) {
                    revokeNearReads(changedNearGeometry);
                } else {
                    this.currentGeometryInjections[cascade] = 0L;
                }
                touched |= 1 << cascade;
            }
            long bit = 1L << local;
            if (cascade == 0) this.nearGeometryReads[local] = nearReads == null ? -1L : nearReads[index];
            this.currentGeometryInjections[cascade] |= bit;
            if ((independentMask & (1 << index)) != 0) this.geometryIndependent[cascade] |= bit;
            else this.geometryIndependent[cascade] &= ~bit;
            this.pendingBrickMasks[cascade] &= ~(1L << local);
            if (this.pendingBrickMasks[cascade] == 0L) {
                this.pendingAffectG6CascadeMask &= ~(1L << cascade);
            }
        }
    }

    // Do not assume that a ray in another command buffer observed a
    // blocker before its write completed, even on a single ordered queue.
    void revokeCrossPacketReads(int[] ids, int count, long otherChanges) {
        for (int i = 0; i < count; i++) {
            int id = ids[i];
            if ((this.nearGeometryReads[id] & otherChanges) != 0L) {
                this.currentGeometryInjections[0] &= ~(1L << id);
            }
        }
    }

    private void revokeNearReads(long changedNearGeometry) {
        long previous = this.currentGeometryInjections[0];
        while (previous != 0L) {
            int brick = Long.numberOfTrailingZeros(previous);
            previous &= previous - 1L;
            if ((this.nearGeometryReads[brick] & changedNearGeometry) != 0L) {
                this.currentGeometryInjections[0] &= ~(1L << brick);
            }
        }
    }

    boolean blocksPublication(final int cascade) {
        validateCascade(cascade);
        long bit = 1L << cascade;
        return (this.requiredCascadeMask & bit) != 0L || this.pendingBrickMasks[cascade] != 0L;
    }

    /** A same-command-buffer consumer may use the result after the final replay writes. */
    boolean finishesInBatch(final int cascade, final int[] acceptedBricks, final int count) {
        if ((this.requiredCascadeMask & (1L << cascade)) != 0L) return false;
        long unfinished = this.pendingBrickMasks[cascade];
        int base = cascade * GiDirectSourceLayout.BRICKS_PER_CASCADE;
        for (int index = 0; index < count && unfinished != 0L; index++) {
            int local = acceptedBricks[index] - base;
            if (local >= 0 && local < GiDirectSourceLayout.BRICKS_PER_CASCADE) {
                unfinished &= ~(1L << local);
            }
        }
        return unfinished == 0L;
    }

    boolean hasPending() {
        if (this.requiredCascadeMask != 0L) return true;
        for (long pending : this.pendingBrickMasks) if (pending != 0L) return true;
        return false;
    }

    long pendingBrickMask(final int cascade) {
        validateCascade(cascade);
        return this.pendingBrickMasks[cascade];
    }

    long requiredCascadeMask() { return this.requiredCascadeMask; }
    long replayQueuedBricks() { return this.replayQueuedBricks; }
    long g6AffectedCascadeMask() {
        return this.affectG6CascadeMask | this.pendingAffectG6CascadeMask;
    }

    private void requireEpoch(final GiDirectSourceEpoch expected) {
        Objects.requireNonNull(expected, "expected");
        if (!expected.equals(this.epoch)) {
            throw new IllegalStateException("G3 geometry replay epoch does not match active source epoch");
        }
    }

    private static void validateCascade(final int cascade) {
        if (cascade < 0 || cascade >= GiDirectSourceLayout.CASCADE_COUNT) {
            throw new IllegalArgumentException("G3 geometry replay cascade is outside the field");
        }
    }
}
