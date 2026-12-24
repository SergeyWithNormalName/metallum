#include "MetallumTerrainTranslucent.h"

using namespace metallum_terrain;

// Selected only for Sodium batches whose complete vertex set carries water tag 0x83.
constant bool terrainTranslucentWaterOnly = terrainUsesSodiumVertex && (terrainFeatures & (1u << 24)) != 0u;
constant bool terrainTranslucentLabPbr = (terrainFeatures & (1u << 7)) != 0u;
constant bool terrainTranslucentThinSss = (terrainFeatures & (1u << 8)) != 0u;
constant bool terrainTranslucentAmbientOnly = (terrainFeatures & (1u << 3)) != 0u;
constant bool terrainTranslucentCloudCapture = !terrainTranslucentAmbientOnly;
constant bool terrainTranslucentCelestial = !terrainTranslucentAmbientOnly && (terrainFeatures & (1u << 11)) == 0u;
constant bool terrainTranslucentTwoCascades = (terrainFeatures & (1u << 13)) != 0u;
constant bool terrainTranslucentSingleCompare = (terrainFeatures & (1u << 14)) != 0u;
constant bool terrainTranslucentMetalBody = (terrainFeatures & (1u << 15)) != 0u;
constant bool terrainTranslucentStars = !terrainTranslucentAmbientOnly && (terrainFeatures & (1u << 16)) != 0u;
constant bool terrainTranslucentTextureWarp = (terrainFeatures & (1u << 17)) != 0u;
constant bool terrainTranslucentRefraction = (terrainFeatures & (1u << 18)) != 0u;
constant bool terrainTranslucentSpecularAtlas = terrainTranslucentLabPbr || terrainTranslucentThinSss;
constant bool terrainTranslucentThirdCascade = terrainTranslucentCelestial && !terrainTranslucentTwoCascades;
constant bool terrainTranslucentHybrid = terrainReflectionMode == 3u;
constant bool terrainTranslucentGlassPyramid = terrainTranslucentHybrid && !terrainTranslucentWaterOnly;
constant bool terrainTranslucentHybridWater = terrainTranslucentHybrid && !terrainTranslucentAmbientOnly;

// The two blend contracts intentionally share the same resource layout and shading.
#define TERRAIN_TRANSLUCENT_ARGUMENTS(BIND, GLOBALS) \
        TerrainVertexOut in BIND(stage_in), bool frontFacing BIND(front_facing), \
        GLOBALS \
        texture2d<float> atlas BIND(texture(terrainBlockAtlasTexture)), \
        sampler atlasSampler BIND(sampler(terrainBlockAtlasTexture)), \
        texture2d<float> normalMap BIND(texture(terrainLabPbrNormalTexture), function_constant(terrainTranslucentLabPbr)), \
        sampler normalSampler BIND(sampler(terrainLabPbrNormalTexture), function_constant(terrainTranslucentLabPbr)), \
        texture2d<float> specularMap BIND(texture(terrainLabPbrSpecularTexture), function_constant(terrainTranslucentSpecularAtlas)), \
        sampler specularSampler BIND(sampler(terrainLabPbrSpecularTexture), function_constant(terrainTranslucentLabPbr)), \
        texture2d<float> sceneColor BIND(texture(terrainSceneColorTexture)), \
        sampler colorSampler BIND(sampler(terrainSceneColorTexture)), \
        texture2d<float> sceneDepth BIND(texture(terrainSceneDepthTexture)), \
        sampler depthSampler BIND(sampler(terrainSceneDepthTexture)), \
        texture2d<float> waterStars BIND(texture(terrainWaterStarsTexture), function_constant(terrainTranslucentStars)), \
        sampler starSampler BIND(sampler(terrainWaterStarsTexture), function_constant(terrainTranslucentStars)), \
        texture2d<float> waterReceivers BIND(texture(terrainWaterReceiverTexture), function_constant(terrainTranslucentHybridWater)), \
        texture2d<float> waterHits BIND(texture(terrainWaterHitsTexture), function_constant(terrainTranslucentHybridWater)), \
        texture2d<float> cloudCapture BIND(texture(terrainWaterCloudCaptureTexture), function_constant(terrainTranslucentCloudCapture)), \
        texture2d<float> preGlassRays BIND(texture(terrainPreGlassRadianceTexture), function_constant(terrainTranslucentCloudCapture)), \
        texture2d<float> glassPyramid BIND(texture(terrainGlassDepthPyramidTexture), function_constant(terrainTranslucentGlassPyramid)), \
        texture2d<float> cloudMap BIND(texture(terrainCloudShadowTexture), function_constant(terrainTranslucentCelestial)), \
        sampler cloudSampler BIND(sampler(terrainCloudShadowTexture), function_constant(terrainTranslucentCelestial)), \
        depth2d<float> sun0 BIND(texture(terrainSunShadowTexture0), function_constant(terrainTranslucentCelestial)), \
        sampler sunSampler0 BIND(sampler(terrainSunShadowTexture0), function_constant(terrainTranslucentCelestial)), \
        depth2d<float> sun1 BIND(texture(terrainSunShadowTexture1), function_constant(terrainTranslucentCelestial)), \
        sampler sunSampler1 BIND(sampler(terrainSunShadowTexture1), function_constant(terrainTranslucentCelestial)), \
        depth2d<float> sun2 BIND(texture(terrainSunShadowTexture2), function_constant(terrainTranslucentThirdCascade)), \
        sampler sunSampler2 BIND(sampler(terrainSunShadowTexture2), function_constant(terrainTranslucentThirdCascade)), \
        device const float4* worldLights BIND(buffer(terrainWorldLightsBuffer)), \
        device const uint4* refs BIND(buffer(terrainLocalShadowRefsBuffer)), \
        device const uint2* hits BIND(buffer(terrainLocalShadowHitsBuffer)), \
        device const TerrainVoxelProxies& proxies BIND(buffer(terrainLocalShadowProxiesBuffer)), \
        constant TerrainLocalShadow& shadow BIND(buffer(terrainLocalShadowParamsBuffer)), \
        constant TerrainEnvironment& env BIND(buffer(terrainEnvironmentBuffer)), \
        constant MetallumLightingParamsV1& lighting BIND(buffer(terrainLightingBuffer)), \
        device const MetallumGpuLightV1* lights BIND(buffer(terrainLightsBuffer)), \
        device const MetallumClusterHeaderV1* headers BIND(buffer(terrainClusterHeadersBuffer)), \
        device const ushort* indices BIND(buffer(terrainClusterIndicesBuffer))

