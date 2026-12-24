package com.metallum.client.renderer.style;

import java.util.EnumSet;
import java.util.Locale;
import java.util.Optional;

/**
 * Four selectable styles plus the frozen Natural parent for old edits and packs.
 * Arbitrary custom styles and resource-pack styles are loaded by string ID via {@link VisualStyleRegistry}.
 */
public enum VisualStyle {
    VANILLA,
    NATURAL, // legacy only
    REALISM,
    PAINTERLY,
    TWILIGHT;

    public static final VisualStyle DEFAULT = VANILLA;

    public static EnumSet<VisualStyle> selectableValues() {
        return EnumSet.of(VANILLA, REALISM, PAINTERLY, TWILIGHT);
    }

    public VisualStyle selection() {
        return this == NATURAL ? REALISM : this;
    }

    /**
     * Safely parses a visual style from its persistent name, enum name, or {@code metallum:<name>} ID.
     * Returns {@link #DEFAULT} for null, blank, or unrecognized values.
     */
    public static VisualStyle parse(final String value) {
        return tryParse(value).orElse(DEFAULT);
    }

    public static Optional<VisualStyle> tryParse(final String value) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        String normalized = value.strip().toLowerCase(Locale.ROOT);
        if (normalized.startsWith("metallum:")) {
            normalized = normalized.substring("metallum:".length());
        }
        try {
            return Optional.of(valueOf(normalized.toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException ignored) {
            return Optional.empty();
        }
    }

    /** Returns the stable lowercase configuration name (e.g. "vanilla", "natural", "realism"). */
    public String persistentName() {
        return this.name().toLowerCase(Locale.ROOT);
    }

    /** Returns the canonical namespaced registry ID (e.g. "metallum:realism"). */
    public String styleId() {
        return "metallum:" + persistentName();
    }
}
