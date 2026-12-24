package com.metallum.client.lighting.shader;

/** World coordinates, water normals, material parameters and GGX functions. */
final class SurfaceMaterialGlsl {
    private SurfaceMaterialGlsl() {}

    private static String buildWaterStyleProfileHelpers() {
        return """

            struct MetallumWaterStyleProfileV1 {
                float enhanced;
                float preservesPreReflectionAppearance;
                float waveStrength;
                float reflectionStrength;
                float refractionStrength;
                float reflectionBodyStrength;
                float causticStrength;
                float roughness;
                float transmission;
                float opticalDepth;
                vec3 absorption;
                float waveScale;
                float waveSpeed;
            };

            MetallumWaterStyleProfileV1 metallumWaterStyleProfileV1() {
                bool contractActive = metallumEnvironment.materialContract.x == 2u;
                MetallumWaterStyleProfileV1 profile;
                profile.enhanced = contractActive ? metallumEnvironment.styleWaterOptics0.x : 0.0;
                profile.preservesPreReflectionAppearance = contractActive ? metallumEnvironment.styleWaterOptics0.y : 0.0;
                profile.waveStrength = contractActive ? metallumEnvironment.styleWaterOptics0.z : 0.0;
                profile.reflectionStrength = contractActive ? metallumEnvironment.styleWaterOptics1.x : 0.0;
                profile.refractionStrength = contractActive ? metallumEnvironment.styleWaterOptics1.y : 0.0;
                profile.reflectionBodyStrength = contractActive ? metallumEnvironment.styleWaterOptics1.z : 0.0;
                profile.causticStrength = contractActive ? metallumEnvironment.styleWaterOptics1.w : 0.0;
                profile.roughness = contractActive ? metallumEnvironment.styleWaterOptics2.x : 0.075;
                profile.transmission = contractActive ? metallumEnvironment.styleWaterOptics2.y : 0.0;
                profile.opticalDepth = contractActive ? metallumEnvironment.styleWaterOptics2.z : 0.0;
                profile.absorption = contractActive ? metallumEnvironment.styleWaterAbsorption.rgb : vec3(0.0);
                profile.waveScale = contractActive ? clamp(metallumEnvironment.styleSurfaceAndWave.w, 0.25, 4.0) : 1.0;
                profile.waveSpeed = contractActive ? clamp(metallumEnvironment.styleWaterTimingExt.x, 0.0, 3.0) : 1.0;
                return profile;
            }
            """;
    }

