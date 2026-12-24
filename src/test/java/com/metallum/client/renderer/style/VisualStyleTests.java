package com.metallum.client.renderer.style;

import com.metallum.client.lighting.EnvironmentDescriptor;
import com.metallum.client.renderer.LightingPreset;
import com.metallum.client.renderer.RendererConfig;
import com.metallum.client.renderer.GlobalIlluminationMode;
import com.metallum.client.renderer.temporal.FrameState;
import com.metallum.client.renderer.temporal.TemporalResetEvents;

import java.io.InputStream;
import java.util.EnumSet;
import java.util.Set;

/**
 * Production test suite for Visual Styles and Style-Aware Celestial Lighting (STYLE-1).
 */
public final class VisualStyleTests {
    private static final float EPSILON = 1.0e-5f;

    private VisualStyleTests() {
    }

    public static void main(final String[] args) {
        WaterFogTransitionTests.main(args);
        testVisualStyleParsing();
        testProfileCoverage();
        testEmergencyVanillaFallbackHasNoWaveDistortion();
        testConfiguredStyleProfiles();
        testProfileValidation();
        testRendererConfigDefaults();
        testLiveRuntimeSwitching();
        testTemporalResetSignalSafety();
        testVanillaRegressionOracle();
        testHighSunColors();
        testLowSunWarmth();
        testSmoothAltitudeTransition();
        testChromaticityEnergySeparation();
        testMoonColorOrdering();
        testMoonPhaseResponses();
        testNightReadabilitySeparation();
        testWeatherAndMediumAttenuation();
        testStyleRuntimeSwitchingIntegration();
        System.out.println("All VisualStyle & STYLE-1 celestial lighting tests passed");
    }

    private static void testVisualStyleParsing() {
        require(VisualStyle.parse("vanilla") == VisualStyle.VANILLA, "parse vanilla mismatch");
        require(VisualStyle.parse("natural") == VisualStyle.NATURAL, "parse natural mismatch");
        require(VisualStyle.parse("realism") == VisualStyle.REALISM, "parse realism mismatch");
        require(VisualStyle.parse("painterly") == VisualStyle.PAINTERLY, "parse painterly mismatch");
        require(VisualStyle.parse("twilight") == VisualStyle.TWILIGHT, "parse twilight mismatch");
        require(VisualStyle.parse("VANILLA") == VisualStyle.VANILLA, "parse uppercase vanilla mismatch");
        require(VisualStyle.parse("  natural  ") == VisualStyle.NATURAL, "parse padded natural mismatch");
        require(VisualStyle.parse(null) == VisualStyle.VANILLA, "parse null did not return default");
        require(VisualStyle.parse("") == VisualStyle.VANILLA, "parse empty did not return default");
        require(VisualStyle.parse("   ") == VisualStyle.VANILLA, "parse blank did not return default");
        require(VisualStyle.parse("cinematic") == VisualStyle.VANILLA, "parse unknown did not return default");
        require(VisualStyle.parse("invalid_style") == VisualStyle.VANILLA, "parse invalid did not return default");

        require(VisualStyle.VANILLA.persistentName().equals("vanilla"), "persistentName vanilla mismatch");
        require(VisualStyle.NATURAL.persistentName().equals("natural"), "persistentName natural mismatch");
        require(VisualStyle.REALISM.persistentName().equals("realism"), "persistentName realism mismatch");
        require(VisualStyle.PAINTERLY.persistentName().equals("painterly"), "persistentName painterly mismatch");
        require(VisualStyle.TWILIGHT.persistentName().equals("twilight"), "persistentName twilight mismatch");
    }

    private static void testProfileCoverage() {
        VisualStyle[] values = VisualStyle.values();
        require(values.length == 5, "Expected four styles and the legacy Natural parent");
        require(values[0] == VisualStyle.VANILLA
                && values[1] == VisualStyle.NATURAL
                && values[2] == VisualStyle.REALISM
                && values[3] == VisualStyle.PAINTERLY && values[4] == VisualStyle.TWILIGHT, "Unexpected visual style enum order or elements");

        for (VisualStyle style : values) {
            VisualStyleProfile profile = VisualStyleProfiles.profile(style);
            require(profile != null, "Profile for " + style + " must not be null");
            require(profile.celestialLighting() != null, "CelestialLightingProfile for " + style + " must not be null");
            require(profile.atmosphere() != null, "AtmosphereProfile for " + style + " must not be null");
            require(profile.water() != null, "WaterStyleProfile for " + style + " must not be null");
        }
        require(VisualStyleProfiles.profile((VisualStyle) null) != null
                        && VisualStyleProfiles.profile((String) null) != null,
                "Null style must resolve to safe fallback profile");
        require(!VisualStyleProfiles.profile(VisualStyle.VANILLA).water().enhanced(),
                "Vanilla water enhanced flag must be false");
        require(VisualStyleProfiles.profile(VisualStyle.NATURAL).water().enhanced()
                        && VisualStyleProfiles.profile(VisualStyle.NATURAL).water().preservesPreReflectionAppearance(),
                "Natural water must enable optics while preserving pre-reflection look");
        require(VisualStyleProfiles.profile(VisualStyle.REALISM).water().enhanced()
                        && !VisualStyleProfiles.profile(VisualStyle.REALISM).water().preservesPreReflectionAppearance(),
                "Realism water must enable full PBR optics");
        require(close(VisualStyleProfiles.profile(VisualStyle.PAINTERLY).water().displacementStrength(), 0.45f)
                        && close(VisualStyleProfiles.profile(VisualStyle.TWILIGHT).water().displacementStrength(), 0.25f),
                "Built-in water displacementStrength values loaded cleanly from JSON");
        require(close(VisualStyleProfiles.profile(VisualStyle.VANILLA).giDiffuseStrength(), 0.85f)
                        && close(VisualStyleProfiles.profile(VisualStyle.NATURAL).giDiffuseStrength(), 0.90f)
                        && close(VisualStyleProfiles.profile(VisualStyle.REALISM).giDiffuseStrength(), 1.00f)
                        && close(VisualStyleProfiles.profile(VisualStyle.PAINTERLY).giDiffuseStrength(), 1.20f)
                        && close(VisualStyleProfiles.profile(VisualStyle.TWILIGHT).giDiffuseStrength(), 1.08f),
                "GI style overrides must load accurate strength multipliers");
        require(close(VisualStyleProfiles.profile(VisualStyle.VANILLA).thinSssStrength(), 1.00f)
                        && close(VisualStyleProfiles.profile(VisualStyle.NATURAL).thinSssStrength(), 0.95f)
                        && close(VisualStyleProfiles.profile(VisualStyle.REALISM).thinSssStrength(), 1.05f)
                        && close(VisualStyleProfiles.profile(VisualStyle.PAINTERLY).thinSssStrength(), 1.10f)
                        && close(VisualStyleProfiles.profile(VisualStyle.TWILIGHT).thinSssStrength(), 1.05f),
                "SSS style overrides must load bounded strength multipliers");
    }

    private static void testEmergencyVanillaFallbackHasNoWaveDistortion() {
        ClassLoader missingVanillaResource = new ClassLoader(VisualStyleTests.class.getClassLoader()) {
            @Override
            public InputStream getResourceAsStream(final String name) {
                if ("assets/metallum/styles/vanilla.json".equals(name)) {
                    return null;
                }
                return super.getResourceAsStream(name);
            }
        };
        VisualStyleProfile fallback = new VisualStyleRegistry(missingVanillaResource, null)
                .resolveOrDefault(VisualStyle.VANILLA.styleId()).profile();
        require(fallback.water().isVanillaIdentity() && fallback.water().waveStrength() == 0.0f,
                "Emergency Vanilla fallback must not add water surface distortion");
    }

