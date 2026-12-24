package com.metallum.client.gui;

import com.metallum.client.gui.SettingsDraft.*;
import com.metallum.client.metalfx.MetalFxRenderSettings;
import com.metallum.client.restart.SettingsRestart;
import com.metallum.client.renderer.GraphicsPreset;
import com.metallum.client.renderer.GodRaysMode;
import com.metallum.client.renderer.style.AppearancePreset;
import com.metallum.client.renderer.style.AppearanceSettings;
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
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.InputWithModifiers;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** Standalone draft settings; never swaps or adds rows to Sodium's global config. */
public final class MetallumSettingsScreen extends Screen {
    private static final float DISABLED_CONTROL_ALPHA = 0.5F;
    private static final int LIST_TOP = 36;
    private static final int LIST_BOTTOM_MARGIN = 36;
    private static final int HEADER_BUTTON_HEIGHT = 20;
    private static final int ROW_HEIGHT = 24;
    private static final Identifier MENU_LIST_BACKGROUND =
            Identifier.withDefaultNamespace("textures/gui/menu_list_background.png");
    private static final Identifier INWORLD_MENU_LIST_BACKGROUND =
            Identifier.withDefaultNamespace("textures/gui/inworld_menu_list_background.png");
    static final int LARGE_GAP = 18;
    static final int SECTION_HEADER_HEIGHT = 16;
    private static final int COLUMN_GAP = 4;
    private static final Identifier TARGET_FPS = Identifier.fromNamespaceAndPath("metallum", "metalfx_target_frame_rate");
    private static final Map<String, String> PAIRED_OPTIONS = Map.of(
            "lighting_preset", "hdr_enabled",
            "dynamic_shadows", "global_illumination",
            "god_rays", "thin_material_sss",
            "water_reflection_mode", "reflection_all_surfaces",
            "metalfx_upscaling", "metalfx_minimum_scale",
            "metalfx_target_frame_rate", "metalfx_fps_limit",
            "overlay_resolution", "overlay_frame_timings",
            "overlay_frame_graphs", "overlay_presentation_details"
    );
    private static final Set<String> SLIDER_ENUM_OPTIONS = Set.of(
            "ssr_quality",
            "reflection_distance"
    );
    private static final Map<String, String> SECTION_HEADER_BEFORE = Map.of(
            "lighting_preset", "metallum.options.section.lighting",
            "water_reflection_mode", "metallum.options.section.reflections",
            "metalfx_output_resolution", "metallum.options.group.metalfx",
            "overlay_fps", "metallum.options.section.overlay"
    );

    private final Screen parent;
    private final SettingsDraft config;
    private final List<OptionGroup> groups = new ArrayList<>();
    private final List<OptionSlot> optionSlots = new ArrayList<>();
    private final StylePresetEditor styleEditor = new StylePresetEditor();
    private OptionList optionList;
    private Button groupButton;
    private Button cancelButton;
    private Button doneButton;
    private int group;
    private double savedScroll;

    public MetallumSettingsScreen(final Screen parent) {
        super(Component.translatable("metallum.settings.title"));
        this.parent = parent;
        config = MetallumSettingsOptions.create();
        config.reset();
        for (Page page : config.pages()) groups.addAll(page.groups());
    }

    private boolean isStyleGroup() {
        List<Option> options = groups.get(group).options();
        return options.size() == 1 && options.getFirst() instanceof ExternalButtonOption;
    }

