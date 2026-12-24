package com.metallum.client.metalfx;

import com.metallum.client.metal.render.MetalDevice;
import com.metallum.client.metal.render.bridge.MetalNativeBridge;
import com.metallum.client.metalfx.perf.FrameBudget;
import com.metallum.client.metalfx.perf.FrameTimeHistory;
import com.metallum.client.renderer.interpolation.FrameInterpolationRuntimeStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;

/** Fail-isolated HUD overlay showing render FPS, resolution, and render-thread and GPU timings. */
public final class DrsResolutionOverlayHud {
    private static final int GRAPH_HEIGHT = 22;
    private static final int GRAPH_MIN_WIDTH = 220;
    private static final int HISTORY_CAPACITY = 120;
    private static final float HISTORY_ALPHA = 0.10f;
    private static final int FONT_HEIGHT = 9;

    private static int frameCount = 0;
    private static int currentFps = 0;
    private static long lastFpsUpdateNanos = 0;
    private static final GeneratedFrameRateTracker GENERATED_FRAMES = new GeneratedFrameRateTracker();
    private static final GeneratedFrameRateTracker DISPLAYED_FRAMES = new GeneratedFrameRateTracker();
    // Compatibility bridge for the exact r5 frame-timing producer; not a CPU-busy metric.
    private static final OverlayFrameTimings R5_TIMING_HOOKS = new OverlayFrameTimings();
    private static boolean generatedTelemetryAvailable = true;
    private static long lastAdaptiveTelemetryUpdateNanos;
    private static String adaptiveTelemetryLabel = "Shown total R/G: — | GPU render/FI/output: —";
    private static final FrameTimeHistory GPU_HISTORY = new FrameTimeHistory(HISTORY_CAPACITY, HISTORY_ALPHA);
    private static final FrameTimeHistory RENDER_THREAD_HISTORY = new FrameTimeHistory(HISTORY_CAPACITY, HISTORY_ALPHA);
    private static FrameInterpolationRuntimeStatus frameInterpolationStatus =
            new FrameInterpolationRuntimeStatus(
                    FrameInterpolationRuntimeStatus.State.DISABLED,
                    FrameInterpolationRuntimeStatus.Reason.USER_DISABLED,
                    0L,
                    0L
            );
    private static final FrameInterpolationRuntimeStatus NO_DEVICE_STATUS =
            new FrameInterpolationRuntimeStatus(
                    FrameInterpolationRuntimeStatus.State.DISABLED,
                    FrameInterpolationRuntimeStatus.Reason.USER_DISABLED,
                    0L,
                    0L
            );

    private static long frameStartNanos = 0L;
    private static long frameStartCpuNanos = -1L;
    private static float latestWaitMs = Float.NaN;
    private static boolean frameWaitActive;
    private static long lastTimingLogNanos;
    private static final boolean TIMING_DIAGNOSTICS = Boolean.getBoolean("metallum.overlay.timingDiagnostics");
    private static final ThreadMXBean THREAD_TIMING = ManagementFactory.getThreadMXBean();

    private DrsResolutionOverlayHud() {
    }

    public static void onFrameStart() {
        if (frameWaitActive) clearRenderWait();
        frameStartNanos = System.nanoTime();
        if ((TIMING_DIAGNOSTICS || OverlaySettings.load().needsTimingHistory())
                && MetalDevice.getInstance() != null) {
            frameStartCpuNanos = currentThreadCpuTime();
            MetalNativeBridge.beginRenderWaitTiming();
            frameWaitActive = true;
        } else {
            frameStartCpuNanos = -1L;
        }
        R5_TIMING_HOOKS.frame(frameStartNanos);
    }