    private static void testConfiguredStyleProfiles() {
        CelestialLightingProfile vanilla = VisualStyleProfiles.profile(VisualStyle.VANILLA).celestialLighting();
        CelestialLightingProfile natural = VisualStyleProfiles.profile(VisualStyle.NATURAL).celestialLighting();
        CelestialLightingProfile realism = VisualStyleProfiles.profile(VisualStyle.REALISM).celestialLighting();

        AtmosphereProfile vanillaAtmo = VisualStyleProfiles.profile(VisualStyle.VANILLA).atmosphere();
        AtmosphereProfile naturalAtmo = VisualStyleProfiles.profile(VisualStyle.NATURAL).atmosphere();
        AtmosphereProfile realismAtmo = VisualStyleProfiles.profile(VisualStyle.REALISM).atmosphere();
        WaterStyleProfile vanillaWater = VisualStyleProfiles.profile(VisualStyle.VANILLA).water();
        WaterStyleProfile naturalWater = VisualStyleProfiles.profile(VisualStyle.NATURAL).water();
        WaterStyleProfile realismWater = VisualStyleProfiles.profile(VisualStyle.REALISM).water();

        // 1. VANILLA exact reference values
        require(vanilla.normalSunColor().equals(new LinearColor(1.00f, 0.93f, 0.78f)), "Vanilla sun mismatch");
        require(vanilla.horizonSunColor().equals(new LinearColor(1.00f, 0.93f, 0.78f)), "Vanilla horizon sun mismatch");
        require(Math.abs(vanilla.sunTransitionMinAltitude() - 0.015f) < EPSILON, "Vanilla sun min altitude mismatch");
        require(Math.abs(vanilla.sunTransitionMaxAltitude() - 0.16f) < EPSILON, "Vanilla sun max altitude mismatch");
        require(Math.abs(vanilla.sunIntensityScale() - 1.65f) < EPSILON, "Vanilla sun intensity scale mismatch");
        require(vanilla.moonColor().equals(new LinearColor(0.50f, 0.62f, 0.90f)), "Vanilla moon color mismatch");
        require(Math.abs(vanilla.moonIntensityScale() - 0.13f) < EPSILON, "Vanilla moon intensity scale mismatch");
        require(Math.abs(vanilla.moonPhaseFloor() - 0.18f) < EPSILON, "Vanilla moon phase floor mismatch");
        require(Math.abs(vanilla.moonPhaseResponse() - 0.82f) < EPSILON, "Vanilla moon phase response mismatch");

        require(vanillaAtmo.isVanillaIdentity(), "Vanilla atmosphere must be vanilla identity");
        require(Math.abs(vanillaAtmo.fogDistanceStartRatio() - 1.00f) < EPSILON, "Vanilla start ratio mismatch");
        require(vanillaAtmo.sunsetAtmosphereWeight() == 0.0f, "Vanilla sunset weight must be 0");
        require(vanillaAtmo.nightCoolWeight() == 0.0f, "Vanilla night cool weight must be 0");
        require(vanillaAtmo.rainDistanceScale() == 0.0f, "Vanilla rain distance scale must be 0");
        require(vanillaAtmo.thunderDistanceScale() == 0.0f, "Vanilla thunder distance scale must be 0");
        require(vanillaAtmo.weatherDarkeningScale() == 0.0f, "Vanilla weather darkening must be 0");
        require(vanillaWater.isVanillaIdentity(), "Vanilla water profile must remain an exact identity");
        require(!vanillaWater.enhanced() && vanillaWater.waveStrength() == 0.0f,
                "Vanilla water must not add surface distortion");
        require(vanillaWater.reflectionStrength() == 0.0f
                        && vanillaWater.refractionStrength() == 0.0f
                        && vanillaWater.reflectionBodyStrength() == 0.0f
                        && vanillaWater.causticStrength() == 0.0f
                        && vanillaWater.transmission() == 0.0f
                        && vanillaWater.opticalDepth() == 0.0f
                        && vanillaWater.absorption().equals(LinearColor.BLACK),
                "Vanilla water is not an exact L8 optical identity");

        // 2. NATURAL target values
        require(natural.normalSunColor().equals(new LinearColor(1.00f, 0.98f, 0.92f)), "Natural sun mismatch");
        require(natural.horizonSunColor().equals(new LinearColor(1.00f, 0.50f, 0.18f)), "Natural horizon sun mismatch");
        require(Math.abs(natural.sunTransitionMinAltitude() - 0.035f) < EPSILON, "Natural sun min altitude mismatch");
        require(Math.abs(natural.sunTransitionMaxAltitude() - 0.42f) < EPSILON, "Natural sun max altitude mismatch");
        require(Math.abs(natural.sunIntensityScale() - 1.72f) < EPSILON, "Natural sun intensity scale mismatch");
        require(natural.moonColor().equals(new LinearColor(0.72f, 0.80f, 1.00f)), "Natural moon color mismatch");
        require(Math.abs(natural.moonIntensityScale() - 0.11f) < EPSILON, "Natural moon intensity scale mismatch");
        require(Math.abs(natural.moonPhaseFloor() - 0.06f) < EPSILON, "Natural moon phase floor mismatch");
        require(Math.abs(natural.moonPhaseResponse() - 0.94f) < EPSILON, "Natural moon phase response mismatch");
        require(Math.abs(natural.skyIntensityScale() - 1.05f) < EPSILON, "Natural sky intensity scale mismatch");
        require(Math.abs(natural.ambientIntensityScale() - 1.05f) < EPSILON, "Natural ambient intensity scale mismatch");

        require(!naturalAtmo.isVanillaIdentity(), "Natural atmosphere must not be vanilla identity");
        require(Math.abs(naturalAtmo.fogDistanceStartRatio() - 0.72f) < EPSILON, "Natural start ratio mismatch");
        require(Math.abs(naturalAtmo.sunsetAtmosphereWeight() - 0.32f) < EPSILON, "Natural sunset weight mismatch");
        require(Math.abs(naturalAtmo.nightCoolWeight() - 0.14f) < EPSILON, "Natural night cool mismatch");
        require(Math.abs(naturalAtmo.dayAtmosphereWeight() - 0.06f) < EPSILON, "Natural day atmosphere weight mismatch");
        require(Math.abs(naturalAtmo.rainDistanceScale() - 0.15f) < EPSILON, "Natural rain distance scale mismatch");
        require(Math.abs(naturalAtmo.thunderDistanceScale() - 0.15f) < EPSILON, "Natural thunder distance scale mismatch");
        require(Math.abs(naturalAtmo.weatherDarkeningScale() - 0.10f) < EPSILON, "Natural weather darkening mismatch");
        require(!naturalWater.isVanillaIdentity(), "Natural water must retain light enhancements");
        require(naturalWater.preservesPreReflectionAppearance(),
                "Natural water must preserve the pre-reflection appearance");
        require(naturalWater.waveStrength() == 0.78f
                        && naturalWater.displacementStrength() == 0.14f
                        && naturalWater.reflectionStrength() == 1.0f
                        && naturalWater.refractionStrength() == 0.28f
                        && naturalWater.reflectionBodyStrength() == 0.0f
                        && naturalWater.causticStrength() == 0.50f
                        && naturalWater.roughness() == 0.055f
                        && naturalWater.transmission() == 0.30f
                        && naturalWater.opticalDepth() == 0.85f
                        && naturalWater.absorption().equals(new LinearColor(0.15f, 0.040f, 0.015f)),
                "Natural water must match the pre-reflection L8 optical baseline");

        // 3. REALISM target values
        require(realism.normalSunColor().equals(new LinearColor(1.00f, 0.995f, 0.97f)), "Realism sun mismatch");
        require(realism.horizonSunColor().equals(new LinearColor(1.00f, 0.32f, 0.07f)), "Realism horizon sun mismatch");
        require(Math.abs(realism.sunTransitionMinAltitude() - 0.020f) < EPSILON, "Realism sun min altitude mismatch");
        require(Math.abs(realism.sunTransitionMaxAltitude() - 0.55f) < EPSILON, "Realism sun max altitude mismatch");
        require(Math.abs(realism.sunIntensityScale() - 1.80f) < EPSILON, "Realism sun intensity scale mismatch");
        require(realism.moonColor().equals(new LinearColor(0.90f, 0.94f, 1.00f)), "Realism moon color mismatch");
        require(Math.abs(realism.moonIntensityScale() - 0.085f) < EPSILON, "Realism moon intensity scale mismatch");
        require(Math.abs(realism.moonPhaseFloor() - 0.00f) < EPSILON, "Realism moon phase floor mismatch");
        require(Math.abs(realism.moonPhaseResponse() - 1.00f) < EPSILON, "Realism moon phase response mismatch");
        require(Math.abs(realism.skyIntensityScale() - 0.96f) < EPSILON, "Realism sky intensity scale mismatch");
        require(Math.abs(realism.ambientIntensityScale() - 0.90f) < EPSILON, "Realism ambient intensity scale mismatch");

        require(!realismAtmo.isVanillaIdentity(), "Realism atmosphere must not be vanilla identity");
        require(Math.abs(realismAtmo.fogDistanceStartRatio() - 0.52f) < EPSILON, "Realism start ratio mismatch");
        require(Math.abs(realismAtmo.sunsetAtmosphereWeight() - 0.48f) < EPSILON, "Realism sunset weight mismatch");
        require(Math.abs(realismAtmo.nightCoolWeight() - 0.24f) < EPSILON, "Realism night cool mismatch");
        require(Math.abs(realismAtmo.dayAtmosphereWeight() - 0.06f) < EPSILON, "Realism day atmosphere weight mismatch");
        require(Math.abs(realismAtmo.rainDistanceScale() - 0.25f) < EPSILON, "Realism rain distance scale mismatch");
        require(Math.abs(realismAtmo.thunderDistanceScale() - 0.20f) < EPSILON, "Realism thunder distance scale mismatch");
        require(Math.abs(realismAtmo.weatherDarkeningScale() - 0.20f) < EPSILON, "Realism weather darkening mismatch");
        require(realismWater.reflectionStrength() == naturalWater.reflectionStrength()
                        && realismWater.waveStrength() > naturalWater.waveStrength(),
                "Realism must retain full optics and use stronger distortion than Natural");
        require(realismWater.waveStrength() == 1.0f && realismWater.displacementStrength() == 0.55f
                        && realismWater.refractionStrength() == 0.55f && realismWater.causticStrength() == 0.5f
                        && realismWater.skyReflectionStrength() > 0.85f && realismWater.skyReflectionStrength() < 1.0f
                        && realismWater.transmission() > 0.30f && realismWater.transmission() < 0.38f,
                "Natural should retain underwater detail with a slightly stronger biome tint");
        require(!realismWater.preservesPreReflectionAppearance(),
                "Realism must not opt into the pre-reflection baseline");
        require(realismWater.refractionStrength() > 0.0f
                        && realismWater.reflectionBodyStrength() > 0.0f
                        && realismWater.causticStrength() > 0.0f
                        && realismWater.transmission() > 0.0f
                        && realismWater.opticalDepth() > 0.0f
                        && !realismWater.absorption().equals(LinearColor.BLACK),
                "Realism water must enable the complete L8 optical model");

        // 4. PAINTERLY target values
        CelestialLightingProfile painterly = VisualStyleProfiles.profile(VisualStyle.PAINTERLY).celestialLighting();
        AtmosphereProfile painterlyAtmo = VisualStyleProfiles.profile(VisualStyle.PAINTERLY).atmosphere();
        WaterStyleProfile painterlyWater = VisualStyleProfiles.profile(VisualStyle.PAINTERLY).water();
        require(painterly.normalSunColor().equals(new LinearColor(1.00f, 0.73f, 0.38f)), "Painterly sun mismatch");
        require(painterly.horizonSunColor().equals(new LinearColor(1.00f, 0.38f, 0.42f)), "Painterly horizon sun mismatch");
        require(Math.abs(painterly.sunTransitionMinAltitude() - 0.040f) < EPSILON, "Painterly sun min altitude mismatch");
        require(Math.abs(painterly.sunTransitionMaxAltitude() - 0.65f) < EPSILON, "Painterly sun max altitude mismatch");
        require(Math.abs(painterly.sunIntensityScale() - 2.20f) < EPSILON, "Painterly sun intensity scale mismatch");
        require(painterly.moonColor().equals(new LinearColor(0.82f, 0.72f, 1.00f)), "Painterly moon color mismatch");
        require(Math.abs(painterly.moonIntensityScale() - 0.15f) < EPSILON, "Painterly moon intensity scale mismatch");
        require(Math.abs(painterly.skyIntensityScale() - 1.20f) < EPSILON, "Painterly sky intensity scale mismatch");
        require(Math.abs(painterly.ambientIntensityScale() - 1.38f) < EPSILON, "Painterly ambient intensity scale mismatch");
        require(!painterlyAtmo.isVanillaIdentity(), "Painterly atmosphere must not be vanilla identity");
        require(Math.abs(painterlyAtmo.dayAtmosphereWeight() - 0.66f) < EPSILON, "Painterly day atmosphere weight mismatch");
        require(close(painterlyWater.displacementStrength(), 0.45f)
                        && painterlyWater.waveStrength() == 0.72f,
                "Painterly water displacement and distortion mismatch");
        require(!painterlyWater.isVanillaIdentity(), "Painterly water must not be vanilla identity");
        require(painterlyWater.roughness() == 0.045f, "Painterly water roughness mismatch");

        // 5. TWILIGHT target values
        CelestialLightingProfile twilight = VisualStyleProfiles.profile(VisualStyle.TWILIGHT).celestialLighting();
        AtmosphereProfile twilightAtmo = VisualStyleProfiles.profile(VisualStyle.TWILIGHT).atmosphere();
        WaterStyleProfile twilightWater = VisualStyleProfiles.profile(VisualStyle.TWILIGHT).water();
        require(twilight.normalSunColor().equals(new LinearColor(1.00f, 0.96f, 0.91f)), "Overcast sun mismatch");
        require(twilight.horizonSunColor().equals(new LinearColor(1.00f, 0.82f, 0.72f)), "Overcast horizon sun mismatch");
        require(Math.abs(twilight.sunTransitionMinAltitude() - 0.025f) < EPSILON, "Overcast sun min altitude mismatch");
        require(Math.abs(twilight.sunTransitionMaxAltitude() - 0.46f) < EPSILON, "Overcast sun max altitude mismatch");
        require(Math.abs(twilight.sunIntensityScale() - 0.78f) < EPSILON, "Overcast sun intensity scale mismatch");
        require(twilight.moonColor().equals(new LinearColor(0.82f, 0.88f, 0.96f)), "Overcast moon color mismatch");
        require(Math.abs(twilight.moonIntensityScale() - 0.09f) < EPSILON, "Overcast moon intensity scale mismatch");
        require(Math.abs(twilight.skyIntensityScale() - 1.31f) < EPSILON, "Overcast sky intensity scale mismatch");
        require(Math.abs(twilight.ambientIntensityScale() - 1.47f) < EPSILON, "Overcast ambient intensity scale mismatch");
        require(!twilightAtmo.isVanillaIdentity(), "Twilight atmosphere must not be vanilla identity");
        require(Math.abs(twilightAtmo.fogDistanceStartRatio() - 0.25f) < EPSILON, "Overcast fog distance start ratio mismatch");
        require(Math.abs(twilightAtmo.dayAtmosphereWeight() - 0.96f) < EPSILON, "Overcast day atmosphere weight mismatch");
        require(twilightAtmo.dayAtmosphereTint().equals(new LinearColor(1.00f, 0.996f, 0.98f)),
                "Overcast atmosphere must use a pale neutral tint");
        require(close(twilightWater.causticStrength(), 0.24f) && close(twilightWater.displacementStrength(), 0.25f),
                "Twilight water caustics/displacement mismatch");
        require(!twilightWater.isVanillaIdentity(), "Twilight water must not be vanilla identity");
        require(twilightWater.roughness() == 0.055f, "Overcast water roughness mismatch");
        require(twilightWater.waveStrength() == 0.48f,
                "Overcast water distortion must remain subdued");
    }

