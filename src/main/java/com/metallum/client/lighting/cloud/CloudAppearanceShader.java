package com.metallum.client.lighting.cloud;

import com.metallum.client.renderer.style.CloudStyleProfile;

import java.util.Locale;

/** Shapes and lights the vanilla cloud cells in the main and mirrored scene. */
public final class CloudAppearanceShader {
    public static final int SKY_BUFFER_SLOT = 26;
    public static final int CONTACT_DEPTH_SLOT = 7;
    public static final String CONTACT_DEPTH_TEXTURE = "metallumCloudTerrainDepth";
    public static final String EDGE_VARYING = "metallumCloudRimRadiance";
    private static final String COLOR =
            "vertexColor = (useTopColor ? faceColors[1] : faceColors[direction]) * metallumMaterialDecodeColor(CloudColor);";
    private static final String POSITION =
            "vec3 pos = (faceVertex * CellSize) + (vec3(cellX, 0, cellZ) * CellSize) + CloudOffset;";
    private static final String FINAL_COLOR = "fragColor = color;";
    public static final float OVERCAST_CUTOFF = 0.975f;

    private CloudAppearanceShader() {
    }

    public static boolean isSkyShader(String path) {
        return "core/rendertype_clouds".equals(path) || "core/clouds".equals(path);
    }

    /** Three unsigned bytes in the environment cloud contract, shared with reflected water. */
    public static int pack(CloudStyleProfile profile) {
        return Math.round(255.0f * profile.thickness())
                | Math.round(255.0f * profile.softness()) << 8
                | Math.round(255.0f * profile.rim()) << 16;
    }