    public static void onFramePresent() {
        long start = frameStartNanos;
        frameStartNanos = 0L;
        if (start <= 0L) {
            return;
        }
        long now = System.nanoTime();
        if (now <= start) {
            return;
        }
        long cpuStart = frameStartCpuNanos;
        frameStartCpuNanos = -1L;
        long waitNanos = frameWaitActive ? clearRenderWait() : -1L;
        latestWaitMs = waitNanos < 0L ? Float.NaN : waitNanos / 1_000_000.0f;
        if (cpuStart < 0L) return;
        long cpuEnd = currentThreadCpuTime();
        if (cpuEnd < cpuStart) return;
        float elapsedMs = (cpuEnd - cpuStart) / 1_000_000.0f;
        if (Float.isFinite(elapsedMs) && elapsedMs > 0.0f && elapsedMs < 1000.0f) {
            RENDER_THREAD_HISTORY.add(elapsedMs);
            if (TIMING_DIAGNOSTICS && now - lastTimingLogNanos >= 1_000_000_000L) {
                lastTimingLogNanos = now;
                com.metallum.Metallum.LOGGER.info("METALLUM_FRAME_TIMING cpu_active_ms={} gpu_wait_ms={} gpu_last_ms={} render_wall_ms={}",
                        elapsedMs, latestWaitMs, R5_TIMING_HOOKS.latestGpuMs(now), (now - start) / 1_000_000.0);
            }
        }
    }

    private static long clearRenderWait() {
        frameWaitActive = false;
        return MetalNativeBridge.endRenderWaitTiming();
    }

    private static long currentThreadCpuTime() {
        try {
            return THREAD_TIMING.isCurrentThreadCpuTimeSupported()
                    && THREAD_TIMING.isThreadCpuTimeEnabled()
                    ? THREAD_TIMING.getCurrentThreadCpuTime() : -1L;
        } catch (UnsupportedOperationException | SecurityException unavailable) {
            return -1L;
        }
    }

    // Keep the exact r5 callbacks used by MetalFxUpscaling while adopting the selected HUD presentation.
    static void resetFrameTimings() {
        R5_TIMING_HOOKS.reset();
        frameCount = 0;
        currentFps = 0;
        lastFpsUpdateNanos = 0L;
        if (frameWaitActive) clearRenderWait();
        frameStartNanos = 0L;
        GPU_HISTORY.clear();
        RENDER_THREAD_HISTORY.clear();
        latestWaitMs = Float.NaN;
    }

    static void completedGpuSeconds(final double seconds) {
        R5_TIMING_HOOKS.completedGpuSeconds(seconds, System.nanoTime());
        if (Double.isFinite(seconds) && seconds > 0.0) {
            float ms = (float) (seconds * 1000.0);
            if (Float.isFinite(ms) && ms > 0.0f) {
                GPU_HISTORY.add(ms);
            }
        }
    }

    static void gpuTimingUnavailable() {
        R5_TIMING_HOOKS.gpuUnavailable();
        GPU_HISTORY.clear();
    }

    private static int calculateFps() {
        long now = System.nanoTime();
        frameCount++;
        if (lastFpsUpdateNanos == 0) {
            lastFpsUpdateNanos = now;
        } else {
            long elapsed = now - lastFpsUpdateNanos;
            if (elapsed >= 500_000_000L) { // Update twice per second
                currentFps = Math.round((frameCount * 1_000_000_000.0f) / elapsed);
                frameCount = 0;
                lastFpsUpdateNanos = now;
            }
        }
        return currentFps;
    }

    private static void sampleGeneratedFrames(
            final long nowNanos,
            final MetalDevice device
    ) {
        if (!GENERATED_FRAMES.shouldSample(nowNanos)) {
            return;
        }
        frameInterpolationStatus = device.frameInterpolationRuntimeStatus();
        if (!generatedTelemetryAvailable) {
            return;
        }
        try {
            long generated = MetalNativeBridge.metallum_frame_interpolation_presented_generated_count_v1();
            long real = MetalNativeBridge.metallum_frame_interpolation_telemetry_counter_v1(2)
                    + MetalNativeBridge.metallum_frame_interpolation_telemetry_counter_v1(46);
            GENERATED_FRAMES.observe(nowNanos, 0L, generated);
            DISPLAYED_FRAMES.observe(nowNanos, 0L, generated + real);
        } catch (RuntimeException | LinkageError unavailable) {
            // The overlay must never make an otherwise usable fallback
            // renderer fail because native telemetry is unavailable.
            generatedTelemetryAvailable = false;
        }
    }

