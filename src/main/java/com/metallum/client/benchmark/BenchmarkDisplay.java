package com.metallum.client.benchmark;

import com.metallum.Metallum;
import com.mojang.blaze3d.platform.Monitor;
import com.mojang.blaze3d.platform.VideoMode;
import com.mojang.blaze3d.platform.Window;
import org.lwjgl.PointerBuffer;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWVidMode;
import java.util.List;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Optional;

/** Select and prove an exclusive display before admitting a benchmark route. */
final class BenchmarkDisplay {
    private enum Stage { SELECT_MONITOR, EXIT_FULLSCREEN, MOVE_WINDOWED, WAIT_MOVED, ENTER_FULLSCREEN, WAIT_FRAMEBUFFER, READY }

    private final String monitorName;
    private final int targetWidth;
    private final int targetHeight;
    private Stage stage = Stage.SELECT_MONITOR;
    private int stageFrames;
    private boolean survivalGuardApplied;
    private String failure;
    private static final int WINDOW_TRANSITION_TIMEOUT_FRAMES = 240;
    private static final int WINDOWED_WIDTH = 1280;
    private static final int WINDOWED_HEIGHT = 720;
    private long targetMonitor;
    private VideoMode targetVideoMode;
    private final int[] framebufferWidthScratch = new int[1];
    private final int[] framebufferHeightScratch = new int[1];

    BenchmarkDisplay(String monitorName, int targetWidth, int targetHeight) {
        this.monitorName = monitorName;
        this.targetWidth = targetWidth;
        this.targetHeight = targetHeight;
    }

    String advance(Window window, boolean survivalGuardApplied) {
        this.survivalGuardApplied = survivalGuardApplied;
        this.stageFrames++;
        switch (this.stage) {
            case SELECT_MONITOR -> selectMonitor(window);
            case EXIT_FULLSCREEN -> exitFullscreen(window);
            case MOVE_WINDOWED -> moveWindow(window);
            case WAIT_MOVED -> waitForMove(window);
            case ENTER_FULLSCREEN -> enterFullscreen(window);
            case WAIT_FRAMEBUFFER -> waitForFramebuffer(window);
            case READY -> { }
        }
        return this.failure;
    }

    boolean ready() {
        return this.stage == Stage.READY;
    }

    private void transition(Stage next) {
        this.stageFrames = 0;
        this.stage = next;
    }

    private void fail(String message) {
        this.failure = message;
    }

    private void selectMonitor(final Window window) {
        PointerBuffer monitors = GLFW.glfwGetMonitors();
        if (monitors == null) {
            // GLFW may temporarily fail to materialize the monitor list on
            // macOS even though the primary display remains queryable. The
            // built-in Retina benchmark targets that primary display, so use
            // it as a safe fallback instead of failing a valid run.
            long primaryMonitor = GLFW.glfwGetPrimaryMonitor();
            if (primaryMonitor != 0L && selectMonitorCandidate(window, primaryMonitor)) {
                return;
            }
            if (this.stageFrames >= WINDOW_TRANSITION_TIMEOUT_FRAMES) {
                fail("GLFW returned no monitors before timeout");
            }
            return;
        }

        for (int index = 0; index < monitors.limit(); index++) {
            if (selectMonitorCandidate(window, monitors.get(index))) {
                return;
            }
        }
        fail("requested monitor or exact video mode was not found");
    }

