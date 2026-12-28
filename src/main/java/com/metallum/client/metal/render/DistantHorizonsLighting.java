package com.metallum.client.metal.render;

import java.util.regex.Pattern;

/** Lighting for DH's attribute and decoded-quad Blaze3D layouts. */
final class DistantHorizonsLighting {
    static final int SLOT = 30;
    static final int HEIGHT_SLOT = 29;
    static final int SHADOW_SLOT = 15;
    static final int CLOUD_SLOT = 14;
    private static final Pattern PROJECTION = Pattern.compile(
            "out\\.gl_Position = ([A-Za-z_][A-Za-z_0-9]*)\\.uCombinedMatrix \\* float4\\(out\\.vertexWorldPos, 1\\.0\\);");
    private static final Pattern LIGHTMAP_SAMPLE = Pattern.compile(
            "out\\.vertexColor = float4\\(uLightMap\\.sample\\(([A-Za-z_][A-Za-z_0-9]*),");
    private static final String INPUT = " in [[stage_in]]";
    private static final String MULTIPLY = "out.vertexColor *= in.vColor;";
    private static final String ARGUMENT = ", constant float4* maclumaLodFaces [[buffer(" + SLOT + ")]], "
            + "const device ushort* lodHeights [[buffer(" + HEIGHT_SLOT + ")]], "
            + "texture2d<float> lodClouds [[texture(" + CLOUD_SLOT + ")]], "
            + "depth2d<float> lodSun [[texture(" + SHADOW_SLOT + ")]]";
    // LodQuadBuilder writes sky in bits 0..3 and block in bits 4..7.
    // DH's shader names the lightmap coordinates in the opposite order.
    // Face gains already include the display-independent sun, sky and ambient response.
    // Blend before the biome/material tint. In caves and near emitters DH's lightmap wins.
    private static final String LIGHT = """
            uint faceIndex = min(out.vNormalIndex, 5u);
            float4 lodFace = maclumaLodFaces[faceIndex];
            if (lodFace.w >= 0.0f) {
            float sky = float(in.vPositionAndMeta.w & 15u) * (1.0f / 15.0f);
            float block = float((in.vPositionAndMeta.w >> 4u) & 15u) * (1.0f / 15.0f);
            float exposure = smoothstep(0.06f, 0.58f, sky);
            float localLight = smoothstep(0.12f, 0.88f, block);
            float amount = lodFace.w * exposure * (1.0f - localLight);
            float skylightFactor = sqrt(mix(0.08f, 1.0f, sky));
            float3 diffuse = lodFace.rgb * skylightFactor;
            float waterWeight = 0.0f;
            float waterDarkness = 0.0f;
            float3 waterLight = float3(0.0f);
            float4 tintColor = in.vColor;
            float opacity = in.vColor.a;
            // EDhApiBlockMaterial.WATER. Restore the biome tint after lighting.
            if (in.materialNormalTile.x == 12u && in.vColor.a > 0.0f) {
                float thickness = 0.0f;
                float columnWeight = 0.0f;
                // Adjacent water quads must sample the same biome tint at a shared
                // corner, including when DH meshed them on separate workers.
                if (faceIndex == 1u && maclumaLodFaces[30].x > 0.0f) {
                    int2 origin = int2(maclumaLodFaces[20].xy);
                    float2 p = vPosition.xz + float2(relOffset.xz + SHARED.uCorseCameraPos.xz - origin);
                    float margin = min(min(p.x, p.y), 1024.0f - max(p.x, p.y));
                    if (margin >= 8.0f) {
                        float2 grid = p / 8.0f - 0.5f;
                        float2 f = fract(grid);
                        float4 sum = float4(0);
                        float total = 0.0f;
                        for (uint j = 0; j < 4u; ++j) {
                            uint2 corner = uint2(j & 1u, j >> 1u);
                            uint2 cell = (uint2(grid) + corner + uint2(origin >> 3)) & 127u;
                            uint page = (cell.y >> 3u) * 16u + (cell.x >> 3u);
                            uint sampleIndex = page * 64u + (cell.y & 7u) * 8u + (cell.x & 7u);
                            uint index = uint(maclumaLodFaces[30].x) + sampleIndex * 6u;
                            if (abs(float(lodHeights[index]) - 8192.0f - vertexYPos) >= 1.0f) continue;
                            float2 w = select(1.0f - f, f, corner != 0u);
                            float weight = w.x * w.y;
                            sum += weight * float4(lodHeights[index + 2], lodHeights[index + 3],
                                    lodHeights[index + 4], lodHeights[index + 5]);
                            total += weight * float(lodHeights[index + 1]);
                        }
                        if (total > 0.0f) {
                            columnWeight = smoothstep(8.0f, 48.0f, margin);
                            tintColor.rgb = mix(tintColor.rgb, sum.rgb / (255.0f * total), columnWeight);
                            thickness = sum.w / total;
                        }
                    }
                }
                float3 eye = out.vertexWorldPos;
                float distance2 = dot(eye, eye);
                float invRange = rsqrt(max(distance2, 1.0f));
                float grazing = 1.0f - saturate(abs(eye.y) * invRange);
                float optical = amount * (0.38f + 0.27f * grazing);
                if (faceIndex == 1u && eye.y < 0.0f && maclumaLodFaces[30].y > 0.0f) {
                    // DH water owns opacity here.
                    if (thickness > 0.0f) {
                        float path = min(28.0f, thickness / max(1.0f - grazing, 0.001f));
                        optical = mix(optical, amount * (1.0f - exp(-path * maclumaLodFaces[30].y)), columnWeight);
                    }
                    // Absorbed background light must not reappear as extra biome
                    // radiance. Scale the encoded tint before adding the sky.
                    tintColor.rgb *= sqrt(1.0f - maclumaLodFaces[30].z * optical);
                }
                waterDarkness = maclumaLodFaces[20].z * amount;
                opacity = mix(opacity, 1.0f, mix(optical, 1.0f, 0.75f * waterDarkness));
                float day = smoothstep(0.38f, 0.77f, maclumaLodFaces[1].g);
                float3 absorption = mix(float3(0.36f, 0.55f, 0.69f), float3(0.50f, 0.74f, 0.77f), day);
                diffuse = mix(diffuse, maclumaLodFaces[1].rgb, 0.4f) * absorption;
                if (faceIndex == 1u && (maclumaLodFaces[17].w > 0.0f || maclumaLodFaces[18].w != 0.0f)) {
                    float g2 = grazing * grazing;
                    float4 horizon = maclumaLodFaces[18];
                    // Project into the horizontal plane, as in terrainWaterSkyGradient.
                    float alignment = eye.x * rsqrt(max(dot(eye.xz, eye.xz), max(distance2 * 0.01f, 0.0001f))) * sign(horizon.w);
                    float facing = smoothstep(-0.42f, 0.94f, alignment);
                    float tint = abs(horizon.w) * smoothstep(0.45f, 0.975f, grazing) * mix(0.08f, 1.0f, facing);
                    float fresnel = maclumaLodFaces[17].w * (0.0204f + 0.9796f * g2 * g2 * grazing);
                    float haze = tint * (0.24f + 0.30f * smoothstep(0.78f, 1.0f, alignment))
                        * smoothstep(96.0f * 96.0f, 380.0f * 380.0f, distance2);
                    float3 reflectedSky = mix(maclumaLodFaces[17].rgb, horizon.rgb, tint);
                    float openSky = amount * smoothstep(0.20f, 0.85f, sky);
                    waterLight = openSky * mix(fresnel * reflectedSky, horizon.rgb, haze);
                    waterWeight = openSky * mix(fresnel * maclumaLodFaces[20].w, 1.0f, haze);
                }
            } else {
                amount *= saturate(in.vColor.a);
                float4 range = maclumaLodFaces[16];
                float4 shade = maclumaLodFaces[6u + faceIndex];
                // Match terrainCloudTransmittance using the unwarped world vertex.
                // This texture already integrates cloud opacity and thickness.
                float4 clouds = maclumaLodFaces[25];
                if (clouds.w > 0.0f && amount * shade.w > 0.001f && vertexYPos < clouds.y) {
                    float target = vertexYPos < clouds.x ? clouds.z : clouds.y;
                    float2 xz = vPosition.xz + float2(relOffset.xz + SHARED.uCorseCameraPos.xz);
                    float2 projectedCloud = xz + (target - vertexYPos) * maclumaLodFaces[27].xy;
                    float4 grid = maclumaLodFaces[26];
                    constexpr sampler periodic(coord::normalized, address::repeat, filter::linear);
                    float transmittance = lodClouds.sample(periodic, (projectedCloud + grid.xy) * grid.zw, level(0.0f)).r;
                    float3 fill = maclumaLodFaces[faceIndex == 1u ? 29u : 28u].rgb;
                    diffuse = mix(diffuse, fill * skylightFactor, (1.0f - transmittance) * clouds.w);
                }
                // Skylight below 15 indicates canopy or terrain cover. Keep the
                // sky fill but attenuate direct light outside the last cascade too.
                float cover = 1.0f - smoothstep(0.74f, 1.0f, sky);
                float shadowWeight = 0.82f * cover;
                if (range.x > 0.0f && amount * shade.w > 0.001f) {
                    float depth = dot(float4(out.vertexWorldPos, 1.0f), float4(SHARED.uCombinedMatrix[0].w,
                            SHARED.uCombinedMatrix[1].w, SHARED.uCombinedMatrix[2].w, SHARED.uCombinedMatrix[3].w));
                    float projected = 0.0f;
                    if (depth > 0.0f && depth < range.x) {
                        constexpr sampler pcf(coord::normalized, address::clamp_to_edge, filter::linear,
                                              compare_func::greater_equal);
                        float4x4 sun = float4x4(maclumaLodFaces[12], maclumaLodFaces[13],
                                              maclumaLodFaces[14], maclumaLodFaces[15]);
                        float3 normal = float3(faceIndex >= 4u, faceIndex < 2u, faceIndex == 2u || faceIndex == 3u);
                        normal *= (faceIndex & 1u) != 0u ? 1.0f : -1.0f;
                        float3 clip = (sun * float4(out.vertexWorldPos + normal * range.w, 1.0f)).xyz;
                        float2 uv = clip.xy * 0.5f + 0.5f;
                        if (all(uv >= 0.0f) && all(uv <= 1.0f) && clip.z > 0.0f && clip.z < 1.0f) {
                            float lit = lodSun.sample_compare(pcf, uv, clip.z + range.z, level(0));
                            float fade = smoothstep(range.y, range.x, depth);
                            projected = (1.0f - lit) * (1.0f - fade);
                        }
                    }
                    // Project the real DH column tops towards the sun, beyond the cascade.
                    // Use the unwarped mesh coordinate so camera jitter cannot move a sample.
                    float4 ray = maclumaLodFaces[19];
                    float dist2 = dot(out.vertexWorldPos.xz, out.vertexWorldPos.xz);
                    if (ray.w > 0.0f && depth > range.y && dist2 < 410.0f * 410.0f) {
                        int2 origin = int2(maclumaLodFaces[20].xy);
                        float2 p = vPosition.xz + float2(relOffset.xz + SHARED.uCorseCameraPos.xz - origin);
                        if (all(p >= 32.0f) && all(p < 992.0f)) {
                            float occ = 0.0f;
                            constexpr float steps[8] = {1.2f, 2.6f, 4.6f, 7.2f, 10.4f, 14.6f, 20.6f, 29.6f};
                            for (uint i = 0; i < 8; ++i) {
                                float t = steps[i];
                                uint2 cell = uint2(int2(p + ray.xy * t) + origin) & 1023u;
                                uint page = (cell.y >> 6u) * 16u + (cell.x >> 6u);
                                uint h = lodHeights[page * 4096u + (cell.y & 63u) * 64u + (cell.x & 63u)];
                                uint casterHeight = (h & 32768u) == 0u ? (h & 16383u) : 0u;
                                float dy = float(casterHeight) - 8192.0f - vertexYPos - t * ray.z;
                                float coverage = smoothstep(0.2f, 1.2f + t * 0.12f, dy);
                                occ = max(occ, coverage * ((h & 16384u) != 0u ? 0.75f : 0.96f));
                            }
                            float weight = smoothstep(range.y, range.x, depth) * ray.w
                                * (1.0f - smoothstep(260.0f * 260.0f, 410.0f * 410.0f, dist2));
                            projected += occ * weight;
                        }
                    }
                    shadowWeight = max(shadowWeight, projected);
                }
                diffuse = mix(diffuse, shade.rgb * skylightFactor, shadowWeight);
                if (in.materialNormalTile.x == 1u) {
                    // Keep the exposed canopy bright and give shaded leaf sides
                    // the contrast of the full-detail cutout mesh.
                    diffuse *= mix(0.74f, 1.0f, shade.w) * mix(0.85f, 1.0f, sky);
                }
            }
            out.vertexColor.rgb = mix(out.vertexColor.rgb, diffuse, amount);
            out.vertexColor *= tintColor;
            out.vertexColor.a = opacity;
            // Match the low-light response of biome water in DH's encoded domain.
            // Keep local sources and the sky reflection out of the body attenuation.
            if (waterDarkness > 0.0f) {
                float3 body = out.vertexColor.rgb;
                float y = dot(body, float3(0.2126f, 0.7152f, 0.0722f));
                out.vertexColor.rgb = mix(body, float3(y), 0.88f * waterDarkness)
                        * sqrt(1.0f - 0.90f * waterDarkness);
            }
            if (waterWeight > 0.0f || any(waterLight > 0.0f)) {
                // DH stores encoded color. Applying Fresnel to sRGB instead of
                // radiance loses most of the sky in the middle of the LOD fade.
                float3 c = max(out.vertexColor.rgb, 0.0f);
                float3 body = select(pow((c + 0.055f) / 1.055f, 2.4f), c / 12.92f, c <= 0.04045f);
                float3 reflected = body * (1.0f - waterWeight) + waterLight;
                out.vertexColor.rgb = select(1.055f * pow(reflected, 1.0f / 2.4f) - 0.055f,
                        12.92f * reflected, reflected <= 0.0031308f);
                out.vertexColor.a = mix(opacity, 1.0f, waterWeight);
            }
            } else {
                float blockUv = (float((in.vPositionAndMeta.w >> 4u) & 15u) + 0.5f) * (1.0f / 16.0f);
                float3 baseEnc = max(uLightMap.sample(LIGHTMAP_SAMPLER, float2(blockUv, 0.5f / 16.0f)).xyz, 0.0f);
                float3 baseLin = select(pow((baseEnc + 0.055f) / 1.055f, 2.4f), baseEnc / 12.92f, baseEnc <= 0.04045f);
                float3 endLin = baseLin + max(lodFace.rgb, 0.0f);
                out.vertexColor.rgb = select(1.055f * pow(endLin, 1.0f / 2.4f) - 0.055f,
                        12.92f * endLin, endLin <= 0.0031308f);
                out.vertexColor *= in.vColor;
                out.vertexColor.a = in.vColor.a;
            }
            """;

