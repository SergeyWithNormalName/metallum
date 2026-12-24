package com.metallum.client.lighting.reflection.geometry;

import java.util.concurrent.atomic.AtomicLong;

/** Exact invocation receipt for Sodium's named task->EMPTY constructor seam. */
public final class GeometryReflectionAirSubmission {
    private static final AtomicLong NEXT = new AtomicLong();
    private final long sequence = NEXT.updateAndGet(Math::incrementExact);
    private final Object manager, world, owner;
    private final long key;
    private final Thread thread = Thread.currentThread();
    private boolean observed, closed;
    private GeometryReflectionScene.Stamp issued;
    public GeometryReflectionAirSubmission(Object manager, Object world, long key, Object owner) {
        this.manager = manager; this.world = world; this.key = key; this.owner = owner;
    }
    public boolean matches(Object manager, Object world, long key, Object owner) {
        return !closed && thread == Thread.currentThread() && this.manager == manager
                && this.world == world && this.key == key && this.owner == owner;
    }
    public void actualTaskReturned(Object manager, GeometryReflectionScene.Stamp stamp, boolean nullTask) {
        if (closed || observed || thread != Thread.currentThread()) throw new IllegalStateException("AIR submission already observed");
        observed = true;
        if (nullTask && this.manager == manager && stamp != null && stamp.world() == world
                && stamp.key() == key && stamp.sectionOwner() == owner
                && stamp.sourceIdentity() instanceof GeometryReflectionAirSources.Authority air
                && air.manager() == manager && air.world() == world && air.key() == key && air.owner() == owner
                && air.atlas() == stamp.atlas() && air.sourceEpoch() == stamp.sourceEpoch()) issued = stamp;
    }
    public GeometryReflectionScene.Stamp claimConstructor(Object manager, Object world, long key, Object owner) {
        var stamp = issued; issued = null;
        return observed && matches(manager, world, key, owner) ? stamp : null;
    }
    public GeometryReflectionScene.Stamp close() {
        closed = true; var stamp = issued; issued = null; return stamp;
    }
    public long sequence() { return sequence; }
}
