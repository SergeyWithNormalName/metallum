package com.metallum.client.renderer.style;

import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.world.level.material.FogType;

import java.lang.ref.WeakReference;

/** Render-thread state. Only a NONE/WATER transition starts interpolation. */
public final class WaterFogTransition {
    private static final double TAU_SECONDS = 0.11;
    // Snap residual to the live target after eleven time constants.
    private static final long SNAP_NANOS = 1_210_000_000L;
    private static final long MAX_STEP_NANOS = 1_000_000_000L;
    private final float[] previous = new float[10];
    // FogRenderer outlives the level, and setupFog need not run again after disconnect.
    private WeakReference<Object> world;
    private FogType medium;
    private long lastNanos;
    private long transitionNanos;
    private boolean active;
    private boolean distantRange;

    /** Only the canonical built-in style ID is a strict vanilla fog identity. */
    public static boolean isBuiltInVanillaStyle(final String styleId) {
        return VisualStyle.VANILLA.styleId().equals(styleId);
    }

    public void reset() { world = null; medium = null; active = false; }

    public void apply(FogData fog, FogType current, Object currentWorld, boolean blocked, long nowNanos) {
        if (fog == null || fog.color == null || currentWorld == null || blocked
                || (current != FogType.NONE && current != FogType.WATER) || !finite(fog)) {
            reset(); return;
        }
        boolean changedWorld = world == null || !world.refersTo(currentWorld);
        if (changedWorld || nowNanos <= lastNanos
                || nowNanos - lastNanos > MAX_STEP_NANOS) {
            if (changedWorld) world = new WeakReference<>(currentWorld);
            snapshot(fog); medium = current; lastNanos = nowNanos;
            active = false; return;
        }
        long elapsed = nowNanos - lastNanos;
        if (medium != current) {
            distantRange = previous[7] > 1.0e12f || fog.renderDistanceEnd > 1.0e12f;
            active = true;
            transitionNanos = 0;
        }
        medium = current; lastNanos = nowNanos;
        if (active) {
            transitionNanos += elapsed;
            if (transitionNanos >= SNAP_NANOS) active = false;
            else blend(fog, 1.0 - Math.exp(-(elapsed * 1.0e-9) / TAU_SECONDS));
        }
        snapshot(fog);
    }
    private static boolean finite(FogData f) {
        return Float.isFinite(f.color.x) && Float.isFinite(f.color.y) && Float.isFinite(f.color.z)
                && Float.isFinite(f.color.w) && Float.isFinite(f.environmentalStart)
                && Float.isFinite(f.environmentalEnd) && Float.isFinite(f.renderDistanceStart)
                && Float.isFinite(f.renderDistanceEnd) && Float.isFinite(f.skyEnd) && Float.isFinite(f.cloudEnd);
    }
    private static float mix(float from, float to, double a) { return (float) ((double) from + ((double) to - from) * a); }
    private void blend(FogData f, double a) {
        f.color.set(mix(previous[0], f.color.x, a), mix(previous[1], f.color.y, a),
                mix(previous[2], f.color.z, a), mix(previous[3], f.color.w, a));
        blendRange(4, f.environmentalStart, f.environmentalEnd, a);
        blendRange(6, f.renderDistanceStart, f.renderDistanceEnd, a);
        f.environmentalStart = previous[4];
        f.environmentalEnd = previous[5];
        f.renderDistanceStart = previous[6];
        f.renderDistanceEnd = previous[7];
        f.skyEnd = mix(previous[8], f.skyEnd, a);
        f.cloudEnd = mix(previous[9], f.cloudEnd, a);
    }
    private void blendRange(int i, float start, float end, double a) {
        float oldStart = previous[i], oldEnd = previous[i + 1];
        if (distantRange && oldEnd > oldStart && end > start) {
            // DH uses a huge distance for disabled air fog. Blending that
            // distance directly keeps the water clear until the final snap.
            // Interpolate the slope and intercept of (distance-start)/span.
            double from = (1 - a) / ((double) oldEnd - oldStart);
            double to = a / ((double) end - start);
            double span = 1 / (from + to);
            double origin = (oldStart * from + start * to) * span;
            previous[i] = (float) origin;
            previous[i + 1] = (float) (origin + span);
        } else {
            previous[i] = mix(oldStart, start, a);
            previous[i + 1] = mix(oldEnd, end, a);
        }
    }

    private void snapshot(FogData f) {
        previous[0]=f.color.x; previous[1]=f.color.y; previous[2]=f.color.z; previous[3]=f.color.w;
        previous[4]=f.environmentalStart; previous[5]=f.environmentalEnd;
        previous[6]=f.renderDistanceStart; previous[7]=f.renderDistanceEnd;
        previous[8]=f.skyEnd; previous[9]=f.cloudEnd;
    }
}
