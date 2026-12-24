package com.metallum.client.renderer.style;

import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.world.level.material.FogType;

import java.lang.ref.WeakReference;

public final class WaterFogTransitionTests {
    private static FogData fog(float x) {
        FogData f = new FogData(); f.color.set(x,x,x,1);
        f.environmentalStart=x; f.environmentalEnd=x; f.renderDistanceStart=x;
        f.renderDistanceEnd=x; f.skyEnd=x; f.cloudEnd=x; return f;
    }
    private static void near(float value, double expected) {
        if (Math.abs(value - expected) > 1e-5) throw new AssertionError(value + " != " + expected);
    }
    private static void unchanged(FogData f, float value) {
        float[] fields = {f.color.x, f.color.y, f.color.z, f.environmentalStart,
                f.environmentalEnd, f.renderDistanceStart, f.renderDistanceEnd, f.skyEnd, f.cloudEnd};
        for (float field : fields) {
            if (Float.floatToIntBits(field) != Float.floatToIntBits(value))
                throw new AssertionError("fog field changed: " + field + " != " + value);
        }
        if (f.color.w != 1.0f) throw new AssertionError("alpha changed");
    }
    private static void testDistantWaterTransition() {
        var transition = new WaterFogTransition();
        Object world = new Object();
        var air = fog(0);
        air.environmentalStart = air.renderDistanceStart = 4.206942E14f;
        air.environmentalEnd = air.renderDistanceEnd = 4.206942E19f;
        long now = 1_000_000_000L;
        transition.apply(air, FogType.NONE, world, false, now);
        float last = Float.MAX_VALUE;
        for (int i = 0; i < 8; ++i) {
            var water = fog(0);
            water.environmentalEnd = water.renderDistanceEnd = 32;
            transition.apply(water, FogType.WATER, world, false, now += 50_000_000);
            if (!(water.environmentalEnd > 32 && water.environmentalEnd < Math.min(last, 100)
                    && water.environmentalStart < 1 && water.renderDistanceEnd == water.environmentalEnd)) {
                throw new AssertionError("DH air fog delayed water entry");
            }
            last = water.environmentalEnd;
        }
        transition.apply(air, FogType.NONE, world, false, now + 50_000_000);
        if (!(air.environmentalEnd > last && air.environmentalEnd < 100)) {
            throw new AssertionError("DH water exit snapped");
        }
    }

    private static void testSteadyAndSpecialResets() {
        for (FogType steady : new FogType[] {FogType.NONE, FogType.WATER}) {
            WaterFogTransition t = new WaterFogTransition(); Object world = new Object(); long n = 1_000_000_000L;
            FogData f = fog(.2f); t.apply(f, steady, world, false, n);
            f = fog(.8f); t.apply(f, steady, world, false, n += 10_000_000); unchanged(f, .8f);
            FogType opposite = steady == FogType.NONE ? FogType.WATER : FogType.NONE;
            f = fog(.1f); t.apply(f, opposite, world, false, n += 10_000_000);
            f = fog(.7f); t.apply(f, steady, world, true, n += 10_000_000); unchanged(f, .7f);
            f = fog(.3f); t.apply(f, steady, world, false, n += 10_000_000); unchanged(f, .3f);
            for (FogType special : new FogType[] {FogType.LAVA, FogType.POWDER_SNOW}) {
                f = fog(.1f); t.apply(f, opposite, world, false, n += 10_000_000);
                f = fog(.7f); t.apply(f, special, world, false, n += 10_000_000); unchanged(f, .7f);
                f = fog(.4f); t.apply(f, steady, world, false, n += 10_000_000); unchanged(f, .4f);
            }
        }
    }

