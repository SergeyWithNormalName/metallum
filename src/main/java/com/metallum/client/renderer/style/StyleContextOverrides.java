package com.metallum.client.renderer.style;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable collection of contextual environment overrides mapped by {@link StyleContext}.
 */
public final class StyleContextOverrides {
    public static final StyleContextOverrides EMPTY = new StyleContextOverrides(Map.of());

    private final Map<StyleContext, ContextOverrideProfile> byContext;

    private StyleContextOverrides(final Map<StyleContext, ContextOverrideProfile> source) {
        EnumMap<StyleContext, ContextOverrideProfile> copy = new EnumMap<>(StyleContext.class);
        if (source != null) {
            source.forEach((ctx, profile) -> {
                if (ctx != null && profile != null && !profile.isEmpty()) {
                    copy.put(ctx, profile);
                }
            });
        }
        this.byContext = copy.isEmpty() ? Map.of() : Collections.unmodifiableMap(copy);
    }

    public static StyleContextOverrides of(final Map<StyleContext, ContextOverrideProfile> map) {
        if (map == null || map.isEmpty()) {
            return EMPTY;
        }
        return new StyleContextOverrides(map);
    }

    public boolean isEmpty() {
        return byContext.isEmpty();
    }

    public ContextOverrideProfile get(final StyleContext context) {
        if (context == null) {
            return ContextOverrideProfile.EMPTY;
        }
        return byContext.getOrDefault(context, ContextOverrideProfile.EMPTY);
    }

    public Map<StyleContext, ContextOverrideProfile> asMap() {
        return byContext;
    }

    public StyleContextOverrides with(final StyleContext context, final ContextOverrideProfile profile) {
        Objects.requireNonNull(context, "context");
        EnumMap<StyleContext, ContextOverrideProfile> next = new EnumMap<>(StyleContext.class);
        next.putAll(byContext);
        if (profile == null || profile.isEmpty()) {
            next.remove(context);
        } else {
            next.put(context, profile);
        }
        return next.isEmpty() ? EMPTY : new StyleContextOverrides(next);
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) return true;
        if (!(o instanceof StyleContextOverrides other)) return false;
        return Objects.equals(byContext, other.byContext);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(byContext);
    }
}
