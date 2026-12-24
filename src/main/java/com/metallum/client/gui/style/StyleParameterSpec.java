package com.metallum.client.gui.style;

import com.metallum.client.renderer.style.LinearColor;
import com.metallum.client.renderer.style.VisualStyle;
import com.metallum.client.renderer.style.VisualStyleProfile;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * Declarative specification for a single parameter row in the Style Editor.
 * Compares against the draft's own parent baseline for modified markers and per-parameter reset.
 */
public final class StyleParameterSpec<T> {
    public record Availability(boolean available, Component disabledReason) {
        public static final Availability AVAILABLE = new Availability(true, Component.empty());

        public static Availability disabled(final Component reason) {
            return new Availability(false, Objects.requireNonNull(reason, "reason"));
        }
    }

    private final String id;
    private final StyleCategory category;
    private final String sectionKey;
    private final String nameKey;
    private final String tooltipKey;
    private final StyleControlType controlType;
    private final Function<StyleDraft, T> getter;
    private final BiFunction<StyleDraft, T, StyleDraft> setter;
    private final Function<StyleDraft, T> defaultValueFromDraft;
    private final Function<StyleDraft, Availability> availabilityCheck;
    private final Function<StyleDraft, Boolean> visibilityCheck;
    private final boolean requiresRestart;
    private final float min;
    private final float max;
    private final float step;
    private final Function<T, Component> valueFormatter;
    private final List<T> cycleChoices;

    private StyleParameterSpec(final Builder<T> builder) {
        this.id = Objects.requireNonNull(builder.id, "id");
        this.category = Objects.requireNonNull(builder.category, "category");
        this.sectionKey = Objects.requireNonNull(builder.sectionKey, "sectionKey");
        this.nameKey = Objects.requireNonNull(builder.nameKey, "nameKey");
        this.tooltipKey = builder.tooltipKey;
        this.controlType = Objects.requireNonNull(builder.controlType, "controlType");
        this.getter = Objects.requireNonNull(builder.getter, "getter");
        this.setter = Objects.requireNonNull(builder.setter, "setter");
        this.defaultValueFromDraft = Objects.requireNonNull(builder.defaultValueFromDraft, "defaultValue");
        this.availabilityCheck = builder.availabilityCheck != null
                ? builder.availabilityCheck
                : ignored -> Availability.AVAILABLE;
        this.visibilityCheck = builder.visibilityCheck;
        this.requiresRestart = builder.requiresRestart;
        this.min = builder.min;
        this.max = builder.max;
        this.step = builder.step;
        this.valueFormatter = builder.valueFormatter != null
                ? builder.valueFormatter
                : value -> Component.literal(String.valueOf(value));
        this.cycleChoices = builder.cycleChoices == null ? List.of() : List.copyOf(builder.cycleChoices);
    }

    public static Builder<Float> slider(final String id) {
        return new Builder<>(id, StyleControlType.SLIDER);
    }

    public static Builder<Boolean> toggle(final String id) {
        return new Builder<>(id, StyleControlType.TOGGLE);
    }

    public static <T> Builder<T> cycle(final String id) {
        return new Builder<>(id, StyleControlType.CYCLE);
    }

    public static Builder<LinearColor> color(final String id) {
        return new Builder<>(id, StyleControlType.COLOR);
    }

    public static Builder<String> resourcePicker(final String id) {
        return new Builder<>(id, StyleControlType.RESOURCE_PICKER);
    }

    public String id() { return id; }
    public StyleCategory category() { return category; }
    public String sectionKey() { return sectionKey; }
    public String nameKey() { return nameKey; }
    public String tooltipKey() { return tooltipKey; }
    public StyleControlType controlType() { return controlType; }

    public T get(final StyleDraft draft) {
        return getter.apply(draft);
    }

    public StyleDraft set(final StyleDraft draft, final T value) {
        return setter.apply(draft, value);
    }

    public T defaultValue(final StyleDraft draft) {
        return defaultValueFromDraft.apply(draft);
    }

    public T defaultValue(final VisualStyle baseStyle) {
        return defaultValueFromDraft.apply(StyleDraft.defaultsFor(baseStyle, baseStyle.name()));
    }

    public StyleDraft resetToDefault(final StyleDraft draft) {
        return setter.apply(draft, defaultValue(draft));
    }

    public boolean isModified(final StyleDraft draft) {
        T current = get(draft);
        T baseline = defaultValue(draft);
        if (current instanceof Float a && baseline instanceof Float b) {
            return Math.abs(a - b) > 1.0e-4f;
        }
        if (current instanceof LinearColor a && baseline instanceof LinearColor b) {
            return Math.abs(a.red() - b.red()) > 1.0e-4f
                    || Math.abs(a.green() - b.green()) > 1.0e-4f
                    || Math.abs(a.blue() - b.blue()) > 1.0e-4f;
        }
        return !Objects.equals(current, baseline);
    }

    public Availability availability(final StyleDraft draft) {
        return availabilityCheck.apply(draft);
    }

