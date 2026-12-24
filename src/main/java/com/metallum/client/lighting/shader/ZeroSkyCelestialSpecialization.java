package com.metallum.client.lighting.shader;

/** Source transform for receivers whose interpolated sky visibility is proven zero. */
public final class ZeroSkyCelestialSpecialization {
    private static final String DIFFUSE = "float directionalWeight = skyOcclusion * nDotL;";
    private static final String THIN_DIFFUSE = "float directionalWeight = skyOcclusion * "
            + "max(metallumFrontCelestial, metallumThinSssWeight * metallumBackCelestial);";
    private static final String SPECULAR =
            "float directionalWeight = skyOcclusion * max(dot(normal, toLight), 0.0);";
    private static final String ZERO = "float directionalWeight = 0.0;";
    private static final String SKY_INPUT = "in float metallumSkyVisibility;";

    private ZeroSkyCelestialSpecialization() { }

    /**
     * Leaves material environment, reflections, fog and emissive logic intact.
     * Returns null if either exact helper anchor is absent or duplicated.
     */
    public static String apply(final String helpers) {
        if (helpers == null) return null;
        boolean ordinary = helpers.contains(DIFFUSE);
        boolean thin = helpers.contains(THIN_DIFFUSE);
        if (ordinary == thin) return null;
        String diffuse = replaceOnce(helpers, thin ? THIN_DIFFUSE : DIFFUSE);
        if (diffuse == null) return null;
        int firstSpecular = diffuse.indexOf(SPECULAR);
        if (firstSpecular < 0) return null;
        int secondSpecular = diffuse.indexOf(SPECULAR, firstSpecular + SPECULAR.length());
        if (secondSpecular >= 0 && (diffuse.indexOf(SPECULAR, secondSpecular + SPECULAR.length()) >= 0
                || !diffuse.contains("metallumEvaluateMaterialEnvironmentWithCoarseReflectionV1("))) return null;
        String specular = diffuse.replace(SPECULAR, ZERO);
        int skyInput = specular.indexOf(SKY_INPUT);
        if (skyInput < 0 || specular.indexOf(SKY_INPUT, skyInput + SKY_INPUT.length()) >= 0) return null;
        String result = specular;
        result = pruneReceiverBranches(result, "vec3 metallumEvaluateEnvironmentV1(", 2, true);
        result = pruneReceiverBranches(result, "vec3 metallumEvaluateMaterialEnvironmentV1(", 1, false);
        if (secondSpecular >= 0) {
            result = pruneReceiverBranches(result,
                    "vec3 metallumEvaluateMaterialEnvironmentWithCoarseReflectionV1(", 1, false);
        }
        return specializeWaterCelestial(result);
    }

    private static String specializeWaterCelestial(String source) {
        if (source == null) return null;
        String signature = "vec3 metallumEvaluateWaterCelestialReflectionV1(";
        int start = source.indexOf(signature);
        if (start < 0 || source.indexOf(signature, start + signature.length()) >= 0) return null;
        int open = source.indexOf('{', start);
        int end = matchingBrace(source, open);
        if (end < 0) return null;
        String body = source.substring(open + 1, end);
        if (!body.contains("float waterOpenSky = smoothstep(0.20, 0.85, skyOcclusion);")
                || !body.contains("if (waterOpenSky <= 0.001) {")) return null;
        return source.substring(0, open + 1) + "\n    return vec3(0.0);\n" + source.substring(end);
    }

    /** Remove only branches in the named function whose predicates are provably false. */
    private static String pruneReceiverBranches(String source, String signature, int expectedDirect,
            boolean expectCloud) {
        if (source == null) return null;
        int start = source.indexOf(signature);
        if (start < 0 || source.indexOf(signature, start + signature.length()) >= 0) return null;
        int open = source.indexOf('{', start);
        int end = matchingBrace(source, open);
        if (end < 0) return null;
        String body = source.substring(open + 1, end);
        body = removeIfBlocks(body, "if (directionalWeight > 0.0)", expectedDirect);
        body = removeIfBlocks(body, "if (directionalWeight > 0.0 && sunVisibility > 0.0)",
                expectCloud ? 1 : 0);
        return body == null ? null : source.substring(0, open + 1) + body + source.substring(end);
    }

    private static String removeIfBlocks(String body, String anchor, int expected) {
        if (body == null) return null;
        int count = 0;
        int index;
        while ((index = body.indexOf(anchor)) >= 0) {
            int open = index + anchor.length();
            while (open < body.length() && Character.isWhitespace(body.charAt(open))) open++;
            if (open >= body.length() || body.charAt(open) != '{') return null;
            int close = matchingBrace(body, open);
            if (close < 0) return null;
            body = body.substring(0, index) + body.substring(close + 1);
            count++;
        }
        return count == expected ? body : null;
    }

    private static int matchingBrace(String source, int open) {
        if (open < 0 || open >= source.length() || source.charAt(open) != '{') return -1;
        int depth = 1;
        for (int i = open + 1; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '{') depth++;
            else if (c == '}' && --depth == 0) return i;
        }
        return -1;
    }

    private static String replaceOnce(final String source, final String anchor) {
        int index = source.indexOf(anchor);
        if (index < 0 || source.indexOf(anchor, index + anchor.length()) >= 0) return null;
        return source.substring(0, index) + ZERO + source.substring(index + anchor.length());
    }
}