#define TERRAIN_TRANSLUCENT_GLOBALS(BIND) \
        constant SodiumTerrainGlobals& sodiumGlobals BIND(buffer(terrainGlobalsBuffer), function_constant(terrainUsesSodiumVertex)), \
        constant uint* vanillaFrame BIND(buffer(terrainVanillaFrameBuffer), function_constant(terrainUsesVanillaVertex)), \
        constant VanillaTerrainSection26_2& vanillaSection BIND(buffer(terrainVanillaSectionBuffer), function_constant(terrainUsesVanillaLegacySection)), \
        constant VanillaTerrainUniform26_3& vanillaTerrain BIND(buffer(terrainVanillaUniformBuffer), function_constant(terrainUsesRenderPearl)), \
        constant VanillaTerrainFog& vanillaFog BIND(buffer(terrainVanillaFogBuffer), function_constant(terrainUsesVanillaVertex)),

#define TERRAIN_TRANSLUCENT_VALUES(...) in, frontFacing, __VA_ARGS__, atlas, atlasSampler, normalMap, normalSampler, \
        specularMap, specularSampler, sceneColor, colorSampler, sceneDepth, depthSampler, waterStars, starSampler, \
        waterReceivers, waterHits, cloudCapture, preGlassRays, glassPyramid, cloudMap, cloudSampler, sun0, sunSampler0, \
        sun1, sunSampler1, sun2, sunSampler2, worldLights, refs, hits, proxies, shadow, env, lighting, \
        lights, headers, indices

#define TERRAIN_BIND(...) [[__VA_ARGS__]]
#define TERRAIN_UNBOUND(...)
#define TERRAIN_TRANSLUCENT_LOCAL_GLOBALS GlobalsPtr globals,

inline WaterStyleProfile terrainTranslucentStyle(constant TerrainEnvironment& env) {
    return resolveWaterStyle(env.materialContract.x, env.styleWaterOptics0, env.styleWaterOptics1,
            env.styleWaterOptics2, env.styleWaterAbsorption, env.styleSurfaceAndWave, env.styleWaterTimingExt);
}