    public static void render(final GuiGraphicsExtractor graphics) {
        OverlaySettings settings = OverlaySettings.load();
        if (!settings.anyEnabled()) {
            return;
        }

        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.getWindow() == null || minecraft.font == null) {
            return;
        }

        int fps = calculateFps();
        Font font = minecraft.font;
        long nowNanos = System.nanoTime();
        List<OverlayItem> items = new ArrayList<>();
        boolean hasUpperSection = false;

        boolean showGeneratedFrames = settings.generatedFrames() && MetalFxUpscaling.isBenchmarkScalerOverrideActive();
        if (settings.fps()) {
            String fpsText = showGeneratedFrames
                    ? I18n.get("metallum.overlay.fi.render_fps", fps) : "FPS: " + fps;
            items.add(new TextLine(fpsText, 0xff00ff88));
            hasUpperSection = true;
        }

        if (showGeneratedFrames) {
            MetalDevice device = MetalDevice.getInstance();
            if (device != null) {
                sampleGeneratedFrames(nowNanos, device);
            } else {
                frameInterpolationStatus = NO_DEVICE_STATUS;
            }
            items.add(new TextLine(frameInterpolationLabel(frameInterpolationStatus), 0xff00ff88));
            String generatedLabel = generatedTelemetryAvailable
                    ? I18n.get("metallum.overlay.fi.presented",
                            GENERATED_FRAMES.framesPerSecond(),
                            GENERATED_FRAMES.presentedCount())
                    : I18n.get("metallum.overlay.fi.presented_unavailable");
            items.add(new TextLine(generatedLabel, 0xff00ff88));
            if (generatedTelemetryAvailable) {
                items.add(new TextLine(I18n.get("metallum.overlay.fi.display_fps",
                        DISPLAYED_FRAMES.framesPerSecond()), 0xff00ff88));
            }
            hasUpperSection = true;
        }

        if (settings.resolution()) {
            int displayWidth = minecraft.getWindow().getWidth();
            int displayHeight = minecraft.getWindow().getHeight();
            MetalFxUpscaling.Dimensions dims = MetalFxUpscaling.effectiveDimensions(displayWidth, displayHeight);
            items.add(new TextLine(resolutionLabel(displayWidth, displayHeight, dims), 0xff00ff88));
            hasUpperSection = true;
        }

        if (settings.presentationDetails()) {
            if (nowNanos - lastAdaptiveTelemetryUpdateNanos >= 500_000_000L) {
                adaptiveTelemetryLabel = MetalFxUpscaling.adaptiveTelemetrySummary();
                lastAdaptiveTelemetryUpdateNanos = nowNanos;
            }
            items.add(new TextLine(adaptiveTelemetryLabel, 0xff00ff88));
            hasUpperSection = true;
        }