    static void appendTo(StringBuilder source) {
        source.append("""

            vec2 metallumWaterWorldPositionV1(vec3 viewPosition) {
                mat3 worldFromView = mat3(metallumVoxelShadow.worldFromView);
                vec3 cameraRelativePosition = worldFromView * viewPosition;
                vec2 cameraBlockRelativePosition =
                        metallumVoxelShadow.cameraFractionAndMinTrans.xz
                        + cameraRelativePosition.xz;
                // The noise function itself tiles. Do not tile this world-space anchor: a
                // 256-block camera-coordinate wrap changes the wave phases discontinuously.
                return vec2(metallumVoxelShadow.cameraBlockAndFlags.xz)
                        + cameraBlockRelativePosition;
            }

            vec2 metallumComputeWorldPosXZV1(vec3 viewPosition) {
                return metallumWaterWorldPositionV1(viewPosition);
            }

            float metallumMoistureNoiseV1(vec2 worldPos) {
                float n1 = metallumWaterValueNoiseV1(
                        worldPos * 0.085, 255);
                float n2 = metallumWaterValueNoiseV1(
                        worldPos * 0.22 + vec2(17.3, 31.7), 255);
                float n3 = metallumWaterValueNoiseV1(
                        worldPos * 0.58 + vec2(43.1, 19.4), 255);
                return clamp(n1 * 0.50 + n2 * 0.30 + n3 * 0.20, 0.0, 1.0);
            }
            const uint METALLUM_SURFACE_DIELECTRIC_V1 = 0u;
            const uint METALLUM_SURFACE_SMOOTH_DIELECTRIC_V1 = 1u;
            const uint METALLUM_SURFACE_METAL_V1 = 2u;
            const uint METALLUM_SURFACE_GLASS_V1 = 3u;
            const uint METALLUM_SURFACE_WATER_V1 = 4u;
            const uint METALLUM_SURFACE_STONE_V1 = 5u;
            const uint METALLUM_SURFACE_WOOD_V1 = 6u;
            const uint METALLUM_SURFACE_POROUS_V1 = 7u;
            """).append(buildWaterStyleProfileHelpers()).append("""
            bool metallumIceMaterialV1(uint packedMaterial) {
                uint tag = packedMaterial & 0xffu;
                return tag == 0x8eu || tag == 0x96u;
            }

            struct MetallumSurfaceMaterialV1 {
                vec3 absorption;
                float roughness;
                float metalness;
                float dielectricF0;
                float transmission;
                float wetness;
                float specularScale;
                float wetAlbedoScale;
                float reactiveWeight;
                float opticalDepth;
                uint kind;
            };

            MetallumSurfaceMaterialV1 metallumResolveSurfaceMaterialV1(
                    uint packedMaterial,
                    vec3 albedo,
                    vec3 normal,
                    float rainFacing,
                    float skyVisibility,
                    bool terrainSurface,
                    vec3 viewPosition) {
                uint emissionCode = (packedMaterial & 0x87u) == 0x86u ? 0u : (packedMaterial >> 3u) & 15u;
                uint baseMaterial = packedMaterial & 7u;
                bool specialSurface = emissionCode == 0u
                        && ((packedMaterial >> 7u) & 1u) != 0u;
                uint kind = specialSurface && baseMaterial == 3u
                        ? METALLUM_SURFACE_WATER_V1
                        : specialSurface && baseMaterial == 2u
                                ? METALLUM_SURFACE_METAL_V1
                                : specialSurface && baseMaterial == 4u
                                        ? METALLUM_SURFACE_SMOOTH_DIELECTRIC_V1
                                        : specialSurface && baseMaterial == 6u
                                                ? METALLUM_SURFACE_GLASS_V1
                                                : specialSurface && baseMaterial == 1u
                                                        ? METALLUM_SURFACE_STONE_V1
                                                        : specialSurface && baseMaterial == 5u
                                                                ? METALLUM_SURFACE_WOOD_V1
                                                                : specialSurface
                                                                && baseMaterial == 7u
                                                                        ? METALLUM_SURFACE_POROUS_V1
                                                                        : METALLUM_SURFACE_DIELECTRIC_V1;

                bool ice = metallumIceMaterialV1(packedMaterial);
                bool packedIce = (packedMaterial & 0xffu) == 0x96u;
                if (ice) kind = METALLUM_SURFACE_SMOOTH_DIELECTRIC_V1;

                MetallumWaterStyleProfileV1 waterStyle = metallumWaterStyleProfileV1();
                MetallumSurfaceMaterialV1 material;
                material.kind = kind;
                material.roughness = kind == METALLUM_SURFACE_WATER_V1 ? waterStyle.roughness
                        : kind == METALLUM_SURFACE_GLASS_V1 ? 0.10
                        : kind == METALLUM_SURFACE_METAL_V1 ? 0.22
                        : kind == METALLUM_SURFACE_SMOOTH_DIELECTRIC_V1 ? 0.24
                        : kind == METALLUM_SURFACE_STONE_V1 ? 0.70
                        : kind == METALLUM_SURFACE_WOOD_V1 ? 0.72
                        : kind == METALLUM_SURFACE_POROUS_V1 ? 0.80 : 0.68;
                material.metalness = kind == METALLUM_SURFACE_METAL_V1 ? 0.92 : 0.0;
                material.dielectricF0 = kind == METALLUM_SURFACE_WATER_V1 ? 0.0204 : 0.04;
                // The selected style keeps Minecraft's biome tint authoritative. Natural uses
                // no absorption/refraction layer; Realism enables the complete bounded optics.
                material.transmission = kind == METALLUM_SURFACE_WATER_V1
                        ? waterStyle.transmission
                        : kind == METALLUM_SURFACE_GLASS_V1 ? 0.92 : 0.0;
                material.absorption = kind == METALLUM_SURFACE_WATER_V1
                        ? waterStyle.absorption
                        : kind == METALLUM_SURFACE_GLASS_V1
                                ? vec3(0.08, 0.035, 0.018) : vec3(0.0);
                material.reactiveWeight = kind == METALLUM_SURFACE_WATER_V1
                        ? 0.55 * max(waterStyle.waveStrength,
                                max(waterStyle.reflectionStrength, waterStyle.refractionStrength))
                        : kind == METALLUM_SURFACE_GLASS_V1 ? 0.82
                        : kind == METALLUM_SURFACE_METAL_V1 ? 0.18
                        : kind == METALLUM_SURFACE_SMOOTH_DIELECTRIC_V1 ? 0.12 : 0.0;
                material.opticalDepth = kind == METALLUM_SURFACE_WATER_V1
                        ? waterStyle.opticalDepth
                        : kind == METALLUM_SURFACE_GLASS_V1 ? 0.24 : 0.0;

                float rainExposure = smoothstep(0.55, 0.85, clamp(rainFacing, 0.0, 1.0));
                float wetnessStrength = metallumEnvironment.materialContract.x == 2u
                        ? clamp(metallumEnvironment.styleSurfaceAndWave.z, 0.0, 2.0)
                        : 1.0;
                float rain = metallumEnvironment.materialContract.x == 2u
                        ? clamp(metallumEnvironment.materialWeatherAndTime.x * wetnessStrength, 0.0, 1.0)
                        : 0.0;
                material.wetness = terrainSurface && !ice
                        && kind != METALLUM_SURFACE_WATER_V1
                        && kind != METALLUM_SURFACE_GLASS_V1
                        && material.transmission == 0.0
                        ? rain * clamp(skyVisibility, 0.0, 1.0)
                                * rainExposure * rainExposure
                        : 0.0;
                float wetRoughnessTarget = kind == METALLUM_SURFACE_STONE_V1 ? 0.28
                        : kind == METALLUM_SURFACE_WOOD_V1 ? 0.42
                        : kind == METALLUM_SURFACE_POROUS_V1 ? 0.72
                        : kind == METALLUM_SURFACE_SMOOTH_DIELECTRIC_V1 ? 0.16
                        : kind == METALLUM_SURFACE_METAL_V1 ? 0.14 : 0.50;
                float wetSpecularTarget = kind == METALLUM_SURFACE_STONE_V1 ? 0.78
                        : kind == METALLUM_SURFACE_WOOD_V1 ? 0.48
                        : kind == METALLUM_SURFACE_POROUS_V1 ? 0.10
                        : kind == METALLUM_SURFACE_SMOOTH_DIELECTRIC_V1 ? 0.85
                        : kind == METALLUM_SURFACE_METAL_V1 ? 0.95 : 0.28;
                float wetAlbedoTarget = kind == METALLUM_SURFACE_STONE_V1 ? 0.84
                        : kind == METALLUM_SURFACE_WOOD_V1 ? 0.82
                        : kind == METALLUM_SURFACE_POROUS_V1 ? 0.92
                        : kind == METALLUM_SURFACE_SMOOTH_DIELECTRIC_V1 ? 0.90
                        : kind == METALLUM_SURFACE_METAL_V1 ? 0.92 : 0.80;
                float roughnessAmplitude = kind == METALLUM_SURFACE_STONE_V1 ? 0.050
                        : kind == METALLUM_SURFACE_WOOD_V1 ? 0.050
                        : kind == METALLUM_SURFACE_POROUS_V1 ? 0.025
                        : kind == METALLUM_SURFACE_SMOOTH_DIELECTRIC_V1 ? 0.020
                        : kind == METALLUM_SURFACE_METAL_V1 ? 0.015 : 0.060;
                float albedoLuminance = dot(
                        clamp(albedo, vec3(0.0), vec3(1.0)),
                        vec3(0.2126, 0.7152, 0.0722));
                float centeredLuminance = (albedoLuminance - 0.5) * 2.0;
                float texturedWetRoughness = clamp(
                        wetRoughnessTarget - centeredLuminance * roughnessAmplitude,
                        0.08,
                        0.95);
                if (material.wetness > 0.0) {
                    vec2 worldPos = metallumComputeWorldPosXZV1(viewPosition);
                    float moistureNoise = metallumMoistureNoiseV1(worldPos);
                    material.wetness = clamp(material.wetness * (0.60 + 0.80 * moistureNoise), 0.0, 1.0);
                }
                material.roughness = clamp(mix(
                        material.roughness, texturedWetRoughness, material.wetness),
                        0.045,
                        0.95);
                material.specularScale = mix(
                        1.0, wetSpecularTarget, material.wetness);
                if (kind == METALLUM_SURFACE_WATER_V1) {
                    material.specularScale = metallumReflectionSelectedV1()
                            ? waterStyle.reflectionStrength : 0.0;
                }
                material.wetAlbedoScale = mix(
                        1.0, wetAlbedoTarget, material.wetness);
                material.reactiveWeight = max(
                        material.reactiveWeight, material.wetness * 0.62);
                if (ice) {
                    material.roughness = packedIce ? 0.24 : 0.12;
                    material.specularScale = metallumIceReflectionsSelectedV1() ? (packedIce ? 0.82 : 1.0) : 0.0;
                    material.reactiveWeight = packedIce ? 0.08 : 0.16;
                }
                return material;
            }

            vec3 metallumMaterialF0V1(
                    MetallumSurfaceMaterialV1 material,
                    vec3 albedo) {
                vec3 dielectric = vec3(material.dielectricF0);
                dielectric = mix(dielectric, vec3(0.025), material.wetness);
                return clamp(mix(dielectric, albedo, material.metalness), vec3(0.0), vec3(0.98));
            }

            MetallumWaterWaveStateV1 metallumEvaluateWaterWavesV1(vec2 position, float time) {
                MetallumWaterStyleProfileV1 profile = metallumWaterStyleProfileV1();
                return metallumEvaluateWaterWavesCoreV1(position, time, profile.waveScale, profile.waveSpeed,
                        profile.preservesPreReflectionAppearance > 0.5 || profile.enhanced < 0.5);
            }

            vec3 metallumWaterNormalV1(
                    vec3 viewPosition,
                    vec3 normal) {
                if (metallumVoxelShadow.caps.x != 5u) {
                    return normal;
                }
                MetallumWaterStyleProfileV1 waterStyle = metallumWaterStyleProfileV1();
                if (waterStyle.waveStrength <= 0.0) {
                    return normal;
                }
                mat3 worldFromView = mat3(metallumVoxelShadow.worldFromView);
                vec3 worldNormal = metallumSafeNormalV1(worldFromView * normal);
                if (dot(worldNormal, worldNormal) == 0.0 || abs(worldNormal.y) < 0.55) {
                    return normal;
                }
                float time = metallumEnvironment.materialContract.x == 2u
                        ? metallumEnvironment.materialWeatherAndTime.z : 0.0;
                vec2 waterWorldPosition = metallumWaterWorldPositionV1(viewPosition);
                MetallumWaterWaveStateV1 waveState = metallumEvaluateWaterWavesV1(
                        waterWorldPosition, time);

                float distanceFade = 1.0 - smoothstep(28.0, 112.0, -viewPosition.z);
                float stableDistortion = waterStyle.waveStrength
                        * mix(0.45, 1.0, distanceFade)
                        * (waterStyle.preservesPreReflectionAppearance > 0.5 ? 0.35 : 1.0);
                worldNormal = metallumApplyWaterWaveSlopeV1(
                        worldNormal, waveState.totalSlope, stableDistortion,
                        waveState.crest * (waterStyle.preservesPreReflectionAppearance > 0.5 ? 0.03 : 0.05)
                                * stableDistortion);
                vec3 perturbed = metallumSafeNormalV1(transpose(worldFromView) * worldNormal);
                return dot(perturbed, perturbed) == 0.0 ? normal : perturbed;
            }

            float metallumCelestialProfileV1(vec3 ray, vec3 light, float roughness) {
                float facing = dot(ray, light);
                if (facing <= 0.0) return 0.0;
                vec3 axis = cross(normalize(metallumEnvironment.worldUpAndMedium.xyz), light);
                if (dot(axis, axis) < 0.0001) axis = cross(vec3(0, 0, 1), light);
                axis = metallumSafeNormalV1(axis);
                vec2 p = vec2(dot(ray, axis), dot(ray, cross(light, axis))) / max(facing, 0.1);
                float blur = clamp(roughness * roughness, 0.005, 0.36);
                float size = ((metallumEnvironment.contract.w & 2u) != 0u ? 0.050 : 0.075) + blur * 0.45;
                vec2 q = abs(p) / size;
                float edge = max(q.x, q.y) + 0.065 * min(q.x, q.y) * min(q.x, q.y);
                float penumbra = clamp(0.12 + 0.45 * blur / size, 0.13, 0.92);
                float core = 1.0 - smoothstep(1.0 - penumbra, 1.0 + penumbra, edge);
                float shoulder = 1.0 / (1.0 + dot(q, q));
                return core * 0.72 + 0.28 * shoulder * shoulder;
            }

            float metallumGgxDistributionV1(float nDotH, float roughness) {
                float alpha = max(roughness, 0.045);
                alpha *= alpha;
                float alpha2 = alpha * alpha;
                float denominator = nDotH * nDotH * (alpha2 - 1.0) + 1.0;
                return alpha2 / max(3.14159265359 * denominator * denominator, 0.000001);
            }

            float metallumGgxGeometryTermV1(float nDotV, float nDotL, float roughness) {
                float r = roughness + 1.0;
                float k = r * r * 0.125;
                float view = nDotV / max(nDotV * (1.0 - k) + k, 0.000001);
                float light = nDotL / max(nDotL * (1.0 - k) + k, 0.000001);
                return view * light;
            }

            vec3 metallumSchlickFresnelV1(vec3 f0, float cosine) {
                float grazing = 1.0 - clamp(cosine, 0.0, 1.0);
                float grazing2 = grazing * grazing;
                float grazing5 = grazing2 * grazing2 * grazing;
                return f0 + (vec3(1.0) - f0) * grazing5;
            }

            vec3 metallumEvaluateGgxV1(
                    vec3 normal,
                    vec3 viewDirection,
                    vec3 lightDirection,
                    vec3 radiance,
                    vec3 f0,
                    float roughness) {
                float nDotV = max(dot(normal, viewDirection), 0.0001);
                float nDotL = max(dot(normal, lightDirection), 0.0);
                if (nDotL == 0.0) {
                    return vec3(0.0);
                }
                vec3 halfVector = metallumSafeNormalV1(viewDirection + lightDirection);
                if (dot(halfVector, halfVector) == 0.0) {
                    return vec3(0.0);
                }
                float nDotH = max(dot(normal, halfVector), 0.0);
                float vDotH = max(dot(viewDirection, halfVector), 0.0);
                float distribution = metallumGgxDistributionV1(nDotH, roughness);
                float disk = metallumCelestialProfileV1(reflect(-viewDirection, normal), lightDirection, roughness);
                float alpha = max(roughness, 0.045);
                alpha *= alpha;
                float area = (metallumEnvironment.contract.w & 2u) != 0u ? 0.004 : 0.008;
                float peak = 1.0 / (3.14159265 * (alpha * alpha + area));
                distribution = mix(disk * peak + min(distribution, 0.24) * 0.24,
                        distribution, smoothstep(0.25, 0.62, roughness));
                float geometry = metallumGgxGeometryTermV1(nDotV, nDotL, roughness);
                vec3 fresnel = metallumSchlickFresnelV1(f0, vDotH);
                return radiance * fresnel
                        * (distribution * geometry * nDotL / max(4.0 * nDotV * nDotL, 0.0001));
            }

            vec3 metallumEnvironmentLookupV1(
                    vec3 direction,
                    vec3 normal,
                    float roughness,
                    float celestialShape) {
                vec3 scattered = metallumSafeNormalV1(mix(direction, normal, roughness * 0.55));
                if (dot(scattered, scattered) == 0.0) {
                    scattered = direction;
                }
                vec3 up = normalize(metallumEnvironment.worldUpAndMedium.xyz);
                float hemisphere = clamp(dot(scattered, up) * 0.5 + 0.5, 0.0, 1.0);
                vec3 ambient = max(metallumEnvironment.ambientRadiance.rgb, vec3(0.0));
                vec3 sky = max(metallumEnvironment.skyIrradiance.rgb, vec3(0.0));
                float sharpSky = mix(0.12, 0.86, hemisphere);
                float skyFactor = mix(sharpSky, 0.49, roughness * 0.80);
                vec3 environment = ambient * 0.31830988618
                        + sky * skyFactor;
                vec3 toLight = metallumEnvironment.directionAndFlags.xyz;
                if (dot(toLight, toLight) > 0.0) {
                    float safeRoughness = max(roughness, 0.045);
                    float p = clamp(2.0 / (safeRoughness * safeRoughness) - 2.0, 2.0, 384.0);
                    float norm = (p + 2.0) / 386.0;
                    float celestial = metallumCelestialProfileV1(direction, toLight, safeRoughness) * norm;
                    environment += max(
                            metallumEnvironment.directionalRadiance.rgb, vec3(0.0))
                            * (celestial * celestialShape);
                }
                return environment;
            }

            vec3 metallumEnvironmentLookupV1(vec3 direction, vec3 normal, float roughness) {
                return metallumEnvironmentLookupV1(direction, normal, roughness, 1.0);
            }

            vec3 metallumEnvironmentLookupV1(vec3 direction) {
                return metallumEnvironmentLookupV1(direction, vec3(0.0), 0.05);
            }

            """);
    }
}
