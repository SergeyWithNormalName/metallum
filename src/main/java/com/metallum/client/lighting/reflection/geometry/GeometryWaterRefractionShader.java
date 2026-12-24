package com.metallum.client.lighting.reflection.geometry;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/** Fragment-stage scene snapshot ABI shared by water transmission and reflections. */
public final class GeometryWaterRefractionShader {
    private static final boolean TRANSMISSION_ENABLED = Boolean.parseBoolean(
            System.getProperty("metallum.geometryReflection.waterRefraction", "true"));
    private static final String WATERFALL = loadWaterfallShader();
    public static final String COLOR_SAMPLER = "metallumWaterSceneColorV1";
    public static final String DEPTH_SAMPLER = "metallumWaterSceneDepthV1";
    public static final int COLOR_SLOT = 6;
    public static final int DEPTH_SLOT = 7;

    private GeometryWaterRefractionShader() { }

    public static boolean transmissionEnabled() {
        return TRANSMISSION_ENABLED;
    }

    public static boolean isExternalSampler(String name) {
        return COLOR_SAMPLER.equals(name) || DEPTH_SAMPLER.equals(name);
    }

    public static void validateMsl(String source) {
        validate(source, COLOR_SAMPLER, COLOR_SLOT);
        validate(source, DEPTH_SAMPLER, DEPTH_SLOT);
    }

    private static void validate(String source, String name, int slot) {
        if (!source.contains(name + " [[texture(" + slot + ")]]")
                || !source.contains(name + "Smplr [[sampler(" + slot + ")]]")) {
            throw new IllegalStateException("Water refraction binding missing from fragment slot " + slot + ": " + name);
        }
    }

    public static String helpers() {
        return displacementStrengthHelper() + WATERFALL + HELPERS;
    }