    private static void testProfileValidation() {
        LinearColor sun = new LinearColor(1.00f, 0.93f, 0.78f);
        LinearColor moon = new LinearColor(0.50f, 0.62f, 0.90f);
        AtmosphereProfile atmo = new AtmosphereProfile(0.75f, 0.28f, 0.12f, 0.15f, 0.15f, 0.10f);

        // LinearColor validation
        expectIllegalArgument(() -> new LinearColor(Float.NaN, 1.0f, 1.0f));
        expectIllegalArgument(() -> new LinearColor(1.0f, Float.POSITIVE_INFINITY, 1.0f));
        expectIllegalArgument(() -> new LinearColor(1.0f, 1.0f, -0.01f));
        expectIllegalArgument(() -> sun.scale(-0.5f));
        expectIllegalArgument(() -> sun.scale(Float.NaN));
        expectNullPointer(() -> LinearColor.lerp(null, moon, 0.5f));
        expectNullPointer(() -> LinearColor.lerp(sun, null, 0.5f));
        expectIllegalArgument(() -> LinearColor.lerp(sun, moon, Float.NaN));

        // LinearColor sRGB conversions
        expectIllegalArgument(() -> LinearColor.fromSrgb(Float.NaN, 0.5f, 0.5f));
        expectIllegalArgument(() -> LinearColor.fromSrgb(0.5f, Float.POSITIVE_INFINITY, 0.5f));
        LinearColor black = LinearColor.fromSrgb(0.0f, 0.0f, 0.0f);
        require(black.red() == 0.0f && black.green() == 0.0f && black.blue() == 0.0f, "Black sRGB to linear mismatch");
        require(black.toSrgbRed() == 0.0f && black.toSrgbGreen() == 0.0f && black.toSrgbBlue() == 0.0f, "Black linear to sRGB mismatch");
        LinearColor white = LinearColor.fromSrgb(1.0f, 1.0f, 1.0f);
        require(Math.abs(white.red() - 1.0f) < EPSILON, "White sRGB to linear mismatch");
        require(Math.abs(white.toSrgbRed() - 1.0f) < EPSILON, "White linear to sRGB mismatch");

        // AtmosphereProfile validation
        expectIllegalArgument(() -> new AtmosphereProfile(0.0f, 0.28f, 0.12f, 0.15f, 0.15f, 0.10f));
        expectIllegalArgument(() -> new AtmosphereProfile(-0.1f, 0.28f, 0.12f, 0.15f, 0.15f, 0.10f));
        expectIllegalArgument(() -> new AtmosphereProfile(1.5f, 0.28f, 0.12f, 0.15f, 0.15f, 0.10f));
        expectIllegalArgument(() -> new AtmosphereProfile(Float.NaN, 0.28f, 0.12f, 0.15f, 0.15f, 0.10f));
        expectIllegalArgument(() -> new AtmosphereProfile(0.75f, -0.01f, 0.12f, 0.15f, 0.15f, 0.10f));
        expectIllegalArgument(() -> new AtmosphereProfile(0.75f, 1.05f, 0.12f, 0.15f, 0.15f, 0.10f));
        expectIllegalArgument(() -> new AtmosphereProfile(0.75f, 0.28f, -0.1f, 0.15f, 0.15f, 0.10f));
        expectIllegalArgument(() -> new AtmosphereProfile(0.75f, 0.28f, 1.1f, 0.15f, 0.15f, 0.10f));
        expectIllegalArgument(() -> new AtmosphereProfile(0.75f, 0.28f, 0.12f, -0.1f, 0.15f, 0.10f));
        expectIllegalArgument(() -> new AtmosphereProfile(0.75f, 0.28f, 0.12f, 1.1f, 0.15f, 0.10f));
        expectIllegalArgument(() -> new AtmosphereProfile(0.75f, 0.28f, 0.12f, 0.15f, -0.1f, 0.10f));
        expectIllegalArgument(() -> new AtmosphereProfile(0.75f, 0.28f, 0.12f, 0.15f, 1.1f, 0.10f));
        expectIllegalArgument(() -> new AtmosphereProfile(0.75f, 0.28f, 0.12f, 0.15f, 0.15f, 0.10f, -0.1f, LinearColor.WHITE));
        expectIllegalArgument(() -> new AtmosphereProfile(0.75f, 0.28f, 0.12f, 0.15f, 0.15f, 0.10f, 1.1f, LinearColor.WHITE));
        expectNullPointer(() -> new AtmosphereProfile(0.75f, 0.28f, 0.12f, 0.15f, 0.15f, 0.10f, 0.2f, null));

        // CelestialLightingProfile validation
        expectNullPointer(() -> new CelestialLightingProfile(
                null, sun, 0.015f, 0.16f, 1.65f, moon, 0.13f, 0.18f, 0.82f
        ));
        expectNullPointer(() -> new CelestialLightingProfile(
                sun, null, 0.015f, 0.16f, 1.65f, moon, 0.13f, 0.18f, 0.82f
        ));
        expectNullPointer(() -> new CelestialLightingProfile(
                sun, sun, 0.015f, 0.16f, 1.65f, null, 0.13f, 0.18f, 0.82f
        ));
        expectNullPointer(() -> new CelestialLightingProfile(
                sun, sun, 0.015f, 0.16f, 1.65f, moon, 0.13f, 0.18f, 0.82f,
                null, sun, sun, 1.0f, sun, sun, 1.0f
        ));
        expectIllegalArgument(() -> new CelestialLightingProfile(
                sun, sun, 0.015f, 0.16f, 1.65f, moon, 0.13f, 0.18f, 0.82f,
                sun, sun, sun, -0.1f, sun, sun, 1.0f
        ));
        expectIllegalArgument(() -> new CelestialLightingProfile(
                sun, sun, 0.015f, 0.16f, 1.65f, moon, 0.13f, 0.18f, 0.82f,
                sun, sun, sun, 1.0f, sun, sun, -0.1f
        ));

        // Altitude interval bounds and ordering
        expectIllegalArgument(() -> new CelestialLightingProfile(
                sun, sun, -0.01f, 0.16f, 1.65f, moon, 0.13f, 0.18f, 0.82f
        ));
        expectIllegalArgument(() -> new CelestialLightingProfile(
                sun, sun, 0.20f, 0.10f, 1.65f, moon, 0.13f, 0.18f, 0.82f
        ));
        expectIllegalArgument(() -> new CelestialLightingProfile(
                sun, sun, Float.NaN, 0.16f, 1.65f, moon, 0.13f, 0.18f, 0.82f
        ));
        expectIllegalArgument(() -> new CelestialLightingProfile(
                sun, sun, 0.015f, Float.POSITIVE_INFINITY, 1.65f, moon, 0.13f, 0.18f, 0.82f
        ));

        // Intensity and response validation
        expectIllegalArgument(() -> new CelestialLightingProfile(
                sun, sun, 0.015f, 0.16f, -0.5f, moon, 0.13f, 0.18f, 0.82f
        ));
        expectIllegalArgument(() -> new CelestialLightingProfile(
                sun, sun, 0.015f, 0.16f, 1.65f, moon, -0.01f, 0.18f, 0.82f
        ));
        expectIllegalArgument(() -> new CelestialLightingProfile(
                sun, sun, 0.015f, 0.16f, 1.65f, moon, 0.13f, -0.01f, 0.82f
        ));
        expectIllegalArgument(() -> new CelestialLightingProfile(
                sun, sun, 0.015f, 0.16f, 1.65f, moon, 0.13f, 1.05f, 0.82f
        ));
        expectIllegalArgument(() -> new CelestialLightingProfile(
                sun, sun, 0.015f, 0.16f, 1.65f, moon, 0.13f, 0.18f, -0.1f
        ));

        // VisualStyleProfile validation
        CelestialLightingProfile cel = VisualStyleProfiles.profile(VisualStyle.VANILLA).celestialLighting();
        WaterStyleProfile water = VisualStyleProfiles.profile(VisualStyle.VANILLA).water();
        expectNullPointer(() -> new VisualStyleProfile(null, atmo, water));
        expectNullPointer(() -> new VisualStyleProfile(cel, null, water));
        expectNullPointer(() -> new VisualStyleProfile(cel, atmo, null));
        require(new VisualStyleProfile(cel, atmo, water).giDiffuseStrength()
                        == VisualStyleProfile.DEFAULT_EFFECT_STRENGTH
                        && new VisualStyleProfile(cel, atmo, water).thinSssStrength()
                        == VisualStyleProfile.DEFAULT_EFFECT_STRENGTH,
                "legacy three-parameter profiles use neutral effect strength defaults");
        VisualStyleProfile zeroEffects = new VisualStyleProfile(cel, atmo, water, 0.0f, 0.0f);
        require(zeroEffects.giDiffuseStrength() == 0.0f && zeroEffects.thinSssStrength() == 0.0f,
                "zero effect strengths are valid bounded artistic overrides");
        expectIllegalArgument(() -> new VisualStyleProfile(cel, atmo, water, Float.NaN, 1.0f));
        expectIllegalArgument(() -> new VisualStyleProfile(cel, atmo, water, 1.0f, Float.POSITIVE_INFINITY));
        expectIllegalArgument(() -> new VisualStyleProfile(cel, atmo, water,
                VisualStyleProfile.MAX_EFFECT_STRENGTH + 0.01f, 1.0f));
        require(Math.abs(new VisualStyleProfile(cel, atmo, water).localGodRayStrength()
                        - VisualStyleProfile.DEFAULT_LOCAL_GOD_RAY_STRENGTH) < 1.0e-6f,
                "Legacy profiles must default localGodRayStrength to 1.0");
        require(Math.abs(new VisualStyleProfile(cel, atmo, water).withLocalGodRayStrength(0.45f)
                        .localGodRayStrength() - 0.45f) < 1.0e-6f,
                "withLocalGodRayStrength must update local ray multiplier");
        expectIllegalArgument(() -> new VisualStyleProfile(cel, atmo, water, 1.0f, 1.0f,
                VisualStyleProfile.DEFAULT_BLOCKLIGHT_COLOR, 1.0f, 1.0f, 1.0f, 1.0f,
                CloudStyleProfile.IDENTITY, -0.05f));
        expectIllegalArgument(() -> new VisualStyleProfile(cel, atmo, water, 1.0f, 1.0f,
                VisualStyleProfile.DEFAULT_BLOCKLIGHT_COLOR, 1.0f, 1.0f, 1.0f, 1.0f,
                CloudStyleProfile.IDENTITY, VisualStyleProfile.MAX_LOCAL_GOD_RAY_STRENGTH + 0.05f));

        // WaterStyleProfile validation
        expectIllegalArgument(() -> new WaterStyleProfile(
                true, false, 0.0f, -0.01f, 0.0f, 0.0f, 0.0f, 0.0f, 0.075f,
                0.0f, 0.0f, LinearColor.BLACK));
        expectIllegalArgument(() -> new WaterStyleProfile(
                true, false, 0.0f, 1.01f, 0.0f, 0.0f, 0.0f, 0.0f, 0.075f,
                0.0f, 0.0f, LinearColor.BLACK));
        require(close(new WaterStyleProfile(
                true, false, 0.25f, 0.42f, 0.0f, 0.0f, 0.0f, 0.0f, 0.075f,
                0.0f, 0.0f, LinearColor.BLACK).displacementStrength(), 0.42f), "Displacement strength must be preserved");
        WaterStyleProfile disabledSanitized = WaterStyleProfile.sanitized(
                false, true, 0.20f, 0.50f, 0.80f, 0.40f, 0.30f, 0.60f, 0.055f,
                0.35f, 1.0f, new LinearColor(0.2f, 0.1f, 0.05f), 1.0f, 1.0f, 0.8f);
        require(!disabledSanitized.enhanced() && !disabledSanitized.preservesPreReflectionAppearance()
                        && disabledSanitized.displacementStrength() == 0.0f
                        && disabledSanitized.causticStrength() == 0.0f
                        && disabledSanitized.skyReflectionStrength() == 0.0f
                        && close(disabledSanitized.waveStrength(), 0.20f),
                "Disabled WaterStyleProfile.sanitized must zero out optical fields while retaining waveStrength");
        expectIllegalArgument(() -> new WaterStyleProfile(
                true, false, Float.NaN, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.075f,
                0.0f, 0.0f, LinearColor.BLACK));
        expectIllegalArgument(() -> new WaterStyleProfile(
                true, false, 0.0f, 0.0f, 1.1f, 0.0f, 0.0f, 0.0f, 0.075f,
                0.0f, 0.0f, LinearColor.BLACK));
        expectIllegalArgument(() -> new WaterStyleProfile(
                true, false, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.075f,
                0.0f, -0.1f, LinearColor.BLACK));
        expectNullPointer(() -> new WaterStyleProfile(
                true, false, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.075f,
                0.0f, 0.0f, null));
        expectIllegalArgument(() -> new WaterStyleProfile(
                false, false, 0.0f, 0.0f, 0.1f, 0.0f, 0.0f, 0.0f, 0.075f,
                0.0f, 0.0f, LinearColor.BLACK));
        expectIllegalArgument(() -> new WaterStyleProfile(
                false, true, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.075f,
                0.0f, 0.0f, LinearColor.BLACK));
    }

