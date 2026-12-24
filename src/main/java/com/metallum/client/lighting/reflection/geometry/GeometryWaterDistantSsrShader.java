package com.metallum.client.lighting.reflection.geometry;

import com.metallum.client.lighting.water.WaterSsrMarchShader;

/** Screen-space continuation for water rays leaving a certified empty Geometry field. */
final class GeometryWaterDistantSsrShader {
    private GeometryWaterDistantSsrShader() { }

    static String visibleHitHelper() {
        return """
                vec4 metallumWaterVisibleGeometryHitV2(MetallumGeometryRayV2 ray, float range) {
                    ivec2 size = textureSize(metallumWaterSceneDepthV1, 0);
                    if (any(lessThanEqual(size, ivec2(1)))
                            || any(notEqual(size, textureSize(metallumWaterSceneColorV1, 0)))) return vec4(0.0);
                    mat3 viewFromWorld = transpose(mat3(metallumVoxelShadow.worldFromView));
                    vec3 launch = ray.cameraRelativeLaunch - metallumVoxelShadow.cameraFractionAndMinTrans.xyz;
                    vec3 receiver = viewFromWorld * (launch - vec3(0.0, 0.025, 0.0) - ray.direction * 0.015);
                    vec3 hit = viewFromWorld * (launch + ray.direction * range);
                    vec4 receiverClip = metallumLighting.projection * vec4(receiver, 1.0);
                    vec4 hitClip = metallumLighting.projection * vec4(hit, 1.0);
                    if (min(receiverClip.w, hitClip.w) <= 0.05) return vec4(0.0);
                    vec2 extent = vec2(size);
                    vec2 correction = gl_FragCoord.xy / extent
                            - (receiverClip.xy / receiverClip.w * 0.5 + 0.5);
                    if (any(greaterThan(abs(correction), vec2(0.10)))) return vec4(0.0);
                    vec2 uv = hitClip.xy / hitClip.w * 0.5 + 0.5 + correction;
                    if (any(lessThanEqual(uv, vec2(0.0))) || any(greaterThanEqual(uv, vec2(1.0))))
                        return vec4(0.0);
                    ivec2 pixel = ivec2(uv * extent);
                    float raw = texelFetch(metallumWaterSceneDepthV1, pixel, 0).r;
                    float divisor = raw + metallumLighting.projection[2][2];
                    if (raw <= 1.0e-5 || abs(divisor) <= 1.0e-7) return vec4(0.0);
                    float depth = abs(metallumLighting.projection[3][2] / divisor);
                    // The camera sample must lie on the traced surface. Keep reconstructed
                    // lighting for occlusion boundaries and meshes the camera cannot see.
                    float tolerance = clamp(depth * 0.004, 0.045, 0.22);
                    float weight = 1.0 - smoothstep(tolerance * 0.35, tolerance, abs(depth + hit.z));
                    if (weight <= 0.0) return vec4(0.0);
                    return metallumWaterUnfogScreenHitV2(
                            texelFetch(metallumWaterSceneColorV1, pixel, 0).rgb, weight, hit);
                }

                """;
    }

