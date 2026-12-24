package com.metallum.client.renderer.style;

import java.util.Locale;
import java.util.Optional;

/**
 * Environmental contexts eligible for smooth interpolated style overrides.
 */
public enum StyleContext {
    NETHER("nether", "metallum.presets.context.nether", false),
    THE_END("the_end", "metallum.presets.context.the_end", false),
    CAVE("cave", "metallum.presets.context.cave", false),
    UNDERWATER("underwater", "metallum.presets.context.underwater", true);

    private final String serializedName;
    private final String translationKey;
    private final boolean underwaterCapable;

    StyleContext(final String serializedName, final String translationKey, final boolean underwaterCapable) {
        this.serializedName = serializedName;
        this.translationKey = translationKey;
        this.underwaterCapable = underwaterCapable;
    }

    public String serializedName() {
        return serializedName;
    }

    public String translationKey() {
        return translationKey;
    }

    public boolean supportsUnderwaterFields() {
        return underwaterCapable;
    }

    public static Optional<StyleContext> tryParse(final String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String normalized = raw.strip().toLowerCase(Locale.ROOT);
        for (StyleContext ctx : values()) {
            if (ctx.serializedName.equals(normalized) || ctx.name().toLowerCase(Locale.ROOT).equals(normalized)) {
                return Optional.of(ctx);
            }
        }
        return Optional.empty();
    }
}
