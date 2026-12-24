package com.metallum.client.renderer.style;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.material.FogType;

/**
 * Deterministic CPU policy applying style-aware aerial perspective, open-sky awareness,
 * altitude response, and weather response to Minecraft's existing fog parameters without GPU pipeline additions.
 */
public final class AtmosphereStylePolicy {

    private static final LinearColor SUNLIT_WATER_FOG = new LinearColor(0.033f, 0.226f, 0.249f);

    /** Carries the optical range with the extracted frame, including DH terrain. */
    public interface MistState {
        void metallum$setMist(boolean enabled);
        boolean metallum$hasMist();
    }

    private AtmosphereStylePolicy() {
    }

    /**
     * Applies style-aware atmospheric parameters to {@link FogData}.
     *
     * <p>Fails open to the original parameters if context is unavailable, if the style is
     * {@link VisualStyle#VANILLA}, or if the environment is a non-celestial, enclosed cave, or specialized medium.</p>
     */
    public static void apply(
            final FogData fogData,
            final Camera camera,
            final int renderDistanceChunks,
            final DeltaTracker deltaTracker,
            final float bossOverlayDarkening,
            final ClientLevel clientLevel,
            final VisualStyleProfile profile
    ) {
        if (profile == null) {
            return;
        }
        applyResolved(fogData, camera, renderDistanceChunks, deltaTracker, bossOverlayDarkening, clientLevel,
                ResolvedStyleFrame.identity(profile, null));
    }

    /**
     * Applies base aerial-perspective style and active smooth contextual overrides (Nether/End/Cave/Underwater) to {@link FogData}.
     */
    public static void applyResolved(
            final FogData fogData,
            final Camera camera,
            final int renderDistanceChunks,
            final DeltaTracker deltaTracker,
            final float bossOverlayDarkening,
            final ClientLevel clientLevel,
            final ResolvedStyleFrame resolved
    ) {
        if (resolved == null || resolved.profile() == null || fogData == null || camera == null
                || clientLevel == null || deltaTracker == null) {
            return;
        }
        if (fogData instanceof MistState state) state.metallum$setMist(false);
        // Gameplay-critical special fog safety: blindness, darkness, boss fog
        if (bossOverlayDarkening > 0.0f) {
            return;
        }
        if (camera.entity() instanceof LivingEntity living) {
            if (living.hasEffect(MobEffects.BLINDNESS) || living.hasEffect(MobEffects.DARKNESS)) {
                return;
            }
        }

        VisualStyleProfile profile = resolved.profile();
        FogType fluid = camera.getFluidInCamera();
        boolean skyLit = clientLevel.dimensionType().hasSkyLight()
                && clientLevel.dimensionType().skybox() == net.minecraft.world.level.dimension.DimensionType.Skybox.OVERWORLD;
        if (fluid == FogType.NONE && skyLit && !profile.atmosphere().isVanillaIdentity()) {
            // 1. Open-sky exposure: O(1) sky light layer query (0..15), isolated from block light
            int skyLight = clientLevel.getBrightness(LightLayer.SKY, camera.blockPosition());
            float rawExposure = Math.clamp(skyLight / 15.0f, 0.0f, 1.0f);
            float skyExposure = smoothstep(0.0f, 1.0f, rawExposure);
            if (skyExposure > 1.0e-5f) {
                double cameraY = camera.position().y;
                int seaLevel = clientLevel.getSeaLevel();
                float altitudeDelta = (float) (cameraY - seaLevel);
                float altitudeFactor = Math.clamp(1.0f - altitudeDelta * 0.001f, 0.85f, 1.15f);

                float partialTick = deltaTracker.getGameTimeDeltaPartialTick(false);
                float rain = Math.clamp(clientLevel.getRainLevel(partialTick), 0.0f, 1.0f);
                float thunder = Math.clamp(clientLevel.getThunderLevel(partialTick), 0.0f, 1.0f);
                net.minecraft.world.attribute.EnvironmentAttributeProbe probe = camera.attributeProbe();
                Float sunAngleDeg = probe != null
                        ? probe.getValue(net.minecraft.world.attribute.EnvironmentAttributes.SUN_ANGLE, partialTick)
                        : null;
                float sunAngle = sunAngleDeg != null ? sunAngleDeg * 0.017453292f : 0.0f;

                evaluateAdjustments(
                        fogData,
                        renderDistanceChunks,
                        rain,
                        thunder,
                        sunAngle,
                        profile,
                        skyExposure,
                        altitudeFactor
                );
            }
        }

        if (fluid == FogType.NONE && clientLevel.dimension() == net.minecraft.world.level.Level.NETHER
                && !profile.atmosphere().isVanillaIdentity()
                && !WaterFogTransition.isBuiltInVanillaStyle(VisualStyleRuntime.activeStyleId())) {
            adjustNetherFog(fogData, renderDistanceChunks);
        }

        if (fluid == FogType.WATER && skyLit && profile.water().enhanced()
                && !profile.water().preservesPreReflectionAppearance()) {
            applySunlitWaterFog(fogData, camera, clientLevel, deltaTracker);
        }

        if (resolved.hasAnyContextFogOverride() && (fluid == FogType.NONE || fluid == FogType.WATER)) {
            applyContextFogOverrides(fogData, fluid == FogType.WATER, renderDistanceChunks, resolved);
        }
    }

