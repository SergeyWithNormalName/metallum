package com.metallum.client.gui.style;

import com.metallum.client.renderer.style.AtmosphereProfile;
import com.metallum.client.renderer.style.CelestialLightingProfile;
import com.metallum.client.renderer.style.ColorGradingProfile;
import com.metallum.client.renderer.style.ContextOverrideProfile;
import com.metallum.client.renderer.style.LinearColor;
import com.metallum.client.renderer.style.ResolvedStyleFrame;
import com.metallum.client.renderer.style.StyleContext;
import com.metallum.client.renderer.style.StyleContextBlender;
import com.metallum.client.renderer.style.StyleContextOverrides;
import com.metallum.client.renderer.style.VisualStyleDefinition;
import com.metallum.client.renderer.style.VisualStyleProfile;
import com.metallum.client.renderer.style.WaterStyleProfile;

import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Objects;

/**
 * Exact 864-byte uniform ABI packer matching {@code StylePreviewUniforms} in
 * {@code MetallumStylePreview.metal}, plus deterministic dirty/30-FPS scheduling.
 */
public final class StylePreviewUniformsAbi {
    public static final int PREVIEW_WIDTH = 480;
    public static final int PREVIEW_HEIGHT = 270;
    public static final int HEADER_BYTES = 32;
    public static final int PARAM_SET_BYTES = 416;
    public static final int BASE_OFFSET = 32;
    public static final int DRAFT_OFFSET = BASE_OFFSET + PARAM_SET_BYTES;
    public static final int TOTAL_BYTES = DRAFT_OFFSET + PARAM_SET_BYTES;

    public static final int SCENE_VALLEY = 0;
    public static final int SCENE_MOUNTAINS = 1;
    public static final int SCENE_WATER_SURFACE = 2;
    public static final int SCENE_WATER_UNDER = 3;
    public static final int SCENE_COURTYARD = 4;
    public static final int SCENE_COLOR_CONTRAST = 5;
    public static final int SCENE_NETHER = 6;
    public static final int SCENE_END = 7;
    public static final int SCENE_CAVE = 8;
    public static final int SCENE_DIM_UNDERWATER = 9;

    public static final int COND_DAY = 0;
    public static final int COND_SUNSET = 1;
    public static final int COND_NIGHT = 2;
    public static final int COND_RAIN = 3;
    public static final int COND_THUNDER = 4;
    public static final int COND_UNDERWATER = 5;

    /** ~33.3 ms minimum interval (~30 FPS) for scenes showing animated water ripples/caustics. */
    public static final long WATER_ANIMATION_INTERVAL_NANOS = 33_333_333L;

    private StylePreviewUniformsAbi() {
    }

    public static int resolveSceneId(final StyleCategory category, final PreviewCondition condition) {
        if (category == null) {
            return SCENE_VALLEY;
        }
        return switch (category) {
            case BASIC, CELESTIAL -> SCENE_VALLEY;
            case ATMOSPHERE -> SCENE_MOUNTAINS;
            case WATER -> condition == PreviewCondition.UNDERWATER ? SCENE_WATER_UNDER : SCENE_WATER_SURFACE;
            case LIGHTING_MATERIALS -> SCENE_COURTYARD;
            case COLOR_POST -> SCENE_COLOR_CONTRAST;
            case DIMENSIONS -> {
                PreviewCondition effective = condition != null ? condition : PreviewCondition.NETHER;
                yield switch (effective) {
                    case END -> SCENE_END;
                    case CAVE -> SCENE_CAVE;
                    case UNDERWATER -> SCENE_DIM_UNDERWATER;
                    default -> SCENE_NETHER;
                };
            }
        };
    }

    public static int resolveConditionMode(final PreviewCondition condition) {
        if (condition == null) {
            return COND_DAY;
        }
        return switch (condition) {
            case SUNSET -> COND_SUNSET;
            case NIGHT -> COND_NIGHT;
            case RAIN -> COND_RAIN;
            case THUNDER -> COND_THUNDER;
            case UNDERWATER -> COND_UNDERWATER;
            case AS_IN_WORLD, DAY, CLEAR, ABOVE_WATER, OVERWORLD, NETHER, END, CAVE -> COND_DAY;
        };
    }

