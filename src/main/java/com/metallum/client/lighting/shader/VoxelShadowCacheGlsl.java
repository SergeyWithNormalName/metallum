package com.metallum.client.lighting.shader;

/** Cached cubemap visibility, filtering and fallback selection. */
final class VoxelShadowCacheGlsl {
    private VoxelShadowCacheGlsl() {}

    static void appendTo(StringBuilder source) {
        source.append("""
            vec3 metallumVoxelCubeFaceUvV1(vec3 direction) {
                vec3 magnitude = abs(direction);
                float major = max(magnitude.x, max(magnitude.y, magnitude.z));
                if (!metallumFiniteVec3V1(direction)
                        || !(major > 0.000001) || isnan(major) || isinf(major)) {
                    return vec3(-1.0);
                }
                if (magnitude.x >= magnitude.y && magnitude.x >= magnitude.z) {
                    if (direction.x >= 0.0) {
                        return vec3(0.0, vec2(-direction.z, -direction.y) / major);
                    }
                    return vec3(1.0, vec2(direction.z, -direction.y) / major);
                }
                if (magnitude.y >= magnitude.z) {
                    if (direction.y >= 0.0) {
                        return vec3(2.0, vec2(direction.x, direction.z) / major);
                    }
                    return vec3(3.0, vec2(direction.x, -direction.z) / major);
                }
                if (direction.z >= 0.0) {
                    return vec3(4.0, vec2(direction.x, -direction.y) / major);
                }
                return vec3(5.0, vec2(-direction.x, -direction.y) / major);
            }

            vec3 metallumVoxelCubeDirectionV1(uint face, vec2 uv) {
                if (face == 0u) {
                    return vec3(1.0, -uv.y, -uv.x);
                }
                if (face == 1u) {
                    return vec3(-1.0, -uv.y, uv.x);
                }
                if (face == 2u) {
                    return vec3(uv.x, 1.0, uv.y);
                }
                if (face == 3u) {
                    return vec3(uv.x, -1.0, -uv.y);
                }
                if (face == 4u) {
                    return vec3(uv.x, -uv.y, 1.0);
                }
                if (face == 5u) {
                    return vec3(-uv.x, -uv.y, -1.0);
                }
                return vec3(0.0);
            }

            // L5 stores an occupied partial block in fixed 4x subcells, while the terrain
            // receiver still has its exact model-space position. For example, a path block
            // surface at y=15/16 shares a cached hit with the top 1/4-high voxel cell. Treating
            // that earlier quantized hit as an occluder makes the block shadow itself in the
            // cubemap's texel pattern. L6 is optional, so preserve the unshadowed L3 result for
            // only this receiver surface; the same partial block remains an L5 occluder for
            // every other surface.
            bool metallumVoxelPartialReceiverSurfaceV1(
                    vec3 receiverWorldRelative,
                    vec3 receiverWorldNormal) {
                if (!metallumFiniteVec3V1(receiverWorldRelative)
                        || !metallumFiniteVec3V1(receiverWorldNormal)) {
                    return false;
                }
                vec3 absoluteNormal = abs(receiverWorldNormal);
                float dominantNormal = max(
                        absoluteNormal.x, max(absoluteNormal.y, absoluteNormal.z));
                if (!(dominantNormal > 0.000001)) {
                    return false;
                }
                float surfaceCoordinate = absoluteNormal.x >= absoluteNormal.y
                        && absoluteNormal.x >= absoluteNormal.z
                        ? receiverWorldRelative.x
                        : (absoluteNormal.y >= absoluteNormal.z
                        ? receiverWorldRelative.y : receiverWorldRelative.z);
                float surfaceFraction = fract(surfaceCoordinate);
                const float fullBlockSurfaceEpsilon = 0.002;
                return surfaceFraction > fullBlockSurfaceEpsilon
                        && surfaceFraction < 1.0 - fullBlockSurfaceEpsilon;
            }

            vec3 metallumVoxelCachedTexelVisibilityV1(
                    uint baseHitIndex,
                    uint cacheFaceEdge,
                    uint face,
                    ivec2 texel,
                    vec3 lightToReceiver,
                    float receiverDistance,
                    vec3 receiverWorldNormal) {
                if (face >= 6u || any(lessThan(texel, ivec2(0)))
                        || any(greaterThanEqual(texel, ivec2(int(cacheFaceEdge))))) {
                    return vec3(0.0);
                }
                float cacheFaceEdgeFloat = float(cacheFaceEdge);
                vec2 texelUv = (vec2(texel) + vec2(0.5))
                        * (2.0 / cacheFaceEdgeFloat) - 1.0;
                vec3 cacheDirection = metallumVoxelCubeDirectionV1(face, texelUv);
                float cacheDirectionLengthSquared = dot(cacheDirection, cacheDirection);
                if (!(cacheDirectionLengthSquared > 0.000001)
                        || !metallumFiniteVec3V1(cacheDirection)) {
                    return vec3(0.0);
                }
                cacheDirection *= inversesqrt(cacheDirectionLengthSquared);
                float normalLengthSquared = dot(receiverWorldNormal, receiverWorldNormal);
                float planeDenominator = dot(receiverWorldNormal, cacheDirection);
                bool receiverPlaneValid = normalLengthSquared > 0.000001
                        && abs(planeDenominator) > 0.000001;
                float receiverPlaneDistance = 0.0;
                if (receiverPlaneValid) {
                    receiverPlaneDistance = dot(receiverWorldNormal, lightToReceiver)
                            / planeDenominator;
                    receiverPlaneValid = !isnan(receiverPlaneDistance)
                            && !isinf(receiverPlaneDistance)
                            && receiverPlaneDistance > 0.0;
                }
                uint texelIndex = (face * cacheFaceEdge + uint(texel.y))
                        * cacheFaceEdge + uint(texel.x);
                uint firstHit = baseHitIndex + texelIndex * 4u;
                vec3 visibility = vec3(1.0);
                for (uint layer = 0u; layer < 4u; ++layer) {
                    uvec2 packed = metallumVoxelVisibilityCache.hits[firstHit + layer];
                    float hitDistance = uintBitsToFloat(packed.x);
                    uint packedRgb = packed.y;
                    if (isnan(hitDistance) || hitDistance < 0.0
                            || (packedRgb & 0xff000000u) != 0xff000000u) {
                        return vec3(0.0);
                    }
                    vec3 hitVisibility = vec3(
                            float(packedRgb & 255u),
                            float((packedRgb >> 8u) & 255u),
                            float((packedRgb >> 16u) & 255u)) * (1.0 / 255.0);
                    // This is a numerical coincidence tolerance, not a shadow bias. A broad
                    // self-hit allowance makes a real caster just in front of the receiver look
                    // like the receiver itself, visibly detaching its shadow (Peter-panning).
                    // The tangent-plane test below already recognizes a cached ray landing on
                    // the receiver surface; two millimetres only covers float/DDA ordering.
                    const float receiverCoincidenceEpsilon = 0.002;
                    if (isinf(hitDistance)
                            || receiverDistance <= hitDistance + receiverCoincidenceEpsilon) {
                        return visibility;
                    }
                    // The cache stores one centre ray per cubemap texel.  A flat receiver can
                    // therefore lie behind that ray's own first voxel hit even though no blocker
                    // separates the actual receiver point from the light.  Recognize that shared
                    // tangent plane before applying the cached attenuation; a real blocker is
                    // materially in front of the receiver plane and remains shadowed.
                    if (receiverPlaneValid
                            && hitDistance + receiverCoincidenceEpsilon >= receiverPlaneDistance) {
                        return visibility;
                    }
                    visibility = hitVisibility;
                    if (!any(greaterThan(visibility, vec3(0.0)))) {
                        return vec3(0.0);
                    }
                }
                return visibility;
            }

            uvec3 metallumVoxelResolveTapV1(
                    uint cacheFaceEdge,
                    uint sourceFace,
                    ivec2 logicalTexel) {
                bool tapInsideFace = all(greaterThanEqual(logicalTexel, ivec2(0)))
                        && all(lessThan(logicalTexel, ivec2(int(cacheFaceEdge))));
                if (tapInsideFace) {
                    return uvec3(sourceFace, uvec2(logicalTexel));
                }
                float cacheFaceEdgeFloat = float(cacheFaceEdge);
                vec2 logicalUv = (vec2(logicalTexel) + vec2(0.5))
                        * (2.0 / cacheFaceEdgeFloat) - 1.0;
                vec3 tapDirection = metallumVoxelCubeDirectionV1(sourceFace, logicalUv);
                vec3 tapFaceUv = metallumVoxelCubeFaceUvV1(tapDirection);
                if (tapFaceUv.x < 0.0 || tapFaceUv.x >= 6.0) {
                    return uvec3(6u, 0u, 0u);
                }
                uint tapFace = uint(tapFaceUv.x);
                ivec2 tapTexel = clamp(
                        ivec2(floor((tapFaceUv.yz * 0.5 + 0.5)
                        * cacheFaceEdgeFloat)),
                        ivec2(0),
                        ivec2(int(cacheFaceEdge) - 1));
                return uvec3(tapFace, uvec2(tapTexel));
            }

            uint metallumVoxelTapIdV1(uvec3 tap, uint cacheFaceEdge) {
                if (tap.x >= 6u || tap.y >= cacheFaceEdge || tap.z >= cacheFaceEdge) {
                    return 0xffffffffu;
                }
                return (tap.x * cacheFaceEdge + tap.z) * cacheFaceEdge + tap.y;
            }

            vec3 metallumVoxelResolvedTapVisibilityV1(
                    uint baseHitIndex,
                    uint cacheFaceEdge,
                    uvec3 tap,
                    vec3 lightToReceiver,
                    float receiverDistance,
                    vec3 receiverWorldNormal) {
                if (tap.x >= 6u || tap.y >= cacheFaceEdge || tap.z >= cacheFaceEdge) {
                    return vec3(0.0);
                }
                return metallumVoxelCachedTexelVisibilityV1(
                        baseHitIndex,
                        cacheFaceEdge,
                        tap.x,
                        ivec2(tap.yz),
                        lightToReceiver,
                        receiverDistance,
                        receiverWorldNormal);
            }

            bool metallumVoxelTapLayer0ProvesVisibleV1(
                    uint baseHitIndex,
                    uint cacheFaceEdge,
                    uvec3 tap,
                    float receiverDistance) {
                if (tap.x >= 6u || tap.y >= cacheFaceEdge || tap.z >= cacheFaceEdge) {
                    return false;
                }
                uint texelIndex = (tap.x * cacheFaceEdge + tap.z)
                        * cacheFaceEdge + tap.y;
                uint firstHit = baseHitIndex + texelIndex * 4u;
                uvec2 packed = metallumVoxelVisibilityCache.hits[firstHit];
                float hitDistance = uintBitsToFloat(packed.x);
                if (isnan(hitDistance) || hitDistance < 0.0
                        || (packed.y & 0xff000000u) != 0xff000000u) {
                    return false;
                }
                const float receiverCoincidenceEpsilon = 0.002;
                return isinf(hitDistance)
                        || receiverDistance <= hitDistance + receiverCoincidenceEpsilon;
            }

            vec3 metallumVoxelCachedVisibilityV1(
                    uint baseHitIndex,
                    uint cacheFaceEdge,
                    vec3 lightToReceiver,
                    float receiverDistance,
                    vec3 receiverWorldNormal) {
                if (!metallumFiniteVec3V1(lightToReceiver)
                        || !(receiverDistance > 0.0001)
                        || isnan(receiverDistance) || isinf(receiverDistance)
                        || (cacheFaceEdge != 8u && cacheFaceEdge != 16u
                        && cacheFaceEdge != 32u && cacheFaceEdge != 64u)) {
                    return vec3(0.0);
                }
                uint faceTexels = cacheFaceEdge * cacheFaceEdge;
                uint pageHitCount = faceTexels * 6u * 4u;
                int atlasHitCountSigned = metallumVoxelShadow.cameraBlockAndFlags.w;
                if (atlasHitCountSigned <= 0) {
                    return vec3(0.0);
                }
                uint atlasHitCount = uint(atlasHitCountSigned);
                if (baseHitIndex > atlasHitCount
                        || pageHitCount > atlasHitCount - baseHitIndex) {
                    return vec3(0.0);
                }
                vec3 faceUv = metallumVoxelCubeFaceUvV1(lightToReceiver);
                if (faceUv.x < 0.0 || faceUv.x >= 6.0) {
                    return vec3(0.0);
                }
                uint face = uint(faceUv.x);
                float cacheFaceEdgeFloat = float(cacheFaceEdge);
                vec2 texelPosition = (faceUv.yz * 0.5 + 0.5)
                        * cacheFaceEdgeFloat - vec2(0.5);
                ivec2 nearestTexel = clamp(
                        ivec2(floor(texelPosition + vec2(0.5))),
                        ivec2(0),
                        ivec2(int(cacheFaceEdge) - 1));
                return metallumVoxelCachedTexelVisibilityV1(
                        baseHitIndex, cacheFaceEdge, face, nearestTexel,
                        lightToReceiver, receiverDistance, receiverWorldNormal);
            }

            vec3 metallumVoxelSoftCachedVisibilityV1(
                    uint baseHitIndex,
                    uint cacheFaceEdge,
                    vec3 lightToReceiver,
                    float receiverDistance,
                    vec3 receiverWorldNormal,
                    vec3 nearestVisibility) {
                if (!metallumFiniteVec3V1(lightToReceiver)
                        || !(receiverDistance > 0.0001)
                        || isnan(receiverDistance) || isinf(receiverDistance)
                        || !metallumFiniteVec3V1(nearestVisibility)
                        || any(lessThan(nearestVisibility, vec3(0.0)))
                        || any(greaterThan(nearestVisibility, vec3(1.0)))
                        || (cacheFaceEdge != 8u && cacheFaceEdge != 16u
                        && cacheFaceEdge != 32u && cacheFaceEdge != 64u)) {
                    return vec3(0.0);
                }
                uint faceTexels = cacheFaceEdge * cacheFaceEdge;
                uint pageHitCount = faceTexels * 6u * 4u;
                int atlasHitCountSigned = metallumVoxelShadow.cameraBlockAndFlags.w;
                if (atlasHitCountSigned <= 0) {
                    return vec3(0.0);
                }
                uint atlasHitCount = uint(atlasHitCountSigned);
                if (baseHitIndex > atlasHitCount
                        || pageHitCount > atlasHitCount - baseHitIndex) {
                    return vec3(0.0);
                }
                vec3 faceUv = metallumVoxelCubeFaceUvV1(lightToReceiver);
                if (faceUv.x < 0.0 || faceUv.x >= 6.0) {
                    return vec3(0.0);
                }
                uint face = uint(faceUv.x);
                float cacheFaceEdgeFloat = float(cacheFaceEdge);
                vec2 texelPosition = (faceUv.yz * 0.5 + 0.5)
                        * cacheFaceEdgeFloat - vec2(0.5);
                ivec2 lowerTexel = ivec2(floor(texelPosition));
                vec2 blend = texelPosition - vec2(lowerTexel);
                float faceEdgeDistanceTexels = (1.0 - max(
                        abs(faceUv.y), abs(faceUv.z))) * 0.5 * cacheFaceEdgeFloat;
                uvec3 extraTap0;
                uvec3 extraTap1;
                uvec3 extraTap2;
                vec3 extraWeight;
                float nearestWeight;
                if (faceEdgeDistanceTexels >= 1.5) {
                    // Here the full bilinear footprint is inside the source face and the
                    // old smoothstep is exactly one. Keep the same four taps and ordered
                    // accumulation while skipping seam remapping and dead triangle math.
                    uvec3 tap00 = uvec3(face, uvec2(lowerTexel));
                    uvec3 tap10 = uvec3(face, uvec2(lowerTexel + ivec2(1, 0)));
                    uvec3 tap01 = uvec3(face, uvec2(lowerTexel + ivec2(0, 1)));
                    uvec3 tap11 = uvec3(face, uvec2(lowerTexel + ivec2(1, 1)));
                    vec4 softWeight = vec4(
                            (1.0 - blend.x) * (1.0 - blend.y),
                            blend.x * (1.0 - blend.y),
                            (1.0 - blend.x) * blend.y,
                            blend.x * blend.y);
                    if (blend.x < 0.5 && blend.y < 0.5) {
                        nearestWeight = softWeight.x;
                        extraTap0 = tap10;
                        extraTap1 = tap01;
                        extraTap2 = tap11;
                        extraWeight = softWeight.yzw;
                    } else if (blend.x >= 0.5 && blend.y < 0.5) {
                        nearestWeight = softWeight.y;
                        extraTap0 = tap00;
                        extraTap1 = tap01;
                        extraTap2 = tap11;
                        extraWeight = softWeight.xzw;
                    } else if (blend.x < 0.5) {
                        nearestWeight = softWeight.z;
                        extraTap0 = tap00;
                        extraTap1 = tap10;
                        extraTap2 = tap11;
                        extraWeight = softWeight.xyw;
                    } else {
                        nearestWeight = softWeight.w;
                        extraTap0 = tap00;
                        extraTap1 = tap10;
                        extraTap2 = tap01;
                        extraWeight = softWeight.xyz;
                    }
                } else {
                    uvec3 tap00 = metallumVoxelResolveTapV1(
                            cacheFaceEdge, face, lowerTexel);
                    uvec3 tap10 = metallumVoxelResolveTapV1(
                            cacheFaceEdge, face, lowerTexel + ivec2(1, 0));
                    uvec3 tap01 = metallumVoxelResolveTapV1(
                            cacheFaceEdge, face, lowerTexel + ivec2(0, 1));
                    uvec3 tap11 = metallumVoxelResolveTapV1(
                            cacheFaceEdge, face, lowerTexel + ivec2(1, 1));
                    uint id00 = metallumVoxelTapIdV1(tap00, cacheFaceEdge);
                    uint id10 = metallumVoxelTapIdV1(tap10, cacheFaceEdge);
                    uint id01 = metallumVoxelTapIdV1(tap01, cacheFaceEdge);
                    uint id11 = metallumVoxelTapIdV1(tap11, cacheFaceEdge);
                    vec4 bilinearWeight = vec4(
                            (1.0 - blend.x) * (1.0 - blend.y),
                            blend.x * (1.0 - blend.y),
                            (1.0 - blend.x) * blend.y,
                            blend.x * blend.y);
                    uvec2 diagonal00And11 = uvec2(min(id00, id11), max(id00, id11));
                    uvec2 diagonal10And01 = uvec2(min(id10, id01), max(id10, id01));
                    bool use00And11 = diagonal00And11.x < diagonal10And01.x
                            || (diagonal00And11.x == diagonal10And01.x
                            && diagonal00And11.y <= diagonal10And01.y);
                    vec4 triangleWeight;
                    if (use00And11 && blend.x >= blend.y) {
                        triangleWeight = vec4(
                                1.0 - blend.x, blend.x - blend.y, 0.0, blend.y);
                    } else if (use00And11) {
                        triangleWeight = vec4(
                                1.0 - blend.y, 0.0, blend.y - blend.x, blend.x);
                    } else if (blend.x + blend.y <= 1.0) {
                        triangleWeight = vec4(
                                1.0 - blend.x - blend.y, blend.x, blend.y, 0.0);
                    } else {
                        triangleWeight = vec4(
                                0.0, 1.0 - blend.y, 1.0 - blend.x,
                                blend.x + blend.y - 1.0);
                    }
                    float interiorWeight = smoothstep(
                            0.0, 1.5, faceEdgeDistanceTexels);
                    vec4 softWeight = mix(
                            triangleWeight, bilinearWeight, interiorWeight);
                    ivec2 nearestTexel = clamp(
                            ivec2(floor(texelPosition + vec2(0.5))),
                            ivec2(0),
                            ivec2(int(cacheFaceEdge) - 1));
                    uint nearestId = (face * cacheFaceEdge + uint(nearestTexel.y))
                            * cacheFaceEdge + uint(nearestTexel.x);
                    if (id00 == nearestId) {
                        nearestWeight = softWeight.x;
                        extraTap0 = tap10;
                        extraTap1 = tap01;
                        extraTap2 = tap11;
                        extraWeight = softWeight.yzw;
                    } else if (id10 == nearestId) {
                        nearestWeight = softWeight.y;
                        extraTap0 = tap00;
                        extraTap1 = tap01;
                        extraTap2 = tap11;
                        extraWeight = softWeight.xzw;
                    } else if (id01 == nearestId) {
                        nearestWeight = softWeight.z;
                        extraTap0 = tap00;
                        extraTap1 = tap10;
                        extraTap2 = tap11;
                        extraWeight = softWeight.xyw;
                    } else if (id11 == nearestId) {
                        nearestWeight = softWeight.w;
                        extraTap0 = tap00;
                        extraTap1 = tap10;
                        extraTap2 = tap01;
                        extraWeight = softWeight.xyz;
                    } else {
                        return vec3(0.0);
                    }
                }
                if (all(equal(nearestVisibility, vec3(1.0)))) {
                    if (metallumVoxelTapLayer0ProvesVisibleV1(
                            baseHitIndex, cacheFaceEdge, extraTap0, receiverDistance)) {
                        if (metallumVoxelTapLayer0ProvesVisibleV1(
                                baseHitIndex, cacheFaceEdge, extraTap1, receiverDistance)) {
                            if (metallumVoxelTapLayer0ProvesVisibleV1(
                                    baseHitIndex, cacheFaceEdge, extraTap2, receiverDistance)) {
                                vec3 allVisible = nearestVisibility * nearestWeight
                                        + vec3(1.0) * extraWeight.x
                                        + vec3(1.0) * extraWeight.y
                                        + vec3(1.0) * extraWeight.z;
                                if (!metallumFiniteVec3V1(allVisible)) {
                                    return vec3(0.0);
                                }
                                return clamp(allVisible, vec3(0.0), vec3(1.0));
                            }
                        }
                    }
                }
                vec3 visibility0 = metallumVoxelResolvedTapVisibilityV1(
                        baseHitIndex, cacheFaceEdge, extraTap0,
                        lightToReceiver, receiverDistance, receiverWorldNormal);
                vec3 visibility1 = metallumVoxelResolvedTapVisibilityV1(
                        baseHitIndex, cacheFaceEdge, extraTap1,
                        lightToReceiver, receiverDistance, receiverWorldNormal);
                vec3 visibility2 = metallumVoxelResolvedTapVisibilityV1(
                        baseHitIndex, cacheFaceEdge, extraTap2,
                        lightToReceiver, receiverDistance, receiverWorldNormal);
                vec3 visibility = nearestVisibility * nearestWeight
                        + visibility0 * extraWeight.x
                        + visibility1 * extraWeight.y
                        + visibility2 * extraWeight.z;
                if (!metallumFiniteVec3V1(visibility)) {
                    return vec3(0.0);
                }
                return clamp(visibility, vec3(0.0), vec3(1.0));
            }

            float metallumVoxelDistanceFadeV1(vec3 lightCameraRelative, float lightRadius) {
                ivec4 outerOriginAndSpan = metallumVoxelShadow.caps.y >= 3u
                        ? metallumVoxelShadow.levelOriginAndSpan2
                        : metallumVoxelShadow.levelOriginAndSpan1;
                vec3 levelMinCameraRelative = vec3(outerOriginAndSpan.xyz - metallumVoxelShadow.cameraBlockAndFlags.xyz)
                        - metallumVoxelShadow.cameraFractionAndMinTrans.xyz;
                vec3 levelMaxCameraRelative = levelMinCameraRelative + vec3(float(outerOriginAndSpan.w));
                vec3 distToMin = lightCameraRelative - levelMinCameraRelative;
                vec3 distToMax = levelMaxCameraRelative - lightCameraRelative;
                float minDistToBoundary = min(min(distToMin.x, distToMax.x), min(min(distToMin.y, distToMax.y), min(distToMin.z, distToMax.z)));
                float fadeMargin = max(16.0, float(outerOriginAndSpan.w) * 0.08);
                float rawFade = 1.0 - clamp((minDistToBoundary - max(lightRadius, 0.0)) / fadeMargin, 0.0, 1.0);
                return rawFade * rawFade * (3.0 - 2.0 * rawFade);
            }
            vec3 metallumVoxelVisibilityV1(
                    vec3 receiverCameraRelative,
                    vec3 receiverWorldRelative,
                    vec3 receiverWorldNormal,
                    vec3 lightCameraRelative,
                    float lightRadius,
                    uvec4 shadowRef) {
                uint atlasByteOffset = shadowRef.y;
                uint atlasOffsetHigh = shadowRef.z;
                uint cacheFaceEdge = shadowRef.w;
                if (atlasOffsetHigh != 0u || (atlasByteOffset & 255u) != 0u
                        || (cacheFaceEdge != 8u && cacheFaceEdge != 16u
                        && cacheFaceEdge != 32u && cacheFaceEdge != 64u)) {
                    return vec3(0.0);
                }
                ivec3 cameraBlock = metallumVoxelShadow.cameraBlockAndFlags.xyz;
                if (any(lessThan(cameraBlock, ivec3(-500000000)))
                        || any(greaterThan(cameraBlock, ivec3(500000000)))
                        || !metallumFiniteVec3V1(receiverCameraRelative)
                        || !metallumFiniteVec3V1(receiverWorldRelative)
                        || !metallumFiniteVec3V1(receiverWorldNormal)
                        || !metallumFiniteVec3V1(lightCameraRelative)
                        || !metallumFiniteVec3V1(
                        metallumVoxelShadow.cameraFractionAndMinTrans.xyz)
                        || any(lessThan(
                        metallumVoxelShadow.cameraFractionAndMinTrans.xyz, vec3(0.0)))
                        || any(greaterThanEqual(
                        metallumVoxelShadow.cameraFractionAndMinTrans.xyz, vec3(1.0)))) {
                    return vec3(0.0);
                }
                vec3 lightWorldRelative =
                        metallumVoxelShadow.cameraFractionAndMinTrans.xyz
                        + lightCameraRelative;
                if (!metallumFiniteVec3V1(lightWorldRelative)) {
                    return vec3(0.0);
                }
                vec3 lightToReceiver = receiverWorldRelative - lightWorldRelative;
                float receiverDistance = length(lightToReceiver);
                vec3 nearestVisibility = metallumVoxelCachedVisibilityV1(
                        atlasByteOffset >> 3u,
                        cacheFaceEdge,
                        lightToReceiver,
                        receiverDistance,
                        receiverWorldNormal);
                // A resident L6 page is a discretized cubemap. Filtering must happen on
                // every valid page, not only on a later-selected brightest source: otherwise
                // overlapping local lights retain visibly pixelated shadow silhouettes.
                vec3 softVisibility = metallumVoxelSoftCachedVisibilityV1(
                        atlasByteOffset >> 3u,
                        cacheFaceEdge,
                        lightToReceiver,
                        receiverDistance,
                        receiverWorldNormal, nearestVisibility);
                float distanceFade = metallumVoxelDistanceFadeV1(lightCameraRelative, lightRadius);
                return mix(softVisibility, vec3(1.0), distanceFade);
            }

            """);
    }
}