    @Override protected void init() {
        if (optionList != null) {
            savedScroll = optionList.scrollAmount();
        }
        optionSlots.clear();
        int panel = Math.min(420, width - 36);
        int left = (width - panel) / 2;
        int headerButtonY = (LIST_TOP - HEADER_BUTTON_HEIGHT) / 2;
        OptionGroup selected = groups.get(group);
        groupButton = addRenderableWidget(Button.builder(selected.name(), ignored -> {
            group = (group + 1) % groups.size();
            savedScroll = 0.0;
            optionList = null;
            rebuildWidgets();
        }).bounds(left, headerButtonY, panel, HEADER_BUTTON_HEIGHT).build());

        List<Option> options = selected.options();
        if (isStyleGroup()) {
            optionList = null;
            int editorWidth = Math.min(720, width - 24);
            int editorLeft = (width - editorWidth) / 2;
            int editorTop = LIST_TOP + 6;
            int editorHeight = Math.max(140, height - LIST_BOTTOM_MARGIN - editorTop);
            styleEditor.init(
                    minecraft,
                    font,
                    editorLeft,
                    editorTop,
                    editorWidth,
                    editorHeight,
                    width,
                    height,
                    false,
                    new StylePresetEditor.WidgetHost() {
                        @Override
                        public <T extends AbstractWidget> T addWidget(final T widget) {
                            return addRenderableWidget(widget);
                        }

                        @Override
                        public void rebuild() {
                            rebuildWidgets();
                        }

                        @Override
                        public boolean hasExternalFooterSeparator() {
                            return true;
                        }
                    },
                    ignored -> { }
            );
        } else {
            styleEditor.pausePreviewOverrides();
            int listHeight = Math.max(ROW_HEIGHT, height - LIST_BOTTOM_MARGIN - LIST_TOP);
            optionList = new OptionList(minecraft, width, listHeight, LIST_TOP, panel + 4);
            int leftWidth = (panel - COLUMN_GAP) / 2;
            int rightWidth = panel - leftWidth - COLUMN_GAP;
            for (int index = 0; index < options.size(); index++) {
                Option first = options.get(index);
                Component sectionHeader = sectionHeaderBefore(first);
                if (sectionHeader != null) {
                    if (index > 0) {
                        optionList.addSpacerEntry(LARGE_GAP);
                    }
                    optionList.addSectionHeaderEntry(sectionHeader, font, panel);
                }
                if (index + 1 < options.size() && isPaired(first, options.get(index + 1))
                        && (panel >= 340 || config.getOption(TARGET_FPS) != first)) {
                    Option second = options.get(++index);
                    OptionSlot leftSlot = new OptionSlot(first, createOptionWidget(first, leftWidth), 0);
                    OptionSlot rightSlot = new OptionSlot(second, createOptionWidget(second, rightWidth),
                            leftWidth + COLUMN_GAP);
                    optionSlots.add(leftSlot);
                    optionSlots.add(rightSlot);
                    optionList.addOptionEntry(new OptionEntry(List.of(leftSlot, rightSlot)));
                } else {
                    OptionSlot single = new OptionSlot(first, createOptionWidget(first, panel), 0);
                    optionSlots.add(single);
                    optionList.addOptionEntry(new OptionEntry(List.of(single)));
                }
            }
            optionList.setScrollAmount(savedScroll);
            addRenderableWidget(optionList);
        }

        int footerY = height - 28;
        int buttonWidth = Math.min(150, Math.max(60, (panel - 8) / 2));
        cancelButton = addRenderableWidget(Button.builder(Component.translatable("metallum.settings.cancel"), ignored -> onClose())
                .bounds(width / 2 - buttonWidth - 4, footerY, buttonWidth, 20).build());
        Component doneLabel = Component.translatable(SettingsRestart.isPending()
                ? "metallum.restart.review" : "gui.done");
        doneButton = addRenderableWidget(Button.builder(doneLabel, ignored -> saveAndClose())
                .bounds(width / 2 + 4, footerY, buttonWidth, 20).build());
    }

    private Component sectionHeaderBefore(final Option option) {
        for (Map.Entry<String, String> entry : SECTION_HEADER_BEFORE.entrySet()) {
            if (config.getOption(Identifier.fromNamespaceAndPath("metallum", entry.getKey())) == option) {
                return Component.translatable(entry.getValue());
            }
        }
        return null;
    }

    private boolean isPaired(final Option first, final Option second) {
        for (Map.Entry<String, String> pair : PAIRED_OPTIONS.entrySet()) {
            if (config.getOption(Identifier.fromNamespaceAndPath("metallum", pair.getKey())) == first
                    && config.getOption(Identifier.fromNamespaceAndPath("metallum", pair.getValue())) == second) {
                return true;
            }
        }
        return false;
    }