    private static String loadWaterfallShader() {
        String path = "/natives/macos/shaders/MetallumTerrainWaterfall.h";
        try (var shader = GeometryWaterRefractionShader.class.getResourceAsStream(path)) {
            if (shader == null) throw new IllegalStateException("Missing shader resource " + path);
            return new String(shader.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new UncheckedIOException("Failed to read " + path, exception);
        }
    }

    private static String displacementStrengthHelper() {
        if (!transmissionEnabled()) {
            return "float metallumWaterDisplacementStrengthV1() { return 0.0; }\n";
        }
        return """
            float metallumWaterDisplacementStrengthV1() {
                return metallumEnvironment.materialContract.x == 2u && metallumWaterStyleProfileV1().enhanced > 0.5
                        ? metallumEnvironment.styleWaterOptics0.w : 0.0;
            }
            """;
    }

    static final String HELPERS = """
        // These resources are fragment-only. GI's 6/7 bindings are vertex-only.
        layout(binding = 6) uniform sampler2D metallumWaterSceneColorV1;
        layout(binding = 7) uniform sampler2D metallumWaterSceneDepthV1;

        vec3 metallumGeometryWaterSkyReflectionV2(
                vec3 worldReflectedDirection,
                vec3 fallbackEnvironment) {
            vec3 skyColor = max(
                    metallumEnvironment.skyReflectionColorAndHorizonStrength.rgb,
                    vec3(0.0));
            vec3 horizonColor = max(
                    metallumEnvironment.horizonReflectionColorAndCloudFogEnd.rgb,
                    vec3(0.0));
            float elevation = clamp(worldReflectedDirection.y, 0.0, 1.0);
            float horizonBand = 1.0 - smoothstep(0.04, 0.38, elevation);

            mat3 worldFromView = mat3(metallumVoxelShadow.worldFromView);
            vec3 worldToLight = metallumSafeNormalV1(
                    worldFromView * metallumEnvironment.directionAndFlags.xyz);
            vec2 rayHorizontal = worldReflectedDirection.xz;
            vec2 lightHorizontal = worldToLight.xz;
            float rayHorizontalLength = length(rayHorizontal);
            float lightHorizontalLength = length(lightHorizontal);
            float sunriseFacing = 0.0;
            if (rayHorizontalLength > 0.0001 && lightHorizontalLength > 0.0001) {
                float alignment = dot(
                        rayHorizontal / rayHorizontalLength,
                        lightHorizontal / lightHorizontalLength);
                sunriseFacing = smoothstep(-0.15, 0.82, alignment);
            }
            float horizonStrength = clamp(
                    metallumEnvironment.skyReflectionColorAndHorizonStrength.w,
                    0.0,
                    1.0);
            vec3 skyLobe = mix(
                    skyColor,
                    horizonColor,
                    horizonBand * sunriseFacing * horizonStrength);
            return (dot(skyLobe, skyLobe) > 0.0001) ? skyLobe : fallbackEnvironment;
        }

        float metallumWaterSceneDistanceV1(float rawDepth) {
            float denominator = rawDepth + metallumLighting.projection[2][2];
            if (rawDepth <= 0.00001 || abs(denominator) <= 0.0000001) return -1.0;
            return abs(metallumLighting.projection[3][2] / denominator);
        }

        vec3 metallumWaterSceneDeltaV1(vec3 surface, vec3 delta) {
            if ((metallumEnvironment.contract.w & 8u) != 0u) return delta;
            // UNORM cannot represent a signed contribution. Fade it uniformly.
            vec3 limit = vec3(1.0);
            for (int c = 0; c < 3; ++c) {
                if (delta[c] < 0.0) limit[c] = min(1.0, max(surface[c], 0.0) / -delta[c]);
                else if (delta[c] > 0.0 && surface[c] <= 1.0)
                    limit[c] = min(1.0, max(1.0 - surface[c], 0.0) / delta[c]);
            }
            return delta * min(limit.r, min(limit.g, limit.b));
        }

        vec4 metallumRefractWaterfallV1(vec4 surface, vec3 viewPosition, vec3 flatNormal,
                mat3 worldFromView, vec2 depthGradient) {
            float strength = metallumWaterDisplacementStrengthV1();
            if (!gl_FrontFacing || strength <= 0.0 || surface.a <= 0.025 || surface.a >= 0.995) return surface;
            vec4 flowRect = metallumEnvironment.waterFlowSpriteUv;
            if (any(lessThanEqual(flowRect.zw, flowRect.xy)) || any(lessThan(v_TexCoord, flowRect.xy))
                    || any(greaterThan(v_TexCoord, flowRect.zw))) return surface;
            float visibility = metallumWaterfallVisibilityV1(viewPosition, flatNormal);
            ivec2 size = textureSize(metallumWaterSceneColorV1, 0);
            if (visibility <= 0.0 || any(lessThanEqual(size, ivec2(1)))
                    || any(notEqual(size, textureSize(metallumWaterSceneDepthV1, 0)))) return surface;

            vec2 extent = vec2(size);
            vec2 uv = gl_FragCoord.xy / extent;
            float centerDistance = metallumWaterSceneDistanceV1(textureLod(metallumWaterSceneDepthV1, uv, 0.0).r);
            float separation = centerDistance + viewPosition.z;
            if (separation <= 0.06) return surface;
            float clearance = smoothstep(0.06, 0.65, separation);
            vec3 up = transpose(worldFromView) * vec3(0.0, 1.0, 0.0);
            vec3 relativeWorld = worldFromView * viewPosition + metallumVoxelShadow.cameraFractionAndMinTrans.xyz;
            vec2 motion = metallumWaterfallMotionV1(relativeWorld, metallumVoxelShadow.cameraBlockAndFlags.xyz,
                    up.xy * vec2(1.0, -1.0), metallumEnvironment.materialWeatherAndTime.z
                        * metallumWaterStyleProfileV1().waveSpeed, strength * clearance * visibility, extent);
            if (dot(motion, motion) < 0.04) return surface;
            vec2 targetPixel = gl_FragCoord.xy + motion;
            float border = metallumWaterfallBorderV1(targetPixel, extent);
            if (border <= 0.0) return surface;
            vec2 target = targetPixel / extent;
            vec4 taps = textureGather(metallumWaterSceneDepthV1, target, 0);
            if (any(lessThanEqual(taps, vec4(0.00001)))) return surface;
            float nearest = metallumWaterSceneDistanceV1(max(max(taps.x, taps.y), max(taps.z, taps.w)));
            float farthestPlane = metallumWaterSceneDistanceV1(
                    metallumWaterfallPlaneDepthV1(gl_FragCoord.z, depthGradient, motion));
            if (farthestPlane <= 0.0 || nearest - farthestPlane <= 0.06) return surface;
            float weight = 0.8 * (1.0 - surface.a) * border * smoothstep(0.06, 0.35, nearest - farthestPlane);
            vec3 refracted = textureLod(metallumWaterSceneColorV1, target, 0.0).rgb;
            vec3 original = textureLod(metallumWaterSceneColorV1, uv, 0.0).rgb;
            surface.rgb += metallumWaterSceneDeltaV1(surface.rgb, (refracted - original) * (weight / surface.a));
            return surface;
        }

        float metallumUnderwaterMediumFadeV1(vec3 viewPosition) {
            if (!(dot(viewPosition, viewPosition) >= 0.000001)) return 0.0;
            float aboveCamera = (mat3(metallumVoxelShadow.worldFromView) * viewPosition).y;
            float fade = smoothstep(0.0, 0.5, aboveCamera)
                    * (1.0 - smoothstep(8.0, 24.0, aboveCamera))
                    * clamp(metallumEnvironment.cascadeBlend.w, 0.0, 1.0);
            return fade >= 0.0 && fade <= 1.0 ? fade : 0.0;
        }

        // Zero-snapshot-fetch analytical underwater interface. It preserves
        // the already fogged and illuminated surface; it is not scene reflection.
        vec4 metallumUnderwaterInterfaceV1(vec4 surface, vec3 viewPosition,
                vec3 flatNormal, vec3 waveNormal, float skyVisibility) {
            // The caller restricts this to enhanced, horizontal underwater water.
            // Fade original coverage near the camera before Fresnel blending.
            float aboveCamera = (mat3(metallumVoxelShadow.worldFromView) * viewPosition).y;
            if (!(aboveCamera >= 0.0)) return surface;
            surface.a *= smoothstep(0.0, 0.5, aboveCamera);
            float mediumFade = metallumUnderwaterMediumFadeV1(viewPosition);
            if (mediumFade <= 0.0) return surface;
            float coverage = metallumUnderwaterSurfaceCoverageV1(metallumEnvironment.styleWaterOptics2.y);
            vec3 slope = waveNormal - flatNormal * dot(waveNormal, flatNormal);
            float directional = clamp(max(metallumEnvironment.directionalRadiance.r,
                    max(metallumEnvironment.directionalRadiance.g,
                        metallumEnvironment.directionalRadiance.b)), 0.0, 1.0);
            float rangeFade = 1.0 - smoothstep(24.0, 72.0, -viewPosition.z);
            float lightWeight = clamp(skyVisibility, 0.0, 1.0) * directional
                    * clamp(metallumEnvironment.styleWaterOptics1.x, 0.0, 1.0) * mediumFade * rangeFade;
            surface.rgb *= 1.0 + 0.15 * lightWeight * clamp(dot(slope,
                    metallumEnvironment.directionAndFlags.xyz) * 4.0, -1.0, 1.0);
            surface.a = mix(surface.a, coverage, mediumFade);
            return surface;
        }

        vec4 metallumWaterRefractSceneV1(vec4 surface, vec3 viewPosition,
                vec3 flatUnit, vec2 motionPixels, float skyVisibility, bool underwater) {
            float strength = metallumWaterDisplacementStrengthV1();
            ivec2 size = textureSize(metallumWaterSceneColorV1, 0);
            if (strength <= 0.0 || size.x <= 1 || size.y <= 1 || surface.a <= 0.025 || surface.a >= 0.995
                    || (underwater && dot(motionPixels, motionPixels) <= 0.000001))
                return surface;
            vec2 extent = vec2(size);
            vec2 uv = gl_FragCoord.xy / extent;
            if (any(lessThanEqual(uv, vec2(0.0))) || any(greaterThanEqual(uv, vec2(1.0))))
                return surface;
            float waterDistance = -viewPosition.z;
            if (waterDistance <= 0.05) return surface;
            float rawDepth = textureLod(metallumWaterSceneDepthV1, uv, 0.0).r;
            float sceneDistance = metallumWaterSceneDistanceV1(rawDepth);
            bool skyBackground = underwater && rawDepth == 0.0;
            MetallumWaterStyleProfileV1 profile = metallumWaterStyleProfileV1();
            bool contractActive = metallumEnvironment.materialContract.x == 2u;
            float shoreOptics = underwater ? 0.0 : contractActive ? metallumEnvironment.styleWaterOptics2.w
                    : (profile.enhanced > 0.5 && profile.preservesPreReflectionAppearance < 0.5 ? 1.0 : 0.0);
            // Clear depth above water is missing bed geometry, never transmitted sky.
            bool noBed = shoreOptics > 0.5 && rawDepth == 0.0;
            if (!skyBackground && !noBed && sceneDistance <= 0.0) return surface;
            float separation = noBed ? 16.0 : sceneDistance - waterDistance;
            if (!skyBackground && separation <= 0.01) {
                if (shoreOptics > 0.5) surface.a = 0.0;
                return surface;
            }

            // Convert view-ray separation into thickness across the local water plane.
            float depthAcrossSurface = separation * abs(dot(viewPosition, flatUnit) / waterDistance);
            float depthWeight = skyBackground ? clamp(2.0 * strength, 0.0, 1.0)
                    : clamp(2.0 * strength * depthAcrossSurface, 0.0, 1.0)
                        * smoothstep(0.02, 0.50, separation);
            vec2 offset = motionPixels * depthWeight / extent;
            vec2 refractedUv = uv + offset;
            vec2 border = min(refractedUv, 1.0 - refractedUv) * extent;
            float confidence = smoothstep(1.0, 4.0, min(border.x, border.y));
            vec3 original = textureLod(metallumWaterSceneColorV1, uv, 0.0).rgb;
            vec3 refracted = vec3(0.0);
            float validWeight = 0.0;
            if (!noBed && confidence > 0.0) {
                // Compare each bilinear texel against the water plane at its displaced
                // screen position, rather than the receiver's depth. This matters on a
                // sloping projected shoreline. Gather only valid background texels so
                // sand in front of the surface cannot leak through the filter footprint.
                vec3 destinationRay = vec3(viewPosition.xy / waterDistance
                        + 2.0 * offset / vec2(metallumLighting.projection[0][0],
                                             metallumLighting.projection[1][1]), -1.0);
                float planeDenominator = dot(flatUnit, destinationRay);
                if (abs(planeDenominator) > 0.00001) {
                    float destinationWaterDistance = dot(flatUnit, viewPosition) / planeDenominator;
                    if (destinationWaterDistance > 0.05) {
                        vec2 texelPosition = refractedUv * extent - vec2(0.5);
                        ivec2 baseTexel = ivec2(floor(texelPosition));
                        vec2 fraction = fract(texelPosition);
                        for (int y = 0; y < 2; ++y) {
                            for (int x = 0; x < 2; ++x) {
                                ivec2 texel = clamp(baseTexel + ivec2(x, y), ivec2(0), size - ivec2(1));
                                float tapDepth = texelFetch(metallumWaterSceneDepthV1, texel, 0).r;
                                float depth = metallumWaterSceneDistanceV1(tapDepth);
                                float behindSurface = underwater && tapDepth == 0.0 ? 1.0
                                        : smoothstep(0.03, 0.30, depth - destinationWaterDistance);
                                float weight = (x == 0 ? 1.0 - fraction.x : fraction.x)
                                        * (y == 0 ? 1.0 - fraction.y : fraction.y)
                                        * behindSurface;
                                refracted += texelFetch(metallumWaterSceneColorV1, texel, 0).rgb * weight;
                                validWeight += weight;
                            }
                        }
                    }
                }
            }
            confidence *= smoothstep(0.30, 0.95, validWeight);
            if (confidence > 0.0 && validWeight > 0.0) {
                refracted /= max(validWeight, 0.00001);
            } else {
                refracted = noBed ? vec3(0.0) : original;
                confidence = 1.0;
            }

            float inscatterWeight = contractActive ? metallumEnvironment.styleWaterAbsorption.w : 0.0;
            if (shoreOptics > 0.5) {
                #ifdef METALLUM_SHARED_WATER_OPTICS
                float nightSky = metallumWaterNightSkyWeightV2(skyVisibility);
                #endif
                float wetSand = 1.0 - smoothstep(0.01, 0.35, separation);
                refracted *= mix(vec3(1.0), vec3(mix(0.68, 0.78, inscatterWeight),
                        mix(0.65, 0.75, inscatterWeight), mix(0.62, 0.72, inscatterWeight)), wetSand);

                vec3 absorption = max(profile.absorption, vec3(0.04, 0.015, 0.006)) * max(profile.opticalDepth, 0.70);
                vec3 depthExtinction = exp(-absorption * min(separation, 16.0) * mix(1.40, 0.90, inscatterWeight));
                refracted *= depthExtinction;

                if (inscatterWeight > 0.001) {
                    vec3 turquoise = vec3(0.04, 0.20, 0.26);
                    float inscatter = (1.0 - exp(-min(separation, 6.0) * 0.35)) * inscatterWeight;
                    float scatterLight = max(metallumEnvironment.skyIrradiance.g, 0.20);
                    #ifdef METALLUM_SHARED_WATER_OPTICS
                    scatterLight = mix(scatterLight, min(scatterLight, metallumWaterNightSkyLumaV2()),
                            nightSky);
                    #endif
                    refracted += turquoise * inscatter * scatterLight;
                }

                #ifdef METALLUM_SHARED_WATER_OPTICS
                if (nightSky > 0.001) {
                    // In low light a longer path through water carries less background
                    // color. Preserve shallow detail and brighter submerged light sources.
                    float transmittedLuma = dot(max(refracted, vec3(0.0)), vec3(0.2126, 0.7152, 0.0722));
                    float pathWeight = 1.0 - exp(-0.17 * min(separation, 24.0));
                    float dim = nightSky * pathWeight * (1.0 - smoothstep(0.018, 0.11, transmittedLuma));
                    refracted = mix(refracted, vec3(transmittedLuma), 0.86 * dim) * (1.0 - 0.93 * dim);
                }
                #endif
            }
            // For Vanilla (0u) and Natural (1u): no artificial tinting, Beer-Lambert or wet sand darkening!
            // Natural keeps authentic vanilla water colors while enjoying gentle refraction waves.

            if (noBed) return vec4(mix(refracted, surface.rgb, surface.a), 1.0);
            // Source-over already supplies the undisplaced destination. Add only the
            // difference, preserving water alpha, reflections and later transparent layers.
            vec3 delta = (refracted - original) * (confidence * (1.0 - surface.a) / surface.a);
            // FP16 paths preserve this signed intermediate until the normal source-over
            // blend; it is essential when a dark object replaces a bright backdrop.
            surface.rgb += metallumWaterSceneDeltaV1(surface.rgb, delta);
            if (shoreOptics > 0.5) {
                // Shoreline depth feathering (eliminates hard polygonal mesh cuts)
                surface.a *= smoothstep(0.01, 0.22, separation);
            }
            return surface;
        }
        """;
}
