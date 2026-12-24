package com.metallum.client.gui.style;

/** Preview lighting/environment condition selectable below the style preview image. */
public enum PreviewCondition {
    AS_IN_WORLD("as_in_world", "metallum.presets.condition.as_in_world"),
    DAY("day", "metallum.presets.condition.day"),
    CLEAR("clear", "metallum.presets.condition.clear"),
    SUNSET("sunset", "metallum.presets.condition.sunset"),
    NIGHT("night", "metallum.presets.condition.night"),
    RAIN("rain", "metallum.presets.condition.rain"),
    THUNDER("thunder", "metallum.presets.condition.thunder"),
    ABOVE_WATER("above_water", "metallum.presets.condition.above_water"),
    UNDERWATER("underwater", "metallum.presets.condition.underwater"),
    OVERWORLD("overworld", "metallum.presets.condition.overworld"),
    NETHER("nether", "metallum.presets.condition.nether"),
    END("end", "metallum.presets.condition.end"),
    CAVE("cave", "metallum.presets.condition.cave");

    private final String id;
    private final String translationKey;

    PreviewCondition(final String id, final String translationKey) {
        this.id = id;
        this.translationKey = translationKey;
    }

    public String id() {
        return id;
    }

    public String translationKey() {
        return translationKey;
    }
}
