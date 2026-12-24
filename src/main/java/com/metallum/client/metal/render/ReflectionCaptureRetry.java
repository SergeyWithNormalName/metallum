package com.metallum.client.metal.render;

/** Render-thread retry budget, advanced only by eligible frames. */
final class ReflectionCaptureRetry {
    private static final int MAX_FAILURES = 3;
    private Object device;
    private int width;
    private int height;
    private int mode;
    private int failures;
    private int framesToSkip;

    void updateContext(Object device, int width, int height, int mode) {
        if (this.device == device && this.width == width && this.height == height && this.mode == mode) return;
        this.device = device;
        this.width = width;
        this.height = height;
        this.mode = mode;
        succeeded();
    }

    boolean canAttempt() {
        if (exhausted()) return false;
        if (framesToSkip == 0) return true;
        framesToSkip--;
        return false;
    }

    boolean exhausted() {
        return failures >= MAX_FAILURES;
    }

    void failed() {
        failures++;
        framesToSkip = failures == 1 ? 30 : 120;
    }

    void succeeded() {
        failures = 0;
        framesToSkip = 0;
    }

    void reset() {
        device = null;
        succeeded();
    }

    String status() {
        return exhausted() ? "retry budget exhausted" : "retry after " + framesToSkip + " eligible frames";
    }
}