template<typename GlobalsPtr>
inline TerrainTranslucentSample shadeTerrainTranslucent(float3 destination, TERRAIN_TRANSLUCENT_ARGUMENTS(TERRAIN_UNBOUND, TERRAIN_TRANSLUCENT_LOCAL_GLOBALS)) {
    // Evaluate window-depth gradients before material branches and alpha discard.
    const float2 waterDepthGradient = terrainTranslucentRefraction && env.styleWaterOptics0.w > 0.0f
            ? float2(dfdx(in.position.z), dfdy(in.position.z)) : float2(0.0f);
    if (terrainTranslucentWaterOnly) in.material = 0x83u;
    const bool ice = !terrainTranslucentWaterOnly && terrainIceMaterial(in.material);
    const bool underwaterIce = ice && terrainWaterCameraUnderwater(env);
    TerrainFragmentSurface surface = prepareTerrainFragmentSurface(
            in, frontFacing, terrainSurfaceTranslucent, globals, env, atlas, atlasSampler,
            underwaterIce || (terrainTranslucentHybridWater && terrainGlassMaterial(in.material)));
    const TerrainWorldTransform world{shadowWorldRotation(shadow), shadow.cameraBlockAndFlags.xyz,
            shadow.cameraFractionAndMinTrans.xyz, shadow.caps.x};

    const bool glass = !terrainTranslucentWaterOnly && terrainGlassSurface(in.material, surface.geometricNormal);
    if (!glass && !underwaterIce && surface.color.a < 0.01f) discard_fragment();
    if (underwaterIce) surface.color.a = 1.0f;
    TerrainGlassOptics glassOptics{};
    WaterStyleProfile style{};
    TerrainWaterSurface water{};
    TerrainSurfaceMaterial material{};
    float3 reflectionAlbedo(0.0f);
    float opticsWeight = 0.0f;
    float reactive = 0.0f;
    bool hasAuthoredNormal = false;
    bool isWater = false;
    const TerrainSunQuality quality{terrainTranslucentTwoCascades ? 2u : 3u, terrainTranslucentSingleCompare};

    if (glass) {
        const float frame = terrainGlassFrame(in.material & 0xffu, saturate(surface.color.a));
        const float3 normal = terrainGlassNormal(in.viewPosition, surface.geometricNormal, frame, world);
        const bool surfaceReflections = terrainSurfaceReflectionsSelected(env);
        const bool hasHybridReceivers = terrainTranslucentHybridWater && surfaceReflections
                && waterReceivers.get_width() > 1u;
        float4 hit(0.0f);
        if (hasHybridReceivers) {
            hit = resolveTerrainHybridSurface(in.position.xy, -in.viewPosition.z,
                    surface.geometricNormal, normal, lighting.extentAndClusterCap.xy,
                    waterReceivers, waterHits, terrainGlassReceiverKind);
        }
        glassOptics = prepareTerrainGlassOptics(in, surface, frame, normal, terrainTranslucentHybrid,
                hasHybridReceivers, surfaceReflections, terrainTranslucentAmbientOnly, globals, env, lighting,
                sceneColor, colorSampler, sceneDepth, glassPyramid, hit);
    } else {
        if (terrainTranslucentLabPbr) {
            const float4 encoded = sampleLabPbrMap(normalMap, normalSampler, in.atlasUv, surface.uvDx, surface.uvDy);
            const LabPbrPresence presence = decodeLabPbrPresence(encoded.a);
            hasAuthoredNormal = presence.normal;
            surface.hasAuthoredSpecular = presence.specular;
            surface.authoredSpecular = sampleLabPbrMap(specularMap, specularSampler, in.atlasUv, surface.uvDx, surface.uvDy);
            if (hasAuthoredNormal) {
                surface.ambientOcclusion = saturate(encoded.b);
                surface.shadingNormal = labPbrTangentNormal(surface.geometricNormal, encoded.rg,
                        surface.positionDx, surface.positionDy, surface.uvDx, surface.uvDy);
            }
        }
        if (terrainTranslucentThinSss) readTerrainThinSss(surface, in.atlasUv, env, specularMap, terrainTranslucentLabPbr);

        style = terrainTranslucentStyle(env);
        const auto admission = classifyTerrainOptics(in.material, surface.emissionCode, surface.geometricNormal,
                in.skyVisibility, surface.hasAuthoredSpecular, terrainTranslucentAmbientOnly, env);
        isWater = terrainTranslucentWaterOnly || (admission.tagged && (in.material & 7u) == 3u);
        water = prepareTerrainWaterSurface(isWater, in, surface, globals, env, world,
                style, lighting.extentAndClusterCap.xy, terrainTranslucentTextureWarp, atlas, atlasSampler);

        reactive = water.top ? 0.55f * style.waveStrength : 0.0f;
        if (isWater) {
            const bool reflectionSelected = terrainWaterReflectionSelected(env);
            reflectionAlbedo = surface.diffuseAlbedo;
            material = resolveTerrainSurface(in.material, reflectionAlbedo, float2(0.0f), 0.0f,
                    in.skyVisibility, 0.0f, reflectionSelected, style);
            if (terrainTranslucentLabPbr && surface.hasAuthoredSpecular) {
                applyLabPbrSpecular(material, surface.authoredSpecular, reflectionAlbedo);
                surface.color.rgb *= 1.0f - material.metalness;
            }
            if (style.enhanced > 0.5f || reflectionSelected || surface.hasAuthoredSpecular) {
                opticsWeight = 1.0f;
                reactive = material.reactiveWeight;
                // Distant ripples occupy less of a pixel. Preserve more history
                // there, including where jitter exposes water between blades.
                if (water.top && reflectionSelected && !terrainWaterCameraUnderwater(env)) {
                    reactive *= mix(1.0f, 0.25f, smoothstep(6.0f, 18.0f, in.fogDistance.y));
                }
                applyTerrainWaterMaterialBody(surface, in, water, material.transmission, material.wetAlbedoScale,
                        material.absorption, material.opticalDepth, material.metalness,
                        style, terrainTranslucentAmbientOnly, world, env);
                TerrainWaterReflection reflection = terrainWaterReflection(in, surface.shadingNormal,
                        surface.geometricNormal, reflectionAlbedo,
                        material.roughness, material.specularScale, material.labPbrMetalF0, material.dielectricF0,
                        material.wetness, material.metalness, surface.ambientOcclusion,
                        terrainTranslucentHybridWater, terrainTranslucentStars,
                        terrainTranslucentAmbientOnly, terrainTranslucentCelestial, style, world, env, lighting,
                        waterReceivers, waterHits, waterStars, starSampler, cloudCapture, cloudMap, cloudSampler);
                applyTerrainWaterReflection(surface, reflection, water.top, in.skyVisibility, style, env);
                surface.color.rgb += reflection.radiance;
            }
        } else {
            const auto optics = prepareTerrainOpaqueOptics(surface, in, admission, terrainTranslucentAmbientOnly,
                    terrainTranslucentCelestial, terrainTranslucentMetalBody, env, world, quality, style,
                    sun0, sunSampler0, sun1, sunSampler1, sun2, sunSampler2, cloudMap, cloudSampler);
            material = optics.material;
            reflectionAlbedo = optics.reflectionAlbedo;
            opticsWeight = optics.weight;
            if (opticsWeight > 0.0f) reactive = material.reactiveWeight;
            if (ice && opticsWeight > 0.0f) {
                const float3 normal = surface.shadingNormal;
                const float3 view = waterSafeNormal(-in.viewPosition);
                const float nDotV = saturate(dot(normal, view));
                const float3 reflected = reflect(-view, normal);
                const int2 extent(sceneColor.get_width(), sceneColor.get_height());
                float4 hit = 0.0f;
                const bool hasHybridReceivers = terrainTranslucentHybridWater && waterReceivers.get_width() > 1u;
                if (hasHybridReceivers) {
                    hit = resolveTerrainHybridSurface(in.position.xy, -in.viewPosition.z,
                            surface.geometricNormal, normal, lighting.extentAndClusterCap.xy,
                            waterReceivers, waterHits, terrainTranslucentIceReceiverKind);
                } else if (!terrainTranslucentHybrid || glassPyramid.get_width() > 1u) {
                    hit = terrainGlassScreenReflection(in.viewPosition, in.position.xy,
                            reflected, extent, lighting.projection, terrainTranslucentHybrid,
                            sceneColor, colorSampler, sceneDepth, glassPyramid);
                }
                if (hit.a > 0.0f) {
                    const float3 sky = terrainEnvironmentLookup(reflected, normal, material.roughness,
                            1.0f, false, env)
                            * (surface.ambientOcclusion * saturate(in.skyVisibility));
                    const float3 fresnel = terrainSchlickFresnel(
                            terrainMaterialF0(material, reflectionAlbedo), nDotV);
                    const float3 iceResponse = mix(fresnel, float3(1.0f), 0.125f);
                    surface.color.rgb += (hit.rgb * iceResponse - sky * fresnel) * hit.a * material.specularScale
                            * (1.0f - material.roughness * 0.48f);
                }
            }
        }
    }

    const float3 shadowNormal = hasAuthoredNormal ? surface.geometricNormal : surface.shadingNormal;
    float3 lamps(0.0f);
    if (glass || (opticsWeight > 0.0f && !ice)) {
        lamps = evaluateClusteredMaterialSpecular(in.viewPosition,
                glass ? glassOptics.normal : surface.shadingNormal,
                glass ? glassOptics.normal : shadowNormal,
                glass ? float3(1.0f) : reflectionAlbedo,
                glass ? glassOptics.roughness : material.roughness,
                glass ? 3.25f : material.specularScale,
                glass ? float3(-1.0f) : material.labPbrMetalF0,
                glass ? 0.04f : material.dielectricF0,
                glass ? 0.0f : material.wetness,
                glass ? 0.0f : material.metalness,
                in.position.xy, !glass && material.kind != SurfaceKind::Glass,
                env, lighting, lights, headers, indices, worldLights, refs, shadow, proxies, hits);
    }
    if (glass) return shadeTerrainGlass(glassOptics, lamps);
    if (opticsWeight > 0.0f) surface.color.rgb += opticsWeight * lamps;

    const TerrainDiffuseReceiver receiver{
        in.viewPosition, surface.shadingNormal, shadowNormal, surface.diffuseAlbedo, in.skyVisibility,
        surface.ambientOcclusion, surface.thinSssWeight, in.tintColor.a, in.material
    };
    float4 gi(0.0f);
    if (terrainUsesDynamicGi) gi = in.giLighting;
    const auto giMode = terrainUsesDynamicGi ? TerrainGiAmbientMode::Dynamic : TerrainGiAmbientMode::Off;
    float3 diffuse = terrainEnvironmentDiffuse(receiver, env, world, quality, terrainTranslucentCelestial,
            terrainTranslucentThinSss, gi, giMode, style, sun0, sunSampler0, sun1, sunSampler1, sun2, sunSampler2,
            cloudMap, cloudSampler);
    if (water.top) diffuse = waterLowLight(diffuse, terrainWaterNightSky(in.skyVisibility, style, env),
            waterNightSkyLuma(env.skyReflectionColorAndHorizonStrength.rgb));
    surface.color.rgb += diffuse;
    TerrainHalfDiffuseCapture unused{};
    if (terrainTranslucentAmbientOnly) {
        surface.color.rgb += evaluateClusteredDirectMode<false, false, false>(
                in.viewPosition, surface.shadingNormal, shadowNormal, surface.diffuseAlbedo, 0.0f,
                in.position.xy, in.blockLight, env, lighting, lights, headers, indices, worldLights, refs, shadow,
                proxies, hits, 0u, nullptr, float3(0.0f), unused);
    } else {
        surface.color.rgb += evaluateClusteredDirectMode<false, false>(
                in.viewPosition, surface.shadingNormal, shadowNormal, surface.diffuseAlbedo,
                terrainLocalSssWeight(surface.thinSssWeight, terrainFeatures),
                in.position.xy, in.blockLight, env, lighting, lights, headers, indices, worldLights, refs, shadow,
                proxies, hits, 0u, nullptr, float3(0.0f), unused);
    }
    if (terrainTranslucentLabPbr) applyTerrainAuthoredEmission(surface, env);

    const float4 fog(decodeLinearRgb(globals->fogColor.rgb), terrainFogBlend(in, globals));
    float4 color(mix(surface.color.rgb, fog.rgb, fog.a), surface.color.a);
    WaterSceneMix sceneMix{};
    if (isWater) color = finishTerrainWaterInterface(color, fog, in, surface.geometricNormal, water,
            style, world, env, lighting, terrainTranslucentRefraction, frontFacing, waterDepthGradient, sceneMix,
            sceneColor, colorSampler, sceneDepth, depthSampler);
    float3 shafts(0.0f);
    float airFraction = 0.0f;
    if (terrainTranslucentCloudCapture && isWater && preGlassRays.get_width() > 1u) {
        // The background has already received the light shafts. Transmission
        // keeps part of it. The reflected and refracted samples predate them.
        constexpr sampler linearRay(coord::normalized, address::clamp_to_edge, filter::linear);
        float2 uv = in.position.xy / float2(lighting.extentAndClusterCap.xy);
        float4 rays = preGlassRays.sample(linearRay, uv, level(0.0f));
        airFraction = saturate(length(in.viewPosition) / max(rays.a, 0.001f));
        shafts = rays.rgb;
    }
    // The opaque capture cannot refract a lake or glass already blended behind
    // a waterfall. Keep that destination wherever the capture no longer matches.
    if (terrainTranslucentRefraction && !water.top && sceneMix.weight > 0.0f
            && !terrainWaterCameraUnderwater(env)) {
        float3 opaque = sceneColor.read(uint2(in.position.xy)).rgb + shafts;
        float confidence = waterfallBackgroundConfidence(opaque, destination);
        sceneMix.weight *= confidence;
        sceneMix.contribution *= confidence;
    }
    const float backgroundWeight = max(1.0f - color.a - sceneMix.weight, 0.0f);
    float3 radiance = color.rgb * color.a + sceneMix.contribution;
    radiance += shafts * (airFraction - backgroundWeight);
    return {float4(max(radiance, 0.0f), color.a),
            float3(backgroundWeight), saturate(reactive)};
}

