package com.metallum.client.gui.style;

import com.metallum.client.renderer.style.LinearColor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.InputWithModifiers;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Scrollable single-parameter-per-row list for the Style Editor's right column.
 * Supports SLIDER, TOGGLE, CYCLE, COLOR, and RESOURCE_PICKER controls plus per-parameter reset.
 */
public final class StyleControlList extends ContainerObjectSelectionList<StyleControlList.Entry> {
    public static final int ROW_HEIGHT = 24;
    public static final int SECTION_HEIGHT = 18;
    private static final int RESET_BUTTON_SIZE = 20;
    private static final int COLUMN_GAP = 4;

    public interface Host {
        StyleDraft draft();
        void applyDraft(StyleDraft next);
        void resetParameter(StyleParameterSpec<?> spec);
        void openColorPicker(StyleParameterSpec<LinearColor> spec);
        void openResourcePicker(StyleParameterSpec<String> spec);
        void onSliderDragState(StyleParameterSpec<?> spec, boolean dragging);
        boolean isPeekMode();
        default boolean hasExternalFooterSeparator() {
            return false;
        }
    }

    private final Font font;
    private final Host host;
    private final List<ParameterEntry> parameterEntries = new ArrayList<>();
    private final Supplier<Boolean> suppressBackground;

    public StyleControlList(
            final Minecraft minecraft,
            final Font font,
            final int x,
            final int y,
            final int width,
            final int height,
            final Host host
    ) {
        super(minecraft, width, height, y, ROW_HEIGHT);
        setX(x);
        this.font = Objects.requireNonNull(font, "font");
        this.host = Objects.requireNonNull(host, "host");
        this.suppressBackground = host::isPeekMode;
        this.centerListVertically = false;
    }

    public void populate(final List<StyleParameterSpec<?>> specs) {
        clearEntries();
        parameterEntries.clear();
        if (specs.isEmpty()) {
            addEntry(new EmptyEntry(font), ROW_HEIGHT * 2);
            return;
        }
        String lastSection = null;
        for (StyleParameterSpec<?> spec : specs) {
            if (!Objects.equals(lastSection, spec.sectionKey())) {
                if (lastSection != null) {
                    addEntry(new SpacerEntry(), 8);
                }
                addEntry(new SectionEntry(font, Component.translatable(spec.sectionKey())), SECTION_HEIGHT);
                lastSection = spec.sectionKey();
            }
            ParameterEntry entry = new ParameterEntry(font, host, spec);
            parameterEntries.add(entry);
            addEntry(entry, ROW_HEIGHT);
        }
    }

    public void refreshFromDraft() {
        for (ParameterEntry entry : parameterEntries) {
            entry.refresh();
        }
    }

    @Override
    public int getRowLeft() {
        return getX() + 2;
    }

    @Override
    public int getRowWidth() {
        return Math.max(80, getWidth() - 12);
    }

    @Override
    protected int scrollBarX() {
        return getX() + getWidth() - scrollbarWidth() - 1;
    }

    @Override
    protected void extractListBackground(final GuiGraphicsExtractor graphics) {
        if (suppressBackground.get()) {
            return;
        }
        super.extractListBackground(graphics);
    }

    @Override
    protected void extractListSeparators(final GuiGraphicsExtractor graphics) {
        if (suppressBackground.get()) {
            return;
        }
        if (!host.hasExternalFooterSeparator()) {
            super.extractListSeparators(graphics);
            return;
        }
        Identifier headerSeparator = minecraft.level == null
                ? Screen.HEADER_SEPARATOR
                : Screen.INWORLD_HEADER_SEPARATOR;
        graphics.blit(RenderPipelines.GUI_TEXTURED, headerSeparator, getX(), getY() - 2,
                0.0F, 0.0F, getWidth(), 2, 32, 2);
    }

