package com.metallum.client.lighting.shader;

import java.util.regex.Pattern;

/** Scene-linear glass composition for the sorted Sodium world-translucent pipeline. */
public final class GlassOpticsShader {
    public static final String DEFINE = "METALLUM_GLASS_OPTICS";
    public static final String TRANSMISSION_OUTPUT = "metallumGlassTransmission";
    public static final int INTERMEDIATE_LOCATION = 2;
    public static final int PYRAMID_SLOT = 25;
    public static final String PYRAMID_TEXTURE = "metallumGlassDepthPyramid";
    private static final String MSL_INTERMEDIATE =
            "float4 " + TRANSMISSION_OUTPUT + " [[color(2)]];";
    private static final String MSL_TRANSMISSION =
            "float4 " + TRANSMISSION_OUTPUT + " [[color(0), index(1)]];";
    private static final String MSL_DESTINATION =
            "float4 metallumGlassDestination [[color(0), raster_order_group(0)]]";
    private static final Pattern FRAGMENT_ENTRY = Pattern.compile("\\bfragment\\s+\\w+\\s+\\w+\\(");

    public enum BlendMode { DEFAULT, DUAL_SOURCE, PROGRAMMABLE }

    private GlassOpticsShader() {}

    public static BlendMode blendMode(String msl) {
        if (msl.contains(MSL_TRANSMISSION)) return BlendMode.DUAL_SOURCE;
        if (msl.contains(MSL_DESTINATION)) return BlendMode.PROGRAMMABLE;
        return BlendMode.DEFAULT;
    }

    public static String bindTransmissionOutput(String msl, boolean auxiliaryTarget) {
        if (!auxiliaryTarget) return replaceOnce(msl, MSL_INTERMEDIATE, MSL_TRANSMISSION);
        // Metal restricts dual-source factors to a single render target. For Terrain's
        // reactive/history MRT, read the tile-local color in raster order and blend in place.
        String patched = replaceOnce(msl, MSL_INTERMEDIATE, "");
        patched = replaceOnce(patched, "fragColor [[color(0)]]",
                "fragColor [[color(0), raster_order_group(0)]]");
        var entry = FRAGMENT_ENTRY.matcher(patched);
        if (!entry.find()) throw new IllegalStateException("Glass MSL fragment entry is missing");
        int at = entry.end();
        String body = patched.substring(at);
        body = replaceOnce(body, "main0_out out = {};", "main0_out out = {};\n    float4 "
                + TRANSMISSION_OUTPUT + " = float4(1.0);");
        if (!body.contains("return out;") || !body.contains("out." + TRANSMISSION_OUTPUT))
            throw new IllegalStateException("Glass MSL fragment output is missing");
        body = body.replace("out." + TRANSMISSION_OUTPUT, TRANSMISSION_OUTPUT)
                .replace("return out;", "out.fragColor += metallumGlassDestination * float4("
                        + TRANSMISSION_OUTPUT + ".rgb, 1.0 - out.fragColor.a);\n    return out;");
        return patched.substring(0, at) + MSL_DESTINATION + ", " + body;
    }

    public static String apply(String source, boolean hybrid) {
        if (hybrid && !source.contains("GL_EXT_samplerless_texture_functions")) {
            source = replaceOnce(source, "#version 430 core",
                    "#version 430 core\n#extension GL_EXT_samplerless_texture_functions : require");
        }
        String reactiveOutput = source.contains("out float metallumL8ReactiveMask;")
                ? "        metallumL8ReactiveMask = 0.86;\n" : "";
        String historyOutput = source.contains("out vec4 " + L6TemporalShaderPatcher.HISTORY_OUTPUT + ";")
                ? "        " + L6TemporalShaderPatcher.HISTORY_OUTPUT + " = vec4(0.0);\n" : "";
        String patched = replaceOnce(source, "void main() {",
                "layout(location = " + INTERMEDIATE_LOCATION + ") out vec4 "
                        + TRANSMISSION_OUTPUT + ";\n"
                        + (hybrid ? HIERARCHICAL_DEPTH : "")
                        + (hybrid ? HELPERS : HELPERS.replace(HIERARCHICAL_PROBE, ""))
                        + "\nvoid main() {");
        // The opaque/cutout, hand, UI and receiver-export programs do not define this route.
        patched = replaceOnce(patched, "    vec3 metallumPreparedAlbedo = max(metallumUnlitBase, vec3(0.0));",
                COMPOSITE + reactiveOutput + historyOutput + """
                            return;
                        }
                        vec3 metallumPreparedAlbedo = max(metallumUnlitBase, vec3(0.0));""");
        int last = patched.lastIndexOf('}');
        if (last < patched.indexOf("void main() {")) {
            throw new IllegalStateException("Sodium glass main boundary changed");
        }
        // Conventional translucency must produce the same source-over coefficients with the
        // dual-source pipeline. Water also keeps its signed refraction contribution.
        return patched.substring(0, last) + """
                    metallumGlassTransmission = vec4(vec3(1.0 - fragColor.a), 0.0);
                    fragColor.rgb *= fragColor.a;
                """ + patched.substring(last);
    }