    private static void testRendererConfigDefaults() {
        RendererConfig defaults = RendererConfig.defaults();
        require(RendererConfig.SCHEMA_VERSION == 6, "SCHEMA_VERSION must be 6");
        require(!defaults.improvedLighting(), "improvedLighting default must be false");
        require(defaults.lightingPreset() == LightingPreset.BALANCED, "lightingPreset default must be BALANCED");
        require(!defaults.frameInterpolation(), "frameInterpolation default must be false");
        require(!defaults.voxelDebugChecksum(), "voxelDebugChecksum default must be false");
        require(defaults.visualStyle() == VisualStyle.VANILLA, "visualStyle default must be VANILLA");
        require(defaults.globalIllumination() == GlobalIlluminationMode.OFF,
                "globalIllumination default must be OFF");
        require(!defaults.celestialGodRays(), "celestialGodRays default must be false");

        expectNullPointer(() -> new RendererConfig(
                false, null, false, false, VisualStyle.VANILLA, GlobalIlluminationMode.OFF, false
        ));
        expectNullPointer(() -> new RendererConfig(
                false, LightingPreset.BALANCED, false, false, null, GlobalIlluminationMode.OFF, false
        ));
        expectNullPointer(() -> new RendererConfig(
                false, LightingPreset.BALANCED, false, false, VisualStyle.VANILLA, null, false
        ));

        RendererConfig withStyle = defaults.withVisualStyle(VisualStyle.NATURAL);
        require(withStyle.visualStyle() == VisualStyle.NATURAL, "withVisualStyle failed to update style");
        require(!withStyle.improvedLighting() && withStyle.lightingPreset() == LightingPreset.BALANCED,
                "withVisualStyle mutated other fields");

        RendererConfig withLight = withStyle.withImprovedLighting(true);
        require(withLight.improvedLighting() && withLight.visualStyle() == VisualStyle.NATURAL,
                "withImprovedLighting lost visualStyle");

        RendererConfig withGi = withLight.withGlobalIllumination(GlobalIlluminationMode.DYNAMIC);
        require(withGi.globalIllumination() == GlobalIlluminationMode.DYNAMIC
                        && withGi.improvedLighting()
                        && withGi.visualStyle() == VisualStyle.NATURAL,
                "withGlobalIllumination lost another renderer axis");
        require("dynamic".equals(GlobalIlluminationMode.DYNAMIC.persistentName()),
                "dynamic GI persistent name changed");
    }

