package com.metallum.client.gui.style;

import com.metallum.client.renderer.style.AppearancePreset;
import com.metallum.client.renderer.style.ColorGradingProfile;
import com.metallum.client.renderer.style.CubeLut;
import com.metallum.client.renderer.style.LinearColor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Lightweight inline modal overlays rendered inside the Style Editor so parent screen
 * session state, scroll position, and live world preview remain completely uninterrupted.
 */
public interface StyleOverlayModal {
    void layout(int screenWidth, int screenHeight);
    void render(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick);
    boolean mouseClicked(MouseButtonEvent event, boolean isDoubleClick);
    boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY);
    boolean mouseReleased(MouseButtonEvent event);
    boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY);
    boolean keyPressed(KeyEvent event);
    boolean charTyped(CharacterEvent event);

    /** Searchable preset picker showing Built-in styles and unlimited User presets. */
    final class PresetPickerPopup implements StyleOverlayModal {
        private final Minecraft minecraft;
        private final Font font;
        private final List<PresetEntry> allEntries;
        private final String activeId;
        private final Consumer<PresetEntry> onSelect;
        private final Runnable onClose;

        private EditBox searchBox;
        private Button closeButton;
        private PresetList list;
        private int boxX, boxY, boxW, boxH;
        private String query = "";

        public PresetPickerPopup(
                final Minecraft minecraft,
                final Font font,
                final List<PresetEntry> allEntries,
                final String activeId,
                final Consumer<PresetEntry> onSelect,
                final Runnable onClose
        ) {
            this.minecraft = minecraft;
            this.font = font;
            this.allEntries = List.copyOf(allEntries);
            this.activeId = activeId;
            this.onSelect = onSelect;
            this.onClose = onClose;
        }

        @Override
        public void layout(final int screenWidth, final int screenHeight) {
            boxW = Math.min(340, screenWidth - 24);
            boxH = Math.min(256, screenHeight - 32);
            boxX = (screenWidth - boxW) / 2;
            boxY = (screenHeight - boxH) / 2;

            String prevQuery = searchBox != null ? searchBox.getValue() : query;
            searchBox = new EditBox(font, boxX + 10, boxY + 28, boxW - 44, 18,
                    Component.translatable("metallum.presets.picker.search"));
            searchBox.setHint(Component.translatable("metallum.presets.picker.search"));
            searchBox.setValue(prevQuery);
            searchBox.setResponder(text -> {
                query = text;
                rebuildList();
            });
            searchBox.setFocused(true);

            closeButton = Button.builder(Component.literal("✕"), ignored -> onClose.run())
                    .bounds(boxX + boxW - 30, boxY + 27, 20, 20).build();

            int listY = boxY + 52;
            int listH = Math.max(40, boxH - 60);
            list = new PresetList(minecraft, boxW - 16, listH, listY, boxX + 8);
            rebuildList();
        }

        private void rebuildList() {
            if (list == null) {
                return;
            }
            list.clearAll();
            String normalized = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
            List<PresetEntry> builtIn = new ArrayList<>();
            List<PresetEntry> user = new ArrayList<>();
            for (PresetEntry entry : allEntries) {
                String parentName = entry.parentName();
                if (!normalized.isEmpty()
                        && !entry.name().toLowerCase(Locale.ROOT).contains(normalized)
                        && !entry.id().toLowerCase(Locale.ROOT).contains(normalized)
                        && !parentName.toLowerCase(Locale.ROOT).contains(normalized)) {
                    continue;
                }
                if (entry.builtIn()) {
                    builtIn.add(entry);
                } else {
                    user.add(entry);
                }
            }
            if (!builtIn.isEmpty()) {
                list.addItem(new PickerHeader(font, Component.translatable("metallum.presets.picker.builtin")));
                for (PresetEntry entry : builtIn) {
                    list.addItem(new PickerEntry(font, entry, entry.id().equals(activeId), () -> {
                        onSelect.accept(entry);
                        onClose.run();
                    }));
                }
            }
            if (!user.isEmpty()) {
                list.addItem(new PickerHeader(font, Component.translatable("metallum.presets.picker.custom")));
                for (PresetEntry entry : user) {
                    list.addItem(new PickerEntry(font, entry, entry.id().equals(activeId), () -> {
                        onSelect.accept(entry);
                        onClose.run();
                    }));
                }
            }
            if (builtIn.isEmpty() && user.isEmpty()) {
                list.addItem(new PickerEmpty(font));
            }
        }

        @Override
        public void render(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY, final float partialTick) {
            graphics.fill(0, 0, graphics.guiWidth(), graphics.guiHeight(), 0x88000000);
            graphics.fill(boxX, boxY, boxX + boxW, boxY + boxH, 0xF0181A20);
            graphics.outline(boxX, boxY, boxW, boxH, 0xFF686E7A);
            graphics.centeredText(font, Component.translatable("metallum.presets.picker.title"),
                    boxX + boxW / 2, boxY + 9, 0xFFFFFFFF);
            searchBox.extractRenderState(graphics, mouseX, mouseY, partialTick);
            closeButton.extractRenderState(graphics, mouseX, mouseY, partialTick);
            list.extractRenderState(graphics, mouseX, mouseY, partialTick);
        }

        @Override
        public boolean mouseClicked(final MouseButtonEvent event, final boolean isDoubleClick) {
            if (event.x() < boxX || event.x() > boxX + boxW || event.y() < boxY || event.y() > boxY + boxH) {
                onClose.run();
                return true;
            }
            if (closeButton.mouseClicked(event, isDoubleClick)) {
                return true;
            }
            if (searchBox.mouseClicked(event, isDoubleClick)) {
                searchBox.setFocused(true);
                return true;
            }
            searchBox.setFocused(false);
            return list.mouseClicked(event, isDoubleClick) || true;
        }

        @Override
        public boolean mouseDragged(final MouseButtonEvent event, final double dragX, final double dragY) {
            return list.mouseDragged(event, dragX, dragY);
        }

        @Override
        public boolean mouseReleased(final MouseButtonEvent event) {
            return list.mouseReleased(event);
        }

        @Override
        public boolean mouseScrolled(final double mouseX, final double mouseY, final double scrollX, final double scrollY) {
            return list.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
        }

        @Override
        public boolean keyPressed(final KeyEvent event) {
            if (event.isEscape()) {
                onClose.run();
                return true;
            }
            return searchBox.keyPressed(event) || true;
        }

        @Override
        public boolean charTyped(final CharacterEvent event) {
            return searchBox.charTyped(event) || true;
        }

        private static final class PresetList extends ObjectSelectionList<PickerRow> {
            private PresetList(final Minecraft mc, final int width, final int height, final int y, final int x) {
                super(mc, width, height, y, 22);
                setX(x);
                this.centerListVertically = false;
            }

            void clearAll() { clearEntries(); }
            void addItem(final PickerRow row) { addEntry(row); }

            @Override public int getRowLeft() { return getX() + 2; }
            @Override public int getRowWidth() { return Math.max(60, getWidth() - 12); }
            @Override protected int scrollBarX() { return getX() + getWidth() - scrollbarWidth() - 1; }
            @Override protected void extractListBackground(final GuiGraphicsExtractor graphics) { }
            @Override protected void extractListSeparators(final GuiGraphicsExtractor graphics) { }
        }

        private abstract static class PickerRow extends ObjectSelectionList.Entry<PickerRow> {
        }

        private static final class PickerHeader extends PickerRow {
            private final Font font;
            private final Component title;

            private PickerHeader(final Font font, final Component title) {
                this.font = font;
                this.title = title;
            }

            @Override
            public void extractContent(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY,
                                       final boolean hovered, final float partialTick) {
                StyleControlList.drawSectionDivider(graphics, font, title,
                        getContentX(), getContentWidth(), getContentY(), getContentHeight());
            }

            @Override
            public Component getNarration() {
                return title;
            }
        }

        private static final class PickerEmpty extends PickerRow {
            private final Font font;

            private PickerEmpty(final Font font) {
                this.font = font;
            }

            @Override
            public void extractContent(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY,
                                       final boolean hovered, final float partialTick) {
                graphics.centeredText(font, Component.translatable("metallum.presets.empty_filter"),
                        getContentX() + getContentWidth() / 2, getContentY() + 6, 0xFF9E9E9E);
            }

            @Override
            public Component getNarration() {
                return Component.empty();
            }
        }

        private static final class PickerEntry extends PickerRow {
            private final Font font;
            private final PresetEntry entry;
            private final boolean selected;
            private final Runnable onPick;

            private PickerEntry(final Font font, final PresetEntry entry, final boolean selected, final Runnable onPick) {
                this.font = font;
                this.entry = entry;
                this.selected = selected;
                this.onPick = onPick;
            }

            @Override
            public void extractContent(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY,
                                       final boolean hovered, final float partialTick) {
                int x = getContentX();
                int y = getContentY();
                int w = getContentWidth();
                int h = getContentHeight();
                if (hovered) {
                    graphics.fill(x, y, x + w, y + h, 0x26FFFFFF);
                } else if (selected) {
                    graphics.fill(x, y, x + w, y + h, 0x18FFFFFF);
                }
                String styleTag = entry.definition().parentId() != null
                        ? entry.parentName()
                        : entry.definition().sourceLayer().name().toLowerCase(Locale.ROOT);
                int tagW = font.width(styleTag) + 6;
                String prefix = selected ? "✓ " : "  ";
                int nameBudget = Math.max(30, w - tagW - 10 - font.width(prefix));
                String name = entry.name();
                String trimmed = font.width(name) <= nameBudget
                        ? name
                        : font.plainSubstrByWidth(name, Math.max(0, nameBudget - font.width("…"))) + "…";
                int textY = y + (h - font.lineHeight) / 2;
                graphics.text(font, prefix + trimmed, x + 4, textY, selected ? 0xFFFFE48F : 0xFFFFFFFF);
                graphics.text(font, styleTag, x + w - tagW, textY, 0xFF9DA5B4);
            }

            @Override
            public boolean mouseClicked(final MouseButtonEvent event, final boolean isDoubleClick) {
                onPick.run();
                return true;
            }

            @Override
            public Component getNarration() {
                return Component.literal(entry.name());
            }
        }
    }

    /** Searchable 3D LUT / resource picker grouped by None, Built-in, Resource Packs, and User Config. */
    final class StyleResourcePickerPopup implements StyleOverlayModal {
        private final Minecraft minecraft;
        private final Font font;
        private final Component title;
        private final List<CubeLut> luts;
        private final String activeId;
        private final Consumer<String> onSelect;
        private final Runnable onClose;

        private EditBox searchBox;
        private Button closeButton;
        private ResourceList list;
        private int boxX, boxY, boxW, boxH;
        private String query = "";

        public StyleResourcePickerPopup(
                final Minecraft minecraft,
                final Font font,
                final Component title,
                final List<CubeLut> luts,
                final String activeId,
                final Consumer<String> onSelect,
                final Runnable onClose
        ) {
            this.minecraft = minecraft;
            this.font = font;
            this.title = title;
            this.luts = List.copyOf(luts);
            this.activeId = activeId == null || activeId.isBlank() ? ColorGradingProfile.LUT_NONE : activeId;
            this.onSelect = onSelect;
            this.onClose = onClose;
        }

        @Override
        public void layout(final int screenWidth, final int screenHeight) {
            boxW = Math.min(340, screenWidth - 24);
            boxH = Math.min(256, screenHeight - 32);
            boxX = (screenWidth - boxW) / 2;
            boxY = (screenHeight - boxH) / 2;

            String prevQuery = searchBox != null ? searchBox.getValue() : query;
            searchBox = new EditBox(font, boxX + 10, boxY + 28, boxW - 44, 18,
                    Component.translatable("metallum.presets.lut.picker.search"));
            searchBox.setHint(Component.translatable("metallum.presets.lut.picker.search"));
            searchBox.setValue(prevQuery);
            searchBox.setResponder(text -> {
                query = text;
                rebuildList();
            });
            searchBox.setFocused(true);

            closeButton = Button.builder(Component.literal("✕"), ignored -> onClose.run())
                    .bounds(boxX + boxW - 30, boxY + 27, 20, 20).build();

            int listY = boxY + 52;
            int listH = Math.max(40, boxH - 60);
            list = new ResourceList(minecraft, boxW - 16, listH, listY, boxX + 8);
            rebuildList();
        }

        private void rebuildList() {
            if (list == null) {
                return;
            }
            list.clearAll();
            String normalized = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
            String noneTitle = Component.translatable("metallum.presets.lut.none").getString();
            boolean showNone = normalized.isEmpty()
                    || noneTitle.toLowerCase(Locale.ROOT).contains(normalized)
                    || ColorGradingProfile.LUT_NONE.contains(normalized);

            List<CubeLut> builtIn = new ArrayList<>();
            List<CubeLut> resourcePacks = new ArrayList<>();
            List<CubeLut> user = new ArrayList<>();
            for (CubeLut lut : luts) {
                if (!normalized.isEmpty()
                        && !lut.title().toLowerCase(Locale.ROOT).contains(normalized)
                        && !lut.id().toLowerCase(Locale.ROOT).contains(normalized)) {
                    continue;
                }
                switch (lut.sourceLayer()) {
                    case BUILTIN -> builtIn.add(lut);
                    case RESOURCE_PACK -> resourcePacks.add(lut);
                    case USER -> user.add(lut);
                }
            }

            if (showNone) {
                list.addItem(new ResourceHeader(font, Component.translatable("metallum.presets.lut.group.none")));
                boolean isNone = ColorGradingProfile.LUT_NONE.equalsIgnoreCase(activeId);
                list.addItem(new ResourceEntry(font, noneTitle, "—", isNone, () -> {
                    onSelect.accept(ColorGradingProfile.LUT_NONE);
                    onClose.run();
                }));
            }
            addGroup("metallum.presets.lut.group.builtin", builtIn);
            addGroup("metallum.presets.lut.group.resource_pack", resourcePacks);
            addGroup("metallum.presets.lut.group.user", user);

            if (!showNone && builtIn.isEmpty() && resourcePacks.isEmpty() && user.isEmpty()) {
                list.addItem(new ResourceEmpty(font));
            }
        }

        private void addGroup(final String headerKey, final List<CubeLut> items) {
            if (items.isEmpty()) {
                return;
            }
            list.addItem(new ResourceHeader(font, Component.translatable(headerKey)));
            for (CubeLut lut : items) {
                boolean selected = lut.id().equals(activeId);
                String tag = lut.size() + "³";
                list.addItem(new ResourceEntry(font, lut.title(), tag, selected, () -> {
                    onSelect.accept(lut.id());
                    onClose.run();
                }));
            }
        }

        @Override
        public void render(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY, final float partialTick) {
            graphics.fill(0, 0, graphics.guiWidth(), graphics.guiHeight(), 0x88000000);
            graphics.fill(boxX, boxY, boxX + boxW, boxY + boxH, 0xF0181A20);
            graphics.outline(boxX, boxY, boxW, boxH, 0xFF686E7A);
            graphics.centeredText(font, title, boxX + boxW / 2, boxY + 9, 0xFFFFFFFF);
            searchBox.extractRenderState(graphics, mouseX, mouseY, partialTick);
            closeButton.extractRenderState(graphics, mouseX, mouseY, partialTick);
            list.extractRenderState(graphics, mouseX, mouseY, partialTick);
        }

        @Override
        public boolean mouseClicked(final MouseButtonEvent event, final boolean isDoubleClick) {
            if (event.x() < boxX || event.x() > boxX + boxW || event.y() < boxY || event.y() > boxY + boxH) {
                onClose.run();
                return true;
            }
            if (closeButton.mouseClicked(event, isDoubleClick)) {
                return true;
            }
            if (searchBox.mouseClicked(event, isDoubleClick)) {
                searchBox.setFocused(true);
                return true;
            }
            searchBox.setFocused(false);
            return list.mouseClicked(event, isDoubleClick) || true;
        }

        @Override
        public boolean mouseDragged(final MouseButtonEvent event, final double dragX, final double dragY) {
            return list.mouseDragged(event, dragX, dragY);
        }

        @Override
        public boolean mouseReleased(final MouseButtonEvent event) {
            return list.mouseReleased(event);
        }

        @Override
        public boolean mouseScrolled(final double mouseX, final double mouseY, final double scrollX, final double scrollY) {
            return list.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
        }

        @Override
        public boolean keyPressed(final KeyEvent event) {
            if (event.isEscape()) {
                onClose.run();
                return true;
            }
            return searchBox.keyPressed(event) || true;
        }

        @Override
        public boolean charTyped(final CharacterEvent event) {
            return searchBox.charTyped(event) || true;
        }

        private static final class ResourceList extends ObjectSelectionList<ResourceRow> {
            private ResourceList(final Minecraft mc, final int width, final int height, final int y, final int x) {
                super(mc, width, height, y, 22);
                setX(x);
                this.centerListVertically = false;
            }

            void clearAll() { clearEntries(); }
            void addItem(final ResourceRow row) { addEntry(row); }

            @Override public int getRowLeft() { return getX() + 2; }
            @Override public int getRowWidth() { return Math.max(60, getWidth() - 12); }
            @Override protected int scrollBarX() { return getX() + getWidth() - scrollbarWidth() - 1; }
            @Override protected void extractListBackground(final GuiGraphicsExtractor graphics) { }
            @Override protected void extractListSeparators(final GuiGraphicsExtractor graphics) { }
        }

        private abstract static class ResourceRow extends ObjectSelectionList.Entry<ResourceRow> {
        }

        private static final class ResourceHeader extends ResourceRow {
            private final Font font;
            private final Component title;

            private ResourceHeader(final Font font, final Component title) {
                this.font = font;
                this.title = title;
            }

            @Override
            public void extractContent(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY,
                                       final boolean hovered, final float partialTick) {
                StyleControlList.drawSectionDivider(graphics, font, title,
                        getContentX(), getContentWidth(), getContentY(), getContentHeight());
            }

            @Override
            public Component getNarration() {
                return title;
            }
        }

        private static final class ResourceEmpty extends ResourceRow {
            private final Font font;

            private ResourceEmpty(final Font font) {
                this.font = font;
            }

            @Override
            public void extractContent(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY,
                                       final boolean hovered, final float partialTick) {
                graphics.centeredText(font, Component.translatable("metallum.presets.empty_filter"),
                        getContentX() + getContentWidth() / 2, getContentY() + 6, 0xFF9E9E9E);
            }

            @Override
            public Component getNarration() {
                return Component.empty();
            }
        }

        private static final class ResourceEntry extends ResourceRow {
            private final Font font;
            private final String label;
            private final String tag;
            private final boolean selected;
            private final Runnable onPick;

            private ResourceEntry(
                    final Font font,
                    final String label,
                    final String tag,
                    final boolean selected,
                    final Runnable onPick
            ) {
                this.font = font;
                this.label = label;
                this.tag = tag;
                this.selected = selected;
                this.onPick = onPick;
            }

            @Override
            public void extractContent(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY,
                                       final boolean hovered, final float partialTick) {
                int x = getContentX();
                int y = getContentY();
                int w = getContentWidth();
                int h = getContentHeight();
                if (hovered) {
                    graphics.fill(x, y, x + w, y + h, 0x26FFFFFF);
                } else if (selected) {
                    graphics.fill(x, y, x + w, y + h, 0x18FFFFFF);
                }
                int tagW = font.width(tag) + 6;
                String prefix = selected ? "✓ " : "  ";
                int nameBudget = Math.max(30, w - tagW - 10 - font.width(prefix));
                String trimmed = font.width(label) <= nameBudget
                        ? label
                        : font.plainSubstrByWidth(label, Math.max(0, nameBudget - font.width("…"))) + "…";
                int textY = y + (h - font.lineHeight) / 2;
                graphics.text(font, prefix + trimmed, x + 4, textY, selected ? 0xFFFFE48F : 0xFFFFFFFF);
                graphics.text(font, tag, x + w - tagW, textY, 0xFF9DA5B4);
            }

            @Override
            public boolean mouseClicked(final MouseButtonEvent event, final boolean isDoubleClick) {
                onPick.run();
                return true;
            }

            @Override
            public Component getNarration() {
                return Component.literal(label);
            }
        }
    }

    /** Compact modal prompt for "Save as..." or "Rename...". */
    final class PresetNamePopup implements StyleOverlayModal {
        private final Font font;
        private final Component title;
        private final Component confirmLabel;
        private final String initialName;
        private final Consumer<String> onConfirm;
        private final Runnable onClose;

        private EditBox nameBox;
        private Button confirmButton;
        private Button cancelButton;
        private Component error = Component.empty();
        private int boxX, boxY, boxW, boxH;

        public PresetNamePopup(
                final Font font,
                final Component title,
                final Component confirmLabel,
                final String initialName,
                final Consumer<String> onConfirm,
                final Runnable onClose
        ) {
            this.font = font;
            this.title = title;
            this.confirmLabel = confirmLabel;
            this.initialName = initialName == null ? "" : initialName;
            this.onConfirm = onConfirm;
            this.onClose = onClose;
        }

        @Override
        public void layout(final int screenWidth, final int screenHeight) {
            boxW = Math.min(280, screenWidth - 24);
            boxH = 104;
            boxX = (screenWidth - boxW) / 2;
            boxY = (screenHeight - boxH) / 2;

            String current = nameBox != null ? nameBox.getValue() : initialName;
            nameBox = new EditBox(font, boxX + 12, boxY + 34, boxW - 24, 20, title);
            nameBox.setMaxLength(AppearancePreset.MAX_NAME_LENGTH);
            nameBox.setValue(current);
            nameBox.setFocused(true);

            int btnW = (boxW - 30) / 2;
            cancelButton = Button.builder(Component.translatable("metallum.settings.cancel"), ignored -> onClose.run())
                    .bounds(boxX + 12, boxY + boxH - 30, btnW, 20).build();
            confirmButton = Button.builder(confirmLabel, ignored -> submit())
                    .bounds(boxX + 18 + btnW, boxY + boxH - 30, btnW, 20).build();
        }

        private void submit() {
            String candidate = nameBox.getValue().strip();
            if (candidate.isEmpty() || candidate.length() > AppearancePreset.MAX_NAME_LENGTH
                    || candidate.codePoints().anyMatch(Character::isISOControl)) {
                error = Component.translatable("metallum.presets.invalid_name");
                return;
            }
            onConfirm.accept(candidate);
            onClose.run();
        }

        @Override
        public void render(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY, final float partialTick) {
            graphics.fill(0, 0, graphics.guiWidth(), graphics.guiHeight(), 0x88000000);
            graphics.fill(boxX, boxY, boxX + boxW, boxY + boxH, 0xF0181A20);
            graphics.outline(boxX, boxY, boxW, boxH, 0xFF686E7A);
            graphics.centeredText(font, title, boxX + boxW / 2, boxY + 11, 0xFFFFFFFF);
            nameBox.extractRenderState(graphics, mouseX, mouseY, partialTick);
            if (!error.getString().isEmpty()) {
                graphics.text(font, error, boxX + 12, boxY + 58, 0xFFFF7070);
            }
            cancelButton.extractRenderState(graphics, mouseX, mouseY, partialTick);
            confirmButton.extractRenderState(graphics, mouseX, mouseY, partialTick);
        }

        @Override
        public boolean mouseClicked(final MouseButtonEvent event, final boolean isDoubleClick) {
            if (event.x() < boxX || event.x() > boxX + boxW || event.y() < boxY || event.y() > boxY + boxH) {
                onClose.run();
                return true;
            }
            if (nameBox.mouseClicked(event, isDoubleClick)) {
                nameBox.setFocused(true);
                return true;
            }
            return confirmButton.mouseClicked(event, isDoubleClick)
                    || cancelButton.mouseClicked(event, isDoubleClick)
                    || true;
        }

        @Override public boolean mouseDragged(final MouseButtonEvent event, final double dragX, final double dragY) { return false; }
        @Override public boolean mouseReleased(final MouseButtonEvent event) { return false; }
        @Override public boolean mouseScrolled(final double mouseX, final double mouseY, final double scrollX, final double scrollY) { return false; }

        @Override
        public boolean keyPressed(final KeyEvent event) {
            if (event.isEscape()) {
                onClose.run();
                return true;
            }
            if (event.isConfirmation()) {
                submit();
                return true;
            }
            return nameBox.keyPressed(event) || true;
        }

        @Override
        public boolean charTyped(final CharacterEvent event) {
            return nameBox.charTyped(event) || true;
        }
    }

    /** Compact dropdown menu anchored under [More ▾]. */
    final class MoreActionsPopup implements StyleOverlayModal {
        public record ActionItem(Component label, boolean enabled, Runnable action) {
        }

        private final int anchorRightX;
        private final int anchorBottomY;
        private final List<ActionItem> items;
        private final Runnable onClose;
        private final List<Button> buttons = new ArrayList<>();
        private int boxX, boxY, boxW, boxH;

        public MoreActionsPopup(
                final int anchorRightX,
                final int anchorBottomY,
                final List<ActionItem> items,
                final Runnable onClose
        ) {
            this.anchorRightX = anchorRightX;
            this.anchorBottomY = anchorBottomY;
            this.items = List.copyOf(items);
            this.onClose = onClose;
        }

        @Override
        public void layout(final int screenWidth, final int screenHeight) {
            buttons.clear();
            boxW = Math.min(184, screenWidth - 16);
            boxH = items.size() * 22 + 8;
            boxX = Math.clamp(anchorRightX - boxW, 8, screenWidth - boxW - 8);
            boxY = Math.clamp(anchorBottomY + 2, 8, screenHeight - boxH - 8);
            for (int i = 0; i < items.size(); i++) {
                ActionItem item = items.get(i);
                Button btn = Button.builder(item.label(), ignored -> {
                    onClose.run();
                    item.action().run();
                }).bounds(boxX + 4, boxY + 4 + i * 22, boxW - 8, 20).build();
                btn.active = item.enabled();
                buttons.add(btn);
            }
        }

        @Override
        public void render(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY, final float partialTick) {
            graphics.fill(boxX, boxY, boxX + boxW, boxY + boxH, 0xF2181A20);
            graphics.outline(boxX, boxY, boxW, boxH, 0xFF686E7A);
            for (AbstractWidget button : buttons) {
                button.extractRenderState(graphics, mouseX, mouseY, partialTick);
            }
        }

        @Override
        public boolean mouseClicked(final MouseButtonEvent event, final boolean isDoubleClick) {
            if (event.x() < boxX || event.x() > boxX + boxW || event.y() < boxY || event.y() > boxY + boxH) {
                onClose.run();
                return true;
            }
            for (Button button : buttons) {
                if (button.mouseClicked(event, isDoubleClick)) {
                    return true;
                }
            }
            return true;
        }

        @Override public boolean mouseDragged(final MouseButtonEvent event, final double dragX, final double dragY) { return false; }
        @Override public boolean mouseReleased(final MouseButtonEvent event) { return false; }
        @Override public boolean mouseScrolled(final double mouseX, final double mouseY, final double scrollX, final double scrollY) { return false; }

        @Override
        public boolean keyPressed(final KeyEvent event) {
            if (event.isEscape()) {
                onClose.run();
                return true;
            }
            return true;
        }

        @Override
        public boolean charTyped(final CharacterEvent event) {
            return false;
        }
    }

    /** Vanilla-styled HSV + HEX + HDR intensity color picker popup for {@link StyleControlType#COLOR}. */
    final class StyleColorPickerPopup implements StyleOverlayModal {
        private static final float MAX_HDR_SCALE = 2.5f;

        private final Font font;
        private final Component title;
        private final LinearColor initialColor;
        private final LinearColor defaultColor;
        private final Consumer<LinearColor> onPreview;
        private final Consumer<LinearColor> onConfirm;
        private final Runnable onCancel;
        private final Runnable onClose;

        private float hue;
        private float sat;
        private float val;
        private float hdrScale;
        private EditBox hexBox;
        private Button resetButton;
        private Button okButton;
        private Button cancelButton;
        private int boxX, boxY, boxW, boxH;
        private int svX, svY, svSize = 100;
        private int hueX, hueY, hueW = 14, hueH = 100;
        private int hdrBarX, hdrBarY, hdrBarW, hdrBarH = 10;
        private boolean draggingSv;
        private boolean draggingHue;
        private boolean draggingHdr;
        private boolean updatingHex;

        public StyleColorPickerPopup(
                final Font font,
                final Component title,
                final LinearColor initial,
                final LinearColor defaultColor,
                final Consumer<LinearColor> onPreview,
                final Consumer<LinearColor> onConfirm,
                final Runnable onCancel,
                final Runnable onClose
        ) {
            this.font = font;
            this.title = title;
            this.initialColor = initial;
            this.defaultColor = defaultColor != null ? defaultColor : initial;
            this.onPreview = onPreview != null ? onPreview : ignored -> { };
            this.onConfirm = onConfirm;
            this.onCancel = onCancel != null ? onCancel : () -> { };
            this.onClose = onClose;
            applyLinearColorToFields(initial);
        }

        private void applyLinearColorToFields(final LinearColor color) {
            float maxC = Math.max(color.red(), Math.max(color.green(), color.blue()));
            this.hdrScale = maxC > 1.0f ? Math.clamp(maxC, 0.0f, MAX_HDR_SCALE) : 1.0f;
            int argb = StyleParameterSpec.linearToSrgbArgb(color);
            float[] hsb = Color.RGBtoHSB((argb >> 16) & 0xFF, (argb >> 8) & 0xFF, argb & 0xFF, null);
            this.hue = hsb[0];
            this.sat = hsb[1];
            this.val = hsb[2];
        }

        @Override
        public void layout(final int screenWidth, final int screenHeight) {
            boxW = Math.min(256, screenWidth - 20);
            boxH = 216;
            boxX = (screenWidth - boxW) / 2;
            boxY = (screenHeight - boxH) / 2;
            svX = boxX + 12;
            svY = boxY + 26;
            hueX = svX + svSize + 8;
            hueY = svY;

            int rightColX = hueX + hueW + 10;
            int rightColW = boxX + boxW - 12 - rightColX;
            hexBox = new EditBox(font, rightColX, svY + 34, rightColW, 20, Component.literal("HEX"));
            hexBox.setMaxLength(7);
            syncHexFromHsv();
            hexBox.setResponder(text -> {
                if (updatingHex) return;
                String clean = text.startsWith("#") ? text.substring(1) : text;
                if (clean.length() == 6) {
                    try {
                        int rgb = Integer.parseInt(clean, 16);
                        float[] hsb = Color.RGBtoHSB((rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF, null);
                        hue = hsb[0];
                        sat = hsb[1];
                        val = hsb[2];
                        fireLivePreview();
                    } catch (NumberFormatException ignored) {
                    }
                }
            });

            resetButton = Button.builder(Component.translatable("metallum.presets.action.reset_color"), ignored -> {
                applyLinearColorToFields(defaultColor);
                syncHexFromHsv();
                fireLivePreview();
            }).bounds(rightColX, svY + 60, rightColW, 20).build();
            resetButton.setTooltip(Tooltip.create(Component.translatable("metallum.presets.reset_param.tooltip")));

            hdrBarX = boxX + 12;
            hdrBarY = svY + svSize + 18;
            hdrBarW = boxW - 24;

            int btnW = (boxW - 30) / 2;
            cancelButton = Button.builder(Component.translatable("metallum.settings.cancel"), ignored -> cancelAndClose())
                    .bounds(boxX + 12, boxY + boxH - 28, btnW, 20).build();
            okButton = Button.builder(Component.translatable("gui.done"), ignored -> {
                onConfirm.accept(currentLinearColor());
                onClose.run();
            }).bounds(boxX + 18 + btnW, boxY + boxH - 28, btnW, 20).build();
        }

        private LinearColor currentLinearColor() {
            return StyleParameterSpec.srgbArgbToLinear(currentArgb(), hdrScale);
        }

        private void fireLivePreview() {
            onPreview.accept(currentLinearColor());
        }

        private void cancelAndClose() {
            onCancel.run();
            onClose.run();
        }

        private int currentArgb() {
            return 0xFF000000 | (Color.HSBtoRGB(hue, sat, val) & 0xFFFFFF);
        }

        private void syncHexFromHsv() {
            updatingHex = true;
            hexBox.setValue(String.format("#%06X", currentArgb() & 0xFFFFFF));
            updatingHex = false;
        }

        @Override
        public void render(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY, final float partialTick) {
            graphics.fill(0, 0, graphics.guiWidth(), graphics.guiHeight(), 0x88000000);
            graphics.fill(boxX, boxY, boxX + boxW, boxY + boxH, 0xF2181A20);
            graphics.outline(boxX, boxY, boxW, boxH, 0xFF686E7A);
            graphics.centeredText(font, title, boxX + boxW / 2, boxY + 9, 0xFFFFFFFF);

            // SV square (2px step grid for crisp smooth gradient)
            for (int sy = 0; sy < svSize; sy += 2) {
                float v = 1.0f - (sy + 1) / (float) svSize;
                for (int sx = 0; sx < svSize; sx += 2) {
                    float s = (sx + 1) / (float) svSize;
                    int c = 0xFF000000 | (Color.HSBtoRGB(hue, s, v) & 0xFFFFFF);
                    graphics.fill(svX + sx, svY + sy, svX + sx + 2, svY + sy + 2, c);
                }
            }
            graphics.outline(svX, svY, svSize, svSize, 0xAAFFFFFF);
            int cx = svX + Math.round(sat * (svSize - 1));
            int cy = svY + Math.round((1.0f - val) * (svSize - 1));
            graphics.outline(cx - 3, cy - 3, 6, 6, 0xFFFFFFFF);

            // Hue bar
            for (int hy = 0; hy < hueH; hy++) {
                float h = hy / (float) Math.max(1, hueH - 1);
                int c = 0xFF000000 | (Color.HSBtoRGB(h, 1.0f, 1.0f) & 0xFFFFFF);
                graphics.fill(hueX, hueY + hy, hueX + hueW, hueY + hy + 1, c);
            }
            graphics.outline(hueX, hueY, hueW, hueH, 0xAAFFFFFF);
            int markerY = hueY + Math.round(hue * (hueH - 1));
            graphics.fill(hueX - 1, markerY - 1, hueX + hueW + 1, markerY + 1, 0xFFFFFFFF);

            // Preview swatch + HEX box + Reset button
            int previewX = hueX + hueW + 10;
            int previewW = boxX + boxW - 12 - previewX;
            graphics.fill(previewX, svY, previewX + previewW, svY + 26, currentArgb());
            graphics.outline(previewX, svY, previewW, 26, 0xAAFFFFFF);
            hexBox.extractRenderState(graphics, mouseX, mouseY, partialTick);
            resetButton.extractRenderState(graphics, mouseX, mouseY, partialTick);

            // HDR brightness scale bar (0.0x .. 2.5x)
            String hdrLabel = Component.translatable("metallum.presets.color.hdr_scale",
                    String.format(java.util.Locale.ROOT, "%.2fx", hdrScale)).getString();
            graphics.text(font, hdrLabel, hdrBarX, hdrBarY - 11, 0xFFD0D5DE);
            graphics.fillGradient(hdrBarX, hdrBarY, hdrBarX + hdrBarW, hdrBarY + hdrBarH, 0xFF141820, 0xFFF5F8FF);
            graphics.outline(hdrBarX, hdrBarY, hdrBarW, hdrBarH, 0xAAFFFFFF);
            int knobX = hdrBarX + Math.round((hdrScale / MAX_HDR_SCALE) * (hdrBarW - 1));
            graphics.fill(knobX - 1, hdrBarY - 2, knobX + 2, hdrBarY + hdrBarH + 2, 0xFFFFD24A);

            cancelButton.extractRenderState(graphics, mouseX, mouseY, partialTick);
            okButton.extractRenderState(graphics, mouseX, mouseY, partialTick);
        }

        private void updateFromSv(final double mx, final double my) {
            sat = Math.clamp((float) ((mx - svX) / svSize), 0.0f, 1.0f);
            val = Math.clamp(1.0f - (float) ((my - svY) / svSize), 0.0f, 1.0f);
            syncHexFromHsv();
            fireLivePreview();
        }

        private void updateFromHue(final double my) {
            hue = Math.clamp((float) ((my - hueY) / hueH), 0.0f, 1.0f);
            syncHexFromHsv();
            fireLivePreview();
        }

        private void updateFromHdrBar(final double mx) {
            float raw = Math.clamp((float) ((mx - hdrBarX) / hdrBarW), 0.0f, 1.0f) * MAX_HDR_SCALE;
            hdrScale = Math.round(raw * 100.0f) / 100.0f;
            fireLivePreview();
        }

        @Override
        public boolean mouseClicked(final MouseButtonEvent event, final boolean isDoubleClick) {
            if (event.x() < boxX || event.x() > boxX + boxW || event.y() < boxY || event.y() > boxY + boxH) {
                cancelAndClose();
                return true;
            }
            if (event.x() >= svX && event.x() <= svX + svSize && event.y() >= svY && event.y() <= svY + svSize) {
                draggingSv = true;
                updateFromSv(event.x(), event.y());
                return true;
            }
            if (event.x() >= hueX && event.x() <= hueX + hueW && event.y() >= hueY && event.y() <= hueY + hueH) {
                draggingHue = true;
                updateFromHue(event.y());
                return true;
            }
            if (event.x() >= hdrBarX && event.x() <= hdrBarX + hdrBarW
                    && event.y() >= hdrBarY - 2 && event.y() <= hdrBarY + hdrBarH + 2) {
                draggingHdr = true;
                updateFromHdrBar(event.x());
                return true;
            }
            if (hexBox.mouseClicked(event, isDoubleClick)) {
                hexBox.setFocused(true);
                return true;
            }
            return resetButton.mouseClicked(event, isDoubleClick)
                    || okButton.mouseClicked(event, isDoubleClick)
                    || cancelButton.mouseClicked(event, isDoubleClick)
                    || true;
        }

        @Override
        public boolean mouseDragged(final MouseButtonEvent event, final double dragX, final double dragY) {
            if (draggingSv) {
                updateFromSv(event.x(), event.y());
                return true;
            }
            if (draggingHue) {
                updateFromHue(event.y());
                return true;
            }
            if (draggingHdr) {
                updateFromHdrBar(event.x());
                return true;
            }
            return false;
        }

        @Override
        public boolean mouseReleased(final MouseButtonEvent event) {
            draggingSv = false;
            draggingHue = false;
            draggingHdr = false;
            return false;
        }

        @Override public boolean mouseScrolled(final double mouseX, final double mouseY, final double scrollX, final double scrollY) { return false; }

        @Override
        public boolean keyPressed(final KeyEvent event) {
            if (event.isEscape()) {
                cancelAndClose();
                return true;
            }
            return hexBox.keyPressed(event) || true;
        }

        @Override
        public boolean charTyped(final CharacterEvent event) {
            return hexBox.charTyped(event) || true;
        }
    }
}
