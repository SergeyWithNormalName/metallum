package com.metallum.client.gui.style;

import com.metallum.Metallum;
import com.metallum.client.metal.render.MetalDevice;
import com.metallum.client.renderer.style.ResolvedStyleFrame;
import com.metallum.client.renderer.style.VisualStyleDefinition;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.Objects;

/**
 * Native GPU-to-GPU Style Editor preview renderer:
 * <ul>
 *     <li>In {@link PreviewSourceMode#WORLD}, composites the clean live world frame captured before menu blur
 *     with pixel-accurate UV Split-Screen against the cached Base capture.</li>
 *     <li>In {@link PreviewSourceMode#SCENE} (main menu or manual Scene toggle), raycasts a 3D Minecraft block diorama
 *     using the active {@code blocks} atlas texture and full live style/color-grading/LUT state.</li>
 * </ul>
 */
public final class MetalStylePreviewRenderer implements StylePreviewRenderer, AutoCloseable {
    private final StaticCategoryPreviewRenderer fallback = new StaticCategoryPreviewRenderer();
    private final BlockAtlasPreviewData atlasPreviewData = new BlockAtlasPreviewData();
    private final StylePreviewUniformsAbi.RenderScheduleTracker scheduleTracker =
            new StylePreviewUniformsAbi.RenderScheduleTracker();
    private final long animationEpochNanos = System.nanoTime();

    private Arena uniformArena;
    private MemorySegment uniformBuffer;
    private GpuTexture previewTexture;
    private GpuTextureView previewTextureView;
    private MetalDevice boundDevice;
    private boolean nativeFailedLogged;

    @Override
    public void render(
            final GuiGraphicsExtractor graphics,
            final int x,
            final int y,
            final int width,
            final int height,
            final StyleCategory category,
            final PreviewCondition condition,
            final StyleDraft draft,
            final float partialTick
    ) {
        render(graphics, x, y, width, height, category, condition, draft, CompareState.OFF, PreviewSourceMode.SCENE, partialTick);
    }

    @Override
    public void render(
            final GuiGraphicsExtractor graphics,
            final int x,
            final int y,
            final int width,
            final int height,
            final StyleCategory category,
            final PreviewCondition condition,
            final StyleDraft draft,
            final CompareState compare,
            final float partialTick
    ) {
        render(graphics, x, y, width, height, category, condition, draft, compare, PreviewSourceMode.SCENE, partialTick);
    }

    @Override
    public void render(
            final GuiGraphicsExtractor graphics,
            final int x,
            final int y,
            final int width,
            final int height,
            final StyleCategory category,
            final PreviewCondition condition,
            final StyleDraft draft,
            final CompareState compare,
            final PreviewSourceMode sourceMode,
            final float partialTick
    ) {
        if (width <= 2 || height <= 2 || draft == null) {
            return;
        }
        CompareState safeCompare = compare != null ? compare : CompareState.OFF;
        PreviewSourceMode safeMode = sourceMode != null ? sourceMode : PreviewSourceMode.SCENE;
        MetalDevice device = MetalDevice.getInstance();
        if (device == null || !RenderSystem.isOnRenderThread()) {
            fallback.render(graphics, x, y, width, height, category, condition, draft, safeCompare, partialTick);
            return;
        }

        if (safeMode == PreviewSourceMode.WORLD && tryRenderLiveWorldPreview(graphics, x, y, width, height, safeCompare)) {
            return;
        }

        if (ensureResources(device)) {
            long nowNanos = System.nanoTime();
            boolean hasValidTarget = previewTexture != null && !previewTexture.isClosed()
                    && previewTextureView != null && !previewTextureView.isClosed();
            if (scheduleTracker.shouldRender(
                    category, condition, draft, safeCompare.enabled(), safeCompare.splitPos(), nowNanos, hasValidTarget
            )) {
                if (encodePreviewFrame(device, category, condition, draft, safeCompare, nowNanos)) {
                    scheduleTracker.recordRendered(
                            category, condition, draft, safeCompare.enabled(), safeCompare.splitPos(), nowNanos
                    );
                } else {
                    if (!nativeFailedLogged) {
                        nativeFailedLogged = true;
                        Metallum.LOGGER.warn("Metal style preview fell back to static category preview renderer");
                    }
                    fallback.render(graphics, x, y, width, height, category, condition, draft, safeCompare, partialTick);
                    return;
                }
            }
            GpuSampler sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
            graphics.blit(
                    previewTextureView,
                    sampler,
                    x, y,
                    x + width, y + height,
                    0.0f, 1.0f,
                    0.0f, 1.0f
            );
            graphics.outline(x, y, width, height, 0x90FFFFFF);
            return;
        }

        fallback.render(graphics, x, y, width, height, category, condition, draft, safeCompare, partialTick);
    }

