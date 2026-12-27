package com.metallum.client.gui;

import com.metallum.Metallum;
import com.metallum.client.gui.style.FilePresetRepository;
import com.metallum.client.gui.style.LiveWorldPreviewCapturer;
import com.metallum.client.gui.style.MetalStylePreviewRenderer;
import com.metallum.client.gui.style.PresetEntry;
import com.metallum.client.gui.style.PreviewCondition;
import com.metallum.client.gui.style.PreviewSourceMode;
import com.metallum.client.gui.style.StyleCategory;
import com.metallum.client.gui.style.StyleControlList;
import com.metallum.client.gui.style.StyleControlType;
import com.metallum.client.gui.style.StyleDraft;
import com.metallum.client.gui.style.StyleEditSession;
import com.metallum.client.gui.style.StyleOverlayModal;
import com.metallum.client.gui.style.StyleParameterRegistry;
import com.metallum.client.gui.style.StyleParameterSpec;
import com.metallum.client.gui.style.StylePreviewRenderer;
import com.metallum.client.gui.style.StylePreviewWidget;
import com.metallum.client.renderer.style.LinearColor;
import com.metallum.client.renderer.style.LutRegistry;
import com.metallum.client.renderer.style.StyleContext;
import com.metallum.client.renderer.style.StyleWorldPreviewOverride;
import com.metallum.client.renderer.style.VisualStyleRuntime;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.material.FogType;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Reusable two-column Style Editor controller shared by {@link MetallumSettingsScreen}
 * and {@link AppearancePresetScreen}. Drives categories, 16:9 category previews,
 * search/modified filtering, declarative parameter rows, peek mode, and unlimited presets.
 */
final class StylePresetEditor {
    interface WidgetHost {
        <T extends AbstractWidget> T addWidget(T widget);
        void rebuild();
        default boolean hasExternalFooterSeparator() {
            return false;
        }
    }

    private static final long TOAST_DURATION_NANOS = 2_800_000_000L;
    private static final long TOAST_FADE_NANOS = 600_000_000L;

    private final StyleParameterRegistry registry = StyleParameterRegistry.createDefault();
    private final StylePreviewRenderer previewRenderer = new MetalStylePreviewRenderer();
    private final StylePreviewWidget.CompareModel compareModel = new StylePreviewWidget.CompareModel();
    private final Map<StyleCategory, PreviewCondition> selectedConditions = new EnumMap<>(StyleCategory.class);

    private StyleEditSession session;
    private StyleCategory activeCategory = StyleCategory.BASIC;
    private PreviewSourceMode preferredSourceMode = PreviewSourceMode.WORLD;
    private String searchQuery = "";
    private boolean modifiedOnly;
    private boolean peekMode;
    private boolean compactPreviewOpen;
    private StyleParameterSpec<?> draggedSpec;

    private StyleOverlayModal activeModal;
    private StyleControlList controlList;
    private EditBox searchBox;
    private Button presetButton;
    private Button saveButton;
    private Button moreButton;
    private Button peekButton;
    private Button modifiedFilterButton;
    private final List<AbstractWidget> normalWidgets = new ArrayList<>();
    private final List<CategoryButtonEntry> categoryButtons = new ArrayList<>();

    // Floating strip widgets used while dragging a slider in peek mode
    private AbstractSliderButton peekSlider;
    private Button peekStripReset;
    private Button peekStripEye;

    private Font font;
    private int left;
    private int top;
    private int editorWidth;
    private int editorHeight;
    private int screenWidth;
    private int screenHeight;
    private boolean disabled;
    private WidgetHost host;
    private Consumer<Component> statusConsumer = ignored -> { };
    private Component toastMessage;
    private boolean toastError;
    private long toastExpiresAtNanos;

    private record CategoryButtonEntry(StyleCategory category, Button button) {
    }

    void init(
            final Minecraft minecraft,
            final Font font,
            final int left,
            final int top,
            final int editorWidth,
            final int editorHeight,
            final int screenWidth,
            final int screenHeight,
            final boolean disabled,
            final WidgetHost host,
            final Consumer<Component> statusConsumer
    ) {
        this.font = Objects.requireNonNull(font, "font");
        this.left = left;
        this.top = top;
        this.editorWidth = Math.max(260, editorWidth);
        this.editorHeight = Math.max(140, editorHeight);
        this.screenWidth = screenWidth;
        this.screenHeight = screenHeight;
        this.disabled = disabled;
        this.host = Objects.requireNonNull(host, "host");
        this.statusConsumer = Objects.requireNonNull(statusConsumer, "statusConsumer");

        ensureSession();
        ensureValidCategory();
        syncActiveContextFromEditor();

        normalWidgets.clear();
        categoryButtons.clear();

        buildTopPresetBar();

        int bodyTop = top + 30;
        int bodyHeight = Math.max(80, editorHeight - 30);
        boolean compact = this.editorWidth < 500;
        if (compact) {
            buildCompactBody(minecraft, bodyTop, bodyHeight);
        } else {
            buildTwoColumnBody(minecraft, bodyTop, bodyHeight);
        }

        if (activeModal != null) {
            activeModal.layout(screenWidth, screenHeight);
        }
        rebuildPeekStrip();
    }

    private void ensureSession() {
        if (session != null) {
            return;
        }
        try {
            session = new StyleEditSession(new FilePresetRepository(), StyleEditSession.DEFAULT_BRIDGE);
        } catch (IOException exception) {
            Metallum.LOGGER.warn("Failed to initialize style edit session; falling back to in-memory presets", exception);
            statusConsumer.accept(Component.translatable("metallum.presets.file_error"));
        }
    }

