package com.metallum.client.material.labpbr;

/** Uses the same terrain maps for the existing single-bounce Geometry source shading.
 * Chest/entity UVs belong to a different atlas and deliberately keep their existing path. */
public final class LabPbrGeometryShaderPatcher {
    private LabPbrGeometryShaderPatcher() {}

    public static LabPbrShaderPatcher.Result patch(String source) {
        if (!source.contains("METALLUM_GEOMETRY_REFLECTION_V1")) {
            return new LabPbrShaderPatcher.Result(source, true, "");
        }
        String normal = "    vec3 hitNormal = transpose(worldFromView) * hitWorldNormal;";
        String radiance = "    radiance = albedo * max(light, vec3(p1.w));";
        String rayNormals = "metallumWaterWaveNormal, metallumLabPbrShadedNormal, metallumSurfaceMaterial);";
        String departureNormal = "vec3 departureNormal = worldNormal;";
        if (!source.contains(normal) || !source.contains(radiance)) {
            return new LabPbrShaderPatcher.Result(source, false, "Geometry LabPBR source anchors changed");
        }
        if (!source.contains(rayNormals) || !source.contains(departureNormal)) {
            return new LabPbrShaderPatcher.Result(source, false, "Geometry LabPBR receiver normal anchors changed");
        }
        String patched = source.replace(normal, normal + "\n" + """
                    float labPbrSourceAo = 1.0;
                    float labPbrSourceEmission = 0.0;
                    if ((sourceFlags & 8) == 0) {
                        vec4 sourceNormalMap = metallumLabPbrSampleV1(metallumLabPbrNormal, uvLight.xy, du, dv);
                        int presence = int(round(sourceNormalMap.a * 255.0));
                        if (presence == 85 || presence == 255) {
                            labPbrSourceAo = clamp(sourceNormalMap.b, 0.0, 1.0);
                            vec2 uvEdge1 = uv1 - uv0, uvEdge2 = uv2 - uv0;
                            float uvScale = max(max(abs(uvEdge1.x), abs(uvEdge1.y)),
                                    max(abs(uvEdge2.x), abs(uvEdge2.y)));
                            uvEdge1 /= max(uvScale, 1.0e-30); uvEdge2 /= max(uvScale, 1.0e-30);
                            float uvDet = uvEdge1.x * uvEdge2.y - uvEdge1.y * uvEdge2.x;
                            if (uvScale > 1.0e-30 && abs(uvDet) > 1.0e-10) {
                                vec3 tangent = (e1 * uvEdge2.y - e2 * uvEdge1.y) / uvDet;
                                vec3 bitangent = (e2 * uvEdge1.x - e1 * uvEdge2.x) / uvDet;
                                tangent -= hitWorldNormal * dot(hitWorldNormal, tangent);
                                bitangent -= hitWorldNormal * dot(hitWorldNormal, bitangent);
                                float tLength = dot(tangent, tangent), bLength = dot(bitangent, bitangent);
                                if (tLength > 1.0e-12 && bLength > 1.0e-12) {
                                    vec2 xy = sourceNormalMap.rg * 2.0 - 1.0;
                                    vec3 mapped = tangent * inversesqrt(tLength) * xy.x
                                            + bitangent * inversesqrt(bLength) * xy.y
                                            + hitWorldNormal * sqrt(max(1.0 - dot(xy, xy), 0.0));
                                    hitNormal = transpose(worldFromView) * metallumSafeNormalV1(mapped);
                                }
                            }
                        }
                        if (presence == 170 || presence == 255) {
                            int emission = int(round(metallumLabPbrSampleV1(metallumLabPbrSpecular,
                                    uvLight.xy, du, dv).a * 255.0));
                            if (emission < 255) labPbrSourceEmission = 4.0 * float(emission) / 254.0;
                        }
                    }
                """);
        // The source model already separates indirect sky/ambient from directional lighting.
        patched = patched.replace("vec3 light = max(metallumEnvironment.ambientRadiance.rgb, vec3(0.0))",
                "vec3 light = max(metallumEnvironment.ambientRadiance.rgb, vec3(0.0)) * labPbrSourceAo");
        patched = patched.replace("max(metallumEnvironment.skyIrradiance.rgb, vec3(0.0)) * sky * 0.318309886",
                "max(metallumEnvironment.skyIrradiance.rgb, vec3(0.0)) * sky * 0.318309886 * labPbrSourceAo");
        patched = patched.replace(radiance, radiance
                + "\n    radiance = max(radiance, albedo * labPbrSourceEmission);");
        // Keep the animated water normal and use the mapped normal for other receivers.
        // Offset the ray from the geometric surface to avoid self-intersections.
        patched = patched.replace(rayNormals,
                "metallumWaterSurface ? metallumWaterWaveNormal : metallumLabPbrShadedNormal,\n"
                        + "            metallumLabPbrGeometricNormalV1, metallumSurfaceMaterial);");
        patched = patched.replace(departureNormal,
                "vec3 departureNormal = metallumLabPbrHasNormalV1\n"
                        + "        ? metallumSafeNormalV1(worldFromView * geometricNormal) : worldNormal;");
        if (!patched.contains("* sky * 0.318309886 * labPbrSourceAo")) {
            return new LabPbrShaderPatcher.Result(source, false, "Geometry LabPBR indirect-light anchor changed");
        }
        return new LabPbrShaderPatcher.Result(patched, true, "");
    }
}
