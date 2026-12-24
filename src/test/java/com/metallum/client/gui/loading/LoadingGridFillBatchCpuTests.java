package com.metallum.client.gui.loading;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** Standalone CPU oracle; intentionally has no game, renderer, or GPU dependency. */
public final class LoadingGridFillBatchCpuTests {
    private static final int BACKGROUND = 0xFF101010;
    private static final int[] COLORS = {0xFF234567, 0xFFAA3355, 0xFF33AA66, 0xFFFFCC22};

    public static void main(final String[] args) {
        homogeneousGridMatchesAndReducesCalls();
        checkerboardGridMatchesWithoutMerging();
        randomGridMatches();
        clippedEdgeGridMatches();
        spacedCellsNeverFillTheirGaps();
        translucentCellsNeverMerge();
        stateIdentityStopsMerging();
        mergedRunsStayInSubmissionOrder();
        nestedCallsPreserveSubmissionOrder();
        earlyReturnFlushesPendingFill();
        stateDoesNotCrossFramesOrExceptionalExit();
        System.out.println("LoadingGridFillBatchCpuTests: PASS");
    }

    private static void homogeneousGridMatchesAndReducesCalls() {
        final Result result = runGrid("homogeneous", 5, 5, 2, 0, -2, -1,
                (x, y) -> COLORS[0], true, 14, 12);
        require(result.sourceCalls == 25, "homogeneous source cell count");
        require(result.submissions == 5, "homogeneous vertical run submissions");
        require(result.savedCalls() == 20, "homogeneous coalesced calls");
    }

    private static void checkerboardGridMatchesWithoutMerging() {
        final Result result = runGrid("checkerboard", 7, 7, 2, 0, 1, 2,
                (x, y) -> COLORS[(x + y) & 1], true, 19, 19);
        require(result.submissions == 49, "checkerboard must not merge");
        require(result.savedCalls() == 0, "checkerboard merged cells");
    }

    private static void randomGridMatches() {
        final Random random = new Random(0x5EEDC0DEL);
        final int[][] cells = new int[11][11];
        for (int x = 0; x < cells.length; x++) {
            for (int y = 0; y < cells[x].length; y++) {
                cells[x][y] = COLORS[random.nextInt(COLORS.length)];
            }
        }
        final Result result = runGrid("random-seed-5eedc0de", cells.length, cells[0].length,
                3, 0, -4, 2, (x, y) -> cells[x][y], true, 31, 31);
        require(result.sourceCalls == 121, "random source cell count");
        require(result.submissions == 90, "random vertical run count");
    }

    private static void clippedEdgeGridMatches() {
        final int width = 9;
        final int height = 9;
        final Result result = runGrid("clipped-edges", width, height, 2, 0, -3, -2, (x, y) -> {
            if (x == 0 || x == width - 1 || y == 0 || y == height - 1) {
                return COLORS[3];
            }
            return COLORS[2];
        }, true, 13, 13);
        require(result.sourceCalls == width * height, "edge source cell count");
        require(result.submissions == 23, "edge vertical run count");
    }

    private static void spacedCellsNeverFillTheirGaps() {
        final Result result = runGrid("one-pixel-gaps", 5, 5, 2, 1, 1, 1,
                (x, y) -> COLORS[0], false, 22, 22);
        require(result.submissions == 25, "spaced cells were merged");
        require(result.savedCalls() == 0, "spaced cells counted as merged");
    }

    private static void stateIdentityStopsMerging() {
        final List<Rect> submitted = new ArrayList<>();
        final LoadingGridFillBatch batch = newBatch(submitted);
        final Object firstState = new Object();
        final Object secondState = new Object();
        require(batch.beginFrame(true), "top-level grid did not claim frame");
        batch.submit(firstState, 0, 0, 2, 2, COLORS[0]);
        batch.submit(secondState, 0, 2, 2, 4, COLORS[0]);
        batch.endFrame();
        require(submitted.size() == 2, "different graphics state identities were merged");
        System.out.println("case=state-boundary cells=2 submissions=" + submitted.size() + " saved=0");
    }

    private static void translucentCellsNeverMerge() {
        final List<Rect> submitted = new ArrayList<>();
        final LoadingGridFillBatch batch = newBatch(submitted);
        final Object sameGraphicsState = new Object();
        final int translucent = 0x80234567;
        require(batch.beginFrame(true), "top-level grid did not claim frame");
        batch.submit(sameGraphicsState, 0, 0, 2, 2, translucent);
        batch.submit(sameGraphicsState, 0, 2, 2, 4, translucent);
        batch.endFrame();
        require(submitted.size() == 2, "translucent rectangles were merged");
        System.out.println("case=translucent cells=2 submissions=2 saved=0");
    }