    private void ensureValidCategory() {
        List<StyleCategory> visible = registry.nonEmptyCategories();
        if (visible.isEmpty()) {
            activeCategory = StyleCategory.BASIC;
            return;
        }
        if (!visible.contains(activeCategory)) {
            activeCategory = visible.getFirst();
        }
    }

    private PreviewCondition activeCondition(final StyleCategory category) {
        boolean worldMode = effectiveSourceMode() == PreviewSourceMode.WORLD;
        List<PreviewCondition> valid = category.conditionsFor(worldMode);
        PreviewCondition chosen = selectedConditions.computeIfAbsent(category, c -> c.defaultCondition(worldMode));
        if (!valid.contains(chosen)) {
            chosen = category.defaultCondition(worldMode);
            selectedConditions.put(category, chosen);
        }
        return chosen;
    }

    private boolean isWorldLoaded() {
        Minecraft mc = Minecraft.getInstance();
        return mc != null && mc.level != null;
    }

    private PreviewSourceMode effectiveSourceMode() {
        return PreviewSourceMode.resolveEffective(isWorldLoaded(), preferredSourceMode);
    }

    private void togglePreviewSourceMode() {
        preferredSourceMode = effectiveSourceMode().toggled();
        syncActiveContextFromEditor();
        host.rebuild();
    }

    private void syncLivePreviewCapturer() {
        LiveWorldPreviewCapturer.instance().updateEditorState(
                true,
                effectiveSourceMode(),
                activeCondition(activeCategory),
                compareModel.enabled(),
                currentDraft()
        );
    }

    private Component worldDimensionsHint() {
        if (effectiveSourceMode() != PreviewSourceMode.WORLD || activeCategory != StyleCategory.DIMENSIONS) {
            return null;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) {
            return null;
        }
        PreviewCondition edited = activeCondition(StyleCategory.DIMENSIONS);
        PreviewCondition actualCond;
        var dim = mc.level.dimension();
        if (dim == Level.NETHER) {
            actualCond = PreviewCondition.NETHER;
        } else if (dim == Level.END) {
            actualCond = PreviewCondition.END;
        } else if (mc.gameRenderer != null && mc.gameRenderer.mainCamera() != null
                && mc.gameRenderer.mainCamera().getFluidInCamera() == FogType.WATER) {
            actualCond = PreviewCondition.UNDERWATER;
        } else if (mc.player != null
                && mc.level.getBrightness(LightLayer.SKY, mc.player.blockPosition()) <= 1
                && mc.player.getY() < mc.level.getSeaLevel() - 6) {
            actualCond = PreviewCondition.CAVE;
        } else {
            actualCond = PreviewCondition.OVERWORLD;
        }
        if (actualCond == edited) {
            return null;
        }
        return Component.translatable("metallum.presets.dimensions.world_hint",
                Component.translatable(actualCond.translationKey()));
    }

    private void buildTopPresetBar() {
        int barY = top;
        int eyeW = 22;
        int moreW = editorWidth >= 420 ? 54 : 44;
        int saveW = editorWidth >= 420 ? 74 : 58;
        int gap = 4;

        String labelText = Component.translatable("metallum.presets.bar.label").getString();
        int labelW = editorWidth >= 420 ? font.width(labelText) + 6 : 0;
        int presetX = left + labelW;
        int presetW = Math.max(80, editorWidth - labelW - saveW - moreW - eyeW - gap * 3);
        int saveX = presetX + presetW + gap;
        int moreX = saveX + saveW + gap;
        int eyeX = moreX + moreW + gap;

        presetButton = registerNormalWidget(Button.builder(presetDropdownLabel(), ignored -> openPresetPicker())
                .bounds(presetX, barY, presetW, 20).build());
        presetButton.setTooltip(Tooltip.create(Component.translatable("metallum.presets.bar.picker.tooltip")));
        presetButton.active = !disabled && session != null;

        saveButton = registerNormalWidget(Button.builder(Component.translatable("metallum.presets.save_short"),
                ignored -> handleSaveAction()).bounds(saveX, barY, saveW, 20).build());
        saveButton.setTooltip(Tooltip.create(Component.translatable("metallum.presets.save_short.tooltip")));
        saveButton.active = !disabled && session != null;

        moreButton = registerNormalWidget(Button.builder(Component.translatable("metallum.presets.more"),
                ignored -> openMoreActionsMenu()).bounds(moreX, barY, moreW, 20).build());
        moreButton.setTooltip(Tooltip.create(Component.translatable("metallum.presets.more.tooltip")));
        moreButton.active = !disabled && session != null;

        peekButton = registerNormalWidget(Button.builder(Component.literal("👁"), ignored -> togglePeekMode())
                .bounds(eyeX, barY, eyeW, 20).build());
        peekButton.setTooltip(Tooltip.create(Component.translatable("metallum.presets.peek.tooltip")));
    }

