package com.metallum.client.renderer.style;

import com.metallum.client.renderer.temporal.FrameState;
import com.metallum.client.renderer.temporal.TemporalResetEvents;
import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;

import java.util.Objects;

/**
 * Immutable applied style state; frame reads allocate nothing and never access storage.
 * Supports arbitrary data-driven style IDs, full {@link VisualStyleProfile}, and contextual overrides.
 */
public final class VisualStyleRuntime {
    private record State(
            String styleId,
            VisualStyle baseStyle,
            StyleCustomization customization,
            VisualStyleProfile profile,
            ColorGradingProfile colorGrading,
            StyleContextOverrides overrides
    ) { }

    private static volatile State active = state(
            VisualStyle.DEFAULT.styleId(),
            VisualStyle.DEFAULT,
            StyleCustomization.defaults(VisualStyle.DEFAULT),
            VisualStyleProfiles.profile(VisualStyle.DEFAULT),
            ColorGradingProfile.DEFAULTS,
            StyleContextOverrides.EMPTY
    );
    private static volatile ResolvedStyleFrame resolvedFrame = ResolvedStyleFrame.identity(
            active.profile(),
            active.colorGrading()
    );
    private static volatile StyleContext previewForcedContext;

    private VisualStyleRuntime() { }

    private static State state(
            final String styleId,
            final VisualStyle baseStyle,
            final StyleCustomization customization,
            final VisualStyleProfile profile,
            final ColorGradingProfile colorGrading,
            final StyleContextOverrides overrides
    ) {
        String safeId = (styleId == null || styleId.isBlank()) ? baseStyle.styleId() : styleId;
        ColorGradingProfile safeGrading = colorGrading != null ? colorGrading : ColorGradingProfile.DEFAULTS;
        StyleContextOverrides safeOverrides = overrides != null ? overrides : StyleContextOverrides.EMPTY;
        return new State(safeId, baseStyle, customization, Objects.requireNonNull(profile, "profile"), safeGrading, safeOverrides);
    }

    private static void recomputeResolvedFrame() {
        State current = active;
        StyleContext forced = previewForcedContext;
        if (forced != null) {
            resolvedFrame = StyleContextBlender.resolveWithWeights(
                    current.profile(),
                    current.colorGrading(),
                    current.overrides(),
                    forced == StyleContext.NETHER ? 1.0f : 0.0f,
                    forced == StyleContext.THE_END ? 1.0f : 0.0f,
                    forced == StyleContext.CAVE ? 1.0f : 0.0f,
                    forced == StyleContext.UNDERWATER ? 1.0f : 0.0f
            );
        } else {
            resolvedFrame = StyleContextBlender.global().resolve(
                    current.profile(),
                    current.colorGrading(),
                    current.overrides()
            );
        }
    }

    /** Startup initialization never invalidates temporal history. */
    public static synchronized void initialize(final VisualStyle initialStyle) {
        VisualStyle safe = initialStyle != null ? initialStyle : VisualStyle.DEFAULT;
        VisualStyleDefinition def = VisualStyleRegistry.global().resolveOrDefault(safe.styleId());
        previewForcedContext = null;
        StyleContextBlender.global().reset();
        active = state(safe.styleId(), safe, StyleCustomization.defaults(safe),
                def.effectiveProfile(), def.postProcess().colorGrading(), def.overrides());
        recomputeResolvedFrame();
    }

    public static synchronized void initializeFull(
            final String styleId,
            final VisualStyle baseStyle,
            final StyleCustomization customization,
            final VisualStyleProfile profile
    ) {
        initializeFull(styleId, baseStyle, customization, profile, ColorGradingProfile.DEFAULTS, StyleContextOverrides.EMPTY);
    }

    public static synchronized void initializeFull(
            final String styleId,
            final VisualStyle baseStyle,
            final StyleCustomization customization,
            final VisualStyleProfile profile,
            final ColorGradingProfile colorGrading
    ) {
        initializeFull(styleId, baseStyle, customization, profile, colorGrading, StyleContextOverrides.EMPTY);
    }

    public static synchronized void initializeFull(
            final String styleId,
            final VisualStyle baseStyle,
            final StyleCustomization customization,
            final VisualStyleProfile profile,
            final ColorGradingProfile colorGrading,
            final StyleContextOverrides overrides
    ) {
        VisualStyle safeBase = baseStyle != null ? baseStyle : VisualStyle.DEFAULT;
        StyleCustomization safeCustom = customization != null ? customization : StyleCustomization.defaults(safeBase);
        previewForcedContext = null;
        StyleContextBlender.global().reset();
        active = state(styleId, safeBase, safeCustom, profile, colorGrading, overrides);
        recomputeResolvedFrame();
    }

