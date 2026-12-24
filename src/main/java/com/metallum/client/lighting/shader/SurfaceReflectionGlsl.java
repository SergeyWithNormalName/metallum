package com.metallum.client.lighting.shader;

/** Screen-space tracing and material environment response. */
final class SurfaceReflectionGlsl {
    private SurfaceReflectionGlsl() {}

    static void appendTo(StringBuilder source) {
        // Pin the text block to column zero. Exact specialization anchors include the GLSL indentation.
        source.append("""
\
            float metallumSsrViewDepthV1(float rawDepth, float p22, float p32) {
                float denominator = rawDepth + p22;
                if (rawDepth <= 1.0e-5 || abs(denominator) <= 1.0e-7) {
                    return -1.0;
                }
                return abs(p32 / denominator);
            }

            vec4 metallumTraceScreenSpaceReflectionV1(
                    vec3 viewPosition,
                    vec3 viewDirection,
                    vec3 flatNormal,
                    vec3 waveNormal,
                    float maxDistance) {
                if (textureSize(metallumReflectionDepth, 0).x <= 1) {
                    return vec4(0.0);
                }
                vec2 textureExtent = vec2(textureSize(metallumReflectionDepth, 0));
                vec3 stableFlatNormal = metallumSafeNormalV1(flatNormal);

                // Filter high-frequency wave normal toward the stable geometric plane
                // based on camera distance and grazing angle. This prevents subpixel
                // ripple aliasing and harsh checkerboarding at a distance without dulling
                // local water ripples up close.
                float distanceFade = smoothstep(8.0, 48.0, -viewPosition.z);
                float grazingFade = 1.0 - smoothstep(0.06, 0.40, dot(stableFlatNormal, viewDirection));
                float waveFilter = clamp(max(distanceFade, grazingFade) * 0.65, 0.0, 0.85);
                vec3 reflectionNormal = metallumSafeNormalV1(mix(waveNormal, stableFlatNormal, waveFilter));
                vec3 rayDirection = reflect(-viewDirection, reflectionNormal);

                // Enforce minimum positive departure above the geometric water plane (Smith
                // horizon masking). Facets pointing away from the camera graze along the surface
                // rather than dipping into the water bed and being discarded as false misses.
                float surfaceDeparture = dot(rayDirection, stableFlatNormal);
                if (surfaceDeparture < 0.02) {
                    rayDirection = normalize(rayDirection + (0.02 - surfaceDeparture) * stableFlatNormal);
                    surfaceDeparture = 0.02;
                }
                if (any(isnan(rayDirection)) || any(isinf(rayDirection))) {
                    return vec4(0.0);
                }

                float p22 = metallumLighting.projection[2][2];
                float p32 = metallumLighting.projection[3][2];

                // The depth snapshot was rendered with the final world projection, while the
                // shared lighting packet intentionally carries the stable camera projection.
                // Recover the small per-fragment jitter/bobbing offset from the raster position
                // so the ray and copied depth remain registered during motion.
                vec4 receiverClip = metallumLighting.projection * vec4(viewPosition, 1.0);
                if (receiverClip.w <= 0.05) {
                    return vec4(0.0);
                }
                vec2 receiverProjectedUv = receiverClip.xy / receiverClip.w * 0.5 + 0.5;
                vec2 receiverRasterUv = gl_FragCoord.xy / textureExtent;
                vec2 projectionUvCorrection = receiverRasterUv - receiverProjectedUv;
                if (any(greaterThan(abs(projectionUvCorrection), vec2(0.10)))) {
                    return vec4(0.0);
                }

                // The opaque snapshot contains the terrain below water, not the translucent
                // water itself. Bias first, then clip the *actual* ray origin against the same
                // near-plane convention used for its homogeneous projection.
                float originBias = clamp(-viewPosition.z * 0.0015, 0.06, 0.18);
                vec3 rayOrigin = viewPosition + rayDirection * originBias;
                float nearPlane = max(metallumLighting.depth.x, 0.05);
                float clippedMaxDistance = max(maxDistance, 0.0);
                if (rayDirection.z > 1.0e-6) {
                    clippedMaxDistance = min(
                            clippedMaxDistance,
                            (-nearPlane - rayOrigin.z) / rayDirection.z);
                }
                if (clippedMaxDistance <= 0.20) {
                    return vec4(0.0);
                }
                vec4 originClip = metallumLighting.projection * vec4(rayOrigin, 1.0);
                vec3 rayEnd = rayOrigin + rayDirection * clippedMaxDistance;
                vec4 endClip = metallumLighting.projection * vec4(rayEnd, 1.0);
                if (originClip.w <= 1.0e-6 || endClip.w <= 1.0e-6) {
                    return vec4(0.0);
                }
                float originInvW = 1.0 / originClip.w;
                float endInvW = 1.0 / endClip.w;
                vec3 originQ = rayOrigin * originInvW;
                vec3 endQ = rayEnd * endInvW;
                vec2 originUv = originClip.xy * originInvW * 0.5 + 0.5
                        + projectionUvCorrection;
                vec2 endUv = endClip.xy * endInvW * 0.5 + 0.5
                        + projectionUvCorrection;
                if (any(lessThan(originUv, vec2(0.001)))
                        || any(greaterThan(originUv, vec2(0.999)))) {
                    return vec4(0.0);
                }

                // Clip the screen-space ray segment strictly to the visible screen boundary [0.002, 0.998].
                // This guarantees every step of the DDA lands on-screen, preventing wasted off-screen steps
                // or false ray termination from unbounded projections.
                vec2 minBorder = vec2(0.002);
                vec2 maxBorder = vec2(0.998);
                vec2 dUv = endUv - originUv;
                float clipAlpha = 1.0;
                if (endUv.x < minBorder.x && dUv.x < -1.0e-6) clipAlpha = min(clipAlpha, (minBorder.x - originUv.x) / dUv.x);
                if (endUv.x > maxBorder.x && dUv.x > 1.0e-6) clipAlpha = min(clipAlpha, (maxBorder.x - originUv.x) / dUv.x);
                if (endUv.y < minBorder.y && dUv.y < -1.0e-6) clipAlpha = min(clipAlpha, (minBorder.y - originUv.y) / dUv.y);
                if (endUv.y > maxBorder.y && dUv.y > 1.0e-6) clipAlpha = min(clipAlpha, (maxBorder.y - originUv.y) / dUv.y);
                clipAlpha = clamp(clipAlpha, 0.0, 1.0);
                if (clipAlpha <= 0.001) {
                    return vec4(0.0);
                }
                endUv = originUv + dUv * clipAlpha;
                endInvW = mix(originInvW, endInvW, clipAlpha);
                endQ = mix(originQ, endQ, clipAlpha);

                vec2 raySpanPixels = abs((endUv - originUv) * textureExtent);
                float screenSpanPixels = max(raySpanPixels.x, raySpanPixels.y);
                if (screenSpanPixels < 1.0) {
                    return vec4(0.0);
                }
                #ifdef METALLUM_WATER_FAST_SSR_MARCH
                // No position on a ray shorter than this can pass the 1.5px travel fade.
                if (dot(raySpanPixels, raySpanPixels) < 2.0) return vec4(0.0);
                #endif

                // Perspective-correct screen-space DDA:
                // One step covers at most a few dominant-axis raster pixels, bounded by MAX_STEP_COUNT.
                // Binary refinement subdivides the bracketed interval by 32x to achieve sub-pixel hit precision.
                const int MAX_STEP_COUNT = 96;
                int stepCount = int(clamp(ceil(screenSpanPixels), 1.0, float(MAX_STEP_COUNT)));

                float originRawDepth = texture(metallumReflectionDepth, originUv).r;
                float originSceneDepth = metallumSsrViewDepthV1(originRawDepth, p22, p32);
                bool previousSceneValid = originSceneDepth > 0.0;
                float previousDepthDiff = -rayOrigin.z - originSceneDepth;
                vec3 previousRayPos = rayOrigin;
                #ifdef METALLUM_WATER_FAST_SSR_MARCH
                bool projectedDepth = metallumSsrProjectedDepthEligibleV1(
                        metallumLighting.projection, originInvW, endInvW);
                const float safeNearInvW = (1.0 - 4.0e-6) / 0.1;
                #endif
                for (int i = 0; i < MAX_STEP_COUNT; i++) {
                    if (i >= stepCount) {
                        break;
                    }
                    float u = float(i + 1) / float(stepCount);
                    // Interpolate homogeneous quantities (Q/w and 1/w) linearly in screen space,
                    // reconstructing true perspective-correct view-space coordinates at each sample.
                    float currentInvW = mix(originInvW, endInvW, u);
                    #ifndef METALLUM_WATER_FAST_SSR_MARCH
                    vec3 currentRayPos = mix(originQ, endQ, u) / max(currentInvW, 1.0e-6);
                    if (currentRayPos.z >= -0.1) {
                        break;
                    }
                    #endif
                    vec2 sampleUv = mix(originUv, endUv, u);

                    float rawDepth = texture(metallumReflectionDepth, sampleUv).r;
                    #ifdef METALLUM_WATER_FAST_SSR_MARCH
                    if (projectedDepth && currentInvW < safeNearInvW) {
                        int side = metallumSsrProjectedDepthSideV1(currentInvW, rawDepth, p22, p32);
                        if (side < 0 || (side > 0 && previousSceneValid && previousDepthDiff >= 0.0)) {
                            previousSceneValid = side != -2;
                            previousDepthDiff = float(side);
                            continue;
                        }
                    }
                    vec3 currentRayPos = mix(originQ, endQ, u) / max(currentInvW, 1.0e-6);
                    if (currentRayPos.z >= -0.1) break;
                    if (projectedDepth && i > 0) {
                        float previousU = float(i) / float(stepCount);
                        float previousInvW = mix(originInvW, endInvW, previousU);
                        previousRayPos = mix(originQ, endQ, previousU) / max(previousInvW, 1.0e-6);
                    }
                    #endif
                    float sceneDistance = metallumSsrViewDepthV1(rawDepth, p22, p32);
                    if (sceneDistance > 0.0) {
                        float rayDistance = -currentRayPos.z;
                        float depthDiff = rayDistance - sceneDistance;
                        float depthAdvance = abs(rayDistance - (-previousRayPos.z));
                        // Depth thickness tolerance: accommodates solid Minecraft blocks (>=1.0m)
                        // and prevents foreground edge bleeding over large scene depth discontinuities.
                        float thickness = clamp(
                                sceneDistance * 0.025 + depthAdvance * 0.50 + 0.40,
                                0.40,
                                1.50);
                        bool crossedSurface = depthDiff >= 0.0
                                && ((previousSceneValid && previousDepthDiff < 0.0)
                                || (!previousSceneValid && depthDiff <= thickness * 0.50));
                        if (crossedSurface) {
                            // Perspective-correct binary bisection within the bracket [i, i+1]
                            float uMin = float(i) / float(stepCount);
                            float uMax = u;
                            vec2 hitUv = sampleUv;
                            vec3 hitPos = currentRayPos;
                            #ifdef METALLUM_WATER_FAST_SSR_MARCH
                            float hitSceneDepth = sceneDistance;
                            #endif
                            for (int b = 0; b < 5; b++) {
                                float uMid = (uMin + uMax) * 0.5;
                                float midInvW = mix(originInvW, endInvW, uMid);
                                vec3 midPos = mix(originQ, endQ, uMid) / max(midInvW, 1.0e-6);
                                vec2 midUv = mix(originUv, endUv, uMid);
                                float midRaw = texture(metallumReflectionDepth, midUv).r;
                                float midScene = metallumSsrViewDepthV1(midRaw, p22, p32);
                                if (midScene <= 0.0) {
                                    uMin = uMid;
                                } else if (-midPos.z >= midScene) {
                                    uMax = uMid;
                                    hitUv = midUv;
                                    hitPos = midPos;
                                    #ifdef METALLUM_WATER_FAST_SSR_MARCH
                                    hitSceneDepth = midScene;
                                    #endif
                                } else {
                                    uMin = uMid;
                                }
                            }
                            #ifndef METALLUM_WATER_FAST_SSR_MARCH
                            float hitRawDepth = texture(metallumReflectionDepth, hitUv).r;
                            float hitSceneDepth = metallumSsrViewDepthV1(hitRawDepth, p22, p32);
                            #endif
                            float hitResidual = max(-hitPos.z - hitSceneDepth, 0.0);
                            if (hitSceneDepth <= 0.0 || hitResidual > thickness) {
                                previousRayPos = currentRayPos;
                                previousDepthDiff = depthDiff;
                                previousSceneValid = true;
                                continue;
                            }

                            float edgeDist = min(min(hitUv.x, hitUv.y), min(1.0 - hitUv.x, 1.0 - hitUv.y));
                            float edgeFade = smoothstep(0.005, 0.08, edgeDist);
                            float distFade = 1.0 - smoothstep(0.75, 1.0, u * clipAlpha);
                            float residualFade = 1.0 - smoothstep(thickness * 0.35, thickness, hitResidual);
                            float screenTravel = length((hitUv - originUv) * textureExtent);
                            float travelFade = smoothstep(1.5, 6.0, screenTravel);
                            float confidenceCeiling = min(min(edgeFade, distFade), min(residualFade, travelFade));
                            #ifdef METALLUM_WATER_FAST_SSR_MARCH
                            // Continuity can only lower confidence, so these misses need no neighbor reads.
                            if (confidenceCeiling <= 0.001) return vec4(0.0);
                            #endif

                            // Best-fit local surface continuity filter:
                            // Validates that the hit pixel belongs to a continuous local surface rather
                            // than an isolated depth artifact or backface sliver.
                            // Evaluates the best neighbor along each axis to protect silhouette edges
                            // against the sky from artificial erasure.
                            ivec2 maxPixel = ivec2(textureExtent) - ivec2(1);
                            vec2 hitRaster = hitUv * textureExtent;
                            ivec2 hitPixel = clamp(ivec2(hitRaster), ivec2(0), maxPixel);
                            ivec2 left = max(hitPixel - ivec2(1, 0), ivec2(0));
                            ivec2 right = min(hitPixel + ivec2(1, 0), maxPixel);
                            ivec2 down = max(hitPixel - ivec2(0, 1), ivec2(0));
                            ivec2 up = min(hitPixel + ivec2(0, 1), maxPixel);
                            float neighborLeft = metallumSsrViewDepthV1(
                                    texelFetch(metallumReflectionDepth, left, 0).r, p22, p32);
                            float neighborRight = metallumSsrViewDepthV1(
                                    texelFetch(metallumReflectionDepth, right, 0).r, p22, p32);
                            float neighborDown = metallumSsrViewDepthV1(
                                    texelFetch(metallumReflectionDepth, down, 0).r, p22, p32);
                            float neighborUp = metallumSsrViewDepthV1(
                                    texelFetch(metallumReflectionDepth, up, 0).r, p22, p32);

                            float dxMin = 1.0e4;
                            if (neighborLeft > 0.0) dxMin = min(dxMin, abs(neighborLeft - hitSceneDepth));
                            if (neighborRight > 0.0) dxMin = min(dxMin, abs(neighborRight - hitSceneDepth));
                            float dyMin = 1.0e4;
                            if (neighborDown > 0.0) dyMin = min(dyMin, abs(neighborDown - hitSceneDepth));
                            if (neighborUp > 0.0) dyMin = min(dyMin, abs(neighborUp - hitSceneDepth));
                            float surfaceDelta = min(dxMin, dyMin);
                            float continuityThreshold = max(0.65, hitSceneDepth * 0.025);
                            float depthContinuity = surfaceDelta < 1.0e3
                                    ? 1.0 - smoothstep(continuityThreshold, continuityThreshold * 3.5, surfaceDelta)
                                    : 0.5;

                            float confidence = confidenceCeiling * depthContinuity;
                            if (confidence <= 0.001) {
                                return vec4(0.0);
                            }

                            // Reconstruct subpixel color only from depths on the hit surface.
                            // Linear color reads alone mix cutout foliage with the sky behind it.
                            vec2 offset = hitRaster - (vec2(hitPixel) + 0.5);
                            ivec2 tapX = offset.x < 0.0 ? left : right;
                            ivec2 tapY = offset.y < 0.0 ? down : up;
                            float depthX = offset.x < 0.0 ? neighborLeft : neighborRight;
                            float depthY = offset.y < 0.0 ? neighborDown : neighborUp;
                            // Cap support below a block so unrelated distant foliage stays separate.
                            float depthTolerance = clamp(hitSceneDepth * 0.0125, 0.035, 0.40);
                            bool sameX = depthX > 0.0 && abs(depthX - hitSceneDepth) <= depthTolerance;
                            bool sameY = depthY > 0.0 && abs(depthY - hitSceneDepth) <= depthTolerance;
                            if (sameX && sameY) {
                                ivec2 diagonal = ivec2(tapX.x, tapY.y);
                                float depthDiagonal = metallumSsrViewDepthV1(
                                        texelFetch(metallumReflectionDepth, diagonal, 0).r, p22, p32);
                                if (depthDiagonal > 0.0 && abs(depthDiagonal - hitSceneDepth) <= depthTolerance) {
                                    vec3 color = textureLod(metallumPlanarReflection, hitUv, 0.0).rgb;
                                    return vec4(max(color, vec3(0.0)), confidence);
                                }
                            }
                            vec2 fraction = abs(offset);
                            vec2 center = 1.0 - fraction;
                            float weight = center.x * center.y;
                            vec3 sceneColor = texelFetch(metallumPlanarReflection, hitPixel, 0).rgb * weight;
                            if (sameX) {
                                float tapWeight = fraction.x * center.y;
                                sceneColor += texelFetch(metallumPlanarReflection, tapX, 0).rgb * tapWeight;
                                weight += tapWeight;
                            }
                            if (sameY) {
                                float tapWeight = center.x * fraction.y;
                                sceneColor += texelFetch(metallumPlanarReflection, tapY, 0).rgb * tapWeight;
                                weight += tapWeight;
                            }
                            return vec4(max(sceneColor / weight, vec3(0.0)), confidence);
                        }
                        previousDepthDiff = depthDiff;
                        previousSceneValid = true;
                    } else {
                        previousSceneValid = false;
                    }
                    previousRayPos = currentRayPos;
                }
                return vec4(0.0);
            }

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

            """);
    }
}