    private AbstractWidget createOptionWidget(final Option option, final int widgetWidth) {
        if (option instanceof IntegerOption integer) {
            if (config.getOption(TARGET_FPS) == option) {
                TargetFpsSlider slider = new TargetFpsSlider(integer, widgetWidth);
                slider.active = option.isEnabled();
                slider.setAlpha(slider.active ? 1.0F : DISABLED_CONTROL_ALPHA);
                slider.setTooltip(Tooltip.create(option.getTooltip()));
                return slider;
            }
            if (option.id().getPath().equals("metalfx_minimum_scale")) {
                List<Integer> choices = MetallumSettingsOptions.minimumScaleChoices(config);
                int selected = choices.indexOf(integer.getValidatedValue());
                if (selected < 0) {
                    selected = integer.getValidatedValue() < 50
                            ? choices.indexOf(50) : choices.size() - 1;
                }
                int steps = choices.size() - 1;
                AbstractSliderButton slider = new AbstractSliderButton(0, 0, widgetWidth, 20,
                        label(option, integer.formatValue(choices.get(selected)), widgetWidth),
                        selected / (double) steps) {
                    @Override protected void updateMessage() {
                        int selection = choices.get((int) Math.round(value * steps));
                        setMessage(label(integer, integer.formatValue(selection), widgetWidth));
                    }
                    @Override protected void applyValue() {
                        integer.modifyValue(choices.get((int) Math.round(value * steps)));
                        refreshOptionStates();
                    }
                };
                slider.active = option.isEnabled();
                slider.setAlpha(slider.active ? 1.0F : DISABLED_CONTROL_ALPHA);
                slider.setTooltip(Tooltip.create(option.getTooltip()));
                return slider;
            }
            IntegerRange range = integer.range();
            AbstractSliderButton slider = new AbstractSliderButton(0, 0, widgetWidth, 20,
                    label(option, integer.formatValue(integer.getValidatedValue()), widgetWidth),
                    (integer.getValidatedValue() - range.min()) / (double) Math.max(1, range.max() - range.min())) {
                @Override protected void updateMessage() {
                    setMessage(label(integer, integer.formatValue(integer.getValidatedValue()), widgetWidth));
                }
                @Override protected void applyValue() {
                    int steps = (int) Math.round(value * (range.max() - range.min()) / range.step());
                    integer.modifyValue(Math.min(range.max(), range.min() + steps * range.step()));
                    refreshOptionStates();
                }
            };
            slider.active = option.isEnabled();
            slider.setAlpha(slider.active ? 1.0F : DISABLED_CONTROL_ALPHA);
            slider.setTooltip(Tooltip.create(option.getTooltip()));
            return slider;
        }
        if (option instanceof BooleanOption bool) {
            int boxSize = Checkbox.getBoxSize(font);
            Component text = ellipsize(option.getName(), Math.max(0, widgetWidth - boxSize - 6));
            OptionCheckbox checkbox = new OptionCheckbox(
                    widgetWidth,
                    text,
                    font,
                    Boolean.TRUE.equals(bool.getValidatedValue()),
                    selectedValue -> {
                        changeOption(config, bool);
                        refreshOptionStates();
                    }
            );
            checkbox.active = option.isEnabled();
            checkbox.setAlpha(option.isEnabled() ? 1.0F : DISABLED_CONTROL_ALPHA);
            checkbox.setTooltip(Tooltip.create(option.getTooltip()));
            return checkbox;
        }
        if (option instanceof EnumOption<?> enumeration && SLIDER_ENUM_OPTIONS.contains(option.id().getPath())) {
            return createEnumSlider(enumeration, widgetWidth);
        }
        Button button = Button.builder(buttonLabel(option, widgetWidth), ignored -> {
            if (option instanceof ExternalButtonOption external) {
                if (!config.anyOptionChanged()) {
                    external.getCurrentScreenConsumer().accept(this);
                }
            } else {
                changeOption(option);
                if (option.id().getPath().equals("metalfx_upscaling")) {
                    rebuildWidgets();
                } else {
                    refreshOptionStates();
                }
            }
        }).bounds(0, 0, widgetWidth, 20).build();
        button.active = option.isEnabled();
        button.setTooltip(Tooltip.create(option.getTooltip()));
        return button;
    }