        if (settings.needsTimingHistory()) {
            if (!Float.isFinite(R5_TIMING_HOOKS.latestGpuMs(nowNanos))) {
                GPU_HISTORY.clear();
            }
            float gpuMs = GPU_HISTORY.smoothed();
            float renderThreadMs = RENDER_THREAD_HISTORY.smoothed();
            int gpuColor = FrameBudget.color(gpuMs);
            int renderThreadColor = FrameBudget.color(renderThreadMs);

            String gpuTitle = settings.frameTimings()
                    ? (gpuMs > 0.0f
                            ? Component.translatable(
                                    "metallum.hud.metalfx_overlay.gpu.active",
                                    String.format(Locale.ROOT, "%.1f", gpuMs)
                            ).getString()
                            : Component.translatable("metallum.hud.metalfx_overlay.gpu.unavailable").getString())
                    : (gpuMs > 0.0f
                            ? formatCompactTiming("GPU", gpuMs)
                            : I18n.get("metallum.hud.metalfx_overlay.gpu.unavailable"));
            String cpuTitle = settings.frameTimings()
                    ? (renderThreadMs > 0.0f
                            ? Component.translatable(
                                    "metallum.hud.metalfx_overlay.render_thread.active",
                                    String.format(Locale.ROOT, "%.1f", renderThreadMs)
                            ).getString()
                            : Component.translatable("metallum.hud.metalfx_overlay.render_thread.unavailable").getString())
                    : formatCompactTiming("CPU", renderThreadMs);

            if (hasUpperSection) {
                items.add(new Divider());
            }
            if (settings.frameGraphs()) {
                items.add(new GraphBlock(gpuTitle, gpuColor, GPU_HISTORY));
                items.add(new GraphBlock(cpuTitle, renderThreadColor, RENDER_THREAD_HISTORY));
            } else {
                items.add(new TextLine(gpuTitle, gpuColor));
                items.add(new TextLine(cpuTitle, renderThreadColor));
            }
            if (settings.frameTimings()) {
                if (Float.isFinite(latestWaitMs)) {
                    items.add(new TextLine(I18n.get("metallum.hud.metalfx_overlay.wait",
                            String.format(Locale.ROOT, "%.1f", latestWaitMs)), FrameBudget.COLOR_UNKNOWN));
                }
                items.add(new Divider());
                items.add(new TextLine(
                        Component.translatable("metallum.hud.metalfx_overlay.timing_note").getString(),
                        FrameBudget.COLOR_UNKNOWN
                ));
            }
        }

        int maxTextWidth = 0;
        int totalHeight = 0;
        for (int i = 0; i < items.size(); i++) {
            OverlayItem item = items.get(i);
            boolean last = i == items.size() - 1;
            maxTextWidth = Math.max(maxTextWidth, item.width(font));
            totalHeight += item.height(last);
        }
        int panelWidth = settings.frameGraphs() ? Math.max(GRAPH_MIN_WIDTH, maxTextWidth) : maxTextWidth;

        int x = 10;
        int y = 10;
        graphics.fill(x - 5, y - 5, x + panelWidth + 5, y + totalHeight + 4, 0xd0000000);
        graphics.fill(x - 5, y - 5, x + panelWidth + 5, y - 4, 0x40ffffff);
        graphics.fill(x - 5, y + totalHeight + 3, x + panelWidth + 5, y + totalHeight + 4, 0x40ffffff);
        graphics.fill(x - 5, y - 5, x - 4, y + totalHeight + 4, 0x40ffffff);
        graphics.fill(x + panelWidth + 4, y - 5, x + panelWidth + 5, y + totalHeight + 4, 0x40ffffff);