    /** Creates an isolated slider widget bound to one float parameter (reused in the peek strip). */
    public static AbstractSliderButton createSliderWidget(
            final int width,
            final StyleParameterSpec<Float> spec,
            final Host host
    ) {
        float min = spec.min();
        float max = spec.max();
        float span = Math.max(1.0e-5f, max - min);
        float initial = spec.get(host.draft());
        double normalized = Math.clamp((initial - min) / span, 0.0, 1.0);
        return new SpecSlider(width, spec, host, min, max, span, normalized);
    }

    private static final class SpecSlider extends AbstractSliderButton {
        private final StyleParameterSpec<Float> spec;
        private final Host host;
        private final float min;
        private final float max;
        private final float span;

        private SpecSlider(
                final int width,
                final StyleParameterSpec<Float> spec,
                final Host host,
                final float min,
                final float max,
                final float span,
                final double initialNormalized
        ) {
            super(0, 0, width, 20, spec.formatValue(spec.get(host.draft())), initialNormalized);
            this.spec = spec;
            this.host = host;
            this.min = min;
            this.max = max;
            this.span = span;
        }

        private void syncFromDraft() {
            float current = spec.get(host.draft());
            this.value = Math.clamp((current - min) / span, 0.0, 1.0);
            updateMessage();
        }

        @Override
        protected void updateMessage() {
            float current = spec.get(host.draft());
            setMessage(spec.formatValue(current));
        }

        @Override
        protected void applyValue() {
            float raw = min + (float) this.value * span;
            float step = Math.max(1.0e-4f, spec.step());
            float snapped = Math.round(raw / step) * step;
            float roundScale = step < 0.01f ? 1000.0f : 100.0f;
            snapped = Math.clamp(Math.round(snapped * roundScale) / roundScale, min, max);
            host.applyDraft(spec.set(host.draft(), snapped));
            updateMessage();
        }

        @Override
        public void onClick(final MouseButtonEvent event, final boolean isDoubleClick) {
            if (active) {
                host.onSliderDragState(spec, true);
            }
            super.onClick(event, isDoubleClick);
        }

        @Override
        protected void onDrag(final MouseButtonEvent event, final double dragX, final double dragY) {
            if (active) {
                host.onSliderDragState(spec, true);
            }
            super.onDrag(event, dragX, dragY);
        }

        @Override
        public void onRelease(final MouseButtonEvent event) {
            super.onRelease(event);
            host.onSliderDragState(spec, false);
        }
    }

    public abstract static class Entry extends ContainerObjectSelectionList.Entry<Entry> {
    }

    private static final class SpacerEntry extends Entry {
        @Override
        public void extractContent(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY,
                                   final boolean hovered, final float partialTick) {
        }

        @Override
        public List<? extends GuiEventListener> children() {
            return List.of();
        }

        @Override
        public List<? extends NarratableEntry> narratables() {
            return List.of();
        }
    }

    private static final class EmptyEntry extends Entry {
        private final Font font;

        private EmptyEntry(final Font font) {
            this.font = font;
        }

        @Override
        public void extractContent(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY,
                                   final boolean hovered, final float partialTick) {
            Component text = Component.translatable("metallum.presets.empty_filter");
            int y = getContentY() + Math.max(0, (getContentHeight() - font.lineHeight) / 2);
            graphics.centeredText(font, text, getContentX() + getContentWidth() / 2, y, 0xFF9E9E9E);
        }

        @Override
        public List<? extends GuiEventListener> children() {
            return List.of();
        }

        @Override
        public List<? extends NarratableEntry> narratables() {
            return List.of();
        }
    }

    private static final class SectionEntry extends Entry {
        private final Font font;
        private final Component title;

        private SectionEntry(final Font font, final Component title) {
            this.font = font;
            this.title = title;
        }

        @Override
        public void extractContent(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY,
                                   final boolean hovered, final float partialTick) {
            drawSectionDivider(graphics, font, title, getContentX(), getContentWidth(),
                    getContentY(), getContentHeight());
        }

