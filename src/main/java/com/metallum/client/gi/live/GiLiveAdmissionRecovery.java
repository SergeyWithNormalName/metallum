package com.metallum.client.gi.live;

/** Typed reasons for a fresh zero-covered rebuild; admission codes are separate from NSError. */
final class GiLiveAdmissionRecovery {
    static final int PREPARATION_STATE = 1;
    static final int DOUBLE_REMAP = 2;
    static final int SCROLL_ALIGNMENT = 3;
    static final int SCROLL_RANGE = 4;
    static final int RETAINED_ORIGIN = 5;
    static final int COMPUTE_ENCODER = 6;
    static final int REMAP_LAYOUT = 7;
    static final int RESIDENT_PLAN = 8;
    static final int CAPTURED_BASIS = 9;

    private GiLiveAdmissionRecovery() { }

    static boolean canRebuild(
            final int status, final int domain, final int reason,
            final int recoveryKind, final boolean buildInFlight
    ) {
        return status == GiLiveLayout.STATUS_REJECTED
                && domain == GiLiveLayout.ERROR_DOMAIN_ADMISSION
                && recoveryKind == GiLiveLayout.ERROR_RECOVERY_ADMISSION_REBUILD
                && reason >= PREPARATION_STATE && reason <= CAPTURED_BASIS
                && reason != REMAP_LAYOUT && !buildInFlight;
    }

    static String reasonName(final int domain, final int reason) {
        if (domain != GiLiveLayout.ERROR_DOMAIN_ADMISSION) return "unclassified";
        return switch (reason) {
            case PREPARATION_STATE -> "preparation_state";
            case DOUBLE_REMAP -> "double_remap";
            case SCROLL_ALIGNMENT -> "scroll_alignment";
            case SCROLL_RANGE -> "scroll_range";
            case RETAINED_ORIGIN -> "retained_origin";
            case COMPUTE_ENCODER -> "compute_encoder";
            case REMAP_LAYOUT -> "remap_layout";
            case RESIDENT_PLAN -> "resident_plan";
            case CAPTURED_BASIS -> "captured_basis";
            default -> "unclassified";
        };
    }

    static boolean canRebuildCompletedScroll(
            final int domain, final int recoveryKind,
            final boolean exactCurrentFailure, final boolean buildInFlight
    ) {
        return exactCurrentFailure && !buildInFlight
                && domain == GiLiveLayout.ERROR_DOMAIN_METAL_COMMAND_BUFFER
                && (recoveryKind == GiLiveLayout.ERROR_RECOVERY_TIMEOUT
                    || recoveryKind == GiLiveLayout.ERROR_RECOVERY_OUT_OF_MEMORY);
    }
}
