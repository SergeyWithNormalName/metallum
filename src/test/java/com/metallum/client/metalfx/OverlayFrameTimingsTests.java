package com.metallum.client.metalfx;

/** Independent chronology, missing-data and unit tests; no Minecraft/native dependency. */
public final class OverlayFrameTimingsTests {
    private OverlayFrameTimingsTests() { }

    public static void main(final String[] args) {
        run();
        System.out.println("OVERLAY_FRAME_TIMINGS PASS wrap/units/missing/stale/reset/spikes");
    }

    static void run() {
        OverlayFrameTimings history = new OverlayFrameTimings();
        require(history.size() == 0, "empty history");
        require(Float.isNaN(history.latestCpuMs()), "no fabricated first CPU sample");
        require(Float.isNaN(history.latestGpuMs(1L)), "no fabricated GPU sample");
        long now = 10_000_000_000L;
        history.completedGpuSeconds(0.0075, now);
        history.frame(now);
        require(Float.isNaN(history.milliseconds(false, 0)), "first frame has no interval");
        close(history.milliseconds(true, 0), 7.5f, "native seconds become milliseconds");
        now += 25_000_000L;
        history.frame(now);
        close(history.latestCpuMs(), 25.0f, "wall interval includes a delayed frame");
        require(Float.isNaN(history.milliseconds(true, 0)), "missing completion is graph gap");
        close(history.latestGpuMs(now), 7.5f, "recent display sample remains labeled briefly");
        require(Float.isNaN(history.latestGpuMs(11_000_000_001L)), "stale sample is unavailable");

        for (double bad : new double[]{0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY, Double.MAX_VALUE}) {
            history.completedGpuSeconds(bad, now);
        }
        now += 1_000_000L;
        history.frame(now);
        require(Float.isNaN(history.milliseconds(true, 0)), "invalid completion cannot fill a gap");
        int before = history.size();
        history.frame(now);
        history.frame(now - 1L);
        require(history.size() == before, "duplicate/backward observation cannot add a frame");

        history.reset();
        now = 20_000_000_000L;
        history.frame(now);
        for (int i = 1; i <= 3 * OverlayFrameTimings.CAPACITY; i++) {
            now += i * 1_000_000L;
            if (i % 2 == 0) history.completedGpuSeconds(i / 1000.0, now);
            history.frame(now);
        }
        require(history.size() == OverlayFrameTimings.CAPACITY, "history stays bounded after wraps");
        for (int age = 0; age < history.size(); age++) {
            int expected = 3 * OverlayFrameTimings.CAPACITY - age;
            close(history.milliseconds(false, age), expected, "chronology survives wrap");
            if (expected % 2 == 0) close(history.milliseconds(true, age), expected, "GPU chronology");
            else require(Float.isNaN(history.milliseconds(true, age)), "missing samples survive wrap");
        }
        require(Float.isNaN(history.milliseconds(false, history.size())), "discarded sample is unavailable");
        require(OverlayFrameTimings.barHeight(1000.0f, 18) == 18, "spike cannot draw outside graph");
        require(OverlayFrameTimings.barHeight(Float.NaN, 18) == 0, "missing sample has no bar");
        require(OverlayFrameTimings.barHeight(0.0f, 18) == 0, "no zero-time bar");
        require(OverlayFrameTimings.barHeight(1.0f, 0) == 0, "collapsed graph draws no bar");
        require(OverlayFrameTimings.barHeight(OverlayFrameTimings.GRAPH_BUDGET_MS, 18) == 9,
                "60FPS budget line is at half of 30FPS scale");
        history.gpuUnavailable();
        require(Float.isNaN(history.latestGpuMs(now)), "failed native telemetry clears display sample");
        history.reset();
        require(history.size() == 0 && Float.isNaN(history.latestCpuMs())
                && Float.isNaN(history.latestGpuMs(now)), "toggle/world reset retains no stale labels");
    }

    private static void close(final float actual, final float expected, final String message) {
        require(Float.isFinite(actual) && Math.abs(actual - expected) < 0.001f, message);
    }

    private static void require(final boolean valid, final String message) {
        if (!valid) throw new AssertionError(message);
    }
}
