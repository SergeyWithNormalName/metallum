package com.metallum.client.lighting.shader;

/** Clears the SOLID compute receiver wherever an opaque CUTOUT fragment writes. */
public final class SparseSolidEraseShaderPatcher {
    public static final String DEFINE = "METALLUM_SPARSE_SOLID_ERASE_V1";
    public static final String OUTPUT = "metallumSparseMissPosition";

    private static final String ENTRY = "void main() {";
    private static final String REPLACEMENT = """
            #ifdef METALLUM_SPARSE_SOLID_ERASE_V1
            #ifndef ALPHA_CUTOUT
            #error Sparse SOLID erase requires a Sodium ALPHA_CUTOUT fragment
            #endif
            layout(location = 2) out vec4 metallumSparseMissPosition;
            #endif
            void main() {
            #ifdef METALLUM_SPARSE_SOLID_ERASE_V1
                metallumSparseMissPosition = vec4(0.0);
            #endif
            """;

    private SparseSolidEraseShaderPatcher() {
    }

    public static String patch(final String source) {
        if (source.contains(OUTPUT)) {
            throw new IllegalStateException("Sparse SOLID erase output already exists");
        }
        int main = source.indexOf(ENTRY);
        if (main < 0 || source.indexOf(ENTRY, main + ENTRY.length()) >= 0) {
            throw new IllegalStateException("Expected one Sodium CUTOUT fragment main");
        }
        return source.substring(0, main) + REPLACEMENT + source.substring(main + ENTRY.length());
    }
}