// Select the uniform layout at specialization time. Keep the original Sodium
// constant pointer through the out-of-line shader instead of repacking it per fragment.
inline TerrainTranslucentSample shadeTerrainTranslucentForLayout(
        float3 destination, TERRAIN_TRANSLUCENT_ARGUMENTS(TERRAIN_UNBOUND, TERRAIN_TRANSLUCENT_GLOBALS(TERRAIN_UNBOUND))) {
    if (terrainUsesSodiumVertex) {
        return shadeTerrainTranslucent(destination, TERRAIN_TRANSLUCENT_VALUES(&sodiumGlobals));
    }
    const TerrainFragmentGlobals globals = terrainFragmentGlobals(
            sodiumGlobals, vanillaFrame, vanillaSection, vanillaTerrain, vanillaFog);
    return shadeTerrainTranslucent(destination, TERRAIN_TRANSLUCENT_VALUES(&globals));
}

struct TerrainTranslucentDualOutput {
    float4 color [[color(0), raster_order_group(0)]];
    float4 transmission [[color(0), index(1), raster_order_group(0)]];
};

fragment TerrainTranslucentDualOutput terrain_fragment_translucent_dual(
        float4 destination [[color(0), raster_order_group(0)]], TERRAIN_TRANSLUCENT_ARGUMENTS(TERRAIN_BIND, TERRAIN_TRANSLUCENT_GLOBALS(TERRAIN_BIND))) {
    const TerrainTranslucentSample source = shadeTerrainTranslucentForLayout(
            destination.rgb, TERRAIN_TRANSLUCENT_VALUES(sodiumGlobals, vanillaFrame, vanillaSection, vanillaTerrain, vanillaFog));
    return {source.color, float4(source.transmission, 0.0f)};
}

