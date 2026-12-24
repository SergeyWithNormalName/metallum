package com.metallum.client.metal.render;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.ByteBuffer;

/** Move the pending DH 3.4.1 draw ahead of the classic reflection capture on 26.4. */
public final class DistantWaterComposite {
    private static final MethodHandle COMPOSITE = lookup();
    // DH 3.4.1 terrain/blaze/vert.vsh offsets in clip space, before division by extent.
    private static final float[] OFFSET_X = { .125f, -.125f, .625f, .375f, -.625f, -.875f, .375f, .875f };
    private static final float[] OFFSET_Y = { -.375f, .375f, .125f, -.625f, .625f, -.125f, -.875f, .875f };
    private static long jitterSubmit = Long.MIN_VALUE;
    private static int jitterPhase = -1;

    private DistantWaterComposite() {}

    public static void recordJitter(long submit, int phase) {
        jitterSubmit = submit;
        jitterPhase = phase;
    }

    static void writeJitter(ByteBuffer packet, int offset, long submit) {
        int phase = jitterPhase;
        boolean active = submit == jitterSubmit && phase >= 0 && phase < OFFSET_X.length;
        packet.putFloat(offset, active ? OFFSET_X[phase] : 0f);
        packet.putFloat(offset + 4, active ? OFFSET_Y[phase] : 0f);
    }

    private static MethodHandle lookup() {
        try {
            Class<?> renderer = Class.forName(
                    "com.seibel.distanthorizons.common.render.blaze.apply.BlazeDhMcCompositeRenderer");
            Class<?> pass = Class.forName("com.mojang.renderpearl.api.commands.RenderPass");
            return MethodHandles.publicLookup().findVirtual(renderer, "tryRenderIntoMcRenderPass",
                            MethodType.methodType(void.class, pass))
                    .bindTo(renderer.getField("INSTANCE").get(null))
                    .asType(MethodType.methodType(void.class, Object.class));
        } catch (ReflectiveOperationException | LinkageError | SecurityException unavailable) {
            return null;
        }
    }

    public static void beforeTransparency(Object opaque, boolean glass) {
        if (COMPOSITE == null || (!glass && WaterHiZReflectionRenderer.visibleReceiverFlags() == 0)) return;
        try {
            // DH consumes its own pending flag. Its normal transparency hook
            // then has nothing to draw, and the same pass supplies color and depth.
            COMPOSITE.invokeExact(opaque);
        } catch (RuntimeException | Error failure) {
            throw failure;
        } catch (Throwable failure) {
            throw new IllegalStateException("DH water composite failed", failure);
        }
    }
}