    private static void mergedRunsStayInSubmissionOrder() {
        final List<Rect> source = new ArrayList<>();
        final List<Rect> submitted = new ArrayList<>();
        final Object sameGraphicsState = new Object();
        source.add(new Rect(sameGraphicsState, 0, 0, 2, 2, COLORS[0]));
        source.add(new Rect(sameGraphicsState, 0, 2, 2, 4, COLORS[0]));
        source.add(new Rect(sameGraphicsState, 1, 1, 3, 3, COLORS[1]));

        final LoadingGridFillBatch batch = newBatch(submitted);
        require(batch.beginFrame(true), "top-level grid did not claim frame");
        for (Rect rectangle : source) {
            batch.submit(rectangle.context, rectangle.left, rectangle.top,
                    rectangle.right, rectangle.bottom, rectangle.color);
        }
        batch.endFrame();
        require(submitted.size() == 2, "merged run was not emitted as one ordered submission");
        require(submitted.get(0).color == COLORS[0] && submitted.get(0).top == 0
                && submitted.get(0).bottom == 4, "merged run was emitted after a later fill");
        require(submitted.get(1).color == COLORS[1], "overlapping later fill changed order");
        require(equalPixels(raster(source, 4, 4, 0, 0, 4, 4),
                raster(submitted, 4, 4, 0, 0, 4, 4)), "submission order changed overlap color");
        System.out.println("case=overlapping-order cells=3 submissions=2 saved=1");
    }

    private static void nestedCallsPreserveSubmissionOrder() {
        final List<Rect> source = new ArrayList<>();
        final List<Rect> submitted = new ArrayList<>();
        final Object graphicsState = new Object();
        source.add(new Rect(graphicsState, 0, 0, 2, 2, COLORS[0]));
        source.add(new Rect(graphicsState, 8, 0, 10, 2, COLORS[1]));
        source.add(new Rect(graphicsState, 0, 2, 2, 4, COLORS[0]));

        final LoadingGridFillBatch batch = newBatch(submitted);
        require(batch.beginFrame(true), "outer frame did not claim ownership");
        final Rect outerBeforeNested = source.get(0);
        batch.submit(outerBeforeNested.context, outerBeforeNested.left, outerBeforeNested.top,
                outerBeforeNested.right, outerBeforeNested.bottom, outerBeforeNested.color);

        final boolean ownsNestedFrame = batch.beginFrame(true);
        require(!ownsNestedFrame, "nested frame claimed outer ownership");
        final Rect nested = source.get(1);
        batch.submit(nested.context, nested.left, nested.top, nested.right, nested.bottom, nested.color);
        final Rect outerAfterNested = source.get(2);
        batch.submit(outerAfterNested.context, outerAfterNested.left, outerAfterNested.top,
                outerAfterNested.right, outerAfterNested.bottom, outerAfterNested.color);
        batch.endFrame();

        require(submitted.equals(source), "nested call changed fill order or leaked its state");
        System.out.println("case=nested-order cells=3 submissions=3 saved=0");
    }

    private static void stateDoesNotCrossFramesOrExceptionalExit() {
        final List<Rect> submitted = new ArrayList<>();
        final LoadingGridFillBatch batch = newBatch(submitted);
        final Object graphicsState = new Object();

        require(batch.beginFrame(true), "first frame did not claim ownership");
        batch.submit(graphicsState, 0, 0, 2, 2, COLORS[0]);
        batch.endFrame();

        require(batch.beginFrame(true), "second frame did not claim ownership");
        batch.submit(graphicsState, 0, 2, 2, 4, COLORS[0]);
        batch.endFrame();
        require(submitted.size() == 2, "pending fill crossed a completed frame");

        require(batch.beginFrame(true), "exception frame did not claim ownership");
        try {
            try {
                batch.submit(graphicsState, 0, 4, 2, 6, COLORS[0]);
                throw new ExpectedExtractionFailure();
            } finally {
                batch.endFrame();
            }
        } catch (ExpectedExtractionFailure expected) {
            // The wrapper's finally flushed before the simulated extraction failure escaped.
        }
        require(batch.beginFrame(true), "call after exception inherited frame state");
        batch.submit(graphicsState, 0, 6, 2, 8, COLORS[0]);
        batch.endFrame();

        require(submitted.size() == 4, "exceptional exit left a pending fill behind");
        System.out.println("case=frame-lifecycle calls=4 submissions=4 state-reset=true");
    }