    public static String styleVisibleClouds(String source) {
        int main = source.indexOf("void main()");
        String index = "int index = (gl_VertexID / 4) * 3;";
        if (main < 0 || !source.contains(COLOR) || !source.contains(POSITION)) {
            return null;
        }
        String uniforms = String.format(Locale.ROOT, """
                layout(std430, binding = %d) readonly buffer MetallumCloudSkyAppearance {
                    vec4 lightAndThickness;
                    vec4 controls;
                    vec4 rimRadiance;
                    vec4 faceRadiance[6];
                } metallumCloudSky;
                const float metallumCloudOvercastCutoff = %s;

                """, SKY_BUFFER_SLOT, Float.toString(OVERCAST_CUTOFF));
        if (!source.contains(index)) {
            if (!source.contains("int index = (gl_VertexIndex / 4) * 3;")) {
                return null;
            }
            // RenderPearl prepares its shared three-byte mesh for several OIT phases.
            // Preserve that format and apply the scene palette to the faces it supplies.
            return insertVertexShader(source, main, uniforms).replace(COLOR, COLOR + """

                        if (metallumCloudSky.controls.w > 0.0) {
                            vec3 body = metallumCloudSky.faceRadiance[direction].rgb;
                            vertexColor.rgb = mix(vertexColor.rgb, body, metallumCloudSky.controls.z);
                            if (!isInsideFace && metallumCloudSky.controls.y < metallumCloudOvercastCutoff) {
                                vec3 toCloud = pos * inversesqrt(max(dot(pos, pos), 0.001));
                                float alignment = dot(toCloud, metallumCloudSky.lightAndThickness.xyz);
                                float scatter = smoothstep(0.91, 0.9992, alignment);
                                float rim = smoothstep(0.964, 0.9995, alignment);
                                vertexColor.rgb += metallumCloudSky.rimRadiance.rgb
                                        * (scatter * scatter * 0.42 + (direction >= 2 ? rim * rim * faceVertex.y : 0.0));
                            }
                        }
                    """);
        }
        String declarations = uniforms + """
                out vec3 metallumCloudLocal;
                out vec4 metallumCloudRimRadiance;
                flat out vec4 metallumCloudFace;
                out vec2 metallumCloudLightAxis;

                const float metallumCloudDepths[3] = float[3](1.5, 8.5, %s);

                """.formatted(Float.toString(CloudSlabMesh.MAX_EXTENSION));
        String position = """
                    int appearance = texelFetch(CloudFaces, index + 3).r & 255;
                    int depth = (appearance >> 4) & 3;
                    bool stepFace = (dirAndFlags & 8) != 0;
                    vec3 pos = (faceVertex * CellSize) + (vec3(cellX, 0, cellZ) * CellSize) + CloudOffset;
                    float thickness = metallumCloudSky.lightAndThickness.w;
                    if (!useTopColor) {
                        float lower = -thickness * metallumCloudDepths[depth];
                        float upper = stepFace ? -thickness * metallumCloudDepths[appearance >> 6] : CellSize.y;
                        pos.y = CloudOffset.y + mix(lower, upper, faceVertex.y);
                    }
                """;
        String lighting = """

                    metallumCloudLocal = faceVertex;
                    metallumCloudRimRadiance = vec4(0.0);
                    int lightFlags = (appearance & 15) | ((stepFace || isInsideFace) ? 16 : 0) | (depth << 5);
                    metallumCloudFace = vec4(float(lightFlags), float(direction), metallumCloudSky.controls.x,
                            metallumCloudSky.controls.w + metallumCloudSky.controls.y);
                    metallumCloudLightAxis = vec2(0.0);
                    if (metallumCloudSky.controls.w > 0.0) {
                        int face = useTopColor && pos.y < 0.0 ? 1 : direction;
                        float wet = metallumCloudSky.controls.y;
                        vec3 body = metallumCloudSky.faceRadiance[face].rgb;
                        if (stepFace) {
                            // Interior risers receive bounced sky light and a smaller share of direct light.
                            body = mix(metallumCloudSky.faceRadiance[0].rgb, body, 0.25) * 0.88;
                        }
                        float shade = float(depth) * mix(0.035, 0.11, wet);
                        body *= 1.0 - shade * (0.66 + thickness) * (1.0 - 0.34 * metallumCloudSky.controls.x);
                        vertexColor.rgb = mix(vertexColor.rgb, body, metallumCloudSky.controls.z);
                        vertexColor.a = 1.0;
                        if (!isInsideFace && wet < metallumCloudOvercastCutoff) {
                            vec3 light = metallumCloudSky.lightAndThickness.xyz;
                            vec3 toCloud = pos * inversesqrt(max(dot(pos, pos), 0.001));
                            // Shared vertices carry the same angular field across coplanar cell boundaries.
                            metallumCloudRimRadiance = vec4(metallumCloudSky.rimRadiance.rgb, dot(toCloud, light));
                            if (!stepFace) {
                                vec2 acrossCell = light.xz - toCloud.xz * max(light.y, 0.0) / max(abs(toCloud.y), 0.20);
                                metallumCloudLightAxis = acrossCell * inversesqrt(max(dot(acrossCell, acrossCell), 0.013));
                            }
                        }
                    }
                """;
        return insertVertexShader(source, main, declarations)
                .replace(index, index.replace("* 3", "* " + CloudSlabMesh.FACE_BYTES))
                .replace(POSITION, position)
                .replace(COLOR, COLOR + lighting);
    }

    private static String insertVertexShader(String source, int main, String declarations) {
        return (source.substring(0, main) + declarations + source.substring(main))
                .replaceFirst("(?m)^#version [^\\r\\n]+", "#version 430 core");
    }

