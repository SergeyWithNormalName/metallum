package com.metallum.client.hdr;

final class DistantHorizonsShaderTests {
    private static final String DH = "distanthorizons";
    private static final String SAMPLE = "texture(uDhColorTexture, texCoord)";
    private static final String WORLD = "texture(uCombinedMcDhColorTexture, texCoord)";
    private static final String SOURCE = "void main() { fragColor = mix(" + SAMPLE + ", " + WORLD + ", weight); }";

    static void run() {
        for (String pass : new String[]{"mc_composite_reverse_z", "mc_composite_forward_z", "vanilla_fade", "copy"}) {
            String base = switch (pass) {
                case "vanilla_fade" -> "fade/blaze/";
                case "copy" -> "copy/blaze/";
                default -> "composite/blaze/";
            };
            String vertex = base + "vert";
            String fragment = base + (pass.equals("vanilla_fade") ? pass : "frag");
            require(HdrPipelinePolicy.classify(DH, pass, DH, vertex, DH, fragment) == HdrPipelinePolicy.Role.SCENE_POST);
            require(HdrPipelinePolicy.classify(DH, pass, "other", vertex, DH, fragment) != HdrPipelinePolicy.Role.SCENE_POST);
            require(HdrPipelinePolicy.classify(DH, pass, DH, vertex, DH, "other") != HdrPipelinePolicy.Role.SCENE_POST);
            var linear = SceneLinearShaderPatcher.patch(DH, fragment, SceneLinearShaderPatcher.Stage.FRAGMENT,
                    HdrShaderFlavor.SCENE_POST_LINEAR, SOURCE);
            var material = MetallumMaterialShaderPatcher.patch(DH, fragment,
                    MetallumMaterialShaderPatcher.Stage.FRAGMENT, SOURCE);
            require(linear.success() && material.success() && linear.source().equals(material.source()));
            require(SceneLinearShaderPatcher.patch(DH, fragment, SceneLinearShaderPatcher.Stage.FRAGMENT,
                    HdrShaderFlavor.LEGACY, SOURCE).source().equals(SOURCE));
            if (pass.equals("copy")) {
                require(material.source().equals(SOURCE));
            } else {
                require(material.source().contains("mix(maclumaLodLinear(" + SAMPLE + "), " + WORLD));
                require(material.source().contains("vec4(linear, encoded.a)"));
                require(DistantHorizonsShaders.linearFragment(fragment, material.source()).equals(material.source()));
                require(DistantHorizonsShaders.linearFragment(fragment, SOURCE + SAMPLE) == null);
                require(DistantHorizonsShaders.linearFragment(fragment, SOURCE.replace(SAMPLE, WORLD)) == null);
            }
        }
        String fade = """
                void main() {
                    vec4 dhColor = texture(uDhColorTexture, texCoord);
                    if (uOnlyRenderLods) { fragColor = dhColor; return; }
                    if (dhColor.a == 0.0) { dhColor = combinedMcDhColor; }
                    float mcFragmentDepth = texture(uMcDepthTexture, texCoord).r;
                    float dhFragmentDepth = texture(uDhDepthTexture, texCoord).r;
                    if (uIsMcReverseZDepth) { isGround = mcFragmentDepth > 0; }
                    if (dhVertexWorldPos.y > uMaxLevelHeight) { return; }
                    float fadeStep = smoothstep(uStartFadeBlockDistance, uEndFadeBlockDistance, mcFragmentDistance);
                    fragColor = mix(combinedMcDhColor, dhColor, fadeStep);
                    fragColor.a = 1.0;
                }
                """;
        String path = "fade/blaze/vanilla_fade";
        String adapted = DistantHorizonsShaders.linearFragment(path, fade);
        int skyExit = adapted.indexOf("uIsMcReverseZDepth ? mcFragmentDepth <= 0.0 : mcFragmentDepth >= 1.0");
        require(skyExit > adapted.indexOf("float mcFragmentDepth") && skyExit < adapted.indexOf("textureLod(uDhDepthTexture"));
        require(adapted.contains("fragColor.a = 1.0;") && adapted.contains("uMaxLevelHeight"));
        require(adapted.contains("if (lod.a > 0.0)") && adapted.contains("if (uOnlyRenderLods)"));
        require(adapted.indexOf("if (mcFragmentDistance > beginLod)") < adapted.indexOf("vec4 lod = textureLod"));
        require(adapted.contains("length(dhVertexWorldPos) - mcFragmentDistance"));
        require(adapted.indexOf("float separation") > adapted.indexOf("if (lod.a > 0.0)")
                && adapted.contains("weight *= 1.0 - smoothstep(8.0, 24.0, separation)"));
        require(!adapted.contains("vec4 dhColor =") && adapted.equals(DistantHorizonsShaders.linearFragment(path, adapted)));
        String changed = DistantHorizonsShaders.linearFragment(path, fade.replace("uMaxLevelHeight", "unknown"));
        require(changed.contains("vec4 dhColor = maclumaLodLinear(") && !changed.contains("beginLod"));
        require(!DistantHorizonsShaders.isCopy("other", "copy"));
        require(!DistantHorizonsShaders.scenePass("opaque_terrain", "composite/blaze/vert", "composite/blaze/frag"));
    }

    private static void require(boolean condition) {
        if (!condition) throw new AssertionError("Distant Horizons scene boundary");
    }
}
