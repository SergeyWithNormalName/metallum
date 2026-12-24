package com.metallum.client.metalfx;

import java.util.Arrays;

/** Fixed render-thread history. CPU samples are active render-thread CPU time. */
final class OverlayFrameTimings {
    static final int CAPACITY = 120;
    static final long GPU_STALE_NANOS = 1_000_000_000L;
    static final float GRAPH_MAX_MS = 1000.0f / 30.0f;
    static final float GRAPH_BUDGET_MS = 1000.0f / 60.0f;

    private final float[] cpu = new float[CAPACITY];
    private final float[] gpu = new float[CAPACITY];
    private int next;
    private int size;
    private long previousFrameNanos;
    private long lastGpuNanos;
    private float pendingGpuMs = Float.NaN;
    private float lastCpuMs = Float.NaN;
    private float lastGpuMs = Float.NaN;

    OverlayFrameTimings() {
        reset();
    }

    void reset() {
        Arrays.fill(cpu, Float.NaN);
        Arrays.fill(gpu, Float.NaN);
        next = size = 0;
        previousFrameNanos = lastGpuNanos = 0L;
        pendingGpuMs = lastCpuMs = lastGpuMs = Float.NaN;
    }

    /** Called from the existing single native consumer; zero means no fresh completion. */
    void completedGpuSeconds(final double seconds, final long nowNanos) {
        if (!Double.isFinite(seconds) || seconds <= 0.0 || nowNanos <= 0L) return;
        float milliseconds = (float) (seconds * 1000.0);
        if (!Float.isFinite(milliseconds) || milliseconds <= 0.0f) return;
        pendingGpuMs = lastGpuMs = milliseconds;
        lastGpuNanos = nowNanos;
    }

    void gpuUnavailable() {
        pendingGpuMs = lastGpuMs = Float.NaN;
        lastGpuNanos = 0L;
    }

    void frame(final long nowNanos) {
        if (nowNanos <= 0L) return;
        if (previousFrameNanos != 0L && nowNanos <= previousFrameNanos) return;
        lastCpuMs = previousFrameNanos == 0L
                ? Float.NaN : (nowNanos - previousFrameNanos) / 1_000_000.0f;
        previousFrameNanos = nowNanos;
        cpu[next] = lastCpuMs;
        gpu[next] = pendingGpuMs; // Missing completions are gaps, never repeated samples.
        pendingGpuMs = Float.NaN;
        next = (next + 1) % CAPACITY;
        size = Math.min(size + 1, CAPACITY);
    }

    int size() { return size; }
    float latestCpuMs() { return lastCpuMs; }

    float latestGpuMs(final long nowNanos) {
        return lastGpuNanos != 0L && nowNanos >= lastGpuNanos
                && nowNanos - lastGpuNanos <= GPU_STALE_NANOS
                ? lastGpuMs : Float.NaN;
    }

    /** age=0 is the most recent HUD frame, age=size-1 is the oldest. */
    float milliseconds(final boolean gpuSeries, final int age) {
        if (age < 0 || age >= size) return Float.NaN;
        int index = (next - 1 - age + CAPACITY) % CAPACITY;
        return (gpuSeries ? gpu : cpu)[index];
    }

    static int barHeight(final float milliseconds, final int height) {
        if (!Float.isFinite(milliseconds) || milliseconds <= 0.0f || height <= 0) return 0;
        return Math.max(1, Math.min(height, Math.round(milliseconds / GRAPH_MAX_MS * height)));
    }
}
