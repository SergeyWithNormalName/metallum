#define METALLUM_OPAQUE_RASTER_L6
#include "MetallumTerrainHalfDiffuse.h"
#undef METALLUM_OPAQUE_RASTER_L6
#include "MetallumTerrainOpaqueOptics.h"
#include "MetallumTerrainEmission.h"

using namespace metallum_terrain;

constant bool terrainOpaqueAmbientOnly = (terrainFeatures & (1u << 3)) != 0u;
constant bool terrainOpaqueHalfDiffuse = (terrainFeatures & (1u << 5)) != 0u;
constant bool terrainOpaqueSparse = (terrainFeatures & (1u << 6)) != 0u;
constant bool terrainOpaqueLabPbr = (terrainFeatures & (1u << 7)) != 0u;
constant bool terrainOpaqueThinSss = (terrainFeatures & (1u << 8)) != 0u;
constant bool terrainOpaqueReactive = (terrainFeatures & (1u << 10)) != 0u;
constant bool terrainOpaqueZeroSky = (terrainFeatures & (1u << 11)) != 0u;
constant bool terrainOpaqueCapture = (terrainFeatures & (1u << 12)) != 0u;
constant bool terrainOpaqueTwoSunCascades = (terrainFeatures & (1u << 13)) != 0u;
constant bool terrainOpaqueSingleSunCompare = (terrainFeatures & (1u << 14)) != 0u;
constant bool terrainOpaqueMetalBody = (terrainFeatures & (1u << 15)) != 0u;
constant bool terrainOpaqueSpecularAtlas = terrainOpaqueLabPbr || terrainOpaqueThinSss;
constant bool terrainOpaqueCelestial = !terrainOpaqueAmbientOnly && !terrainOpaqueZeroSky && !terrainOpaqueCapture;
constant bool terrainOpaqueThirdCascade = terrainOpaqueCelestial && !terrainOpaqueTwoSunCascades;
constant bool terrainOpaqueHalfField = terrainOpaqueHalfDiffuse && !terrainOpaqueCapture;
constant bool terrainOpaqueTile = terrainOpaqueSparse && (terrainFeatures & (1u << 25)) != 0u;
constant bool terrainOpaqueSparseGather = terrainOpaqueSparse && !terrainOpaqueTile && terrainPass == terrainSurfaceSolid;
constant bool terrainOpaqueReceiverPayload = terrainOpaqueTile || terrainOpaqueSparseGather;
constant bool terrainOpaqueSparsePlane = terrainOpaqueSparse && terrainPass != terrainSurfaceTranslucent;
constant bool terrainOpaqueWritesReactive = terrainOpaqueReactive && !terrainOpaqueCapture;

struct TerrainOpaqueOutput {
    float4 color [[color(0)]];
    float reactive [[color(1), function_constant(terrainOpaqueWritesReactive)]];
    float4 sparsePosition [[color(2), function_constant(terrainOpaqueSparsePlane)]];
    float4 sparseNormal [[color(3), function_constant(terrainOpaqueReceiverPayload)]];
    float4 sparseAlbedo [[color(4), function_constant(terrainOpaqueReceiverPayload)]];
    float2 sparseDepthFog [[color(5), function_constant(terrainOpaqueSparseGather)]];
};

struct TerrainOpaqueReceiver {
    uint cluster;
    MetallumClusterHeaderV1 header;
    uint candidateCount;
    uint activeLights;
    uint phase;
};