    private void buildTwoColumnBody(final Minecraft minecraft, final int bodyTop, final int bodyHeight) {
        int leftW = Math.clamp((int) (editorWidth * 0.34f), 168, 240);
        int columnGap = 12;
        int rightX = left + leftW + columnGap;
        int rightW = Math.max(180, editorWidth - leftW - columnGap);

        boolean worldMode = effectiveSourceMode() == PreviewSourceMode.WORLD;
        List<PreviewCondition> conditions = activeCategory.conditionsFor(worldMode);
        int condCount = Math.max(1, conditions.size());
        int condRows = condCount > 4 ? 2 : 1;
        int condBtnH = condRows > 1 ? 15 : 18;
        int condAreaH = condRows * condBtnH + (condRows - 1) * 2;
        int catCount = Math.max(1, registry.nonEmptyCategories().size());
        int maxPreviewH = Math.max(66, bodyHeight - condAreaH - 12 - catCount * 22);
        int previewH = Math.clamp((leftW * 9) / 16, 66, Math.max(66, maxPreviewH));
        PreviewCondition condition = activeCondition(activeCategory);
        registerNormalWidget(new StylePreviewWidget(
                left, bodyTop, leftW, previewH,
                previewRenderer,
                () -> activeCategory,
                () -> activeCondition(activeCategory),
                this::currentDraft,
                compareModel,
                this::isWorldLoaded,
                this::effectiveSourceMode,
                this::togglePreviewSourceMode,
                this::worldDimensionsHint,
                this::syncLivePreviewCapturer
        ));

        int condY = bodyTop + previewH + 4;
        layoutConditionButtons(left, condY, leftW, conditions, condition, condRows, condBtnH);

        int catY = condY + condAreaH + 6;
        List<StyleCategory> categories = registry.nonEmptyCategories();
        for (StyleCategory category : categories) {
            if (catY + 20 > bodyTop + bodyHeight) {
                break;
            }
            boolean selected = category == activeCategory;
            Component label = selected
                    ? Component.literal("> ").append(Component.translatable(category.translationKey()))
                    : Component.translatable(category.translationKey());
            Button catBtn = registerNormalWidget(Button.builder(label, ignored -> {
                activeCategory = category;
                searchQuery = "";
                syncActiveContextFromEditor();
                host.rebuild();
            }).bounds(left, catY, leftW, 20).build());
            categoryButtons.add(new CategoryButtonEntry(category, catBtn));
            catY += 22;
        }

        buildRightParameterColumn(minecraft, rightX, bodyTop, rightW, bodyHeight);
    }

    private void buildCompactBody(final Minecraft minecraft, final int bodyTop, final int bodyHeight) {
        int toggleW = 84;
        int gap = 4;
        int catW = Math.max(100, editorWidth - toggleW - gap);
        List<StyleCategory> categories = registry.nonEmptyCategories();
        Button catCycle = registerNormalWidget(Button.builder(
                Component.translatable("metallum.presets.compact.category",
                        Component.translatable(activeCategory.translationKey())),
                ignored -> {
                    if (!categories.isEmpty()) {
                        int idx = categories.indexOf(activeCategory);
                        activeCategory = categories.get((idx + 1) % categories.size());
                        syncActiveContextFromEditor();
                        host.rebuild();
                    }
                }).bounds(left, bodyTop, catW, 20).build());
        catCycle.active = categories.size() > 1;

        registerNormalWidget(Button.builder(
                Component.translatable(compactPreviewOpen
                        ? "metallum.presets.compact.hide_preview"
                        : "metallum.presets.compact.show_preview"),
                ignored -> {
                    compactPreviewOpen = !compactPreviewOpen;
                    host.rebuild();
                }).bounds(left + catW + gap, bodyTop, toggleW, 20).build());

        int nextY = bodyTop + 24;
        if (compactPreviewOpen) {
            int previewW = Math.min(220, editorWidth);
            int previewH = Math.max(64, (previewW * 9) / 16);
            int previewX = left + (editorWidth - previewW) / 2;
            registerNormalWidget(new StylePreviewWidget(
                    previewX, nextY, previewW, previewH,
                    previewRenderer,
                    () -> activeCategory,
                    () -> activeCondition(activeCategory),
                    this::currentDraft,
                    compareModel,
                    this::isWorldLoaded,
                    this::effectiveSourceMode,
                    this::togglePreviewSourceMode,
                    this::worldDimensionsHint,
                    this::syncLivePreviewCapturer
            ));
            nextY += previewH + 4;
            List<PreviewCondition> conditions = activeCategory.conditionsFor(effectiveSourceMode() == PreviewSourceMode.WORLD);
            int condRows = conditions.size() > 4 ? 2 : 1;
            int condBtnH = condRows > 1 ? 15 : 18;
            layoutConditionButtons(previewX, nextY, previewW, conditions, activeCondition(activeCategory), condRows, condBtnH);
            nextY += condRows * condBtnH + (condRows - 1) * 2 + 4;
        }

        buildRightParameterColumn(minecraft, left, nextY, editorWidth, Math.max(60, bodyTop + bodyHeight - nextY));
    }

    private void layoutConditionButtons(
            final int startX,
            final int startY,
            final int areaW,
            final List<PreviewCondition> conditions,
            final PreviewCondition activeCond,
            final int rows,
            final int btnH
    ) {
        int total = conditions.size();
        if (total == 0) {
            return;
        }
        int cols = rows > 1 ? (total + 1) / 2 : total;
        int gap = cols >= 4 ? 2 : 3;
        for (int row = 0; row < rows; row++) {
            int rowStart = row * cols;
            int rowEnd = Math.min(total, rowStart + cols);
            int rowCount = rowEnd - rowStart;
            if (rowCount <= 0) {
                break;
            }
            int btnW = Math.max(24, (areaW - gap * (rowCount - 1)) / rowCount);
            int rowY = startY + row * (btnH + 2);
            for (int i = 0; i < rowCount; i++) {
                PreviewCondition cond = conditions.get(rowStart + i);
                int bx = startX + i * (btnW + gap);
                int bw = (i == rowCount - 1) ? (startX + areaW - bx) : btnW;
                Button btn = registerNormalWidget(Button.builder(
                        Component.translatable(cond.translationKey()),
                        ignored -> {
                            selectedConditions.put(activeCategory, cond);
                            syncActiveContextFromEditor();
                            host.rebuild();
                        }).bounds(bx, rowY, bw, btnH).build());
                btn.active = cond != activeCond;
            }
        }
    }