    private static void earlyReturnFlushesPendingFill() {
        final List<Rect> submitted = new ArrayList<>();
        final LoadingGridFillBatch batch = newBatch(submitted);
        final Object graphicsState = new Object();
        runWrappedEarlyReturn(batch, graphicsState);
        require(submitted.size() == 1, "normal early return skipped the final flush");
        require(batch.beginFrame(true), "call after early return inherited frame state");
        batch.endFrame();
        System.out.println("case=early-return calls=1 submissions=1 state-reset=true");
    }

    private static void runWrappedEarlyReturn(
            final LoadingGridFillBatch batch,
            final Object graphicsState
    ) {
        require(batch.beginFrame(true), "early-return frame did not claim ownership");
        try {
            batch.submit(graphicsState, 0, 0, 2, 2, COLORS[0]);
            return;
        } finally {
            batch.endFrame();
        }
    }

    private static Result runGrid(
            final String name,
            final int columns,
            final int rows,
            final int cellExtent,
            final int spacing,
            final int originX,
            final int originY,
            final ColorAt colorAt,
            final boolean cellsTouch,
            final int viewportWidth,
            final int viewportHeight
    ) {
        final List<Rect> sourceCells = new ArrayList<>(columns * rows);
        final Object sameGraphicsState = new Object();
        for (int x = 0; x < columns; x++) {
            for (int y = 0; y < rows; y++) {
                final int left = originX + x * (cellExtent + spacing);
                final int top = originY + y * (cellExtent + spacing);
                sourceCells.add(new Rect(sameGraphicsState, left, top,
                        left + cellExtent, top + cellExtent, colorAt.color(x, y)));
            }
        }

        final List<Rect> submitted = new ArrayList<>(columns * rows);
        final LoadingGridFillBatch batch = newBatch(submitted);
        require(batch.beginFrame(cellsTouch), name + " did not claim frame");
        for (Rect cell : sourceCells) {
            batch.submit(cell.context, cell.left, cell.top, cell.right, cell.bottom, cell.color);
        }
        batch.endFrame();

        require(equalPixels(raster(sourceCells, viewportWidth, viewportHeight,
                        0, 0, viewportWidth, viewportHeight),
                raster(submitted, viewportWidth, viewportHeight,
                        0, 0, viewportWidth, viewportHeight)), name + " raster/color mismatch");

        final Result result = new Result(sourceCells.size(), submitted.size());
        System.out.println("case=" + name
                + " cells=" + result.sourceCalls
                + " submissions=" + result.submissions
                + " saved=" + result.savedCalls());
        return result;
    }

    private static LoadingGridFillBatch newBatch(final List<Rect> output) {
        return new LoadingGridFillBatch((context, left, top, right, bottom, color) ->
                output.add(new Rect(context, left, top, right, bottom, color)));
    }

    private static int[][] raster(
            final List<Rect> rectangles,
            final int width,
            final int height,
            final int clipLeft,
            final int clipTop,
            final int clipRight,
            final int clipBottom
    ) {
        final int[][] pixels = new int[height][width];
        for (int y = 0; y < height; y++) {
            java.util.Arrays.fill(pixels[y], BACKGROUND);
        }
        for (Rect rectangle : rectangles) {
            final int left = Math.max(clipLeft, rectangle.left);
            final int top = Math.max(clipTop, rectangle.top);
            final int right = Math.min(clipRight, rectangle.right);
            final int bottom = Math.min(clipBottom, rectangle.bottom);
            for (int y = top; y < bottom; y++) {
                for (int x = left; x < right; x++) {
                    pixels[y][x] = rectangle.color;
                }
            }
        }
        return pixels;
    }

    private static boolean equalPixels(final int[][] a, final int[][] b) {
        if (a.length != b.length) {
            return false;
        }
        for (int y = 0; y < a.length; y++) {
            if (!java.util.Arrays.equals(a[y], b[y])) {
                return false;
            }
        }
        return true;
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    @FunctionalInterface
    private interface ColorAt {
        int color(int x, int y);
    }

    private record Rect(Object context, int left, int top, int right, int bottom, int color) {}

    private record Result(int sourceCalls, int submissions) {
        private int savedCalls() {
            return sourceCalls - submissions;
        }
    }

    private static final class ExpectedExtractionFailure extends RuntimeException {}
}
