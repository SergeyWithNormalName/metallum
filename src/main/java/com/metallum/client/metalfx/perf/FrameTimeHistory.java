package com.metallum.client.metalfx.perf;

/**
 * Fixed-capacity ring buffer of frame-time samples (milliseconds) with an
 * exponential moving average for flicker-free display.
 *
 * <p>Allocation-free after construction. Not thread-safe: every producer and
 * consumer of the performance overlay runs on the render thread.</p>
 */
public final class FrameTimeHistory {
    private final float[] samples;
    private final float smoothingAlpha;
    private int head;
    private int count;
    private float smoothed;
    private boolean hasSmoothed;

    /**
     * @param capacity       number of retained samples (the sparkline window)
     * @param smoothingAlpha EMA weight of a new sample in {@code (0, 1]}
     */
    public FrameTimeHistory(final int capacity, final float smoothingAlpha) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be positive");
        }
        if (!(smoothingAlpha > 0.0f && smoothingAlpha <= 1.0f)) {
            throw new IllegalArgumentException("smoothingAlpha must be in (0, 1]");
        }
        this.samples = new float[capacity];
        this.smoothingAlpha = smoothingAlpha;
    }

    /** Adds one sample; non-finite or negative values are ignored. */
    public void add(final float milliseconds) {
        if (!Float.isFinite(milliseconds) || milliseconds < 0.0f) {
            return;
        }
        this.samples[this.head] = milliseconds;
        this.head = (this.head + 1) % this.samples.length;
        if (this.count < this.samples.length) {
            this.count++;
        }
        if (this.hasSmoothed) {
            this.smoothed += this.smoothingAlpha * (milliseconds - this.smoothed);
        } else {
            this.smoothed = milliseconds;
            this.hasSmoothed = true;
        }
    }

    public void clear() {
        this.head = 0;
        this.count = 0;
        this.smoothed = 0.0f;
        this.hasSmoothed = false;
    }

    public int capacity() {
        return this.samples.length;
    }

    public int size() {
        return this.count;
    }

    public boolean isEmpty() {
        return this.count == 0;
    }

    /** EMA-smoothed value, or zero when no sample has been recorded. */
    public float smoothed() {
        return this.smoothed;
    }

    /** Most recent raw sample, or zero when empty. */
    public float latest() {
        return this.count == 0 ? 0.0f : this.sampleAgo(0);
    }

    /**
     * Returns the sample recorded {@code age} samples ago; {@code 0} is the
     * newest. Callers must keep {@code age < size()}.
     */
    public float sampleAgo(final int age) {
        if (age < 0 || age >= this.count) {
            throw new IndexOutOfBoundsException("age " + age + " outside [0, " + this.count + ")");
        }
        int index = this.head - 1 - age;
        if (index < 0) {
            index += this.samples.length;
        }
        return this.samples[index];
    }

    public float average() {
        if (this.count == 0) {
            return 0.0f;
        }
        double sum = 0.0;
        for (int i = 0; i < this.count; i++) {
            sum += this.samples[i];
        }
        return (float) (sum / this.count);
    }

    public float max() {
        float max = 0.0f;
        for (int i = 0; i < this.count; i++) {
            max = Math.max(max, this.samples[i]);
        }
        return max;
    }

    public float min() {
        if (this.count == 0) {
            return 0.0f;
        }
        float min = Float.MAX_VALUE;
        for (int i = 0; i < this.count; i++) {
            min = Math.min(min, this.samples[i]);
        }
        return min;
    }
}