    private static void testBuiltInVanillaBypassesAndResets() {
        String builtInVanilla = VisualStyle.VANILLA.styleId();
        if (!WaterFogTransition.isBuiltInVanillaStyle(builtInVanilla)
                || WaterFogTransition.isBuiltInVanillaStyle(VisualStyle.NATURAL.styleId())
                || WaterFogTransition.isBuiltInVanillaStyle("user:vanilla-derived")
                || WaterFogTransition.isBuiltInVanillaStyle(null)) {
            throw new AssertionError("style gate must match only the canonical built-in Vanilla ID");
        }

        WaterFogTransition transition = new WaterFogTransition();
        Object world = new Object();
        long now = 1_000_000_000L;
        FogData fog = fog(0.2f);
        transition.apply(fog, FogType.NONE, world, false, now);
        fog = fog(0.8f);
        transition.apply(fog, FogType.WATER, world,
                WaterFogTransition.isBuiltInVanillaStyle(builtInVanilla), now += 10_000_000L);
        unchanged(fog, 0.8f);

        // The Vanilla bypass must clear the old NONE sample; opting into a custom style
        // starts fresh and cannot blend from the pre-Vanilla history.
        fog = fog(0.35f);
        transition.apply(fog, FogType.NONE, world, false, now += 10_000_000L);
        unchanged(fog, 0.35f);
        fog = fog(0.65f);
        transition.apply(fog, FogType.WATER, world,
                WaterFogTransition.isBuiltInVanillaStyle("user:vanilla-derived"), now += 10_000_000L);
        if (!(fog.color.x > 0.35f && fog.color.x < 0.65f)) {
            throw new AssertionError("custom style should retain smooth NONE/WATER transitions: " + fog.color.x);
        }
    }

    private static void testWorldIdentityLifetime() {
        WaterFogTransition transition = new WaterFogTransition();
        Object world = new Object();
        transition.apply(fog(0), FogType.NONE, world, false, 1L);
        try {
            var field = WaterFogTransition.class.getDeclaredField("world");
            field.setAccessible(true);
            if (!(field.get(transition) instanceof WeakReference<?> reference) || reference.get() != world) {
                throw new AssertionError("fog history must not retain a disconnected world");
            }
            transition.apply(fog(0), FogType.NONE, world, false, 2L);
            if (field.get(transition) != reference) throw new AssertionError("reallocated steady world identity");
            reference.clear(); // Simulate collection between calls without relying on GC timing.
            FogData fresh = fog(1);
            transition.apply(fresh, FogType.WATER, world, false, 3L);
            unchanged(fresh, 1);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    public static void main(String[] args) {
        testWorldIdentityLifetime();
        testSteadyAndSpecialResets();
        testDistantWaterTransition();
        testBuiltInVanillaBypassesAndResets();
        WaterFogTransition t = new WaterFogTransition(); Object w = new Object(); long n=1_000_000_000L;
        FogData f=fog(0);t.apply(f,FogType.NONE,w,false,n);
        f=fog(0.3f);t.apply(f,FogType.NONE,w,false,n+=100_000_000);near(f.color.x,.3);
        f=fog(1);t.apply(f,FogType.WATER,w,false,n+=110_000_000);
        double blended=.3+.7*(1-Math.exp(-1)); near(f.color.x,blended); near(f.skyEnd,blended);
        f=fog(0);t.apply(f,FogType.NONE,w,false,n+=110_000_000);near(f.color.x,blended*Math.exp(-1));
        f=fog(.8f);t.apply(f,FogType.NONE,w,true,n+=20_000_000);near(f.color.x,.8);
        f=fog(.6f);t.apply(f,FogType.WATER,w,false,n+=20_000_000);near(f.color.x,.6);
        f=fog(.4f);t.apply(f,FogType.LAVA,w,false,n+=20_000_000);near(f.color.x,.4);
        f=fog(.9f);t.apply(f,FogType.POWDER_SNOW,w,false,n+=20_000_000);near(f.color.x,.9);
        f=fog(.9f);t.apply(f,FogType.NONE,w,false,n+=20_000_000);near(f.color.x,.9);
        f=fog(.2f);t.apply(f,FogType.WATER,new Object(),false,n+=20_000_000);near(f.color.x,.2);
        f=fog(Float.NaN);t.apply(f,FogType.NONE,w,false,n+=20_000_000);
        f=fog(.7f);t.apply(f,FogType.WATER,w,false,n+=20_000_000);near(f.color.x,.7);
        f=fog(Float.MAX_VALUE);t.apply(f,FogType.NONE,w,false,n+=20_000_000);
        if (!Float.isFinite(f.environmentalEnd)) throw new AssertionError("overflow");
        f=fog(.1f);t.apply(f,FogType.NONE,w,false,n+=2_000_000_000L);near(f.color.x,.1);
        f=fog(.5f);t.apply(f,FogType.WATER,w,false,n+=20_000_000);
        for (int i=0;i<13;i++) { f=fog(.9f);t.apply(f,FogType.WATER,w,false,n+=100_000_000); }
        near(f.color.x,.9);
        f=fog(.2f);t.apply(f,FogType.NONE,w,false,n-1);near(f.color.x,.2);
        System.out.println("WaterFogTransitionTests passed");
    }
}
