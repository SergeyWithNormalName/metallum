package com.metallum.client.metal.render;

import com.metallum.client.lighting.reflection.geometry.GeometryPuddleReflectionPolicy;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionMaterialPolicy;

/** The receiver replay exports surface data. The main water shader samples completed compute results. */
final class WaterHiZReflectionShader {
    static final String CAPTURE = "METALLUM_WATER_HIZ_CAPTURE";
    static final String WATER = "METALLUM_HIZ_WATER_RECEIVER";

    private WaterHiZReflectionShader() {}

    static String apply(String source, boolean capture) {
        if (capture) {
            String anchor = "    vec3 metallumDerivativeNormal = cross(";
            int at = source.indexOf(anchor);
            int main = source.indexOf("void main() {");
            if (main < 0 || at < main || source.indexOf(anchor, at + anchor.length()) >= 0)
                throw new IllegalStateException("Reflection receiver anchor changed");
            return source.substring(0, main) + GeometryPuddleReflectionPolicy.shaderHelpers()
                    + GeometryReflectionMaterialPolicy.shaderHelpers() + ENCODE_RECEIVER + source.substring(main, at) + RECEIVER + source.substring(at);
        }
        String name = "vec4 metallumTraceScreenSpaceReflectionV1(";
        if (!source.contains("uniform sampler2D metallumReflectionDepth;")) return source;
        int start = source.indexOf(name);
        if (start < 0) return source;
        int body = source.indexOf('{', start);
        int end = body + 1;
        for (int depth = 1; depth > 0; end++) {
            char token = source.charAt(end);
            if (token == '{') depth++;
            if (token == '}') depth--;
        }
        return source.substring(0, start) + COMPOSITE + source.substring(end);
    }

    private static final String ENCODE_RECEIVER = """
            vec2 metallumPackReceiverNormal(vec3 normal) {
                vec2 p = normal.xy / (abs(normal.x) + abs(normal.y) + abs(normal.z));
                if (normal.z >= 0.0) return p;
                return (1.0 - abs(p.yx)) * mix(vec2(-1.0), vec2(1.0), greaterThanEqual(p, vec2(0.0)));
            }

            // Keep the normal, material coefficient and original environment
            // in the same receiver raster. RGBA32F represents each packed
            // integer exactly (at most 24 bits per channel).
            vec4 metallumPackOpaqueReceiverV1(vec3 normal, float depth, uint receiver,
                    vec3 response, vec3 environment) {
                uvec2 oct = uvec2(round((metallumPackReceiverNormal(normal) * 0.5 + 0.5) * 1023.0));
                uvec3 weight = uvec3(round(sqrt(clamp(response, 0.0, 1.0)) * 255.0));
                uvec3 sky = uvec3(round(sqrt(clamp(environment * 0.25, 0.0, 1.0)) * 63.0));
                uvec3 material = weight | (sky << 8u);
                return vec4(float(oct.x | (material.r << 10u)),
                            float(oct.y | (material.g << 10u)), depth,
                            float(receiver | (material.b << 8u)));
            }
            """;

    private static final String RECEIVER = """
                {
                    vec3 position = metallumLightingPosition;
                    vec3 normal = metallumSafeNormalV1(cross(dFdx(position), dFdy(position)));
                    if (!gl_FrontFacing) normal = -normal;
                    if (dot(normal, normal) < 0.5) discard;
                    vec3 up = normalize(metallumEnvironment.worldUpAndMedium.xyz);
                    float facing = max(0.0, dot(normal, up));
                    uint tag = metallumMaterial & 0xffu;
                    uint receiverKind;
                    float roughness;
                #ifdef METALLUM_HIZ_WATER_RECEIVER
                    if (tag != 0x83u || metallumCameraUnderwaterV1() || facing <= 0.60) discard;
                    normal = metallumWaterNormalV1(position, normal);
                    receiverKind = 1u;
                    roughness = metallumWaterStyleProfileV1().roughness;
                #else
                    bool ice = metallumIceMaterialV1(tag);
                    if (!metallumSurfaceReflectionsSelectedV1() || (ice && !metallumIceReflectionsSelectedV1())) discard;
                    bool tagged = tag == 0x82u || tag == 0x84u || ice;
                    bool wettable = (tag & 0xf8u) == 0x80u
                            && metallumEnvironment.materialContract.x == 2u
                            && metallumEnvironment.materialWeatherAndTime.x > 0.0
                            && metallumSkyVisibility > 0.0 && facing > 0.55;
                    MetallumSurfaceMaterialV1 material = metallumResolveSurfaceMaterialV1(
                            metallumMaterial, metallumUnlitBase, normal, facing,
                            metallumSkyVisibility, true, position);
                    // Evaluate derivatives before divergence for the world-fixed pool mask.
                    float pool = metallumGeometryPuddleCoverageV5(material, metallumWaterWorldPositionV1(position));
                    if (!tagged && (!wettable || pool <= 0.075)) discard;
                    receiverKind = ice ? 5u : tag == 0x82u ? 2u : tagged ? 3u : 4u;
                    roughness = tagged ? material.roughness : metallumGeometryPuddleRoughnessV5(material.roughness, pool);
                    vec3 toEye = metallumSafeNormalV1(-position);
                    vec3 f0 = metallumMaterialF0V1(material, metallumUnlitBase);
                    vec3 fresnel = metallumSchlickFresnelV1(f0, max(dot(normal, toEye), 0.0));
                    vec3 environment = metallumEnvironmentLookupV1(reflect(-toEye, normal),
                            normal, material.roughness, ice ? 0.0 : 1.0) * clamp(metallumSkyVisibility, 0.0, 1.0);
                    material.roughness = roughness;
                    float sceneShare = ice ? 1.0 : tagged ? mix(metallumGeometrySharpSceneWeightV3(material), 1.0, pool)
                            : pool;
                    float opticsWeight = tagged ? 1.0 : material.wetness;
                    vec3 sceneResponse = ice ? mix(fresnel, vec3(1.0), 0.125) : fresnel;
                    vec3 response = sceneResponse * ((1.0 - roughness * 0.48)
                            * material.specularScale * opticsWeight * sceneShare);
                #endif
                    uint packedReceiver = (receiverKind << 5u)
                            | uint(round(clamp(roughness, 0.0, 1.0) * 31.0));
                #ifdef METALLUM_HIZ_WATER_RECEIVER
                    fragColor = vec4(metallumPackReceiverNormal(normal), -position.z, float(packedReceiver));
                #else
                    fragColor = metallumPackOpaqueReceiverV1(normal, -position.z, packedReceiver,
                            response, environment);
                #endif
                    return;
                }
            """;

