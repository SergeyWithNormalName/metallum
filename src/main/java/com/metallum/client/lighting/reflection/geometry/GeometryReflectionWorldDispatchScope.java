package com.metallum.client.lighting.reflection.geometry;

import java.util.ArrayDeque;

/** One-use duplicate-suppression token after the exact forwarded section dirty was guarded. */
public final class GeometryReflectionWorldDispatchScope implements AutoCloseable {
    private static final ThreadLocal<ArrayDeque<GeometryReflectionWorldDispatchScope>> ACTIVE = new ThreadLocal<>();
    private final Object manager, world;
    private final long key;
    private final Thread thread = Thread.currentThread();
    private boolean claimed, closed;

    private GeometryReflectionWorldDispatchScope(Object manager, Object world, long key) {
        this.manager = manager; this.world = world; this.key = key;
    }

    public static GeometryReflectionWorldDispatchScope enter(Object manager, Object world, long key) {
        if (manager == null || world == null) throw new IllegalArgumentException("section dispatch needs manager and world");
        ArrayDeque<GeometryReflectionWorldDispatchScope> stack = ACTIVE.get();
        if (stack == null) { stack = new ArrayDeque<>(); ACTIVE.set(stack); }
        GeometryReflectionWorldDispatchScope scope = new GeometryReflectionWorldDispatchScope(manager, world, key);
        stack.push(scope);
        return scope;
    }

    /** Suppresses only the manager's duplicate invalidation for an already-recorded mutation. */
    public static boolean consume(Object manager, Object world, long key) {
        ArrayDeque<GeometryReflectionWorldDispatchScope> stack = ACTIVE.get();
        GeometryReflectionWorldDispatchScope scope = stack == null ? null : stack.peek();
        if (scope == null || scope.closed || scope.claimed || scope.thread != Thread.currentThread()
                || scope.manager != manager || scope.world != world || scope.key != key) return false;
        scope.claimed = true;
        return true;
    }

    @Override public void close() {
        if (closed) return;
        if (thread != Thread.currentThread()) throw new IllegalStateException("section dispatch closed on another thread");
        ArrayDeque<GeometryReflectionWorldDispatchScope> stack = ACTIVE.get();
        if (stack == null || stack.peek() != this) {
            ACTIVE.remove(); closed = true;
            throw new IllegalStateException("section dispatch scopes closed out of order");
        }
        stack.pop();
        if (stack.isEmpty()) ACTIVE.remove();
        closed = true;
    }
}