struct TerrainTranslucentReactiveOutput {
    float4 color [[color(0), raster_order_group(0)]];
    float reactive [[color(1)]];
};

fragment TerrainTranslucentReactiveOutput terrain_fragment_translucent_reactive(
        float4 destination [[color(0), raster_order_group(0)]], TERRAIN_TRANSLUCENT_ARGUMENTS(TERRAIN_BIND, TERRAIN_TRANSLUCENT_GLOBALS(TERRAIN_BIND))) {
    const TerrainTranslucentSample source = shadeTerrainTranslucentForLayout(
            destination.rgb, TERRAIN_TRANSLUCENT_VALUES(sodiumGlobals, vanillaFrame, vanillaSection, vanillaTerrain, vanillaFog));
    return {source.color + destination * float4(source.transmission, 1.0f - source.color.a), source.reactive};
}

#undef TERRAIN_TRANSLUCENT_ARGUMENTS
#undef TERRAIN_TRANSLUCENT_VALUES
#undef TERRAIN_TRANSLUCENT_GLOBALS
#undef TERRAIN_TRANSLUCENT_LOCAL_GLOBALS
#undef TERRAIN_BIND
#undef TERRAIN_UNBOUND

fragment float4 terrain_fragment_hiz_water(
        TerrainVertexOut in [[stage_in]], bool frontFacing [[front_facing]],
        constant SodiumTerrainGlobals& sodiumGlobals [[buffer(terrainGlobalsBuffer), function_constant(terrainUsesSodiumVertex)]],
        constant uint* vanillaFrame [[buffer(terrainVanillaFrameBuffer), function_constant(terrainUsesVanillaVertex)]],
        constant VanillaTerrainSection26_2& vanillaSection [[buffer(terrainVanillaSectionBuffer), function_constant(terrainUsesVanillaLegacySection)]],
        constant VanillaTerrainUniform26_3& vanillaTerrain [[buffer(terrainVanillaUniformBuffer), function_constant(terrainUsesRenderPearl)]],
        constant VanillaTerrainFog& vanillaFog [[buffer(terrainVanillaFogBuffer), function_constant(terrainUsesVanillaVertex)]],
        constant TerrainLocalShadow& shadow [[buffer(terrainLocalShadowParamsBuffer)]],
        constant TerrainEnvironment& env [[buffer(terrainEnvironmentBuffer)]],
        texture2d<float> atlas [[texture(terrainBlockAtlasTexture)]],
        sampler atlasSampler [[sampler(terrainBlockAtlasTexture)]]) {
    const TerrainFragmentGlobals globals = terrainFragmentGlobals(
            sodiumGlobals, vanillaFrame, vanillaSection, vanillaTerrain, vanillaFog);
    const TerrainFragmentSurface surface = prepareTerrainFragmentSurface(
            in, frontFacing, terrainSurfaceTranslucent, &globals, env, atlas, atlasSampler,
            terrainGlassMaterial(in.material));
    const float3 flat = surface.geometricNormal;
    const bool surfaceReflections = terrainSurfaceReflectionsSelected(env);
    if (terrainGlassSurface(in.material, flat)) {
        if (!surfaceReflections) discard_fragment();
        const TerrainWorldTransform world{shadowWorldRotation(shadow), shadow.cameraBlockAndFlags.xyz,
                shadow.cameraFractionAndMinTrans.xyz, shadow.caps.x};
        const float frame = terrainGlassFrame(in.material & 0xffu, saturate(surface.color.a));
        const float3 normal = terrainGlassNormal(in.viewPosition, flat, frame, world);
        const uint2 packed = packTerrainTranslucentReceiverNormal(flat)
                | (packTerrainTranslucentReceiverNormal(normal) << 10u);
        const uint kind = (terrainGlassReceiverKind << 5u) | uint(round(terrainGlassRoughness(frame) * 31.0f));
        return float4(float2(packed), -in.viewPosition.z, float(kind));
    }
    if (terrainIceMaterial(in.material) && dot(flat, flat) >= 0.5f) {
        if (!terrainIceReflectionsSelected(env)) discard_fragment();
        const auto material = resolveTerrainSurface(in.material, surface.unlitAlbedo, float2(0.0f),
                0.0f, in.skyVisibility, 0.0f, true, terrainTranslucentStyle(env));
        const uint2 normal = packTerrainTranslucentReceiverNormal(flat);
        const uint packed = (terrainTranslucentIceReceiverKind << 5u) | uint(round(material.roughness * 31.0f));
        return float4(float2(normal), -in.viewPosition.z, float(packed));
    }
    const float3 up = normalize(env.worldUpAndMedium.xyz);
    if (dot(flat, flat) < 0.5f || (in.material & 0xffu) != 0x83u
            || terrainWaterCameraUnderwater(env) || max(dot(flat, up), 0.0f) <= 0.60f) {
        discard_fragment();
    }
    const WaterStyleProfile style = terrainTranslucentStyle(env);
    const float time = env.materialContract.x == 2u ? env.materialWeatherAndTime.z : 0.0f;
    const float3 wave = waterWaveNormal(in.viewPosition, flat, shadowWorldRotation(shadow),
            shadow.cameraBlockAndFlags.xyz, shadow.cameraFractionAndMinTrans.xyz, shadow.caps.x, style, time);
    float2 oct = wave.xy / (abs(wave.x) + abs(wave.y) + abs(wave.z));
    if (wave.z < 0.0f) oct = (1.0f - abs(oct.yx)) * select(float2(-1.0f), float2(1.0f), oct >= 0.0f);
    const uint packed = (1u << 5u) | uint(round(saturate(style.roughness) * 31.0f));
    return float4(oct, -in.viewPosition.z, float(packed));
}

