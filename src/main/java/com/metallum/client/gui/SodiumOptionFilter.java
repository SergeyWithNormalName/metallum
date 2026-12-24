package com.metallum.client.gui;

import net.minecraft.resources.Identifier;
import java.util.Set;

public final class SodiumOptionFilter {
    private static final Set<Identifier> BLOCKED_METAL_OPTIONS = Set.of(
            Identifier.fromNamespaceAndPath("sodium", "performance.use_no_error_context"), // OpenGL only
            Identifier.fromNamespaceAndPath("sodium", "quality.graphics"), // Improved Transparency
            Identifier.fromNamespaceAndPath("sodium", "quality.entity_shadows")
    );

    private SodiumOptionFilter() {
    }

    public static boolean isHiddenOnMetal(final Identifier id) {
        return id != null && BLOCKED_METAL_OPTIONS.contains(id);
    }
}