    /**
     * DH 3.4 disables distance fog with an astronomical start/end pair, then
     * the wrapped Minecraft write restores only the ordinary render end.
     * Clamping this inverted interval to one block creates a moving white ring.
     * Leave environmental, medium and status-effect fog entirely independent.
     */
    public static void restoreDistantFogRange(FogData fog) {
        if (fog.renderDistanceStart == 4.206942E14f && fog.environmentalEnd == 4.206942E19f
                && fog.renderDistanceEnd < fog.renderDistanceStart) {
            fog.renderDistanceEnd = fog.environmentalEnd;
        }
    }

    static void adjustNetherFog(FogData fog, int chunks) {
        // Minecraft already blends biome fog at the camera. Keep the cyan soul valley
        // and ash grey deltas, lift the near-black purple haze of the warped forest.
        float red = fog.color.x, green = fog.color.y, blue = fog.color.z;
        float warped = smoothstep(0.018f, 0.076f, blue - green)
                * (1.0f - smoothstep(0.055f, 0.18f, green));
        float ember = smoothstep(0.025f, 0.16f, red - Math.max(green, blue));
        float ash = smoothstep(0.24f, 0.40f, Math.min(red, blue));
        fog.color.x = Math.clamp(red * (1.0f - 0.24f * ash) + 0.072f * ember, 0.0f, 1.0f);
        fog.color.y = Math.clamp(green * (1.0f - 0.24f * ash) + 0.095f * ember + 0.235f * warped, 0.0f, 1.0f);
        fog.color.z = Math.clamp(blue * (1.0f - 0.24f * ash) + 0.062f * ember + 0.14f * warped, 0.0f, 1.0f);

        float range = Math.max(16.0f, chunks * 16.0f);
        // The valley's blue air is part of its silhouette. Keep more of it in
        // the middle distance without restoring the old near-camera wall.
        float valley = smoothstep(0.035f, 0.15f, green - red);
        float end = Math.min(218.0f - 65.0f * valley, range * 0.94f);
        fog.environmentalStart = Math.min(34.0f - 18.0f * valley, end * 0.18f);
        fog.environmentalEnd = end;
        fog.skyEnd = Math.max(fog.skyEnd, end);
        fog.cloudEnd = Math.max(fog.cloudEnd, end);
    }

    private static void applySunlitWaterFog(
            final FogData fogData, final Camera camera,
            final ClientLevel level, final DeltaTracker tracker
    ) {
        var probe = camera.attributeProbe();
        if (probe == null) {
            return;
        }
        float partialTick = tracker.getGameTimeDeltaPartialTick(false);
        Float sunAngle = probe.getValue(net.minecraft.world.attribute.EnvironmentAttributes.SUN_ANGLE, partialTick);
        if (sunAngle == null) {
            return;
        }
        float sunAltitude = (float) Math.cos(Math.toRadians(sunAngle));
        float openSky = smoothstep(4.0f, 14.0f, level.getBrightness(LightLayer.SKY, camera.blockPosition()));
        float depth = Math.max(0.0f, (float) (level.getSeaLevel() - camera.position().y));
        float weight = 0.73f * openSky * smoothstep(0.035f, 0.38f, sunAltitude)
                * (1.0f - 0.85f * smoothstep(5.0f, 26.0f, depth))
                * (1.0f - 0.70f * Math.clamp(level.getRainLevel(partialTick), 0.0f, 1.0f));
        if (weight > 1.0e-5f) {
            LinearColor base = LinearColor.fromSrgb(fogData.color.x, fogData.color.y, fogData.color.z);
            LinearColor water = LinearColor.lerp(base, SUNLIT_WATER_FOG, weight);
            fogData.color.x = water.toSrgbRed();
            fogData.color.y = water.toSrgbGreen();
            fogData.color.z = water.toSrgbBlue();
        }
    }

