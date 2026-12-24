package com.metallum.client.gui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/** Standalone two-column Style Editor screen opened from Sodium's MacLuma page. */
public final class AppearancePresetScreen extends Screen {
    private static final int FOOTER_MARGIN = 36;
    private final Screen parent;
    private final StylePresetEditor editor = new StylePresetEditor();
    private Button cancelButton;
    private Button doneButton;
    private Component status = Component.translatable("metallum.presets.scope");

    public AppearancePresetScreen(final Screen parent) {
        super(Component.translatable("metallum.presets.title"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        int editorWidth = Math.min(720, width - 24);
        int editorLeft = (width - editorWidth) / 2;
        int editorTop = 48;
        int editorHeight = Math.max(140, height - FOOTER_MARGIN - editorTop);
        boolean pending = hasPendingSettingsChanges();
        if (pending) {
            status = Component.translatable("metallum.presets.apply_first");
        }
        editor.init(
                minecraft,
                font,
                editorLeft,
                editorTop,
                editorWidth,
                editorHeight,
                width,
                height,
                pending,
                new StylePresetEditor.WidgetHost() {
                    @Override
                    public <T extends AbstractWidget> T addWidget(final T widget) {
                        return addRenderableWidget(widget);
                    }

                    @Override
                    public void rebuild() {
                        rebuildWidgets();
                    }
                },
                message -> status = message
        );

        int footerY = height - 28;
        int buttonWidth = Math.min(150, Math.max(60, (Math.min(420, width - 36) - 8) / 2));
        cancelButton = addRenderableWidget(Button.builder(Component.translatable("metallum.settings.cancel"),
                        ignored -> onClose())
                .bounds(width / 2 - buttonWidth - 4, footerY, buttonWidth, 20).build());
        doneButton = addRenderableWidget(Button.builder(Component.translatable("gui.done"),
                        ignored -> saveAndClose())
                .bounds(width / 2 + 4, footerY, buttonWidth, 20).build());
    }

    private static boolean hasPendingSettingsChanges() {
        return SettingsIntegration.installed().hasPendingChanges();
    }

    @Override
    public void extractBackground(final GuiGraphicsExtractor graphics, final int mouseX,
                                  final int mouseY, final float partialTick) {
        if (editor.isPeekActive() && minecraft != null && minecraft.level != null) {
            return;
        }
        super.extractBackground(graphics, mouseX, mouseY, partialTick);
    }

    @Override
    public void extractRenderState(final GuiGraphicsExtractor graphics, final int mouseX,
                                   final int mouseY, final float partialTick) {
        boolean collapsed = editor.isPeekCollapsed();
        if (cancelButton != null) cancelButton.visible = !collapsed;
        if (doneButton != null) doneButton.visible = !collapsed;

        int passMouseX = editor.hasModalOpen() ? -1 : mouseX;
        int passMouseY = editor.hasModalOpen() ? -1 : mouseY;
        super.extractRenderState(graphics, passMouseX, passMouseY, partialTick);
        if (!collapsed) {
            graphics.centeredText(font, title, width / 2, 12, 0xffffffff);
            int statusWidth = Math.min(720, width - 24);
            graphics.textWithWordWrap(font, status, (width - statusWidth) / 2, 28, statusWidth, 0xffbbbbbb);
        }
        editor.renderChrome(graphics, mouseX, mouseY, partialTick);
        editor.renderOverlay(graphics, mouseX, mouseY, partialTick);
    }

    private void saveAndClose() {
        boolean editedStyle = editor.hasSessionChanges();
        editor.commit(() -> {
            if (editedStyle) SettingsIntegration.installed().synchronize();
            minecraft.gui.setScreen(parent);
        });
    }

    @Override
    public void onClose() {
        editor.cancel();
        minecraft.gui.setScreen(parent);
    }

    @Override
    public boolean mouseClicked(final MouseButtonEvent event, final boolean isDoubleClick) {
        if (editor.handleMouseClicked(event, isDoubleClick)) {
            return true;
        }
        return super.mouseClicked(event, isDoubleClick);
    }

    @Override
    public boolean mouseDragged(final MouseButtonEvent event, final double dragX, final double dragY) {
        if (editor.handleMouseDragged(event, dragX, dragY)) {
            return true;
        }
        return super.mouseDragged(event, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(final MouseButtonEvent event) {
        if (editor.handleMouseReleased(event)) {
            return true;
        }
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseScrolled(final double mouseX, final double mouseY, final double scrollX, final double scrollY) {
        if (editor.handleMouseScrolled(mouseX, mouseY, scrollX, scrollY)) {
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(final KeyEvent event) {
        if (editor.handleKeyPressed(event)) {
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean charTyped(final CharacterEvent event) {
        if (editor.handleCharTyped(event)) {
            return true;
        }
        return super.charTyped(event);
    }

    @Override
    public void removed() {
        editor.dispose();
        super.removed();
    }
}
