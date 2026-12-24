package com.metallum.client.hdr;

/**
 * Color contract for DH's Blaze3D renderer. Internal LOD targets stay in DH's
 * encoded domain (including TAA, fog, coverage and depth). Only decode the DH
 * input when it meets the linear world, never an already composed world copy.
 * No runtime references to classes from the optional mod.
 */
public final class DistantHorizonsShaders {
    static final String NAMESPACE = "distanthorizons";
    private static final String COMPOSITE = "composite/blaze/frag";
    private static final String FADE = "fade/blaze/vanilla_fade";
    private static final String COPY = "copy/blaze/frag";
    private static final String COLOR_SAMPLE = "texture(uDhColorTexture, texCoord)";
    private static final String MARKER = "maclumaLodLinear";

    private DistantHorizonsShaders() {}

    public static boolean isCopy(String namespace, String pipeline) {
        return NAMESPACE.equals(namespace) && "copy".equals(pipeline);
    }

    static boolean scenePass(String pipeline, String vertex, String fragment) {
        return switch (pipeline) {
            case "mc_composite_reverse_z", "mc_composite_forward_z" ->
                    "composite/blaze/vert".equals(vertex) && COMPOSITE.equals(fragment);
            case "vanilla_fade" -> "fade/blaze/vert".equals(vertex) && FADE.equals(fragment);
            case "copy" -> "copy/blaze/vert".equals(vertex) && COPY.equals(fragment);
            default -> false;
        };
    }

    static String linearFragment(String path, String source) {
        if (COPY.equals(path)) return source;
        if (!COMPOSITE.equals(path) && !FADE.equals(path)) return null;
        if (source.contains(MARKER)) return source;
        int sample = source.indexOf(COLOR_SAMPLE);
        int main = source.indexOf("void main(");
        if (main < 0 || sample < main || source.lastIndexOf(COLOR_SAMPLE) != sample) return null;
        String adapted = FADE.equals(path) ? adaptFade(source, main) : null;
        if (adapted == null) {
            adapted = source.substring(main, sample) + MARKER + "(" + COLOR_SAMPLE + ")"
                    + source.substring(sample + COLOR_SAMPLE.length());
        }
        return source.substring(0, main) + """
                vec4 maclumaLodLinear(vec4 encoded) {
                    vec3 c = max(encoded.rgb, vec3(0.0));
                    vec3 linear = mix(pow((c + 0.055) / 1.055, vec3(2.4)), c / 12.92,
                                      lessThanEqual(c, vec3(0.04045)));
                    return vec4(linear, encoded.a);
                }
                """ + adapted;
    }

    // Double-pass fade runs over the entire surface. Keep DH's own depth
    // convention and cloud mask. Only fetch/decode LOD color inside the
    // overlap or in LOD-only mode, with explicit LOD for divergent branches.
    private static String adaptFade(String source, int main) {
        String mix = "fragColor = mix(combinedMcDhColor, dhColor, fadeStep);";
        int load = source.indexOf("vec4 dhColor = " + COLOR_SAMPLE + ";", main);
        int depth = source.indexOf("float mcFragmentDepth = texture(uMcDepthTexture, texCoord).r;", load);
        int ramp = source.indexOf("float fadeStep = smoothstep(uStartFadeBlockDistance, uEndFadeBlockDistance, mcFragmentDistance);", depth);
        int blend = source.indexOf(mix, ramp);
        if (load < main || depth < load || ramp < depth || blend < ramp
                || source.substring(depth, ramp).contains("dhColor")
                || source.substring(ramp, blend).contains("dhColor")
                || !source.substring(load, depth).contains("if (uOnlyRenderLods)")
                || !source.substring(load, depth).contains("dhColor = combinedMcDhColor;")
                || !source.substring(depth, ramp).contains("dhVertexWorldPos.y > uMaxLevelHeight")
                || source.substring(blend + mix.length()).contains("dhColor")) return null;
        // The sky and already composited LODs have no MC depth. Return the
        // same unmodified RGB and zero alpha before reading DH depth or
        // unprojecting it for the cloud test. Use explicit LOD after the branch.
        String middle = source.substring(depth, ramp);
        String readDh = "float dhFragmentDepth = texture(uDhDepthTexture, texCoord).r;";
        if (middle.contains(readDh) && middle.contains("if (uIsMcReverseZDepth)")) {
            middle = middle.replace(readDh, """
                    if (uIsMcReverseZDepth ? mcFragmentDepth <= 0.0 : mcFragmentDepth >= 1.0) {
                        fragColor = vec4(combinedMcDhColor.rgb, 0.0);
                        return;
                    }
                    float dhFragmentDepth = textureLod(uDhDepthTexture, texCoord, 0.0).r;
                    """);
        }
        return source.substring(main, load) + """
                if (uOnlyRenderLods) {
                    fragColor = maclumaLodLinear(textureLod(uDhColorTexture, texCoord, 0.0));
                    return;
                }
                """ + middle + """
                // Blend through the overlap and finish near Sodium's
                // radial cutoff (at 8 chunks this moves 116..147 to 97..132).
                float beginLod = uStartFadeBlockDistance * 0.84;
                float endLod = uEndFadeBlockDistance * 0.90;
                fragColor = combinedMcDhColor;
                if (mcFragmentDistance > beginLod) {
                    vec4 lod = textureLod(uDhColorTexture, texCoord, 0.0);
                    if (lod.a > 0.0) {
                        float weight = smoothstep(beginLod, endLod, mcFragmentDistance);
                        // Cloud fragments also write MC depth. Fade overlapping
                        // geometry as usual, but keep distinct foreground layers
                        // (e.g. a cloud deck viewed from above) in front of LODs.
                        float separation = length(dhVertexWorldPos) - mcFragmentDistance;
                        weight *= 1.0 - smoothstep(8.0, 24.0, separation);
                        fragColor.rgb = mix(combinedMcDhColor.rgb, maclumaLodLinear(lod).rgb, weight);
                    }
                }
                """ + source.substring(blend + mix.length());
    }
}