    private static String replaceOnce(String source, String anchor, String replacement) {
        int start = source.indexOf(anchor);
        if (start < 0 || source.indexOf(anchor, start + anchor.length()) >= 0) {
            throw new IllegalStateException("Glass shader anchor changed: " + anchor);
        }
        return source.substring(0, start) + replacement + source.substring(start + anchor.length());
    }

    private static final String COMPOSITE = """
                uint glassTag = metallumMaterial & 0xffu;
                if ((glassTag == 0x86u || glassTag == 0xc6u || glassTag == 0xe6u)
                        && dot(metallumDirectNormal, metallumDirectNormal) > 0.5) {
                    metallumShadeGlass(metallumLightingPosition, metallumDirectNormal,
                            metallumUnlitBase, color, metallumSkyVisibility, glassTag,
                            v_FragDistance, metallumMaterialDecodeColor(u_FogColor),
                            u_EnvironmentFog, u_RenderFog, fadeFactor,
                            fragColor, metallumGlassTransmission);
            """;

    private static final String HIERARCHICAL_DEPTH = """
            layout(binding = 25) uniform texture2D metallumGlassDepthPyramid;
            """;

    private static final String HIERARCHICAL_PROBE = """
                    // A ray in front of this cell is also in front of every full-resolution
                    // depth sample in it. Refine the shortlisted intersection at full resolution.
                    ivec2 pyramidExtent = textureSize(metallumGlassDepthPyramid, 0);
                    if (all(equal(pyramidExtent, (extent + 1) / 2))) {
                        float nearest = texelFetch(metallumGlassDepthPyramid,
                                ivec2(uv * vec2(pyramidExtent)), 0).r;
                        if (nearest > 0.0 && clip.z / clip.w > nearest) {
                            previousGap = metallumWaterSceneDistanceV1(nearest) + probe.z;
                            previousDistance = distance;
                            haveFront = previousGap > 0.0;
                            distance *= 1.85;
                            continue;
                        }
                    }
            """;