        @Override
        public List<? extends GuiEventListener> children() {
            return List.of();
        }

        @Override
        public List<? extends NarratableEntry> narratables() {
            return List.of();
        }
    }

    public static void drawSectionDivider(
            final GuiGraphicsExtractor graphics,
            final Font font,
            final Component title,
            final int left,
            final int width,
            final int top,
            final int height
    ) {
        int centerX = left + width / 2;
        int textY = top + Math.max(0, (height - font.lineHeight) / 2);
        int lineY = textY + font.lineHeight / 2;
        int halfTextWidth = font.width(title) / 2;
        int dividerGap = 8;
        int lineLeftEnd = centerX - halfTextWidth - dividerGap;
        int lineRightStart = centerX + halfTextWidth + dividerGap;
        if (lineLeftEnd > left) {
            graphics.fill(left, lineY, lineLeftEnd, lineY + 1, 0x38FFFFFF);
        }
        if (lineRightStart < left + width) {
            graphics.fill(lineRightStart, lineY, left + width, lineY + 1, 0x38FFFFFF);
        }
        graphics.centeredText(font, title, centerX, textY, 0xFFE8E8E8);
    }

    private static final class ParameterEntry extends Entry {
        private final Font font;
        private final Host host;
        private final StyleParameterSpec<?> spec;
        private final AbstractWidget control;
        private final Button resetButton;
        private final List<AbstractWidget> children;

        private ParameterEntry(final Font font, final Host host, final StyleParameterSpec<?> spec) {
            this.font = font;
            this.host = host;
            this.spec = spec;
            this.control = createControl(font, host, spec);
            this.resetButton = Button.builder(Component.literal("↺"), ignored -> {
                host.resetParameter(spec);
                refresh();
            }).bounds(0, 0, RESET_BUTTON_SIZE, 20).build();
            this.resetButton.setTooltip(Tooltip.create(Component.translatable("metallum.presets.reset_param.tooltip")));
            this.children = List.of(this.control, this.resetButton);
            refresh();
        }

        @SuppressWarnings("unchecked")
        private static AbstractWidget createControl(
                final Font font,
                final Host host,
                final StyleParameterSpec<?> spec
        ) {
            return switch (spec.controlType()) {
                case SLIDER -> createSliderWidget(120, (StyleParameterSpec<Float>) spec, host);
                case TOGGLE -> {
                    StyleParameterSpec<Boolean> boolSpec = (StyleParameterSpec<Boolean>) spec;
                    yield new CompactCheckbox(font, boolSpec.get(host.draft()), selected -> {
                        host.applyDraft(boolSpec.set(host.draft(), selected));
                    });
                }
                case CYCLE -> {
                    StyleParameterSpec<Object> cycleSpec = (StyleParameterSpec<Object>) spec;
                    yield Button.builder(cycleSpec.formatValue(cycleSpec.get(host.draft())), ignored -> {
                        List<Object> choices = cycleSpec.cycleChoices();
                        if (!choices.isEmpty()) {
                            Object current = cycleSpec.get(host.draft());
                            int idx = choices.indexOf(current);
                            Object next = choices.get((idx + 1) % choices.size());
                            host.applyDraft(cycleSpec.set(host.draft(), next));
                        }
                    }).bounds(0, 0, 120, 20).build();
                }
                case COLOR -> {
                    StyleParameterSpec<LinearColor> colorSpec = (StyleParameterSpec<LinearColor>) spec;
                    yield new ColorSwatchButton(font, () -> colorSpec.get(host.draft()),
                            () -> host.openColorPicker(colorSpec));
                }
                case RESOURCE_PICKER -> {
                    StyleParameterSpec<String> resSpec = (StyleParameterSpec<String>) spec;
                    yield Button.builder(resSpec.formatValue(resSpec.get(host.draft())), ignored -> {
                        host.openResourcePicker(resSpec);
                    }).bounds(0, 0, 120, 20).build();
                }
            };
        }