    private static void testLiveRuntimeSwitching() {
        TemporalResetEvents.consume(); // clear any pending resets
        VisualStyleRuntime.initialize(VisualStyle.VANILLA);
        require(VisualStyleRuntime.activeStyle() == VisualStyle.VANILLA, "Startup style must be VANILLA");
        require(VisualStyleRuntime.activeProfile().equals(VisualStyleProfiles.profile(VisualStyle.VANILLA)),
                "Startup profile must be VANILLA profile");
        require(TemporalResetEvents.consume().isEmpty(), "Startup initialization must NOT emit a temporal reset");

        // Re-selecting the same style must be a no-op
        boolean changedSame = VisualStyleRuntime.setStyle(VisualStyle.VANILLA);
        require(!changedSame, "setStyle with same style must return false");
        require(TemporalResetEvents.consume().isEmpty(), "Selecting active style must NOT emit a temporal reset");

        // Live switch: VANILLA -> NATURAL
        boolean changedNatural = VisualStyleRuntime.setStyle(VisualStyle.NATURAL);
        require(changedNatural, "setStyle to NATURAL must return true");
        require(VisualStyleRuntime.activeStyle() == VisualStyle.NATURAL, "Active style must be NATURAL");
        require(VisualStyleRuntime.activeProfile().equals(VisualStyleProfiles.profile(VisualStyle.NATURAL)),
                "Active profile must be NATURAL profile");
        require(VisualStyleRuntime.activeWater().equals(VisualStyleProfiles.profile(VisualStyle.NATURAL).water()),
                "Live Natural water profile was not selected");
        Set<FrameState.HistoryResetReason> resets = TemporalResetEvents.consume();
        require(resets.equals(Set.of(FrameState.HistoryResetReason.VISUAL_STYLE_CHANGE)),
                "Style change must emit VISUAL_STYLE_CHANGE");
        require(TemporalResetEvents.consume().isEmpty(), "Reset event must be one-shot and consumed");

        // Selecting NATURAL again -> no reset
        boolean reselectNatural = VisualStyleRuntime.setStyle(VisualStyle.NATURAL);
        require(!reselectNatural, "Reselecting NATURAL must return false");
        require(TemporalResetEvents.consume().isEmpty(), "Reselecting NATURAL must not emit a reset");

        // Live switch: NATURAL -> REALISM
        boolean changedRealism = VisualStyleRuntime.setStyle(VisualStyle.REALISM);
        require(changedRealism, "setStyle to REALISM must return true");
        require(VisualStyleRuntime.activeStyle() == VisualStyle.REALISM, "Active style must be REALISM");
        require(VisualStyleRuntime.activeProfile().equals(VisualStyleProfiles.profile(VisualStyle.REALISM)),
                "Active profile must be REALISM profile");
        require(VisualStyleRuntime.activeWater().equals(VisualStyleProfiles.profile(VisualStyle.REALISM).water()),
                "Live Realism water profile was not selected");
        require(TemporalResetEvents.consume().equals(Set.of(FrameState.HistoryResetReason.VISUAL_STYLE_CHANGE)),
                "Switch to REALISM must emit VISUAL_STYLE_CHANGE");
        require(TemporalResetEvents.consume().isEmpty(), "Reset event must be consumed");

        // Live switch: REALISM -> PAINTERLY
        boolean changedPainterly = VisualStyleRuntime.setStyle(VisualStyle.PAINTERLY);
        require(changedPainterly, "setStyle to PAINTERLY must return true");
        require(VisualStyleRuntime.activeStyle() == VisualStyle.PAINTERLY, "Active style must be PAINTERLY");
        require(VisualStyleRuntime.activeProfile().equals(VisualStyleProfiles.profile(VisualStyle.PAINTERLY)),
                "Active profile must be PAINTERLY profile");
        require(VisualStyleRuntime.activeWater().equals(VisualStyleProfiles.profile(VisualStyle.PAINTERLY).water()),
                "Live Painterly water profile was not selected");
        require(TemporalResetEvents.consume().equals(Set.of(FrameState.HistoryResetReason.VISUAL_STYLE_CHANGE)),
                "Switch to PAINTERLY must emit VISUAL_STYLE_CHANGE");
        require(TemporalResetEvents.consume().isEmpty(), "Reset event must be consumed");

        // Live switch: PAINTERLY -> TWILIGHT
        boolean changedTwilight = VisualStyleRuntime.setStyle(VisualStyle.TWILIGHT);
        require(changedTwilight, "setStyle to TWILIGHT must return true");
        require(VisualStyleRuntime.activeStyle() == VisualStyle.TWILIGHT, "Active style must be TWILIGHT");
        require(VisualStyleRuntime.activeProfile().equals(VisualStyleProfiles.profile(VisualStyle.TWILIGHT)),
                "Active profile must be TWILIGHT profile");
        require(VisualStyleRuntime.activeWater().equals(VisualStyleProfiles.profile(VisualStyle.TWILIGHT).water()),
                "Live Twilight water profile was not selected");
        require(TemporalResetEvents.consume().equals(Set.of(FrameState.HistoryResetReason.VISUAL_STYLE_CHANGE)),
                "Switch to TWILIGHT must emit VISUAL_STYLE_CHANGE");
        require(TemporalResetEvents.consume().isEmpty(), "Reset event must be consumed");

        // Reset to default for tests
        VisualStyleRuntime.resetForTests();
        require(VisualStyleRuntime.activeStyle() == VisualStyle.VANILLA, "resetForTests must restore VANILLA");
    }

