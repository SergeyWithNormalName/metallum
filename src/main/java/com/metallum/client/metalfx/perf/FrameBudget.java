package com.metallum.client.metalfx.perf;

/** Frame-time budget grades and their colours for the performance overlay. */
public final class FrameBudget {
    /** 60 FPS frame budget. */
    public static final float BUDGET_60_MS = 1000.0f / 60.0f;
    /** 30 FPS frame budget. */
    public static final float BUDGET_30_MS = 1000.0f / 30.0f;

    public static final int COLOR_GOOD = 0xFF5BE37D;
    public static final int COLOR_WARN = 0xFFFFC94A;
    public static final int COLOR_BAD = 0xFFFF5C5C;
    public static final int COLOR_UNKNOWN = 0xFF8A8F98;

    public enum Grade {
        GOOD,
        WARN,
        BAD,
        UNKNOWN;

        public int color() {
            return switch (this) {
                case GOOD -> COLOR_GOOD;
                case WARN -> COLOR_WARN;
                case BAD -> COLOR_BAD;
                case UNKNOWN -> COLOR_UNKNOWN;
            };
        }
    }

    private FrameBudget() {
    }

    /** Green within 60 FPS budget, yellow within 30 FPS budget, red above. */
    public static Grade grade(final float milliseconds) {
        if (!Float.isFinite(milliseconds) || milliseconds <= 0.0f) {
            return Grade.UNKNOWN;
        }
        if (milliseconds <= BUDGET_60_MS) {
            return Grade.GOOD;
        }
        if (milliseconds <= BUDGET_30_MS) {
            return Grade.WARN;
        }
        return Grade.BAD;
    }

    public static int color(final float milliseconds) {
        return grade(milliseconds).color();
    }

    /**
     * Width in pixels of a bar for {@code milliseconds} on a scale where
     * {@code fullScaleMs} fills {@code barWidth}; clamped to {@code [0, barWidth]}.
     */
    public static int barFill(final float milliseconds, final float fullScaleMs, final int barWidth) {
        if (!Float.isFinite(milliseconds) || milliseconds <= 0.0f || fullScaleMs <= 0.0f || barWidth <= 0) {
            return 0;
        }
        int fill = Math.round(milliseconds / fullScaleMs * barWidth);
        return Math.clamp(fill, 0, barWidth);
    }

    /** Converts a frame interval to frames per second; zero when unknown. */
    public static int fps(final float frameMs) {
        if (!Float.isFinite(frameMs) || frameMs <= 0.0f) {
            return 0;
        }
        return Math.round(1000.0f / frameMs);
    }
}