inline TerrainOpaqueReceiver terrainOpaqueReceiver(
        TerrainVertexOut in, TerrainFragmentSurface surface, float localSssWeight, bool ordinarySurface, float2 pixel,
        constant MetallumLightingParamsV1& lighting,
        device const MetallumClusterHeaderV1* headers, constant TerrainLocalShadow& shadow) {
    TerrainOpaqueReceiver selection{};
    if (!all(isfinite(in.viewPosition)) || !all(isfinite(surface.shadingNormal))
            || lighting.reserved0.w != 1u || lighting.capacitiesAndFlags.w != 64u
            || lighting.gridAndLightCount.z != 6u) {
        return selection;
    }

    selection.cluster = clusterIndex(pixel, -in.viewPosition.z, lighting);
    if (selection.cluster >= lighting.capacitiesAndFlags.x) return selection;
    selection.activeLights = min(lighting.gridAndLightCount.w, lighting.capacitiesAndFlags.y);
    if (selection.activeLights == 0u) return selection;
    selection.header = headers[selection.cluster];
    const uint capacity = lighting.capacitiesAndFlags.z;
    if (selection.header.offset > capacity || selection.header.count > capacity - selection.header.offset) {
        return selection;
    }
    selection.candidateCount = min(min(selection.header.count, lighting.extentAndClusterCap.z), 256u);

    const float3 cameraFraction = shadow.cameraFractionAndMinTrans.xyz;
    const bool validShadow = shadow.caps.x == 5u && shadow.worldAndFlags.z == 1u
            && shadow.caps.y > 0u && shadow.caps.y <= 3u
            && shadow.caps.z > 0u && shadow.caps.z <= 96u
            && shadow.caps.w == selection.activeLights && shadow.caps.w <= 4096u
            && all(shadow.contract.xy == lighting.frameIdAndGeneration.zw)
            && all(shadow.proxyAndFrame.zw == lighting.frameIdAndGeneration.xy)
            && shadow.proxyAndFrame.y <= 32u && shadow.proxyAndFrame.x <= shadow.proxyAndFrame.y
            && all(isfinite(cameraFraction)) && all(cameraFraction >= 0.0f) && all(cameraFraction < 1.0f);
    if (!validShadow) return selection;

    const float3x3 worldFromView = shadowWorldRotation(shadow);
    const float3 worldRelative = cameraFraction + worldFromView * in.viewPosition;
    const float3 worldNormal = worldFromView * surface.geometricNormal;
    if (!all(isfinite(worldRelative)) || !all(isfinite(worldNormal))) return selection;
    const bool partial = isPartialReceiverSurface(worldRelative, worldNormal);
    if (halfDiffuseAdmitted(validShadow, shadow.worldAndFlags.w, partial, localSssWeight,
            selection.candidateCount, ordinarySurface, lighting.reserved0.z)) {
        selection.phase = halfDiffusePlane(worldRelative, worldNormal, -in.viewPosition.z);
    }
    return selection;
}