// Vanilla shares the main pass material contract. Its opaque receiver replay
// consumes the same packed query format as the existing Hybrid compute pass.
inline float terrainPuddleCoverage(TerrainSurfaceMaterial material, float2 worldXZ, float footprint) {
    if (material.transmission > 0.0f || material.kind == SurfaceKind::Water
            || material.kind == SurfaceKind::Glass || material.kind == SurfaceKind::Porous
            || material.wetness <= 0.02f) return 0.0f;
    const int2 cell = int2(floor(worldXZ * 0.25f));
    uint hash = uint(cell.x) * 0x9e3779b9u + uint(cell.y) * 0x85ebca6bu;
    hash = (hash ^ (hash >> 16u)) * 0x7feb352du;
    hash = (hash ^ (hash >> 15u)) * 0x846ca68bu;
    hash ^= hash >> 16u;
    if ((hash & 3u) == 0u) return 0.0f;
    const float2 jitter = (float2((hash >> 2u) & 15u, (hash >> 6u) & 15u) / 15.0f - 0.5f) * 0.48f;
    const float2 p = worldXZ - (float2(cell) * 4.0f + 2.0f) - jitter;
    const float radius = 1.05f + float((hash >> 10u) & 255u) / 255.0f * 0.45f;
    const float aspect = 0.68f + float((hash >> 18u) & 63u) / 63.0f * 0.25f;
    const float turn = (hash & (1u << 24u)) == 0u ? 1.0f : -1.0f;
    const float2 q(p.x * 0.8f + p.y * 0.6f * turn, (p.y * 0.8f - p.x * 0.6f * turn) / aspect);
    const float breakup = (metallumWaterValueNoiseV1(worldXZ * 1.6f + float2(43.1f, 19.4f), 255) - 0.5f) * 0.12f;
    const float width = clamp(footprint / radius, 0.035f, 0.16f);
    return saturate(material.wetness) * (1.0f - smoothstep(0.84f - width, 0.84f + width, length(q) / radius + breakup));
}

