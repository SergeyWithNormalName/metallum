package com.metallum.client.metal.render;

import com.metallum.client.metal.render.mtl.MTLCommandBuffer;

/** Render-thread source admission; never a GPU completion or generated-frame counter. */
public enum SourcePresentationDisposition {
    NOT_ATTEMPTED, SOURCE_SUBMITTED, STALE_GENERATION, NO_DRAWABLE,
    ENCODE_FAILED, FI_PUBLICATION_REJECTED, FI_QUEUE_BUSY, INCOMPATIBLE_UI;

    static SourcePresentationDisposition classify(
            final MTLCommandBuffer.PresentResult result,
            final boolean interpolationPrepared,
            final FrameInterpolationCommitBoundary.Status published
    ) {
        if (result == null) return NOT_ATTEMPTED;
        return switch (result) {
            case STALE_GENERATION -> STALE_GENERATION;
            case NO_DRAWABLE -> NO_DRAWABLE;
            case INCOMPATIBLE_UI -> INCOMPATIBLE_UI;
            case FAILED -> ENCODE_FAILED;
            case INTERPOLATION_QUEUE_BUSY -> FI_QUEUE_BUSY;
            case PRESENTED -> interpolationPrepared && !published.prepared()
                    ? FI_PUBLICATION_REJECTED : SOURCE_SUBMITTED;
        };
    }
}