    static String helpers() {
        return WaterSsrMarchShader.prefix() + """
                vec4 metallumWaterDistantSsrV1(vec3 receiver, MetallumGeometryRayV2 ray,
                        vec4 nearResult, vec4 nearHit, out float distance) {
                    distance = 0.0;
                    // Unknown sections and actual near geometry keep their existing result.
                    if (nearResult.a > 0.0 || nearHit.w != 3.0 || nearHit.y < 0.5
                            || ray.waterReceiver < 0.5 || ray.waterSurfaceUp < 0.90) return nearResult;
                    ivec2 size = textureSize(metallumWaterSceneDepthV1, 0);
                    if (any(lessThanEqual(size, ivec2(1)))
                            || any(notEqual(size, textureSize(metallumWaterSceneColorV1, 0)))) return nearResult;
                    vec2 rasterExtent = vec2(size);
                    #ifdef METALLUM_WATER_REDUCED_CAPTURE
                    rasterExtent = vec2((size + ivec2(1)) / 2);
                    #endif
                    vec2 extent = vec2(size);
                    float p22 = metallumLighting.projection[2][2];
                    float p32 = metallumLighting.projection[3][2];
                    if (p32 <= 1.0e-7) return nearResult;

                    mat3 viewFromWorld = transpose(mat3(metallumVoxelShadow.worldFromView));
                    vec3 origin = viewFromWorld * (ray.cameraRelativeLaunch
                            - metallumVoxelShadow.cameraFractionAndMinTrans.xyz);
                    vec3 direction = viewFromWorld * ray.direction;
                    float receiverDepth = max(-receiver.z, 0.05);
                    float minSelfStart = clamp(receiverDepth * 0.0025, 0.10, 0.35);
                    // Overlap slightly inside any certified empty Geometry prefix to eliminate seam gaps.
                    float startDistance = max(nearHit.y - 0.15, minSelfStart);
                    float farLimit = max(metallumLighting.depth.y, 256.0);
                    float endDistance = max(startDistance + 160.0, min(farLimit, 384.0));
                    float nearPlane = max(metallumLighting.depth.x, 0.05);
                    if (direction.z > 1.0e-6) {
                        endDistance = min(endDistance, (-nearPlane - 0.01 - origin.z) / direction.z);
                    }
                    if (endDistance <= startDistance + 0.25) return nearResult;

                    vec4 receiverClip = metallumLighting.projection * vec4(receiver, 1.0);
                    vec3 startPos = origin + direction * startDistance;
                    vec3 finishPos = origin + direction * endDistance;
                    vec4 start = metallumLighting.projection * vec4(startPos, 1.0);
                    vec4 finish = metallumLighting.projection * vec4(finishPos, 1.0);
                    if (min(receiverClip.w, min(start.w, finish.w)) <= 0.05) return nearResult;

                    vec2 correction = gl_FragCoord.xy / rasterExtent
                            - (receiverClip.xy / receiverClip.w * 0.5 + 0.5);
                    if (any(greaterThan(abs(correction), vec2(0.10)))) return nearResult;

                    float startInvW = 1.0 / start.w;
                    float endInvW = 1.0 / finish.w;
                    vec3 startQ = startPos * startInvW;
                    vec3 endQ = finishPos * endInvW;
                    vec2 startUv = start.xy * startInvW * 0.5 + 0.5 + correction;
                    vec2 endUv = finish.xy * endInvW * 0.5 + 0.5 + correction;
                    if (any(lessThan(startUv, vec2(0.001))) || any(greaterThan(startUv, vec2(0.999))))
                        return nearResult;

                    vec2 minBorder = vec2(0.002);
                    vec2 maxBorder = vec2(0.998);
                    vec2 delta = endUv - startUv;
                    float clipAlpha = 1.0;
                    if (endUv.x < minBorder.x && delta.x < -1.0e-6) clipAlpha = min(clipAlpha, (minBorder.x - startUv.x) / delta.x);
                    if (endUv.x > maxBorder.x && delta.x > 1.0e-6) clipAlpha = min(clipAlpha, (maxBorder.x - startUv.x) / delta.x);
                    if (endUv.y < minBorder.y && delta.y < -1.0e-6) clipAlpha = min(clipAlpha, (minBorder.y - startUv.y) / delta.y);
                    if (endUv.y > maxBorder.y && delta.y > 1.0e-6) clipAlpha = min(clipAlpha, (maxBorder.y - startUv.y) / delta.y);
                    clipAlpha = clamp(clipAlpha, 0.0, 1.0);
                    if (clipAlpha <= 0.001) return nearResult;

                    endUv = startUv + delta * clipAlpha;
                    endInvW = mix(startInvW, endInvW, clipAlpha);
                    endQ = mix(startQ, endQ, clipAlpha);
                    vec2 raySpanPixels = abs((endUv - startUv) * extent);
                    float screenSpanPixels = max(raySpanPixels.x, raySpanPixels.y);
                    if (screenSpanPixels < 1.0) return nearResult;

                    // Perspective-correct screen-space DDA across the remaining uncertified ray.
                    const int MAX_STEP_COUNT = 72;
                    int stepCount = int(clamp(ceil(screenSpanPixels * 0.85), 8.0, float(MAX_STEP_COUNT)));
                    float startRaw = textureLod(metallumWaterSceneDepthV1, startUv, 0.0).r;
                    float startSceneDepth = (startRaw > 1.0e-5 && abs(startRaw + p22) > 1.0e-7)
                            ? abs(p32 / (startRaw + p22)) : -1.0;
                    bool previousSceneValid = startSceneDepth > 0.0;
                    float previousDepthDiff = -startPos.z - startSceneDepth;
                    vec3 previousRayPos = startPos;
                    #ifdef METALLUM_WATER_FAST_SSR_MARCH
                    bool projectedDepth = metallumSsrProjectedDepthEligibleV1(
                            metallumLighting.projection, startInvW, endInvW);
                    float safeNearInvW = (1.0 - 4.0e-6) / nearPlane;
                    #endif

                    for (int i = 0; i < MAX_STEP_COUNT; i++) {
                        if (i >= stepCount) break;
                        float u = float(i + 1) / float(stepCount);
                        float currentInvW = mix(startInvW, endInvW, u);
                        #ifndef METALLUM_WATER_FAST_SSR_MARCH
                        vec3 currentRayPos = mix(startQ, endQ, u) / max(currentInvW, 1.0e-6);
                        if (currentRayPos.z >= -nearPlane) break;
                        #endif
                        vec2 sampleUv = mix(startUv, endUv, u);
                        float rawDepth = textureLod(metallumWaterSceneDepthV1, sampleUv, 0.0).r;
                        #ifdef METALLUM_WATER_FAST_SSR_MARCH
                        if (projectedDepth && currentInvW < safeNearInvW) {
                            int side = metallumSsrProjectedDepthSideV1(currentInvW, rawDepth, p22, p32);
                            if (side < 0 || (side > 0 && previousSceneValid && previousDepthDiff >= 0.0)) {
                                previousSceneValid = side != -2;
                                previousDepthDiff = float(side);
                                continue;
                            }
                        }
                        vec3 currentRayPos = mix(startQ, endQ, u) / max(currentInvW, 1.0e-6);
                        if (currentRayPos.z >= -nearPlane) break;
                        if (projectedDepth && i > 0) {
                            float previousU = float(i) / float(stepCount);
                            float previousInvW = mix(startInvW, endInvW, previousU);
                            previousRayPos = mix(startQ, endQ, previousU) / max(previousInvW, 1.0e-6);
                        }
                        #endif
                        float sceneDistance = (rawDepth > 1.0e-5 && abs(rawDepth + p22) > 1.0e-7)
                                ? abs(p32 / (rawDepth + p22)) : -1.0;
                        if (sceneDistance > 0.0) {
                            float rayDistance = -currentRayPos.z;
                            float depthDiff = rayDistance - sceneDistance;
                            float depthAdvance = abs(rayDistance - (-previousRayPos.z));
                            float thickness = clamp(
                                    sceneDistance * 0.03 + depthAdvance * 0.55 + 0.50,
                                    0.50,
                                    2.25);
                            bool crossedSurface = depthDiff >= 0.0
                                    && ((previousSceneValid && previousDepthDiff < 0.0)
                                    || (!previousSceneValid
                                    && (-previousRayPos.z <= sceneDistance + 0.15 || depthDiff <= thickness)));
                            if (crossedSurface) {
                                float uMin = float(i) / float(stepCount);
                                float uMax = u;
                                vec2 hitUv = sampleUv;
                                vec3 hitPos = currentRayPos;
                                #ifdef METALLUM_WATER_FAST_SSR_MARCH
                                float hitSceneDepth = sceneDistance;
                                #endif
                                for (int b = 0; b < 5; b++) {
                                    float uMid = (uMin + uMax) * 0.5;
                                    float midInvW = mix(startInvW, endInvW, uMid);
                                    vec3 midPos = mix(startQ, endQ, uMid) / max(midInvW, 1.0e-6);
                                    vec2 midUv = mix(startUv, endUv, uMid);
                                    float midRaw = textureLod(metallumWaterSceneDepthV1, midUv, 0.0).r;
                                    float midScene = (midRaw > 1.0e-5 && abs(midRaw + p22) > 1.0e-7)
                                            ? abs(p32 / (midRaw + p22)) : -1.0;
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
                                float hitRawDepth = textureLod(metallumWaterSceneDepthV1, hitUv, 0.0).r;
                                float hitSceneDepth = (hitRawDepth > 1.0e-5 && abs(hitRawDepth + p22) > 1.0e-7)
                                        ? abs(p32 / (hitRawDepth + p22)) : -1.0;
                                #endif
                                float hitResidual = hitSceneDepth > 0.0 ? (-hitPos.z - hitSceneDepth) : -1.0;
                                float hitRange = length(hitPos - origin);
                                float minHitRange = max(nearHit.y - 0.25, minSelfStart);
                                if (hitSceneDepth <= 0.0 || hitResidual < -0.15 || hitResidual > thickness
                                        || hitRange < minHitRange) {
                                    previousRayPos = currentRayPos;
                                    previousDepthDiff = depthDiff;
                                    previousSceneValid = true;
                                    continue;
                                }

                                float edge = min(min(hitUv.x, hitUv.y), min(1.0 - hitUv.x, 1.0 - hitUv.y));
                                float edgeFade = smoothstep(0.005, 0.055, edge);
                                float distFade = 1.0 - smoothstep(0.85, 1.0, u * clipAlpha);
                                float residualFade = 1.0 - smoothstep(thickness * 0.65, thickness, max(hitResidual, 0.0));
                                float confidenceCeiling = min(min(edgeFade, distFade), residualFade);
                                #ifdef METALLUM_WATER_FAST_SSR_MARCH
                                if (confidenceCeiling <= 0.005) return nearResult;
                                #endif

                                // Best-fit axis continuity preserves mountain rims and 1-block slopes against sky.
                                vec2 texelSize = vec2(1.0) / extent;
                                float rL = textureLod(metallumWaterSceneDepthV1, clamp(hitUv - vec2(texelSize.x, 0.0), vec2(0.001), vec2(0.999)), 0.0).r;
                                float rR = textureLod(metallumWaterSceneDepthV1, clamp(hitUv + vec2(texelSize.x, 0.0), vec2(0.001), vec2(0.999)), 0.0).r;
                                float rD = textureLod(metallumWaterSceneDepthV1, clamp(hitUv - vec2(0.0, texelSize.y), vec2(0.001), vec2(0.999)), 0.0).r;
                                float rU = textureLod(metallumWaterSceneDepthV1, clamp(hitUv + vec2(0.0, texelSize.y), vec2(0.001), vec2(0.999)), 0.0).r;
                                float dL = (rL > 1.0e-5 && abs(rL + p22) > 1.0e-7) ? abs(p32 / (rL + p22)) : -1.0;
                                float dR = (rR > 1.0e-5 && abs(rR + p22) > 1.0e-7) ? abs(p32 / (rR + p22)) : -1.0;
                                float dD = (rD > 1.0e-5 && abs(rD + p22) > 1.0e-7) ? abs(p32 / (rD + p22)) : -1.0;
                                float dU = (rU > 1.0e-5 && abs(rU + p22) > 1.0e-7) ? abs(p32 / (rU + p22)) : -1.0;
                                float dxMin = 1.0e4;
                                if (dL > 0.0) dxMin = min(dxMin, abs(dL - hitSceneDepth));
                                if (dR > 0.0) dxMin = min(dxMin, abs(dR - hitSceneDepth));
                                float dyMin = 1.0e4;
                                if (dD > 0.0) dyMin = min(dyMin, abs(dD - hitSceneDepth));
                                if (dU > 0.0) dyMin = min(dyMin, abs(dU - hitSceneDepth));
                                float surfaceDelta = min(dxMin, dyMin);
                                float continuityThreshold = max(0.85, hitSceneDepth * 0.035);
                                float depthContinuity = surfaceDelta < 1.0e3
                                        ? 1.0 - smoothstep(continuityThreshold, continuityThreshold * 3.5, surfaceDelta)
                                        : 0.65;

                                float confidence = confidenceCeiling * depthContinuity;
                                if (confidence <= 0.005) return nearResult;

                                // Depth-aware cross-ray 3-tap filter removes DRS jagged edges without haloing silhouettes.
                                vec2 screenDirection = (hitUv - startUv) / max(length(hitUv - startUv), 1.0e-6);
                                vec2 filterAxis = vec2(-screenDirection.y, screenDirection.x)
                                        * texelSize * mix(0.55, 1.0, u);
                                vec3 sceneColor = max(textureLod(metallumWaterSceneColorV1, hitUv, 0.0).rgb, vec3(0.0));
                                float colorWeight = 1.0;
                                vec2 tapNeg = clamp(hitUv - filterAxis, vec2(0.001), vec2(0.999));
                                vec2 tapPos = clamp(hitUv + filterAxis, vec2(0.001), vec2(0.999));
                                float depthGate = max(1.0, hitSceneDepth * 0.04);
                                float dNegRaw = textureLod(metallumWaterSceneDepthV1, tapNeg, 0.0).r;
                                if (dNegRaw > 1.0e-5 && abs(dNegRaw + p22) > 1.0e-7) {
                                    float dNeg = abs(p32 / (dNegRaw + p22));
                                    if (abs(dNeg - hitSceneDepth) <= depthGate) {
                                        sceneColor += max(textureLod(metallumWaterSceneColorV1, tapNeg, 0.0).rgb, vec3(0.0)) * 0.5;
                                        colorWeight += 0.5;
                                    }
                                }
                                float dPosRaw = textureLod(metallumWaterSceneDepthV1, tapPos, 0.0).r;
                                if (dPosRaw > 1.0e-5 && abs(dPosRaw + p22) > 1.0e-7) {
                                    float dPos = abs(p32 / (dPosRaw + p22));
                                    if (abs(dPos - hitSceneDepth) <= depthGate) {
                                        sceneColor += max(textureLod(metallumWaterSceneColorV1, tapPos, 0.0).rgb, vec3(0.0)) * 0.5;
                                        colorWeight += 0.5;
                                    }
                                }
                                sceneColor /= colorWeight;

                                vec4 sampleResult = metallumWaterUnfogScreenHitV2(sceneColor, confidence, hitPos);
                                if (sampleResult.a <= 0.005) return nearResult;
                                distance = hitRange;
                                return sampleResult;
                            }
                            previousDepthDiff = depthDiff;
                            previousSceneValid = true;
                        } else {
                            previousSceneValid = false;
                        }
                        previousRayPos = currentRayPos;
                    }
                    return nearResult;
                }
                """;
    }
}