    private boolean tryRenderLiveWorldPreview(
            final GuiGraphicsExtractor graphics,
            final int x,
            final int y,
            final int width,
            final int height,
            final CompareState compare
    ) {
        LiveWorldPreviewCapturer capturer = LiveWorldPreviewCapturer.instance();
        GpuTextureView draftView = capturer.draftTextureView();
        if (draftView == null) {
            return false;
        }
        GpuSampler sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
        GpuTextureView baseView = compare.enabled() ? capturer.baseTextureView() : null;
        if (compare.enabled() && baseView != null) {
            float splitU = compare.splitPos();
            int sx = StylePreviewWidget.splitX(x, width, splitU);
            graphics.blit(baseView, sampler, x, y, sx, y + height, 0.0f, splitU, 0.0f, 1.0f);
            graphics.blit(draftView, sampler, sx, y, x + width, y + height, splitU, 1.0f, 0.0f, 1.0f);
        } else {
            graphics.blit(draftView, sampler, x, y, x + width, y + height, 0.0f, 1.0f, 0.0f, 1.0f);
        }
        graphics.outline(x, y, width, height, 0x90FFFFFF);
        return true;
    }

    private boolean ensureResources(final MetalDevice device) {
        if (this.boundDevice != device) {
            releaseGpuTargetsOnly();
            this.boundDevice = device;
            this.scheduleTracker.invalidate();
        }
        if (this.uniformArena == null || this.uniformBuffer == null) {
            this.uniformArena = Arena.ofConfined();
            this.uniformBuffer = this.uniformArena.allocate(StylePreviewUniformsAbi.TOTAL_BYTES, 16);
        }
        if (this.previewTexture == null || this.previewTexture.isClosed()) {
            try {
                this.previewTexture = device.createTexture(
                        "Metallum Style Preview 480x270",
                        GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_RENDER_ATTACHMENT,
                        GpuFormat.RGBA8_UNORM,
                        StylePreviewUniformsAbi.PREVIEW_WIDTH,
                        StylePreviewUniformsAbi.PREVIEW_HEIGHT,
                        1,
                        1
                );
                this.previewTextureView = device.createTextureView(this.previewTexture);
                this.scheduleTracker.invalidate();
            } catch (RuntimeException exception) {
                releaseGpuTargetsOnly();
                if (!nativeFailedLogged) {
                    nativeFailedLogged = true;
                    Metallum.LOGGER.warn("Failed to allocate GPU resources for Metal style preview", exception);
                }
                return false;
            }
        }
        return this.previewTexture != null && !this.previewTexture.isClosed()
                && this.previewTextureView != null && !this.previewTextureView.isClosed();
    }

    private boolean encodePreviewFrame(
            final MetalDevice device,
            final StyleCategory category,
            final PreviewCondition condition,
            final StyleDraft draft,
            final CompareState compare,
            final long nowNanos
    ) {
        ResolvedStyleFrame baseFrame = StylePreviewUniformsAbi.resolvePreviewFrame(
                category,
                condition,
                VisualStyleDefinition.applySunsetWarmth(draft.parentProfile(), draft.parentPostProcess().sunsetWarmth()),
                draft.parentPostProcess().colorGrading(),
                draft.parentOverrides()
        );
        ResolvedStyleFrame draftFrame = StylePreviewUniformsAbi.resolvePreviewFrame(
                category,
                condition,
                draft.effectiveProfile(),
                draft.colorGrading(),
                draft.overrides()
        );
        float timeSeconds = (float) ((nowNanos - animationEpochNanos) * 1.0e-9);
        StylePreviewUniformsAbi.packUniforms(
                this.uniformBuffer,
                category,
                condition,
                timeSeconds,
                compare.enabled(),
                compare.splitPos(),
                baseFrame,
                draft.parentPostProcess(),
                draftFrame,
                draft.postProcess()
        );
        long baseLutKey = compare.enabled()
                ? device.ensurePreviewLutCachedOnRenderThread(baseFrame.colorGrading().lutId())
                : 0L;
        long draftLutKey = device.ensurePreviewLutCachedOnRenderThread(draftFrame.colorGrading().lutId());
        GpuTexture blockAtlas = atlasPreviewData.resolveAtlasTexture();
        MemorySegment atlasRects = blockAtlas != null ? atlasPreviewData.rectsSegment() : null;
        return device.renderStylePreviewOnRenderThread(
                this.previewTexture,
                this.uniformBuffer,
                StylePreviewUniformsAbi.TOTAL_BYTES,
                baseLutKey,
                draftLutKey,
                blockAtlas,
                atlasRects,
                BlockAtlasPreviewData.RECT_TABLE_BYTES
        );
    }

    public boolean isDirtyForTest(
            final StyleCategory category,
            final PreviewCondition condition,
            final StyleDraft draft,
            final CompareState compare,
            final long nowNanos
    ) {
        Objects.requireNonNull(draft, "draft");
        return scheduleTracker.shouldRender(
                category,
                condition,
                draft,
                compare != null && compare.enabled(),
                compare != null ? compare.splitPos() : 0.5f,
                nowNanos,
                true
        );
    }

    private void releaseGpuTargetsOnly() {
        if (this.previewTextureView != null) {
            if (!this.previewTextureView.isClosed()) {
                this.previewTextureView.close();
            }
            this.previewTextureView = null;
        }
        if (this.previewTexture != null) {
            if (!this.previewTexture.isClosed()) {
                this.previewTexture.close();
            }
            this.previewTexture = null;
        }
    }

    @Override
    public void close() {
        releaseGpuTargetsOnly();
        this.atlasPreviewData.close();
        this.boundDevice = null;
        this.scheduleTracker.invalidate();
        if (this.uniformArena != null) {
            this.uniformArena.close();
            this.uniformArena = null;
            this.uniformBuffer = null;
        }
    }
}