    private void buildRightParameterColumn(
            final Minecraft minecraft,
            final int x,
            final int y,
            final int width,
            final int height
    ) {
        int modBtnW = 46;
        int gap = 4;
        int searchW = Math.max(80, width - modBtnW - gap);

        searchBox = registerNormalWidget(new EditBox(font, x, y, searchW, 18,
                Component.translatable("metallum.presets.search")));
        searchBox.setHint(Component.translatable("metallum.presets.search"));
        searchBox.setValue(searchQuery);
        searchBox.setResponder(text -> {
            searchQuery = text;
            populateParameterList();
        });

        modifiedFilterButton = registerNormalWidget(Button.builder(
                Component.translatable("metallum.presets.filter.modified"),
                ignored -> {
                    modifiedOnly = !modifiedOnly;
                    modifiedFilterButton.setMessage(modifiedFilterLabel());
                    populateParameterList();
                }).bounds(x + searchW + gap, y - 1, modBtnW, 20).build());
        modifiedFilterButton.setMessage(modifiedFilterLabel());
        modifiedFilterButton.setTooltip(Tooltip.create(Component.translatable("metallum.presets.filter.modified.tooltip")));

        int listTop = y + 24;
        int listHeight = Math.max(StyleControlList.ROW_HEIGHT, height - 24);
        controlList = registerNormalWidget(new StyleControlList(
                minecraft, font, x, listTop, width, listHeight,
                new StyleControlList.Host() {
                    @Override
                    public StyleDraft draft() {
                        return currentDraft();
                    }

                    @Override
                    public void applyDraft(final StyleDraft next) {
                        if (session != null) {
                            session.updateDraft(next);
                            refreshHeaderAndRows();
                        }
                    }

                    @Override
                    public void resetParameter(final StyleParameterSpec<?> spec) {
                        if (session != null) {
                            session.resetParameter(spec);
                            refreshHeaderAndRows();
                        }
                    }

                    @Override
                    public void openColorPicker(final StyleParameterSpec<LinearColor> spec) {
                        if (session == null) {
                            return;
                        }
                        LinearColor initialColor = spec.get(session.draft());
                        LinearColor defaultColor = spec.defaultValue(session.draft());
                        openModal(new StyleOverlayModal.StyleColorPickerPopup(
                                font,
                                spec.displayName(),
                                initialColor,
                                defaultColor,
                                color -> {
                                    session.updateDraft(spec.set(session.draft(), color));
                                    refreshHeaderAndRows();
                                },
                                color -> {
                                    session.updateDraft(spec.set(session.draft(), color));
                                    refreshHeaderAndRows();
                                },
                                () -> {
                                    session.updateDraft(spec.set(session.draft(), initialColor));
                                    refreshHeaderAndRows();
                                },
                                StylePresetEditor.this::closeModal
                        ));
                    }

                    @Override
                    public void openResourcePicker(final StyleParameterSpec<String> spec) {
                        if (session == null) {
                            return;
                        }
                        String activeValue = spec.get(session.draft());
                        openModal(new StyleOverlayModal.StyleResourcePickerPopup(
                                minecraft,
                                font,
                                Component.translatable("metallum.presets.lut.picker.title"),
                                LutRegistry.global().all(),
                                activeValue,
                                selectedId -> {
                                    session.updateDraft(spec.set(session.draft(), selectedId));
                                    refreshHeaderAndRows();
                                },
                                StylePresetEditor.this::closeModal
                        ));
                    }

                    @Override
                    public void onSliderDragState(final StyleParameterSpec<?> spec, final boolean dragging) {
                        StyleParameterSpec<?> previous = draggedSpec;
                        draggedSpec = dragging ? spec : null;
                        if (peekMode && previous != draggedSpec) {
                            rebuildPeekStrip();
                            syncPeekCollapseVisibility();
                        }
                    }

                    @Override
                    public boolean isPeekMode() {
                        return peekMode;
                    }

                    @Override
                    public boolean hasExternalFooterSeparator() {
                        return host != null && host.hasExternalFooterSeparator();
                    }
                }
        ));
        populateParameterList();
        syncPeekCollapseVisibility();
    }

    private void populateParameterList() {
        if (controlList == null) {
            return;
        }
        List<StyleParameterSpec<?>> filtered = registry.filter(activeCategory, searchQuery, modifiedOnly, currentDraft());
        controlList.populate(filtered);
    }

    private void refreshHeaderAndRows() {
        syncLivePreviewCapturer();
        if (presetButton != null) {
            presetButton.setMessage(presetDropdownLabel());
        }
        if (controlList != null) {
            controlList.refreshFromDraft();
        }
        if (peekSlider != null && draggedSpec != null) {
            peekSlider.setMessage(formatDraggedSliderLabel());
        }
        if (peekStripReset != null && draggedSpec != null) {
            peekStripReset.active = draggedSpec.isModified(currentDraft());
        }
    }

