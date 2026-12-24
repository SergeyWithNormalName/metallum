package com.metallum.client.metal.render;

import com.mojang.blaze3d.shaders.ShaderType;
import com.mojang.blaze3d.vulkan.glsl.GlslCompiler;
import com.mojang.blaze3d.vulkan.glsl.IntermediaryShaderModule;
import com.mojang.blaze3d.vulkan.glsl.ShaderCompileException;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** One bounded shaderc worker, enabled only while the optional Sodium loading preflight runs. */
final class SodiumPreflightShaderCompiler {
    private static final boolean PARALLEL_ENABLED = Boolean.parseBoolean(
            System.getProperty("metallum.shaderPreflight.parallel", "true"));
    private static final ThreadLocal<Boolean> ACTIVE = ThreadLocal.withInitial(() -> false);
    private static final ThreadFactory THREAD_FACTORY = task -> {
        Thread thread = new Thread(task, "Metallum Sodium shader compiler");
        thread.setDaemon(true);
        return thread;
    };
    private static final ThreadPoolExecutor WORKER = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(1),
            THREAD_FACTORY, new ThreadPoolExecutor.CallerRunsPolicy());

    private SodiumPreflightShaderCompiler() { }

    static Scope begin() {
        if (ACTIVE.get()) throw new IllegalStateException("Nested Sodium shader preflight scope");
        ACTIVE.set(true);
        return new Scope();
    }

    static boolean isActive() { return PARALLEL_ENABLED && ACTIVE.get(); }

    static Future<IntermediaryShaderModule> submit(String name, String source, ShaderType type) {
        return WORKER.submit(() -> compile(name, source, type));
    }

    static IntermediaryShaderModule compile(String name, String source, ShaderType type)
            throws ShaderCompileException {
        try (GlslCompiler compiler = new GlslCompiler()) {
            return compiler.createIntermediary(name, source, type);
        }
    }

    static IntermediaryShaderModule await(Future<IntermediaryShaderModule> future) throws ShaderCompileException {
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    IntermediaryShaderModule module = future.get();
                    if (interrupted) {
                        if (module != IntermediaryShaderModule.INVALID) module.close();
                        throw new ShaderCompileException("Interrupted while waiting for Sodium fragment shader compile");
                    }
                    return module;
                } catch (InterruptedException ignored) {
                    interrupted = true;
                } catch (ExecutionException failure) {
                    Throwable cause = failure.getCause();
                    if (cause instanceof ShaderCompileException compileFailure) throw compileFailure;
                    if (cause instanceof RuntimeException runtimeFailure) throw runtimeFailure;
                    if (cause instanceof Error error) throw error;
                    throw new ShaderCompileException("Sodium shader worker failed: " + cause);
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    static void awaitAndClose(Future<IntermediaryShaderModule> future) {
        boolean interrupted = Thread.interrupted();
        try {
            while (true) {
                try {
                    IntermediaryShaderModule module = future.get();
                    if (module != IntermediaryShaderModule.INVALID) module.close();
                    return;
                } catch (InterruptedException ignored) {
                    interrupted = true;
                } catch (ExecutionException | java.util.concurrent.CancellationException ignored) {
                    return;
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    static final class Scope implements AutoCloseable {
        private boolean closed;
        private Scope() { }
        @Override public void close() {
            if (this.closed) return;
            this.closed = true;
            ACTIVE.remove();
        }
    }
}