        @SuppressWarnings("unchecked")
        private void refresh() {
            StyleDraft draft = host.draft();
            StyleParameterSpec.Availability availability = spec.availability(draft);
            boolean enabled = availability.available();
            boolean modified = spec.isModified(draft);

            control.active = enabled;
            control.setAlpha(enabled ? 1.0F : 0.5F);
            control.setTooltip(Tooltip.create(spec.buildTooltip(draft)));

            if (control instanceof SpecSlider slider) {
                slider.syncFromDraft();
            } else if (control instanceof CompactCheckbox checkbox) {
                checkbox.setSelected(((StyleParameterSpec<Boolean>) spec).get(draft));
            } else if (spec.controlType() == StyleControlType.CYCLE && control instanceof Button button) {
                StyleParameterSpec<Object> cycleSpec = (StyleParameterSpec<Object>) spec;
                button.setMessage(cycleSpec.formatValue(cycleSpec.get(draft)));
            } else if (spec.controlType() == StyleControlType.RESOURCE_PICKER && control instanceof Button button) {
                StyleParameterSpec<String> resSpec = (StyleParameterSpec<String>) spec;
                button.setMessage(resSpec.formatValue(resSpec.get(draft)));
            }

            resetButton.active = enabled && modified;
            resetButton.setAlpha(resetButton.active ? 1.0F : 0.38F);
        }

        @Override
        public void extractContent(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY,
                                   final boolean hovered, final float partialTick) {
            int rowX = getContentX();
            int rowY = getContentY();
            int rowW = getContentWidth();

            StyleDraft draft = host.draft();
            boolean enabled = spec.availability(draft).available();
            boolean modified = spec.isModified(draft);

            int controlW = Math.clamp((int) (rowW * 0.44f), 96, 164);
            if (spec.controlType() == StyleControlType.TOGGLE) {
                controlW = Checkbox.getBoxSize(font);
            }
            int resetX = rowX + rowW - RESET_BUTTON_SIZE;
            int controlX = resetX - COLUMN_GAP - controlW;
            int labelX = rowX + (modified ? 9 : 2);
            int labelBudget = Math.max(24, controlX - COLUMN_GAP - labelX);

            if (hovered && !host.isPeekMode()) {
                graphics.fill(rowX, rowY, rowX + rowW, rowY + 20, 0x1AFFFFFF);
            }
            if (modified) {
                graphics.fill(rowX + 2, rowY + 8, rowX + 6, rowY + 12, 0xFFFFD24A);
            }

            String labelText = spec.displayName().getString();
            if (spec.requiresRestart()) {
                labelText = labelText + " *";
            }
            String truncated = font.width(labelText) <= labelBudget
                    ? labelText
                    : font.plainSubstrByWidth(labelText, Math.max(0, labelBudget - font.width("…"))) + "…";
            int textColor = enabled ? (modified ? 0xFFFFF4D2 : 0xFFFFFFFF) : 0xFF8C8C8C;
            graphics.text(font, truncated, labelX, rowY + (20 - font.lineHeight) / 2, textColor);

            control.setPosition(controlX, rowY);
            control.setWidth(controlW);
            control.extractRenderState(graphics, mouseX, mouseY, partialTick);

            resetButton.setPosition(resetX, rowY);
            resetButton.extractRenderState(graphics, mouseX, mouseY, partialTick);
        }

        @Override
        public List<? extends GuiEventListener> children() {
            return children;
        }

        @Override
        public List<? extends NarratableEntry> narratables() {
            return children;
        }
    }

    private static final class CompactCheckbox extends AbstractButton {
        private static final Identifier CHECKBOX_SELECTED_HIGHLIGHTED_SPRITE =
                Identifier.withDefaultNamespace("widget/checkbox_selected_highlighted");
        private static final Identifier CHECKBOX_SELECTED_SPRITE =
                Identifier.withDefaultNamespace("widget/checkbox_selected");
        private static final Identifier CHECKBOX_HIGHLIGHTED_SPRITE =
                Identifier.withDefaultNamespace("widget/checkbox_highlighted");
        private static final Identifier CHECKBOX_SPRITE =
                Identifier.withDefaultNamespace("widget/checkbox");

