package com.metallum.client.lighting.reflection.geometry;

import java.util.ArrayDeque;

/**
 * Reentrant proof that a task is being created synchronously inside Sodium's exact
 * RenderSectionManager.updateChunks method. The scope is permission to mint the narrower
 * task receipt only; it is not carried to asynchronous workers.
 */
public final class GeometryReflectionOrdinaryTaskScope {
    private static final ThreadLocal<ArrayDeque<Scope>> ACTIVE = new ThreadLocal<>();

    /** One invocation is both the stack entry and the unforgeable current-scope token. */
    public static final class Scope implements AutoCloseable {
        private final Object manager;
        private final Object world;
        private final Thread thread;
        private boolean closed;

        private Scope(Object manager, Object world) {
            this.manager = manager;
            this.world = world;
            this.thread = Thread.currentThread();
        }

        public boolean isCurrentFor(Object expectedManager, Object expectedWorld) {
            ArrayDeque<Scope> stack = ACTIVE.get();
            return !closed && stack != null && stack.peek() == this
                    && thread == Thread.currentThread()
                    && manager == expectedManager && world == expectedWorld;
        }

        @Override public void close() {
            if (closed) return;
            if (thread != Thread.currentThread())
                throw new IllegalStateException("ordinary Sodium scope closed on a different thread");
            ArrayDeque<Scope> stack = ACTIVE.get();
            if (stack == null || stack.peek() != this) {
                ACTIVE.remove();
                closed = true;
                throw new IllegalStateException("ordinary Sodium scopes closed out of order");
            }
            stack.pop();
            if (stack.isEmpty()) ACTIVE.remove();
            closed = true;
        }
    }

    private GeometryReflectionOrdinaryTaskScope() {}

    public static Scope enter(Object manager, Object world) {
        if (manager == null || world == null)
            throw new IllegalArgumentException("ordinary Sodium scope needs a manager and world");
        ArrayDeque<Scope> stack = ACTIVE.get();
        if (stack == null) {
            stack = new ArrayDeque<>();
            ACTIVE.set(stack);
        }
        Scope scope = new Scope(manager, world);
        stack.push(scope);
        return scope;
    }

    /** Returns only the top reentrant scope for the exact manager/world pair. */
    public static Scope current(Object manager, Object world) {
        ArrayDeque<Scope> stack = ACTIVE.get();
        if (stack == null) return null;
        Scope scope = stack.peek();
        return scope != null && scope.isCurrentFor(manager, world) ? scope : null;
    }
}
