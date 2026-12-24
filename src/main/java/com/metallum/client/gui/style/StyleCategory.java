package com.metallum.client.gui.style;

import java.util.List;

/**
 * Top-level categories for the Style Editor sidebar.
 * Empty categories (with zero registered parameters) are automatically hidden in the UI.
 */
public enum StyleCategory {
    BASIC("basic", "metallum.presets.category.basic", "meadow",
            List.of(PreviewCondition.DAY, PreviewCondition.SUNSET, PreviewCondition.NIGHT)),
    CELESTIAL("celestial", "metallum.presets.category.celestial", "sky",
            List.of(PreviewCondition.DAY, PreviewCondition.SUNSET, PreviewCondition.NIGHT)),
    ATMOSPHERE("atmosphere", "metallum.presets.category.atmosphere", "horizon",
            List.of(PreviewCondition.DAY, PreviewCondition.SUNSET, PreviewCondition.NIGHT,
                    PreviewCondition.RAIN, PreviewCondition.THUNDER)),
    WATER("water", "metallum.presets.category.water", "shore",
            List.of(PreviewCondition.ABOVE_WATER, PreviewCondition.UNDERWATER)),
    LIGHTING_MATERIALS("lighting_materials", "metallum.presets.category.lighting_materials", "materials",
            List.of(PreviewCondition.DAY, PreviewCondition.RAIN, PreviewCondition.NIGHT)),
    COLOR_POST("color_post", "metallum.presets.category.color_post", "post",
            List.of(PreviewCondition.DAY, PreviewCondition.SUNSET, PreviewCondition.NIGHT)),
    DIMENSIONS("dimensions", "metallum.presets.category.dimensions", "dimensions",
            List.of(PreviewCondition.NETHER, PreviewCondition.END, PreviewCondition.CAVE, PreviewCondition.UNDERWATER));

    private final String id;
    private final String translationKey;
    private final String previewSceneId;
    private final List<PreviewCondition> conditions;

    StyleCategory(
            final String id,
            final String translationKey,
            final String previewSceneId,
            final List<PreviewCondition> conditions
    ) {
        this.id = id;
        this.translationKey = translationKey;
        this.previewSceneId = previewSceneId;
        this.conditions = List.copyOf(conditions);
    }

    public String id() {
        return id;
    }

    public String translationKey() {
        return translationKey;
    }

    public String previewSceneId() {
        return previewSceneId;
    }

    public List<PreviewCondition> conditions() {
        return conditions;
    }

    public List<PreviewCondition> conditionsFor(final boolean worldMode) {
        if (!worldMode || !supportsWorldConditionOverride()) {
            return conditions;
        }
        java.util.ArrayList<PreviewCondition> withWorld = new java.util.ArrayList<>(conditions.size() + 1);
        withWorld.add(PreviewCondition.AS_IN_WORLD);
        withWorld.addAll(conditions);
        return java.util.Collections.unmodifiableList(withWorld);
    }

    public boolean supportsWorldConditionOverride() {
        return this == BASIC
                || this == CELESTIAL
                || this == ATMOSPHERE
                || this == LIGHTING_MATERIALS
                || this == COLOR_POST;
    }

    public PreviewCondition defaultCondition() {
        return conditions.getFirst();
    }

    public PreviewCondition defaultCondition(final boolean worldMode) {
        return (worldMode && supportsWorldConditionOverride())
                ? PreviewCondition.AS_IN_WORLD
                : defaultCondition();
    }
}