    private static void testTemporalResetSignalSafety() {
        EnumSet<FrameState.HistoryResetReason> allReasons = EnumSet.allOf(FrameState.HistoryResetReason.class);
        require(allReasons.contains(FrameState.HistoryResetReason.VISUAL_STYLE_CHANGE),
                "HistoryResetReason must contain VISUAL_STYLE_CHANGE");
        require(allReasons.size() <= 64, "HistoryResetReason count must fit in a 64-bit mask");

        TemporalResetEvents.consume();
        TemporalResetEvents.signal(FrameState.HistoryResetReason.VISUAL_STYLE_CHANGE);
        Set<FrameState.HistoryResetReason> consumed = TemporalResetEvents.consume();
        require(consumed.contains(FrameState.HistoryResetReason.VISUAL_STYLE_CHANGE),
                "Signaled VISUAL_STYLE_CHANGE was not consumed");
        require(TemporalResetEvents.consume().isEmpty(), "Pending reset mask must be 0 after consume");
    }

    /**
     * Section 15: Automated Vanilla regression oracle.
     * Independently computes the pre-STYLE-1 legacy celestial values and tests across 720 combinations.
     */
    private static void testVanillaRegressionOracle() {
        float[] sunAngles = {
                0.0f,                     // high noon
                (float) (Math.PI * 0.25), // moderate altitude
                (float) (Math.PI * 0.45), // low sun
                (float) (Math.PI * 0.49), // near horizon
                (float) (Math.PI * 0.55), // moon side
                (float) Math.PI           // high moon
        };
        float[] moonPhases = {0.0f, 0.25f, 0.5f, 0.75f, 1.0f};
        float[] rains = {0.0f, 0.5f, 1.0f};
        float[] thunders = {0.0f, 1.0f};
        EnvironmentDescriptor.Medium[] media = EnvironmentDescriptor.Medium.values();

        float skyRed = 0.65f, skyGreen = 0.75f, skyBlue = 0.90f, skyFactor = 0.85f;
        float ambientRed = 0.05f, ambientGreen = 0.06f, ambientBlue = 0.08f;

        CelestialLightingProfile vanillaProfile = VisualStyleProfiles.profile(VisualStyle.VANILLA).celestialLighting();

        for (float sunAngle : sunAngles) {
            for (float moonPhase : moonPhases) {
                for (float rain : rains) {
                    for (float thunder : thunders) {
                        for (EnvironmentDescriptor.Medium medium : media) {
                            // 1. Production output with VANILLA profile
                            EnvironmentDescriptor actual = EnvironmentDescriptor.celestial(
                                    medium, sunAngle, skyRed, skyGreen, skyBlue, skyFactor,
                                    ambientRed, ambientGreen, ambientBlue, rain, thunder, moonPhase,
                                    vanillaProfile
                            );

                            // Also test default overload (which defaults to Vanilla)
                            EnvironmentDescriptor defaultActual = EnvironmentDescriptor.celestial(
                                    medium, sunAngle, skyRed, skyGreen, skyBlue, skyFactor,
                                    ambientRed, ambientGreen, ambientBlue, rain, thunder, moonPhase
                            );
                            requireDescriptorsEqual(actual, defaultActual, "Default celestial overload did not match Vanilla profile");

                            // 2. Independently encoded legacy reference formula
                            LegacyReference expected = computeLegacyReference(
                                    medium, sunAngle, skyRed, skyGreen, skyBlue, skyFactor,
                                    ambientRed, ambientGreen, ambientBlue, rain, thunder, moonPhase
                            );

                            // 3. Strict assertions
                            require(Math.abs(actual.toLightX() - expected.toLightX) < EPSILON, "toLightX drift");
                            require(Math.abs(actual.toLightY() - expected.toLightY) < EPSILON, "toLightY drift");
                            require(actual.toLightZ() == 0.0f, "toLightZ must be 0");
                            require(Math.abs(actual.directionalRed() - expected.directionalRed) < EPSILON, "directionalRed drift");
                            require(Math.abs(actual.directionalGreen() - expected.directionalGreen) < EPSILON, "directionalGreen drift");
                            require(Math.abs(actual.directionalBlue() - expected.directionalBlue) < EPSILON, "directionalBlue drift");
                            require(Math.abs(actual.skyRed() - expected.skyRed) < EPSILON, "skyRed drift");
                            require(Math.abs(actual.skyGreen() - expected.skyGreen) < EPSILON, "skyGreen drift");
                            require(Math.abs(actual.skyBlue() - expected.skyBlue) < EPSILON, "skyBlue drift");
                            require(Math.abs(actual.ambientRed() - expected.ambientRed) < EPSILON, "ambientRed drift");
                            require(Math.abs(actual.ambientGreen() - expected.ambientGreen) < EPSILON, "ambientGreen drift");
                            require(Math.abs(actual.ambientBlue() - expected.ambientBlue) < EPSILON, "ambientBlue drift");
                            require(actual.moon() == expected.moon, "moon flag mismatch");
                            require(actual.sunShadowEligible() == expected.sunShadowEligible, "sunShadowEligible mismatch");
                        }
                    }
                }
            }
        }
    }

    private static record LegacyReference(
            float toLightX, float toLightY,
            float directionalRed, float directionalGreen, float directionalBlue,
            float skyRed, float skyGreen, float skyBlue,
            float ambientRed, float ambientGreen, float ambientBlue,
            boolean moon, boolean sunShadowEligible
    ) {
    }

    private static LegacyReference computeLegacyReference(
            final EnvironmentDescriptor.Medium medium,
            final float sunAngle,
            final float skyRed,
            final float skyGreen,
            final float skyBlue,
            final float skyFactor,
            final float ambientRed,
            final float ambientGreen,
            final float ambientBlue,
            final float rain,
            final float thunder,
            final float moonPhaseBrightness
    ) {
        float sunX = (float) -Math.sin(sunAngle);
        float sunY = (float) Math.cos(sunAngle);
        boolean moon = sunY < 0.0f;
        float toLightX = moon ? -sunX : sunX;
        float toLightY = moon ? -sunY : sunY;
        float altitude = Math.max(toLightY, 0.0f);

        float t = Math.clamp((altitude - 0.015f) / (0.16f - 0.015f), 0.0f, 1.0f);
        float horizon = t * t * (3.0f - 2.0f * t);

        float weatherTransmission = Math.max(0.08f, 1.0f - rain * 0.72f - thunder * 0.20f);
        float mediumTransmission = switch (medium) {
            case WATER -> 0.55f;
            case LAVA -> 0.0f;
            case POWDER_SNOW -> 0.22f;
            case AIR -> 1.0f;
        };
        float directionalScale = moon
                ? 0.13f * (0.18f + 0.82f * moonPhaseBrightness) * horizon
                : 1.65f * horizon;
        directionalScale *= weatherTransmission * mediumTransmission;

        float directionalRed = directionalScale * (moon ? 0.50f : 1.00f);
        float directionalGreen = directionalScale * (moon ? 0.62f : 0.93f);
        float directionalBlue = directionalScale * (moon ? 0.90f : 0.78f);

        float diffuseWeather = 1.0f - thunder * 0.45f;
        float diffuseToIrradiance = (float) Math.PI;
        float skyScale = 0.46f * (float) Math.sqrt(skyFactor) * diffuseWeather
                * Math.max(mediumTransmission, 0.12f);

        return new LegacyReference(
                toLightX, toLightY,
                directionalRed, directionalGreen, directionalBlue,
                skyRed * skyScale, skyGreen * skyScale, skyBlue * skyScale,
                ambientRed * diffuseToIrradiance, ambientGreen * diffuseToIrradiance, ambientBlue * diffuseToIrradiance,
                moon, altitude > 0.035f && directionalScale > 0.001f
        );
    }