    private Component modifiedFilterLabel() {
        return modifiedOnly
                ? Component.literal("• ").append(Component.translatable("metallum.presets.filter.modified"))
                : Component.translatable("metallum.presets.filter.modified");
    }

    private Component presetDropdownLabel() {
        if (session == null) {
            return Component.literal("—");
        }
        String name = session.activeEntry().name();
        if (session.isDirty()) {
            name = name + " *";
        }
        String text = name + " ▾";
        int maxW = presetButton != null ? Math.max(40, presetButton.getWidth() - 12) : 140;
        if (font.width(text) <= maxW) {
            return Component.literal(text);
        }
        String base = font.plainSubstrByWidth(name, Math.max(8, maxW - font.width("… ▾")));
        return Component.literal(base + "… ▾");
    }

    private void togglePeekMode() {
        peekMode = !peekMode;
        if (!peekMode) {
            draggedSpec = null;
        }
        rebuildPeekStrip();
        syncPeekCollapseVisibility();
    }

    @SuppressWarnings("unchecked")
    private void rebuildPeekStrip() {
        peekSlider = null;
        peekStripReset = null;
        peekStripEye = null;
        if (!peekMode || !(draggedSpec instanceof StyleParameterSpec<?> spec)
                || spec.controlType() != StyleControlType.SLIDER || session == null) {
            return;
        }
        StyleParameterSpec<Float> floatSpec = (StyleParameterSpec<Float>) spec;
        int stripW = Math.min(460, screenWidth - 24);
        int stripX = (screenWidth - stripW) / 2;
        int stripY = screenHeight - 34;
        int eyeW = 22;
        int resetW = 20;
        int labelW = Math.clamp(font.width(floatSpec.displayName()) + 10, 72, 150);
        int sliderW = Math.max(80, stripW - labelW - eyeW - resetW - 18);

        peekSlider = StyleControlList.createSliderWidget(sliderW, floatSpec, new StyleControlList.Host() {
            @Override public StyleDraft draft() { return currentDraft(); }
            @Override public void applyDraft(final StyleDraft next) {
                session.updateDraft(next);
                refreshHeaderAndRows();
            }
            @Override public void resetParameter(final StyleParameterSpec<?> ignored) { }
            @Override public void openColorPicker(final StyleParameterSpec<LinearColor> ignored) { }
            @Override public void openResourcePicker(final StyleParameterSpec<String> ignored) { }
            @Override public void onSliderDragState(final StyleParameterSpec<?> s, final boolean dragging) {
                if (!dragging) {
                    draggedSpec = null;
                    rebuildPeekStrip();
                    syncPeekCollapseVisibility();
                }
            }
            @Override public boolean isPeekMode() { return true; }
        });
        peekSlider.setPosition(stripX + labelW + 6, stripY + 2);

        peekStripReset = Button.builder(Component.literal("↺"), ignored -> {
            session.resetParameter(floatSpec);
            refreshHeaderAndRows();
        }).bounds(stripX + labelW + 6 + sliderW + 4, stripY + 2, resetW, 20).build();
        peekStripReset.active = floatSpec.isModified(currentDraft());

        peekStripEye = Button.builder(Component.literal("👁"), ignored -> togglePeekMode())
                .bounds(stripX + stripW - eyeW - 4, stripY + 2, eyeW, 20).build();
    }

    private Component formatDraggedSliderLabel() {
        if (draggedSpec == null || session == null) {
            return Component.empty();
        }
        @SuppressWarnings("unchecked")
        StyleParameterSpec<Object> objSpec = (StyleParameterSpec<Object>) draggedSpec;
        return objSpec.formatValue(objSpec.get(session.draft()));
    }

    private void syncPeekCollapseVisibility() {
        boolean collapsed = isPeekCollapsed();
        for (AbstractWidget widget : normalWidgets) {
            widget.visible = !collapsed;
        }
    }

    private <T extends AbstractWidget> T registerNormalWidget(final T widget) {
        normalWidgets.add(widget);
        return host.addWidget(widget);
    }

    private StyleDraft currentDraft() {
        return session != null
                ? session.draft()
                : StyleDraft.defaultsFor(com.metallum.client.renderer.style.VisualStyle.DEFAULT, "Default");
    }

    private void openPresetPicker() {
        if (session == null) {
            return;
        }
        openModal(new StyleOverlayModal.PresetPickerPopup(
                Minecraft.getInstance(),
                font,
                session.presets(),
                session.activeEntry().id(),
                entry -> {
                    session.selectPreset(entry);
                    notifyStatus(Component.translatable("metallum.presets.status.selected", entry.name()), false);
                    host.rebuild();
                },
                this::closeModal
        ));
    }

    private void handleSaveAction() {
        if (session == null) {
            return;
        }
        if (session.activeEntry().builtIn()) {
            openSaveAsPopup(suggestedNewPresetName());
            return;
        }
        try {
            PresetEntry saved = session.overwriteActive();
            notifyStatus(Component.translatable("metallum.presets.saved", saved.name()), false);
            refreshHeaderAndRows();
        } catch (IOException exception) {
            fileError(exception);
        }
    }