    private static void applyContextFogOverrides(
            final FogData fogData,
            final boolean underwater,
            final int renderDistanceChunks,
            final ResolvedStyleFrame resolved
    ) {
        if (resolved.fogStartRatioWeight() > 1.0e-4f) {
            float targetStart = renderDistanceChunks * 16.0f * resolved.fogStartRatioOverride();
            float origStart = fogData.renderDistanceStart;
            float blendedStart = origStart + (targetStart - origStart) * resolved.fogStartRatioWeight();
            fogData.renderDistanceStart = Math.max(0.0f, Math.min(blendedStart, Math.max(1.0f, fogData.renderDistanceEnd - 1.0f)));
        }
        float density = resolved.fogDensityScale();
        if (Math.abs(density - 1.0f) > 1.0e-4f && Float.isFinite(density) && density > 0.05f) {
            fogData.environmentalStart = fogData.environmentalStart / density;
            fogData.environmentalEnd = Math.max(fogData.environmentalStart + 0.5f, fogData.environmentalEnd / density);
            fogData.renderDistanceEnd = Math.max(fogData.renderDistanceStart + 1.0f, fogData.renderDistanceEnd / density);
        }
        LinearColor linear = LinearColor.fromSrgb(fogData.color.x, fogData.color.y, fogData.color.z);
        if (resolved.fogColorWeight() > 1.0e-4f && resolved.fogColorOverride() != null) {
            linear = LinearColor.lerp(linear, resolved.fogColorOverride(), resolved.fogColorWeight());
        }
        if (underwater && resolved.underwaterTintWeight() > 1.0e-4f && resolved.underwaterTintOverride() != null) {
            linear = LinearColor.lerp(linear, resolved.underwaterTintOverride(), resolved.underwaterTintWeight());
        }
        fogData.color.x = Math.clamp(linear.toSrgbRed(), 0.0f, 1.0f);
        fogData.color.y = Math.clamp(linear.toSrgbGreen(), 0.0f, 1.0f);
        fogData.color.z = Math.clamp(linear.toSrgbBlue(), 0.0f, 1.0f);
    }

    /**
     * Overload for testing and backwards-compatible callers evaluating adjustments at standard open-sky sea level.
     */
    public static void evaluateAdjustments(
            final FogData fogData,
            final int renderDistanceChunks,
            final float rain,
            final float thunder,
            final float sunAngle,
            final VisualStyleProfile profile
    ) {
        evaluateAdjustments(
                fogData,
                renderDistanceChunks,
                rain,
                thunder,
                sunAngle,
                profile,
                1.0f,
                1.0f
        );
    }

