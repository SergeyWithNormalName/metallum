package com.metallum.client.lighting.shader;

/** Specializes legacy terrain reflection targets while leaving independent refraction and geometry intact. */
public final class ReflectionSourceSpecialization {
    private ReflectionSourceSpecialization() {}

    /**
     * Values must describe the effective, generation-stable owners, and be part of shader and PSO keys.
     * A disabled screen-space owner binds a one-pixel depth sentinel; a disabled planar owner binds
     * transparent black when SSR is not tracing. Vertex and geometry owners remain independent.
     */
    public record Owners(boolean screenSpace, boolean planar, boolean vertex, boolean geometry,
                         boolean reflectionSelected, boolean hybrid) {}

    public static String apply(String source, Owners owners) {
        if (source == null || owners == null) throw new NullPointerException();
        if (!source.contains("bool metallumReflectionSelectedV1()")) return source;
        String result = source;
        if (!owners.reflectionSelected()) {
            String runtime = "bool metallumReflectionSelectedV1() { return (metallumEnvironment.contract.w & 4u) != 0u; }";
            result = replaceOnce(result, runtime, "bool metallumReflectionSelectedV1() { return false; }");
        }
        if (!owners.screenSpace() || !owners.planar()) {
            result = specializeLegacyTargets(result, owners.screenSpace(), owners.planar());
        }
        if (!owners.screenSpace()) {
            // Geometry has its own distant SSR traversal and shares projection helpers; do not
            // strip those helpers. Remove the legacy trace only when no caller remains.
            result = removeUnusedFunction(result, "metallumTraceScreenSpaceReflectionV1", "vec4 ");
        }
        return result;
    }

    private static String replaceOnce(String source, String from, String to) {
        int at = source.indexOf(from);
        if (at < 0 || source.indexOf(from, at + from.length()) >= 0)
            throw new IllegalStateException("Reflection source anchor changed: " + from);
        return source.substring(0, at) + to + source.substring(at + from.length());
    }

    private static String specializeLegacyTargets(String source, boolean screenSpace, boolean planar) {
        String declaration = "bool ssrActive = textureSize(metallumReflectionDepth, 0).x > 1;";
        String result = source;
        int cursor = 0;
        while (true) {
            int start = result.indexOf(declaration, cursor);
            if (start < 0) break;
            int branch = result.indexOf("if (ssrActive) {", start + declaration.length());
            if (branch < 0) throw new IllegalStateException("SSR conditional source anchor changed");
            int open = result.indexOf('{', branch);
            int close = closingBrace(result, open);
            int elseStart = skipWhitespace(result, close + 1);
            if (!result.startsWith("else", elseStart))
                throw new IllegalStateException("SSR fallback source anchor changed");
            int elseOpen = skipWhitespace(result, elseStart + 4);
            if (elseOpen >= result.length() || result.charAt(elseOpen) != '{')
                throw new IllegalStateException("SSR fallback body changed");
            int elseClose = closingBrace(result, elseOpen);
            String replacement;
            if (!screenSpace && !planar) replacement = "";
            else if (!screenSpace) replacement = result.substring(elseOpen + 1, elseClose);
            else replacement = result.substring(branch, close + 1);
            result = result.substring(0, branch) + replacement + result.substring(elseClose + 1);
            if (!screenSpace) {
                result = result.substring(0, start) + "bool ssrActive = false;"
                        + result.substring(start + declaration.length());
                cursor = start + "bool ssrActive = false;".length() + replacement.length();
            } else {
                cursor = start + declaration.length() + replacement.length();
            }
        }
        return result;
    }

    private static String removeUnusedFunction(String source, String name, String returnType) {
        String signature = returnType + name + "(";
        int start = source.indexOf(signature);
        if (start < 0) return source;
        int open = source.indexOf('{', start + signature.length());
        int end = closingBrace(source, open);
        String without = source.substring(0, start) + source.substring(end + 1);
        // Fail safe if another path needs this helper, for example a new geometry continuation.
        return without.contains(name + "(") ? source : without;
    }

    private static int skipWhitespace(String source, int index) {
        while (index < source.length() && Character.isWhitespace(source.charAt(index))) index++;
        return index;
    }

    private static int closingBrace(String source, int open) {
        if (open < 0 || open >= source.length() || source.charAt(open) != '{')
            throw new IllegalStateException("Reflection source body is missing");
        int depth = 1;
        for (int i = open + 1; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '{') depth++;
            else if (c == '}' && --depth == 0) return i;
        }
        throw new IllegalStateException("Reflection source body is unbalanced");
    }
}