    private void openSaveAsPopup(final String initialName) {
        openModal(new StyleOverlayModal.PresetNamePopup(
                font,
                Component.translatable("metallum.presets.modal.save_as"),
                Component.translatable("metallum.presets.save_short"),
                initialName,
                newName -> {
                    try {
                        PresetEntry saved = session.saveAsNew(newName);
                        notifyStatus(Component.translatable("metallum.presets.saved", saved.name()), false);
                        host.rebuild();
                    } catch (IOException exception) {
                        fileError(exception);
                    } catch (IllegalArgumentException invalid) {
                        notifyStatus(Component.translatable("metallum.presets.invalid_name"), true);
                    }
                },
                this::closeModal
        ));
    }

    private void openMoreActionsMenu() {
        if (session == null || moreButton == null) {
            return;
        }
        boolean isUserPreset = !session.activeEntry().builtIn();
        List<StyleOverlayModal.MoreActionsPopup.ActionItem> items = List.of(
                new StyleOverlayModal.MoreActionsPopup.ActionItem(
                        Component.translatable("metallum.presets.action.save_as"),
                        true,
                        () -> openSaveAsPopup(suggestedNewPresetName())
                ),
                new StyleOverlayModal.MoreActionsPopup.ActionItem(
                        Component.translatable("metallum.presets.action.rename"),
                        isUserPreset,
                        () -> openModal(new StyleOverlayModal.PresetNamePopup(
                                font,
                                Component.translatable("metallum.presets.modal.rename"),
                                Component.translatable("metallum.presets.action.rename"),
                                session.activeEntry().name(),
                                newName -> {
                                    try {
                                        session.renameActive(newName);
                                        notifyStatus(Component.translatable("metallum.presets.renamed"), false);
                                        refreshHeaderAndRows();
                                    } catch (IOException exception) {
                                        fileError(exception);
                                    } catch (IllegalArgumentException invalid) {
                                        notifyStatus(Component.translatable("metallum.presets.invalid_name"), true);
                                    }
                                },
                                this::closeModal
                        ))
                ),
                new StyleOverlayModal.MoreActionsPopup.ActionItem(
                        Component.translatable("metallum.presets.action.duplicate"),
                        true,
                        () -> {
                            try {
                                String copyName = suggestedCopyName(session.activeEntry().name());
                                PresetEntry duplicated = session.duplicateActive(copyName);
                                notifyStatus(Component.translatable("metallum.presets.saved", duplicated.name()), false);
                                host.rebuild();
                            } catch (IOException exception) {
                                fileError(exception);
                            }
                        }
                ),
                new StyleOverlayModal.MoreActionsPopup.ActionItem(
                        Component.translatable("metallum.presets.action.delete"),
                        isUserPreset,
                        () -> {
                            try {
                                session.deleteActive();
                                notifyStatus(Component.translatable("metallum.presets.deleted"), false);
                                host.rebuild();
                            } catch (IOException exception) {
                                fileError(exception);
                            }
                        }
                ),
                new StyleOverlayModal.MoreActionsPopup.ActionItem(
                        Component.translatable("metallum.presets.action.reset_edits"),
                        session.isDirty(),
                        () -> {
                            session.resetEditsToPreset();
                            notifyStatus(Component.translatable("metallum.presets.status.reset_edits"), false);
                            refreshHeaderAndRows();
                        }
                ),
                new StyleOverlayModal.MoreActionsPopup.ActionItem(
                        Component.translatable("metallum.presets.action.export_code"),
                        true,
                        () -> {
                            try {
                                String shareCode = session.exportActiveShareCode();
                                Minecraft.getInstance().keyboardHandler.setClipboard(shareCode);
                                notifyStatus(Component.translatable("metallum.presets.status.exported_code"), false);
                            } catch (RuntimeException error) {
                                String reason = error.getMessage() == null ? "encode error" : error.getMessage();
                                notifyStatus(Component.translatable("metallum.presets.status.import_error_reason", reason), true);
                            }
                        }
                ),
                new StyleOverlayModal.MoreActionsPopup.ActionItem(
                        Component.translatable("metallum.presets.action.export_json"),
                        true,
                        () -> {
                            Minecraft.getInstance().keyboardHandler.setClipboard(session.exportActiveJson());
                            notifyStatus(Component.translatable("metallum.presets.status.exported_json"), false);
                        }
                ),
                new StyleOverlayModal.MoreActionsPopup.ActionItem(
                        Component.translatable("metallum.presets.action.import_clipboard"),
                        true,
                        () -> {
                            try {
                                String clip = Minecraft.getInstance().keyboardHandler.getClipboard();
                                PresetEntry imported = session.importFromJson(clip);
                                notifyStatus(Component.translatable("metallum.presets.status.imported", imported.name()), false);
                                host.rebuild();
                            } catch (IllegalArgumentException invalid) {
                                String reason = invalid.getMessage() != null && !invalid.getMessage().isBlank()
                                        ? invalid.getMessage()
                                        : Component.translatable("metallum.presets.status.import_invalid").getString();
                                notifyStatus(Component.translatable("metallum.presets.status.import_error_reason", reason), true);
                            } catch (IOException exception) {
                                fileError(exception);
                            }
                        }
                ),
                new StyleOverlayModal.MoreActionsPopup.ActionItem(
                        Component.translatable("metallum.presets.action.reload"),
                        true,
                        () -> {
                            try {
                                int count = session.reloadPresets();
                                notifyStatus(Component.translatable("metallum.presets.status.reloaded", count), false);
                                host.rebuild();
                            } catch (IOException exception) {
                                fileError(exception);
                            }
                        }
                )
        );
        openModal(new StyleOverlayModal.MoreActionsPopup(
                moreButton.getX() + moreButton.getWidth(),
                moreButton.getY() + moreButton.getHeight(),
                items,
                this::closeModal
        ));
    }

