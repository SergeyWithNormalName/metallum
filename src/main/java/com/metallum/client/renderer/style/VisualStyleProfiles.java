package com.metallum.client.renderer.style;

/**
 * Authoritative registry bridge for visual style profiles.
 *
 * <p>Resolves profiles from {@link VisualStyleRegistry} (built-in JSONs, resource packs, and
 * user styles) without runtime allocations or disk I/O on render hot paths.</p>
 */
public final class VisualStyleProfiles {
    private VisualStyleProfiles() {
    }

    /** Resolves the immutable profile for a built-in {@link VisualStyle} without runtime allocations. */
    public static VisualStyleProfile profile(final VisualStyle style) {
        if (style == null) {
            return VisualStyleRegistry.global().resolveOrDefault(VisualStyle.DEFAULT.styleId()).profile();
        }
        return VisualStyleRegistry.global().resolveOrDefault(style.styleId()).profile();
    }

    /** Resolves any style profile by string ID (built-in, resource-pack, or user custom). */
    public static VisualStyleProfile profile(final String styleId) {
        return VisualStyleRegistry.global().resolveOrDefault(styleId).profile();
    }
}
