package com.metallum.client.lighting.reflection.geometry;

import net.minecraft.core.SectionPos;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** CPU tests for chest-owner monitoring across camera publication transitions. No Minecraft source minting. */
public final class ChestReflectionRetentionTests {
    private static final float[][] EMPTY = new float[0][];
    private static final GeometryReflectionScene scene = GeometryReflectionScene.global();
    private ChestReflectionRetentionTests() { }

    public static void main(String[] args) throws Exception {
        check(GeometryReflectionRuntime.layoutEnabled(), "geometry startup layout is required");
        sceneMonitoringTransitions();
        reflectedInventoryRetention();
        scene.suspend();
        System.out.println("CHEST_REFLECTION_RETENTION PASS exact-presented-support/outside-prep-invalidation/ACK-retire/cap/recenter");
    }

    private static void sceneMonitoringTransitions() throws Exception {
        Object world = new Object();
        int half = GeometryReflectionRangeConfig.HALF_XZ_SECTIONS;
        int originX = -half, originZ = -half;
        long leaving = SectionPos.asLong(originX, -2, originZ);
        long unknown = SectionPos.asLong(originX, -1, originZ);
        var old = publishKnownField(world, unknown);
        check(scene.needsPresentedChestMonitoring(world, leaving), "exact acknowledged known chest source requires monitoring");
        check(!scene.needsPresentedChestMonitoring(new Object(), leaving), "another world cannot create a monitoring obligation");
        check(!scene.needsPresentedChestMonitoring(world, SectionPos.asLong(-2, -3, -2)), "same x/z at an unpresented y section has no obligation");
        check(!scene.needsPresentedChestMonitoring(world, unknown), "UNKNOWN chest source cannot create a monitoring obligation");

        scene.camera(world, 16, 0, 0); // Keep the old ACK and monitor its owners until the new field is ACKed.
        check(scene.presentationValid(old.generation())
                        && scene.needsPresentedChestMonitoring(world, leaving),
                "camera-only recenter retains the last ACK and monitors its old source until replacement ACK");
        classifyEnteringX2(world);
        var moved = awaitAndAcknowledge();
        check(moved.generation() != old.generation(), "new field is an independently acknowledged snapshot");
        check(!scene.needsPresentedChestMonitoring(world, leaving), "ACK beyond the physical key retires its monitoring obligation");

        // At origin -1, exact chest-source invalidation revokes freshness while retaining
        // the previous immutable packet for the bounded replacement window.
        long outsidePrepared = SectionPos.asLong(-1, -2, -2);
        check(scene.needsPresentedChestMonitoring(world, outsidePrepared), "current presented known source remains monitored before next ACK");
        scene.invalidateChest(world, outsidePrepared);
        var stale = new GeometryReflectionScene.PresentationValidity();
        scene.presentationValidity(moved.generation(), stale);
        boolean fullProfile=GeometryReflectionRuntime.profileMode()==GeometryReflectionRuntime.ProfileMode.FULL;
        check(stale.valid()==fullProfile && !stale.sourceAuthorityCurrent() && stale.staleVisualAllowed()==fullProfile,
                "chest source callback keeps a bounded display only in FULL while freshness is revoked");
        scene.chestSection(world, outsidePrepared, EMPTY);
        scene.knownEmpty(world, outsidePrepared);
        var refreshed = awaitAndAcknowledge();
        check(refreshed.generation() != moved.generation() && scene.presentationValid(refreshed.generation())
                        && !scene.presentationValid(moved.generation()),
                "fresh chest and terrain source ACK atomically replaces the retained packet");
        scene.suspend();
    }

    private static void reflectedInventoryRetention() throws Exception {
        Object world = new Object();
        int half = GeometryReflectionRangeConfig.HALF_XZ_SECTIONS;
        int originX = -half, originZ = -half;
        long leaving = SectionPos.asLong(originX, -2, originZ);
        publishKnownField(world, SectionPos.asLong(originX, -1, originZ));

        ChestReflectionSources sources = ChestReflectionSources.global();
        Object[] owners = ownerArray(sources);
        Arrays.fill(owners, null);
        setInt(sources, "ox", originX); setInt(sources, "oy", -2); setInt(sources, "oz", originZ);
        setBoolean(sources, "originValid", true);
        boolean[] classified = (boolean[]) get(sources, "classified");
        boolean[] invalid = (boolean[]) get(sources, "invalidColumn");
        Arrays.fill(classified, false); Arrays.fill(invalid, false);
        classified[1] = true; invalid[1] = true; // physical column immediately east of the origin

        recenter(sources, originX + 1, -2, originZ);
        check(classified[0] && invalid[0], "horizontal same-Y recenter reuses the exact overlapping x/z inventory");
        recenter(sources, originX + 1, -1, originZ);
        check(!any(classified) && !any(invalid), "vertical recenter clears classifications from the old four-section Y band");

        // Restore the actual old prepared origin, then exercise the same 32 Owner slots.
        setInt(sources, "ox", originX); setInt(sources, "oy", -2); setInt(sources, "oz", originZ);
        Arrays.fill(classified, false); Arrays.fill(invalid, false); Arrays.fill(owners, null);
        owners[0] = newOwner(leaving);
        int used = 1;
        for (int z = originZ; z < originZ + GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS && used < 31; z++)
            for (int y = -2; y < 2 && used < 31; y++)
            for (int x = originX + 1; x <= originX + GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS && used < 31; x++) {
                long key = SectionPos.asLong(x, y, z);
                if (key == leaving) continue;
                owners[used++] = newOwner(key);
            }
        long unsupported = SectionPos.asLong(10, 0, 10);
        owners[31] = newOwner(unsupported);

        recenter(sources, originX + 1, -2, originZ);
        prune(sources, world);
        check(owners[0] != null && ownerColumn(owners[0]) == -1,
                "leaving exact presented owner remains in its original slot with column=-1");
        check(owners.length == ChestReflectionSources.MAX_OWNERS && owners[31] == null,
                "unsupported owner is dropped from the bounded owner array");
        owners[31] = newOwner(SectionPos.asLong(originX + GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS, 1, 1));
        prune(sources, world);
        check(Arrays.stream(owners).allMatch(owner -> owner != null), "retained leaving plus prepared owners consume the same fixed 32 slots");
        for (int i=1;i<owners.length;i++) check(ownerColumn(owners[i]) >= 0, "prepared owner retains a valid current column index");

        scene.camera(world, 16, 0, 0);
        classifyEnteringX2(world);
        awaitAndAcknowledge();
        prune(sources, world);
        check(owners[0] == null, "after the moved ACK, unsupported leaving owner releases its slot");
        check(owners.length == ChestReflectionSources.MAX_OWNERS && Arrays.stream(owners).filter(java.util.Objects::nonNull).count() == 31,
                "ACK retirement frees exactly one owner slot without growing capacity");
        scene.suspend();
    }

