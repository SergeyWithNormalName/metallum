package com.metallum.client.metal.render;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;

/** DH 3.4.1 only. Resolve its optional config entry once, but read the live setting. */
public final class DistantHorizonsFade {
    private static final MethodHandle MODE = modeGetter();

    private DistantHorizonsFade() {}

    // DOUBLE_PASS already blends full chunks with LOD color. Discarding
    // individual Bayer pixels as well leaves a visible grid in that blend.
    public static boolean smoothOverlap() {
        MetalDevice device = MetalDevice.getInstance();
        if (MODE == null || device == null || !device.isAdvancedLightingWorldPassActive()) return false;
        try {
            return doublePass(MODE.invoke());
        } catch (Throwable failure) {
            if (failure instanceof Error error && !(error instanceof LinkageError)) throw error;
            return false;
        }
    }

    static boolean doublePass(Object mode) {
        return mode instanceof Enum<?> value && value.name().equals("DOUBLE_PASS");
    }

    private static MethodHandle modeGetter() {
        try {
            Class<?> quality = Class.forName("com.seibel.distanthorizons.core.config.Config$Client$Advanced$Graphics$Quality");
            Object entry = quality.getField("vanillaFadeMode").get(null);
            if (entry == null) return null;
            return MethodHandles.publicLookup().unreflect(entry.getClass().getMethod("get")).bindTo(entry);
        } catch (ReflectiveOperationException | LinkageError | SecurityException unavailable) {
            return null;
        }
    }
}
