package com.metallum.client.lighting.shader;

import static com.metallum.client.lighting.shader.ShaderSourceEdits.replaceExactlyOnce;

/** Derives the ambient-only variant from the full ABI and checks every removal. */
final class AmbientLightingShader {
    private AmbientLightingShader() {}

    static String specialize(String source) {

        // 1. Remove external shadow and cloud sampler declarations
        String samplers = """
            layout(binding = 13) uniform sampler2DShadow metallumSunShadow0;
            layout(binding = 14) uniform sampler2DShadow metallumSunShadow1;
            layout(binding = 15) uniform sampler2DShadow metallumSunShadow2;
            layout(binding = 12) uniform sampler2D metallumCloudShadow;
            layout(binding = 11) uniform sampler2D metallumPlanarReflection;
            layout(binding = 9) uniform sampler2D metallumReflectionDepth;
            """;
        source = replaceExactlyOnce(source, samplers, "");
        if (source == null) {
            throw new IllegalStateException("Failed to strip external shadow samplers from AMBIENT_ONLY helper");
        }

        String ambientSsrTrace = """
            vec4 metallumTraceScreenSpaceReflectionV1(
                    vec3 viewPosition,
                    vec3 viewDirection,
                    vec3 flatNormal,
                    vec3 waveNormal,
                    float maxDistance) {
                return vec4(0.0);
            }
""";
        String ssrStartAnchor = "            vec4 metallumTraceScreenSpaceReflectionV1(";
        String ssrEndAnchor = "\n\n            vec3 metallumEvaluateMaterialEnvironmentV1(";
        int ssrStart = source.indexOf(ssrStartAnchor);
        int ssrEnd = ssrStart < 0 ? -1 : source.indexOf(ssrEndAnchor, ssrStart);
        if (ssrStart < 0 || ssrEnd < 0
                || source.indexOf(ssrStartAnchor, ssrStart + ssrStartAnchor.length()) >= 0) {
            throw new IllegalStateException("Failed to specialize metallumTraceScreenSpaceReflectionV1 for AMBIENT_ONLY helper");
        }
        source = source.substring(0, ssrStart)
                + ambientSsrTrace
                + source.substring(ssrEnd);

        // 2. Specialize environment lookup and remove water square celestial masks
        String fullEnvLookupAndMasks = """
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
            """;
        String ambientEnvLookup = """
            vec3 metallumEnvironmentLookupV1(
                    vec3 direction,
                    vec3 normal,
                    float roughness) {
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
                return ambient * 0.31830988618 + sky * skyFactor;
            }

            vec3 metallumEnvironmentLookupV1(vec3 direction) {
                return metallumEnvironmentLookupV1(direction, vec3(0.0), 0.05);
            }
            """;
        source = replaceExactlyOnce(source, fullEnvLookupAndMasks, ambientEnvLookup);
        if (source == null) {
            throw new IllegalStateException("Failed to specialize environment lookup for AMBIENT_ONLY helper");
        }

        // 3. Remove celestial helper functions: PCF, cascade visibility, water receiver
        // visibility, cloud transmittance, and underwater caustics.
        String celestialHelpers = """
            float metallumPcfV1(sampler2DShadow shadowMap, vec3 coordinate) {
                if (any(lessThan(coordinate.xy, vec2(0.0)))
                        || any(greaterThan(coordinate.xy, vec2(1.0)))
                        || coordinate.z < 0.0 || coordinate.z > 1.0) {
                    return 1.0;
                }
                float receiverDepth = coordinate.z
                        + max(metallumEnvironment.texelAndBias.y, 0.0);
                if (metallumEnvironment.texelAndBias.w <= 0.0) {
                    return texture(shadowMap, vec3(coordinate.xy, receiverDepth));
                }
                float lit = 0.0;
                float texel = max(metallumEnvironment.texelAndBias.x, 0.000001)
                        * max(metallumEnvironment.texelAndBias.w, 0.5);
                for (int y = -1; y <= 1; ++y) {
                    for (int x = -1; x <= 1; ++x) {
                        vec2 uv = clamp(
                                coordinate.xy + vec2(float(x), float(y)) * texel,
                                vec2(0.0), vec2(1.0));
                        lit += texture(shadowMap, vec3(uv, receiverDepth));
                    }
                }
                return lit * (1.0 / 9.0);
            }

            float metallumCascadeVisibilityV1(int cascade, vec3 viewPosition, vec3 normal) {
                float normalBias = cascade == 0
                        ? metallumEnvironment.cascadeNormalBias.x
                        : cascade == 1
                                ? metallumEnvironment.cascadeNormalBias.y
                                : metallumEnvironment.cascadeNormalBias.z;
                vec3 offsetPosition = viewPosition
                        + normal * max(
                                normalBias,
                                max(metallumEnvironment.texelAndBias.z, 0.0));
                vec4 clip;
                if (cascade == 0) {
                    clip = metallumEnvironment.shadowFromView0 * vec4(offsetPosition, 1.0);
                } else if (cascade == 1) {
                    clip = metallumEnvironment.shadowFromView1 * vec4(offsetPosition, 1.0);
                } else {
                    clip = metallumEnvironment.shadowFromView2 * vec4(offsetPosition, 1.0);
                }
                if (!(abs(clip.w) > 0.000001) || isnan(clip.w) || isinf(clip.w)) {
                    return 1.0;
                }
                vec3 coordinate = clip.xyz / clip.w;
                coordinate.xy = coordinate.xy * 0.5 + 0.5;
                if (cascade == 0) {
                    return metallumPcfV1(metallumSunShadow0, coordinate);
                }
                if (cascade == 1) {
                    return metallumPcfV1(metallumSunShadow1, coordinate);
                }
                return metallumPcfV1(metallumSunShadow2, coordinate);
            }

            float metallumSunVisibilityV1(vec3 viewPosition, vec3 normal) {
                if (metallumEnvironment.contract.x != 1u
                        || (metallumEnvironment.contract.w & 1u) == 0u) {
                    return 1.0;
                }
                int cascadeCount = int(clamp(metallumEnvironment.contract.y, 2u, 3u));
                float viewDepth = max(-viewPosition.z, 0.0);
                int cascade = viewDepth <= metallumEnvironment.cascadeSplits.x ? 0
                        : viewDepth <= metallumEnvironment.cascadeSplits.y ? 1 : 2;
                if (cascade >= cascadeCount
                        || viewDepth > metallumEnvironment.cascadeSplits[cascadeCount - 1]) {
                    return 1.0;
                }
                float visibility = metallumCascadeVisibilityV1(cascade, viewPosition, normal);
                float split = metallumEnvironment.cascadeSplits[cascade];
                float previous = cascade == 0 ? 0.0
                        : metallumEnvironment.cascadeSplits[cascade - 1];
                float blendWidth = max(
                        (split - previous) * metallumEnvironment.cascadeBlend[cascade],
                        0.0001);
                float blend = smoothstep(split - blendWidth, split, viewDepth);
                if (blend > 0.0) {
                    if (cascade + 1 < cascadeCount) {
                        visibility = mix(
                                visibility,
                                metallumCascadeVisibilityV1(cascade + 1, viewPosition, normal),
                                blend);
                    } else {
                        visibility = mix(visibility, 1.0, blend);
                    }
                }
                return visibility;
            }

            float metallumSubmergedReceiverSunVisibilityV1(
                    float shadowVisibility,
                    uint packedMaterial,
                    float receiverAlpha) {
                uint alphaByte = uint(round(clamp(receiverAlpha, 0.0, 1.0) * 255.0));
                bool receiverSubmerged = (alphaByte <= 254u && alphaByte >= 192u)
                        || ((packedMaterial & 256u) != 0u);
                // The solar cascade only records opaque air-space occluders. Applying it
                // unchanged below a transparent water column stamps their hard silhouette
                // onto the bed, which is neither a reflection nor a valid water-light model.
                return receiverSubmerged ? 1.0 : shadowVisibility;
            }

            float metallumCloudTransmittanceV1(vec3 viewPosition) {
                if (metallumEnvironment.cloudContract.x != 3u
                        || (metallumEnvironment.cloudContract.w & 4u) == 0u) {
                    return 1.0;
                }
                uint mode = metallumEnvironment.cloudContract.y;
                if (mode == 0u || metallumEnvironment.cloudParams.z <= 0.005) {
                    return 1.0;
                }
                mat3 worldFromView = mat3(metallumVoxelShadow.worldFromView);
                vec3 toLightWorld = metallumSafeNormalV1(
                        worldFromView * metallumEnvironment.directionAndFlags.xyz);
                float lightY = toLightWorld.y;
                if (lightY <= 0.001) {
                    return 1.0;
                }
                vec3 cameraRelativePosition = worldFromView * viewPosition;
                vec3 cameraBlockRelativePosition =
                        metallumVoxelShadow.cameraFractionAndMinTrans.xyz
                        + cameraRelativePosition;
                vec3 worldPosition = vec3(metallumVoxelShadow.cameraBlockAndFlags.xyz)
                        + cameraBlockRelativePosition;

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
                float t = (targetHeight - worldPosition.y) / lightY;
                if (t < 0.0) {
                    return 1.0;
                }
                vec2 cloudWorldPos = worldPosition.xz + toLightWorld.xz * t;
                vec2 shiftedPos = cloudWorldPos + metallumEnvironment.cloudOffsetAndGridSize.xy;
                vec2 gridSize = metallumEnvironment.cloudOffsetAndGridSize.zw;
                vec2 uv = shiftedPos / max(gridSize, vec2(1.0));

                float sampledTransmittance = texture(metallumCloudShadow, uv).r;
                float projectionWeight = smoothstep(0.04, 0.10, lightY);
                return mix(1.0, sampledTransmittance, projectionWeight);
            }

            float metallumUnderwaterCausticGainV1(
                    vec3 viewPosition,
                    vec3 normal,
                    uint packedMaterial,
                    float receiverAlpha) {
                if (metallumEnvironment.materialContract.x != 2u) {
                    return 1.0;
                }
                float waterCausticStrength = metallumWaterStyleProfileV1().causticStrength;
                if (waterCausticStrength <= 0.0) {
                    return 1.0;
                }
                bool cameraUnderwater = metallumEnvironment.materialContract.z == 1u;
                uint alphaByte = uint(round(clamp(receiverAlpha, 0.0, 1.0) * 255.0));
                bool receiverSubmerged = (alphaByte <= 254u && alphaByte >= 192u)
                        || ((packedMaterial & 256u) != 0u);
                if (!receiverSubmerged && !cameraUnderwater) {
                    return 1.0;
                }
                if (dot(metallumEnvironment.directionalRadiance.rgb, vec3(1.0)) <= 0.0001) {
                    return 1.0;
                }
                if (metallumVoxelShadow.caps.x != 5u) {
                    return 1.0;
                }
                mat3 worldFromView = mat3(metallumVoxelShadow.worldFromView);
                vec3 toLightWorld = metallumSafeNormalV1(
                        worldFromView * metallumEnvironment.directionAndFlags.xyz);
                if (toLightWorld.y <= 0.001) {
                    return 1.0;
                }
                vec3 cameraRelativePosition = worldFromView * viewPosition;
                vec3 cameraBlockRelativePosition =
                        metallumVoxelShadow.cameraFractionAndMinTrans.xyz
                        + cameraRelativePosition;
                vec3 worldPosition = vec3(metallumVoxelShadow.cameraBlockAndFlags.xyz)
                        + cameraBlockRelativePosition;

                float depth = 0.0;
                if (alphaByte <= 254u && alphaByte >= 192u) {
                    depth = float(255u - alphaByte);
                } else {
                    uint packedDepth = (packedMaterial >> 9u) & 63u;
                    if (packedDepth > 0u) {
                        depth = float(packedDepth);
                    } else if (cameraUnderwater || receiverSubmerged) {
                        float waterSurfaceY = metallumEnvironment.materialWeatherAndTime.w;
                        depth = waterSurfaceY - worldPosition.y;
                    }
                }
                if (depth <= 0.0 || isnan(depth) || isinf(depth)) {
                    return 1.0;
                }
                vec3 refractedToLight = metallumWaterRefractedSunV1(toLightWorld);

                vec3 worldNormal = metallumSafeNormalV1(worldFromView * normal);
                float nDotRefracted = dot(worldNormal, refractedToLight);
                if (nDotRefracted <= 0.001) {
                    return 1.0;
                }
                float orientationFactor = clamp(nDotRefracted * 1.25, 0.0, 1.0);
                float depthWeight = metallumWaterLightRangeV1(depth);

                float projectionDistance = depth / refractedToLight.y;
                vec2 surfacePointXZ = worldPosition.xz + refractedToLight.xz * projectionDistance;
                float time = metallumEnvironment.materialWeatherAndTime.z;
                MetallumWaterWaveStateV1 waveState = metallumEvaluateWaterWavesV1(
                        surfacePointXZ, time);

                float centeredFocus = waveState.causticFocusing - 0.85;
                float causticStrength = depthWeight * orientationFactor * 1.25;
                float styledGain = clamp(
                        1.0 + centeredFocus * causticStrength, 0.45, 2.40);
                return mix(1.0, styledGain, waterCausticStrength);
            }
            """;
        source = replaceExactlyOnce(source, celestialHelpers, "");
        if (source == null) {
            throw new IllegalStateException("Failed to strip celestial helpers from AMBIENT_ONLY helper");
        }

        // 4. Specialize metallumEvaluateEnvironmentV1
        String fullEnvEval = """
            vec3 metallumEvaluateEnvironmentV1(
                    vec3 viewPosition,
                    vec3 normal,
                    vec3 skyNormal,
                    vec3 albedo,
                    float skyVisibility,
                    uint packedMaterial,
                    float receiverAlpha) {
                if (metallumEnvironment.contract.x != 1u) {
                    return vec3(0.0);
                }
                if (dot(normal, normal) == 0.0) {
                    return vec3(0.0);
                }
                float skyOcclusion = clamp(skyVisibility, 0.0, 1.0);
                float hemisphere = 0.30 + 0.70 * max(
                        dot(skyNormal, normalize(metallumEnvironment.worldUpAndMedium.xyz)),
                        0.0);
                vec3 toLight = metallumEnvironment.directionAndFlags.xyz;
                float nDotL = max(dot(skyNormal, toLight), 0.0);
                float directionalWeight = skyOcclusion * nDotL;
                float sunVisibility = 1.0;
                if (directionalWeight > 0.0) {
                    sunVisibility = metallumSunVisibilityV1(viewPosition, normal);
                    sunVisibility = metallumSubmergedReceiverSunVisibilityV1(
                            sunVisibility, packedMaterial, receiverAlpha);
                }
                float cloudTransmittance = 1.0;
                if (directionalWeight > 0.0 && sunVisibility > 0.0) {
                    cloudTransmittance = metallumCloudTransmittanceV1(viewPosition);
                }
                const float shadowedSkyVisibility = 0.42;
                float skyShadow = mix(shadowedSkyVisibility, 1.0, sunVisibility);
                vec3 diffuse = max(metallumEnvironment.ambientRadiance.rgb, vec3(0.0));
                diffuse += max(metallumEnvironment.skyIrradiance.rgb, vec3(0.0))
                        * (skyOcclusion * hemisphere * skyShadow);
                if (directionalWeight > 0.0) {
                    float causticGain = metallumUnderwaterCausticGainV1(
                            viewPosition, normal, packedMaterial, receiverAlpha);
                    diffuse += max(metallumEnvironment.directionalRadiance.rgb, vec3(0.0))
                            * (directionalWeight * sunVisibility * cloudTransmittance * causticGain);
                }
                return albedo * diffuse * 0.31830988618;
            }
            """;
        String ambientEnvEval = """
            vec3 metallumEvaluateEnvironmentV1(
                    vec3 viewPosition,
                    vec3 normal,
                    vec3 skyNormal,
                    vec3 albedo,
                    float skyVisibility,
                    uint packedMaterial,
                    float receiverAlpha) {
                if (metallumEnvironment.contract.x != 1u) {
                    return vec3(0.0);
                }
                if (dot(normal, normal) == 0.0) {
                    return vec3(0.0);
                }
                float skyOcclusion = clamp(skyVisibility, 0.0, 1.0);
                float hemisphere = 0.30 + 0.70 * max(
                        dot(skyNormal, normalize(metallumEnvironment.worldUpAndMedium.xyz)),
                        0.0);
                vec3 diffuse = max(metallumEnvironment.ambientRadiance.rgb, vec3(0.0));
                diffuse += max(metallumEnvironment.skyIrradiance.rgb, vec3(0.0))
                        * (skyOcclusion * hemisphere);
                return albedo * diffuse * 0.31830988618;
            }
            """;
        source = replaceExactlyOnce(source, fullEnvEval, ambientEnvEval);
        if (source == null) {
            throw new IllegalStateException("Failed to specialize metallumEvaluateEnvironmentV1 for AMBIENT_ONLY helper");
        }

        // 5. Specialize metallumEvaluateMaterialEnvironmentV1
        String fullMaterialEnvEval = """
            vec3 metallumEvaluateMaterialEnvironmentV1(
                    vec3 viewPosition,
                    vec3 normal,
                    vec3 albedo,
                    float skyVisibility,
                    MetallumSurfaceMaterialV1 material) {
            #ifndef METALLUM_NON_WATER_TERRAIN_V1
                if (material.kind == METALLUM_SURFACE_WATER_V1
                        && (metallumCameraUnderwaterV1() || !metallumReflectionSelectedV1())) {
                    return vec3(0.0);
                }
            #endif
                vec3 viewDirection = metallumSafeNormalV1(-viewPosition);
                if (dot(viewDirection, viewDirection) == 0.0) {
                    return vec3(0.0);
                }
                float skyOcclusion = clamp(skyVisibility, 0.0, 1.0);
                vec3 f0 = metallumMaterialF0V1(material, albedo);
                float nDotV = max(dot(normal, viewDirection), 0.0);
                vec3 environmentFresnel = metallumSchlickFresnelV1(f0, nDotV);
                vec3 reflectedDirection = reflect(-viewDirection, normal);
                vec3 toLight = metallumEnvironment.directionAndFlags.xyz;
            #ifdef METALLUM_NON_WATER_TERRAIN_V1
                float waterCelestialShape = 1.0;
            #else
                bool waterCelestialLit = material.kind == METALLUM_SURFACE_WATER_V1;
                float waterCelestialShape = waterCelestialLit
                        ? metallumWaterSquareCelestialMaskV1(reflectedDirection, toLight)
                        : 1.0;
            #endif
                vec3 reflectedEnvironment = metallumEnvironmentLookupV1(
                        reflectedDirection, normal, material.roughness, waterCelestialShape);
                float environmentVisibility = material.kind == METALLUM_SURFACE_GLASS_V1
                        ? mix(0.46, 1.0, skyOcclusion) : skyOcclusion;
                float waterTerrainMask = 0.0;
            #ifndef METALLUM_NON_WATER_TERRAIN_V1
                if (material.kind == METALLUM_SURFACE_WATER_V1) {
                    MetallumWaterStyleProfileV1 waterStyle = metallumWaterStyleProfileV1();
                    vec2 screenUv = gl_FragCoord.xy / max(
                            vec2(metallumLighting.extentAndClusterCap.xy), vec2(1.0));
                    // Normal is already the animated water normal.  Offset only by its deviation
                    // from a flat water plane, so waves distort the capture without camera-pitch
                    // drift.  The target alpha/edge fade preserves the analytic fallback.
                    mat3 worldFromView = mat3(metallumVoxelShadow.worldFromView);
                    vec3 flatWaterNormal = metallumSafeNormalV1(
                            transpose(worldFromView) * vec3(0.0, 1.0, 0.0));
                    vec2 waveScreenOffset = (normal.xy - flatWaterNormal.xy)
                            * (waterStyle.preservesPreReflectionAppearance > 0.5 ? 0.025 : 0.055);
                    vec2 reflectionUv = screenUv + waveScreenOffset;
                    float edgeDistance = min(
                            min(reflectionUv.x, reflectionUv.y),
                            min(1.0 - reflectionUv.x, 1.0 - reflectionUv.y));
                    float ssrWeight = 0.0;
                    float planarWeight = 0.0;
                    vec3 ssrRadiance = vec3(0.0);
                    // Trace and Fresnel both use the animated shading normal. The flat normal
                    // remains only the geometric departure reference inside the trace helper.
                    float waterFresnel = clamp(
                            0.06 + 0.84 * pow(1.0 - nDotV, 2.0), 0.06, 0.88);
                    bool ssrActive = textureSize(metallumReflectionDepth, 0).x > 1;
                    if (ssrActive) {
                        vec4 ssrSample = metallumTraceScreenSpaceReflectionV1(
                                viewPosition, viewDirection, flatWaterNormal, normal, 224.0);
                        if (ssrSample.a > 0.0) {
                            ssrRadiance = ssrSample.rgb;
                            ssrWeight = ssrSample.a;
                        }
                    } else {
                        vec4 planarSample = texture(metallumPlanarReflection,
                                clamp(reflectionUv, vec2(0.001), vec2(0.999)));
                        planarWeight = planarSample.a * smoothstep(0.0, 0.020, edgeDistance)
                                * (1.0 - waterStyle.preservesPreReflectionAppearance);
                        if (planarWeight > 0.0) {
                            reflectedEnvironment = mix(reflectedEnvironment, planarSample.rgb, planarWeight);
                            // The physically based dielectric F0 of water is only ~2%.  That is
                            // imperceptible against Minecraft's opaque, tinted water at the intended
                            // shoreline angles even though the planar target is valid.  Keep the
                            // response view-dependent, but give the local capture a bounded artistic
                            // Fresnel so a reflected shoreline remains legible without becoming a
                            // mirror when looking straight down.
                            float planarFresnel = clamp(
                                    0.06 + 0.54 * pow(1.0 - nDotV, 2.0), 0.06, 0.60);
                            environmentFresnel = mix(
                                    environmentFresnel, vec3(planarFresnel), planarWeight);
                        }
                    }
                    waterTerrainMask = ssrActive ? ssrWeight : planarWeight;
                    // The terrain light coordinate already records vanilla skylight after
                    // block occlusion. Do not leave an analytic-sky floor in a cave or under
                    // a solid roof; local voxel-occluded highlights remain a separate term.
                    float waterOpenSky = smoothstep(0.20, 0.85, skyOcclusion);
                    bool waterMoonlit = (metallumEnvironment.contract.w & 2u) != 0u;
                    float waterCelestialReflection = waterMoonlit ? 0.18 : 1.0;
                    float fallbackVisibility = waterOpenSky * waterCelestialReflection;
                    float celestialStyleScale = waterStyle.enhanced > 0.5
                            ? clamp(waterStyle.reflectionStrength, 0.0, 1.0) : 1.0;
                    vec3 waterCelestialBody = metallumEvaluateWaterCelestialReflectionV1(
                            viewPosition, viewDirection, normal, flatWaterNormal,
                            skyOcclusion, material.roughness)
                            * (celestialStyleScale * (1.0 - waterTerrainMask));
                    // Match the geometry water lobe for valid screen-space captures. SSR
                    // still supplies its own already-lit scene and confidence at screen edges.
                    if (ssrActive) {
                        bool enhancedWaterOptics = waterStyle.enhanced > 0.5
                                && waterStyle.preservesPreReflectionAppearance < 0.5;
                        vec3 waterSky = reflectedEnvironment * fallbackVisibility;
                        float waterInscatter = metallumEnvironment.materialContract.x == 2u
                                ? metallumEnvironment.styleWaterAbsorption.w : 0.0;
                        if (!enhancedWaterOptics) waterSky = vec3(0.0);
                        else if (waterInscatter > 0.001) waterSky *= mix(1.0, 0.85, waterInscatter);
                        float waterRain = metallumEnvironment.materialContract.x == 2u
                                ? clamp(metallumEnvironment.materialWeatherAndTime.x, 0.0, 1.0) : 0.0;
                        float grazing = 1.0 - clamp(nDotV, 0.0, 1.0);
                        float sceneShare = mix(0.82, 0.64, waterRain) * mix(0.92, 1.0, grazing);
                        vec3 sceneRadiance = ssrRadiance * mix(0.76, 0.68, waterRain);
                        const vec3 lumaWeights = vec3(0.2126, 0.7152, 0.0722);
                        float sceneLuma = dot(sceneRadiance, lumaWeights);
                        float skyLuma = dot(waterSky, lumaWeights);
                        vec3 haze = waterSky * min(1.0, sceneLuma / max(skyLuma, 1.0e-4));
                        reflectedEnvironment = mix(waterSky, mix(haze, sceneRadiance, sceneShare), ssrWeight)
                                + waterCelestialBody;
                        material.specularScale = 1.0;
                    } else {
                        reflectedEnvironment = mix(reflectedEnvironment * fallbackVisibility, ssrRadiance, ssrWeight)
                                + waterCelestialBody;
                        environmentFresnel = vec3(waterFresnel);
                    }
                    environmentVisibility = 1.0;
                }
                float environmentStyleWeight = material.kind == METALLUM_SURFACE_WATER_V1
                        ? mix(1.0, 0.92,
                                metallumWaterStyleProfileV1().preservesPreReflectionAppearance)
                        : 1.0;
            #else
                float environmentStyleWeight = 1.0;
            #endif
                vec3 result = reflectedEnvironment * environmentFresnel
                        * environmentVisibility * (1.0 - material.roughness * 0.48)
                        * environmentStyleWeight;

                float directionalWeight = skyOcclusion * max(dot(normal, toLight), 0.0);
                if (directionalWeight > 0.0) {
                    // The cascade contains opaque air-space occluders. Do not turn its
                    // block silhouette into a dark pseudo-reflection on the water surface.
            #ifdef METALLUM_NON_WATER_TERRAIN_V1
                    float sunVisibility = metallumSunVisibilityV1(viewPosition, normal);
                    float cloudTransmittance = (sunVisibility > 0.0)
                            ? metallumCloudTransmittanceV1(viewPosition)
                            : 1.0;
                    float ggxRoughness = material.roughness;
                    float celestialDirectGain = waterCelestialShape;
            #else
                    float sunVisibility = material.kind == METALLUM_SURFACE_WATER_V1
                            ? 1.0 : metallumSunVisibilityV1(viewPosition, normal);
                    float cloudTransmittance = (sunVisibility > 0.0)
                            ? metallumCloudTransmittanceV1(viewPosition)
                            : 1.0;
                    float ggxRoughness = material.kind == METALLUM_SURFACE_WATER_V1
                            ? clamp(max(material.roughness, 0.115), 0.115, 0.28)
                            : material.roughness;
                    float celestialDirectGain = material.kind == METALLUM_SURFACE_WATER_V1
                            ? ((((metallumEnvironment.contract.w & 2u) != 0u) ? 0.045 : 0.16)
                                    * (1.0 - waterTerrainMask))
                            : waterCelestialShape;
            #endif
                    result += metallumEvaluateGgxV1(
                            normal,
                            viewDirection,
                            toLight,
                            max(metallumEnvironment.directionalRadiance.rgb, vec3(0.0))
                                    * (skyOcclusion * sunVisibility * cloudTransmittance * celestialDirectGain),
                            f0,
                            ggxRoughness);
                }
                return result * material.specularScale;
            }
""";
        String ambientMaterialEnvEval = """
            vec3 metallumEvaluateMaterialEnvironmentV1(
                    vec3 viewPosition,
                    vec3 normal,
                    vec3 albedo,
                    float skyVisibility,
                    MetallumSurfaceMaterialV1 material) {
            #ifndef METALLUM_NON_WATER_TERRAIN_V1
                if (material.kind == METALLUM_SURFACE_WATER_V1
                        && (metallumCameraUnderwaterV1() || !metallumReflectionSelectedV1())) {
                    return vec3(0.0);
                }
            #endif
                vec3 viewDirection = metallumSafeNormalV1(-viewPosition);
                if (dot(viewDirection, viewDirection) == 0.0) {
                    return vec3(0.0);
                }
                float skyOcclusion = clamp(skyVisibility, 0.0, 1.0);
                vec3 f0 = metallumMaterialF0V1(material, albedo);
                float nDotV = max(dot(normal, viewDirection), 0.0);
                vec3 environmentFresnel = metallumSchlickFresnelV1(f0, nDotV);
                vec3 reflectedDirection = reflect(-viewDirection, normal);
                vec3 reflectedEnvironment = metallumEnvironmentLookupV1(
                        reflectedDirection, normal, material.roughness);
                float environmentVisibility = material.kind == METALLUM_SURFACE_GLASS_V1
                        ? mix(0.46, 1.0, skyOcclusion) : skyOcclusion;
                float waterTerrainMask = 0.0;
            #ifndef METALLUM_NON_WATER_TERRAIN_V1
                if (material.kind == METALLUM_SURFACE_WATER_V1) {
                    // The terrain light coordinate already records vanilla skylight after
                    // block occlusion. Do not leave an analytic-sky floor in a cave or under
                    // a solid roof; local voxel-occluded highlights remain a separate term.
                    float waterOpenSky = smoothstep(0.20, 0.85, skyOcclusion);
                    bool waterMoonlit = (metallumEnvironment.contract.w & 2u) != 0u;
                    float waterCelestialReflection = waterMoonlit ? 0.18 : 1.0;
                    environmentVisibility = waterOpenSky * waterCelestialReflection;
                }
                float environmentStyleWeight = material.kind == METALLUM_SURFACE_WATER_V1
                        ? mix(1.0, 0.92,
                                metallumWaterStyleProfileV1().preservesPreReflectionAppearance)
                        : 1.0;
            #else
                float environmentStyleWeight = 1.0;
            #endif
                vec3 result = reflectedEnvironment * environmentFresnel
                        * environmentVisibility * (1.0 - material.roughness * 0.48)
                        * environmentStyleWeight;
                return result * material.specularScale;
            }
""";
        source = replaceExactlyOnce(source, fullMaterialEnvEval, ambientMaterialEnvEval);
        if (source == null) {
            throw new IllegalStateException("Failed to specialize metallumEvaluateMaterialEnvironmentV1 for AMBIENT_ONLY helper");
        }

        return source;
    }
}
