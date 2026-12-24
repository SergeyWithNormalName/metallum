package com.metallum.client.lighting.water;

/** Shared scene radiance, sky radiance and transmission budget for water reflections. */
public final class WaterSkyReflectionShader {
    private static final String MATERIAL_ENVIRONMENT = "vec3 metallumEvaluateMaterialEnvironmentV1(";

    private WaterSkyReflectionShader() { }

    public static boolean availableIn(String source) {
        return source.contains("vec4 metallumComposeWaterReflectionV2(");
    }

    /** Reuses the exact world-to-cloud-capture projection from the Geometry variant in SSR. */
    public static String installCloudCaptureHelper(String source, String reflectionHelpers) {
        if (source.contains("vec4 metallumWaterCloudReflectionV9(")) {
            return source;
        }
        int function = reflectionHelpers.indexOf("vec4 metallumWaterCloudReflectionV9(");
        int start = function < 0 ? -1 : reflectionHelpers.lastIndexOf(
                "#ifdef METALLUM_REFLECTION_AMBIENT_ONLY", function);
        int end = start < 0 ? -1 : reflectionHelpers.indexOf("#endif", function);
        int environment = source.indexOf(MATERIAL_ENVIRONMENT);
        if (start < 0 || end < 0 || environment < 0) {
            throw new IllegalStateException("cloud reflection helper anchor missing");
        }
        end += "#endif".length();
        String cloudHelper = reflectionHelpers.substring(start, end);
        String cloudTexture = "layout(binding = "
                + com.metallum.client.lighting.shader.PlanarReflectionBindingAbi.CLOUD_CAPTURE_TEXTURE_SLOT
                + ") uniform texture2D metallumCloudReflectionCaptureV1;\n";
        return source.substring(0, environment) + cloudTexture + cloudHelper + "\n\n"
                + source.substring(environment);
    }

    public static String install(String source) {
        int start = source.indexOf(MATERIAL_ENVIRONMENT);
        if (start < 0) throw new IllegalStateException("water reflection environment anchor missing");

        String evaluator = source.substring(start).replaceFirst(
                "MetallumSurfaceMaterialV1 material\\) \\{",
                "MetallumSurfaceMaterialV1 material, out float waterBodyRetention) {\n"
                        + "    waterBodyRetention = 1.0;");
        String helpers = (WaterStarReflection.enabled() ? WaterStarReflection.shader() : "")
                + WATER_OPTICS.formatted(WaterStarReflection.enabled() ? STAR_COMPOSITION : "");
        if (!source.contains("uniform sampler2D metallumReflectionDepth;")) {
            String cloudStub = """
                    vec4 metallumWaterCloudReflectionV9(vec3 viewPosition, vec3 waterNormal) {
                        return vec4(0.0);
                    }

                    """;
            return source.substring(0, start) + SCREEN_SOURCE_HELPERS + cloudStub + helpers + evaluator;
        }

        int blendStart = evaluator.lastIndexOf("if (ssrActive) {", evaluator.indexOf("bool enhancedWaterOptics"));
        int blendEnd = evaluator.indexOf("environmentVisibility = 1.0;", blendStart);
        if (blendStart < 0 || blendEnd < 0) throw new IllegalStateException("water reflection blend anchor missing");
        evaluator = evaluator.substring(0, blendStart) + """
                    vec4 waterOptics = metallumComposeWaterReflectionV2(
                            viewPosition, normal, material.roughness, waterOpenSky,
                            vec4(ssrRadiance, ssrWeight), waterCelestialBody, reflectedEnvironment);
                    reflectedEnvironment = waterOptics.rgb;
                    waterBodyRetention = metallumWaterBodyRetentionV2(
                            material.roughness, environmentFresnel.r, waterOptics.a);
                    material.specularScale = 1.0;
                """ + evaluator.substring(blendEnd);

        String prefix = source.substring(0, start);
        int trace = prefix.indexOf("vec4 metallumTraceScreenSpaceReflectionV1(");
        if (trace < 0) throw new IllegalStateException("water SSR trace anchor missing");
        prefix = prefix.substring(0, trace) + SCREEN_SOURCE_HELPERS + prefix.substring(trace);
        prefix = prefix.replace("return vec4(max(color, vec3(0.0)), confidence);",
                        "return metallumWaterUnfogScreenHitV2(color, confidence, hitPos);")
                .replace("return vec4(max(sceneColor / weight, vec3(0.0)), confidence);",
                        "return metallumWaterUnfogScreenHitV2(sceneColor / weight, confidence, hitPos);");
        return prefix + helpers + evaluator;
    }