    /**
     * Internal pure evaluation adjusting distance and color on the mutable {@link FogData}.
     */
    public static void evaluateAdjustments(
            final FogData fogData,
            final int renderDistanceChunks,
            final float rain,
            final float thunder,
            final float sunAngle,
            final VisualStyleProfile profile,
            final float skyExposure,
            final float altitudeFactor
    ) {
        if (fogData == null || profile == null || profile.atmosphere().isVanillaIdentity()) {
            return;
        }

        float effectiveStyleStrength = Math.clamp(skyExposure * altitudeFactor, 0.0f, 1.15f);
        if (effectiveStyleStrength <= 1.0e-5f) {
            return;
        }

        AtmosphereProfile atmo = profile.atmosphere();
        CelestialLightingProfile celestial = profile.celestialLighting();

        float safeRain = Math.clamp(rain, 0.0f, 1.0f);
        float safeThunder = Math.clamp(thunder, 0.0f, 1.0f);

        // 1. Distance adjustment scaled by open-sky and altitude strength
        float renderDistanceBlocks = renderDistanceChunks * 16.0f;
        float origStart = fogData.renderDistanceStart;
        float rainReduction = Math.clamp(
                (safeRain * atmo.rainDistanceScale() + safeThunder * atmo.thunderDistanceScale()) * effectiveStyleStrength,
                0.0f,
                0.90f
        );
        float effectiveStartRatio = Math.clamp(
                atmo.fogDistanceStartRatio() * (1.0f - rainReduction),
                0.05f,
                1.0f
        );
        // Spread the final fade across the visible range even when the engine
        // has shortened the actual culling distance below the requested distance.
        float targetStyledStart = Math.min(renderDistanceBlocks, fogData.renderDistanceEnd)
                * effectiveStartRatio * 0.88f;
        float styledStart = origStart + (targetStyledStart - origStart) * effectiveStyleStrength;
        fogData.renderDistanceStart = Math.min(fogData.renderDistanceStart, styledStart);
        fogData.renderDistanceStart = Math.max(
                0.0f,
                Math.min(fogData.renderDistanceStart, fogData.renderDistanceEnd - 1.0f)
        );

        // DH disables the render-distance ramp. Use spherical air fog for mist
        // so its optical range stays in world units at any chunk distance.
        float sunY = (float) Math.cos(sunAngle);
        float daylight = smoothstep(-0.15f, 0.42f, sunY);
        float density = atmo.mistDensity() * effectiveStyleStrength * (0.52f + 0.48f * daylight)
                * (1.0f + 0.45f * rainReduction);
        if (density > 1.0e-5f) {
            float end = 92.0f / density;
            float start = Math.min(end * 0.25f, 32.0f * effectiveStartRatio);
            fogData.environmentalStart = Math.min(fogData.environmentalStart, start);
            fogData.environmentalEnd = Math.min(fogData.environmentalEnd, end);
            if (fogData instanceof MistState state) state.metallum$setMist(true);
        }

        // 2. Color adjustment in linear space
        boolean moon = sunY < 0.0f;
        float altitude = Math.max(sunY, 0.0f);

        LinearColor originalLinear = LinearColor.fromSrgb(
                fogData.color.x,
                fogData.color.y,
                fogData.color.z
        );

        if (!moon) {
            // Day / Sunrise / Sunset warmth coupling scaled by effectiveStyleStrength
            float warmth = 1.0f - smoothstep(
                    celestial.sunTransitionMinAltitude(),
                    celestial.sunTransitionMaxAltitude(),
                    altitude
            );
            float sunCoupling = atmo.sunsetAtmosphereWeight() * warmth * (1.0f - safeRain * 0.70f) * effectiveStyleStrength;
            if (sunCoupling > 1.0e-4f) {
                LinearColor styledSun = celestial.evaluateSunColor(altitude);
                LinearColor blended = LinearColor.lerp(originalLinear, styledSun, sunCoupling);
                float origY = originalLinear.luminance();
                float blendY = blended.luminance();
                if (blendY > 1.0e-6f && origY > 1.0e-6f) {
                    blended = blended.scale(origY / blendY);
                }
                originalLinear = blended;
            }
            float dayCoupling = atmo.dayAtmosphereWeight() * (1.0f - warmth) * (1.0f - safeRain * 0.50f) * effectiveStyleStrength;
            if (dayCoupling > 1.0e-4f) {
                LinearColor styledDay = atmo.dayAtmosphereTint();
                LinearColor blended = LinearColor.lerp(originalLinear, styledDay, dayCoupling);
                float origY = originalLinear.luminance();
                float blendY = blended.luminance();
                if (blendY > 1.0e-6f && origY > 1.0e-6f) {
                    blended = blended.scale(origY / blendY);
                }
                originalLinear = blended;
            }
        } else {
            // Night cool atmosphere coupling scaled by effectiveStyleStrength
            float nightCoupling = atmo.nightCoolWeight() * (1.0f - safeRain * 0.50f) * effectiveStyleStrength;
            if (nightCoupling > 1.0e-4f) {
                LinearColor styledMoon = celestial.moonColor();
                LinearColor blended = LinearColor.lerp(originalLinear, styledMoon, nightCoupling);
                float origY = originalLinear.luminance();
                float blendY = blended.luminance();
                if (blendY > 1.0e-6f && origY > 1.0e-6f) {
                    blended = blended.scale(origY / blendY);
                }
                originalLinear = blended;
            }
        }

        // Weather darkening (Rain / Thunder in AIR) scaled by effectiveStyleStrength
        float weatherDarken = Math.clamp(
                1.0f - (safeRain * 0.50f + safeThunder * 0.50f) * atmo.weatherDarkeningScale() * effectiveStyleStrength,
                0.10f,
                1.0f
        );
        if (weatherDarken < 0.999f) {
            originalLinear = originalLinear.scale(weatherDarken);
        }

        // Scatter a little more skylight in dense daylight mist. Retain the
        // biome luminance through dusk, storms and night.
        float scatter = density * daylight * (1.0f - safeRain) * (1.0f - safeThunder);
        if (scatter > 0.0f) originalLinear = originalLinear.scale(1.0f + 0.27f * scatter * scatter);

        // Encode back to sRGB in fogData.color
        fogData.color.x = Math.clamp(originalLinear.toSrgbRed(), 0.0f, 1.0f);
        fogData.color.y = Math.clamp(originalLinear.toSrgbGreen(), 0.0f, 1.0f);
        fogData.color.z = Math.clamp(originalLinear.toSrgbBlue(), 0.0f, 1.0f);
    }

    private static float smoothstep(final float low, final float high, final float value) {
        if (high <= low) {
            return value >= high ? 1.0f : 0.0f;
        }
        float t = Math.clamp((value - low) / (high - low), 0.0f, 1.0f);
        return t * t * (3.0f - 2.0f * t);
    }
}
