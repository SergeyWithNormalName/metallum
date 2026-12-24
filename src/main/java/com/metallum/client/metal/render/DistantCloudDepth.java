package com.metallum.client.metal.render;

/** Cloud fragments can be behind LOD terrain even if the main depth buffer is clear. */
final class DistantCloudDepth {
    static final int TEXTURE = 6;
    static final int BUFFER = 6;
    private static final String INPUT = " in [[stage_in]]";
    private static final String ARGS = ", depth2d<float, access::read> maclumaCloudDepth [[texture(" + TEXTURE
            + ")]], constant MaclumaCloudProjection& cloudProjection [[buffer(" + BUFFER + ")]]";
    // Same 88-byte packet as MetallumLodComposite. Keep the packed matrix
    // columns so a uniform slice need not include tail padding.
    private static final String STRUCT = """
            struct MaclumaCloudProjection {
                packed_float4 inverse[4];
                float fadeStart, fadeEnd;
                uint farFade, reverseZ, zeroToOne, coverage;
            };
            static_assert(sizeof(MaclumaCloudProjection) == 88, "DH composite layout");
            """;
    private static final String TEST = """
                if (maclumaCloudDepth.get_width() > 1u) {
                    float d = maclumaCloudDepth.read(uint2(gl_FragCoord.xy));
                    if (d != (cloudProjection.reverseZ ? 0.0f : 1.0f)) {
                        float2 size = float2(maclumaCloudDepth.get_width(), maclumaCloudDepth.get_height());
                        float2 xy = gl_FragCoord.xy * (2.0f / size) - 1.0f;
                        float z = cloudProjection.zeroToOne ? d : 2.0f * d - 1.0f;
                        float4 pos = float4(cloudProjection.inverse[0]) * xy.x
                                   + float4(cloudProjection.inverse[1]) * xy.y
                                   + float4(cloudProjection.inverse[2]) * z
                                   + float4(cloudProjection.inverse[3]);
                        // Compare the spherical distances in homogeneous space.
                        float radius = in.vertexDistance * pos.w;
                        if (dot(pos.xyz, pos.xyz) < radius * radius) discard_fragment();
                    }
                }
            """;

    private DistantCloudDepth() {}

    static boolean patched(String source) {
        return source.contains(ARGS);
    }

    static String adapt(String source) {
        int entry = source.indexOf("fragment main0_out main0(");
        int input = source.indexOf(INPUT, entry);
        int body = source.indexOf('{', input);
        if (entry < 0 || input < entry || body < input || source.lastIndexOf(INPUT) != input
                || !source.contains("metallumCloudTerrainDepth [[texture(7)]]")
                || !source.contains("float4 gl_FragCoord [[position]]") || !source.contains("in.vertexDistance")
                || source.contains("[[texture(" + TEXTURE + ")]]")
                || source.contains("[[buffer(" + BUFFER + ")]]")) return source;
        int end = input + INPUT.length();
        return source.substring(0, entry) + STRUCT + source.substring(entry, end) + ARGS
                + source.substring(end, body + 1) + "\n" + TEST + source.substring(body + 1);
    }
}