    public static String redirectSsrCall(String source) {
        String call = """
                            color.rgb += metallumMaterialOpticsWeight
                                    * metallumEvaluateMaterialEnvironmentV1(
                                    metallumLightingPosition, metallumDirectNormal,
                                    metallumVanillaAlbedo, metallumSkyVisibility,
                                    metallumSurfaceMaterial);
                """;
        return source.replace(call, """
                            float metallumWaterBodyRetention;
                            vec3 metallumEnvironmentReflection = metallumMaterialOpticsWeight
                                    * metallumEvaluateMaterialEnvironmentV1(
                                    metallumLightingPosition, metallumDirectNormal,
                                    metallumVanillaAlbedo, metallumSkyVisibility,
                                    metallumSurfaceMaterial, metallumWaterBodyRetention);
                            if (metallumSurfaceMaterial.kind == METALLUM_SURFACE_WATER_V1) {
                                metallumApplyWaterBodyV2(color, metallumPreparedAlbedo,
                                        metallumEnvironmentReflection, metallumWaterBodyRetention,
                                        metallumWaterTop, metallumSkyVisibility);
                            }
                            color.rgb += metallumEnvironmentReflection;
                """);
    }

    private static final String SCREEN_SOURCE_HELPERS = """
            vec4 metallumMaterialDecodeColor(vec4 color);

            vec4 metallumWaterUnfogScreenHitV2(vec3 sceneColor, float confidence, vec3 hitPos) {
                #ifdef USE_FOG
                float hitSpherical = length(hitPos);
                float hitCyl = length((mat3(metallumVoxelShadow.worldFromView) * hitPos).xz);
                float envFog = clamp((hitSpherical - u_EnvironmentFog.x)
                        / max(u_EnvironmentFog.y - u_EnvironmentFog.x, 1.0e-5), 0.0, 1.0);
                float renderFog = clamp((hitCyl - u_RenderFog.x)
                        / max(u_RenderFog.y - u_RenderFog.x, 1.0e-5), 0.0, 1.0);
                vec4 fogColor = metallumMaterialDecodeColor(u_FogColor);
                float amount = clamp(max(envFog, renderFog) * fogColor.a, 0.0, 1.0);
                sceneColor = (sceneColor - fogColor.rgb * amount) / max(1.0 - amount, 0.15);
                confidence *= 1.0 - smoothstep(0.65, 0.92, amount);
                #endif
                return vec4(max(sceneColor, vec3(0.0)), confidence);
            }

            """;

    private static final String STAR_COMPOSITION = """
                sky += vec3(metallumWaterStarsV1(direction, incident, worldNormal, roughness)
                        * (0.58 * skyCoverage));
            """;