    private DistantHorizonsLighting() {}

    // DH 3.5 replaces translucent vertex opacity with atlas alpha. Preserve RGB
    // detail and cutouts, but let the water surface own its transmission.
    private static final String MODEL_UV = "uint vUsesModelUv [[user(locn8)]];";
    private static final String TILE_ALPHA = "out.fragColor.w = tile.w;";
    private static final String TILE_ID = "out.vTextureTileId = vertex0.textureTileId;";
    private static final String WATER_OPTICS = "// DH water owns opacity here.";

    static boolean supportsWaterOpacity(String path, String vertex, String fragment) {
        return "transparent_terrain".equals(path) && isPatched(vertex)
                && vertex.contains(TILE_ID) && vertex.contains(WATER_OPTICS)
                && vertex.contains(MODEL_UV) && fragment.contains(MODEL_UV)
                && !vertex.contains("user(locn9)") && !fragment.contains("user(locn9)")
                && fragment.contains("out.fragColor = in.vertexColor;") && fragment.contains(TILE_ALPHA);
    }

    static String waterVertex(String source) {
        return source.replace(MODEL_UV, MODEL_UV + "\n    uint maclumaWater [[user(locn9)]];")
                .replace(TILE_ID, TILE_ID + "\n    out.maclumaWater = 0u;")
                .replace(WATER_OPTICS, "out.maclumaWater = 1u;");
    }