fragment TerrainOpaqueOutput terrain_fragment_opaque(
        TerrainVertexOut in [[stage_in]], bool frontFacing [[front_facing]],
        constant SodiumTerrainGlobals& sodiumGlobals [[buffer(terrainGlobalsBuffer), function_constant(terrainUsesSodiumVertex)]],
        constant uint* vanillaFrame [[buffer(terrainVanillaFrameBuffer), function_constant(terrainUsesVanillaVertex)]],
        constant VanillaTerrainSection26_2& vanillaSection [[buffer(terrainVanillaSectionBuffer), function_constant(terrainUsesVanillaLegacySection)]],
        constant VanillaTerrainUniform26_3& vanillaTerrain [[buffer(terrainVanillaUniformBuffer), function_constant(terrainUsesRenderPearl)]],
        constant VanillaTerrainFog& vanillaFog [[buffer(terrainVanillaFogBuffer), function_constant(terrainUsesVanillaVertex)]],
        texture2d<float> atlas [[texture(terrainBlockAtlasTexture)]], sampler atlasSampler [[sampler(terrainBlockAtlasTexture)]],
        texture2d<float> normalMap [[texture(terrainLabPbrNormalTexture), function_constant(terrainOpaqueLabPbr)]],
        sampler normalSampler [[sampler(terrainLabPbrNormalTexture), function_constant(terrainOpaqueLabPbr)]],
        texture2d<float> specularMap [[texture(terrainLabPbrSpecularTexture), function_constant(terrainOpaqueSpecularAtlas)]],
        sampler specularSampler [[sampler(terrainLabPbrSpecularTexture), function_constant(terrainOpaqueLabPbr)]],
        texture2d<float> cloudMap [[texture(terrainCloudShadowTexture), function_constant(terrainOpaqueCelestial)]],
        sampler cloudSampler [[sampler(terrainCloudShadowTexture), function_constant(terrainOpaqueCelestial)]],
        depth2d<float> sun0 [[texture(terrainSunShadowTexture0), function_constant(terrainOpaqueCelestial)]],
        sampler sunSampler0 [[sampler(terrainSunShadowTexture0), function_constant(terrainOpaqueCelestial)]],
        depth2d<float> sun1 [[texture(terrainSunShadowTexture1), function_constant(terrainOpaqueCelestial)]],
        sampler sunSampler1 [[sampler(terrainSunShadowTexture1), function_constant(terrainOpaqueCelestial)]],
        depth2d<float> sun2 [[texture(terrainSunShadowTexture2), function_constant(terrainOpaqueThirdCascade)]],
        sampler sunSampler2 [[sampler(terrainSunShadowTexture2), function_constant(terrainOpaqueThirdCascade)]],
        TerrainHalfDiffuseField halfField [[texture(terrainHalfDiffuseTexture), function_constant(terrainOpaqueHalfField)]],
        device const float4* worldLights [[buffer(terrainWorldLightsBuffer)]],
        device const uint4* refs [[buffer(terrainLocalShadowRefsBuffer)]],
        device const uint2* hits [[buffer(terrainLocalShadowHitsBuffer)]],
        device const TerrainVoxelProxies& proxies [[buffer(terrainLocalShadowProxiesBuffer)]],
        constant TerrainLocalShadow& shadow [[buffer(terrainLocalShadowParamsBuffer)]],
        constant TerrainEnvironment& environment [[buffer(terrainEnvironmentBuffer)]],
        constant MetallumLightingParamsV1& lighting [[buffer(terrainLightingBuffer)]],
        device const MetallumGpuLightV1* lights [[buffer(terrainLightsBuffer)]],
        device const MetallumClusterHeaderV1* headers [[buffer(terrainClusterHeadersBuffer)]],
        device const ushort* indices [[buffer(terrainClusterIndicesBuffer)]]) {
    const TerrainFragmentGlobals globals = terrainFragmentGlobals(
            sodiumGlobals, vanillaFrame, vanillaSection, vanillaTerrain, vanillaFog);
    TerrainOpaqueOutput out{};
    TerrainFragmentSurface surface = prepareTerrainFragmentSurface(
            in, frontFacing, terrainPass, &globals, environment, atlas, atlasSampler);
    if (terrainOpaqueLabPbr) {
        readTerrainAuthoredLabPbr(surface, in.atlasUv, normalMap, normalSampler, specularMap, specularSampler);
    }
    if (terrainOpaqueThinSss) {
        readTerrainThinSss(surface, in.atlasUv, environment, specularMap, terrainOpaqueLabPbr);
    }

    const auto admission = classifyTerrainOptics(in.material, surface.emissionCode, surface.geometricNormal,
            in.skyVisibility, surface.hasAuthoredSpecular, terrainOpaqueAmbientOnly, environment);
    const bool ordinary = halfDiffuseOrdinaryReceiver(admission.tagged, admission.rainy,
            surface.emissionCode, surface.diffuseAlbedo);
    const float2 pixel = in.position.xy;
    TerrainHalfDiffuseCapture halfCapture{};
    if (terrainOpaqueCapture) {
        const float2 clusterPixel = halfDiffuseCaptureClusterPixel(pixel, lighting.extentAndClusterCap.xy);
        const auto receiver = terrainOpaqueReceiver(in, surface, 0.0f, ordinary, clusterPixel, lighting, headers, shadow);
        const uint phase = halfDiffuseCapturePhase(receiver.phase, dot(in.viewPosition, in.viewPosition),
                receiver.activeLights, lighting.frameIdAndGeneration.xy, halfDiffuseFrame(proxies));
        if (phase != 0u) {
            halfCapture = makeHalfDiffuseCapture(surface.diffuseAlbedo);
            const float3 exact = evaluateClusteredDirectMode<true, false>(
                    in.viewPosition, surface.geometricNormal, surface.geometricNormal,
                    float3(halfCapture.highAlbedo), 0.0f, clusterPixel, in.blockLight,
                    environment, lighting, lights, headers, indices, worldLights, refs, shadow, proxies, hits,
                    0u, nullptr, float3(0.0f), halfCapture);
            out.color = packHalfDiffuseCapture(exact, phase, halfCapture);
        }
        return out;
    }

    // Only the generated fruit mask supplies its own radiance. The vine
    // underneath still receives ordinary shadows, GI and nearby torches.
    const float berryWeight = terrainPass == terrainSurfaceCutout && in.material == glowBerryMaterial
            && !terrainOpaqueLabPbr ? smoothstep(0.25f, 0.75f, terrainSurfaceEmissiveScale(environment)) : 0.0f;
    const float3 intrinsic = surface.color.rgb;
    if (berryWeight >= 1.0f) {
        out.color = applyTerrainFog(surface.color, in, &globals);
        if (terrainOpaqueWritesReactive) out.reactive = plantWindReactive(in.positionCarrier, in.fogDistance.y);
        return out;
    }

    const TerrainWorldTransform transform{shadowWorldRotation(shadow), shadow.cameraBlockAndFlags.xyz,
            shadow.cameraFractionAndMinTrans.xyz, shadow.caps.x};
    const TerrainSunQuality quality{terrainOpaqueTwoSunCascades ? 2u : 3u, terrainOpaqueSingleSunCompare};
    const auto optics = prepareTerrainOpaqueOptics(surface, in, admission, terrainOpaqueAmbientOnly,
            terrainOpaqueCelestial, terrainOpaqueMetalBody, environment, transform, quality, WaterStyleProfile{},
            sun0, sunSampler0, sun1, sunSampler1, sun2, sunSampler2, cloudMap, cloudSampler);
    // A roof suppresses the sky response, but local lamps still reflect on metal.
    const float lampWeight = optics.material.kind == SurfaceKind::Metal ? 1.0f : optics.weight;
    if (lampWeight > 0.0f && !terrainIceMaterial(in.material)) {
        const thread auto& material = optics.material;
        surface.color.rgb += lampWeight * evaluateClusteredMaterialSpecular(
                in.viewPosition, surface.shadingNormal, surface.geometricNormal, optics.reflectionAlbedo,
                material.roughness, material.specularScale, material.labPbrMetalF0, material.dielectricF0,
                material.wetness, material.metalness, pixel, true, environment, lighting, lights, headers, indices,
                worldLights, refs, shadow, proxies, hits);
    }

    // Both halves of crossed plants share sky exposure with the ground.
    // The real plane still controls transmission, local lights and shadow bias.
    const float3 skyNormal = terrainUsesWind && isWindPlant(in.positionCarrier & 15u)
            ? normalize(environment.worldUpAndMedium.xyz) : surface.shadingNormal;
    const TerrainDiffuseReceiver environmentReceiver{
        in.viewPosition, skyNormal, surface.geometricNormal, surface.diffuseAlbedo,
        terrainOpaqueZeroSky ? 0.0f : in.skyVisibility, surface.ambientOcclusion,
        surface.thinSssWeight, in.tintColor.a, in.material
    };
    float4 gi = float4(0.0f);
    if (terrainUsesDynamicGi) gi = in.giLighting;
    const auto giMode = terrainUsesDynamicGi ? TerrainGiAmbientMode::Dynamic : TerrainGiAmbientMode::Off;
    surface.color.rgb += terrainEnvironmentDiffuse<true>(environmentReceiver, environment, transform, quality,
            terrainOpaqueCelestial, terrainOpaqueThinSss, gi, giMode, WaterStyleProfile{},
            sun0, sunSampler0, sun1, sunSampler1, sun2, sunSampler2, cloudMap, cloudSampler,
            terrainPass == terrainSurfaceSolid);

    const float localSssWeight = terrainLocalSssWeight(surface.thinSssWeight, terrainFeatures);
    const auto receiver = terrainOpaqueReceiver(in, surface, localSssWeight, ordinary, pixel, lighting, headers, shadow);
    TerrainHalfDiffuseConsumer fieldLight{};
    if (terrainOpaqueHalfField) {
        fieldLight = resolveHalfDiffuseConsumer(halfField, pixel, halfDiffuseFootprint(surface.positionDx, surface.positionDy),
                receiver.phase, surface.diffuseAlbedo, dot(in.viewPosition, in.viewPosition),
                receiver.candidateCount, receiver.activeLights, lighting, halfDiffuseFrame(proxies));
    }
    // Flame and emissive masks transform the final lit color nonlinearly.
    // Their lighting must be completed here before that transform.
    const bool flame = terrainPass == terrainSurfaceCutout && (in.material == 0x3fu || in.material == 0x37u);
    const bool masked = terrainPass == terrainSurfaceCutout && surface.emissionCode != 0u && (in.material & 128u) != 0u;
    if (fieldLight.usesField) {
        float3 direct = fieldLight.direct;
        if (fieldLight.candidateCount != 0u) {
            direct = evaluateClusteredDirectMode<false, true, true, true>(
                    in.viewPosition, surface.shadingNormal, surface.geometricNormal, surface.diffuseAlbedo,
                    localSssWeight, pixel, in.blockLight, environment, lighting, lights, headers, indices,
                    worldLights, refs, shadow, proxies, hits, fieldLight.candidateCount, halfDiffuseFrame(proxies).lightIndices,
                    direct, halfCapture, terrainPass == terrainSurfaceCutout);
        }
        surface.color.rgb += direct;
    } else if (terrainOpaqueTile && !flame && !masked) {
        // All surviving fragments replace the packet, including zero packets
        // for field hits and self-lit surfaces. Discarded texels leave it intact.
        if (receiver.candidateCount != 0u && dot(surface.shadingNormal, surface.shadingNormal) != 0.0f) {
            const float transmission = 1.0f - terrainFogBlend(in, &globals);
            // Zero skips an empty or completely fogged receiver. The sign
            // preserves the CUTOUT rules for diagonal shadow receivers.
            out.sparsePosition = float4(in.viewPosition, terrainPass == terrainSurfaceCutout ? -transmission : transmission);
            out.sparseNormal = float4(surface.shadingNormal, in.blockLight);
            out.sparseAlbedo = float4(surface.diffuseAlbedo, localSssWeight);
        }
    } else if (terrainOpaqueSparseGather) {
        // Sparse receivers with no cluster work leave the cleared MRTs intact.
        // Nonempty misses get their exact contribution from the repair pass.
        if (receiver.candidateCount != 0u && dot(surface.shadingNormal, surface.shadingNormal) != 0.0f) {
            out.sparsePosition = float4(in.viewPosition, float(receiver.cluster + 1u));
            out.sparseNormal = float4(surface.shadingNormal, in.blockLight);
            out.sparseAlbedo = float4(surface.diffuseAlbedo, localSssWeight);
            out.sparseDepthFog = float2(in.position.z, 1.0f - terrainFogBlend(in, &globals));
        }
    } else if (terrainOpaqueAmbientOnly && !terrainOpaqueThinSss) {
        // The AMBIENT_ONLY upload never enables adaptive local shadow
        // selection. Keep the cutout receiver rules and the full L6 filter.
        surface.color.rgb += evaluateClusteredDirectMode<false, false, false, true>(
                in.viewPosition, surface.shadingNormal, surface.geometricNormal, surface.diffuseAlbedo,
                0.0f, pixel, in.blockLight, environment, lighting, lights, headers, indices,
                worldLights, refs, shadow, proxies, hits, 0u, nullptr, float3(0.0f), halfCapture,
                terrainPass == terrainSurfaceCutout);
    } else {
        surface.color.rgb += evaluateClusteredDirectMode<false, false, true, true>(
                in.viewPosition, surface.shadingNormal, surface.geometricNormal, surface.diffuseAlbedo,
                localSssWeight, pixel, in.blockLight, environment, lighting, lights, headers, indices,
                worldLights, refs, shadow, proxies, hits, 0u, nullptr, float3(0.0f), halfCapture,
                terrainPass == terrainSurfaceCutout);
    }
    if (terrainOpaqueLabPbr) applyTerrainAuthoredEmission(surface, environment);
    if (flame) {
        surface.color.rgb = terrainFlameRadiance(surface.unlitAlbedo, in.material == 0x37u,
                max(in.fogDistance.x, in.fogDistance.y), terrainSurfaceEmissiveScale(environment));
    } else if (masked) {
        surface.color.rgb = terrainMaskRadiance(surface.color.rgb, surface.emissionCode,
                terrainSurfaceEmissiveScale(environment));
        if (berryWeight > 0.0f) surface.color.rgb = mix(surface.color.rgb, intrinsic, berryWeight);
    }
    out.color = applyTerrainFog(surface.color, in, &globals);
    if (terrainOpaqueWritesReactive) {
        float wind = plantWindReactive(in.positionCarrier, in.fogDistance.y);
        out.reactive = max(wind, saturate(optics.material.reactiveWeight));
    }
    return out;
}

