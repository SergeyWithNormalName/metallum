package com.metallum.client.lighting.reflection.geometry;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;

/** No-GL priority/overlap census regression for continuous camera motion. */
public final class ChestReflectionFlightTests {
    static void run() throws Exception {
        check(GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.FULL,
                "FULL profile required");
        int width = GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS;
        int half = GeometryReflectionRangeConfig.HALF_XZ_SECTIONS;
        boolean[] classified = new boolean[width * width];
        for (int step = -24; step < 24; step++) {
            Arrays.fill(classified, false);
            int ox = step - half, oz = -step - half;
            int center = half + width * half;
            check(ChestReflectionSources.nearestUnclassified(classified, ox, oz, step, -step, -1) == center,
                    "camera column must precede remote corners");
            classified[center] = true;
            int next = ChestReflectionSources.nearestUnclassified(classified, ox, oz, step, -step, center);
            check(next >= 0 && next != center, "priority advances to another unclassified column");
        }
        Arrays.fill(classified, false);
        classified[0] = true;
        classified[half + width * half] = true;
        check(ChestReflectionSources.nearestColumn(classified, true, -half, -half, 0, 0, -1)
                        == half + width * half,
                "nearby pending lifecycle event takes precedence over a distant event");
        Arrays.fill(classified, true);
        check(ChestReflectionSources.nearestUnclassified(classified, -half, -half, 0, 0, -1) == -1,
                "fully classified field returns control to round robin");
        ChestReflectionSources instance = ChestReflectionSources.global();
        instance.clear();
        Field ox = field("ox"), oy = field("oy"), oz = field("oz"), cursor = field("cursor");
        Field events = field("eventColumn"), census = field("classified");
        ox.setInt(instance, -half); oy.setInt(instance, -2); oz.setInt(instance, -half);
        int oldIndex = half + width * half;
        cursor.setInt(instance, oldIndex);
        ((boolean[])events.get(instance))[oldIndex] = true;
        ((boolean[])census.get(instance))[oldIndex] = true;
        Method recenter = ChestReflectionSources.class.getDeclaredMethod("recenterInventory", int.class,int.class,int.class);
        recenter.setAccessible(true);
        recenter.invoke(instance, -half + 1, -2, -half);
        int mapped = oldIndex - 1;
        check(cursor.getInt(instance) == mapped, "round-robin next world column survives a one-section shift");
        check(((boolean[])events.get(instance))[mapped] && ((boolean[])census.get(instance))[mapped],
                "overlap retains pending event and prior census state");
        recenter.invoke(instance, -half + 1, -1, -half);
        check(((boolean[])events.get(instance))[mapped] && !((boolean[])census.get(instance))[mapped],
                "vertical recenter keeps pending event while requiring fresh census");
        instance.clear();
        System.out.println("CHEST_REFLECTION_FLIGHT PASS nearest/round-robin/overlap/events");
    }
    private static Field field(String name) throws Exception {
        Field f = ChestReflectionSources.class.getDeclaredField(name); f.setAccessible(true); return f;
    }
    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