    private String suggestedNewPresetName() {
        if (session == null) {
            return Component.translatable("metallum.presets.default_name").getString();
        }
        if (!session.activeEntry().builtIn()) {
            return suggestedCopyName(session.activeEntry().name());
        }
        return Component.translatable("metallum.presets.default_name").getString()
                + " (" + session.activeEntry().name() + ")";
    }

    private static String suggestedCopyName(final String base) {
        String candidate = base + " (2)";
        return candidate.length() <= com.metallum.client.renderer.style.AppearancePreset.MAX_NAME_LENGTH
                ? candidate
                : base.substring(0, com.metallum.client.renderer.style.AppearancePreset.MAX_NAME_LENGTH - 4) + " (2)";
    }

    private void openModal(final StyleOverlayModal modal) {
        this.activeModal = modal;
        this.activeModal.layout(screenWidth, screenHeight);
    }

    private void closeModal() {
        this.activeModal = null;
    }

    private void fileError(final IOException exception) {
        notifyStatus(Component.translatable("metallum.presets.file_error"), true);
        Metallum.LOGGER.warn("Failed to access style preset repository", exception);
    }

    private void notifyStatus(final Component message, final boolean error) {
        this.toastMessage = message;
        this.toastError = error;
        this.toastExpiresAtNanos = System.nanoTime() + TOAST_DURATION_NANOS;
        statusConsumer.accept(message);
    }

    void renderChrome(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY, final float partialTick) {
        if (isPeekCollapsed()) {
            renderPeekDragStrip(graphics, mouseX, mouseY, partialTick);
            return;
        }
        if (!peekMode) {
            // Subtle 1px divider below top preset bar
            graphics.fill(left, top + 24, left + editorWidth, top + 25, 0x38FFFFFF);
        }
        if (presetButton != null && !peekMode) {
            String labelText = Component.translatable("metallum.presets.bar.label").getString();
            if (editorWidth >= 420) {
                graphics.text(font, labelText, left, top + (20 - font.lineHeight) / 2, 0xFFD0D5DE);
            }
        }
        if (peekButton != null && peekMode) {
            graphics.outline(peekButton.getX() - 1, peekButton.getY() - 1,
                    peekButton.getWidth() + 2, peekButton.getHeight() + 2, 0xFFFFD24A);
        }
        for (CategoryButtonEntry entry : categoryButtons) {
            if (entry.category() == activeCategory) {
                Button btn = entry.button();
                graphics.fill(btn.getX(), btn.getY(), btn.getX() + 3, btn.getY() + btn.getHeight(), 0xFFFFD24A);
            }
        }
    }

    void renderOverlay(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY, final float partialTick) {
        renderToastBanner(graphics);
        if (activeModal != null) {
            activeModal.render(graphics, mouseX, mouseY, partialTick);
        }
    }

    private void renderToastBanner(final GuiGraphicsExtractor graphics) {
        if (toastMessage == null || font == null) {
            return;
        }
        long remaining = toastExpiresAtNanos - System.nanoTime();
        if (remaining <= 0L) {
            toastMessage = null;
            return;
        }
        float alpha = remaining < TOAST_FADE_NANOS
                ? Math.clamp((float) remaining / (float) TOAST_FADE_NANOS, 0.0f, 1.0f)
                : 1.0f;
        int alphaByte = Math.clamp(Math.round(alpha * 255.0f), 0, 255);
        if (alphaByte <= 4) {
            return;
        }
        int maxW = Math.max(120, editorWidth - 24);
        String rawText = toastMessage.getString();
        String text = font.width(rawText) <= maxW - 14
                ? rawText
                : font.plainSubstrByWidth(rawText, Math.max(0, maxW - 14 - font.width("…"))) + "…";
        int boxW = Math.min(maxW, font.width(text) + 16);
        int boxH = 18;
        int boxX = left + (editorWidth - boxW) / 2;
        int boxY = top + Math.max(28, editorHeight - boxH - 4);
        int bgAlpha = Math.round(alpha * 0xDC);
        int bg = (bgAlpha << 24) | 0x14171E;
        int border = (alphaByte << 24) | (toastError ? 0xFF6666 : 0x58C472);
        int textColor = (alphaByte << 24) | (toastError ? 0xFFD2D2 : 0xF0F4FA);
        graphics.fill(boxX, boxY, boxX + boxW, boxY + boxH, bg);
        graphics.outline(boxX, boxY, boxW, boxH, border);
        graphics.centeredText(font, text, boxX + boxW / 2, boxY + (boxH - font.lineHeight) / 2 + 1, textColor);
    }