    private boolean selectMonitorCandidate(final Window window, final long monitor) {
        String name = GLFW.glfwGetMonitorName(monitor);
        GLFWVidMode.Buffer modes = GLFW.glfwGetVideoModes(monitor);
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=MONITOR handle={} name={} modes={}",
                monitor,
                name,
                summarizeModes(modes)
        );
        if (name == null
                || !name.toLowerCase(Locale.ROOT).contains(this.monitorName.toLowerCase(Locale.ROOT))) {
            return false;
        }
        VideoMode best = bestExactMode(monitor, modes);
        if (best == null) {
            return false;
        }
        this.targetMonitor = monitor;
        this.targetVideoMode = best;
        // Do not tear down an already correct fullscreen surface at the start of each run.
        if (isTargetFramebuffer(window)) {
            transition(Stage.WAIT_FRAMEBUFFER);
            return true;
        }
        transition(GLFW.glfwGetWindowMonitor(window.handle()) == 0L
                ? Stage.MOVE_WINDOWED
                : Stage.EXIT_FULLSCREEN);
        return true;
    }

    private VideoMode bestExactMode(final long monitor, final GLFWVidMode.Buffer modes) {
        if (modes == null) {
            return null;
        }
        float[] scaleX = new float[1];
        float[] scaleY = new float[1];
        GLFW.glfwGetMonitorContentScale(monitor, scaleX, scaleY);
        if (!(scaleX[0] > 0.0f) || !(scaleY[0] > 0.0f)) {
            return null;
        }
        VideoMode best = null;
        for (int index = 0; index < modes.limit(); index++) {
            GLFWVidMode mode = modes.get(index);
            int framebufferWidth = Math.round(mode.width() * scaleX[0]);
            int framebufferHeight = Math.round(mode.height() * scaleY[0]);
            boolean scaledMatch = framebufferWidth == this.targetWidth
                    && framebufferHeight == this.targetHeight;
            // GLFW reports the built-in Retina display modes in backing
            // pixels, while some external HiDPI displays expose logical mode
            // dimensions that still need the monitor content scale. Accept
            // either representation and verify the actual framebuffer after
            // entering fullscreen.
            boolean backingPixelMatch = mode.width() == this.targetWidth
                    && mode.height() == this.targetHeight;
            if (!scaledMatch && !backingPixelMatch) {
                continue;
            }
            VideoMode candidate = new VideoMode(
                    mode.width(),
                    mode.height(),
                    mode.redBits(),
                    mode.greenBits(),
                    mode.blueBits(),
                    mode.refreshRate()
            );
            if (best == null || candidate.getRefreshRate() > best.getRefreshRate()) {
                best = candidate;
            }
        }
        return best;
    }

    private static String summarizeModes(final GLFWVidMode.Buffer modes) {
        if (modes == null) {
            return "[]";
        }
        List<String> summaries = new ArrayList<>();
        for (int index = 0; index < modes.limit(); index++) {
            GLFWVidMode mode = modes.get(index);
            summaries.add(mode.width() + "x" + mode.height() + "@" + mode.refreshRate());
        }
        return summaries.toString();
    }

    private void exitFullscreen(final Window window) {
        if (GLFW.glfwGetWindowMonitor(window.handle()) == 0L) {
            transition(Stage.MOVE_WINDOWED);
            return;
        }
        if (window.isFullscreen()) {
            window.toggleFullScreen();
            window.updateFullscreenIfChanged();
        } else {
            fail("GLFW window is fullscreen while Minecraft window state is windowed");
            return;
        }
        if (this.stageFrames >= WINDOW_TRANSITION_TIMEOUT_FRAMES) {
            fail("timed out leaving fullscreen");
        }
    }

    private void moveWindow(final Window window) {
        int[] x = new int[1];
        int[] y = new int[1];
        int[] width = new int[1];
        int[] height = new int[1];
        GLFW.glfwGetMonitorWorkarea(this.targetMonitor, x, y, width, height);
        if (width[0] <= 0 || height[0] <= 0) {
            fail("target monitor has an invalid work area");
            return;
        }
        GLFW.glfwRestoreWindow(window.handle());
        GLFW.glfwSetWindowSize(window.handle(), Math.min(WINDOWED_WIDTH, width[0]), Math.min(WINDOWED_HEIGHT, height[0]));
        GLFW.glfwSetWindowPos(window.handle(), x[0] + 32, y[0] + 32);
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=MOVE_WINDOW monitor={} workarea={},{} {}x{}",
                this.targetVideoMode,
                x[0],
                y[0],
                width[0],
                height[0]
        );
        transition(Stage.WAIT_MOVED);
    }

    private void waitForMove(final Window window) {
        Monitor bestMonitor = window.findBestMonitor();
        if (bestMonitor != null && bestMonitor.monitor() == this.targetMonitor) {
            transition(Stage.ENTER_FULLSCREEN);
            return;
        }
        if (this.stageFrames >= WINDOW_TRANSITION_TIMEOUT_FRAMES) {
            fail("timed out moving the window to the requested monitor");
        }
    }

    private void enterFullscreen(final Window window) {
        Monitor bestMonitor = window.findBestMonitor();
        if (bestMonitor == null || bestMonitor.monitor() != this.targetMonitor) {
            fail("requested monitor stopped being the window's best monitor");
            return;
        }
        window.setPreferredFullscreenVideoMode(Optional.of(this.targetVideoMode));
        if (!window.isFullscreen()) {
            window.toggleFullScreen();
        }
        window.updateFullscreenIfChanged();
        transition(Stage.WAIT_FRAMEBUFFER);
    }

    private void waitForFramebuffer(final Window window) {
        if (isTargetFramebuffer(window) && this.survivalGuardApplied) {
            int[] framebufferWidth = new int[1];
            int[] framebufferHeight = new int[1];
            GLFW.glfwGetFramebufferSize(window.handle(), framebufferWidth, framebufferHeight);
            Metallum.LOGGER.info(
                    "METALLUM_BENCHMARK EVENT=WINDOW_READY monitor={} video_mode={} framebuffer={}x{} window={}x{} screen={}x{}",
                    GLFW.glfwGetMonitorName(this.targetMonitor),
                    this.targetVideoMode,
                    framebufferWidth[0],
                    framebufferHeight[0],
                    window.getWidth(),
                    window.getHeight(),
                    window.getScreenWidth(),
                    window.getScreenHeight()
            );
            transition(Stage.READY);
            return;
        }
        if (this.stageFrames >= WINDOW_TRANSITION_TIMEOUT_FRAMES) {
            fail(framebufferTimeoutDetails(window));
        }
    }

    boolean isExclusiveTarget(Window window) {
        // AppKit fullscreen can cover the panel without a GLFW monitor attachment.
        return this.targetMonitor != 0L && GLFW.glfwGetWindowMonitor(window.handle()) == this.targetMonitor;
    }

    boolean isTargetFramebuffer(Window window) {
        if (!isExclusiveTarget(window)) return false;
        GLFW.glfwGetFramebufferSize(
                window.handle(),
                this.framebufferWidthScratch,
                this.framebufferHeightScratch
        );
        return hasExactTargetFramebuffer(
                this.framebufferWidthScratch[0],
                this.framebufferHeightScratch[0],
                this.targetWidth,
                this.targetHeight,
                window.getWidth(),
                window.getHeight()
        );
    }

    static boolean hasExactTargetFramebuffer(
            final int framebufferWidth,
            final int framebufferHeight,
            final int expectedFramebufferWidth,
            final int expectedFramebufferHeight,
            final int logicalWindowWidth,
            final int logicalWindowHeight
    ) {
        return framebufferWidth == expectedFramebufferWidth
                && framebufferHeight == expectedFramebufferHeight
                // macOS Retina reports a logical Window size that is smaller
                // than the Metal/GLFW backing framebuffer. It still has to be
                // a live window, but it must not be compared to backing pixels.
                && logicalWindowWidth > 0
                && logicalWindowHeight > 0;
    }

    private String framebufferTimeoutDetails(final Window window) {
        GLFW.glfwGetFramebufferSize(
                window.handle(),
                this.framebufferWidthScratch,
                this.framebufferHeightScratch
        );
        long actualMonitor = GLFW.glfwGetWindowMonitor(window.handle());
        Monitor bestMonitor = window.findBestMonitor();
        long bestMonitorHandle = bestMonitor == null ? 0L : bestMonitor.monitor();
        return "timed out waiting for exact target framebuffer"
                + " actual_monitor=" + actualMonitor + "/" + monitorName(actualMonitor)
                + " target_monitor=" + this.targetMonitor + "/" + monitorName(this.targetMonitor)
                + " best_monitor=" + bestMonitorHandle + "/" + monitorName(bestMonitorHandle)
                + " framebuffer=" + this.framebufferWidthScratch[0] + "x" + this.framebufferHeightScratch[0]
                + " logical_window=" + window.getWidth() + "x" + window.getHeight()
                + " screen=" + window.getScreenWidth() + "x" + window.getScreenHeight()
                + " fullscreen=" + window.isFullscreen()
                + " expected_framebuffer=" + this.targetWidth + "x" + this.targetHeight;
    }

    private static String monitorName(final long monitor) {
        return monitor == 0L ? "<none>" : String.valueOf(GLFW.glfwGetMonitorName(monitor));
    }
}
