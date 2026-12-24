package com.metallum.client.renderer.style;

/**
 * Resolved style parameters for the current frame after smooth contextual lerp blending.
 * Drives GPU uniforms, sun shadows, CPU fog overrides, and color grading without altering stored style definitions.
 */
public record ResolvedStyleFrame(
        VisualStyleProfile profile,
        ColorGradingProfile colorGrading,
        LinearColor fogColorOverride,
        float fogColorWeight,
        float fogStartRatioOverride,
        float fogStartRatioWeight,
        float fogDensityScale,
        LinearColor underwaterTintOverride,
        float underwaterTintWeight,
        LinearColor ambientColorOverride,
        float ambientColorWeight,
        float ambientIntensityOverride,
        float ambientIntensityWeight,
        float netherWeight,
        float endWeight,
        float caveWeight,
        float underwaterWeight
) {
    public static ResolvedStyleFrame identity(final VisualStyleProfile profile, final ColorGradingProfile grading) {
        return new ResolvedStyleFrame(
                profile,
                grading == null ? ColorGradingProfile.DEFAULTS : grading,
                null, 0.0f,
                profile.atmosphere().fogDistanceStartRatio(), 0.0f,
                1.0f,
                null, 0.0f,
                null, 0.0f,
                profile.celestialLighting().ambientIntensityScale(), 0.0f,
                0.0f, 0.0f, 0.0f, 0.0f
        );
    }

    public boolean hasAnyContextFogOverride() {
        return fogColorWeight > 1.0e-4f
                || fogStartRatioWeight > 1.0e-4f
                || Math.abs(fogDensityScale - 1.0f) > 1.0e-4f
                || underwaterTintWeight > 1.0e-4f;
    }
}