    static String waterFragment(String source) {
        return source.replace(MODEL_UV, MODEL_UV + "\n    uint maclumaWater [[user(locn9), flat]];")
                .replace(TILE_ALPHA, "if (in.maclumaWater == 0u) " + TILE_ALPHA);
    }

    // DH 3.5 fetches the same light byte, tint, material and face from quad
    // records. Reuse the decoded vertex, never read the records a second time.
    private static final String QUAD_INPUT = "uint gl_VertexIndex [[vertex_id]]";
    private static final String QUAD_MULTIPLY = "out.vertexColor *= vertex0.color;";
    private static final String QUAD_LIGHT = LIGHT.replace("in.vPositionAndMeta.w", "meta")
            .replace("in.vColor", "vertex0.color")
            .replace("in.materialNormalTile.x", "vertex0.material");

    static boolean isPatched(String source) {
        return source.contains(ARGUMENT);
    }

    static String adapt(String namespace, String path, int firstVertexSlot, String source) {
        if (!"distanthorizons".equals(namespace)
                || !("opaque_terrain".equals(path) || "transparent_terrain".equals(path))
                || firstVertexSlot + MetalRenderPass.MAX_VERTEX_BUFFERS > HEIGHT_SLOT
                || isPatched(source)) return source;

        // A new DH mesh ABI or SPIRV-Cross layout can still render with the stock lightmap.
        boolean quad = source.contains(QUAD_INPUT);
        if (quad) {
            if (source.contains(INPUT) || !source.contains("DhVertex vertex0 = dh_decodeVertex(")
                    || !source.contains("float3 vPosition = vertex0.position;")
                    || !source.contains("uint meta = vertex0.meta;")
                    || !source.contains("out.vNormalIndex = vertex0.normalIndex;")
                    || !source.contains("vertex0.material = lastWords.z >> 24u;")) return source;
        } else if (!source.contains("uint meta = in.vPositionAndMeta.w;")
                || !source.contains("out.vNormalIndex = in.materialNormalTile.y;")) return source;
        String argument = quad ? QUAD_INPUT : INPUT;
        String multiply = quad ? QUAD_MULTIPLY : MULTIPLY;
        int input = source.indexOf(argument);
        int color = source.indexOf(multiply);
        var projection = PROJECTION.matcher(source);
        var lightmap = LIGHTMAP_SAMPLE.matcher(source);
        if (input < 0 || color < input || source.lastIndexOf(argument) != input
                || source.lastIndexOf(multiply) != color || source.contains("[[buffer(" + SLOT + ")]]")
                || source.contains("[[buffer(" + HEIGHT_SLOT + ")]]")
                || !source.contains("int3 relOffset = ") || !source.contains(".uCorseCameraPos;")
                || !source.contains("float vertexYPos = vPosition.y + ")
                || source.contains("[[texture(" + SHADOW_SLOT + ")]]")
                || source.contains("[[texture(" + CLOUD_SLOT + ")]]")
                || !projection.find() || projection.start() <= color
                || !lightmap.find() || lightmap.start() >= color
                || !source.contains("float skyLight =") || !source.contains("float blockLight =")
                || !source.contains("out.vertexColor = float4(uLightMap.sample(")
                || !source.contains(".xyz, 1.0);")
                || !source.contains("uIsWhiteWorld")) return source;
        int after = input + argument.length();
        return source.substring(0, after) + ARGUMENT + source.substring(after, color)
                + (quad ? QUAD_LIGHT : LIGHT).replace("SHARED", projection.group(1)).replace("LIGHTMAP_SAMPLER", lightmap.group(1))
                + source.substring(color + multiply.length());
    }
}