    /** Re-evaluates the current monitor's refresh rate without rebuilding draft settings. */
    private final class TargetFpsSlider extends AbstractSliderButton {
        private final IntegerOption option;
        private final int widgetWidth;
        private int maxFps;

        TargetFpsSlider(final IntegerOption option, final int widgetWidth) {
            super(0, 0, widgetWidth, 20, Component.empty(), 0.0);
            this.option = option;
            this.widgetWidth = widgetWidth;
            syncRefreshRate();
        }

        void syncRefreshRate() {
            int currentMax = MetalFxRenderSettings.getMaxTargetFps();
            if (currentMax != maxFps) {
                maxFps = currentMax;
                value = sliderPosition(visibleFps());
                updateMessage();
            }
        }

        private int visibleFps() {
            return Math.min(option.getValidatedValue(), maxFps);
        }

        private double sliderPosition(final int fps) {
            return (fps - 1) / (double) Math.max(1, maxFps - 1);
        }

        @Override public boolean keyPressed(final KeyEvent event) {
            if (canChangeValue && (event.isLeft() || event.isRight())) {
                setValue(sliderPosition(Math.clamp(visibleFps() + (event.isLeft() ? -1 : 1), 1, maxFps)));
                return true;
            }
            return super.keyPressed(event);
        }

        @Override protected void updateMessage() {
            setMessage(label(option, option.formatValue(visibleFps()), widgetWidth));
        }

        @Override protected void applyValue() {
            int fps = 1 + (int) Math.round(value * (maxFps - 1));
            option.modifyValue(fps);
            value = sliderPosition(fps);
            refreshOptionStates();
        }
    }

    private <E extends Enum<E>> EnumSlider<E> createEnumSlider(final EnumOption<E> option, final int widgetWidth) {
        return new EnumSlider<>(option, widgetWidth);
    }

    /** Stepped slider for discrete enum options such as SSR quality and geometry range. */
    private final class EnumSlider<E extends Enum<E>> extends AbstractSliderButton {
        private final EnumOption<E> option;
        private final int widgetWidth;
        private final List<E> choices;

        EnumSlider(final EnumOption<E> option, final int widgetWidth) {
            super(0, 0, widgetWidth, 20, Component.empty(), 0.0);
            this.option = option;
            this.widgetWidth = widgetWidth;
            this.choices = List.copyOf(option.allowedValues(option.state()));
            syncFromOption();
        }

        void syncFromOption() {
            int index = Math.max(0, choices.indexOf(option.getValidatedValue()));
            this.value = sliderPosition(index);
            this.active = option.isEnabled();
            setAlpha(this.active ? 1.0F : DISABLED_CONTROL_ALPHA);
            setTooltip(Tooltip.create(option.getTooltip()));
            updateMessage();
        }

        private int steps() {
            return Math.max(1, choices.size() - 1);
        }

        private double sliderPosition(final int index) {
            return choices.size() <= 1 ? 0.0 : index / (double) steps();
        }

        private int selectedIndex() {
            return choices.isEmpty() ? 0 : Math.clamp((int) Math.round(value * steps()), 0, choices.size() - 1);
        }

        @Override public boolean keyPressed(final KeyEvent event) {
            if (canChangeValue && choices.size() > 1 && (event.isLeft() || event.isRight())) {
                int current = Math.max(0, choices.indexOf(option.getValidatedValue()));
                int next = Math.clamp(current + (event.isLeft() ? -1 : 1), 0, choices.size() - 1);
                setValue(sliderPosition(next));
                return true;
            }
            return super.keyPressed(event);
        }

        @Override protected void updateMessage() {
            if (choices.isEmpty()) return;
            E selected = choices.get(selectedIndex());
            setMessage(label(option, option.getElementName(selected), widgetWidth));
        }

        @Override protected void applyValue() {
            if (choices.isEmpty()) return;
            int index = selectedIndex();
            option.modifyValue(choices.get(index));
            value = sliderPosition(index);
            refreshOptionStates();
        }
    }

