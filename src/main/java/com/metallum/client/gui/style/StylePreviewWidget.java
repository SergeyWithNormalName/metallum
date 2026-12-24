package com.metallum.client.gui.style;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Interactive 16:9 preview widget backed by {@link StylePreviewRenderer}:
 * displays either live clean world captures ({@link PreviewSourceMode#WORLD}) or the 3D Metal
 * diorama ({@link PreviewSourceMode#SCENE}), with a draggable Before/After split-screen divider
 * and a top-left {@code [World / Scene]} toggle when in a loaded world.
 */
public final class StylePreviewWidget extends AbstractWidget {
    public static final float MIN_SPLIT = 0.05f;
    public static final float MAX_SPLIT = 0.95f;
    private static final int TOGGLE_PAD_X = 4;
    private static final int TOGGLE_HEIGHT = 13;

    /** Shared comparison state preserved across {@code host.rebuild()} layout refreshes. */
    public static final class CompareModel {
        private boolean enabled;
        private float splitPos = 0.5f;

        public boolean enabled() {
            return enabled;
        }

        public float splitPos() {
            return splitPos;
        }

        public void toggle() {
            enabled = !enabled;
            if (enabled && (splitPos < MIN_SPLIT || splitPos > MAX_SPLIT)) {
                splitPos = 0.5f;
            }
        }

        public void setSplitPos(final float candidate) {
            this.splitPos = clampSplitPos(candidate);
        }

        public StylePreviewRenderer.CompareState toCompareState() {
            return new StylePreviewRenderer.CompareState(enabled, splitPos);
        }
    }

    private final StylePreviewRenderer renderer;
    private final Supplier<StyleCategory> categorySupplier;
    private final Supplier<PreviewCondition> conditionSupplier;
    private final Supplier<StyleDraft> draftSupplier;
    private final CompareModel compareModel;
    private final BooleanSupplier worldLoadedSupplier;
    private final Supplier<PreviewSourceMode> sourceModeSupplier;
    private final Runnable onToggleSourceMode;
    private final Supplier<Component> worldHintSupplier;
    private final Runnable onCompareToggled;
    private boolean draggingSplit;

    public StylePreviewWidget(
            final int x,
            final int y,
            final int width,
            final int height,
            final StylePreviewRenderer renderer,
            final Supplier<StyleCategory> categorySupplier,
            final Supplier<PreviewCondition> conditionSupplier,
            final Supplier<StyleDraft> draftSupplier,
            final CompareModel compareModel
    ) {
        this(
                x, y, width, height, renderer,
                categorySupplier, conditionSupplier, draftSupplier, compareModel,
                () -> false, () -> PreviewSourceMode.SCENE, () -> { }, () -> null, () -> { }
        );
    }

    public StylePreviewWidget(
            final int x,
            final int y,
            final int width,
            final int height,
            final StylePreviewRenderer renderer,
            final Supplier<StyleCategory> categorySupplier,
            final Supplier<PreviewCondition> conditionSupplier,
            final Supplier<StyleDraft> draftSupplier,
            final CompareModel compareModel,
            final BooleanSupplier worldLoadedSupplier,
            final Supplier<PreviewSourceMode> sourceModeSupplier,
            final Runnable onToggleSourceMode,
            final Supplier<Component> worldHintSupplier,
            final Runnable onCompareToggled
    ) {
        super(x, y, width, height, Component.translatable("metallum.presets.preview.title"));
        this.renderer = Objects.requireNonNull(renderer, "renderer");
        this.categorySupplier = Objects.requireNonNull(categorySupplier, "categorySupplier");
        this.conditionSupplier = Objects.requireNonNull(conditionSupplier, "conditionSupplier");
        this.draftSupplier = Objects.requireNonNull(draftSupplier, "draftSupplier");
        this.compareModel = compareModel != null ? compareModel : new CompareModel();
        this.worldLoadedSupplier = worldLoadedSupplier != null ? worldLoadedSupplier : () -> false;
        this.sourceModeSupplier = sourceModeSupplier != null ? sourceModeSupplier : () -> PreviewSourceMode.SCENE;
        this.onToggleSourceMode = onToggleSourceMode != null ? onToggleSourceMode : () -> { };
        this.worldHintSupplier = worldHintSupplier != null ? worldHintSupplier : () -> null;
        this.onCompareToggled = onCompareToggled != null ? onCompareToggled : () -> { };
    }

    public static float clampSplitPos(final float value) {
        if (!Float.isFinite(value)) {
            return 0.5f;
        }
        return Math.clamp(value, MIN_SPLIT, MAX_SPLIT);
    }

    public static int splitX(final int x, final int width, final float splitPos) {
        int clampedW = Math.max(1, width);
        int offset = Math.round(clampSplitPos(splitPos) * clampedW);
        return x + Math.clamp(offset, 1, Math.max(1, clampedW - 1));
    }

    public static float computeSplitFromMouse(final double mouseX, final int x, final int width) {
        int safeW = Math.max(1, width);
        return clampSplitPos((float) ((mouseX - x) / safeW));
    }

    public static boolean canFitLabel(final int availableWidth, final int labelWidth) {
        return labelWidth > 0 && availableWidth >= labelWidth + 8;
    }

    @Override
    protected void extractWidgetRenderState(
            final GuiGraphicsExtractor graphics,
            final int mouseX,
            final int mouseY,
            final float partialTick
    ) {
        int x = getX();
        int y = getY();
        int w = getWidth();
        int h = getHeight();
        StyleCategory category = categorySupplier.get();
        PreviewCondition condition = conditionSupplier.get();
        StyleDraft draft = draftSupplier.get();
        boolean worldLoaded = worldLoadedSupplier.getAsBoolean();
        PreviewSourceMode sourceMode = PreviewSourceMode.resolveEffective(worldLoaded, sourceModeSupplier.get());

        renderer.render(
                graphics,
                x,
                y,
                w,
                h,
                category,
                condition,
                draft,
                compareModel.toCompareState(),
                sourceMode,
                partialTick
        );

        Font font = Minecraft.getInstance().font;
        boolean hoveredCompare = isOverCompareButton(mouseX, mouseY, font);
        boolean hoveredSource = worldLoaded && isOverSourceButton(mouseX, mouseY, font, sourceMode);
        if (hoveredSource) {
            setTooltip(Tooltip.create(Component.translatable("metallum.presets.source.tooltip")));
        } else if (hoveredCompare) {
            setTooltip(Tooltip.create(Component.translatable("metallum.presets.compare.tooltip")));
        } else {
            setTooltip(null);
        }

        if (compareModel.enabled()) {
            renderSplitOverlay(graphics, font, mouseX, mouseY, x, y, w, h);
        }
        if (worldLoaded) {
            renderSourceToggleButton(graphics, font, x, y, w, sourceMode, hoveredSource);
        }
        renderCompareToggleButton(graphics, font, x, y, w, hoveredCompare);

        Component worldHint = worldHintSupplier.get();
        if (worldHint != null && font != null && h >= 54) {
            renderWorldHintBadge(graphics, font, x, y, w, worldLoaded ? y + 20 : y + 4, worldHint);
        }
    }

    private void renderWorldHintBadge(
            final GuiGraphicsExtractor graphics,
            final Font font,
            final int x,
            final int y,
            final int w,
            final int badgeY,
            final Component hint
    ) {
        int maxW = Math.max(40, w - 8);
        String raw = hint.getString();
        String text = font.width(raw) <= maxW - 8
                ? raw
                : font.plainSubstrByWidth(raw, Math.max(0, maxW - 8 - font.width("…"))) + "…";
        int bw = Math.min(maxW, font.width(text) + 8);
        int bx = x + 4;
        graphics.fill(bx, badgeY, bx + bw, badgeY + font.lineHeight + 4, 0xB8101218);
        graphics.outline(bx, badgeY, bw, font.lineHeight + 4, 0x709BB4D0);
        graphics.text(font, text, bx + 4, badgeY + 2, 0xFFD4E2F2);
    }

    private void renderSplitOverlay(
            final GuiGraphicsExtractor graphics,
            final Font font,
            final int mouseX,
            final int mouseY,
            final int x,
            final int y,
            final int w,
            final int h
    ) {
        int sx = splitX(x, w, compareModel.splitPos());
        graphics.fill(sx + 1, y + 1, Math.min(x + w - 1, sx + 2), y + h - 1, 0xA0000000);
        graphics.fill(sx, y + 1, sx + 1, y + h - 1, 0xF0FFFFFF);

        int handleW = 18;
        int handleH = 14;
        int hx = Math.clamp(sx - handleW / 2, x + 2, Math.max(x + 2, x + w - handleW - 2));
        int hy = y + (h - handleH) / 2;
        boolean handleHot = draggingSplit
                || (mouseX >= hx && mouseX <= hx + handleW && mouseY >= hy && mouseY <= hy + handleH);
        int handleBg = handleHot ? 0xD8202632 : 0xB8101218;
        int handleBorder = handleHot ? 0xFFFFD24A : 0xD0FFFFFF;
        graphics.fill(hx, hy, hx + handleW, hy + handleH, handleBg);
        graphics.outline(hx, hy, handleW, handleH, handleBorder);
        graphics.centeredText(font, "<|>", hx + handleW / 2, hy + (handleH - font.lineHeight) / 2 + 1,
                handleHot ? 0xFFFFE588 : 0xFFFFFFFF);

        int leftW = sx - x;
        int rightW = (x + w) - sx;
        Component baseLabel = Component.translatable("metallum.presets.compare.base");
        Component currentLabel = Component.translatable("metallum.presets.compare.current");
        int baseW = font.width(baseLabel);
        int currW = font.width(currentLabel);
        int labelY = y + h - font.lineHeight - 4;
        if (canFitLabel(leftW, baseW)) {
            graphics.fill(x + 2, labelY - 2, x + 6 + baseW, labelY + font.lineHeight + 1, 0x90000000);
            graphics.text(font, baseLabel, x + 4, labelY, 0xFFE8ECF4);
        }
        if (canFitLabel(rightW, currW)) {
            int cx = x + w - currW - 4;
            graphics.fill(cx - 2, labelY - 2, x + w - 2, labelY + font.lineHeight + 1, 0x90000000);
            graphics.text(font, currentLabel, cx, labelY, 0xFFFFE588);
        }
    }

    private void renderSourceToggleButton(
            final GuiGraphicsExtractor graphics,
            final Font font,
            final int x,
            final int y,
            final int w,
            final PreviewSourceMode mode,
            final boolean hovered
    ) {
        Component label = Component.translatable(mode.translationKey());
        int btnW = sourceButtonWidth(font, label, w);
        int bx = x + 4;
        int by = y + 4;
        boolean world = mode == PreviewSourceMode.WORLD;
        int bg = hovered ? 0xCC1B1F28 : (world ? 0xC814221E : 0xAA101218);
        int border = hovered ? 0xFFFFFFFF : (world ? 0xFF66D99A : 0x90FFD24A);
        int textColor = world ? 0xFF9DF2C2 : 0xFFFFE588;
        graphics.fill(bx, by, bx + btnW, by + TOGGLE_HEIGHT, bg);
        graphics.outline(bx, by, btnW, TOGGLE_HEIGHT, border);
        graphics.centeredText(font, label, bx + btnW / 2, by + (TOGGLE_HEIGHT - font.lineHeight) / 2 + 1, textColor);
    }

    private void renderCompareToggleButton(
            final GuiGraphicsExtractor graphics,
            final Font font,
            final int x,
            final int y,
            final int w,
            final boolean hovered
    ) {
        Component label = Component.translatable("metallum.presets.compare.toggle");
        int btnW = compareButtonWidth(font, label, w);
        int bx = x + w - btnW - 4;
        int by = y + 4;
        boolean on = compareModel.enabled();
        int bg = on ? 0xD81E2430 : (hovered ? 0xCC1B1F28 : 0xAA101218);
        int border = hovered ? 0xFFFFFFFF : (on ? 0xFFFFD24A : 0x80FFFFFF);
        int textColor = on ? 0xFFFFE588 : 0xFFE6EAF2;
        graphics.fill(bx, by, bx + btnW, by + TOGGLE_HEIGHT, bg);
        graphics.outline(bx, by, btnW, TOGGLE_HEIGHT, border);
        graphics.centeredText(font, label, bx + btnW / 2, by + (TOGGLE_HEIGHT - font.lineHeight) / 2 + 1, textColor);
    }

    private static int sourceButtonWidth(final Font font, final Component label, final int widgetW) {
        return Math.min(Math.max(34, font.width(label) + TOGGLE_PAD_X * 2), Math.max(34, widgetW / 2 - 8));
    }

    private static int compareButtonWidth(final Font font, final Component label, final int widgetW) {
        return Math.min(Math.max(36, font.width(label) + TOGGLE_PAD_X * 2), Math.max(36, widgetW / 2 - 4));
    }

    private boolean isOverSourceButton(
            final double mouseX,
            final double mouseY,
            final Font font,
            final PreviewSourceMode mode
    ) {
        if (font == null) {
            return false;
        }
        Component label = Component.translatable(mode.translationKey());
        int btnW = sourceButtonWidth(font, label, getWidth());
        int bx = getX() + 4;
        int by = getY() + 4;
        return mouseX >= bx && mouseX <= bx + btnW && mouseY >= by && mouseY <= by + TOGGLE_HEIGHT;
    }

    private boolean isOverCompareButton(final double mouseX, final double mouseY, final Font font) {
        if (font == null) {
            return false;
        }
        Component label = Component.translatable("metallum.presets.compare.toggle");
        int btnW = compareButtonWidth(font, label, getWidth());
        int bx = getX() + getWidth() - btnW - 4;
        int by = getY() + 4;
        return mouseX >= bx && mouseX <= bx + btnW && mouseY >= by && mouseY <= by + TOGGLE_HEIGHT;
    }

    @Override
    public void onClick(final MouseButtonEvent event, final boolean isDoubleClick) {
        if (!active || !visible) {
            return;
        }
        Font font = Minecraft.getInstance().font;
        boolean worldLoaded = worldLoadedSupplier.getAsBoolean();
        PreviewSourceMode mode = PreviewSourceMode.resolveEffective(worldLoaded, sourceModeSupplier.get());
        if (worldLoaded && isOverSourceButton(event.x(), event.y(), font, mode)) {
            draggingSplit = false;
            onToggleSourceMode.run();
            return;
        }
        if (isOverCompareButton(event.x(), event.y(), font)) {
            draggingSplit = false;
            compareModel.toggle();
            onCompareToggled.run();
            return;
        }
        if (compareModel.enabled()) {
            draggingSplit = true;
            compareModel.setSplitPos(computeSplitFromMouse(event.x(), getX(), getWidth()));
        }
    }

    @Override
    protected void onDrag(final MouseButtonEvent event, final double dragX, final double dragY) {
        if (draggingSplit && compareModel.enabled()) {
            compareModel.setSplitPos(computeSplitFromMouse(event.x(), getX(), getWidth()));
        }
    }

    @Override
    public void onRelease(final MouseButtonEvent event) {
        draggingSplit = false;
    }

    @Override
    protected void updateWidgetNarration(final NarrationElementOutput narration) {
        defaultButtonNarrationText(narration);
    }
}
