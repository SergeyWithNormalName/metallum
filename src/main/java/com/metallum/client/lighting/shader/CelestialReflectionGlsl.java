package com.metallum.client.lighting.shader;

/** Sun, clouds, moon and transmission through the water interface. */
final class CelestialReflectionGlsl {
    private CelestialReflectionGlsl() {}

    static void appendTo(StringBuilder source) {
        source.append("""
            float metallumWaterSquareCelestialMaskV1(
                    vec3 reflectedDirection,
                    vec3 celestialDirection) {
                vec3 celestial = metallumSafeNormalV1(celestialDirection);
                if (dot(celestial, celestial) == 0.0) {
                    return 1.0;
                }
                vec3 squareRight = cross(metallumEnvironment.worldUpAndMedium.xyz, celestial);
                float squareRightLengthSquared = dot(squareRight, squareRight);
                if (squareRightLengthSquared < 0.0001) {
                    squareRight = cross(vec3(0.0, 0.0, 1.0), celestial);
                    squareRightLengthSquared = dot(squareRight, squareRight);
                }
                if (squareRightLengthSquared < 0.0001) {
                    return 1.0;
                }
                squareRight *= inversesqrt(squareRightLengthSquared);
                vec3 squareUp = cross(celestial, squareRight);
                vec2 celestialPlane = vec2(
                        dot(reflectedDirection, squareRight),
                        dot(reflectedDirection, squareUp));
                // A soft 3.4° square keeps the Minecraft celestial bodies (sun and moon) recognizable
                // without turning the water into a hard-edged, temporally unstable white tile.
                float squareDistance = max(abs(celestialPlane.x), abs(celestialPlane.y));
                return 1.0 - smoothstep(0.030, 0.046, squareDistance);
            }

            float metallumWaterSquareSunMaskV1(
                    vec3 reflectedDirection,
                    vec3 sunDirection) {
                return metallumWaterSquareCelestialMaskV1(reflectedDirection, sunDirection);
            }

            float metallumWaterRayCloudTransmittanceV1(
                    vec3 viewPosition,
                    vec3 worldRayDirection) {
                if (metallumEnvironment.cloudContract.x != 3u
                        || (metallumEnvironment.cloudContract.w & 4u) == 0u) {
                    return 1.0;
                }
                uint mode = metallumEnvironment.cloudContract.y;
                if (mode == 0u || metallumEnvironment.cloudParams.z <= 0.005) {
                    return 1.0;
                }
                if (worldRayDirection.y <= 0.004) {
                    return 1.0;
                }
                mat3 worldFromView = mat3(metallumVoxelShadow.worldFromView);
                vec3 worldPosition = vec3(metallumVoxelShadow.cameraBlockAndFlags.xyz)
                        + metallumVoxelShadow.cameraFractionAndMinTrans.xyz
                        + worldFromView * viewPosition;
                float cloudHeight = metallumEnvironment.cloudParams.x;
                float cloudThickness = metallumEnvironment.cloudParams.y;
                float cloudTop = cloudHeight + cloudThickness;
                if (worldPosition.y >= cloudTop) {
                    return 1.0;
                }
                float targetHeight = (mode == 2u)
                        ? (cloudHeight + cloudThickness * 0.5)
                        : cloudHeight;
                if (worldPosition.y >= cloudHeight) {
                    targetHeight = cloudTop;
                }
                float t = (targetHeight - worldPosition.y) / worldRayDirection.y;
                if (t < 0.0) {
                    return 1.0;
                }
                vec2 cloudWorldPos = worldPosition.xz + worldRayDirection.xz * t;
                vec2 shiftedPos = cloudWorldPos + metallumEnvironment.cloudOffsetAndGridSize.xy;
                vec2 gridSize = metallumEnvironment.cloudOffsetAndGridSize.zw;
                vec2 uv = shiftedPos / max(gridSize, vec2(1.0));
                float sampledTransmittance = texture(metallumCloudShadow, uv).r;
                float projectionWeight = smoothstep(0.02, 0.08, worldRayDirection.y);
                return mix(1.0, sampledTransmittance, projectionWeight);
            }

            vec3 metallumWaterMoonTexelV1(int phaseIndex, int col, int row) {
                const vec3 palette[8] = vec3[](
                    vec3(0.0037, 0.0060, 0.0137),
                    vec3(0.0242, 0.0284, 0.0395),
                    vec3(0.0802, 0.0931, 0.1329),
                    vec3(0.1144, 0.1356, 0.1946),
                    vec3(0.1746, 0.2051, 0.2918),
                    vec3(0.2789, 0.3095, 0.3763),
                    vec3(0.4287, 0.4793, 0.6038),
                    vec3(0.6939, 0.7758, 1.0000)
                );
                const uint rows[64] = uint[](
                    0x6bdfffu, 0x6fffafu, 0x73efafu, 0x4bebb7u, 0x6f6bfdu, 0x73edb7u, 0x6a36d4u, 0x6db4dbu,
                    0x0017ffu, 0x00bfafu, 0x05afafu, 0x05abb7u, 0x052bfdu, 0x05adb7u, 0x00b6d4u, 0x0014dbu,
                    0x0016ffu, 0x0016efu, 0x0016efu, 0x0014f7u, 0x0014fdu, 0x0016f7u, 0x0016d4u, 0x0014dbu,
                    0x0002dbu, 0x000053u, 0x00000bu, 0x00000au, 0x00000bu, 0x00000bu, 0x000053u, 0x0002dbu,
                    0x249249u, 0x200001u, 0x200001u, 0x200001u, 0x200001u, 0x200001u, 0x200001u, 0x249249u,
                    0x699000u, 0x6c8000u, 0x640000u, 0x440000u, 0x640000u, 0x640000u, 0x688000u, 0x6d9000u,
                    0xca2200u, 0xda4200u, 0xde3200u, 0xb63200u, 0xd9b200u, 0xda3200u, 0xd23200u, 0x6db200u,
                    0xd7b200u, 0xdbc840u, 0xdfb8c8u, 0xb7e4c8u, 0xdb6508u, 0xdfb6c8u, 0x723640u, 0x6db200u
                );
                int safePhase = clamp(phaseIndex, 0, 7);
                int safeCol = clamp(col, 0, 7);
                int safeRow = clamp(row, 0, 7);
                uint word = rows[safePhase * 8 + safeRow];
                uint palIdx = (word >> (uint(safeCol) * 3u)) & 7u;
                return palette[palIdx];
            }

            vec3 metallumWaterSampleMoonCoreV1(
                    vec2 uv,
                    int phaseIndex,
                    float filterWidth) {
                vec2 texCoord = clamp(uv, vec2(0.0), vec2(1.0)) * 8.0 - vec2(0.5);
                ivec2 i0 = ivec2(floor(texCoord));
                vec2 f = fract(texCoord);
                vec2 w = clamp((f - 0.5) / max(filterWidth, 0.08) + 0.5, 0.0, 1.0);
                w = w * w * (3.0 - 2.0 * w);
                vec3 c00 = metallumWaterMoonTexelV1(phaseIndex, i0.x, i0.y);
                vec3 c10 = metallumWaterMoonTexelV1(phaseIndex, i0.x + 1, i0.y);
                vec3 c01 = metallumWaterMoonTexelV1(phaseIndex, i0.x, i0.y + 1);
                vec3 c11 = metallumWaterMoonTexelV1(phaseIndex, i0.x + 1, i0.y + 1);
                return mix(mix(c00, c10, w.x), mix(c01, c11, w.x), w.y);
            }

            vec3 metallumEvaluateWaterCelestialReflectionV1(
                    vec3 viewPosition,
                    vec3 viewDirection,
                    vec3 waveNormal,
                    vec3 flatNormal,
                    float skyOcclusion,
                    float roughness) {
                float waterOpenSky = smoothstep(0.20, 0.85, skyOcclusion);
                if (waterOpenSky <= 0.001) {
                    return vec3(0.0);
                }
                vec3 toLight = metallumEnvironment.directionAndFlags.xyz;
                if (dot(toLight, toLight) <= 0.0) {
                    return vec3(0.0);
                }
                mat3 worldFromView = mat3(metallumVoxelShadow.worldFromView);
                vec3 worldToLight = metallumSafeNormalV1(worldFromView * toLight);
                if (worldToLight.y <= 0.001) {
                    return vec3(0.0);
                }

                // Gently stabilize subpixel wave ripple noise at far horizon while keeping
                // waves crisp up close, and clamp reflected rays above the water horizon
                // so grazing wave crests do not punch black holes into the moon/sun.
                float distanceFade = smoothstep(24.0, 110.0, -viewPosition.z);
                vec3 stabilizedNormal = metallumSafeNormalV1(
                        mix(waveNormal, flatNormal, distanceFade * 0.42));
                vec3 worldReflected = metallumSafeNormalV1(
                        worldFromView * reflect(-viewDirection, stabilizedNormal));
                if (worldReflected.y < 0.004) {
                    worldReflected.y = 0.004;
                    worldReflected = metallumSafeNormalV1(worldReflected);
                }
                float cosAngle = dot(worldReflected, worldToLight);
                if (cosAngle <= 0.25) {
                    return vec3(0.0);
                }

                float tiltRad = metallumEnvironment.materialContract.x == 2u
                        ? metallumEnvironment.styleWaterTimingExt.z : 0.0;
                vec3 orbitalAxis = vec3(0.0, -sin(tiltRad), cos(tiltRad));
                vec3 quadRight = metallumSafeNormalV1(
                        orbitalAxis - worldToLight * dot(orbitalAxis, worldToLight));
                if (dot(quadRight, quadRight) <= 0.0) {
                    return vec3(0.0);
                }
                vec3 quadDown = cross(quadRight, worldToLight);
                vec2 plane = vec2(
                        dot(worldReflected, quadRight),
                        dot(worldReflected, quadDown)) / cosAngle;

                float horizonFade = smoothstep(0.0, 0.09, worldToLight.y);
                float rain = metallumEnvironment.materialContract.x == 2u
                        ? clamp(metallumEnvironment.materialWeatherAndTime.x, 0.0, 1.0) : 0.0;
                float thunder = metallumEnvironment.materialContract.x == 2u
                        ? clamp(metallumEnvironment.materialWeatherAndTime.y, 0.0, 1.0) : 0.0;
                float weatherTransmission = 1.0 - clamp(rain * 0.72 + thunder * 0.20, 0.0, 0.90);
                float cloudTransmittance = metallumWaterRayCloudTransmittanceV1(
                        viewPosition, worldReflected);
                float visibility = waterOpenSky * horizonFade * weatherTransmission * cloudTransmittance;
                if (visibility <= 0.001) {
                    return vec3(0.0);
                }

                float projY = max(metallumLighting.projection[1][1], 0.5);
                float extentY = max(float(metallumLighting.extentAndClusterCap.y), 1.0);
                float pixelAngle = 2.0 / (projY * extentY);

                bool isMoon = (metallumEnvironment.contract.w & 2u) != 0u;
                if (isMoon) {
                    const float moonHalfCore = 0.050;
                    vec2 uv = vec2(0.5) - 0.5 * (plane / moonHalfCore);
                    float squareDist = max(abs(uv.x - 0.5), abs(uv.y - 0.5)) * 2.0;
                    if (squareDist > 3.2) {
                        return vec3(0.0);
                    }
                    int phaseIndex = metallumEnvironment.materialContract.x == 2u
                            ? int(round(clamp(metallumEnvironment.styleWaterTimingExt.y, 0.0, 7.0)))
                            : 0;
                    float filterWidth = clamp(
                            pixelAngle * 80.0 * 1.15 + roughness * 2.2, 0.14, 0.85);
                    float borderAa = clamp(filterWidth / 8.0, 0.022, 0.18);
                    float coreMask = 1.0 - smoothstep(
                            1.0 - borderAa, 1.0 + borderAa, squareDist);
                    vec3 moonTexel = coreMask > 0.001
                            ? metallumWaterSampleMoonCoreV1(uv, phaseIndex, filterWidth)
                            : vec3(0.0);

                    vec3 edgeSample = metallumWaterSampleMoonCoreV1(
                            clamp(uv, vec2(0.06), vec2(0.94)),
                            phaseIndex,
                            max(filterWidth, 0.45));
                    float edgeLit = clamp(
                            dot(edgeSample, vec3(0.2126, 0.7152, 0.0722)) * 1.4,
                            0.0,
                            1.0);
                    vec2 haloOffset = max(abs(uv - 0.5) - 0.5, vec2(0.0)) * 2.0;
                    float haloDist = length(haloOffset);
                    float halo = exp(-haloDist * 2.2)
                            * (1.0 - smoothstep(1.2, 2.2, haloDist))
                            * mix(0.04, 0.24, edgeLit);

                    vec3 rawDir = max(metallumEnvironment.directionalRadiance.rgb, vec3(0.0));
                    float dirPeak = max(rawDir.r, max(rawDir.g, rawDir.b));
                    vec3 moonTint = dirPeak > 1.0e-5
                            ? (rawDir / dirPeak)
                            : vec3(0.90, 0.94, 1.00);
                    vec3 moonColor = moonTexel * (coreMask * 1.35)
                            + vec3(0.75, 0.85, 1.00) * halo;
                    return moonColor * moonTint * visibility;
                }

                const float sunHalfCore = 0.075;
                vec2 sunPlane = plane / sunHalfCore;
                float sunSquareDist = max(abs(sunPlane.x), abs(sunPlane.y));
                float sunRadialDist = length(sunPlane);
                if (sunRadialDist > 4.2) {
                    return vec3(0.0);
                }
                float sunFilterWidth = clamp(
                        pixelAngle * 14.0 + roughness * 1.0, 0.03, 0.35);
                float sunCoreMask = 1.0 - smoothstep(
                        1.0 - sunFilterWidth, 1.0 + sunFilterWidth, sunSquareDist);
                float sunProfile = mix(
                        0.74, 0.92, 1.0 - smoothstep(0.66, 0.82, sunSquareDist));
                sunProfile = mix(
                        sunProfile, 1.06, 1.0 - smoothstep(0.42, 0.58, sunSquareDist));
                float coronaDist = mix(
                        sunSquareDist, sunRadialDist,
                        smoothstep(1.0, 2.2, sunRadialDist));
                float sunCorona = exp(-max(coronaDist - 0.92, 0.0) * 1.75)
                        * (1.0 - smoothstep(2.0, 4.2, coronaDist))
                        * 0.30;
                vec3 sunRadiance = max(metallumEnvironment.directionalRadiance.rgb, vec3(0.0));
                return sunRadiance * ((sunCoreMask * sunProfile * 2.1 + sunCorona) * visibility);
            }

            vec3 metallumTransmissionV1(
                    vec3 albedo,
                    vec3 viewDirection,
                    vec3 normal,
                    vec3 viewPosition,
                    MetallumSurfaceMaterialV1 material) {
                if (material.transmission == 0.0) {
                    return albedo * material.wetAlbedoScale;
                }
                float nDotV = max(abs(dot(normal, viewDirection)), 0.08);
                float eta = material.kind == METALLUM_SURFACE_WATER_V1
                        ? (1.0 / 1.333) : (1.0 / 1.52);
                vec3 refracted = refract(-viewDirection, normal, eta);
                if (dot(refracted, refracted) == 0.0) {
                    refracted = -viewDirection;
                }
                float distance = material.opticalDepth / nDotV;
                vec3 transmittance = exp(-material.absorption * distance);
                if (material.kind == METALLUM_SURFACE_WATER_V1) {
                    vec2 waterWorldPos = metallumWaterWorldPositionV1(viewPosition);
                    float time = metallumEnvironment.materialContract.x == 2u
                            ? metallumEnvironment.materialWeatherAndTime.z : 0.0;
                    float caustic = metallumWaterValueNoiseV1(
                            waterWorldPos * 0.40 + vec2(time * 0.35, -time * 0.25), 255);
                    transmittance *= (1.0 + (caustic - 0.40) * 0.10);
                }
                vec3 refractedEnvironment = metallumEnvironmentLookupV1(
                        metallumSafeNormalV1(refracted));
                return mix(albedo, refractedEnvironment * transmittance,
                        material.transmission * 0.78);
            }
            """);
    }
}