    private void refreshOptionStates() {
        for (OptionSlot slot : optionSlots) {
            Option option = slot.option;
            AbstractWidget widget = slot.widget;
            if (widget instanceof EnumSlider<?> enumSlider) {
                enumSlider.syncFromOption();
                continue;
            }
            boolean enabled = option.isEnabled();
            widget.active = enabled;
            widget.setTooltip(Tooltip.create(option.getTooltip()));
            if (widget instanceof OptionCheckbox checkbox && option instanceof BooleanOption bool) {
                checkbox.selected = bool.getValidatedValue();
            }
            if (widget instanceof OptionCheckbox || widget instanceof AbstractSliderButton) {
                widget.setAlpha(enabled ? 1.0F : DISABLED_CONTROL_ALPHA);
            } else if (widget instanceof Button button && !(option instanceof ExternalButtonOption)) {
                button.setMessage(buttonLabel(option, widget.getWidth()));
            }
        }
    }

    private Component ellipsize(final Component text, final int maxWidth) {
        return font.width(text) <= maxWidth ? text
                : Component.literal(truncate(text.getString(), maxWidth));
    }

    private String truncate(final String text, final int maxWidth) {
        return font.width(text) <= maxWidth ? text
                : font.plainSubstrByWidth(text, Math.max(0, maxWidth - font.width("…"))) + "…";
    }

