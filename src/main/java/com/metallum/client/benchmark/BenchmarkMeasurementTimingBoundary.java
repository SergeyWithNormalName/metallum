package com.metallum.client.benchmark;

/** Keeps native timing closed exactly once, after the final admitted presentation. */
final class BenchmarkMeasurementTimingBoundary {
    private boolean closed;

    void begin() {
        this.closed = false;
    }

    boolean closeAfterPresentedSource(final int presentedFrames, final int requiredFrames) {
        if (this.closed || requiredFrames <= 0 || presentedFrames != requiredFrames) {
            return false;
        }
        this.closed = true;
        return true;
    }

    boolean closeAtMeasurementEnd() {
        if (this.closed) {
            return false;
        }
        this.closed = true;
        return true;
    }

    boolean isClosed() {
        return this.closed;
    }
}
