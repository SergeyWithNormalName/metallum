package com.metallum.client.lighting.shader;

import com.metallum.client.renderer.AdvancedLightingLayout;

/** Area emitter shape, highlight projection and clustered specular lighting. */
final class EmitterHighlightGlsl {
    private EmitterHighlightGlsl() {}

    static void appendTo(StringBuilder source) {
        // Pin the text block to column zero. Exact specialization anchors include the GLSL indentation.
        source.append("""
\
            vec4 metallumEmitterBoxV1(vec3 center, uint shape) {
                // Only the highlight moves to the flame. Cached visibility and diffuse
                // lighting still use the original source position and radius.
                bool cube = shape == 8u;
                uint compact = shape >> 5u;
                bool lantern = compact == 6u;
                if (compact == 1u) center.y -= 0.0625;
                if (compact >= 2u && compact <= 5u) {
                    center.y += 0.24;
                    float shift = (compact & 1u) == 0u ? -0.285 : 0.285;
                    if (compact <= 3u) center.x += shift;
                    else center.z += shift;
                }
                float halfSize = cube ? 0.5 : lantern ? 0.1875 : 0.085;
                return vec4(center, halfSize);
            }

            // Project the finish into the plane perpendicular to the reflected ray.
            // The grain follows the block in world space. Water films spread highlights
            // along the plane of incidence. Looking along the axis removes the stretch.
            vec3 metallumHighlightAxisV1(vec3 normal, bool metal) {
                if (!metal) return normal;
                return abs(normal.y) > 0.9 ? vec3(1, 0, 0) : vec3(normal.z, 0, -normal.x);
            }

            float metallumHighlightV1(vec4 box, vec3 ray, vec3 axis, float roughness,
                                          bool metal, bool reflected) {
                float distance = dot(box.xyz, ray);
                if (distance <= 0.0) return 0.0;
                vec3 offset = box.xyz - ray * distance;
                float d2 = dot(offset, offset);
                float axial = dot(offset, axis);
                float x2 = min(axial * axial, d2);
                float y2 = max(d2 - x2, 0.0);

                // Keep the soft rectangular core proportional to the source. The
                // narrower cross section and broader shoulders form a continuous streak.
                float spread = min(roughness * roughness * distance, 0.46);
                float radius = box.w + 0.72 * spread;
                float invArea = 1.0 / (radius * radius);
                vec2 q = vec2(x2 * 0.72, y2 * 1.62) * invArea;
                float core = 1.0 / (1.0 + q.x + q.y + 0.55 * dot(q, q));
                float width = min(1.9, (metal ? 3.25 : 1.9) * radius);
                float wing = 1.0 / (1.0 + x2 / (width * width) + (metal ? 19.0 : 7.0) * y2 * invArea);
                // Taper in the same frame as the lobe. Empty tails skip the shadow lookup.
                float fade = 1.0 - smoothstep(1.3, 3.24, x2 / (width * width) + y2 * invArea);
                float peak = mix(1.0, 0.60, clamp(spread / radius, 0.0, 1.0));
                float response = (reflected ? 0.56 : 0.95) * core
                        + (metal ? (reflected ? 1.18 : 1.55) : 0.70) * wing * wing;
                return fade * peak * response;
            }

            float metallumBoxEmitterCoverageV1(vec3 center, vec3 ray, vec3 inverseRay, float roughness, uint shape) {
                vec4 box = metallumEmitterBoxV1(center, shape);
                center = box.xyz;
                float halfSize = box.w;
                bool cube = shape == 8u;
                vec3 lower = (center - halfSize) * inverseRay;
                vec3 upper = (center + halfSize) * inverseRay;
                vec3 nearBounds = min(lower, upper);
                vec3 farBounds = max(lower, upper);
                float entry = max(0.0, max(nearBounds.x, max(nearBounds.y, nearBounds.z)));
                float exit = min(farBounds.x, min(farBounds.y, farBounds.z));
                if (exit >= entry) return 1.0;

                float along = max(dot(center, ray), 0.0);
                vec3 point = clamp(ray * along - center, vec3(-halfSize), vec3(halfSize)) + center;
                along = max(dot(point, ray), 0.0);
                vec3 gap = max(abs(ray * along - center) - halfSize, vec3(0.0));
                float width = min(cube ? 0.30 : halfSize * 0.65, 0.018 + roughness * roughness * along);
                return 1.0 - smoothstep(0.0, width * width, dot(gap, gap));
            }

            vec3 metallumEvaluateClusteredMaterialSpecularV1(
                    vec3 viewPosition,
                    vec3 normal,
                    vec3 albedo,
                    MetallumSurfaceMaterialV1 material) {
                if (metallumLighting.reserved0.w != 1u
                        || metallumLighting.capacitiesAndFlags.w != 64u
                        || metallumLighting.gridAndLightCount.z !=""").append(" ").append(
                AdvancedLightingLayout.DEPTH_SLICES).append("u").append("""
                        || dot(normal, normal) == 0.0) {
                    return vec3(0.0);
                }
                uint activeLightCount = min(
                        metallumLighting.gridAndLightCount.w,
                        metallumLighting.capacitiesAndFlags.y);
                uint cluster = metallumClusterIndexV1(viewPosition);
                uint clusterCapacity = metallumLighting.capacitiesAndFlags.x;
                if (activeLightCount == 0u || cluster >= clusterCapacity) {
                    return vec3(0.0);
                }
                MetallumClusterHeaderV1 header =
                        metallumClusterHeaderBuffer.headers[cluster];
                uint indexCapacity = metallumLighting.capacitiesAndFlags.z;
                if (header.count == 0u || header.offset > indexCapacity
                        || header.count > indexCapacity - header.offset) {
                    return vec3(0.0);
                }
                vec3 viewDirection = metallumSafeNormalV1(uintBitsToFloat(metallumLighting.reserved2.xyz) - viewPosition);
                float nDotV = dot(normal, viewDirection);
                if (nDotV <= 0.0 || material.specularScale <= 0.0) {
                    return vec3(0.0);
                }

                mat3 worldFromView = mat3(metallumVoxelShadow.worldFromView);
                vec3 mirror = reflect(-viewDirection, normal);
                vec3 worldMirror = worldFromView * mirror;
                vec3 inverseMirror = mix(vec3(-1.0), vec3(1.0),
                        greaterThanEqual(worldMirror, vec3(0.0)))
                        / max(abs(worldMirror), vec3(0.00001));
                const uint emitterShapeMask =""").append(" ").append(
                AdvancedLightingBindingAbi.LIGHT_EMITTER_SHAPE_MASK).append("u;\n").append("""
                bool metal = material.metalness > 0.5;
                bool streak = metal;
            #ifdef METALLUM_GLASS_OPTICS
                streak = streak || material.kind == METALLUM_SURFACE_GLASS_V1;
            #endif
                bool shaped = streak || material.wetness > 0.0;
                bool reflected = metallumSurfaceReflectionsSelectedV1();
                vec3 highlightAxis = metallumHighlightAxisV1(worldFromView * normal, streak);
                float alignment = dot(highlightAxis, worldMirror);
                highlightAxis *= inversesqrt(max(0.28, 1.0 - alignment * alignment));
                float bound = shaped ? 3.8 : 1.166026;
                float peakBound = shaped ? 2.50 : 1.0;
                float dominantScore = 0.0;
                uint dominantLightIndex = 0xffffffffu;
                float dominantCoverage = 0.0;
                vec3 dominantRadiance = vec3(0.0);
                vec3 metallumBlocklightScale = metallumStyleBlocklightScaleV1();
            #ifdef METALLUM_VOXEL_TERRAIN_RECEIVER_V1
                vec3 receiverCameraRelativeSpecular = worldFromView * viewPosition;
            #endif
                uint countLimit = min(
                        min(header.count, metallumLighting.extentAndClusterCap.z),
                        256u);
                for (uint candidate = 0u; candidate < countLimit; ++candidate) {
                    uint lightIndex = metallumClusterIndexBuffer.indices[
                            header.offset + candidate];
                    if (lightIndex >= activeLightCount) {
                        continue;
                    }
                    uint shape = metallumLightBuffer.lights[lightIndex].metadata.w & emitterShapeMask;
                    if (shape == 0u) {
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
                    float along = dot(toLight, mirror);
                    if (along < -1.166026 || distanceSquared - along * along > bound * bound) {
                        continue;
                    }
                    float inverseDistance = inversesqrt(max(distanceSquared, 0.000001));
                    vec3 lightDirection = toLight * inverseDistance;
                    float nDotL = max(dot(normal, lightDirection), 0.0);
                    if (nDotL == 0.0) {
                        continue;
                    }
                    float distance = distanceSquared >= 0.000001
                            ? distanceSquared * inverseDistance
                            : sqrt(max(distanceSquared, 0.0));
                    float range = max(1.0 - distance / radius, 0.0);
                    float attenuation = range * range;
                    vec3 radiance =
                            metallumLightBuffer.lights[lightIndex].linearColorIntensity.rgb
                            * attenuation * metallumBlocklightScale;
                    float score = dot(radiance * nDotL, vec3(0.2126, 0.7152, 0.0722));
                    if (score * peakBound <= dominantScore) {
                        continue;
                    }
            #ifdef METALLUM_VOXEL_TERRAIN_RECEIVER_V1
                    vec3 toLightWorld =
                            metallumLightWorldBuffer.positions[lightIndex].xyz
                            - receiverCameraRelativeSpecular;
            #else
                    vec3 toLightWorld = worldFromView * toLight;
            #endif
                    vec4 box = metallumEmitterBoxV1(toLightWorld, shape);
                    if ((metallumLightBuffer.lights[lightIndex].metadata.w & 16u) == 0u) box.xyz = toLightWorld;
                    float coverage = shaped
                            ? metallumHighlightV1(box, worldMirror,
                                    highlightAxis, material.roughness, streak, reflected)
                            : metallumBoxEmitterCoverageV1(toLightWorld, worldMirror, inverseMirror, material.roughness, shape);
                    coverage *= mix(1.0, 0.32, material.metalness);
                    score *= coverage;
                    if (score > dominantScore) {
                        dominantScore = score;
                        dominantLightIndex = lightIndex;
                        dominantCoverage = coverage;
                        dominantRadiance = radiance;
                    }
                }
                if (dominantScore == 0.0 || dominantLightIndex == 0xffffffffu) {
                    return vec3(0.0);
                }

                // This is an additive, view-dependent highlight. Unlike diffuse L3 light it
                // has no useful all-visible fallback: a missing L6 answer would let a bright
                // emitter behind solid terrain appear as a mirror-like glint. Require the same
                // completed/retained L6 page that proves direct-light visibility; environment
                // reflection remains independent of this local-light term.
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
                if (!localShadowContractValid
                        || !metallumFiniteVec3V1(viewPosition)
                        || !metallumFiniteVec3V1(normal)
                        || !metallumFiniteVec3V1(
                        metallumVoxelShadow.cameraFractionAndMinTrans.xyz)
                        || any(lessThan(
                        metallumVoxelShadow.cameraFractionAndMinTrans.xyz, vec3(0.0)))
                        || any(greaterThanEqual(
                        metallumVoxelShadow.cameraFractionAndMinTrans.xyz, vec3(1.0)))) {
                    return vec3(0.0);
                }
            #ifdef METALLUM_VOXEL_TERRAIN_RECEIVER_V1
                vec3 receiverCameraRelative = receiverCameraRelativeSpecular;
            #else
                vec3 receiverCameraRelative = worldFromView * viewPosition;
            #endif
                vec3 receiverWorldRelative =
                        metallumVoxelShadow.cameraFractionAndMinTrans.xyz
                        + receiverCameraRelative;
                vec3 receiverWorldNormal = worldFromView * normal;
                if (!metallumFiniteVec3V1(receiverCameraRelative)
                        || !metallumFiniteVec3V1(receiverWorldRelative)
                        || !metallumFiniteVec3V1(receiverWorldNormal)) {
                    return vec3(0.0);
                }
            #ifdef METALLUM_VOXEL_TERRAIN_RECEIVER_V1
                // The current L5 representation cannot distinguish a partial receiver from
                // its own quantized occluder. Keep local specular fail-closed there until that
                // geometry ambiguity is resolved; never turn it into a through-wall highlight.
                bool testReceiverPlane = true;
            #ifdef METALLUM_GLASS_OPTICS
                // The thin glass receiver uses the completed L6 entry without the
                // opaque receiver-plane veto.
                testReceiverPlane = material.kind != METALLUM_SURFACE_GLASS_V1;
            #endif
                if (testReceiverPlane && metallumVoxelPartialReceiverSurfaceV1(
                        receiverWorldRelative, receiverWorldNormal)) {
                    return vec3(0.0);
                }
            #endif
                bool proxyFailOpen = false;
#ifdef METALLUM_VOXEL_TERRAIN_RECEIVER_V1
                vec4 dominantWorldPosRadius =
                        metallumLightWorldBuffer.positions[dominantLightIndex];
                vec3 lightCameraRelative = dominantWorldPosRadius.xyz;
                float dominantRadius = max(dominantWorldPosRadius.w, 0.0);
                bool entityVisible = metallumProxyVisibilityV1(
                        receiverCameraRelative,
                        lightCameraRelative,
                        dominantLightIndex,
                        proxyFailOpen);
#else
                MetallumGpuLightV1 dominantLight =
                        metallumLightBuffer.lights[dominantLightIndex];
                vec3 lightCameraRelative = worldFromView * dominantLight.positionRadius.xyz;
                float dominantRadius = max(dominantLight.positionRadius.w, 0.0);
                bool entityVisible =
                        metallumVoxelProxyBuffer.proxies[0].minWorldRelative.w != -9999.0;
#endif
                if (!entityVisible) {
                    return vec3(0.0);
                }
                uvec4 dominantShadowRef =
                        metallumVoxelShadowRefBuffer.refs[dominantLightIndex];
                uint dominantShadowState = dominantShadowRef.x;
                if (dominantShadowState != 1u && dominantShadowState != 2u) {
                    return vec3(0.0);
                }
                vec3 visibility = metallumVoxelVisibilityV1(
                        receiverCameraRelative,
                        receiverWorldRelative,
                        receiverWorldNormal,
                        lightCameraRelative,
                        dominantRadius,
                        dominantShadowRef);
                if (!any(greaterThan(visibility, vec3(0.0)))) {
                    return vec3(0.0);
                }
                vec3 fresnel = metallumSchlickFresnelV1(
                        metallumMaterialF0V1(material, albedo), clamp(nDotV, 0.0, 1.0));
                return dominantRadiance * visibility * fresnel
                        * (material.specularScale * dominantCoverage);
            }
            """);
    }
}
