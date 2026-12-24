package com.metallum.client.renderer.terrain;

/** Render-thread evidence that can narrow the possible reflection receiver flags. */
public interface WaterVisibilityProof {
    int WATER = 1;
    int OPAQUE = 2;
    int WETTABLE = 4;
    int GLASS = 8;
    int TRANSLUCENT_ICE = 16;

    void beginFrame();
    /** Drop world data without starting a new visibility walk. The backend stays installed. */
    void onLevelClosed();
    int receivers(int possible);
}