    public static String styleVisibleCloudFragments(String source) {
        int main = source.indexOf("void main()");
        String fog = "color.a *= 1.0f - linear_fog_value(vertexDistance, 0, FogCloudsEnd);";
        if (main < 0 || !source.contains(fog) || !source.contains(FINAL_COLOR)) {
            return null;
        }
        String shading = """
                    if (metallumCloudFace.w > 0.0) {
                        int lightFlags = int(metallumCloudFace.x);
                        int exposed = lightFlags & 15;
                        bool internal = (lightFlags & 16) != 0;
                        float depth = float(lightFlags >> 5);
                        int face = int(metallumCloudFace.y);
                        float softness = metallumCloudFace.z;
                        float wet = metallumCloudFace.w - 1.0;
                        float horizonFade = 1.0 - smoothstep(
                                mix(0.29, 0.19, wet), 0.81, vertexDistance / max(FogCloudsEnd, 1.0));
                        float nearFade = smoothstep(0.0, 3.5, vertexDistance);
                        ivec2 depthExtent = textureSize(metallumCloudTerrainDepth, 0);
                        if (depthExtent.x > 1 && depthExtent.y > 1 && vertexDistance < 240.0) {
                            ivec2 depthPixel = clamp(ivec2(gl_FragCoord.xy), ivec2(0), depthExtent - 1);
                            float terrainDepth = texelFetch(metallumCloudTerrainDepth, depthPixel, 0).r;
                            if (terrainDepth > 0.0) {
                                // Perspective reverse-Z gives the approximate distance between the two surfaces
                                // along this pixel ray without reconstructing an additional world position.
                                float gap = vertexDistance * (gl_FragCoord.z - terrainDepth) / terrainDepth;
                                nearFade *= smoothstep(0.25, 3.75, gap);
                            }
                        }
                        if (wet < metallumCloudOvercastCutoff) {
                            float litEdge = 0.0;
                            if (!internal && exposed > 0 && face < 2) {
                                vec2 cell = metallumCloudLocal.xz;
                                vec4 fromEdge = vec4(cell.y, 1.0 - cell.y, cell.x, 1.0 - cell.x);
                                vec4 mask = vec4((ivec4(exposed) >> ivec4(0, 1, 2, 3)) & 1);
                                vec4 edges = mask * (1.0 - smoothstep(vec4(0.015),
                                        vec4(mix(0.060, 0.20, softness)), fromEdge));
                                vec2 axis = metallumCloudLightAxis;
                                vec4 edgeLight = edges * clamp(0.60 + vec4(-axis.y, axis.y, -axis.x, axis.x) * 0.54, 0.18, 1.0);
                                litEdge = max(max(edgeLight.x, edgeLight.y), max(edgeLight.z, edgeLight.w));
                            } else if (!internal && face >= 2) {
                                float y = metallumCloudLocal.y;
                                litEdge = max(smoothstep(mix(0.72, 0.42, softness), 1.0, y),
                                        (1.0 - smoothstep(0.0, mix(0.12, 0.25, softness), y)) * 0.62);
                            }
                            float alignment = metallumCloudRimRadiance.w;
                            float halo = smoothstep(0.91, 0.9992, alignment);
                            float forward = smoothstep(0.964, 0.9995, alignment);
                            // The broad lobe adds radiance to the opaque body. Thickness classes
                            // affect light transport without opening seams in the alpha coverage.
                            float throughBody = (0.72 - 0.255 * depth) * (0.67 + 0.33 * softness);
                            float scattering = halo * halo * (throughBody + 0.22 * litEdge);
                            float rim = forward * forward * litEdge;
                            color.rgb += metallumCloudRimRadiance.rgb * ((scattering + rim) * horizonFade);
                        }
                        color.a *= horizonFade * nearFade;
                    } else {
                        color.a *= 1.0f - linear_fog_value(vertexDistance, 0, FogCloudsEnd);
                    }
                """;
        return (source.substring(0, main) + String.format(Locale.ROOT, """
                in vec3 metallumCloudLocal;
                in vec4 metallumCloudRimRadiance;
                flat in vec4 metallumCloudFace;
                in vec2 metallumCloudLightAxis;
                layout(binding = %d) uniform sampler2D %s;
                const float metallumCloudOvercastCutoff = %s;

                """, CONTACT_DEPTH_SLOT, CONTACT_DEPTH_TEXTURE, Float.toString(OVERCAST_CUTOFF)) + source.substring(main))
                .replaceFirst("(?m)^#version [^\\r\\n]+", "#version 430 core")
                .replace(fog, shading);
    }
}