    /**
     * Section 16.1: High Sun color assertions.
     */
    private static void testHighSunColors() {
        CelestialLightingProfile natural = VisualStyleProfiles.profile(VisualStyle.NATURAL).celestialLighting();
        CelestialLightingProfile realism = VisualStyleProfiles.profile(VisualStyle.REALISM).celestialLighting();

        LinearColor naturalHigh = natural.evaluateSunColor(0.8f);
        LinearColor realismHigh = realism.evaluateSunColor(0.8f);

        require(Math.abs(naturalHigh.red() - 1.00f) < EPSILON
                        && Math.abs(naturalHigh.green() - 0.98f) < EPSILON
                        && Math.abs(naturalHigh.blue() - 0.92f) < EPSILON,
                "Natural high sun mismatch");

        require(Math.abs(realismHigh.red() - 1.00f) < EPSILON
                        && Math.abs(realismHigh.green() - 0.995f) < EPSILON
                        && Math.abs(realismHigh.blue() - 0.97f) < EPSILON,
                "Realism high sun mismatch");

        require(Float.isFinite(naturalHigh.red()) && naturalHigh.red() >= 0.0f, "Natural sun color must be finite non-negative");
        require(Float.isFinite(realismHigh.red()) && realismHigh.red() >= 0.0f, "Realism sun color must be finite non-negative");
    }

    /**
     * Section 16.2: Low Sun warmth assertions.
     */
    private static void testLowSunWarmth() {
        CelestialLightingProfile natural = VisualStyleProfiles.profile(VisualStyle.NATURAL).celestialLighting();
        CelestialLightingProfile realism = VisualStyleProfiles.profile(VisualStyle.REALISM).celestialLighting();

        float lowAltitude = 0.035f;
        LinearColor naturalHigh = natural.evaluateSunColor(0.8f);
        LinearColor naturalLow = natural.evaluateSunColor(lowAltitude);
        LinearColor realismHigh = realism.evaluateSunColor(0.8f);
        LinearColor realismLow = realism.evaluateSunColor(lowAltitude);

        float naturalBlueRatioHigh = naturalHigh.blue() / naturalHigh.red();
        float naturalBlueRatioLow = naturalLow.blue() / naturalLow.red();
        float naturalGreenRatioHigh = naturalHigh.green() / naturalHigh.red();
        float naturalGreenRatioLow = naturalLow.green() / naturalLow.red();

        require(naturalBlueRatioLow < naturalBlueRatioHigh, "Natural low sun must have lower blue ratio than high sun");
        require(naturalGreenRatioLow < naturalGreenRatioHigh, "Natural low sun must have lower green ratio than high sun");

        float realismBlueRatioLow = realismLow.blue() / realismLow.red();
        float realismGreenRatioLow = realismLow.green() / realismLow.red();

        require(realismBlueRatioLow < naturalBlueRatioLow, "Realism low sun must be warmer (lower blue ratio) than Natural low sun");
        require(realismGreenRatioLow < naturalGreenRatioLow, "Realism low sun must be warmer (lower green ratio) than Natural low sun");
    }

    /**
     * Section 16.3: Smooth monotonic transition.
     */
    private static void testSmoothAltitudeTransition() {
        for (VisualStyle style : new VisualStyle[]{VisualStyle.NATURAL, VisualStyle.REALISM}) {
            CelestialLightingProfile profile = VisualStyleProfiles.profile(style).celestialLighting();
            float prevBlueRatio = -1.0f;
            for (float alt = 0.0f; alt <= 0.9f; alt += 0.01f) {
                LinearColor color = profile.evaluateSunColor(alt);
                require(Float.isFinite(color.red()) && Float.isFinite(color.green()) && Float.isFinite(color.blue()),
                        "Color must be finite across altitude sweep");
                float blueRatio = color.blue() / color.red();
                if (prevBlueRatio >= 0.0f) {
                    require(blueRatio >= prevBlueRatio - 1.0e-6f,
                            style + " blue ratio must increase monotonically with altitude, got " + blueRatio + " < " + prevBlueRatio);
                }
                prevBlueRatio = blueRatio;
            }
        }
    }

    /**
     * Section 16.4: Chromaticity and energy separation.
     */
    private static void testChromaticityEnergySeparation() {
        for (VisualStyle style : VisualStyle.values()) {
            CelestialLightingProfile profile = VisualStyleProfiles.profile(style).celestialLighting();
            float targetLuminance = profile.normalSunColor().luminance();
            for (float alt = 0.0f; alt <= 1.0f; alt += 0.05f) {
                LinearColor evaluated = profile.evaluateSunColor(alt);
                float evalLuminance = evaluated.luminance();
                require(Math.abs(evalLuminance - targetLuminance) < 1.0e-4f,
                        style + " sun color luminance drifted across altitude: expected " + targetLuminance + ", got " + evalLuminance);
            }
        }
    }

    /**
     * Section 16.5: Moon color ordering.
     */
    private static void testMoonColorOrdering() {
        CelestialLightingProfile vanilla = VisualStyleProfiles.profile(VisualStyle.VANILLA).celestialLighting();
        CelestialLightingProfile natural = VisualStyleProfiles.profile(VisualStyle.NATURAL).celestialLighting();
        CelestialLightingProfile realism = VisualStyleProfiles.profile(VisualStyle.REALISM).celestialLighting();

        float vanillaBlueRatio = vanilla.moonColor().blue() / vanilla.moonColor().red();
        float naturalBlueRatio = natural.moonColor().blue() / natural.moonColor().red();
        float realismBlueRatio = realism.moonColor().blue() / realism.moonColor().red();

        require(vanillaBlueRatio > naturalBlueRatio, "Vanilla moon must be more blue-biased than Natural moon");
        require(naturalBlueRatio > realismBlueRatio, "Natural moon must be more blue-biased than Realism moon");
        require(realismBlueRatio > 1.0f && realismBlueRatio < 1.25f, "Realism moon should be subtly cool");
    }

    /**
     * Section 16.6: Moon phase responses.
     */
    private static void testMoonPhaseResponses() {
        for (VisualStyle style : VisualStyle.values()) {
            CelestialLightingProfile profile = VisualStyleProfiles.profile(style).celestialLighting();
            float scale0 = profile.evaluateMoonPhaseScale(0.0f);
            float scale25 = profile.evaluateMoonPhaseScale(0.25f);
            float scale50 = profile.evaluateMoonPhaseScale(0.50f);
            float scale75 = profile.evaluateMoonPhaseScale(0.75f);
            float scale100 = profile.evaluateMoonPhaseScale(1.0f);

            require(scale100 > scale75 && scale75 > scale50 && scale50 > scale25 && scale25 >= scale0,
                    style + " moon phase scale ordering violation");
        }

        // Specific style checks
        CelestialLightingProfile natural = VisualStyleProfiles.profile(VisualStyle.NATURAL).celestialLighting();
        require(Math.abs(natural.evaluateMoonPhaseScale(0.0f) - 0.06f) < EPSILON, "Natural moon phase 0 scale mismatch");
        require(Math.abs(natural.evaluateMoonPhaseScale(1.0f) - 1.00f) < EPSILON, "Natural moon phase 1 scale mismatch");

        CelestialLightingProfile realism = VisualStyleProfiles.profile(VisualStyle.REALISM).celestialLighting();
        require(Math.abs(realism.evaluateMoonPhaseScale(0.0f) - 0.00f) < EPSILON, "Realism moon phase 0 scale must be 0");
        require(Math.abs(realism.evaluateMoonPhaseScale(1.0f) - 1.00f) < EPSILON, "Realism moon phase 1 scale must be 1");
    }

