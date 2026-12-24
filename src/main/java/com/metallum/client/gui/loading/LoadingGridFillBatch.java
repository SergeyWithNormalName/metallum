package com.metallum.client.gui.loading;

/**
 * Coalesces only consecutive, vertically touching, opaque GUI fills. The caller
 * must also guarantee that the fills share their graphics state and that no
 * other draw operation occurs between them.
 */
public final class LoadingGridFillBatch {
    @FunctionalInterface
    public interface FillSink {
        void fill(Object context, int left, int top, int right, int bottom, int color);
    }

    private final FillSink sink;

    private boolean frameActive;
    private boolean batchingAllowed;
    private boolean hasPending;
    private Object pendingContext;
    private int pendingLeft;
    private int pendingTop;
    private int pendingRight;
    private int pendingBottom;
    private int pendingColor;

    public LoadingGridFillBatch(final FillSink sink) {
        if (sink == null) {
            throw new IllegalArgumentException("sink must not be null");
        }
        this.sink = sink;
    }

    /**
     * Starts one grid extraction and returns true only to its outermost wrapper.
     * Cells must touch; spaced cells leave gaps and cannot be coalesced.
     */
    public boolean beginFrame(final boolean cellsTouch) {
        if (frameActive) {
            // Keep nested GUI work in order and disable batching for the rest of
            // the parent extraction, around the nested draw operation.
            flushPending();
            batchingAllowed = false;
            return false;
        }
        frameActive = true;
        batchingAllowed = cellsTouch;
        return true;
    }

    public void submit(
            final Object context,
            final int left,
            final int top,
            final int right,
            final int bottom,
            final int color
    ) {
        if (!frameActive || !batchingAllowed || !opaque(color) || right <= left || bottom <= top) {
            flushPending();
            emit(context, left, top, right, bottom, color);
            return;
        }

        if (canAppend(context, left, top, right, bottom, color)) {
            pendingBottom = bottom;
            return;
        }

        flushPending();
        pendingContext = context;
        pendingLeft = left;
        pendingTop = top;
        pendingRight = right;
        pendingBottom = bottom;
        pendingColor = color;
        hasPending = true;
    }

    /** Flushes and resets the outermost frame, including on early return or exception. */
    public void endFrame() {
        if (!frameActive) {
            return;
        }
        try {
            flushPending();
        } finally {
            frameActive = false;
            batchingAllowed = false;
        }
    }

    private boolean canAppend(
            final Object context,
            final int left,
            final int top,
            final int right,
            final int bottom,
            final int color
    ) {
        return hasPending
                && pendingContext == context
                && pendingLeft == left
                && pendingRight == right
                && pendingBottom == top
                && pendingColor == color
                && pendingBottom > pendingTop
                && bottom > top;
    }

    private void flushPending() {
        if (!hasPending) {
            return;
        }
        final Object context = pendingContext;
        final int left = pendingLeft;
        final int top = pendingTop;
        final int right = pendingRight;
        final int bottom = pendingBottom;
        final int color = pendingColor;
        clearPending();
        emit(context, left, top, right, bottom, color);
    }

    private void emit(
            final Object context,
            final int left,
            final int top,
            final int right,
            final int bottom,
            final int color
    ) {
        sink.fill(context, left, top, right, bottom, color);
    }

    private void clearPending() {
        hasPending = false;
        pendingContext = null;
    }

    private static boolean opaque(final int color) {
        return (color >>> 24) == 0xFF;
    }
}
