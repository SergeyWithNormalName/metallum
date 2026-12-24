package com.metallum.client.lighting.shader;

/** Source specialization for a shadow budget that is immutable for the lifetime of a shader variant. */
public final class SunShadowSpecialization {
    private SunShadowSpecialization() {}

    /** The caller must key both the shader and pipeline caches by these values. */
    public static String apply(String source, int cascadeCount, boolean singleCompare) {
        if (cascadeCount < 2 || cascadeCount > 3) {
            throw new IllegalArgumentException("Unsupported solar cascade count: " + cascadeCount);
        }
        if (!source.contains("float metallumSunVisibilityV1(")) return source;
        String result = source;
        String branch = "if (metallumEnvironment.texelAndBias.w <= 0.0) {";
        int start = result.indexOf(branch, result.indexOf("float metallumPcfV1("));
        int branchEnd = result.indexOf('}', start);
        if (start < 0 || branchEnd < 0) throw new IllegalStateException("Solar PCF source anchor changed");
        if (singleCompare) {
            int end = result.indexOf("return lit * (1.0 / 9.0);", branchEnd);
            if (end < 0) throw new IllegalStateException("Solar PCF loop anchor changed");
            end += "return lit * (1.0 / 9.0);".length();
            result = result.substring(0, start)
                    + "return texture(shadowMap, vec3(coordinate.xy, receiverDepth));"
                    + result.substring(end);
        } else {
            result = result.substring(0, start) + result.substring(branchEnd + 1);
        }
        if (cascadeCount == 2) {
            String original = "int cascadeCount = int(clamp(metallumEnvironment.contract.y, 2u, 3u));";
            if (!result.contains(original)) throw new IllegalStateException("Solar cascade source anchor changed");
            result = result.replace(original, "const int cascadeCount = 2;");
            int function = result.indexOf("float metallumCascadeVisibilityV1(");
            int body = result.indexOf('{', function);
            int end = functionEnd(result, body);
            result = result.substring(0, body + 1) + "\n" + TWO_CASCADE_BODY + "\n" + result.substring(end);
        }
        return result;
    }

    // Entity and fallback receivers share the native caster depth. A single
    // bilinear compare would expose the 2x2 transmission pattern on the hand.
    public static String filterThinCasters(String source) {
        if (!source.contains("float metallumPcfV1(")) return source;
        return source.replace("return texture(shadowMap, vec3(coordinate.xy, receiverDepth));", """
                vec2 d = vec2(0.5, -0.5) * metallumEnvironment.texelAndBias.x;
                return 0.25 * (texture(shadowMap, vec3(coordinate.xy + d.xx, receiverDepth))
                        + texture(shadowMap, vec3(coordinate.xy - d.xx, receiverDepth))
                        + texture(shadowMap, vec3(coordinate.xy + d, receiverDepth))
                        + texture(shadowMap, vec3(coordinate.xy - d, receiverDepth)));""");
    }

    private static int functionEnd(String source, int body) {
        if (body < 0) throw new IllegalStateException("Solar cascade function missing");
        int depth = 1;
        for (int i = body + 1; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '{') depth++;
            else if (c == '}' && --depth == 0) return i;
        }
        throw new IllegalStateException("Solar cascade function is unbalanced");
    }

    private static final String TWO_CASCADE_BODY = """
            float normalBias = cascade == 0 ? metallumEnvironment.cascadeNormalBias.x
                    : metallumEnvironment.cascadeNormalBias.y;
            vec3 offsetPosition = viewPosition + normal * max(normalBias,
                    max(metallumEnvironment.texelAndBias.z, 0.0));
            vec4 clip = cascade == 0 ? metallumEnvironment.shadowFromView0 * vec4(offsetPosition, 1.0)
                    : metallumEnvironment.shadowFromView1 * vec4(offsetPosition, 1.0);
            if (!(abs(clip.w) > 0.000001) || isnan(clip.w) || isinf(clip.w)) return 1.0;
            vec3 coordinate = clip.xyz / clip.w;
            coordinate.xy = coordinate.xy * 0.5 + 0.5;
            if (cascade == 0) return metallumPcfV1(metallumSunShadow0, coordinate);
            return metallumPcfV1(metallumSunShadow1, coordinate);
            """;
}