    public static boolean isAnimatedWaterScene(
            final StyleCategory category,
            final PreviewCondition condition,
            final VisualStyleProfile profile
    ) {
        int sceneId = resolveSceneId(category, condition);
        if (sceneId == SCENE_WATER_SURFACE || sceneId == SCENE_WATER_UNDER || sceneId == SCENE_DIM_UNDERWATER) {
            return true;
        }
        if (sceneId == SCENE_VALLEY && profile != null) {
            WaterStyleProfile water = profile.water();
            return water.enhanced() && water.waveStrength() > 0.01f && water.waveSpeed() > 0.01f;
        }
        if (sceneId == SCENE_MOUNTAINS || sceneId == SCENE_COURTYARD) {
            return condition == PreviewCondition.RAIN || condition == PreviewCondition.THUNDER;
        }
        return false;
    }

    public static ResolvedStyleFrame resolvePreviewFrame(
            final StyleCategory category,
            final PreviewCondition condition,
            final VisualStyleProfile baseProfile,
            final ColorGradingProfile baseGrading,
            final StyleContextOverrides overrides
    ) {
        if (category != StyleCategory.DIMENSIONS) {
            return ResolvedStyleFrame.identity(baseProfile, baseGrading);
        }
        StyleContext ctx = switch (condition != null ? condition : PreviewCondition.NETHER) {
            case END -> StyleContext.THE_END;
            case CAVE -> StyleContext.CAVE;
            case UNDERWATER -> StyleContext.UNDERWATER;
            default -> StyleContext.NETHER;
        };
        return StyleContextBlender.resolveWithWeights(
                baseProfile,
                baseGrading,
                overrides != null ? overrides : StyleContextOverrides.EMPTY,
                ctx == StyleContext.NETHER ? 1.0f : 0.0f,
                ctx == StyleContext.THE_END ? 1.0f : 0.0f,
                ctx == StyleContext.CAVE ? 1.0f : 0.0f,
                ctx == StyleContext.UNDERWATER ? 1.0f : 0.0f
        );
    }

    public static void packUniforms(
            final MemorySegment destination,
            final StyleCategory category,
            final PreviewCondition condition,
            final float timeSeconds,
            final boolean compareEnabled,
            final float splitPos,
            final ResolvedStyleFrame baseFrame,
            final VisualStyleDefinition.PostProcess basePost,
            final ResolvedStyleFrame draftFrame,
            final VisualStyleDefinition.PostProcess draftPost
    ) {
        Objects.requireNonNull(destination, "destination");
        if (destination.byteSize() < TOTAL_BYTES) {
            throw new IllegalArgumentException("Preview uniform segment smaller than " + TOTAL_BYTES + " bytes");
        }
        ByteBuffer buf = destination.asByteBuffer().order(ByteOrder.nativeOrder());
        buf.clear();

        int sceneId = resolveSceneId(category, condition);
        int condMode = resolveConditionMode(condition);
        buf.putInt(0, sceneId);
        buf.putInt(4, condMode);
        buf.putFloat(8, Float.isFinite(timeSeconds) ? timeSeconds : 0.0f);
        buf.putFloat(12, compareEnabled ? Math.clamp(splitPos, 0.05f, 0.95f) : -1.0f);
        buf.putFloat(16, (float) PREVIEW_WIDTH);
        buf.putFloat(20, (float) PREVIEW_HEIGHT);
        buf.putInt(24, compareEnabled ? 1 : 0);
        buf.putInt(28, 0);

        packParamSet(buf, BASE_OFFSET, baseFrame, basePost);
        packParamSet(buf, DRAFT_OFFSET, draftFrame, draftPost);
    }

