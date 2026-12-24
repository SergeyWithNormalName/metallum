package com.metallum.client.lighting.shader;

import com.metallum.client.lighting.reflection.WaterReflectionQualityConfig;

/** Sodium reflection helpers for the reflection-enabled fragment variant. */
final class SodiumReflectionShader {
    private SodiumReflectionShader() {}

    static String helpers() {
        String horizonRepresentationConfidence =
                WaterReflectionQualityConfig.isRepresentationConfidenceEnabled()
                        ? """
                vec3 worldUp = metallumSafeNormalV1(
                        metallumEnvironment.worldUpAndMedium.xyz);
                float referenceElevation = max(dot(referenceDirection, worldUp), 0.0);
                float coarseRayElevation = referenceElevation;
                // A two-block voxel cell is least representative when a reflected cone travels
                // almost parallel to the water plane. This confidence describes the vertex trace,
                // so keep it independent of the procedural fragment wave normal; applying the wave
                // here as well as in the directional lobe creates alternating reflection holes.
                float horizonRepresentationConfidence = mix(
                        0.30, 1.0, smoothstep(0.035, 0.18, coarseRayElevation));
                return mix(0.45, 1.0, alignedLobe)
                        * horizonRepresentationConfidence;
                        """
                        : """
                return mix(0.45, 1.0, alignedLobe);
                        """;
        return """

            float metallumCoarseReflectionDirectionalResponseV1(
                    vec3 viewDirection,
                    vec3 normal,
                    vec4 traceDirectionAndRoughness) {
                if (traceDirectionAndRoughness.w <= 0.0) {
                    return 0.0;
                }
                vec3 referenceDirection = metallumSafeNormalV1(
                        traceDirectionAndRoughness.xyz);
                vec3 reflectedDirection = reflect(-viewDirection, normal);
                mat3 worldFromView = mat3(metallumVoxelShadow.worldFromView);
                vec3 worldReflectedDirection = metallumSafeNormalV1(
                        worldFromView * reflectedDirection);
                if (dot(referenceDirection, referenceDirection) == 0.0
                        || dot(worldReflectedDirection, worldReflectedDirection) == 0.0) {
                    return 0.0;
                }
                float alignment = clamp(dot(
                        worldReflectedDirection, referenceDirection), 0.0, 1.0);
                float roughness = clamp(traceDirectionAndRoughness.w, 0.28, 0.35);
                // The carried world reflection is already rough. A squared-roughness lobe made
                // ordinary wave slopes cross a very narrow smoothstep and appear as on/off bands.
                // A roughness-linear footprint preserves wave response without punching holes.
                float lobeWidth = max(roughness * 0.55, 0.12);
                float alignedLobe = smoothstep(1.0 - lobeWidth, 1.0, alignment);
            """ + horizonRepresentationConfidence + """
            }

            vec3 metallumSchlickEnvironmentFresnelV1(
                    vec3 f0,
                    float cosine,
                    float roughness) {
                float grazing = 1.0 - clamp(cosine, 0.0, 1.0);
                float grazing2 = grazing * grazing;
                float grazing5 = grazing2 * grazing2 * grazing;
                // The coarse world/environment lobe is deliberately rough. Its integrated
                // Fresnel response must not converge to a perfectly sharp mirror at grazing
                // angles, otherwise a low-frequency dawn sky becomes an opaque color wash.
                vec3 grazingLimit = max(
                        vec3(1.0 - clamp(roughness, 0.0, 1.0)), f0);
                return f0 + (grazingLimit - f0) * grazing5;
            }

            float metallumCoarseReflectionWeightV1(
                    vec4 coarseReflection,
                    float directionalResponse,
                    uint materialKind) {
                bool contributionOnly = coarseReflection.a < -0.5;
                float confidence = contributionOnly
                        ? clamp(-coarseReflection.a - 1.0, 0.0, 1.0)
                        : clamp(coarseReflection.a, 0.0, 1.0);
                // Water is viewed through a moving fragment normal while the bounded world trace
                // is carried per vertex. Give its valid coarse lobe a little more authority so
                // shorelines survive interpolation without changing metal or wet-terrain energy.
                float receiverGain = materialKind == METALLUM_SURFACE_WATER_V1 ? 1.20 : 1.0;
                return clamp(confidence * directionalResponse * receiverGain, 0.0, 1.0);
            }

            vec3 metallumWaterWorldReflectionFresnelV1(
                    vec3 physicalFresnel,
                    float nDotV,
                    float coarseWeight,
                    uint materialKind) {
                if (materialKind != METALLUM_SURFACE_WATER_V1 || coarseWeight <= 0.0) {
                    return physicalFresnel;
                }
                // The two-percent dielectric F0 is too subdued against Minecraft's opaque biome
                // water. Match the existing planar receiver's bounded artistic response, but only
                // where the voxel field has a confident directional hit.
                float grazing = 1.0 - clamp(nDotV, 0.0, 1.0);
                float artisticFresnel = clamp(
                        0.055 + 0.575 * grazing * grazing, 0.055, 0.63);
                return mix(
                        physicalFresnel,
                        max(physicalFresnel, vec3(artisticFresnel)),
                        coarseWeight);
            }

            vec3 metallumWaterSkyReflectionV2(
                    vec3 worldReflectedDirection,
                    vec3 fallbackEnvironment) {
                if (metallumEnvironment.cloudContract.x != 3u
                        || (metallumEnvironment.cloudContract.w & 8u) == 0u) {
                    return fallbackEnvironment;
                }
                vec3 skyColor = max(
                        metallumEnvironment.skyReflectionColorAndHorizonStrength.rgb,
                        vec3(0.0));
                vec3 horizonColor = max(
                        metallumEnvironment.horizonReflectionColorAndCloudFogEnd.rgb,
                        vec3(0.0));
                float elevation = clamp(worldReflectedDirection.y, 0.0, 1.0);
                float horizonBand = 1.0 - smoothstep(0.04, 0.38, elevation);

                mat3 worldFromView = mat3(metallumVoxelShadow.worldFromView);
                vec3 worldToLight = metallumSafeNormalV1(
                        worldFromView * metallumEnvironment.directionAndFlags.xyz);
                vec2 rayHorizontal = worldReflectedDirection.xz;
                vec2 lightHorizontal = worldToLight.xz;
                float rayHorizontalLength = length(rayHorizontal);
                float lightHorizontalLength = length(lightHorizontal);
                float sunriseFacing = 0.0;
                if (rayHorizontalLength > 0.0001 && lightHorizontalLength > 0.0001) {
                    float alignment = dot(
                            rayHorizontal / rayHorizontalLength,
                            lightHorizontal / lightHorizontalLength);
                    sunriseFacing = smoothstep(-0.15, 0.82, alignment);
                }
                float horizonStrength = clamp(
                        metallumEnvironment.skyReflectionColorAndHorizonStrength.w,
                        0.0,
                        1.0);
                return mix(
                        skyColor,
                        horizonColor,
                        horizonBand * sunriseFacing * horizonStrength);
            }

            #ifdef METALLUM_REFLECTION_AMBIENT_ONLY
            vec4 metallumWaterCloudReflectionV9(
                    vec3 viewPosition,
                    vec3 waterNormal) {
                return vec4(0.0);
            }
            #else
            vec4 metallumWaterCloudReflectionV9(
                    vec3 viewPosition,
                    vec3 waterNormal) {
                if (metallumCameraUnderwaterV1()) {
                    return vec4(0.0);
                }
                if (metallumEnvironment.cloudContract.x != 3u
                        || (metallumEnvironment.cloudContract.w & 1u) == 0u
                        || metallumEnvironment.cloudContract.y == 0u
                        || metallumEnvironment.cloudParams.z <= 0.005) {
                    return vec4(0.0);
                }

                mat3 worldFromView = mat3(metallumVoxelShadow.worldFromView);
                vec3 worldWaterNormal = metallumSafeNormalV1(
                        worldFromView * waterNormal);
                vec3 cameraWorldPosition =
                        vec3(metallumVoxelShadow.cameraBlockAndFlags.xyz)
                        + metallumVoxelShadow.cameraFractionAndMinTrans.xyz;
                vec3 worldWaterPosition = cameraWorldPosition
                        + worldFromView * viewPosition;
                vec3 cameraToWater = metallumSafeNormalV1(
                        worldWaterPosition - cameraWorldPosition);
                vec3 worldReflectedDirection = metallumSafeNormalV1(
                        reflect(cameraToWater, worldWaterNormal));
                float rayElevation = worldReflectedDirection.y;
                float cloudHeight = metallumEnvironment.cloudParams.x;
                if (rayElevation <= 0.02 || worldWaterPosition.y >= cloudHeight) {
                    return vec4(0.0);
                }

                float t = (cloudHeight - worldWaterPosition.y) / rayElevation;
                if (t <= 0.0 || isnan(t) || isinf(t)) {
                    return vec4(0.0);
                }
                vec3 cloudWorldPosition = worldWaterPosition
                        + worldReflectedDirection * t;

                // Project the world-space cloud hit back through the same mirrored camera that
                // produced the cloud-only target. The water point itself is the local reflection
                // plane; this remains correct while flying high above ordinary sea-level water,
                // where the separate camera-medium probe does not retain the surface height.
                vec3 reflectedCameraRelative = cloudWorldPosition - cameraWorldPosition;
                reflectedCameraRelative.y -= 2.0
                        * (worldWaterPosition.y - cameraWorldPosition.y);
                reflectedCameraRelative.y = -reflectedCameraRelative.y;
                vec3 capturedViewPosition = mat3(metallumLighting.viewRotation)
                        * reflectedCameraRelative;
                vec4 capturedClipPosition = metallumLighting.projection
                        * vec4(capturedViewPosition, 1.0);
                if (capturedClipPosition.w <= 1.0e-5
                        || any(isnan(capturedClipPosition))
                        || any(isinf(capturedClipPosition))) {
                    return vec4(0.0);
                }
                vec2 reflectionUv = capturedClipPosition.xy
                        / capturedClipPosition.w * 0.5 + 0.5;
                float edgeDistance = min(
                        min(reflectionUv.x, reflectionUv.y),
                        min(1.0 - reflectionUv.x, 1.0 - reflectionUv.y));
                if (edgeDistance <= 0.0) {
                    return vec4(0.0);
                }
                ivec2 captureExtent = textureSize(metallumCloudReflectionCaptureV1, 0);
                if (any(lessThanEqual(captureExtent, ivec2(1)))) {
                    return vec4(0.0);
                }
                vec2 capturePosition = clamp(reflectionUv, vec2(0.001), vec2(0.999))
                        * vec2(captureExtent) - 0.5;
                ivec2 captureMaxPixel = captureExtent - ivec2(1);
                ivec2 capturePixel0 = clamp(ivec2(floor(capturePosition)), ivec2(0), captureMaxPixel);
                ivec2 capturePixel1 = min(capturePixel0 + ivec2(1), captureMaxPixel);
                vec2 captureFraction = fract(capturePosition);
                vec4 cloud00 = texelFetch(metallumCloudReflectionCaptureV1, capturePixel0, 0);
                vec4 cloud10 = texelFetch(metallumCloudReflectionCaptureV1,
                        ivec2(capturePixel1.x, capturePixel0.y), 0);
                vec4 cloud01 = texelFetch(metallumCloudReflectionCaptureV1,
                        ivec2(capturePixel0.x, capturePixel1.y), 0);
                vec4 cloud11 = texelFetch(metallumCloudReflectionCaptureV1, capturePixel1, 0);
                vec4 capturedCloud = mix(mix(cloud00, cloud10, captureFraction.x),
                        mix(cloud01, cloud11, captureFraction.x), captureFraction.y);
                // RenderPipelines.CLOUDS uses TRANSLUCENT blending, so RGB in a transparent
                // target is premultiplied even though the source shader writes straight color.
                vec3 capturedCloudColor = capturedCloud.a > 1.0e-4
                        ? capturedCloud.rgb / capturedCloud.a
                        : vec3(0.0);
                // Alpha is coverage. Dark storm clouds must still occlude reflected sky.
                float capturedCloudCoverage = mix(
                        capturedCloud.a,
                        smoothstep(0.035, 0.70, capturedCloud.a),
                        0.55);
                float reflectionStrength = clamp(
                        metallumEnvironment.cloudColorAndReflectionStrength.w, 0.0, 1.0);
                return vec4(
                        max(capturedCloudColor, vec3(0.0)),
                        clamp(capturedCloudCoverage
                                * smoothstep(0.0, 0.020, edgeDistance)
                                * reflectionStrength, 0.0, 1.0));
            }
            #endif

            vec3 metallumEvaluateMaterialEnvironmentWithCoarseReflectionV1(
                    vec3 viewPosition,
                    vec3 normal,
                    vec3 albedo,
                    float skyVisibility,
                    MetallumSurfaceMaterialV1 material,
                    vec4 coarseReflection,
                    vec4 traceDirectionAndRoughness,
                    vec3 coarseEnvironmentFresnel,
                    float coarseDirectionalResponse) {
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
                vec3 environmentFresnel = traceDirectionAndRoughness.w > 0.0
                        ? coarseEnvironmentFresnel
                        : metallumSchlickFresnelV1(f0, nDotV);
                vec3 reflectedDirection = reflect(-viewDirection, normal);
                vec3 toLight = metallumEnvironment.directionAndFlags.xyz;
                #ifdef METALLUM_REFLECTION_AMBIENT_ONLY
                float waterCelestialShape = 1.0;
                vec3 reflectedEnvironment = metallumEnvironmentLookupV1(
                        reflectedDirection, normal, material.roughness);
                #else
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
                #endif
                float environmentVisibility = material.kind == METALLUM_SURFACE_GLASS_V1
                        ? mix(0.46, 1.0, skyOcclusion) : skyOcclusion;
            #ifdef METALLUM_NON_WATER_TERRAIN_V1
                float preservesPreReflectionWaterAppearance = 0.0;
                float waterCloudCover = 0.0;
                vec3 waterCelestialBody = vec3(0.0);
            #else
                float preservesPreReflectionWaterAppearance = material.kind
                        == METALLUM_SURFACE_WATER_V1
                        ? metallumWaterStyleProfileV1().preservesPreReflectionAppearance : 0.0;
                float waterCloudCover = 0.0;
                vec3 waterCelestialBody = vec3(0.0);
                if (material.kind == METALLUM_SURFACE_WATER_V1) {
                    mat3 worldFromView = mat3(metallumVoxelShadow.worldFromView);
                    if (preservesPreReflectionWaterAppearance < 0.5 || metallumReflectionSelectedV1()) {
                        vec3 worldReflectedDirection = metallumSafeNormalV1(
                                worldFromView * reflectedDirection);
                        reflectedEnvironment = metallumWaterSkyReflectionV2(
                                worldReflectedDirection, reflectedEnvironment);
                        vec4 cloudReflection = metallumWaterCloudReflectionV9(
                                viewPosition, normal);
                        waterCloudCover = cloudReflection.a;
                        reflectedEnvironment = mix(
                                reflectedEnvironment, cloudReflection.rgb, cloudReflection.a);
                    }

                    #ifndef METALLUM_REFLECTION_AMBIENT_ONLY
                    vec3 flatWaterNormal = metallumSafeNormalV1(
                            transpose(worldFromView) * vec3(0.0, 1.0, 0.0));
                    MetallumWaterStyleProfileV1 waterStyle = metallumWaterStyleProfileV1();
                    float celestialStyleScale = waterStyle.enhanced > 0.5
                            ? clamp(waterStyle.reflectionStrength, 0.0, 1.0) : 1.0;
                    waterCelestialBody = metallumEvaluateWaterCelestialReflectionV1(
                            viewPosition, viewDirection, normal, flatWaterNormal,
                            skyOcclusion, material.roughness)
                            * (celestialStyleScale * (1.0 - waterCloudCover));
                    #endif

                    float waterOpenSky = smoothstep(0.20, 0.85, skyOcclusion);
                    bool waterMoonlit = (metallumEnvironment.contract.w & 2u) != 0u;
                    float waterCelestialReflection = waterMoonlit ? 0.18 : 1.0;
                    environmentVisibility = waterOpenSky * waterCelestialReflection;
                }
            #endif
                // The coarse world term is shared by every accepted L8/G2 receiver family.
                // It replaces the analytic environment rather than adding a second specular lobe.
                float coarseWeight = metallumCoarseReflectionWeightV1(
                        coarseReflection, coarseDirectionalResponse, material.kind)
                        * (metallumReflectionSelectedV1() ? 1.0 : (1.0 - preservesPreReflectionWaterAppearance));
                // The field carries local visibility. Gate the analytic sky before blending
                // so a partial world hit does not restore unoccluded sky in a cave.
                reflectedEnvironment = mix(
                        reflectedEnvironment * environmentVisibility,
                        max(coarseReflection.rgb, vec3(0.0)),
                        coarseWeight);
            #ifdef METALLUM_NON_WATER_TERRAIN_V1
                float environmentStyleWeight = 1.0;
            #else
                float environmentStyleWeight = material.kind == METALLUM_SURFACE_WATER_V1
                        ? mix(1.0, 0.92, preservesPreReflectionWaterAppearance) : 1.0;
            #endif
                vec3 result = (reflectedEnvironment
                        + waterCelestialBody * (1.0 - coarseWeight))
                        * environmentFresnel
                        * (1.0 - material.roughness * 0.48)
                        * environmentStyleWeight;
                #ifndef METALLUM_REFLECTION_AMBIENT_ONLY
                float directionalWeight = skyOcclusion * max(dot(normal, toLight), 0.0);
                if (directionalWeight > 0.0) {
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
                                    * (1.0 - clamp(coarseWeight + waterCloudCover, 0.0, 1.0)))
                            : waterCelestialShape;
            #endif
                    result += metallumEvaluateGgxV1(
                            normal,
                            viewDirection,
                            toLight,
                            max(metallumEnvironment.directionalRadiance.rgb, vec3(0.0))
                                    * (skyOcclusion * sunVisibility * cloudTransmittance
                                    * celestialDirectGain),
                            f0,
                            ggxRoughness);
                }
                #endif
                return result * material.specularScale;
            }
            """;
    }
}