    public boolean isVisible(final StyleDraft draft) {
        return visibilityCheck == null || Boolean.TRUE.equals(visibilityCheck.apply(draft));
    }

    public boolean requiresRestart() { return requiresRestart; }
    public float min() { return min; }
    public float max() { return max; }
    public float step() { return step; }
    public Component formatValue(final T value) { return valueFormatter.apply(value); }
    public List<T> cycleChoices() { return cycleChoices; }

    public Component displayName() {
        return Component.translatable(nameKey);
    }

    public Component buildTooltip(final StyleDraft draft) {
        Availability availability = availability(draft);
        Component base = tooltipKey != null && !tooltipKey.isBlank()
                ? Component.translatable(tooltipKey)
                : Component.empty();
        if (!availability.available()) {
            if (base.getString().isEmpty()) {
                return availability.disabledReason();
            }
            return Component.empty()
                    .append(availability.disabledReason())
                    .append(Component.literal("\n\n"))
                    .append(base);
        }
        if (requiresRestart) {
            Component restartNote = Component.translatable("metallum.presets.requires_restart");
            return base.getString().isEmpty()
                    ? restartNote
                    : Component.empty().append(base).append(Component.literal("\n\n")).append(restartNote);
        }
        return base;
    }

    /** Converts a LinearColor to packed sRGB 0xAARRGGBB for color swatches and pickers. */
    public static int linearToSrgbArgb(final LinearColor color) {
        float maxChannel = Math.max(color.red(), Math.max(color.green(), color.blue()));
        LinearColor normalized = maxChannel > 1.0f ? color.scale(1.0f / maxChannel) : color;
        int r = Math.clamp(Math.round(normalized.toSrgbRed() * 255.0f), 0, 255);
        int g = Math.clamp(Math.round(normalized.toSrgbGreen() * 255.0f), 0, 255);
        int b = Math.clamp(Math.round(normalized.toSrgbBlue() * 255.0f), 0, 255);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    /** Converts packed sRGB 0xAARRGGBB back to LinearColor, preserving any HDR scale factor. */
    public static LinearColor srgbArgbToLinear(final int argb, final float hdrScale) {
        float r = ((argb >> 16) & 0xFF) / 255.0f;
        float g = ((argb >> 8) & 0xFF) / 255.0f;
        float b = (argb & 0xFF) / 255.0f;
        LinearColor srgb = LinearColor.fromSrgb(r, g, b);
        return hdrScale != 1.0f ? srgb.scale(Math.max(0.0f, hdrScale)) : srgb;
    }

    public static final class Builder<T> {
        private final String id;
        private final StyleControlType controlType;
        private StyleCategory category;
        private String sectionKey;
        private String nameKey;
        private String tooltipKey;
        private Function<StyleDraft, T> getter;
        private BiFunction<StyleDraft, T, StyleDraft> setter;
        private Function<StyleDraft, T> defaultValueFromDraft;
        private Function<StyleDraft, Availability> availabilityCheck;
        private Function<StyleDraft, Boolean> visibilityCheck;
        private boolean requiresRestart;
        private float min = 0.0f;
        private float max = 1.0f;
        private float step = 0.01f;
        private Function<T, Component> valueFormatter;
        private List<T> cycleChoices;

        private Builder(final String id, final StyleControlType controlType) {
            this.id = id;
            this.controlType = controlType;
        }

        public Builder<T> category(final StyleCategory category) { this.category = category; return this; }
        public Builder<T> section(final String sectionKey) { this.sectionKey = sectionKey; return this; }
        public Builder<T> nameKey(final String nameKey) { this.nameKey = nameKey; return this; }
        public Builder<T> tooltipKey(final String tooltipKey) { this.tooltipKey = tooltipKey; return this; }
        public Builder<T> getter(final Function<StyleDraft, T> getter) { this.getter = getter; return this; }
        public Builder<T> setter(final BiFunction<StyleDraft, T, StyleDraft> setter) { this.setter = setter; return this; }
        public Builder<T> defaultValue(final Function<StyleDraft, T> defaultValue) { this.defaultValueFromDraft = defaultValue; return this; }
        public Builder<T> availability(final Function<StyleDraft, Availability> availabilityCheck) { this.availabilityCheck = availabilityCheck; return this; }
        public Builder<T> visibleWhen(final Function<StyleDraft, Boolean> visibilityCheck) { this.visibilityCheck = visibilityCheck; return this; }
        public Builder<T> requiresRestart(final boolean requiresRestart) { this.requiresRestart = requiresRestart; return this; }
        public Builder<T> range(final float min, final float max, final float step) { this.min = min; this.max = max; this.step = step; return this; }
        public Builder<T> formatter(final Function<T, Component> valueFormatter) { this.valueFormatter = valueFormatter; return this; }
        public Builder<T> choices(final List<T> cycleChoices) { this.cycleChoices = cycleChoices; return this; }

        public StyleParameterSpec<T> build() {
            return new StyleParameterSpec<>(this);
        }
    }
}