    private void renderPeekDragStrip(
            final GuiGraphicsExtractor graphics,
            final int mouseX,
            final int mouseY,
            final float partialTick
    ) {
        if (peekSlider == null || draggedSpec == null) {
            return;
        }
        int stripW = Math.min(460, screenWidth - 24);
        int stripX = (screenWidth - stripW) / 2;
        int stripY = screenHeight - 34;
        graphics.fill(stripX, stripY, stripX + stripW, stripY + 24, 0xB8101218);
        graphics.outline(stripX, stripY, stripW, 24, 0x90FFFFFF);

        int labelW = Math.clamp(font.width(draggedSpec.displayName()) + 10, 72, 150);
        String name = draggedSpec.displayName().getString();
        String trimmed = font.width(name) <= labelW - 6
                ? name
                : font.plainSubstrByWidth(name, Math.max(0, labelW - 6 - font.width("…"))) + "…";
        graphics.text(font, trimmed, stripX + 6, stripY + (24 - font.lineHeight) / 2, 0xFFFFFFFF);
        peekSlider.extractRenderState(graphics, mouseX, mouseY, partialTick);
        if (peekStripReset != null) {
            peekStripReset.extractRenderState(graphics, mouseX, mouseY, partialTick);
        }
        if (peekStripEye != null) {
            peekStripEye.extractRenderState(graphics, mouseX, mouseY, partialTick);
            graphics.outline(peekStripEye.getX() - 1, peekStripEye.getY() - 1,
                    peekStripEye.getWidth() + 2, peekStripEye.getHeight() + 2, 0xFFFFD24A);
        }
    }

    boolean isPeekActive() {
        return peekMode;
    }

    boolean isPeekCollapsed() {
        return peekMode && draggedSpec != null && peekSlider != null;
    }

    boolean hasModalOpen() {
        return activeModal != null;
    }

    boolean hasSessionChanges() {
        return session != null && session.hasSessionChanges();
    }

    boolean changed() {
        return hasSessionChanges();
    }

    private void syncActiveContextFromEditor() {
        boolean worldMode = effectiveSourceMode() == PreviewSourceMode.WORLD;
        PreviewCondition cond = activeCondition(activeCategory);
        StyleWorldPreviewOverride.applyCondition(cond, worldMode && activeCategory.supportsWorldConditionOverride());
        if (activeCategory == StyleCategory.DIMENSIONS) {
            StyleContext ctx = switch (cond) {
                case NETHER -> StyleContext.NETHER;
                case END -> StyleContext.THE_END;
                case CAVE -> StyleContext.CAVE;
                case UNDERWATER -> StyleContext.UNDERWATER;
                default -> StyleContext.NETHER;
            };
            if (session != null) {
                session.setActiveContext(ctx);
            }
            VisualStyleRuntime.setPreviewForcedContext(ctx);
        } else {
            VisualStyleRuntime.setPreviewForcedContext(null);
        }
        syncLivePreviewCapturer();
    }

    boolean commit(final Runnable onSuccess) {
        try {
            if (hasSessionChanges()) {
                session.commit();
            }
        } catch (IOException exception) {
            notifyStatus(Component.translatable("metallum.presets.apply_error"), true);
            Metallum.LOGGER.warn("Failed to apply visual style", exception);
            return false;
        }
        pausePreviewOverrides();
        onSuccess.run();
        return true;
    }

    void cancel() {
        StyleWorldPreviewOverride.clear();
        LiveWorldPreviewCapturer.instance().onEditorDisposed();
        VisualStyleRuntime.setPreviewForcedContext(null);
        if (session != null && session.hasSessionChanges()) {
            session.rollback();
        }
    }

    void pausePreviewOverrides() {
        StyleWorldPreviewOverride.clear();
        LiveWorldPreviewCapturer.instance().onEditorDisposed();
        VisualStyleRuntime.setPreviewForcedContext(null);
    }

    void dispose() {
        StyleWorldPreviewOverride.clear();
        LiveWorldPreviewCapturer.instance().onEditorDisposed();
        VisualStyleRuntime.setPreviewForcedContext(null);
        previewRenderer.close();
    }

    // Input delegation for inline modal popups and the peek drag strip
    boolean handleMouseClicked(final MouseButtonEvent event, final boolean isDoubleClick) {
        if (activeModal != null) {
            return activeModal.mouseClicked(event, isDoubleClick);
        }
        if (isPeekCollapsed()) {
            if (peekSlider.mouseClicked(event, isDoubleClick)) return true;
            if (peekStripReset != null && peekStripReset.mouseClicked(event, isDoubleClick)) return true;
            if (peekStripEye != null && peekStripEye.mouseClicked(event, isDoubleClick)) return true;
            return true;
        }
        return false;
    }

    boolean handleMouseDragged(final MouseButtonEvent event, final double dragX, final double dragY) {
        if (activeModal != null) {
            return activeModal.mouseDragged(event, dragX, dragY);
        }
        if (isPeekCollapsed() && peekSlider != null) {
            return peekSlider.mouseDragged(event, dragX, dragY);
        }
        return false;
    }

    boolean handleMouseReleased(final MouseButtonEvent event) {
        if (activeModal != null) {
            return activeModal.mouseReleased(event);
        }
        if (draggedSpec != null) {
            boolean handled = peekSlider != null && peekSlider.mouseReleased(event);
            draggedSpec = null;
            rebuildPeekStrip();
            syncPeekCollapseVisibility();
            return handled;
        }
        return false;
    }

    boolean handleMouseScrolled(final double mouseX, final double mouseY, final double scrollX, final double scrollY) {
        if (activeModal != null) {
            return activeModal.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
        }
        return false;
    }

    boolean handleKeyPressed(final KeyEvent event) {
        if (activeModal != null) {
            return activeModal.keyPressed(event);
        }
        if (event.isEscape() && peekMode) {
            togglePeekMode();
            return true;
        }
        return false;
    }

    boolean handleCharTyped(final CharacterEvent event) {
        if (activeModal != null) {
            return activeModal.charTyped(event);
        }
        return false;
    }
}
