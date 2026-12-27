package com.metallum.client.lighting.shader;

import com.metallum.client.gi.live.GiLiveReceiverShaderPatcher;
import com.metallum.client.gi.receiver.GiReceiverShaderPatcher;
import com.metallum.client.lighting.cloud.CloudAppearanceShader;
import com.metallum.client.lighting.water.WaterStarReflection;
import com.metallum.client.renderer.GlobalIlluminationMode;

import java.util.List;
import java.util.Locale;

/** Locale-specific digits are not valid GLSL bindings, identifiers or numeric literals. */
final class ShaderLocaleTests {
    private ShaderLocaleTests() {}

    static void run() {
        Locale previous = Locale.getDefault(Locale.Category.FORMAT);
        try {
            Locale.setDefault(Locale.Category.FORMAT, Locale.ROOT);
            var expected = generate();
            Locale.setDefault(Locale.Category.FORMAT, Locale.forLanguageTag("ar-EG-u-nu-arab"));
            if (!generate().equals(expected)) throw new AssertionError("GLSL depends on number formatting locale");
        } finally {
            Locale.setDefault(Locale.Category.FORMAT, previous);
        }
    }

    private static List<String> generate() {
        String vertex = """
                #version 450
                out float metallumSkyVisibility;
                // METALLUM_ADVANCED_DIRECT_LIGHTING_V1
                void main() {
                    vec3 position = _vert_position + translation;
                    metallumLightingPosition = (u_ModelViewMatrix * vec4(position, 1.0)).xyz;
                }
                """;
        var frozen = GiReceiverShaderPatcher.patch(GiReceiverShaderPatcher.Stage.VERTEX, vertex);
        var live = GiLiveReceiverShaderPatcher.patch(GiLiveReceiverShaderPatcher.Stage.VERTEX, vertex,
                GlobalIlluminationMode.DYNAMIC);
        if (!frozen.success() || !live.success()) {
            throw new AssertionError("GI patch failed: " + frozen.failureReason() + ", " + live.failureReason());
        }
        String clouds = CloudAppearanceShader.styleVisibleClouds("""
                void main() {
                    int index = (gl_VertexIndex / 4) * 3;
                    vec3 pos = (faceVertex * CellSize) + (vec3(cellX, 0, cellZ) * CellSize) + CloudOffset;
                    vertexColor = (useTopColor ? faceColors[1] : faceColors[direction]) * metallumMaterialDecodeColor(CloudColor);
                }
                """);
        String fog = CloudAppearanceShader.styleVisibleCloudFragments("""
                void main() {
                    color.a *= 1.0f - linear_fog_value(vertexDistance, 0, FogCloudsEnd);
                    fragColor = color;
                }
                """);
        return List.of(frozen.source(), live.source(), clouds, fog, WaterStarReflection.shader());
    }
}