    private Component label(final Option option, final Component value, final int panel) {
        String suffix = ": " + value.getString();
        String name = option.getName().getString();
        int budget = panel - 16 - font.width(suffix);
        return Component.literal(truncate(name, budget) + suffix);
    }
    private Component buttonLabel(final Option option, final int panel) {
        if (option instanceof BooleanOption bool) return label(option,
                Component.translatable(bool.getValidatedValue() ? "options.on" : "options.off"), panel);
        if (option instanceof EnumOption<?> enumeration) return enumLabel(enumeration, panel);
        return option.getName();
    }
    private <E extends Enum<E>> Component enumLabel(final EnumOption<E> option, final int panel) {
        if (!option.hasChanged()
                && config.getOption(Identifier.fromNamespaceAndPath("metallum", "visual_style")) == option) {
            var activeDef = com.metallum.client.renderer.style.VisualStyleRegistry.global()
                    .find(com.metallum.client.renderer.style.VisualStyleRuntime.activeStyleId());
            if (activeDef.isPresent() && !activeDef.get().isBuiltInLayer()) {
                return label(option, Component.literal(activeDef.get().localizedName()), panel);
            }
            var activeFull = AppearanceSettings.loadActiveFullDefinition();
            if (activeFull.isPresent() && !activeFull.get().name().isBlank()) {
                return label(option, Component.literal(activeFull.get().localizedName()), panel);
            }
            try {
                java.util.Optional<AppearancePreset> active = AppearanceSettings.store().loadActive();
                if (active.isPresent()) {
                    String presetName = active.get().name();
                    Component display = (presetName == null || presetName.isBlank())
                            ? Component.translatable("metallum.options.graphics_preset.custom")
                            : Component.literal(presetName);
                    return label(option, display, panel);
                }
            } catch (java.io.IOException ignored) {
                // Fall back to the underlying base VisualStyle name when active preset metadata cannot be read.
            }
        }
        if (option.getValidatedValue() instanceof GraphicsPreset preset) {
            return label(option, Component.translatable(
                    MetallumSettingsOptions.previewGraphicsPreset(config, preset).translationKey()), panel);
        }
        return label(option, option.getElementName(option.getValidatedValue()), panel);
    }
    static void changeOption(final SettingsDraft config, final Option option) {
        if (option instanceof BooleanOption bool) {
            bool.modifyValue(!bool.getValidatedValue());
        } else if (option instanceof EnumOption<?> enumeration) {
            cycleEnum(config, enumeration);
            if (enumeration.getValidatedValue() instanceof GraphicsPreset preset) {
                MetallumSettingsOptions.stageGraphicsPreset(config, preset);
            }
        }
    }
    void changeOption(final Option option) {
        changeOption(config, option);
    }
    static <E extends Enum<E>> void cycleEnum(final SettingsDraft config, final EnumOption<E> option) {
        // Follow the menu order even when a newer level was appended after Ultra.
        List<E> values = List.copyOf(option.allowedValues(option.state()));
        E currentValue = option.getValidatedValue();
        int current = values.indexOf(currentValue);
        if (currentValue instanceof GraphicsPreset preset) {
            current = values.indexOf(MetallumSettingsOptions.previewGraphicsPreset(config, preset));
        }
        for (int step = 1; step <= values.size(); step++) {
            E next = values.get((current + step) % values.size());
            if (next == GraphicsPreset.CUSTOM || next == GodRaysMode.LOCAL) continue;
            option.modifyValue(next);
            return;
        }
    }
    private void saveAndClose() {
        SettingsRestart.captureInitialSettings();
        boolean editedStyle = styleEditor.hasSessionChanges();
        if (!styleEditor.commit(() -> finishSave(editedStyle))) {
            if (!isStyleGroup()) {
                group = groups.size() - 1;
                savedScroll = 0.0;
                optionList = null;
                rebuildWidgets();
            }
        }
    }
    private void finishSave(final boolean editedStyle) {
        if (editedStyle) {
            ((EnumOption<?>) config.getOption(Identifier.parse("metallum:visual_style"))).reset();
        }
        config.applyAllOptions();
        synchronizeSodium();
        minecraft.gui.setScreen(parent);
        SettingsRestart.offer(minecraft, parent, true);
    }
    private static void synchronizeSodium() {
        SettingsIntegration.installed().synchronizeIfClean();
    }
    @Override public void extractBackground(final GuiGraphicsExtractor graphics, final int mouseX,
                                            final int mouseY, final float partialTick) {
        if (isStyleGroup() && styleEditor.isPeekActive() && minecraft != null && minecraft.level != null) {
            return;
        }
        super.extractBackground(graphics, mouseX, mouseY, partialTick);
        if (isStyleGroup() && !styleEditor.isPeekActive()) {
            extractStyleListBackground(graphics);
        }
    }
    @Override public void extractRenderState(final GuiGraphicsExtractor graphics, final int mouseX,
                                            final int mouseY, final float partialTick) {
        for (OptionSlot slot : optionSlots) {
            if (slot.widget instanceof TargetFpsSlider slider) slider.syncRefreshRate();
        }
        boolean styleTab = isStyleGroup();
        boolean collapsed = styleTab && styleEditor.isPeekCollapsed();
        if (groupButton != null) groupButton.visible = !collapsed;
        if (cancelButton != null) cancelButton.visible = !collapsed;
        if (doneButton != null) doneButton.visible = !collapsed;

        int passMouseX = (styleTab && styleEditor.hasModalOpen()) ? -1 : mouseX;
        int passMouseY = (styleTab && styleEditor.hasModalOpen()) ? -1 : mouseY;
        super.extractRenderState(graphics, passMouseX, passMouseY, partialTick);
        if (!collapsed && styleTab && !styleEditor.isPeekActive()) {
            extractStyleListSeparators(graphics);
        }
        if (styleTab) {
            styleEditor.renderChrome(graphics, mouseX, mouseY, partialTick);
            styleEditor.renderOverlay(graphics, mouseX, mouseY, partialTick);
        }
    }

    private void extractStyleListBackground(final GuiGraphicsExtractor graphics) {
        int bodyHeight = height - LIST_BOTTOM_MARGIN - LIST_TOP;
        if (bodyHeight <= 0) {
            return;
        }
        boolean inWorld = minecraft != null && minecraft.level != null;
        Identifier background = inWorld ? INWORLD_MENU_LIST_BACKGROUND : MENU_LIST_BACKGROUND;
        graphics.blit(
                RenderPipelines.GUI_TEXTURED,
                background,
                0,
                LIST_TOP,
                (float) width,
                (float) (height - LIST_BOTTOM_MARGIN),
                width,
                bodyHeight,
                32,
                32
        );
    }