    private static GeometryReflectionScene.Snapshot publishKnownField(Object world, long unknown) throws Exception {
        scene.suspend();
        scene.chestAtlasAvailable(true);
        scene.camera(world, 0, 0, 0);
        scene.enableChestSources();
        int half = GeometryReflectionRangeConfig.HALF_XZ_SECTIONS;
        for (int z = -half; z < half; z++) for (int y = -2; y < 2; y++) for (int x = -half; x < half; x++) {
            long key = SectionPos.asLong(x, y, z);
            scene.chestSection(world, key, key == unknown ? null : EMPTY);
            scene.knownEmpty(world, key);
        }
        return awaitAndAcknowledge();
    }

    private static void classifyEnteringX2(Object world) {
        int enteringX = sceneOriginX() + GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS;
        int originZ = sceneOriginZ();
        for (int z = originZ; z < originZ + GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS; z++)
            for (int y = -2; y < 2; y++) {
            long key = SectionPos.asLong(enteringX, y, z);
            scene.chestSection(world, key, EMPTY);
            scene.knownEmpty(world, key);
        }
    }

    private static int sceneOriginX() { return -GeometryReflectionRangeConfig.HALF_XZ_SECTIONS; }
    private static int sceneOriginZ() { return -GeometryReflectionRangeConfig.HALF_XZ_SECTIONS; }

    private static GeometryReflectionScene.Snapshot awaitAndAcknowledge() throws Exception {
        await(() -> scene.uploadable() != null && scene.uploadable().generation() == scene.generation(), "current immutable scene snapshot becomes uploadable");
        var snapshot = scene.uploadable();
        check(snapshot != null && scene.acknowledgePresentation(snapshot), "current Scene snapshot ACK is accepted");
        return snapshot;
    }

    private static Object[] ownerArray(ChestReflectionSources sources) throws Exception {
        return (Object[]) get(sources, "owners");
    }
    private static Object newOwner(long key) throws Exception {
        Class<?> type = Class.forName(ChestReflectionSources.class.getName() + "$Owner");
        Constructor<?> constructor = type.getDeclaredConstructor(); constructor.setAccessible(true);
        Object owner = constructor.newInstance(); field(type, "key").setLong(owner, key); return owner;
    }
    private static int ownerColumn(Object owner) throws Exception { return field(owner.getClass(), "column").getInt(owner); }
    private static void recenter(ChestReflectionSources sources, int x, int y, int z) throws Exception {
        invoke(sources, "recenterInventory", new Class<?>[]{int.class,int.class,int.class}, x,y,z);
    }
    private static void prune(ChestReflectionSources sources, Object world) throws Exception {
        invoke(sources, "pruneUnmonitoredOwners", new Class<?>[]{GeometryReflectionScene.class,Object.class}, scene,world);
    }
    private static void invoke(Object target, String name, Class<?>[] signature, Object... args) throws Exception {
        Method method = ChestReflectionSources.class.getDeclaredMethod(name, signature); method.setAccessible(true); method.invoke(target,args);
    }
    private static Object get(Object target, String name) throws Exception { return field(target.getClass(),name).get(target); }
    private static Field field(Class<?> type, String name) throws Exception { Field f=type.getDeclaredField(name);f.setAccessible(true);return f; }
    private static void setInt(Object target, String name, int value) throws Exception { field(target.getClass(),name).setInt(target,value); }
    private static void setBoolean(Object target, String name, boolean value) throws Exception { field(target.getClass(),name).setBoolean(target,value); }
    private static boolean any(boolean[] values) { for (boolean value:values) if (value) return true; return false; }
    private static void await(BooleanSupplier condition, String message) throws Exception {
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while(!condition.getAsBoolean()&&System.nanoTime()<end)Thread.sleep(1L);
        check(condition.getAsBoolean(),message);
    }
    private static void check(boolean value,String message) { if(!value)throw new AssertionError(message); }
}