    private static final String HELPERS = """
            vec3 metallumGlassNormal(vec3 position, vec3 flatNormal, float frame) {
                mat3 worldFromView = mat3(metallumVoxelShadow.worldFromView);
                vec3 worldNormal = worldFromView * flatNormal;
                vec3 block = fract(worldFromView * position
                        + metallumVoxelShadow.cameraFractionAndMinTrans.xyz);
                vec3 tangent = 1.0 - step(vec3(0.5), abs(worldNormal));
                vec3 distanceToEdge = min(block, 1.0 - block);
                vec3 bevel = (2.0 * step(vec3(0.5), block) - 1.0) * tangent
                        * (1.0 - smoothstep(vec3(0.0), vec3(0.065), distanceToEdge));
                return normalize(flatNormal + transpose(worldFromView) * bevel * (0.12 * frame));
            }

            // Signed offset of the opaque backdrop; fixed-function blending keeps all previously
            // drawn translucent layers in the undisplaced, multiplicatively filtered destination.
            vec3 metallumGlassRefraction(vec3 position, vec3 flatNormal,
                    vec3 glassNormal, float grazing, ivec2 extent) {
                if (extent.x <= 1 || extent.y <= 1 || -position.z <= 0.05
                        || (metallumEnvironment.contract.w & 8u) == 0u) return vec3(0.0);
                ivec2 base = ivec2(gl_FragCoord.xy);
                vec2 deflection = (flatNormal.xy * (1.05 * grazing)
                        + (glassNormal.xy - flatNormal.xy) * 5.0);
                float amplitude = max(abs(deflection.x), abs(deflection.y));
                if (amplitude < 0.06) return vec3(0.0);
                // One background texel avoids a bilinear footprint over foreground geometry.
                ivec2 offset = ivec2(round(deflection / max(amplitude, 0.76)
                        * (amplitude > 1.35 ? 2.0 : 1.0)));
                if (all(equal(offset, ivec2(0)))) return vec3(0.0);
                ivec2 target = base + offset;
                if (any(lessThan(target, ivec2(0))) || any(greaterThanEqual(target, extent)))
                    return vec3(0.0);
                float depth = -position.z;
                vec2 projectionScale = vec2(metallumLighting.projection[0][0],
                        metallumLighting.projection[1][1]);
                vec3 ray = vec3(position.xy / depth
                        + vec2(offset) * 2.0 / (vec2(extent) * projectionScale), -1.0);
                float denominator = dot(ray, flatNormal);
                if (abs(denominator) < 0.00001) return vec3(0.0);
                float plane = dot(flatNormal, position) / denominator;
                float behind = metallumWaterSceneDistanceV1(
                        texelFetch(metallumWaterSceneDepthV1, target, 0).r);
                float originalDepth = metallumWaterSceneDistanceV1(
                        texelFetch(metallumWaterSceneDepthV1, base, 0).r);
                if (plane <= 0.05 || behind <= plane + 0.035 || originalDepth <= depth + 0.035)
                    return vec3(0.0);
                vec3 delta = texelFetch(metallumWaterSceneColorV1, target, 0).rgb
                        - texelFetch(metallumWaterSceneColorV1, base, 0).rgb;
                // The destination can have been attenuated by intervening translucent layers.
                // Keep a small, bounded correction so those layers stay visible.
                return clamp(delta, vec3(-0.12), vec3(0.12))
                        * (0.24 * min(amplitude, 1.0) * smoothstep(0.035, 0.25, behind - plane));
            }

            vec4 metallumGlassScreenReflection(vec3 position, vec3 direction, ivec2 extent) {
                if (extent.x <= 1 || extent.y <= 1) return vec4(0.0);
                mat4 projection = metallumLighting.projection;
                vec4 projected = projection * vec4(position, 1.0);
                if (projected.w <= 0.05) return vec4(0.0);
                vec2 originUv = gl_FragCoord.xy / vec2(extent);
                vec2 correction = originUv - (projected.xy / projected.w * 0.5 + 0.5);
                if (any(greaterThan(abs(correction), vec2(0.10)))) return vec4(0.0);
                float previousGap = 0.0;
                float previousDistance = 0.0;
                bool haveFront = false;
                float distance = 0.16;
                for (int tap = 0; tap < 7; ++tap) {
                    vec3 probe = position + direction * distance;
                    vec4 clip = projection * vec4(probe, 1.0);
                    if (clip.w <= 0.05) break;
                    vec2 uv = clip.xy / clip.w * 0.5 + 0.5 + correction;
                    vec2 border = min(uv, 1.0 - uv);
                    float confidence = smoothstep(0.002, 0.045, min(border.x, border.y));
                    if (confidence <= 0.0) break;
            """ + HIERARCHICAL_PROBE + """
                    float scene = metallumWaterSceneDistanceV1(
                            textureLod(metallumWaterSceneDepthV1, uv, 0.0).r);
                    float gap = scene + probe.z;
                    if (scene > 0.0 && gap > 0.0) {
                        previousGap = gap;
                        previousDistance = distance;
                        haveFront = true;
                    } else if (scene > 0.0 && haveFront) {
                        float t = mix(previousDistance, distance, previousGap / max(previousGap - gap, 0.0001));
                        vec3 hit = position + direction * t;
                        vec4 hitClip = projection * vec4(hit, 1.0);
                        vec2 hitUv = hitClip.xy / hitClip.w * 0.5 + 0.5 + correction;
                        float hitDepth = metallumWaterSceneDistanceV1(
                                textureLod(metallumWaterSceneDepthV1, hitUv, 0.0).r);
                        float tolerance = 0.14 + t * 0.048;
                        float match = 1.0 - smoothstep(tolerance, tolerance * 2.0, abs(hitDepth + hit.z));
                        if (hitDepth > 0.0 && match > 0.0) {
                            vec3 radiance = textureLod(metallumWaterSceneColorV1, hitUv, 0.0).rgb;
                            return vec4(radiance, confidence * match);
                        }
                        break;
                    } else {
                        haveFront = false;
                    }
                    distance *= 1.85;
                }
                return vec4(0.0);
            }

            void metallumShadeGlass(vec3 position, vec3 flatNormal, vec3 atlas,
                    vec4 litTexture, float skyVisibility, uint kind, vec2 fogDistance,
                    vec4 fogColor, vec2 environmentFog, vec2 renderFog, float fade,
                    out vec4 reflection, out vec4 transmission) {
                float textureAlpha = clamp(litTexture.a, 0.0, 1.0);
                // Vanilla stained glass uses alpha 0.40 for the pane and about 0.63 for
                // its frame. Clear panes and resource packs can still use fully opaque strokes.
                float frame = kind == 0xc6u ? smoothstep(0.45, 0.64, textureAlpha)
                        : kind == 0xe6u ? smoothstep(0.53, 0.80, textureAlpha)
                                       : smoothstep(0.22, 0.96, textureAlpha);
                vec3 normal = metallumGlassNormal(position, flatNormal, frame);
                vec3 viewDirection = metallumSafeNormalV1(-position);
                float noV = clamp(dot(normal, viewDirection), 0.0, 1.0);
                float grazing = 1.0 - noV;
                float grazing2 = grazing * grazing;
                float fresnel = 0.04 + 0.96 * grazing2 * grazing2 * grazing;
                float path = 1.0 + 0.46 * grazing2;
                vec3 base = vec3(0.994);
                if (kind == 0xc6u) {
                    // Keep light colours luminous and dark dyes dense, using the authored atlas
                    // in linear space. Alpha is reserved for texture strokes and frame coverage.
                    base = 0.14 + 0.81 * sqrt(clamp(atlas, vec3(0.0), vec3(1.0)));
                } else if (kind == 0xe6u) {
                    base = 0.10 + 0.13 * sqrt(clamp(atlas, vec3(0.0), vec3(1.0)));
                }
                vec3 tintTransmission = pow(base, vec3(path));
                float frameOpacity = frame * (kind == 0x86u ? 0.58 : 0.19);
                float roughness = mix(0.085, 0.245, frame);
                vec3 reflectedDirection = reflect(-viewDirection, normal);
                vec3 environment = metallumEnvironmentLookupV1(reflectedDirection, normal, roughness)
                        * smoothstep(0.04, 0.92, skyVisibility);
                ivec2 extent = textureSize(metallumWaterSceneColorV1, 0);
                vec4 screen = vec4(0.0);
                if (noV < 0.72) {
                    screen = metallumGlassScreenReflection(position, reflectedDirection, extent);
                    screen.a *= (1.0 - smoothstep(0.58, 0.72, noV)) * (1.0 - 0.55 * frame);
                }
                MetallumSurfaceMaterialV1 material;
                material.kind = METALLUM_SURFACE_GLASS_V1;
                material.roughness = roughness;
                material.dielectricF0 = 0.04;
                material.metalness = 0.0;
                material.wetness = 0.0;
                material.specularScale = 3.25;
                vec3 lamps = metallumEvaluateClusteredMaterialSpecularV1(
                        position, normal, vec3(1.0), material);
                vec3 frameColor = max(litTexture.rgb,
                        atlas * mix(0.07, 0.46, clamp(skyVisibility, 0.0, 1.0)));
                vec3 surface = mix(environment, screen.rgb, screen.a) * fresnel
                        + lamps * mix(1.0, 0.76, clamp(screen.a, 0.0, 1.0))
                        + frameColor * frameOpacity;
                vec3 through = tintTransmission * ((1.0 - fresnel) * (1.0 - frameOpacity));
                vec3 fogKeep = _linearFog(vec4(1.0), fogDistance, vec4(0.0, 0.0, 0.0, fogColor.a),
                        environmentFog, renderFog, fade).rgb;
                // Fade the glass effect back into the already-fogged destination; the surface
                // lighting contribution traverses the same amount of fog as the pane.
                vec3 visible = clamp(fogKeep, vec3(0.0), vec3(1.0));
                vec3 refraction = metallumGlassRefraction(position, flatNormal, normal, grazing, extent);
                reflection = vec4(surface * visible + refraction * through * visible,
                        clamp(1.0 - dot(through, vec3(0.2126, 0.7152, 0.0722)), 0.0, 1.0));
                transmission = vec4(mix(vec3(1.0), through, visible), 0.0);
            }
            """;
}