    private static void packParamSet(
            final ByteBuffer buf,
            final int offset,
            final ResolvedStyleFrame frame,
            final VisualStyleDefinition.PostProcess post
    ) {
        VisualStyleProfile profile = frame.profile();
        CelestialLightingProfile cel = profile.celestialLighting();
        AtmosphereProfile atmo = profile.atmosphere();
        WaterStyleProfile water = profile.water();
        ColorGradingProfile grading = frame.colorGrading();

        LinearColor sunNorm = cel.normalSunColor();
        LinearColor sunHoriz = cel.horizonSunColor();
        LinearColor moonCol = cel.moonColor();
        LinearColor daySky = cel.daySkyTint();
        LinearColor sunsetSky = cel.sunsetSkyTint();
        LinearColor nightSky = cel.nightSkyTint();
        LinearColor dayAmb = cel.dayAmbientTint();
        LinearColor nightAmb = cel.nightAmbientTint();

        putFloat4(buf, offset, sunNorm.red(), sunNorm.green(), sunNorm.blue(), cel.sunIntensityScale());
        putFloat4(buf, offset + 16, sunHoriz.red(), sunHoriz.green(), sunHoriz.blue(), cel.sunPathRotation());
        putFloat4(buf, offset + 32, cel.sunTransitionMinAltitude(), cel.sunTransitionMaxAltitude(),
                cel.moonIntensityScale(), cel.moonPhaseFloor());
        putFloat4(buf, offset + 48, moonCol.red(), moonCol.green(), moonCol.blue(), cel.moonPhaseResponse());
        putFloat4(buf, offset + 64, daySky.red(), daySky.green(), daySky.blue(), cel.skyIntensityScale());
        putFloat4(buf, offset + 80, sunsetSky.red(), sunsetSky.green(), sunsetSky.blue(), atmo.sunsetAtmosphereWeight());
        putFloat4(buf, offset + 96, nightSky.red(), nightSky.green(), nightSky.blue(), atmo.nightCoolWeight());
        putFloat4(buf, offset + 112, dayAmb.red(), dayAmb.green(), dayAmb.blue(), cel.ambientIntensityScale());
        putFloat4(buf, offset + 128, nightAmb.red(), nightAmb.green(), nightAmb.blue(), atmo.fogDistanceStartRatio());
        putFloat4(buf, offset + 144, atmo.rainDistanceScale(), atmo.thunderDistanceScale(),
                atmo.weatherDarkeningScale(), frame.fogDensityScale() * (1.0f + atmo.mistDensity() * 0.55f));
        LinearColor dayAtmoTint = atmo.dayAtmosphereTint();
        putFloat4(buf, offset + 160, dayAtmoTint.red(), dayAtmoTint.green(), dayAtmoTint.blue(),
                atmo.dayAtmosphereWeight());

        putFloat4(buf, offset + 176,
                water.enhanced() ? 1.0f : 0.0f,
                water.preservesPreReflectionAppearance() ? 1.0f : 0.0f,
                water.waveStrength(),
                water.displacementStrength());
        putFloat4(buf, offset + 192,
                water.reflectionStrength(),
                water.refractionStrength(),
                water.reflectionBodyStrength(),
                water.causticStrength());
        putFloat4(buf, offset + 208,
                water.roughness(),
                water.transmission(),
                water.opticalDepth(),
                water.waveScale());
        LinearColor abs = water.absorption();
        putFloat4(buf, offset + 224, abs.red(), abs.green(), abs.blue(), water.waveSpeed());

        LinearColor blTint = profile.normalizedBlocklightTint();
        putFloat4(buf, offset + 240, blTint.red(), blTint.green(), blTint.blue(), profile.blocklightIntensity());
        putFloat4(buf, offset + 256, profile.giDiffuseStrength(), profile.giBounceSaturation(),
                profile.thinSssStrength() * post.thinSssUserStrength(), profile.emissiveStrength());
        putFloat4(buf, offset + 272, profile.rainWetnessStrength(), post.hdrStrength(),
                post.bloomStrength(), post.godRayIntensity());

        LinearColor fogOv = frame.fogColorOverride() != null ? frame.fogColorOverride() : LinearColor.BLACK;
        putFloat4(buf, offset + 288, fogOv.red(), fogOv.green(), fogOv.blue(), frame.fogColorWeight());
        LinearColor uwOv = frame.underwaterTintOverride() != null ? frame.underwaterTintOverride() : LinearColor.BLACK;
        putFloat4(buf, offset + 304, uwOv.red(), uwOv.green(), uwOv.blue(), frame.underwaterTintWeight());

        buf.putInt(offset + 320, grading.tonemapOperator().nativeId());
        buf.putFloat(offset + 324, grading.exposureEv());
        buf.putFloat(offset + 328, grading.contrast());
        buf.putFloat(offset + 332, grading.saturation());
        buf.putFloat(offset + 336, grading.vibrance());
        buf.putFloat(offset + 340, grading.whiteBalanceTemp());
        buf.putFloat(offset + 344, grading.whiteBalanceTint());
        buf.putFloat(offset + 348, grading.vignetteStrength());
        buf.putFloat(offset + 352, grading.lutStrength());
        buf.putFloat(offset + 356, 2.0f); // patched in Swift from cached LUT texture
        buf.putFloat(offset + 360, 0.0f);
        // A zero lane is the legacy preview packet with its original full sky contribution.
        buf.putFloat(offset + 364, 1.0f + water.skyReflectionStrength());
        putFloat4(buf, offset + 368, 0.0f, 0.0f, 0.0f, 0.0f);
        putFloat4(buf, offset + 384, 1.0f, 1.0f, 1.0f, 0.0f);
        var clouds = profile.clouds();
        putFloat4(buf, offset + 400, clouds.thickness(), clouds.softness(), clouds.rim(),
                clouds.active() ? 1.0f : 0.0f);
    }