// Same render encoder as the receivers. A single triangle reads the final
// packet through framebuffer fetch. Only scene color is writable.
vertex float4 terrain_tile_lighting_vertex(uint id [[vertex_id]]) {
    return float4(id == 1u ? 3.0f : -1.0f, id == 2u ? 3.0f : -1.0f, 0.0f, 1.0f);
}

fragment float4 terrain_tile_lighting_fragment(
        float4 pixel [[position]], float4 base [[color(0)]], float4 receiver [[color(2)]],
        float4 normal [[color(3)]], float4 albedo [[color(4)]],
        device const float4* worldLights [[buffer(terrainWorldLightsBuffer)]],
        device const uint4* refs [[buffer(terrainLocalShadowRefsBuffer)]],
        device const uint2* hits [[buffer(terrainLocalShadowHitsBuffer)]],
        device const TerrainVoxelProxies& proxies [[buffer(terrainLocalShadowProxiesBuffer)]],
        constant TerrainLocalShadow& shadow [[buffer(terrainLocalShadowParamsBuffer)]],
        constant TerrainEnvironment& environment [[buffer(terrainEnvironmentBuffer)]],
        constant MetallumLightingParamsV1& lighting [[buffer(terrainLightingBuffer)]],
        device const MetallumGpuLightV1* lights [[buffer(terrainLightsBuffer)]],
        device const MetallumClusterHeaderV1* headers [[buffer(terrainClusterHeadersBuffer)]],
        device const ushort* indices [[buffer(terrainClusterIndicesBuffer)]]) {
    if (receiver.w == 0.0f) return base;
    // The tile path excludes authored normal maps, so the shading normal
    // and the geometric normal used to bias the shadow ray coincide.
    TerrainHalfDiffuseCapture unused{};
    const float3 direct = evaluateClusteredDirectMode<false, false, true, true>(
            receiver.xyz, normal.xyz, normal.xyz, albedo.xyz, albedo.w, pixel.xy, normal.w,
            environment, lighting, lights, headers, indices, worldLights, refs, shadow, proxies, hits,
            0u, nullptr, float3(0.0f), unused, receiver.w < 0.0f);
    return float4(base.rgb + direct * abs(receiver.w), base.a);
}
