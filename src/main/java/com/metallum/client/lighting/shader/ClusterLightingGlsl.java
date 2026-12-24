package com.metallum.client.lighting.shader;

import com.metallum.client.renderer.AdvancedLightingLayout;

/** Cluster lookup and local diffuse light accumulation. */
final class ClusterLightingGlsl {
    private ClusterLightingGlsl() {}

    static void appendTo(StringBuilder source) {
        source.append("""
            uint metallumClusterIndexV1(vec3 viewPosition) {
                uvec3 grid = max(metallumLighting.gridAndLightCount.xyz, uvec3(1u));
                uint tileSize = max(metallumLighting.capacitiesAndFlags.w, 1u);
                uvec2 tile = min(
                        uvec2(max(gl_FragCoord.xy, vec2(0.0))) / tileSize,
                        grid.xy - uvec2(1u));
                float nearDepth = max(metallumLighting.depth.x, 0.0001);
                float viewDepth = max(-viewPosition.z, nearDepth);
                float rawSlice = floor(
                        log2(viewDepth) * metallumLighting.depth.z
                                + metallumLighting.depth.w);
                uint slice = uint(clamp(rawSlice, 0.0, float(grid.z - 1u)));
                return tile.x + grid.x * (tile.y + grid.y * slice);
            }

            vec3 metallumEvaluateClusteredDirectV1(
                    vec3 viewPosition,
                    vec3 normal,
                    vec3 albedo,
                    float thinSssWeight) {
                if (metallumLighting.reserved0.w != 1u
                        || metallumLighting.capacitiesAndFlags.w != 64u
                        || metallumLighting.gridAndLightCount.z !=""").append(" ").append(
                AdvancedLightingLayout.DEPTH_SLICES).append("u) {").append("""
                    return vec3(0.0);
                }
                if (dot(normal, normal) == 0.0) {
                    return vec3(0.0);
                }

                uint activeLightCount = min(
                        metallumLighting.gridAndLightCount.w,
                        metallumLighting.capacitiesAndFlags.y);
                if (activeLightCount == 0u) {
                    if (metallumVoxelShadow.worldAndFlags.w == 1u) {
                        return metallumVoxelShadow.proxyAndFrame.x > 0u
                                ? vec3(0.0, 0.5, 0.5)
                                : vec3(0.5, 0.0, 0.0);
                    }
                    return vec3(0.0);
                }
                // L6 is an optional local-shadow refinement over an otherwise valid L3 batch.
                // Its packet can be absent during a voxel/world transition, so a bad L6
                // contract must fall back to unshadowed direct light instead of blacking out
                // every clustered source in the fragment.
                bool localShadowContractValid = !(metallumVoxelShadow.caps.x != 5u
                        || metallumVoxelShadow.worldAndFlags.z != 1u
                        || metallumVoxelShadow.caps.y == 0u
                        || metallumVoxelShadow.caps.y > 3u
                        || metallumVoxelShadow.caps.z == 0u
                        || metallumVoxelShadow.caps.z > 96u
                        || metallumVoxelShadow.caps.w != activeLightCount
                        || metallumVoxelShadow.caps.w > 4096u
                        || any(notEqual(
                        metallumVoxelShadow.contract.xy,
                        metallumLighting.frameIdAndGeneration.zw))
                        || any(notEqual(
                        metallumVoxelShadow.proxyAndFrame.zw,
                        metallumLighting.frameIdAndGeneration.xy))
                        || metallumVoxelShadow.proxyAndFrame.y > 32u
                        || metallumVoxelShadow.proxyAndFrame.x
                        > metallumVoxelShadow.proxyAndFrame.y);

                uint cluster = metallumClusterIndexV1(viewPosition);
                uint clusterCapacity = metallumLighting.capacitiesAndFlags.x;
                if (cluster >= clusterCapacity) {
                    if (metallumVoxelShadow.worldAndFlags.w == 1u) {
                        return metallumVoxelShadow.proxyAndFrame.x > 0u
                                ? vec3(0.0, 0.5, 0.5)
                                : vec3(0.5, 0.0, 0.0);
                    }
                    return vec3(0.0);
                }

                MetallumClusterHeaderV1 header =
                        metallumClusterHeaderBuffer.headers[cluster];
                uint indexCapacity = metallumLighting.capacitiesAndFlags.z;
                if (header.offset > indexCapacity
                        || header.count > indexCapacity - header.offset) {
                    if (metallumVoxelShadow.worldAndFlags.w == 1u) {
                        return metallumVoxelShadow.proxyAndFrame.x > 0u
                                ? vec3(0.0, 0.5, 0.5)
                                : vec3(0.5, 0.0, 0.0);
                    }
                    return vec3(0.0);
                }

                uint countLimit = min(
                        min(header.count, metallumLighting.extentAndClusterCap.z),
                        256u);

                if (!metallumFiniteVec3V1(viewPosition)
                        || !metallumFiniteVec3V1(normal)) {
                    return vec3(0.0);
                }
                if (localShadowContractValid
                        && (!metallumFiniteVec3V1(
                        metallumVoxelShadow.cameraFractionAndMinTrans.xyz)
                        || any(lessThan(
                        metallumVoxelShadow.cameraFractionAndMinTrans.xyz, vec3(0.0)))
                        || any(greaterThanEqual(
                        metallumVoxelShadow.cameraFractionAndMinTrans.xyz, vec3(1.0))))) {
                    localShadowContractValid = false;
                }
                // Receiver state is invariant across every candidate in this fragment. Keep
                // these matrix multiplies out of the potentially 256-light exact loop.
                vec3 receiverCameraRelative = vec3(0.0);
                vec3 receiverWorldRelative = vec3(0.0);
                vec3 receiverWorldNormal = vec3(0.0);
                // Only Sodium terrain has L5's quantized partial-block receiver geometry.
                // Entity vertices are free-form model surfaces, so treating any fractional
                // coordinate as a partial block would skip their L6 occlusion entirely.
                bool partialReceiverSurface = false;
                if (localShadowContractValid) {
                    receiverCameraRelative =
                            mat3(metallumVoxelShadow.worldFromView) * viewPosition;
                    receiverWorldRelative =
                            metallumVoxelShadow.cameraFractionAndMinTrans.xyz
                            + receiverCameraRelative;
                    receiverWorldNormal =
                            mat3(metallumVoxelShadow.worldFromView) * normal;
                    if (!metallumFiniteVec3V1(receiverCameraRelative)
                            || !metallumFiniteVec3V1(receiverWorldRelative)
                            || !metallumFiniteVec3V1(receiverWorldNormal)) {
                        localShadowContractValid = false;
                    }
            #ifdef METALLUM_VOXEL_TERRAIN_RECEIVER_V1
                    else {
                        partialReceiverSurface = metallumVoxelPartialReceiverSurfaceV1(
                                receiverWorldRelative, receiverWorldNormal);
                    }
            #endif
                }

                vec3 direct = vec3(0.0);
                vec3 metallumBlocklightScale = metallumStyleBlocklightScaleV1();
                uint evaluated = 0u;
                bool hitEntityProxy = false;
                for (uint candidate = 0u; candidate < countLimit; ++candidate) {
                    uint lightIndex = metallumClusterIndexBuffer.indices[
                            header.offset + candidate];
                    if (lightIndex >= activeLightCount) {
                        continue;
                    }

                    vec4 lightPositionRadius =
                            metallumLightBuffer.lights[lightIndex].positionRadius;
                    float radius = max(lightPositionRadius.w, 0.0);
                    vec3 toLight = lightPositionRadius.xyz - viewPosition;
                    float distanceSquared = dot(toLight, toLight);
                    if (radius <= 0.0 || distanceSquared >= radius * radius) {
                        continue;
                    }

                    float inverseDistance = inversesqrt(max(distanceSquared, 0.000001));
                    float signedNdotL = dot(normal, toLight * inverseDistance);
                    float nDotL = max(signedNdotL, 0.0);
                    float backNdotL = 0.0;
                    bool evaluateBackSss = false;
                    // Approximate-direct and retained stale pages cannot authorize a new
                    // back-light term; only a current READY page proves local occlusion.
                    if (thinSssWeight > 0.0 && signedNdotL < 0.0
                            && localShadowContractValid && !partialReceiverSurface) {
                        backNdotL = -signedNdotL;
                        evaluateBackSss = true;
                    }
                    if (nDotL == 0.0 && !evaluateBackSss) {
                        continue;
                    }
                    // Reuse the reciprocal square root already issued for normalization on
                    // the common path. Keep the original expression inside its epsilon guard.
                    float distance = distanceSquared >= 0.000001
                            ? distanceSquared * inverseDistance
                            : sqrt(max(distanceSquared, 0.0));
                    float range = max(1.0 - distance / radius, 0.0);
                    float attenuation = range * range;
                    vec3 radiance = metallumLightBuffer.lights[lightIndex].linearColorIntensity.rgb
                            * metallumBlocklightScale;
                    vec3 visibility = vec3(1.0);
                    uvec4 shadowRef = uvec4(0u);
                    bool shadowPageUsable = false;
                    if (evaluateBackSss) {
                        if (!any(greaterThan(radiance, vec3(0.0)))) {
                            continue;
                        }
                        // Reject approximate, stale and in-flight pages before paying for
                        // proxy or cached-visibility work on a back-facing candidate.
                        shadowRef = metallumVoxelShadowRefBuffer.refs[lightIndex];
                        if (shadowRef.x != 1u) {
                            continue;
                        }
                        shadowPageUsable = true;
                    }
                    bool evaluateShadow = localShadowContractValid && !partialReceiverSurface
                            && (nDotL > 0.0 || evaluateBackSss)
                            && any(greaterThan(radiance, vec3(0.0)));
                    if (evaluateShadow) {
                        bool proxyFailOpen = false;
#ifdef METALLUM_VOXEL_TERRAIN_RECEIVER_V1
                        vec3 lightCameraRelative =
                                metallumLightWorldBuffer.positions[lightIndex].xyz;
                        bool entityVisible = metallumProxyVisibilityV1(
                                receiverCameraRelative,
                                lightCameraRelative,
                                lightIndex,
                                proxyFailOpen);
#else
                        vec3 lightCameraRelative =
                                mat3(metallumVoxelShadow.worldFromView) * lightPositionRadius.xyz;
                        bool entityVisible =
                                metallumVoxelProxyBuffer.proxies[0].minWorldRelative.w != -9999.0;
#endif
                        if (!entityVisible) {
                            hitEntityProxy = true;
                            visibility = vec3(0.0);
                        } else {
                            if (!evaluateBackSss) {
                                shadowRef = metallumVoxelShadowRefBuffer.refs[lightIndex];
                            }
                            uint shadowState = shadowRef.x;
                            if (shadowState == 0u) {
                                visibility = vec3(1.0);
                            } else if (shadowState == 1u || shadowState == 2u) {
                                shadowPageUsable = shadowState == 1u;
                                visibility = metallumVoxelVisibilityV1(
                                        receiverCameraRelative,
                                        receiverWorldRelative,
                                        receiverWorldNormal,
                                        lightCameraRelative,
                                        radius,
                                        shadowRef);
                            } else {
                                visibility = vec3(0.0);
                            }
                        }
                    }
            #ifdef METALLUM_ENTITY_RECEIVER_V1
                    // The zero ref also covers a missing L6 packet. Only reject
                    // unproven block light. A held light has no lightmap entry.
                    const uint preparedBlockSource = 1u << 4u; // METALLUM_PREPARED_BLOCK_SOURCE_V1
                    if (shadowRef.x == 0u
                            && (metallumLightBuffer.lights[lightIndex].metadata.w & preparedBlockSource) != 0u) {
                        visibility *= metallumLightingTint.a;
                    }
            #endif
                    float localSssWeight = shadowPageUsable
                            ? clamp(thinSssWeight, 0.0, 3.0) : 0.0;
                    // Keep front lighting intact and add only the bounded SSS back-light lobe.
                    float diffuseNdotL = max(nDotL, localSssWeight * backNdotL);
                    vec3 unshadowedContribution = albedo
                            * radiance
                            * (attenuation * diffuseNdotL * 0.31830988618);
                    direct += unshadowedContribution * visibility;
                    evaluated += 1u;
                }
                if (metallumVoxelShadow.worldAndFlags.w == 1u) {
                    if (hitEntityProxy) {
                        direct += vec3(1.0, 0.0, 1.0);
                    } else if (metallumVoxelShadow.proxyAndFrame.x > 0u) {
                        direct += vec3(0.0, 0.5, 0.5);
                    } else {
                        direct += vec3(0.5, 0.0, 0.0);
                    }
                }
                return direct;
            }

            // Preserve the original one-sided behavior for every existing non-LabPBR call site.
            vec3 metallumEvaluateClusteredDirectV1(
                    vec3 viewPosition,
                    vec3 normal,
                    vec3 albedo) {
                return metallumEvaluateClusteredDirectV1(
                        viewPosition, normal, albedo, 0.0);
            }

            """);
    }
}