    private static void putFloat4(
            final ByteBuffer buf,
            final int offset,
            final float x,
            final float y,
            final float z,
            final float w
    ) {
        buf.putFloat(offset, x);
        buf.putFloat(offset + 4, y);
        buf.putFloat(offset + 8, z);
        buf.putFloat(offset + 12, w);
    }

    /**
     * Stateful controller enforcing strict dirty-only redraws with 30 FPS cap for animated water scenes.
     * Kept pure so unit tests verify dirty tracking and throttling deterministically without Metal hardware.
     */
    public static final class RenderScheduleTracker {
        private RenderKey lastKey;
        private long lastRenderNanos = Long.MIN_VALUE;

        public record RenderKey(
                StyleCategory category,
                PreviewCondition condition,
                boolean compareEnabled,
                int quantizedSplitPermille,
                VisualStyleProfile draftProfile,
                VisualStyleDefinition.PostProcess draftPost,
                StyleContextOverrides draftOverrides,
                VisualStyleProfile parentProfile,
                VisualStyleDefinition.PostProcess parentPost,
                StyleContextOverrides parentOverrides
        ) {
            public static RenderKey of(
                    final StyleCategory category,
                    final PreviewCondition condition,
                    final StyleDraft draft,
                    final boolean compareEnabled,
                    final float splitPos
            ) {
                int splitPermille = compareEnabled ? Math.round(Math.clamp(splitPos, 0.0f, 1.0f) * 1000.0f) : -1;
                return new RenderKey(
                        category,
                        condition,
                        compareEnabled,
                        splitPermille,
                        draft.effectiveProfile(),
                        draft.postProcess(),
                        draft.overrides(),
                        draft.parentProfile(),
                        draft.parentPostProcess(),
                        draft.parentOverrides()
                );
            }
        }

        public boolean shouldRender(
                final StyleCategory category,
                final PreviewCondition condition,
                final StyleDraft draft,
                final boolean compareEnabled,
                final float splitPos,
                final long nowNanos,
                final boolean hasValidTarget
        ) {
            if (!hasValidTarget || lastKey == null || lastRenderNanos == Long.MIN_VALUE) {
                return true;
            }
            RenderKey current = RenderKey.of(category, condition, draft, compareEnabled, splitPos);
            if (!current.equals(lastKey)) {
                return true;
            }
            if (!isAnimatedWaterScene(category, condition, draft.effectiveProfile())) {
                return false;
            }
            return (nowNanos - lastRenderNanos) >= WATER_ANIMATION_INTERVAL_NANOS;
        }

        public void recordRendered(
                final StyleCategory category,
                final PreviewCondition condition,
                final StyleDraft draft,
                final boolean compareEnabled,
                final float splitPos,
                final long nowNanos
        ) {
            this.lastKey = RenderKey.of(category, condition, draft, compareEnabled, splitPos);
            this.lastRenderNanos = nowNanos;
        }

        public void invalidate() {
            this.lastKey = null;
            this.lastRenderNanos = Long.MIN_VALUE;
        }
    }
}