        private final Font font;
        private final Consumer<Boolean> onToggle;
        private boolean selected;

        private CompactCheckbox(final Font font, final boolean selected, final Consumer<Boolean> onToggle) {
            super(0, 0, Checkbox.getBoxSize(font), 20, Component.empty());
            this.font = font;
            this.selected = selected;
            this.onToggle = onToggle;
        }

        private void setSelected(final boolean selected) {
            this.selected = selected;
        }

        @Override
        public void onPress(final InputWithModifiers input) {
            this.selected = !this.selected;
            this.onToggle.accept(this.selected);
        }

        @Override
        protected void extractContents(final GuiGraphicsExtractor graphics, final int mouseX,
                                       final int mouseY, final float partialTick) {
            int boxSize = Checkbox.getBoxSize(this.font);
            int boxX = getX() + Math.max(0, getWidth() - boxSize);
            int boxY = getY() + (getHeight() - boxSize) / 2;
            boolean highlighted = this.active && isHoveredOrFocused();
            Identifier sprite = this.selected
                    ? (highlighted ? CHECKBOX_SELECTED_HIGHLIGHTED_SPRITE : CHECKBOX_SELECTED_SPRITE)
                    : (highlighted ? CHECKBOX_HIGHLIGHTED_SPRITE : CHECKBOX_SPRITE);
            graphics.blitSprite(RenderPipelines.GUI_TEXTURED, sprite, boxX, boxY,
                    boxSize, boxSize, ARGB.white(this.alpha));
        }

        @Override
        protected void updateWidgetNarration(final NarrationElementOutput output) {
            output.add(NarratedElementType.TITLE, createNarrationMessage());
        }
    }

    private static final class ColorSwatchButton extends AbstractButton {
        private final Font font;
        private final Supplier<LinearColor> colorSupplier;
        private final Runnable onOpen;

        private ColorSwatchButton(
                final Font font,
                final Supplier<LinearColor> colorSupplier,
                final Runnable onOpen
        ) {
            super(0, 0, 120, 20, Component.empty());
            this.font = font;
            this.colorSupplier = colorSupplier;
            this.onOpen = onOpen;
        }

        @Override
        public void onPress(final InputWithModifiers input) {
            onOpen.run();
        }

        @Override
        protected void extractContents(final GuiGraphicsExtractor graphics, final int mouseX,
                                       final int mouseY, final float partialTick) {
            int bg = isHoveredOrFocused() ? 0xFF3A3A3A : 0xFF282828;
            int border = isHoveredOrFocused() ? 0xFFFFFFFF : 0xFF888888;
            graphics.fill(getX(), getY(), getX() + getWidth(), getY() + getHeight(), bg);
            graphics.outline(getX(), getY(), getWidth(), getHeight(), border);

            int argb = StyleParameterSpec.linearToSrgbArgb(colorSupplier.get());
            int swatchX = getX() + 4;
            int swatchY = getY() + 3;
            graphics.fill(swatchX, swatchY, swatchX + 14, swatchY + 14, argb);
            graphics.outline(swatchX, swatchY, 14, 14, 0xAAFFFFFF);

            String hex = String.format("#%06X", argb & 0xFFFFFF);
            int textColor = this.active ? 0xFFFFFFFF : 0xFFA0A0A0;
            graphics.text(font, hex, swatchX + 19, getY() + (getHeight() - font.lineHeight) / 2, textColor);
        }

        @Override
        protected void updateWidgetNarration(final NarrationElementOutput output) {
            output.add(NarratedElementType.TITLE, createNarrationMessage());
        }
    }
}