        int currentY = y;
        for (int i = 0; i < items.size(); i++) {
            OverlayItem item = items.get(i);
            boolean last = i == items.size() - 1;
            item.draw(graphics, font, x, currentY, panelWidth);
            currentY += item.height(last);
        }
    }

    private static String resolutionLabel(
            final int displayWidth,
            final int displayHeight,
            final MetalFxUpscaling.Dimensions dims
    ) {
        if (MetalFxUpscaling.isActive()) {
            String prefix = MetallumDrsController.isEnabled() ? "DRS" : "MetalFX";
            return String.format(
                    Locale.ROOT,
                    "%s: %dx%d (%.0f%%) → %dx%d [%s]",
                    prefix,
                    dims.renderWidth(), dims.renderHeight(), dims.actualWidthScale() * 100.0f,
                    dims.displayWidth(), dims.displayHeight(), MetalFxUpscaling.activeType().name()
            );
        }
        String prefix = MetallumDrsController.isEnabled() ? "DRS" : "Render";
        if (dims.renderWidth() != displayWidth || dims.renderHeight() != displayHeight) {
            return String.format(Locale.ROOT, "%s: %dx%d (%.0f%%) → %dx%d",
                    prefix, dims.renderWidth(), dims.renderHeight(),
                    100.0 * dims.renderWidth() / Math.max(displayWidth, 1),
                    displayWidth, displayHeight);
        }
        return String.format(Locale.ROOT, "%s: %dx%d (100%% Native)", prefix, displayWidth, displayHeight);
    }

    private static String formatCompactTiming(final String label, final float ms) {
        return ms > 0.0f
                ? String.format(Locale.ROOT, "%s: %.1f ms", label, ms)
                : label + ": —";
    }

    private sealed interface OverlayItem permits TextLine, Divider, GraphBlock {
        int width(Font font);
        int height(boolean last);
        void draw(GuiGraphicsExtractor graphics, Font font, int x, int y, int panelWidth);
    }

    private record TextLine(String text, int color) implements OverlayItem {
        @Override public int width(final Font font) {
            return font.width(this.text);
        }
        @Override public int height(final boolean last) {
            return last ? FONT_HEIGHT + 1 : 11;
        }
        @Override public void draw(final GuiGraphicsExtractor graphics, final Font font,
                                   final int x, final int y, final int panelWidth) {
            graphics.text(font, this.text, x, y, this.color, true);
        }
    }

    private record Divider() implements OverlayItem {
        @Override public int width(final Font font) {
            return 0;
        }
        @Override public int height(final boolean last) {
            return 6;
        }
        @Override public void draw(final GuiGraphicsExtractor graphics, final Font font,
                                   final int x, final int y, final int panelWidth) {
            graphics.fill(x, y + 2, x + panelWidth, y + 3, 0x30ffffff);
        }
    }

    private record GraphBlock(String title, int color, FrameTimeHistory history) implements OverlayItem {
        @Override public int width(final Font font) {
            return font.width(this.title);
        }
        @Override public int height(final boolean last) {
            return 11 + GRAPH_HEIGHT + (last ? 1 : 5);
        }
        @Override public void draw(final GuiGraphicsExtractor graphics, final Font font,
                                   final int x, final int y, final int panelWidth) {
            graphics.text(font, this.title, x, y, this.color, true);
            drawGraph(graphics, font, x, y + 11, panelWidth, GRAPH_HEIGHT, this.history);
        }
    }

    private static void drawGraph(
            final GuiGraphicsExtractor graphics,
            final Font font,
            final int x,
            final int y,
            final int width,
            final int height,
            final FrameTimeHistory history
    ) {
        // Graph box background and subtle border
        graphics.fill(x, y, x + width, y + height, 0x9010141c);
        graphics.fill(x, y, x + width, y + 1, 0x30ffffff);
        graphics.fill(x, y + height - 1, x + width, y + height, 0x30ffffff);
        graphics.fill(x, y, x + 1, y + height, 0x30ffffff);
        graphics.fill(x + width - 1, y, x + width, y + height, 0x30ffffff);

        // Budget lines: 33.3ms (30 FPS) at top (y), 16.7ms (60 FPS) at half (y + height / 2)
        int y60 = y + height / 2;
        for (int lx = x + 2; lx < x + width - 2; lx += 4) {
            graphics.fill(lx, y60, Math.min(lx + 2, x + width - 2), y60 + 1, 0x355BE37D);
        }
        for (int lx = x + 2; lx < x + width - 2; lx += 4) {
            graphics.fill(lx, y, Math.min(lx + 2, x + width - 2), y + 1, 0x35FFC94A);
        }

        // Budget guide text labels (faint on right side)
        graphics.text(font, "16.7ms", x + width - font.width("16.7ms") - 3, y60 - FONT_HEIGHT + 2, 0x505BE37D, false);

        if (!history.isEmpty()) {
            // Draw bars right-to-left (newest at right)
            int barWidth = 2;
            int maxBars = (width - 4) / barWidth;
            int barCount = Math.min(history.size(), maxBars);
            int rightX = x + width - 2;
            float fullScaleMs = FrameBudget.BUDGET_30_MS;

            for (int age = 0; age < barCount; age++) {
                float sampleMs = history.sampleAgo(age);
                int barX = rightX - (age + 1) * barWidth;
                int barHeight = Math.clamp(Math.round(sampleMs / fullScaleMs * height), 1, height);
                int barY = y + height - barHeight;
                int barColor = FrameBudget.color(sampleMs);
                graphics.fill(barX, barY, barX + barWidth, y + height, barColor);
            }
        } else {
            // The title reports unavailable timing. Leave the graph empty.
            graphics.fill(x + 2, y + height - 2, x + width - 2, y + height - 1, 0x258A8F98);
        }
    }

    private static String frameInterpolationLabel(
            final FrameInterpolationRuntimeStatus status
    ) {
        return switch (status.state()) {
            case DISABLED -> I18n.get("metallum.overlay.fi.off");
            case WARMING -> switch (status.reason()) {
                case AWAITING_PRODUCTION_SOURCE -> I18n.get("metallum.overlay.fi.waiting_for_world");
                case WAITING_FOR_FIXED_DISPLAY_CADENCE -> I18n.get("metallum.overlay.fi.waiting_for_refresh");
                case WAITING_FOR_STEADY_SOURCE_CADENCE -> I18n.get("metallum.overlay.fi.waiting_for_30");
                case ON_GLASS_CADENCE -> I18n.get("metallum.overlay.fi.recovering");
                default -> I18n.get("metallum.overlay.fi.measuring");
            };
            case ACTIVE -> I18n.get("metallum.overlay.fi.active");
            case UNAVAILABLE -> I18n.get(requiresRestartToRetry(status.reason())
                    ? "metallum.overlay.fi.real_only_restart" : "metallum.overlay.fi.real_only",
                    unavailableReason(status));
        };
    }

    private static String unavailableReason(
            final FrameInterpolationRuntimeStatus status
    ) {
        String key = switch (status.reason()) {
            case FRAME_INTERPOLATION_UNSUPPORTED -> "hardware";
            case TEMPORAL_UNSUPPORTED -> "temporal";
            case DISPLAY_SYNC_DISABLED -> "vsync";
            case DISPLAY_REFRESH_UNSUPPORTED -> "refresh";
            case ON_GLASS_CADENCE, ON_GLASS_TIMESTAMP -> "presentation";
            case WARMUP_TIMEOUT -> "retry_pending";
            case QUEUE_PRESSURE -> "queue_pressure";
            case ADAPTIVE_POLICY_REAL_ONLY -> "adaptive";
            case MANUAL_SOURCE_BUDGET -> "source_budget";
            case MANUAL_RETRY_PENDING -> "retry_pending";
            default -> "unavailable";
        };
        return I18n.get("metallum.overlay.fi.reason." + key);
    }

    private static boolean requiresRestartToRetry(
            final FrameInterpolationRuntimeStatus.Reason reason
    ) {
        return switch (reason) {
            case NATIVE_INTERPOLATOR_UNAVAILABLE, ON_GLASS_TIMESTAMP,
                    NATIVE_FACTORY_UNAVAILABLE, NATIVE_STATUS_INVALID -> true;
            case NONE, USER_DISABLED, MANUAL_SOURCE_BUDGET, MANUAL_RETRY_PENDING,
                    ON_GLASS_CADENCE, WARMUP_TIMEOUT, QUEUE_PRESSURE,
                    AWAITING_PRODUCTION_SOURCE, WAITING_FOR_FIXED_DISPLAY_CADENCE,
                    WAITING_FOR_STEADY_SOURCE_CADENCE, ADAPTIVE_POLICY_REAL_ONLY,
                    MEASURING_ON_GLASS,
                    FRAME_INTERPOLATION_UNSUPPORTED, TEMPORAL_UNSUPPORTED,
                    NATIVE_PROFILE_UNVALIDATED, DISPLAY_SYNC_DISABLED,
                    DISPLAY_REFRESH_UNSUPPORTED, COORDINATOR_NOT_INSTALLED -> false;
        };
    }
}
