package com.metallum.client.renderer.style;

import com.metallum.client.renderer.temporal.FrameState;
import com.metallum.client.renderer.temporal.TemporalResetEvents;
import java.util.Set;

/** Verifies startup, repeated apply and same-base edit semantics using actual runtime state. */
public final class StyleCustomizationRuntimeTests {
    public static void main(final String[] args) {
        TemporalResetEvents.consume();
        VisualStyleRuntime.initialize(VisualStyle.PAINTERLY);
        StyleCustomization edits = new StyleCustomization(0.4f, 0.8f, 0.45f);
        VisualStyleRuntime.initializeCustomization(edits);
        require(TemporalResetEvents.consume().isEmpty(), "Startup emitted a live-change reset");
        require(VisualStyleRuntime.activeCustomization().equals(edits), "Startup did not restore edits");
        require(!VisualStyleRuntime.setStyle(VisualStyle.PAINTERLY), "Selecting same base erased user edits");
        require(VisualStyleRuntime.activeCustomization().equals(edits), "Same base selection lost user edits");
        require(TemporalResetEvents.consume().isEmpty(), "Same base emitted reset");
        VisualStyleProfile profile = VisualStyleRuntime.activeProfile();
        for (int i = 0; i < 1000; i++) {
            require(VisualStyleRuntime.activeProfile() == profile, "Frame reads allocate a different profile");
        }
        StyleCustomization newer = new StyleCustomization(0.7f, 0.6f, 0.35f);
        require(VisualStyleRuntime.setAppearance(VisualStyle.PAINTERLY, newer), "Same-base custom edit ignored");
        require(TemporalResetEvents.consume().equals(Set.of(FrameState.HistoryResetReason.VISUAL_STYLE_CHANGE)),
                "Custom edit did not signal exactly its style discontinuity");
        require(TemporalResetEvents.consume().isEmpty(), "Custom edit reset repeated");
        require(!VisualStyleRuntime.setAppearance(VisualStyle.PAINTERLY, newer), "Identical apply changed state");
        require(TemporalResetEvents.consume().isEmpty(), "Identical apply reset history");
        require(VisualStyleRuntime.setStyle(VisualStyle.TWILIGHT), "New base did not apply");
        require(VisualStyleRuntime.activeCustomization().equals(StyleCustomization.defaults(VisualStyle.TWILIGHT)),
                "New base inherited another base's custom edits");
        require(TemporalResetEvents.consume().equals(Set.of(FrameState.HistoryResetReason.VISUAL_STYLE_CHANGE)),
                "New base did not reset history");
        VisualStyleRuntime.resetForTests();
        TemporalResetEvents.consume();
        System.out.println("Style customization runtime tests passed: startup, same-base edits, immutable reads, no-op and one-shot resets");
    }
    private static void require(final boolean condition, final String message) {
        if (!condition) { throw new AssertionError(message); }
    }
}
