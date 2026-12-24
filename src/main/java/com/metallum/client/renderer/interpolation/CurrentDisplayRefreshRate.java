package com.metallum.client.renderer.interpolation;

import net.minecraft.client.Minecraft;
import com.mojang.blaze3d.platform.Window;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWVidMode;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;

import java.nio.IntBuffer;

/** Reads the active mode on the monitor currently containing the game window. */
public final class CurrentDisplayRefreshRate {
    private static final long CACHE_NANOS = 500_000_000L;
    private static volatile long lastQueryNanos = Long.MIN_VALUE;
    private static volatile int cachedHz;

    private CurrentDisplayRefreshRate() {
    }

    public static int query(final int fallbackHz) {
        long now = System.nanoTime();
        if (lastQueryNanos != Long.MIN_VALUE && now - lastQueryNanos < CACHE_NANOS) {
            return cachedHz > 0 ? cachedHz : fallbackHz;
        }
        synchronized (CurrentDisplayRefreshRate.class) {
            now = System.nanoTime();
            if (lastQueryNanos != Long.MIN_VALUE && now - lastQueryNanos < CACHE_NANOS) {
                return cachedHz > 0 ? cachedHz : fallbackHz;
            }
            int discovered = queryWindowMonitor();
            cachedHz = discovered > 0 ? discovered : fallbackHz;
            lastQueryNanos = now;
            return cachedHz;
        }
    }

    private static int queryWindowMonitor() {
        try {
            Minecraft minecraft = Minecraft.getInstance();
            Window window = minecraft == null ? null : minecraft.getWindow();
            if (window == null) return 0;
            long handle = window.handle();
            long monitor = GLFW.glfwGetWindowMonitor(handle);
            if (monitor == 0L) monitor = monitorContainingWindow(handle);
            return maximumRefresh(monitor);
        } catch (RuntimeException | LinkageError unavailable) {
            return 0;
        }
    }

    private static long monitorContainingWindow(final long windowHandle) {
        PointerBuffer monitors = GLFW.glfwGetMonitors();
        if (monitors == null || !monitors.hasRemaining()) return GLFW.glfwGetPrimaryMonitor();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer windowX = stack.mallocInt(1);
            IntBuffer windowY = stack.mallocInt(1);
            IntBuffer windowWidth = stack.mallocInt(1);
            IntBuffer windowHeight = stack.mallocInt(1);
            GLFW.glfwGetWindowPos(windowHandle, windowX, windowY);
            GLFW.glfwGetWindowSize(windowHandle, windowWidth, windowHeight);
            int left = windowX.get(0);
            int top = windowY.get(0);
            int right = left + Math.max(windowWidth.get(0), 1);
            int bottom = top + Math.max(windowHeight.get(0), 1);
            long bestMonitor = GLFW.glfwGetPrimaryMonitor();
            long bestOverlap = 0L;
            for (int index = monitors.position(); index < monitors.limit(); index++) {
                long candidate = monitors.get(index);
                IntBuffer monitorX = stack.mallocInt(1);
                IntBuffer monitorY = stack.mallocInt(1);
                IntBuffer monitorWidth = stack.mallocInt(1);
                IntBuffer monitorHeight = stack.mallocInt(1);
                GLFW.glfwGetMonitorWorkarea(
                        candidate, monitorX, monitorY, monitorWidth, monitorHeight);
                int overlapWidth = Math.max(0, Math.min(right, monitorX.get(0) + monitorWidth.get(0))
                        - Math.max(left, monitorX.get(0)));
                int overlapHeight = Math.max(0, Math.min(bottom, monitorY.get(0) + monitorHeight.get(0))
                        - Math.max(top, monitorY.get(0)));
                long overlap = (long) overlapWidth * overlapHeight;
                if (overlap > bestOverlap) {
                    bestOverlap = overlap;
                    bestMonitor = candidate;
                }
            }
            return bestMonitor;
        }
    }

    private static int maximumRefresh(final long monitor) {
        if (monitor == 0L) return 0;
        GLFWVidMode activeMode = GLFW.glfwGetVideoMode(monitor);
        if (activeMode != null && activeMode.refreshRate() > 0) {
            return activeMode.refreshRate();
        }
        GLFWVidMode.Buffer modes = GLFW.glfwGetVideoModes(monitor);
        if (modes == null) return 0;
        int maximum = 0;
        for (int index = modes.position(); index < modes.limit(); index++) {
            maximum = Math.max(maximum, modes.get(index).refreshRate());
        }
        return maximum;
    }
}
