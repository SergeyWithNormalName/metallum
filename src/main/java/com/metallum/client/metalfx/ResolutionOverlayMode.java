package com.metallum.client.metalfx;

/**
 * Display modes for the Metallum telemetry and diagnostic HUD overlay.
 */
public enum ResolutionOverlayMode {
    OFF("metallum.options.overlay_mode.off"),
    FPS_ONLY("metallum.options.overlay_mode.fps_only"),
    FULL("metallum.options.overlay_mode.full");

    private final String translationKey;

    ResolutionOverlayMode(final String translationKey) {
        this.translationKey = translationKey;
    }

    public String translationKey() {
        return this.translationKey;
    }

    public boolean isEnabled() {
        return this != OFF;
    }

    public boolean isFpsOnly() {
        return this == FPS_ONLY;
    }

    public boolean isFull() {
        return this == FULL;
    }
}
