package com.metallum.client.compat.sodium.settings;

import com.metallum.client.renderer.GraphicsPreset;

/** Short UI names for the shared graphics presets. */
public enum QuickGraphicsPreset {
    LOW(GraphicsPreset.LOW), MEDIUM(GraphicsPreset.MEDIUM), HIGH(GraphicsPreset.HIGH),
    ULTRA(GraphicsPreset.ULTRA), CUSTOM(GraphicsPreset.CUSTOM),
    /** Old Sodium enum ID retained for persisted quick-option compatibility. */
    @Deprecated STANDART(GraphicsPreset.MEDIUM);

    private final GraphicsPreset legacy;
    QuickGraphicsPreset(final GraphicsPreset legacy) { this.legacy = legacy; }
    public String translationKey() {
        return this == STANDART ? MEDIUM.translationKey()
                : "metallum.quick.graphics." + name().toLowerCase(java.util.Locale.ROOT);
    }
    public GraphicsPreset legacy() { return legacy; }
    public static QuickGraphicsPreset detect() {
        return fromGraphicsPreset(GraphicsPreset.detect());
    }
    static QuickGraphicsPreset fromGraphicsPreset(final GraphicsPreset preset) {
        return switch (preset) {
            case LOW -> LOW;
            case MEDIUM -> MEDIUM;
            case HIGH -> HIGH;
            case ULTRA -> ULTRA;
            case CUSTOM -> CUSTOM;
            case PERFORMANCE -> LOW;
            case BALANCED -> MEDIUM;
        };
    }
    /** CUSTOM is current-state display only; active presets cannot cycle into it. */
    public static java.util.Set<QuickGraphicsPreset> allowedValues() {
        var values = java.util.EnumSet.noneOf(QuickGraphicsPreset.class);
        for (var preset : GraphicsPreset.selectableValues()) values.add(fromGraphicsPreset(preset));
        return values;
    }
    public static void apply(final QuickGraphicsPreset value) {
        if (value == CUSTOM) {
            return;
        }
        GraphicsPreset.apply(value.legacy);
    }
}
