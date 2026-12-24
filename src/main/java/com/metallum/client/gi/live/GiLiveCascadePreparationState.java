package com.metallum.client.gi.live;

import java.util.Arrays;

/** Render-thread mirror of the native per-cascade preparation topology. */
final class GiLiveCascadePreparationState {
    private final boolean[] prepared = new boolean[GiLiveLayout.CASCADE_COUNT];

    boolean isPrepared(final int cascade) {
        return this.prepared[cascade];
    }

    boolean requiresPreparation(final int cascade) {
        return !this.prepared[cascade];
    }

    void markAcceptedAdmission(final int cascade) {
        this.prepared[cascade] = true;
    }

    /** Native refinement may retain a prepared cascade already on the destination grid. */
    void markAcceptedPlan(final int cascade, final boolean retainPrepared) {
        this.prepared[cascade] = retainPrepared;
    }

    boolean canRefineResidentPlan(
            final int cascade, final boolean preserveExact, final boolean samePhysicalOrigin
    ) {
        return this.prepared[cascade] && preserveExact && samePhysicalOrigin;
    }

    static boolean pendingScrollAfterCurrentPreparation(
            final boolean scrolling, final boolean completedPreparation
    ) {
        return scrolling && !completedPreparation;
    }

    void markUnprepared(final int cascade) {
        this.prepared[cascade] = false;
    }

    void reset() {
        Arrays.fill(this.prepared, false);
    }

    String debugSnapshot() {
        return Arrays.toString(this.prepared);
    }
}
