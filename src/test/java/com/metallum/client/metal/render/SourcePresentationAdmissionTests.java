package com.metallum.client.metal.render;

import com.metallum.client.metal.render.mtl.MTLCommandBuffer.PresentResult;

/** CPU contract: source admission is independent from generated/display callbacks. */
public final class SourcePresentationAdmissionTests {
    public static void main(final String[] args) {
        int combinations = 0;
        for (PresentResult result : PresentResult.values()) {
            for (boolean prepared : new boolean[] {false, true}) {
                for (FrameInterpolationCommitBoundary.Status publication
                        : FrameInterpolationCommitBoundary.Status.values()) {
                    boolean admitted = result == PresentResult.PRESENTED
                            && (!prepared || publication == FrameInterpolationCommitBoundary.Status.PREPARED);
                    SourcePresentationDisposition actual = SourcePresentationDisposition.classify(
                            result, prepared, publication);
                    if ((actual == SourcePresentationDisposition.SOURCE_SUBMITTED) != admitted) {
                        throw new AssertionError(result + " prepared=" + prepared + " publication=" + publication);
                    }
                    if (prepared && result == PresentResult.PRESENTED && !publication.prepared()
                            && actual != SourcePresentationDisposition.FI_PUBLICATION_REJECTED) {
                        throw new AssertionError("rejected FI publication was not retained in the census");
                    }
                    combinations++;
                }
            }
        }
        if (SourcePresentationDisposition.classify(null, false,
                FrameInterpolationCommitBoundary.Status.BYPASS_DISABLED)
                != SourcePresentationDisposition.NOT_ATTEMPTED) {
            throw new AssertionError("missing surface disposition must fail closed");
        }
        if (SourcePresentationDisposition.classify(PresentResult.INCOMPATIBLE_UI, false,
                FrameInterpolationCommitBoundary.Status.BYPASS_DISABLED)
                != SourcePresentationDisposition.INCOMPATIBLE_UI) {
            throw new AssertionError("incompatible UI must be distinguishable from no drawable");
        }
        System.out.println("Source presentation admission contracts passed: " + combinations);
    }
}