    private static final String COMPOSITE = """
            vec3 metallumUnpackReceiverNormal(vec2 p) {
                vec3 n = vec3(p, 1.0 - abs(p.x) - abs(p.y));
                n.xy += mix(vec2(1.0), vec2(-1.0), greaterThanEqual(n.xy, vec2(0.0))) * max(-n.z, 0.0);
                return normalize(n);
            }

            vec4 metallumTraceScreenSpaceReflectionV1(
                    vec3 viewPosition, vec3 viewDirection, vec3 flatNormal, vec3 waveNormal, float maxDistance) {
                ivec2 extent = textureSize(metallumReflectionDepth, 0);
                ivec2 sceneExtent = ivec2(metallumLighting.extentAndClusterCap.xy);
                if (any(lessThan(extent, (sceneExtent + 1) / 2))
                        || any(greaterThan(extent, sceneExtent))) return vec4(0.0);
                vec2 halfPixel = gl_FragCoord.xy * vec2(extent)
                        / vec2(metallumLighting.extentAndClusterCap.xy) - 0.5;
                ivec2 first = ivec2(floor(halfPixel));
                vec2 fraction = fract(halfPixel);
                float depth = -viewPosition.z;
                // A grazing plane has a large depth slope even between
                // adjacent pixels. Predict the depth at each tap rather than
                // widening the tolerance enough to mix different water levels.
                vec2 sourcePerHalf = vec2(metallumLighting.extentAndClusterCap.xy) / vec2(extent);
                vec2 inverseDepthSlope = vec2(dFdx(1.0 / depth), dFdy(1.0 / depth)) * sourcePerHalf;
                float depthTolerance = max(0.045, depth * 0.0015);
                float total = 0.0;
                vec4 sum = vec4(0.0);
                for (int tap = 0; tap < 4; ++tap) {
                    ivec2 delta = ivec2(tap & 1, tap >> 1);
                    ivec2 pixel = clamp(first + delta, ivec2(0), extent - 1);
                    vec4 receiver = texelFetch(metallumReflectionDepth, pixel, 0);
                    if (((uint(receiver.w) >> 5u) & 7u) != 1u) continue;
                    vec3 receiverNormal = metallumUnpackReceiverNormal(receiver.xy);
                    // The animated normal is a soft guide. Hard tap changes
                    // as a wave moves cause visible bands at grazing angles.
                    float normalWeight = smoothstep(0.35, 0.72, dot(receiverNormal, flatNormal))
                            * mix(0.5, 1.0, smoothstep(0.45, 0.94, dot(receiverNormal, waveNormal)));
                    float inverseDepth = 1.0 / depth + dot(inverseDepthSlope, vec2(pixel) - halfPixel);
                    if (inverseDepth <= 0.0) continue;
                    float depthWeight = 1.0 - smoothstep(depthTolerance, depthTolerance * 2.0,
                            abs(receiver.z - 1.0 / inverseDepth));
                    vec2 weights = mix(1.0 - fraction, fraction, vec2(delta));
                    float surfaceWeight = normalWeight * depthWeight;
                    float weight = weights.x * weights.y * surfaceWeight;
                    vec4 hit = texelFetch(metallumPlanarReflection, pixel, 0);
                    if (hit.a < 0.0) continue;
                    float coverage = hit.a;
                    vec4 premultiplied = vec4(hit.rgb, 1.0) * coverage;
                    sum += premultiplied * weight;
                    total += weight;
                }
                if (sum.a <= 0.0001 || total <= 0.0001) return vec4(0.0);
                return vec4(sum.rgb / sum.a, clamp(sum.a / total, 0.0, 1.0));
            }
            """;
}