    private void extractStyleListSeparators(final GuiGraphicsExtractor graphics) {
        boolean inWorld = minecraft != null && minecraft.level != null;
        Identifier headerSeparator = inWorld ? Screen.INWORLD_HEADER_SEPARATOR : Screen.HEADER_SEPARATOR;
        Identifier footerSeparator = inWorld ? Screen.INWORLD_FOOTER_SEPARATOR : Screen.FOOTER_SEPARATOR;
        graphics.blit(RenderPipelines.GUI_TEXTURED, headerSeparator, 0, LIST_TOP - 2,
                0.0F, 0.0F, width, 2, 32, 2);
        graphics.blit(RenderPipelines.GUI_TEXTURED, footerSeparator, 0, height - LIST_BOTTOM_MARGIN,
                0.0F, 0.0F, width, 2, 32, 2);
    }
    @Override public void onClose() {
        // Cancel / Esc abandons drafts and reverts live style previews; only Done persists changes.
        styleEditor.cancel();
        config.reset();
        synchronizeSodium();
        minecraft.gui.setScreen(parent);
    }
    @Override public boolean mouseClicked(final MouseButtonEvent event, final boolean isDoubleClick) {
        if (isStyleGroup() && styleEditor.handleMouseClicked(event, isDoubleClick)) {
            return true;
        }
        return super.mouseClicked(event, isDoubleClick);
    }
    @Override public boolean mouseDragged(final MouseButtonEvent event, final double dragX, final double dragY) {
        if (isStyleGroup() && styleEditor.handleMouseDragged(event, dragX, dragY)) {
            return true;
        }
        return super.mouseDragged(event, dragX, dragY);
    }
    @Override public boolean mouseReleased(final MouseButtonEvent event) {
        if (isStyleGroup() && styleEditor.handleMouseReleased(event)) {
            return true;
        }
        return super.mouseReleased(event);
    }
    @Override public boolean mouseScrolled(final double mouseX, final double mouseY, final double scrollX, final double scrollY) {
        if (isStyleGroup() && styleEditor.handleMouseScrolled(mouseX, mouseY, scrollX, scrollY)) {
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }
    @Override public boolean keyPressed(final KeyEvent event) {
        if (isStyleGroup() && styleEditor.handleKeyPressed(event)) {
            return true;
        }
        return super.keyPressed(event);
    }
    @Override public boolean charTyped(final CharacterEvent event) {
        if (isStyleGroup() && styleEditor.handleCharTyped(event)) {
            return true;
        }
        return super.charTyped(event);
    }
    @Override public void added() {
        super.added();
        // The named appearance editor may have applied while this screen was suspended.
        if (!config.anyOptionChanged()) config.reset();
    }

    @Override public void removed() {
        styleEditor.dispose();
        super.removed();
    }

    static void drawSectionHeader(final GuiGraphicsExtractor graphics, final Font font, final Component title,
                                  final int left, final int width, final int top, final int contentHeight) {
        int centerX = left + width / 2;
        int textY = top + Math.max(0, (contentHeight - font.lineHeight) / 2);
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

    private static final class OptionList extends ContainerObjectSelectionList<OptionEntry> {
        private final int rowWidth;

        private OptionList(final Minecraft minecraft, final int width, final int height,
                           final int y, final int rowWidth) {
            super(minecraft, width, height, y, ROW_HEIGHT);
            this.rowWidth = rowWidth;
            this.centerListVertically = false;
        }

        private void addOptionEntry(final OptionEntry entry) {
            addEntry(entry);
        }

        private void addSpacerEntry(final int height) {
            addEntry(new OptionEntry(List.of(), null, null, 0), height);
        }

        private void addSectionHeaderEntry(final Component title, final Font font, final int panelWidth) {
            addEntry(new OptionEntry(List.of(), title, font, panelWidth), SECTION_HEADER_HEIGHT);
        }

        @Override
        public int getRowWidth() {
            return rowWidth;
        }
    }

    private record OptionSlot(Option option, AbstractWidget widget, int xOffset) {
    }

    private static final class OptionEntry extends ContainerObjectSelectionList.Entry<OptionEntry> {
        private final List<OptionSlot> slots;
        private final List<AbstractWidget> widgets;
        private final Component sectionHeader;
        private final Font font;
        private final int panelWidth;

        private OptionEntry(final List<OptionSlot> slots) {
            this(slots, null, null, 0);
        }

        private OptionEntry(final List<OptionSlot> slots, final Component sectionHeader,
                            final Font font, final int panelWidth) {
            this.slots = slots;
            this.widgets = slots.stream().map(OptionSlot::widget).toList();
            this.sectionHeader = sectionHeader;
            this.font = font;
            this.panelWidth = panelWidth;
        }

        @Override
        public void extractContent(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY,
                                   final boolean hovered, final float partialTick) {
            if (sectionHeader != null) {
                drawSectionHeader(graphics, font, sectionHeader, getContentX(), panelWidth,
                        getContentY(), getContentHeight());
                return;
            }
            for (OptionSlot slot : slots) {
                slot.widget.setPosition(getContentX() + slot.xOffset, getContentY());
                slot.widget.extractRenderState(graphics, mouseX, mouseY, partialTick);
            }
        }

        @Override
        public List<? extends GuiEventListener> children() {
            return widgets;
        }

        @Override
        public List<? extends NarratableEntry> narratables() {
            return widgets;
        }
    }

    /** Vanilla-styled checkbox spanning the full row/column width with label left and box right. */
    private static final class OptionCheckbox extends AbstractButton {
        private static final Identifier CHECKBOX_SELECTED_HIGHLIGHTED_SPRITE =
                Identifier.withDefaultNamespace("widget/checkbox_selected_highlighted");
        private static final Identifier CHECKBOX_SELECTED_SPRITE =
                Identifier.withDefaultNamespace("widget/checkbox_selected");
        private static final Identifier CHECKBOX_HIGHLIGHTED_SPRITE =
                Identifier.withDefaultNamespace("widget/checkbox_highlighted");
        private static final Identifier CHECKBOX_SPRITE =
                Identifier.withDefaultNamespace("widget/checkbox");

        private final Font font;
        private final Consumer<Boolean> onValueChange;
        private boolean selected;

        private OptionCheckbox(final int width, final Component message, final Font font,
                               final boolean selected, final Consumer<Boolean> onValueChange) {
            super(0, 0, width, 20, message);
            this.font = font;
            this.selected = selected;
            this.onValueChange = onValueChange;
        }

        @Override
        public void onPress(final InputWithModifiers input) {
            this.selected = !this.selected;
            this.onValueChange.accept(this.selected);
        }

        @Override
        protected void extractContents(final GuiGraphicsExtractor graphics, final int mouseX,
                                       final int mouseY, final float partialTick) {
            int boxSize = Checkbox.getBoxSize(this.font);
            int boxX = getX() + getWidth() - boxSize;
            int boxY = getY() + (getHeight() - boxSize) / 2;
            boolean highlighted = this.active && isHoveredOrFocused();
            Identifier sprite = this.selected
                    ? (highlighted ? CHECKBOX_SELECTED_HIGHLIGHTED_SPRITE : CHECKBOX_SELECTED_SPRITE)
                    : (highlighted ? CHECKBOX_HIGHLIGHTED_SPRITE : CHECKBOX_SPRITE);
            graphics.blitSprite(RenderPipelines.GUI_TEXTURED, sprite, boxX, boxY,
                    boxSize, boxSize, ARGB.white(this.alpha));

            int textX = getX() + 2;
            int textY = getY() + (getHeight() - this.font.lineHeight) / 2;
            int textColor = ARGB.color(this.alpha, this.active ? 0xFFFFFFFF : 0xFFA0A0A0);
            graphics.text(this.font, getMessage(), textX, textY, textColor);
        }

        @Override
        protected void updateWidgetNarration(final NarrationElementOutput output) {
            output.add(NarratedElementType.TITLE, createNarrationMessage());
            if (this.active) {
                String key = isFocused()
                        ? (this.selected ? "narration.checkbox.usage.focused.uncheck" : "narration.checkbox.usage.focused.check")
                        : (this.selected ? "narration.checkbox.usage.hovered.uncheck" : "narration.checkbox.usage.hovered.check");
                output.add(NarratedElementType.USAGE, Component.translatable(key));
            }
        }
    }
}
