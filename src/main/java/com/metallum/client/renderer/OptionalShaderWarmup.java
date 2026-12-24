package com.metallum.client.renderer;

/** Keeps a speculative render-thread compile from publishing rejection to the live shader gates. */
public final class OptionalShaderWarmup implements AutoCloseable {
    private static final ThreadLocal<OptionalShaderWarmup> CURRENT = new ThreadLocal<>();

    private String rejection;

    private OptionalShaderWarmup() {
    }

    public static OptionalShaderWarmup begin() {
        if (isActive()) {
            throw new IllegalStateException("Nested optional shader warm-up");
        }
        var scope = new OptionalShaderWarmup();
        CURRENT.set(scope);
        return scope;
    }

    public static boolean isActive() {
        return CURRENT.get() != null;
    }

    public static boolean deferRejection(final String reason) {
        OptionalShaderWarmup scope = CURRENT.get();
        if (scope == null) {
            return false;
        }
        if (scope.rejection == null) {
            scope.rejection = reason == null ? "Shader variant rejected" : reason;
        }
        return true;
    }

    public String rejection() {
        return this.rejection;
    }

    @Override
    public void close() {
        CURRENT.remove();
    }
}
