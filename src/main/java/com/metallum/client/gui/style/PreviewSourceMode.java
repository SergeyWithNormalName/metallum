package com.metallum.client.gui.style;

/**
 * Preview source mode for {@link StylePreviewWidget}.
 * When a world is loaded, defaults to {@link #WORLD}; otherwise always {@link #SCENE}.
 */
public enum PreviewSourceMode {
    WORLD("metallum.presets.source.world"),
    SCENE("metallum.presets.source.scene");

    private final String translationKey;

    PreviewSourceMode(final String translationKey) {
        this.translationKey = translationKey;
    }

    public String translationKey() {
        return translationKey;
    }

    public PreviewSourceMode toggled() {
        return this == WORLD ? SCENE : WORLD;
    }

    public static PreviewSourceMode resolveEffective(final boolean worldLoaded, final PreviewSourceMode preferred) {
        if (!worldLoaded) {
            return SCENE;
        }
        return preferred != null ? preferred : WORLD;
    }
}