    /**
     * Section 16.7: Night readability separation.
     */
    private static void testNightReadabilitySeparation() {
        CelestialLightingProfile realism = VisualStyleProfiles.profile(VisualStyle.REALISM).celestialLighting();
        float midnightAngle = (float) Math.PI;

        EnvironmentDescriptor fullMoon = EnvironmentDescriptor.celestial(
                EnvironmentDescriptor.Medium.AIR, midnightAngle,
                0.1f, 0.15f, 0.25f, 0.24f,
                0.04f, 0.04f, 0.04f,
                0.0f, 0.0f, 1.0f,
                realism
        );

        EnvironmentDescriptor newMoon = EnvironmentDescriptor.celestial(
                EnvironmentDescriptor.Medium.AIR, midnightAngle,
                0.1f, 0.15f, 0.25f, 0.24f,
                0.04f, 0.04f, 0.04f,
                0.0f, 0.0f, 0.0f,
                realism
        );

        // Directional radiance changes strongly
        float fullDir = fullMoon.directionalRed() + fullMoon.directionalGreen() + fullMoon.directionalBlue();
        float newDir = newMoon.directionalRed() + newMoon.directionalGreen() + newMoon.directionalBlue();
        require(fullDir > 0.05f, "Full moon must have directional radiance");
        require(newDir == 0.0f, "Realism new moon must have zero directional radiance");

        // Sky and ambient radiance remain bit-identical
        require(fullMoon.skyRed() == newMoon.skyRed(), "Sky red must remain identical between moon phases");
        require(fullMoon.skyGreen() == newMoon.skyGreen(), "Sky green must remain identical between moon phases");
        require(fullMoon.skyBlue() == newMoon.skyBlue(), "Sky blue must remain identical between moon phases");
        require(fullMoon.ambientRed() == newMoon.ambientRed(), "Ambient red must remain identical between moon phases");
        require(fullMoon.ambientGreen() == newMoon.ambientGreen(), "Ambient green must remain identical between moon phases");
        require(fullMoon.ambientBlue() == newMoon.ambientBlue(), "Ambient blue must remain identical between moon phases");
    }

    /**
     * Section 16.8 & 16.9: Weather and Medium attenuation.
     */
    private static void testWeatherAndMediumAttenuation() {
        CelestialLightingProfile profile = VisualStyleProfiles.profile(VisualStyle.NATURAL).celestialLighting();

        EnvironmentDescriptor clear = EnvironmentDescriptor.celestial(
                EnvironmentDescriptor.Medium.AIR, 0.0f, 0.5f, 0.5f, 0.5f, 1.0f,
                0.04f, 0.04f, 0.04f, 0.0f, 0.0f, 1.0f, profile
        );
        EnvironmentDescriptor storm = EnvironmentDescriptor.celestial(
                EnvironmentDescriptor.Medium.AIR, 0.0f, 0.5f, 0.5f, 0.5f, 1.0f,
                0.04f, 0.04f, 0.04f, 1.0f, 1.0f, 1.0f, profile
        );
        require(storm.directionalRed() < clear.directionalRed() * 0.15f, "Storm did not attenuate directional light");

        EnvironmentDescriptor water = EnvironmentDescriptor.celestial(
                EnvironmentDescriptor.Medium.WATER, 0.0f, 0.5f, 0.5f, 0.5f, 1.0f,
                0.04f, 0.04f, 0.04f, 0.0f, 0.0f, 1.0f, profile
        );
        require(Math.abs(water.directionalRed() - clear.directionalRed() * 0.55f) < EPSILON, "Water transmission mismatch");

        EnvironmentDescriptor lava = EnvironmentDescriptor.celestial(
                EnvironmentDescriptor.Medium.LAVA, 0.0f, 0.5f, 0.5f, 0.5f, 1.0f,
                0.04f, 0.04f, 0.04f, 0.0f, 0.0f, 1.0f, profile
        );
        require(lava.directionalRed() == 0.0f && lava.directionalGreen() == 0.0f && lava.directionalBlue() == 0.0f,
                "Lava medium must completely suppress celestial direct light");
    }

    /**
     * Section 17: Style switch integration test.
     */
    private static void testStyleRuntimeSwitchingIntegration() {
        VisualStyleRuntime.initialize(VisualStyle.VANILLA);
        EnvironmentDescriptor vanillaDesc = EnvironmentDescriptor.celestial(
                EnvironmentDescriptor.Medium.AIR, (float) (Math.PI * 0.45), 0.5f, 0.5f, 0.5f, 1.0f,
                0.04f, 0.04f, 0.04f, 0.0f, 0.0f, 1.0f,
                VisualStyleRuntime.activeProfile().celestialLighting()
        );

        VisualStyleRuntime.setStyle(VisualStyle.NATURAL);
        EnvironmentDescriptor naturalDesc = EnvironmentDescriptor.celestial(
                EnvironmentDescriptor.Medium.AIR, (float) (Math.PI * 0.45), 0.5f, 0.5f, 0.5f, 1.0f,
                0.04f, 0.04f, 0.04f, 0.0f, 0.0f, 1.0f,
                VisualStyleRuntime.activeProfile().celestialLighting()
        );

        VisualStyleRuntime.setStyle(VisualStyle.REALISM);
        EnvironmentDescriptor realismDesc = EnvironmentDescriptor.celestial(
                EnvironmentDescriptor.Medium.AIR, (float) (Math.PI * 0.45), 0.5f, 0.5f, 0.5f, 1.0f,
                0.04f, 0.04f, 0.04f, 0.0f, 0.0f, 1.0f,
                VisualStyleRuntime.activeProfile().celestialLighting()
        );

        VisualStyleRuntime.setStyle(VisualStyle.PAINTERLY);
        EnvironmentDescriptor painterlyDesc = EnvironmentDescriptor.celestial(
                EnvironmentDescriptor.Medium.AIR, (float) (Math.PI * 0.45), 0.5f, 0.5f, 0.5f, 1.0f,
                0.04f, 0.04f, 0.04f, 0.0f, 0.0f, 1.0f,
                VisualStyleRuntime.activeProfile().celestialLighting()
        );

        VisualStyleRuntime.setStyle(VisualStyle.TWILIGHT);
        EnvironmentDescriptor twilightDesc = EnvironmentDescriptor.celestial(
                EnvironmentDescriptor.Medium.AIR, (float) (Math.PI * 0.45), 0.5f, 0.5f, 0.5f, 1.0f,
                0.04f, 0.04f, 0.04f, 0.0f, 0.0f, 1.0f,
                VisualStyleRuntime.activeProfile().celestialLighting()
        );

        // Vanilla preserves legacy color at sunset (B/R == 0.78 / 1.00 = 0.78)
        require(Math.abs(vanillaDesc.directionalBlue() / vanillaDesc.directionalRed() - 0.78f) < EPSILON,
                "Vanilla low sun did not preserve 0.78 blue ratio");

        // Natural low sun is warmer (B/R < 0.78)
        float naturalBlueRatio = naturalDesc.directionalBlue() / naturalDesc.directionalRed();
        require(naturalBlueRatio < 0.78f, "Natural low sun is not warmer than Vanilla");

        // Realism low sun is warmer than Natural (B/R < Natural B/R)
        float realismBlueRatio = realismDesc.directionalBlue() / realismDesc.directionalRed();
        require(realismBlueRatio < naturalBlueRatio, "Realism low sun is not warmer than Natural");

        // Painterly has luminous ambient illumination (> Vanilla)
        require(painterlyDesc.ambientRed() > vanillaDesc.ambientRed(),
                "Painterly ambient must be more luminous than Vanilla");

        // Twilight has subdued direct lighting (< Vanilla) and diffuse skylight
        float vanillaLum = 0.2126f * vanillaDesc.directionalRed() + 0.7152f * vanillaDesc.directionalGreen() + 0.0722f * vanillaDesc.directionalBlue();
        float twilightLum = 0.2126f * twilightDesc.directionalRed() + 0.7152f * twilightDesc.directionalGreen() + 0.0722f * twilightDesc.directionalBlue();
        require(twilightLum < vanillaLum,
                "Twilight directional luminance must be lower than Vanilla");
        require(twilightDesc.ambientRed() > vanillaDesc.ambientRed(),
                "Pearl Mist ambient must lift shadows");

        // Restore default and verify bit-exact restoration
        VisualStyleRuntime.setStyle(VisualStyle.VANILLA);
        EnvironmentDescriptor restoredVanillaDesc = EnvironmentDescriptor.celestial(
                EnvironmentDescriptor.Medium.AIR, (float) (Math.PI * 0.45), 0.5f, 0.5f, 0.5f, 1.0f,
                0.04f, 0.04f, 0.04f, 0.0f, 0.0f, 1.0f,
                VisualStyleRuntime.activeProfile().celestialLighting()
        );
        requireDescriptorsEqual(vanillaDesc, restoredVanillaDesc, "Switching back to Vanilla did not restore exact descriptor");

        VisualStyleRuntime.resetForTests();
    }

    private static void requireDescriptorsEqual(
            final EnvironmentDescriptor a,
            final EnvironmentDescriptor b,
            final String message
    ) {
        if (!a.equals(b)) {
            throw new AssertionError(message + ": expected " + a + ", got " + b);
        }
    }

    private static boolean close(final float actual, final float expected) {
        return Math.abs(actual - expected) < EPSILON;
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void expectIllegalArgument(final Runnable action) {
        try {
            action.run();
            throw new AssertionError("Expected IllegalArgumentException but succeeded");
        } catch (IllegalArgumentException expected) {
            // Success
        }
    }

    private static void expectNullPointer(final Runnable action) {
        try {
            action.run();
            throw new AssertionError("Expected NullPointerException but succeeded");
        } catch (NullPointerException expected) {
            // Success
        }
    }
}
