package com.metallum.client.lighting.shader;

/** Sun shadows, clouds, caustics and ambient illumination. */
final class EnvironmentLightingGlsl {
    private EnvironmentLightingGlsl() {}

    static void appendTo(StringBuilder source) {
        source.append("""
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
            """);
    }
}
