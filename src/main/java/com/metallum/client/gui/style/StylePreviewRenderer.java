package com.metallum.client.gui.style;

import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * Pluggable preview renderer for the Style Editor's left-column 16:9 card.
 * Backed on macOS Metal by {@link MetalStylePreviewRenderer}, with automatic fallback to
 * {@link StaticCategoryPreviewRenderer} in headless/test or non-Metal runs.
 */
public interface StylePreviewRenderer {
    record CompareState(boolean enabled, float splitPos) {
        public static final CompareState OFF = new CompareState(false, 0.5f);

        public CompareState {
            splitPos = Math.clamp(Float.isFinite(splitPos) ? splitPos : 0.5f, 0.05f, 0.95f);
        }
    }

    void render(
            GuiGraphicsExtractor graphics,
            int x,
            int y,
            int width,
            int height,
            StyleCategory category,
            PreviewCondition condition,
            StyleDraft draft,
            float partialTick
    );

    default void render(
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
        render(graphics, x, y, width, height, category, condition, draft, partialTick);
    }

    default void render(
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
        render(graphics, x, y, width, height, category, condition, draft, compare, partialTick);
    }

    default void close() {
    }
}