    private static final String WATER_OPTICS = """
            #define METALLUM_SHARED_WATER_OPTICS

            vec4 metallumWaterCloudReflectionV9(vec3 viewPosition, vec3 waterNormal);

            float metallumWaterSkyStrengthV2() {
                return metallumWaterStyleProfileV1().enhanced > 0.5
                        ? clamp(metallumEnvironment.styleWaterTimingExt.w, 0.0, 1.0) : 0.0;
            }

            float metallumWaterSkyNightV2() {
                bool moonlit = (metallumEnvironment.contract.w & 2u) != 0u;
                float elevation = abs(dot(metallumEnvironment.worldUpAndMedium.xyz,
                        metallumEnvironment.directionAndFlags.xyz));
                float twilight = clamp(metallumEnvironment.skyReflectionColorAndHorizonStrength.w, 0.0, 1.0);
                return moonlit ? smoothstep(0.03, 0.32, elevation) * (1.0 - twilight) : 0.0;
            }

            bool metallumWaterSkyAvailableV2() {
                return metallumEnvironment.cloudContract.x == 3u
                        && (metallumEnvironment.cloudContract.w & 8u) != 0u;
            }

            float metallumWaterNightSkyWeightV2(float skyVisibility) {
                if (!metallumWaterSkyAvailableV2() || !metallumReflectionSelectedV1()
                        || metallumCameraUnderwaterV1()) return 0.0;
                return metallumWaterSkyStrengthV2() * smoothstep(0.20, 0.85, skyVisibility)
                        * metallumWaterSkyNightV2();
            }

            float metallumWaterNightSkyLumaV2() {
                return dot(max(metallumEnvironment.skyReflectionColorAndHorizonStrength.rgb, vec3(0.0)),
                        vec3(0.2126, 0.7152, 0.0722)) * 0.28;
            }

            vec3 metallumWaterLowLightV2(vec3 color, float skyVisibility) {
                float strength = metallumWaterNightSkyWeightV2(skyVisibility);
                if (strength <= 0.001) return color;
                float darkness = strength * (1.0 - smoothstep(0.006, 0.10, metallumWaterNightSkyLumaV2()));
                float luma = dot(color, vec3(0.2126, 0.7152, 0.0722));
                return mix(color, vec3(luma), 0.88 * darkness) * (1.0 - 0.90 * darkness);
            }

            vec4 metallumComposeWaterReflectionV2(vec3 viewPosition, vec3 waterNormal, float roughness,
                    float waterOpenSky, vec4 hit, vec3 celestial, vec3 fallback) {
                float skyCoverage = waterOpenSky * metallumWaterSkyStrengthV2();
                float hitCoverage = clamp(hit.a, 0.0, 1.0);
                vec3 sky = fallback * skyCoverage;
                if (skyCoverage > 0.001 && hitCoverage < 1.0 && metallumWaterSkyAvailableV2()) {
                    mat3 worldFromView = mat3(metallumVoxelShadow.worldFromView);
                    vec3 worldNormal = worldFromView * waterNormal;
                    if (worldNormal.y >= 0.60) {
                        vec3 incident = metallumSafeNormalV1(worldFromView * viewPosition);
                        vec3 direction = vec3(incident.x, -incident.y, incident.z);
                        vec3 toLight = worldFromView * metallumEnvironment.directionAndFlags.xyz;
                        bool moonlit = (metallumEnvironment.contract.w & 2u) != 0u;
                        vec3 toSun = moonlit ? -toLight : toLight;
                        vec2 azimuth = direction.xz * inversesqrt(max(dot(direction.xz, direction.xz), 0.01));
                        // The sunrise fan remains aligned to the sun when the moon lights terrain.
                        float facing = smoothstep(-0.42, 0.94, azimuth.x * sign(toSun.x));
                        float horizonBand = 1.0 - smoothstep(0.025, 0.55, max(direction.y, 0.0));
                        float horizonAlpha = clamp(metallumEnvironment.skyReflectionColorAndHorizonStrength.w,
                                0.0, 1.0);
                        vec3 horizon = max(metallumEnvironment.horizonReflectionColorAndCloudFogEnd.rgb, vec3(0.0));
                        vec3 ambient = max(metallumEnvironment.skyReflectionColorAndHorizonStrength.rgb, vec3(0.0));
                        float horizonWeight = horizonAlpha * horizonBand * mix(0.08, 1.0, facing);
                        sky = mix(ambient, horizon, horizonWeight) * skyCoverage
                                * mix(1.0, 0.28, metallumWaterSkyNightV2());
            %s        }
                }
                // Clouds are a captured surface layer, so their visibility must not inherit
                // the optional analytic-sky style strength. Keep them behind valid SSR hits by
                // composing into the sky/background term before the final hit blend.
                if (waterOpenSky > 0.001) {
                    vec4 capturedCloud = metallumWaterCloudReflectionV9(viewPosition, waterNormal);
                    float cloudCoverage = clamp(capturedCloud.a * waterOpenSky, 0.0, 1.0);
                    sky = mix(sky, max(capturedCloud.rgb, vec3(0.0)), cloudCoverage);
                    celestial *= 1.0 - cloudCoverage;
                }
                float rain = metallumEnvironment.materialContract.x == 2u
                        ? clamp(metallumEnvironment.materialWeatherAndTime.x, 0.0, 1.0) : 0.0;
                vec3 reflectedScene = max(hit.rgb, vec3(0.0)) * mix(0.93, 0.82, rain);
                return vec4(mix(sky, reflectedScene, hitCoverage) + celestial, max(skyCoverage, hitCoverage));
            }

            float metallumWaterBodyRetentionV2(float roughness, float fresnel, float coverage) {
                return 1.0 - clamp(fresnel * (1.0 - roughness * 0.48) * coverage
                        * metallumWaterStyleProfileV1().reflectionBodyStrength, 0.0, 1.0);
            }

            void metallumApplyWaterBodyV2(inout vec4 color, inout vec3 diffuse, inout vec3 reflection,
                    float retention, bool top, float skyVisibility) {
                if (!metallumReflectionSelectedV1() || metallumCameraUnderwaterV1()) return;
                if (top) color.rgb = metallumWaterLowLightV2(color.rgb, skyVisibility);
                if (retention >= 1.0) return;
                float body = color.a * retention;
                color.a = 1.0 - (1.0 - color.a) * retention;
                // Keep the source-over equation consistent with the Fresnel transmission loss.
                float inverseAlpha = 1.0 / max(color.a, 1.0e-4);
                color.rgb *= body * inverseAlpha;
                diffuse *= body * inverseAlpha;
                reflection *= inverseAlpha;
            }

            """;
}