fragment float4 terrain_fragment_hiz_opaque(
        TerrainVertexOut in [[stage_in]], bool frontFacing [[front_facing]],
        constant uint* frame [[buffer(terrainVanillaFrameBuffer)]],
        constant VanillaTerrainSection26_2& section [[buffer(terrainVanillaSectionBuffer), function_constant(terrainUsesVanillaLegacySection)]],
        constant VanillaTerrainUniform26_3& terrain [[buffer(terrainVanillaUniformBuffer), function_constant(terrainUsesRenderPearl)]],
        constant VanillaTerrainFog& fog [[buffer(terrainVanillaFogBuffer)]],
        constant TerrainLocalShadow& shadow [[buffer(terrainLocalShadowParamsBuffer)]],
        constant TerrainEnvironment& env [[buffer(terrainEnvironmentBuffer)]],
        texture2d<float> atlas [[texture(terrainBlockAtlasTexture)]],
        sampler atlasSampler [[sampler(terrainBlockAtlasTexture)]]) {
    const uint2 size = terrainUsesRenderPearl ? terrain.atlasSize : section.atlasSize;
    const TerrainFragmentGlobals globals{fog.color, fog.environmental, fog.renderDistance,
            1.0f / float2(size), vanillaTerrainRgss(frame)};
    const TerrainFragmentSurface surface = prepareTerrainFragmentSurface(
            in, frontFacing, terrainPass, &globals, env, atlas, atlasSampler);
    const float3 normal = surface.geometricNormal;
    const float2 worldXZ = terrainWorldPosition(in.viewPosition, shadowWorldRotation(shadow),
            shadow.cameraBlockAndFlags.xyz, shadow.cameraFractionAndMinTrans.xyz).xz;
    const float footprint = 0.5f * (length(dfdx(worldXZ)) + length(dfdy(worldXZ)));
    const uint tag = in.material & 255u;
    const float facing = max(0.0f, dot(normal, normalize(env.worldUpAndMedium.xyz)));
    const bool ice = terrainIceMaterial(tag);
    if (!terrainSurfaceReflectionsSelected(env) || (ice && !terrainIceReflectionsSelected(env))) discard_fragment();
    const bool tagged = tag == 0x82u || tag == 0x84u || ice;
    const float rain = env.materialContract.x == 2u ? env.materialWeatherAndTime.x : 0.0f;
    const bool wettable = (tag & 0xf8u) == 0x80u && rain > 0.0f && in.skyVisibility > 0.0f && facing > 0.55f;
    if (dot(normal, normal) < 0.5f || (!tagged && !wettable)) discard_fragment();

    const TerrainSurfaceMaterial material = resolveTerrainSurface(in.material, surface.unlitAlbedo, worldXZ,
            facing, in.skyVisibility, rain, true, terrainTranslucentStyle(env));
    const float pool = terrainPuddleCoverage(material, worldXZ, footprint);
    if (!tagged && pool <= 0.075f) discard_fragment();
    const uint kind = ice ? 5u : tag == 0x82u ? 2u : tagged ? 3u : 4u;
    const float roughness = tagged ? material.roughness : mix(material.roughness, 0.06f, pool);
    const float3 toEye = waterSafeNormal(-in.viewPosition);
    const float3 f0 = terrainMaterialF0(material, surface.unlitAlbedo);
    const float3 fresnel = terrainSchlickFresnel(f0, max(dot(normal, toEye), 0.0f));
    const float3 skyRadiance = terrainEnvironmentLookup(reflect(-toEye, normal), normal,
            material.roughness, 1.0f, !terrainIceMaterial(tag), env) * terrainSkyAperture(material.kind, in.skyVisibility);
    const float smoothness = saturate(1.0f - roughness);
    // GeometryReflectionMaterialPolicy limits for METAL and SMOOTH_DIELECTRIC.
    const float squaredSmoothness = smoothness * smoothness;
    const float sharpWeight = (kind == 2u ? 0.28f : 0.50f) * squaredSmoothness * squaredSmoothness;
    const float sceneShare = ice ? 1.0f : tagged ? mix(sharpWeight, 1.0f, pool) : pool;
    const float3 sceneResponse = ice ? mix(fresnel, float3(1.0f), 0.125f) : fresnel;
    const float3 response = sceneResponse * ((1.0f - roughness * 0.48f) * material.specularScale
            * (tagged ? 1.0f : material.wetness) * sceneShare);
    float2 oct = normal.xy / (abs(normal.x) + abs(normal.y) + abs(normal.z));
    if (normal.z < 0.0f) oct = (1.0f - abs(oct.yx)) * select(float2(-1.0f), float2(1.0f), oct >= 0.0f);
    const uint2 packedNormal = uint2(round((oct * 0.5f + 0.5f) * 1023.0f));
    const uint3 weight = uint3(round(sqrt(saturate(response)) * 255.0f));
    const uint3 sky = uint3(round(sqrt(saturate(skyRadiance * 0.25f)) * 63.0f));
    const uint3 optics = weight | (sky << 8u);
    const uint receiver = (kind << 5u) | uint(round(saturate(roughness) * 31.0f));
    return float4(float(packedNormal.x | (optics.r << 10u)), float(packedNormal.y | (optics.g << 10u)),
            -in.viewPosition.z, float(receiver | (optics.b << 8u)));
}