    public static synchronized void initializeCustomization(final StyleCustomization customization) {
        VisualStyle base = active.baseStyle();
        active = state(active.styleId(), base, customization, customization.apply(base),
                active.colorGrading(), active.overrides());
        recomputeResolvedFrame();
    }

    /** Selecting the active base preserves its custom edits; selecting another resets to its defaults. */
    public static synchronized boolean setStyle(final VisualStyle newStyle) {
        VisualStyle target = newStyle != null ? newStyle : VisualStyle.DEFAULT;
        if (active.baseStyle() == target && active.styleId().equals(target.styleId())) {
            return false;
        }
        return setAppearance(target, StyleCustomization.defaults(target));
    }

    /** One discontinuity for a base/profile change, including edits within the same base style. */
    public static synchronized boolean setAppearance(final VisualStyle style, final StyleCustomization customization) {
        VisualStyle safe = style != null ? style : VisualStyle.DEFAULT;
        VisualStyleDefinition def = VisualStyleRegistry.global().resolveOrDefault(safe.styleId());
        return setFullAppearance(safe.styleId(), safe, customization, customization.apply(safe),
                def.postProcess().colorGrading(), def.overrides());
    }

    public static synchronized boolean setFullAppearance(
            final String styleId,
            final VisualStyle baseStyle,
            final StyleCustomization customization,
            final VisualStyleProfile profile
    ) {
        return setFullAppearance(styleId, baseStyle, customization, profile, active.colorGrading(), active.overrides());
    }

    public static synchronized boolean setFullAppearance(
            final String styleId,
            final VisualStyle baseStyle,
            final StyleCustomization customization,
            final VisualStyleProfile profile,
            final ColorGradingProfile colorGrading
    ) {
        return setFullAppearance(styleId, baseStyle, customization, profile, colorGrading, active.overrides());
    }

    /** Applies an arbitrary data-driven style ID, full {@link VisualStyleProfile}, {@link ColorGradingProfile}, and {@link StyleContextOverrides} live without pipeline rebuilds. */
    public static synchronized boolean setFullAppearance(
            final String styleId,
            final VisualStyle baseStyle,
            final StyleCustomization customization,
            final VisualStyleProfile profile,
            final ColorGradingProfile colorGrading,
            final StyleContextOverrides overrides
    ) {
        VisualStyle safeBase = baseStyle != null ? baseStyle : VisualStyle.DEFAULT;
        StyleCustomization safeCustom = customization != null ? customization : StyleCustomization.defaults(safeBase);
        State target = state(styleId, safeBase, safeCustom, profile, colorGrading, overrides);
        boolean styleChanged = !active.styleId().equals(target.styleId())
                || active.baseStyle() != target.baseStyle()
                || !active.customization().equals(target.customization())
                || !active.profile().equals(target.profile())
                || !active.overrides().equals(target.overrides());
        boolean gradingChanged = !active.colorGrading().equals(target.colorGrading());
        if (!styleChanged && !gradingChanged) {
            return false;
        }
        active = target;
        recomputeResolvedFrame();
        if (styleChanged) {
            TemporalResetEvents.signal(FrameState.HistoryResetReason.VISUAL_STYLE_CHANGE);
        }
        return true;
    }

    public static void updateFrameContext(final ClientLevel level, final Camera camera, final float deltaSeconds) {
        StyleContextBlender.global().updateFromClient(level, camera, deltaSeconds);
        recomputeResolvedFrame();
    }

    public static synchronized void setPreviewForcedContext(final StyleContext context) {
        previewForcedContext = context;
        recomputeResolvedFrame();
    }

    public static synchronized void resetContextBlender() {
        previewForcedContext = null;
        StyleContextBlender.global().reset();
        recomputeResolvedFrame();
    }

    public static String activeStyleId() { return active.styleId(); }
    public static VisualStyle activeStyle() { return active.baseStyle(); }
    public static StyleCustomization activeCustomization() { return active.customization(); }
    public static VisualStyleProfile activeProfile() { return active.profile(); }
    public static ColorGradingProfile activeColorGrading() { return active.colorGrading(); }
    public static StyleContextOverrides activeOverrides() { return active.overrides(); }
    public static ResolvedStyleFrame activeResolvedFrame() { return resolvedFrame; }
    public static VisualStyleProfile activeResolvedProfile() { return resolvedFrame.profile(); }
    public static ColorGradingProfile activeResolvedColorGrading() { return resolvedFrame.colorGrading(); }
    public static CelestialLightingProfile activeCelestialLighting() { return resolvedFrame.profile().celestialLighting(); }
    public static WaterStyleProfile activeWater() { return resolvedFrame.profile().water(); }
    public static CloudStyleProfile activeClouds() { return resolvedFrame.profile().clouds(); }
    public static void resetForTests() { initialize(VisualStyle.DEFAULT); }
}
